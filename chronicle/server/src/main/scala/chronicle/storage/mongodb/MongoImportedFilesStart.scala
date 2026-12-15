package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.monadError.*
import chronicle.{EmbeddingResolution, IndexProfileCatalog}
import chronicle.storage.files.{ByteFailure, DiskImmutableBytes, RootBinding}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Bounds, Placement}
import ponygirls.mongodb.{MongoEndpoint, MongoLimits}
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
  * (4) At the FIRST SERVING (ruling K), still under the lease and after every proof has passed, the release's catalogue is completed:
  * the occurrence is read again, the collections the importer left absent are made with their declared indexes (`Catalogue.ensure`
  * and `Catalogue.ensureExternal`, which make only what is absent), and the occurrence is read once more; both readings must equal
  * the probed one, or nothing is lent. A collection of the catalogue or of the transfer's extent rows that exists and is not as the release declares it
  * (a declared index missing included) was refused before, as ever: the completion is not a repair. A completion that stopped between two collections is continued by the next serving.
  * (5) The ports are bound to the leased bytes, and are served for as long as the lease is held: the lease is released after the
  * ports' store.
  *
  * '''What it never does.''' The probe, the lease and the checked start write nothing. It installs no rule or receipt, adopts nothing,
  * writes no journal or control document, erases and moves nothing in the directory and starts no upkeep. The serving's writes are
  * the completion of the catalogue (absent collections and their indexes only) and the queue repair that every serving of an ordinary
  * archive makes ([[MongoSelectedImported.repair]], job rows only). The rest of the Store route's activation (the rules and the
  * receipt of the joined start) is not made: the placement checks of the ordinary lifecycle forbid it for a directory. */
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

  /** The first serving's completion of the catalogue, between two readings of the occurrence that must equal the probed one. */
  private def complete(settings: MongoSearchReady.Settings, probed: Probe, ready: MongoImportedStoreStart.Ready, pin: RootBinding): Unit = {
    val held = ready.startup.held
    val wanted = MongoImportedStoreEvidence.Wanted(IndexProfileCatalog.current(settings.config), ready.resolved)
    def reconfirm(): Unit = {
      val again = MongoImportedStoreEvidence.read(held, settings.endpoint, Some(wanted), Placement.Files(pin))
      val serving = again.serving.get
      if (again.completion != probed.occurrence.facts || serving.installed != ready.installed ||
          serving.rules.collect { case (namespace, false) => namespace } != ready.unbound)
        throw Refused(Reason.Moved, "the completed import changed before its catalogue was completed")
    }
    reconfirm()
    Catalogue.ensure(held.direct)
    Catalogue.ensureExternal(held.direct)
    reconfirm()
  }

  /** The start of `probed` under the directory's lease, until the resource is released: the joined entrance whose storage is bound
    * to the leased bytes. `resolution` is `EmbeddingResolution.declared(settings.config, Some(probed.adoption))`, made by the caller;
    * `settings.placement` is the disk path of the selection. */
  def serve(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds,
      location: DiskImmutableBytes.Location, pin: RootBinding, reader: Reader, report: String => Unit): Resource[IO, MongoSearchStartup] =
    for {
      bytes <- MongoSuccessorRoot.resource(settings.endpoint, settings.runtime, location, pin).adaptError(lease)
      ready <- MongoImportedStoreStart.started(settings, resolution, probed, bounds, reader, Placement.Files(pin),
        new MongoFilePlacement.External(pin, bytes, settings.limits))
      _ <- Resource.eval(IO.blocking(complete(settings, probed, ready, pin)))
      _ <- Resource.eval(IO.blocking(MongoSelectedImported.repair(ready.startup, report)))
    } yield ready.startup
}
