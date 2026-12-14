package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import chronicle.{Fixtures as _, *}
import chronicle.storage.transfer.Admission
import chronicle.storage.files.{ByteFailure, DiskByteFixture, DiskImmutableBytes, RootBinding}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.lang.reflect.{InvocationTargetException, Proxy}
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.{BasicFileAttributes, PosixFilePermissions}
import java.sql.{Connection, DriverManager, SQLException}
import java.util.{Properties, UUID}
import java.util.concurrent.{CountDownLatch, FutureTask, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import ponygirls.runtime.JdbcConnectionFactory
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import LostTargetCancellation.{Closed, Confirmation, Decision}
import PostgresTransferFenceFixture.*
import TransferCommandBindings.{FilesOpener, Native, NativeRequest, Opener, Release, Seams}
import TransferCommandConfig.Target
import TransferCommandTestInputs.*
import TransferCommandWorld.{World, Ran, inWorld, load, names, inode, die, run}

/** The explicit "target is lost" cancel, on an owned PostgreSQL archive and the real command. Every call of the command
  * goes through `TransferCommand.executeAround`; the opener of a release is a test double that counts its calls. */
private[transfer] object LostTargetWorld {
  val Flag = TransferCommandConfig.LostFlag
  val Canary = "sk-canary-lost-5d2e"
  val production: Seams = TransferCommandBindings.productionSeams
  /** The identity of the in-memory test target (`Fixtures.observingSource`), which the world's release observes. */
  val target: TargetId = TargetId(Fixtures.id(111), "fixture", Backend.MongoDB)

  /** A release whose opener cannot acquire its target; every call is counted, none observes anything. */
  def failing(calls: AtomicInteger, failure: Throwable): Release = Release(Some(new Opener {
    def open(t: Target, request: NativeRequest): Resource[IO, Native] =
      Resource.eval(IO(calls.incrementAndGet()) *> IO.raiseError[Native](failure))
  }), None)
  def failing(calls: AtomicInteger): Release = failing(calls, new RuntimeException(Canary))

  /** The world's own opener, with a step of the test before it opens, and the importer it hands over wrapped. */
  def opening(w: World)(before: IO[Unit])(wrap: StoreImport => StoreImport): Release = Release(Some(new Opener {
    def open(t: Target, request: NativeRequest): Resource[IO, Native] =
      Resource.eval(before).flatMap(_ => w.release.mongo.get.open(t, request)).map(n => new Native(n.observed, wrap(n.importer)))
  }), None)

  class Forwarding(val base: StoreImport) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(r: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = base.preflight(r, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(r: Reservation): IO[Progress] = base.journal(r)
    def committed(r: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(r, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit)
    def fill(r: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = base.fill(r, progress, bounds)
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(r: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(r, witness)
    def complete(v: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(v, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  def callWith(dir: Path, config: Json, release: Release, stop: IO[Boolean], check: Path => Path, locate: Path => DiskImmutableBytes.Location,
      seams: Seams, args: String*): Ran = {
    val file = dir.resolve("config.json")
    Files.writeString(file, config.noSpaces)
    val out, err = ListBuffer.empty[String]
    val code = run(TransferCommand.executeAround(List("migrate-store", file.toString) ++ args, release, stop,
      line => IO { out.synchronized(out += line); () }, line => IO { err.synchronized(err += line); () }, check, locate, seams))
    Ran(code.code, out.toList, err.toList)
  }
  def callAs(w: World, release: Release, config: Json, seams: Seams, args: String*): Ran =
    callWith(w.dir, config, release, IO(w.stop.get()), w.checkScratch, DiskImmutableBytes.location, seams, args*)
  def call(w: World, release: Release, args: String*): Ran = callAs(w, release, w.json, production, args*)
  def cancel(w: World, release: Release, id: FreezeId): Ran = call(w, release, "cancel", id.value.toString)
  def declare(w: World, release: Release, id: FreezeId, h: String): Ran = call(w, release, "cancel", id.value.toString, Flag, h)

  def freezeAs(w: World, id: FreezeId): Frozen = run(w.fence.freeze(FreezeRequest(id, target, Placement.Store)))
  def freeze(w: World): Frozen = freezeAs(w, w.id)
  def hinted(ran: Ran): Option[String] =
    ran.err.iterator.flatMap(_.split(" ").iterator).find(_.startsWith("confirm-target-lost=")).map(_.stripPrefix("confirm-target-lost="))

  def receipts(f: PostgresTransferFenceFixture.Fixture): List[(String, String)] = f.db.transaction(c =>
    Sql.rows(c, "SELECT freeze_id::text, receipt::text FROM ch_transfer_cancellations ORDER BY 1")(r => (r.getString(1), r.getString(2))))
  /** True when a write is refused by the unconditional source guard; any other answer is not that guard. */
  def fenced(f: PostgresTransferFenceFixture.Fixture): Boolean = Using.resource(f.connection()) { c =>
    try { Sql.exec(c, "DELETE FROM ch_model_minutes WHERE false"); false }
    catch { case e: SQLException => e.getSQLState == PostgresTransferFence.GuardState }
  }

  /** Real connections of a pool whose statements, commits and commit replies a case can watch, stop or fail. */
  final class Cut extends JdbcConnectionFactory {
    @volatile var preparing: String => Unit = _ => ()
    @volatile var committing: () => Unit = () => ()
    @volatile var committed: () => Unit = () => ()
    def open(url: String, properties: Properties): Connection = {
      val c = DriverManager.getConnection(url, properties)
      Proxy.newProxyInstance(classOf[Connection].getClassLoader, Array(classOf[Connection]), (_, method, args) => {
        val arguments = Option(args).getOrElse(Array.empty[Object])
        if (method.getName == "prepareStatement") preparing(arguments.head.toString)
        if (method.getName == "commit") committing()
        val result = try method.invoke(c, arguments*) catch { case e: InvocationTargetException => throw e.getCause }
        if (method.getName == "commit") committed()
        result
      }).asInstanceOf[Connection]
    }
    def seams: Seams = production.copy(database = (config, profiles) => Database.withFactory(config, profiles, this))
    def database(f: PostgresTransferFenceFixture.Fixture): Database = Database.withFactory(f.config, f.db.profiles, this)
    val armed = new AtomicBoolean(false)
    /** Arm `before` (just before) and `after` (just after) for the commit of the next transaction that drops the guards
      * (the declaration's, or a thaw's). A hook that must not fire again disarms `armed` itself. */
    def atGuardDrop(before: () => Unit, after: () => Unit): Unit = {
      armed.set(false)
      preparing = sql => if (sql.startsWith("DROP TRIGGER")) armed.set(true)
      committing = () => if (armed.get) before()
      committed = () => if (armed.getAndSet(false)) after()
    }
  }

  def beside[A](work: => A): FutureTask[A] = {
    val task = new FutureTask[A](() => work)
    Thread.ofPlatform().daemon().start(task)
    task
  }
  /** Waits without a number: the suite's own limit bounds it. */
  def await(gate: CountDownLatch): Unit = gate.await()

  def private700: java.nio.file.attribute.FileAttribute[java.util.Set[java.nio.file.attribute.PosixFilePermission]] =
    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  def private600: java.nio.file.attribute.FileAttribute[java.util.Set[java.nio.file.attribute.PosixFilePermission]] =
    PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))

  /** A file-placed archive on an owned PostgreSQL and a real adopted directory. No native store exists: a Files release
    * has an opener that must never be called by a declaration. */
  final class FilesWorld(val f: PostgresTransferFenceFixture.Fixture, val dir: Path, val root: DiskByteFixture.Root) {
    f.db.initialize()
    val archive: UUID = run(current(f.db).standing) match {
      case SourceStanding.Active(a) => a
      case other => die(s"unexpected $other")
    }
    val pin: RootBinding = { val b = root.reserve(archive); root.adopt(b); b }
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), private700)
    val targetId: TargetId = new RootDiskFixture.Target(f).install(pin)
    val id: FreezeId = FreezeId(uuid())
    val stop = new AtomicBoolean(false)
    val opened = new AtomicInteger(0)
    def pinJson(p: RootBinding): Json = Json.obj("version" -> Json.fromInt(p.version), "archive" -> Json.fromString(p.archive.toString),
      "nonce" -> Json.fromString(p.nonce.toString), "device" -> Json.fromLong(p.device), "inode" -> Json.fromLong(p.inode))
    def placement(directory: Path, p: RootBinding): Json = Json.obj("files" -> Json.obj("directory" -> Json.fromString(directory.toString), "pin" -> pinJson(p)))
    def configured(source: Json, target: Json): Json = {
      val base = settings(f.config, archive, scratch)
      val transfer = Json.obj("sourceArchive" -> Json.fromString(archive.toString), "scratchDirectory" -> Json.fromString(scratch.toString),
        "sourcePlacement" -> source, "targetPlacement" -> target)
      put(put(base, "transfer", transfer), "mongodb", Json.obj("url" -> Json.fromString("mongodb://127.0.0.1:1/?replicaSet=fixture"),
        "database" -> Json.fromString(targetId.database)))
    }
    def json: Json = configured(placement(root.path, pin), placement(root.path, pin))
    def checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)
    val bindings: PostgresTransferFence.Bindings = {
      val spec = TransferCommandConfig.parse(TransferCommandConfig.arguments(invocation("config.json", "run", id)), json)
      run(TransferCommandBindings.source(spec, TransferCommandBindings.select(spec)).use(s => IO.pure(s.authority.bindings)))
    }
    val fence: PostgresTransferFence = current(f.db, bindings)
    val release: Release = Release(None, None, mongoFiles = Some(new FilesOpener {
      def open(t: Target, request: NativeRequest, files: TransferCommandBindings.FilesPlacement): Resource[IO, Native] =
        Resource.eval(IO(opened.incrementAndGet()) *> IO.raiseError[Native](new RuntimeException(Canary)))
    }))
    def freeze(freezeId: FreezeId): Frozen = run(fence.freeze(FreezeRequest(freezeId, targetId, Placement.Files(pin))))
    def call(config: Json, locate: Path => DiskImmutableBytes.Location, seams: Seams, args: String*): Ran =
      callWith(dir, config, release, IO(stop.get()), checkScratch, locate, seams, args*)
  }

  def filesWorld(body: FilesWorld => Unit): Unit = owned { f => scratchDirectory { dir =>
    DiskByteFixture.unbound(root => body(new FilesWorld(f, dir, root)))
  } }
  def scratchDirectory[A](use: Path => A): A = TransferCommandTestInputs.scratch { dir =>
    try use(dir) finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).foreach(Files.delete))
  }
}

final class PostgresLostTargetCancelTest extends munit.FunSuite {
  import LostTargetWorld.*

  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"lost-target PG case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private def refuses(code: Refusal)(io: IO[?]): Unit = assertEquals(intercept[TransferFailure](run(io)).code, code)
  private def refusing(code: Refusal)(act: => Any): Unit = assertEquals(intercept[TransferFailure](act).code, code)
  private def code(c: Refusal): Option[String] = Some(c.toString)
  private def active(w: World): SourceStanding = SourceStanding.Active(w.archive)
  private val none: (PostgresTransferFence.ReadSession, Frozen) => Unit = (_, _) => ()
  /** The guarded state is where it was: the standing, no row, the guard, and no call of the opener beyond `opens`. */
  private def untouched(w: World, frozen: Frozen, calls: AtomicInteger, opens: Int): Unit = {
    assertEquals(w.sourceStanding, SourceStanding.Frozen(frozen): SourceStanding)
    assertEquals(receipts(w.f), Nil)
    assert(fenced(w.f))
    assertEquals(calls.get, opens)
  }

  // ---- the public path ----------------------------------------------------------------------------------------------

  test("a frozen source whose target cannot be acquired: the ordinary cancel offers the declaration, and the declared call decides from PostgreSQL alone, opens nothing, replays exactly and is told to an ordinary cancel") {
    timed("declaration") { inWorld { w =>
      val frozen = freeze(w)
      assertEquals(w.sourceStanding, SourceStanding.Frozen(frozen): SourceStanding)
      assert(fenced(w.f))
      val calls = new AtomicInteger(0)
      val release = failing(calls)
      val ordinary = cancel(w, release, w.id)
      assertEquals((ordinary.code, calls.get), (1, 1))
      assert(fenced(w.f))
      val offered = hinted(ordinary)
      assert(offered.nonEmpty, ordinary.text)
      // the offer is added to the existing line, never instead of it
      assertEquals(ordinary.err.size, 2)
      assert(ordinary.err.head.contains("status=unknown"), ordinary.text)
      // an opener that would now succeed is never asked
      val declared = declare(w, w.release, w.id, offered.get)
      assertEquals((declared.code, declared.err, declared.out.size), (0, Nil, 1))
      assertEquals((calls.get, w.opened.get, w.pair.isEmpty), (1, 0, true))
      assertEquals(w.sourceStanding, active(w))
      assert(!fenced(w.f))
      val rows = receipts(w.f)
      assertEquals(rows.size, 1)
      val (_, row) = run(w.fence.closedStanding(w.id))
      row match {
        case Some(Closed.Lost(d)) => assertEquals((d.frozen, d.prior, d.reclaim, d.placement), (frozen, None, None, Placement.Store))
        case other => fail(s"not a lost receipt: $other")
      }
      // the exact replay: the same line, the same single row, no opener
      val again = declare(w, w.release, w.id, offered.get)
      assertEquals((again.code, again.out, again.err, receipts(w.f)), (0, declared.out, Nil, rows))
      // an ordinary cancel is told the durable declaration before anything is opened
      val told = cancel(w, release, w.id)
      assertEquals((told.code, told.out, told.refusal), (1, declared.out, Some(LostTargetCancellation.DeclaredLostCode)))
      assertEquals(calls.get, 1)
      // the ID is consumed
      List("run", "resume").foreach(mode => assertEquals(call(w, release, mode, w.id.value.toString).refusal, code(Refusal.SourceChanged)))
      assertEquals((calls.get, receipts(w.f), w.opened.get), (1, rows, 0))
      assert(!(ordinary.text + declared.text + told.text).contains(Canary))
    } }
  }

  test("the confirmation names one freeze: a wrong or another freeze's value is refused by its code, nothing is thawed, and the original replays only while it is current") {
    timed("confirmation") { inWorld { w =>
      val calls = new AtomicInteger(0)
      val release = failing(calls)
      val first = freeze(w)
      val h1 = hinted(cancel(w, release, w.id)).getOrElse(fail("no offer"))
      val wrong = declare(w, release, w.id, "0" * 64)
      assertEquals((wrong.code, wrong.refusal), (1, code(Refusal.WrongReservation)))
      untouched(w, first, calls, 1)
      val done = declare(w, release, w.id, h1)
      assertEquals(done.code, 0)
      assertEquals(declare(w, release, w.id, h1).out, done.out)
      val id2 = FreezeId(uuid())
      val second = freezeAs(w, id2)
      val h2 = hinted(cancel(w, release, id2)).getOrElse(fail("no offer"))
      assertNotEquals(h2, h1)
      // the first freeze's value on the second freeze
      val crossed = declare(w, release, id2, h1)
      assertEquals((crossed.code, crossed.refusal), (1, code(Refusal.WrongReservation)))
      assertEquals(w.sourceStanding, SourceStanding.Frozen(second): SourceStanding)
      assertEquals(receipts(w.f).size, 1)
      // the value covers the saved successor and the whole header, time included
      assertNotEquals(Confirmation.of(second), Confirmation.of(second.copy(request = second.request.copy(successor = TargetId(uuid(), "fixture", Backend.MongoDB)))))
      assertNotEquals(Confirmation.of(second), Confirmation.of(second.copy(header = second.header.copy(frozenAt = second.header.frozenAt.plusMillis(1)))))
      // while another freeze is current the first one's replay is refused, not served
      assertEquals(declare(w, release, w.id, h1).refusal, code(Refusal.SourceChanged))
      assertEquals(w.sourceStanding, SourceStanding.Frozen(second): SourceStanding)
    } }
  }

  // ---- the argument list ----------------------------------------------------------------------------------------------

  test("the argument list: cancel UUID --target-is-lost H with exactly 64 lowercase hex digits; every other shape is refused by its member") {
    val id = uuid().toString
    val h = "0123456789abcdef" * 4
    def member(args: String*): String = intercept[TransferCommandConfig.Invalid](TransferCommandConfig.arguments(args.toList)).member
    val parsed = TransferCommandConfig.arguments(List("migrate-store", "c.json", "cancel", id, Flag, h))
    assertEquals((parsed.mode, parsed.lost.map(_.hex)), (TransferCommandConfig.Mode.Cancel, Some(h)))
    assertEquals(TransferCommandConfig.arguments(List("migrate-store", "c.json", "cancel", id)).lost, None)
    List("run", "resume").foreach(mode => assertEquals(member("migrate-store", "c.json", mode, id, Flag, h), "arguments"))
    assertEquals(member("migrate-store", "c.json", "cancel", id, Flag), "arguments")
    assertEquals(member("migrate-store", "c.json", "cancel", id, h), "arguments")
    assertEquals(member("migrate-store", "c.json", "cancel", id, Flag, h, Flag, h), "arguments")
    assertEquals(member("migrate-store", "c.json", "cancel", id, Flag, h, "extra"), "arguments")
    assertEquals(member("migrate-store", "c.json", "cancel", Flag, h, id), "arguments")
    assertEquals(member("migrate-store", "c.json", "cancel", id, h, Flag), "arguments")
    assertEquals(member("migrate-store", "c.json", "cancel", id, "--target-lost", h), "arguments")
    List(h.toUpperCase, h.drop(1), h + "0", "g" + h.drop(1), "", "0x" + h.drop(2), " " + h.drop(1)).foreach(bad =>
      assertEquals(member("migrate-store", "c.json", "cancel", id, Flag, bad), "confirmation", bad))
    // the members of the existing grammar keep their codes with the flag present
    assertEquals(member("migrate-store", "c.json", "cancel", "not-a-uuid", Flag, h), "freeze-id")
    assertEquals(member("migrate-store", "-c.json", "cancel", id, Flag, h), "CONFIG.json")
    assertEquals(member("migrate-store", "c.json", "walk", id), "mode")
    // exit 2, the invalid line and then the usage, before anything is opened
    val out, err = ListBuffer.empty[String]
    val exit = run(TransferCommand.execute(List("migrate-store", "c.json", "cancel", id, Flag, "nope"), TransferCommand.shipped, IO.pure(false),
      line => IO { out += line; () }, line => IO { err += line; () }))
    assertEquals((exit.code, out.toList, err.size), (2, Nil, 2))
    assert(err.head.contains("member=confirmation"), err.toString)
  }

  // ---- the offer -------------------------------------------------------------------------------------------------------

  test("the declaration is offered for a failure of the target's acquisition or first observation, from a second reading of PostgreSQL, with the original line kept") {
    timed("offered") { inWorld { w =>
      val frozen = freeze(w)
      val calls = new AtomicInteger(0)
      val outage = cancel(w, failing(calls, new RuntimeException(Canary)), w.id)
      val interrupted = cancel(w, failing(calls, TransferFailure(Refusal.Interrupted)), w.id)
      assertEquals(calls.get, 2)
      List(outage, interrupted).foreach { r =>
        assertEquals(r.code, 1)
        assert(r.err.head.contains("status=unknown"), r.text)
        assert(hinted(r).nonEmpty, r.text)
      }
      // a replacement is told by its own code, then offered
      w.substitute = Some(uuid())
      val replaced = cancel(w, w.release, w.id)
      w.substitute = None
      assertEquals(replaced.refusal, code(Refusal.TargetChanged))
      assert(hinted(replaced).nonEmpty, replaced.text)
      // one freeze, one value, whichever the failure
      assertEquals(Set(hinted(outage), hinted(interrupted), hinted(replaced)).size, 1)
      assert(!(outage.text + interrupted.text + replaced.text).contains(Canary))
      untouched(w, frozen, calls, 2)
    } }
  }

  test("no offer after a stop, a failed source or scratch, a failure once the target was observed (a lost disable reply), a successful cancel, or a failing release") {
    timed("not offered") { inWorld { w =>
      val calls = new AtomicInteger(0)
      freeze(w)
      def none(r: Ran, exit: Int): Unit = {
        assertEquals(r.code, exit)
        assertEquals(hinted(r), None)
        assert(!r.text.contains(Canary), r.text)
      }
      // a stop is a stop of the runner: the target was opened and observed
      w.stop.set(true)
      none(cancel(w, w.release, w.id), 1)
      w.stop.set(false)
      assertEquals(w.opened.get, 1)
      // a stop that arrives while the opener is still failing is a stop too: the unknown line, and nothing is offered
      val stopping = Release(Some(new Opener {
        def open(t: Target, request: NativeRequest): Resource[IO, Native] = Resource.eval(IO(w.stop.set(true)) *> IO.raiseError[Native](new RuntimeException(Canary)))
      }), None)
      val during = cancel(w, stopping, w.id)
      w.stop.set(false)
      none(during, 1)
      assert(during.err.exists(_.contains("status=unknown")), during.text)
      // a source that no longer matches its deployment fails before the opener is reached
      val drift = callAs(w, failing(calls), put(w.json, "indexing", Json.obj("defaultEnabled" -> Json.False)), production, "cancel", w.id.value.toString)
      assertEquals(drift.refusal, code(Refusal.Deployment))
      none(drift, 1)
      // so does a scratch directory that is not the checked one
      val elsewhere = put(w.json, "transfer", Json.obj("sourceArchive" -> Json.fromString(w.archive.toString),
        "scratchDirectory" -> Json.fromString(w.dir.resolve("elsewhere").toString)))
      none(callAs(w, failing(calls), elsewhere, production, "cancel", w.id.value.toString), 2)
      assertEquals(calls.get, 0)
      // the same Interrupted once the target was observed and its Disable committed: no offer; the source is Cancelling
      val lossy = opening(w)(IO.unit)(inner => new Forwarding(inner) {
        override def disable(c: Cancelling): IO[Disabled] = inner.disable(c) *> IO.raiseError(TransferFailure(Refusal.Interrupted))
      })
      val lost = cancel(w, lossy, w.id)
      none(lost, 1)
      assert(lost.err.exists(_.contains("status=unknown")), lost.text)
      assert(w.sourceStanding.isInstanceOf[SourceStanding.Cancelling])
      // the exact cancel completes: success offers nothing and the source is Active
      none(cancel(w, w.release, w.id), 0)
      assertEquals(w.sourceStanding, active(w))
      // a release that fails after a successful cancel does not turn it into a failure, and offers nothing
      val second = FreezeId(uuid())
      freezeAs(w, second)
      val closing = Release(Some(new Opener {
        def open(t: Target, request: NativeRequest): Resource[IO, Native] =
          w.release.mongo.get.open(t, request).flatMap(n => Resource.onFinalize[IO](IO.raiseError(new RuntimeException(Canary))).map(_ => n))
      }), None)
      none(cancel(w, closing, second), 0)
      assertEquals(w.sourceStanding, active(w))
      // a retirement between the failure and the second reading: the reading refuses, so no offer
      val third = FreezeId(uuid())
      val reservation = Reservation(freezeAs(w, third), digest("root"))
      val retiring = Release(Some(new Opener {
        def open(t: Target, request: NativeRequest): Resource[IO, Native] =
          Resource.eval(w.fence.retire(reservation, proof(reservation)) *> IO.raiseError[Native](new RuntimeException(Canary)))
      }), None)
      none(cancel(w, retiring, third), 1)
      assert(w.sourceStanding.isInstanceOf[SourceStanding.Retired])
    } }
  }

  // ---- refusals, one observation each -----------------------------------------------------------------------------------

  test("each refusal of the declared call at its observation is told by its code; the guarded state, the rows and the opener count do not move") {
    timed("refusals") { inWorld { w =>
      val frozen = freeze(w)
      val calls = new AtomicInteger(0)
      val release = failing(calls)
      val good = hinted(cancel(w, release, w.id)).getOrElse(fail("no offer"))
      val opens = calls.get
      def refused(expected: Refusal, ran: Ran): Unit = {
        assertEquals((ran.code, ran.refusal), (1, code(expected)))
        untouched(w, frozen, calls, opens)
      }
      val id = w.id.value.toString
      refused(Refusal.WrongReservation, declare(w, release, w.id, "f" * 64))
      refused(Refusal.SourceChanged, declare(w, release, FreezeId(uuid()), good))
      val otherArchive = put(w.json, "transfer", Json.obj("sourceArchive" -> Json.fromString(uuid().toString), "scratchDirectory" -> Json.fromString(w.scratch.toString)))
      refused(Refusal.SourceChanged, callAs(w, release, otherArchive, production, "cancel", id, Flag, good))
      refused(Refusal.TargetChanged, callAs(w, release, put(without(w.json, "mongodb"), "clickhouse", TransferCommandTestInputs.clickhouse), production, "cancel", id, Flag, good))
      refused(Refusal.TargetChanged, callAs(w, release, put(w.json, "mongodb", put(TransferCommandTestInputs.mongo, "database", Json.fromString("replacement"))), production, "cancel", id, Flag, good))
      refused(Refusal.NotReady, call(w, Release(None, None), "cancel", id, Flag, good))
      // a call whose configured placement is not the freeze's: this Store freeze, a Files-configured call
      val placed = DiskByteFixture.unbound { root =>
        val pin = root.reserve(w.archive)
        val files = Json.obj("files" -> Json.obj("directory" -> Json.fromString(root.path.toString), "pin" -> Json.obj(
          "version" -> Json.fromInt(pin.version), "archive" -> Json.fromString(pin.archive.toString), "nonce" -> Json.fromString(pin.nonce.toString),
          "device" -> Json.fromLong(pin.device), "inode" -> Json.fromLong(pin.inode))))
        val transfer = Json.obj("sourceArchive" -> Json.fromString(w.archive.toString), "scratchDirectory" -> Json.fromString(w.scratch.toString),
          "sourcePlacement" -> files, "targetPlacement" -> files)
        callAs(w, release, put(w.json, "transfer", transfer), production, "cancel", id, Flag, good)
      }
      refused(Refusal.Placement, placed)
      // lock contention: another session holds the transfer lock of the fence
      val contended = Using.resource(w.f.connection()) { c =>
        c.setAutoCommit(false)
        Sql.exec(c, "SELECT pg_catalog.pg_advisory_xact_lock(71393721,1)")
        try declare(w, release, w.id, good) finally c.rollback()
      }
      refused(Refusal.SourceBusy, contended)
      // the stored authority is the archive's own: a freeze made under other bindings is refused by the member it differs in
      assertEquals(declare(w, release, w.id, good).code, 0)
      List(Refusal.AccountKey -> w.bindings.copy(accountKeyIdentity = digest("another key")),
        Refusal.Deployment -> w.bindings.copy(deployment = digest("another deployment")),
        Refusal.Deployment -> w.bindings.copy(adoption = digest("another adoption")),
        Refusal.Deployment -> w.bindings.copy(policy = digest("another policy"))).foreach { (expected, bindings) =>
        val other = current(w.f.db, bindings)
        val next = FreezeId(uuid())
        val f = run(other.freeze(FreezeRequest(next, target, Placement.Store)))
        val ran = declare(w, release, next, "0" * 64)
        assertEquals((ran.code, ran.refusal), (1, code(expected)))
        assertEquals(w.sourceStanding, SourceStanding.Frozen(f): SourceStanding)
        val c = run(other.beginCancel(next))
        run(other.thaw(c, negative(c), None))
      }
      assertEquals(calls.get, opens)
    } }
  }

  test("an Active source: no history, an ordinary receipt and a Retired source are refused by their codes; none of them opens the target or changes a row") {
    timed("history") { inWorld { w =>
      val calls = new AtomicInteger(0)
      val release = failing(calls)
      val never = declare(w, release, w.id, "0" * 64)
      assertEquals((never.code, never.refusal), (1, code(Refusal.WrongReservation)))
      // an ordinary cancellation closed the ID: its receipt is not a declaration
      freeze(w)
      assertEquals(cancel(w, w.release, w.id).code, 0)
      assertEquals(w.sourceStanding, active(w))
      val rows = receipts(w.f)
      val used = declare(w, release, w.id, "0" * 64)
      assertEquals((used.code, used.refusal), (1, code(Refusal.WrongReservation)))
      assertEquals((receipts(w.f), calls.get), (rows, 0))
      // a Retired source stays retired, for the flagged call and the ordinary one
      val id2 = FreezeId(uuid())
      val r = Reservation(freezeAs(w, id2), digest("root"))
      val retired = run(w.fence.retire(r, proof(r)))
      List(declare(w, release, id2, "0" * 64), cancel(w, release, id2)).foreach(ran => assertEquals((ran.code, ran.refusal), (1, code(Refusal.WrongRetirement))))
      assertEquals(w.sourceStanding, SourceStanding.Retired(retired): SourceStanding)
      assertEquals((receipts(w.f), calls.get), (rows, 0))
    } }
  }

  test("each legal pre-commit standing: CHTF1 before, one commit, the first permitted write after; the actual prior cancellation is kept, no Disabled is made") {
    timed("standings") { inWorld { w =>
      val calls = new AtomicInteger(0)
      val release = failing(calls)
      def standing(id: FreezeId, expected: Option[Cancelling]): Unit = {
        assert(fenced(w.f))
        val h = hinted(cancel(w, release, id)).getOrElse(fail("no offer"))
        val before = receipts(w.f).size
        assertEquals(declare(w, release, id, h).code, 0)
        assert(!fenced(w.f))
        assertEquals(receipts(w.f).size, before + 1)
        val (now, row) = run(w.fence.closedStanding(id))
        assertEquals(now, active(w))
        row match {
          case Some(Closed.Lost(d)) => assertEquals((d.prior, d.reclaim, d.frozen.request.id), (expected, None, id))
          case other => fail(s"not a lost receipt: $other")
        }
      }
      freeze(w)
      standing(w.id, None)
      val id2 = FreezeId(uuid())
      freezeAs(w, id2)
      val c = run(w.fence.beginCancel(id2))
      standing(id2, Some(c))
      assertEquals(calls.get, 2)
    } }
  }

  // ---- the fence: readers, strict receipts, the one transaction -------------------------------------------------------

  test("the three readers of the closed row answer each kind of row; the old receipt stays strict, the lost one keeps its key and relationships") {
    timed("readers") { owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val r1 = request()
      run(fence.freeze(r1))
      val c1 = run(fence.beginCancel(r1.id))
      val d1 = negative(c1)
      val activeNow = run(fence.thaw(c1, d1, None))
      val r2 = request()
      val f2 = run(fence.freeze(r2))
      val lost = run(fence.declareLost(SourceStanding.Frozen(f2), Confirmation.of(f2))(none))
      // terminalEvidence: ordinary evidence only
      assertEquals(run(fence.terminalEvidence(r1.id)).cancellation, Some(ClosedCancellation(NegativeDecision(c1, d1), None)))
      val e2 = run(fence.terminalEvidence(r2.id))
      assertEquals((e2.cancellation, e2.standing), (None, activeNow))
      // freeze: either kind consumes the ID
      refuses(Refusal.SourceChanged)(fence.freeze(r1))
      refuses(Refusal.SourceChanged)(fence.freeze(r2))
      // the ordinary thaw replays exactly the ordinary value only
      assertEquals(run(fence.thaw(c1, d1, None)), activeNow)
      val c2 = Cancelling(f2, uuid())
      refuses(Refusal.SourceChanged)(fence.thaw(c2, negative(c2), None))
      // the atomic read
      assertEquals(run(fence.closedStanding(r1.id)), (activeNow, Some(Closed.Ordinary(ClosedCancellation(NegativeDecision(c1, d1), None))): Option[Closed]))
      assertEquals(run(fence.closedStanding(r2.id)), (activeNow, Some(Closed.Lost(lost)): Option[Closed]))
      assertEquals(run(fence.closedStanding(request().id)), (activeNow, None: Option[Closed]))
      // planted rows: the old receipt is strict, the lost receipt keeps its key and its relationships
      def text(id: FreezeId): String = f.db.transaction(c => Sql.one(c, "SELECT receipt::text FROM ch_transfer_cancellations WHERE freeze_id=?", id.value)(_.getString(1)).get)
      def parsed(s: String): Json = io.circe.parser.parse(s).toOption.get
      def planted(json: Json): FreezeId = {
        val id = uuid()
        f.db.transaction(c => Sql.exec(c, "INSERT INTO ch_transfer_cancellations(freeze_id,receipt) VALUES (?,?::jsonb)", id, json.noSpaces))
        FreezeId(id)
      }
      val ordinary = parsed(text(r1.id))
      val tagged = parsed(text(r2.id))
      refuses(Refusal.SourceLayout)(fence.terminalEvidence(planted(ordinary.mapObject(_.add("extra", Json.fromInt(1))))))
      refuses(Refusal.SourceLayout)(fence.closedStanding(planted(tagged)))
      refuses(Refusal.SourceLayout)(fence.closedStanding(planted(tagged.mapObject(_.add("extra", Json.fromInt(1))))))
      val inner = tagged.hcursor.downField("lost").focus.get
      refuses(Refusal.SourceLayout)(fence.closedStanding(planted(Json.obj("lost" -> inner.mapObject(_.remove("prior"))))))
      // a tagged row whose own relationships are wrong, under its own key
      val files = Json.obj("version" -> Json.fromInt(1), "archive" -> Json.fromString(uuid().toString), "nonce" -> Json.fromString(uuid().toString),
        "device" -> Json.fromInt(1), "inode" -> Json.fromInt(2))
      val r3 = request()
      val f3 = run(fence.freeze(r3))
      run(fence.declareLost(SourceStanding.Frozen(f3), Confirmation.of(f3))(none))
      val own = parsed(text(r3.id)).hcursor.downField("lost").focus.get
      f.db.transaction(c => Sql.exec(c, "UPDATE ch_transfer_cancellations SET receipt=?::jsonb WHERE freeze_id=?",
        Json.obj("lost" -> own.mapObject(_.add("placement", files))).noSpaces, r3.id.value))
      refuses(Refusal.SourceLayout)(fence.closedStanding(r3.id))
      // none of this reaches another ID, or the serving admission, which never reads the table
      assertEquals(run(fence.closedStanding(r1.id))._1, activeNow)
      Using.resource(f.connection())(PostgresTransferFence.admit(_, f.config.databaseLimits))
    } }
  }

  test("the decision re-decides in its own transaction, under the complete lock: each stale or wrong input is refused by its code and moves nothing") {
    timed("transaction") { owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      def sql(text: String): Unit = Using.resource(f.connection())(c => Sql.exec(c, text))
      // an ordinary receipt of another freeze, to plant under this ID later
      val r0 = request()
      run(fence.freeze(r0))
      val c0 = run(fence.beginCancel(r0.id))
      run(fence.thaw(c0, negative(c0), None))
      val ordinaryText = f.db.transaction(c => Sql.one(c, "SELECT receipt::text FROM ch_transfer_cancellations WHERE freeze_id=?", r0.id.value)(_.getString(1)).get)
      val r = request()
      val frozen = run(fence.freeze(r))
      val good = Confirmation.of(frozen)
      val before = receipts(f)
      def unchanged(): Unit = {
        assertEquals(run(fence.standing), SourceStanding.Frozen(frozen): SourceStanding)
        assertEquals(receipts(f), before)
        Using.resource(f.connection())(c => assertEquals(intercept[SQLException](Sql.exec(c, "DELETE FROM ch_model_minutes WHERE false")).getSQLState, PostgresTransferFence.GuardState))
      }
      def refused(expected: Refusal, standing: SourceStanding, h: Confirmation, check: (PostgresTransferFence.ReadSession, Frozen) => Unit): Unit = {
        refuses(expected)(fence.declareLost(standing, h)(check))
        unchanged()
      }
      val otherId = FreezeId(uuid())
      val stranger = frozen.copy(request = frozen.request.copy(id = otherId), header = frozen.header.copy(freeze = otherId.value))
      refused(Refusal.SourceChanged, SourceStanding.Frozen(stranger), Confirmation.of(stranger), none)
      refused(Refusal.SourceChanged, SourceStanding.Cancelling(Cancelling(frozen, uuid())), good, none)
      refused(Refusal.SourceChanged, SourceStanding.Active(frozen.header.archive), good, none)
      refused(Refusal.WrongReservation, SourceStanding.Frozen(frozen), Confirmation.of(stranger), none)
      refused(Refusal.Deployment, SourceStanding.Frozen(frozen), good, (_, _) => throw TransferFailure(Refusal.Deployment))
      // the stored authority is checked after, and only after, the whole inventory and both advisory locks are held
      val seen = new AtomicReference[(Long, Long, Long)]((0L, 0L, 0L))
      refused(Refusal.Placement, SourceStanding.Frozen(frozen), good, (s, _) => {
        val held = Sql.one(s.connection, """SELECT count(*) FROM pg_catalog.pg_locks l JOIN pg_catalog.pg_class r ON r.oid=l.relation
          JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace WHERE l.pid=pg_catalog.pg_backend_pid() AND l.mode='AccessExclusiveLock'
          AND l.granted AND n.nspname=? AND r.relkind='r'""", s.schema)(_.getLong(1)).get
        val content = Sql.one(s.connection, """SELECT count(*) FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace
          WHERE n.nspname=? AND r.relkind='r' AND r.relname NOT IN ('ch_transfer_control','ch_transfer_cancellations')""", s.schema)(_.getLong(1)).get
        val advisory = Sql.one(s.connection, """SELECT count(*) FROM pg_catalog.pg_locks WHERE pid=pg_catalog.pg_backend_pid()
          AND locktype='advisory' AND granted""")(_.getLong(1)).get
        seen.set((held, content, advisory))
        throw TransferFailure(Refusal.Placement)
      })
      assertEquals((seen.get._1 == seen.get._2 && seen.get._1 > 0, seen.get._3), (true, 2L))
      // what is stored under this ID is read before anything is decided: unreadable, then used
      f.db.transaction(c => Sql.exec(c, "INSERT INTO ch_transfer_cancellations(freeze_id,receipt) VALUES (?,?::jsonb)", r.id.value, "{}"))
      refuses(Refusal.SourceLayout)(fence.declareLost(SourceStanding.Frozen(frozen), good)(none))
      f.db.transaction(c => Sql.exec(c, "UPDATE ch_transfer_cancellations SET receipt=?::jsonb WHERE freeze_id=?", ordinaryText, r.id.value))
      refuses(Refusal.SourceChanged)(fence.declareLost(SourceStanding.Frozen(frozen), good)(none))
      f.db.transaction(c => Sql.exec(c, "DELETE FROM ch_transfer_cancellations WHERE freeze_id=?", r.id.value))
      unchanged()
      // a control row that no longer reads
      val saved = f.db.transaction(c => Sql.one(c, "SELECT witness::text FROM ch_transfer_control")(_.getString(1)).get)
      sql("UPDATE ch_transfer_control SET witness='{}'::jsonb")
      refuses(Refusal.SourceLayout)(fence.declareLost(SourceStanding.Frozen(frozen), good)(none))
      f.db.transaction(c => Sql.exec(c, "UPDATE ch_transfer_control SET witness=?::jsonb", saved))
      unchanged()
      // a guard that is missing, one that is not enabled for every session, one that is only for replicas
      sql("DROP TRIGGER ch_transfer_frozen ON ch_groups")
      refused(Refusal.SourceLayout, SourceStanding.Frozen(frozen), good, none)
      sql("CREATE TRIGGER ch_transfer_frozen BEFORE INSERT OR UPDATE OR DELETE OR TRUNCATE ON ch_groups FOR EACH STATEMENT EXECUTE FUNCTION ch_transfer_reject_write()")
      refused(Refusal.SourceLayout, SourceStanding.Frozen(frozen), good, none)
      sql("ALTER TABLE ONLY ch_groups ENABLE REPLICA TRIGGER ch_transfer_frozen")
      refused(Refusal.SourceLayout, SourceStanding.Frozen(frozen), good, none)
      sql("ALTER TABLE ONLY ch_groups ENABLE ALWAYS TRIGGER ch_transfer_frozen")
      // a ledger that lost its newest version
      val newest = f.db.transaction(c => Sql.one(c, "SELECT max(version) FROM ch_schema_migrations")(_.getInt(1)).get)
      sql("ALTER TABLE ONLY ch_schema_migrations DISABLE TRIGGER ch_transfer_frozen")
      sql(s"DELETE FROM ch_schema_migrations WHERE version=$newest")
      sql("ALTER TABLE ONLY ch_schema_migrations ENABLE ALWAYS TRIGGER ch_transfer_frozen")
      refuses(Refusal.SourceLayout)(fence.declareLost(SourceStanding.Frozen(frozen), good)(none))
      sql("ALTER TABLE ONLY ch_schema_migrations DISABLE TRIGGER ch_transfer_frozen")
      sql(s"INSERT INTO ch_schema_migrations(version) VALUES ($newest)")
      sql("ALTER TABLE ONLY ch_schema_migrations ENABLE ALWAYS TRIGGER ch_transfer_frozen")
      unchanged()
      // a table that is no longer the table that was fenced
      sql("ALTER TABLE ch_groups RENAME TO ch_groups_kept")
      sql("CREATE TABLE ch_groups (LIKE ch_groups_kept INCLUDING ALL)")
      refuses(Refusal.SourceLayout)(fence.declareLost(SourceStanding.Frozen(frozen), good)(none))
      assertEquals(receipts(f), before)
    } }
  }

  test("the declaration against an ordinary cancel and a retirement, both orders, each held at its commit by a second session") {
    timed("races") { owned { f =>
      f.db.initialize()
      val fence = current(f.db)
      val busy = new AtomicInteger(0)
      // (a) the declaration commits first: a cancel and a retirement meet its locks, then its decision
      val r1 = request()
      val f1 = run(fence.freeze(r1))
      val reservation1 = Reservation(f1, digest("root"))
      val first = new Cut
      first.atGuardDrop(() => {
        refuses(Refusal.SourceBusy)(fence.beginCancel(r1.id))
        refuses(Refusal.SourceBusy)(fence.retire(reservation1, proof(reservation1)))
        busy.incrementAndGet()
      }, () => ())
      val made = Using.resource(first.database(f))(db => run(current(db).declareLost(SourceStanding.Frozen(f1), Confirmation.of(f1))(none)))
      assertEquals(busy.get, 1)
      refuses(Refusal.SourceChanged)(fence.beginCancel(r1.id))
      refuses(Refusal.WrongRetirement)(fence.retire(reservation1, proof(reservation1)))
      refuses(Refusal.SourceChanged)(fence.declareLost(SourceStanding.Frozen(f1), Confirmation.of(f1))(none))
      assertEquals(run(fence.closedStanding(r1.id))._2, Some(Closed.Lost(made)): Option[Closed])
      // (b) an ordinary cancellation commits first: its thaw is held at its commit
      val r2 = request()
      val f2 = run(fence.freeze(r2))
      val c2 = run(fence.beginCancel(r2.id))
      val d2 = negative(c2)
      val second = new Cut
      second.atGuardDrop(() => {
        refuses(Refusal.SourceBusy)(fence.declareLost(SourceStanding.Cancelling(c2), Confirmation.of(f2))(none))
        busy.incrementAndGet()
      }, () => ())
      Using.resource(second.database(f))(db => run(current(db).thaw(c2, d2, None)))
      assertEquals(busy.get, 2)
      refuses(Refusal.SourceChanged)(fence.declareLost(SourceStanding.Cancelling(c2), Confirmation.of(f2))(none))
      assertEquals(run(fence.terminalEvidence(r2.id)).cancellation, Some(ClosedCancellation(NegativeDecision(c2, d2), None)))
      // (c) a retirement commits first: held at its control write
      val r3 = request()
      val f3 = run(fence.freeze(r3))
      val reservation3 = Reservation(f3, digest("root"))
      val third = new Cut
      third.preparing = sql => if (sql.startsWith("UPDATE ONLY") && sql.contains("ch_transfer_control")) third.armed.set(true)
      third.committing = () => if (third.armed.getAndSet(false)) {
        refuses(Refusal.SourceBusy)(fence.declareLost(SourceStanding.Frozen(f3), Confirmation.of(f3))(none))
        busy.incrementAndGet()
      }
      val retired = Using.resource(third.database(f))(db => run(current(db).retire(reservation3, proof(reservation3))))
      assertEquals(busy.get, 3)
      refuses(Refusal.WrongRetirement)(fence.declareLost(SourceStanding.Frozen(f3), Confirmation.of(f3))(none))
      assertEquals(run(fence.standing), SourceStanding.Retired(retired): SourceStanding)
      assertEquals(receipts(f).size, 2)
    } }
  }

  test("a Files archive's Cancelling source keeps its valid reclaim in the receipt; another cancellation's reclaim is refused as a malformed control row") {
    timed("files reclaim") { filesWorld { w =>
      val frozen = w.freeze(w.id)
      val c = run(w.fence.beginCancel(w.id))
      val d = negative(c)
      val reclaim = run(w.fence.recordReclaim(w.pin, c, d))
      def control: String = w.f.db.transaction(cx => Sql.one(cx, "SELECT root_receipt::text FROM ch_transfer_control")(_.getString(1)).get)
      val saved = control
      val broken = io.circe.parser.parse(saved).toOption.get.hcursor.downField("reclaim").downField("cancelling").downField("transition")
        .withFocus(_ => Json.fromString(uuid().toString)).top.get
      w.f.db.transaction(cx => Sql.exec(cx, "UPDATE ch_transfer_control SET root_receipt=?::jsonb", broken.noSpaces))
      refuses(Refusal.SourceLayout)(w.fence.declareLost(SourceStanding.Cancelling(c), Confirmation.of(frozen))(none))
      w.f.db.transaction(cx => Sql.exec(cx, "UPDATE ch_transfer_control SET root_receipt=?::jsonb", saved))
      assertEquals(run(w.fence.rootStanding), (SourceStanding.Cancelling(c): SourceStanding, Some(RootReceipt.Reclaim(reclaim)): Option[RootReceipt]))
      val made = run(w.fence.declareLost(SourceStanding.Cancelling(c), Confirmation.of(frozen))(none))
      assertEquals((made.prior, made.reclaim, made.placement), (Some(c), Some(reclaim), Placement.Files(w.pin)))
      assertEquals(run(w.fence.rootStanding), (SourceStanding.Active(w.archive): SourceStanding, None: Option[RootReceipt]))
      assertEquals(run(w.fence.closedStanding(w.id))._2, Some(Closed.Lost(made)): Option[Closed])
    } }
  }

  // ---- a lost reply, and a close that fails --------------------------------------------------------------------------

  test("a lost decision reply is recovered from PostgreSQL: cut before the commit leaves the guarded state, after it the one receipt, told as unknown and then as a replay; a failing close keeps the result") {
    timed("cuts") { inWorld { w =>
      val calls = new AtomicInteger(0)
      val release = failing(calls)
      val f1 = freeze(w)
      val id = w.id.value.toString
      val h1 = hinted(cancel(w, release, w.id)).getOrElse(fail("no offer"))
      // cut before the commit: the guarded state is unchanged, nothing is said to have happened
      val before = new Cut
      before.atGuardDrop(() => { before.armed.set(false); throw new SQLException("cut before commit", "08006") }, () => ())
      val cutBefore = callAs(w, release, w.json, before.seams, "cancel", id, Flag, h1)
      assertEquals((cutBefore.code, cutBefore.out), (1, Nil))
      assert(cutBefore.err.exists(_.contains("status=unknown")), cutBefore.text)
      untouched(w, f1, calls, 1)
      // the reply of the commit is lost: PostgreSQL has the one receipt and Active
      val after = new Cut
      after.atGuardDrop(() => (), () => throw new SQLException("reply lost", "08006"))
      val lost = callAs(w, release, w.json, after.seams, "cancel", id, Flag, h1)
      assertEquals(lost.code, 0)
      assert(lost.err.exists(_.contains("status=unknown")), lost.text)
      assertEquals(lost.out.size, 1)
      assertEquals(w.sourceStanding, active(w))
      assert(!fenced(w.f))
      val rows = receipts(w.f)
      assertEquals(rows.size, 1)
      // the replay says the same, and the receipt is the one that was written
      val replay = declare(w, release, w.id, h1)
      assertEquals((replay.code, replay.out, replay.err, receipts(w.f)), (0, lost.out, Nil, rows))
      // a close that fails after the certified decision does not undo it
      val id2 = FreezeId(uuid())
      freezeAs(w, id2)
      val h2 = hinted(cancel(w, release, id2)).getOrElse(fail("no offer"))
      val closing = production.copy(closing = Resource.onFinalize[IO](IO.raiseError(new RuntimeException(Canary))))
      val closed = callAs(w, release, w.json, closing, "cancel", id2.value.toString, Flag, h2)
      assertEquals((closed.code, closed.out.size, closed.err), (0, 1, Nil))
      assertEquals(w.sourceStanding, active(w))
      assertEquals(receipts(w.f).size, 2)
      assertEquals(calls.get, 2)
      assert(!(cutBefore.text + lost.text + closed.text).contains(Canary))
    } }
  }

  // ---- the scratch -------------------------------------------------------------------------------------------------------

  private final class Stop extends RuntimeException

  private object LostScratch {
    import BlockDirectoryFixture.*
    private val retained = blocked("retained", BlockBytes + 1L)
    def lost(of: Frozen): Decision = Decision(of, None, None, of.header.placement, uuid())
    /** Coverage, a published retained field log, the order directory and one authenticated order artifact. */
    def make(path: Path): Unit = {
      val (dir, storage) = PostgresTransferBlockDirectory.openTogether(path, frozen, kinds)
      Using.resource(dir) { d =>
        storage().createStamped("artifact", "artifact")(_ => ())
        val p = parent(Vector(retained._1), false, Vector(retained._2))
        d.record(Kind.Profile, None, bounds, p); d.compare(Kind.Profile, None, bounds, p.read.page); d.publish()
      }
    }
    def finish(path: Path, of: Decision, cut: String => Unit): Unit = PostgresTransferBlockDirectory.finishLost(path, of, kinds, cut)
  }
  private def contents(base: Path): Map[String, Vector[Byte]] = names(base).iterator.map { n =>
    val p = base.resolve(n)
    n -> (if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) Files.readAllBytes(p).toVector else Vector(n.length.toByte))
  }.toMap

  test("the declared-lost scratch arm is terminal-only and authenticated by this freeze's coverage alone: it creates nothing, keeps another freeze's coverage byte for byte, resumes at every cut and never touches the lock") {
    timed("scratch arm") {
      import BlockDirectoryFixture.*
      val decision = LostScratch.lost(frozen)
      val other = frozen.copy(request = frozen.request.copy(id = FreezeId(Fixtures.id(91))), header = frozen.header.copy(freeze = Fixtures.id(91)))
      base { path =>
        // a directory without coverage is already clean and is not populated
        LostScratch.finish(path, decision, _ => ())
        assertEquals(names(path), Set.empty[String])
        LostScratch.make(path)
        val key = inode(path.resolve("lock"))
        val before = contents(path)
        // another freeze's declaration cannot clean this coverage, and another freeze that opens the scratch is refused
        refusing(Refusal.SourceChanged)(LostScratch.finish(path, LostScratch.lost(other), _ => ()))
        assertEquals(contents(path), before)
        refusing(Refusal.SourceChanged)(PostgresTransferBlockDirectory.open(path, other, kinds))
        assertEquals(contents(path), before)
        LostScratch.finish(path, decision, _ => ())
        assertEquals(names(path), Set("lock"))
        assertEquals(inode(path.resolve("lock")), key)
        LostScratch.finish(path, decision, _ => ())
        assertEquals(names(path), Set("lock"))
      }
      def attempt(stopAt: Option[Int]): Int = base { path =>
        LostScratch.make(path)
        val key = inode(path.resolve("lock"))
        var n = 0
        val cut: String => Unit = { _ =>
          n += 1
          if (stopAt.contains(n)) throw new Stop
        }
        if (stopAt.nonEmpty) intercept[Stop](LostScratch.finish(path, decision, cut)) else LostScratch.finish(path, decision, cut)
        // a later invocation finishes what the cut left, and again
        LostScratch.finish(path, decision, _ => ())
        assertEquals(names(path), Set("lock"))
        assertEquals(inode(path.resolve("lock")), key)
        LostScratch.finish(path, decision, _ => ())
        assertEquals(names(path), Set("lock"))
        n
      }
      val cuts = attempt(None)
      assert(cuts > 2, s"cuts=$cuts")
      (1 to cuts).foreach(n => attempt(Some(n)))
    }
  }

  test("a declaration cleans the scratch of its freeze; a failing cleanup is told with its exact retry and the decision stands; the retry finishes") {
    timed("scratch command") { inWorld { w =>
      w.hooks.beforePreflight = () => w.stop.set(true)
      assertEquals(w.invoke("run").code, 1)
      w.stop.set(false); w.hooks.beforePreflight = () => ()
      val lock = w.scratch.resolve("lock")
      assert(names(w.scratch).contains("coverage"))
      val key = inode(lock)
      val calls = new AtomicInteger(0)
      val release = failing(calls)
      val h = hinted(cancel(w, release, w.id)).getOrElse(fail("no offer"))
      val stray = Files.createFile(w.scratch.resolve("pending-stray"), private600)
      val pending = declare(w, release, w.id, h)
      assertEquals((pending.code, pending.out), (1, Nil))
      assert(pending.err.exists(l => l.contains("cleanup-pending") && l.contains("retry=cancel")), pending.text)
      assertEquals(pending.refusal, code(Refusal.SourceLayout))
      assertEquals(w.sourceStanding, active(w))
      assert(!fenced(w.f))
      assertEquals(receipts(w.f).size, 1)
      // the printed retry is the command that finishes it
      val retry = pending.err.flatMap(_.split("retry=").lift(1)).head.split(" ").toList
      assertEquals(retry.head, "cancel")
      Files.delete(stray)
      val done = call(w, release, retry*)
      assertEquals(done.code, 0)
      assert(names(w.scratch).subsetOf(Set("lock")) && inode(lock) == key)
      assertEquals(receipts(w.f).size, 1)
      assertEquals(calls.get, 1)
      assert(!(pending.text + done.text).contains(Canary))
    } }
  }

  // ---- a file-placed source ----------------------------------------------------------------------------------------------

  test("a file-placed source: every answer of the root interlock keeps its meaning and thaws nothing; the real entrance then decides once; the replay of an ID closed as lost never calls it") {
    timed("files") { filesWorld { w =>
      val frozen = w.freeze(w.id)
      val id = w.id.value.toString
      val located = new AtomicInteger(0)
      val calls = new AtomicInteger(0)
      val locate: Path => DiskImmutableBytes.Location = _ => { located.incrementAndGet(); w.root.location }
      def around(answer: (DiskImmutableBytes.Location, RootBinding, IO[Unit], IO[Decision]) => IO[Decision]): Seams =
        production.copy(lostRoot = (l, s, c, d) => { calls.incrementAndGet(); answer(l, s, c, d) })
      def snapshot = (receipts(w.f), names(w.root.path), names(w.scratch), fenced(w.f), run(w.fence.standing))
      val offer = w.call(w.json, locate, production, "cancel", id)
      val h = hinted(offer).getOrElse(fail(offer.text))
      assertEquals((w.opened.get, located.get), (1, 0))
      val before = snapshot
      assertEquals(before._5, SourceStanding.Frozen(frozen): SourceStanding)
      // the answers of the entrance, injected: each keeps its meaning, none thaws
      val authority = w.call(w.json, locate, around((_, _, _, _) => IO.raiseError(TransferFailure(Refusal.RootAuthority))), "cancel", id, Flag, h)
      assertEquals((authority.code, authority.refusal), (1, code(Refusal.RootAuthority)))
      val busy = w.call(w.json, locate, around((_, _, _, _) => IO.raiseError(ByteFailure.Busy("held"))), "cancel", id, Flag, h)
      assertEquals((busy.code, busy.refusal), (1, code(Refusal.SourceBusy)))
      val io = w.call(w.json, locate, around((_, _, _, _) => IO.raiseError(ByteFailure.Io("read", new java.io.IOException(Canary)))), "cancel", id, Flag, h)
      assertEquals((io.code, io.refusal), (1, None))
      assert(io.err.exists(_.contains("status=unknown")), io.text)
      assert(!(authority.text + busy.text + io.text).contains(Canary))
      assertEquals(snapshot, before)
      // a candidate directory that is not the pinned one is refused by the comparison, and the decision never runs
      val elsewhere = Files.createDirectory(w.dir.resolve("elsewhere"), private700)
      val wrong = w.call(w.configured(w.placement(w.root.path, w.pin), w.placement(elsewhere, w.pin)), locate, around((_, _, c, d) => c *> d), "cancel", id, Flag, h)
      assertEquals((wrong.code, wrong.refusal), (1, code(Refusal.RootAuthority)))
      assertEquals(snapshot, before)
      // the real entrance (the production seam) is given exactly the one decision: the receipt keeps the Files placement
      val injected = calls.get
      val done = w.call(w.json, locate, around(production.lostRoot), "cancel", id, Flag, h)
      assertEquals(calls.get, injected + 1)
      // the flagged call never opens the target: the opener count is what it was before the declaration
      assertEquals(w.opened.get, 1)
      assertEquals((done.code, done.out.size), (0, 1))
      assertEquals(run(w.fence.standing), SourceStanding.Active(w.archive): SourceStanding)
      run(w.fence.closedStanding(w.id))._2 match {
        case Some(Closed.Lost(d)) => assertEquals((d.frozen, d.placement), (frozen, Placement.Files(w.pin)))
        case other => fail(s"not a lost receipt: $other")
      }
      // the replay never calls the entrance, locates no directory and opens no store
      val (callsBefore, locatedBefore, openedBefore) = (calls.get, located.get, w.opened.get)
      val replay = w.call(w.json, locate, around(production.lostRoot), "cancel", id, Flag, h)
      assertEquals((replay.code, replay.out, replay.err), (0, done.out, Nil))
      assertEquals((calls.get, located.get, w.opened.get), (callsBefore, locatedBefore, openedBefore))
      assertEquals(receipts(w.f).size, 1)
      // an ordinary cancel is told the declaration before the opener is reached
      val told = w.call(w.json, locate, production, "cancel", id)
      assertEquals((told.code, told.out, told.refusal), (1, done.out, Some(LostTargetCancellation.DeclaredLostCode)))
      assertEquals(w.opened.get, openedBefore)
    } }
  }
}

/** The cases that seal, retire or replay a whole run: a retirement and the declaration, both orders, on the real command. */
final class PostgresLostTargetCancelRunsTest extends munit.FunSuite {
  import LostTargetWorld.*

  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The two cases completed in 33.3 to 37.6 s over three runs (14 Dec, host load 27 to 38).
  override val munitTimeout = 120.seconds

  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"lost-target PG completed-run case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private def code(c: Refusal): Option[String] = Some(c.toString)

  test("a retirement that committed first stays retired: the declaration is refused by its code and neither the source nor a row changes") {
    timed("retired first") { inWorld { w =>
      val done = w.invoke("run")
      assertEquals(done.code, 0)
      val retired = w.sourceStanding
      assert(retired.isInstanceOf[SourceStanding.Retired])
      val calls = new AtomicInteger(0)
      val ran = declare(w, failing(calls), w.id, "0" * 64)
      assertEquals((ran.code, ran.refusal), (1, code(Refusal.WrongRetirement)))
      assertEquals((w.sourceStanding, receipts(w.f), calls.get), (retired, Nil, 0))
      assert(fenced(w.f))
      assertEquals(w.invoke("resume").code, 0)
    } }
  }

  test("a declaration that commits between a retirement's last reading and its decision leaves nothing to retire: the run is refused, the source is Active, the one receipt stands") {
    timed("declared first") { inWorld { w =>
      val reached = new CountDownLatch(1)
      val go = new CountDownLatch(1)
      val armed = new AtomicBoolean(false)
      val scanned = new AtomicBoolean(false)
      val held = new AtomicBoolean(false)
      val exports = new AtomicInteger(0)
      // The runner reads the Verified target a second time just before it retires; the retirement's own decision is the
      // first transaction of the exclusive fence that follows its sealed re-scan.
      val release = opening(w)(IO.unit)(inner => new Forwarding(inner) {
        override def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = {
          if (exports.incrementAndGet() == 2) { scanned.set(false); armed.set(true) }
          inner.exporting(bounds)(work)
        }
      })
      val cut = new Cut
      cut.preparing = sql => if (armed.get) {
        if (sql.contains("pg_advisory_xact_lock_shared")) scanned.set(true)
        else if (scanned.get && sql == PostgresTransferFence.StartLock && held.compareAndSet(false, true)) { reached.countDown(); await(go) }
      }
      val running = beside { try callAs(w, release, w.json, cut.seams, "run", w.id.value.toString) finally reached.countDown() }
      await(reached)
      assert(!running.isDone, scala.util.Try(running.get()).toString)
      val SourceStanding.Frozen(frozen) = w.sourceStanding: @unchecked
      val calls = new AtomicInteger(0)
      val declared = declare(w, failing(calls), w.id, Confirmation.of(frozen).hex)
      go.countDown()
      assertEquals((declared.code, declared.err, declared.out.size), (0, Nil, 1))
      val ran = running.get()
      assertEquals((ran.code, ran.refusal), (1, code(Refusal.WrongRetirement)))
      assertEquals(w.sourceStanding, SourceStanding.Active(w.archive): SourceStanding)
      assertEquals(receipts(w.f).size, 1)
      assert(!fenced(w.f))
      assert(!w.targetStanding.isInstanceOf[TargetStanding.Complete])
      assertEquals(calls.get, 0)
      // neither command can bring the retirement back
      assertEquals(w.invoke("resume").refusal, code(Refusal.SourceChanged))
      assertEquals(w.invoke("run").refusal, code(Refusal.SourceChanged))
    } }
  }
}
