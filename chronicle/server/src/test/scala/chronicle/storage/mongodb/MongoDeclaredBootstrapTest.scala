package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, ClaimScope, Config, DomainError, EmbeddingResolution, Fixtures, HeldPiecesProof, IndexProfileCatalog,
  PiecesPreparationContract, StorageFailure, StorageFailureClass}
import chronicle.storage.mongodb.MongoDeclaredBootstrap.{Hooks, Reason, Refused, Standing}
import chronicle.storage.transfer.{Refusal, TargetStanding, TransferFailure}
import com.mongodb.client.MongoClients
import java.lang.management.ManagementFactory
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import org.bson.BsonDocument
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Doc, Index, MongoStore, ServerSuite, WriteUnit}
import ponygirls.retrieval.ManifestSource
import ponygirls.retrieval.mongodb.{MongoManifestHistory, MongoManifestLedger}
import scala.collection.mutable.ListBuffer
import scala.util.Using
import scala.util.control.NonFatal

/** The declared bootstrap (`MongoDeclaredBootstrap`) on an owned MongoDB server: what it starts, what it refuses
  * by type, what an interruption leaves, and what the entrances it does not replace still refuse. */
final class MongoDeclaredBootstrapTest extends munit.FunSuite {
  // The slowest case, the bootstrap's own envelope, completed in 24.9 s, 22.2 s, 14.5 s, 12.2 s, 12.0 s and 11.7 s on
  // 15 December 2026 (the largest on a loaded host) under the default 30 s. Three times the largest, rounded up to
  // 15 s (Q626). Set by the coordinator.
  override val munitTimeout = scala.concurrent.duration.Duration(75, "s")
  private val config = Fixtures.config()
  private val Runtime = "ponygirls_store"
  private val ledger = new MongoManifestLedger(chronicle.EmbeddingLedger.namespace)
  private val held = Set(MongoHeldPiecesJournal.collection.name, MongoHeldRestoreJournal.collection.name)
  private final class Interrupted extends RuntimeException("interrupted")

  private def settings(f: MongoFixture, configured: Config = config, limits: Limits = Limits.production): MongoSearchReady.Settings =
    MongoSearchReady.Settings(f.db.endpoint, configured, ServerSuite.Limits.copy(unitDocuments = limits.unit.documents,
      unitIndexEntries = limits.unit.indexEntries), limits, MongoSearchReady.Placement.Native)
  private def resolution(target: MongoSearchReady.Settings): MongoSearchStartup.Resolved = {
    val saved = MongoSearchReady.saved(target.endpoint, target.runtime).unsafeRunSync()
    saved.resolve(EmbeddingResolution.declared(target.config, saved.adoption))
  }
  private def observe(target: MongoSearchReady.Settings): Standing =
    MongoDeclaredBootstrap.observe(target.endpoint, target.runtime).unsafeRunSync()
  private def begin(target: MongoSearchReady.Settings, resolved: MongoSearchStartup.Resolved, hooks: Hooks = Hooks.none,
      seam: UnitSeam = UnitSeam.none) =
    MongoDeclaredBootstrap.startWith(target, resolved, _ => (), hooks, seam).use(ready => IO.pure(ready.witness))
  private def failure[A](run: IO[A]): Throwable = run.attempt.unsafeRunSync() match {
    case Left(error) => error
    case Right(value) => fail(s"expected a refusal, got $value")
  }
  private def code(run: IO[?]): String = failure(run) match {
    case error: DomainError => error.code
    case other => fail(s"expected a domain refusal, got $other")
  }
  private def standingOf(run: IO[?]): Standing = failure(run) match {
    case refused: Refused => refused.standing
    case other => fail(s"expected a bootstrap refusal, got $other")
  }
  private def timed(name: String)(work: MongoFixture => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture(work) finally
      println(f"MongoDB declared bootstrap $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  private type Image = (Map[String, Set[BsonDocument]], Map[String, Set[(String, BsonDocument, Boolean)]])
  private def rowsOf(f: MongoFixture): Map[String, Set[BsonDocument]] = f.collections.iterator.map(name => name -> f.db.rows(name).toSet).toMap
  private def image(f: MongoFixture): Image = rowsOf(f) -> f.collections.iterator.map(name => name -> f.indexes(name)).toMap

  /** A unit-level recorder: when each first and second installation unit began and was acknowledged. */
  private final class Recording(before: (Int, WriteUnit) => Unit = (_, _) => (), installed: Int => Unit = _ => ()) extends UnitSeam {
    var starts = Vector.empty[Long]
    var millis = Vector.empty[Long]
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
    override def archiveInstallation[A](work: WriteUnit => A): WriteUnit => A = unit => {
      starts :+= System.nanoTime()
      before(starts.size, unit)
      work(unit)
    }
    override def archiveInstalled(): Unit = {
      millis :+= (System.nanoTime() - starts.last) / 1000000L
      installed(millis.size)
    }
  }

  private def prepared(f: MongoFixture): MongoStore = { val store = f.store(); store.direct.prepare(); store }
  private def declaredStart(f: MongoFixture): Unit =
    f.storage(config).start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
  private def catalogue(store: MongoStore, upTo: Int): Unit = {
    store.direct.prepare()
    Catalogue.all.zipWithIndex.take(upTo).foreach((c, i) => store.direct.ensure(c.name, if (i < 2) c.indexes else Vector.empty))
  }
  private def wholeCatalogue(store: MongoStore): Unit = {
    store.direct.prepare()
    Catalogue.ensure(store.direct)
    MongoAccounts.prepareCollections(store)
  }

  test("the joined-only entrance and the strict reopen refuse a pristine, a prepared and a partial database as before; observing makes nothing") {
    val states = Vector[(String, MongoFixture => Unit, Standing)](
      ("pristine", _ => (), Standing.New),
      ("prepared", f => wholeCatalogue(f.store()), Standing.Prepared),
      ("partial", f => catalogue(f.store(), 6), Standing.Prepared))
    for ((name, plant, expected) <- states) timed(s"base refusals $name") { f =>
      plant(f)
      val target = settings(f)
      val before = image(f)
      assertEquals(observe(target), expected)
      val resolved = resolution(target)
      assertEquals(code(MongoSearchReady.start(target, resolved, _ => ()).use(_ => IO.unit)), MongoSearchStartup.BareLayoutRequired)
      assertEquals(code(MongoSearchReady.reopen(target, resolved).use(_ => IO.unit)), "migration-required")
      assertEquals(image(f), before)
    }
  }

  /** Every state that is not new answers its own type, and the database is as it was. */
  private def refusal(name: String, expected: Standing)(plant: (MongoFixture, MongoSearchReady.Settings) => Unit): Unit =
    test(s"a database that is $name is refused as $expected, and nothing is made") { timed(name) { f =>
      val target = settings(f)
      val resolved = resolution(target)
      plant(f, target)
      val before = image(f)
      assertEquals(observe(target), expected)
      assertEquals(standingOf(begin(target, resolved)), expected)
      assertEquals(image(f), before)
    }}

  private def stray(f: MongoFixture): Unit = prepared(f).write { unit =>
    unit.admit(1L, 2L)
    Users.collection.in(unit).put(Doc("_id" -> Doc.text("stray")))
  }
  private def dropped(f: MongoFixture, collection: String): Unit =
    Using.resource(MongoClients.create(f.db.server.uri))(client => client.getDatabase(f.db.name).getCollection(collection).drop())

  refusal("documents without a layout", Standing.Unsafe(Reason.Unlaid))((f, _) => stray(f))
  refusal("a foreign empty collection beside the head", Standing.Unsafe(Reason.Foreign))((f, _) => prepared(f).direct.ensure("foreign_empty", Nil))
  refusal("a prepared catalogue with an incompatible index", Standing.Unsafe(Reason.Foreign)) { (f, _) =>
    val store = prepared(f)
    val declared = Users.collection.indexes.head
    store.direct.ensure(Users.collection.name, Vector(Index(declared.name, Doc("notAChronicleField" -> Doc.int(1)), declared.unique)))
  }
  refusal("laid out under another layout number", Standing.Unsafe(Reason.LayoutNumber)) { (f, _) =>
    declaredStart(f)
    f.store().write { unit =>
      unit.admit(1L, 1L)
      val rows = Layout.collection.in(unit)
      rows.put(rows.get("chronicle").get.clone().append("number", Doc.int(Layout.Number + 1)))
    }
  }
  refusal("laid out with a bare collection missing", Standing.Unsafe(Reason.Incomplete)) { (f, _) =>
    declaredStart(f)
    dropped(f, MutationReceipts.collection.name)
  }
  refusal("laid out with an incompatible login index", Standing.Unsafe(Reason.Incomplete)) { (f, _) =>
    declaredStart(f)
    Using.resource(MongoClients.create(f.db.server.uri)) { client =>
      val users = client.getDatabase(f.db.name).getCollection(Users.collection.name)
      users.dropIndex("login")
      users.createIndex(Doc("login" -> Doc.int(1)), new com.mongodb.client.model.IndexOptions().name("login").unique(true)
        .partialFilterExpression(Doc("notAChronicleField" -> Doc("$exists" -> org.bson.BsonBoolean.TRUE))))
    }
  }
  // The collection of provider sign-in's identities, which the account library added to its layout without a new
  // number: an archive that the release before laid out has every collection but this one.
  private val Identities = "ponygirls_account_identities"
  refusal("laid out with an account collection of the release before missing", Standing.Unsafe(Reason.Incomplete)) { (f, _) =>
    declaredStart(f)
    dropped(f, "ponygirls_account_sessions")
  }

  test("an archive that the release before laid out and installed is served: observing makes nothing, and the joined start makes the collection that release had not") {
    timed("the release before") { f =>
      val target = settings(f)
      val witness = begin(target, resolution(target)).unsafeRunSync()
      assert(f.collections(Identities), "this release's start makes the collection")
      dropped(f, Identities)
      val before = image(f)
      assertEquals(observe(target), Standing.Joined)
      assertEquals(image(f), before, "observation makes nothing")
      val keep = resolution(target)
      val served = MongoDeclaredBootstrap.launch(target, keep, declared = true, _ => ()).use(ready => IO.pure(ready.witness)).unsafeRunSync()
      assertEquals(served, witness)
      assertEquals(f.collections, before._1.keySet + Identities, "the start made that collection and no other")
      assertEquals(f.db.rows(Identities), Vector.empty[BsonDocument])
      assertEquals(MongoSearchReady.reopen(target, resolution(target)).use(ready => IO.pure(ready.witness)).unsafeRunSync(), witness)
    }
  }

  refusal("reserved by a transfer", Standing.Transfer(Some(MongoTransferJournal.Mode.Reserved))) { (f, _) =>
    MongoTransferProtocolTest.reserveOnly(f.db).unsafeRunSync(); ()
  }

  test("a disk placement is not in-store bytes: refused before anything is made") { timed("disk placement") { f =>
    val target = settings(f).copy(placement = MongoSearchReady.Placement.Disk(Path.of("/nonexistent")))
    assertEquals(standingOf(begin(target, resolution(target))), Standing.Unsafe(Reason.Placement))
    assertEquals(f.collections, Set.empty[String])
  }}

  test("a resolution of another occurrence starts nothing, and nothing is made before it is refused") { timed("stale resolution") { f =>
    val other = MongoFixture { donor =>
      val target = settings(donor)
      begin(target, resolution(target)).unsafeRunSync()
      resolution(target)
    }
    val target = settings(f)
    assertEquals(code(begin(target, other)), "conflict")
    assertEquals(f.collections, Set.empty[String])
  }}

  test("a new deployment: observe, declared bootstrap, ingest and publish, close, keep and reopen") { timed("new deployment") { f =>
    import PiecesPreparationContract.{Owner, request, rows}
    val target = settings(f)
    assertEquals(f.collections, Set.empty[String])
    assertEquals(observe(target), Standing.New)
    assertEquals(f.collections, Set.empty[String], "observation makes nothing")
    val resolved = resolution(target)
    val input = request(1, None, 0)
    val lines = ListBuffer.empty[String]
    val (witness, received, pins, preparedNames) = MongoDeclaredBootstrap.start(target, resolved, line => { lines += line; () }).use { ready =>
      IO.blocking {
        val storage = ready.storage
        val preparedNames = f.collections
        val received = storage.ingest(Owner, input)
        val claim = storage.claim(Set(target.config.profile), ClaimScope.Owner(Owner), 300).get
        assert(storage.publishProblems(claim, rows(claim, 1, List(1.0, 0.0, 0.0))))
        (ready.witness, received, pinsOf(storage, received.sessionId), preparedNames)
      }
    }.unsafeRunSync()
    assert(held.subsetOf(preparedNames), "the joined start prepared both held journals")
    val lazily = f.collections -- preparedNames
    println(s"MongoDB declared bootstrap: collections first made by ingest and publication: ${lazily.toVector.sorted}")
    assertEquals(lazily.intersect(held), Set.empty[String], "first work made no held collection")
    val runtime = f.store()
    assertEquals(runtime.read(ledger.current), Some(witness.adoption))
    val history = runtime.read(unit => MongoManifestHistory.seek(unit, ledger, None, 10, MongoStore.DocumentBytes.toLong))
    assertEquals(history.rows.map(_.ordinal), Vector(witness.ordinal), "one initial occurrence")
    assertEquals(observe(target), Standing.Joined)
    val after = image(f)
    val keep = resolution(target)
    val (reopened, reopenedPins) = MongoSearchReady.reopen(target, keep).use(ready =>
      IO.blocking(ready.witness -> pinsOf(ready.storage, received.sessionId))).unsafeRunSync()
    assertEquals(reopened, witness)
    assertEquals(reopenedPins, pins)
    assertEquals(runtime.read(unit => Receipts.get(unit, received.sessionId, input.requestId).map(_.receipt)), Some(received))
    assertEquals(image(f), after, "the strict reopen wrote nothing")
    assertEquals(standingOf(begin(target, keep)), Standing.Joined)
    assertEquals(image(f), after, "the refused second bootstrap wrote nothing")
  }}

  private def pinsOf(storage: MongoStorage, session: UUID) = storage.searchUnits.get.readForFill { (_, _, pieces, heads) =>
    (pieces.manifestHead(session.toString).get, heads.manifestHead(session.toString).get)
  }

  test("the first held work after a declared bootstrap needs no fixture preparation") { timed("held work") { f =>
    import PiecesPreparationContract.{Owner, request, rows}
    val older = settings(f, MongoHeldFixture.config)
    val id = MongoDeclaredBootstrap.start(older, resolution(older), _ => ()).use { ready => IO.blocking {
      val storage = ready.storage
      val received = storage.ingest(Owner, request(1, None, 0))
      val claim = storage.claim(Set(older.config.profile), ClaimScope.Owner(Owner), 300).get
      assert(storage.publishProblems(claim, rows(claim, 1, MongoHeldFixture.vector)))
      received.sessionId
    }}.unsafeRunSync()
    assert(held.subsetOf(f.collections), "the bootstrap prepared both held journals")
    val newer = settings(f, MongoHeldFixture.newer)
    MongoSearchReady.start(newer, resolution(newer), _ => ()).use(_ => IO.unit).unsafeRunSync()
    val before = f.collections
    val keep = resolution(newer)
    MongoSearchReady.reopen(newer, keep).use { ready => IO.blocking {
      val proof = new MongoHeldPiecesProof(ready.storage, MongoHeldFixture.catalog, keep).producer
      var outcome = proof.open(id)
      assert(outcome != HeldPiecesProof.Outcome.Absent && outcome != HeldPiecesProof.Outcome.SameSpace, s"no held work: $outcome")
      var steps = 0
      while (outcome.isInstanceOf[HeldPiecesProof.Outcome.More] && steps < 128) {
        val HeldPiecesProof.Outcome.More(at) = outcome: @unchecked
        outcome = proof.advance(at, MongoHeldFixture.width)
        steps += 1
      }
      println(s"MongoDB declared bootstrap: first held proof ended $outcome after $steps steps")
      assert(ready.storage.reading(unit => new MongoHeldPiecesJournal.Rows(unit, id).get()).nonEmpty, "the proof's journal row was written")
    }}.unsafeRunSync()
    assertEquals(f.collections, before, "the first held work made no collection")
  }}

  test("a reservation that wins before the first unit keeps its standing, and the bootstrap fails transfer-reserved") {
    timed("reservation before the unit") { f =>
      prepared(f)
      val target = settings(f)
      val resolved = resolution(target)
      val won = new AtomicReference[Option[(TargetStanding, Image)]](None)
      val hooks = Hooks(observed = () => {
        val standing = MongoTransferProtocolTest.reserveOnly(f.db).unsafeRunSync()
        won.set(Some(standing -> image(f)))
      })
      assertEquals(code(begin(target, resolved, hooks)), "transfer-reserved")
      val (standing, reserved) = won.get().get
      assertEquals(MongoTransferProtocolTest.open(f.db).use(_.standing()).unsafeRunSync(), standing)
      assertEquals(image(f), reserved, "nothing of the bootstrap was made over the reservation")
      assertEquals(observe(target), Standing.Transfer(Some(MongoTransferJournal.Mode.Reserved)))
    }
  }

  test("a reservation that commits inside the first unit wins: the unit fails conflict-with-writer and leaves only DDL") {
    timed("reservation inside the unit") { f =>
      prepared(f)
      val target = settings(f)
      val resolved = resolution(target)
      val won = new AtomicReference[Option[(TargetStanding, Image)]](None)
      val seam = new Recording(before = (n, _) => if (n == 1) {
        val standing = MongoTransferProtocolTest.reserveOnly(f.db).unsafeRunSync()
        won.set(Some(standing -> image(f)))
      })
      val error = failure(begin(target, resolved, seam = seam))
      assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.ConflictWithWriter))
      val (standing, reserved) = won.get().get
      assertEquals(MongoTransferProtocolTest.open(f.db).use(_.standing()).unsafeRunSync(), standing)
      assertEquals(image(f), reserved, "the unit left no row, and the catalogue it made stays as the reservation found it")
      assert(Catalogue.all.map(_.name).forall(f.collections), "the DDL before the unit was made")
    }
  }

  test("a writer that wins between the observation and the first unit is seen by that unit: refused as Moved, no declaration written") {
    timed("moved head") { f =>
      prepared(f)
      val target = settings(f)
      val resolved = resolution(target)
      // A row of a collection that no transfer owns, so that the lifecycle's guard lets the unit begin.
      val rival = Hooks(observed = () => prepared(f).write { unit =>
        unit.admit(1L, 2L)
        Targets.collection.in(unit).put(Doc("_id" -> Doc.text("stray")))
      })
      assertEquals(standingOf(begin(target, resolved, rival)), Standing.Unsafe(Reason.Moved))
      assertEquals(f.db.rows(Targets.collection.name).map(_.getString("_id").getValue), Vector("stray"))
      assertEquals(f.db.rows(Layout.collection.name), Vector.empty[BsonDocument], "no layout: the unit that found the moved head wrote nothing")
      assertEquals(observe(target), Standing.Unsafe(Reason.Unlaid))
    }
  }

  test("an ordinary bootstrap that wins before the importer's deciding writer leaves the importer a refusal") {
    timed("importer loses") { f =>
      prepared(f)
      val target = settings(f)
      val resolved = resolution(target)
      val seam = new MongoTransfer.Seam {
        override def after(step: MongoTransfer.Step): Unit = if (step == MongoTransfer.Step.AdmissionInventory) {
          begin(target, resolved).unsafeRunSync(); ()
        }
      }
      val refused = failure(MongoTransferProtocolTest.reserveOnly(f.db, seam))
      assertEquals(refused match { case error: TransferFailure => Some(error.code); case _ => None }, Some(Refusal.TargetChanged))
      assertEquals(observe(target), Standing.Joined)
      val keep = resolution(target)
      MongoSearchReady.reopen(target, keep).use(ready => IO.pure(ready.witness)).unsafeRunSync()
    }
  }

  test("an attempt interrupted inside its first unit leaves the DDL and nothing else, and is re-entered") {
    timed("interrupted before the first unit") { f =>
      val target = settings(f)
      val resolved = resolution(target)
      val seam = new Recording(before = (_, _) => throw new Interrupted)
      assert(failure(begin(target, resolved, seam = seam)).isInstanceOf[Interrupted])
      val bare = Catalogue.all.map(_.name).toSet
      assert(bare.subsetOf(f.collections), "every bare collection exists")
      assert(f.collections.forall(name => name == Runtime || f.db.rows(name).isEmpty), "no row, so no layout, user, target, adoption or receipt")
      assertEquals(f.db.rows(Runtime).map(_.getInt64("n").getValue), Vector(0L))
      assertEquals(observe(target), Standing.Prepared)
      val witness = begin(target, resolved).unsafeRunSync()
      assertEquals(observe(target), Standing.Joined)
      assertEquals(MongoSearchReady.reopen(target, resolution(target)).use(ready => IO.pure(ready.witness)).unsafeRunSync(), witness)
    }
  }

  test("a partially prepared catalogue is completed by the bootstrap without touching what exists") {
    timed("partial catalogue") { f =>
      catalogue(f.store(), 6)
      val target = settings(f)
      val resolved = resolution(target)
      assertEquals(observe(target), Standing.Prepared)
      val witness = begin(target, resolved).unsafeRunSync()
      assertEquals(MongoSearchReady.reopen(target, resolution(target)).use(ready => IO.pure(ready.witness)).unsafeRunSync(), witness)
    }
  }

  test("an attempt interrupted between its two units is a bare archive: refused, and finished by the joined-only entrance") {
    timed("interrupted between units") { f =>
      val target = settings(f)
      val resolved = resolution(target)
      val hooks = Hooks(laid = () => throw new Interrupted)
      assert(failure(begin(target, resolved, hooks)).isInstanceOf[Interrupted])
      assertEquals(observe(target), Standing.Bare)
      assert(f.db.rows(Users.collection.name).nonEmpty, "the declaration is durable")
      assertEquals(MongoSearchStartup.saved(f.store()).adoption, None, "no adoption")
      val bare = image(f)
      assertEquals(standingOf(begin(target, resolved)), Standing.Bare)
      assertEquals(image(f), bare, "the refusal changed nothing")
      val witness = MongoSearchReady.start(target, resolved, _ => ()).use(ready => IO.pure(ready.witness)).unsafeRunSync()
      assertEquals(observe(target), Standing.Joined)
      assertEquals(MongoSearchReady.reopen(target, resolution(target)).use(ready => IO.pure(ready.witness)).unsafeRunSync(), witness)
    }
  }

  test("an ordinary start that wins between the two units makes the old resolution conflict, though a later adoption returns its manifest") {
    timed("competing start") { f =>
      val target = settings(f)
      val resolved = resolution(target)
      val declared = EmbeddingResolution.declared(config, None).manifest
      val rival = EmbeddingResolution.declared(config.copy(embedding = config.embedding.copy(revision = "other-space")), None).manifest
      val competing = f.store()
      val hooks = Hooks(laid = () => {
        MongoSearchReady.start(target, resolution(target), _ => ()).use(_ => IO.unit).unsafeRunSync()
        competing.write(unit => ledger.on(unit).adopt(rival, ManifestSource.Declared, unit.now))
        competing.write(unit => ledger.on(unit).adopt(declared, ManifestSource.Declared, unit.now))
        ()
      })
      assertEquals(code(begin(target, resolved, hooks)), "conflict")
      assertEquals(observe(target), Standing.Joined, "the winning start installed; ours wrote no receipt or adoption")
      val won = image(f)
      assertEquals(code(MongoSearchReady.reopen(target, resolved).use(_ => IO.unit)), "config", "the old resolution does not name this occurrence")
      val fresh = resolution(target)
      assertEquals(code(MongoSearchReady.reopen(target, fresh).use(_ => IO.unit)), "config", "the returned adoption is not what the receipt names")
      assertEquals(image(f), won)
      val witness = MongoSearchReady.start(target, fresh, _ => ()).use(ready => IO.pure(ready.witness)).unsafeRunSync()
      val history = competing.read(unit => MongoManifestHistory.seek(unit, ledger, None, 10, MongoStore.DocumentBytes.toLong)).rows.map(_.ordinal)
      assertEquals(history.size, 3, "the winning start's adoption, the rival and the return")
      assertEquals(Some(witness.ordinal), history.lastOption)
      assertEquals(MongoSearchReady.reopen(target, fresh).use(ready => IO.pure(ready.witness)).unsafeRunSync(), witness)
    }
  }

  test("an attempt interrupted inside its second unit leaves the joined DDL and no receipt, and the joined-only entrance finishes it") {
    timed("interrupted in the second unit") { f =>
      val target = settings(f)
      val resolved = resolution(target)
      val seam = new Recording(before = (n, _) => if (n == 2) throw new Interrupted)
      assert(failure(begin(target, resolved, seam = seam)).isInstanceOf[Interrupted])
      assert(held.subsetOf(f.collections), "the joined DDL was made")
      assertEquals(observe(target), Standing.Bare)
      assertEquals(MongoSearchStartup.saved(f.store()).adoption, None)
      val witness = MongoSearchReady.start(target, resolved, _ => ()).use(ready => IO.pure(ready.witness)).unsafeRunSync()
      assertEquals(MongoSearchReady.reopen(target, resolution(target)).use(ready => IO.pure(ready.witness)).unsafeRunSync(), witness)
    }
  }

  test("an attempt that committed and lost its answer is a joined archive: refused, and reopened strictly") {
    timed("lost answer") { f =>
      val target = settings(f)
      val resolved = resolution(target)
      val seam = new Recording(installed = n => if (n == 2) throw new Interrupted)
      assert(failure(begin(target, resolved, seam = seam)).isInstanceOf[Interrupted])
      assertEquals(observe(target), Standing.Joined)
      val joined = image(f)
      assertEquals(standingOf(begin(target, resolved)), Standing.Joined)
      val witness = MongoSearchReady.reopen(target, resolution(target)).use(ready => IO.pure(ready.witness)).unsafeRunSync()
      assertEquals(f.store().read(ledger.current), Some(witness.adoption))
      assertEquals(image(f), joined)
    }
  }

  private final case class Measured(units: Vector[Long], ddl: Long, whole: Long, bare: Map[String, Set[BsonDocument]],
      full: Map[String, Set[BsonDocument]], indexes: Map[String, Int])
  /** One bootstrap in a database of its own under the given bounds: what it measured, or why it failed. */
  private def attempt(limits: Limits, configured: Config = config): Either[Throwable, Measured] = MongoFixture { f =>
    val target = settings(f, configured, limits)
    val resolved = resolution(target)
    val seam = new Recording()
    var observedAt = 0L
    var bare = Map.empty[String, Set[BsonDocument]]
    val hooks = Hooks(observed = () => observedAt = System.nanoTime(), laid = () => bare = rowsOf(f))
    val begun = System.nanoTime()
    try {
      begin(target, resolved, hooks, seam).unsafeRunSync()
      val whole = (System.nanoTime() - begun) / 1000000L
      Right(Measured(seam.millis, (seam.starts.head - observedAt) / 1000000L, whole, bare, rowsOf(f),
        f.collections.iterator.map(name => name -> f.indexes(name).size).toMap))
    } catch { case NonFatal(error) => Left(error) }
  }
  private def fits(limits: Limits): Boolean = attempt(limits) match {
    case Right(_) => true
    case Left(error) if StorageFailure.classOf(error).contains(StorageFailureClass.UnitTooLarge) => false
    case Left(error) => throw error
  }
  private def cost(rows: Map[String, Set[BsonDocument]], indexes: Map[String, Int]): (Int, Int, Long) = {
    val live = rows.filter((name, _) => name != Runtime)
    (live.valuesIterator.map(_.size).sum, live.iterator.map((name, found) => (1 + indexes(name)) * found.size).sum,
      live.valuesIterator.flatten.map(row => ContentRows.size(row).toLong).sum)
  }
  /** The least bound from which `fits` holds, searched from the measured count in single steps. */
  private def smallest(start: Int)(fits: Int => Boolean): Int = {
    var bound = math.max(start, 1)
    var steps = 0
    if (fits(bound)) while (bound > 1 && fits(bound - 1)) { bound -= 1; steps += 1; assert(steps < 16, "the measured count is far from the bound") }
    else while (!fits(bound)) { bound += 1; steps += 1; assert(steps < 16, "the measured count is far from the bound") }
    bound
  }

  test("the declared bootstrap fits the bound its own envelope measures and refuses whole one document below") {
    val started = System.nanoTime()
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val production = Limits.production.unit
    val first = attempt(Limits.production).fold(error => throw error, identity)
    val (bareDocuments, bareEntries, bareBytes) = cost(first.bare, first.indexes)
    val joinedRows = first.full.map((name, rows) => name -> (rows -- first.bare.getOrElse(name, Set.empty)))
    val (joinedDocuments, joinedEntries, joinedBytes) = cost(joinedRows, first.indexes)
    println(s"MongoDB declared bootstrap envelope (${config.users.size} declared users, no sessions): bare unit $bareDocuments documents / " +
      s"$bareEntries index entries / $bareBytes BSON bytes; joined unit $joinedDocuments documents / $joinedEntries index entries / $joinedBytes BSON bytes; " +
      s"units ${first.units.mkString("/")} ms, all DDL statements together ${first.ddl} ms, whole ${first.whole} ms")
    val more = 5
    val extra = config.copy(users = config.users ++ (1 to more).map(i => config.users.head.copy(id = s"extra$i", login = s"extra$i")))
    val grown = attempt(Limits.production, extra).fold(error => throw error, identity)
    val (grownDocuments, grownEntries, _) = cost(grown.bare, grown.indexes)
    val perUserDocuments = (grownDocuments - bareDocuments) / more
    val perUserEntries = (grownEntries - bareEntries) / more
    println(s"MongoDB declared bootstrap per declared user: $perUserDocuments documents, $perUserEntries index entries in the bare unit; " +
      s"production's ${production.documents} documents / ${production.indexEntries} entries would hold about " +
      s"${math.min((production.documents - bareDocuments) / perUserDocuments + config.users.size, (production.indexEntries - bareEntries) / perUserEntries + config.users.size)} declared users (extrapolated, not carried)")
    val documents = smallest(math.max(bareDocuments, joinedDocuments))(d => fits(Limits.production.copy(unit = UnitBounds(d, production.indexEntries))))
    val entries = smallest(math.max(bareEntries, joinedEntries))(e => fits(Limits.production.copy(unit = UnitBounds(production.documents, e))))
    val edge = Limits.production.copy(unit = UnitBounds(documents, entries))
    val fitted = attempt(edge).fold(error => throw error, identity)
    println(s"MongoDB declared bootstrap fits $documents documents and $entries index entries a unit (the product's own count); " +
      s"units ${fitted.units.mkString("/")} ms, all DDL statements together ${fitted.ddl} ms, whole ${fitted.whole} ms")
    MongoFixture { f =>
      val target = settings(f, config, Limits.production.copy(unit = UnitBounds(documents - 1, entries)))
      val resolved = resolution(target)
      val error = failure(begin(target, resolved))
      assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
      val after = observe(target)
      val rowsAfter = rowsOf(f)
      assertEquals(MongoSearchStartup.saved(f.store()).adoption, None, "no adoption")
      assert(!rowsAfter.getOrElse(Layout.collection.name, Set.empty).exists(_.getString("_id").getValue == "chronicle-search-installation"), "no receipt")
      after match {
        case Standing.Prepared =>
          assert(rowsAfter.iterator.forall((name, rows) => name == Runtime || rows.isEmpty), "DDL only: no declaration")
          println("MongoDB declared bootstrap over-budget after-image: DDL only (head 0, no layout, user, target, adoption or receipt)")
        case Standing.Bare =>
          assertEquals(rowsAfter.getOrElse(Users.collection.name, Set.empty).size, config.users.size, "the declaration committed")
          println("MongoDB declared bootstrap over-budget after-image: DDL and the durable bare declaration; no adoption or receipt")
        case other => fail(s"unexpected after-image $other")
      }
      if (after == Standing.Prepared) {
        val whole = settings(f)
        begin(whole, resolution(whole)).unsafeRunSync()
        assertEquals(observe(whole), Standing.Joined)
      }
    }
    println(f"MongoDB declared bootstrap envelope case: ${(System.nanoTime() - started) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }
}
