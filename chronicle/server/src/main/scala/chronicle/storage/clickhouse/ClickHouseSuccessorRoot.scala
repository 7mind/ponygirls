package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import chronicle.ArchiveDeclaration
import chronicle.storage.files.{ByteFailure, RootBinding}
import chronicle.storage.files.DiskImmutableBytes.Location
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Bounds, Digest, Placement, utf8}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseClient, ClickHouseEngine, ClickHouseFailure, EngineConfig, HttpWire, RuntimeInventory}

private[clickhouse] object ClickHouseSuccessorRoot {
  /** Open before any serving preparation or upkeep. A completion token rewritten consistently before the first
    * observation is not detected: no independent durable witness binds it after the completion header is collected. */
  def resource(config: EngineConfig, declaration: ArchiveDeclaration, accountKey: Digest, adoption: Digest, policy: Digest,
      bounds: Bounds, location: Location, selected: RootBinding): Resource[IO, ClickHouseFilePlacement] = for {
    control <- ClickHouseTransfer.resource(config, declaration, Placement.Files(selected), accountKey, adoption, policy, bounds)
    engine <- ClickHouseEngine.resource(config)
    wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(config.endpoint, config.connectTimeout, config.maxAnswerBytes)))
    client = new ClickHouseClient(wire, config.endpoint.database, config.statements, () => UUID.randomUUID().toString)
    native = new RuntimeInventory(client, config.endpoint.database, config.units)
    disk <- PostgresTransferRoot.successor(location, selected, observe(control, engine, native))
  } yield new ClickHouseFilePlacement(selected, disk)

  private def refuse(): Nothing = throw TransferFailure(Refusal.RootAuthority)

  private def observe(control: StoreImport, engine: ClickHouseEngine, native: RuntimeInventory): IO[PostgresTransferRoot.Successor] = {
    def identity() = TargetId(native.identity(), native.database, Backend.ClickHouse)
    (for {
      actual <- IO.blocking(identity())
      standing <- control.standing(None)
      _ <- IO { standing match { case TargetStanding.Complete(_) => (); case _ => refuse() } }
      observed <- engine.read { view =>
        val root = ClickHouseFileRows.archiveRoot(view).filter(_.ready).getOrElse(refuse())
        // Bound by the exact (kind, key) of the immutable event, at this read's snapshot.
        val event = native.event(ClickHouseTransferRows.CompleteEvent, ClickHouseTransferRows.Archive, view.head)
        if (identity() != actual) refuse()
        PostgresTransferRoot.Successor(actual, root.binding, standing, NativeHead(actual, event.sequence, utf8(event.id)))
      }
    } yield observed).adaptError {
      case _: ByteFailure.Binding => TransferFailure(Refusal.RootAuthority)
      case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.Layout => TransferFailure(Refusal.RootAuthority)
    }
  }
}
