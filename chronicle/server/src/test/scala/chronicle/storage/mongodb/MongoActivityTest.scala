package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import java.time.{Clock, Instant, ZoneOffset}
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.{CompletableFuture, CountDownLatch, ExecutionException, FutureTask, TimeUnit}
import java.util.concurrent.locks.LockSupport
import ponygirls.mongodb.{MongoLimits, ReadUnit, ServerSuite, WriteUnit}
import scala.concurrent.duration.*

/** Sources with their revisions and jobs as an ingest and the units of a job leave them, planted through the writers
  * of the concerns that keep them: what the cases of MongoActivityTest arrange, and what MongoActivityMeasurement
  * measures over. */
private[mongodb] object ActivityPlanting {
  /** A job of `owner`'s `source` for `revision` under `profile`, queued as fresh work that waits since `since`: as
    * the head switch of an ingest queues one. */
  def queued(id: UUID, source: UUID, owner: String, revision: Int, profile: String, since: Instant): StoredJob =
    StoredJob(id, source, owner, revision, profile, JobState.Queued, 1L, UUID.randomUUID(), 0, None, None, None, 0, None, 0L, 0L, Some(since), Some(false), 0, 0L)
  /** A source of `owner` with `revisions` revisions, titled by `number`, under the collector of `namespace`, and a job
    * of `profile` for every revision: the head's queued since `since`, the older ones' ended superseded. Returns the
    * source and its jobs' ids, the head's last. */
  def source(unit: WriteUnit, owner: String, number: Int, namespace: String, revisions: Int, profile: String, since: Instant): (UUID, Vector[UUID]) = {
    val source = UUID.randomUUID()
    val base = Fixtures.snapshot()
    def described(revision: Int): IngestRequest = base.copy(source = SourceIdentity(namespace, "native", SourceFormat.Pi, source.toString, None),
      metadata = base.metadata.copy(title = f"session $number%06d revision $revision"))
    val jobs = (1 to revisions).toVector.map { revision =>
      MongoPlanting.revision(unit, source, revision, described(revision), None)
      val job = queued(UUID.randomUUID(), source, owner, revision, profile, since)
      JobDocs.put(unit, if (revision == revisions) job else job.superseded.copy(waitingSince = None, bulk = None))
      job.id
    }
    MongoPlanting.source(unit, source, owner, revisions, described(revisions), tombstone = false, None)
    (source, jobs)
  }
  /** `sources` sources of `owner`, each with `revisions` revisions and a job for every one ([[source]]), under seven
    * collectors, in units of `sourcesAUnit` sources. Returns the jobs' ids. */
  def plant(storage: MongoStorage, owner: String, profile: String, sources: Int, revisions: Int, sourcesAUnit: Int, since: Instant): Vector[UUID] =
    (0 until sources).grouped(sourcesAUnit).toVector.flatMap(group => storage.writing(unit =>
      group.toVector.flatMap(number => source(unit, owner, number, s"collector-${number % 7}/host", revisions, profile, since)._2)))
}

/** The Activity index on the MongoDB storage ([[MongoActivity]]): what the contracts cannot arrange on this store, over
  * sources, revisions and jobs that the suite plants through the writers of the concerns that keep them, and over
  * the real claims and failure records of those jobs. A read of more revisions than one statement names; what the
  * reads cost and that each goes by an index; the bound of time that the statements of a hint's read travel with;
  * what Activity shows of a job after the units that change it, and of a source's published revision, and what it
  * leaves out; a registered profile that this deployment does not execute; the ranks of the claim-order reads in the
  * store's own order of owners, against real claims. What every store has of Activity is ActivityContract's and
  * ActivityClaimOrderContract's, whose MongoDB legs run the cases this storage has the parts for. */
final class MongoActivityTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private val profiles = IndexProfileCatalog.current(config).knownProfiles
  private val user = UserInfo("a", "a", List(Scope.Read))
  private val at = Instant.now().truncatedTo(ChronoUnit.SECONDS)
  private def started(fixture: MongoFixture, of: Config): MongoStorage = {
    val storage = fixture.storage(of)
    storage.start(ArchiveDeclaration.of(of, IndexProfileCatalog.current(of)), _ => ())
    storage
  }
  private def started(fixture: MongoFixture): MongoStorage = started(fixture, config)
  private def activity(storage: MongoStorage): MongoActivity = storage.activity(ActivityClaimOrderView.of(config), Clock.fixed(at, ZoneOffset.UTC))
  private def jobs(limit: Int, cursor: Option[String]): ActivityJobsQuery = ActivityJobsQuery(None, ActivityJobScope.All, "", ActivityJobSort.JobId, SortDirection.Asc, cursor, limit)
  private def claimed(limit: Int): ActivityClaimOrderJobsQuery = ActivityClaimOrderJobsQuery(jobs(limit, None), None)
  private val collectors = ActivityQuery("", ActivityCollectorSort.CollectorId, SortDirection.Asc, None, 100)
  private def code(body: => Any): String = intercept[DomainError](body).code
  private def hintDeadline(): MongoHintDeadline = new MongoHintDeadline(ContentLimits.production.admittedStatement, () => System.nanoTime())
  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def report(collector: String): CollectorProgressUpdate =
    CollectorProgressUpdate(collector, 1, UUID.randomUUID(), CollectorPhase.Uploading, at.toString, CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 7L), 100L, 90L, Some(10L), None)
  /** The statements of Activity's reads, as the server names them ([[Statement.named]]): the reads of the viewer's
    * user, of its target and of its target's profile, each by its id; of the owner's collectors, sources and jobs; of
    * the revisions' descriptions; and of the queue, which are every target, every user, every unfinished job and the
    * sources of the other owners' unfinished jobs. */
  private val Preference = "ponygirls_indexing_preferences query"
  private val Viewer = List("ch_users query", "ch_targets query", "ch_profiles query", Preference)
  private val Owned = List("ch_collectors query", "ch_sources query", "ch_purged_sources query", "ch_jobs query")
  private val Described = "ch_revisions query"
  private val Epoch = List.fill(2)("ch_epochs query")
  private val Queue = List("ch_targets query", "ch_users query") ++ List.fill(config.users.size)(Preference) ++ List("ch_purged_sources query", "ch_jobs query", "ch_sources query")

  test("a read names at most a thousand revisions a statement and reads the others by further statements of its unit: an owner of 1,100 jobs of 110 sources, a job a revision, is read by one statement of its sources, one of its jobs and two of its revisions, each by an index, and the list with its total holds every job") { MongoFixture { fixture =>
    val storage = started(fixture)
    val planted = ActivityPlanting.plant(storage, "a", config.profile, 110, 10, 20, at.minusSeconds(60))
    assert(planted.size > MongoActivity.IdsAStatement && planted.size <= 2 * MongoActivity.IdsAStatement)
    val index = activity(storage)
    val log = new StatementLog(fixture)
    try {
      var first = Option.empty[ActivityJobsResult]
      val statements = log.during { first = Some(index.jobs("a", jobs(100, None))) }
      assertEquals(statements.filterNot(_.further).map(_.named).toList, Viewer ++ Owned ++ List(Described, Described) ++ Epoch)
      assert(!statements.exists(_.scanned), statements.toString)
      def answered(collection: String): Long = statements.filter(_.collection == collection).map(_.answered).sum
      assertEquals((answered("ch_sources"), answered("ch_jobs"), answered("ch_revisions")), (110L, 1100L, 1100L))
      assertEquals(first.map(_.total), Some(1100L))
    } finally log.close()
    def all(cursor: Option[String], found: List[UUID]): List[UUID] = {
      val page = index.jobs("a", jobs(100, cursor))
      val so = found ++ page.jobs.map(_.job.id)
      if (page.nextCursor.isEmpty) so else all(page.nextCursor, so)
    }
    assertEquals(all(None, Nil), planted.map(_.toString).sorted.map(UUID.fromString).toList)
    val summary = index.summary(user, collectors)
    assertEquals((summary.archiveHeads, summary.current.total, summary.historical.total, summary.totalCollectors), (110L, 110L, 990L, 7L))
  }}

  test("what Activity's reads cost: the viewer's user, its target and the target's profile, each by its id, the owner's collectors, its sources and its jobs, and the revisions' descriptions by their keys; a claim-order read adds every target and every user, every unfinished job and the sources of the other owners' such jobs; every statement but the two that read the targets and the users whole goes by an index. The statements of a hint's read travel with the bound of time that the hint gives, the two reads of the viewer by its id with the store's") { MongoFixture { fixture =>
    val storage = started(fixture)
    ActivityPlanting.plant(storage, "a", config.profile, 5, 1, 5, at.minusSeconds(60))
    ActivityPlanting.plant(storage, "b", config.profile, 3, 1, 3, at.minusSeconds(60))
    assertEquals(storage.collectors.update("a", report("collector-0"), at), CollectorProgressAck(1, true))
    val index = activity(storage)
    val log = new StatementLog(fixture)
    val whole = List("ch_targets query", "ch_users query")
    try {
      def cost(what: String, expected: List[String], scans: List[String])(read: => Any): Unit = {
        val statements = log.during { read; () }
        val runs = 21
        val took = (1 to runs).map { _ => val began = System.nanoTime(); read; (System.nanoTime() - began) / 1e6 }.sorted
        println(f"chronicle-mongodb cost: $what: ${statements.size}: ${statements.mkString("; ")}; median of $runs ${took(runs / 2)}%.1f ms (load $load)")
        assertEquals(statements.map(_.named).toList, expected, what)
        assertEquals(statements.filter(_.scanned).map(_.named).toList, scans, what)
      }
      val ordinary = Viewer ++ Owned ++ List(Described)
      cost("ActivityIndex.jobs, a page of an owner's 5 jobs", ordinary ++ Epoch, Nil)(assertEquals(index.jobs("a", jobs(50, None)).total, 5L))
      cost("ActivityIndex.summary, an owner's collectors", ordinary ++ Epoch, Nil)(assertEquals(index.summary(user, collectors).collectors.map(_.current.total).sum, 5L))
      cost("ActivityIndex.claimOrderSummary", ordinary ++ Queue ++ Epoch, whole)(assertEquals(index.claimOrderSummary(user).queue.fresh.claimable, 5L))
      cost("ActivityIndex.claimOrderJobs", ordinary ++ Queue ++ Epoch, whole)(assertEquals(index.claimOrderJobs("a", claimed(50)).jobs.size, 5))
      val badCursor = jobs(50, Some("not an encoded cursor"))
      val refused = log.during {
        assertEquals(intercept[DomainError](index.jobs("a", badCursor)).code, "invalid")
        assertEquals(intercept[DomainError](index.claimOrderJobs("a", ActivityClaimOrderJobsQuery(badCursor, None))).code, "invalid")
      }
      assert(!refused.exists(_.collection == "ch_epochs"), "a page that failed materialization did not reach its epoch check")
      // What the hints of an expression read: no profile is asked, and every statement of the read travels under its
      // bound, the reads of the viewer by its id among them.
      var elapsed = 0L
      val hintClock = () => { elapsed += 1.milli.toNanos; elapsed }
      val deadline = new MongoHintDeadline(ContentLimits.production.admittedStatement, hintClock)
      val hinted = log.during(assertEquals(index.read("a", at, deadline).jobs.size, 5))
      assertEquals(hinted.map(_.named).toList, Viewer.take(2) ++ List(Preference) ++ Owned ++ List(Described))
      val store = ServerSuite.Limits.statement.toMillis
      val bounds = hinted.map(_.bound.getOrElse(fail("missing hint statement limit")))
      assert(bounds.forall(_ <= ContentLimits.production.admittedStatement.toMillis))
      assert(bounds.sliding(2).forall { pair => pair.head >= pair.last }, bounds.toString)
      assert(bounds.head > bounds.last, bounds.toString)
      assertEquals(log.during { index.jobs("a", jobs(50, None)); () }.map(_.bound).toList, List.fill(11)(Some(store)), "Activity's own reads have the store's bound of a statement")
    } finally log.close()
  }}

  test("production Activity snapshots and the cooperative hint deadline use the deployment's normal timings") {
    assertEquals(MongoLimits.production.unit, 45.seconds)
    assertEquals(MongoLimits.production.statement, 20.seconds)
    assertEquals(ContentLimits.production.admittedStatement, 5.seconds)
  }

  private abstract class ObservedReads(storage: MongoStorage, private[mongodb] val limits: Limits) extends StorageUnits {
    override protected def deployment: Config = config
    override protected def executable: IndexProfileCatalog = IndexProfileCatalog.current(config)
    export storage.{ownerIndexing, prepareAccounts, writing, unit, within, direct, refusing}
  }

  test("a list, a collector summary and a hint exceeding a short read unit all fail whole as DeadlineExceeded") { MongoFixture { fixture =>
    val storage = started(fixture)
    val planted = ActivityPlanting.plant(storage, "a", config.profile, 110, 10, 20, at.minusSeconds(60))
    val hint = ExpressionHintQuery(ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None), "collector:", "collector:".length, 20)
    val view = ActivityClaimOrderView.of(config)
    val clock = Clock.fixed(at, ZoneOffset.UTC)
    val catalog = IndexProfileCatalog.current(config)
    val unitLimit = 2.seconds
    val short = fixture.storage(fixture.db.store(ServerSuite.Limits.copy(unit = unitLimit)), config, Limits.production, UnitSeam.none)
    val barrierLimit = 10.seconds
    def index(units: StorageUnits): MongoActivity = new MongoActivity(units, catalog, view, clock)
    val log = new StatementLog(fixture)
    try {
      def acrossExpiry[A](name: String, firstEpochReads: Int)(read: StorageUnits => A)(verify: A => Unit): Unit = {
        verify(read(short))
        val materialized = new CompletableFuture[Deadline]()
        val release = new CountDownLatch(1)
        val held = new ObservedReads(short, short.limits) {
          private[mongodb] def reading[B](work: ReadUnit => B): B = short.reading { admitted =>
            // This clock starts inside the admitted unit, so its deadline cannot precede the runtime's.
            val until = unitLimit.fromNow
            val answer = work(admitted)
            if (!materialized.isDone) {
              // Mark the boundary with an indexed miss in this snapshot. Inspect the trace after release,
              // without an observer query against the profiler while the snapshot is held.
              Sources.get(admitted, new UUID(0L, 0L), None)
              materialized.complete(until)
              release.await()
            }
            answer
          }
        }
        val statements = log.during {
          val result = new FutureTask[A](() => read(held))
          val worker = new Thread(result, "mongo-activity-expiry")
          worker.setDaemon(true)
          worker.start()
          try {
            val until = materialized.get(barrierLimit.toNanos, TimeUnit.NANOSECONDS)
            assert(!result.isDone, s"$name must not return the materialized answer before the unit accepts it")
            while (until.hasTimeLeft()) LockSupport.parkNanos(until.timeLeft.toNanos)
            release.countDown()
            val failure = intercept[ExecutionException](result.get(barrierLimit.toNanos, TimeUnit.NANOSECONDS)).getCause
            val trace = new java.io.StringWriter()
            failure.printStackTrace(new java.io.PrintWriter(trace))
            assertEquals(StorageFailure.classOf(failure), Some(StorageFailureClass.DeadlineExceeded), s"$name\n$trace")
          } finally {
            release.countDown()
            worker.join(barrierLimit.toMillis)
          }
        }
        def returned(collection: String): Long = statements.iterator.filter(_.collection == collection).map(_.answered).sum
        assertEquals(returned("ch_sources"), 110L, name)
        assertEquals(returned("ch_jobs"), planted.size.toLong, name)
        assertEquals(returned("ch_revisions"), planted.size.toLong, name)
        assertEquals(statements.count(_.collection == "ch_epochs"), firstEpochReads, name)
        val boundary = statements.filter(statement => statement.collection == "ch_sources" && statement.answered == 0L)
        assertEquals(boundary, statements.takeRight(1), s"$name must send nothing after the snapshot's boundary marker")
      }
      acrossExpiry("list", 1)(units => index(units).jobs("a", jobs(50, None))) { page =>
        assertEquals((page.jobs.size, page.total), (50, planted.size.toLong))
      }
      acrossExpiry("summary", 1)(units => index(units).summary(user, collectors)) { summary =>
        assertEquals((summary.archiveHeads, summary.current.total, summary.historical.total), (110L, 110L, 990L))
      }
      acrossExpiry("hint", 0)(units => new CorpusExpressionHintIndex(new MongoExpressionHints(units, index(units), clock)).hints("a", hint)) { answer =>
        assertEquals(answer.hints.map(_.label), (0 until 7).map(n => s"collector-$n/host").toList)
      }
    } finally log.close()
  }}

  test("an Activity hint expires during local evaluation after the corpus has been read") { MongoFixture { fixture =>
    val storage = started(fixture)
    ActivityPlanting.plant(storage, "a", config.profile, 2, 1, 2, at.minusSeconds(60))
    val clock = Clock.fixed(at, ZoneOffset.UTC)
    val budget = storage.limits.content.admittedStatement.toNanos
    val log = new StatementLog(fixture)
    try {
      for (expire <- List(false, true)) {
        var corpusRead = false
        val observed = new ObservedReads(storage, storage.limits) {
          private[mongodb] def reading[A](work: ReadUnit => A): A = {
            val result = storage.reading(work)
            corpusRead = true
            result
          }
        }
        // Leave time for the return from the snapshot and the first job's evaluation. The next job sees expiry.
        val localTimes = Iterator(budget - 1L, budget - 1L) ++ Iterator.continually(budget)
        val nanos = () => if (!corpusRead) 0L else if (expire) localTimes.next() else budget - 1L
        val hints = new MongoExpressionHints(observed, new MongoActivity(observed, IndexProfileCatalog.current(config), ActivityClaimOrderView.of(config), clock), clock, nanos)
        val target = ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None)
        def read(): HintValues = hints.read("a", target, Some(HintField.Collector), "collector-", 20)
        val statements = log.during {
          if (expire) assertEquals(intercept[StorageFailure](read()).failureClass, StorageFailureClass.DeadlineExceeded)
          else assertEquals(read().values, List("collector-0/host", "collector-1/host"))
        }
        assertEquals(statements.last.collection, "ch_revisions")
        assertEquals(statements.last.answered, 2L)
      }
    } finally log.close()
  }}

  test("the generated-tag hint shares one deadline with its final epoch fence, and cannot start that fence or return an answer after expiry") { MongoFixture { fixture =>
    val storage = started(fixture)
    val snapshot = Fixtures.snapshot()
    val source = UUID.randomUUID()
    storage.writing { unit =>
      MongoSearchCorpus.source(unit, "a", source, snapshot)
      MongoSearchCorpus.switched(unit, "a", source, UUID.randomUUID(), 1, config.profile, snapshot, None, 0, List("generated"))
      ()
    }
    val clock = Clock.fixed(at, ZoneOffset.UTC)
    val short = Limits.production.copy(content = ContentLimits.production.copy(admittedStatement = 500.millis))
    val budget = short.content.admittedStatement.toNanos
    val log = new StatementLog(fixture)
    try {
      // Advance the hint's monotonic clock at the second snapshot boundary; MongoDB still executes the real reads.
      def atFence(elapsed: Long, before: Boolean, expectExpiry: Boolean): Vector[Statement] = {
        var ticks = 0L
        val timed = new ObservedReads(storage, short) {
          private var reads = 0
          private[mongodb] def reading[A](work: ReadUnit => A): A = {
            reads += 1
            storage.reading { unit =>
              if (reads == 2 && before) ticks = elapsed
              val result = work(unit)
              if (reads == 2 && !before) ticks = elapsed
              result
            }
          }
        }
        val hints = new MongoExpressionHints(timed, activity(storage), clock, () => ticks)
        def read(): HintValues = hints.read("a", ExpressionHintTarget.Archive(), Some(HintField.Tag), "gen", 20)
        log.during {
          if (expectExpiry) {
            assertEquals(intercept[StorageFailure](read()).failureClass, StorageFailureClass.DeadlineExceeded)
            assert(ticks >= budget)
          } else assertEquals(read().values, List("generated"))
        }
      }
      def fences(statements: Vector[Statement]): Int = statements.count(_.collection == "ch_epochs")
      assertEquals(fences(atFence(budget - 1L, before = false, expectExpiry = false)), 2)
      assertEquals(fences(atFence(budget, before = true, expectExpiry = true)), 1)
      assertEquals(fences(atFence(budget, before = false, expectExpiry = true)), 2)
    } finally log.close()
  }}

  test("what Activity shows of a job is the job's document as the unit that changed the job left it: a queued job; the job that a claim took, Running under its lease; a Running attempt of another indexing epoch than its owner's, listed parked without its lease; the code and the stage of a failure's record. The latest time of a job's revision is its messages' where they have one, before its description's end and start. A source's published revision is shown while the owners' indexing is on. A job whose revision the store does not hold and a head without its revision are left out") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (source, timed, bare) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val base = Fixtures.snapshot()
    val described = base.copy(metadata = base.metadata.copy(title = "shown", startedAt = Some("2026-01-01T00:00:00Z"), endedAt = Some("2026-01-02T00:00:00Z")))
    val job = ActivityPlanting.queued(UUID.randomUUID(), source, "a", 2, config.profile, at.minusSeconds(60))
    storage.writing { unit =>
      MongoPlanting.revision(unit, source, 1, described, None)
      MongoPlanting.revision(unit, source, 2, described, Some(Instant.parse("2026-01-02T03:04:05.123456789Z")))
      MongoPlanting.source(unit, source, "a", 2, described, tombstone = false, Some(1))
      JobDocs.queued(unit, job)
    }
    val index = activity(storage)
    def listed: List[ActivityJob] = index.jobs("a", jobs(10, None)).jobs
    def shown: (JobState, Int, Option[String], Boolean, Option[String], Option[IndexingFailureStage]) = {
      val row = listed.find(_.job.id == job.id).get
      assertEquals((row.lastTimestamp, row.session.metadata.title, row.session.revision, row.session.indexedRevision, row.session.view.revision), (Some("2026-01-02T03:04:05.123456789Z"), "shown", 2, Some(1), 2))
      (row.job.state, row.job.attempts, row.leaseExpiresAt, row.leaseActive, row.job.error, row.job.failureStage)
    }
    val queued = (JobState.Queued, 0, Option.empty[String], false, Option.empty[String], Option.empty[IndexingFailureStage])
    assertEquals(shown, queued)
    val claim = storage.claim(profiles, ClaimScope.Owner("a"), 300).getOrElse(fail("a queued job is free"))
    assertEquals(claim.jobId, job.id)
    val running = shown
    assertEquals((running._1, running._2, running._4, running._3.nonEmpty), (JobState.Running, 1, true, true))
    // A Running attempt of another indexing epoch than its owner's is listed parked, as a status page shows it.
    def epoch(of: Long): Unit = storage.writing(unit => JobDocs.put(unit, JobDocs.get(unit, job.id).get.copy(indexingEpoch = of)))
    epoch(1L)
    assertEquals(shown, queued)
    epoch(0L)
    assertEquals(shown, running)
    // A deployment whose owners' indexing is off shows no published revision, and the Running attempt parked.
    assert(config.indexingPolicy.defaultEnabled)
    val off = config.copy(indexingPolicy = config.indexingPolicy.copy(defaultEnabled = false))
    val closed = fixture.storage(off).activity(ActivityClaimOrderView.of(off), Clock.fixed(at, ZoneOffset.UTC)).jobs("a", jobs(10, None)).jobs.find(_.job.id == job.id).get
    assertEquals((closed.session.indexedRevision, closed.job.state, closed.job.attempts, closed.leaseExpiresAt, closed.leaseActive), (None, JobState.Queued, 0, None, false))
    storage.fail(claim, "model-timeout", IndexingStage.Embedding)
    assertEquals(shown, (JobState.Queued, 1, None, false, Some("model-timeout"), Some(IndexingFailureStage.Embedding)))
    // What the store does not hold is left out: a source whose head revision it does not hold, with its job, and a job
    // of a revision that it does not hold. A revision without a time of a message shows its description's end.
    storage.writing { unit =>
      MongoPlanting.source(unit, bare, "a", 1, described, tombstone = false, None)
      JobDocs.put(unit, ActivityPlanting.queued(UUID.randomUUID(), bare, "a", 1, config.profile, at))
      JobDocs.put(unit, ActivityPlanting.queued(UUID.randomUUID(), source, "a", 3, config.profile, at))
      MongoPlanting.revision(unit, timed, 1, described, None)
      MongoPlanting.source(unit, timed, "a", 1, described, tombstone = false, None)
      JobDocs.put(unit, ActivityPlanting.queued(UUID.randomUUID(), timed, "a", 1, config.profile, at))
    }
    assertEquals(listed.map(_.job.sessionId).toSet, Set(source, timed), "the jobs of the revisions that the store holds, under the heads that it holds")
    assertEquals(listed.find(_.job.sessionId == timed).map(_.lastTimestamp), Some(Some("2026-01-02T00:00:00Z")), "the end of the description where no message has a time")
    assertEquals(index.summary(user, collectors).archiveHeads, 2L)
  }}

  test("the claim-order reads answer for an owner whose target is a profile that the store has registered and this deployment does not execute: over a storage of a rotated configuration on the same database, which no start of its own prepared, the owner's jobs read ProfileNotRun without a rank and the queue counts them, and the job list and the summary are refused `unavailable`; a target whose profile no start registered is `unavailable` to every read") { MongoFixture { fixture =>
    val storage = started(fixture)
    val planted = ActivityPlanting.plant(storage, "a", config.profile, 2, 1, 2, at.minusSeconds(60)).toSet
    val rotated = config.copy(annotation = config.annotation.copy(revision = "synthetic-rotation"))
    val executed = IndexProfileCatalog.current(rotated)
    assert(!executed.knownProfiles(config.profile))
    // Another deployment on the same store: it executes the rotated catalog's profile, not the owners' target.
    val index = fixture.storage(rotated).activity(ActivityClaimOrderView.of(rotated), Clock.fixed(at, ZoneOffset.UTC))
    val listed = index.claimOrderJobs("a", claimed(50))
    assertEquals(listed.page.jobs.map(_.job.id).toSet, planted)
    assertEquals(listed.jobs.map(job => (job.waiting, job.ahead)), List.fill(2)((Option[ActivityJobWaiting](ActivityJobWaiting.ProfileNotRun()), Option.empty[Long])))
    val queue = index.claimOrderSummary(user).queue
    assertEquals((queue.fresh.queued, queue.fresh.claimable, queue.awaitingLarge), (2L, 0L, 0L))
    assertEquals(code(index.jobs("a", jobs(50, None))), "unavailable", "the job list of a deployment that does not execute the owner's target")
    assertEquals(code(index.summary(user, collectors)), "unavailable")
    assertEquals(index.read("a", at, hintDeadline()).jobs.map(_.job.id).toSet, planted, "what the hints read asks no profile")
    // The deployment whose start registered the profile reads all four.
    val own = activity(storage)
    assertEquals((own.jobs("a", jobs(50, None)).total, own.summary(user, collectors).current.total, own.claimOrderSummary(user).queue.fresh.claimable), (2L, 2L, 2L))
    // A target whose profile no start registered: unavailable to every read, of either deployment.
    storage.writing(Targets.put(_, "b", OwnerTarget("a-profile-no-start-registered", 1L)))
    val other = UserInfo("b", "b", List(Scope.Read))
    List(own, index).foreach { of =>
      List[() => Any](() => of.claimOrderSummary(other), () => of.claimOrderJobs("b", claimed(50)), () => of.jobs("b", jobs(50, None)), () => of.summary(other, collectors))
        .foreach(read => assertEquals(code(read()), "unavailable"))
    }
    // An owner that is disabled, and one that the store does not know, is unauthorized to every read.
    storage.writing(Users.enable(_, "c", false))
    List("c", "nobody").foreach { owner =>
      val unknown = UserInfo(owner, owner, List(Scope.Read))
      List[() => Any](() => own.claimOrderSummary(unknown), () => own.claimOrderJobs(owner, claimed(50)), () => own.jobs(owner, jobs(50, None)), () => own.summary(unknown, collectors),
        () => own.read(owner, at, hintDeadline())).foreach(read => assertEquals(code(read()), "unauthorized", owner))
    }
  }}

  test("the ranks of the claim-order reads are counted in the order in which this store's claim asks the owners, the bytes of their ids: of two owners whose ids order one way by UTF-16 code units and the other way by UTF-8 bytes, under today's order with one lane, successive real claims take the jobs in the order of their ranks, owner by owner and within an owner by their sources' ids; an owner's `largeAhead` is the place of its sized job among those claims; the job of a removed source is no candidate, takes no rank and is taken by no claim") { MongoFixture { fixture =>
    // U+1F600 is two UTF-16 units of which the first is D83D, below U+FF21's one unit; its UTF-8 bytes begin F0, above U+FF21's EF.
    val (astral, wide) = ("\uD83D\uDE00 owner", "\uFF21 owner")
    assert(astral < wide && JobDocs.textOrder.lt(wide, astral), "the two ids order differently by UTF-16 code units and by UTF-8 bytes")
    val declaring = config.copy(users = config.users ++ List(astral -> "astral", wide -> "wide").map((id, login) => config.users.head.copy(id = id, login = login)))
    val storage = started(fixture, declaring)
    val since = at.minusSeconds(60)
    val planted = List("b" -> 1, astral -> 3, wide -> 3).flatMap((owner, count) => storage.writing(unit =>
      (0 until count).toList.map(number => owner -> ActivityPlanting.source(unit, owner, number, "collector/host", 1, config.profile, since))))
    // One job of each of the two owners is sized: it awaits the large-job permit, which every claim of a single lane has.
    val sized = List(astral, wide).map(owner => owner -> planted.filter(_._1 == owner).last._2._2.last).toMap
    storage.writing(unit => sized.values.foreach(job => JobDocs.put(unit, JobDocs.get(unit, job).get.copy(total = Some(150)))))
    // A removed source of the first owner in the order, with a queued job: no candidate.
    storage.writing { unit =>
      val removed = UUID.randomUUID()
      val described = Fixtures.snapshot()
      MongoPlanting.revision(unit, removed, 1, described, None)
      MongoPlanting.source(unit, removed, "b", 1, described, tombstone = true, None)
      JobDocs.put(unit, ActivityPlanting.queued(UUID.randomUUID(), removed, "b", 1, config.profile, since))
    }
    val index = storage.activity(ActivityClaimOrderView(ClaimOrderMode.SourceId, 1), Clock.fixed(at, ZoneOffset.UTC))
    val advertised = List("b", astral, wide).flatMap(owner => index.claimOrderJobs(owner, claimed(50)).jobs.flatMap(job => job.ahead.map(job.jobId -> _))).sortBy(_._2)
    assertEquals(advertised.map(_._2), (0L until 7L).toList, "every candidate has a rank, 0 to 6 without gaps across the owners")
    val heads = planted.map((owner, source) => source._2.last -> (owner, source._1)).toMap
    assertEquals(advertised.map(rank => heads(rank._1)._1), List("b") ++ List.fill(3)(wide) ++ List.fill(3)(astral), "the owners in the order of the bytes of their ids")
    List(astral, wide).foreach { owner =>
      val sources = advertised.map(rank => heads(rank._1)).filter(_._1 == owner).map(_._2)
      assertEquals(sources, sources.sorted(using ClaimRule.sourceOrder), s"the sources of $owner in the order of their ids")
    }
    val large = sized.map((owner, _) => owner -> index.claimOrderSummary(UserInfo(owner, owner, List(Scope.Read))).queue.largeAhead)
    assertEquals(large, sized.map((owner, job) => owner -> advertised.find(_._1 == job).map(_._2)), "an owner's largeAhead is the rank of its sized job")
    val taken = advertised.map(_ => storage.claim(profiles, ClaimScope.AllOwners, 300, LargeJobs.Admitted).map(_.jobId))
    assertEquals(storage.claim(profiles, ClaimScope.AllOwners, 300, LargeJobs.Admitted), None, "no candidate was left unranked")
    assertEquals(taken, advertised.map(rank => Option(rank._1)), "successive real claims take the jobs in the order of their ranks")
    assertEquals(large, sized.map((owner, job) => owner -> Option(taken.indexOf(Some(job)).toLong)), "an owner's largeAhead is the place of its sized job among the claims")
  }}
}

/** Owned-server measurement, not a lane case. Run under `nix/tests/with-owned-mongodb.py`:
  * `chronicleServer/Test/runMain chronicle.storage.mongodb.MongoActivityMeasurement 24000`.
  * The argument is the number of sources of the dominant owner, not the number of jobs. */
object MongoActivityMeasurement {
  private val Owner = "a"
  private val Minority = "b"
  private val MinoritySources = 32
  private val CollectorCount = 24
  private val SourcesAUnit = 100
  private val JobPageSize = 100
  private val CollectorPageSize = 8
  private val TagFanOut = 8
  private val at = Instant.parse("2026-12-12T00:00:00Z")
  private val clock = Clock.fixed(at, ZoneOffset.UTC)
  private def load: String = java.nio.file.Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def collector(number: Int): String = f"collector-$number%02d"
  private def revisions(number: Int): Int = if (number % 4 == 0) 2 else 1
  private def published(number: Int): Boolean = number % 2 == 0
  private def running(number: Int): Boolean = number % 10 == 1
  private def candidate(number: Int): Boolean = !published(number) && !running(number)
  private def sourceId(number: Int): UUID = new UUID(0L, number.toLong)
  private def jobId(number: Int, revision: Int): UUID = new UUID(1L, number * 2L + revision)
  private def report(number: Int): CollectorProgressUpdate =
    CollectorProgressUpdate(collector(number), 1, UUID.randomUUID(), CollectorPhase.Uploading, at.toString,
      CollectorCounters(1, 1, 0, 0, 0, 0, 2, 0, 0, 0, 0, 0, 7L), 100L, 90L, Some(10L), None)

  private def plant(storage: MongoStorage, config: Config, dominant: Int): Unit = {
    val base = Fixtures.snapshot()
    (0 until dominant + MinoritySources).grouped(SourcesAUnit).foreach(group => storage.writing { unit =>
      group.foreach { number =>
        val owner = if (number < dominant) Owner else Minority
        val source = sourceId(number)
        val head = revisions(number)
        def described(revision: Int): IngestRequest = base.copy(
          source = SourceIdentity(s"${collector(number % CollectorCount)}/host", "native", SourceFormat.Pi, source.toString, None),
          metadata = base.metadata.copy(title = f"session $number%06d revision $revision", project = Some(if (number == dominant - 1) "unique-late-project" else s"project-${number % 97}"),
            tags = List(s"metadata-${number % 83}", "head-tag"), workdir = Some("/synthetic/" + "x" * (number % 509))))
        MongoPlanting.source(unit, source, owner, head, described(head), tombstone = false, None)
        (1 to head).foreach { revision =>
          MongoPlanting.revision(unit, source, revision, described(revision), Some(at.minusSeconds(number.toLong)))
          val job = ActivityPlanting.queued(jobId(number, revision), source, owner, revision, config.profile, at.minusSeconds(60))
          val stored = if (revision < head) job.superseded.copy(waitingSince = None, bulk = None)
          else if (published(number)) job.copy(state = JobState.Complete)
          else if (running(number)) job.copy(state = JobState.Running, until = Some(at.plusSeconds(60)), attempts = 1)
          else job.copy(bulk = Some(number % 3 == 0), total = Option.when(number % 13 == 0)(150))
          JobDocs.put(unit, stored)
        }
        if (published(number)) {
          val tags = (0 until TagFanOut).map(tag => s"generated-${number % 1009}-$tag") ++
            Option.when(number == (dominant - 1) / 2 * 2)("unique-late-tag")
          MongoSearchCorpus.switched(unit, owner, source, UUID.randomUUID(), head, config.profile, described(head), None, 0, tags)
        }
      }
    })
    storage.writing(unit => (0 until CollectorCount).foreach(n => MongoPlanting.report(unit, Owner, report(n), at)))
  }

  private def positions(total: Int, pageSize: Int): List[(String, Int)] =
    List("first" -> 0, "middle" -> ((total / 2 / pageSize) * pageSize), "last" -> (((total - 1) / pageSize) * pageSize))

  def main(arguments: Array[String]): Unit = arguments.toList.map(_.toInt).foreach(dominant => MongoFixture { fixture =>
    require(dominant > JobPageSize * 2)
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val plantedAt = System.nanoTime()
    val plantingLoad = load
    plant(storage, config, dominant)
    val ids = (0 until dominant).flatMap(n => (1 to revisions(n)).map(jobId(n, _))).toVector
    val candidateIds = (0 until dominant).filter(candidate)
    println(s"activity fixture: $dominant+$MinoritySources sources, ${ids.size} dominant jobs, ${candidateIds.size} dominant candidates, $CollectorCount reports, put in ${(System.nanoTime() - plantedAt) / 1000000} ms; load $plantingLoad->$load")
    val sourceOrder = ActivityClaimOrderView(ClaimOrderMode.SourceId, 1)
    val waitingOrder = ActivityClaimOrderView(ClaimOrderMode.Waiting(1, 1), 3)
    val index = storage.activity(sourceOrder, clock)
    val user = UserInfo(Owner, Owner, List(Scope.Read))
    val log = new StatementLog(fixture)
    val profiler = com.mongodb.client.MongoClients.create(fixture.db.server.uri)
    val profile = profiler.getDatabase(fixture.db.name).getCollection("system.profile", classOf[org.bson.BsonDocument])
    try {
      def measured[A](what: String)(read: => A)(verify: A => Unit): Unit = {
        import scala.jdk.CollectionConverters.*
        var result = Option.empty[A]
        var refused = Option.empty[String]
        var took = 0.0
        var before = ""
        var after = ""
        val statements = log.during {
          before = load
          val began = System.nanoTime()
          try result = Some(read)
          catch {
            case error: DomainError => refused = Some(error.code)
            case error: StorageFailure => refused = Some(error.failureClass.toString)
          } finally {
            took = (System.nanoTime() - began) / 1e6
            after = load
          }
        }
        val responseBytes = profile.find().asScala.iterator.filter { row =>
          val collection = row.getString("ns").getValue.stripPrefix(fixture.db.name + ".")
          StatementLog.archiveCollection(collection)
        }.flatMap(row => Option(row.get("responseLength"))).map(_.asNumber.longValue).sum
        println(f"activity cost: $what: ${refused.getOrElse("ok")}; ${statements.count(!_.further)} statements + ${statements.count(_.further)} getMore, ${statements.map(_.documents).sum} docs, ${statements.map(_.keys).sum} keys, ${statements.map(_.answered).sum} rows, $responseBytes response bytes, $took%.1f ms; load $before->$after")
        println(statements.groupBy(_.collection).toList.sortBy(_._1).map { (name, ops) => s"$name ${ops.size}/${ops.map(_.documents).sum}/${ops.map(_.keys).sum}" }.mkString("  ", "; ", ""))
        result.foreach(verify)
      }
      val collectors = ActivityQuery("", ActivityCollectorSort.CollectorId, SortDirection.Asc, None, CollectorPageSize)
      positions(CollectorCount, CollectorPageSize).foreach { (position, offset) =>
        val cursor = Option.when(offset > 0) {
          val id = collector(offset - 1)
          ActivityCursor.encodeCollector(collectors, Owner, ActivityOrder("", ActivityPositionKind.Text, false), ActivityPosition(Some(id), id))
        }
        measured(s"collector summary $position")(index.summary(user, collectors.copy(cursor = cursor))) { page =>
          require(page.archiveHeads == dominant && page.current.total == dominant && page.historical.total == ids.size - dominant && page.totalCollectors == CollectorCount, s"incorrect collector totals: $position")
          require(page.collectors.map(_.collectorId) == (offset until math.min(offset + CollectorPageSize, CollectorCount)).map(collector).toList &&
            page.nextCursor.nonEmpty == (offset + CollectorPageSize < CollectorCount), s"incorrect collector page: $position")
        }
      }
      val jobs = ActivityJobsQuery(None, ActivityJobScope.All, "", ActivityJobSort.JobId, SortDirection.Asc, None, JobPageSize)
      def pageAt(offset: Int, claim: Option[Option[ActivityClaimOrderSort]]): ActivityJobsQuery = jobs.copy(cursor = Option.when(offset > 0) {
        val id = ids(offset - 1).toString
        ActivityCursor.encodeJob(jobs, Owner, ActivityOrder("", ActivityPositionKind.Uuid, false), claim, ActivityPosition(Some(id), id), 1)
      })
      def verifyPage(page: ActivityJobsResult, offset: Int): Unit = {
        require(page.total == ids.size, s"incorrect job total at $offset: ${page.total} != ${ids.size}")
        require(page.jobs.map(_.job.id) == ids.slice(offset, offset + JobPageSize).toList &&
          page.nextCursor.nonEmpty == (offset + JobPageSize < ids.size), s"incorrect job page at $offset")
      }
      positions(ids.size, JobPageSize).foreach { (position, offset) =>
        measured(s"jobs $position")(index.jobs(Owner, pageAt(offset, None)))(verifyPage(_, offset))
      }
      for ((mode, view) <- List("source-id" -> sourceOrder, "waiting" -> waitingOrder)) {
        val claims = storage.activity(view, clock)
        measured(s"claim summary $mode")(claims.claimOrderSummary(user)) { summary =>
          require(summary.queue.fresh.claimable + summary.queue.bulk.claimable == candidateIds.size, s"incorrect claim summary: $mode")
        }
        positions(ids.size, JobPageSize).foreach { (position, offset) =>
          measured(s"claim jobs $mode $position")(claims.claimOrderJobs(Owner, ActivityClaimOrderJobsQuery(pageAt(offset, Some(None)), None))) { page =>
            verifyPage(page.page, offset)
            require(page.jobs.map(_.jobId) == page.page.jobs.map(_.job.id), s"incorrect claim entries: $mode/$position")
          }
        }
      }
      val hints = storage.hints(sourceOrder, clock)
      val archive = ExpressionHintTarget.Archive()
      val targets = ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None)
      val reports = ExpressionHintTarget.ActivityCollectors()
      for ((name, target, expression, expected) <- List(
        ("no field", archive, "", "project"), ("fixed", archive, "status:", "complete"),
        ("archive project", archive, "project:unique-late", "unique-late-project"),
        ("archive tag", archive, "tag:unique-late", "unique-late-tag"),
        ("activity collectors", reports, "collector:collector-23", "collector-23"),
        ("activity jobs", targets, "project:unique-late", "unique-late-project"))) {
        measured(s"hint $name")(hints.hints(Owner, ExpressionHintQuery(target, expression, expression.length, 20))) { answer =>
          require(answer.hints.exists(_.label == expected), s"missing $name hint $expected: $answer")
        }
      }
    } finally { log.close(); profiler.close() }
  })
}
