package manure.storage.clickhouse

import cats.effect.{IO,Resource}
import io.circe.syntax.*
import manure.{ClickHouseLeg,StoreConfig}
import manure.storage.StoreTransferContract
import ponygirls.clickhouse.{Columns,OwnedServer,Row,TestDatabase}
import ponygirls.runtime.DatabaseWait

final class StoreTransferClickHouseSuite extends StoreTransferContract:
  protected def target: Resource[IO,Target] = for
    db <- Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(db => IO.blocking(db.close()))
    engine <- ClickHouseLeg.engine(db)
    endpoint = db.endpoint
    section = (Vector("url" -> endpoint.uri.toString.asJson,"database" -> endpoint.database.asJson,"user" -> endpoint.user.asJson) ++
      endpoint.passwordFile.toVector.map(path => "passwordFile" -> path.toString.asJson)).toMap.asJson
  yield Target(StoreConfig.ClickHouse(endpoint,DatabaseWait.defaultBound),"clickhouse" -> section,
    (config,root) => Resource.pure(new ClickHouseTransfer(engine,config,root)),
    engine.write(view => view.put(Row(ManureKinds.Store,"bump-head","fixture",Columns.empty))))
