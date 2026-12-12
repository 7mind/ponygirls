package chronicle

import cats.effect.{Deferred,IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import chronicle.api.JobState
import io.circe.Json
import java.nio.file.{Files,Path}
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** T5 and T11 (claim-order DESIGN §2 "EXPIRED-LEASE RUNNING", §9; spec R3, D-d; U2 gate r1): large jobs under the waiting
  * order, through the worker and the synthetic model provider. Sizes are real window counts of the sources (64 short
  * messages a window); stored ages and expired leases are fixture values (timing rule).
  *
  * On both stores (slice F7): the cases arrange and read the queue through the store's hooks (QueueHooks), claim through
  * the archive's port and run the worker over either archive, so the lanes' handling of large jobs is held against the
  * PostgreSQL archive's statements and against the in-memory archive's use of the rule (ClaimRule) alike. */
abstract class ClaimOrderLargeContract(adapter: StoreAdapter) extends munit.FunSuite {
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(options: munit.TestOptions)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(options)(body)
  import ClaimOrderFixtures.*
  /** The bound of the case whose body this thread is starting, where a leg declared one for it ([[restartFlagOffBound]],
    * [[restartFlagOnBound]], [[workerRunBound]], [[twoLargeLanesBound]], [[leaseEndedRunBound]]). */
  private val startingBound=new ThreadLocal[Duration]
  /** The bound of a case of this suite: the suite's own, 5 minutes (sources of up to 9,600 messages indexed through
    * the worker, and queues of 702 sources), or, for a case that a leg gives a bound of its own, that bound;
    * either of them through the adapter, from which every contract class takes its bound (`StoreAdapter.caseBound`,
    * the leg's rule, which gives no shorter one than it is asked about).
    *
    * munit (1.3.6) has a bound for a suite, not for a case, but asks for it each time a case starts: `BaseFunSuite.test`
    * puts a call of `munitTimeout` before a case's body, on the thread that starts the body. The transform below sets
    * [[startingBound]] around that start for a tagged case alone, and only on a leg that declares a bound for it: every
    * other case, and a tagged case on every other leg, is asked about with nothing set and has the suite's 5 minutes as
    * its leg gives them. Were the bound asked for on another thread, or the transform not applied, the case would
    * have the suite's bound too: the mechanism can fail only towards the shorter bound, and it cannot give a leg's
    * bound to another case, since the thread's value is removed when the case's start returns. Of these members only
    * the tag is read while the class is constructed (the cases are registered then): the thread's value, a leg's
    * bound and the adapter's rule are read when a case starts. */
  override def munitTimeout: Duration = adapter.caseBound(Option(startingBound.get).getOrElse(5.minutes))
  /** Marks the case of the restart's queue under today's order ("T11 (25 Nov restart), flag off"). An object, so that it
    * is there when the case is registered, wherever the cases stand in this class. */
  private object RestartFlagOff extends munit.Tag("RestartFlagOff")
  /** The bound that a leg declares for that case in the place of the suite's (None: the suite's). A leg states it as a
    * named value, with what was measured and who decided it. */
  protected def restartFlagOffBound: Option[FiniteDuration] = None
  /** Marks the case of the restart's queue under the waiting order ("T11 (25 Nov restart), flag on"), as [[RestartFlagOff]]
    * marks the other. */
  private object RestartFlagOn extends munit.Tag("RestartFlagOn")
  /** The bound that a leg declares for that case in the place of the suite's (None: the suite's), as [[restartFlagOffBound]]. */
  protected def restartFlagOnBound: Option[FiniteDuration] = None
  /** Marks the case of a worker's two runs over a job of more than 100 windows ("T5 worker run"), as [[RestartFlagOff]]
    * marks its own. */
  private object WorkerRun extends munit.Tag("WorkerRun")
  /** The bound that a leg declares for that case in the place of the suite's (None: the suite's), as [[restartFlagOffBound]]. */
  protected def workerRunBound: Option[FiniteDuration] = None
  /** Marks the case of two large lanes at work ("large lanes, the server's loader on a configuration with
    * indexing.largeLanes 2"), as [[RestartFlagOff]] marks its own. */
  private object TwoLargeLanes extends munit.Tag("TwoLargeLanes")
  /** The bound that a leg declares for that case in the place of the suite's (None: the suite's), as [[restartFlagOffBound]]. */
  protected def twoLargeLanesBound: Option[FiniteDuration] = None
  /** Marks the case of a lease-ended Running job that a class lane reclaims and runs ("T5: a Running incremental job
    * whose lease ended"), as [[RestartFlagOff]] marks its own. */
  private object LeaseEndedRun extends munit.Tag("LeaseEndedRun")
  /** The bound that a leg declares for that case in the place of the suite's (None: the suite's), as [[restartFlagOffBound]]. */
  protected def leaseEndedRunBound: Option[FiniteDuration] = None
  /** `test` under the bound a leg declares for it, read when the case starts. */
  private def bounded(test: Test,declared: => Option[FiniteDuration]): Test = test.withBody(() => declared match {
    case None => test.body()
    case Some(bound) => startingBound.set(bound); try test.body() finally startingBound.remove()
  })
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+ new TestTransform("a leg's own bound of a case",test =>
    if(test.tags(RestartFlagOff)) bounded(test,restartFlagOffBound) else if(test.tags(RestartFlagOn)) bounded(test,restartFlagOnBound) else if(test.tags(WorkerRun)) bounded(test,workerRunBound)
    else if(test.tags(TwoLargeLanes)) bounded(test,twoLargeLanesBound) else if(test.tags(LeaseEndedRun)) bounded(test,leaseEndedRunBound) else test)
  private val large=LargeJobs.windows+1
  protected def deferrals(log: WorkerLog): List[String] = log.lines.filter(_.startsWith("large job deferred"))
  protected def claimLine(log: WorkerLog,job: UUID): List[String] = log.lines.filter(_.startsWith(s"job claimed jobId=$job"))
  /** Polls `value` until `done` (state the worker's fibers reach; the bound only ends a hung run). The bound is that of
    * a wait of "T5 worker run", the one case that polls: two minutes, or what the case's leg gives in their place
    * (`StoreAdapter.caseWait` with [[workerRunBound]]). A later case that polls gets that case's waits. */
  private def poll[A](value: IO[A])(done: A => Boolean): IO[A] = (IO.sleep(20.millis) *> value).iterateUntil(done).timeout(adapter.caseWait(2.minutes,workerRunBound))
  protected def admission(c: Config): ModelAdmission = ModelAdmission.make(c.indexing).unsafeRunSync()

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("T5 (D-d): lane 0 takes a younger sized job before an older unsized large one (the documented limit); once a class lane has sized the older one, it precedes every younger sized job, its age kept") { store(adapter) { s =>
    val c=s.config; val a=s.archive
    val older=a.ingest("a",windows(large,"older")).jobId; order(s,older,1,false)
    val younger=job(s,"b",5,false,Some(150)); val youngest=job(s,"c",6,true,Some(150))
    assertEquals(taken(a,lane0),younger)
    val log=new WorkerLog
    assert(worker(a,c,admission(c),log).onceInLane(freshLane).unsafeRunSync())
    assertEquals(deferrals(log).map(_.split(' ').take(6).mkString(" ")),List(s"large job deferred jobId=$older totalWindows=$large indexedWindows=$large"))
    val deferred=s.queueRow(older)
    assertEquals((deferred.state,deferred.attempts,deferred.fence,deferred.waitingSince,deferred.bulk,deferred.total,deferred.indexingEpoch),(JobState.Queued,0,2L,Some(base.plusSeconds(1)),Some(false),Some(large),0L))
    val next=claimed(claim(a,lane0))
    assertEquals((next.jobId,next.facts.map(_.step)),(older,Some(ClaimStep.Preferred)))
    assertEquals(taken(a,lane0),youngest)
  }}

  /** The admission a worker gets, recording in `events` when the large-job permit of `largeJobOwned` is acquired and released
    * (by the real semaphore's Resource) and, through the archive, each claim of lane 0. */
  private final class ObservedAdmission(real: ModelAdmission,events: ConcurrentLinkedQueue[String]) extends ModelAdmission {
    def annotationSession: Resource[IO,Unit] = real.annotationSession
    def largeJob: Resource[IO,Boolean] = real.largeJob.evalTap(admitted => IO(events.add(s"try $admitted")).void)
    def largeJobOwned: Resource[IO,Unit] =
      Resource.make(IO.unit)(_ => IO(events.add("released")).void).flatMap(_ => real.largeJobOwned).flatMap(_ => Resource.eval(IO(events.add("acquired")).void))
    def request(purpose: ModelWorkload): Resource[IO,Unit] = real.request(purpose)
  }
  /** The permit's history of one run, cancelled at "cancel": one acquisition before lane 0's first claim, held without a release
    * across at least `claims` claims of lane 0, released once, after the cancellation; no other lane tries it. */
  private def heldThroughout(events: List[String],claims: Int): Unit = {
    val permit=events.filter(event => event=="acquired" || event=="released" || event.startsWith("try"))
    assertEquals(permit,List("acquired","released"),s"one uninterrupted hold of the permit: $events")
    val (before,after)=events.span(_!="cancel")
    assert(before.indexOf("acquired")<before.indexOf("claim0") && !before.contains("released"),s"acquired before lane 0's first claim, held until the cancellation: $events")
    assert(before.count(_=="claim0")>=claims,s"lane 0 claimed at least $claims times under the one hold: $events")
    assertEquals(after.count(_=="released"),1,s"released by the cancellation: $events")
  }

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("T5: a Running incremental job whose lease ended, total 113 windows of which it indexes 10 (the incident's 1,013 and 10 scaled down), is reclaimed by a class lane and runs there without a deferral; today's lanes without the permit pass it".tag(LeaseEndedRun)) { store(adapter) { s =>
    val c=s.config; val a=s.archive
    val request=windows(103,"live")
    val first=a.ingest("a",request)
    val log=new WorkerLog
    assert(worker(a,c,admission(c),log).onceInLane(lane0).unsafeRunSync())
    assertEquals(a.session("a",first.sessionId).indexedRevision,Some(1),"the parent generation is published")
    val second=a.ingest("a",windows(113,"live").copy(requestId=UUID.randomUUID(),expectedRevision=1,source=request.source))
    assertEquals(second.sessionId,first.sessionId)
    s.plant(second.jobId)(row => Planted.leaseEnded(s)(row).copy(total=Some(113)))
    assertEquals(a.claim(a.knownProfiles,ClaimScope.AllOwners,300,LargeJobs.Skipped),None,"today's claim without the permit passes a job of 113 windows")
    assert(worker(a,c,admission(c),log).onceInLane(freshLane).unsafeRunSync())
    assertEquals(deferrals(log),Nil)
    assertEquals(claimLine(log,second.jobId).map(_.split(' ').filter(f => f.startsWith("lane=") || f.startsWith("reclaimed=")).mkString(" ")),List("lane=2 reclaimed=true"))
    assert(log.lines.exists(line => line.startsWith(s"publication started jobId=${second.jobId}") && line.contains("totalWindows=113") && line.contains("publication=incremental")),log.lines.filter(_.startsWith("publication")).mkString("\n"))
    assertEquals(s.queueRow(second.jobId).state,JobState.Complete)
    assertEquals(a.session("a",second.sessionId).indexedRevision,Some(2))
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("T5 worker run: only lane 0 ever runs a job of more than 100 windows; lane 0 acquires the large-job permit once and holds it across its claims until the run is cancelled; cancelled mid-job the job keeps its lease, is reclaimed after it ends, and lane 0 of the restarted worker, again holding the permit throughout, runs it to completion".tag(WorkerRun)) {
    val config=waiting(Fixtures.config(),lanes=3)
    store(adapter,config) { s =>
      val c=s.config; val a=s.archive
      val first=job(s,"a",0,false,Some(150))
      val big=a.ingest("b",windows(large,"big")).jobId; order(s,big,1,false)
      val small=List(job(s,"c",2,false),job(s,"a",3,true))
      val windowsRun=new ConcurrentLinkedQueue[(UUID,Int,Int)]() // job, lane, total of every progress report
      val deferred=new ConcurrentLinkedQueue[(UUID,Int)]()
      def archiveOf(events: ConcurrentLinkedQueue[String],published: Ref[IO,Set[UUID]]): SessionArchive = new ForwardingArchive(a) {
        override def claimInLane(profiles: Set[String],scope: ClaimScope,lease: Int,lane: ClaimLane): ClaimOutcome = {
          if(lane.index==0) events.add("claim0")
          super.claimInLane(profiles,scope,lease,lane)
        }
        override def progress(claim: Claim,done: Int,total: Int): Boolean = { windowsRun.add((claim.jobId,claim.facts.fold(-1)(_.lane),total)); super.progress(claim,done,total) }
        override def defer(claim: Claim,total: Int): Boolean = { deferred.add((claim.jobId,claim.facts.fold(-1)(_.lane))); super.defer(claim,total) }
        override def publishProblems(claim: Claim,rows: ProblemRows): Boolean = { val result=super.publishProblems(claim,rows); published.update(_+claim.jobId).unsafeRunSync(); result }
      }
      /** Runs the worker under `observe` (its fiber cancelled when `observe` ends, also on failure), then marks the cancellation. */
      var events=new ConcurrentLinkedQueue[String]()
      def claims(): Int = events.asScala.count(_=="claim0")
      def run(model: ProblemPassageAnnotator)(observe: Ref[IO,Set[UUID]] => IO[Unit]): List[String] = {
        events=new ConcurrentLinkedQueue[String]()
        (for {
          published <- Ref.of[IO,Set[UUID]](Set.empty)
          observed=new ObservedAdmission(admission(c),events)
          _ <- worker(archiveOf(events,published),c,observed,new WorkerLog,model).run.background.use(_ => observe(published) *> IO(events.add("cancel")).void)
        } yield ()).unsafeRunSync()
        events.asScala.toList
      }
      // Run 1: the model provider stops in the big job's window 50; the run is cancelled there.
      val blocked=Deferred.unsafe[IO,Unit]
      val one=run(new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          if(window.sourceJson.noSpaces.contains(s"big message ${50*ProblemPassages.maximumWindowFragments}\"")) blocked.complete(()) *> IO.never else annotator.annotate(owner,window,previous)
      })(published => blocked.get.timeout(adapter.caseWait(2.minutes,workerRunBound)) *> poll(published.get)(_==(first::small).toSet).void)
      heldThroughout(one,2)
      val held=s.queueRow(big)
      assertEquals((held.state,held.total),(JobState.Running,Some(large)),"cancelled mid-job, the job keeps its claim and lease")
      assert(held.until.exists(_.isAfter(s.now)))
      // The lease ends (fixture clock); the restarted worker reclaims the job.
      val ended=s.now.minusSeconds(1); s.plant(big)(_.copy(until=Some(ended)))
      val bigCalls=new java.util.concurrent.atomic.AtomicInteger(0)
      val counting=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          IO(if(window.sourceJson.noSpaces.contains("big message")) bigCalls.incrementAndGet()) *> annotator.annotate(owner,window,previous)
      }
      // Run 2 is cancelled after lane 0's next claim following the big job's completion.
      val two=run(counting)(published => poll(published.get)(_.contains(big)) *> IO(claims()).flatMap(done => poll(IO(claims()))(_>done)).void)
      heldThroughout(two,2)
      assertEquals(s.queueRow(big).state,JobState.Complete)
      val bigRuns=windowsRun.asScala.toList.filter((_,_,total) => total>LargeJobs.windows)
      assert(bigRuns.nonEmpty && bigRuns.forall((job,lane,_) => job==big && lane==0),s"only lane 0 runs more than ${LargeJobs.windows} windows: ${bigRuns.map(_._2).distinct}")
      assert(deferred.asScala.forall((job,lane) => job==big && lane!=0),s"only class lanes defer: ${deferred.asScala.toList}")
      assertEquals(bigCalls.get,large-50,"the reclaim keeps the 50 windows accepted before the cancellation and annotates the rest")
    }
  }

  // ---- Several large lanes (`indexing.largeLanes`), on what the server's loader gives ----
  /** The fixture's configuration with the capacity that the server's loader gives (Config.load, which decodes and
    * validates as a start does) for a file of `config.example.json` with this `indexing` section. */
  private def loaded(indexing: Json): Config = {
    val example=Wire.parse(Files.readString(Path.of("config.example.json"))).asObject.get
    val directory=Files.createTempDirectory("chronicle-config"); val file=directory.resolve("server.json")
    try {
      Files.writeString(file,Json.fromJsonObject(example.add("indexing",indexing)).noSpaces)
      Fixtures.config().copy(indexing=Config.load(file.toString).indexing)
    } finally { Files.deleteIfExists(file); Files.delete(directory) }
  }
  /** What a worker's lanes do on `s`, recorded at the archive's port: each claim of a lane (the lane, the job it took or
    * none), each progress report (job, lane, total), each deferral (job, lane) and the jobs whose publication returned. */
  private final class LaneRun(s: ContractStore) {
    val claims=new ConcurrentLinkedQueue[(Int,Option[UUID])]()
    val reports=new ConcurrentLinkedQueue[(UUID,Int,Int)]()
    val deferred=new ConcurrentLinkedQueue[(UUID,Int)]()
    val published=new ConcurrentLinkedQueue[UUID]()
    val archive: SessionArchive = new ForwardingArchive(s.archive) {
      override def claimInLane(profiles: Set[String],scope: ClaimScope,lease: Int,lane: ClaimLane): ClaimOutcome = {
        val outcome=super.claimInLane(profiles,scope,lease,lane)
        claims.add((lane.index,outcome match { case ClaimOutcome.Claimed(claim) => Some(claim.jobId); case _ => None })); outcome
      }
      override def progress(claim: Claim,done: Int,total: Int): Boolean = { reports.add((claim.jobId,claim.facts.fold(-1)(_.lane),total)); super.progress(claim,done,total) }
      override def defer(claim: Claim,total: Int): Boolean = { deferred.add((claim.jobId,claim.facts.fold(-1)(_.lane))); super.defer(claim,total) }
      override def publishProblems(claim: Claim,rows: ProblemRows): Boolean = { val result=super.publishProblems(claim,rows); published.add(claim.jobId); result }
    }
    def done(jobs: List[UUID]): Boolean = jobs.forall(published.contains)
    /** Whether each of `lanes` has made a claim that took nothing after the first `mark` claims. */
    def idleSince(mark: Int,lanes: Range): Boolean = { val later=claims.asScala.toList.drop(mark); lanes.forall(lane => later.contains((lane,None))) }
    /** The lanes that reported progress of a job of more than LargeJobs.windows windows. */
    def largeRuns: List[(UUID,Int)] = reports.asScala.toList.collect { case (job,lane,total) if total>LargeJobs.windows => (job,lane) }.distinct
  }
  /** Polls `value` until `done`, at most for `own`, or for what the case's leg gives in its place (`StoreAdapter.caseWait`
    * with the bound the leg declares for the case); a wait that ends by its time fails the case saying `what` did not
    * happen, with the value it last read. The wait only ends a hung run. On a leg that declares a bound for the case no
    * wait is shorter than that bound, whatever the leg's adapter gives (the ClickHouse leg's gives the bound itself; a
    * leg whose adapter gives a wait as it is gets the bound here): a wait begins after the case has begun, so one that
    * ends by its time has outlasted the case's bound, and it is the bound that fails a slow run. */
  private def awaited[A](what: String,own: FiniteDuration,declared: Option[FiniteDuration])(value: IO[A])(done: A => Boolean): IO[A] = {
    val wait=declared.fold(adapter.caseWait(own,None))(bound => adapter.caseWait(own,declared).max(bound))
    (IO.sleep(20.millis) *> value).iterateUntil(done).timeoutTo(wait,value.flatMap(last => IO.raiseError(new AssertionError(s"$what: $last"))))
  }
  private def claimedBy(log: WorkerLog,job: UUID): List[String] = claimLine(log,job).map(_.split(' ').filter(f => f.startsWith("lane=") || f.startsWith("step=")).mkString(" "))

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("large lanes, the server's loader on a configuration without indexing.largeLanes: the worker runs one sized job at a time, on lane 0: while the first stands in its window the second stays Queued without an attempt, every other lane claims and passes it, and the small jobs are published; released, lane 0 runs the second after the first") {
    val config=loaded(Json.obj("claimOrder"->Json.fromString("waiting"),"annotationSessions"->Json.fromInt(5)))
    store(adapter,config) { s =>
      val c=s.config; val lanes=c.indexing.annotationSessions
      val sized=List("a","b").zipWithIndex.map((owner,second) => job(s,owner,second,false,Some(150)))
      val small=List(job(s,"c",2,false),job(s,"c",3,true))
      val run=new LaneRun(s); val log=new WorkerLog
      val standing=Ref.unsafe[IO,Set[String]](Set.empty); val release=Deferred.unsafe[IO,Unit]
      // The sized jobs (owners a and b) stop in their window until the release; owner c's small ones are answered.
      val model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] =
          (if(owner=="c") IO.unit else standing.update(_+owner) *> release.get) *> annotator.annotate(owner,window,previous)
      }
      worker(run.archive,c,admission(c),log,model).run.background.use { _ => for {
        stood <- awaited("no sized job came to stand in its window with the small jobs published (standing owners, small jobs published)",2.minutes,None)(standing.get.map(now => (now,run.done(small))))((now,published) => now.nonEmpty && published).map(_._1)
        _ <- IO(assertEquals(stood,Set("a"),"the oldest sized job stands, alone"))
        mark <- IO(run.claims.size)
        _ <- awaited("not every other lane claimed and took nothing while the first sized job stood (claims: lane, job)",2.minutes,None)(IO(run.claims.asScala.toList.drop(mark)))(_ => run.idleSince(mark,1 until lanes))
        _ <- standing.get.map(now => assertEquals(now,Set("a"),"one sized job at a time"))
        _ <- IO {
          val waiting=s.queueRow(sized(1))
          assertEquals((waiting.state,waiting.attempts,waiting.total),(JobState.Queued,0,Some(150)),"the second sized job waits, no attempt charged")
          assertEquals(claimedBy(log,sized(1)),Nil)
        }
        _ <- release.complete(())
        _ <- awaited("released, the sized jobs were not both published (published jobs)",2.minutes,None)(IO(run.published.asScala.toList))(_ => run.done(sized))
      } yield () }.unsafeRunSync()
      assertEquals(sized.map(claimedBy(log,_)),List.fill(2)(List("lane=0 step=Preferred")),"lane 0 took both, each by its first step")
      assertEquals((sized++small).map(s.queueRow(_).state),List.fill(4)(JobState.Complete))
    }
  }
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("large lanes, the server's loader on a configuration with indexing.largeLanes 2: the worker runs two large jobs at once and no more: two of three jobs of 101 windows stand in their windows, on lanes 0 and 1, while the third is Queued, sized and without an attempt, every other lane claims and passes it, and the small jobs are published; only lanes 0 and 1 ever report more than 100 windows and only the other lanes defer; released, all three are published".tag(TwoLargeLanes)) {
    val config=loaded(Json.obj("claimOrder"->Json.fromString("waiting"),"annotationSessions"->Json.fromInt(5),"largeLanes"->Json.fromInt(2)))
    store(adapter,config) { s =>
      val c=s.config; val a=s.archive; val lanes=c.indexing.annotationSessions
      val tags=List("one","two","three")
      val big=tags.zip(owners).zipWithIndex.map { case ((tag,owner),second) => val id=a.ingest(owner,windows(large,tag)).jobId; order(s,id,second,false); tag -> id }.toMap
      val small=List(job(s,"a",3,false),job(s,"b",4,true))
      val run=new LaneRun(s); val log=new WorkerLog
      val standing=Ref.unsafe[IO,Set[String]](Set.empty); val release=Deferred.unsafe[IO,Unit]
      // A job of 101 windows stops in the first window it asks about until the release; the small jobs are answered.
      val model=new ScriptedAnnotator {
        def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry]): IO[ProblemPassages.Decision] = {
          val source=window.sourceJson.noSpaces
          tags.find(tag => source.contains(s"$tag message ")).fold(IO.unit)(tag => standing.update(_+tag) *> release.get) *> annotator.annotate(owner,window,previous)
        }
      }
      def waiting(stood: Set[String]): List[(JobState,Int,Option[Int])] = tags.filterNot(stood).map(tag => s.queueRow(big(tag))).map(row => (row.state,row.attempts,row.total))
      val settled=standing.get.map(stood => (stood,waiting(stood),run.done(small)))
      worker(run.archive,c,admission(c),log,model).run.background.use { _ => for {
        // What needs no publication of a large job comes first.
        state <- awaited("two large jobs did not come to stand in their windows with the third deferred and the small jobs published (standing; the others' state, attempts, windows; small jobs published)",2.minutes,twoLargeLanesBound)(settled) {
          (stood,others,published) => stood.size==tags.size || (stood.size==2 && others==List((JobState.Queued,0,Some(large))) && published)
        }
        stood=state._1
        _ <- IO(assertEquals(stood.size,2,s"no more than indexing.largeLanes large jobs stand in their windows at once: $stood"))
        _ <- IO(assertEquals(run.largeRuns.sortBy(_._2).map((job,lane) => (stood.map(big).contains(job),lane)),List((true,0),(true,1)),s"the two that stand report their windows on lanes 0 and 1, one each: ${run.largeRuns}"))
        mark <- IO(run.claims.size)
        _ <- awaited("not every other lane claimed and took nothing while two large jobs stood (claims: lane, job)",2.minutes,twoLargeLanesBound)(IO(run.claims.asScala.toList.drop(mark)))(_ => run.idleSince(mark,2 until lanes))
        _ <- settled.map(now => assertEquals((now._1,now._2),(stood,List((JobState.Queued,0,Some(large)))),"the third still waits, sized and without an attempt, and has not reached a window"))
        _ <- release.complete(())
        _ <- awaited("released, the three large jobs were not all published (published jobs)",5.minutes,twoLargeLanesBound)(IO(run.published.asScala.toList))(_ => run.done(big.values.toList))
      } yield () }.unsafeRunSync()
      assertEquals((big.values.toList++small).map(s.queueRow(_).state).distinct,List(JobState.Complete))
      assertEquals(run.largeRuns.map(_._1).toSet,big.values.toSet,"each of the three reported its windows")
      assert(run.largeRuns.forall((_,lane) => lane<2),s"only lanes 0 and 1 run more than ${LargeJobs.windows} windows: ${run.largeRuns}")
      assert(run.deferred.asScala.forall((job,lane) => big.values.toSet(job) && lane>=2),s"only the other lanes defer, and only the jobs of 101 windows: ${run.deferred.asScala.toList}")
      assertEquals(deferrals(log).size,run.deferred.size)
    }
  }

  /** T11: two head jobs Running with ended leases (a restart) behind 700 queued heads of lower source ids: one small, one of
    * 150 windows without a parent cut; younger sized jobs wait for lane 0. Returns the two, the 700 and the younger sized. */
  private def restartQueue(s: ContractStore): (UUID,UUID,List[UUID],List[UUID]) = {
    val a=s.archive
    val receipts=withPool(8)(pool => (0 until 702).map(_ => async(pool)(a.ingest("a",Fixtures.snapshot()))).map(_.get))
    val sorted=receipts.sortBy(_.sessionId.toString)
    val lower=sorted.take(700); val (small,large)=(sorted(700),sorted(701))
    // The large source's head is a revision of 150 windows (its first job never ran: no published parent).
    val big=a.ingest("a",windows(150,"restart").copy(source=s.headSnapshot("a",large.sessionId).source,expectedRevision=1)).jobId
    lower.foreach(r => order(s,r.jobId,100,true))
    order(s,small.jobId,10,true); order(s,big,11,true)
    s.plant(small.jobId)(row => Planted.leaseEnded(s)(row).copy(total=Some(1))); s.plant(big)(row => Planted.leaseEnded(s)(row).copy(total=Some(150)))
    val younger=List(job(s,"b",200,false,Some(150)),job(s,"c",201,true,Some(170)))
    (small.jobId,big,lower.map(_.jobId).toList,younger)
  }

  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("T11 (25 Nov restart), flag on: the small lease-ended head is taken at the bulk lane's next claim; the 150-window one is deferred by a class lane (lane 0 held back until the deferral commits), then taken by lane 0 before younger sized jobs; its age never changes".tag(RestartFlagOn)) { store(adapter) { s =>
    val c=s.config; val a=s.archive
    val (small,big,lower,younger)=restartQueue(s)
    val age=s.queueRow(big).waitingSince
    val first=claimed(claim(a,bulkLane))
    assertEquals((first.jobId,first.facts.map(f => (f.step,f.reclaimed))),(small,Some((ClaimStep.Preferred,true))))
    val log=new WorkerLog
    assert(worker(a,c,admission(c),log).onceInLane(bulkLane).unsafeRunSync())
    assertEquals(deferrals(log).map(_.split(' ').take(6).mkString(" ")),List(s"large job deferred jobId=$big totalWindows=150 indexedWindows=150"))
    assertEquals(claimLine(log,big).map(_.split(' ').filter(_.startsWith("reclaimed=")).mkString),List("reclaimed=true"))
    assertEquals((s.queueRow(big).state,s.queueRow(big).total,s.queueRow(big).attempts,s.queueRow(big).waitingSince),(JobState.Queued,Some(150),1,age))
    assert(worker(a,c,admission(c),log).onceInLane(lane0).unsafeRunSync())
    assertEquals((s.queueRow(big).state,s.queueRow(big).waitingSince),(JobState.Complete,age))
    assertEquals(claimLine(log,big).map(_.split(' ').filter(f => f.startsWith("lane=") || f.startsWith("step=")).mkString(" ")),List("lane=1 step=Preferred","lane=0 step=Preferred"))
    assertEquals(younger.map(s.queueRow(_).state),List(JobState.Queued,JobState.Queued))
    assertEquals(taken(a,lane0),younger.head)
    assertEquals(lower.map(s.queueRow(_).state).distinct,List(JobState.Queued))
  }}

  on(StorePart.Content,StorePart.Jobs)("T11 (25 Nov restart), flag off: today's claims take the 700 lower-id heads before either lease-ended head, with or without the permit".tag(RestartFlagOff)) { store(adapter,Fixtures.config()) { s =>
    val a=s.archive
    val (small,big,lower,_)=restartQueue(s)
    val claims=(0 until 700).map(i => a.claim(a.knownProfiles,ClaimScope.AllOwners,adapter.caseLease(300,restartFlagOffBound),if(i%4==0) LargeJobs.Admitted else LargeJobs.Skipped).get.jobId)
    assertEquals(claims.toSet,lower.toSet)
    assertEquals(a.claim(a.knownProfiles,ClaimScope.AllOwners,adapter.caseLease(300,restartFlagOffBound),LargeJobs.Skipped).map(_.jobId),Some(small))
    assertEquals(a.claim(a.knownProfiles,ClaimScope.AllOwners,adapter.caseLease(300,restartFlagOffBound),LargeJobs.Skipped).map(_.jobId),None,"without the permit the 150-window one is passed")
    assertEquals(a.claim(a.knownProfiles,ClaimScope.AllOwners,adapter.caseLease(300,restartFlagOffBound),LargeJobs.Admitted).map(_.jobId),Some(big))
  }}
}
final class ClaimOrderLargeDummyTest extends ClaimOrderLargeContract(MemoryAdapter)
/** The PostgreSQL leg; without the owned database of scripts/test-postgres.sh every case fails, as before the contract. */
final class ClaimOrderLargeTest extends ClaimOrderLargeContract(PostgresAdapter) with ClaimOrderRequiresPostgres
/** The ClickHouse leg: the one case of the suite that needs only content and jobs (the others drive a worker, whose
  * job begins with a publication's parent: slice A3 of the Chronicle ClickHouse design). */
final class ClaimOrderLargeClickHouseTest extends ClaimOrderLargeContract(chronicle.storage.clickhouse.ClickHouseAdapter) {
  /** The bound of "T11 (25 Nov restart), flag off: …" on the ClickHouse leg, and of that case alone: 20 minutes, where
    * the suite's bound is 5 (decided by the owner, decision Q328: "This one case gets a declared bound of 20 minutes on
    * the ClickHouse leg (about three times what was measured at a load of 50, as Q327's 15 minutes was), stated beside
    * it with the measurement; the suite's other cases keep 5 minutes there.").
    *
    * Measured, the case run alone on this leg. What the decision rested on: 411.5 s, at a 1-minute load of 50 at its
    * start and 48 to 58 during the run, where the suite's 5 minutes failed the case. Those 411.5 s were inflated by a
    * defect of this storage, which the suite's bound had hidden: a claim read every Running job of the asked owners,
    * so each of the case's 700 claims read more than the one before, and under the 20 minutes the case ran to its
    * end in 465 s and failed, its claims having outlasted its leases of 300 s (corrected in commit a6210ceca; what a
    * claim reads is ClickHouseJobsTest's since). After the correction the case passes: 224.4 s at a load of 50 at its
    * start and 31 to 54 during the run (mean 43). It ingests 702 sources from 8 threads, plants 702 jobs and makes
    * 700 claims: about 19,000 statements on this store, where an ingest is 11 to 12 statements, a plant of the
    * fixture 4 and a claim that takes a job 11. Nothing of the case was changed for the bound; the in-memory and the
    * PostgreSQL leg keep the suite's bound.
    *
    * Until the owner's decision Q387 this bound was not what limited the case on this leg: the case failed by its
    * own leases, not by the bound. Each of its 700 claims gave a lease of 300 s, on every leg; once the 700 claims
    * together took longer than those 300 s the first job's lease had ended, the rule rightly took that job again, and
    * the case's first assertion (the 700 claimed jobs are the 700 lower-id heads) failed, whatever bound was declared.
    * Measured, the case alone at b91aad6c8 with a print that is not committed: the 700 claims took 151.7 s (217 ms a
    * claim, each a poll of all owners over a queue of 702 jobs) of the case's 237 s, the queue before them 80.8 s, at
    * a 1-minute load of 35 to 61 during the claims (24 at the case's start; mean 44 over the run): half of what those
    * leases lasted.
    *
    * Since Q387 ("The lease is a value of the leg: 300 s in memory and on PostgreSQL as today; on the ClickHouse leg
    * the case's own bound there (20 minutes).") the case asks its adapter for the lease of its claims
    * (`StoreAdapter.caseLease`), with the bound its leg declares for it: on this leg each claim gives this bound, in
    * seconds, on the two other legs 300 s as before. A lease begins with its claim, after the case has begun, so
    * none ends before the bound has passed: claims that outlast a lease have outlasted the bound, and it is the
    * bound that fails the case. */
  private val restartFlagOffOnClickHouse: FiniteDuration=20.minutes
  override protected def restartFlagOffBound: Option[FiniteDuration] = Some(restartFlagOffOnClickHouse)
  /** The bound of "T11 (25 Nov restart), flag on…" on this leg: 15 minutes, by the owner's standing rule for a contract
    * case that does not fit this leg's bound (Q328: "that one case gets a declared bound there of three times its time
    * measured at a load of about 50, rounded up to a multiple of 5 minutes, stated beside it with the measurement").
    *
    * Measured, the case run alone on this leg and to its end under a scratch bound of 30 minutes, where it passed:
    * 282.6 s at a 1-minute load of 29 to 58 during the run (mean 42), and 268.0 s at a load of 27 to 39 (mean 31).
    * Three times 282.6 s is 848 s: 15 minutes. In the lane's run that first had the case on this leg (slice A3: it
    * drives a worker, whose job is published), at a load of 60 to 128, it ran for 406.8 s and the suite's 5 minutes
    * failed it. The case builds the queue of the restart, 702 sources and their jobs, as the case under today's order
    * does, and then has the worker's lanes index a head of 150 windows: on this store a window is 24 statements and
    * a claim 11. Nothing of the case is changed; the in-memory and the PostgreSQL leg keep the suite's bound. */
  private val restartFlagOnOnClickHouse: FiniteDuration=15.minutes
  override protected def restartFlagOnBound: Option[FiniteDuration] = Some(restartFlagOnOnClickHouse)
  /** The bound of "T5 worker run: …" on this leg: 10 minutes, by the owner's standing rule for a contract case that
    * does not fit this leg's bound (Q328: "that one case gets a declared bound there of three times its time measured
    * at a load of about 50, rounded up to a multiple of 5 minutes, stated beside it with the measurement"), which the
    * integrator applied to this case (slice H14-4).
    *
    * Measured, the case in three whole runs of this leg's lane (chronicle/scripts/test-clickhouse.sh in six groups,
    * this suite's group beside the five others), where it passed each time under the suite's 5 minutes: 147.7 s at a
    * 1-minute load of 38 to 53 during the case (median 50), 178.1 s at 45 to 79 (median 52) and 163.5 s at 48 to 70
    * (median 58). Three times 178.1 s is 534 s: 10 minutes. While no other group of the lane ran, the case took 97 to
    * 142 s in eleven runs. All but 3 to 4 s of the case are its two waits for the worker: 56 to 67 s until the first
    * run is in window 50 of the job of 101 windows, and 84 to 108 s until the second run has published the job. The
    * figures are of the engine of this tree (a14946bf4). Nothing of the case's body is changed for the bound; the
    * in-memory and the PostgreSQL leg keep the suite's bound.
    *
    * Each of the case's waits for the worker has a bound of its own in the case, two minutes, which only ends a hung
    * run (`poll`'s comment). On this leg the second took up to 108 s of them in those three runs, and 81 s while no
    * other group ran; in a serial run of the lane, during a burst of writes to the host's disk, the first outlasted
    * them and the case failed after 125.7 s (slice H14). So the wait is a value of the leg (decided by the integrator
    * under the owner's decision Q394; `StoreAdapter.caseWait`): on this leg each wait of the case is this bound, on
    * the two other legs two minutes as before. A wait begins after the case has begun, so none ends by its time
    * before the bound has passed: it is the bound that fails a slow run of the case. */
  private val workerRunOnClickHouse: FiniteDuration=10.minutes
  override protected def workerRunBound: Option[FiniteDuration] = Some(workerRunOnClickHouse)
  /** The bound of "large lanes, the server's loader on a configuration with indexing.largeLanes 2: …" on this leg: 15
    * minutes. It is declared ahead of a failure, not after one: the case fit this leg's 5 minutes in both of its
    * measurements. So it is no instance of the owner's standing rule, which is for a contract case that does not
    * fit a leg's bound (Q328: "that one case gets a declared bound there of three times its time measured at a load
    * of about 50, rounded up to a multiple of 5 minutes, stated beside it with the measurement"). It takes its value
    * from that rule's arithmetic and is declared by the precedent of "T5 worker run" above (the coordinator's
    * rulings 3 and 5 of unit LL, open to the owner's objection: the alternative is no declared bound, and the case
    * then fails by the leg's bound alone when the host is loaded).
    *
    * Measured on 2026-12-11, passing each time. Alone on this leg at f003c7648, to its end under a scratch bound of
    * 30 minutes: 225.9 s, at a 1-minute load of 30.3 to 54.6 during the case with a median of 37.7, below the rule's
    * "about 50"; one run, not repeated. In this leg's whole lane at 4638db9fd, under this bound: 240.0 s; the lane
    * ran from 15:23:44 to 15:58:01 UTC, began at a load of 47 and ended at 58, with one reading of 85 between. Three
    * times either time (678 s, 720 s), rounded up to a multiple of 5 minutes, is 15 minutes.
    *
    * Why it is declared although the case fit: in the lane, at a load of about 50, the case took four fifths of the
    * 5 minutes; the note of "T11 … flag on" above records 406.8 s in a lane at a load of 60 to 128 for a case of
    * 282.6 s alone, a ratio by which this case would not fit; and "T5 worker run" above was given its bound in the
    * same position (148 to 178 s in the lane, each run inside the 5 minutes). The case has a worker of five lanes
    * index and publish three jobs of 101 windows, two of them at once and the third after them, where that case has
    * one such job. Nothing of the case's body is changed for the bound; the in-memory, the PostgreSQL and the
    * MongoDB leg keep the suite's bound (on the MongoDB leg the case took 16.8 s alone and 22.9 s in that leg's
    * lane).
    *
    * Each of the case's waits for the worker has a bound of its own in the case, two minutes and, for the publication
    * of the three jobs, five, which only ends a hung run (`awaited`). On this leg each of them is this bound
    * (`StoreAdapter.caseWait`): a wait begins after the case has begun, so none ends by its time before the bound has
    * passed, and it is the bound that fails a slow run of the case. */
  private val twoLargeLanesOnClickHouse: FiniteDuration=15.minutes
  override protected def twoLargeLanesBound: Option[FiniteDuration] = Some(twoLargeLanesOnClickHouse)
  /** The bound of "T5: a Running incremental job whose lease ended, ..." on this leg: 15 minutes, by the owner's rule
    * for a case of a ClickHouse or MongoDB leg that exceeds its limit or comes within a tenth of it in an otherwise
    * passing run (decision Q604, 12 December 2026: such a case "gets a limit of about three times its largest measured
    * time, stated beside it with the measurements and reported each time. First use: T5 gets 15 minutes.").
    *
    * Measured, the case on this leg under the suite's 5 minutes, in whole runs of the leg's lane or of a verification
    * on a host shared with other suites and lanes (11 and 12 December 2026): it passed after 282.4 s, 288.2 s and
    * 289.6 s, each within a tenth of the bound; the bound failed it after 306.7 s, 325.3 s, 348.4 s and 369.3 s in
    * such runs and after 319.3 s run alone (one-minute load 86 at its start), and cut it at 301.3 s in a verification
    * at a load of about 100. Three times the longest passing time, 289.6 s, is 869 s: 15 minutes, which is also more
    * than twice the longest time seen. Nothing of the case's body is changed for the bound; the in-memory and the
    * PostgreSQL leg keep the suite's bound.
    *
    * The case waits for nothing by a time of its own: it runs the worker twice on the calling thread, so it is the
    * bound that fails a slow run of it. */
  private val leaseEndedRunOnClickHouse: FiniteDuration=15.minutes
  override protected def leaseEndedRunBound: Option[FiniteDuration] = Some(leaseEndedRunOnClickHouse)
}
