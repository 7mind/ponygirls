package chronicle.storage.mongodb

import chronicle.{Check, Claim, SessionArchive}
import chronicle.api.JobState
import ponygirls.mongodb.WriteUnit

/** What `renew`, `progress` and `defer` write of a claim's job, each the work of one unit after the claim's authority
  * was read ([[Authority]]): the job's one document, written whole, and nothing where the claim is no longer current
  * or nothing would change. Each is decided at its unit's judging instant, at which the claim is current or not; a
  * lease's end is counted from the unit's reading of the store's clock, and never from this process's. */
private[mongodb] object Fenced {
  def renew(unit: WriteUnit, standing: Standing, leaseSeconds: Int, progressed: Boolean): Boolean = standing.current match {
    case None => false
    case Some((job, _)) =>
      JobDocs.put(unit, job.copy(until = Some(unit.now.plusSeconds(leaseSeconds.toLong)), consecutive = if (progressed) 0 else job.consecutive))
      true
  }
  def progress(unit: WriteUnit, standing: Standing, completed: Int, total: Int): Boolean = standing.current.exists { (job, _) =>
    job.completed <= completed && job.total.forall(_ == total) && {
      if (job.completed != completed || !job.total.contains(total)) JobDocs.put(unit, job.copy(completed = completed, total = Some(total)))
      true
    }
  }
  /** `superseded`: how the unit ends the job of an older revision superseded ([[ClaimUnits.supersede]]). */
  def defer(unit: WriteUnit, standing: Standing, total: Int, superseded: StoredJob => Unit): Boolean = standing.current match {
    case None => false
    case Some((job, head)) =>
      // A job of an older revision is never queued again: it ends superseded instead, its window count recorded.
      if (head > standing.claim.revision) { superseded(job.copy(total = Some(total))); false }
      else { JobDocs.put(unit, job.copy(state = JobState.Queued, attempts = job.attempts - 1, until = None, fence = job.fence + 1, completed = 0, total = Some(total))); true }
  }
}

/** `renew`, `progress`, `defer` and `authorizeModelDispatch` of `SessionArchive`: each one unit that reads the claim's
  * authority and, where the claim is current, writes the job; the authorization a unit that only reads. A unit that
  * finds its claim no longer current, or nothing to change, writes nothing and moves no head. A renewal that lost its
  * claim says so: it answers false, at its read. It waits for the units in front of it in its process, each of them
  * short but an ingest's, which lasts as long as its content takes to write; another process's commit can refuse it
  * (`conflict-with-writer`), after which the lease is as it was. A renewal and the authorization read the claim's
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
    unit(Units.Defer)(unit => Fenced.defer(unit, standing(unit, claim), totalWindows, job => supersede(unit, Seq(job))))
  }
}
