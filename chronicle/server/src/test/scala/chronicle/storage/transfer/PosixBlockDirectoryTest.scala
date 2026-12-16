package chronicle.storage.transfer

import chronicle.PostgresTransferBlockDirectory
import chronicle.posix.{PosixPrerequisite, PosixProvider, PosixUnavailable}
import Manifest.*
import chronicle.PostgresTransferBlockSeam.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The exporter's private block directory on the POSIX bridge (chronicle.posix): the typed first use of the bridge at
  * the base, the lock never reopened by its holder, refused lock admissions that leave nothing held, and a namespace
  * name that does not decode. Leaks are judged by the descriptors of this process that refer to the case's own
  * directory, never by the process's whole count. */
final class PosixBlockDirectoryTest extends munit.FunSuite {
  import BlockDirectoryFixture.*
  import PosixBlockDirectoryChild.Outcome

  private def refuses(code: Refusal)(act: => Any): Unit = assertEquals(intercept[TransferFailure](act).code,code)
  private val NoFollow = LinkOption.NOFOLLOW_LINKS
  private val witness = Disabled(frozen.request.id,frozen.request.successor,Fixtures.id(70))
  private val disabled = TargetStanding.Disabled(witness)
  private val decision = TransferTerminal.Cancelled(ClosedCancellation(NegativeDecision(Cancelling(frozen,Fixtures.id(71)),witness),None))
  private def matchingCleanup(dir: Directory): Unit = dir.cleanup(SourceStanding.Active(frozen.header.archive),disabled)
  private def publish(dir: Directory,rows: Vector[Record],fields: Vector[PreparedField]): Unit = {
    val p = parent(rows,false,fields)
    dir.record(Kind.Profile,None,bounds,p); dir.compare(Kind.Profile,None,bounds,p.read.page); dir.publish()
  }
  private def privateFile(path: Path,bytes: Array[Byte]): Unit = {
    Files.createFile(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
    Files.write(path,bytes)
  }
  private def inode(path: Path): AnyRef = Files.readAttributes(path,classOf[java.nio.file.attribute.BasicFileAttributes],NoFollow).fileKey()
  /** Every entry of `base` (not followed) with its inode, mode and, for a regular file, its bytes. */
  private def snapshot(base: Path): Map[String,(AnyRef,Int,Vector[Byte])] =
    Using.resource(Files.list(base))(_.iterator().asScala.toVector).map { p =>
      val mode = Files.getAttribute(p,"unix:mode",NoFollow).asInstanceOf[Integer].intValue
      val bytes = if (Files.isRegularFile(p,NoFollow)) Files.readAllBytes(p).toVector else Vector.empty
      p.getFileName.toString -> (inode(p),mode,bytes)
    }.toMap
  /** The descriptors of this process whose target is `base` or under it. */
  private def descriptorsUnder(base: Path): Vector[String] = {
    val prefix = base.toString + "/"
    Using.resource(Files.list(Path.of("/proc/self/fd")))(_.iterator().asScala.toVector).flatMap { fd =>
      try Some(Files.readSymbolicLink(fd).toString) catch { case _: java.nio.file.NoSuchFileException => None }
    }.filter(t => t == base.toString || t.startsWith(prefix))
  }
  private def noDescriptors(base: Path): Unit = assertEquals(descriptorsUnder(base),Vector.empty[String])

  /** A child JVM with this test classpath and `library` as its CHRONICLE_POSIX_LIBRARY (None: unset) opens each base in
    * turn; its outcomes, in order. */
  private def child(library: Option[String],bases: Path*): Vector[Outcome] = {
    val classpath = getClass.getClassLoader match {
      case loader: java.net.URLClassLoader => loader.getURLs.map(u => Path.of(u.toURI).toString).mkString(java.io.File.pathSeparator)
      case _ => System.getProperty("java.class.path")
    }
    val builder = new ProcessBuilder((Vector(Path.of(System.getProperty("java.home"),"bin","java").toString,"-cp",classpath,
      "chronicle.storage.transfer.PosixBlockDirectoryChild") ++ bases.map(_.toString))*)
      .redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null"))).redirectError(ProcessBuilder.Redirect.INHERIT)
    library.fold(builder.environment().remove("CHRONICLE_POSIX_LIBRARY"))(builder.environment().put("CHRONICLE_POSIX_LIBRARY",_))
    val fork = builder.start()
    try {
      val lines = new String(fork.getInputStream.readAllBytes(),UTF_8).linesIterator.toVector
      assert(fork.waitFor(30,TimeUnit.SECONDS),"the child JVM did not finish")
      assertEquals(fork.exitValue(),0,s"the child JVM's exit status (it printed $lines)")
      lines.map(Outcome.parse)
    } finally if (fork.isAlive) fork.destroyForcibly()
  }

  test("without a usable bridge the first use is the typed layout refusal at the base in a fresh JVM; nothing changes, the control opens") {
    base { empty => base { prepared => base { elsewhere =>
      val unusable = elsewhere.resolve("libmanure_posix.so")
      Files.write(unusable,"not a shared object".getBytes(UTF_8))
      Using.resource(open(prepared))(_ => ())
      val before = snapshot(prepared)
      assertEquals(before.keySet,Set("lock","coverage"))
      // Refused, typed, at the first use; a second attempt in the same JVM is again the layout refusal, not SourceBusy:
      // the first released its claim on the base.
      assertEquals(child(None,empty,prepared),Vector.fill(2)(Outcome.Unavailable(PosixPrerequisite.Unset)))
      assertEquals(snapshot(empty).keySet,Set.empty[String]); assertEquals(snapshot(prepared),before)
      assertEquals(child(Some(unusable.toString),empty,prepared),Vector.fill(2)(Outcome.Unavailable(PosixPrerequisite.Unloadable)))
      assertEquals(snapshot(empty).keySet,Set.empty[String]); assertEquals(snapshot(prepared),before)
      // The control: the same directory, the working library this JVM was given.
      assert(sys.env.contains("CHRONICLE_POSIX_LIBRARY"),"the test JVM runs with the working bridge library")
      assertEquals(child(sys.env.get("CHRONICLE_POSIX_LIBRARY"),prepared),Vector(Outcome.Opened))
      assertEquals(snapshot(prepared),before)
    }}}
  }
}

/** The child JVM of [[PosixBlockDirectoryTest]]: opens and closes each base given, one line of outcome per base. After a
  * layout refusal it asks the provider whether the bridge is unavailable, and tries the same base once more. */
object PosixBlockDirectoryChild {
  enum Outcome {
    case Opened
    case Busy
    case Unavailable(prerequisite: PosixPrerequisite)
    case Other(text: String)
  }
  object Outcome {
    def parse(line: String): Outcome = line.split(' ').toVector match {
      case Vector("opened") => Opened
      case Vector("busy") => Busy
      case Vector("unavailable",p,"again-layout") => Unavailable(PosixPrerequisite.valueOf(p))
      case _ => Other(line)
    }
  }

  /** Acts on the directory `dir` through the bridge itself, on a descriptor of its own (the only way to spell a name the
    * JDK cannot). */
  def plant(dir: Path)(act: (manure.storage.PosixNative,Int) => Unit): Unit = {
    val bridge = PosixProvider.bridge()
    val at = bridge.openRootSearch(dir.toString.getBytes(UTF_8))
    try act(bridge,at) finally bridge.close(at)
  }

  private def attempt(base: Path): Either[Refusal,Unit] =
    try Right(Using.resource(BlockDirectoryFixture.open(base))(_ => ())) catch { case e: TransferFailure => Left(e.code) }

  def main(args: Array[String]): Unit = args.foreach { arg =>
    val base = Path.of(arg)
    val line = attempt(base) match {
      case Right(()) => "opened"
      case Left(Refusal.SourceBusy) => "busy"
      case Left(Refusal.SourceLayout) =>
        val unavailable = try { PosixProvider.bridge(); None } catch { case e: PosixUnavailable => Some(e.prerequisite) }
        (unavailable,attempt(base)) match {
          case (Some(p),Left(Refusal.SourceLayout)) => s"unavailable $p again-layout"
          case (p,again) => s"layout unavailable=$p again=$again"
        }
      case Left(other) => s"refused $other"
    }
    println(line)
  }
}
