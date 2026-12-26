package ponygirls.auth

import java.sql.{Connection, PreparedStatement, ResultSet}
import java.time.{Clock, Duration, Instant, OffsetDateTime}
import scala.util.Using

/** Connection-level account persistence. The caller owns admission, transaction,
  * commit/rollback and lifecycle; authentication never opens a nested connection.
  *
  * The operations here run under the standard rules ([[AccountRules.standard]]); `under` gives the same operations
  * under the rules a service states.
  */
object AccountSql extends AccountSqlOperations(AccountRules.standard, AccountEffects.none) {
  private val schemaVersion = 2
  /** The columns added to the tables of account schema 2 without a new version: a token's scopes and whether
    * configuration manages it, a session's end. An older binary names its columns in every insert and reads by name:
    * it ignores them, and the rows it writes get the standard values (`{api}`, false, no end) by the defaults. */
  private val Added = Vector(
    ("ponygirls_account_sessions", "expires_at", "ADD COLUMN expires_at timestamptz"),
    ("ponygirls_account_tokens", "scopes", "ADD COLUMN scopes text[] NOT NULL DEFAULT '{api}'"),
    ("ponygirls_account_tokens", "managed", "ADD COLUMN managed boolean NOT NULL DEFAULT false"))
  /** Which of the added columns the tables have, each as `table.column`: one read of the catalog, which takes no
    * lock on the tables. */
  private[auth] def addedColumns(c: Connection): Set[String] = Sql.rows(c, """SELECT t.name || '.' || a.attname FROM (VALUES ('ponygirls_account_tokens'), ('ponygirls_account_sessions')) AS t(name)
      JOIN pg_attribute a ON a.attrelid = to_regclass(t.name) AND a.attnum > 0 AND NOT a.attisdropped
      WHERE (t.name, a.attname) IN (('ponygirls_account_tokens', 'scopes'), ('ponygirls_account_tokens', 'managed'), ('ponygirls_account_sessions', 'expires_at'))""")(_.getString(1)).toSet
  /** Whether the tables have every column this code reads beyond those of the tables' first statement. */
  private[auth] def columnsCurrent(c: Connection): Boolean = addedColumns(c).size == Added.size
  /** Idempotent. The tables of account schema 2, and the columns added to them since: each `ALTER TABLE` runs only
    * when the catalog does not have its column (a change of the catalog with a constant default, without a rewrite of
    * the table, which holds the table exclusively until the caller's transaction ends), so a start that finds the
    * columns reads the catalog and takes no lock on the tables for it. The schema's version stays 2: older binaries
    * keep starting on a database this has touched.
    *
    * '''The order of its locks.''' The catalog's read and the `ALTER TABLE` come before the two
    * `CREATE INDEX IF NOT EXISTS`: PostgreSQL takes `SHARE` on the table for such a statement before it looks for
    * the index and keeps it until the transaction ends, and an `ALTER TABLE` behind it would upgrade that lock. A unit
    * of a serving process that has read the table and then writes it would wait behind the `SHARE` while the `ALTER`
    * waits for the unit: a deadlock, which PostgreSQL ends by failing one of the two. Asked first, `ACCESS EXCLUSIVE`
    * waits while the transaction holds nothing on the table, and PostgreSQL lets the unit that read the table through
    * to its write. The sessions' table is altered before the tokens', the order in which the account units reach
    * them (a session is read before the tokens it issues, revokes or lists; the core ends an account's sessions
    * before its tokens). What remains: a unit that holds the tokens' table and then needs the sessions' (a sign-in
    * whose password is first looked up as a bearer's secret, `BearerSecretPasswords.Refused`) while this transaction
    * has altered the sessions' table and waits for the tokens'. PostgreSQL ends one of the two after its
    * `deadlock_timeout`: the first start of a release that adds a column is made with no other process of the service
    * serving, or a request or the start itself may fail once and is made again. */
  def initialize(c: Connection): Unit = {
    Sql.exec(c, "SELECT pg_advisory_xact_lock(71393723)")
    Sql.exec(c, "CREATE TABLE IF NOT EXISTS ponygirls_account_schema(version integer PRIMARY KEY CHECK(version>0))")
    val versions = Sql.rows(c, "SELECT version FROM ponygirls_account_schema ORDER BY version")(_.getInt(1))
    if (versions.nonEmpty && versions != Vector(1) && versions != Vector(schemaVersion)) throw AccountFailure("config")
    Sql.exec(c, """CREATE TABLE IF NOT EXISTS ponygirls_account_users(
      id text PRIMARY KEY, identity text NOT NULL CHECK(identity ~ '^[0-9a-f]{64}$'), enabled boolean NOT NULL)""")
    Sql.exec(c, """CREATE TABLE IF NOT EXISTS ponygirls_account_sessions(
      id text NOT NULL UNIQUE, owner text NOT NULL, digest text PRIMARY KEY CHECK(digest ~ '^[0-9a-f]{64}$'),
      password_identity text NOT NULL CHECK(password_identity ~ '^[0-9a-f]{64}$'))""")
    Sql.exec(c, """CREATE TABLE IF NOT EXISTS ponygirls_account_tokens(
      id text PRIMARY KEY, owner text NOT NULL, digest text NOT NULL UNIQUE CHECK(digest ~ '^[0-9a-f]{64}$'),
      name text NOT NULL, created_at timestamptz NOT NULL, revoked boolean NOT NULL DEFAULT false)""")
    val held = addedColumns(c)
    // One statement for each table that lacks a column, the sessions' first: none when the catalog has them all.
    Added.map(_._1).distinct.foreach { table =>
      val missing = Added.collect { case (`table`, column, clause) if !held(s"$table.$column") => clause }
      if (missing.nonEmpty) Sql.exec(c, s"ALTER TABLE $table " + missing.mkString(", "))
    }
    // The indexes last: each of these takes SHARE on its table and keeps it, whether or not the index exists.
    Sql.exec(c, "CREATE INDEX IF NOT EXISTS ponygirls_account_session_owner ON ponygirls_account_sessions(owner)")
    Sql.exec(c, "CREATE INDEX IF NOT EXISTS ponygirls_account_token_owner ON ponygirls_account_tokens(owner)")
    if (versions == Vector(1)) Sql.exec(c, "UPDATE ponygirls_account_schema SET version=? WHERE version=1", schemaVersion)
    else Sql.exec(c, "INSERT INTO ponygirls_account_schema(version) VALUES(?) ON CONFLICT DO NOTHING", schemaVersion)
  }
  /** The operations of this object under the rules a service states, on the same tables. */
  def under(rules: AccountRules): AccountSqlOperations = new AccountSqlOperations(rules, AccountEffects.none)
  /** `under(rules)`, telling the service what the operations change beside the account rows ([[AccountEffects]]): the
    * service builds `effects` over the unit of the connection it will pass, and so builds this value for that unit. */
  def under(rules: AccountRules, effects: AccountEffects): AccountSqlOperations = new AccountSqlOperations(rules, effects)
}

/** The account operations on the caller's connection under one service's rules: [[AccountSql]] is them under the
  * standard rules, `AccountSql.under` under others. */
sealed class AccountSqlOperations private[auth] (rules: AccountRules, effects: AccountEffects) {
  private def accounts(c: Connection): Accounts = new Accounts(new PostgresAccounts(c), Clock.systemUTC(), rules, effects)
  def reconcile(c: Connection, users: Vector[AccountUser]): Unit = accounts(c).reconcile(users)
  /** Whether the stored fingerprints are those of `users` (`AccountReads.reconciled`): the read `reconcile` begins
    * with, and no other statement. */
  def reconciled(c: Connection, users: Vector[AccountUser]): Boolean = accounts(c).reconciled(users)
  /** The whole installation on the caller's connection (`AccountStore.install`): the directory lock, the shared
    * check of the declared ids and logins against the imperative accounts (`ImperativeAccountSql.installDeclared`),
    * then the reconciliation of `users` with the managed tokens and, under `AccountInstallation.Sweeping`, the sweep
    * under the merged directory. `imperativeAccountsOn`: whether imperative accounts are on: under
    * `AccountInstallation.Sweeping` the merged directory holds the active imperative accounts exactly then. It is the
    * switch, not the accounts' settings: no key file is read for an installation. Under the standard rules and without
    * managed tokens it sends the statements of `ImperativeAccountSql.installDeclared(c, declared)(reconcile(c, users))`. */
  def install(c: Connection, imperativeAccountsOn: Boolean, declared: DeclaredDirectory, users: Vector[AccountUser], managed: Option[Vector[ManagedToken]]): Unit =
    installChecked(c, imperativeAccountsOn, declared, users, managed)(())
  /** `install` with a rule of the service on what is being installed, run on the connection after the shared check
    * and before the reconciliation: an error `check` raises refuses the installation. */
  private[auth] def installChecked(c: Connection, imperativeAccountsOn: Boolean, declared: DeclaredDirectory, users: Vector[AccountUser],
      managed: Option[Vector[ManagedToken]])(check: => Unit): Unit = {
    new PostgresAccounts(c).lockDirectory()
    val sweeping = rules.installation == AccountInstallation.Sweeping
    // One read of the imperative accounts: the shared check and, for a sweep, the merged directory.
    val merged = ImperativeAccountSql.directory(c, sweeping && imperativeAccountsOn, declared)
    check
    accounts(c).install(users, Option.when(sweeping)(users ++ merged.filter(_.origin == AccountOrigin.Imperative)), managed, true)
  }
  /** The declared sign-in on the caller's connection. `derived` holds the password derivations made before the caller's
    * transaction began: nothing is derived on the connection, and a transaction that was not given the derivation its
    * rows ask for ends `DerivationRequired` before any lock and any write (`PasswordDerivations` runs it again). */
  def login(c: Connection, users: Vector[AccountUser], login: String, password: String, derived: Derived): AccountSession =
    accounts(c).login(users, login, password, derived)
  def loginReplacing(c: Connection, users: Vector[AccountUser], login: String, password: String, derived: Derived, previous: Option[String]): AccountLogin =
    accounts(c).loginReplacing(users, login, password, derived, previous)
  def establish(c: Connection, users: Vector[AccountUser], userId: String, previous: Option[String]): AccountLogin =
    accounts(c).establish(users, userId, previous)
  /** `establish` for a session that is live only before `lifetime` has passed since its creation, by the database's
    * clock (`Accounts.establish`). */
  def establishEnding(c: Connection, users: Vector[AccountUser], userId: String, previous: Option[String], lifetime: Duration): AccountLogin =
    accounts(c).establish(users, userId, previous, Some(lifetime))
  def lockOwners(c: Connection, declarative: Vector[String], imperative: Vector[String]): Unit = accounts(c).lockOwners(declarative, imperative)
  def revokeSessions(c: Connection, owner: String, keep: Option[AccountCredential]): Unit = accounts(c).revokeSessions(owner, keep)
  def revokeTokens(c: Connection, owner: String): Unit = accounts(c).revokeTokens(owner)
  def browser(c: Connection, users: Vector[AccountUser], secret: String): Option[AccountCredential] = accounts(c).browser(users, secret)
  def bearer(c: Connection, users: Vector[AccountUser], secret: String): Option[AccountCredential] = accounts(c).bearer(users, secret)
  def live(c: Connection, users: Vector[AccountUser], userId: String, tokenId: String, digest: String): Boolean = accounts(c).live(users, userId, tokenId, digest)
  /** Whether the credential is live, judged by its kind (`AccountReads.live`). */
  def live(c: Connection, users: Vector[AccountUser], credential: AccountCredential): Boolean = accounts(c).live(users, credential)
  /** A bearer's credential with its token's scopes and whether configuration manages it (`AccountReads.grant`). */
  def grant(c: Connection, users: Vector[AccountUser], secret: String): Option[AccountGrant] = accounts(c).grant(users, secret)
  def grant(c: Connection, users: Vector[AccountUser], bearer: AccountCredential): Option[AccountGrant] = accounts(c).grant(users, bearer)
  /** The credential's own exclusion, a lock on its row for the rest of the transaction (`FOR UPDATE` on a session,
    * `FOR SHARE` on a token), and whether the credential is live (`AccountStore.pin`). */
  def pin(c: Connection, users: Vector[AccountUser], credential: AccountCredential): Boolean = accounts(c).pin(users, credential)
  /** A sign-out by the credential, under the session's row lock alone (`AccountStore.endSession`). */
  def endSession(c: Connection, users: Vector[AccountUser], session: AccountCredential): Unit = accounts(c).endSession(users, session)
  def logout(c: Connection, users: Vector[AccountUser], secret: String): Unit = accounts(c).logout(users, secret)
  def tokens(c: Connection, owner: String): Vector[AccountToken] = accounts(c).tokens(owner)
  def issue(c: Connection, users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = accounts(c).issue(users, session, name)
  /** `issue` with the list of scopes the token is given, which the rules admit or refuse (`AccountRules.scopes`). */
  def issue(c: Connection, users: Vector[AccountUser], session: AccountCredential, name: String, scopes: Vector[String]): AccountIssued =
    accounts(c).issue(users, session, name, scopes)
  def revoke(c: Connection, users: Vector[AccountUser], session: AccountCredential, id: String): Unit = accounts(c).revoke(users, session, id)
}

/** A row of the session and of the token table as this code reads it, for every reader of the tables (the repository,
  * the export of a migration): every column, by name. A row without one of them fails the read (a table that an older
  * binary made and no current one initialised), and so does a `scopes` that is no list of texts (a null element, more
  * than one dimension); nothing is a default. */
private[auth] object PostgresAccounts {
  def session(r: ResultSet): StoredSession = StoredSession(r.getString("id"), r.getString("owner"), r.getString("digest"), r.getString("password_identity"),
    Option(r.getObject("expires_at", classOf[OffsetDateTime])).map(_.toInstant))
  def token(r: ResultSet): StoredToken = StoredToken(r.getString("id"), r.getString("owner"), r.getString("digest"), r.getString("name"), r.getObject("created_at", classOf[OffsetDateTime]).toInstant,
    r.getBoolean("revoked"), scopes(r), r.getBoolean("managed"))
  private def scopes(r: ResultSet): Vector[String] = Option(r.getArray("scopes")).map(_.getArray) match {
    case Some(texts: Array[String]) if !texts.contains(null) => texts.toVector
    case _ => RowChecks.refuse("scopes that are no list of texts")
  }
}

private[auth] final class PostgresAccounts(c: Connection) extends AccountRepository {
  private def readSession(r: ResultSet): StoredSession = PostgresAccounts.session(r)
  private def readToken(r: ResultSet): StoredToken = PostgresAccounts.token(r)
  def now: Instant = Sql.rows(c, "SELECT clock_timestamp()")(_.getObject(1, classOf[OffsetDateTime]).toInstant).head
  def lockDirectory(): Unit = Sql.exec(c, "SELECT pg_advisory_xact_lock(hashtextextended(?,71393723))", "ponygirls-account-directory")
  def lockOwner(owner: String): Unit = Sql.exec(c, "SELECT pg_advisory_xact_lock(hashtextextended(?,71393723))", "ponygirls-account:" + owner)
  private def readUser(r: ResultSet): StoredUser = StoredUser(r.getString("id"), r.getString("identity"), r.getBoolean("enabled"))
  def allUsers: Vector[StoredUser] = Sql.rows(c, "SELECT * FROM ponygirls_account_users")(readUser)
  def user(owner: String): Option[StoredUser] = Sql.rows(c, "SELECT * FROM ponygirls_account_users WHERE id=?", owner)(readUser).headOption
  def putUser(row: StoredUser): Unit = Sql.exec(c, "INSERT INTO ponygirls_account_users(id,identity,enabled) VALUES(?,?,?) ON CONFLICT(id) DO UPDATE SET identity=excluded.identity,enabled=excluded.enabled", row.id, row.identity, row.enabled)
  def sessions: Vector[StoredSession] = Sql.rows(c, "SELECT * FROM ponygirls_account_sessions")(readSession)
  def ownerSessions(owner: String): Vector[StoredSession] = Sql.rows(c, "SELECT * FROM ponygirls_account_sessions WHERE owner=?", owner)(readSession)
  def session(digest: String): Option[StoredSession] = Sql.rows(c, "SELECT * FROM ponygirls_account_sessions WHERE digest=?", digest)(readSession).headOption
  def pinSession(digest: String): Option[StoredSession] = Sql.rows(c, "SELECT * FROM ponygirls_account_sessions WHERE digest=? FOR UPDATE", digest)(readSession).headOption
  def insertSession(row: StoredSession): Unit = Sql.exec(c, "INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity,expires_at) VALUES(?,?,?,?,?::timestamptz)",
    row.id, row.owner, row.digest, row.passwordIdentity, Sql.Absent(row.expiresAt.map(_.toString)))
  /** The statement of before, and the number of rows it says it removed: no statement is added for the answer. */
  def deleteSession(digest: String): Boolean = Sql.changed(c, "DELETE FROM ponygirls_account_sessions WHERE digest=?", digest) > 0
  def allTokens: Vector[StoredToken] = Sql.rows(c, "SELECT * FROM ponygirls_account_tokens")(readToken)
  def tokenByDigest(digest: String): Option[StoredToken] = Sql.rows(c, "SELECT * FROM ponygirls_account_tokens WHERE digest=?", digest)(readToken).headOption
  def pinToken(digest: String): Option[StoredToken] = Sql.rows(c, "SELECT * FROM ponygirls_account_tokens WHERE digest=? FOR SHARE", digest)(readToken).headOption
  def token(id: String): Option[StoredToken] = Sql.rows(c, "SELECT * FROM ponygirls_account_tokens WHERE id=?", id)(readToken).headOption
  def tokens(owner: String): Vector[StoredToken] = Sql.rows(c, "SELECT * FROM ponygirls_account_tokens WHERE owner=? ORDER BY revoked,created_at,id", owner)(readToken)
  def insertToken(row: StoredToken): Unit = Sql.exec(c, "INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,revoked,scopes,managed) VALUES(?,?,?,?,?::timestamptz,?,?,?)",
    row.id, row.owner, row.digest, row.name, row.createdAt.toString, row.revoked, Sql.Texts(row.scopes), row.managed)
  def revokeToken(id: String): Unit = Sql.exec(c, "UPDATE ponygirls_account_tokens SET revoked=true WHERE id=?", id)
  def deleteToken(id: String): Unit = Sql.exec(c, "DELETE FROM ponygirls_account_tokens WHERE id=?", id)
  def updateToken(id: String, digest: String, name: String, scopes: Vector[String]): Unit =
    Sql.exec(c, "UPDATE ponygirls_account_tokens SET digest=?,name=?,scopes=?,revoked=false WHERE id=?", digest, name, Sql.Texts(scopes), id)
}

private object Sql {
  /** A text that may be absent: SQL `NULL` then. */
  final case class Absent(text: Option[String])
  /** A list of texts: a `text[]`. */
  final case class Texts(values: Vector[String])
  type Param = String | Int | Boolean | Absent | Texts
  private def bind(p: PreparedStatement, args: Seq[Param]): Unit = args.zipWithIndex.foreach { case (value, index) => value match {
    case text: String => p.setString(index + 1, text)
    case number: Int => p.setInt(index + 1, number)
    case flag: Boolean => p.setBoolean(index + 1, flag)
    case Absent(Some(text)) => p.setString(index + 1, text)
    case Absent(None) => p.setNull(index + 1, java.sql.Types.VARCHAR)
    case Texts(values) => p.setArray(index + 1, p.getConnection.createArrayOf("text", values.toArray[AnyRef]))
  }}
  def exec(c: Connection, sql: String, args: Param*): Unit = Using.resource(c.prepareStatement(sql)) { statement =>
    bind(statement, args)
    statement.execute()
    ()
  }
  /** `exec`, answering the number of rows the statement says it changed: the count of the statement's completion,
    * which the server sends with every statement, so that nothing more is asked of it. */
  def changed(c: Connection, sql: String, args: Param*): Int = Using.resource(c.prepareStatement(sql)) { statement =>
    bind(statement, args)
    statement.execute()
    statement.getUpdateCount
  }
  def rows[A](c: Connection, sql: String, args: Param*)(read: ResultSet => A): Vector[A] = Using.resource(c.prepareStatement(sql)) { statement =>
    bind(statement, args)
    Using.resource(statement.executeQuery()) { result =>
      val rows = Vector.newBuilder[A]
      while (result.next()) rows += read(result)
      rows.result()
    }
  }
}
