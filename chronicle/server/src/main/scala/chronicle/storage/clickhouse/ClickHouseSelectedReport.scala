package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{Config, DomainError, IndexProfileCatalog, NativeStoreSettings}
import chronicle.storage.clickhouse.ClickHouseDeclaredBootstrap.{Probe, Reason, Standing}
import chronicle.storage.files.DiskImmutableBytes
import chronicle.storage.transfer.Manifest
import java.util.UUID
import scala.util.control.NonFatal
import ponygirls.clickhouse.{ClickHouseClient, ClickHouseEngine, EngineConfig, HttpWire, RuntimeInventory}

/** The stopped store's report on the selected launcher: the owner's [[ClickHouseCollectionReport.Stopped]]. It reopens,
  * read-only, the database the probe observed (its native UUID, checked again) and the placement the archive holds (a
  * disk's exact ready binding, exclusively): it starts, adopts, provisions and deletes nothing, and it does not prove that
  * another process on the database is stopped. */
private[clickhouse] object ClickHouseSelectedReport {
  /** For the admission of the command, which only asks that the report is installed; it observes nothing. */
  val unobserved: ClickHouseCollectionReport.Stopped = new ClickHouseCollectionReport.Stopped {
    def exclusive(config: Config): Resource[IO, ClickHouseCollectionReport] =
      Resource.eval(IO.raiseError(DomainError("migration-required", "the ClickHouse archive has not been observed")))
  }

  def stopped(settings: EngineConfig, selected: NativeStoreSettings.Placement, probed: Probe): ClickHouseCollectionReport.Stopped =
    new ClickHouseCollectionReport.Stopped {
      def exclusive(config: Config): Resource[IO, ClickHouseCollectionReport] = probed.standing match {
        case Standing.Archive(witness) => for {
          engine <- ClickHouseEngine.resource(settings)
          _ <- Resource.eval(sameDatabase(settings, witness.identity))
          placement <- held(selected, witness.root)
          catalog <- Resource.eval(IO(IndexProfileCatalog.current(config)))
        } yield new ClickHouseCollectionReport(engine, settings, catalog, placement)
        case _: Standing.Changed => Resource.eval(IO.raiseError(ClickHouseSelectedFailures.declaration))
        case _: Standing.New | _: Standing.Prepared =>
          Resource.eval(IO.raiseError(DomainError("migration-required", "the ClickHouse archive has not been started; start it before a strict command")))
        case other => Resource.eval(IO.raiseError(ClickHouseSelectedFailures.probed(other)))
      }
    }

  /** The stopped report on the exact Store successor that the observation read: the same database (checked by its native
    * UUID) and the same completion (the checked start's probe, read again and compared), in the store, and nothing more:
    * the report neither binds the namespaces that the import left unbound (its inventory refuses them until a first start
    * has) nor starts, repairs or deletes anything. */
  def stopped(settings: EngineConfig, observed: ClickHouseSelectedImported.Observed): ClickHouseCollectionReport.Stopped =
    new ClickHouseCollectionReport.Stopped {
      def exclusive(config: Config): Resource[IO, ClickHouseCollectionReport] = for {
        engine <- ClickHouseEngine.resource(settings)
        _ <- Resource.eval(sameDatabase(settings, observed.probe.occurrence.facts.identity))
        _ <- Resource.eval(ClickHouseImportedStoreStart.probe(settings).adaptError { case NonFatal(error) => ClickHouseSelectedFailures.importing(error) }
          .flatMap(again => IO.raiseUnless(again.occurrence == observed.probe.occurrence)(ClickHouseSelectedFailures.refusal(Reason.Moved))))
        catalog <- Resource.eval(IO(IndexProfileCatalog.current(config)))
      } yield new ClickHouseCollectionReport(engine, settings, catalog, Manifest.Placement.Store)
    }

  /** The database that was observed, not another of the same name. */
  private def sameDatabase(settings: EngineConfig, observed: UUID): IO[Unit] =
    Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes))).use { wire =>
      IO.blocking {
        val client = new ClickHouseClient(wire, settings.endpoint.database, settings.statements, () => UUID.randomUUID().toString)
        val found = try new RuntimeInventory(client, settings.endpoint.database, settings.units).identity() catch {
          case _: IllegalArgumentException => throw ClickHouseSelectedFailures.refusal(Reason.Catalogue)
        }
        if (found != observed) throw ClickHouseSelectedFailures.refusal(Reason.Moved)
      }
    }

  private def held(selected: NativeStoreSettings.Placement, root: Option[ClickHouseFileRows.Root]): Resource[IO, Manifest.Placement] = (selected, root) match {
    case (NativeStoreSettings.Placement.InStore, None) => Resource.pure(Manifest.Placement.Store)
    case (NativeStoreSettings.Placement.OnDisk(path), Some(ClickHouseFileRows.Root(binding, true))) =>
      Resource.fromAutoCloseable(IO.blocking(DiskImmutableBytes.openExclusive(path, binding)))
        .evalTap(bytes => IO.blocking(bytes.confirmOrdinaryRoot())).map(_ => Manifest.Placement.Files(binding): Manifest.Placement)
    case _ => Resource.eval(IO(ClickHouseFileRows.bindingFailure()))
  }
}
