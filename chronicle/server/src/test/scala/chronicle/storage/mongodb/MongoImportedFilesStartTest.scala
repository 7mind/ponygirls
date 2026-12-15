package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.Wire
import chronicle.api.{IngestRequest, Message, RawFile}
import chronicle.plugins.StoreLaunch
import chronicle.storage.files.{BoundedBlocks, CandidatePage, Cursor as DiskCursor, DiskByteFixture, DiskImmutableBytes, ImmutableBytes, ObjectId,
  OwnerIdentity, OwnerScope, RootBinding, Sha256, Shard}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.Manifest.IndexPolicy
import chronicle.storage.transfer.Fixtures as F
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.mongodb.{MongoLimits, ServerSuite, TestDatabase}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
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
  private final class World(val db: TestDatabase, val dir: DiskByteFixture.Root, keyDir: Path) {
    val key: Path = keyDir.resolve("key")
    Files.writeString(key, "A" * 43)
    Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"))
    private val base = Product.config()
    val config: Config = base.copy(users = base.users.take(1).map(_.copy(admin = true)), accounts = Some(AccountsConfig(true, Some(key.toString),
      SignupConfig(true, false, AccountsConfig.defaultMaxUsers), EnrollmentConfig(false, AccountsConfig.defaultEnrollmentTtlSeconds), None, Nil)))
    val manifest: EmbeddingManifest = EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None)
    val adopted: AdoptedManifest = AdoptedManifest(manifest, ManifestSource.Declared, Instant.EPOCH)
    val trusted: TransferCommandBindings.Authority = TransferCommandBindings.authority(config, adopted)
    val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
    val archiveId: UUID = UUID.randomUUID()
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val pin: RootBinding = { val reserved = dir.reserve(archiveId); dir.adopt(reserved); reserved }
    val owner: String = trusted.declaration.users.head.id
    val target: TransferCommandConfig.Target = TransferCommandConfig.Target.Mongo(db.endpoint, 3.seconds)
    /** The session the import carries and the bytes of its second file. */
    var session: UUID = scala.compiletime.uninitialized

    /** The import to Complete, then the hand-off stamp of its retirement on the real directory. The exclusive handle the import
      * needs is closed before this returns: nothing of this world holds the directory afterwards. */
    def complete(files: Vector[Vector[Array[Byte]]] = usual): Complete = {
      val opened = dir.openExclusive(pin)
      val done = try {
        val disk = new Disk(dir, pin, opened)
        val header = trusted.bindings.header(PostgresLifecycle.searchFillSchema._2, archiveId, id, Instant.EPOCH).copy(placement = Placement.Files(pin))
        val admitted = for { namespace <- Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace); user <- trusted.declaration.users if user.enabled }
          yield Record.AdmissionAccount(namespace, user.id): Record
        val seeded = MongoTransferRegistryImportFixtures.basic(config)
        val (rows, objects, imported) = archive(disk, owner, files)
        session = imported
        val seed = seeded.copy(header = header, records = seeded.records ++ admitted ++ rows, objects = objects)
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
          MongoCommandEndpoint.filesOpener.open(target, new NativeRequest(trusted, archiveId, id, None, production), new FilesPlacement(pin, loan)).use { native =>
            val asked = FreezeRequest(id, native.observed.identity, Placement.Files(pin))
            new StoreMigration(source, native.importer, Some(roots), archiveId, asked, production, IO.pure(false), _ => IO.unit).run
          }
        }) match {
          case StoreMigration.Result.Finished(complete) => complete
          case other => throw new AssertionError(s"expected Finished, got $other")
        }
      } finally opened.close()
      dir.publishHandoff(pin, Sha256(RootAuthority.handoffDigest(pin, done.retirement).hex))
      done
    }
  }

  private def worlds[A](db: TestDatabase)(use: World => A): A = {
    val keys = Files.createTempDirectory("chronicle-imported-files-key-")
    try DiskByteFixture.unbound(dir => use(new World(db, dir, keys))) finally {
      Files.deleteIfExists(keys.resolve("key")); Files.delete(keys)
    }
  }

  private final class Reader {
    val built = new java.util.concurrent.atomic.AtomicInteger(0)
    val build: MongoImportedStoreStart.Reader = (store, endpoint, deployment, bounds) => { built.incrementAndGet(); MongoTransfer.over(store, endpoint, deployment, bounds) }
  }

  /** One serving through a launcher: observe, resolve on the observation, start, and hand the served store to `body`. */
  private def serving[A](w: World, launch: StoreLaunch)(body: MongoSelectedStore => A): A = {
    val observed = run(launch.waited.use(identity))
    val chosen = EmbeddingResolution.declared(w.config, observed.saved)
    run(observed.resolve(chosen).serving(w.config, EmbeddingIdentity.declared(chosen, _ => ())).start
      .use(started => IO.blocking(body(started.value.asInstanceOf[MongoSelectedStore]))))
  }

  private def code(work: => Any): String = intercept[DomainError](work).code

  database.test("RED (point 1): the existing launcher entrances refuse a completed Files import, and no checked route delivers it on its stamped directory") { db =>
    timed("red: no checked Files route") { worlds(db) { w =>
      w.complete()
      val reader = new Reader
      val onDisk = NativeStoreSettings.Mongo(db.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(w.dir.path))
      val inStore = NativeStoreSettings.Mongo(db.endpoint, 30.seconds, NativeStoreSettings.Placement.InStore)
      // What stands today, and must stay: both settings of the existing entrances are refused by code.
      assertEquals(code(serving(w, MongoSelectedStore.launchOver(inStore, None, reader.build))(_ => ())), "store-placement")
      assertEquals(code(serving(w, MongoSelectedStore.launchOver(onDisk, None, reader.build))(_ => ())), "store-placement")
      // The failure to fix: the archive the import inherited is not delivered by any route, whatever the operator selects.
      val delivered = scala.util.Try(serving(w, MongoSelectedStore.launchOver(onDisk, None, reader.build))(served =>
        served.storage.raws(1 << 20).raw(w.owner, w.session, Some(1)).files.map(_.content)))
      assert(delivered.isSuccess, s"no checked route delivers the imported Files archive: ${delivered.failed.toOption.map(_.toString)}")
      assertEquals(delivered.get, List("", "0123456789abcdef0123456789abcdef"))
    } }
  }
}
