package chronicle

final class ArchiveSharedApplicationPostgresTest extends ArchiveSharedApplicationCases {
  protected def fixture(run: (Config,Option[Database]) => Unit): Unit = PostgresAdapter.database(Fixtures.config()) { s =>
    run(s.config,Some(s.db))
  }
}
