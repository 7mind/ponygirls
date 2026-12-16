package chronicle.storage.files

import chronicle.posix.{PosixProvider, PosixUnavailable}
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.{CharacterCodingException, Charset, CodingErrorAction}
import java.nio.charset.StandardCharsets.{US_ASCII, UTF_8}
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The byte root on Chronicle's POSIX wrapper: where the bridge is first asked for, the bounded root listing, the
  * search-only ancestor, the nine-bit permission mask and names that do not decode. Each case reads what it planted or
  * what the product wrote independently through the JDK, and ends with no descriptor of this process under its root. */
final class PosixByteRootTest extends munit.FunSuite {
  import DiskByteFixture.*
  import ImmutableBytesContract.{put, token}

  private val shard = Shard(77)
  private val content = "posix byte root\n".getBytes(UTF_8)
  private val NoFollow = LinkOption.NOFOLLOW_LINKS
  private def octal(text: String): Int = Integer.parseInt(text, 8)
  private val privateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private val privateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))

  private def mode(path: Path): Int = Files.getAttribute(path, "unix:mode", NoFollow).asInstanceOf[Integer].intValue() & octal("7777")
  private def roundTrip(s: DiskImmutableBytes, at: Shard = shard): ObjectId = {
    val id = put(s, token(at), content).id
    assertEquals(s.read(id, 0, content.length).toVector, content.toVector)
    id
  }

  /** Every entry under `path` (itself included) with its inode, mode, link count, size and the bytes of a nonempty
    * regular file. Empty files (the lock files) are not opened: closing a descriptor can drop a held lock. */
  private def snapshot(path: Path): Map[Path, (AnyRef, AnyRef, AnyRef, AnyRef, Option[Vector[Byte]])] =
    Using.resource(Files.walk(path)) { walk =>
      walk.iterator().asScala.map { entry =>
        val a = Files.readAttributes(entry, "unix:ino,mode,nlink,size", NoFollow)
        val regular = (a.get("mode").asInstanceOf[Integer].intValue() & octal("170000")) == octal("100000")
        val bytes = Option.when(regular && a.get("size").asInstanceOf[java.lang.Long] > 0L)(Files.readAllBytes(entry).toVector)
        path.relativize(entry) -> (a.get("ino"), a.get("mode"), a.get("nlink"), a.get("size"), bytes)
      }.toMap
    }

  /** The descriptors of this process that refer to anything under `path` (judged by their /proc/self/fd targets). */
  private def descriptorsUnder(path: Path): Vector[String] = {
    val real = path.toRealPath().toString
    Using.resource(Files.list(Path.of("/proc/self/fd"))) { fds =>
      fds.iterator().asScala.toVector.flatMap { fd =>
        try Some(Files.readSymbolicLink(fd).toString) catch { case _: IOException => None }
      }.filter(target => target == real || target.startsWith(real + "/"))
    }
  }
  private def noDescriptorsUnder(path: Path): Unit = assertEquals(descriptorsUnder(path), Vector.empty[String])

  // --- The bridge is first asked for at the actual acquisition of a root, in a fresh JVM. ---

  private enum Library {
    case Inherited, Unset
    case Named(path: Path)
  }
  // A runaway guard for the start of a fresh JVM, not a bound of the product: the four children of this suite took 1.4 s
  // in all at host load 13 to 18 (16 December 2026). Confirmed by the coordinator at the merge (owner's rule Q626).
  private val ChildDeadlineSeconds = 60L

  /** Runs PosixByteRootChild in a fresh JVM with this test's class path and the given bridge library; its one line. */
  private def child(root: Root, library: Library, arguments: String*): String = {
    val classpath = getClass.getClassLoader match {
      case loader: java.net.URLClassLoader => loader.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
      case _ => System.getProperty("java.class.path")
    }
    val output = root.base.resolve("child.out")
    val javaBinary = Path.of(System.getProperty("java.home"), "bin", "java").toString
    val command = Vector(javaBinary, "--enable-native-access=ALL-UNNAMED", "-cp", classpath, "chronicle.storage.files.PosixByteRootChild",
      root.base.toString, root.path.toString) ++ arguments
    val builder = new ProcessBuilder(command.asJava).redirectOutput(output.toFile).redirectError(ProcessBuilder.Redirect.INHERIT)
      .redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")))
    library match {
      case Library.Inherited => ()
      case Library.Unset => builder.environment().remove("CHRONICLE_POSIX_LIBRARY")
      case Library.Named(path) => builder.environment().put("CHRONICLE_POSIX_LIBRARY", path.toString)
    }
    val process = builder.start()
    try {
      assert(process.waitFor(ChildDeadlineSeconds, TimeUnit.SECONDS), "the child did not exit")
      assertEquals(process.exitValue(), 0)
      Files.readString(output).linesIterator.toVector match {
        case Vector(line) => line
        case lines => fail(s"the child printed $lines")
      }
    } finally { process.destroyForcibly(); process.waitFor(); Files.deleteIfExists(output); () }
  }

  test("an unavailable bridge is a typed binding refusal at root acquisition in a fresh JVM, before anything changes") {
    unbound { root =>
      assert(clue(sys.env.get("CHRONICLE_POSIX_LIBRARY")).nonEmpty, "the test JVM is given the bridge library")
      val unusable = Files.write(root.base.resolve("not-a-library.so"), content)
      val empty = snapshot(root.path)
      assertEquals(empty.keySet, Set(Path.of("")))
      assertEquals(child(root, Library.Unset, "adopt"), "refused binding Unset")
      assertEquals(child(root, Library.Named(unusable), "adopt"), "refused binding Unloadable")
      assertEquals(snapshot(root.path), empty, "a refused acquisition changed the directory")
      val adopted = child(root, Library.Inherited, "adopt")
      assert(adopted.startsWith("adopted "), clue(adopted))
      val binding = RootBinding.decode(HexFormat.of().parseHex(adopted.stripPrefix("adopted ")))
      val bound = snapshot(root.path)
      assert(Set(FileLayout.Marker, FileLayout.ServiceLock, FileLayout.Objects).map(Path.of(_)).subsetOf(bound.keySet), clue(bound.keySet))
      assertEquals(Files.readAllBytes(root.path.resolve(FileLayout.Marker)).toVector, binding.encode.toVector)
      assertEquals(child(root, Library.Unset, "serve", adopted.stripPrefix("adopted ")), "refused binding Unset")
      assertEquals(snapshot(root.path), bound, "a refused serving start changed the directory")
      Using.resource(root.open(binding))(roundTrip(_))
      noDescriptorsUnder(root.path)
    }
  }

  // --- The root listing is bounded and its overflow is a binding refusal. ---

  test("a root with more entries than the layout allows is refused as a binding at every entrance, unchanged") {
    bound { (root, binding) =>
      Using.resource(root.open(binding)) { s =>
        // The product's own lock files: every shard's and the maintenance lock.
        (0 to 255).foreach(i => s.withStaging(token(Shard(i)))(()))
        assert(s.tryMaintenance(()).isDefined)
      }
      val written = Using.resource(Files.list(root.path))(_.iterator().asScala.toVector)
      assertEquals(written.size, 3 + 256 + 1, clue(written.map(_.getFileName)))
      written.filter(_.getFileName.toString.endsWith(".lock")).foreach { lock =>
        assert(Files.isRegularFile(lock, NoFollow) && Files.size(lock) == 0L && mode(lock) == octal("600"), clue(lock))
      }
      Using.resource(root.open(binding))(_.confirmOrdinaryRoot())
      Vector("planted-1", "planted-2").foreach(name => Files.createFile(root.path.resolve(name), privateFile))
      assertEquals(Using.resource(Files.list(root.path))(_.count()), 3L + 256 + 1 + 2)
      val before = snapshot(root.path)
      intercept[ByteFailure.Binding](root.open(binding))
      intercept[ByteFailure.Binding](root.openExclusive(binding))
      intercept[ByteFailure.Binding](root.checkAdoptable(binding))
      intercept[ByteFailure.Binding](root.adopt(binding))
      intercept[ByteFailure.Binding](root.inspectSingleLink(binding))
      assertEquals(snapshot(root.path), before)
      noDescriptorsUnder(root.path)
    }
  }

  // --- Ancestors of the root need search permission only. ---

  test("a root beneath a trusted search-only ancestor is admitted and serves") { fresh { base =>
    val middle = Files.createDirectory(base.resolve("middle"), privateDirectory)
    val root = Root(base, Files.createDirectory(middle.resolve("root"), privateDirectory))
    Files.setPosixFilePermissions(middle, PosixFilePermissions.fromString("--x------"))
    try {
      assertEquals(mode(middle), octal("100"))
      val binding = root.reserve()
      root.checkAdoptable(binding)
      root.adopt(binding)
      val id = Using.resource(root.open(binding))(roundTrip(_))
      Using.resource(root.openExclusive(binding))(s => assertEquals(s.read(id, 0, content.length).toVector, content.toVector))
      assertEquals(mode(middle), octal("100"))
      noDescriptorsUnder(root.path)
    } finally Files.setPosixFilePermissions(middle, PosixFilePermissions.fromString("rwx------"))
  }}

  // --- The byte root compares nine permission bits: a special bit (the sticky bit stands for set-group-id, which the
  // build sandbox refuses) leaves a private directory private; a group or other bit does not. ---

  test("a private root and objects directory carrying a special bit stay eligible and usable; an exposed root is refused") {
    unbound { root =>
      Files.setAttribute(root.path, "unix:mode", octal("1700"))
      assertEquals(mode(root.path), octal("1700"))
      val binding = root.reserve()
      root.checkAdoptable(binding)
      root.adopt(binding)
      val objects = root.path.resolve(FileLayout.Objects)
      Files.setAttribute(objects, "unix:mode", octal("1700"))
      assertEquals((mode(root.path), mode(objects)), (octal("1700"), octal("1700")))
      val id = Using.resource(root.open(binding)) { s => s.confirmOrdinaryRoot(); roundTrip(s) }
      root.checkAdoptable(binding)
      Files.setAttribute(root.path, "unix:mode", octal("1750"))
      assertEquals(mode(root.path), octal("1750"))
      intercept[ByteFailure.Binding](root.open(binding))
      intercept[ByteFailure.Binding](root.checkAdoptable(binding))
      Files.setAttribute(root.path, "unix:mode", octal("1700"))
      Using.resource(root.open(binding))(s => assertEquals(s.read(id, 0, content.length).toVector, content.toVector))
      noDescriptorsUnder(root.path)
    }
  }

  // --- A lock file that is an alias of a lock this store holds is refused unopened (ruling M): opening it would close a
  // descriptor of the held inode and so drop the classic record lock. ---

  test("a lock file aliasing a held lock is refused unopened, and the service lock stays held") { bound { (root, binding) =>
    val service = root.path.resolve(FileLayout.ServiceLock)
    def key(path: Path): (AnyRef, AnyRef) = (Files.getAttribute(path, "unix:dev", NoFollow), Files.getAttribute(path, "unix:ino", NoFollow))
    def openedThrough(names: String*): Vector[String] =
      descriptorsUnder(root.path).filter(target => names.exists(name => target.endsWith("/" + name)))
    // The outcome is kept so that the contender runs even when the refusal is missing (the red run shows it acquiring).
    def outcome(body: => Any): Option[Throwable] = try { body; None } catch { case e: Throwable => Some(e) }
    def refusedAsBinding(failure: Option[Throwable]): Unit = failure match {
      case Some(_: ByteFailure.Binding) => ()
      case other => fail(s"expected ByteFailure.Binding, got $other", other.orNull)
    }
    val probe = chronicle.storage.clickhouse.SuccessorRootLockProbe.on(root.path)
    Using.resource(root.open(binding)) { s =>
      val first = Shard(0x4d)
      val (aliasA, aliasB) = (Shard(0x4e), Shard(0x4f))
      val keep = roundTrip(s, aliasA)
      probe.assertAvailable(shared = false, available = false)
      val shardAlias = root.path.resolve(FileLayout.shardLock(first))
      Files.createLink(shardAlias, service)
      assertEquals(key(shardAlias), key(service))
      assertEquals(Files.getAttribute(service, "unix:nlink", NoFollow).asInstanceOf[Integer].intValue(), 2)
      val refusal = outcome(s.withStaging(token(first))(()))
      probe.assertAvailable(shared = false, available = false)
      refusedAsBinding(refusal)
      val maintenanceAlias = root.path.resolve(FileLayout.MaintenanceLock)
      Files.createLink(maintenanceAlias, service)
      assertEquals(key(maintenanceAlias), key(service))
      val leadership = outcome(s.tryMaintenance(()))
      probe.assertAvailable(shared = false, available = false)
      refusedAsBinding(leadership)
      val shardToShard = root.path.resolve(FileLayout.shardLock(aliasB))
      Files.createLink(shardToShard, root.path.resolve(FileLayout.shardLock(aliasA)))
      refusedAsBinding(outcome(s.withStaging(token(aliasB))(())))
      assertEquals(openedThrough(FileLayout.shardLock(first), FileLayout.MaintenanceLock, FileLayout.shardLock(aliasB)), Vector.empty[String])
      assertEquals(s.read(keep, 0, content.length).toVector, content.toVector)
      roundTrip(s, Shard(0x50))
      probe.assertAvailable(shared = false, available = false)
    }
    probe.assertAvailable(shared = false, available = true)
    noDescriptorsUnder(root.path)
  }}

  // --- A name that does not decode exactly in the file system's name encoding is a layout refusal. ---

  /** Creates a private regular file with the raw name `raw` in `directory` through the bridge (the JDK cannot name it),
    * shows independently that it is there and does not decode in this JVM's name encoding, runs `body`, shows it is
    * still there, and removes it by the same raw name. */
  private def withRawName(directory: Path, raw: Array[Byte])(body: => Unit): Unit = {
    val encoding = Charset.forName(System.getProperty("sun.jnu.encoding"))
    intercept[CharacterCodingException](encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)))
    val text = directory.toString
    assert(US_ASCII.newEncoder().canEncode(text), clue(text))
    val bridge = PosixProvider.bridge()
    val held = bridge.openRootSearch(text.getBytes(US_ASCII))
    def facts(): Vector[Long] = bridge.statAt(held, raw).toVector
    try {
      bridge.close(bridge.createFile(held, raw))
      try {
        val planted = facts()
        assertEquals((planted(3).toInt & octal("170000"), planted(3).toInt & octal("7777")), (octal("100000"), octal("600")))
        body
        assertEquals(facts(), planted, "the undecodable entry was changed")
      } finally bridge.unlink(held, raw, false)
    } finally bridge.close(held)
  }

  test("an undecodable shard entry or root entry is a binding refusal, never skipped or taken for another name") {
    bound { (root, binding) =>
      Using.resource(root.open(binding)) { s =>
        val id = roundTrip(s)
        val shardDirectory = finalPath(root.path, id).getParent
        val raw = 0xff.toByte +: id.hex.drop(1).getBytes(US_ASCII)
        withRawName(shardDirectory, raw) {
          assertEquals(Using.resource(Files.list(shardDirectory))(_.count()), 2L)
          intercept[ByteFailure.Binding](s.candidates(shard, None, 10))
          intercept[ByteFailure.Binding](s.candidates(shard, None, 1))
          assertEquals(s.read(id, 0, content.length).toVector, content.toVector)
        }
        assertEquals(s.candidates(shard, None, 10), CandidatePage(Vector(Candidate.Final(id)), None))
        withRawName(root.path, raw) {
          intercept[ByteFailure.Binding](root.checkAdoptable(binding))
          intercept[ByteFailure.Binding](s.confirmOrdinaryRoot())
        }
        // The serving check latched its refusal on this handle; a new opening is admitted again.
        intercept[ByteFailure.Binding](s.confirmOrdinaryRoot())
      }
      Using.resource(root.open(binding))(_.confirmOrdinaryRoot())
      noDescriptorsUnder(root.path)
    }
  }
}

/** The fresh JVM of the first case: `adopt` reserves, checks and adopts the root; `serve <binding hex>` opens it and
  * writes and reads one object. Prints one line: the outcome, or the refusal's type and the bridge's prerequisite case. */
object PosixByteRootChild {
  def main(args: Array[String]): Unit = {
    val root = DiskByteFixture.Root(Path.of(args(0)), Path.of(args(1)))
    val answer = try args(2) match {
      case "adopt" =>
        val binding = root.reserve()
        root.checkAdoptable(binding)
        root.adopt(binding)
        "adopted " + HexFormat.of().formatHex(binding.encode)
      case "serve" =>
        val binding = RootBinding.decode(HexFormat.of().parseHex(args(3)))
        Using.resource(root.open(binding)) { s =>
          val id = ImmutableBytesContract.put(s, ImmutableBytesContract.token(Shard(7)), Array[Byte](42)).id
          if (s.read(id, 0, 1).toVector != Vector[Byte](42)) throw new IllegalStateException("the object did not read back")
          "served"
        }
      case other => throw new IllegalArgumentException(s"unexpected command $other")
    } catch {
      case e: ByteFailure.Binding =>
        val prerequisite = e.getSuppressed.collectFirst { case u: PosixUnavailable => u.prerequisite.toString }
        "refused binding " + prerequisite.getOrElse("none")
    }
    println(answer)
    System.out.flush()
  }
}
