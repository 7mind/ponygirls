package chronicle.posix

import java.nio.channels.FileChannel
import java.nio.file.{Path, StandardOpenOption}
import manure.storage.{NativeFailure, PosixNative}
import scala.util.control.NonFatal

/** A directory held by a descriptor of the primitive POSIX bridge (shared/posix-jni), owned by this object from the
  * instant the bridge's open returned until `close()`. Names and directories go through the bridge, relative to this
  * held directory and never followed; bytes and locks stay on the JDK's FileChannel, opened on a descriptor the bridge
  * pinned ([[PosixFilePin]]). The wrapper holds no policy: owners, modes, mounts, ancestry, locks, adoption and terminal
  * rules stay with its callers, and so do their path-named JDK observations.
  *
  * Ownership: every descriptor this class opens is owned by the object it returns (a child directory, a scan, a file
  * pin), independently of this one: closing the parent closes none of them, and closing one of them leaves the parent
  * open. Uses of one handle run concurrently and never wait for each other; its close waits for the uses in flight
  * ([[PosixDescriptor]]), after it every use fails with [[PosixClosed]], and no number is ever acted on again. A failure releases every descriptor acquired by the failing call and throws the first
  * failure. No mutation is repeated after a failure that may have taken effect.
  *
  * Names are single components, given and returned as Strings that stand exactly for their raw bytes
  * ([[PosixNames]]); an invalid name is refused with [[PosixInvalidName]] before any native call. Failures are typed
  * ([[PosixFailure]]): absence, an existing destination, a listing overflow, an undecodable name and the unconfirmed
  * absence of openFile each have a class; any other errno is the bridge's NativeFailure itself. A prerequisite refusal
  * of the provider ([[PosixUnavailable]]) passes through unchanged. */
private[chronicle] final class PosixDirectory private[posix] (
    private[posix] val bridge: PosixNative, private[posix] val descriptor: PosixDescriptor
) extends AutoCloseable {
  import PosixFailure.*

  /** The held directory's own facts (fstat). */
  def stat(): PosixStat = descriptor.use(number => PosixStat.of(bridge.stat(number)))

  /** The facts of `name` in this directory, not followed (a symlink's own inode; a FIFO is not opened). No child
    * descriptor is opened, so no lock of this process is touched. Absence is [[PosixMissing]]. */
  def statAt(name: String): PosixStat = {
    val raw = PosixNames.leaf(name)
    descriptor.use(number => missing(PosixStat.of(bridge.statAt(number, raw))))
  }

  /** The directory `name`, opened readable and not followed (a symlink fails with the bridge's errno). Absence is
    * [[PosixMissing]]. */
  def child(name: String): PosixDirectory = {
    val raw = PosixNames.leaf(name)
    descriptor.use(number => PosixDescriptor.adopt(bridge)(missing(bridge.openDirectory(number, raw)))(new PosixDirectory(bridge, _)))
  }

  /** Creates the directory `name` (mode 0700 before the umask) in this directory; an existing entry of any type is
    * [[PosixExists]] and is left as it was. */
  def mkdir(name: String): Unit = {
    val raw = PosixNames.leaf(name)
    descriptor.use(number => exists(bridge.mkdir(number, raw)))
  }

  /** A second name `destination` for the entry `source` of this directory, never replacing: an existing destination of
    * any type is [[PosixExists]] and source, destination and every other entry are left as they were. A symlink
    * source is linked itself. An absent source is [[PosixMissing]]. Not retried. */
  def linkNew(source: String, destination: String): Unit = {
    val (from, to) = (PosixNames.leaf(source), PosixNames.leaf(destination))
    descriptor.use(number => missing(exists(bridge.linkNew(number, from, to))))
  }

  /** Renames `source` to `destination` within this directory, atomically replacing an existing destination. An absent
    * source is [[PosixMissing]]. */
  def rename(source: String, destination: String): Unit = {
    val (from, to) = (PosixNames.leaf(source), PosixNames.leaf(destination))
    descriptor.use(number => missing(bridge.move(number, from, number, to)))
  }

  /** Removes the non-directory entry `name` (a directory fails with the bridge's EISDIR). Absence is [[PosixMissing]]. */
  def unlinkFile(name: String): Unit = unlink(name, directory = false)

  /** Removes the empty directory `name` (a non-directory fails with ENOTDIR). Absence is [[PosixMissing]]. */
  def unlinkDirectory(name: String): Unit = unlink(name, directory = true)

  private def unlink(name: String, directory: Boolean): Unit = {
    val raw = PosixNames.leaf(name)
    descriptor.use(number => missing(bridge.unlink(number, raw, directory)))
  }

  /** Pins the existing regular file `name` (the bridge refuses a symlink, a FIFO or a directory before any I/O open) for
    * a channel of exactly `access`. If the bridge answers ENOENT, the name is stat'ed again under this same live
    * directory: only ENOENT there is [[PosixMissing]]; a present name, or a restat that failed otherwise, is
    * [[PosixAbsenceUnconfirmed]] with openFile's failure as its cause. */
  def openFile(name: String, access: PosixExisting): PosixFilePin = openFileWith(name, access)(bridge.openFile)

  /** `openFile` with the bridge's open replaced, for a test that induces a failing open; the restat is the real one. */
  private[posix] def openFileWith(name: String, access: PosixExisting)(open: (Int, Array[Byte], Boolean) => Int): PosixFilePin = {
    val raw = PosixNames.leaf(name)
    descriptor.use { number =>
      def opened: Int = try open(number, raw, access.writable) catch {
        case f: NativeFailure if f.errno() == ENOENT => throw absence(number, raw, f)
      }
      PosixDescriptor.adopt(bridge)(opened)(new PosixFilePin(bridge, _, access.options))
    }
  }

  private def absence(number: Int, raw: Array[Byte], primary: NativeFailure): Exception =
    try {
      bridge.statAt(number, raw)
      new PosixAbsenceUnconfirmed(primary)
    } catch {
      case f: NativeFailure if f.errno() == ENOENT =>
        val absent = new PosixMissing(primary)
        absent.addSuppressed(f)
        absent
      case NonFatal(e) =>
        val unconfirmed = new PosixAbsenceUnconfirmed(primary)
        unconfirmed.addSuppressed(e)
        unconfirmed
    }

  /** Creates and pins the regular file `name` exclusively (mode 0600 before the umask, never following, never opening
    * an existing entry) for a channel of exactly `access`. An existing entry of any type is [[PosixExists]]. */
  def createFile(name: String, access: PosixCreated): PosixFilePin = {
    val raw = PosixNames.leaf(name)
    descriptor.use(number => PosixDescriptor.adopt(bridge)(exists(bridge.createFile(number, raw)))(new PosixFilePin(bridge, _, access.options)))
  }

  /** Every name of this directory if it has at most `cap` entries ("." and ".." excluded), read through a new open of
    * its own (this directory's offset is not used); more is [[PosixListOverflow]] (EOVERFLOW). A name that does not
    * decode is [[PosixUndecodableName]]. */
  def entries(cap: Int): Vector[String] = listed(cap) match {
    case Right(names) => names
    case Left(overflow) => throw new PosixListOverflow(cap, overflow)
  }

  /** The bounded prefix question: every name if there are at most `cap`, else `Exceeds(cap)`, which is an answer and not
    * a failure (for an emptiness test `cap` is 0; for "only this one name" it is 1). */
  def listing(cap: Int): PosixListing = listed(cap) match {
    case Right(names) => PosixListing.Complete(names)
    case Left(_) => PosixListing.Exceeds(cap)
  }

  private def listed(cap: Int): Either[NativeFailure, Vector[String]] = {
    if (cap < 0) throw new IllegalArgumentException("a listing cap is not negative")
    descriptor.use { number =>
      val raw = try Right(bridge.entries(number, cap)) catch {
        case f: NativeFailure if f.errno() == EOVERFLOW => Left(f)
      }
      raw.map(_.iterator.map(PosixNames.decode(_, "entries")).toVector)
    }
  }

  /** A continuing scan of the directory `name`, opened readable and not followed for this scan alone; the scan owns it.
    * `budget` is the byte size of one batch, at least [[PosixScan.MinimumBudget]]. Absence is [[PosixMissing]]. */
  def scan(name: String, budget: Int): PosixScan = {
    if (budget < PosixScan.MinimumBudget) throw new IllegalArgumentException("a scan budget below one legal record")
    val opened = child(name)
    try new PosixScan(opened, budget) catch { case e: Throwable => opened.closeAfter(e); throw e }
  }

  /** One batch of this directory's own description (for its [[PosixScan]] only). */
  private[posix] def readEntries(budget: Int): Array[Array[Byte]] = descriptor.use(number => bridge.readEntries(number, budget))

  /** Lends `use` a real read-only FileChannel on this held directory (the JDK's open of its /proc/self/fd entry), for
    * a force; the channel is closed when `use` returns, and this directory stays open and usable. While the channel is
    * lent, other uses of this directory (from any thread) run as usual; a close from another thread waits until `use`
    * returns, and a close from within `use` takes effect when it returns. A failing reopen is [[PosixReopenFailed]]. */
  def withForceChannel[A](use: FileChannel => A): A = descriptor.use { number =>
    val channel = PosixFilePin.reopen(number, Seq(StandardOpenOption.READ), (path, options) => FileChannel.open(path, options*))
    val result = try use(channel) catch { case e: Throwable => PosixDescriptor.closeAfter(channel, e); throw e }
    channel.close()
    result
  }

  def close(): Unit = descriptor.close()

  private[posix] def closeAfter(primary: Throwable): Unit = descriptor.closeAfter(primary)
}

private[chronicle] object PosixDirectory {
  /** The absolute, normalized directory `path` of the default file system ("/" included): "/" and every ancestor are
    * opened search-only and not followed (a symlinked component fails), and the final directory is opened readable
    * and returned. A missing component is [[PosixMissing]]; an unreadable final directory or a symlinked component is
    * the bridge's NativeFailure. The bridge is the provider's (PosixProvider.bridge()), acquired on this first use;
    * its refusal [[PosixUnavailable]] is thrown unchanged. */
  def openRootSearch(path: Path): PosixDirectory = {
    val raw = PosixNames.absolute(path)
    val bridge = PosixProvider.bridge()
    PosixDescriptor.adopt(bridge)(PosixFailure.missing(bridge.openRootSearch(raw)))(new PosixDirectory(bridge, _))
  }
}
