package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as Product, *}
import chronicle.Wire
import chronicle.storage.transfer.Manifest.IndexPolicy
import chronicle.api.{IngestRequest, Message, RawFile}
import chronicle.storage.files.{BoundedBlocks, CandidatePage, ImmutableBytes, Cursor as DiskCursor, DiskByteFixture, DiskImmutableBytes, ObjectId, ObservedImmutableBytes,
  OwnerIdentity, OwnerScope, RootBinding, Shard}
import chronicle.storage.files.ObservedImmutableBytes.Operation
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.{Fixtures as TransferFixtures}
import chronicle.storage.transfer.Manifest.*
import com.mongodb.client.MongoClients
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import org.bson.BsonString
import java.security.MessageDigest
import ponygirls.mongodb.{Doc, MongoInventory, MongoLimits, Query, ServerSuite}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import ponygirls.retrieval.lexical.LexicalRule
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import MongoExtentRows.Objects
import MongoTransferRegistryImportFixtures.basic

/** The control and authority join of the MongoDB importer for an archive whose upload bytes lie in a directory: the
  * default composition with its ONE placement-specific Archive family, entered only through the Files entrance of the
  * command endpoint, with a loan of the directory and of the frozen source that this suite implements over a real
  * directory and the in-memory source (the real lender of the PostgreSQL root is the pair suite's). Every run below is the
  * runner's own (`StoreMigration`); a plant is made in the store's own stored form or in the directory and read back
  * before the product is called. Nothing here erases, drains, copies or scans a directory through the control. */
final class MongoTransferFilesControlTest extends munit.FunSuite with MongoContentFixtures {
  import TransferCommandBindings.{Authority, FilesPlacement, Native, NativeRequest, RootLoan}

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"files control case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  private val twin = "0123456789abcdef".getBytes(UTF_8)
  /** An empty file and a file of two objects of equal content: what a permutation and a substitution cannot be told by. */
  private val usual: Option[Vector[Vector[Array[Byte]]]] = Some(Vector(Vector.empty, Vector(twin, twin)))
  /** No file at all: the selection is still compared. */
  private val bare: Option[Vector[Vector[Array[Byte]]]] = Some(Vector.empty)
  /** A Store-placed archive. */
  private val storePlaced: Option[Vector[Vector[Array[Byte]]]] = None

  /** The directory, as the family's own fixtures have it: a bound root, its objects, its real paged inventory. */
  private final class Disk(val dir: DiskByteFixture.Root, val root: RootBinding, val disk: DiskImmutableBytes) {
    val bytes: ObservedImmutableBytes = DiskByteFixture.observed(disk)
    val inventory: PostgresTransferRoot.RootInventory = new PostgresTransferRoot.RootInventory {
      def shards(): Vector[Shard] = if (!Files.exists(dir.path.resolve("objects"))) Vector.empty else Using.resource(Files.list(dir.path.resolve("objects"))) { list =>
        list.iterator().asScala.map(p => Shard(Integer.parseInt(p.getFileName.toString, 16))).toVector
      }
      def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = bytes.candidates(shard, after, limit)
    }
    private var mark = 0
    def put(data: Array[Byte]): ObjectId = {
      val token = MongoFilePlacement.fresh(OwnerIdentity(UUID.randomUUID(), OwnerScope.Writer, UUID.randomUUID()))
      bytes.withStaging(token)(bytes.put(token, BoundedBlocks(data.length.toLong, None, data.grouped(ImmutableBytes.MaxBlockBytes)))).id
    }
    /** From here on, an operation of the directory is counted. */
    def settle(): Unit = mark = bytes.operations.size
    def since: Vector[Operation] = bytes.operations.drop(mark)
    def writes: Vector[Operation] = since.filter {
      case _: Operation.Put | _: Operation.Erase | _: Operation.UnnamedErase => true
      case _ => false
    }
    def listings: Int = since.count { case _: Operation.List => true; case _ => false }
    def listing(): Vector[(String, Long, Long)] = Using.resource(Files.walk(dir.path.resolve("objects"))) { walk =>
      walk.iterator().asScala.filter(Files.isRegularFile(_)).map { p =>
        (dir.path.relativize(p).toString, Files.size(p), Files.getAttribute(p, "unix:ino").asInstanceOf[java.lang.Long].longValue)
      }.toVector.sorted
    }
  }

  /** The command's loan, as this suite makes it: it works only while the runner holds its exclusion, over the real
    * directory and the very source the runner reads. */
  private final class Loan(disk: Disk, source: StoreRetirement) extends RootLoan {
    @volatile var held = false
    val borrows = new AtomicInteger(0)
    val readings = new AtomicInteger(0)
    private def denied[A]: IO[A] = IO.raiseError(TransferFailure(Refusal.RootAuthority))
    def borrowing[A](use: (PostgresTransferPreparation.RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = IO.defer {
      if (!held) denied
      else {
        borrows.incrementAndGet()
        val live = new AtomicBoolean(true)
        val check = IO(if (!held || !live.get()) throw TransferFailure(Refusal.RootAuthority))
        val lent = PostgresTransferPreparation.RootBorrow(PostgresFrozenTransferArchiveFiles.RootBytes(disk.root, disk.bytes), check)
        (check *> use(lent, disk.inventory) <* check).guarantee(IO(live.set(false)))
      }
    }
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = IO.defer {
      if (!held) denied else { readings.incrementAndGet(); source.exporting(bounds)(use) }
    }
    /** The same exclusion the runner holds, for a case that walks the target on its own. */
    def holding[A](work: IO[A]): IO[A] = IO { held = true } *> work.guarantee(IO { held = false })
  }

  /** Where a case stops the runner or acts, after the real native call returned. */
  private final class Hooks {
    @volatile var afterReserve: IO[Unit] = IO.unit
    @volatile var afterCommit: JournalEntry => IO[Unit] = _ => IO.unit
    @volatile var afterFill: JournalEntry => IO[Unit] = _ => IO.unit
    @volatile var afterComplete: IO[Unit] = IO.unit
  }
  private val dropped: IO[Unit] = IO.raiseError(TransferFailure(Refusal.Interrupted))

  /** The very importer that the endpoint delivered, delegating every method; only the hooks are added. */
  private final class Tap(base: StoreImport, hooks: Hooks) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission).flatTap(_ => IO.defer(hooks.afterReserve))
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit).flatTap(entry => IO.defer(hooks.afterCommit(entry)))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] =
      base.fill(reservation, progress, bounds).flatTap(entry => IO.defer(hooks.afterFill(entry)))
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(reservation, witness)
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] =
      base.complete(verified, retirement, root).flatTap(_ => IO.defer(hooks.afterComplete))
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  /** The in-memory source, with the hand-off that M1 requires of a Files completion: the one DERIVED from the binding and the
    * retirement (the memory fixture's own is a random token). */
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

  /** The archive of the manifest, written by hand from what the directory holds: one legacy revision whose files are
    * the given objects, in the order given. */
  private def archive(disk: Disk, owner: String, files: Vector[Vector[Array[Byte]]]): (Vector[Record], Map[ObjectId, Bytes]) = {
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
    // A live source carries its search head: the importer's own projection of the archived revision, as the family's cases do.
    val projected = MongoTransferSearchHeadsRows.projection(id.session, 1, owner, request, None)
    val searchId = MongoTransferSearchHeadsRows.index(id.session, 1)
    val described = MongoTransferSearchHeadsRows.description(projected)
    rows ++= Vector(
      Record.IndexExpectation(MongoTransferSearchHeadsRows.namespace, id.session, 0L, true, Some(owner), None, None, IndexPolicy.Install, Some(searchId), Some(described)),
      Record.IndexInstallation(searchId, 0L, None, None, projected.owners.toVector, projected.admissionOwner, InstallationState.Installed,
        projected.chunks.size, Digest.parse(MongoTransferSearchHeadsRows.progress(projected).digest), described, None, LexicalRule.id, None)) ++
      projected.chunks.zipWithIndex.map((c, slot) => MongoTransferSearchHeadsRows.piece(searchId, slot, c, owner))
    rows.result() -> held.result()
  }

  /** The configured deployment and its key file, the directory bound to the archive, a seed of that archive under the
    * header the deployment produces (a Files header over the directory, or a Store one), and the in-memory source. */
  private final class Env(val fixture: MongoFixture, val disk: Disk, val trusted: Authority, val archiveId: UUID, val id: FreezeId, val pair: Fixtures.Pair,
      val placed: Boolean) {
    val db = fixture.db
    val bounds: Bounds = Bounds.Production
    val limits: MongoLimits = MongoLimits.production
    val target: TransferCommandConfig.Target = TransferCommandConfig.Target.Mongo(db.endpoint, 3.seconds)
    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(trusted, archiveId, id, frozen, bounds)
    def placement: Placement = if (placed) Placement.Files(disk.root) else Placement.Store
    def frozen: IO[Frozen] = source.standing.map {
      case SourceStanding.Frozen(f) => f
      case SourceStanding.Retired(r) => r.reservation.frozen
      case other => throw new AssertionError(s"unexpected source $other")
    }
    val source: StoreRetirement = new Derived(pair.source, disk.root)
    def roots(loan: Loan): StoreRootTransfer = new StoreRootTransfer {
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
    /** What a case does with the directory outside the runner: under the same exclusion, for the source it was frozen with. */
    def exclusive[B](frozen: Frozen, loan: Loan)(work: IO[B]): IO[B] = roots(loan).exclusively(frozen.request)(_ => work)
    /** One invocation of the runner over a freshly opened importer (empty caches, a loan of its own), through the Files
      * entrance of the endpoint, pinned to `pin`. The outcome is the runner's, or the entrance's own refusal. */
    def attempt(resumed: Option[Frozen], hooks: Hooks, pin: RootBinding, notice: StoreMigration.Notice => IO[Unit]): IO[(Loan, Either[Throwable, StoreMigration.Result])] = {
      val loan = new Loan(disk, source)
      val opened = MongoCommandEndpoint.filesOpener.open(target, request(resumed), new FilesPlacement(pin, loan)).use { native =>
        val asked = FreezeRequest(id, native.observed.identity, placement)
        val runner = new StoreMigration(source, new Tap(native.importer, hooks), Option.when(placed)(roots(loan)), archiveId, asked, bounds, IO.pure(false), notice)
        runner.run.attempt
      }
      opened.attempt.map(done => loan -> done.flatMap(inner => inner))
    }
    def attempt(resumed: Option[Frozen], hooks: Hooks): IO[(Loan, Either[Throwable, StoreMigration.Result])] = attempt(resumed, hooks, disk.root, _ => IO.unit)
    /** The importer a fresh open delivers, for the reads a case makes of it. */
    def native[A](resumed: Option[Frozen], pin: RootBinding, loan: Loan)(use: Native => IO[A]): IO[A] =
      MongoCommandEndpoint.filesOpener.open(target, request(resumed), new FilesPlacement(pin, loan)).use(use)
    /** The standing a fresh opening observes: it takes no loan. */
    def observed(resumed: Option[Frozen]): IO[TargetStanding] = {
      val loan = new Loan(disk, source)
      native(resumed, disk.root, loan)(n => IO.pure(n.observed.standing)).flatTap(_ => IO(assertEquals((loan.borrows.get, loan.readings.get), (0, 0))))
    }
    def inventory: MongoInventory.Database = MongoInventory.read(db.endpoint, limits)
    def head: Long = fixture.store().read(_.head)
    def rows(collection: Collection): Vector[org.bson.BsonDocument] = db.rows(collection.name).toVector
    def binding: Option[RootBinding] = fixture.store().read(r => MongoFilePlacement.binding(r))
    def objectRows: Vector[(ObjectId, Long)] = fixture.store().read { r =>
      Objects.in(r).all(Query.all).map(raw => MongoExtentRows.obj(disk.root, raw)).map(o => o.id -> o.start)
    }
    /** The runner's verification walk of the target at its Ready head, as the runner makes it, without verifying. */
    def walk(importer: StoreImport, manifest: SealedManifest): IO[ReadbackWitness] =
      importer.exporting(bounds)(ReadbackWitness.scan(manifest, _, bounds))
    def sealedSource: IO[SealedManifest] = source.exporting(bounds)(ExportView.scan(_, bounds))
    /** A walk of a freshly opened importer under the runner's exclusion, with nothing verified. */
    def walked(frozen: Frozen, loan: Loan): IO[Either[Throwable, ReadbackWitness]] =
      exclusive(frozen, loan)(sealedSource.flatMap(manifest => native(Some(frozen), disk.root, loan)(n => walk(n.importer, manifest)))).attempt
    def sourceIs(expected: SourceStanding): IO[Unit] = source.standing.map(seen => assertEquals(seen, expected))
  }

  private def world[A](spec: Option[Vector[Vector[Array[Byte]]]])(use: Env => IO[A]): A = MongoFixture { fixture =>
    val key = Files.createTempDirectory("chronicle-files-control-key-").resolve("key")
    try {
      Files.writeString(key, "A" * 43)
      Files.setPosixFilePermissions(key, PosixFilePermissions.fromString("rw-------"))
      val base = Product.config()
      val config = base.copy(users = base.users.take(1).map(_.copy(admin = true)), accounts = Some(AccountsConfig(true, Some(key.toString), SignupConfig(true, false, AccountsConfig.defaultMaxUsers),
        EnrollmentConfig(false, AccountsConfig.defaultEnrollmentTtlSeconds), None, Nil)))
      val adoption = AdoptedManifest(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding), None), ManifestSource.Declared, Instant.EPOCH)
      val trusted = TransferCommandBindings.authority(config, adoption)
      val archiveId = UUID.randomUUID()
      val id = FreezeId(UUID.randomUUID())
      DiskByteFixture.unbound { dir =>
        val root = dir.reserve(archiveId)
        dir.adopt(root)
        Using.resource(dir.openExclusive(root)) { opened =>
          val disk = new Disk(dir, root, opened)
          val placement = if (spec.nonEmpty) Placement.Files(root) else Placement.Store
          val header = trusted.bindings.header(PostgresLifecycle.searchFillSchema._2, archiveId, id, Instant.EPOCH).copy(placement = placement)
          val admitted = for { namespace <- Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace); user <- trusted.declaration.users if user.enabled }
            yield Record.AdmissionAccount(namespace, user.id): Record
          val seeded = basic(config)
          val (files, objects) = spec.fold((Vector.empty[Record], Map.empty[ObjectId, Bytes]))(archive(disk, trusted.declaration.users.head.id, _))
          val seed = seeded.copy(header = header, records = seeded.records ++ admitted ++ files, objects = objects)
          run(Fixtures.memory(seed, Fixtures.Options()).use { pair => use(new Env(fixture, disk, trusted, archiveId, id, pair, spec.nonEmpty)) })
        }
      }
    } finally { Files.deleteIfExists(key); Files.delete(key.getParent) }
  }

  private def refusal(done: Either[Throwable, ?]): Option[(Refusal, Option[Kind])] = done.left.toOption.collect { case t: TransferFailure => t.code -> t.kind }
  private def code(done: Either[Throwable, ?]): Option[Refusal] = refusal(done).map(_._1)
  private def finished(done: Either[Throwable, StoreMigration.Result]): Complete = done match {
    case Right(StoreMigration.Result.Finished(c)) => c
    case other => fail(s"expected Finished, got $other")
  }
  private def reserved(standing: TargetStanding): Progress = standing match {
    case TargetStanding.Reserved(_, progress) => progress
    case other => fail(s"expected Reserved, got $other")
  }
  private val atRetire: StoreMigration.Notice => IO[Unit] = {
    case StoreMigration.Notice.At(StoreMigration.Step.Retire) => dropped
    case _ => IO.unit
  }
  /** Stops the run when the last fill unit returned, after `act` (a plant, say) ran. */
  private def atReady(hooks: Hooks)(act: IO[Unit]): Unit = hooks.afterFill = entry =>
    if (entry.next.phase == Phase.Ready) act *> dropped else IO.unit

  /** Acts when the last fill unit returned, and lets the run go on: the readback of the SAME importer finds what the act did. */
  private def onReady(hooks: Hooks)(act: IO[Unit]): Unit = hooks.afterFill = entry => if (entry.next.phase == Phase.Ready) act else IO.unit

  test("a Files archive crosses the control with the endpoint's loan to Complete; nothing is written to the directory and the Complete needs no walk") {
    timed("run") { world(usual) { env =>
      env.disk.settle()
      val before = env.disk.listing()
      for {
        outcome <- env.attempt(None, new Hooks)
        c = finished(outcome._2)
        _ <- IO {
          assertEquals(env.disk.writes, Vector.empty)
          assertEquals(env.disk.listing(), before)
          assert(outcome._1.borrows.get > 1 && outcome._1.readings.get >= 1, s"the loan was used ${outcome._1.borrows.get} and ${outcome._1.readings.get} times")
          assertEquals(env.binding, Some(env.disk.root))
          assertEquals(env.objectRows.size, 2) // the two objects of the one file, installed once
          assertEquals(c.handoff.map(_.root), Some(env.disk.root))
        }
        _ <- env.sourceIs(SourceStanding.Retired(c.retirement))
        frozen <- env.frozen
        // A later opening reads the historical Complete: no loan, no directory, whatever the serving head did since.
        _ <- IO.blocking(env.fixture.store().write(_.in("after_completion").insert(Doc("_id" -> Doc.text("serving")))))
        _ <- IO(env.disk.settle())
        standing <- env.observed(Some(frozen))
        _ <- IO { assertEquals(standing, TargetStanding.Complete(c): TargetStanding); assertEquals(env.disk.since, Vector.empty) }
      } yield () }
    }
  }

  test("the selection is compared before any reservation, with files or none: another pin, a Store opener, a Store manifest") {
    timed("selection") {
      def other(root: RootBinding): RootBinding = RootBinding(root.version, root.archive, UUID.randomUUID(), root.device, root.inode)
      Vector(usual, bare).foreach { spec => world(spec) { env =>
        for {
          // The same path under a different pin: the header names the real root, the capability holds another.
          pinned <- env.attempt(None, new Hooks, other(env.disk.root), _ => IO.unit)
          _ <- IO { assertEquals(code(pinned._2), Some(Refusal.RootAuthority)); assert(env.inventory.pristine, "a refused selection touched the target") }
          frozen <- env.frozen
          // The Store opener is never given a Files request: the frozen header names a Files root.
          stored <- MongoCommandEndpoint.opener.open(env.target, env.request(Some(frozen))).use(_ => IO.unit).attempt
          _ <- IO(assertEquals(code(stored), Some(Refusal.Placement)))
          // The Files opener with another pin than the header's refuses before it observes the target.
          wrong <- env.native(Some(frozen), other(env.disk.root), new Loan(env.disk, env.source))(_ => IO.unit).attempt
          _ <- IO { assertEquals(code(wrong), Some(Refusal.RootAuthority)); assert(env.inventory.pristine, "a refused selection touched the target") }
          _ <- env.sourceIs(SourceStanding.Frozen(frozen))
        } yield () } }
      // A Store-placed manifest reaches the Files importer: refused by its placement at preflight, nothing reserved.
      world(storePlaced) { env =>
        env.attempt(None, new Hooks).map { done =>
          assertEquals(code(done._2), Some(Refusal.Placement))
          assert(env.inventory.pristine, "a refused selection touched the target")
        }
      }
    }
  }

  test("a process dropped after Reserve and again after the first binding write resumes with empty caches: no second binding, no second install") {
    timed("resume") { world(usual) { env =>
      val first = new Hooks
      first.afterReserve = dropped
      val second = new Hooks
      val units = new AtomicInteger(0)
      second.afterCommit = _ => if (units.incrementAndGet() == 1) dropped else IO.unit
      for {
        one <- env.attempt(None, first)
        _ <- IO(assertEquals(code(one._2), Some(Refusal.Interrupted)))
        frozen <- env.frozen
        _ <- IO(assertEquals(env.binding, None))
        initial <- env.observed(Some(frozen))
        _ <- IO(assertEquals(reserved(initial), Progress.Initial))
        two <- env.attempt(Some(frozen), second)
        _ <- IO(assertEquals(code(two._2), Some(Refusal.Interrupted)))
        written <- env.observed(Some(frozen))
        _ <- IO {
          assertEquals(env.binding, Some(env.disk.root))
          assertEquals(env.rows(MongoFilePlacement.bindingRows).size, 1)
          assertEquals(reserved(written).sequence.value, 1L)
        }
        three <- env.attempt(Some(frozen), new Hooks)
        _ <- IO {
          finished(three._2)
          assertEquals(env.rows(MongoFilePlacement.bindingRows).size, 1)
          assertEquals(env.objectRows.size, 2)
        }
      } yield () }
    }
  }

  test("an empty archive carries its binding, and a conflicting binding row is refused where the archive is next opened") {
    timed("empty") { world(bare) { env =>
      val first = new Hooks
      first.afterReserve = dropped
      val other = RootBinding(env.disk.root.version, env.disk.root.archive, UUID.randomUUID(), env.disk.root.device, env.disk.root.inode)
      for {
        one <- env.attempt(None, first)
        _ <- IO(assertEquals(code(one._2), Some(Refusal.Interrupted)))
        frozen <- env.frozen
        // The binding row of another root, planted in the store's own stored form and read back before the product runs.
        _ <- IO.blocking(env.fixture.store().write(w => MongoFilePlacement.bindingRows.in(w).insert(MongoFilePlacement.bindingRow(other))))
        _ <- IO(assertEquals(env.binding, Some(other)))
        two <- env.attempt(Some(frozen), new Hooks)
        _ <- IO { assertEquals(code(two._2), Some(Refusal.RootAuthority)); assertEquals(env.binding, Some(other)) }
        _ <- env.sourceIs(SourceStanding.Frozen(frozen))
      } yield () }
    }
  }

  test("an empty archive reaches Complete with its binding written by the first copy") {
    timed("empty run") { world(bare) { env =>
      env.attempt(None, new Hooks).map { done =>
        finished(done._2)
        assertEquals(env.binding, Some(env.disk.root))
        assertEquals(env.objectRows, Vector.empty)
        assert(done._1.borrows.get > 0)
      } }
    }
  }

  test("objects of equal content swapped after promotion pass every byte check and do not reach Verified; nothing is retired") {
    timed("swap") { world(usual) { env =>
      val hooks = new Hooks
      var planted = Vector.empty[(ObjectId, Long)]
      var expected = Vector.empty[(ObjectId, Long)]
      onReady(hooks)(IO.blocking {
        val store = env.fixture.store()
        val Vector((first, firstStart), (second, secondStart)) = env.objectRows.sortBy(_._2): @unchecked
        val (a, b) = store.read { r => (MongoExtentRows.obj(env.disk.root, Objects.in(r).get(first.hex).get), MongoExtentRows.obj(env.disk.root, Objects.in(r).get(second.hex).get)) }
        store.write { w =>
          Objects.in(w).delete(first.hex); Objects.in(w).delete(second.hex)
          Objects.in(w).insert(MongoExtentRows.obj(env.disk.root, a.copy(start = secondStart)))
          Objects.in(w).insert(MongoExtentRows.obj(env.disk.root, b.copy(start = firstStart)))
        }
        expected = Vector(second -> firstStart, first -> secondStart)
        planted = env.objectRows.sortBy(_._2)
      })
      env.disk.settle()
      for {
        one <- env.attempt(None, hooks)
        frozen <- env.frozen
        _ <- IO {
          assertEquals(planted, expected) // read back from the store before the product read it
          assertEquals(refusal(one._2), Some(Refusal.ManifestMismatch -> Some(Kind.FileExtent)))
          assertEquals(env.disk.writes, Vector.empty)
        }
        _ <- env.sourceIs(SourceStanding.Frozen(frozen))
      } yield () }
    }
  }

  test("an unowned final added to the directory after promotion is vetoed on the readback, never erased, and nothing is retired") {
    timed("stray") { world(usual) { env =>
      val hooks = new Hooks
      var stray = Option.empty[ObjectId]
      atReady(hooks)(IO.blocking { stray = Some(env.disk.put(Array.fill(5)(7))) })
      for {
        one <- env.attempt(None, hooks)
        _ <- IO { assertEquals(code(one._2), Some(Refusal.Interrupted)); assert(env.disk.listing().exists(_._1.endsWith(stray.get.hex))) } // read back in the directory
        frozen <- env.frozen
        _ <- IO(env.disk.settle())
        before = env.disk.listing()
        outcome <- env.walked(frozen, new Loan(env.disk, env.source))
        _ <- IO {
          assertEquals(refusal(outcome), Some(Refusal.UnnamedErasePending -> Some(Kind.FileExtent)))
          assertEquals(env.disk.listing(), before) // the surplus stays untouched
          assertEquals(env.disk.writes, Vector.empty)
        }
        _ <- env.sourceIs(SourceStanding.Frozen(frozen))
      } yield () }
    }
  }

  test("every verification walk lists the directory afresh: a directory-only change between two walks defeats the second") {
    timed("two walks") { world(usual) { env =>
      val hooks = new Hooks
      atReady(hooks)(IO.unit)
      for {
        one <- env.attempt(None, hooks)
        _ <- IO(assertEquals(code(one._2), Some(Refusal.Interrupted)))
        frozen <- env.frozen
        loan = new Loan(env.disk, env.source)
        // One importer, two walks at the unchanged head: the second lists the directory again and sees the change.
        out <- env.exclusive(frozen, loan)(env.sealedSource.flatMap { manifest => env.native(Some(frozen), env.disk.root, loan) { n =>
          for {
            _ <- IO(env.disk.settle())
            clean <- env.walk(n.importer, manifest).attempt
            listed = env.disk.listings
            head = env.head
            _ <- IO.blocking(env.disk.put(Array.fill(5)(7)))
            dirty <- env.walk(n.importer, manifest).attempt
          } yield (clean, listed, head, dirty)
        } })
        _ <- IO {
          assert(out._1.isRight, s"the first walk failed: ${out._1}")
          assert(out._2 > 0, "the first walk did not list the directory")
          assertEquals(env.head, out._3) // no write of the target between the walks
          assertEquals(refusal(out._4), Some(Refusal.UnnamedErasePending -> Some(Kind.FileExtent)))
        }
      } yield () }
    }
  }

  test("the cuts of the readback are the sealed source's, read again through the loan on a fresh importer: a target revision rewritten is refused at the extents") {
    timed("cuts") { world(usual) { env =>
      val hooks = new Hooks
      var before = ""
      var after = ""
      onReady(hooks)(IO.blocking {
        // The binding of the revision, rewritten in the stored form of the target.
        val revisions = env.rows(Revisions.collection)
        assertEquals(revisions.size, 1)
        val rewritten = revisions.head.clone()
        rewritten.put("binding", new BsonString(UUID.randomUUID().toString))
        env.fixture.store().write(w => Revisions.collection.in(w).put(rewritten))
        before = revisions.head.getString("binding").getValue
        after = env.rows(Revisions.collection).head.getString("binding").getValue
      })
      for {
        one <- env.attempt(None, hooks)
        frozen <- env.frozen
        _ <- IO {
          assertNotEquals(after, before) // read back
          // A cut that the target defines authorizes itself: the readback would end later, at the Revision kind, with a mismatch.
          assertEquals(refusal(one._2), Some(Refusal.TargetChanged -> Some(Kind.FileExtent)))
          assert(one._1.readings.get >= 1, "the cuts were not read from the source")
        }
        _ <- env.sourceIs(SourceStanding.Frozen(frozen))
      } yield () }
    }
  }

  test("a head moved after the readback makes its witness stale: Verified is not written and nothing is retired") {
    timed("stale witness") { world(usual) { env =>
      val hooks = new Hooks
      atReady(hooks)(IO.unit)
      for {
        one <- env.attempt(None, hooks)
        _ <- IO(assertEquals(code(one._2), Some(Refusal.Interrupted)))
        frozen <- env.frozen
        loan = new Loan(env.disk, env.source)
        // One importer: the readback at the head, a write that moves it, and the Verified decision of that readback.
        out <- env.exclusive(frozen, loan)(env.sealedSource.flatMap { manifest => env.native(Some(frozen), env.disk.root, loan) { n => for {
          witness <- env.walk(n.importer, manifest)
          _ <- IO.blocking(env.fixture.store().write(_.in("after_readback").put(Doc("_id" -> Doc.text("serving")))))
          stale <- n.importer.verifyAt(witness.reservation, witness).attempt
          standing <- n.importer.standing(Some(env.id))
        } yield (stale, standing) } })
        _ <- IO { assertEquals(code(out._1), Some(Refusal.TargetChanged)); reserved(out._2) }
        _ <- env.sourceIs(SourceStanding.Frozen(frozen))
      } yield () }
    }
  }

  test("a Verified standing reopens by the Files entrance only at the head it produced; at a moved head nothing is retired") {
    timed("verified") { world(usual) { env =>
      for {
        // Stopped at the retirement: a Verified standing, reopened after the importer's own read-only check of it.
        stopped <- env.attempt(None, new Hooks, env.disk.root, atRetire)
        _ <- IO(assertEquals(code(stopped._2), Some(Refusal.Interrupted)))
        frozen <- env.frozen
        standing <- env.observed(Some(frozen))
        _ <- IO(assert(standing.isInstanceOf[TargetStanding.Verified], s"expected Verified, got $standing"))
        // Its head moved: the opening refuses, and the source is not retired.
        _ <- IO.blocking(env.fixture.store().write(_.in("after_verified").put(Doc("_id" -> Doc.text("serving")))))
        moved <- env.attempt(Some(frozen), new Hooks)
        _ <- IO(assertEquals(code(moved._2), Some(Refusal.TargetChanged)))
        _ <- env.sourceIs(SourceStanding.Frozen(frozen))
      } yield () }
    }
  }

  test("a lost Complete reply is recovered after a later write: the historical decision, no loan, no read of the directory") {
    timed("lost complete") { world(usual) { env =>
      val lost = new Hooks
      lost.afterComplete = dropped
      for {
        one <- env.attempt(None, lost)
        _ <- IO(assertEquals(code(one._2), Some(Refusal.Interrupted)))
        frozen <- env.frozen
        _ <- IO.blocking(env.fixture.store().write(_.in("after_completion").put(Doc("_id" -> Doc.text("serving")))))
        _ <- IO(env.disk.settle())
        again <- env.attempt(Some(frozen), new Hooks)
        c = finished(again._2)
        _ <- IO {
          assertEquals((again._1.borrows.get, again._1.readings.get), (0, 0))
          assertEquals(env.disk.since, Vector.empty) // not a read, not a listing
        }
        _ <- env.sourceIs(SourceStanding.Retired(c.retirement))
      } yield () }
    }
  }

  test("a cancellation of a reserved Files target is decided by the target without the loan, replays on Disabled, and compares the winner") {
    timed("cancel") { world(usual) { env =>
      val first = new Hooks
      first.afterReserve = dropped
      for {
        one <- env.attempt(None, first)
        _ <- IO(assertEquals(code(one._2), Some(Refusal.Interrupted)))
        frozen <- env.frozen
        cancelling <- env.source.beginCancel(env.id)
        loan = new Loan(env.disk, env.source)
        out <- env.native(Some(frozen), env.disk.root, loan) { n => for {
          disabled <- n.importer.disable(cancelling)
          again <- n.importer.disable(cancelling)
          decision <- n.importer.negativeDecision(env.id)
          other <- n.importer.disable(cancelling.copy(transition = UUID.randomUUID())).attempt
          standing <- n.importer.standing(Some(env.id))
        } yield (disabled, again, decision, other, standing) }
        _ <- IO {
          assertEquals(out._2, out._1)
          assertEquals(out._3, Some(NegativeDecision(cancelling, out._1)))
          assertEquals(code(out._4), Some(Refusal.WrongReservation))
          assertEquals(out._5, TargetStanding.Disabled(out._1): TargetStanding)
          assertEquals((loan.borrows.get, loan.readings.get), (0, 0))
        }
        _ <- env.sourceIs(SourceStanding.Cancelling(cancelling))
      } yield () }
    }
  }

  test("a replaced database of the same name is not the reserved target: the Files entrance refuses before it opens anything") {
    timed("replaced") { world(usual) { env =>
      val first = new Hooks
      first.afterReserve = dropped
      for {
        one <- env.attempt(None, first)
        _ <- IO(assertEquals(code(one._2), Some(Refusal.Interrupted)))
        frozen <- env.frozen
        _ <- IO.blocking(Using.resource(MongoClients.create(env.db.endpoint.uri))(_.getDatabase(env.db.name).drop()))
        two <- env.attempt(Some(frozen), new Hooks)
        _ <- IO {
          assertEquals(code(two._2), Some(Refusal.TargetChanged))
          assertEquals(env.fixture.collections, Set.empty[String]) // no genesis was installed at the replacement
        }
      } yield () }
    }
  }

  test("an object beyond what one readback page hashes is refused at preflight, whole, before reserve and before any write") {
    timed("object over the limit") { MongoFixture { fixture =>
      DiskByteFixture.bound { (dir, root) => Using.resource(dir.openExclusive(root)) { opened =>
        val disk = new Disk(dir, root, opened)
        // ONE file of ONE object, one byte longer than the limit (and far below the origin's own limit), as the manifest names it.
        val length = MongoTransfer.FilesObjectBytes + 1L
        val data = Array.tabulate[Byte](length.toInt)(i => ((i * 31 + 1) & 0xff).toByte)
        val digest = Digest(MessageDigest.getInstance("SHA-256").digest(data).toVector)
        val source = UploadFixtures.source()
        val id = RevisionId(UUID.randomUUID(), 1)
        val old = ArchiveOrigin.Legacy(id)
        val message = Message("old", None, "user", "legacy body", None, 0)
        val file = FileId(old, 0)
        val reference = ValueRef(length, digest)
        val request = UploadFixtures.request(source, 0, UploadFixtures.Content(List("{}"), List(message))).copy(files = Nil)
        val json = Wire.encode(IngestRequest.codecJson, request).mapObject(_.remove("messages").remove("files"))
        val owner = TransferFixtures.owner
        val projected = MongoTransferSearchHeadsRows.projection(id.session, 1, owner, request, None)
        val searchId = MongoTransferSearchHeadsRows.index(id.session, 1)
        val described = MongoTransferSearchHeadsRows.description(projected)
        val seed = MongoTransferProtocolTest.defaultSeed
        val header = seed.header.copy(placement = Placement.Files(root))
        val rows = seed.records ++ Vector[Record](Record.Source(id.session, owner, Uploads.sourceKey(source), 1, None, false), Record.Origin(old, id.session, None, 1, 0),
          Record.Revision(id, UUID.randomUUID(), old, Some(request.digest), datum(json), None, 1, 1),
          Record.Message(old, 0, message.id, datum(Wire.encode(Message.codecJson, message))),
          Record.RevisionFile(id, 0, file, "file-0.txt", reference), Record.File(file, reference),
          Record.FileExtent(file, 0L, disk.put(data), 0L, length, digest, root),
          Record.IndexExpectation(MongoTransferSearchHeadsRows.namespace, id.session, 0L, true, Some(owner), None, None, IndexPolicy.Install, Some(searchId), Some(described)),
          Record.IndexInstallation(searchId, 0L, None, None, projected.owners.toVector, projected.admissionOwner, InstallationState.Installed,
            projected.chunks.size, Digest.parse(MongoTransferSearchHeadsRows.progress(projected).digest), described, None, LexicalRule.id, None)) ++
          projected.chunks.zipWithIndex.map((c, slot) => MongoTransferSearchHeadsRows.piece(searchId, slot, c, owner))
        val bounds = Bounds.Production
        val loan = new Loan(disk, null) // preflight lends the directory only; no source is read through it
        run(MongoTransfer.openFiles(fixture.db.endpoint, ServerSuite.Limits, MongoTransferProtocolTest.deployment(seed), bounds, MongoTransfer.Seam.none, new FilesPlacement(root, loan)).use { importer =>
          for {
            target <- importer.targetId
            frozen = Frozen(FreezeRequest(FreezeId(header.freeze), target, header.placement), header)
            view = new ExportView {
              private val byKind = rows.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
              val witness: ExportWitness = ExportWitness.Source(frozen)
              def requireUnchanged: IO[Unit] = IO.unit
              def validateClosure: IO[Unit] = IO.unit
              def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(new AssertionError("the transfer reads the directory, not a window"))
              def page(kind: Kind, after: Option[Cursor]): IO[Page] = IO {
                val all = byKind.getOrElse(kind, Vector.empty)
                val rest = after.fold(all) { cursor =>
                  cursor.check(kind, witness.snapshot)
                  all.dropWhile(row => keyOrder.lteq(key(row), cursor.position.asInstanceOf[CursorPosition.Keyset].last))
                }
                val page = rest.take(bounds.records)
                Page(page, Option.when(page.size < rest.size)(Cursor(kind, witness.snapshot, CursorPosition.Keyset(key(page.last)))))
              }
            }
            manifest <- ExportView.scan(view, bounds)
            r = Reservation(frozen, manifest.root)
            refused <- loan.holding(importer.preflight(r, manifest, view)).attempt
            standing <- importer.standing(Some(FreezeId(header.freeze)))
          } yield {
            assertEquals(refusal(refused), Some(Refusal.Limit -> Some(Kind.FileExtent)))
            assert(standing.isInstanceOf[TargetStanding.Empty], s"expected Empty, got $standing")
            assert(MongoInventory.read(fixture.db.endpoint, MongoLimits.production).pristine, "a refused admission wrote to the target")
          }
        })
      } }
    } }
  }
}
