package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.time.{Clock, Instant, ZoneOffset}
import scala.concurrent.duration.*
import java.util.UUID
import ponygirls.mongodb.{Doc, Query, WriteUnit}

final class MongoPurgeTest extends munit.FunSuite {
  import ArchiveStateFixtures.*

  test("a purge rollback restores the continued run, while a committed purge hides it before the source's bounded drain") { MongoFixture { fixture =>
    val initial = Fixtures.config()
    val store = new MongoContractStore(initial, fixture)
    store.lifecycle.start(store.declaration(initial), _ => ())
    val source = store.archive.ingest("a", Fixtures.snapshot())
    val other = store.archive.ingest("b", Fixtures.snapshot())
    val changed = store.under(EmbeddingSpaceCases.space(initial, "purge-continued"))
    val claim = changed.archive.claim(Set(changed.config.profile), ClaimScope.Owner("a"), 300).get
    val key = IndexCheckpoints.annotation(claim, 0, Json.Null)
    val links = changed.continuations
    assertEquals(links(claim.jobId -> claim.runId)._1, source.jobId)
    val rollback = new RuntimeException("abandon the purge")
    intercept[RuntimeException] {
      changed.mutations.mutate("a") { writer =>
        assert(writer.purge(source.sessionId))
        throw rollback
      }
    }
    assertEquals(changed.continuations, links)
    assertEquals(changed.archive.session("a", source.sessionId).revision, 1)
    assert(changed.mutations.mutate("a")(_.purge(source.sessionId)))
    assertEquals(changed.continuations, links - (claim.jobId -> claim.runId))
    assertEquals(fixture.db.rows(ContinuedRuns.collection.name).size, links.size)
    assertEquals(List(true, false).map(published => intercept[DomainError](changed.archive.windowDecision(claim, key, published)).code), List.fill(2)("stale-claim"))
    val third = changed.under(EmbeddingSpaceCases.space(initial, "purge-next-space"))
    assertEquals(EmbeddingSpaceCases.jobs(third, source.sessionId), Map.empty[(Int, String), UUID])
    assertEquals(third.continuations.values.count(_._1 == other.jobId), 1)
    third.maintenance.deletePurged.unsafeRunSync()
    assertEquals(fixture.db.rows(ContinuedRuns.collection.name).size, third.continuations.size)
    assertEquals(third.spaceChanges.size, 2)
  }}

  test("purge immediately fences ingest and publication, and a stopped bounded deletion resumes on reopen") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    val interrupted = new RuntimeException("stop after one unit")
    val limit = Limits.production.copy(publications = PublicationLimits.production.copy(maintenanceRows = 1))
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def left(name: String): Unit = if (name == "deletePurged") throw interrupted
      def part(part: StagedPart): Unit = ()
    }
    val storage = fixture.storage(fixture.store(), config, limit, seam)
    storage.start(declaration, _ => ())
    val identity = source()
    val request = revision(identity, 0, question)
    val first = storage.ingest("a", request)
    val plan = storage.reindex.preview("a")
    val rebuild = UUID.randomUUID()
    storage.reindex("a", rebuild, plan.targetProfile, plan.selectionHash, true)
    val published = storage.claim(Set(config.profile), ClaimScope.Owner("a"), 300).get
    assert(storage.publishProblems(published, ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(published))))
    storage.ingest("a", revision(identity, 1, answered))
    val late = storage.claim(Set(config.profile), ClaimScope.Owner("a"), 300).get
    val fetch = MessageFetch(Long.MaxValue, new LargeDecodes { def apply[A](decode: => A): A = decode })
    val prepared = ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(late))
    val cached = late.messages.reader(fetch)
    assert(cached.read(0).nonEmpty)
    val other = storage.ingest("b", revision(source(), 0, question))
    storage.writing(view => WindowLeftovers.inserting(StoredLeftover(first.jobId,
      Vector(first.jobId, other.jobId).sortBy(_.toString))).write(view))
    assert(storage.mutations.mutate("a")(_.purge(first.sessionId)))
    assertEquals(intercept[DomainError](late.messages.reader(fetch).read(0)).code, "stale-claim")
    assertEquals(intercept[DomainError](cached.read(0)).code, "stale-claim")
    assertEquals(intercept[DomainError](storage.session("a", first.sessionId)).code, "not-found")
    assertEquals(intercept[DomainError](storage.ingest("a", request.copy(requestId = UUID.randomUUID()))).code, "gone")
    assert(!storage.publishProblems(late, prepared))
    assertEquals(intercept[RuntimeException](storage.maintenance.deletePurged.unsafeRunSync()), interrupted)
    val reopened = fixture.storage(fixture.store(), config, limit, UnitSeam.none)
    val epochs = reopened.security() -> reopened.indexing()
    val status = reopened.reindex.status("a", rebuild)
    assertEquals(status.complete, 1L)
    reopened.maintenance.deletePurged.unsafeRunSync()
    assertEquals(reopened.security() -> reopened.indexing(), epochs)
    assertEquals(reopened.reindex.status("a", rebuild), status)
    reopened.reading { view =>
      val sourceRange = Keys.under(Keys.id(first.sessionId))
      assert(PurgedSources.sourceRows.forall(_.in(view).first(Query(sourceRange)).isEmpty))
      assert(PurgedSources.queue.in(view).get(first.sessionId.toString).isEmpty)
      assert(Rebuilds.members.in(view).first(Query.all).isEmpty)
      assert(JobDocs.collection.in(view).get(first.jobId.toString).isEmpty)
      assertEquals(WindowLeftovers.first(view, 2).map(_.jobs), Vector(Vector(other.jobId)))
      assert(!WindowLeftovers.first(view, 2).exists(_.first == first.jobId))
      assert(Published.get(view, first.sessionId).isEmpty)
      assert(SearchDocs.words.in(view).first(Query.all).isEmpty)
      assert(SearchDocs.vectors.in(view).first(Query.all).isEmpty)
    }
    assertEquals(intercept[DomainError](reopened.ingest("a", request.copy(requestId = UUID.randomUUID()))).code, "gone")
  }}

  test("reseed counts a purged queued job as absent before and after maintenance") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val queued = storage.ingest("a", revision(source(), 0, question))
    assert(storage.mutations.mutate("a")(_.purge(queued.sessionId)))
    val before = storage.reseedClaimOrder()
    storage.maintenance.deletePurged.unsafeRunSync()
    assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(0, 0))
    assertEquals(before, ClaimOrderReseed(0, 0))
  }}

  test("retained purged jobs do not spend the reseed write bound") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val jobRoom = 12
    val limits = Limits.production.copy(unit = UnitBounds(Limits.production.unit.documents, jobRoom * JobDocs.collection.entries))
    val storage = fixture.storage(fixture.store(), config, limits, UnitSeam.none)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val purged = Vector.fill(jobRoom)(storage.ingest("a", revision(source(), 0, question)))
    purged.foreach(receipt => assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId))))
    storage.ingest("a", revision(source(), 0, question))
    assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(1, 0))
    storage.maintenance.deletePurged.unsafeRunSync()
    assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(1, 0))
  }}

  test("status counts, charges and pages live jobs without reading the purge backlog into a command") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val Vector(removed, live) = Vector.fill(2)(storage.ingest("a", revision(source(), 0, question))).sortBy(_.jobId.toString): @unchecked
    storage.ingest("b", revision(source(), 0, question))
    assert(storage.mutations.mutate("a")(_.purge(removed.sessionId)))
    val backlog = 128
    storage.writing { view =>
      PurgedSources.queue.in(view).insertAll(Vector.fill(backlog)(Doc("_id" -> Doc.text(UUID.randomUUID().toString), "owner" -> Doc.text("a"))))
    }
    val log = new StatementLog(fixture)
    try {
      var charged = 0L
      val budget = ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit = charged += bytes })
      val statements = log.during {
        val status = storage.statuses("a", 0, 1, budget)
        assertEquals(status.total, 1)
        assertEquals(status.jobs.map(_.id), List(live.jobId))
      }
      val cost = storage.reading(view => JobDocs.cost(JobDocs.get(view, live.jobId).get))
      assertEquals(charged, Reads.count("count", 1) + cost)
      val markers = statements.filter(_.collection == PurgedSources.queue.name)
      assertEquals(markers.map(read => (read.keys, read.answered)), Vector(1L -> 1L))
      assertEquals(statements.filter(_.collection == JobDocs.collection.name).map(_.operation), Vector.fill(3)("aggregate"))
    } finally log.close()
  }}

  List(true, false).foreach { exact =>
    test(if (exact) "exact ingest replay answers the receipt after purge" else "changed ingest replay conflicts after purge") { MongoFixture { fixture =>
      val config = Fixtures.config()
      val storage = fixture.storage(config)
      storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
      val request = revision(source(), 0, question)
      val receipt = storage.ingest("a", request)
      assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId)))
      def replay(): Unit = if (exact) assertEquals(storage.ingest("a", request), receipt) else {
        val changed = request.copy(metadata = request.metadata.copy(title = request.metadata.title + " changed"))
        assertEquals(intercept[DomainError](storage.ingest("a", changed)).code, "conflict")
      }
      replay()
      storage.maintenance.deletePurged.unsafeRunSync()
      replay()
      storage.reading { view =>
        val retained = Receipts.collection.in(view).get(Receipts.key(receipt.sessionId, request.requestId)).get
        assertEquals(retained.size, 4, "only the source/request key, revision, job id and digest remain")
        assertEquals(Receipts.get(view, receipt.sessionId, request.requestId).map(_.receipt), Some(receipt))
      }
    }}
  }

  test("job ports agree that a retained purged job does not exist") { MongoFixture { fixture =>
    val owner = "a"
    val config = Fixtures.config()
    val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    val storage = fixture.storage(config)
    storage.start(declaration, _ => ())
    val scope = ClaimScope.Owner(owner)
    val request = revision(source(), 0, question)
    val receipt = storage.ingest(owner, request)
    val plan = storage.reindex.preview(owner)
    val rebuild = UUID.randomUUID()
    storage.reindex(owner, rebuild, plan.targetProfile, plan.selectionHash, true)
    val claim = storage.claim(storage.knownProfiles, scope, 300).get
    assertEquals(claim.jobId, receipt.jobId)
    val stage = IndexingStage.Annotation
    val key = IndexCheckpoints.annotation(claim, 0, Json.Null)
    val partial = AnnotationPartial(ProblemPassages.Decision(Vector.empty), 2, 1, 1, Vector(1), UUID.randomUUID())
    val rows = ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(claim))
    val failure = ProviderFailure("model-http", stage, ProviderFailureClass.Refunded, Some(1))
    val clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)
    val order = ActivityClaimOrderView.of(config)
    val activity = storage.activity(order, clock)
    val hints = storage.hints(order, clock)
    val expression = "profile:"
    val hint = ExpressionHintQuery(ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None), expression, expression.length, 1)
    val user = UserInfo(owner, owner, List(Scope.Read))
    val jobPage = ActivityJobsQuery(None, ActivityJobScope.All, "", ActivityJobSort.JobId, SortDirection.Asc, None, 1)
    val collectors = ActivityQuery("", ActivityCollectorSort.CollectorId, SortDirection.Asc, None, 1)
    val next = config.copy(annotation = config.annotation.copy(model = "another-synthetic-model"))
    val switched = fixture.storage(next)
    switched.start(ArchiveDeclaration.of(next, IndexProfileCatalog.current(next)), _ => ())
    val staging = storage.writing(unit => Publication.start(unit, storage.standing(unit, claim), Vector.empty, None,
      config.indexing.metadataHorizonWindows, storage.limits.unit).get._1)
    assertEquals(activity.claimOrderSummary(user).queue.activeRunning, 1L)
    assert(hints.hints(owner, hint).hints.nonEmpty)
    storage.writing { view =>
      val job = JobDocs.get(view, claim.jobId).get
      JobDocs.put(view, job.copy(waitingSince = None, bulk = None))
    }
    storage.offerPrefix(claim, 0, 1)
    val ticket = storage.claimPrefix(storage.knownProfiles, 300).get
    storage.authorizePrefix(ticket)
    assert(storage.mutations.mutate(owner)(_.purge(receipt.sessionId)))
    val raw = storage.reading(view => JobDocs.collection.in(view).get(claim.jobId.toString))
    assert(raw.nonEmpty)

    def refuses(code: String)(work: => Any): Unit = assertEquals(intercept[DomainError](work).code, code)
    def stale(work: => Any): Unit = refuses("stale-claim")(work)
    def retryPlan = storage.mutations.retryFailedPlan(owner)
    def rebuildPlan = storage.mutations.reindexPlan(owner)(_ => ())
    def massPlan = storage.mutations.massRetryPlan(owner)(_ => ())
    val noJob = MassRetryCounts(0L, 0L, 0L, 0L, RetryFailedCounts(0L, 0L, 0L, 0L, 0L, 0L, 0L))
    val cases: Map[Class[?], (Set[String], List[(String, () => Unit)])] = Map(
      classOf[JobClaims] -> (Set.empty, List(
        "claim" -> (() => assertEquals(storage.claim(storage.knownProfiles, scope, 300), None)),
        "claimInLane" -> (() => assertEquals(storage.claimInLane(storage.knownProfiles, scope, 300, ClaimLane.of(2, 1, 1)), ClaimOutcome.Idle)))),
      classOf[PrefixClaims] -> (Set.empty, List(
        "offerPrefix" -> (() => stale(storage.offerPrefix(claim, 0, 1))),
        "claimPrefix" -> (() => assertEquals(storage.claimPrefix(storage.knownProfiles, 300), None)),
        "authorizePrefix" -> (() => stale(storage.authorizePrefix(ticket))),
        "renewPrefix" -> (() => assert(!storage.renewPrefix(ticket, 300))),
        "prefixCheckpoint" -> (() => stale(storage.prefixCheckpoint(ticket, key))),
        "savePrefix" -> (() => stale(storage.savePrefix(ticket, key.copy(stage = IndexingStage.Embedding), Json.Null))),
        "finishPrefix" -> (() => assert(!storage.finishPrefix(ticket, true, 0))))),
      classOf[SessionArchive] -> (Set("knownProfiles", "session", "publicationParent", "retire"), List(
        "ingest" -> (() => refuses("gone")(storage.ingest(owner, request.copy(requestId = UUID.randomUUID(), expectedRevision = 1)))),
        "indexingProgress" -> (() => assertEquals(storage.indexingProgress(owner), None)),
        "renew" -> (() => assert(!storage.renew(claim, 300))),
        "defer" -> (() => assert(!storage.defer(claim, 1))),
        "handoff" -> (() => assert(!storage.handoff(claim, IndexLane.Embedding))),
        "progress" -> (() => assert(!storage.progress(claim, 1, 1))),
        "authorizeModelDispatch" -> (() => stale(storage.authorizeModelDispatch(claim))),
        "publishProblems" -> (() => assert(!storage.publishProblems(claim, rows))),
        "fail" -> (() => { storage.fail(claim, "model-timeout"); storage.fail(claim, "model-timeout", stage) }),
        "holdTransient" -> (() => assertEquals(storage.holdTransient(claim, Some(stage), Deadline.now + 30.seconds), TransientOutcome.Ended)),
        "holdProvider" -> (() => assertEquals(storage.holdProvider(claim, failure, Deadline.now + 30.seconds), ProviderOutcome.Ended)))),
      classOf[IndexCheckpoints] -> (Set.empty, List(
        "reserveAnnotation" -> (() => { stale(storage.reserveAnnotation(claim, key)); stale(storage.reserveAnnotation(claim, key, true)) }),
        "rejectAnnotation" -> (() => { stale(storage.rejectAnnotation(claim, key, 1, "reason")); stale(storage.rejectAnnotation(claim, key, 1, "reason", true)) }),
        "loadPartial" -> (() => stale(storage.loadPartial(claim, key))),
        "discardPartial" -> (() => stale(storage.discardPartial(claim, key))),
        "continueAnnotation" -> (() => stale(storage.continueAnnotation(claim, key, 1, partial))),
        "acceptAnnotation" -> (() => stale(storage.acceptAnnotation(claim, key, 1, 1, Json.Null))),
        "checkpoint" -> (() => { stale(storage.checkpoint(claim, key)); stale(storage.checkpoint(claim, key, Json.Null)) }),
        "windowWork" -> (() => stale(storage.windowWork(claim, key))),
        "windowDecision" -> (() => stale(storage.windowDecision(claim, key, false))),
        "publishedContent" -> (() => stale(storage.publishedContent(claim))),
        "discardCheckpoints" -> (() => stale(storage.discardCheckpoints(claim, stage, 0))))),
      classOf[ArchiveLifecycle] -> (Set("activeImperativeAccounts", "imperativeAccountsSealedByAnotherKey", "requireApproximateSearch"), List(
        "start" -> (() => {
          storage.start(declaration, line => assertEquals(line, ArchiveLifecycle.startFillLine(0)))
          assertEquals(storage.reading(unit => JobDocs.read(unit, JobDocs.Unfinished)), Vector.empty)
        }),
        "reseedClaimOrder" -> (() => assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(0, 0))))),
      classOf[SessionReads] -> (Set("session", "readSession", "messages", "pageChunks", "locateMessage"), List(
        "statuses" -> (() => assertEquals(storage.statuses(owner, 0, 1), StatusResult(Nil, 0))))),
      classOf[OwnerMutations] -> (Set("mutate", "groups", "receipt", "profileSwitchPlan"), List(
        "retryFailedPlan" -> (() => assertEquals(retryPlan.counts, RetryFailedCounts(0L, 0L, 0L, 0L, 0L, 0L, 0L))),
        "massRetryPlan" -> (() => assertEquals(massPlan.counts, noJob)),
        "reindexPlan" -> (() => assertEquals(rebuildPlan.heads, 0L)),
        "reindexStatus" -> (() => assertEquals(storage.mutations.reindexStatus(owner, rebuild)(_ => ()).superseded, 1L)))),
      classOf[OwnerUnit] -> (Set("receipted", "attempt", "memberships", "created", "held", "owns", "members", "invitations", "invited", "invitation", "accepted", "removed", "deleted"), List(
        "purge" -> (() => assert(storage.mutations.mutate(owner)(_.purge(receipt.sessionId)))),
        "retryJob" -> (() => refuses("not-found")(storage.mutations.mutate(owner)(_.retryJob(claim.jobId)))),
        "retryFailed" -> (() => {
          val plan = retryPlan
          assertEquals(storage.mutations.mutate(owner)(_.retryFailed(UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)).retried, 0L)
        }),
        "massRetry" -> (() => {
          val plan = massPlan
          val request = UUID.randomUUID()
          assertEquals(storage.mutations.mutate(owner)(_.massRetry(request, plan.targetProfile, plan.selectionHash, true)), MassRetryResult(request, plan.targetProfile, noJob))
        }),
        "reindex" -> (() => {
          val plan = rebuildPlan
          assertEquals(storage.mutations.mutate(owner)(_.reindex(UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)).queued, 0L)
        }),
        "profileSwitch" -> (() => {
          val plan = switched.mutations.profileSwitchPlan(owner)(_ => ())
          val request = OwnerProfileSwitch.Apply(UUID.randomUUID(), plan.targetProfile, plan.selectionHash)
          switched.mutations.mutate(owner)(_.profileSwitch(request))
        }))),
      classOf[OwnerReindex] -> (Set.empty, List(
        "preview" -> (() => assertEquals(storage.reindex.preview(owner).heads, 0L)),
        "status" -> (() => assertEquals(storage.reindex.status(owner, rebuild).superseded, 1L)),
        "completed" -> (() => assert(!storage.reindex.completed(owner))),
        "apply" -> (() => {
          val plan = storage.reindex.preview(owner)
          assertEquals(storage.reindex(owner, UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true).queued, 0L)
        }))),
      classOf[ActivityIndex] -> (Set.empty, List(
        "summary" -> (() => assertEquals(activity.summary(user, collectors).archiveHeads, 0L)),
        "jobs" -> (() => assertEquals(activity.jobs(owner, jobPage).total, 0L)),
        "claimOrderSummary" -> (() => assertEquals(activity.claimOrderSummary(user).queue.activeRunning, 0L)),
        "claimOrderJobs" -> (() => assertEquals(activity.claimOrderJobs(owner, ActivityClaimOrderJobsQuery(jobPage, None)).page.total, 0L)))),
      classOf[ExpressionHintIndex] -> (Set.empty, List(
        "hints" -> (() => assertEquals(hints.hints(owner, hint).hints, Nil)))),
      classOf[StorageMaintenance] -> (Set("pruneCandidates", "deletePurged", "sweepUploads", "tune", "retire", "collectIndex"), List(
        "sweepStaged" -> (() => {
          storage.maintenance.sweepStaged.unsafeRunSync()
          assertEquals(storage.reading(unit => StagedDocs.get(unit, claim.jobId, claim.runId)), Some(staging), "only deletePurged will erase this cursor")
        })))
    )
    // The classified names are exhaustive, including mixed ports whose other operations never look up jobs.
    val overloaded = Set("claim", "fail", "reserveAnnotation", "rejectAnnotation", "checkpoint", "readSession", "messages", "pageChunks", "statuses")
    cases.foreach { (port, entry) =>
      val (nonJob, members) = entry
      val declared = port.getDeclaredMethods.iterator.filter { method =>
        val modifiers = method.getModifiers
        java.lang.reflect.Modifier.isPublic(modifiers) && !java.lang.reflect.Modifier.isStatic(modifiers) && !method.isSynthetic
      }.toVector
      val expected = (nonJob ++ members.map(_._1)).map(name => name -> (if (overloaded(name)) 2 else 1)).toMap
      assertEquals(declared.groupMapReduce(_.getName)(_ => 1)(_ + _), expected, port.getSimpleName)
    }
    storage.reading { view =>
      assertEquals(JobDocs.get(view, claim.jobId), None, "job by id")
      assertEquals(JobDocs.all(view, Seq(claim.jobId)), Vector.empty, "jobs by ids")
    }
    val last = List("reindex", "apply", "profileSwitch", "sweepStaged")
    val members = cases.valuesIterator.flatMap(_._2).toList
    (members.filterNot((name, _) => last.contains(name)) ++ last.flatMap(name => members.filter(_._1 == name))).foreach { (name, check) =>
      check()
      assertEquals(storage.reading(view => JobDocs.collection.in(view).get(claim.jobId.toString)), raw, name)
    }
  }}

  test("sweepStaged does not look up a source per retained purge cursor and still sweeps an unrelated abandoned stage") { MongoFixture { fixture =>
    val owner = "a"
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    def stage(): StoredStaging = {
      val receipt = storage.ingest(owner, revision(source(), 0, question))
      val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), 300).get
      assertEquals(claim.jobId, receipt.jobId)
      storage.writing(unit => Publication.start(unit, storage.standing(unit, claim), Vector.empty, None,
        config.indexing.metadataHorizonWindows, storage.limits.unit).get._1)
    }
    val backlog = 8
    val purged = Vector.fill(backlog) {
      val staged = stage()
      assert(storage.mutations.mutate(owner)(_.purge(staged.source)))
      staged
    }
    val abandoned = stage()
    storage.writing(unit => StagedDocs.advance(unit, abandoned.copy(abandoned = true)))
    val log = new StatementLog(fixture)
    val statements = try log.during(storage.maintenance.sweepStaged.unsafeRunSync()) finally log.close()
    storage.reading { view =>
      assertEquals(StagedDocs.get(view, abandoned.job, abandoned.run), None)
      purged.foreach(staged => assertEquals(StagedDocs.get(view, staged.job, staged.run), Some(staged)))
    }
    val sources = statements.filter(_.collection == Sources.collection.name)
    assertEquals(sources.size, 1, "only the source recheck in the abandoned stage's deletion unit")
    storage.maintenance.deletePurged.unsafeRunSync()
    storage.reading(view => purged.foreach(staged => assertEquals(StagedDocs.get(view, staged.job, staged.run), None)))
  }}

  test("purged queued and Running jobs do not spend either order's claim probes or the running allowance") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val limits = Limits.production.copy(jobs = Limits.production.jobs.copy(running = 1))
    val storage = fixture.storage(fixture.store(), config, limits, UnitSeam.none)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val profiles = storage.knownProfiles
    val scope = ClaimScope.Owner("a")
    val queued = Vector.fill(ClaimRule.maxProbes + 1)(storage.ingest("a", revision(source(), 0, question))).sortBy(_.sessionId.toString)
    val running = Vector.fill(2)(storage.ingest("a", revision(source(), 0, question)))
    storage.writing { view =>
      queued.zipWithIndex.foreach { (receipt, index) =>
        val job = JobDocs.get(view, receipt.jobId).get
        JobDocs.put(view, job.copy(waitingSince = Some(view.now.minusSeconds((queued.size - index).toLong))))
      }
      running.foreach { receipt =>
        val job = JobDocs.get(view, receipt.jobId).get
        JobDocs.put(view, job.copy(state = JobState.Running, until = Some(view.now.plusSeconds(60))))
      }
    }
    (queued.init ++ running).foreach(receipt => assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId))))
    val orders = List(Claims.Order.Today(LargeJobs.Admitted), Claims.Order.Waiting(ClaimLane.of(2, 1, 1)))
    orders.foreach { order =>
      val next = storage.reading(view => Claims.read(view, profiles, scope, order, storage.ownerIndexing(view, _, None), limits.jobs))
      assertEquals(next.plan.taken.map(_.job.id), Some(queued.last.jobId), order.toString)
    }
    assertEquals(storage.claim(profiles, scope, 300).map(_.jobId), Some(queued.last.jobId))
  }}

  test("records of transient and provider holds do not replay after the source is purged") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    def next(): Claim = {
      storage.ingest("a", revision(source(), 0, question))
      storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), 300).get
    }
    val transient = next()
    def holdTransient() = storage.holdTransient(transient, Some(IndexingStage.Annotation), Deadline.now + 30.seconds)
    assert(holdTransient().isInstanceOf[TransientOutcome.Held])
    assert(holdTransient().isInstanceOf[TransientOutcome.Held])
    assert(storage.mutations.mutate("a")(_.purge(transient.sessionId)))
    assertEquals(holdTransient(), TransientOutcome.Ended)
    val provider = next()
    val failure = ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1))
    def holdProvider() = storage.holdProvider(provider, failure, Deadline.now + 30.seconds)
    assert(holdProvider().isInstanceOf[ProviderOutcome.Held])
    assert(holdProvider().isInstanceOf[ProviderOutcome.Held])
    assert(storage.mutations.mutate("a")(_.purge(provider.sessionId)))
    assertEquals(holdProvider(), ProviderOutcome.Ended)
  }}

}
