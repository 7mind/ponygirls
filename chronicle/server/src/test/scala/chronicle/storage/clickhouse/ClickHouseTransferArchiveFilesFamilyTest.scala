package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{EpochWriter, Fixtures, MessageChain, PostgresLifecycle, ResumableSha256, Uploads, Wire as ChronicleWire}
import chronicle.api.{IngestReceipt, Message}
import chronicle.storage.files.{BoundedBlocks, CandidatePage, Cursor as DiskCursor, DiskImmutableBytes, FileLayout, ObjectId, OwnerIdentity,
  OwnerScope, RootBinding, Shard, WriterGeneration, WriterToken}
import chronicle.storage.transfer.{Backend, ExportView, ExportWitness, FreezeId, FreezeRequest, Frozen, NativeHead, ReadbackWitness, Refusal, Reservation,
  TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{ClickHouseEngine, Engines, RuntimeInventory, Wire, WireAnswer, WireLost, WireRequest}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The dark Files branch of the importer's Archive family (unit tf1). A directory archive's products are installed
  * from what the Files planning priced, and read back from what was installed, with no byte copied. Every plant is
  * made in the store's own stored form or in the directory, and read back before the product is called. */
final class ClickHouseTransferArchiveFilesFamilyTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHouseTransferArchiveFilesFamily.{Bound, Lender, Lent}
  import ClickHouseTransferExtentImport.{DirectoryInventory, MaxProofRows}
  import ClickHouseTransferFileExtentsRead.{BoundReader, borrowing}
  import ClickHouseTransferKindSeam.{Acknowledged, FrozenRecord, StageView}

  override val munitTimeout = ClickHouseAdapter.LegBound

  private val owner = "a"
  private val path = "raw.jsonl"
  private val base = utf8("{\"id\":\"base\"}\n")
  private val next = utf8("{\"id\":\"next\"}\n")
  private val tiny = utf8("{}\n")
  private val bucket = RawFiles.BucketBytes.toInt
  private val bounds = Bounds(2, BlockBytes)
  private def hash(b: Bytes): Digest = Digest.hash(b)
  private def ref(b: Bytes): ValueRef = ValueRef(b.size.toLong, hash(b))
  private def run[A](body: IO[A]): A = body.unsafeRunSync()
  private def hostLoad: String = scala.util.Try(Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')).getOrElse("unavailable")
  private def timed[A](name: String)(work: => A): A = {
    val start = System.nanoTime()
    val before = hostLoad
    try work finally println(s"tf1 $name: ${(System.nanoTime() - start) / 1000000} ms, load $before -> $hostLoad")
  }
  private def refusedAt(code: Refusal, kind: Kind)(body: => Any): Unit = {
    val caught = intercept[TransferFailure](body)
    assertEquals((caught.code, caught.kind), (code, Some(kind)))
  }
  private def refused(code: Refusal)(body: => Any): Unit = assertEquals(intercept[TransferFailure](body).code, code)

  // ---- the directory and what lends it ----

  private def put(disk: DiskImmutableBytes, id: UUID, parts: Vector[Bytes], shardAt: Int => Shard): Vector[Record.FileExtent] = {
    val file = FileId(ArchiveOrigin.Epoch(id), 0)
    var at = 0L
    parts.zipWithIndex.map { (part, i) =>
      val writer = UUID.randomUUID()
      val token = WriterToken(OwnerIdentity(id, OwnerScope.Writer, writer), WriterGeneration(writer), shardAt(i))
      val p = disk.withStaging(token)(disk.put(token, BoundedBlocks(part.size.toLong, None, Iterator(part.toArray))))
      val extent = new Record.FileExtent(file, at, p.id, 0L, p.length, hash(part), disk.binding)
      at += p.length
      extent
    }
  }
  private def objectPath(dir: Path, id: ObjectId): Path = dir.resolve(FileLayout.Objects).resolve(id.shard.hex).resolve(FileLayout.finalName(id))
  private final class Inventory(dir: Path, disk: DiskImmutableBytes) extends DirectoryInventory {
    var pages = 0
    var afterLast: () => Unit = () => ()
    def shards(): Vector[Shard] = Using.resource(Files.list(dir.resolve(FileLayout.Objects))) { entries =>
      entries.iterator().asScala.map(p => Shard(Integer.parseInt(p.getFileName.toString, 16))).toVector.sortBy(_.value)
    }
    def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = {
      pages += 1
      val found = disk.candidates(shard, after, limit)
      if (found.next.isEmpty && shards().lastOption.contains(shard)) afterLast()
      found
    }
  }
  private final class Observed(disk: DiskImmutableBytes) extends BoundReader {
    private val held = borrowing(disk)
    val binding: RootBinding = disk.binding
    var reads = 0L
    def requireUnchanged(): Unit = held.requireUnchanged()
    def read(id: ObjectId, offset: Long, length: Int): Array[Byte] = { reads += length; held.read(id, offset, length) }
  }
  /** One scoped lender: the reader and the inventory of the same disk, and an effectful standing check that the
    * case can turn into a refusal. */
  private final class Lease(disk: DiskImmutableBytes, dir: Path) extends Lender {
    val reader = new Observed(disk)
    val inventory = new Inventory(dir, disk)
    var standings = 0
    @volatile var changed = false
    inventory.afterLast = () => if (flipAfterLast) changed = true
    var flipAfterLast = false
    def borrowing[A](use: Lent => IO[A]): IO[A] =
      use(Lent(reader, inventory, IO { standings += 1; if (changed) throw TransferFailure(Refusal.RootAuthority) }))
  }

  // ---- the archives, as a frozen source exports them ----

  private final case class Archive(source: Record.Source, rows: Vector[Record.Revision], extents: Vector[Record.FileExtent], file: FileId,
      records: Vector[Record], raw: Bytes) {
    def id(i: Int): RevisionId = rows(i).id
  }
  /** One archive of `batches` (parts of one JSONL file, a revision to each batch) whose bytes lie in objects of the
    * directory. Session, epoch and bindings are different UUIDs. A last batch carries a message. */
  private def archive(disk: DiskImmutableBytes, batches: Vector[Vector[Bytes]], shardAt: Int => Shard = Shard.apply, hasMessage: Boolean = false): Archive = {
    val session = UUID.randomUUID()
    val parts = batches.flatten
    val made = if (parts.isEmpty) Vector.empty else put(disk, UUID.randomUUID(), parts, shardAt)
    val file = made.headOption.fold(FileId(ArchiveOrigin.Epoch(UUID.randomUUID()), 0))(_.file)
    val request = Fixtures.snapshot().copy(source = identity(), messages = Nil, files = Nil)
    val src = new Record.Source(session, owner, Uploads.sourceKey(request.source), batches.size, None, false)
    val message = Message("next", None, "user", "a native message", None, batches.map(_.size).sum - 1)
    val encoded = ChronicleWire.encode(Message.codecJson, message)
    var raw = Vector.empty[Byte]
    var parsed = 0
    val keyed = Vector.newBuilder[Record]
    val revisionFiles = Vector.newBuilder[Record]
    val receipts = Vector.newBuilder[Record]
    val rows = batches.zipWithIndex.map { (parts, i) =>
      raw ++= parts.flatten
      parts.foreach { bytes =>
        val json = io.circe.parser.parse(new String(bytes.toArray, UTF_8)).toOption.get
        json.hcursor.get[String]("id").toOption.foreach(value => keyed += Record.RecordKey(file.origin, parsed, hash(utf8(value))))
        parsed += 1
      }
      val carried = hasMessage && i == batches.size - 1
      val held = if (carried) List(message) else Nil
      val chain = MessageChain.extend(MessageChain.initial, held)
      val prefix = Prefix(held.size, parsed, raw.size.toLong, if (carried) utf8(encoded.noSpaces).size.toLong else 0L, if (carried) 1L else 0L,
        ResumableSha256().update(raw.toArray).state.toVector, Digest(chain.toVector), None)
      val rev = RevisionId(session, i + 1)
      revisionFiles += Record.RevisionFile(rev, 0, file, path, ref(raw))
      val ask = again(request, i).copy(digest = hash(raw).hex, messages = held)
      receipts += Record.IngestReceipt(owner, src.sourceKey, ask.requestId, hash(utf8(ask.requestId.toString)).hex,
        Value.SemanticJson(ChronicleWire.encode(IngestReceipt.codecJson, IngestReceipt(ask.requestId, session, i + 1, UUID.randomUUID()))))
      new Record.Revision(rev, UUID.randomUUID(), file.origin, Some(ask.digest),
        Value.SemanticJson(ChronicleWire.parse(EpochWriter.envelope(ask))), Some(prefix), held.size, 1)
    }
    val origin = Record.Origin(file.origin, session, Some(path), rows.last.messages, parsed)
    val messages = Vector.empty[Record] ++ Option.when(hasMessage)(Record.Message(file.origin, 0, message.id, Value.SemanticJson(encoded)))
    Archive(src, rows, made, file, Vector(src, origin, Record.File(file, ref(raw))) ++ rows ++ revisionFiles.result() ++ keyed.result() ++
      messages ++ receipts.result(), raw)
  }
  /** A source whose life was purged: its mapping and its tombstone, with the one receipt that names its revision. */
  private def purged(): Vector[Record] = {
    val session = UUID.randomUUID()
    val request = Fixtures.snapshot().copy(source = identity(), messages = Nil, files = Nil)
    val id = UUID.randomUUID()
    Vector(new Record.Source(session, owner, Uploads.sourceKey(request.source), 1, None, true),
      Record.IngestReceipt(owner, Uploads.sourceKey(request.source), id, hash(utf8("purged")).hex,
        Value.SemanticJson(ChronicleWire.encode(IngestReceipt.codecJson, IngestReceipt(id, session, 1, UUID.randomUUID())))))
  }

  private def sealRecords(header: Header, rows: Vector[Record]): SealedManifest = seal(header, Kind.values.toVector.map { kind =>
    val acc = new KindAccumulator(kind)
    rows.filter(_.kind == kind).sortBy(key)(using keyOrder).foreach(acc.add)
    acc.finish()
  })
  private final class FrozenStream(val witness: ExportWitness, rows: Vector[Record], size: Int) extends ExportView {
    private val byKind = rows.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
    var pages = 0
    def validateClosure: IO[Unit] = IO.unit
    def requireUnchanged: IO[Unit] = IO.unit
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(new UnsupportedOperationException("a Files archive has no wire bytes"))
    def page(kind: Kind, after: Option[Cursor]): IO[Page] = IO {
      pages += 1
      val all = byKind.getOrElse(kind, Vector.empty)
      val from = after.fold(0) { c =>
        val last = c.position.asInstanceOf[CursorPosition.Keyset].last
        all.indexWhere(r => keyOrder.gt(key(r), last)) match { case -1 => all.size; case i => i }
      }
      val taken = all.slice(from, from + size)
      Page(taken, Option.when(from + size < all.size)(Cursor(kind, witness.snapshot, CursorPosition.Keyset(key(taken.last)))))
    }
  }
  /** The sealed pair of one frozen archive whose bytes lie in `root`. */
  private final class Sealed(val root: RootBinding, db: RuntimeInventory, val archives: Vector[Archive], extra: Vector[Record] = Vector.empty,
      freeze: FreezeId = FreezeId(UUID.randomUUID())) {
    val records: Vector[Record] = archives.flatMap(a => a.records ++ a.extents) ++ extra
    private val proof = hash(Vector.empty)
    val header = Header(PostgresLifecycle.searchFillSchema._2, root.archive, freeze.value, Instant.EPOCH, Placement.Files(root), proof, proof, proof, proof)
    val frozen = Frozen(FreezeRequest(freeze, TargetId(db.identity(), db.database, Backend.ClickHouse), Placement.Files(root)), header)
    val manifest = sealRecords(header, records)
    val reservation = Reservation(frozen, manifest.root)
    def stream(size: Int = 2): FrozenStream = new FrozenStream(ExportWitness.Source(frozen), records, size)
    /** The same bytes and root under another reservation. */
    def elsewhere(): Sealed = new Sealed(root, db, archives, extra)
  }
  private def native(fixture: ClickHouseFixture): RuntimeInventory = new RuntimeInventory(fixture.db.direct, fixture.db.name, Engines.Units)
  private def physical(db: RuntimeInventory) =
    (db.current(), ("control" +: ChronicleTables.SegmentTables.map(_.name)).map(name => name -> db.occupied(name)))
  private def reserve(engine: ClickHouseEngine, files: Sealed): Unit = {
    run(engine.createTables(ChronicleTables.SegmentTables))
    run(engine.write { v =>
      assertEquals(v.head, 0L)
      v.put(ClickHouseTransferRows.state(files.reservation, serving = false))
    })
  }
  private def witness(db: RuntimeInventory, reservation: Reservation): ExportWitness.Target = {
    val head = db.current().get
    ExportWitness.Target(reservation, NativeHead(reservation.target, head.sequence, utf8(head.id)))
  }
  private def planned(f: ClickHouseFixture, files: Sealed, lease: Lease, stream: Option[ExportView] = None): Bound =
    run(ClickHouseTransferArchiveFilesFamily.plan(files.reservation, files.manifest, stream.getOrElse(files.stream()), bounds, f.limits, lease))

  // ---- what the controller does with a family, by hand ----

  private final class Staged(val binding: Digest, records: Vector[Record]) extends StageView {
    val bounds: Bounds = Bounds.Production
    private val ordered = records.sortBy(key)(using keyOrder)
    def get(target: Link): Option[Record] = target match { case Link.Exact(k) => records.find(key(_) == k); case _ => None }
    def next(kind: Kind, prefix: Vector[Part], after: Option[Key]): Option[Record] =
      ordered.find(r => r.kind == kind && key(r).parts.startsWith(prefix) && after.forall(a => keyOrder.gt(key(r), a)))
    def group(kind: Kind, prefix: Vector[Part]): Vector[Record] = ordered.filter(r => r.kind == kind && key(r).parts.startsWith(prefix))
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock = throw new NoSuchElementException(parent.toString)
  }
  private def family(f: ClickHouseFixture, bound: Bound, lease: Lease, db: RuntimeInventory) =
    bound.family(lease.reader, db, Engines.config(f.db, Engines.Units), Bounds.Production)

  /** Promote one focus as the controller does: stage each insert under a fresh name, then name the acknowledgements. */
  private def promote(engine: ClickHouseEngine, fam: ClickHouseTransferArchiveFilesFamily, staged: StageView, row: Record,
      tamper: Vector[Acknowledged] => Vector[Acknowledged] = acks => acks): Vector[Acknowledged] = {
    val begun = System.nanoTime()
    try unit(engine, fam, staged, row, tamper) finally { longestUnit = longestUnit.max((System.nanoTime() - begun) / 1000000) }
  }
  private def unit(engine: ClickHouseEngine, fam: ClickHouseTransferArchiveFilesFamily, staged: StageView, row: Record,
      tamper: Vector[Acknowledged] => Vector[Acknowledged]): Vector[Acknowledged] = run(engine.write { v =>
    val promotion = fam.promote(v, staged, row, None)
    val acks = promotion.inserts.map { i =>
      val stage = v.staging.open(i.table, i.namespace, i.source)
      stage.insert(i.rows)
      Acknowledged(i.table, i.namespace, i.source, v.record(stage))
    }
    promotion.install(v, tamper(acks))
    acks
  })
  private def installAll(engine: ClickHouseEngine, bound: Bound, fam: ClickHouseTransferArchiveFilesFamily, files: Sealed): Unit = {
    run(engine.write(v => bound.installRoot(v)))
    val staged = new Staged(files.reservation.binding, files.records)
    val own = files.records.filter(r => fam.kinds(r.kind))
    // Every staged focus is validated and every origin covered before the first product is named.
    own.foreach(r => assertEquals(fam.validate(staged, r, None), None))
    var position = Option.empty[Bytes]
    var covering = true
    while (covering) { position = fam.coverage(staged, position); covering = position.nonEmpty }
    // Only these kinds have products to install; the others promote nothing.
    own.filter(r => Set[Kind](Kind.Source, Kind.Revision, Kind.IngestReceipt)(r.kind))
      .sortBy(key)(using keyOrder).sortBy(_.kind.id).foreach(promote(engine, fam, staged, _))
  }
  private def user(engine: ClickHouseEngine): Unit = run(engine.write(_.put(UserRow.row(StoredUser(owner, "login-a", true, false, "credential")))))

  private def exported(engine: ClickHouseEngine, fam: ClickHouseTransferArchiveFilesFamily, at: ExportWitness.Target, size: Bounds): ExportView = new ExportView {
    val witness: ExportWitness = at
    def requireUnchanged: IO[Unit] = IO.unit
    def validateClosure: IO[Unit] = {
      def loop(position: Option[Bytes]): IO[Unit] = engine.read(v => fam.checkProducts(v, at, position, size)).flatMap(_.fold(IO.unit)(n => IO.defer(loop(Some(n)))))
      loop(None)
    }
    def page(kind: Kind, after: Option[Cursor]): IO[Page] =
      if (fam.kinds(kind)) engine.read(v => fam.page(v, at, kind, after, size)) else IO.pure(Page(Vector.empty, None))
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = engine.read(v => fam.fileWindow(v, at, file, offset, length))
  }
  private def readback(engine: ClickHouseEngine, fam: ClickHouseTransferArchiveFilesFamily, files: Sealed, db: RuntimeInventory, size: Bounds): Unit =
    run(ReadbackWitness.scan(files.manifest, exported(engine, fam, witness(db, files.reservation), size), size).void)

  private final class Meter(underlying: Wire) extends Wire {
    var statements = 0L; var rows = 0L; var bytes = 0L; var reply = 0L; var slowest = 0L; var inserts = 0L
    var blockBytes = 0L; var blockRows = 0L; var stages = 0L
    def reset(): Unit = { statements = 0; rows = 0; bytes = 0; reply = 0; slowest = 0; inserts = 0; blockBytes = 0; blockRows = 0; stages = 0 }
    def send(request: WireRequest): WireAnswer = {
      val sql = ClickHouseFixture.text(request)
      val before = System.nanoTime()
      val answer = underlying.send(request)
      val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
      def measure(field: String): Long = summary.flatMap(c => c.get[Long](field).toOption.orElse(c.get[String](field).toOption.flatMap(_.toLongOption))).getOrElse(0L)
      statements += 1; rows += measure("read_rows"); bytes += measure("read_bytes"); reply = reply.max(answer.body.length.toLong)
      if (sql.startsWith("INSERT")) inserts += 1
      if (sql.startsWith("INSERT INTO control ")) { blockBytes = blockBytes.max(request.body.length.toLong); blockRows = blockRows.max(request.body.count(_ == '\n'.toByte).toLong) }
      else if (sql.startsWith("INSERT")) stages += 1
      slowest = slowest.max((System.nanoTime() - before) / 1000000)
      answer
    }
  }

  // ---- 1. the root ----

  test("tf1 an empty Files archive installs exactly one ready root; a lost reply is no receipt and a landed block is found only as the committed state") { timed("tf1 empty root") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      val rootBlock = (request: WireRequest) => ClickHouseFixture.text(request).startsWith("INSERT INTO control ") &&
        new String(request.body, UTF_8).contains("\"kind\":\"" + ChronicleKinds.FileRoot.name + "\"")
      // After an unknown outcome the engine is spent: each turn is a fresh engine reading what the store holds.
      val engine = fixture.over(inner => new Wire {
        def send(request: WireRequest): WireAnswer = {
          if (rootBlock(request)) throw new java.io.IOException("test stop: the root block is never sent")
          inner.send(request)
        }
      })
      val landing = fixture.over(inner => new Wire {
        def send(request: WireRequest): WireAnswer = {
          if (rootBlock(request)) { inner.send(request); throw new java.io.IOException("test stop: the root block landed and its reply is lost") }
          inner.send(request)
        }
      })
      val db = native(fixture)
      Using.resource(directory.openExclusive(root)) { disk =>
        val files = new Sealed(root, db, Vector.empty)
        reserve(engine, files)
        val lease = new Lease(disk, directory.path)
        val bound = planned(fixture, files, lease)
        assertEquals(bound.rootProduct, ClickHouseFileRows.rootRow(ClickHouseFileRows.Root(root, ready = true)))
        assertEquals(bound.rootCost.versions, 1L)
        assert(lease.standings >= 2)
        val before = (db.current(), fixture.db.rows("SELECT count() AS n FROM control WHERE kind = 'commit'").head.whole("n"))
        // The reply of the first block is lost before the block reaches the server: no root, and no success.
        def attempt(on: ClickHouseEngine) = run(on.write(v => bound.installRoot(v)).attempt)
        val first = attempt(engine)
        assertEquals(first.left.toOption.collect { case e: StorageFailure => e.failureClass }, Some(StorageFailureClass.OutcomeUnknown))
        def roots() = fixture.db.rows(s"SELECT count() AS n FROM control WHERE kind = '${ChronicleKinds.FileRoot.name}'").head.whole("n")
        assertEquals(roots(), 0L)
        assertEquals(db.current(), before._1)
        // The turn after an unknown outcome is taken from what is read there: the block lands, its reply is lost.
        val second = attempt(landing)
        assertEquals(second.left.toOption.collect { case e: StorageFailure => e.failureClass }, Some(StorageFailureClass.OutcomeUnknown))
        // Reopen: exactly one ready root, at exactly one committed transition.
        val reopened = fixture.engine()
        assertEquals(run(reopened.read(v => ClickHouseFileRows.archiveRoot(v))), Some(ClickHouseFileRows.Root(root, ready = true)))
        assertEquals(roots(), 1L)
        assertEquals(fixture.db.rows("SELECT count() AS n FROM control WHERE kind = 'commit'").head.whole("n"), before._2 + 1L)
        user(reopened)
        val fam = family(fixture, bound, lease, db)
        readback(reopened, fam, files, db, bounds)
        run(bound.verify(witness(db, files.reservation), reopened, db, lease))
        // A different root row under the reservation is not installed over the ready one.
        run(reopened.write(v => v.put(ClickHouseFileRows.rootRow(ClickHouseFileRows.Root(root, ready = false)))))
        refused(Refusal.WrongReservation)(run(reopened.write(v => bound.installRoot(v))))
      }
    }
  }}

  /** What a promotion acknowledged last, also when its block then failed. */
  private var last = Vector.empty[Acknowledged]
  private var longestUnit = 0L

  /** The frozen stream as the controller's preflight sees it: beside the family's own kinds it carries its owner's user. */
  private def costs(fam: ClickHouseTransferArchiveFilesFamily, files: Sealed): Map[Key, ClickHouseTransferKindSeam.Cost] = {
    val view = new FrozenStream(ExportWitness.Source(files.frozen), files.records :+ Record.User(owner, "login-a", true, "credential"), 2)
    val priced = run(fam.admitFrozen(view, files.manifest))
    val frozen = new FrozenRecord {
      def source: ExportView = view
      def block(field: ValueField, offset: Long): IO[Record.ValueBlock] = IO.raiseError(new NoSuchElementException(field.toString))
    }
    files.records.filter(r => fam.kinds(r.kind)).map(r => key(r) -> run(priced.cost(r, frozen))).toMap
  }
  private def rawWindow(engine: ClickHouseEngine, fam: ClickHouseTransferArchiveFilesFamily, at: ExportWitness.Target, a: Archive, from: Long, length: Int): Bytes =
    run(engine.read(v => fam.fileWindow(v, at, a.file, from, length)))

  // ---- 2. two origins, an append over a shared prefix, source products, every window ----

  test("tf1 two origins, an appended prefix and the source products install from the plan and read back to the sealed manifest") { timed("tf1 multi-cut round trip") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      val meter = new Meter(fixture.db.wire())
      val engine = fixture.over(_ => meter)
      val db = native(fixture)
      val start = "{\"id\":\"next\",\"text\":\""
      val end = "😀\"}\n"
      // 2 * bucket - 40 bytes: the last 24 bytes of the cut lie in the last two objects, which is the tail the native revision does not keep.
      val total = 2 * bucket - 40
      val large = utf8(start + ("x" * (total - base.size - 2 * tiny.size - utf8(start + end).size)) + end)
      Using.resource(directory.openExclusive(root)) { disk =>
        val a = archive(disk, Vector(Vector(base), Vector(tiny, large, tiny)), hasMessage = true)
        val b = archive(disk, Vector(Vector(next)), _ => Shard(5))
        val files = new Sealed(root, db, Vector(a, b), purged())
        assertEquals(a.raw.size, total)
        reserve(engine, files)
        user(engine)
        val lease = new Lease(disk, directory.path)
        val bound = planned(fixture, files, lease)
        val fam = family(fixture, bound, lease, db)
        // Priced before anything is named: a revision at the planner's own charge, the rest from the family's plans.
        val priced = costs(fam, files)
        files.records.collect { case r: Record.Revision => assertEquals(priced(key(r)), bound.planned.revisions(r.id)) }
        files.records.collect { case s: Record.Source => assert(priced(key(s)).versions > 0L, s.toString) }
        assertEquals(priced(key(a.records.collect { case m: Record.Message => m }.head)), ClickHouseTransferKindSeam.Cost(0, 0, 0, 0, 0, Vector.empty, 0, Set.empty, 0))
        val before = db.current()
        installAll(engine, bound, fam, files)
        assert(db.current() != before)
        // What was installed is the sealed manifest again, read through pages of one record, with no wire byte.
        val at = witness(db, files.reservation)
        meter.reset()
        readback(engine, fam, files, db, Bounds(1, BlockBytes))
        println(s"tf1 readback: ${meter.statements} statements, ${meter.rows} physical rows, ${meter.bytes} physical bytes, ${meter.reply} peak reply bytes, slowest statement ${meter.slowest} ms")
        run(bound.verify(at, engine, db, lease))
        // The extents come out once, in canonical key order across both origins, under the export snapshot cursor.
        val extents = Vector.newBuilder[Record]
        var cursor = Option.empty[Cursor]
        var more = true
        while (more) {
          val page = run(engine.read(v => fam.page(v, at, Kind.FileExtent, cursor, Bounds(1, BlockBytes))))
          extents ++= page.records
          cursor = page.next
          more = cursor.nonEmpty
        }
        assertEquals(extents.result(), (a.extents ++ b.extents).sortBy(key)(using keyOrder).map(e => e: Record))
        // Windows across objects, across a proof bucket and across the tail; the whole file against its digest.
        assertEquals(rawWindow(engine, fam, at, a, base.size - 2L, 7), a.raw.slice(base.size - 2, base.size + 5))
        assertEquals(rawWindow(engine, fam, at, a, bucket - 3L, 7), a.raw.slice(bucket - 3, bucket + 4))
        assertEquals(rawWindow(engine, fam, at, a, total - 30L, 30), a.raw.takeRight(30))
        assertEquals(rawWindow(engine, fam, at, a, 0L, total), a.raw)
        // The parents interface returns the cut with the whole resumable state, of which the native row keeps no tail.
        val parents = bound.parents(lease.reader)
        assertEquals(parents.placement, Placement.Files(root))
        run(engine.read { v =>
          {
            (a.rows ++ b.rows).foreach { r =>
              val Some((revision, held)) = parents.revision(v, r.id): @unchecked
              assertEquals(encode(revision), encode(r))
              assertEquals(held.size, 1)
              val native = RevRow.value(v.get(ChronicleKinds.Rev.name, RevRow.key(r.id.session, r.id.revision)).get)
              val tail = r.prefix.get.rawState.drop(40)
              assertEquals(tail.size, ClickHouseFilePlacement.pendingBytes(r.prefix.get.rawBytes))
              assert(RevRow.rawEncoding(native.rawState)._2.exists(_.length == 80))
              assert(!native.rawState.exists(_.contains(Content.hex(tail.toArray))) || tail.isEmpty)
            }
            val gone = files.records.collectFirst { case s: Record.Source if s.tombstone => s }.get
            assertEquals(parents.revision(v, RevisionId(gone.session, 1)), None)
            assertEquals(parents.revision(v, RevisionId(UUID.randomUUID(), 1)), None)
          }
        })
        // The tombstone's products and every live source's are what the planner's rows say, read from the target.
        val stored = run(engine.read(v => (ChronicleKinds.Rev.name -> v.range(ponygirls.clickhouse.KeyRange(ChronicleKinds.Rev.name, "", None, 16, reverse = false)))))
        assertEquals(stored._2.map(_.key).toSet, (a.rows ++ b.rows).map(r => RevRow.key(r.id.session, r.id.revision)).toSet)
        assertEquals(stored._2.map(r => r.key -> r).toMap, (a.rows ++ b.rows).map(r => RevRow.key(r.id.session, r.id.revision) -> bound.planned.prepared.revisions(r.id).row).toMap)
      }
    }
  }}

  // ---- 3. substitution, revocation, reopening ----

  private val Fabricated = "9999999999999-99999999-9999-9999-9999-999999999999"
  private def revisionCommit(request: WireRequest): Boolean = ClickHouseFixture.text(request).startsWith("INSERT INTO control ") &&
    new String(request.body, UTF_8).contains("\"kind\":\"" + ChronicleKinds.Rev.name + "\"")

  test("tf1 a substituted stage name, another reservation, a changed standing and an unknown outcome name or commit nothing the plan did not price") { timed("tf1 substitution revoke reopen") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      // Engine A never sends the first revision block; engine B lets the first through and loses the reply of the second
      // after it landed. An engine is spent by an unknown outcome, so each turn after one takes a fresh engine.
      val engine = fixture.over(inner => new Wire {
        def send(request: WireRequest): WireAnswer = {
          if (revisionCommit(request)) throw new java.io.IOException("test stop: the first revision block is never sent")
          inner.send(request)
        }
      })
      val later = fixture.over(inner => new Wire {
        private val seen = new java.util.concurrent.atomic.AtomicInteger(0)
        def send(request: WireRequest): WireAnswer = {
          if (revisionCommit(request) && seen.incrementAndGet() == 2) { inner.send(request); throw new java.io.IOException("test stop: the block landed and its reply is lost") }
          inner.send(request)
        }
      })
      val reopened = fixture.engine()
      val db = native(fixture)
      Using.resource(directory.openExclusive(root)) { disk =>
        // Messages, keyed records and fragments of the second revision are three stages; the first has keys only.
        val a = archive(disk, Vector(Vector(base), Vector(next)), hasMessage = true)
        val files = new Sealed(root, db, Vector(a))
        reserve(engine, files)
        user(engine)
        val lease = new Lease(disk, directory.path)
        val bound = planned(fixture, files, lease)
        val fam = family(fixture, bound, lease, db)
        val staged = new Staged(files.reservation.binding, files.records)
        run(engine.write(v => bound.installRoot(v)))
        val source = files.records.collectFirst { case s: Record.Source => s }.get
        promote(engine, fam, staged, source)
        val first = a.rows(0)
        val second = a.rows(1)
        assertEquals(bound.planned.prepared.revisions(second.id).plan.inserts.map(_.table).toSet,
          Set(ChronicleTables.Messages, ChronicleTables.Records, ChronicleTables.Fragments))
        val unchanged = physical(db)
        def revisionRow(r: Record.Revision) = run(reopened.read(v => (v.get(ChronicleKinds.Rev.name, RevRow.key(r.id.session, r.id.revision)))))
        // A same-width name that no stage carries, and the sized name of the price, are named by no segment.
        def named(acks: Vector[Acknowledged]) = acks.map(_.copy(id = Fabricated))
        def taking(change: Vector[Acknowledged] => Vector[Acknowledged]): Unit = run(engine.write { v =>
          val promotion = fam.promote(v, staged, first, None)
          val acks = promotion.inserts.map { i =>
            val stage = v.staging.open(i.table, i.namespace, i.source)
            stage.insert(i.rows)
            Acknowledged(i.table, i.namespace, i.source, v.record(stage))
          }
          promotion.install(v, change(acks))
        })
        val insert = bound.planned.prepared.revisions(first.id).plan.inserts.head
        assertEquals(run(reopened.read(v => (v.staged(insert.table, insert.namespace, insert.source, Fabricated, 0L, 1)))), Vector.empty)
        refusedAt(Refusal.MissingLink, Kind.Revision)(taking(named))
        refusedAt(Refusal.InvalidRecord, Kind.Revision)(taking(_.map(_.copy(id = ClickHouseTransferRows.SizedStage))))
        assertEquals(revisionRow(first), None)
        assertEquals(run(reopened.read(v => (v.range(ponygirls.clickhouse.KeyRange(ChronicleKinds.Seg.name, "", None, 4, reverse = false))))), Vector.empty)
        assertEquals(db.current(), unchanged._1)
        // The first revision's block is lost before it lands. Nothing is there to find; the retry stages a fresh name.
        val lostFirst = intercept[StorageFailure](promoteAndRemember(engine, fam, staged, first))
        assertEquals(lostFirst.failureClass, StorageFailureClass.OutcomeUnknown)
        val oldNames = last.map(_.id)
        assertEquals(revisionRow(first), None)
        promoteAndRemember(later, fam, staged, first)
        val segment = SegRow.value(run(reopened.read(v => (v.get(ChronicleKinds.Seg.name, ChronicleKinds.Seg.key(first.id.session, RevRow.value(revisionRow(first).get).epoch, 0)).get))))
        assertEquals(segment.stages.filter(_.nonEmpty), last.map(_.id))
        assert(segment.stages.forall(n => !oldNames.contains(n)))
        // The second revision's block lands and its reply is lost: the reopened target holds exactly what was acknowledged,
        // and the same focus is not installed a second time.
        val lostSecond = intercept[StorageFailure](promoteAndRemember(later, fam, staged, second))
        assertEquals(lostSecond.failureClass, StorageFailureClass.OutcomeUnknown)
        val acknowledged = last
        val landed = RevRow.value(run(reopened.read(v => (v.get(ChronicleKinds.Rev.name, RevRow.key(second.id.session, second.id.revision)).get))))
        val landedSegment = SegRow.value(run(reopened.read(v => (v.get(ChronicleKinds.Seg.name, ChronicleKinds.Seg.key(second.id.session, landed.epoch, landed.segments - 1)).get))))
        assertEquals(landedSegment.stages.filter(_.nonEmpty).toSet, acknowledged.map(_.id).toSet)
        val settled = physical(db)
        refusedAt(Refusal.Duplicate, Kind.Revision)(promote(reopened, fam, staged, second))
        assertEquals(physical(db), settled)
        files.records.collect { case r: Record.IngestReceipt => r }.foreach(promote(reopened, fam, staged, _))
        readback(reopened, fam, files, db, bounds)
        run(bound.verify(witness(db, files.reservation), reopened, db, lease))

        // The same bytes and root under another reservation prove nothing for this one.
        val other = files.elsewhere()
        assertNotEquals(other.reservation, files.reservation)
        refused(Refusal.WrongReservation)(run(ClickHouseTransferArchiveFilesFamily.plan(other.reservation, files.manifest, files.stream(), bounds, fixture.limits, lease)))
        refused(Refusal.WrongReservation)(run(bound.verify(witness(db, other.reservation), reopened, db, lease)))
        refused(Refusal.WrongReservation)(run(fam.admitFrozen(other.stream(), other.manifest)))
        refused(Refusal.WrongReservation)(fam.validate(new Staged(other.reservation.binding, other.records), first, None))
        refused(Refusal.WrongReservation)(run(reopened.read(v => (fam.page(v, witness(db, other.reservation), Kind.Revision, None, bounds)))))
        // A standing that changed after the last inventory page is not proof: planning yields nothing to commit.
        val unstable = new Lease(disk, directory.path)
        unstable.flipAfterLast = true
        val head = physical(db)
        refused(Refusal.RootAuthority)(planned(fixture, files, unstable))
        assert(unstable.changed)
        assertEquals(physical(db), head)

        // Damage in the store's own form: one native object ID replaced by an equal-content one. Windows still match
        // (the bytes are the same); the extent record and the committed inverse do not.
        val e = a.extents.head
        val moved = ObjectId(e.objectId.high, e.objectId.low ^ 1L)
        Files.copy(objectPath(directory.path, e.objectId), objectPath(directory.path, moved), java.nio.file.StandardCopyOption.COPY_ATTRIBUTES)
        val object0 = run(reopened.read(v => (v.get(ChronicleKinds.FileObject.name, ChronicleKinds.FileObject.key(ClickHouseFileRows.keyId(e.objectId))).get)))
        val entry = ClickHouseFileRows.entry(root, object0)
        val proofs = run(reopened.read(v => (v.range(ponygirls.clickhouse.KeyRange(ChronicleKinds.FileSpan.name, "", None, 16, reverse = false))))).filter(_.columns.s1 == ClickHouseFileRows.keyId(e.objectId).toString)
        run(reopened.write { v =>
          v.delete(object0.kind, object0.key)
          v.delete(ChronicleKinds.FileOwned.name, ChronicleKinds.FileOwned.key(a.source.session, ClickHouseFileRows.keyId(e.objectId)))
          proofs.foreach(p => v.delete(p.kind, p.key))
          v.put(ClickHouseFileRows.objectRow(root, entry.copy(id = moved)))
          v.put(ClickHouseFileRows.owned(a.source.session, moved))
          proofs.foreach { p =>
            val old = ClickHouseFileRows.sliceProof(a.source.session, entry.owner.get.epoch, 0, p.key, p.columns.s1, p.columns.n1, p.body)
            v.put(ClickHouseFileRows.span(a.source.session, entry.owner.get.epoch, 0, old.copy(id = moved)))
          }
        })
        // Read back independently: the new name is there, the old is gone, and both directory files hold the same bytes.
        assert(run(reopened.read(v => (v.get(ChronicleKinds.FileObject.name, ChronicleKinds.FileObject.key(ClickHouseFileRows.keyId(moved))).nonEmpty))))
        assertEquals(run(reopened.read(v => (v.get(ChronicleKinds.FileObject.name, object0.key)))), None)
        assertEquals(Files.readAllBytes(objectPath(directory.path, moved)).toVector, base)
        val at = witness(db, files.reservation)
        assertEquals(run(reopened.read(v => (fam.fileWindow(v, at, a.file, 0L, base.size)))), base)
        refused(Refusal.ManifestMismatch)(readback(reopened, fam, files, db, bounds))
        refused(Refusal.ManifestMismatch)(run(bound.verify(at, reopened, db, lease)))
        assertEquals(Files.readAllBytes(objectPath(directory.path, e.objectId)).toVector, base)
      }
    }
  }}
  private def promoteAndRemember(engine: ClickHouseEngine, fam: ClickHouseTransferArchiveFilesFamily, staged: StageView, row: Record): Unit =
    promote(engine, fam, staged, row, acks => { last = acks; acks })

  // ---- 4. the joined envelope, an unowned object, one more than the cap ----

  test("tf1 the joined envelope installs and reads back whole; an unowned object and one proof beyond the cap are refused whole") { timed("tf1 joined cap and Limit") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      val meter = new Meter(fixture.db.wire())
      val engine = fixture.over(_ => meter)
      val db = native(fixture)
      val start = "{\"id\":\"next\",\"text\":\""
      val end = "😀\"}\n"
      val small = Vector.fill(5)(tiny)
      val large = utf8(start + ("x" * (2 * bucket - base.size - small.flatten.size - utf8(start + end).size)) + end)
      Using.resource(directory.openExclusive(root)) { disk =>
        // Seven objects, eight proofs, three cuts and eight inventory pages: the extent importer's envelope, joined here with
        // the root, the source products and the receipts of the same archive.
        val a = archive(disk, Vector(Vector(base), small :+ large), hasMessage = true)
        val empty = archive(disk, Vector(Vector.empty))
        val files = new Sealed(root, db, Vector(a, empty))
        Files.createDirectory(directory.path.resolve(FileLayout.Objects).resolve(Shard(a.extents.size).hex),
          java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")))
        reserve(engine, files)
        user(engine)
        val lease = new Lease(disk, directory.path)
        val planning = System.nanoTime()
        val bound = planned(fixture, files, lease)
        val planned_ms = (System.nanoTime() - planning) / 1000000
        val fam = family(fixture, bound, lease, db)
        val priced = costs(fam, files)
        println(s"tf1 plan: ${a.extents.size} objects, ${lease.inventory.pages} inventory pages, $planned_ms ms; root ${bound.rootCost.bytes} B, " +
          s"revisions ${bound.planned.revisions.values.map(_.bytes).sum} B, sources ${files.records.collect { case s: Record.Source => priced(key(s)).bytes }.sum} B, " +
          s"receipts ${files.records.collect { case r: Record.IngestReceipt => priced(key(r)).bytes }.sum} B, largest row ${priced.values.map(_.largestRow).max} B")
        meter.reset()
        val installing = System.nanoTime()
        installAll(engine, bound, fam, files)
        println(s"tf1 install: ${meter.statements} statements, ${meter.inserts} inserts (${meter.stages} staged), largest control block ${meter.blockRows} rows / ${meter.blockBytes} B, " +
          s"longest statement ${meter.slowest} ms, longest unit $longestUnit ms, ${(System.nanoTime() - installing) / 1000000} ms")
        meter.reset()
        val reading = System.nanoTime()
        readback(engine, fam, files, db, bounds)
        println(s"tf1 readback: ${meter.statements} statements, ${meter.rows} physical rows, ${meter.bytes} physical bytes, ${meter.reply} peak reply bytes, " +
          s"longest statement ${meter.slowest} ms, ${(System.nanoTime() - reading) / 1000000} ms")
        run(bound.verify(witness(db, files.reservation), engine, db, lease))
        val settled = physical(db)
        // An object that no extent owns, in a shard nothing used: named and left alone, by the committed inverse and by a fresh plan.
        val extra = put(disk, UUID.randomUUID(), Vector(next), _ => Shard(a.extents.size)).head.objectId
        val extraFile = objectPath(directory.path, extra)
        refusedAt(Refusal.UnnamedErasePending, Kind.FileExtent)(run(bound.verify(witness(db, files.reservation), engine, db, lease)))
        refusedAt(Refusal.UnnamedErasePending, Kind.FileExtent)(planned(fixture, files, lease))
        assertEquals(Files.readAllBytes(extraFile).toVector, next)
        assertEquals(physical(db), settled)
        Files.delete(extraFile)
        run(bound.verify(witness(db, files.reservation), engine, db, lease))
      }
      // One proof beyond the cap: eight objects whose proofs are nine. Refused whole, from the seal, before a page, a read or a write.
      ClickHouseFilesystemAdapter.withDirectory { over =>
        val bound = over.reserve()
        over.adopt(bound)
        Using.resource(over.openExclusive(bound)) { disk =>
          val large = utf8("{\"id\":\"base\",\"text\":\"" + ("x" * bucket) + "\"}\n")
          val parts = Vector.fill(MaxProofRows - 1)(tiny) :+ large
          val d = archive(disk, Vector(parts))
          val files = new Sealed(bound, db, Vector(d))
          val lease = new Lease(disk, over.path)
          val stream = files.stream()
          val head = physical(db)
          val before = System.nanoTime()
          refusedAt(Refusal.Limit, Kind.FileExtent)(planned(fixture, files, lease, Some(stream)))
          println(s"tf1 cap+1: ${d.extents.size} objects, ${stream.pages} stream pages, ${lease.inventory.pages} inventory pages, ${lease.reader.reads} disk bytes, ${(System.nanoTime() - before) / 1000000} ms")
          assertEquals(physical(db), head)
          assertEquals((lease.inventory.pages, lease.reader.reads, lease.standings), (0, 0L, 1))
          assertEquals(d.extents.flatMap(e => disk.read(e.objectId, 0L, e.length.toInt).toVector), parts.flatten)
        }
      }
    }
  }}

  // ---- 5. unit tf6: what the staged revision frame keeps of the file ----

  /** The last 63 bytes of the one file of a cut that ends inside a hash block are file content. Nothing of the structured
    * message, the envelope or any other record has these bytes, so a copy of them anywhere in a frame is a copy of the file. */
  private val Marker = "TAILMARK-abcdefghijklmnopqrstuvwxyz-ABCDEFGHIJKLMNOPQRSTUVWXYZ".take(56)
  private val Older = utf8("{\"id\":\"OLDCUT-0123456789abcdef\"}\n")
  /** An archive of two cuts: the first is a whole short file, the second appends one object over a block boundary and ends
    * 63 bytes into a block, with the marker as its last bytes. */
  private def tailed(disk: DiskImmutableBytes): Archive = {
    val start = utf8("{\"id\":\"next\",\"text\":\"")
    val last = utf8(Marker + "😀\"}\n")
    assertEquals(last.size, 63)
    val total = 2 * bucket - 1
    val large = start ++ utf8("x" * (total - Older.size - start.size - last.size)) ++ last
    val made = archive(disk, Vector(Vector(Older), Vector(large)), hasMessage = true)
    assertEquals(made.raw.size, total)
    made
  }
  /** What each cut of `a` ends with inside its last hash block, from the bytes themselves. */
  private def tails(a: Archive): Vector[Bytes] = a.rows.map { r =>
    val length = r.prefix.get.rawBytes.toInt
    assert(length % 64 != 0)
    a.raw.slice(length - length % 64, length)
  }

  private final case class Scratch(record: Record, namespace: String, source: String, stage: String)
  /** Every record of the Files family through the production frame wrapper into the native scratch table, as the
    * controller's staging does before it names or acknowledges anything. */
  private def stageFrames(engine: ClickHouseEngine, fam: ClickHouseTransferArchiveFilesFamily, files: Sealed): Vector[Scratch] = {
    val table = ClickHouseTransferRows.FamilyTable
    files.records.filter(r => fam.kinds(r.kind)).zipWithIndex.map { (r, i) =>
      val frame = ClickHouseTransferStage.prepare(r, files.reservation.binding, _ => fam)
      val opened = run(engine.staging(_.open(table, files.reservation.id.value.toString, f"$i%020d")))
      opened.insert(Vector(ponygirls.clickhouse.StagedRow(0L, List(ponygirls.clickhouse.StagedValue.Text(frame.value)))))
      Scratch(r, opened.namespace, opened.source, opened.id)
    }
  }
  /** The stored frame, read from the table at its physical coordinates by a statement of the test's own. */
  private def stored(fixture: ClickHouseFixture, at: Scratch): String = {
    val found = fixture.db.rows(s"SELECT record FROM ${ClickHouseTransferRows.FamilyTable.name} WHERE namespace = '${at.namespace}' " +
      s"AND source = '${at.source}' AND stage = '${at.stage}' ORDER BY ordinal")
    assertEquals(found.size, 1)
    found.head.text("record")
  }
  /** Every byte string a reader of the stored frame can read out of it: each text, and each text that is Base64 or hex. */
  private def readable(frame: String): Vector[Bytes] = {
    def leaves(json: io.circe.Json): Vector[String] =
      json.fold[Vector[String]](Vector.empty, _ => Vector.empty, _ => Vector.empty, Vector(_), _.flatMap(leaves), _.values.toVector.flatMap(leaves))
    Vector(utf8(frame)) ++ leaves(io.circe.parser.parse(frame).toOption.get).flatMap { text =>
      Vector(utf8(text)) ++ scala.util.Try(java.util.Base64.getDecoder.decode(text).toVector).toOption ++
        scala.util.Try(java.util.HexFormat.of().parseHex(text).toVector).toOption
    }
  }
  /** Whether any 12 consecutive bytes of `secret` are in what the frame can be read as: a prefix of the tail is a leak too. */
  private def reveals(frame: String, secret: Bytes): Boolean = {
    val windows = secret.sliding(12).toVector
    readable(frame).exists(blob => windows.exists(w => blob.indexOfSlice(w) >= 0))
  }

  test("tf6 a staged revision frame whose cut ends inside a hash block keeps none of the file's bytes") { timed("tf6 frame holds no file byte") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      val engine = fixture.engine()
      val db = native(fixture)
      Using.resource(directory.openExclusive(root)) { disk =>
        val a = tailed(disk)
        val files = new Sealed(root, db, Vector(a))
        reserve(engine, files)
        run(engine.createTables(List(ClickHouseTransferRows.FamilyTable)))
        val lease = new Lease(disk, directory.path)
        val fam = family(fixture, planned(fixture, files, lease), lease, db)
        val secrets = tails(a)
        assertEquals(secrets.map(_.size), Vector(Older.size, 63))
        val scratch = stageFrames(engine, fam, files)
        // Read back by a reader that shares nothing with the writer, one stored frame per revision, and decode it.
        val revisions = scratch.collect { case s @ Scratch(r: Record.Revision, _, _, _) => r.id.revision -> stored(fixture, s) }.sortBy(_._1)
        assertEquals(revisions.map(_._1), Vector(1, 2))
        revisions.foreach { (revision, frame) =>
          val secret = secrets(revision - 1)
          val seen = readable(frame).find(blob => blob.indexOfSlice(secret) >= 0)
          println(s"tf6 revision $revision: stored frame ${frame.length} chars; its decoded bytes " +
            seen.fold("hold no copy of the cut's tail")(b => s"hold the cut's last ${secret.size} file bytes: ${new String(secret.toArray, UTF_8)}"))
        }
        // No frame of the archive, of any kind, holds a byte string of any cut's tail.
        scratch.foreach { at =>
          val frame = stored(fixture, at)
          secrets.zipWithIndex.foreach((secret, i) => assert(!reveals(frame, secret), s"${at.record.kind} frame holds file bytes of revision ${i + 1}"))
        }
      }
    }
  }}

  /** A second archive whose one cut also ends 63 bytes into a block: another file with the same tail length. */
  private def equalLength(disk: DiskImmutableBytes): Archive = {
    val head = utf8("{\"id\":\"other\",\"pad\":\"")
    val line = head ++ utf8("BTAIL-" + "y" * (127 - head.size - 3 - 6)) ++ utf8("\"}\n")
    assertEquals(line.size, 127)
    archive(disk, Vector(Vector(line)))
  }
  private def nativeOf(frame: String): io.circe.Json = io.circe.parser.parse(frame).toOption.get.hcursor.downField("native").focus.get
  /** The stored frame with its native document changed. */
  private def altered(frame: String)(change: io.circe.Json => io.circe.Json): String =
    io.circe.parser.parse(frame).toOption.get.hcursor.downField("native").withFocus(change).top.get.noSpaces
  private def continuationOf(frame: String): io.circe.Json = nativeOf(frame).hcursor.downField("prefix").downField("continuation").focus.get
  private def withContinuation(frame: String, continuation: io.circe.Json): String =
    altered(frame)(_.hcursor.downField("prefix").downField("continuation").withFocus(_ => continuation).top.get)
  private def restoredFrame(fam: ClickHouseTransferArchiveFilesFamily, files: Sealed, kind: Kind, frame: String): Record =
    ClickHouseTransferStage.restore(frame, kind, files.reservation.binding, _ => fam).row
  /** What the controller does with the records its scratch frames restore to: validate each, cover the origins, promote. */
  private def installRestored(engine: ClickHouseEngine, bound: Bound, fam: ClickHouseTransferArchiveFilesFamily, files: Sealed, restored: Vector[Record]): Unit = {
    run(engine.write(v => bound.installRoot(v)))
    val staged = new Staged(files.reservation.binding, restored)
    restored.foreach(r => assertEquals(fam.validate(staged, r, None), None))
    var position = Option.empty[Bytes]
    var covering = true
    while (covering) { position = fam.coverage(staged, position); covering = position.nonEmpty }
    restored.filter(r => Set[Kind](Kind.Source, Kind.Revision, Kind.IngestReceipt)(r.kind))
      .sortBy(key)(using keyOrder).sortBy(_.kind.id).foreach(promote(engine, fam, staged, _))
  }

  test("tf6 a plan from the same sealed source and a newly lent root restores the staged frames to the same records; a forged frame is refused") { timed("tf6 reopen and forged frames") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      val engine = fixture.engine()
      val db = native(fixture)
      // The first borrow stages every frame and ends. Nothing of it is kept but the frames, as the table holds them.
      val (a, b, files, frames) = Using.resource(directory.openExclusive(root)) { disk =>
        val a = tailed(disk)
        val b = equalLength(disk)
        val files = new Sealed(root, db, Vector(a, b))
        reserve(engine, files)
        run(engine.createTables(List(ClickHouseTransferRows.FamilyTable)))
        user(engine)
        val lease = new Lease(disk, directory.path)
        val fam = family(fixture, planned(fixture, files, lease), lease, db)
        (a, b, files, stageFrames(engine, fam, files).map(s => s.record -> stored(fixture, s)))
      }
      Using.resource(directory.openExclusive(root)) { disk =>
        val lease = new Lease(disk, directory.path)
        val bound = planned(fixture, files, lease)
        val fam = family(fixture, bound, lease, db)
        val reads = lease.reader.reads
        val binding = files.reservation.binding
        val restored = frames.map((r, text) => restoredFrame(fam, files, r.kind, text))
        assertEquals(restored.map(encode), frames.map(f => encode(f._1)))
        assertEquals(lease.reader.reads, reads)
        // Two cuts of the same length of tail, and an older cut of the archive that carries an append over a block boundary.
        val (a1, a2) = (a.rows(0), a.rows(1))
        val b1 = b.rows.head
        val frameOf = frames.map((r, text) => key(r) -> text).toMap
        val (frameA1, frameA2, frameB1) = (frameOf(key(a1)), frameOf(key(a2)), frameOf(key(b1)))
        def refusedFrame(text: String): Unit = refused(Refusal.InvalidBytes)(restoredFrame(fam, files, Kind.Revision, text))
        refusedFrame(withContinuation(frameA2, continuationOf(frameB1)))
        refusedFrame(withContinuation(frameB1, continuationOf(frameA2)))
        refusedFrame(withContinuation(frameA2, continuationOf(frameA1)))
        val own = continuationOf(frameA2)
        val words = java.util.Base64.getDecoder.decode(own.hcursor.get[String]("chaining").toOption.get)
        words(0) = (words(0) ^ 1).toByte
        refusedFrame(withContinuation(frameA2, own.mapObject(_.add("chaining", io.circe.Json.fromString(java.util.Base64.getEncoder.encodeToString(words))))))
        refusedFrame(withContinuation(frameA2, own.mapObject(_.add("hashed", io.circe.Json.fromLong(own.hcursor.get[Long]("hashed").toOption.get + 64)))))
        refusedFrame(io.circe.parser.parse(frameA2).toOption.get.mapObject(_.add("hash", io.circe.Json.fromString(hash(utf8("other")).hex))).noSpaces)
        // A record that carries the tail of another file of the same length, or another cut's whole state, is not this cut.
        val (pa, pb) = (a2.prefix.get, b1.prefix.get)
        assertEquals(pa.rawState.size, pb.rawState.size)
        assertNotEquals(pa.rawState.drop(40), pb.rawState.drop(40))
        refused(Refusal.InvalidBytes)(ClickHouseTransferStage.prepare(a2.copy(prefix = Some(pa.copy(rawState = pa.rawState.take(40) ++ pb.rawState.drop(40)))), binding, _ => fam))
        refused(Refusal.InvalidBytes)(ClickHouseTransferStage.prepare(a2.copy(prefix = Some(pa.copy(rawState = pb.rawState))), binding, _ => fam))
        refusedAt(Refusal.MissingLink, Kind.Revision)(ClickHouseTransferStage.prepare(a2.copy(id = RevisionId(UUID.randomUUID(), 1)), binding, _ => fam))
        // The two entrances do not read each other's frames, and the Store entrance reads what it always read.
        val storeForm = ClickHouseTransferArchiveImportFrames.stage(a2).document
        assertEquals(ClickHouseTransferArchiveImportFrames.restore(Kind.Revision, storeForm): Record, a2: Record)
        refused(Refusal.InvalidBytes)(ClickHouseTransferArchiveImportFrames.restore(Kind.Revision, nativeOf(frameA2)))
        refused(Refusal.InvalidBytes)(restoredFrame(fam, files, Kind.Revision, altered(frameA2)(_ => storeForm)))
        assertEquals(lease.reader.reads, reads)
        // What is restored installs and reads back to the sealed manifest, from the products and the directory's windows.
        installRestored(engine, bound, fam, files, restored)
        readback(engine, fam, files, db, bounds)
        run(bound.verify(witness(db, files.reservation), engine, db, lease))
      }
    }
  }}

  /** The directory as a listing of its files and their sizes. */
  private def listing(dir: Path): Vector[(String, Long)] =
    Using.resource(Files.walk(dir))(_.iterator().asScala.filter(Files.isRegularFile(_)).map(p => dir.relativize(p).toString -> Files.size(p)).toVector.sorted)

  test("tf6 the measured envelope stages, restores and installs through the Files frames; one object over is refused whole") { timed("tf6 envelope through frames") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      val meter = new Meter(fixture.db.wire())
      val engine = fixture.over(_ => meter)
      val db = native(fixture)
      val start = "{\"id\":\"next\",\"text\":\""
      val end = "😀\"}\n"
      val small = Vector.fill(5)(tiny)
      val large = utf8(start + ("x" * (2 * bucket - base.size - small.flatten.size - utf8(start + end).size)) + end)
      def scratchRows(): Long = fixture.db.rows(s"SELECT count() AS n FROM ${ClickHouseTransferRows.FamilyTable.name}").head.whole("n")
      Using.resource(directory.openExclusive(root)) { disk =>
        // The fixture of the joined envelope: seven objects, eight proofs, three cuts, eight inventory pages.
        val a = archive(disk, Vector(Vector(base), small :+ large), hasMessage = true)
        val empty = archive(disk, Vector(Vector.empty))
        val files = new Sealed(root, db, Vector(a, empty))
        Files.createDirectory(directory.path.resolve(FileLayout.Objects).resolve(Shard(a.extents.size).hex),
          java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")))
        reserve(engine, files)
        run(engine.createTables(List(ClickHouseTransferRows.FamilyTable)))
        user(engine)
        val lease = new Lease(disk, directory.path)
        val planning = System.nanoTime()
        val bound = planned(fixture, files, lease)
        val plannedMs = (System.nanoTime() - planning) / 1000000
        val fam = family(fixture, bound, lease, db)
        val planReads = lease.reader.reads
        val own = files.records.filter(r => fam.kinds(r.kind))
        val storeForm = own.map(r => ClickHouseTransferArchiveImportFrames.stage(r).document.noSpaces.length.toLong)
        val filesForm = own.map(r => fam.stage(r).document.noSpaces.length.toLong)
        val revisions = own.zipWithIndex.collect { case (r, i) if r.kind == Kind.Revision => i }
        meter.reset()
        val staging = System.nanoTime()
        val scratch = stageFrames(engine, fam, files)
        val stagedMs = (System.nanoTime() - staging) / 1000000
        val frames = scratch.map(s => s.record -> stored(fixture, s))
        println(s"tf6 stage: ${frames.size} frames, ${frames.map(_._2.length.toLong).sum} stored chars (the Store form's native documents ${storeForm.sum} chars, the Files form's ${filesForm.sum}; " +
          s"the ${revisions.size} revision documents ${revisions.map(storeForm).sum} -> ${revisions.map(filesForm).sum}), ${meter.statements} statements, " +
          s"${meter.inserts} inserts (${meter.stages} staged), longest statement ${meter.slowest} ms, $stagedMs ms; plan $plannedMs ms, ${lease.inventory.pages} inventory pages, " +
          s"$planReads disk bytes, ${bound.planned.prepared.continuations.values.flatten.map(_.size).sum} B of continuation kept in the plan")
        assertEquals(lease.reader.reads, planReads)
        // The Store entrance reads what it always read: every record of the envelope in its Store form is itself again.
        own.foreach { r =>
          assertEquals(encode(ClickHouseTransferArchiveImportFrames.restore(r.kind, ClickHouseTransferArchiveImportFrames.stage(r).document)), encode(r))
        }
        val restored = frames.map((r, text) => restoredFrame(fam, files, r.kind, text))
        assertEquals(restored.map(encode), own.map(encode))
        assertEquals(lease.reader.reads, planReads)
        meter.reset()
        longestUnit = 0L
        val installing = System.nanoTime()
        installRestored(engine, bound, fam, files, restored)
        println(s"tf6 install: ${meter.statements} statements, ${meter.inserts} inserts (${meter.stages} staged), largest control block ${meter.blockRows} rows / ${meter.blockBytes} B, " +
          s"longest statement ${meter.slowest} ms, longest unit $longestUnit ms, ${(System.nanoTime() - installing) / 1000000} ms")
        meter.reset()
        val reading = System.nanoTime()
        readback(engine, fam, files, db, bounds)
        println(s"tf6 readback: ${meter.statements} statements, ${meter.rows} physical rows, ${meter.bytes} physical bytes, ${meter.reply} peak reply bytes, " +
          s"longest statement ${meter.slowest} ms, ${(System.nanoTime() - reading) / 1000000} ms")
        run(bound.verify(witness(db, files.reservation), engine, db, lease))
      }
      // One object over: eight objects whose proofs are nine. Refused whole at the planning, before a frame is staged, a page or a read.
      ClickHouseFilesystemAdapter.withDirectory { over =>
        val bound = over.reserve()
        over.adopt(bound)
        Using.resource(over.openExclusive(bound)) { disk =>
          val large = utf8("{\"id\":\"base\",\"text\":\"" + ("x" * bucket) + "\"}\n")
          val d = archive(disk, Vector(Vector.fill(MaxProofRows - 1)(tiny) :+ large))
          val files = new Sealed(bound, db, Vector(d))
          val lease = new Lease(disk, over.path)
          val (rows, directoryBefore) = (scratchRows(), listing(over.path))
          val refusing = System.nanoTime()
          refusedAt(Refusal.Limit, Kind.FileExtent)(planned(fixture, files, lease))
          println(s"tf6 over: ${d.extents.size} objects refused whole in ${(System.nanoTime() - refusing) / 1000000} ms, ${lease.inventory.pages} inventory pages, ${lease.reader.reads} disk bytes")
          assertEquals((scratchRows(), listing(over.path)), (rows, directoryBefore))
          assertEquals((lease.inventory.pages, lease.reader.reads), (0, 0L))
        }
      }
    }
  }}
}
