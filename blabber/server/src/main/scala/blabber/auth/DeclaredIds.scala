package blabber.auth

import blabber.domain.ConfigFault
import cats.effect.IO
import izumi.functional.bio.{Error2, F}
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.DeclaredInstallation
import ponygirls.runtime.CheckedIO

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
    * participant, a message it posted or caused, a recipient, a handle of it among the outlooks of a post. Chat data
    * is attributed by account id, so such an id names a principal. True at least while such a row exists; a store may
    * go on answering true once retention has deleted the last of them (`blabber.storage.BlabberStorage.accounts`). */
  def ownsChatData(id: String): Boolean
}

type DirectoryInstallation = ((DeclaredIdRecords, BlabberAuth) => Unit) => DeclaredInstallation[BlabberAuth]

/** A single installation transaction. Its result is the ids the successful transaction actually reinstated. */
private[auth] trait DeclaredUnit[F[+_, +_]] {
  def install(auth: BlabberAuth, check: (DeclaredIdRecords, BlabberAuth) => Vector[String]): F[InstallationFailure, Vector[String]]
}

/** The binding of a declared id to one principal for the life of the instance (design 4.3), over the record of
  * declared ids ([[DeclaredIdRecords]]): installing a configuration (at start and at every reload) is refused when it
  * declares an id that the record holds as removed, or an id new to the record that already owns chat data, unless
  * `auth.reinstatedIds` lists it, the operator's statement that the same principal returns. An id that leaves the
  * configuration is recorded as removed. The rule runs in the unit of work of the storage's installation
  * (`blabber.storage.BlabberStorage.declared`), after the shared check against imperative accounts and before the
  * reconciliation: a refused installation writes nothing. */
private[auth] trait DeclaredIds[F[+_, +_]] {
  def install(auth: BlabberAuth): F[InstallationFailure, Unit]
}
private[auth] object DeclaredIds {
  final class Impl[F[+_, +_]: Error2](unit: DeclaredUnit[F], notice: String => F[Nothing, Unit]) extends DeclaredIds[F] {
    def install(auth: BlabberAuth): F[InstallationFailure, Unit] = unit.install(auth, check).flatMap { reinstated =>
      F.traverse_(reinstated)(id => notice(s"accounts: declared id $id reinstated (auth.reinstatedIds)"))
    }
  }

  /** The rule, in the installing unit, with the configuration being installed: refuses by a configuration fault, and
    * otherwise records what the configuration declares and answers the ids it reinstated. */
  private def check(records: DeclaredIdRecords, s: BlabberAuth): Vector[String] = {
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
}

/** Adapt BlabberStorage.declared's Unit callback. Capture a result per execution (including concurrent reloads),
  * expose it only after the unit commits, and never catch a refusal inside the unit. */
private[auth] final class StorageInstallation(declared: DirectoryInstallation) extends DeclaredUnit[CheckedIO] {
  def install(auth: BlabberAuth, check: (DeclaredIdRecords, BlabberAuth) => Vector[String]): CheckedIO[InstallationFailure, Vector[String]] =
    AccountLayer.checked(IO.defer {
      val reinstated = new AtomicReference(Vector.empty[String])
      declared((records, installing) => reinstated.set(check(records, installing))) match {
        case DeclaredInstallation.Own(install) => install(auth).map(_ => reinstated.get)
        case DeclaredInstallation.Reconciled => IO.raiseError(new IllegalStateException("a storage's installation with the rule on declared ids is its own"))
      }
    })
}
