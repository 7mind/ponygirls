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
import scala.concurrent.duration.*
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*
import scala.util.Using
import PostgresTransferFenceFixture.*
import StoreMigration.{CleanupFailure, Result}
import TransferCommandBindings.{Native, Opener, Release, executing, observedTarget}
import TransferCommandConfig.Target
import TransferCommandTestInputs.*

/** An owned PostgreSQL archive, the real command, and an in-memory test importer that observes the real source. */
private[transfer] object TransferCommandWorld {
  def run[A](io: IO[A]): A = io.unsafeRunSync()
  def die(message: String): Nothing = throw new AssertionError(message)
  def need(ok: Boolean, message: String): Unit = if (!ok) die(message)
  def names(dir: Path): Set[String] = Using.resource(Files.list(dir))(_.iterator().asScala.map(_.getFileName.toString).toSet)
  def inode(path: Path): AnyRef = Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS).fileKey()
  def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  /** What the runner did to the test importer, and when to stop or lose a reply. */
  final class Hooks {
    @volatile var beforePreflight: () => Unit = () => ()
    @volatile var afterReserve: () => Unit = () => ()
    @volatile var afterComplete: () => Unit = () => ()
  }
  final class Tap(base: StoreImport, hooks: Hooks) extends StoreImport {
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

  final case class Ran(code: Int, out: List[String], err: List[String]) {
    def text: String = (out ++ err).mkString("\n")
    def refusal: Option[String] = PostgresTransferFenceFixture.code(err)
  }

  final class World(val f: PostgresTransferFenceFixture.Fixture, val dir: Path) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
    f.db.initialize()
    val archive: UUID = run(current(f.db).standing) match {
      case SourceStanding.Active(a) => a
      case other => die(s"unexpected $other")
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
        .filter { case ((_, at), (_, next)) => next - at > 1000000000L }.map { case ((phase, at), (_, next)) => f"$phase ${(next - at) / 1e9}%.1f" }.mkString(", ")))
      Ran(code.code, out.toList, err.toList)
    }
    def sourceStanding: SourceStanding = run(fence.standing)
    def targetStanding: TargetStanding = run(pair.get.target.standing(Some(id)))
  }

  def inWorld[A](use: World => A): A = PostgresTransferFenceFixture.owned { f => scratch { dir =>
    try use(new World(f, dir)) finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala
      .filter(_ != dir).foreach(Files.delete))
  } }

  def mainRun(args: List[String]): (Int, String, String) = {
    val out, err = new ByteArrayOutputStream
    val (before, beforeErr) = (System.out, System.err)
    System.setOut(new PrintStream(out, true, UTF_8)); System.setErr(new PrintStream(err, true, UTF_8))
    try { val code = run(Main.run(args)).code; (code, out.toString(UTF_8), err.toString(UTF_8)) }
    finally { System.setOut(before); System.setErr(beforeErr) }
  }
}

final class TransferCommandTest extends munit.FunSuite {
  // The slowest case (an interrupted run is resumed only against the same policy and the same target) completed in
  // 14.6 s to 19.7 s in twelve runs on 15 December 2026 under the default 30 s. Three times the largest, rounded up to
  // 15 s (Q619). Set by the coordinator on 16 December.
  override val munitTimeout = 60.seconds
  import TransferCommandWorld.*

  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"command PG case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private def refuses(code: Refusal)(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code, code)
  /** No opener in any slot, given explicitly: what a store's slot answers while its release leaf registers nothing. */
  private val unreleased = Release(None, None, None, None)
  /** `migrate-store` as `Main.run` runs it, with the registry the case gives: exit status, standard output and error. */
  private def command(args: List[String], release: Release): (Int, String, String) = {
    val (out, err) = (new StringBuilder, new StringBuilder)
    def to(sink: StringBuilder): String => IO[Unit] = line => IO { sink.append(line).append('\n'); () }
    val code = run(TransferCommand.execute(args, release, IO.pure(false), to(out), to(err))).code
    (code, out.toString, err.toString)
  }

  test("Main.run: a malformed invocation is exit 2; a valid request for a store with no opener is NotReady before any freeze") {
    timed("not ready") { inWorld { w =>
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
      // Either store with no opener, an empty archive: refused as NotReady, and nothing is frozen or created. Each store's
      // shipped slots are its own pair cases' (the release leaves hold them).
      val clickhouseOnly = put(without(w.json, "mongodb"), "clickhouse", TransferCommandTestInputs.clickhouse)
      List(w.json -> "mongo.json", clickhouseOnly -> "clickhouse.json").foreach { (config, name) =>
        refuses(Refusal.NotReady)(executing(w.spec(config, w.id, "run"), unreleased, Bounds.Production, w.checkScratch).use(IO.pure))
        val (code, out, err) = command(List("migrate-store", written(config, name), "run", text), unreleased)
        assertEquals(code, 1)
        assertEquals(out, "")
        assert(err.contains(s"code=${Refusal.NotReady}"), err)
        assert(err.nonEmpty && !err.contains(PgFixtures.databasePassword) && !err.contains(w.scratch.toString) && !err.contains(w.f.config.jdbcUrl))
      }
      assertEquals(w.sourceStanding, SourceStanding.Active(w.archive): SourceStanding)
      assertEquals(names(w.scratch), Set.empty[String])
    } }
  }

  test("an interrupted run is resumed only against the same policy and the same target; neither refusal reserves, retires or writes") {
    timed("reserved target") { inWorld { w =>
      w.hooks.afterReserve = () => w.stop.set(true)
      val first = w.invoke("run")
      assertEquals(first.code, 1)
      w.stop.set(false); w.hooks.afterReserve = () => ()
      val SourceStanding.Frozen(frozen) = w.sourceStanding: @unchecked
      val reserved = w.targetStanding
      assert(reserved.isInstanceOf[TargetStanding.Reserved])
      val opens = w.opened.get()
      // Only the inherited indexing policy differs: the saved binding is not the configured one, and no store is opened.
      val policy = w.invoke("resume", put(w.json, "indexing", Json.obj("defaultEnabled" -> Json.False)))
      assertEquals(policy.refusal, Some(Refusal.Deployment.toString))
      assertEquals(w.opened.get(), opens)
      // The same name now holds another database.
      w.substitute = Some(uuid())
      assertEquals(w.invoke("resume").refusal, Some(Refusal.TargetChanged.toString))
      w.substitute = None
      assert(w.opened.get() > opens)
      assertEquals(w.targetStanding, reserved)
      assertEquals(w.sourceStanding, SourceStanding.Frozen(frozen): SourceStanding)
    } }
  }

  test("a cancellation whose thaw reply was lost is recovered by the exact cancel; a wrong endpoint cannot, and the scratch is cleaned in place") {
    timed("lost thaw") { inWorld { w =>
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
    timed("cancel limits") { inWorld { w =>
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

  test("every result of the runner is one status and its lines; a failure is told by its code, an unknown outcome stays unknown, no text escapes") {
    val request = PostgresTransferFenceFixture.request()
    val frozen = Frozen(request, Fixtures.header(Placement.Store).copy(freeze = request.id.value))
    val reservation = Reservation(frozen, digest("sealed root"))
    val verified = proof(reservation)
    val complete = Complete(verified, Retirement(reservation, verified, uuid()), NativeHead(reservation.target, 10, Vector(3.toByte)), None)
    val negative = NegativeDecision(Cancelling(frozen, uuid()), Disabled(request.id, request.successor, uuid()))
    val closed = ClosedCancellation(negative, None)
    val cancelled: Result = Result.Cancelled(closed)
    val canary = "sk-canary-0f3a91"
    def told(mode: TransferCommandConfig.Mode, outcome: Either[Throwable, Result], counts: Option[(Long, Long)] = None) = {
      val out, err = ListBuffer.empty[String]
      val code = run(TransferCommand.conclude(mode, request.id.value, outcome, Some("Verify"), counts,
        line => IO { out += line; () }, line => IO { err += line; () })).code
      assert(!(out ++ err).exists(_.contains(canary)))
      (code, out.toList, err.toList)
    }
    import TransferCommandConfig.Mode
    val (done, finishedOut, finishedErr) = told(Mode.Run, Right(Result.Finished(complete)), Some((12L, 34L)))
    assertEquals((done, finishedOut.size, finishedErr), (0, 1, Nil))
    assert(finishedOut.head.contains(complete.retirement.reservation.root.hex))
    assertEquals(told(Mode.Resume, Right(Result.Finished(complete)))._1, 0)
    val (undone, cancelledOut, cancelledErr) = told(Mode.Cancel, Right(cancelled))
    assertEquals((undone, cancelledOut.size, cancelledErr), (0, 1, Nil))
    assertNotEquals(cancelledOut, finishedOut)
    // A decision that is the other one than was asked for is told, and is not the requested success.
    assertEquals(told(Mode.Cancel, Right(Result.Finished(complete)))._1, 1)
    assertEquals(told(Mode.Run, Right(cancelled))._1, 1)
    // A durable decision whose cleanup failed names the decision, the code and the exact retry mode.
    val (pendingCode, pendingOut, pendingErr) = told(Mode.Run, Right(Result.CleanupIncomplete(TransferTerminal.Completed(complete), CleanupFailure(Refusal.SourceLayout))))
    assertEquals((pendingCode, pendingOut), (1, Nil))
    assertEquals(PostgresTransferFenceFixture.code(pendingErr), Some(Refusal.SourceLayout.toString))
    assert(pendingErr.exists(_.contains("retry=resume")))
    val (_, _, cancelPending) = told(Mode.Cancel, Right(Result.CleanupIncomplete(TransferTerminal.Cancelled(closed), CleanupFailure(Refusal.SourceBusy))))
    assert(cancelPending.exists(_.contains("retry=cancel")))
    // Refusals carry their code, kind and range; an interruption carries none, and is unknown.
    val (refusedCode, _, refusedErr) = told(Mode.Resume, Left(TransferFailure(Refusal.ManifestMismatch, Some(Kind.User), Some(3))))
    assertEquals((refusedCode, PostgresTransferFenceFixture.code(refusedErr)), (1, Some(Refusal.ManifestMismatch.toString)))
    val (interruptedCode, _, interruptedErr) = told(Mode.Resume, Left(TransferFailure(Refusal.Interrupted)))
    assertEquals((interruptedCode, PostgresTransferFenceFixture.code(interruptedErr)), (1, None))
    // Whatever else a native store raised is unknown and says nothing of its text.
    val (strangeCode, _, strangeErr) = told(Mode.Run, Left(new RuntimeException(canary)))
    assertEquals((strangeCode, PostgresTransferFenceFixture.code(strangeErr), strangeErr.nonEmpty), (1, None, true))
    assertEquals(told(Mode.Run, Left(TransferCommandConfig.Invalid("transfer.scratchDirectory")))._1, 2)
  }
}

/** The completed runs of the command, end to end, on an owned PostgreSQL archive. A completed run takes about 35 s at
  * a load of 30 (seal, preflight, sixty copy units, readback, re-seal at retirement), so these cases are a class of
  * their own and the short cases keep munit's default bound. Where an invocation took longer than 3 s, the seconds
  * from each phase to the next are printed. */
final class TransferCommandCompletedRunTest extends munit.FunSuite {
  import TransferCommandWorld.*

  // Each case holds a completed run against the real PostgreSQL. Completed on 14 December 2026 in 35.5 s (resume after
  // the reservation), 31.7 s (run) and 30.1 s (lost Complete) at a host load of 8 to 15, and in 37.5 s and 41.3 s at
  // load 30. Three times the largest, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout = 135.seconds

  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"command PG completed-run case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private def refused(ran: Ran, code: Refusal): Unit = {
    assertEquals(ran.code, 1)
    assertEquals(ran.refusal, Some(code.toString))
  }
  private val Completed = "completed source=retired target=complete"

  test("a run reaches Complete with one completed line and the sealed counts; the same decision is told again; a cancel after it is refused") {
    timed("run") { inWorld { w =>
      val done = w.invoke("run")
      assertEquals(done.code, 0)
      assertEquals(done.out.size, 1)
      assert(done.out.head.contains(Completed))
      assert(done.err.exists(_.contains("sealed records=")))
      assert(done.err.forall(!_.contains("refused")))
      val SourceStanding.Retired(retirement) = w.sourceStanding: @unchecked
      val TargetStanding.Complete(decision) = w.targetStanding: @unchecked
      assertEquals(decision.retirement, retirement)
      assert(done.out.head.contains(decision.retirement.reservation.root.hex))
      val again = w.invoke("resume")
      assertEquals((again.code, again.out.size), (0, 1))
      assert(again.out.head.contains(Completed) && again.out.head.contains(decision.retirement.reservation.root.hex))
      refused(w.invoke("cancel"), Refusal.WrongRetirement)
      refused(w.invoke("run"), Refusal.SourceChanged)
      assertEquals(w.sourceStanding, SourceStanding.Retired(retirement): SourceStanding)
      assert(names(w.scratch).subsetOf(Set("lock")))
      assert(!(done.text + again.text).contains(PgFixtures.databasePassword) && !done.text.contains(w.scratch.toString))
    } }
  }

  test("a lost Complete reply, then a serving write: resume recovers the original decision, not a comparison with live rows") {
    timed("lost complete") { inWorld { w =>
      w.hooks.afterComplete = () => throw TransferFailure(Refusal.Interrupted)
      val lost = w.invoke("run")
      assertEquals(lost.code, 1)
      assert(lost.out.isEmpty && lost.err.exists(_.contains("status=unknown")))
      val SourceStanding.Retired(retirement) = w.sourceStanding: @unchecked
      val TargetStanding.Complete(decision) = w.targetStanding: @unchecked
      assertEquals(decision.retirement, retirement)
      w.hooks.afterComplete = () => ()
      run(w.pair.get.ordinaryWrite)
      val again = w.invoke("resume")
      assertEquals((again.code, again.out.size), (0, 1))
      assert(again.out.head.contains(Completed) && again.out.head.contains(decision.retirement.reservation.root.hex))
      assertEquals(w.targetStanding, TargetStanding.Complete(decision): TargetStanding)
      assertEquals(w.invoke("resume").out, again.out)
      refused(w.invoke("cancel"), Refusal.WrongRetirement)
      refused(w.invoke("run"), Refusal.SourceChanged)
      assert(names(w.scratch).subsetOf(Set("lock")))
      assert(!(again.text + lost.text).contains(PgFixtures.databasePassword) && !again.text.contains(w.scratch.toString))
    } }
  }

  test("a run interrupted after the reservation is continued by the exact resume to the reserved transfer's Complete") {
    timed("resume after reserve") { inWorld { w =>
      w.hooks.afterReserve = () => w.stop.set(true)
      val first = w.invoke("run")
      assertEquals(first.code, 1)
      assert(first.out.isEmpty && first.err.exists(_.contains("status=unknown")))
      w.stop.set(false); w.hooks.afterReserve = () => ()
      val reserved = w.targetStanding.asInstanceOf[TargetStanding.Reserved]
      val done = w.invoke("resume")
      assertEquals((done.code, done.out.size), (0, 1))
      assert(done.out.head.contains(Completed))
      val TargetStanding.Complete(c) = w.targetStanding: @unchecked
      assertEquals(c.retirement.reservation, reserved.reservation)
      assert(done.out.head.contains(c.retirement.reservation.root.hex))
      refused(w.invoke("run"), Refusal.SourceChanged)
    } }
  }
}
