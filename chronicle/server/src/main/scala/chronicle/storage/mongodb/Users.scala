package chronicle.storage.mongodb

import chronicle.OwnerTarget
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored, WriteUnit}
import scala.concurrent.duration.FiniteDuration

/** A user as the store keeps it: a declared user as its start wrote it. `login`, `enabled` and `credential` are what
  * `AccessEpochs` counts a change of. */
private[mongodb] final case class StoredUser(id: String, login: String, enabled: Boolean, admin: Boolean, credential: String) {
  /** Whether going from `known` to this is a change of the user that the security epoch counts. */
  def changes(known: StoredUser): Boolean = login != known.login || enabled != known.enabled || credential != known.credential
  override def toString: String = s"StoredUser($id,$login,$enabled,$admin,redacted)"
}

/** The users of the store, a document each under the user's id: what a start reconciles with its declaration, and
  * what every read asks about its reader. A login is held by one user: the collection's unique index, which a unit
  * never meets, because it reads who holds a login before it writes one. */
private[mongodb] object Users {
  val collection: Collection = Collection("ch_users", Vector(Index("login", Doc("login" -> Doc.int(1)), unique = true)))
  private def document(user: StoredUser): BsonDocument = Doc("_id" -> Doc.text(user.id), "login" -> Doc.text(user.login), "enabled" -> Doc.flag(user.enabled),
    "admin" -> Doc.flag(user.admin), "credential" -> Doc.text(user.credential))
  private def user(document: BsonDocument): StoredUser = {
    val stored = Stored(collection.name, document)
    StoredUser(stored.id, stored.text("login"), stored.flag("enabled"), stored.flag("admin"), stored.text("credential"))
  }
  def get(unit: ReadUnit, id: String): Option[StoredUser] = collection.in(unit).get(id).map(user)
  /** The same under the statement's own time bound (`within`; None: the store's bound of a statement): for a read
    * whose port bounds every statement of it. */
  def get(unit: ReadUnit, id: String, within: Option[FiniteDuration]): Option[StoredUser] =
    collection.in(unit).first(within.fold(Query.id(id))(Query.id(id).within)).map(user)
  /** Every user in the unit's state. A user's document is a few hundred bytes. */
  def all(unit: ReadUnit): Vector[StoredUser] = collection.in(unit).all(Query.all).map(user)
  /** Writes `user` in the place of `known`, the user in the unit's state (None: the store does not know the user):
    * its document, when it differs. Returns whether that is a change the security epoch counts: another login,
    * credential or `enabled` of a user the store knew. A new user is no change of a user. The caller has read that
    * no other user holds the login, and advances the epoch by the changes of its unit ([[Epochs.secure]]). */
  def put(unit: WriteUnit, known: Option[StoredUser], user: StoredUser): Boolean = {
    if (!known.contains(user)) collection.in(unit).put(document(user))
    known.exists(user.changes)
  }
  /** A user enabled or disabled, with the security epoch's advance, in the unit; nothing when the user is as asked or
    * unknown. */
  def enable(unit: WriteUnit, id: String, enabled: Boolean): Unit = get(unit, id).foreach { known =>
    Epochs.secure(unit, if (put(unit, Some(known), known.copy(enabled = enabled))) 1 else 0)
  }
  /** Who may read a source, in one place: the owners whose sessions `reader` may read in the unit's state. A reader
    * reads its own while it is an enabled user, and nobody's otherwise. Sharing (the members of one group read each
    * other's sessions) is the account plane's, which is not built on MongoDB, and would be decided here. */
  def readable(unit: ReadUnit, reader: String): Vector[String] = get(unit, reader).filter(_.enabled).map(_.id).toVector
  /** The same under the statement's own time bound. */
  def readable(unit: ReadUnit, reader: String, within: Option[FiniteDuration]): Vector[String] = get(unit, reader, within).filter(_.enabled).map(_.id).toVector
}

/** The owners' targets, a document each under the owner's id: the profile an owner's sources are indexed under, and
  * the epoch of that choice. A start gives every user without one the preferred profile at epoch 0. */
private[mongodb] object Targets {
  val collection: Collection = Collection("ch_targets", Vector.empty)
  private def target(document: BsonDocument): (String, OwnerTarget) = {
    val stored = Stored(collection.name, document)
    stored.id -> OwnerTarget(stored.text("profile"), stored.long("epoch"))
  }
  def get(unit: ReadUnit, owner: String): Option[OwnerTarget] = collection.in(unit).get(owner).map(target(_)._2)
  /** The same under the statement's own time bound (`within`; None: the store's bound of a statement). */
  def get(unit: ReadUnit, owner: String, within: Option[FiniteDuration]): Option[OwnerTarget] =
    collection.in(unit).first(within.fold(Query.id(owner))(Query.id(owner).within)).map(target(_)._2)
  def all(unit: ReadUnit): Map[String, OwnerTarget] = collection.in(unit).all(Query.all).map(target).toMap
  def put(unit: WriteUnit, owner: String, target: OwnerTarget): Unit =
    collection.in(unit).put(Doc("_id" -> Doc.text(owner), "profile" -> Doc.text(target.profile), "epoch" -> Doc.long(target.epoch)))
}
