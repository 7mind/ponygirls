package chronicle.storage.mongodb

import chronicle.{DomainError, IndexingStage, JobRecord, QueueRow, QueueSnapshot, StorePart}
import java.util.UUID
import chronicle.api.UploadPhase
import ponygirls.mongodb.{Query, ReadUnit}
import scala.concurrent.duration.FiniteDuration

/** What the cases of jobs arrange and read of this store beside its ports (`ContractStore`, `QueueHooks`): a job's
  * row of the queue, read and planted; the jobs of the queue's snapshot; a job's record and the stage of its last
  * failure; and the store's time moved forward for the leases and the holds. Each reads and writes through the
  * storage's own units and through [[JobDocs]], the one place that writes a job, so that a planted job's order keys
  * and costs follow. What a case reads of a job's annotation ledger and of its accepted work is
  * [[MongoCheckpointHooks]]'. The owners of the queue's snapshot, the owners' targets and the faults are the store's
  * own (`MongoContractStore`). */
trait MongoJobHooks extends MongoCheckpointHooks {
  protected def storage: MongoStorage
  private def stored(unit: ReadUnit, job: UUID): StoredJob = JobDocs.get(unit, job).getOrElse(throw new NoSuchElementException(s"no job $job"))
  private def row(job: StoredJob): QueueRow =
    QueueRow(job.state, job.attempts, job.fence, job.until, job.indexingEpoch, job.waitingSince, job.bulk, job.total, job.completed, job.error, job.consecutive)
  /** The jobs of the queue, every job of the store, with their sources' owners, heads and tombstones, in the unit's
    * state, for the queue's snapshot (`MongoContractStore.queue`). */
  protected def queued(unit: ReadUnit): List[QueueSnapshot.Row] = {
    val jobs = JobDocs.read(unit, Query.all)
    val sources = Sources.all(unit, jobs.map(_.source).distinct)
    jobs.toList.map { job =>
      val source = sources.getOrElse(job.source, throw new NoSuchElementException(s"no source ${job.source} of the job ${job.id}"))
      QueueSnapshot.Row(job.ruled, source.owner, source.head, source.tombstone)
    }
  }
  def queueRow(job: UUID): QueueRow = storage.reading(unit => row(stored(unit, job)))
  /** The job written as `change` makes its row of the row as a unit reads it. `change` runs outside any unit, since
    * a case's change may itself read the store (its clock): the row is read in one unit and written in the next,
    * over the job as that unit finds it. A case plants while nothing else changes its jobs. */
  def plant(job: UUID)(change: QueueRow => QueueRow): Unit = {
    val planted = change(queueRow(job))
    storage.writing { unit =>
      JobDocs.put(unit, stored(unit, job).copy(state = planted.state, attempts = planted.attempts, fence = planted.fence, until = planted.until, indexingEpoch = planted.indexingEpoch,
        waitingSince = planted.waitingSince, bulk = planted.bulk, total = planted.total, completed = planted.completed, error = planted.error, consecutive = planted.consecutive))
    }
  }
  def job(id: UUID): JobRecord = storage.reading { unit => val kept = stored(unit, id); JobRecord(kept.state, kept.attempts, kept.error, kept.failureStage, kept.consecutive, kept.until) }
  def failureStage(job: UUID): Option[IndexingStage] = storage.reading(unit => stored(unit, job).failureStage)
  /** The server's clock runs on by itself and cannot be moved: every stored end of a lease or a hold moves back by
    * `duration` instead, as on PostgreSQL, in one unit. No key of an index holds such an end. */
  def advance(duration: FiniteDuration): Unit = storage.writing { unit =>
    UploadRows.attempts.in(unit).all(Query.all).foreach { row =>
      val id = UUID.fromString(row.getString("_id").getValue)
      val a = UploadRows.get(unit, id).getOrElse(throw DomainError("test", "no such upload attempt"))
      UploadRows.put(unit, a.copy(expires = if (a.phase == UploadPhase.Open) a.expires.minusNanos(duration.toNanos) else a.expires,
        ended = a.ended.map(_.minusNanos(duration.toNanos))))
    }
    JobDocs.read(unit, Query.all).filter(job => job.until.nonEmpty || job.prefix.exists(_.until.nonEmpty)).foreach { job =>
      val prefix = job.prefix.map(p => p.copy(until = p.until.map(_.minusNanos(duration.toNanos))))
      JobDocs.put(unit, job.copy(until = job.until.map(_.minusNanos(duration.toNanos)), prefix = prefix))
    }
  }
}
object MongoJobHooks {
  /** The parts of the archive that this concern has built (`MongoAdapter.parts`): the jobs, with both parts of the
    * concern (the queue, the claims and the records; the ledger and the accepted work). */
  val parts: Set[StorePart] = Set(StorePart.Jobs)
}
