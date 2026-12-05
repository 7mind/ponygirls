package chronicle

import chronicle.api.*
import io.circe.Json
import java.util.UUID
import scala.concurrent.duration.*

// Specified behavioral contract: small durable accepted-work store, not a simulated transaction engine.
abstract class IndexCheckpointsContract(adapter: StoreAdapter) extends munit.FunSuite {
  override val munitTimeout=adapter.caseBound(super.munitTimeout)
  /** A case that needs these parts of its store: a case of the stores that have them (StorePart). */
  private def on(needed: StorePart*)(name: String)(body: => Any)(using munit.Location): Unit = if(adapter.has(needed*)) test(name)(body)
  def withFixture(run: ContractStore => Unit): Unit = adapter.store(Fixtures.config())(run)
  protected val value=Json.obj("accepted"->Json.fromString("synthetic"))
  private def key(claim: Claim): CheckpointKey = IndexCheckpoints.key(claim,IndexingStage.Annotation,0,0,"synthetic-policy",Json.fromString("exact input"))
  private val lease=300
  protected def claim(f: ContractStore): Claim = f.archive.claim(f.archive.knownProfiles,ClaimScope.Owner("a"),lease).get
  /** The store's time moves past the end of every lease the case's claims took. */
  protected def expire(f: ContractStore): Unit = f.advance((lease+1).seconds)
  // Regression hypothesis: JSONB rewrites numeric lexemes; accepted vector identity must survive storage.
  on(StorePart.Content,StorePart.Jobs)("BG/GoodCommunication: accepted finite vectors roundtrip scientific notation negative zero and normal floats") { withFixture { f =>
    f.archive.ingest("a",Fixtures.snapshot()); val current=claim(f)
    val selected=IndexCheckpoints.key(current,IndexingStage.Embedding,0,0,"synthetic-embedding",Json.fromString("exact slice"))
    val vectors=List(List(1e-10,-0.0,1.25),List(1e20,2.5,-3.0))
    val encoded=CheckpointJson.vectors(vectors)
    f.archive.checkpoint(current,selected,encoded)
    val restored=f.archive.checkpoint(current,selected).get
    assertEquals(CheckpointJson.vectors(restored),vectors)
    assertEquals(CheckpointJson.vectors(restored).map(_.map(java.lang.Double.doubleToRawLongBits)),vectors.map(_.map(java.lang.Double.doubleToRawLongBits)))
    f.archive.checkpoint(current,selected,encoded)
  }}
  on(StorePart.Content,StorePart.Jobs)("an embedding part's key carries no content hash, a decision's does") { withFixture { f =>
    f.archive.ingest("a",Fixtures.snapshot()); val current=claim(f)
    val batch=Fragments.split(current.messages.decoded)
    assert(batch.nonEmpty)
    // The key of the coordinates and the exact input alone, as before: no store takes another run's work for it.
    assertEquals(IndexCheckpoints.embedding(current,3,1,"synthetic-space",batch),IndexCheckpoints.key(current,IndexingStage.Embedding,3,1,"synthetic-space",CheckpointJson.chunks(batch)))
    assertEquals(IndexCheckpoints.embedding(current,3,1,"synthetic-space",batch).contentHash,None)
    val input=Json.fromString("exact input")
    val decision=IndexCheckpoints.annotation(current,3,input)
    assertEquals(decision.copy(contentHash=None),IndexCheckpoints.key(current,IndexingStage.Annotation,3,0,ProblemPassages.identity,input))
    assert(decision.contentHash.exists(_.matches("[0-9a-f]{64}")),decision.toString)
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("BG/GoodCommunication: immutable accepted output survives automatic retry and fence changes in one run") { withFixture { f =>
    f.archive.ingest("a",Fixtures.snapshot()); val first=claim(f); val selected=key(first)
    assertEquals(f.archive.checkpoint(first,selected),None)
    f.archive.checkpoint(first,selected,value); f.archive.checkpoint(first,selected,value)
    f.archive.fail(first,"model-timeout",IndexingStage.Embedding)
    assertEquals(f.failureStage(first.jobId),Some(IndexingStage.Embedding))
    val next=claim(f); assertEquals(next.runId,first.runId); assert(next.fence>first.fence)
    assertEquals(f.failureStage(first.jobId),Some(IndexingStage.Embedding),"queued/running failure context is historical, not the current stage")
    assertEquals(f.archive.checkpoint(next,key(next)),Some(value))
    List(first,next.copy(owner="b"),next.copy(runId=UUID.randomUUID()),next.copy(targetEpoch=next.targetEpoch+1),next.copy(profile="unknown"),next.copy(fence=next.fence+1),next.copy(revision=99),next.copy(snapshot=next.snapshot.copy(redacted = !next.snapshot.redacted))).foreach { stale =>
      assertEquals(intercept[DomainError](f.archive.checkpoint(stale,selected)).code,"stale-claim")
      assertEquals(intercept[DomainError](f.archive.checkpoint(stale,selected,value)).code,"stale-claim")
      assert(!f.archive.publish(stale,Nil))
    }
    assertEquals(intercept[DomainError](f.archive.checkpoint(next,selected.copy(inputHash=Wire.hash("wrong input")))).code,"internal")
    assertEquals(intercept[DomainError](f.archive.checkpoint(next,selected,Json.Null)).code,"internal")
    assertEquals(f.archive.checkpoint(next,selected),Some(value))
  }}
  on(StorePart.Content,StorePart.Jobs)("BG/GoodCommunication: only the current fence discards one window's accepted work of one stage, idempotently") { withFixture { f =>
    f.archive.ingest("a",Fixtures.snapshot()); val first=claim(f)
    def part(window: Int,part: Int): CheckpointKey = IndexCheckpoints.key(first,IndexingStage.Embedding,window,part,"synthetic-embedding",Json.fromString(s"slice $window $part"))
    val stored=List(key(first),part(0,0),part(0,1),part(1,0)); stored.foreach(f.archive.checkpoint(first,_,value))
    expire(f); val next=claim(f); assertEquals(next.runId,first.runId)
    assertEquals(intercept[DomainError](f.archive.discardCheckpoints(first,IndexingStage.Embedding,0)).code,"stale-claim")
    assertEquals(stored.map(f.archive.checkpoint(next,_)),List.fill(4)(Some(value)),"a stale worker changes nothing")
    assertEquals(f.archive.discardCheckpoints(next,IndexingStage.Embedding,0),2)
    assertEquals(f.archive.discardCheckpoints(next,IndexingStage.Embedding,0),0)
    assertEquals(stored.map(f.archive.checkpoint(next,_)),List(Some(value),None,None,Some(value)))
  }}
  on(StorePart.Content,StorePart.Jobs)("BG/GoodCommunication: expired lease is denial, later reclaim reuses accepted work without extending old authority") { withFixture { f =>
    f.archive.ingest("a",Fixtures.snapshot()); val first=claim(f); f.archive.checkpoint(first,key(first),value)
    expire(f)
    assertEquals(intercept[DomainError](f.archive.checkpoint(first,key(first))).code,"stale-claim")
    assertEquals(intercept[DomainError](f.archive.checkpoint(first,key(first),value)).code,"stale-claim")
    val next=claim(f); assertEquals(next.runId,first.runId)
    assertEquals(f.archive.checkpoint(next,key(next)),Some(value))
    f.disable("a")
    assertEquals(intercept[DomainError](f.archive.checkpoint(next,key(next))).code,"stale-claim")
    assertEquals(intercept[DomainError](f.archive.checkpoint(next,key(next),value)).code,"stale-claim")
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications,StorePart.Accounts)("BG/GoodCommunication: explicit failed retry preserves accepted work, Complete recompute starts a new run") { withFixture { f =>
    val out=f.archive.ingest("a",Fixtures.snapshot()); val first=claim(f)
    f.archive.checkpoint(first,key(first),value); f.archive.fail(first,"model-timeout",IndexingStage.Annotation)
    f.retry(out.jobId); val retry=claim(f)
    assertEquals(retry.runId,first.runId); assertEquals(f.archive.checkpoint(retry,key(retry)),Some(value))
    assert(f.archive.publish(retry,Nil))
    f.retry(out.jobId); val recompute=claim(f)
    assert(recompute.runId!=retry.runId)
    assertEquals(f.archive.checkpoint(recompute,key(recompute)),None)
    assertEquals(intercept[DomainError](f.archive.checkpoint(retry,key(retry))).code,"stale-claim")
  }}
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)("BG/GoodCommunication: append supersedes checkpoint access without erasing the published pin") { withFixture { f =>
    val original=Fixtures.snapshot(); val out=f.archive.ingest("a",original); val first=claim(f)
    f.archive.checkpoint(first,key(first),value); assert(f.archive.publish(first,Nil))
    val pin=f.archive.session("a",out.sessionId).view
    f.archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    assertEquals(intercept[DomainError](f.archive.checkpoint(first,key(first))).code,"stale-claim")
    assertEquals(f.archive.session("a",out.sessionId).view,pin)
    val next=claim(f); assert(next.runId!=first.runId); assertEquals(f.archive.checkpoint(next,key(next)),None)
  }}
}
final class DummyIndexCheckpointsTest extends IndexCheckpointsContract(MemoryAdapter)
/** The contract on PostgreSQL, and the refusal that only PostgreSQL has: its lookup of another run's work is never
  * made for an embedding key (IndexCheckpoints.windowWork). */
final class PostgresIndexCheckpointsTest extends IndexCheckpointsContract(PostgresAdapter) {
  test("windowWork for an embedding key with a content hash is an internal fault and records no reference") { withFixture { f =>
    val first=f.archive.ingest("a",Fixtures.snapshot()); val earlier=claim(f)
    val content=Some(IndexCheckpoints.hash(Json.fromString("one content")))
    def key(of: Claim,stage: IndexingStage): CheckpointKey = IndexCheckpoints.key(of,stage,0,0,"synthetic-identity",Json.fromString("exact input")).copy(contentHash=content)
    // An earlier run of the source holds a decision and an embedding part under one content hash, as the release
    // before this one stored both.
    List(IndexingStage.Annotation,IndexingStage.Embedding).foreach(stage => f.archive.checkpoint(earlier,key(earlier,stage),value))
    expire(f)
    val second=f.archive.ingest("a",Fixtures.snapshot().copy(source=f.headSnapshot("a",first.sessionId).source,expectedRevision=1))
    val next=claim(f); assertEquals(next.jobId,second.jobId)
    assertEquals(intercept[DomainError](f.archive.windowWork(next,key(next,IndexingStage.Embedding))).code,"internal")
    assertEquals(f.references(next.jobId),Map.empty)
    // The lookup itself is in order: the decision of the same content is taken, and a key without a content hash is a miss.
    assertEquals(f.archive.windowWork(next,key(next,IndexingStage.Embedding).copy(contentHash=None)),None)
    assertEquals(f.archive.windowWork(next,key(next,IndexingStage.Annotation)),Some(WindowWork.Reused(value)))
    assertEquals(f.references(next.jobId),Map((IndexingStage.Annotation,0,0)->(first.jobId,0,0)))
  }}
}
final class ClickHouseIndexCheckpointsTest extends IndexCheckpointsContract(chronicle.storage.clickhouse.ClickHouseAdapter)
