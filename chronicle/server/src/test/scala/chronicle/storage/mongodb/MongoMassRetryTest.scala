package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, Query, Stored}

/** The owner's mass retry on the MongoDB storage (`OwnerRetry.massPlan`, `OwnerRetry.mass`, the cohort's documents of
  * `Rebuilds`), beside the contract cases that this storage's legs run (`OwnerMutationsMongoTest`,
  * `ClaimRuleMongoTest`, `MongoRebuildRetirementTest`): what those cannot show here. The contract's case of the
  * order of the apply's refusals needs a second embedding space, which this storage does not have, and the cases of
  * what a worker does of a renewed job have a leg in memory and on PostgreSQL alone. So this suite holds, on this
  * storage: the order of the refusals as far as one space shows it; the hash as the contract states its formula;
  * the form of the cohort's documents beside a rebuild's; that a renewed run takes no other run's work and reads no
  * publication, at target epoch 0 and above, and that no other run is treated so; that a later revision's ordinary
  * publication fulfils a waiting member's retirement; and the purge of a source with members of two requests. */
final class MongoMassRetryTest extends MongoCheckpointCases {
  private val unmatched = UnmatchedDecision.code
  private def take(storage: MongoStorage, owner: String = "a"): Claim =
    storage.claim(storage.knownProfiles, ClaimScope.Owner(owner), lease).getOrElse(fail(s"the owner $owner has no job to claim"))
  private def stored(storage: MongoStorage, job: UUID): StoredJob = storage.reading(JobDocs.get(_, job)).getOrElse(fail(s"no job $job"))
  /** The job as a failure of `code` that its attempt recorded at the annotation stage: Failed, without a lease. */
  private def failing(storage: MongoStorage, job: UUID, code: String): StoredJob = storage.writing { unit =>
    val failed = JobDocs.get(unit, job).getOrElse(fail(s"no job $job")).copy(state = JobState.Failed, attempts = 1, until = None, error = Some(code), failureStage = Some(IndexingStage.Annotation))
    JobDocs.put(unit, failed)
    failed
  }
  private def plan(storage: MongoStorage, owner: String = "a"): MassRetryPlan = storage.mutations.massRetryPlan(owner)(_ => ())
  private def apply(storage: MongoStorage, owner: String, request: UUID, profile: String, hash: String, confirm: Boolean): MassRetryResult =
    storage.mutations.mutate(owner)(_.massRetry(request, profile, hash, confirm))
  /** The owner's mass retry as its plan names it now, under a request id of its own. */
  private def massRetry(storage: MongoStorage, owner: String = "a"): MassRetryResult = {
    val made = plan(storage, owner)
    apply(storage, owner, UUID.randomUUID(), made.targetProfile, made.selectionHash, true)
  }
  /** A session of one message, whose publication [[publish]] makes. */
  private def session: IngestRequest = ProblemPublicationFixtures.request(List("synthetic text"))
  /** The claim's publication as a root of one piece in one passage, with the cut by which a later publication of the
    * session can continue it: a claim that may continue it has a publication parent. */
  private def publish(storage: MongoStorage, claim: Claim): Unit = {
    val outline = Outline.root(claim.sessionId, pieces = 1, perPassage = 1, perWindow = 1, "synthetic")
    assert(storage.publishProblems(claim, new OutlinedRows(outline, claim.runId, config.embedding.dimensions, config.indexing.metadataHorizonWindows, None, None)), s"the job ${claim.jobId} publishes")
  }
  /** What a reader is answered by the exact pin of `view`: that it holds chunks, or the code of the refusal. */
  private def pin(storage: MongoStorage, owner: String, session: UUID, view: ContentView): Either[String, Boolean] =
    scala.util.Try(storage.pageChunks(owner, session, 0, 100, Some(view))).fold({ case error: DomainError => Left(error.code); case other => throw other }, read => Right(read.chunks.nonEmpty))
  private val (reads, retired): (Either[String, Boolean], Either[String, Boolean]) = (Right(true), Left("indexed-view-retired"))
  private def view(storage: MongoStorage, owner: String, session: UUID): ContentView = storage.session(owner, session).view
  /** The status of a request with one member, which is in `state`. */
  private def oneMember(request: UUID, state: String): ReindexStatusResult = {
    def count(of: String): Long = if (state == of) 1L else 0L
    ReindexStatusResult(request, profile, 1L, count("complete"), count("superseded"), count("failed"), count("pending"))
  }
  private def status(storage: MongoStorage, owner: String, request: UUID): ReindexStatusResult = storage.reindex.status(owner, request)
  private def targetEpoch(storage: MongoStorage, owner: String, epoch: Long): Unit = storage.writing { unit =>
    Targets.put(unit, owner, Targets.get(unit, owner).getOrElse(fail(s"no target of $owner")).copy(epoch = epoch))
  }
  /** The owner's indexing preference as a choice of the owner's left it: on or off, in the indexing epoch `epoch`. */
  private def indexing(storage: MongoStorage, owner: String, allowed: Boolean, epoch: Long): Unit = storage.writing { unit =>
    val preferences = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, config.indexingPolicy)
    unit.in(preferences.collection).put(Doc("_id" -> Doc.text(preferences.prefix + preferences.key(owner)), "choice" -> Doc.flag(allowed),
      "override" -> Doc.optional(Option.empty[Boolean])(Doc.flag), "epoch" -> Doc.long(epoch)))
  }
  private def cohorts(fixture: MongoFixture): (Vector[BsonDocument], Vector[BsonDocument]) = (rows(fixture, Rebuilds.requests), rows(fixture, Rebuilds.members))

  test("MR.R12 (A4.4), the refusals of a mass retry's apply below the credential in the port's order, as far as a store with one embedding space shows it: a disabled owner with a request that is not valid is refused unauthorized; an enabled owner with a request that is not valid and its indexing off is refused invalid; a valid request with the indexing off is refused forbidden; and only then a plan that is no longer the selection, conflict; the plan is refused for the first and the third; no refusal writes a job or begins a cohort") { MongoFixture { fixture =>
    val storage = started(fixture)
    val job = failing(storage, storage.ingest("a", Fixtures.snapshot()).jobId, unmatched)
    val made = plan(storage)
    val request = UUID.randomUUID()
    def applied(profile: String, hash: String, confirm: Boolean): DomainError = refusal(apply(storage, "a", request, profile, hash, confirm))
    def nothingWritten(clue: String): Unit = assertEquals((stored(storage, job.id), cohorts(fixture), code(status(storage, "a", request))), (job, (Vector.empty, Vector.empty), "not-found"), clue)
    val (ownerDisabled, indexingOff) = (DomainError("unauthorized", "owner disabled"), DomainError("forbidden", "indexing is disabled for this account"))
    val notConfirmed = DomainError("invalid", "valid retry hash and explicit confirmation required")
    // Every cause that this storage can hold at once: the owner disabled, its indexing off, and a request that is not valid.
    indexing(storage, "a", allowed = false, 1L)
    storage.writing(Users.enable(_, "a", false))
    assertEquals((applied("", "no hash", false), refusal(plan(storage))), (ownerDisabled, ownerDisabled))
    storage.writing(Users.enable(_, "a", true))
    assertEquals(List(applied("", made.selectionHash, true), applied("nul\u0000", made.selectionHash, true)), List.fill(2)(DomainError("invalid", "invalid retry identifier")))
    assertEquals(List(applied(made.targetProfile, "no hash", true), applied(made.targetProfile, made.selectionHash, false)), List.fill(2)(notConfirmed))
    assertEquals((applied(made.targetProfile, made.selectionHash, true), refusal(plan(storage))), (indexingOff, indexingOff))
    nothingWritten("after the refusals before the comparison")
    // The plan from before: the owner's indexing epoch moved.
    indexing(storage, "a", allowed = true, 2L)
    assertEquals(applied(made.targetProfile, made.selectionHash, true), DomainError("conflict", "mass retry selection changed; preview again"))
    nothingWritten("after the stale plan")
    val current = plan(storage)
    assertEquals(apply(storage, "a", request, current.targetProfile, current.selectionHash, true), MassRetryResult(request, current.targetProfile, current.counts))
    assertEquals(status(storage, "a", request), oneMember(request, "pending"))
  }}

  test("MR.R11: the hash of a mass retry's plan is the contract's formula, the SHA-256 of the canonical JSON of the version text, the owner, its target profile, its target epoch and its indexing epoch as numbers, and each selected job with its fence and whether it is renewed, the jobs in the order of their ids' canonical texts: for two jobs whose ids java.util.UUID orders the other way round, at target epoch 0 in indexing epoch 0 and above both") { MongoFixture { fixture =>
    val storage = started(fixture)
    // The first hex digit of the one id is below 8 and of the other from 8 on: as two signed longs the second is the smaller.
    val (low, high) = (UUID.fromString("7fffffff-ffff-4fff-8fff-ffffffffffff"), UUID.fromString("80000000-0000-4000-8000-000000000000"))
    assert(low.toString < high.toString && low.compareTo(high) > 0, "the two orders of the ids differ")
    def planted(id: UUID, fence: Long, failure: String): Unit = storage.writing { unit =>
      val (source, described) = (UUID.randomUUID(), Fixtures.snapshot())
      MongoPlanting.revision(unit, source, 1, described, None)
      MongoPlanting.source(unit, source, "a", 1, described, tombstone = false, None)
      JobDocs.put(unit, StoredJob(id, source, "a", 1, profile, JobState.Failed, fence, UUID.randomUUID(), 1, None, Some(failure), Some(IndexingStage.Annotation), 0, None, 0L, 0L,
        Some(unit.now), Some(false), 0, 0L))
    }
    planted(high, 3L, unmatched)
    planted(low, 5L, "model-http")
    def text(value: String): String = Json.fromString(value).noSpaces
    def formula(targetEpoch: Long, indexingEpoch: Long, jobs: List[(UUID, Long, Boolean)]): String = {
      val listed = jobs.map((id, fence, renewed) => s"[${text(id.toString)},$fence,$renewed]").mkString(",")
      val canonical = s"[${text("mass-retry-current-failed-v1")},${text("a")},${text(profile)},$targetEpoch,$indexingEpoch,[$listed]]"
      MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(UTF_8)).map(byte => f"${byte & 255}%02x").mkString
    }
    val selected = List((low, 5L, false), (high, 3L, true))
    val first = plan(storage)
    assertEquals((first.targetProfile, first.counts, first.selectionHash), (profile, MassRetryCounts(1L, 1L, 0L, 1L, RetryFailedCounts(2L, 0L, 0L, 0L, 0L, 0L, 0L)), formula(0L, 0L, selected)))
    targetEpoch(storage, "a", 7L)
    indexing(storage, "a", allowed = true, 4L)
    val moved = plan(storage)
    assertEquals(moved.selectionHash, formula(7L, 4L, selected), "the two epochs are elements of their own, as numbers")
    assertEquals(List(formula(0L, 0L, selected), formula(7L, 0L, selected), formula(0L, 4L, selected), formula(4L, 7L, selected), formula(7L, 4L, selected.reverse)).count(_ == moved.selectionHash), 0,
      "the formula has each epoch in its own place and the jobs in one order")
  }}

  test("MR.R3: the cohort of a mass retry is kept in the documents of a rebuild's cohort: its request and each of its members have the fields of a rebuild's, of the same types; the request holds the renewed jobs as its heads and the plan's hash, a member its job with the run that the apply gave it, at the owner's target profile and epoch as they stood, neither completed nor retired; a mass retry that renews no job writes neither") { MongoFixture { fixture =>
    val storage = started(fixture)
    val List(renewed, requeued) = List.fill(2)(storage.ingest("a", Fixtures.snapshot())): @unchecked
    // A rebuild first: its request, a member for each of the two heads, and the owner's target at epoch 1.
    val rebuilt = UUID.randomUUID()
    val rebuild = storage.reindex.preview("a")
    storage.reindex("a", rebuilt, rebuild.targetProfile, rebuild.selectionHash, true)
    val (rebuildRequests, rebuildMembers) = cohorts(fixture)
    assertEquals((rebuildRequests.size, rebuildMembers.size), (1, 2))
    // A mass retry of the owner b, which renews nothing, writes no document of a cohort.
    failing(storage, storage.ingest("b", Fixtures.snapshot()).jobId, "model-http")
    assertEquals(massRetry(storage, "b").counts.renewed, 0L)
    assertEquals(cohorts(fixture), (rebuildRequests, rebuildMembers))
    // The mass retry of the owner a: one job renewed, one re-queued.
    failing(storage, renewed.jobId, unmatched)
    failing(storage, requeued.jobId, "model-http")
    val made = plan(storage)
    val request = UUID.randomUUID()
    assertEquals(apply(storage, "a", request, made.targetProfile, made.selectionHash, true).counts, MassRetryCounts(1L, 1L, 0L, 1L, RetryFailedCounts(2L, 0L, 0L, 0L, 0L, 0L, 0L)))
    val (requests, members) = cohorts(fixture)
    val key = Rebuilds.requestKey("a", request)
    val (ofRequest, ofMember) = (requests.filterNot(rebuildRequests.contains), members.filterNot(rebuildMembers.contains))
    assertEquals((ofRequest.size, ofMember.size, requests.size, members.size), (1, 1, 2, 3), "one request and one member more, and the rebuild's as they were")
    def form(document: BsonDocument): Map[String, org.bson.BsonType] = { import scala.jdk.CollectionConverters.*; document.entrySet.asScala.map(entry => entry.getKey -> entry.getValue.getBsonType).toMap }
    assertEquals((form(ofRequest.head), form(ofMember.head)), (form(rebuildRequests.head), form(rebuildMembers.head)), "the fields and their types are a rebuild's")
    val (heldRequest, heldMember) = (Stored(Rebuilds.requests.name, ofRequest.head), Stored(Rebuilds.members.name, ofMember.head))
    assertEquals((heldRequest.id, heldRequest.text("owner"), heldRequest.text("request"), heldRequest.text("profile"), heldRequest.text("hash"), heldRequest.long("heads"), heldRequest.long("invalidated"),
      heldRequest.long("purgedComplete"), heldRequest.long("purgedSuperseded")), (key, "a", request.toString, profile, made.selectionHash, 1L, 0L, 0L, 0L))
    val job = stored(storage, renewed.jobId)
    assertEquals((heldMember.id, heldMember.text("requestKey"), heldMember.text("source"), heldMember.text("job"), heldMember.int("revision"), heldMember.text("run"), heldMember.long("epoch"),
      heldMember.text("profile"), heldMember.flag("completed"), heldMember.flag("retired")),
      (Rebuilds.memberKey(key, renewed.sessionId), key, renewed.sessionId.toString, renewed.jobId.toString, 1, job.run.toString, 1L, profile, false, false))
    assertEquals(storage.reading(Targets.get(_, "a")), Some(OwnerTarget(profile, 1L)), "the owner's target is where the rebuild left it")
    assertEquals((status(storage, "a", request), status(storage, "a", rebuilt).total), (oneMember(request, "pending"), 2L))
  }}

  List(0L, 3L).foreach { epoch =>
    test(s"MR.R5, at target epoch $epoch: the run that a mass retry gives a job it renews takes no other run's work and reads nothing of its source's publication: a window whose decision an earlier run of the job accepted under the same content hash is undecided for it, its source has no published content for it and no publication parent, so it publishes a root; within its own run it resumes from what it accepted") { MongoFixture { fixture =>
      val storage = started(fixture)
      if (epoch != 0L) targetEpoch(storage, "a", epoch)
      val receipt = storage.ingest("a", session)
      val original = take(storage)
      storage.checkpoint(original, decision(original, 0), value("the earlier run's decision"))
      publish(storage, original)
      assertEquals((original.targetEpoch, storage.publicationParent(original).nonEmpty), (epoch, true))
      failing(storage, receipt.jobId, unmatched)
      val applied = massRetry(storage)
      assertEquals((applied.counts.renewed, applied.counts.requeued), (1L, 0L))
      val renewed = take(storage)
      assertEquals((renewed.jobId, renewed.runId == original.runId, renewed.targetEpoch), (receipt.jobId, false, epoch), "the renewed job in another run, under the owner's unchanged target epoch")
      assertEquals(storage.windowDecision(renewed, decision(renewed, 0), true), WindowDecision.Undecided)
      assertEquals(storage.windowWork(renewed, decision(renewed, 0)), None)
      assertEquals(storage.publishedContent(renewed), None)
      assertEquals(storage.publicationParent(renewed), None)
      storage.checkpoint(renewed, decision(renewed, 0), value("the renewed run's decision"))
      assertEquals(storage.windowDecision(renewed, decision(renewed, 0), true), WindowDecision.Accepted(value("the renewed run's decision")))
      val before = view(storage, "a", receipt.sessionId)
      publish(storage, renewed)
      assertEquals((status(storage, "a", applied.requestId), pin(storage, "a", receipt.sessionId, before), pin(storage, "a", receipt.sessionId, view(storage, "a", receipt.sessionId))),
        (oneMember(applied.requestId, "complete"), retired, reads))
    }}
  }

  test("MR.R6: membership is of the job and its run, and of no other run: the job that the same mass retry re-queues keeps its run, takes an earlier run's decision by its content hash and has its source's published content and a publication parent, while the renewed job beside it has none of the three; and once the member's run has published, the run that the owner's retry gives the Complete job is an ordinary run again, which takes the member's decision and has the content and a parent") { MongoFixture { fixture =>
    val storage = started(fixture)
    def reused(claim: Claim, label: String): Unit = assertEquals(storage.windowDecision(claim, decision(claim, 0), true), WindowDecision.Reused(value(label)), s"the job ${claim.jobId} in the run ${claim.runId}")
    // Two published sessions of the owner, each with a decision that its publishing run accepted.
    val renewed = storage.ingest("a", session)
    val first = take(storage)
    storage.checkpoint(first, decision(first, 0), value("the renewed session's first decision"))
    publish(storage, first)
    val requeued = storage.ingest("a", session)
    val donor = take(storage)
    assertEquals((first.jobId, donor.jobId), (renewed.jobId, requeued.jobId))
    storage.checkpoint(donor, decision(donor, 0), value("the re-queued session's first decision"))
    publish(storage, donor)
    // The second session's job runs again in another run, which the owner's retry of the Complete job began, and fails.
    storage.mutations.mutate("a")(_.retryJob(requeued.jobId))
    val failed = take(storage)
    assertEquals((failed.jobId, failed.runId == donor.runId), (requeued.jobId, false))
    failing(storage, requeued.jobId, "model-http")
    failing(storage, renewed.jobId, unmatched)
    val applied = massRetry(storage)
    assertEquals((applied.counts.renewed, applied.counts.requeued), (1L, 1L))
    assertEquals((stored(storage, requeued.jobId).run, stored(storage, renewed.jobId).run == first.runId), (failed.runId, false), "the re-queued job keeps its run, the renewed one has another")
    val claims = List.fill(2)(take(storage)).map(claim => claim.jobId -> claim).toMap
    val (again, member) = (claims(requeued.jobId), claims(renewed.jobId))
    // The re-queued job, in its run, which is no member's; and the renewed job beside it.
    reused(again, "the re-queued session's first decision")
    assertEquals((storage.publishedContent(again).map(_.revision), storage.publicationParent(again).nonEmpty), (Some(1), true))
    assertEquals((storage.windowDecision(member, decision(member, 0), true), storage.publishedContent(member), storage.publicationParent(member)), (WindowDecision.Undecided, None, None))
    // The renewed job once its member's run has published and the owner retries the Complete job: an ordinary run.
    storage.checkpoint(member, decision(member, 0), value("the member's decision"))
    publish(storage, member)
    assertEquals(status(storage, "a", applied.requestId), oneMember(applied.requestId, "complete"))
    storage.mutations.mutate("a")(_.retryJob(renewed.jobId))
    val afterwards = take(storage)
    assertEquals((afterwards.jobId, afterwards.runId == member.runId), (renewed.jobId, false))
    reused(afterwards, "the member's decision")
    assertEquals((storage.publishedContent(afterwards).map(_.revision), storage.publicationParent(afterwards).nonEmpty), (Some(1), true))
  }}

  test("MR.R7 (A3.1): a member that waits when the ordinary job of a later revision publishes: that job is no member, so it takes an earlier run's decision by its content hash, but it has no publication parent and publishes a root, which retires every earlier generation of the session, once; the mass retry's request counts its member superseded, not complete; a further publication retires nothing more") { MongoFixture { fixture =>
    val storage = started(fixture)
    val request = session
    val receipt = storage.ingest("a", request)
    val first = take(storage)
    storage.checkpoint(first, decision(first, 0), value("the first run's decision"))
    publish(storage, first)
    val oldest = view(storage, "a", receipt.sessionId)
    storage.mutations.mutate("a")(_.retryJob(receipt.jobId))
    publish(storage, take(storage))
    val previous = view(storage, "a", receipt.sessionId)
    failing(storage, receipt.jobId, unmatched)
    val applied = massRetry(storage)
    assertEquals((applied.counts.renewed, status(storage, "a", applied.requestId)), (1L, oneMember(applied.requestId, "pending")))
    // The session's next revision; its ordinary job publishes while the member still waits.
    val later = storage.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 1))
    assertEquals(status(storage, "a", applied.requestId), oneMember(applied.requestId, "superseded"))
    val ordinary = take(storage)
    assertEquals((ordinary.jobId, ordinary.revision, storage.publicationParent(ordinary)), (later.jobId, 2, None))
    assertEquals(storage.windowDecision(ordinary, decision(ordinary, 0), true), WindowDecision.Reused(value("the first run's decision")))
    assertEquals(List(oldest, previous).map(pin(storage, "a", receipt.sessionId, _)), List(reads, reads), "nothing is retired before the publication")
    publish(storage, ordinary)
    val replacement = view(storage, "a", receipt.sessionId)
    assertEquals((List(oldest, previous, replacement).map(pin(storage, "a", receipt.sessionId, _)), status(storage, "a", applied.requestId)), (List(retired, retired, reads), oneMember(applied.requestId, "superseded")))
    // A further revision's publication: the retirement was fulfilled once.
    storage.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 2))
    publish(storage, take(storage))
    val newest = view(storage, "a", receipt.sessionId)
    assert(newest != replacement)
    assertEquals((List(replacement, newest).map(pin(storage, "a", receipt.sessionId, _)), status(storage, "a", applied.requestId)), (List(reads, reads), oneMember(applied.requestId, "superseded")))
  }}

  test("the purge of a source that has a member of a rebuild and a member of a mass retry at one target epoch: the maintenance erases both members, each in a step of its own, and each request keeps its count, the rebuild's completed member as complete and the mass retry's waiting one as superseded") { MongoFixture { fixture =>
    val storage = started(fixture)
    val request = session
    val receipt = storage.ingest("a", request)
    val rebuilt = UUID.randomUUID()
    val rebuild = storage.reindex.preview("a")
    storage.reindex("a", rebuilt, rebuild.targetProfile, rebuild.selectionHash, true)
    publish(storage, take(storage))
    assertEquals(status(storage, "a", rebuilt), oneMember(rebuilt, "complete"))
    val later = storage.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 1))
    failing(storage, later.jobId, unmatched)
    val applied = massRetry(storage)
    val members = cohorts(fixture)._2.map(Stored(Rebuilds.members.name, _))
    assertEquals((members.map(_.text("source")).distinct, members.map(_.long("epoch")).distinct, members.map(_.text("requestKey")).toSet),
      (Vector(receipt.sessionId.toString), Vector(1L), Set(Rebuilds.requestKey("a", rebuilt), Rebuilds.requestKey("a", applied.requestId))), "two members of the one source at the one epoch, of two requests")
    assertEquals(status(storage, "a", applied.requestId), oneMember(applied.requestId, "pending"))
    assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId)))
    val expected = (oneMember(rebuilt, "complete"), oneMember(applied.requestId, "superseded"))
    assertEquals((status(storage, "a", rebuilt), status(storage, "a", applied.requestId)), expected, "a purged source's members, before the maintenance")
    storage.maintenance.deletePurged.unsafeRunSync()
    val (requests, left) = cohorts(fixture)
    assertEquals(left, Vector.empty, "both members are erased")
    assertEquals(requests.map(Stored(Rebuilds.requests.name, _)).map(row => (row.id, row.long("purgedComplete"), row.long("purgedSuperseded"))).toSet,
      Set((Rebuilds.requestKey("a", rebuilt), 1L, 0L), (Rebuilds.requestKey("a", applied.requestId), 0L, 1L)))
    assertEquals((status(storage, "a", rebuilt), status(storage, "a", applied.requestId)), expected, "and the requests count them as before")
    assertEquals(storage.reading(view => Rebuilds.members.in(view).first(Query.all)), None)
  }}
}
