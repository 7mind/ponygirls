package chronicle.storage.transfer

import cats.effect.{IO, Resource}
import chronicle.{Fixtures as _, *}
import chronicle.storage.transfer.Admission
import chronicle.storage.files.{ByteFailure, DiskByteFixture, DiskImmutableBytes, FileLayout, RootBinding, Sha256}
import chronicle.storage.transfer.Manifest.*
import io.circe.Json
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.{PosixFileAttributes, PosixFilePermissions}
import java.security.MessageDigest
import java.sql.SQLException
import java.util.{HexFormat, UUID}
import java.util.concurrent.{ConcurrentHashMap, CountDownLatch}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import LostTargetCancellation.{Closed, Confirmation, Decision}
import LostTargetWorld.{Canary, Cut, FilesWorld, Flag, await, beside, callWith, failing, fenced, filesWorld, hinted, private600, private700, production, receipts}
import LostTargetWorld.{freeze as freezeStore}
import PostgresTransferFenceFixture.*
import TransferCommandBindings.{FilesOpener, FilesPlacement, Native, NativeRequest, Opener, Release, Seams, observedTarget}
import TransferCommandConfig.Target
import TransferCommandTestInputs.{invocation, put}
import TransferCommandWorld.{Ran, inode, inWorld, load, names, run}

/** Another process: it holds the service lock of a directory (shared or exclusive) until its standard input ends. */
object LostFilesLockHolder {
  def main(args: Array[String]): Unit = {
    val shared = args(1).toBoolean
    Using.resource(java.nio.channels.FileChannel.open(Path.of(args(0)), java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE)) { channel =>
      Option(channel.tryLock(0L, Long.MaxValue, shared)) match {
        case None => sys.exit(2)
        case Some(held) =>
          println("held")
          System.out.flush()
          System.in.read()
          held.release()
      }
    }
  }
}

/** What a directory shows by the file system's own attributes, read without following a link and sharing no code with
  * the product: names, device and inode, kind, digest, length, mode, link count and time. */
private[transfer] object LostFilesDisk {
  def listing(path: Path): Map[String, String] = Using.resource(Files.walk(path)) { walk =>
    walk.iterator().asScala.map { p =>
      val a = Files.readAttributes(p, classOf[PosixFileAttributes], LinkOption.NOFOLLOW_LINKS)
      val kind =
        if (a.isSymbolicLink) "link->" + Files.readSymbolicLink(p)
        else if (a.isDirectory) "dir"
        else if (a.isRegularFile) "file sha256=" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
        else "other"
      val links = Files.getAttribute(p, "unix:nlink", LinkOption.NOFOLLOW_LINKS)
      path.relativize(p).toString -> s"${a.fileKey()} $kind length=${a.size()} mode=${PosixFilePermissions.toString(a.permissions())} links=$links mtime=${a.lastModifiedTime().toInstant}"
    }.toMap
  }
  /** Without modification times: a parked and restored entry changes its directory's time and no inode. */
  def unstamped(l: Map[String, String]): Map[String, String] = l.map((k, v) => k -> v.replaceAll(" mtime=.*", ""))
  def files(l: Map[String, String]): Map[String, String] = l.filter(_._2.contains(" file sha256="))
  def copy(from: Path, to: Path): Unit = { Files.write(Files.createFile(to, private600), Files.readAllBytes(from)); () }
}

/** Everything a refusal must leave as it was: both directories, every row of both schemas, the standing with its root
  * receipt, the keyed receipts and the guard. */
private[transfer] final case class LostFilesSnap(root: Map[String, String], scratch: Map[String, String],
  tables: Vector[(String, Vector[String])], standing: (SourceStanding, Option[RootReceipt]), rows: List[(String, String)], guarded: Boolean)

/** A file-placed archive on an owned PostgreSQL and a real adopted directory, and a test target that is no native
  * store: it observes itself Empty, records one negative, and nothing else. The declaration never calls it. */
private[transfer] final class LostFilesPlaced(val w: FilesWorld) {
  import LostFilesDisk.*

  val one: UploadFixtures.Content = UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)
  val two: UploadFixtures.Content = one ++ UploadFixtures.pi("a1", "u1", "assistant", "answer 🐎", 2)
  val opens = new AtomicInteger(0)
  val located = new AtomicInteger(0)
  @volatile var preflighting: () => Unit = () => ()
  /** Reads back the revision that was ingested before the freeze, through a fresh serving resource. */
  @volatile var readFirst: () => String = () => ""

  final class Importer extends StoreImport {
    val negatives = new ConcurrentHashMap[FreezeId, NegativeDecision]()
    val lose = new AtomicBoolean(false)
    private def unexpected[A](what: String): IO[A] = IO.raiseError(new AssertionError(s"unexpected $what"))
    private def empty: TargetStanding = {
      val head = NativeHead(w.targetId, 0, Vector(0.toByte))
      TargetStanding.Empty(RuntimeInventory(head, head, Vector(RuntimeObject.RequiredHead("fixture", 1))))
    }
    def standing(freeze: Option[FreezeId]): IO[TargetStanding] =
      IO(freeze.flatMap(i => Option(negatives.get(i))).fold(empty)(n => TargetStanding.Disabled(n.disabled)))
    def preflight(r: Reservation, manifest: SealedManifest, source: ExportView): IO[Admission] =
      IO(preflighting()) *> standing(None).flatMap {
        case TargetStanding.Empty(i) => IO.pure(Admission(r, i))
        case other => unexpected(s"preflight at $other")
      }
    def reserve(admission: Admission): IO[TargetStanding] = unexpected("reserve")
    def journal(r: Reservation): IO[Progress] = unexpected("journal")
    def committed(r: Reservation, sequence: Sequence): IO[Option[JournalEntry]] = unexpected("committed")
    def commit(unit: ImportUnit): IO[JournalEntry] = unexpected("commit")
    def fill(r: Reservation, progress: Progress, bounds: Bounds): IO[JournalEntry] = unexpected("fill")
    /** The negative commits; with `lose` set its reply is lost once. */
    def disable(c: Cancelling): IO[Disabled] = IO {
      val won = negatives.computeIfAbsent(c.frozen.request.id, _ => NegativeDecision(c, Disabled(c.frozen.request.id, c.frozen.request.successor, UUID.randomUUID())))
      demand(won.cancelling == c, Refusal.Disabled)
      won.disabled
    }.flatTap(_ => IO.whenA(lose.getAndSet(false))(IO.raiseError[Unit](TransferFailure(Refusal.Interrupted))))
    def negativeDecision(id: FreezeId): IO[Option[NegativeDecision]] = IO(Option(negatives.get(id)))
    def verifyAt(r: Reservation, witness: ReadbackWitness): IO[Verified] = unexpected("verify")
    def complete(v: Verified, retirement: Retirement, root: Option[RootHandoff]): IO[Complete] = unexpected("complete")
    def exporting[A](bounds: Bounds)(work: ExportView => IO[A]): IO[A] = unexpected("export")
  }
  val importer = new Importer
  val working: Release = Release(None, None, mongoFiles = Some(new FilesOpener {
    def open(target: Target, request: NativeRequest, files: FilesPlacement): Resource[IO, Native] = Resource.eval(for {
      _ <- IO(opens.incrementAndGet())
      standing <- importer.standing(Some(request.freeze))
      seen <- IO(observedTarget(request, w.targetId, Backend.MongoDB, w.targetId.database, standing))
    } yield new Native(seen, importer))
  }))

  def at(path: Path): DiskImmutableBytes.Location = DiskByteFixture.Root(w.root.base, path).location
  /** The directory the command was configured with, opened as the fixture opens it (the path above the fixture's base is
    * the fixture's), and counted: a declaration that opens no directory leaves it unchanged. */
  val counting: Path => DiskImmutableBytes.Location = path => { located.incrementAndGet(); at(path) }

  def invoke(config: Json = w.json, release: Release = working, stop: IO[Boolean] = IO.pure(false),
      locate: Path => DiskImmutableBytes.Location = counting, seams: Seams = production)(args: String*): Ran =
    callWith(w.dir, config, release, stop, w.checkScratch, locate, seams, args*)
  def declare(h: String, config: Json = w.json, release: Release = working, locate: Path => DiskImmutableBytes.Location = counting,
      seams: Seams = production): Ran = invoke(config, release, IO.pure(false), locate, seams)("cancel", w.id.value.toString, Flag, h)
  def ordinary(release: Release = working, stop: IO[Boolean] = IO.pure(false)): Ran =
    invoke(w.json, release, stop, counting, production)("cancel", w.id.value.toString)

  /** A fresh serving resource of the directory, as a serving process holds it; `use` runs inside its lease. */
  def serving[A](use: PostgresArchive => A): A =
    run(PostgresFileWrites.openSource(w.root.location, w.pin, w.f.db, w.bindings).use(external => IO.blocking {
      Using.resource(new Database(w.f.config, w.f.db.profiles)) { sessions =>
        use(external.archive(w.f.db, w.f.config, RevisionLayoutPolicy.Epochs, RawStream.Policy.production, logstage.IzLogger(), new PostgresFilePlacement.Gate(sessions)))
      }
    }))

  def tables: Vector[(String, Vector[String])] = w.f.db.transaction { c =>
    Sql.exec(c, "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
    Sql.rows(c, """SELECT n.nspname,r.relname FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace
      WHERE n.nspname IN (?,?) AND r.relkind='r' ORDER BY 1,2""", w.f.schema, w.f.outside)(r => (r.getString(1), r.getString(2))).toVector.map { (schema, table) =>
      val name = s"${quote(schema)}.${quote(table)}"
      name -> Sql.rows(c, s"SELECT to_jsonb(t)::text FROM ONLY $name t ORDER BY 1")(_.getString(1)).toVector
    }
  }
  def snap: LostFilesSnap = LostFilesSnap(listing(w.root.path), listing(w.scratch), tables, run(w.fence.rootStanding), receipts(w.f), fenced(w.f))

  def rootTarget: PostgresTransferRoot.Target = new PostgresTransferRoot.Target {
    def standing(id: FreezeId): IO[TargetStanding] = importer.standing(Some(id))
    def disable(c: Cancelling): IO[Disabled] = importer.disable(c)
  }
  /** Another holder of the directory, as the product's own openers are: an offline one (of this freeze's request) ... */
  def offlineHolding[A](inner: IO[A]): IO[A] = PostgresTransferRoot.offline(w.root.location, w.pin, w.f.db, w.bindings, rootTarget)
    .flatMap(_.exclusively(FreezeRequest(w.id, w.targetId, Placement.Files(w.pin)))(_ => inner))
  /** ... a serving one, and a second declaration. */
  def servingProbe: IO[Either[Throwable, Unit]] = PostgresTransferRoot.source(w.root.location, w.pin, w.f.db, w.bindings).use(_ => IO.unit).attempt
  def offlineProbe: IO[Either[Throwable, Unit]] = offlineHolding(IO.unit).attempt
  def declarationProbe: IO[Either[Throwable, Unit]] = PostgresTransferRoot.underLostRoot(w.root.location, w.pin, IO.unit)(IO.unit).attempt
  def competitors: IO[Vector[(String, Either[Throwable, Unit])]] =
    for { s <- servingProbe; o <- offlineProbe; l <- declarationProbe } yield Vector("serving" -> s, "offline" -> o, "declaration" -> l)
}

/** The explicit "target is lost" cancel of a FILE-PLACED archive on an owned PostgreSQL: the real command, real bytes in a
  * real directory and the real root interlock (`PostgresTransferRoot.underLostRoot`). The only test doubles are the
  * target (it is never opened by a declaration) and, where a case says so, a wrapper around the production entrance or
  * a database seam that cuts a connection at a named point. Every refusal is told by its code and read back in
  * PostgreSQL and in the directory, before and after, by a listing that shares no code with the product. */
final class PostgresLostFilesCancelTest extends munit.FunSuite {
  import LostFilesDisk.*

  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"lost-files PG case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }
  private def code(c: Refusal): Option[String] = Some(c.toString)
  private def typed(r: Either[Throwable, ?]): Option[Refusal] = r.left.toOption.collect { case t: TransferFailure => t.code }
  private def busy(r: Either[Throwable, ?]): Boolean = r.left.exists(_.isInstanceOf[ByteFailure.Busy])
  private def unknown(ran: Ran): Boolean = ran.err.exists(_.contains("status=unknown"))
  private def standingOf(w: FilesWorld): (SourceStanding, Option[RootReceipt]) = run(w.fence.rootStanding)
  private def activeNow(w: FilesWorld): (SourceStanding, Option[RootReceipt]) = (SourceStanding.Active(w.archive): SourceStanding, None: Option[RootReceipt])
  private def decided(w: FilesWorld, id: FreezeId): Decision = run(w.fence.closedStanding(id))._2 match {
    case Some(Closed.Lost(d)) => d
    case other => fail(s"not a lost receipt: $other")
  }
  /** A refusal: its code, nothing said on standard output, and every observation exactly as it was. */
  private def refused(p: LostFilesPlaced, expected: Refusal, ran: Ran, before: LostFilesSnap): Unit = {
    assertEquals((ran.code, ran.refusal, ran.out), (1, code(expected), Nil))
    assertEquals(p.snap, before)
  }
  /** A Frozen file-placed archive with the bytes of one ingested revision in its directory. */
  private def frozenWorld(body: (FilesWorld, LostFilesPlaced, Frozen, String) => Unit): Unit = filesWorld { w =>
    val p = new LostFilesPlaced(w)
    val first = p.serving(_.ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, p.one)))
    p.readFirst = () => p.serving(a => a.raw("a", first.sessionId, Some(first.revision)).files.map(_.content).mkString)
    val frozen = w.freeze(w.id)
    body(w, p, frozen, Confirmation.of(frozen).hex)
  }
  /** PostgreSQL serves its bytes again: through a fresh serving resource the original revision reads back whole, further bytes
    * are ingested and read, and the directory still holds every original object. */
  private def regains(p: LostFilesPlaced, original: Map[String, String]): Unit = {
    assertEquals(p.readFirst(), p.one.raw)
    val more = p.serving(_.ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, p.two)))
    assertEquals(p.serving(a => a.raw("a", more.sessionId, Some(more.revision)).files.map(_.content).mkString), p.two.raw)
    val now = files(listing(p.w.root.path))
    assert(files(original).forall((k, v) => now.get(k).contains(v)) && now.size > files(original).size, "an original object changed or no object was added")
  }
  /** Runs `body` while another process holds the service lock of `lock`. */
  private def holding(lock: Path, shared: Boolean)(body: => Unit): Unit = {
    val cp = getClass.getClassLoader match {
      case urls: java.net.URLClassLoader => urls.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
      case _ => System.getProperty("java.class.path")
    }
    val process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString, "-cp", cp,
      LostFilesLockHolder.getClass.getName.stripSuffix("$"), lock.toString, shared.toString).redirectError(ProcessBuilder.Redirect.INHERIT).start()
    try {
      assertEquals(process.inputReader().readLine(), "held")
      body
    } finally {
      process.getOutputStream.close()
      process.waitFor()
      ()
    }
  }

  // ---- one declaration, end to end ---------------------------------------------------------------------------------------

  test("a Frozen file-placed archive: the hint, then one declaration under the real interlock that keeps every other opener out, the directory untouched; PostgreSQL serves its bytes again and takes more; the replay opens no directory and no target") {
    timed("declaration") { frozenWorld { (w, p, frozen, h) =>
      // the operator's way: an ordinary cancel that fails at the target offers the confirmation, and opens no directory
      val offered = p.ordinary(release = w.release)
      assertEquals(hinted(offered), Some(h))
      assertEquals((w.opened.get, p.located.get), (1, 0))
      val before = p.snap
      assertEquals(before.standing, (SourceStanding.Frozen(frozen): SourceStanding, None: Option[RootReceipt]))
      assert(before.guarded)
      // the real entrance; while it holds the directory, a serving, an offline and a second declaring opener are all busy
      val probes = new AtomicReference(Vector.empty[(String, Either[Throwable, Unit])])
      val seams = production.copy(lostRoot = (l, s, c, d) => production.lostRoot(l, s, c, p.competitors.flatMap(r => IO(probes.set(r))) *> d))
      val done = p.declare(h, seams = seams)
      assertEquals((done.code, done.err, done.out.size, p.located.get), (0, Nil, 1, 1))
      assertEquals(probes.get.map(_._1), Vector("serving", "offline", "declaration"))
      probes.get.foreach((who, r) => assert(busy(r), s"$who: $r"))
      // PostgreSQL: Active, no root receipt, the guard gone, one keyed receipt that keeps the Files placement
      assertEquals(standingOf(w), activeNow(w))
      assert(!fenced(w.f))
      val d = decided(w, w.id)
      assertEquals((d.frozen, d.prior, d.reclaim, d.placement), (frozen, None, None, Placement.Files(w.pin)))
      assertEquals(receipts(w.f).size, 1)
      // the directory: bytes, entries, marker and service inode exactly as before the first source write
      assertEquals(listing(w.root.path), before.root)
      assertEquals(listing(w.scratch), before.scratch)
      // the first write is the source's own, through a fresh serving resource; the lease of the declaration is gone
      regains(p, before.root)
      // the replay: the same line, the same row, no entrance, no directory, no target and no release at all
      val rows = receipts(w.f)
      val again = p.declare(h, release = Release(None, None))
      assertEquals((again.code, again.out, again.err, receipts(w.f), p.located.get, w.opened.get, p.opens.get), (0, done.out, Nil, rows, 1, 1, 0))
    } }
  }

  // ---- refusals before the directory is reached ----------------------------------------------------------------------------

  test("contradictory input, a missing Files release and a wrong confirmation are refused by their codes before the directory is opened; nothing moves") {
    timed("selection") { frozenWorld { (w, p, _, h) =>
      val before = p.snap
      val storeCalls = new AtomicInteger(0)
      val storeOnly = Release(Some(new Opener {
        def open(t: Target, request: NativeRequest): Resource[IO, Native] = {
          storeCalls.incrementAndGet()
          Resource.eval(IO.raiseError(new AssertionError("a Store opener was given the declaration")))
        }
      }), None)
      def pins(source: RootBinding, target: RootBinding): Json = w.configured(w.placement(w.root.path, source), w.placement(w.root.path, target))
      def refusal(expected: Refusal)(call: => Ran): Unit = refused(p, expected, call, before)
      val alien = w.pin.copy(archive = uuid())
      val renamed = w.pin.copy(nonce = uuid())
      // the two endpoints' pins are not equal; both pin another archive; both pin a root that is not the freeze's
      refusal(Refusal.Placement)(p.declare(h, config = pins(w.pin, renamed)))
      refusal(Refusal.Placement)(p.declare(h, config = pins(alien, alien)))
      refusal(Refusal.Placement)(p.declare(h, config = pins(renamed, renamed)))
      // a Store-configured call on an archive whose facts and freeze are file-placed
      refusal(Refusal.Placement)(p.declare(h, release = storeOnly,
        config = put(w.json, "transfer", Json.obj("sourceArchive" -> Json.fromString(w.archive.toString), "scratchDirectory" -> Json.fromString(w.scratch.toString)))))
      // no release, a Store-only release, and another backend's Files release: never a Store fallback, and no opener is called
      refusal(Refusal.NotReady)(p.declare(h, release = Release(None, None)))
      refusal(Refusal.NotReady)(p.declare(h, release = storeOnly))
      refusal(Refusal.NotReady)(p.declare(h, release = p.working.copy(mongoFiles = None, clickhouseFiles = p.working.mongoFiles)))
      refusal(Refusal.WrongReservation)(p.declare("f" * 64))
      assertEquals((p.located.get, p.opens.get, storeCalls.get, w.opened.get), (0, 0, 0, 0))
      // the same call, given the release, decides
      assertEquals(p.declare(h).code, 0)
      assertEquals(p.located.get, 1)
    } }
  }

  // ---- refusals of the interlock ---------------------------------------------------------------------------------------------

  test("a damaged, aliased or replaced directory is no authority: each is refused RootAuthority with the interlock released and the directory as it was") {
    timed("damaged root") { frozenWorld { (w, p, _, h) =>
      val root = w.root.path
      val marker = root.resolve(FileLayout.Marker)
      val lock = root.resolve(FileLayout.ServiceLock)
      val objects = root.resolve(FileLayout.Objects)
      val parked = w.root.base.resolve("parked")
      val original = listing(root)
      val damages: Vector[(String, () => Unit, () => Unit)] = Vector(
        ("marker missing", () => { Files.move(marker, parked); () }, () => { Files.move(parked, marker); () }),
        ("lock missing", () => { Files.move(lock, parked); () }, () => { Files.move(parked, lock); () }),
        ("objects missing", () => { Files.move(objects, parked); () }, () => { Files.move(parked, objects); () }),
        ("lock with a second name", () => { Files.createLink(root.resolve("lock-alias"), lock); () }, () => Files.delete(root.resolve("lock-alias"))),
        ("lock is the marker's inode", () => { Files.move(lock, parked); Files.createLink(lock, marker); () }, () => { Files.delete(lock); Files.move(parked, lock); () }),
        ("lock is a symbolic link", () => { Files.move(lock, parked); Files.createSymbolicLink(lock, parked); () }, () => { Files.delete(lock); Files.move(parked, lock); () }),
        ("unexplained entry", () => { Files.createFile(root.resolve("stray"), private600); () }, () => Files.delete(root.resolve("stray"))))
      damages.foreach { (name, plant, undo) =>
        plant()
        val damaged = p.snap
        try refused(p, Refusal.RootAuthority, p.declare(h), damaged)
        catch { case e: Throwable => throw new AssertionError(s"$name: ${e.getMessage}", e) }
        finally undo()
        assertEquals(listing(root).keySet, original.keySet, name)
      }
      // the entrance was reached by every call, and by no other
      assertEquals(p.located.get, damages.size)
      assertEquals(unstamped(listing(root)), unstamped(original))
      // nothing was left held: the undone directory is the one that was, and the same call declares
      // damage done while the interlock holds the directory, after its first look and before the decision: the real
      // entrance sees it at its second look, and the decision never runs
      val stamp = Sha256("ab" * 32)
      val stampPath = root.resolve(".handoff-v1-" + stamp.hex)
      val changes: Vector[(String, () => Unit, () => Unit)] = Vector(
        ("marker replaced by a copy: another inode", () => { Files.move(marker, parked); copy(parked, marker) }, () => { Files.delete(marker); Files.move(parked, marker); () }),
        ("lock replaced by a copy: another inode", () => { Files.move(lock, parked); copy(parked, lock) }, () => { Files.delete(lock); Files.move(parked, lock); () }),
        ("marker removed", () => { Files.move(marker, parked); () }, () => { Files.move(parked, marker); () }),
        ("stamp by another actor", () => w.root.publishHandoff(w.pin, stamp), () => Files.delete(stampPath)))
      changes.foreach { (name, plant, undo) =>
        val changed = new AtomicReference(Map.empty[String, String])
        val seams = production.copy(lostRoot = (l, s, c, d) => production.lostRoot(l, s, c *> IO.blocking { plant(); changed.set(listing(root)) }, d))
        val before = p.snap
        val ran = p.declare(h, seams = seams)
        try {
          assert(changed.get.nonEmpty, name)
          assertEquals((ran.code, ran.refusal, ran.out), (1, code(Refusal.RootAuthority), Nil))
          assertEquals(p.snap, before.copy(root = changed.get), name)
        } finally undo()
      }
      assertEquals(unstamped(listing(root)), unstamped(original))
      assertEquals(p.declare(h).code, 0)
      assertEquals(unstamped(listing(root)), unstamped(original))
    } }
  }

  test("another directory is no candidate and a hand-off stamp is no root: each is refused RootAuthority and both directories are as they were") {
    timed("other directories and stamps") { frozenWorld { (w, p, _, h) =>
      val before = p.snap
      def refusal(call: => Ran): Unit = refused(p, Refusal.RootAuthority, call, before)
      val link = w.root.base.resolve("link-to-root")
      // another adopted root of the same archive, and a directory carrying the marker's copied bytes: the root the entrance opens is not the pin's
      DiskByteFixture.unbound { other =>
        other.adopt(other.reserve(w.archive))
        val theirs = listing(other.path)
        refusal(p.declare(h, locate = _ => other.location))
        assertEquals(listing(other.path), theirs)
        // the pin's directory, but the target's candidate path names the other root
        refusal(p.declare(h, config = w.configured(w.placement(w.root.path, w.pin), w.placement(other.path, w.pin))))
        assertEquals(listing(other.path), theirs)
      }
      DiskByteFixture.unbound { other =>
        copy(w.root.path.resolve(FileLayout.Marker), other.path.resolve(FileLayout.Marker))
        Files.createFile(other.path.resolve(FileLayout.ServiceLock), private600)
        Files.createDirectory(other.path.resolve(FileLayout.Objects), private700)
        val theirs = listing(other.path)
        refusal(p.declare(h, locate = _ => other.location))
        assertEquals(listing(other.path), theirs)
      }
      // a symbolic link to the root, as the source path; a path that is absent
      Files.createSymbolicLink(link, w.root.path)
      try refusal(p.declare(h, config = w.configured(w.placement(link, w.pin), w.placement(w.root.path, w.pin))))
      finally Files.delete(link)
      refusal(p.declare(h, config = w.configured(w.placement(w.root.base.resolve("absent"), w.pin), w.placement(w.root.path, w.pin))))
      // any stamp in the directory: a published hand-off, a copy of the marker under its name, a link to it
      val stamp = Sha256("ab" * 32)
      val stampPath = w.root.path.resolve(".handoff-v1-" + stamp.hex)
      val stamps: Vector[(String, () => Unit)] = Vector(
        ("hand-off stamp", () => w.root.publishHandoff(w.pin, stamp)),
        ("copied stamp", () => copy(w.root.path.resolve(FileLayout.Marker), stampPath)),
        ("symbolic link as a stamp", () => { Files.createSymbolicLink(stampPath, w.root.path.resolve(FileLayout.Marker)); () }))
      stamps.foreach { (name, plant) =>
        plant()
        val stamped = p.snap
        try refused(p, Refusal.RootAuthority, p.declare(h), stamped)
        catch { case e: Throwable => throw new AssertionError(s"$name: ${e.getMessage}", e) }
        finally Files.delete(stampPath)
      }
      assertEquals(unstamped(listing(w.root.path)), unstamped(before.root))
      assertEquals(p.declare(h).code, 0)
    } }
  }

  test("an unknown failure of the directory is told as unknown, never as a verdict about the binding") {
    timed("unknown failure") { frozenWorld { (w, p, _, h) =>
      val before = p.snap
      Files.setPosixFilePermissions(w.root.path, PosixFilePermissions.fromString("---------"))
      val ran = try p.declare(h) finally Files.setPosixFilePermissions(w.root.path, PosixFilePermissions.fromString("rwx------"))
      assertEquals((ran.code, ran.refusal, ran.out), (1, None, Nil))
      assert(unknown(ran), ran.text)
      assertEquals(p.snap, before)
      assertEquals(p.declare(h).code, 0)
    } }
  }

  // ---- competing holders -----------------------------------------------------------------------------------------------------

  test("a serving or an offline holder of the directory first: SourceBusy, nothing moves, and the same call declares once it is gone") {
    timed("holders") { filesWorld { w =>
      val p = new LostFilesPlaced(w)
      p.serving(_.ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, p.one)))
      // a serving process that opened the directory while the archive was Active and still holds it when the freeze is made
      val frozen = run(PostgresTransferRoot.source(w.root.location, w.pin, w.f.db, w.bindings).use(_ => IO.blocking {
        val f = w.freeze(w.id)
        val held = p.snap
        refused(p, Refusal.SourceBusy, p.declare(Confirmation.of(f).hex), held)
        f
      }))
      val h = Confirmation.of(frozen).hex
      val before = p.snap
      run(p.offlineHolding(IO.blocking(refused(p, Refusal.SourceBusy, p.declare(h), before))))
      assertEquals(p.snap, before)
      assertEquals(p.declare(h).code, 0)
      assertEquals(listing(w.root.path), before.root)
    } }
  }

  test("a holder in another process: while it holds the service lock, shared or exclusive, the call is SourceBusy and thaws nothing; after its release the same call declares") {
    timed("another process") { frozenWorld { (w, p, _, h) =>
      val before = p.snap
      val lock = w.root.path.resolve(FileLayout.ServiceLock)
      List(true, false).foreach(shared => holding(lock, shared)(refused(p, Refusal.SourceBusy, p.declare(h), before)))
      assertEquals(p.snap, before)
      assertEquals(p.declare(h).code, 0)
      assertEquals(listing(w.root.path), before.root)
    } }
  }

  // ---- the acquisition and PostgreSQL's standing ------------------------------------------------------------------------------

  test("an acquisition held across a change of PostgreSQL's standing does not authorize a stale thaw: the decision re-reads, and the next call declares from the new standing") {
    timed("held across a change") { frozenWorld { (w, p, frozen, h) =>
      val before = p.snap
      val reached = new CountDownLatch(1)
      val go = new CountDownLatch(1)
      val seams = production.copy(lostRoot = (l, s, c, d) => production.lostRoot(l, s, c, IO(reached.countDown()) *> IO.blocking(await(go)) *> d))
      val running = beside { try p.declare(h, seams = seams) finally reached.countDown() }
      await(reached)
      assert(!running.isDone, scala.util.Try(running.get()).toString)
      // the call holds the directory; a second actor moves PostgreSQL from Frozen to Cancelling meanwhile
      assert(busy(run(p.declarationProbe)))
      val claim = run(w.fence.beginCancel(w.id))
      go.countDown()
      val stale = running.get()
      assertEquals((stale.code, stale.refusal, stale.out), (1, code(Refusal.SourceChanged), Nil))
      assertEquals(standingOf(w), (SourceStanding.Cancelling(claim): SourceStanding, None: Option[RootReceipt]))
      assertEquals((receipts(w.f), fenced(w.f), listing(w.root.path)), (Nil, true, before.root))
      // the next call observes the Cancelling source before the disable, and declares from it
      val done = p.declare(h)
      assertEquals((done.code, done.out.size), (0, 1))
      val d = decided(w, w.id)
      assertEquals((d.frozen, d.prior, d.reclaim), (frozen, Some(claim), None))
      assertEquals(standingOf(w), activeNow(w))
      assertEquals(listing(w.root.path), before.root)
    } }
  }

  // ---- the successive cut points ---------------------------------------------------------------------------------------------

  test("an ordinary disable that committed before its reply was lost: the declaration records that cancellation, makes no negative and opens no target") {
    timed("disable before reply") { frozenWorld { (w, p, frozen, h) =>
      p.importer.lose.set(true)
      val ordinary = p.ordinary()
      assertEquals(ordinary.code, 1)
      assert(unknown(ordinary), ordinary.text)
      val claim = standingOf(w) match {
        case (SourceStanding.Cancelling(c), None) => c
        case other => fail(s"unexpected $other")
      }
      val won = p.importer.negatives.get(w.id)
      assertEquals(won.cancelling, claim)
      val (opened, before) = (p.opens.get, p.snap)
      val done = p.declare(h)
      assertEquals((done.code, done.out.size), (0, 1))
      val d = decided(w, w.id)
      assertEquals((d.frozen, d.prior, d.reclaim, d.placement), (frozen, Some(claim), None, Placement.Files(w.pin)))
      assertEquals((p.importer.negatives.size, p.importer.negatives.get(w.id), p.opens.get), (1, won, opened))
      assertEquals((standingOf(w), receipts(w.f).size, listing(w.root.path)), (activeNow(w), 1, before.root))
      regains(p, before.root)
    } }
  }

  test("an ordinary cancellation interrupted just after its reclaim was recorded: the declaration records that very reclaim, mints none, and bytes and entries stay") {
    timed("recorded reclaim") { frozenWorld { (w, p, frozen, h) =>
      val reclaimed = w.fence.rootStanding.map(_._2.exists { case RootReceipt.Reclaim(_) => true; case _ => false })
      val ordinary = p.ordinary(stop = reclaimed)
      assertEquals(ordinary.code, 1)
      assert(unknown(ordinary), ordinary.text)
      val (claim, reclaim) = standingOf(w) match {
        case (SourceStanding.Cancelling(c), Some(RootReceipt.Reclaim(q))) => (c, q)
        case other => fail(s"unexpected $other")
      }
      val won = p.importer.negatives.get(w.id)
      val (opened, before) = (p.opens.get, p.snap)
      val done = p.declare(h)
      assertEquals((done.code, done.out.size), (0, 1))
      val d = decided(w, w.id)
      assertEquals((d.frozen, d.prior, d.reclaim, d.placement), (frozen, Some(claim), Some(reclaim), Placement.Files(w.pin)))
      assertEquals((p.importer.negatives.size, p.importer.negatives.get(w.id), p.opens.get), (1, won, opened))
      assertEquals((standingOf(w), listing(w.root.path)), (activeNow(w), before.root))
      regains(p, before.root)
    } }
  }

  test("a lost decision reply is recovered from PostgreSQL: cut before the commit leaves the guarded state, after it the one receipt, told as unknown and then as a replay") {
    timed("cuts") { frozenWorld { (w, p, _, h) =>
      val before = p.snap
      val cutBefore = new Cut
      cutBefore.atGuardDrop(() => { cutBefore.armed.set(false); throw new SQLException("cut before commit", "08006") }, () => ())
      val first = p.declare(h, seams = cutBefore.seams)
      assertEquals((first.code, first.refusal, first.out), (1, None, Nil))
      assert(unknown(first), first.text)
      assertEquals(p.snap, before)
      val cutAfter = new Cut
      cutAfter.atGuardDrop(() => (), () => throw new SQLException("reply lost", "08006"))
      val lost = p.declare(h, seams = cutAfter.seams)
      assertEquals((lost.code, lost.out.size, unknown(lost)), (0, 1, true))
      assertEquals(standingOf(w), activeNow(w))
      assert(!fenced(w.f))
      val rows = receipts(w.f)
      assertEquals(rows.size, 1)
      assertEquals(listing(w.root.path), before.root)
      val replay = p.declare(h, release = Release(None, None))
      assertEquals((replay.code, replay.out, replay.err, receipts(w.f)), (0, lost.out, Nil, rows))
    } }
  }

  test("the replay needs neither the upload directory nor the target: the same decision, no directory opened; a wrong confirmation, and an ordinary cancel on a lost freeze, are told by their codes") {
    timed("replay") { frozenWorld { (w, p, _, h) =>
      val done = p.declare(h)
      assertEquals(done.code, 0)
      val rows = receipts(w.f)
      val before = p.snap
      val hidden = w.root.base.resolve("hidden")
      val (located, opened) = (p.located.get, p.opens.get)
      Files.move(w.root.path, hidden)
      try {
        val replay = p.declare(h, release = Release(None, None))
        assertEquals((replay.code, replay.out, replay.err, receipts(w.f)), (0, done.out, Nil, rows))
        val wrong = p.declare("0" * 64, release = Release(None, None))
        assertEquals((wrong.code, wrong.refusal, wrong.out, receipts(w.f)), (1, code(Refusal.WrongReservation), Nil, rows))
        val told = p.ordinary()
        assertEquals((told.code, told.out, told.refusal), (1, done.out, Some(LostTargetCancellation.DeclaredLostCode)))
        assertEquals((p.located.get, p.opens.get, w.opened.get), (located, opened, 0))
      } finally Files.move(hidden, w.root.path)
      assertEquals(unstamped(listing(w.root.path)), unstamped(before.root))
      assertEquals((standingOf(w), receipts(w.f)), (activeNow(w), rows))
    } }
  }

  test("an ordinary receipt is no declaration: the flagged call on a freeze that was cancelled in the ordinary way is refused WrongReservation and moves nothing") {
    timed("ordinary receipt") { frozenWorld { (w, p, _, h) =>
      val ordinary = p.ordinary()
      assertEquals((ordinary.code, ordinary.out.size), (0, 1))
      run(w.fence.closedStanding(w.id))._2 match {
        case Some(Closed.Ordinary(_)) => ()
        case other => fail(s"not an ordinary receipt: $other")
      }
      val (before, located, opened) = (p.snap, p.located.get, p.opens.get)
      refused(p, Refusal.WrongReservation, p.declare(h), before)
      refused(p, Refusal.WrongReservation, p.declare("0" * 64), before)
      assertEquals((p.located.get, p.opens.get), (located, opened))
    } }
  }

  test("a retirement that committed first stays retired and no hand-off is cleared; a declaration that committed first leaves no retirement and no hand-off") {
    timed("orders") {
      frozenWorld { (w, p, frozen, h) =>
        val reservation = Reservation(frozen, digest("root"))
        val retired = run(w.fence.retire(reservation, proof(reservation)))
        val handoff = run(w.fence.recordHandoff(w.pin, retired))
        val before = p.snap
        assertEquals(before.standing, (SourceStanding.Retired(retired): SourceStanding, Some(RootReceipt.Handoff(handoff)): Option[RootReceipt]))
        refused(p, Refusal.WrongRetirement, p.declare(h), before)
        assertEquals(p.located.get, 0)
      }
      frozenWorld { (w, p, frozen, h) =>
        assertEquals(p.declare(h).code, 0)
        val reservation = Reservation(frozen, digest("root"))
        assertEquals(intercept[TransferFailure](run(w.fence.retire(reservation, proof(reservation)))).code, Refusal.WrongRetirement)
        assertEquals(intercept[TransferFailure](run(w.fence.recordHandoff(w.pin, Retirement(reservation, proof(reservation), uuid())))).code, Refusal.WrongRetirement)
        assertEquals(standingOf(w), activeNow(w))
      }
    }
  }

  // ---- the command unit's advisories ---------------------------------------------------------------------------------------------

  test("a conditional guard is a bad guard: the call is refused SourceLayout and moves nothing; the unconditional guard restored, it declares") {
    timed("conditional guard") { frozenWorld { (w, p, _, h) =>
      def sql(text: String): Unit = Using.resource(w.f.connection())(c => Sql.exec(c, text))
      val guard = "CREATE TRIGGER ch_transfer_frozen BEFORE INSERT OR UPDATE OR DELETE OR TRUNCATE ON ch_groups FOR EACH STATEMENT"
      val before = p.snap
      sql("DROP TRIGGER ch_transfer_frozen ON ch_groups")
      sql(s"$guard WHEN (true) EXECUTE FUNCTION ch_transfer_reject_write()")
      sql("ALTER TABLE ONLY ch_groups ENABLE ALWAYS TRIGGER ch_transfer_frozen")
      refused(p, Refusal.SourceLayout, p.declare(h), before)
      sql("DROP TRIGGER ch_transfer_frozen ON ch_groups")
      sql(s"$guard EXECUTE FUNCTION ch_transfer_reject_write()")
      sql("ALTER TABLE ONLY ch_groups ENABLE ALWAYS TRIGGER ch_transfer_frozen")
      assertEquals(p.declare(h).code, 0)
    } }
  }

  test("a reread that itself fails is the unknown line, and the committed decision is then told by a replay") {
    timed("reread fails") { frozenWorld { (w, p, _, h) =>
      val cut = new Cut
      cut.atGuardDrop(() => (), () => { cut.preparing = _ => throw new SQLException("the reread is cut", "08006") })
      val ran = p.declare(h, seams = cut.seams)
      assertEquals((ran.code, ran.refusal, ran.out), (1, None, Nil))
      assert(unknown(ran), ran.text)
      assertEquals(standingOf(w), activeNow(w))
      val rows = receipts(w.f)
      assertEquals(rows.size, 1)
      val replay = p.declare(h, release = Release(None, None))
      assertEquals((replay.code, replay.out.size, replay.err, receipts(w.f)), (0, 1, Nil, rows))
    } }
  }

  test("an entrance that fails after its decision committed: the unknown line, then the declared line") {
    timed("entrance fails after commit") { frozenWorld { (w, p, _, h) =>
      val seams = production.copy(lostRoot = (l, s, c, d) => production.lostRoot(l, s, c, d).flatTap(_ => IO.raiseError[Unit](new RuntimeException(Canary))))
      val before = p.snap
      val ran = p.declare(h, seams = seams)
      assertEquals((ran.code, ran.out.size, ran.err.size, unknown(ran)), (0, 1, 1, true))
      assert(!ran.text.contains(Canary), ran.text)
      assertEquals(standingOf(w), activeNow(w))
      assertEquals((receipts(w.f).size, listing(w.root.path)), (1, before.root))
    } }
  }

  test("a declaration that committed is told as the declaration whatever PostgreSQL stands at when it is read again: a new freeze after the commit changes nothing of what is said") {
    timed("new freeze after commit") { frozenWorld { (w, p, frozen, h) =>
      val next = new AtomicReference(Option.empty[Frozen])
      val cut = new Cut
      cut.atGuardDrop(() => (), () => next.set(Some(w.freeze(FreezeId(uuid())))))
      val ran = p.declare(h, seams = cut.seams)
      assertEquals((ran.code, ran.refusal, ran.err, ran.out.size), (0, None, Nil, 1))
      assertEquals(standingOf(w), (SourceStanding.Frozen(next.get.get): SourceStanding, None: Option[RootReceipt]))
      assertEquals((decided(w, w.id).frozen, receipts(w.f).size), (frozen, 1))
    } }
  }

  test("the frozen public entrances fail with the typed failure of an opener that fails, never with the command's private tag") {
    timed("entrances") {
      inWorld { w =>
        freezeStore(w)
        val calls = new AtomicInteger(0)
        val failed = run(TransferCommandBindings.executing(w.spec(mode = "cancel"), failing(calls), Bounds.Production, w.checkScratch).use(IO.pure).attempt)
        assertEquals((typed(failed), calls.get), (Some(Refusal.Interrupted), 1))
      }
      filesWorld { w =>
        w.freeze(w.id)
        val spec = TransferCommandConfig.parse(TransferCommandConfig.arguments(invocation("config.json", "cancel", w.id)), w.json)
        val failed = run(TransferCommandBindings.executingFiles(spec, w.release, Bounds.Production, w.checkScratch, DiskImmutableBytes.location).use(IO.pure).attempt)
        assertEquals((typed(failed), w.opened.get), (Some(Refusal.Interrupted), 1))
      }
    }
  }
}

/** The case that seals a whole archive before it declares: a class of its own with the provisional limit of ruling F. */
final class PostgresLostFilesCancelRunsTest extends munit.FunSuite {
  import LostFilesDisk.*

  // Set by the coordinator at the merge (owner's rule Q626: three times the largest completed time, rounded up to
  // 15 s). The one case completed in 17.1 s (14 Dec, host load 29 to 37).
  override val munitTimeout = 60.seconds

  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"lost-files PG completed-run case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  test("a sealed file-placed archive: the declaration cleans the scratch of its freeze; a failing cleanup is told with its exact retry, the decision stands and the directory is untouched; the retry finishes") {
    timed("scratch cleanup") { filesWorld { w =>
      val p = new LostFilesPlaced(w)
      val first = p.serving(_.ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, p.one)))
      p.readFirst = () => p.serving(a => a.raw("a", first.sessionId, Some(first.revision)).files.map(_.content).mkString)
      // a real run seals the archive and stops before the target is reserved
      val stopped = new AtomicBoolean(false)
      p.preflighting = () => stopped.set(true)
      val ran = p.invoke(stop = IO(stopped.get))("run", w.id.value.toString)
      p.preflighting = () => ()
      assertEquals(ran.code, 1)
      val frozen = run(w.fence.rootStanding) match {
        case (SourceStanding.Frozen(f), None) => f
        case other => fail(s"unexpected $other")
      }
      val lock = w.scratch.resolve("lock")
      assert(names(w.scratch).contains("coverage"), names(w.scratch).toString)
      val key = inode(lock)
      val h = Confirmation.of(frozen).hex
      val before = p.snap
      val sealedAt = p.located.get
      // the cleanup of the scratch fails: a stray entry
      val stray = Files.createFile(w.scratch.resolve("pending-stray"), private600)
      val pending = p.declare(h)
      assertEquals((pending.code, pending.out, pending.refusal), (1, Nil, Some(Refusal.SourceLayout.toString)))
      assert(pending.err.exists(l => l.contains("cleanup-pending") && l.contains("retry=cancel")), pending.text)
      assertEquals((run(w.fence.rootStanding), receipts(w.f).size, fenced(w.f)), ((SourceStanding.Active(w.archive): SourceStanding, None: Option[RootReceipt]), 1, false))
      assertEquals(listing(w.root.path), before.root)
      // the printed retry is the command that finishes it, and it needs no release and no directory
      val retry = pending.err.flatMap(_.split("retry=").lift(1)).head.split(" ").toList
      assertEquals(retry.head, "cancel")
      Files.delete(stray)
      val done = p.invoke(release = Release(None, None))(retry*)
      assertEquals((done.code, done.out.size, p.located.get), (0, 1, sealedAt + 1))
      assert(names(w.scratch).subsetOf(Set("lock")) && inode(lock) == key, names(w.scratch).toString)
      assertEquals(receipts(w.f).size, 1)
      assertEquals(listing(w.root.path), before.root)
      // PostgreSQL serves the bytes of the sealed archive again
      assertEquals(p.readFirst(), p.one.raw)
    } }
  }
}
