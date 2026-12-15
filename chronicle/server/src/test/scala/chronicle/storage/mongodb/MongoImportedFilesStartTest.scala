package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.Wire
import chronicle.api.{ArchiveQuery, ArchiveSort, IngestRequest, Message, RawFile, SortDirection}
import chronicle.plugins.StoreLaunch
import chronicle.storage.clickhouse.SuccessorRootLockProbe
import chronicle.storage.files.{BoundedBlocks, CandidatePage, Cursor as DiskCursor, DiskByteFixture, DiskImmutableBytes, FileLayout, ImmutableBytes, ObjectId,
  OwnerIdentity, OwnerScope, RootBinding, Sha256, Shard}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.Manifest.IndexPolicy
import chronicle.storage.transfer.Fixtures as F
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path, StandardCopyOption}
import java.nio.file.attribute.{BasicFileAttributes, PosixFilePermissions}
import java.security.MessageDigest
import org.bson.BsonDocument
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingService}
import ponygirls.mongodb.{Doc, MongoInventory, MongoLimits, ServerSuite, TestDatabase, WriteUnit}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval}
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** A completed import of an archive whose upload bytes lie in a DIRECTORY, started on that directory. The import is REAL: the
  * default importer's Files composition, entered through the Files entrance of the command endpoint, reserves, copies, reads
  * back the directory's objects, verifies and completes from the fixtures' memory source (over a real directory, with the
  * command's loan as `MongoTransferFilesControlTest` makes it); the hand-off stamp is then published on the real directory
  * for the completion's own retirement, as `MongoSuccessorRootTest` does (the memory source's roots do not touch a
  * directory). The directory is compared through an independent recursive no-follow listing and the database through an
  * independent image, around every probe, refusal and admission; a plant is made in the stored form or in the directory and
  * read back before the product is called; a refusal is told by its type or code. */
final class MongoImportedFilesStartTest extends ServerSuite {
  import TransferCommandBindings.{FilesPlacement, NativeRequest, RootLoan}

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private val production = Bounds.Production
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"imported Files start case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  private val twin = "0123456789abcdef".getBytes(UTF_8)
  /** An empty file and a file of two objects of equal content. */
  private val usual: Vector[Vector[Array[Byte]]] = Vector(Vector.empty, Vector(twin, twin))

  /** The directory, as the family's own fixtures have it: a bound root, its objects, its paged inventory. */
  private final class Disk(val dir: DiskByteFixture.Root, val root: RootBinding, val disk: DiskImmutableBytes) {
    val inventory: PostgresTransferRoot.RootInventory = new PostgresTransferRoot.RootInventory {
      def shards(): Vector[Shard] = if (!Files.exists(dir.path.resolve("objects"))) Vector.empty else Using.resource(Files.list(dir.path.resolve("objects"))) { list =>
        list.iterator().asScala.map(p => Shard(Integer.parseInt(p.getFileName.toString, 16))).toVector
      }
      def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = disk.candidates(shard, after, limit)
    }
    def put(data: Array[Byte]): ObjectId = {
      val token = MongoFilePlacement.fresh(OwnerIdentity(UUID.randomUUID(), OwnerScope.Writer, UUID.randomUUID()))
      disk.withStaging(token)(disk.put(token, BoundedBlocks(data.length.toLong, None, data.grouped(ImmutableBytes.MaxBlockBytes)))).id
    }
  }

  /** The command's loan, as this suite makes it: it works only while the runner holds its exclusion. */
  private final class Loan(disk: Disk, source: StoreRetirement) extends RootLoan {
    @volatile var held = false
    private def denied[A]: IO[A] = IO.raiseError(TransferFailure(Refusal.RootAuthority))
    def borrowing[A](use: (PostgresTransferPreparation.RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = IO.defer {
      if (!held) denied
      else {
        val live = new AtomicBoolean(true)
        val check = IO(if (!held || !live.get()) throw TransferFailure(Refusal.RootAuthority))
        val lent = PostgresTransferPreparation.RootBorrow(PostgresFrozenTransferArchiveFiles.RootBytes(disk.root, disk.disk), check)
        (check *> use(lent, disk.inventory) <* check).guarantee(IO(live.set(false)))
      }
    }
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = IO.defer(if (!held) denied else source.exporting(bounds)(use))
    def holding[A](work: IO[A]): IO[A] = IO { held = true } *> work.guarantee(IO { held = false })
  }

  /** The in-memory source, with the hand-off that M1 requires of a Files completion: the one derived from the binding and the retirement. */
  private final class Derived(base: StoreRetirement, pin: RootBinding) extends StoreRetirement {
    def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = base.terminalEvidence(id).map { seen =>
      seen.standing match {
        case SourceStanding.Retired(r) => seen.copy(handoff = Some(RootAuthority.handoff(pin, r)))
        case _ => seen
      }
    }
    def finishPreparation(decision: TransferTerminal): IO[Unit] = base.finishPreparation(decision)
    def standing: IO[SourceStanding] = base.standing
    def freeze(request: FreezeRequest): IO[Frozen] = base.freeze(request)
    def beginCancel(id: FreezeId): IO[Cancelling] = base.beginCancel(id)
    def thaw(cancelling: Cancelling, disabled: Disabled, reclaim: Option[RootReclaim]): IO[SourceStanding] = base.thaw(cancelling, disabled, reclaim)
    def retire(reservation: Reservation, verified: Verified): IO[Retirement] = base.retire(reservation, verified)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  private def datum(json: io.circe.Json): Value = Value.SemanticJson(json)
  private def ref(bytes: Bytes): ValueRef = ValueRef(bytes.size.toLong, Digest.hash(bytes))

  /** The archive of the manifest, written by hand from what the directory holds: one legacy revision whose files are the
    * given objects, in the order given, with its search head. */
  private def archive(disk: Disk, owner: String, files: Vector[Vector[Array[Byte]]]): (Vector[Record], Map[ObjectId, Bytes], UUID) = {
    val rows = Vector.newBuilder[Record]
    val held = Map.newBuilder[ObjectId, Bytes]
    val source = UploadFixtures.source()
    val id = RevisionId(UUID.randomUUID(), 1)
    val old = ArchiveOrigin.Legacy(id)
    val message = Message("old", None, "user", "legacy body", None, 0)
    val named = files.zipWithIndex.map { (objects, index) =>
      val data: Bytes = objects.flatMap(_.toVector)
      (s"file-$index.txt", objects, data)
    }
    val request = UploadFixtures.request(source, 0, UploadFixtures.Content(List("{}"), List(message)))
      .copy(files = named.map((path, _, data) => RawFile(path, Wire.hash(new String(data.toArray, UTF_8)), new String(data.toArray, UTF_8))).toList)
    val json = Wire.encode(IngestRequest.codecJson, request).mapObject(_.remove("messages").remove("files"))
    rows ++= Vector(Record.Source(id.session, owner, Uploads.sourceKey(source), 1, None, false), Record.Origin(old, id.session, None, 1, 0),
      Record.Revision(id, UUID.randomUUID(), old, Some(request.digest), datum(json), None, 1, named.size),
      Record.Message(old, 0, message.id, datum(Wire.encode(Message.codecJson, message))))
    named.zipWithIndex.foreach { case ((path, objects, data), index) =>
      val file = FileId(old, index)
      rows += Record.RevisionFile(id, index, file, path, ref(data))
      rows += Record.File(file, ref(data))
      var at = 0L
      objects.foreach { chunk =>
        val part: Bytes = chunk.toVector
        val stored = disk.put(chunk)
        held += stored -> part
        rows += Record.FileExtent(file, at, stored, 0L, part.size.toLong, Digest.hash(part), disk.root)
        at += part.size
      }
    }
    val projected = MongoTransferSearchHeadsRows.projection(id.session, 1, owner, request, None)
    val searchId = MongoTransferSearchHeadsRows.index(id.session, 1)
    val described = MongoTransferSearchHeadsRows.description(projected)
    rows ++= Vector(
      Record.IndexExpectation(MongoTransferSearchHeadsRows.namespace, id.session, 0L, true, Some(owner), None, None, IndexPolicy.Install, Some(searchId), Some(described)),
      Record.IndexInstallation(searchId, 0L, None, None, projected.owners.toVector, projected.admissionOwner, InstallationState.Installed,
        projected.chunks.size, Digest.parse(MongoTransferSearchHeadsRows.progress(projected).digest), described, None, LexicalRule.id, None)) ++
      projected.chunks.zipWithIndex.map((c, slot) => MongoTransferSearchHeadsRows.piece(searchId, slot, c, owner))
    (rows.result(), held.result(), id.session)
  }

  /** One deployment (its key file lives as long as the world), its trusted authority, an adopted directory bound to the archive,
    * and the real import of a file-placed archive into the database, completed and stamped. */
  private final class World(val db: TestDatabase, val dir: DiskByteFixture.Root, keyDir: Path, indexing: IndexingPolicy) {
    val key: Path = keyDir.resolve("key")
    Files.writeString(key, "A" * 43)
    Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"))
    private val base = Product.config().copy(indexingPolicy = indexing)
    val config: Config = base.copy(users = base.users.take(1).map(_.copy(admin = true)), accounts = Some(AccountsConfig(true, Some(key.toString),
      SignupConfig(true, false, AccountsConfig.defaultMaxUsers), EnrollmentConfig(false, AccountsConfig.defaultEnrollmentTtlSeconds), None, Nil)))
    val manifest: EmbeddingManifest = EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None)
    val adopted: AdoptedManifest = AdoptedManifest(manifest, ManifestSource.Declared, F.now)
    val trusted: TransferCommandBindings.Authority = TransferCommandBindings.authority(config, adopted)
    val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
    val archiveId: UUID = UUID.randomUUID()
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val pin: RootBinding = { val reserved = dir.reserve(archiveId); dir.adopt(reserved); reserved }
    val owner: String = trusted.declaration.users.head.id
    val target: TransferCommandConfig.Target = TransferCommandConfig.Target.Mongo(db.endpoint, 3.seconds)
    /** The session the import carries. */
    var session: UUID = scala.compiletime.uninitialized

    /** The import, to Complete (then the hand-off stamp of its retirement on the real directory) or, with `until`, stopped by the
      * runner at that step (no stamp). The exclusive handle the import needs is closed before this returns: nothing of this world
      * holds the directory afterwards. */
    def complete(files: Vector[Vector[Array[Byte]]] = usual, until: Option[StoreMigration.Step] = None, beforeCopy: Boolean = false,
        history: Boolean = false): Option[Complete] = {
      val opened = dir.openExclusive(pin)
      val done = try {
        val disk = new Disk(dir, pin, opened)
        // A history's newest adoption is its third, at an earlier time than the fixtures' own: the header is made under that one.
        val bound = if (history) TransferCommandBindings.authority(config, AdoptedManifest(manifest, ManifestSource.Declared, F.now.minusSeconds(2L))) else trusted
        val header = bound.bindings.header(PostgresLifecycle.searchFillSchema._2, archiveId, id, Instant.EPOCH).copy(placement = Placement.Files(pin))
        val admitted = for { namespace <- Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace); user <- bound.declaration.users if user.enabled }
          yield Record.AdmissionAccount(namespace, user.id): Record
        val seeded = if (history) MongoTransferRegistryImportFixtures.history(config, 32) else MongoTransferRegistryImportFixtures.basic(config)
        val (rows, objects, imported) = archive(disk, owner, files)
        session = imported
        val seed = seeded.copy(header = header, records = seeded.records ++ admitted ++ rows ++
          (if (history) Vector.empty else Vector(MongoTransferRegistryImportFixtures.adoption(manifest, ManifestSource.Declared, 1L, F.now))), objects = objects)
        val notice: StoreMigration.Notice => IO[Unit] = {
          case StoreMigration.Notice.At(step) if until.contains(step) => IO.raiseError(TransferFailure(Refusal.Interrupted))
          case StoreMigration.Notice.At(StoreMigration.Step.Copy(_)) if beforeCopy => IO.raiseError(TransferFailure(Refusal.Interrupted))
          case _ => IO.unit
        }
        run(F.memory(seed, F.Options()).use { pair =>
          val source: StoreRetirement = new Derived(pair.source, pin)
          val loan = new Loan(disk, source)
          val roots: StoreRootTransfer = new StoreRootTransfer {
            def exclusively[B](asked: FreezeRequest)(work: RootTransferView => IO[B]): IO[B] =
              pair.roots.exclusively(asked) { view =>
                loan.holding(work(new RootTransferView {
                  def root: RootBinding = view.root
                  def requireUnchanged: IO[Unit] = view.requireUnchanged
                  def reclaim(cancelling: Cancelling, disabled: Disabled): IO[RootReclaim] = view.reclaim(cancelling, disabled)
                  def handoff(retirement: Retirement): IO[RootHandoff] = view.handoff(retirement).as(RootAuthority.handoff(view.root, retirement))
                }))
              }
          }
          MongoCommandEndpoint.filesOpener.open(target, new NativeRequest(bound, archiveId, id, None, production), new FilesPlacement(pin, loan)).use { native =>
            val asked = FreezeRequest(id, native.observed.identity, Placement.Files(pin))
            new StoreMigration(source, native.importer, Some(roots), archiveId, asked, production, IO.pure(false), notice).run.attempt
          }
        }) match {
          case Right(StoreMigration.Result.Finished(complete)) => Some(complete)
          case Left(_) if until.nonEmpty || beforeCopy => None
          case other => throw new AssertionError(s"expected Finished, got $other")
        }
      } finally opened.close()
      done.foreach(c => dir.publishHandoff(pin, Sha256(RootAuthority.handoffDigest(pin, c.retirement).hex)))
      done
    }
    def completed(): Complete = complete().getOrElse(throw new AssertionError("the import was stopped"))

    /** A completed STORE import in this database (its upload bytes in the database): what the Files entrance must answer by its placement. */
    def completeStore(): Complete = {
      val header = trusted.bindings.header(PostgresLifecycle.searchFillSchema._2, archiveId, id, Instant.EPOCH)
      val admitted = for { namespace <- Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace); user <- trusted.declaration.users if user.enabled }
        yield Record.AdmissionAccount(namespace, user.id): Record
      val seeded = MongoTransferRegistryImportFixtures.basic(config)
      val seed = seeded.copy(header = header, records = seeded.records ++ admitted :+ MongoTransferRegistryImportFixtures.adoption(manifest, ManifestSource.Declared, 1L, F.now))
      val first = new NativeRequest(trusted, archiveId, id, None, production)
      run(F.memory(seed, F.Options()).use { pair =>
        MongoTransfer.open(db.endpoint, ServerSuite.Limits, MongoCommandEndpoint.deployment(first), production).use { importer =>
          importer.targetId.flatMap { target =>
            new StoreMigration(pair.source, importer, None, archiveId, FreezeRequest(id, target, Placement.Store), production, IO.pure(false), _ => IO.unit).run
          }
        }
      }) match {
        case StoreMigration.Result.Finished(complete) => complete
        case other => throw new AssertionError(s"expected Finished, got $other")
      }
    }

    /** The launcher of the Files entrance over this world's directory, for the selection `selected` (the operator's pin). */
    def launch(reader: Reader, selected: RootBinding = pin, bounds: Bounds = production, location: DiskImmutableBytes.Location = dir.location,
        path: Path = dir.path): StoreLaunch =
      MongoSelectedStore.launchImportedFilesAt(NativeStoreSettings.Mongo(db.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(path)),
        location, selected, bounds, reader.of(selected))
    def stamp: Path = Using.resource(Files.list(dir.path))(_.iterator().asScala.toVector).find(_.getFileName.toString.startsWith(".handoff-v1-")).get
  }

  private def worlds[A](db: TestDatabase)(use: World => A): A = worlds(db, IndexingPolicy.defaults)(use)
  private def worlds[A](db: TestDatabase, indexing: IndexingPolicy)(use: World => A): A = {
    val keys = Files.createTempDirectory("chronicle-imported-files-key-")
    try DiskByteFixture.unbound(dir => use(new World(db, dir, keys, indexing))) finally {
      Files.deleteIfExists(keys.resolve("key")); Files.delete(keys)
    }
  }

  private final class Reader {
    val built = new java.util.concurrent.atomic.AtomicInteger(0)
    def of(pin: RootBinding): MongoImportedStoreStart.Reader = (store, endpoint, deployment, bounds) => {
      built.incrementAndGet(); MongoTransfer.overFiles(store, endpoint, deployment, bounds, pin)
    }
  }

  import ImportedFilesObservations.*

  private final case class Mark(dir: Vector[Entry], db: Image, ran: List[Long])
  private def mark(w: World): Mark = Mark(listing(w.dir.path), image(w.db), written(w.db))
  private def unchanged(w: World, before: Mark): Unit = {
    assertEquals(listing(w.dir.path), before.dir)
    assertEquals(image(w.db), before.db)
    assertEquals(written(w.db), before.ran)
  }
  /** The release's whole catalogue as the ruling of the first serving completes it, and the collections of it that a database holds. */
  private val declared: Vector[String] = (Catalogue.all ++ MongoExternalFileRows.collections).map(_.name).distinct
  private def absentNames(db: TestDatabase): Vector[String] = MongoImportedStoreEvidence.catalogue(MongoInventory.read(db.endpoint, MongoLimits.production))
  private def shapes(db: TestDatabase, among: Set[String] = declared.toSet): Map[String, (BsonDocument, Vector[BsonDocument])] =
    MongoInventory.read(db.endpoint, MongoLimits.production).objects.filter(o => among.contains(o.name))
      .map(o => o.name -> (o.options, o.indexes.sortBy(_.getString("name").getValue))).toMap
  /** Everything of the release's catalogue that a serving store holds: the collections the importer or the first serving made, as the
    * release declares them (Chronicle's, the file rows', the retrieval library's, the accounts' and the joined start's journals). */
  private val released: Set[String] = declared.toSet ++ MongoRetrieval.Collections.map(_._1) ++ ponygirls.auth.mongodb.MongoAccountTransferData.catalogue.keySet ++
    Vector(MongoPiecesJournalDocs.collection, MongoPiecesSweepNotices.collection, MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection).map(_.name)
  /** What the transfer and the import own, which a serving never touches: the transfer's control, the file rows of the directory's
    * extents and binding, and the content and upload rows the import copied. */
  private val owned : Set[String] = (Vector(MongoTransferJournal.control, MongoTransferJournal.journal, MongoTransferJournal.anchor, MongoFilePlacement.bindingRows) ++
    MongoExtentRows.collections ++ ContentPorts.collections ++ UploadRows.collections).map(_.name).toSet
  /** The first serving installed search: the directory is as the import left it, the head moved, no document of a collection that
    * existed is gone, what the transfer and the import own is exactly as it was, and every collection that was made is one of the release's.
    * The image `before` is the import's, `after` the store's with the first handle lent and no user write made. */
  private def installedOnly(w: World, before: Mark, gained: Map[String, Set[String]] = Map.empty): Unit = {
    assertEquals(listing(w.dir.path), before.dir)
    val after = image(w.db)
    println(s"  collections whose documents the first serving rewrote: ${rewrittenIn(before.db, after).toVector.sorted}")
    assertEquals(installationOf(before.db, after, owned, released, gained, Some(installationRewrites)), Vector.empty[String])
  }
  /** The collections in which the first serving rewrites a document that existed, as the printed observation of its run shows them: the
    * counters of the epochs (the security counter moves with the account installation), the accounts' fingerprint rows that the
    * installation of the declared directory writes, and the store's own head document, which every committed unit moves. The users, the
    * registry, the ledger, the transfer's control and journal and the retrieval's rows are not rewritten. */
  private val installationRewrites: Set[String] = Set(Epochs.collection.name, "ponygirls_account_fingerprints", "ponygirls_store")
  private def settingsOf(w: World, limits: Limits, runtime: MongoLimits = MongoLimits.production): MongoSearchReady.Settings =
    MongoSearchReady.Settings(w.db.endpoint, w.config, runtime, limits, MongoSearchReady.Placement.Disk(w.dir.path))
  /** The checked acquisition alone (the start's proof, before any activation): the directory, the image and the write counters are the
    * import's, and no installation exists. */
  private def acquired[A](w: World, reader: Reader)(body: (MongoImportedStoreStart.Probe, MongoImportedStoreStart.Ready) => A): A = {
    val probed = run(MongoImportedFilesStart.observe(w.db.endpoint, MongoLimits.production, w.pin))
    val settings = settingsOf(w, Limits.production)
    run(MongoSuccessorRoot.resource(w.db.endpoint, MongoLimits.production, w.dir.location, w.pin).use { bytes =>
      MongoImportedStoreStart.started(settings, EmbeddingResolution.declared(w.config, Some(probed.adoption)), probed, production, reader.of(w.pin),
        Placement.Files(w.pin), new MongoFilePlacement.External(w.pin, bytes, settings.limits), UnitSeam.none).use(ready => IO.blocking(body(probed, ready)))
    })
  }

  /** `work` is refused by `code`, and the directory and the database are as they were, entry by entry and document by document, with
    * no write command run. */
  private def refusing(w: World, code: String)(work: => Any): Unit = {
    val before = mark(w)
    assertEquals(intercept[DomainError](work).code, code)
    unchanged(w, before)
  }
  private def row(db: TestDatabase, collection: String, id: String): BsonDocument = db.rows(collection).find(_.getString("_id").getValue == id).get
  private def control(db: TestDatabase): BsonDocument = row(db, MongoTransferJournal.control.name, "target")
  private def put(db: TestDatabase, collection: String, document: BsonDocument): Unit =
    db.store().write { unit => unit.admit(1L, 8L); unit.in(collection).put(document) }
  private def remove(db: TestDatabase, collection: String, id: String): Unit =
    db.store().write { unit => unit.admit(1L, 8L); assert(unit.in(collection).delete(id)) }

  // ---- serving through the launcher -------------------------------------------------------------------------------------------

  /** One serving of an observation: resolve on it, start, hand the served store to `body`, release. */
  private def serveWith[A](observed: StoreLaunch.Observation, configured: Config, chosen: Option[EmbeddingResolution])(body: MongoSelectedStore => A): A = {
    val resolution = chosen.getOrElse(EmbeddingResolution.declared(configured, observed.saved))
    run(observed.resolve(resolution).serving(configured, EmbeddingIdentity.declared(resolution, _ => ())).start
      .use(started => IO.blocking(body(started.value.asInstanceOf[MongoSelectedStore]))))
  }
  private def observe(launch: StoreLaunch): StoreLaunch.Observation = run(launch.waited.use(identity))
  private def serveObserved[A](w: World, observed: StoreLaunch.Observation)(body: MongoSelectedStore => A): A = serveWith(observed, w.config, None)(body)
  private def serve[A](w: World, launch: StoreLaunch)(body: MongoSelectedStore => A): A = serveObserved(w, observe(launch))(body)

  private val question = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "a question", 1)
  private val answered = question ++ UploadFixtures.pi("a1", "u1", "assistant", "an answer", 2)
  private def raw(served: MongoSelectedStore, owner: String, session: UUID): List[String] =
    served.storage.raws(1 << 20).raw(owner, session, Some(1)).files.map(_.content)
  private val inherited = List("", "0123456789abcdef0123456789abcdef")
  private def queue(db: TestDatabase): Vector[(Int, String, Option[String])] = db.rows(JobDocs.collection.name).map { job =>
    (job.getInt32("revision").getValue, job.getString("state").getValue, Option(job.get("error")).filter(_.isString).map(_.asString.getValue))
  }.sortBy(job => (job._1, job._2))
  private def code(work: => Any): String = intercept[DomainError](work).code

  database.test("the existing launcher entrances still refuse a completed Files import, whichever placement the operator selects") { db =>
    timed("existing entrances") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      val onDisk = NativeStoreSettings.Mongo(db.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(w.dir.path))
      val inStore = NativeStoreSettings.Mongo(db.endpoint, 30.seconds, NativeStoreSettings.Placement.InStore)
      val before = mark(w)
      Vector(inStore, onDisk).foreach { selected =>
        assertEquals(code(serve(w, MongoSelectedStore.launchOver(selected, None, MongoTransfer.over))(_ => ())), "store-placement")
        assertEquals(code(serve(w, MongoSelectedStore.launch(selected))(_ => ())), "store-placement")
      }
      unchanged(w, before)
      // The Files entrance takes a directory: a selection without one is refused when it is built, before anything is read.
      assertEquals(intercept[DomainError](MongoSelectedStore.launchImportedFiles(inStore, w.pin, production)).code, "store-placement")
      assertEquals(reader.built.get, 0)
    } }
  }

  database.test("a never-started import is observed once, started under the directory's lease, read, written and reopened; admission changes nothing") { db =>
    timed("serve, read, write, reopen") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      val launch = w.launch(reader)
      val headBefore = head(db)
      val before = mark(w)
      val probe = SuccessorRootLockProbe.on(w.dir.path)

      // ONE database-only observation: nothing of the directory is read or held, nothing is written, and no importer is built.
      val observed = observe(launch)
      assertEquals(observed.saved, Some(w.adopted))
      assertEquals(reader.built.get, 0)
      unchanged(w, before)
      probe.assertAvailable(shared = false, available = true)

      // The checked acquisition alone writes nothing and holds no installation: the directory, the image and the write counters are the import's.
      acquired(w, new Reader) { (_, ready) =>
        assertEquals(ready.installed, None)
        assertEquals(receipt(db), None)
        assertEquals(ruled(db).size, 1)
        unchanged(w, before)
      }
      unchanged(w, before)

      // The start, under the lease. At the moment the handle exists the first serving has installed search, and nothing else of the import changed.
      var newSession = Option.empty[UUID]
      serveObserved(w, observed) { served =>
        installedOnly(w, before)
        assertEquals(reader.built.get, 1)
        // A holder that excludes a shared one is excluded for as long as the handle lives, and a shared one is not.
        probe.assertAvailable(shared = true, available = true)
        probe.assertAvailable(shared = false, available = false)
        assertEquals(raw(served, w.owner, w.session), inherited)
        // A normal file-backed write, and its read: not the admission's. Work in flight is left behind it (a claimed job, then a newer head).
        val identity = UploadFixtures.source()
        val first = served.storage.ingest(w.owner, UploadFixtures.request(identity, 0, question))
        val claimed = served.storage.claim(w.catalog.knownProfiles, ClaimScope.Owner(w.owner), 300).getOrElse(fail("the first revision's job was not claimable"))
        assertEquals(claimed.jobId, first.jobId)
        served.storage.ingest(w.owner, UploadFixtures.request(identity, 1, answered))
        assertEquals(served.storage.raws(1 << 20).raw(w.owner, first.sessionId, Some(2)).files.map(_.content), List(answered.raw))
        newSession = Some(first.sessionId)
        assertEquals(raw(served, w.owner, w.session), inherited)
      }
      probe.assertAvailable(shared = false, available = true)
      // What the write left of the catalogue: every collection of the release that now exists has exactly its declared shape.
      MongoImportedStoreEvidence.catalogue(MongoInventory.read(db.endpoint, MongoLimits.production))
      val after = listing(w.dir.path)
      // Every entry the import left is there, the same inode and, for a file, the same links, length and bytes; objects were added.
      before.dir.foreach { kept =>
        val now = after.find(_._1 == kept._1).getOrElse(fail(s"an inherited entry is gone: ${kept._1}"))
        assertEquals((now._2, now._3, now._4), (kept._2, kept._3, kept._4))
        if (kept._2 == "file") assertEquals(now, kept)
      }
      assert(after.size > before.dir.size)
      assert(head(db) > headBefore)
      val planted = queue(db)
      assertEquals(planted.map(_._1), Vector(1, 2))

      // Release and reopen at the later head: nothing of the directory changes by the start, the inherited bytes and the write are
      // there, and the restart repairs the claimed job of the older revision as every serving of an ordinary archive does.
      val reopened = w.launch(reader)
      val mid = mark(w)
      serve(w, reopened) { served =>
        assertEquals(listing(w.dir.path), mid.dir)
        assertEquals(raw(served, w.owner, w.session), inherited)
        assertEquals(served.storage.raws(1 << 20).raw(w.owner, newSession.get, Some(2)).files.map(_.content), List(answered.raw))
      }
      assertEquals(listing(w.dir.path), mid.dir)
      assertNotEquals(queue(db), planted)
      assertEquals(queue(db).head, (1, JobState.Failed.toString, Some(Jobs.supersededRevision)))
    } }
  }
  /** The installation of search, read by a client of the fixture's own and by the library's own checks, never by the product's start:
    * the receipt row (its fields and the whole root it binds), the rules of both namespaces, and the collections the joined start makes. */
  private def receipt(db: TestDatabase): Option[BsonDocument] = db.rows(Layout.collection.name).find(_.getString("_id").getValue == "chronicle-search-installation")
  private def ruled(db: TestDatabase): Set[String] = db.rows(MongoRetrieval.Layouts).map(_.getString("_id").getValue).filter(_.startsWith("rule/")).toSet

  database.test("the first serving installs search before any user write: the receipt binds the whole selected root, both namespace rules are exact, and the joined catalogue is held") { db =>
    timed("installation at the first serving") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      assertEquals(receipt(db), None)
      // The import itself bound one namespace's rule (the heads', which its search heads need); the pieces' is the serving's.
      assertEquals(ruled(db).size, 1)
      val observed = observe(w.launch(reader))
      serveObserved(w, observed) { served =>
        // Before the first user write of this handle: what the serving left, as the database itself holds it. Every absence is named.
        val problems = Vector.newBuilder[String]
        receipt(db) match {
          case None => problems += "no installation receipt"
          case Some(row) =>
            if (row.get("fileRoot") != Doc.bytes(w.pin.encode)) problems += "the receipt does not bind the whole selected root"
            if (row.get("profile") != Doc.text(w.catalog.preferred.profile)) problems += "the receipt names another profile"
            if (row.get("manifest") != Doc.text(Wire.hash(w.manifest.json.noSpaces))) problems += "the receipt names another manifest"
        }
        if (ruled(db).size != 2) problems += s"namespace rules held: ${ruled(db).size} of 2"
        if (db.store().read(unit => MongoSearchStartup.rulesOn(unit, w.catalog.preferred)).map(_._2) != Vector(true, true)) problems += "a namespace rule is not bound and exact"
        // Every collection of the release's catalogue is held with its declared shape: the joined start's journals and the retrieval's too.
        problems ++= absentNames(db).map(name => s"collection absent: $name")
        assertEquals(problems.result(), Vector.empty[String])
        assertEquals(raw(served, w.owner, w.session), inherited)
      }
    } }
  }

  private def sessionsOf(served: MongoSelectedStore, w: World, reader: String): List[UUID] = {
    val door = ManifestArchiveMongoDoorAdapter.door(served.storage, w.config, w.catalog.preferred)
    val query = ArchiveQuery(s"user:${w.owner}", ArchiveSort.LastTimestamp, SortDirection.Desc, None, ArchiveSearchPolicy.maximumPageSize, true)
    door.browse(reader, query, ArchiveExpression.parse(query.expression), Nil).rows.map(_.head.id)
  }

  /** Served, released, and served AGAIN (ruling D): through the second handle the inherited bytes and a session written through the first
    * are read, another revision is written and read back, the inherited session is found by its owner and not by a stranger; the receipt
    * is the first serving's own, the rules are as it left them, and nothing is made again. */
  private def restarted(db: TestDatabase, history: Boolean): Unit = worlds(db) { w =>
    w.complete(history = history).getOrElse(fail("the import was stopped"))
    servedTwice(w, new Reader, ())(())
  }
  /** The same over a world whose import is complete: `afterFirst` runs once the first handle is released and before the second serves. */
  private def servedTwice(w: World, reader: Reader, installed: => Unit)(afterFirst: => Unit): Unit = {
    val probe = SuccessorRootLockProbe.on(w.dir.path)
    val identity = UploadFixtures.source()
    val first = serve(w, w.launch(reader)) { served =>
      installed
      val ingested = served.storage.ingest(w.owner, UploadFixtures.request(identity, 0, question))
      assertEquals(raw(served, w.owner, ingested.sessionId), List(question.raw))
      ingested.sessionId
    }
    probe.assertAvailable(shared = false, available = true)
    val db = w.db
    val receipted = receipt(db).getOrElse(fail("the first serving wrote no installation receipt"))
    val rules = ruled(db)
    val standing = standingOf(db)
    afterFirst
    assertEquals(rules.size, 2)
    val made = written(db).slice(4, 8) // create, createIndexes, drop, dropIndexes
    val mid = mark(w)
    serve(w, w.launch(reader)) { served =>
      // Nothing is installed again: the receipt and the rules are the first serving's, no collection or index is made, none is absent.
      assertEquals(receipt(db), Some(receipted))
      assertEquals(ruled(db), rules)
      // The transfer's control and journal, the ledger and the registry are the first serving's: a restart re-adopts and re-registers nothing.
      assertEquals(standingOf(db), standing)
      assertEquals(written(db).slice(4, 8), made)
      assertEquals(absentNames(db), Vector.empty[String])
      assertEquals(listing(w.dir.path), mid.dir)
      probe.assertAvailable(shared = false, available = false)
      // Read: the inherited bytes and the first handle's write. Write another revision and read it back.
      assertEquals(raw(served, w.owner, w.session), inherited)
      assertEquals(raw(served, w.owner, first), List(question.raw))
      served.storage.ingest(w.owner, UploadFixtures.request(identity, 1, answered))
      assertEquals(served.storage.raws(1 << 20).raw(w.owner, first, Some(2)).files.map(_.content), List(answered.raw))
      // Search: the inherited session is found by its owner, and a reader that is no user of the archive is denied it.
      assert(sessionsOf(served, w, w.owner).contains(w.session))
      assertEquals(sessionsOf(served, w, "stranger"), List.empty[UUID])
    }
    probe.assertAvailable(shared = false, available = true)
    assertEquals(receipt(db), Some(receipted))
  }
  /** The documents of the transfer's control, journal and anchor, of the manifest ledger and of the registry (spaces, profiles, owner targets, changes). */
  private def standingOf(db: TestDatabase): Map[String, Set[BsonDocument]] =
    Vector(MongoTransferJournal.control.name, MongoTransferJournal.journal.name, MongoTransferJournal.anchor.name, MongoRetrieval.Manifests, Registry.spaces.name,
      Registry.profiles.name, Targets.collection.name, SpaceChanges.collection.name).map(name => name -> db.rows(name).toSet).toMap

  database.test("restart: serve, release, serve again; the inherited and the new bytes are read, a revision is written, the owner searches and a stranger is denied; the receipt is the first serving's") { db =>
    timed("restart, search") { restarted(db, history = false) }
  }

  database.test("restart of an import whose registry holds an earlier space: the same, through a second handle") { db =>
    timed("restart, earlier space") { restarted(db, history = true) }
  }

  // ---- a first serving killed between the two statements that make retrieval_sources ---------------------------------------------

  private val sources = MongoRetrieval.Sources
  /** `retrieval_sources` as the retrieval library declares it: two secondary indexes, made by the statement after its creation. */
  private val sourceIndexes = MongoRetrieval.Collections.toMap.apply(sources)
  private def driver[A](db: TestDatabase)(use: com.mongodb.client.MongoDatabase => A): A =
    Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri))(client => use(client.getDatabase(db.name)))
  /** A collection as a client of the fixture's own lists it now: its kind, identity, options, the name and key of each index, and its document count. */
  private final case class Held(kind: String, uuid: UUID, options: BsonDocument, indexes: Vector[(String, BsonDocument)], rows: Long)
  private def held(db: TestDatabase, name: String): Option[Held] = driver(db) { named =>
    Option(named.listCollections(classOf[BsonDocument]).filter(new BsonDocument("name", new org.bson.BsonString(name))).first()).map { info =>
      val indexes = Vector.newBuilder[(String, BsonDocument)]
      named.getCollection(name, classOf[BsonDocument]).listIndexes(classOf[BsonDocument]).forEach { index => indexes += index.getString("name").getValue -> index.getDocument("key"); () }
      Held(info.getString("type").getValue, info.getDocument("info").getBinary("uuid").asUuid(), info.getDocument("options"), indexes.result(), named.getCollection(name).countDocuments())
    }
  }
  private val onlyId = Vector("_id_" -> new BsonDocument("_id", new org.bson.BsonInt32(1)))
  /** The collection a creation killed before its indexes leaves, made by the fixture's own driver and read back: its identity. */
  private def bare(db: TestDatabase, name: String): UUID = {
    driver(db)(_.createCollection(name))
    val found = held(db, name).getOrElse(fail(s"$name was not made"))
    assertEquals((found.kind, found.options, found.indexes, found.rows), ("collection", new BsonDocument(), onlyId, 0L))
    found.uuid
  }

  database.test("the bare empty retrieval_sources of a first serving killed between its two statements is finished by the next serving: the planted collection keeps its identity and gains its declared indexes, and it is served again") { db =>
    timed("interrupted retrieval sources") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      // The first serving makes it and no transfer family does: listed as absent, then made alone as a creation killed after its first statement leaves it.
      assertEquals(held(db, sources), None)
      assertEquals(receipt(db), None)
      val planted = bare(db, sources)
      assertEquals(db.rows(sources), Vector.empty)
      val before = mark(w)
      // The first serving changes nothing that existed but the shell, which gains its declared indexes on its own identity.
      try servedTwice(w, reader, installedOnly(w, before, Map(sources -> sourceIndexes.map(_.name).toSet))) {
        val found = held(db, sources).getOrElse(fail("retrieval_sources is gone"))
        assertEquals((found.uuid, found.options), (planted, new BsonDocument()))
        assertEquals(found.indexes.map(_._1).toSet, Set("_id_") ++ sourceIndexes.map(_.name))
        assertEquals(absentNames(db), Vector.empty[String])
      } catch { case refused: DomainError => fail(s"the serving of the interrupted creation was refused: ${refused.code}") }
      assertEquals(held(db, sources).map(_.uuid), Some(planted))
      assertEquals(absentNames(db), Vector.empty[String])
    } }
  }

  private def makeIndex(db: TestDatabase, name: String, keys: org.bson.conversions.Bson, index: String): Unit =
    driver(db)(_.getCollection(name).createIndex(keys, new com.mongodb.client.model.IndexOptions().name(index)))
  private def namesOf(db: TestDatabase, name: String): Option[Vector[String]] = held(db, name).map(_.indexes.map(_._1))

  database.test("a bare retrieval_sources is finished only as exactly that: a document, one secondary index, an unrelated index, a collation and a receipt keep the refusal of the directory route") { db =>
    timed("retrieval sources refused") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      var shell = bare(db, sources)
      var original = held(db, sources)
      def refused(): Unit = refusing(w, "store-catalogue")(serve(w, w.launch(reader))(_ => fail("a handle was delivered")))
      def restored(): Unit = assertEquals(held(db, sources), original)
      val planted = new BsonDocument("_id", new org.bson.BsonString("planted"))

      // One document: refused, and the plant removed alone restores the bare shell.
      driver(db)(_.getCollection(sources, classOf[BsonDocument]).insertOne(planted))
      assertEquals(held(db, sources).map(_.rows), Some(1L))
      refused()
      driver(db)(_.getCollection(sources, classOf[BsonDocument]).deleteOne(planted))
      restored()
      // One of the two declared secondary indexes, either, but not both.
      sourceIndexes.foreach { index =>
        makeIndex(db, sources, index.keys, index.name)
        assertEquals(namesOf(db, sources), Some(Vector("_id_", index.name)))
        refused()
        driver(db)(_.getCollection(sources).dropIndex(index.name))
        restored()
      }
      // An unrelated index instead of the declared ones.
      makeIndex(db, sources, new BsonDocument("other", new org.bson.BsonInt32(1)), "other")
      assertEquals(namesOf(db, sources), Some(Vector("_id_", "other")))
      refused()
      driver(db)(_.getCollection(sources).dropIndex("other"))
      restored()
      // A collation: another collection of the same name, made so.
      driver(db)(_.getCollection(sources).drop())
      driver(db)(_.createCollection(sources, new com.mongodb.client.model.CreateCollectionOptions().collation(com.mongodb.client.model.Collation.builder().locale("en").build())))
      assert(held(db, sources).exists(_.options.containsKey("collation")))
      refused()
      driver(db)(_.getCollection(sources).drop())
      shell = bare(db, sources)
      original = held(db, sources)

      // Each refusal left the shell as it was: the serving that follows delivers, on the very collection that was planted.
      serve(w, w.launch(reader))(_ => ())
      assertEquals(held(db, sources).map(found => (found.uuid, found.indexes.map(_._1).toSet)), Some((shell, Set("_id_") ++ sourceIndexes.map(_.name))))
      assert(receipt(db).nonEmpty)
      assertEquals(absentNames(db), Vector.empty[String])
      // The store now holds its receipt: the same missing indexes are damage, not an interrupted creation, each alone and both.
      sourceIndexes.foreach { index =>
        driver(db)(_.getCollection(sources).dropIndex(index.name))
        assertEquals(namesOf(db, sources).map(_.contains(index.name)), Some(false))
        refused()
        makeIndex(db, sources, index.keys, index.name)
        assertEquals(absentNames(db), Vector.empty[String])
      }
      sourceIndexes.foreach(index => driver(db)(_.getCollection(sources).dropIndex(index.name)))
      assertEquals(held(db, sources).map(_.indexes), Some(onlyId))
      refused()
      sourceIndexes.foreach(index => makeIndex(db, sources, index.keys, index.name))
      serve(w, w.launch(reader))(_ => ())
      assertEquals(held(db, sources).map(_.uuid), Some(shell))
    } }
  }

  database.test("a bare collection that the transfer makes and indexes is no interrupted creation, beside a bare retrieval_sources that is: the directory route keeps the refusal") { db =>
    timed("transfer-made shell refused") { worlds(db) { w =>
      w.completed()
      val journal = MongoPiecesJournalDocs.collection
      assertEquals(held(db, journal.name).map(_.indexes.map(_._1).toSet), Some(Set("_id_") ++ journal.indexes.map(_.name)))
      // The collection as a killed creation would leave it, identity another's: bare and empty. Nothing of the transfer is left to find.
      driver(db)(_.getCollection(journal.name).drop())
      bare(db, journal.name)
      def refused(): Unit = refusing(w, "store-catalogue")(serve(w, w.launch(new Reader))(_ => fail("a handle was delivered")))
      refused()
      bare(db, sources)
      refused()
    } }
  }

  database.test("the scoped successor check holds only for the import it was derived from, and the ordinary check still refuses that database") { db =>
    timed("scoped check") { worlds(db) { w =>
      w.completed()
      acquired(w, new Reader) { (probed, ready) =>
        val authority = MongoSuccessorSearchPlacement.derive(probed, ready, w.pin)
        def judged(): Unit = db.store().read(unit => authority.requirePlacement(unit))
        def refusedAs(reason: MongoImportedStoreStart.Reason): Unit = assertEquals(intercept[MongoImportedStoreStart.Refused](judged()).reason, reason)
        judged()
        // The ordinary check is not weakened: it refuses the same database, which holds the transfer's control, whatever the successor check says.
        assertEquals(intercept[DomainError](db.store().read(unit => MongoFilePlacement.requirePlacement(unit, Some(w.pin)))).code, "file-placement")
        // No authority is derived for another root than the one the proved import is over.
        assertEquals(intercept[MongoImportedStoreStart.Refused](MongoSuccessorSearchPlacement.derive(probed, ready, other(w.pin))).reason, MongoImportedStoreStart.Reason.Placement)

        // The binding row is gone, then another root's; restored, the check passes again.
        val binding = MongoFilePlacement.bindingRows.name
        val stored = row(db, binding, "archive")
        remove(db, binding, "archive")
        assertEquals(db.rows(binding), Vector.empty)
        refusedAs(MongoImportedStoreStart.Reason.Placement)
        put(db, binding, MongoFilePlacement.bindingRow(other(w.pin)))
        assertNotEquals(row(db, binding, "archive"), stored)
        refusedAs(MongoImportedStoreStart.Reason.Placement)
        put(db, binding, stored)
        assertEquals(row(db, binding, "archive"), stored)
        judged()

        // A native payload beside the directory's bytes.
        val planted = Doc("_id" -> Doc.text("planted"))
        put(db, RawStrides.collection.name, planted)
        assert(db.rows(RawStrides.collection.name).contains(planted))
        refusedAs(MongoImportedStoreStart.Reason.Placement)
        remove(db, RawStrides.collection.name, "planted")
        judged()

        // The control document is not the proved one (a hand-off that is another's), then restored.
        val untouched = control(db)
        val handed = untouched.clone()
        handed.put("handoff", Doc.text(UUID.randomUUID().toString))
        put(db, MongoTransferJournal.control.name, handed)
        assertNotEquals(control(db), untouched)
        refusedAs(MongoImportedStoreStart.Reason.Moved)
        put(db, MongoTransferJournal.control.name, untouched)
        assertEquals(control(db), untouched)
        judged()

        // The ledger moves, A to B to A: the proved newest adoption is not the newest any more.
        val moved = w.manifest.copy(space = w.manifest.space.copy(revision = "planted"))
        db.store().write { unit =>
          val ledger = new MongoManifestLedger(EmbeddingLedger.namespace).on(unit)
          ledger.adopt(moved, ManifestSource.Declared, unit.now)
          ledger.adopt(w.manifest, ManifestSource.Declared, unit.now)
        }
        refusedAs(MongoImportedStoreStart.Reason.Moved)
      }
    } }
  }

  /** The place around the installing unit of the first serving: `plant` runs on the serving thread when the unit is about to begin, after the
    * handle was lent and after every check before the unit, and before the unit's snapshot, so that the unit that decides sees it. */
  private final class Installing extends UnitSeam {
    @volatile var plant: () => Unit = () => ()
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
    override def archiveInstallation[A](work: WriteUnit => A): WriteUnit => A = { plant(); work }
  }

  database.test("damage planted at the installing unit, after the handle was lent and every check before it, is refused by the code of what was found: no handle, receipt or rule, and the lease is released") { db =>
    timed("fault at the installing unit") { worlds(db) { w =>
      val done = w.completed()
      val reader = new Reader
      val seam = new Installing
      val probe = SuccessorRootLockProbe.on(w.dir.path)
      def serving[A](body: MongoSelectedStore => A): A = {
        val probed = run(MongoImportedFilesStart.observe(w.db.endpoint, MongoLimits.production, w.pin))
        run(MongoImportedFilesStart.serveAround(settingsOf(w, Limits.production), EmbeddingResolution.declared(w.config, Some(probed.adoption)), probed, production, w.dir.location,
          w.pin, reader.of(w.pin), _ => (), seam).use(startup => IO.blocking(body(new MongoSelectedStore(startup.storage, startup.catalog)))))
      }
      /** The damage is made and read back by `plant`, the serving is refused by `reason`, and nothing but the damage differs: `restore` undoes it. */
      def refusedAs(reason: MongoImportedStoreStart.Reason, plant: => Unit, restore: => Unit): Unit = {
        var planted = Option.empty[Mark]
        var atPlant = Option.empty[BsonDocument]
        seam.plant = () => { plant; planted = Some(mark(w)); atPlant = receipt(db) }
        assertEquals(intercept[MongoImportedStoreStart.Refused](serving(_ => fail("a handle was delivered"))).reason, reason)
        assert(planted.nonEmpty, "the unit was not reached")
        unchanged(w, planted.get)
        assertEquals(receipt(db), atPlant)
        assertEquals(ruled(db).size, 1)
        probe.assertAvailable(shared = false, available = true)
        restore
      }
      val binding = MongoFilePlacement.bindingRows.name
      val anchor = MongoTransferJournal.anchor.name
      val receipted = Layout.collection.name
      val stamp = "chronicle-search-installation"

      // The anchor names another reservation: evidence.
      val anchored = db.rows(anchor).head
      val replaced = anchored.clone()
      replaced.put("binding", new org.bson.BsonBinary(anchored.getBinary("binding").getData.map(b => (b ^ 1).toByte)))
      refusedAs(MongoImportedStoreStart.Reason.Evidence, { put(db, anchor, replaced); assertEquals(db.rows(anchor).head, replaced) }, { put(db, anchor, anchored); assertEquals(db.rows(anchor).head, anchored) })
      // The binding row is another root's: placement. A receipt that binds another root: placement.
      val bound = row(db, binding, "archive")
      refusedAs(MongoImportedStoreStart.Reason.Placement, { put(db, binding, MongoFilePlacement.bindingRow(other(w.pin))); assertNotEquals(row(db, binding, "archive"), bound) },
        { put(db, binding, bound); assertEquals(row(db, binding, "archive"), bound) })
      val foreign = Doc("_id" -> Doc.text(stamp), "fileRoot" -> Doc.bytes(other(w.pin).encode))
      refusedAs(MongoImportedStoreStart.Reason.Placement, { put(db, receipted, foreign); assertEquals(row(db, receipted, stamp), foreign) }, { remove(db, receipted, stamp); assertEquals(receipt(db), None) })
      // The journal's receipts cannot be read: evidence.
      val journal = db.rows(MongoTransferJournal.journal.name)
      assert(journal.nonEmpty)
      val unread = journal.map { entry => val damaged = entry.clone(); damaged.remove("nonce"); damaged }
      refusedAs(MongoImportedStoreStart.Reason.Evidence, { unread.foreach(put(db, MongoTransferJournal.journal.name, _)); assertEquals(db.rows(MongoTransferJournal.journal.name).toSet, unread.toSet) },
        { journal.foreach(put(db, MongoTransferJournal.journal.name, _)); assertEquals(db.rows(MongoTransferJournal.journal.name).toSet, journal.toSet) })
      // The control document is another occurrence's (a hand-off that is another's): the import moved.
      val untouched = control(db)
      val handed = untouched.clone()
      handed.put("handoff", Doc.text(UUID.randomUUID().toString))
      refusedAs(MongoImportedStoreStart.Reason.Moved, { put(db, MongoTransferJournal.control.name, handed); assertEquals(control(db), handed) },
        { put(db, MongoTransferJournal.control.name, untouched); assertEquals(control(db), untouched) })
      // A negative decision of the freeze: standing.
      val frozen = done.verified.reservation.frozen
      val negative = s"disabled/${frozen.request.id.value}"
      refusedAs(MongoImportedStoreStart.Reason.Standing, {
        db.store().write { unit =>
          unit.admit(1L, 4L)
          MongoTransferJournal.disable(unit, Cancelling(frozen, UUID.randomUUID()), Disabled(frozen.request.id, done.verified.reservation.target, UUID.randomUUID()))
        }
        assert(db.rows(MongoTransferJournal.control.name).exists(_.getString("_id").getValue == negative))
      }, { remove(db, MongoTransferJournal.control.name, negative); assertEquals(control(db), untouched) })

      // Undamaged, the same seam lets the unit through: the receipt binds the root, both rules are bound.
      seam.plant = () => ()
      serving(served => assertEquals(raw(served, w.owner, w.session), inherited))
      assert(receipt(db).nonEmpty)
      assertEquals(ruled(db).size, 2)
    } }
  }

  private def serverCost(db: TestDatabase): Vector[Long] = scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri)) { client =>
    val status = client.getDatabase("admin").runCommand(new BsonDocument("serverStatus", new org.bson.BsonInt32(1)), classOf[BsonDocument])
    def number(path: String*): Long = scala.util.Try(path.dropRight(1).foldLeft(status)((document, name) => document.getDocument(name)).getNumber(path.last).longValue).getOrElse(-1L)
    Vector(number("network", "numRequests"), number("network", "bytesOut"), number("metrics", "document", "returned"),
      number("metrics", "queryExecutor", "scanned"), number("metrics", "queryExecutor", "scannedObjects"))
  }

  /** The serving's handle over the runtime `runtime`, released unused, with the product's own entrance and no launcher. */
  private def serveUnder[A](w: World, reader: Reader, runtime: MongoLimits, limits: Limits = Limits.production)(body: MongoSelectedStore => A): A = {
    val probed = run(MongoImportedFilesStart.observe(w.db.endpoint, MongoLimits.production, w.pin))
    run(MongoImportedFilesStart.serve(settingsOf(w, limits, runtime), EmbeddingResolution.declared(w.config, Some(probed.adoption)), probed, production, w.dir.location, w.pin,
      reader.of(w.pin), _ => ()).use(startup => IO.blocking(body(new MongoSelectedStore(startup.storage, startup.catalog)))))
  }

  database.test("the first serving, with the collections it makes, and the restart are measured once") { db =>
    timed("measure") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      def cost[A](label: String)(work: => A): A = {
        val was = serverCost(db); val started = System.nanoTime()
        val answer = work
        println(f"  $label: ${(System.nanoTime() - started) / 1e9}%.3f s, load $load; server cost (requests, bytes sent, documents returned, index keys, documents examined; one serverStatus call included): ${serverCost(db).zip(was).map(_ - _).mkString(", ")}")
        answer
      }
      println(s"  collections of the release's catalogue that the import left absent: ${absentNames(db).size}")
      // The first serving (the collections, then the installation's unit) with the server's own profile, which records every statement; then the restart.
      scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri)) { client =>
        val named = client.getDatabase(db.name)
        named.runCommand(new BsonDocument("profile", new org.bson.BsonInt32(2)).append("slowms", new org.bson.BsonInt32(0)))
        cost("first serving")(serveUnder(w, reader, MongoLimits.production)(_ => ()))
        named.runCommand(new BsonDocument("profile", new org.bson.BsonInt32(0)))
        val statements = Vector.newBuilder[(Int, String)]
        named.getCollection("system.profile", classOf[BsonDocument]).find().forEach { entry =>
          statements += entry.getNumber("millis", new org.bson.BsonInt32(0)).intValue -> s"${entry.getString("op", new org.bson.BsonString("?")).getValue} ${entry.getString("ns", new org.bson.BsonString("?")).getValue}"
          ()
        }
        println(s"  statements of the first serving: ${statements.result().size}; longest (ms, op, namespace): ${statements.result().sortBy(-_._1).take(3).mkString("; ")}")
      }
      assertEquals(absentNames(db), Vector.empty[String])
      val installed = receipt(db).getOrElse(fail("the first serving wrote no receipt"))
      cost("restart (the second serving)")(serveUnder(w, reader, MongoLimits.production)(_ => ()))
      assertEquals(receipt(db), Some(installed))
    } }
  }

  database.test("the acquisition of an import holding the bare retrieval_sources is measured against one holding none; a unit too small for the installation leaves the finished shell, which the next serving continues") { db =>
    timed("shell cost, tight unit") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      def inspected(label: String): Vector[String] = {
        val was = serverCost(db); val started = System.nanoTime(); val untouched = (image(db), written(db))
        val absent = acquired(w, reader)((_, ready) => ready.absent)
        // The checked acquisition writes nothing: no collection, no index, no document, and no write command of the server.
        assertEquals((image(db), written(db)), untouched)
        println(f"  acquisition $label: ${(System.nanoTime() - started) / 1e9}%.3f s, load $load; server cost (requests, bytes sent, documents returned, index keys, documents examined; one serverStatus call included): ${serverCost(db).zip(was).map(_ - _).mkString(", ")}")
        absent
      }
      assert(inspected("without a candidate").contains(sources))
      val planted = bare(db, sources)
      assert(inspected("with the shell").contains(sources))
      // The collections are made before the installation's unit, which then needs more than a unit of one document: refused by its class,
      // no handle, receipt or rule. The shell was finished by the statements that came before the unit, on its own identity.
      val tight = MongoLimits.production.copy(unitDocuments = 1)
      val narrow = Limits.production.copy(unit = UnitBounds(1, tight.unitIndexEntries))
      val refused = intercept[Throwable](serveUnder(w, reader, tight, narrow)(_ => fail("a handle was delivered")))
      assertEquals(StorageFailure.classOf(refused), Some(StorageFailureClass.UnitTooLarge), s"refused: $refused")
      assertEquals(receipt(db), None)
      assertEquals(ruled(db).size, 1)
      assertEquals(held(db, sources).map(found => (found.uuid, found.indexes.map(_._1).toSet)), Some((planted, Set("_id_") ++ sourceIndexes.map(_.name))))
      // The next serving continues, with the statements of the installation alone profiled by the server.
      driver(db) { named =>
        named.runCommand(new BsonDocument("profile", new org.bson.BsonInt32(2)).append("slowms", new org.bson.BsonInt32(0)))
        val started = System.nanoTime()
        serveUnder(w, reader, MongoLimits.production)(_ => ())
        named.runCommand(new BsonDocument("profile", new org.bson.BsonInt32(0)))
        val longest = Vector.newBuilder[(Int, String)]
        named.getCollection("system.profile", classOf[BsonDocument]).find().forEach { entry =>
          longest += entry.getNumber("millis", new org.bson.BsonInt32(0)).intValue -> s"${entry.getString("op", new org.bson.BsonString("?")).getValue} ${entry.getString("ns", new org.bson.BsonString("?")).getValue}"
          ()
        }
        println(f"  the serving that continues the refused one: ${(System.nanoTime() - started) / 1e9}%.3f s, load $load; statements ${longest.result().size}; longest (ms, op, namespace): ${longest.result().sortBy(-_._1).take(3).mkString("; ")}")
      }
      assert(receipt(db).nonEmpty)
      assertEquals(ruled(db).size, 2)
      assertEquals(held(db, sources).map(_.uuid), Some(planted))
      assertEquals(absentNames(db), Vector.empty[String])
    } }
  }

  database.test("a unit too small for the installation is refused by its class: no handle, no receipt, no rule; the collections made before it stay and the next serving resumes") { db =>
    timed("tight unit") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      val before = mark(w)
      // The collections are statements that leave what exists as it is, made before the installation's unit and continued by the next serving;
      // the unit's own writes, the rules and the receipt, commit together or not at all. The joined start requires Chronicle's bound and the
      // runtime's to match.
      val tight = MongoLimits.production.copy(unitDocuments = 1)
      val narrow = Limits.production.copy(unit = UnitBounds(1, tight.unitIndexEntries))
      var delivered = false
      val refused = intercept[Throwable](serveUnder(w, reader, tight, narrow)(_ => delivered = true))
      assert(!delivered, "a handle was delivered")
      assertEquals(StorageFailure.classOf(refused), Some(StorageFailureClass.UnitTooLarge), s"refused: $refused (${refused.getClass.getName}) cause ${refused.getCause}")
      assertEquals(receipt(db), None)
      assertEquals(ruled(db).size, 1)
      assertEquals(listing(w.dir.path), before.dir)
      println(s"  collections of the release absent after the refused installation: ${absentNames(db).size}")
      serveUnder(w, reader, MongoLimits.production)(_ => ())
      assertEquals(absentNames(db), Vector.empty[String])
      assertEquals(ruled(db).size, 2)
      assert(receipt(db).nonEmpty)
    } }
  }

  private def other(root: RootBinding): RootBinding = RootBinding(root.version, root.archive, UUID.randomUUID(), root.device, root.inode)
  private def inodeOf(path: Path): Long = Files.getAttribute(path, "unix:ino", LinkOption.NOFOLLOW_LINKS).asInstanceOf[java.lang.Number].longValue
  private val privateDirectory = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private def another[A](use: TestDatabase => A): A = {
    val extra = new TestDatabase(ponygirls.mongodb.OwnedMongo.required)
    try use(extra) finally extra.close()
  }

  database.test("the selection, the reservation's root and the stored binding are compared, and so are the declaration, the standing and the evidence: each damage is refused by its code") { db =>
    timed("database refusals") { worlds(db) { w =>
      val done = w.completed()
      val reader = new Reader
      val probe = SuccessorRootLockProbe.on(w.dir.path)
      def attempt(): Unit = serve(w, w.launch(reader))(_ => fail("a handle was delivered"))

      // The selection is another root than the reservation's and the stored binding's: refused even before the directory is looked at.
      refusing(w, "store-placement")(serve(w, w.launch(reader, selected = other(w.pin)))(_ => fail("a handle was delivered")))
      assertEquals(reader.built.get, 0)

      // The stored binding row is gone, then another root's.
      val binding = MongoFilePlacement.bindingRows.name
      val stored = row(db, binding, "archive")
      remove(db, binding, "archive")
      assertEquals(db.rows(binding), Vector.empty)
      refusing(w, "store-placement")(attempt())
      put(db, binding, MongoFilePlacement.bindingRow(other(w.pin)))
      assertNotEquals(row(db, binding, "archive"), stored)
      refusing(w, "store-placement")(attempt())
      put(db, binding, stored)
      assertEquals(row(db, binding, "archive"), stored)

      // The header's root is another than the selection's and the binding's.
      val untouched = control(db)
      val header = untouched.clone()
      header.getDocument("source").getDocument("placement").put("nonce", Doc.text(UUID.randomUUID().toString))
      put(db, MongoTransferJournal.control.name, header)
      assertNotEquals(control(db), untouched)
      refusing(w, "store-placement")(attempt())
      put(db, MongoTransferJournal.control.name, untouched)
      assertEquals(control(db), untouched)

      // A hand-off that is not the exact one of the retirement.
      val handed = untouched.clone()
      handed.put("handoff", Doc.text(UUID.randomUUID().toString))
      put(db, MongoTransferJournal.control.name, handed)
      assertNotEquals(control(db).get("handoff"), untouched.get("handoff"))
      refusing(w, "store-evidence")(attempt())
      put(db, MongoTransferJournal.control.name, untouched)

      // A native payload beside the directory's bytes.
      val planted = Doc("_id" -> Doc.text("planted"))
      put(db, RawStrides.collection.name, planted)
      assert(db.rows(RawStrides.collection.name).contains(planted))
      refusing(w, "store-placement")(attempt())
      remove(db, RawStrides.collection.name, "planted")

      // A negative decision of the freeze.
      val frozen = done.verified.reservation.frozen
      db.store().write { unit =>
        unit.admit(1L, 4L)
        MongoTransferJournal.disable(unit, Cancelling(frozen, UUID.randomUUID()), Disabled(frozen.request.id, done.verified.reservation.target, UUID.randomUUID()))
      }
      val negative = s"disabled/${frozen.request.id.value}"
      assert(db.rows(MongoTransferJournal.control.name).exists(_.getString("_id").getValue == negative))
      refusing(w, "transfer-reserved")(attempt())
      remove(db, MongoTransferJournal.control.name, negative)
      assertEquals(control(db), untouched)

      // The declaration: a reported resolution, a changed declaration, other bounds. Each is refused after the lease was taken, and the
      // lease is given back.
      val observed = observe(w.launch(reader))
      def declared(configured: Config, chosen: EmbeddingResolution): Unit =
        refusing(w, "config")(serveWith(observed, configured, Some(chosen))(_ => fail("a handle was delivered")))
      declared(w.config, EmbeddingResolution(observed.saved, ponygirls.retrieval.Adoption.Kept(w.manifest), ManifestSource.Reported))
      val changed = w.config.copy(embedding = w.config.embedding.copy(revision = "another revision"))
      declared(changed, EmbeddingResolution.declared(changed, observed.saved))
      refusing(w, "config")(serve(w, w.launch(reader, bounds = Bounds(production.records - 1, production.bytes)))(_ => fail("a handle was delivered")))
      probe.assertAvailable(shared = false, available = true)

      // Restored, the very same import is served: none of the refusals damaged it.
      serve(w, w.launch(reader))(served => assertEquals(raw(served, w.owner, w.session), inherited))
    } }
  }

  database.test("a stale occurrence and a replaced endpoint are refused under the lease and nothing is made") { db =>
    timed("stale and replaced") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      val observed = observe(w.launch(reader))
      // The ledger moves, A to B to A: the observed occurrence is gone, and a later head alone is not.
      val moved = w.manifest.copy(space = w.manifest.space.copy(revision = "planted"))
      db.store().write { unit =>
        val ledger = new MongoManifestLedger(EmbeddingLedger.namespace).on(unit)
        ledger.adopt(moved, ManifestSource.Declared, unit.now)
        ledger.adopt(w.manifest, ManifestSource.Declared, unit.now)
      }
      refusing(w, "conflict")(serveObserved(w, observed)(_ => fail("a handle was delivered")))
      // Another observation is another occurrence, whose adoption is not the one the import was made under.
      refusing(w, "config")(serve(w, w.launch(reader))(_ => fail("a handle was delivered")))
      // The database is replaced under the same URI.
      scala.util.Using.resource(com.mongodb.client.MongoClients.create(db.endpoint.uri))(_.getDatabase(db.name).drop())
      assertEquals(MongoInventory.read(db.endpoint, MongoLimits.production).objects, Vector.empty)
      val directory = listing(w.dir.path)
      assertEquals(code(serveObserved(w, observed)(_ => ())), "conflict")
      assertEquals(MongoInventory.read(db.endpoint, MongoLimits.production).objects, Vector.empty)
      assertEquals(listing(w.dir.path), directory)
    } }
  }

  database.test("a directory that is not the transferred one is refused under the lease and left as it is; a second holder is excluded; the lease is released by a refusal and by cancellation") { db =>
    timed("directory refusals, lease") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      val probe = SuccessorRootLockProbe.on(w.dir.path)
      val marker = w.dir.path.resolve(FileLayout.Marker)
      def attempt(launch: StoreLaunch = w.launch(reader)): Unit = serve(w, launch)(_ => fail("a handle was delivered"))
      val stamp = w.stamp

      // No stamp.
      Files.delete(stamp)
      assert(Files.notExists(stamp))
      refusing(w, "store-binding")(attempt())
      probe.assertAvailable(shared = false, available = true)
      // A byte-identical copy of the stamp on another inode.
      Files.copy(marker, stamp, StandardCopyOption.COPY_ATTRIBUTES)
      assertNotEquals(inodeOf(stamp), inodeOf(marker))
      refusing(w, "store-binding")(attempt())
      Files.delete(stamp)
      Files.createLink(stamp, marker)
      assertEquals(inodeOf(stamp), inodeOf(marker))
      assertEquals(reader.built.get, 0)

      // Another directory of equal content, with its marker, its objects and its stamp copied: other inodes.
      val target = w.dir.base.resolve("copy")
      Files.createDirectory(target, privateDirectory)
      Using.resource(Files.walk(w.dir.path))(_.iterator().asScala.toVector).sortBy(_.toString).filter(_ != w.dir.path).foreach { from =>
        val to = target.resolve(w.dir.path.relativize(from).toString)
        if (Files.isDirectory(from, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(to, privateDirectory)
        else Files.copy(from, to, StandardCopyOption.COPY_ATTRIBUTES)
      }
      val copied = listing(target)
      val copy = DiskByteFixture.Root(w.dir.base, target)
      refusing(w, "store-binding")(attempt(w.launch(reader, location = copy.location, path = copy.path)))
      assertEquals(listing(target), copied)
      assertEquals(reader.built.get, 0)

      // A second holder in the process is excluded while the first handle lives, and refused by its own code.
      serve(w, w.launch(reader)) { _ =>
        val second = new Reader
        refusing(w, "store-busy")(attempt(w.launch(second)))
        assertEquals(second.built.get, 0)
      }
      probe.assertAvailable(shared = false, available = true)

      // A cancelled serving releases the lease.
      val observed = observe(w.launch(reader))
      val resolution = EmbeddingResolution.declared(w.config, observed.saved)
      run(IO.deferred[Unit].flatMap { held =>
        observed.resolve(resolution).serving(w.config, EmbeddingIdentity.declared(resolution, _ => ())).start
          .use(_ => held.complete(()) *> IO.never[Unit]).start.flatMap { fiber =>
            held.get *> IO.blocking(probe.assertAvailable(shared = false, available = false)) *> fiber.cancel
          }
      })
      probe.assertAvailable(shared = false, available = true)
    } }
  }

  database.test("a Reserved and a Verified import are refused by their standing before the directory is looked at") { db =>
    timed("incomplete standings") { worlds(db) { reserved =>
      assertEquals(reserved.complete(until = Some(StoreMigration.Step.Readback)), None)
      val before = mark(reserved)
      refusing(reserved, "transfer-reserved")(serve(reserved, reserved.launch(new Reader))(_ => fail("a handle was delivered")))
      unchanged(reserved, before)
      another { second => worlds(second) { verified =>
        assertEquals(verified.complete(until = Some(StoreMigration.Step.Retire)), None)
        // A hand-off link is offered to a target that is not complete, with the service lock free: no route takes it.
        verified.dir.publishHandoff(verified.pin, Sha256("ab" * Sha256.Size))
        assert(Using.resource(Files.list(verified.dir.path))(_.iterator().asScala.toVector).exists(_.getFileName.toString.startsWith(".handoff-v1-")))
        val reader = new Reader
        refusing(verified, "transfer-reserved")(serve(verified, verified.launch(reader))(_ => fail("a handle was delivered")))
        val onDisk = NativeStoreSettings.Mongo(second.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(verified.dir.path))
        refusing(verified, "transfer-reserved")(serve(verified, MongoSelectedStore.launch(onDisk))(_ => fail("a handle was delivered")))
        assertEquals(reader.built.get, 0)
      } }
    } }
  }

  database.test("an import of an archive with no file is bound to its root all the same: its selection is compared and it is served") { db =>
    timed("empty archive") { worlds(db) { w =>
      w.complete(files = Vector.empty)
      val reader = new Reader
      refusing(w, "store-placement")(serve(w, w.launch(reader, selected = other(w.pin)))(_ => fail("a handle was delivered")))
      serve(w, w.launch(reader))(served => assertEquals(raw(served, w.owner, w.session), List.empty[String]))
    } }
  }

  database.test("a completion that stopped between two collections is continued by the next serving, and a collection that exists is never rebuilt") { db =>
    timed("continued completion") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      // What a completion leaves when it stops between two collections: two of the absent ones, with their declared indexes, made by the store's own Direct.ensure.
      val made = Catalogue.all.filter(c => c.indexes.nonEmpty && absentNames(db).contains(c.name)).take(2)
      assertEquals(made.size, 2)
      made.foreach(c => db.store().direct.ensure(c.name, c.indexes))
      made.foreach(c => assertEquals(db.indexes(c.name), c.indexes.map(_.name).toSet + "_id_")) // read back by the fixture's own client
      assert(!absentNames(db).exists(name => made.exists(_.name == name)))
      val kept = made.map(c => c.name -> shapes(db)(c.name))
      serve(w, w.launch(reader))(_ => ())
      // Every collection of the release is held, those that the joined start makes (the held journals, the retrieval's) included.
      assertEquals(absentNames(db), Vector.empty[String])
      assertEquals(made.map(c => c.name -> shapes(db)(c.name)), kept)
    } }
  }

  database.test("the first serving completes the catalogue: an upload part with a message and a purge go through, and the archive starts again") { db =>
    timed("completion, upload part, purge, restart") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      assert(absentNames(db).nonEmpty)
      val content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "an uploaded question", 1)
      serve(w, w.launch(reader)) { served =>
        val uploads = served.storage.uploads(w.config, UploadPolicy.production)
        val id = uploads.open(w.owner, UploadFixtures.declaration(UploadFixtures.source(), 0, content, None)).uploadId
        UploadFixtures.send(uploads, w.owner, id, UploadFixtures.part(0, content))
        val receipt = uploads.commit(w.owner, id)
        assertEquals(raw(served, w.owner, receipt.sessionId), List(content.raw))
        assert(served.storage.mutations.mutate(w.owner)(_.purge(receipt.sessionId)))
      }
      // The collections of the release (Chronicle's, the file rows', the retrieval library's, the accounts' and the joined start's journals) that
      // this database holds are exactly those that an ordinary joined disk start holds, with the same options and indexes, listed independently.
      another { second => MongoSelectedFixture.directory { base =>
        val path = MongoSelectedFixture.disk(base, "root")
        serveWith(observe(MongoSelectedStore.launch(NativeStoreSettings.Mongo(second.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(path)))),
          w.config, None)(_ => ())
        // Both directions: the first serving leaves no collection of the release that an ordinary joined disk start does not hold, and holds each as it does.
        assertEquals(shapes(db, released), shapes(second, released))
      } }
      // The archive starts again, over what the upload and the purge wrote, and reads and writes through the second handle.
      serve(w, w.launch(reader)) { served =>
        assertEquals(raw(served, w.owner, w.session), inherited)
        val receipt = served.storage.ingest(w.owner, UploadFixtures.request(UploadFixtures.source(), 0, answered))
        assertEquals(raw(served, w.owner, receipt.sessionId), List(answered.raw))
      }
    } }
  }

  database.test("the reservation, its placement and its mode are judged before the extent collections: a Store import, no import and a target Reserved before its first copy") { db =>
    timed("typed order") {
      worlds(db) { w =>
        w.completeStore()
        refusing(w, "store-placement")(serve(w, w.launch(new Reader))(_ => fail("a handle was delivered")))
      }
      another { second => worlds(second) { w =>
        second.store()
        refusing(w, "conflict")(serve(w, w.launch(new Reader))(_ => fail("a handle was delivered")))
      } }
      another { third => worlds(third) { w =>
        assertEquals(w.complete(beforeCopy = true), None)
        refusing(w, "transfer-reserved")(serve(w, w.launch(new Reader))(_ => fail("a handle was delivered")))
      } }
    }
  }

  database.test("the public entrance opens the directory by its path, as the production opener does") { db =>
    timed("public entrance") {
      val keys = Files.createTempDirectory("chronicle-imported-files-key-")
      try MongoSelectedFixture.directory { base =>
        val w = new World(db, DiskByteFixture.Root(base, Files.createDirectory(base.resolve("root"), privateDirectory)), keys, IndexingPolicy.defaults)
        w.completed()
        val launch = MongoSelectedStore.launchImportedFiles(NativeStoreSettings.Mongo(db.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(w.dir.path)), w.pin, production)
        serve(w, launch)(served => assertEquals(raw(served, w.owner, w.session), inherited))
        assertEquals(code(serve(w, MongoSelectedStore.launchImportedFiles(NativeStoreSettings.Mongo(db.endpoint, 30.seconds,
          NativeStoreSettings.Placement.OnDisk(w.dir.path)), other(w.pin), production))(_ => ())), "store-placement")
      } finally { Files.deleteIfExists(keys.resolve("key")); Files.delete(keys) }
    }
  }
  database.test("an extent collection that exists without a declared index is refused before anything is made: the completion is not a repair") { db =>
    timed("extent index missing") { worlds(db) { w =>
      w.completed()
      val segments = MongoExtentRows.Segments
      assertEquals(db.indexes(segments.name), segments.indexes.map(_.name).toSet + "_id_")
      // Damage by the fixture's own client, read back before the product is called.
      Using.resource(com.mongodb.client.MongoClients.create(db.server.uri)) { client =>
        client.getDatabase(db.name).getCollection(segments.name).dropIndex("file_start")
      }
      assertEquals(db.indexes(segments.name), Set("_id_"))
      refusing(w, "store-catalogue")(serve(w, w.launch(new Reader))(_ => fail("a handle was delivered")))
      assertEquals(db.indexes(segments.name), Set("_id_"))
    } }
  }


  // ---- the strict commands over a released import -----------------------------------------------------------------------------

  private val opted = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val verifyOrdinary = StoreLaunch.Command("search-verify", Nil)
  private val verifyPieces = StoreLaunch.Command("search-verify", List("pieces"))
  private val verifyHeld = StoreLaunch.Command("search-verify-held", Nil)
  private val fill = StoreLaunch.Command("search-fill", Nil)

  /** The strict command over the observation, through the launcher as a process runs it: its answer and what it reported. */
  private def strictly(w: World, observed: StoreLaunch.Observation, command: StoreLaunch.Command): (Boolean, Vector[String]) = {
    val lines = Vector.newBuilder[String]
    val answer = run(observed.resolve(EmbeddingResolution.declared(w.config, observed.saved))
      .strict(w.config, command, line => { lines += line; () }).use(identity))
    println(s"  imported Files strict ${command.name} ${command.arguments.mkString(" ")} answered $answer: ${lines.result().mkString(" | ")}")
    answer -> lines.result()
  }
  private def resolvedLine(lines: Vector[String], id: UUID): Boolean =
    lines.exists(line => line.contains(id.toString) && (line.contains("HeldResolvedPrefix") || line.contains("OrdinaryInstalled")))

  private def consentOf(w: World, served: MongoSelectedStore) = {
    val documents = ponygirls.auth.mongodb.MongoAccounts.preferenceDocuments(IndexingService.Chronicle, w.config.indexingPolicy)
    served.storage.reading(unit => served.storage.ownerIndexing(unit, w.owner, None)) -> w.db.rows(documents.collection)
  }

  /** A purged session of the owner whose index entries are then made live again, as a purge interrupted after its commit leaves them,
    * planted through the typed index operations of the serving handle and read back before the walks are called. */
  private def residue(served: MongoSelectedStore, w: World): UUID = {
    val id = served.storage.ingest(w.owner, PiecesPreparationContract.request(1, None, 0)).sessionId
    MongoAccountHooks.purge(served.storage, id)
    served.storage.searchUnits.get.writeJoined(MongoSearchUnits.Switches.Facts) { (_, _, pieces, heads) =>
      for (index <- List(pieces, heads)) index.createIncarnation(id.toString, index.incarnation(id.toString))(true)
    }
    served.storage.searchUnits.get.readForFill { (_, _, pieces, heads) => assert(pieces.incarnation(id.toString).live && heads.incarnation(id.toString).live) }
    id
  }

  /** A session published in the registry's EARLIER space (the import's history registers it), as a store that served that space left it:
    * published by a writer that keeps no search index, over the directory under its own lease. The owner is retargeted to that space for the
    * ingest and claim and back to what the import had; each retargeting is read back. */
  private def publishedEarlier(w: World): UUID = {
    val earlier = MongoTransferRegistryImportFixtures.shifted(w.config)
    val profile = IndexProfileCatalog.current(earlier).preferred.profile
    run(MongoSuccessorRoot.resource(w.db.endpoint, MongoLimits.production, w.dir.location, w.pin).use { bytes => IO.blocking {
      val storage = new MongoStorage(w.db.store(), earlier, IndexProfileCatalog.current(earlier), Limits.production, UnitSeam.none,
        new MongoFilePlacement.External(w.pin, bytes, Limits.production))
      val target = w.db.store().read(unit => Targets.get(unit, w.owner)).getOrElse(fail("the owner has no target"))
      def retarget(to: OwnerTarget): Unit = {
        put(w.db, Targets.collection.name, Targets.document(w.owner, to))
        assertEquals(row(w.db, Targets.collection.name, w.owner), Targets.document(w.owner, to))
      }
      retarget(target.copy(profile = profile))
      try {
        val id = storage.ingest(w.owner, PiecesPreparationContract.request(1, None, 0)).sessionId
        val claim = storage.claim(Set(profile), ClaimScope.Owner(w.owner), 300).getOrElse(fail("the earlier space's job was not claimable"))
        assertEquals(claim.sessionId, id)
        assert(storage.publishProblems(claim, PiecesPreparationContract.rows(claim, 2, 1.0 :: List.fill(6)(0.0))))
        assertEquals(w.db.store().read(unit => Published.get(unit, id).map(_.profile)), Some(profile))
        id
      } finally retarget(target)
    }})
  }

  /** The import, served once so that it holds its installation, with real work of both walks left behind it: an ordinary discrepancy and a
    * session of an earlier space that the owner's indexing being off keeps from the ordinary index. Everything is released afterwards. */
  private def worked(w: World, reader: Reader): (UUID, UUID) = {
    val purged = serve(w, w.launch(reader))(served => residue(served, w))
    val earlier = publishedEarlier(w)
    serve(w, w.launch(reader)) { served =>
      val _ = served.storage.accounts.write(_.accounts.indexing(IndexingService.Chronicle, w.config.indexingPolicy).setChoice(w.owner, IndexingChoice.Disable))
      assert(!consentOf(w, served)._1.allowed)
    }
    purged -> earlier
  }

  database.test("the strict commands of a released import: verification judges real work, and the fill does it under two checked acquisitions, with the directory and the consent unchanged") { db =>
    timed("strict walks") { worlds(db, opted) { w =>
      w.complete(history = true).getOrElse(fail("the import was stopped"))
      val reader = new Reader
      val (purged, earlier) = worked(w, reader)
      val launch = w.launch(reader)
      val probe = SuccessorRootLockProbe.on(w.dir.path)
      var consent: Option[Any] = None
      serve(w, launch) { served => consent = Some(consentOf(w, served)) }
      val before = mark(w)
      println(s"  directory entries ${before.dir.size}; write counters ${before.ran}; collections ${before.db._2.size}")

      // Admission judges the command before anything is read; the observation is one, database-only, and the walks are acquisitions of their own.
      Vector(verifyOrdinary, verifyPieces, verifyHeld, fill).foreach(command => run(launch.admit(command)))
      val observed = observe(launch)
      unchanged(w, before)
      val built = reader.built.get

      // Verification is non-mutating, judges the damage, and each verb is one acquisition that is released, store and lease, when it ends.
      val (ordinaryClean, _) = strictly(w, observed, verifyOrdinary)
      assert(!ordinaryClean)
      assertEquals(reader.built.get, built + 1)
      assert(!strictly(w, observed, verifyPieces)._1)
      val (heldClean, heldBefore) = strictly(w, observed, verifyHeld)
      assert(!resolvedLine(heldBefore, earlier), s"$heldClean $heldBefore")
      assertEquals(reader.built.get, built + 3)
      unchanged(w, before)
      probe.assertAvailable(shared = false, available = true)

      // The fill is two acquisitions of the same deployment: the ordinary walk, then the held walk. Both did their work.
      val (done, lines) = strictly(w, observed, fill)
      assert(done, lines.toString)
      assertEquals(reader.built.get, built + 5)
      assertEquals(lines.last, MongoSearchCommands.finalOutcome(true, true))
      assert(lines.contains(MongoSearchCommands.ordinaryOutcome(true)) && lines.contains(MongoSearchCommands.heldOutcome(true)), lines.toString)
      assert(lines.contains(MongoSearchCommands.heldLine(earlier, HeldFillWalk.Result.Installed).text), lines.toString)
      assertEquals(listing(w.dir.path), before.dir)
      assertNotEquals(image(w.db), before.db)
      probe.assertAvailable(shared = false, available = true)

      // The held verdict now resolves the restored session; the replay changes nothing and reports nothing per session.
      val (heldNow, resolved) = strictly(w, observed, verifyHeld)
      assert(heldNow && resolvedLine(resolved, earlier), resolved.toString)
      val committed = mark(w)
      val (again, replay) = strictly(w, observed, fill)
      assert(again && replay.forall(!_.contains("session=")), replay.toString)
      assertEquals(image(w.db), committed.db)
      assertEquals(listing(w.dir.path), before.dir)

      // What the walks did, read through the serving: the purged session is detached from both indexes, the earlier session has its head,
      // the owner's consent is as it was, and the directory is still served.
      serve(w, launch) { served =>
        served.storage.searchUnits.get.readForFill { (_, _, pieces, heads) =>
          assert(!pieces.incarnation(purged.toString).live && !heads.incarnation(purged.toString).live)
          assert(pieces.manifestHead(earlier.toString).nonEmpty)
        }
        assertEquals[Any, Any](Some(consentOf(w, served)), consent)
        assertEquals(sessionsOf(served, w, "stranger"), List.empty[UUID])
        assertEquals(raw(served, w.owner, w.session), inherited)
      }
      probe.assertAvailable(shared = false, available = true)
    } }
  }

  /** The place around the units of a strict walk's handle: `before` runs on the walk's thread when the unit named `at` is asked for, before its snapshot. */
  private final class Around(at: String) extends UnitSeam {
    @volatile var before: () => Unit = () => ()
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = { if (name == at) before(); work }
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
  }

  /** The commands over the strict acquisition with `seam` around its units (the product's entrance of a command gives none). */
  private def commandsAround(w: World, reader: Reader, seam: UnitSeam): MongoSearchCommands = {
    val probed = run(MongoImportedFilesStart.observe(w.db.endpoint, MongoLimits.production, w.pin))
    val settings = settingsOf(w, Limits.production)
    val resolution = EmbeddingResolution.declared(w.config, Some(probed.adoption))
    new MongoSearchCommands(settings, probed.saved.resolve(resolution),
      MongoImportedFilesStrict.around(settings, resolution, probed, production, w.dir.location, w.pin, reader.of(w.pin), seam))
  }

  /** The ledger moves, A to B to A: the observed occurrence is gone, and the later head alone is not it. Read back. */
  private def moveLedger(w: World): Unit = {
    val was = w.db.store().read(MongoSearchStartup.newestOn)
    val moved = w.manifest.copy(space = w.manifest.space.copy(revision = "planted"))
    w.db.store().write { unit =>
      val ledger = new MongoManifestLedger(EmbeddingLedger.namespace).on(unit)
      ledger.adopt(moved, ManifestSource.Declared, unit.now)
      ledger.adopt(w.manifest, ManifestSource.Declared, unit.now)
    }
    assertEquals(w.db.store().read(MongoSearchStartup.newestOn).map(_._1), was.map(_._1 + 2L))
  }

  database.test("a strict command is refused by the code of what it finds: nothing is written, the lease is released, and collect-store, a bad pace and invalid arguments keep their answers") { db =>
    timed("strict refusals") { worlds(db) { w =>
      val done = w.completed()
      val reader = new Reader
      val launch = w.launch(reader)
      val probe = SuccessorRootLockProbe.on(w.dir.path)
      val observed = observe(launch)
      def refused(code: String)(command: StoreLaunch.Command): Unit = {
        refusing(w, code)(strictly(w, observed, command))
        probe.assertAvailable(shared = false, available = true)
      }

      // A selection that is not the import's root is refused by the observation itself, before any directory or importer.
      refusing(w, "store-placement")(observe(w.launch(reader, selected = other(w.pin))))
      assertEquals(reader.built.get, 0)

      // An import that no serving installed has nothing to be judged against: every verb is refused, and the fill by its first walk alone.
      Vector(verifyOrdinary, verifyPieces, verifyHeld, fill).foreach(refused("migration-required"))
      assertEquals(reader.built.get, 4)

      // Admission and the action refuse what they refuse for every launch, before the database is read.
      val resolution = EmbeddingResolution.declared(w.config, observed.saved)
      def action(command: StoreLaunch.Command): IO[Boolean] = observed.resolve(resolution).strict(w.config, command, _ => ()).use(identity)
      val collect = StoreLaunch.Command(MongoCollectionControl.CommandName, Nil)
      val extra = StoreLaunch.Command(MongoCollectionControl.CommandName, List("now"))
      Vector(collect -> MongoCollectionControl.Reason.Unavailable, extra -> MongoCollectionControl.Reason.Arguments).foreach { (command, reason) =>
        assertEquals(intercept[MongoCollectionControl.Refused](run(launch.admit(command))).reason, reason)
        assertEquals(intercept[MongoCollectionControl.Refused](run(action(command))).reason, reason)
      }
      Vector(StoreLaunch.Command("search-fill", List("x")) -> "config", StoreLaunch.Command("search-fill", List("1", "2")) -> "config",
        StoreLaunch.Command("search-verify", List("all")) -> "invalid", StoreLaunch.Command("search-verify-held", List("x")) -> "invalid").foreach { (command, code) =>
        refusing(w, code)(run(launch.admit(command)))
        refusing(w, code)(run(action(command)))
      }
      assertEquals(reader.built.get, 4)

      // Served once, the import holds its installation. The receipt is gone: nothing is installed any more, and no strict command installs it.
      serve(w, launch)(served => assertEquals(raw(served, w.owner, w.session), inherited))
      val receipted = receipt(db).getOrElse(fail("the first serving wrote no receipt"))
      remove(db, Layout.collection.name, "chronicle-search-installation")
      assertEquals(receipt(db), None)
      refused("migration-required")(verifyOrdinary)
      put(db, Layout.collection.name, receipted)
      assertEquals(receipt(db), Some(receipted))

      // The directory is not the one the transfer handed over: the stamp is gone, then restored as the hard link of the marker it was.
      val stamp = w.stamp
      val marker = w.dir.path.resolve(FileLayout.Marker)
      Files.delete(stamp)
      assert(Files.notExists(stamp))
      Vector(verifyOrdinary, verifyHeld, fill).foreach(refused("store-binding"))
      Files.createLink(stamp, marker)
      assertEquals(inodeOf(stamp), inodeOf(marker))

      // A native payload beside the directory's bytes, and a negative decision of the freeze, each planted in its stored form and read back.
      val planted = Doc("_id" -> Doc.text("planted"))
      put(db, RawStrides.collection.name, planted)
      assert(db.rows(RawStrides.collection.name).contains(planted))
      Vector(verifyOrdinary, verifyHeld, fill).foreach(refused("store-placement"))
      remove(db, RawStrides.collection.name, "planted")
      val frozen = done.verified.reservation.frozen
      val negative = s"disabled/${frozen.request.id.value}"
      db.store().write { unit =>
        unit.admit(1L, 4L)
        MongoTransferJournal.disable(unit, Cancelling(frozen, UUID.randomUUID()), Disabled(frozen.request.id, done.verified.reservation.target, UUID.randomUUID()))
      }
      assert(db.rows(MongoTransferJournal.control.name).exists(_.getString("_id").getValue == negative))
      Vector(verifyOrdinary, verifyHeld, fill).foreach(refused("transfer-reserved"))
      remove(db, MongoTransferJournal.control.name, negative)

      // Undamaged again, the same observation is judged and answered; then the ledger moves, A to B to A, and it is gone.
      val (_, lines) = strictly(w, observed, verifyOrdinary)
      assert(lines.nonEmpty)
      moveLedger(w)
      Vector(verifyOrdinary, verifyPieces, verifyHeld, fill).foreach(refused("conflict"))
    } }
  }

  database.test("the standing moves between the two acquisitions of one search-fill: the second is refused, nothing more is written and no success is reported") { db =>
    timed("moved between acquisitions") { worlds(db, opted) { w =>
      w.complete(history = true).getOrElse(fail("the import was stopped"))
      val reader = new Reader
      val (_, earlier) = worked(w, reader)
      val observed = observe(w.launch(reader))
      val probe = SuccessorRootLockProbe.on(w.dir.path)
      var after = Option.empty[Image]
      val lines = Vector.newBuilder[String]
      val refusal = intercept[DomainError](run(observed.resolve(EmbeddingResolution.declared(w.config, observed.saved)).strict(w.config, fill, line => {
        lines += line
        // The ordinary walk has ended and released its acquisition; the held walk's is still to come.
        if (after.isEmpty && line.startsWith("search-fill-ordinary complete=")) { moveLedger(w); after = Some(image(w.db)) }
        ()
      }).use(identity)))
      assertEquals(refusal.code, "conflict")
      assert(after.nonEmpty, lines.result().toString)
      assertEquals(image(w.db), after.get)
      assert(!lines.result().exists(line => line.startsWith("search-fill-held complete=") || line.startsWith("search-fill final") ||
        line == MongoSearchCommands.heldLine(earlier, HeldFillWalk.Result.Installed).text), lines.result().toString)
      probe.assertAvailable(shared = false, available = true)
    } }
  }

  database.test("the standing moves between a held page and its switch: the switch is refused before it writes, and no success is reported") { db =>
    timed("moved between page and switch") { worlds(db, opted) { w =>
      w.complete(history = true).getOrElse(fail("the import was stopped"))
      val reader = new Reader
      val (_, earlier) = worked(w, reader)
      val seam = new Around(MongoHeldRestoreSwitch.Install)
      val commands = commandsAround(w, reader, seam)
      val probe = SuccessorRootLockProbe.on(w.dir.path)
      var after = Option.empty[Image]
      seam.before = () => { seam.before = () => (); moveLedger(w); after = Some(image(w.db)) }
      val lines = Vector.newBuilder[String]
      val outcome = commands.fill(Duration.Zero, line => { lines += line; () }).attempt.unsafeRunSync()
      assert(after.nonEmpty, s"the held restore reached no switch: $outcome ${lines.result()}")
      assert(!outcome.contains(true), outcome.toString)
      outcome.left.foreach(error => assertEquals(error.asInstanceOf[DomainError].code, "conflict"))
      assertEquals(image(w.db), after.get)
      assert(!lines.result().contains(MongoSearchCommands.heldLine(earlier, HeldFillWalk.Result.Installed).text), lines.result().toString)
      assert(!lines.result().contains(MongoSearchCommands.finalOutcome(true, true)))
      probe.assertAvailable(shared = false, available = true)
    } }
  }

  database.test("a cancelled strict walk releases its store and then the lease, and the directory is acquired again") { db =>
    timed("cancelled walk") { worlds(db) { w =>
      w.completed()
      val reader = new Reader
      serve(w, w.launch(reader))(served => residue(served, w))
      val seam = new Around(MongoSearchFillWalk.Repair)
      val reached = new CountDownLatch(1)
      val go = new CountDownLatch(1)
      seam.before = () => { seam.before = () => (); reached.countDown(); go.await() }
      val probe = SuccessorRootLockProbe.on(w.dir.path)
      val commands = commandsAround(w, reader, seam)
      // The walk is held at its first repair, inside its acquisition: the lease is held. It is cancelled there; the repair that was under way
      // ends, and then the store and the lease are released.
      run(for {
        fiber <- commands.fill(Duration.Zero, _ => ()).start
        _ <- IO.blocking(reached.await())
        _ <- IO.blocking(probe.assertAvailable(shared = false, available = false))
        cancelling <- fiber.cancel.start
        _ <- IO.blocking(go.countDown())
        _ <- cancelling.joinWithNever
        outcome <- fiber.join
      } yield assert(outcome.isCanceled, outcome.toString))
      probe.assertAvailable(shared = false, available = true)
      // Acquired again, and nothing of the cancelled walk is held: the verdict is made, and the directory is released once more.
      val observed = observe(w.launch(reader))
      val (_, lines) = strictly(w, observed, verifyOrdinary)
      assert(lines.nonEmpty)
      probe.assertAvailable(shared = false, available = true)
    } }
  }


  /** The calls, documents and longest statement of each strict walk over a released import that holds real work of both walks. */
  private def profiled[A](db: TestDatabase)(work: => A): (A, Vector[(Int, String)]) = driver(db) { named =>
    named.getCollection("system.profile").drop()
    named.runCommand(new BsonDocument("profile", new org.bson.BsonInt32(2)).append("slowms", new org.bson.BsonInt32(0)))
    val answer = try work finally { named.runCommand(new BsonDocument("profile", new org.bson.BsonInt32(0))); () }
    val seen = Vector.newBuilder[(Int, String)]
    named.getCollection("system.profile", classOf[BsonDocument]).find().forEach { entry =>
      seen += entry.getNumber("millis", new org.bson.BsonInt32(0)).intValue -> s"${entry.getString("op", new org.bson.BsonString("?")).getValue} ${entry.getString("ns", new org.bson.BsonString("?")).getValue}"
      ()
    }
    answer -> seen.result()
  }

  database.test("the strict walks of a released import are measured once: calls, documents, statements and the longest of each, beside the limits of a turn") { db =>
    timed("strict walks measured") { worlds(db, opted) { w =>
      w.complete(history = true).getOrElse(fail("the import was stopped"))
      val reader = new Reader
      worked(w, reader)
      val observed = observe(w.launch(reader))
      println(s"  limits: ordinary page ${SearchFillWalk.PageSize}, retries ${SearchFill.Retries}; held ${MongoSearchCommands.HeldTurn}")
      Vector(verifyOrdinary, verifyPieces, verifyHeld, fill, fill).foreach { command =>
        val was = serverCost(db); val started = System.nanoTime()
        val ((answer, _), statements) = profiled(db)(strictly(w, observed, command))
        println(f"  measured ${command.name} ${command.arguments.mkString(" ")}%s: answered $answer, ${(System.nanoTime() - started) / 1e9}%.3f s, load $load; server cost (requests, bytes sent, documents returned, index keys, documents examined): ${serverCost(db).zip(was).map(_ - _).mkString(", ")}; statements ${statements.size}; longest (ms, op, namespace) ${statements.sortBy(-_._1).take(3).mkString("; ")}")
      }
    } }
  }

}

/** The independent images that these suites compare around every probe, refusal and admission: the directory through a recursive
  * listing that never follows a link, the database through its physical catalogue, its head and every document. */
private[mongodb] object ImportedFilesObservations {
  /** One entry of the directory, read without following a link: name, type, device, inode, links, length and SHA-256 (regular files). */
  type Entry = (String, String, Long, Long, Long, Long, String)
  def listing(root: Path): Vector[Entry] = {
    val found = Vector.newBuilder[Entry]
    def visit(path: Path): Unit = {
      val basic = Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val unix = Files.readAttributes(path, "unix:dev,ino,nlink", LinkOption.NOFOLLOW_LINKS)
      def number(name: String): Long = unix.get(name).asInstanceOf[java.lang.Number].longValue
      val kind = if (basic.isSymbolicLink) "link" else if (basic.isDirectory) "dir" else if (basic.isRegularFile) "file" else "other"
      // A lock file is never opened: closing any descriptor of it would release the lock this process holds on it (POSIX), which is the
      // very standing the lease is judged by. Its identity, links and length (empty) are recorded.
      val locked = path.getFileName != null && path.getFileName.toString.endsWith(".lock")
      val (size, digest) = if (kind == "file" && locked) basic.size() -> "" else if (kind == "file") {
        val hash = MessageDigest.getInstance("SHA-256")
        Using.resource(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) { in =>
          val buffer = new Array[Byte](8192)
          Iterator.continually(in.read(buffer)).takeWhile(_ >= 0).foreach(read => hash.update(buffer, 0, read))
        }
        basic.size() -> hash.digest().map(b => f"$b%02x").mkString
      } else 0L -> ""
      found += ((root.relativize(path).toString, kind, number("dev"), number("ino"), number("nlink"), size, digest))
      if (kind == "dir") Using.resource(Files.list(path))(_.iterator().asScala.toVector).sortBy(_.toString).foreach(visit)
    }
    visit(root)
    found.result().sortBy(_._1)
  }

  type Image = (Vector[BsonDocument], Vector[(String, String, BsonDocument, Vector[BsonDocument], Option[UUID], Vector[BsonDocument])])
  def image(db: TestDatabase): Image = {
    val observed = MongoInventory.read(db.endpoint, MongoLimits.production)
    (observed.headRows, observed.objects.map(o => (o.name, o.kind, o.options, o.indexes, o.uuid, db.rows(o.name))).sortBy(_._1))
  }
  val Writes = List("insert", "update", "delete", "findAndModify", "create", "createIndexes", "drop", "dropIndexes")
  def written(db: TestDatabase): List[Long] = Writes.map(command => scala.util.Try(db.ran(command)).getOrElse(0L))
  def head(db: TestDatabase): Long = db.store().read(_.head)

  /** What the first serving of a Files import may do to the database (ruling K and the installation that follows it): the problems
    * found, none when the serving did no more than install. The head moved. Of every collection that existed before: the identity, the
    * options and the indexes are those it had, except that a collection of `gained` (a shell of an interrupted creation, which keeps its
    * identity) holds exactly its former indexes and the named ones; no document is gone, except the declared accounts' sessions and
    * tokens, which the installation ends as every start does; each collection of `kept` (what the transfer and the import own) holds exactly
    * the documents it held; and, given `rewrites`, a document is another's only in the collections named (the installation's own writes).
    * Of every collection that was made: it is one of the release's (`released`). */
  def installationOf(before: Image, after: Image, kept: Set[String], released: Set[String]): Vector[String] =
    installationOf(before, after, kept, released, Map.empty, None)
  def installationOf(before: Image, after: Image, kept: Set[String], released: Set[String], gained: Map[String, Set[String]], rewrites: Option[Set[String]]): Vector[String] = {
    val ended = Set("ponygirls_account_sessions", "ponygirls_account_tokens")
    val had = before._2.map(c => c._1 -> c).toMap
    def names(indexes: Vector[BsonDocument]): Set[String] = indexes.map(_.getString("name").getValue).toSet
    def ordered(indexes: Vector[BsonDocument]): Vector[BsonDocument] = indexes.sortBy(_.getString("name").getValue)
    val problems = Vector.newBuilder[String]
    if (after._1 == before._1) problems += "the head did not move"
    after._2.foreach { c =>
      had.get(c._1) match {
        case None =>
          if (!released(c._1)) problems += s"a collection that is not of the release: ${c._1}"
        case Some(was) =>
          if (was._5 != c._5) problems += s"a collection was replaced: ${c._1}"
          if (was._3 != c._3) problems += s"the options of ${c._1} changed"
          gained.get(c._1) match {
            case Some(added) =>
              if (names(c._4) != names(was._4) ++ added || !was._4.forall(index => c._4.contains(index))) problems += s"${c._1} does not hold its former indexes and exactly the declared ones"
            case None =>
              if (ordered(c._4) != ordered(was._4)) problems += s"the indexes of ${c._1} changed"
          }
          if (kept(c._1) && c._6.map(_.toString).toSet != was._6.map(_.toString).toSet) problems += s"a collection of the transfer or the import changed: ${c._1}"
          val gone = was._6.filterNot(d => c._6.exists(_.get("_id") == d.get("_id")))
          if (gone.nonEmpty && !ended(c._1)) problems += s"a document is gone from ${c._1}: ${gone.map(_.toString.take(160))}"
      }
    }
    had.keySet.diff(after._2.map(_._1).toSet).foreach(name => problems += s"a collection is gone: $name")
    rewrites.foreach(allowed => (rewrittenIn(before, after) -- allowed).toVector.sorted.foreach(name => problems += s"a document of $name was rewritten"))
    problems.result()
  }

  /** The collections of `before` in which a document of the same `_id` is another after. */
  def rewrittenIn(before: Image, after: Image): Set[String] = {
    val now = after._2.map(c => c._1 -> c).toMap
    before._2.filter(was => now.get(was._1).exists(c => was._6.exists(d => c._6.exists(e => e.get("_id") == d.get("_id") && e != d)))).map(_._1).toSet
  }
}
