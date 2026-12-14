package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import io.circe.Json
import io.circe.parser.parse
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, ReadLimits, ReadView, RecordingWire, Row, UnitLimits, Wire, WireAnswer, WireLost, WireRequest, WriteView}

final class ClickHouseMassRetryTest extends munit.FunSuite {
  import ChronicleKinds.{AccountFence, AccountFenceKey, Job, Mutation, Src, Target}
  import ArchiveStateFixtures.{answered, question, revision, source}

  override val munitTimeout = ClickHouseAdapter.LegBound
  private val config = Fixtures.config()
  private val catalog = IndexProfileCatalog.current(config)
  private val alice = "a"
  private val bob = "b"
  private val ordinary = "modèle \"\\\u0085" * 5
  private def uuid(n: Long): UUID = new UUID(0L, n)
  private def handler(store: ClickHouseStorage, check: (ReadView, UnitLimits, Vector[CohortMember]) => Unit = (_, _, _) => ()): MassRetryHandler =
    new ClickHouseMassRetry(catalog, store.indexingPolicy, new RetirementReservation {
      def reserve(view: ReadView, limits: UnitLimits, prospective: Iterator[CohortMember]): Unit = check(view, limits, prospective.toVector)
    })
  private def start(fixture: ClickHouseFixture, engine: ClickHouseEngine): ClickHouseStorage = {
    val store = fixture.storage(engine, config)
    store.start(ArchiveDeclaration.of(config, catalog), _ => ())
    store
  }
  private def job(view: ReadView, id: UUID): StoredJob = JobRows.value(Job, view.get(Job.name, Job.key(id)).get.body)
  private def jobs(store: ClickHouseStorage, ids: Vector[UUID]): Vector[StoredJob] = store.reading(view => ids.map(job(view, _)))
  private def patch(store: ClickHouseStorage, id: UUID)(change: StoredJob => StoredJob): Unit =
    store.writing(view => JobRows.put(view, change(job(view, id))))
  private def failed(job: StoredJob, renew: Boolean, total: Option[Int]): StoredJob =
    job.copy(state = JobState.Failed, attempts = Jobs.attemptLimit, until = None, consecutive = 3, completed = 1,
      error = Some(if (renew) UnmatchedDecision.code else ordinary), failureStage = Some(IndexingStage.Annotation.toString), total = total)
  private def seed(store: ClickHouseStorage, treatments: Vector[Boolean]): Vector[UUID] = store.writing { view =>
    treatments.zipWithIndex.map { (renew, idx) =>
      val source = uuid(1000L + idx)
      val id = uuid(1L + idx)
      val epoch = uuid(2000L + idx)
      view.put(SrcRow.row(StoredSource(source, alice, chronicle.Wire.hash(source.toString), 1, epoch, None, false)))
      view.put(SrcByRow.row(HeadDescription(alice, source, 1, 0, None, "")))
      val job = StoredJob(id, source, alice, 1, config.profile, JobState.Failed, 10L, uuid(3000L + idx),
        0, None, None, None, 0, None, 0L, 0L, None, None, 0)
      JobRows.put(view, failed(job, renew, if (idx % 2 == 0) Some(6) else None))
      id
    }
  }
  private def applyDirect(store: ClickHouseStorage, mass: MassRetryHandler, owner: String, request: UUID, plan: MassRetryPlan): MassRetryResult =
    store.writing(view => mass(view, owner, request, plan.targetProfile, plan.selectionHash, true))
  private def plan(store: ClickHouseStorage, mass: MassRetryHandler, owner: String = alice): MassRetryPlan = store.reading(mass.plan(_, owner))
  private def envelope(plan: MassRetryPlan, request: UUID): ClientEnvelope =
    ClientEnvelope(request, Operation.ApplyMassRetry(plan.targetProfile, plan.selectionHash, true))
  private def digest(e: ClientEnvelope): String = chronicle.Wire.hash(chronicle.Wire.canonical(chronicle.Wire.encode(Operation.codecJson, e.operation)))

  // Dispatch is still dark on this branch. Join the same caller-owned mutex, attempt, and real receipt rows to the handler.
  private def request(store: ClickHouseStorage, mass: MassRetryHandler, owner: String, e: ClientEnvelope,
      observe: Row => Unit = _ => (), after: () => Unit = () => ()): Receipted = store.writing { raw =>
    val observed = new WriteView {
      export raw.{put as _, *}
      def put(row: Row): Unit = { observe(row); raw.put(row) }
    }
    store.accountUnits.joining(observed) { (view, unit) =>
      unit.mutex(owner)
      val hash = digest(e)
      MutationRow.get(view, owner, e.requestId) match {
        case Some(found) =>
          OwnerMutations.bound(found.digest, hash)
          Receipted(found.result, true, found.token)
        case None =>
          val op = e.operation.asInstanceOf[Operation.ApplyMassRetry]
          val result = try view.attempt(Result.MassRetried(mass(view, owner, e.requestId, op.targetProfile, op.selectionHash, op.confirm)))
          catch { case err: DomainError if err.code == "conflict" => Result.Error(Failure(err.code, err.detail)) }
          view.required(view.put(MutationRow.row(owner, e.requestId, StoredMutation(hash, OwnerMutations.kept(result), None))))
          after()
          Receipted(result, false, None)
      }
    }
  }
  private def state(store: ClickHouseStorage, owner: String, req: UUID, ids: Vector[UUID]) = store.reading { view =>
    val cohort = (CohortRows.request(view, owner, req), CohortRows.latest(view, owner), CohortRows.byRequest(view, owner, req).toVector)
    val receipt = MutationRow.get(view, owner, req)
    val work = ids.map(job(view, _))
    val marker = view.get(AccountFence.name, AccountFenceKey)
    (view.head, work, cohort, receipt, marker)
  }
  private def refusal(expected: StorageFailureClass)(work: => Any): Unit =
    assertEquals(StorageFailure.classOf(intercept[RuntimeException](work)), Some(expected))
  private def refusedCode(expected: String)(work: => Any): Unit = assertEquals(intercept[DomainError](work).code, expected)
  private def resultCode(result: Result): Option[String] = result match {
    case Result.Error(value) => Some(value.code)
    case _ => None
  }

  test("mixed mass retry captures a published pin, retains ordinary work and leaves target and access epochs alone") {
    ClickHouseAdapter.withStore(config) { s =>
      val store = s.storage
      val captured = store.ingest(alice, Fixtures.snapshot())
      val publishing = ArchiveStateFixtures.claim(s, alice)
      val chunks = Fragments.split(publishing.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId = captured.sessionId, summary = "prior"), List(1.0, 0.0, 0.0)))
      assert(store.publishProblems(publishing, TestPublications.from(publishing, chunks)))
      val pin = store.session(alice, captured.sessionId).view
      val kept = store.ingest(alice, Fixtures.snapshot()).jobId
      val oldClaim = ArchiveStateFixtures.claim(s, alice)
      val checkpoint = IndexCheckpoints.key(oldClaim, IndexingStage.Embedding, 0, 0, "accepted", Json.obj())
      val evidence = Json.fromString("stored output")
      store.checkpoint(oldClaim, checkpoint, evidence)
      val partialKey = IndexCheckpoints.annotation(oldClaim, 1, Json.fromString("partial input"))
      val part = ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(2, 0), false, "kept", Nil)
      val partial = AnnotationPartial(ProblemPassages.Decision(Vector(part)), 8, 2, 1, Vector(2), UUID.randomUUID())
      assertEquals(store.reserveAnnotation(oldClaim, partialKey, false), AnnotationReservation.Reserved(1))
      assertEquals(store.continueAnnotation(oldClaim, partialKey, 1, partial), 1)
      patch(store, kept)(failed(_, false, Some(99)))
      patch(store, captured.jobId)(failed(_, true, Some(6)))
      val unknown = store.ingest(alice, Fixtures.snapshot()).jobId
      patch(store, unknown)(failed(_, true, None))
      val ids = Vector(kept, captured.jobId, unknown)
      val before = jobs(store, ids)
      val savedWork = s.written(kept).tail
      assert(s.partials(kept).nonEmpty && s.ledger(kept, 1).nonEmpty)
      def authority = store.reading { view =>
        (view.get(Src.name, Src.key(captured.sessionId)).map(SrcRow.value), view.get(Target.name, Target.key(alice)),
          Epochs.security(view), Epochs.indexing(view), OwnerAccess.indexing(view, alice, store.indexingPolicy))
      }
      val initial = authority
      var reservations = Vector.empty[CohortMember]
      val mass = handler(store, (view, _, members) => {
        assertEquals(members.map(m => job(view, m.job).state), Vector.fill(2)(JobState.Failed))
        reservations = members
      })
      val id = uuid(30)
      val stateBefore = state(store, alice, id, ids)
      val preview = plan(store, mass)
      assertEquals(state(store, alice, id, ids), stateBefore)
      assertEquals(preview.counts, MassRetryCounts(1L, 2L, 6L, 1L, RetryFailedCounts(3L, 0L, 0L, 0L, 0L, 0L, 0L)))
      val accepted = applyDirect(store, mass, alice, id, preview)
      assertEquals(accepted.counts, preview.counts)
      val after = jobs(store, ids)
      val stamps = after.map(_.waitingSince).distinct
      assert(stamps.size == 1 && stamps.head.nonEmpty, s"every retried job gets the one waiting stamp of the apply: $stamps")
      before.zip(after).zipWithIndex.foreach { case ((was, now), i) =>
        val run = if (i == 0) was.run else { assertNotEquals(now.run, was.run); now.run }
        assertEquals(now, was.copy(state = JobState.Queued, attempts = 0, until = None, consecutive = 0, completed = 0, total = None,
          fence = was.fence + 1L, retryEpoch = was.retryEpoch + 1L, waitingSince = now.waitingSince, bulk = Some(true), run = run,
          error = if (i == 0) was.error else None, failureStage = if (i == 0) was.failureStage else None))
      }
      assertEquals(s.written(kept).tail, savedWork)
      assertEquals(authority, initial)
      assert(s.chunks(alice, captured.sessionId, pin).chunks.nonEmpty)
      store.reading { view =>
        val members = CohortRows.byRequest(view, alice, id).toVector
        assertEquals(members.toSet, reservations.toSet)
        val fromPin = members.find(_.job == captured.jobId).get
        assertEquals(fromPin.previousGeneration, initial._1.flatMap(_.published).map(_.generation))
        assert(fromPin.previousGeneration.nonEmpty)
        assertEquals(CohortRows.byRun(view, alice, kept, after.head.run), None)
        after.tail.foreach(row => assertEquals(CohortRows.byRun(view, alice, row.id, row.run).map(_.ref), Some(MemberRef(alice, id, row.source))))
      }
      assert(!store.progress(oldClaim, 2, 3))
    }
  }

  test("all seven populations exclude purged and shared foreign work; cohort keys stay owner-local at epoch zero") {
    ClickHouseAdapter.withStore(config) { s =>
      val store = s.storage
      val otherConfig = config.copy(annotation = config.annotation.copy(model = "retained-mass-test"))
      val underOld = s.under(otherConfig)
      s.retarget(alice, otherConfig.profile)
      val previous = source()
      val both = underOld.archive.ingest(alice, revision(previous, 0, question)).jobId
      val obsolete = underOld.archive.ingest(alice, Fixtures.snapshot()).jobId
      s.retarget(alice, config.profile)
      s.targetEpoch(alice, 0L)
      val old = source()
      val superseded = store.ingest(alice, revision(old, 0, question)).jobId
      val queued = Vector(store.ingest(alice, revision(old, 1, answered)).jobId, store.ingest(alice, revision(previous, 1, answered)).jobId)
      val running = store.ingest(alice, Fixtures.snapshot()).jobId
      val complete = store.ingest(alice, Fixtures.snapshot()).jobId
      patch(store, running)(_.copy(state = JobState.Running))
      patch(store, complete)(_.copy(state = JobState.Complete))
      val orphan = store.ingest(alice, Fixtures.snapshot())
      val shared = store.ingest(bob, Fixtures.snapshot())
      val mine = store.ingest(alice, Fixtures.snapshot())
      Vector(both, obsolete, superseded, orphan.jobId, shared.jobId, mine.jobId).foreach(id => patch(store, id)(failed(_, true, None)))
      s.purge(orphan.sessionId)
      s.share(bob, alice)
      assertEquals(store.session(alice, shared.sessionId).ownerId, bob)
      val mass = handler(store)
      val preview = plan(store, mass)
      assertEquals(preview.counts.retry, RetryFailedCounts(1L, 1L, 1L, 1L, 2L, 1L, 1L))
      val untouched = queued ++ Vector(both, obsolete, superseded, complete, orphan.jobId)
      val before = jobs(store, untouched)
      val first = uuid(30)
      val next = uuid(31)
      val mineBefore = jobs(store, Vector(mine.jobId))
      applyDirect(store, mass, bob, first, plan(store, mass, bob))
      assertEquals(plan(store, mass), preview)
      assertEquals(jobs(store, Vector(mine.jobId)), mineBefore)
      val sharedApplied = jobs(store, Vector(shared.jobId))
      patch(store, running)(_.copy(state = JobState.Complete))
      val ineligible = jobs(store, Vector(running))
      val applied = applyDirect(store, mass, alice, first, preview)
      assertEquals(applied.counts.retry, RetryFailedCounts(1L, 1L, 1L, 1L, 2L, 0L, 2L))
      val was = jobs(store, Vector(mine.jobId)).head
      patch(store, mine.jobId)(failed(_, true, Some(8)))
      val newPlan = plan(store, mass)
      refusedCode("conflict")(applyDirect(store, mass, alice, first, preview))
      refusal(StorageFailureClass.Fault)(applyDirect(store, mass, alice, first, newPlan))
      applyDirect(store, mass, alice, next, newPlan)
      val now = jobs(store, Vector(mine.jobId)).head
      assertNotEquals(was.run, now.run)
      store.reading { view =>
        assertEquals(CohortRows.atTarget(view, alice, mine.sessionId, config.profile, 0L, now.revision).map(_.run).toVector, Vector(was.run, now.run))
        assertEquals(CohortRows.byRun(view, alice, now.id, was.run).map(_.ref.request), Some(first))
        assertEquals(CohortRows.byRun(view, alice, now.id, now.run).map(_.ref.request), Some(next))
        assertEquals(CohortRows.byRun(view, bob, now.id, now.run), None)
        assertEquals(CohortRows.byRun(view, alice, sharedApplied.head.id, sharedApplied.head.run), None)
        assertEquals(CohortRows.byRequest(view, bob, first).map(_.job).toVector, Vector(shared.jobId))
        assertEquals(CohortRows.byRequest(view, alice, first).map(_.job).toVector, Vector(mine.jobId))
        assertEquals(CohortRows.latest(view, alice).map(_.request), Some(next))
        assertEquals(CohortRows.latest(view, bob).map(_.request), Some(first))
      }
      assertEquals(jobs(store, untouched), before)
      assertEquals(jobs(store, Vector(running)), ineligible)
      assertEquals(jobs(store, Vector(shared.jobId)), sharedApplied)
      // A direct requeue at an occupied id neither consults that id nor creates another request.
      patch(store, mine.jobId)(failed(_, false, None))
      val recorded = store.reading(view => CohortRows.request(view, alice, first))
      val plain = applyDirect(store, mass, alice, first, plan(store, mass))
      assertEquals((plain.counts.requeued, plain.counts.renewed), (1L, 0L))
      assertEquals(store.reading(view => CohortRows.request(view, alice, first)), recorded)
      assertEquals(jobs(store, Vector(mine.jobId)).head.run, now.run)
    }
  }

  test("refusal precedence is owner, executable target, input, consent and then selection; only stale is receipted") {
    ClickHouseAdapter.withStore(config) { s =>
      val store = s.storage
      val mass = handler(store)
      val id = seed(store, Vector(true)).head
      val preview = plan(store, mass)
      val fixed = uuid(53)
      val good = envelope(preview, fixed)
      val invalid = good.copy(operation = Operation.ApplyMassRetry("", "invalid", false))
      val badPlan = good.copy(operation = Operation.ApplyMassRetry(config.profile, "0" * 64, true))
      s.chooseIndexing(alice, false)
      s.retarget(alice, "not-executed")
      s.disable(alice)
      refusedCode("unauthorized")(request(store, mass, alice, invalid))
      s.enable(alice)
      refusedCode("unavailable")(request(store, mass, alice, invalid))
      s.retarget(alice, config.profile)
      refusedCode("invalid")(request(store, mass, alice, invalid))
      refusedCode("forbidden")(request(store, mass, alice, badPlan))
      assertEquals(store.reading(MutationRow.get(_, alice, fixed)), None)
      s.chooseIndexing(alice, true)
      val actual = plan(store, mass)
      val original = jobs(store, Vector(id)).head
      val stale = envelope(actual, fixed)
      patch(store, id)(_.copy(error = Some(ordinary)))
      val saved = request(store, mass, alice, stale)
      assertEquals(resultCode(saved.result), Some("conflict"))
      assert(!saved.replayed)
      patch(store, id)(_ => original)
      assertEquals(plan(store, mass), actual)
      assertEquals(request(store, mass, alice, stale), saved.copy(replayed = true))
      refusedCode("conflict")(request(store, mass, alice, badPlan))
      patch(store, id)(row => row.copy(fence = row.fence + 1L))
      refusedCode("conflict")(applyDirect(store, mass, alice, fixed, actual))
      val beforeTarget = plan(store, mass)
      s.retarget(alice, config.profile)
      refusedCode("conflict")(applyDirect(store, mass, alice, fixed, beforeTarget))
      val beforeConsent = plan(store, mass)
      s.chooseIndexing(alice, false)
      s.chooseIndexing(alice, true)
      refusedCode("conflict")(applyDirect(store, mass, alice, fixed, beforeConsent))
      assertEquals(jobs(store, Vector(id)).head.state, JobState.Failed)
      assertEquals(store.reading(CohortRows.request(_, alice, fixed)), None)
    }
  }

  private def blockRows(block: WireRequest): (Long, Vector[Row]) = {
    val lines = new String(block.body, UTF_8).linesIterator.toVector
    val metadata = parse(lines.head).toOption.get.hcursor
    val seq = metadata.get[Long]("seq").toOption.get
    val rows = lines.tail.map { line =>
      val entry = parse(line).toOption.get.hcursor
      def text(field: String): String = entry.get[String](field).toOption.get
      def strings(field: String): Vector[String] = entry.get[Vector[String]](field).toOption.get
      Row(text("kind"), text("key"), text("body"), Columns.empty.copy(s1 = text("s1"), s2 = text("s2"), a1 = strings("a1"), a2 = strings("a2")))
    }
    (seq, rows)
  }
  private def measure(rows: Iterable[Row]): OwnerOperationMeasure = OwnerOperationBudget.measure(rows.iterator.map(OwnerOperationChange.Put.apply))
  private def sample(label: String, jobs: Int, wire: RecordingWire)(work: => Receipted): Unit = {
    val statements = wire.requests.size
    val began = System.nanoTime()
    val result = work
    val millis = (System.nanoTime() - began) / 1000000.0
    assert(!result.replayed)
    val trace = wire.requests.drop(statements)
    val Vector(block) = trace.filter(ClickHouseFixture.named(_) == "block").toVector: @unchecked
    val (_, rows) = blockRows(block)
    val cost = measure(rows)
    val readStatements = trace.count(r => ClickHouseFixture.text(r).startsWith("SELECT") || ClickHouseFixture.text(r).startsWith("WITH"))
    println(f"ClickHouse mass $label: $jobs%d jobs, ${cost.rows}%d versions, ${cost.bytes}%d measured bytes, ${block.body.length}%d wire bytes, $readStatements%d reads, ${trace.size}%d statements, $millis%.1f ms")
  }

  test("plain and renewed samples use one block; a two-page plan and apply queue the whole page boundary") {
    for (treatments <- Vector(Vector(false), Vector(true), Vector.fill(ReadLimits.MaxKeys)(false) :+ true)) {
      ClickHouseFixture { fixture =>
        val (engine, wire) = fixture.recorded()
        val store = start(fixture, engine)
        val ids = seed(store, treatments)
        val mass = handler(store)
        val before = wire.requests.size
        val preview = plan(store, mass)
        val pages = if (ids.size > ReadLimits.MaxKeys) 2 else 1
        def selectedSince(index: Int): Int = wire.requests.drop(index).count(ClickHouseFixture.text(_).contains(" AS body_bytes"))
        assertEquals(selectedSince(before), pages)
        val prior = wire.requests.size
        val e = envelope(preview, uuid(30))
        sample(if (ids.size > 1) "paged" else if (treatments.head) "renewed" else "plain", ids.size, wire) {
          val applied = request(store, mass, alice, e)
          assertEquals(applied.result, Result.MassRetried(MassRetryResult(e.requestId, config.profile, preview.counts)))
          applied
        }
        assertEquals(selectedSince(prior), 2 * pages)
        val (_, versions) = blockRows(wire.commits.last)
        val renewed = treatments.count(identity)
        assertEquals(versions.size + 1, 3 + 4 * ids.size + 3 * renewed + (if (renewed > 0) 2 else 0))
        val after = store.reading { view => ids.grouped(ReadLimits.MaxKeys).flatMap { batch =>
          view.getAll(batch.map(id => Job.name -> Job.key(id)), Nil).rows.map(row => JobRows.value(Job, row.get.body))
        }.toVector }
        assert(after.forall(j => j.state == JobState.Queued && j.bulk.contains(true)))
        val stamps = after.map(_.waitingSince).distinct
        assert(stamps.size == 1 && stamps.head.nonEmpty, s"every retried job gets the one waiting stamp of the apply: $stamps")
        assertEquals(store.reading(CohortRows.request(_, alice, e.requestId)).map(_.acceptedTotal), Option.when(renewed != 0)(renewed.toLong))
      }
    }
  }

  private enum Axis { case Versions, Bytes, EscapedLine }
  private final class Abandoned extends RuntimeException
  private def atEdge(axis: Axis): Unit = ClickHouseFixture { fixture =>
    val store = start(fixture, fixture.engine())
    val ids = seed(store, Vector(false, true, true, false))
    patch(store, ids.last)(_.copy(state = JobState.Complete))
    val mass = handler(store)
    val preview = plan(store, mass)
    val e = envelope(preview, uuid(60))
    val before = state(store, alice, e.requestId, ids)
    val step = Vector.newBuilder[Row]
    intercept[Abandoned](request(store, mass, alice, e, row => { step += row; () }, () => throw new Abandoned))
    assertEquals(state(store, alice, e.requestId, ids), before)
    val full = step.result()
    val massOnly = full.filterNot(row => row.kind == Mutation.name || row.kind == AccountFence.name)
    val cost = measure(massOnly)
    val joined = measure(full)
    val worstWidth = ponygirls.clickhouse.OwnerFreezeEngineBlock.width(massOnly, UnitLimits.MaxRowJson)
    assert(cost.rowJsonBytes >= worstWidth)
    val raw = Engines.Units
    val (short, exact) = axis match {
      case Axis.Versions => (raw.copy(rows = cost.rows.toInt - 1), raw.copy(rows = joined.rows.toInt))
      case Axis.Bytes => (raw.copy(bytes = cost.bytes - 1L), raw.copy(bytes = joined.bytes))
      case Axis.EscapedLine => (raw.copy(rowJson = cost.rowJsonBytes.toInt - 1), raw.copy(rowJson = cost.rowJsonBytes.toInt))
    }
    def bounded(limits: UnitLimits): (ClickHouseStorage, RecordingWire) = {
      val wire = new RecordingWire(fixture.db.wire())
      fixture.storage(fixture.over(_ => wire, limits), config) -> wire
    }
    val (tight, tightWire) = bounded(short)
    val puts = Vector.newBuilder[String]
    val blocked = handler(tight, (_, _, _) => fail("oversized acceptance reached reservation"))
    refusedCode("conflict")(applyDirect(tight, blocked, alice, e.requestId, preview.copy(selectionHash = "0" * 64)))
    refusal(StorageFailureClass.UnitTooLarge)(request(tight, blocked, alice, e, row => { puts += row.kind; () }))
    assertEquals(puts.result(), Vector(AccountFence.name))
    assertEquals(state(store, alice, e.requestId, ids), before)
    assertEquals(tightWire.commits.size, 0)
    // The full engine check also accounts for the two companion versions the handler does not see.
    val companionShort = axis match {
      case Axis.Versions => Some(exact.copy(rows = exact.rows - 1))
      case Axis.Bytes => Some(exact.copy(bytes = exact.bytes - 1L))
      case Axis.EscapedLine => None
    }
    companionShort.foreach { limits =>
      val (peer, wire) = bounded(limits)
      refusal(StorageFailureClass.UnitTooLarge)(request(peer, handler(peer), alice, e))
      assertEquals(state(store, alice, e.requestId, ids), before)
      assertEquals(wire.commits.size, 0)
    }
    val (fitting, wire) = bounded(exact)
    val selected = preview.counts.retry.eligibleCurrentFailed.toInt
    assertEquals(selected, ids.size - 1)
    sample(s"mixed $axis edge (owned ${cost.rows}/${cost.bytes}/${cost.rowJsonBytes}, worst encoder $worstWidth)", selected, wire) {
      val result = request(fitting, handler(fitting), alice, e)
      assertEquals(result.result, Result.MassRetried(MassRetryResult(e.requestId, config.profile, preview.counts)))
      result
    }
    val (seq, rows) = blockRows(wire.commits.last)
    assertEquals(measure(rows), joined)
    assertEquals(rows.count(_.kind == Mutation.name), 1)
    val committed = state(store, alice, e.requestId, ids)
    assertEquals(committed._1, seq)
    assertEquals(committed._2.map(_.state), Vector.fill(selected)(JobState.Queued) :+ JobState.Complete)
    assertEquals(committed._3._3.size, 2)
    assert(committed._4.nonEmpty)
    if (companionShort.nonEmpty) {
      store.writing(view => before._2.foreach(row => JobRows.put(view, if (row.id == ids.last) failed(row, false, None) else row)))
      val over = envelope(plan(fitting, mass), uuid(61))
      val prior = state(store, alice, over.requestId, ids)
      assertEquals(prior._2.count(_.state == JobState.Failed), selected + 1)
      refusal(StorageFailureClass.UnitTooLarge)(request(fitting, handler(fitting), alice, over))
      assertEquals(state(store, alice, over.requestId, ids), prior)
      assertEquals(wire.commits.size, 1)
    }
  }
  test("mixed acceptance fits the full version edge and refuses short own or companion budgets whole")(atEdge(Axis.Versions))
  test("mixed acceptance fits the full measured-byte edge and refuses short own or companion budgets whole")(atEdge(Axis.Bytes))
  test("escaped mixed draft fits the frozen wire-line ceiling and one byte short refuses before buffering")(atEdge(Axis.EscapedLine))

  test("an isolated per-source prepare overflow rejects the whole mixed selection before any mass writes") {
    ClickHouseFixture { fixture =>
      val seedStore = start(fixture, fixture.engine())
      val ids = seed(seedStore, Vector(false, true))
      val prior = jobs(seedStore, ids).last
      val limits = Engines.Units.copy(rows = 24)
      val store = fixture.storage(fixture.engine(limits), config)
      val priorPins = Vector.tabulate(limits.rows - 3)(i => uuid(100L + i))
      seedStore.writing { view =>
        priorPins.foreach { gen => view.put(GenRow.row(StoredGeneration(prior.source, gen, prior.revision, prior.profile,
          PassageFormat.ContextAwareProblems.toString, gen, Some(0), prior.run, prior.id, None, 1, 1, None, retired = false, published = true, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32))) }
      }
      var budgeted = 0L
      def reserving = handler(store, (view, executing, prospective) => {
        assertEquals(prospective.map(_.job), Vector(prior.id))
        val member = prospective.head
        val pins = OwnerOperationRows.rows(view, GenRow.kind, GenRow.kind.prefix(member.ref.source))
          .map(GenRow.value).filter(gen => gen.published && !gen.retired).map(_.id).toSet
        val prepare = PrepareDraft(member.ref.source, PrepareBinding.sizing, pins, Vector(MemberObligation(member, complete = true, retire = true)))
        budgeted = PrepareBudget.measure(prepare).rows
        PrepareBudget.requireFits(executing, prepare)
      })
      val e = envelope(plan(store, reserving), uuid(31))
      val before = state(store, alice, e.requestId, ids)
      val kinds = Vector.newBuilder[String]
      refusal(StorageFailureClass.UnitTooLarge)(request(store, reserving, alice, e, row => { kinds += row.kind; () }))
      assertEquals(budgeted, limits.rows.toLong + 1L)
      assertEquals(kinds.result(), Vector(AccountFence.name))
      assertEquals(state(store, alice, e.requestId, ids), before)
      seedStore.writing(_.delete(GenRow.kind.name, GenRow.kind.key(prior.source, priorPins.head)))
      val result = request(store, reserving, alice, e)
      assertEquals(budgeted, limits.rows.toLong)
      assert(result.result.isInstanceOf[Result.MassRetried])
      assert(jobs(store, ids).forall(_.state == JobState.Queued))
    }
  }

  test("post-buffer abort and cross-engine writer refusal cannot leave a partial cohort or receipt") {
    ClickHouseFixture { fixture =>
      val store = start(fixture, fixture.engine())
      val peer = fixture.storage(fixture.engine(), config)
      val ids = seed(store, Vector(true, false))
      val mass = handler(store)
      val e = envelope(plan(store, mass), uuid(30))
      val before = state(store, alice, e.requestId, ids)
      intercept[Abandoned](request(store, mass, alice, e, after = () => throw new Abandoned))
      assertEquals(state(store, alice, e.requestId, ids), before)
      refusal(StorageFailureClass.ConflictWithWriter) {
        request(store, mass, alice, e, after = () => { peer.ingest(bob, Fixtures.snapshot()); () })
      }
      val after = state(store, alice, e.requestId, ids)
      assert(after._1 > before._1)
      assertEquals(after.copy(_1 = before._1), before)
    }
  }

  test("replaying a proven commit after a lost reply yields the stored result without a second execution") {
    ClickHouseFixture { fixture =>
      val observer = start(fixture, fixture.engine())
      val ids = seed(observer, Vector(true, false))
      val armed = new AtomicBoolean(false)
      val accepted = new AtomicBoolean(false)
      val writer = fixture.storage(fixture.over(inner => new Wire {
        def send(req: WireRequest): WireAnswer = {
          if (armed.get() && accepted.get()) throw WireLost(WireLost.Reason.Connection)
          val answer = inner.send(req)
          if (armed.get() && ClickHouseFixture.named(req) == "block" && answer.status == 200 && answer.exceptionCode.isEmpty) {
            accepted.set(true)
            throw WireLost(WireLost.Reason.Connection)
          }
          answer
        }
      }), config)
      val mass = handler(writer)
      val e = envelope(plan(writer, mass), uuid(30))
      val before = jobs(observer, ids)
      armed.set(true)
      try {
        refusal(StorageFailureClass.OutcomeUnknown)(request(writer, mass, alice, e))
        assert(accepted.get())
      } finally armed.set(false)
      val receipt = observer.mutations.receipt(alice, e.requestId)
      val committed = state(observer, alice, e.requestId, ids)
      assertEquals(committed._2.map(_.fence), before.map(_.fence + 1L))
      assertEquals(committed._3._3.size, 1)
      assertEquals(committed._4.map(_.result), Some(receipt))
      val noSecondExecution = new MassRetryHandler {
        def plan(view: ReadView, owner: String): MassRetryPlan = fail("unexpected preview")
        def apply(view: WriteView, owner: String, id: UUID, profile: String, hash: String, confirm: Boolean): MassRetryResult = fail("receipt replay executed again")
      }
      val replay = request(writer, noSecondExecution, alice, e)
      assertEquals(replay, Receipted(receipt, true, None))
      val different = e.copy(operation = Operation.ApplyMassRetry(alice, "0" * 64, false))
      refusedCode("conflict")(request(writer, noSecondExecution, alice, different))
      assertEquals(state(observer, alice, e.requestId, ids).copy(_1 = committed._1), committed)
    }
  }
}
