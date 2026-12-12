package chronicle.storage.clickhouse

import chronicle.{ArchiveProjection, Check, ClaimRule, DomainError, EpochWriter, IndexProfileCatalog, Jobs, OwnerTarget, StorageFailure, StorageFailureClass, Wire}
import chronicle.api.{IngestReceipt, IngestRequest, JobState}
import chronicle.storage.files.ExtentOwner
import java.util.UUID
import ponygirls.clickhouse.{Columns, KeyRange, Parameter, ReadView, Row, SnapshotQuery, SnapshotTable, WriteView}

/** What an ingest finds of its request at one head. */
private[clickhouse] enum Ingested {
  /** The request id is bound to this receipt, of this very request: the answer of every repeat. */
  case Replayed(receipt: IngestReceipt)
  /** The request may become the next revision of its source: the owner's target, the source as the head holds it (none
    * for a source's first revision), its head revision where that was asked for, the head's description for the
    * archive index, and the source's unfinished jobs, where they were asked for. */
  case Admitted(target: OwnerTarget, source: Option[StoredSource], head: Option[StoredRevision], described: Option[HeadDescription], jobs: Vector[StoredJob], indexing: Ingest.Indexing)
}

/** An ingest's reads and its one block (the design's 2.4, "Ingest and revisions"; `SessionArchive.ingest`).
  *
  * '''The unit''' ([[commit]]) reads, at its head and in one statement, the owner's user row and target, the row that
  * names the source of the owner's source key, the source, the receipt of the request id, the head's description and
  * the source's jobs (the head revision's own row, which never changes, was read before the staging); and writes, in its one block, the revision (`ch.rev`), the segment it
  * staged (`ch.seg`, which names the stages), the source with its new head (`ch.src`; `ch.source` with a first
  * revision), the head's description (`ch.srcby`), the receipt, the new revision's job with its index rows, and every
  * unfinished job of an older revision ended superseded, with the partial answers kept for it, but a Running one
  * whose lease has not ended (`Jobs.switched`; a job that kept a partial answer costs the unit one statement more,
  * which reads the rows it removes). So the head switches with everything a reader of the new head reads, or nothing exists: no
  * revision without its head, no staged row that a row names, no job of a revision that is not there.
  *
  * '''Refusals''', in PostgreSQL's order, each decided on the state the unit read: `unauthorized` an owner that is no
  * enabled user; under a request id that the source holds a receipt for, that receipt, or `conflict` when it was given
  * for another payload; `unavailable` a target profile this deployment does not execute, while the owner's indexing is
  * on; `gone` a purged source; `conflict` a head that is not the request's expected revision; `too-large` a source at
  * the last revision a source can have. A refused unit puts nothing and sends no block.
  *
  * '''The store's own bound.''' A request that the port admits is then held to what this store can keep and read
  * again: its revision's row, which holds the envelope (the request without messages and files) and the files' paths,
  * may measure [[StorageLimits.rowBytes]] at the most, what the engine answers in one read whatever the row's
  * characters ([[RevRow.largest]]: the row of the request at its longest, known before anything is staged). A request
  * beyond it fails with a storage failure of the class `UnitTooLarge` (state `revision-row`): made again it fails
  * again, a route answers it 413 `too-large`, and nothing of it exists, staged or named. PostgreSQL has no such
  * bound: there an envelope is bounded by the request's size alone.
  *
  * '''Before the unit''' ([[read]] without a hint) the same reads and the same refusals are made in a unit that only
  * reads, so that a request that is refused or replayed stages nothing, and so that the rows are staged for the head
  * that is there. Its answers decide nothing: the unit decides again at its own head. A head that moved in between is
  * no longer the request's expected revision, so the unit then refuses `conflict` (or answers the receipt that a
  * racing repeat of the request left), and what was staged stays unnamed; the design's "stages again" has no case
  * here. Both admission and commit read the owner's indexing preference. Upload attempts (`upload-busy`) are
  * not built here (slice A6). */
private[clickhouse] object Ingest {
  import ChronicleKinds.*
  import Ingested.*
  /** The last revision a source can have: a revision is an `Int`. */
  val MaxRevision: Int = Int.MaxValue
  val RevisionLimit: String = s"a source has at most $MaxRevision revisions"
  /** The jobs of a source that a unit reads with the source's rows; a source that has more is asked for its unfinished
    * jobs by a statement of its own ([[unfinished]]). */
  val JobPage = 64
  /** The most unfinished jobs of one source that a head switch ends in its unit: one for each revision and profile that
    * a claim still holds or that waits, which is a few. */
  val UnfinishedJobs = 1000
  /** The owner's effective choice and its epoch in the unit. */
  final case class Indexing(allowed: Boolean, epoch: Long)

  /** What `request` (with the digest `digest` of its payload; `snapshot` as it is stored) meets at the unit's head, as
    * `owner`'s ingest under the source key `key`. `hint`: the source a caller expects the key to name, whose rows are
    * then read in the same statement as the owner's; without one, or when the key names another source, they are a
    * second statement. `revision`: whether the head revision's row is read, which the staging needs and the unit does
    * not. `jobs`: whether the source's unfinished jobs are read. */
  def read(view: ReadView, catalog: IndexProfileCatalog, policy: ponygirls.auth.IndexingPolicy, limits: StorageLimits, owner: String, key: String, request: IngestRequest, snapshot: IngestRequest, digest: String,
    hint: Option[UUID], revision: Boolean, jobs: Boolean): Ingested = {
    def about(source: UUID): (Vector[(String, String)], Vector[KeyRange]) = (Vector(Src.name -> Src.key(source), Receipt.name -> ReceiptRow.key(source, request.requestId),
      SrcBy.name -> SrcBy.key(owner, source)) ++ Option.when(revision && request.expectedRevision >= 1)(Rev.name -> RevRow.key(source, request.expectedRevision)),
      if (jobs) Vector(JobSrc.page(source)(None, JobPage)) else Vector.empty)
    val asked = hint.map(about)
    val found = Reads.all(view, Vector(User.name -> User.key(owner), Target.name -> Target.key(owner), Source.name -> SourceRow.key(owner, key), OwnerAccess.preference(owner)) ++ asked.fold(Vector.empty)(_._1),
      asked.fold(Vector.empty)(_._2))
    /** The store's own bound of a request the port admits: the row of its revision, at its longest. */
    def kept(): Unit = {
      val row = Measure.of(RevRow.row(RevRow.largest(snapshot)))
      if (row > limits.rowBytes) throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("revision-row"),
        new IllegalArgumentException(s"the revision's row of up to $row bytes is more than the ${limits.rowBytes} that this store keeps of a request without its messages and files"))
    }
    Check(found.rows(0).map(UserRow.value).exists(_.enabled), "unauthorized", "owner disabled")
    /** The owner's target, admitted as `Database.ingestTarget` admits it: a profile this deployment does not execute
      * refuses the ingest while the owner's indexing is on. */
    val indexing = OwnerAccess.indexing(found.rows(3), policy)
    def target: OwnerTarget = {
      val target = found.rows(1).map(TargetRow.value(_)._2).getOrElse(throw DomainError("internal", "missing owner target profile"))
      if (!catalog.knownProfiles(target.profile) && indexing.allowed) catalog.resolve(target.profile)
      target
    }
    found.rows(2).map(SourceRow.source) match {
      case None =>
        val admitted = target
        Check(request.expectedRevision == 0, "conflict", "expected revision mismatch; current=0")
        kept()
        Admitted(admitted, None, None, None, Vector.empty, indexing)
      case Some(source) =>
        val (rows, ranges) = if (hint.contains(source)) (found.rows.drop(4), found.ranges) else { val (keys, pages) = about(source); val again = Reads.all(view, keys, pages); (again.rows, again.ranges) }
        rows(1).map(ReceiptRow.value) match {
          case Some((bound, receipt)) =>
            Check(bound == digest, "conflict", "request ID bound to different payload")
            Replayed(receipt)
          case None =>
            val admitted = target
            val stored = rows(0).map(SrcRow.value).getOrElse {
              Check(view.get(Tombstone.name, Tombstone.key(source)).isEmpty, "gone", "source purged; use a new collector namespace to restore")
              throw DomainError("internal", "the row of a named source is missing")
            }
            Check(!stored.tombstone, "gone", "source purged; use a new collector namespace to restore")
            Check(stored.head == request.expectedRevision, "conflict", s"expected revision mismatch; current=${stored.head}")
            Check(stored.head < MaxRevision, "too-large", RevisionLimit)
            val head = Option.when(revision)(rows.lift(3).flatten.map(RevRow.value).getOrElse(throw DomainError("internal", "head revision of a live source is missing")))
            kept()
            // Before staging, no raw publication budget is needed for an unchanged raw prefix. In particular do
            // not query a long job history twice for an ingest which names no raw bytes.
            val noRaw = head.exists(previous => Content.extendable(snapshot) && previous.files.size == 1 &&
              previous.files.head.path == snapshot.files.head.path && previous.files.head.sha256 == snapshot.files.head.sha256 && previous.messages == snapshot.messages.size &&
              previous.rawState.nonEmpty && Content.hex(chronicle.MessageChain.extend(chronicle.MessageChain.initial, snapshot.messages)) == previous.chain)
            val open = if (noRaw) Vector.empty else ranges.headOption.fold(Vector.empty)(first => unfinished(view, source, first))
            Admitted(admitted, Some(stored), head, rows(2).map(SrcByRow.value), open, indexing)
        }
    }
  }
  /** The unfinished jobs of `source` in the unit's state, given the first page of its jobs: those of the page, or, where
    * the source has more jobs than a page (one for each revision it ever had), the jobs that the server selects by
    * their state, so that a head switch reads what it changes and not the source's history. */
  private def unfinished(view: ReadView, source: UUID, first: Vector[Row]): Vector[StoredJob] = if (first.size < JobPage) first.map(row => JobRows.value(JobSrc, row.body)).filter(_.unfinished) else {
    val found = view.select(SnapshotQuery(s"SELECT body FROM jobs WHERE n1 IN (${JobRows.state(JobState.Queued)}, ${JobRows.state(JobState.Running)}) ORDER BY key ASC LIMIT {most:UInt64}",
      List(SnapshotTable("jobs", JobSrc.name, JobSrc.prefix(source))), List("most" -> Parameter.Whole(UnfinishedJobs + 1L))))(_.text("body"))
    Check(found.size <= UnfinishedJobs, "internal", s"a source holds more than $UnfinishedJobs unfinished jobs")
    found.map(body => JobRows.value(JobSrc, body))
  }

  /** Reserve the ordinary switch's versions before allowing a plan to spend any of the block on raw offsets.
    * All values not yet assigned have their maximum width. Changes after this admission are the engine's to judge. */
  def rawBudget(view: ReadView, limits: StorageLimits, owner: String, key: String, request: IngestRequest, snapshot: IngestRequest,
    digest: String, admission: Admitted, source: UUID): (List[RawFiles.AtFile], Int, List[RawRange], Boolean) => Unit = {
    val next = request.expectedRevision + 1
    val ended = admission.jobs.filter(job => job.revision < next && !(job.state == JobState.Running && job.until.exists(_ > view.stamp)))
    val partials = ended.filter(_.kept).flatMap { job =>
      Partials.rest(view, job.id, view.range(PartialRow.ofJob(job.id))).map(row => Measure.deletion(row.kind, row.key))
    }
    val old = ended.flatMap(job => JobRows.rows(job.superseded.copy(kept = false)).map(Measure.of) :+ Measure.deletion(JobQ.name, JobQ.key(job.id)))
    (files, segment, ranges, hasSegment) => if (files.nonEmpty) {
      val stage = RawFiles.StageWidthPlaceholder
      val identity = files.head.plan.token.owner.scopeId
      val job = StoredJob(source, source, owner, next, admission.target.profile, JobState.Queued, 0L, source, 0, None, None, None, 0, None, 0L, admission.target.epoch,
        Some(Long.MaxValue), Some(false), 0)
      val first = Option.when(admission.source.isEmpty)(List(SourceRow.row(owner, key, source), ProducerRow.row(owner, source, request.source))).toList.flatten
      val stored = List(RevRow.row(RevRow.largest(snapshot)), SrcRow.row(StoredSource(source, owner, key, next, identity, admission.source.flatMap(_.published), tombstone = false)),
        SrcByRow.row(HeadDescription(owner, source, next, snapshot.messages.size, Some(java.time.Instant.MAX.toString), stage)),
        ReceiptRow.row(digest, IngestReceipt(request.requestId, source, next, job.id)),
        Row(JobKey.name, JobKey.key(source, next, admission.target.profile), job.id.toString, Columns.empty), JobRows.queue(job)) ++
        JobRows.rows(job) ++ first ++ Option.when(hasSegment)(SegRow.row(StoredSegment(source, identity, segment, Int.MaxValue, Int.MaxValue,
          ranges, Int.MaxValue, Int.MaxValue, Int.MaxValue, Vector.fill(ChronicleTables.SegmentTables.size)(stage))))
      if (stored.exists(row => RawFiles.maxControlLine(row) > limits.rawUnitRowJson))
        RawFiles.oversized("raw-index", s"a raw head-switch row can exceed the ${limits.rawUnitRowJson} byte control row bound")
      val (indexRows, indexBytes) = RawFiles.size(files, segment, limits.rawUnitRowJson)
      val rows = 1L + stored.size + old.size + partials.size + indexRows
      val bytes = Measure.HeaderBytes + stored.map(Measure.of).sum + old.sum + partials.sum + indexBytes
      if (rows > limits.unitRows || bytes > limits.unitBytes)
        RawFiles.oversized("raw-index", s"the raw index and head switch need up to $rows versions and $bytes bytes; a block takes ${limits.unitRows} versions and ${limits.unitBytes} bytes")
    }
  }

  /** The unit of an ingest: the request decided at the unit's head and, when it is admitted, the new head written
    * whole. `staged` is what was staged for it, for the source and the head revision that the decision must find: any
    * other source or head has refused the request before this is asked (`internal` otherwise). Returns the receipt:
    * the new one, or the one the request id was bound to meanwhile. */
  def commit(view: WriteView, catalog: IndexProfileCatalog, policy: ponygirls.auth.IndexingPolicy, limits: StorageLimits, owner: String, key: String, request: IngestRequest, snapshot: IngestRequest, digest: String,
    staged: StagedRevision): IngestReceipt = read(view, catalog, policy, limits, owner, key, request, snapshot, digest, Some(staged.source), revision = false, jobs = true) match {
    case Replayed(receipt) => receipt
    case Admitted(target, source, _, described, jobs, indexing) =>
      Check(source.forall(_.id == staged.source) && source.map(_.head) == staged.base.map(_.revision), "internal", "an ingest's rows were staged for another head")
      staged.metadata.foreach {
        case MetadataFragments.Kept(stage) => Check(described.exists(_.metadataStage == stage), "internal", "the head's description names other fragments than the ingest kept")
        case MetadataFragments.Fresh(_) => ()
      }
      val next = request.expectedRevision + 1
      // The staged rows get their names: the unit records each stage, and the block alone makes them a revision's.
      val segment = staged.segment.map(of => StoredSegment(staged.source, staged.epoch, of.number, of.first, of.messages, of.raw, of.firstRecord, of.records, of.fragments,
        of.stages.map(_.fold("")(view.record))))
      segment.zip(staged.segment).foreach { (of, prepared) =>
        prepared.rawFiles.foreach { file =>
          RawFiles.Native.name(RawFiles.Naming(view, of, file), ExtentOwner(file.plan.token.owner, file.file), file.offset, file.plan)
        }
        view.put(SegRow.row(of))
      }
      val revision = StoredRevision(staged.source, next, UUID.randomUUID(), staged.epoch, staged.segments, staged.messages, staged.records, staged.messageBytes, staged.fragments,
        staged.files, staged.chain, staged.rawState, staged.messageTime, RevRow.described(snapshot), Wire.parse(EpochWriter.envelope(snapshot)))
      // The row is within the bound that the request was admitted under: its facts are no longer than the longest.
      Check(Measure.of(RevRow.row(revision)) <= limits.rowBytes, "internal", "a revision's row is larger than its request was admitted for")
      view.put(RevRow.row(revision))
      // The head switch: the source names the new revision in the block that holds it.
      if (source.isEmpty) { view.put(SourceRow.row(owner, key, staged.source)); view.put(ProducerRow.row(owner, staged.source, request.source)) }
      view.put(SrcRow.row(StoredSource(staged.source, owner, key, next, staged.epoch, source.flatMap(_.published), tombstone = false)))
      val last = staged.messageTime.orElse(ArchiveProjection.parsedTime(snapshot.metadata.endedAt).map(_.toString)).orElse(ArchiveProjection.parsedTime(snapshot.metadata.startedAt).map(_.toString))
      view.put(SrcByRow.row(HeadDescription(owner, staged.source, next, staged.messages, last, staged.metadata.fold("") {
        case MetadataFragments.Fresh(stage) => view.record(stage)
        case MetadataFragments.Kept(stage) => stage
      })))
      // The jobs (Jobs.switched): the unfinished ones of older revisions end superseded, but a Running one whose lease
      // has not ended; the new head's job waits since, and in the class of, the predecessor that Jobs.successorOrder names.
      val (kept, ended) = jobs.filter(job => job.unfinished && job.revision < next).partition(job => job.state == JobState.Running && job.until.exists(_ > view.stamp))
      Partials.superseded(view, ended)
      def predecessors(of: Vector[StoredJob]): List[Jobs.Predecessor] =
        of.toList.map(job => Jobs.Predecessor(job.id, job.revision, job.state == JobState.Queued, ClaimRule.invalidated(job.state, job.indexingEpoch, indexing.epoch)))
      val inherited = Jobs.successorOrder(predecessors(ended), predecessors(kept)).flatMap(id => jobs.find(_.id == id))
      // A predecessor without a time or a class (a case planted it so) gives none: the new job waits from now, as fresh work.
      val job = StoredJob(UUID.randomUUID(), staged.source, owner, next, target.profile, JobState.Queued, 0L, UUID.randomUUID(), 0, None, None, None, 0, None, 0L, target.epoch,
        Some(inherited.flatMap(_.waitingSince).getOrElse(view.stamp)), Some(inherited.flatMap(_.bulk).getOrElse(false)), 0)
      JobRows.queued(view, job)
      val receipt = IngestReceipt(request.requestId, staged.source, next, job.id)
      view.put(ReceiptRow.row(digest, receipt))
      receipt
  }
}
