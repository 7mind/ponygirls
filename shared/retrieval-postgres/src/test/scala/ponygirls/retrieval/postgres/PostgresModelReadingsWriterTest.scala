package ponygirls.retrieval.postgres

import cats.effect.IO
import distage.ModuleDef
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import ponygirls.retrieval.{ModelReadingsStore,ModelReadingsWriterContract,WriterStores}
import ponygirls.testkit.CatsFixture

final class PostgresModelReadingsWriterTest extends ModelReadingsWriterContract {
  protected def repo = Repo.Prod
  protected def isolatedMinutesPerCall(part: Int): Int = 1
  override protected def config: TestConfig = {
    val base=super.config
    base.copy(moduleOverrides=base.moduleOverrides ++ new ModuleDef {
      make[WriterStores].tagged(Repo.Prod).fromEffect { (cats: CatsFixture) => cats.run(IO.blocking {
        PostgresBackend.tx(PostgresRetrieval.migrate)
        new WriterStores {
          def open(namespace: String,expiryPart: Int): ModelReadingsStore =
            new PostgresModelReadings(PostgresModelReadings.AdapterTables,namespace,expiryPart,expiryPart).units(PostgresBackend.transactions)
        }
      }) }
    })
  }
}
