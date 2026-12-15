package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.Wire
import chronicle.storage.transfer.Manifest.IndexPolicy
import chronicle.api.{IngestRequest, Message}
import chronicle.plugins.StoreLaunch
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

/** The pair acceptance of the MongoDB Files join: a real owned PostgreSQL whose archive is file-placed over a real directory,
  * frozen and read by the real exporter, the directory lent by the real lender of its offline root
  * (`PostgresTransferRoot.borrowingInventory`), a real owned MongoDB entered through the Files entrance of the command
  * endpoint, and the runner's own `StoreMigration`. THE COMMAND'S OWN LOAN is not on this tree: [[Lent]] and [[PairLoan]] are
  * this suite's implementation of the frozen `RootLoan` over the same two real parts (scoped, revocable, refusing the root
  * outside the runner's work); the coordinator reruns this suite where the command's loan is merged. Every plant is made in
  * the target's own stored form or in the directory and read back before the product is called. */
final class PostgresToMongoFilesControlTest extends ServerSuite {
  // Nine cases. The slowest, the interrupted first creation of a completed import (added on 15 December 2026), completed in
  // 150.6 s at a host load of 54 to 55, in 142.2 s at 57 to 50, and in 110.2 s and 101.6 s at 39 to 25; the whole run to
  // Complete in 143.6 s at 53 to 41 and in 128.9 s at 29 to 59 on 14 December (stray 117.8 s, swap 114.9 s, moved head
  // 100.3 s). Three times the largest, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout = 465.seconds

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
      val authority: Authority) {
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
        val pin = dir.reserve(archive)
        dir.adopt(pin)
        val bindings = authority.bindings.copy(placement = Placement.Files(pin))
        // Two sessions of equal content: two objects of the directory that a substitution cannot be told by.
        Using.resource(new Database(base, IndexProfileCatalog.current(base))) { sessions =>
          val gate = new PostgresFilePlacement.Gate(sessions)
          run(PostgresFileWrites.openSource(dir.location, pin, db, bindings).use { selection => IO.blocking {
            val written = selection.archive(db, base, RevisionLayoutPolicy.Epochs, RawStream.Policy.production, logstage.IzLogger(), gate)
            Vector.fill(2)(UploadFixtures.source()).foreach(source => written.ingest("a", UploadFixtures.request(source, 0, content)))
          } })
        }
        use(new World(mongo, base, db, scratch, dir, pin, authority))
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

  database.test("a real file-placed PostgreSQL archive crosses to MongoDB through the real lender: nothing is copied or written, the source is retired, the Complete needs no loan") { mongo =>
    timed("run") { inWorld(mongo) { w =>
      val hooks = new Hooks
      val before = listing(w.dir)
      val pgObjects = w.db.transaction(c => Sql.rows(c, "SELECT encode(object_id,'hex') FROM ch_file_objects")(_.getString(1))).toSet
      assertEquals(pgObjects.size, 2)
      // Inside the exclusion: a lent facet that outlives its callback is revoked on every call; outside it there is no loan at all.
      hooks.afterReserve = w.loan.borrowing((borrow, listing) => IO.pure((borrow, listing))).flatMap { (borrow, facet) =>
        def revoked(what: String)(attempt: => Any): IO[Unit] = IO.blocking(scala.util.Try(attempt)).map {
          case scala.util.Failure(t: TransferFailure) => assertEquals(t.code, Refusal.RootAuthority, what)
          case other => fail(s"$what: expected RootAuthority, got $other")
        }
        revoked("shards")(facet.shards()) *> revoked("page")(facet.page(Shard(0), None, 1)) *> revoked("read")(borrow.root.bytes.read(ObjectId(0, 0), 0, 1)) *>
          borrow.requireUnchanged.attempt.map(done => assertEquals(code(done), Some(Refusal.RootAuthority), "requireUnchanged"))
      }
      val done = w.attempt(None, hooks, cancel = false)
      val c = finished(done)
      assertEquals(listing(w.dir), before) // not a name, a size or an inode changed
      assert(w.loan.borrows.get > 2 && w.loan.readings.get >= 1, s"the loan was used ${w.loan.borrows.get} and ${w.loan.readings.get} times")
      val handoff = c.handoff.getOrElse(fail("a Files Complete without its hand-off"))
      assertEquals(w.rootNow(), (SourceStanding.Retired(c.retirement), Some(RootReceipt.Handoff(handoff))): (SourceStanding, Option[RootReceipt]))
      assertEquals(w.stamps().size, 1)
      // The two objects of PostgreSQL are the two objects the target names: the same ids, not copies.
      assertEquals(w.objectRows().map(_._1.hex).toSet, pgObjects)
      // Outside the runner's exclusion neither facet of the loan exists.
      assertEquals(code(scala.util.Try(run(w.loan.borrowing((_, _) => IO.unit))).toEither), Some(Refusal.RootAuthority))
      assertEquals(code(scala.util.Try(run(w.loan.reading(w.bounds)(_ => IO.unit))).toEither), Some(Refusal.RootAuthority))
      // The historical Complete is observed with no loan; a later serving write moves the head, not the decision.
      w.move()
      assertEquals(w.observed(Some(w.frozen)), TargetStanding.Complete(c): TargetStanding)
      val again = w.attempt(Some(w.frozen), new Hooks, cancel = false)
      assertEquals(again.toOption, Some(StoreMigration.Result.Finished(c)))
    } }
  }

  database.test("equal-content objects of two sessions swapped after promotion pass every byte check and do not reach Verified: the source stays Frozen") { mongo =>
    timed("swap") { inWorld(mongo) { w =>
      val hooks = new Hooks
      var expected = Vector.empty[(ObjectId, UUID)]
      var planted = Vector.empty[(ObjectId, UUID)]
      // The plant is made when the last fill unit returned; the SAME importer's readback, a moment later, finds it.
      hooks.afterFill = entry => if (entry.next.phase != Phase.Ready) IO.unit else IO.blocking {
        val store = mongo.store(ServerSuite.Limits)
        val Vector((a, from), (b, other)) = w.objectRows().sortBy(_._2.toString): @unchecked
        val (x, y) = store.read { r => (MongoExtentRows.obj(w.pin, Objects.in(r).get(a.hex).get), MongoExtentRows.obj(w.pin, Objects.in(r).get(b.hex).get)) }
        store.write { write =>
          Objects.in(write).delete(a.hex); Objects.in(write).delete(b.hex)
          Objects.in(write).insert(MongoExtentRows.obj(w.pin, x.copy(id = b)))
          Objects.in(write).insert(MongoExtentRows.obj(w.pin, y.copy(id = a)))
        }
        expected = Vector(b -> from, a -> other)
        planted = w.objectRows().sortBy(_._2.toString)
      }
      val names = listing(w.dir)
      val done = w.attempt(None, hooks, cancel = false)
      assertEquals(planted, expected) // read back from the store before the product read it
      assertEquals(refusal(done), Some(Refusal.ManifestMismatch -> Some(Kind.FileExtent)))
      val frozen = w.frozen
      assertEquals(w.sourceNow(), SourceStanding.Frozen(frozen): SourceStanding)
      assertEquals(w.rootNow()._2, None)
      assertEquals(w.stamps(), Vector.empty)
      assertEquals(listing(w.dir), names)
    } }
  }

  database.test("an unowned final added in an unused shard after promotion is vetoed, never erased, and the source stays Frozen") { mongo =>
    timed("stray") { inWorld(mongo) { w =>
      val hooks = new Hooks
      var stray = Option.empty[Path]
      atReady(hooks) {
        val used = w.objectRows().map(_._1.shard.value).toSet
        val shard = (0 to 255).find(!used(_)).get
        val id = ObjectId((shard.toLong << 56) | 1L, 7L)
        val path = DiskByteFixture.finalPath(w.dir.path, id)
        Files.createDirectories(path.getParent, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        Files.write(path, Array.fill[Byte](5)(7))
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
        stray = Some(path)
      }
      assertEquals(code(w.attempt(None, hooks, cancel = false)), Some(Refusal.Interrupted))
      assert(Files.exists(stray.get), "the plant is not in the directory") // read back
      val frozen = w.frozen
      val second = w.attempt(Some(frozen), new Hooks, cancel = false)
      assertEquals(code(second), Some(Refusal.UnnamedErasePending))
      assert(Files.exists(stray.get), "the surplus was removed")
      assertEquals(Files.readAllBytes(stray.get).toVector, Vector.fill[Byte](5)(7))
      assertEquals(w.sourceNow(), SourceStanding.Frozen(frozen): SourceStanding)
      assertEquals(w.stamps(), Vector.empty)
    } }
  }

  database.test("a head moved after Verified retires nothing: the source stays Frozen and no hand-off is written") { mongo =>
    timed("moved head") { inWorld(mongo) { w =>
      val hooks = new Hooks
      hooks.afterVerify = _ => IO.blocking(w.move())
      val done = w.attempt(None, hooks, cancel = false)
      assertEquals(code(done), Some(Refusal.TargetChanged))
      val frozen = w.frozen
      assertEquals(w.sourceNow(), SourceStanding.Frozen(frozen): SourceStanding)
      assertEquals((w.rootNow()._2, w.stamps()), (None, Vector.empty[String]))
      // The Verified standing is not reopened at a head it did not produce.
      assertEquals(code(w.attempt(Some(frozen), new Hooks, cancel = false)), Some(Refusal.TargetChanged))
      assertEquals(w.sourceNow(), SourceStanding.Frozen(frozen): SourceStanding)
    } }
  }

  database.test("a cancellation of a reserved target loses its thaw reply and is read back with the archived reclaim: the source is Active again, no stamp, no re-freeze") { mongo =>
    timed("cancel") { inWorld(mongo) { w =>
      val hooks = new Hooks
      hooks.afterReserve = dropped
      assertEquals(code(w.attempt(None, hooks, cancel = false)), Some(Refusal.Interrupted))
      val frozen = w.frozen
      w.source.loseThaw = true
      assertEquals(code(w.attempt(Some(frozen), new Hooks, cancel = true)), Some(Refusal.Interrupted))
      // The thaw committed; its reply did not arrive. The source is Active again, the target holds the negative.
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
      val disabled = w.observed(Some(frozen)) match { case TargetStanding.Disabled(d) => d; case other => fail(s"expected Disabled, got $other") }
      val done = w.attempt(Some(frozen), new Hooks, cancel = true)
      val closed = done match {
        case Right(StoreMigration.Result.Cancelled(receipt)) => receipt
        case other => fail(s"expected Cancelled, got $other")
      }
      assertEquals(closed.negative.disabled, disabled)
      val reclaim = closed.reclaim.getOrElse(fail("a Files cancellation without its archived reclaim"))
      assertEquals((reclaim.root, reclaim.disabled, reclaim.cancelling), (w.pin, disabled, closed.negative.cancelling))
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
      assertEquals(w.stamps(), Vector.empty)
    } }
  }

  // ---- the measured joined limit ---------------------------------------------------------------------------------------

  private final class Disk(val dir: DiskByteFixture.Root, val root: RootBinding, val disk: DiskImmutableBytes) {
    val bytes: ObservedImmutableBytes = DiskByteFixture.observed(disk)
    val inventory: PostgresTransferRoot.RootInventory = new PostgresTransferRoot.RootInventory {
      def shards(): Vector[Shard] = if (!Files.exists(dir.path.resolve("objects"))) Vector.empty else Using.resource(Files.list(dir.path.resolve("objects"))) { list =>
        list.iterator().asScala.map(p => Shard(Integer.parseInt(p.getFileName.toString, 16))).toVector
      }
      def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = disk.candidates(shard, after, limit)
    }
    def put(data: Array[Byte]): ObjectId = {
      val token = MongoFilePlacement.fresh(OwnerIdentity(UUID.randomUUID(), OwnerScope.Writer, UUID.randomUUID()))
      bytes.withStaging(token)(bytes.put(token, BoundedBlocks(data.length.toLong, None, data.grouped(ImmutableBytes.MaxBlockBytes)))).id
    }
  }
  private final class Held(disk: Disk, view: () => ExportView) extends RootLoan {
    @volatile var held = false
    private def denied[A]: IO[A] = IO.raiseError(TransferFailure(Refusal.RootAuthority))
    def borrowing[A](use: (PostgresTransferPreparation.RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = IO.defer {
      if (!held) denied
      else {
        val live = new AtomicBoolean(true)
        val check = IO(if (!held || !live.get()) throw TransferFailure(Refusal.RootAuthority))
        val lent = PostgresTransferPreparation.RootBorrow(PostgresFrozenTransferArchiveFiles.RootBytes(disk.root, disk.bytes), check)
        (check *> use(lent, disk.inventory) <* check).guarantee(IO(live.set(false)))
      }
    }
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = if (!held) denied else use(view())
  }

  private def sourceView(frozen: Frozen, rows: Vector[Record], bounds: Bounds): ExportView = new ExportView {
    private val byKind = rows.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
    val witness: ExportWitness = ExportWitness.Source(frozen)
    def requireUnchanged: IO[Unit] = IO.unit
    def validateClosure: IO[Unit] = IO.unit
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(new AssertionError("the transfer reads the directory, not a window"))
    def page(kind: Kind, after: Option[Cursor]): IO[Page] = IO {
      val all = byKind.getOrElse(kind, Vector.empty)
      val rest = after.fold(all) { cursor =>
        cursor.check(kind, witness.snapshot)
        val last = cursor.position.asInstanceOf[CursorPosition.Keyset].last
        all.dropWhile(row => keyOrder.lteq(key(row), last))
      }
      val page = rest.take(bounds.records)
      Page(page, Option.when(page.size < rest.size)(Cursor(kind, witness.snapshot, CursorPosition.Keyset(key(page.last)))))
    }
  }

  /** One legacy revision of four files, one object each, whose lengths, one more for each, add up to `total`. Streaming digests: no
    * file is held whole. */
  private def joined(disk: Disk, lengths: Vector[Long]): (Vector[Record], Long) = {
    val source = UploadFixtures.source()
    val id = RevisionId(UUID.randomUUID(), 1)
    val old = ArchiveOrigin.Legacy(id)
    val message = Message("old", None, "user", "legacy body", None, 0)
    val files = Vector.newBuilder[Record]
    var at = 0L
    lengths.zipWithIndex.foreach { (length, index) =>
      val data = Array.tabulate[Byte](length.toInt)(i => ((i * 31 + index * 7 + 1) & 0xff).toByte)
      val digest = Digest(MessageDigest.getInstance("SHA-256").digest(data).toVector)
      val file = FileId(old, index)
      val reference = ValueRef(length, digest)
      files += Record.RevisionFile(id, index, file, s"file-$index.txt", reference)
      files += Record.File(file, reference)
      files += Record.FileExtent(file, 0L, disk.put(data), 0L, length, digest, disk.root)
      at += length
    }
    val request = UploadFixtures.request(source, 0, UploadFixtures.Content(List("{}"), List(message))).copy(files = Nil)
    val json = Wire.encode(IngestRequest.codecJson, request).mapObject(_.remove("messages").remove("files"))
    val rows = Vector[Record](Record.Source(id.session, Fixtures.owner, Uploads.sourceKey(source), 1, None, false),
      Record.Origin(old, id.session, None, 1, 0), Record.Revision(id, UUID.randomUUID(), old, Some(request.digest), Value.SemanticJson(json), None, 1, lengths.size),
      Record.Message(old, 0, message.id, Value.SemanticJson(Wire.encode(Message.codecJson, message)))) ++ files.result()
    // A live source carries its search head: the importer's own projection of the archived revision.
    val projected = MongoTransferSearchHeadsRows.projection(id.session, 1, Fixtures.owner, request, None)
    val searchId = MongoTransferSearchHeadsRows.index(id.session, 1)
    val described = MongoTransferSearchHeadsRows.description(projected)
    val search = Vector[Record](
      Record.IndexExpectation(MongoTransferSearchHeadsRows.namespace, id.session, 0L, true, Some(Fixtures.owner), None, None, IndexPolicy.Install, Some(searchId), Some(described)),
      Record.IndexInstallation(searchId, 0L, None, None, projected.owners.toVector, projected.admissionOwner, InstallationState.Installed,
        projected.chunks.size, Digest.parse(MongoTransferSearchHeadsRows.progress(projected).digest), described, None, LexicalRule.id, None)) ++
      projected.chunks.zipWithIndex.map((c, slot) => MongoTransferSearchHeadsRows.piece(searchId, slot, c, Fixtures.owner))
    (rows ++ search) -> at
  }

  /** The control over a hand-built manifest of one origin, driven unit by unit as the runner drives it; the times are the
    * unit's own, with the host's load. Returns the longest link unit in milliseconds and the outcome. */
  private def crossing(mongo: TestDatabase, lengths: Vector[Long]): (Long, Either[Throwable, Verified]) = DiskByteFixture.bound { (dir, bound) => Using.resource(dir.openExclusive(bound)) { opened =>
    val disk = new Disk(dir, bound, opened)
    val (archive, physical) = joined(disk, lengths)
    val seed = MongoTransferProtocolTest.defaultSeed
    val header = seed.header.copy(placement = Placement.Files(bound))
    val rows = seed.records ++ archive
    var view = Option.empty[ExportView]
    val loan = new Held(disk, () => view.get)
    val bounds = Bounds.Production
    var longestPage = 0L
    var longestName = ""
    def timedPart[A](name: String)(work: IO[A]): IO[A] = IO(System.nanoTime()).flatMap { began =>
      work.flatTap(_ => IO { val took = (System.nanoTime() - began) / 1000000L; if (took > longestPage) { longestPage = took; longestName = name } })
    }
    def phase(name: String, started: Long): Unit = println(f"joined limit phase $name: ${(System.nanoTime() - started) / 1e6}%.0f ms, load $load")
    var longest = 0L
    val result = run(MongoTransfer.openFiles(mongo.endpoint, ServerSuite.Limits, deployment(seed), bounds, MongoTransfer.Seam.none, new FilesPlacement(bound, loan)).use { importer =>
      for {
        target <- importer.targetId
        frozen = Frozen(FreezeRequest(FreezeId(header.freeze), target, header.placement), header)
        _ <- IO { view = Some(sourceView(frozen, rows, bounds)) }
        manifest <- ExportView.scan(view.get, bounds)
        r = Reservation(frozen, manifest.root)
        started <- IO(System.nanoTime())
        admission <- IO { loan.held = true } *> importer.preflight(r, manifest, view.get).guarantee(IO { loan.held = false })
        _ <- IO(phase("preflight", started))
        _ <- importer.reserve(admission)
        copy <- {
          val began = System.nanoTime()
          def loop(progress: Progress): IO[Progress] = progress.phase match {
            case Phase.Copy(kind, after) => view.get.page(kind, after).map(ImportUnit.prepare(r, progress, _, bounds)).flatMap(importer.commit).flatMap(e => IO.defer(loop(e.next)))
            case _ => IO.pure(progress)
          }
          loop(Progress.Initial).flatTap(_ => IO(phase("copy", began)))
        }
        ready <- {
          def loop(progress: Progress): IO[Progress] = progress.phase match {
            case Phase.Ready => IO.pure(progress)
            case _ =>
              val began = System.nanoTime()
              (IO { loan.held = true } *> importer.fill(r, progress, bounds).guarantee(IO { loan.held = false })).flatMap { e =>
                val took = (System.nanoTime() - began) / 1000000L
                if (progress.phase.isInstanceOf[Phase.Link]) longest = math.max(longest, took)
                IO.defer(loop(e.next))
              }
          }
          loop(copy)
        }
        began <- IO(System.nanoTime())
        witness <- (IO { loan.held = true } *> importer.exporting(bounds) { shown => ReadbackWitness.scan(manifest, new ExportView {
          def witness: ExportWitness = shown.witness
          def requireUnchanged: IO[Unit] = shown.requireUnchanged
          def validateClosure: IO[Unit] = timedPart("closure")(shown.validateClosure)
          def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = shown.fileWindow(file, offset, length)
          def page(kind: Kind, after: Option[Cursor]): IO[Page] = timedPart(s"page $kind")(shown.page(kind, after))
        }, bounds) }).guarantee(IO { loan.held = false })
        _ <- IO(phase("readback", began))
        verified <- (IO { loan.held = true } *> importer.verifyAt(r, witness)).guarantee(IO { loan.held = false })
      } yield verified
    }.attempt)
    println(s"joined limit: longest link unit $longest ms; longest readback step $longestName $longestPage ms; load $load")
    (longest, result)
  } }

  private val LimitBytes = MongoTransfer.FilesPhysicalBytes
  private val ObjectBytes = MongoTransfer.FilesObjectBytes
  /** Four objects whose lengths, one more for each, add up to `total` (none above the object limit). */
  private def four(total: Long): Vector[Long] = Vector.fill(3)(ObjectBytes) :+ (total - 4L - 3L * ObjectBytes)

  database.test("the joined limit, measured: one origin of exactly the stated bytes is admitted, installed and read back; the times are reported, with the load") { mongo =>
    timed("joined limit") {
      val (longest, outcome) = crossing(mongo, four(LimitBytes))
      val limits = MongoLimits.production
      println(s"joined limit: origin of $LimitBytes bytes (4 files of one object each); longest link unit $longest ms (unit bound ${limits.unit.toMillis} ms, statement bound ${limits.statement.toMillis} ms)")
      assert(outcome.isRight, s"the origin at the limit was refused: $outcome")
    }
  }

  database.test("the joined limit: one byte more is refused whole, Limit, before any write; the target is pristine") { mongo =>
    timed("over the limit") {
      val (_, outcome) = crossing(mongo, four(LimitBytes + 1L))
      assertEquals(refusal(outcome), Some(Refusal.Limit -> Some(Kind.FileExtent)))
      assert(MongoInventory.read(mongo.endpoint, MongoLimits.production).pristine, "a refused admission wrote to the target")
    }
  }

  database.test("the object limit: one object one byte over what a readback page hashes is refused at preflight, whole, before reserve") { mongo =>
    timed("object over the limit") {
      val (_, outcome) = crossing(mongo, Vector(ObjectBytes + 1L))
      assertEquals(refusal(outcome), Some(Refusal.Limit -> Some(Kind.FileExtent)))
      assert(MongoInventory.read(mongo.endpoint, MongoLimits.production).pristine, "a refused admission wrote to the target")
    }
  }

  // ---- a completed Files import left with the bare collection of a killed first creation ------------------------------------

  private final class StartReader {
    def of(pin: RootBinding): MongoImportedStoreStart.Reader = (store, endpoint, deployment, bounds) => MongoTransfer.overFiles(store, endpoint, deployment, bounds, pin)
  }
  private def launching(w: World): StoreLaunch =
    MongoSelectedStore.launchImportedFilesAt(NativeStoreSettings.Mongo(w.mongo.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(w.dir.path)),
      w.dir.location, w.pin, w.bounds, new StartReader().of(w.pin))
  private def serving[A](w: World)(body: MongoSelectedStore => A): A = {
    val observed = run(launching(w).waited.use(identity))
    val resolution = EmbeddingResolution.declared(w.config, observed.saved)
    run(observed.resolve(resolution).serving(w.config, EmbeddingIdentity.declared(resolution, _ => ())).start
      .use(started => IO.blocking(body(started.value.asInstanceOf[MongoSelectedStore]))))
  }
  /** The collection as a client of the fixture's own lists it now: identity, options, the names of its indexes and its document count. */
  private def listed(mongo: TestDatabase, name: String): Option[(UUID, org.bson.BsonDocument, Vector[String], Long)] =
    Using.resource(com.mongodb.client.MongoClients.create(mongo.endpoint.uri)) { client =>
      val named = client.getDatabase(mongo.name)
      Option(named.listCollections(classOf[org.bson.BsonDocument]).filter(new org.bson.BsonDocument("name", new org.bson.BsonString(name))).first()).map { info =>
        val indexes = Vector.newBuilder[String]
        named.getCollection(name, classOf[org.bson.BsonDocument]).listIndexes(classOf[org.bson.BsonDocument]).forEach { index => indexes += index.getString("name").getValue; () }
        (info.getDocument("info").getBinary("uuid").asUuid(), info.getDocument("options"), indexes.result(), named.getCollection(name).countDocuments())
      }
    }
  private def driver[A](mongo: TestDatabase)(use: com.mongodb.client.MongoDatabase => A): A =
    Using.resource(com.mongodb.client.MongoClients.create(mongo.endpoint.uri))(client => use(client.getDatabase(mongo.name)))

  database.test("a completed Files import holding the bare collections of a killed first creation: the first serving finishes them; one document in the shell keeps the refusal") { mongo =>
    timed("interrupted creation") { inWorld(mongo) { w =>
      finished(w.attempt(None, new Hooks, cancel = false))
      assertEquals(w.stamps().size, 1)
      // Only the completion makes these two and each declares an index: independently listed as absent, then made alone.
      val made = Vector(UploadRows.messageIds, PurgedSources.queue)
      made.foreach(c => assertEquals(listed(mongo, c.name), None, c.name))
      val planted = made.map { c =>
        driver(mongo)(_.createCollection(c.name))
        val (uuid, options, indexes, rows) = listed(mongo, c.name).get
        assertEquals((options, indexes, rows), (new org.bson.BsonDocument(), Vector("_id_"), 0L))
        c.name -> uuid
      }.toMap
      val directory = ImportedFilesObservations.listing(w.dir.path)

      // One document in the shell is no interrupted creation: refused by its code, nothing delivered, nothing written.
      val kept = made.head.name
      driver(mongo)(_.getCollection(kept, classOf[org.bson.BsonDocument]).insertOne(new org.bson.BsonDocument("_id", new org.bson.BsonString("planted"))))
      assertEquals(listed(mongo, kept).get._4, 1L)
      val ran = ImportedFilesObservations.written(mongo)
      val damaged = ImportedFilesObservations.image(mongo)
      def statements(): Vector[Long] = Vector("find", "aggregate", "listCollections", "listIndexes").map(c => scala.util.Try(mongo.ran(c)).getOrElse(0L))
      val (sent, began) = (statements(), System.nanoTime())
      assertEquals(intercept[DomainError](serving(w)(_ => fail("a handle was delivered"))).code, "store-catalogue")
      println(f"  refused serving with two candidates, one filled: ${(System.nanoTime() - began) / 1e9}%.3f s, load $load; statements run (find, aggregate, listCollections, listIndexes): ${statements().zip(sent).map(_ - _).mkString(", ")}")
      assertEquals(ImportedFilesObservations.image(mongo), damaged)
      assertEquals(ImportedFilesObservations.written(mongo), ran)
      assertEquals(ImportedFilesObservations.listing(w.dir.path), directory)

      // Removing that plant alone: the serving is delivered and the declared indexes are on the very collections that were planted.
      driver(mongo)(_.getCollection(kept, classOf[org.bson.BsonDocument]).deleteOne(new org.bson.BsonDocument("_id", new org.bson.BsonString("planted"))))
      assertEquals(listed(mongo, kept).get._4, 0L)
      try serving(w)(_ => ()) catch { case failed: DomainError => fail(s"the serving of the interrupted creation was refused: ${failed.code}") }
      made.foreach { c =>
        val (uuid, _, indexes, rows) = listed(mongo, c.name).get
        assertEquals(uuid, planted(c.name), c.name)
        assertEquals(indexes.toSet, Set("_id_") ++ c.indexes.map(_.name), c.name)
        assertEquals(rows, 0L)
      }
      // Each now has its declared indexes by keys and uniqueness (the strict catalogue judges them) and the same collection is served again.
      val absentNames = MongoImportedStoreEvidence.catalogue(MongoInventory.read(mongo.endpoint, MongoLimits.production))
      assert(made.forall(c => !absentNames.contains(c.name)))
      serving(w)(_ => ())
      assertEquals(made.map(c => c.name -> listed(mongo, c.name).get._1).toMap, planted)
    } }
  }

  // ---- a completed Files import left with the bare retrieval_sources of a first serving killed between its two statements -----

  database.test("a completed Files import holding the bare retrieval_sources of a killed first serving: the first serving finishes it on its own identity, a document keeps the refusal, and it is served again") { mongo =>
    timed("interrupted retrieval sources") { inWorld(mongo) { w =>
      finished(w.attempt(None, new Hooks, cancel = false))
      assertEquals(w.stamps().size, 1)
      // The first serving makes it and no transfer family does: listed as absent, then made alone as a creation killed after its first statement leaves it.
      val name = ponygirls.retrieval.mongodb.MongoRetrieval.Sources
      val declared = ponygirls.retrieval.mongodb.MongoRetrieval.Collections.toMap.apply(name)
      assertEquals(listed(mongo, name), None)
      driver(mongo)(_.createCollection(name))
      val (planted, options, indexes, rows) = listed(mongo, name).get
      assertEquals((options, indexes, rows), (new org.bson.BsonDocument(), Vector("_id_"), 0L))
      val directory = ImportedFilesObservations.listing(w.dir.path)

      // One document, then one of the two declared indexes: refused by its code, nothing delivered, nothing written; each plant removed alone restores the shell.
      def refused(): Unit = {
        val ran = ImportedFilesObservations.written(mongo)
        val damaged = ImportedFilesObservations.image(mongo)
        assertEquals(intercept[DomainError](serving(w)(_ => fail("a handle was delivered"))).code, "store-catalogue")
        assertEquals(ImportedFilesObservations.image(mongo), damaged)
        assertEquals(ImportedFilesObservations.written(mongo), ran)
        assertEquals(ImportedFilesObservations.listing(w.dir.path), directory)
      }
      val document = new org.bson.BsonDocument("_id", new org.bson.BsonString("planted"))
      driver(mongo)(_.getCollection(name, classOf[org.bson.BsonDocument]).insertOne(document))
      assertEquals(listed(mongo, name).get._4, 1L)
      refused()
      driver(mongo)(_.getCollection(name, classOf[org.bson.BsonDocument]).deleteOne(document))
      driver(mongo)(_.getCollection(name).createIndex(declared.head.keys, new com.mongodb.client.model.IndexOptions().name(declared.head.name)))
      assertEquals(listed(mongo, name).get._3, Vector("_id_", declared.head.name))
      refused()
      driver(mongo)(_.getCollection(name).dropIndex(declared.head.name))
      assertEquals(listed(mongo, name).map(found => (found._1, found._3, found._4)), Some((planted, Vector("_id_"), 0L)))

      try serving(w)(_ => ()) catch { case failed: DomainError => fail(s"the serving of the interrupted creation was refused: ${failed.code}") }
      val (uuid, _, held, count) = listed(mongo, name).get
      assertEquals((uuid, held.toSet, count), (planted, Set("_id_") ++ declared.map(_.name), 0L))
      assertEquals(MongoImportedStoreEvidence.catalogue(MongoInventory.read(mongo.endpoint, MongoLimits.production)), Vector.empty[String])
      // Served again: the same collection, no index or collection made, the same catalogue.
      val made = ImportedFilesObservations.written(mongo).slice(4, 8)
      serving(w)(_ => ())
      assertEquals(listed(mongo, name).map(_._1), Some(planted))
      assertEquals(ImportedFilesObservations.written(mongo).slice(4, 8), made)
    } }
  }
}
