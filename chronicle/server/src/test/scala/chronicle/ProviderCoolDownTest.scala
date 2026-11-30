package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import ProviderBackoffFixtures.*

/** The lane cool-down of `indexing.providerBackoff` (design note 20261126-1845 §3.5, option c; owner's decision Q177): the
  * state machine, its production default and what counts as an answer. No store. */
class ProviderCoolDownStateTest extends munit.FunSuite {
  private val annotation=IndexingStage.Annotation; private val embedding=IndexingStage.Embedding
  private def attempt(failed: Option[IndexingStage],answered: IndexingStage*): Worker.Attempt = Worker.Attempt(failed,answered.toSet)

  test("Cool-down: the production default is 1, 2, 4, 8, then 15 minutes") {
    assertEquals((1 to 7).map(Worker.CoolDown.production.delay).toList,List(1,2,4,8,15,15,15).map(_.minutes))
  }
  test("Cool-down: each provider failure of the lane without a reset raises its level; the pause follows the schedule up to its cap") {
    val pause=new Worker.LanePause(Worker.CoolDown(1.second,2,5.seconds))
    assertEquals((1 to 6).map(_ => pause.after(attempt(Some(annotation))).delay).toList,List(1,2,4,5,5,5).map(_.seconds))
  }
  test("Cool-down: only a completed 2xx of the upstream that failed last, in a later attempt, resets the level; the other upstream's 2xx, attempts without a provider failure and other failures do not") {
    val pause=new Worker.LanePause(Worker.CoolDown(1.second,2,1.hour))
    assertEquals(pause.after(attempt(Some(annotation))),Worker.PauseChange(None,Some((annotation,1,1.second))))
    assertEquals(pause.after(attempt(None,embedding)),Worker.PauseChange(None,None),"the other upstream's 2xx: no reset, no pause")
    assertEquals(pause.after(attempt(None)),Worker.PauseChange(None,None),"an attempt without an answer or a provider failure (another failure, a deferral)")
    assertEquals(pause.current,(1,Some(annotation)))
    assertEquals(pause.after(attempt(Some(annotation))).delay,2.seconds)
    assertEquals(pause.after(attempt(Some(embedding),annotation)),Worker.PauseChange(Some(annotation),Some((embedding,1,1.second))),"reset by the failed upstream's 2xx, then the attempt's own failure starts again at the first pause")
    assertEquals(pause.after(attempt(Some(embedding),annotation)).delay,2.seconds,"the annotation 2xx does not reset an embedding failure")
    assertEquals(pause.after(attempt(None,embedding)),Worker.PauseChange(Some(embedding),None))
    assertEquals(pause.current,(0,None))
    assertEquals(pause.after(attempt(Some(annotation))).delay,1.second)
  }
  test("Cool-down: an answer counts as a completed 2xx when the call returned or its answer was rejected for its content; a non-2xx status, a deadline or a transport failure does not") {
    assert(Worker.Answers.answered(Right(())))
    assert(Worker.Answers.answered(Left(ModelRejection.from(ModelRejectionReason.ModelJsonInvalid))))
    assert(Worker.Answers.answered(Left(DomainError("model-output","invalid embedding"))))
    assert(Worker.Answers.answered(Left(DomainError("model-output/truncated","x"))))
    assert(!Worker.Answers.answered(Left(ModelRejection.from(ModelRejectionReason.ResponseByteBound))),"the response-byte bound: a body cut off before its end")
    List[Throwable](new ModelHttpStatus(429,"model returned HTTP 429"),DomainError("model-http","model returned HTTP 200"),DomainError("model-timeout","model deadline exceeded"),
      DomainError("model-transport","model transport failed"),DomainError("stale-claim","x"),new RuntimeException("x")).foreach(error => assert(!Worker.Answers.answered(Left(error)),error.toString))
  }

  test("Off: with the flag off an attempt's answer observer is the call itself: no attempt, classification or state") {
    val call=IO.pure(List(1.0))
    assert(Worker.Answers.Off.observed(annotation)(call) eq call)
    assert(Worker.Answers.Off.observed(embedding)(call) eq call)
  }
}

/** The lanes' cool-down of `indexing.providerBackoff` (design note 20261126-1845 §3.5, option c; owner's decision Q177) on
  * both stores, against the loopback provider stub with a cool-down given through the Worker constructor
  * (ProviderCoolDownStateTest asserts the production default). A pause is the worker's own; the store gives the claims and
  * the holds, whose ends a case lets come by moving the store's time. `orders`: the claim orders of the leg's store. */
abstract class ProviderCoolDownContract(adapter: StoreAdapter,orders: List[ClaimOrderSetting]) extends munit.FunSuite {
  private val annotation=IndexingStage.Annotation; private val embedding=IndexingStage.Embedding
  private def lanes(order: ClaimOrderSetting,backoff: Boolean=true)(f: ProviderCase[ContractStore] => Unit): Unit = scenario(adapter,order,continuations=false,backoff)(f)
  private val coolDown=Worker.CoolDown(1.second,2,8.seconds)
  for(order <- orders) {
    val index=if(order==ClaimOrderSetting.Waiting) 2 else 0
    test(s"Cool-down: a lane pauses 1, 2, 4 by its level after its provider failures; the failed upstream's 2xx resets it, the other's does not; another failure keeps the level; a restart starts again at the first pause (claimOrder ${order.key})") {
      lanes(order) { l =>
        val id=l.archive.ingest("a",Fixtures.snapshot()).jobId
        // Chat: 429 three times, 400 once, 429, then answers; embedding: 503 twice, then answers.
        l.stub.chat=n => if(n<=3 || n==5) 429 else if(n==4) 400 else 200
        l.stub.embedding=n => if(n<=2) 503 else 200
        val w=workerWith(l.archive,l.config,l.client,l.log.logger,ModelAdmission.make(l.config.indexing).unsafeRunSync(),coolDown)
        val lane=new w.Lane(index)
        def next(): FiniteDuration = { val pause=w.step(lane).unsafeRunSync(); if(l.row(id).state=="Queued") l.due(id); pause }
        assertEquals(List.fill(3)(next()),List(1,2,4).map(_.seconds),"429, 429, 429 at annotation")
        assertEquals(next(),Duration.Zero,"HTTP 400: recorded as before, no pause")
        assertEquals(next(),8.seconds,"429 again: the level was kept")
        assertEquals(next(),1.second,"annotation answered (reset), then 503 at embedding: the first pause")
        assertEquals(next(),2.seconds,"503 at embedding again: the annotation checkpoint is reused, no embedding 2xx")
        assertEquals(next(),Duration.Zero,"embedding answered: the job completes and the level is reset")
        assertEquals(l.row(id).state,"Complete")
        assertEquals(lane.pause.current,(0,None))
        assertEquals(l.log.lines.filter(_.startsWith("indexing lane")),List(
          s"indexing lane paused lane=$index upstream=Annotation level=1 pauseSeconds=1",s"indexing lane paused lane=$index upstream=Annotation level=2 pauseSeconds=2",
          s"indexing lane paused lane=$index upstream=Annotation level=3 pauseSeconds=4",s"indexing lane paused lane=$index upstream=Annotation level=4 pauseSeconds=8",
          s"indexing lane cool-down reset lane=$index upstream=Annotation",s"indexing lane paused lane=$index upstream=Embedding level=1 pauseSeconds=1",
          s"indexing lane paused lane=$index upstream=Embedding level=2 pauseSeconds=2",s"indexing lane cool-down reset lane=$index upstream=Embedding"))
        val again=l.archive.ingest("a",Fixtures.snapshot()).jobId; l.stub.chat=_ => 429
        assertEquals(w.step(lane).unsafeRunSync(),1.second)
        l.due(again)
        assertEquals(w.step(lane).unsafeRunSync(),2.seconds)
        l.due(again)
        val restarted=workerWith(l.archive,l.config,l.client,l.log.logger,ModelAdmission.make(l.config.indexing).unsafeRunSync(),coolDown)
        assertEquals(restarted.step(new restarted.Lane(index)).unsafeRunSync(),1.second,"a restart clears the cool-down")
      }
    }
  }
  for(backoff <- List(false,true)) {
    test(s"Off: an attempt of a worker with the flag ${if(backoff) "on records the upstreams that answered it" else "off observes nothing: its lane gets the one constant attempt"}") {
      lanes(ClaimOrderSetting.SourceId,backoff=backoff) { l =>
        val id=l.archive.ingest("a",Fixtures.snapshot()).jobId
        val w=workerWith(l.archive,l.config,l.client,l.log.logger,ModelAdmission.make(l.config.indexing).unsafeRunSync(),coolDown)
        val observed=w.onceObserved.unsafeRunSync().getOrElse(fail("a job was claimed"))
        assertEquals((l.row(id).state,l.stub.chatCalls.get,l.stub.embeddingCalls.get),("Complete",1,1),"both upstreams answered 2xx")
        if(backoff) assertEquals(observed,Worker.Attempt(None,Set(annotation,embedding)))
        else assert(observed eq Worker.Attempt.unobserved,s"no answer state with the flag off: $observed")
      }
    }
  }
  /** The oversized case, the lane's side; then `rejected` reads how the store kept the cut-off answer of the job. */
  protected def oversized(l: ProviderCase[ContractStore])(rejected: UUID => Unit): Unit = {
    val id=l.archive.ingest("a",Fixtures.snapshot()).jobId
    // Chat: 429; then, in the next attempt, a 200 whose streamed body exceeds the response bound (the client stops
    // reading at maxResponseBytes + 1, before the body ends: a response-byte-bound rejection, asked again), then 429.
    l.stub.chat=n => if(n==2) 200 else 429
    l.stub.oversized=_==2
    assert(l.stub.oversizedBytes>l.config.annotation.maxResponseBytes*16)
    val w=workerWith(l.archive,l.config,l.client,l.log.logger,ModelAdmission.make(l.config.indexing).unsafeRunSync(),coolDown)
    val lane=new w.Lane(0)
    assertEquals(w.step(lane).unsafeRunSync(),1.second,"429: the first pause")
    l.due(id)
    assertEquals(w.step(lane).unsafeRunSync(),2.seconds,"the cut-off 2xx did not reset the level: the 429 after it takes the second pause")
    assertEquals(l.stub.chatCalls.get,3)
    assertEquals(lane.pause.current,(2,Some(annotation)))
    assertEquals(l.log.lines.filter(_.startsWith("indexing lane")),List(
      "indexing lane paused lane=0 upstream=Annotation level=1 pauseSeconds=1","indexing lane paused lane=0 upstream=Annotation level=2 pauseSeconds=2"))
    rejected(id)
  }
  test("Cool-down: an oversized streaming 2xx cut off before its end is no completed answer and is rejected for its size: the lane's level stays, and the next provider failure takes the incremented pause") {
    lanes(ClaimOrderSetting.SourceId) { l =>
      oversized(l) { id =>
        assertEquals(l.store.evidence(id),WorkerEvidence(0,3,1),"three reservations of the window and one rejected answer; both attempts refunded")
        val line=l.lines("annotation attempt failed"); assertEquals(line.size,1)
        assert(line.head.matches(s"annotation attempt failed jobId=$id .* attempt=2 rejected=1 .* code=model-output reason=${ModelRejectionReason.ResponseByteBound.value} .*"),line.head)
      }
    }
  }
  test("Cool-down: off, a lane never pauses after a provider failure") { lanes(ClaimOrderSetting.SourceId,backoff=false) { l =>
    l.archive.ingest("a",Fixtures.snapshot()); l.stub.chat=_ => 429
    val w=workerWith(l.archive,l.config,l.client,l.log.logger,ModelAdmission.make(l.config.indexing).unsafeRunSync(),coolDown)
    val lane=new w.Lane(0)
    assertEquals(List.fill(3)(w.step(lane).unsafeRunSync()),List.fill(3)(Duration.Zero))
    assertEquals(l.log.lines.filter(_.startsWith("indexing lane")),Nil)
  }}
  // The lanes name themselves to the archive only in their claims of the waiting order (claimInLane): a case of the legs
  // whose store has that order.
  if(orders.contains(ClaimOrderSetting.Waiting)) test("Cool-down: a paused lane makes no claim before its pause ends and claims again after it, while the other lanes keep claiming (waiting order, 3 lanes)") {
    lanes(ClaimOrderSetting.Waiting) { l =>
      val pause=4.seconds
      val claims=new ConcurrentLinkedQueue[(Int,Long,Option[UUID])]()
      @volatile var held=Option.empty[Long]
      val traced=new ForwardingArchive(l.archive) {
        override def claimInLane(profiles: Set[String],scope: ClaimScope,lease: Int,lane: ClaimLane): ClaimOutcome = {
          val outcome=super.claimInLane(profiles,scope,lease,lane)
          claims.add((lane.index,System.nanoTime(),outcome match { case ClaimOutcome.Claimed(c) => Some(c.jobId); case _ => None })); outcome
        }
        override def holdProvider(c: Claim,failure: ProviderFailure,deadline: Deadline): ProviderOutcome = { val outcome=super.holdProvider(c,failure,deadline); held=Some(System.nanoTime()); outcome }
      }
      val id=l.archive.ingest("a",Fixtures.snapshot()).jobId; l.stub.chat=_ => 429
      val w=workerWith(traced,l.config,l.client,l.log.logger,ModelAdmission.make(l.config.indexing).unsafeRunSync(),Worker.CoolDown(pause,2,pause))
      val fiber=w.run.start.unsafeRunSync()
      try {
        val deadline=10.seconds.fromNow
        while(held.isEmpty && deadline.hasTimeLeft()) Thread.sleep(20)
        assert(held.nonEmpty,"the job was held")
        val lane=claims.asScala.collectFirst { case (lane,_,Some(job)) if job==id => lane }.get; val end=held.get+pause.toNanos
        // Until the paused lane's next claim after its pause (bounded): the events are ordered by the pause, not by a sleep.
        val bound=(pause+30.seconds).fromNow
        while(!claims.asScala.exists((index,at,_) => index==lane && at>=end) && bound.hasTimeLeft()) Thread.sleep(20)
      } finally fiber.cancel.unsafeRunSync()
      val trace=claims.asScala.toList; val start=held.get; val end=start+pause.toNanos
      val lane=trace.collectFirst { case (lane,_,Some(job)) if job==id => lane }.get
      val during=trace.filter((_,at,_) => at>start && at<end)
      assertEquals(during.filter(_._1==lane),Nil,s"lane $lane claimed during its pause")
      assert(trace.exists((index,at,_) => index==lane && at>=end),s"lane $lane claims again after its pause: $trace")
      (0 until 3).filter(_!=lane).foreach(other => assert(during.exists(_._1==other),s"lane $other kept claiming during lane $lane's pause: $trace"))
      assertEquals(l.log.lines.count(_.startsWith(s"indexing lane paused lane=$lane upstream=Annotation level=1 pauseSeconds=4")),1)
    }
  }
  for(order <- orders) {
    val holds=order==ClaimOrderSetting.Waiting
    test(s"Cool-down: while lane 0 is paused the large-job permit is ${if(holds) "kept by it (waiting order)" else "free (claimOrder source-id)"}") {
      lanes(order) { l =>
        val id=l.archive.ingest("a",Fixtures.snapshot()).jobId; l.stub.chat=_ => 429
        // A sized job: deferred with a window count above LargeJobs.windows.
        assert(l.archive.defer(l.claimed("a"),150))
        val admission=ModelAdmission.make(l.config.indexing).unsafeRunSync()
        // A pause far longer than the check: the lane is cancelled once the permit is observed.
        val w=workerWith(l.archive,l.config,l.client,l.log.logger,admission,Worker.CoolDown(60.seconds,2,60.seconds))
        val fiber=w.lane(0).start.unsafeRunSync()
        try {
          val deadline=10.seconds.fromNow
          while(!l.log.lines.exists(_.startsWith("indexing lane paused lane=0")) && deadline.hasTimeLeft()) Thread.sleep(20)
          assert(l.log.lines.exists(_.startsWith("indexing lane paused lane=0")),"lane 0 paused")
          assertEquals(admission.largeJob.use(IO.pure).unsafeRunSync(),!holds)
          assertEquals(l.row(id).state,"Queued")
        } finally fiber.cancel.unsafeRunSync()
        assert(admission.largeJob.use(IO.pure).unsafeRunSync(),"free once the lane stops")
      }
    }
  }
}
final class ProviderCoolDownDummyTest extends ProviderCoolDownContract(MemoryAdapter,memoryOrders)
final class ProviderCoolDownPostgresTest extends ProviderCoolDownContract(PostgresAdapter,postgresOrders) {
  // PostgreSQL-only: which reservation's row carries the rejection and its reason (ch_annotation_attempts) is read by SQL; the adapters give the counts.
  test("Cool-down: an oversized streaming 2xx cut off before its end is no completed answer: the lane's level stays, and the next provider failure takes the incremented pause") {
    postgresOnly(ClaimOrderSetting.SourceId,continuations=false,backoff=true) { l =>
      oversized(l) { id =>
        assertEquals(l.store.db.transaction(c => Sql.rows(c,"SELECT rejection_reason FROM ch_annotation_attempts WHERE job_id=? ORDER BY attempt",id)(r => Option(r.getString(1)))),
          List(None,Some(ModelRejectionReason.ResponseByteBound.value),None),"the cut-off answer was rejected as response-byte-bound")
      }
    }
  }
}
