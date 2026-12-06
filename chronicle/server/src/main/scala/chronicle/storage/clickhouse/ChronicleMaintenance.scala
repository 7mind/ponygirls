package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{GenerationRows, StorageMaintenance}
import java.util.UUID
import ponygirls.clickhouse.{Columns, KeyRange, Parameter, ReadLimits, ReadView, Row, SnapshotQuery, SnapshotTable, WriteView}

/** What publications leave to remove, removed in bounded units (`SessionArchive.retire`; `sweepStaged` and `retire`
  * of `StorageMaintenance`; the design's 2.4, Retirement, and 3.1). Every removal here is a logical delete or a
  * rewrite of a row of `control`: the rows are absent from the unit's slot on, and what they named is unnamed. The
  * bytes are the engine's collection's, which is not run here: the superseded versions and the tombstones of the
  * rows this deletes, and the staged rows of the stages that no row names any more (the passages, spans, Context
  * spans, pieces and vectors of a deleted staged generation; the vectors of a replaced lineage).
  *
  * '''Bounded.''' A unit changes at most `bound` rows of recorded parts, and one row more to end its entry; a pass
  * makes as many units as its work needs, each a unit of its own in the writers' queue, so that no writer waits for
  * more than one of them. A unit decides at its own head: it reads its entry again, and a sweep reads the staged
  * generation and its job again, so that it and a writer of the same job take effect one after the other.
  *
  * '''What is removed.'''
  *  - Of a staged generation that was deleted (`staged`): the rows of its recorded parts (`ch.batch`), which no
  *    reader could reach: no segment of a published version names a staged generation as an origin.
  *  - Of a staged generation that was deleted, also its changes of its lineage's tag counts (`ch.gcount`).
  *  - Of a lineage that a root's switch replaced (`lineage`): its tag counts (`ch.ltag`), which were its latest
  *    version's and which no reader reads (a search reads `ch.pubtag` of what is published), and the names of its
  *    vectors' stages (`s2` of its parts of pieces). Its pieces, passages and spans stay: a view of a replaced generation reads as before. A lineage whose
  *    version is the source's published generation again keeps its vectors.
  * Not removed, and stated so: the vectors of the pieces that a later version of a lineage wrote again lie in
  * stages that also hold vectors the lineage's latest version reads, so their stages keep their names until the
  * lineage is replaced. */
private[clickhouse] final class Retiring(storage: StorageUnits, bound: Int) {
  import ChronicleKinds.*
  require(bound >= 1, "a unit of the maintenance changes at least one row")
  /** Entries read by one statement. */
  private val Page = 1000
  private def entries(prefix: String): Vector[Retirement] = storage.reading { view =>
    val rows = Vector.newBuilder[Row]
    var last = view.range(KeyRange(Retire.name, prefix, None, Page, reverse = false))
    rows ++= last
    while (last.size == Page) { last = view.range(KeyRange(Retire.name, prefix, Some(last.last.key), Page, reverse = false)); rows ++= last }
    rows.result().map(RetireRow.value)
  }
  private def complete(entry: Retirement): Unit = while (storage.unit(Units.Retire)(step(_, entry))) {}
  /** The entries of one source of the kind `what`, each completed. */
  def left(source: UUID, what: String): Unit = entries(Retire.prefix(source, what)).foreach(complete)
  /** The entries of every source of the kind `what`, each completed. */
  def all(what: String): Unit = entries("").filter(_.what == what).foreach(complete)

  /** One unit of an entry: whether another is to follow. */
  def step(view: WriteView, entry: Retirement): Boolean = view.get(Retire.name, RetireRow.key(entry)).nonEmpty && {
    val more = entry.what match {
      case RetireRow.Staged =>
        // With its recorded parts go the staged generation's changes of its lineage's tag counts.
        val ranges = view.getAll(Nil, Points.kinds.map(kind => KeyRange(Batch.name, BatchRow.of(entry.lineage, kind, entry.id), None, bound, reverse = false)) :+
          GCount.page(entry.id)(None, bound)).ranges
        val rows = ranges.flatten.take(bound)
        rows.foreach(row => view.delete(row.kind, row.key))
        ranges.map(_.size).sum > rows.size || ranges.exists(_.size == bound)
      case _ =>
        // The names of a lineage's vectors go only in a unit that reads the source's published generation off that
        // lineage. So a snapshot that shows them gone shows the moved pointer, which a publication's read of its
        // parent asks before it reads a name (Publication, "The parent's rows").
        val found = view.getAll(Vector(Src.name -> Src.key(entry.source)), Vector(LTag.page(entry.id)(None, bound)))
        val published = found.rows(0).map(SrcRow.value).flatMap(_.published).exists(_.lineage == entry.id)
        val named = if (published) Vector.empty else vectors(view, entry.id)
        named.foreach(batch => view.put(BatchRow.row(batch.copy(second = ""))))
        // The replaced lineage's tag counts, which no publication reads any more: as many as the unit's bound leaves.
        val counted = if (published) Vector.empty else found.ranges(0)
        val counts = counted.take(bound - named.size)
        counts.foreach(row => view.delete(LTag.name, row.key))
        named.size == bound || counts.size < counted.size || counted.size == bound
    }
    if (!more) view.delete(Retire.name, RetireRow.key(entry))
    more
  }
  /** The recorded parts of pieces of `lineage` that still name the stage of their vectors, at most `bound`. */
  private def vectors(view: ReadView, lineage: UUID): Vector[StoredBatch] =
    view.select(SnapshotQuery("SELECT key, body, s1, s2, a1, a2 FROM parts WHERE s2 != '' ORDER BY key ASC LIMIT {most:UInt64}",
      List(SnapshotTable("parts", Batch.name, Batch.prefix(lineage, GenerationRows.Kind.Piece.sql))), List("most" -> Parameter.Whole(bound.toLong)))) { record =>
      BatchRow.value(Row(Batch.name, record.text("key"), record.text("body"), Columns.empty.copy(s1 = record.text("s1"), s2 = record.text("s2"), a1 = record.texts("a1"), a2 = record.texts("a2"))))
    }

  /** No run continues it: it is abandoned, or its job is not Queued or Running with the run that staged it. */
  private def gone(staging: StoredStaging, job: Option[StoredJob]): Boolean = staging.abandoned || !job.exists(of => of.unfinished && of.run == staging.run)
  /** `sweepStaged`: every staged generation that no run continues is deleted, each in a unit that reads it and its
    * job again and advances the security epoch; then the recorded parts of every deleted staged generation are
    * removed. */
  def sweep(): Unit = {
    val stale = storage.reading { view =>
      val staged = Users.rest(view, SGen, view.range(SGen.page()(None, Users.PageRows))).map(SGenRow.value)
      val jobs = staged.map(_.job).distinct.grouped(ReadLimits.MaxKeys).flatMap { group =>
        group.zip(view.getAll(group.map(job => Job.name -> Job.key(job)), Nil).rows).collect { case (job, Some(row)) => job -> JobRows.value(Job, row.body) }
      }.toMap
      staged.filter(staging => gone(staging, jobs.get(staging.job)))
    }
    stale.foreach(staging => storage.unit(Units.SweepStaged) { view =>
      val found = view.getAll(Vector(SGen.name -> SGenRow.key(staging.job, staging.run), Job.name -> Job.key(staging.job), Epoch.name -> SecurityKey), Nil).rows
      found(0).map(SGenRow.value).filter(current => current.generation == staging.generation && gone(current, found(1).map(row => JobRows.value(Job, row.body)))).foreach { current =>
        Publication.deleted(view, current)
        Publication.secured(view, found(2), 1)
      }
    })
    all(RetireRow.Staged)
  }
}

/** [[StorageMaintenance]] on this store. `sweepStaged` and `retire` are [[Retiring]]'s. The other steps have no
  * work on this store as it is built: there is no candidate mask to prune (the literal search reads the fragments of
  * the segments that the heads hold); no source can be purged and no upload can be opened until their slices (A5,
  * A6), so neither has left anything; and what reads cost the store is the engine's collection, which is run
  * elsewhere. A step without work succeeds and changes nothing. */
private[clickhouse] final class ClickHouseMaintenance(retiring: Retiring) extends StorageMaintenance {
  def pruneCandidates: IO[Unit] = IO.unit
  def deletePurged: IO[Unit] = IO.unit
  def sweepUploads: IO[Unit] = IO.unit
  def tune: IO[Unit] = IO.unit
  def sweepStaged: IO[Unit] = IO.blocking(retiring.sweep())
  def retire: IO[Unit] = IO.blocking(retiring.all(RetireRow.Lineage))
}
