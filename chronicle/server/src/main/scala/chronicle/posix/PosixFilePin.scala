package chronicle.posix

import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.{OpenOption, Path}
import manure.storage.PosixNative

/** A regular file the bridge opened and pinned (by `openFile` or the exclusive `createFile` of a [[PosixDirectory]]),
  * owned until `channel()` or `close()`. `stat()` gives the pinned inode's facts for the caller's policy and identity
  * checks BEFORE any byte is read or written.
  *
  * `channel()` hands out the JDK's own FileChannel on the pinned inode: the JDK opens `/proc/self/fd/<n>` of the held
  * descriptor (the magic link is followed; it is the only link that is) with exactly the access chosen at the pin's
  * open, without creation or truncation, and the bridge's descriptor is closed BEFORE the channel is returned, so before
  * any `tryLock` on it. A Linux classic record lock is dropped when its process closes ANY descriptor of the locked
  * inode: a caller must not pin a file whose lock it holds, and nothing here reopens a file on its own. If the reopen or
  * the bridge's close fails, no channel escapes. After `channel()` the pin is consumed; `close()` is then a no-op.
  *
  * The reopen relies on a genuine procfs at /proc (the bridge's `openFile` verified it for its own reopen; `createFile`
  * did not); a privileged remount of /proc is outside the model. */
private[chronicle] final class PosixFilePin private[posix] (
    bridge: PosixNative, private[posix] val descriptor: PosixDescriptor, options: Seq[OpenOption]
) extends AutoCloseable {
  /** The pinned inode's facts (fstat of the held descriptor). */
  def stat(): PosixStat = descriptor.use(number => PosixStat.of(bridge.stat(number)))

  /** The JDK's FileChannel on the pinned inode; consumes the pin. */
  def channel(): FileChannel = channelWith((path, options) => FileChannel.open(path, options*))

  /** `channel()` with the JDK's open replaced, for a test that induces a failing reopen (the real open of a path it
    * chooses, after a change it makes). */
  private[posix] def channelWith(open: (Path, Seq[OpenOption]) => FileChannel): FileChannel =
    descriptor.consume(number => PosixFilePin.reopen(number, options, open))

  def close(): Unit = descriptor.close()
}

private[posix] object PosixFilePin {
  def procEntry(number: Int): Path = Path.of("/proc/self/fd/" + number)

  /** The JDK's open of the held number's proc entry; its I/O failure is [[PosixReopenFailed]], never an absence. */
  def reopen[A](number: Int, options: Seq[OpenOption], open: (Path, Seq[OpenOption]) => A): A =
    try open(procEntry(number), options) catch { case e: IOException => throw new PosixReopenFailed(e) }
}
