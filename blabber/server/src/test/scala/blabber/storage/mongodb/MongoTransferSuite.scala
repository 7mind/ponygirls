package blabber.storage.mongodb

import blabber.storage.TransferContract
import blabber.support.{Fixtures, NoAccounts}
import cats.effect.{IO, Resource}
import ponygirls.auth.IndexingPolicy
import ponygirls.mongodb.{Doc, MongoLimits, OwnedMongo, Stored, TestDatabase}

final class MongoTransferSuite extends TransferContract {
  protected def target: Resource[IO, TransferContract.Target] =
    Resource.make(IO.blocking(new TestDatabase(OwnedMongo.required)))(db => IO.blocking(db.close())).evalMap { db => IO.blocking {
      val store = db.store(MongoLimits.production)
      val bump = IO.blocking(store.write { view =>
        view.admit(1, 1)
        view.in(ChatDocuments.Layouts).insert(Doc("_id" -> Doc.text("fixture-unrelated")))
      })
      TransferContract.Target(new MongoTransfer(store), MongoBlabberStorage(store, Fixtures.Projection, None, IndexingPolicy.defaults, NoAccounts), bump,
        IO.blocking(store.read(view => Stored(ChatDocuments.Layouts, view.in(ChatDocuments.Layouts).get("migration").get).text("value"))))
    }}
}
