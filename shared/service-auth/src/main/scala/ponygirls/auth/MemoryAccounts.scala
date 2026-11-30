package ponygirls.auth

/** What the in-memory rows of this module refuse as PostgreSQL does. Each refusal is a fault, as a failed statement is:
  * an exception that is no `AccountFailure`, raised before the rows change. */
private[auth] object MemoryRows {
  private val Sha256Hex = "[0-9a-f]{64}"
  def refuse(constraint: String): Nothing = throw new IllegalStateException("memory account rows: " + constraint)
  /** PostgreSQL text holds no U+0000: a statement that is given one fails, a read as well as a write. */
  def text(values: String*): Unit = if (values.exists(_.indexOf('\u0000') >= 0)) refuse("text with U+0000")
  /** The tables' check of a digest column: 64 lower-case hexadecimal digits. */
  def hex64(value: String): Unit = if (!value.matches(Sha256Hex)) refuse("not 64 lower-case hexadecimal digits")
}

/** The hand-written in-memory [[AccountRepository]]: the rows of `AccountSql`'s tables (the fingerprints of the declared
  * directory, the browser sessions, the issued tokens), read and written as `PostgresAccounts` reads and writes them.
  * It refuses what the tables refuse: a second session under a stored digest or id, a second token under a stored id
  * or digest, a digest or an identity that is not 64 lower-case hexadecimal digits, and U+0000 in any text it is
  * given. Tests and local experiments only: nothing survives the process.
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
private[auth] final class MemoryAccounts extends AccountRepository {
  import MemoryRows.{hex64, refuse, text}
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
    text(row.id)
    hex64(row.identity)
    userRows = userRows.updated(row.id, row)
  }
  def sessions: Vector[StoredSession] = sessionRows.values.toVector
  def ownerSessions(owner: String): Vector[StoredSession] = { text(owner); sessionRows.values.filter(_.owner == owner).toVector }
  def session(digest: String): Option[StoredSession] = { text(digest); sessionRows.get(digest) }
  def insertSession(row: StoredSession): Unit = {
    text(row.id, row.owner)
    hex64(row.digest)
    hex64(row.passwordIdentity)
    if (sessionRows.contains(row.digest) || sessionRows.values.exists(_.id == row.id)) refuse("a session with this digest or id is stored")
    sessionRows = sessionRows.updated(row.digest, row)
  }
  def deleteSession(digest: String): Unit = { text(digest); sessionRows = sessionRows.removed(digest) }
  def allTokens: Vector[StoredToken] = tokenRows.values.toVector
  def tokenByDigest(digest: String): Option[StoredToken] = { text(digest); tokenRows.values.find(_.digest == digest) }
  def token(id: String): Option[StoredToken] = { text(id); tokenRows.get(id) }
  def tokens(owner: String): Vector[StoredToken] = {
    text(owner)
    tokenRows.values.filter(_.owner == owner).toVector.sortBy(t => (t.revoked, t.createdAt, t.id))
  }
  def insertToken(row: StoredToken): Unit = {
    text(row.id, row.owner, row.name)
    hex64(row.digest)
    if (tokenRows.contains(row.id) || tokenRows.values.exists(_.digest == row.digest)) refuse("a token with this id or digest is stored")
    tokenRows = tokenRows.updated(row.id, row)
  }
  /** A token that is not stored stays absent, as the table's `UPDATE` changes no row. */
  def revokeToken(id: String): Unit = { text(id); tokenRows.get(id).foreach(row => tokenRows = tokenRows.updated(id, row.copy(revoked = true))) }
  def deleteToken(id: String): Unit = { text(id); tokenRows = tokenRows.removed(id) }
}
