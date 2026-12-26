package ponygirls.auth.mongodb

import com.mongodb.client.model.{Filters, Sorts}
import ponygirls.auth.{AccountExport, AccountPiece, AccountRecord, IndexingService}
import ponygirls.mongodb.{Query, ReadUnit, Stored}

/** Account rows in the caller's snapshot, for verifying an import. Each piece reads one kind in `_id` order;
  * preferences are restricted to `service`. No call opens a transaction or writes. */
object MongoAccountReadBack {
  import MongoAccounts.{Enrollments, Fingerprints, Identities, ImperativeUsers, Preferences, Sessions, Tokens}

  private val Collections = Vector(Fingerprints, Sessions, Tokens, ImperativeUsers, Enrollments, Preferences, Identities)

  def on(unit: ReadUnit, service: IndexingService): AccountExport = (after: Option[String], limit: Int) => {
    require(limit >= 1, "invalid piece size")
    val (kind, last) = after.fold(0 -> Option.empty[String]) { position =>
      val parts = position.split(":", 2)
      val kind = parts(0).toIntOption.filter(Collections.indices.contains).getOrElse(throw new IllegalArgumentException("invalid account position"))
      kind -> parts.lift(1)
    }
    val collection = Collections(kind)
    val prefix = PreferenceRows.prefix(service)
    val scope = if (collection == Preferences) Filters.and(Filters.gte("_id", prefix), Filters.lt("_id", prefix.dropRight(1) + "0")) else Filters.empty()
    val filter = last.fold(scope)(key => Filters.and(scope, Filters.gt("_id", key)))
    val found = unit.in(collection).all(Query(filter).sorted(Sorts.ascending("_id")).limited(limit)).map(Stored(collection, _))
    val records = found.map { row =>
      val record: AccountRecord = collection match {
        case Fingerprints => new AccountRecord.Fingerprint(AccountDocuments.user(row))
        case Sessions => new AccountRecord.Session(AccountDocuments.session(row))
        case Tokens => new AccountRecord.Token(AccountDocuments.token(row))
        case ImperativeUsers => new AccountRecord.Imperative(AccountDocuments.imperativeUser(row))
        case Enrollments => new AccountRecord.Enrollment(AccountDocuments.enrollment(row))
        case Preferences => new AccountRecord.Preference(service, row.id.drop(prefix.length), PreferenceRows.decode(row))
        case Identities => new AccountRecord.Identity(AccountDocuments.identity(row))
      }
      record
    }
    val next = if (found.size == limit) Some(s"$kind:${found.last.id}") else Option.when(kind + 1 < Collections.size)((kind + 1).toString)
    AccountPiece(records, next)
  }
}
