package chronicle.storage.mongodb

import cats.effect.{Deferred, ExitCode, IO, Resource}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace.{Heads, Pieces}
import chronicle.PiecesPreparationContract.{Owner, request, rows}
import chronicle.plugins.{StoreLaunch, StoreModules}
import com.mongodb.client.MongoClients
import com.mongodb.client.model.CreateCollectionOptions
import distage.*
import izumi.logstage.api.Log
import java.nio.file.Files
import java.time.Clock
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import org.bson.{BsonDocument, BsonInt32}
import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.CollectionBacklog
import ponygirls.runtime.StartFailure.unstage
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The scheduled maintenance pass of a MongoDB server, through the real launch graph (`StoreModules.production`, the owned
  * server, `Main.servedOwned`): the active server's pass, its end before the store is released, and the refusal of
  * `serve-standby`, which MongoDB does not offer (`MongoDarkDispatch`). Each turn is driven through the loop's own wait, which the
  * graph's [[EpochMaintenance.Schedule]] hands to the test: the test completes a turn's wait, and the next wait acknowledges
  * the whole pass before it. Nothing here waits for a time. A process of a case that only seeds the database is served
  * without a worker, its loop never turned.
  *
  * The steps are recorded around the store's own maintenance, which they delegate to; the store's release is recorded
  * around its own start. */
final class MongoScheduledRoleTest extends ServerSuite {
  import MongoSelectedFixture.{config, directory, disk, file, prepare, watch}

  private def load: String = Files.readString(java.nio.file.Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"scheduled role case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  private final case class Tick(delay: FiniteDuration, elapsed: Deferred[IO, Unit], cancelled: Deferred[IO, Unit])

  /** What one process of a case does: the waits its loop asks, the steps and releases it records, and what the case asks
    * of its steps (one that is refused once; one that holds the pass in flight until the roots are released). */
  private final class World {
    val events = new ConcurrentLinkedQueue[String]
    val sleeps: Queue[IO, Tick] = Queue.unbounded[IO, Tick].unsafeRunSync()
    val entered: Deferred[IO, Unit] = Deferred[IO, Unit].unsafeRunSync()
    val go: Deferred[IO, Unit] = Deferred[IO, Unit].unsafeRunSync()
    val refuse = new AtomicReference(Option.empty[String])
    @volatile var holding = Option.empty[String]
    @volatile var afterRoots: IO[Unit] = IO.unit
    def record(event: String): Unit = { events.add(event); () }
    def log: List[String] = events.iterator().asScala.toList
    def steps(events: List[String]): List[String] = events.collect { case event if event.startsWith("begin:") => event.stripPrefix("begin:") }
    /** What happened since the last call: the pass before the wait that acknowledged it. */
    def taken(): List[String] = { val all = log; events.clear(); all }
  }

  private def sleep(w: World)(delay: FiniteDuration): IO[Unit] = IO.uncancelable { poll =>
    for {
      elapsed <- Deferred[IO, Unit]
      cancelled <- Deferred[IO, Unit]
      _ <- w.sleeps.offer(Tick(delay, elapsed, cancelled))
      _ <- poll(elapsed.get).onCancel(cancelled.complete(()).void)
    } yield ()
  }

  private def recording(w: World, real: StorageMaintenance): StorageMaintenance = new StorageMaintenance {
    // A held step stays in flight until its fiber is cancelled: were it to go on with its work once the hold ends, it could
    // finish and let the next step begin before the release reaches the loop, and the case would fail on a correct product.
    private def step(name: String, run: IO[Unit]): IO[Unit] =
      (IO.uncancelable(_ => IO(w.record(s"begin:$name")) *> IO.defer(
        if (w.holding.contains(name)) w.entered.complete(()) *> w.go.get else IO.unit)) *>
        IO.defer(if (w.refuse.getAndUpdate(now => if (now.contains(name)) None else now).contains(name)) IO.raiseError[Unit](new RuntimeException("a refused step"))
          else if (w.holding.contains(name)) IO.never[Unit] else run))
        .guarantee(IO(w.record(s"end:$name")))
    def pruneCandidates: IO[Unit] = step("pruneCandidates", real.pruneCandidates)
    def deletePurged: IO[Unit] = step("deletePurged", real.deletePurged)
    def sweepUploads: IO[Unit] = step("sweepUploads", real.sweepUploads)
    def tune: IO[Unit] = step("tune", real.tune)
    def sweepStaged: IO[Unit] = step("sweepStaged", real.sweepStaged)
    def retire: IO[Unit] = step("retire", real.retire)
    def collectIndex: IO[Unit] = step("collectIndex", real.collectIndex)
  }

  /** The store's own launch, with its release recorded: the record is made after the store (and its directory) is released. */
  private def observed(w: World, real: StoreLaunch): StoreLaunch = new StoreLaunch(
    real.waited.map(read => read.map(observation => new StoreLaunch.Observation(observation.saved, resolution => {
      val open = observation.resolve(resolution)
      new StoreLaunch.Open((config, identity) => released(w, open.serving(config, identity)), open.strict)
    }))), real.admit)

  private def released(w: World, serving: StoreLaunch.Serving[?]): StoreLaunch.Serving[MongoSelectedStore] =
    new StoreLaunch.Serving[MongoSelectedStore](Resource.onFinalize[IO](IO(w.record("store released")))
      .flatMap(_ => serving.asInstanceOf[StoreLaunch.Serving[MongoSelectedStore]].start))

  /** The ports a case reads, held as the last resource of the graph: its release comes before the loop's. */
  private final class Seen(val selected: MongoSelectedStore, val archive: SessionArchive, val reads: SessionReads, val worker: WorkerArchive)

  private def graph(w: World): Module = StoreModules.production.overriddenBy(new ModuleDef {
    make[EpochMaintenance.Schedule].fromValue(EpochMaintenance.Schedule(EpochMaintenance.interval, sleep(w)))
    make[StorageMaintenance].from((selected: MongoSelectedStore) => recording(w, selected.storage.maintenance))
    make[StoreLaunch].from((settings: NativeStoreSettings) => observed(w, MongoSelectedStore.launch(settings)))
  }) ++ new ModuleDef {
    make[Seen].fromResource { (runtime: RuntimeServices, selected: MongoSelectedStore, archive: SessionArchive, reads: SessionReads, worker: WorkerArchive) =>
      Lifecycle.make(IO.pure(new Seen(selected, archive, reads, worker)))(_ => IO(w.record("roots released")) *> IO.defer(w.afterRoots))
    }
  }

  private def serve(w: World, path: String, workers: Boolean): Resource[IO, DarkStoreProcess.Running[Seen]] =
    DarkStoreProcess.serve[Seen](path, graph(w), workers, watch, _ => IO.unit)

  private def placed(onDisk: Boolean)(use: (MongoFixture, String, java.nio.file.Path) => Unit): Unit = MongoFixture { f => directory { dir =>
    val c = config()
    prepare(f, c)
    val root = if (onDisk) disk(dir, "data") else dir.resolve("data")
    use(f, file(dir.resolve("store.json"), f, c, Option.when(onDisk)(root)), root)
  }}

  /** Two published sources, one of them purged: what the pass has to sweep and to collect. */
  private def seed(seen: Seen): Unit = {
    def published(): UUID = {
      val a = seen.worker.archive
      val id = a.ingest(Owner, request(1, None, 0)).sessionId
      val claim = a.claim(a.knownProfiles, ClaimScope.Owner(Owner), 300).get
      assertEquals(claim.sessionId, id)
      assert(a.publishProblems(claim, rows(claim, 1, List(1.0, 0.0, 0.0))))
      id
    }
    published()
    MongoAccountHooks.purge(seen.selected.storage, published())
  }

  private def backlogs(seen: Seen): Map[PiecesCollection.Namespace, CollectionBacklog] = seen.selected.storage.searchUnits.get.collectionBacklogs

  /** The statements of the archive's collections and of the store's head that the server took between `start` and `stop`. */
  private final class Profiler(f: MongoFixture) extends AutoCloseable {
    private val client = MongoClients.create(f.db.server.uri)
    private val database = client.getDatabase(f.db.name)
    def start(): Unit = {
      database.getCollection("system.profile").drop()
      database.createCollection("system.profile", new CreateCollectionOptions().capped(true).sizeInBytes(64L * 1024 * 1024))
      database.runCommand(new BsonDocument("profile", new BsonInt32(2)))
      ()
    }
    def stop(): Vector[(String, String, Long)] = {
      database.runCommand(new BsonDocument("profile", new BsonInt32(0)))
      database.getCollection("system.profile", classOf[BsonDocument]).find().asScala.toVector.flatMap { kept =>
        val collection = kept.getString("ns").getValue.stripPrefix(f.db.name + ".")
        val operation = kept.getString("op").getValue match {
          case "command" => kept.getDocument("command").getFirstKey
          case other => other
        }
        Option.when(StatementLog.archiveCollection(collection) || collection == "ponygirls_store")((collection, operation, kept.get("millis").asNumber.longValue))
      }
    }
    def close(): Unit = client.close()
  }

  for (onDisk <- List(false, true)) {
    val label = if (onDisk) "directory" else "database"

    test(s"serve-standby over its $label is refused before any contact, and nothing of the pass is held") {
      timed(s"standby refused $label") { placed(onDisk) { (f, path, root) =>
        serve(new World, path, workers = false).use(running => IO.blocking(seed(running.root))).unsafeRunSync()
        val w = new World
        def listed: Option[List[String]] = Option.when(onDisk)(Using.resource(Files.list(root))(_.iterator.asScala.map(_.getFileName.toString).toList.sorted))
        val directory = listed
        val hooks = new MongoDarkDispatch.Hooks[Seen](_ => IO.unit, (_, _) => IO.raiseError(new IllegalStateException("a refused standby served")))
        var result: Either[Throwable, Option[ExitCode]] = Right(None)
        val statements = Using.resource(new StatementLog(f)) { log =>
          log.during { result = MongoDarkDispatch.run[Seen](List("serve-standby", path), DarkStoreProcess.read, graph(w), watch, _ => (), hooks).attempt.unsafeRunSync() }
        }
        result match {
          case Left(error) =>
            val (stage, _, cause) = unstage(error)
            assertEquals(stage, "serve-standby")
            assertEquals(cause.asInstanceOf[DomainError].code, "config")
          case Right(done) => fail(s"a standby was not refused: $done")
        }
        assertEquals(statements, Vector.empty[Statement])
        assertEquals(listed, directory)
        assertEquals(w.log, Nil)
        assertEquals(w.sleeps.tryTake.unsafeRunSync().isEmpty, true)
      }}
    }

    test(s"the active server over its $label runs the scheduled pass: a refused step ends that pass, the next pass runs every step") {
      timed(s"active $label") { placed(onDisk) { (f, path, root) =>
        serve(new World, path, workers = false).use(running => IO.blocking(seed(running.root))).unsafeRunSync()
        val w = new World
        w.refuse.set(Some("sweepUploads"))
        val profiler = new Profiler(f)
        try {
          val (first, silent, before, refused, remaining, accounted, drained, kept, last, third) = serve(w, path, workers = true).use { running =>
            val upkeep = running.root.selected.storage.upkeep.get
            for {
              first <- w.sleeps.take
              before <- IO.blocking(backlogs(running.root))
              silent <- IO(w.taken())
              _ <- first.elapsed.complete(())
              second <- w.sleeps.take
              refused <- IO(w.taken())
              remaining <- IO.blocking(backlogs(running.root))
              accounted <- IO(upkeep.last)
              _ <- IO.blocking(profiler.start())
              _ <- second.elapsed.complete(())
              third <- w.sleeps.take
              kept <- IO.blocking(profiler.stop())
              drained <- IO(w.taken())
              after <- IO.blocking(backlogs(running.root))
              last <- IO(upkeep.last)
            } yield (first, silent, before, refused, remaining, accounted, drained, kept, last -> after, third)
          }.unsafeRunSync()
          assertEquals(first.delay, EpochMaintenance.interval)
          assertEquals(silent, Nil)
          assert(before.values.forall(_.items > 0L), s"the active server has work to collect: $before")
          assertEquals(w.steps(refused).lastOption, Some("sweepUploads"))
          assert(!w.steps(refused).contains("collectIndex"), s"a pass ends at its first failing step: $refused")
          assertEquals(remaining, before)
          assertEquals(accounted, None)
          val steps = w.steps(drained)
          assertEquals(steps.lastOption, Some("collectIndex"))
          assertEquals(steps.distinct, steps)
          val (outcome, after) = last
          assert(after.values.forall(_.items == 0L), s"the next pass leaves nothing behind: $after")
          outcome match {
            case Some(MongoCollectionControl.Outcome.Ran(None, MongoCollectionControl.Collection.Turn(_, pieces, heads))) =>
              assertEquals((pieces.end, heads.end), (MongoCollectionControl.End.Idle, MongoCollectionControl.End.Idle))
              assert(pieces.advanced > 0 && heads.advanced > 0)
              assertEquals((pieces.queued, heads.queued), (Right(MongoCollectionControl.Queued(0L, None, None)), Right(MongoCollectionControl.Queued(0L, None, None))))
              val units = kept.count((collection, operation, _) => collection == "ponygirls_store" && operation == "findAndModify")
              println(s"scheduled MongoDB pass over its $label (2 sources published, 1 purged): ${steps.size} steps, collection steps pieces/heads ${pieces.steps}/${heads.steps}, " +
                s"${kept.size} statements, $units writing units, longest statement ${kept.map(_._3).max} ms, backlog ${before.values.map(_.items).mkString("/")} -> ${after.values.map(_.items).mkString("/")}")
            case other => fail(s"the scheduled pass left no typed account: $other")
          }
          assertEquals(third.cancelled.tryGet.unsafeRunSync(), Some(()))
          assertEquals(w.sleeps.tryTake.unsafeRunSync().isEmpty, true)
        } finally profiler.close()
      }}
    }
  }

  test("a process cancelled during a pass ends its loop before the store and its directory are released") {
    timed("cancelled during a pass") { placed(true) { (f, path, root) =>
      serve(new World, path, workers = false).use(running => IO.blocking(seed(running.root))).unsafeRunSync()
      val w = new World
      // The pass is held in flight, as a long statement holds it, until the graph's last resource has been released; from
      // then on only the cancellation of the loop ends it.
      w.holding = Some("retire")
      w.afterRoots = w.go.complete(()).void
      val upkeep = (for {
        started <- serve(w, path, workers = true).allocated
        (running, close) = started
        first <- w.sleeps.take
        _ <- first.elapsed.complete(())
        _ <- w.entered.get
        _ <- close
      } yield running.root.selected.storage.upkeep.get).unsafeRunSync()
      val events = w.log
      assert(events.indexOf("roots released") < events.indexOf("end:retire"), s"the process was released while the pass was in flight: $events")
      assertEquals(events.dropWhile(_ != "end:retire"), List("end:retire", "store released"))
      assertEquals(upkeep.last, None)
    }}
  }

  test("a bounded turn that leaves work behind says so, and its queues are those of an independent read") {
    timed("bounded turn") { placed(false) { (f, path, root) =>
      val quiet = logstage.IzLogger(Log.Level.Warn, Nil)
      serve(new World, path, workers = false).use { running => IO.blocking {
        seed(running.root)
        seed(running.root)
      } *> {
        val seen = running.root
        val upkeep = seen.selected.storage.upkeep.get
        for {
          bounded <- upkeep.pass(1, quiet, Clock.systemUTC())
          read <- IO.blocking(backlogs(seen))
          _ <- IO(bounded match {
            case MongoCollectionControl.Outcome.Ran(None, MongoCollectionControl.Collection.Turn(_, pieces, heads)) =>
              assertEquals((pieces.end, heads.end), (MongoCollectionControl.End.Behind, MongoCollectionControl.End.Behind))
              assertEquals(pieces.queued, Right(MongoCollectionControl.Queued.of(read(Pieces))))
              assertEquals(heads.queued, Right(MongoCollectionControl.Queued.of(read(Heads))))
              assertEquals(bounded.state, MongoCollectionControl.State.Behind)
              println(s"bounded MongoDB turn of 1 step a namespace: pieces steps=${pieces.steps} advanced=${pieces.advanced} left=${pieces.queued.map(_.items)}, heads steps=${heads.steps} advanced=${heads.advanced} left=${heads.queued.map(_.items)}, state=${bounded.state.code}")
            case other => fail(s"the bounded turn left no typed account of its work: $other")
          })
          whole <- upkeep.pass(PiecesCollection.stepsPerNamespace, quiet, Clock.systemUTC())
          _ <- IO(assertEquals(whole.state, MongoCollectionControl.State.Idle))
        } yield ()
      }}.unsafeRunSync()
    }}
  }
}
