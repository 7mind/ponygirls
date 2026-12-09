package ponygirls.auth.mongodb

import com.mongodb.client.model.Filters
import ponygirls.auth.{AccountRecord, StoredUser, IndexingPreference, IndexingService, RepositoryAccountExport, StoredPreferences}
import ponygirls.mongodb.{Doc, MongoStore, Query, ReadUnit}

/** Test-only observation of Haystack's imported account records via the shared adapter's decoders. */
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
  def records(unit: ReadUnit): Vector[AccountRecord] = {
    val rows = new UnitRows(unit, None)
    val preferences = new StoredPreferences {
      def all(service: IndexingService): Vector[(String, IndexingPreference)] = {
        val prefix = PreferenceRows.prefix(service)
        rows.all(MongoAccounts.Preferences, Query(Filters.and(Filters.gte("_id", prefix), Filters.lt("_id", prefix + "~"))))
          .sortBy(_.id).map(row => row.id.drop(prefix.length) -> PreferenceRows.decode(row))
      }
      def get(service: IndexingService, ownerKey: String): Option[IndexingPreference] = PreferenceRows.read(rows, PreferenceRows.prefix(service) + ownerKey)
      def put(service: IndexingService, ownerKey: String, row: IndexingPreference): Unit = throw new UnsupportedOperationException("read-only observer")
    }
    RepositoryAccountExport.all(new AccountRows(rows), new ImperativeRows(rows), preferences, IndexingService.Haystack)
  }
}
