package blabber.auth

import blabber.domain.ConfigFault
import cats.effect.IO
import cats.syntax.all.*
import java.sql.Connection
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.{DeclaredInstallation, IdentityHistory, SharedAccountStorage}
import scala.util.Using

/** Whether an account id appears in chat data (design 4.7): a room it created or archived, a participant, a message it
  * posted or caused, a recipient. Chat data is attributed by account id, so such an id names a principal. */
object ChatData {
  private val Columns = Vector("rooms" -> "created_by", "rooms" -> "archived_by", "participants" -> "owner", "messages" -> "sender_owner",
    "message_recipients" -> "owner")
  private val Owns = Columns.map((table, column) => s"EXISTS(SELECT 1 FROM $table WHERE $column=?)").mkString("SELECT ", " OR ", "")
  def owns(c: Connection, id: String): Boolean = Using.resource(c.prepareStatement(Owns)) { statement =>
    Columns.indices.foreach(index => statement.setString(index + 1, id))
    Using.resource(statement.executeQuery())(result => result.next() && result.getBoolean(1))
  }
}

/** The names the shared module keeps from a new imperative account (signup, enrollment): the fingerprint rows, live or
  * tombstoned, and every account id in chat data. */
final class ChatIdentityHistory(c: Connection, fingerprints: IdentityHistory) extends IdentityHistory {
  def retained(username: String): Boolean = fingerprints.retained(username) || ChatData.owns(c, username)
}

/** The binding of a declared id to one principal for the life of the instance (design 4.3), over the table
  * `declared_ids`: installing a configuration (at start and at every reload) is refused when it declares an id whose row
  * says it was removed, or an id new to the table that already owns chat data, unless `auth.reinstatedIds` lists it, the
  * operator's statement that the same principal returns. An id that leaves the configuration is recorded as removed. The
  * check runs in the shared installation's transaction, under its directory lock, before the reconciliation: a refused
  * installation writes nothing. `log` receives one line per reinstatement that took effect, after the installation
  * committed. */
final class DeclaredIds(log: String => IO[Unit]) {
  /** The reinstatements of the installation running now; installations run one after another (the start, then the
    * reload loop). */
  private val reinstating = new AtomicReference(Vector.empty[String])

  private def rows(c: Connection): Map[String, Boolean] = Using.resource(c.prepareStatement("SELECT id, removed_at IS NOT NULL FROM declared_ids FOR UPDATE")) { s =>
    Using.resource(s.executeQuery())(r => Iterator.continually(r).takeWhile(_.next()).map(row => row.getString(1) -> row.getBoolean(2)).toMap)
  }
  private def update(c: Connection, sql: String, id: String): Unit = Using.resource(c.prepareStatement(sql)) { s => s.setString(1, id); s.executeUpdate(); () }

  /** The rule, on the installing connection with the configuration being installed. */
  def check(c: Connection, s: BlabberAuth): Unit = {
    val recorded = rows(c)
    val declared = s.users.map(_.id)
    // An id the table knows as removed, or a new one that already owns chat data, is a principal coming back.
    val returning = declared.filter(id => recorded.get(id).fold(ChatData.owns(c, id))(removed => removed))
    val refused = returning.filterNot(s.reinstated).sorted
    if (refused.nonEmpty)
      throw ConfigFault("invalid configuration: auth.users (declared ids that were removed or own chat data return only through auth.reinstatedIds: " +
        refused.mkString(",") + ")")
    declared.foreach { id =>
      recorded.get(id) match {
        case None => update(c, "INSERT INTO declared_ids(id, first_installed_at) VALUES (?, now())", id)
        case Some(true) => update(c, "UPDATE declared_ids SET removed_at = NULL WHERE id = ?", id)
        case Some(false) => ()
      }
    }
    recorded.collect { case (id, false) if !declared.contains(id) => id }.foreach(update(c, "UPDATE declared_ids SET removed_at = now() WHERE id = ?", _))
    reinstating.set(returning)
  }

  /** The installation Blabber passes to the shared service: `storage.checked` with [[check]], then the log of what it
    * reinstated. */
  def installation(storage: SharedAccountStorage): DeclaredInstallation[BlabberAuth] = storage.checked[BlabberAuth](check) match {
    case DeclaredInstallation.Own(install) => DeclaredInstallation.Own(s =>
      IO(reinstating.set(Vector.empty)) *> install(s) *> IO(reinstating.getAndSet(Vector.empty)).flatMap(_.traverse_(id =>
        log(s"accounts: declared id $id reinstated (auth.reinstatedIds)"))))
    case DeclaredInstallation.Reconciled => throw new IllegalStateException("SharedAccountStorage.checked is an own installation")
  }
}
