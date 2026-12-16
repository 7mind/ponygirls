package chronicle.storage.files

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.{FileChannel, FileLock}
import java.nio.file.{DirectoryIteratorException, FileAlreadyExistsException, FileSystems, Files, LinkOption, NoSuchFileException, Path}
import java.util.{Arrays, HexFormat, Locale}
import chronicle.posix.{PosixCreated, PosixDirectory, PosixExisting, PosixFilePin, PosixInvalidName, PosixListOverflow, PosixListing, PosixScan, PosixStat, PosixUnavailable, PosixUndecodableName}
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[files] enum DiskPoint {
  case ReservationReady, BeforeInstall, AfterInstall, AfterUnlink, MarkerLinked
  case AfterUnnamedFinal, AfterUnnamedTemporary, AfterUnnamedForce
}
private[files] enum ForceTarget {
  case Inode, Marker, Shard, Objects, Root
}
private[files] trait ByteDiskIo {
  def linkCount(path: Path): Int = Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS).asInstanceOf[java.lang.Integer].intValue()
  def mountType(path: Path): String = Files.getFileStore(path).`type`()
  def ancestry: ByteFileRoot.AncestryFacts = ByteFileRoot.LinuxAncestry
  def point(point: DiskPoint): Unit = ()
  def write(file: FileChannel, buffer: ByteBuffer): Int = file.write(buffer)
  def read(file: FileChannel, buffer: ByteBuffer, offset: Long): Int = file.read(buffer, offset)
  def force(file: FileChannel, target: ForceTarget): Unit = file.force(true)
}
private[files] object ByteDiskIo extends ByteDiskIo

private[files] object ByteFileRoot {
  // Names and directories go through Chronicle's POSIX wrapper (descriptor-relative, never followed); bytes and locks
  // stay on the JDK's FileChannel opened on the inode the wrapper pinned; the path-named admission facts stay JDK calls.
  type Dir = PosixDirectory
  final case class Physical(device: Long, inode: Long)
  // The byte root compares the nine permission bits only: a private directory inheriting set-group-id stays private.
  private val PermissionBits = Integer.parseInt("777", 8).toLong
  private val directoryMode = Integer.parseInt("700", 8).toLong
  private val fileMode = Integer.parseInt("600", 8).toLong
  private val nofollow = LinkOption.NOFOLLOW_LINKS
  private val dot = Path.of(".")
  private val Proc = Path.of("/proc")
  private val Superuser = 0
  private val GroupOrOtherWrite = Integer.parseInt("022", 8)
  private val Sticky = Integer.parseInt("1000", 8)
  private val rejectedMounts = Set("nfs", "nfs4", "cifs", "smb", "smb2", "smb3", "smbfs", "9p", "ceph", "cephfs", "glusterfs", "lustre", "virtiofs")
  private val ReservationPrefix = ".adopt-"
  private val FixedFiles = Set(FileLayout.Marker, FileLayout.ServiceLock, FileLayout.MaintenanceLock) ++
    (0 to 255).iterator.map(i => FileLayout.shardLock(Shard(i)))
  private val MaxRootEntries = FixedFiles.size + 2 // objects and a single adoption reservation

  // POSIX record locks can be released by closing ANY fd for the inode in that process.
  // One owner per physical root ensures we never open a second channel for one lock inode.
  private val owners = scala.collection.mutable.Set.empty[Physical]
  def claim(physical: Physical): Unit = owners.synchronized {
    if (!owners.add(physical)) throw ByteFailure.Busy("file root is already open in this process")
  }
  def release(physical: Physical): Unit = owners.synchronized { owners.remove(physical); () }

  def io[A](operation: String)(body: => A): A = try body catch {
    case e: IOException => throw ByteFailure.Io(operation, e)
    case e: DirectoryIteratorException => throw ByteFailure.Io(operation, e.getCause)
    case e: UnsupportedOperationException => throw ByteFailure.Binding(s"unsupported file root operation: $operation")
  }
  def absent[A](body: => A): Option[A] = try Some(body) catch { case _: NoSuchFileException => None }
  // A listed name that does not decode exactly is a layout refusal of the caller's kind: never skipped, never I/O.
  def decoded[A](refusal: String)(body: => A): A = try body catch {
    case e: PosixUndecodableName =>
      val failure = ByteFailure.Binding(refusal)
      failure.addSuppressed(e)
      throw failure
  }
  def closeAll(resources: IterableOnce[AutoCloseable]): Unit = {
    var failed: Throwable = null
    resources.iterator.foreach { resource =>
      try resource.close()
      catch {
        case scala.util.control.NonFatal(e) =>
          if (failed == null) failed = e else if (failed ne e) failed.addSuppressed(e)
      }
    }
    if (failed != null) throw failed
  }

  // The actual acquisition of a root: the wrapper's first use, where an unavailable bridge becomes a binding refusal.
  private def openRoot(path: Path): Dir =
    try PosixDirectory.openRootSearch(path)
    catch {
      case e: PosixUnavailable =>
        val refusal = ByteFailure.Binding(s"the POSIX bridge is unavailable: ${e.prerequisite}")
        refusal.addSuppressed(e)
        throw refusal
      case _: PosixInvalidName => throw ByteFailure.Binding("invalid file root path")
    }
  def physical(path: Path): Physical = {
    val attrs = Files.readAttributes(path, "unix:dev,ino", nofollow)
    Physical(attrs.get("dev").asInstanceOf[java.lang.Number].longValue(), attrs.get("ino").asInstanceOf[java.lang.Number].longValue())
  }
  def rootPath(configured: Path): Path = {
    if (configured.getFileSystem != FileSystems.getDefault || System.getProperty("os.name") != "Linux")
      throw ByteFailure.Binding("the default Linux filesystem is required")
    val path = configured.toAbsolutePath
    if (path == path.getRoot || path != path.normalize()) throw ByteFailure.Binding("invalid file root path")
    path
  }
  final case class DirectoryAccess(owner: Int, mode: Int)
  trait AncestryFacts {
    def processOwner(): Int
    def access(directory: Path): DirectoryAccess
  }
  object LinuxAncestry extends AncestryFacts {
    def processOwner(): Int = {
      // Linux procfs reports the process owner, not a configurable Java user name. A hardened
      // process whose proc entry is reported as root cannot thereby adopt a non-root-owned directory.
      if (Files.getFileStore(Proc).`type`() != "proc") throw ByteFailure.Binding("Linux procfs is required to verify file root ownership")
      Files.getAttribute(Proc.resolve("self"), "unix:uid").asInstanceOf[java.lang.Number].intValue()
    }
    def access(directory: Path): DirectoryAccess = {
      val attrs = absent(Files.readAttributes(directory, "unix:isDirectory,uid,mode", nofollow))
        .getOrElse(throw ByteFailure.Binding("file root ancestry is missing"))
      if (attrs.get("isDirectory") != java.lang.Boolean.TRUE)
        throw ByteFailure.Binding("file root ancestry is not a directory")
      DirectoryAccess(attrs.get("uid").asInstanceOf[java.lang.Number].intValue(), attrs.get("mode").asInstanceOf[java.lang.Number].intValue())
    }
  }
  private def checkAncestry(base: Path, path: Path, serviceOwner: Int, facts: AncestryFacts): Int = {
    if (!path.startsWith(base)) throw ByteFailure.Binding("file directory is outside its ancestry base")
    def checked(directory: Path): Int = {
      val DirectoryAccess(owner, mode) = facts.access(directory)
      // A sticky directory protects its next component only if BOTH owners are trusted.
      // Otherwise an owner can replace the component (or change the parent's permissions).
      if ((owner != serviceOwner && owner != Superuser) || ((mode & GroupOrOtherWrite) != 0 && (mode & Sticky) == 0))
        throw ByteFailure.Binding("file root ancestry permits replacement by an untrusted user")
      owner
    }
    var at = base
    var owner = checked(at)
    path.iterator().asScala.drop(base.getNameCount).foreach { segment => at = at.resolve(segment); owner = checked(at) }
    owner
  }
  // The no-follow facts of a NAMED path (the JDK's lstat), in the same form as the wrapper's facts of a held inode.
  private def named(path: Path): PosixStat = {
    val a = Files.readAttributes(path, "unix:dev,ino,uid,mode,nlink", nofollow)
    def number(name: String): java.lang.Number = a.get(name).asInstanceOf[java.lang.Number]
    PosixStat(number("dev").longValue(), number("ino").longValue(), Integer.toUnsignedLong(number("uid").intValue()),
      number("mode").longValue(), number("nlink").longValue())
  }
  // Descriptor-relative and not followed; absence is the wrapper's PosixMissing (a NoSuchFileException).
  private def attributes(dir: Dir, name: String): PosixStat = dir.statAt(name)
  private def requireDirectory(a: PosixStat): Unit = {
    if (!a.isDirectory || (a.mode & PermissionBits) != directoryMode) throw ByteFailure.Binding("expected a private directory")
  }
  private def requireFile(a: PosixStat, dir: Dir): Unit = {
    if (!a.isRegular || (a.mode & PermissionBits) != fileMode || a.owner != dir.stat().owner)
      throw ByteFailure.Binding("expected a private regular file")
  }
  private def checkedFile(dir: Dir, name: String): PosixStat = {
    val attrs = attributes(dir, name)
    requireFile(attrs, dir)
    attrs
  }
  def regular(dir: Dir, name: String): Unit = { val _ = checkedFile(dir, name) }
  def regularKey(dir: Dir, name: String): Physical = {
    val attrs = checkedFile(dir, name)
    Physical(attrs.device, attrs.inode)
  }
  // Point-only, descriptor-relative and NOFOLLOW: a symlink, directory or special entry is still present (never opened).
  def entryExists(dir: Dir, name: String): Boolean = absent(attributes(dir, name)).nonEmpty
  // The name's facts are checked before the open; the held directory must be the inode the name showed.
  private def checkedDirectory(dir: Dir, name: String): PosixStat = {
    val a = attributes(dir, name)
    requireDirectory(a)
    if (a.owner != dir.stat().owner) throw ByteFailure.Binding("file directory owner mismatch")
    a
  }
  private def sameDirectory(a: PosixStat, opened: Dir): Unit =
    if (opened.stat().identity != a.identity) throw ByteFailure.Binding("file directory changed while opening")
  def child(dir: Dir, name: String): Dir = {
    val a = checkedDirectory(dir, name)
    val opened = dir.child(name)
    try { sameDirectory(a, opened); opened }
    catch { case e: Throwable => closeAfterFailure(opened, e) }
  }
  // As `child`, for a continuing scan that owns its own open of the directory (`scan.directory`).
  def scanChild(dir: Dir, name: String, budget: Int): PosixScan = {
    val a = checkedDirectory(dir, name)
    val scan = dir.scan(name, budget)
    try { sameDirectory(a, scan.directory); scan }
    catch { case e: Throwable => closeAfterFailure(scan, e) }
  }
  def closeAfterFailure(resource: AutoCloseable, failure: Throwable): Nothing = {
    try resource.close() catch { case scala.util.control.NonFatal(e) if e ne failure => failure.addSuppressed(e) }
    throw failure
  }

  def open(path: Path, disk: ByteDiskIo): ByteFileRoot = {
    val absolute = rootPath(path)
    openChecked(absolute.getRoot, absolute, disk)
  }

  // The caller vouches for the path above base. Base itself is still inspected.
  def openFrom(base: Path, path: Path, disk: ByteDiskIo): ByteFileRoot = {
    val absolute = rootPath(path)
    if (base.getFileSystem != absolute.getFileSystem || !base.isAbsolute || base != base.normalize())
      throw ByteFailure.Binding("invalid file root ancestry base")
    openChecked(base, absolute, disk)
  }

  private def openChecked(base: Path, absolute: Path, disk: ByteDiskIo): ByteFileRoot = {
    val facts = disk.ancestry
    val serviceOwner = facts.processOwner()
    if (checkAncestry(base, absolute, serviceOwner, facts) != serviceOwner) throw ByteFailure.Binding("file root is not service owned")
    val dir = openRoot(absolute)
    try {
      requireDirectory(dir.stat())
      val root = new ByteFileRoot(absolute, dir, physical(absolute), base, serviceOwner, facts, disk)
      root.confirmPath()
      val kind = disk.mountType(absolute).toLowerCase(Locale.ROOT)
      if (rejectedMounts(kind) || kind.startsWith("fuse")) throw ByteFailure.Binding("unsupported file root mount")
      root
    } catch { case e: Throwable => closeAfterFailure(dir, e) }
  }

  // The JDK's channel on the pinned inode, after the pin was compared with the name's checked facts. The pin's
  // descriptor is closed (consumed) before the channel is returned, so before any lock is taken on it.
  // The pinned inode's identity is read from the pin's own stat before the hand-over.
  private def keyed(pin: PosixFilePin, checked: PosixStat): (FileChannel, Physical) =
    try {
      val held = pin.stat()
      if (held.identity != checked.identity) throw ByteFailure.Binding("file changed while opening")
      pin.channel() -> Physical(held.device, held.inode)
    } catch { case e: Throwable => closeAfterFailure(pin, e) }
  private def existingKeyed(dir: Dir, name: String, access: PosixExisting): (FileChannel, Physical) = {
    val checked = checkedFile(dir, name)
    keyed(dir.openFile(name, access), checked)
  }
  private def existing(dir: Dir, name: String, access: PosixExisting): FileChannel = existingKeyed(dir, name, access)._1
  // Exclusive creation (an existing entry of any type is PosixExists, a FileAlreadyExistsException), then the
  // validation of the created name as before.
  private def createKeyed(dir: Dir, name: String, access: PosixCreated): (FileChannel, Physical) = {
    val pin = dir.createFile(name, access)
    val checked = try checkedFile(dir, name) catch { case e: Throwable => closeAfterFailure(pin, e) }
    keyed(pin, checked)
  }
  private def create(dir: Dir, name: String, access: PosixCreated): FileChannel = createKeyed(dir, name, access)._1
  def createFile(dir: Dir, name: String): FileChannel = create(dir, name, PosixCreated.Write)
  def readFile(dir: Dir, name: String): FileChannel = existing(dir, name, PosixExisting.Read)
  private def openReservation(dir: Dir, name: String): FileChannel = {
    try create(dir, name, PosixCreated.ReadWrite)
    catch {
      case _: FileAlreadyExistsException => existing(dir, name, PosixExisting.ReadWrite)
    }
  }
  private def reservationPrefix(file: FileChannel, expected: Array[Byte]): Int = {
    val size = file.size()
    if (size > expected.length) throw ByteFailure.Binding("oversized file root reservation")
    val prefix = ByteBuffer.allocate(size.toInt)
    while (prefix.hasRemaining) {
      if (file.read(prefix) <= 0) throw ByteFailure.Binding("short file root reservation")
    }
    if (!Arrays.equals(prefix.array(), 0, prefix.capacity(), expected, 0, prefix.capacity()))
      throw ByteFailure.Binding("foreign file root reservation contents")
    prefix.capacity()
  }
  def lockFile(dir: Dir, name: String, mayCreate: Boolean): FileChannel = keyedLockFile(dir, name, mayCreate)._1
  // A lock file's channel with the identity of the inode it is on (the pin's, read before the hand-over).
  def keyedLockFile(dir: Dir, name: String, mayCreate: Boolean): (FileChannel, Physical) = {
    def opened(): (FileChannel, Physical) = existingKeyed(dir, name, PosixExisting.ReadWrite)
    if (!mayCreate) opened()
    else absent(opened()).getOrElse {
      try createKeyed(dir, name, PosixCreated.ReadWrite)
      catch { case _: FileAlreadyExistsException => opened() }
    }
  }
  def writeAll(file: FileChannel, buffer: ByteBuffer, disk: ByteDiskIo): Unit = {
    while (buffer.hasRemaining) {
      if (disk.write(file, buffer) <= 0) throw new IOException("no progress writing a regular file")
    }
  }
  def unlink(dir: Dir, name: String): Unit = { regular(dir, name); dir.unlinkFile(name) }
  def lock(channel: FileChannel, shared: Boolean): Option[FileLock] = {
    val acquired = Option(channel.tryLock(0L, Long.MaxValue, shared))
    acquired.foreach { held =>
      if (held.isShared != shared) {
        held.release()
        throw ByteFailure.Binding("requested file lock mode is unavailable")
      }
    }
    acquired
  }
}

private[files] final class ByteFileRoot private (
    val path: Path, val dir: ByteFileRoot.Dir, val physical: ByteFileRoot.Physical, base: Path, serviceOwner: Int,
    facts: ByteFileRoot.AncestryFacts, val disk: ByteDiskIo
) extends AutoCloseable {
  import ByteFileRoot.*

  private def confirmDirectory(path: Path, opened: Dir): Unit = {
    if (checkAncestry(base, path, serviceOwner, facts) != serviceOwner) throw ByteFailure.Binding("file directory is not service owned")
    val a = named(path)
    requireDirectory(a)
    if (a.identity != opened.stat().identity || a.device != physical.device)
      throw ByteFailure.Binding("file directory was replaced or crossed a filesystem boundary")
  }
  def confirmPath(): Unit = {
    confirmDirectory(path, dir)
    if (ByteFileRoot.physical(path) != physical) throw ByteFailure.Binding("file root was replaced")
  }
  def expectPhysical(binding: RootBinding): Unit = {
    confirmPath()
    if (binding.device != physical.device || binding.inode != physical.inode)
      throw ByteFailure.Binding("file root physical binding mismatch")
  }
  def expectMarker(binding: RootBinding): Unit = {
    expectPhysical(binding)
    val actual = absent(Using.resource(readFile(dir, FileLayout.Marker)) { marker =>
      val bytes = ByteBuffer.allocate(RootBinding.EncodedBytes)
      if (marker.size() != bytes.capacity()) throw ByteFailure.Binding("malformed file root binding")
      while (bytes.hasRemaining) {
        if (marker.read(bytes) <= 0) throw ByteFailure.Binding("short file root binding")
      }
      RootBinding.decode(bytes.array())
    })
    if (!actual.contains(binding)) throw ByteFailure.Binding("file root marker binding mismatch")
  }

  def force(relative: Path, directory: Dir, target: ForceTarget): Unit = {
    confirmPath()
    val location = path.resolve(relative).normalize()
    confirmDirectory(location, directory)
    directory.withForceChannel(disk.force(_, target))
  }
  def createDirectory(parent: Path, directory: Dir, name: String): Unit = {
    confirmPath()
    val at = path.resolve(parent).normalize()
    confirmDirectory(at, directory)
    try directory.mkdir(name)
    catch { case _: FileAlreadyExistsException => () }
  }
  def install(parent: Path, directory: Dir, temporary: String, destination: String): Unit = {
    confirmPath()
    val at = path.resolve(parent).normalize()
    confirmDirectory(at, directory)
    regular(directory, temporary)
    directory.linkNew(temporary, destination)
  }
  def checkChild(relative: Path, opened: Dir): Unit = confirmDirectory(path.resolve(relative), opened)

  private def reservation(binding: RootBinding): String = ReservationPrefix + HexFormat.of().formatHex(binding.encode)
  // A bounded listing through a fresh open of the held root: more than MaxRootEntries, or a name that does not decode
  // exactly, is a binding refusal here (where a serving check latches it), never an I/O failure or a prefix.
  private def names(): Set[String] =
    try dir.entries(MaxRootEntries).toSet
    catch {
      case _: PosixListOverflow | _: PosixUndecodableName => throw ByteFailure.Binding("unexpected entries in file root")
    }
  private def requireKnownEntries(found: Set[String], permitted: Set[String]): Unit = {
    if (!found.subsetOf(permitted + FileLayout.Objects)) throw ByteFailure.Binding("unexpected entries in file root")
    found.iterator.filterNot(_ == FileLayout.Objects).foreach(name => regular(dir, name))
    if (found(FileLayout.Objects)) requireDirectory(attributes(dir, FileLayout.Objects))
  }
  def checkAdoptable(binding: RootBinding): Unit = {
    expectPhysical(binding)
    val namesHere = names()
    val reserved = reservation(binding)
    if (namesHere(FileLayout.Marker)) {
      expectMarker(binding)
      requireKnownEntries(namesHere, FixedFiles + reserved)
    } else {
      if (namesHere(FileLayout.Objects) && !namesHere(reserved))
        throw ByteFailure.Binding("file root has objects without an adoption reservation")
      requireKnownEntries(namesHere, Set(FileLayout.ServiceLock, reserved))
    }
    if (namesHere(reserved) && namesHere(FileLayout.Objects)) {
      Using.resource(child(dir, FileLayout.Objects)) { objects =>
        objects.listing(0) match {
          case PosixListing.Complete(_) => ()
          case PosixListing.Exceeds(_) => throw ByteFailure.Binding("an unfinished adoption cannot contain objects")
        }
      }
    }
  }
  def checkServing(binding: RootBinding): Unit = {
    expectMarker(binding)
    requireKnownEntries(names(), FixedFiles)
  }
  // Only a transfer role supplies a stamp. A copied marker has identical bytes, but not the
  // no-follow file key of the permanent marker. Do not open a possible alias of the lock.
  private var transferKeys = Option.empty[(Physical,Physical)]
  def checkTransfer(binding: RootBinding, allowed: Option[Sha256]): Boolean = {
    expectPhysical(binding)
    val service = path.resolve(FileLayout.ServiceLock)
    if (!absent(disk.linkCount(service)).contains(1))
      throw ByteFailure.Binding("expected an unaliased service lock")
    val here = names()
    val name = allowed.map(stampName)
    if (!Set(FileLayout.ServiceLock, FileLayout.Marker, FileLayout.Objects).subsetOf(here))
      throw ByteFailure.Binding("incomplete transfer root")
    requireKnownEntries(here, FixedFiles ++ name)
    val markerKey = regularKey(dir, FileLayout.Marker)
    val lockKey = regularKey(dir,FileLayout.ServiceLock)
    if (lockKey == markerKey) throw ByteFailure.Binding("service lock aliases the binding marker")
    val keys = lockKey -> markerKey
    if (transferKeys.exists(_ != keys)) throw ByteFailure.Binding("transfer root entries replaced")
    transferKeys = Some(keys)
    val present = name.filter(here)
    if (present.exists(regularKey(dir, _) != markerKey)) throw ByteFailure.Binding("different hand-off inode")
    expectMarker(binding)
    present.nonEmpty
  }
  private def stampName(digest: Sha256): String = ".handoff-v1-" + digest.hex
  def publish(binding: RootBinding, digest: Sha256): Unit = {
    val allowed = Some(digest)
    if (!checkTransfer(binding,allowed)) {
      disk.point(DiskPoint.BeforeInstall)
      install(dot,dir,FileLayout.Marker,stampName(digest))
      disk.point(DiskPoint.AfterInstall)
    }
    def confirmed(): Unit = if (!checkTransfer(binding,allowed)) throw ByteFailure.Binding("hand-off link missing")
    confirmed()
    Using.resource(readFile(dir,FileLayout.Marker))(disk.force(_,ForceTarget.Marker))
    force(dot,dir,ForceTarget.Root)
    confirmed()
  }
  def adopt(binding: RootBinding): Unit = {
    checkAdoptable(binding)
    val reserved = reservation(binding)
    val markerPresent = absent(regular(dir, FileLayout.Marker)).isDefined
    val encoded = binding.encode
    if (!markerPresent) {
      Using.resource(openReservation(dir, reserved)) { marker =>
        val prefix = reservationPrefix(marker, encoded)
        force(dot, dir, ForceTarget.Root)
        disk.point(DiskPoint.ReservationReady)
        writeAll(marker, ByteBuffer.wrap(encoded, prefix, encoded.length - prefix), disk)
        disk.force(marker, ForceTarget.Marker)
      }
      createDirectory(dot, dir, FileLayout.Objects)
      Using.resource(child(dir, FileLayout.Objects))(force(Path.of(FileLayout.Objects), _, ForceTarget.Objects))
      force(dot, dir, ForceTarget.Root)
      install(dot, dir, reserved, FileLayout.Marker)
      disk.point(DiskPoint.MarkerLinked)
    } else {
      Using.resource(child(dir, FileLayout.Objects))(checkChild(Path.of(FileLayout.Objects), _))
      absent(Using.resource(readFile(dir, reserved)) { pending =>
        if (reservationPrefix(pending, encoded) != encoded.length)
          throw ByteFailure.Binding("incomplete reservation for linked file root marker")
      })
    }
    // The marker must be durable before removing the evidence of unfinished adoption.
    force(dot, dir, ForceTarget.Root)
    absent(unlink(dir, reserved))
    force(dot, dir, ForceTarget.Root)
  }

  def close(): Unit = dir.close()
}
