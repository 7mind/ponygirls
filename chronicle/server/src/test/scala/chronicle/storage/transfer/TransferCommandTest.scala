package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, *}
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.{BasicFileAttributes, PosixFilePermissions}
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*
import scala.util.Using
import PostgresTransferFenceFixture.*
import TransferCommandBindings.{Native, Opener, Release, executing, observedTarget}
import TransferCommandConfig.Target
import TransferCommandTestInputs.*

/** The command end to end on an owned PostgreSQL archive: the real `Main.run` for what needs no store, and
  * `TransferCommand.execute` with a test importer (the in-memory pair that observes the real source) for the runs. */
final class TransferCommandTest extends munit.FunSuite {
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"command PG case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private def refuses(code: Refusal)(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code, code)
  private def names(dir: Path): Set[String] = Using.resource(Files.list(dir))(_.iterator().asScala.map(_.getFileName.toString).toSet)
  private def inode(path: Path): AnyRef = Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS).fileKey()

  /** What the runner did to the test importer, and when to stop or lose a reply. */
  private final class Hooks {
    @volatile var beforePreflight: () => Unit = () => ()
    @volatile var afterReserve: () => Unit = () => ()
    @volatile var afterComplete: () => Unit = () => ()
  }
  private final class Tap(base: StoreImport, hooks: Hooks) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(r: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      IO(hooks.beforePreflight()) *> base.preflight(r, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission).flatTap(_ => IO(hooks.afterReserve()))
    def journal(r: Reservation): IO[Progress] = base.journal(r)
    def committed(r: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(r, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit)
    def fill(r: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = base.fill(r, progress, bounds)
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(r: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(r, witness)
    def complete(v: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] =
      base.complete(v, retirement, root).flatTap(_ => IO(hooks.afterComplete()))
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  private final case class Ran(code: Int, out: List[String], err: List[String]) {
    def text: String = (out ++ err).mkString("\n")
    def refusal: Option[String] = PostgresTransferFenceFixture.code(err)
  }

  private final class World(val f: PostgresTransferFenceFixture.Fixture, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    f.db.initialize()
    val archive: UUID = run(current(f.db).standing) match {
      case SourceStanding.Active(a) => a
      case other => fail(s"unexpected $other")
    }
    val id: FreezeId = FreezeId(uuid())
    val stop = new AtomicBoolean(false)
    val opened = new AtomicInteger(0)
    val hooks = new Hooks
    @volatile var pair: Option[Fixtures.Pair] = None
    @volatile var substitute: Option[UUID] = None
    def json: Json = settings(f.config, archive, scratch)
    def spec(config: Json = json, freeze: FreezeId = id, mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(invocation("config.json", mode, freeze)), config)
    val bindings: PostgresTransferFence.Bindings = run(TransferCommandBindings.source(spec(mode = "run")).use(s => IO.pure(s.authority.bindings)))
    def fence: PostgresTransferFence = current(f.db, bindings)
    def checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)

    private def pairFor(request: TransferCommandBindings.NativeRequest): IO[Fixtures.Pair] = pair.fold {
      val b = request.authority.bindings
      val header = Fixtures.header(Placement.Store).copy(archive = request.archive, deployment = b.deployment, adoption = b.adoption,
        accountKeyIdentity = b.accountKeyIdentity, policy = b.policy)
      Fixtures.observingSource(Fixtures.Seed(header, Vector.empty, Map.empty), Fixtures.Options(), fence.standing).allocated.map(_._1)
        .flatTap(p => IO { pair = Some(p) })
    }(p => IO.pure(p))
    val release: Release = Release(Some(new Opener {
      def open(target: Target, request: TransferCommandBindings.NativeRequest): Resource[IO, Native] = Resource.eval(for {
        _ <- IO(opened.incrementAndGet())
        p <- pairFor(request)
        importer = new Tap(p.target, hooks)
        standing <- importer.standing(Some(request.freeze))
        seen <- IO(observedTarget(request, substitute.fold(p.targetId)(TargetId(_, "fixture", Backend.MongoDB)), Backend.MongoDB, "fixture", standing))
      } yield new Native(seen, importer))
    }), None)

    def invoke(mode: String, config: Json = json, freeze: FreezeId = id): Ran = {
      val file = dir.resolve("config.json")
      Files.writeString(file, config.noSpaces)
      val out, err = ListBuffer.empty[String]
      val started = System.nanoTime()
      val marks = ListBuffer.empty[(String, Long)]
      val code = run(TransferCommand.execute(invocation(file.toString, mode, freeze), release, IO(stop.get()),
        line => IO { out.synchronized(out += line); () },
        line => IO { err.synchronized { err += line; marks += line.split(" phase=").lift(1).getOrElse("-") -> System.nanoTime() }; () }, checkScratch))
      val total = (System.nanoTime() - started) / 1e9
      // Where an invocation's time went: the seconds from each reported phase to the next.
      if (total > 3) println(f"  command '$mode' took $total%.1f s: " + (marks.toList.zip(marks.toList.drop(1) :+ ("end" -> System.nanoTime()))
        .map { case ((phase, at), (_, next)) => f"$phase ${(next - at) / 1e9}%.1f" }.mkString(", ")))
      Ran(code.code, out.toList, err.toList)
    }
    def sourceStanding: SourceStanding = run(fence.standing)
    def targetStanding: TargetStanding = run(pair.get.target.standing(Some(id)))
  }

  private def world[A](use: World => A): A = PostgresTransferFenceFixture.owned { f => scratch { dir =>
    try use(new World(f, dir)) finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala
      .filter(_ != dir).foreach(Files.delete))
  } }

  private def mainRun(args: List[String]): (Int, String, String) = {
    val out, err = new ByteArrayOutputStream
    val (before, beforeErr) = (System.out, System.err)
    System.setOut(new PrintStream(out, true, UTF_8)); System.setErr(new PrintStream(err, true, UTF_8))
    try { val code = run(Main.run(args)).code; (code, out.toString(UTF_8), err.toString(UTF_8)) }
    finally { System.setOut(before); System.setErr(beforeErr) }
  }

  test("Main.run: a malformed invocation is exit 2 and a valid request for an unreleased store is NotReady before any freeze") {
    timed("not ready") { world { w =>
      val canary = "sk-canary-6e1f0c2d"
      def written(config: Json, name: String): String = {
        val file = w.dir.resolve(name)
        Files.writeString(file, config.noSpaces)
        file.toString
      }
      val good = written(w.json, "good.json")
      val text = w.id.value.toString
      // Each is refused by its own member, as the loader types it; Main.run turns every one of them into exit 2.
      val malformed = List(
        List("migrate-store") -> "arguments",
        List("migrate-store", good, "walk", text) -> "mode",
        List("migrate-store", good, "run", "not-a-uuid") -> "freeze-id",
        List("migrate-store", good, "run", text, "extra") -> "arguments",
        List("migrate-store", w.dir.resolve("absent.json").toString, "run", text) -> "CONFIG.json",
        List("migrate-store", written(put(w.json, "files", Json.fromString("external")), "files.json"), "run", text) -> "CONFIG.json",
        List("migrate-store", written(put(w.json, "storage", Json.fromString("memory")), "memory.json"), "run", text) -> "storage",
        List("migrate-store", written(put(w.json, canary, Json.True), "canary.json"), "run", text) -> "CONFIG.json")
      malformed.foreach { (args, member) =>
        assertEquals(intercept[TransferCommandConfig.Invalid](run(TransferCommandConfig.load(args))).member, member)
        val (code, out, err) = mainRun(args)
        assertEquals(code, 2)
        assertEquals(out, "")
        assert(err.nonEmpty && !err.contains(canary))
      }
      // Both unreleased stores, an empty archive: refused as NotReady, and nothing is frozen or created.
      val clickhouseOnly = put(without(w.json, "mongodb"), "clickhouse", TransferCommandTestInputs.clickhouse)
      List(w.json -> "mongo.json", clickhouseOnly -> "clickhouse.json").foreach { (config, name) =>
        refuses(Refusal.NotReady)(executing(w.spec(config, w.id, "run"), TransferCommand.shipped, Bounds.Production, w.checkScratch).use(IO.pure))
        val (code, out, err) = mainRun(List("migrate-store", written(config, name), "run", text))
        assertEquals(code, 1)
        assertEquals(out, "")
        assert(err.nonEmpty && !err.contains(PgFixtures.databasePassword) && !err.contains(w.scratch.toString) && !err.contains(w.f.config.jdbcUrl))
      }
      assertEquals(w.sourceStanding, SourceStanding.Active(w.archive): SourceStanding)
      assertEquals(names(w.scratch), Set.empty[String])
    } }
  }

  test("a test importer carries run to completion; a lost Complete reply is recovered as the original decision after the serving head moved") {
    timed("lost complete") { world { w =>
      w.hooks.afterComplete = () => throw TransferFailure(Refusal.Interrupted)
      val lost = w.invoke("run")
      assertEquals(lost.code, 1)
      assert(lost.out.isEmpty)
      val SourceStanding.Retired(retirement) = w.sourceStanding: @unchecked
      val TargetStanding.Complete(decision) = w.targetStanding: @unchecked
      assertEquals(decision.retirement, retirement)
      w.hooks.afterComplete = () => ()
      run(w.pair.get.ordinaryWrite)
      val again = w.invoke("resume")
      assertEquals(again.code, 0)
      assert(again.out.nonEmpty && again.out.forall(_.contains(decision.retirement.reservation.root.hex)))
      assertEquals(w.targetStanding, TargetStanding.Complete(decision): TargetStanding)
      // The same decision is told again, by an exact resume, and never relabelled by a different request.
      assertEquals(w.invoke("resume").out, again.out)
      assertEquals(w.invoke("cancel").refusal, Some(Refusal.WrongRetirement.toString))
      assertEquals(w.invoke("run").refusal, Some(Refusal.SourceChanged.toString))
      assert(names(w.scratch).subsetOf(Set("lock")))
      assert(!(again.text + lost.text).contains(PgFixtures.databasePassword))
    } }
  }

  test("an interrupted run resumes only against the same policy and the same target, and continues the reservation it made") {
    timed("resume") { world { w =>
      w.hooks.afterReserve = () => w.stop.set(true)
      val first = w.invoke("run")
      assertEquals(first.code, 1)
      w.stop.set(false); w.hooks.afterReserve = () => ()
      val SourceStanding.Frozen(frozen) = w.sourceStanding: @unchecked
      val reserved = w.targetStanding
      assert(reserved.isInstanceOf[TargetStanding.Reserved])
      val opens = w.opened.get()
      // Only the inherited indexing policy differs: the saved binding is not the configured one.
      val policy = w.invoke("resume", put(w.json, "indexing", Json.obj("defaultEnabled" -> Json.False)))
      assertEquals(policy.refusal, Some(Refusal.Deployment.toString))
      // The same name now holds another database.
      w.substitute = Some(uuid())
      assertEquals(w.invoke("resume").refusal, Some(Refusal.TargetChanged.toString))
      w.substitute = None
      assertEquals(w.targetStanding, reserved)
      assertEquals(w.sourceStanding, SourceStanding.Frozen(frozen): SourceStanding)
      assert(w.opened.get() > opens)
      val done = w.invoke("resume")
      assertEquals(done.code, 0)
      val TargetStanding.Complete(c) = w.targetStanding: @unchecked
      assertEquals(c.retirement.reservation, reserved.asInstanceOf[TargetStanding.Reserved].reservation)
      // A fresh run for a consumed ID is refused, and it never starts a second freeze.
      assertEquals(w.invoke("run").refusal, Some(Refusal.SourceChanged.toString))
    } }
  }

  test("a cancellation whose thaw reply was lost is recovered by the exact cancel; a wrong endpoint cannot, and the scratch is cleaned in place") {
    timed("lost thaw") { world { w =>
      w.hooks.beforePreflight = () => w.stop.set(true)
      assertEquals(w.invoke("run").code, 1)
      w.stop.set(false); w.hooks.beforePreflight = () => ()
      val lock = w.scratch.resolve("lock")
      assert(Files.exists(lock))
      val key = inode(lock)
      val SourceStanding.Frozen(frozen) = w.sourceStanding: @unchecked
      // A resume never starts a freeze, even where the source turns out Active: the cancellation commits everywhere
      // under it, and its reply is never seen by this process.
      run(executing(w.spec(mode = "resume"), w.release, Bounds.Production, w.checkScratch).use { x => for {
        c <- w.fence.beginCancel(w.id)
        d <- x.target.disable(c)
        _ <- w.fence.thaw(c, d, None)
        _ <- IO(assertEquals(c.frozen, frozen))
        _ <- IO(refuses(Refusal.SourceChanged)(x.source.freeze(x.request)))
      } yield () })
      assertEquals(w.sourceStanding, SourceStanding.Active(w.archive): SourceStanding)
      val stray = Files.createFile(w.scratch.resolve("pending-stray"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
      val before = w.opened.get()
      val wrong = w.invoke("cancel", put(w.json, "mongodb", put(TransferCommandTestInputs.mongo, "database", Json.fromString("replacement"))))
      assertEquals(wrong.refusal, Some(Refusal.TargetChanged.toString))
      assertEquals(w.opened.get(), before)
      val pending = w.invoke("cancel")
      assertEquals(pending.code, 1)
      assert(pending.out.isEmpty && pending.err.exists(l => l.contains("cleanup-pending") && l.contains("retry=cancel")))
      assertEquals(pending.refusal, Some(Refusal.SourceLayout.toString))
      assertEquals(w.sourceStanding, SourceStanding.Active(w.archive): SourceStanding)
      Files.delete(stray)
      val done = w.invoke("cancel")
      assertEquals(done.code, 0)
      assert(done.out.nonEmpty && done.err.forall(!_.contains("refused")))
      assert(names(w.scratch).subsetOf(Set("lock")) && inode(lock) == key)
      assertEquals(w.invoke("run").refusal, Some(Refusal.SourceChanged.toString))
    } }
  }

  test("a cancellation can neither start a freeze nor retire, and a plain cancel returns the frozen source to Active") {
    timed("cancel limits") { world { w =>
      w.hooks.beforePreflight = () => w.stop.set(true)
      assertEquals(w.invoke("run").code, 1)
      w.stop.set(false); w.hooks.beforePreflight = () => ()
      val SourceStanding.Frozen(frozen) = w.sourceStanding: @unchecked
      val reservation = Reservation(frozen, digest("not the sealed archive"))
      run(executing(w.spec(mode = "cancel"), w.release, Bounds.Production, w.checkScratch).use { x => IO {
        refuses(Refusal.SourceChanged)(x.source.freeze(x.request))
        refuses(Refusal.WrongRetirement)(x.source.retire(reservation, proof(reservation)))
        refuses(Refusal.NotImporting)(x.target.fill(reservation, Progress.Initial, Bounds.Production))
        assertEquals(run(x.source.standing), SourceStanding.Frozen(frozen): SourceStanding)
      } })
      val done = w.invoke("cancel")
      assertEquals(done.code, 0)
      assertEquals(w.sourceStanding, SourceStanding.Active(w.archive): SourceStanding)
      assert(w.targetStanding.isInstanceOf[TargetStanding.Disabled])
    } }
  }
}
