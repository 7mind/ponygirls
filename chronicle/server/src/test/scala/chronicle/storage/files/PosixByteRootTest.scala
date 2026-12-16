package chronicle.storage.files

import chronicle.posix.PosixUnavailable
import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.util.HexFormat
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The byte root on Chronicle's POSIX wrapper: where the bridge is first asked for. Each case reads what the product
  * wrote independently through the JDK, and ends with no descriptor of this process under its root. */
final class PosixByteRootTest extends munit.FunSuite {
  import DiskByteFixture.*
  import ImmutableBytesContract.{put, token}

  private val shard = Shard(77)
  private val content = "posix byte root\n".getBytes(UTF_8)
  private val NoFollow = LinkOption.NOFOLLOW_LINKS
  private def octal(text: String): Int = Integer.parseInt(text, 8)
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
