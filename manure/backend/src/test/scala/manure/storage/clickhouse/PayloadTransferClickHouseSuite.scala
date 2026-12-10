package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import io.circe.syntax.*
import manure.*
import manure.storage.{PayloadTransferContract,RootLease}
import ponygirls.clickhouse.{KeyRange,OwnedServer,TestDatabase}
import ponygirls.runtime.DatabaseWait

final class PayloadTransferClickHouseSuite extends PayloadTransferContract:
  protected def target: Resource[IO,Target] = for
    db <- Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(db => IO.blocking(db.close()))
    engine <- ClickHouseLeg.engine(db)
    endpoint = db.endpoint
    section = (Vector("url" -> endpoint.uri.toString.asJson,"database" -> endpoint.database.asJson,"user" -> endpoint.user.asJson) ++
      endpoint.passwordFile.toVector.map(path => "passwordFile" -> path.toString.asJson)).toMap.asJson
    head = StoreLayout.readable(engine).flatMap(exists => if exists then engine.read(view => Some(view.head)) else IO.pure(None))
  yield Target(StoreConfig.ClickHouse(endpoint,DatabaseWait.defaultBound),config =>
    Resource.make(IO(RootLease.processLocal()))(RootDirectories.close).map(root => new ClickHouseTransfer(engine,config,root)),head,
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
        .add("database",database).add("storage","clickhouse".asJson).add("clickhouse",section)
    }).map(_.path))
