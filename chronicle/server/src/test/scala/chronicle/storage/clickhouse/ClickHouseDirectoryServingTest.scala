package chronicle.storage.clickhouse

import chronicle.{Fixtures, NativeAcceptanceDirectory, NativeAcceptanceProcess}
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import scala.concurrent.duration.*

/** A directory placement on ClickHouse served by the shipped entrance on a fresh database: written, released, served
  * again by another process, read back and written through it, and a purged upload's file unlinked by the serving's own
  * schedule ([[NativeAcceptanceDirectory]]). The packaged executable in the native check (chronicle-posix-native, the
  * owner's decision Q674), a child JVM of `chronicle.Main` in chronicle-clickhouse-jvm. The directory must pass the
  * production ancestry checks from `/`: in the Nix build sandbox both run under the private-root wrapper. */
final class ClickHouseDirectoryServingTest extends NativeAcceptanceProcess.Owning {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound

  test("a directory placement on ClickHouse is served, released and served again by another process; a purged upload's file goes by the serving's schedule") {
    ClickHouseFixture { fixture => ClickHouseSelectedFixture.filesRoot(fixture.db) { parent =>
      val root = Files.createDirectory(parent.resolve("raw"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
      ClickHouseSelectedFixture.file(ClickHouseSelectedFixture.settings(Fixtures.config()), fixture.db.endpoint, Some(root)) { file =>
        NativeAcceptanceDirectory.scenario("ClickHouse", entrance, Path.of(file), root, bound)
      }
    }}
  }
}
