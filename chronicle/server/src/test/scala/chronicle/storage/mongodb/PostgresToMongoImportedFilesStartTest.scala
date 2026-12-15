package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.Wire
import chronicle.storage.transfer.Manifest.IndexPolicy
import chronicle.api.{IngestRequest, Message}
import chronicle.plugins.StoreLaunch
import chronicle.storage.clickhouse.SuccessorRootLockProbe
import chronicle.storage.files.{BoundedBlocks, ByteFailure, CandidatePage, Cursor as DiskCursor, DiskByteFixture, DiskImmutableBytes, ImmutableBytes, ObjectId,
  ObservedImmutableBytes, OwnerIdentity, OwnerScope, Prepared, RootBinding, Shard, WriterToken}
import chronicle.storage.files.ObservedImmutableBytes.Operation
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import ponygirls.mongodb.{Doc, MongoInventory, MongoLimits, Query, ServerSuite, TestDatabase}
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import MongoExtentRows.Objects
import MongoTransferProtocolTest.{authoritySeed, deployment}

/** The pair acceptance of the start of a completed Files import: a real owned PostgreSQL whose archive is file-placed over a real
  * directory is moved by the runner (`StoreMigration`, over the real lender of the offline root and the real exporter) into a real
  * owned MongoDB through the Files entrance of the command endpoint, exactly as `PostgresToMongoFilesControlTest` does (this suite
  * copies that world; its loan is the same implementation of the frozen `RootLoan`). The MongoDB archive is then STARTED on the
  * inherited, stamped directory through the dark launcher entrance of the Files import, with the operator's own pin. The source's
  * Retired standing, its root receipt and the hand-off stamp are the independent evidence of the other database and of the
  * directory; the directory and the database are compared through independent images around the observation and the admission. */
final class PostgresToMongoImportedFilesStartTest extends ServerSuite {
  // The owner's rule for a new case of this campaign: three times its largest completed time, rounded up to 15 s; set by
  // the coordinator. The one case completed in 140.6 s (host load 51 to 46), 127.7 s (27 to 45) and 124.5 s (about 23),
  // on 14 and 15 December 2026.
  override val munitTimeout = 435.seconds

  import TransferCommandBindings.{Authority, FilesPlacement, Native, NativeRequest, RootLoan}

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"files pair case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private def refusal(done: Either[Throwable, ?]): Option[(Refusal, Option[Kind])] = done.left.toOption.collect { case t: TransferFailure => t.code -> t.kind }
  private def code(done: Either[Throwable, ?]): Option[Refusal] = refusal(done).map(_._1)
  private val dropped: IO[Unit] = IO.raiseError(TransferFailure(Refusal.Interrupted))

  /** The directory, with what a case needs of it beside the lender. */
  private def listing(dir: DiskByteFixture.Root): Vector[(String, Long, Long)] = Using.resource(Files.walk(dir.path.resolve("objects"))) { walk =>
    walk.iterator().asScala.filter(Files.isRegularFile(_)).map { p =>
      (dir.path.relativize(p).toString, Files.size(p), Files.getAttribute(p, "unix:ino").asInstanceOf[java.lang.Long].longValue)
    }.toVector.sorted
  }

  // ---- the loan: the real lender of the root, and the very exporter the runner reads -------------------------------------

  private val readOnly: ByteFailure = ByteFailure.Invalid("the exporter's borrow is read only")
  /** ONE exporter serves the whole run (its seal is what permits its copy reads); the borrow it reads through is the one the
    * real lender lends for the operation in progress, and nothing outside it. */
  private final class Lent(root: PostgresTransferRoot, pin: RootBinding) {
    private val current = new AtomicReference[PostgresTransferPreparation.RootBorrow]()
    private def held: PostgresTransferPreparation.RootBorrow = Option(current.get()).getOrElse(throw TransferFailure(Refusal.RootAuthority))
    val delegate: PostgresTransferPreparation.RootBorrow = PostgresTransferPreparation.RootBorrow(PostgresFrozenTransferArchiveFiles.RootBytes(pin, new ImmutableBytes {
      def withStaging[A](token: WriterToken)(body: => A): A = throw readOnly
      def tryReclaim[A](shard: Shard)(body: => A): Option[A] = throw readOnly
      def put(writerToken: WriterToken, boundedBlocks: BoundedBlocks): Prepared = throw readOnly
      def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = held.root.bytes.read(id, offset, count)
      def erase(id: ObjectId): Unit = throw readOnly
      def candidates(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = throw readOnly
    }), IO.defer(Option(current.get()).fold(IO.raiseError[Unit](TransferFailure(Refusal.RootAuthority)))(_.requireUnchanged)))
    def scoped[A](use: IO[A]): IO[A] = root.borrowingInventory { (lent, _) =>
      Resource.make(IO(current.getAndSet(lent)))(prior => IO(current.set(prior))).use(_ => use)
    }
  }
  private final class LentSource(fence: PostgresTransferFence, scratch: Path, config: Config, db: Database, bounds: Bounds, lent: Lent) extends StoreRetirement {
    private val one = new PostgresTransferExport(fence, scratch, db.profiles, config.indexingPolicy.defaultEnabled, bounds, bounds, Some(lent.delegate))
    @volatile var loseThaw = false
    def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = one.terminalEvidence(id)
    def finishPreparation(decision: TransferTerminal): IO[Unit] = one.finishPreparation(decision)
    def standing: IO[SourceStanding] = one.standing
    def freeze(request: FreezeRequest): IO[Frozen] = one.freeze(request)
    def beginCancel(id: FreezeId): IO[Cancelling] = one.beginCancel(id)
    def thaw(cancelling: Cancelling, disabled: Disabled, reclaim: Option[RootReclaim]): IO[SourceStanding] =
      one.thaw(cancelling, disabled, reclaim).flatTap(_ => IO.defer(if (loseThaw) { loseThaw = false; dropped } else IO.unit))
    def retire(reservation: Reservation, verified: Verified): IO[Retirement] = lent.scoped(one.retire(reservation, verified))
    def exporting[A](requested: Bounds)(work: ExportView => IO[A]): IO[A] = lent.scoped(one.exporting(requested)(work))
  }
  private final class PairLoan(root: PostgresTransferRoot, source: StoreRetirement) extends RootLoan {
    val borrows = new AtomicInteger(0)
    val readings = new AtomicInteger(0)
    def borrowing[A](use: (PostgresTransferPreparation.RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = IO.defer { borrows.incrementAndGet(); root.borrowingInventory(use) }
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = IO.defer { readings.incrementAndGet(); source.exporting(bounds)(use) }
  }

  private final class Hooks {
    @volatile var afterReserve: IO[Unit] = IO.unit
    @volatile var afterFill: JournalEntry => IO[Unit] = _ => IO.unit
    @volatile var afterVerify: Verified => IO[Unit] = _ => IO.unit
  }
  private final class Tap(base: StoreImport, hooks: Hooks) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission).flatTap(_ => IO.defer(hooks.afterReserve))
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit)
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] =
      base.fill(reservation, progress, bounds).flatTap(entry => IO.defer(hooks.afterFill(entry)))
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] =
      base.verifyAt(reservation, witness).flatTap(v => IO.defer(hooks.afterVerify(v)))
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  // ---- the world: a real PostgreSQL archive over a real directory, a real MongoDB, the runner ----------------------------

  private val content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)

  private final class World(val mongo: TestDatabase, val config: Config, val db: Database, val scratch: Path, val dir: DiskByteFixture.Root, val pin: RootBinding,
      val authority: Authority, val sessions: Vector[UUID]) {
    val archive: UUID = pin.archive
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val bounds: Bounds = Bounds.Production
    val bindings: PostgresTransferFence.Bindings = authority.bindings.copy(placement = Placement.Files(pin))
    val fence = new PostgresTransferFence(db, bindings)
    val target: TransferCommandConfig.Target = TransferCommandConfig.Target.Mongo(mongo.endpoint, 3.seconds)
    private val importer = new AtomicReference[StoreImport]()
    val root: PostgresTransferRoot = run(PostgresTransferRoot.offline(dir.location, pin, db, bindings, new PostgresTransferRoot.Target {
      def standing(freeze: FreezeId): IO[TargetStanding] = IO.defer(importer.get().standing(Some(freeze)))
      def disable(cancelling: Cancelling): IO[Disabled] = IO.defer(importer.get().disable(cancelling))
    }))
    val lent = new Lent(root, pin)
    val source = new LentSource(fence, scratch, config, db, bounds, lent)
    val loan = new PairLoan(root, source)
    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, bounds)
    def frozen: Frozen = run(source.standing) match {
      case SourceStanding.Frozen(f) => f
      case SourceStanding.Retired(r) => r.reservation.frozen
      case SourceStanding.Cancelling(c) => c.frozen
      case other => throw new AssertionError(s"unexpected source $other")
    }
    def sourceNow(): SourceStanding = run(source.standing)
    def rootNow(): (SourceStanding, Option[RootReceipt]) = run(fence.rootStanding)
    def stamps(): Vector[String] = Using.resource(Files.list(dir.path))(_.iterator().asScala.map(_.getFileName.toString).filter(_.startsWith(".handoff-v1-")).toVector)

    def native[A](resumed: Option[Frozen], pin: RootBinding, loan: RootLoan)(use: Native => IO[A]): IO[A] =
      MongoCommandEndpoint.filesOpener.open(target, request(resumed), new FilesPlacement(pin, loan)).use(use)
    /** The standing a fresh opening observes, with the loan it was given (none is used). */
    def observed(resumed: Option[Frozen]): TargetStanding = {
      val fresh = new PairLoan(root, source)
      val seen = run(native(resumed, pin, fresh)(n => IO.pure(n.observed.standing)))
      assertEquals((fresh.borrows.get, fresh.readings.get), (0, 0))
      seen
    }
    /** One invocation of the runner over a freshly opened importer, entered through the Files entrance of the endpoint. */
    def attempt(resumed: Option[Frozen], hooks: Hooks, cancel: Boolean): Either[Throwable, StoreMigration.Result] = run(
      native(resumed, pin, loan) { opened =>
        IO(importer.set(opened.importer)) *> {
          val asked = FreezeRequest(id, opened.observed.identity, Placement.Files(pin))
          val runner = new StoreMigration(source, new Tap(opened.importer, hooks), Some(root), archive, asked, bounds, IO.pure(false), _ => IO.unit)
          (if (cancel) runner.cancel else runner.run).attempt
        }
      }.attempt.map(_.flatMap(inner => inner)))
    def objectRows(): Vector[(ObjectId, UUID)] = mongo.store(ServerSuite.Limits).read { r =>
      Objects.in(r).all(Query.all).map(raw => MongoExtentRows.obj(pin, raw)).map(o => o.id -> o.source)
    }
    def move(): Unit = mongo.store(ServerSuite.Limits).write(_.in("after_serving").put(Doc("_id" -> Doc.text(UUID.randomUUID().toString))))
  }

  private def inWorld[A](mongo: TestDatabase)(use: World => A): A = TransferPairSupport.postgres { base =>
    TransferPairSupport.started(base) { db =>
      val adopted = db.transaction(EmbeddingLedger.saved).getOrElse(throw new AssertionError("the fixture adopted no manifest"))
      val authority = TransferCommandBindings.authority(base, adopted)
      val archive = run(new PostgresTransferFence(db, authority.bindings).standing) match {
        case SourceStanding.Active(a) => a
        case other => throw new AssertionError(s"the fresh archive is not Active: $other")
      }
      DiskByteFixture.fresh { scratch => DiskByteFixture.unbound { dir =>
        var seeded = Vector.empty[UUID]
        val pin = dir.reserve(archive)
        dir.adopt(pin)
        val bindings = authority.bindings.copy(placement = Placement.Files(pin))
        // Two sessions of equal content: two objects of the directory that a substitution cannot be told by.
        Using.resource(new Database(base, IndexProfileCatalog.current(base))) { sessions =>
          val gate = new PostgresFilePlacement.Gate(sessions)
          run(PostgresFileWrites.openSource(dir.location, pin, db, bindings).use { selection => IO.blocking {
            val written = selection.archive(db, base, RevisionLayoutPolicy.Epochs, RawStream.Policy.production, logstage.IzLogger(), gate)
            seeded = Vector.fill(2)(UploadFixtures.source()).map(source => written.ingest("a", UploadFixtures.request(source, 0, content)).sessionId)
          } })
        }
        use(new World(mongo, base, db, scratch, dir, pin, authority, seeded))
      } }
    }
  }

  private def finished(done: Either[Throwable, StoreMigration.Result]): Complete = done match {
    case Right(StoreMigration.Result.Finished(c)) => c
    case other => fail(s"expected Finished, got $other")
  }
  private def reserved(standing: TargetStanding): Progress = standing match {
    case TargetStanding.Reserved(_, progress) => progress
    case other => fail(s"expected Reserved, got $other")
  }
  /** Stops the run when the last fill unit returned, after `act` (a plant) ran. */
  private def atReady(hooks: Hooks)(act: => Unit): Unit = hooks.afterFill = entry =>
    if (entry.next.phase == Phase.Ready) IO.blocking(act) *> dropped else IO.unit

  private val obs = ImportedFilesObservations
  private def domainCode(work: => Any): String = intercept[DomainError](work).code

  private final class StartReader {
    val built = new AtomicInteger(0)
    def of(pin: RootBinding): MongoImportedStoreStart.Reader = (store, endpoint, deployment, bounds) => {
      built.incrementAndGet(); MongoTransfer.overFiles(store, endpoint, deployment, bounds, pin)
    }
  }
  private def launching(w: World, reader: StartReader, selected: RootBinding): StoreLaunch =
    MongoSelectedStore.launchImportedFilesAt(NativeStoreSettings.Mongo(w.mongo.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(w.dir.path)),
      w.dir.location, selected, w.bounds, reader.of(selected))
  private def observing(launch: StoreLaunch): StoreLaunch.Observation = run(launch.waited.use(identity))
  private def serving[A](w: World, observed: StoreLaunch.Observation)(body: MongoSelectedStore => A): A = {
    val resolution = EmbeddingResolution.declared(w.config, observed.saved)
    run(observed.resolve(resolution).serving(w.config, EmbeddingIdentity.declared(resolution, _ => ())).start
      .use(started => IO.blocking(body(started.value.asInstanceOf[MongoSelectedStore]))))
  }
  private def raw(served: MongoSelectedStore, session: UUID): List[String] = served.storage.raws(1 << 20).raw("a", session, Some(1)).files.map(_.content)

  database.test("a real file-placed PostgreSQL archive, moved to MongoDB, is started on its inherited directory: read, written, reopened; the source stays Retired and nothing of PostgreSQL is asked") { mongo =>
    timed("start on the inherited directory") { inWorld(mongo) { w =>
      val c = finished(w.attempt(None, new Hooks, cancel = false))
      val sourceAt = w.sourceNow()
      val rootAt = w.rootNow()
      assertEquals(w.stamps().size, 1)
      val reader = new StartReader
      val probe = SuccessorRootLockProbe.on(w.dir.path)
      val directory = obs.listing(w.dir.path)
      val image = obs.image(mongo)
      val ran = obs.written(mongo)
      def unchanged(): Unit = {
        assertEquals(obs.listing(w.dir.path), directory)
        assertEquals(obs.image(mongo), image)
        assertEquals(obs.written(mongo), ran)
      }

      // One database-only observation: no directory is touched, nothing is written, no importer is built.
      val observed = observing(launching(w, reader, w.pin))
      assertEquals(reader.built.get, 0)
      unchanged()
      probe.assertAvailable(shared = false, available = true)

      // The operator's pin is another root: refused by its code, nothing is read of the directory, nothing is written.
      val wrong = RootBinding(w.pin.version, w.pin.archive, UUID.randomUUID(), w.pin.device, w.pin.inode)
      assertEquals(domainCode(serving(w, observing(launching(w, reader, wrong)))(_ => ())), "store-placement")
      unchanged()

      // The start under the lease: the inherited files are the ones PostgreSQL wrote, and a normal write goes to the directory.
      var written = Option.empty[UUID]
      val released = (Catalogue.all ++ MongoExternalFileRows.collections).map(_.name).toSet ++ ponygirls.retrieval.mongodb.MongoRetrieval.Collections.map(_._1) ++
        ponygirls.auth.mongodb.MongoAccountTransferData.catalogue.keySet ++
        Vector(MongoPiecesJournalDocs.collection, MongoPiecesSweepNotices.collection, MongoHeldPiecesJournal.collection, MongoHeldRestoreJournal.collection).map(_.name)
      val owned = (Vector(MongoTransferJournal.control, MongoTransferJournal.journal, MongoTransferJournal.anchor, MongoFilePlacement.bindingRows) ++
        MongoExtentRows.collections ++ ContentPorts.collections ++ UploadRows.collections).map(_.name).toSet
      serving(w, observed) { served =>
        // The first serving installed search and nothing else of the import changed: the directory is as the transfer left it, what the
        // transfer and the import own is as it was, the receipt binds the selected root and no collection of the release is absent.
        assertEquals(obs.listing(w.dir.path), directory)
        assertEquals(obs.installationOf(image, obs.image(mongo), owned, released), Vector.empty[String])
        assertEquals(mongo.rows(Layout.collection.name).filter(_.getString("_id").getValue == "chronicle-search-installation").map(_.get("fileRoot")),
          Vector(ponygirls.mongodb.Doc.bytes(w.pin.encode)))
        assertEquals(MongoImportedStoreEvidence.catalogue(MongoInventory.read(mongo.endpoint, MongoLimits.production)), Vector.empty[String])
        probe.assertAvailable(shared = true, available = true)
        probe.assertAvailable(shared = false, available = false)
        w.sessions.foreach(session => assertEquals(raw(served, session), List(content.raw)))
        val receipt = served.storage.ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, content))
        assertEquals(raw(served, receipt.sessionId), List(content.raw))
        written = Some(receipt.sessionId)
      }
      probe.assertAvailable(shared = false, available = true)
      val after = obs.listing(w.dir.path)
      directory.foreach { kept =>
        val now = after.find(_._1 == kept._1).getOrElse(fail(s"an inherited entry is gone: ${kept._1}"))
        assertEquals((now._2, now._3, now._4), (kept._2, kept._3, kept._4))
        if (kept._2 == "file") assertEquals(now, kept)
      }
      assert(after.size > directory.size)

      // Reopened at a later head: the inherited bytes and the write are there; the stamp and the source are as the transfer left them.
      serving(w, observing(launching(w, reader, w.pin))) { served =>
        w.sessions.foreach(session => assertEquals(raw(served, session), List(content.raw)))
        assertEquals(raw(served, written.get), List(content.raw))
      }
      assertEquals(w.sourceNow(), sourceAt)
      assertEquals(w.rootNow(), rootAt)
      assertEquals(rootAt, (SourceStanding.Retired(c.retirement), Some(RootReceipt.Handoff(c.handoff.get))): (SourceStanding, Option[RootReceipt]))
      assertEquals(w.stamps().size, 1)

      // The hand-off stamp removed: the lease is refused by its code, the directory and the database are left as they are.
      val stamp = w.dir.path.resolve(w.stamps().head)
      val marker = w.dir.path.resolve(chronicle.storage.files.FileLayout.Marker)
      Files.delete(stamp)
      val before = (obs.listing(w.dir.path), obs.image(mongo))
      assertEquals(domainCode(serving(w, observing(launching(w, reader, w.pin)))(_ => ())), "store-binding")
      assertEquals((obs.listing(w.dir.path), obs.image(mongo)), before)
      Files.createLink(stamp, marker)
      serving(w, observing(launching(w, reader, w.pin)))(served => assertEquals(raw(served, written.get), List(content.raw)))
    } }
  }
}
