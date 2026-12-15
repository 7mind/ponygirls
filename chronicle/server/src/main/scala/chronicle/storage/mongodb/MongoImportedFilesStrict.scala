package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.monadError.*
import chronicle.EmbeddingResolution
import chronicle.storage.files.{ByteFailure, DiskImmutableBytes, RootBinding}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Bounds, Placement}
import scala.util.control.NonFatal

/** The STRICT acquisition of a completed import whose upload bytes lie in the directory the transfer inherited: what the strict commands
  * (`search-fill`, `search-verify`, `search-verify pieces`, `search-verify-held`) of a stopped store are made over. It is the SAME checked
  * acquisition that a serving takes ([[MongoImportedFilesStart]]) without the serving: it serves nothing, repairs nothing, adopts nothing,
  * makes no collection, reserves nothing and opens no importer of its own, and it derives from stored data nothing that the operator's
  * selection must supply (`pin`, `bounds`, `location`, the trusted configuration and the resolution all come from the caller).
  *
  * '''Order.''' The directory's shared SERVICE LEASE first ([[MongoSuccessorRoot]]: identity, anchor, Complete, binding, then marker,
  * device and inode and the hand-off stamp, twice), then, under it, the checked start ([[MongoImportedStoreStart.started]]: the probed
  * occurrence read again, the header against the trusted bindings, the default importer's own non-provisioning reader, the occurrence
  * again on the store that will be used), over the leased bytes. The handle is then either installed already (the receipt of a serving that
  * was made) or refused `migration-required`: a strict command does not install. The authority of the handle is the SCOPED successor
  * check derived from this very acquisition ([[MongoSuccessorSearchPlacement]]); the ordinary check, which refuses this database, is not
  * asked, and no walk of a command is given another.
  *
  * The resource is a [[MongoSearchReady]] whose [[MongoSearchReady.check]] is the acquired check: it returns the witness, and a command
  * carries it through every deciding read and write of its walks. The store is released before the lease, on completion, failure and
  * cancellation alike. Every walk of a command is an acquisition of its own, of the same probe and the same resolution: what moved
  * between two of them is refused by the later one.
  *
  * What a failure of this acquisition says: what an EVIDENCE READ finds (the checked start's own refusals, the lease's, the derivation of
  * the authority) is told by the launcher's typed answer ([[MongoSelectedFailures]]), as the serving tells it. The walks' own writes are not
  * the acquisition's and are not translated here; and what the authority refuses inside a unit of a walk, before that unit wrote, is
  * its typed `Refused` told by the same answers. */
private[mongodb] object MongoImportedFilesStrict {
  import MongoImportedStoreStart.{Probe, Reader, Reason, Refused}

  /** What refusing the directory's lease is: typed by what was found, never by a text (the same classification as the serving's). */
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

  /** What the authority of an acquisition refuses inside a unit of a walk. */
  private val inUnit: PartialFunction[Throwable, Throwable] = { case Refused(reason, _) => MongoSelectedFailures.refusal(reason) }

  /** The strict acquisition of `probed` under the lease of the directory `location`, for the root `pin` the operator selected.
    * `resolution` is `EmbeddingResolution.declared(settings.config, Some(probed.adoption))`, made by the caller; `settings.placement` is
    * the disk path of the selection. */
  def resource(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds,
      location: DiskImmutableBytes.Location, pin: RootBinding, reader: Reader): Resource[IO, MongoSearchReady] =
    around(settings, resolution, probed, bounds, location, pin, reader, UnitSeam.none)

  /** TEST-ONLY: [[resource]] with the place around the units of the acquired handle that a case names ([[UnitSeam]]), required. The
    * entrance above, which every command takes, gives it [[UnitSeam.none]]. */
  private[mongodb] def around(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds,
      location: DiskImmutableBytes.Location, pin: RootBinding, reader: Reader, seam: UnitSeam): Resource[IO, MongoSearchReady] =
    (for {
      bytes <- MongoSuccessorRoot.resource(settings.endpoint, settings.runtime, location, pin).adaptError(lease)
      ready <- MongoImportedStoreStart.started(settings, resolution, probed, bounds, reader, Placement.Files(pin),
        new MongoFilePlacement.External(pin, bytes, settings.limits), seam)
      acquired <- Resource.eval(IO.blocking(installed(probed, ready, pin)))
    } yield acquired).adaptError { case NonFatal(error) => MongoSelectedFailures.started(error) }

  /** The handle of the acquisition: judged as the successor of this import, and installed already, or refused. Nothing is written. */
  private def installed(probed: Probe, ready: MongoImportedStoreStart.Ready, pin: RootBinding): MongoSearchReady = {
    val witness = ready.installed.getOrElse(throw MongoSelectedFailures.inactive)
    val serving = ready.startup.successorOf(MongoSuccessorSearchPlacement.derive(probed, ready, pin))
    MongoSearchReady.acquired(serving, ready.resolved, witness, inUnit)
  }
}
