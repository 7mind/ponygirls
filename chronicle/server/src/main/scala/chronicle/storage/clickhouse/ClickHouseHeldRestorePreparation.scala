package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{ReadView, Row as NativeRow}
import ponygirls.retrieval.*
import scala.util.control.NonFatal

/** Dark preparation only. The neutral writer owns the phase machine; this lane owns the native
  * transaction, observation and evidence. No method installs a token or changes admission. */
private[clickhouse] final class ClickHouseHeldRestorePreparation(storage: ClickHouseStorage, units: ClickHouseSearchUnits, deployed: IndexProfile)
    extends HeldRestorePreparation with HeldRestoreWork.Lane {
  import ClickHouseHeldRestorePreparation.*
  import ClickHouseHeldPiecesSettlement.{Unsettled, expose, uncertain}
  import HeldRestorePreparation.{Cursor, Outcome}
  import HeldPiecesWork.Subject

  private val proof = new ClickHouseHeldPiecesProof(storage, units, deployed)
  private val writer = new HeldRestoreWriter(this)
  private def prepare(work: => Outcome): Outcome = try expose(work) catch {
    case e: DomainError if e.code == "stale-publication" && e.getSuppressed.isEmpty => Outcome.Stale
  }
  def open(session: UUID): Outcome = prepare(writer.open(session))
  def advance(cursor: Cursor, rows: Int): Outcome = prepare(writer.advance(cursor, rows))

  /** The successor already owns these views. The returned proof and authority thunk both expire
    * on return, even if the successor's native views remain alive. The successor owns settlement. */
  def withPrepared[A](view: ClickHouseSearchUnits.ArchiveWrite, index: RetrievalUnit, prepared: Outcome.Prepared)
      (work: (HeldProof, () => Option[ManifestAuthority]) => A): A =
    joined(view, index, prepared.row.cursor.session)(writer.withPrepared(_, prepared)(work))

  def joined[A](view: ClickHouseSearchUnits.ArchiveWrite, index: RetrievalUnit, id: UUID)(work: HeldRestoreWork.Scope => A): A =
    scope(view, index, id, proofWrite = false, successor = true, () => (), () => ())(work)

  /** The held fill walk's retirement of stale work: the successor's borrow (the block's own inventory, never an
    * earlier callback's) with the erase of an obsolete checkpoint enabled. Only the retiring writer's block names it. */
  def retiring[A](view: ClickHouseSearchUnits.ArchiveWrite, index: RetrievalUnit, id: UUID)(work: HeldRestoreWork.Scope => A): A =
    scope(view, index, id, proofWrite = true, successor = true, () => (), () => ())(work)

  def unit[A](id: UUID, proofWrite: Boolean)(work: HeldRestoreWork.Scope => A): A = {
    val pending = new AtomicReference[Option[(Witness, A)]](None)
    try storage.unit(Checkpoint) { raw => units.writeJoinedOn(raw) { (view, index) =>
      var piecesNamed = false; var restoreNamed = false
      scope(view, index, id, proofWrite, successor = false, () => piecesNamed = true, () => restoreNamed = true) { s =>
        val answer = work(s)
        // Incarnation creation alone has no identifying receipt. A peer can create the same life.
        if (piecesNamed || restoreNamed) s.source.subject() match {
          case ready: Subject.Ready =>
            val observed = witness(view, index, id, ready, restoreNamed, settling = false)
            if (!restoreNamed || observed.restore.nonEmpty) pending.set(Some(observed -> answer))
          case _ => ()
        }
        answer
      }
    }} catch { case f if uncertain(f) =>
      def unresolved(): Nothing = throw new Unsettled(f)
      // Do not feed native ambiguity to either neutral replay handler. Settlement below only reads.
      // Only an original native Unavailable proves absence. Do not downgrade any Unavailable here.
      if (!StorageFailure.classOf(f).contains(StorageFailureClass.OutcomeUnknown)) unresolved()
      val (expected, answer) = pending.get().getOrElse(unresolved())
      val seen = try units.readSnapshot { (view, _, index, _) =>
        ClickHouseHeldPiecesInventory(view, index, id, storage, deployed).subject match {
          case ready: Subject.Ready if ready == expected.subject =>
            Some(witness(view, index, id, ready, expected.restore.nonEmpty, settling = true))
          case _ => None
        }
      } catch { case NonFatal(read) => if (read ne f) f.addSuppressed(read); unresolved() }
      if (seen.contains(expected)) answer else unresolved()
    }
  }

  private def scope[A](view: ClickHouseSearchUnits.ArchiveWrite, index: RetrievalUnit, id: UUID, proofWrite: Boolean, successor: Boolean,
      piecesNamed: () => Unit, restoreNamed: () => Unit)(work: HeldRestoreWork.Scope => A): A = view.required {
    val thread = Thread.currentThread(); var open = true
    def check(): Unit = if (!open || (Thread.currentThread() != thread)) throw new IllegalStateException("expired held restore transaction")
    val sid = id.toString
    val piecesIndex = index
    def authority(initial: ClickHouseHeldPiecesInventory.Inventory, openingHead: Long): Subject = {
      // Independent, committed head, not the repeatable writer's head. No other committed block
      // is allowed between borrowing and verification. The physical inventory is reconstructed at
      // entry; steps of this writer affect only its two journals and the pieces port. Read the latter
      // from the overlay so the authorized creation can see its own new, empty life.
      val sameHead = units.readSnapshot { (now, _, _, _) => now.head == openingHead }
      if (!sameHead) {
        // A successor's boolean proof must deny on a moved head. An open/advance reports
        // staleness instead: movement is not evidence that the source is missing.
        if (successor) Subject.Absent else PublicationPieces.stale()
      } else if (successor) ClickHouseHeldPiecesInventory(view, index, id, storage, deployed).subject
      else initial.subject match {
        case Subject.Ready(b, fixed, layout) =>
          Subject.Ready(b.copy(fence = b.fence.copy(incarnation = index.incarnation(sid), expected = index.manifestHead(sid))), fixed, layout)
        case other => other
      }
    }
    try proof.withRestoreSource(view, index, id, proofWrite)(authority, piecesNamed) { (sourceView, generated, erase) =>
      val journalView = ClickHouseHeldRestoreJournal.write(view, id, () => check(), restoreNamed)
      val history = ClickHousePiecesJournal.read(view)
      val tagsView = new HeldRestoreWork.TagSeek {
        private def bound(b: HeldPiecesProof.Binding): Unit = sourceView.subject() match {
          case Subject.Ready(found, _, _) if found == b => ()
          case _ => PublicationPieces.stale()
        }
        def locate(b: HeldPiecesProof.Binding, tag: String): String = {
          bound(b)
          val key = TagCounts.digest(tag)
          if (generated.filter(t => TagCounts.digest(t) == key) != Vector(tag)) PublicationPieces.stale()
          key
        }
        def read(b: HeldPiecesProof.Binding, key: String): Option[String] = {
          bound(b)
          generated.filter(t => TagCounts.digest(t) == key) match {
            case Vector(tag) => Some(tag)
            case _ => None
          }
        }
      }
      work(new HeldRestoreWork.Scope {
        def hasSourceLock: Boolean = { check(); true } // the native head CAS fences the whole inventory
        def tags: HeldRestoreWork.TagSeek = { check(); tagsView }
        def index: RetrievalUnit = { check(); piecesIndex }
        def source: HeldPiecesWork.View = { check(); sourceView }
        def ordinary: PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt] = k => { check(); history.history(k) }
        def journal: HeldRestoreJournal.Journal = { check(); journalView }
        def forgetEndedProof(r: HeldRestoreJournal.Row): Unit = view.required {
          check(); HeldRestoreWork.forgetEnded(r, sourceView, journalView)(erase())
        }
      })
    } finally open = false
  }

  private def witness(view: ReadView, index: RetrievalReads, id: UUID, subject: Subject.Ready, restoreNamed: Boolean, settling: Boolean): Witness = {
    val held = view.get(ChronicleKinds.HeldPieces.name, ChronicleKinds.HeldPieces.key(id))
    val key = PiecesPreparationJournal.Key(id, subject.binding.source.generation)
    val ordinary = ClickHousePiecesJournal.read(view).history(key)
    val entry = if (restoreNamed) ClickHouseHeldRestoreJournal.readEntry(view, id) else None
    val restore = entry.flatMap { raw =>
      val row = ClickHouseHeldRestoreRows.current(id, raw)
      // The port has no read of an unassigned description's life or committed frontier.
      // Its journal nonce alone cannot settle a lost page reply. Do not replay a mutation to check.
      Option.when(row.description.isEmpty || row.stage.nonEmpty) {
        val target = row.effective.target
        val anchor = ClickHouseHeldRestoreJournal.read(view, id).anchor(target.incarnation, target.version)
        val status = row.stage.map { t =>
          if (!row.ended) PortStatus.Present(index.stageStatus(t.stage))
          else if (!settling) PortStatus.Retired
          else try PortStatus.Present(index.stageStatus(t.stage)) catch {
            case e: RetrievalError if e.code == "stale-claim" => PortStatus.Retired
          }
        }
        RestoreWitness(raw, anchor, status)
      }
    }
    Witness(subject, held, ordinary, restore)
  }
}

private[clickhouse] object ClickHouseHeldRestorePreparation {
  val Checkpoint = "heldRestoreCheckpoint"
  private enum PortStatus {
    case Present(value: StageStatus)
    case Retired
  }
  private final case class RestoreWitness(row: NativeRow, anchor: Option[StageToken], status: Option[PortStatus])
  private final case class Witness(subject: HeldPiecesWork.Subject.Ready, held: Option[NativeRow],
      ordinary: Vector[PiecesPreparationJournal.Attempt], restore: Option[RestoreWitness])
}
