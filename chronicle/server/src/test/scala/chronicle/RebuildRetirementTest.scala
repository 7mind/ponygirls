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
  test("GoodCommunication: superseded captured revision fulfills retirement once, preserving later ordinary current-policy history") { withArchive { f =>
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
  on(StorePart.UnchangedEpochCohort)("MR.R7 (A3.1): an owner's mass retry and a renewed job that fails retire nothing: the published generation of the renewed session, the generation before it and those of another session of the owner read by their pins, and nothing is left for retirement; the publication by the renewed job's run then retires every earlier generation of its session and none of the other session's; a later publication of the session retires nothing more") { withArchive { f =>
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
}
class DummyRebuildRetirementTest extends RebuildRetirementContract(MemoryAdapter)
class PostgresRebuildRetirementTest extends RebuildRetirementContract(PostgresAdapter)
/** The same on a space of the form `text` (SV.R26): a rebuild's retirement deletes the chunks, whose references go
  * with them. */
class PostgresPieceRebuildRetirementTest extends RebuildRetirementContract(new PostgresFormAdapter(SpaceForm.Piece))
