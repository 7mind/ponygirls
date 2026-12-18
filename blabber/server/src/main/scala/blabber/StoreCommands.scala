package blabber

import blabber.auth.Standing
import blabber.domain.ConfigFault
import blabber.storage.{PostgresTransfer, StoreExport, StoreImport, StoreMigration, TransferBounds}
import cats.effect.IO
import java.util.concurrent.atomic.AtomicBoolean

private[blabber] final class TransferTarget(val successor: String, val transfer: StoreExport & StoreImport)

private[blabber] object StoreCommands {
  private def endpoints(config: Config): Either[ConfigFault, (Config, Config)] = for {
    source <- config.postgresql.toRight(ConfigFault("migrate-store requires the PostgreSQL database section"))
    target <- config.store match {
      case selected @ (_: StoreConfig.ClickHouse | _: StoreConfig.Mongodb) => Right(selected)
      case _ => (config.clickhouse, config.mongodb) match {
        case (Some(section), None) => Right(StoreConfig.ClickHouse(section))
        case (None, Some(section)) => Right(StoreConfig.Mongodb(section))
        case _ => Left(ConfigFault("migrate-store requires one ClickHouse or MongoDB target; with both sections select it using storage"))
      }
    }
  } yield config.copy(store = StoreConfig.Postgresql(source)) -> config.copy(store = target)

  def migrate(config: Config, standing: Standing): IO[Unit] = Main.stage("config", IO(endpoints(config)).flatMap(IO.fromEither)).flatMap { (source, target) =>
    Main.awaited(source, standing, serving = false) *> Main.awaited(target, standing, serving = false) *>
      Main.openedPort[PostgresTransfer](source, standing, serving = false).use { from =>
        Main.openedPort[TransferTarget](target, standing, serving = false).use { to =>
          GracefulShutdown.resource.use { stop =>
            val stopped = new AtomicBoolean(false)
            def report(line: String): IO[Unit] = IO(System.err.println(s"${Main.Service} migrate-store $line"))
            val migration = new StoreMigration(from, to.transfer, to.successor, TransferBounds.Production, report, _ => IO.unit, IO(stopped.get()))
            (stop *> IO(stopped.set(true)) *> report("stopping after the unit in progress")).background.use(_ => Main.stage("transfer", migration.run))
          }
        }
      }
  }.adaptError { case error: izumi.distage.model.exceptions.runtime.ProvisioningException => Main.unprovisioned(error) }
}
