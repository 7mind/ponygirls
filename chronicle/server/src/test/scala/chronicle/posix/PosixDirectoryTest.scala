package chronicle.posix

/** The wrapper's scenarios ([[PosixDirectoryScenarios]]) as munit cases on the JVM, against the bridge the provider
  * acquires (CHRONICLE_POSIX_LIBRARY). The static image runs the same scenarios through [[PosixDirectoryProbe]]. */
final class PosixDirectoryTest extends munit.FunSuite {
  PosixDirectoryScenarios.all.foreach(scenario => test(scenario.name)(scenario.run()))
}
