package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.TransferCommandBindings.{Authority, FilesOpener, FilesPlacement, Native, NativeRequest, Release, RootLoan}
import chronicle.Wire
import chronicle.api.{IngestReceipt, Message, RawFile, SourceIdentity}
import chronicle.storage.files.{BoundedBlocks, CandidatePage, Cursor as DiskCursor, DiskByteFixture, ImmutableBytes, ObjectId, Prepared, RootBinding, Shard, WriterToken}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import org.bson.{BsonDateTime, BsonDocument, BsonValue}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

/** Part uploads of an archive whose upload bytes lie in a DIRECTORY, carried from a real owned PostgreSQL to a real owned MongoDB by the
  * REAL `migrate-store` command (`TransferCommand.executeWith`, a scoped release with only `mongoFiles`, the endpoint's own opener and the
  * command's own loan of the directory). The history of the source is written through the source's own serving door; damage is planted in
  * the source's stored form or as a real file of the directory; the imported archive is started through the dark entrance
  * `MongoSelectedStore.launchImportedFilesAt` over the fixture's own location of the directory (`DiskByteFixture.Root.location`) and the
  * reader of the production entrance, with the operator's own pin: the production entrance `launchImportedFiles` walks the directory's
  * ancestry from `/`, which the Nix build sandbox does not trust, and is the subject of the store lane. A refusal is told by its code. */
private[mongodb] object PostgresToMongoFilesUploads {
  import munit.Assertions.*

  def run[A](io: IO[A]): A = io.unsafeRunSync()
  def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"files uploads case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  def deleteTree(path: Path): Unit = if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
    Using.resource(Files.walk(path))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
  }
  def hex(bytes: Array[Byte]): String = java.util.HexFormat.of().formatHex(bytes)
  private val judged: AccountReading => Unit = _ => ()

  // ---- what the source's frozen manifest says, as the importer's preflight is handed it ----

  final class Seen {
    val terminals: ListBuffer[Record.TerminalUpload] = ListBuffer.empty
    val revisions: ListBuffer[Record.Revision] = ListBuffer.empty
    /** What the importer's preflight cost, when the case measures it: MongoDB statements, bytes and calls of the directory reads of the view. */
    @volatile var preflight: Option[(Long, Long, Long, Long)] = None
    /** What the importer read of the directory through the command's loan (bytes, reads), when the case measures. */
    val directoryBytes, directoryReads = new AtomicLong
  }

  private def everything(view: ExportView, kind: Kind): IO[Vector[Record]] = {
    def go(after: Option[Cursor], acc: Vector[Record]): IO[Vector[Record]] =
      view.page(kind, after).flatMap(page => page.next.fold(IO.pure(acc ++ page.records))(next => go(Some(next), acc ++ page.records)))
    go(None, Vector.empty)
  }

  /** The importer that the opener delivered, every call delegated; its preflight first reads the exported terminal and revision records
    * (and, when `statements` is given, counts what the preflight reads of the directory and how many statements the server ran). */
  final class Tap(base: StoreImport, seen: Seen, statements: Option[() => Long]) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] = for {
      revisions <- everything(source, Kind.Revision)
      uploads <- everything(source, Kind.TerminalUpload)
      _ <- IO { seen.revisions ++= revisions.collect { case r: Record.Revision => r }; seen.terminals ++= uploads.collect { case t: Record.TerminalUpload => t }; () }
      admitted <- statements.fold(base.preflight(reservation, manifest, source)) { count =>
        val (statementsBefore, bytesBefore, readsBefore, started) = (count(), seen.directoryBytes.get, seen.directoryReads.get, System.nanoTime())
        base.preflight(reservation, manifest, source).flatTap(_ => IO {
          seen.preflight = Some((count() - statementsBefore, seen.directoryBytes.get - bytesBefore, seen.directoryReads.get - readsBefore, System.nanoTime() - started)); ()
        })
      }
    } yield admitted
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission)
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = base.commit(unit)
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = base.fill(reservation, progress, bounds)
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] = base.verifyAt(reservation, witness)
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = base.complete(verified, retirement, root)
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = base.exporting(bounds)(work)
  }

  /** The loan of a read-only observation: it must never be used. */
  object NoLoan extends RootLoan {
    private def used[A]: IO[A] = IO.raiseError(new AssertionError("the observation of the target used the directory's loan"))
    def borrowing[A](use: (PostgresTransferPreparation.RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = used
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = used
  }

  /** The command's own loan, every call delegated: the bytes the borrowed root hands out are counted. */
  final class CountingLoan(base: RootLoan, seen: Seen) extends RootLoan {
    private def counted(bytes: ImmutableBytes): ImmutableBytes = new ImmutableBytes {
      def withStaging[A](token: WriterToken)(body: => A): A = bytes.withStaging(token)(body)
      def tryReclaim[A](shard: Shard)(body: => A): Option[A] = bytes.tryReclaim(shard)(body)
      def put(writerToken: WriterToken, boundedBlocks: BoundedBlocks): Prepared = bytes.put(writerToken, boundedBlocks)
      def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = {
        val got = bytes.read(id, offset, count)
        seen.directoryBytes.addAndGet(got.length.toLong); seen.directoryReads.incrementAndGet(); got
      }
      def erase(id: ObjectId): Unit = bytes.erase(id)
      def candidates(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = bytes.candidates(shard, after, limit)
    }
    def borrowing[A](use: (PostgresTransferPreparation.RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] =
      base.borrowing((borrow, inventory) => use(borrow.copy(root = borrow.root.copy(bytes = counted(borrow.root.bytes))), inventory))
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = base.reading(bounds)(use)
  }

  final case class Ran(code: Int, out: List[String], err: List[String], marks: List[(String, Long)], begun: Long, ended: Long) {
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def phase: Option[String] = token("phase")
    def text: String = (out ++ err).mkString("\n")
    def timings: String = {
      val spans = marks.zip(marks.drop(1).map(_._2) :+ ended).map { case ((phase, at), next) => phase.takeWhile(_ != '(') -> (next - at) / 1e9 }
      val totals = spans.groupMapReduce(_._1)(_._2)(_ + _)
      f"total ${(ended - begun) / 1e9}%.1f s: " + spans.map(_._1).distinct.map(phase => f"$phase ${totals(phase)}%.1f").mkString(", ")
    }
  }

  /** The directory by this file's own recursive no-follow listing: objects by name, length and digest; the rest by name and kind. */
  final case class Entry(name: String, kind: String, length: Long, digest: Option[String])
  def listing(root: Path): Vector[Entry] = Using.resource(Files.walk(root)) { walk =>
    walk.iterator().asScala.map { p =>
      val a = Files.readAttributes(p, classOf[java.nio.file.attribute.BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val name = root.relativize(p).toString
      val kind = if (a.isSymbolicLink) "link" else if (a.isDirectory) "dir" else if (a.isRegularFile) "file" else "other"
      val object32 = kind == "file" && name.startsWith("objects/") && name.split('/').last.matches("[0-9a-f]{32}")
      Entry(name, kind, if (a.isRegularFile) a.size() else 0L, Option.when(object32)(hex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))))
    }.toVector.sortBy(_.name)
  }
  def isObject(e: Entry): Boolean = e.digest.nonEmpty
  /** Every entry of `before` is in `after` as it was (a service file only by existence); what is new is returned. */
  def kept(before: Vector[Entry], after: Vector[Entry], what: String): Vector[Entry] = {
    val now = after.map(e => e.name -> e).toMap
    before.foreach { e =>
      val found = now.getOrElse(e.name, fail(s"$what: ${e.name} is gone"))
      if (isObject(e)) assertEquals(found, e, s"$what: ${e.name}") else assertEquals(found.kind, e.kind, s"$what: ${e.name}")
    }
    val old = before.map(_.name).toSet
    after.filterNot(e => old(e.name))
  }

  // ---- contents ----

  /** A content whose raw length is exactly `n` bytes and which carries no message: one blank line for 1, else one JSON record. */
  def pad(n: Int): UploadFixtures.Content = if (n == 1) UploadFixtures.Content(List(""), Nil) else UploadFixtures.Content(List("{\"p\":\"" + "y" * (n - 9) + "\"}"), Nil)
  val c1: UploadFixtures.Content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)
  def rawBytes(c: UploadFixtures.Content): Int = c.raw.getBytes(UTF_8).length
  /** A content whose raw length is a multiple of 64 bytes. */
  val aligned: UploadFixtures.Content =
    Iterator.from(0).map(k => UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "q" + "x" * k, 1)).find(rawBytes(_) % 64 == 0).get
  def records(c: UploadFixtures.Content): Int = c.lines.count(_.nonEmpty)
  /** One more message record after `base`, with no parent: it appends to any base. */
  def delta(id: String, base: UploadFixtures.Content): UploadFixtures.Content = {
    val index = records(base)
    UploadFixtures.Content(List(Json.obj("type" -> Json.fromString("message"), "id" -> Json.fromString(id), "timestamp" -> Json.fromString("2026-01-01T00:00:09Z"),
      "message" -> Json.obj("role" -> Json.fromString("user"), "content" -> Json.arr(Json.obj("type" -> Json.fromString("text"), "text" -> Json.fromString(s"appended $id λ"))))).noSpaces),
      List(Message(id, None, "user", s"appended $id λ", Some("2026-01-01T00:00:09Z"), index)))
  }
  /** What a revision of `c` answers: its one file, whole, and byte windows across the hash block (some begin inside a character). */
  def expected(c: UploadFixtures.Content): (List[RawFile], Vector[String]) = {
    val bytes = c.raw.getBytes(UTF_8)
    (List(RawFile("session.jsonl", Wire.hash(c.raw), c.raw)), windowsOf(bytes.length.toLong).map((from, until) => hex(bytes.slice(from.toInt, until.toInt))))
  }
  def windowsOf(n: Long): Vector[(Long, Long)] =
    Vector((0L, n), (0L, 1L), (n - 1, n), (62L, 66L), (63L, 65L), (60L, 70L), (n / 2 - 2, n / 2 + 7)).filter((from, until) => 0 <= from && from < until && until <= n)
  def read(raws: RawStore, id: UUID, revision: Int): (List[RawFile], Vector[String]) = {
    val files = raws.raw("a", id, Some(revision)).files
    val pin = raws.pin("a", judged, id, revision, 0)
    files -> windowsOf(pin.file.bytes).map((from, until) => hex(raws.window("a", judged, pin, from, until)))
  }

  /** What two stores that ran the same uploads must share: the source identity and the request ids of the declarations. */
  object Fixed {
    val identity: SourceIdentity = UploadFixtures.source()
    private val requests = Vector.fill(4)(UUID.randomUUID())
    def request(i: Int): UUID = requests(i)
    /** The fields of an upload document that a native disk-placed store does not hold as an import does (see the seed comparison). */
    val uploadDifferences: Set[String] = Set("lastPart", "sha", "terminalCut")
    val revisionDifferences: Set[String] = Set("epochIdentity")
  }

  /** One session of the source: its identity, id and the whole content of each revision. */
  final case class Session(name: String, identity: SourceIdentity, id: UUID, contents: Vector[UploadFixtures.Content])

  final class World(val mongo: MongoFixture, val cfg: Config, val db: Database, val work: Path, val root: DiskByteFixture.Root, measuring: Boolean) {
    val scratch: Path = Files.createDirectory(work.resolve("transfer"), privateMode)
    val inputs: Pair.Inputs = Pair.inputs(cfg, db)
    val archive: UUID = run(new PostgresTransferFence(db, inputs.binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val pin: RootBinding = { val b = root.reserve(archive); root.adopt(b); b }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val seen = new Seen

    private def pinJson(p: RootBinding): Json = Json.obj("version" -> Json.fromInt(p.version), "archive" -> Json.fromString(p.archive.toString),
      "nonce" -> Json.fromString(p.nonce.toString), "device" -> Json.fromLong(p.device), "inode" -> Json.fromLong(p.inode))
    def json: Json = {
      val place = Json.obj("files" -> Json.obj("directory" -> Json.fromString(root.path.toString), "pin" -> pinJson(pin)))
      val transfer = Json.obj("sourceArchive" -> Json.fromString(archive.toString), "scratchDirectory" -> Json.fromString(scratch.toString),
        "sourcePlacement" -> place, "targetPlacement" -> place)
      val named = Json.obj("url" -> Json.fromString(mongo.db.endpoint.uri), "database" -> Json.fromString(mongo.db.endpoint.database))
      TransferCommandTestInputs.put(TransferCommandTestInputs.put(TransferCommandTestInputs.settings(cfg, archive, scratch), "transfer", transfer), "mongodb", named)
    }
    def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    lazy val target: TransferCommandConfig.Target = spec("run").target
    /** The command's own authority over this deployment; derived from an Active source, so forced before a run retires it. */
    lazy val authority: Authority = run(TransferCommandBindings.source(spec("run"), TransferCommandBindings.select(spec("run"))).use(s => IO.pure(s.authority)))
    val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(work, p)

    private def statements(): Long = Using.resource(com.mongodb.client.MongoClients.create(mongo.db.server.uri)) { client =>
      val ops = client.getDatabase("admin").runCommand(new org.bson.Document("serverStatus", 1)).get("opcounters", classOf[org.bson.Document])
      Vector("insert", "query", "update", "delete", "getmore", "command").map(k => ops.get(k).asInstanceOf[Number].longValue).sum
    }
    /** The release of the whole history: only `mongoFiles`, the endpoint's own opener over the unchanged placement and loan. */
    val release: Release = Release(None, None, mongoFiles = Some(new FilesOpener {
      def open(t: TransferCommandConfig.Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] =
        MongoCommandEndpoint.filesOpener.open(t, request, if (measuring) new FilesPlacement(files.pin, new CountingLoan(files.loan, seen)) else files).map(native =>
          new Native(native.observed, new Tap(native.importer, seen, Option.when(measuring)(() => statements()))))
    }))

    def command(mode: String): Ran = {
      val path = work.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val marks = ListBuffer.empty[(String, Long)]
      val begun = System.nanoTime()
      val code = run(TransferCommand.executeWith(List("migrate-store", path.toString, mode, id.value.toString), release, IO.pure(false),
        line => IO { out.synchronized { out += line }; () },
        line => IO { err.synchronized { err += line; line.split(" phase=").lift(1).foreach(p => marks += (p -> System.nanoTime())) }; () },
        checkScratch, _ => root.location))
      Ran(code.code, out.toList, err.toList, marks.toList, begun, System.nanoTime())
    }

    /** PostgreSQL's source as a serving process has it: the checked lease, the ordinary archive and the part-upload door over it. */
    def source[A](use: (PostgresArchive, UploadStore) => A): A = {
      val bindings = inputs.binding.copy(placement = Placement.Files(pin))
      run(PostgresFileWrites.openSource(root.location, pin, db, bindings).use(external => IO.blocking {
        Using.resource(new Database(cfg, db.profiles)) { sessions =>
          val gate = new PostgresFilePlacement.Gate(sessions)
          use(external.archive(db, cfg, RevisionLayoutPolicy.Epochs, RawStream.Policy.production, logstage.IzLogger(), gate),
            external.uploads(db, cfg, UploadPolicy.production, gate))
        }
      }))
    }
    private def fresh[A](read: PostgresTransferFence => IO[A]): A =
      Using.resource(new Database(cfg, db.profiles))(d => run(read(new PostgresTransferFence(d, authority.bindings))))
    def sourceNow(): SourceStanding = fresh(_.standing)
    def rootNow(): (SourceStanding, Option[RootReceipt]) = fresh(_.rootStanding)
    /** A statement of the source's own stored form, on a newly acquired connection. */
    def plant(sql: String*): Unit = Using.resource(new Database(cfg, db.profiles))(d => d.transaction { c => sql.foreach(Sql.exec(c, _)); () })
    /** The source's own maintenance, as a serving process runs it: an ended upload's private tail is retired and drained. */
    def sweep(): Unit = {
      val bindings = inputs.binding.copy(placement = Placement.Files(pin))
      run(PostgresFileWrites.openSource(root.location, pin, db, bindings).use(external => IO.blocking {
        Using.resource(new Database(cfg, db.profiles)) { sessions =>
          val gate = new PostgresFilePlacement.Gate(sessions)
          PostgresMaintenance.external(sessions.maintenance, logstage.IzLogger(), java.time.Clock.systemUTC(), new PostgresFileWrites.Staging(external, gate),
            armUnnamedReclaim = false).sweepUploads.unsafeRunSync()
        }
      }))
    }
    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
    def targetNow(): TargetStanding =
      run(MongoCommandEndpoint.filesOpener.open(target, request(None), new FilesPlacement(pin, NoLoan)).use(n => IO.pure(n.observed.standing)))

    // ---- the serving of the inherited directory: the dark entrance with the operator's own pin ----
    def launch(selected: RootBinding = pin): chronicle.plugins.StoreLaunch =
      MongoSelectedStore.launchImportedFilesAt(NativeStoreSettings.Mongo(mongo.db.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(root.path)), root.location, selected,
        Bounds.Production, (store, endpoint, deployment, bounds) => MongoTransfer.overFiles(store, endpoint, deployment, bounds, selected))
    def serving[A](launch: chronicle.plugins.StoreLaunch)(body: MongoSelectedStore => A): A = {
      val observed = run(launch.waited.use(identity))
      val resolution = EmbeddingResolution.declared(cfg, observed.saved)
      run(observed.resolve(resolution).serving(cfg, EmbeddingIdentity.declared(resolution, _ => ())).start
        .use(started => IO.blocking(body(started.value.asInstanceOf[MongoSelectedStore]))))
    }
  }

  /** The world: an owned PostgreSQL, the directory under the owned MongoDB server's root (a real path that the production entrance can open). */
  def inWorld[A](mongo: MongoFixture, tweak: Config => Config = identity, measuring: Boolean = false)(use: World => A): A = Pair.postgres { original =>
    val cfg = tweak(original)
    Pair.started(cfg) { db =>
      val base = Files.createDirectories(TransferCommandTestInputs.path.resolve("tu1").resolve("scratch"))
      val work = Files.createTempDirectory(base, "case-", privateMode)
      try MongoSelectedFixture.directory { parent =>
        val root = DiskByteFixture.Root(parent, Files.createDirectory(parent.resolve("root"), privateMode))
        use(new World(mongo, cfg, db, work, root, measuring))
      } finally deleteTree(work)
    }
  }

  /** One committed part upload of `content` to a new session of owner `a`. */
  def uploaded(content: UploadFixtures.Content)(w: World): Unit = w.source { (_, uploads) =>
    val id = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, content, None)).uploadId
    UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, content))
    uploads.commit("a", id); ()
  }

  /** The refusal of a failed attempt, by its code. */
  def refusalOf(attempt: => Any): Option[Refusal] = Try(attempt).failed.toOption.collect { case t: TransferFailure => t.code }

  /** A command that stopped short: its code, the source still Frozen and not retired, the target untouched, the directory as it was. */
  def stoppedShort(w: World, done: Ran, before: Vector[Entry]): Unit = {
    assertEquals(done.code, 1, done.text)
    w.sourceNow() match {
      case SourceStanding.Frozen(_) => ()
      case other => fail(s"expected the source Frozen, got $other")
    }
    w.targetNow() match {
      case TargetStanding.Empty(_) => ()
      case other => fail(s"expected an untouched target, got $other")
    }
    assertEquals(listing(w.root.path), before)
  }
}

import PostgresToMongoFilesUploads.{Fixed, Seen, Session, World, aligned, c1, delta, expected, inWorld, isObject, kept, listing, pad, rawBytes, read, stoppedShort, timed, uploaded}

/** RED then green: the committed part upload of 233 raw bytes (not a multiple of 64) crosses with the real command; so does the control whose
  * raw length is 256. Each case prints the exported terminal record's `end.rawBytes`, the size of its `end.rawState` and the size that a
  * Store reservation's admission demands (the whole state). */
final class PostgresToMongoFilesUploadsTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time of three runs: 254.1 s, 126.7 s and 113.0 s (host load 21 to 41).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 765.seconds

  private def crossing(name: String, content: UploadFixtures.Content): Unit = MongoFixture(mongo => timed(name) { inWorld(mongo) { w =>
    uploaded(content)(w)
    w.authority
    val done = w.command("run")
    w.seen.terminals.foreach(f => println(s"  [$name] terminal ${f.upload} ${f.terminal}: end.rawBytes=${f.end.rawBytes} (mod 64 = ${f.end.rawBytes % 64}), " +
      s"size of end.rawState=${f.end.rawState.size}, size the Store admission demands=${ResumableSha256().state.length + (f.end.rawBytes % 64).toInt}"))
    println(s"  [$name] raw bytes of the upload ${rawBytes(content)}; exit ${done.code}, code ${done.refusal}, kind ${done.kind}, phase ${done.phase}")
    assertEquals((done.code, done.refusal, done.out.size), (0, None, 1), done.text)
  } })

  test("a file-placed archive with one committed part upload of 233 raw bytes crosses to MongoDB")(crossing("233 bytes", c1))
  test("control: the same with a raw length that is a multiple of 64 bytes")(crossing("aligned", aligned))

  /** The five histories of an upload, in ONE source archive: one committed part upload at each length round the hash block (1, 63, 64, 65 and
    * 233 bytes), an append over a base revision (two revisions, the second by part upload), two parts in one upload, a committed upload beside
    * an ingested session, and an aborted upload that ended on a block boundary. */
  private def history(w: World): (Vector[Session], Vector[(String, UUID, Int, (List[RawFile], Vector[String]))]) = w.source { (archive, uploads) =>
    def upload(identity: SourceIdentity, expected: Int, whole: UploadFixtures.Content, base: Option[UploadFixtures.Content], parts: Seq[UploadFixtures.Content],
        request: UUID = UUID.randomUUID()): IngestReceipt = {
      val id = uploads.open("a", UploadFixtures.declaration(identity, expected, whole, base, request)).uploadId
      parts.zipWithIndex.foreach((part, index) => UploadFixtures.send(uploads, "a", id, UploadFixtures.part(index, part)))
      uploads.commit("a", id)
    }
    def single(name: String, content: UploadFixtures.Content, request: UUID = UUID.randomUUID()): Session = {
      val identity = UploadFixtures.source()
      Session(name, identity, upload(identity, 0, content, None, Seq(content), request).sessionId, Vector(content))
    }
    val lengths = Vector(1, 63, 64, 65).map(n => single(s"one part, $n bytes", pad(n)))
    val s233 = single("one part, 233 bytes", c1, Fixed.request(0))
    val appendIdentity = Fixed.identity
    val first = upload(appendIdentity, 0, c1, None, Seq(c1), Fixed.request(1))
    val more = delta("d1", c1)
    val appended = Session("append over a base", appendIdentity, first.sessionId, Vector(c1))
    val second = upload(appendIdentity, 1, c1 ++ more, Some(c1), Seq(more), Fixed.request(2))
    assertEquals((second.sessionId, second.revision), (first.sessionId, 2))
    val twoParts = {
      val whole = UploadFixtures.header(1) ++ UploadFixtures.pi("t1", "s", "user", "two parts λ🐎", 1)
      val identity = UploadFixtures.source()
      Session("two parts in one upload", identity, upload(identity, 0, whole, None, Seq(UploadFixtures.header(1), UploadFixtures.pi("t1", "s", "user", "two parts λ🐎", 1))).sessionId, Vector(whole))
    }
    val beside = single("upload beside an ingest", UploadFixtures.header(1) ++ UploadFixtures.pi("b1", "s", "user", "beside", 1))
    val ingested = {
      val content = UploadFixtures.header(1) ++ UploadFixtures.pi("i1", "s", "user", "ingested whole", 1)
      val identity = UploadFixtures.source()
      Session("ingested", identity, archive.ingest("a", UploadFixtures.request(identity, 0, content)).sessionId, Vector(content))
    }
    // An upload that ended (aborted) on a block boundary: its raw stream and nothing else survives.
    val ended = {
      val id = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, aligned, None)).uploadId
      UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, aligned))
      uploads.abort("a", id)
    }
    assertEquals(ended.phase, chronicle.api.UploadPhase.Aborted)
    val sessions = lengths ++ Vector(s233, appended.copy(contents = Vector(c1, c1 ++ more)), twoParts, beside, ingested)
    val oracle = sessions.flatMap(s => s.contents.indices.map(i => (s.name, s.id, i + 1, read(archive, s.id, i + 1))))
    sessions.foreach(s => s.contents.zipWithIndex.foreach((c, i) => assertEquals(oracle.find(o => o._2 == s.id && o._3 == i + 1).get._4, expected(c), s"${s.name} r${i + 1}: PostgreSQL's own answer")))
    sessions -> oracle
  }

  /** A session extended by a new part upload through the served import: the commit itself compares the digest of the whole bytes that the
    * stored continuation yields with the declared one, and the file is read back whole. */
  private def appendOne(served: MongoSelectedStore, w: World, s: Session, name: String): Session = {
    val head = s.contents.last
    val d = delta(name, head)
    val whole = head ++ d
    val uploads = served.storage.uploads(w.cfg, UploadPolicy.production)
    val up = uploads.open("a", UploadFixtures.declaration(s.identity, s.contents.size, whole, Some(head))).uploadId
    UploadFixtures.send(uploads, "a", up, UploadFixtures.part(0, d))
    val receipt = uploads.commit("a", up)
    assertEquals((receipt.sessionId, receipt.revision), (s.id, s.contents.size + 1), s.name)
    val (files, windows) = read(served.storage.raws(1 << 20), s.id, receipt.revision)
    assertEquals((files, windows), expected(whole), s"${s.name}: the appended revision's bytes")
    assertEquals(files.map(_.sha256), List(Wire.hash(whole.raw)), s"${s.name}: the committed digest")
    s.copy(contents = s.contents :+ whole)
  }

  test("five upload histories carried to Complete by the real command; served byte for byte; a new part appended through the served import; released and served again; compared with a native disk-placed store") {
    MongoFixture(mongo => timed("histories") { inWorld(mongo) { w =>
      val (sessions, oracle) = history(w)
      w.sweep()
      val before = listing(w.root.path)
      w.authority
      val done = w.command("run")
      println(s"  histories run: ${done.timings}")
      assertEquals((done.code, done.refusal, done.out.size), (0, None, 1), done.text)
      assert(w.seen.terminals.exists(t => t.terminal == Terminal.Committed && t.end.rawBytes % 64 != 0), "no committed terminal with a literal tail in the history")
      assert(w.seen.terminals.forall(t => t.end.rawState.size == ResumableSha256().state.length), "a directory archive's frontier is compact")
      (w.sourceNow(), w.targetNow()) match {
        case (SourceStanding.Retired(_), TargetStanding.Complete(_)) => ()
        case other => fail(s"expected a retired source and a complete target, got $other")
      }
      val handed = listing(w.root.path)
      kept(before, handed, "after the transfer")
      val imported = SeedImage.of(mongo, sessions)

      // The first serving: every revision byte for byte as PostgreSQL answered before the freeze; then each session is extended.
      var extended = sessions
      w.serving(w.launch()) { served =>
        val raws = served.storage.raws(1 << 20)
        oracle.foreach((name, id, revision, answer) => assertEquals(read(raws, id, revision), answer, s"$name r$revision served by the import"))
        extended = sessions.map(s => appendOne(served, w, s, "e1"))
      }
      val afterFirst = listing(w.root.path)
      println(s"  new in the directory after the first serving: ${kept(handed, afterFirst, "after the first serving").groupBy(e => if (isObject(e)) "objects" else e.kind + " " + e.name.split('/').head).view.mapValues(_.size).toMap}")

      // Released, served AGAIN: the second handle reads everything the first wrote and extends once more.
      w.serving(w.launch()) { served =>
        val raws = served.storage.raws(1 << 20)
        extended.foreach(s => s.contents.zipWithIndex.foreach((c, i) => assertEquals(read(raws, s.id, i + 1), expected(c), s"${s.name} r${i + 1} through the second handle")))
        extended = extended.map(s => appendOne(served, w, s, "e2"))
      }
      println(s"  new in the directory after the second serving: ${kept(afterFirst, listing(w.root.path), "after the second serving").groupBy(e => if (isObject(e)) "objects" else e.kind + " " + e.name.split('/').head).view.mapValues(_.size).toMap}")

      AdmissionProof(w.seen, sessions.find(_.name == "one part, 233 bytes").get)
      SeedImage.compare(mongo, imported, sessions)
    } })
  }
}

/** What the import stored of the uploads and revisions of two sessions, against a NATIVE disk-placed MongoDB store after the same uploads. */
private[mongodb] object SeedImage {
  import munit.Assertions.*
  private val uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r
  /** Per-instance times: never equal between two stores. */
  private val times = Set("ended", "expires")
  private def flat(prefix: String, doc: BsonDocument, out: scala.collection.mutable.Map[String, String]): Unit = doc.asScala.foreach { (k, v) =>
    val name = if (prefix.isEmpty) k else s"$prefix.$k"
    if (!times(k)) v match {
      case d: BsonDocument => flat(name, d, out)
      case t: BsonDateTime => out(name) = "<time>"
      case other: BsonValue => out(name) = uuid.replaceAllIn(other.toString, "<uuid>")
    }
  }
  def normal(doc: BsonDocument): Map[String, String] = { val out = scala.collection.mutable.Map.empty[String, String]; flat("", doc, out); out.toMap }

  /** The two sessions compared: one committed part upload of 233 bytes, and an append over a base revision. */
  private def chosen(sessions: Vector[Session]): Vector[Session] = sessions.filter(s => s.name == "one part, 233 bytes" || s.name == "append over a base")
  private def uploadsOf(mongo: MongoFixture, s: Session): Vector[Map[String, String]] =
    mongo.db.rows(UploadRows.attempts.name).filter(d => d.getString("key").getValue == Uploads.sourceKey(s.identity)).sortBy(d => "\"expectedRevision\":(\\d+)".r.findFirstMatchIn(d.getString("declaration").getValue).get.group(1).toInt).map(normal)
  private def revisionsOf(mongo: MongoFixture, id: UUID): Vector[Map[String, String]] =
    mongo.db.rows("ch_revisions").filter(d => d.get("_id").toString.contains(id.toString)).map(normal).sortBy(_.getOrElse("_id", ""))
  def of(mongo: MongoFixture, sessions: Vector[Session]): Vector[(String, Vector[Map[String, String]], Vector[Map[String, String]])] =
    chosen(sessions).map(s => (s.name, uploadsOf(mongo, s), revisionsOf(mongo, s.id)))

  /** The same uploads on a native store whose bytes lie in a directory: started by `MongoSearchReady.startWith` over the fixture's access to
    * the directory (reserved, adopted and installed as that start does it), because the ordinary launcher's start of such a store walks the
    * directory's ancestry from `/` and is the store lane's subject. */
  def native(sessions: Vector[Session]): Vector[(String, Vector[Map[String, String]], Vector[Map[String, String]])] =
    MongoFixture { fixture => MongoSelectedFixture.directory { dir =>
      val c = MongoSelectedFixture.config()
      MongoSelectedFixture.prepare(fixture, c)
      val root = DiskByteFixture.Root(dir, MongoSelectedFixture.disk(dir, "data"))
      def at(path: Path) = DiskByteFixture.Root(root.base, path)
      val access = MongoSearchReady.DiskAccess((path, archive) => at(path).reserve(archive), (path, binding) => at(path).checkAdoptable(binding),
        (path, binding) => at(path).adopt(binding), (path, binding) => at(path).open(binding))
      val target = MongoSearchReady.Settings(fixture.db.endpoint, c, ponygirls.mongodb.MongoLimits.production, Limits.production, MongoSearchReady.Placement.Disk(root.path))
      val ids = scala.collection.mutable.Map.empty[String, UUID]
      val saved = PostgresToMongoFilesUploads.run(MongoSearchReady.saved(target.endpoint, target.runtime))
      val resolved = saved.resolve(EmbeddingResolution.declared(c, saved.adoption))
      PostgresToMongoFilesUploads.run(MongoSearchReady.startWith(target, resolved, _ => (), IO.unit, UnitSeam.none, access).use(ready => IO.blocking {
        val uploads = ready.storage.uploads(c, UploadPolicy.production)
        chosen(sessions).foreach { s =>
          var expected = 0
          s.contents.zipWithIndex.foreach { (whole, i) =>
            val base = Option.when(i > 0)(s.contents(i - 1))
            val part = base.fold(whole)(b => UploadFixtures.Content(whole.lines.drop(b.lines.size), whole.messages.drop(b.messages.size)))
            val request = if (s.name == "one part, 233 bytes") Fixed.request(0) else Fixed.request(1 + i)
            val id = uploads.open("a", UploadFixtures.declaration(s.identity, expected, whole, base, request)).uploadId
            UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, part))
            ids(s.name) = uploads.commit("a", id).sessionId
            expected += 1
          }
        }
      }))
      chosen(sessions).map(s => (s.name, uploadsOf(fixture, s), revisionsOf(fixture, ids(s.name))))
    } }

  /** The fields by which the imported documents differ from the native ones, per session and kind of document; all are reported before any is asserted. */
  def compare(mongo: MongoFixture, imported: Vector[(String, Vector[Map[String, String]], Vector[Map[String, String]])], sessions: Vector[Session]): Unit = {
    def differing(name: String, a: Vector[Map[String, String]], b: Vector[Map[String, String]], what: String): Set[String] = {
      assertEquals(a.size, b.size, s"$name: the number of $what documents")
      a.zip(b).flatMap { (x, y) =>
        (x.keySet ++ y.keySet).filter(k => x.get(k) != y.get(k)).map { k =>
          println(s"  seed difference [$name $what] $k: imported ${x.get(k)} | native ${y.get(k)}"); k.takeWhile(_ != '.')
        }
      }.toSet
    }
    val found = imported.zip(native(sessions)).map { case ((name, iu, ir), (_, nu, nr)) => (name, differing(name, ir, nr, "revision"), differing(name, iu, nu, "upload")) }
    found.foreach((name, revisions, uploads) => println(s"  seed comparison [$name]: the revision documents differ by $revisions, the upload documents by $uploads"))
    assertEquals(found.map(f => f._1 -> (f._2, f._3)), imported.map(i => i._1 -> (Fixed.revisionDifferences, Fixed.uploadDifferences)), "the fields by which an import differs from a native disk-placed store")
  }
}

private[mongodb] object AdmissionProof {
  import munit.Assertions.*
  import MongoTransferArchiveReceiptsAdmission as Admission
  private def json(v: Value): Json = v match {
    case Value.SemanticJson(j) => j
    case other => fail(s"a blocked value: $other")
  }
  private def flip(v: Bytes, at: Int): Bytes = v.updated(at, (v(at) ^ 1).toByte)

  /** The exported frontier of a committed upload, with the exported whole state of its revision (which the archive proof proves against
    * the directory's bytes), is admitted; every change of the frontier, or of its form, is refused by code before anything is stored. */
  def apply(seen: Seen, s: Session): Unit = {
    val record = seen.terminals.find(t => t.session == s.id && t.terminal == Terminal.Committed).getOrElse(fail("no exported terminal of the session"))
    val whole = seen.revisions.find(_.id == RevisionId(s.id, 1)).flatMap(_.prefix).getOrElse(fail("no exported revision of the session")).rawState
    assertEquals(record.end.rawState.size, ResumableSha256().state.length)
    assertEquals(whole.size, ResumableSha256().state.length + (record.end.rawBytes % 64).toInt)
    val values = Admission.Values(json(record.declaration), record.receipt.map(json))
    val bound = Wire.decode(IngestReceipt.codecJson, values.receipt.getOrElse(fail("a committed upload without a receipt")))
    val related = Admission.Related(None, None, Some(Admission.Binding(record.owner, record.sourceKey, record.declarationDigest, bound)))
    val files = Admission.Frontier.Compact(Some(whole))
    val admitted = Admission.terminal(record, values, related, files)
    assertEquals(admitted.rawState.toVector, whole, "the stored continuation is the whole state")
    assertEquals(EpochWriter.hex(ResumableSha256.resume(admitted.rawState).digest), Wire.hash(s.contents.head.raw), "its digest is the digest of the whole bytes")
    def with_(state: Bytes): Record.TerminalUpload = record.copy(end = record.end.copy(rawState = state))
    def refused(label: String, code: Refusal)(attempt: => Any): Unit = assertEquals(PostgresToMongoFilesUploads.refusalOf(attempt), Some(code), label)
    val header = record.end.rawState
    refused("one bit of the compact part", Refusal.InvalidBytes)(Admission.terminal(with_(flip(header, 3)), values, related, files))
    refused("a frontier for another length", Refusal.InvalidBytes)(
      Admission.terminal(with_(header.take(header.size - 8) ++ ByteBuffer.allocate(8).putLong(record.end.rawBytes + 64).array().toVector), values, related, files))
    refused("a whole state offered as a frontier of a directory archive", Refusal.InvalidBytes)(Admission.terminal(with_(whole), values, related, files))
    refused("a compact frontier whose revision is gone: its tail does not survive", Refusal.InvalidBytes)(
      Admission.terminal(record, values, related, Admission.Frontier.Compact(None)))
    refused("the revision's state of another length", Refusal.InvalidBytes)(
      Admission.terminal(record, values, related, Admission.Frontier.Compact(Some(whole.take(whole.size - 1)))))
    refused("one bit of the revision's tail: the digest is not the declared one", Refusal.InvalidRecord)(
      Admission.terminal(record, values, related, Admission.Frontier.Compact(Some(flip(whole, whole.size - 1)))))
    // A Store reservation still requires the whole state: a compact frontier is refused, the whole state admitted.
    refused("a compact frontier on a Store reservation", Refusal.InvalidBytes)(Admission.terminal(record, values, related))
    assertEquals(Admission.terminal(with_(whole), values, related).rawState.toVector, whole)
  }
}

/** The proof is not weakened. Damage is planted in the source's own stored form (PostgreSQL's rows) or as a real file of the directory; each
  * is refused by code before the target is reserved, the source stays Frozen and the directory is as it was. */
final class PostgresToMongoFilesUploadsProofTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time of three runs: 50.3 s, 45.2 s and 35.5 s (host load 21 to 41).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 165.seconds

  private val flipBit = "set_bit(raw_state, 0, 1 - get_bit(raw_state, 0))"
  private val noTriggers = "ALTER TABLE ch_revisions DISABLE TRIGGER ch_immutable_revision"
  private val enableTriggers = "ALTER TABLE ch_revisions ENABLE TRIGGER ch_immutable_revision"
  private val otherLength = "set_byte(raw_state, 39, get_byte(raw_state, 39) # 1)"

  private def damaged(name: String, content: UploadFixtures.Content, code: String, phase: String)(plant: World => Unit): Unit =
    MongoFixture(mongo => timed(name) { inWorld(mongo) { w =>
      uploaded(content)(w)
      w.authority
      plant(w)
      val before = listing(w.root.path)
      val done = w.command("run")
      println(s"  [$name] exit ${done.code}, code ${done.refusal}, kind ${done.kind}, phase ${done.phase}")
      assertEquals((done.refusal, done.phase), (Some(code), Some(phase)), done.text)
      stoppedShort(w, done, before)
    } })

  test("the frontier and the revision's state both changed by one bit (consistent for the source): refused before Verified") {
    damaged("one bit, both rows", c1, "InvalidBytes", "Seal") { w =>
      w.plant(noTriggers, s"UPDATE ch_uploads SET raw_state = $flipBit", s"UPDATE ch_revisions SET raw_state = $flipBit WHERE raw_state IS NOT NULL", enableTriggers)
    }
  }
  test("the frontier alone changed by one bit: the source's own closure refuses it") {
    damaged("one bit, upload row", c1, "MissingLink", "Seal")(_.plant(s"UPDATE ch_uploads SET raw_state = $flipBit"))
  }
  test("a frontier for another length: refused by the exporter") {
    damaged("another length", c1, "InvalidBytes", "Seal")(_.plant(s"UPDATE ch_uploads SET raw_state = $otherLength"))
  }
  test("the revision's file replaced by other bytes of the same length: refused by its digest") {
    damaged("file replaced", c1, "InvalidBytes", "Seal") { w =>
      listing(w.root.path).filter(isObject).foreach { e =>
        val path = w.root.path.resolve(e.name)
        val bytes = Files.readAllBytes(path)
        Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
        Files.write(path, bytes.map(b => (b ^ 0x55).toByte))
        assertEquals(Files.size(path), bytes.length.toLong)
      }
    }
  }

  test("an upload that ended inside a hash block and was never committed: its tail survives nowhere; refused by the importer's admission before any reservation") {
    MongoFixture(mongo => timed("ended inside a block") { inWorld(mongo) { w =>
      w.source { (_, uploads) =>
        val id = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, c1, None)).uploadId
        UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, c1))
        uploads.abort("a", id); ()
      }
      w.sweep()
      w.authority
      val before = listing(w.root.path)
      val done = w.command("run")
      println(s"  [ended inside a block] exit ${done.code}, code ${done.refusal}, kind ${done.kind}, phase ${done.phase}")
      assertEquals((done.refusal, done.kind, done.phase), (Some("InvalidBytes"), Some("TerminalUpload"), Some("Preflight")), done.text)
      stoppedShort(w, done, before)
    } })
  }
}

/** The unit that admits a terminal upload of a directory archive, at the object limit of the Files join (64 MiB): MongoDB statements, bytes
  * and calls of the view's directory reads, and elapsed, of the importer's preflight. Reported, not asserted. */
final class PostgresToMongoFilesUploadsMeasurementTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time of three runs: 271.4 s, 251.7 s and 222.4 s (host load 21 to 41).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 825.seconds

  test("a committed upload of 64 MiB less 23 bytes (a literal tail): carried to Complete; the preflight's reads are reported") {
    MongoFixture(mongo => timed("64 MiB upload") { inWorld(mongo, c => c.copy(maxBodyBytes = 400 * 1024 * 1024, maxFileBytes = 80L * 1024 * 1024), measuring = true) { w =>
      val total = MongoTransfer.FilesObjectBytes - 23L
      val lines = Iterator.unfold(total) { left =>
        Option.when(left > 0) {
          val size = if (left <= (1 << 20)) left.toInt else if (left - (1 << 20) < 9) (1 << 20) - 9 else 1 << 20
          val line = "{\"p\":\"" + "a" * (size - 9) + "\"}"
          line -> (left - size)
        }
      }.toList
      val whole = UploadFixtures.Content(lines, Nil)
      assertEquals(whole.raw.getBytes(UTF_8).length.toLong, total)
      w.source { (_, uploads) =>
        val id = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, whole, None)).uploadId
        lines.zipWithIndex.foreach((line, i) => UploadFixtures.send(uploads, "a", id, UploadFixtures.part(i, UploadFixtures.Content(List(line), Nil))))
        uploads.commit("a", id); ()
      }
      w.authority
      val done = w.command("run")
      println(s"  64 MiB run: ${done.timings}; exit ${done.code}, code ${done.refusal}, kind ${done.kind}, phase ${done.phase}")
      w.seen.preflight.foreach { (statements, bytes, calls, nanos) =>
        println(f"  64 MiB preflight of the terminal upload: $statements MongoDB statements, $bytes bytes in $calls reads of the directory through the command's loan, ${nanos / 1e9}%.1f s")
      }
      assertEquals((done.code, done.refusal, done.out.size), (0, None, 1), done.text)
    } })
  }
}
