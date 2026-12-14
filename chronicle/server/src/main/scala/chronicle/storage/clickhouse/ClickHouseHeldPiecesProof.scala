package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{ReadView, Row as NativeRow}
import ponygirls.retrieval.{ProjectionAttribute, RestorePiece, RetrievalReads}

/** Dark jobless producer. The only write it can commit is the payload-free checkpoint of its own attempt. */
private[clickhouse] final class ClickHouseHeldPiecesProof(storage: ClickHouseStorage, units: ClickHouseSearchUnits, deployed: IndexProfile)
    extends HeldPiecesProof {
  import ClickHouseHeldPiecesSettlement.*
  import ClickHouseHeldPiecesProof.JournalView
  import HeldPiecesProof.{Outcome, Reading, Seal}
  import HeldPiecesJournal.Cursor
  import HeldPiecesWork.*
  import ChronicleKinds.HeldPieces

  require(units.publicationProfile == SearchUnits.profile(deployed))
  private def current(view: ReadView, index: RetrievalReads, session: UUID) = ClickHouseHeldPiecesInventory(view, index, session, storage, deployed)
  private def raw(view: ReadView, session: UUID): Option[NativeRow] = view.get(HeldPieces.name, HeldPieces.key(session))
  private def observe(session: UUID): Observation = units.readSnapshot { (view, _, index, _) =>
    Observation(view.head, current(view, index, session).subject, raw(view, session))
  }
  private[clickhouse] val journalStore: Store = new Store {
    def unit[A](session: UUID, writing: Boolean)(work: View => A): A = {
      if (!writing) units.readSnapshot { (view, _, index, _) => reading(view, index, session)(work) }
      else {
        val pending = new AtomicReference[Option[Intended[A]]](None)
        try storage.unit(ClickHouseHeldPiecesProof.Checkpoint) { rawView =>
          units.writeJoinedOn(rawView) { (view, index) =>
            val inventory = current(view, index, session)
            val before = Observation(view.head, inventory.subject, raw(view, session))
            var written = Option.empty[NativeRow]
            val journal = new JournalView(session, inventory, before, () => before) {
              override def replace(checkpoint: Option[Row]): Unit = {
                require(written.isEmpty)
                val entry = ClickHouseHeldPiecesRows.entry(session, UUID.randomUUID(), checkpoint)
                view.put(entry)
                written = Some(entry)
              }
            }
            val result = scoped(journal, true)(work)
            written.foreach(entry => pending.set(Some(Intended(before, entry, result))))
            result
          }
        } catch { case f if uncertain(f) => recover(f, pending.get())(observe(session)) }
      }
    }
  }
  private val engine = new HeldPiecesProducer(journalStore)

  def open(session: UUID): Outcome = expose(engine.open(session))
  def advance(cursor: Cursor, rows: Int): Outcome = expose(engine.advance(cursor, rows))
  def withSeal[A](expected: Seal)(work: Reading => A): A = engine.withSeal(expected)(work)

  /** A successor borrows on its block, never brings a Reading to the block from an earlier callback. */
  def withJoinedSeal[A](view: ClickHouseSearchUnits.ArchiveWrite, index: RetrievalReads, expected: Seal)(work: Reading => A): A =
    reading(view, index, expected.binding.source.session)(v => engine.borrow(v, expected)(work))

  /** The restore lane owns the joined block and its independent live probe. It reads its own
    * checkpoint writes, unlike the read-only seal borrow. Ending a restore has a separate guarded
    * erase; proofWrite never enables ordinary proof writes during a restore turn. */
  def withRestoreSource[A](view: ClickHouseSearchUnits.ArchiveWrite, index: RetrievalReads, session: UUID, proofWrite: Boolean)
      (authority: (ClickHouseHeldPiecesInventory.Inventory, Long) => Subject, named: () => Unit)
      (work: (View, Vector[String], () => Unit) => A): A = {
    val inventory = current(view, index, session)
    val before = Observation(view.head, inventory.subject, None)
    val journal = new JournalView(session, inventory, before, () => before) {
      override def subject(): Subject = authority(inventory, before.head)
      override def checkpoint(): Option[Row] = raw(view, session).flatMap(ClickHouseHeldPiecesRows.checkpoint(session, _))
      override def replace(checkpoint: Option[Row]): Unit = view.required {
        view.put(ClickHouseHeldPiecesRows.entry(session, UUID.randomUUID(), checkpoint))
        named()
      }
    }
    scoped(journal, proofWrite)(v => work(v, inventory.tags, () => journal.erase()))
  }

  private def reading[A](view: ReadView, index: RetrievalReads, session: UUID)(work: View => A): A = {
    val inventory = current(view, index, session)
    val before = Observation(view.head, inventory.subject, raw(view, session))
    // Joined snapshot reads are repeatable, NOT live. The independent probe checks the actual authority
    // (including the port's full head) every time the neutral borrow asks, including at verify invocation.
    scoped(new JournalView(session, inventory, before, () => observe(session)), false)(work)
  }
}

private[clickhouse] object ClickHouseHeldPiecesProof {
  import ChronicleKinds.HeldPieces
  import ClickHouseHeldPiecesSettlement.Observation
  import HeldPiecesProof.{Binding, Reason}
  import HeldPiecesWork.*

  val Checkpoint = "heldPiecesCheckpoint"

  /** A verifier compares separately reopened pages. Within one page no fresh external probe may
    * replace evidence from this joined snapshot. The producer's borrow above is unchanged. */
  def verifyOn[A](view: ReadView, index: RetrievalReads, session: UUID, storage: StorageUnits, deployed: IndexProfile,
      installed: UUID => Boolean)(work: View => A): A = {
    val inventory = ClickHouseHeldPiecesInventory.forVerify(view, index, session, storage, deployed)
    val before = Observation(view.head, inventory.subject, view.get(HeldPieces.name, HeldPieces.key(session)))
    val verified = new JournalView(session, inventory, before, () => before) {
      override def subject(): Subject = inventory.subject match {
        // A bad state without an installation participates in omission classification instead.
        case Subject.Bad(generation, reason) if installed(generation) => throw new Invalid(reason)
        case subject => subject
      }
    }
    scoped(verified, false)(work)
  }

  private class JournalView(session: UUID, inventory: ClickHouseHeldPiecesInventory.Inventory, before: Observation, fresh: () => Observation) extends View {
    def subject(): Subject = {
      val now = fresh()
      if (before.sameAuthority(now, 0L) && before.entry == now.entry) before.authority else Subject.Absent
    }
    def checkpoint(): Option[Row] = before.entry.flatMap(ClickHouseHeldPiecesRows.checkpoint(session, _))
    def save(row: Row): Unit = replace(Some(row))
    def erase(): Unit = replace(None)
    def replace(row: Option[Row]): Unit = throw new IllegalStateException("held proof is read-only")
    private def bound(b: Binding): Unit = before.authority match {
      case Subject.Ready(verified, _, _) if verified == b => ()
      case _ => PublicationPieces.stale()
    }
    def intervals(b: Binding, after: Long, limit: Int): Option[Long] = {
      bound(b); require(after == 0L && limit > 0)
      None // Entire interval directory and both legacy legs were proved before exposing this view.
    }
    def pieces(b: Binding, first: Int, limit: Int): Vector[RestorePiece] = {
      bound(b); inventory.pieces.slice(first, (first.toLong + limit).min(b.count).toInt)
    }
    private def pair(t: String): ProjectionAttribute = SessionProjection.Keys.publishedTag.pair(t)
    def tags(b: Binding, locator: String, limit: Int): Vector[(ProjectionAttribute, String)] = {
      bound(b)
      val first = if (locator.isEmpty) 0 else {
        val pos = inventory.tags.indexWhere(t => TagCounts.digest(t) == locator)
        requireFact(pos >= 0, Reason.Attributes); pos + 1
      }
      inventory.tags.drop(first).take(limit).map(t => pair(t) -> TagCounts.digest(t))
    }
    def afterTag(b: Binding, after: Option[String], limit: Int): Vector[ProjectionAttribute] = {
      bound(b); inventory.tags.iterator.dropWhile(t => after.exists(a => TextOrder.codePoints.lteq(t, a))).take(limit).map(pair).toVector
    }
  }
}
