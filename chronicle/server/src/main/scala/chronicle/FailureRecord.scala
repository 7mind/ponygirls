package chronicle

import scala.concurrent.duration.FiniteDuration

/** What the record of a claimed attempt's failure decides (SessionArchive `fail`, `holdTransient`, `holdProvider`), stated
  * once for every archive: a pure function of what the store knows of the job under the claim's fence and of the failure.
  * An archive reads the facts inside the record's unit, asks here and applies the answer; it decides nothing itself.
  *
  * The facts: `revision`, the claimed job's revision, and `head`, its source's head revision (a job of an older revision
  * is never queued again); `attempts`, the attempts charged to the job, the claim's included; `previous`, the job's count
  * of consecutive failures without progress before this one; `progressed`, whether the claim's attempt committed
  * progress. */
object FailureRecord {
  /** The count a hold records: 1 after an attempt that committed progress, one more than before otherwise. */
  def streak(previous: Int,progressed: Boolean): Int = if(progressed) 1 else previous+1
  /** A code after which a job is not queued again, whatever its attempts: an annotation ledger that allows no further
    * call, the indexing budget, an expected window without a decision ([[UnmatchedDecision.code]]). */
  def terminal(code: String): Boolean = AnnotationAttempts.terminal(code) || code==IndexingBudget.exceededCode || code==UnmatchedDecision.code

  enum Failure {
    /** Failed with the failure's code. */
    case Failed
    /** Ended superseded: the job is of an older revision and would have been queued again. */
    case Superseded
    /** Queued again at once, without a hold. */
    case Queued
  }
  /** `fail`: the attempt stays charged, and the count of consecutive failures returns to 0. (PostgresArchive states the
    * comparison with the attempt limit inside the statements of its record, where the attempts are not read out: there
    * this function is the rule's other statement, and the cases that run on both stores hold the two together.) */
  def failure(revision: Int,head: Int,attempts: Int,code: String): Failure =
    if(attempts>=Jobs.attemptLimit || terminal(code)) Failure.Failed
    else if(head>revision) Failure.Superseded
    else Failure.Queued

  enum Transient {
    /** Ended superseded: the job is of an older revision, whatever its count. */
    case Superseded
    /** Failed Jobs.transientCode at the `consecutive`-th failure in a row, the limit. */
    case Exhausted(consecutive: Int)
    /** Held for `delay` from the store's clock at the record, after the `consecutive`-th failure in a row. */
    case Held(consecutive: Int,delay: FiniteDuration)
  }
  /** `holdTransient`: the claim's attempt is refunded in every case but the superseded one. */
  def transient(revision: Int,head: Int,previous: Int,progressed: Boolean): Transient =
    if(head>revision) Transient.Superseded else {
      val consecutive=streak(previous,progressed)
      if(consecutive>=Jobs.transientBackoff.limit) Transient.Exhausted(consecutive) else Transient.Held(consecutive,Jobs.transientBackoff.delay(consecutive))
    }

  enum Provider {
    /** Failed with the failure's code for `terminal`, `refund` attempts given back. */
    case Failed(consecutive: Int,terminal: ProviderTerminal,refund: Int)
    /** Ended superseded: the job is of an older revision and would have been held. */
    case Superseded
    /** Held for `delay` from the store's clock at the record, `refund` attempts given back. */
    case Held(consecutive: Int,delay: FiniteDuration,refund: Int)
  }
  /** `holdProvider`: a refusal's attempt is given back, a charged failure's is kept. Terminal, in this order: the call used
    * its window's last reservation; the failure is the last the count allows; a charged failure of the job's last
    * attempt. */
  def provider(revision: Int,head: Int,attempts: Int,previous: Int,progressed: Boolean,failure: ProviderFailure): Provider = {
    val consecutive=streak(previous,progressed)
    val refund=if(failure.refunded) 1 else 0
    val terminal=
      if(failure.reservation.exists(_>=AnnotationAttempts.reservationLimit)) Some(ProviderTerminal.ReservationLimit)
      else if(consecutive>=Jobs.transientBackoff.limit) Some(ProviderTerminal.ConsecutiveLimit)
      else if(!failure.refunded && attempts>=Jobs.attemptLimit) Some(ProviderTerminal.AttemptLimit)
      else None
    terminal match {
      case Some(limit) => Provider.Failed(consecutive,limit,refund)
      case None if head>revision => Provider.Superseded
      case None => Provider.Held(consecutive,Jobs.transientBackoff.delay(consecutive),refund)
    }
  }
}
