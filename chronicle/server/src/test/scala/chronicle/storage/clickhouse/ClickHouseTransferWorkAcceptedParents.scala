package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{EpochWriter, MessageChain, ResumableSha256, Uploads, Wire}
import chronicle.api.{IngestRequest, RawFile}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import chronicle.storage.transfer.Manifest.{Kind as Logical, *}
import io.circe.Json
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{EngineConfig, ReadView, Row, StagedTable, WriteView}

/** Delete when Archive and Job are composed. These parents support one empty epoch for the archived job,
  * and use the ordinary source/revision, job/key/queue codecs rather than echoing fixture rows. */
private[clickhouse] object ClickHouseTransferWorkAcceptedParents {
  import ClickHouseTransferKindSeam.*
  val ArchiveKinds = Set(Logical.Source, Logical.Revision, Logical.Origin)
  private val Empty = Digest.hash(Vector.empty)
  private val EmptyPrefix = Prefix(0, 0, 0L, 0L, 0L, ResumableSha256().state.toVector, Digest(MessageChain.initial.toVector), None)
  private val EmptyFile = "empty.jsonl"
  private val SmallSlice = 16
  def empty(r: IngestRequest): IngestRequest = r.copy(messages = Nil, digest = Empty.hex, files = List(RawFile(EmptyFile, Empty.hex, "")))
  def archive(owner: String, request: IngestRequest, session: UUID): Vector[Record] = {
    val origin = ArchiveOrigin.Epoch(UUID.randomUUID())
    Vector(Record.Source(session, owner, Uploads.sourceKey(request.source), 1, None, false),
      Record.Revision(RevisionId(session, 1), UUID.randomUUID(), origin, Some(Empty.hex),
        Value.SemanticJson(Wire.parse(EpochWriter.envelope(request))), Some(EmptyPrefix), 0, 1),
      Record.Origin(origin, session, Some(EmptyFile), 0, 0))
  }
  private def bad(kind: Logical): Nothing = throw TransferFailure(Refusal.InvalidRecord, Some(kind))
  private def smallPage(rows: Vector[Record], kind: Logical, at: ExportWitness.Target, after: Option[Cursor], bounds: Bounds): Page = {
    after.foreach(_.check(kind, at.snapshot)); require(rows.size <= SmallSlice)
    val last = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
    val all = rows.sortBy(key)(using keyOrder).filter(r => last.forall(keyOrder.lt(_, key(r))))
    val page = all.take(bounds.records)
    Page(page, Option.when(page.size < all.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(page.last)))))
  }
  private def json(s: String) = Json.fromString(s)
  private def num(n: Long) = Json.fromLong(n)
  private def epoch(a: ArchiveOrigin): UUID = a match { case ArchiveOrigin.Epoch(id) => id; case _ => bad(Logical.Origin) }
  private def at(view: StageView, k: Key): Record = view.get(Link.Exact(k)).getOrElse(bad(k.kind))

  final class Archive extends ClickHouseTransferKindSeam {
    val family = FamilyOrder.Archive
    val kinds = ArchiveKinds
    val tables = Vector.empty[StagedTable]
    val groups = Map.empty[Logical, GroupLimit]
    def stage(r: Record): NativeRow = {
      val data = r match {
        case s: Record.Source if s.published.isEmpty && !s.tombstone =>
          Vector(json(s.session.toString), json(s.owner), json(s.sourceKey), num(s.revision))
        case s: Record.Revision if s.prefix.contains(EmptyPrefix) && s.messages == 0 && s.files == 1 && s.digest.contains(Empty.hex) =>
          val Value.SemanticJson(env) = s.envelope: @unchecked
          Vector(json(s.id.session.toString), num(s.id.revision), json(s.binding.toString), json(epoch(s.origin).toString), env)
        case s: Record.Origin if s.rawPath.contains(EmptyFile) && s.messageEnd == 0 && s.recordEnd == 0 =>
          Vector(json(epoch(s.id).toString), json(s.session.toString))
        case _ => bad(r.kind)
      }
      NativeRow(Json.fromValues(data), Vector.empty)
    }
    def restore(kind: Logical, doc: Json): Record = {
      val fields = doc.asArray.getOrElse(bad(kind))
      def t(i: Int) = fields(i).asString.getOrElse(bad(kind))
      def id(i: Int) = UUID.fromString(t(i))
      def n(i: Int) = fields(i).asNumber.flatMap(_.toInt).getOrElse(bad(kind))
      kind match {
        case Logical.Source => Record.Source(id(0), t(1), t(2), n(3), None, false)
        case Logical.Revision => Record.Revision(RevisionId(id(0), n(1)), id(2), ArchiveOrigin.Epoch(id(3)), Some(Empty.hex),
          Value.SemanticJson(fields(4)), Some(EmptyPrefix), 0, 1)
        case Logical.Origin => Record.Origin(ArchiveOrigin.Epoch(id(0)), id(1), Some(EmptyFile), 0, 0)
        case _ => bad(kind)
      }
    }
    def cost(row: Record, in: FrozenRecord): IO[Cost] = IO.pure(testCost(row, 4))
    def validate(v: StageView, r: Record, pos: Option[Bytes]): Option[Bytes] = None
    def coverage(v: StageView, pos: Option[Bytes]): Option[Bytes] = None
    def promote(v: ReadView, staged: StageView, row: Record, pos: Option[Bytes]): Promotion = {
      val rows = row match {
        case s: Record.Source =>
          val id = Key(Logical.Revision, Vector(Part.Id(s.session), Part.Num(s.revision)))
          val r = at(staged, id).asInstanceOf[Record.Revision]
          val Value.SemanticJson(env) = r.envelope: @unchecked
          val producer = ClickHouseTransferArchiveProducts.envelope(key(r), env).source
          Vector(SrcRow.row(StoredSource(s.session, s.owner, s.sourceKey, s.revision, epoch(r.origin), None, false)),
            SourceRow.row(s.owner, s.sourceKey, s.session), ProducerRow.row(s.owner, s.session, producer),
            SrcByRow.row(HeadDescription(s.owner, s.session, s.revision, r.messages, None, "")))
        case r: Record.Revision =>
          val origin = at(staged, Key(Logical.Origin, Vector(Part.Archive(r.origin)))).asInstanceOf[Record.Origin]
          val Value.SemanticJson(env) = r.envelope: @unchecked
          val file = StoredFile(origin.rawPath.get, Empty.hex, 0L)
          val base = StoredRevision(r.id.session, r.id.revision, r.binding, epoch(r.origin), 0, 0, 0, 0L, 0L, List(file),
            EmptyPrefix.messageChain.hex, Some(java.util.HexFormat.of().formatHex(EmptyPrefix.rawState.toArray)), None, 0L, env)
          Vector(RevRow.row(base.copy(described = RevRow.described(base.request))))
        case _: Record.Origin => Vector.empty
        case _ => bad(row.kind)
      }
      Promotion(Vector.empty, (write, _) => rows.foreach(write.put), None, Vector.empty)
    }
    def page(v: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
      val rows = kind match {
        case Logical.Source => v.range(SrcRow.kind.page()(None, SmallSlice + 1)).map(SrcRow.value).map { s =>
          Record.Source(s.id, s.owner, s.key, s.head, s.published.map(_.generation), s.tombstone)
        }
        case Logical.Revision | Logical.Origin => v.range(RevRow.kind.page()(None, SmallSlice + 1)).map(RevRow.value).map { r =>
          val origin = ClickHouseTransferArchiveProducts.origin(r)
          val prefix = r.rawState.map { state => Prefix(r.messages, r.records, r.files.head.bytes, r.messageBytes, r.fragments,
            java.util.HexFormat.of().parseHex(state).toVector, Digest.parse(r.chain), r.messageTime.map(Instant.parse)) }
          if (kind == Logical.Origin) Record.Origin(origin, r.source, Some(r.files.head.path), r.messages, r.records)
          else Record.Revision(RevisionId(r.source, r.revision), r.binding, origin, Some(r.request.digest),
            Value.SemanticJson(r.envelope), prefix, r.messages, r.files.size)
        }
        case _ => bad(kind)
      }
      smallPage(rows, kind, at, after, bounds)
    }
    def productBlock(unit: ReadView, at: ExportWitness.Target, ob: BlockObligation, offset: Long): Bytes = bad(Logical.ValueBlock)
    def checkProducts(unit: ReadView, at: ExportWitness.Target, after: Option[Bytes], bounds: Bounds): Option[Bytes] = None
  }

  private def testCost(row: Record, changes: Int): Cost = {
    val room = 6L * encode(row).size + 8L * Measure.HeaderBytes
    Cost(changes, room, room, 0, 0, Vector.empty, 0, Set.empty, 0)
  }
  private def nativeJob(row: Record.Job, owner: String, epoch: Long): StoredJob = {
    require(row.transientRange.isEmpty)
    def milli(time: Instant): Long = { require(Instant.ofEpochMilli(time.toEpochMilli) == time); time.toEpochMilli }
    StoredJob(row.job, row.revision.session, owner, row.revision.revision, row.profile, chronicle.api.JobState.parse(row.state.toString).get,
      row.fence, row.run, row.attempts, row.holdUntil.map(t => ClickHouseJobTimes.fromMillis(milli(t))), row.error, row.failureStage, row.completedWindows, row.totalWindows,
      row.indexingEpoch, epoch, row.waitingSince.map(t => JobWait.fromMillis(milli(t))), row.bulk, row.transientFailures, row.retryEpoch)
  }
  private def logicalJob(j: StoredJob): Record.Job = new Record.Job(j.id, RevisionId(j.source, j.revision), j.profile, j.run,
    JobState.valueOf(j.state.toString), j.attempts, j.fence, j.until.map(ClickHouseJobTimes.instant), j.error, j.failureStage,
    j.completed, j.total, j.retryEpoch, j.consecutive, None, j.indexingEpoch, j.waitingSince.map(_.instant), j.bulk)

  final class Work(config: EngineConfig, bounds: Bounds) extends ClickHouseTransfer.FrozenAdmission {
    private val work = new ClickHouseTransferWorkAccepted(config, bounds)
    export work.{family, tables, groups, coverage, productBlock, checkProducts}
    val kinds = work.kinds + Logical.Job
    def stage(row: Record): NativeRow = row match {
      case r: Record.Job => NativeRow(json(JobRows.body(nativeJob(r, "", 0L))), Vector.empty)
      case _ => work.stage(row)
    }
    def restore(kind: Logical, doc: Json): Record =
      if (kind == Logical.Job) logicalJob(JobRows.value(JobRows.kind, doc.asString.getOrElse(bad(kind)))) else work.restore(kind, doc)
    def admitFrozen(s: ExportView, m: SealedManifest): IO[ClickHouseTransfer.FrozenPlan] = work.admitFrozen(s, m).map { plan =>
      new ClickHouseTransfer.FrozenPlan {
        def cost(row: Record, in: FrozenRecord): IO[Cost] = if (row.kind == Logical.Job) IO.pure(testCost(row, 5)) else plan.cost(row, in)
        override def finish: IO[Unit] = plan.finish
      }
    }
    def cost(row: Record, in: FrozenRecord): IO[Cost] = work.cost(row, in)
    def validate(view: StageView, row: Record, pos: Option[Bytes]): Option[Bytes] =
      if (row.kind == Logical.Job) None else work.validate(view, row, pos)
    def promote(v: ReadView, staged: StageView, row: Record, pos: Option[Bytes]): Promotion = row match {
      case r: Record.Job =>
        val src = v.get(SrcRow.kind.name, SrcRow.kind.key(r.revision.session)).map(SrcRow.value).getOrElse(bad(r.kind))
        val t = v.get(TargetRow.kind.name, TargetRow.kind.key(src.owner)).map(TargetRow.checked).getOrElse(bad(r.kind))._2
        val j = nativeJob(r, src.owner, t.epoch)
        val apply: WriteView => Unit = if (j.unfinished) JobRows.queued(_, j) else JobRows.ended(_, j)
        Promotion(Vector.empty, (view, _) => apply(view), None, Vector.empty)
      case _ => work.promote(v, staged, row, pos)
    }
    def page(v: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page =
      if (kind == Logical.Job) smallPage(v.range(JobRows.kind.page()(None, SmallSlice + 1)).map(r => logicalJob(JobRows.value(JobRows.kind, r.body))),
        kind, at, after, bounds) else work.page(v, at, kind, after, bounds)
  }
}
