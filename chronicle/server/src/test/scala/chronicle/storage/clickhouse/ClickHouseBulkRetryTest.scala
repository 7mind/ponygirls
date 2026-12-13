package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.Json
import io.circe.parser.parse
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Clock
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.auth.AccountJson
import ponygirls.clickhouse.{Columns, Engines, ReadLimits, RecordingWire, Row, UnitLimits, Wire, WireAnswer, WireLost, WireRequest}

final class ClickHouseBulkRetryTest extends munit.FunSuite {
  import ArchiveStateFixtures.{answered, question, revision, source}
  import ChronicleKinds.Job

  override val munitTimeout = ClickHouseAdapter.LegBound
  private val config = Fixtures.config()
  private val owner = "a"
  private val foreign = "b"
  private val clock = Clock.systemUTC()
  private val missing = Some("not-found")
  private val changed = Some("conflict")
  private val code = "modèle-\"timeout\""

  private def signed(auth: Auth): Identity = auth.browser(Fixtures.signIn(auth, LoginRequest(owner, "synthetic"))._2)
  private def agent(auth: Auth, browser: Identity): Identity = auth.bearer(auth.issueAccountToken(browser, "retry-test",
    Vector(Scope.Read.toString, JobOperations.scope), Vector(AccountJson.actor(owner)), true).secret)
  private def auth(storage: ClickHouseStorage, jobs: JobBudget): Auth = Auth.over(storage.accounts, storage.mutations, config, jobs, clock)
  private def productionBudget: JobBudget = new JobBudget(JobLimits.production, clock)
  private def asked(plan: RetryFailedPlan): ClientEnvelope =
    ClientEnvelope(UUID.randomUUID(), Operation.ApplyRetryFailed(plan.targetProfile, plan.selectionHash, true))
  private def failure(result: Result): Option[String] = result match {
    case Result.Error(value) => Some(value.code)
    case _ => None
  }
  private def absent(store: ClickHouseStorage, request: UUID): Unit =
    assertEquals(Some(intercept[DomainError](store.mutations.receipt(owner, request)).code), missing)
  private def stored(store: ClickHouseStorage, id: UUID): StoredJob = store.reading(view =>
    JobRows.value(Job, view.get(Job.name, Job.key(id)).get.body))
  private def failJob(store: ClickHouseStorage, id: UUID): Unit = store.writing { view =>
    val job = JobRows.value(Job, view.get(Job.name, Job.key(id)).get.body)
    JobRows.put(view, job.copy(state = JobState.Failed, attempts = Jobs.attemptLimit, error = Some(code)))
  }
  private def failed(store: ClickHouseStorage, count: Int): Vector[UUID] = Vector.fill(count) {
    val id = store.ingest(owner, Fixtures.snapshot()).jobId
    failJob(store, id)
    id
  }
  private def start(storage: ClickHouseStorage): ClickHouseStorage = {
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage
  }

  private def storedBlock(request: WireRequest): (Int, Long, Int) = {
    val lines = new String(request.body, UTF_8).linesIterator.toVector
    val bytes = lines.tail.iterator.map { line =>
      val entry = parse(line).toOption.get.hcursor
      def text(field: String): String = entry.get[String](field).toOption.get
      def strings(field: String): Vector[String] = entry.get[Vector[String]](field).toOption.get
      Measure.of(Row(text("kind"), text("key"), text("body"), Columns.empty.copy(s1 = text("s1"), s2 = text("s2"), a1 = strings("a1"), a2 = strings("a2"))))
    }.sum + Measure.HeaderBytes
    (lines.size, bytes, request.body.length)
  }

  private def boundCase(byRows: Boolean): Unit = ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val seed = start(fixture.storage(engine, config))
    val jobs = failed(seed, 3)
    val normal = auth(seed, productionBudget)
    val browser = signed(normal)
    val token = agent(normal, browser)
    val chosen = normal.previewRetryFailed(token)
    val before = wire.commits.size
    val now = System.nanoTime()
    assert(normal.operateJob(token, asked(chosen)).result.isInstanceOf[Result.RetryFailed])
    val elapsed = (System.nanoTime() - now) / 1000000.0
    val Vector(block) = wire.commits.drop(before).toVector: @unchecked
    val (rows, bytes, sent) = storedBlock(block)
    println(f"ClickHouse bulk retry sample: ${jobs.size}%d jobs, $rows%d versions, $bytes%d measured bytes, $sent%d wire bytes, $elapsed%.1f ms")

    def limited(units: UnitLimits): (ClickHouseStorage, RecordingWire) = {
      val proxy = new RecordingWire(fixture.db.wire())
      val limits = StorageLimits.of(Engines.config(fixture.db, units))
      fixture.storage(fixture.over(_ => proxy, units), config, limits) -> proxy
    }
    val base = Engines.Units
    val fit = if (byRows) base.copy(rows = rows) else base.copy(bytes = bytes)
    val short = if (byRows) fit.copy(rows = rows - 1) else fit.copy(bytes = bytes - 1L)
    jobs.foreach(failJob(seed, _))
    val (narrow, narrowWire) = limited(short)
    val (bounded, _) = limited(fit)
    val narrowAuth = auth(narrow, new JobBudget(JobLimits.production.copy(applyRetryFailed = 1), clock))
    val boundedAuth = auth(bounded, productionBudget)
    val request = asked(narrowAuth.previewRetryFailed(token))
    val prior = jobs.map(stored(seed, _))
    val refused = intercept[RuntimeException](narrowAuth.operateJob(token, request))
    assertEquals(StorageFailure.classOf(refused), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(jobs.map(stored(seed, _)), prior)
    absent(seed, request.requestId)
    assertEquals(narrowWire.commits.size, 0)
    intercept[JobLimitReached](narrowAuth.operateJob(token, request.copy(requestId = UUID.randomUUID())))
    // The failed request id is still free. The same operation can take effect in one block at its exact capacity.
    val applied = boundedAuth.operateJob(token, request)
    assertEquals(applied.result, Result.RetryFailed(RetryFailedResult(request.requestId, chosen.targetProfile, jobs.size.toLong, chosen.counts)))
    assertEquals(jobs.map(stored(seed, _)).map(row => row.state -> row.attempts), jobs.map(_ => JobState.Queued -> 0))
    assertEquals(seed.mutations.receipt(owner, request.requestId), applied.result)

    if (!byRows) {
      jobs.foreach(failJob(seed, _))
      val preview = narrow.mutations.retryFailedPlan(owner)
      val apply = asked(preview)
      val digest = chronicle.Wire.hash(chronicle.Wire.canonical(chronicle.Wire.encode(Operation.codecJson, apply.operation)))
      val shorter = Result.Mutation(MutationReceipt(apply.requestId, "retry", None))
      val actor = token.token.map(_.id)
      // Same payload shape and token as the bearer path, but the port stores the result returned by this callback.
      val joined = narrow.mutations.mutate(owner) { unit => unit.receipted(apply.requestId, digest, actor) {
        assertEquals(unit.retryFailed(apply.requestId, preview.targetProfile, preview.selectionHash, true).retried, jobs.size.toLong)
        shorter
      }}
      assertEquals(joined, Receipted(shorter, false, actor))
      assertEquals(seed.mutations.receipt(owner, apply.requestId), shorter)
      assert(jobs.forall(id => stored(seed, id).state == JobState.Queued))
    }
  }

  test("preview writes nothing and a confirmed retry queues exactly the failed job") {
    ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.recorded()
      val storage = start(fixture.storage(engine, config))
      val job = failed(storage, 1).head
      val before = stored(storage, job)
      val blocks = wire.commits.size
      val plan = storage.mutations.retryFailedPlan(owner)
      assertEquals(wire.commits.size, blocks)
      assertEquals(plan.counts.eligibleCurrentFailed, 1L)
      assertEquals(stored(storage, job), before)
      val request = UUID.randomUUID()
      val applied = storage.mutations.mutate(owner)(_.retryFailed(request, plan.targetProfile, plan.selectionHash, true))
      val queued = stored(storage, job)
      assertEquals((applied.retried, queued.state, queued.fence), (1L, JobState.Queued, before.fence + 1L))
      absent(storage, request)
    }
  }

  test("the exact row capacity fits, and one row short leaves the receipted unit unwritten") { boundCase(byRows = true) }
  test("the exact byte capacity fits, and one byte short leaves the receipted unit unwritten") { boundCase(byRows = false) }

  test("a selection spanning multiple pages still queues every job in one receipted unit") {
    ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.recorded()
      val storage = start(fixture.storage(engine, config))
      val size = ReadLimits.MaxKeys + 1
      import ClaimOrderFixtures.{async, withPool}
      val ids = withPool(8)(pool => Vector.fill(size)(async(pool)(storage.ingest(owner, Fixtures.snapshot()).jobId)).map(_.get()))
      def read(rows: Vector[Option[Row]]): Vector[StoredJob] = rows.map(row => JobRows.value(Job, row.get.body))
      storage.writing { view =>
        ids.grouped(ReadLimits.MaxKeys).foreach { batch =>
          read(view.getAll(batch.map(id => Job.name -> Job.key(id)), Nil).rows).foreach { job =>
            JobRows.put(view, job.copy(state = JobState.Failed, attempts = Jobs.attemptLimit, error = Some(code)))
          }
        }
      }
      val a = auth(storage, productionBudget)
      val caller = signed(a)
      val plan = a.previewRetryFailed(caller)
      assertEquals(plan.counts.eligibleCurrentFailed, size.toLong)
      val request = asked(plan)
      val before = wire.requests.size
      val now = System.nanoTime()
      val applied = a.mutate(caller, request)
      val elapsed = (System.nanoTime() - now) / 1000000.0
      val trace = wire.requests.drop(before)
      val Vector(block) = trace.filter(ClickHouseFixture.named(_) == "block").toVector: @unchecked
      val (rows, bytes, sent) = storedBlock(block)
      println(f"ClickHouse bulk retry paged sample: $size%d jobs, $rows%d versions, $bytes%d measured bytes, $sent%d wire bytes, ${trace.size}%d statements, $elapsed%.1f ms")
      assertEquals(applied, Result.RetryFailed(RetryFailedResult(request.requestId, plan.targetProfile, size.toLong, plan.counts)))
      val queued = storage.reading { view => ids.grouped(ReadLimits.MaxKeys).flatMap(batch =>
        read(view.getAll(batch.map(id => Job.name -> Job.key(id)), Nil).rows)).toVector }
      assert(queued.forall(job => job.state == JobState.Queued && job.waitingSince.nonEmpty && job.bulk.contains(true)))
      assertEquals(queued.flatMap(_.waitingSince).distinct.size, 1)
    }
  }

  test("the seven populations include only live sources of the owner; unrelated work does not bind apply") {
    ClickHouseAdapter.withStore(config) { s =>
      val otherConfig = config.copy(annotation = config.annotation.copy(model = "retained-retry-test"))
      val underOld = s.under(otherConfig)
      s.retarget(owner, otherConfig.profile)
      val previous = source()
      val both = underOld.archive.ingest(owner, revision(previous, 0, question)).jobId
      val obsolete = underOld.archive.ingest(owner, Fixtures.snapshot()).jobId
      List(both, obsolete).foreach(failJob(s.storage, _))
      s.retarget(owner, config.profile)
      val old = source()
      val superseded = s.archive.ingest(owner, revision(old, 0, question)).jobId
      failJob(s.storage, superseded)
      val queued = Vector(s.archive.ingest(owner, revision(old, 1, answered)).jobId,
        s.archive.ingest(owner, revision(previous, 1, answered)).jobId)
      val running = s.archive.ingest(owner, Fixtures.snapshot()).jobId
      val complete = s.archive.ingest(owner, Fixtures.snapshot()).jobId
      s.plant(running)(_.copy(state = JobState.Running))
      s.plant(complete)(_.copy(state = JobState.Complete))
      val shared = s.archive.ingest(foreign, Fixtures.snapshot())
      val gone = s.archive.ingest(owner, Fixtures.snapshot())
      val live = s.archive.ingest(owner, Fixtures.snapshot()).jobId
      List(shared.jobId, gone.jobId, live).foreach(failJob(s.storage, _))
      s.share(foreign, owner)
      assertEquals(s.archive.session(owner, shared.sessionId).ownerId, foreign)
      s.purge(gone.sessionId)
      val unchanged = queued ++ Vector(both, obsolete, superseded, complete, shared.jobId, gone.jobId)
      val prior = unchanged.map(stored(s.storage, _))
      val a = s.auth(config)
      val caller = signed(a)
      val plan = a.previewRetryFailed(caller)
      assertEquals(plan.counts, RetryFailedCounts(1L, 1L, 1L, 1L, 2L, 1L, 1L))
      s.plant(running)(_.copy(state = JobState.Complete))
      val otherComplete = stored(s.storage, running)
      val request = asked(plan)
      assertEquals(a.mutate(caller, request), Result.RetryFailed(RetryFailedResult(request.requestId, config.profile, 1L,
        RetryFailedCounts(1L, 1L, 1L, 1L, 2L, 0L, 2L))))
      assertEquals(unchanged.map(stored(s.storage, _)), prior)
      assertEquals(stored(s.storage, running), otherComplete)
      assertEquals(stored(s.storage, live).state, JobState.Queued)
    }
  }

  test("bulk retry fences an old claim and resets its budget without erasing its run's stored work") {
    ClickHouseAdapter.withStore(config) { s =>
      val id = s.archive.ingest(owner, Fixtures.snapshot()).jobId
      val claim = ArchiveStateFixtures.claim(s, owner)
      val accepted = IndexCheckpoints.key(claim, IndexingStage.Embedding, 0, 0, "accepted", Json.obj())
      val value = Json.fromString("stored output")
      s.storage.checkpoint(claim, accepted, value)
      val partialKey = IndexCheckpoints.annotation(claim, 1, Json.fromString("partial input"))
      val part = ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(2, 0), false, "kept", Nil)
      val partial = AnnotationPartial(ProblemPassages.Decision(Vector(part)), 8, 2, 1, Vector(2), UUID.randomUUID())
      assertEquals(s.storage.reserveAnnotation(claim, partialKey, false), AnnotationReservation.Reserved(1))
      assertEquals(s.storage.continueAnnotation(claim, partialKey, 1, partial), 1)
      assert(s.archive.progress(claim, 3, 5))
      s.plant(id)(_.copy(attempts = Jobs.attemptLimit))
      s.archive.fail(claim, code, IndexingStage.Annotation)
      s.plant(id)(_.copy(consecutive = 2))
      val before = stored(s.storage, id)
      val evidence = s.written(id).tail
      assert(s.partials(id).nonEmpty && s.ledger(id, 1).nonEmpty)
      assertEquals(s.retryFailed(owner), 1L)
      val queued = stored(s.storage, id)
      assert(queued.waitingSince.nonEmpty)
      assertEquals(queued, before.copy(state = JobState.Queued, attempts = 0, until = None, consecutive = 0,
        fence = before.fence + 1L, retryEpoch = before.retryEpoch + 1L, waitingSince = queued.waitingSince, bulk = Some(true), completed = 0, total = None))
      assertEquals(s.written(id).tail, evidence)
      val renewed = ArchiveStateFixtures.claim(s, owner)
      assertEquals(renewed.runId, claim.runId)
      assert(!s.archive.progress(claim, 4, 5))
      assertEquals(s.storage.checkpoint(renewed, accepted), Some(value))
      assertEquals(s.storage.reserveAnnotation(renewed, partialKey, false), AnnotationReservation.Reserved(1))
    }
  }

  test("a recorded stale request stays stale if eligibility returns; the fence and indexing epoch also bind apply") {
    ClickHouseAdapter.withStore(config) { s =>
      val a = s.auth(config)
      val caller = signed(a)
      val id = failed(s.storage, 1).head
      val plan = a.previewRetryFailed(caller)
      val request = asked(plan)
      val second = s.archive.ingest(owner, Fixtures.snapshot())
      failJob(s.storage, second.jobId)
      val rejected = a.mutate(caller, request)
      assertEquals(failure(rejected), changed)
      s.purge(second.sessionId)
      assertEquals(a.previewRetryFailed(caller), plan)
      assertEquals(a.operateJob(caller, request), Receipted(rejected, true, None))
      assertEquals(stored(s.storage, id).state, JobState.Failed)
      s.plant(id)(row => row.copy(fence = row.fence + 1L))
      assertEquals(failure(a.mutate(caller, asked(plan))), changed)
      val newPlan = a.previewRetryFailed(caller)
      s.chooseIndexing(owner, false)
      s.chooseIndexing(owner, true)
      assertEquals(failure(a.mutate(caller, asked(newPlan))), changed)
      assertEquals(stored(s.storage, id).state, JobState.Failed)
    }
  }

  test("a second engine winning after selection and an exception after buffering both leave no jobs or receipt from apply") {
    ClickHouseFixture { fixture =>
      val first = start(fixture.storage(fixture.engine(), config))
      val second = fixture.storage(fixture.engine(), config)
      val ids = failed(first, 2)
      val before = ids.map(stored(first, _))
      val plan = first.mutations.retryFailedPlan(owner)
      val request = UUID.randomUUID()
      val expected = Result.RetryFailed(RetryFailedResult(request, plan.targetProfile, ids.size.toLong, plan.counts))
      def inUnit(after: => Unit): Receipted = first.mutations.mutate(owner) { unit =>
        val done = unit.receipted(request, "opaque digest", None)(Result.RetryFailed(unit.retryFailed(request, plan.targetProfile, plan.selectionHash, true)))
        assertEquals(done.result, expected)
        after
        done
      }
      intercept[OwnerMutationsContract.Abandoned](inUnit(throw new OwnerMutationsContract.Abandoned))
      assertEquals(ids.map(stored(first, _)), before)
      absent(first, request)
      val conflict = intercept[RuntimeException](inUnit { failed(second, 1); () })
      assertEquals(StorageFailure.classOf(conflict), Some(StorageFailureClass.ConflictWithWriter))
      assertEquals(ids.map(stored(first, _)), before)
      absent(first, request)
    }
  }

  test("an unacknowledged committed apply is recovered by the same token request without a second transition") {
    ClickHouseFixture { fixture =>
      val observer = start(fixture.storage(fixture.engine(), config))
      val armed = new AtomicBoolean(false)
      val accepted = new AtomicBoolean(false)
      val engine = fixture.over(inner => new Wire {
        def send(request: WireRequest): WireAnswer = {
          if (armed.get() && accepted.get()) throw WireLost(WireLost.Reason.Connection)
          val reply = inner.send(request)
          if (armed.get() && ClickHouseFixture.named(request) == "block" && reply.status == 200 && reply.exceptionCode.isEmpty) {
            accepted.set(true)
            throw WireLost(WireLost.Reason.Connection)
          }
          reply
        }
      })
      val behindWire = fixture.storage(engine, config)
      val writes = auth(behindWire, new JobBudget(JobLimits.production.copy(applyRetryFailed = 1), clock))
      val reads = auth(observer, productionBudget)
      val browser = signed(reads)
      val token = agent(reads, browser)
      val id = failed(observer, 1).head
      val before = stored(observer, id)
      val request = asked(writes.previewRetryFailed(token))
      armed.set(true)
      try {
        val uncertain = intercept[RuntimeException](writes.operateJob(token, request))
        assertEquals(StorageFailure.classOf(uncertain), Some(StorageFailureClass.OutcomeUnknown))
        assert(accepted.get())
      } finally armed.set(false)
      val saved = observer.mutations.receipt(owner, request.requestId)
      val queued = stored(observer, id)
      assertEquals((queued.state, queued.fence, queued.retryEpoch), (JobState.Queued, before.fence + 1L, before.retryEpoch + 1L))
      assertEquals(writes.operateJob(token, request).result, saved)
      assertEquals(stored(observer, id), queued)
      intercept[JobLimitReached](writes.operateJob(token, request.copy(requestId = UUID.randomUUID())))
      reads.revokeAccountToken(browser, token.token.get.id.toString, Vector(AccountJson.actor(owner)))
      assertEquals(intercept[DomainError](writes.operateJob(token, request)).code, "unauthorized")
      assertEquals(stored(observer, id), queued)
    }
  }
}
