package chronicle.storage.clickhouse

import chronicle.IdentityCases
import chronicle.storage.transfer.TransferCommandTestInputs
import chronicle.storage.transfer.{FreezeId, SourceStanding}
import io.circe.Json
import java.nio.file.{Files, Path}
import scala.concurrent.duration.*

/** ClickHouse's two `migrate-store` slots as the shipped entry point has them (`Main.run`, the shipped registry, the production
  * checks): each placement's request reaches past the release slot to the command's own checks. The input is one whose answer is
  * the same on a host and in the build sandbox: a scratch directory that does not exist, judged after the slot and before the
  * store's opener (select, the PostgreSQL source, the release slot, the scratch check, the opener, the root's location). The
  * whole transfer through the shipped registry is `PostgresToClickHouseStoreCommandTest`'s; through `Main.run` it is shown on a
  * host only (the production scratch and root checks refuse every directory of the build sandbox). */
final class PostgresToClickHouseReleaseTest extends munit.FunSuite {
  // Two cases, 3.3 s and 0.8 s (the unit's run) and 2.9 s and 0.8 s (the merged tree), on 15 December 2026: well inside
  // the framework's default, which this states. Set by the coordinator.
  override val munitTimeout: Duration = 30.seconds

  /** `json` with a scratch directory that does not exist (absolute and normalized), in a file beside `dir`. */
  private def missingScratch(json: Json, dir: Path): String = {
    val absent = dir.resolve("absent-scratch")
    assert(!Files.exists(absent))
    val changed = json.hcursor.downField("transfer").downField("scratchDirectory").withFocus(_ => Json.fromString(absent.toString)).top
      .getOrElse(fail("the configuration has no transfer.scratchDirectory"))
    Files.writeString(dir.resolve("main-run.json"), changed.noSpaces).toString
  }
  private def refusedAtScratch(path: String, freeze: FreezeId): Unit = {
    val (exit, out, lines) = IdentityCases.command(TransferCommandTestInputs.invocation(path, "run", freeze)*)
    assertEquals((exit, out, lines.headOption), (2, "", Some("chronicle migrate-store invalid member=transfer.scratchDirectory")))
  }

  test("Store placement: Main.run with the shipped registry passes the release slot and is refused at the scratch check; nothing is frozen, reserved or written") {
    StoreCommand.inWorld { w =>
      val before = w.tables()
      refusedAtScratch(missingScratch(w.json, w.dir), w.id)
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive))
      assertEquals(w.tables(), before)
    }
  }

  test("Files placement: Main.run with the shipped registry passes the release slot and is refused at the scratch check; nothing is frozen, reserved or written") {
    FilesTransferRehearsal.inWorld() { w =>
      val tables = () => w.f.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name"))
      val (before, directory) = (tables(), FilesTransferRehearsal.listing(w.root.path))
      refusedAtScratch(missingScratch(w.json, w.dir), w.id)
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive))
      assertEquals((tables(), FilesTransferRehearsal.listing(w.root.path)), (before, directory))
    }
  }
}
