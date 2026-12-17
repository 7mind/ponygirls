package chronicle

import chronicle.api.*
import cats.effect.{Deferred,IO}
import cats.effect.unsafe.implicits.global
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import ProblemPassages.{Carry,Decision,Part,Point,Window}

/** U4c large (claim-order DESIGN §9; spec §5.2/§5.3; the orchestrator's added case, u4c-cont/BRIEF.md, 23:56Z), on both
  * stores: a job of more than LargeJobs.windows windows with a retained partial through lane 0, a class lane's deferral and
  * lane 0's sized claim, under the waiting order (`indexing.claimOrder` "waiting") with annotation continuations on. The
  * case came from ClaimOrderAnnotationContinuationTest and needs none of the cases that suite reruns: it reads its job
  * through the store's hooks (ContractStore.queueRow, plant, partials, acceptedParts) and works through the archive's
  * ports, every claim one of the waiting order, which the case asserts of each (ClaimOrderFixtures.ClaimTrace). */
abstract class ClaimOrderLargeContinuationContract(adapter: StoreAdapter) extends munit.FunSuite {
  import ClaimOrderFixtures.{freshLane,lane0}
  override val munitTimeout=adapter.caseBound(5.minutes)
  /** The bound that a leg declares for this contract's case in the place of the suite's (None: the suite's). The wait
    * for the first lane's worker takes it through the adapter (`StoreAdapter.caseWait`), as `ClaimOrderLargeContract`'s
    * waits do: a run that is only slow is failed by the case's bound on its leg, and by no wait inside it. */
  protected def resumedBound: Option[FiniteDuration] = None
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  /** The parts every case here needs: it drives a worker, whose job is claimed and published. */
  private val worked=List(StorePart.Content,StorePart.Jobs,StorePart.Publications)
  /** The job's windows: one more than a class lane indexes (LargeJobs.windows). */
  protected val total=101
  /** The worker's configuration: annotation continuations on, under the waiting order. */
  protected def continuing(config: Config): Config = ClaimOrderFixtures.waiting(ModelFixtures.continuations(config))
  /** What a reader sees of an owner's published session, without the ids of its run: its passages, the first page of its
    * chunks, and how many of each. */
  private def readable(f: ContractStore,owner: String,session: UUID): (List[PassageInfo],Long,List[Chunk],Int) = {
    val view=f.archive.session(owner,session).view; val none=new UUID(0,0)
    val passages=f.reader.passages(owner,session,0,100,Some(view)); val chunks=f.chunks(owner,session,view)
    (passages.passages.map(_.copy(id=none)),passages.total,chunks.chunks.map(_.copy(id=none,sessionId=none)),chunks.total)
  }
  /** The case's steps up to the two jobs' completion: owner a's job, killed in lane 0 after a kept answer, deferred by a
    * fresh lane and resumed by lane 0; then an uninterrupted run of the same source (owner b, lane 0). Returns the receipts
    * of the two. */
  protected def resumed(f: ContractStore,config: Config,archive: SessionArchive): (IngestReceipt,IngestReceipt) = {
    val size=ProblemPassages.maximumWindowFragments; val stopWindow=50; val stop=10
    val request=ClaimOrderFixtures.windows(total,"large")
    val trace=new ClaimOrderFixtures.ClaimTrace
    /** The scripted model, by window content: window 50 asked whole is kept at (10,0); every other request is answered whole. */
    def answer(window: Window,previous: Option[Carry]): Decision = {
      val continued=previous.nonEmpty
      if(window.fragments.head.messagePosition==stopWindow*size && window.fragments.size==size) Decision(Vector(Part(Point(0,0),Point(stop,0),continued,"synthetic goal",Nil)))
      else Decision(Vector(Part(Point(0,0),window.terminal,continued,"synthetic goal",Nil)))
    }
    class Model(blockAt: Option[Int],release: Deferred[IO,Unit]) extends ScriptedAnnotator {
      val asked=new ConcurrentLinkedQueue[(Int,Int)]()
      def annotate(owner: String,window: Window,previous: Option[Carry]): IO[Decision] = IO.defer {
        val position=window.fragments.head.messagePosition
        asked.add((position,window.fragments.size))
        if(blockAt.contains(position)) release.complete(()) *> IO.never else IO.pure(answer(window,previous))
      }
      def seen: List[(Int,Int)] = asked.asScala.toList
    }
    // Each deferral: its job, the claim's lane, and the job's stored state and attempts immediately before it.
    val deferrals=new ConcurrentLinkedQueue[(UUID,Option[Int],String,Int)]()
    val observed=new ForwardingArchive(archive) {
      override def defer(c: Claim,totalWindows: Int): Boolean = {
        val before=f.queueRow(c.jobId)
        deferrals.add((c.jobId,c.facts.map(_.lane),before.state.toString,before.attempts)); super.defer(c,totalWindows)
      }
    }
    def worker(model: ScriptedAnnotator,log: WorkerLog): Worker =
      WorkerFixture(ClaimOrderFixtures.traced(ClaimOrderSetting.Waiting,trace,observed),model,ClaimOrderFixtures.embedder,config,IndexProfileCatalog.current(config),
        ModelAdmission.make(config.indexing).unsafeRunSync(),log.logger,Worker.FailureBackoff(50.millis),ModelFixtures.snapshots)
    def attempts(id: UUID): (String,Int,Option[Int],Option[java.time.Instant]) = { val r=f.queueRow(id); (r.state.toString,r.attempts,r.total,r.waitingSince) }
    def retained(id: UUID): List[(Int,Int,Int)] = f.partials(id).map(partial => (partial.window,partial.covered,partial.continuations))
    val logs=List.fill(3)(new WorkerLog)
    val receipt=archive.ingest("a",request); val id=receipt.jobId
    val since=attempts(id)._4
    assertEquals(attempts(id),("Queued",0,None,since))
    // Lane 0 claims it, accepts windows 0-49, keeps window 50 at (10,0) and is killed while the rest is asked.
    val blocked=Deferred.unsafe[IO,Unit]; val first=new Model(Some(stopWindow*size+stop),blocked)
    val fiber=worker(first,logs(0)).onceInLane(lane0).start.unsafeRunSync()
    blocked.get.timeout(adapter.caseWait(2.minutes,resumedBound)).guarantee(fiber.cancel.timeout(30.seconds)).unsafeRunSync()
    assertEquals(first.seen,(0 to stopWindow).map(w => (w*size,size)).toList:+(stopWindow*size+stop,size-stop))
    assertEquals(retained(id),List((stopWindow,stop,1)))
    assertEquals(attempts(id),("Running",1,Some(total),since))
    // The killed worker's lease ended a second ago on the store's clock.
    val ended=f.now.minusSeconds(1); f.plant(id)(_.copy(until=Some(ended)))
    // A fresh lane reclaims it, sizes it (101 > 100) and defers it: no model call, the attempt refunded.
    val none=new Model(None,Deferred.unsafe[IO,Unit]) { override def annotate(owner: String,window: Window,previous: Option[Carry]): IO[Decision] = IO.raiseError(new AssertionError("a model call on the class lane")) }
    assert(worker(none,logs(1)).onceInLane(freshLane).unsafeRunSync(),"the fresh lane claimed the job")
    assertEquals(deferrals.asScala.toList,List((id,Some(2),"Running",2)),"the fresh lane defers the job it reclaimed: Running, the reclaim charged (attempts 2)")
    assertEquals(logs(1).lines.count(_.startsWith(s"large job deferred jobId=$id totalWindows=$total indexedWindows=$total ")),1)
    assertEquals(attempts(id),("Queued",1,Some(total),since))
    assertEquals(retained(id),List((stopWindow,stop,1)))
    // Lane 0 claims it as sized, resumes window 50's rest and asks only the windows after it.
    val last=new Model(None,Deferred.unsafe[IO,Unit])
    assert(worker(last,logs(2)).onceInLane(lane0).unsafeRunSync(),"lane 0 claimed the job")
    assertEquals(last.seen,(stopWindow*size+stop,size-stop)::(stopWindow+1 until total).map(w => (w*size,size)).toList)
    assertEquals(attempts(id),("Complete",2,Some(total),since))
    assertEquals(logs(2).lines.count(_.matches(s"annotation partial resumed jobId=$id fence=\\d+ windowOrdinal=$stopWindow totalWindows=$total coveredFragments=$stop windowFragments=$size continuations=1")),1)
    assertEquals(logs.flatMap(_.lines.filter(_.startsWith("annotation partial discarded"))),Nil)
    // The claims: lane 0 (unsized: its second step), the fresh lane's reclaim of the Running job, lane 0's sized step; the
    // deferral by the fresh lane.
    assertEquals(trace.waiting.asScala.toList.map((lane,c) => (c.jobId,lane.index,c.facts.map(facts => (facts.lane,facts.step,facts.preState)))),List(
      (id,0,Some((0,ClaimStep.Borrowed,"Queued"))),(id,2,Some((2,ClaimStep.Preferred,"Running"))),(id,0,Some((0,ClaimStep.Preferred,"Queued")))))
    assertEquals(deferrals.asScala.toList.map((job,lane,_,_) => (job,lane)),List((id,Some(2))))
    // An uninterrupted run of the same source (owner b, lane 0).
    val reference=archive.ingest("b",request.copy(requestId=UUID.randomUUID()))
    assert(worker(new Model(None,Deferred.unsafe[IO,Unit]),new WorkerLog).onceInLane(lane0).unsafeRunSync())
    assertEquals(attempts(reference.jobId)._1,"Complete")
    trace.assertWaiting("U4c large")
    (receipt,reference)
  }

  on(worked*)("U4c large: a job of 101 windows whose lane-0 worker is killed after a kept answer is reclaimed by a fresh lane, sized and deferred (attempt refunded), claimed sized by lane 0, which resumes the retained partial and completes it as an uninterrupted run") {
    adapter.store(Fixtures.config()) { f =>
      val (receipt,reference)=resumed(f,continuing(f.config),f.archive)
      // As the uninterrupted run: an accepted annotation of every window, and what a reader sees of the session.
      assertEquals(List(receipt,reference).map(of => f.acceptedParts(of.jobId,IndexingStage.Annotation)),List(total,total))
      val seen=readable(f,"a",receipt.sessionId)
      assert(seen._1.nonEmpty && seen._3.nonEmpty,s"the session is published: $seen")
      assertEquals(seen,readable(f,"b",reference.sessionId))
    }
  }
}
final class ClaimOrderLargeContinuationDummyTest extends ClaimOrderLargeContinuationContract(MemoryAdapter)
/** The PostgreSQL leg; without the owned database of scripts/test-postgres.sh every case fails, as in the suite the case came from. */
final class ClaimOrderLargeContinuationTest extends ClaimOrderLargeContinuationContract(PostgresAdapter) with ClaimOrderRequiresPostgres {
  // PostgreSQL-only: the stored values of the accepted annotations and the published rows as their tables keep them (ordinals, initial summaries, span counts, documents), which no port or hook reads.
  test("U4c large on PostgreSQL: the job of 101 windows that lane 0 resumed stores and publishes the rows of an uninterrupted run of the same source: its accepted annotations, its passages and its chunks") {
    PostgresAdapter.database(Fixtures.config()) { f =>
      val (receipt,reference)=resumed(f,continuing(f.config),f.archive); val db=f.db
      def annotations(job: UUID): List[String] =
        db.transaction(c => Sql.rows(c,"SELECT window_ordinal||'|'||value FROM ch_index_checkpoints WHERE job_id=? AND stage='Annotation' ORDER BY window_ordinal",job)(_.getString(1)))
      def published(session: UUID): List[String] = db.transaction { c =>
        val generation=Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",session)(_.getObject(1,classOf[UUID])).get
        Sql.rows(c,"SELECT concat_ws('|',ordinal,initial_summary,(value-'id')::text,span_count) FROM ch_problem_passages WHERE generation=? ORDER BY ordinal",generation)(_.getString(1))++
          Sql.rows(c,"SELECT concat_ws('|',ordinal,(value-'id'-'sessionId')::text,document::text) FROM ch_chunks WHERE generation=? ORDER BY ordinal",generation)(_.getString(1))
      }
      assertEquals(annotations(receipt.jobId).size,total)
      assertEquals(annotations(receipt.jobId),annotations(reference.jobId))
      assertEquals(published(receipt.sessionId),published(reference.sessionId))
    }
  }
}
final class ClaimOrderLargeContinuationClickHouseTest extends ClaimOrderLargeContinuationContract(chronicle.storage.clickhouse.ClickHouseAdapter) {
  /** The bound of this contract's one case, "U4c large…", on this leg: 15 minutes, by the owner's standing rule for a
    * contract case that does not fit this leg's bound (Q328: "that one case gets a declared bound there of three times
    * its time measured at a load of about 50, rounded up to a multiple of 5 minutes, stated beside it with the
    * measurement").
    *
    * Measured, the case run alone on this leg and to its end under a scratch bound of 30 minutes, where it passed:
    * 274.0 s at a 1-minute load of 38 to 87 during the run (mean 59). Three times that is 822 s: 15 minutes. In the
    * lane's run that first had the case on this leg (slice A3), at a load of about 40, it ran for 339.8 s and the leg's
    * 5 minutes failed it. The case has a job of 101 windows indexed over three claims of the worker's lanes (lane 0
    * killed after 50 windows, a fresh lane's deferral, lane 0 again for the rest) and then the same request once more,
    * whole, as the reference it compares with: some 150 windows through the worker and two publications, where a
    * window is 24 statements on this store. Nothing of the case is changed; the in-memory and the PostgreSQL leg keep
    * the suite's bound. */
  override val munitTimeout: scala.concurrent.duration.Duration = chronicle.storage.clickhouse.ClickHouseAdapter.caseBound(scala.concurrent.duration.FiniteDuration(15,java.util.concurrent.TimeUnit.MINUTES))
  /** The same bound for the wait inside the case (the first lane's 50 windows): two whole lanes of this leg on a host
    * at a 1-minute load of 77 to 150 (11 and 12 December 2026, six and sixteen groups) ended that wait at its two
    * minutes, 123.9 s and 126.6 s into the case, where the case passes in 500 to 660 s at lower loads. */
  override protected def resumedBound: Option[scala.concurrent.duration.FiniteDuration] = Some(scala.concurrent.duration.FiniteDuration(15,java.util.concurrent.TimeUnit.MINUTES))
}
