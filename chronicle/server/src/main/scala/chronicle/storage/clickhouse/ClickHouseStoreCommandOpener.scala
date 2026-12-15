package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.TransferCommandBindings.{Native, NativeRequest, Opener, sanitized}
import chronicle.TransferCommandConfig
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.Placement

/** The way a release opens a ClickHouse target for an archive in the ordinary in-database placement. Registering it is the
  * release's decision, not this object's: `TransferCommand.shipped` registers nothing, and a Files archive has its own
  * opener ([[ClickHouseCommandEndpoint.filesOpener]]), never this one.
  *
  * The command is lent the very importer that made its observation, inside one resource: the observation and the importer
  * come from the same open of [[ClickHouseCommandEndpoint.inspected]] and are released together, so no observer is closed
  * and reopened, and no importer is built beside it. The request is derived from the command's own: the target's endpoint
  * and wait, and the native request's archive, freeze, frozen witness and bounds, with the indexing default of the trusted
  * authority (not a second source of it). Nothing is opened at the object's initialisation. */
private[chronicle] object ClickHouseStoreCommandOpener {
  /** A request of another placement is refused, typed, before any contact: the placement of the request's authority, and of a
    * frozen request that a resume names (its request and its header), must all be the ordinary placement. */
  private def placed(request: NativeRequest): Unit = {
    val named = request.authority.placement +: request.frozen.toVector.flatMap(f => Vector(f.request.placement, f.header.placement))
    if (named.exists(_ != Placement.Store)) throw TransferFailure(Refusal.Placement)
  }

  val opener: Opener = new Opener {
    def open(target: TransferCommandConfig.Target, request: NativeRequest): Resource[IO, Native] = target match {
      case TransferCommandConfig.Target.ClickHouse(endpoint, waitFor) =>
        Resource.eval(sanitized(IO(placed(request)))).flatMap(_ =>
          ClickHouseCommandEndpoint.inspected(new ClickHouseCommandEndpoint.Request(endpoint, waitFor, request, request.authority.defaultIndexing))
            .map((seen, importer) => new Native(seen, importer)))
      case _ => Resource.eval(IO.raiseError(TransferFailure(Refusal.TargetChanged)))
    }
  }
}
