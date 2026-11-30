package ponygirls.auth

import java.time.{Clock, Instant}

/** The hand-written in-memory [[ImperativeUserRepository]]: the rows of `ImperativeAccountSql`'s tables (imperative
  * users, pending enrollments), read and written as `PostgresImperativeUsers` reads and writes them. It refuses what
  * the tables refuse: a user id outside the username pattern, an e-mail address shorter than 3 or longer than 254
  * characters, a negative failure counter, a pending administrator, an enrollment whose id or digest another name's
  * enrollment holds, a digest that is not 64 lower-case hexadecimal digits, and U+0000 in any text it is given.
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
  import MemoryRows.{hex64, refuse, text}
  private var userRows = Map.empty[String, StoredImperativeUser]
  private var enrollmentRows = Map.empty[String, StoredEnrollment]

  /** Runs `work` as one transaction: its writes to this store are undone when it throws. */
  def transaction[A](work: => A): A = {
    val (users, enrollments) = (userRows, enrollmentRows)
    try work catch { case failure: Throwable => userRows = users; enrollmentRows = enrollments; throw failure }
  }
  /** The imperative core over this store, for code outside this package: what `ImperativeAccountSql.accounts` is on a
    * connection. `sessions` and `history` are the service's ports in the same transaction. */
  def accounts(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory,
    hasher: PasswordHasher, clock: Clock): ImperativeAccounts = new ImperativeAccounts(this, settings, declared, sessions, history, hasher, clock)

  /** The text columns of a user row. */
  private def texts(row: StoredImperativeUser): Unit =
    text((Vector(row.id, row.email, row.passwordHash, row.totp.keyId) ++ row.createdBy ++ row.approvedBy)*)
  /** The checks of the users table on a row; the e-mail address is measured in characters, as the table measures it. */
  private def checked(row: StoredImperativeUser): Unit = {
    val emailLength = row.email.codePointCount(0, row.email.length)
    if (!row.id.matches(ImperativePolicy.UsernamePattern)) refuse("a user id outside the username pattern")
    if (emailLength < ImperativePolicy.EmailMinimumLength || emailLength > ImperativePolicy.EmailMaximumLength) refuse("the length of an e-mail address")
    if (FailurePath.values.exists(path => row.counter(path).failures < 0)) refuse("a negative failure counter")
    if (row.status == AccountStatus.Pending && row.admin) refuse("a pending administrator")
  }

  def lockDirectory(): Unit = ()
  def users: Vector[StoredImperativeUser] = userRows.values.toVector.sortBy(_.id)
  def user(id: String): Option[StoredImperativeUser] = { text(id); userRows.get(id) }
  /** A duplicate id aborts the transaction as `username-unavailable`; nothing is ever adopted. */
  def insertUser(row: StoredImperativeUser): Unit = {
    texts(row)
    checked(row)
    if (userRows.contains(row.id)) throw AccountFailure("username-unavailable")
    userRows += row.id -> row
  }
  def updateUser(row: StoredImperativeUser): Unit = {
    texts(row)
    if (!userRows.contains(row.id)) throw AccountFailure("unavailable")
    checked(row)
    userRows += row.id -> row
  }
  def deleteUser(id: String): Unit = {
    text(id)
    if (!userRows.get(id).exists(_.status == AccountStatus.Pending)) throw AccountFailure("unavailable")
    userRows -= id
  }
  def enrollments: Vector[StoredEnrollment] = enrollmentRows.values.toVector.sortBy(row => (row.createdAt, row.id))
  def enrollmentByDigest(digest: String): Option[StoredEnrollment] = { text(digest); enrollmentRows.values.find(_.digest == digest) }
  def putEnrollment(row: StoredEnrollment): Unit = {
    text(row.id, row.digest, row.username, row.createdBy)
    hex64(row.digest)
    val kept = enrollmentRows.filterNot(_._2.username == row.username)
    if (kept.contains(row.id) || kept.values.exists(_.digest == row.digest)) refuse("an enrollment of another name has this id or digest")
    enrollmentRows = kept + (row.id -> row)
  }
  def deleteEnrollment(id: String): Unit = { text(id); enrollmentRows -= id }
  def deleteExpiredEnrollments(now: Instant): Unit = enrollmentRows = enrollmentRows.filter(_._2.expiresAt.isAfter(now))
}
