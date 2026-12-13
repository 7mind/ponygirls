package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import java.util.UUID
import java.util.concurrent.{CountDownLatch,TimeUnit}
import ponygirls.retrieval.{AdoptionKey,AdoptionReading,Aggregate,CallMeasure,IndexState,ModelPair,ModelReadingsWriter,ModelsPlane,Reading,RetrievalError,Series}
import ponygirls.runtime.JdbcFailure
import scala.concurrent.duration.*
import scala.util.Using

/** The store's side of the Models view on PostgreSQL
  * (docs/drafts/20261205-0030-embedding-models/v3-chronicle-mounting-plan.md, P6 to P8; its S4): what the index's
  * probe counts and when the archive is being embedded again, against what a reader of every session is told
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R19); the probe's deadline; the admissions
  * of the view's units; the readings on Chronicle's tables; and the adoption that a start hands out. */
final class ModelMeasurementsTest extends munit.FunSuite {
  override val munitTimeout=2.minutes
  import ArchiveStateFixtures.claim
  import EmbeddingSpaceCases.{annotated,failed,headJob,space,target}
  import EmbeddingSpaceSearchCases.{near,unmatched}
  import WindowReuseFixtures.{message,request}
  private def store(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(run)
  private def measured(s: PostgresStore): ModelMeasurements = new ModelMeasurements(s.db,s.catalog.preferred,ModelReadingsWriter.ProbeDeadline,ModelsPlane.ReadDeadline)
  private def publish(s: ContractStore,taken: Claim): Unit =
    assert(s.archive.publish(taken,Fragments.split(taken.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=taken.sessionId),near))),s"the job of ${taken.sessionId} publishes")
  /** A session of `owner` of `pieces` messages, published at its head under the profile of the process of `s`: one
    * piece a message. */
  private def published(s: ContractStore,owner: String,pieces: Int): UUID = {
    val receipt=s.archive.ingest(owner,request((0 until pieces).toList.map(index => message(s"m$index",index,s"message $index about the topic"))))
    val taken=claim(s,owner)
    assertEquals(taken.jobId,receipt.jobId,"the owner's one claimable job")
    publish(s,taken); receipt.sessionId
  }
  /** The session's next revision, one message more, ingested by the process of `s`. */
  private def appended(s: ContractStore,owner: String,session: UUID): IngestReceipt = {
    val head=s.headSnapshot(owner,session)
    s.archive.ingest(owner,request(head.messages:+message(s"m${head.messages.size}",head.messages.size,"one message more about the topic"),Some(head.source),s.archive.session(owner,session).revision))
  }
  /** The reader of every session of a case: the owner `a`, with whom the other owners share. */
  private val everyone="a"
  /** What the process of `s` counts of the archive at one moment, each class as its sessions and their pieces: the
    * sessions are what the search tells a reader of every session and what U7.R19's statement counts for that
    * reader; the archive is being embedded again exactly while a session is pending; and the probe answers the
    * pieces. */
  private def held(s: PostgresStore,clue: String)(embedded: (Int,Int),pending: (Int,Int),waiting: (Int,Int)): Unit = {
    val deployment=s.catalog.preferred
    val (archive,visible,rebuilding)=s.db.transaction(c => (IndexProfiles.archive(c,s.db.indexingDefaultEnabled,deployment),IndexProfiles.visible(c,everyone,s.postgres,deployment),
      IndexProfiles.rebuilding(c,s.db.indexingDefaultEnabled,deployment)))
    assertEquals(archive.sessions,EmbeddingProgress(embedded._1,pending._1,waiting._1),s"$clue: the sessions")
    assertEquals(s.search.embeddingProgress(everyone),archive.sessions,s"$clue: the three counts of a reader of every session")
    assertEquals((visible.unknown,visible.progress),(false,archive.sessions),s"$clue: U7.R19's statement for a reader of every session")
    assertEquals(archive.pieces,EmbeddingProgress(embedded._2,pending._2,waiting._2),s"$clue: the pieces")
    assertEquals(rebuilding,pending._1>0,s"$clue: embedded again exactly while a session is pending")
    val measurements=measured(s)
    assertEquals(measurements.rebuilding.unsafeRunSync(),rebuilding,clue)
    assertEquals(measurements.probe.state.unsafeRunSync(),Some(IndexState(embedded._2+pending._2+waiting._2,embedded._2,pending._2,waiting._2)),s"$clue: the probe")
  }

  test("the index is counted in the pieces of the published sessions that it shows some reader, in U7.R19's three classes; their sessions are a reader of every session's three counts; the archive is being embedded again exactly while one is pending") { store { s =>
    val own=List(published(s,"a",1),published(s,"a",2)); val shared=published(s,"b",3); published(s,"c",4)
    s.share("b",everyone); s.share("c",everyone)
    held(s,"before the change")((4,10),(0,0),(0,0))
    val changed=s.under(space(s.config,"space-2"))
    held(changed,"the beginning of a change")((0,0),(4,10),(0,0))
    // The process of the earlier space, beside it, counts under its own: nothing of its space is to be embedded again.
    held(s,"the process of the earlier space")((4,10),(0,0),(0,0))
    assertEquals(Iterator.continually(changed.archive.claim(Set(changed.config.profile),ClaimScope.Owner("a"),300)).takeWhile(_.nonEmpty).flatten.map { taken => publish(changed,taken); taken.sessionId }.toSet,own.toSet)
    held(changed,"two sessions embedded again")((2,3),(2,7),(0,0))
    val job=headJob(changed,shared,changed.config.profile).getOrElse(fail("no job of the shared session under the deployment's profile"))
    failed(changed,"b",job,unmatched)
    held(changed,"a job failed for good")((2,3),(1,4),(1,3))
    publish(changed,claim(changed,"c"))
    held(changed,"the last pending session published")((3,7),(0,0),(1,3))
    // The owner retries the failed job: its session waits as before, and nothing is pending (the owner's decision of
    // 2026-12-09).
    changed.retry(job)
    held(changed,"the failed job retried")((3,7),(0,0),(1,3))
    // A session that was never published is in no class.
    changed.archive.ingest("a",request(List(message("m0",0,"a new session about the topic"))))
    held(changed,"a session that was never published")((3,7),(0,0),(1,3))
    // Neither is a session of an owner whose indexing is off, nor one of a disabled owner.
    changed.chooseIndexing("b",false)
    held(changed,"an owner whose indexing is off")((3,7),(0,0),(0,0))
    changed.disable("c")
    held(changed,"a disabled owner")((2,3),(0,0),(0,0))
  }}

  test("WR (h), (i): a session whose failed job was retried, by the single retry or by Retry failed, one with a newer revision than its publication, and a retried one with a newer revision are of the class waiting, in sessions and in pieces, while their jobs are queued and while they run; the archive is not being embedded again for them, and is while a session that is published at its head has a job that no retry took") { store { s =>
    val own=published(s,"a",1); val plain=published(s,"a",4); val single=published(s,"b",2); val every=published(s,"c",3)
    s.share("b",everyone); s.share("c",everyone)
    val changed=s.under(space(s.config,"space-2")); val profile=changed.config.profile
    def head(session: UUID): UUID = headJob(changed,session,profile).getOrElse(fail(s"no job of the head of $session under the deployment's profile"))
    held(changed,"published at their head, their jobs queued and never retried")((0,0),(4,10),(0,0))
    // (c) Failed and retried by the single retry; (d) failed and retried by Retry failed.
    failed(changed,"b",head(single),"model-http"); changed.retry(head(single))
    held(changed,"a failed job retried by the single retry")((0,0),(3,8),(1,2))
    failed(changed,"c",head(every),"model-http")
    assertEquals(changed.retryFailed("c"),1L)
    held(changed,"a failed job retried by Retry failed")((0,0),(2,5),(2,5))
    // (b) A newer revision than the published one.
    val newer=appended(changed,"a",own)
    held(changed,"a newer revision than the published one")((0,0),(1,4),(3,6))
    // The one session that waits to be embedded again as it stands is published; the job of the newer revision runs.
    val taken=Iterator.continually(changed.archive.claim(Set(profile),ClaimScope.Owner("a"),300)).takeWhile(_.nonEmpty).flatten.toList
    assertEquals(taken.map(_.jobId).toSet,Set(head(plain),newer.jobId))
    taken.filter(_.sessionId==plain).foreach(publish(changed,_))
    assertEquals(List(newer.jobId,head(single),head(every)).map(changed.job(_).state),List(JobState.Running,JobState.Queued,JobState.Queued))
    held(changed,"every unfinished job is of a retried session or of one with a newer revision")((1,4),(0,0),(3,6))
    // (f) A retried session gets a newer revision: the head's job is another row.
    val retried=head(single)
    val later=appended(changed,"b",single)
    assertEquals((changed.job(retried).state,changed.job(later.jobId).state),(JobState.Failed,JobState.Queued),"the retried job ends superseded, and the head's job waits")
    held(changed,"a retried session with a newer revision")((1,4),(0,0),(3,6))
    assertEquals(List(claim(changed,"b").jobId,claim(changed,"c").jobId),List(later.jobId,head(every)))
    held(changed,"their jobs running")((1,4),(0,0),(3,6))
  }}

  test("WR ruling 4, an owner whose target is another profile than the deployment's: its session that is published at its head under another embedding space, and whose head's job under the owner's own target no retry took, is of the class waiting, in sessions and in pieces, while that job is queued and while it runs; the archive is not being embedded again for it") { store { s =>
    val first=s.config; val other=annotated(first,"another-annotation-model")
    published(s,"a",1); val theirs=published(s,"b",3)
    s.share("b",everyone)
    // Owner b is rebuilt under another annotation identity, on the first embedding space: its target is that
    // identity's profile, and the job of its session's head under that profile is a new row, queued.
    val foreign=s.under(other)
    foreign.rebuild("b")
    val job=headJob(foreign,theirs,other.profile).getOrElse(fail("the rebuild queued no job under the other annotation identity's profile"))
    val changed=s.under(space(first,"space-2"))
    def retries: Long = changed.db.transaction(c => Sql.one(c,"SELECT annotation_retry_epoch FROM ch_jobs WHERE id=?",job)(_.getLong(1)).get)
    assertEquals((target(changed,"b")._1,headJob(changed,theirs,changed.config.profile),changed.job(job).state,retries),(other.profile,None,JobState.Queued,0L),
      "the owner of another annotation identity keeps its target and its queued job, which no retry took")
    held(changed,"the job under the owner's own target queued")((0,0),(1,1),(1,3))
    assertEquals((claim(foreign,"b").jobId,changed.job(job).state),(job,JobState.Running))
    held(changed,"that job running")((0,0),(1,1),(1,3))
    publish(changed,claim(changed,"a"))
    held(changed,"the one pending session published")((1,1),(0,0),(1,3))
  }}

  test("a generation's pieces are the count that its publication recorded, and its own chunks where it recorded none") { store { s =>
    val recorded=published(s,"a",2); val plain=published(s,"b",3)
    def generation(session: UUID): UUID = s.db.transaction(c => Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",session)(_.getObject(1,classOf[UUID])).get)
    val (counted,uncounted)=(generation(recorded),generation(plain))
    s.db.transaction { c =>
      // A recorded count that is not the number of the generation's own chunks, and a generation without one.
      Sql.exec(c,"INSERT INTO ch_generation_lineage(generation,pieces) VALUES(?,40) ON CONFLICT(generation) DO UPDATE SET pieces=excluded.pieces",counted)
      Sql.exec(c,"DELETE FROM ch_generation_lineage WHERE generation=?",uncounted)
    }
    val (archive,pieces)=s.db.transaction(c => (IndexProfiles.archive(c,s.db.indexingDefaultEnabled,s.catalog.preferred),List(counted,uncounted).map(GenerationRows.pieceCount(c,_))))
    assertEquals(pieces,List(40,3))
    assertEquals(archive,IndexProfiles.Archive(EmbeddingProgress(2,0,0),EmbeddingProgress(43,0,0)))
    assertEquals(archive.index,IndexState(43,43,0,0))
  }}

  /** Runs `body` while another transaction holds `tables` against every reader. */
  private def locked(s: PostgresStore,tables: String)(body: => Unit): Unit = {
    val (taken,release)=(new CountDownLatch(1),new CountDownLatch(1))
    val (_,holder)=UploadHooks.started("model-measurements-lock")(s.db.transaction { c => Sql.exec(c,s"LOCK TABLE $tables IN ACCESS EXCLUSIVE MODE"); taken.countDown(); release.await(90,TimeUnit.SECONDS); () })
    try { assert(taken.await(30,TimeUnit.SECONDS),"the tables are locked"); body } finally { release.countDown(); holder.get(30,TimeUnit.SECONDS) }
  }
  test("PostgreSQL ends the probe's statement, and a statement of each read of an answer, when it has run for its deadline and not before: the unit fails by the store, with a code") { store { s =>
    val deadline=400.millis
    val quick=new ModelMeasurements(s.db,s.catalog.preferred,deadline,deadline)
    def refused(unit: => Any): Unit = {
      val begun=System.nanoTime()
      val failure=intercept[StorageFailure](unit)
      val elapsed=(System.nanoTime()-begun).nanos
      assertEquals(failure.failureClass,StorageFailureClass.DeadlineExceeded)
      assert(elapsed>=deadline,s"ended after $elapsed, before its deadline")
      // Far below the 30 s of the pool's own statement timeout and the 35 s of its lock timeout.
      assert(elapsed<10.seconds,s"ended after $elapsed")
      assert(quick.readings.failureCode(failure).nonEmpty && quick.recording.failureCode(failure).nonEmpty)
    }
    // Held as a start of another process holds them while it migrates: the archive's tables that the probe and
    // `rebuilding` read, the ledger's, and the readings'.
    locked(s,"ch_sources,ch_jobs,ch_embedding_manifests,ch_model_minutes") {
      refused(quick.probe.state.unsafeRunSync())
      refused(quick.readings.read(deadline)(_.read(0L,60L,1)).unsafeRunSync())
      refused(quick.rebuilding.unsafeRunSync())
      refused(quick.adoptions.last(1).unsafeRunSync())
    }
    assertEquals(quick.probe.state.unsafeRunSync(),Some(IndexState(0,0,0,0)))
    assertEquals(quick.readings.read(deadline)(_.read(0L,60L,1)).unsafeRunSync(),Nil)
    assertEquals((quick.rebuilding.unsafeRunSync(),quick.adoptions.last(1).unsafeRunSync().size),(false,1))
    // A deadline below a millisecond is refused before anything is asked.
    assertEquals(intercept[DomainError](new ModelMeasurements(s.db,s.catalog.preferred,999.micros,deadline)).code,"config")
    assertEquals(intercept[DomainError](new ModelMeasurements(s.db,s.catalog.preferred,deadline,999.micros)).code,"config")
    assertEquals(intercept[DomainError](quick.readings.read(999.micros)(_.read(0L,60L,1)).unsafeRunSync()).code,"config")
  }}

  private val writer="A"*22
  private val minute=30000000L
  private def completed(calls: Long): List[Reading] = List(Reading.of(Series.RecorderMinute,60L),Reading.of(Series.call(ModelPair.Documents,CallMeasure.Completed).get,calls))
  test("no unit of the Models view waits behind the publication gate: while long background work holds its every permit, the loop writes, settles and probes and an answer's reads are made") { store { s =>
    val (holding,release)=(new CountDownLatch(1),new CountDownLatch(1))
    assertEquals(s.db.publicationPermits,1,"the fixtures' pool has one permit of the publication gate")
    val (_,holder)=UploadHooks.started("model-measurements-maintenance")(s.db.maintenance.transaction { _ => holding.countDown(); release.await(90,TimeUnit.SECONDS); () })
    try {
      assert(holding.await(30,TimeUnit.SECONDS),"the maintenance unit holds the gate")
      // The gate is held: a second unit of long background work waits for it.
      val (_,waiting)=UploadHooks.started("model-measurements-gated")(s.db.maintenance.transaction(_ => ()))
      Thread.sleep(300)
      assert(!waiting.isDone,"a unit behind the gate waits")
      val measurements=measured(s)
      val adoption=AdoptionKey.of(s.db.transaction(EmbeddingLedger.saved).getOrElse(fail("the fixture's start adopted")))
      val bound=20.seconds
      measurements.recording.unit { stored => stored.record(writer,minute,completed(1L)); stored.recordIndex(adoption,minute,IndexState(1,1,0,0)) }.timeout(bound).unsafeRunSync()
      measurements.recording.unit(_.settle(minute/60)).timeout(bound).unsafeRunSync()
      assertEquals(measurements.probe.state.timeout(bound).unsafeRunSync(),Some(IndexState(0,0,0,0)))
      assertEquals(measurements.readings.read(5.seconds)(_.read(minute,minute+1,1)).timeout(bound).unsafeRunSync().size,2)
      assertEquals(measurements.readings.read(5.seconds)(_.lastIndex(List(adoption))).timeout(bound).unsafeRunSync().map(_.index),List(IndexState(1,1,0,0)))
      assertEquals(measurements.adoptions.last(1).timeout(bound).unsafeRunSync().map(AdoptionKey.of),List(adoption))
      assertEquals(measurements.rebuilding.timeout(bound).unsafeRunSync(),false)
      assert(!waiting.isDone,"the unit behind the gate still waits")
      release.countDown()
      waiting.get(30,TimeUnit.SECONDS)
    } finally { release.countDown(); holder.get(30,TimeUnit.SECONDS) }
  }}

  test("the readings are the shared store's on Chronicle's three tables; a failure of the store has a fixed code, and a stored row that the store did not write, like every other error, has none") { store { s =>
    val measurements=measured(s)
    val adoption=AdoptionKey.of(s.db.transaction(EmbeddingLedger.saved).getOrElse(fail("the fixture's start adopted")))
    measurements.recording.unit { stored => stored.record(writer,minute,completed(3L)); stored.recordIndex(adoption,minute,IndexState(10,7,2,1)) }.unsafeRunSync()
    assertEquals(s.db.transaction(c => Sql.one(c,"SELECT (SELECT count(*) FROM ch_model_minutes),(SELECT count(*) FROM ch_model_adoptions),(SELECT count(*) FROM pony_retrieval_model_minutes)=0")(r => (r.getInt(1),r.getInt(2),r.getBoolean(3))).get),(2,1,true))
    def read: Map[String,Aggregate] = measurements.readings.read(5.seconds)(_.read(minute,minute+1,1)).unsafeRunSync().map(point => point.series.name -> point.held).toMap
    assertEquals(read,Map[String,Aggregate]("recorder/minute" -> Aggregate.Covered(1,60L),"embedding/documents/completed" -> Aggregate.Count(3L)))
    assertEquals(measurements.readings.read(5.seconds)(_.lastIndex(List(adoption))).unsafeRunSync(),List(AdoptionReading(adoption,minute,IndexState(10,7,2,1))))
    // The store's own refusal is no failure of the store.
    val again=intercept[RetrievalError](measurements.recording.unit(_.record(writer,minute,completed(1L))).unsafeRunSync())
    assertEquals((again.code,measurements.recording.failureCode(again)),("conflict",None))
    // The ledger's history, the last adoption first, as its rows have it.
    val rows=s.db.transaction(c => Sql.rows(c,"SELECT id FROM ch_embedding_manifests ORDER BY ordinal DESC LIMIT 3")(_.getString(1)))
    assertEquals(measurements.adoptions.last(3).unsafeRunSync().map(_.manifest.id),rows)
    assertEquals(rows.headOption,Some(adoption.manifestId))
    // A row that the store did not write fails the read that meets it, and is no failure of the store.
    s.db.transaction { c => Sql.exec(c,"INSERT INTO ch_model_minutes SELECT namespace,minute,writer,'no/such/series',1,0,'{}'::bigint[] FROM ch_model_minutes LIMIT 1"); () }
    val planted=intercept[IllegalStateException](read)
    assert(planted.getMessage.startsWith("retrieval invariant"),planted.getMessage)
    assertEquals(measurements.readings.failureCode(planted),None)
    StorageFailureClass.values.foreach { failureClass =>
      assertEquals(ModelMeasurements.failureCode(StorageFailure(failureClass,Some("57014"),JdbcFailure("synthetic-code",Some("57014")))),Some("synthetic-code"),failureClass.toString)
      assertEquals(ModelMeasurements.failureCode(StorageFailure(failureClass,None,ponygirls.runtime.RuntimeFailure("admission-timeout"))),Some("admission-timeout"),failureClass.toString)
    }
    List[Throwable](DomainError("unavailable","no failure of the store"),new RuntimeException("database-unavailable")).foreach(other => assertEquals(ModelMeasurements.failureCode(other),None,other.toString))
  }}

  test("a start hands out the adoption of the ledger that it is bound under once it has succeeded: the saved one that it kept, or the one it made; a start that failed hands out none, and a later adoption of another process changes nothing of it") { store { s =>
    val (db,config)=(s.db,s.config)
    val saved=db.transaction(EmbeddingLedger.saved)
    assert(saved.nonEmpty,"the fixture's start adopted")
    val kept=new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,saved),_ => ())
    assertEquals(kept.adopted,None,"before its start")
    kept.start(s.declaration(config),_ => ())
    assertEquals(kept.adopted,saved)
    // Decided on a ledger without an adoption, which this one is not: the start is refused and hands out nothing.
    val stale=new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,None),_ => ())
    assertEquals(intercept[DomainError](stale.start(s.declaration(config),_ => ())).code,"conflict")
    assertEquals(stale.adopted,None)
    // Another process starts under another embedding space and adopts its manifest.
    val other=space(config,"space-2"); val catalog=IndexProfileCatalog.current(other)
    val made=Using.resource(new Database(other,catalog)) { beside =>
      val adopting=new PostgresLifecycle(beside,other,EmbeddingResolution.declared(other,beside.transaction(EmbeddingLedger.saved)),_ => ())
      adopting.start(ArchiveDeclaration.of(other,catalog),_ => ())
      adopting.adopted
    }
    val current=db.transaction(EmbeddingLedger.saved)
    assertEquals(made,current)
    assertEquals(made.map(_.manifest.id),Some(EmbeddingSpaceDescriptor.from(other.embedding).id))
    assert(made.exists(adoption => saved.exists(_.adoptedAt.isBefore(adoption.adoptedAt))),s"$saved, then $made")
    assertEquals(kept.adopted,saved,"the first process is bound under its own")
  }}
}
