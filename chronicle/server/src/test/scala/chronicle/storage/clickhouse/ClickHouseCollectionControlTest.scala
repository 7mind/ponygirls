package chronicle.storage.clickhouse

import cats.effect.{Deferred, IO, Ref, Resource}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import chronicle.plugins.StoreLaunch
import chronicle.storage.files.{FileLayout, RootBinding}
import chronicle.storage.transfer.Manifest.Placement
import distage.{Module, ModuleDef}
import io.circe.Json
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.clickhouse.{Collected, CollectionLimits}
import ponygirls.runtime.StartFailure
import ponygirls.storage.Store
import scala.concurrent.duration.*

final class ClickHouseCollectionControlTest extends munit.FunSuite {
  import ClickHouseCollectionControl.*
  import CollectionCases.*
  import ClickHouseCollectionInventory.Snapshot

  private val request = StoreLaunch.Command(CommandName, Nil)
  private def simulated(snapshot: Snapshot, guardLost: Boolean, unfinished: List[String]): Collected =
    Collected(snapshot.head, 0L, 0L, CollectionLimits.production.horizon, 0, Map.empty, Map.empty, 0L, Map.empty, 0L,
      Nil, unfinished, Duration.Zero, Duration.Zero, Duration.Zero, guardLost)

  private def capability(work: Snapshot => IO[Collected]): GuardedPass = new GuardedPass {
    def run(snapshot: Snapshot): IO[Collected] = work(snapshot)
  }
  private def offline(authority: Resource[IO, Owner]): Offline = new Offline {
    def exclusive(selected: Config): Resource[IO, Owner] = authority
  }

  private def simulatedGraph(installed: Option[Offline], probes: AtomicInteger): Module = new ModuleDef {
    tag(Store.ClickHouse)
    make[StoreLaunch].from { (selected: NativeStoreSettings) =>
      val waited = Resource.pure[IO, IO[StoreLaunch.Observation]](IO {
        probes.incrementAndGet()
        new StoreLaunch.Observation(None, _ => new StoreLaunch.Open((_, _) => throw new AssertionError("the strict command cannot start serving"),
          (resolved, operation, told) => command(resolved, operation, installed, told)))
      })
      new StoreLaunch(waited, admit(Some(selected), _, installed))
    }
  }

  private def file(fixture: ClickHouseFixture, path: Option[java.nio.file.Path]): Json = {
    val endpoint = fixture.db.endpoint
    def text(value: String): Json = Json.fromString(value)
    val fields = List("url" -> text(endpoint.uri.toString), "database" -> text(endpoint.database), "user" -> text(endpoint.user)) ++
      endpoint.passwordFile.toList.map(p => "passwordFile" -> text(p.toString))
    IdentityCases.json(config, IdentityCases.declared(config)).mapObject { obj =>
      val selected = List("jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits").foldLeft(obj)((all, key) => all.remove(key))
        .add("storage", text("clickhouse")).add("clickhouse", Json.obj(fields*))
        .add("search", Json.obj("index" -> text("shared"), "indexDeadlineMs" -> Json.fromInt(250)))
      path.fold(selected)(root => selected.add("files", text("filesystem")).add("data_dir", text(root.toString)))
    }
  }

  private def refused(error: Throwable, code: String): Unit = {
    val (stage, _, cause) = StartFailure.unstage(error)
    assertEquals(stage, CommandName)
    assertEquals(StartFailure.classify(cause, known).code, code)
  }

  private def strict(fixture: ClickHouseFixture, installed: Option[Offline], path: Option[java.nio.file.Path], probes: AtomicInteger,
      operation: StoreLaunch.Command, told: String => Unit): Either[Throwable, Boolean] = IdentityCases.written(file(fixture, path)) { input =>
    DarkStoreProcess.command(input, simulatedGraph(installed, probes), operation, EmbeddingIdentity.Watch.production, told).attempt.unsafeRunSync()
  }

  test("dark strict command runs one non-deleting simulated pass and does not acknowledge simulated loss or incompleteness") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine).ingest("a", Fixtures.snapshot())
    val before = (head(fixture), control(fixture), messages(fixture))
    val runs = new AtomicInteger
    val opened = new AtomicInteger
    val probes = new AtomicInteger
    def invoke(lost: Boolean, unfinished: List[String]): (Either[Throwable, Boolean], List[String]) = {
      val owner = new Owner(inventory(fixture, engine, Placement.Store), capability { snapshot => IO {
        assertEquals(opened.get, 1)
        runs.incrementAndGet()
        simulated(snapshot, lost, unfinished)
      }})
      val authority = Resource.make(IO { opened.incrementAndGet(); owner })(_ => IO(opened.decrementAndGet()).void)
      val reported = List.newBuilder[String]
      val result = strict(fixture, Some(offline(authority)), None, probes, request, line => {
        assertEquals(opened.get, 0)
        reported += line
        ()
      })
      result -> reported.result()
    }
    val (success, summary) = invoke(false, Nil)
    assertEquals(success, Right(true))
    assertEquals(summary.size, 1)
    val (lost, lostSummary) = invoke(true, Nil)
    refused(lost.swap.toOption.get, Reason.GuardLost.code)
    assertEquals(lostSummary, Nil)
    val (partial, partialSummary) = invoke(false, List(ChronicleTables.Raw.name))
    refused(partial.swap.toOption.get, Reason.Incomplete.code)
    assertEquals(partialSummary, Nil)
    assertEquals(runs.get, 3)
    assertEquals(probes.get, 3)
    assertEquals((head(fixture), control(fixture), messages(fixture)), before)
  }}

  test("dark strict command with no non-deleting capability refuses before probing a prepared graph") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine).ingest("a", Fixtures.snapshot())
    val before = (head(fixture), control(fixture), messages(fixture))
    val probes = new AtomicInteger
    val error = strict(fixture, None, None, probes, request, _ => fail("reported success")).swap.toOption.get
    refused(error, Reason.Unavailable.code)
    assertEquals(probes.get, 0)
    assertEquals((head(fixture), control(fixture), messages(fixture)), before)
    assertEquals(intercept[Refused](serving(None, _ => IO.unit).use(_ => IO.unit).unsafeRunSync()).reason, Reason.Unavailable)
  }}

  test("dark strict command on a pristine database refuses before the non-deleting capability or layout creation") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    def tables = fixture.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase()").map(_.text("name"))
    assertEquals(tables, Vector.empty)
    val owner = new Owner(inventory(fixture, engine, Placement.Store), capability(_ => IO(fail("pristine pass"))))
    val error = strict(fixture, Some(offline(Resource.pure(owner))), None, new AtomicInteger, request, _ => fail("reported success")).swap.toOption.get
    refused(error, ClickHouseCollectionInventory.Reason.Unprepared.code)
    assertEquals(tables, Vector.empty)
  }}

  test("dark strict command refuses simulated serving ownership, a reserved target and a wrong placement without a non-deleting pass") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine).ingest("a", Fixtures.snapshot())
    val before = (head(fixture), control(fixture), messages(fixture))
    val busy = offline(Resource.eval(IO.raiseError[Owner](Refused(Reason.Busy)))) // simulated authority conflict
    val probes = new AtomicInteger
    refused(strict(fixture, Some(busy), None, probes, request, _ => fail("reported success")).swap.toOption.get, Reason.Busy.code)
    assertEquals((head(fixture), control(fixture), messages(fixture)), before)
    val root = Files.createTempDirectory("chronicle-collection-placement-")
    val sentinel = root.resolve("sentinel")
    try {
      Files.writeString(sentinel, "directory owner bytes")
      val selected = RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1L, 1L)
      val wrong = new Owner(inventory(fixture, engine, Placement.Files(selected)), capability(_ => IO(fail("wrong-placement pass"))))
      val error = strict(fixture, Some(offline(Resource.pure(wrong))), Some(root), probes, request, _ => fail("reported success")).swap.toOption.get
      refused(error, ClickHouseCollectionInventory.Reason.PlacementMismatch.code)
      assertEquals(Files.readString(sentinel), "directory owner bytes")
      val listed = Files.list(root)
      try assertEquals(listed.toArray.toList, List(sentinel)) finally listed.close()
      assertEquals((head(fixture), control(fixture), messages(fixture)), before)
    } finally { Files.deleteIfExists(sentinel); Files.delete(root) }
    val r = reservation(fixture)
    engine.write(_.put(ClickHouseTransferRows.state(r, serving = false))).unsafeRunSync()
    val reserved = (head(fixture), control(fixture), messages(fixture))
    val held = new Owner(inventory(fixture, engine, Placement.Store), capability(_ => IO(fail("reserved pass"))))
    refused(strict(fixture, Some(offline(Resource.pure(held))), None, probes, request, _ => fail("reported success")).swap.toOption.get,
      ClickHouseCollectionInventory.Reason.TransferReserved.code)
    assertEquals((head(fixture), control(fixture), messages(fixture)), reserved)
  }}

  test("a missing required Manifest binding never reaches the non-deleting strict capability") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    ordinary(fixture, engine).ingest("a", Fixtures.snapshot())
    engine.createTables(pieces.tables ++ heads.tables).unsafeRunSync()
    pieces.migrate(engine).unsafeRunSync()
    val beforeHeads = head(fixture)
    heads.migrate(engine).unsafeRunSync()
    // Manifest migration writes one lexical binding with a body; the engine's header has none.
    val Vector(rule) = fixture.db.rows(s"SELECT kind, key FROM control WHERE seq > $beforeHeads AND body != ''"): @unchecked
    engine.write(_.delete(rule.text("kind"), rule.text("key"))).unsafeRunSync()
    val before = (head(fixture), control(fixture), messages(fixture))
    val owner = new Owner(inventory(fixture, engine, Placement.Store), capability(_ => IO(fail("partial Manifest inventory"))))
    refused(strict(fixture, Some(offline(Resource.pure(owner))), None, new AtomicInteger, request, _ => fail("reported success")).swap.toOption.get,
      ClickHouseCollectionInventory.Reason.ManifestBinding.code)
    assertEquals((head(fixture), control(fixture), messages(fixture)), before)
  }}

  test("a filesystem file still named after loss of its root row refuses non-deleting strict collection as Store") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, root) =>
      scala.util.Using.resource(ClickHouseFilesystemAdapter.diskSelection(root)) { selection =>
        val engine = fixture.engine()
        val storage = ClickHouseFilesystemAdapter.open(engine, fixture.limits, config, selection, UnitSeam.none)
        engine.createTables(pieces.tables ++ heads.tables).unsafeRunSync()
        engine.write { view => pieces.migrate(view, None); heads.migrate(view, None); () }.unsafeRunSync()
        val input = Fixtures.snapshot()
        val source = storage.ingest("a", input).sessionId
        val binding = storage.filePlacement.get.binding
        val fileKind = ChronicleKinds.FileObject
        val files = engine.read(_.range(fileKind.page()(None, 1))).unsafeRunSync()
        assertEquals(ClickHouseFileRows.entry(binding, files.head).disposition, ClickHouseFileRows.Disposition.Named)
        assertEquals(storage.rawStore(64).raw("a", source, None).files, input.files)
        engine.write(_.delete(ChronicleKinds.FileRoot.name, ClickHouseFileRows.RootKey)).unsafeRunSync()
        val before = (control(fixture), messages(fixture))
        val owner = new Owner(inventory(fixture, engine, Placement.Store), capability(snapshot => IO.pure(simulated(snapshot, false, Nil))))
        val result = strict(fixture, Some(offline(Resource.pure(owner))), None, new AtomicInteger, request, _ => ())
        assertEquals((control(fixture), messages(fixture)), before)
        result match {
          case Left(error) => refused(error, ClickHouseCollectionInventory.Reason.PlacementMismatch.code)
          case Right(answer) => fail(s"expected wrong-placement refusal, got $answer")
        }
      }
    }
  }

  private final class Pace(waiting: Queue[IO, Deferred[IO, Unit]]) {
    def delay(interval: FiniteDuration): IO[Unit] = Deferred[IO, Unit].flatMap(gate => waiting.offer(gate) *> gate.get)
    def atDelay: IO[Deferred[IO, Unit]] = waiting.take
    def pending: IO[Option[Deferred[IO, Unit]]] = waiting.tryTake
    def tick: IO[Boolean] = pending.flatMap(_.fold(IO.pure(false))(_.complete(())))
  }
  private def pace: IO[Pace] = Queue.unbounded[IO, Deferred[IO, Unit]].map(new Pace(_))

  test("the controlled delay starts before the first non-deleting turn; cancelling holds the turn through resolution and starts no more") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine)
    (for {
      clock <- pace
      entered <- Deferred[IO, Unit]
      resolve <- Deferred[IO, Unit]
      closing <- Deferred[IO, Unit]
      resolved <- Ref.of[IO, Int](0)
      runs <- Ref.of[IO, Int](0)
      reports <- Ref.of[IO, Int](0)
      owner = new Owner(inventory(fixture, engine, Placement.Store), capability(snapshot =>
        // Self-cancel while masked so the cancellation is pending before the simulated reply can return.
        runs.update(_ + 1) *> IO.canceled *> entered.complete(()) *> resolve.get *> resolved.update(_ + 1) *> IO.pure(simulated(snapshot, false, Nil))))
      scope = serving(Some(owner), clock.delay, _ => reports.update(_ + 1))
      // Always release the simulated work before closing the resource, even if an assertion fails.
      _ <- scope.allocated.flatMap { case (_, stop) =>
        (for {
          first <- clock.atDelay
          _ <- runs.get.flatMap(n => IO(assertEquals(n, 0)))
          _ <- first.complete(()) *> entered.get
          _ <- clock.tick.flatMap(ticked => IO(assert(!ticked)))
          _ <- runs.get.flatMap(n => IO(assertEquals(n, 1)))
          cancel <- (closing.complete(()) *> stop).start
          _ <- closing.get
          _ <- reports.get.flatMap(n => IO(assertEquals(n, 0)))
          _ <- resolve.complete(()) *> cancel.joinWithNever
          _ <- resolved.get.flatMap(n => IO(assertEquals(n, 1)))
          _ <- runs.get.flatMap(n => IO(assertEquals(n, 1)))
          _ <- reports.get.flatMap(n => IO(assertEquals(n, 0)))
        } yield ()).guarantee(resolve.complete(()).void *> stop)
      }
    } yield ()).unsafeRunSync()
  }}

  test("one owner refuses a second non-deleting schedule while its first turn is held") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine)
    (for {
      clock <- pace
      entered <- Deferred[IO, Unit]
      resolve <- Deferred[IO, Unit]
      owner = new Owner(inventory(fixture, engine, Placement.Store), capability(snapshot =>
        entered.complete(()) *> resolve.get.as(simulated(snapshot, false, Nil))))
      scope = serving(Some(owner), clock.delay, _ => IO.unit)
      _ <- scope.use { _ =>
        (for {
          tick <- clock.atDelay
          _ <- tick.complete(()) *> entered.get
          duplicate <- scope.use(_ => IO.unit).attempt
          _ <- IO(duplicate match {
            case Left(Refused(reason)) => assertEquals(reason, Reason.AlreadyScheduled)
            case other => fail(s"expected duplicate schedule refusal, got $other")
          })
        } yield ()).guarantee(resolve.complete(()).void)
      }
      _ <- scope.use(_ => IO.unit)
    } yield ()).unsafeRunSync()
  }}

  test("a failing log sink does not retry the non-deleting pass or stop its next interval") {
    Resource.make(IO.blocking(new ClickHouseFixture))(fixture => IO.blocking(fixture.close())).use { fixture =>
      for {
        engine <- IO.blocking { val engine = fixture.engine(); prepare(fixture, engine); engine }
        clock <- pace
        events <- Queue.unbounded[IO, String]
        runs <- Ref.of[IO, Int](0)
        recorded <- Ref.of[IO, Int](0)
        owner = new Owner(inventory(fixture, engine, Placement.Store), capability(snapshot => runs.getAndUpdate(_ + 1).flatMap {
          case 0 => IO.raiseError(new IllegalStateException("simulated pass failure"))
          case 1 => IO.pure(simulated(snapshot, false, Nil))
          case _ => IO(fail("unexpected extra turn"))
        }))
        log = (line: String) => recorded.getAndUpdate(_ + 1).flatMap {
          case 0 => events.offer(line) *> IO.raiseError(new IllegalStateException("simulated log failure"))
          case _ => events.offer(line)
        }
        _ <- serving(Some(owner), clock.delay, log).use { _ =>
          for {
            first <- clock.atDelay
            _ <- first.complete(())
            failed <- events.take
            _ <- IO(assert(failed.contains("code=internal ")))
            second <- clock.atDelay
            prior <- runs.get
            _ <- IO(assertEquals(prior, 1))
            _ <- second.complete(())
            completed <- events.take
            _ <- IO(assert(completed.contains("code=ok ")))
            total <- runs.get
            _ <- IO(assertEquals(total, 2))
          } yield ()
        }
      } yield ()
    }.unsafeToFuture()
  }

  test("non-deleting turns distinguish simulated lost and incomplete results, and a failure leaves the next interval") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    prepare(fixture, engine)
    val secret = "http://user:secret@example.invalid"
    (for {
      clock <- pace
      events <- Queue.unbounded[IO, String]
      runs <- Ref.of[IO, Int](0)
      owner = new Owner(inventory(fixture, engine, Placement.Store), capability(snapshot => runs.getAndUpdate(_ + 1).flatMap {
        case 0 => IO.raiseError(new IllegalStateException(secret))
        case 1 => IO.pure(simulated(snapshot, true, Nil))
        case 2 => IO.pure(simulated(snapshot, false, List(ChronicleTables.Raw.name)))
        case _ => IO(fail("unexpected fourth turn"))
      }))
      _ <- serving(Some(owner), clock.delay, events.offer).use { _ =>
        List("internal", Reason.GuardLost.code, Reason.Incomplete.code).traverse_ { code =>
          clock.atDelay.flatMap(_.complete(())) *> events.take.flatMap(line => IO {
            assert(line.contains(s"code=$code "))
            assert(!line.contains(secret))
          })
        } *> clock.atDelay *> runs.get.flatMap(n => IO(assertEquals(n, 3)))
      }
    } yield ()).unsafeRunSync()
  }}
}
