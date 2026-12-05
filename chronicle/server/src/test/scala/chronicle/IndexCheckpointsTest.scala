package chronicle

import chronicle.api.*
import io.circe.Json
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Using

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
  // The read of a reference where a second embedding space is registered
  // (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R12), for a key that carries no content hash.
  // The references are those that the port's lookup records, under a content hash that the case gives two inputs, so
  // both stores reach the states. A reference to a decision of another profile is the PostgreSQL leg's, written by SQL.
  // A case of the stores with publications: the others register no second space that acts.
  for(second <- List(false,true))
  on(StorePart.Content,StorePart.Jobs,StorePart.Publications)(s"a reference read with a key that carries no content hash: ${if(second) "where a second embedding space of the claim's annotation identity is registered, it answers the named decision only when that was accepted for the key's input, and is an internal fault otherwise" else "where no second embedding space is registered, it answers the named decision whatever input that was accepted for, as before"}") { withFixture { f =>
    // A store that was started under another embedding space of its annotation identity and then under its own again
    // has both spaces registered.
    if(second) {
      f.lifecycle.start(f.declaration(f.config.copy(embedding=f.config.embedding.copy(revision="another-space"))),_ => ())
      f.lifecycle.start(f.declaration(f.config),_ => ())
    }
    val (input,another)=(Json.fromString("the window's input"),Json.fromString("another input"))
    def decision(of: Claim,window: Int,input: Json): CheckpointKey = IndexCheckpoints.key(of,IndexingStage.Annotation,window,0,ProblemPassages.identity,input)
    def content(window: Int): Option[String] = Some(IndexCheckpoints.hash(Json.arr(Json.fromString("one content"),Json.fromInt(window))))
    def accepted(window: Int): Json = Json.obj("accepted"->Json.fromInt(window))
    // The earlier run accepts window 0 for the input and window 1 for another input, each under a content hash that
    // the next run's key of the input carries too.
    val first=f.archive.ingest("a",Fixtures.snapshot()); val earlier=claim(f)
    f.archive.checkpoint(earlier,decision(earlier,0,input).copy(contentHash=content(0)),accepted(0))
    f.archive.checkpoint(earlier,decision(earlier,1,another).copy(contentHash=content(1)),accepted(1))
    expire(f)
    f.archive.ingest("a",Fixtures.snapshot().copy(source=f.headSnapshot("a",first.sessionId).source,expectedRevision=1))
    val next=claim(f)
    (0 to 1).foreach(window => assertEquals(f.archive.windowWork(next,decision(next,window,input).copy(contentHash=content(window))),Some(WindowWork.Reused(accepted(window)))))
    assertEquals(f.references(next.jobId),Map((IndexingStage.Annotation,0,0)->(first.jobId,0,0),(IndexingStage.Annotation,1,0)->(first.jobId,1,0)))
    // By its content hash each reference reads, in either state.
    (0 to 1).foreach(window => assertEquals(f.archive.checkpoint(next,decision(next,window,input).copy(contentHash=content(window))),Some(accepted(window))))
    assertEquals(f.archive.checkpoint(next,decision(next,0,input)),Some(accepted(0)))
    if(second) assertEquals(intercept[DomainError](f.archive.checkpoint(next,decision(next,1,input))).code,"internal")
    else assertEquals(f.archive.checkpoint(next,decision(next,1,input)),Some(accepted(1)))
  }}
}
/** The contract in memory, and what is of the key alone. */
final class DummyIndexCheckpointsTest extends IndexCheckpointsContract(MemoryAdapter) {
  test("a key's text form holds nothing of the input it was made from, a copy carries that input, and two keys of equal coordinates and hashes are equal whatever input each carries") {
    val text="the text of a window, which no line that names a key may hold"
    val key=IndexCheckpoints.key(UUID.randomUUID(),"profile",UUID.randomUUID(),"digest",IndexingStage.Annotation,1,0,ProblemPassages.identity,Json.arr(Json.fromString(text)))
    assertEquals(key.toString,s"CheckpointKey(Annotation,1,0,${key.inputHash},None)")
    val decision=key.copy(contentHash=Some(IndexCheckpoints.hash(Json.fromString("one content"))))
    assertEquals((decision.input,decision.inputHash),(key.input,key.inputHash))
    assertEquals(decision.toString,s"CheckpointKey(Annotation,1,0,${key.inputHash},${decision.contentHash})")
    List(key,decision).foreach(named => assert(!named.toString.contains(text),named.toString))
    val other=new CheckpointKey(key.stage,key.window,key.part,key.inputHash,key.contentHash,Json.fromString("another input"))
    assert(other.input!=key.input)
    assertEquals(other,key); assertEquals(other.hashCode,key.hashCode); assertEquals(Set(other,key).size,1)
  }
}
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

  // The read of a reference and the rule that verifies a stored decision
  // (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R10, U7.R12), by states that only
  // PostgreSQL has here: decisions that jobs of other profiles accepted, each under a claim of a process of that
  // profile's configuration, and references to them, written by SQL as a run records one.
  private val lease=300
  private val (input,another)=(Json.fromString("the window's input"),Json.fromString("the window's input."))
  private def accepted(label: String): Json = Json.obj("accepted"->Json.fromString(label))
  /** A decision's key without a content hash, as a release before content hashes stored every decision. */
  private def plain(of: Claim,window: Int,input: Json): CheckpointKey = IndexCheckpoints.annotation(of,window,input).copy(contentHash=None)
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(run)
  /** The archive of a process of `of` on the store's database, as a deployment of that configuration has one beside
    * the store's: on a pool of its own, its profile registered by the registration's own statements. No start of it
    * is made. */
  private def process[A](store: PostgresStore,of: Config)(use: PostgresArchive => A): A = {
    val catalog=IndexProfileCatalog.current(of)
    store.db.transaction(catalog.register)
    Using.resource(new Database(of,catalog))(db => use(new PostgresArchive(db,of)))
  }
  /** One session of owner `a` whose revisions are indexed under several profiles, a job each. */
  private final class Scene(store: PostgresStore) {
    val fixture: Config = store.config
    /** The fixture's configuration on another embedding space of its annotation identity, and on its embedding space
      * under another annotation identity. */
    val space: Config = fixture.copy(embedding=fixture.embedding.copy(revision="another-space"))
    val identity: Config = fixture.copy(annotation=fixture.annotation.copy(model="another-annotation-model"))
    private var head=Option.empty[IngestReceipt]
    /** The session's next revision as a job of `of`'s profile: the owner's target moved to that profile, the leases of
      * the earlier claims ended, the revision ingested and its job claimed by a process of `of`, and `work` done under
      * the claim. */
    def job(of: Config)(work: (PostgresArchive,Claim) => Unit): Claim = process(store,of) { archive =>
      store.retarget("a",of.profile); store.advance((lease+1).seconds)
      val request=head.fold(Fixtures.snapshot())(receipt => Fixtures.snapshot().copy(source=store.headSnapshot("a",receipt.sessionId).source,expectedRevision=receipt.revision))
      val receipt=archive.ingest("a",request); head=Some(receipt)
      val claim=archive.claim(Set(of.profile),ClaimScope.Owner("a"),lease).getOrElse(fail("no job to claim"))
      assertEquals((claim.jobId,claim.profile,claim.revision),(receipt.jobId,of.profile,receipt.revision))
      work(archive,claim); claim
    }
  }
  /** A reference of `reader`'s run at `window`, as a run records one for `input`: the reader's own input hash for the
    * input, and the coordinates and the output hash of the decision of `named`'s run at window `at`. */
  private def refer(db: Database,reader: Claim,window: Int,named: Claim,at: Int): Unit = db.transaction { c =>
    assertEquals(Sql.exec(c,"""INSERT INTO ch_index_checkpoint_refs(job_id,run_id,stage,window_ordinal,part,input_hash,source_job,source_run,source_stage,source_window,source_part,output_hash)
      SELECT ?,?,'Annotation',?,0,?,k.job_id,k.run_id,k.stage,k.window_ordinal,k.part,k.output_hash FROM ch_index_checkpoints k
      WHERE k.job_id=? AND k.run_id=? AND k.stage='Annotation' AND k.window_ordinal=? AND k.part=0""",
      reader.jobId,reader.runId,window,IndexCheckpoints.annotation(reader,window,input).inputHash,named.jobId,named.runId,at),1)
  }
  private def secondSpace(db: Database,profile: String): Boolean = db.transaction(PublishedDecisions.secondSpace(_,profile))

  test("where a second embedding space of the claim's annotation identity is registered, a run's reference reads when the decision it names was accepted for the window's input by a job of the claim's session and annotation identity, of the claim's profile or of another, with a content hash or without; a named decision that was accepted for another input, by a job of another annotation identity or by a job of another session is an internal fault") { database { store =>
    val scene=new Scene(store); import scene.{fixture,space,identity}
    // A job of another session accepts a decision for the input, and is done.
    val elsewhere={
      store.archive.ingest("a",Fixtures.snapshot())
      val claim=store.archive.claim(Set(fixture.profile),ClaimScope.Owner("a"),lease).getOrElse(fail("no job to claim"))
      store.archive.checkpoint(claim,plain(claim,0,input),accepted("another session")); assert(store.archive.publish(claim,Nil)); claim
    }
    val own=scene.job(fixture) { (archive,claim) =>
      archive.checkpoint(claim,IndexCheckpoints.annotation(claim,0,input),accepted("own profile, with a content hash"))
      archive.checkpoint(claim,plain(claim,1,input),accepted("own profile, without a content hash"))
      archive.checkpoint(claim,IndexCheckpoints.annotation(claim,2,another),accepted("own profile, another input"))
    }
    val other=scene.job(space) { (archive,claim) =>
      archive.checkpoint(claim,IndexCheckpoints.annotation(claim,0,input),accepted("another profile, with a content hash"))
      archive.checkpoint(claim,plain(claim,1,input),accepted("another profile, without a content hash"))
      archive.checkpoint(claim,IndexCheckpoints.annotation(claim,2,another),accepted("another profile, another input, with a content hash"))
      archive.checkpoint(claim,plain(claim,3,another),accepted("another profile, another input, without a content hash"))
    }
    val foreign=scene.job(identity)((archive,claim) => archive.checkpoint(claim,IndexCheckpoints.annotation(claim,0,input),accepted("another annotation identity")))
    val reader=scene.job(fixture)((_,_) => ())
    assert(secondSpace(store.db,reader.profile))
    // Each window of the reader's run holds a reference for the input: the decision it names, and what the read answers.
    val references=List[(Claim,Int,Option[String])](
      (own,0,Some("own profile, with a content hash")),
      (own,1,Some("own profile, without a content hash")),
      (other,0,Some("another profile, with a content hash")),
      (other,1,Some("another profile, without a content hash")),
      (other,2,None),
      (other,3,None),
      (own,2,None),
      (foreign,0,None),
      (elsewhere,0,None))
    references.zipWithIndex.foreach { case ((named,at,_),window) => refer(store.db,reader,window,named,at) }
    references.zipWithIndex.foreach { case ((_,_,answer),window) =>
      val read=try Right(store.postgres.checkpoint(reader,IndexCheckpoints.annotation(reader,window,input))) catch { case refused: DomainError => Left(refused.code) }
      assertEquals(read,answer.fold[Either[String,Option[Json]]](Left("internal"))(label => Right(Some(accepted(label)))),s"window $window")
    }
    // A reference whose own input hash is of another input is the mismatch it was before, whatever it names.
    intercept[CheckpointInputMismatch](store.postgres.checkpoint(reader,IndexCheckpoints.annotation(reader,2,another)))
  }}

  test("where no second embedding space of the claim's annotation identity is registered, a reference to a decision of the claim's profile without a content hash is an internal fault although the decision was accepted for the window's input, as in the release before; a second profile of the annotation identity on the same space, and a profile of another annotation identity, change nothing; once a second space is registered the same reference reads") { database { store =>
    val scene=new Scene(store); import scene.{fixture,space,identity}
    val earlier=scene.job(fixture)((archive,claim) => archive.checkpoint(claim,plain(claim,0,input),accepted("without a content hash")))
    val reader=scene.job(fixture)((_,_) => ())
    refer(store.db,reader,0,earlier,0)
    def read(): Option[Json] = store.postgres.checkpoint(reader,IndexCheckpoints.annotation(reader,0,input))
    assert(!secondSpace(store.db,reader.profile))
    assertEquals(intercept[DomainError](read()).code,"internal")
    // The schema permits a second profile of one policy and descriptor on one space; no writer makes one.
    store.db.transaction(c => assertEquals(Sql.exec(c,"INSERT INTO ch_index_profiles(profile,embedding_space,policy,descriptor) SELECT 'a-second-profile-of-the-space',embedding_space,policy,descriptor FROM ch_index_profiles WHERE profile=?",reader.profile),1))
    store.db.transaction(IndexProfileCatalog.current(identity).register)
    assert(!secondSpace(store.db,reader.profile) && !secondSpace(store.db,identity.profile) && !secondSpace(store.db,"a-second-profile-of-the-space") && !secondSpace(store.db,"no such profile"))
    assertEquals(intercept[DomainError](read()).code,"internal")
    store.db.transaction(IndexProfileCatalog.current(space).register)
    assert(secondSpace(store.db,reader.profile) && secondSpace(store.db,space.profile) && secondSpace(store.db,"a-second-profile-of-the-space") && !secondSpace(store.db,identity.profile))
    assertEquals(read(),Some(accepted("without a content hash")))
  }}

  for(layout <- List(RevisionLayoutPolicy.Epochs,RevisionLayoutPolicy.Legacy))
  test(s"the input hash computed for a stored run from its job's stored rows is the one that the run's own claim computed for the same window, of a revision stored ${if(layout==RevisionLayoutPolicy.Epochs) "in an epoch" else "whole"}; a stored decision is verified for the input it was accepted for, under a claim of its session and annotation identity, and for nothing else") { database { store =>
    val fixture=store.config; val archive=new PostgresArchive(store.db,fixture,layout)
    archive.ingest("a",Fixtures.snapshot())
    val claim=archive.claim(Set(fixture.profile),ClaimScope.Owner("a"),lease).getOrElse(fail("no job to claim"))
    val (run,profile,binding,digest,epoch)=store.db.transaction(c => Sql.one(c,"""SELECT j.run_id,j.profile,r.binding_id,coalesce(r.envelope->>'digest',r.snapshot->>'digest'),r.epoch IS NOT NULL
      FROM ch_jobs j JOIN ch_revisions r ON r.session_id=j.session_id AND r.revision=j.revision WHERE j.id=?""",claim.jobId)(r => (r.getObject(1,classOf[UUID]),r.getString(2),r.getObject(3,classOf[UUID]),r.getString(4),r.getBoolean(5)))).get
    assertEquals(epoch,layout==RevisionLayoutPolicy.Epochs)
    // The key function called both ways.
    val own=IndexCheckpoints.annotation(claim,2,input)
    assertEquals(IndexCheckpoints.key(run,profile,binding,digest,IndexingStage.Annotation,2,0,ProblemPassages.identity,input),own.copy(contentHash=None))
    assertEquals(PublishedDecisions.inputHash(run,profile,binding,digest,2,input),own.inputHash)
    archive.checkpoint(claim,own,value)
    val stored=store.db.transaction(c => Sql.one(c,"SELECT input_hash FROM ch_index_checkpoints WHERE job_id=? AND run_id=? AND stage='Annotation' AND window_ordinal=2 AND part=0",claim.jobId,claim.runId)(_.getString(1))).get
    assertEquals(stored,own.inputHash)
    val decision=PublishedDecisions.Stored(claim.jobId,claim.runId,2,stored)
    def verified(of: Claim,named: PublishedDecisions.Stored,input: Json): Boolean = store.db.transaction(PublishedDecisions.verified(_,of,named,input))
    val space=IndexProfileCatalog.current(fixture.copy(embedding=fixture.embedding.copy(revision="another-space")))
    val identity=IndexProfileCatalog.current(fixture.copy(annotation=fixture.annotation.copy(model="another-annotation-model")))
    store.db.transaction { c => space.register(c); identity.register(c) }
    assert(verified(claim,decision,input))
    assert(verified(claim.copy(profile=space.preferred.profile),decision,input),"a claim of another embedding space of the decision's annotation identity")
    assert(!verified(claim,decision,another),"another input")
    assert(!verified(claim,decision.copy(run=UUID.randomUUID()),input),"a row of another run with this run's hash")
    assert(!verified(claim,decision.copy(job=UUID.randomUUID()),input),"no such job")
    assert(!verified(claim.copy(sessionId=UUID.randomUUID()),decision,input),"a claim of another session")
    assert(!verified(claim.copy(profile=identity.preferred.profile),decision,input),"a claim of another annotation identity")
    assert(!verified(claim.copy(profile="no such profile"),decision,input),"a claim of a profile that is not registered")
  }}
}
final class ClickHouseIndexCheckpointsTest extends IndexCheckpointsContract(chronicle.storage.clickhouse.ClickHouseAdapter)
