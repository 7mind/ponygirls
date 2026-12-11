package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import io.circe.syntax.*
import manure.*
import manure.{api as wire}
import manure.storage.{ImportState,PayloadLimit,PayloadTransferContract,RootLease,TransferPostgresFixture}
import ponygirls.clickhouse.{ClickHouseEngine,KeyRange,OwnedServer,TestDatabase}
import ponygirls.runtime.DatabaseWait
import ponygirls.retrieval.RetrievalUnit
import ponygirls.storage.{Files as PayloadFiles,Store}

final class PayloadTransferClickHouseSuite extends PayloadTransferContract:
  private def owned: Resource[IO,(TestDatabase,ClickHouseEngine)] = for
    db <- Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(db => IO.blocking(db.close()))
    engine <- ClickHouseLeg.engine(db)
  yield (db,engine)

  private def section(db: TestDatabase): Json =
    val endpoint = db.endpoint
    (Vector("url" -> endpoint.uri.toString.asJson,"database" -> endpoint.database.asJson,"user" -> endpoint.user.asJson) ++
      endpoint.passwordFile.toVector.map(path => "passwordFile" -> path.toString.asJson)).toMap.asJson

  private def opened(engine: ClickHouseEngine,config: Config): Resource[IO,ClickHouseTransfer] =
    Resource.make(IO(RootLease.processLocal()))(RootDirectories.close).map(root => new ClickHouseTransfer(engine,config,root))

  protected def target: Resource[IO,Target] = for
    (db,engine) <- owned
    endpoint = db.endpoint
    head = StoreLayout.readable(engine).flatMap(exists => if exists then engine.read(view => Some(view.head)) else IO.pure(None))
  yield Target(StoreConfig.ClickHouse(endpoint,DatabaseWait.defaultBound),config => opened(engine,config),head,
    IO.blocking(db.rows(s"EXISTS TABLE ${ClickHousePayloads.Table.name}").map(_.whole("result")) == Vector(1L)),
    id => engine.writeHolding { view =>
      import ClickHousePayloads.*
      val stage = version(view.get(Root,id),false).get
      val row = view.range(KeyRange(Data,entry(stage,""),None,32,false)).find(_.columns.n1 > 0).get
      val f = file(stage,row).get
      val piece = load(view,f,Vector(0L))(0L)
      piece(0) = (piece(0) ^ 1).toByte
      val index = new ClickHousePayloadIndex.NewData(view,stage)
      record(view,index,f,Vector(0L -> piece))
      index.seal()
    },(config,token) => MainHttpFixture.configure(config,token)(_.mapObject { json =>
      val database = json("database").get.mapObject(_.add("user",config.database.user.asJson)
        .add("passwordFile",config.database.passwordFile.toString.asJson))
      json.remove("data_dir").remove("native_mode").remove("posix_library").add("files","store".asJson)
        .add("database",database).add("storage","clickhouse".asJson).add("clickhouse",section(db))
    }).map(_.path),ClickHousePayloads.effectiveFileBytes(Limits()),
    ProjectionBoundary(RetrievalUnit.MaxSourceChunks-1,n => s"d$n",ManifestEntry(s"d${RetrievalUnit.MaxSourceChunks}",true),
      PayloadLimit("search projection",RetrievalUnit.MaxSourceChunks,"chunks")))

  test("empty engine tables allow store transfer and filesystem serving") {
    def prepare(db: TestDatabase,engine: ClickHouseEngine): IO[Unit] = engine.createTables(Nil) *> IO.blocking {
      val tables = db.rows("SELECT name FROM system.tables WHERE database=currentDatabase() ORDER BY name").map(_.text("name"))
      assertEquals(tables,Vector("control","incarnation"))
      tables.foreach(name => assertEquals(db.rows(s"SELECT count() AS n FROM $name").map(_.whole("n")),Vector(0L)))
    }
    val postgres = TransferPostgresFixture.sources.last._2
    (postgres,owned,owned).tupled.use { case ((base,token,_),(db,engine),(fs,fsEngine)) =>
      val source = base.copy(files=PayloadFiles.InStore,payloadDirectory=None,nativeMode="linked",posixLibrary=None)
      val imported = source.copy(store=StoreConfig.ClickHouse(db.endpoint,DatabaseWait.defaultBound))
      val selected = Store.activation(Store.ClickHouse) ++ PayloadFiles.activation(source.files)
      val path = "report.txt"
      val bytes = Exact.utf8("verified from an engine-only target")
      val sha = SecretCodec.sha256(bytes)
      for
        id <- Main.resources(source).use { service => for
          identity <- service.accounts.bearer(token).map(_.get)
          upload <- service.artifacts.init(identity,InitUpload("engine-only transfer",ArtifactKind.File,Visibility.Public,
            Vector(ManifestEntry(path,false,bytes.length,sha)),None,Vector.empty,None,None))
          _ <- service.artifacts.putChunk(identity,upload.artifact.id,path,0L,bytes,sha)
          ready <- service.artifacts.finish(identity,upload.artifact.id)
        yield ready.id }
        _ <- prepare(db,engine)
        before <- opened(engine,imported).use(_.state)
        _ <- IO(assertEquals(before,ImportState.Empty))
        _ <- StoreCommands.migrate(imported,selected)
        after <- opened(engine,imported).use(_.state)
        _ <- IO(after match
          case ImportState.Present(mark) => assert(mark.complete)
          case _ => fail("expected a verified transfer marker"))
        _ <- Main.resources(imported).use(_.artifacts.openContent(id,path,None,None,None).use { (_,file) =>
          IO.blocking(assertEquals(file.read(0,bytes.length).toVector,bytes.toVector))
        })
        _ <- prepare(fs,fsEngine)
        settings <- MainHttpFixture.configure(base,token)(_.mapObject(_.remove("database")
          .add("storage","clickhouse".asJson).add("clickhouse",section(fs))))
        _ <- MainHttpFixture.serve(settings) { origin =>
          val requestId = java.util.UUID.randomUUID()
          val envelope = CurrentWire.encode(wire.ClientEnvelope.codecJson,wire.ClientEnvelope(requestId,"1.0.0",wire.Command.Whoami()))
          MainHttpFixture.request(origin,"POST","/api/current",Some(Exact.utf8(envelope.noSpaces)),
            "Content-Type" -> "application/json","Authorization" -> ("Bearer " + token)).map { response =>
            assertEquals(response.status,200)
            assertEquals(CurrentWire.decode(wire.ServerEnvelope.codecJson,response.json).requestId,requestId)
          }
        }
      yield ()
    }.unsafeToFuture()
  }
