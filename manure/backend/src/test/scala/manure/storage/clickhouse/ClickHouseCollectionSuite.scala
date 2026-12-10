package manure.storage.clickhouse

import cats.effect.{Deferred,ExitCode,IO,Ref,Resource}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse}
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import manure.*
import manure.{api as wire}
import manure.storage.ImportSource
import ponygirls.clickhouse.*
import scala.concurrent.duration.*

final class ClickHouseCollectionSuite extends munit.FunSuite:
  import MainHttpFixture.{Settings,request}

  private val File = "collected.bin"
  private val Horizon = 4.seconds
  private val Chunk = 256 * 1024
  private val Chunks = "retrieval_chunks_v3"
  private val Disabled = "manure failure stage=collect-store code=collection-store-payloads error=PayloadBytesInStore message=\"collection disabled: payload bytes are kept in the store\""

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
    val body = CurrentWire.encode(wire.ClientEnvelope.codecJson,wire.ClientEnvelope(UUID.randomUUID(),"1.0.0",cmd))
    request(origin,"POST","/api/current",Some(Exact.utf8(body.noSpaces)),"Authorization" -> ("Bearer " + settings.ownerToken),
      "Content-Type" -> "application/json").map { response =>
      assertEquals(response.status,200,clue(response.body))
      CurrentWire.decode(wire.ServerEnvelope.codecJson,response.json).result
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
  private def putChunk(origin: String,id: String,token: String,bytes: Array[Byte]): IO[HttpResponse[String]] = IO.blocking {
    val req = HttpRequest.newBuilder(URI.create(s"$origin/api/current/artifacts/$id/chunks?path=$File&offset=0"))
      .header("Authorization","Bearer " + token).header("Content-Type","application/octet-stream")
      .header("X-Chunk-SHA256",SecretCodec.sha256(bytes)).timeout(java.time.Duration.ofSeconds(15))
      .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build()
    val client = HttpClient.newHttpClient()
    try client.send(req,HttpResponse.BodyHandlers.ofString()) finally client.close()
  }
  private def assertFetched(origin: String,id: String,bytes: Array[Byte],sha: String): IO[Unit] =
    request(origin,"GET",s"/api/current/artifacts/$id/files/$File/content",None).map { contents =>
      assertEquals((contents.status,contents.body),(200,Exact.string(bytes)))
      assertEquals(SecretCodec.sha256(Exact.utf8(contents.body)),sha)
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

  test("store-backed serving and collect-store refuse collection, even if an operator runs the command with filesystem config") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      proxy(db).use { remote => for
        settings <- configuration(deployment,db.endpoint.copy(uri=remote.uri),true)
        seen <- Deferred[IO,String]
        lines <- Ref.of[IO,Vector[String]](Vector.empty)
        _ <- serving(settings,IO.raiseError(new AssertionError("store-backed payloads must not schedule passes")),
          line => lines.update(_ :+ line) *> seen.complete(line).void,identity) { origin => for
          notice <- seen.get
          _ <- submit(origin,settings,wire.Command.Whoami())
          before <- owned.own.read(_.head)
          storeCommand <- command(settings)
          filesystem <- configuration(deployment,db.endpoint.copy(uri=remote.uri),false)
          wrongCommand <- command(filesystem)
          after <- owned.own.read(_.head)
          floor <- floors(db)
          deleted <- mutations(db)
          _ <- IO {
            assertEquals(notice,Disabled)
            assertEquals(storeCommand,(ExitCode.Error,Vector(Disabled)))
            assertEquals(wrongCommand,(ExitCode.Error,Vector(Disabled)))
            assertEquals((after,floor,deleted),(before,0L,0L))
            assert(!remote.calls.exists(call => call.text.startsWith("CHECK GRANT") || call.text.startsWith("ALTER TABLE")))
          }
        yield () }
        logged <- lines.get
        _ <- IO(assertEquals(logged,Vector(Disabled)))
      yield () }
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
      val tables = List("control",Chunks,"retrieval_parked_v3")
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
                    val result = CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(lost.body())).result
                    assertEquals(lost.statusCode(),503)
                    assertEquals(lost.headers().firstValue("Retry-After").orElse(""),"5")
                    assertEquals(result,CurrentWire.error("unavailable",None))
                    assertEquals(receipts,0L)
                  }
                yield () }
            }
            retried <- putChunk(origin,id,settings.ownerToken,bytes)
            _ <- IO(assertEquals(retried.statusCode(),200,clue(retried.body())))
            _ <- submit(origin,settings,wire.Command.FinishUpload(id))
            _ <- assertFetched(origin,id,bytes,SecretCodec.sha256(bytes))
          yield () }
        }
      }
    }.unsafeRunSync()
  }
