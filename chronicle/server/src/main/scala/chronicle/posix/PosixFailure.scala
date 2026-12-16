package chronicle.posix

import java.io.IOException
import java.nio.file.{FileAlreadyExistsException, NoSuchFileException}
import manure.storage.NativeFailure

/* The typed failures of the wrapper. Each is told by its class; the bridge's NativeFailure (errno and fixed operation
 * label) is the cause wherever the failure came from the bridge, and every other NativeFailure is thrown unchanged as an
 * operational failure. No message is parsed, and none carries a name or a path. */

/** The name is absent from the held directory (ENOENT of statAt, openDirectory, unlink, rename or linkNew's source, or
  * of openRootSearch's walk); for openFile only after a restat under the same live parent also answered ENOENT. */
private[chronicle] final class PosixMissing(val failure: NativeFailure)
    extends NoSuchFileException(null, null, s"${failure.operation()} found no entry (errno ${failure.errno()})") {
  initCause(failure)
}

/** The destination name exists, of any type (EEXIST of mkdir, createFile or linkNew); nothing was replaced. */
private[chronicle] final class PosixExists(val failure: NativeFailure)
    extends FileAlreadyExistsException(null, null, s"${failure.operation()} found an existing entry (errno ${failure.errno()})") {
  initCause(failure)
}

/** openFile answered ENOENT, but the name is present under the same live parent, or its restat failed otherwise (that
  * failure is suppressed here): the child's absence is NOT established. `failure` is openFile's own. */
private[chronicle] final class PosixAbsenceUnconfirmed(val failure: NativeFailure)
    extends IOException(s"${failure.operation()} failed (errno ${failure.errno()}) on an entry whose absence is unconfirmed", failure)

/** A complete listing was asked with at most `cap` entries and the directory has more (EOVERFLOW of entries). */
private[chronicle] final class PosixListOverflow(val cap: Int, val failure: NativeFailure)
    extends IOException(s"the directory has more than $cap entries", failure)

/** A name read from the directory does not decode exactly in the file system's name encoding: a layout refusal. The
  * listing or scan that met it is abandoned; no name is skipped or repaired. */
private[chronicle] final class PosixUndecodableName(val operation: String)
    extends IOException(s"$operation met a name that does not decode exactly")

/** A name or path given by the caller was refused before any native call: empty, ".", "..", a slash, NUL, not exactly
  * encodable, or (a path) not absolute, not normalized or not of the default file system. */
private[chronicle] final class PosixInvalidName(reason: String) extends IOException(reason)

/** The handle was closed (by its owner, or as part of an abandoned scan or a consumed pin); nothing was done. */
private[chronicle] final class PosixClosed() extends IOException("the descriptor is closed")

/** The JDK did not open the held descriptor's /proc/self/fd entry. Never a statement about the child's name; the held
  * descriptor was closed and no channel exists. The JDK's failure is the cause. */
private[chronicle] final class PosixReopenFailed(cause: IOException)
    extends IOException("the held descriptor did not reopen through /proc/self/fd", cause)

/** A held inode is not the one the caller expected (compared by device and inode number). */
private[chronicle] final class PosixIdentityMismatch() extends IOException("the held inode is not the expected one")

private[posix] object PosixFailure {
  // Linux errno values (identical on x86_64 and aarch64).
  val ENOENT = 2
  val EACCES = 13
  val EEXIST = 17
  val ENOTDIR = 20
  val EISDIR = 21
  val EINVAL = 22
  val ELOOP = 40
  val EOVERFLOW = 75

  /** ENOENT of `body` is absence of the name. */
  def missing[A](body: => A): A = try body catch {
    case f: NativeFailure if f.errno() == ENOENT => throw new PosixMissing(f)
  }
  /** EEXIST of `body` is an existing destination. */
  def exists[A](body: => A): A = try body catch {
    case f: NativeFailure if f.errno() == EEXIST => throw new PosixExists(f)
  }
}
