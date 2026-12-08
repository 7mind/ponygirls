package chronicle.storage.mongodb

import chronicle.{Claim, FailureRecord, IndexingStage, Jobs, ProviderFailure, ProviderOutcome, SessionArchive, TransientOutcome}
import chronicle.api.JobState
import java.time.Instant
import ponygirls.mongodb.WriteUnit
import scala.concurrent.duration.Deadline

/** The records of a claimed attempt's failure (`SessionArchive`: `fail`, `holdTransient`, `holdProvider`), each the
  * work of one unit after the claim's authority was read ([[Authority]]). What a record decides is `FailureRecord`'s:
  * this object reads the facts from the unit's documents and applies the answer. A record is written only for a claim
  * that is current at the unit's judging instant; it keeps the job's fence, so a record whose caller did not learn of
  * it is found again under the claim's fence and run, and answered, not written twice. The end of a hold is the
  * unit's reading of the store's clock and the delay: a hold is the store's state, and no process's clock is in it.
  *
  * `superseded`, in each: how the unit ends a job of an older revision superseded ([[ClaimUnits.supersede]]). */
private[mongodb] object Records {
  /** Parks the job of a claim that its owner's indexing no longer admits: Queued at once under a new fence, or ended
    * superseded under a newer head, the claim's attempt given back, whatever its lease; whether the claim still held
    * the job. */
  def park(unit: WriteUnit, standing: Standing, superseded: StoredJob => Unit): Boolean = (for { head <- standing.head; job <- standing.held } yield (job, head)).exists { (job, head) =>
    val refunded = job.copy(attempts = job.attempts - 1)
    if (head > standing.claim.revision) superseded(refunded)
    else JobDocs.put(unit, refunded.copy(state = JobState.Queued, until = None, fence = job.fence + 1, completed = 0, total = None))
    true
  }
  def fail(unit: WriteUnit, standing: Standing, code: String, stage: Option[IndexingStage], superseded: StoredJob => Unit): Unit =
    if (standing.targeted && !standing.admitted) { park(unit, standing, superseded); () } else standing.current.foreach { (job, head) =>
      FailureRecord.failure(standing.claim.revision, head, job.attempts, code) match {
        case FailureRecord.Failure.Superseded => superseded(job)
        case decided =>
          val queued = decided == FailureRecord.Failure.Queued
          JobDocs.put(unit, job.copy(state = if (queued) JobState.Queued else JobState.Failed, until = None, error = Some(code.take(JobDocs.ErrorChars)), failureStage = stage, consecutive = 0,
            completed = if (queued) 0 else job.completed, total = if (queued) None else job.total))
      }
    }
  /** A record of the claim's attempt with `code` that committed although its caller did not learn so: the job still
    * stands under the claim's fence and run as the record left it, held (`held`: its count of failures and the
    * hold's end) or Failed (`failed`: its count), so the record is answered, not written again. */
  private def recorded[A](standing: Standing, code: String)(held: (Int, Instant) => A, failed: Int => A): Option[A] = standing.standing.filter(_.error.contains(code)).flatMap { job =>
    (job.state, job.until) match {
      case (JobState.Queued, Some(end)) => Some(held(job.consecutive, end))
      case (JobState.Failed, _) => Some(failed(job.consecutive))
      case _ => None
    }
  }
  def holdTransient(unit: WriteUnit, standing: Standing, stage: Option[IndexingStage], progressed: => Boolean, superseded: StoredJob => Unit): TransientOutcome = standing.current match {
    case None => recorded[TransientOutcome](standing, Jobs.transientCode)(TransientOutcome.Held(_, _), TransientOutcome.Exhausted(_)).getOrElse(TransientOutcome.Ended)
    case Some((job, head)) =>
      def recorded(consecutive: Int): StoredJob = job.copy(attempts = job.attempts - 1, error = Some(Jobs.transientCode), failureStage = stage, consecutive = consecutive)
      FailureRecord.transient(standing.claim.revision, head, job.consecutive, progressed) match {
        case FailureRecord.Transient.Superseded => superseded(job); TransientOutcome.Ended
        case FailureRecord.Transient.Exhausted(consecutive) =>
          JobDocs.put(unit, recorded(consecutive).copy(state = JobState.Failed, until = None))
          TransientOutcome.Exhausted(consecutive)
        case FailureRecord.Transient.Held(consecutive, delay) =>
          val end = unit.now.plusNanos(delay.toNanos)
          JobDocs.put(unit, recorded(consecutive).copy(state = JobState.Queued, until = Some(end), completed = 0, total = None))
          TransientOutcome.Held(consecutive, end)
      }
  }
  def holdProvider(unit: WriteUnit, standing: Standing, failure: ProviderFailure, progressed: => Boolean, superseded: StoredJob => Unit): ProviderOutcome = {
    val code = failure.code.take(JobDocs.ErrorChars)
    if (standing.targeted && !standing.admitted) { if (park(unit, standing, superseded)) ProviderOutcome.Parked else ProviderOutcome.Ended } else standing.current match {
      case None => recorded[ProviderOutcome](standing, code)(ProviderOutcome.Held(_, _), ProviderOutcome.Failed(_, None)).getOrElse(ProviderOutcome.Ended)
      case Some((job, head)) =>
        def recorded(consecutive: Int, refund: Int): StoredJob = job.copy(attempts = job.attempts - refund, error = Some(code), failureStage = Some(failure.stage), consecutive = consecutive)
        FailureRecord.provider(standing.claim.revision, head, job.attempts, job.consecutive, progressed, failure) match {
          case FailureRecord.Provider.Failed(consecutive, limit, refund) =>
            JobDocs.put(unit, recorded(consecutive, refund).copy(state = JobState.Failed, until = None))
            ProviderOutcome.Failed(consecutive, Some(limit))
          case FailureRecord.Provider.Superseded => superseded(job); ProviderOutcome.Ended
          case FailureRecord.Provider.Held(consecutive, delay, refund) =>
            val end = unit.now.plusNanos(delay.toNanos)
            JobDocs.put(unit, recorded(consecutive, refund).copy(state = JobState.Queued, until = Some(end), completed = 0, total = None))
            ProviderOutcome.Held(consecutive, end)
        }
    }
  }
}

/** `fail`, `holdTransient` and `holdProvider` of `SessionArchive`, each one unit. A hold's unit is a try that its
  * deadline bounds ([[StorageUnits.within]]): refused before it begins when the deadline has passed, and otherwise
  * answered, or cut with an unknown outcome while the unit goes on to its end; the same call made again runs after
  * it and answers the record that it finds. */
private[mongodb] trait FailureRecords extends SessionArchive with ClaimUnits {
  def fail(claim: Claim, code: String): Unit = failed(claim, code, None)
  def fail(claim: Claim, code: String, stage: IndexingStage): Unit = failed(claim, code, Some(stage))
  private def failed(claim: Claim, code: String, stage: Option[IndexingStage]): Unit =
    unit(Units.Fail)(unit => Records.fail(unit, standing(unit, claim), code, stage, job => supersede(unit, Seq(job))))
  def holdTransient(claim: Claim, stage: Option[IndexingStage], deadline: Deadline): TransientOutcome =
    within(deadline, Units.HoldTransient)(unit => Records.holdTransient(unit, standing(unit, claim), stage, MongoAttempt.of(claim).progressed, job => supersede(unit, Seq(job))))
  def holdProvider(claim: Claim, failure: ProviderFailure, deadline: Deadline): ProviderOutcome =
    within(deadline, Units.HoldProvider)(unit => Records.holdProvider(unit, standing(unit, claim), failure, MongoAttempt.of(claim).progressed, job => supersede(unit, Seq(job))))
}
