package chronicle

import scala.concurrent.duration.*

/** What a failure record decides (FailureRecord), pinned against the rules as PostgresArchive stated them before the
  * extraction: between the statements of `holdTransient` and `holdProvider`, and inside the statements of `failAt`. */
class FailureRecordTest extends munit.FunSuite {
  /** A claimed job's revision and its source's head: a claim's source is never older than the claim. */
  private val revisions=List((1,1),(1,2),(3,3),(3,7))
  private val counts=(0 to 11).toList
  private val attempts=(0 to 6).toList
  private val refused=ProviderFailure("model-http",IndexingStage.Annotation,ProviderFailureClass.Refunded,Some(1))
  private val charged=ProviderFailure("model-timeout",IndexingStage.Embedding,ProviderFailureClass.Charged,None)
  private val codes=List("model-timeout","worker-fault",Jobs.transientCode,AnnotationAttempts.exhaustedCode,AnnotationAttempts.reservationExhaustedCode,AnnotationAttempts.inputChangedCode,IndexingBudget.exceededCode,UnmatchedDecision.code)

  test("the limits and the back-off a record decides with are the production values") {
    assertEquals((Jobs.attemptLimit,Jobs.transientBackoff.limit,AnnotationAttempts.reservationLimit),(5,10,10))
    assertEquals((1 to 9).map(Jobs.transientBackoff.delay).toList,List(1,2,4,8,15,15,15,15,15).map(_.minutes))
  }
  test("the count a hold records is 1 after an attempt that committed progress and one more than before without") {
    assertEquals(counts.map(FailureRecord.streak(_,false)),counts.map(_+1))
    assertEquals(counts.map(FailureRecord.streak(_,true)),counts.map(_ => 1))
  }
  test("the terminal codes are the three of an annotation ledger that allows no further call, the indexing budget's, and that of an expected window without a decision") {
    assertEquals(codes.filter(FailureRecord.terminal),List("annotation-attempts-exhausted","annotation-reservations-exhausted","annotation-input-changed","index-budget-exceeded","annotation-decision-unmatched"))
  }
  test("a transient failure: a job of an older revision ends superseded whatever its count; otherwise it is held for the delay of its count, and exhausted at the tenth in a row") {
    for((revision,head) <- revisions; previous <- counts; progressed <- List(false,true)) {
      // PostgresArchive.holdTransient before the extraction.
      val consecutive=if(progressed) 1 else previous+1
      val expected=
        if(head>revision) FailureRecord.Transient.Superseded
        else if(consecutive>=Jobs.transientBackoff.limit) FailureRecord.Transient.Exhausted(consecutive)
        else FailureRecord.Transient.Held(consecutive,Jobs.transientBackoff.delay(consecutive))
      assertEquals(FailureRecord.transient(revision,head,previous,progressed),expected,(revision,head,previous,progressed).toString)
    }
    assertEquals(FailureRecord.transient(1,1,0,false),FailureRecord.Transient.Held(1,60.seconds))
    assertEquals(FailureRecord.transient(1,1,3,false),FailureRecord.Transient.Held(4,480.seconds))
    assertEquals(FailureRecord.transient(1,1,8,false),FailureRecord.Transient.Held(9,900.seconds))
    assertEquals(FailureRecord.transient(1,1,9,false),FailureRecord.Transient.Exhausted(10))
    assertEquals(FailureRecord.transient(1,1,9,true),FailureRecord.Transient.Held(1,60.seconds))
    assertEquals(FailureRecord.transient(1,2,9,false),FailureRecord.Transient.Superseded)
  }
  test("a provider failure: Failed at its window's last reservation, then at the tenth failure in a row, then, charged, at the job's last attempt; otherwise a job of an older revision ends superseded and any other is held; a refusal gives the attempt back") {
    val failures=for(failure <- List(refused,charged); reservation <- List(None,Some(1),Some(9),Some(10),Some(11))) yield failure.copy(reservation=reservation)
    for((revision,head) <- revisions; charge <- attempts; previous <- counts; progressed <- List(false,true); failure <- failures) {
      // PostgresArchive.holdProvider before the extraction.
      val consecutive=if(progressed) 1 else previous+1
      val terminal=
        if(failure.reservation.exists(_>=AnnotationAttempts.reservationLimit)) Some(ProviderTerminal.ReservationLimit)
        else if(consecutive>=Jobs.transientBackoff.limit) Some(ProviderTerminal.ConsecutiveLimit)
        else if(!failure.refunded && charge>=Jobs.attemptLimit) Some(ProviderTerminal.AttemptLimit)
        else None
      val refund=if(failure.refunded) 1 else 0
      val expected=terminal match {
        case Some(limit) => FailureRecord.Provider.Failed(consecutive,limit,refund)
        case None if head>revision => FailureRecord.Provider.Superseded
        case None => FailureRecord.Provider.Held(consecutive,Jobs.transientBackoff.delay(consecutive),refund)
      }
      assertEquals(FailureRecord.provider(revision,head,charge,previous,progressed,failure),expected,(revision,head,charge,previous,progressed,failure).toString)
    }
    assertEquals(FailureRecord.provider(1,1,1,0,false,refused),FailureRecord.Provider.Held(1,60.seconds,1))
    assertEquals(FailureRecord.provider(1,1,1,1,false,charged),FailureRecord.Provider.Held(2,120.seconds,0))
    assertEquals(FailureRecord.provider(1,1,5,0,false,refused),FailureRecord.Provider.Held(1,60.seconds,1),"a refusal of the last attempt is held")
    assertEquals(FailureRecord.provider(1,1,5,0,false,charged),FailureRecord.Provider.Failed(1,ProviderTerminal.AttemptLimit,0))
    assertEquals(FailureRecord.provider(1,1,1,9,false,refused),FailureRecord.Provider.Failed(10,ProviderTerminal.ConsecutiveLimit,1))
    assertEquals(FailureRecord.provider(1,1,5,9,false,charged),FailureRecord.Provider.Failed(10,ProviderTerminal.ConsecutiveLimit,0),"the count's limit before the attempts'")
    assertEquals(FailureRecord.provider(1,1,5,9,false,charged.copy(reservation=Some(10))),FailureRecord.Provider.Failed(10,ProviderTerminal.ReservationLimit,0),"the reservation's limit first")
    assertEquals(FailureRecord.provider(1,2,1,0,false,refused),FailureRecord.Provider.Superseded)
    assertEquals(FailureRecord.provider(1,2,1,9,false,refused),FailureRecord.Provider.Failed(10,ProviderTerminal.ConsecutiveLimit,1),"a terminal failure of an older revision's job fails it")
  }
  test("a charged failure: Failed at the job's last attempt or with a terminal code; otherwise a job of an older revision ends superseded and any other is queued again") {
    for((revision,head) <- revisions; charge <- attempts; code <- codes) {
      // PostgresArchive.failAt: `exhausted`, the SELECT that decides the supersession and the CASE of its UPDATE.
      val exhausted=AnnotationAttempts.terminal(code) || code==IndexingBudget.exceededCode || code==UnmatchedDecision.code
      val superseded=head>revision && charge<Jobs.attemptLimit && !exhausted
      val expected=
        if(superseded) FailureRecord.Failure.Superseded
        else if(charge>=Jobs.attemptLimit || exhausted) FailureRecord.Failure.Failed
        else FailureRecord.Failure.Queued
      assertEquals(FailureRecord.failure(revision,head,charge,code),expected,(revision,head,charge,code).toString)
    }
    assertEquals(FailureRecord.failure(1,1,4,"model-timeout"),FailureRecord.Failure.Queued)
    assertEquals(FailureRecord.failure(1,1,5,"model-timeout"),FailureRecord.Failure.Failed)
    assertEquals(FailureRecord.failure(1,1,1,IndexingBudget.exceededCode),FailureRecord.Failure.Failed)
    assertEquals(FailureRecord.failure(1,2,4,"model-timeout"),FailureRecord.Failure.Superseded)
    assertEquals(FailureRecord.failure(1,2,5,"model-timeout"),FailureRecord.Failure.Failed)
    assertEquals(FailureRecord.failure(1,2,1,AnnotationAttempts.exhaustedCode),FailureRecord.Failure.Failed)
    // An expected window without a decision (the specification of a change of the embedding space, U7.R13): the
    // code on the wire, Failed at the first attempt, at the head and below it.
    assertEquals(UnmatchedDecision.code,"annotation-decision-unmatched")
    assertEquals(List(FailureRecord.failure(1,1,1,UnmatchedDecision.code),FailureRecord.failure(1,2,1,UnmatchedDecision.code)),List.fill(2)(FailureRecord.Failure.Failed))
  }
}
