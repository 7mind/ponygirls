package chronicle.storage.files

import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[chronicle] object DiskByteFixture {
  def fresh[A](run: Path => A): A = {
    val path = Files.createTempDirectory("chronicle-immutable-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    try run(path)
    finally Using.resource(Files.walk(path)) { walk => walk.iterator().asScala.toVector.reverseIterator.foreach(Files.delete(_)) }
  }
  def bound[A](run: (Path, RootBinding) => A): A = fresh { path =>
    val binding = DiskImmutableBytes.reserve(path, UUID.randomUUID())
    DiskImmutableBytes.adopt(path, binding)
    run(path, binding)
  }
  def observed(disk: DiskImmutableBytes): ObservedImmutableBytes = new ObservedImmutableBytes(disk, disk.putWithId)
  def finalPath(root: Path, id: ObjectId): Path = root.resolve(FileLayout.Objects).resolve(id.shard.hex).resolve(FileLayout.finalName(id))
}
