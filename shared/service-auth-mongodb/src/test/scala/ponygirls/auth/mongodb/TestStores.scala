package ponygirls.auth.mongodb

import java.time.Clock
import ponygirls.mongodb.{MongoStore, OwnedMongo, TestDatabase}
import scala.util.Using

private[auth] object TestStores {
  def database[A](body: TestDatabase => A): A = Using.resource(new TestDatabase(OwnedMongo.required))(body)
  def initialized[A](body: (TestDatabase, MongoStore) => A): A = database { db =>
    val store = db.store()
    MongoAccounts.initialize(store)
    body(db, store)
  }
  def storage(store: MongoStore, clock: Clock): MongoAccountStorage = new MongoAccountStorage(store, clock, (_, fingerprints) => fingerprints)
}
