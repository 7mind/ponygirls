package chronicle.storage.clickhouse

import chronicle.{Claim, FailureRecord, IndexingStage, Jobs, ProviderFailure, ProviderOutcome, SessionArchive, TransientOutcome}
import chronicle.api.JobState
import java.time.Instant
import ponygirls.clickhouse.WriteView
import scala.concurrent.duration.Deadline

/** The records of a claimed attempt's failure (`SessionArchive`: `fail`, `holdTransient`, `holdProvider`), each the
  * work of one unit after the claim's authority was read ([[Authority]]). What a record decides is `FailureRecord`'s:
  * this object reads the facts from the unit's rows and applies the answer. A record is written only for a claim
  * that is current at the unit's head and whose lease has not ended at its commit; it keeps the job's fence, so a
  * record whose caller did not learn of it is found again under the claim's fence and run, and answered, not written
  * twice. The end of a hold is the unit's stamp, the store's clock, and the delay: a hold is the store's state, and no
  * process's clock is in it. */
private[clickhouse] object Records {
  /** Parks the job of a claim that its owner's indexing no longer admits: Queued at once under a new fence, or ended
    * superseded under a newer head, the claim's attempt given back, whatever its lease; whether the claim still held
    * the job. */
  def park(view: WriteView, standing: Standing): Boolean = (for { head <- standing.head; job <- standing.held } yield (job, head)).exists { (job, head) =>
    val refunded = job.copy(attempts = job.attempts - 1)
    if (head > standing.claim.revision) Partials.superseded(view, Seq(refunded))
    else JobRows.put(view, refunded.copy(state = JobState.Queued, until = None, fence = job.fence + 1, completed = 0, total = None))
    true
  }
  def fail(view: WriteView, standing: Standing, code: String, stage: Option[IndexingStage]): Unit =
    if (standing.targeted && !standing.admitted) { park(view, standing); () } else standing.current.foreach { (job, head) =>
      Authority.rely(view, job)
      FailureRecord.failure(standing.claim.revision, head, job.attempts, code) match {
        case FailureRecord.Failure.Superseded => Partials.superseded(view, Seq(job))
        case decided =>
          val queued = decided == FailureRecord.Failure.Queued
          JobRows.put(view, job.copy(state = if (queued) JobState.Queued else JobState.Failed, until = None, error = Some(code.take(JobRows.ErrorChars)), failureStage = stage.map(_.toString),
            consecutive = 0, completed = if (queued) 0 else job.completed, total = if (queued) None else job.total))
      }
    }
  private def instant(us: Long): Instant = ClickHouseJobTimes.instant(us)
  def holdTransient(view: WriteView, standing: Standing, stage: Option[IndexingStage], progressed: => Boolean): TransientOutcome = standing.current match {
    // A record of this attempt that committed although its caller did not learn so: the job still stands under the
    // claim's fence and run, so it is answered, not written again.
    case None => standing.standing.collect {
      case job if job.state == JobState.Queued && job.error.contains(Jobs.transientCode) && job.until.nonEmpty => TransientOutcome.Held(job.consecutive, instant(job.until.get))
      case job if job.state == JobState.Failed && job.error.contains(Jobs.transientCode) => TransientOutcome.Exhausted(job.consecutive)
    }.getOrElse(TransientOutcome.Ended)
    case Some((job, head)) =>
      Authority.rely(view, job)
      def recorded(consecutive: Int): StoredJob = job.copy(attempts = job.attempts - 1, error = Some(Jobs.transientCode), failureStage = stage.map(_.toString), consecutive = consecutive)
      FailureRecord.transient(standing.claim.revision, head, job.consecutive, progressed) match {
        case FailureRecord.Transient.Superseded => Partials.superseded(view, Seq(job)); TransientOutcome.Ended
        case FailureRecord.Transient.Exhausted(consecutive) =>
          JobRows.put(view, recorded(consecutive).copy(state = JobState.Failed, until = None))
          TransientOutcome.Exhausted(consecutive)
        case FailureRecord.Transient.Held(consecutive, delay) =>
          val end = ClickHouseJobTimes.fromMillis(Math.addExact(view.stamp, delay.toMillis))
          JobRows.put(view, recorded(consecutive).copy(state = JobState.Queued, until = Some(end), completed = 0, total = None))
          TransientOutcome.Held(consecutive, instant(end))
      }
  }
  def holdProvider(view: WriteView, standing: Standing, failure: ProviderFailure, progressed: => Boolean): ProviderOutcome = {
    val code = failure.code.take(JobRows.ErrorChars)
    if (standing.targeted && !standing.admitted) { if (park(view, standing)) ProviderOutcome.Parked else ProviderOutcome.Ended } else standing.current match {
      case None => standing.standing.collect {
        case job if job.state == JobState.Queued && job.until.nonEmpty && job.error.contains(code) => ProviderOutcome.Held(job.consecutive, instant(job.until.get))
        case job if job.state == JobState.Failed && job.error.contains(code) => ProviderOutcome.Failed(job.consecutive, None)
      }.getOrElse(ProviderOutcome.Ended)
      case Some((job, head)) =>
        Authority.rely(view, job)
        def recorded(consecutive: Int, refund: Int): StoredJob = job.copy(attempts = job.attempts - refund, error = Some(code), failureStage = Some(failure.stage.toString), consecutive = consecutive)
        FailureRecord.provider(standing.claim.revision, head, job.attempts, job.consecutive, progressed, failure) match {
          case FailureRecord.Provider.Failed(consecutive, limit, refund) =>
            JobRows.put(view, recorded(consecutive, refund).copy(state = JobState.Failed, until = None))
            ProviderOutcome.Failed(consecutive, Some(limit))
          case FailureRecord.Provider.Superseded => Partials.superseded(view, Seq(job)); ProviderOutcome.Ended
          case FailureRecord.Provider.Held(consecutive, delay, refund) =>
            val end = ClickHouseJobTimes.fromMillis(Math.addExact(view.stamp, delay.toMillis))
            JobRows.put(view, recorded(consecutive, refund).copy(state = JobState.Queued, until = Some(end), completed = 0, total = None))
            ProviderOutcome.Held(consecutive, instant(end))
        }
    }
  }
}

/** `fail`, `holdTransient` and `holdProvider` of `SessionArchive`, each one unit. */
private[clickhouse] trait FailureRecords extends SessionArchive with ClaimUnits {
  def fail(claim: Claim, code: String): Unit = failed(claim, code, None)
  def fail(claim: Claim, code: String, stage: IndexingStage): Unit = failed(claim, code, Some(stage))
  private def failed(claim: Claim, code: String, stage: Option[IndexingStage]): Unit = leased(())(unit(Units.Fail)(view => Records.fail(view, standing(view, claim)._1, code, stage)))
  def holdTransient(claim: Claim, stage: Option[IndexingStage], deadline: Deadline): TransientOutcome = leased(TransientOutcome.Ended) {
    within(deadline, Units.HoldTransient)(view => Records.holdTransient(view, standing(view, claim)._1, stage, ClickHouseAttempt.of(claim).progressed))
  }
  def holdProvider(claim: Claim, failure: ProviderFailure, deadline: Deadline): ProviderOutcome = leased(ProviderOutcome.Ended) {
    within(deadline, Units.HoldProvider)(view => Records.holdProvider(view, standing(view, claim)._1, failure, ClickHouseAttempt.of(claim).progressed))
  }
}
