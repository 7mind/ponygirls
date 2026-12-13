package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.TransferCommandBindings
import chronicle.storage.transfer.*
import ponygirls.clickhouse.{ClickHouseWait, Endpoint, EngineConfig}
import scala.concurrent.duration.FiniteDuration

private[chronicle] object ClickHouseCommandEndpoint {
  import TransferCommandBindings.{IndexingDefault, NativeRequest, ObservedTarget, observedTarget, sanitized}

  /** LAST must install the checked Search dispatch with this default before handing out a cutover port.
    * The old default resource is used here solely for checked offline inspection, not Search or writing. */
  final class Request(val endpoint: Endpoint, val waitFor: FiniteDuration, val native: NativeRequest, val indexingDefault: IndexingDefault) {
    require(indexingDefault == native.authority.defaultIndexing, "inconsistent indexing default")
  }

  def inspect(request: Request): Resource[IO, ObservedTarget] = {
    val config = EngineConfig.production(request.endpoint)
    val native = request.native
    val expected = native.authority.bindings
    for {
      _ <- Resource.eval(sanitized(IO.interruptibleMany(ClickHouseWait.await(config.endpoint, request.waitFor, _ => ()))))
      importer <- ClickHouseTransfer.resource(config, native.authority.declaration, expected.placement,
        expected.accountKeyIdentity, expected.adoption, expected.policy, native.bounds)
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
    } yield result
  }
}
