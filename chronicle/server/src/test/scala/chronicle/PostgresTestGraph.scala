package chronicle

import cats.effect.IO
import chronicle.plugins.StoreModules
import distage.*
import izumi.distage.model.definition.Lifecycle
import ponygirls.runtime.CheckedIO
import ponygirls.storage.Store

/** PostgreSQL fixtures can inspect the same pool and archive the process uses without making them service roots. */
final class PostgresTestServices(services: RuntimeServices,val database: Database,val archive: PostgresArchive,val collectors: CollectorProgress[CheckedIO]) {
  export services.{http,worker}
}

object PostgresTestGraph {
  val activation: Activation = Store.activation(Store.Postgres) ++ SearchDoor.activation(SearchDoor.LegacyIndex) ++
    Activation(StandardAxis.World -> StandardAxis.World.Real) ++ PasswordInput.activation(PasswordInput.Files)
  val module: Module = StoreModules.production ++ new ModuleDef { make[PostgresTestServices] }
  def produce[A: Tag](graph: Module): Lifecycle[IO,A] = ChronicleInjector().produceGet[A](graph,activation)
}
