package chronicle.storage.transfer

final class PostgresTransferOrderMemoryTest extends PostgresTransferOrderContract {
  protected def withVolume(run: Open => Unit): Unit = run(new PostgresTransferOrderMemory().open)
}
