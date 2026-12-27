package ponygirls.auth

import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.sql.Connection
import java.time.Instant
import java.util.Base64
import ponygirls.auth.sso.StoredIdentity

/** One stored row of the account library, as a store gives it to a migration and takes it from one: a fingerprint of
  * the declared directory (a tombstone among them), a browser session (with its end, when it has one), a token (issued
  * or managed by configuration, revoked ones among them, with its scopes in their order), an
  * imperative user with its failure counters and its sealed second factor, a pending enrollment, an indexing
  * preference of one service's account, or an identity of provider sign-in. It holds exactly what the stored row holds, digests and password hashes among
  * it, and nothing a store derives from a row.
  *
  * Opaque outside the library: a caller learns a record's `kind`, for a count, and its `fingerprint`, the SHA-256 of an
  * unambiguous encoding of the row's values, by which two stores are compared. Two records are equal when their rows
  * hold the same values. Neither a record nor its fingerprint belongs in a log line.
  *
  * A change of the stored rows (a column, a kind) changes this type, its encoding and the contract of the export and
  * the import (`AccountTransferContract`) in the same change: a row that is stored and not carried is lost by a
  * migration without a failing case. */
sealed abstract class AccountRecord private[auth] (val kind: String) {
  private[auth] def parts: List[Json]
  final lazy val fingerprint: Array[Byte] = MessageDigest.getInstance("SHA-256").digest(Json.arr((Json.fromString(kind) :: parts)*).noSpaces.getBytes(UTF_8))
  final override def equals(other: Any): Boolean = other match {
    case that: AccountRecord => java.util.Arrays.equals(fingerprint, that.fingerprint)
    case _ => false
  }
  final override def hashCode: Int = java.util.Arrays.hashCode(fingerprint)
  final override def toString: String = s"AccountRecord($kind,<redacted>)"
}
object AccountRecord {
  /** The kinds, in the order an export gives them. */
  val Fingerprints = "fingerprints"
  val Sessions = "sessions"
  val Tokens = "tokens"
  val ImperativeUsers = "imperative-users"
  val Enrollments = "enrollments"
  val Preferences = "preferences"
  /** Appended after the kinds of before: a kind is named by its index in stored positions. */
  val Identities = "identities"
  val Kinds: Vector[String] = Vector(Fingerprints, Sessions, Tokens, ImperativeUsers, Enrollments, Preferences, Identities)

  private def text(value: String): Json = Json.fromString(value)
  private def time(value: Instant): Json = Json.fromString(value.toString)
  private def bytes(value: Array[Byte]): Json = Json.fromString(Base64.getEncoder.encodeToString(value))
  private def optional[A](value: Option[A])(json: A => Json): Json = value.fold(Json.Null)(json)
  private def counter(value: FailureCounter): List[Json] = List(Json.fromInt(value.failures), optional(value.failedAt)(time))

  private[auth] final class Fingerprint(val row: StoredUser) extends AccountRecord(Fingerprints) {
    private[auth] def parts: List[Json] = List(text(row.id), text(row.identity), Json.fromBoolean(row.enabled))
  }
  private[auth] final class Session(val row: StoredSession) extends AccountRecord(Sessions) {
    private[auth] def parts: List[Json] = List(text(row.id), text(row.owner), text(row.digest), text(row.passwordIdentity), optional(row.expiresAt)(time))
  }
  private[auth] final class Token(val row: StoredToken) extends AccountRecord(Tokens) {
    private[auth] def parts: List[Json] = List(text(row.id), text(row.owner), text(row.digest), text(row.name), time(row.createdAt), Json.fromBoolean(row.revoked),
      Json.arr(row.scopes.map(text)*), Json.fromBoolean(row.managed))
  }
  private[auth] final class Imperative(val row: StoredImperativeUser) extends AccountRecord(ImperativeUsers) {
    private[auth] def parts: List[Json] = List(text(row.id), text(row.status.text), text(row.email), text(row.passwordHash), text(row.totp.keyId), bytes(row.totp.nonce),
      bytes(row.totp.data), Json.fromLong(row.totpLastStep), Json.fromBoolean(row.totpRequired), Json.fromBoolean(row.admin)) ++
      counter(row.passwordFailures) ++ counter(row.totpFailures) ++ counter(row.recoveryFailures) ++
      List(time(row.createdAt), text(row.createdVia.text), optional(row.createdBy)(text), optional(row.approvedBy)(text), optional(row.approvedAt)(time),
        time(row.credentialsAt), time(row.updatedAt))
  }
  private[auth] final class Enrollment(val row: StoredEnrollment) extends AccountRecord(Enrollments) {
    private[auth] def parts: List[Json] = List(text(row.id), text(row.digest), text(row.username), text(row.kind.text), text(row.createdBy), time(row.createdAt), time(row.expiresAt))
  }
  /** `ownerKey`: the key the preference is stored under, the SHA-256 of the UTF-8 form of the account's exact id
    * (`IndexingPreferenceSql.ownerKey`): a store keeps no id beside it. */
  private[auth] final class Preference(val service: IndexingService, val ownerKey: String, val row: IndexingPreference) extends AccountRecord(Preferences) {
    private[auth] def parts: List[Json] = List(text(service.key), text(ownerKey), text(row.choice.toString), text(row.overrideChoice.toString), Json.fromLong(row.epoch))
  }
  /** An identity of provider sign-in: every value of its row, the three parts of its key among them. */
  private[auth] final class Identity(val row: StoredIdentity) extends AccountRecord(Identities) {
    private[auth] def parts: List[Json] = List(text(row.key.provider.value), text(row.key.scope), text(row.key.subject), optional(row.account)(text), optional(row.login)(text),
      optional(row.name)(text), optional(row.email)(text), text(row.outcome.text), optional(row.rule)(text), time(row.createdAt), time(row.checkedAt))
  }
}

/** Some records of an account export in the export's own order, and where to go on: `next` is the position after the
  * last of them; none when nothing follows. A position is a text of the export that issued it, and means the same in
  * a later export of the same rows. */
final case class AccountPiece(records: Vector[AccountRecord], next: Option[String])

/** The account rows of a store for a migration, in the unit of work (the transaction, the snapshot) of its caller, as
  * the row stores of the library read: kind after kind in the order of [[AccountRecord.Kinds]], each kind in an order
  * of the store's own, `limit` records in a piece at the most. A piece may hold fewer, also none, before the last one.
  * The indexing preferences are those of one service. A row the store's readers do not read fails the export as it
  * fails them. */
trait AccountExport {
  def records(after: Option[String], limit: Int): AccountPiece
}

/** Why an account import refused a record: the rows' own rules, as the row stores keep them. */
enum AccountImportRefusal {
  /** A record whose key the store holds: a fingerprint of the id, a session of the digest or the id, a token of the id
    * or the digest, an imperative user of the id, an enrollment of the id, the digest or the name, a preference of the
    * service and the account, an identity of the key. */
  case Duplicate
  /** A record the rows refuse: what the tables' checks refuse (`RowChecks`), a text a store cannot keep. */
  case Invalid
}
/** A refusal of an account import. The unit of work that met it must not commit: nothing of its piece is kept. */
final case class AccountImportRefused(refusal: AccountImportRefusal) extends RuntimeException(refusal.toString)

/** The indexing preferences as rows, under the keys the stores keep them by: what an export reads and an import writes
  * beside the row stores of the library. `all` is in the order of the owner keys. */
private[auth] trait StoredPreferences {
  def all(service: IndexingService): Vector[(String, IndexingPreference)]
  def get(service: IndexingService, ownerKey: String): Option[IndexingPreference]
  def put(service: IndexingService, ownerKey: String, row: IndexingPreference): Unit
}

/** Every account row of a store that keeps the rows behind the library's row stores, in the caller's unit of work: the
  * rows as those stores read them, in the order of [[AccountRecord.Kinds]] and, within a kind, of the rows' keys by
  * code unit. For a store whose rows fit a unit's read (the in-memory storage); a store with ranges of its own reads
  * piece by piece instead. */
private[auth] object RepositoryAccountExport {
  def all(rows: AccountRepository, imperativeUsers: ImperativeUserRepository, preferences: StoredPreferences, service: IndexingService): Vector[AccountRecord] =
    rows.allUsers.sortBy(_.id).map(new AccountRecord.Fingerprint(_)) ++ rows.sessions.sortBy(_.digest).map(new AccountRecord.Session(_)) ++
      rows.allTokens.sortBy(_.id).map(new AccountRecord.Token(_)) ++ imperativeUsers.users.sortBy(_.id).map(new AccountRecord.Imperative(_)) ++
      imperativeUsers.enrollments.sortBy(_.id).map(new AccountRecord.Enrollment(_)) ++
      preferences.all(service).map((ownerKey, row) => new AccountRecord.Preference(service, ownerKey, row)) ++
      imperativeUsers.identities.map(new AccountRecord.Identity(_))
  /** An export of records read at one state: a position is the number of records before it. */
  def of(records: Vector[AccountRecord]): AccountExport = (after: Option[String], limit: Int) => {
    require(limit >= 1, "invalid piece size")
    val from = after.fold(0)(position => position.toIntOption.filter(index => index >= 0 && index <= records.size).getOrElse(throw new IllegalArgumentException("invalid export position")))
    val piece = records.slice(from, from + limit)
    AccountPiece(piece, Option.when(from + piece.size < records.size)((from + piece.size).toString))
  }
}

/** An account import into a store that keeps the rows behind the library's row stores, in the caller's unit of work,
  * through the calls those stores have for a new row: what they keep unique they keep here (a session by digest and by
  * id, a token by id and by digest), what they check of a row they check, and a row is stored as given (a revoked
  * token revoked, a counter with its failures and their time, a tombstone disabled). Where a store's call would
  * replace a row (a fingerprint, an enrollment of the same name, a preference, an identity), the row is looked up first: an import
  * replaces nothing. A refusal is an [[AccountImportRefused]]; the caller's unit must then end without a commit. */
private[auth] final class RepositoryAccountImport(rows: AccountRepository, imperativeUsers: ImperativeUserRepository, preferences: StoredPreferences) {
  private def duplicate(): Nothing = throw AccountImportRefused(AccountImportRefusal.Duplicate)
  /** A row store's own refusal of a row: its checks are faults that are no `AccountFailure`, its duplicates say so. */
  private def stored(insert: => Unit): Unit = try insert catch {
    case failure: AccountFailure if failure.code == "username-unavailable" => duplicate()
    case failure: IllegalStateException if failure.getMessage != null && failure.getMessage.contains("is stored") => duplicate()
    case _: IllegalStateException | _: AccountFailure => throw AccountImportRefused(AccountImportRefusal.Invalid)
  }
  def take(records: Vector[AccountRecord]): Unit = records.foreach {
    case record: AccountRecord.Fingerprint => stored { if (rows.user(record.row.id).nonEmpty) duplicate(); rows.putUser(record.row) }
    case record: AccountRecord.Session => stored(rows.insertSession(record.row))
    case record: AccountRecord.Token => stored(rows.insertToken(record.row))
    case record: AccountRecord.Imperative => stored(imperativeUsers.insertUser(record.row))
    case record: AccountRecord.Enrollment => stored {
      val row = record.row
      if (imperativeUsers.enrollments.exists(held => held.id == row.id || held.digest == row.digest || held.username == row.username)) duplicate()
      imperativeUsers.putEnrollment(row)
    }
    case record: AccountRecord.Preference => stored {
      RowChecks.hex64(record.ownerKey)
      if (record.row.epoch < 0) RowChecks.refuse("a negative epoch")
      if (preferences.get(record.service, record.ownerKey).nonEmpty) duplicate()
      preferences.put(record.service, record.ownerKey, record.row)
    }
    case record: AccountRecord.Identity => stored {
      if (imperativeUsers.identity(record.row.key).nonEmpty) duplicate()
      imperativeUsers.putIdentity(record.row)
    }
  }
}

/** The account rows of the shared tables for a migration, on the caller's connection: a PostgreSQL building block, as
  * `AccountSql` is. The caller's transaction decides which state is read (a migration reads at one snapshot).
  *
  * A piece is one statement: a range of the kind's primary key after a position, in that key's own order, with a
  * limit; no statement reads a table to its end. A position names the kind and the last key given. It changes nothing
  * and takes no lock. */
object AccountExportSql {
  import ImperativeStatements.{instant, query, text}
  /** Whether the tables are laid out as this code reads them: the three schemas of `AccountSql`,
    * `ImperativeAccountSql` and `IndexingPreferenceSql`, each at this code's version, and the columns `AccountSql`
    * added to the account tables without a new version (a token's scopes and `managed`, a session's end: a database
    * that an older binary initialised last has account schema 2 and not these columns, and is not current until a
    * current binary has started on it), and the table of the identities of provider sign-in, which
    * `ImperativeAccountSql` added without a new version. Nothing is created or changed. */
  def current(c: Connection): Boolean = {
    def held(table: String): Boolean = query(c, "SELECT to_regclass(?) IS NOT NULL", text(table))(_.getBoolean(1)).head
    def versions(table: String): Vector[Int] = query(c, s"SELECT version FROM $table ORDER BY version")(_.getInt(1))
    Vector("ponygirls_account_schema", "ponygirls_imperative_schema", "ponygirls_indexing_preferences", "ponygirls_account_identities").forall(held) &&
      versions("ponygirls_account_schema") == Vector(2) && versions("ponygirls_imperative_schema") == Vector(1) && AccountSql.columnsCurrent(c)
  }
  private def required(value: Option[Instant]): Instant = value.getOrElse(throw AccountFailure("unavailable"))
  private def decoded[A](values: Array[A], label: A => String, stored: String): A = values.find(label(_) == stored).getOrElse(throw AccountFailure("unavailable"))

  /** The export of the connection's rows, with the indexing preferences of `service`. */
  def on(c: Connection, service: IndexingService): AccountExport = (after: Option[String], limit: Int) => {
    require(limit >= 1, "invalid piece size")
    val (kind, last) = after.fold(0 -> Option.empty[String]) { position =>
      val cut = position.indexOf(':')
      val index = if (cut < 0) None else position.take(cut).toIntOption.filter(index => index >= 0 && index < AccountRecord.Kinds.size)
      index.getOrElse(throw new IllegalArgumentException("invalid export position")) -> Some(position.drop(cut + 1)).filter(_.nonEmpty)
    }
    /** One range of a table by its key column: the rows after `last`, `limit` at the most, each with its key. */
    def range[A](table: String, key: String, where: String = "", values: Seq[SqlValue] = Nil)(read: java.sql.ResultSet => A): Vector[(String, A)] = {
      val conditions = (Option(where).filter(_.nonEmpty) ++ last.map(_ => s"$key > ?")).mkString(" AND ")
      query(c, s"SELECT * FROM $table ${if (conditions.isEmpty) "" else "WHERE " + conditions} ORDER BY $key LIMIT ?",
        (values ++ last.map(text) :+ SqlValue.Integer(limit))*)(r => r.getString(key) -> read(r))
    }
    def counter(r: java.sql.ResultSet, path: FailurePath): FailureCounter = FailureCounter(r.getInt(s"${path.text}_failures"), instant(r, s"${path.text}_failed_at"))
    val found: Vector[(String, AccountRecord)] = AccountRecord.Kinds(kind) match {
      case AccountRecord.Fingerprints => range("ponygirls_account_users", "id")(r => new AccountRecord.Fingerprint(StoredUser(r.getString("id"), r.getString("identity"), r.getBoolean("enabled"))))
      // A session and a token by the reader of the row store itself: every column, as `PostgresAccounts` reads it.
      case AccountRecord.Sessions => range("ponygirls_account_sessions", "digest")(r => new AccountRecord.Session(PostgresAccounts.session(r)))
      case AccountRecord.Tokens => range("ponygirls_account_tokens", "id")(r => new AccountRecord.Token(PostgresAccounts.token(r)))
      case AccountRecord.ImperativeUsers => range("ponygirls_imperative_users", "id")(r => new AccountRecord.Imperative(StoredImperativeUser(r.getString("id"),
        decoded(AccountStatus.values, _.text, r.getString("status")), r.getString("email"), r.getString("password_hash"),
        SealedTotp(r.getString("totp_key_id"), r.getBytes("totp_nonce"), r.getBytes("totp_secret")), r.getLong("totp_last_step"), r.getBoolean("totp_required"), r.getBoolean("admin"),
        counter(r, FailurePath.Password), counter(r, FailurePath.Totp), counter(r, FailurePath.Recovery), required(instant(r, "created_at")),
        decoded(CreatedVia.values, _.text, r.getString("created_via")), Option(r.getString("created_by")), Option(r.getString("approved_by")), instant(r, "approved_at"),
        required(instant(r, "credentials_at")), required(instant(r, "updated_at")))))
      case AccountRecord.Enrollments => range("ponygirls_imperative_enrollments", "id")(r => new AccountRecord.Enrollment(StoredEnrollment(r.getString("id"), r.getString("digest"),
        r.getString("username"), decoded(EnrollmentKind.values, _.text, r.getString("kind")), r.getString("created_by"), required(instant(r, "created_at")), required(instant(r, "expires_at")))))
      case AccountRecord.Identities => range("ponygirls_account_identities", "key")(r => new AccountRecord.Identity(PostgresImperativeUsers.identity(r)))
      case _ => range("ponygirls_indexing_preferences", "owner_key", "service = ?", Seq(text(service.key))) { r =>
        def choice(column: String): IndexingChoice = r.getObject(column, classOf[java.lang.Boolean]) match {
          case null => IndexingChoice.Inherit
          case value if value.booleanValue() => IndexingChoice.Enable
          case _ => IndexingChoice.Disable
        }
        new AccountRecord.Preference(service, r.getString("owner_key"), IndexingPreference(choice("user_choice"), choice("admin_override"), r.getLong("epoch")))
      }
    }
    // A full piece goes on in its kind; a short one ends the kind, and the next kind starts from its beginning.
    val next = if (found.size == limit) Some(s"$kind:${found.last._1}") else Option.when(kind + 1 < AccountRecord.Kinds.size)(s"${kind + 1}:")
    AccountPiece(found.map(_._2), next)
  }
}
