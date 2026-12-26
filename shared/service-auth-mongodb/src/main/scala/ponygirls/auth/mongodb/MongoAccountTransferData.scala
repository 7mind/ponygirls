package ponygirls.auth.mongodb

import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.auth.{AccountImportRefusal, AccountImportRefused, AccountRecord, IndexingService, RowChecks}
import ponygirls.mongodb.{Index, Stored, WriteCost}

/** A pure inspection and restartable representation for offline transfer staging. It contains credentials;
  * it is not a journal token or a diagnostic. Promotion still uses `MongoAccounts.imported`. */
object MongoAccountTransferData {
  import MongoAccounts.{Enrollments, Fingerprints, Identities, ImperativeUsers, Preferences, Sessions, Tokens}

  def catalogue: Map[String, Vector[Index]] = MongoAccounts.LayoutIndexes

  final class Native(val collection: String, val document: BsonDocument, val identities: Vector[(String, String)]) {
    def cost: WriteCost = WriteCost(1, MongoAccounts.indexEntries(collection),
      new RawBsonDocument(document, new BsonDocumentCodec()).getByteBuffer.remaining().toLong)
    override def toString: String = "MongoAccountTransferData.Native(<redacted>)"
  }

  private def invalid: Nothing = throw AccountImportRefused(AccountImportRefusal.Invalid)

  def native(service: IndexingService, record: AccountRecord): Native = {
    def row(collection: String, document: BsonDocument, secondary: String*): Native = {
      val held = Stored(collection, document)
      new Native(collection, document, ("_id" -> held.id) +: secondary.toVector.map(field => field -> held.text(field)))
    }
    import AccountDocuments.{Digest, Username, document}
    val encoded = try record match {
      case r: AccountRecord.Fingerprint => RowChecks.fingerprint(r.row); row(Fingerprints, document(r.row))
      case r: AccountRecord.Session => RowChecks.session(r.row); row(Sessions, document(r.row), Digest)
      case r: AccountRecord.Token => RowChecks.token(r.row); row(Tokens, document(r.row), Digest)
      case r: AccountRecord.Imperative => RowChecks.texts(r.row); RowChecks.checked(r.row); row(ImperativeUsers, document(r.row))
      case r: AccountRecord.Enrollment => RowChecks.enrollment(r.row); row(Enrollments, document(r.row), Digest, Username)
      case r: AccountRecord.Preference =>
        RowChecks.hex64(r.ownerKey)
        if (r.service != service || r.row.epoch < 0) invalid
        row(Preferences, PreferenceRows.document(PreferenceRows.prefix(service) + r.ownerKey, r.row))
      case r: AccountRecord.Identity =>
        RowChecks.identity(r.row)
        UnitRows.lookup((r.row.login ++ r.row.name ++ r.row.email).toSeq*)
        row(Identities, document(r.row))
    } catch { case _: IllegalStateException | _: AccountDocuments.InstantOutsideRange => invalid }
    if (rebuild(service, record.kind, encoded.document) != record) invalid
    encoded
  }

  def rebuild(service: IndexingService, kind: String, document: BsonDocument): AccountRecord = kind match {
    case AccountRecord.Fingerprints => new AccountRecord.Fingerprint(AccountDocuments.user(Stored(Fingerprints, document)))
    case AccountRecord.Sessions => new AccountRecord.Session(AccountDocuments.session(Stored(Sessions, document)))
    case AccountRecord.Tokens => new AccountRecord.Token(AccountDocuments.token(Stored(Tokens, document)))
    case AccountRecord.ImperativeUsers => new AccountRecord.Imperative(AccountDocuments.imperativeUser(Stored(ImperativeUsers, document)))
    case AccountRecord.Enrollments => new AccountRecord.Enrollment(AccountDocuments.enrollment(Stored(Enrollments, document)))
    case AccountRecord.Preferences =>
      val held = Stored(Preferences, document)
      val prefix = PreferenceRows.prefix(service)
      if (!held.id.startsWith(prefix)) invalid
      new AccountRecord.Preference(service, held.id.drop(prefix.length), PreferenceRows.decode(held))
    case AccountRecord.Identities => new AccountRecord.Identity(AccountDocuments.identity(Stored(Identities, document)))
    case _ => invalid
  }
}
