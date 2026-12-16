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
  private def names(base: Path): Set[String] = Using.resource(Files.list(base))(_.iterator().asScala.map(_.getFileName.toString).toSet)
  /** Every entry of `base` (not followed) with its inode, mode and, for a regular file, its bytes (it opens them: never
    * while this process holds the base's lock). */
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

  test("the holder never reopens its lock: an independent process stays refused through every step until the close") {
    base { path =>
      val (dir,storage) = PostgresTransferBlockDirectory.openTogether(path,frozen,kinds)
      def stillHeld(step: String): Unit = assertEquals(child(sys.env.get("CHRONICLE_POSIX_LIBRARY"),path),Vector(Outcome.Busy),step)
      Using.resource(dir) { d =>
        val fs = storage()
        fs.replace("partition","pending")(())(c => { c.write(java.nio.ByteBuffer.wrap(Array[Byte](4,7,9))); () })
        val (row,field) = blocked("held",BlockBytes+13L)
        publish(d,Vector(row),Vector(field))
        assert(d.seek(None).exists(_.entry == field.entry))
        assertEquals(d.prepareStep(),DirectoryState.Published)
        stillHeld("after recording, publishing and serving")
        matchingCleanup(d)
        // Names only: reading the lock's bytes here would open (and close) it in the holder's own process.
        assertEquals(names(path),Set("lock"))
        stillHeld("after the terminal cleanup on the same handle")
      }
      noDescriptors(path)
      assertEquals(child(sys.env.get("CHRONICLE_POSIX_LIBRARY"),path),Vector(Outcome.Opened))
    }
  }

  /** Each plant at (or instead of) the lock is refused as layout before any scratch is made; the plant survives, no
    * descriptor of the case stays open, and once it is taken away the same base is acquirable (no claim was kept). */
  private val plants: Vector[(String,Path => Unit)] = Vector(
    "a FIFO" -> { path => assertEquals(new ProcessBuilder("mkfifo",path.resolve("lock").toString).inheritIO().start().waitFor(),0) },
    "a hard-linked lock" -> { path => privateFile(path.resolve("lock"),Array.emptyByteArray); Files.createLink(path.resolve("alias"),path.resolve("lock")) },
    "a lock readable by others" -> { path => privateFile(path.resolve("lock"),Array.emptyByteArray); Files.setPosixFilePermissions(path.resolve("lock"),PosixFilePermissions.fromString("rw-r--r--")) },
    // The sticky bit: invisible to the POSIX permissions view and allowed by the build sandbox, which refuses a chmod
    // that sets set-user-id or set-group-id.
    "a sticky lock" -> { path =>
      privateFile(path.resolve("lock"),Array.emptyByteArray)
      Files.setAttribute(path.resolve("lock"),"unix:mode",Integer.valueOf(Integer.parseInt("1600",8)))
      assertEquals(Files.getAttribute(path.resolve("lock"),"unix:mode",NoFollow).asInstanceOf[Integer] & Integer.parseInt("7777",8),Integer.parseInt("1600",8))
    },
    "a nonempty lock" -> { path => privateFile(path.resolve("lock"),Array[Byte](1)) },
    "a directory at the lock's name" -> { path => Files.createDirectory(path.resolve("lock"),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))) },
    "no lock in an occupied base" -> { path => privateFile(path.resolve("coverage"),Array.emptyByteArray) })

  test("a refused lock admission keeps no descriptor and no claim; the plant survives and the cleared base is acquirable") {
    for ((label,plant) <- plants) base { path =>
      plant(path)
      val planted = snapshot(path)
      refuses(Refusal.SourceLayout)(open(path))
      assertEquals(snapshot(path),planted,label)
      noDescriptors(path)
      // The terminal entrance neither repairs nor creates a lock.
      refuses(Refusal.SourceLayout)(PostgresTransferBlockDirectory.finish(path,decision,kinds))
      assertEquals(snapshot(path),planted,label)
      noDescriptors(path)
      planted.keySet.foreach(name => Files.delete(path.resolve(name)))
      Using.resource(open(path))(d => assertEquals(d.recorded(Kind.Profile),Coverage.Start))
      assertEquals(snapshot(path).keySet,Set("lock","coverage"),label)
      noDescriptors(path)
    }
  }

  test("a name of the order namespace that does not decode is never guessed at: cleanup refuses, nothing beside it goes") {
    base { path =>
      val raw = "artifact".getBytes(UTF_8) :+ 0xff.toByte
      val foreign = Array[Byte](2,7,1,8)
      val order = path.resolve("prepared-order")
      val (dir,storage) = PostgresTransferBlockDirectory.openTogether(path,frozen,kinds)
      val lock = inode(path.resolve("lock"))
      val artifact = Using.resource(dir) { d =>
        storage().createStamped("artifact","artifact")(_ => ())
        publish(d,Vector(inlineProfile("inline")),Vector.empty)
        val saved = Files.readAllBytes(order.resolve("artifact")).toVector
        PosixBlockDirectoryChild.plant(order) { (bridge,at) =>
          val fd = bridge.createFile(at,raw)
          try bridge.write(fd,0L,foreign) finally bridge.close(fd)
        }
        refuses(Refusal.SourceLayout)(matchingCleanup(d))
        saved
      }
      noDescriptors(path)
      PosixBlockDirectoryChild.plant(order) { (bridge,at) =>
        assertEquals(bridge.entries(at,8).map(_.toVector).toSet,Set(raw.toVector,"artifact".getBytes(UTF_8).toVector))
        val fd = bridge.openFile(at,raw,false)
        try assertEquals(bridge.read(fd,0L,64).toVector,foreign.toVector) finally bridge.close(fd)
      }
      assertEquals(Files.readAllBytes(order.resolve("artifact")).toVector,artifact)
      assertEquals(inode(path.resolve("lock")),lock)
      // Once the foreign leaf is gone the replay of the terminal cleanup completes; the lock is the same inode.
      PosixBlockDirectoryChild.plant(order)((bridge,at) => bridge.unlink(at,raw,false))
      Using.resource(open(path)) { d => refuses(Refusal.NotReady)(d.prepareStep()); matchingCleanup(d) }
      assertEquals(snapshot(path).keySet,Set("lock"))
      assertEquals(inode(path.resolve("lock")),lock)
      noDescriptors(path)
    }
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
