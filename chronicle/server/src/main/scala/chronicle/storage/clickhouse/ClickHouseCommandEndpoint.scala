package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.TransferCommandBindings
import chronicle.TransferCommandConfig
import chronicle.storage.transfer.*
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
    * importer is the complete default composition with `request.indexingDefault`; handing it out starts nothing. */
  def inspected(request: Request): Resource[IO, (ObservedTarget, StoreImport)] = {
    val config = EngineConfig.production(request.endpoint)
    val native = request.native
    val expected = native.authority.bindings
    for {
      _ <- Resource.eval(sanitized(IO.interruptibleMany(ClickHouseWait.await(config.endpoint, request.waitFor, _ => ()))))
      importer <- ClickHouseTransfer.resource(config, native.authority.declaration, expected.placement,
        expected.accountKeyIdentity, expected.adoption, expected.policy, native.bounds, request.indexingDefault.enabled)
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
        observedTarget(native, observed, Backend.ClickHouse, config.endpoint.database, standing)
      })))
    } yield (result, importer)
  }

  // RED: the Files endpoint and its opener refuse until the control join exists.
  def inspectedFiles(request: Request, files: FilesPlacement): Resource[IO, (ObservedTarget, StoreImport)] =
    Resource.eval(IO.raiseError[(ObservedTarget, StoreImport)](TransferFailure(Refusal.NotReady)))
  val filesOpener: FilesOpener = new FilesOpener {
    def open(target: TransferCommandConfig.Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] =
      Resource.eval(IO.raiseError[Native](TransferFailure(Refusal.NotReady)))
  }
}
