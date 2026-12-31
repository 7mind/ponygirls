package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.lang.reflect.Modifier
import java.time.Clock
import java.util.UUID
import scala.concurrent.duration.*

final class ClickHousePurgeTest extends munit.FunSuite with SessionReadsFixtures with ClickHouseContentFixtures {
  protected def adapter: StoreAdapter = ClickHouseAdapter
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  private val owner = "a"
  private val reader = "b"
  private val budget = ReadBudget.unrestricted
  private val noFilter = SearchFilter(None, None, None, None, Nil)
  private val vector = List(1.0, 0.0, 0.0)
  private val annotation = IndexingStage.Annotation
  private val provider = ProviderFailure("model-timeout", IndexingStage.Embedding, ProviderFailureClass.Charged, None)
  private val jobList = ActivityJobsQuery(None, ActivityJobScope.All, "", ActivityJobSort.JobId, SortDirection.Asc, None, 10)
  private val collectorList = ActivityQuery("", ActivityCollectorSort.CollectorId, SortDirection.Asc, None, 10)
  private final case class Signature(name: String, parameters: List[Class[?]])
  private def sig(name: String, parameters: Class[?]*): Signature = Signature(name, parameters.toList)
  private val stringType = classOf[String]
  private val uuidType = classOf[UUID]
  private val intType = classOf[Int]
  private val optionType = classOf[Option[?]]
  private val claimType = classOf[Claim]
  private val checkpointKeyType = classOf[CheckpointKey]
  private def user(id: String): UserInfo = UserInfo(id, id, List(Scope.Read))
  private def purge(storage: ClickHouseStorage, id: UUID): Boolean = storage.mutations.mutate(owner)(_.purge(id))
  private def fails(code: String)(work: => Any): Unit = assertEquals(refused(work)._1, code)
  private def take(storage: ClickHouseStorage): Option[Claim] = storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), 300)
  private def work(claim: Claim): CheckpointKey = IndexCheckpoints.key(claim, annotation, 0, 0, "purge-case", Json.obj())
  private def share(storage: ClickHouseStorage): Unit = {
    val (group, invitation) = (UUID.randomUUID(), UUID.randomUUID())
    storage.mutations.mutate(owner) { unit => unit.created(group, "purge case"); unit.invited(invitation, group, reader) }
    storage.mutations.mutate(reader)(_.accepted(invitation, group))
  }

  test("erasure resumes an older purge marker and drains the purge queued behind it") { ClickHouseFixture { fixture =>
    import ChronicleKinds.{Job, PurgeQ, Rev}
    val storage = started(fixture)
    val requests = List(revision(identity(), 0, List("m1" -> "first")), revision(identity(), 0, List("m2" -> "second")))
    val purges = requests.map(request => request -> storage.ingest(owner, request)).sortBy(_._2.sessionId.toString)
    purges.foreach { (_, receipt) => assert(purge(storage, receipt.sessionId)) }
    val older = purges.head._2.sessionId
    // Before uploads the marker named the owner in its body, and kept no canonical source key.
    storage.writing { view =>
      val marker = view.get(PurgeQ.name, PurgeQ.key(older)).get
      view.put(marker.copy(columns = ponygirls.clickhouse.Columns.empty))
    }
    val remaining = purges.flatMap { (_, receipt) =>
      List(PurgeQ.name -> PurgeQ.key(receipt.sessionId), Rev.name -> Rev.key(receipt.sessionId, 1), Job.name -> Job.key(receipt.jobId))
    }.toSet
    assert(remaining.subsetOf(state(fixture).keySet))
    val resumed = started(fixture)
    resumed.maintenance.deletePurged.unsafeRunSync()
    assertEquals(state(fixture).keySet.intersect(remaining), Set.empty[(String, String)])
    purges.foreach { (request, receipt) => assertEquals(resumed.ingest(owner, request), receipt) }
  }}

  test("purge removes the owner's session and job at its commit and keeps the ingest receipt") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val request = Fixtures.snapshot()
    val receipt = storage.ingest(owner, request)
    val security = storage.security()
    val indexing = storage.indexing()
    def sourceState = state(fixture).filterNot(_._1._1 == ChronicleKinds.AccountFence.name)
    val before = sourceState
    assert(!storage.mutations.mutate(reader)(_.purge(receipt.sessionId)))
    assert(!purge(storage, UUID.randomUUID()))
    assertEquals(sourceState, before)
    val stopped = new IllegalStateException("owner unit rolled back")
    assertEquals(intercept[IllegalStateException](storage.mutations.mutate(owner) { unit =>
      assert(unit.purge(receipt.sessionId)); throw stopped
    }), stopped)
    assertEquals(sourceState, before)
    val requestId = UUID.randomUUID()
    val result = Result.Mutation(MutationReceipt(requestId, "Purge", Some(receipt.sessionId)))
    storage.mutations.mutate(owner) { unit =>
      unit.receipted(requestId, "purge-case", None) { assert(unit.purge(receipt.sessionId)); result }
    }
    assertEquals(storage.mutations.receipt(owner, requestId), result)
    assertEquals(storage.security(), security + 1)
    assertEquals(storage.indexing(), indexing)
    assert(purge(storage, receipt.sessionId))
    fails("not-found")(storage.session(owner, receipt.sessionId))
    assertEquals(storage.statuses(owner, 0, 10, budget), StatusResult(Nil, 0))
    def replays(): Unit = {
      assertEquals(storage.ingest(owner, request), receipt)
      fails("conflict")(storage.ingest(owner, request.copy(redacted = !request.redacted)))
      fails("gone")(storage.ingest(owner, again(request, 1)))
    }
    replays()
    storage.maintenance.deletePurged.unsafeRunSync()
    replays()
    assertEquals(storage.security(), security + 1)
  }}

  test("source-bearing port inventory: a published source and a running claim are gone to all paths before erasure") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    share(storage)
    val next = config.copy(annotation = config.annotation.copy(model = "purge-inventory-next"))
    val deployed = started(fixture, fixture.engine(), next)
    val request = revision(Fixtures.snapshot().source, 0, List("m0" -> "copper bridge", "m1" -> "copper elsewhere"))
    val receipt = storage.ingest(owner, request)
    val current = take(storage).get
    val published = publish(store(storage), current)
    val nextRequest = revision(request.source, 1, List("m0" -> "copper bridge", "m1" -> "copper elsewhere", "m2" -> "third message"))
    storage.ingest(owner, nextRequest)
    val running = take(storage).get
    val (id, key) = (receipt.sessionId, work(running))
    val stage = Json.fromString("accepted")
    storage.checkpoint(running, key, stage)
    val rows = ProblemsPublication.rows(TestPublications.from(running, Nil))
    val partial = AnnotationPartial(ProblemPassages.Decision(Vector.empty), 2, 1, 1, Vector(1), UUID.randomUUID())
    val clock = Clock.systemUTC()
    val activity = new ClickHouseActivity(storage, IndexProfileCatalog.current(config), ActivityClaimOrderView.of(config), clock)
    val hints = new ClickHouseExpressionHints(storage, activity, clock)
    val tagQuery = TagSearchQuery("", noFilter, None, 10, SessionScope.none)
    val anchor = Span("m0", 0, 4)
    val passage = storage.passages(reader, id, 0, 10, Some(published)).passages.head.id
    val fresh = SearchQuery("copper", SearchMode.Lexical, noFilter, 10, 0)
    assertEquals(storage.search(reader, fresh, SessionScope.none, None, budget).total, 1)
    assertEquals(storage.statuses(reader, 0, 10, budget).total, 2)
    assertEquals(storage.checkpoint(running, key), Some(stage))
    assert(hints.read(reader, ExpressionHintTarget.Archive(), Some(HintField.Tag), "", 10).values.nonEmpty)
    val cursor = storage.searchSessionMessages(reader, id, published, "copper", None, 1, budget).nextCursor
    assert(cursor.nonEmpty)
    val raws = storage.rawStore(64)
    val judged: AccountReading => Unit = _ => ()
    val pinned = raws.pin(reader, judged, id, receipt.revision, 0)
    storage.offerPrefix(running, 0, 1)
    val ticket = storage.claimPrefix(storage.knownProfiles, 300).get
    storage.authorizePrefix(ticket)
    val security = storage.security()
    assert(purge(storage, id))
    assertEquals(storage.security(), security + 1)
    val purged = state(fixture)
    assert(purged.contains(ChronicleKinds.Job.name -> ChronicleKinds.Job.key(running.jobId)), "no erasure has run")
    val joinedRequest = UUID.randomUUID()
    val directRequest = UUID.randomUUID()
    val targetKey = ChronicleKinds.Target.name -> ChronicleKinds.Target.key(owner)
    def target = storage.reading(_.get(targetKey._1, targetKey._2).map(TargetRow.value(_)._2).get)
    val previousTarget = target
    def noFailed = RetryFailedCounts(0L, 0L, 0L, 0L, 0L, 0L, 0L)
    def noMass = MassRetryCounts(0L, 0L, 0L, 0L, noFailed)
    val inventory: List[(Class[?], List[(Signature, () => Any)])] = List(
      classOf[RawStore] -> List(
        sig("raw", stringType, uuidType, optionType) -> (() => fails("not-found")(raws.raw(reader, id, None))),
        sig("manifest", stringType, classOf[Function1[?, ?]], uuidType, optionType) -> (() => fails("not-found")(raws.manifest(reader, judged, id, None))),
        sig("pin", stringType, classOf[Function1[?, ?]], uuidType, intType, intType) -> (() => fails("not-found")(raws.pin(reader, judged, id, receipt.revision, 0))),
        sig("window", stringType, classOf[Function1[?, ?]], classOf[RawStore.Pin], java.lang.Long.TYPE, java.lang.Long.TYPE) -> (() => fails("not-found")(raws.window(reader, judged, pinned, 0L, 1L)))),
      classOf[SessionReads] -> List(
        sig("session", stringType, uuidType) -> (() => fails("not-found")(storage.session(reader, id))),
        sig("readSession", stringType, uuidType, optionType, classOf[ReadBudget]) -> (() => fails("not-found")(storage.readSession(reader, id, Some(published), budget))),
        sig("messages", stringType, uuidType, intType, intType, optionType, classOf[ReadBudget]) -> (() => fails("not-found")(storage.messages(reader, id, 0, 10, None, budget))),
        sig("pageChunks", stringType, uuidType, intType, intType, optionType, classOf[ReadBudget]) -> (() => fails("not-found")(storage.pageChunks(reader, id, 0, 10, Some(published), budget))),
        sig("locateMessage", stringType, uuidType, classOf[ContentView], stringType) -> (() => fails("not-found")(storage.locateMessage(reader, id, published, "m0"))),
        sig("statuses", stringType, intType, intType, classOf[ReadBudget]) -> (() => List(owner, reader).foreach(who => assertEquals(storage.statuses(who, 0, 1, budget), StatusResult(Nil, 0))))),
      classOf[PassageReader] -> List(
        sig("passages", stringType, uuidType, intType, intType, optionType) -> (() => fails("not-found")(storage.passages(reader, id, 0, 10, Some(published)))),
        sig("passageSpans", stringType, uuidType, uuidType, intType, intType, optionType) -> (() => fails("not-found")(storage.passageSpans(reader, id, passage, 0, 10, Some(published))))),
      classOf[MessageSearchReader] -> List(sig("searchSessionMessages", stringType, uuidType, classOf[ContentView], stringType, optionType, intType, classOf[ReadBudget]) -> (() => fails("not-found")(storage.searchSessionMessages(reader, id, published, "copper", cursor, 10, budget)))),
      classOf[ContextReader] -> List(sig("readMessageContext", stringType, uuidType, classOf[ContentView], classOf[Span], intType, intType, classOf[ReadBudget]) -> (() => fails("not-found")(storage.readMessageContext(reader, id, published, anchor, 0, 0, budget)))),
      classOf[SearchIndex] -> List(
        sig("search", stringType, classOf[SearchQuery], classOf[SessionScope], optionType, classOf[ReadBudget]) -> (() => for {
          who <- List(owner, reader)
          mode <- List(SearchMode.Lexical, SearchMode.Semantic, SearchMode.Hybrid)
          scope <- List(SessionScope.none, SessionScope(List(id), Nil), SessionScope(Nil, List(request.source.producerSessionId)))
        } {
          val result = storage.search(who, fresh.copy(mode = mode), scope, Option.when(mode != SearchMode.Lexical)(vector), budget)
          assertEquals((result.hits, result.total), (Nil, 0))
        }),
        sig("facets", stringType, classOf[SearchFilter], classOf[SessionScope], classOf[ReadBudget]) -> (() => assertEquals(storage.facets(reader, noFilter, SessionScope.none, budget).projects, Nil)),
        sig("tags", stringType, classOf[TagSearchQuery], classOf[ReadBudget]) -> (() => assertEquals(storage.tags(reader, tagQuery, budget), Nil)),
        sig("embeddingProgress", stringType) -> (() => List(owner, reader).foreach(who => assertEquals(storage.embeddingProgress(who), EmbeddingProgress(0, 0, 0))))),
      classOf[ExpressionHintStore] -> List(sig("read", stringType, classOf[ExpressionHintTarget], optionType, stringType, intType) -> (() => {
        List(owner, reader).foreach(who => assertEquals(hints.read(who, ExpressionHintTarget.Archive(), Some(HintField.Tag), "", 10).values, Nil))
        assertEquals(hints.read(owner, ExpressionHintTarget.ActivityJobs(ActivityJobScope.All, None), Some(HintField.Project), "", 10).values, Nil)
      })),
      classOf[ActivityIndex] -> List(
        sig("summary", classOf[UserInfo], classOf[ActivityQuery]) -> (() => assertEquals(activity.summary(user(owner), collectorList).collectors, Nil)),
        sig("jobs", stringType, classOf[ActivityJobsQuery]) -> (() => assertEquals(activity.jobs(owner, jobList).total, 0L)),
        sig("claimOrderSummary", classOf[UserInfo]) -> (() => assertEquals(activity.claimOrderSummary(user(owner)).queue.fresh.claimable, 0L)),
        sig("claimOrderJobs", stringType, classOf[ActivityClaimOrderJobsQuery]) -> (() => assertEquals(activity.claimOrderJobs(owner, ActivityClaimOrderJobsQuery(jobList, None)).jobs, Nil))),
      classOf[JobClaims] -> List(
        sig("claim", classOf[Set[?]], classOf[ClaimScope], intType, classOf[LargeJobs]) -> (() => assertEquals(storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), 300, LargeJobs.Skipped), None)),
        sig("claimInLane", classOf[Set[?]], classOf[ClaimScope], intType, classOf[ClaimLane]) -> (() => assertEquals(storage.claimInLane(storage.knownProfiles, ClaimScope.AllOwners, 300, ClaimLane.of(0, 1, 1)), ClaimOutcome.Idle))),
      classOf[ArchiveLifecycle] -> List(
        sig("start", classOf[ArchiveDeclaration], classOf[Function1[?, ?]]) -> (() => storage.start(declared(), _ => ())),
        sig("reseedClaimOrder") -> (() => assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(0, 0)))),
      classOf[ClaimedMessages] -> List(sig("reader", classOf[MessageFetch]) -> (() => fails("stale-claim")(running.messages.decoded))),
      classOf[PrefixClaims] -> List(
        sig("offerPrefix", claimType, intType, intType) -> (() => fails("stale-claim")(storage.offerPrefix(running, 0, 1))),
        sig("claimPrefix", classOf[Set[?]], intType) -> (() => assertEquals(storage.claimPrefix(storage.knownProfiles, 300), None)),
        sig("authorizePrefix", classOf[PrefixLease]) -> (() => fails("stale-claim")(storage.authorizePrefix(ticket))),
        sig("renewPrefix", classOf[PrefixLease], intType) -> (() => assert(!storage.renewPrefix(ticket, 300))),
        sig("prefixCheckpoint", classOf[PrefixLease], checkpointKeyType) -> (() => fails("stale-claim")(storage.prefixCheckpoint(ticket, key))),
        sig("savePrefix", classOf[PrefixLease], checkpointKeyType, classOf[Json]) -> (() => fails("stale-claim")(storage.savePrefix(ticket, key.copy(stage = IndexingStage.Embedding), Json.Null))),
        sig("finishPrefix", classOf[PrefixLease], classOf[Boolean], intType) -> (() => assert(!storage.finishPrefix(ticket, true, 0)))),
      classOf[SessionArchive] -> List(
        sig("ingest", stringType, classOf[IngestRequest]) -> (() => fails("gone")(storage.ingest(owner, again(request, 2)))),
        sig("session", stringType, uuidType) -> (() => fails("not-found")(storage.session(owner, id))),
        sig("indexingProgress", stringType) -> (() => List(owner, reader).foreach(who => assertEquals(storage.indexingProgress(who), None))),
        sig("defer", claimType, intType) -> (() => assert(!storage.defer(running, 1))),
        sig("handoff", claimType, classOf[IndexLane]) -> (() => assert(!storage.handoff(running, IndexLane.Embedding))),
        sig("renew", claimType, intType) -> (() => assert(!storage.renew(running, 300))),
        sig("authorizeModelDispatch", claimType) -> (() => fails("stale-claim")(storage.authorizeModelDispatch(running))),
        sig("progress", claimType, intType, intType) -> (() => assert(!storage.progress(running, 0, 1))),
        sig("publishProblems", claimType, classOf[ProblemRows]) -> (() => assert(!storage.publishProblems(running, rows))),
        sig("publicationParent", claimType) -> (() => assertEquals(storage.publicationParent(running), None)),
        sig("retire", claimType) -> (() => storage.retire(running)),
        sig("fail", claimType, stringType) -> (() => storage.fail(running, "model-timeout")),
        sig("fail", claimType, stringType, classOf[IndexingStage]) -> (() => storage.fail(running, "model-timeout", annotation)),
        sig("holdTransient", claimType, optionType, classOf[Deadline]) -> (() => assertEquals(storage.holdTransient(running, None, 10.seconds.fromNow), TransientOutcome.Ended)),
        sig("holdProvider", claimType, classOf[ProviderFailure], classOf[Deadline]) -> (() => assertEquals(storage.holdProvider(running, provider, 10.seconds.fromNow), ProviderOutcome.Ended))),
      classOf[IndexCheckpoints] -> List(
        sig("reserveAnnotation", claimType, checkpointKeyType) -> (() => fails("stale-claim")(storage.reserveAnnotation(running, key))),
        sig("reserveAnnotation", claimType, checkpointKeyType, classOf[Boolean]) -> (() => fails("stale-claim")(storage.reserveAnnotation(running, key, true))),
        sig("rejectAnnotation", claimType, checkpointKeyType, intType, stringType) -> (() => fails("stale-claim")(storage.rejectAnnotation(running, key, 1, "shape"))),
        sig("rejectAnnotation", claimType, checkpointKeyType, intType, stringType, classOf[Boolean]) -> (() => fails("stale-claim")(storage.rejectAnnotation(running, key, 1, "shape", true))),
        sig("loadPartial", claimType, checkpointKeyType) -> (() => fails("stale-claim")(storage.loadPartial(running, key))),
        sig("discardPartial", claimType, checkpointKeyType) -> (() => fails("stale-claim")(storage.discardPartial(running, key))),
        sig("continueAnnotation", claimType, checkpointKeyType, intType, classOf[AnnotationPartial]) -> (() => fails("stale-claim")(storage.continueAnnotation(running, key, 1, partial))),
        sig("acceptAnnotation", claimType, checkpointKeyType, intType, intType, classOf[Json]) -> (() => fails("stale-claim")(storage.acceptAnnotation(running, key, 1, 0, stage))),
        sig("checkpoint", claimType, checkpointKeyType) -> (() => fails("stale-claim")(storage.checkpoint(running, key))),
        sig("checkpoint", claimType, checkpointKeyType, classOf[Json]) -> (() => fails("stale-claim")(storage.checkpoint(running, key, stage))),
        sig("windowWork", claimType, checkpointKeyType) -> (() => fails("stale-claim")(storage.windowWork(running, key))),
        sig("windowDecision", claimType, checkpointKeyType, classOf[Boolean]) -> (() => fails("stale-claim")(storage.windowDecision(running, key, published = true))),
        sig("publishedContent", claimType) -> (() => fails("stale-claim")(storage.publishedContent(running))),
        sig("discardCheckpoints", claimType, classOf[IndexingStage], intType) -> (() => fails("stale-claim")(storage.discardCheckpoints(running, annotation, 0)))),
      // Probe the old deployment before the empty switch makes its profile non-executable for this owner.
      classOf[OwnerMutations] -> List(
        sig("retryFailedPlan", stringType) -> (() => assertEquals(storage.mutations.retryFailedPlan(owner).counts, noFailed)),
        sig("massRetryPlan", stringType, classOf[Function1[?, ?]]) -> (() => assertEquals(storage.mutations.massRetryPlan(owner)(judged).counts, noMass)),
        sig("reindexPlan", stringType, classOf[Function1[?, ?]]) -> (() => assertEquals(storage.mutations.reindexPlan(owner)(judged).heads, 0L)),
        sig("profileSwitchPlan", stringType, classOf[Function1[?, ?]]) -> (() =>
          assertEquals(deployed.mutations.profileSwitchPlan(owner)(judged).targetProfile, next.profile)),
        sig("reindexStatus", stringType, uuidType, classOf[Function1[?, ?]]) -> (() =>
          fails("not-found")(storage.mutations.reindexStatus(owner, joinedRequest)(judged)))),
      classOf[OwnerUnit] -> List(
        sig("retryJob", uuidType) -> (() => fails("not-found")(storage.mutations.mutate(owner)(_.retryJob(running.jobId)))),
        sig("retryFailed", uuidType, stringType, stringType, classOf[Boolean]) -> (() => {
          val plan = storage.mutations.retryFailedPlan(owner)
          assertEquals(storage.mutations.mutate(owner)(_.retryFailed(UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)).retried, 0L)
        }),
        sig("massRetry", uuidType, stringType, stringType, classOf[Boolean]) -> (() => {
          val plan = storage.mutations.massRetryPlan(owner)(judged)
          val result = storage.mutations.mutate(owner)(_.massRetry(UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true))
          assertEquals(result.counts, noMass)
          fails("not-found")(storage.mutations.reindexStatus(owner, result.requestId)(judged))
        }),
        sig("reindex", uuidType, stringType, stringType, classOf[Boolean]) -> (() => {
          val plan = storage.mutations.reindexPlan(owner)(judged)
          assertEquals(storage.mutations.mutate(owner)(_.reindex(joinedRequest, plan.targetProfile, plan.selectionHash, true)).heads, 0L)
        }),
        sig("profileSwitch", classOf[OwnerProfileSwitch.Apply]) -> (() => {
          val plan = deployed.mutations.profileSwitchPlan(owner)(judged)
          deployed.mutations.mutate(owner)(_.profileSwitch(OwnerProfileSwitch.Apply(UUID.randomUUID(), plan.targetProfile, plan.selectionHash)))
          assertEquals(target.profile, next.profile)
        }),
        sig("purge", uuidType) -> (() => assert(purge(storage, id)))),
      classOf[OwnerReindex] -> List(
        sig("preview", stringType) -> (() => assertEquals(deployed.reindex.preview(owner).heads, 0L)),
        sig("apply", stringType, uuidType, stringType, stringType, classOf[Boolean]) -> (() => {
          val plan = deployed.reindex.preview(owner)
          assertEquals(deployed.reindex(owner, directRequest, plan.targetProfile, plan.selectionHash, true).queued, 0L)
        }),
        sig("status", stringType, uuidType) -> (() => {
          assertEquals(deployed.reindex.status(owner, directRequest).total, 0L)
          assertEquals(storage.mutations.reindexStatus(owner, joinedRequest)(judged).total, 0L)
        }),
        sig("completed", stringType) -> (() => assert(deployed.reindex.completed(owner)))))
    val excluded = Map[Class[?], Set[Signature]](
      // Convenience overloads delegate to the inventoried members above.
      classOf[SessionReads] -> Set(sig("readSession", stringType, uuidType, optionType), sig("messages", stringType, uuidType, intType, intType, optionType),
        sig("pageChunks", stringType, uuidType, intType, intType, optionType), sig("statuses", stringType, intType, intType)),
      classOf[MessageSearchReader] -> Set(sig("searchSessionMessages", stringType, uuidType, classOf[ContentView], stringType, optionType, intType)),
      classOf[ContextReader] -> Set(sig("readMessageContext", stringType, uuidType, classOf[ContentView], classOf[Span], intType, intType)),
      classOf[SearchIndex] -> Set(sig("search", stringType, classOf[SearchQuery], optionType, classOf[ReadBudget]), sig("search", stringType, classOf[SearchQuery], optionType),
        sig("facets", stringType, classOf[SearchFilter], classOf[ReadBudget]), sig("facets", stringType, classOf[SearchFilter]), sig("tags", stringType, classOf[TagSearchQuery])),
      classOf[JobClaims] -> Set(sig("claim", classOf[Set[?]], classOf[ClaimScope], intType)),
      // Not source reads/writes.
      classOf[SessionArchive] -> Set(sig("knownProfiles")),
      classOf[ClaimedMessages] -> Set(sig("count")), // A count on a previously obtained handle, not a store read.
      classOf[ArchiveLifecycle] -> Set(sig("activeImperativeAccounts"), sig("imperativeAccountsSealedByAnotherKey", stringType), sig("requireApproximateSearch")),
      classOf[OwnerMutations] -> Set(sig("mutate", stringType, classOf[Function1[?, ?]]), sig("groups", stringType), sig("receipt", stringType, uuidType)),
      classOf[OwnerUnit] -> Set(sig("receipted", uuidType, stringType, optionType, classOf[Function0[?]]), sig("attempt", classOf[Function0[?]], classOf[PartialFunction[?, ?]]),
        sig("memberships", stringType), sig("created", uuidType, stringType), sig("held", uuidType), sig("owns", uuidType), sig("members", uuidType), sig("invitations", uuidType),
        sig("invited", uuidType, uuidType, stringType), sig("invitation", uuidType), sig("accepted", uuidType, uuidType), sig("removed", uuidType, stringType), sig("deleted", uuidType)))
    inventory.foreach { (port, members) =>
      val declared = port.getDeclaredMethods.iterator.filter(method => Modifier.isPublic(method.getModifiers) && !Modifier.isStatic(method.getModifiers) && !method.isSynthetic)
        .map(method => Signature(method.getName, method.getParameterTypes.toList)).toSet
      val exemptions = excluded.getOrElse(port, Set.empty)
      assert(exemptions.subsetOf(declared), s"${port.getSimpleName}: stale exclusions ${exemptions -- declared}")
      assertEquals(members.map(_._1).toSet, declared -- exemptions, port.getSimpleName)
      members.foreach { (member, read) =>
        try { read(); () } catch { case error: Throwable => throw new AssertionError(s"${port.getSimpleName}.$member", error) }
      }
    }
    assertEquals(target, OwnerTarget(next.profile, previousTarget.epoch + 3L))
    val ownerWrites = Set(targetKey, ChronicleKinds.ReindexLatest.name -> ChronicleKinds.ReindexLatest.key(owner),
      ChronicleKinds.Reindex.name -> ChronicleKinds.Reindex.key(owner, joinedRequest), ChronicleKinds.Reindex.name -> ChronicleKinds.Reindex.key(owner, directRequest))
    // These are the only owner-wide effects; no source, job, member or dependent row can be changed.
    def sourceRows(rows: Map[(String, String), (String, Long)]) = rows.filterNot((key, _) => key._1 == ChronicleKinds.AccountFence.name || ownerWrites(key))
    assertEquals(sourceRows(state(fixture)), sourceRows(purged), "none of the stale writers committed a source change")
  }}

  test("reseed and status use the live relation while purges await erasure: only the exact-head request changes") { ClickHouseFixture { fixture =>
    val (engine, wire) = fixture.recorded()
    val storage = started(fixture, engine)
    val live = storage.ingest(owner, Fixtures.snapshot())
    def measured(work: => Unit): List[String] = {
      val before = wire.requests.size
      work
      wire.requests.drop(before).map(ClickHouseFixture.text)
    }
    def listing(): List[String] = measured {
      val result = storage.statuses(owner, 0, 1, budget)
      assertEquals((result.total, result.jobs.map(_.id)), (1, List(live.jobId)))
    }
    def reseed(sources: Set[UUID]): List[String] = {
      val before = wire.requests.size
      assertEquals(storage.reseedClaimOrder(), ClaimOrderReseed(1, 0))
      val sent = wire.requests.drop(before)
      val (heads, remaining) = sent.partition(QueueGuardTrace.heads)
      assertEquals(heads.size, 1)
      assertEquals(QueueGuardTrace.sourcePrefixes(heads.head).toSet, sources.map(ChronicleKinds.SrcBy.key(owner, _)))
      remaining.map(ClickHouseFixture.text)
    }
    val (beforePage, beforeSeed) = (listing(), reseed(Set(live.sessionId)))
    val pending = Vector.fill(24)(storage.ingest(owner, Fixtures.snapshot()))
    pending.foreach(done => assert(purge(storage, done.sessionId)))
    assertEquals(listing(), beforePage)
    assertEquals(reseed(pending.map(_.sessionId).toSet + live.sessionId), beforeSeed)
    assertEquals(take(storage).map(_.jobId), Some(live.jobId))
  }}

  List(false, true).foreach { waiting =>
    test(s"${if (waiting) "waiting lane" else "source order"} probes past purged due jobs before its limit") { ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val ordered = Vector.fill(ClaimRule.maxProbes + 1)(storage.ingest(owner, Fixtures.snapshot())).sortBy(_.sessionId)(using ClaimRule.sourceOrder)
      val (purged, live) = (ordered.init, ordered.last)
      // An equal, due waiting time makes the waiting lane break ties by the same source order. No timing assumption.
      storage.writing { view =>
        ordered.foreach { receipt =>
          val key = ChronicleKinds.Job.key(receipt.jobId)
          val job = JobRows.value(ChronicleKinds.Job, view.get(ChronicleKinds.Job.name, key).get.body)
          JobRows.put(view, job.copy(waitingSince = Some(JobWait.fromMillis(view.stamp))))
        }
      }
      purged.foreach(receipt => assert(purge(storage, receipt.sessionId)))
      val before = state(fixture)
      assert(purged.forall(receipt => before.contains(ChronicleKinds.JobQ.name -> ChronicleKinds.JobQ.key(receipt.jobId))))
      val taken = if (!waiting) take(storage) else storage.claimInLane(storage.knownProfiles, ClaimScope.Owner(owner), 300, ClaimLane.of(2, 1, 1)) match {
        case ClaimOutcome.Claimed(claim) => Some(claim)
        case _ => None
      }
      assertEquals(taken.map(_.jobId), Some(live.jobId))
    }}
  }

  test("the purge winning before ingest's record leaves the staged revision unnamed") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val request = Fixtures.snapshot()
    val receipt = storage.ingest(owner, request)
    val next = again(request, 1)
    var after = Option.empty[Map[(String, String), (String, Long)]]
    fails("gone")(storage.ingest(owner, next, next, _ => {
      assert(purge(storage, receipt.sessionId))
      after = Some(state(fixture))
    }))
    assertEquals(Some(state(fixture)), after)
    fails("gone")(storage.ingest(owner, next))
  }}

  test("a purge commits after a competing claim, renewal, checkpoint or publication has opened its write snapshot") { ClickHouseFixture { fixture =>
    val winner = started(fixture)
    val gate = new UnitGate
    val worker = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    List(Units.Claim, Units.Renew, Units.Checkpoint, Units.PublishPassages, Units.PublishSwitch).foreach { op =>
      val receipt = winner.ingest(owner, Fixtures.snapshot())
      val claim = if (op == Units.Claim) None else take(worker)
      var cut = false
      var after = Option.empty[Map[(String, String), (String, Long)]]
      gate.inside = name => if (name == op) {
        assert(!cut, s"$op entered twice")
        cut = true
        assert(purge(winner, receipt.sessionId))
        after = Some(state(fixture))
      }
      def action(): Any = op match {
        case Units.Claim => take(worker)
        case Units.Renew => worker.renew(claim.get, 300)
        case Units.Checkpoint => worker.checkpoint(claim.get, work(claim.get), Json.obj())
        case Units.PublishPassages | Units.PublishSwitch => worker.publishProblems(claim.get, ProblemsPublication.rows(TestPublications.from(claim.get, Nil)))
      }
      assertEquals(failure(action())._1, Some(StorageFailureClass.ConflictWithWriter), op)
      assert(cut, op)
      assertEquals(Some(state(fixture)), after, op)
      gate.inside = _ => ()
      assertEquals(take(worker), None)
      claim.foreach(taken => assert(!worker.renew(taken, 300)))
    }
  }}

  test("a purge also hides the stored answer to an already-recorded hold") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val transient = storage.ingest(owner, Fixtures.snapshot())
    val t = take(storage).get
    assert(storage.holdTransient(t, None, 10.seconds.fromNow).isInstanceOf[TransientOutcome.Held])
    assert(purge(storage, transient.sessionId))
    assertEquals(storage.holdTransient(t, None, 10.seconds.fromNow), TransientOutcome.Ended)
    val backedOff = storage.ingest(owner, Fixtures.snapshot())
    val p = take(storage).get
    assert(storage.holdProvider(p, provider, 10.seconds.fromNow).isInstanceOf[ProviderOutcome.Held])
    assert(purge(storage, backedOff.sessionId))
    assertEquals(storage.holdProvider(p, provider, 10.seconds.fromNow), ProviderOutcome.Ended)
  }}

  test("a bounded erasure interrupted between units resumes without the caller's state") { ClickHouseFixture { fixture =>
    val steady = started(fixture)
    val gate = new UnitGate
    val interrupted = fixture.storage(fixture.engine(), config, fixture.limits.copy(maintenanceRows = 1), gate)
    val request = revision(Fixtures.snapshot().source, 0, List("m0" -> "copper bridge"))
    val first = steady.ingest(owner, request)
    val claim = take(steady).get
    steady.checkpoint(claim, work(claim), Json.obj())
    val published = publish(store(steady), claim).generationId.get
    val next = steady.ingest(owner, again(request, 1))
    val staged = take(interrupted).get
    val stoppedPublication = new IllegalStateException("stop before the staged generation switches")
    gate.inside = name => if (name == Units.PublishSwitch) throw stoppedPublication
    assertEquals(intercept[IllegalStateException](interrupted.publishProblems(staged, ProblemsPublication.rows(TestPublications.from(staged, Nil)))), stoppedPublication)
    val stagedId = steady.reading(view => SGenRow.value(view.get(ChronicleKinds.SGen.name, SGenRow.key(staged.jobId, staged.runId)).get).generation)
    val live = steady.ingest(owner, Fixtures.snapshot())
    val stagedPieces = count(fixture, ChronicleTables.Pieces.name)
    assert(purge(steady, first.sessionId))
    val mark = slots(fixture)
    assertEquals(block(fixture, mark).keySet, Set(ChronicleKinds.Src, ChronicleKinds.SrcBy, ChronicleKinds.Tombstone,
      ChronicleKinds.PurgeQ, ChronicleKinds.Epoch, ChronicleKinds.AccountFence).map(_.name))
    val epochs = (steady.security(), steady.indexing())
    steady.maintenance.sweepStaged.unsafeRunSync()
    steady.maintenance.retire.unsafeRunSync()
    assertEquals(slots(fixture), mark, "the other maintenance steps leave purged rows to deletePurged")
    val stopped = new IllegalStateException("stop after one erasure unit")
    gate.inside = name => if (name == Units.DeletePurged && slots(fixture) > mark) throw stopped
    assertEquals(intercept[IllegalStateException](interrupted.maintenance.deletePurged.unsafeRunSync()), stopped)
    assertEquals(slots(fixture), mark + 1)
    assertEquals(steady.statuses(owner, 0, 10, budget).jobs.map(_.id), List(live.jobId))
    val resume = fixture.storage(fixture.engine(), config, fixture.limits.copy(maintenanceRows = 1))
    resume.maintenance.deletePurged.unsafeRunSync()
    val left = state(fixture)
    val ids = List(first.sessionId, first.jobId, next.jobId, published, stagedId).map(_.toString)
    val durable = Set(ChronicleKinds.Receipt.name, ChronicleKinds.Source.name, ChronicleKinds.Tombstone.name)
    val unerased = left.collect { case ((kind, key), (body, _)) if !durable(kind) && ids.exists(id => key.contains(id) || body.contains(id)) => kind -> key }
    assertEquals(unerased.toList, Nil)
    assertEquals(count(fixture, ChronicleTables.Pieces.name), stagedPieces, "no physical collection pass has run")
    assertEquals((resume.security(), resume.indexing()), epochs)
    val done = slots(fixture)
    resume.maintenance.deletePurged.unsafeRunSync()
    assertEquals(slots(fixture), done)
    assertEquals(resume.ingest(owner, request), first)
    assertEquals(take(resume).map(_.jobId), Some(live.jobId))
  }}

  test("purge folds a completed and a pending owner member before erasing witnesses, across reopening") { ClickHouseFixture { fixture =>
    import ChronicleKinds.*
    val steady = started(fixture)
    val ingested = steady.ingest(owner, Fixtures.snapshot())
    def publishTagged(): Unit = {
      val claim = take(steady).get
      assert(steady.publishProblems(claim, ProblemPublicationFixtures.oneProblem(claim)))
    }
    publishTagged()
    val pin = steady.session(owner, ingested.sessionId).view
    val judged: AccountReading => Unit = _ => ()
    def rebuild(): UUID = {
      val plan = steady.mutations.reindexPlan(owner)(judged)
      val id = UUID.randomUUID()
      steady.mutations.mutate(owner)(_.reindex(id, plan.targetProfile, plan.selectionHash, true))
      id
    }
    val complete = rebuild()
    publishTagged()
    fails("indexed-view-retired")(steady.pageChunks(owner, ingested.sessionId, 0, 10, Some(pin)))
    val pending = rebuild()
    def status(storage: ClickHouseStorage) = List(complete, pending).map(id => storage.mutations.reindexStatus(owner, id)(judged))
    assertEquals(status(steady).map(s => (s.total, s.complete, s.superseded, s.pending)), List((1L, 1L, 0L, 0L), (1L, 0L, 0L, 1L)))
    assert(purge(steady, ingested.sessionId))
    fails("not-found")(steady.pageChunks(owner, ingested.sessionId, 0, 10, Some(pin)))
    val hidden = status(steady)
    assertEquals(hidden.map(s => (s.total, s.complete, s.superseded, s.pending)), List((1L, 1L, 0L, 0L), (1L, 0L, 1L, 0L)))
    val marked = slots(fixture)
    val roots = state(fixture).filter((key, _) => key._1 == Gen.name && key._2.startsWith(Gen.prefix(ingested.sessionId)))
    assert(roots.nonEmpty)
    val gate = new UnitGate
    val erasing = fixture.storage(fixture.engine(), config, fixture.limits, gate)
    val stopped = new IllegalStateException("stop after the first cohort fold")
    gate.inside = name => if (name == Units.DeletePurged && slots(fixture) > marked) throw stopped
    assertEquals(intercept[IllegalStateException](erasing.maintenance.deletePurged.unsafeRunSync()), stopped)
    assertEquals(status(steady), hidden)
    assertEquals(state(fixture).filter((key, _) => roots.contains(key)), roots)
    assertEquals(steady.reading(CohortRows.bySource(_, owner, ingested.sessionId).size), 1)
    val resumed = fixture.storage(fixture.engine(), config)
    resumed.maintenance.deletePurged.unsafeRunSync()
    assertEquals(status(resumed), hidden)
    assertEquals(resumed.reading(CohortRows.bySource(_, owner, ingested.sessionId).size), 0)
    assert(state(fixture).keysIterator.forall(key => !roots.contains(key)))
    assert(!state(fixture).contains(PurgeQ.name -> PurgeQ.key(ingested.sessionId)))
    val done = slots(fixture)
    resumed.maintenance.deletePurged.unsafeRunSync()
    assertEquals(slots(fixture), done)
  }}

  test("purge erasure resumes after a revision batch bounded by a 24 KiB engine answer") { ClickHouseFixture { fixture =>
    import ChronicleKinds.*
    val steady = started(fixture)
    val initial = state(fixture).keySet
    val request = Fixtures.snapshot()
    val first = steady.ingest(owner, request)
    val batch = 500
    val original = revisionOf(steady, first.sessionId, 1)
    val current = source(steady, first.sessionId)
    // Populate history without creating 500 unrelated job cursors; only the revision answer needs to be large.
    steady.writing { view =>
      (2 to batch).foreach(number => view.put(RevRow.row(original.copy(revision = number, binding = UUID.randomUUID()))))
      view.put(SrcRow.row(current.copy(head = batch)))
    }
    steady.ingest(owner, again(request, batch))
    val answerBytes = 24L * 1024
    def narrow() = fixture.configured(_.copy(maxAnswerBytes = answerBytes))
    val (engine, limits) = narrow()
    val gate = new UnitGate
    val storage = fixture.storage(engine, config, limits, gate)
    assert(purge(storage, first.sessionId))
    def revisions: Int = state(fixture).keysIterator.count((kind, key) => kind == Rev.name && key.startsWith(Rev.prefix(first.sessionId)))
    assertEquals(revisions, batch + 1)
    val stopped = new IllegalStateException("stop after a partial revision batch")
    gate.inside = name => if (name == Units.DeletePurged && revisions < batch) throw stopped
    val interrupted = intercept[Exception](storage.maintenance.deletePurged.unsafeRunSync())
    val remaining = revisions
    assertEquals(interrupted, stopped, s"$remaining revisions remain after the failed step")
    assert(remaining > 0 && remaining < batch, s"the bounded revision batch left $remaining revisions")
    assert(state(fixture).contains(PurgeQ.name -> PurgeQ.key(first.sessionId)))

    val (resuming, sameLimits) = narrow()
    val next = fixture.storage(resuming, config, sameLimits)
    next.maintenance.deletePurged.unsafeRunSync()
    val retained = Set(Receipt.name, Source.name, Tombstone.name, AccountFence.name)
    assertEquals((state(fixture).keySet -- initial).filterNot((kind, _) => retained(kind)), Set.empty[(String, String)])
    assertEquals(next.ingest(owner, request), first)
  }}

  test("purge erasure reports an individually oversized escaped key instead of treating it as absent") { ClickHouseFixture { fixture =>
    import ChronicleKinds.*
    val steady = started(fixture)
    val first = steady.ingest(owner, Fixtures.snapshot())
    val answerBytes = 4096L
    val escaped = "\"" * (answerBytes.toInt / 2 + 1)
    val longKey = JobKey.key(first.sessionId, first.revision + 1, escaped)
    assert(longKey.length < answerBytes)
    steady.writing(_.put(ponygirls.clickhouse.Row(JobKey.name, longKey, first.jobId.toString, ponygirls.clickhouse.Columns.empty)))
    assert(purge(steady, first.sessionId))
    val (engine, limits) = fixture.configured(_.copy(maxAnswerBytes = answerBytes))
    val narrow = fixture.storage(engine, config, limits)
    assertEquals(failure(narrow.maintenance.deletePurged.unsafeRunSync()), (Some(StorageFailureClass.Fault), Some("purge-answer")))
    val pending = state(fixture)
    assertEquals(pending.keySet.filter((kind, key) => kind == JobKey.name && key.startsWith(JobKey.prefix(first.sessionId))), Set(JobKey.name -> longKey))
    val marker = PurgeQ.name -> PurgeQ.key(first.sessionId)
    assert(pending.contains(marker))
    steady.maintenance.deletePurged.unsafeRunSync()
    assert(!state(fixture).keySet.exists(key => key == marker || key == (JobKey.name -> longKey)))
  }}

  List(false, true).foreach { bytesBound =>
    test(s"erasure resumes after a revision batch bounded by the engine's ${if (bytesBound) "bytes" else "rows"}") { ClickHouseFixture { fixture =>
      val unitRows = if (bytesBound) 128 else 64
      val rev = ChronicleKinds.Rev
      val revisionDeleteBytes = 512L + rev.name.length + RevRow.key(new UUID(0L, 0L), 1).length
      // Forty deletes alone fit but adding the header would overflow the byte-bound case by one byte.
      val unitBytes = if (bytesBound) 512L + 40 * revisionDeleteBytes - 1 else ponygirls.clickhouse.UnitLimits.MaxBytes
      def narrow() = fixture.configured(engine => engine.copy(units = engine.units.copy(rows = unitRows, bytes = unitBytes)))
      val (engine, limits) = narrow()
      val stopped = new IllegalStateException("stop after a partial revision batch")
      val gate = new UnitGate
      val storage = fixture.storage(engine, config, limits, gate)
      storage.start(declared(), _ => ())
      val request = Fixtures.snapshot()
      val first = storage.ingest(owner, request)
      (1 to 65).foreach(head => storage.ingest(owner, again(request, head)))
      assert(purge(storage, first.sessionId))
      def revisions: Int = state(fixture).keysIterator.count((kind, key) => kind == rev.name && key.startsWith(rev.prefix(first.sessionId)))
      val before = revisions
      val mark = slots(fixture)
      if (bytesBound) assert(512L + (before - 1) * revisionDeleteBytes > unitBytes)
      else assert(before - 1 > unitRows - 1, "even after erasing revision one, more revisions remain than fit in a block")
      gate.inside = name => if (name == Units.DeletePurged && revisions < before - 1) throw stopped
      assertEquals(intercept[IllegalStateException](storage.maintenance.deletePurged.unsafeRunSync()), stopped)
      assert(revisions > 0, "the first bounded revision batch left work")
      val (resuming, sameLimits) = narrow()
      val next = fixture.storage(resuming, config, sameLimits)
      next.maintenance.deletePurged.unsafeRunSync()
      assertEquals(revisions, 0)
      val current = state(fixture)
      assert(!current.contains(ChronicleKinds.PurgeQ.name -> ChronicleKinds.PurgeQ.key(first.sessionId)))
      assert(!current.keysIterator.exists((kind, key) => kind == ChronicleKinds.JobSrc.name && key.startsWith(ChronicleKinds.JobSrc.prefix(first.sessionId))))
      assertEquals(next.statuses(owner, 0, 10, budget), StatusResult(Nil, 0))
      assertEquals(next.ingest(owner, request), first)
      val done = slots(fixture)
      val blocks = fixture.db.rows(s"SELECT count() AS changes, sum(512 + length(kind) + length(key)) AS bytes FROM control WHERE seq > $mark AND kind != 'commit' GROUP BY seq")
      assert(blocks.forall(row => row.whole("changes") + 1 <= unitRows && row.whole("bytes") + 512 <= unitBytes))
      next.maintenance.deletePurged.unsafeRunSync()
      assertEquals(slots(fixture), done)
    }}
  }
}
