package manure.storage

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import scala.util.Using

/** A measurement, not a test: no suite and no probe runs it, and it asserts no time.
  *
  * It times `ConfinedDirectory.cleanupChildren`, the orphan pass over one directory of a payload root, through the
  * product's class and JNI bridge on the JVM. The directory has the shape of `live/`: one directory an artifact id
  * (32 lowercase hexadecimal digits) holding one file. The kept names are gathered as `Artifacts.cleanupOrphans`
  * gathers them (an immutable `Set` grown a page of 1,000 at a time) and the bounds are the service's (650,001
  * entries, depth 68). Two arrangements: `--kept n`, every entry kept, so that nothing is removed and the time is the
  * enumeration and the lookups; `--half-removed n`, half the entries kept and the other half removed with their trees.
  * Beside each pass it times the enumeration alone (the bridge's `entries`, the call the pass makes) and the longest
  * wait of a second thread that calls another method of the same directory while the pass holds its monitor.
  *
  * Everything it creates or removes lies in one temporary directory that this process made and holds by a
  * descriptor (`OwnedRoot`): no path to work on is taken from an argument, and nothing is created or removed by a
  * path. `--under` names only the parent of that new directory (the file system), and must be a place where no other
  * user can replace an entry. It waits while the host's 1-minute load is at or above `--load-ceiling` (64) and prints
  * the load of every pass. A signal ends the run through its `finally`: the directory is removed first.
  *
  * {{{
  * nix develop .#backend --command bash -c '
  *   bash scripts/manure-probe-classpath.sh "$PWD/manure/server/target/measurement-classpath" &&
  *   java --enable-native-access=ALL-UNNAMED -cp "$(cat manure/server/target/measurement-classpath)" \
  *     manure.storage.CleanupMeasurement --shared "$MANURE_POSIX_LIBRARY" \
  *     --kept 10000,31623,100000 --half-removed 10000'
  * }}}
  */
object CleanupMeasurement:
  private val MaxEntries = 650001 // Limits.cleanupEntries
  private val MaxDepth = 68 // FilesystemPayloads.cleanupOrphans
  private val Prefix = "manure-cleanup-measurement-"
  private def utf8(value: String): Array[Byte] = value.getBytes(UTF_8)

  /** What the kernel says of the inode that a descriptor of this process holds: never of a name. */
  private final case class Held(directory: Boolean, uid: Int, permissions: Int)
  private def held(fd: Int): Held =
    val seen = Files.readAttributes(Path.of("/proc/self/fd", fd.toString), "unix:uid,mode")
    val mode = seen.get("mode").asInstanceOf[Integer].intValue
    Held((mode & 0xf000) == 0x4000, seen.get("uid").asInstanceOf[Integer].intValue, mode & 0xfff)
  private lazy val self: Int = Files.getAttribute(Path.of("/proc/self"), "unix:uid").asInstanceOf[Integer].intValue

  /** The one place this measurement creates or removes anything. It never does so by a path: it holds descriptors
    * of the parent and of the directory it made there, and gives the bridge single names relative to them (the
    * bridge follows no link and refuses a name that is not one component). What it removes at the end is what those
    * descriptors hold, and the directory's own name only while that name still holds the directory made here.
    */
  private final class OwnedRoot(bridge: PosixNative, under: Path):
    val name: String = Prefix + f"${new java.security.SecureRandom().nextLong()}%016x"
    val path: Path = under.resolve(name) // for the product, which opens it without following a link, and for display
    private val parent = bridge.openRoot(utf8(under.toString)) // every component opened without following a link
    private val root =
      try
        trusted(parent)
        bridge.mkdir(parent, utf8(name))
        adopt(parent, name)
      catch case error: Throwable =>
        bridge.close(parent)
        throw error
    private var live = -1

    /** A parent in which no other user can replace the entry made here: a directory of root's or of this user's
      * that group and others cannot write, or that is sticky (as /tmp is). Anything else is refused.
      */
    private def trusted(fd: Int): Unit =
      val it = held(fd)
      if !(it.directory && (it.uid == 0 || it.uid == self) && ((it.permissions & 0x12) == 0 || (it.permissions & 0x200) != 0)) then
        throw new IllegalArgumentException("refused: the parent is not a trusted location (another user could replace an entry in it)")

    private def empty(fd: Int): Boolean =
      try bridge.entries(fd, 1).isEmpty
      catch case _: NativeFailure => false

    /** A descriptor of the directory just made at `name`, or a refusal. What is at the name is opened without
      * following a link and must be a directory of this user's, mode 0700, with nothing in it: nothing is resolved,
      * and nothing that is a link, another user's or holds anything is taken for the directory made here.
      */
    private def adopt(directory: Int, name: String): Int =
      val fd =
        try bridge.openDirectory(directory, utf8(name))
        catch case failure: NativeFailure =>
          throw new IllegalStateException(s"refused: no directory to open at the name without following a link (errno ${failure.errno()})")
      val it = held(fd)
      if it.directory && it.uid == self && it.permissions == 0x1c0 && empty(fd) then fd
      else
        bridge.close(fd)
        throw new IllegalStateException("refused: what is at the name is not the empty directory this process made")

    /** Removes `name` from `directory` by rmdir, and only while that name still holds what `fd` holds. */
    private def removeNamed(directory: Int, name: String, fd: Int): Boolean =
      val still =
        try
          val now = bridge.openDirectory(directory, utf8(name))
          try java.util.Arrays.equals(bridge.identity(now), bridge.identity(fd))
          finally bridge.close(now)
        catch case _: NativeFailure => false
      if still then bridge.unlink(directory, utf8(name), true)
      still

    private def clear(fd: Int): Unit =
      bridge.entries(fd, MaxEntries + 1).foreach { leaf =>
        if bridge.kind(fd, leaf) == PosixNative.DIRECTORY then
          val child = bridge.openDirectory(fd, leaf)
          try clear(child)
          finally bridge.close(child)
          bridge.unlink(fd, leaf, true)
        else bridge.unlink(fd, leaf, false)
      }

    def identity: Vector[Long] = bridge.identity(root).toVector

    /** The guards shown at work, on disposable fixtures inside the directory made here, before anything else is
      * created; one that did not refuse would end the run. The fixtures are removed again.
      */
    def refusals(): Unit =
      def refused(label: String)(attempt: => Any): Unit =
        val message =
          try { attempt; throw new AssertionError(s"guard accepted $label") }
          catch case refusal @ (_: IllegalStateException | _: IllegalArgumentException | _: NativeFailure) => refusal.getMessage
        println(s"guard: refuses $label [$message]")
      bridge.mkdir(root, utf8("decoy"))
      val decoy = bridge.openDirectory(root, utf8("decoy"))
      try
        bridge.close(bridge.createFile(decoy, utf8("sentinel")))
        Files.createSymbolicLink(path.resolve("link"), Path.of("decoy"))
        refused("a link at the name of the directory it made")(adopt(root, "link"))
        refused("a directory at that name that holds something")(adopt(root, "decoy"))
        bridge.mkdir(root, utf8("shared"))
        Files.setPosixFilePermissions(path.resolve("shared"), java.nio.file.attribute.PosixFilePermissions.fromString("rwxrwxrwx"))
        val shared = bridge.openDirectory(root, utf8("shared"))
        try refused("a parent that others can write and that is not sticky")(trusted(shared))
        finally bridge.close(shared)
        refused("a name that is a path")(bridge.mkdir(root, utf8("../" + Prefix + "elsewhere")))
        bridge.mkdir(root, utf8("made"))
        val made = adopt(root, "made")
        try
          Files.move(path.resolve("made"), path.resolve("moved"))
          bridge.mkdir(root, utf8("made"))
          if removeNamed(root, "made", made) then throw new AssertionError("guard removed a name that another directory had taken")
          println("guard: refuses to remove a name that another directory has taken")
        finally bridge.close(made)
        if bridge.kind(decoy, utf8("sentinel")) != PosixNative.REGULAR then throw new AssertionError("the decoy was touched")
        println("guard: the decoy and its sentinel are untouched")
      finally bridge.close(decoy)
      val closed = ConfinedDirectory.open(path, bridge)
      closed.close()
      refused("to wait for an observer whose first call fails")(new Observer(closed).start())
      clear(root)
      if !empty(root) then throw new AssertionError("the fixtures were not removed")

    def populate(ids: Iterable[String]): Unit =
      if live < 0 then
        bridge.mkdir(root, utf8("live"))
        live = bridge.openDirectory(root, utf8("live"))
      val payload = utf8("payload")
      ids.foreach { id =>
        if Thread.interrupted() then throw new InterruptedException
        bridge.mkdir(live, utf8(id))
        val tree = bridge.openDirectory(live, utf8(id))
        try
          val file = bridge.createFile(tree, utf8("file"))
          try bridge.write(file, 0L, payload)
          finally bridge.close(file)
        finally bridge.close(tree)
      }

    /** The enumeration alone: the call the pass makes, on the same directory. */
    def entries(): Int = bridge.entries(live, MaxEntries + 1).length

    /** True when the directory made here is gone with all it held. */
    def remove(): Boolean =
      try
        clear(root)
        removeNamed(parent, name, root)
      finally
        if live >= 0 then bridge.close(live)
        bridge.close(root)
        bridge.close(parent)

  /** A second caller of the same directory: the longest it waited for one call. */
  private final class Observer(directory: ConfinedDirectory):
    @volatile private var running = true
    @volatile private var failure: Throwable = null
    private val longest = new AtomicLong(0L)
    private val calling = new CountDownLatch(1)
    private val thread = new Thread((() =>
      try
        while running do
          val started = System.nanoTime()
          directory.physicalIdentity
          longest.accumulateAndGet(System.nanoTime() - started, math.max(_, _))
          calling.countDown()
          LockSupport.parkNanos(200000L)
      catch case error: Throwable => failure = error
      finally calling.countDown()
    ): Runnable, "cleanup-measurement-observer")
    thread.setDaemon(true)
    /** Returns once the observer has made its first call (the bridge's first use is not a wait); a first call that
      * fails is this method's failure, not a wait without end.
      */
    def start(): Unit =
      thread.start()
      try calling.await()
      catch case interrupted: InterruptedException =>
        running = false
        throw interrupted
      if failure != null then
        thread.join()
        throw new IllegalStateException(s"the observer's call failed: $failure", failure)
      longest.set(0L)
    def stop(): Unit =
      running = false
      thread.join()
    def waited(): Long =
      if failure != null then throw new IllegalStateException(s"the observer's call failed: $failure", failure)
      longest.get

  private def load(): Double = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ').toDouble

  private def calm(ceiling: Double): Double =
    var current = load()
    var polls = 0
    while current >= ceiling do
      if polls % 12 == 0 then println(f"waiting: the 1-minute load is $current%.2f, at or above $ceiling%.0f")
      polls += 1
      Thread.sleep(5000)
      current = load()
    current

  private def identifiers(count: Int): Vector[String] =
    val random = new java.util.SplittableRandom(20261202L)
    val found = scala.collection.mutable.LinkedHashSet.empty[String]
    while found.size < count do found += f"${random.nextLong()}%016x${random.nextLong()}%016x"
    found.toVector

  private def known(ids: Vector[String]): Set[String] =
    var gathered = Set.empty[String]
    ids.grouped(1000).foreach(page => gathered ++= page)
    gathered

  private def milliseconds(nanos: Long): Double = nanos / 1e6

  private def measure(bridge: PosixNative, under: Path, entries: Int, halfRemoved: Boolean, repeat: Int, ceiling: Double): Unit =
    val arrangement = if halfRemoved then "half-removed" else "all-kept"
    val owned = new OwnedRoot(bridge, under)
    try
      println(s"root: ${owned.path} (${Files.getFileStore(owned.path).`type`()}), made by this process and held by descriptor")
      owned.refusals()
      val ids = identifiers(entries)
      val (kept, orphans) = if halfRemoved then ids.splitAt(entries / 2) else (ids, Vector.empty)
      val keep = known(kept)
      val populating = System.nanoTime()
      owned.populate(ids)
      println(f"populated: $entries entries in ${milliseconds(System.nanoTime() - populating)}%.0f ms")
      Using.resource(ConfinedDirectory.open(owned.path, bridge)) { directory =>
        if directory.physicalIdentity != owned.identity then
          throw new IllegalStateException("refused: the product opened another directory than the one this process made")
        val filesystem = directory.filesystemIdentity
        println(f"filesystem: kind 0x${filesystem.kind}%x, device ${filesystem.deviceMajor}:${filesystem.deviceMinor}")
        (1 to repeat).foreach { repetition =>
          val before = calm(ceiling)
          val enumerating = System.nanoTime()
          val listed = owned.entries()
          val enumerated = System.nanoTime() - enumerating
          val observer = new Observer(directory)
          observer.start()
          var elapsed = 0L
          val removed =
            try
              val started = System.nanoTime()
              val count = directory.cleanupChildren(RelativeName.parse("live"), keep, MaxEntries, MaxDepth)
              elapsed = System.nanoTime() - started
              count
            finally observer.stop()
          val waited = observer.waited()
          val remaining = owned.entries()
          println(f"pass: arrangement=$arrangement entries=$listed kept_names=${keep.size} repetition=$repetition " +
            f"load1_before=$before%.2f load1_after=${load()}%.2f enumeration_alone_ms=${milliseconds(enumerated)}%.3f " +
            f"pass_ms=${milliseconds(elapsed)}%.3f removed=$removed remaining=$remaining " +
            f"pass_us_per_entry=${elapsed / 1e3 / listed}%.3f pass_ns_per_entry_squared=${elapsed.toDouble / listed / listed}%.4f " +
            f"observer_longest_wait_ms=${milliseconds(waited)}%.3f")
          if listed != entries || removed != orphans.size || remaining != kept.size then
            throw new IllegalStateException("the arrangement is not the one described: the pass removed or kept something else")
          if repetition < repeat then owned.populate(orphans)
        }
      }
    finally
      val removing = System.nanoTime()
      val gone = owned.remove()
      println(f"removed: the root and all it held in ${milliseconds(System.nanoTime() - removing)}%.0f ms; exists=${Files.exists(owned.path, LinkOption.NOFOLLOW_LINKS)}")
      if !gone then throw new IllegalStateException("refused: the root's name holds another directory than the one this process made; it was left")

  def main(args: Array[String]): Unit =
    def option(name: String): Option[String] =
      val at = args.indexOf(name)
      if at < 0 then None
      else if at + 1 < args.length then Some(args(at + 1))
      else throw new IllegalArgumentException(s"$name needs a value")
    def sizes(name: String): Vector[Int] =
      option(name).toVector.flatMap(_.split(',')).map(_.toInt).map { size =>
        require(size >= 2 && size <= MaxEntries, s"$name: between 2 and $MaxEntries entries")
        size
      }
    val allowed = Set("--shared", "--under", "--kept", "--half-removed", "--repeat", "--load-ceiling")
    require(args.length % 2 == 0 && args.grouped(2).forall(pair => allowed(pair.head)),
      "usage: --shared /absolute/libmanure_posix.so [--under /absolute/parent] [--kept n,...] [--half-removed n,...] [--repeat 3] [--load-ceiling 64]")
    val bridge = PosixNative.shared(option("--shared").getOrElse(throw new IllegalArgumentException("--shared /absolute/libmanure_posix.so required")))
    val under = Path.of(option("--under").getOrElse(System.getProperty("java.io.tmpdir")))
    require(under.isAbsolute && under.normalize() == under, "--under: an absolute path without . or ..")
    val repeat = option("--repeat").fold(3)(_.toInt)
    val ceiling = option("--load-ceiling").fold(64.0)(_.toDouble)
    require(repeat > 0 && ceiling > 0, "positive --repeat and --load-ceiling")
    println(s"runtime: ${System.getProperty("java.vm.name")} ${System.getProperty("java.version")}, " +
      s"${Runtime.getRuntime.availableProcessors()} processors, max heap ${Runtime.getRuntime.maxMemory() / 1048576} MiB")
    println(s"bounds: maxEntries=$MaxEntries maxDepth=$MaxDepth; repetitions=$repeat; load ceiling=$ceiling")
    // A signal ends the run through the `finally` of `measure`: the root is removed before the JVM exits.
    val running = Thread.currentThread()
    Runtime.getRuntime.addShutdownHook(new Thread((() => { running.interrupt(); running.join() }): Runnable, "cleanup-measurement-signal"))
    sizes("--kept").foreach(entries => measure(bridge, under, entries, halfRemoved = false, repeat, ceiling))
    sizes("--half-removed").foreach(entries => measure(bridge, under, entries, halfRemoved = true, repeat, ceiling))
