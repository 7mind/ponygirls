package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.plugins.StoreLaunch
import chronicle.plugins.StoreLaunch.Command
import chronicle.storage.files.{FileLayout, RootBinding}
import chronicle.storage.mongodb.MongoCollectionControl as Control
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.Fixtures as F
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoInventory, MongoLimits, ServerSuite, TestDatabase}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource, RetrievalLayout}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval}
import scala.concurrent.duration.*

/** The selected launcher over a REAL completed Store import on an owned MongoDB: the import is made by the default importer
  * from the fixtures' memory source (as `MongoImportedStoreStartTest` does), under the header the trusted configuration
  * produces, and the launcher is the product's (`MongoSelectedStore.launchOver`, its reader counted). Damage is planted through
  * typed operations of the store (the stored form), read back through a client of the fixture's own, and only then is the
  * launcher called; a refusal is told by its code. The complete physical image (catalogue, indexes, identities, every
  * document) and the server's own counters of write commands are compared around every refusal and every read-only act.
  * The fixture's stopped-store authority is a FIXTURE: it proves nothing about a real deployment. */
final class MongoSelectedImportedTest extends ServerSuite {
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private val production = Bounds.Production

  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"selected imported MongoDB store case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  /** The product's reader, counted. */
  private final class Reader {
    val built = new AtomicInteger(0)
    val build: MongoImportedStoreStart.Reader = (store, endpoint, deployment, bounds) => { built.incrementAndGet(); MongoTransfer.over(store, endpoint, deployment, bounds) }
  }

  private final class World(val db: TestDatabase, dir: Path) {
    val key: Path = dir.resolve("key")
    Files.writeString(key, "A" * 43)
    Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"))
    private val base = Product.config()
    val config: Config = base.copy(users = base.users.take(1).map(_.copy(admin = true)), accounts = Some(AccountsConfig(true, Some(key.toString),
      SignupConfig(true, false, AccountsConfig.defaultMaxUsers), EnrollmentConfig(false, AccountsConfig.defaultEnrollmentTtlSeconds), None, Nil)))
    val manifest: EmbeddingManifest = EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None)
    val adopted: AdoptedManifest = AdoptedManifest(manifest, ManifestSource.Declared, F.now)
    val trusted: TransferCommandBindings.Authority = TransferCommandBindings.authority(config, adopted)
    val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
    val archive: UUID = UUID.randomUUID()
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val reader = new Reader
    val selected: NativeStoreSettings.Mongo = NativeStoreSettings.Mongo(db.endpoint, 30.seconds, NativeStoreSettings.Placement.InStore)
    def launch(offline: Option[Control.Offline] = None): StoreLaunch = MongoSelectedStore.launchOver(selected, offline, reader.build)

    /** The whole import to Complete through the product's default composition and the command's runner; the runner is stopped where
      * the import is Reserved and where it is Verified so that a case can look at those standings. */
    def complete(reserved: () => Unit = () => (), verified: () => Unit = () => ()): Complete = {
      val header = trusted.bindings.header(PostgresLifecycle.searchFillSchema._2, archive, id, Instant.EPOCH)
      val admitted = for { namespace <- Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace); user <- trusted.declaration.users if user.enabled }
        yield Record.AdmissionAccount(namespace, user.id): Record
      val basic = MongoTransferRegistryImportFixtures.basic(config)
      val seed = basic.copy(header = header, records = basic.records ++ admitted :+ MongoTransferRegistryImportFixtures.adoption(manifest, ManifestSource.Declared, 1L, F.now))
      val first = new TransferCommandBindings.NativeRequest(trusted, archive, id, None, production)
      def stopAt(step: StoreMigration.Step): StoreMigration.Notice => IO[Unit] = {
        case StoreMigration.Notice.At(`step`) => IO.raiseError(TransferFailure(Refusal.Interrupted))
        case _ => IO.unit
      }
      run(F.memory(seed, F.Options()).use { pair =>
        MongoTransfer.open(db.endpoint, ServerSuite.Limits, MongoCommandEndpoint.deployment(first), production).use { importer =>
          importer.targetId.flatMap { target =>
            def runner(notice: StoreMigration.Notice => IO[Unit]) =
              new StoreMigration(pair.source, importer, None, archive, FreezeRequest(id, target, Placement.Store), production, IO.pure(false), notice)
            for {
              _ <- runner(stopAt(StoreMigration.Step.Readback)).run.attempt
              _ <- IO.blocking(reserved())
              _ <- runner(stopAt(StoreMigration.Step.Retire)).run.attempt
              _ <- IO.blocking(verified())
              done <- runner(_ => IO.unit).run
            } yield done match {
              case StoreMigration.Result.Finished(complete) => complete
              case other => throw new AssertionError(s"expected Finished, got $other")
            }
          }
        }
      })
    }

    def observe(): StoreLaunch.Observation = run(launch().waited.use(identity))
    def settings(configured: Config = config, placement: MongoSearchReady.Placement = MongoSearchReady.Placement.Native,
        runtime: MongoLimits = ServerSuite.Limits): MongoSearchReady.Settings =
      MongoSearchReady.Settings(db.endpoint, configured, runtime, Limits.production, placement)
    def route(): MongoSelectedImported.Route.Imported = run(MongoSelectedImported.observe(db.endpoint, ServerSuite.Limits)) match {
      case found: MongoSelectedImported.Route.Imported => found
      case other => throw new AssertionError(s"the database is not an import: $other")
    }
    def resolution(observed: StoreLaunch.Observation, configured: Config = config): EmbeddingResolution = EmbeddingResolution.declared(configured, observed.saved)
    /** The serving start of the observation, its handle used for `body` and then released. */
    def serve[A](observed: StoreLaunch.Observation, configured: Config = config)(body: MongoSelectedStore => A): A = {
      val chosen = resolution(observed, configured)
      run(observed.resolve(chosen).serving(configured, EmbeddingIdentity.declared(chosen, _ => ())).start
        .use(started => IO.blocking(body(started.value.asInstanceOf[MongoSelectedStore]))))
    }
    def strict(observed: StoreLaunch.Observation, command: Command, told: String => Unit = _ => ()): Boolean =
      run(observed.resolve(resolution(observed)).strict(config.copy(nativeStore = Some(selected)), command, told).use(identity))
    def code(work: => Any): String = intercept[DomainError](work).code
  }

  private def worlds[A](db: TestDatabase)(use: World => A): A = {
    val dir = Files.createTempDirectory("chronicle-selected-imported-key-")
    try use(new World(db, dir)) finally {
      Files.deleteIfExists(dir.resolve("key")); Files.delete(dir)
    }
  }

  private type Image = (Vector[BsonDocument], Vector[(String, String, BsonDocument, Vector[BsonDocument], Option[UUID], Vector[BsonDocument])])
  private def image(db: TestDatabase): Image = {
    val observed = MongoInventory.read(db.endpoint, MongoLimits.production)
    (observed.headRows, observed.objects.map(o => (o.name, o.kind, o.options, o.indexes, o.uuid, db.rows(o.name))).sortBy(_._1))
  }
  private def serverCost(db: TestDatabase): Vector[Long] = scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri)) { client =>
    val status = client.getDatabase("admin").runCommand(new BsonDocument("serverStatus", new org.bson.BsonInt32(1)), classOf[BsonDocument])
    def number(path: String*): Long = scala.util.Try(path.dropRight(1).foldLeft(status)((document, name) => document.getDocument(name)).getNumber(path.last).longValue).getOrElse(-1L)
    Vector(number("network", "numRequests"), number("network", "bytesOut"), number("metrics", "document", "returned"),
      number("metrics", "queryExecutor", "scanned"), number("metrics", "queryExecutor", "scannedObjects"))
  }
  private val Writes = List("insert", "update", "delete", "findAndModify", "create", "createIndexes", "drop", "dropIndexes")
  private def written(db: TestDatabase): List[Long] = Writes.map(command => scala.util.Try(db.ran(command)).getOrElse(0L))
  private def head(db: TestDatabase): Long = db.store().read(_.head)
  private def control(db: TestDatabase): BsonDocument = db.rows(MongoTransferJournal.control.name).find(_.getString("_id").getValue == "target").get
  private def put(db: TestDatabase, collection: String, document: BsonDocument): Unit =
    db.store().write { unit => unit.admit(1L, 8L); unit.in(collection).put(document) }
  private def remove(db: TestDatabase, collection: String, id: String): Unit =
    db.store().write { unit => unit.admit(1L, 8L); assert(unit.in(collection).delete(id)) }
  private def rules(db: TestDatabase): Set[String] = db.rows(MongoRetrieval.Layouts).map(_.getString("_id").getValue).filter(_.startsWith("rule/")).toSet
  private def absent(db: TestDatabase): Vector[String] = MongoImportedStoreEvidence.catalogue(MongoInventory.read(db.endpoint, MongoLimits.production))

  /** `work` refuses by `code`, and the database is as it was, document by document, with no write command run. */
  private def refusing(db: TestDatabase, code: String)(work: => Any): Unit = {
    val (before, ran) = (image(db), written(db))
    val failed = intercept[DomainError](work)
    assertEquals(failed.code, code)
    assertEquals(image(db), before)
    assertEquals(written(db), ran)
  }

  database.test("one observation selects the import; inspection writes nothing; the first serving activates it; later starts are read-only; a strict command reopens it") { db =>
    timed("route, inspection, activation, restart, strict") { worlds(db) { w =>
      val done = w.complete()
      val completed = image(db)
      val ran = written(db)

      // The observation: one route, nothing written, no importer built, and the probe's occurrence is the import's.
      val observed = w.observe()
      assertEquals(observed.saved, Some(w.adopted))
      assertEquals(w.reader.built.get, 0)
      assertEquals(image(db), completed)
      assertEquals(written(db), ran)
      val probed = w.route().probed

      // Inspection is no activation: the checked handle of a never-started import has no installation and the database is untouched.
      val none = run(MongoSelectedImported.inspect(w.settings(), w.resolution(observed), probed, w.reader.build).use(ready => IO.blocking {
        assertEquals(ready.installed, None)
        assertEquals(ready.completed, done)
        (ready.unbound.size, ready.absent.size)
      }))
      assertEquals(none._1, 2)
      assert(none._2 > 0)
      assertEquals(image(db), completed)
      assertEquals(written(db), ran)

      // A strict command before any serving refuses and writes nothing.
      Vector(Command("search-verify", Nil), Command("search-verify-held", Nil), Command("search-fill", Nil)).foreach { command =>
        refusing(db, "migration-required")(w.strict(observed, command))
      }

      // The first serving activates: the catalogue is complete, the rules and the receipt are bound, the imported rows survive.
      val before = head(db)
      val kept = Vector(MongoTransferJournal.control.name, MongoTransferJournal.journal.name, MongoTransferJournal.anchor.name,
        Users.collection.name, MongoRetrieval.Manifests).map(name => name -> db.rows(name))
      val security = w.serve(observed) { served =>
        // A product write through the one served handle, after the activation.
        served.storage.writing { unit => unit.admit(1L, 1L); Epochs.secure(unit, 1) }
        served.storage.security()
      }
      assert(head(db) > before)
      assertEquals(absent(db), Vector.empty[String])
      assertEquals(rules(db).size, 2)
      assertEquals(kept.map((name, _) => name -> db.rows(name)), kept)
      val saved = db.store().read(MongoSearchStartup.savedOn)
      val resolved = saved.resolve(EmbeddingResolution.declared(w.config, saved.adoption))
      val witness = db.store().read(unit => MongoSearchStartup.reopenOn(unit, resolved, w.catalog))
      assertEquals(witness.adoption, w.adopted)
      // The same completion, as the checked start reads it again.
      assertEquals(w.route().probed.occurrence, probed.occurrence)
      assertEquals(db.store().read(unit => Epochs.security(unit)), security)

      // A later serving and a strict verification are read-only, and the strict one reopens the checked resource.
      val activated = image(db)
      val built = w.reader.built.get
      w.serve(w.observe())(_ => ())
      assertEquals(image(db), activated)
      val afterServing = written(db)
      assert(w.strict(w.observe(), Command("search-verify", Nil)))
      assertEquals(image(db), activated)
      assertEquals(written(db), afterServing)
      assert(w.reader.built.get > built)
    } }
  }

  database.test("a replaced database, a moved ledger, a changed or reported declaration and a disk placement are refused by code and nothing is made") { db =>
    timed("moved, declared, reported, placement") { worlds(db) { w =>
      w.complete()
      val observed = w.observe()

      // A reported resolution and a changed declaration are not the import's declaration.
      val reported = EmbeddingResolution(observed.saved, ponygirls.retrieval.Adoption.Kept(w.manifest), ManifestSource.Reported)
      def serving(chosen: EmbeddingResolution, configured: Config = w.config): Any =
        run(observed.resolve(chosen).serving(configured, EmbeddingIdentity.declared(chosen, _ => ())).start.use(_ => IO(fail("a handle was delivered"))))
      refusing(db, "config")(serving(reported))
      val other = w.config.copy(embedding = w.config.embedding.copy(revision = "another revision"))
      refusing(db, "config")(serving(EmbeddingResolution.declared(other, observed.saved), other))
      refusing(db, "config")(serving(EmbeddingResolution.declared(w.config, None)))

      // A disk placement for a Store import: refused before the database or the directory is touched, by the checked start's own
      // `store-placement`, at serving and at a strict verb alike.
      val nowhere = Path.of("does-not-exist", UUID.randomUUID().toString)
      val disk = NativeStoreSettings.Mongo(db.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(nowhere))
      val onDisk = run(MongoSelectedStore.launchOver(disk, None, w.reader.build).waited.use(identity))
      refusing(db, "store-placement")(run(onDisk.resolve(w.resolution(onDisk)).serving(w.config, EmbeddingIdentity.declared(w.resolution(onDisk), _ => ())).start.use(_ => IO(fail("a handle was delivered")))))
      refusing(db, "store-placement")(run(onDisk.resolve(w.resolution(onDisk)).strict(w.config, Command("search-fill", Nil), _ => ()).use(identity)))
      assert(Files.notExists(nowhere) && Files.notExists(nowhere.getParent))
      assertEquals(w.reader.built.get, 0)

      // The ledger is moved after the observation, A to B to A: the observed occurrence is gone, and the later head alone is not.
      val planted = w.manifest.copy(space = w.manifest.space.copy(revision = "planted"))
      db.store().write { unit =>
        val ledger = new MongoManifestLedger(EmbeddingLedger.namespace).on(unit)
        ledger.adopt(planted, ManifestSource.Declared, unit.now)
        ledger.adopt(w.manifest, ManifestSource.Declared, unit.now)
      }
      refusing(db, "conflict")(serving(w.resolution(observed)))
      assertEquals(w.reader.built.get, 0)
      refusing(db, "conflict")(w.strict(observed, Command("search-verify", Nil)))
      // The observation after the move is another occurrence whose adoption is not the one the import was made under.
      val later = w.observe()
      refusing(db, "config")(serving(w.resolution(later)))

      // The database is replaced under the same URI: the old observation is refused, nothing is created, no importer is built.
      scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri))(_.getDatabase(db.name).drop())
      assertEquals(MongoInventory.read(db.endpoint, MongoLimits.production).objects, Vector.empty)
      val built = w.reader.built.get
      assertEquals(w.code(serving(w.resolution(observed))), "conflict")
      assertEquals(MongoInventory.read(db.endpoint, MongoLimits.production).objects, Vector.empty)
      assertEquals(w.reader.built.get, built)
      // Observing the bare replacement is the ordinary route: the saved adoption is empty and nothing is made.
      assertEquals(w.observe().saved, None)
      assertEquals(MongoInventory.read(db.endpoint, MongoLimits.production).objects, Vector.empty)
    } }
  }

  database.test("a reserved or verified import and every damage of a completed one are refused by code before any installation, and restored they are served") { db =>
    timed("standings and planted damage") { worlds(db) { w =>
      // Before completion the ordinary observation's refusal stands.
      val done = w.complete(
        reserved = () => assertEquals(w.code(w.observe()), "transfer-reserved"),
        verified = () => assertEquals(w.code(w.observe()), "transfer-reserved"))
      val original = control(db)
      assertEquals(rules(db), Set.empty[String])

      // Damage the observation reads, planted in the stored form and read back before the launcher is called.
      val marker = db.rows(MongoTransferJournal.journal.name).find(_.getDocument("next").getString("phase").getValue == "ready").get
      val forged = marker.clone()
      forged.put("nonce", Doc.bytes(Array.fill[Byte](16)(7)))
      put(db, MongoTransferJournal.journal.name, forged)
      assert(db.rows(MongoTransferJournal.journal.name).exists(row => row.get("_id") == marker.get("_id") && row.get("nonce") == forged.get("nonce")))
      assertEquals(control(db), original)
      refusing(db, "store-evidence")(w.observe())
      put(db, MongoTransferJournal.journal.name, marker)

      val chained = control(db)
      chained.getDocument("verified").put("generation", Doc.long(done.verified.verifiedHead.generation + 5L))
      put(db, MongoTransferJournal.control.name, chained)
      assertEquals(control(db).getDocument("verified").getInt64("generation").getValue, done.verified.verifiedHead.generation + 5L)
      refusing(db, "store-evidence")(w.observe())
      put(db, MongoTransferJournal.control.name, original)

      val frozen = done.verified.reservation.frozen
      db.store().write { unit =>
        unit.admit(1L, 4L)
        MongoTransferJournal.disable(unit, Cancelling(frozen, UUID.randomUUID()), Disabled(frozen.request.id, done.verified.reservation.target, UUID.randomUUID()))
      }
      val negative = s"disabled/${frozen.request.id.value}"
      assert(db.rows(MongoTransferJournal.control.name).exists(_.getString("_id").getValue == negative))
      refusing(db, "transfer-reserved")(w.observe())
      remove(db, MongoTransferJournal.control.name, negative)

      val handed = control(db)
      handed.put("handoff", Doc.text(UUID.randomUUID().toString))
      put(db, MongoTransferJournal.control.name, handed)
      assert(control(db).containsKey("handoff"))
      refusing(db, "store-placement")(w.observe())
      put(db, MongoTransferJournal.control.name, original)
      val files = control(db)
      files.getDocument("source").put("placement", Doc("version" -> Doc.int(FileLayout.Version), "archive" -> Doc.text(UUID.randomUUID().toString),
        "nonce" -> Doc.text(UUID.randomUUID().toString), "device" -> Doc.long(1L), "inode" -> Doc.long(1L)))
      put(db, MongoTransferJournal.control.name, files)
      assert(control(db).getDocument("source").get("placement").isDocument)
      refusing(db, "store-placement")(w.observe())
      put(db, MongoTransferJournal.control.name, original)

      val anchor = db.rows(MongoTransferJournal.anchor.name).head
      remove(db, MongoTransferJournal.anchor.name, anchor.getString("_id").getValue)
      assertEquals(db.rows(MongoTransferJournal.anchor.name), Vector.empty)
      refusing(db, "store-evidence")(w.observe())
      put(db, MongoTransferJournal.anchor.name, anchor)
      assertEquals(control(db), original)
      assertEquals(rules(db), Set.empty[String])
      assertEquals(w.reader.built.get, 0)

      // Damage only the serving start reads (the observation is whole): a collection of the release with another shape, then
      // an occupied namespace with no rule. Each is refused by its code with nothing made, and restored.
      val observed = w.observe()
      def serving(): Unit = w.serve(observed)(_ => fail("a handle was delivered"))
      val missing = absent(db)
      val shaped = Catalogue.all.find(c => c.indexes.nonEmpty && missing.contains(c.name)).get
      db.store().direct.ensure(shaped.name, Vector.empty)
      // One document: an empty bare collection of the completion is the shell of an interrupted creation and is let through.
      put(db, shaped.name, Doc("_id" -> Doc.text("planted")))
      assert(db.indexes(shaped.name) == Set("_id_"))
      assertEquals(db.rows(shaped.name).size, 1)
      refusing(db, "store-catalogue")(serving())
      scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri))(_.getDatabase(db.name).getCollection(shaped.name).drop())
      assertEquals(absent(db), missing)
      val staged = Doc("_id" -> Doc.text(s"w/${java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(SessionProjection.piecesNamespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))}/planted"))
      put(db, MongoRetrieval.Staged, staged)
      assert(db.rows(MongoRetrieval.Staged).contains(staged))
      refusing(db, "store-registry")(serving())
      remove(db, MongoRetrieval.Staged, staged.getString("_id").getValue)
      assertEquals(rules(db), Set.empty[String])

      // Restored, the same observation is served: the import was never damaged by the refusals.
      w.serve(observed)(_ => ())
      assertEquals(rules(db).size, 2)
    } }
  }

  /** The collection as a client of the fixture's own lists it now: identity, options, the names of its indexes and its document count. */
  private def listed(db: TestDatabase, name: String): Option[(UUID, BsonDocument, Vector[String], Long)] =
    scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri)) { client =>
      val named = client.getDatabase(db.name)
      Option(named.listCollections(classOf[BsonDocument]).filter(new BsonDocument("name", new org.bson.BsonString(name))).first()).map { info =>
        val indexes = Vector.newBuilder[String]
        named.getCollection(name, classOf[BsonDocument]).listIndexes(classOf[BsonDocument]).forEach { index => indexes += index.getString("name").getValue; () }
        (info.getDocument("info").getBinary("uuid").asUuid(), info.getDocument("options"), indexes.result(), named.getCollection(name).countDocuments())
      }
    }
  private def driver[A](db: TestDatabase)(use: com.mongodb.client.MongoDatabase => A): A =
    scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri))(client => use(client.getDatabase(db.name)))
  private def bare(db: TestDatabase, name: String): UUID = {
    driver(db)(_.createCollection(name))
    val (uuid, options, indexes, rows) = listed(db, name).get
    assertEquals((options, indexes, rows), (new BsonDocument(), Vector("_id_"), 0L))
    uuid
  }

  database.test("a first creation killed between its two statements leaves a bare empty collection that the next serving finishes; one document, a collation, another index or a receipt keeps the refusal") { db =>
    timed("interrupted creation") { worlds(db) { w =>
      w.complete()
      // The two collections that only the completion makes and that declare an index: independently listed as absent.
      val made = Vector(UploadRows.messageIds, PurgedSources.queue)
      made.foreach(c => assertEquals(listed(db, c.name), None, c.name))
      // The checked start without a candidate, and (below) with two: what the server was sent, and what the start reports as not yet made.
      def inspected(label: String): Vector[String] = {
        val observed = w.observe(); val probed = w.route().probed
        val before = serverCost(db); val started = System.nanoTime(); val untouched = (image(db), written(db))
        val absentNames = run(MongoSelectedImported.inspect(w.settings(), w.resolution(observed), probed, w.reader.build).use(ready => IO.blocking(ready.absent)))
        // Inspection writes nothing: no collection, no index and no document, and no write command of the server.
        assertEquals((image(db), written(db)), untouched)
        println(f"  inspection $label: ${(System.nanoTime() - started) / 1e9}%.3f s, load $load; server cost (requests, bytes sent, documents returned, index keys, documents examined; one serverStatus call included): ${serverCost(db).zip(before).map(_ - _).mkString(", ")}")
        absentNames
      }
      val without = inspected("without a candidate")
      assert(made.forall(c => without.contains(c.name)))
      def refused(): Unit = refusing(db, "store-catalogue")(w.serve(w.observe())(_ => fail("a handle was delivered")))

      // A collation, or an index beside `_id_`, makes the bare collection something else: refused, and removed again.
      val queue = PurgedSources.queue.name
      driver(db)(_.createCollection(queue, new com.mongodb.client.model.CreateCollectionOptions().collation(com.mongodb.client.model.Collation.builder().locale("en").build())))
      assert(listed(db, queue).get._2.containsKey("collation"))
      refused()
      driver(db)(_.getCollection(queue).drop())
      bare(db, queue)
      driver(db)(_.getCollection(queue).createIndex(new BsonDocument("other", new org.bson.BsonInt32(1)), new com.mongodb.client.model.IndexOptions().name("other")))
      assertEquals(listed(db, queue).get._3, Vector("_id_", "other"))
      refused()
      driver(db)(_.getCollection(queue).drop())
      assertEquals(listed(db, queue), None)

      // The interrupted creation itself: each collection made alone, with its identity read back.
      val planted = made.map(c => c.name -> bare(db, c.name)).toMap
      val seen = inspected("with two candidates")
      assert(made.forall(c => seen.contains(c.name)))
      // One document in the shell is no interrupted creation: refused; removing that plant alone lets the serving through.
      val kept = made.head.name
      driver(db)(_.getCollection(kept, classOf[BsonDocument]).insertOne(new BsonDocument("_id", new org.bson.BsonString("planted"))))
      assertEquals(listed(db, kept).get._4, 1L)
      refused()
      driver(db)(_.getCollection(kept, classOf[BsonDocument]).deleteOne(new BsonDocument("_id", new org.bson.BsonString("planted"))))
      assertEquals(listed(db, kept).get._4, 0L)

      val observed = w.observe()
      try w.serve(observed)(_ => ()) catch { case failed: DomainError => fail(s"the serving of the interrupted creation was refused: ${failed.code}") }
      made.foreach { c =>
        val (uuid, _, indexes, rows) = listed(db, c.name).get
        assertEquals(uuid, planted(c.name), c.name)
        assertEquals(indexes.toSet, Set("_id_") ++ c.indexes.map(_.name), c.name)
        assertEquals(rows, 0L)
      }
      assertEquals(absent(db), Vector.empty[String])

      // The store now holds its receipt: an index missing from an empty collection is damage, not an interrupted creation.
      driver(db)(_.getCollection(queue).dropIndex("owner"))
      assertEquals(listed(db, queue).get._3, Vector("_id_"))
      refused()
    } }
  }

  database.test("the bare empty retrieval_sources of a serving killed inside its first activation is finished by the Store route's next serving; one document or one of its two indexes keeps the refusal") { db =>
    timed("interrupted retrieval sources") { worlds(db) { w =>
      w.complete()
      // The activation, not the transfer, makes it: independently listed as absent after the import, then made alone.
      val name = MongoRetrieval.Sources
      val declared = MongoRetrieval.Collections.toMap.apply(name)
      assertEquals(declared.map(_.name), List("audience", "queue"))
      assertEquals(listed(db, name), None)
      def refused(): Unit = refusing(db, "store-catalogue")(w.serve(w.observe())(_ => fail("a handle was delivered")))
      val planted = bare(db, name)

      // One document, or one of the two indexes alone: refused; each plant removed alone restores the bare shell.
      driver(db)(_.getCollection(name, classOf[BsonDocument]).insertOne(new BsonDocument("_id", new org.bson.BsonString("planted"))))
      assertEquals(listed(db, name).get._4, 1L)
      refused()
      driver(db)(_.getCollection(name, classOf[BsonDocument]).deleteOne(new BsonDocument("_id", new org.bson.BsonString("planted"))))
      driver(db)(_.getCollection(name).createIndex(declared.head.keys, new com.mongodb.client.model.IndexOptions().name(declared.head.name)))
      assertEquals(listed(db, name).get._3, Vector("_id_", "audience"))
      refused()
      driver(db)(_.getCollection(name).dropIndex("audience"))
      assertEquals(listed(db, name).map(found => (found._1, found._3, found._4)), Some((planted, Vector("_id_"), 0L)))

      try w.serve(w.observe())(_ => ()) catch { case failed: DomainError => fail(s"the serving of the interrupted activation was refused: ${failed.code}") }
      val (uuid, _, indexes, rows) = listed(db, name).get
      assertEquals(uuid, planted)
      assertEquals(indexes.toSet, Set("_id_", "audience", "queue"))
      assertEquals(rows, 0L)
      assertEquals(absent(db), Vector.empty[String])
    } }
  }

  database.test("on the Store route a bare retrieval_sources is finished only as exactly that: the other secondary index, an unrelated index, a collation and a receipt keep the refusal") { db =>
    timed("retrieval sources refused") { worlds(db) { w =>
      w.complete()
      val name = MongoRetrieval.Sources
      val declared = MongoRetrieval.Collections.toMap.apply(name)
      def refused(): Unit = refusing(db, "store-catalogue")(w.serve(w.observe())(_ => fail("a handle was delivered")))
      def make(index: ponygirls.mongodb.Index): Unit = driver(db)(_.getCollection(name).createIndex(index.keys, new com.mongodb.client.model.IndexOptions().name(index.name)))
      var shell = bare(db, name)
      // The queue index alone (the case above plants the audience index alone).
      make(declared(1))
      assertEquals(listed(db, name).map(_._3), Some(Vector("_id_", "queue")))
      refused()
      driver(db)(_.getCollection(name).dropIndex("queue"))
      // An unrelated index instead of the declared ones.
      make(ponygirls.mongodb.Index("other", new BsonDocument("other", new org.bson.BsonInt32(1)), unique = false))
      assertEquals(listed(db, name).map(_._3), Some(Vector("_id_", "other")))
      refused()
      driver(db)(_.getCollection(name).dropIndex("other"))
      assertEquals(listed(db, name).map(found => (found._1, found._3, found._4)), Some((shell, Vector("_id_"), 0L)))
      // A collation: another collection of the same name, made so.
      driver(db)(_.getCollection(name).drop())
      driver(db)(_.createCollection(name, new com.mongodb.client.model.CreateCollectionOptions().collation(com.mongodb.client.model.Collation.builder().locale("en").build())))
      assert(listed(db, name).exists(_._2.containsKey("collation")))
      refused()
      driver(db)(_.getCollection(name).drop())
      shell = bare(db, name)

      w.serve(w.observe())(_ => ())
      assertEquals(listed(db, name).map(found => (found._1, found._3.toSet)), Some((shell, Set("_id_") ++ declared.map(_.name))))
      assertEquals(absent(db), Vector.empty[String])
      // The store now holds its receipt: the same missing indexes are damage, each alone and both.
      declared.foreach { index =>
        driver(db)(_.getCollection(name).dropIndex(index.name))
        assertEquals(listed(db, name).map(_._3.contains(index.name)), Some(false))
        refused()
        make(index)
        assertEquals(absent(db), Vector.empty[String])
      }
      declared.foreach(index => driver(db)(_.getCollection(name).dropIndex(index.name)))
      assertEquals(listed(db, name).map(_._3), Some(Vector("_id_")))
      refused()
      declared.foreach(make)
      w.serve(w.observe())(_ => ())
      assertEquals(listed(db, name).map(_._1), Some(shell))
    } }
  }

  database.test("on the Store route a bare collection that the transfer makes and indexes is no interrupted creation, beside a bare retrieval_sources that is") { db =>
    timed("transfer-made shell refused") { worlds(db) { w =>
      w.complete()
      val journal = MongoPiecesJournalDocs.collection
      assertEquals(listed(db, journal.name).map(_._3.toSet), Some(Set("_id_") ++ journal.indexes.map(_.name)))
      // The collection as a killed creation would leave it, identity another's: bare and empty.
      driver(db)(_.getCollection(journal.name).drop())
      bare(db, journal.name)
      def refused(): Unit = refusing(db, "store-catalogue")(w.serve(w.observe())(_ => fail("a handle was delivered")))
      refused()
      bare(db, MongoRetrieval.Sources)
      refused()
    } }
  }

  /** A fixture authority: it proves nothing about a real deployment. */
  private final class Authority(val covers: Control.Target) extends Control.Offline {
    val acquired = new AtomicInteger
    val released = new AtomicInteger
    @volatile var atGive: () => Unit = () => ()
    def exclusive(wanted: Control.Target): Resource[IO, Control.Stopped] =
      Resource.make(IO { acquired.incrementAndGet(); () })(_ => IO { atGive(); released.incrementAndGet(); () }).map { _ =>
        new Control.Stopped {
          def target: Control.Target = covers
          def proof: IO[Unit] = IO.unit
        }
      }
  }
  private final class Counted(inner: Resource[IO, MongoSearchReady]) {
    val opened = new AtomicInteger
    val closed = new AtomicInteger
    def held: Int = opened.get - closed.get
    val resource: Resource[IO, MongoSearchReady] =
      Resource.make(IO { opened.incrementAndGet(); () })(_ => IO { closed.incrementAndGet(); () }).flatMap(_ => inner)
  }

  database.test("the stopped collection control consumes the checked resource: it refuses an import no serving installed, and closes the reopen before the authority") { db =>
    timed("collection over the checked resource") { worlds(db) { w =>
      w.complete()
      val configured = w.config.copy(nativeStore = Some(w.selected))
      val authority = new Authority(Control.Target.of(w.settings(configured)))
      val observed = run(w.launch(Some(authority)).waited.use(identity))
      val collect = Command(Control.CommandName, Nil)
      def command(told: String => Unit): Boolean =
        run(observed.resolve(w.resolution(observed)).strict(configured, collect, told).use(identity))

      // Never installed: the authority is taken and given back, the checked reopen refuses before any report, nothing is written.
      refusing(db, "migration-required")(command(_ => fail("reported")))
      assertEquals(authority.released.get, authority.acquired.get)
      assert(authority.acquired.get > 0)

      w.serve(observed)(_ => ())
      val installed = image(db)
      val told = scala.collection.mutable.ListBuffer.empty[String]
      assertEquals(command(line => { told += line; () }), true)
      assert(told.nonEmpty)
      assertEquals(authority.released.get, authority.acquired.get)

      // A reporter that raises: the checked reopen is closed first, and the authority is given back after it.
      val counted = new Counted(MongoSelectedImported.strict(w.settings(configured), w.resolution(observed), w.route().probed, w.reader.build))
      val seen = scala.collection.mutable.ListBuffer.empty[Int]
      authority.atGive = () => { seen += counted.held; () }
      val boom = new IllegalStateException("the report failed")
      val raised = intercept[IllegalStateException](run(Control.commandOver(w.settings(configured), counted.resource, collect, Some(authority), _ => throw boom).use(identity)))
      assert(raised eq boom)
      assertEquals(counted.opened.get, 1)
      assertEquals(seen.toList, List(0))
    } }
  }

  database.test("the acquisition is measured once, and a tight unit budget refuses it by code with no handle and nothing made") { db =>
    timed("acquisition") { worlds(db) { w =>
      w.complete()
      val completed = image(db)
      val ran = written(db)
      def cost[A](label: String)(work: => A): A = {
        val before = serverCost(db); val started = System.nanoTime()
        val answer = work
        println(f"  $label: ${(System.nanoTime() - started) / 1e9}%.3f s, load $load; server cost (requests, bytes sent, documents returned, index keys, documents examined; one serverStatus call included): ${serverCost(db).zip(before).map(_ - _).mkString(", ")}")
        answer
      }
      val observed = cost("observation")(w.observe())
      val probed = w.route().probed
      val absentBefore = absent(db)
      println(s"  collections of the release's catalogue that the import left absent: ${absentBefore.size}")
      cost("inspection (the checked start)")(run(MongoSelectedImported.inspect(w.settings(), w.resolution(observed), probed, w.reader.build).use(_ => IO.unit)))
      assertEquals(image(db), completed)

      // One tight budget: a unit of one millisecond refuses the acquisition whole: typed, no handle, nothing created or repaired.
      val tight = ServerSuite.Limits.copy(unit = 1.milli)
      refusing(db, "store-limit")(run(MongoSelectedImported.serve(w.settings(runtime = tight), w.resolution(observed), probed, w.reader.build, _ => ())
        .use(_ => IO(fail("a handle was delivered")))))
      assertEquals(absent(db), absentBefore)
      assertEquals(image(db), completed)
      assertEquals(written(db), ran)

      // The activation, measured with the server's own profile (every statement), then switched off.
      scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri)) { client =>
        val named = client.getDatabase(db.name)
        named.runCommand(new BsonDocument("profile", new org.bson.BsonInt32(2)).append("slowms", new org.bson.BsonInt32(0)))
        cost("activation (the first serving)")(w.serve(observed)(_ => ()))
        named.runCommand(new BsonDocument("profile", new org.bson.BsonInt32(0)))
        val slowest = Vector.newBuilder[(Int, String)]
        named.getCollection("system.profile", classOf[BsonDocument]).find().forEach { entry =>
          slowest += entry.getNumber("millis", new org.bson.BsonInt32(0)).intValue -> s"${entry.getString("op", new org.bson.BsonString("?")).getValue} ${entry.getString("ns", new org.bson.BsonString("?")).getValue}"
          ()
        }
        val longest = slowest.result().sortBy(-_._1).take(3)
        println(s"  longest statements of the activation (ms, op, namespace): ${longest.mkString("; ")}")
      }
      assertEquals(absent(db), Vector.empty[String])
    } }
  }

  // ---- Part 0 (ruling B, ruling J): the restart of an activated import and of an ordinary archive ----------------------------------

  private val question = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "a question", 1)
  private val answered = question ++ UploadFixtures.pi("a1", "u1", "assistant", "an answer", 2)

  /** One owner's work in flight, planted through a served handle as the ordinary start's own cases plant it: revision 1 queued and
    * CLAIMED (Running under a lease whose worker is gone once the handle is released), then revision 2 ingested, which leaves the
    * claimed job of revision 1 behind a newer head. */
  private def inFlight(served: MongoSelectedStore, owner: String, profiles: Set[String]): Unit = {
    val identity = UploadFixtures.source()
    val first = served.storage.ingest(owner, UploadFixtures.request(identity, 0, question))
    val claimed = served.storage.claim(profiles, ClaimScope.Owner(owner), 300).getOrElse(fail("the first revision's job was not claimable"))
    assertEquals(claimed.jobId, first.jobId)
    served.storage.ingest(owner, UploadFixtures.request(identity, 1, answered))
  }

  /** The queue as the server holds it, read by a client of the fixture's own: revision, state, error, whether it waits. */
  private def queue(db: TestDatabase): Vector[(Int, String, Option[String], Boolean)] = db.rows(JobDocs.collection.name).map { row =>
    (row.getInt32("revision").getValue, row.getString("state").getValue, Option(row.get("error")).filter(_.isString).map(_.asString.getValue), Option(row.get("waitingSince")).exists(!_.isNull))
  }.sortBy(job => (job._1, job._2))

  /** The whole import of `w` to Complete under another seed (the registry's history, with its earlier space). */
  private def completeHistory(w: World): Complete = {
    // The history's newest adoption is its third, at an earlier time than the fixtures' own: the header is made under that one.
    val trusted = TransferCommandBindings.authority(w.config, AdoptedManifest(w.manifest, ManifestSource.Declared, F.now.minusSeconds(2L)))
    val header = trusted.bindings.header(PostgresLifecycle.searchFillSchema._2, w.archive, w.id, Instant.EPOCH)
    val admitted = for { namespace <- Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace); user <- trusted.declaration.users if user.enabled }
      yield Record.AdmissionAccount(namespace, user.id): Record
    val earlier = MongoTransferRegistryImportFixtures.history(w.config, 32)
    val seed = earlier.copy(header = header, records = earlier.records ++ admitted)
    val first = new TransferCommandBindings.NativeRequest(trusted, w.archive, w.id, None, production)
    run(F.memory(seed, F.Options()).use { pair =>
      MongoTransfer.open(w.db.endpoint, ServerSuite.Limits, MongoCommandEndpoint.deployment(first), production).use { importer =>
        importer.targetId.flatMap { target =>
          new StoreMigration(pair.source, importer, None, w.archive, FreezeRequest(w.id, target, Placement.Store), production, IO.pure(false), _ => IO.unit).run
        }
      }
    }) match {
      case StoreMigration.Result.Finished(complete) => complete
      case other => throw new AssertionError(s"expected Finished, got $other")
    }
  }

  database.test("A3: the work in flight of an activated import is left by a restart as an ordinary archive's is") { db =>
    timed("A3 restart") {
      val other = new TestDatabase(ponygirls.mongodb.OwnedMongo.required)
      try worlds(db) { imported => worlds(other) { ordinary =>
        imported.complete()
        def restarted(w: World, at: TestDatabase): (Vector[(Int, String, Option[String], Boolean)], Vector[(Int, String, Option[String], Boolean)]) = {
          // The first serving starts an ordinary archive and activates an import; the plant is made through that handle.
          w.serve(w.observe())(served => inFlight(served, w.config.users.head.id, w.catalog.knownProfiles))
          val planted = queue(at)
          // The restart: another launch of the same database, its handle released unused.
          w.serve(w.observe())(_ => ())
          planted -> queue(at)
        }
        val (importedPlanted, importedAfter) = restarted(imported, db)
        val (ordinaryPlanted, ordinaryAfter) = restarted(ordinary, other)
        assertEquals(importedPlanted, ordinaryPlanted)
        assertEquals(importedPlanted.size, 2)
        // The restart of the ordinary archive does repair the claimed job of the older revision: the comparison is not vacuous.
        assertNotEquals(ordinaryAfter, ordinaryPlanted)
        assertEquals(importedAfter, ordinaryAfter)
      } } finally other.close()
    }
  }

  database.test("J: an import whose registry holds an earlier space is served at a first and a second start, each with a read and a write") { db =>
    timed("J earlier space") { worlds(db) { w =>
      completeHistory(w)
      val owner = w.config.users.head.id
      def through(served: MongoSelectedStore): Unit = {
        val receipt = served.storage.ingest(owner, UploadFixtures.request(UploadFixtures.source(), 0, answered))
        assertEquals(served.storage.raws(1 << 20).raw(owner, receipt.sessionId, Some(1)).files.map(_.content), List(answered.raw))
        assert(served.storage.security() >= 0L)
      }
      w.serve(w.observe())(through)
      // The second start reads the occurrence again, over a registry that retains the earlier space.
      w.serve(w.observe())(through)
    } }
  }

  database.test("A4: search-fill on an installed import takes the checked resource twice and answers and reports as an ordinary archive does") { db =>
    timed("A4 fill") {
      val other = new TestDatabase(ponygirls.mongodb.OwnedMongo.required)
      try worlds(db) { imported => worlds(other) { ordinary =>
        imported.complete()
        imported.serve(imported.observe())(_ => ())
        ordinary.serve(ordinary.observe())(_ => ())
        def fill(w: World): (Boolean, List[String], Int) = {
          val lines = scala.collection.mutable.ListBuffer.empty[String]
          val built = w.reader.built.get
          val answer = w.strict(w.observe(), Command("search-fill", Nil), line => { lines += line; () })
          (answer, lines.toList, w.reader.built.get - built)
        }
        val (filled, told, builds) = fill(imported)
        val (ordinaryAnswer, ordinaryTold, _) = fill(ordinary)
        assert(told.nonEmpty)
        assertEquals(filled, ordinaryAnswer)
        assertEquals(told, ordinaryTold)
        assert(builds >= 2, s"the checked resource was taken $builds times")
      } } finally other.close()
    }
  }
}
