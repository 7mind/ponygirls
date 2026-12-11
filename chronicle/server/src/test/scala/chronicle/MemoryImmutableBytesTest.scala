package chronicle

import chronicle.storage.files.{ImmutableBytesContract, ObservedImmutableBytes}

final class MemoryImmutableBytesTest extends ImmutableBytesContract {
  private[chronicle] def fresh(run: ObservedImmutableBytes => Unit): Unit = run(ObservedImmutableBytes.memory())
}
