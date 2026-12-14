package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID
import ponygirls.clickhouse.{ReadView, Record, Row, SnapshotQuery}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import scala.concurrent.duration.FiniteDuration

/** The caller already admitted the reader and owner's consent. Neither the old preference and target
  * fences nor the deployed embedding space are serving authority. There is no second snapshot. */
private[clickhouse] object ClickHouseRestoredPublicationRead {
  import ManifestSearch.mismatch
  import PiecesPreparationJournal.{Attempt, Key, Receipt, State}

  /** A lower live incarnation proves the ordinary installation has ended only for a coherent old
    * receipt. A competing receipt still has to pass the ordinary path, never the restore path. */
  def ordinary(key: Key, latest: Option[Attempt], life: Incarnation, head: ManifestHead): Option[Attempt] = latest.flatMap { a =>
    if (a.key != key) mismatch()
    a.receipt match {
      case Some(Receipt.Installed(pin)) =>
        val ended = a.state == State.Sealed && a.binding.indexed.exists { old =>
          old.incarnation.live && old.incarnation.epoch >= 0L && old.incarnation.epoch < life.epoch &&
            a.version.contains(pin.version) &&
            a.stage.contains(StageToken(SessionProjection.piecesNamespace, key.session.toString, old.incarnation, pin.version, pin.id))
        }
        Option.when(!ended || pin == head.pin)(a)
      case Some(_: Receipt.NotIndexed) => mismatch()
      case None =>
        if (a.stage.exists(t => t.id == head.pin.id || (t.incarnation == life && t.version == head.pin.version))) mismatch()
        None
    }
  }
}

private[clickhouse] final class ClickHouseRestoredPublicationRead(view: ReadView, within: () => Option[FiniteDuration]) {
  import ChronicleKinds.{Profile, Space}
  import ClickHouseManifestPayload.{bounded, evidence, requireProof, Revision, Slot, Work}
  import ManifestSearch.mismatch

  // Native exact points have no statement override. Check the caller's allowance around each point,
  // including the individual points of stageStatus. A dispatched point can wait out the engine's
  // transport deadline; a select can also have the engine's following floor check in flight.
  private val native = new ReadView {
    export view.{get as _, select as _, *}
    def get(kind: String, key: String): Option[Row] = {
      val left = within()
      val start = System.nanoTime()
      val result = bounded(evidence(view.get(kind, key)))
      within()
      if (left.exists(_.toNanos <= System.nanoTime() - start))
        throw StorageFailure(StorageFailureClass.DeadlineExceeded, None, DomainError("deadline", "restore witness deadline exceeded"))
      result
    }
    def select[A](q: SnapshotQuery)(decode: Record => A): Vector[A] = {
      val left = within().fold(q.within)(n => Some(q.within.fold(n)(_.min(n))))
      val result = bounded(view.select(q.copy(within = left))(decode))
      within()
      result
    }
  }
  // Witnesses do not rank or admit the corpus. They need no deployed vector profile or preference
  // projection; the bound native view gives the exact rule, life, stage, head, and installed ranges.
  private val index = new ClickHouseRetrieval(SessionProjection.piecesNamespace, None, SearchPolicy.candidatesPerLeg, None,
    RetrievalLayout.Manifest).reads(native)

  private def proof[A](read: => A): A = bounded(evidence {
    try read catch {
      case _: HeldPiecesWork.Invalid => mismatch()
      case e: RetrievalError if e.reason.contains(UnavailableReason.Incomplete) ||
          (e.reason.isEmpty && Set("stale-claim", "conflict", "invalid")(e.code)) => mismatch()
    }
  })

  /** Reuse the independently selected source, generation and (for MCP) projected revision. All
    * additional native facts are exact keys: birth and published Rev, LVer, retirement, Profile,
    * Space, current restore row and (session, life, version) anchor. */
  def authenticate(source: StoredSource, g: StoredGeneration, life: Incarnation, head: ManifestHead,
      revision: Int => Revision): HeldRestoreJournal.Receipt = proof {
    val journal = ClickHouseHeldRestoreJournal.read(native, source.id)
    val row = journal.current.getOrElse(mismatch())
    val receipt = row.receipt.getOrElse(mismatch())
    requireProof(source.published.contains(g.pointer) && !source.tombstone && g.source == source.id &&
      g.published && g.current && !CohortRetirement.retired(native, g) && g.revision > 0 && g.revision <= source.head &&
      g.pieces >= 0 && life.live && life.epoch >= 0L && Keys.fits(g.profile))
    ClickHouseManifestPayload.lineage(native, g)
    val birth = ManifestArchiveClickHouseHydration.uuid(revision(1).binding)
    val published = if (g.revision == 1) birth else ManifestArchiveClickHouseHydration.uuid(revision(g.revision).binding)
    val registered = native.get(Profile.name, Profile.key(g.profile)).map(ProfileRow.checked).getOrElse(mismatch())
    val space = native.get(Space.name, Space.key(registered.space)).map(SpaceRow.checked).getOrElse(mismatch())
    requireProof(registered.profile == g.profile && registered.space == space.id)
    val profile = HeldPiecesWork.profile(g.profile, space.id, space.json, registered.policy, registered.descriptor)
    val live = ManifestPublicationAuthority.Live(HeldPiecesProof.Source(source.id, birth, source.owner, g.id, g.revision, published,
      g.version.map(SessionProjection.LineagePin(g.lineage, _))), profile, ManifestVectorForm.Float32, g.pieces)
    val _ = ManifestPublicationAuthority.restored(live, life, head, new HeldRestoreJournal.Reader {
      def current = Some(row)
      def anchor(l: Incarnation, version: String) = journal.anchor(l, version)
    }, index)
    receipt
  }

  def slot(work: Work, source: StoredSource, generation: StoredGeneration, ref: ManifestSearch.Ref,
      receipt: HeldRestoreJournal.Receipt): Slot = {
    val measured = ClickHouseManifestPayload.slot(native, work, source, generation, ref)
    val tie = ClickHouseManifestPayload.ties(work, source, generation, Map(ref.slot -> measured))(ref.slot)
    ties(receipt, Vector(ref -> tie))
    measured
  }

  /** An independently measured native run gives the historical tie. Compare it with the installed
    * slot, not the hit rank: a present Legacy(None) is a real tie, not a missing row. The range seek
    * scans the installed stage's key prefix; the keyed payload is the already held vector, not a body. */
  def ties(receipt: HeldRestoreJournal.Receipt, wanted: Vector[(ManifestSearch.Ref, Option[Int])]): Unit = proof {
    val b = receipt.binding
    val token = receipt.token.stage
    val expect = HeldPublication(token.namespace, token.source, receipt.life, receipt.head.pin, Set(b.source.owner),
      Some(b.source.owner), b.rule, ManifestMode.Vectors(SearchUnits.profile(b.profile), b.form), b.count, receipt.content.digest)
    val ordered = wanted.sortBy(_._1.slot)
    var at = 0
    while (at < ordered.size) {
      val first = ordered(at)._1.slot
      var end = at + 1
      while (end < ordered.size && ordered(end)._1.slot == first + (end - at)) end += 1
      val read = index.publishedVectors(token.source, receipt.head.pin, first, end - at,
        within().fold[ReadDeadline](ReadDeadline.StoreDefault)(ReadDeadline.Within.apply))(new HeldProof {
        def verify(access: HeldAccess): Boolean = access == HeldAccess.Export(expect)
      })
      requireProof(read.held == expect && read.pieces.size == end - at)
      read.pieces.iterator.zip(ordered.iterator.slice(at, end)).foreach { case (piece, (ref, tie)) =>
        requireProof(piece.slot == ref.slot && piece.chunkId == ref.chunk.toString && piece.ordinal == HeldOrdinal.Legacy(tie))
      }
      at = end
    }
  }
}
