package manure.storage.mongodb

import cats.effect.{IO,Resource}
import io.circe.syntax.*
import manure.StoreConfig
import manure.storage.StoreTransferContract
import ponygirls.mongodb.{Doc,MongoLimits,MongoStore,OwnedMongo,TestDatabase}
import ponygirls.runtime.DatabaseWait

final class StoreTransferMongoSuite extends StoreTransferContract:
  protected def target: Resource[IO,Target] = for
    db <- Resource.make(IO.blocking(new TestDatabase(OwnedMongo.required)))(db => IO.blocking(db.close()))
    store <- MongoStore.resource(db.endpoint,MongoLimits.production,"transfer-test")
    endpoint = db.endpoint
    section = Map("uri" -> endpoint.uri.asJson,"database" -> endpoint.database.asJson).asJson
  yield Target(StoreConfig.Mongo(endpoint,DatabaseWait.defaultBound),"mongodb" -> section,
    (config,root) => Resource.pure(new MongoTransfer(store,config,root)),
    IO.blocking(store.write(view => RootDocuments.put(view,Doc("_id" -> Doc.text("bump-head"))))))
