package ponygirls.auth.clickhouse

import java.time.Instant
import ponygirls.auth.{AccountFailure, AccountStatus, ImperativeUserRepository, RowChecks, StoredEnrollment, StoredImperativeUser}
import ponygirls.auth.sso.{IdentityKey, StoredIdentity}

/** [[ImperativeUserRepository]] over the rows of one unit of work of the engine ([[UnitRows]]): the imperative users,
  * the pending invitations and resets and the identities of provider sign-in, as `PostgresImperativeUsers` keeps them
  * in the tables of `ImperativeAccountSql`. The imperative core runs over it unchanged.
  *
  * What the tables keep by a constraint is kept here inside the unit, by a read of the unit's state before the write,
  * and holds against every other unit by the engine, as [[AccountRows]] says: in one process by the queue of units
  * that may write, between processes by the commit, which a unit that read the same head as another loses
  * (`conflict-with-writer`; nothing of it exists).
  *  - '''Unique.''' A user by id: `insertUser` refuses a stored id as `username-unavailable` and adopts nothing. An
  *    enrollment by id, by digest and by username: `putEnrollment` replaces the row of its username and refuses, as a
  *    fault, an id or a digest that another username's row holds. An identity by its key: `putIdentity` writes the row
  *    under the key's digest, over the row of that key.
  *  - '''Values.''' The checks of the two tables, by the rules the in-memory rows use ([[RowChecks]]): a user id outside
  *    the username pattern, an e-mail address shorter than 3 or longer than 254 characters, a negative failure
  *    counter, a pending administrator, a digest that is not 64 lower-case hexadecimal digits, U+0000 in a text to
  *    store or to look up. Refused in addition, where PostgreSQL does not: text that UTF-8 cannot encode, and an empty
  *    enrollment id. Of an identity what `RowChecks.identity` refuses, and a display value that UTF-8 cannot encode.
  *  - '''Compare-and-set.''' `updateUser` needs its one stored row, `deleteUser` its one pending row and `removeUser`
  *    its one row that is not pending, read in this unit; without it the unit ends as `unavailable`. The change lands
  *    only if nothing committed since that read.
  *  - '''Exclusion.''' `lockDirectory` has nothing to take: see [[AccountRows]].
  *
  * A call that fails ends the unit ([[UnitRows.call]]): a refusal here aborts, as the port says. Order: users by id and
  * enrollments by creation time and id, ids compared by code unit (a user id is ASCII by its pattern, so the order of
  * the keys' bytes is that order).
  */
private[clickhouse] final class ImperativeRows(rows: UnitRows) extends ImperativeUserRepository {
  import AccountKinds.{Enrollment, Identity, ImperativeUser}
  import RowChecks.{checked, refuse, texts}
  import UnitRows.{lookup, wellFormed}

  private def keyed[A](kind: String, row: A, written: String, read: String): A = if (written == read) row else refuse(s"a row of $kind under another key")
  private def stored(id: String): Option[StoredImperativeUser] = rows.get(ImperativeUser, id).map { body =>
    val row = AccountCodecs.imperativeUser(ImperativeUser, body)
    keyed(ImperativeUser, row, row.id, id)
  }
  /** The text columns of a user's row. */
  private def encodableTexts(row: StoredImperativeUser): Unit =
    wellFormed((Vector(row.id, row.email, row.passwordHash, row.totp.keyId) ++ row.createdBy ++ row.approvedBy)*)
  private def write(row: StoredImperativeUser): Unit = rows.put(ImperativeUser, row.id, AccountCodecs.encode(row))

  /** Holds by construction: see [[AccountRows]]. */
  def lockDirectory(): Unit = rows.call(())
  def users: Vector[StoredImperativeUser] = rows.call(rows.all(ImperativeUser, "").map { (key, body) =>
    val row = AccountCodecs.imperativeUser(ImperativeUser, body)
    keyed(ImperativeUser, row, row.id, key)
  })
  def user(id: String): Option[StoredImperativeUser] = rows.call {
    lookup(id)
    stored(id)
  }
  /** A stored id ends the unit as `username-unavailable`; nothing is ever adopted. */
  def insertUser(row: StoredImperativeUser): Unit = rows.call {
    texts(row)
    encodableTexts(row)
    checked(row)
    if (stored(row.id).nonEmpty) throw AccountFailure("username-unavailable")
    write(row)
  }
  def updateUser(row: StoredImperativeUser): Unit = rows.call {
    texts(row)
    encodableTexts(row)
    if (stored(row.id).isEmpty) throw AccountFailure("unavailable")
    checked(row)
    write(row)
  }
  def deleteUser(id: String): Unit = rows.call {
    lookup(id)
    if (!stored(id).exists(_.status == AccountStatus.Pending)) throw AccountFailure("unavailable")
    rows.delete(ImperativeUser, id)
  }
  override def removeUser(id: String): Unit = rows.call {
    lookup(id)
    if (!stored(id).exists(_.status != AccountStatus.Pending)) throw AccountFailure("unavailable")
    rows.delete(ImperativeUser, id)
  }

  private def allEnrollments: Vector[StoredEnrollment] = rows.all(Enrollment, "").map { (key, body) =>
    val row = AccountCodecs.enrollment(Enrollment, body)
    keyed(Enrollment, row, row.id, key)
  }
  def enrollments: Vector[StoredEnrollment] = rows.call(allEnrollments.sortBy(row => (row.createdAt, row.id)))
  def enrollmentByDigest(digest: String): Option[StoredEnrollment] = rows.call {
    lookup(digest)
    allEnrollments.find(_.digest == digest)
  }
  def putEnrollment(row: StoredEnrollment): Unit = rows.call {
    RowChecks.enrollment(row)
    wellFormed(row.id, row.username, row.createdBy)
    val (replaced, kept) = allEnrollments.partition(_.username == row.username)
    if (kept.exists(other => other.id == row.id || other.digest == row.digest)) refuse("an enrollment of another name has this id or digest")
    replaced.filterNot(_.id == row.id).foreach(old => rows.delete(Enrollment, old.id))
    rows.put(Enrollment, row.id, AccountCodecs.encode(row))
  }
  def deleteEnrollment(id: String): Unit = rows.call {
    lookup(id)
    if (rows.get(Enrollment, id).nonEmpty) rows.delete(Enrollment, id)
  }
  def deleteExpiredEnrollments(now: Instant): Unit = rows.call {
    allEnrollments.filterNot(_.expiresAt.isAfter(now)).foreach(row => rows.delete(Enrollment, row.id))
  }

  private def storedIdentity(key: String, body: String): StoredIdentity = {
    val row = AccountCodecs.identity(Identity, body)
    RowChecks.identity(row.key)
    keyed(Identity, row, row.key.digest, key)
  }
  override def identities: Vector[StoredIdentity] = rows.call(rows.all(Identity, "").map(storedIdentity))
  override def identity(key: IdentityKey): Option[StoredIdentity] = rows.call {
    RowChecks.identity(key)
    rows.get(Identity, key.digest).map(storedIdentity(key.digest, _))
  }
  override def putIdentity(row: StoredIdentity): Unit = rows.call {
    RowChecks.identity(row)
    wellFormed((row.login ++ row.name ++ row.email).toSeq*)
    rows.put(Identity, row.key.digest, AccountCodecs.encode(row))
  }
  override def deleteIdentity(key: IdentityKey): Unit = rows.call {
    RowChecks.identity(key)
    if (rows.get(Identity, key.digest).nonEmpty) rows.delete(Identity, key.digest)
  }
}
