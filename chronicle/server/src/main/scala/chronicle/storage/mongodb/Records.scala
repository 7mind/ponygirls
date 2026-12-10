package chronicle.storage.mongodb

import chronicle.{Claim, FailureRecord, IndexingStage, Jobs, ProviderFailure, ProviderOutcome, SessionArchive, TransientOutcome}
import chronicle.api.JobState
import java.time.Instant
import ponygirls.mongodb.WriteUnit
import scala.concurrent.duration.Deadline

/** The records of a claimed attempt's failure (`SessionArchive`: `fail`, `holdTransient`, `holdProvider`), each the
  * work of one unit after the claim's authority was read ([[Authority]]). What a record decides is `FailureRecord`'s:
  * this object reads the facts from the unit's documents and applies the answer.
  *
  * '''A record is written only for a claim that is current at the write itself.''' The unit decides the record for
  * a claim that is current at its judging instant, and the statement that writes it judges the lease again, by the
  * server's clock at that statement ([[JobDocs.putLeased]], [[ClaimUnits.supersedeLeased]]): a lease that ends while
  * the record is made leaves the job as it was, and the record answers what it answers a claim that is no longer
  * current. That statement is the unit's first write; one that changed nothing is followed by no other, and its
  * unit ends as a unit that wrote, the store's head moved on. A parking needs no lease and is written as the unit
  * decided it.
  *
  * A record keeps the job's fence, so a record whose caller did not learn of it is found again under the claim's
  * fence and run, and answered, not written twice. The end of a hold is the unit's reading of the store's clock and
  * the delay: a hold is the store's state, and no process's clock is in it.
  *
  * `units`, in each: how the unit ends a job of an older revision superseded ([[ClaimUnits.supersede]],
  * [[ClaimUnits.supersedeLeased]]). */
private[mongodb] object Records {
  /** Parks the job of a claim that its owner's indexing no longer admits: Queued at once under a new fence, or ended
    * superseded under a newer head, the claim's attempt given back, whatever its lease; whether the claim still held
    * the job. */
  def park(units: ClaimUnits, unit: WriteUnit, standing: Standing): Boolean = (for { head <- standing.head; job <- standing.held } yield (job, head)).exists { (job, head) =>
    val refunded = job.copy(attempts = job.attempts - 1)
    if (head > standing.claim.revision) units.supersede(unit, Seq(refunded))
    else JobDocs.put(unit, refunded.copy(state = JobState.Queued, until = None, fence = job.fence + 1, completed = 0, total = None))
    true
  }
  def fail(units: ClaimUnits, unit: WriteUnit, standing: Standing, code: String, stage: Option[IndexingStage]): Unit =
    if (standing.targeted && !standing.admitted) { park(units, unit, standing); () } else standing.current.foreach { (job, head) =>
      FailureRecord.failure(standing.claim.revision, head, job.attempts, code) match {
        case FailureRecord.Failure.Superseded => units.supersedeLeased(unit, job, job); ()
        case decided =>
          val queued = decided == FailureRecord.Failure.Queued
          JobDocs.putLeased(unit, job, job.copy(state = if (queued) JobState.Queued else JobState.Failed, until = None, error = Some(code.take(JobDocs.ErrorChars)), failureStage = stage,
            consecutive = 0, completed = if (queued) 0 else job.completed, total = if (queued) None else job.total))
          ()
      }
    }
  /** A record of the claim's attempt with `code` that committed although its caller did not learn so: the source
    * is still live and the job still
    * stands under the claim's fence and run as the record left it, held (`held`: its count of failures and the
    * hold's end) or Failed (`failed`: its count), so the record is answered, not written again. */
  private def recorded[A](standing: Standing, code: String)(held: (Int, Instant) => A, failed: Int => A): Option[A] = standing.head.flatMap(_ => standing.standing.filter(_.error.contains(code))).flatMap { job =>
    (job.state, job.until) match {
      case (JobState.Queued, Some(end)) => Some(held(job.consecutive, end))
      case (JobState.Failed, _) => Some(failed(job.consecutive))
      case _ => None
    }
  }
  /** A claim for which nothing is written, because it is no longer current or its owner's indexing no longer admits
    * it, is answered with the record that its job stands as, if it does. */
  def holdTransient(units: ClaimUnits, unit: WriteUnit, standing: Standing, stage: Option[IndexingStage], progressed: => Boolean): TransientOutcome = standing.current match {
    case None => recorded[TransientOutcome](standing, Jobs.transientCode)(TransientOutcome.Held(_, _), TransientOutcome.Exhausted(_)).getOrElse(TransientOutcome.Ended)
    case Some((job, head)) =>
      def recorded(consecutive: Int): StoredJob = job.copy(attempts = job.attempts - 1, error = Some(Jobs.transientCode), failureStage = stage, consecutive = consecutive)
      FailureRecord.transient(standing.claim.revision, head, job.consecutive, progressed) match {
        case FailureRecord.Transient.Superseded => units.supersedeLeased(unit, job, job); TransientOutcome.Ended
        case FailureRecord.Transient.Exhausted(consecutive) =>
          if (JobDocs.putLeased(unit, job, recorded(consecutive).copy(state = JobState.Failed, until = None))) TransientOutcome.Exhausted(consecutive) else TransientOutcome.Ended
        case FailureRecord.Transient.Held(consecutive, delay) =>
          val end = unit.now.plusNanos(delay.toNanos)
          if (JobDocs.putLeased(unit, job, recorded(consecutive).copy(state = JobState.Queued, until = Some(end), completed = 0, total = None))) TransientOutcome.Held(consecutive, end)
          else TransientOutcome.Ended
      }
  }
  /** The owner's indexing is asked of a claim whose owner is enabled and has the claim's target, as the in-memory
    * archive and the other stores ask it: such a claim that the indexing no longer admits is parked, or answered
    * `Ended` where it no longer holds its job. Every other claim that is no longer current is answered with the
    * record that its job stands as, if it does: also the claim of an owner that is disabled or has another target,
    * whatever the owner's indexing. */
  def holdProvider(units: ClaimUnits, unit: WriteUnit, standing: Standing, failure: ProviderFailure, progressed: => Boolean): ProviderOutcome = {
    val code = failure.code.take(JobDocs.ErrorChars)
    if (standing.targeted && !standing.admitted) { if (park(units, unit, standing)) ProviderOutcome.Parked else ProviderOutcome.Ended } else standing.current match {
      case None => recorded[ProviderOutcome](standing, code)(ProviderOutcome.Held(_, _), ProviderOutcome.Failed(_, None)).getOrElse(ProviderOutcome.Ended)
      case Some((job, head)) =>
        def recorded(consecutive: Int, refund: Int): StoredJob = job.copy(attempts = job.attempts - refund, error = Some(code), failureStage = Some(failure.stage), consecutive = consecutive)
        FailureRecord.provider(standing.claim.revision, head, job.attempts, job.consecutive, progressed, failure) match {
          case FailureRecord.Provider.Failed(consecutive, limit, refund) =>
            if (JobDocs.putLeased(unit, job, recorded(consecutive, refund).copy(state = JobState.Failed, until = None))) ProviderOutcome.Failed(consecutive, Some(limit)) else ProviderOutcome.Ended
          case FailureRecord.Provider.Superseded => units.supersedeLeased(unit, job, job); ProviderOutcome.Ended
          case FailureRecord.Provider.Held(consecutive, delay, refund) =>
            val end = unit.now.plusNanos(delay.toNanos)
            if (JobDocs.putLeased(unit, job, recorded(consecutive, refund).copy(state = JobState.Queued, until = Some(end), completed = 0, total = None))) ProviderOutcome.Held(consecutive, end)
            else ProviderOutcome.Ended
        }
    }
  }
}

/** `fail`, `holdTransient` and `holdProvider` of `SessionArchive`, each one unit. A hold's unit is a try that its
  * deadline bounds ([[StorageUnits.within]]): refused before it begins when the deadline has passed, and otherwise
  * answered, or cut with an unknown outcome while the unit goes on to its end; the same call made again runs after
  * it and answers the record that it finds. A hold reads its claim's attempt and takes no claim whose attempt this
  * storage did not hand out ([[MongoAttempt.of]]), whatever else the claim says. */
private[mongodb] trait FailureRecords extends SessionArchive with ClaimUnits {
  def fail(claim: Claim, code: String): Unit = failed(claim, code, None)
  def fail(claim: Claim, code: String, stage: IndexingStage): Unit = failed(claim, code, Some(stage))
  private def failed(claim: Claim, code: String, stage: Option[IndexingStage]): Unit = unit(Units.Fail)(unit => Records.fail(this, unit, standing(unit, claim), code, stage))
  def holdTransient(claim: Claim, stage: Option[IndexingStage], deadline: Deadline): TransientOutcome = {
    val attempt = MongoAttempt.of(claim)
    within(deadline, Units.HoldTransient)(unit => Records.holdTransient(this, unit, standing(unit, claim), stage, attempt.progressed))
  }
  def holdProvider(claim: Claim, failure: ProviderFailure, deadline: Deadline): ProviderOutcome = {
    val attempt = MongoAttempt.of(claim)
    within(deadline, Units.HoldProvider)(unit => Records.holdProvider(this, unit, standing(unit, claim), failure, attempt.progressed))
  }
}
