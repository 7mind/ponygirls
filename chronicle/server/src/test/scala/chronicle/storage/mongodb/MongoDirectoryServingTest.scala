package chronicle.storage.mongodb

import chronicle.{NativeAcceptanceDirectory, NativeAcceptanceProcess}
import java.nio.file.Path
import scala.concurrent.duration.*

/** A directory placement on MongoDB served by the shipped entrance on a fresh database: written, released, served again
  * by another process, read back and written through it, and a purged upload's file unlinked by the serving's own
  * schedule ([[NativeAcceptanceDirectory]]). The packaged executable in the native check (chronicle-posix-native, the
  * owner's decision Q674), a child JVM of `chronicle.Main` in chronicle-mongodb-jvm. The directory must pass the
  * production ancestry checks from `/`: in the Nix build sandbox both run under the private-root wrapper. */
final class MongoDirectoryServingTest extends NativeAcceptanceProcess.Owning {
  // Measured limit (owner's rule Q626): three times the largest completed time, rounded up to 15 s. The case waits out the
  // service's real 60-second schedule once. Measured: 64.0 s and 66.3 s with the packaged executable (in the Nix sandbox
  // at host load 7, and on the host); 70.6 s, 71.6 s and 74.0 s through the JVM entrance on the host (load 12 to 25);
  // 16 and 17 December 2026.
  override val munitTimeout: Duration = 225.seconds

  test("a directory placement on MongoDB is served, released and served again by another process; a purged upload's file goes by the serving's schedule") {
    MongoFixture { fixture => MongoSelectedFixture.directory { dir =>
      val root = MongoSelectedFixture.disk(dir, "data")
      val file = MongoSelectedFixture.file(dir.resolve("store.json"), fixture, MongoSelectedFixture.config(), Some(root))
      NativeAcceptanceDirectory.scenario("MongoDB", entrance, Path.of(file), root, bound)
    }}
  }
}
