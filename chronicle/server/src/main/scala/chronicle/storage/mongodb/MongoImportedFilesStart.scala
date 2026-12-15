package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.monadError.*
import chronicle.EmbeddingResolution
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
  * (4) The ports are bound to the leased bytes, and are served for as long as the lease is held: the lease is released after the
  * ports' store.
  *
  * '''What it never does.''' It prepares no collection, installs no rule or receipt, adopts nothing, erases and moves nothing in
  * the directory and starts no upkeep. A completed import that no start has installed is lent as it stands; its absent
  * collections are not made (that is the Store route's activation, which the placement checks of the ordinary lifecycle forbid for
  * a directory, and which this entrance does not replace). The one write of a serving is the queue repair that every serving of an
  * ordinary archive makes ([[MongoSelectedImported.repair]]), which touches job rows only. */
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

  /** The start of `probed` under the directory's lease, until the resource is released: the joined entrance whose storage is bound
    * to the leased bytes. `resolution` is `EmbeddingResolution.declared(settings.config, Some(probed.adoption))`, made by the caller;
    * `settings.placement` is the disk path of the selection. */
  def serve(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds,
      location: DiskImmutableBytes.Location, pin: RootBinding, reader: Reader, report: String => Unit): Resource[IO, MongoSearchStartup] =
    for {
      bytes <- MongoSuccessorRoot.resource(settings.endpoint, settings.runtime, location, pin).adaptError(lease)
      ready <- MongoImportedStoreStart.started(settings, resolution, probed, bounds, reader, Placement.Files(pin),
        new MongoFilePlacement.External(pin, bytes, settings.limits))
      _ <- Resource.eval(IO.blocking(MongoSelectedImported.repair(ready.startup, report)))
    } yield ready.startup
}
