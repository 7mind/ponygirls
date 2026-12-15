package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.TransferCommandBindings.{Authority, FilesOpener, FilesPlacement, Native, NativeRequest, Release}
import chronicle.storage.files.{DiskByteFixture, RootBinding}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** Part uploads of an archive whose upload bytes lie in a DIRECTORY, carried from a real owned PostgreSQL to a real owned MongoDB by the
  * REAL `migrate-store` command (`TransferCommand.executeWith`, a scoped release with only `mongoFiles`, the endpoint's own opener and the
  * command's own loan of the directory). The history of the source is written through the source's own serving door. */
private[mongodb] object PostgresToMongoFilesUploads {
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

  /** What the exported terminal records of the frozen source say of their frontier, as the importer's preflight is handed them. */
  final case class Frontier(upload: UUID, terminal: Terminal, rawBytes: Long, stateBytes: Int, wholeBytes: Int)

  /** The importer that the opener delivered, every call delegated; its preflight first reads the exported terminal records. */
  final class Tap(base: StoreImport, seen: ListBuffer[Frontier]) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      source.page(Kind.TerminalUpload, None).flatMap { page =>
        IO {
          page.records.foreach {
            case t: Record.TerminalUpload =>
              seen += Frontier(t.upload, t.terminal, t.end.rawBytes, t.end.rawState.size, ResumableSha256().state.length + (t.end.rawBytes % 64).toInt)
            case _ => ()
          }
        }
      } *> base.preflight(reservation, manifest, source)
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

  final case class Ran(code: Int, out: List[String], err: List[String]) {
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def phase: Option[String] = token("phase")
    def text: String = (out ++ err).mkString("\n")
  }

  final class World(val mongo: MongoFixture, val cfg: Config, val db: Database, val work: Path, val root: DiskByteFixture.Root) {
    val scratch: Path = Files.createDirectory(work.resolve("transfer"), privateMode)
    val inputs: Pair.Inputs = Pair.inputs(cfg, db)
    val archive: UUID = run(new PostgresTransferFence(db, inputs.binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val pin: RootBinding = { val b = root.reserve(archive); root.adopt(b); b }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val frontiers: ListBuffer[Frontier] = ListBuffer.empty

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
    /** The command's own authority over this deployment; derived from an Active source, so forced before a run retires it. */
    lazy val authority: Authority = run(TransferCommandBindings.source(spec("run"), TransferCommandBindings.select(spec("run"))).use(s => IO.pure(s.authority)))
    val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(work, p)

    /** The release of the whole history: only `mongoFiles`, the endpoint's own opener over the unchanged placement and loan. */
    val release: Release = Release(None, None, mongoFiles = Some(new FilesOpener {
      def open(t: TransferCommandConfig.Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] =
        MongoCommandEndpoint.filesOpener.open(t, request, files).map(native => new Native(native.observed, new Tap(native.importer, frontiers)))
    }))

    def command(mode: String): Ran = {
      val path = work.resolve("config.json")
      Files.writeString(path, json.noSpaces)
      val out, err = ListBuffer.empty[String]
      val code = run(TransferCommand.executeWith(List("migrate-store", path.toString, mode, id.value.toString), release, IO.pure(false),
        line => IO { out.synchronized { out += line }; () }, line => IO { err.synchronized { err += line }; () }, checkScratch, _ => root.location))
      Ran(code.code, out.toList, err.toList)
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
    def sourceNow(): SourceStanding = Using.resource(new Database(cfg, db.profiles))(d => run(new PostgresTransferFence(d, authority.bindings).standing))
  }

  /** The world: an owned PostgreSQL, the directory under the owned MongoDB server's root (a real path that the production entrance can open). */
  def inWorld[A](mongo: MongoFixture)(use: World => A): A = Pair.postgres { cfg =>
    Pair.started(cfg) { db =>
      val base = Files.createDirectories(TransferCommandTestInputs.path.resolve("tu1").resolve("scratch"))
      val work = Files.createTempDirectory(base, "case-", privateMode)
      try MongoSelectedFixture.directory { parent =>
        val root = DiskByteFixture.Root(parent, Files.createDirectory(parent.resolve("root"), privateMode))
        use(new World(mongo, cfg, db, work, root))
      } finally deleteTree(work)
    }
  }

  /** One committed part upload of `content` to a new session of owner `a`. */
  def uploaded(content: UploadFixtures.Content)(w: World): Unit = w.source { (_, uploads) =>
    val id = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, content, None)).uploadId
    UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, content))
    uploads.commit("a", id); ()
  }
  val c1: UploadFixtures.Content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)
  def rawBytes(c: UploadFixtures.Content): Int = c.raw.getBytes(UTF_8).length
  /** A content whose raw length is a multiple of 64 bytes. */
  val aligned: UploadFixtures.Content =
    Iterator.from(0).map(k => UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "q" + "x" * k, 1)).find(rawBytes(_) % 64 == 0).get
}

import PostgresToMongoFilesUploads.*

/** RED: the committed part upload of 233 raw bytes (not a multiple of 64) is refused at Preflight; the same with 256 raw bytes completes. The
  * case prints the exported terminal record's `end.rawBytes`, the size of its `end.rawState` and the size the admission demands. */
final class PostgresToMongoFilesUploadsTest extends munit.FunSuite {
  // PROVISIONAL (ruling E, 15 Dec): replaced by the coordinator at the merge from the measured time.
  override val munitTimeout: Duration = 15.minutes

  private def crossing(name: String, content: UploadFixtures.Content): Unit = MongoFixture(mongo => timed(name) { inWorld(mongo) { w =>
    uploaded(content)(w)
    w.authority
    val done = w.command("run")
    w.frontiers.foreach(f => println(f"  [$name] terminal ${f.upload} ${f.terminal}: end.rawBytes=${f.rawBytes} (mod 64 = ${f.rawBytes % 64}), size of end.rawState=${f.stateBytes}, " +
      f"size the admission demands=${f.wholeBytes}"))
    println(s"  [$name] raw bytes of the upload ${rawBytes(content)}; exit ${done.code}, code ${done.refusal}, kind ${done.kind}, phase ${done.phase}")
    assertEquals((done.code, done.refusal, done.out.size), (0, None, 1), done.text)
  } })

  test("a file-placed archive with one committed part upload of 233 raw bytes crosses to MongoDB")(crossing("233 bytes", c1))
  test("control: the same with a raw length that is a multiple of 64 bytes")(crossing("aligned", aligned))
}
