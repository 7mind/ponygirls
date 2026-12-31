package ponygirls.auth

import java.time.{Clock, Instant}
import ponygirls.auth.sso.{IdentityKey, StoredIdentity}

/** The hand-written in-memory [[ImperativeUserRepository]]: the rows of `ImperativeAccountSql`'s tables (imperative
  * users, pending enrollments, the identities of provider sign-in), read and written as `PostgresImperativeUsers` reads and writes them. It refuses what
  * the tables refuse: a user id outside the username pattern, an e-mail address shorter than 3 or longer than 254
  * characters, a negative failure counter, a pending administrator, an enrollment whose id or digest another name's
  * enrollment holds, a digest that is not 64 lower-case hexadecimal digits, and U+0000 in any text it is given; of an
  * identity, what `RowChecks.identity` refuses.
  * Tests and local experiments only: nothing survives the process.
  *
  * Not safe for use by two threads at once: its owner runs one transaction at a time, and undoes a failed one with
  * `transaction`.
  *
  * Where it cannot equal PostgreSQL:
  *  - Locks. `lockDirectory` returns at once, because nothing else runs: no transaction waits for another, so the
  *    interleavings of a sign-up, an installation of the declared directory and a reconciliation are stated on
  *    PostgreSQL only (`AccountRaceSuite`).
  *  - Order. `users` is ordered by id and `enrollments` by creation time and id, as the tables' queries order them;
  *    ids are compared by code unit here and under the database's collation there (the same order under a `C`
  *    collation).
  *  - Text and time. A string that UTF-8 cannot encode (an unpaired surrogate) is kept as given; over JDBC it reaches
  *    PostgreSQL as `?`. An instant is kept as given; PostgreSQL keeps microseconds and rounds what is finer (the
  *    imperative core truncates to microseconds before it writes). The size limits of PostgreSQL's text and byte
  *    strings and the range of its timestamps are not modelled. */
final class MemoryImperativeUsers extends ImperativeUserRepository {
  import RowChecks.{checked, refuse, text, texts}
  private var userRows = Map.empty[String, StoredImperativeUser]
  private var enrollmentRows = Map.empty[String, StoredEnrollment]
  /** By `key.digest`. */
  private var identityRows = Map.empty[String, StoredIdentity]
  private var written = 0L
  /** The inserts, updates and deletes of user rows made so far. A transaction that is undone leaves its writes counted:
    * what was written is counted, not what was kept. For the module's suites, which compare the writes of two attempts. */
  private[auth] def userWrites: Long = written

  /** Runs `work` as one transaction: its writes to this store are undone when it throws. */
  def transaction[A](work: => A): A = {
    val (users, enrollments, identities) = (userRows, enrollmentRows, identityRows)
    try work catch { case failure: Throwable => userRows = users; enrollmentRows = enrollments; identityRows = identities; throw failure }
  }
  /** The imperative core over this store, for code outside this package: what `ImperativeAccountSql.accounts` is on a
    * connection. `sessions` and `history` are the service's ports in the same transaction; `derived` holds the password
    * derivations made before it began (`Derived`). */
  def accounts(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory,
    derived: Derived, clock: Clock): ImperativeAccounts = new ImperativeAccounts(this, settings, declared, sessions, history, derived, clock)

  def lockDirectory(): Unit = ()
  def users: Vector[StoredImperativeUser] = userRows.values.toVector.sortBy(_.id)
  def user(id: String): Option[StoredImperativeUser] = { text(id); userRows.get(id) }
  /** A duplicate id aborts the transaction as `username-unavailable`; nothing is ever adopted. */
  def insertUser(row: StoredImperativeUser): Unit = {
    texts(row)
    checked(row)
    if (userRows.contains(row.id)) throw AccountFailure("username-unavailable")
    userRows += row.id -> row
    written += 1
  }
  def updateUser(row: StoredImperativeUser): Unit = {
    texts(row)
    if (!userRows.contains(row.id)) throw AccountFailure("unavailable")
    checked(row)
    userRows += row.id -> row
    written += 1
  }
  def deleteUser(id: String): Unit = {
    text(id)
    if (!userRows.get(id).exists(_.status == AccountStatus.Pending)) throw AccountFailure("unavailable")
    userRows -= id
    written += 1
  }
  override def removeUser(id: String): Unit = {
    text(id)
    if (!userRows.get(id).exists(_.status != AccountStatus.Pending)) throw AccountFailure("unavailable")
    userRows -= id
    written += 1
  }
  def enrollments: Vector[StoredEnrollment] = enrollmentRows.values.toVector.sortBy(row => (row.createdAt, row.id))
  def enrollmentByDigest(digest: String): Option[StoredEnrollment] = { text(digest); enrollmentRows.values.find(_.digest == digest) }
  def putEnrollment(row: StoredEnrollment): Unit = {
    RowChecks.enrollment(row)
    val kept = enrollmentRows.filterNot(_._2.username == row.username)
    if (kept.contains(row.id) || kept.values.exists(_.digest == row.digest)) refuse("an enrollment of another name has this id or digest")
    enrollmentRows = kept + (row.id -> row)
  }
  def deleteEnrollment(id: String): Unit = { text(id); enrollmentRows -= id }
  def deleteExpiredEnrollments(now: Instant): Unit = enrollmentRows = enrollmentRows.filter(_._2.expiresAt.isAfter(now))
  override def identities: Vector[StoredIdentity] = identityRows.toVector.sortBy(_._1).map(_._2)
  override def identity(key: IdentityKey): Option[StoredIdentity] = { RowChecks.identity(key); identityRows.get(key.digest) }
  override def putIdentity(row: StoredIdentity): Unit = { RowChecks.identity(row); identityRows += row.key.digest -> row }
  override def deleteIdentity(key: IdentityKey): Unit = { RowChecks.identity(key); identityRows -= key.digest }
}
