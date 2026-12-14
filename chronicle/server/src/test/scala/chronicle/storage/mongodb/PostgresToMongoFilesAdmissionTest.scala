package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.{MessageChain, ResumableSha256, StorageFailureClass, UploadFixtures, UploadValidation, Uploads, Wire}
import chronicle.api.{IngestRequest, Message, RawFile}
import chronicle.storage.files.{BoundedBlocks, ByteFailure, Candidate, CandidatePage, Cursor as DiskCursor, DiskByteFixture, DiskImmutableBytes, FileLayout,
  ObjectId, ObservedImmutableBytes, OwnerIdentity, OwnerScope, RootBinding, Shard}
import chronicle.storage.files.ObservedImmutableBytes.Operation
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, StandardOpenOption}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.{MongoStore, ReadUnit}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import MongoExtentRows.Objects
import MongoTransferArchiveExtents.RootBorrow
import MongoTransferExtentImport.{DirectoryRefusal, ImportLimits, Inventory}
import MongoTransferRegistryImportFixtures.{Wide, frames}

/** The Files branch of the MongoDB importer's Archive family, composed natively: an owned MongoDB, a real directory
  * whose objects the archive's records name, the real preflight walk, the control's staging and promotion code, and
  * the family's own readback, compared with the manifest as the control compares it. The pair acceptance (a real frozen
  * PostgreSQL source through the control) needs the control's join and is the join unit's. */
final class PostgresToMongoFilesAdmissionTest extends munit.FunSuite with MongoContentFixtures {
  private val archiveKinds = Set(Kind.Source, Kind.Revision, Kind.Origin, Kind.Message, Kind.RecordKey, Kind.RevisionFile, Kind.File, Kind.FileExtent)
  private val twin = "0123456789abcdef".getBytes(UTF_8)

  private def measured[A](name: String)(run: => A): A = {
    def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val before = load
    val started = System.nanoTime()
    try run finally println(s"mfa $name ms=${(System.nanoTime() - started) / 1000000L} load=$before->$load")
  }
  private def refusal(expected: Refusal, kind: Kind = Kind.FileExtent)(body: => Any): TransferFailure = {
    val got = intercept[TransferFailure](body)
    assertEquals(got.code -> got.kind, expected -> Some(kind))
    got
  }

  private val limits = ImportLimits(MongoExtentRows.Budget(Limits.production.unit, Limits.production.content.unitBytes), 8L * BlockBytes, 300, 128,
    MongoTransferArchiveExtents.Budget(MongoTransferArchiveNative.production, 4L * BlockBytes), Bounds.Production)

  /** The target database, a real directory bound to the archive's root, and the borrow the transfer lends. */
  private final class Lab(val dst: MongoFixture, val dir: DiskByteFixture.Root, val root: RootBinding, val disk: DiskImmutableBytes) {
    val bytes: ObservedImmutableBytes = DiskByteFixture.observed(disk)
    val store: MongoStore = dst.store()
    val storage: MongoStorage = started(dst)
    var live = true
    var listed = 0
    private var mark = 0
    def borrow(bound: RootBinding = root): RootBorrow = new RootBorrow {
      def binding: RootBinding = bound
      def requireUnchanged(): Unit = if (!live) throw ByteFailure.Binding("fixture ended its borrow")
      def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = bytes.read(id, offset, count)
    }
    val inventory: Inventory = new Inventory {
      def shards(): Vector[Shard] = if (!Files.exists(dir.path.resolve("objects"))) Vector.empty else Using.resource(Files.list(dir.path.resolve("objects"))) { list =>
        list.iterator().asScala.map(p => Shard(Integer.parseInt(p.getFileName.toString, 16))).toVector
      }
      def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = { listed += 1; disk.candidates(shard, after, limit) }
    }
    def put(data: Array[Byte]): ObjectId = {
      val token = MongoFilePlacement.fresh(OwnerIdentity(UUID.randomUUID(), OwnerScope.Writer, UUID.randomUUID()))
      bytes.withStaging(token)(bytes.put(token, BoundedBlocks(data.length.toLong, None, Iterator(data)))).id
    }
    /** From here on, an operation that changes the directory is a failure of the case. */
    def settle(): Unit = mark = bytes.operations.size
    def writes: Vector[Operation] = bytes.operations.drop(mark).filter {
      case _: Operation.Put | _: Operation.Erase | _: Operation.UnnamedErase => true
      case _ => false
    }
    def listing(): Vector[(String, Long, Long)] = Using.resource(Files.walk(dir.path.resolve("objects"))) { walk =>
      walk.iterator().asScala.filter(Files.isRegularFile(_)).map { p =>
        (dir.path.relativize(p).toString, Files.size(p), Files.getAttribute(p, "unix:ino").asInstanceOf[java.lang.Long].longValue)
      }.toVector.sorted
    }
    def prepare(family: MongoTransferArchiveImport): Unit =
      storage.direct(d => (family.collections :+ MongoTransferStage.collection).distinct.foreach(c => d.ensure(c.name, c.indexes)))
    def rows(collections: Vector[Collection]): Vector[Int] = collections.map(c => dst.db.rows(c.name).size)
    def pristine(family: MongoTransferArchiveImport): Vector[Int] =
      rows((MongoExtentRows.collections :+ MongoFilePlacement.bindingRows :+ MongoTransferStage.collection) ++ Vector(Sources.collection, Revisions.collection))
    def family(bound: RootBinding = root, spec: ImportLimits = limits, borrowed: RootBorrow = borrow()): MongoTransferArchiveImport =
      new MongoTransferArchiveImport(Wide, Some(new MongoTransferArchiveFiles.Placement(bound, store, borrowed, inventory, spec)))
  }
  private def using[A](work: Lab => A): A = MongoFixture { dst =>
    DiskByteFixture.bound { (dir, root) => Using.resource(dir.openExclusive(root)) { disk => work(new Lab(dst, dir, root, disk)) } }
  }

  private final case class Spec(epoch: Boolean, legacy: Option[Vector[Vector[Array[Byte]]]])
  /** A legacy revision with an empty file and one of two objects of equal content, and an epoch of two revisions that
    * share an object (the second adds one). */
  private val usual = Spec(epoch = true, Some(Vector(Vector.empty, Vector(twin, twin))))
  private def many(count: Int) = Spec(epoch = false, Some(Vector.tabulate(count)(i => Vector(s"payload $i".getBytes(UTF_8)))))
  private val bare = Spec(epoch = false, Some(Vector.empty))

  private final case class Built(rows: Vector[Record], header: Header, frozen: Frozen, view: ExportView, manifest: SealedManifest, reservation: Reservation,
    extents: Vector[Record.FileExtent], contents: Map[FileId, Bytes], pair: Vector[Record.FileExtent], stray: Option[ObjectId] = None)

  private def datum(json: io.circe.Json): Value = Value.SemanticJson(json)
  private def ref(bytes: Bytes): ValueRef = ValueRef(bytes.size.toLong, Digest.hash(bytes))
  private val empty = Digest.hash(Vector.empty)

  private def sourceView(frozen: Frozen, rows: Vector[Record]): ExportView = new ExportView {
    private val byKind = rows.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap
    val witness: ExportWitness = ExportWitness.Source(frozen)
    def requireUnchanged: cats.effect.IO[Unit] = cats.effect.IO.unit
    def validateClosure: cats.effect.IO[Unit] = cats.effect.IO.unit
    def fileWindow(file: FileId, offset: Long, length: Int): cats.effect.IO[Bytes] =
      cats.effect.IO.raiseError(new AssertionError("the transfer reads the directory, not a window"))
    def page(kind: Kind, after: Option[Cursor]): cats.effect.IO[Page] = cats.effect.IO {
      val all = byKind.getOrElse(kind, Vector.empty)
      val rest = after.fold(all) { cursor =>
        cursor.check(kind, witness.snapshot)
        val last = cursor.position.asInstanceOf[CursorPosition.Keyset].last
        all.dropWhile(row => keyOrder.lteq(key(row), last))
      }
      val page = rest.take(Wide.records)
      Page(page, Option.when(page.size < rest.size)(Cursor(kind, witness.snapshot, CursorPosition.Keyset(key(page.last)))))
    }
  }

  /** The manifest of the archive, written by hand from what the directory holds, not read from the target. */
  private def build(lab: Lab, spec: Spec, placement: RootBinding => Placement = Placement.Files(_), headerRoot: Option[RootBinding] = None): Built = {
    val rows = Vector.newBuilder[Record]
    val extents = Vector.newBuilder[Record.FileExtent]
    val held = Map.newBuilder[FileId, Bytes]
    var pair = Vector.empty[Record.FileExtent]
    rows += Record.User("a", "a", false, "credential")
    def extent(file: FileId, at: Long, id: ObjectId, data: Bytes): Record.FileExtent =
      Record.FileExtent(file, at, id, 0L, data.size.toLong, Digest.hash(data), lab.root)
    if (spec.epoch) {
      val source = UploadFixtures.source()
      val session = UUID.randomUUID()
      val origin = ArchiveOrigin.Epoch(UUID.randomUUID())
      val a = UploadFixtures.Content(List("""{"id":"parent","uuid":"other"}"""), List(Message("m", Some("parent"), "user", "question text", None, 0)))
      val b = a ++ UploadFixtures.Content(List("""{"id":"child"}"""), List(Message("n", Some("m"), "assistant", "child text", Some("2040-01-02T03:04:05.123456789Z"), 1)))
      val first = utf8(a.raw)
      val whole = utf8(b.raw)
      val rest = whole.drop(first.size)
      val file = FileId(origin, 0)
      extents += extent(file, 0L, lab.put(first.toArray), first)
      extents += extent(file, first.size.toLong, lab.put(rest.toArray), rest)
      held += file -> whole
      Vector(a, b).zipWithIndex.foreach { (content, index) =>
        val id = RevisionId(session, index + 1)
        val request = UploadFixtures.request(source, index, content)
        val bytes = utf8(content.raw)
        val width = chronicle.EpochWriter.fragmentTextBytes.toLong
        val prefix = Prefix(content.messages.size, UploadValidation.recordLines(content.raw).size, bytes.size.toLong,
          content.messages.map(m => utf8(Wire.encode(Message.codecJson, m).noSpaces).size.toLong).sum,
          content.messages.map(m => (utf8(m.text).size + width - 1L) / width).sum,
          ResumableSha256().update(bytes.toArray).state.toVector, Digest(MessageChain.extend(MessageChain.initial, content.messages).toVector),
          content.messages.flatMap(_.timestamp.map(Instant.parse)).maxOption)
        val json = Wire.encode(IngestRequest.codecJson, request).mapObject(_.remove("messages").remove("files"))
        rows += Record.Revision(id, UUID.randomUUID(), origin, Some(request.digest), datum(json), Some(prefix), content.messages.size, 1)
        rows += Record.RevisionFile(id, 0, file, request.files.head.path, ref(bytes))
      }
      b.messages.zipWithIndex.foreach { (m, i) => rows += Record.Message(origin, i, m.id, datum(Wire.encode(Message.codecJson, m))) }
      rows ++= Vector(Record.Source(session, "a", Uploads.sourceKey(source), 2, None, false),
        Record.Origin(origin, session, Some("session.jsonl"), b.messages.size, b.lines.size),
        Record.RecordKey(origin, 0, Digest.hash(utf8("parent"))), Record.RecordKey(origin, 0, Digest.hash(utf8("other"))),
        Record.RecordKey(origin, 1, Digest.hash(utf8("child"))), Record.File(file, ref(whole)))
    }
    spec.legacy.foreach { files =>
      val source = UploadFixtures.source()
      val id = RevisionId(UUID.randomUUID(), 1)
      val old = ArchiveOrigin.Legacy(id)
      val message = Message("old", None, "user", "legacy body", None, 0)
      val named = files.zipWithIndex.map { (objects, index) =>
        val data: Bytes = objects.flatMap(_.toVector)
        (s"file-$index.txt", objects, data)
      }
      val request = UploadFixtures.request(source, 0, UploadFixtures.Content(List("{}"), List(message)))
        .copy(files = named.map((path, _, data) => RawFile(path, Wire.hash(new String(data.toArray, UTF_8)), new String(data.toArray, UTF_8))).toList)
      val json = Wire.encode(IngestRequest.codecJson, request).mapObject(_.remove("messages").remove("files"))
      rows ++= Vector(Record.Source(id.session, "a", Uploads.sourceKey(source), 1, None, false), Record.Origin(old, id.session, None, 1, 0),
        Record.Revision(id, UUID.randomUUID(), old, Some(request.digest), datum(json), None, 1, named.size),
        Record.Message(old, 0, message.id, datum(Wire.encode(Message.codecJson, message))))
      named.zipWithIndex.foreach { case ((path, objects, data), index) =>
        val file = FileId(old, index)
        rows += Record.RevisionFile(id, index, file, path, ref(data))
        rows += Record.File(file, ref(data))
        held += file -> data
        var at = 0L
        objects.foreach { chunk =>
          val part: Bytes = chunk.toVector
          val made = extent(file, at, lab.put(chunk), part)
          extents += made
          if (index == 1 && objects.size == 2) pair :+= made
          at += part.size
        }
      }
    }
    val all = extents.result()
    val header = Header(Layout.Number, UUID.randomUUID(), UUID.randomUUID(), Instant.EPOCH, placement(headerRoot.getOrElse(lab.root)), empty, empty, empty, empty)
    val frozen = Frozen(FreezeRequest(FreezeId(header.freeze), TargetId(UUID.randomUUID(), lab.dst.db.name, Backend.MongoDB), header.placement), header)
    val records = rows.result() ++ all
    val view = sourceView(frozen, records)
    val manifest = ExportView.scan(view, Wide).unsafeRunSync()
    Built(records, header, frozen, view, manifest, Reservation(frozen, manifest.root), all, held.result(), pair)
  }

  private val authority = new MongoTransferAuthority(Map.empty, None)
  private def owner(family: MongoTransferArchiveImport): Kind => MongoTransferKindSeam = kind => if (kind.family == Family.Authority) authority else family

  /** The control's own walk over the frozen view: every record through the family's `cost`, then the totals. */
  private def preflight(lab: Lab, built: Built, family: MongoTransferArchiveImport): (Long, Long) = {
    val walk = new MongoTransferPreflight(built.reservation, built.view, owner(family), lab.store.limits, Wide, family.firstCopy.toVector)
    built.manifest.requireSame(ExportView.scan(walk.view, Wide).unsafeRunSync())
    val (_, documents, keys) = walk.totals
    documents -> keys
  }

  /** The control's copy step: the first copy initializes the product layout, then every record of the family is staged. */
  private def copy(lab: Lab, built: Built, family: MongoTransferArchiveImport): Unit = {
    val staging = new MongoTransferStage(built.reservation.binding, owner(family))
    val staged = built.rows.filter(row => family.kinds(row.kind)).sortBy(key)(using keyOrder)
    var first = true
    staged.grouped(100).foreach { group =>
      val initial = first
      lab.store.write { unit =>
        if (initial) family.firstCopy.foreach(_.initialize(unit))
        group.foreach(row => MongoTransferStage.collection.in(unit).insert(staging.document(row)))
      }
      first = false
    }
    if (staged.isEmpty) lab.store.write(unit => family.firstCopy.foreach(_.initialize(unit)))
  }

  /** The control's promotion: one unit a step, in the stage's order, through the control's own consuming code. Returns
    * the number of units and the longest one in milliseconds. */
  private def promote(lab: Lab, built: Built, family: MongoTransferArchiveImport, until: () => Boolean = () => false): (Int, Long) = {
    val staging = new MongoTransferStage(built.reservation.binding, owner(family))
    var last = ""
    var more = Option.empty[Bytes]
    var steps = 0
    var longest = 0L
    var done = false
    while (!done && !until()) {
      val started = System.nanoTime()
      val (finished, at, next) = lab.store.write { unit =>
        val view = new staging.View(unit, Wide)
        (if (more.nonEmpty) view.byId(last) else view.after(last)) match {
          case None => (true, last, more)
          case Some(doc) =>
            val row = staging.restore(doc)
            val (continuation, _) = MongoTransferPromotion.run(unit, view, row, more, owner(family), () => ())
            (false, MongoTransferStage.id(key(row)), continuation)
        }
      }
      done = finished
      last = at
      more = next
      if (!finished) { steps += 1; longest = math.max(longest, (System.nanoTime() - started) / 1000000L) }
    }
    steps -> longest
  }

  private final class Back(val at: ExportWitness.Target, family: MongoTransferArchiveImport, lab: Lab) {
    def pages(kind: Kind): Vector[Record] = {
      val out = Vector.newBuilder[Record]
      var after = Option.empty[Cursor]
      var more = true
      while (more) {
        // as the control's page: the family's own preparation first, outside any unit, then the page in a checked one
        family.preparePage(at, kind, after, Wide)(f => cats.effect.IO.blocking(lab.store.read(f))).unsafeRunSync()
        val page = lab.store.read(unit => family.page(unit, at, kind, after, Wide))
        out ++= page.records
        after = page.next.map(c => decodeCursor(encodeCursor(c)))
        more = after.nonEmpty
      }
      out.result()
    }
    def window(file: FileId, length: Int): Bytes = lab.store.read(unit => family.fileWindow(unit, at, file, 0L, length))
    /** The manifest as the target reads it back, the way the control rebuilds it for comparison. */
    def rebuilt(built: Built): SealedManifest = seal(built.header, Kind.values.toVector.map { kind =>
      val accumulator = new KindAccumulator(kind)
      val rows = if (archiveKinds(kind)) pages(kind) else built.rows.filter(_.kind == kind).sortBy(key)(using keyOrder)
      rows.foreach(accumulator.add)
      accumulator.finish()
    })
  }
  /** The control's verification walk: the family's product census to its end, then the pages. */
  private def readback(lab: Lab, built: Built, family: MongoTransferArchiveImport): Back = {
    val at: ExportWitness.Target = ExportWitness.Target(built.reservation, NativeHead(built.reservation.target, lab.store.read(_.head), built.reservation.binding.bytes))
    var after = Option.empty[Bytes]
    var more = true
    while (more) {
      val next = lab.store.read(unit => family.checkProducts(unit, at, after, Wide))
      more = next.nonEmpty
      after = next
    }
    new Back(at, family, lab)
  }

  private def whole(lab: Lab, built: Built, family: MongoTransferArchiveImport): (Back, (Long, Long), (Int, Long)) = {
    lab.prepare(family)
    val totals = preflight(lab, built, family)
    copy(lab, built, family)
    val steps = promote(lab, built, family)
    (readback(lab, built, family), totals, steps)
  }
  private def objectRows(lab: Lab): Vector[(ObjectId, Long)] = lab.store.read { r =>
    Objects.in(r).all(ponygirls.mongodb.Query.all).map(raw => MongoExtentRows.obj(lab.root, raw)).map(o => o.id -> o.start)
  }
  private def lengthen(lab: Lab, id: ObjectId): Long = {
    val path = DiskByteFixture.finalPath(lab.dir.path, id)
    val before = Files.size(path)
    Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rw-------"))
    Files.write(path, Array[Byte](1, 2, 3), StandardOpenOption.APPEND)
    assertEquals(Files.size(path), before + 3L)
    assertEquals(lab.bytes.read(id, before, 1).length, 1) // read back through the directory: the object now ends later
    before
  }

  test("a Files archive is planned, installed and read back whole, in key order, against the real inventory") { using { lab =>
    val built = build(lab, usual)
    val family = lab.family()
    lab.settle()
    val before = lab.listing()
    measured("round trip") {
      val (back, totals, steps) = whole(lab, built, family)
      assertEquals(lab.writes, Vector.empty)
      assertEquals(lab.listing(), before)
      assertEquals(lab.store.read(r => MongoFilePlacement.binding(r)), Some(lab.root))
      assertEquals(lab.dst.db.rows(MongoTransferStage.collection.name).size, 0)
      archiveKinds.toVector.sortBy(_.id).foreach { kind =>
        assertEquals(frames(back.pages(kind)), frames(built.rows.filter(_.kind == kind)), s"$kind")
      }
      assertEquals(back.pages(Kind.FileExtent), built.extents.sortBy(key)(using keyOrder))
      built.manifest.requireSame(back.rebuilt(built))
      built.contents.foreach { (file, data) => assertEquals(back.window(file, data.size), data) }
      assert(lab.listed > 0)
      println(s"mfa round trip preflight=${totals._1} documents ${totals._2} keys units=${steps._1} longest=${steps._2} ms")
    }
  }}

  test("equal-content objects of one file permuted consistently keep the bytes, the cuts and the set of names, and do not pass") { using { lab =>
    val built = build(lab, usual)
    val family = lab.family()
    lab.settle()
    val (clean, _, _) = whole(lab, built, family)
    built.manifest.requireSame(clean.rebuilt(built))
    val first = built.pair.head
    val second = built.pair(1)
    val (a, b) = lab.store.read { r =>
      (MongoExtentRows.obj(lab.root, Objects.in(r).get(first.objectId.hex).get), MongoExtentRows.obj(lab.root, Objects.in(r).get(second.objectId.hex).get))
    }
    lab.store.write { w =>
      Objects.in(w).delete(first.objectId.hex)
      Objects.in(w).delete(second.objectId.hex)
      Objects.in(w).insert(MongoExtentRows.obj(lab.root, a.copy(start = b.start)))
      Objects.in(w).insert(MongoExtentRows.obj(lab.root, b.copy(start = a.start)))
    }
    assertEquals(objectRows(lab).filter(o => o._1 == first.objectId || o._1 == second.objectId).toMap,
      Map(first.objectId -> second.offset, second.objectId -> first.offset))
    val back = readback(lab, built, family)
    built.contents.foreach { (file, data) => assertEquals(back.window(file, data.size), data) } // the bytes still agree
    assertEquals(back.pages(Kind.File), built.rows.filter(_.kind == Kind.File).sortBy(key)(using keyOrder))
    val got = intercept[TransferFailure](built.manifest.requireSame(back.rebuilt(built)))
    assertEquals(got.code -> got.kind, Refusal.ManifestMismatch -> Some(Kind.FileExtent))
    assertEquals(lab.writes, Vector.empty)
  }}

  test("an unowned final object vetoes admission before reserve and is neither erased nor adopted") { using { lab =>
    val built = build(lab, usual)
    val family = lab.family()
    lab.prepare(family)
    val stray = lab.put(Array.fill(5)(7))
    lab.settle()
    val before = lab.listing()
    assert(before.exists(_._1.endsWith(stray.hex)))
    val pristine = lab.pristine(family)
    val got = refusal(Refusal.UnnamedErasePending)(preflight(lab, built, family))
    assertEquals(got.getCause, DirectoryRefusal(DirectoryRefusal.Reason.Surplus, 1L, Some(stray))) // the details stay internal
    assertEquals(lab.pristine(family), pristine)
    assertEquals(lab.listing(), before)
    assertEquals(lab.writes, Vector.empty)
  }}

  test("an unowned temporary entry vetoes admission before reserve and is neither erased nor adopted") { using { lab =>
    val built = build(lab, usual)
    val family = lab.family()
    lab.prepare(family)
    val host = built.extents.head.objectId
    val id = ObjectId(host.high, 99L)
    val temporary = lab.dir.path.resolve("objects").resolve(id.shard.hex).resolve(FileLayout.temporaryName(id))
    Files.write(temporary, Array.fill[Byte](3)(9))
    Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
    val seen = Vector.newBuilder[Candidate]
    var after = Option.empty[DiskCursor]
    var more = true
    while (more) { val page = lab.disk.candidates(id.shard, after, 128); seen ++= page.entries; after = page.next; more = after.nonEmpty }
    assert(seen.result().contains(Candidate.Temporary(id)))
    lab.settle()
    val before = lab.listing()
    val pristine = lab.pristine(family)
    val got = refusal(Refusal.UnnamedErasePending)(preflight(lab, built, family))
    assertEquals(got.getCause, DirectoryRefusal(DirectoryRefusal.Reason.Surplus, 1L, Some(id)))
    assertEquals(lab.pristine(family), pristine)
    assertEquals(lab.listing(), before)
    assert(Files.exists(temporary))
    assertEquals(lab.writes, Vector.empty)
  }}

  test("an object that no extent owns, found on the independent readback, refuses it and stays") { using { lab =>
    val built = build(lab, usual)
    val family = lab.family()
    whole(lab, built, family)
    val stray = lab.put(Array.fill(5)(7))
    lab.settle()
    val before = lab.listing()
    assert(before.exists(_._1.endsWith(stray.hex)))
    refusal(Refusal.UnnamedErasePending)(readback(lab, built, family).pages(Kind.FileExtent))
    assertEquals(lab.listing(), before)
    assertEquals(lab.writes, Vector.empty)
  }}

  test("native strides beside a directory-placed archive are not its bytes: the census refuses them") { using { lab =>
    val built = build(lab, usual)
    val family = lab.family()
    whole(lab, built, family)
    lab.store.write { w =>
      MongoFilePlacement.Native.writes(ContentEpoch(UUID.randomUUID(), 1), 0, 0L, Array.fill[Byte](8)(1), 8).foreach(made => made.collection.in(w).insert(made.document))
    }
    refusal(Refusal.Placement)(readback(lab, built, family))
  }}

  test("an object lengthened past its certified prefix is refused at planning") { using { lab =>
    val built = build(lab, usual)
    val family = lab.family()
    lab.prepare(family)
    lengthen(lab, built.extents.head.objectId)
    lab.settle()
    val pristine = lab.pristine(family)
    refusal(Refusal.InvalidBytes)(preflight(lab, built, family))
    assertEquals(lab.pristine(family), pristine)
    assertEquals(lab.writes, Vector.empty)
  }}

  test("an object lengthened after its promotion is refused on the readback") { using { lab =>
    val built = build(lab, usual)
    val family = lab.family()
    whole(lab, built, family)
    lengthen(lab, built.extents.head.objectId)
    lab.settle()
    refusal(Refusal.InvalidBytes)(readback(lab, built, family).pages(Kind.FileExtent))
    assertEquals(lab.writes, Vector.empty)
  }}

  test("the root is compared even with no file: a header of another root, a borrow of another root and an ended borrow refuse; the binding is carried") { using { lab =>
    val other = RootBinding(lab.root.version, UUID.randomUUID(), UUID.randomUUID(), lab.root.device, lab.root.inode)
    val wrong = build(lab, bare, headerRoot = Some(other))
    val right = build(lab, bare)
    val family = lab.family()
    lab.prepare(family)
    lab.settle()
    val pristine = lab.pristine(family)
    refusal(Refusal.RootAuthority)(preflight(lab, wrong, family))
    refusal(Refusal.RootAuthority)(new MongoTransferArchiveFiles.Placement(lab.root, lab.store, lab.borrow(other), lab.inventory, limits))
    lab.live = false
    refusal(Refusal.RootAuthority)(preflight(lab, right, family))
    lab.live = true
    assertEquals(lab.pristine(family), pristine)
    assertEquals(lab.store.read(r => MongoFilePlacement.binding(r)), None)
    val (back, _, _) = whole(lab, right, family)
    assertEquals(lab.store.read(r => MongoFilePlacement.binding(r)), Some(lab.root))
    assertEquals(back.pages(Kind.FileExtent), Vector.empty)
    right.manifest.requireSame(back.rebuilt(right))
    lab.live = false
    refusal(Refusal.RootAuthority)(readback(lab, right, family))
  }}

  test("a promotion whose reply was lost resumes on a new family with no preflight object, installs once and writes nothing to the directory") { using { lab =>
    val built = build(lab, usual)
    val first = lab.family()
    lab.prepare(first)
    lab.settle()
    preflight(lab, built, first)
    copy(lab, built, first)
    promote(lab, built, first, () => objectRows(lab).nonEmpty)
    val installed = objectRows(lab)
    assert(installed.nonEmpty && installed.size < built.extents.size) // one origin's extents are in, the other's are not
    val resumed = lab.family(borrowed = lab.borrow())
    promote(lab, built, resumed)
    assertEquals(objectRows(lab).size, built.extents.size)
    assert(installed.forall(objectRows(lab).contains))
    val back = readback(lab, built, resumed)
    assertEquals(back.pages(Kind.FileExtent), built.extents.sortBy(key)(using keyOrder))
    built.manifest.requireSame(back.rebuilt(built))
    assertEquals(lab.dst.db.rows(MongoTransferStage.collection.name).size, 0)
    assertEquals(lab.writes, Vector.empty)
  }}

  /** The same archive on a target of its own whose joined budget is `budget` bytes, the bytes of the extent rows
    * alone: the install and the control's own writes cannot both fit, so the unit is refused whole. Nothing of the
    * product, the head or the directory changes, and the staged origin is still there. */
  private def refusedWhole(spec: Spec, budget: Long): Unit = MongoFixture { other =>
    DiskByteFixture.bound { (dir, root) => Using.resource(dir.openExclusive(root)) { disk =>
      val tight = new Lab(other, dir, root, disk)
      val small = limits.copy(writes = MongoExtentRows.Budget(Limits.production.unit, budget))
      val again = build(tight, spec)
      val bound = tight.family(spec = small)
      tight.prepare(bound)
      tight.settle()
      preflight(tight, again, bound)
      copy(tight, again, bound)
      val names = tight.listing()
      val got = intercept[TransferFailure](promote(tight, again, bound))
      assertEquals(got.code -> got.kind, Refusal.Limit -> Some(Kind.FileExtent))
      assertEquals(MongoExtentRows.collections.map(c => other.db.rows(c.name).size), Vector.fill(MongoExtentRows.collections.size)(0))
      assert(other.db.rows(MongoTransferStage.collection.name).exists(_.getInt32("kind").getValue == Kind.Origin.id)) // the origin is still staged
      assertEquals(tight.listing(), names)
      assertEquals(tight.writes, Vector.empty)
    }}
  }
  private def planned(lab: Lab): Long = MongoExtentRows.collections.flatMap(c => lab.dst.db.rows(c.name)).map(ContentRows.size).sum

  test("a joined budget that does not hold the install and the control's own writes installs nothing") { using { lab =>
    val one = Spec(epoch = false, Some(Vector(Vector.empty, Vector(twin, twin))))
    whole(lab, build(lab, one), lab.family())
    refusedWhole(one, planned(lab))
  }}

  test("a Store family refuses a Files manifest and a Files family a Store manifest, each by its placement") { using { lab =>
    val files = build(lab, usual)
    val store = build(lab, usual, placement = _ => Placement.Store)
    lab.prepare(lab.family())
    lab.settle()
    refusal(Refusal.Placement, Kind.Source)(preflight(lab, files, new MongoTransferArchiveImport(Wide)))
    refusal(Refusal.Placement, Kind.Source)(preflight(lab, store, lab.family()))
    assertEquals(lab.writes, Vector.empty)
  }}

  test("a joined unit of many files: the measured envelope, and the same unit refused whole beyond a budget") { using { lab =>
    val count = 200
    val built = build(lab, many(count))
    val family = lab.family()
    lab.settle()
    measured(s"envelope $count files") {
      val (back, totals, steps) = whole(lab, built, family)
      val rows = MongoExtentRows.collections :+ MongoFilePlacement.bindingRows
      val documents = rows.map(c => lab.dst.db.rows(c.name).size.toLong).sum
      val index = rows.map(c => lab.dst.db.rows(c.name).size.toLong * c.entries).sum
      val bson = rows.flatMap(c => lab.dst.db.rows(c.name)).map(ContentRows.size).sum
      assertEquals(back.pages(Kind.FileExtent), built.extents.sortBy(key)(using keyOrder))
      built.manifest.requireSame(back.rebuilt(built))
      assertEquals(lab.writes, Vector.empty)
      refusedWhole(many(count), bson)
      println(s"mfa envelope files=$count product documents=$documents index entries=$index bson bytes=$bson physical bytes=${built.extents.map(_.length + 1L).sum} " +
        s"inventory pages=${lab.listed} preflight joined documents=${totals._1} keys=${totals._2} units=${steps._1} longest unit=${steps._2} ms")
    }
  }}
}
