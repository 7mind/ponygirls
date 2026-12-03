package blabber.auth

import blabber.domain.ConfigFault
import cats.effect.IO
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.DeclaredInstallation

/** The record of declared ids in the unit of work of one installation of the declared directory: what the rule
  * ([[DeclaredIds]]) asks of the storage that installs. Every call is of that unit: what it reads is one state with
  * what the installation reads of the directory, and what it writes takes effect with the installation or not at all.
  * A storage refuses a second record of an id ([[install]]); an id it does not hold is reinstated or removed in vain. */
trait DeclaredIdRecords {
  /** Every id ever installed, with whether it is recorded as removed, this unit's own writes included. Of two
    * installations one reads here what the other left, or one of them fails with the store's
    * `conflict-with-writer`. */
  def recorded: Map[String, Boolean]
  /** Records an id new to the record: installed, not removed. */
  def install(id: String): Unit
  /** Records that a removed id returns. */
  def reinstate(id: String): Unit
  /** Records that an id left the configuration. */
  def remove(id: String): Unit
  /** Whether chat data names the account id (design 4.7), as this unit reads it: a room it created or archived, a
    * participant, a message it posted or caused, a recipient. Chat data is attributed by account id, so such an id
    * names a principal. True at least while such a row exists; a store may go on answering true once retention has
    * deleted the last of them (`blabber.storage.BlabberStorage.accounts`). */
  def ownsChatData(id: String): Boolean
}

/** The binding of a declared id to one principal for the life of the instance (design 4.3), over the record of
  * declared ids ([[DeclaredIdRecords]]): installing a configuration (at start and at every reload) is refused when it
  * declares an id that the record holds as removed, or an id new to the record that already owns chat data, unless
  * `auth.reinstatedIds` lists it, the operator's statement that the same principal returns. An id that leaves the
  * configuration is recorded as removed. The rule runs in the unit of work of the storage's installation
  * (`blabber.storage.BlabberStorage.declared`), after the shared check against imperative accounts and before the
  * reconciliation: a refused installation writes nothing. `log` receives one line per reinstatement that took effect,
  * after the installation's unit ended. */
final class DeclaredIds(log: String => IO[Unit]) {
  /** The rule, in the installing unit, with the configuration being installed: refuses by a configuration fault, and
    * otherwise records what the configuration declares and answers the ids it reinstated. */
  def check(records: DeclaredIdRecords, s: BlabberAuth): Vector[String] = {
    val recorded = records.recorded
    val declared = s.users.map(_.id)
    // An id the record knows as removed, or a new one that already owns chat data, is a principal coming back.
    val returning = declared.filter(id => recorded.get(id).fold(records.ownsChatData(id))(removed => removed))
    val refused = returning.filterNot(s.reinstated).sorted
    if (refused.nonEmpty)
      throw ConfigFault("invalid configuration: auth.users (declared ids that were removed or own chat data return only through auth.reinstatedIds: " +
        refused.mkString(",") + ")")
    declared.foreach { id =>
      recorded.get(id) match {
        case None => records.install(id)
        case Some(true) => records.reinstate(id)
        case Some(false) => ()
      }
    }
    recorded.collect { case (id, false) if !declared.contains(id) => id }.foreach(records.remove)
    returning
  }

  /** The installation Blabber passes to the shared service: the storage's installation with [[check]] in its unit
    * (`checked`: `BlabberStorage.declared`), then the log of what that installation reinstated. Each installation
    * keeps what it reinstated to itself: two at once log their own. */
  def installation(checked: ((DeclaredIdRecords, BlabberAuth) => Unit) => DeclaredInstallation[BlabberAuth]): DeclaredInstallation[BlabberAuth] =
    DeclaredInstallation.Own(s => IO.defer {
      val reinstated = new AtomicReference(Vector.empty[String])
      checked((records, installing) => reinstated.set(check(records, installing))) match {
        case DeclaredInstallation.Own(install) =>
          install(s) *> IO(reinstated.get).flatMap(_.traverse_(id => log(s"accounts: declared id $id reinstated (auth.reinstatedIds)")))
        case DeclaredInstallation.Reconciled => IO.raiseError(new IllegalStateException("a storage's installation with the rule on declared ids is its own"))
      }
    })
}
