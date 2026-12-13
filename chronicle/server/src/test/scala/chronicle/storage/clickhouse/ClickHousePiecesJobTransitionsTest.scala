package chronicle.storage.clickhouse

import chronicle.{Config, IndexProfileCatalog, PiecesJobTransitionsContract, PiecesPreparationContract, SpaceForm}
import java.lang.management.ManagementFactory

final class ClickHousePiecesJobTransitionsTest extends PiecesJobTransitionsContract(ClickHousePiecesJobTransitionsTest.Backend) {
  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"ClickHouse job transition start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"ClickHouse job transition end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

private object ClickHousePiecesJobTransitionsTest {
  object Backend extends PiecesPreparationContract.Backend {
    val forms = List(SpaceForm.Piece)
    val pieceCountSealCursor = true
    def use(config: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit = {
      require(form == SpaceForm.Piece)
      ClickHouseFixture { database =>
        val fixture = new ClickHousePiecesTransitionFixture(database, config)
        try {
          fixture.initialize()
          fixture.checkObservation()
          work(fixture)
        } finally fixture.close()
      }
    }
    def withAlternate(config: Config, catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
      throw new UnsupportedOperationException("the job transitions start the alternate deployment through the joined profile entrance")
  }
}
