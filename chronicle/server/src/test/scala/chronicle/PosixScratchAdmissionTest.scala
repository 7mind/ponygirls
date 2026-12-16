package chronicle

import chronicle.TransferCommandConfig.Invalid
import chronicle.storage.transfer.TransferCommandTestInputs
import java.io.IOException
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.util.concurrent.TimeUnit
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Started by [[PosixScratchAdmissionTest]] as a fresh JVM, so that the scratch entrance is the bridge's first use in
  * the process: prints `admitted`, or `invalid <member>`, for `checkedScratchWithin(args(0), args(1))`. */
object PosixScratchAdmissionChild {
  def main(args: Array[String]): Unit = {
    val outcome = try { TransferCommandBindings.checkedScratchWithin(Path.of(args(0)), Path.of(args(1))); "admitted" }
    catch { case Invalid(member) => s"invalid $member" }
    println(outcome)
  }
}

/** The scratch admission walks through the POSIX bridge (`chronicle.posix`): its first use is typed at this entrance,
  * each directory is held from the base to the leaf and compared with what its name shows now, and nothing the walk
  * held outlives it. The four literal expectations of `TransferCommandBindingsTest` (exact mode at the base, the
  * direct leaf-access seam, a replaceable parent, link/missing/base = leaf) are not repeated here. */
final class PosixScratchAdmissionTest extends munit.FunSuite {
  private val NoFollow = LinkOption.NOFOLLOW_LINKS
  private val Member = "transfer.scratchDirectory"

  private def chmod(path: Path, octal: String): Path = { Files.setAttribute(path, "unix:mode", Integer.parseInt(octal, 8)); path }
  private def dir(path: Path, octal: String): Path = chmod(Files.createDirectory(path), octal)

  /** A case directory of its own under the repository's `.local` (a disk, not a volatile mount), removed afterwards. */
  private def owned[A](use: Path => A): A = {
    val root = chmod(Files.createTempDirectory(Files.createDirectories(TransferCommandTestInputs.path), "posix-scratch-"), "700")
    def all(): Vector[Path] = Using.resource(Files.walk(root))(_.iterator().asScala.toVector)
    try use(root) finally {
      all().filter(Files.isDirectory(_, NoFollow)).foreach(chmod(_, "700"))
      all().reverse.foreach(Files.delete)
    }
  }

  /** Every entry under `root` with the facts a mutation would change (access times excluded: the walk reads). */
  private def facts(root: Path): Map[String, List[AnyRef]] = {
    val keys = List("dev", "ino", "mode", "uid", "nlink", "size", "lastModifiedTime", "ctime")
    Using.resource(Files.walk(root))(_.iterator().asScala.map { p =>
      val read = Files.readAttributes(p, "unix:" + keys.mkString(","), NoFollow)
      root.relativize(p).toString -> keys.map(read.get)
    }.toMap)
  }

  /** The descriptors of this process that refer to something under `root` (never the process's whole count). */
  private def heldUnder(root: Path): Int =
    Using.resource(Files.list(Path.of("/proc/self/fd")))(_.iterator().asScala.count { fd =>
      try Files.readSymbolicLink(fd).startsWith(root) catch { case _: IOException => false }
    })

  test("the bridge's first use is typed at the scratch entrance: a fresh JVM admits with the library and refuses this member without it") {
    owned { root =>
      val base = dir(root.resolve("base"), "700")
      val leaf = dir(dir(base.resolve("outer"), "755").resolve("scratch"), "700")
      Files.writeString(leaf.resolve("present"), "kept")
      val unusable = Files.writeString(root.resolve("not-a-library.so"), "not a shared object")
      val library = sys.env.get("CHRONICLE_POSIX_LIBRARY")
      assert(library.isDefined, "precondition: this JVM is given the bridge (CHRONICLE_POSIX_LIBRARY)")
      val classpath = getClass.getClassLoader match {
        case loader: java.net.URLClassLoader => loader.getURLs.map(u => Path.of(u.toURI).toString).mkString(java.io.File.pathSeparator)
        case _ => System.getProperty("java.class.path")
      }
      def child(name: String, bridge: Option[String]): String = {
        val (out, err) = (root.resolve(s"$name.out"), root.resolve(s"$name.err"))
        val builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString,
          "--enable-native-access=ALL-UNNAMED", "-cp", classpath, "chronicle.PosixScratchAdmissionChild", base.toString, leaf.toString)
          .redirectOutput(out.toFile).redirectError(err.toFile)
        builder.environment().remove("CHRONICLE_POSIX_LIBRARY")
        bridge.foreach(builder.environment().put("CHRONICLE_POSIX_LIBRARY", _))
        val fork = builder.start()
        try {
          // A runaway guard for a JVM start, not a bound of the inspection.
          assert(fork.waitFor(60, TimeUnit.SECONDS), s"the $name child did not finish")
          val stderr = Files.readString(err, UTF_8)
          assertEquals(fork.exitValue(), 0, s"the $name child failed: $stderr")
          Files.readAllLines(out, UTF_8).asScala.lastOption.getOrElse(fail(s"the $name child printed nothing: $stderr"))
        } finally if (fork.isAlive) { fork.destroyForcibly(); fork.waitFor() }
      }
      val before = facts(base)
      assertEquals(child("working", library), "admitted")
      assertEquals(child("unset", None), s"invalid $Member")
      assertEquals(child("unusable", Some(unusable.toString)), s"invalid $Member")
      assertEquals(facts(base), before)
    }
  }
}
