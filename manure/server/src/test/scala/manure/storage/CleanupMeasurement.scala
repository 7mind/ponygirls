package manure.storage

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.*
import java.nio.file.attribute.BasicFileAttributes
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
  * Everything it creates or removes lies under one temporary directory that this process made (`OwnedRoot`): no path
  * to work on is taken from an argument; `--under` names only the parent of that new directory (the file system).
  * It waits while the host's 1-minute load is at or above `--load-ceiling` (64) and prints the load of every pass.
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

  /** The only place this measurement creates or removes anything. The directory is made here, by this process;
    * `inside` is the guard every creation and removal passes through.
    */
  private final class OwnedRoot(under: Path):
    val path: Path = Files.createTempDirectory(under, Prefix).toRealPath()
    private val identity = key(path)
    private def key(directory: Path): AnyRef =
      Files.readAttributes(directory, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS).fileKey()

    /** Refuses every path that is not strictly inside the directory made above, and that directory once replaced. */
    def inside(candidate: Path): Path =
      if !candidate.isAbsolute || candidate.normalize() != candidate || candidate == path || !candidate.startsWith(path) then
        throw new IllegalArgumentException("refused: not inside the measurement's own temporary root")
      if !path.getFileName.toString.startsWith(Prefix) || key(path) != identity then
        throw new IllegalStateException("refused: the measurement's temporary root is not the directory it made")
      candidate

    /** The guard shown at work before anything is created; a path it accepted would end the run here. */
    def refusals(): Unit =
      val foreign = Vector(
        "the root's parent" -> path.getParent,
        "the root itself" -> path,
        "a sibling whose name starts with the root's" -> path.resolveSibling(path.getFileName.toString + "-other"),
        "a path that leaves the root by .." -> path.resolve("live/../../elsewhere"),
        "a relative path" -> Path.of("live"),
        "the file system's root" -> path.getRoot)
      foreign.foreach { (label, candidate) =>
        val refused = try { inside(candidate); false } catch case _: IllegalArgumentException => true
        if !refused then throw new IllegalStateException(s"guard accepted $label")
        println(s"guard: refuses $label")
      }

    def remove(): Unit =
      val visitor = new SimpleFileVisitor[Path]: // links are not followed
        override def visitFile(file: Path, attributes: BasicFileAttributes): FileVisitResult =
          Files.delete(inside(file))
          FileVisitResult.CONTINUE
        override def postVisitDirectory(directory: Path, error: java.io.IOException): FileVisitResult =
          if error != null then throw error
          if directory != path then Files.delete(inside(directory))
          FileVisitResult.CONTINUE
      Files.walkFileTree(path, visitor)
      if !path.getFileName.toString.startsWith(Prefix) || key(path) != identity then
        throw new IllegalStateException("refused: the measurement's temporary root is not the directory it made")
      Files.delete(path)

  /** A second caller of the same directory: the longest it waited for one call. */
  private final class Observer(directory: ConfinedDirectory):
    @volatile private var running = true
    private val longest = new AtomicLong(0L)
    private val calling = new CountDownLatch(1)
    private val thread = new Thread((() =>
      while running do
        val started = System.nanoTime()
        directory.physicalIdentity
        longest.accumulateAndGet(System.nanoTime() - started, math.max(_, _))
        calling.countDown()
        LockSupport.parkNanos(200000L)
    ): Runnable, "cleanup-measurement-observer")
    /** Returns once the observer has made its first call (the bridge's first use is not a wait). */
    def start(): Unit =
      thread.start()
      calling.await()
      longest.set(0L)
    def stop(): Long =
      running = false
      thread.join()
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

  private def populate(owned: OwnedRoot, live: Path, ids: Iterable[String]): Unit =
    val payload = "payload".getBytes(UTF_8)
    ids.foreach { id =>
      val tree = Files.createDirectory(owned.inside(live.resolve(id)))
      Files.write(owned.inside(tree.resolve("file")), payload)
    }

  private def enumerate(bridge: PosixNative, directory: Path): Int =
    val fd = bridge.openRoot(directory.toString.getBytes(UTF_8))
    try bridge.entries(fd, MaxEntries + 1).length
    finally bridge.close(fd)

  private def milliseconds(nanos: Long): Double = nanos / 1e6

  private def measure(bridge: PosixNative, under: Path, entries: Int, halfRemoved: Boolean, repeat: Int, ceiling: Double): Unit =
    val arrangement = if halfRemoved then "half-removed" else "all-kept"
    val owned = new OwnedRoot(under)
    try
      println(s"root: ${owned.path} (${Files.getFileStore(owned.path).`type`()}), made by this process")
      owned.refusals()
      val live = Files.createDirectory(owned.inside(owned.path.resolve("live")))
      val ids = identifiers(entries)
      val (kept, orphans) = if halfRemoved then ids.splitAt(entries / 2) else (ids, Vector.empty)
      val keep = known(kept)
      val populating = System.nanoTime()
      populate(owned, live, ids)
      println(f"populated: $entries entries in ${milliseconds(System.nanoTime() - populating)}%.0f ms")
      Using.resource(ConfinedDirectory.open(owned.path, bridge)) { directory =>
        val filesystem = directory.filesystemIdentity
        println(f"filesystem: kind 0x${filesystem.kind}%x, device ${filesystem.deviceMajor}:${filesystem.deviceMinor}")
        (1 to repeat).foreach { repetition =>
          val before = calm(ceiling)
          val enumerating = System.nanoTime()
          val listed = enumerate(bridge, live)
          val enumerated = System.nanoTime() - enumerating
          val observer = new Observer(directory)
          observer.start()
          val started = System.nanoTime()
          val removed = directory.cleanupChildren(RelativeName.parse("live"), keep, MaxEntries, MaxDepth)
          val elapsed = System.nanoTime() - started
          val waited = observer.stop()
          val remaining = enumerate(bridge, live)
          println(f"pass: arrangement=$arrangement entries=$listed kept_names=${keep.size} repetition=$repetition " +
            f"load1_before=$before%.2f load1_after=${load()}%.2f enumeration_alone_ms=${milliseconds(enumerated)}%.3f " +
            f"pass_ms=${milliseconds(elapsed)}%.3f removed=$removed remaining=$remaining " +
            f"pass_us_per_entry=${elapsed / 1e3 / listed}%.3f pass_ns_per_entry_squared=${elapsed.toDouble / listed / listed}%.4f " +
            f"observer_longest_wait_ms=${milliseconds(waited)}%.3f")
          if listed != entries || removed != orphans.size || remaining != kept.size then
            throw new IllegalStateException("the arrangement is not the one described: the pass removed or kept something else")
          if repetition < repeat then populate(owned, live, orphans)
        }
      }
    finally
      val removing = System.nanoTime()
      owned.remove()
      println(f"removed: the root and all it held in ${milliseconds(System.nanoTime() - removing)}%.0f ms; exists=${Files.exists(owned.path, LinkOption.NOFOLLOW_LINKS)}")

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
    require(under.isAbsolute && Files.isDirectory(under), "--under: an existing absolute directory")
    val repeat = option("--repeat").fold(3)(_.toInt)
    val ceiling = option("--load-ceiling").fold(64.0)(_.toDouble)
    require(repeat > 0 && ceiling > 0, "positive --repeat and --load-ceiling")
    println(s"runtime: ${System.getProperty("java.vm.name")} ${System.getProperty("java.version")}, " +
      s"${Runtime.getRuntime.availableProcessors()} processors, max heap ${Runtime.getRuntime.maxMemory() / 1048576} MiB")
    println(s"bounds: maxEntries=$MaxEntries maxDepth=$MaxDepth; repetitions=$repeat; load ceiling=$ceiling")
    sizes("--kept").foreach(entries => measure(bridge, under, entries, halfRemoved = false, repeat, ceiling))
    sizes("--half-removed").foreach(entries => measure(bridge, under, entries, halfRemoved = true, repeat, ceiling))
