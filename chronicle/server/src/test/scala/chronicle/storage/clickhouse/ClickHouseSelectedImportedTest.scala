package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.storage.clickhouse.ClickHouseSelectedImportedFixture.Import
import chronicle.storage.transfer.Manifest.Bounds
import ponygirls.retrieval.EmbeddingManifest

/** The selected launcher on a completed Store import. The import is REAL and made under the bounds of the transfer command
  * and the authority of the configuration file that the launcher reads ([[ClickHouseSelectedImportedFixture]]); every case
  * goes through the production module and that file, as the process does. */
final class ClickHouseSelectedImportedTest extends ClickHouseAdmissionLoad {
  import ClickHouseSelectedFixture.*

  override val munitTimeout = ClickHouseAdapter.LegBound

  /** The configuration as the launcher resolves it from the file: the trusted authority of the import. */
  private def resolved(path: String): Config = {
    val parsed = DarkStoreProcess.read(path)
    parsed.embedding match {
      case EmbeddingBlock.Declared(embedding) => parsed.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
      case _: EmbeddingBlock.Reported => fail("the case requires a declared identity")
    }
  }

  test("a real completed Store import is started by the selected launcher") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new Import(f, resolved(path), Bounds.Production)
        world.complete()
        serve(path).use(_ => IO.unit).unsafeRunSync()
      }
    }
  }
}
