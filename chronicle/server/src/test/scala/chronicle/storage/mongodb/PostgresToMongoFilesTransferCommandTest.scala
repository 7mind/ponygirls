package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.Wire
import chronicle.TransferCommandBindings.{Authority, FilesOpener, FilesPlacement, Native, NativeRequest, Release, RootLoan}
import chronicle.api.{ContentView, GroupsResult, IngestReceipt, IngestRequest, RawFile, RawFileInfo, SourceIdentity}
import chronicle.plugins.StoreLaunch
import chronicle.storage.files.{DiskByteFixture, FileLayout, ObjectId, RootBinding, Shard}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Admission
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.TransferPairSupport as Pair
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.{BasicFileAttributes, PosixFilePermissions}
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import ponygirls.mongodb.{Doc, MongoInventory, MongoLimits, Query, ServerSuite}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try, Using}
import scala.util.control.NonFatal
import MongoExtentRows.Objects

/** The rehearsal of the transfer of an archive whose upload bytes lie in a real DIRECTORY, from a real owned PostgreSQL to a
  * real owned MongoDB, by the REAL unsliced `migrate-store` command (`TransferCommand.executeWith`) and the command's OWN loan of
  * the directory: the release carries only `mongoFiles` (the endpoint's own opener, handed the unchanged `FilesPlacement`); the
  * wrapper that observes the importer delegates every call and replaces no capability. Nothing positive is planted where a product
  * writer exists: the history of the source (an earlier registered space, whole ingests and an append, an earlier and the current
  * revision, equal-content objects, non-ASCII bytes, an owner and readers that are denied) is written through the source's own
  * serving door; damage is planted in the store's own stored form or as a real file of the directory and read back.
  *
  * The directory is accounted for by this file's own recursive no-follow listing at every boundary (names, type, device, inode, link
  * count, length, SHA-256; lock files are only stat'ed, never opened) and both databases are read on newly acquired connections.
  * A refusal is told by its type or code. What PostgreSQL answered before the freeze, through its own doors, is the oracle of every
  * answer MongoDB gives afterwards. */
private[mongodb] object PostgresToMongoFilesTransferRehearsal {
  import munit.Assertions.*

  def run[A](io: IO[A]): A = io.unsafeRunSync()
  def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"files transfer rehearsal case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  val privateMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  val dropped: IO[Unit] = IO.raiseError(TransferFailure(Refusal.Interrupted))
  def digest(text: String): String = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)))
  def hex(bytes: Array[Byte]): String = java.util.HexFormat.of().formatHex(bytes)
  def clip(value: Any): String = { val text = String.valueOf(value); if (text.length > 360) text.take(360) + "..." else text }
  def refusalOf(done: Try[?]): Option[Refusal] = done.failed.toOption.collect { case t: TransferFailure => t.code }
  def codeOf(attempt: => Any): Option[String] = try { attempt; None } catch { case e: DomainError => Some(e.code) }
  def deleteTree(path: Path): Unit = if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
    Using.resource(Files.walk(path))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete)
  }

  /** The failures of the sections of a case that does not stop at the first, told together at its end (or with the failure that does
    * stop it). One case at a time runs in a suite. */
  private val softLog = ListBuffer.empty[String]
  final class SoftFailure(message: String) extends AssertionError(message)
  final class Soft {
    private def add(line: String): Unit = softLog.synchronized { softLog += line; () }
    def check(label: String)(body: => Unit): Unit = try body catch {
      case e: AssertionError => add(s"$label: ${e.getMessage}")
      case NonFatal(e) => add(s"$label: ${e.getClass.getName}: ${clip(e.getMessage)}")
    }
    /** A section whose result the rest of the case needs: its failure ends the case, told with every earlier one. */
    def needed[A](label: String)(body: => A): A = try body catch {
      case e: Throwable if NonFatal(e) => add(s"$label: ${e.getClass.getName}: ${clip(e.getMessage)}"); done(); throw e
    }
    def done(): Unit = softLog.synchronized { if (softLog.nonEmpty) throw new SoftFailure(softLog.mkString("\n  - ", "\n  - ", "")) }
  }

  // ---- the directory, by this file's own no-follow listing -----------------------------------------------------------------

  final case class Entry(name: String, kind: String, dev: Long, ino: Long, links: Long, size: Long, digest: String)
  def listing(root: Path): Vector[Entry] = {
    val found = Vector.newBuilder[Entry]
    def visit(path: Path): Unit = {
      val basic = Files.readAttributes(path, classOf[BasicFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val unix = Files.readAttributes(path, "unix:dev,ino,nlink", LinkOption.NOFOLLOW_LINKS)
      def number(name: String): Long = unix.get(name).asInstanceOf[java.lang.Number].longValue
      val kind = if (basic.isSymbolicLink) "link" else if (basic.isDirectory) "dir" else if (basic.isRegularFile) "file" else "other"
      // A lock file is never opened: closing any descriptor of it would release the lock a lease holds (POSIX). Its identity, links and
      // length are recorded.
      val locked = path.getFileName != null && path.getFileName.toString.endsWith(".lock")
      val (size, sum) = if (kind == "file" && locked) basic.size() -> "" else if (kind == "file") {
        val hash = MessageDigest.getInstance("SHA-256")
        Using.resource(Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) { in =>
          val buffer = new Array[Byte](1 << 16)
          Iterator.continually(in.read(buffer)).takeWhile(_ >= 0).foreach(read => hash.update(buffer, 0, read))
        }
        basic.size() -> hex(hash.digest())
      } else 0L -> ""
      found += Entry(root.relativize(path).toString, kind, number("dev"), number("ino"), number("nlink"), size, sum)
      if (kind == "dir") Using.resource(Files.list(path))(_.iterator().asScala.toVector).sortBy(_.toString).foreach(visit)
    }
    visit(root)
    found.result().sortBy(_.name)
  }
  def isObject(e: Entry): Boolean = e.kind == "file" && e.name.startsWith("objects/") && e.name.split('/').last.matches("[0-9a-f]{32}")
  def objectsOf(l: Vector[Entry]): Vector[Entry] = l.filter(isObject)
  def stampsOf(l: Vector[Entry]): Vector[Entry] = l.filter(_.name.startsWith(".handoff-v1-"))
  def idOf(e: Entry): String = e.name.split('/').last

  /** What a directory gained beside the objects of the writes: the object files must be EXACTLY the ids `gained` that the store's own object
    * rows gained since the earlier boundary, each with its shard directory and its shard lock, and nothing else (no second stamp, no
    * temporary, no link, no unowned final). The first thing that is not so, told. */
  def unexplained(born: Vector[Entry], gained: Set[String]): Option[String] = {
    val objects = born.filter(isObject)
    val shards = objects.map(e => e.name.split('/')(1)).toSet
    if (objects.map(idOf).toSet != gained || objects.size != gained.size)
      Some(s"the new object files ${objects.map(idOf).sorted} are not the ids the store's rows gained ${gained.toVector.sorted}")
    else born.find { e =>
      val parts = e.name.split('/')
      val shardDir = e.kind == "dir" && parts.length == 2 && parts(0) == "objects" && shards(parts(1))
      val shardLock = e.kind == "file" && e.name.matches("\\.shard-[0-9a-f]{2}\\.lock") && shards(e.name.substring(7, 9))
      !(isObject(e) || shardDir || shardLock)
    }.map(e => s"an entry that no write explains: ${e.name}")
  }

  /** Every entry of `before` is in `after` as it was (type, device, inode, links, length, digest): the marker alone may gain
    * `markerLinks` links (the hand-off). Answers the entries that are new. */
  def kept(before: Vector[Entry], after: Vector[Entry], what: String, markerLinks: Long = 0L): Vector[Entry] = {
    val now = after.map(e => e.name -> e).toMap
    val had = before.map(_.name).toSet
    val born = after.filterNot(e => had(e.name))
    def parent(name: String): String = Option(Path.of(name).getParent).fold("")(_.toString)
    before.foreach { e =>
      val found = now.getOrElse(e.name, fail(s"$what: ${e.name} is gone"))
      // A directory's link count grows with the directories made beneath it (a shard); nothing else of it changes.
      val grown = if (e.kind == "dir") born.count(b => b.kind == "dir" && parent(b.name) == e.name).toLong else 0L
      val expected = if (e.name == FileLayout.Marker) e.copy(links = e.links + markerLinks) else e.copy(links = e.links + grown)
      assertEquals(found, expected, s"$what: ${e.name}")
    }
    born
  }

  // ---- the target, read on newly acquired connections ------------------------------------------------------------------------

  /** Digests only: a failure never prints a document. */
  final case class Image(shape: String, head: String, rows: Map[String, String])
  final case class Snap(directory: Vector[Entry], pg: Vector[String], native: Image)

  /** What the product answers about users, owner targets and epochs (credentials by digest). */
  final case class Facts(users: Vector[(String, Option[String], Boolean, Option[String])], targets: Vector[(String, String, Long)], security: Long, indexing: Long)

  type Answer = (String, Either[String, Any])
  final case class Subject(reader: String, id: UUID, revision: Option[Int])
  private val judged: AccountReading => Unit = _ => ()
  private def told[A](body: => A): Either[String, A] = try Right(body) catch {
    case e: DomainError => Left(e.code)
    case NonFatal(e) => Left("other:" + e.getClass.getName)
  }
  private def windows(raws: RawStore, reader: String, id: UUID, revision: Int): (RawFileInfo, Vector[String]) = {
    val pin = raws.pin(reader, judged, id, revision, 0)
    val n = pin.file.bytes
    val spans = Vector((0L, n), (0L, 1L), (n - 1, n), (n / 3, n / 3 + 5), (n / 2 - 2, n / 2 + 7)).filter((from, until) => 0 <= from && from < until && until <= n)
    (pin.file, spans.map((from, until) => hex(raws.window(reader, judged, pin, from, until))))
  }
  /** The answers of one archive's own doors to the subjects: whole raw files, their manifests, byte windows (some begin inside a
    * character), the messages, the session, the jobs and the groups each reader may see. A refusal is the answer, by its code. */
  def answers(reads: SessionReads, raws: RawStore, mutations: OwnerMutations, seeded: Seeded): Vector[Answer] =
    seeded.subjects.flatMap { s =>
      val at = s"${s.reader}/${s.id}/${s.revision.fold("head")(_.toString)}"
      Vector[Answer](
        s"session $at" -> told(reads.session(s.reader, s.id)),
        s"raw $at" -> told(raws.raw(s.reader, s.id, s.revision)),
        s"manifest $at" -> told(raws.manifest(s.reader, judged, s.id, s.revision)),
        s"messages $at" -> told(reads.messages(s.reader, s.id, 0, 100, s.revision.map(ContentView(_, None)))),
        s"windows $at" -> told(s.revision.map(r => windows(raws, s.reader, s.id, r))))
    } ++ Vector("a", "b", "c").map(r => s"statuses $r" -> told(reads.statuses(r, 0, 100).jobs.filter(j => seeded.sessions(j.sessionId)))) ++
      Vector("a", "b", "c").map(r => s"groups $r" -> told(mutations.groups(r)))
  def differences(expected: Vector[Answer], found: Vector[Answer]): Vector[String] =
    if (expected.map(_._1) != found.map(_._1)) Vector("the two archives were asked different questions")
    else expected.zip(found).collect { case ((label, a), (_, b)) if a != b => s"$label\n      PostgreSQL: ${clip(a)}\n      MongoDB:    ${clip(b)}" }

  // ---- the source's history ------------------------------------------------------------------------------------------------

  val c1: UploadFixtures.Content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)
  val d1: UploadFixtures.Content = UploadFixtures.pi("a1", "u1", "assistant", "answer — 日本語 ✓ é", 2)
  val d2: UploadFixtures.Content = UploadFixtures.pi("u2", "a1", "user", "next question 🐎🐎", 3)
  val c2: UploadFixtures.Content = c1 ++ d1 ++ d2
  val d3: UploadFixtures.Content = UploadFixtures.pi("a2", "u2", "assistant", "appended after the transfer ✓", 4)
  val c3: UploadFixtures.Content = c2 ++ d3
  val c4: UploadFixtures.Content = UploadFixtures.header(1) ++ UploadFixtures.pi("n1", "s", "user", "written after the transfer — ✓ 🐎", 1)
  val cb: UploadFixtures.Content = UploadFixtures.header(1) ++ UploadFixtures.pi("x1", "s", "user", "for b only — 秘密 🔐", 1)
  /** What the source's serving door wrote: the session of two revisions (an ingest and its append), its twin of equal content and
    * another owner's session. */
  final case class Seeded(s1: UUID, identity1: SourceIdentity, s2: UUID, s3: UUID, ghost: UUID, twinRequest: IngestRequest, twinReceipt: IngestReceipt) {
    /** The sessions of the inherited history: the jobs of a session written afterwards are not part of what PostgreSQL answered. */
    def sessions: Set[UUID] = Set(s1, s2, s3)
    def subjects: Vector[Subject] = Vector(
      Subject("a", s1, Some(1)), Subject("a", s1, Some(2)), Subject("a", s1, None), Subject("a", s2, None), Subject("b", s3, None),
      // refused or absent: another reader, a source of another owner, an id that names nothing, a revision that is not there
      Subject("b", s1, None), Subject("c", s1, Some(1)), Subject("a", s3, None), Subject("a", ghost, None), Subject("a", s1, Some(3)), Subject("a", s1, Some(0)))
  }

  val Steps = List("Inspect", "Freeze", "Seal", "Preflight", "Reserve", "Copy", "Link", "Fill", "Readback", "Verify", "Retire", "Complete")
  def phasesOf(ran: Ran): List[String] = ran.err.flatMap(_.split(" phase=").lift(1)).map(_.takeWhile(_ != '(')).foldRight(List.empty[String]) {
    (phase, rest) => if (rest.headOption.contains(phase)) rest else phase :: rest
  }

  final case class Ran(code: Int, out: List[String], err: List[String], marks: List[(String, Long)], begun: Long, ended: Long) {
    private def refusedLine: List[String] = err.find(_.contains(" refused code=")).toList.flatMap(_.split(" ").toList)
    private def token(name: String): Option[String] = refusedLine.find(_.startsWith(name + "=")).map(_.drop(name.length + 1))
    def refusal: Option[String] = token("code")
    def kind: Option[String] = token("kind")
    def phase: Option[String] = token("phase")
    def text: String = (out ++ err).mkString("\n")
    /** The seconds from each reported phase to the next, summed by phase name, in the order of first appearance. */
    def timings: String = {
      val spans = marks.zip(marks.drop(1).map(_._2) :+ ended).map { case ((phase, at), next) => phase.takeWhile(_ != '(') -> (next - at) / 1e9 }
      val totals = spans.groupMapReduce(_._1)(_._2)(_ + _)
      f"total ${(ended - begun) / 1e9}%.1f s: " + spans.map(_._1).distinct.map(phase => f"$phase ${totals(phase)}%.1f").mkString(", ")
    }
  }

  /** The loan of a read-only observation: it must never be used. */
  object NoLoan extends RootLoan {
    private def used[A]: IO[A] = IO.raiseError(new AssertionError("the observation of the target used the directory's loan"))
    def borrowing[A](use: (PostgresTransferPreparation.RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = used
    def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = used
  }

  final class Hooks {
    @volatile var beforePreflight: IO[Unit] = IO.unit
    /** The longest completed call of each importer operation, in milliseconds. */
    private val longest = scala.collection.mutable.Map.empty[String, Long]
    def timed[A](name: String)(work: IO[A]): IO[A] = work.timed.map { (took, a) => longest.synchronized { longest(name) = math.max(longest.getOrElse(name, 0L), took.toMillis) }; a }
    def longestCalls: String = longest.synchronized(longest.toVector.sortBy(_._1).map((n, ms) => s"$n ${ms} ms").mkString(", "))
    @volatile var afterReserve: IO[Unit] = IO.unit
    @volatile var afterCommit: (ImportUnit, JournalEntry) => IO[Unit] = (_, _) => IO.unit
    @volatile var afterFill: JournalEntry => IO[Unit] = _ => IO.unit
    @volatile var readbackPage: Kind => IO[Unit] = _ => IO.unit
    @volatile var beforeVerify: IO[Unit] = IO.unit
    @volatile var afterVerify: IO[Unit] = IO.unit
    @volatile var afterComplete: IO[Unit] = IO.unit
    def reset(): Unit = {
      beforePreflight = IO.unit; afterReserve = IO.unit; afterCommit = (_, _) => IO.unit; afterFill = _ => IO.unit; readbackPage = _ => IO.unit
      beforeVerify = IO.unit; afterVerify = IO.unit; afterComplete = IO.unit
    }
  }
  /** The very importer that the opener delivered, every call delegated; only the hooks are added. */
  final class Tap(base: StoreImport, hooks: Hooks) extends StoreImport {
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] = base.standing(freeze)
    def preflight(reservation: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      IO.defer(hooks.beforePreflight) *> hooks.timed("preflight")(base.preflight(reservation, manifest, source))
    def reserve(admission: Admission): IO[TargetStanding] = base.reserve(admission).flatTap(_ => IO.defer(hooks.afterReserve))
    def journal(reservation: Reservation): IO[Progress] = base.journal(reservation)
    def committed(reservation: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = base.committed(reservation, sequence)
    def commit(unit: ImportUnit): IO[JournalEntry] = hooks.timed("commit")(base.commit(unit)).flatTap(entry => IO.defer(hooks.afterCommit(unit, entry)))
    def fill(reservation: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] =
      hooks.timed(progress.phase match { case _: Phase.Link => "link"; case _ => "fill" })(base.fill(reservation, progress, bounds)).flatTap(entry => IO.defer(hooks.afterFill(entry)))
    def disable(cancelling: Cancelling): IO[Disabled] = base.disable(cancelling)
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = base.negativeDecision(id)
    def verifyAt(reservation: Reservation, witness: ReadbackWitness): IO[Verified] =
      IO.defer(hooks.beforeVerify) *> hooks.timed("verifyAt")(base.verifyAt(reservation, witness)).flatTap(_ => IO.defer(hooks.afterVerify))
    def complete(verified: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] =
      base.complete(verified, retirement, root).flatTap(_ => IO.defer(hooks.afterComplete))
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = hooks.timed("readback")(base.exporting(bounds)(view => work(new ExportView {
      def witness: ExportWitness = view.witness
      def validateClosure: IO[Unit] = view.validateClosure
      def page(kind: Kind, after: Option[Cursor]): IO[Page] = IO.defer(hooks.readbackPage(kind)) *> hooks.timed("readback page")(view.page(kind, after))
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = view.fileWindow(file, offset, length)
      def requireUnchanged: IO[Unit] = view.requireUnchanged
    })))
  }

  // ---- the world --------------------------------------------------------------------------------------------------------

  final class World(val mongo: MongoFixture, val cfg: Config, val db: Database, val work: Path, val parent: Path, val root: DiskByteFixture.Root,
      val decoy: DiskByteFixture.Root) {
    val scratch: Path = Files.createDirectory(work.resolve("transfer"), privateMode)
    val inputs: Pair.Inputs = Pair.inputs(cfg, db)
    val archive: UUID = run(new PostgresTransferFence(db, inputs.binding).standing) match {
      case SourceStanding.Active(a) => a
      case other => throw new AssertionError(s"the fresh archive is not Active: $other")
    }
    val pin: RootBinding = { val b = root.reserve(archive); root.adopt(b); b }
    val id: FreezeId = FreezeId(UUID.randomUUID())
    val hooks = new Hooks
    @volatile var placement: Option[FilesPlacement] = None
    @volatile var escaped: Option[(PostgresTransferPreparation.RootBorrow, PostgresTransferRoot.RootInventory)] = None
    val real = new AtomicInteger(0)
    private val owners: Vector[String] = cfg.users.map(_.id).sorted.toVector
    /** The target as the command itself parses it from this world's configuration, with the product's own wait. */
    lazy val target: TransferCommandConfig.Target = spec("run").target

    def pinJson(p: RootBinding): Json = Json.obj("version" -> Json.fromInt(p.version), "archive" -> Json.fromString(p.archive.toString),
      "nonce" -> Json.fromString(p.nonce.toString), "device" -> Json.fromLong(p.device), "inode" -> Json.fromLong(p.inode))
    def jsonWith(pinned: RootBinding = pin, database: String = mongo.db.endpoint.database, indexing: Option[Boolean] = None): Json = {
      val place = Json.obj("files" -> Json.obj("directory" -> Json.fromString(root.path.toString), "pin" -> pinJson(pinned)))
      val transfer = Json.obj("sourceArchive" -> Json.fromString(archive.toString), "scratchDirectory" -> Json.fromString(scratch.toString),
        "sourcePlacement" -> place, "targetPlacement" -> place)
      val named = Json.obj("url" -> Json.fromString(mongo.db.endpoint.uri), "database" -> Json.fromString(database))
      val base = TransferCommandTestInputs.put(TransferCommandTestInputs.put(TransferCommandTestInputs.settings(cfg, archive, scratch), "transfer", transfer), "mongodb", named)
      indexing.fold(base)(on => TransferCommandTestInputs.put(base, "indexing", Json.obj("defaultEnabled" -> Json.fromBoolean(on))))
    }
    def json: Json = jsonWith()
    def spec(mode: String): TransferCommandConfig.Spec =
      TransferCommandConfig.parse(TransferCommandConfig.arguments(TransferCommandTestInputs.invocation("config.json", mode, id)), json)
    /** The command's own authority over this deployment; derived from an Active source, so forced before a run retires it. */
    lazy val authority: Authority = run(TransferCommandBindings.source(spec("run"), TransferCommandBindings.select(spec("run"))).use(s => IO.pure(s.authority)))
    val checkScratch: Path => Path = p => TransferCommandBindings.checkedScratchWithin(work, p)

    /** The release of the whole history: only `mongoFiles`, the endpoint's own opener over the unchanged placement and loan. */
    val release: Release = Release(None, None, mongoFiles = Some(new FilesOpener {
      def open(t: TransferCommandConfig.Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] = {
        placement = Some(files)
        MongoCommandEndpoint.filesOpener.open(t, request, files).map { native =>
          real.incrementAndGet()
          new Native(native.observed, new Tap(native.importer, hooks))
        }
      }
    }))

    def invoke(args: List[String], file: Json = json, via: Release = release, on: DiskByteFixture.Root = root): Ran = {
      val path = work.resolve("config.json")
      Files.writeString(path, file.noSpaces)
      val out, err = ListBuffer.empty[String]
      val marks = ListBuffer.empty[(String, Long)]
      val begun = System.nanoTime()
      val code = run(TransferCommand.executeWith(List("migrate-store", path.toString) ++ args, via, IO.pure(false),
        line => IO { out.synchronized { out += line }; () },
        line => IO { err.synchronized { err += line; line.split(" phase=").lift(1).foreach(p => marks += (p -> System.nanoTime())) }; () },
        checkScratch, _ => on.location))
      Ran(code.code, out.toList, err.toList, marks.toList, begun, System.nanoTime())
    }
    def command(mode: String): Ran = invoke(List(mode, id.value.toString))

    // ---- PostgreSQL, read on newly acquired connections ----
    private def fresh[A](read: PostgresTransferFence => IO[A]): A =
      Using.resource(new Database(cfg, db.profiles))(d => run(read(new PostgresTransferFence(d, authority.bindings))))
    def sourceNow(): SourceStanding = fresh(_.standing)
    def rootNow(): (SourceStanding, Option[RootReceipt]) = fresh(_.rootStanding)
    def closed(): Option[LostTargetCancellation.Closed] = fresh(_.closedStanding(id))._2
    def pgRows(): Vector[String] = Using.resource(new Database(cfg, db.profiles)) { d =>
      d.transaction { c =>
        Sql.rows(c, "SELECT 'control ' || row_to_json(t)::text FROM ch_transfer_control t")(r => digest(r.getString(1))) ++
          Sql.rows(c, "SELECT 'closed ' || freeze_id::text || ' ' || receipt::text FROM ch_transfer_cancellations ORDER BY 1")(r => digest(r.getString(1)))
      }.toVector
    }
    def pgObjects(): Set[String] = Using.resource(new Database(cfg, db.profiles))(d =>
      d.transaction(c => Sql.rows(c, "SELECT encode(object_id,'hex') FROM ch_file_objects")(_.getString(1))).toSet)
    def pgFacts(): Facts = {
      val read = new PostgresAccountUnits(db).read(r => owners.map(u => (u, r.login(u), r.enabled(u), r.credential(u).map(digest))))
      val targets = db.transaction(c => Sql.rows(c, "SELECT owner,profile,epoch FROM ch_owner_targets")(r => (r.getString(1), r.getString(2), r.getLong(3)))).toVector.sorted
      val epochs = new PostgresEpochs(db)
      Facts(read, targets, epochs.security(), epochs.indexing())
    }
    def pgMutations(): OwnerMutations = new PostgresOwnerMutations(new PostgresAccountUnits(db))
    def pgSpace(): Vector[EmbeddingSpaceChange.Record] = db.transaction(c =>
      Sql.rows(c, s"SELECT ${EmbeddingSpaceChange.Record.columns} FROM ch_embedding_space_changes ORDER BY id")(EmbeddingSpaceChange.Record.read)).toVector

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
    def writerOpened(): Try[Unit] = Try(run(PostgresFileWrites.openSource(root.location, pin, db, inputs.binding.copy(placement = Placement.Files(pin))).use(_ => IO.unit)))

    /** The history, written through the source's own door and asked through the same door before the freeze; the lease is closed when
      * this returns: a session of two revisions (an ingest and its append), its twin of equal content and another owner's session. */
    def history(): (Seeded, Vector[Answer]) = source { (archive, _) =>
      val identity1 = UploadFixtures.source()
      val r1 = archive.ingest("a", UploadFixtures.request(identity1, 0, c1))
      val r2 = archive.ingest("a", UploadFixtures.request(identity1, 1, c2))
      assertEquals((r2.sessionId, r2.revision), (r1.sessionId, 2))
      val twinRequest = UploadFixtures.request(UploadFixtures.source(), 0, c1)
      val twin = archive.ingest("a", twinRequest)
      val foreign = archive.ingest("b", UploadFixtures.request(UploadFixtures.source(), 0, cb)).sessionId
      // Sharing: a's group, b invited and accepted, c invited and left open. The members of a group read each other's sessions; c reads neither
      // and sees one open invitation.
      val group = UUID.randomUUID(); val invitation = UUID.randomUUID()
      pgMutations().mutate("a") { u => u.created(group, "files rehearsal"); u.invited(invitation, group, "b"); u.invited(UUID.randomUUID(), group, "c") }
      pgMutations().mutate("b")(_.accepted(invitation, group))
      val seeded = Seeded(r1.sessionId, identity1, twin.sessionId, foreign, UUID.randomUUID(), twinRequest, twin)
      seeded -> answers(archive, archive, pgMutations(), seeded)
    }

    // ---- MongoDB, read on newly acquired connections ----
    def nativeImage(): Image = {
      val inventory = MongoInventory.read(mongo.db.endpoint, MongoLimits.production)
      val shapes = inventory.objects.map(o => s"${o.name}|${o.kind}|${o.options}|${o.indexes}|${o.hasDocuments}|${o.uuid}").sorted
      Image(digest(shapes.mkString("\n")), digest(inventory.headRows.mkString("\n")),
        inventory.objects.filter(_.kind == "collection").map(o => o.name -> digest(mongo.db.rows(o.name).map(_.toString).mkString("\n"))).toMap)
    }
    def snapshot(): Snap = Snap(listing(root.path), pgRows(), nativeImage())
    def request(frozen: Option[Frozen]): NativeRequest = new NativeRequest(authority, archive, id, frozen, Bounds.Production)
    def targetNow(frozen: Option[Frozen] = None): TargetStanding =
      run(MongoCommandEndpoint.filesOpener.open(target, request(frozen), new FilesPlacement(pin, NoLoan)).use(n => IO.pure(n.observed.standing)))
    /** A freshly opened importer of the target (its standing is observed with no loan), for the reads a case makes of it. */
    def importer[A](frozen: Option[Frozen])(use: StoreImport => IO[A]): A =
      run(MongoCommandEndpoint.filesOpener.open(target, request(frozen), new FilesPlacement(pin, NoLoan)).use(n => use(n.importer)))
    def objectRows(): Vector[(ObjectId, UUID)] = mongo.db.store(ServerSuite.Limits).read { r =>
      Objects.in(r).all(Query.all).map(raw => MongoExtentRows.obj(pin, raw)).map(o => o.id -> o.source)
    }
    def head: Long = mongo.db.store(ServerSuite.Limits).read(_.head)
    /** A head moved by an ordinary write of a new collection, through the fixture's own store. */
    def move(): Unit = mongo.db.store(ServerSuite.Limits).write(_.in("after_serving").put(Doc("_id" -> Doc.text(UUID.randomUUID().toString))))
    def mongoFacts(storage: MongoStorage): Facts = {
      val read = storage.accounts.read(r => owners.map(u => (u, r.login(u), r.enabled(u), r.credential(u).map(digest))))
      val targets = mongo.db.store(ServerSuite.Limits).read(Targets.all).toVector.map((owner, t) => (owner, t.profile, t.epoch)).sorted
      Facts(read, targets, storage.security(), storage.indexing())
    }
    def plainHandle(): MongoStorage = new MongoStorage(mongo.db.store(ServerSuite.Limits), cfg, IndexProfileCatalog.current(cfg), Limits.production, UnitSeam.none)
    /** The adoption of the embedding manifest that each store holds (the instant of its adoption is the store's own). */
    def pgAdoption() = db.transaction(EmbeddingLedger.saved).map(a => (a.manifest, a.source))
    def mongoAdoption() = run(launch().waited.use(identity)).saved.map(a => (a.manifest, a.source))
    def mongoSpace(): Vector[EmbeddingSpaceChange.Record] = mongo.db.store(ServerSuite.Limits).read(SpaceChanges.all).toVector

    // ---- the serving of the inherited directory: the dark entrance with the operator's own pin ----
    def launch(selected: RootBinding = pin): StoreLaunch =
      MongoSelectedStore.launchImportedFilesAt(NativeStoreSettings.Mongo(mongo.db.endpoint, 30.seconds, NativeStoreSettings.Placement.OnDisk(root.path)), root.location, selected,
        Bounds.Production, (store, endpoint, deployment, bounds) => MongoTransfer.overFiles(store, endpoint, deployment, bounds, selected))
    def serving[A](launch: StoreLaunch)(body: MongoSelectedStore => A): A = {
      val observed = run(launch.waited.use(identity))
      val resolution = EmbeddingResolution.declared(cfg, observed.saved)
      run(observed.resolve(resolution).serving(cfg, EmbeddingIdentity.declared(resolution, _ => ())).start
        .use(started => IO.blocking(body(started.value.asInstanceOf[MongoSelectedStore]))))
    }
    /** The code of the typed refusal of a start, wherever in the entrance it comes. */
    def startRefusal(selected: RootBinding = pin): Option[String] = Try(serving(launch(selected))(_ => ())) match {
      case Success(_) => None
      case Failure(e) => Iterator.iterate[Throwable](e)(_.getCause).takeWhile(_ != null).collectFirst { case d: DomainError => d.code }.orElse(Some("untyped"))
    }

    // ---- the boundaries ----
    /** A facet of the loan that outlived its callback reads nothing: every call is revoked. */
    def revoked(): Unit = {
      val (borrow, facet) = escaped.getOrElse(fail("the command's loan lent nothing inside the runner's exclusion"))
      def refused(what: String)(attempt: => Any): Unit = Try(attempt) match {
        case Failure(t: TransferFailure) => assertEquals(t.code, Refusal.RootAuthority, what)
        case other => fail(s"$what: expected RootAuthority, got $other")
      }
      refused("shards")(facet.shards())
      refused("page")(facet.page(Shard(0), None, 1))
      refused("read")(borrow.root.bytes.read(ObjectId(0, 0), 0, 1))
      assertEquals(refusalOf(Try(run(borrow.requireUnchanged))), Some(Refusal.RootAuthority), "requireUnchanged")
      val outside = placement.getOrElse(fail("no placement was handed to the opener"))
      assertEquals(refusalOf(Try(run(outside.loan.borrowing((_, _) => IO.unit)))), Some(Refusal.RootAuthority), "borrowing after the run")
      assertEquals(refusalOf(Try(run(outside.loan.reading(Bounds.Production)(_ => IO.unit)))), Some(Refusal.RootAuthority), "reading after the run")
    }
    /** The loan lent in the runner's exclusion is kept to be probed after its callback ended. */
    def escapeAtReserve(): Unit = hooks.afterReserve = IO.defer(placement.getOrElse(throw new AssertionError("no placement")).loan
      .borrowing((borrow, facet) => IO.pure((borrow, facet)))).attempt.flatMap(r => IO { escaped = r.toOption })

    def handleRefusals(): Unit = {
      val declaration = ArchiveDeclaration.of(cfg, IndexProfileCatalog.current(cfg))
      assertEquals(codeOf(plainHandle().start(declaration, _ => ())), Some("transfer-reserved"))
      assertEquals(codeOf(plainHandle().writing(_.in("ordinary").put(Doc("_id" -> Doc.text("refused"))))), Some("transfer-reserved"))
    }
    /** The decision as both databases hold it now, agreeing on reservation, root and verification, the heads in the order they were made. */
    def decision(): (Retirement, RootHandoff, Complete) = {
      val (retired, handoff) = rootNow() match {
        case (SourceStanding.Retired(r), Some(RootReceipt.Handoff(h))) => (r, h)
        case other => fail(s"expected a retired source with its hand-off, got $other")
      }
      val complete = targetNow() match {
        case TargetStanding.Complete(c) => c
        case other => fail(s"expected Complete, got $other")
      }
      assertEquals((complete.retirement, complete.verified, complete.handoff), (retired, retired.verified, Some(handoff)))
      assertEquals((handoff.root, retired.reservation.frozen.request.id), (pin, id))
      assert(retired.verified.readHead.generation < retired.verified.verifiedHead.generation && retired.verified.verifiedHead.generation < complete.head.generation,
        "the read, verified and completion heads are not in the order they were made")
      assert(retired.verified.readHead.token != retired.verified.verifiedHead.token, "the two heads carry one nonce")
      (retired, handoff, complete)
    }
    /** The hand-off in the directory: one new entry, the stamp named by the hand-off's digest, a hard link of the marker (same device and
      * inode, one link more); every other entry as it was. Answers the directory. */
    def stamped(before: Vector[Entry], retired: Retirement): Vector[Entry] = {
      val after = listing(root.path)
      val added = kept(before, after, "after the hand-off", markerLinks = 1L)
      assertEquals(added.map(_.name), Vector(".handoff-v1-" + RootAuthority.handoffDigest(pin, retired).hex))
      val marker = after.find(_.name == FileLayout.Marker).getOrElse(fail("the marker is gone"))
      assertEquals((added.head.dev, added.head.ino, added.head.links), (marker.dev, marker.ino, marker.links))
      after
    }
    /** After a transfer in flight or a hand-off: the directory has no writer. */
    def writerExcluded(code: Option[Refusal]): Unit = {
      val before = snapshot()
      val opened = writerOpened()
      assert(refusalOf(opened).nonEmpty, s"the source's writer was not refused by a typed refusal: $opened")
      code.foreach(c => assertEquals(refusalOf(opened), Some(c)))
      assertEquals(snapshot(), before)
    }
    /** An archive that a start of the inherited directory serves: its answers equal PostgreSQL's from before the freeze. */
    def inheritedEqual(served: MongoSelectedStore, expected: Vector[Answer], seeded: Seeded): Unit = {
      val found = answers(served.storage, served.storage.raws(1 << 20), served.storage.mutations, seeded)
      val d = differences(expected, found)
      assert(d.isEmpty, d.mkString("\n"))
    }
    /** The stored text of every revision that was written, read through the doors of the served archive. */
    def rawOf(served: MongoSelectedStore, session: UUID, revision: Int): List[String] =
      served.storage.raws(1 << 20).raw("a", session, Some(revision)).files.map(_.content)
  }

  /** The world: an owned PostgreSQL that registered an earlier space (the source's transition and return), the directory under the
    * owned MongoDB server's root (a real path that the production entrance can open) and a decoy directory that is nobody's. */
  def inWorld[A](mongo: MongoFixture, tweak: Config => Config = identity)(use: World => A): A = Pair.postgres { original =>
    val cfg = tweak(original)
    val away = cfg.copy(embedding = cfg.embedding.copy(revision = "files rehearsal away"))
    Pair.started(cfg)(_ => ())
    Pair.started(away)(_ => ())
    Pair.started(cfg) { db =>
      val base = Files.createDirectories(TransferCommandTestInputs.path.resolve("r7m").resolve("scratch"))
      val work = Files.createTempDirectory(base, "case-", privateMode)
      try MongoSelectedFixture.directory { parent =>
        val root = DiskByteFixture.Root(parent, Files.createDirectory(parent.resolve("root"), privateMode))
        val decoy = DiskByteFixture.Root(parent, Files.createDirectory(parent.resolve("decoy"), privateMode))
        softLog.synchronized(softLog.clear())
        try use(new World(mongo, cfg, db, work, parent, root, decoy)) catch {
          case e: SoftFailure => throw e
          case e: Throwable if NonFatal(e) && softLog.synchronized(softLog.nonEmpty) =>
            throw new AssertionError(s"${e.getClass.getName}: ${clip(e.getMessage)}\n  and the sections that failed before it:" + softLog.synchronized(softLog.mkString("\n  - ", "\n  - ", "")), e)
        }
      } finally deleteTree(work)
    }
  }

  /** Four attempts to resume with an input that is not the interrupted run's: a policy, a database and a pin of another root. Each is
    * refused by its code before the target is opened, and neither standing, the directory nor the target moves. */
  def wrongInputs(w: World, frozen: Frozen): Unit = {
    def refused(label: String, file: Json, code: Refusal): Unit = {
      val before = w.snapshot(); val opens = w.real.get
      val ran = w.invoke(List("resume", w.id.value.toString), file = file)
      assertEquals((ran.code, ran.refusal), (1, Some(code.toString)), s"$label: ${ran.text}")
      assertEquals(w.snapshot(), before, label)
      assertEquals(w.real.get, opens, label)
      assertEquals(w.sourceNow(), SourceStanding.Frozen(frozen): SourceStanding, label)
    }
    refused("another policy", w.jsonWith(indexing = Some(!w.cfg.indexingPolicy.defaultEnabled)), Refusal.Deployment)
    refused("another database", w.jsonWith(database = "replacement"), Refusal.TargetChanged)
    refused("another pin", w.jsonWith(pinned = RootBinding(w.pin.version, w.pin.archive, UUID.randomUUID(), w.pin.device, w.pin.inode)), Refusal.Placement)
  }

  /** The first FileExtent unit of a copy is the one whose reply a case loses. */
  def lostAtExtents(w: World, seen: AtomicReference[Option[JournalEntry]]): Unit = w.hooks.afterCommit = (unit, entry) => unit.expected.phase match {
    case Phase.Copy(Kind.FileExtent, _) if seen.get.isEmpty => IO(seen.set(Some(entry))) *> dropped
    case _ => IO.unit
  }

  // ---- the limit's history ------------------------------------------------------------------------------------------------

  /** Exactly `length` ASCII bytes of JSON lines of at most a mebibyte each, after `prefix`. */
  def padded(prefix: String, length: Long, index: Int): String = {
    val out = new java.lang.StringBuilder(length.toInt + 16)
    out.append(prefix)
    var remaining = length - prefix.length
    val line = 1 << 20
    var n = 0
    while (remaining > 0) {
      val size = if (remaining <= line) remaining.toInt else if (remaining - line < 9) line - 9 else line
      out.append("{\"p\":\"")
      var i = 0
      while (i < size - 9) { out.append(('a' + ((i + n * 7 + index) % 26)).toChar); i += 1 }
      out.append("\"}\n")
      remaining -= size; n += 1
    }
    out.toString
  }
  /** One revision of files of the given lengths, one object each when the source writes it whole. */
  def bigRequest(lengths: Vector[Long]): IngestRequest = {
    val head = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "a session of large files", 1)
    val files = lengths.zipWithIndex.map { (length, index) =>
      val content = padded(if (index == 0) head.raw else "", length, index)
      RawFile(s"file-$index.jsonl", Wire.hash(content), content)
    }
    UploadFixtures.request(UploadFixtures.source(), 0, head).copy(digest = Wire.hash(files.map(_.content).mkString), files = files.toList)
  }
  /** Four files whose lengths, one more for each, add up to `total` (none above the object limit). */
  def four(total: Long): Vector[Long] = Vector.fill(3)(MongoTransfer.FilesObjectBytes) :+ (total - 4L - 3L * MongoTransfer.FilesObjectBytes)
  def large(cfg: Config): Config = cfg.copy(maxBodyBytes = 400 * 1024 * 1024, maxFileBytes = 80L * 1024 * 1024)

  // ---- shared by the classes that challenge the join ----
  def frozenOf(w: World): Frozen = w.sourceNow() match { case SourceStanding.Frozen(f) => f; case other => fail(s"expected Frozen, got $other") }
  /** A real file in a shard that no object uses. */
  def plantStray(w: World): Path = {
    val used = objectsOf(listing(w.root.path)).map(e => Integer.parseInt(e.name.split('/')(1), 16)).toSet
    val shard = (0 to 255).find(!used(_)).get
    val path = DiskByteFixture.finalPath(w.root.path, ObjectId((shard.toLong << 56) | 1L, 7L))
    Files.createDirectories(path.getParent, privateMode)
    Files.write(path, Array.fill[Byte](5)(7))
    Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
    path
  }

  /** The stray is planted by a hook of the importer, once the runner holds the directory and before the target's admission reads it. */
  def strayAtAdmission(w: World): (() => Option[Path], () => Vector[Entry]) = {
    var stray = Option.empty[Path]
    var planted = Vector.empty[Entry]
    w.hooks.beforePreflight = IO.blocking { stray = Some(plantStray(w)); planted = listing(w.root.path) }
    (() => stray, () => planted)
  }
}

import PostgresToMongoFilesTransferRehearsal.{Answer, Entry, Image, Seeded, Snap, Soft, Steps, World, answers, bigRequest, c1, c2, c3, c4, cb, d3, differences, dropped, four, frozenOf, hex,
  idOf, inWorld, isObject, kept, large, listing, lostAtExtents, objectsOf, phasesOf, plantStray, privateMode, refusalOf, run, stampsOf, strayAtAdmission, timed, unexplained, wrongInputs}

/** The undisturbed run to Complete, the hand-off and its stamp, and then the completed import started through the dark entrance
  * `MongoSelectedStore.launchImportedFilesAt` over the fixture's own location of the directory and the reader of the production
  * entrance (`launchImportedFiles` walks the directory's ancestry from `/`, which the Nix build sandbox does not trust), with the
  * operator's own binding: the inherited files read byte for byte and compared with
  * what PostgreSQL answered before the freeze, a new upload, release, serving AGAIN, read and write through the second handle. */
final class PostgresToMongoFilesTransferCommandTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run: 185.6 s, 182.8 s and 168.0 s (host load 26 to 51).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 570.seconds

  test("the real command carries a file-placed archive to Complete; the hand-off stamp; the inherited directory is served, written, released and served again") {
    MongoFixture(mongo => timed("run") { inWorld(mongo) { w =>
      val soft = new Soft
      val (seeded, expected) = w.history()
      val facts = w.pgFacts(); val space = w.pgSpace(); val pgObjects = w.pgObjects(); val adoption = w.pgAdoption()
      // What makes every later equality distinguishing: positive answers and refusals, users with logins, an earlier space, owner targets.
      assert(expected.exists { case (label, Right(_)) => label.startsWith("raw"); case _ => false }, "PostgreSQL answered no raw file")
      assert(expected.exists { case (label, Left(_)) => label.startsWith("raw"); case _ => false }, "PostgreSQL refused no reader")
      def positive(label: String)(test: PartialFunction[Any, Boolean]): Unit =
        assert(expected.exists((l, a) => l == label && a.exists(v => test.applyOrElse(v, (_: Any) => false))), s"PostgreSQL's answer '$label' is not a nonempty positive one")
      positive(s"windows a/${seeded.s1}/2") { case Some((_, windows: Vector[?])) => windows.nonEmpty }
      positive(s"messages b/${seeded.s1}/head") { case m: chronicle.api.MessagesResult => m.messages.nonEmpty }
      positive(s"session a/${seeded.s3}/head") { case _: chronicle.api.SessionInfo => true }
      positive("statuses a") { case jobs: List[?] => jobs.nonEmpty }
      positive("groups c") { case g: GroupsResult => g.invitations.nonEmpty }
      positive("groups b") { case g: GroupsResult => g.groups.exists(_.members.size == 2) }
      assert(facts.users.exists(u => u._2.nonEmpty || u._4.nonEmpty), "no user of the source has a login or a credential")
      assert(facts.targets.nonEmpty && space.nonEmpty, "the source has no owner target or no earlier space")
      val zero = w.snapshot()
      assert(pgObjects.nonEmpty && pgObjects.subsetOf(objectsOf(zero.directory).map(idOf).toSet), "PostgreSQL's objects are not in the directory")
      assertEquals(stampsOf(zero.directory), Vector.empty[Entry])
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
      w.authority

      // Main.run with the shipped registry, for this configuration with a scratch directory that does not exist: MongoDB's Files slot
      // is passed and the scratch directory is refused (the next check in the command's order, with one answer on a host and in the
      // build sandbox), before the directory, the target or the freeze is reached.
      val transfer = w.json.hcursor.downField("transfer").focus.get.mapObject(_.add("scratchDirectory", Json.fromString(w.work.resolve("absent-scratch").toString)))
      val absent = Files.writeString(w.work.resolve("config-absent-scratch.json"), TransferCommandTestInputs.put(w.json, "transfer", transfer).noSpaces)
      val (exit, _, lines) = IdentityCases.command("migrate-store", absent.toString, "run", w.id.value.toString)
      assertEquals((exit, lines.exists(_.endsWith(" invalid member=transfer.scratchDirectory"))), (2, true), lines.mkString("\n"))
      assertEquals(w.snapshot(), zero)
      assertEquals(w.real.get, 0)

      // The real command, with the loan it hands the opener kept to be probed after its callback.
      w.escapeAtReserve()
      val done = w.command("run")
      assertEquals((done.code, done.refusal, done.out.size), (0, None, 1), done.text)
      assertEquals(phasesOf(done).filter(p => Steps.contains(p)).distinct, Steps)
      println(s"  run: ${done.timings}; longest importer calls: ${w.hooks.longestCalls}")
      soft.check("loan revoked after its callback and after the run")(w.revoked())
      val (retired, handoff, complete) = w.decision()
      assert(done.out.head.contains(retired.reservation.root.hex))
      val handed = w.stamped(zero.directory, retired)
      assertEquals(w.objectRows().map(_._1.hex).toSet, pgObjects)
      soft.check("authority facts of the completed target")(assertEquals(w.mongoFacts(w.plainHandle()), facts))
      soft.check("the earlier space history of the completed target")(assertEquals(w.mongoSpace(), space))
      soft.check("the source's writer is excluded")(w.writerExcluded(Some(Refusal.RootAuthority)))

      // A terminal retry opens no upload root: its configuration names a decoy directory that is nobody's, and it still tells the same decision.
      val mid = w.snapshot(); val decoyBefore = listing(w.decoy.path)
      val replay = w.invoke(List("resume", w.id.value.toString), on = w.decoy)
      assertEquals((replay.code, replay.out.size), (0, 1), replay.text)
      assertEquals(w.decision(), (retired, handoff, complete))
      assertEquals((w.snapshot(), listing(w.decoy.path)), (mid, decoyBefore))
      assertEquals(w.invoke(List("cancel", w.id.value.toString), on = w.decoy).refusal, Some(Refusal.WrongRetirement.toString))
      assertEquals(w.invoke(List("run", w.id.value.toString), on = w.decoy).refusal, Some(Refusal.SourceChanged.toString))
      assertEquals((w.snapshot(), listing(w.decoy.path)), (mid, decoyBefore))

      // The entrance given the operator's pin of another root: refused by its code, nothing of the directory or the target moves.
      soft.check("a wrong independent pin at the entrance")({
        val before = w.snapshot()
        assertEquals(w.startRefusal(RootBinding(w.pin.version, w.pin.archive, UUID.randomUUID(), w.pin.device, w.pin.inode)), Some("store-placement"))
        assertEquals(w.snapshot(), before)
      })

      // The first serving, through the entrance with the operator's own pin and a real path.
      var written = Option.empty[UUID]
      soft.needed("the first serving")(w.serving(w.launch()) { served =>
        soft.check("directory at admission")(assertEquals(listing(w.root.path), handed))
        soft.check("a second holder is refused while the lease is held")(assertEquals(w.startRefusal(), Some("store-busy")))
        soft.check("inherited answers, first serving")(w.inheritedEqual(served, expected, seeded))
        soft.check("authority facts, first serving")(assertEquals(w.mongoFacts(served.storage), facts))
        soft.check("earlier space, first serving")(assertEquals(w.mongoSpace(), space))
        soft.check("the adoption, first serving")(assertEquals(w.mongoAdoption(), adoption))
        soft.check("an ingest replayed on the target answers PostgreSQL's receipt")(assertEquals(served.storage.ingest("a", seeded.twinRequest), seeded.twinReceipt))
        val uploads = served.storage.uploads(w.cfg, UploadPolicy.production)
        val up = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, c4, None)).uploadId
        UploadFixtures.send(uploads, "a", up, UploadFixtures.part(0, c4))
        val receipt = uploads.commit("a", up)
        written = Some(receipt.sessionId)
        assertEquals(w.rawOf(served, receipt.sessionId, 1), List(c4.raw))
        soft.check("inherited bytes after the write")(assertEquals(w.rawOf(served, seeded.s1, 2), List(c2.raw)))
      })
      val session = written.getOrElse(fail("the first serving wrote nothing"))
      val afterFirst = listing(w.root.path)
      val born = kept(handed, afterFirst, "after the first serving")
      // The new files are tied to the write by a fresh read of the target's own object rows: exactly the ids that its rows gained.
      val rowsFirst = w.objectRows().map(_._1.hex).toSet
      assert(pgObjects.subsetOf(rowsFirst) && rowsFirst != pgObjects, "the first serving's write left no new object row")
      assertEquals(unexplained(born, rowsFirst -- pgObjects), None)
      assertEquals(w.decision(), (retired, handoff, complete))

      // Released: a second handle reads the inherited and the new bytes, then writes and reads once more (an append to an inherited revision).
      soft.needed("the second serving")(w.serving(w.launch()) { served =>
        soft.check("directory at the second admission")(assertEquals(listing(w.root.path), afterFirst))
        soft.check("inherited answers, second serving")(w.inheritedEqual(served, expected, seeded))
        soft.check("earlier space, second serving")(assertEquals(w.mongoSpace(), space))
        soft.check("authority facts, second serving")(assertEquals(w.mongoFacts(served.storage), facts))
        soft.check("the adoption, second serving")(assertEquals(w.mongoAdoption(), adoption))
        assertEquals(w.rawOf(served, session, 1), List(c4.raw))
        val uploads = served.storage.uploads(w.cfg, UploadPolicy.production)
        val up = uploads.open("a", UploadFixtures.declaration(seeded.identity1, 2, c3, Some(c2))).uploadId
        UploadFixtures.send(uploads, "a", up, UploadFixtures.part(0, d3))
        val receipt = uploads.commit("a", up)
        assertEquals((receipt.sessionId, receipt.revision), (seeded.s1, 3))
        assertEquals(w.rawOf(served, seeded.s1, 3), List(c3.raw))
        assertEquals(w.rawOf(served, seeded.s1, 2), List(c2.raw))
        assertEquals(w.rawOf(served, seeded.s1, 1), List(c1.raw))
      })
      val last = listing(w.root.path)
      val more = kept(afterFirst, last, "after the second serving")
      val rowsSecond = w.objectRows().map(_._1.hex).toSet
      assert(rowsFirst.subsetOf(rowsSecond) && rowsSecond != rowsFirst, "the second serving's write left no new object row")
      assertEquals(unexplained(more, rowsSecond -- rowsFirst), None)
      assertEquals(w.decision(), (retired, handoff, complete))
      soft.check("the source's writer stays excluded")(w.writerExcluded(Some(Refusal.RootAuthority)))
      soft.done()
    } })
  }
}

/** Two exact resumes: an interrupted copy (the reply of a real commit of the extents is lost) and an interrupted verification (the
  * readback stops before `verifyAt` commits), each torn down and resumed with the same UUID, deployment, bounds and a new loan; and a
  * lost reply of Complete replayed after a legitimate write to the target. */
final class PostgresToMongoFilesTransferResumeTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run: 239.6 s, 209.6 s, 199.9 s and 191.5 s (host load 26 to 51).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 720.seconds

  /** The resumed history ends where an undisturbed one does: the decision, the stamp, and the inheritance served as PostgreSQL answered. */
  private def finish(w: World, soft: Soft, zero: Snap, reservation: Reservation, expected: Vector[Answer], seeded: Seeded, pgObjects: Set[String]): Unit = {
    val (retired, _, _) = w.decision()
    assertEquals(retired.reservation, reservation)
    w.stamped(zero.directory, retired)
    assertEquals(w.objectRows().map(_._1.hex).toSet, pgObjects)
    soft.check("the source's writer is excluded")(w.writerExcluded(Some(Refusal.RootAuthority)))
    soft.check("inherited answers after the resume")(w.serving(w.launch())(served => w.inheritedEqual(served, expected, seeded)))
  }

  test("a lost reply of a real copy commit: the exact resume continues the committed prefix, and a wrong policy, database or pin advances nothing") {
    MongoFixture(mongo => timed("copy") { inWorld(mongo) { w =>
      val soft = new Soft
      val (seeded, expected) = w.history()
      val pgObjects = w.pgObjects()
      val zero = w.snapshot()
      w.authority
      val lost = new AtomicReference[Option[JournalEntry]](None)
      lostAtExtents(w, lost)
      val first = w.command("run")
      assertEquals((first.code, first.refusal, first.out), (1, None, Nil), first.text)
      assert(first.err.exists(_.contains("status=unknown")), first.text)
      val seen = lost.get.getOrElse(fail("no commit of the extents was made"))
      println(s"  first invocation: ${first.timings}")

      // Torn down. The target stands where the lost reply's commit left it: the entry of that sequence is the stored one.
      val frozen = w.sourceNow() match { case SourceStanding.Frozen(f) => f; case other => fail(s"expected Frozen, got $other") }
      val (reservation, progress) = w.targetNow(Some(frozen)) match { case TargetStanding.Reserved(r, p) => (r, p); case other => fail(s"expected Reserved, got $other") }
      assertEquals((reservation, progress), (seen.reservation, seen.next))
      val entries = (0L to seen.expected.sequence.value).toList
      val prefix = w.importer(Some(frozen))(n => entries.foldLeft(IO.pure(Vector.empty[Option[JournalEntry]]))((all, i) => all.flatMap(v => n.committed(reservation, Sequence(i)).map(v :+ _))))
      assertEquals(prefix.last, Some(seen))
      assert(prefix.forall(_.nonEmpty), "a committed unit of the prefix is not stored")
      val atCut = w.snapshot()
      assertEquals(atCut.directory, zero.directory)
      assertEquals(w.rootNow()._2, None)
      w.writerExcluded(None)
      w.handleRefusals()
      assertEquals(w.snapshot(), atCut)
      wrongInputs(w, frozen)

      // The exact resume: same UUID, deployment, bounds and a re-created loan; it does not freeze or reserve again.
      w.hooks.reset()
      val done = w.command("resume")
      assertEquals((done.code, done.refusal, done.out.size), (0, None, 1), done.text)
      assert(!phasesOf(done).exists(Set("Freeze", "Reserve")), phasesOf(done).toString)
      println(s"  resume: ${done.timings}")
      val after = w.importer(Some(frozen))(n => entries.foldLeft(IO.pure(Vector.empty[Option[JournalEntry]]))((all, i) => all.flatMap(v => n.committed(reservation, Sequence(i)).map(v :+ _))))
      assertEquals(after, prefix)
      finish(w, soft, zero, reservation, expected, seeded, pgObjects)
      soft.done()
    } })
  }

  test("a readback stopped before verifyAt commits: no Verified and no retirement; the resume redoes the whole verification") {
    MongoFixture(mongo => timed("verification") { inWorld(mongo) { w =>
      val soft = new Soft
      val (seeded, expected) = w.history()
      val pgObjects = w.pgObjects()
      val zero = w.snapshot()
      w.authority
      val pages = ListBuffer.empty[Kind]
      val armed = new AtomicBoolean(true)
      var ready = Option.empty[Image]
      w.hooks.afterFill = entry => if (entry.next.phase == Phase.Ready) IO.blocking { ready = Some(w.nativeImage()) } else IO.unit
      w.hooks.readbackPage = kind => IO(pages.synchronized { pages += kind; () }) *> (if (kind == Kind.FileExtent && armed.getAndSet(false)) dropped else IO.unit)
      val first = w.command("run")
      assertEquals((first.code, first.refusal, first.out), (1, None, Nil), first.text)
      assert(first.err.exists(_.contains("status=unknown")), first.text)
      val firstPages = pages.synchronized(pages.toVector)
      assert(firstPages.nonEmpty && firstPages.last == Kind.FileExtent, s"the readback did not reach the extents: $firstPages")
      println(s"  first invocation: ${first.timings}")

      val frozen = w.sourceNow() match { case SourceStanding.Frozen(f) => f; case other => fail(s"expected Frozen, got $other") }
      val (reservation, progress) = w.targetNow(Some(frozen)) match {
        case TargetStanding.Reserved(r, p) => (r, p)
        case other => fail(s"the interrupted readback left $other, not a Reserved target at Ready")
      }
      assertEquals(progress.phase, Phase.Ready: Phase)
      val atCut = w.snapshot()
      assertEquals(atCut.directory, zero.directory)
      assertEquals(Some(atCut.native), ready)
      assertEquals(w.rootNow()._2, None)
      w.writerExcluded(None)
      w.handleRefusals()
      assertEquals(w.snapshot(), atCut)
      wrongInputs(w, frozen)

      w.hooks.reset()
      pages.synchronized(pages.clear())
      w.hooks.readbackPage = kind => IO(pages.synchronized { pages += kind; () })
      val done = w.command("resume")
      assertEquals((done.code, done.refusal, done.out.size), (0, None, 1), done.text)
      assert(!phasesOf(done).exists(Set("Freeze", "Reserve", "Copy")), phasesOf(done).toString)
      println(s"  resume: ${done.timings}")
      // The verification is redone from its start: the pages it reads begin as the interrupted one's did and go on.
      val again = pages.synchronized(pages.toVector)
      assertEquals(again.take(firstPages.size), firstPages)
      assert(again.size >= firstPages.size)
      finish(w, soft, zero, reservation, expected, seeded, pgObjects)
      soft.done()
    } })
  }

}

/** A lost reply of Complete, replayed after a legitimate write to the target (a class of its own: the resumes above take most of ten minutes). */
final class PostgresToMongoFilesTransferLostCompleteTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run: 183.3 s, 162.6 s and 158.7 s (host load 26 to 51).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 555.seconds

  test("a lost reply of Complete: the replay tells the same decision after a legitimate write to the target, opens no upload root, and cancel cannot thaw the retired source") {
    MongoFixture(mongo => timed("lost complete") { inWorld(mongo) { w =>
      val soft = new Soft
      val (seeded, expected) = w.history()
      val facts = w.pgFacts(); val pgObjects = w.pgObjects()
      val zero = w.snapshot()
      w.authority
      w.hooks.afterComplete = dropped
      val lostRun = w.command("run")
      assertEquals((lostRun.code, lostRun.refusal, lostRun.out), (1, None, Nil), lostRun.text)
      assert(lostRun.err.exists(_.contains("status=unknown")), lostRun.text)
      w.hooks.reset()

      // Independently: the source is Retired with its hand-off and the target Complete, though the command reported neither.
      val (retired, handoff, complete) = w.decision()
      val handed = w.stamped(zero.directory, retired)
      soft.check("authority facts of the completed target")(assertEquals(w.mongoFacts(w.plainHandle()), facts))
      val completed = w.head

      // A legitimate write to the target, through the dark entrance.
      var session = Option.empty[UUID]
      soft.needed("the serving write")(w.serving(w.launch()) { served =>
        soft.check("inherited answers")(w.inheritedEqual(served, expected, seeded))
        val uploads = served.storage.uploads(w.cfg, UploadPolicy.production)
        val up = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, c4, None)).uploadId
        UploadFixtures.send(uploads, "a", up, UploadFixtures.part(0, c4))
        session = Some(uploads.commit("a", up).sessionId)
        assertEquals(w.rawOf(served, session.get, 1), List(c4.raw))
      })
      val serving = w.head
      assert(serving != completed, "the serving write did not advance the head")
      val mid = w.snapshot(); val decoyBefore = listing(w.decoy.path)
      val gained = w.objectRows().map(_._1.hex).toSet -- pgObjects
      assert(gained.nonEmpty, "the serving write left no new object row")
      assertEquals(unexplained(kept(handed, mid.directory, "after the serving write"), gained), None)

      // The retry tells the original decision, whatever the rows say today, and opens no upload root (a decoy is what it is given).
      val replay = w.invoke(List("resume", w.id.value.toString), on = w.decoy)
      assertEquals((replay.code, replay.refusal, replay.out.size), (0, None, 1), replay.text)
      assertEquals(w.decision(), (retired, handoff, complete))
      assertEquals((w.snapshot(), listing(w.decoy.path), w.head), (mid, decoyBefore, serving))
      assertEquals(w.invoke(List("cancel", w.id.value.toString), on = w.decoy).refusal, Some(Refusal.WrongRetirement.toString))
      assertEquals(w.invoke(List("run", w.id.value.toString), on = w.decoy).refusal, Some(Refusal.SourceChanged.toString))
      assertEquals(w.rootNow(), (SourceStanding.Retired(retired), Some(RootReceipt.Handoff(handoff))): (SourceStanding, Option[RootReceipt]))
      assertEquals((w.snapshot(), listing(w.decoy.path), w.head), (mid, decoyBefore, serving))
      soft.check("the write and the inheritance after the replay")(w.serving(w.launch()) { served =>
        assertEquals(w.rawOf(served, session.get, 1), List(c4.raw))
        w.inheritedEqual(served, expected, seeded)
      })
      soft.done()
    } })
  }
}

/** A cancel before retirement: the exact Disabled and its negative against PostgreSQL's closed cancellation and reclaim, the source Active
  * with no live root receipt and no stamp, the replay that thaws and erases nothing again, the directory PostgreSQL's to serve and write
  * again, and the refusal of every entrance of the target that is left. */
final class PostgresToMongoFilesTransferCancelTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run: 144.0 s, 119.6 s and 118.3 s (host load 26 to 51).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 435.seconds

  test("an ordinary cancel of an import that stands Ready: Disabled and the closed reclaim agree, the source is Active and serves again; the target's entrances are refused") {
    MongoFixture(mongo => timed("cancel") { inWorld(mongo) { w =>
      val soft = new Soft
      val (seeded, expected) = w.history()
      val zero = w.snapshot()
      w.authority
      w.hooks.afterFill = entry => if (entry.next.phase == Phase.Ready) dropped else IO.unit
      val cut = w.command("run")
      assertEquals((cut.code, cut.refusal), (1, None), cut.text)
      w.hooks.reset()
      val frozen = w.sourceNow() match { case SourceStanding.Frozen(f) => f; case other => fail(s"expected Frozen, got $other") }
      assert(w.targetNow(Some(frozen)).isInstanceOf[TargetStanding.Reserved])
      val atCut = w.snapshot()
      assertEquals(atCut.directory, zero.directory)

      // The ordinary cancel reaches the target and wins.
      val cancelled = w.command("cancel")
      assertEquals((cancelled.code, cancelled.refusal, cancelled.out.size), (0, None, 1), cancelled.text)
      assert(cancelled.out.head.contains("cancelled source=active target=disabled"), cancelled.text)
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
      assertEquals(w.rootNow(), (SourceStanding.Active(w.archive), None): (SourceStanding, Option[RootReceipt]))
      val evidence = w.closed() match {
        case Some(LostTargetCancellation.Closed.Ordinary(e)) => e
        case other => fail(s"not an ordinary closed cancellation: $other")
      }
      assertEquals(evidence.negative.cancelling.frozen, frozen)
      val reclaim = evidence.reclaim.getOrElse(fail("a Files cancellation without its archived reclaim"))
      assertEquals((reclaim.root, reclaim.disabled, reclaim.cancelling), (w.pin, evidence.negative.disabled, evidence.negative.cancelling))
      val (standing, negative) = w.importer(Some(frozen))(n => n.standing(Some(w.id)).flatMap(s => n.negativeDecision(w.id).map(s -> _)))
      assertEquals(negative, Some(evidence.negative))
      assertEquals(standing, TargetStanding.Disabled(evidence.negative.disabled): TargetStanding)
      assertEquals(stampsOf(listing(w.root.path)), Vector.empty[Entry])
      assertEquals(w.snapshot().directory, zero.directory)

      // The replay thaws and erases nothing again: PostgreSQL's rows, the directory and the target are exactly as they were.
      val settled = w.snapshot()
      val replay = w.command("cancel")
      assertEquals((replay.code, replay.refusal, replay.out.size), (0, None, 1), replay.text)
      assertEquals(w.closed(), Some(LostTargetCancellation.Closed.Ordinary(evidence)): Option[LostTargetCancellation.Closed])
      assertEquals(w.snapshot(), settled)
      assertEquals(w.invoke(List("run", w.id.value.toString)).refusal, Some(Refusal.SourceChanged.toString))
      assertEquals(w.invoke(List("resume", w.id.value.toString)).refusal, Some(Refusal.SourceChanged.toString))
      assertEquals(w.snapshot(), settled)

      val pgBefore = w.pgObjects()
      // The directory is PostgreSQL's: a fresh serving resource reads what it answered before the freeze and writes more.
      var wrote = Option.empty[UUID]
      w.source { (archive, uploads) =>
        soft.check("PostgreSQL's answers after the cancellation")({
          val d = differences(expected, answers(archive, archive, w.pgMutations(), seeded))
          assert(d.isEmpty, d.mkString("\n"))
        })
        val up = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, c4, None)).uploadId
        UploadFixtures.send(uploads, "a", up, UploadFixtures.part(0, c4))
        wrote = Some(uploads.commit("a", up).sessionId)
        assertEquals(archive.raw("a", wrote.get, Some(1)).files.map(_.content), List(c4.raw))
        val more = archive.ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, cb)).sessionId
        assertEquals(archive.raw("a", more, Some(1)).files.map(_.content), List(cb.raw))
      }
      val served = listing(w.root.path)
      val born = kept(zero.directory, served, "after PostgreSQL served")
      val pgGained = w.pgObjects() -- pgBefore
      assert(pgBefore.subsetOf(w.pgObjects()) && pgGained.nonEmpty, "PostgreSQL's writes left no new object row")
      assertEquals(unexplained(born, pgGained), None)
      assertEquals(stampsOf(served), Vector.empty[Entry])

      // With the lease released and the root free, the target's entrances are refused and nothing moves anywhere.
      val before = w.snapshot()
      def unchanged(entrance: String): Unit = {
        assertEquals(w.snapshot(), before, entrance)
        assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding, entrance)
      }
      val delivered = new AtomicBoolean(false)
      val successor = Try(run(MongoSuccessorRoot.resource(w.mongo.db.endpoint, ServerSuite.Limits, w.root.location, w.pin).use(_ => IO { delivered.set(true) })))
      // A Disabled target is told as such (a Reserved or Verified one, `NotReady`, as PostgresToMongoLostFilesRootTest has it).
      assertEquals(refusalOf(successor), Some(Refusal.Disabled), successor.toString)
      assert(!delivered.get, "the successor's opener delivered the directory")
      unchanged("the successor opener")
      assertEquals(w.startRefusal(), Some("transfer-reserved"))
      unchanged("the imported start")
      w.handleRefusals()
      unchanged("a handle that never started")
      // PostgreSQL serves once more and reads everything it wrote.
      w.source { (archive, _) => assertEquals(archive.raw("a", wrote.get, Some(1)).files.map(_.content), List(c4.raw)) }
      assertEquals(kept(served, listing(w.root.path), "after PostgreSQL served again"), Vector.empty[Entry])
      assertEquals(w.pgObjects(), pgBefore ++ pgGained)
      soft.done()
    } })
  }
}

/** The challenges of the join, by the real command: equal-content extent ids swapped in the target's stored form, an unowned object of
  * the directory (with Archive rows and without any), a head moved before and after `verifyAt`. */
final class PostgresToMongoFilesTransferRefusalTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run: 172.1 s and 170.4 s (host load 26 to 51).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 525.seconds

  test("equal-content objects of two sessions swapped after promotion pass every byte check: ManifestMismatch at FileExtent, the source stays Frozen, no stamp") {
    MongoFixture(mongo => timed("swap") { inWorld(mongo) { w =>
      w.history()
      val zero = w.snapshot()
      w.authority
      val equal = objectsOf(zero.directory).filter(_.digest == hex(MessageDigest.getInstance("SHA-256").digest(c1.raw.getBytes(UTF_8)))).map(idOf)
      assertEquals(equal.size, 2, "the two sessions' equal-content objects")
      var expectedRows = Vector.empty[(ObjectId, UUID)]
      var planted = Vector.empty[(ObjectId, UUID)]
      // The plant is made when the last fill unit returned; the SAME run's readback, a moment later, finds it.
      w.hooks.afterFill = entry => if (entry.next.phase != Phase.Ready) IO.unit else IO.blocking {
        val store = w.mongo.db.store(ServerSuite.Limits)
        val Vector((a, from), (b, other)) = w.objectRows().filter(o => equal.contains(o._1.hex)).sortBy(_._2.toString): @unchecked
        val (x, y) = store.read { r => (MongoExtentRows.obj(w.pin, Objects.in(r).get(a.hex).get), MongoExtentRows.obj(w.pin, Objects.in(r).get(b.hex).get)) }
        store.write { write =>
          Objects.in(write).delete(a.hex); Objects.in(write).delete(b.hex)
          Objects.in(write).insert(MongoExtentRows.obj(w.pin, x.copy(id = b)))
          Objects.in(write).insert(MongoExtentRows.obj(w.pin, y.copy(id = a)))
        }
        expectedRows = Vector(b -> from, a -> other)
        planted = w.objectRows().filter(o => equal.contains(o._1.hex)).sortBy(_._2.toString)
      }
      val ran = w.command("run")
      assertEquals(planted, expectedRows) // read back from the store before the product read it
      assert(planted.nonEmpty, "the plant was not made")
      assertEquals((ran.code, ran.refusal, ran.kind), (1, Some(Refusal.ManifestMismatch.toString), Some(Kind.FileExtent.toString)), ran.text)
      println(s"  swap: refused at phase ${ran.phase}")
      val frozen = frozenOf(w)
      assertEquals((w.rootNow()._2, stampsOf(listing(w.root.path))), (None, Vector.empty[Entry]))
      assertEquals(w.snapshot().directory, zero.directory)
      // The damaged reservation is not reopened: the target's own checked reopen refuses it, by its code.
      assertEquals(refusalOf(Try(w.targetNow(Some(frozen)))), Some(Refusal.TargetChanged))
    } })
  }

  test("an unowned object planted before the command is refused by the command's first look at the directory: RootAuthority at Inspect, nothing is frozen, the object survives") {
    MongoFixture(mongo => timed("stray before the command") { inWorld(mongo) { w =>
      w.history()
      w.authority
      val stray = plantStray(w)
      val planted = w.snapshot()
      assert(Files.exists(stray)) // read back
      val ran = w.command("run")
      println(s"  stray before the command: exit ${ran.code}, code ${ran.refusal}, phase ${ran.phase}")
      assertEquals((ran.code, ran.refusal, ran.phase), (1, Some(Refusal.RootAuthority.toString), Some("Inspect")), ran.text)
      // The directory and PostgreSQL's rows are as they were (the target's opening installed its genesis, as every opening does).
      val after = w.snapshot()
      assertEquals((after.directory, after.pg), (planted.directory, planted.pg))
      assertEquals(w.sourceNow(), SourceStanding.Active(w.archive): SourceStanding)
      assertEquals(Files.readAllBytes(stray).toVector, Vector.fill[Byte](5)(7))
    } })
  }

  test("an unowned object in an unused shard is vetoed at the admission: UnnamedErasePending at FileExtent, it survives intact, the source stays Frozen") {
    MongoFixture(mongo => timed("stray at the admission") { inWorld(mongo) { w =>
      w.history()
      w.authority
      val (stray, planted) = strayAtAdmission(w)
      val ran = w.command("run")
      println(s"  stray at the admission: exit ${ran.code}, code ${ran.refusal}, phase ${ran.phase}")
      assert(stray().exists(Files.exists(_)), "the plant is not in the directory") // read back
      assertEquals((ran.code, ran.refusal, ran.kind, ran.phase), (1, Some(Refusal.UnnamedErasePending.toString), Some(Kind.FileExtent.toString), Some("Preflight")), ran.text)
      assertEquals(w.snapshot().directory, planted()) // not unlinked, not rewritten, nothing authorized or added
      assertEquals(Files.readAllBytes(stray().get).toVector, Vector.fill[Byte](5)(7))
      val frozen = frozenOf(w)
      assert(w.targetNow(Some(frozen)).isInstanceOf[TargetStanding.Empty], "the vetoed admission reserved the target")
      assertEquals((w.rootNow()._2, stampsOf(listing(w.root.path))), (None, Vector.empty[Entry]))
      // The resume meets the same veto and still erases nothing.
      w.hooks.reset()
      val again = w.command("resume")
      assertEquals((again.code, again.refusal), (1, Some(Refusal.UnnamedErasePending.toString)), again.text)
      assertEquals(w.snapshot().directory, planted())
    } })
  }

}

/** The unowned object of an archive without a row of the Archive family, and a head moved before and after `verifyAt` (a class of its own: the
  * challenges above take most of ten minutes). */
final class PostgresToMongoFilesTransferRefusalLateTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run: 284.5 s and 280.2 s (host load 26 to 51).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 855.seconds

  test("an unowned object met at the admission of a directory whose archive has no row of the Archive family: refused as well, or the missed inventory is told") {
    MongoFixture(mongo => timed("stray at the admission, no archive rows") { inWorld(mongo) { w =>
      w.authority
      val (stray, planted) = strayAtAdmission(w)
      val ran = w.command("run")
      println(s"  empty archive with a stray at the admission: exit ${ran.code}, code ${ran.refusal}, phase ${ran.phase}; the target then stands ${Try(w.targetNow(Some(frozenOf(w)))).map(_.getClass.getSimpleName)}")
      assert(stray().exists(Files.exists(_)), "the plant is not in the directory") // read back
      assertEquals((ran.code, ran.refusal, ran.kind), (1, Some(Refusal.UnnamedErasePending.toString), Some(Kind.FileExtent.toString)), ran.text)
      assertEquals(w.snapshot().directory, planted())
      assertEquals(w.rootNow()._2, None)
    } })
  }

  test("a head moved before verifyAt, and after it: TargetChanged, the source stays Frozen, no hand-off is written; after verifyAt the moved head is not reopened") {
    MongoFixture(mongo => timed("moved head, before verifyAt") { inWorld(mongo) { w =>
      w.history()
      val zero = w.snapshot()
      w.authority
      w.hooks.beforeVerify = IO.blocking(w.move())
      val ran = w.command("run")
      assertEquals((ran.code, ran.refusal), (1, Some(Refusal.TargetChanged.toString)), ran.text)
      val frozen = frozenOf(w)
      assertEquals((w.rootNow()._2, stampsOf(listing(w.root.path))), (None, Vector.empty[Entry]))
      assertEquals(w.snapshot().directory, zero.directory)
      w.hooks.reset()
      val resumed = w.command("resume")
      println(s"  resume after a head moved before verifyAt: exit ${resumed.code}, code ${resumed.refusal}, phase ${resumed.phase}")
    } })
    MongoFixture(mongo => timed("moved head, after verifyAt") { inWorld(mongo) { w =>
      w.history()
      val zero = w.snapshot()
      w.authority
      w.hooks.afterVerify = IO.blocking(w.move())
      val ran = w.command("run")
      assertEquals((ran.code, ran.refusal), (1, Some(Refusal.TargetChanged.toString)), ran.text)
      val frozen = frozenOf(w)
      assertEquals((w.rootNow()._2, stampsOf(listing(w.root.path))), (None, Vector.empty[Entry]))
      assertEquals(w.snapshot().directory, zero.directory)
      w.hooks.reset()
      assertEquals(w.command("resume").refusal, Some(Refusal.TargetChanged.toString))
      assertEquals(w.sourceNow(), SourceStanding.Frozen(frozen): SourceStanding)
    } })
  }
}

/** The measured limits of the real loan: one origin of exactly the stated 256 MiB charged, an object of exactly 64 MiB, and one byte over
  * each. The bytes are generated deterministically; each case's directory is removed with its world. */
final class PostgresToMongoFilesTransferLimitTest extends munit.FunSuite {
  // Measured on 15 Dec 2026, largest completed case time a run: 306.8 s, 301.8 s and 286.2 s (host load 26 to 51).
  // The limit is three times the largest, rounded up to 15 s.
  override val munitTimeout: Duration = 930.seconds

  private def seededWith(w: World, lengths: Vector[Long]): Unit = w.source { (archive, _) => archive.ingest("a", bigRequest(lengths)); () }

  test("one origin of exactly the stated bytes is admitted, copied, read back, verified and handed over by the real command; the times are reported") {
    MongoFixture(mongo => timed("origin at the limit") { inWorld(mongo, large) { w =>
      seededWith(w, four(MongoTransfer.FilesPhysicalBytes))
      val pgObjects = w.pgObjects()
      assertEquals(pgObjects.size, 4)
      val zero = w.snapshot()
      w.authority
      val done = w.command("run")
      println(s"  origin of ${MongoTransfer.FilesPhysicalBytes} bytes (4 files of one object each): exit ${done.code}, ${done.timings}; longest importer calls: ${w.hooks.longestCalls}")
      assertEquals((done.code, done.refusal, done.out.size), (0, None, 1), done.text)
      val (retired, _, _) = w.decision()
      w.stamped(zero.directory, retired)
      assertEquals(w.objectRows().map(_._1.hex).toSet, pgObjects)
    } })
  }

  test("one byte over the stated origin is refused whole, Limit at FileExtent, before any reserve; the target is pristine and the source Frozen") {
    MongoFixture(mongo => timed("origin over the limit") { inWorld(mongo, large) { w =>
      seededWith(w, four(MongoTransfer.FilesPhysicalBytes + 1L))
      val zero = w.snapshot()
      w.authority
      val ran = w.command("run")
      println(s"  origin over the limit: exit ${ran.code}, code ${ran.refusal}, phase ${ran.phase}, ${ran.timings}; longest importer calls: ${w.hooks.longestCalls}")
      frozenOf(w)
      assertEquals((ran.code, ran.refusal, ran.kind), (1, Some(Refusal.Limit.toString), Some(Kind.FileExtent.toString)), ran.text)
      assert(MongoInventory.read(w.mongo.db.endpoint, MongoLimits.production).pristine, "a refused admission wrote to the target")
      assertEquals(w.snapshot().directory, zero.directory)
      assertEquals(w.rootNow()._2, None)
    } })
  }

  test("one object of one byte over the object limit is refused at the admission, Limit at FileExtent, before any reserve") {
    MongoFixture(mongo => timed("object over the limit") { inWorld(mongo, large) { w =>
      seededWith(w, Vector(MongoTransfer.FilesObjectBytes + 1L))
      val zero = w.snapshot()
      w.authority
      val ran = w.command("run")
      println(s"  object over the limit: exit ${ran.code}, code ${ran.refusal}, phase ${ran.phase}, ${ran.timings}; longest importer calls: ${w.hooks.longestCalls}")
      frozenOf(w)
      assertEquals((ran.code, ran.refusal, ran.kind), (1, Some(Refusal.Limit.toString), Some(Kind.FileExtent.toString)), ran.text)
      assert(MongoInventory.read(w.mongo.db.endpoint, MongoLimits.production).pristine, "a refused admission wrote to the target")
      assertEquals(w.snapshot().directory, zero.directory)
    } })
  }
}
