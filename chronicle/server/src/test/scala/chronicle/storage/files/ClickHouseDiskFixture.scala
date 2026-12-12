package chronicle.storage.files

import java.util.UUID

private[storage] object ClickHouseDiskFixture {
  def selection[A](root: DiskByteFixture.Root)(
      build: (UUID => RootBinding, RootBinding => Unit, RootBinding => DiskImmutableBytes) => A): A =
    build(archive => DiskImmutableBytes.reserveFrom(root.base, root.path, archive), root.adopt, root.openExclusive)
}
