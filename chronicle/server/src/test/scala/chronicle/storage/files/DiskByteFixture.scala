package chronicle.storage.files

import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[chronicle] object DiskByteFixture {
  private val privateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  enum InstallStep { case Write, Inode, BeforeLink, AfterLink, ShardForce, ObjectsForce, RootForce }
  enum TransferStep { case BeforeLink, Linked, BeforeInodeForce, InodeForced, BeforeDirectoryForce, DirectoryForced }
  enum ReclaimStep { case FinalUnlinked, TempUnlinked, ShardForce, ObjectsForce, RootForce, Forced }

  final case class Root(base: Path, path: Path) {
    def location: DiskImmutableBytes.Location = DiskImmutableBytes.locationFrom(base,path,ByteDiskIo)
    // A file bind mount exposes an existing file key without increasing its link count.
    // Use real no-follow keys and supply just that mount fact; no mount privilege is needed.
    def inspectSingleLink(binding: RootBinding): Unit = Using.resource(ByteFileRoot.openFrom(base,path,new ByteDiskIo {
      override def linkCount(path: Path): Int = 1
    })) { root => root.checkTransfer(binding,None); () }
    def locationAt(stop: TransferStep => Unit): DiskImmutableBytes.Location = DiskImmutableBytes.locationFrom(base,path,new ByteDiskIo {
      import TransferStep.*
      override def point(at: DiskPoint): Unit = at match {
        case DiskPoint.BeforeInstall => stop(BeforeLink)
        case DiskPoint.AfterInstall => stop(Linked)
        case _ => ()
      }
      override def force(channel: java.nio.channels.FileChannel,target: ForceTarget): Unit = target match {
        case ForceTarget.Marker => stop(BeforeInodeForce); super.force(channel,target); stop(InodeForced)
        case ForceTarget.Root => stop(BeforeDirectoryForce); super.force(channel,target); stop(DirectoryForced)
        case _ => super.force(channel,target)
      }
    })
    def reserve(): RootBinding = DiskImmutableBytes.reserveFrom(base, path, UUID.randomUUID())
    def reserve(archive: UUID): RootBinding = DiskImmutableBytes.reserveFrom(base, path, archive)
    def checkAdoptable(binding: RootBinding): Unit = DiskImmutableBytes.checkAdoptableFrom(base, path, binding)
    def publishHandoff(binding: RootBinding, digest: Sha256): Unit = ByteFileRoot.io("publish fixture hand-off") {
      Using.resource(ByteFileRoot.openFrom(base, path, ByteDiskIo))(_.publish(binding, digest))
    }
    def adopt(binding: RootBinding): Unit = adopt(binding, ByteDiskIo)
    private[files] def adopt(binding: RootBinding, io: ByteDiskIo): Unit = DiskImmutableBytes.adoptFrom(base, path, binding, io)
    def open(binding: RootBinding): DiskImmutableBytes = open(binding, ByteDiskIo)
    private[files] def open(binding: RootBinding, io: ByteDiskIo): DiskImmutableBytes =
      DiskImmutableBytes.openFrom(base, path, binding, shared = true, io)
    def openWithStops(binding: RootBinding)(before: InstallStep => Unit): DiskImmutableBytes = open(binding,new ByteDiskIo {
      import InstallStep.*
      override def write(file: java.nio.channels.FileChannel,buffer: java.nio.ByteBuffer): Int = {
        before(Write); super.write(file,buffer)
      }
      override def point(at: DiskPoint): Unit = at match {
        case DiskPoint.BeforeInstall => before(BeforeLink)
        case DiskPoint.AfterInstall => before(AfterLink)
        case _ => ()
      }
      override def force(file: java.nio.channels.FileChannel,target: ForceTarget): Unit = {
        target match {
          case ForceTarget.Inode => before(Inode)
          case ForceTarget.Shard => before(ShardForce)
          case ForceTarget.Objects => before(ObjectsForce)
          case ForceTarget.Root => before(RootForce)
          case _ => ()
        }
        super.force(file,target)
      }
    })
    def openExclusive(binding: RootBinding): DiskImmutableBytes = DiskImmutableBytes.openFrom(base, path, binding, shared = false, ByteDiskIo)
    def openForReclaim(binding: RootBinding)(before: ReclaimStep => Unit): DiskImmutableBytes = open(binding,new ByteDiskIo {
      import ReclaimStep.*
      override def point(at: DiskPoint): Unit = at match {
        case DiskPoint.AfterUnnamedFinal => before(FinalUnlinked)
        case DiskPoint.AfterUnnamedTemporary => before(TempUnlinked)
        case DiskPoint.AfterUnnamedForce => before(Forced)
        case _ => ()
      }
      override def force(file: java.nio.channels.FileChannel,target: ForceTarget): Unit = {
        target match {
          case ForceTarget.Shard => before(ShardForce)
          case ForceTarget.Objects => before(ObjectsForce)
          case ForceTarget.Root => before(RootForce)
          case _ => ()
        }
        super.force(file,target)
      }
    })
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
  def observed(disk: DiskImmutableBytes): ObservedImmutableBytes =
    new ObservedImmutableBytes(disk, disk.putWithId, (root,token,input,selected,authorize) => selected match {
      case Some(id) => disk.putReservedWithId(root,token,input,id)(authorize)
      case None => disk.putReserved(root,token,input)(authorize)
    })
  def finalPath(root: Path, id: ObjectId): Path = root.resolve(FileLayout.Objects).resolve(id.shard.hex).resolve(FileLayout.finalName(id))
}
