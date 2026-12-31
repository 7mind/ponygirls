package manure.storage.clickhouse

import cats.effect.{Deferred,ExitCode,IO,Ref,Resource}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse}
import java.time.Clock
import ponygirls.wire.Ueba
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import manure.*
import manure.{api as wire}
import manure.storage.{ImportSource,RootLease}
import ponygirls.clickhouse.*
import scala.concurrent.duration.*

final class ClickHouseCollectionSuite extends munit.FunSuite:
  import MainHttpFixture.{Settings,request}

  private val File = "collected.bin"
  private val Horizon = 4.seconds
  private val Chunk = 256 * 1024
  private val Chunks = "retrieval_chunks_v3"
  private val Parked = "retrieval_parked_v3"
  private val ByteTable = "manure_payload_bytes"

  private def configuration(deployment: Deployment,endpoint: Endpoint,inStore: Boolean): IO[Settings] =
    val block = Json.obj((List("url" -> Json.fromString(endpoint.uri.toString),
      "database" -> Json.fromString(endpoint.database),"user" -> Json.fromString(endpoint.user)) ++
      endpoint.passwordFile.toList.map(file => "passwordFile" -> Json.fromString(file.toString)))*)
    MainHttpFixture.configure(deployment.config,deployment.ownerToken) { base => base.mapObject { obj =>
      val store = obj.remove("database").add("storage",Json.fromString("clickhouse")).add("clickhouse",block)
        .add("chunk_bytes",Json.fromInt(Chunk))
      if inStore then store.remove("data_dir").remove("native_mode").remove("posix_library").add("files",Json.fromString("store"))
      else store
    }}

  private def saved(settings: Settings): IO[Settings] = IO.blocking {
    val path = java.nio.file.Files.createTempFile(settings.path.getParent,"collect-",".json")
    java.nio.file.Files.copy(settings.path,path,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    settings.copy(path=path)
  }
  private def config(settings: Settings): IO[Config] = IO.blocking(Config.load(settings.path))
  private def command(settings: Settings): IO[(ExitCode,Vector[String])] = for
    lines <- Ref.of[IO,Vector[String]](Vector.empty)
    code <- Main.runWithError(List("collect-store",settings.path.toString),line => lines.update(_ :+ line))
    logged <- lines.get
  yield (code,logged)
  private def configLine(reason: String): Vector[String] =
    Vector(s"manure failure stage=collect-store code=config error=CollectionConfiguration message=\"$reason\"")
  private def count(db: TestDatabase,query: String): IO[Long] = IO.blocking(db.rows(query).head.whole("n"))
  private def floors(db: TestDatabase): IO[Long] = count(db,"SELECT count() AS n FROM control WHERE kind = 'engine.floor'")
  private def mutations(db: TestDatabase): IO[Long] =
    count(db,"SELECT count() AS n FROM system.mutations WHERE database = currentDatabase()")
  private def stageAge(stage: String): Long = stage.takeWhile(_ != '-').toLong
  private def field(line: String,name: String): String = line.split(' ').find(_.startsWith(name + "=")).get.split('=')(1)
  private def submit(origin: String,settings: Settings,cmd: wire.Command): IO[wire.Result] =
    MainHttpFixture.submit(origin,cmd,Some(settings.ownerToken)).map { (id,response) =>
      assertEquals(response.status,200)
      val answer = response.envelope
      assertEquals(answer.requestId,id)
      answer.result
    }
  private def serving[A](settings: Settings,delay: IO[Unit],log: String => IO[Unit],limits: EngineConfig => EngineConfig)
    (work: String => IO[A]): IO[A] = for
    ready <- Deferred[IO,String]
    result <- IO.race(Main.runServer(settings.path.toString,(origin,_) => ready.complete(origin).void,delay,log,limits),
      ready.get.flatMap(work))
    value <- result match
      case Left(_) => IO.raiseError(new AssertionError("Main exited before the collection scenario completed"))
      case Right(value) => IO.pure(value)
  yield value

  private def init(origin: String,settings: Settings,bytes: Array[Byte]): IO[String] =
    submit(origin,settings,wire.Command.InitUpload("collection",wire.ArtifactKind.File,wire.Visibility.Public,None,
      List(wire.ManifestEntry.File(File,bytes.length.toLong,SecretCodec.sha256(bytes))),Nil,None,None))
      .map(_.asInstanceOf[wire.Result.UploadInitialized].artifactId)
  private def putChunk(origin: String,id: String,token: String,bytes: Array[Byte]): IO[HttpResponse[Array[Byte]]] = IO.blocking {
    val req = HttpRequest.newBuilder(URI.create(s"$origin/api/current/artifacts/$id/chunks?path=$File&offset=0"))
      .header("Authorization","Bearer " + token).header("Content-Type","application/octet-stream").header("Accept",Ueba.MediaType)
      .header("X-Chunk-SHA256",SecretCodec.sha256(bytes)).timeout(java.time.Duration.ofSeconds(15))
      .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build()
    val client = HttpClient.newHttpClient()
    try client.send(req,HttpResponse.BodyHandlers.ofByteArray()) finally client.close()
  }
  private def assertFetched(origin: String,id: String,bytes: Array[Byte],sha: String): IO[Unit] =
    request(origin,"GET",s"/api/current/artifacts/$id/files/$File/content",None).map { contents =>
      assertEquals((contents.status,contents.bytes.toVector),(200,bytes.toVector))
      assertEquals(SecretCodec.sha256(contents.bytes),sha)
    }

  private def proxy(db: TestDatabase): Resource[IO,FaultProxy] =
    Resource.fromAutoCloseable(IO.blocking(new FaultProxy(db.server.uri)))
  private def await(latch: CountDownLatch): IO[Unit] = IO.blocking(Engines.await(latch))

  test("the production request, unit, schedule and collection bounds") {
    ClickHouseLeg.owned.use { (deployment,owned) => IO {
      val engine = EngineConfig.production(owned.database.endpoint)
      assertEquals((deployment.config.requestTimeout,engine.units.duration,StoreCollection.Interval,
        engine.collection.horizon,engine.collection.stagingHorizon),(30.seconds,60.seconds,10.minutes,10.minutes,1.hour))
    }}.unsafeRunSync()
  }

  test("store-backed serving schedules a pass; collect-store needs the serving lease released") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      for
        settings <- configuration(deployment,db.endpoint,true).flatMap(saved)
        filesystem <- configuration(deployment,db.endpoint,false)
        tick <- Queue.unbounded[IO,Unit]
        reports <- Queue.unbounded[IO,String]
        _ <- serving(settings,tick.take,reports.offer,identity) { origin => for
          before <- nonLeaseControl(db)
          refused <- command(settings)
          wrong <- command(filesystem)
          after <- nonLeaseControl(db)
          _ <- IO {
            assert(refused._1 == ExitCode.Error && refused._2.exists(_.contains("code=payload-writer-in-use")),refused)
            assertEquals(wrong._1,ExitCode.Error)
            assertEquals(after,before)
          }
          _ <- tick.offer(())
          reported <- reports.take
          _ <- submit(origin,settings,wire.Command.Whoami())
          floor <- floors(db)
          _ <- IO { assert(field(reported,"stage-floor").toLong > 0,reported); assertEquals(floor,1L) }
        yield () }
        cfg <- config(settings)
        pass <- StoreCollection.command(cfg)
        _ <- IO(assert(!pass.guardLost && pass.stageFloor > 0,pass.line))
      yield ()
    }.unsafeRunSync()
  }

  test("store-backed collect-store leaves empty, unlaid, filesystem and importing stores untouched") {
    def state(db: TestDatabase): IO[(Vector[String],Vector[String])] = IO.blocking {
      val tables = db.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name"))
      val rows = if tables.contains("control") then db.rows("SELECT toJSONString(tuple(*)) AS row FROM control ORDER BY seq, kind, key").map(_.text("row")) else Vector.empty
      (tables,rows)
    }
    def verify(db: TestDatabase,settings: Settings,detail: String): IO[Unit] = for
      before <- state(db)
      result <- command(settings)
      after <- state(db)
      _ <- IO {
        assert(result._1 == ExitCode.Error && result._2.exists(line => line.contains("code=config") && line.contains(detail)),result)
        assertEquals(after,before)
      }
    yield ()
    val emptyAndFilesystem = ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      for
        settings <- configuration(deployment,db.endpoint,true).flatMap(saved)
        fs <- configuration(deployment,db.endpoint,false).flatMap(config)
        _ <- verify(db,settings,"requires a current ClickHouse store")
        _ <- owned.own.createTables(Nil)
        _ <- verify(db,settings,"recorded payload placement")
        _ <- Main.resources(fs).use(_ => IO.unit)
        _ <- verify(db,settings,"recorded payload placement")
      yield ()
    }
    val importing = ClickHouseLeg.owned.use { (deployment,owned) => for
      settings <- configuration(deployment,owned.database.endpoint,true)
      cfg <- config(settings)
      _ <- Resource.make(IO(RootLease.processLocal()))(RootDirectories.close).use { root =>
        val mark = "a" * 64
        new ClickHouseTransfer(owned.own,cfg,root).begin(ImportSource(mark,mark,mark,mark))
      }
      _ <- verify(owned.database,settings,"this store has an unfinished import")
    yield () }
    (emptyAndFilesystem *> importing).unsafeRunSync()
  }

  test("a start raises only the store-backed layout, leaving its identity and excluding the previous layout reader") {
    List(true,false).traverse_ { inStore => ClickHouseLeg.owned.use { (deployment,owned) =>
      for
        settings <- configuration(deployment,owned.database.endpoint,inStore)
        cfg <- config(settings)
        _ <- Main.resources(cfg).use(_ => IO.unit)
        original <- owned.own.read(_.get(ManureKinds.Store,ManureKinds.IdentityKey))
        before <- owned.own.write { view =>
          view.put(Engines.row(ManureKinds.Layout,ManureKinds.LayoutKey,"1"))
          view.head + 1
        }
        _ <- Main.resources(cfg).use(_ => IO.unit)
        oldReader <- owned.own.read(view => StoreLayout.known(view.get(ManureKinds.Layout,ManureKinds.LayoutKey).get)).attempt
        after <- owned.own.read { view => (view.head,view.get(ManureKinds.Store,ManureKinds.IdentityKey)) }
        _ <- IO {
          assertEquals(after._2,original)
          assert(after._1 > before)
          if inStore then assertEquals(oldReader,Left(StoreRefusal(StoreRefusal.Reason.OtherLayout)))
          else assertEquals(oldReader,Right(()))
        }
      yield ()
    }}.unsafeRunSync()
  }

  private def clocked(db: TestDatabase,cfg: Config,endpoint: Endpoint,at: AtomicLong,pace: Option[ManualPace]): Resource[IO,ClickHousePayloadSession] =
    ClickHouseCollectionClock.engine(db,StoreCollection.engineConfig(cfg,endpoint),() => at.get(),pace).flatMap(ClickHousePayloadSession.resource)

  private def layout(session: ClickHousePayloadSession,cfg: Config): Resource[IO,ClickHouseStorage] =
    Resource.make(IO(RootLease.processLocal()))(RootDirectories.close).evalMap { root =>
      val storage = new ClickHouseStorage(session.engine,root,cfg,Clock.systemUTC(),Some(session))
      (storage.binding.migrate() *> storage.binding.initialize(_ => ())).as(storage)
    }

  private def sql(db: TestDatabase,statement: String): IO[Unit] = IO.blocking(db.command(statement))
  private def payloads(db: TestDatabase): IO[Set[String]] = IO.blocking {
    db.rows(s"SELECT payload FROM $ByteTable").map(row => Exact.string(java.util.Base64.getUrlDecoder.decode(row.text("payload")))).toSet
  }
  private def stamp(db: TestDatabase): IO[Long] = IO.blocking(db.rows("SELECT toUnixTimestamp64Milli(now64(3)) AS stamp").head.whole("stamp"))

  test("named upload bytes survive while abandoned and replaced bytes first become eligible after seven days") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val retained = "replacement"
      val replaced = "old-version"
      val abandoned = "abandoned!!"
      val refused = new IllegalStateException("abandon the chunk before publication")
      val bytes = Exact.utf8(retained)
      val receiptHash = SecretCodec.sha256(bytes)
      val opened = 1700000000.0
      val a = Artifact(SecretCodec.artifactId(),"collection",ArtifactKind.File,Visibility.Public,"owner","token",
        Exact.displayTime(opened),opened,None,None,UploadState.Uploading,bytes.length,1,bytes.length,None,opened,
        Manifest.encode(Vector(ManifestEntry(File,false,bytes.length,receiptHash))),Vector.empty,None,None)
      val receipt = Receipt(a.id,File,0L,bytes.length,receiptHash)
      for
        settings <- configuration(deployment,db.endpoint,true)
        cfg <- config(settings)
        staged <- stamp(db)
        clock <- IO(new AtomicLong(staged))
        _ <- clocked(db,cfg,db.endpoint,clock,None).flatMap(s => layout(s,cfg)).use { storage =>
          val p = storage.payloads
          storage.metadata.transaction { tx =>
            tx.put(a)
            p.stage(a)
          } *> storage.metadata.transaction { tx =>
            p.write(a,File,0,Exact.utf8(replaced))
            tx.putReceipt(receipt.copy(sha256=SecretCodec.sha256(Exact.utf8(replaced))))
          } *> storage.metadata.transaction { tx =>
            p.write(a,File,0,Exact.utf8(abandoned))
            tx.deleteReceipt(a.id,File,0L)
            tx.putReceipt(receipt.copy(sha256=SecretCodec.sha256(Exact.utf8(abandoned))))
            throw refused
          }.attempt.flatMap(result => IO(assertEquals(result,Left(refused)))) *> storage.metadata.transaction { tx =>
            p.write(a,File,0,bytes)
            tx.deleteReceipt(a.id,File,0L)
            tx.putReceipt(receipt)
          }
        }
        all = Set(retained,replaced,abandoned)
        before <- payloads(db)
        _ <- IO(assertEquals(before,all))
        _ <- IO(clock.set(staged + 7.days.toMillis - 1))
        _ <- clocked(db,cfg,db.endpoint,clock,None).use { session => for
          _ <- StoreCollection.stored(session,cfg).once
          early <- payloads(db)
          _ <- IO { assertEquals(early,all); clock.incrementAndGet(); () }
          _ <- StoreCollection.stored(session,cfg).once
          exact <- payloads(db)
          _ <- IO { assertEquals(exact,all); clock.incrementAndGet(); () }
          pass <- StoreCollection.stored(session,cfg).once
          left <- payloads(db)
          _ <- layout(session,cfg).use { storage => for
            receipts <- storage.metadata.read(_.receipts(a.id,File))
            body <- IO.blocking(storage.payloads.receiptValid(a,receipt))
            _ <- IO {
              assertEquals(pass.staged.get(ByteTable),Some(2L))
              assertEquals(left,Set(retained))
              assertEquals(receipts,Vector(receipt))
              assert(body)
            }
          yield () }
        yield () }
      yield ()
    }.unsafeRunSync()
  }

  private final class HeldDelete(db: TestDatabase,name: String):
    private var released = false
    def paused: IO[Unit] = sql(db,s"SYSTEM WAIT FAILPOINT $name PAUSE")
    def release: IO[Unit] = IO.defer {
      if released then IO.unit
      else (sql(db,s"SYSTEM NOTIFY FAILPOINT $name") *> sql(db,s"SYSTEM DISABLE FAILPOINT $name")) *> IO { released = true }
    }

  private def holdDelete(db: TestDatabase,name: String): Resource[IO,HeldDelete] =
    Resource.make(sql(db,s"SYSTEM ENABLE FAILPOINT $name").as(new HeldDelete(db,name)))(_.release)

  private def seed(session: ClickHousePayloadSession): IO[Long] =
    for
      _ <- session.writing(_.put(Engines.row("test.collect","removed","first")))
      _ <- session.writing(_.put(Engines.row("test.collect","removed","second")))
      _ <- session.writing(_.delete("test.collect","removed"))
      last <- session.writing(view => { view.put(Engines.row("test.collect","retained","live")); view.head + 1 })
    yield last

  private def expire(owned: ClickHouseDeployment): IO[Unit] = owned.own.write { view =>
    val lease = view.get(ClickHousePayloadLease.Kind,ClickHousePayloadLease.Key).get
    view.put(lease.copy(columns=lease.columns.copy(n1=view.stamp - 1)))
  }

  private def statement(call: WireCall): String = call.parameter("query").getOrElse(call.text)
  private def deleting(call: WireCall): Boolean = statement(call).startsWith("ALTER TABLE") && statement(call).contains(" DELETE WHERE ")

  test("a parked second delete cannot remove rows after handoff or affect the successor's upload") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val bytes = Exact.utf8("uploaded by the successor")
      proxy(db).use { remote =>
        val entered = new CountDownLatch(1)
        val proceed = new CountDownLatch(1)
        val deletes = new AtomicLong
        for
          settings <- configuration(deployment,db.endpoint,true)
          cfg <- config(settings)
          now <- stamp(db)
          clock <- IO(new AtomicLong(now))
          base <- clocked(db,cfg,db.endpoint,clock,None).use(s => layout(s,cfg).use(_ => seed(s)))
          _ <- IO(clock.set(now + 1.hour.toMillis))
          _ <- clocked(db,cfg,db.endpoint.copy(uri=remote.uri),clock,None).use { old =>
            val countOld = count(db,s"SELECT count() AS n FROM control WHERE seq <= $base")
            for
              before <- countOld
              _ <- IO(remote.arm(call => deleting(call) && deletes.incrementAndGet() == 2,Fault.Pause(entered,proceed)))
              _ <- StoreCollection.stored(old,cfg).once.background.use { result =>
                (await(entered) *> holdDelete(db,"mt_pause_before_register_mutation").use { hold => for
                  _ <- IO(proceed.countDown())
                  _ <- hold.paused
                  first <- countOld
                  _ <- IO(assert(first < before,(first,before)))
                  _ <- expire(owned)
                  _ <- serving(settings,IO.never,_ => IO.unit,identity) { origin => for
                    id <- init(origin,settings,bytes)
                    response <- putChunk(origin,id,settings.ownerToken,bytes)
                    _ <- IO(assertEquals(response.statusCode(),200))
                    _ <- submit(origin,settings,wire.Command.FinishUpload(id))
                    _ <- hold.release
                    pass <- result.flatMap(_.embedNever)
                    left <- countOld
                    _ <- IO {
                      assert(pass.guardLost,pass.line)
                      assertEquals(left,first)
                      assertEquals(remote.calls.count(deleting),2)
                    }
                    _ <- assertFetched(origin,id,bytes,SecretCodec.sha256(bytes))
                  yield () }
                yield () }).guarantee(IO(proceed.countDown()))
              }
            yield ()
          }
        yield ()
      }
    }.unsafeRunSync()
  }

  test("a lost delete submission can register after an empty check; the same holder cannot clear its mark") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val user = db.name + "_writer"
      val restricted = Resource.make(sql(db,s"CREATE USER $user HOST LOCAL"))(_ => sql(db,s"DROP USER $user"))
      restricted.use { _ => proxy(db).use { remote =>
        val held = new Held
        for
          settings <- configuration(deployment,db.endpoint,true)
          cfg <- config(settings)
          _ <- sql(db,s"GRANT SELECT, INSERT, CREATE TABLE ON ${db.name}.* TO $user")
          _ <- sql(db,s"GRANT TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree TO $user")
          denied <- configuration(deployment,db.endpoint.copy(user=user,passwordFile=None),true).flatMap(config)
          now <- stamp(db)
          clock <- IO(new AtomicLong(now))
          _ <- clocked(db,cfg,db.endpoint,clock,None).use(s => layout(s,cfg).use(_ => seed(s)))
          _ <- IO(clock.set(now + 1.hour.toMillis))
          _ <- clocked(db,cfg,db.endpoint.copy(uri=remote.uri),clock,None).use { holder =>
            val pass = StoreCollection.stored(holder,cfg).once
            (for
              _ <- IO(remote.arm(deleting,Fault.Hold(held)))
              failed <- pass.attempt
              _ <- await(held.arrived)
              empty <- holder.engine.settleDeletes(Nil)
              later <- pass.attempt
              _ <- IO {
                val interrupted = Main.failureLine(failed.swap.toOption.get)._2
                assert(interrupted.contains("code=collection-interrupted") && interrupted.contains("reason=store-unavailable") &&
                  interrupted.contains("mark=written"),interrupted)
                assert(empty)
                val line = Main.failureLine(later.swap.toOption.get)._2
                assert(line.contains("code=collection-restart-required"),line)
              }
              response <- IO.blocking(held.release())
              registered <- mutations(db)
              _ <- IO {
                assert(response.startsWith("HTTP/1.1 200"),response)
                assertEquals(registered,1L)
                assertEquals(remote.calls.count(deleting),1)
              }
              _ <- expire(owned)
              refused <- Main.resources(denied).use(_ => IO.unit).attempt
              _ <- IO {
                val line = Main.failureLine(refused.swap.toOption.get)._2
                assert(line.contains("code=collection-settle-not-permitted"),line)
              }
              _ <- Main.resources(cfg).use(_ => IO.unit)
              _ <- Main.resources(denied).use(_ => IO.unit)
            yield ()).guarantee(IO(held.abandon()))
          }
        yield ()
      }}
    }.unsafeRunSync()
  }

  test("standalone collection refuses absent and incompatible staged tables without writing collection rows") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val parked = Parked
      def control = IO.blocking {
        db.rows(s"SELECT toJSONString(tuple(*)) AS row FROM control WHERE kind NOT IN ('commit','${ClickHousePayloadLease.Kind}') " +
          "ORDER BY seq, kind, key").map(_.text("row"))
      }
      def verify(settings: Settings): IO[Unit] = for
        before <- control
        result <- command(settings)
        after <- control
        _ <- IO {
          assert(result._1 == ExitCode.Error,result)
          assertEquals(after,before)
        }
      yield ()
      for
        settings <- configuration(deployment,db.endpoint,true)
        cfg <- config(settings)
        _ <- Main.resources(cfg).use(_ => IO.unit)
        _ <- sql(db,s"DROP TABLE $parked SYNC")
        _ <- verify(settings)
        _ <- sql(db,s"CREATE TABLE $parked (value String) ENGINE = MergeTree ORDER BY value")
        _ <- verify(settings)
      yield ()
    }.unsafeRunSync()
  }

  private def nonLeaseControl(db: TestDatabase): IO[Vector[String]] = IO.blocking {
    db.rows(s"SELECT toJSONString(tuple(*)) AS row FROM control WHERE kind NOT IN ('commit','${ClickHousePayloadLease.Kind}') " +
      "ORDER BY seq, kind, key").map(_.text("row"))
  }

  private def retiredCollector(db: TestDatabase,retired: StagedTable): Resource[IO,String] =
    val user = db.name + "_collector"
    val ordinary = List(Chunks,Parked,ByteTable)
    Resource.make(sql(db,s"CREATE USER $user HOST LOCAL").as(user))(_ => sql(db,s"DROP USER $user")).evalTap { who =>
      sql(db,retired.create) *>
        sql(db,s"GRANT SHOW TABLES, ALTER DELETE ON ${db.name}.* TO $who") *>
        sql(db,s"GRANT SELECT, INSERT ON ${db.name}.control, SELECT, INSERT ON ${db.name}.incarnation TO $who") *>
        sql(db,s"GRANT SELECT ON system.mutations, CREATE TEMPORARY TABLE ON *.* TO $who") *>
        ordinary.traverse_(name => sql(db,s"GRANT SELECT(stage) ON ${db.name}.$name TO $who"))
    }

  test("standalone collection refuses a retired stage without SELECT before any collection write") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val dimensions = 127
      val retired = StagedTable(s"retrieval_vectors_$dimensions",List(StagedColumn.Vector("embedding",dimensions)))
      for
        cfg <- configuration(deployment,db.endpoint,true).flatMap(config)
        _ <- Main.resources(cfg).use(_ => IO.unit)
        _ <- retiredCollector(db,retired).use { user => for
          settings <- configuration(deployment,db.endpoint.copy(user=user,passwordFile=None),true)
          before <- nonLeaseControl(db)
          result <- command(settings)
          after <- nonLeaseControl(db)
          _ <- IO {
            assert(result._1 == ExitCode.Error && result._2.exists(line =>
              line.contains("code=collection-not-permitted") && line.contains(s"SELECT(stage) ON ${db.name}.${retired.name}")),result)
            assertEquals(after,before)
          }
        yield () }
      yield ()
    }.unsafeRunSync()
  }

  test("standalone collection records no mark when a grant is withdrawn between its two admission checks") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val dimensions = 131
      val retired = StagedTable(s"retrieval_vectors_$dimensions",List(StagedColumn.Vector("embedding",dimensions)))
      val grant = s"ALTER DELETE ON ${db.name}.${retired.name}"
      val (entered,proceed) = (new CountDownLatch(1),new CountDownLatch(1))
      val checks = new AtomicLong
      for
        cfg <- configuration(deployment,db.endpoint,true).flatMap(config)
        _ <- Main.resources(cfg).use(_ => IO.unit)
        _ <- retiredCollector(db,retired).use { user => proxy(db).use { remote => for
          _ <- sql(db,s"GRANT SELECT(stage) ON ${db.name}.${retired.name} TO $user")
          settings <- configuration(deployment,db.endpoint.copy(uri=remote.uri,user=user,passwordFile=None),true)
          before <- nonLeaseControl(db)
          _ <- IO(remote.arm(call => statement(call).startsWith("CHECK GRANT ALTER DELETE ON ") && checks.incrementAndGet() == 2,
            Fault.Pause(entered,proceed)))
          result <- command(settings).background.use { response =>
            (await(entered) *> sql(db,s"REVOKE $grant FROM $user") *> IO(proceed.countDown()) *>
              response.flatMap(_.embedNever)).guarantee(IO(proceed.countDown()))
          }
          after <- nonLeaseControl(db)
          _ <- IO {
            assert(result._1 == ExitCode.Error && result._2.exists(line => line.contains("code=collection-not-permitted") && line.contains(grant)),result)
            assertEquals(after,before)
            assert(!remote.calls.exists(deleting))
          }
        yield () }}
      yield ()
    }.unsafeRunSync()
  }

  private def oldPayload(db: TestDatabase): IO[Unit] = stamp(db).flatMap { now =>
    val opened = now - 8.days.toMillis
    sql(db,s"INSERT INTO $ByteTable VALUES ('manure.payload', 'old', '$opened-old', 0, 'Yg==')")
  }

  List(true,false).foreach { revoke =>
    val scenario = if revoke then "names a denied payload delete" else "keeps a lost payload delete answer uncertain"
    test(s"standalone collection $scenario") {
      ClickHouseLeg.owned.use { (deployment,owned) =>
        val db = owned.database
        val dimensions = 139
        val retired = StagedTable(s"retrieval_vectors_$dimensions",List(StagedColumn.Vector("embedding",dimensions)))
        val grant = s"ALTER DELETE ON ${db.name}.$ByteTable"
        val (entered,proceed,answered) = (new CountDownLatch(1),new CountDownLatch(1),new CountDownLatch(1))
        def submission(call: WireCall): Boolean = deleting(call) && statement(call).startsWith(s"ALTER TABLE $ByteTable ")
        for
          cfg <- configuration(deployment,db.endpoint,true).flatMap(config)
          _ <- Main.resources(cfg).use(_ => IO.unit)
          _ <- oldPayload(db)
          _ <- retiredCollector(db,retired).use { user => proxy(db).use { remote => for
            _ <- sql(db,s"GRANT SELECT(stage) ON ${db.name}.${retired.name} TO $user")
            settings <- configuration(deployment,db.endpoint.copy(uri=remote.uri,user=user,passwordFile=None),true)
            _ <- IO(remote.arm(submission,if revoke then Fault.Pause(entered,proceed) else Fault.DropAnswer(() => answered.countDown())))
            result <- command(settings).background.use { response =>
              val interrupt = if revoke then await(entered) *> sql(db,s"REVOKE $grant FROM $user") *> IO(proceed.countDown())
                else await(answered)
              (interrupt *> response.flatMap(_.embedNever)).guarantee(IO(proceed.countDown()))
            }
            floor <- floors(db)
            marks <- count(db,"SELECT count() AS n FROM control WHERE kind = 'manure.payload.collection' AND NOT deleted")
            _ <- IO {
              assertEquals(result._1,ExitCode.Error)
              val line = result._2.head
              assert(line.contains("code=collection-interrupted") && line.contains("floor=written mark=written"),line)
              if revoke then assert(line.contains("reason=collection-not-permitted") && line.contains(s"missing $grant"),line)
              else assert(line.contains("reason=store-unavailable") && !line.contains("ALTER DELETE"),line)
              assertEquals((floor,marks,remote.calls.count(submission)),(1L,1L,1))
            }
          yield () }}
        yield ()
      }.unsafeRunSync()
    }
  }

  test("lease loss after the floor commits but before the first delete reports an interrupted command and only writes the floor") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val (entered,proceed) = (new CountDownLatch(1),new CountDownLatch(1))
      val looks = new AtomicLong
      for
        cfg <- configuration(deployment,db.endpoint,true).flatMap(config)
        _ <- Main.resources(cfg).use(_ => IO.unit)
        _ <- oldPayload(db)
        _ <- proxy(db).use { remote => for
          settings <- configuration(deployment,db.endpoint.copy(uri=remote.uri),true)
          before <- nonLeaseControl(db)
          _ <- IO(remote.arm(call => call.parameter("param_guard_holder").nonEmpty && looks.incrementAndGet() == 2,
            Fault.Pause(entered,proceed)))
          result <- command(settings).background.use { response =>
            (await(entered) *> expire(owned) *> IO(proceed.countDown()) *>
              response.flatMap(_.embedNever)).guarantee(IO(proceed.countDown()))
          }
          after <- nonLeaseControl(db)
          floor <- IO.blocking(db.rows("SELECT toJSONString(tuple(*)) AS row FROM control WHERE kind = 'engine.floor'").map(_.text("row")))
          _ <- IO {
            assert(result._1 == ExitCode.Error && result._2.exists(line => line.contains("code=collection-interrupted") &&
              line.contains("floor=written mark=unchanged") && line.contains("reason=collection-guard-lost")),result)
            assertEquals(floor.size,1)
            assertEquals(after,before ++ floor)
            assert(!remote.calls.exists(deleting))
          }
        yield () }
      yield ()
    }.unsafeRunSync()
  }

  test("a post-submit mutation poll cannot clear the mark when target access disappears only for that poll") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val dimensions = 137
      val retired = StagedTable(s"retrieval_vectors_$dimensions",List(StagedColumn.Vector("embedding",dimensions)))
      val failpoint = "mt_mutate_task_pause_in_prepare"
      val polls = new AtomicLong
      val filtered = new java.util.concurrent.atomic.AtomicBoolean
      for
        cfg <- configuration(deployment,db.endpoint,true).flatMap(config)
        _ <- Main.resources(cfg).use(_ => IO.unit)
        _ <- oldPayload(db)
        _ <- retiredCollector(db,retired).use { user => for
          _ <- sql(db,s"GRANT SELECT(stage) ON ${db.name}.${retired.name} TO $user")
          endpoint = db.endpoint.copy(user=user,passwordFile=None)
          restricted <- configuration(deployment,endpoint,true).flatMap(config)
          settings = StoreCollection.engineConfig(restricted,endpoint)
          grants = s"SHOW TABLES, ALTER DELETE, SELECT(stage) ON ${db.name}.$ByteTable"
          _ <- holdDelete(db,failpoint).use { hold =>
            Resource.fromAutoCloseable(IO(HttpWire(endpoint,settings.connectTimeout,settings.maxAnswerBytes))).flatMap { real =>
              val switched = new Wire:
                def send(request: WireRequest): WireAnswer =
                  val text = request.query.toMap.getOrElse("query",Exact.string(request.body))
                  if request.query.contains("param_table" -> ByteTable) && text.contains("count() AS unfinished") && polls.incrementAndGet() == 2 then
                    db.command(s"SYSTEM WAIT FAILPOINT $failpoint PAUSE")
                    db.command(s"REVOKE $grants FROM $user")
                    try
                      val answer = real.send(request)
                      val json = CurrentWire.parse(Exact.string(answer.body)).hcursor
                      filtered.set(json.get[Long]("unfinished").contains(0L))
                      answer
                    finally db.command(s"GRANT $grants TO $user")
                  else real.send(request)
              ClickHouseCollectionClock.over(settings,switched).flatMap(ClickHousePayloadSession.resource)
            }.use { holder => for
              result <- StoreCollection.stored(holder,restricted).once.attempt
              mark <- holder.engine.read(holder.lease.passMark)
              pending <- count(db,s"SELECT count() AS n FROM system.mutations WHERE database = currentDatabase() AND table = '$ByteTable' AND NOT is_done")
              _ <- IO {
                val line = Main.failureLine(result.swap.toOption.get)._2
                assert(line.contains("code=collection-interrupted") && line.contains(s"SHOW TABLES ON ${db.name}.$ByteTable"),line)
                assertEquals(polls.get(),2L)
                assert(filtered.get(),"the temporarily filtered list really looked empty")
                assertEquals(pending,1L)
                assert(mark.nonEmpty)
              }
              _ <- hold.release
            yield () }
          }
        yield () }
      yield ()
    }.unsafeRunSync()
  }

  test("a visible successor settles a pass that marked a retired vector table which was dropped") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val dimensions = 119
      val retired = StagedTable(s"retrieval_vectors_$dimensions",List(StagedColumn.Vector("embedding",dimensions)))
      val user = db.name + "_writer"
      val restricted = Resource.make(sql(db,s"CREATE USER $user HOST LOCAL"))(_ => sql(db,s"DROP USER $user"))
      restricted.use { _ => for
        settings <- configuration(deployment,db.endpoint,true)
        cfg <- config(settings)
        _ <- Main.resources(cfg).use(_ => IO.unit)
        _ <- sql(db,retired.create)
        _ <- ClickHouseLeg.engine(db).flatMap(ClickHousePayloadSession.resource).use { holder =>
          // Equivalent to a crash after arming a pass but before any deletion. No delete is needed on the empty table.
          holder.lease.beginPass(List(retired.name))
        }
        _ <- List("control","incarnation",Chunks,Parked,ByteTable).traverse_ { name =>
          sql(db,s"GRANT SELECT, INSERT, CREATE TABLE ON ${db.name}.$name TO $user")
        }
        _ <- sql(db,s"GRANT TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree TO $user")
        _ <- sql(db,s"GRANT SELECT ON system.mutations, CREATE TEMPORARY TABLE ON *.* TO $user")
        hidden <- configuration(deployment,db.endpoint.copy(user=user,passwordFile=None),true).flatMap(config)
        denied <- Main.resources(hidden).use(_ => IO.unit).attempt
        _ <- IO {
          val line = Main.failureLine(denied.swap.toOption.get)._2
          assert(line.contains("code=collection-settle-not-permitted") && line.contains(retired.name),line)
        }
        _ <- sql(db,s"DROP TABLE ${retired.name} SYNC")
        _ <- Main.resources(cfg).use(_ => IO.unit)
        _ <- Main.resources(hidden).use(_ => IO.unit)
      yield () }
    }.unsafeRunSync()
  }

  test("after an interrupted pass a successor without visibility refuses, and one with visibility settles before serving") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val user = db.name + "_writer"
      val restricted = Resource.make(sql(db,s"CREATE USER $user HOST LOCAL"))(_ => sql(db,s"DROP USER $user"))
      val unfinished = count(db,"SELECT count() AS n FROM system.mutations WHERE database = currentDatabase() AND NOT is_done")
      restricted.use { _ => proxy(db).use { remote =>
        val entered = new CountDownLatch(1)
        val proceed = new CountDownLatch(1)
        val looks = new AtomicLong
        val pace = new ManualPace
        for
          settings <- configuration(deployment,db.endpoint,true)
          cfg <- config(settings)
          _ <- Main.resources(cfg).use(_ => IO.unit)
          _ <- sql(db,s"GRANT SELECT, INSERT, CREATE TABLE ON ${db.name}.* TO $user")
          _ <- sql(db,s"GRANT TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree TO $user")
          denied <- configuration(deployment,db.endpoint.copy(user=user,passwordFile=None),true).flatMap(config)
          _ <- Main.resources(denied).use(_ => IO.unit)
          beforeRefusal <- nonLeaseControl(db)
          withoutPrivileges <- StoreCollection.command(denied).attempt
          afterRefusal <- nonLeaseControl(db)
          _ <- IO {
            assertEquals(afterRefusal,beforeRefusal)
            val line = Main.failureLine(withoutPrivileges.swap.toOption.get)._2
            assert(line.contains("code=collection-not-permitted") && line.contains("SELECT ON system.mutations"),line)
          }
          now <- stamp(db)
          clock <- IO(new AtomicLong(now))
          _ <- clocked(db,cfg,db.endpoint,clock,None).use(seed)
          _ <- IO(clock.set(now + 1.hour.toMillis))
          _ <- clocked(db,cfg,db.endpoint,clock,Some(pace)).use { old =>
            holdDelete(db,"mt_mutate_task_pause_in_prepare").use { hold => for
              _ <- IO(pace.duringNextPause(() => pace.advance(CollectionLimits.production.deleteWait)))
              _ <- StoreCollection.stored(old,cfg).once.background.use { result =>
                (hold.paused *> result.flatMap(_.embedNever).flatMap(report => IO(assert(report.unfinished.nonEmpty,report.line))))
                  .onCancel(hold.release)
              }
              _ <- expire(owned)
              refused <- Main.resources(denied).use(_ => IO.unit).attempt
              _ <- IO {
                val line = Main.failureLine(refused.swap.toOption.get)._2
                assert(line.contains("code=collection-settle-not-permitted") && line.contains("SELECT ON system.mutations"),line)
              }
              cutoff <- IO(new ManualPace)
              _ <- IO(cutoff.duringNextPause(() => cutoff.advance(CollectionLimits.production.deleteWait)))
              timedOut <- clocked(db,cfg,db.endpoint,clock,Some(cutoff)).flatMap(s => layout(s,cfg)).use(_ => IO.unit).attempt
              _ <- IO {
                val line = Main.failureLine(timedOut.swap.toOption.get)._2
                assert(line.contains("code=collection-settle-unfinished"),line)
              }
              successor <- configuration(deployment,db.endpoint.copy(uri=remote.uri),true).flatMap(config)
              ready <- Deferred[IO,Unit]
              _ <- IO(remote.arm(call => statement(call).contains("FROM system.mutations") && looks.incrementAndGet() == 2,
                Fault.Pause(entered,proceed)))
              _ <- Main.resources(successor).use(_ => ready.complete(())).background.use { result =>
                (for
                  _ <- await(entered)
                  pending <- unfinished
                  appeared <- ready.tryGet
                  _ <- IO { assert(pending > 0); assertEquals(appeared,None) }
                  _ <- hold.release
                  _ <- IO(proceed.countDown())
                  _ <- result.flatMap(_.embedNever)
                  after <- unfinished
                  _ <- IO(assertEquals(after,0L))
                yield ()).guarantee(IO(proceed.countDown()))
              }
              _ <- Main.resources(denied).use(_ => IO.unit)
            yield () }
          }
        yield ()
      }}
    }.unsafeRunSync()
  }

  test("a filesystem collect-store claims the same root as serve; it refuses a held or different root and runs once released") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      for
        settings <- configuration(deployment,db.endpoint,false)
        cfg <- config(settings)
        _ <- Main.resources(cfg).use { _ => for
          before <- owned.own.read(_.head)
          result <- command(settings)
          after <- owned.own.read(_.head)
          _ <- IO {
            assertEquals(result,(ExitCode.Error,configLine("collect-store requires the payload root to be released")))
            assertEquals(after,before)
          }
        yield () }
        wrong <- BackendFixture.temporary.use { dir => StoreCollection.command(cfg.copy(payloadDirectory=Some(dir))).attempt }
        _ <- IO(assertEquals(wrong.left.toOption.map(error => Main.failureLine(
          ponygirls.runtime.StartFailure.StageFailure(StoreCollection.Stage,None,error))._2).toVector,
          configLine("collect-store requires the store's verified filesystem payload root")))
        exit <- command(settings)
        floor <- floors(db)
        _ <- IO { assertEquals(exit,(ExitCode.Success,Vector.empty)); assertEquals(floor,1L) }
      yield ()
    }.unsafeRunSync()
  }

  test("unsafe-off cannot use a different physical root to collect beside a server") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      for
        settings <- configuration(deployment,db.endpoint,false)
        cfg <- config(settings)
        _ <- Main.resources(cfg).use { _ => BackendFixture.temporary.use { other => for
          before <- owned.own.read(_.head)
          result <- StoreCollection.command(cfg.copy(payloadDirectory=Some(other),rootBinding=RootBindingMode.UnsafeOff)).attempt
          after <- owned.own.read(_.head)
          floor <- floors(db)
          _ <- IO {
            val classified = result.left.toOption.map(error => Main.failureLine(
              ponygirls.runtime.StartFailure.StageFailure(StoreCollection.Stage,None,error))._2).toVector
            assertEquals(classified,configLine("collect-store requires the store's verified filesystem payload root"))
            assertEquals((after,floor),(before,0L))
          }
        yield () }}
      yield ()
    }.unsafeRunSync()
  }

  test("collect-store writes nothing on a pristine, importing or foreign-layout store") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val current = configLine("collect-store requires a current ClickHouse store; migrate it first")
      for
        settings <- configuration(deployment,db.endpoint,false)
        cfg <- config(settings)
        empty <- command(settings)
        pristine <- owned.pristine
        _ <- IO { assertEquals(empty,(ExitCode.Error,current)); assert(pristine) }
        _ <- RootDirectories.resource(cfg,true).use { fs =>
          val mark = "a" * 64
          new ClickHouseTransfer(owned.own,cfg,fs.lease).begin(ImportSource(mark,mark,mark,mark))
        }
        importingHead <- owned.own.read(_.head)
        importing <- command(settings)
        afterImport <- owned.own.read(_.head)
        _ <- owned.own.write { view =>
          view.delete(ManureKinds.Root,ClickHouseTransfer.Key)
          view.put(Engines.row(ManureKinds.Layout,ManureKinds.LayoutKey,"foreign"))
        }
        wrongHead <- owned.own.read(_.head)
        wrong <- command(settings)
        afterWrong <- owned.own.read(_.head)
        deleted <- mutations(db)
        _ <- IO {
          assertEquals(importing,(ExitCode.Error,configLine("this store has an unfinished import; resume with migrate-store")))
          assertEquals(wrong,(ExitCode.Error,current))
          assertEquals((afterImport,afterWrong,deleted),(importingHead,wrongHead,0L))
        }
      yield ()
    }.unsafeRunSync()
  }

  test("the schedule and collect-store name every missing grant without writing a floor or sending a mutation") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val restricted = db.name + "_writer"
      val user = Resource.make(IO.blocking(db.command(s"CREATE USER $restricted HOST LOCAL")))(_ =>
        IO.blocking(db.command(s"DROP USER $restricted")))
      val tables = List("control",Chunks,Parked)
      val grants = tables.map(table => s"ALTER DELETE ON ${db.name}.$table") :+ "SELECT ON system.mutations"
      val line = "manure failure stage=collect-store code=collection-not-permitted error=CollectionNotPermitted message=\"missing " +
        grants.mkString(", ") + "; deleted data stays until the missing privileges are granted\""
      user.use { _ => for
        settings <- configuration(deployment,db.endpoint,false)
        original <- config(settings)
        _ <- Main.resources(original).use(_ => IO.unit)
        _ <- IO.blocking(db.command(s"GRANT SELECT, INSERT, CREATE TABLE ON ${db.name}.* TO $restricted"))
        _ <- IO.blocking(db.command(s"GRANT TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree TO $restricted"))
        denied <- configuration(deployment,db.endpoint.copy(user=restricted,passwordFile=None),false)
        before <- owned.own.read(_.head)
        refused <- command(denied)
        after <- owned.own.read(_.head)
        seen <- Deferred[IO,String]
        _ <- serving(denied,IO.sleep(100.millis),text => seen.complete(text).void,identity) { origin => for
          notice <- seen.get
          _ <- submit(origin,denied,wire.Command.Whoami())
          _ <- IO(assertEquals(notice,line))
        yield () }
        floor <- floors(db)
        deleted <- mutations(db)
        _ <- IO {
          assertEquals(refused,(ExitCode.Error,Vector(line)))
          assertEquals((after,floor,deleted),(before,0L,0L))
        }
      yield () }
    }.unsafeRunSync()
  }

  test("the serving collector waits for its interval, does not overlap, and logs its pass before shutdown completes") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      proxy(db).use { remote =>
        val entered = new CountDownLatch(1)
        val release = new CountDownLatch(1)
        val interval = 200.millis
        def granting(call: WireCall): Boolean = call.text.startsWith("CHECK GRANT ALTER DELETE ON")
        for
          settings <- configuration(deployment,db.endpoint.copy(uri=remote.uri),false)
          started <- Deferred[IO,FiniteDuration]
          ready <- Deferred[IO,String]
          reports <- Ref.of[IO,Vector[String]](Vector.empty)
          _ <- IO(remote.arm(granting,Fault.Pause(entered,release)))
          delay = IO.monotonic.flatMap(started.complete).void *> IO.sleep(interval)
          server = Main.runServer(settings.path.toString,(origin,_) => ready.complete(origin).void,delay,line => reports.update(_ :+ line),identity)
          _ <- Resource.make(server.start)(fiber => IO(release.countDown()) *> fiber.cancel).use { fiber => for
            origin <- ready.get
            waiting <- started.get
            _ <- await(entered)
            now <- IO.monotonic
            _ <- submit(origin,settings,wire.Command.Whoami())
            stopped <- Deferred[IO,Unit]
            cancel <- (fiber.cancel *> stopped.complete(())).start
            _ <- IO.sleep(interval * 2)
            ended <- stopped.tryGet
            passes <- IO(remote.calls.count(granting))
            _ <- IO(release.countDown())
            _ <- cancel.joinWithNever
            _ <- IO {
              assert(now - waiting >= interval)
              assertEquals(ended,None)
              assertEquals(passes,1)
            }
          yield () }
          lines <- reports.get
          _ <- IO {
            assertEquals(remote.calls.count(granting),1)
            assertEquals(lines.size,1)
            assert(lines.head.startsWith("manure collection head="),lines.head)
          }
        yield ()
      }
    }.unsafeRunSync()
  }

  test("the serving schedule retries a failed statement after its interval and reclaims only after both horizons") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      proxy(db).use { remote =>
        val interval = 500.millis
        val nextPass = new AtomicLong
        val retrying = new CountDownLatch(1)
        val resume = new CountDownLatch(1)
        val bytes = Exact.utf8("filesystem file kept during collection")
        val digest = SecretCodec.sha256(bytes)
        val kind = "test.collection.schedule"
        val marker = "abandoned-projection"
        def collecting(call: WireCall): Boolean = call.text.startsWith("CHECK GRANT ALTER DELETE ON")
        def physical: IO[(Long,Long)] = count(db,s"SELECT count() AS n FROM control WHERE kind = '$kind'")
          .product(count(db,s"SELECT count() AS n FROM $Chunks WHERE body = '$marker'"))
        def bounds(engine: EngineConfig): EngineConfig = engine.copy(units=engine.units.copy(duration=2.seconds),
          collection=engine.collection.copy(horizon=Horizon,stagingHorizon=Horizon))
        for
          settings <- configuration(deployment,db.endpoint.copy(uri=remote.uri),false)
          armed <- Deferred[IO,Unit]
          reports <- Queue.unbounded[IO,(Long,String)]
          _ <- IO {
            remote.arm(collecting,Fault.DropRequest)
            remote.arm(call => collecting(call) && { nextPass.set(System.nanoTime()); true },Fault.Pause(retrying,resume))
          }
          _ <- serving(settings,armed.get *> IO.sleep(interval),line => IO(System.nanoTime()).flatMap(at => reports.offer(at -> line)),bounds) { origin =>
            ClickHouseEngine.resource(bounds(EngineConfig.production(db.endpoint))).use { fixture =>
              for
                kept <- init(origin,settings,bytes)
                put <- putChunk(origin,kept,settings.ownerToken,bytes)
                _ <- IO(assertEquals(put.statusCode(),200))
                _ <- submit(origin,settings,wire.Command.FinishUpload(kept))
                table <- fixture.read(ponygirls.retrieval.clickhouse.CollectionTables.in(_,ClickHouseStorage.Namespace).find(_.name == Chunks).get)
                abandoned <- fixture.staging { stages =>
                  val stage = stages.open(table,"manure",marker)
                  stage.insert(List(StagedRow(0, table.columns.map {
                // One value a column of the adapter's table as it is declared here: the fixture follows its layout.
                case StagedColumn.Text("chunk_id") => StagedValue.Text("id")
                case StagedColumn.Text("body") => StagedValue.Text(marker)
                case StagedColumn.Text(_) | StagedColumn.SearchableText(_) => StagedValue.Text("")
                case StagedColumn.Texts(_, _) => StagedValue.Texts(Vector.empty)
                case StagedColumn.Wholes(_) => StagedValue.Wholes(Vector.empty)
                case StagedColumn.Vector(_, dimension) => StagedValue.Vector(Vector.fill(dimension)(0f))
              })))
                  stageAge(stage.id)
                }
                _ <- fixture.write(_.put(Engines.row(kind,"replace","old")))
                _ <- fixture.write(_.put(Engines.row(kind,"replace","new")))
                _ <- fixture.write(_.put(Engines.row(kind,"delete","deleted")))
                (deleted,deletedAt) <- fixture.write { view => view.delete(kind,"delete"); (view.head + 1,view.stamp) }
                _ <- armed.complete(())
                failed <- reports.take
                _ <- await(retrying)
                _ <- IO(resume.countDown())
                early <- reports.take
                before <- physical
                _ <- IO {
                  assert(failed._2.contains("stage=collect-store code=store-unavailable"),failed._2)
                  assert((nextPass.get() - failed._1).nanos >= interval)
                  assert(early._2.startsWith("manure collection head="),early._2)
                  assert(field(early._2,"floor").split("\\.\\.")(1).toLong < deleted,early._2)
                  assert(field(early._2,"stage-floor").toLong <= abandoned,early._2)
                  assertEquals(before,(4L,1L))
                }
                _ <- submit(origin,settings,wire.Command.Whoami())
                later <- reports.take.map(_._2).iterateUntil(_.contains(s"staged=[$Chunks:1]")).timeout(Horizon * 2 + 5.seconds)
                left <- physical
                _ <- assertFetched(origin,kept,bytes,digest)
                _ <- IO {
                  val stageFloor = field(later,"stage-floor").toLong
                  assert(stageFloor > abandoned,later)
                  assert(stageFloor + (Horizon * 2).toMillis > deletedAt + Horizon.toMillis,later)
                  assert(field(later,"floor").split("\\.\\.")(1).toLong >= deleted,later)
                  assertEquals(left,(1L,0L))
                }
              yield ()
            }
          }.guarantee(IO(resume.countDown()))
        yield ()
      }
    }.unsafeRunSync()
  }

  test("a filesystem PUT whose slot a pass takes stores no receipt and is retryable over HTTP") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      proxy(db).use { remote =>
        val staged = new CountDownLatch(1)
        val send = new CountDownLatch(1)
        val bytes = Exact.utf8("staged beside collection")
        configuration(deployment,db.endpoint.copy(uri=remote.uri),false).flatMap { settings =>
          MainHttpFixture.serve(settings) { origin => for
            id <- init(origin,settings,bytes)
            _ <- IO(remote.arm(call => FaultProxy.commit(call) && call.text.contains(ManureKinds.Receipt),Fault.Pause(staged,send)))
            _ <- putChunk(origin,id,settings.ownerToken,bytes).background.use { response =>
              (for
                _ <- await(staged)
                // A competing floor writer takes the slot. The operator command cannot do so on this held root.
                tables <- owned.own.read(ponygirls.retrieval.clickhouse.CollectionTables.in(_,ClickHouseStorage.Namespace))
                pass <- owned.own.collect(tables)
              yield assert(pass.stageFloor > 0 && pass.floorConflicts == 0,pass.line)).guarantee(IO(send.countDown())) *>
                response.flatMap(_.embedNever).flatMap { lost => for
                  receipts <- count(db,s"SELECT count() AS n FROM control WHERE kind = '${ManureKinds.Receipt}'")
                  _ <- IO {
                    assertEquals(lost.headers().firstValue("Content-Type").orElse(""),Ueba.MediaType)
                    val result = TestWire.decode(wire.ServerEnvelope.codecUeba,lost.body()).result
                    assertEquals(lost.statusCode(),503)
                    assertEquals(lost.headers().firstValue("Retry-After").orElse(""),"5")
                    assertEquals(result,CurrentWire.error("unavailable",None))
                    assertEquals(receipts,0L)
                  }
                yield () }
            }
            retried <- putChunk(origin,id,settings.ownerToken,bytes)
            _ <- IO {
              assertEquals(retried.statusCode(),200)
              assertEquals(retried.headers().firstValue("Content-Type").orElse(""),Ueba.MediaType)
              assertEquals(TestWire.decode(wire.ChunkReceipt.codecUeba,retried.body()).receivedBytes,bytes.length.toLong)
            }
            _ <- submit(origin,settings,wire.Command.FinishUpload(id))
            _ <- assertFetched(origin,id,bytes,SecretCodec.sha256(bytes))
          yield () }
        }
      }
    }.unsafeRunSync()
  }
