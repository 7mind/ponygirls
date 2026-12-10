package ponygirls.auth.mongodb

import ponygirls.auth.{AccountImportRefusal, AccountImportRefused, AccountRecord, IndexingPreference, IndexingService, RepositoryAccountImport, StoredPreferences}
import ponygirls.mongodb.WriteUnit

private[mongodb] object MongoAccountImport {
  def take(view: WriteUnit, records: Vector[AccountRecord]): Unit = {
    val rows = new UnitRows(view, Some(view))
    val preferences = new StoredPreferences {
      def all(service: IndexingService): Vector[(String, IndexingPreference)] = throw new UnsupportedOperationException("MongoDB is only an account import target")
      def get(service: IndexingService, ownerKey: String): Option[IndexingPreference] = PreferenceRows.read(rows, PreferenceRows.prefix(service) + ownerKey)
      def put(service: IndexingService, ownerKey: String, row: IndexingPreference): Unit = PreferenceRows.put(rows, PreferenceRows.prefix(service) + ownerKey, row)
    }
    try new RepositoryAccountImport(new AccountRows(rows), new ImperativeRows(rows), preferences).take(records)
    catch { case _: IllegalArgumentException | _: AccountDocuments.InstantOutsideRange => throw AccountImportRefused(AccountImportRefusal.Invalid) }
    rows.verify()
  }
}
