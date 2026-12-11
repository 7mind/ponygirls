package chronicle

import cats.effect.{Deferred,IO,Ref}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.api.{IngestReceipt,IngestRequest,UploadPhase}
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.DriverManager
import java.time.Instant
import java.util.{Base64,UUID}
import java.util.concurrent.{CountDownLatch,TimeUnit}
import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.*
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.util.Using

final class SearchFillPostgresTest extends munit.FunSuite {
  import SearchFillFixture.*

  private def check(counts: Counts,expected: (String,Long)*): Unit = {
    assertEquals(counts.values,Map("examined" -> expected.map(_._2).sum,"installed" -> 0L,"replaced" -> 0L,"current" -> 0L,
      "detached" -> 0L,"unrepresentable" -> 0L,"deferred" -> 0L) ++ expected)
    assertEquals(counts.complete,!expected.exists((name,n) => n!=0 && Set("unrepresentable","deferred")(name)))
  }

  test("fills published and unpublished heads without bypassing admission or consent, then writes nothing") { fixture { f =>
    ManifestSearchAdapter.share(f.store,"a","b")
    val published=f.ingest("a","nectarine")
    val claim=f.store.postgres.claim(Set(f.config.profile),ClaimScope.Owner("a"),300).get
    assertEquals(claim.sessionId,published.sessionId)
    assert(f.store.postgres.publishProblems(claim,PiecesPreparationContract.rows(claim,1,List(1.0,0.0,0.0))))
    val unpublished=f.ingest("a","mulberry")
    val disabled=f.ingest("c","blueberry")
    val optedOut=f.ingest("b","raspberry")
    val sessions=List(published,unpublished,disabled,optedOut)
    sessions.foreach(row => f.drop(row.sessionId))
    ManifestSearchAdapter.enable(f.store,"c",false)
    f.choice("b",IndexingChoice.Disable)
    assertEquals(f.words("a","nectarine"),Set.empty[String])
    val beforePieces=f.pins(published.sessionId)._2
    check(f.run(),"installed" -> 4L)
    val installed=sessions.map(row => f.pins(row.sessionId)._1.get)
    assertEquals(f.pins(published.sessionId)._2,beforePieces)
    List(published -> "nectarine",unpublished -> "mulberry").foreach { (row,title) =>
      assertEquals(f.words("a",title),Set(row.sessionId.toString))
      assertEquals(f.words("b",title),Set(row.sessionId.toString))
    }
    assertEquals(f.words("c","blueberry"),Set.empty[String])
    assertEquals(f.words("b","raspberry"),Set.empty[String])
    assertEquals(f.projects("b",optedOut.sessionId),List("raspberry-grove"))
    assertEquals(f.projects("a",optedOut.sessionId),List("raspberry-grove"))
    assertEquals(f.projects("c",optedOut.sessionId),Nil)
    assertEquals(f.projects("b",disabled.sessionId),Nil)
    ManifestSearchAdapter.enable(f.store,"c",true)
    f.choice("b",IndexingChoice.Enable)
    assertEquals(f.words("c","blueberry"),Set(disabled.sessionId.toString))
    assertEquals(f.words("b","raspberry"),Set(optedOut.sessionId.toString))
    assertEquals(f.words("a","raspberry"),Set(optedOut.sessionId.toString))
    assertEquals(f.words("a","blueberry") ++ f.words("c","raspberry"),Set.empty[String])
    assertEquals(f.words("c","nectarine") ++ f.words("c","mulberry"),Set.empty[String])
    val before=f.indexRows()
    check(f.run(),"current" -> 4L)
    assertEquals(sessions.map(row => f.pins(row.sessionId)._1.get),installed)
    assertEquals(f.indexRows(),before)
  }}

  test("replaces an older revision with the current title and metadata") { fixture { f =>
    val old=snapshot("nectarine")
    val first=f.store.postgres.ingest("a",old)
    val latest=f.store.postgres.ingest("a",next(old,"mulberry"))
    f.drop(first.sessionId)
    f.plantHead("a",first,old)
    assertEquals(f.words("a","nectarine"),Set(first.sessionId.toString))
    check(f.run(),"replaced" -> 1L)
    assertEquals(f.pins(first.sessionId)._1.map(_.pin.version),Some(latest.revision.toString))
    assertEquals(f.words("a","nectarine"),Set.empty[String])
    assertEquals(f.words("a","mulberry"),Set(first.sessionId.toString))
    assertEquals(f.projects("a",first.sessionId),List("mulberry-grove"))
  }}

  test("detaches tombstones live in either namespace, leaving an already detached tombstone untouched") { fixture { f =>
    val old=snapshot("nectarine")
    val heads=f.store.postgres.ingest("a",old)
    val pieces=f.ingest("a","mulberry")
    val both=f.store.postgres.ingest("a",snapshot("blueberry"))
    val gone=f.ingest("a","raspberry")
    List(heads,pieces,both,gone).foreach(row => f.purge("a",row.sessionId))
    f.plantHead("a",heads,old)
    f.plantHead("a",both,old)
    f.db.searchUnits.write { (_,index,_) => List(pieces,both).foreach { row =>
      val id=row.sessionId.toString
      index.createIncarnation(id,index.incarnation(id))(true)
    }}
    val untouched=f.lives(gone.sessionId)
    val before=List(heads,pieces,both).map(row => f.lives(row.sessionId))
    check(f.run(),"detached" -> 3L,"current" -> 1L)
    def detached(life: Incarnation): Incarnation = if(life.live) Incarnation(life.epoch+1,false) else life
    List(heads,pieces,both).zip(before).foreach { (row,prior) =>
      assertEquals(f.lives(row.sessionId),(detached(prior._1),detached(prior._2)))
      assertEquals(f.pins(row.sessionId),(None,None))
    }
    assertEquals(f.lives(gone.sessionId),untouched)
  }}

  test("skips an unrepresentable head, rolls back its index writes and fills later sessions") { fixture { f =>
    List("nectarine","mulberry").foreach(f.ingest("a",_))
    val List(large,later)=f.ids(): @unchecked
    f.drop(large); f.drop(later)
    // One attribute alone is too large for the shared pair page, before lexical analysis of the part.
    val oversizedBytes=9*1024*1024
    f.db.transaction(c => Sql.exec(c,"UPDATE ch_revision_info SET metadata=jsonb_set(metadata,'{project}',to_jsonb(repeat('a',?))) WHERE session_id=?",oversizedBytes,large))
    val life=f.lives(large)
    val result=f.run()
    check(result,"unrepresentable" -> 1L,"installed" -> 1L)
    assert(result.lines.exists(_.contains(large.toString)))
    assertEquals(f.lives(large),life)
    assertEquals(f.pins(large)._1,None)
    assert(f.pins(later)._1.nonEmpty)
  }}

  test("skips a malformed stored projection and repairs the next session") { fixture { f =>
    List("nectarine","mulberry").foreach(f.ingest("a",_))
    val List(bad,later)=f.ids(): @unchecked
    f.drop(bad); f.drop(later)
    f.db.transaction(c => Sql.exec(c,"UPDATE ch_revision_info SET completion='unrecognized' WHERE session_id=?",bad))
    val before=f.lives(bad)
    val result=f.run()
    check(result,"unrepresentable" -> 1L,"installed" -> 1L)
    assert(result.lines.exists(_.contains(bad.toString)))
    assertEquals(f.lives(bad),before)
    assertEquals(f.pins(bad)._1,None)
    assert(f.pins(later)._1.nonEmpty)
  }}

  test("a missing current revision projection stays unrepresentable across runs") { fixture { f =>
    List("nectarine","mulberry").foreach(f.ingest("a",_))
    val List(missing,later)=f.ids(): @unchecked
    f.drop(missing); f.drop(later)
    val stored=f.db.transaction(c => Sql.one(c,"DELETE FROM ch_revision_info WHERE session_id=? RETURNING to_jsonb(ch_revision_info)::text",missing)(_.getString(1)).get)
    try {
      val before=f.lives(missing)
      val first=f.run()
      check(first,"unrepresentable" -> 1L,"installed" -> 1L)
      assert(first.lines.exists(_.contains(missing.toString)))
      val repaired=f.pins(later)._1
      assert(repaired.nonEmpty)
      val again=f.run()
      check(again,"unrepresentable" -> 1L,"current" -> 1L)
      assert(again.lines.exists(_.contains(missing.toString)))
      assertEquals(f.lives(missing),before)
      assertEquals(f.pins(missing)._1,None)
      assertEquals(f.pins(later)._1,repaired)
    } finally f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_revision_info SELECT * FROM jsonb_populate_record(NULL::ch_revision_info,?::jsonb)",stored))
  }}

  test("rechecks an ingest that commits between observation and the repair unit") { fixture { f =>
    val original=snapshot("nectarine")
    val first=f.store.postgres.ingest("a",original)
    f.drop(first.sessionId)
    var writerPin=Option.empty[ManifestHead]
    val result=f.run(after={ id =>
      assertEquals(id,first.sessionId)
      f.store.postgres.ingest("a",next(original,"mulberry"))
      writerPin=f.pins(id)._1
    })
    check(result,"current" -> 1L)
    assert(writerPin.nonEmpty)
    assertEquals(f.pins(first.sessionId)._1,writerPin)
    assertEquals(f.words("a","nectarine"),Set.empty[String])
    assertEquals(f.words("a","mulberry"),Set(first.sessionId.toString))
  }}

  test("does not resurrect a session purged between observation and the repair unit") { fixture { f =>
    val row=f.ingest("a","nectarine")
    f.drop(row.sessionId)
    val gone=f.lives(row.sessionId)
    check(f.run(after=id => f.purge("a",id)),"current" -> 1L)
    assertEquals(f.lives(row.sessionId),gone)
    assertEquals(f.pins(row.sessionId),(None,None))
    assertEquals(f.words("a","nectarine"),Set.empty[String])
  }}

  test("a held source guard exhausts its tries; the walk continues and a later run repairs it") { fixture { f =>
    List("nectarine","mulberry").foreach(f.ingest("a",_))
    val List(busy,other)=f.ids(): @unchecked
    f.drop(busy); f.drop(other)
    def underGuard(run: (() => Unit) => Counts): Counts = {
      val held=new CountDownLatch(1); val release=new CountDownLatch(1)
      object EndHold extends RuntimeException
      val (_,holder)=UploadHooks.started("fill-source-guard") {
        try f.db.searchUnits.write { (_,_,heads) =>
          val id=busy.toString
          heads.createIncarnation(id,heads.incarnation(id))(true)
          held.countDown()
          Check(release.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS),"test","fill did not finish under the guard")
          throw EndHold
        } catch { case EndHold => () }
      }
      def end(): Unit = { release.countDown(); UploadHooks.outcome(holder) }
      try {
        Check(held.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS),"test","guard was not taken")
        run(() => end())
      } finally end()
    }
    check(underGuard(_ => f.run(retries=2)),"deferred" -> 1L,"installed" -> 1L)
    assertEquals(f.pins(busy)._1,None)
    assert(f.pins(other)._1.nonEmpty)
    var attempted=false
    val repaired=underGuard { release =>
      f.run(after = id => if(id==busy) { if(attempted) release() else attempted=true },retries=1)
    }
    check(repaired,"installed" -> 1L,"current" -> 1L)
    assert(f.pins(busy)._1.nonEmpty)
  }}

  test("a rebuild target does not make fill obstruct status of an open upload") { fixture { f =>
    val request=snapshot("nectarine")
    val ingested=f.store.postgres.ingest("a",request)
    f.drop(ingested.sessionId)
    val uploads=f.store.uploads(f.config,UploadPolicy.production)
    val content=UploadFixtures.header(3)++UploadFixtures.pi("u","s","user","replacement",1)
    val upload=uploads.open("a",UploadFixtures.declaration(request.source,ingested.revision,content,None))
    val held=new CountDownLatch(1); val release=new CountDownLatch(1)
    val (_,rebuild)=UploadHooks.started("fill-rebuild-target") {
      f.db.transaction { c =>
        OwnerTargets.enabled(c,"a",true)
        // The lock held throughout ReindexCohort.apply, without doing work whose duration would control the test.
        Sql.exec(c,"SELECT 1 FROM ch_owner_targets WHERE owner='a' FOR UPDATE")
        held.countDown()
        release.await()
      }
    }
    try {
      assert(held.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS))
      val (_,fillAndStatus)=UploadHooks.started("fill-beside-rebuild") {
        var attempted=false
        var between=Option.empty[UploadPhase]
        val result=f.run(after = _ => {
          if(attempted) between=Some(uploads.status("a",upload.uploadId).phase) else attempted=true
        },retries=1)
        (result,between)
      }
      val (result,status)=try UploadHooks.outcome(fillAndStatus) finally { release.countDown(); UploadHooks.outcome(fillAndStatus) }
      check(result,"deferred" -> 1L)
      assertEquals(status,Some(UploadPhase.Open))
      assertEquals(f.pins(ingested.sessionId)._1,None)
    } finally { release.countDown(); UploadHooks.outcome(rebuild) }
    check(f.run(),"installed" -> 1L)
    assertEquals(uploads.status("a",upload.uploadId).phase,UploadPhase.Open)
  }}

  test("purge cleanup's ingest mutex does not keep a serving request off the owner row") { fixture { f =>
    val request=snapshot("nectarine")
    val row=f.store.postgres.ingest("a",request)
    f.drop(row.sessionId)
    val purged=new CountDownLatch(1); val held=new CountDownLatch(1); val release=new CountDownLatch(1)
    val key=f.store.postgres.sourceKey(request)
    val (_,cleanup)=UploadHooks.started("fill-purged-source-mutex") {
      Check(purged.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS),"test","purge did not commit")
      f.db.transaction { c =>
        Check(PostgresMaintenance.ingestLock(c,"a",key),"test","cleanup did not get the mutex")
        held.countDown()
        release.await()
      }
    }
    val (_,fillAndAccount)=UploadHooks.started("fill-beside-cleanup") {
      var ownerRequested=false
      val result=f.run(after=id => {
        if(purged.getCount!=0) {
          f.purge("a",id)
          purged.countDown()
          Check(held.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS),"test","cleanup did not take the mutex")
        } else {
          ownerRequested=f.store.accounts.write(_.taken("a").nonEmpty)
        }
      },retries=1)
      (result,ownerRequested)
    }
    val (result,ownerRequested)=try UploadHooks.outcome(fillAndAccount) finally {
      purged.countDown(); release.countDown()
      UploadHooks.outcome(cleanup); UploadHooks.outcome(fillAndAccount)
    }
    assert(ownerRequested)
    check(result,"deferred" -> 1L)
    check(f.run(),"current" -> 1L)
    assertEquals(f.pins(row.sessionId),(None,None))
  }}

  test("a held index rule row times out each attempt before the holder lets go") { fixture { f =>
    val row=f.ingest("a","nectarine")
    f.drop(row.sessionId)
    val namespace=Base64.getUrlEncoder.withoutPadding.encodeToString(SessionProjection.headsNamespace.getBytes(UTF_8))
    val held=new CountDownLatch(1); val release=new CountDownLatch(1)
    val (_,holder)=UploadHooks.started("fill-rule-lock") {
      f.db.transaction { c =>
        Check(Sql.one(c,"SELECT 1 FROM pony_retrieval_lex_rules WHERE namespace=? FOR UPDATE",namespace)(_ => true).contains(true),
          "test","head namespace rule was not found")
        held.countDown()
        release.await()
      }
    }
    val (result,retried)=try {
      assert(held.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS))
      val (_,fill)=UploadHooks.started("fill-beside-rule-lock") {
        var attempts=List.empty[UUID]
        val result=f.run(after=id => attempts=id::attempts,retries=1)
        (result,attempts)
      }
      try UploadHooks.outcome(fill) finally { release.countDown(); UploadHooks.outcome(fill) }
    } finally { release.countDown(); UploadHooks.outcome(holder) }
    assertEquals(retried,List(row.sessionId,row.sessionId))
    check(result,"deferred" -> 1L)
    assertEquals(f.pins(row.sessionId)._1,None)
    check(f.run(),"installed" -> 1L)
    assert(f.pins(row.sessionId)._1.nonEmpty)
  }}

  test("an uncommitted upload index reindex defers fill without holding up the owner row") { fixture { f =>
    val row=f.ingest("a","nectarine")
    f.drop(row.sessionId)
    val held=new CountDownLatch(1); val release=new CountDownLatch(1)
    val (_,reindex)=UploadHooks.started("fill-upload-reindex") {
      f.db.transaction { c =>
        Sql.exec(c,"REINDEX INDEX ch_uploads_live")
        held.countDown()
        release.await()
      }
    }
    val (result,ownerRequested)=try {
      assert(held.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS))
      val (_,fillAndAccount)=UploadHooks.started("fill-beside-reindex") {
        val result=f.run(retries=1)
        (result,f.store.accounts.write(_.taken("a").nonEmpty))
      }
      try UploadHooks.outcome(fillAndAccount) finally { release.countDown(); UploadHooks.outcome(fillAndAccount) }
    } finally { release.countDown(); UploadHooks.outcome(reindex) }
    check(result,"deferred" -> 1L)
    assert(ownerRequested)
    assertEquals(f.pins(row.sessionId)._1,None)
    check(f.run(),"installed" -> 1L)
    assert(f.pins(row.sessionId)._1.nonEmpty)
  }}

  test("two overlapping walks install each head just once") { fixture { f =>
    val sessions=List("nectarine","mulberry","raspberry").map(f.ingest("a",_).sessionId)
    sessions.foreach(f.drop)
    val first=f.ids().head
    val probe=new SourceProbe
    val inRepair=new CountDownLatch(1); val release=new CountDownLatch(1)
    probe.afterPayload { event =>
      // The winner already holds the ingest mutex when it reads the first revision's metadata.
      if(event.column=="metadata" && inRepair.getCount!=0) {
        inRepair.countDown()
        Check(release.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS),"test","the competing repair did not roll back")
      }
    }
    DriverManager.registerDriver(probe)
    val (a,b)=try Using.resource(Fixtures.database(f.config.copy(jdbcUrl=probe.url(f.config.jdbcUrl)),f.store.catalog)) { db =>
      val winner=new SearchFillFixture.Fixture(new PostgresStore(f.config,f.store.catalog,db))
      (for {
        arrivals <- Ref.of[IO,Int](0)
        ready <- Deferred[IO,Unit]
        committed <- Deferred[IO,Unit]
        tried <- Ref.of[IO,Boolean](false)
        gate=(id: UUID) => if(id==first) arrivals.updateAndGet(_+1).flatMap(n => if(n==2) ready.complete(()).void else ready.get) else IO.unit
        contender=(id: UUID) => if(id!=first) IO.unit else tried.getAndSet(true).flatMap {
          case false => gate(id) *> IO.blocking(Check(inRepair.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS),"test","the winner did not reach its repair"))
          case true => IO(release.countDown()) *> committed.get
        }
        results <- (winner.fill(gate,0) <* committed.complete(()),f.fill(contender,1)).parTupled.timeout(UploadHooks.patience.toNanos.nanos)
      } yield results).unsafeRunSync()
    } finally { release.countDown(); DriverManager.deregisterDriver(probe) }
    assert(a.complete && b.complete)
    assertEquals(a.values("installed")+b.values("installed"),sessions.size.toLong)
    assertEquals(a.values("current")+b.values("current"),sessions.size.toLong)
    sessions.foreach(id => assert(f.pins(id)._1.nonEmpty))
  }}

  test("the command rejects memory and an old PostgreSQL schema without writing") { fixture { f =>
    val row=f.ingest("a","nectarine")
    f.drop(row.sessionId)
    val before=f.indexRows()
    val memory=IdentityCases.json(f.config,IdentityCases.declared(f.config)).mapObject(_.add("storage",Json.fromString("memory")))
    val (memoryExit,_,memoryErr)=command(memory)
    assertNotEquals(memoryExit,0)
    assert(memoryErr.exists(line => line.contains("search-fill") && line.contains("config")),memoryErr.mkString("\n"))
    val removed=f.db.transaction(c => Sql.one(c,"DELETE FROM ch_schema_migrations WHERE version=(SELECT max(version) FROM ch_schema_migrations) RETURNING version")(_.getInt(1)).get)
    try {
      val (schemaExit,_,schemaErr)=command(IdentityCases.json(f.config,IdentityCases.declared(f.config)))
      assertNotEquals(schemaExit,0)
      assert(schemaErr.exists(line => line.contains("search-fill") && line.contains("migration-required")),schemaErr.mkString("\n"))
      assertEquals(f.indexRows(),before)
      assertEquals(f.pins(row.sessionId)._1,None)
    } finally f.db.transaction(c => Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?)",removed))
  }}

  test("refuses each missing migration marker of a freshly started store before writing") {
    PostgresAdapter.required()
    val config=Fixtures.config()
    val catalog=IndexProfileCatalog.current(config)
    Fixtures.ownSchema(config,catalog) { (_,db) =>
      db.initialize()
      val f=new SearchFillFixture.Fixture(new PostgresStore(config,catalog,db))
      val row=f.ingest("a","nectarine")
      f.drop(row.sessionId)
      val before=f.indexRows()
      val markers=db.transaction(c => Sql.rows(c,"SELECT version FROM ch_schema_migrations ORDER BY version")(_.getInt(1)))
      assert(markers.nonEmpty)
      println(s"SEARCH FILL: checking ${markers.size} startup markers")
      markers.foreach { version =>
        assertEquals(db.transaction(c => Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=?",version)),1)
        try {
          assertEquals(intercept[DomainError](f.run()).code,"migration-required",s"missing marker $version")
          assertEquals(f.indexRows(),before)
          assertEquals(f.pins(row.sessionId)._1,None)
        } finally db.transaction(c => Sql.exec(c,"INSERT INTO ch_schema_migrations VALUES(?)",version))
      }
      check(f.run(),"installed" -> 1L)
    }
  }

  test("uses the saved adoption when identity is unavailable and never requests embeddings") { fixture { f =>
    val row=f.ingest("a","nectarine")
    f.drop(row.sessionId)
    ProviderStub.resource.use { stub => IO.blocking {
      stub.embedding=_ => 503
      val config=stub.configure(f.config)
      val stated=IdentityCases.json(config,IdentityCases.reported(config,stub.manifestUrl))
      val adoption=f.db.transaction(EmbeddingLedger.saved)
      val (exit,out,err)=command(stated)
      assertEquals(exit,0,err.mkString("\n"))
      check(counted(true,out.linesIterator.toList),"installed" -> 1L)
      assertEquals(stub.manifestCalls.get,1)
      assertEquals(stub.embeddingCalls.get,0)
      assertEquals(f.db.transaction(EmbeddingLedger.saved),adoption)
      assertEquals(f.words("a","nectarine"),Set(row.sessionId.toString))
      stub.serve(IdentityCases.manifest(config))
      val (sameExit,sameOut,sameErr)=command(stated)
      assertEquals(sameExit,0,sameErr.mkString("\n"))
      check(counted(true,sameOut.linesIterator.toList),"current" -> 1L)
      assertEquals(stub.manifestCalls.get,2)
      assertEquals(stub.embeddingCalls.get,0)
    }}.unsafeRunSync()
  }}

  test("refuses when a start changes the saved adoption while the command asks for identity") { fixture { f =>
    val row=f.ingest("a","nectarine")
    f.drop(row.sessionId)
    val before=f.indexRows()
    val changed=IdentityCases.revised(f.config,"adopted-while-fill-asks")
    ProviderStub.resource.use { stub => IO.blocking {
      stub.serve(IdentityCases.manifest(f.config))
      stub.beforeManifest=_ => { f.store.under(changed); () }
      val original=stub.configure(f.config)
      val (exit,_,err)=command(IdentityCases.json(original,IdentityCases.reported(original,stub.manifestUrl)))
      assertEquals(f.db.transaction(EmbeddingLedger.saved).map(_.manifest.id),Some(IdentityCases.manifest(changed).id))
      assertNotEquals(exit,0)
      assert(err.exists(line => line.contains("search-fill") && line.contains("config")),err.mkString("\n"))
      assertEquals(f.indexRows(),before)
      assertEquals(f.pins(row.sessionId)._1,None)
    }}.unsafeRunSync()
  }}

  test("refuses a configuration that would adopt a different identity, without writing") { fixture { f =>
    val row=f.ingest("a","nectarine")
    f.drop(row.sessionId)
    val before=f.indexRows()
    val adoption=f.db.transaction(EmbeddingLedger.saved)
    val changed=IdentityCases.revised(f.config,"another-model-revision")
    val (exit,_,err)=command(IdentityCases.json(changed,IdentityCases.declared(changed)))
    assertNotEquals(exit,0)
    assert(err.exists(line => line.contains("search-fill") && line.contains("config")),err.mkString("\n"))
    assertEquals(f.indexRows(),before)
    assertEquals(f.db.transaction(EmbeddingLedger.saved),adoption)
  }}
}

private[chronicle] object SearchFillFixture {
  final case class Counts(complete: Boolean,values: Map[String,Long],lines: List[String])
  def counted(complete: Boolean,lines: List[String]): Counts =
    Counts(complete,lines.last.split(' ').drop(1).map { field =>
      val Array(key,value)=field.split('='): @unchecked
      key -> value.toLong
    }.toMap,lines)

  def fixture(use: Fixture => Unit): Unit = {
    PostgresAdapter.required()
    PostgresAdapter.database(Fixtures.config())(store => use(new Fixture(store)))
  }

  def snapshot(title: String): IngestRequest = {
    val base=Fixtures.snapshot()
    base.copy(metadata=base.metadata.copy(title=title,project=Some(s"$title-grove")))
  }
  def next(old: IngestRequest,title: String): IngestRequest = old.copy(requestId=UUID.randomUUID(),expectedRevision=1,
    metadata=old.metadata.copy(title=title,project=Some(s"$title-grove")))
  def command(json: Json): (Int,String,List[String]) = IdentityCases.written(json)(path => IdentityCases.command("search-fill",path))

  final class Fixture(val store: PostgresStore) {
    val db: Database = store.db
    val config: Config = store.config
    def ids(): List[UUID] = db.transaction(c => Sql.rows(c,"SELECT id FROM ch_sources ORDER BY id")(_.getObject(1,classOf[UUID])))
    def ingest(owner: String,title: String): IngestReceipt = store.postgres.ingest(owner,snapshot(title))
    def drop(id: UUID): Unit = db.searchUnits.write((_,_,heads) => { PiecesPurge.detach(heads,id.toString); () })
    def plantHead(owner: String,row: IngestReceipt,request: IngestRequest): Unit = db.searchUnits.write { (_,_,heads) =>
      HeadDualWrite.install(heads,owner,row.sessionId,row.revision,request,request.metadata.startedAt.map(Instant.parse))
    }
    def purge(owner: String,id: UUID): Unit = { store.mutations.mutate(owner)(_.purge(id)); () }
    def choice(owner: String,value: IndexingChoice): Unit = db.transaction { c =>
      IndexingPreferenceSql.store(c,IndexingService.Chronicle,config.indexingPolicy).setChoice(owner,value)
      ()
    }
    def pins(id: UUID): (Option[ManifestHead],Option[ManifestHead]) = db.searchUnits.read { (_,pieces,heads) =>
      (heads.manifestHead(id.toString),pieces.manifestHead(id.toString))
    }
    def lives(id: UUID): (Incarnation,Incarnation) = db.searchUnits.read { (_,pieces,heads) =>
      (heads.incarnation(id.toString),pieces.incarnation(id.toString))
    }
    private val now=EpochSeconds.fromInstant(Instant.EPOCH)
    def words(reader: String,title: String): Set[String] = db.searchUnits.read { (_,_,heads) =>
      val query=RetrievalQuery(SourceAdmission.Reader(reader),title,RetrievalMode.Lexical,Vector.empty,false,0,10,now,None,None)
      heads.search(query,None).hits.map(_.id).toSet
    }
    def projects(reader: String,id: UUID): List[String] = db.searchUnits.read { (_,_,heads) =>
      val scope=RetrievalScope(SourceAdmission.Reader(reader),Vector.empty,false,now,Some(SourceIds.of(Set(id.toString))))
      heads.values(ValuesQuery(scope,ValueCorpus.Heads,SessionProjection.Keys.project.key,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)).map(_.value.value)
    }
    def indexRows(): List[Long] = db.transaction { c =>
      List("lives","heads","stages","versions","descriptions","queue").map(suffix =>
        Sql.one(c,s"SELECT count(*) FROM pony_retrieval_mf_$suffix")(_.getLong(1)).get)
    }
    def fill(after: UUID => IO[Unit],retries: Int): IO[Counts] = IO.blocking(db.transaction(EmbeddingLedger.saved)).flatMap { saved =>
      val fill=new SearchFill(db,EmbeddingResolution.declared(config,saved),retries,Duration.Zero) {
        override protected def beforeWrite(id: UUID): IO[Unit] = after(id)
      }
      val lines=ListBuffer.empty[String]
      fill.run(line => { lines += line; () }).map(done => counted(done,lines.toList))
    }
    def run(after: UUID => Unit = _ => (),retries: Int = 0): Counts = fill(id => IO.blocking(after(id)),retries).unsafeRunSync()
  }
}
