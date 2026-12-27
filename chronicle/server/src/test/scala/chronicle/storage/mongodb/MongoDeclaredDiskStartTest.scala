package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.plugins.StoreLaunch.Command
import chronicle.storage.files.{ByteFailure, DiskByteFixture, FileLayout, RootBinding}
import chronicle.storage.mongodb.MongoDeclaredBootstrap.{Hooks, Reason, Refused, Standing}
import chronicle.storage.transfer.{FreezeId, FreezeRequest, StoreMigration, TransferFailure, Fixtures as TransferFixtures}
import com.mongodb.client.MongoClients
import java.lang.management.ManagementFactory
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import org.bson.{BsonDocument, BsonInt32}
import ponygirls.mongodb.{Doc, ServerSuite, WriteUnit}
import ponygirls.retrieval.ManifestSource
import ponygirls.retrieval.mongodb.{MongoManifestHistory, MongoManifestLedger}
import ponygirls.runtime.StartFailure.unstage
import scala.jdk.CollectionConverters.*
import scala.util.Using
import scala.util.control.NonFatal

/** The declared launcher (`MongoDeclaredBootstrap.launch`) on a database placement and on a file root: the standing it
  * finds, the one route it takes, what each interruption leaves and how it is re-entered or refused. */
final class MongoDeclaredDiskStartTest extends munit.FunSuite {
  import MongoSelectedFixture.{command, directory, disk, file, serve}
  private val base = Fixtures.config()
  private val Runtime = "ponygirls_store"
  private val Profile = "system.profile"
  private val ledger = new MongoManifestLedger(EmbeddingLedger.namespace)
  private final class Interrupted extends RuntimeException("interrupted")
  private val private0700 = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))

  private def limited(limits: Limits) = ServerSuite.Limits.copy(unitDocuments = limits.unit.documents, unitIndexEntries = limits.unit.indexEntries)
  private def onDisk(f: MongoFixture, root: DiskByteFixture.Root, configured: Config = base, limits: Limits = Limits.production) =
    MongoSearchReady.Settings(f.db.endpoint, configured, limited(limits), limits, MongoSearchReady.Placement.Disk(root.path))
  private def native(target: MongoSearchReady.Settings) = target.copy(placement = MongoSearchReady.Placement.Native)
  private def resolution(target: MongoSearchReady.Settings): MongoSearchStartup.Resolved = {
    val saved = MongoSearchReady.saved(target.endpoint, target.runtime).unsafeRunSync()
    saved.resolve(EmbeddingResolution.declared(target.config, saved.adoption))
  }
  private def diskAccess(root: DiskByteFixture.Root): MongoSearchReady.DiskAccess = {
    def at(path: Path) = DiskByteFixture.Root(root.base, path)
    MongoSearchReady.DiskAccess((path, archive) => at(path).reserve(archive), (path, binding) => at(path).checkAdoptable(binding),
      (path, binding) => at(path).adopt(binding), (path, binding) => at(path).open(binding))
  }
  private def launching(target: MongoSearchReady.Settings, root: DiskByteFixture.Root, resolved: MongoSearchStartup.Resolved,
      declared: Boolean = true, hooks: Hooks = Hooks.none, seam: UnitSeam = UnitSeam.none, after: IO[Unit] = IO.unit,
      access: Option[MongoSearchReady.DiskAccess] = None) =
    MongoDeclaredBootstrap.launchWith(target, resolved, declared, _ => (), hooks, seam, after, access.getOrElse(diskAccess(root)))
  private def launch(target: MongoSearchReady.Settings, root: DiskByteFixture.Root, resolved: MongoSearchStartup.Resolved,
      declared: Boolean = true, hooks: Hooks = Hooks.none, seam: UnitSeam = UnitSeam.none, after: IO[Unit] = IO.unit,
      access: Option[MongoSearchReady.DiskAccess] = None): IO[MongoSearchStartup.Witness] =
    launching(target, root, resolved, declared, hooks, seam, after, access).use(ready => IO.pure(ready.witness))
  private def standing(target: MongoSearchReady.Settings): Standing =
    MongoDeclaredBootstrap.observe(target.endpoint, target.runtime, disk = true).unsafeRunSync()
  private def nativeStanding(target: MongoSearchReady.Settings): Standing =
    MongoDeclaredBootstrap.observe(target.endpoint, target.runtime).unsafeRunSync()
  private def failure(run: IO[?]): Throwable = run.attempt.unsafeRunSync() match {
    case Left(error) => error
    case Right(value) => fail(s"expected a refusal, got $value")
  }
  private def refusedAs(run: IO[?]): Standing = failure(run) match {
    case refused: Refused => refused.standing
    case other => fail(s"expected a typed refusal of the launcher, got $other")
  }
  /** A placement that is not the archive's is refused by the code that the joined start always answered; every other
    * standing by the launcher's own typed refusal. */
  private def refusedBy(run: IO[?], expected: Standing): Unit = expected match {
    case Standing.Unsafe(Reason.Placement) => assertEquals(code(run), "file-placement")
    case other => assertEquals(refusedAs(run), other)
  }
  private def code(run: IO[?]): String = failure(run) match {
    case error: DomainError => error.code
    case other => fail(s"expected a domain refusal, got $other")
  }
  private def timed(name: String)(run: MongoFixture => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture(run) finally
      println(f"MongoDB declared disk start $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  private type Image = (Set[String], Map[String, Set[BsonDocument]])
  private def image(f: MongoFixture): Image = f.collections -> f.collections.iterator.map(name => name -> f.db.rows(name).toSet).toMap
  private def diskImage(root: Path): Map[String, Vector[Byte]] = Using.resource(Files.walk(root)) { walk =>
    walk.iterator().asScala.filterNot(_ == root).map { file =>
      root.relativize(file).toString -> (if (Files.isRegularFile(file)) Files.readAllBytes(file).toVector else Vector.empty[Byte])
    }.toMap
  }
  private val NoFiles = Map.empty[String, Vector[Byte]]
  private def history(f: MongoFixture): Vector[Long] =
    f.store().read(unit => MongoManifestHistory.seek(unit, ledger, None, 10, ponygirls.mongodb.MongoStore.DocumentBytes.toLong)).rows.map(_.ordinal)
  private def bindingOf(f: MongoFixture): Option[RootBinding] = f.store().read(MongoFilePlacement.binding)
  private def raws(ready: MongoSearchReady, id: UUID) = ready.storage.raws(4096).raw(PiecesPreparationContract.Owner, id, None).files.map(_.content)

  /** The root moved away and an empty one made at its path: another inode, never to be attached. */
  private def replaced(root: DiskByteFixture.Root)(check: => Unit): Unit = {
    val original = Files.move(root.path, root.base.resolve("original"))
    Files.createDirectory(root.path, private0700)
    try check finally {
      Files.delete(root.path)
      Files.move(original, root.path)
    }
  }

  test("a new database is declared and bound on a file root; the bytes read back after reopening, and an unchanged or changed restart keeps its occurrence") {
    timed("fresh install and restarts") { f => DiskByteFixture.unbound { root =>
      import PiecesPreparationContract.{Owner, request}
      val target = onDisk(f, root)
      assertEquals(f.collections, Set.empty[String])
      assertEquals(standing(target), Standing.New)
      val offered = request(1, None, 0)
      val expected = offered.files.map(_.content)
      assert(expected.exists(_.nonEmpty))
      val (id, witness, firstRaw) = launching(target, root, resolution(target)).use { ready => IO.blocking {
        val id = ready.storage.ingest(Owner, offered).sessionId
        (id, ready.witness, raws(ready, id))
      }}.unsafeRunSync()
      assertEquals(firstRaw, expected)
      assert(f.db.rows(MongoExtentRows.Objects.name).nonEmpty, "the bytes are objects of the root")
      assert(f.db.rows(RawStrides.collection.name).isEmpty, "no native byte")
      val binding = bindingOf(f).get
      assertEquals(standing(target), Standing.Joined)
      assertEquals(nativeStanding(target), Standing.Unsafe(Reason.Placement), "the same archive under a native selection is another placement")
      assertEquals(history(f), Vector(witness.ordinal))
      val keep = resolution(target)
      MongoSearchReady.reopenWith(target, keep, diskAccess(root)).use(ready => IO.blocking {
        assertEquals(ready.witness, witness)
        assertEquals(raws(ready, id), expected)
      }).unsafeRunSync()
      val joined = image(f)
      assertEquals(launch(target, root, keep).unsafeRunSync(), witness, "the ordinary restart keeps the occurrence")
      assertEquals(history(f), Vector(witness.ordinal))
      assertEquals(f.db.rows(Layout.collection.name).toSet, joined._2(Layout.collection.name))
      assertEquals(bindingOf(f), Some(binding))
      val extra = base.copy(users = base.users :+ base.users.head.copy(id = "extra", login = "extra"))
      val wider = onDisk(f, root, extra)
      val (widerWitness, widerRaw) = launching(wider, root, resolution(wider)).use(ready => IO.blocking((ready.witness, raws(ready, id)))).unsafeRunSync()
      assertEquals(widerWitness, witness)
      assertEquals(widerRaw, expected)
      assertEquals(f.db.rows(Users.collection.name).size, joined._2(Users.collection.name).size + 1, "a changed declaration is reconciled by the restart")
      assertEquals(history(f), Vector(witness.ordinal))
      Using.resource(root.openExclusive(binding))(_ => ())
    }}
  }

  test("an interruption at each boundary leaves its residue, which a start with the original root re-enters and one with another inode refuses") {
    timed("interruptions and re-entry") { f => DiskByteFixture.unbound { root =>
      val target = onDisk(f, root)
      val resolved = resolution(target)
      val marker = root.path.resolve(FileLayout.Marker)
      // 1. After the bare declaration: laid out, no binding, no adoption, nothing on the root.
      assert(failure(launch(target, root, resolved, hooks = Hooks(laid = () => throw new Interrupted))).isInstanceOf[Interrupted])
      assertEquals(standing(target), Standing.Bare)
      assertEquals(nativeStanding(target), Standing.Bare)
      assert(f.db.rows(Users.collection.name).nonEmpty, "the declaration is durable")
      assertEquals(bindingOf(f), None)
      assertEquals(MongoSearchStartup.saved(f.store()).adoption, None)
      assertEquals(diskImage(root.path), NoFiles)
      // 2. After the binding reservation: the binding is durable, the root is untouched.
      assert(failure(launch(target, root, resolved, after = IO.raiseError(new Interrupted))).isInstanceOf[Interrupted])
      assertEquals(standing(target), Standing.Reserved)
      assertEquals(nativeStanding(target), Standing.Unsafe(Reason.Placement), "a reserved root is not a native archive")
      val binding = bindingOf(f).get
      assertEquals(diskImage(root.path), NoFiles)
      val reserved = image(f)
      replaced(root) {
        val empty = diskImage(root.path)
        assert(failure(launch(target, root, resolved)).isInstanceOf[ByteFailure.Binding])
        assertEquals(image(f), reserved)
        assertEquals(diskImage(root.path), empty)
        assert(!Files.exists(marker))
      }
      // 3. After the adoption of the root: the marker is linked, the archive still has no receipt.
      val adopting = diskAccess(root)
      val interrupted = adopting.copy(adopt = (path, binding) => { adopting.adopt(path, binding); throw new Interrupted })
      assert(failure(launch(target, root, resolved, access = Some(interrupted))).isInstanceOf[Interrupted])
      assert(Files.exists(marker))
      assertEquals(standing(target), Standing.Reserved)
      assertEquals(image(f), reserved)
      val adopted = diskImage(root.path)
      replaced(root) {
        val empty = diskImage(root.path)
        assert(failure(launch(target, root, resolved)).isInstanceOf[ByteFailure.Binding])
        assertEquals(image(f), reserved)
        assertEquals(diskImage(root.path), empty)
      }
      assertEquals(diskImage(root.path), adopted)
      // 4. The joined unit committed and its answer was lost: joined, and an ordinary restart.
      val lost = new UnitSeam {
        def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
        def left(name: String): Unit = ()
        def part(part: StagedPart): Unit = ()
        override def archiveInstalled(): Unit = throw new Interrupted
      }
      assert(failure(launch(target, root, resolved, seam = lost)).isInstanceOf[Interrupted])
      assertEquals(standing(target), Standing.Joined)
      assertEquals(bindingOf(f), Some(binding))
      val keep = resolution(target)
      val witness = launch(target, root, keep).unsafeRunSync()
      assertEquals(MongoSearchReady.reopenWith(target, keep, diskAccess(root)).use(ready => IO.pure(ready.witness)).unsafeRunSync(), witness)
      assertEquals(history(f), Vector(witness.ordinal))
      Using.resource(root.openExclusive(binding))(_ => ())
    }}
  }

  test("a root that cannot take a first binding is refused before anything is made, and a reported identity cannot start a new archive") {
    timed("ineligible roots") { f => DiskByteFixture.unbound { root =>
      val target = onDisk(f, root)
      val resolved = resolution(target)
      def untouched(): Unit = {
        assertEquals(f.collections, Set.empty[String])
        assertEquals(standing(target), Standing.New)
      }
      Files.writeString(root.path.resolve("stray"), "not a Chronicle file")
      val foreign = diskImage(root.path)
      assert(failure(launch(target, root, resolved)).isInstanceOf[ByteFailure.Binding])
      untouched()
      assertEquals(diskImage(root.path), foreign)
      Files.delete(root.path.resolve("stray"))
      DiskByteFixture.bound { (adopted, _) =>
        val other = onDisk(f, adopted)
        val before = diskImage(adopted.path)
        assert(failure(launch(other, adopted, resolution(other))).isInstanceOf[ByteFailure.Binding], "another archive's root")
        untouched()
        assertEquals(diskImage(adopted.path), before)
      }
      val absent = DiskByteFixture.Root(root.base, root.base.resolve("absent"))
      assert(failure(launch(onDisk(f, absent), absent, resolved)).isInstanceOf[ByteFailure])
      assert(!Files.exists(absent.path))
      untouched()
      assertEquals(refusedAs(launch(target, root, resolved, declared = false)), Standing.Unsafe(Reason.Identity))
      untouched()
      assertEquals(diskImage(root.path), NoFiles)
    }}
  }

  private def refusal(name: String, expected: Standing, alsoNative: Boolean = false)(plant: (MongoFixture, DiskByteFixture.Root) => Unit): Unit =
    test(s"a database that is $name is refused as $expected by the disk selection, and nothing is made") { timed(name) { f => DiskByteFixture.unbound { root =>
      val target = onDisk(f, root)
      // Made before the plant: a transfer's reservation refuses the observation that makes a resolution. The
      // standing is judged before the resolution is looked at, so one that went stale is never reached.
      val resolved = resolution(target)
      plant(f, root)
      val before = image(f)
      val files = diskImage(root.path)
      assertEquals(standing(target), expected)
      refusedBy(launch(target, root, resolved), expected)
      assertEquals(image(f), before)
      assertEquals(diskImage(root.path), files)
      if (alsoNative) {
        assertEquals(nativeStanding(target), expected)
        refusedBy(MongoDeclaredBootstrap.launch(native(target), resolved, declared = true, _ => ()).use(ready => IO.pure(ready.witness)), expected)
        assertEquals(image(f), before)
      }
    }}}

  private def install(f: MongoFixture, root: DiskByteFixture.Root): Unit = {
    val target = onDisk(f, root)
    launch(target, root, resolution(target)).unsafeRunSync()
    ()
  }
  private def dropped(f: MongoFixture, collection: String): Unit =
    Using.resource(MongoClients.create(f.db.server.uri))(client => client.getDatabase(f.db.name).getCollection(collection).drop())

  refusal("a native joined archive", Standing.Unsafe(Reason.Placement)) { (f, _) =>
    val target = MongoSearchReady.Settings(f.db.endpoint, base, ServerSuite.Limits, Limits.production, MongoSearchReady.Placement.Native)
    MongoDeclaredBootstrap.launch(target, resolution(target), declared = true, _ => ()).use(_ => IO.unit).unsafeRunSync()
  }
  refusal("a bare archive that holds native bytes", Standing.Unsafe(Reason.Placement)) { (f, _) =>
    f.storage(base).start(ArchiveDeclaration.of(base, IndexProfileCatalog.current(base)), _ => ())
    f.storage(base).ingest(PiecesPreparationContract.Owner, PiecesPreparationContract.request(1, None, 0))
    ()
  }
  refusal("an installed file archive whose binding was removed", Standing.Unsafe(Reason.Placement), alsoNative = true) { (f, root) =>
    install(f, root)
    f.store().write { unit =>
      unit.admit(1L, 1L)
      assert(unit.in(MongoFilePlacement.bindingRows.name).delete("archive"))
    }
    assertEquals(bindingOf(f), None)
  }
  refusal("an installed file archive whose binding is damaged", Standing.Unsafe(Reason.Placement), alsoNative = true) { (f, root) =>
    install(f, root)
    f.store().write { unit =>
      unit.admit(1L, 1L)
      unit.in(MongoFilePlacement.bindingRows.name).put(Doc("_id" -> Doc.text("archive"), "binding" -> Doc.bytes(Array[Byte](1, 2, 3))))
    }
    intercept[ByteFailure.Binding](f.store().read(MongoFilePlacement.binding))
  }
  test("an installed file archive that the release before laid out is served again, and its start makes the collection that release had not") {
    timed("the release before, on a file root") { f => DiskByteFixture.unbound { root =>
      val identities = "ponygirls_account_identities"
      val target = onDisk(f, root)
      val witness = launch(target, root, resolution(target)).unsafeRunSync()
      dropped(f, identities)
      val names = f.collections
      assertEquals(standing(target), Standing.Joined)
      assertEquals(f.collections, names, "observation makes nothing")
      assertEquals(launch(target, root, resolution(target)).unsafeRunSync(), witness)
      assertEquals(f.collections, names + identities)
    }}
  }

  refusal("an installed file archive whose extent catalogue is incomplete", Standing.Unsafe(Reason.Incomplete)) { (f, root) =>
    install(f, root)
    dropped(f, MongoExtentRows.Objects.name)
    assert(!f.collections(MongoExtentRows.Objects.name))
  }
  refusal("laid out under another layout number", Standing.Unsafe(Reason.LayoutNumber), alsoNative = true) { (f, root) =>
    install(f, root)
    f.store().write { unit =>
      unit.admit(1L, 1L)
      val rows = Layout.collection.in(unit)
      rows.put(rows.get("chronicle").get.clone().append("number", Doc.int(Layout.Number + 1)))
    }
  }
  refusal("reserved by a transfer", Standing.Transfer(Some(MongoTransferJournal.Mode.Reserved)), alsoNative = true) { (f, _) =>
    MongoTransferProtocolTest.reserveOnly(f.db).unsafeRunSync()
    ()
  }
  refusal("a valid completed import", Standing.Transfer(Some(MongoTransferJournal.Mode.Complete)), alsoNative = true) { (f, _) =>
    import MongoTransferProtocolTest.{defaultSeed, open, Single}
    TransferFixtures.memory(defaultSeed, TransferFixtures.Options()).use { pair =>
      open(f.db).use { importer => for {
        id <- importer.targetId
        asked = FreezeRequest(FreezeId(defaultSeed.header.freeze), id, defaultSeed.header.placement)
        done <- new StoreMigration(pair.source, importer, None, defaultSeed.header.archive, asked, Single, IO.pure(false), _ => IO.unit).run
        standing <- importer.standing(Some(asked.id))
      } yield assert(done.isInstanceOf[StoreMigration.Result.Finished], s"$done $standing") }
    }.unsafeRunSync()
  }

  test("a resolution kept across A to B to A cannot start, bind a root, write a receipt or adopt; a reserved archive that a rival wrote to is not a fresh one") {
    timed("stale resolution") { f => DiskByteFixture.unbound { root =>
      val target = onDisk(f, root)
      val declared = EmbeddingResolution.declared(base, None).manifest
      val rival = EmbeddingResolution.declared(base.copy(embedding = base.embedding.copy(revision = "other-space")), None).manifest
      val competing = f.store()
      def around(): Unit = {
        competing.write(unit => ledger.on(unit).adopt(rival, ManifestSource.Declared, unit.now))
        competing.write(unit => ledger.on(unit).adopt(declared, ManifestSource.Declared, unit.now))
        ()
      }
      // A joined archive: the kept resolution is judged against the ledger before anything is bound, written or opened.
      val first = resolution(target)
      val witness = launch(target, root, first).unsafeRunSync()
      assertEquals(standing(target), Standing.Joined)
      val kept = resolution(target)
      around()
      val joined = image(f)
      val files = diskImage(root.path)
      assertEquals(code(launch(target, root, kept)), "conflict")
      assertEquals(image(f), joined)
      assertEquals(diskImage(root.path), files)
      assertEquals(history(f).size, 3, "the rival's two adoptions and the first one")
      assertEquals(witness.ordinal, history(f).head)
      MongoFixture { g => DiskByteFixture.unbound { second =>
        // A reserved archive whose ledger a rival wrote to has retrieval data: no file root is adopted for it.
        val again = onDisk(g, second)
        val stale = resolution(again)
        assert(failure(launch(again, second, stale, after = IO.raiseError(new Interrupted))).isInstanceOf[Interrupted])
        assertEquals(standing(again), Standing.Reserved)
        val rivals = g.store()
        rivals.write(unit => ledger.on(unit).adopt(rival, ManifestSource.Declared, unit.now))
        rivals.write(unit => ledger.on(unit).adopt(declared, ManifestSource.Declared, unit.now))
        val reserved = image(g)
        assertEquals(standing(again), Standing.Unsafe(Reason.Placement))
        refusedBy(launch(again, second, stale), Standing.Unsafe(Reason.Placement))
        refusedBy(launch(again, second, resolution(again)), Standing.Unsafe(Reason.Placement))
        assertEquals(image(g), reserved)
        assertEquals(diskImage(second.path), NoFiles, "the root was not adopted")
      }}
    }}
  }

  test("an importer that reserves first wins and the bootstrap fails; the bootstrap that declares or binds first wins and the importer is refused") {
    timed("competing importer") { f => DiskByteFixture.unbound { root =>
      val target = onDisk(f, root)
      val resolved = resolution(target)
      val won = Hooks(observed = () => { MongoTransferProtocolTest.reserveOnly(f.db).unsafeRunSync(); () })
      assertEquals(code(launch(target, root, resolved, hooks = won)), "transfer-reserved")
      assertEquals(bindingOf(f), None)
      assertEquals(diskImage(root.path), NoFiles)
      assertEquals(standing(target), Standing.Transfer(Some(MongoTransferJournal.Mode.Reserved)))
      assertEquals(refusedAs(launch(target, root, resolved)), Standing.Transfer(Some(MongoTransferJournal.Mode.Reserved)))
      MongoFixture { g => DiskByteFixture.unbound { second =>
        val again = onDisk(g, second)
        val witness = resolution(again)
        assert(failure(launch(again, second, witness, hooks = Hooks(laid = () => throw new Interrupted))).isInstanceOf[Interrupted])
        assertEquals(standing(again), Standing.Bare)
        val bare = image(g)
        intercept[TransferFailure](MongoTransferProtocolTest.reserveOnly(g.db).unsafeRunSync())
        assertEquals(image(g), bare)
        assert(failure(launch(again, second, witness, after = IO.raiseError(new Interrupted))).isInstanceOf[Interrupted])
        val bound = image(g)
        intercept[TransferFailure](MongoTransferProtocolTest.reserveOnly(g.db).unsafeRunSync())
        assertEquals(image(g), bound)
        launch(again, second, witness).unsafeRunSync()
        assertEquals(standing(again), Standing.Joined)
      }}
    }}
  }

  private def profiled[A](f: MongoFixture)(work: => A): (A, Long) = Using.resource(MongoClients.create(f.db.server.uri)) { client =>
    val database = client.getDatabase(f.db.name)
    def level(value: Int): Unit = { database.runCommand(new BsonDocument("profile", new BsonInt32(value))); () }
    database.getCollection("system.profile").drop()
    level(2)
    val answer = try work finally level(0)
    val longest = database.getCollection("system.profile", classOf[BsonDocument]).find().asScala
      .flatMap(row => Option(row.get("millis")).map(_.asNumber.longValue)).maxOption.getOrElse(0L)
    (answer, longest)
  }
  private final class Recording extends UnitSeam {
    var starts = Vector.empty[Long]
    var millis = Vector.empty[Long]
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
    override def archiveInstallation[A](work: WriteUnit => A): WriteUnit => A = unit => { starts :+= System.nanoTime(); work(unit) }
    override def archiveInstalled(): Unit = millis :+= (System.nanoTime() - starts.last) / 1000000L
  }
  private final case class Measured(units: Vector[Long], statement: Long, bare: Map[String, Set[BsonDocument]],
      bound: Map[String, Set[BsonDocument]], full: Map[String, Set[BsonDocument]], indexes: Map[String, Int])
  private def rowsOf(f: MongoFixture) = f.collections.iterator.filterNot(_ == Profile).map(name => name -> f.db.rows(name).toSet).toMap
  /** One installation: the bare declaration first (a hook ends that start, as an interruption would), then the rest,
    * which is where the profiler can run (it makes a collection of its own, which a new database may not hold). */
  private def attempt(limits: Limits): Either[Throwable, Measured] = MongoFixture { f => DiskByteFixture.unbound { root =>
    val target = onDisk(f, root, limits = limits)
    val resolved = resolution(target)
    val first = new Recording
    val second = new Recording
    var bare = Map.empty[String, Set[BsonDocument]]
    var bound = Map.empty[String, Set[BsonDocument]]
    try {
      launch(target, root, resolved, hooks = Hooks(laid = () => { bare = rowsOf(f); throw new Interrupted }), seam = first).attempt.unsafeRunSync() match {
        case Left(_: Interrupted) => ()
        case Left(error) => throw error
        case Right(_) => fail("the declaration was not interrupted")
      }
      val (_, statement) = profiled(f)(launch(target, root, resolved, seam = second, after = IO.blocking { bound = rowsOf(f) }).unsafeRunSync())
      Right(Measured(first.millis ++ second.millis, statement, bare, bound, rowsOf(f),
        f.collections.iterator.filterNot(_ == Profile).map(name => name -> f.indexes(name).size).toMap))
    } catch { case NonFatal(error) => Left(error) }
  }}
  private def cost(rows: Map[String, Set[BsonDocument]], indexes: Map[String, Int]): (Int, Int, Long) = {
    val live = rows.filter((name, _) => name != Runtime)
    (live.valuesIterator.map(_.size).sum, live.iterator.map((name, found) => (1 + indexes(name)) * found.size).sum,
      live.valuesIterator.flatten.map(row => ContentRows.size(row).toLong).sum)
  }

  test("one declared installation on a file root fits the bound its units measure, and one document below refuses whole with its after-image read back") {
    val started = System.nanoTime()
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val production = Limits.production.unit
    val first = attempt(Limits.production).fold(error => throw error, identity)
    def minus(a: Map[String, Set[BsonDocument]], b: Map[String, Set[BsonDocument]]) = a.map((name, rows) => name -> (rows -- b.getOrElse(name, Set.empty)))
    val (bareDocuments, bareEntries, bareBytes) = cost(first.bare, first.indexes)
    val (bindDocuments, bindEntries, bindBytes) = cost(minus(first.bound, first.bare), first.indexes)
    val (joinedDocuments, joinedEntries, joinedBytes) = cost(minus(first.full, first.bound), first.indexes)
    println(s"MongoDB declared disk start (${base.users.size} declared users, no sessions): bare unit $bareDocuments documents / $bareEntries index entries / " +
      s"$bareBytes BSON bytes; binding $bindDocuments / $bindEntries / $bindBytes; joined unit (extent catalogue, receipt and the rest) $joinedDocuments / " +
      s"$joinedEntries / $joinedBytes; units ${first.units.mkString("/")} ms, longest statement after the bare unit ${first.statement} ms")
    val documents = math.max(math.max(bareDocuments, bindDocuments), joinedDocuments)
    val entries = math.max(math.max(bareEntries, bindEntries), joinedEntries)
    val edge = Limits.production.copy(unit = UnitBounds(documents, entries))
    val fitted = attempt(edge).fold(error => throw error, identity)
    println(s"MongoDB declared disk start fits $documents documents and $entries index entries a unit: units ${fitted.units.mkString("/")} ms, longest statement ${fitted.statement} ms")
    assert((fitted.units ++ first.units).forall(_ < 22500L), "a unit under half of MongoDB's 45 s unit")
    assert(math.max(fitted.statement, first.statement) < 10000L, "a statement under half of the 20 s statement")
    MongoFixture { f => DiskByteFixture.unbound { root =>
      val target = onDisk(f, root, limits = Limits.production.copy(unit = UnitBounds(documents - 1, entries)))
      val resolved = resolution(target)
      val error = failure(launch(target, root, resolved))
      assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
      val after = standing(target)
      val rows = rowsOf(f)
      assertEquals(MongoSearchStartup.saved(f.store()).adoption, None, "no adoption")
      assert(!rows.getOrElse(Layout.collection.name, Set.empty).exists(_.getString("_id").getValue == "chronicle-search-installation"), "no receipt")
      assertEquals(bindingOf(f), None, "no binding")
      assertEquals(diskImage(root.path), NoFiles, "nothing on the root")
      assertEquals(after, Standing.Prepared)
      assert(rows.iterator.forall((name, found) => name == Runtime || found.isEmpty), "DDL only: no declaration")
      println("MongoDB declared disk start over-budget after-image: DDL only (head 0, no layout, user, target, binding, adoption or receipt)")
      val whole = onDisk(f, root)
      launch(whole, root, resolution(whole)).unsafeRunSync()
      assertEquals(standing(whole), Standing.Joined)
    }}
    println(f"MongoDB declared disk start envelope case: ${(System.nanoTime() - started) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  test("the selected process starts a fresh file archive, serves it again after a restart, and refuses what it must without repair") {
    timed("selected process") { f => directory { dir =>
      import PiecesPreparationContract.{Owner, request}
      val c = MongoSelectedFixture.config()
      val root = disk(dir, "data")
      val path = file(dir.resolve("disk.json"), f, c, Some(root))
      val nativePath = file(dir.resolve("native.json"), f, c, None)
      val before = image(f)
      def refusedAtStage(run: IO[?], stage: String, rejection: Throwable => Unit): Unit = {
        val (at, _, cause) = unstage(failure(run))
        assertEquals(at, stage)
        rejection(cause)
      }
      // The strict maintenance command never bootstraps: a never-started disk archive answers as a never-started native one.
      refusedAtStage(command(path, Command("search-fill", Nil), _ => fail("reported fill")), "search-fill",
        cause => assertEquals(cause.asInstanceOf[DomainError].code, "migration-required"))
      assertEquals(image(f), before)
      assertEquals(diskImage(root), NoFiles)
      val offered = request(1, None, 0)
      val expected = offered.files.map(_.content)
      val id = serve(path).use(process => IO.blocking(process.root.selected.storage.ingest(Owner, offered).sessionId)).unsafeRunSync()
      val occurrences = history(f)
      assertEquals(occurrences.size, 1)
      serve(path).use(process => IO.blocking(assertEquals(process.root.selected.storage.raws(4096).raw(Owner, id, None).files.map(_.content), expected))).unsafeRunSync()
      assertEquals(history(f), occurrences)
      // The binding of an empty-or-not installed file archive is gone: neither selection repairs it.
      f.store().write { unit =>
        unit.admit(1L, 1L)
        assert(unit.in(MongoFilePlacement.bindingRows.name).delete("archive"))
      }
      val removed = image(f)
      val files = diskImage(root)
      List(path, nativePath).foreach { selected =>
        refusedAtStage(serve(selected).use(_ => IO(fail("served without a binding"))), "migrate",
          cause => assertEquals(cause.asInstanceOf[DomainError].code, "file-placement"))
        assertEquals(image(f), removed)
        assertEquals(diskImage(root), files)
      }
    }}
  }

  test("the selected process refuses an archive that a transfer reserved at its observation, typed, and makes nothing") {
    timed("selected process, reserved") { f => directory { dir =>
      val c = MongoSelectedFixture.config()
      val root = disk(dir, "data")
      MongoTransferProtocolTest.reserveOnly(f.db).unsafeRunSync()
      val before = image(f)
      List(file(dir.resolve("disk.json"), f, c, Some(root)), file(dir.resolve("native.json"), f, c, None)).foreach { path =>
        val (stage, _, cause) = unstage(failure(serve(path).use(_ => IO(fail("served a reserved archive")))))
        assertEquals(stage, "identity")
        assertEquals(cause.asInstanceOf[DomainError].code, "transfer-reserved")
        assertEquals(image(f), before)
        assertEquals(diskImage(root), NoFiles)
      }
    }}
  }
}
