package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCollection.Namespace
import chronicle.PiecesCollection.Namespace.{Heads, Pieces}
import chronicle.plugins.StoreLaunch.Command
import chronicle.storage.mongodb.MongoCollectionControl as Control
import com.mongodb.client.MongoClients
import izumi.logstage.api.Log
import izumi.logstage.api.logger.LogSink
import java.lang.management.ManagementFactory
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong, AtomicReference}
import org.bson.{BsonDocument, BsonInt32, BsonString}
import ponygirls.mongodb.{MongoFailure, ServerSuite, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.mongodb.MongoRetrieval
import ponygirls.runtime.StartFailure
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The control over the retained collection lane: its typed account of a pass and its strict one-shot under a provider of
  * stopped-store authority. Every plant is made through the typed index operations of a joined handle and read back through
  * a store of its own before a pass is judged; every judgement is a fresh read of both queues, of the physical rows and of
  * a survivor. The authority provider here is a fixture of this suite: it proves nothing about a real deployment. The
  * privilege cases inject the server's answer at the unit's boundary (the owned server runs without authentication, so none
  * is a live restricted-role observation); the one real server refusal is a validator the case plants on the index
  * collection. */
final class MongoCollectionControlTest extends munit.FunSuite {
  private val source = "detached"
  private val carried = "carried"
  private val survivor = "survivor"
  private val owner = "a"
  private val authority = ManifestAuthority("collection-control-fixture", None)
  private val quiet = logstage.IzLogger(Log.Level.Info, Nil)
  private val everything = PiecesCollection.stepsPerNamespace
  private val idle = CollectionBacklog(0L, None, None)
  private val piecesStep = MongoPiecesCollection.stepName(Pieces)

  private def timed[A](name: String)(run: => A): A = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try run finally
      println(f"MongoDB collection control $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  private final class AroundStep extends UnitSeam {
    @volatile var before: (String, WriteUnit) => Unit = (_, _) => ()
    @volatile var beforeCommit: (String, WriteUnit) => Unit = (_, _) => ()
    @volatile var afterCommit: String => Unit = _ => ()
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = unit => {
      before(name, unit)
      val answer = work(unit)
      beforeCommit(name, unit)
      answer
    }
    def left(name: String): Unit = afterCommit(name)
    def part(part: StagedPart): Unit = ()
  }

  /** One owned database, laid out and installed once, which a case plants and collects. */
  private final class Site(val f: MongoFixture) {
    val selected = NativeStoreSettings.Mongo(f.db.endpoint, 30.seconds, NativeStoreSettings.Placement.InStore)
    val config: Config = Fixtures.config().copy(nativeStore = Some(selected))
    val settings = MongoSearchReady.Settings(f.db.endpoint, config, ServerSuite.Limits, Limits.production, MongoSearchReady.Placement.Native)
    val target: Control.Target = Control.Target.of(settings)
    f.storage(config).start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    private var installed = false
    private var kept = Option.empty[MongoSearchStartup.Resolved]

    private def resolve(): MongoSearchStartup.Resolved = {
      val saved = MongoSearchReady.saved(settings.endpoint, settings.runtime).unsafeRunSync()
      saved.resolve(EmbeddingResolution.declared(config, saved.adoption))
    }
    /** The resolution that a launch holds before it asks for the command: read once after the installation, never by the control. */
    def resolution: MongoSearchStartup.Resolved = kept.getOrElse(resolve())
    def reopen: Resource[IO, MongoSearchReady] = MongoSearchReady.reopen(settings, resolution)

    /** The first call installs the joined search; every later call is the strict reopen. */
    def served[A](work: MongoStorage => A): A = {
      val ready = if (installed) reopen else MongoSearchReady.start(settings, resolve(), _ => ())
      val answer = ready.use(handle => IO.blocking(work(handle.storage))).unsafeRunSync()
      if (!installed) kept = Some(resolve())
      installed = true
      answer
    }

    /** A strict reopen over a unit seam and, where given, another bound of a unit, as a deployment's process opens it. */
    def seamed(seam: UnitSeam, bounds: Option[UnitBounds] = None): Resource[IO, MongoSearchReady] = {
      val chosen = resolution
      Resource.make(IO.blocking {
        val store = bounds.fold(f.store())(b => f.db.store(ServerSuite.Limits.copy(unitDocuments = b.documents, unitIndexEntries = b.indexEntries)))
        val startup = MongoSearchStartup.on(store, settings.endpoint, config, bounds.fold(Limits.production)(b => Limits.production.copy(unit = b)),
          seam, MongoFilePlacement.Native)
        MongoSearchReady.delivered(startup, chosen, startup.reopen(chosen))
      })(ready => IO.blocking(ready.startup.close()))
    }
  }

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
    InputChunk(s"$prefix-$i", s"Synthetic collection fixture $i", ChunkProvenance("text", None, None, None))
  }

  private type Pins = (ManifestHead, ManifestHead)
  private def publish(port: MongoSearchUnits, id: String, current: Lives, version: String, content: Vector[InputChunk],
      parent: Option[(Pins, Int)]): (Pins, Instant) = {
    val profile = port.publicationProfile
    val vector = List.tabulate(profile.space.dimensions)(i => if (i == 0) 1d else 0d)
    def stage(u: RetrievalUnit, life: Incarnation, mode: ManifestMode, component: Option[List[Double]], old: Option[ManifestHead]): StageToken = {
      val owners = Set(owner)
      val metadata = ManifestDescription(Vector.empty, Set.empty, eligible = true, archived = false, None)
      val desc = u.beginDescription(DescriptionSpec(id, life, DescriptionTarget.Install(version, old, owners), version, metadata, 0))
      val progress = content.foldLeft(StageProgress.Empty)((held, c) => StageProgress.append(held, c, component))
      val token = u.beginStage(StageSpec(id, life, version, old, authority, LexicalRule.id, mode, content.size, desc,
        owners, Some(owner), old.map(_.pin), progress.digest, None))(Some(authority))
      val part = parent.fold[StagePart](StagePart.Chunks(0, content, Vector.fill(content.size)(component))) { (_, first) =>
        StagePart.Carried(0, content.size, first)
      }
      assertEquals(u.stagePart(token, part)(Some(authority)), progress)
      StageSeals.finish(u, token, progress)(Some(authority))
      token
    }
    val (left, right) = port.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
      stage(pieces, current._1, ManifestMode.Vectors(profile, ManifestVectorForm.Float32), Some(vector), parent.map(_._1._1)) ->
        stage(heads, current._2, ManifestMode.WordsOnly, None, parent.map(_._1._2))
    }
    port.writeJoined(MongoSearchUnits.Switches.Pair) { (native, _, pieces, heads) =>
      pieces.installStage(left)(Some(authority))
      heads.installStage(right)(Some(authority))
      (pieces.manifestHead(id).get -> heads.manifestHead(id).get) -> native.now
    }
  }

  private final case class Plant(at: Instant, child: Pins, other: Pins)

  /** A purged source, a live source, and a source whose retired origin a later publication still carries a leaf of. */
  private def plant(site: Site): Plant = site.served { storage =>
    val port = storage.searchUnits.get
    val original = chunks("original", 2)
    val living = lives(port, carried)
    val (parent, _) = publish(port, carried, living, "parent", original, None)
    val (other, _) = publish(port, survivor, lives(port, survivor), "untouched", chunks("unrelated", 1), None)
    val (child, _) = publish(port, carried, living, "carried", original.drop(1), Some(parent -> 1))
    val doomed = lives(port, source)
    publish(port, source, doomed, "doomed", chunks("doomed", 2), None)
    Plant(detach(port, source, doomed), child, other)
  }

  private def doom(site: Site, id: String): Instant = site.served { storage =>
    val port = storage.searchUnits.get
    val life = lives(port, id)
    publish(port, id, life, s"version-$id", chunks(s"doomed-$id", 2), None)
    detach(port, id, life)
  }

  /** What a store of its own reads, whole: both queues' checkpoints and backlogs, every physical row of the index, and the
    * pieces of a live and of a carried publication. */
  private final case class Image(cursors: (Long, Long), backlogs: Map[Namespace, CollectionBacklog], staged: Set[BsonDocument], held: Vector[Vector[ManifestPiece]])

  private def image(site: Site, plant: Option[Plant]): Image = Using.resource(site.f.store()) { store =>
    val port = MongoStorage.withSearchUnits(store, site.config, IndexProfileCatalog.current(site.config), Limits.production, UnitSeam.none,
      MongoSearchUnits.Hooks.none, MongoFilePlacement.Native).searchUnits.get
    Image(port.readForFill((_, _, p, h) => p.collectionCheckpoint -> h.collectionCheckpoint), port.collectionBacklogs,
      site.f.db.rows(MongoRetrieval.Staged).toSet, plant.fold(Vector.empty[Vector[ManifestPiece]]) { found =>
        port.readForFill { (_, _, p, h) =>
          Vector(p.manifestPieces(carried, found.child._1.pin, 0, 1), h.manifestPieces(carried, found.child._2.pin, 0, 1),
            p.manifestPieces(survivor, found.other._1.pin, 0, 1), h.manifestPieces(survivor, found.other._2.pin, 0, 1))
        }
      })
  }

  private def chunksOf(rows: Set[BsonDocument], prefix: String): Set[BsonDocument] =
    rows.filter(row => row.containsKey("chunk") && row.getString("chunk").getValue.startsWith(prefix))

  /** A fixture provider: nothing here proves that a real service, standby, transfer or offline writer is absent. */
  private final class Provider(site: Site) extends Control.Offline {
    val acquired = new AtomicInteger
    val released = new AtomicInteger
    @volatile var busy = false
    @volatile var covers: Control.Target = site.target
    /** The call of `proof` (1 before the pass, 2 after it) that fails, in every acquisition. */
    @volatile var loses = Int.MaxValue
    @volatile var onRelease: () => Unit = () => ()
    def exclusive(wanted: Control.Target): Resource[IO, Control.Stopped] = Resource.make(IO {
      if (busy) throw Control.Refused(Control.Reason.Busy)
      acquired.incrementAndGet()
      val proofs = new AtomicInteger
      new Control.Stopped {
        def target: Control.Target = covers
        def proof: IO[Unit] = IO { if (proofs.incrementAndGet() >= loses) throw new IllegalStateException("authority lost") }
      }
    })(_ => IO { onRelease(); released.incrementAndGet(); () })
  }

  private def once(site: Site, offline: Control.Offline, steps: Int = everything, clock: Clock = Clock.systemUTC(),
      open: Option[Resource[IO, MongoSearchReady]] = None): Control.Passed =
    Control.once(site.target, offline, open.getOrElse(site.reopen), steps, quiet, clock).unsafeRunSync()

  private def turn(passed: Control.Passed): (Instant, Control.Lane, Control.Lane) = passed.outcome match {
    case Control.Outcome.Ran(_, Control.Collection.Turn(at, pieces, heads)) => (at, pieces, heads)
    case other => fail(s"no collection turn was reported: $other")
  }

  private val collect = Command(Control.CommandName, Nil)

  private def command(site: Site, provider: Control.Offline, told: ConcurrentLinkedQueue[String]): IO[Boolean] =
    Control.command(site.settings, site.resolution, collect, Some(provider), line => { told.add(line); () }).use(identity)

  test("the command is admitted by verb, arguments, store and capability, each typed, before any database contact") {
    timed("admission") { MongoFixture { f =>
      val site = new Site(f)
      val provider = new Provider(site)
      val planted = plant(site)
      val untouched = image(site, Some(planted))
      def admitted(operation: Command, selected: Option[NativeStoreSettings], installed: Option[Control.Offline]): Control.Reason =
        intercept[Control.Refused](Control.admit(selected, operation, installed).unsafeRunSync()).reason
      assertEquals(admitted(Command("search-verify", Nil), Some(site.selected), Some(provider)), Control.Reason.Arguments)
      assertEquals(admitted(Command(Control.CommandName, List("now")), Some(site.selected), Some(provider)), Control.Reason.Arguments)
      assertEquals(admitted(collect, None, Some(provider)), Control.Reason.WrongStore)
      assertEquals(admitted(collect, Some(site.selected), None), Control.Reason.Unavailable)
      val settings = site.settings
      val resolved = site.resolution
      val requests = List(
        (Command("search-verify", Nil), settings, Some(provider), Control.Reason.Arguments),
        (Command(Control.CommandName, List("now")), settings, Some(provider), Control.Reason.Arguments),
        (collect, settings.copy(config = site.config.copy(nativeStore = None)), Some(provider), Control.Reason.WrongStore),
        (collect, settings, None, Control.Reason.Unavailable))
      Using.resource(new StatementLog(f)) { log =>
        val statements = log.during {
          for ((operation, at, installed, reason) <- requests) {
            val refused = intercept[Control.Refused](Control.command(at, resolved, operation, installed, _ => fail("told")).use(_ => IO.unit).unsafeRunSync())
            assertEquals(refused.reason, reason)
          }
        }
        assertEquals(statements, Vector.empty[Statement])
      }
      assertEquals(provider.acquired.get, 0)
      assertEquals(image(site, Some(planted)), untouched)
    }}
  }

  test("a held service, a foreign authority or a lost proof refuses before collection; only an authorized stopped handle collects, and a lost proof is never success") {
    timed("authority") { MongoFixture { f =>
      val site = new Site(f)
      val planted = plant(site)
      val provider = new Provider(site)
      val untouched = image(site, Some(planted))
      assert(untouched.backlogs.values.forall(_.items > 0L))
      def refused(reason: Control.Reason): Unit = {
        assertEquals(intercept[Control.Refused](once(site, provider)).reason, reason)
        assertEquals(image(site, Some(planted)), untouched)
        assertEquals(provider.released.get, provider.acquired.get)
      }
      // A service holds the store on a handle of its own; the one-shot on a separate handle is refused with no statement at all.
      val (_, leave) = site.reopen.allocated.unsafeRunSync()
      try {
        provider.busy = true
        Using.resource(new StatementLog(f)) { log =>
          val statements = log.during {
            assertEquals(intercept[Control.Refused](once(site, provider)).reason, Control.Reason.Busy)
          }
          assertEquals(statements, Vector.empty[Statement])
        }
        assertEquals(image(site, Some(planted)), untouched)
      } finally leave.unsafeRunSync()
      assertEquals((provider.acquired.get, provider.released.get), (0, 0))
      provider.busy = false
      provider.covers = site.target.copy(endpoint = site.target.endpoint.copy(database = "another-database"))
      refused(Control.Reason.Target)
      provider.covers = site.target
      provider.loses = 1
      refused(Control.Reason.AuthorityLost)
      assertEquals(provider.acquired.get, 2)
      // Released, and authorized: the stopped handle collects.
      provider.loses = Int.MaxValue
      val collected = once(site, provider)
      assert(collected.held)
      assertEquals(collected.outcome.state, Control.State.Idle)
      val done = image(site, Some(planted))
      assert(done.cursors._1 > untouched.cursors._1 && done.cursors._2 > untouched.cursors._2)
      assertEquals(done.backlogs, Map(Pieces -> idle, Heads -> idle))
      // The authority is lost after the pass: the pass ran, its report says so, and neither the pass nor the command succeeds.
      doom(site, "late")
      val before = image(site, None)
      provider.loses = 2
      val late = once(site, provider)
      assert(!late.held)
      assert(image(site, None).cursors._1 > before.cursors._1)
      doom(site, "later")
      val told = new ConcurrentLinkedQueue[String]
      assertEquals(intercept[Control.Refused](command(site, provider, told).unsafeRunSync()).reason, Control.Reason.AuthorityLost)
      assertEquals(told.size, 1)
      assertEquals(provider.released.get, provider.acquired.get)
    }}
  }

  test("an authorized pass removes obsolete payload and keeps a live and a carried origin; both queues, the rows and a survivor are read fresh") {
    timed("authorized pass") { MongoFixture { f =>
      val site = new Site(f)
      val planted = plant(site)
      val provider = new Provider(site)
      val start = image(site, Some(planted))
      assert(start.backlogs.values.forall(b => b.items > 0L && b.oldestPurge.contains(planted.at)))
      assertEquals((chunksOf(start.staged, "doomed-").size, chunksOf(start.staged, "original-").size, chunksOf(start.staged, "unrelated-").size), (4, 4, 2))
      assert(start.held.forall(_.nonEmpty))

      // One step a queue: working but behind, with the logical backlog and the ages of the same snapshot a fresh read sees.
      val now = planted.at.plusSeconds(137)
      val first = once(site, provider, steps = 1, clock = Clock.fixed(now, ZoneOffset.UTC))
      val (at1, p1, h1) = turn(first)
      val middle = image(site, Some(planted))
      assert(first.held)
      assertEquals(first.outcome.state, Control.State.Behind)
      assertEquals(at1, now)
      assertEquals((p1.steps, p1.advanced, p1.end, h1.steps, h1.advanced, h1.end), (1, 1, Control.End.Behind, 1, 1, Control.End.Behind))
      assertEquals(middle.cursors, (start.cursors._1 + p1.advanced, start.cursors._2 + h1.advanced))
      assertEquals(p1.queued, Right(Control.Queued.of(middle.backlogs(Pieces))))
      assertEquals(h1.queued, Right(Control.Queued.of(middle.backlogs(Heads))))
      assert(middle.backlogs.values.forall(b => b.items > 0L && b.oldestPurge.nonEmpty))
      assertEquals(p1.queued.toOption.flatMap(_.oldestPurgeAge(at1)), middle.backlogs(Pieces).oldestPurge.map(Duration.between(_, now)))
      assertEquals(Control.conclude(first, _ => ()).unsafeRunSync(), false) // work is left: the strict action does not say it collected

      // The pass that collects the rest: idle at its final probe, and the obsolete payload is gone from the rows.
      val second = once(site, provider)
      val (_, p2, h2) = turn(second)
      val done = image(site, Some(planted))
      assertEquals(second.outcome.state, Control.State.Idle)
      assertEquals((p2.end, h2.end), (Control.End.Idle, Control.End.Idle))
      assert(p2.advanced > 0 && h2.advanced > 0)
      assertEquals(done.cursors, (middle.cursors._1 + p2.advanced, middle.cursors._2 + h2.advanced))
      assertEquals(done.backlogs, Map(Pieces -> idle, Heads -> idle))
      assertEquals((p1.reclaimedParts + p2.reclaimedParts, h1.reclaimedParts + h2.reclaimedParts), (1, 1))
      assertEquals(chunksOf(done.staged, "doomed-"), Set.empty[BsonDocument])
      assertEquals(chunksOf(done.staged, "original-"), chunksOf(start.staged, "original-"))
      assertEquals(chunksOf(done.staged, "unrelated-"), chunksOf(start.staged, "unrelated-"))
      assertEquals(done.held, start.held)
      assertEquals(p2.queued, Right(Control.Queued(0L, None, None)))

      // The strict action over an emptied store says it is idle and answers true; a pass that collects nothing is idle, told as such.
      val told = new ConcurrentLinkedQueue[String]
      assertEquals(command(site, provider, told).unsafeRunSync(), true)
      assertEquals(told.size, 1)
      val third = once(site, provider)
      val (_, p3, h3) = turn(third)
      assertEquals((third.outcome.state, p3.steps, p3.advanced, p3.end, p3.queued), (Control.State.Idle, 1, 0, Control.End.Idle, Right(Control.Queued(0L, None, None))))
      assertEquals((h3.steps, h3.advanced, h3.end), (1, 0, Control.End.Idle))
      assertEquals(image(site, Some(planted)), done)
      assertEquals((provider.acquired.get, provider.released.get), (4, 4))
    }}
  }

  test("a refused privilege, another fault and an unknown outcome are told apart; the failed unit leaves its task and checkpoint, a completed unit stays") {
    timed("faults at the one-shot and at the schedule") { MongoFixture { f =>
      val site = new Site(f)
      val planted = plant(site)
      val provider = new Provider(site)
      val seam = new AroundStep
      def refusing(error: => Throwable): Unit = seam.beforeCommit = (name, unit) => if (name == piecesStep && unit.wrote) throw error
      def run(): Control.Passed = once(site, provider, open = Some(site.seamed(seam)))

      // The server's answer to a refused privilege, at the pieces unit's boundary.
      val start = image(site, Some(planted))
      refusing(MongoFailure(MongoFailure.Kind.Fault, Some(13), None))
      val denied = run()
      val (_, p, h) = turn(denied)
      val after = image(site, Some(planted))
      val privilege = Control.Diagnostic(piecesStep, Control.Cause.MissingPrivilege, Some(StorageFailureClass.Fault), Some("store-fault"), Some(13))
      assertEquals(denied.outcome.state, Control.State.Failed)
      assertEquals((p.end, p.advanced, p.failure), (Control.End.Failed, 0, Some(privilege)))
      assert(h.advanced > 0 && h.failure.isEmpty && h.end == Control.End.Idle)
      assertEquals(after.cursors, (start.cursors._1, start.cursors._2 + h.advanced))
      assertEquals(after.backlogs, Map(Pieces -> start.backlogs(Pieces), Heads -> idle))
      assertEquals(chunksOf(after.staged, "doomed-").size, 2) // the heads' half was collected before; the failed pieces unit removed none
      assertEquals(after.held, start.held)
      assertEquals(p.queued, Right(Control.Queued.of(after.backlogs(Pieces))))
      assertEquals(denied.outcome.decisive, Some(privilege))
      val told = new ConcurrentLinkedQueue[String]
      val raised = intercept[Control.Failure](Control.conclude(denied, line => { told.add(line); () }).unsafeRunSync())
      assertEquals((raised.diagnostic, told.size), (privilege, 1))
      assertEquals(StartFailure.classify(raised, Control.known).code, "collection-not-permitted")

      // Any other server answer is a fault, with its own number: no privilege is guessed from it.
      doom(site, "other")
      refusing(MongoFailure(MongoFailure.Kind.Fault, Some(2), None))
      val other = run()
      val (_, pf, _) = turn(other)
      assertEquals(other.outcome.state, Control.State.Failed)
      assertEquals(pf.failure, Some(Control.Diagnostic(piecesStep, Control.Cause.Fault, Some(StorageFailureClass.Fault), Some("store-fault"), Some(2))))
      assertEquals(StartFailure.classify(intercept[Control.Failure](Control.conclude(other, _ => ()).unsafeRunSync()), Control.known).code, "collection-failed")

      // An outcome that cannot be settled is unknown: not a denial, not a fault, and never a clean pass.
      doom(site, "lost")
      val kept = image(site, None)
      refusing(StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("synthetic loss before commit")))
      val lost = run()
      val (_, pu, _) = turn(lost)
      assertEquals(lost.outcome.state, Control.State.Unknown)
      assertEquals(pu.failure.map(d => (d.cause, d.failure, d.server)), Some((Control.Cause.OutcomeUnknown, Some(StorageFailureClass.OutcomeUnknown), None)))
      assertEquals(image(site, None).cursors._1, kept.cursors._1)
      assertEquals(StartFailure.classify(intercept[Control.Failure](Control.conclude(lost, _ => ()).unsafeRunSync()), Control.known).code, "collection-outcome-unknown")

      // At the schedule: the same turn of the same lane, through the real maintenance loop, is loud and typed.
      doom(site, "scheduled")
      refusing(MongoFailure(MongoFailure.Kind.Fault, Some(13), None))
      val warnings = new ConcurrentLinkedQueue[Throwable]
      val logger = logstage.IzLogger(Log.Level.Warn, List(new LogSink {
        def flush(entry: Log.Entry): Unit = entry.message.args.foreach { arg => arg.value match {
          case error: Throwable => warnings.add(error); ()
          case _ => ()
        }}
      }))
      val calls = new AtomicInteger
      val sleep: FiniteDuration => IO[Unit] = _ => IO.defer(if (calls.getAndIncrement() == 0) IO.unit else IO.never)
      val last = site.seamed(seam).use { ready =>
        EpochMaintenance.resource(ready.storage.maintenance, logger, 1.second, sleep).use { _ =>
          IO.blocking(assert(UploadHooks.await(!warnings.isEmpty), "the schedule did not report the failed pass"))
        }.flatMap(_ => IO(ready.storage.upkeep.get.last))
      }.unsafeRunSync()
      val reported = warnings.iterator().asScala.collectFirst { case failure: Control.Failure => failure }
      assertEquals(reported.map(_.diagnostic), Some(privilege))
      assertEquals(last.map(_.state), Some(Control.State.Failed))
      assertEquals(last.flatMap(_.decisive), Some(privilege))
    }}
  }

  test("a writer conflict at a unit is busy, not a failure: the other queue still ran, and the strict action answers false") {
    timed("busy") { MongoFixture { f =>
      val site = new Site(f)
      val planted = plant(site)
      val provider = new Provider(site)
      val seam = new AroundStep
      val start = image(site, Some(planted))
      seam.beforeCommit = (name, unit) => if (name == piecesStep && unit.wrote)
        throw ponygirls.storage.StorageFailure(ponygirls.storage.StorageFailureClass.ConflictWithWriter, None)
      val busy = once(site, provider, open = Some(site.seamed(seam)))
      val (_, p, h) = turn(busy)
      val after = image(site, Some(planted))
      assertEquals(busy.outcome.state, Control.State.Busy)
      assertEquals((p.end, p.advanced, p.failure), (Control.End.Busy, 0, None))
      assertEquals(h.end, Control.End.Idle)
      assert(h.advanced > 0)
      assertEquals(after.cursors, (start.cursors._1, start.cursors._2 + h.advanced))
      assertEquals(after.backlogs(Pieces), start.backlogs(Pieces))
      assertEquals(p.queued, Right(Control.Queued.of(after.backlogs(Pieces))))
      assertEquals(Control.conclude(busy, _ => ()).unsafeRunSync(), false)
    }}
  }

  test("the state of a pass is told from what its queues and failures say; an outcome that was not settled is unknown, and a failure outranks it") {
    val at = Instant.parse("2026-12-14T00:00:00Z")
    val empty: Either[Control.Diagnostic, Control.Queued] = Right(Control.Queued(0L, None, None))
    val pending: Either[Control.Diagnostic, Control.Queued] = Right(Control.Queued(3L, Some(at), None))
    val denied = Control.Diagnostic("unit", Control.Cause.MissingPrivilege, None, None, Some(13))
    val fault = Control.Diagnostic("unit", Control.Cause.Fault, None, None, None)
    val lost = Control.Diagnostic("unit", Control.Cause.OutcomeUnknown, None, None, None)
    def lane(namespace: Namespace, end: Control.End, queued: Either[Control.Diagnostic, Control.Queued] = empty, failure: Option[Control.Diagnostic] = None) =
      Control.Lane(namespace, 1, 0, 0, end, failure, queued)
    def ran(pieces: Control.Lane, heads: Control.Lane = lane(Heads, Control.End.Idle), sweep: Option[Control.Diagnostic] = None) =
      Control.Outcome.Ran(sweep, Control.Collection.Turn(at, pieces, heads))
    val idlePieces = lane(Pieces, Control.End.Idle)
    val states = List(
      ran(idlePieces).state -> Control.State.Idle,
      ran(lane(Pieces, Control.End.Behind)).state -> Control.State.Behind,
      ran(lane(Pieces, Control.End.Idle, pending)).state -> Control.State.Behind, // work that arrived after the final probe is still work
      ran(lane(Pieces, Control.End.Busy)).state -> Control.State.Busy,
      Control.Outcome.Ran(None, Control.Collection.Skipped).state -> Control.State.Busy,
      Control.Outcome.Overlapped.state -> Control.State.Busy,
      ran(lane(Pieces, Control.End.Idle, Left(fault))).state -> Control.State.Failed, // no count at all: not a zero count
      ran(lane(Pieces, Control.End.Failed, failure = Some(lost))).state -> Control.State.Unknown,
      ran(lane(Pieces, Control.End.Failed, failure = Some(denied))).state -> Control.State.Failed,
      ran(lane(Pieces, Control.End.Failed, failure = Some(fault))).state -> Control.State.Failed,
      ran(idlePieces, sweep = Some(fault)).state -> Control.State.Failed,
      ran(lane(Pieces, Control.End.Failed, failure = Some(lost)), lane(Heads, Control.End.Failed, failure = Some(denied))).state -> Control.State.Failed)
    for ((told, expected) <- states) assertEquals(told, expected)
    assertEquals(ran(lane(Pieces, Control.End.Failed, failure = Some(lost)), lane(Heads, Control.End.Failed, failure = Some(denied))).decisive, Some(denied))
  }

  test("a refusal that the server itself makes at a statement is a fault with its own number, not a missing privilege, and commits nothing") {
    timed("live server refusal") { MongoFixture { f =>
      val site = new Site(f)
      val planted = plant(site)
      val provider = new Provider(site)
      Using.resource(MongoClients.create(f.db.server.uri)) { client =>
        val database = client.getDatabase(f.db.name)
        database.runCommand(new BsonDocument("collMod", new BsonString(MongoRetrieval.Staged))
          .append("validator", BsonDocument.parse("""{"$jsonSchema": {"bsonType": "object", "required": ["no_row_has_this"]}}"""))
          .append("validationLevel", new BsonString("strict")).append("validationAction", new BsonString("error")))
        val options = database.listCollections(classOf[BsonDocument]).asScala.find(_.getString("name").getValue == MongoRetrieval.Staged).get.getDocument("options")
        assert(options.containsKey("validator"))
      }
      val start = image(site, Some(planted))
      val refused = once(site, provider)
      val (_, p, h) = turn(refused)
      assertEquals(refused.outcome.state, Control.State.Failed)
      for (lane <- List(p, h)) {
        assertEquals((lane.end, lane.advanced), (Control.End.Failed, 0))
        assertEquals(lane.failure.map(d => (d.cause, d.server)), Some((Control.Cause.Fault, Some(121))))
      }
      assertEquals(image(site, Some(planted)), start)
      assertEquals(StartFailure.classify(intercept[Control.Failure](Control.conclude(refused, _ => ()).unsafeRunSync()), Control.known).code, "collection-failed")
    }}
  }

  test("a lost acknowledgement after a durable step is counted once") {
    timed("lost acknowledgement") { MongoFixture { f =>
      val site = new Site(f)
      val planted = plant(site)
      val provider = new Provider(site)
      val seam = new AroundStep
      val start = image(site, Some(planted))
      val lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new IllegalStateException("synthetic loss after commit"))
      val durable = new AtomicLong(-1L)
      val armed = new AtomicBoolean(true)
      seam.afterCommit = name => if (name == piecesStep && armed.getAndSet(false)) {
        durable.set(image(site, None).cursors._1)
        throw lost
      }
      val passed = once(site, provider, open = Some(site.seamed(seam)))
      val (_, p, h) = turn(passed)
      val done = image(site, Some(planted))
      assertEquals(durable.get, start.cursors._1 + 1L) // the reply was lost after the step was durable
      assertEquals(done.cursors, (start.cursors._1 + p.advanced, start.cursors._2 + h.advanced))
      assertEquals((passed.outcome.state, p.failure, h.failure), (Control.State.Idle, None, None))
      assertEquals(done.backlogs, Map(Pieces -> idle, Heads -> idle))
      assertEquals(done.held, start.held)
    }}
  }

  test("an overlapping turn of the lane does nothing and is not the lane's last account") {
    timed("overlap") { MongoFixture { f =>
      val site = new Site(f)
      val planted = plant(site)
      val seam = new AroundStep
      val entered = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      seam.beforeCommit = (name, unit) => if (name == piecesStep && unit.wrote && entered.getCount > 0L) {
        entered.countDown()
        assert(release.await(UploadHooks.patience.toSeconds, TimeUnit.SECONDS), "the held unit was not released")
      }
      val start = image(site, Some(planted))
      site.seamed(seam).use { ready =>
        val upkeep = ready.storage.upkeep.get
        (for {
          first <- upkeep.pass(everything, quiet, Clock.systemUTC()).start
          _ <- IO.blocking(assert(entered.await(UploadHooks.patience.toSeconds, TimeUnit.SECONDS), "the first turn did not reach its unit"))
          second <- upkeep.pass(everything, quiet, Clock.systemUTC())
          _ <- IO.blocking {
            assertEquals(second, Control.Outcome.Overlapped)
            assertEquals(second.state, Control.State.Busy)
            assertEquals(upkeep.last, None)
            assertEquals(image(site, None).cursors, start.cursors)
          }
          _ <- IO(release.countDown())
          done <- first.joinWithNever
          _ <- IO.blocking {
            assertEquals(upkeep.last, Some(done))
            assertEquals(done.state, Control.State.Idle)
          }
        } yield ()).guarantee(IO(release.countDown()))
      }.unsafeRunSync()
      assertEquals(image(site, Some(planted)).backlogs, Map(Pieces -> idle, Heads -> idle))
    }}
  }

  test("a cancelled one-shot keeps its authority until the step in flight has ended, and runs no step after it") {
    timed("cancellation") { MongoFixture { f =>
      val site = new Site(f)
      val planted = plant(site)
      val provider = new Provider(site)
      val seam = new AroundStep
      val entered = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      val running = new AtomicBoolean(false)
      val atRelease = new AtomicReference(Option.empty[Boolean])
      provider.onRelease = () => atRelease.set(Some(running.get()))
      seam.beforeCommit = (name, unit) => if (name == piecesStep && unit.wrote && entered.getCount > 0L) {
        running.set(true)
        entered.countDown()
        try assert(release.await(UploadHooks.patience.toSeconds, TimeUnit.SECONDS), "the held unit was not released")
        finally running.set(false)
      }
      val start = image(site, Some(planted))
      val result = (for {
        fiber <- Control.once(site.target, provider, site.seamed(seam), everything, quiet, Clock.systemUTC()).start
        _ <- IO.blocking(assert(entered.await(UploadHooks.patience.toSeconds, TimeUnit.SECONDS), "the pass did not reach its unit"))
        cancelling <- fiber.cancel.start
        _ <- IO(release.countDown())
        _ <- cancelling.join
        ended <- fiber.join
      } yield ended).guarantee(IO(release.countDown())).unsafeRunSync()
      val end = image(site, Some(planted))
      assert(result.isCanceled)
      assertEquals((atRelease.get, provider.acquired.get, provider.released.get), (Some(false), 1, 1))
      assertEquals(end.cursors, (start.cursors._1 + 1L, start.cursors._2)) // the unit in flight committed whole; no step began after it
      assertEquals(end.held, start.held)
    }}
  }

  test("the measured unit: a whole 1,024-piece origin fits one unit of the pass, and a unit one document smaller is refused whole") {
    timed("envelope") { MongoFixture { f =>
      val site = new Site(f)
      val provider = new Provider(site)
      val page = 1024
      site.served { storage =>
        val port = storage.searchUnits.get
        val life = lives(port, source)
        publish(port, source, life, "measured", chunks("measured", page), None)
        // Retire only in pieces, so that the timed unit is the only one that writes.
        port.writeJoined(MongoSearchUnits.Switches.Pair)((_, _, p, _) => p.purgeManifest(source, life._1))
      }
      once(site, provider, steps = 1) // detach discovery enqueues the stage; the next step removes its first leaf
      val debit = page + 3 // 1 range + 1 origin header + 1 collection checkpoint
      val start = image(site, None)
      assertEquals(chunksOf(start.staged, "measured-").size, page * 2)
      assert(start.backlogs(Pieces).items > 0L)

      val refused = once(site, provider, steps = 1, open = Some(site.seamed(new AroundStep, Some(UnitBounds(debit - 1, ServerSuite.Limits.unitIndexEntries)))))
      val (_, pn, _) = turn(refused)
      assertEquals(refused.outcome.state, Control.State.Failed)
      assertEquals((pn.advanced, pn.failure.flatMap(_.failure)), (0, Some(StorageFailureClass.UnitTooLarge)))
      assertEquals(image(site, None), start)

      val seam = new AroundStep
      val began = new AtomicLong
      val elapsed = new AtomicLong
      seam.before = (name, _) => if (name == piecesStep) began.set(System.nanoTime())
      seam.afterCommit = name => if (name == piecesStep) elapsed.set(System.nanoTime() - began.get())
      val (fit, longest, wall) = Using.resource(MongoClients.create(f.db.server.uri)) { client =>
        val database = client.getDatabase(f.db.name)
        def level(value: Int): Unit = { database.runCommand(new BsonDocument("profile", new BsonInt32(value))); () }
        database.getCollection("system.profile").drop()
        level(2)
        val opened = System.nanoTime()
        val passed = try once(site, provider, steps = 1, open = Some(site.seamed(seam, Some(UnitBounds(debit, ServerSuite.Limits.unitIndexEntries))))) finally level(0)
        val seconds = (System.nanoTime() - opened) / 1e9
        val statements = database.getCollection("system.profile", classOf[BsonDocument]).find().asScala
          .flatMap(row => Option(row.get("millis")).map(_.asNumber.longValue)).maxOption.getOrElse(0L)
        (passed, statements, seconds)
      }
      val (_, pf, _) = turn(fit)
      val end = image(site, None)
      assertEquals((pf.advanced, pf.reclaimedParts, pf.failure), (1, 1, None))
      assertEquals(end.cursors._1, start.cursors._1 + 1L)
      assertEquals(chunksOf(end.staged, "measured-").size, page) // the other namespace still has all its pieces
      def byId(rows: Set[BsonDocument]): Map[String, BsonDocument] = rows.map(row => row.getString("_id").getValue -> row).toMap
      val (before, after) = (byId(start.staged), byId(end.staged))
      assertEquals((before.keySet -- after.keySet).size, page + 2) // the first leaf's range, its origin header and its pieces
      assertEquals(after.count((id, row) => !before.get(id).contains(row)), 1) // the checkpoint
      println(f"MongoDB collection control envelope: $debit%d charged documents and index entries, one $page%d-piece Float32 origin; unit ${elapsed.get() / 1e6}%.2f ms, longest statement $longest%d ms, whole pass $wall%.3f s; ${debit - 1}%d-document refusal left rows, checkpoints and queues unchanged")
      assert(elapsed.get() < 22500L * 1000000L && longest < 10000L)
    }}
  }
}
