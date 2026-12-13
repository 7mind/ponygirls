package chronicle

final class ArchiveSharedApplicationMemoryTest extends ArchiveSharedApplicationCases {
  protected def fixture(run: (Config,Option[Database]) => Unit): Unit = run(Fixtures.config(),None)
}
