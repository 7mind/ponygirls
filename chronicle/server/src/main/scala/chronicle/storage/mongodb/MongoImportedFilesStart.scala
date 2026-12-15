package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.monadError.*
import chronicle.{DomainError, EmbeddingResolution, IndexProfileCatalog}
import chronicle.storage.files.{ByteFailure, DiskImmutableBytes, RootBinding}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Bounds, Placement}
import ponygirls.mongodb.{MongoEndpoint, MongoFailure, MongoLimits}
import scala.util.control.NonFatal

/** The dark entrance that STARTS a completed import whose upload bytes lie in a DIRECTORY, the one the transfer inherited
  * (its authority changed, not its content). It is [[MongoImportedStoreStart]] for the Files placement, over the directory's
  * own bytes; nothing registers it and no selector names it. It takes the operator's independently selected [[RootBinding]]
  * as a REQUIRED argument, never read from the database, the marker or the header.
  *
  * '''Order.''' (1) [[observe]]: ONE database-only observation, read-only, on a client that is closed before anything else
  * happens; the directory is not touched. It proves the completion (control, anchor, journal, heads, registry, rules, receipt)
  * and compares the selection with the reservation's root and with the stored binding row, and refuses a mixed native payload.
  * The caller resolves the embedding identity on its adoption. (2) [[serve]]: the directory's shared SERVICE LEASE is taken
  * first ([[MongoSuccessorRoot]]: the identity of the endpoint equals the reservation's target, the anchor, Complete, the stored
  * binding equal to the header and to the selection, then the marker, the device and inode and the hand-off stamp of exactly this
  * retirement, at the open and again under the lock, the whole database observation made a second time). (3) Under that lease,
  * the checked start reads the probed occurrence again, compares the header with the trusted bindings and judges the standings
  * through the default importer's own non-provisioning reader, and reads the occurrence once more on the store that will serve.
  * (4) At the FIRST SERVING (ruling K), still under the lease and after every proof has passed, search is installed as the Store route's
  * first serving installs it ([[MongoSelectedImported]]): the occurrence is read again, the collections the importer left absent are made
  * with their declared indexes, the occurrence is read again, and the joined start's own unit commits the rules, the registry's remainder,
  * the owner targets and the installation receipt, which binds the whole selected root. Both readings must equal the probed one, or
  * nothing is lent. Every placement decision of that start is made by the scoped successor check ([[MongoSuccessorSearchPlacement]])
  * derived from this very acquisition; the ordinary check is not weakened and is not asked. A collection of the catalogue or of the
  * transfer's extent rows that exists and is not as the release declares it (a declared index missing included) is refused before any
  * write, as ever: the installation is not a repair. The one exception is the bare, empty shell of a first serving that was killed between
  * the creation of a collection it makes and that collection's indexes (on a store that holds no receipt; [[MongoImportedStoreEvidence]]):
  * it is the very collection the serving gives its indexes. An installation that stopped part way is continued by the next serving, on the
  * same leased directory only: what it made stays, and the receipt, written last, in the unit that commits the rest, says it is whole.
  * A handle that holds the receipt is served with the queue's repair only. (5) The ports are bound to the leased bytes, and are served
  * for as long as the lease is held: the lease is released after the ports' store.
  *
  * '''What it never does.''' The probe, the lease and the checked start write nothing. It adopts nothing, writes no journal or control
  * document, reserves or adopts no root, erases and moves nothing in the directory and starts no upkeep (the handle exposes
  * `storage.maintenance`; nothing here hands it to a scheduler). The serving's writes are the installation of the first serving and the
  * queue repair that every serving of an ordinary archive makes ([[MongoSelectedImported.repair]], job rows only). The strict search commands do not
  * run here: they walk the directory under the strict acquisition ([[MongoImportedFilesStrict]]), and an import that no serving has installed
  * answers `migration-required`. The collection control is answered as on every launch without a stopped-store authority provider. */
private[mongodb] object MongoImportedFilesStart {
  import MongoImportedStoreStart.{Probe, Reader, Reason, Refused}

  /** The one database-only observation of a Files import over `pin`. */
  def observe(endpoint: MongoEndpoint, runtime: MongoLimits, pin: RootBinding): IO[Probe] =
    MongoImportedStoreStart.probeOn(endpoint, runtime, Placement.Files(pin)).adaptError { case NonFatal(error) => MongoSelectedFailures.started(error) }

  /** What refusing the directory's lease is: typed by what was found, never by a text. */
  private val lease: PartialFunction[Throwable, Throwable] = {
    case failure: TransferFailure if failure.code != Refusal.Interrupted => Refused(failure.code match {
      case Refusal.RootAuthority => Reason.Root
      case Refusal.TargetChanged => Reason.Moved
      case Refusal.Disabled | Refusal.NotReady => Reason.Standing
      case _ => Reason.Evidence
    }, failure.code.toString)
    case _: ByteFailure.Busy => Refused(Reason.Busy, "the directory's service lock is held")
    case _: ByteFailure.Binding => Refused(Reason.Root, "the directory is not the transferred one")
  }

  private def stored(error: Throwable): Boolean = error match {
    case failure: MongoFailure => failure.kind == MongoFailure.Kind.StoredRow
    case other => other.getCause != null && stored(other.getCause)
  }

  /** What a failure of an EVIDENCE read answers in the window between the loan and the installation (the occurrence read again, and the unit's
    * own decision of the placement and of the receipt): the checked start's own code for what was found, as at the probe. A write of the
    * installation, an unknown commit, a cancellation and an unavailable store are no verdict and pass unchanged. */
  private val window: PartialFunction[Throwable, Throwable] = {
    case error @ (_: TransferFailure | _: IllegalArgumentException | _: NoSuchElementException) => MongoImportedStoreStart.translate.applyOrElse(error, _ => error)
    case error: DomainError if error.code == "file-placement" => MongoImportedStoreStart.translate(error)
    case error if stored(error) => Refused(Reason.Evidence, "a stored row")
  }

  /** The serving handle of a checked acquisition: the one that is judged as the successor of this import, installed, or installed now.
    *
    * The first serving (ruling K: at serving, never at inspection), under the lease and after every proof of the checked start has
    * passed, is the joined start's own activation ([[MongoSelectedImported]]'s, for the in-database route): the occurrence is read again,
    * the absent collections of the catalogue are made, the occurrence is read again, and the joined rules, the registry's remainder and
    * the installation receipt commit in the lifecycle's own unit, each placement decision of which is made by the SCOPED successor check
    * ([[MongoSuccessorSearchPlacement]]) derived from this acquisition. A handle that holds the receipt already is lent with the queue's
    * repair only, as an ordinary archive's start makes it on every launch. */
  private def installed(settings: MongoSearchReady.Settings, probed: Probe, ready: MongoImportedStoreStart.Ready, pin: RootBinding,
      report: String => Unit): MongoSearchStartup = {
    val serving = ready.startup.successorOf(MongoSuccessorSearchPlacement.derive(probed, ready, pin))
    ready.installed match {
      case Some(_) => MongoSelectedImported.repair(serving, report)
      case None =>
        val wanted = MongoImportedStoreEvidence.Wanted(IndexProfileCatalog.current(settings.config), ready.resolved)
        def reconfirm(): Unit = {
          val again = MongoImportedStoreEvidence.read(serving.held, settings.endpoint, Some(wanted), Placement.Files(pin))
          val state = again.serving.get
          if (again.completion != probed.occurrence.facts || state.installed != ready.installed ||
              state.rules.collect { case (namespace, false) => namespace } != ready.unbound)
            throw Refused(Reason.Moved, "the completed import changed before its installation")
        }
        try serving.activate(ready.resolved, () => reconfirm(), report) catch { case error if window.isDefinedAt(error) => throw window(error) }
        ()
    }
    serving
  }

  /** The start of `probed` under the directory's lease, until the resource is released: the joined entrance whose storage is bound
    * to the leased bytes. `resolution` is `EmbeddingResolution.declared(settings.config, Some(probed.adoption))`, made by the caller;
    * `settings.placement` is the disk path of the selection. */
  def serve(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds,
      location: DiskImmutableBytes.Location, pin: RootBinding, reader: Reader, report: String => Unit): Resource[IO, MongoSearchStartup] =
    serveAround(settings, resolution, probed, bounds, location, pin, reader, report, UnitSeam.none)

  /** TEST-ONLY: [[serve]] with the place around the lent handle's units that a case names ([[UnitSeam]]), required. The entrance above, which
    * every process that serves takes, gives it [[UnitSeam.none]]. */
  private[mongodb] def serveAround(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds,
      location: DiskImmutableBytes.Location, pin: RootBinding, reader: Reader, report: String => Unit, seam: UnitSeam): Resource[IO, MongoSearchStartup] =
    for {
      bytes <- MongoSuccessorRoot.resource(settings.endpoint, settings.runtime, location, pin).adaptError(lease)
      ready <- MongoImportedStoreStart.started(settings, resolution, probed, bounds, reader, Placement.Files(pin),
        new MongoFilePlacement.External(pin, bytes, settings.limits), seam)
      startup <- Resource.eval(IO.blocking(installed(settings, probed, ready, pin, report)))
    } yield startup
}
