package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.{TransferCommandBindings, TransferCommandConfig}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.Placement
import ponygirls.clickhouse.{ClickHouseWait, Endpoint, EngineConfig}
import scala.concurrent.duration.FiniteDuration

private[chronicle] object ClickHouseCommandEndpoint {
  import TransferCommandBindings.{FilesOpener, FilesPlacement, IndexingDefault, Native, NativeRequest, ObservedTarget, observedTarget, sanitized}

  /** The request carries the command's trusted indexing default; the importer registers its Search family with it. */
  final class Request(val endpoint: Endpoint, val waitFor: FiniteDuration, val native: NativeRequest, val indexingDefault: IndexingDefault) {
    require(indexingDefault == native.authority.defaultIndexing, "inconsistent indexing default")
  }

  /** Observation only: the importer of [[inspected]] is not handed out. */
  def inspect(request: Request): Resource[IO, ObservedTarget] = inspected(request).map(_._1)

  /** The checked, read-only observation and the default importer that made it, open until the resource closes. The
    * importer is the complete default composition with `request.indexingDefault`; handing it out starts nothing. A request
    * of a file-placed archive is refused, typed and before anything is opened: this entrance has no directory to lend. */
  def inspected(request: Request): Resource[IO, (ObservedTarget, StoreImport)] = {
    val expected = request.native.authority.bindings
    for {
      _ <- Resource.eval(sanitized(IO(if (expected.placement != Placement.Store) throw TransferFailure(Refusal.Placement))))
      seen <- observed(request, expected.placement, config => ClickHouseTransfer.resource(config, request.native.authority.declaration, expected.placement,
        expected.accountKeyIdentity, expected.adoption, expected.policy, request.native.bounds, request.indexingDefault.enabled))
    } yield seen
  }

  /** The same observation for a file-placed archive, and the importer that made it, with the loan of the held directory.
    * `files.pin` reaches this opener before the offline acquisition has compared it with the directory: it is compared here
    * with the placement of the request's authority, of the archive's own identity and, for a target that already holds
    * a reservation, of that reservation, and acted on no further. Nothing is lent to this opener itself: the loan is the
    * importer's, per operation, inside the runner's callbacks. */
  def inspectedFiles(request: Request, files: FilesPlacement): Resource[IO, (ObservedTarget, StoreImport)] = {
    val native = request.native
    val expected = native.authority.bindings
    for {
      _ <- Resource.eval(sanitized(IO {
        if (expected.placement != Placement.Files(files.pin) || files.pin.archive != native.archive) throw TransferFailure(Refusal.Placement)
      }))
      seen <- observed(request, expected.placement, config => ClickHouseTransfer.filesResource(config, native.authority.declaration, files.pin,
        expected.accountKeyIdentity, expected.adoption, expected.policy, native.bounds, request.indexingDefault.enabled, files.loan))
    } yield seen
  }

  private def observed(request: Request, selected: Placement, open: EngineConfig => Resource[IO, StoreImport]): Resource[IO, (ObservedTarget, StoreImport)] = {
    val config = EngineConfig.production(request.endpoint)
    val native = request.native
    for {
      _ <- Resource.eval(sanitized(IO.interruptibleMany(ClickHouseWait.await(config.endpoint, request.waitFor, _ => ()))))
      importer <- open(config)
      result <- Resource.eval(sanitized(importer.standing(Some(native.freeze)).flatMap(standing => IO {
        // The native standing checks the database UUID against every nonempty witness in its read.
        val observed = standing match {
          case TargetStanding.Empty(i) => i.head.target
          case TargetStanding.Reserved(r, _) => r.target
          case TargetStanding.Disabled(w) => w.target
          case TargetStanding.Verified(w) => w.verifiedHead.target
          case TargetStanding.Complete(w) => w.head.target
          case TargetStanding.Occupied => throw TransferFailure(Refusal.TargetOccupied)
        }
        // A reservation or a decision that exists names the placement this request was made for: no other binding of
        // another directory or of none is observed as this archive's.
        standing match {
          case TargetStanding.Reserved(r, _) => requirePlacement(r, selected)
          case TargetStanding.Verified(w) => requirePlacement(w.reservation, selected)
          case TargetStanding.Complete(w) => requirePlacement(w.retirement.reservation, selected)
          case _ => ()
        }
        observedTarget(native, observed, Backend.ClickHouse, config.endpoint.database, standing)
      })))
    } yield (result, importer)
  }

  private def requirePlacement(r: Reservation, selected: Placement): Unit =
    if (r.placement != selected) throw TransferFailure(Refusal.Placement)

  /** The way a release opens a ClickHouse target for a file-placed archive; registering it is the release's decision, not
    * this object's. Only the Files opener exists: there is no Store opener of ClickHouse in the release. */
  val filesOpener: FilesOpener = new FilesOpener {
    def open(target: TransferCommandConfig.Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] = target match {
      case TransferCommandConfig.Target.ClickHouse(endpoint, waitFor) =>
        inspectedFiles(new Request(endpoint, waitFor, request, request.authority.defaultIndexing), files).map((seen, importer) => new Native(seen, importer))
      case _ => Resource.eval(IO.raiseError(TransferFailure(Refusal.TargetChanged)))
    }
  }
}
