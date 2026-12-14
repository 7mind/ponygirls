package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{Columns, Engines, ManualPace, OwnerFreezeEngineBlock, RecordingWire, Row, Wire as ClickWire, WireAnswer, WireLost, WireRequest}
import scala.collection.mutable.ArrayBuffer

final class ClickHouseOwnerReindexTest extends munit.FunSuite {
  import ChronicleKinds.{CohortMember as _, *}

  private val config = ClickHouseFixture.config
  private val catalog = IndexProfileCatalog.current(config)
  private val declaration = ArchiveDeclaration.of(config, catalog)
  private def start(storage: ClickHouseStorage): Unit = storage.start(declaration, _ => ())
  private def job(storage: ClickHouseStorage, id: UUID): StoredJob = storage.reading(view =>
    JobRows.value(Job, view.get(Job.name, Job.key(id)).get.body))

  import OwnerOperationChange.Put

  private val owner = "a"
  private val profile = catalog.preferred.profile
  private def claimed(storage: ClickHouseStorage, who: String = owner): Claim =
    storage.claim(catalog.knownProfiles, ClaimScope.Owner(who), 300).get
  private val noReservation: RetirementReservation = (_, _, members) => members.foreach(_ => ())
  private def handler(reservation: RetirementReservation = noReservation): ClickHouseOwnerReindex =
    new ClickHouseOwnerReindex(catalog, config.indexingPolicy, reservation)
  private def preview(storage: ClickHouseStorage, service: ClickHouseOwnerReindex, who: String = owner): OwnerReindexPreview =
    storage.reading(view => service.plan(view, who))
  private def direct(storage: ClickHouseStorage, service: ClickHouseOwnerReindex, request: UUID, plan: OwnerReindexPreview,
    who: String = owner, confirm: Boolean = true): OwnerReindexOutcome = storage.writing { raw =>
    storage.accountUnits.joining(raw) { (view, _) => service(view, who, request, plan.targetProfile, plan.selectionHash, confirm) }
  }
  private def digest(plan: OwnerReindexPreview, confirm: Boolean): String =
    Wire.hash(Wire.canonical(Wire.encode(Operation.codecJson, Operation.ApplyOwnerReindex(plan.targetProfile, plan.selectionHash, confirm))))
  private def accepted(outcome: OwnerReindexOutcome): Result = Result.OwnerReindexed(OwnerReindexResult(outcome.requestId,
    outcome.targetProfile, outcome.heads, outcome.queued, outcome.alreadyCurrent, outcome.invalidatedClaims))
  private val fence = Row(AccountFence.name, AccountFenceKey, "", Columns.empty)
  private def receipt(who: String, request: UUID, bound: String, response: Result): Row =
    MutationRow.row(who, request, StoredMutation(bound, OwnerMutations.kept(response), None))
  private def receipted(storage: ClickHouseStorage, service: ClickHouseOwnerReindex, request: UUID, plan: OwnerReindexPreview,
    who: String = owner, confirm: Boolean = true): Receipted = storage.writing { raw =>
    storage.accountUnits.joining(raw) { (view, account) =>
      account.mutex(who)
      Check(account.enabled(who), "unauthorized", "owner disabled")
      val bound = digest(plan, confirm)
      MutationRow.get(view, who, request) match {
        case Some(prior) =>
          OwnerMutations.bound(prior.digest, bound)
          Receipted(prior.result, true, prior.token)
        case None =>
          val result = try view.attempt {
            val draft = service.prepare(view, who, request, plan.targetProfile, plan.selectionHash, confirm)
            val response = accepted(draft.outcome)
            draft.write(view, Vector(Put(fence), Put(receipt(who, request, bound, response))))
            response
          } catch { case error: DomainError if error.code == "conflict" => Result.Error(Failure(error.code, error.detail)) }
          view.required(view.put(receipt(who, request, bound, result)))
          Receipted(result, false, None)
      }
    }
  }
  private def readStatus(storage: ClickHouseStorage, service: ClickHouseOwnerReindex, request: UUID, who: String = owner): ReindexStatusResult =
    storage.reading(view => service.status(view, who, request))
  private def readReceipt(storage: ClickHouseStorage, request: UUID, who: String = owner): Option[StoredMutation] =
    storage.reading(view => MutationRow.get(view, who, request))
  private def completed(storage: ClickHouseStorage, service: ClickHouseOwnerReindex, who: String = owner): Boolean =
    storage.reading(view => service.completed(view, who))
  private def code(work: => Any): String = intercept[DomainError](work).code
  private def failure(work: => Any): Option[StorageFailureClass] = StorageFailure.classOf(intercept[RuntimeException](work))
  private def slots(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT count() AS n FROM control WHERE kind = 'commit'").head.whole("n")
  private def versions(fixture: ClickHouseFixture): Long = fixture.db.rows("SELECT count() AS n FROM control WHERE seq = (SELECT max(seq) FROM control)").head.whole("n")
  private def contents(fixture: ClickHouseFixture): Vector[(String, Long)] = fixture.db.rows("SELECT table, sum(rows) AS n FROM system.parts WHERE active AND database = currentDatabase() AND table != 'incarnation' GROUP BY table ORDER BY table")
    .map(row => row.text("table") -> row.whole("n")).toVector
  private def accountHooks(storage: ClickHouseStorage): ClickHouseStore = new ClickHouseStore(config, storage, () => storage)

  test("one mixed rebuild replaces even a published head, fences the owner's jobs, omits purges, and preserves another owner's work") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val sourceRequest = Fixtures.snapshot()
    val source = storage.ingest(owner, sourceRequest)
    val first = claimed(storage)
    assert(ProblemPublicationFixtures.publish(storage, first, catalog))
    val pinned = storage.session(owner, source.sessionId).view
    val running = storage.ingest(owner, Fixtures.snapshot()); val ownClaim = claimed(storage)
    assertEquals(ownClaim.jobId, running.jobId)
    val purged = storage.ingest(owner, Fixtures.snapshot())
    new ClickHouseOwnerMutations(storage, catalog).mutate(owner)(unit => assert(unit.purge(purged.sessionId)))
    val foreign = storage.ingest("b", Fixtures.snapshot()); val otherClaim = claimed(storage, "b")
    val foreignJob = job(storage, foreign.jobId)
    val recorded = ArrayBuffer.empty[CohortMember]
    val service = handler((_, _, members) => recorded ++= members)
    val request = UUID.randomUUID()
    assertEquals(code(readStatus(storage, service, request, "b")), "not-found")
    val plan = preview(storage, service)
    assertEquals((plan.heads, plan.replacements, plan.alreadyCurrent), (2L, 2L, 0L))
    val before = slots(fixture)
    val result = receipted(storage, service, request, plan)
    assertEquals(result, Receipted(accepted(OwnerReindexOutcome(request, profile, 2L, 2L, 0L, 1L)), false, None))
    assertEquals((slots(fixture), versions(fixture)), (before + 1L, 20L))
    assertEquals(recorded.map(_.ref.source).toSet, Set(source.sessionId, running.sessionId))
    assert(recorded.forall(_.ref.owner == owner))
    assertEquals(recorded.find(_.ref.source == source.sessionId).flatMap(_.previousGeneration), pinned.generationId)
    assertEquals(storage.session(owner, source.sessionId).view, pinned)
    assertEquals(job(storage, foreign.jobId), foreignJob)
    assert(!storage.renew(ownClaim, 300))
    assert(storage.renew(otherClaim, 300))
    val jobs = Vector(source.jobId, running.jobId).map(job(storage, _))
    assertEquals(jobs.map(_.fence), Vector(first.fence + 1L, ownClaim.fence + 2L))
    assertEquals(jobs.map(_.waitingSince).distinct.size, 1)
    assert(jobs.forall(j => j.state == JobState.Queued && j.attempts == 0 && j.until.isEmpty && j.bulk.contains(true)))
    assertEquals(readStatus(storage, service, request), ReindexStatusResult(request, profile, 2L, 0L, 0L, 0L, 2L))
    assert(!completed(storage, service))
    assertEquals(code(readStatus(storage, service, request, "b")), "not-found")
    assertEquals(readReceipt(storage, request, "b"), None)
    val b = preview(storage, service, "b")
    assertEquals(direct(storage, service, request, b, "b").heads, 1L)
    assertEquals(readStatus(storage, service, request, "b").total, 1L)
    assertEquals(readStatus(storage, service, request).total, 2L)
  }}

  test("the registered deployment preference queues a new job and ends the obsolete held job without inheriting its hold") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val ingested = storage.ingest(owner, Fixtures.snapshot())
    val claim = claimed(storage)
    val held = job(storage, claim.jobId)
    storage.writing(view => JobRows.put(view, held.copy(state = JobState.Queued, until = Some(ClickHouseJobTimes.fromMillis(Math.addExact(view.stamp, 300000L))),
      error = Some("held"), failureStage = Some(IndexingStage.Annotation.toString))))
    val changed = config.copy(annotation = config.annotation.copy(revision = config.annotation.revision + "-next"))
    val next = IndexProfileCatalog.current(changed)
    val deployment = fixture.storage(fixture.engine(), changed)
    val service = new ClickHouseOwnerReindex(next, changed.indexingPolicy, noReservation)
    assertEquals(code(preview(storage, service)), "unavailable")
    deployment.start(ArchiveDeclaration.of(changed, next), _ => ())
    val plan = preview(storage, service)
    assertEquals((plan.currentTargetProfile, plan.targetProfile), (profile, next.preferred.profile))
    val request = UUID.randomUUID()
    assertEquals(direct(storage, service, request, plan).queued, 1L)
    assertEquals(versions(fixture), 16L) // header, target, request, latest + one new replacement + one ended job
    val ended = job(storage, ingested.jobId)
    assertEquals((ended.state, ended.until, ended.fence, ended.error, ended.failureStage),
      (JobState.Failed, None, claim.fence + 1L, Some("explicit-rebuild-superseded"), None))
    val member = storage.reading(view => CohortRows.byRequest(view, owner, request).next())
    val replacement = job(storage, member.job)
    assertNotEquals(replacement.id, ended.id)
    assertEquals((replacement.profile, replacement.until, replacement.fence, replacement.bulk), (plan.targetProfile, None, 0L, Some(true)))
  }}

  test("a Failed reused head loses partial and chain rows but keeps its checkpoint and attempt history") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val ingested = storage.ingest(owner, Fixtures.snapshot())
    val old = claimed(storage)
    val selected = IndexCheckpoints.key(old, IndexingStage.Annotation, 0, 0, "synthetic-policy", Json.fromInt(0))
      .copy(contentHash = Some(IndexCheckpoints.hash(Json.arr(Json.fromString("synthetic content")))))
    val kept = ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(1, 0), false, "synthetic goal", Nil)))
    val partial = AnnotationPartial(kept, 4, 2, 1, Vector(2), UUID.randomUUID())
    assertEquals(storage.reserveAnnotation(old, selected, false), AnnotationReservation.Reserved(1))
    assertEquals(storage.continueAnnotation(old, selected, 1, partial), 1)
    storage.checkpoint(old, IndexCheckpoints.key(old, IndexingStage.Embedding, 0, 0, "synthetic-embedding", Json.fromString("a slice")), Json.obj("kept" -> Json.True))
    storage.fail(old, AnnotationAttempts.exhaustedCode, IndexingStage.Annotation)
    val hooks = accountHooks(storage)
    val history = (hooks.ledger(old.jobId, 0), hooks.acceptedParts(old.jobId, IndexingStage.Embedding))
    assertEquals((job(storage, old.jobId).state, hooks.partials(old.jobId).size, hooks.chainMarkers(old.jobId).size, history._1.size, history._2),
      (JobState.Failed, 1, 1, 1, 1))
    val service = handler()
    val result = direct(storage, service, UUID.randomUUID(), preview(storage, service))
    assertEquals(result.invalidatedClaims, 0L)
    assertEquals(versions(fixture), 12L)
    assertEquals((hooks.partials(old.jobId), hooks.chainMarkers(old.jobId)), (Nil, Nil))
    assertEquals((hooks.ledger(old.jobId, 0), hooks.acceptedParts(old.jobId, IndexingStage.Embedding)), history)
    val next = job(storage, ingested.jobId)
    assertEquals((next.fence, next.state, next.retryEpoch, next.kept, next.error, next.failureStage), (old.fence + 1L, JobState.Queued, 0L, false, None, None))
    assertNotEquals(next.run, old.runId)
  }}

  test("the committed receipt answers a lost response and a digest change conflicts without reexecuting") { ClickHouseFixture { fixture =>
    val first = fixture.storage(); start(first)
    val second = fixture.storage()
    val ingested = first.ingest(owner, Fixtures.snapshot())
    var reserved = 0
    val service = handler((_, _, members) => { reserved += members.size })
    val request = UUID.randomUUID()
    val plan = preview(first, service)
    val before = slots(fixture)
    val lost = new AtomicBoolean(false)
    val pace = new ManualPace
    val wire = new ClickWire {
      private val inner = fixture.db.wire()
      def send(request: WireRequest): WireAnswer = {
        val response = inner.send(request)
        if (ClickHouseFixture.named(request) == "block" && response.status == 200 && lost.compareAndSet(false, true)) {
          pace.advance(Engines.Units.duration)
          throw WireLost(WireLost.Reason.Connection)
        }
        response
      }
    }
    Engines.over(fixture.db, Engines.Units, wire, pace).use { engine => IO.blocking {
      assertEquals(failure(receipted(fixture.storage(engine), service, request, plan)), Some(StorageFailureClass.OutcomeUnknown))
    }}.unsafeRunSync()
    assert(lost.get())
    assertEquals(slots(fixture), before + 1L)
    val kept = readReceipt(second, request).get
    val replacement = job(second, ingested.jobId)
    assertEquals(receipted(second, service, request, plan), Receipted(kept.result, true, kept.token))
    assertEquals(code(receipted(second, service, request, plan, confirm = false)), "conflict")
    assertEquals(job(second, ingested.jobId), replacement)
    assertEquals(reserved, 1)
    assertEquals(readReceipt(second, request), Some(kept))
  }}

  test("input, enabled owner, prior family and payload, indexing consent and stale selection are checked in order") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val sourceRequest = Fixtures.snapshot()
    storage.ingest(owner, sourceRequest)
    val service = handler()
    val plan = preview(storage, service)
    assertEquals(code(storage.ingest(owner, sourceRequest.copy(requestId = UUID.randomUUID(), expectedRevision = 0))), "conflict")
    assertEquals(preview(storage, service), plan)
    val applied = UUID.randomUUID()
    val complete = direct(storage, service, applied, plan)
    val fresh = preview(storage, service)
    val notApplied = UUID.randomUUID()
    val mass = UUID.randomUUID()
    storage.writing(view => view.put(CohortRequestRow.row(CohortRequest(owner, mass, RequestFamily.MassRetry, profile,
      fresh.selectionHash, 0L, 0L, view.stamp, 0L, 0L))))
    val hooks = accountHooks(storage)
    hooks.indexing(owner, false, 1L)
    val before = slots(fixture)
    assertEquals(direct(storage, service, applied, plan), complete)
    assertEquals(code(direct(storage, service, applied, fresh)), "conflict")
    assertEquals(code(direct(storage, service, mass, fresh)), "conflict")
    assertEquals(code(direct(storage, service, notApplied, fresh)), "forbidden")
    assertEquals(code(direct(storage, service, notApplied, plan.copy(selectionHash = "bad"))), "invalid")
    assertEquals(code(preview(storage, service)), "forbidden")
    assertEquals(slots(fixture), before)
    hooks.indexing(owner, true, 2L)
    val refused = receipted(storage, service, notApplied, fresh)
    refused.result match { case Result.Error(value) => assertEquals(value.code, "conflict"); case other => fail(s"wanted a stale receipt, got $other") }
    assertEquals(receipted(storage, service, notApplied, fresh), refused.copy(replayed = true))
    assertEquals(code(readStatus(storage, service, notApplied)), "not-found")
    val invalid = UUID.randomUUID()
    assertEquals(code(receipted(storage, service, invalid, preview(storage, service), confirm = false)), "invalid")
    assertEquals(readReceipt(storage, invalid), None)
    storage.writing(Users.enable(_, owner, false))
    assertEquals(code(direct(storage, service, applied, plan, confirm = false)), "invalid")
    assertEquals(code(direct(storage, service, applied, plan)), "unauthorized")
  }}

  test("an empty rebuild previews and applies when the registered destination descriptors fit only as separate reads") { ClickHouseFixture { fixture =>
    start(fixture.storage())
    val (engine, limits) = fixture.configured(_.copy(maxAnswerBytes = 4096L))
    val narrow = fixture.storage(engine, config, limits)
    val service = handler()
    val request = UUID.randomUUID()
    val plan = preview(narrow, service)
    assertEquals((plan.heads, plan.replacements), (0L, 0L))
    assertEquals(direct(narrow, service, request, plan), OwnerReindexOutcome(request, profile, 0L, 0L, 0L, 0L))
    assertEquals(readStatus(narrow, service, request), ReindexStatusResult(request, profile, 0L, 0L, 0L, 0L, 0L))
    assert(completed(narrow, service))
  }}

  test("status distinguishes activated and materialized completion, a still leased older revision, failure, and folded members") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val withLease = Fixtures.snapshot()
    val live = storage.ingest(owner, withLease)
    val other = storage.ingest(owner, Fixtures.snapshot())
    val service = handler()
    val empty = UUID.randomUUID()
    assert(!completed(storage, service, "b"))
    assertEquals(direct(storage, service, empty, preview(storage, service, "b"), "b").heads, 0L)
    assert(completed(storage, service, "b"))
    val request = UUID.randomUUID()
    direct(storage, service, request, preview(storage, service))
    def status(complete: Long, superseded: Long, failed: Long, pending: Long): Unit =
      assertEquals(readStatus(storage, service, request), ReindexStatusResult(request, profile, 2L, complete, superseded, failed, pending))
    val lease = claimed(storage)
    val older = if (lease.jobId == live.jobId) lease else claimed(storage)
    assertEquals(older.jobId, live.jobId)
    storage.ingest(owner, withLease.copy(expectedRevision = 1, requestId = UUID.randomUUID()))
    val members = storage.reading(view => CohortRows.byRequest(view, owner, request).toVector.map(m => m.job -> m).toMap)
    val member = members(other.jobId)
    val witness = TicketWitness(UUID.randomUUID(), UUID.randomUUID())
    val gen = StoredGeneration(other.sessionId, witness.root, 1, profile, PassageFormat.ContextAwareProblems.toString, witness.root,
      Some(0), member.run, member.job, None, 0, 0, None, retired = false, published = false, publishedBy = Some(witness.ticket), pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)
    val otherJob = job(storage, other.jobId)
    storage.writing { view =>
      JobRows.put(view, otherJob.copy(state = JobState.Failed, until = None, error = Some("synthetic-failure")))
      view.put(CohortMemberRow.row(member.copy(completion = MemberWitness(None, Some(witness)))))
      view.put(GenRow.row(gen))
    }
    status(0, 0, 1, 1)
    storage.writing(view => JobRows.put(view, otherJob.copy(state = JobState.Queued, until = None)))
    status(0, 0, 0, 2)
    accountHooks(storage).indexing(owner, false, 1L)
    status(0, 0, 0, 2)
    val running = job(storage, older.jobId)
    storage.writing { view =>
      JobRows.put(view, running.copy(until = Some(ClickHouseJobTimes.fromMillis(view.stamp))))
      view.put(GenRow.row(gen.copy(published = true, retired = true, retiredBy = Some(UUID.randomUUID()))))
    }
    status(1, 1, 0, 0)
    assert(!completed(storage, service))
    new ClickHouseOwnerMutations(storage, catalog).mutate(owner)(unit => assert(unit.purge(other.sessionId)))
    status(1, 1, 0, 0)
    storage.writing { view =>
      view.put(CohortMemberRow.row(member.copy(completion = MemberWitness(Some(witness.root), None))))
      view.delete(Gen.name, GenRow.key(other.sessionId, witness.root))
    }
    status(1, 1, 0, 0)
    storage.writing { view =>
      val held = CohortRows.request(view, owner, request).get
      view.put(CohortRequestRow.row(held.copy(purgedComplete = 1L)))
      CohortRows.memberRows(member).foreach(row => view.delete(row.kind, row.key))
    }
    status(1, 1, 0, 0)
    new ClickHouseOwnerMutations(storage, catalog).mutate(owner)(unit => assert(unit.purge(live.sessionId)))
    storage.writing { view =>
      val held = CohortRows.request(view, owner, request).get
      view.put(CohortRequestRow.row(held.copy(purgedSuperseded = 1L)))
      CohortRows.memberRows(members(older.jobId)).foreach(row => view.delete(row.kind, row.key))
    }
    assert(storage.reading(view => CohortRows.byRequest(view, owner, request).isEmpty))
    status(1, 1, 0, 0)
  }}

  test("a read-only reservation refusal on the second member sends no block or staged content") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded(); val storage = fixture.storage(engine); start(storage)
    val jobs = Vector.fill(2)(storage.ingest(owner, Fixtures.snapshot()).jobId)
    val initial = jobs.map(job(storage, _))
    val seen = ArrayBuffer.empty[UUID]
    val request = UUID.randomUUID()
    val before = contents(fixture)
    val service = handler { (view, limits, members) =>
      assertEquals(limits, Engines.Units)
      members.foreach { member =>
        assertEquals(CohortRows.request(view, owner, request), None)
        seen += member.job
        if (seen.size == 2) throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("synthetic-reservation"), new IllegalStateException("test reserve"))
      }
    }
    val plan = preview(storage, service)
    val calls = wire.requests.size
    assertEquals(failure(receipted(storage, service, request, plan)), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(seen.toSet, jobs.toSet)
    assertEquals(contents(fixture), before)
    assertEquals(jobs.map(job(storage, _)), initial)
    assertEquals(readReceipt(storage, request), None)
    assertEquals(code(readStatus(storage, service, request)), "not-found")
    val sent = wire.requests.drop(calls).map(ClickHouseFixture.named)
    assert(!sent.exists(text => text == "block" || text.startsWith("staged ")))
  }}

  test("a second writer overtakes the draft, refusing it as a writer conflict and leaving no receipt") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val other = fixture.storage()
    val own = storage.ingest(owner, Fixtures.snapshot())
    val unrelated = storage.ingest("b", Fixtures.snapshot())
    val initial = job(storage, own.jobId)
    val request = UUID.randomUUID()
    val service = handler { (_, _, members) =>
      assertEquals(members.map(_.job).toVector, Vector(own.jobId))
      assertEquals(claimed(other, "b").jobId, unrelated.jobId)
    }
    val before = slots(fixture)
    assertEquals(failure(receipted(storage, service, request, preview(storage, service))), Some(StorageFailureClass.ConflictWithWriter))
    assertEquals(slots(fixture), before + 1L)
    assertEquals(job(storage, own.jobId), initial)
    assertEquals(readReceipt(storage, request), None)
    assertEquals(code(readStatus(storage, service, request)), "not-found")
  }}

  private def seed(storage: ClickHouseStorage, who: String, from: Int, count: Int): Unit = {
    val prototype = RevRow.largest(Fixtures.snapshot())
    storage.writing { view =>
      if (from == 0 && Users.get(view, who).isEmpty) {
        view.put(UserRow.row(StoredUser(who, who, true, false, "synthetic")))
        view.put(TargetRow.row(who -> OwnerTarget(profile, 0L)))
      }
      (from until from + count).foreach { index =>
        val source = new UUID(1L, index.toLong)
        val epoch = new UUID(2L, index.toLong)
        val revision = prototype.copy(source = source, revision = 1, binding = new UUID(3L, index.toLong), epoch = epoch,
          segments = 0, messages = 0, records = 0, messageBytes = 0L, files = Nil, rawState = None, messageTime = None, described = 0L)
        view.put(RevRow.row(revision))
        view.put(SrcRow.row(StoredSource(source, who, Wire.hash(source.toString), 1, epoch, None, tombstone = false)))
        view.put(SrcByRow.row(HeadDescription(who, source, 1, 0, None, "")))
        if (index % 2 == 0) JobRows.queued(view, StoredJob(new UUID(4L, index.toLong), source, who, 1, profile, JobState.Queued,
          0L, new UUID(5L, index.toLong), 0, None, None, None, 0, None, 0L, 0L, Some(JobWait.fromMillis(view.stamp)), Some(false), 0))
      }
    }
  }

  test("scaled native row, byte and escaped JSON ceilings each refuse one short; the whole paged selection fits exactly") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val who = "bound/é%\"😀\\\n"
    val heads = 257
    seed(storage, who, 0, heads)
    val request = UUID.randomUUID()
    val service = handler()
    val planStart = System.nanoTime()
    val plan = preview(storage, service, who)
    val previewMs = (System.nanoTime() - planStart) / 1000000L
    assertEquals(plan.heads, heads.toLong)
    val sample = storage.writing(view => service.prepare(view, who, request, plan.targetProfile, plan.selectionHash, true))
    val rows = sample.changes ++ Vector(Put(fence), Put(receipt(who, request, digest(plan, true), accepted(sample.outcome))))
    val measure = OwnerOperationBudget.measure(rows.iterator)
    val newJobs = heads / 2
    assertEquals(measure.rows, 6L + 7L * heads + newJobs)
    val engineRows = rows.collect { case Put(row) => row }
    assertEquals(OwnerFreezeEngineBlock.measure(engineRows), measure.bytes)
    val exact = Engines.Units.copy(rows = measure.rows.toInt, bytes = measure.bytes, rowJson = measure.rowJsonBytes.toInt)
    val before = contents(fixture)
    val byDimension = Vector(
      Engines.Units.copy(rows = exact.rows - 1),
      Engines.Units.copy(bytes = exact.bytes - 1L),
      Engines.Units.copy(rowJson = exact.rowJson - 1))
    byDimension.foreach { bound =>
      val wire = new RecordingWire(fixture.db.wire())
      val small = fixture.storage(fixture.over(_ => wire, bound))
      val at = wire.requests.size
      assertEquals(failure(receipted(small, service, request, plan, who)), Some(StorageFailureClass.UnitTooLarge))
      assertEquals(contents(fixture), before)
      assertEquals(readReceipt(storage, request, who), None)
      assertEquals(code(readStatus(storage, service, request, who)), "not-found")
      assert(!wire.requests.drop(at).map(ClickHouseFixture.named).exists(name => name == "block" || name.startsWith("staged ")))
    }
    val reply = new AnsweredWire(fixture.db.wire())
    val wire = new RecordingWire(reply)
    val fitting = fixture.storage(fixture.over(_ => wire, exact))
    // Republish the same layout through ordinary admission; the measured unit starts after that acknowledgement.
    fitting.writing { view =>
      view.put(view.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey).getOrElse(fail("missing serving layout")))
    }
    val warmupBlocks = wire.commits.size
    val at = reply.answers.size
    val calls = wire.requests.size
    val started = System.nanoTime()
    val result = receipted(fitting, service, request, plan, who)
    val applyMs = (System.nanoTime() - started) / 1000000L
    assertEquals(result.result, accepted(sample.outcome))
    assertEquals(versions(fixture), measure.rows)
    assertEquals(fixture.db.rows("SELECT uniqExact(_block_number) AS n FROM control WHERE seq = (SELECT max(seq) FROM control)").head.whole("n"), 1L)
    assertEquals(readStatus(storage, service, request, who).pending, heads.toLong)
    val blocks = wire.commits.drop(warmupBlocks)
    assertEquals(blocks.size, 1)
    val inserts = wire.requests.drop(calls).map(ClickHouseFixture.named)
    assert(!inserts.exists(_.startsWith("staged ")))
    // Cold: 34 includes registration, the first chain page and the guard read.
    // ClickHouseStartTest pins the guard read before proof and its absence afterward.
    assertEquals(inserts.size, 31)
    println(s"chronicle-clickhouse rebuild: heads=$heads new=$newJobs versions=${measure.rows} bytes=${measure.bytes} json-ceiling=${measure.rowJsonBytes} " +
      s"block-wire=${blocks.head.body.length} max-line-wire=${OwnerFreezeEngineBlock.lineBytes(blocks.head.body)} read-wire=${reply.answers.drop(at).map(_._2).sum} statements=${inserts.size} preview-ms=$previewMs accept-ms=$applyMs")
  }}

  test("keyset pages and canonical reads use one snapshot even when the head and job change after the first page") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val heads = 129
    seed(storage, owner, 0, heads)
    val service = handler()
    val before = preview(storage, service)
    val intervened = new AtomicBoolean(false)
    val intervening = fixture.over(inner => new ClickWire {
      def send(request: WireRequest): WireAnswer = {
        val answer = inner.send(request)
        if (ClickHouseFixture.text(request).contains("AS id, n1 FROM heads WHERE key >") && intervened.compareAndSet(false, true))
          seed(storage, owner, heads, 2)
        answer
      }
    })
    assertEquals(preview(fixture.storage(intervening), service), before)
    assert(intervened.get())
    assertEquals(preview(storage, service).heads, heads.toLong + 2L)
    assertEquals(code(direct(storage, service, UUID.randomUUID(), before)), "conflict")
  }}

  test("start and reseed resolve the current cohort run even at target epoch zero") { ClickHouseFixture { fixture =>
    val storage = fixture.storage()
    start(storage)
    val current = job(storage, storage.ingest("a", Fixtures.snapshot()).jobId)
    val moved = job(storage, storage.ingest("b", Fixtures.snapshot()).jobId)
    val retried = job(storage, storage.ingest("c", Fixtures.snapshot()).jobId).copy(retryEpoch = 1L)
    val plain = job(storage, storage.ingest("a", Fixtures.snapshot()).jobId).copy(bulk = Some(true))
    val request = UUID.randomUUID()
    storage.writing { view =>
      Vector(current, moved).foreach { job =>
        val member = CohortMember(MemberRef(job.owner, request, job.source), job.revision, job.profile, 0L, job.id, job.run,
          None, MemberWitness.empty, MemberWitness.empty)
        CohortRows.memberRows(member).foreach(view.put)
      }
      view.put(TargetRow.row(moved.owner -> OwnerTarget(moved.profile, 1L)))
      Vector(current, moved, retried).foreach(job => JobRows.put(view, job.copy(waitingSince = None, bulk = None)))
      JobRows.put(view, plain)
    }
    start(storage)
    val jobs = Vector(current, moved, retried, plain)
    def stored = jobs.map(item => job(storage, item.id))
    val filled = stored
    assertEquals(filled.map(_.bulk), Vector(Some(true), Some(false), Some(true), plain.bulk))
    assertEquals(filled.take(3).map(_.waitingSince).distinct.size, 1)
    assert(filled.head.waitingSince.nonEmpty)
    assertEquals(filled.last, plain)
    assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(4, 2))
    val renewed = stored
    assertEquals(renewed.map(_.bulk), Vector(Some(true), Some(false), Some(true), Some(false)))
    assertEquals(renewed.map(_.waitingSince).distinct.size, 1)
    assertEquals(renewed.zip(filled).map((after, before) => after.copy(waitingSince = before.waitingSince, bulk = before.bulk)), filled)
  }}

  // A published flat as the transfer importer writes it: the generation's own batch namespace, no version, no parent, and a
  // publishing run only where the source had one. The row is rewritten in its stored form and read back before any reader runs.
  private def flat(storage: ClickHouseStorage, source: UUID, run: Option[UUID]): StoredGeneration = {
    storage.writing { view =>
      val head = SrcRow.value(view.get(Src.name, Src.key(source)).getOrElse(fail("no source")))
      val generation = GenRow.value(view.get(Gen.name, GenRow.key(source, head.published.getOrElse(fail("not published")).generation)).getOrElse(fail("no generation")))
      view.put(GenRow.row(generation.copy(lineage = generation.id, version = None, parent = None, publishingRun = run, publishingJob = run.map(_ => generation.job))))
      view.put(SrcRow.row(head.copy(published = Some(PublishedGeneration.Flat(generation.id, generation.revision)))))
    }
    storage.reading { view =>
      val head = SrcRow.value(view.get(Src.name, Src.key(source)).getOrElse(fail("no source")))
      val generation = GenRow.value(view.get(Gen.name, GenRow.key(source, head.published.getOrElse(fail("not published")).generation)).getOrElse(fail("no generation")))
      assertEquals((generation.flat, generation.pointer, generation.publishingRun), (true, PublishedGeneration.Flat(generation.id, generation.revision), run))
      assertEquals(head.published, Some(generation.pointer))
      generation
    }
  }
  private def published(storage: ClickHouseStorage): IngestReceipt = {
    val ingested = storage.ingest(owner, Fixtures.snapshot())
    assert(ProblemPublicationFixtures.publish(storage, claimed(storage), catalog))
    ingested
  }

  test("a published flat generation without version, parent or historical run is rebuilt, and its selection binds that absence") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val ingested = published(storage)
    val lineage = ingested.sessionId
    val generation = storage.reading(view => GenRow.value(view.get(Gen.name, GenRow.key(lineage, SrcRow.value(view.get(Src.name, Src.key(lineage)).get).published.get.generation)).get))
    val service = handler()
    val ordinary = preview(storage, service)
    flat(storage, lineage, generation.publishingRun)
    val withRun = preview(storage, service)
    assertNotEquals(withRun.selectionHash, ordinary.selectionHash)
    flat(storage, lineage, None)
    val without = preview(storage, service)
    assertNotEquals(without.selectionHash, withRun.selectionHash)
    assertEquals((without.heads, without.replacements), (1L, 1L))
    val before = job(storage, ingested.jobId)
    // The preview taken while the generation still had its run is stale once the run is absent.
    assertEquals(code(direct(storage, handler(), UUID.randomUUID(), withRun)), "conflict")
    assertEquals(job(storage, ingested.jobId), before)
    val request = UUID.randomUUID()
    assertEquals(direct(storage, service, request, without).queued, 1L)
    assertEquals(readStatus(storage, service, request).pending, 1L)
  }}

  test("a source whose pointer is flat but whose generation is not the flat form is refused as a broken row, never rebuilt") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val ingested = published(storage)
    val source = ingested.sessionId
    val service = handler()
    val generation = flat(storage, source, None)
    val before = job(storage, ingested.jobId)
    val key = GenRow.key(source, generation.id)
    def rewrite(change: StoredGeneration => Row): Unit = storage.writing(view => view.put(change(generation)))
    val deformed = Vector[(String, StoredGeneration => Row)](
      "a foreign batch namespace" -> (g => GenRow.row(g.copy(lineage = UUID.randomUUID()))),
      "a parent" -> (g => GenRow.row(g.copy(parent = Some(UUID.randomUUID())))),
      "an integer version" -> (g => GenRow.row(g.copy(version = Some(0)))),
      "a version that is not a number" -> (g => { val row = GenRow.row(g); row.copy(body = row.body.replace("\"version\":null", "\"version\":\"0\"")) }),
      "a staged state" -> (g => GenRow.row(g.copy(published = false, format = "x", publishingRun = Some(UUID.randomUUID()), publishingJob = Some(UUID.randomUUID())))))
    deformed.foreach { (name, change) =>
      rewrite(change)
      assert(storage.reading(_.get(Gen.name, key)).exists(_.body.nonEmpty), name)
      assertEquals(failure(preview(storage, service)), Some(StorageFailureClass.Fault), name)
      val request = UUID.randomUUID()
      assertEquals(failure(direct(storage, service, request, OwnerReindexPreview(profile, profile, "0" * 64, 1L, 0L, 1L))), Some(StorageFailureClass.Fault), name)
      assertEquals(readReceipt(storage, request), None)
      assertEquals(job(storage, ingested.jobId), before)
    }
    rewrite(g => GenRow.row(g))
    assertEquals(preview(storage, service).heads, 1L)
  }}

  test("scaled flat heads, half of them without a historical run, preview, fit the unit exactly, and one row fewer refuses it whole") { ClickHouseFixture { fixture =>
    val storage = fixture.storage(); start(storage)
    val who = "flat"
    val heads = 257
    seed(storage, who, 0, heads)
    storage.writing { view =>
      (0 until heads).foreach { index =>
        val id = new UUID(1L, index.toLong)
        val generation = StoredGeneration(id, new UUID(6L, index.toLong), 1, profile, GenerationRows.formats.head, new UUID(6L, index.toLong), None,
          Option.when(index % 2 == 0)(new UUID(7L, index.toLong)), Option.when(index % 2 == 0)(new UUID(4L, index.toLong)), None, 0, 0, None,
          retired = false, published = true, None, None, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)
        view.put(GenRow.row(generation))
        view.put(SrcRow.row(SrcRow.value(view.get(Src.name, Src.key(id)).get).copy(published = Some(generation.pointer))))
      }
    }
    val request = UUID.randomUUID()
    val service = handler()
    val reply = new AnsweredWire(fixture.db.wire())
    val reading = fixture.storage(fixture.over(_ => reply, Engines.Units))
    val at = reply.answers.size
    val planStart = System.nanoTime()
    val plan = preview(reading, service, who)
    val previewMs = (System.nanoTime() - planStart) / 1000000L
    val previewWire = reply.answers.drop(at).map(_._2).sum
    assertEquals(plan.heads, heads.toLong)
    val sample = storage.writing(view => service.prepare(view, who, request, plan.targetProfile, plan.selectionHash, true))
    val rows = sample.changes ++ Vector(Put(fence), Put(receipt(who, request, digest(plan, true), accepted(sample.outcome))))
    val measure = OwnerOperationBudget.measure(rows.iterator)
    val exact = Engines.Units.copy(rows = measure.rows.toInt, bytes = measure.bytes, rowJson = measure.rowJsonBytes.toInt)
    val before = contents(fixture)
    val small = fixture.storage(fixture.over(_ => fixture.db.wire(), exact.copy(rows = exact.rows - 1)))
    assertEquals(failure(receipted(small, service, request, plan, who)), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(contents(fixture), before)
    assertEquals(readReceipt(storage, request, who), None)
    val fitting = fixture.storage(fixture.over(_ => fixture.db.wire(), exact))
    val started = System.nanoTime()
    assertEquals(receipted(fitting, service, request, plan, who).result, accepted(sample.outcome))
    val applyMs = (System.nanoTime() - started) / 1000000L
    assertEquals(readStatus(storage, service, request, who).pending, heads.toLong)
    println(s"chronicle-clickhouse flat rebuild: heads=$heads versions=${measure.rows} bytes=${measure.bytes} preview-read-wire=$previewWire " +
      s"preview-ms=$previewMs accept-ms=$applyMs")
  }}
}
