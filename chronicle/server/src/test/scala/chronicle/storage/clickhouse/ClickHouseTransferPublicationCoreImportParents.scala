package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, JobState as PortableState, *}
import chronicle.storage.transfer.ImportClosure.{BlockObligation, FamilyOrder}
import io.circe.Json
import java.time.Instant
import ponygirls.clickhouse.{Columns, EngineConfig, ReadView, Row, StagedTable}

/** Pair fixture only: the production Job importer is a separate unit. These shapes need neither a
  * transient range nor sub-millisecond timestamps; use the actual Job and coordinate-index rows. */
private[clickhouse] final class ClickHouseTransferPublicationCoreImportParents(owner: String, config: EngineConfig) extends ClickHouseTransferKindSeam {
  import ClickHouseTransferKindSeam.*
  import ClickHouseTransferPublicationCoreValues.{local, need}
  import chronicle.api.{JobState as NativeState}
  import ChronicleKinds.{Job, JobKey}

  val family = FamilyOrder.Work
  val kinds = Set(Logical.Job)
  val tables = Vector.empty[StagedTable]
  val groups = Map.empty[Logical, GroupLimit]

  private def stored(r: Record.Job): StoredJob = {
    def millis(t: Instant): Long = { val n = t.toEpochMilli; need(Instant.ofEpochMilli(n) == t, key(r), Refusal.InvalidRecord); n }
    need(r.transientRange.isEmpty, key(r), Refusal.InvalidRecord)
    StoredJob(r.job, r.revision.session, owner, r.revision.revision, r.profile, NativeState.parse(r.state.toString).get,
      r.fence, r.run, r.attempts, r.holdUntil.map(t => ClickHouseJobTimes.fromMillis(millis(t))), r.error, r.failureStage, r.completedWindows, r.totalWindows,
      r.indexingEpoch, 0L, r.waitingSince.map(t => JobWait.fromMillis(millis(t))), r.bulk, r.transientFailures, r.retryEpoch)
  }
  private def record(j: StoredJob): Record.Job = Record.Job(j.id, RevisionId(j.source, j.revision), j.profile, j.run,
    PortableState.valueOf(j.state.toString), j.attempts, j.fence, j.until.map(ClickHouseJobTimes.instant), j.error, j.failureStage,
    j.completed, j.total, j.retryEpoch, j.consecutive, None, j.indexingEpoch, j.waitingSince.map(_.instant), j.bulk)
  private def index(j: StoredJob): Row = Row(JobKey.name, JobKey.key(j.source, j.revision, j.profile), Job.key(j.id), Columns.empty)
  private def rows(j: StoredJob): Vector[Row] = index(j) +: (JobRows.rows(j).toVector ++ Option.when(j.unfinished)(JobRows.queue(j)))
  def stage(row: Record): NativeRow = {
    val j = stored(row.asInstanceOf[Record.Job])
    NativeRow(io.circe.parser.parse(JobRows.body(j)).toOption.get, rows(j).map(r => NativeIdentity(r.kind, r.key)))
  }
  def restore(kind: Logical, native: Json): Record = record(JobRows.value(Job, native.noSpaces))
  def cost(r: Record, in: FrozenRecord): IO[Cost] = IO(ClickHouseTransferPublicationCoreImportRows.charge(key(r), rows(stored(r.asInstanceOf[Record.Job])), config))
  def validate(in: StageView, row: Record, pos: Option[Bytes]): Option[Bytes] = None
  def coverage(in: StageView, pos: Option[Bytes]): Option[Bytes] = None
  def promote(view: ReadView, in: StageView, row: Record, pos: Option[Bytes]): Promotion = {
    val j = stored(row.asInstanceOf[Record.Job])
    Promotion(Vector.empty, (write, _) => rows(j).foreach(write.put), None, Vector.empty)
  }
  private def actual(view: ReadView): Vector[Record.Job] = {
    val cap = ClickHouseTransferPublicationCoreImport.CoreRows
    val found = view.range(Job.page()(None, cap + 1))
    val anchor = Key(Logical.Job, Vector.empty)
    need(found.size <= cap, anchor, Refusal.Limit)
    found.map { r => local(anchor) {
      val j = JobRows.value(Job, r.body)
      val k = key(record(j))
      need(rows(j).forall(p => view.get(p.kind, p.key).contains(p)), k, Refusal.MissingLink)
      record(j)
    }}.sortBy(key)(using keyOrder)
  }
  def page(view: ReadView, at: ExportWitness.Target, kind: Logical, after: Option[Cursor], bounds: Bounds): Page = {
    val all = actual(view).filter(r => after.forall(c => keyOrder.lt(c.position.asInstanceOf[CursorPosition.Keyset].last, key(r))))
    val rows = all.take(bounds.records)
    val page = Page(rows, Option.when(rows.size < all.size)(Cursor(kind, at.snapshot, CursorPosition.Keyset(key(rows.last)))))
    page.check(kind, after, at.snapshot, bounds)
    page
  }
  def productBlock(view: ReadView, at: ExportWitness.Target, o: BlockObligation, n: Long): Bytes = throw TransferFailure(Refusal.InvalidBytes, Some(o.parent.kind))
  def checkProducts(view: ReadView, at: ExportWitness.Target, pos: Option[Bytes], bounds: Bounds): Option[Bytes] = { actual(view); None }
}
