package chronicle.storage.files

import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[chronicle] object DiskByteFixture {
  private val privateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  final case class Root(base: Path, path: Path) {
    def reserve(): RootBinding = DiskImmutableBytes.reserveFrom(base, path, UUID.randomUUID())
    def adopt(binding: RootBinding): Unit = adopt(binding, ByteDiskIo)
    private[files] def adopt(binding: RootBinding, io: ByteDiskIo): Unit = DiskImmutableBytes.adoptFrom(base, path, binding, io)
    def open(binding: RootBinding): DiskImmutableBytes = open(binding, ByteDiskIo)
    private[files] def open(binding: RootBinding, io: ByteDiskIo): DiskImmutableBytes =
      DiskImmutableBytes.openFrom(base, path, binding, shared = true, io)
    def openExclusive(binding: RootBinding): DiskImmutableBytes = DiskImmutableBytes.openFrom(base, path, binding, shared = false, ByteDiskIo)
  }

  def fresh[A](run: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-immutable-", privateDirectory)
    try run(path)
    finally Using.resource(Files.walk(path)) { walk => walk.iterator().asScala.toVector.reverseIterator.foreach(Files.delete(_)) }
  }
  def unbound[A](run: Root => A): A = fresh { base =>
    run(Root(base, Files.createDirectory(base.resolve("root"), privateDirectory)))
  }
  def bound[A](run: (Root, RootBinding) => A): A = unbound { root =>
    val binding = root.reserve()
    root.adopt(binding)
    run(root, binding)
  }
  def observed(disk: DiskImmutableBytes): ObservedImmutableBytes = new ObservedImmutableBytes(disk, disk.putWithId)
  def finalPath(root: Path, id: ObjectId): Path = root.resolve(FileLayout.Objects).resolve(id.shard.hex).resolve(FileLayout.finalName(id))
}
