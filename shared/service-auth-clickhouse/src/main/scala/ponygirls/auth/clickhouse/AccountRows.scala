package ponygirls.auth.clickhouse

import java.time.Instant
import ponygirls.auth.{AccountRepository, RowChecks, StoredSession, StoredToken, StoredUser}

/** [[AccountRepository]] over the rows of one unit of work of the engine ([[UnitRows]]): the fingerprints of the
  * declared directory, the browser sessions and the issued tokens, as `PostgresAccounts` keeps them in the tables of
  * `AccountSql`. The module's own logic (`Accounts`) runs over it unchanged.
  *
  * What the tables keep by a constraint is kept here inside the unit, by a read of the unit's state before the write,
  * and holds against every other unit by the engine: in one process units that may write run one at a time, each on
  * the state the one before it left; a unit of another process that read the same head loses its commit
  * (`conflict-with-writer`) and nothing of it exists. So, for each rule:
  *  - '''Unique.''' A session by digest and by id, a token by digest and by id: `insertSession` and `insertToken`
  *    read both keys and refuse a second row as a fault. A fingerprint is one row for each id (`putUser` replaces it).
  *  - '''Values.''' What the tables' checks and types refuse is refused by the same rules as the in-memory rows
  *    ([[RowChecks]]): a digest, a password identity or a fingerprint that is not 64 lower-case hexadecimal digits,
  *    U+0000 in a text to store or to look up, a scope among them. Refused in addition, where PostgreSQL does not:
  *    text that UTF-8 cannot encode (it reaches PostgreSQL as `?`), a scope among them, and an empty id of a
  *    fingerprint, a session or a token (a key is not empty).
  *  - '''The clock.''' `now`, by which the end of a session is judged, is the unit's stamp: the server's clock at the
  *    unit's opening read, one instant for the whole unit. A unit lasts at most the engine's bound (60 s in
  *    production), so a session is judged live for at most so long after its end, by a unit that opened before it.
  *  - '''A session or a token and its owner.''' The tables have no foreign key and neither have these rows: that a
  *    session is created only for a user of standing is `Accounts`' rule, decided on reads of this unit's state. What
  *    this store adds is that the owner's entry of a session or token (`account.session-owner`, `account.token-owner`)
  *    is written and removed with the row, in the same unit, so that an owner's sessions and tokens are all found.
  *  - '''Changes of a stored row''' (`revokeToken`, the deletes) are decided on the row as the unit reads it and land
  *    only if nothing committed since: the engine's compare-and-set.
  *  - '''Exclusion.''' `lockDirectory` and `lockOwner` have nothing to take and nothing to read: the unit already
  *    reads one state, whatever it read before the call, and its writes land only on that state. In one process no
  *    other unit that may write runs beside it; between processes nothing waits, and of two units one fails
  *    `conflict-with-writer`, whatever rows the two touched. A unit that changes nothing commits nothing: what it
  *    answers is of its state, as an answer given under a lock is of the state when the lock was held.
  *
  * A call that fails ends the unit ([[UnitRows.call]]). Order: `tokens` by revoked, creation time and id, ids compared
  * by code unit as the in-memory rows compare them; the other set reads in the order of their keys' bytes.
  */
private[clickhouse] final class AccountRows(rows: UnitRows) extends AccountRepository {
  import AccountKinds.*
  import RowChecks.refuse
  import UnitRows.{lookup, ownerKey, wellFormed}

  private def under(owner: String, rest: String): String = ownerKey(owner) + "/" + rest
  /** A row is read back under the key it was written under. */
  private def keyed[A](kind: String, row: A, written: String, read: String): A = if (written == read) row else refuse(s"a row of $kind under another key")

  /** Holds by construction: see the class. */
  def lockDirectory(): Unit = rows.call(())
  /** Holds by construction: see the class. The id is refused as a lookup of it would be. */
  def lockOwner(owner: String): Unit = rows.call(lookup(owner))
  def now: Instant = rows.call(Instant.ofEpochMilli(rows.stamp))

  def allUsers: Vector[StoredUser] = rows.call(rows.all(User, "").map { (key, body) =>
    val row = AccountCodecs.user(User, body)
    keyed(User, row, row.id, key)
  })
  def user(owner: String): Option[StoredUser] = rows.call {
    lookup(owner)
    rows.get(User, owner).map { body =>
      val row = AccountCodecs.user(User, body)
      keyed(User, row, row.id, owner)
    }
  }
  def putUser(row: StoredUser): Unit = rows.call {
    RowChecks.fingerprint(row)
    wellFormed(row.id)
    rows.put(User, row.id, AccountCodecs.encode(row))
  }

  private def readSession(kind: String, body: String): StoredSession = AccountCodecs.session(kind, body)
  def sessions: Vector[StoredSession] = rows.call(rows.all(Session, "").map { (key, body) =>
    val row = readSession(Session, body)
    keyed(Session, row, row.digest, key)
  })
  def ownerSessions(owner: String): Vector[StoredSession] = rows.call {
    lookup(owner)
    rows.all(SessionOwner, under(owner, "")).map { (key, body) =>
      val row = readSession(SessionOwner, body)
      keyed(SessionOwner, row, under(row.owner, row.digest), key)
    }
  }
  private def storedSession(digest: String): Option[StoredSession] = rows.get(Session, digest).map { body =>
    val row = readSession(Session, body)
    keyed(Session, row, row.digest, digest)
  }
  def session(digest: String): Option[StoredSession] = rows.call {
    lookup(digest)
    storedSession(digest)
  }
  /** Holds by construction, as `lockOwner` does: nothing to take. The unit reads the row at its one state, and a
    * unit that writes lands only on that state: of two units that pin or end one session, the one that commits
    * second is refused (`conflict-with-writer`). */
  def pinSession(digest: String): Option[StoredSession] = session(digest)
  def insertSession(row: StoredSession): Unit = rows.call {
    RowChecks.session(row)
    wellFormed(row.id, row.owner)
    if (rows.get(Session, row.digest).nonEmpty || rows.get(SessionId, row.id).nonEmpty) refuse("a session with this digest or id is stored")
    val body = AccountCodecs.encode(row)
    rows.put(Session, row.digest, body)
    rows.put(SessionId, row.id, row.digest)
    rows.put(SessionOwner, under(row.owner, row.digest), body)
  }
  /** Whether the unit's state holds the session, which is then removed with its three rows. The unit's own reading
    * is the truth here: its writes land only on the state it read, so a unit that removes a session which another
    * unit removed first loses its commit (`conflict-with-writer`) and nothing of it exists, what it told a service
    * through the unit's view included; a unit that begins after that removal reads no row and answers false. */
  def deleteSession(digest: String): Boolean = rows.call {
    lookup(digest)
    val stored = storedSession(digest)
    stored.foreach { row =>
      rows.delete(Session, row.digest)
      rows.delete(SessionId, row.id)
      rows.delete(SessionOwner, under(row.owner, row.digest))
    }
    stored.nonEmpty
  }

  private def readToken(kind: String, body: String): StoredToken = AccountCodecs.token(kind, body)
  private def ordered(tokens: Vector[StoredToken]): Vector[StoredToken] = tokens.sortBy(row => (row.revoked, row.createdAt, row.id))
  private def storedToken(digest: String): Option[StoredToken] = rows.get(Token, digest).map { body =>
    val row = readToken(Token, body)
    keyed(Token, row, row.digest, digest)
  }
  private def tokenOf(id: String): Option[StoredToken] = rows.get(TokenId, id).map { digest =>
    val row = storedToken(digest).getOrElse(refuse(s"a row of $TokenId without its token"))
    keyed(TokenId, row, row.id, id)
  }
  /** The token's three rows, written together. */
  private def store(row: StoredToken): Unit = {
    val body = AccountCodecs.encode(row)
    rows.put(Token, row.digest, body)
    rows.put(TokenId, row.id, row.digest)
    rows.put(TokenOwner, under(row.owner, row.id), body)
  }
  def allTokens: Vector[StoredToken] = rows.call(rows.all(Token, "").map { (key, body) =>
    val row = readToken(Token, body)
    keyed(Token, row, row.digest, key)
  })
  def tokenByDigest(digest: String): Option[StoredToken] = rows.call {
    lookup(digest)
    storedToken(digest)
  }
  /** Holds by construction, as `pinSession` does. */
  def pinToken(digest: String): Option[StoredToken] = tokenByDigest(digest)
  def token(id: String): Option[StoredToken] = rows.call {
    lookup(id)
    tokenOf(id)
  }
  def tokens(owner: String): Vector[StoredToken] = rows.call {
    lookup(owner)
    ordered(rows.all(TokenOwner, under(owner, "")).map { (key, body) =>
      val row = readToken(TokenOwner, body)
      keyed(TokenOwner, row, under(row.owner, row.id), key)
    })
  }
  def insertToken(row: StoredToken): Unit = rows.call {
    RowChecks.token(row)
    wellFormed(row.id, row.owner, row.name)
    wellFormed(row.scopes*)
    if (rows.get(TokenId, row.id).nonEmpty || rows.get(Token, row.digest).nonEmpty) refuse("a token with this id or digest is stored")
    store(row)
  }
  /** A token that is not stored stays absent, and one that is revoked is not written again. */
  def revokeToken(id: String): Unit = rows.call {
    lookup(id)
    tokenOf(id).filterNot(_.revoked).foreach(row => store(row.copy(revoked = true)))
  }
  def deleteToken(id: String): Unit = rows.call {
    lookup(id)
    tokenOf(id).foreach { row =>
      rows.delete(Token, row.digest)
      rows.delete(TokenId, row.id)
      rows.delete(TokenOwner, under(row.owner, row.id))
    }
  }
  /** A token that is not stored stays absent. The stored row is written again with the digest, the name and the
    * scopes given and as not revoked; its owner, its creation time and whether configuration manages it are taken
    * from the stored row. A new digest moves the row of `account.token`: the old key is removed, and a digest that
    * another token holds is refused as a fault. */
  def updateToken(id: String, digest: String, name: String, scopes: Vector[String]): Unit = rows.call {
    lookup(id)
    tokenOf(id).foreach { row =>
      val next = row.copy(digest = digest, name = name, scopes = scopes, revoked = false)
      RowChecks.token(next)
      wellFormed(next.name)
      wellFormed(next.scopes*)
      if (next.digest != row.digest) {
        if (rows.get(Token, next.digest).nonEmpty) refuse("a token with this digest is stored")
        rows.delete(Token, row.digest)
      }
      store(next)
    }
  }
}
