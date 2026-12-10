package manure.storage.clickhouse

import cats.effect.{Deferred,ExitCode,IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse}
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CountDownLatch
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
  private val Table = ClickHousePayloads.Table.name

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
  private def stages(db: TestDatabase): IO[Vector[String]] =
    IO.blocking(db.rows(s"SELECT stage FROM $Table ORDER BY stage").map(_.text("stage")))
  private def stamp(db: TestDatabase): IO[Long] = count(db,"SELECT toUnixTimestamp64Milli(now64(3)) AS n")
  private def input(bytes: Array[Byte]): InitUpload = InitUpload("collection",ArtifactKind.File,Visibility.Public,
    Vector(ManifestEntry(File,false,bytes.length,SecretCodec.sha256(bytes))),None,Vector.empty,None,None)
  private def owner(cfg: Config,token: String): Identity = new Auth(cfg.users,cfg.accounts).authenticate(token).get
  private def submit(origin: String,settings: Settings,cmd: wire.Command): IO[wire.Result] =
    val body = CurrentWire.encode(wire.ClientEnvelope.codecJson,wire.ClientEnvelope(UUID.randomUUID(),"1.0.0",cmd))
    request(origin,"POST","/api/current",Some(Exact.utf8(body.noSpaces)),"Authorization" -> ("Bearer " + settings.ownerToken),
      "Content-Type" -> "application/json").map { response =>
      assertEquals(response.status,200,clue(response.body))
      CurrentWire.decode(wire.ServerEnvelope.codecJson,response.json).result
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

  test("collect-store refuses a live payload writer without taking a slot, then collects the current store after it stops") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      for
        settings <- configuration(deployment,db.endpoint,true)
        cfg <- config(settings)
        _ <- Main.resources(cfg).use { _ => for
          before <- owned.own.read(_.head)
          result <- command(settings)
          after <- owned.own.read(_.head)
          _ <- IO {
            assertEquals(result,(ExitCode.Error,configLine("collect-store requires the payload writer to be stopped")))
            assertEquals(after,before)
          }
        yield () }
        exit <- command(settings)
        floor <- floors(db)
        _ <- IO { assertEquals(exit,(ExitCode.Success,Vector.empty)); assertEquals(floor,1L) }
      yield ()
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
          configLine("collect-store requires the store's current payload root")))
        exit <- command(settings)
        floor <- floors(db)
        _ <- IO { assertEquals(exit,(ExitCode.Success,Vector.empty)); assertEquals(floor,1L) }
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

  test("the schedule and collect-store name every missing grant; a refused command releases its payload lease") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val restricted = db.name + "_writer"
      val user = Resource.make(IO.blocking(db.command(s"CREATE USER $restricted HOST LOCAL")))(_ =>
        IO.blocking(db.command(s"DROP USER $restricted")))
      val tables = List("control","retrieval_chunks","retrieval_parked",Table)
      val grants = tables.map(table => s"ALTER DELETE ON ${db.name}.$table") :+ "SELECT ON system.mutations"
      val line = "manure failure stage=collect-store code=collection-not-permitted error=CollectionNotPermitted message=\"missing " +
        grants.mkString(", ") + "; deleted data stays until the missing privileges are granted\""
      user.use { _ => for
        settings <- configuration(deployment,db.endpoint,true)
        original <- config(settings)
        _ <- Main.resources(original).use(_ => IO.unit)
        _ <- IO.blocking(db.command(s"GRANT SELECT, INSERT, CREATE TABLE ON ${db.name}.* TO $restricted"))
        _ <- IO.blocking(db.command(s"GRANT TABLE ENGINE ON Join, TABLE ENGINE ON MergeTree TO $restricted"))
        denied <- configuration(deployment,db.endpoint.copy(user=restricted,passwordFile=None),true)
        before <- count(db,s"SELECT count() AS n FROM control WHERE kind = '${ClickHousePayloadLease.Kind}'")
        refused <- command(denied)
        after <- count(db,s"SELECT count() AS n FROM control WHERE kind = '${ClickHousePayloadLease.Kind}'")
        seen <- Deferred[IO,String]
        ready <- Deferred[IO,String]
        _ <- Main.runServer(denied.path.toString,(origin,_) => ready.complete(origin).void,
          IO.sleep(100.millis),text => seen.complete(text).void).background.use { _ => for
          origin <- ready.get
          notice <- seen.get
          _ <- submit(origin,denied,wire.Command.Whoami())
          _ <- IO(assertEquals(notice,line))
        yield () }
        floor <- floors(db)
        deleted <- mutations(db)
        _ <- IO {
          assertEquals(refused,(ExitCode.Error,Vector(line)))
          assertEquals(after,before + 2)
          assertEquals((floor,deleted),(0L,0L))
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
          settings <- configuration(deployment,db.endpoint.copy(uri=remote.uri),true)
          started <- Deferred[IO,FiniteDuration]
          ready <- Deferred[IO,String]
          reports <- Ref.of[IO,Vector[String]](Vector.empty)
          _ <- IO(remote.arm(granting,Fault.Pause(entered,release)))
          delay = IO.monotonic.flatMap(started.complete).void *> IO.sleep(interval)
          server = Main.runServer(settings.path.toString,(origin,_) => ready.complete(origin).void,delay,line => reports.update(_ :+ line))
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

  private def assembler(db: TestDatabase,configuration: Config): Resource[IO,(ClickHouseStorage,Artifacts,StoreCollection)] = for
    engine <- ClickHouseEngine.resource(Engines.collecting(db,2.seconds,Horizon,Horizon))
    lease <- Resource.make(IO(RootLease.processLocal()))(RootDirectories.close)
    session <- ClickHousePayloadSession.resource(engine)
    storage = new ClickHouseStorage(engine,lease,configuration,Clock.systemUTC(),Some(session))
    gate <- Resource.eval(Gate.shared)
    auth = new Auth(configuration.users,configuration.accounts)
    artifacts = new Artifacts(storage.metadata,storage.payloads,configuration.limits,SystemDomainClock,auth,lease,gate,NoFaults,ClickHouseLeg.wired)
    _ <- Resource.eval(storage.binding.migrate() *> storage.binding.initialize(_ => ()) *>
      new Accounts(storage.metadata,auth,ClickHouseLeg.wired).initialize() *> artifacts.initialize())
  yield (storage,artifacts,new StoreCollection(engine,lease,Some(session)))

  private def assertWhole(artifacts: Artifacts,id: String,bytes: Array[Byte]): IO[Unit] =
    artifacts.openContent(id,File,None,None,None).use { (_,opened) => IO.blocking {
      val actual = opened.read(0,bytes.length)
      assertEquals(opened.size(),bytes.length.toLong)
      assert(actual.sameElements(bytes))
      assertEquals(SecretCodec.sha256(actual),SecretCodec.sha256(bytes))
    }}

  test("a long upload's named piece survives both horizons, restart, repeated PUT and finish") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val first = Array.fill[Byte](Chunk)(42)
      val last = Array[Byte](79)
      for
        settings <- configuration(deployment,db.endpoint,true)
        cfg <- config(settings)
        who = owner(cfg,settings.ownerToken)
        id <- assembler(db,cfg).use { (_,artifacts,collect) => for
          made <- artifacts.init(who,input(first ++ last))
          id = made.artifact.id
          _ <- artifacts.putChunk(who,id,File,0,first,SecretCodec.sha256(first))
          named <- stages(db)
          early <- collect.once
          _ <- IO { assertEquals(named.size,1); assert(named.head.takeWhile(_ != '-').toLong >= early.stageFloor) }
          _ <- IO.sleep(Horizon * 2 + 100.millis)
          late <- collect.once
          kept <- stages(db)
          _ <- IO { assert(named.head.takeWhile(_ != '-').toLong < late.stageFloor); assertEquals(kept,named) }
        yield id }
        _ <- assembler(db,cfg).use { (storage,artifacts,_) => for
          receipts <- storage.metadata.read(_.receipts(id,File))
          before <- stages(db)
          _ <- artifacts.putChunk(who,id,File,0,first,SecretCodec.sha256(first))
          repeated <- stages(db)
          _ <- artifacts.putChunk(who,id,File,Chunk,last,SecretCodec.sha256(last))
          ready <- artifacts.finish(who,id)
          _ <- assertWhole(artifacts,id,first ++ last)
          _ <- IO { assertEquals(receipts.map(_.sha256),Vector(SecretCodec.sha256(first))); assertEquals(repeated,before); assertEquals(ready.state,UploadState.Ready) }
        yield () }
      yield ()
    }.unsafeRunSync()
  }

  test("physical rows of replaced and deleted pieces remain before the horizons, and are gone afterwards") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      val first = Array.fill[Byte](Chunk)(42)
      val last = Array[Byte](79)
      for
        settings <- configuration(deployment,db.endpoint,true)
        cfg <- config(settings)
        who = owner(cfg,settings.ownerToken)
        _ <- assembler(db,cfg).use { (_,artifacts,collect) => for
          keep <- artifacts.init(who,input(first ++ last))
          keptId = keep.artifact.id
          _ <- artifacts.putChunk(who,keptId,File,0,first,SecretCodec.sha256(first))
          replaced <- stages(db)
          _ <- artifacts.putChunk(who,keptId,File,Chunk,last,SecretCodec.sha256(last))
          both <- stages(db)
          _ <- artifacts.finish(who,keptId)
          drop <- artifacts.init(who,input(last))
          _ <- artifacts.putChunk(who,drop.artifact.id,File,0,last,SecretCodec.sha256(last))
          _ <- artifacts.delete(who,drop.artifact.id)
          before <- stages(db)
          deletedAt <- stamp(db)
          early <- collect.once
          still <- stages(db)
          _ <- IO {
            assertEquals((replaced.size,both.size,before.size),(1,2,3))
            assertEquals(still,before)
            assert(before.forall(_.takeWhile(_ != '-').toLong >= early.stageFloor),early.line)
          }
          _ <- IO.sleep(Horizon * 2 + 100.millis)
          late <- collect.once
          now <- stamp(db)
          rest <- stages(db)
          _ <- assertWhole(artifacts,keptId,first ++ last)
          _ <- IO {
            assert(now - deletedAt > (Horizon * 2).toMillis)
            assert(before.forall(_.takeWhile(_ != '-').toLong < late.stageFloor),late.line)
            assertEquals(rest,both.diff(replaced))
            assertEquals(late.staged.getOrElse(Table,0L),2L)
            assertEquals((late.ended,late.unfinished),(Nil,Nil))
          }
        yield () }
      yield ()
    }.unsafeRunSync()
  }

  test("a chunk publishes the same staged bytes when the serving pass removes beside its open metadata unit") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      proxy(db).use { remote =>
        val collecting = new CountDownLatch(1)
        val collectNow = new CountDownLatch(1)
        val committing = new CountDownLatch(1)
        val commitNow = new CountDownLatch(1)
        val bytes = Exact.utf8("a stage born after the floor")
        val hash = SecretCodec.sha256(bytes)
        configuration(deployment,db.endpoint.copy(uri=remote.uri),true).flatMap(config).flatMap { cfg =>
          val who = owner(cfg,deployment.ownerToken)
          Main.resources(cfg).use { service => for
            made <- service.artifacts.init(who,input(bytes))
            id = made.artifact.id
            _ <- IO {
              remote.arm(_.text.startsWith(s"SELECT uniqCombined64(stage) AS counted FROM $Table "),Fault.Pause(collecting,collectNow))
              remote.arm(call => FaultProxy.commit(call) && call.text.contains(ManureKinds.Receipt),Fault.Pause(committing,commitNow))
            }
            next <- Ref.of[IO,Boolean](true)
            reported <- Deferred[IO,String]
            delay = next.getAndSet(false).flatMap(first => if first then IO.unit else IO.never)
            _ <- service.storeCollector.run(delay,line => reported.complete(line).void).background.use { _ =>
              (for
                _ <- await(collecting) // The pass has published the floor and released the serving writer.
                _ <- service.artifacts.putChunk(who,id,File,0,bytes,hash).background.use { pending =>
                  (for
                    _ <- await(committing)
                    before <- stages(db)
                    _ <- IO(collectNow.countDown())
                    report <- reported.get
                    after <- stages(db)
                    _ <- IO {
                      assert(report.startsWith("manure collection head="),report)
                      assertEquals(before.size,1)
                      assertEquals(after,before)
                    }
                  yield ()).guarantee(IO(commitNow.countDown())) *> pending.flatMap(_.embedNever).void
                }
              yield ()).guarantee(IO { collectNow.countDown(); commitNow.countDown() })
            }
            _ <- service.artifacts.finish(who,id)
            rows <- stages(db)
            _ <- IO(assertEquals(rows.size,1))
            _ <- assertWhole(service.artifacts,id,bytes)
          yield () }
        }
      }
    }.unsafeRunSync()
  }

  test("a pass between physical staging and receipt publication leaves the pieces; the HTTP loser is retryable") {
    ClickHouseLeg.owned.use { (deployment,owned) =>
      val db = owned.database
      proxy(db).use { remote =>
        val staged = new CountDownLatch(1)
        val send = new CountDownLatch(1)
        val bytes = Exact.utf8("staged beside collection")
        val sha = SecretCodec.sha256(bytes)
        def put(origin: String,id: String,token: String) = IO.blocking {
          val req = HttpRequest.newBuilder(URI.create(s"$origin/api/current/artifacts/$id/chunks?path=$File&offset=0"))
            .header("Authorization","Bearer " + token).header("Content-Type","application/octet-stream")
            .header("X-Chunk-SHA256",sha).timeout(java.time.Duration.ofSeconds(15)).PUT(HttpRequest.BodyPublishers.ofByteArray(bytes)).build()
          val client = HttpClient.newHttpClient()
          try client.send(req,HttpResponse.BodyHandlers.ofString()) finally client.close()
        }
        configuration(deployment,db.endpoint.copy(uri=remote.uri),true).flatMap { settings =>
          MainHttpFixture.serve(settings) { origin => for
            made <- submit(origin,settings,wire.Command.InitUpload("race",wire.ArtifactKind.File,wire.Visibility.Public,None,
              List(wire.ManifestEntry.File(File,bytes.length.toLong,sha)),Nil,None,None))
            id = made.asInstanceOf[wire.Result.UploadInitialized].artifactId
            _ <- IO(remote.arm(call => FaultProxy.commit(call) && call.text.contains(ClickHousePayloads.Data) && call.text.contains(ManureKinds.Receipt),Fault.Pause(staged,send)))
            _ <- put(origin,id,settings.ownerToken).background.use { response =>
              (for
                _ <- await(staged)
                pre <- stages(db)
                // A second engine models a maintenance writer; the operator command itself is excluded by the service lease.
                tables <- owned.own.read(ponygirls.retrieval.clickhouse.CollectionTables.in(_,ClickHouseStorage.Namespace))
                pass <- owned.own.collect(tables :+ ClickHousePayloads.Table)
                post <- stages(db)
              yield {
                assertEquals(pre.size,1)
                assertEquals(post,pre)
                assert(pass.stageFloor > 0 && pass.floorConflicts == 0,pass.line)
              }).guarantee(IO(send.countDown())) *> response.flatMap(_.embedNever).flatMap { lost => for
                receipts <- count(db,s"SELECT count() AS n FROM control WHERE kind = '${ManureKinds.Receipt}'")
                names <- count(db,s"SELECT count() AS n FROM control WHERE kind = '${ClickHousePayloads.Data}' AND s1 != ''")
                _ <- IO {
                  val result = CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(lost.body())).result
                  assertEquals(lost.statusCode(),503)
                  assertEquals(lost.headers().firstValue("Retry-After").orElse(""),"5")
                  assertEquals(result,CurrentWire.error("unavailable",None))
                  assertEquals((receipts,names),(0L,0L))
                }
              yield () }
            }
            retried <- put(origin,id,settings.ownerToken)
            _ <- IO(assertEquals(retried.statusCode(),200,clue(retried.body())))
            _ <- submit(origin,settings,wire.Command.FinishUpload(id))
            contents <- request(origin,"GET",s"/api/current/artifacts/$id/files/$File/content",None)
            _ <- IO {
              assertEquals((contents.status,contents.body),(200,Exact.string(bytes)))
              assertEquals(SecretCodec.sha256(Exact.utf8(contents.body)),sha)
            }
          yield () }
        }
      }
    }.unsafeRunSync()
  }
