package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace.{Heads, Pieces}
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.plugins.StoreLaunch.Command
import chronicle.storage.files.ByteFailure
import chronicle.storage.mongodb.MongoCollectionControl as Control
import distage.{Module, ModuleDef}
import java.lang.management.ManagementFactory
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import org.bson.BsonDocument
import ponygirls.mongodb.{MongoFailure, ServerSuite, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.MongoRetrieval
import ponygirls.runtime.StartFailure
import ponygirls.runtime.StartFailure.unstage
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

/** The dispatch of the selected process to the stopped collection control: its admission, its strict entrance and the
  * order in which the control holds what it was given. Every authority here is a FIXTURE of this suite: it proves
  * nothing about a real deployment, and a refusal it gives while a service, a standby, a transfer or another offline writer
  * "holds" the target is a simulation of what a supported provider would answer. Every plant is made through the typed
  * index operations of a reopened handle and every judgement is a fresh read of both queues, the rows and a survivor. */
final class MongoSelectedCollectionTest extends munit.FunSuite {
  import MongoSelectedFixture.{config, directory, disk, file, prepare, serve}

  private val collect = Command(Control.CommandName, List.empty)
  private val withArguments = Command(Control.CommandName, List("now"))
  private val source = "detached"
  private val survivor = "survivor"
  private val owner = "a"
  private val authority = ManifestAuthority("collection-dispatch-fixture", None)
  private val idle = CollectionBacklog(0L, None, None)
  private val piecesStep = MongoPiecesCollection.stepName(Pieces)
  private val private0700 = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private val silent: String => Unit = _ => fail("reported")

  private def timed[A](name: String)(run: => A): A = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try run finally
      println(f"MongoDB selected collection $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  /** What a callback saw, read back in order. */
  private final class Seen[A] {
    private val kept = new ConcurrentLinkedQueue[A]
    def add(value: A): Unit = { kept.add(value); () }
    def all: Vector[A] = kept.iterator().asScala.toVector
  }

  /** The fixture's exclusive authority over one target: a second participant that asks while it is held is refused `Busy`,
    * as a supported provider would refuse. Nothing about a real service, standby, transfer or writer is proved. */
  private final class Fixture(val covers: Control.Target) extends Control.Offline {
    private val taken = new AtomicBoolean(false)
    /** A simulated holder (a service, a standby, a transfer, another offline writer) that the fixture is told about. */
    @volatile var standing = Option.empty[String]
    /** The call of `proof` (1 before the pass, 2 after it) that fails, in every acquisition. */
    @volatile var loses = Int.MaxValue
    val asked = new AtomicInteger
    val acquired = new AtomicInteger
    val released = new AtomicInteger
    /** Called as the authority is given back, before it can be taken again. */
    @volatile var atGive: () => Unit = () => ()
    def take(): Unit = {
      if (standing.nonEmpty || !taken.compareAndSet(false, true)) throw Control.Refused(Control.Reason.Busy)
      acquired.incrementAndGet()
      ()
    }
    def give(): Unit = { atGive(); released.incrementAndGet(); taken.set(false) }
    /** What a second participant of the fixture sees right now; it gives back at once what it took. */
    def another(): Either[Throwable, Unit] = Try { take(); give() }.toEither
    def exclusive(wanted: Control.Target): Resource[IO, Control.Stopped] = {
      asked.incrementAndGet()
      Resource.make(IO(take()))(_ => IO(give())).map { _ =>
        val proofs = new AtomicInteger
        new Control.Stopped {
          def target: Control.Target = covers
          def proof: IO[Unit] = IO { if (proofs.incrementAndGet() >= loses) throw new IllegalStateException("authority lost") }
        }
      }
    }
  }

  /** What a reopen did: how many handles it opened and closed. */
  private final class Counted(inner: Resource[IO, MongoSearchReady]) {
    val opened = new AtomicInteger
    val closed = new AtomicInteger
    def held: Int = opened.get - closed.get
    /** Called once the reopened handle has closed. */
    @volatile var atClose: () => Unit = () => ()
    val resource: Resource[IO, MongoSearchReady] =
      Resource.make(IO { opened.incrementAndGet(); () })(_ => IO { closed.incrementAndGet(); atClose() }).flatMap(_ => inner)
  }

  private final class FailAt(error: Throwable) extends UnitSeam {
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => {
      val answer = work(unit)
      if (name == piecesStep && unit.wrote) throw error
      answer
    }
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
  }

  /** One installed archive, on a real private directory when `root` is given. */
  private final class Site(val f: MongoFixture, val config: Config, val placement: NativeStoreSettings.Placement, val root: Option[Path],
      val path: String, val dir: Path) {
    val selected = NativeStoreSettings.Mongo(f.db.endpoint, 30.seconds, placement)
    val bytes = placement match {
      case NativeStoreSettings.Placement.InStore => MongoSearchReady.Placement.Native
      case NativeStoreSettings.Placement.OnDisk(at) => MongoSearchReady.Placement.Disk(at)
    }
    val settings = MongoSearchReady.Settings(f.db.endpoint, config.copy(nativeStore = Some(selected)), ServerSuite.Limits, Limits.production, bytes)
    val target: Control.Target = Control.Target.of(settings)
    def resolution: MongoSearchStartup.Resolved = {
      val saved = MongoSearchReady.saved(settings.endpoint, settings.runtime).unsafeRunSync()
      saved.resolve(EmbeddingResolution.declared(config, saved.adoption))
    }
    def reopen: Resource[IO, MongoSearchReady] = MongoSearchReady.reopen(settings, resolution)
    def served[A](work: MongoStorage => A): A = reopen.use(handle => IO.blocking(work(handle.storage))).unsafeRunSync()
    /** A strict reopen over a unit seam, as a deployment's process opens it (in-store placement only). */
    def seamed(seam: UnitSeam): Resource[IO, MongoSearchReady] = {
      val chosen = resolution
      Resource.make(IO.blocking {
        val startup = MongoSearchStartup.on(f.store(), settings.endpoint, config, Limits.production, seam, MongoFilePlacement.Native)
        MongoSearchReady.delivered(startup, chosen, startup.reopen(chosen))
      })(ready => IO.blocking(ready.startup.close()))
    }
  }

  /** The archive installed through the selected process itself, as a deployment installs it. */
  private def installed[A](f: MongoFixture, dir: Path, files: Boolean)(run: Site => A): A = {
    val c = config()
    prepare(f, c)
    val root = Option.when(files)(disk(dir, "data"))
    val path = file(dir.resolve("store.json"), f, c, root)
    serve(path).use(_ => IO.unit).unsafeRunSync()
    val placement = root.fold[NativeStoreSettings.Placement](NativeStoreSettings.Placement.InStore)(NativeStoreSettings.Placement.OnDisk(_))
    run(new Site(f, c, placement, root, path, dir))
  }

  private def on(name: String, files: Boolean)(run: Site => Unit): Unit =
    timed(name) { MongoFixture { f => directory { dir => installed(f, dir, files)(run) } } }

  private def failure(run: IO[?]): Throwable = run.attempt.unsafeRunSync() match {
    case Left(error) => error
    case Right(value) => fail(s"expected a failure, got $value")
  }
  private def reasonOf(error: Throwable): Option[Control.Reason] = error match {
    case Control.Refused(reason, _) => Some(reason)
    case _ => None
  }
  private def busy(seen: Either[Throwable, Unit]): Option[Control.Reason] = seen.left.toOption.flatMap(reasonOf)
  private def codeOf(error: Throwable): Option[String] = error match {
    case refused: DomainError => Some(refused.code)
    case _ => None
  }
  private def code(error: Throwable): String = StartFailure.classify(error, Control.known).code

  private def graph(offline: Option[Control.Offline]): Module = StoreModules.production.overriddenBy(new ModuleDef {
    make[StoreLaunch].from { (selected: NativeStoreSettings) =>
      offline.fold(MongoSelectedStore.launch(selected))(MongoSelectedStore.launchCollecting(selected, _))
    }
  })

  /** The strict command through the whole selected process: configuration, admission, identity and the strict action. */
  private def run(path: String, offline: Option[Control.Offline], operation: Command, told: String => Unit): IO[Boolean] =
    DarkStoreProcess.command(path, graph(offline), operation, MongoSelectedFixture.watch, told)

  private def command(site: Site, offline: Control.Offline, told: String => Unit, open: Option[Resource[IO, MongoSearchReady]] = None): IO[Boolean] =
    Control.commandOver(site.settings, open.getOrElse(site.reopen), collect, Some(offline), told).use(identity)

  private type Lives = (Incarnation, Incarnation)
  private def lives(port: MongoSearchUnits, id: String): Lives =
    port.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
      (pieces.createIncarnation(id, Incarnation.Initial)(true), heads.createIncarnation(id, Incarnation.Initial)(true))
    }

  private def detach(port: MongoSearchUnits, id: String, current: Lives): Instant =
    port.writeJoined(MongoSearchUnits.Switches.Pair) { (native, _, pieces, heads) =>
      pieces.purgeManifest(id, current._1)
      heads.purgeManifest(id, current._2)
      native.now
    }

  private def chunks(prefix: String, count: Int): Vector[InputChunk] = Vector.tabulate(count) { i =>
    InputChunk(s"$prefix-$i", s"Synthetic dispatch fixture $i", ChunkProvenance("text", None, None, None))
  }

  private type Pins = (ManifestHead, ManifestHead)
  private def publish(port: MongoSearchUnits, id: String, current: Lives, version: String, content: Vector[InputChunk]): Pins = {
    val profile = port.publicationProfile
    val vector = List.tabulate(profile.space.dimensions)(i => if (i == 0) 1d else 0d)
    def stage(u: RetrievalUnit, life: Incarnation, mode: ManifestMode, component: Option[List[Double]]): StageToken = {
      val owners = Set(owner)
      val metadata = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)
      val desc = u.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install(version, None, owners), version, metadata, 0))
      val progress = content.foldLeft(StageProgress.Empty)((held, c) => StageProgress.append(held, c, component))
      val token = u.beginStage(StageSpec(id, life, version, None, authority, LexicalRule.id, mode, content.size, desc,
        owners, Some(owner), None, progress.digest, None))(Some(authority))
      val part = StagePart.Chunks(0, content, Vector.fill(content.size)(component))
      assertEquals(u.stagePart(token, part)(Some(authority)), progress)
      StageSeals.finish(u, token, progress)(Some(authority))
      token
    }
    val (left, right) = port.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
      stage(pieces, current._1, ManifestMode.Vectors(profile, ManifestVectorForm.Float32), Some(vector)) ->
        stage(heads, current._2, ManifestMode.WordsOnly, None)
    }
    port.writeJoined(MongoSearchUnits.Switches.Pair) { (_, _, pieces, heads) =>
      pieces.installStage(left)(Some(authority))
      heads.installStage(right)(Some(authority))
      pieces.manifestHead(id).get -> heads.manifestHead(id).get
    }
  }

  private final case class Plant(at: Instant, live: Pins)

  /** A purged source beside a live survivor. */
  private def plant(storage: MongoStorage): Plant = {
    val port = storage.searchUnits.get
    val live = publish(port, survivor, lives(port, survivor), "untouched", chunks("unrelated", 1))
    val doomed = lives(port, source)
    publish(port, source, doomed, "doomed", chunks("doomed", 2))
    Plant(detach(port, source, doomed), live)
  }

  /** What a store of its own reads, whole: both queues' checkpoints and backlogs, every physical row of the index and the
    * survivor's pieces. */
  private final case class Image(cursors: (Long, Long), backlogs: Map[PiecesCollection.Namespace, CollectionBacklog],
      staged: Set[BsonDocument], held: Vector[Vector[ManifestPiece]])

  private def image(site: Site, planted: Option[Plant]): Image = Using.resource(site.f.store()) { store =>
    val port = MongoStorage.withSearchUnits(store, site.config, IndexProfileCatalog.current(site.config), Limits.production, UnitSeam.none,
      MongoSearchUnits.Hooks.none, MongoFilePlacement.Native).searchUnits.get
    Image(port.readForFill((_, _, p, h) => p.collectionCheckpoint -> h.collectionCheckpoint), port.collectionBacklogs,
      site.f.db.rows(MongoRetrieval.Staged).toSet, planted.fold(Vector.empty[Vector[ManifestPiece]]) { found =>
        port.readForFill { (_, _, p, h) =>
          Vector(p.manifestPieces(survivor, found.live._1.pin, 0, 1), h.manifestPieces(survivor, found.live._2.pin, 0, 1))
        }
      })
  }

  private def chunksOf(rows: Set[BsonDocument], prefix: String): Set[BsonDocument] =
    rows.filter(row => row.containsKey("chunk") && row.getString("chunk").getValue.startsWith(prefix))

  private def bytesOf(root: Path): Vector[(Path, Long)] = Using.resource(Files.walk(root)) {
    _.iterator().asScala.map(p => root.relativize(p) -> (if (Files.isRegularFile(p)) Files.size(p) else -1L)).toVector.sortBy(_._1.toString)
  }

  /** The root moved away and an empty one made at its path: another inode, never to be attached. */
  private def replaced(root: Path)(check: => Unit): Unit = {
    val original = Files.move(root, root.resolveSibling("original"))
    Files.createDirectory(root, private0700)
    try check finally {
      Files.delete(root)
      Files.move(original, root)
    }
  }

  test("the report of the strict command is made while its fixture authority is held: a second participant is refused at that point") {
    on("report order", files = false) { site =>
      val fixture = new Fixture(site.target)
      val during = new Seen[Either[Throwable, Unit]]
      val answer = Control.command(site.settings, site.resolution, collect, Some(fixture), _ => during.add(fixture.another())).use(identity).unsafeRunSync()
      assert(answer)
      assertEquals(during.all.map(busy), Vector(Some(Control.Reason.Busy)))
      assertEquals((fixture.acquired.get, fixture.released.get), (1, 1))
    }
  }

  test("the launch entrance without authority refuses collect-store typed at admission, before readiness") {
    timed("old entrance") { MongoFixture { f =>
      val selected = NativeStoreSettings.Mongo(f.db.endpoint, 30.seconds, NativeStoreSettings.Placement.InStore)
      val refused = MongoSelectedStore.launch(selected).admit(collect).attempt.unsafeRunSync()
      assertEquals(refused.left.toOption.flatMap(reasonOf), Some(Control.Reason.Unavailable))
    }}
  }

  test("malformed arguments, then valid ones without a provider, are refused typed before any statement or probe; a strict call that bypasses admission is guarded the same; search verbs are kept") {
    on("admission", files = false) { site =>
      val fixture = new Fixture(site.target)
      val untouched = image(site, None)
      def staged(offline: Option[Control.Offline], operation: Command): (String, Option[Control.Reason]) = {
        val (stage, _, error) = unstage(failure(run(site.path, offline, operation, silent)))
        (stage, reasonOf(error))
      }
      Using.resource(new StatementLog(site.f)) { log =>
        val statements = log.during {
          for (offline <- List(Some(fixture), None))
            assertEquals(staged(offline, withArguments), (Control.CommandName, Some(Control.Reason.Arguments)))
          assertEquals(staged(None, collect), (Control.CommandName, Some(Control.Reason.Unavailable)))
        }
        assertEquals(statements, Vector.empty[Statement])
      }
      assertEquals((fixture.asked.get, fixture.acquired.get), (0, 0))

      // The strict action itself, reached without admission: the guard is the control's own.
      def opened(launch: StoreLaunch): StoreLaunch.Open = {
        val seen = launch.waited.use(identity).unsafeRunSync()
        seen.resolve(EmbeddingResolution.declared(site.config, seen.saved))
      }
      val unguarded = opened(MongoSelectedStore.launch(site.selected))
      val guarded = opened(MongoSelectedStore.launchCollecting(site.selected, fixture))
      def strict(open: StoreLaunch.Open, at: Config, operation: Command): Option[Control.Reason] =
        reasonOf(failure(open.strict(at, operation, silent).use(_ => IO.unit)))
      val nowhere = site.settings.config.copy(nativeStore = None)
      Using.resource(new StatementLog(site.f)) { log =>
        val statements = log.during {
          assertEquals(strict(unguarded, site.settings.config, collect), Some(Control.Reason.Unavailable))
          assertEquals(strict(guarded, site.settings.config, withArguments), Some(Control.Reason.Arguments))
          assertEquals(strict(guarded, nowhere, collect), Some(Control.Reason.WrongStore))
        }
        assertEquals(statements, Vector.empty[Statement])
      }
      assertEquals((fixture.asked.get, fixture.acquired.get), (0, 0))

      // The search verbs are judged as before, on either entrance, and never ask for the authority.
      for (launch <- List(MongoSelectedStore.launch(site.selected), MongoSelectedStore.launchCollecting(site.selected, fixture))) {
        def admitted(operation: Command): Either[Throwable, Unit] = launch.admit(operation).attempt.unsafeRunSync()
        for (good <- List(Command("search-verify", Nil), Command("search-verify", List("pieces")), Command("search-verify-held", Nil), Command("search-fill", Nil)))
          assert(admitted(good).isRight, good.toString)
        assertEquals(admitted(Command("search-verify", List("x"))).left.toOption.flatMap(codeOf), Some("invalid"))
        assertEquals(admitted(Command("search-fill", List("x"))).left.toOption.flatMap(codeOf), Some("config"))
        assert(admitted(Command("compact-everything", Nil)).left.toOption.exists(_.isInstanceOf[NotBuilt]))
      }
      val verify = Command("search-verify", List("pieces"))
      val verified = run(site.path, None, verify, _ => ()).unsafeRunSync()
      assertEquals(run(site.path, Some(fixture), verify, _ => ()).unsafeRunSync(), verified)
      assertEquals((fixture.asked.get, fixture.acquired.get), (0, 0))
      assertEquals(image(site, None), untouched)
    }
  }

  private def collectsThroughTheGraph(site: Site): Unit = {
    val planted = site.served(plant)
    val fixture = new Fixture(site.target)
    val start = image(site, Some(planted))
    assert(start.backlogs.values.forall(_.items > 0L))
    assert(start.held.forall(_.nonEmpty))
    val stored = site.root.map(bytesOf)
    val during = new Seen[Either[Throwable, Unit]]
    val lines = new Seen[String]
    val answer = run(site.path, Some(fixture), collect, line => { lines.add(line); during.add(fixture.another()) }).unsafeRunSync()
    val done = image(site, Some(planted))
    assert(answer)
    assertEquals(during.all.map(busy), Vector(Some(Control.Reason.Busy)))
    assertEquals(lines.all.size, 1)
    assert(lines.all.head.contains(s"state=${Control.State.Idle.code}"), lines.all.toString)
    assert(done.cursors._1 > start.cursors._1 && done.cursors._2 > start.cursors._2)
    assertEquals(done.backlogs, Map(Pieces -> idle, Heads -> idle))
    assertEquals(chunksOf(done.staged, "doomed-"), Set.empty[BsonDocument])
    assertEquals(chunksOf(done.staged, "unrelated-"), chunksOf(start.staged, "unrelated-"))
    assertEquals(done.held, start.held)
    assertEquals(site.root.map(bytesOf), stored)
    assertEquals((fixture.acquired.get, fixture.released.get), (1, 1))
    assertEquals(fixture.another(), Right(()))
    // Again over the emptied archive: idle, answered true, nothing written.
    assert(run(site.path, Some(fixture), collect, _ => ()).unsafeRunSync())
    assertEquals(image(site, Some(planted)), done)
    assertEquals((fixture.acquired.get, fixture.released.get), (3, 3))
  }

  test("through the selected graph, under a fixture authority, an installed Store collects its backlog, keeps the survivor, answers true and reports while the authority is held") {
    on("graph on the Store", files = false)(collectsThroughTheGraph)
  }

  test("through the selected graph, under a fixture authority, ordinary Files on a real private directory collect the same way and leave the directory as it was") {
    on("graph on Files", files = true)(collectsThroughTheGraph)
  }

  test("the reopened handle and the authority are both held while the operator receives the result, and released in order after a report, a throwing reporter and a cancellation") {
    on("authority order", files = false) { site =>
      val boom = new IllegalStateException("fixture reporter")
      // What each release saw of the other: the handle closes while the authority is still held, the authority is given after.
      val closing = "the authority was still held when the handle closed"
      val giving = "the handle was still open when the authority was given"
      def observing(fixture: Fixture, counted: Counted): Seen[(String, Boolean)] = {
        val order = new Seen[(String, Boolean)]
        counted.atClose = () => order.add((closing, busy(fixture.another()).nonEmpty))
        fixture.atGive = () => order.add((giving, counted.held != 0))
        order
      }
      def released(fixture: Fixture, counted: Counted, order: Seen[(String, Boolean)]): Unit = {
        assertEquals(order.all, Vector((closing, true), (giving, false)))
        assertEquals(counted.held, 0)
        assertEquals(fixture.another(), Right(()))
        assertEquals(fixture.released.get, fixture.acquired.get)
      }

      // After a report: observed from inside the callback.
      val first = new Fixture(site.target)
      val one = new Counted(site.reopen)
      val orderOne = observing(first, one)
      val seen = new Seen[(Int, Option[Control.Reason])]
      assert(command(site, first, _ => seen.add((one.held, busy(first.another()))), Some(one.resource)).unsafeRunSync())
      assertEquals(seen.all, Vector((1, Some(Control.Reason.Busy))))
      assertEquals((one.opened.get, one.closed.get, first.acquired.get), (1, 1, 1))
      released(first, one, orderOne)

      // After a throwing reporter: its own failure arrives, and nothing is stranded.
      val second = new Fixture(site.target)
      val two = new Counted(site.reopen)
      val orderTwo = observing(second, two)
      val inside = new Seen[(Int, Option[Control.Reason])]
      val raised = failure(command(site, second, _ => { inside.add((two.held, busy(second.another()))); throw boom }, Some(two.resource)))
      assert(raised eq boom, raised.toString)
      assertEquals(inside.all, Vector((1, Some(Control.Reason.Busy))))
      released(second, two, orderTwo)

      // After a cancellation while the report is held open: still held until the report returns, then released.
      val third = new Fixture(site.target)
      val three = new Counted(site.reopen)
      val orderThree = observing(third, three)
      val entered = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      val within = new Seen[(Int, Option[Control.Reason])]
      val told: String => Unit = _ => {
        within.add((three.held, busy(third.another())))
        entered.countDown()
        release.await() // held open until the case lets it go, or its guarantee does
      }
      val ended = (for {
        fiber <- command(site, third, told, Some(three.resource)).start
        // Two outcomes: the report is reached, or the command ends first, and then its own outcome fails the case.
        reached <- IO.race(IO.interruptible(entered.await()), fiber.join)
        _ <- reached match {
          case Left(_) => IO.unit
          case Right(outcome) => IO(fail(s"the command ended before its report: $outcome"))
        }
        cancelling <- fiber.cancel.start
        _ <- IO.blocking {
          assertEquals(three.held, 1)
          assertEquals(busy(third.another()), Some(Control.Reason.Busy))
        }
        _ <- IO(release.countDown())
        _ <- cancelling.join
        ended <- fiber.join
      } yield ended).guarantee(IO(release.countDown())).unsafeRunSync()
      assert(ended.isCanceled, ended.toString)
      assertEquals(within.all, Vector((1, Some(Control.Reason.Busy))))
      released(third, three, orderThree)
    }
  }

  test("a proof lost before the pass reports nothing and changes nothing; one lost after a committed step reports while held and is neither success nor rollback") {
    on("lost proof", files = false) { site =>
      val planted = site.served(plant)
      val fixture = new Fixture(site.target)
      val counted = new Counted(site.reopen)
      val start = image(site, Some(planted))
      assert(start.backlogs.values.forall(_.items > 0L))

      fixture.loses = 1
      val early = failure(command(site, fixture, silent, Some(counted.resource)))
      assertEquals(reasonOf(early), Some(Control.Reason.AuthorityLost))
      assertEquals(code(early), "collection-guard-lost")
      assertEquals(image(site, Some(planted)), start)
      assertEquals((counted.held, fixture.released.get), (0, fixture.acquired.get))

      fixture.loses = 2
      val during = new Seen[Either[Throwable, Unit]]
      val late = failure(command(site, fixture, _ => during.add(fixture.another()), Some(counted.resource)))
      assertEquals(reasonOf(late), Some(Control.Reason.AuthorityLost))
      assertEquals(during.all.map(busy), Vector(Some(Control.Reason.Busy)))
      val landed = image(site, Some(planted))
      assert(landed.cursors._1 > start.cursors._1 && landed.cursors._2 > start.cursors._2, "the steps before the lost proof are committed")
      assertEquals(landed.held, start.held)
      assertEquals((counted.held, fixture.released.get), (0, fixture.acquired.get))
    }
  }

  test("a service, a standby, a transfer or another offline writer that the fixture simulates, a foreign authority and a failed acquisition are refused typed before the reopen, with no statement and no queue advanced") {
    on("refusals", files = false) { site =>
      val planted = site.served(plant)
      val start = image(site, Some(planted))
      val counted = new Counted(site.reopen)
      val fixture = new Fixture(site.target)
      Using.resource(new StatementLog(site.f)) { log =>
        val statements = log.during {
          for (holder <- List("active service", "writable standby", "transfer", "offline writer")) {
            fixture.standing = Some(holder)
            val error = failure(command(site, fixture, silent, Some(counted.resource)))
            assertEquals((reasonOf(error), code(error)), (Some(Control.Reason.Busy), "collection-busy"))
          }
          fixture.standing = None
          val foreign = List(
            site.target.copy(endpoint = site.target.endpoint.copy(database = "another-database")),
            site.target.copy(placement = MongoSearchReady.Placement.Disk(site.dir.resolve("elsewhere"))))
          for (covers <- foreign) {
            val other = new Fixture(covers)
            val error = failure(command(site, other, silent, Some(counted.resource)))
            assertEquals((reasonOf(error), code(error)), (Some(Control.Reason.Target), "collection-target"))
            assertEquals(other.released.get, other.acquired.get)
          }
          val broken = new Control.Offline {
            def exclusive(wanted: Control.Target): Resource[IO, Control.Stopped] = Resource.eval(IO.raiseError(new IllegalStateException("fixture")))
          }
          val error = failure(command(site, broken, silent, Some(counted.resource)))
          assertEquals((reasonOf(error), code(error)), (Some(Control.Reason.AuthorityUnavailable), "collection-authority-unavailable"))
        }
        assertEquals(statements, Vector.empty[Statement])
      }
      assertEquals((counted.opened.get, fixture.acquired.get), (0, 0))
      assertEquals(image(site, Some(planted)), start)

      // The directory selection of a Store archive is refused by the reopen itself, typed, and releases the authority.
      val elsewhere = MongoSearchReady.Placement.Disk(disk(site.dir, "unbound"))
      val wrong = site.settings.copy(placement = elsewhere)
      val held = new Fixture(Control.Target.of(wrong))
      val refused = failure(Control.commandOver(wrong, MongoSearchReady.reopen(wrong, site.resolution), collect, Some(held), silent).use(identity))
      assertEquals(codeOf(refused), Some("file-placement"))
      assertEquals((held.acquired.get, held.released.get), (1, 1))
      assertEquals(image(site, Some(planted)), start)
    }
  }

  test("a refused privilege at the strict entry is a typed failure, never an empty pass: the survivor and the failed queue are unchanged and the report is made while the authority is held") {
    on("privilege at the strict entry", files = false) { site =>
      val planted = site.served(plant)
      val fixture = new Fixture(site.target)
      val start = image(site, Some(planted))
      val lines = new Seen[String]
      val during = new Seen[Either[Throwable, Unit]]
      val seam = new FailAt(MongoFailure(MongoFailure.Kind.Fault, Some(13), None))
      val error = failure(command(site, fixture, line => { lines.add(line); during.add(fixture.another()) }, Some(site.seamed(seam))))
      assertEquals(code(error), "collection-not-permitted")
      assertEquals(error match { case Control.Failure(found, _) => Some(found.cause); case _ => None }, Some(Control.Cause.MissingPrivilege))
      assertEquals((lines.all.size, during.all.map(busy)), (1, Vector(Some(Control.Reason.Busy))))
      val after = image(site, Some(planted))
      assertEquals(after.cursors._1, start.cursors._1)
      assertEquals(after.backlogs, Map(Pieces -> start.backlogs(Pieces), Heads -> idle))
      assertEquals(after.held, start.held)
      assertEquals(chunksOf(after.staged, "unrelated-"), chunksOf(start.staged, "unrelated-"))
      assertEquals((fixture.acquired.get, fixture.released.get), (1, 1))
    }
  }

  test("a Files archive refuses an authority for another placement or directory, a replaced root and a Store selection, each typed, with no queue advanced, nothing repaired and the directory untouched") {
    on("files refusals", files = true) { site =>
      val root = site.root.get
      val planted = site.served(plant)
      val start = image(site, Some(planted))
      val stored = bytesOf(root)
      assert(start.backlogs.values.forall(_.items > 0L))

      val foreign = List(site.target.copy(placement = MongoSearchReady.Placement.Native),
        site.target.copy(placement = MongoSearchReady.Placement.Disk(site.dir.resolve("elsewhere"))),
        site.target.copy(endpoint = site.target.endpoint.copy(database = "another-database")))
      for (covers <- foreign) {
        val other = new Fixture(covers)
        val counted = new Counted(site.reopen)
        assertEquals(reasonOf(failure(command(site, other, silent, Some(counted.resource)))), Some(Control.Reason.Target))
        assertEquals((counted.opened.get, other.released.get), (0, other.acquired.get))
        assertEquals(image(site, Some(planted)), start)
      }

      replaced(root) {
        val empty = bytesOf(root)
        val fixture = new Fixture(site.target)
        val error = failure(command(site, fixture, silent))
        assert(error.isInstanceOf[ByteFailure.Binding], error.toString)
        assertEquals((fixture.acquired.get, fixture.released.get), (1, 1))
        assertEquals(image(site, Some(planted)), start)
        assertEquals(bytesOf(root), empty)
      }
      assertEquals(bytesOf(root), stored)

      val store = site.settings.copy(placement = MongoSearchReady.Placement.Native)
      val held = new Fixture(Control.Target.of(store))
      val refused = failure(Control.commandOver(store, MongoSearchReady.reopen(store, site.resolution), collect, Some(held), silent).use(identity))
      assertEquals(codeOf(refused), Some("file-placement"))
      assertEquals((held.acquired.get, held.released.get), (1, 1))
      assertEquals(image(site, Some(planted)), start)
      assertEquals(bytesOf(root), stored)
    }
  }

  test("an archive that was never installed is refused by the strict reopen, typed, before anything is collected, and the authority is released") {
    timed("uninstalled") { MongoFixture { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val path = file(dir.resolve("bare.json"), f, c, None)
      val site = new Site(f, c, NativeStoreSettings.Placement.InStore, None, path, dir)
      val fixture = new Fixture(site.target)
      def rows = f.collections.iterator.filterNot(_ == "system.profile").map(name => name -> f.db.rows(name).toSet).toMap
      val bare = rows
      val (stage, _, error) = unstage(failure(run(path, Some(fixture), collect, silent)))
      assertEquals((stage, codeOf(error)), (Control.CommandName, Some("migration-required")))
      assertEquals((fixture.acquired.get, fixture.released.get), (1, 1))
      assertEquals(rows, bare)
    }}}
  }
}
