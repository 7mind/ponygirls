package chronicle.posix

import java.io.IOException
import java.nio.charset.StandardCharsets.US_ASCII
import java.nio.file.{Files, InvalidPathException, Path}
import manure.storage.{NativeFailure, PosixNative}
import org.graalvm.nativeimage.ImageInfo

/** Why the primitive POSIX bridge was not given out, one case each. An entrance that uses the bridge translates the case
  * into a failure of its own; the provider prints and exits nothing. */
private[chronicle] enum PosixPrerequisite extends java.lang.Enum[PosixPrerequisite] {
  /** On the JVM: CHRONICLE_POSIX_LIBRARY is not set. */
  case Unset
  /** On the JVM: the variable does not name an absolute path. */
  case Relative
  /** On the JVM: nothing is at the named path. */
  case Missing
  /** On the JVM: the named file does not load as the bridge (the JDK's System.load, or the bridge's own check, failed),
    * or the JVM denies native access. */
  case Unloadable
  /** A linkage witness did not answer as the bridge's contract says (an earlier library without the newer methods), or
    * the image does not link the bridge. */
  case Unlinked
}

/** The typed refusal of the provider: `prerequisite` is the case; the message and the cause are for a person. */
private[chronicle] final class PosixUnavailable(val prerequisite: PosixPrerequisite, detail: String, cause: Throwable)
    extends RuntimeException(s"the POSIX bridge is unavailable: $prerequisite ($detail)", cause)

/** The one place Chronicle obtains the primitive POSIX JNI bridge (shared/posix-jni), on its first use and never before:
  * initializing this object does nothing native, and no start, configuration or store asks for it.
  *
  * The static image takes the bridge its build linked (`PosixNative.linked()`, nix/pkg/chronicle/posix-link.nix):
  * `ImageInfo.inImageCode()` is a constant of the image build, so the JVM branch is not in the executable and the image
  * reads no environment variable for the bridge. The JVM takes exactly the shared library that CHRONICLE_POSIX_LIBRARY
  * names by an absolute path (`PosixNative.shared(path)`): no default, no search, no other variable, and neither mode
  * ever stands in for the other.
  *
  * Before the bridge is given out its five linkage witnesses must answer as the bridge's contract says, each failing
  * with its own label and errno: stat, statAt, linkNew and readEntries on descriptor -1 with EBADF (checked before any
  * system call), openRootSearch on a relative path with EINVAL (checked before any open). None opens or changes
  * anything; the bridge's own check() is a no-op and proves nothing of the newer methods. The outcome of the first
  * acquisition, the bridge or the refusal, is the answer to every later one. Errors of the VM other than an unsatisfied
  * link pass through. */
private[chronicle] object PosixProvider {
  private final case class Refusal(prerequisite: PosixPrerequisite, detail: String, cause: Throwable)
  // Linux x86_64 errno values of the witnesses.
  private val EBADF = 9
  private val EINVAL = 22
  private var outcome: Option[Either[Refusal, PosixNative]] = None

  /** The bridge, acquired on the first call; a refusal throws PosixUnavailable. */
  def bridge(): PosixNative = {
    val acquired = synchronized {
      if (outcome.isEmpty) outcome = Some(acquire())
      outcome.get
    }
    acquired match {
      case Right(bridge) => bridge
      case Left(refusal) => throw new PosixUnavailable(refusal.prerequisite, refusal.detail, refusal.cause)
    }
  }

  private def acquire(): Either[Refusal, PosixNative] =
    (if (ImageInfo.inImageCode()) linked() else library()).flatMap(witnessed)

  private def linked(): Either[Refusal, PosixNative] =
    try Right(PosixNative.linked())
    catch {
      case e: UnsatisfiedLinkError => Left(Refusal(PosixPrerequisite.Unlinked, "the image does not link the bridge", e))
      case e: IOException => Left(Refusal(PosixPrerequisite.Unlinked, "the linked bridge's check failed", e))
    }

  private def library(): Either[Refusal, PosixNative] = sys.env.get("CHRONICLE_POSIX_LIBRARY") match {
    case None => Left(Refusal(PosixPrerequisite.Unset, "CHRONICLE_POSIX_LIBRARY is not set", null))
    case Some(named) =>
      (try Right(Path.of(named)) catch { case e: InvalidPathException => Left(e) }) match {
        case Left(e) => Left(Refusal(PosixPrerequisite.Unloadable, s"'$named' is not a path of this file system", e))
        case Right(path) if !path.isAbsolute => Left(Refusal(PosixPrerequisite.Relative, s"'$named' is not absolute", null))
        case Right(path) if Files.notExists(path) => Left(Refusal(PosixPrerequisite.Missing, s"nothing is at '$named'", null))
        case Right(_) =>
          try Right(PosixNative.shared(named))
          catch {
            case e: UnsatisfiedLinkError => Left(Refusal(PosixPrerequisite.Unloadable, s"'$named' does not load as the bridge", e))
            case e: IOException => Left(Refusal(PosixPrerequisite.Unloadable, s"the check of '$named' failed", e))
            case e: IllegalCallerException => Left(Refusal(PosixPrerequisite.Unloadable, "this JVM denies native access", e))
          }
      }
  }

  private def witnessed(bridge: PosixNative): Either[Refusal, PosixNative] = {
    def ascii(text: String) = text.getBytes(US_ASCII)
    val witnesses = Iterator[(String, Int, () => Any)](
      ("stat", EBADF, () => bridge.stat(-1)),
      ("statAt", EBADF, () => bridge.statAt(-1, ascii("name"))),
      ("linkNew", EBADF, () => bridge.linkNew(-1, ascii("name"), ascii("other"))),
      ("readEntries", EBADF, () => bridge.readEntries(-1, 4096)),
      ("openRootSearch", EINVAL, () => bridge.openRootSearch(ascii("relative"))))
    witnesses.flatMap((label, errno, call) => witness(label, errno, call)).nextOption().toLeft(bridge)
  }

  private def witness(label: String, errno: Int, call: () => Any): Option[Refusal] =
    try {
      call()
      Some(Refusal(PosixPrerequisite.Unlinked, s"$label answered instead of failing with errno $errno", null))
    } catch {
      case f: NativeFailure if f.errno() == errno && f.operation() == label => None
      case f: NativeFailure =>
        Some(Refusal(PosixPrerequisite.Unlinked, s"$label failed with errno ${f.errno()} of ${f.operation()}, not errno $errno", f))
      case e: UnsatisfiedLinkError => Some(Refusal(PosixPrerequisite.Unlinked, s"$label is not linked", e))
    }
}
