package chronicle

import chronicle.api.*
import java.util.UUID

abstract class RebuildRetirementContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  protected def withArchive(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  /** A case that needs parts of the archive: it is a case of the stores that have them. */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  private def publish(archive: SessionArchive): Claim = {
    val claim=archive.claim(archive.knownProfiles,ClaimScope.Owner("a"),300).get
    val chunks=Fragments.split(claim.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=claim.sessionId,summary="synthetic problem"),List(1.0,0.0,0.0)))
    assert(archive.publishProblems(claim,TestPublications.from(claim,chunks))); claim
  }
  // Regression-origin: supersession is not permission to retain old payload forever or to delete all future history.
  on(StorePart.OwnerRebuild)("GoodCommunication: superseded captured revision fulfills retirement once, preserving later ordinary current-policy history") { withArchive { f =>
    val request=Fixtures.snapshot(); val receipt=f.archive.ingest("a",request)
    publish(f.archive); val original=f.archive.session("a",receipt.sessionId).view
    val plan=f.reindex.preview("a"); val id=UUID.randomUUID()
    val accepted=f.reindex("a",id,plan.targetProfile,plan.selectionHash,true)
    assertEquals((accepted.heads,accepted.queued,accepted.alreadyCurrent),(1L,1L,0L))
    f.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    publish(f.archive); val replacement=f.archive.session("a",receipt.sessionId).view
    val retired=scala.util.Try(f.chunks("a",receipt.sessionId,original)).failed.toOption.collect { case error: DomainError => error.code }
    assertEquals(f.raw("a",receipt.sessionId,1).files,request.files)
    assertEquals(f.reindex.status("a",id),ReindexStatusResult(id,plan.targetProfile,1,0,1,0,0))
    f.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=2))
    publish(f.archive)
    val preserved=scala.util.Try(f.chunks("a",receipt.sessionId,replacement)).toOption.exists(_.chunks.nonEmpty)
    assertEquals((retired,preserved),(Some("indexed-view-retired"),true))
    assertEquals(f.reindex.status("a",id),ReindexStatusResult(id,plan.targetProfile,1,0,1,0,0))
  }}
  on(StorePart.UnchangedEpochCohort,StorePart.BulkRetry,StorePart.OwnerRebuild)("MR.R7 (A3.1): an owner's mass retry and a renewed job that fails retire nothing: the published generation of the renewed session, the generation before it and those of another session of the owner read by their pins, and nothing is left for retirement; the publication by the renewed job's run then retires every earlier generation of its session and none of the other session's; a later publication of the session retires nothing more") { withArchive { f =>
    def pinned(session: UUID,view: ContentView): Either[String,Boolean] = scala.util.Try(f.chunks("a",session,view)).fold({ case error: DomainError => Left(error.code); case other => throw other },read => Right(read.chunks.nonEmpty))
    // Another session of the owner, published.
    val other=f.archive.ingest("a",Fixtures.snapshot())
    publish(f.archive); val otherView=f.archive.session("a",other.sessionId).view
    // The session that is renewed: published twice, the second time by a run that the owner's retry began.
    val request=Fixtures.snapshot(); val receipt=f.archive.ingest("a",request)
    publish(f.archive); val oldest=f.archive.session("a",receipt.sessionId).view
    f.retry(receipt.jobId)
    publish(f.archive); val previous=f.archive.session("a",receipt.sessionId).view
    assert(oldest!=previous)
    val left=f.retirements
    def nothingRetired(clue: String): Unit =
      assertEquals((List(oldest,previous).map(pinned(receipt.sessionId,_)),pinned(other.sessionId,otherView),f.archive.session("a",receipt.sessionId).view,f.retirements),(List.fill(2)(Right(true)),Right(true),previous,left),clue)
    f.plant(receipt.jobId)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(UnmatchedDecision.code)))
    val applied=f.massRetry("a")
    assertEquals((applied.counts.renewed,f.reindex.status("a",applied.requestId)),(1L,ReindexStatusResult(applied.requestId,applied.targetProfile,1,0,0,0,1)))
    nothingRetired("after the apply")
    // The renewed job runs and fails for good.
    f.plant(receipt.jobId)(_.copy(attempts=Jobs.attemptLimit-1))
    val failing=f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),300).get
    assertEquals(failing.jobId,receipt.jobId)
    nothingRetired("while the renewed job runs")
    f.archive.fail(failing,AnnotationAttempts.exhaustedCode,IndexingStage.Annotation)
    assertEquals(f.reindex.status("a",applied.requestId),ReindexStatusResult(applied.requestId,applied.targetProfile,1,0,0,1,0))
    nothingRetired("after the renewed job failed")
    // Queued again with its run, it publishes.
    assertEquals(f.retryFailed("a"),1L)
    nothingRetired("queued again")
    val member=publish(f.archive)
    assertEquals((member.jobId,member.runId),(receipt.jobId,failing.runId))
    val replacement=f.archive.session("a",receipt.sessionId).view
    assertEquals(f.reindex.status("a",applied.requestId),ReindexStatusResult(applied.requestId,applied.targetProfile,1,1,0,0,0))
    assertEquals((List(oldest,previous).map(pinned(receipt.sessionId,_)),pinned(receipt.sessionId,replacement),pinned(other.sessionId,otherView)),
      (List.fill(2)(Left("indexed-view-retired")),Right(true),Right(true)),"every earlier generation of the renewed session, and none of another session")
    // A later revision's publication: the retirement was fulfilled once.
    f.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    publish(f.archive)
    assertEquals((pinned(receipt.sessionId,replacement),pinned(other.sessionId,otherView),f.reindex.status("a",applied.requestId)),(Right(true),Right(true),ReindexStatusResult(applied.requestId,applied.targetProfile,1,1,0,0,0)))
  }}

  // ---- Two members of one session at one target epoch ----
  // A rebuild never makes that state: it moves its owner's target epoch and gives a session one member. An owner's
  // mass retry moves no epoch, so a second one of a session that an earlier one renewed gives the session a second
  // member at the same epoch. Completion is of the exact job and run; retirement is of the session, fulfilled once
  // for every member that waits for it, by whichever job publishes (specification of the mass retry, A3.1).
  private val (reads,retired): (Either[String,Boolean],Either[String,Boolean])=(Right(true),Left("indexed-view-retired"))
  /** What a reader of the owner's session is answered by the exact pin of `view`: that it holds chunks, or the code of the refusal. */
  private def pin(f: ContractStore,session: UUID,view: ContentView): Either[String,Boolean] =
    scala.util.Try(f.chunks("a",session,view)).fold({ case error: DomainError => Left(error.code); case other => throw other },read => Right(read.chunks.nonEmpty))
  /** The job as a failure of the code by which a mass retry renews a job. */
  private def unmatched(f: ContractStore,job: UUID): Unit = f.plant(job)(_.copy(state=JobState.Failed,attempts=1,until=None,error=Some(UnmatchedDecision.code)))
  /** The status of a mass retry's request that renewed one job: its one member, complete, superseded or pending. */
  private def member(applied: MassRetryResult,state: String): ReindexStatusResult = {
    def count(of: String): Long = if(state==of) 1L else 0L
    ReindexStatusResult(applied.requestId,applied.targetProfile,1,count("complete"),count("superseded"),count("failed"),count("pending"))
  }
  private def status(f: ContractStore,applied: MassRetryResult): ReindexStatusResult = f.reindex.status("a",applied.requestId)

  on(StorePart.UnchangedEpochCohort,StorePart.OwnerRebuild)("MR.R7, MR.R15 (A3.1), two members of one session at one target epoch, the first fulfilled: a session whose renewed job published, and whose job of a later revision then fails as the renewed kind fails, is renewed again by a second mass retry under the owner's unchanged target; the second apply retires nothing and leaves the first request as it was; the publication by the second member's own run completes that member, retires the generation that the first member's run published and none of another session, and leaves the first member complete; a later publication of the session retires nothing more") { withArchive { f =>
    val other=f.archive.ingest("a",Fixtures.snapshot())
    publish(f.archive); val otherView=f.archive.session("a",other.sessionId).view
    val request=Fixtures.snapshot(); val receipt=f.archive.ingest("a",request)
    val initial=publish(f.archive); val oldest=f.archive.session("a",receipt.sessionId).view
    def views: (ContentView,Either[String,Boolean]) = (f.archive.session("a",receipt.sessionId).view,pin(f,other.sessionId,otherView))
    // The first mass retry, and the publication by its member's run.
    unmatched(f,receipt.jobId)
    val first=f.massRetry("a")
    assertEquals((first.counts.renewed,status(f,first)),(1L,member(first,"pending")))
    val firstMember=publish(f.archive); val renewed=f.archive.session("a",receipt.sessionId).view
    assertEquals((firstMember.jobId,status(f,first),List(oldest,renewed).map(pin(f,receipt.sessionId,_))),(receipt.jobId,member(first,"complete"),List(retired,reads)))
    // The session's next revision: its job fails as the first did, and the owner applies the mass retry again.
    val later=f.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    unmatched(f,later.jobId)
    val second=f.massRetry("a")
    assert(second.requestId!=first.requestId)
    assertEquals((second.counts.renewed,second.counts.requeued,status(f,second),status(f,first)),(1L,0L,member(second,"pending"),member(first,"complete")))
    assertEquals((List(oldest,renewed).map(pin(f,receipt.sessionId,_)),views),(List(retired,reads),(renewed,reads)),"the second apply retires nothing")
    // The second member's own run publishes.
    val secondMember=publish(f.archive); val latest=f.archive.session("a",receipt.sessionId).view
    assertEquals(((secondMember.jobId,secondMember.revision),List(firstMember,secondMember).map(claim => (claim.profile,claim.targetEpoch))),((later.jobId,2),List.fill(2)((initial.profile,initial.targetEpoch))),
      "the second member's own job, and both members under the target that the owner had at first")
    assertEquals((status(f,second),status(f,first)),(member(second,"complete"),member(first,"complete")),"the second member is completed by its own job's publication, and the first stays complete")
    assertEquals((List(oldest,renewed,latest).map(pin(f,receipt.sessionId,_)),views),(List(retired,retired,reads),(latest,reads)),"the generation of the first member's run is retired, and none of another session")
    // A later revision's publication: each retirement was fulfilled once.
    f.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=2))
    publish(f.archive); val further=f.archive.session("a",receipt.sessionId).view
    assert(further!=latest)
    assertEquals((List(latest,further).map(pin(f,receipt.sessionId,_)),pin(f,other.sessionId,otherView),status(f,second),status(f,first)),(List(reads,reads),reads,member(second,"complete"),member(first,"complete")))
  }}
  on(StorePart.UnchangedEpochCohort,StorePart.OwnerRebuild)("MR.R7, MR.R15 (A3.1), two members of one session at one target epoch, neither fulfilled: a session whose renewed job still waits gets a later revision, whose job fails as the renewed kind fails and is renewed by a second mass retry under the owner's unchanged target; the first request counts its member superseded, and the second apply retires nothing; the publication by the second member's own run completes that member, leaves the first superseded and retires every earlier generation of the session and none of another session, which fulfils the retirement of both members: a later publication of the session retires nothing more") { withArchive { f =>
    val other=f.archive.ingest("a",Fixtures.snapshot())
    publish(f.archive); val otherView=f.archive.session("a",other.sessionId).view
    // The session: published twice, the second time by a run that the owner's retry began.
    val request=Fixtures.snapshot(); val receipt=f.archive.ingest("a",request)
    val initial=publish(f.archive); val oldest=f.archive.session("a",receipt.sessionId).view
    f.retry(receipt.jobId)
    publish(f.archive); val previous=f.archive.session("a",receipt.sessionId).view
    assert(oldest!=previous)
    def views: (ContentView,Either[String,Boolean]) = (f.archive.session("a",receipt.sessionId).view,pin(f,other.sessionId,otherView))
    // The first mass retry; its member waits.
    unmatched(f,receipt.jobId)
    val first=f.massRetry("a")
    assertEquals((first.counts.renewed,status(f,first)),(1L,member(first,"pending")))
    // The session's next revision: its job fails as the first did, and the owner applies the mass retry again.
    val later=f.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assertEquals(status(f,first),member(first,"superseded"),"a member that waits under a newer head")
    unmatched(f,later.jobId)
    val second=f.massRetry("a")
    assert(second.requestId!=first.requestId)
    assertEquals((second.counts.renewed,second.counts.requeued,status(f,second),status(f,first)),(1L,0L,member(second,"pending"),member(first,"superseded")))
    assertEquals((List(oldest,previous).map(pin(f,receipt.sessionId,_)),views),(List(reads,reads),(previous,reads)),"neither apply retires anything")
    // The second member's own run publishes: the one publication that both members waited for.
    val secondMember=publish(f.archive); val latest=f.archive.session("a",receipt.sessionId).view
    assertEquals(((secondMember.jobId,secondMember.revision),(secondMember.profile,secondMember.targetEpoch)),((later.jobId,2),(initial.profile,initial.targetEpoch)),
      "the second member's own job, under the target that the owner had at first")
    assertEquals((status(f,second),status(f,first)),(member(second,"complete"),member(first,"superseded")),"the second member is completed by its own job's publication; the first is none of that job's")
    assertEquals((List(oldest,previous,latest).map(pin(f,receipt.sessionId,_)),views),(List(retired,retired,reads),(latest,reads)),"every earlier generation of the session, and none of another session")
    // A later revision's publication: the retirement of both members was fulfilled by that one publication.
    f.archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=2))
    publish(f.archive); val further=f.archive.session("a",receipt.sessionId).view
    assert(further!=latest)
    assertEquals((List(latest,further).map(pin(f,receipt.sessionId,_)),pin(f,other.sessionId,otherView),status(f,second),status(f,first)),(List(reads,reads),reads,member(second,"complete"),member(first,"superseded")))
  }}
}
class DummyRebuildRetirementTest extends RebuildRetirementContract(MemoryAdapter)
class PostgresRebuildRetirementTest extends RebuildRetirementContract(PostgresAdapter)
/** The same on a space of the form `text` (SV.R26): a rebuild's retirement deletes the chunks, whose references go
  * with them. */
class PostgresPieceRebuildRetirementTest extends RebuildRetirementContract(new PostgresFormAdapter(SpaceForm.Piece))
