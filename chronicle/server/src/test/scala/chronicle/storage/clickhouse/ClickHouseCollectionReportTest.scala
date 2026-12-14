package chronicle.storage.clickhouse

import cats.effect.{Deferred, IO, Ref, Resource}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.plugins.StoreLaunch
import chronicle.storage.files.{FileLayout, RootBinding}
import chronicle.storage.transfer.Manifest.Placement
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, Planted, Row, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.runtime.StartFailure
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Try

/** The inventory report and its two read-only consumers (owner decision Q639): nothing here may delete or store. */
final class ClickHouseCollectionReportTest extends munit.FunSuite {
  override val munitTimeout = ClickHouseAdapter.LegBound

  import CollectionCases.*
  import ClickHouseCollectionReport.{Age, ControlRowBudget, Index, Interval, Queued, Report, Stopped, command, known, serving}
  import ClickHouseCollectionReport.{Reason as ReportReason, Refused as ReportRefused}
  import ClickHouseCollectionControl.{Reason as ControlReason, Refused as ControlRefused}
  import ClickHouseCollectionInventory.{MissingPrivileges, Reason as InventoryReason, Refused as InventoryRefused}

  private val request = StoreLaunch.Command(ClickHouseCollectionControl.CommandName, Nil)

  private def selected(fixture: ClickHouseFixture): Config =
    config.copy(nativeStore = Some(NativeStoreSettings.ClickHouse(fixture.db.endpoint, 30.seconds, NativeStoreSettings.Placement.InStore)))

  private def reporter(fixture: ClickHouseFixture, engine: ClickHouseEngine, placement: Placement = Placement.Store,
      budget: Long = ControlRowBudget): ClickHouseCollectionReport =
    new ClickHouseCollectionReport(engine, Engines.config(fixture.db, Engines.Units), catalog, placement, budget)

  private def holding(report: ClickHouseCollectionReport): Stopped = new Stopped {
    def exclusive(selected: Config): Resource[IO, ClickHouseCollectionReport] = Resource.pure(report)
  }

  /** The one-shot as the strict dispatch calls it: what it told, and how it ended. */
  private def oneShot(fixture: ClickHouseFixture, installed: Option[Stopped], operation: StoreLaunch.Command = request): (Either[Throwable, Boolean], List[String]) = {
    val told = new ConcurrentLinkedQueue[String]
    val result = command(selected(fixture), operation, installed, line => { told.add(line); () }).use(identity).attempt.unsafeRunSync()
    result -> told.asScala.toList
  }

  private def refusedWith(error: Throwable, code: String): Unit = assertEquals(StartFailure.classify(error, known).code, code)

  private val offered = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)
  private val authority = ManifestAuthority("report-test", None)

  /** A published source of `index`, then an ordinary-origin queue item: its head's description replaced. */
  private def edited(engine: ClickHouseEngine, index: ClickHouseRetrieval): Unit = {
    val store = index.units(engine)
    val source = UUID.randomUUID().toString
    val empty = StageProgress.Empty
    val life = store.unit(_.createIncarnation(source, Incarnation.Initial)(true)).unsafeRunSync()
    val token = store.unit { unit =>
      val draft = unit.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("v1", None, Set.empty), "v1", offered, 0))
      unit.beginStage(StageSpec(source, life, "v1", None, authority, LexicalRule.id, ManifestMode.WordsOnly, 0, draft,
        Set.empty, None, None, empty.digest, None))(Some(authority))
    }.unsafeRunSync()
    val head = store.unit { unit =>
      unit.sealStage(token, empty, 0)(Some(authority))
      unit.installStage(token)(Some(authority))
      unit.manifestHead(source).get
    }.unsafeRunSync()
    store.unit(_.describeManifest(source, head, offered.copy(audience = Set("reader")))).unsafeRunSync()
  }

  /** `count` purge-origin queue items of `index`: a joint unit admits at most `ManifestWire.Switches` (16) switches. */
  private def purged(engine: ClickHouseEngine, index: ClickHouseRetrieval, count: Int): Unit = {
    val store = index.units(engine)
    Vector.fill(count)(UUID.randomUUID().toString).grouped(8).foreach { group =>
      val lives = store.unit(unit => group.map(id => id -> unit.createIncarnation(id, Incarnation.Initial)(true))).unsafeRunSync()
      store.unit(unit => lives.foreach((id, life) => unit.purgeManifest(id, life))).unsafeRunSync()
    }
  }

  private def backlog(engine: ClickHouseEngine, index: ClickHouseRetrieval): CollectionBacklog = index.units(engine).read(_.collectionBacklog).unsafeRunSync()
  private def checkpoints(engine: ClickHouseEngine): List[Long] = List(heads, pieces).map(_.units(engine).read(_.collectionCheckpoint).unsafeRunSync())

  /** The active parts of every table of the database, by the server's own part list (not the report's catalog read). */
  private def parts(fixture: ClickHouseFixture): Map[String, (Long, Long)] = fixture.db.rows(
    "SELECT table AS name, sum(rows) AS r, sum(bytes_on_disk) AS b FROM system.parts WHERE database = currentDatabase() AND active GROUP BY table")
    .map(row => row.text("name") -> (row.whole("r") -> row.whole("b"))).toMap

  private def state(fixture: ClickHouseFixture, engine: ClickHouseEngine) = (head(fixture), control(fixture), messages(fixture), checkpoints(engine))

  private def sampled(line: String): Unit = println(s"REPORT SAMPLE: $line")
  private def refusal(error: Throwable): Unit =
    println("REFUSAL SAMPLE: " + StartFailure.line("chronicle", ClickHouseCollectionControl.CommandName, StartFailure.classify(error, known), None))

  test("today's control refuses before any inventory; the stopped one-shot reports queue work and tables, then refuses deletion") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val storage = prepare(fixture, engine)
    storage.ingest("a", Fixtures.snapshot())
    storage.ingest("b", Fixtures.snapshot())
    List(heads, pieces).foreach { index => edited(engine, index); purged(engine, index, 2) }
    // Obsolete physical versions of one key: five rows where one is logical.
    (1 to 5).foreach(n => engine.write(_.put(Row("report_obsolete", "key", s"v$n", Columns.empty))).unsafeRunSync())
    val expected = List(Index.Heads -> heads, Index.Pieces -> pieces).map((index, binding) => index -> backlog(engine, binding))
    assert(expected.forall((_, work) => work.items >= 3L && work.oldestPurge.nonEmpty && work.oldest.nonEmpty))

    // What the guarded control answers today: nothing is inventoried, nothing is told.
    val told = new ConcurrentLinkedQueue[String]
    val refused = ClickHouseCollectionControl.command(selected(fixture), request, None, line => { told.add(line); () }).use(identity).attempt.unsafeRunSync()
    assertEquals(refused.swap.toOption.collect { case ControlRefused(reason) => reason }, Some(ControlReason.Unavailable))
    assert(told.isEmpty)

    val before = state(fixture, engine)
    val partsBefore = parts(fixture)
    val report = reporter(fixture, engine).read.unsafeRunSync()
    val partsAfter = parts(fixture)
    assertEquals(state(fixture, engine), before)
    assertEquals(report.head, before._1)
    assertEquals(report.queues.map(_.index), Vector(Index.Heads, Index.Pieces))
    expected.foreach { (index, work) =>
      val queued = report.queues.find(_.index == index).get
      assertEquals(queued.items, work.items)
      assertEquals(queued.oldest.map(_.origin), work.oldest)
      assertEquals(queued.oldestPurge.map(_.origin), work.oldestPurge)
      assertEquals(queued.oldest.map(_.millis), work.oldest.map(at => report.serverMillis - at.toEpochMilli))
      assert(queued.oldest.get.millis >= 0L && queued.oldestPurge.get.millis >= 0L)
    }
    val everything = ChronicleTables.all(List(profile.space.dimensions)) ++ pieces.tables ++ heads.tables
    assertEquals(report.tables.map(_.table).toSet, everything.map(_.name).toSet + "control")
    assertEquals(report.tables.map(_.table).distinct.size, report.tables.size)
    report.tables.foreach { table =>
      // A table with no active part is absent from the part list: it holds nothing.
      val (rowsBefore, bytesBefore) = partsBefore.getOrElse(table.table, (0L, 0L))
      val (rowsAfter, bytesAfter) = partsAfter.getOrElse(table.table, (0L, 0L))
      assertEquals(table.rows.count, rowsBefore)
      assertEquals(table.rows.count, rowsAfter)
      // A background merge can change compressed bytes between the two part lists, never invent a third value.
      assert(Set(bytesBefore, bytesAfter).contains(table.bytes.count))
    }
    assert(report.tables.find(_.table == "control").get.rows.count >= 5L)

    val (result, lines) = oneShot(fixture, Some(holding(reporter(fixture, engine))))
    refusedWith(result.swap.toOption.get, ReportReason.DeletionDisabled.code)
    assertEquals(result.swap.toOption.collect { case ReportRefused(reason) => reason }, Some(ReportReason.DeletionDisabled))
    assertEquals(lines.size, 1)
    assert(lines.head.contains(report.target.instance.toString))
    assert(!lines.head.contains(fixture.db.name) && !lines.head.contains(fixture.db.endpoint.uri.toString))
    sampled(lines.head)
    refusal(result.swap.toOption.get)
    assertEquals(state(fixture, engine), before)
    assertEquals(parts(fixture).map((table, counts) => table -> counts._1), partsBefore.map((table, counts) => table -> counts._1))
  }}

  test("empty queues give a verified report and the same refusal; a dropped required table is an inventory error with no report") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine)
    val before = state(fixture, engine)
    val report = reporter(fixture, engine).read.unsafeRunSync()
    assertEquals(report.queues, Vector(Queued(Index.Heads, 0L, None, None), Queued(Index.Pieces, 0L, None, None)))
    val (result, lines) = oneShot(fixture, Some(holding(reporter(fixture, engine))))
    assertEquals(result.swap.toOption.collect { case ReportRefused(reason) => reason }, Some(ReportReason.DeletionDisabled))
    assertEquals(lines.size, 1)
    assertEquals(state(fixture, engine), before)

    fixture.db.command(s"DROP TABLE ${ChronicleTables.Messages.name} SYNC")
    val (broken, told) = oneShot(fixture, Some(holding(reporter(fixture, engine))))
    refusedWith(broken.swap.toOption.get, InventoryReason.Catalogue.code)
    assertEquals(told, Nil)
    assertEquals(head(fixture), before._1)
    assertEquals(control(fixture), before._2)
  }}

  test("sanitized missing privileges and hidden names give no report and no guessed zero; reads without any delete privilege report") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val storage = prepare(fixture, engine)
    storage.ingest("a", Fixtures.snapshot())
    val db = fixture.db
    val before = state(fixture, engine)
    val user = "report_test_" + UUID.randomUUID().toString.replace("-", "")
    val visibility = s"SHOW TABLES ON ${db.name}.*"
    val show = s"SHOW ON ${db.name}.*"
    val policies = "SHOW ROW POLICIES ON *.*"
    val system = List("SELECT ON system.tables", "SELECT ON system.databases", "SELECT ON system.detached_tables", "SELECT ON system.row_policies")
    val readControl = s"SELECT ON ${db.name}.control"
    def grant(grants: List[String]): Unit = {
      db.command(s"REVOKE ALL ON *.* FROM $user")
      db.command(s"GRANT ${grants.mkString(", ")} TO $user")
    }
    db.command(s"CREATE USER $user IDENTIFIED WITH no_password")
    grant(readControl :: s"SHOW TABLES ON ${db.name}.incarnation" :: system)
    val settings = Engines.config(db, Engines.Units).copy(endpoint = db.endpoint.copy(user = user, passwordFile = None))
    val (restricted, release) = ClickHouseEngine.resource(settings).allocated.unsafeRunSync()
    try {
      def attempt: (Either[Throwable, Boolean], List[String]) = {
        val told = new ConcurrentLinkedQueue[String]
        val report = new ClickHouseCollectionReport(restricted, settings, catalog, Placement.Store)
        val result = command(selected(fixture), request, Some(holding(report)), line => { told.add(line); () }).use(identity).attempt.unsafeRunSync()
        result -> told.asScala.toList
      }
      def denied(missing: String): Unit = {
        val (result, told) = attempt
        val reason = StartFailure.classify(result.swap.toOption.get, known)
        assertEquals(reason.code, "collection-not-permitted")
        assert(reason.message.contains(missing))
        assert(!reason.message.contains(db.endpoint.uri.toString))
        assertEquals(told, Nil)
        assertEquals(state(fixture, engine), before)
      }
      denied(visibility)
      // No read privilege on the archive itself: named, never read as an empty archive.
      grant(show :: policies :: system)
      denied(readControl)
      val reading = s"SELECT ON ${db.name}.*"
      grant(show :: policies :: reading :: system)
      val policy = s"mask_$user"
      db.command(s"CREATE ROW POLICY $policy ON system.tables FOR SELECT USING name != '${ChronicleTables.Messages.name}' TO $user")
      try denied("unfiltered SELECT ON system.tables") finally db.command(s"DROP ROW POLICY $policy ON system.tables")
      // Read privileges only: no ALTER, no DELETE, and the report is whole.
      val (result, told) = attempt
      assertEquals(result.swap.toOption.collect { case ReportRefused(reason) => reason }, Some(ReportReason.DeletionDisabled))
      assertEquals(told.size, 1)
      assertEquals(state(fixture, engine), before)
    } finally try release.unsafeRunSync() finally db.command(s"DROP USER $user")
  }}

  private final class Pace(waiting: Queue[IO, Deferred[IO, Unit]], asked: Queue[IO, FiniteDuration]) {
    def delay(interval: FiniteDuration): IO[Unit] = Deferred[IO, Unit].flatMap(gate => asked.offer(interval) *> waiting.offer(gate) *> gate.get)
    def atDelay: IO[(Deferred[IO, Unit], FiniteDuration)] = (waiting.take, asked.take).tupled
    def pending: IO[Option[Deferred[IO, Unit]]] = waiting.tryTake
  }
  private def pace: IO[Pace] = (Queue.unbounded[IO, Deferred[IO, Unit]], Queue.unbounded[IO, FiniteDuration]).mapN(new Pace(_, _))

  test("the schedule reports once per interval and never deletes; a failed sink or read leaves the next interval; cancelling ends it") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val storage = prepare(fixture, engine)
    storage.ingest("a", Fixtures.snapshot())
    val owner = reporter(fixture, engine)
    val every = 250.millis
    val before = state(fixture, engine)
    (for {
      clock <- pace
      lines <- Queue.unbounded[IO, String]
      calls <- Ref.of[IO, Int](0)
      sink = (line: String) => calls.getAndUpdate(_ + 1).flatMap {
        case 0 => lines.offer(line) *> IO.raiseError(new IllegalStateException("simulated sink failure"))
        case _ => lines.offer(line)
      }
      scope = serving(Some(owner), clock.delay, every, sink)
      _ <- scope.use { _ =>
        for {
          first <- clock.atDelay
          _ <- IO(assertEquals(first._2, every))
          _ <- lines.tryTake.flatMap(none => IO(assertEquals(none, None)))
          duplicate <- scope.use(_ => IO.unit).attempt
          _ <- IO(assertEquals(duplicate.swap.toOption.collect { case ControlRefused(reason) => reason }, Some(ControlReason.AlreadyScheduled)))
          _ <- first._1.complete(())
          // The first line failed its sink; the refusal still follows it, and no second read is made at once.
          reported <- lines.take
          refusal <- lines.take
          _ <- IO(assert(reported.contains("gross-physical")))
          _ <- IO(assert(refusal.contains(s"code=${ReportReason.DeletionDisabled.code} ")))
          second <- clock.atDelay
          _ <- lines.tryTake.flatMap(none => IO(assertEquals(none, None)))
          _ <- second._1.complete(())
          again <- lines.take
          _ <- lines.take
          _ <- IO(assert(again.contains("gross-physical")))
          third <- clock.atDelay
          // Two reports and their refusals changed nothing, and the logical lane is not blocked behind the held interval.
          _ <- IO.blocking(assertEquals(state(fixture, engine), before))
          _ <- IO.blocking(storage.ingest("b", Fixtures.snapshot()))
          _ <- IO.blocking(fixture.db.command(s"DROP TABLE ${ChronicleTables.Messages.name} SYNC"))
          _ <- third._1.complete(())
          // A read that fails is its own typed line and never "inventoried, deletion disabled".
          failed <- lines.take
          _ <- IO(assert(failed.contains(s"code=${InventoryReason.Catalogue.code} ")))
          _ <- IO(assert(!failed.contains("gross-physical") && !failed.contains(ReportReason.DeletionDisabled.code)))
          _ <- clock.atDelay
        } yield ()
      }
      _ <- clock.pending.flatMap(none => IO(assertEquals(none, None)))
      _ <- lines.tryTake.flatMap(none => IO(assertEquals(none, None)))
      // The owner is released with nothing of the schedule left: it can be scheduled again.
      _ <- serving(Some(owner), clock.delay, every, sink).use(_ => clock.atDelay.void)
    } yield ()).unsafeRunSync()
  }}

  test("the production schedule waits its interval before the first report") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine)
    (for {
      asked <- Deferred[IO, FiniteDuration]
      release <- Deferred[IO, Unit]
      lines <- Queue.unbounded[IO, String]
      _ <- serving(Some(reporter(fixture, engine)), interval => asked.complete(interval) *> release.get, line => lines.offer(line)).use { _ =>
        for {
          interval <- asked.get
          _ <- IO(assertEquals(interval, Interval))
          _ <- IO(assertEquals(interval, ClickHouseStorage.collectionInterval))
          _ <- lines.tryTake.flatMap(none => IO(assertEquals(none, None)))
          _ <- release.complete(())
          line <- lines.take
          _ <- IO(assert(line.contains("gross-physical")))
        } yield ()
      }
    } yield ()).unsafeRunSync()
  }}

  test("a pristine store, a transfer reservation and a mismatched root report nothing and create nothing") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    def tables = fixture.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name"))
    val empty = tables
    val (pristine, told) = oneShot(fixture, Some(holding(reporter(fixture, engine))))
    refusedWith(pristine.swap.toOption.get, InventoryReason.Unprepared.code)
    assertEquals(told, Nil)
    assertEquals(tables, empty)

    prepare(fixture, engine).ingest("a", Fixtures.snapshot())
    val root = Files.createTempDirectory("chronicle-report-placement-")
    val sentinel = root.resolve("sentinel")
    try {
      Files.writeString(sentinel, "directory owner bytes")
      val before = state(fixture, engine)
      val other = RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1L, 1L)
      val (mismatch, nothing) = oneShot(fixture, Some(holding(reporter(fixture, engine, Placement.Files(other)))))
      refusedWith(mismatch.swap.toOption.get, InventoryReason.PlacementMismatch.code)
      assertEquals(nothing, Nil)
      assertEquals(Files.readString(sentinel), "directory owner bytes")
      val listed = Files.list(root)
      try assertEquals(listed.toArray.toList, List(sentinel)) finally listed.close()
      assertEquals(state(fixture, engine), before)
    } finally { Files.deleteIfExists(sentinel); Files.delete(root) }

    engine.write(_.put(ClickHouseTransferRows.state(reservation(fixture), serving = false))).unsafeRunSync()
    val reserved = state(fixture, engine)
    val (held, none) = oneShot(fixture, Some(holding(reporter(fixture, engine))))
    refusedWith(held.swap.toOption.get, InventoryReason.TransferReserved.code)
    assertEquals(none, Nil)
    assertEquals(state(fixture, engine), reserved)
  }}

  test("store and arguments are judged before any authority is opened") {
    val opened = new java.util.concurrent.atomic.AtomicInteger
    val installed: Option[Stopped] = Some(new Stopped {
      def exclusive(selected: Config): Resource[IO, ClickHouseCollectionReport] = Resource.eval(IO { opened.incrementAndGet(); throw new AssertionError("opened") })
    })
    val endpoint = ponygirls.clickhouse.Endpoint(java.net.URI.create("http://127.0.0.1:1"), "unused", "unused", None)
    val clickhouse = Some(NativeStoreSettings.ClickHouse(endpoint, 1.second, NativeStoreSettings.Placement.InStore))
    def admitted(selected: Option[NativeStoreSettings], operation: StoreLaunch.Command, stopped: Option[Stopped]) =
      ClickHouseCollectionReport.admit(selected, operation, stopped).attempt.unsafeRunSync()
    assertEquals(admitted(clickhouse, request.copy(arguments = List("--now")), installed).swap.toOption.collect { case ControlRefused(r) => r }, Some(ControlReason.Arguments))
    assertEquals(admitted(clickhouse, request.copy(name = "other"), installed).swap.toOption.collect { case ControlRefused(r) => r }, Some(ControlReason.Arguments))
    assertEquals(admitted(None, request, installed).swap.toOption.collect { case ControlRefused(r) => r }, Some(ControlReason.WrongStore))
    assertEquals(admitted(clickhouse, request, None).swap.toOption.collect { case ReportRefused(r) => r }, Some(ReportReason.NotInstalled))
    assertEquals(opened.get, 0)
  }

  /** What a statement of the engine's wire read, by the server's own summary; the census's own wire (catalog, grants,
    * three keyed reads) is not this engine's and is not metered. */
  private final class Meter(under: Wire) extends Wire {
    final case class Seen(name: String, snapshot: Option[(String, String)], rows: Long, bytes: Long, millis: Double)
    private val seen = new ConcurrentLinkedQueue[Seen]
    def statements: Vector[Seen] = seen.asScala.toVector
    def send(request: WireRequest): WireAnswer = {
      val start = System.nanoTime()
      val answer = under.send(request)
      val elapsed = (System.nanoTime() - start) / 1e6
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def read(field: String): Long = summary.flatMap(c => c.get[Long](field).toOption.orElse(c.get[String](field).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      val parameters = request.query.toMap
      val snapshot = for { kind <- parameters.get("param_snapshot_kind_0"); prefix <- parameters.get("param_snapshot_prefix_0") } yield kind -> prefix
      seen.add(Seen(ClickHouseFixture.named(request), snapshot, read("read_rows"), read("read_bytes"), elapsed))
      answer
    }
  }
  private def load: String = new String(Files.readAllBytes(java.nio.file.Path.of("/proc/loadavg"))).split(' ').head

  test("measured footprint at the supported size, and the whole refusal one row over it") { ClickHouseFixture { fixture =>
    // Two versions of every key of a kind nothing reads: the retained, obsolete physical rows of the control log.
    val planted = new Planted(fixture.db)
    planted.generated("report_plant", 48000, deleted = false, body = "v1")
    planted.generated("report_plant", 48000, deleted = false, body = "v2")
    val engine = fixture.engine()
    val storage = prepare(fixture, engine)
    storage.ingest("a", Fixtures.snapshot())
    List(heads, pieces).foreach { index => edited(engine, index); purged(engine, index, 150) }
    val meter = new Meter(fixture.db.wire())
    val metered = fixture.over(_ => meter)
    val before = (head(fixture), parts(fixture).map((table, counts) => table -> counts._1))
    val mark = fixture.db.rows("SELECT toUnixTimestamp64Micro(now64(6)) AS t").head.whole("t")
    val host = load
    val started = System.nanoTime()
    val report = reporter(fixture, metered).read.unsafeRunSync()
    val elapsed = (System.nanoTime() - started) / 1e6
    val ended = load
    val controlRows = report.tables.find(_.table == "control").get.rows.count
    println(f"FOOTPRINT report: $elapsed%.0f ms at load $host→$ended, ${report.tables.size} verified tables, control $controlRows gross rows " +
      s"(planted 96000), queues ${report.queues.map(q => s"${q.index.label}=${q.items}").mkString(",")}, " +
      s"engine statements ${meter.statements.size}: ${meter.statements.map(_.rows).sum} rows/${meter.statements.map(_.bytes).sum} bytes, " +
      f"slowest ${meter.statements.map(_.millis).maxOption.getOrElse(0.0)}%.0f ms")
    meter.statements.groupBy(_.name).toVector.sortBy(-_._2.map(_.rows).sum).take(8).foreach { (name, group) =>
      println(s"FOOTPRINT statement $name: ${group.size} statements, ${group.map(_.rows).sum} rows/${group.map(_.bytes).sum} bytes, " +
        f"peak ${group.map(_.rows).max} rows, slowest ${group.map(_.millis).max}%.0f ms")
    }
    Try {
      val whole = fixture.db.rows("SELECT sum(marks) AS marks, sum(rows) AS r FROM system.parts WHERE database = currentDatabase() AND table = 'control' AND active").head
      println(s"FOOTPRINT control: ${whole.whole("r")} rows in ${whole.whole("marks")} granules (native parts)")
      meter.statements.flatMap(_.snapshot).distinct.filter((kind, prefix) => (kind + prefix).forall(c => c.isLetterOrDigit || "/-_.:".contains(c))).foreach { (kind, prefix) =>
        val plan = fixture.db.rows(s"EXPLAIN indexes = 1 SELECT key FROM control WHERE kind = '$kind' AND startsWith(key, '$prefix')").map(_.text("explain").trim)
        println(s"FOOTPRINT granules kind=$kind prefix=$prefix: ${plan.filter(l => l.startsWith("Granules") || l.startsWith("Parts")).mkString(" | ")}")
      }
    }.recover { case error => println(s"FOOTPRINT granules unavailable: ${error.getClass.getSimpleName} ${Option(error.getMessage).fold("")(_.take(200))}") }
    assert(report.queues.forall(_.items >= 150L))
    assert(controlRows >= 96000L && controlRows <= ControlRowBudget)
    assert(elapsed.millis < Engines.Units.duration / 2)
    assert(meter.statements.forall(_.millis.millis < Engines.config(fixture.db, Engines.Units).statements.deadline / 2))
    assertEquals((head(fixture), parts(fixture).map((table, counts) => table -> counts._1)), before)

    // One row over a budget that this archive fills exactly: refused whole, before any queue is read, nothing told.
    val refusing = System.nanoTime()
    val (result, told) = oneShot(fixture, Some(holding(reporter(fixture, engine, budget = controlRows - 1L))))
    val refused = (System.nanoTime() - refusing) / 1e6
    println(f"FOOTPRINT refusal: $refused%.0f ms at load ${load}")
    refusal(result.swap.toOption.get)
    assertEquals(result.swap.toOption.collect { case ReportRefused(reason) => reason }, Some(ReportReason.OverBudget))
    refusedWith(result.swap.toOption.get, ReportReason.OverBudget.code)
    assertEquals(told, Nil)
    assertEquals(head(fixture), before._1)
    assert(refused.millis < Engines.Units.duration / 2)
  }}
}
