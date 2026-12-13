package chronicle

import cats.effect.{Deferred,IO,Ref}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.api.{IngestReceipt,IngestRequest,UploadPhase}
import io.circe.Json
import java.lang.reflect.{InvocationTargetException,Method,Proxy}
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,DriverManager,PreparedStatement,SQLException}
import java.time.Instant
import java.util.{Base64,UUID}
import java.util.concurrent.{CountDownLatch,TimeUnit}
import java.util.concurrent.atomic.AtomicLong
import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql,IndexingService}
import ponygirls.retrieval.*
import ponygirls.runtime.JdbcConnectionFactory
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.util.Using

final class SearchFillPostgresTest extends munit.FunSuite {
  import SearchFillFixture.{Fixture as FillFixture,*}

  private def check(counts: Counts,expected: (String,Long)*): Unit = {
    assertEquals(counts.values,Map("examined" -> expected.map(_._2).sum,"installed" -> 0L,"replaced" -> 0L,"current" -> 0L,
      "detached" -> 0L,"unrepresentable" -> 0L,"deferred" -> 0L) ++ expected)
    assertEquals(counts.complete,!expected.exists((name,n) => n!=0 && Set("unrepresentable","deferred")(name)))
  }

  private val vector=List(1.0,0.0,0.0)

  private def publish(f: FillFixture,owner: String,id: UUID,archive: PostgresArchive,embedding: List[Double] = vector): Unit = {
    val claim=f.store.postgres.claim(Set(f.config.profile),ClaimScope.Owner(owner),300).get
    assertEquals(claim.sessionId,id)
    assert(archive.publishProblems(claim,PiecesPreparationContract.rows(claim,1,embedding)))
  }
  private def legacy(f: FillFixture,owner: String="a",pieces: Int=2): (IngestRequest,UUID) = {
    val request=PiecesPreparationContract.request(pieces,None,0)
    val id=f.store.postgres.ingest(owner,request).sessionId
    publish(f,owner,id,f.legacy)
    (request,id)
  }
  private def checkPieces(result: Counts,expected: (String,Long)*): Unit = {
    assertEquals(result.pieces("examined"),expected.map(_._2).sum)
    assertEquals((result.pieces-"examined").filter(_._2!=0),expected.toMap)
  }
  private def runPieces(f: FillFixture,afterPage: UUID => Unit,hooks: PiecesFillFixture.Hooks): Counts =
    f.fillPieces(_ => IO.unit,0,id => IO.blocking(afterPage(id)),Duration.Zero,IO.sleep,hooks,ListBuffer.empty).unsafeRunSync()

  private def probed[A](f: FillFixture)(wrap: Connection => Connection)(work: FillFixture => A): A = {
    val factory: JdbcConnectionFactory = (url,properties) => wrap(JdbcConnectionFactory.driverManager.open(url,properties))
    Using.resource(Database.withFactory(f.config,f.store.catalog,factory))(db => work(new FillFixture(new PostgresStore(f.config,f.store.catalog,db))))
  }
  private def connectionProbe(c: Connection)(handle: (Method,Array[AnyRef],Array[AnyRef] => AnyRef) => AnyRef): Connection =
    classOf[Connection].cast(Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),(_,method,args) => {
      val parameters=Option(args).getOrElse(Array.empty[AnyRef])
      handle(method,parameters,actual => try method.invoke(c,actual*) catch { case e: InvocationTargetException => throw e.getCause })
    }))

  // Each run gets its own backends: these counters cannot include background work or an earlier run's pending stats.
  private def countTupleWrites[A](f: FillFixture)(work: FillFixture => A): (A,Long) = {
    val written=new AtomicLong()
    val answer=probed(f)(c => connectionProbe(c) { (method,args,invoke) =>
      val changes=if(method.getName=="commit") Sql.one(c,"""SELECT coalesce(sum(n_tup_ins+n_tup_upd+n_tup_del),0)
        FROM pg_stat_xact_user_tables""")(_.getLong(1)).get else 0L
      val result=invoke(args)
      written.addAndGet(changes)
      result
    })(work)
    (answer,written.get())
  }

  test("fills legacy pieces, separates holds and omissions, and reruns without writing tuples") {
    val config=SearchSelectionCases.atFreePort(Fixtures.config())
    PostgresAdapter.database(config,SpaceForm.Piece) { store =>
      val f=new FillFixture(store)
      val (_,missing)=legacy(f)
      val (_,storedForm)=legacy(f)
      val (_,embeddingSpace)=legacy(f)
      val (_,disabledOwner)=legacy(f,"b")
      val (_,disabledIndexing)=legacy(f,"c")
      val (_,noVector)=legacy(f)
      val (_,tooWide)=legacy(f)
      val omitted=f.store.postgres.ingest("a",PiecesPreparationContract.request(2,None,0)).sessionId
      publish(f,"a",omitted,new PostgresArchive(f.db,config) { override protected def piecesCountLimit: Int = 1 })
      val current=f.store.postgres.ingest("a",PiecesPreparationContract.request(1,None,0)).sessionId
      publish(f,"a",current,f.store.postgres)
      val (_,tombstone)=legacy(f)
      f.purge("a",tombstone)
      val unborn=f.ingest("a","never published").sessionId
      ManifestSearchAdapter.enable(f.store,"b",false)
      f.choice("c",IndexingChoice.Disable)
      val earlier=IndexProfileCatalog.current(config.copy(embedding=config.embedding.copy(revision="older-fixture-space")))
      val (storedKey,embeddingKey,vectorKey)=(f.key(storedForm),f.key(embeddingSpace),f.key(noVector))
      f.db.transaction { c =>
        PostgresAdapter.registered(c,earlier,SpaceForm.Piece)
        Sql.exec(c,"UPDATE ch_generations SET retired=true WHERE id=?",storedKey.candidate)
        Sql.exec(c,"UPDATE ch_generations SET profile=? WHERE id=?",earlier.preferred.profile,embeddingKey.candidate)
        Sql.exec(c,"UPDATE ch_chunks SET embedding=NULL WHERE generation=?",vectorKey.candidate)
      }
      val hooks=new PiecesFillFixture.Hooks
      val (first,written)=countTupleWrites(f)(counted => runPieces(counted,id => hooks.refuseLeaf=id==tooWide,hooks))
      assert(written>0)
      val (again,rewritten)=countTupleWrites(f)(_.run())
      assertEquals(rewritten,0L)
      val remaining=List("held-EmbeddingSpace" -> 1L,"held-StoredForm" -> 1L,"held-OwnerDisabled" -> 1L,
        "held-IndexingDisabled" -> 1L,"not-indexed-Count" -> 1L,"not-indexed-Piece" -> 1L,"not-indexed-Vector" -> 1L,"absent" -> 2L)
      assert(first.complete)
      checkPieces(first,(List("installed" -> 1L,"current" -> 1L) ++ remaining)*)
      assertEquals(first.lines.flatMap(line => line.split("session=").drop(1)).toSet,
        Set(storedForm,omitted,tooWide,noVector).map(_.toString))
      assertEquals(f.pins(unborn)._2,None)
      assert(again.complete)
      checkPieces(again,(("current" -> 2L)::remaining)*)
      val token=IdentityCases.readToken(f.db,config,"a")
      val file=ConfigFile.parse(SearchSelectionCases.selected(IdentityCases.json(config,IdentityCases.declared(config)),SearchSelectionCases.shared))
      IdentityCases.standby(file) { server =>
        assertEquals(SearchSelectionCases.hits(server.port,token,PiecesPreparationContract.Marker),Set(missing,current))
      }
    }
  }

  test("an ordinary switch after the page is read is already installed on entry") { fixture { f =>
    val (old,id)=legacy(f)
    val former=f.key(id)
    f.store.postgres.ingest("a",PiecesPreparationContract.request(3,Some(old.source),1))
    var writerPin=Option.empty[ManifestHead]
    val result=runPieces(f,session => {
      assertEquals(session,id)
      publish(f,"a",id,f.store.postgres)
      writerPin=f.pins(id)._2
    },new PiecesFillFixture.Hooks)
    checkPieces(result,"already-installed" -> 1L)
    assert(result.complete && writerPin.nonEmpty)
    assertEquals(f.pins(id)._2,writerPin)
    assertEquals(f.history(former),Vector.empty)
    assertEquals(f.history(f.key(id)).size,1)
  }}

  test("a switch after the entrance snapshots the pointer queues one revisit after the paged walk") { fixture { f =>
    val requests=List(legacy(f),legacy(f)).map((request,id) => id -> request).toMap
    val List(id,other)=f.ids(): @unchecked
    val unpublished=SearchFillWalk.PageSize
    (0 until unpublished).foreach(n => f.ingest("b",s"unpublished session $n"))
    val former=f.key(id)
    f.store.postgres.ingest("a",PiecesPreparationContract.request(3,Some(requests(id).source),1))
    val hooks=new PiecesFillFixture.Hooks
    var calls=Vector.empty[UUID]
    var switched=false
    hooks.committed=() => if(!switched && f.history(former).lastOption.exists(_.state==PiecesPreparationJournal.State.Sealed)) {
      publish(f,"a",id,f.legacy)
      switched=true
    }
    val result=runPieces(f,session => calls :+= session,hooks)
    assert(switched && result.complete)
    assertEquals(calls,Vector(id,other,id))
    checkPieces(result,"installed" -> 2L,"absent" -> unpublished.toLong)
    assertEquals(f.history(former).last.receipt,None)
    val successor=f.key(id)
    assertNotEquals(successor,former)
    val pin=f.pins(id)._2.get.pin
    assertEquals(f.history(successor).map(_.receipt),Vector(Some(PiecesPreparationJournal.Receipt.Installed(pin))))
  }}

  test("a still-stale publication remains incomplete after one revisit") { fixture { f =>
    val (request,id)=legacy(f)
    f.db.searchUnits.write { (_,index,_) =>
      HeadDualWrite.install(index,"a",id,1,request,request.metadata.startedAt.map(Instant.parse))
    }
    val held=f.pins(id)._2
    var calls=Vector.empty[UUID]
    val result=runPieces(f,session => calls :+= session,new PiecesFillFixture.Hooks)
    assertEquals(calls,Vector(id,id))
    checkPieces(result,"stale" -> 1L)
    assert(!result.complete)
    assertEquals(f.pins(id)._2,held)
  }}

  test("the final report includes a pending stale session when the next fill fails") { fixture { f =>
    val requests=List(legacy(f),legacy(f)).map((request,id) => id -> request).toMap
    val List(stale,other)=f.ids(): @unchecked
    val former=f.key(stale)
    f.store.postgres.ingest("a",PiecesPreparationContract.request(3,Some(requests(stale).source),1))
    val lines=ListBuffer.empty[String]
    val fault=StorageFailure(StorageFailureClass.Fault,None,DomainError("test","second session write failed"))
    val seen=ListBuffer.empty[UUID]
    val hooks=new PiecesFillFixture.Hooks
    hooks.committed=() => if(seen.last==stale && f.history(former).lastOption.exists(_.state==PiecesPreparationJournal.State.Sealed))
      publish(f,"a",stale,f.legacy)
    hooks.beforeIndex=Some(_ => if(seen.last==other) throw fault)
    val thrown=intercept[StorageFailure] {
      f.fillPieces(_ => IO.unit,0,id => IO { seen += id; () },Duration.Zero,IO.sleep,hooks,lines).unsafeRunSync()
    }
    assert(thrown eq fault)
    assertEquals(seen.toList,List(stale,other))
    assertNotEquals(f.key(stale),former)
    checkPieces(counted(false,lines.toList),"stale" -> 1L)
  }}

  test("a purge after the pieces page was read is absent, not resurrected") { fixture { f =>
    val (_,id)=legacy(f)
    val result=runPieces(f,session => f.purge("a",session),new PiecesFillFixture.Hooks)
    checkPieces(result,"absent" -> 1L)
    assert(result.complete)
    assert(!f.lives(id)._2.live)
    assertEquals(f.pins(id)._2,None)
  }}

  test("a checkpoint guard held through the command defers just that session; a later run fills it") { fixture { f =>
    legacy(f); legacy(f)
    val List(busy,other)=f.ids(): @unchecked
    val key=f.key(busy)
    val config=IdentityCases.json(f.config,IdentityCases.declared(f.config))
    val (exit,out,err)=f.db.transaction { c =>
      assert(PostgresPiecesFill.tryCheckpoint(c,key))
      command(config)
    }
    assertNotEquals(exit,0,err.mkString("\n"))
    checkPieces(counted(false,out.linesIterator.toList),"deferred" -> 1L,"installed" -> 1L)
    assertEquals(f.pins(busy)._2,None)
    val installed=f.pins(other)._2
    assert(installed.nonEmpty)
    val (later,output,failure)=command(config)
    assertEquals(later,0,failure.mkString("\n"))
    checkPieces(counted(true,output.linesIterator.toList),"installed" -> 1L,"current" -> 1L)
    assert(f.pins(busy)._2.nonEmpty)
    assertEquals(f.pins(other)._2,installed)
  }}

  test("an uncommitted entry creator defers only the contending pieces fill") {
    // Use the piece form so these sessions' shared text does not force both to use the same vector.
    PostgresAdapter.database(Fixtures.config(),SpaceForm.Piece) { store =>
      val f=new FillFixture(store)
      for(_ <- 1 to 2) store.postgres.ingest("a",PiecesPreparationContract.request(2,None,0))
      val List(busy,other)=f.ids(): @unchecked
      publish(f,"a",busy,f.legacy)
      publish(f,"a",other,f.legacy,List(0d,1d,0d))
      val states=ListBuffer.empty[String]
      val attempts=ListBuffer.empty[UUID]
      val first=f.db.searchUnits.writePublicationJoined { (_,_,pieces,_) =>
        // An ordinary append in the same binding, under a different source's guard. Keep its entry uncommitted
        // throughout the fill, without touching either walked session or its checkpoint.
        val source=UUID.randomUUID().toString
        val live=pieces.createIncarnation(source,pieces.incarnation(source))(true)
        val owners=Set("a")
        val authority=ManifestAuthority("entry-creator",None)
        val header=ManifestDescription(Vector.empty,owners,true,false,None)
        val draft=pieces.beginDescription(DescriptionSpec(source,live,DescriptionTarget.Install("v1",None,owners),"v1",header,0))
        val chunk=InputChunk("creator","content",ChunkProvenance("text",None,None,None))
        val expected=StageProgress.append(StageProgress.Empty,chunk,Some(vector))
        val token=pieces.beginStage(StageSpec(source,live,"v1",None,authority,ponygirls.retrieval.lexical.LexicalRule.id,
          ManifestMode.Vectors(f.db.searchUnits.publicationProfile,ManifestVectorForm.Float32),1,draft,owners,Some("a"),None,
          expected.digest,None))(Some(authority))
        assertEquals(pieces.stagePart(token,StagePart.Chunks(0,Vector(chunk),Vector(Some(vector))))(Some(authority)),expected)
        probed(f)(c => connectionProbe(c) { (method,args,invoke) =>
          val result=invoke(args)
          if(method.getName=="prepareStatement" && args(0).toString.startsWith("INSERT INTO pony_retrieval_mf_ann_entries"))
            Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[PreparedStatement]),(_,called,parameters) => {
              try called.invoke(result,Option(parameters).getOrElse(Array.empty[AnyRef])*) catch {
                case e: InvocationTargetException =>
                  e.getCause match {
                    case sql: SQLException => states += sql.getSQLState
                    case _ => ()
                  }
                  throw e.getCause
              }
            })
          else result
        }) { tested =>
          tested.fillPieces(_ => IO.unit,SearchFill.Retries,id => IO { attempts += id; () },Duration.Zero,IO.sleep,
            new PiecesFillFixture.Hooks,ListBuffer.empty).unsafeRunSync()
        }
      }
      assert(!first.complete)
      assertEquals(attempts.toList,List.fill(SearchFill.Retries+1)(busy) :+ other)
      assertEquals(states.toList,List.fill(SearchFill.Retries+1)("55P03"))
      checkPieces(first,"deferred" -> 1L,"installed" -> 1L)
      assertEquals(f.pins(busy)._2,None)
      val installed=f.pins(other)._2
      assert(installed.nonEmpty)
      checkPieces(f.run(),"installed" -> 1L,"current" -> 1L)
      assert(f.pins(busy)._2.nonEmpty)
      assertEquals(f.pins(other)._2,installed)
    }
  }

  test("a lock refusal with failed rollback stops instead of retrying") { fixture { f =>
    val (_,id)=legacy(f)
    val lines=ListBuffer.empty[String]
    val attempts=ListBuffer.empty[UUID]
    f.db.transaction { holder =>
      Sql.exec(holder,"LOCK TABLE ch_chunks IN ACCESS EXCLUSIVE MODE")
      probed(f) { c =>
        var failRollback=false
        connectionProbe(c) { (method,args,invoke) =>
          method.getName match {
            case "prepareStatement" if args(0).toString.startsWith("LOCK TABLE ch_chunks,ch_search_chunks,ch_sources ") =>
              // Exercise the real lock SQLSTATE without depending on an elapsed timeout.
              failRollback=true
              invoke(Array[AnyRef](args(0).toString+" NOWAIT")++args.drop(1))
            case "rollback" if failRollback && args.isEmpty =>
              failRollback=false
              invoke(args)
              throw new SQLException("fixture rollback failure","08006")
            case _ => invoke(args)
          }
        }
      } { tested =>
        val failure=intercept[StorageFailure] {
          tested.fillPieces(_ => IO.unit,SearchFill.Retries,session => IO { attempts += session; () },Duration.Zero,
            IO.sleep,new PiecesFillFixture.Hooks,lines).unsafeRunSync()
        }
        assertEquals(failure.failureClass,StorageFailureClass.LockTimeout)
        assert(failure.origin.getSuppressed.nonEmpty)
      }
    }
    assertEquals(attempts.toList,List(id))
    checkPieces(counted(false,lines.toList))
    checkPieces(f.run(),"installed" -> 1L)
  }}

  test("cancelling between fill units leaves a resumable seal and only one eventual installation") { fixture { f =>
    val (_,id)=legacy(f)
    val key=f.key(id)
    val stopped=new CountDownLatch(1)
    val release=new CountDownLatch(1)
    val interrupted=new java.util.concurrent.atomic.AtomicBoolean()
    val hooks=new PiecesFillFixture.Hooks
    hooks.committed=() => if(f.history(key).lastOption.exists(_.state==PiecesPreparationJournal.State.Sealed)) {
      stopped.countDown()
      try assert(release.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS))
      catch { case stop: InterruptedException => interrupted.set(true); throw stop }
    }
    try {
      val result=(for {
        fiber <- f.fillPieces(_ => IO.unit,0,_ => IO.unit,Duration.Zero,IO.sleep,hooks,ListBuffer.empty).start
        _ <- IO.blocking(assert(stopped.await(UploadHooks.patience.toNanos,TimeUnit.NANOSECONDS))).guarantee(fiber.cancel)
        outcome <- fiber.join
      } yield outcome).unsafeRunSync()
      assert(result.isCanceled && interrupted.get())
    } finally release.countDown()
    val sealedAttempt=f.history(key).last
    assertEquals(sealedAttempt.receipt,None)
    assertEquals(f.pins(id)._2,None)
    checkPieces(f.run(),"installed" -> 1L)
    val pin=f.pins(id)._2.get.pin
    assertEquals(f.history(key),Vector(sealedAttempt.copy(receipt=Some(PiecesPreparationJournal.Receipt.Installed(pin)))))
  }}

  test("invalid pace is refused before configuration is read") {
    val nonexistent=java.nio.file.Path.of("/dev/null","missing.json").toString
    List(List("-1"),List("1.5"),List("9223372036854775808"),List("3","4")).foreach { arguments =>
      val (exit,_,err)=IdentityCases.command((List("search-fill",nonexistent)++arguments)*)
      assertNotEquals(exit,0)
      assert(err.exists(_.contains("pace")),err.mkString("\n"))
    }
    val (exit,_,err)=IdentityCases.command("search-fill",nonexistent,"0")
    assertNotEquals(exit,0)
    assert(!err.exists(_.contains("pace")),err.mkString("\n"))
  }

  test("pace runs after writing pieces, not after recognising a current publication") { fixture { f =>
    val owners=List("a","b").map(owner => f.store.postgres.ingest(owner,PiecesPreparationContract.request(1,None,0)).sessionId -> owner).toMap
    val List(already,id)=f.ids(): @unchecked
    publish(f,owners(already),already,f.store.postgres)
    publish(f,owners(id),id,f.legacy)
    val pauses=ListBuffer.empty[(FiniteDuration,Boolean)]
    val result=f.fillPieces(_ => IO.unit,0,_ => IO.unit,SearchFill.pace(List("27")),pause => IO.blocking {
      pauses += ((pause,f.pins(id)._2.nonEmpty)); ()
    },new PiecesFillFixture.Hooks,ListBuffer.empty).unsafeRunSync()
    checkPieces(result,"installed" -> 1L,"current" -> 1L)
    assertEquals(pauses.toList,List((27.millis,true)))
  }}

  for(retired <- List(true,false)) test(s"refuses a published lineage with a future ${if(retired) "retired end" else "open start"} after repairing heads") { fixture { f =>
    val (_,id)=legacy(f)
    val (_,valid)=legacy(f)
    f.drop(id)
    val generation=f.key(id).candidate
    val assignment=if(retired) "until=g.lineage_version+1" else "since=g.lineage_version+1"
    f.db.transaction(c => assertEquals(Sql.exec(c,s"""UPDATE ch_lineage_segments i SET $assignment FROM ch_generations g
      WHERE g.id=? AND i.lineage=g.lineage AND i.kind='piece' AND i.until IS NULL""",generation),1))
    val (exit,out,err)=command(IdentityCases.json(f.config,IdentityCases.declared(f.config)))
    assertNotEquals(exit,0)
    assert(err.exists(_.contains("invalid-published-lineage")),err.mkString("\n"))
    assert(out.linesIterator.exists(_.contains("pieces-unsafe-lineages=1")))
    assert(f.pins(id)._1.nonEmpty)
    List(id,valid).foreach(session => assertEquals(f.pins(session)._2,None))
  }}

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
  final case class Counts(complete: Boolean,values: Map[String,Long],pieces: Map[String,Long],lines: List[String])
  def counted(complete: Boolean,lines: List[String]): Counts = {
    val fields=lines.last.split(' ').drop(1).map { field =>
      val Array(key,value)=field.split('='): @unchecked
      key -> value.toLong
    }.toMap
    val (pieces,heads)=fields.partition(_._1.startsWith("pieces-"))
    Counts(complete,heads,pieces.map((key,value) => key.stripPrefix("pieces-") -> value),lines)
  }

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
    val legacy=new PostgresArchive(db,config) {
      override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = PiecesFillFixture.noPreparation(lane)
      override protected def installPreparedPieces(work: => Unit): Unit = ()
    }
    def key(id: UUID): PiecesPreparationJournal.Key = PiecesPreparationJournal.Key(id,db.transaction(c =>
      Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",id)(_.getObject(1,classOf[UUID])).get))
    def history(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] =
      db.transaction(c => new PostgresPiecesPreparation(c).history(key))
    def fill(after: UUID => IO[Unit],retries: Int): IO[Counts] =
      fillPieces(after,retries,_ => IO.unit,Duration.Zero,IO.sleep,new PiecesFillFixture.Hooks,ListBuffer.empty)
    def fillPieces(afterHead: UUID => IO[Unit],retries: Int,afterPage: UUID => IO[Unit],pace: FiniteDuration,
        pause: FiniteDuration => IO[Unit],hooks: PiecesFillFixture.Hooks,lines: ListBuffer[String]): IO[Counts] = IO.blocking(db.transaction(EmbeddingLedger.saved)).flatMap { saved =>
      val fill=new SearchFill(db,EmbeddingResolution.declared(config,saved),retries,Duration.Zero) {
        override protected def beforeWrite(id: UUID): IO[Unit] = afterHead(id)
        override protected def beforePieces(id: UUID): IO[Unit] = afterPage(id)
        override protected def pauseAfterPieces(time: FiniteDuration): IO[Unit] = pause(time)
      }
      val published=new SearchFill.PublishedArchive(db,config) {
        override protected def piecesFillLane(lane: PiecesFill.Lane): PiecesFill.Lane = hooks.lane(lane)
      }
      fill.run(published,pace,line => { lines += line; () }).map(done => counted(done,lines.toList))
    }
    def run(after: UUID => Unit = _ => (),retries: Int = 0): Counts = fill(id => IO.blocking(after(id)),retries).unsafeRunSync()
  }
}
