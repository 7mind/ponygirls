package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{ReadView, SnapshotQuery, SnapshotTable}
import scala.concurrent.duration.FiniteDuration

trait ClickHouseJobHooks { self: ClickHouseStore =>
  /** The live jobs with their sources and the users as owners, each with its target and indexing choice, at one head. */
  def queue: QueueSnapshot = storage.reading { view =>
    val targets = Users.rest(view, TargetRow.kind, view.range(TargetRow.kind.page()(None, Users.PageRows))).map(TargetRow.value).toMap
    val users = Users.all(view)
    val preferences = OwnerAccess.preferences(view, users.map(_.id), storage.indexingPolicy)
    val owners = users.flatMap(user => targets.get(user.id).map { target =>
      val choice = preferences(user.id)
      user.id -> QueueSnapshot.Owner(user.id, user.enabled, target.profile, target.epoch, choice.allowed, choice.epoch)
    })
    val sources = Users.rest(view, SrcRow.kind, view.range(SrcRow.kind.page()(None, Users.PageRows))).map(SrcRow.value).map(source => source.id -> source).toMap
    val jobs = Users.rest(view, JobRows.kind, view.range(JobRows.kind.page()(None, Users.PageRows))).map(row => JobRows.value(JobRows.kind, row.body))
    def instant(milliseconds: Long): Instant = Instant.ofEpochMilli(milliseconds)
    QueueSnapshot(instant(view.stamp), jobs.toList.flatMap { job =>
      val source = sources.get(job.source)
      if (source.isEmpty) {
        val tombstone = ChronicleKinds.Tombstone
        Check(view.get(tombstone.name, tombstone.key(job.source)).nonEmpty, "test", "job has no source or tombstone")
      }
      source.map(head => QueueSnapshot.Row(job.ruled, head.owner, head.head, head.tombstone))
    }, owners.toMap, Claims.textOrder)
  }

  // Jobs (slice A2): what a case reads and arranges of the queue, the ledger and the accepted work, through the
  // storage's own rows.
  private def instant(us: Long): Instant = ClickHouseJobTimes.instant(us)
  private[clickhouse] def stored(view: ReadView, job: UUID): StoredJob =
    view.get(JobRows.kind.name, JobRows.kind.key(job)).map(row => JobRows.value(JobRows.kind, row.body)).getOrElse(throw new NoSuchElementException(s"no job $job"))
  private def stage(job: StoredJob): Option[IndexingStage] = job.failureStage.map(IndexingStage.valueOf)
  private def queueRow(row: StoredJob): QueueRow =
    QueueRow(row.state, row.attempts, row.fence, row.until.map(instant), row.indexingEpoch, row.waitingSince.map(_.instant), row.bulk, row.total, row.completed, row.error, row.consecutive)
  def queueRow(job: UUID): QueueRow = storage.reading { view =>
    val row = stored(view, job)
    val byOwner = ChronicleKinds.JobBy
    val live = view.select(SnapshotQuery("SELECT key FROM jobs", List(SnapshotTable("jobs", byOwner.name, byOwner.key(row.owner, job))), Nil))(_.text("key"))
    if (live.isEmpty) throw new NoSuchElementException(s"no job $job")
    queueRow(row)
  }
  /** The job's rows written as `change` makes them of the row as one unit reads it, through the one place that writes a
    * job: the queue's row follows. */
  def plant(job: UUID)(change: QueueRow => QueueRow): Unit = storage.writing { view =>
    val kept = stored(view, job); val row = change(queueRow(kept))
    JobRows.put(view, kept.copy(state = row.state, attempts = row.attempts, fence = row.fence, until = row.until.map(ClickHouseJobTimes.micros), indexingEpoch = row.indexingEpoch,
      waitingSince = row.waitingSince.map(t => if (t.getNano % 1000000 == 0) JobWait.fromMillis(t.toEpochMilli) else JobWait.fromMicros(ClickHouseJobTimes.micros(t))), bulk = row.bulk, total = row.total, completed = row.completed, error = row.error, consecutive = row.consecutive))
  }
  def job(id: UUID): JobRecord = storage.reading { view => val row = stored(view, id); JobRecord(row.state, row.attempts, row.error, stage(row), row.consecutive, row.until.map(instant)) }
  def failureStage(job: UUID): Option[IndexingStage] = storage.reading(view => stage(stored(view, job)))
  /** The server's clock runs on by itself and cannot be moved: every stored end of a lease or a hold moves back by
    * `duration` instead, as on PostgreSQL. A job's rows are written through the one place that writes them. */
  def advance(duration: FiniteDuration): Unit = storage.writing { view =>
    Users.rest(view, JobRows.kind, view.range(JobRows.kind.page()(None, Users.PageRows))).map(row => JobRows.value(JobRows.kind, row.body))
      .filter(job => job.until.nonEmpty || job.prefix.exists(_.until.nonEmpty)).foreach { job =>
        def earlier(us: Long): Long = Math.subtractExact(us, duration.toMicros)
        val prefix = job.prefix.map(p => p.copy(until = p.until.map(ms => Math.subtractExact(ms, duration.toMillis))))
        JobRows.put(view, job.copy(until = job.until.map(earlier), prefix = prefix))
      }
  }
  private def target(view: ReadView, owner: String): OwnerTarget =
    view.get(TargetRow.kind.name, TargetRow.kind.key(owner)).map(TargetRow.value(_)._2).getOrElse(throw new NoSuchElementException(s"no target of $owner"))
  def targetEpoch(owner: String, epoch: Long): Unit = storage.writing(view => view.put(TargetRow.row(owner -> target(view, owner).copy(epoch = epoch))))
  def retarget(owner: String, profile: String): Unit = storage.writing(view => view.put(TargetRow.row(owner -> OwnerTarget(profile, target(view, owner).epoch + 1))))
}
