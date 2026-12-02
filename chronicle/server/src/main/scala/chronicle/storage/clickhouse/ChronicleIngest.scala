package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, Check, ClaimRule, DomainError, EpochWriter, IndexProfileCatalog, Jobs, OwnerTarget, Wire}
import chronicle.api.{IngestReceipt, IngestRequest, JobState}
import java.util.UUID
import ponygirls.clickhouse.{KeyRange, ReadView, Row, WriteView}

/** What an ingest finds of its request at one head. */
private[clickhouse] enum Ingested {
  /** The request id is bound to this receipt, of this very request: the answer of every repeat. */
  case Replayed(receipt: IngestReceipt)
  /** The request may become the next revision of its source: the owner's target, the source and its head revision as
    * the head holds them (none for a source's first revision), the head's description for the archive index, and the
    * source's jobs, where they were asked for. */
  case Admitted(target: OwnerTarget, source: Option[StoredSource], head: Option[StoredRevision], described: Option[HeadDescription], jobs: Vector[StoredJob])
}

/** An ingest's reads and its one block (the design's 2.4, "Ingest and revisions"; `SessionArchive.ingest`).
  *
  * '''The unit''' ([[commit]]) reads, at its head and in one statement, the owner's user row and target, the row that
  * names the source of the owner's source key, the source, the receipt of the request id, the head revision, the
  * head's description and the source's jobs; and writes, in its one block, the revision (`ch.rev`), the segment it
  * staged (`ch.seg`, which names the stages), the source with its new head (`ch.src`; `ch.source` with a first
  * revision), the head's description (`ch.srcby`), the receipt, the new revision's job with its index rows, and every
  * unfinished job of an older revision ended superseded, but a Running one whose lease has not ended
  * (`Jobs.switched`). So the head switches with everything a reader of the new head reads, or nothing exists: no
  * revision without its head, no staged row that a row names, no job of a revision that is not there.
  *
  * '''Refusals''', in PostgreSQL's order, each decided on the state the unit read: `unauthorized` an owner that is no
  * enabled user; under a request id that the source holds a receipt for, that receipt, or `conflict` when it was given
  * for another payload; `unavailable` a target profile this deployment does not execute, while the owner's indexing is
  * on; `gone` a purged source; `conflict` a head that is not the request's expected revision; `too-large` a source at
  * the last revision a source can have. A refused unit puts nothing and sends no block.
  *
  * '''Before the unit''' ([[read]] without a hint) the same reads and the same refusals are made in a unit that only
  * reads, so that a request that is refused or replayed stages nothing, and so that the rows are staged for the head
  * that is there. Its answers decide nothing: the unit decides again at its own head. A head that moved in between is
  * no longer the request's expected revision, so the unit then refuses `conflict` (or answers the receipt that a
  * racing repeat of the request left), and what was staged stays unnamed; the design's "stages again" has no case
  * here. An upload attempt of the source (`upload-busy`) and an owner's indexing choice are not read: this storage has
  * neither yet (slices A6 and A5), and every owner's indexing is the configuration's default. */
private[clickhouse] object Ingest {
  import ChronicleKinds.*
  import Ingested.*
  /** The last revision a source can have: a revision is an `Int`. */
  val MaxRevision: Int = Int.MaxValue
  val RevisionLimit: String = s"a source has at most $MaxRevision revisions"
  /** The jobs of one page of a source's jobs. */
  val JobPage = 1000
  /** Every owner's indexing until an owner can choose (slice A5): on or off as the configuration says, in epoch 0. */
  final case class Indexing(allowed: Boolean, epoch: Long)

  /** What `request` (with the digest `digest` of its payload) meets at the unit's head, as `owner`'s ingest under the
    * source key `key`. `hint`: the source a caller expects the key to name, whose rows are then read in the same
    * statement as the owner's; without one, or when the key names another source, they are a second statement.
    * `jobs`: whether the source's jobs are read. */
  def read(view: ReadView, catalog: IndexProfileCatalog, indexing: Indexing, owner: String, key: String, request: IngestRequest, digest: String, hint: Option[UUID], jobs: Boolean): Ingested = {
    def about(source: UUID): (Vector[(String, String)], Vector[KeyRange]) = (Vector(Src.name -> Src.key(source), Receipt.name -> ReceiptRow.key(source, request.requestId),
      SrcBy.name -> SrcBy.key(owner, source)) ++ Option.when(request.expectedRevision >= 1)(Rev.name -> RevRow.key(source, request.expectedRevision)),
      if (jobs) Vector(JobSrc.page(source)(None, JobPage)) else Vector.empty)
    val asked = hint.map(about)
    val found = view.getAll(Vector(User.name -> User.key(owner), Target.name -> Target.key(owner), Source.name -> SourceRow.key(owner, key)) ++ asked.fold(Vector.empty)(_._1),
      asked.fold(Vector.empty)(_._2))
    Check(found.rows(0).map(UserRow.value).exists(_.enabled), "unauthorized", "owner disabled")
    /** The owner's target, admitted as `Database.ingestTarget` admits it: a profile this deployment does not execute
      * refuses the ingest while the owner's indexing is on. */
    def target: OwnerTarget = {
      val target = found.rows(1).map(TargetRow.value(_)._2).getOrElse(throw DomainError("internal", "missing owner target profile"))
      if (!catalog.knownProfiles(target.profile) && indexing.allowed) catalog.resolve(target.profile)
      target
    }
    found.rows(2).map(SourceRow.source) match {
      case None =>
        val admitted = target
        Check(request.expectedRevision == 0, "conflict", "expected revision mismatch; current=0")
        Admitted(admitted, None, None, None, Vector.empty)
      case Some(source) =>
        val (rows, ranges) = if (hint.contains(source)) (found.rows.drop(3), found.ranges) else { val (keys, pages) = about(source); val again = view.getAll(keys, pages); (again.rows, again.ranges) }
        rows(1).map(ReceiptRow.value) match {
          case Some((bound, receipt)) =>
            Check(bound == digest, "conflict", "request ID bound to different payload")
            Replayed(receipt)
          case None =>
            val admitted = target
            val stored = rows(0).map(SrcRow.value).getOrElse(throw DomainError("internal", "the row of a named source is missing"))
            Check(!stored.tombstone, "gone", "source purged; use a new collector namespace to restore")
            Check(stored.head == request.expectedRevision, "conflict", s"expected revision mismatch; current=${stored.head}")
            Check(stored.head < MaxRevision, "too-large", RevisionLimit)
            val head = rows.lift(3).flatten.map(RevRow.value).getOrElse(throw DomainError("internal", "head revision of a live source is missing"))
            Admitted(admitted, Some(stored), Some(head), rows(2).map(SrcByRow.value), ranges.headOption.fold(Vector.empty)(first => every(view, source, first)))
        }
    }
  }
  /** Every job of `source` in the unit's state, given the first page of them. */
  private def every(view: ReadView, source: UUID, first: Vector[Row]): Vector[StoredJob] = {
    val rows = Vector.newBuilder[Row] ++= first
    var last = first
    while (last.size == JobPage) {
      last = view.range(JobSrc.page(source)(Some(last.last.key), JobPage))
      rows ++= last
    }
    rows.result().map(row => JobRows.value(JobSrc, row.body))
  }

  /** The unit of an ingest: the request decided at the unit's head and, when it is admitted, the new head written
    * whole. `staged` is what was staged for it, for the source and the head revision that the decision must find: any
    * other source or head has refused the request before this is asked (`internal` otherwise). Returns the receipt:
    * the new one, or the one the request id was bound to meanwhile. */
  def commit(view: WriteView, catalog: IndexProfileCatalog, indexing: Indexing, owner: String, key: String, request: IngestRequest, snapshot: IngestRequest, digest: String,
    staged: StagedRevision): IngestReceipt = read(view, catalog, indexing, owner, key, request, digest, Some(staged.source), jobs = true) match {
    case Replayed(receipt) => receipt
    case Admitted(target, source, head, described, jobs) =>
      Check(source.forall(_.id == staged.source) && head.map(_.revision) == staged.base.map(_.revision), "internal", "an ingest's rows were staged for another head")
      staged.metadata.foreach {
        case MetadataFragments.Kept(stage) => Check(described.exists(_.metadataStage == stage), "internal", "the head's description names other fragments than the ingest kept")
        case MetadataFragments.Fresh(_) => ()
      }
      val next = request.expectedRevision + 1
      // The staged rows get their names: the unit records each stage, and the block alone makes them a revision's.
      val segment = staged.segment.map(of => StoredSegment(staged.source, staged.epoch, of.number, of.first, of.messages, of.raw, of.firstRecord, of.records, of.fragments,
        of.stages.map(_.fold("")(view.record))))
      segment.foreach(of => view.put(SegRow.row(of)))
      val revision = StoredRevision(staged.source, next, UUID.randomUUID(), staged.epoch, staged.segments, staged.messages, staged.records, staged.messageBytes, staged.fragments,
        staged.files, staged.chain, staged.rawState, staged.messageTime, RevRow.described(snapshot), Wire.parse(EpochWriter.envelope(snapshot)))
      view.put(RevRow.row(revision))
      // The head switch: the source names the new revision in the block that holds it.
      if (source.isEmpty) view.put(SourceRow.row(owner, key, staged.source))
      view.put(SrcRow.row(StoredSource(staged.source, owner, key, next, staged.epoch, source.flatMap(_.published), tombstone = false)))
      val last = staged.messageTime.orElse(ArchiveProjection.parsedTime(snapshot.metadata.endedAt).map(_.toString)).orElse(ArchiveProjection.parsedTime(snapshot.metadata.startedAt).map(_.toString))
      view.put(SrcByRow.row(HeadDescription(owner, staged.source, next, staged.messages, last, staged.metadata.fold("") {
        case MetadataFragments.Fresh(stage) => view.record(stage)
        case MetadataFragments.Kept(stage) => stage
      })))
      // The jobs (Jobs.switched): the unfinished ones of older revisions end superseded, but a Running one whose lease
      // has not ended; the new head's job waits since, and in the class of, the predecessor that Jobs.successorOrder names.
      val (kept, ended) = jobs.filter(job => job.unfinished && job.revision < next).partition(job => job.state == JobState.Running && job.until.exists(_ > view.stamp))
      ended.foreach(job => JobRows.ended(view, job.copy(state = JobState.Failed, error = Some(Jobs.supersededRevision), failureStage = None, fence = job.fence + 1, until = None)))
      def predecessors(of: Vector[StoredJob]): List[Jobs.Predecessor] =
        of.toList.map(job => Jobs.Predecessor(job.id, job.revision, job.state == JobState.Queued, ClaimRule.invalidated(job.state, job.indexingEpoch, indexing.epoch)))
      val inherited = Jobs.successorOrder(predecessors(ended), predecessors(kept)).flatMap(id => jobs.find(_.id == id))
      val job = StoredJob(UUID.randomUUID(), staged.source, owner, next, target.profile, JobState.Queued, 0L, UUID.randomUUID(), 0, None, None, None, 0, None, 0L, target.epoch,
        inherited.fold(view.stamp)(_.waitingSince), inherited.exists(_.bulk), 0)
      JobRows.queued(view, job)
      val receipt = IngestReceipt(request.requestId, staged.source, next, job.id)
      view.put(ReceiptRow.row(digest, receipt))
      receipt
  }
}
