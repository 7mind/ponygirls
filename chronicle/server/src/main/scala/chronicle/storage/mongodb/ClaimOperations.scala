package chronicle.storage.mongodb

import chronicle.{Check, Claim, IndexLane, SessionArchive}
import chronicle.api.JobState
import ponygirls.mongodb.WriteUnit

/** What `renew`, `progress`, `defer` and `handoff` write of a claim's job, each the work of one unit after the claim's authority
  * was read ([[Authority]]): the job's one document, written whole, and nothing where the claim is no longer current
  * or nothing would change. Each writes the job only while the claim's lease has not ended at the write itself
  * ([[JobDocs.putLeased]], [[ClaimUnits.supersedeLeased]]): one whose lease ends inside its unit leaves the job as
  * it was and answers false, what it answers a claim that is no longer current. Its unit has then sent a write that
  * changed nothing, and ends as a unit that wrote. A lease's new end is counted from the unit's reading of the
  * store's clock, and never from this process's. */
private[mongodb] object Fenced {
  def renew(unit: WriteUnit, standing: Standing, leaseSeconds: Int, progressed: Boolean): Boolean = standing.current.exists { (job, _) =>
    JobDocs.putLeased(unit, job, job.copy(until = Some(unit.now.plusSeconds(leaseSeconds.toLong)), consecutive = if (progressed) 0 else job.consecutive))
  }
  /** A report that repeats the job's counts writes nothing, and is answered as the unit judged the claim. */
  def progress(unit: WriteUnit, standing: Standing, completed: Int, total: Int): Boolean = standing.current.exists { (job, _) =>
    job.completed <= completed && job.total.forall(_ == total) &&
      ((job.completed == completed && job.total.contains(total)) || JobDocs.putLeased(unit, job, job.copy(completed = completed, total = Some(total))))
  }
  /** `units`: how the unit ends the job of an older revision superseded ([[ClaimUnits.supersedeLeased]]). */
  def defer(units: ClaimUnits, unit: WriteUnit, standing: Standing, total: Int): Boolean = standing.current.exists { (job, head) =>
    // A job of an older revision is never queued again: it ends superseded instead, its window count recorded.
    if (head > standing.claim.revision) { units.supersedeLeased(unit, job, job.copy(total = Some(total))); false }
    else JobDocs.putLeased(unit, job, job.copy(state = JobState.Queued, attempts = job.attempts - 1, until = None, fence = job.fence + 1, completed = 0, total = Some(total)))
  }
  /** Give back the attempt and route the same run to `next`, without a large-job deferral. */
  def handoff(units: ClaimUnits, unit: WriteUnit, standing: Standing, next: IndexLane): Boolean = standing.current.exists { (job, head) =>
    if (head > standing.claim.revision) { units.supersedeLeased(unit, job, job); false }
    else JobDocs.putLeased(unit, job, job.copy(state = JobState.Queued, attempts = job.attempts - 1, until = None, fence = job.fence + 1, completed = 0, total = None,
      lane = Some(next), prefix = job.prefix.filter(_ => next == IndexLane.Annotation)))
  }
}

/** `renew`, `progress`, `defer`, `handoff` and `authorizeModelDispatch` of `SessionArchive`: each one unit that reads the claim's
  * authority and, where the claim is current, writes the job; the authorization a unit that only reads. A unit that
  * finds its claim no longer current, or nothing to change, writes nothing and moves no head. A renewal that lost its
  * claim says so: it answers false, at its read or, where the lease ended since, at its write. It waits for the
  * units in front of it in its process, each bounded as a unit of this store is (the longest write a revision's
  * content, [[ContentLimits.unitBytes]] a unit); another process's commit can refuse it (`conflict-with-writer`),
  * after which the lease is as it was. A renewal and the authorization read the claim's
  * attempt and take no claim whose attempt this storage did not hand out ([[MongoAttempt.of]]), whatever else the
  * claim says. */
private[mongodb] trait ClaimOperations extends SessionArchive with ClaimUnits {
  def renew(claim: Claim, leaseSeconds: Int): Boolean = {
    Check(leaseSeconds > 0, "invalid", "invalid claim lease")
    val attempt = MongoAttempt.of(claim)
    unit(Units.Renew)(unit => Fenced.renew(unit, standing(unit, claim), leaseSeconds, attempt.progressed))
  }
  /** A read: the claim's authority in one state. */
  def authorizeModelDispatch(claim: Claim): Unit = {
    MongoAttempt.of(claim)
    reading { unit => authorized(standing(unit, claim), prefix = false); () }
  }
  def progress(claim: Claim, completedWindows: Int, totalWindows: Int): Boolean = {
    Check(completedWindows >= 0 && totalWindows >= completedWindows, "invalid", "invalid indexing progress")
    unit(Units.Progress)(unit => Fenced.progress(unit, standing(unit, claim), completedWindows, totalWindows))
  }
  def defer(claim: Claim, totalWindows: Int): Boolean = {
    Check(totalWindows >= 0, "invalid", "invalid indexing progress")
    unit(Units.Defer)(unit => Fenced.defer(this, unit, standing(unit, claim), totalWindows))
  }
  def handoff(claim: Claim, next: IndexLane): Boolean =
    unit(Units.Handoff)(unit => Fenced.handoff(this, unit, standing(unit, claim), next))
}
