package chronicle.posix

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path, StandardOpenOption}
import java.nio.file.attribute.PosixFilePermissions
import manure.storage.NativeFailure
import org.graalvm.nativeimage.ImageInfo
import scala.jdk.CollectionConverters.*
import scala.reflect.ClassTag
import scala.util.Using

/** One scenario of the wrapper: a name and a body run against a directory of its own. The SAME scenarios run as munit
  * cases on the JVM (PosixDirectoryTest) and from the static image's entry (PosixDirectoryProbe). */
private[posix] final case class PosixScenario(name: String, body: PosixScenarioCase => Unit) {
  def run(): Unit = PosixScenarioCase.within(body)
}

/** The scenario's own directory under the JVM's temporary directory, and the independent JDK path reads the scenarios
  * compare the wrapper with. */
private[posix] final class PosixScenarioCase(val root: Path) {
  def held(): PosixDirectory = PosixDirectory.openRootSearch(root)
  def at(relative: String): Path = root.resolve(relative)
}

private[posix] object PosixScenarioCase {
  private val NoFollow = LinkOption.NOFOLLOW_LINKS

  /** Creates the directory, runs `body`, and then checks that no descriptor of this process refers to anything under it
    * before removing it (every entry by its exact path; no pattern). */
  def within(body: PosixScenarioCase => Unit): Unit = {
    val root = Files.createTempDirectory("pj3-posix-").toRealPath()
    try {
      body(new PosixScenarioCase(root))
      PosixCheck.same(PosixCheck.descriptorsUnder(root), Vector.empty, "descriptors still open under the scenario's directory")
    } finally remove(root)
  }

  private def remove(path: Path): Unit = {
    if (Files.isDirectory(path, NoFollow)) {
      Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwx------"))
      val children = Using.resource(Files.newDirectoryStream(path))(_.iterator().asScala.toVector)
      children.foreach(remove)
    }
    Files.delete(path)
  }
}

/** Assertions of the scenarios: a refusal is told by its class, errno and label, never by a message. */
private[posix] object PosixCheck {
  def that(ok: Boolean, what: => String): Unit = if (!ok) throw new AssertionError(what)

  def same[A](actual: A, expected: A, what: => String): Unit =
    if (actual != expected) throw new AssertionError(s"$what: expected $expected, got $actual")

  /** `body` must throw a T; returns it. Anything else, or no failure, fails the scenario (with the cause attached). */
  def refused[T <: Throwable](what: => String)(body: => Any)(using expected: ClassTag[T]): T = {
    val outcome = try { body; None } catch { case e: Throwable => Some(e) }
    outcome match {
      case Some(e) if expected.runtimeClass.isInstance(e) => e.asInstanceOf[T]
      case Some(e) => throw new AssertionError(s"$what: expected ${expected.runtimeClass.getSimpleName}, got $e", e)
      case None => throw new AssertionError(s"$what: expected ${expected.runtimeClass.getSimpleName}, nothing was thrown")
    }
  }

  def native(failure: Throwable, errno: Int, operation: String, what: => String): Unit = failure match {
    case f: NativeFailure => same(f.errno() -> f.operation(), errno -> operation, what)
    case other => throw new AssertionError(s"$what: not a NativeFailure: $other", other)
  }

  def causedBy(failure: Throwable, errno: Int, operation: String, what: => String): Unit =
    native(failure.getCause, errno, operation, s"$what (cause)")

  def suppressedNative(failure: Throwable, errno: Int, operation: String, what: => String): Unit =
    that(failure.getSuppressed.exists {
      case f: NativeFailure => f.errno() == errno && f.operation() == operation
      case _ => false
    }, s"$what: no suppressed NativeFailure($errno, $operation) in ${failure.getSuppressed.toVector}")

  /** The descriptor numbers of this process (the listing's own descriptor included, alike in every call). */
  def descriptors(): Vector[Int] =
    Using.resource(Files.newDirectoryStream(Path.of("/proc/self/fd")))(_.iterator().asScala.map(_.getFileName.toString.toInt).toVector)

  def count(): Int = descriptors().size

  /** Each descriptor as "number -> target" (a target that vanished while listing is left out). */
  def descriptorTargets(): Vector[String] = descriptors().flatMap { number =>
    try Some(s"$number -> ${Files.readSymbolicLink(Path.of("/proc/self/fd/" + number))}") catch { case _: IOException => None }
  }

  /** The descriptors whose target is `root` or lies under it (a deleted target included). */
  def descriptorsUnder(root: Path): Vector[String] = descriptors().flatMap { number =>
    try Some(Files.readSymbolicLink(Path.of("/proc/self/fd/" + number)).toString) catch { case _: IOException => None }
  }.filter(target => target == root.toString || target.startsWith(root.toString + "/"))

  /** The numbers of the descriptors whose target is `path`. */
  def numbersOf(path: Path): Set[Int] = descriptors().filter { number =>
    try Files.readSymbolicLink(Path.of("/proc/self/fd/" + number)) == path catch { case _: IOException => false }
  }.toSet

  /** Opens `path`, a file of the scenario's own that nothing else opens, read-only until one of these channels holds the
    * descriptor `number` or lands above it; `inspect` gets the channel on `number` if there is one, and every channel is
    * closed afterwards. Each open takes the lowest free number, so where no other thread opens or closes a descriptor
    * the first open holds `number`. A lower number that another thread freed meanwhile is held as well (that channel
    * only fills the hole); a landing above `number` means another thread holds it now, and `inspect` gets None. */
  def occupying[A](number: Int, path: Path)(inspect: Option[FileChannel] => A): A = {
    val held = scala.collection.mutable.ListBuffer.empty[(Int, FileChannel)]
    var primary: Throwable = null
    try {
      while (held.forall(_._1 < number)) {
        val before = numbersOf(path)
        val channel = FileChannel.open(path, StandardOpenOption.READ)
        held += Int.MinValue -> channel
        val landed = (numbersOf(path) -- before).toVector
        same(landed.size, 1, "precondition: one new descriptor refers to the file after its open")
        held(held.size - 1) = landed.head -> channel
      }
      inspect(held.collectFirst { case (`number`, channel) => channel })
    } catch { case e: Throwable => primary = e; throw e }
    finally held.foreach { (_, channel) =>
      try channel.close() catch { case e: IOException if primary != null => primary.addSuppressed(e) }
    }
  }

  def identity(path: Path): PosixIdentity = {
    val read = Files.readAttributes(path, "unix:dev,ino", LinkOption.NOFOLLOW_LINKS)
    PosixIdentity(read.get("dev").asInstanceOf[java.lang.Long].longValue, read.get("ino").asInstanceOf[java.lang.Long].longValue)
  }

  /** The JDK's no-follow facts of `path` in the wrapper's order and widths (uid and mode are the JDK's signed Integers,
    * widened as unsigned). */
  def facts(path: Path): Vector[Long] = {
    val read = Files.readAttributes(path, "unix:dev,ino,uid,mode,nlink", LinkOption.NOFOLLOW_LINKS)
    def unsigned(key: String): Long = Integer.toUnsignedLong(read.get(key).asInstanceOf[java.lang.Integer].intValue)
    Vector(read.get("dev").asInstanceOf[java.lang.Long].longValue, read.get("ino").asInstanceOf[java.lang.Long].longValue,
      unsigned("uid"), unsigned("mode"), read.get("nlink").asInstanceOf[java.lang.Integer].longValue)
  }

  def factsOf(stat: PosixStat): Vector[Long] = Vector(stat.device, stat.inode, stat.owner, stat.mode, stat.links)

  def names(path: Path): Set[String] = Using.resource(Files.newDirectoryStream(path))(_.iterator().asScala.map(_.getFileName.toString).toSet)

  def text(path: Path): String = new String(Files.readAllBytes(path), UTF_8)

  def bytes(text: String): ByteBuffer = ByteBuffer.wrap(text.getBytes(UTF_8))

  /** Creates `name` through the wrapper and writes `content` through the JDK channel on its pin. */
  def write(dir: PosixDirectory, name: String, content: String): Unit =
    Using.resource(dir.createFile(name, PosixCreated.Write)) { pin =>
      Using.resource(pin.channel()) { channel =>
        val buffer = bytes(content)
        while (buffer.hasRemaining) channel.write(buffer)
      }
    }

  def readAll(channel: FileChannel): String = {
    val buffer = ByteBuffer.allocate(channel.size().toInt)
    var at = 0L
    while (buffer.hasRemaining && channel.read(buffer, at) > 0) at = buffer.position().toLong
    new String(buffer.array(), 0, buffer.position(), UTF_8)
  }

  def fifo(path: Path): Unit = same(new ProcessBuilder("mkfifo", path.toString).inheritIO().start().waitFor(), 0, "mkfifo")

  def permissions(path: Path, mode: String): Unit = Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(mode))

  def processOwner(): Int = Files.getAttribute(Path.of("/proc/self"), "unix:uid").asInstanceOf[java.lang.Integer].intValue

  /** Plants (or removes) an entry with a raw name in `dir` through the bridge itself, on a descriptor of the scenario's
    * own: the only way to make a name the JDK cannot spell. */
  def raw(dir: Path)(act: (manure.storage.PosixNative, Int) => Unit): Unit = {
    val bridge = PosixProvider.bridge()
    val number = bridge.openRootSearch(dir.toString.getBytes(UTF_8))
    try act(bridge, number) finally bridge.close(number)
  }
}

/** The second process of the lock scenario: the probe's own entry with `challenge <path>`, started as a child JVM on the
  * JVM and as the same executable in the image. It tries an exclusive lock of the whole file with the JDK and prints
  * `granted` (then releases it) or `refused`. */
private[posix] object PosixScenarioChild {
  def challenge(path: Path): String = {
    val command =
      if (ImageInfo.inImageCode()) Vector("/proc/self/exe", "challenge", path.toString)
      else Vector(Path.of(System.getProperty("java.home"), "bin", "java").toString, "-cp", classpath(),
        "chronicle.posix.PosixDirectoryProbe", "challenge", path.toString)
    val process = new ProcessBuilder(command*).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")))
      .redirectError(ProcessBuilder.Redirect.INHERIT).start()
    val answer = new String(process.getInputStream.readAllBytes(), UTF_8).trim
    PosixCheck.same(process.waitFor(), 0, "the challenger's exit status")
    answer
  }

  private def classpath(): String = getClass.getClassLoader match {
    case loader: java.net.URLClassLoader => loader.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
    case _ => System.getProperty("java.class.path")
  }

  def answer(path: Path): Unit = Using.resource(FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE)) { channel =>
    val lock = channel.tryLock(0L, Long.MaxValue, false)
    if (lock == null) println("refused")
    else { lock.release(); println("granted") }
  }
}
