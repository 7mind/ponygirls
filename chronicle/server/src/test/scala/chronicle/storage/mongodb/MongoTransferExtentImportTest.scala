package chronicle.storage.mongodb

import chronicle.{ArchiveStateFixtures, Config, StorageFailureClass, UploadFixtures, UploadPolicy, Wire}
import chronicle.api.IngestReceipt
import chronicle.storage.files.{BoundedBlocks, ByteFailure, Candidate, CandidatePage, Cursor, DiskByteFixture, DiskImmutableBytes, ObjectId,
  ObservedImmutableBytes, OwnerIdentity, OwnerScope, RootBinding, Shard}
import chronicle.storage.files.ObservedImmutableBytes.Operation
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path, StandardOpenOption}
import java.util.UUID
import ponygirls.mongodb.{Doc, MongoStore, ReadUnit}
import scala.jdk.CollectionConverters.*
import scala.util.Using
import MongoExtentRows.Cost
import MongoTransferArchiveExtents.{RevisionCut, RootBorrow, Witness}
import MongoTransferExtentImport.{Cut, CutFile, DirectoryRefusal, ImportLimits, Input, Inventory}

final class MongoTransferExtentImportTest extends munit.FunSuite with MongoContentFixtures {
  import UploadFixtures.{declaration, part, pi, request, send}

  private val owner = "a"
  private val verifyLimit = BlockBytes.toLong + 1L // fixture envelope, not a deployment choice
  private val limits = ImportLimits(MongoExtentRows.Budget(Limits.production.unit, Limits.production.content.unitBytes), 8L * BlockBytes, 300, 128,
    MongoTransferArchiveExtents.Budget(MongoTransferArchiveNative.production, verifyLimit), Bounds.Production)

  private def measured(name: String)(run: => Unit): Unit = {
    def load = Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')
    val before = load
    val started = System.nanoTime()
    try run finally println(s"fl3 $name ms=${(System.nanoTime() - started) / 1000000L} load=$before->${load}")
  }
  private def refusal(expected: Refusal)(body: => Any): Unit = {
    val got = intercept[TransferFailure](body)
    assertEquals(got.code -> got.kind, expected -> Some(Kind.FileExtent))
  }
  private def directory(reason: DirectoryRefusal.Reason, count: Long, first: Option[ObjectId])(body: => Any): Unit =
    assertEquals(intercept[DirectoryRefusal](body), DirectoryRefusal(reason, count, first))

  /** The source archive (database `src`, its product writing the directory) and a bare target (database `dst`) over
    * the same directory: the target holds the revisions' and sources' names and no extent row. */
  private final class Lab(val src: MongoFixture, val dst: MongoFixture, val dir: DiskByteFixture.Root, val root: RootBinding, val disk: DiskImmutableBytes,
      of: Config) {
    val bytes: ObservedImmutableBytes = DiskByteFixture.observed(disk)
    val product = new MongoExternalContractStore(of, src, Limits.production, root, bytes, new ExternalFileFaults)
    product.initialize()
    val from: MongoStore = src.store()
    val to: MongoStore = dst.store()
    val archive: Digest = Digest.hash(utf8(dst.db.name))
    var live = true
    var named = Vector.empty[ObjectId]
    bytes.afterPrepare = p => { named :+= p.id }
    def borrow(bound: RootBinding = root): RootBorrow = new RootBorrow {
      def binding: RootBinding = bound
      def requireUnchanged(): Unit = if (!live) throw ByteFailure.Binding("fixture ended its borrow")
      def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = bytes.read(id, offset, count)
    }
    val held: Option[RootBorrow] = Some(borrow())
    def seen(r: ReadUnit): Witness = Witness(archive, r.head, root)
    def native(db: MongoStore, id: RevisionId): StoredRevision =
      db.read(r => Revisions.revision(Revisions.collection.in(r).get(Revisions.key(id.session, id.revision)).get))
    def cut(db: MongoStore, receipt: IngestReceipt, epoch: Option[UUID] = None): RevisionCut = {
      val id = RevisionId(receipt.sessionId, receipt.revision)
      val revision = native(db, id)
      RevisionCut(id, owner, revision.binding, epoch.fold[ArchiveOrigin](ArchiveOrigin.Legacy(id))(ArchiveOrigin.Epoch.apply),
        revision.files.iterator.map(f => ValueRef(f.bytes, Digest.parse(f.sha256))).toVector)
    }
    /** What the existing reader says of the source's product: the manifest's extents. */
    def extents(db: MongoStore, cuts: Vector[RevisionCut]): Vector[Record.FileExtent] = {
      val prepared = MongoTransferArchiveExtents.prepare(db, seen, held, cuts, limits.read)
      val all = Vector.newBuilder[Record.FileExtent]
      var next = Option.empty[MongoTransferArchiveExtents.Progress]
      var more = true
      while (more) {
        val page = prepared.page(db, seen, held, next, Bounds.Production)
        all ++= page.records
        next = page.next
        more = next.nonEmpty
      }
      all.result()
    }
    def manifest(cuts: Vector[RevisionCut], records: Vector[Record.FileExtent], at: MongoStore = from): Input = {
      val natives = cuts.map(c => c -> native(at, c.id))
      val made = natives.map { (c, n) => Cut(c.id, c.binding, c.origin, c.files.zipWithIndex.map((f, i) => CutFile(n.files(i).path, FileId(c.origin, i), f))) }
      val files: Vector[Record.File] = made.flatMap(_.files).groupBy(_.origin).toVector.map { (id, all) =>
        val whole: Record.File = Record.File(id, all.map(_.prefix).maxBy(_.length))
        whole
      }
      Input(natives.map((c, n) => c.origin -> n.extent.epoch).toMap, made, files, records)
    }
    /** The names the product has: sources and revisions, as a transfer's earlier families installed them. */
    def names(): Unit = {
      val sources = from.read(r => Sources.collection.in(r).all(ponygirls.mongodb.Query.all))
      val revisions = from.read(r => Revisions.collection.in(r).all(ponygirls.mongodb.Query.all))
      to.write { w => Sources.collection.in(w).insertAll(sources); Revisions.collection.in(w).insertAll(revisions) }
    }
    def install(plan: MongoTransferExtentImport.Plan): Cost = to.write(w => plan.install(w, Cost.empty))
    def inventory: Inventory = new Inventory {
      def shards(): Vector[Shard] = Using.resource(Files.list(dir.path.resolve("objects"))) { list =>
        list.iterator().asScala.map(p => Shard(Integer.parseInt(p.getFileName.toString, 16))).toVector
      }
      def page(shard: Shard, after: Option[Cursor], limit: Int): CandidatePage = disk.candidates(shard, after, limit)
    }
    def inverse(cuts: Vector[RevisionCut], on: MongoStore = to, inside: Inventory = inventory, bounds: ImportLimits = limits): MongoTransferExtentImport.Inverse =
      MongoTransferExtentImport.inverse(on, seen, held, inside, cuts, bounds)
    def listing(): Vector[(String, Long)] = Using.resource(Files.walk(dir.path.resolve("objects"))) { walk =>
      walk.iterator().asScala.filter(Files.isRegularFile(_)).map(p => dir.path.relativize(p).toString -> Files.size(p)).toVector.sorted
    }
    def rows: Int = MongoExtentRows.collections.map(c => dst.db.rows(c.name).size).sum
    def stray(size: Int = 5): ObjectId = {
      val token = MongoFilePlacement.fresh(OwnerIdentity(UUID.randomUUID(), OwnerScope.Writer, UUID.randomUUID()))
      val data = Array.fill[Byte](size)(7)
      disk.withStaging(token)(disk.put(token, BoundedBlocks(size.toLong, None, Iterator(data)))).id
    }
  }
  private def using[A](work: Lab => A): A = withSource(config) { s =>
    val twin = new MongoExternalContractStore(config, s.dst, Limits.production, s.root, s.bytes, new ExternalFileFaults)
    twin.initialize()
    work(s)
  }
  private def withSource[A](of: Config)(work: Lab => A): A = MongoFixture { src => MongoFixture { dst =>
    DiskByteFixture.bound { (dir, root) => Using.resource(dir.openExclusive(root)) { disk => work(new Lab(src, dst, dir, root, disk, of)) }}
  }}
  private def extent(cut: RevisionCut, file: Int, id: ObjectId, at: Long, content: Vector[Byte], root: RootBinding): Record.FileExtent =
    Record.FileExtent(FileId(cut.origin, file), at, id, 0L, content.size.toLong, Digest.hash(content), root)
  private def mutate(db: MongoStore, collection: Collection, id: String)(change: org.bson.BsonDocument => Unit)(body: => Any): Unit = {
    val original = db.read(r => collection.in(r).get(id).get)
    db.write { w => val row = original.clone(); change(row); collection.in(w).put(row) }
    try body finally db.write(w => collection.in(w).put(original))
  }

  /** One appended epoch of two revisions that share an object (the second adds two), and a legacy revision of an empty
    * and a second file. */
  private final case class Archive(before: RevisionCut, latest: RevisionCut, legacy: RevisionCut, expected: Vector[Record.FileExtent],
      base: Vector[Byte], one: Vector[Byte], two: Vector[Byte], other: Vector[Byte])
  private def populate(s: Lab): Archive = {
    val source = identity()
    val base = ArchiveStateFixtures.question
    val one = pi("a1", "u1", "assistant", "ört 🌱", 2)
    val two = pi("u2", "a1", "user", "second appended object", 3)
    val first = s.product.archive.ingest(owner, request(source, 0, base))
    val prefixObject = s.named.last
    val uploads = s.product.uploads(config, UploadPolicy.production)
    val attempt = uploads.open(owner, declaration(source, 1, base ++ one ++ two, Some(base))).uploadId
    send(uploads, owner, attempt, part(0, one))
    val firstPart = s.named.last
    send(uploads, owner, attempt, part(1, two))
    val secondPart = s.named.last
    val last = uploads.commit(owner, attempt)
    val blank = file("empty.jsonl", Nil)
    val other = file("other.jsonl", List(header))
    val multi = revision(identity(), 0, Nil).copy(files = List(blank, other), digest = Wire.hash(other.content))
    val otherReceipt = s.product.archive.ingest(owner, multi)
    val otherObject = s.named.last
    val portable = UUID.randomUUID()
    val before = s.cut(s.from, first, Some(portable))
    val latest = s.cut(s.from, last, Some(portable))
    val legacy = s.cut(s.from, otherReceipt)
    def bytes(text: String): Vector[Byte] = text.getBytes(UTF_8).toVector
    val expected = Vector(extent(before, 0, prefixObject, 0, bytes(base.raw), s.root),
      extent(latest, 0, firstPart, bytes(base.raw).size, bytes(one.raw), s.root),
      extent(latest, 0, secondPart, bytes(base.raw).size + bytes(one.raw).size, bytes(two.raw), s.root),
      extent(legacy, 1, otherObject, 0, bytes(other.content), s.root))
    Archive(before, latest, legacy, expected, bytes(base.raw), bytes(one.raw), bytes(two.raw), bytes(other.content))
  }
  private def cutsOf(a: Archive): Vector[RevisionCut] = Vector(a.legacy, a.latest, a.before)
  /** The cuts as the product's names give them on a target that was installed, as the manifest's origin selects. */
  private def reconstructed(s: Lab, cuts: Vector[RevisionCut], on: MongoStore): Vector[RevisionCut] = cuts.map { c =>
    val id = c.id
    val revision = s.native(on, id)
    c.copy(binding = revision.binding, files = revision.files.iterator.map(f => ValueRef(f.bytes, Digest.parse(f.sha256))).toVector)
  }
  private def refused(body: => Any): Unit = assertEquals(intercept[TransferFailure](body).kind, Some(Kind.FileExtent))
  private def twins(s: Lab): RevisionCut = {
    val fs = List(file("a.jsonl", List(header)), file("b.jsonl", List(header)))
    val pair = revision(identity(), 0, Nil).copy(files = fs, digest = Wire.hash(fs.map(_.content).mkString))
    s.cut(s.from, s.product.archive.ingest(owner, pair))
  }

  test("a directory's existing objects are installed as native extents; the reader returns the same extents and bytes and the directory is untouched") { measured("round-trip") { using { s =>
    val a = populate(s)
    val cuts = cutsOf(a)
    val records = s.extents(s.from, cuts)
    assertEquals(records, a.expected)
    s.names()
    val listing = s.listing()
    val operations = s.bytes.operations.size
    val input = s.manifest(cuts, records)
    val plan = MongoTransferExtentImport.plan(input, s.held.get, limits)
    assertEquals(s.rows, 0)
    val cost = s.install(plan)
    assertEquals(cost, plan.cost)
    val closed = s.dst.store()
    val result = s.inverse(reconstructed(s, cuts, closed), closed)
    assertEquals(result.extents, a.expected)
    assertEquals(result.objects, a.expected.size)
    assertEquals(s.listing(), listing)
    assert(s.bytes.operations.drop(operations).forall { case _: Operation.Read => true; case _ => false })
    println(s"fl3 round-trip cost=$cost physical=${plan.physicalBytes} readPages=${result.readPages} inventoryPages=${result.inventoryPages}")

    // The bytes themselves, through the product's own reader of the installed extents: the earlier cut, the whole,
    // a window across two objects and the empty file.
    val external = new MongoFilePlacement.External(s.root, s.bytes, Limits.production)
    val epoch = ContentEpoch(a.latest.id.session, 1)
    def window(epoch: ContentEpoch, file: Int, end: Int, from: Int, until: Int): Vector[Byte] =
      closed.read(r => external.window(r, epoch, file, end, from.toLong, until.toLong)).toVector
    val whole = a.base ++ a.one ++ a.two
    assertEquals(window(epoch, 0, a.base.size, 0, a.base.size), a.base)
    assertEquals(window(epoch, 0, whole.size, 0, whole.size), whole)
    assertEquals(window(epoch, 0, whole.size, a.base.size - 4, a.base.size + 4), whole.slice(a.base.size - 4, a.base.size + 4))
    assertEquals(window(epoch, 0, whole.size, a.base.size + a.one.size - 2, whole.size), whole.drop(a.base.size + a.one.size - 2))
    val legacy = ContentEpoch(a.legacy.id.session, a.legacy.id.revision)
    assertEquals(window(legacy, 1, a.other.size, 0, a.other.size), a.other)
    assertEquals(window(legacy, 0, 0, 0, 0), Vector.empty[Byte])
  }}}

  test("a longer object with the correct prefix, altered bytes of equal length and moved ownership give no promotion and no original bytes") { measured("refusals") { using { s =>
    val a = populate(s)
    val cuts = cutsOf(a) :+ twins(s)
    val records = s.extents(s.from, cuts)
    s.names()
    val input = s.manifest(cuts, records)
    def plan(): MongoTransferExtentImport.Plan = MongoTransferExtentImport.plan(input, s.held.get, limits)
    val target = a.expected(1).objectId
    val path = DiskByteFixture.finalPath(s.dir.path, target)
    val original = Files.readAllBytes(path)
    def damaged(change: Array[Byte] => Array[Byte])(body: => Any): Unit = {
      Files.write(path, change(original), StandardOpenOption.TRUNCATE_EXISTING)
      try body finally Files.write(path, original, StandardOpenOption.TRUNCATE_EXISTING)
    }
    val longer = (b: Array[Byte]) => b :+ 1.toByte
    val flipped = (b: Array[Byte]) => { val c = b.clone(); c(0) = (c(0) ^ 1).toByte; c }
    // Before the install: no promotion, nothing written.
    damaged(longer)(refusal(Refusal.InvalidBytes)(plan()))
    damaged(flipped)(refusal(Refusal.InvalidBytes)(plan()))
    assertEquals(s.rows, 0)
    s.install(plan())
    val cuts2 = reconstructed(s, cuts, s.to)
    assertEquals(s.inverse(cuts2).extents, records)
    // After it, the staged input unchanged: the inverse refuses, and returns no bytes.
    damaged(longer)(refusal(Refusal.InvalidBytes)(s.inverse(cuts2)))
    damaged(flipped)(refusal(Refusal.InvalidBytes)(s.inverse(cuts2)))
    val objects = MongoExtentRows.Objects
    mutate(s.to, objects, target.hex)(_.put("start", Doc.long(1L)))(refused(s.inverse(cuts2)))
    mutate(s.to, objects, target.hex)(_.put("source", Doc.text(UUID.randomUUID().toString)))(refused(s.inverse(cuts2)))
    // An unreferenced Named object, however well formed, is ownership the live files do not reach.
    val unowned = ObjectId(5L << 56, 1L)
    val row = MongoExtentRows.obj(s.root, MongoExtentRows.Held(unowned, a.latest.id.session, UUID.randomUUID(), 0L, 1L,
      chronicle.storage.files.Sha256("0" * 64), new Array[Byte](32), chronicle.storage.files.WriterGeneration(UUID.randomUUID()),
      MongoExtentRows.ObjectState.Named, None))
    s.to.write(w => objects.in(w).insert(row))
    refusal(Refusal.Placement)(s.inverse(cuts2))
    s.to.write(w => objects.in(w).delete(unowned.hex))
    assertEquals(s.inverse(cuts2).extents, records)
    // A tail moved between the two files of identical length.
    val epoch = ContentEpoch(cuts.last.id.session, 1)
    val files = (0 to 1).map(i => MongoExtentRows.file(MongoFilePlacement.view(epoch, i, 0L)))
    val (segments, tails) = s.to.read { r =>
      val rows = files.map(k => MongoExtentRows.Segments.in(r).get(MongoExtentRows.segmentKey(k, 0L)).get)
      rows -> rows.map(row => MongoExtentRows.Tails.in(r).get(row.getString("tail").getValue).get)
    }
    s.to.write { w =>
      for (i <- 0 to 1) {
        val moved = tails(i).clone()
        moved.put("file", Doc.int(1 - i))
        MongoExtentRows.Tails.in(w).put(moved)
        val segment = segments(i).clone()
        segment.put("tail", tails(1 - i).get("_id"))
        MongoExtentRows.Segments.in(w).put(segment)
      }
    }
    refused(s.inverse(cuts2))
    s.to.write { w => (0 to 1).foreach { i => MongoExtentRows.Tails.in(w).put(tails(i)); MongoExtentRows.Segments.in(w).put(segments(i)) } }
    assertEquals(s.inverse(cuts2).extents, records)
  }}}

  test("a manifest the directory or the revision cuts cannot carry is refused before any write") { measured("plan") { using { s =>
    val a = populate(s)
    val cuts = cutsOf(a)
    val records = s.extents(s.from, cuts)
    s.names()
    val input = s.manifest(cuts, records)
    def plan(changed: Input): Any = MongoTransferExtentImport.plan(changed, s.held.get, limits)
    def replaced(at: Int)(change: Record.FileExtent => Record.FileExtent): Input = input.copy(extents = input.extents.updated(at, change(input.extents(at))))
    refusal(Refusal.InvalidDensity)(plan(replaced(1)(_.copy(objectOffset = 1L))))
    refusal(Refusal.InvalidDensity)(plan(replaced(1)(e => e.copy(offset = e.offset + 1L))))
    refusal(Refusal.InvalidDensity)(plan(input.copy(extents = input.extents :+ input.extents(1))))
    refusal(Refusal.InvalidBytes)(plan(replaced(1)(_.copy(sha256 = Digest.hash(utf8("another object"))))))
    refusal(Refusal.RootAuthority)(plan(replaced(1)(_.copy(root = s.root.copy(nonce = UUID.randomUUID())))))
    refusal(Refusal.MissingLink)(plan(input.copy(files = input.files.tail)))
    refusal(Refusal.MissingLink)(plan(input.copy(extents = input.extents.map(_.copy(file = FileId(ArchiveOrigin.Epoch(UUID.randomUUID()), 0))))))
    // A prefix that ends inside an object is not representable: nothing is cut, re-chunked or given an offset.
    val latest = input.cuts.find(_.id == a.latest.id).get
    val inside = latest.copy(id = latest.id.copy(revision = 99),
      files = latest.files.map(f => f.copy(prefix = ValueRef(a.base.size + 2L, Digest.hash(a.base ++ a.one.take(2))))))
    refusal(Refusal.InvalidDensity)(plan(input.copy(cuts = input.cuts :+ inside)))
    // A wrong digest of a prefix that does end at an object.
    refusal(Refusal.InvalidBytes)(plan(input.copy(cuts = input.cuts.map { c =>
      if (c.id == a.before.id) c.copy(files = c.files.map(f => f.copy(prefix = ValueRef(f.prefix.length, Digest.hash(utf8("not the prefix")))))) else c
    })))
    s.live = false
    refusal(Refusal.RootAuthority)(plan(input))
    s.live = true
    assertEquals(s.rows, 0)
    // The product's own names are judged in the caller's unit: a revision under another binding writes nothing.
    val id = a.before.id
    mutate(s.to, Revisions.collection, Revisions.key(id.session, id.revision))(_.put("binding", Doc.text(UUID.randomUUID().toString))) {
      refusal(Refusal.TargetChanged)(s.install(MongoTransferExtentImport.plan(input, s.held.get, limits)))
    }
    assertEquals(s.rows, 0)
    s.install(MongoTransferExtentImport.plan(input, s.held.get, limits))
    refusal(Refusal.Duplicate)(s.install(MongoTransferExtentImport.plan(input, s.held.get, limits)))
  }}}

  test("the directory inventory is mandatory: a file no row owns, a row whose file is absent, a short page and a repeated id are refused") { measured("inventory") { using { s =>
    val a = populate(s)
    val cuts = cutsOf(a)
    val records = s.extents(s.from, cuts)
    s.names()
    s.install(MongoTransferExtentImport.plan(s.manifest(cuts, records), s.held.get, limits))
    val cuts2 = reconstructed(s, cuts, s.to)
    val clean = s.inverse(cuts2)
    assertEquals(clean.extents, records)
    assertEquals(clean.objects, records.size)
    val unowned = s.stray()
    directory(DirectoryRefusal.Reason.Surplus, 1L, Some(unowned))(s.inverse(cuts2))
    Files.delete(DiskByteFixture.finalPath(s.dir.path, unowned))
    assertEquals(s.inverse(cuts2).extents, records)
    // The lender says a file is not there although its row is: refused by the inventory, not by a read.
    val hidden = records.head.objectId
    val omitting = new Inventory {
      def shards(): Vector[Shard] = s.inventory.shards()
      def page(shard: Shard, after: Option[Cursor], limit: Int): CandidatePage = {
        val page = s.inventory.page(shard, after, limit)
        page.copy(entries = page.entries.filterNot(_.id == hidden))
      }
    }
    directory(DirectoryRefusal.Reason.Absent, 1L, Some(hidden))(s.inverse(cuts2, inside = omitting))
    // And the file really gone: the rows' reader refuses before any inventory is consulted.
    val path = DiskByteFixture.finalPath(s.dir.path, hidden)
    val kept = Files.readAllBytes(path)
    Files.delete(path)
    refusal(Refusal.InvalidBytes)(s.inverse(cuts2))
    Files.write(path, kept)
    assertEquals(s.inverse(cuts2).extents, records)
    val endless = new Cursor {}
    val shard = Shard(0)
    val short = new Inventory {
      def shards(): Vector[Shard] = Vector(shard)
      def page(of: Shard, after: Option[Cursor], limit: Int): CandidatePage = CandidatePage(Vector.empty, Some(endless))
    }
    directory(DirectoryRefusal.Reason.Page, 1L, None)(s.inverse(cuts2, inside = short))
    val twice = ObjectId(1L, 2L)
    val repeating = new Inventory {
      def shards(): Vector[Shard] = Vector(shard)
      def page(of: Shard, after: Option[Cursor], limit: Int): CandidatePage = CandidatePage(Vector(Candidate.Final(twice), Candidate.Final(twice)), None)
    }
    directory(DirectoryRefusal.Reason.Repeat, 1L, Some(twice))(s.inverse(cuts2, inside = repeating))
  }}}

  test("an empty file is not a missing file, and a borrow released before the empty end of the walk is refused") { measured("empty") { using { s =>
    val blank = file("empty.jsonl", Nil)
    val one = revision(identity(), 0, Nil).copy(files = List(blank), digest = blank.sha256)
    val cut = s.cut(s.from, s.product.archive.ingest(owner, one), Some(UUID.randomUUID()))
    assertEquals(s.extents(s.from, Vector(cut)), Vector.empty)
    s.names()
    val input = s.manifest(Vector(cut), Vector.empty)
    refusal(Refusal.MissingLink)(MongoTransferExtentImport.plan(input.copy(files = Vector.empty), s.held.get, limits))
    s.install(MongoTransferExtentImport.plan(input, s.held.get, limits))
    val again = reconstructed(s, Vector(cut), s.to)
    assertEquals(s.inverse(again).extents, Vector.empty)
    s.live = false
    refusal(Refusal.RootAuthority)(s.inverse(again))
    refusal(Refusal.RootAuthority)(MongoTransferExtentImport.plan(input, s.held.get, limits))
  }}}

  test("the stated envelope installs with its joined costs and walks back; one byte over the joined budget writes nothing") { measured("envelope") { withSource(config.copy(maxFiles = 400)) { s =>
    // At promotion the target needs the Files archive family's layout and first-copy binding, not a second serving installation.
    s.to.direct.prepare()
    val placement = new MongoTransferArchiveFiles.Placement(s.root, s.to, s.held.get, s.inventory, limits)
    val family = new MongoTransferArchiveImport(limits.page, Some(placement))
    family.collections.foreach(c => s.to.direct.ensure(c.name, c.indexes))
    s.to.write(family.firstCopy.get.initialize)
    val count = 400
    val fs = (0 until count).map(i => file(s"f$i.jsonl", List(header, line(s"m$i", "x" * 20)))).toList
    val big = revision(identity(), 0, Nil).copy(files = fs, digest = Wire.hash(fs.map(_.content).mkString))
    val cut = s.cut(s.from, s.product.archive.ingest(owner, big))
    val records = s.extents(s.from, Vector(cut))
    assertEquals(records.size, count)
    s.names()
    val input = s.manifest(Vector(cut), records)
    def nanos(work: => Any): Long = { val at = System.nanoTime(); work; (System.nanoTime() - at) / 1000000L }
    val others = Cost(5L, 11L, 4096L) // what the caller's promotion writes beside the extents
    var plan = Option.empty[MongoTransferExtentImport.Plan]
    val planMs = nanos { plan = Some(MongoTransferExtentImport.plan(input, s.held.get, limits)) }
    val joined = plan.get.cost + others
    val exact = limits.copy(writes = MongoExtentRows.Budget(UnitBounds(joined.documents.toInt, joined.entries.toInt), joined.bytes), physicalBytes = plan.get.physicalBytes)
    val short = MongoTransferExtentImport.plan(input, s.held.get, exact.copy(writes = MongoExtentRows.Budget(exact.writes.unit, joined.bytes - 1L)))
    val head = s.to.read(_.head)
    assertEquals(failure(s.to.write(w => short.install(w, others))), (Some(StorageFailureClass.UnitTooLarge), Some(UnitBounds.State)))
    assertEquals(s.rows, 0)
    assertEquals(s.to.read(_.head), head)
    val installMs = nanos { s.to.write(w => MongoTransferExtentImport.plan(input, s.held.get, exact).install(w, others)) }
    var result = Option.empty[MongoTransferExtentImport.Inverse]
    val again = reconstructed(s, Vector(cut), s.to)
    val inverseMs = nanos { result = Some(s.inverse(again)) }
    assertEquals(result.get.extents, records)
    refusal(Refusal.Limit)(s.inverse(again, bounds = limits.copy(inventoryPages = result.get.inventoryPages - 1)))
    println(s"fl3 envelope files=$count objects=${records.size} joined=$joined physical=${plan.get.physicalBytes} planMs=$planMs installMs=$installMs inverseMs=$inverseMs " +
      s"readPages=${result.get.readPages} inventoryPages=${result.get.inventoryPages}")
  }}}
}
