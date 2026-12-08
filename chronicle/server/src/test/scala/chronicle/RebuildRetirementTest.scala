package chronicle

import chronicle.api.*
import java.util.UUID

abstract class RebuildRetirementContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  protected def withArchive(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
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
}
class DummyRebuildRetirementTest extends RebuildRetirementContract(MemoryAdapter)
class PostgresRebuildRetirementTest extends RebuildRetirementContract(PostgresAdapter)
/** The same on a space of the form `text` (SV.R26): a rebuild's retirement deletes the chunks, whose references go
  * with them. */
class PostgresPieceRebuildRetirementTest extends RebuildRetirementContract(new PostgresFormAdapter(SpaceForm.Piece))
