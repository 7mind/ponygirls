package chronicle

final class ManifestArchiveRehearsalMemoryTest extends ManifestArchiveRehearsalCases {
  protected def backend(run: ManifestArchiveBaselineFixtures.Backend => Unit): Unit =
    ManifestArchiveBaselineFixtures.memory(Fixtures.config(),observeJoined=true)(run)
}
