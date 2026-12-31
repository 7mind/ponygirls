package ponygirls.auth.mongodb

import com.mongodb.client.model.Filters
import java.time.Instant
import ponygirls.auth.{AccountFailure, AccountStatus, ImperativeUserRepository, RowChecks, StoredEnrollment, StoredImperativeUser}
import ponygirls.auth.sso.{IdentityKey, StoredIdentity}
import ponygirls.mongodb.{Doc, Query}

private[mongodb] final class ImperativeRows(rows: UnitRows) extends ImperativeUserRepository {
  import MongoAccounts.{Enrollments, Identities, ImperativeUsers}
  import AccountDocuments.{Digest, ExpiresAt, Username, document}
  import UnitRows.lookup

  private def stored(id: String): Option[StoredImperativeUser] = rows.get(ImperativeUsers, id).map(AccountDocuments.imperativeUser)
  private def validate(row: StoredImperativeUser): Unit = {
    lookup((Vector(row.id, row.email, row.passwordHash, row.totp.keyId) ++ row.createdBy ++ row.approvedBy)*)
    RowChecks.checked(row)
  }

  def lockDirectory(): Unit = rows.call(())
  def users: Vector[StoredImperativeUser] = rows.call(rows.all(ImperativeUsers, Query.all).map(AccountDocuments.imperativeUser).sortBy(_.id))
  def user(id: String): Option[StoredImperativeUser] = rows.call { lookup(id); stored(id) }
  def insertUser(row: StoredImperativeUser): Unit = rows.call {
    validate(row)
    if (rows.get(ImperativeUsers, row.id).nonEmpty) throw AccountFailure("username-unavailable")
    rows.insert(ImperativeUsers, document(row))
  }
  def updateUser(row: StoredImperativeUser): Unit = rows.call {
    validate(row)
    if (rows.get(ImperativeUsers, row.id).isEmpty) throw AccountFailure("unavailable")
    rows.put(ImperativeUsers, document(row))
  }
  def deleteUser(id: String): Unit = rows.call {
    lookup(id)
    if (!stored(id).exists(_.status == AccountStatus.Pending)) throw AccountFailure("unavailable")
    rows.delete(ImperativeUsers, id)
    ()
  }
  override def removeUser(id: String): Unit = rows.call {
    lookup(id)
    if (!stored(id).exists(_.status != AccountStatus.Pending)) throw AccountFailure("unavailable")
    rows.delete(ImperativeUsers, id)
    ()
  }

  private def matching(field: String, value: String): Option[StoredEnrollment] =
    rows.first(Enrollments, Query(Filters.eq(field, value))).map(AccountDocuments.enrollment)
  def enrollments: Vector[StoredEnrollment] = rows.call(rows.all(Enrollments, Query.all).map(AccountDocuments.enrollment).sortBy(row => (row.createdAt, row.id)))
  def enrollmentByDigest(digest: String): Option[StoredEnrollment] = rows.call { lookup(digest); matching(Digest, digest) }
  def putEnrollment(row: StoredEnrollment): Unit = rows.call {
    RowChecks.enrollment(row)
    lookup(row.id, row.username, row.createdBy)
    val byId = rows.get(Enrollments, row.id).map(AccountDocuments.enrollment)
    if ((byId ++ matching(Digest, row.digest)).exists(_.username != row.username)) RowChecks.refuse("an enrollment of another name has this id or digest")
    matching(Username, row.username).filterNot(_.id == row.id).foreach(old => rows.delete(Enrollments, old.id))
    rows.put(Enrollments, document(row))
  }
  def deleteEnrollment(id: String): Unit = rows.call {
    lookup(id)
    if (rows.get(Enrollments, id).nonEmpty) { rows.delete(Enrollments, id); () }
  }
  def deleteExpiredEnrollments(now: Instant): Unit = rows.call {
    rows.all(Enrollments, Query(Filters.lte(ExpiresAt, Doc.instant(now)))).foreach(row => rows.delete(Enrollments, row.id))
  }

  override def identities: Vector[StoredIdentity] = rows.call(rows.all(Identities, Query.all).map(AccountDocuments.identity).sortBy(_.key.digest))
  override def identity(key: IdentityKey): Option[StoredIdentity] = rows.call {
    RowChecks.identity(key)
    rows.get(Identities, key.digest).map(AccountDocuments.identity)
  }
  override def putIdentity(row: StoredIdentity): Unit = rows.call {
    RowChecks.identity(row)
    lookup((row.login ++ row.name ++ row.email).toSeq*)
    rows.put(Identities, document(row))
  }
  override def deleteIdentity(key: IdentityKey): Unit = rows.call {
    RowChecks.identity(key)
    if (rows.get(Identities, key.digest).nonEmpty) { rows.delete(Identities, key.digest); () }
  }
}
