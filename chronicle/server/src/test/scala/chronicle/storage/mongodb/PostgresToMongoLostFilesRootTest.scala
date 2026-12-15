package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.TransferCommandBindings.{Authority, FilesOpener, FilesPlacement, Native, NativeRequest, Release, RootLoan}
import chronicle.api.{IngestReceipt, IngestRequest}
import chronicle.storage.files.{DiskByteFixture, FileLayout, ObjectId, RootBinding}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.{PosixFileAttributes, PosixFilePermissions}
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, MongoInventory, MongoLimits, ServerSuite}
import ponygirls.runtime.StartFailure.unstage
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try, Using}

/** `cancel UUID --target-is-lost H` on a FILE-PLACED archive, against a real owned PostgreSQL and a real owned MongoDB, and
  * what the returning MongoDB can then do with the upload directory: nothing.
  *
  * The history is the real one. The real command, with a scoped Files release, carries a small archive whose bytes lie in a
  * real directory (the fixture entrance with a private directory) up to a cut that a hook of the importer makes (Reserved, or
  * Verified); the ordinary cancel finds the target unavailable (an opener that fails: the database is never dropped) and
  * prints the confirmation value; the flagged call declares the loss and must not open the target (its opener fails the
  * case); PostgreSQL is Active again and reads and writes its bytes through a fresh serving resource. Then, with PostgreSQL's
  * serving lease closed and the root free, so that a busy root cannot mask an authority answer, the reappearing database's
  * successor opener and the selected process are tried on the very same directory and pin; each is refused by its type or
  * code, delivers nothing, and neither the directory, nor PostgreSQL, nor the MongoDB database moves. PostgreSQL then serves
  * again. The control is the same opener on a directory that a completed transfer of the same shape handed over.
  *
  * Nothing is planted: every reservation is the command's. The directory is compared through a recursive listing of this
  * file's own that follows no link (names, device and inode, lengths, digests, modes, link counts, the marker and the service
  * inode); both databases are read on newly acquired connections. */
final class PostgresToMongoLostFilesRootTest extends munit.FunSuite {
  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The three cases completed in 70.0 to 127.9 s over two runs (14 Dec, host load 23 to 53).
  override val munitTimeout: Duration = 390.seconds

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"lost files root PostgreSQL+MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private val dropped: IO[Unit] = IO.raiseError(TransferFailure(Refusal.Interrupted))
  private val Canary = "sk-canary-lost-files-root-91c3"

  private enum Cut { case Reserved, Verified }

  // ---- the directory, by this file's own no-follow listing -----------------------------------------------------------

  private final case class Entry(kind: String, key: String, length: Long, links: Int, mode: String, digest: Option[String], target: Option[String])
  private def listing(dir: Path): Map[String, Entry] = Using.resource(Files.walk(dir)) { walk =>
    walk.iterator().asScala.map { p =>
      val a = Files.readAttributes(p, classOf[PosixFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val kind = if (a.isSymbolicLink) "link" else if (a.isDirectory) "dir" else if (a.isRegularFile) "file" else "other"
      val digest = Option.when(a.isRegularFile)(java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p))))
      dir.relativize(p).toString -> Entry(kind, String.valueOf(a.fileKey()), if (a.isRegularFile) a.size() else 0L,
        Files.getAttribute(p, "unix:nlink", LinkOption.NOFOLLOW_LINKS).toString.toInt, PosixFilePermissions.toString(a.permissions()), digest,
        Option.when(a.isSymbolicLink)(Files.readSymbolicLink(p).toString))
    }.toMap
  }
  private def objectsOf(l: Map[String, Entry]): Vector[(String, Entry)] =
    l.toVector.filter((name, e) => e.kind == "file" && name.startsWith(FileLayout.Objects + "/") && name.split('/').last.matches("[0-9a-f]{32}")).sortBy(_._1)
  private def stampsOf(l: Map[String, Entry]): Vector[String] = l.keys.filter(_.startsWith(".handoff-v1-")).toVector.sorted

  // ---- the loan of a read-only observation: it must never be used --------------------------------------------------------

  private object NoLoan extends RootLoan {
    private def used[A]: IO[A] = IO.raiseError(new AssertionError("the observation of the target used the directory's loan"))
    def borrowing[A](use: (PostgresTransferPreparation.RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = used
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = used
  }

  private final class Hooks {
    @volatile var afterReserve: IO[Unit] = IO.unit
    @volatile var afterVerify: IO[Unit] = IO.unit
  }
  private final class Tap(base: StoreImport, hooks: Hooks) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission).flatTap(_ => IO.defer(hooks.afterReserve))
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit)
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = base.fill(reservation, progress, bounds)
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] =
      base.verifyAt(reservation, witness).flatTap(_ => IO.defer(hooks.afterVerify))
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  private final case class Ran(code: Int, out: List[String], err: List[String]) {
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    def refusal: Option[String] = refusedLine.find(_.startsWith("code=")).map(_.drop("code=".length))
    def hint: Option[String] = err.iterator.flatMap(_.split(" ").iterator).find(_.startsWith("confirm-target-lost=")).map(_.stripPrefix("confirm-target-lost="))
    def text: String = (out ++ err).mkString("\n")
  }

  private type NativeImage = (Vector[(String, String, BsonDocument, Vector[BsonDocument], Boolean, Option[UUID])], Vector[BsonDocument], Map[String, Vector[BsonDocument]])
  private final case class Snap(directory: Map[String, Entry], pg: Vector[String], native: NativeImage)

  private enum Opening { case Real, Unavailable, Forbidden }

  private final class World(val mongo: MongoFixture, val cfg: Config, val db: Database, val dir: Path, val root: DiskByteFixture.Root) {
    val scratch: Path = Files.createDirectory(dir.resolve("transfer"), privateMode)
    val inputs: Pair.Inputs = Pair.inputs(cfg, db)
    val archive: UUID = run(new PostgresTransferFence(db, inputs.binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val pin: RootBinding = { val b = root.reserve(archive); root.adopt(b); b }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val hooks = new Hooks
    @volatile var opening: Opening = Opening.Real
    val real, unavailable, forbidden = new AtomicInteger(0)
    /** The target as the command itself parses it from this world's configuration, with the product's own wait. */
    private lazy val target: TransferCommandConfig.Target = spec("run").target

    private def pinJson: Json = Json.obj("version" -> Json.fromInt(pin.version), "archive" -> Json.fromString(pin.archive.toString),
      "nonce" -> Json.fromString(pin.nonce.toString), "device" -> Json.fromLong(pin.device), "inode" -> Json.fromLong(pin.inode))
    def json: Json = {
      val place = Json.obj("files" -> Json.obj("directory" -> Json.fromString(root.path.toString), "pin" -> pinJson))
      val transfer = Json.obj("sourceArchive" -> Json.fromString(archive.toString), "scratchDirectory" -> Json.fromString(scratch.toString),
        "sourcePlacement" -> place, "targetPlacement" -> place)
      val named = Json.obj("url" -> Json.fromString(mongo.db.endpoint.uri), "database" -> Json.fromString(mongo.db.endpoint.database))
      TransferCommandTestInputs.put(TransferCommandTestInputs.put(TransferCommandTestInputs.settings(cfg, archive, scratch), "transfer", transfer), "mongodb", named)
    }
    def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    /** The command's own authority over this deployment. */
    lazy val authority: Authority = run(TransferCommandBindings.source(spec("run"), TransferCommandBindings.select(spec("run"))).use(s => IO.pure(s.authority)))
    val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)

    /** One release for the whole history: what the opener does is the case's choice at each call. */
    val release: Release = Release(None, None, mongoFiles = Some(new FilesOpener {
      def open(t: TransferCommandConfig.Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] = opening match {
        case Opening.Real => MongoCommandEndpoint.filesOpener.open(t, request, files).map { native =>
          real.incrementAndGet()
          new Native(native.observed, new Tap(native.importer, hooks))
        }
        case Opening.Unavailable => Resource.eval(IO(unavailable.incrementAndGet()) *> IO.raiseError[Native](new RuntimeException(Canary)))
        case Opening.Forbidden => Resource.eval(IO(forbidden.incrementAndGet()) *> IO.raiseError[Native](new RuntimeException(Canary)))
      }
    }))

    def invoke(args: String*): Ran = {
      val path = dir.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val code = run(TransferCommand.executeWith(List("migrate-store", path.toString) ++ args, release, IO.pure(false),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, checkScratch, _ => root.location))
      Ran(code.code, out.toList, err.toList)
    }
    def command(mode: String): Ran = invoke(mode, id.value.toString)
    def declare(confirmation: String): Ran = invoke("cancel", id.value.toString, TransferCommandConfig.LostFlag, confirmation)

    // ---- PostgreSQL, read on newly acquired connections ----
    private def fresh[A](read: PostgresTransferFence => IO[A]): A =
      Using.resource(new Database(cfg, db.profiles))(d => run(read(new PostgresTransferFence(d, authority.bindings))))
    def sourceNow(): SourceStanding = fresh(_.standing)
    def rootNow(): (SourceStanding, Option[RootReceipt]) = fresh(_.rootStanding)
    def closed(): Option[LostTargetCancellation.Closed] = fresh(_.closedStanding(id))._2
    def pgRows(): Vector[String] = Using.resource(new Database(cfg, db.profiles)) { d =>
      d.transaction { c =>
        Sql.rows(c, "SELECT 'control ' || row_to_json(t)::text FROM ch_transfer_control t")(_.getString(1)) ++
          Sql.rows(c, "SELECT 'closed ' || freeze_id::text || ' ' || receipt::text FROM ch_transfer_cancellations ORDER BY 1")(_.getString(1))
      }.toVector
    }

    /** PostgreSQL's source as a serving process has it: the checked lease, the ordinary archive over it. */
    def serving[A](use: PostgresArchive => A): A = {
      val bindings = inputs.binding.copy(placement = Placement.Files(pin))
      run(PostgresFileWrites.openSource(root.location, pin, db, bindings).use(external => IO.blocking {
        Using.resource(new Database(cfg, db.profiles)) { sessions =>
          val gate = new PostgresFilePlacement.Gate(sessions)
          use(external.archive(db, cfg, RevisionLayoutPolicy.Epochs, RawStream.Policy.production, logstage.IzLogger(), gate))
        }
      }))
    }
    def ingest(archive: PostgresArchive, request: IngestRequest): (IngestReceipt, IngestRequest) = archive.ingest("a", request) -> request
    def readBack(archive: PostgresArchive, written: Vector[(IngestReceipt, IngestRequest)]): Unit = written.foreach { (receipt, request) =>
      assertEquals(archive.raw("a", receipt.sessionId, Some(receipt.revision)).files, request.files)
    }

    // ---- MongoDB, read on newly acquired connections ----
    def nativeImage(): NativeImage = {
      val inventory = MongoInventory.read(mongo.db.endpoint, MongoLimits.production)
      (inventory.objects.map(o => (o.name, o.kind, o.options, o.indexes, o.hasDocuments, o.uuid)).sortBy(_._1), inventory.headRows,
        inventory.objects.filter(_.kind == "collection").map(o => o.name -> mongo.db.rows(o.name)).toMap)
    }
    def targetNow(): TargetStanding = {
      val request = new NativeRequest(authority, archive, id, None, Bounds.Production)
      run(MongoCommandEndpoint.filesOpener.open(target, request, new FilesPlacement(pin, NoLoan)).use(n => IO.pure(n.observed.standing)))
    }
    def snapshot(): Snap = Snap(listing(root.path), pgRows(), nativeImage())
  }

  private val content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)
  private def later(n: Int): IngestRequest =
    UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(5) ++ UploadFixtures.pi(s"w$n", "s", "user", s"written after the declaration $n 🐎", 1))

  private def inWorld[A](mongo: MongoFixture)(use: World => A): A = Pair.postgres { cfg => Pair.started(cfg) { db => TransferCommandTestInputs.scratch { dir =>
    try DiskByteFixture.unbound { root => use(new World(mongo, cfg, db, dir, root)) }
    finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).foreach(Files.delete))
  }}}

  /** The entries of `before` are still in `after`, each as it was: a file by every attribute, a directory by name, device and inode. */
  private def preserved(before: Map[String, Entry], after: Map[String, Entry], what: String, relinked: Boolean = false): Unit = before.foreach { (name, e) =>
    val now = after.getOrElse(name, fail(s"$what: $name is gone"))
    // The hand-over's stamp is a hard link of the marker: its link count is the one thing that moves.
    if (e.kind == "file") assertEquals(if (relinked) now.copy(links = e.links) else now, e, s"$what: $name") else assertEquals((now.kind, now.key, now.mode), (e.kind, e.key, e.mode), s"$what: $name")
  }

  private def refusal(done: Try[?]): Option[Refusal] = done.failed.toOption.collect { case t: TransferFailure => t.code }

  /** The history of one reserved or verified target whose loss is declared, and the returning database's entrances. */
  private def proof(mongo: MongoFixture, cut: Cut, name: String): Unit = timed(name) { inWorld(mongo) { w =>
    val originals = w.serving { archive =>
      val written = Vector.fill(2)(UploadFixtures.source()).map(s => w.ingest(archive, UploadFixtures.request(s, 0, content)))
      w.readBack(archive, written)
      written
    }
    val first = w.snapshot()
    assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
    assertEquals(objectsOf(first.directory).size, 2)
    assertEquals(stampsOf(first.directory), Vector.empty[String])

    // 1. The real command, cut by a hook of the importer once the target stands Reserved or Verified.
    cut match {
      case Cut.Reserved => w.hooks.afterReserve = dropped
      case Cut.Verified => w.hooks.afterVerify = dropped
    }
    val interrupted = w.command("run")
    assertEquals((interrupted.code, interrupted.refusal), (1, None), interrupted.text)
    val frozen = w.sourceNow() match { case SourceStanding.Frozen(f) => f; case other => fail(s"expected Frozen, got $other") }
    (cut, w.targetNow()) match {
      case (Cut.Reserved, TargetStanding.Reserved(r, _)) => assertEquals(r.placement, Placement.Files(w.pin): Placement)
      case (Cut.Verified, TargetStanding.Verified(v)) => assertEquals(v.reservation.placement, Placement.Files(w.pin): Placement)
      case (_, other) => fail(s"the cut left $other")
    }
    val atCut = w.snapshot()
    assertEquals(atCut.directory, first.directory)
    assertEquals(w.rootNow()._2, None)
    println(s"  [$name] step 1 held: the command was cut at $cut; the source is Frozen, the directory is as it was, no stamp")

    // 2. The ordinary cancel cannot reach the target; it prints the confirmation value and moves nothing.
    w.opening = Opening.Unavailable
    val ordinary = w.command("cancel")
    assertEquals(ordinary.code, 1, ordinary.text)
    val h = ordinary.hint.getOrElse(fail(ordinary.text))
    assertEquals((w.unavailable.get, w.forbidden.get), (1, 0))
    assertEquals(w.sourceNow(), SourceStanding.Frozen(frozen): SourceStanding)
    val atOffer = w.snapshot()
    assertEquals((atOffer.directory, atOffer.native), (atCut.directory, atCut.native))
    assert(!ordinary.text.contains(Canary))
    println(s"  [$name] step 2 held: the ordinary cancel failed at the target, the value was offered; the directory and the MongoDB database are as they were")

    // 3. The loss is declared; the target is not opened. PostgreSQL is Active again and the directory is still the same.
    w.opening = Opening.Forbidden
    val realBefore = w.real.get
    val declared = w.declare(h)
    assertEquals((declared.code, declared.err), (0, Nil), declared.text)
    assertEquals((w.forbidden.get, w.unavailable.get, w.real.get), (0, 1, realBefore))
    assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
    assertEquals(w.rootNow(), (SourceStanding.Active(w.archive), None): (SourceStanding, Option[RootReceipt]))
    w.closed() match {
      case Some(LostTargetCancellation.Closed.Lost(d)) => assertEquals((d.frozen, d.prior, d.reclaim, d.placement), (frozen, None, None, Placement.Files(w.pin): Placement))
      case other => fail(s"not a lost receipt: $other")
    }
    val declaredAt = w.snapshot()
    assertEquals((declaredAt.directory, declaredAt.native), (first.directory, atCut.native))
    println(s"  [$name] step 3 held: declared without opening the target; PostgreSQL Active, the lost receipt keeps the Files placement, nothing of the directory or of MongoDB moved")

    // 4. PostgreSQL reads its original bytes and writes new ones through a fresh serving resource.
    val extra = w.serving { archive =>
      w.readBack(archive, originals)
      val one = w.ingest(archive, later(1))
      w.readBack(archive, Vector(one))
      one
    }
    val served = listing(w.root.path)
    preserved(first.directory, served, "after PostgreSQL served")
    assert(objectsOf(served).size > 2, "PostgreSQL's new bytes are not in the directory")
    assertEquals(stampsOf(served), Vector.empty[String])
    assertEquals(w.nativeImage(), atCut.native)
    println(s"  [$name] step 4 held: PostgreSQL read both originals and ingested and read one more; the originals are as they were")

    // 5. PostgreSQL's lease is closed and the root is free. The reappearing database's entrances, one after the other.
    val before = w.snapshot()
    assertEquals(before.directory, served)
    def unchanged(entrance: String): Unit = {
      assertEquals(w.snapshot(), before, entrance)
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding, entrance)
    }
    val delivered = new AtomicBoolean(false)
    val successor = Try(run(MongoSuccessorRoot.resource(w.mongo.db.endpoint, ServerSuite.Limits, w.root.location, w.pin)
      .use(_ => IO { delivered.set(true) })))
    assertEquals(refusal(successor), Some(Refusal.NotReady), successor.toString)
    assert(!delivered.get, "the successor's opener delivered the directory")
    unchanged("the successor opener")
    val loaned = new AtomicInteger(0)
    val selectedFile = MongoSelectedFixture.directory { selected =>
      val c = MongoSelectedFixture.config()
      val path = MongoSelectedFixture.file(selected.resolve("selected.json"), w.mongo, c, Some(w.root.path))
      Try(run(MongoSelectedFixture.serve(path).use(_ => IO { loaned.incrementAndGet(); () }))) match {
        case Failure(error) =>
          val (stage, _, cause) = unstage(error)
          cause match {
            case typed: DomainError => (stage, typed.code)
            case other => fail(s"expected a typed refusal of the selected start, got $other")
          }
        case Success(_) => fail("the selected process served the returning database")
      }
    }
    assertEquals(selectedFile, ("identity", "transfer-reserved"))
    assertEquals(loaned.get, 0)
    unchanged("the selected start")
    // A handle that never started: neither the ordinary start nor a writing unit is admitted.
    def codeOf(attempt: => Any): Option[String] = try { attempt; None } catch { case e: DomainError => Some(e.code) }
    def handle(): MongoStorage = new MongoStorage(w.mongo.db.store(ServerSuite.Limits), w.cfg, IndexProfileCatalog.current(w.cfg), Limits.production, UnitSeam.none)
    assertEquals(codeOf(handle().start(ArchiveDeclaration.of(w.cfg, IndexProfileCatalog.current(w.cfg)), _ => ())), Some("transfer-reserved"))
    assertEquals(codeOf(handle().writing(_.in("ordinary").put(Doc("_id" -> Doc.text("refused"))))), Some("transfer-reserved"))
    unchanged("a handle that never started")
    println(s"  [$name] step 5 held: the successor opener (NotReady), the selected start (identity, transfer-reserved) and a never-started handle were refused; nothing was delivered or changed")

    // 6. The root was free all the time: PostgreSQL serves again, reads everything it wrote and writes once more.
    w.serving { archive =>
      w.readBack(archive, originals :+ extra)
      w.readBack(archive, Vector(w.ingest(archive, later(2))))
    }
    preserved(first.directory, listing(w.root.path), "after PostgreSQL served again")
    assertEquals(w.nativeImage(), atCut.native)
    assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
    // The returning database still stands where the cut left it (observed last: the observation is the product's own open).
    assertEquals(w.targetNow() match { case TargetStanding.Reserved(_, _) => "Reserved"; case TargetStanding.Verified(_) => "Verified"; case other => other.toString },
      cut.toString)
    println(s"  [$name] step 6 held: PostgreSQL served again")
  }}

  /** The negative control: the same opener, on a directory that a completed transfer of the same shape handed over. */
  private def control(mongo: MongoFixture): Unit = timed("control") { inWorld(mongo) { w =>
    w.serving { archive => Vector.fill(2)(UploadFixtures.source()).foreach(s => w.ingest(archive, UploadFixtures.request(s, 0, content))) }
    val first = w.snapshot()
    // The command's authority is derived from an Active source: read it before the run retires the source.
    assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
    val done = w.command("run")
    assertEquals((done.code, done.refusal), (0, None), done.text)
    w.rootNow() match {
      case (SourceStanding.Retired(_), Some(RootReceipt.Handoff(_))) => ()
      case other => fail(s"expected a retired source with its hand-off, got $other")
    }
    val handed = listing(w.root.path)
    val added = handed.keySet -- first.directory.keySet
    assertEquals(added.size, 1)
    assert(added.head.startsWith(".handoff-v1-"), added.head)
    // The one addition is the hard link of the marker: the same device and inode.
    assertEquals(handed(added.head).key, first.directory(FileLayout.Marker).key)
    preserved(first.directory, handed, "after the hand-over", relinked = true)
    w.targetNow() match {
      case TargetStanding.Complete(c) => assertEquals(c.handoff.map(_.root), Some(w.pin))
      case other => fail(s"expected Complete, got $other")
    }
    val before = w.snapshot()
    val delivered = new AtomicBoolean(false)
    run(MongoSuccessorRoot.resource(w.mongo.db.endpoint, ServerSuite.Limits, w.root.location, w.pin).use(disk => IO.blocking {
      delivered.set(true)
      objectsOf(handed).foreach { (name, e) =>
        assertEquals(disk.read(ObjectId.fromHex(name.split('/').last), 0, e.length.toInt).toVector, Files.readAllBytes(w.root.path.resolve(name)).toVector)
      }
    }))
    assert(delivered.get, "the handed-over directory was not delivered")
    assertEquals(w.snapshot(), before)
    println("  [control] the successor opener delivered the handed-over directory and read its objects; nothing changed")
  }}

  test("a Reserved target declared lost: the returning MongoDB's successor opener and selected start are refused on the very same directory, which PostgreSQL then serves again") {
    MongoFixture(proof(_, Cut.Reserved, "reserved"))
  }

  test("a Verified target declared lost: the returning MongoDB is refused on the very same directory, which PostgreSQL then serves again") {
    MongoFixture(proof(_, Cut.Verified, "verified"))
  }

  test("control: the successor opener delivers the directory that a completed transfer of the same shape handed over") {
    MongoFixture(control(_))
  }
}
