package ponygirls.auth.clickhouse

import ponygirls.auth.{AccountExport, AccountImportRefusal, AccountImportRefused, AccountPiece, AccountRecord, IndexingPreference, IndexingService, RepositoryAccountImport, RowChecks,
  StoredPreferences}
import ponygirls.clickhouse.{KeyRange, ReadView, WriteView}

/** The indexing preferences as rows of a unit of work, under the keys they are stored by ([[IndexingPreferenceLayout]]):
  * what an import writes beside the row stores. */
private[clickhouse] final class StoredPreferenceRows(rows: UnitRows) extends StoredPreferences {
  private def key(service: IndexingService, ownerKey: String): String = IndexingPreferenceLayout.prefix(service) + ownerKey
  def all(service: IndexingService): Vector[(String, IndexingPreference)] = throw new UnsupportedOperationException("an export reads the rows by ranges")
  def get(service: IndexingService, ownerKey: String): Option[IndexingPreference] = rows.call {
    rows.row(AccountKinds.IndexingPreference, key(service, ownerKey)).map(row => AccountCodecs.preference(AccountKinds.IndexingPreference, row.columns))
  }
  def put(service: IndexingService, ownerKey: String, row: IndexingPreference): Unit = rows.call {
    rows.put(AccountKinds.IndexingPreference, key(service, ownerKey), "", AccountCodecs.columns(row))
  }
}

/** The export and the import of the account rows in a unit of work of the engine that the caller runs: the
  * counterparts of `AccountExportSql` on a connection and of `MemoryAccountStorage.exported` and `imported`. */
private[clickhouse] object AccountTransferRows {
  import AccountKinds.{Enrollment, Identity, ImperativeUser, Session, Token, User}
  private val Preference = AccountKinds.IndexingPreference
  /** The kinds an export reads, in the order of `AccountRecord.Kinds`: the row a record is, by the key it has there.
    * The rows beside it (a session by its id and under its owner, a token likewise) hold nothing more: an import
    * writes them again from the record. */
  private val Primary = Vector(User, Session, Token, ImperativeUser, Enrollment, Preference, Identity)

  /** The account rows of the view's state, with the indexing preferences of `service`. A piece is one bounded read: a
    * range of the kind's keys after a position, in the order of the keys' bytes. A position names the kind and the
    * last key given. A row the row stores do not read fails the export as it fails them. */
  def exported(view: ReadView, service: IndexingService): AccountExport = (after: Option[String], limit: Int) => {
    require(limit >= 1, "invalid piece size")
    val (kind, last) = after.fold(0 -> Option.empty[String]) { position =>
      val cut = position.indexOf(':')
      val index = if (cut < 0) None else position.take(cut).toIntOption.filter(index => index >= 0 && index < Primary.size)
      index.getOrElse(throw new IllegalArgumentException("invalid export position")) -> Some(position.drop(cut + 1)).filter(_.nonEmpty)
    }
    val stored = Primary(kind)
    val prefix = if (stored == Preference) IndexingPreferenceLayout.prefix(service) else ""
    def under[A](row: A, written: String, key: String): A = if (written == key) row else RowChecks.refuse(s"a row of $stored under another key")
    val found = view.range(KeyRange(stored, prefix, last, limit, reverse = false)).map { row =>
      val record: AccountRecord = stored match {
        case User => val held = AccountCodecs.user(stored, row.body); new AccountRecord.Fingerprint(under(held, held.id, row.key))
        case Session => val held = AccountCodecs.session(stored, row.body); new AccountRecord.Session(under(held, held.digest, row.key))
        case Token => val held = AccountCodecs.token(stored, row.body); new AccountRecord.Token(under(held, held.digest, row.key))
        case ImperativeUser => val held = AccountCodecs.imperativeUser(stored, row.body); new AccountRecord.Imperative(under(held, held.id, row.key))
        case Enrollment => val held = AccountCodecs.enrollment(stored, row.body); new AccountRecord.Enrollment(under(held, held.id, row.key))
        case Identity =>
          val held = AccountCodecs.identity(stored, row.body)
          RowChecks.identity(held.key)
          new AccountRecord.Identity(under(held, held.key.digest, row.key))
        case _ => new AccountRecord.Preference(service, row.key.drop(prefix.length), AccountCodecs.preference(stored, row.columns))
      }
      row.key -> record
    }
    val next = if (found.size == limit) Some(s"$kind:${found.last._1}") else Option.when(kind + 1 < Primary.size)(s"${kind + 1}:")
    AccountPiece(found.map(_._2), next)
  }

  /** One piece of an import through the row stores of the caller's unit ([[RepositoryAccountImport]]): a refusal is
    * raised, and the unit must not commit. */
  def imported(view: WriteView, records: Vector[AccountRecord]): Unit = {
    val rows = new UnitRows(view, Some(view))
    try new RepositoryAccountImport(new AccountRows(rows), new ImperativeRows(rows), new StoredPreferenceRows(rows)).take(records)
    catch { case _: IllegalArgumentException => throw AccountImportRefused(AccountImportRefusal.Invalid) }
    rows.verify()
  }
}
