package chronicle

import chronicle.storage.files.*
import scala.util.Using

final class DiskImmutableBytesTest extends ImmutableBytesContract {
  private[chronicle] def fresh(run: ObservedImmutableBytes => Unit): Unit = DiskByteFixture.bound { (path, binding) =>
    Using.resource(DiskImmutableBytes.open(path, binding))(disk => run(DiskByteFixture.observed(disk)))
  }
}
