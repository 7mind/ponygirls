package ponygirls.auth

import java.time.{Clock, Instant}

/** The hand-written in-memory [[AccountRepository]]: the rows of `AccountSql`'s tables (the fingerprints of the declared
  * directory, the browser sessions, the tokens), read and written as `PostgresAccounts` reads and writes them: a row
  * is kept with every value it is given, a session's end, a token's scopes and whether configuration manages it among
  * them. It refuses what the tables refuse: a second session under a stored digest or id, a second token under a
  * stored id or digest, a digest or an identity that is not 64 lower-case hexadecimal digits, and U+0000 in any text
  * it is given. `clock` is the rows' clock, the store's time by which the end of a session is judged (`now`): the
  * system's unless one is given. Tests and local experiments only: nothing survives the process.
  *
  * Not safe for use by two threads at once: its owner runs one transaction at a time ([[MemoryAccountStorage]] does).
  *
  * Where it cannot equal PostgreSQL:
  *  - Locks. `lockDirectory` and `lockOwner` return at once, because nothing else runs: there are no lock waits, no
  *    order of acquisition and nothing that a transaction decides after it waited behind another one. Those are stated
  *    on PostgreSQL only (`AccountRaceSuite`).
  *  - Order. `tokens` is ordered as the table's query orders it, by revoked, creation time and id; ids are compared by
  *    code unit here and under the database's collation there (the same order under a `C` collation). The other reads
  *    have no order on either side.
  *  - Text and time. A string that UTF-8 cannot encode (an unpaired surrogate) is kept as given; over JDBC it reaches
  *    PostgreSQL as `?`. An instant is kept as given; PostgreSQL keeps microseconds and rounds what is finer (the
  *    account logic truncates to microseconds before it writes). The size limits of PostgreSQL's text and the range
  *    of its timestamps are not modelled. */
private[auth] final class MemoryAccounts(clock: Clock) extends AccountRepository {
  def this() = this(Clock.systemUTC())
  import RowChecks.{refuse, text}
  def now: Instant = clock.instant()
  private var userRows = Map.empty[String, StoredUser]
  /** By digest, the table's primary key. */
  private var sessionRows = Map.empty[String, StoredSession]
  /** By id, the table's primary key. */
  private var tokenRows = Map.empty[String, StoredToken]

  /** Runs `work` as one transaction: its writes to these rows are undone when it throws. */
  def transaction[A](work: => A): A = {
    val (users, sessions, tokens) = (userRows, sessionRows, tokenRows)
    try work catch { case failure: Throwable => userRows = users; sessionRows = sessions; tokenRows = tokens; throw failure }
  }

  def lockDirectory(): Unit = ()
  def lockOwner(owner: String): Unit = text(owner)
  def allUsers: Vector[StoredUser] = userRows.values.toVector
  def user(owner: String): Option[StoredUser] = { text(owner); userRows.get(owner) }
  def putUser(row: StoredUser): Unit = {
    RowChecks.fingerprint(row)
    userRows = userRows.updated(row.id, row)
  }
  def sessions: Vector[StoredSession] = sessionRows.values.toVector
  def ownerSessions(owner: String): Vector[StoredSession] = { text(owner); sessionRows.values.filter(_.owner == owner).toVector }
  def session(digest: String): Option[StoredSession] = { text(digest); sessionRows.get(digest) }
  /** Nothing to take: the owner of these rows runs one unit at a time. */
  def pinSession(digest: String): Option[StoredSession] = session(digest)
  def insertSession(row: StoredSession): Unit = {
    RowChecks.session(row)
    if (sessionRows.contains(row.digest) || sessionRows.values.exists(_.id == row.id)) refuse("a session with this digest or id is stored")
    sessionRows = sessionRows.updated(row.digest, row)
  }
  /** Whether a row was stored under the digest: the owner of these rows runs one unit at a time, so the row a unit
    * read is there when it removes it. */
  def deleteSession(digest: String): Boolean = {
    text(digest)
    val stored = sessionRows.contains(digest)
    sessionRows = sessionRows.removed(digest)
    stored
  }
  def allTokens: Vector[StoredToken] = tokenRows.values.toVector
  def tokenByDigest(digest: String): Option[StoredToken] = { text(digest); tokenRows.values.find(_.digest == digest) }
  /** Nothing to take: the owner of these rows runs one unit at a time. */
  def pinToken(digest: String): Option[StoredToken] = tokenByDigest(digest)
  def token(id: String): Option[StoredToken] = { text(id); tokenRows.get(id) }
  def tokens(owner: String): Vector[StoredToken] = {
    text(owner)
    tokenRows.values.filter(_.owner == owner).toVector.sortBy(t => (t.revoked, t.createdAt, t.id))
  }
  def insertToken(row: StoredToken): Unit = {
    RowChecks.token(row)
    if (tokenRows.contains(row.id) || tokenRows.values.exists(_.digest == row.digest)) refuse("a token with this id or digest is stored")
    tokenRows = tokenRows.updated(row.id, row)
  }
  /** A token that is not stored stays absent, as the table's `UPDATE` changes no row. */
  def revokeToken(id: String): Unit = { text(id); tokenRows.get(id).foreach(row => tokenRows = tokenRows.updated(id, row.copy(revoked = true))) }
  def deleteToken(id: String): Unit = { text(id); tokenRows = tokenRows.removed(id) }
  /** A token that is not stored stays absent, as the table's `UPDATE` changes no row; the owner, the creation time
    * and whether configuration manages the row stay as stored, as the statement names none of them. */
  def updateToken(id: String, digest: String, name: String, scopes: Vector[String]): Unit = {
    text(id)
    tokenRows.get(id).foreach { row =>
      val next = row.copy(digest = digest, name = name, scopes = scopes, revoked = false)
      RowChecks.token(next)
      if (tokenRows.values.exists(other => other.id != id && other.digest == digest)) refuse("a token with this digest is stored")
      tokenRows = tokenRows.updated(id, next)
    }
  }
}
