package ponygirls.auth.mongodb

import ponygirls.auth.{AccountRecord, StoredUser}
import ponygirls.mongodb.{Doc, MongoStore}

/** Test-only fixtures for the account records and layout. */
object HaystackMongoAccountObserver {
  val Users = MongoAccounts.ImperativeUsers
  val Sessions = MongoAccounts.Sessions
  def fingerprint: AccountRecord = new AccountRecord.Fingerprint(StoredUser("account", "a" * 64, true))
  def installLaterLayout(store: MongoStore): Unit = {
    MongoAccounts.prepareCollections(store)
    store.write { unit =>
      unit.admit(1, 1)
      unit.in(MongoAccounts.Layout).insert(Doc("_id" -> Doc.text("version"), "version" -> Doc.int(MongoAccounts.LayoutVersion + 1)))
    }
  }
}
