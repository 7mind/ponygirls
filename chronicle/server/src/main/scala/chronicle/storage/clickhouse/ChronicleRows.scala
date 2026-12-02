package chronicle.storage.clickhouse

import chronicle.{IndexProfile, OwnerTarget, StorageFailure, StorageFailureClass}
import io.circe.{Json, JsonObject}
import io.circe.parser.parse
import ponygirls.clickhouse.{Columns, Row}

/** A stored row that this code cannot read is a broken invariant of the store, never a default: a storage failure of
  * the class `Fault`, whose state names the kind. */
private[clickhouse] object Stored {
  def broken(kind: Kind): Nothing = throw StorageFailure(StorageFailureClass.Fault, Some("stored-row"), new IllegalStateException(s"invalid stored ${kind.name} row"))
  def fields(kind: Kind, body: String): JsonObject = parse(body).toOption.flatMap(_.asObject).getOrElse(broken(kind))
  extension (fields: JsonObject) {
    def text(kind: Kind, name: String): String = fields(name).flatMap(_.asString).getOrElse(broken(kind))
    def flag(kind: Kind, name: String): Boolean = fields(name).flatMap(_.asBoolean).getOrElse(broken(kind))
    def whole(kind: Kind, name: String): Long = fields(name).flatMap(_.asNumber).flatMap(_.toLong).getOrElse(broken(kind))
    def json(kind: Kind, name: String): Json = fields(name).getOrElse(broken(kind))
  }
  /** The one component of a key of a kind whose key is one text. */
  def text(kind: Kind, key: String): String = try Keys.textOf(key) catch { case _: IllegalArgumentException => broken(kind) }
}

/** How the rows of one kind are written and read: `row` is the row of a value and `value` the value of a stored row,
  * so that `value(row(a)) == a`. A body is one line of JSON with its fields in a fixed order, so equal values have
  * equal rows and a unit can tell an unchanged row by comparing; the typed columns repeat what a statement of the
  * adapter filters or orders by, and are never read back in place of the body where the body holds the value. */
private[clickhouse] trait RowCodec[A] {
  def kind: Kind
  def row(value: A): Row
  def value(row: Row): A
}

/** The layout's number ([[ChronicleKinds.Layout]]). A body that is no number of this form is a layout this code does
  * not know: it reads as None, and a start refuses the store. */
private[clickhouse] object LayoutRow {
  def row(version: Int): Row = Row(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey, version.toString, Columns.empty.copy(n1 = version.toLong))
  def version(row: Row): Option[Int] = row.body.toIntOption.filter(number => number >= 0 && number.toString == row.body)
}

/** A counter of AccessEpochs ([[ChronicleKinds.Epoch]]): `n1`, from 0; no body. */
private[clickhouse] object EpochRow {
  def row(key: String, value: Long): Row = Row(ChronicleKinds.Epoch.name, key, "", Columns.empty.copy(n1 = value))
  def value(row: Row): Long = if (row.columns.n1 >= 0 && row.body.isEmpty) row.columns.n1 else Stored.broken(ChronicleKinds.Epoch)
}

/** A user as the store keeps it ([[ChronicleKinds.User]]): a declared user as its start wrote it. `login`, `enabled`
  * and `credential` are what AccessEpochs counts a change of. */
private[clickhouse] final case class StoredUser(id: String, login: String, enabled: Boolean, admin: Boolean, credential: String) {
  /** Whether going from `known` to this is a change of the user that the security epoch counts. */
  def changes(known: StoredUser): Boolean = login != known.login || enabled != known.enabled || credential != known.credential
  override def toString: String = s"StoredUser($id,$login,$enabled,$admin,redacted)"
}
private[clickhouse] object UserRow extends RowCodec[StoredUser] {
  import Stored.*
  val kind: Kind = ChronicleKinds.User
  def row(user: StoredUser): Row = Row(kind.name, kind.key(user.id), Json.obj("login" -> Json.fromString(user.login), "enabled" -> Json.fromBoolean(user.enabled),
    "admin" -> Json.fromBoolean(user.admin), "credential" -> Json.fromString(user.credential)).noSpaces, Columns.empty.copy(s1 = user.login))
  def value(row: Row): StoredUser = {
    val body = fields(kind, row.body)
    StoredUser(text(kind, row.key), body.text(kind, "login"), body.flag(kind, "enabled"), body.flag(kind, "admin"), body.text(kind, "credential"))
  }
}

/** Who holds a login ([[ChronicleKinds.Login]]): the body is the key of the user's row. One row for each login a user
  * of the store has, written and deleted with the user's row. */
private[clickhouse] object LoginRow extends RowCodec[(String, String)] {
  val kind: Kind = ChronicleKinds.Login
  /** `value`: the login and the id of the user that holds it. */
  def row(value: (String, String)): Row = Row(kind.name, kind.key(value._1), ChronicleKinds.User.key(value._2), Columns.empty)
  def value(row: Row): (String, String) = Stored.text(kind, row.key) -> Stored.text(kind, row.body)
}

/** An owner's target ([[ChronicleKinds.Target]]). */
private[clickhouse] object TargetRow extends RowCodec[(String, OwnerTarget)] {
  import Stored.*
  val kind: Kind = ChronicleKinds.Target
  def row(value: (String, OwnerTarget)): Row = Row(kind.name, kind.key(value._1),
    Json.obj("profile" -> Json.fromString(value._2.profile), "epoch" -> Json.fromLong(value._2.epoch)).noSpaces, Columns.empty.copy(s1 = value._2.profile, n1 = value._2.epoch))
  def value(row: Row): (String, OwnerTarget) = {
    val body = fields(kind, row.body)
    text(kind, row.key) -> OwnerTarget(body.text(kind, "profile"), body.whole(kind, "epoch"))
  }
}

/** A registered embedding space ([[ChronicleKinds.Space]]): its descriptor as it was registered. A registered space
  * is immutable: `same` is the comparison a registration makes, of the descriptors as JSON values. */
private[clickhouse] object SpaceRow {
  val kind: Kind = ChronicleKinds.Space
  def row(profile: IndexProfile): Row = Row(kind.name, kind.key(profile.embedding.id), profile.embedding.json.noSpaces, Columns.empty)
  def same(row: Row, profile: IndexProfile): Boolean = parse(row.body).getOrElse(Stored.broken(kind)) == profile.embedding.json
}

/** A registered profile ([[ChronicleKinds.Profile]]): its embedding space, its policy and its descriptor. Immutable as
  * a space is. */
private[clickhouse] object ProfileRow {
  import Stored.*
  val kind: Kind = ChronicleKinds.Profile
  def row(profile: IndexProfile): Row = Row(kind.name, kind.key(profile.profile), Json.obj("space" -> Json.fromString(profile.embedding.id),
    "policy" -> Json.fromString(profile.policy.toString), "descriptor" -> profile.descriptor).noSpaces, Columns.empty)
  def same(row: Row, profile: IndexProfile): Boolean = {
    val body = fields(kind, row.body)
    body.text(kind, "space") == profile.embedding.id && body.text(kind, "policy") == profile.policy.toString && body.json(kind, "descriptor") == profile.descriptor
  }
}
