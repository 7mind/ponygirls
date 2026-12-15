package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.TransferCommandBindings.{FilesOpener, FilesPlacement, Native, NativeRequest, Release}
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
import ponygirls.clickhouse.EngineConfig
import ponygirls.runtime.StartFailure.unstage
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try, Using}

/** `cancel UUID --target-is-lost H` on a FILE-PLACED archive, against a real owned PostgreSQL and a real owned ClickHouse,
  * and what the returning ClickHouse can then do with the upload directory: nothing.
  *
  * The history is the real one. The real command, with a scoped Files release, carries a small archive whose bytes lie in a
  * real directory (the fixture entrance with a private directory) until a hook of the importer cuts it after the third unit
  * (the target stands Reserved, with its root and its first receipt); the ordinary cancel finds the target unavailable (an
  * opener that fails: the database is never dropped) and prints the confirmation value; the flagged call declares the loss
  * and must not open the target (its opener fails the case); PostgreSQL is Active again and reads and writes its bytes
  * through a fresh serving resource. Then, with PostgreSQL's serving lease closed and the root free, so that a busy root
  * cannot mask an authority answer, the reappearing database's successor opener (which requires Complete) and the selected
  * process are tried on the very same directory and pin; each is refused by its type or code, delivers no placement and no
  * recovery handle, and neither the directory, nor PostgreSQL, nor the ClickHouse database moves. PostgreSQL then serves
  * again. The control is the same opener on a directory that a completed transfer of the same shape handed over.
  *
  * Nothing is planted: every reservation is the command's. The directory is compared through a recursive listing of this
  * file's own that follows no link (names, device and inode, lengths, digests, modes, link counts, the marker and the service
  * inode); both databases are read on newly acquired connections. NOT attempted here: a Verified target (the ClickHouse
  * successor opener refuses every standing but Complete by one comparison, and a run to Verified costs about a whole run). */
final class PostgresToClickHouseLostFilesRootTest extends munit.FunSuite {
  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The two cases completed in 164.6 s and 786.8 s (14 Dec, host load 15 to 22); the longer one is a whole
  // completed transfer of a file-placed archive (the negative control).
  override val munitTimeout: Duration = 2370.seconds

  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"lost files root PostgreSQL+ClickHouse case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private val Canary = "sk-canary-lost-files-root-4b7e"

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
  /** The entries of `before` are still in `after`, each as it was: a file by every attribute, a directory by name, device and inode. */
  private def preserved(before: Map[String, Entry], after: Map[String, Entry], what: String, relinked: Boolean = false): Unit = before.foreach { (name, e) =>
    val now = after.getOrElse(name, fail(s"$what: $name is gone"))
    // The hand-over's stamp is a hard link of the marker: its link count is the one thing that moves.
    if (e.kind == "file") assertEquals(if (relinked) now.copy(links = e.links) else now, e, s"$what: $name")
    else assertEquals((now.kind, now.key, now.mode), (e.kind, e.key, e.mode), s"$what: $name")
  }

  private final class Hooks {
    @volatile var afterCommit: (ImportUnit, JournalEntry) => Unit = (_, _) => ()
  }
  private final class Tap(base: StoreImport, hooks: Hooks) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = base.preflight(reservation, manifest, source)
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit).flatTap(entry => IO(hooks.afterCommit(unit, entry)))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = base.fill(reservation, progress, bounds)
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(reservation, witness)
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  private final case class Ran(code: Int, out: List[String], err: List[String]) {
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    def refusal: Option[String] = refusedLine.find(_.startsWith("code=")).map(_.drop("code=".length))
    def hint: Option[String] = err.iterator.flatMap(_.split(" ").iterator).find(_.startsWith("confirm-target-lost=")).map(_.stripPrefix("confirm-target-lost="))
    def text: String = (out ++ err).mkString("\n")
  }

  private type NativeImage = (Vector[(String, String)], Vector[(String, Long)], Vector[(Long, String, String, String, Long)])
  private final case class Snap(directory: Map[String, Entry], pg: Vector[String], native: NativeImage)

  private enum Opening { case Real, Unavailable, Forbidden }

  private final class World(val cfg: Config, val db: Database, val f: ClickHouseFixture, val dir: Path, val root: DiskByteFixture.Root) {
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

    private def pinJson: Json = Json.obj("version" -> Json.fromInt(pin.version), "archive" -> Json.fromString(pin.archive.toString),
      "nonce" -> Json.fromString(pin.nonce.toString), "device" -> Json.fromLong(pin.device), "inode" -> Json.fromLong(pin.inode))
    def json: Json = {
      val place = Json.obj("files" -> Json.obj("directory" -> Json.fromString(root.path.toString), "pin" -> pinJson))
      val transfer = Json.obj("sourceArchive" -> Json.fromString(archive.toString), "scratchDirectory" -> Json.fromString(scratch.toString),
        "sourcePlacement" -> place, "targetPlacement" -> place)
      val endpoint = f.db.endpoint
      val target = Json.obj("url" -> Json.fromString(endpoint.uri.toString), "database" -> Json.fromString(endpoint.database),
        "user" -> Json.fromString(endpoint.user))
      val named = endpoint.passwordFile.fold(target)(p => target.mapObject(_.add("passwordFile", Json.fromString(p.toString))))
      val base = TransferCommandTestInputs.without(TransferCommandTestInputs.settings(cfg, archive, scratch), "mongodb")
      TransferCommandTestInputs.put(TransferCommandTestInputs.put(base, "transfer", transfer), "clickhouse", named)
    }
    def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    /** The command's own authority over this deployment: what it freezes with, and what the target's run is bound to. */
    lazy val authority: TransferCommandBindings.Authority =
      run(TransferCommandBindings.source(spec("run"), TransferCommandBindings.select(spec("run"))).use(s => IO.pure(s.authority)))
    val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(dir, p)

    /** One release for the whole history: what the opener does is the case's choice at each call. */
    val release: Release = Release(None, None, clickhouseFiles = Some(new FilesOpener {
      def open(t: TransferCommandConfig.Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] = opening match {
        case Opening.Real => ClickHouseCommandEndpoint.filesOpener.open(t, request, files).map { native =>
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
      val started = System.nanoTime()
      val code = run(TransferCommand.executeWith(List("migrate-store", path.toString) ++ args, release, IO.pure(false),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, checkScratch, _ => root.location))
      println(f"  command ${args.take(1).mkString} exit ${code.code} in ${(System.nanoTime() - started) / 1e9}%.1f s (load $load)")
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

    // ---- ClickHouse, read on newly acquired connections (the fixture's own statements, never the product's) ----
    def nativeImage(): NativeImage = {
      val tables = f.db.rows("SELECT name, create_table_query FROM system.tables WHERE database = currentDatabase() ORDER BY name")
        .map(row => row.text("name") -> row.text("create_table_query"))
      val counts = tables.map(_._1).map(name => name -> f.db.rows(s"SELECT count() AS n FROM `$name`").head.whole("n"))
      // Before the transfer reserves anything the database holds no table at all.
      val control = if (!tables.exists(_._1 == "control")) Vector.empty else f.db.rows("SELECT seq, kind, key, body, deleted FROM control ORDER BY seq, kind, key")
        .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.text("body"), row.whole("deleted")))
      (tables, counts, control)
    }
    def recoveryRows: Long = f.db.rows(s"SELECT count() AS n FROM control WHERE deleted = 0 AND kind IN ('${ChronicleKinds.FileObserved.name}', '${ChronicleKinds.FileOrphan.name}')")
      .head.whole("n")
    /** The target's standing, read by a fresh importer of the entrance that observes (it holds no loan). */
    def targetNow(): TargetStanding = {
      val b = authority.bindings
      run(ClickHouseTransfer.resource(EngineConfig.production(f.db.endpoint), authority.declaration, Placement.Files(pin), b.accountKeyIdentity,
        b.adoption, b.policy, Bounds.Production, authority.defaultIndexing.enabled).use(_.standing(Some(id))))
    }
    def successor(): Resource[IO, ClickHouseFilePlacement] = {
      val b = authority.bindings
      ClickHouseSuccessorRoot.resource(EngineConfig.production(f.db.endpoint), authority.declaration, b.accountKeyIdentity, b.adoption, b.policy,
        Bounds.Production, authority.defaultIndexing.enabled, root.location, pin)
    }
    def snapshot(): Snap = Snap(listing(root.path), pgRows(), nativeImage())
  }

  private val content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)
  private def later(n: Int): IngestRequest =
    UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(5) ++ UploadFixtures.pi(s"w$n", "s", "user", s"written after the declaration $n 🐎", 1))

  private def inWorld[A](use: World => A): A = Pair.postgres { cfg => Pair.started(cfg) { db => ClickHouseFixture { f => TransferCommandTestInputs.scratch { dir =>
    try DiskByteFixture.unbound { root => use(new World(cfg, db, f, dir, root)) }
    finally Using.resource(Files.walk(dir))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.filter(_ != dir).foreach(Files.delete))
  }}}}

  private def refusal(done: Try[?]): Option[Refusal] = done.failed.toOption.collect { case t: TransferFailure => t.code }

  test("a Reserved target declared lost: the returning ClickHouse's successor opener and selected start are refused on the very same directory, which PostgreSQL then serves again") {
    timed("reserved") { inWorld { w =>
      val originals = w.serving { archive =>
        val written = Vector.fill(2)(UploadFixtures.source()).map(s => w.ingest(archive, UploadFixtures.request(s, 0, content)))
        w.readBack(archive, written)
        written
      }
      val first = w.snapshot()
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
      assertEquals(objectsOf(first.directory).size, 2)
      assertEquals(stampsOf(first.directory), Vector.empty[String])

      // 1. The real command, cut by a hook of the importer after the third unit: the target stands Reserved with its root.
      w.hooks.afterCommit = (unit, _) => if (unit.expected.sequence.value == 2L) throw TransferFailure(Refusal.Interrupted)
      val interrupted = w.command("run")
      assertEquals((interrupted.code, interrupted.refusal), (1, None), interrupted.text)
      val frozen = w.sourceNow() match { case SourceStanding.Frozen(f) => f; case other => fail(s"expected Frozen, got $other") }
      w.targetNow() match {
        case TargetStanding.Reserved(r, progress) => assertEquals((r.placement, progress.sequence.value), (Placement.Files(w.pin): Placement, 3L))
        case other => fail(s"the cut left $other")
      }
      val atCut = w.snapshot()
      assertEquals(atCut.directory, first.directory)
      assertEquals(w.rootNow()._2, None)
      assertEquals(w.recoveryRows, 0L)
      println("  step 1 held: the command was cut after the third unit; the source is Frozen, the directory is as it was, no stamp")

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
      println("  step 2 held: the ordinary cancel failed at the target, the value was offered; the directory and the ClickHouse database are as they were")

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
      println("  step 3 held: declared without opening the target; PostgreSQL Active, the lost receipt keeps the Files placement, nothing of the directory or of ClickHouse moved")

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
      println("  step 4 held: PostgreSQL read both originals and ingested and read one more; the originals are as they were")

      // 5. PostgreSQL's lease is closed and the root is free. The reappearing database's entrances, one after the other.
      val before = w.snapshot()
      assertEquals(before.directory, served)
      def unchanged(entrance: String): Unit = {
        assertEquals(w.snapshot(), before, entrance)
        assertEquals(w.recoveryRows, 0L, entrance)
        assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding, entrance)
      }
      val delivered = new AtomicBoolean(false)
      val successor = Try(run(w.successor().use(_ => IO { delivered.set(true) })))
      assertEquals(refusal(successor), Some(Refusal.RootAuthority), successor.toString)
      assert(!delivered.get, "the successor's opener delivered a placement")
      unchanged("the successor opener")
      val served2 = new AtomicInteger(0)
      val selected = ClickHouseSelectedFixture.file(ClickHouseSelectedFixture.settings(chronicle.Fixtures.config()), w.f.db.endpoint, Some(w.root.path)) { path =>
        Try(run(ClickHouseSelectedFixture.serve(path).use(_ => IO { served2.incrementAndGet(); () }))) match {
          case Failure(error) =>
            val (stage, _, cause) = unstage(error)
            cause match {
              case typed: TransferFailure => (stage, typed.code)
              case other => fail(s"expected a typed refusal of the selected start, got $other")
            }
          case Success(_) => fail("the selected process served the returning database")
        }
      }
      assertEquals(selected, ("identity", Refusal.NotReady))
      assertEquals(served2.get, 0)
      unchanged("the selected start")
      println("  step 5 held: the successor opener (RootAuthority) and the selected start (identity, NotReady) were refused; no placement, no recovery handle, nothing changed")

      // 6. The root was free all the time: PostgreSQL serves again, reads everything it wrote and writes once more.
      w.serving { archive =>
        w.readBack(archive, originals :+ extra)
        w.readBack(archive, Vector(w.ingest(archive, later(2))))
      }
      preserved(first.directory, listing(w.root.path), "after PostgreSQL served again")
      assertEquals(w.nativeImage(), atCut.native)
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
      // The returning database still stands where the cut left it (observed last: the observation is the product's own open).
      w.targetNow() match {
        case TargetStanding.Reserved(_, progress) => assertEquals(progress.sequence.value, 3L)
        case other => fail(s"the returning database stands $other")
      }
      println("  step 6 held: PostgreSQL served again")
    }}
  }

  test("control: the successor opener delivers the directory that a completed transfer of the same shape handed over") {
    timed("control") { inWorld { w =>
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
      assertEquals(w.recoveryRows, 0L)
      val before = w.snapshot()
      val delivered = new AtomicBoolean(false)
      run(w.successor().use(placement => IO.blocking {
        delivered.set(true)
        objectsOf(handed).foreach { (name, e) =>
          assertEquals(placement.bytes.read(ObjectId.fromHex(name.split('/').last), 0, e.length.toInt).toVector, Files.readAllBytes(w.root.path.resolve(name)).toVector)
        }
      }))
      assert(delivered.get, "the handed-over directory was not delivered")
      assertEquals(w.snapshot(), before)
      println("  [control] the successor opener delivered the handed-over directory and read its objects; nothing changed")
    }}
  }
}
