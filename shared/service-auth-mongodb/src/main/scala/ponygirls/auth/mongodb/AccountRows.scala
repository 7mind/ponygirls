package ponygirls.auth.mongodb

import com.mongodb.client.model.Filters
import java.time.Instant
import ponygirls.auth.{AccountRepository, RowChecks, StoredSession, StoredToken, StoredUser}
import ponygirls.mongodb.Query

private[mongodb] final class AccountRows(rows: UnitRows) extends AccountRepository {
  import MongoAccounts.{Fingerprints, Sessions, Tokens}
  import AccountDocuments.{Digest, Owner, document}
  import UnitRows.lookup

  // The writer's snapshot is fenced at commit. Pinning needs no other lock in this store.
  def lockDirectory(): Unit = rows.call(())
  def lockOwner(owner: String): Unit = rows.call(lookup(owner))
  def now: Instant = rows.call(rows.view.now)

  def allUsers: Vector[StoredUser] = rows.call(rows.all(Fingerprints, Query.all).map(AccountDocuments.user).sortBy(_.id))
  def user(owner: String): Option[StoredUser] = rows.call {
    lookup(owner)
    rows.get(Fingerprints, owner).map(AccountDocuments.user)
  }
  def putUser(row: StoredUser): Unit = rows.call {
    RowChecks.fingerprint(row)
    lookup(row.id)
    rows.put(Fingerprints, document(row))
  }

  private def matching(field: String, value: String): Query = Query(Filters.eq(field, value))
  private def storedSession(digest: String): Option[StoredSession] = rows.first(Sessions, matching(Digest, digest)).map(AccountDocuments.session)
  def sessions: Vector[StoredSession] = rows.call(rows.all(Sessions, Query.all).map(AccountDocuments.session).sortBy(_.digest))
  def ownerSessions(owner: String): Vector[StoredSession] = rows.call {
    lookup(owner)
    rows.all(Sessions, matching(Owner, owner)).map(AccountDocuments.session).sortBy(_.digest)
  }
  def session(digest: String): Option[StoredSession] = rows.call { lookup(digest); storedSession(digest) }
  def pinSession(digest: String): Option[StoredSession] = session(digest)
  def insertSession(row: StoredSession): Unit = rows.call {
    RowChecks.session(row)
    lookup(row.id, row.owner)
    if (rows.get(Sessions, row.id).nonEmpty || storedSession(row.digest).nonEmpty) RowChecks.refuse("a session with this digest or id is stored")
    rows.insert(Sessions, document(row))
  }
  def deleteSession(digest: String): Boolean = rows.call {
    lookup(digest)
    storedSession(digest).exists(row => rows.delete(Sessions, row.id))
  }

  private def storedToken(id: String): Option[StoredToken] = rows.get(Tokens, id).map(AccountDocuments.token)
  private def byDigest(digest: String): Option[StoredToken] = rows.first(Tokens, matching(Digest, digest)).map(AccountDocuments.token)
  def allTokens: Vector[StoredToken] = rows.call(rows.all(Tokens, Query.all).map(AccountDocuments.token).sortBy(_.id))
  def tokenByDigest(digest: String): Option[StoredToken] = rows.call { lookup(digest); byDigest(digest) }
  def pinToken(digest: String): Option[StoredToken] = tokenByDigest(digest)
  def token(id: String): Option[StoredToken] = rows.call { lookup(id); storedToken(id) }
  def tokens(owner: String): Vector[StoredToken] = rows.call {
    lookup(owner)
    rows.all(Tokens, matching(Owner, owner)).map(AccountDocuments.token).sortBy(row => (row.revoked, row.createdAt, row.id))
  }
  private def validate(row: StoredToken): Unit = {
    RowChecks.token(row)
    lookup(row.id, row.owner, row.name)
    lookup(row.scopes*)
  }
  def insertToken(row: StoredToken): Unit = rows.call {
    validate(row)
    if (rows.get(Tokens, row.id).nonEmpty || byDigest(row.digest).nonEmpty) RowChecks.refuse("a token with this id or digest is stored")
    rows.insert(Tokens, document(row))
  }
  def revokeToken(id: String): Unit = rows.call {
    lookup(id)
    storedToken(id).filterNot(_.revoked).foreach(row => rows.put(Tokens, document(row.copy(revoked = true))))
  }
  def deleteToken(id: String): Unit = rows.call {
    lookup(id)
    if (rows.get(Tokens, id).nonEmpty) { rows.delete(Tokens, id); () }
  }
  def updateToken(id: String, digest: String, name: String, scopes: Vector[String]): Unit = rows.call {
    lookup(id)
    storedToken(id).foreach { row =>
      val next = row.copy(digest = digest, name = name, scopes = scopes, revoked = false)
      validate(next)
      if (next.digest != row.digest && byDigest(next.digest).nonEmpty) RowChecks.refuse("a token with this digest is stored")
      rows.put(Tokens, document(next))
    }
  }
}
