package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.storage.files.{FileLayout, RootBinding}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.Fixtures as F
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoInventory, MongoLimits, ServerSuite, TestDatabase}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource, RetrievalLayout}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoManifestNamespaceBinding, MongoRetrieval, RetrievalLimits}

/** The checked reopen of a completed Store import ([[MongoImportedStoreStart]]) on an owned MongoDB. The import is REAL:
  * the default importer (`MongoTransfer.open`) reserves, copies, fills, reads back, verifies and completes from the
  * fixtures' memory source, under the header that the trusted configuration produces. Damage is planted through typed
  * operations of the store (a unit that writes the stored form), read back through a client of the fixture's own, and only
  * then the start is called. A refusal is told by its type. The complete physical image (catalogue with indexes and
  * identities, the head row, every document of every collection) is compared around every acquisition, and the server's
  * own counters of write commands are compared around the whole start. */
final class MongoImportedStoreStartTest extends ServerSuite {
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private val limits = MongoLimits.production
  private val production = Bounds.Production
  private val Reason = MongoImportedStoreStart.Reason

  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"imported MongoDB store case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  /** The importer's default composition over a store, as `MongoTransfer`'s companion lists it, built WITHOUT the genesis
    * that `MongoTransfer.open` prepares on an empty database: the reader the start requires. Counts its constructions. */
  private final class Reader {
    val built = new AtomicInteger(0)
    /** Work done once, as the importer is built: the database moves while the observation is under way. */
    val during = new java.util.concurrent.atomic.AtomicReference[Option[() => Unit]](None)
    val build: MongoImportedStoreStart.Reader = (store, endpoint, deployment, bounds) => {
      built.incrementAndGet()
      during.getAndSet(None).foreach(_())
      new MongoTransfer(store, endpoint, deployment, bounds, MongoTransfer.Seam.none, Vector(new MongoTransferRegistryImport(bounds),
        new MongoTransferArchiveImport(bounds), new MongoTransferWorkImport(bounds), new MongoTransferPublicationImport(bounds),
        new MongoTransferSearchAdmission(bounds).configured(deployment)), None)
    }
  }

  /** One deployment (its key file lives as long as the world), its trusted authority and the real import into the database. */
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

    /** The whole import, through the product's default composition and the command's runner, to Complete. The runner is
      * stopped where the import is Reserved (before its read-back) and where it is Verified (before it retires), so that
      * a case can look at those standings; the exact run then continues the same import. */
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
        MongoTransfer.open(db.endpoint, limits, MongoCommandEndpoint.deployment(first), production).use { importer =>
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
    def settings(configured: Config = config, placement: MongoSearchReady.Placement = MongoSearchReady.Placement.Native): MongoSearchReady.Settings =
      MongoSearchReady.Settings(db.endpoint, configured, ServerSuite.Limits, Limits.production, placement)
    def indexes: Vector[MongoRetrieval] = Vector(
      new MongoRetrieval(SessionProjection.piecesNamespace, Some(SearchUnits.profile(catalog.preferred)), SearchPolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest),
      new MongoRetrieval(SessionProjection.headsNamespace, None, SearchPolicy.candidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest))
  }

  private def worlds[A](db: TestDatabase)(use: World => A): A = {
    val dir = Files.createTempDirectory("chronicle-imported-key-")
    try use(new World(db, dir)) finally {
      Files.deleteIfExists(dir.resolve("key")); Files.delete(dir)
    }
  }

  private def probe(db: TestDatabase): MongoImportedStoreStart.Probe = run(MongoImportedStoreStart.probe(db.endpoint, ServerSuite.Limits))
  private def starting(w: World, reader: Reader, probed: MongoImportedStoreStart.Probe, config: Option[Config] = None, bounds: Bounds = production,
      resolution: Option[EmbeddingResolution] = None, placement: MongoSearchReady.Placement = MongoSearchReady.Placement.Native) = {
    val configured = config.getOrElse(w.config)
    MongoImportedStoreStart.start(w.settings(configured, placement), resolution.getOrElse(EmbeddingResolution.declared(configured, Some(probed.adoption))), probed, bounds, reader.build)
  }

  // The complete physical image: the head, and for every object its kind, options, indexes, identity and every document.
  private type Image = (Vector[BsonDocument], Vector[(String, String, BsonDocument, Vector[BsonDocument], Option[UUID], Vector[BsonDocument])])
  private def image(db: TestDatabase): Image = {
    val observed = MongoInventory.read(db.endpoint, limits)
    (observed.headRows, observed.objects.map(o => (o.name, o.kind, o.options, o.indexes, o.uuid, db.rows(o.name))).sortBy(_._1))
  }
  /** What the server says it served since it started (requests, bytes sent, documents returned, index keys and documents examined). */
  private def serverCost(db: TestDatabase): Vector[Long] = scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri)) { client =>
    val status = client.getDatabase("admin").runCommand(new org.bson.BsonDocument("serverStatus", new org.bson.BsonInt32(1)), classOf[BsonDocument])
    def number(path: String*): Long = scala.util.Try(path.dropRight(1).foldLeft(status)((document, name) => document.getDocument(name)).getNumber(path.last).longValue).getOrElse(-1L)
    Vector(number("network", "numRequests"), number("network", "bytesOut"), number("metrics", "document", "returned"),
      number("metrics", "queryExecutor", "scanned"), number("metrics", "queryExecutor", "scannedObjects"))
  }
  private val Writes = List("insert", "update", "delete", "findAndModify", "create", "createIndexes", "drop", "dropIndexes")
  private def written(db: TestDatabase): List[Long] = Writes.map(command => scala.util.Try(db.ran(command)).getOrElse(0L))

  /** `work` refuses by `reason`; the database is as it was, document by document, and the server ran no write command. */
  private def refused(db: TestDatabase, reason: MongoImportedStoreStart.Reason)(work: => Any): Unit = {
    val (before, ran) = (image(db), written(db))
    val failed = intercept[MongoImportedStoreStart.Refused](work)
    assertEquals(failed.reason, reason)
    assertEquals(image(db), before)
    assertEquals(written(db), ran)
  }
  private def delivered(ready: MongoImportedStoreStart.Ready): IO[Unit] = IO(fail("a handle was delivered"))
  private def use[A](io: cats.effect.Resource[IO, MongoImportedStoreStart.Ready])(body: MongoImportedStoreStart.Ready => A): A = run(io.use(ready => IO.blocking(body(ready))))

  private def control(db: TestDatabase): BsonDocument = db.rows(MongoTransferJournal.control.name).find(_.getString("_id").getValue == "target").get
  private def put(db: TestDatabase, collection: String, document: BsonDocument): Unit =
    db.store().write { unit => unit.admit(1L, 8L); unit.in(collection).put(document) }
  private def remove(db: TestDatabase, collection: String, id: String): Unit =
    db.store().write { unit => unit.admit(1L, 8L); assert(unit.in(collection).delete(id)) }
  private def head(db: TestDatabase): Long = db.store().read(_.head)
  private def namespaceKey(namespace: String): String = java.util.Base64.getUrlEncoder.withoutPadding.encodeToString(namespace.getBytes(java.nio.charset.StandardCharsets.UTF_8))
  private def rules(db: TestDatabase): Set[String] = db.rows(MongoRetrieval.Layouts).map(_.getString("_id").getValue).filter(_.startsWith("rule/")).toSet

  database.test("a real completion is probed, started, released twice, started again after an independent write and after the later installation") { db =>
    timed("real completion, writes and installation") { worlds(db) { w =>
      val reader = new Reader
      val done = w.complete()
      val completed = image(db)
      val ran = written(db)
      val beforeProbe = serverCost(db)
      val probed = probe(db)
      println(s"  server cost of one probe (same measures): ${serverCost(db).zip(beforeProbe).map(_ - _).mkString(", ")}")
      assertEquals(probed.adoption, w.adopted)
      assertEquals(image(db), completed)

      // The import wrote no search content: the namespaces are unbound, no receipt exists, and not every collection of the
      // release's catalogue does. The start says so and writes nothing; the strict reopen of a native store refuses it.
      assertEquals(rules(db), Set.empty[String])
      val asked = serverCost(db)
      val started = System.nanoTime()
      val seen = use(starting(w, reader, probed)) { ready =>
        assertEquals(ready.completed, done)
        assertEquals(ready.installed, None)
        assertEquals(ready.unbound.size, 2)
        assertEquals(ready.startup.saved().adoption, Some(probed.adoption))
        (ready.unbound, ready.absent)
      }
      println(f"  start of the never-started import: ${(System.nanoTime() - started) / 1e9}%.3f s (load $load); absent collections: ${seen._2.size}")
      println(s"  server cost of one start (requests, bytes sent, documents returned, index keys examined, documents examined; the one serverStatus call included): ${serverCost(db).zip(asked).map(_ - _).mkString(", ")}")
      assertEquals(image(db), completed)
      assertEquals(written(db), ran)
      assertEquals(reader.built.get, 1)
      use(starting(w, reader, probed))(ready => assertEquals(ready.completed, done))
      assertEquals(image(db), completed)
      val catalog = w.catalog
      val saved = db.store().read(MongoSearchStartup.savedOn)
      val resolved = saved.resolve(EmbeddingResolution.declared(w.config, saved.adoption))
      def reopen(): String = intercept[DomainError](db.store().read(unit => MongoSearchStartup.reopenOn(unit, resolved, catalog))).code
      assertEquals(reopen(), "migration-required")
      assertEquals(image(db), completed)

      // An independent product write moves the head and a counter. The old probe is still the completion; the head is later.
      val before = head(db)
      db.store().write { unit => unit.admit(1L, 1L); Epochs.secure(unit, 1) }
      assert(head(db) > before)
      assertNotEquals(written(db), ran, "the counters of write commands see a write")
      val served = image(db)
      use(starting(w, reader, probed))(ready => assertEquals(ready.completed, done))
      assertEquals(image(db), served)
      assertEquals(probe(db).occurrence, probed.occurrence)

      // Both rules bound by the library's own operation: still no receipt, so the strict reopen refuses `config`, and the start accepts.
      db.store().write(unit => MongoManifestNamespaceBinding.checkOrBind(unit, w.indexes))
      assertEquals(rules(db).size, 2)
      val bound = image(db)
      assertEquals(reopen(), "config")
      use(starting(w, reader, probed)) { ready =>
        assertEquals(ready.unbound, Vector.empty[String])
        assertEquals(ready.installed, None)
      }
      assertEquals(image(db), bound)

      // The later serving installation is the native one; the start then reports the receipt that exists and nothing else.
      val witness = db.store().write(unit => MongoSearchStartup.installing(unit, resolved, catalog.preferred, None)(())._2)
      val installed = image(db)
      assertEquals(db.store().read(unit => MongoSearchStartup.reopenOn(unit, resolved, catalog)), witness)
      use(starting(w, reader, probed))(ready => assertEquals(ready.installed, Some(witness)))
      assertEquals(image(db), installed)
    } }
  }

  database.test("trusted inputs that differ from the import, a disk placement, a stale probe and a replaced database are refused by type and change nothing") { db =>
    timed("trusted inputs, stale probe, replaced database") { worlds(db) { w =>
      val reader = new Reader
      w.complete()
      val probed = probe(db)
      def declared(config: Config = w.config, bounds: Bounds = production, resolution: Option[EmbeddingResolution] = None): Unit =
        refused(db, Reason.Declaration)(run(starting(w, reader, probed, Some(config), bounds, resolution).use(delivered)))

      declared(w.config.copy(indexingPolicy = w.config.indexingPolicy.copy(defaultEnabled = !w.config.indexingPolicy.defaultEnabled)))
      declared(w.config.copy(users = w.config.users.map(u => u.copy(admin = !u.admin))))
      declared(w.config.copy(accounts = None))
      declared(w.config.copy(embedding = w.config.embedding.copy(revision = "another revision")))
      declared(bounds = Bounds(production.records / 2, production.bytes))
      declared(resolution = Some(EmbeddingResolution.declared(w.config, None)))
      // A self-consistent target of another run is still not the trusted one: the reader of the default composition was
      // reached only by the cases whose header agreed, and none of them ended in a handle.
      assert(reader.built.get > 0)

      // A disk placement is refused before the database is contacted and before any path is looked at.
      val nowhere = Path.of("does-not-exist", UUID.randomUUID().toString)
      val built = reader.built.get
      refused(db, Reason.Placement)(run(starting(w, reader, probed, placement = MongoSearchReady.Placement.Disk(nowhere)).use(delivered)))
      assert(Files.notExists(nowhere) && Files.notExists(nowhere.getParent))
      assertEquals(reader.built.get, built)

      // The ledger is changed after the probe, A to B to A: the old probe is another occurrence, and a new probe's
      // adoption is not the one the import's header names.
      val other = w.manifest.copy(space = w.manifest.space.copy(revision = "planted"))
      // The first time it happens while the observation is under way (as the importer is built): the observation's own
      // second reading sees another ledger.
      reader.during.set(Some(() => db.store().write { unit =>
        val ledger = new MongoManifestLedger(EmbeddingLedger.namespace).on(unit)
        ledger.adopt(other, ManifestSource.Declared, unit.now)
        ledger.adopt(w.manifest, ManifestSource.Declared, unit.now)
      }))
      assertEquals(intercept[MongoImportedStoreStart.Refused](run(starting(w, reader, probed).use(delivered))).reason, Reason.Moved)
      assertEquals(reader.during.get, None)
      assertEquals(db.rows(MongoRetrieval.Manifests).size, 3)
      refused(db, Reason.Moved)(run(starting(w, reader, probed).use(delivered)))
      val changed = probe(db)
      assertNotEquals(changed.occurrence, probed.occurrence)
      refused(db, Reason.Declaration)(run(starting(w, reader, changed).use(delivered)))
    } }
  }

  database.test("with the URI kept and the database replaced nothing is created, no importer is built, and a new import is another incarnation") { db =>
    // The URI is kept and the database replaced: nothing is created for it, no importer is built, and a new import of the
    // same name is another incarnation.
    timed("replaced database") { worlds(db) { w =>
      val reader = new Reader
      w.complete()
      val probed = probe(db)
      scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri))(_.getDatabase(db.name).drop())
      assertEquals(MongoInventory.read(db.endpoint, limits).objects, Vector.empty)
      refused(db, Reason.NotImported)(run(starting(w, reader, probed).use(delivered)))
      intercept[MongoImportedStoreStart.Refused](probe(db))
      assertEquals(MongoInventory.read(db.endpoint, limits).objects, Vector.empty)
      assertEquals(reader.built.get, 0)
      worlds(db) { second =>
        second.complete()
        refused(db, Reason.Moved)(run(starting(second, reader, probed).use(delivered)))
        val fresh = probe(db)
        assertNotEquals(fresh.occurrence, probed.occurrence)
        use(starting(second, reader, fresh))(ready => assertEquals(ready.completed.verified.reservation.id, second.id))
      }
    } }
  }

  database.test("a rule is exact or provably absent; a bad rule or an occupied unbound namespace is never absence") { db =>
    timed("rules") { worlds(db) { w =>
      val reader = new Reader
      w.complete()
      val probed = probe(db)
      def start(): Unit = use(starting(w, reader, probed))(ready => assertEquals(ready.completed.verified.reservation.id, w.id))
      start()
      db.store().write(unit => MongoManifestNamespaceBinding.checkOrBind(unit, w.indexes))
      assertEquals(rules(db).size, 2)
      start()
      val pieces = SessionProjection.piecesNamespace
      val rule = s"rule/${namespaceKey(pieces)}"
      val original = db.rows(MongoRetrieval.Layouts).find(_.getString("_id").getValue == rule).get
      // One namespace is occupied by a staged row and its rule is removed: neither an empty namespace nor an installation.
      val occupied = Doc("_id" -> Doc.text(s"w/${namespaceKey(pieces)}/planted"))
      put(db, MongoRetrieval.Staged, occupied)
      remove(db, MongoRetrieval.Layouts, rule)
      assert(db.rows(MongoRetrieval.Staged).contains(occupied) && !rules(db).contains(rule))
      refused(db, Reason.Registry)(run(starting(w, reader, probed).use(delivered)))
      // A rule that is present and different is not an absence either.
      val wrong = original.clone()
      wrong.put("revision", Doc.int(original.getInt32("revision").getValue + 1))
      put(db, MongoRetrieval.Layouts, wrong)
      assert(db.rows(MongoRetrieval.Layouts).contains(wrong))
      refused(db, Reason.Registry)(run(starting(w, reader, probed).use(delivered)))
      // Restored, then absent with the namespace empty: admissible again.
      put(db, MongoRetrieval.Layouts, original)
      remove(db, MongoRetrieval.Staged, occupied.getString("_id").getValue)
      start()
      remove(db, MongoRetrieval.Layouts, rule)
      assert(!rules(db).contains(rule))
      start()
      // A receipt with an absent rule is inconsistent present evidence.
      val saved = db.store().read(MongoSearchStartup.savedOn)
      val resolved = saved.resolve(EmbeddingResolution.declared(w.config, saved.adoption))
      db.store().write(unit => MongoSearchStartup.installing(unit, resolved, w.catalog.preferred, None)(()))
      assertEquals(rules(db).size, 2)
      remove(db, MongoRetrieval.Layouts, rule)
      refused(db, Reason.Registry)(run(starting(w, reader, probed).use(delivered)))
    } }
  }

  database.test("an empty database, a reserved import and a verified import are refused by type, and the import that continues is then started") { db =>
    timed("standings before completion") { worlds(db) { w =>
      val reader = new Reader
      // Nothing is made for a database that holds nothing.
      refused(db, Reason.NotImported)(probe(db))
      assertEquals(MongoInventory.read(db.endpoint, limits).objects, Vector.empty)
      val done = w.complete(
        reserved = () => refused(db, Reason.Standing)(probe(db)),
        verified = () => refused(db, Reason.Standing)(probe(db)))
      val found = probe(db)
      use(starting(w, reader, found))(ready => assertEquals(ready.completed, done))
    } }
  }

  database.test("a mode that still says Complete is no completion: planted damage is read back and refused by type, and restoring it starts again") { db =>
    timed("planted damage") { worlds(db) { w =>
      val reader = new Reader
      val done = w.complete()
      val probed = probe(db)
      val original = control(db)
      def start(): Unit = use(starting(w, reader, probed))(ready => assertEquals(ready.completed, done))
      def refusing(reason: MongoImportedStoreStart.Reason): Unit = {
        refused(db, reason)(run(starting(w, reader, probed).use(delivered)))
        refused(db, reason)(probe(db))
      }
      start()

      // The inspected head's nonce in the journal's last receipt, substituted. The control document still says Complete.
      val marker = db.rows(MongoTransferJournal.journal.name).find(_.getDocument("next").getString("phase").getValue == "ready").get
      val forged = db.rows(MongoTransferJournal.journal.name).find(_.get("_id") == marker.get("_id")).get
      forged.put("nonce", Doc.bytes(Array.fill[Byte](16)(7)))
      put(db, MongoTransferJournal.journal.name, forged)
      assert(db.rows(MongoTransferJournal.journal.name).exists(row => row.get("_id") == marker.get("_id") && row.get("nonce") == forged.get("nonce")))
      assertEquals(control(db), original)
      refusing(Reason.Evidence)
      put(db, MongoTransferJournal.journal.name, marker)
      assert(db.rows(MongoTransferJournal.journal.name).contains(marker))
      start()

      // The Verified head's generation, recorded only in the control document, moved off the chain.
      val chained = control(db)
      chained.getDocument("verified").put("generation", Doc.long(done.verified.verifiedHead.generation + 5L))
      put(db, MongoTransferJournal.control.name, chained)
      assertEquals(control(db).getDocument("verified").getInt64("generation").getValue, done.verified.verifiedHead.generation + 5L)
      refusing(Reason.Evidence)
      put(db, MongoTransferJournal.control.name, original)
      start()

      // The winning negative decision of this freeze, planted in the store's stored form beside a control that says Complete.
      val frozen = done.verified.reservation.frozen
      db.store().write { unit =>
        unit.admit(1L, 4L)
        MongoTransferJournal.disable(unit, Cancelling(frozen, UUID.randomUUID()), Disabled(frozen.request.id, done.verified.reservation.target, UUID.randomUUID()))
      }
      val negative = s"disabled/${frozen.request.id.value}"
      assert(db.rows(MongoTransferJournal.control.name).exists(_.getString("_id").getValue == negative))
      assertEquals(control(db), original)
      refusing(Reason.Standing)
      remove(db, MongoTransferJournal.control.name, negative)
      start()

      // A hand-off on a Store completion, then a Files reservation, then a file binding row: no directory is named in any.
      val handed = control(db)
      handed.put("handoff", Doc.text(UUID.randomUUID().toString))
      put(db, MongoTransferJournal.control.name, handed)
      assert(control(db).containsKey("handoff"))
      refusing(Reason.Placement)
      put(db, MongoTransferJournal.control.name, original)
      val files = control(db)
      files.getDocument("source").put("placement", Doc("version" -> Doc.int(FileLayout.Version), "archive" -> Doc.text(UUID.randomUUID().toString),
        "nonce" -> Doc.text(UUID.randomUUID().toString), "device" -> Doc.long(1L), "inode" -> Doc.long(1L)))
      put(db, MongoTransferJournal.control.name, files)
      assert(control(db).getDocument("source").get("placement").isDocument)
      refusing(Reason.Placement)
      put(db, MongoTransferJournal.control.name, original)
      db.store().write { unit =>
        unit.admit(1L, 4L)
        MongoFilePlacement.bindingRows.in(unit).insert(MongoFilePlacement.bindingRow(RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1L, 1L)))
      }
      assertEquals(db.rows(MongoFilePlacement.bindingRows.name).size, 1)
      refusing(Reason.Placement)
      remove(db, MongoFilePlacement.bindingRows.name, "archive")
      assertEquals(control(db), original)
      start()

      // The anchor of the reservation removed: a control document with no anchor is not the import's.
      val anchor = db.rows(MongoTransferJournal.anchor.name).head
      remove(db, MongoTransferJournal.anchor.name, anchor.getString("_id").getValue)
      assertEquals(db.rows(MongoTransferJournal.anchor.name), Vector.empty)
      refusing(Reason.Evidence)
      put(db, MongoTransferJournal.anchor.name, anchor)
      start()
    } }
  }

  database.test("a completed import one layout below the current layout is started; a transfer in flight at that layout, and a layout outside the range, are refused") { db =>
    timed("source layouts below the current one") { worlds(db) { w =>
      val reader = new Reader
      val first = new TransferCommandBindings.NativeRequest(w.trusted, w.archive, w.id, None, production)
      var layout: Option[Int] = None
      /** The header's layout as the store holds it, read back through the importer; then the standing under a build whose current layout is one above. */
      def inFlight(): Unit = {
        val found = run(MongoTransfer.open(db.endpoint, limits, MongoCommandEndpoint.deployment(first), production).use(_.standing(Some(w.id))))
        val header = found match {
          case TargetStanding.Reserved(r, _) => r.frozen.header
          case TargetStanding.Verified(v) => v.reservation.frozen.header
          case other => throw new AssertionError(s"expected a standing in flight, got $other")
        }
        layout = Some(header.sourceLayout)
        def reached(released: Int, current: Int): IO[Any] = MongoTransfer.open(db.endpoint, limits, MongoCommandEndpoint.deployment(first, released, current), production).use { importer =>
          found match {
            case TargetStanding.Reserved(r, p) => importer.checkedReopen(r, p).map(_ => ())
            case TargetStanding.Verified(v) => importer.checkedVerified(v).map(_ => ())
            case _ => IO.unit
          }
        }
        assertEquals(intercept[TransferFailure](run(reached(header.sourceLayout, header.sourceLayout + 1))).code, Refusal.SourceLayout)
        run(reached(header.sourceLayout, header.sourceLayout))
      }
      val done = w.complete(reserved = () => inFlight(), verified = () => inFlight())
      val stored = layout.getOrElse(fail("no standing in flight was read"))
      assertEquals(stored, done.verified.reservation.frozen.header.sourceLayout)
      val probed = probe(db)
      def start(released: Int, current: Int) = MongoImportedStoreStart.started(w.settings(), EmbeddingResolution.declared(w.config, Some(probed.adoption)), probed,
        production, reader.build, Placement.Store, MongoFilePlacement.Native, UnitSeam.none, released, current)
      use(start(stored, stored + 1))(ready => assertEquals(ready.completed, done))
      refused(db, Reason.Declaration)(run(start(stored + 1, stored + 2).use(delivered)))
      refused(db, Reason.Declaration)(run(start(stored - 2, stored - 1).use(delivered)))
    } }
  }
}
