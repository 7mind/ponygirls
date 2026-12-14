package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.NativeStoreSettings.Placement
import ponygirls.clickhouse.EngineConfig
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger

/** The ordinary change of the embedding declaration of a dark ClickHouse archive ([[ClickHouseDeclaredBootstrap]]):
  * the old deployment is proved whole from what it stored, the requested change is validated apart, and only what the
  * new declaration needs is provisioned. Every case starts real declared configurations; nothing is pre-registered. */
final class ClickHouseDeclaredTransitionTest extends ClickHouseAdmissionLoad {
  import ClickHouseDeclaredBootstrap.{Probe, Ready}

  override val munitTimeout = ClickHouseAdapter.LegBound

  private def engineSettings(fixture: ClickHouseFixture): EngineConfig = EngineConfig.production(fixture.db.endpoint)

  /** The width of the embedding space is what a new declaration of the same service changes. */
  private def wider(config: Config, dimensions: Int): Config = config.copy(embedding = config.embedding.copy(dimensions = dimensions))

  private def probed(fixture: ClickHouseFixture, config: Config, placement: Placement): Probe =
    ClickHouseDeclaredBootstrap.probe(engineSettings(fixture), config, placement).unsafeRunSync()

  /** Starts as the launcher does: one observation, the resolution made on its `saved`, the start on that observation. */
  private def started[A](fixture: ClickHouseFixture, config: Config, placement: Placement, observation: Option[Probe] = None)(use: Ready => A): A = {
    val seen = observation.getOrElse(probed(fixture, config, placement))
    val resolution = EmbeddingResolution.declared(config, seen.saved)
    ClickHouseDeclaredBootstrap.start(engineSettings(fixture), config, resolution, placement, seen).use(ready => IO.blocking(use(ready))).unsafeRunSync()
  }

  private def places(fixture: ClickHouseFixture): Vector[String] =
    fixture.db.rows(s"SELECT key FROM control WHERE kind = '${ClickHouseManifestLedger.Kind}' AND deleted = 0 ORDER BY key").map(_.text("key"))
  private def tableNames(fixture: ClickHouseFixture): Set[String] =
    fixture.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name")).toSet

  test("a changed width on an ordinary archive is an ordinary start: the new width is made, the change is adopted in one place") {
    ClickHouseFixture { fixture =>
      val a = Fixtures.config()
      val b = wider(a, 5)
      started(fixture, a, Placement.InStore)(_ => ())
      assertEquals(places(fixture).size, 1)
      started(fixture, b, Placement.InStore) { ready =>
        assertEquals(ready.config.embedding.dimensions, 5)
      }
      assertEquals(places(fixture).size, 2)
      assert(tableNames(fixture)("ch_vectors_5") && tableNames(fixture)("ch_vectors_3"))
    }
  }
}
