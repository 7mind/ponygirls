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
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored}

/** The owner's mass retry on the MongoDB storage (`OwnerRetry.massPlan`, `OwnerRetry.mass`, the cohort's documents of
  * `Rebuilds`), beside the contract cases that this storage's legs run (`OwnerMutationsMongoTest`,
  * `ClaimRuleMongoTest`, `MongoRebuildRetirementTest`): what those cannot show here. The contract's cases of the
  * order of the apply's refusals and of what a mass retry leaves need a process of a second embedding space, which
  * this storage's contract store does not have, and the cases of what a worker does of a renewed job have a leg in
  * memory and on PostgreSQL alone. So this suite holds, on this storage: the order of the refusals, with the owner's
  * target planted at a profile that the deployment does not execute; that a mass retry writes nothing but its
  * selection, with a failed job of another profile planted among what it leaves; the hash as the contract states its
  * formula; the form of the cohort's documents beside a rebuild's, and the two kinds of job as the unit stores them;
  * the state of the failure for a request id under which a cohort's request stands, and where it is raised; that a
  * renewed run takes no other run's work and reads no publication, at target epoch 0 and above, and that no other
  * run is treated so; that a later revision's ordinary publication fulfils a waiting member's retirement; the purge
  * of a source with members of two requests; what the apply counts of its unit before its first write; that the
  * reservation of a renewed session's switch counts every member that waits for it, and no source of a job that is
  * re-queued; and that nothing is reserved for a renewed job's publication that retires nothing and writes its own
  * member alone, which is refused at its switch where the unit's bounds do not hold that one document more. And of
  * a session with several members at one target: that the publication of an earlier revision's run retires no
  * member of a later revision; that a job which is no member publishes a root while any member waits, also where a
  * read of the members answers first one that no longer waits, and that its start reserves what that root retires;
  * and the reservation's bound where the documents alone bind, a document for each member. */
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
  /** The owner's mass retry as its plan names it now, under a request id of its own or under `request`. */
  private def massRetry(storage: MongoStorage, owner: String = "a", request: UUID = UUID.randomUUID()): MassRetryResult = {
    val made = plan(storage, owner)
    apply(storage, owner, request, made.targetProfile, made.selectionHash, true)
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
  /** The owner's target at `of`, a profile, in the epoch that it has. */
  private def targetProfile(storage: MongoStorage, owner: String, of: String): Unit = storage.writing { unit =>
    Targets.put(unit, owner, Targets.get(unit, owner).getOrElse(fail(s"no target of $owner")).copy(profile = of))
  }
  /** The job as `change` makes it, written as it is. */
  private def planted(storage: MongoStorage, job: UUID)(change: (ReadUnit, StoredJob) => StoredJob): StoredJob = storage.writing { unit =>
    val next = change(unit, JobDocs.get(unit, job).getOrElse(fail(s"no job $job")))
    JobDocs.put(unit, next)
    next
  }
  /** The owner's indexing preference as a choice of the owner's left it: on or off, in the indexing epoch `epoch`. */
  private def indexing(storage: MongoStorage, owner: String, allowed: Boolean, epoch: Long): Unit = storage.writing { unit =>
    val preferences = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, config.indexingPolicy)
    unit.in(preferences.collection).put(Doc("_id" -> Doc.text(preferences.prefix + preferences.key(owner)), "choice" -> Doc.flag(allowed),
      "override" -> Doc.optional(Option.empty[Boolean])(Doc.flag), "epoch" -> Doc.long(epoch)))
  }
  private def cohorts(fixture: MongoFixture): (Vector[BsonDocument], Vector[BsonDocument]) = (rows(fixture, Rebuilds.requests), rows(fixture, Rebuilds.members))
  /** The one member of the owner's request as it is stored: its revision, whether it is completed and whether it is retired. */
  private def member(fixture: MongoFixture, owner: String, request: UUID): (Int, Boolean, Boolean) = {
    val key = Rebuilds.requestKey(owner, request)
    cohorts(fixture)._2.map(Stored(Rebuilds.members.name, _)).filter(_.text("requestKey") == key) match {
      case Vector(row) => (row.int("revision"), row.flag("completed"), row.flag("retired"))
      case other => fail(s"the request $request has ${other.size} members")
    }
  }
  /** The tags whose counts the publication of [[publish]] changes: the fewest that a switch of it can be bounded by. */
  private val switchTags = 3
  /** A storage on the fixture's store whose unit holds `documents` documents, with index entries in plenty, and whose
    * switch changes the counts of [[switchTags]] tags at the most: the bound of the documents is the one that binds. */
  private def holding(fixture: MongoFixture, documents: Int): MongoStorage =
    fixture.storage(fixture.store(), config, Limits.production.copy(unit = UnitBounds(documents, 100000), publications = PublicationLimits.production.copy(tags = switchTags)), UnitSeam.none)
  /** The documents that the switch of a root writes which retires `older` publications of its source and writes
    * `members` members, as its reservation counts them (Publication.admitRetirement): its five documents, what it
    * leaves, the members, a count and a staged change for each tag, and for each retired publication its document and
    * what is left to remove of it. */
  private def rootDocuments(older: Int, members: Int): Int = 5 + 1 + members + 2 * switchTags + 2 * older

  test("MR.R12 (A4.4), the refusals of a mass retry's apply below the credential in the port's order, every cause at once: an owner that is not enabled is refused unauthorized, whatever else holds; then an owner whose target profile the deployment does not execute, unavailable; then a request without the confirmation, with a text that is no hash or with a target that is no text, invalid; then an owner whose indexing is off, forbidden; and only then a plan that is no longer the selection, conflict; the plan is refused for the first, the second and the fourth; no refusal writes a job or begins a cohort") { MongoFixture { fixture =>
    val storage = started(fixture)
    val job = failing(storage, storage.ingest("a", Fixtures.snapshot()).jobId, unmatched)
    val made = plan(storage)
    val request = UUID.randomUUID()
    def applied(profile: String, hash: String, confirm: Boolean): DomainError = refusal(apply(storage, "a", request, profile, hash, confirm))
    def nothingWritten(clue: String): Unit = assertEquals((stored(storage, job.id), cohorts(fixture), code(status(storage, "a", request))), (job, (Vector.empty, Vector.empty), "not-found"), clue)
    val (ownerDisabled, indexingOff) = (DomainError("unauthorized", "owner disabled"), DomainError("forbidden", "indexing is disabled for this account"))
    val notConfirmed = DomainError("invalid", "valid retry hash and explicit confirmation required")
    val notExecuted = DomainError("unavailable", "retained target profile is not executable by this deployment")
    // Every cause at once: the owner disabled, its target at a profile that this deployment does not execute, its
    // indexing off, and a request that is not valid. The target is planted: on the other stores a start under
    // another configuration retargets the owner and leaves it so for a process of the earlier one, and this
    // storage's start retargets nobody.
    indexing(storage, "a", allowed = false, 1L)
    targetProfile(storage, "a", "a-profile-of-another-deployment")
    storage.writing(Users.enable(_, "a", false))
    assertEquals((applied("", "no hash", false), refusal(plan(storage))), (ownerDisabled, ownerDisabled))
    storage.writing(Users.enable(_, "a", true))
    assertEquals((applied("", "no hash", false), refusal(plan(storage))), (notExecuted, notExecuted))
    targetProfile(storage, "a", made.targetProfile)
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

  test("K9, MR.R1, with one embedding space: a mass retry writes the owner's failed jobs of a current revision at its target and nothing else: a job that is queued, one that runs and one that is complete, a failed job of a revision below its source's head, a failed job of another profile than the owner's target, the failed job of an owner that reads the owner's sessions through a group and of an owner apart are as they were, each with its run, and a purged source stays purged; the plan counts the populations so, and the reader's plan is of its own jobs alone") { MongoFixture { fixture =>
    val storage = started(fixture)
    def job(owner: String): UUID = storage.ingest(owner, Fixtures.snapshot()).jobId
    MongoAccountHooks.sharing(storage, "a", "b", enabled = true)
    val selected = planted(storage, failing(storage, job("a"), unmatched).id)((_, row) => row.copy(total = Some(2)))
    val theirs = planted(storage, failing(storage, job("b"), unmatched).id)((_, row) => row.copy(total = Some(4)))
    val apart = failing(storage, job("c"), unmatched)
    val queued = job("a")
    val running = planted(storage, job("a"))((unit, row) => row.copy(state = JobState.Running, attempts = 1, until = Some(unit.now.plusSeconds(lease.toLong))))
    val complete = planted(storage, job("a"))((_, row) => row.copy(state = JobState.Complete, attempts = 1, until = None))
    // A failed job of a revision that is no longer its source's head, and the head's job.
    val moved = session
    val below = failing(storage, storage.ingest("a", moved).jobId, unmatched)
    val head = storage.ingest("a", moved.copy(requestId = UUID.randomUUID(), expectedRevision = 1)).jobId
    // A failed job of the head of a source of a's under another profile than a's target, which is what a switch of
    // the owner's profile leaves of a failed job. Planted: the contract's case makes it by a process of another
    // embedding space.
    val obsolete = planted(storage, failing(storage, job("a"), unmatched).id)((_, row) => row.copy(profile = "the-profile-before-a-switch"))
    val gone = storage.ingest("a", Fixtures.snapshot())
    failing(storage, gone.jobId, unmatched)
    MongoAccountHooks.purge(storage, gone.sessionId)
    val untouched = List(obsolete.id, theirs.id, apart.id, queued, running.id, complete.id, below.id, head)
    def kept = (untouched.map(stored(storage, _)), storage.reading(JobDocs.get(_, gone.jobId)), storage.reading(Sources.get(_, gone.sessionId)).map(_.tombstone))
    val before = kept
    assertEquals((before._1.map(_.state), before._3), (List(JobState.Failed, JobState.Failed, JobState.Failed, JobState.Queued, JobState.Running, JobState.Complete, JobState.Failed, JobState.Queued), Some(true)))
    val made = plan(storage)
    assertEquals(made.counts, MassRetryCounts(0L, 1L, 2L, 0L, RetryFailedCounts(1L, 1L, 1L, 0L, 2L, 1L, 1L)))
    assertEquals(plan(storage, "b").counts, MassRetryCounts(0L, 1L, 4L, 0L, RetryFailedCounts(1L, 0L, 0L, 0L, 0L, 0L, 0L)), "a reader of the owner's sessions has a plan of its own jobs alone")
    val request = UUID.randomUUID()
    assertEquals(apply(storage, "a", request, made.targetProfile, made.selectionHash, true), MassRetryResult(request, made.targetProfile, made.counts))
    val renewed = stored(storage, selected.id)
    assertEquals((renewed.state, renewed.fence, renewed.run == selected.run, renewed.error), (JobState.Queued, selected.fence + 1, false, None))
    assertEquals(kept, before, "every job outside the selection is as it was, and the purged source stays purged")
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

  test("MR.R2, MR.R3: the cohort of a mass retry is kept in the documents of a rebuild's cohort: its request and each of its members have the fields of a rebuild's, of the same types; the request holds the renewed jobs as its heads and the plan's hash, a member its job with the run that the apply gave it, at the owner's target profile and epoch as they stood, neither completed nor retired; a mass retry that renews no job writes neither; and the two jobs are stored as the bulk retry stores a job that it queues, the re-queued one with its run, its failure and the stage of it, the renewed one in another run and without them") { MongoFixture { fixture =>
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
    // The mass retry of the owner a: one job renewed, one re-queued, each failed at its annotation stage after two
    // of its five windows and three transient failures.
    def failedAtWork(job: UUID, code: String): StoredJob = planted(storage, failing(storage, job, code).id)((_, row) => row.copy(completed = 2, total = Some(5), consecutive = 3))
    val (wasRenewed, wasRequeued) = (failedAtWork(renewed.jobId, unmatched), failedAtWork(requeued.jobId, "model-http"))
    val made = plan(storage)
    val request = UUID.randomUUID()
    assertEquals(apply(storage, "a", request, made.targetProfile, made.selectionHash, true).counts, MassRetryCounts(1L, 1L, 5L, 0L, RetryFailedCounts(2L, 0L, 0L, 0L, 0L, 0L, 0L)))
    // The two jobs as the unit stored them: queued with no attempt charged, under the next fence and the next retry
    // epoch, their counts cleared, as bulk work that waits from the unit's one time.
    val (nowRenewed, nowRequeued) = (stored(storage, renewed.jobId), stored(storage, requeued.jobId))
    def queuedAgain(was: StoredJob): StoredJob = was.copy(state = JobState.Queued, attempts = 0, until = None, consecutive = 0, fence = was.fence + 1, retryEpoch = was.retryEpoch + 1,
      completed = 0, total = None, waitingSince = nowRequeued.waitingSince, bulk = Some(true))
    assertEquals((wasRequeued.error, wasRequeued.failureStage, wasRenewed.failureStage), (Some("model-http"), Some(IndexingStage.Annotation), Some(IndexingStage.Annotation)))
    assertEquals((nowRequeued, nowRenewed), (queuedAgain(wasRequeued), queuedAgain(wasRenewed).copy(run = nowRenewed.run, error = None, failureStage = None)))
    assert(nowRenewed.run != wasRenewed.run && nowRequeued.waitingSince.exists(at => wasRequeued.waitingSince.forall(!at.isBefore(_))), "another run, and the unit's time")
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

  test("MR.R16: a mass retry under a request id under which a cohort's request of the owner stands: a plan from before is refused conflict; the plan as it is, where a job is renewed, is the storage's own failure of class Fault in the state cohort-request-held, raised before the first write, so the jobs and the cohort's documents are as they were; and where no job is renewed no request is written and the id is not asked: the jobs are queued again and the cohort's documents are as they were") { MongoFixture { fixture =>
    val storage = started(fixture)
    val first = storage.ingest("a", Fixtures.snapshot()).jobId
    failing(storage, first, unmatched)
    val standing = massRetry(storage)
    assertEquals(status(storage, "a", standing.requestId), oneMember(standing.requestId, "pending"))
    // The renewed job fails as before, and the plan from then is stale once another job has failed.
    failing(storage, first, unmatched)
    val stale = plan(storage)
    val second = failing(storage, storage.ingest("a", Fixtures.snapshot()).jobId, "model-http").id
    val current = plan(storage)
    assertEquals((stale.counts.renewed, stale.counts.requeued, current.counts.renewed, current.counts.requeued), (1L, 0L, 1L, 1L))
    def held = (List(first, second).map(stored(storage, _)), cohorts(fixture))
    val before = held
    assertEquals((before._2._1.size, before._2._2.size), (1, 1))
    assertEquals(refusal(apply(storage, "a", standing.requestId, stale.targetProfile, stale.selectionHash, true)), DomainError("conflict", "mass retry selection changed; preview again"))
    assertEquals(failed(apply(storage, "a", standing.requestId, current.targetProfile, current.selectionHash, true)), (StorageFailureClass.Fault, Some(Rebuilds.RequestHeld)))
    assertEquals(held, before, "nothing is written")
    // The same two jobs with nothing to renew: the id is not asked.
    failing(storage, first, "model-http")
    val requeueing = plan(storage)
    assertEquals(apply(storage, "a", standing.requestId, requeueing.targetProfile, requeueing.selectionHash, true).counts, MassRetryCounts(2L, 0L, 0L, 0L, RetryFailedCounts(2L, 0L, 0L, 0L, 0L, 0L, 0L)))
    assertEquals((List(first, second).map(stored(storage, _).state), cohorts(fixture)), (List.fill(2)(JobState.Queued), before._2))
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

  test("the publication of an earlier revision's run retires no member of a later revision: a renewed job runs when its session gets its next revision, whose job fails as the first did and is renewed by a second mass retry, so the session has a member of each revision at the one target and both wait; the earlier revision's run publishes, which completes and retires its own member and leaves the later revision's member as it was, neither completed nor retired, its request pending; the later revision's own run then publishes a root, which completes its member, fulfils its retirement and retires the generation that the earlier run published") { MongoFixture { fixture =>
    val storage = started(fixture)
    val request = session
    val receipt = storage.ingest("a", request)
    failing(storage, receipt.jobId, unmatched)
    val first = massRetry(storage)
    val earlier = take(storage)
    // The session's next revision while the renewed run holds its job: a job that runs is not ended by it. The head's
    // job fails as the first did and is renewed.
    val head = storage.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 1)).jobId
    failing(storage, head, unmatched)
    val second = massRetry(storage)
    assertEquals((first.counts.renewed, second.counts.renewed, earlier.jobId, earlier.revision, stored(storage, receipt.jobId).state), (1L, 1L, receipt.jobId, 1, JobState.Running))
    def held = (List(first, second).map(of => member(fixture, "a", of.requestId)), List(first, second).map(of => status(storage, "a", of.requestId)))
    def states(of: String*): List[ReindexStatusResult] = List(first, second).zip(of).map((applied, state) => oneMember(applied.requestId, state))
    assertEquals(held, (List((1, false, false), (2, false, false)), states("pending", "pending")), "a member of each revision at the one target, and both wait")
    // The earlier revision's run publishes: the retirement that it fulfils is its own member's.
    publish(storage, earlier)
    val published = view(storage, "a", receipt.sessionId)
    assertEquals((published.revision, pin(storage, "a", receipt.sessionId, published)), (1, reads))
    assertEquals(held, (List((1, true, true), (2, false, false)), states("complete", "pending")), "the later revision's member is as it was: it is not retired, and waits")
    // The later revision's own run: a root, which retires what the earlier run published.
    val later = take(storage)
    assertEquals((later.jobId, later.revision, storage.publicationParent(later)), (head, 2, None))
    publish(storage, later)
    assertEquals((held, pin(storage, "a", receipt.sessionId, published), pin(storage, "a", receipt.sessionId, view(storage, "a", receipt.sessionId))),
      ((List((1, true, true), (2, true, true)), states("complete", "complete")), retired, reads), "the later revision's publication completes its member and retires the earlier generation")
  }}

  List(true, false).foreach { ascending =>
    test(s"a job that is no member publishes a root while a member of its session waits, whichever member a read of them answers first, and its start reserves what that root retires; the first mass retry's request id ${if (ascending) "below" else "above"} the second's: the first mass retry's member is completed and retired by its own run, and the second's, of the session's next revision, waits; the ordinary job of the revision after it has no publication parent; under a unit of one document less than its switch writes, which retires the session's two earlier publications, its publication is refused unit-too-large before it stages anything; under a unit of that many it publishes, retires the two and fulfils the waiting member's retirement, once: the next revision's job has a publication parent, and its publication retires nothing more") { MongoFixture { fixture =>
      val seed = started(fixture)
      val tooLarge = (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State))
      val List(low, high) = List.fill(2)(UUID.randomUUID()).sortBy(_.toString): @unchecked
      val (first, second) = if (ascending) (low, high) else (high, low)
      val request = session
      val receipt = seed.ingest("a", request)
      failing(seed, receipt.jobId, unmatched)
      assertEquals(massRetry(seed, "a", first).counts.renewed, 1L)
      // The first member's own run publishes, and after it a run that the owner's retry gives the Complete job: the
      // session's two earlier publications.
      publish(seed, take(seed))
      val oldest = view(seed, "a", receipt.sessionId)
      seed.mutations.mutate("a")(_.retryJob(receipt.jobId))
      publish(seed, take(seed))
      val previous = view(seed, "a", receipt.sessionId)
      // The session's second revision, whose job fails as the first did and is renewed under the other request id: a
      // second member at the one target, which waits.
      val renewed = seed.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 1)).jobId
      failing(seed, renewed, unmatched)
      assertEquals(massRetry(seed, "a", second).counts.renewed, 1L)
      assertEquals(cohorts(fixture)._2.map(Stored(Rebuilds.members.name, _).text("requestKey")), (if (ascending) Vector(first, second) else Vector(second, first)).map(Rebuilds.requestKey("a", _)),
        "the two members in the order of their keys")
      // The third revision: its job is no member, and the second revision's renewed job ends with its revision.
      val later = seed.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 2))
      val ordinary = take(seed)
      def held = (List(first, second).map(member(fixture, "a", _)), List(first, second).map(status(seed, "a", _)))
      val waiting = (List((1, true, true), (2, false, false)), List(oneMember(first, "complete"), oneMember(second, "superseded")))
      assertEquals((held, stored(seed, renewed).state), (waiting, JobState.Failed), "the first mass retry's member no longer waits, and the second's does")
      assertEquals((ordinary.jobId, ordinary.revision, seed.publicationParent(ordinary)), (later.jobId, 3, None), "the job of the third revision has no publication parent while a member waits")
      // What its root's switch writes: the one member that waits, and the two earlier publications retired.
      val documents = rootDocuments(older = 2, members = 1)
      assertEquals(documents, 17)
      assertEquals(failed(publish(holding(fixture, documents - 1), ordinary)), tooLarge)
      assertEquals((seed.reading(StagedDocs.get(_, ordinary.jobId, ordinary.runId)), List(oldest, previous).map(pin(seed, "a", receipt.sessionId, _)), held), (None, List(reads, reads), waiting),
        "the refusal is the start's: nothing is staged, nothing retired, and the member waits")
      publish(holding(fixture, documents), ordinary)
      val replacement = view(seed, "a", receipt.sessionId)
      val fulfilled = (List((1, true, true), (2, false, true)), List(oneMember(first, "complete"), oneMember(second, "superseded")))
      assertEquals((List(oldest, previous, replacement).map(pin(seed, "a", receipt.sessionId, _)), held), (List(retired, retired, reads), fulfilled))
      // A further revision's job: the retirement was fulfilled once.
      seed.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 3))
      val further = take(seed)
      assert(seed.publicationParent(further).nonEmpty, "no member waits any more: the next revision's job continues the publication")
      publish(seed, further)
      val newest = view(seed, "a", receipt.sessionId)
      assert(newest != replacement)
      assertEquals((List(replacement, newest).map(pin(seed, "a", receipt.sessionId, _)), held), (List(reads, reads), fulfilled))
    }}
  }

  test("the purge of a source that has a member of a rebuild and a member of a mass retry at one target epoch: the maintenance erases both members, and each request keeps its count, the rebuild's completed member as complete and the mass retry's waiting one as superseded") { MongoFixture { fixture =>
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

  test("the apply of a mass retry counts its unit before its first write: a document for each selected job with the index entries of its change, a document with its collection's index entries for each member and for the request, and no request where nothing is renewed; under bounds of one document or one index entry less it is refused unit-too-large by the storage's own count and writes nothing, and at the count it is applied") { MongoFixture { fixture =>
    val seed = started(fixture)
    def bounded(documents: Int, entries: Int): MongoStorage = fixture.storage(fixture.store(), config, Limits.production.copy(unit = UnitBounds(documents, entries)), UnitSeam.none)
    val tooLarge = (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State))
    // The owner a: two jobs to renew and one to re-queue. A job that is queued again changes its state and its
    // place in the waiting order: two index entries more than its collection's.
    val renewed = List.fill(2)(failing(seed, seed.ingest("a", Fixtures.snapshot()).jobId, unmatched))
    val requeued = failing(seed, seed.ingest("a", Fixtures.snapshot()).jobId, "model-http")
    val jobs = requeued :: renewed
    val documents = jobs.size + renewed.size + 1
    val entries = jobs.size * (JobDocs.collection.entries + 2) + renewed.size * Rebuilds.members.entries + Rebuilds.requests.entries
    assertEquals((documents, entries), (6, 29))
    val made = plan(seed)
    val request = UUID.randomUUID()
    def unchanged(clue: String): Unit = assertEquals((jobs.map(job => stored(seed, job.id)), cohorts(fixture)), (jobs, (Vector.empty, Vector.empty)), clue)
    assertEquals(failed(apply(bounded(documents - 1, entries), "a", request, made.targetProfile, made.selectionHash, true)), tooLarge)
    unchanged("a document beyond the bounds")
    assertEquals(failed(apply(bounded(documents, entries - 1), "a", request, made.targetProfile, made.selectionHash, true)), tooLarge)
    unchanged("an index entry beyond the bounds")
    assertEquals(apply(bounded(documents, entries), "a", request, made.targetProfile, made.selectionHash, true).counts, MassRetryCounts(1L, 2L, 0L, 2L, RetryFailedCounts(3L, 0L, 0L, 0L, 0L, 0L, 0L)))
    assertEquals((jobs.map(job => stored(seed, job.id).state), status(seed, "a", request).pending), (List.fill(3)(JobState.Queued), 2L))
    // The owner b: one job to re-queue and none to renew, so no request: the job's document and its entries alone.
    val alone = failing(seed, seed.ingest("b", Fixtures.snapshot()).jobId, "model-http")
    val ofB = plan(seed, "b")
    assertEquals(failed(apply(bounded(1, JobDocs.collection.entries + 1), "b", UUID.randomUUID(), ofB.targetProfile, ofB.selectionHash, true)), tooLarge)
    assertEquals(apply(bounded(1, JobDocs.collection.entries + 2), "b", UUID.randomUUID(), ofB.targetProfile, ofB.selectionHash, true).counts.requeued, 1L)
    assertEquals(stored(seed, alone.id).state, JobState.Queued)
  }}

  test("the reservation of a renewed session's switch counts every member that waits for it, where the apply admits it and where the publication starts: under bounds of 22 documents and 44 index entries a unit and three tags a switch, a session with four earlier publications is renewed a second time while its first member waits, and the second member's publication fulfils both retirements and retires the four; a third member is beyond the bounds: that mass retry is refused unit-too-large and writes nothing, and where a writer under larger bounds applied it, the publication of its job is refused before it stages anything; a job that a mass retry re-queues is no member, so its source's publications are not asked") { MongoFixture { fixture =>
    val seed = started(fixture)
    val (bounds, tags) = (UnitBounds(22, 44), 3)
    val limited = fixture.storage(fixture.store(), config, Limits.production.copy(unit = bounds, publications = PublicationLimits.production.copy(tags = tags)), UnitSeam.none)
    // What the switch of a root reserves that retires `older` publications and writes `members` members
    // (Publication.admitRetirement): its five documents, what it leaves, the members, a count and a staged change
    // for each tag, and for each retired publication its document and what is left to remove of it.
    def reserved(older: Int, members: Int): (Int, Int) = (5 + 1 + members + 2 * tags + 2 * older,
      GenerationDocs.collection.entries + Sources.collection.entries + Published.collection.entries + StagedDocs.collection.entries + JobDocs.collection.entries +
        members * Rebuilds.members.entries + Leftovers.collection.entries + tags * (TagCounts.counts.collection.entries + TagCounts.deltas.collection.entries) + older * Rebuilds.retirementEntries)
    def fits(older: Int, members: Int): Boolean = { val (documents, entries) = reserved(older, members); documents <= bounds.documents && entries <= bounds.indexEntries }
    val older = 4
    assertEquals((fits(older, 1), fits(older, 2), fits(older, 3)), (true, true, false), "the case's sizes: two members fit the bounds with four publications, and three do not")
    val tooLarge = (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State))
    /** A session of the owner with `publications` publications, each by a run of its own, and their pins; its job
      * then failed with `failure`. */
    def publishedThenFailed(owner: String, publications: Int, failure: String): (IngestRequest, IngestReceipt, List[ContentView]) = {
      val request = session
      val receipt = seed.ingest(owner, request)
      val pins = (0 until publications).toList.map { number =>
        if (number != 0) seed.mutations.mutate(owner)(_.retryJob(receipt.jobId))
        publish(seed, take(seed, owner))
        view(seed, owner, receipt.sessionId)
      }
      failing(seed, receipt.jobId, failure)
      (request, receipt, pins)
    }
    /** Such a session with `older` publications, whose job failed as the kind that a mass retry renews. */
    def renewable(owner: String): (IngestRequest, IngestReceipt, List[ContentView]) = publishedThenFailed(owner, older, unmatched)
    /** The session's next revision, whose job fails as the first did. */
    def failingAgain(owner: String, request: IngestRequest, head: Int): UUID = {
      val job = seed.ingest(owner, request.copy(requestId = UUID.randomUUID(), expectedRevision = head)).jobId
      failing(seed, job, unmatched)
      job
    }
    def statuses(owner: String, requests: List[UUID]): List[ReindexStatusResult] = requests.map(status(seed, owner, _))

    // The owner b: two members that wait for one publication, which the bounds hold.
    val (ofB, receiptB, pinsB) = renewable("b")
    val firstB = massRetry(limited, "b")
    failingAgain("b", ofB, 1)
    val secondB = massRetry(limited, "b")
    assertEquals((firstB.counts.renewed, secondB.counts.renewed, statuses("b", List(firstB.requestId, secondB.requestId))),
      (1L, 1L, List(oneMember(firstB.requestId, "superseded"), oneMember(secondB.requestId, "pending"))))
    val publishing = take(seed, "b")
    assertEquals(publishing.revision, 2)
    publish(limited, publishing)
    assertEquals((statuses("b", List(firstB.requestId, secondB.requestId)), pinsB.map(pin(seed, "b", receiptB.sessionId, _)), pin(seed, "b", receiptB.sessionId, view(seed, "b", receiptB.sessionId))),
      (List(oneMember(firstB.requestId, "superseded"), oneMember(secondB.requestId, "complete")), List.fill(older)(retired), reads))
    assertEquals(cohorts(fixture)._2.map(Stored(Rebuilds.members.name, _)).map(row => (row.int("revision"), row.flag("completed"), row.flag("retired"))).toSet, Set((1, false, true), (2, true, true)),
      "the one publication wrote both members")

    // The owner a: a third member is beyond the bounds.
    val (ofA, receiptA, pinsA) = renewable("a")
    val firstA = massRetry(limited, "a")
    failingAgain("a", ofA, 1)
    val secondA = massRetry(limited, "a")
    val third = failingAgain("a", ofA, 2)
    val made = plan(limited, "a")
    val request = UUID.randomUUID()
    val before = (stored(seed, third), cohorts(fixture), statuses("a", List(firstA.requestId, secondA.requestId)))
    assertEquals(failed(apply(limited, "a", request, made.targetProfile, made.selectionHash, true)), tooLarge)
    assertEquals(((stored(seed, third), cohorts(fixture), statuses("a", List(firstA.requestId, secondA.requestId))), code(status(seed, "a", request))), (before, "not-found"))
    // A writer under production's bounds applies it: the job's publication under the smaller bounds is refused at its start.
    assertEquals(apply(seed, "a", request, made.targetProfile, made.selectionHash, true).counts.renewed, 1L)
    val claim = take(seed, "a")
    assertEquals((claim.jobId, claim.revision), (third, 3))
    val outline = Outline.root(claim.sessionId, pieces = 1, perPassage = 1, perWindow = 1, "synthetic")
    assertEquals(failed(limited.publishProblems(claim, new OutlinedRows(outline, claim.runId, config.embedding.dimensions, config.indexing.metadataHorizonWindows, None, None))), tooLarge)
    assertEquals((seed.reading(StagedDocs.get(_, claim.jobId, claim.runId)), pinsA.map(pin(seed, "a", receiptA.sessionId, _)), status(seed, "a", request)),
      (None, List.fill(older)(reads), oneMember(request, "pending")), "nothing is staged and nothing retired")
    // Under production's bounds the one publication writes the three members.
    publish(seed, claim)
    assertEquals((statuses("a", List(firstA.requestId, secondA.requestId, request)), pinsA.map(pin(seed, "a", receiptA.sessionId, _))),
      (List(oneMember(firstA.requestId, "superseded"), oneMember(secondA.requestId, "superseded"), oneMember(request, "complete")), List.fill(older)(retired)))

    // The owner c: a job that the mass retry re-queues, of a session with one publication more than a renewed job's
    // publication could retire under these bounds. It is no member and retires nothing: the mass retry is applied.
    assert(!fits(older + 1, 1))
    val (_, receiptC, pinsC) = publishedThenFailed("c", older + 1, "model-http")
    val ofC = massRetry(limited, "c")
    assertEquals((ofC.counts.requeued, ofC.counts.renewed, stored(seed, receiptC.jobId).state, code(status(seed, "c", ofC.requestId)), pinsC.map(pin(seed, "c", receiptC.sessionId, _))),
      (1L, 0L, JobState.Queued, "not-found", List.fill(older + 1)(reads)))
  }}

  test("the reservation of a renewed session's switch counts a document for each member that waits for it, where the documents alone bind: with index entries in plenty and three tags a switch, the switch of a session with two earlier publications that is renewed a second time while its first member waits writes 18 documents; under a unit of 17 that mass retry is refused unit-too-large and writes nothing, and under 18 it is applied; the publication of its job is refused under 17 before it stages anything, and under 18 it is published, fulfils both retirements and retires the two") { MongoFixture { fixture =>
    val seed = started(fixture)
    val tooLarge = (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State))
    val older = 2
    val documents = rootDocuments(older, members = 2)
    assertEquals(documents, 18)
    // A session with two publications, each by a run of its own, whose job then fails as the kind that a mass retry
    // renews and is renewed; the job of its next revision fails so too, while the first member waits.
    val request = session
    val receipt = seed.ingest("a", request)
    val pins = (0 until older).toList.map { number =>
      if (number != 0) seed.mutations.mutate("a")(_.retryJob(receipt.jobId))
      publish(seed, take(seed))
      view(seed, "a", receipt.sessionId)
    }
    failing(seed, receipt.jobId, unmatched)
    val first = massRetry(seed).requestId
    val job = seed.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 1)).jobId
    failing(seed, job, unmatched)
    // The second mass retry: its job's switch writes two members.
    val made = plan(seed)
    val second = UUID.randomUUID()
    def kept = (stored(seed, job), cohorts(fixture), status(seed, "a", first))
    val before = kept
    assertEquals(failed(apply(holding(fixture, documents - 1), "a", second, made.targetProfile, made.selectionHash, true)), tooLarge)
    assertEquals((kept, code(status(seed, "a", second))), (before, "not-found"), "the mass retry that is refused writes nothing")
    assertEquals(apply(holding(fixture, documents), "a", second, made.targetProfile, made.selectionHash, true).counts.renewed, 1L)
    val claim = take(seed)
    assertEquals((claim.jobId, claim.revision), (job, 2))
    def left = (seed.reading(StagedDocs.get(_, claim.jobId, claim.runId)), pins.map(pin(seed, "a", receipt.sessionId, _)), List(first, second).map(member(fixture, "a", _)), List(first, second).map(status(seed, "a", _)))
    assertEquals(failed(publish(holding(fixture, documents - 1), claim)), tooLarge)
    assertEquals(left, (None, List.fill(older)(reads), List((1, false, false), (2, false, false)), List(oneMember(first, "superseded"), oneMember(second, "pending"))),
      "the refusal is the start's: nothing is staged, nothing retired, and both members wait")
    publish(holding(fixture, documents), claim)
    assertEquals((left, pin(seed, "a", receipt.sessionId, view(seed, "a", receipt.sessionId))),
      ((None, List.fill(older)(retired), List((1, false, true), (2, true, true)), List(oneMember(first, "superseded"), oneMember(second, "complete"))), reads), "the one publication wrote both members and retired the two")
  }}

  test("nothing is reserved for the publication of a renewed job that retires nothing and writes its own member alone, an ordinary root's switch with one document more: under bounds of 11 documents a unit, which the switch of an ordinary job's first publication of such a session asks for, the mass retry of a never-published session's job that failed annotation-decision-unmatched is applied; the renewed job's publication records every part and is refused at its switch unit-too-large, so nothing of it is published and its member waits; under 12 documents the same claim's publication is published from the stage that it left and completes the member") { MongoFixture { fixture =>
    val seed = started(fixture)
    def under(documents: Int): MongoStorage = fixture.storage(fixture.store(), config, Limits.production.copy(unit = UnitBounds(documents, 100000)), UnitSeam.none)
    val tooLarge = (StorageFailureClass.UnitTooLarge, Some(UnitBounds.State))
    def published(session: UUID): Option[PublishedGeneration] = seed.reading(Sources.get(_, session)).flatMap(_.published)
    // The size of the case: the switch of an ordinary job's first publication of such a session asks for eleven
    // documents. Under ten it is refused, and under eleven the same claim's publication is published.
    val other = seed.ingest("b", session)
    val ordinary = take(seed, "b")
    assertEquals(failed(publish(under(10), ordinary)), tooLarge)
    publish(under(11), ordinary)
    assert(published(other.sessionId).nonEmpty)
    // A never-published head whose job its claim failed as the kind that a mass retry renews. Its source has no
    // earlier publication and no other member: the apply reserves nothing for the publication.
    val inserted = seed.ingest("a", session)
    seed.fail(take(seed), unmatched, IndexingStage.Annotation)
    val before = stored(seed, inserted.jobId)
    assertEquals((before.state, before.error), (JobState.Failed, Some(unmatched)))
    val applied = massRetry(under(11))
    assertEquals((applied.counts.renewed, status(seed, "a", applied.requestId)), (1L, oneMember(applied.requestId, "pending")))
    val renewed = take(seed)
    assertEquals((renewed.jobId, renewed.runId == before.run), (inserted.jobId, false))
    // Its switch writes the member too, a twelfth document, and is checked as every switch is, before its first write.
    assertEquals(failed(publish(under(11), renewed)), tooLarge)
    val staged = seed.reading(StagedDocs.get(_, renewed.jobId, renewed.runId)).getOrElse(fail("the publication left no staged generation"))
    assert(staged.phase == StagedPhase.Pieces && !staged.invalid && staged.counts.exists(_.steps <= staged.step), s"every part of the generation is recorded, so the refusal was the switch's: $staged")
    assertEquals((published(inserted.sessionId), status(seed, "a", applied.requestId), stored(seed, inserted.jobId).state), (None, oneMember(applied.requestId, "pending"), JobState.Running),
      "nothing of it is published, the member waits, and the claim holds its job")
    publish(under(12), renewed)
    assertEquals((published(inserted.sessionId).map(row => (row.generation, row.revision)), status(seed, "a", applied.requestId), stored(seed, inserted.jobId).state),
      (Some((staged.generation, 1)), oneMember(applied.requestId, "complete"), JobState.Complete), "the generation that was staged under 11 documents is the one that is published, and no other")
  }}
}
