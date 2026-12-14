package chronicle

import chronicle.storage.files.*
import java.nio.file.Files
import scala.util.Using

final class DiskImmutableBytesTest extends ImmutableBytesContract {
  test("eligibility leaves an empty directory untouched until adoption") { DiskByteFixture.unbound { root =>
    val binding = root.reserve()
    root.checkAdoptable(binding)
    Using.resource(Files.list(root.path))(entries => assertEquals(entries.count(), 0L))
    root.adopt(binding)
    Using.resource(root.open(binding)) { disk =>
      root.checkAdoptable(binding)
      disk.confirmOrdinaryRoot()
    }
  }}

  private[chronicle] def fresh(run: ObservedImmutableBytes => Unit): Unit = DiskByteFixture.bound { (root, binding) =>
    Using.resource(root.open(binding))(disk => run(DiskByteFixture.observed(disk)))
  }
}
