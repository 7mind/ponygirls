package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as _, *}
import chronicle.PostgresTransferPreparation.RootBorrow
import chronicle.plugins.{PostgresFilesStore, StoreModules}
import chronicle.storage.files.{ByteFailure, Candidate, DiskByteFixture, DiskImmutableBytes, FileLayout, ObjectId, RootBinding, Shard}
import chronicle.storage.files.{Cursor as DiskCursor}
import chronicle.storage.files.DiskImmutableBytes.Location
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import distage.{Module, ModuleDef}
import io.circe.Json
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.{BasicFileAttributes, PosixFilePermissions}
import java.util.UUID
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import ponygirls.storage.Store
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import PostgresTransferFenceFixture.{Fixture as FenceFixture, *}
import PostgresTransferRoot.RootInventory
import StoreMigration.Result
import TransferCommandBindings.{FilesOpener, FilesPlacement, Native, Release, executing, executingFiles, observedTarget}
import TransferCommandTestInputs.*

/** Something a graph builds only after the source opener's lease: its construction is the observation. */
private[transfer] final class FilesProbe(val archive: PostgresArchive) { FilesProbe.built.incrementAndGet() }
private[transfer] object FilesProbe { val built = new AtomicInteger(0) }
private[transfer] final class FilesServices(val archive: PostgresArchive, val worker: WorkerArchive, val uploads: UploadStore,
  val maintenance: StorageMaintenance, val lifecycle: ArchiveLifecycle) { FilesProbe.built.incrementAndGet() }

/** The installed-Files source module and the command's Files selection, on an owned PostgreSQL archive whose upload bytes
  * lie in a directory. The native importer is a test target built on the root fixture (`FilesTestImporter`): it
  * identifies itself as such and is no native acceptance; no opener is registered anywhere outside these cases. */
private[transfer] abstract class FilesCommandSuite extends munit.FunSuite {
  private[transfer] def run[A](io: IO[A]): A = io.unsafeRunSync()
  private[transfer] def uuid(): UUID = UUID.randomUUID()
  private[transfer] val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private[transfer] def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')

  /** The failure and everything it carries: distage keeps a provisioning failure as a suppressed exception. */
  private[transfer] def chain(error: Throwable): Vector[Throwable] = {
    val seen = new java.util.IdentityHashMap[Throwable, java.lang.Boolean]()
    def walk(e: Throwable): Vector[Throwable] =
      if (e == null || seen.put(e, java.lang.Boolean.TRUE) != null) Vector.empty
      else e +: (walk(e.getCause) ++ e.getSuppressed.toVector.flatMap(walk))
    walk(error)
  }
  private[transfer] def codeOf(result: Either[Throwable, ?]): Option[Refusal] =
    result.left.toOption.flatMap(chain(_).collectFirst { case t: TransferFailure => t.code })
  private[transfer] def busy(result: Either[Throwable, ?]): Boolean = result.left.exists(chain(_).exists(_.isInstanceOf[ByteFailure.Busy]))
  private[transfer] type JsonObjectUpdate = io.circe.JsonObject => io.circe.JsonObject
  private[transfer] def dead(work: => Any): Unit =
    try { work; fail("a revoked capability answered") } catch { case t: TransferFailure => assertEquals(t.code, Refusal.RootAuthority) }

  private[transfer] val first = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)
  private[transfer] val second = UploadFixtures.pi("a1", "u1", "assistant", "answer 🐎", 2)
  private[transfer] val third = UploadFixtures.pi("u2", "a1", "user", "continue é", 3)

  private[transfer] def pinJson(pin: RootBinding): Json = Json.obj("version" -> Json.fromInt(pin.version), "archive" -> Json.fromString(pin.archive.toString),
    "nonce" -> Json.fromString(pin.nonce.toString), "device" -> Json.fromLong(pin.device), "inode" -> Json.fromLong(pin.inode))
  private[transfer] def placementJson(directory: Path, pin: RootBinding): Json =
    Json.obj("files" -> Json.obj("directory" -> Json.fromString(directory.toString), "pin" -> pinJson(pin)))

  /** What a case wants the test target to do at a step of the run. */
  private[transfer] final class Hooks {
    @volatile var preflight: (Reservation, ExportView) => IO[Unit] = (_, _) => IO.unit
    @volatile var commit: ImportUnit => IO[JournalEntry] = _ => IO.raiseError(TransferFailure(Refusal.Interrupted))
    @volatile var afterComplete: IO[Unit] = IO.unit
  }

  private[transfer] final class World(val f: FenceFixture, val dir: Path, val root: DiskByteFixture.Root) {
    f.db.initialize()
    val archive: UUID = run(current(f.db).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"unexpected $other")
    }
    val pin: RootBinding = { val b = root.reserve(archive); root.adopt(b); b }
    val bindings: PostgresTransferFence.Bindings = stored.copy(placement = Placement.Files(pin))
    val fence: PostgresTransferFence = current(f.db, bindings)
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), privateMode)
    val t = new RootDiskFixture.Target(f)
    val targetId: TargetId = t.install(pin)
    val id: FreezeId = FreezeId(uuid())
    val hooks = new Hooks
    val problems = new java.util.concurrent.ConcurrentLinkedQueue[String]()
    val opens = new AtomicInteger(0)
    val negatives = new java.util.concurrent.ConcurrentHashMap[FreezeId, NegativeDecision]()
    @volatile var reserved = Option.empty[Reservation]
    @volatile var verified = false
    @volatile var incarnation: TargetId = targetId
    @volatile var loan = Option.empty[FilesPlacement]

    def config(source: Option[Json] = Some(placementJson(root.path, pin)), target: Option[Json] = Some(placementJson(root.path, pin)),
        archiveId: UUID = archive): Json = {
      val base = settings(f.config, archive, scratch)
      val transfer = Json.fromFields(List("sourceArchive" -> Json.fromString(archiveId.toString), "scratchDirectory" -> Json.fromString(scratch.toString)) ++
        source.map("sourcePlacement" -> _) ++ target.map("targetPlacement" -> _))
      put(put(base, "transfer", transfer), "mongodb", Json.obj("url" -> Json.fromString("mongodb://127.0.0.1:1/?replicaSet=fixture"),
        "database" -> Json.fromString(targetId.database)))
    }
    def spec(config: Json, mode: String, freeze: FreezeId = id): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(invocation("config.json", mode, freeze)), config)
    def checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)

    def standingOf(freeze: Option[FreezeId]): IO[TargetStanding] = IO.blocking {
      freeze.flatMap(i => Option(negatives.get(i))).map(n => TargetStanding.Disabled(n.disabled): TargetStanding).getOrElse {
        if (verified) t.observe
        else reserved.fold[TargetStanding] {
          val head = NativeHead(incarnation, 0, Vector(0.toByte))
          TargetStanding.Empty(RuntimeInventory(head, head, Vector(RuntimeObject.RequiredHead("fixture", 1))))
        }(r => TargetStanding.Reserved(r, Progress.Initial))
      }
    }

    /** The test target: it holds no archive data and no native store; what the runner asks of it that it can answer, it answers. */
    final class FilesTestImporter extends StoreImport {
      private def unexpected[A](what: String): IO[A] = IO.raiseError(new AssertionError(s"unexpected $what"))
      def standing(freeze: Option[FreezeId]): IO[TargetStanding] = standingOf(freeze)
      def preflight(r: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
        hooks.preflight(r, source) *> standingOf(None).flatMap {
          case TargetStanding.Empty(i) => IO.pure(Admission(r, i))
          case other => unexpected(s"preflight at $other")
        }
      def reserve(admission: Admission): IO[TargetStanding] =
        IO { reserved = Some(admission.reservation); TargetStanding.Reserved(admission.reservation, Progress.Initial): TargetStanding }
      def journal(r: Reservation): IO[Progress] = IO.pure(Progress.Initial)
      def committed(r: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = IO.pure(None)
      def commit(unit: ImportUnit): IO[JournalEntry] = IO.defer(hooks.commit(unit))
      def fill(r: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = unexpected("fill")
      def disable(c: Cancelling): IO[Disabled] = IO {
        val won = negatives.computeIfAbsent(c.frozen.request.id, _ => NegativeDecision(c, Disabled(c.frozen.request.id, c.frozen.request.successor, uuid())))
        demand(won.cancelling == c, Refusal.Disabled)
        won.disabled
      }
      def negativeDecision(freeze: FreezeId): IO[Option[NegativeDecision]] = IO(Option(negatives.get(freeze)))
      def verifyAt(r: Reservation, witness: ReadbackWitness): IO[Verified] = unexpected("readback verification")
      def complete(v: Verified, retirement: Retirement, handoff: Option[RootHandoff]): IO[Complete] = IO.blocking {
        t.complete(handoff.getOrElse(throw TransferFailure(Refusal.RootAuthority)))
      } *> IO.defer(hooks.afterComplete) *> standingOf(None).flatMap {
        case TargetStanding.Complete(c) => IO.pure(c)
        case other => unexpected(s"complete at $other")
      }
      def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = standingOf(None).flatMap {
        case TargetStanding.Verified(v) => work(new ExportView {
          val witness: ExportWitness = ExportWitness.Target(v.reservation, v.verifiedHead)
          def requireUnchanged: IO[Unit] = IO.unit
          def validateClosure: IO[Unit] = unexpected("closure")
          def page(kind: Kind, after: Option[Cursor]): IO[Page] = unexpected("page")
          def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = unexpected("window")
        })
        case other => unexpected(s"export at $other")
      }
    }
    val importer = new FilesTestImporter
    def rootTarget: PostgresTransferRoot.Target = new PostgresTransferRoot.Target {
      def standing(freeze: FreezeId): IO[TargetStanding] = standingOf(Some(freeze))
      def disable(c: Cancelling): IO[Disabled] = importer.disable(c)
    }
    def offline(at: Location = root.location): PostgresTransferRoot = run(PostgresTransferRoot.offline(at, pin, f.db, bindings, rootTarget))

    /** The scoped test opener: the only Files-capable opener in this suite. */
    val opener: FilesOpener = new FilesOpener {
      def open(target: TransferCommandConfig.Target, request: TransferCommandBindings.NativeRequest, files: FilesPlacement): Resource[IO, Native] =
        Resource.eval(for {
          _ <- IO { opens.incrementAndGet(); loan = Some(files) }
          standing <- standingOf(Some(request.freeze))
          seen <- IO(observedTarget(request, incarnation, Backend.MongoDB, incarnation.database, standing))
        } yield new Native(seen, importer))
    }
    def release: Release = Release(None, None, mongoFiles = Some(opener))

    def command(mode: String, json: Json = config(), locate: Path => Location = _ => root.location,
        decorate: StoreRetirement => StoreRetirement = identity, freeze: FreezeId = id): Either[Throwable, Result] =
      run(executingFiles(spec(json, mode, freeze), release, Bounds.Production, checkScratch, locate).use { x =>
        val migration = new StoreMigration(decorate(x.source), x.target, x.roots, x.archive, x.request, x.bounds, IO.pure(false), _ => IO.unit)
        if (mode == "cancel") migration.cancel else migration.run
      }.attempt)

    def sourceStanding: SourceStanding = run(fence.standing)
    def entries(path: Path): Map[Path, (AnyRef, Option[Vector[Byte]])] = Using.resource(Files.walk(path)) { walk =>
      walk.iterator().asScala.map { p =>
        val a = Files.readAttributes(p, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
        path.relativize(p) -> ((a.fileKey(), Option.when(a.isRegularFile)(Files.readAllBytes(p).toVector)))
      }.toMap
    }
    def rows: Vector[(String, Vector[String])] = f.db.transaction { c =>
      Sql.exec(c, "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
      Sql.rows(c, """SELECT n.nspname,r.relname FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace
        WHERE n.nspname IN (?,?) AND r.relkind='r' ORDER BY 1,2""", f.schema, f.outside)(r => (r.getString(1), r.getString(2))).toVector.map { (schema, table) =>
        val name = s"${quote(schema)}.${quote(table)}"
        name -> Sql.rows(c, s"SELECT to_jsonb(t)::text FROM ONLY $name t ORDER BY 1")(_.getString(1)).toVector
      }
    }

    /** Whole and part-wise content, written through the checked source lease as a serving process would. */
    def ingest(more: Boolean = true, at: Location = root.location, selected: RootBinding = pin,
        under: PostgresTransferFence.Bindings = bindings): Unit = run(PostgresFileWrites.openSource(at, selected, f.db, under).use(external => IO.blocking {
      Using.resource(new Database(f.config, f.db.profiles)) { sessions =>
        val gate = new PostgresFilePlacement.Gate(sessions)
        val archive = external.archive(f.db, f.config, RevisionLayoutPolicy.Epochs, RawStream.Policy.production, logstage.IzLogger(), gate)
        val uploads = external.uploads(f.db, f.config, UploadPolicy.production, gate)
        val identity = UploadFixtures.source()
        archive.ingest("a", UploadFixtures.request(identity, 0, first))
        if (more) {
          val upload = uploads.open("a", UploadFixtures.declaration(identity, 1, first ++ second ++ third, Some(first))).uploadId
          UploadFixtures.send(uploads, "a", upload, UploadFixtures.part(0, second))
          UploadFixtures.send(uploads, "a", upload, UploadFixtures.part(1, third))
          uploads.commit("a", upload)
        }
      }
    }))
    def objects: Map[ObjectId, Vector[Byte]] = f.db.transaction(c => Sql.rows(c, "SELECT encode(object_id,'hex') FROM ch_file_objects WHERE NOT erased")(_.getString(1)))
      .map(h => ObjectId.fromHex(h) -> Files.readAllBytes(DiskByteFixture.finalPath(root.path, ObjectId.fromHex(h))).toVector).toMap
    /** Another adopted directory of the same archive: a different physical root. */
    def foreign[A](use: (DiskByteFixture.Root, RootBinding) => A): A = DiskByteFixture.unbound { other =>
      val binding = other.reserve(archive)
      other.adopt(binding)
      use(other, binding)
    }
    /** Only a held exclusion satisfies this: a serving opener of the directory is answered ByteFailure.Busy. A root that
      * is not held answers RootAuthority (the standing is fenced), which is a failure of the probe. */
    def probeServing(what: String): IO[Unit] = IO.blocking {
      val result = run(PostgresTransferRoot.source(root.location, pin, f.db, bindings).use(_ => IO.unit).attempt)
      if (!result.left.exists(chain(_).exists(_.isInstanceOf[ByteFailure.Busy]))) problems.add(s"$what: the directory was not held: $result")
      ()
    }
    def verify(r: Reservation): Verified = { val v = t.verify(r); verified = true; v }
  }

  private[transfer] def world(body: World => Unit): Unit = owned { f => scratch { dir =>
    try DiskByteFixture.unbound(root => body(new World(f, dir, root)))
    finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).foreach(Files.delete))
  } }

  private[transfer] def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"Files command case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
}

final class PostgresFilesCommandBindingsTest extends FilesCommandSuite {
  // --- the command's grammar -----------------------------------------------------------------------------------------

  test("the two placement members are strict, each endpoint's own, complete, and given together or not at all") {
    timed("grammar") { world { w =>
      val ok = w.spec(w.config(), "run")
      ok.placements match {
        case TransferCommandConfig.Placements.Files(s, t) => assertEquals((s.pin, t.pin, s.directory), (w.pin, w.pin, w.root.path))
        case other => fail(s"parsed as $other")
      }
      assertEquals(w.spec(w.config(None, None), "run").placements, TransferCommandConfig.Placements.Store: TransferCommandConfig.Placements)
      def invalid(member: String, json: Json): Unit = assertEquals(intercept[TransferCommandConfig.Invalid](w.spec(json, "run")).member, member)
      def pinned(update: JsonObjectUpdate): Json = placementJson(w.root.path, w.pin).hcursor.downField("files").downField("pin").withFocus(_.mapObject(update)).top.get
      invalid("transfer.targetPlacement", w.config(target = None))
      invalid("transfer.sourcePlacement", w.config(source = None))
      invalid("transfer.sourcePlacement", w.config(source = Some(Json.obj("store" -> Json.obj()))))
      invalid("transfer.sourcePlacement.files.pin", w.config(source = Some(Json.obj("files" -> Json.obj("directory" -> Json.fromString(w.root.path.toString))))))
      invalid("transfer.sourcePlacement.files.pin.inode", w.config(source = Some(pinned(_.remove("inode")))))
      invalid("transfer.targetPlacement.files.pin.nonce", w.config(target = Some(pinned(_.add("nonce", Json.fromString(new UUID(0L, 0L).toString))))))
      invalid("transfer.targetPlacement.files.pin", w.config(target = Some(pinned(_.add("version", Json.fromInt(99))))))
      invalid("transfer.targetPlacement.files.pin.device", w.config(target = Some(pinned(_.add("device", Json.fromLong(-1L))))))
      invalid("transfer.sourcePlacement.files.pin", w.config(source = Some(pinned(_.add("sk-canary", Json.True)))))
      invalid("transfer.sourcePlacement.files.directory", w.config(source = Some(Json.obj("files" -> Json.obj("directory" -> Json.fromString("relative/root"),
        "pin" -> pinJson(w.pin))))))
      assertEquals(w.opens.get(), 0)
    } }
  }

  // --- selection, before anything is opened --------------------------------------------------------------------------

  test("contradictory or unreleased Files input freezes nothing, opens no store and changes neither database nor directory") {
    timed("selection") { world { w =>
      val before = (w.rows, w.entries(w.root.path), w.entries(w.scratch))
      def refused(code: Refusal, config: Json, release: Release = w.release): Unit = {
        val result = run(executingFiles(w.spec(config, "run"), release, Bounds.Production, w.checkScratch, _ => w.root.location).use(IO.pure).attempt)
        assertEquals(codeOf(result), Some(code), result.toString)
        assertEquals(w.opens.get(), 0)
        assertEquals((w.rows, w.entries(w.root.path), w.entries(w.scratch)), before)
        assertEquals(w.sourceStanding, SourceStanding.Active(w.archive): SourceStanding)
      }
      // The target is given the source's path but another nonce; then both ends pin another archive.
      refused(Refusal.Placement, w.config(target = Some(placementJson(w.root.path, w.pin.copy(nonce = uuid())))))
      val alien = placementJson(w.root.path, w.pin.copy(archive = uuid()))
      refused(Refusal.Placement, w.config(source = Some(alien), target = Some(alien)))
      refused(Refusal.Placement, w.config(archiveId = uuid()))
      // No opener for the backend (given explicitly: each store's shipped Files slot is its own pair cases'), and a
      // Store-only opener is not Files-capable. Neither freezes to find out.
      val storeOnly = Release(Some(new TransferCommandBindings.Opener {
        def open(target: TransferCommandConfig.Target, request: TransferCommandBindings.NativeRequest): Resource[IO, Native] = {
          w.opens.incrementAndGet(); Resource.eval(IO.raiseError(new AssertionError("a Store opener was given a Files request")))
        }
      }), None)
      refused(Refusal.NotReady, w.config(), Release(None, None, None, None))
      refused(Refusal.NotReady, w.config(), storeOnly)
      // A Files request that reaches the Store entrance refuses, typed, before anything is read, opened or frozen;
      // so does a Store request at the Files entrance.
      val atStore = run(executing(w.spec(w.config(), "run"), w.release, Bounds.Production, w.checkScratch).use(IO.pure).attempt)
      assertEquals(codeOf(atStore), Some(Refusal.Placement), atStore.toString)
      val atFiles = run(executingFiles(w.spec(w.config(None, None), "run"), w.release, Bounds.Production, w.checkScratch, _ => w.root.location).use(IO.pure).attempt)
      assertEquals(codeOf(atFiles), Some(Refusal.Placement), atFiles.toString)
      val viaSource = run(TransferCommandBindings.source(w.spec(w.config(), "run")).use(IO.pure).attempt)
      assertEquals(codeOf(viaSource), Some(Refusal.Placement), viaSource.toString)
      assertEquals(w.opens.get(), 0)
      assertEquals((w.rows, w.entries(w.root.path), w.entries(w.scratch)), before)
      assertEquals(w.loan, None)
    } }
  }

  test("a pin the archive's own facts contradict is refused before any store opens: a database-placed revision, or another binding") {
    timed("facts") {
      world { w =>
        Using.resource(new Database(w.f.config, w.f.db.profiles)) { db =>
          new PostgresArchive(db, w.f.config).ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, first))
        }
        val result = run(executingFiles(w.spec(w.config(), "run"), w.release, Bounds.Production, w.checkScratch, _ => w.root.location).use(IO.pure).attempt)
        assertEquals(codeOf(result), Some(Refusal.Placement), result.toString)
        assertEquals(w.opens.get(), 0)
        assertEquals(w.sourceStanding, SourceStanding.Active(w.archive): SourceStanding)
      }
      world { w =>
        w.foreign { (other, binding) => w.ingest(more = false, at = other.location, selected = binding, under = stored.copy(placement = Placement.Files(binding))) }
        val result = run(executingFiles(w.spec(w.config(), "run"), w.release, Bounds.Production, w.checkScratch, _ => w.root.location).use(IO.pure).attempt)
        assertEquals(codeOf(result), Some(Refusal.Placement), result.toString)
        assertEquals(w.opens.get(), 0)
      }
    }
  }

  test("a held directory that is not the pin, or a candidate that names another directory, is refused inside the exclusion and before the freeze") {
    timed("held directory") { world { w =>
      val before = (w.rows, w.entries(w.root.path), w.entries(w.scratch))
      w.foreign { (other, _) =>
        // The pins are right; the directory that is opened is another root of the same archive.
        val acquired = w.command("run", locate = _ => other.location)
        assertEquals(codeOf(acquired), Some(Refusal.RootAuthority), acquired.toString)
        // The directory is the pin's, but the target's candidate path names another directory.
        val aliased = w.command("run", w.config(target = Some(placementJson(other.path, w.pin))))
        assertEquals(codeOf(aliased), Some(Refusal.RootAuthority), aliased.toString)
      }
      assertEquals((w.rows, w.entries(w.root.path), w.entries(w.scratch)), before)
      assertEquals(w.sourceStanding, SourceStanding.Active(w.archive): SourceStanding)
    } }
  }

  // --- the source module -----------------------------------------------------------------------------------------------

  private def graph(w: World, selection: PostgresFilesStore.Selection): Module = {
    val config = w.f.config
    StoreModules.production.overriddenBy(new ModuleDef {
      make[Config].fromValue(config)
      make[EmbeddingIdentity].fromValue(ModelFixtures.declared(config, w.f.db))
      make[FilesProbe]
      make[FilesServices]
    }).overriddenBy(PostgresFilesStore(selection))
  }
  private def produce[A: distage.Tag](w: World, selection: PostgresFilesStore.Selection)(use: A => IO[Any]): Either[Throwable, Any] =
    run(PostgresTestGraph.produce[A](graph(w, selection)).use(use).attempt)
  private def selection(w: World, at: Option[DiskByteFixture.Root] = None, pin: Option[RootBinding] = None): PostgresFilesStore.Selection = {
    val chosen = pin.getOrElse(w.pin)
    new PostgresFilesStore.Selection(at.getOrElse(w.root).location, chosen, w.bindings.copy(placement = Placement.Files(chosen)))
  }

  test("a selected graph ingests and reads through the directory with every adapter enclosed by the lease; offline acquisition is busy until it ends") {
    timed("graph") { world { w =>
      val ask = FreezeRequest(w.id, w.targetId, Placement.Files(w.pin))
      val offline = w.offline().exclusively(ask)(_ => IO.unit)
      FilesProbe.built.set(0)
      val ended = produce[FilesServices](w, selection(w)) { s => IO.blocking {
        val identity = UploadFixtures.source()
        val receipt = s.archive.ingest("a", UploadFixtures.request(identity, 0, first))
        assertEquals(s.archive.raw("a", receipt.sessionId, Some(receipt.revision)).files.map(_.content).mkString, first.raw)
        val worker = s.worker.archive.ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, first))
        assertEquals(s.archive.raw("a", worker.sessionId, Some(worker.revision)).files.map(_.content).mkString, first.raw)
        val upload = s.uploads.open("a", UploadFixtures.declaration(identity, 1, first ++ second, Some(first))).uploadId
        UploadFixtures.send(s.uploads, "a", upload, UploadFixtures.part(0, second))
        s.uploads.commit("a", upload)
        val stored = w.objects
        assert(stored.size >= 3 && stored.values.forall(_.nonEmpty), "the writers put their bytes in the directory")
      } *> offline.attempt.map(result => assert(busy(result), result.toString)) }
      assertEquals(ended.left.toOption.map(_.toString), None, ended.toString)
      assert(FilesProbe.built.get() >= 1)
      run(offline)
    } }
  }

  test("a wrong, busy, stamped or fenced source delivers no adapter and no writer, and changes neither database nor directory") {
    timed("refusals") { world { w =>
      val ask = FreezeRequest(w.id, w.targetId, Placement.Files(w.pin))
      def refusedGraph(chosen: PostgresFilesStore.Selection, expected: Option[Refusal]): Unit = {
        val before = (w.rows, w.entries(w.root.path))
        FilesProbe.built.set(0)
        val result = produce[FilesProbe](w, chosen)(_ => IO.unit)
        assertEquals(FilesProbe.built.get(), 0, "an adapter was built before the lease")
        expected match {
          case Some(code) => assertEquals(codeOf(result), Some(code), result.toString)
          case None => assert(busy(result), result.toString)
        }
        assertEquals((w.rows, w.entries(w.root.path)), before)
        assert(!(0 to 255).exists(s => Files.exists(w.root.path.resolve(FileLayout.shardLock(Shard(s))), LinkOption.NOFOLLOW_LINKS)))
      }
      w.foreign((other, _) => refusedGraph(selection(w, at = Some(other)), Some(Refusal.RootAuthority)))
      refusedGraph(selection(w, pin = Some(w.pin.copy(nonce = uuid()))), Some(Refusal.RootAuthority))
      // Reverse order: the offline holder wins; every adapter, a command included, is refused busy while it holds.
      run(w.offline().exclusively(ask) { _ => IO.blocking {
        refusedGraph(selection(w), None)
        val file = w.spec(w.config(), "run").source
        val command = run(StoreModules.process(file, graph(w, selection(w)), Store.activation(file.storage)).use(process =>
          process.command.get(w.f.config, ModelFixtures.declared(w.f.config).resolution, _ => ()).use(_ => IO.unit)).attempt)
        assert(busy(command), command.toString)
      } })
      // A fenced source: neither Frozen nor Cancelling serves.
      val frozen = run(w.fence.freeze(ask))
      refusedGraph(selection(w), Some(Refusal.RootAuthority))
      val cancelling = run(w.fence.beginCancel(ask.id))
      refusedGraph(selection(w), Some(Refusal.RootAuthority))
      val disabled = run(w.importer.disable(cancelling))
      val reclaim = run(w.offline().exclusively(ask)(_.reclaim(cancelling, disabled)))
      run(w.fence.thaw(cancelling, disabled, Some(reclaim)))
      assertEquals(frozen.request, ask)
      // Retired, and then a directory the hand-off stamped: neither serves.
      val again = FreezeRequest(FreezeId(uuid()), w.targetId, Placement.Files(w.pin))
      val reservation = Reservation(run(w.fence.freeze(again)), digest("sealed"))
      val retired = run(w.fence.retire(reservation, w.verify(reservation)))
      refusedGraph(selection(w), Some(Refusal.RootAuthority))
      run(w.offline().exclusively(again)(_.handoff(retired)))
      refusedGraph(selection(w), Some(Refusal.RootAuthority))
    } }
  }
}

/** The cases that run the command over real data: each seals the archive at least once and some seal twice. Their limit
  * is three times the largest completed time, rounded up to the next 15 s (Q619): 3 x 36.5 s = 109.5 s -> 120 s.
  * Measured (run .local/tf2/run5, seconds at host load 36 to 46): loan 23.0, completed run 35.4, forward repair and
  * replay 36.5, cancellation replay 18.5; run .local/tf2/final (load 51 to 27): loan 20.0, moved at the final page 16.7,
  * completed run 28.7, forward repair and replay 28.9, cancellation replay 15.6. */
final class PostgresFilesCommandRunsTest extends FilesCommandSuite {
  override val munitTimeout = 120.seconds
  // --- the command's resource topology --------------------------------------------------------------------------------

  private def objectsOf(borrow: RootBorrow, inventory: RootInventory, expected: Map[ObjectId, Vector[Byte]]): Int = {
    var seen = 0
    inventory.shards().foreach { shard =>
      var after = Option.empty[DiskCursor]
      var more = true
      while (more) {
        val page = inventory.page(shard, after, 2)
        page.entries.foreach {
          case Candidate.Final(id) =>
            assertEquals(borrow.root.bytes.read(id, 0, expected(id).size).toVector, expected(id))
            seen += 1
          case other => fail(s"unexpected $other in a quiescent directory")
        }
        after = page.next
        more = after.nonEmpty
      }
    }
    seen
  }

  private def noted(problems: java.util.Queue[String], what: String)(work: => Unit): Unit =
    try work catch { case e: Throwable => problems.add(s"$what: $e") }
  test("seal, copy through another view, read and list: the loan is scoped to its callback and nobody else enters the directory meanwhile") {
    timed("loan") { world { w =>
      w.ingest()
      val expected = w.objects
      val problems = w.problems
      val held = new AtomicReference[Vector[(RootBorrow, RootInventory)]](Vector.empty)
      val extents = new AtomicInteger(0)
      val ask = FreezeRequest(w.id, w.targetId, Placement.Files(w.pin))
      // The offline root must be built with the bindings the command froze with, or it refuses before it reaches the directory.
      val frozenSpec = w.spec(w.config(), "run")
      val frozenWith = run(TransferCommandBindings.source(frozenSpec, TransferCommandBindings.select(frozenSpec)).use(s => IO.pure(s.authority.bindings)))
      w.hooks.preflight = (_, view) => view.page(Kind.FileExtent, None).attempt.flatMap {
        case Right(page) => IO(extents.addAndGet(page.records.size)).void
        case Left(e) => IO { problems.add(s"copy page after the seal: $e"); () }
      } *> w.probeServing("serving opener during the target's reads") *> IO.blocking {
        // A second offline holder, built with the command's own bindings so that only the held directory can refuse it.
        val other = run(PostgresTransferRoot.offline(w.root.location, w.pin, w.f.db, frozenWith, w.rootTarget).flatMap(_.exclusively(ask)(_ => IO.unit)).attempt)
        if (!other.left.exists(chain(_).exists(_.isInstanceOf[ByteFailure.Busy]))) problems.add(s"offline holder during the target's reads: $other")
        ()
      }
      w.hooks.commit = unit => {
        val files = w.loan.get
        (for {
          counted <- files.loan.borrowing { (borrow, inventory) => IO.blocking {
            held.updateAndGet(_ :+ ((borrow, inventory)))
            assertEquals(borrow.root.binding, w.pin)
            assertEquals(objectsOf(borrow, inventory, expected), expected.size)
          } *> borrow.requireUnchanged }.attempt
          _ <- IO(if (counted.isLeft) problems.add(s"scoped borrow: $counted"))
          _ <- IO(noted(problems, "revoked after the callback") {
            held.get.foreach { (borrow, inventory) =>
              dead(inventory.shards())
              dead(borrow.root.bytes.read(expected.head._1, 0, 1))
              dead(run(borrow.requireUnchanged))
            }
          })
          // The exact frozen source, read again through the same sealed exporter outside any view of the runner.
          kind = unit.expected.phase match { case Phase.Copy(k, _) => k; case _ => Kind.FileExtent }
          again <- files.loan.reading(Bounds.Production)(view => view.requireUnchanged *> view.page(kind, None)).attempt
          _ <- IO(again match {
            case Right(page) => if (page.records.size != unit.page.records.size) problems.add("the frozen source read again differs in size")
            case Left(e) => problems.add(s"reading the frozen source: $e")
          })
          out <- IO.raiseError[JournalEntry](TransferFailure(Refusal.Interrupted))
        } yield out)
      }
      val ran = w.command("run")
      assertEquals(codeOf(ran), Some(Refusal.Interrupted), ran.toString)
      assertEquals(problems.asScala.toList, Nil)
      assert(extents.get() > 0, "the preflight view copied file extents after the seal")
      // Outside the exclusion no loan answers; the directory is free again (the Frozen source refuses it, typed, not busy).
      dead(run(w.loan.get.loan.borrowing((_, _) => IO.unit)))
      dead(run(w.loan.get.loan.reading(Bounds.Production)(_ => IO.unit)))
      val free = run(PostgresTransferRoot.source(w.root.location, w.pin, w.f.db, w.bindings).use(_ => IO.unit).attempt)
      assertEquals(codeOf(free), Some(Refusal.RootAuthority), free.toString)
    } }
  }

  test("a change of the source at the final inventory page stops the borrow; nothing leaks and no step goes forward") {
    timed("moved at the final page") { world { w =>
      w.ingest()
      val expected = w.objects
      val held = new AtomicReference[Vector[(RootBorrow, RootInventory)]](Vector.empty)
      val outcome = new AtomicReference[Option[Either[Throwable, Any]]](None)
      w.hooks.commit = _ => {
        val files = w.loan.get
        files.loan.borrowing { (borrow, inventory) => IO.blocking {
          held.updateAndGet(_ :+ ((borrow, inventory)))
          objectsOf(borrow, inventory, expected)
          // The final inventory page has been read: the source changes under the borrow.
          val frozen = w.sourceStanding.asInstanceOf[SourceStanding.Frozen].witness
          val moved = Reservation(frozen, digest("moved"))
          run(w.fence.retire(moved, proof(moved)))
        } }.attempt.flatMap { failed =>
          IO(outcome.set(Some(failed))) *> IO.raiseError[JournalEntry](failed.left.toOption.getOrElse(TransferFailure(Refusal.Interrupted)))
        }
      }
      val ran = w.command("run")
      assertEquals(codeOf(ran), Some(Refusal.RootAuthority), ran.toString + outcome.get)
      assertEquals(codeOf(outcome.get.get), Some(Refusal.RootAuthority))
      held.get.foreach { (borrow, inventory) => dead(inventory.shards()); dead(run(borrow.requireUnchanged)) }
      // The source stands as that change left it; no forward step is open to this invocation.
      assert(w.sourceStanding.isInstanceOf[SourceStanding.Retired])
      val resumed = w.command("resume")
      assertEquals(codeOf(resumed), Some(Refusal.WrongRetirement), resumed.toString)
    } }
  }

  // --- the two terminal paths -----------------------------------------------------------------------------------------

  /** A run that stops at the first copy unit with the source Frozen and the test target Reserved: the seal and the
    * preflight went through the real exporter over the held directory. */
  private def reserved(w: World): Reservation = {
    val taken = new AtomicReference[Option[Reservation]](None)
    w.hooks.preflight = (r, _) => IO { taken.set(Some(r)) }
    val stopped = w.command("run")
    assertEquals(codeOf(stopped), Some(Refusal.Interrupted), stopped.toString)
    w.hooks.preflight = (_, _) => IO.unit
    assert(w.sourceStanding.isInstanceOf[SourceStanding.Frozen])
    taken.get.get
  }
  private def stamps(w: World): Set[String] = w.entries(w.root.path).keySet.map(_.toString).filter(_.startsWith(".handoff-"))

  test("a run seals, a Verified test target is retired through the re-seal, handed off and completed; the stamp is the decision's") {
    timed("completed run") { world { w =>
      w.ingest()
      val r = reserved(w)
      // The lease ended with the run: the directory refuses a source that stands Frozen, but is not busy.
      val after = run(PostgresTransferRoot.source(w.root.location, w.pin, w.f.db, w.bindings).use(_ => IO.unit).attempt)
      assertEquals(codeOf(after), Some(Refusal.RootAuthority), after.toString)
      val v = w.verify(r)
      // The same exclusion holds through the re-seal (a probe as the retirement starts) and after the retirement, before the
      // hand-off stamp (a probe as it returns), each answered busy by the directory and by nothing else. After the stamp
      // a serving opener is refused by the stamp itself (RootAuthority) whether or not the directory is held, so no probe
      // there could prove the hold, and none is claimed.
      val probing = (base: StoreRetirement) => new StoreRetirement {
        def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
        def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = base.terminalEvidence(id)
        def finishPreparation(decision: TransferTerminal): IO[Unit] = base.finishPreparation(decision)
        def standing: IO[SourceStanding] = base.standing
        def freeze(request: FreezeRequest): IO[Frozen] = base.freeze(request)
        def beginCancel(id: FreezeId): IO[Cancelling] = base.beginCancel(id)
        def thaw(c: Cancelling, d: Disabled, root: Option[RootReclaim]): IO[SourceStanding] = base.thaw(c, d, root)
        def retire(reservation: Reservation, verified: Verified): IO[Retirement] =
          w.probeServing("serving opener at the re-seal") *> base.retire(reservation, verified).flatTap(_ => w.probeServing("serving opener after the retirement"))
      }
      val done = w.command("resume", decorate = probing)
      assertEquals(w.problems.asScala.toList, Nil)
      val finished = done.getOrElse(fail(done.toString)) match {
        case Result.Finished(c) => c
        case other => fail(s"$other")
      }
      assertEquals(finished.verified, v)
      assertEquals(finished.handoff.map(h => h.root), Some(w.pin))
      assert(w.sourceStanding.isInstanceOf[SourceStanding.Retired])
      assertEquals(stamps(w).size, 1)
    } }
  }

  test("a cut after the Retired intent and before the forced link is repaired forward only; a lost Complete reply replays the same decision with no disk") {
    timed("forward repair and replay") { world { w =>
      w.ingest()
      val r = reserved(w)
      w.verify(r)
      val cut = w.command("resume", locate = _ => w.root.locationAt { case DiskByteFixture.TransferStep.BeforeLink => throw new RuntimeException("lost"); case _ => () })
      assert(cut.isLeft, cut.toString)
      val retired = w.sourceStanding match { case SourceStanding.Retired(x) => x; case other => fail(s"$other") }
      assertEquals(run(w.fence.rootStanding), (SourceStanding.Retired(retired), Some(RootReceipt.Handoff(RootAuthority.handoff(w.pin, retired)))): (SourceStanding, Option[RootReceipt]))
      assertEquals(stamps(w), Set.empty[String])
      // No way back: cancellation is refused, typed, and nothing changes.
      val rows = w.rows
      assertEquals(codeOf(w.command("cancel")), Some(Refusal.WrongRetirement))
      assertEquals(w.rows, rows)
      // Forward: the exact repair completes, but its reply is lost.
      w.hooks.afterComplete = IO.raiseError(TransferFailure(Refusal.Interrupted))
      assertEquals(codeOf(w.command("resume")), Some(Refusal.Interrupted))
      assertEquals(stamps(w).size, 1)
      val complete = w.t.observe match { case TargetStanding.Complete(c) => c; case other => fail(s"$other") }
      // The serving head moves on; the replay compares nothing live, opens no directory and mints nothing.
      w.t.write()
      w.hooks.afterComplete = IO.unit
      val before = (w.rows, w.entries(w.root.path))
      val lock = w.entries(w.scratch).collect { case (name, (key, _)) if name.toString == "lock" => key }
      assert(lock.nonEmpty, "the preparation's lock is part of the scratch")
      val replay = w.command("resume", locate = _ => DiskImmutableBytes.location(w.dir.resolve("no-such-root")))
      assertEquals(replay.toOption.collect { case Result.Finished(c) => c }, Some(complete), replay.toString)
      assertEquals((w.rows, w.entries(w.root.path)), before)
      assertEquals(w.entries(w.scratch).collect { case (name, (key, _)) if name.toString == "lock" => key }, lock)
    } }
  }

  test("a lost thaw reply, a later ordinary write and a replayed cancellation: the archived decision stands; a wrong witness certifies nothing") {
    timed("cancellation replay") { world { w =>
      w.ingest()
      reserved(w)
      val losing = (base: StoreRetirement) => new StoreRetirement {
        def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
        def terminalEvidence(id: FreezeId): IO[SourceTerminalEvidence] = base.terminalEvidence(id)
        def finishPreparation(decision: TransferTerminal): IO[Unit] = base.finishPreparation(decision)
        def standing: IO[SourceStanding] = base.standing
        def freeze(request: FreezeRequest): IO[Frozen] = base.freeze(request)
        def beginCancel(id: FreezeId): IO[Cancelling] = base.beginCancel(id)
        def thaw(c: Cancelling, d: Disabled, root: Option[RootReclaim]): IO[SourceStanding] = base.thaw(c, d, root) *> IO.raiseError(TransferFailure(Refusal.Interrupted))
        def retire(reservation: Reservation, verified: Verified): IO[Retirement] = base.retire(reservation, verified)
      }
      assertEquals(codeOf(w.command("cancel", decorate = losing)), Some(Refusal.Interrupted))
      assertEquals(w.sourceStanding, SourceStanding.Active(w.archive): SourceStanding)
      // The source serves again and writes; the archived decision does not depend on those bytes.
      w.ingest(more = false)
      val before = (w.rows, w.entries(w.root.path), w.entries(w.scratch))
      val won = w.negatives.get(w.id)
      // A different incarnation of the target, and a negative that is not the archived winner: neither certifies.
      w.incarnation = w.targetId.copy(instance = uuid())
      assertEquals(codeOf(w.command("cancel")), Some(Refusal.TargetChanged))
      w.incarnation = w.targetId
      w.negatives.put(w.id, NegativeDecision(won.cancelling, Disabled(w.id, w.targetId, uuid())))
      assertEquals(codeOf(w.command("cancel")), Some(Refusal.Disabled))
      assertEquals((w.rows, w.entries(w.root.path), w.entries(w.scratch)), before)
      w.negatives.put(w.id, won)
      val lock = w.entries(w.scratch).collect { case (name, (key, _)) if name.toString == "lock" => key }
      assert(lock.nonEmpty, "the preparation's lock is part of the scratch")
      val replay = w.command("cancel", locate = _ => DiskImmutableBytes.location(w.dir.resolve("no-such-root")))
      assert(replay.toOption.exists(_.isInstanceOf[Result.Cancelled]), replay.toString)
      assertEquals(w.entries(w.root.path), before._2)
      assertEquals(w.entries(w.scratch).collect { case (name, (key, _)) if name.toString == "lock" => key }, lock)
    } }
  }
}
