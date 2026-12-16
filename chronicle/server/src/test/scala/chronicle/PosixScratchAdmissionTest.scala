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
          // A runaway guard for a JVM start, not a bound of the inspection: the three children of this case took 1.5 s in
          // all at host load 62 (16 December 2026). Confirmed by the coordinator at the merge (owner's rule Q626).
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

  test("a name substituted after its directory is held stops the walk there: at the base, an intermediate and the leaf") {
    for (depth <- 0 to 2) owned { root =>
      val base = root.resolve("base")
      val chain = Vector(base, base.resolve("mid"), base.resolve("mid").resolve("leaf"))
      chain.foreach(dir(_, "700"))
      val leaf = chain.last
      assertEquals(TransferCommandBindings.inspectedScratch(base, leaf, _ => ()), leaf, "control: the same walk with names left alone")
      val displaced = root.resolve("displaced")
      val seen = ListBuffer.empty[Path]
      var substituted = Map.empty[String, List[AnyRef]]
      // The replacement is as admissible as what it replaces: only the held inode's identity tells them apart.
      def substitute(name: Path): Unit = {
        seen += name
        if (name == chain(depth) && !Files.exists(displaced, NoFollow)) {
          Files.move(name, displaced)
          chain.drop(depth).foreach(dir(_, "700"))
          substituted = facts(root)
        }
      }
      val refused = intercept[Invalid](TransferCommandBindings.inspectedScratch(base, leaf, substitute))
      assertEquals(refused.member, Member, s"depth $depth")
      assertEquals(seen.toVector, chain.take(depth + 1), s"the walk went on below the substituted name at depth $depth")
      assertEquals(heldUnder(root), 0, s"depth $depth")
      assertEquals(facts(root), substituted, s"depth $depth")
    }
  }

  test("a nested walk holds each directory while it descends; repeated refusals of a later component release all and change nothing") {
    owned { root =>
      val base = dir(root.resolve("base"), "700")
      val shared = dir(base.resolve("shared"), "700")
      val inner = dir(shared.resolve("inner"), "755")
      val scratch = dir(inner.resolve("scratch"), "700")
      Files.writeString(scratch.resolve("kept"), "not required to be empty")
      // Trusted: a sticky shared-writable directory of this uid below the base, and anything above the vouched base.
      chmod(shared, "1777")
      chmod(root, "777")
      val held = ListBuffer.empty[(Path, Int)]
      assertEquals(TransferCommandBindings.inspectedScratch(base, scratch, name => held += name -> heldUnder(root)), scratch)
      assertEquals(held.toList, List(base, shared, inner, scratch).zipWithIndex.map((name, i) => name -> (i + 1)))
      assertEquals(heldUnder(root), 0)
      chmod(root, "700")

      val replaceable = dir(dir(inner.resolve("replaceable"), "777").resolve("scratch"), "700")
      val sticky = dir(inner.resolve("sticky"), "1700")
      val loose = dir(inner.resolve("loose"), "750")
      val alias = Files.createSymbolicLink(inner.resolve("alias"), scratch)
      val missing = inner.resolve("missing").resolve("scratch")
      val before = facts(root)
      for (_ <- 1 to 20; path <- Vector(replaceable, sticky, loose, alias, missing))
        assertEquals(intercept[Invalid](TransferCommandBindings.checkedScratchWithin(base, path)).member, Member, path.toString)
      assertEquals(heldUnder(root), 0)
      assertEquals(facts(root), before)
      assertEquals(TransferCommandBindings.checkedScratchWithin(base, scratch), scratch)
      assertEquals(heldUnder(root), 0)
    }
  }
}
