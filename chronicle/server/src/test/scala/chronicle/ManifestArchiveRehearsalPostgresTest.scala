package chronicle

final class ManifestArchiveRehearsalPostgresTest extends ManifestArchiveRehearsalCases {
  protected def backend(run: ManifestArchiveBaselineFixtures.Backend => Unit): Unit =
    ManifestArchiveBaselineFixtures.postgres(run)
}
