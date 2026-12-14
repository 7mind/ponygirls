package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.storage.clickhouse.SuccessorRootLockProbe
import chronicle.storage.files.{BoundedBlocks, ByteFailure, DiskByteFixture, FileLayout, ObjectId, OwnerIdentity, OwnerScope,
  RootBinding, Sha256, Shard, WriterGeneration, WriterToken}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import chronicle.storage.transfer.{Fixtures as TransferFixtures}
import com.mongodb.client.{MongoClients, MongoDatabase}
import com.mongodb.client.model.{Filters, Updates}
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong}
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoEndpoint, MongoLimits, MongoStore, ServerSuite, TestDatabase}
import ponygirls.storage.StorageFailure
import scala.concurrent.Await
import scala.concurrent.duration.Duration
import scala.jdk.CollectionConverters.*
import scala.util.Using
import MongoTransferProtocolTest.{defaultSeed, open, prepare, Single}

/** A MongoDB store opens the directory that a completed transfer handed to it, or delivers nothing.
  *
  * FIXTURE-ONLY ASSUMPTION, as in `MongoTransferHandoffTest` (whose fixture is private and is copied here, not changed):
  * a Files standing cannot be reached by a transfer today, so `plant` rewrites the Verified standing of a real Store run,
  * in one write unit, into a Files Verified one whose placement is the binding of a REAL adopted directory (its archive is
  * the run's header archive, as the hand-off demands), and reads it back by a client of the fixture's own before the
  * product is called. The completion is the product's own `complete` with the exact hand-off. This is not evidence of a
  * PostgreSQL to MongoDB transfer of files. The stamp is published by the fixture. Damage done by hand below (a field, a
  * row, a link) is fault injection under the trusted service user: the resource does not claim to detect a coordinated
  * rewrite of the control document, the binding row and the stamp together. */
final class MongoSuccessorRootTest extends ServerSuite {
  private val ControlId = "target"
  private val BindingId = "archive"

  private def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
  private def timed[A](name: String)(body: => A): A = {
    val before = load; val started = System.nanoTime()
    try body finally println(f"successor MongoDB case '$name' completed in ${(System.nanoTime() - started) / 1e9}%.1f s, load $before -> $load")
  }

  // ---- the transfer's own run, as MongoTransferHandoffTest does it ----
  private def nextCopy(source: StoreRetirement, r: Reservation, progress: Progress): IO[ImportUnit] = progress.phase match {
    case Phase.Copy(kind, after) => source.exporting(Single)(_.page(kind, after)).map(ImportUnit.prepare(r, progress, _, Single))
    case _ => IO.raiseError(new AssertionError("not copying"))
  }
  private def copyAll(source: StoreRetirement, target: StoreImport, r: Reservation, at: Progress): IO[Progress] = at.phase match {
    case Phase.Copy(_, _) => nextCopy(source, r, at).flatMap(target.commit).flatMap(e => IO.defer(copyAll(source, target, r, e.next)))
    case _ => IO.pure(at)
  }
  private def fillAll(target: StoreImport, r: Reservation, at: Progress): IO[Progress] = at.phase match {
    case Phase.Ready => IO.pure(at)
    case _ => target.fill(r, at, Single).flatMap(e => IO.defer(fillAll(target, r, e.next)))
  }
  /** The product's own run of a Store archive to its Verified standing. */
  private def toVerified(db: TestDatabase): IO[Verified] = TransferFixtures.memory(defaultSeed, TransferFixtures.Options()).use { pair =>
    open(db).use { target => for {
      prepared <- prepare(pair.source, target, defaultSeed)
      (r, manifest) = prepared
      admission <- pair.source.exporting(Single)(target.preflight(r, manifest, _))
      _ <- target.reserve(admission)
      _ <- copyAll(pair.source, target, r, Progress.Initial).flatMap(fillAll(target, r, _))
      witness <- target.exporting(Single)(ReadbackWitness.scan(manifest, _, Single))
      verified <- target.verifyAt(r, witness)
    } yield verified }
  }

  // ---- raw access by a client of the fixture's own ----
  private def raw[A](db: TestDatabase)(use: MongoDatabase => A): A =
    Using.resource(MongoClients.create(db.server.uri))(client => use(client.getDatabase(db.name)))
  private def rowsOf(d: MongoDatabase, c: Collection) = d.getCollection(c.name, classOf[BsonDocument])
  private def row(db: TestDatabase, c: Collection, id: String): BsonDocument = db.rows(c.name).find(_.get("_id") == Doc.text(id)).get
  private def update(db: TestDatabase, c: Collection, id: String, change: Bson): Unit = raw(db)(d => { rowsOf(d, c).updateOne(Filters.eq("_id", id), change); () })
  private def replace(db: TestDatabase, c: Collection, original: BsonDocument): Unit =
    raw(db)(d => { rowsOf(d, c).replaceOne(Filters.eq("_id", original.get("_id")), original); () })
  private def remove(db: TestDatabase, c: Collection, id: String): Unit = raw(db)(d => { rowsOf(d, c).deleteOne(Filters.eq("_id", id)); () })
  private def restore(db: TestDatabase, c: Collection, original: BsonDocument): Unit = raw(db)(d => { rowsOf(d, c).insertOne(original); () })

  /** The Files Verified standing: see the fixture-only assumption above. */
  private def plant(db: TestDatabase, store: Verified, root: RootBinding): Verified = {
    val old = store.reservation
    val files = Placement.Files(root)
    val reservation = Reservation(Frozen(FreezeRequest(old.id, old.target, files), old.frozen.header.copy(placement = files)), old.root)
    val nonce = UUID.randomUUID()
    val verified = db.store().write { unit =>
      val held = MongoTransferJournal.current(unit).get
      val head = NativeHead(old.target, Math.incrementExact(unit.head),
        ByteBuffer.allocate(16).putLong(nonce.getMostSignificantBits).putLong(nonce.getLeastSignificantBits).array().toVector)
      unit.admit(3, 3)
      val next = held.copy(reservation = reservation, verifiedAt = Some(head), head = head)
      MongoTransferJournal.put(unit, next)
      MongoTransferJournal.anchor.in(unit).put(Doc("_id" -> Doc.text(ControlId), "binding" -> Doc.bytes(reservation.binding.bytes.toArray)))
      next.verified
    }
    assertEquals(verified.readHead, store.readHead)
    // Read back by the fixture's own client, not by the journal that wrote it.
    val doc = row(db, MongoTransferJournal.control, ControlId)
    assertEquals(doc.getString("mode").getValue, "Verified")
    val placement = doc.getDocument("source").getDocument("placement")
    assertEquals((placement.getInt32("version").getValue, placement.getString("archive").getValue, placement.getString("nonce").getValue,
      placement.getInt64("device").getValue, placement.getInt64("inode").getValue), (root.version, root.archive.toString, root.nonce.toString, root.device, root.inode))
    assertEquals(doc.getDocument("head").getBinary("nonce").getData.toVector, verified.verifiedHead.token)
    assertEquals(doc.getDocument("verified").getBinary("nonce").getData.toVector, verified.verifiedHead.token)
    assertEquals(db.rows(MongoTransferJournal.anchor.name).map(_.getBinary("binding").getData.toVector), Vector(verified.reservation.binding.bytes))
    assert(!doc.containsKey("handoff"))
    verified
  }

  /** A real adopted directory with one inherited object, a planted Files Verified standing for it, and the stamp of the exact
    * retirement published; not completed yet, no binding row. */
  private final case class Handed(root: RootBinding, v: Verified, ret: Retirement, exact: RootHandoff, inherited: ObjectId, data: Array[Byte], link: Path)

  private def stamp(dir: DiskByteFixture.Root, root: RootBinding, ret: Retirement): Unit =
    dir.publishHandoff(root, Sha256(RootAuthority.handoffDigest(root, ret).hex))
  private def listing(dir: DiskByteFixture.Root): Set[Path] = Using.resource(Files.list(dir.path))(_.iterator().asScala.toSet)

  private def handed(db: TestDatabase, dir: DiskByteFixture.Root): Handed = {
    val store = toVerified(db).unsafeRunSync()
    val root = dir.reserve(store.reservation.frozen.header.archive)
    dir.adopt(root)
    val v = plant(db, store, root)
    val ret = Retirement(v.reservation, v, UUID.randomUUID())
    val data = "inherited".getBytes(StandardCharsets.UTF_8)
    val token = WriterToken(OwnerIdentity(UUID.randomUUID(), OwnerScope.Writer, UUID.randomUUID()), WriterGeneration(UUID.randomUUID()), Shard(83))
    val inherited = Using.resource(dir.open(root)) { disk =>
      disk.withStaging(token)(disk.put(token, BoundedBlocks(data.length.toLong, None, Iterator.single(data))).id)
    }
    val before = listing(dir)
    stamp(dir, root, ret)
    val added = listing(dir) -- before
    assertEquals(added.size, 1)
    Handed(root, v, ret, RootAuthority.handoff(root, ret), inherited, data, added.head)
  }
  /** The product's own completion with the exact hand-off. */
  private def finish(db: TestDatabase, h: Handed): Complete = open(db).use(_.complete(h.v, h.ret, Some(h.exact))).unsafeRunSync()
  /** The archive's binding row, written after the completion by a unit of the store: the head moves on. */
  private def bind(db: TestDatabase, root: RootBinding): Unit = {
    val rows = MongoFilePlacement.bindingRows
    val store = db.store()
    store.direct.ensure(rows.name, rows.indexes)
    store.write { unit => unit.admit(1L, rows.entries.toLong); rows.in(unit).insert(MongoFilePlacement.bindingRow(root)) }
    assertEquals(db.rows(rows.name), Vector(MongoFilePlacement.bindingRow(root)))
  }

  private def enter(db: TestDatabase, dir: DiskByteFixture.Root, selected: RootBinding, seam: MongoSuccessorRoot.Seam = MongoSuccessorRoot.Seam.none) =
    MongoSuccessorRoot.resource(db.endpoint, ServerSuite.Limits, dir.location, selected, seam)

  private class Marks extends MongoSuccessorRoot.Seam {
    val begun = new AtomicInteger
    val spent = new AtomicLong
    val longest = new AtomicLong
    @volatile private var from = 0L
    override def before(): Unit = { begun.incrementAndGet(); from = System.nanoTime() }
    override def after(): Unit = {
      val took = System.nanoTime() - from
      spent.addAndGet(took)
      longest.accumulateAndGet(took, (a, b) => Math.max(a, b))
    }
  }
  /** Holds the observation numbered `at` before it reads anything: by then the open holds its lease. */
  private final class Park(at: Int) extends Marks {
    val parked = new CountDownLatch(1)
    val go = new CountDownLatch(1)
    override def before(): Unit = {
      if (begun.get() + 1 == at) { parked.countDown(); go.await() }
      super.before()
    }
  }

  /** Everything a refusal must leave as it was: the rows of the transfer and of the binding, the head, the directory. */
  private final case class Seen(rows: Map[String, Vector[BsonDocument]], head: Long, directory: Map[String, (Long, Int, Vector[Byte])])
  private def directory(dir: DiskByteFixture.Root): Map[String, (Long, Int, Vector[Byte])] = Using.resource(Files.walk(dir.path)) { walk =>
    walk.iterator().asScala.map { p =>
      val attributes = Files.readAttributes(p, "unix:ino,nlink")
      val content = if (Files.isRegularFile(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) Files.readAllBytes(p).toVector else Vector.empty[Byte]
      dir.path.relativize(p).toString -> ((attributes.get("ino").asInstanceOf[java.lang.Long].longValue, attributes.get("nlink").asInstanceOf[Integer].intValue, content))
    }.toMap
  }
  private def seen(db: TestDatabase, store: MongoStore, dir: DiskByteFixture.Root): Seen = Seen(
    Vector(MongoTransferJournal.control, MongoTransferJournal.anchor, MongoTransferJournal.journal, MongoFilePlacement.bindingRows, Layout.collection)
      .map(c => c.name -> db.rows(c.name)).toMap, store.read(_.head), directory(dir))

  private def refusalOf(result: Either[Throwable, Any]): Refusal = result match {
    case Left(error: TransferFailure) => error.code
    case Left(error) => throw error
    case Right(_) => fail("expected a refusal")
  }
  /** A typed refusal with no callback and nothing changed, in the database or in the directory. */
  private def denied(db: TestDatabase, store: MongoStore, dir: DiskByteFixture.Root, selected: RootBinding, code: Refusal): Unit = {
    val before = seen(db, store, dir)
    val delivered = new AtomicBoolean(false)
    assertEquals(refusalOf(enter(db, dir, selected).use(_ => IO(delivered.set(true))).attempt.unsafeRunSync()), code)
    assert(!delivered.get, "bytes were delivered")
    assertEquals(seen(db, store, dir), before)
  }

  private final case class Statements(count: Int, documents: Long, longestMs: Long, wall: Double)
  /** What the server's profiler saw of `run`; the case's own raw client is outside it. */
  private def profiled[A](db: TestDatabase)(run: => A): (A, Statements) = raw(db) { owned =>
    val profile = owned.getCollection("system.profile", classOf[BsonDocument])
    profile.drop()
    owned.runCommand(Doc("profile" -> Doc.int(2)))
    val started = System.nanoTime()
    val result = try run finally owned.runCommand(Doc("profile" -> Doc.int(0)))
    val wall = (System.nanoTime() - started) / 1e9
    val found = profile.find().iterator()
    val records = try found.asScala.toVector finally found.close()
    val ours = records.filterNot(p => Option(p.get("ns")).exists(_.asString().getValue == s"${db.name}.system.profile"))
    def number(p: BsonDocument, field: String): Long = Option(p.get(field)).map(_.asNumber().longValue()).getOrElse(0L)
    result -> Statements(ours.size, ours.map(number(_, "docsExamined")).sum, ours.map(number(_, "millis")).maxOption.getOrElse(0L), wall)
  }
  private def report(name: String, s: Statements, marks: Marks): Unit = {
    // The headroom: under half of production's unit (45 s) and statement (20 s) bounds.
    assert(marks.longest.get < MongoLimits.production.unit.toNanos / 2 && s.longestMs * 1000000L < MongoLimits.production.statement.toNanos / 2)
    println(f"successor MongoDB $name: ${marks.begun.get} observations (a snapshot unit and two catalogue reads each), observed ${marks.spent.get / 1e9}%.3f s, " +
      f"longest observation ${marks.longest.get / 1e9}%.3f s; profiler: ${s.count} statements, ${s.documents} documents examined, longest statement ${s.longestMs} ms; wall ${s.wall}%.3f s, load $load")
  }

  database.test("a Complete directory opens after the store moved on, under the shared lease, and reads its bytes; its release is complete") { db =>
    timed("open") { DiskByteFixture.unbound { dir =>
      val h = handed(db, dir)
      val done = finish(db, h)
      bind(db, h.root)
      val store = db.store()
      store.write(_.in("after_completion").insert(Doc("_id" -> Doc.text("serving"))))
      // The head is no longer the completion's: only the historical event, with its nonce, is the witness.
      assert(store.read(_.head) > done.head.generation)
      assertEquals(row(db, MongoTransferJournal.control, ControlId).getDocument("head").getBinary("nonce").getData.toVector, done.head.token)
      val probe = SuccessorRootLockProbe.on(dir.path)
      val marks = new Marks
      val acquired = new AtomicLong
      val started = System.nanoTime()
      val (disk, statements) = profiled(db) {
        enter(db, dir, h.root, marks).use { disk => IO.blocking {
          acquired.set(System.nanoTime() - started)
          disk
        }}.unsafeRunSync()
      }
      println(f"successor MongoDB open: acquisition and both observations until the bytes were delivered ${acquired.get / 1e9}%.3f s, of which store time ${marks.spent.get / 1e9}%.3f s")
      report("open", statements, marks)
      assertEquals(marks.begun.get, 2)
      intercept[ByteFailure.Binding](disk.read(h.inherited, 0, h.data.length))
      // Again after a later write, and the bytes are there during the resource only: the service lock is shared and held.
      store.write(_.in("after_completion_2").insert(Doc("_id" -> Doc.text("serving"))))
      enter(db, dir, h.root).use { reopened => IO.blocking {
        assertEquals(reopened.read(h.inherited, 0, h.data.length).toVector, h.data.toVector)
        probe.assertAvailable(shared = true, available = true)
        probe.assertAvailable(shared = false, available = false)
      }}.unsafeRunSync()
      probe.assertAvailable(shared = false, available = true)
    }}
  }

  database.test("a store that is not the target, an anchor that is not this reservation, a control that is not the exact Complete, or a head behind its completion refuse in the order of the checks") { db =>
    timed("store side") { DiskByteFixture.unbound { dir =>
      val h = handed(db, dir)
      finish(db, h)
      bind(db, h.root)
      val store = db.store()
      val control = MongoTransferJournal.control
      val anchor = MongoTransferJournal.anchor
      val control0 = row(db, control, ControlId)
      val anchor0 = row(db, anchor, ControlId)
      val binding0 = row(db, MongoFilePlacement.bindingRows, BindingId)
      def good(): Unit = enter(db, dir, h.root).use(_ => IO.unit).unsafeRunSync()
      good()

      // (2) a reservation that the anchor does not name; (3) does not answer while it does, and comes after it.
      update(db, anchor, ControlId, Updates.set("binding", Doc.bytes(Array.fill(32)(7.toByte))))
      denied(db, store, dir, h.root, Refusal.TargetChanged)
      update(db, control, ControlId, Updates.set("mode", Doc.text("Verified")))
      denied(db, store, dir, h.root, Refusal.TargetChanged)
      replace(db, anchor, anchor0)
      // (3) an unfinished control comes before the binding (4): even a missing binding row is not the answer.
      denied(db, store, dir, h.root, Refusal.NotReady)
      update(db, control, ControlId, Updates.set("mode", Doc.text("Disabled")))
      denied(db, store, dir, h.root, Refusal.Disabled)
      remove(db, MongoFilePlacement.bindingRows, BindingId)
      update(db, control, ControlId, Updates.set("mode", Doc.text("Reserved")))
      denied(db, store, dir, h.root, Refusal.NotReady)
      restore(db, MongoFilePlacement.bindingRows, binding0)
      replace(db, control, control0)
      // (3) a Complete mode with no hand-off, or another one, is no completion.
      update(db, control, ControlId, Updates.unset("handoff"))
      denied(db, store, dir, h.root, Refusal.RootAuthority)
      update(db, control, ControlId, Updates.set("handoff", Doc.text(UUID.randomUUID().toString)))
      denied(db, store, dir, h.root, Refusal.RootAuthority)
      replace(db, control, control0)
      // (3) a completion whose generation the store has not reached.
      update(db, control, ControlId, Updates.set("head.generation", Doc.long(store.read(_.head) + 10L)))
      denied(db, store, dir, h.root, Refusal.TargetChanged)
      replace(db, control, control0)
      good()

      // A failure of the store is the store's: nothing of the root changed, and it is no authority answer.
      val closed = Using.resource(new ServerSocket(0))(_.getLocalPort)
      val replicaSet = new com.mongodb.ConnectionString(db.server.uri).getRequiredReplicaSetName
      val away = MongoEndpoint(s"mongodb://127.0.0.1:$closed/?replicaSet=$replicaSet", db.name, None)
      val before = directory(dir)
      val delivered = new AtomicBoolean(false)
      val unreachable = MongoSuccessorRoot.resource(away, ServerSuite.Limits, dir.location, h.root).use(_ => IO(delivered.set(true))).attempt.unsafeRunSync()
      unreachable match {
        case Left(_: TransferFailure) | Right(_) => fail(s"expected a failure of the store, got $unreachable")
        case Left(error) => assert(error.isInstanceOf[ponygirls.mongodb.MongoFailure] || error.isInstanceOf[StorageFailure], error.toString)
      }
      assert(!delivered.get)
      assertEquals(directory(dir), before)

      // (1) the same database name, another runtime: the store collection made again has another identity.
      val runtime = new MongoTransferInventory(store, db.endpoint).inspect().runtime.get.name
      raw(db)(_.getCollection(runtime).drop())
      val next = db.store()
      denied(db, next, dir, h.root, Refusal.TargetChanged)
    }}
  }

  database.test("a binding row, a selection or a stamp that is missing, other or copied refuses; each repair opens again") { db =>
    timed("placement side") { DiskByteFixture.unbound { dir =>
      val h = handed(db, dir)
      finish(db, h)
      bind(db, h.root)
      val store = db.store()
      val rows = MongoFilePlacement.bindingRows
      val binding0 = row(db, rows, BindingId)
      def good(): Unit = enter(db, dir, h.root).use(_ => IO.unit).unsafeRunSync()
      good()

      // The one refusal that is measured: no binding row. Nothing is created in its place.
      remove(db, rows, BindingId)
      val marks = new Marks
      val (_, statements) = profiled(db) {
        assertEquals(refusalOf(enter(db, dir, h.root, marks).use(_ => IO.unit).attempt.unsafeRunSync()), Refusal.RootAuthority)
      }
      report("refusal (no binding row)", statements, marks)
      denied(db, store, dir, h.root, Refusal.RootAuthority)
      assertEquals(db.rows(rows.name), Vector.empty)
      restore(db, rows, binding0)
      // Another archive's binding, and a row that is no binding.
      replace(db, rows, Doc("_id" -> Doc.text(BindingId), "binding" -> Doc.bytes(h.root.copy(archive = UUID.randomUUID()).encode)))
      denied(db, store, dir, h.root, Refusal.RootAuthority)
      replace(db, rows, Doc("_id" -> Doc.text(BindingId), "binding" -> Doc.bytes(Array[Byte](1, 2, 3))))
      denied(db, store, dir, h.root, Refusal.RootAuthority)
      replace(db, rows, binding0)
      // The caller's own selection is not the imported binding, which is otherwise exact in the header and the row.
      denied(db, store, dir, h.root.copy(nonce = UUID.randomUUID()), Refusal.RootAuthority)
      good()

      // The stamp: missing, a copy of the marker in its place, and the stamp of another retirement.
      Files.delete(h.link)
      denied(db, store, dir, h.root, Refusal.RootAuthority)
      Files.copy(dir.path.resolve(FileLayout.Marker), h.link)
      denied(db, store, dir, h.root, Refusal.RootAuthority)
      Files.delete(h.link)
      val before = listing(dir)
      stamp(dir, h.root, h.ret.copy(transition = UUID.randomUUID()))
      val other = (listing(dir) -- before).head
      denied(db, store, dir, h.root, Refusal.RootAuthority)
      Files.delete(other)
      stamp(dir, h.root, h.ret)
      good()
      assertEquals(db.rows(rows.name), Vector(binding0))
    }}
  }

  database.test("a witness changed while the open holds its lease is caught by the second observation, before the bytes are exposed") { db =>
    timed("held") { DiskByteFixture.unbound { dir =>
      val h = handed(db, dir)
      finish(db, h)
      bind(db, h.root)
      val store = db.store()
      val probe = SuccessorRootLockProbe.on(dir.path)
      val control0 = row(db, MongoTransferJournal.control, ControlId)
      val binding0 = row(db, MongoFilePlacement.bindingRows, BindingId)
      /** Holds the second observation; `change` runs while the lease is held and the request waits. */
      def held(shared: Boolean = false)(change: => Unit): (Boolean, Either[Throwable, Unit]) = {
        val park = new Park(2)
        val delivered = new AtomicBoolean(false)
        val running = enter(db, dir, h.root, park).use(_ => IO(delivered.set(true))).attempt.unsafeToFuture()
        try {
          // Two outcomes: the hook, or the end of the request.
          while (!park.parked.await(10, TimeUnit.MILLISECONDS)) if (running.isCompleted) fail("the open ended before its second observation")
          if (shared) probe.assertAvailable(shared = true, available = true)
          probe.assertAvailable(shared = false, available = false)
          change
        } finally park.go.countDown()
        val result = Await.result(running, Duration.Inf).map(_ => ())
        (delivered.get, result)
      }

      // A later write of the store is not a change of authority: the head is not part of the repeated observation.
      val (kept, ordinary) = held(shared = true)(store.write(_.in("while_open").insert(Doc("_id" -> Doc.text("serving")))))
      assert(kept && ordinary.isRight, s"$kept $ordinary")
      // Each witness, changed after the first observation.
      val (noRow, a) = held()(remove(db, MongoFilePlacement.bindingRows, BindingId))
      assertEquals((noRow, refusalOf(a)), (false, Refusal.RootAuthority))
      restore(db, MongoFilePlacement.bindingRows, binding0)
      val (noStamp, b) = held()(Files.delete(h.link))
      assertEquals((noStamp, refusalOf(b)), (false, Refusal.RootAuthority))
      stamp(dir, h.root, h.ret)
      val (noNonce, c) = held()(update(db, MongoTransferJournal.control, ControlId, Updates.set("head.nonce", Doc.bytes(Array.fill(16)(9.toByte)))))
      assertEquals((noNonce, refusalOf(c)), (false, Refusal.RootAuthority))
      replace(db, MongoTransferJournal.control, control0)
      probe.assertAvailable(shared = false, available = true)
      enter(db, dir, h.root).use(_ => IO.unit).unsafeRunSync()
    }}
  }

  database.test("a Verified standing, with the directory and the stamp otherwise right, delivers nothing") { db =>
    timed("verified") { DiskByteFixture.unbound { dir =>
      val h = handed(db, dir)
      bind(db, h.root)
      denied(db, db.store(), dir, h.root, Refusal.NotReady)
    }}
  }

  database.test("a Store completion is the hand-off of no directory, whichever root is adopted and bound") { db =>
    timed("store completion") { DiskByteFixture.unbound { dir =>
      val verified = toVerified(db).unsafeRunSync()
      val root = dir.reserve(verified.reservation.frozen.header.archive)
      dir.adopt(root)
      val done = open(db).use(_.complete(verified, Retirement(verified.reservation, verified, UUID.randomUUID()), None)).unsafeRunSync()
      assertEquals(done.handoff, None)
      bind(db, root)
      denied(db, db.store(), dir, root, Refusal.RootAuthority)
    }}
  }
}
