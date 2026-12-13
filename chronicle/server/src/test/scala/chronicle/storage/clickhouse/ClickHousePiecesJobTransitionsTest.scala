package chronicle.storage.clickhouse

import chronicle.{Config, IndexProfileCatalog, PiecesJobTransitionsContract, PiecesPreparationContract, SpaceForm}
import java.lang.management.ManagementFactory

sealed abstract class ClickHousePiecesJobTransitionsTest private[clickhouse] (part: Option[ClickHousePiecesJobTransitionsTest.Part])
    extends PiecesJobTransitionsContract(ClickHousePiecesJobTransitionsTest.Backend) {
  override final def munitTests() = super.munitTests().filter(test => ClickHousePiecesJobTransitionsTest.Part.of(test.name) == part)

  private val os = ManagementFactory.getOperatingSystemMXBean
  override def beforeEach(context: BeforeEach): Unit = {
    super.beforeEach(context)
    println(f"ClickHouse job transition start (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  }
  override def afterEach(context: AfterEach): Unit = try {
    println(f"ClickHouse job transition end (load ${os.getSystemLoadAverage}%.2f): ${context.test.name}")
  } finally super.afterEach(context)
}

import ClickHousePiecesJobTransitionsTest.Part.*

final class ClickHousePiecesJobTransitionsSourceIdDraftTest extends ClickHousePiecesJobTransitionsTest(Some(SourceIdDraft))
final class ClickHousePiecesJobTransitionsSourceIdOpenStageTest extends ClickHousePiecesJobTransitionsTest(Some(SourceIdOpenStage))
final class ClickHousePiecesJobTransitionsSourceIdAppendedTest extends ClickHousePiecesJobTransitionsTest(Some(SourceIdAppended))
final class ClickHousePiecesJobTransitionsSourceIdSealedTest extends ClickHousePiecesJobTransitionsTest(Some(SourceIdSealed))
final class ClickHousePiecesJobTransitionsWaitingDraftTest extends ClickHousePiecesJobTransitionsTest(Some(WaitingDraft))
final class ClickHousePiecesJobTransitionsWaitingOpenStageTest extends ClickHousePiecesJobTransitionsTest(Some(WaitingOpenStage))
final class ClickHousePiecesJobTransitionsWaitingAppendedTest extends ClickHousePiecesJobTransitionsTest(Some(WaitingAppended))
final class ClickHousePiecesJobTransitionsWaitingSealedTest extends ClickHousePiecesJobTransitionsTest(None)

private object ClickHousePiecesJobTransitionsTest {
  enum Part(val prefix: String) {
    case SourceIdDraft extends Part("SourceId / Draft:")
    case SourceIdOpenStage extends Part("SourceId / OpenStage:")
    case SourceIdAppended extends Part("SourceId / Appended:")
    case SourceIdSealed extends Part("SourceId / Sealed:")
    case WaitingDraft extends Part("Waiting / Draft:")
    case WaitingOpenStage extends Part("Waiting / OpenStage:")
    case WaitingAppended extends Part("Waiting / Appended:")
  }
  object Part {
    // The complement owns any new prefix until it gets a dedicated suite.
    def of(name: String): Option[Part] = values.find(part => name.startsWith(part.prefix))
  }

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
