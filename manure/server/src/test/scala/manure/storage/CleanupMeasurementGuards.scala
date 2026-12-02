package manure.storage

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import scala.util.Using

/** The guards of the directory that [[CleanupMeasurement]] works in ([[OwnedDirectory]]), shown at work apart from
  * any measurement. Not a test: no suite and no probe runs it.
  *
  * It makes one directory as a measurement does and builds every fixture inside it by the descriptors it holds: a
  * name through the bridge, a link and a mode through procfs' entry for a held descriptor. Nothing is written by the
  * directory's own path. It shows what is refused (a link at the name of the directory just made; a directory there
  * that holds something; a parent that others can write and that is not sticky; a name that is a path; the removal
  * of a name that another directory has taken; an observer whose first call fails), and that when the pathname of
  * an accepted parent is given to another tree after the directory was made, all that a run creates and removes
  * stays in its own directory and the other tree is as it was.
  *
  * {{{
  * java --enable-native-access=ALL-UNNAMED -cp "$CP" manure.storage.CleanupMeasurementGuards \
  *   --shared "$MANURE_POSIX_LIBRARY" [--under /absolute/parent]
  * }}}
  */
object CleanupMeasurementGuards:
  import OwnedDirectory.{Prefix, utf8}

  /** A name in the directory that a descriptor holds, reached through that descriptor and not through its path. */
  private def held(fd: Int, leaf: String*): Path = Path.of("/proc/self/fd", (fd.toString +: leaf)*)

  private def refused(label: String)(attempt: => Any): Unit =
    val message =
      try
        attempt
        throw new AssertionError(s"guard accepted $label")
      catch case refusal @ (_: IllegalStateException | _: IllegalArgumentException | _: NativeFailure) => refusal.getMessage
    println(s"guard: refuses $label [$message]")

  /** The fixtures, made by the descriptors of `owned`, and what its guards make of them. */
  private def fixtures(bridge: PosixNative, owned: OwnedDirectory): Unit =
    val root = owned.root
    bridge.mkdir(root, utf8("decoy"))
    val decoy = bridge.openDirectory(root, utf8("decoy"))
    try
      bridge.close(bridge.createFile(decoy, utf8("sentinel")))
      Files.createSymbolicLink(held(root, "link"), Path.of("decoy"))
      refused("a link at the name of the directory it made")(owned.adopt(root, "link"))
      refused("a directory at that name that holds something")(owned.adopt(root, "decoy"))
      bridge.mkdir(root, utf8("shared"))
      val shared = bridge.openDirectory(root, utf8("shared"))
      try
        Files.setPosixFilePermissions(held(shared), PosixFilePermissions.fromString("rwxrwxrwx"))
        refused("a parent that others can write and that is not sticky")(owned.trusted(shared))
      finally bridge.close(shared)
      refused("a name that is a path")(bridge.mkdir(root, utf8("../" + Prefix + "elsewhere")))
      bridge.mkdir(root, utf8("made"))
      val made = owned.adopt(root, "made")
      try
        bridge.move(root, utf8("made"), root, utf8("moved"))
        bridge.mkdir(root, utf8("made"))
        if owned.removeNamed(root, "made", made) then throw new AssertionError("guard removed a name that another directory had taken")
        println("guard: refuses to remove a name that another directory has taken")
      finally bridge.close(made)
      if bridge.kind(decoy, utf8("sentinel")) != PosixNative.REGULAR then throw new AssertionError("the decoy was touched")
      println("guard: the decoy and its sentinel are untouched")
    finally bridge.close(decoy)

  /** An accepted parent whose pathname is given to another tree once a directory was made in it. The other tree has
    * the names that the fixtures use (`shared`, a file; `made`, a directory). The fixtures are then made again, a
    * run's trees are populated, the product is asked for the root by its pathname, and the directory is removed.
    */
  private def redirected(bridge: PosixNative, outer: OwnedDirectory): Unit =
    val root = outer.root
    bridge.mkdir(root, utf8("ancestor"))
    val ancestor = bridge.openDirectory(root, utf8("ancestor"))
    try
      bridge.mkdir(ancestor, utf8("parent"))
      val inner = new OwnedDirectory(bridge, outer.path.resolve("ancestor").resolve("parent")) // by pathname, as --under gives it
      try
        bridge.mkdir(root, utf8("other"))
        val other = bridge.openDirectory(root, utf8("other"))
        try
          bridge.mkdir(other, utf8(inner.name))
          val twin = bridge.openDirectory(other, utf8(inner.name))
          try
            bridge.close(bridge.createFile(twin, utf8("shared")))
            bridge.mkdir(twin, utf8("made"))
            def state(): String =
              val names = bridge.entries(twin, 16).map(new String(_, UTF_8)).sorted.mkString(", ")
              val file = bridge.openFile(twin, utf8("shared"), false)
              val shared = try HeldInode.of(file) finally bridge.close(file)
              val made = bridge.kind(twin, utf8("made")) == PosixNative.DIRECTORY
              s"entries: $names; shared: a file=${!shared.directory}, permissions ${shared.permissions.toOctalString}; made: a directory=$made"
            val before = state()
            bridge.move(ancestor, utf8("parent"), ancestor, utf8("parent-before"))
            bridge.move(root, utf8("other"), ancestor, utf8("parent"))
            if !Files.isSameFile(inner.path, held(twin)) then throw new AssertionError("the pathname was not redirected")
            println(s"redirect: ${inner.path} now names the other tree [$before]")
            fixtures(bridge, inner)
            inner.populate(Vector("0" * 32, "1" * 32))
            refused("the product's root once its pathname names another directory") {
              Using.resource(ConfinedDirectory.open(inner.path, bridge)) { directory =>
                if directory.physicalIdentity != inner.identity then
                  throw new IllegalStateException("refused: the product opened another directory than the one this process made")
              }
            }
            val gone = inner.remove()
            val after = state()
            if !gone || after != before then throw new AssertionError(s"the directory was not removed ($gone) or the other tree changed [$after]")
            println(s"redirect: the directory made before it is gone with all it held; the other tree is as it was [$after]")
          finally bridge.close(twin)
        finally bridge.close(other)
      finally inner.remove()
    finally bridge.close(ancestor)

  def main(args: Array[String]): Unit =
    def option(name: String): Option[String] =
      val at = args.indexOf(name)
      if at < 0 then None else Some(args(at + 1))
    require(args.length % 2 == 0 && args.grouped(2).forall(pair => Set("--shared", "--under")(pair.head)),
      "usage: --shared /absolute/libmanure_posix.so [--under /absolute/parent]")
    val bridge = PosixNative.shared(option("--shared").getOrElse(throw new IllegalArgumentException("--shared /absolute/libmanure_posix.so required")))
    val under = Path.of(option("--under").getOrElse(System.getProperty("java.io.tmpdir")))
    require(under.isAbsolute && under.normalize() == under, "--under: an absolute path without . or ..")
    val owned = new OwnedDirectory(bridge, under)
    try
      println(s"root: ${owned.path}, made by this process and held by descriptor")
      fixtures(bridge, owned)
      val closed = ConfinedDirectory.open(owned.path, bridge)
      closed.close()
      refused("to wait for an observer whose first call fails")(new CleanupObserver(closed).start())
      redirected(bridge, owned)
    finally println(s"removed: the root and all it held; gone=${owned.remove()}")
