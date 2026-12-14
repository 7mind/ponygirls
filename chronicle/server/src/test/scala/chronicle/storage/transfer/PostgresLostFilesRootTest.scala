package chronicle.storage.transfer

import cats.effect.{Deferred, IO}
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as _, *}
import chronicle.storage.files.*
import chronicle.storage.files.DiskImmutableBytes.Location
import java.nio.file.{Files, LinkOption, Path}
import java.nio.file.attribute.{PosixFileAttributes, PosixFilePermissions}
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using
import PostgresTransferFenceFixture.*
import RootDiskFixture.port

/** `PostgresTransferRoot.underLostRoot` on a real directory and an owned PostgreSQL: the lease of an UNSTAMPED upload
  * directory that a caller's decision runs under. The decision here is a test's: it records what it saw. Every refusal
  * is told by its type, and the directory is read back by a listing of this file (no-follow, device and inode, modes,
  * lengths, digests, link targets) that shares no code with the product. */
final class PostgresLostFilesRootTest extends munit.FunSuite {
  private def run[A](io: IO[A]): A = io.unsafeRunSync()
  /** A runaway guard for the cases that hold a decision by a latch; no case waits on it for a result. */
  private def runBounded[A](io: IO[A]): A = run(io.timeout(2.minutes))
  private def load: String = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"Lost root case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  private val dirMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
  private val fileMode = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
  private final class Boom extends RuntimeException("a failure of the test's own")

  private def busy(r: Either[Throwable, ?]): Boolean = r.left.exists(_.isInstanceOf[ByteFailure.Busy])
  private def refusal(r: Either[Throwable, ?]): Option[Refusal] = r.left.toOption.collect { case t: TransferFailure => t.code }
  private def free(r: Either[Throwable, ?]): Unit = assert(r.isRight, r.toString)

  /** Everything the directory shows, by the file system's own attributes and never through the product. */
  private def listing(path: Path): Map[String, String] = Using.resource(Files.walk(path)) { walk =>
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
  /** The listing without modification times: a parked and restored entry changes its directory's time and no inode. */
  private def unstamped(l: Map[String, String]): Map[String, String] = l.map((k, v) => k -> v.replaceAll(" mtime=.*", ""))
  /** Waits until the decision has started; a declaration that ended before is a failure and is reported as one. */
  private def awaitStarted[A](latch: Deferred[IO, Unit], fiber: cats.effect.FiberIO[A]): IO[Unit] =
    IO.race(latch.get, fiber.join).flatMap {
      case Left(_) => IO.unit
      case Right(outcome) => IO.raiseError(new AssertionError(s"the declaration ended before its decision started: $outcome"))
    }
  private def privateCopy(from: Path, to: Path): Unit = { Files.write(Files.createFile(to, fileMode), Files.readAllBytes(from)); () }

  private final class World(val f: PostgresTransferFenceFixture.Fixture, val root: DiskByteFixture.Root, val b: RootBinding) {
    val bindings: PostgresTransferFence.Bindings = stored.copy(placement = Manifest.Placement.Files(b))
    val fence: PostgresTransferFence = current(f.db, bindings)
    val asked: FreezeRequest = request(Manifest.Placement.Files(b))
    val marker: Path = root.path.resolve(FileLayout.Marker)
    val lock: Path = root.path.resolve(FileLayout.ServiceLock)
    val objects: Path = root.path.resolve(FileLayout.Objects)
    val stamp: Sha256 = Sha256("ab" * 32)
    def stampPath: Path = root.path.resolve(".handoff-v1-" + stamp.hex)
    def aside(name: String): Path = root.base.resolve(name)

    val events = new ConcurrentLinkedQueue[String]()
    val standings = new ConcurrentLinkedQueue[Any]()
    def seen: Vector[String] = events.asScala.toVector
    def note(what: String): IO[Unit] = IO { events.add(what); () }
    /** The test's decision: it records that it ran and what PostgreSQL showed it. */
    def decision[A](result: A): IO[A] = note("decide") *> fence.rootStanding.flatMap(s => IO { standings.add(s); () }) *> IO.pure(result)

    def disk: Map[String, String] = listing(root.path)
    /** Real bytes in the directory, written through the checked source lease as a serving process would. */
    def ingest(): Unit = run(PostgresFileWrites.openSource(root.location, b, f.db, bindings).use(external => IO.blocking {
      Using.resource(new Database(f.config, f.db.profiles)) { sessions =>
        val gate = new PostgresFilePlacement.Gate(sessions)
        val archive = external.archive(f.db, f.config, RevisionLayoutPolicy.Epochs, RawStream.Policy.production, logstage.IzLogger(), gate)
        archive.ingest("a", UploadFixtures.request(UploadFixtures.source(), 0, UploadFixtures.header(1) ++ UploadFixtures.pi("u1", "s", "user", "question λ🐎", 1)))
      }
      ()
    }))
    def pg: Vector[(String, Vector[String])] = f.db.transaction { c =>
      Sql.exec(c, "SET TRANSACTION ISOLATION LEVEL REPEATABLE READ, READ ONLY")
      Sql.rows(c, """SELECT n.nspname,r.relname FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace
        WHERE n.nspname IN (?,?) AND r.relkind='r' ORDER BY 1,2""", f.schema, f.outside)(r => (r.getString(1), r.getString(2))).toVector.map { (schema, table) =>
        val name = s"${quote(schema)}.${quote(table)}"
        name -> Sql.rows(c, s"SELECT to_jsonb(t)::text FROM ONLY $name t ORDER BY 1")(_.getString(1)).toVector
      }
    }

    def lost[A](at: Location = root.location, selected: RootBinding = b, check: IO[Unit] = note("check"))(decide: IO[A]): IO[A] =
      PostgresTransferRoot.underLostRoot(at, selected, check)(decide)

    /** Another holder of the directory, as the product's own openers are: a serving one and an offline one. */
    def servingProbe: IO[Either[Throwable, Unit]] = PostgresTransferRoot.source(root.location, b, f.db, bindings).use(_ => IO.unit).attempt
    private def offlineHolding[A](inner: IO[A]): IO[A] = {
      val head = NativeHead(asked.successor, 0, Vector(0.toByte))
      val empty = TargetStanding.Empty(RuntimeInventory(head, head, Vector(RuntimeObject.RequiredHead("fixture", 1))))
      port(root.location, b, f.db, IO.pure(empty)).flatMap(_.exclusively(asked)(_ => inner))
    }
    def offlineProbe: IO[Either[Throwable, Unit]] = offlineHolding(IO.unit).attempt
    def innerLost: IO[Either[Throwable, Unit]] = lost(check = note("inner check"))(note("inner decide")).attempt
    def underServing[A](inner: IO[A]): IO[A] = PostgresTransferRoot.source(root.location, b, f.db, bindings).use(_ => inner)
    def underOffline[A](inner: IO[A]): IO[A] = offlineHolding(inner)
    /** The three competitors at once, as they answer now. */
    def competitors: IO[Vector[(String, Either[Throwable, Unit])]] =
      for { s <- servingProbe; o <- offlineProbe; l <- innerLost } yield Vector("serving" -> s, "offline" -> o, "declaration" -> l)
  }

  private def installed(body: World => Unit): Unit = owned { f =>
    f.db.initialize()
    val archive = run(current(f.db).standing).asInstanceOf[SourceStanding.Active].archive
    DiskByteFixture.unbound { root =>
      val b = root.reserve(archive)
      root.adopt(b)
      val w = new World(f, root, b)
      w.ingest()
      body(w)
    }
  }

  /** The directory and PostgreSQL are what they were, and no check or decision of the caller ran. */
  private def refused(w: World, expected: Refusal)(at: Location = w.root.location, selected: RootBinding = w.b): Unit = {
    val (disk, pg) = (w.disk, w.pg)
    val result = run(w.lost(at = at, selected = selected)(w.decision(())).attempt)
    assertEquals(refusal(result), Some(expected), result.toString)
    assertEquals(w.seen, Vector.empty[String])
    assertEquals(w.disk, disk)
    assertEquals(w.pg, pg)
  }
  private def controlSucceeds(w: World): Unit = {
    val (disk, pg) = (w.disk, w.pg)
    w.events.clear()
    assertEquals(run(w.lost()(w.decision(5))), 5)
    assertEquals(w.seen, Vector("check", "decide"))
    assertEquals(w.disk, disk)
    assertEquals(w.pg, pg)
  }

  test("a free installed root: the checks, then the decision once, under a lease no other opener or declaration shares; nothing is touched") {
    timed("free root") { installed { w =>
      val (disk, pg) = (w.disk, w.pg)
      var competing = Vector.empty[(String, Either[Throwable, Unit])]
      val result = run(w.lost()(w.decision(42).flatTap(_ => w.competitors.map { c => competing = c })))
      assertEquals(result, 42)
      assertEquals(w.seen, Vector("check", "decide"))
      assertEquals(w.standings.asScala.toVector, Vector[Any]((SourceStanding.Active(w.b.archive), None)))
      assertEquals(competing.map(_._1), Vector("serving", "offline", "declaration"))
      competing.foreach((who, r) => assert(busy(r), s"$who: $r"))
      assertEquals(w.disk, disk)
      assertEquals(w.pg, pg)
      // The lease ended with the decision.
      w.events.clear()
      run(w.competitors).foreach((who, r) => free(r))
      assertEquals(w.seen, Vector("inner check", "inner decide"))
    } }
  }

  test("a decision held by a latch keeps every opener out until it ends, and they are admitted when it has") {
    timed("held decision") { installed { w =>
      val (disk, pg) = (w.disk, w.pg)
      val outcome = runBounded(for {
        entered <- Deferred[IO, Unit]
        release <- Deferred[IO, Unit]
        fiber <- w.lost()(w.note("decide") *> entered.complete(()) *> release.get *> w.competitors.flatTap(_ => w.note("decide end"))).start
        _ <- awaitStarted(entered, fiber)
        outside <- w.competitors
        _ <- release.complete(())
        inside <- fiber.joinWithNever
      } yield (outside, inside))
      val (outside, inside) = outcome
      (outside ++ inside).foreach((who, r) => assert(busy(r), s"$who: $r"))
      assertEquals(w.seen, Vector("check", "decide", "decide end"))
      assertEquals(w.disk, disk)
      assertEquals(w.pg, pg)
      w.events.clear()
      runBounded(w.competitors).foreach((who, r) => free(r))
    } }
  }

  test("a serving, an offline or a declaring holder first: busy, in each order, and nothing of the caller's runs") {
    timed("holders first") { installed { w =>
      val (disk, pg) = (w.disk, w.pg)
      val attempts = Vector(
        "serving" -> run(w.underServing(w.lost()(w.decision(())).attempt)),
        "offline" -> run(w.underOffline(w.lost()(w.decision(())).attempt)),
        "declaration" -> run(w.lost()(w.lost()(w.decision(())).attempt))
      )
      attempts.foreach((who, r) => assert(busy(r), s"$who: $r"))
      assertEquals(w.seen, Vector("check"), "only the outer declaration's own check ran")
      assertEquals(w.disk, disk)
      assertEquals(w.pg, pg)
      w.events.clear()
      controlSucceeds(w)
    } }
  }

  test("another directory is no candidate: copied marker bytes, another adopted root, a symlink to the root, an absent path, another binding") {
    timed("other directory") { installed { w =>
      val before = w.disk
      // The marker's bytes, a lock and an objects directory, copied: only the physical identity differs.
      DiskByteFixture.unbound { other =>
        privateCopy(w.marker, other.path.resolve(FileLayout.Marker))
        Files.createFile(other.path.resolve(FileLayout.ServiceLock), fileMode)
        Files.createDirectory(other.path.resolve(FileLayout.Objects), dirMode)
        val theirs = listing(other.path)
        refused(w, Refusal.RootAuthority)(at = other.location)
        assertEquals(listing(other.path), theirs)
      }
      // A real second root of the same archive, adopted with its own binding.
      DiskByteFixture.unbound { other =>
        other.adopt(other.reserve(w.b.archive))
        val theirs = listing(other.path)
        refused(w, Refusal.RootAuthority)(at = other.location)
        assertEquals(listing(other.path), theirs)
      }
      val link = w.root.base.resolve("link-to-root")
      Files.createSymbolicLink(link, w.root.path)
      try refused(w, Refusal.RootAuthority)(at = w.root.copy(path = link).location)
      finally Files.delete(link)
      refused(w, Refusal.RootAuthority)(at = w.root.copy(path = w.root.base.resolve("absent")).location)
      refused(w, Refusal.RootAuthority)(selected = w.b.copy(nonce = uuid()))
      refused(w, Refusal.RootAuthority)(selected = w.b.copy(inode = w.b.inode + 1))
      assertEquals(w.disk, before)
      controlSucceeds(w)
    } }
  }

  test("a damaged, aliased, foreign or stamped directory is refused as no authority, and left exactly as it was") {
    timed("damaged root") { installed { w =>
      val before = w.disk
      val parked = w.aside("parked")
      val damages: Vector[(String, () => Unit, () => Unit)] = Vector(
        ("marker missing", () => { Files.move(w.marker, parked); () }, () => { Files.move(parked, w.marker); () }),
        ("lock missing", () => { Files.move(w.lock, parked); () }, () => { Files.move(parked, w.lock); () }),
        ("objects missing", () => { Files.move(w.objects, parked); () }, () => { Files.move(parked, w.objects); () }),
        ("lock with a second name", () => { Files.createLink(w.root.path.resolve("lock-alias"), w.lock); () },
          () => Files.delete(w.root.path.resolve("lock-alias"))),
        ("lock is the marker's inode", () => { Files.move(w.lock, parked); Files.createLink(w.lock, w.marker); () },
          () => { Files.delete(w.lock); Files.move(parked, w.lock); () }),
        ("lock is a symlink", () => { Files.move(w.lock, parked); Files.createSymbolicLink(w.lock, parked); () },
          () => { Files.delete(w.lock); Files.move(parked, w.lock); () }),
        ("unexplained entry", () => { Files.createFile(w.root.path.resolve("stray"), fileMode); () }, () => Files.delete(w.root.path.resolve("stray"))),
        ("hand-off stamp", () => w.root.publishHandoff(w.b, w.stamp), () => Files.delete(w.stampPath)),
        ("copied stamp", () => privateCopy(w.marker, w.stampPath), () => Files.delete(w.stampPath)),
        ("symlinked stamp", () => { Files.createSymbolicLink(w.stampPath, w.marker); () }, () => Files.delete(w.stampPath))
      )
      damages.foreach { (name, plant, undo) =>
        plant()
        try refused(w, Refusal.RootAuthority)()
        catch { case e: Throwable => throw new AssertionError(s"$name: ${e.getMessage}", e) }
        finally undo()
        assertEquals(w.disk.keySet, before.keySet, name)
      }
      assertEquals(unstamped(w.disk), unstamped(before))
      controlSucceeds(w)
    } }
  }

  test("a change made while the lease is held is seen before the decision: a stamp, a replaced marker or lock, a removed marker") {
    timed("change under the lease") { installed { w =>
      val before = w.disk
      val parked = w.aside("parked")
      val changes: Vector[(String, () => Unit, () => Unit)] = Vector(
        ("stamp by another actor", () => w.root.publishHandoff(w.b, w.stamp), () => Files.delete(w.stampPath)),
        ("marker replaced by a copy", () => { Files.move(w.marker, parked); privateCopy(parked, w.marker) },
          () => { Files.delete(w.marker); Files.move(parked, w.marker); () }),
        ("lock replaced by a copy", () => { Files.move(w.lock, parked); privateCopy(parked, w.lock) },
          () => { Files.delete(w.lock); Files.move(parked, w.lock); () }),
        ("marker removed", () => { Files.move(w.marker, parked); () }, () => { Files.move(parked, w.marker); () })
      )
      changes.foreach { (name, plant, undo) =>
        w.events.clear()
        var changed = Map.empty[String, String]
        val pg = w.pg
        val result = run(w.lost(check = w.note("check") *> IO { plant(); changed = w.disk })(w.decision(())).attempt)
        try {
          assertEquals(refusal(result), Some(Refusal.RootAuthority), s"$name: $result")
          assertEquals(w.seen, Vector("check"), name)
          assertEquals(w.disk, changed, name)
          assertEquals(w.pg, pg, name)
        } finally scala.util.Try(undo())
      }
      assertEquals(unstamped(w.disk), unstamped(before))
      controlSucceeds(w)
    } }
  }

  test("a failing or cancelled candidates check is its own outcome; the decision does not run and the lease is released") {
    timed("candidates check") { installed { w =>
      val (disk, pg) = (w.disk, w.pg)
      val boom = new Boom
      val failed = run(w.lost(check = w.note("check") *> IO.raiseError(boom))(w.decision(())).attempt)
      assert(failed.left.exists(_ eq boom), failed.toString)
      // A failure of the caller's own check keeps its type: a refusal of the caller's is not rewritten.
      val own = run(w.lost(check = IO.raiseError(TransferFailure(Refusal.Placement)))(w.decision(())).attempt)
      assertEquals(refusal(own), Some(Refusal.Placement))
      val binding = run(w.lost(check = IO.raiseError(ByteFailure.Binding("the caller's")))(w.decision(())).attempt)
      assert(binding.left.exists(_.isInstanceOf[ByteFailure.Binding]), binding.toString)
      assertEquals(w.seen, Vector("check"))
      val cancelled = runBounded(for {
        entered <- Deferred[IO, Unit]
        fiber <- w.lost(check = entered.complete(()) *> IO.never[Unit])(w.decision(())).start
        _ <- awaitStarted(entered, fiber)
        held <- w.competitors
        _ <- fiber.cancel
        outcome <- fiber.join
      } yield (held, outcome))
      cancelled._1.foreach((who, r) => assert(busy(r), s"$who: $r"))
      assert(cancelled._2.isCanceled, cancelled._2.toString)
      assertEquals(w.seen, Vector("check"))
      assertEquals(w.disk, disk)
      assertEquals(w.pg, pg)
      w.events.clear()
      runBounded(w.competitors).foreach((who, r) => free(r))
    } }
  }

  test("a decision that fails or is cancelled releases the lease and leaves the directory as it was") {
    timed("decision failure") { installed { w =>
      val (disk, pg) = (w.disk, w.pg)
      val boom = new Boom
      val failed = run(w.lost()(w.note("decide") *> IO.raiseError[Unit](boom)).attempt)
      assert(failed.left.exists(_ eq boom), failed.toString)
      assertEquals(w.seen, Vector("check", "decide"))
      w.events.clear()
      runBounded(w.competitors).foreach((who, r) => free(r))
      w.events.clear()
      val cancelled = runBounded(for {
        entered <- Deferred[IO, Unit]
        fiber <- w.lost()(entered.complete(()) *> IO.never[Unit].onCancel(w.note("decide cancelled"))).start
        _ <- awaitStarted(entered, fiber)
        held <- w.competitors
        _ <- fiber.cancel
        outcome <- fiber.join
      } yield (held, outcome))
      cancelled._1.foreach((who, r) => assert(busy(r), s"$who: $r"))
      assert(cancelled._2.isCanceled, cancelled._2.toString)
      assertEquals(w.seen, Vector("check", "decide cancelled"))
      assertEquals(w.disk, disk)
      assertEquals(w.pg, pg)
      w.events.clear()
      runBounded(w.competitors).foreach((who, r) => free(r))
      controlSucceeds(w)
    } }
  }

  test("an unknown I/O failure is not a binding verdict") {
    timed("unknown failure") { installed { w =>
      val before = w.disk
      Files.setPosixFilePermissions(w.root.path, PosixFilePermissions.fromString("---------"))
      val result = try run(w.lost()(w.decision(())).attempt) finally Files.setPosixFilePermissions(w.root.path, PosixFilePermissions.fromString("rwx------"))
      assert(result.left.exists(_.isInstanceOf[ByteFailure.Io]), result.toString)
      assertEquals(w.seen, Vector.empty[String])
      assertEquals(w.disk, before)
      controlSucceeds(w)
    } }
  }
}
