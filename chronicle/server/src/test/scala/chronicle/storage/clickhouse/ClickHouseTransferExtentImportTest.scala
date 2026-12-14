package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{EpochWriter, Fixtures, MessageChain, PostgresLifecycle, ResumableSha256, Uploads, Wire as ChronicleWire}
import chronicle.api.Message
import chronicle.storage.files.{BoundedBlocks, ByteFailure, CandidatePage, Cursor as DiskCursor, DiskImmutableBytes, FileLayout, ObjectId, OwnerIdentity,
  OwnerScope, RootBinding, Sha256, Shard, WriterGeneration, WriterToken}
import chronicle.storage.transfer.{Backend, ExportWitness, FreezeId, FreezeRequest, Frozen, NativeHead, Refusal, Reservation, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseEngine, Engines, RuntimeInventory, Wire, WireAnswer, WireRequest}
import scala.jdk.CollectionConverters.*
import scala.util.Using

final class ClickHouseTransferExtentImportTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHouseTransferExtentImport.{DirectoryInventory, MaxProofRows, Prepared, UnownedObjects, prepare}
  import ClickHouseTransferFileExtentsRead.{BoundReader, Cut, borrowing}
  import ClickHouseFileRows.{SliceProof, span}

  override val munitTimeout = ClickHouseAdapter.LegBound

  private final class Input(val records: Vector[Record]) extends ClickHouseTransferArchiveImportPlan.Input {
    def get(k: Key): Option[Record] = records.find(key(_) == k)
    def group(kind: Kind, prefix: Vector[Part]): Vector[Record] = records.filter(r => r.kind == kind && key(r).parts.startsWith(prefix))
    def block(parent: Key, field: ValueField, offset: Long): Record.ValueBlock = throw new NoSuchElementException(parent.toString)
  }
  private val owner = "a"
  private val path = "raw.jsonl"
  private val base = utf8("{\"id\":\"base\"}\n")
  private val next = utf8("{\"id\":\"next\"}\n")
  private def hash(b: Bytes): Digest = Digest.hash(b)
  private def ref(b: Bytes): ValueRef = ValueRef(b.size.toLong, hash(b))
  private def run[A](body: IO[A]): A = body.unsafeRunSync()
  private def hostLoad: String = scala.util.Try(Files.readString(Path.of("/proc/loadavg")).takeWhile(_ != ' ')).getOrElse("unavailable")
  private def timed[A](name: String)(work: => A): A = {
    val start = System.nanoTime()
    val before = hostLoad
    try work finally println(s"fl4 $name: ${(System.nanoTime() - start) / 1000000} ms, load $before -> $hostLoad")
  }
  private def refusal(code: Refusal)(body: => Any): Unit = {
    val caught = intercept[TransferFailure](body)
    assertEquals(caught.code, code)
  }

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
  private final case class Data(source: Record.Source, rows: Vector[Record.Revision], extents: Vector[Record.FileExtent], file: FileId,
      records: Vector[Record]) {
    def cut(i: Int): Cut = Cut(owner, rows(i).id, rows(i).binding, file)
  }
  /** One JSONL record per independently named PG-style part; a cut can carry several parts. */
  private def data(disk: DiskImmutableBytes, batches: Vector[Vector[Bytes]], made: Vector[Record.FileExtent], hasMessage: Boolean): Data = {
    val file = made.headOption.fold(FileId(ArchiveOrigin.Epoch(UUID.randomUUID()), 0))(_.file)
    val ArchiveOrigin.Epoch(id) = file.origin: @unchecked
    val request = Fixtures.snapshot().copy(source = identity(), messages = Nil, files = Nil)
    val src = new Record.Source(id, owner, Uploads.sourceKey(request.source), batches.size, None, false)
    val message = Message("next", None, "user", "a native message", None, batches.map(_.size).sum - 1)
    val encoded = ChronicleWire.encode(Message.codecJson, message)
    var raw = Vector.empty[Byte]
    var parsed = 0
    val keyed = Vector.newBuilder[Record]
    val revisionFiles = Vector.newBuilder[Record]
    val rows = batches.zipWithIndex.map { (parts, i) =>
      raw ++= parts.flatten
      parts.foreach { bytes =>
        val json = io.circe.parser.parse(new String(bytes.toArray, java.nio.charset.StandardCharsets.UTF_8)).toOption.get
        json.hcursor.get[String]("id").toOption.foreach(value => keyed += Record.RecordKey(file.origin, parsed, hash(utf8(value))))
        parsed += 1
      }
      val carried = hasMessage && i == batches.size - 1
      val held = if (carried) List(message) else Nil
      val chain = MessageChain.extend(MessageChain.initial, held)
      val prefix = Prefix(held.size, parsed, raw.size.toLong,
        if (carried) utf8(encoded.noSpaces).size.toLong else 0L, if (carried) 1L else 0L,
        ResumableSha256().update(raw.toArray).state.toVector, Digest(chain.toVector), None)
      val rev = RevisionId(id, i + 1)
      revisionFiles += Record.RevisionFile(rev, 0, file, path, ref(raw))
      val ask = again(request, i).copy(digest = hash(raw).hex, messages = held)
      new Record.Revision(rev, UUID.randomUUID(), file.origin, Some(ask.digest),
        Value.SemanticJson(ChronicleWire.parse(EpochWriter.envelope(ask))), Some(prefix), held.size, 1)
    }
    val origin = Record.Origin(file.origin, id, Some(path), rows.last.messages, parsed)
    val messages = Vector.empty[Record] ++ Option.when(hasMessage)(Record.Message(file.origin, 0, message.id, Value.SemanticJson(encoded)))
    Data(src, rows, made, file, Vector(src, origin, Record.File(file, ref(raw))) ++ rows ++ revisionFiles.result() ++ keyed.result() ++ messages)
  }

  private def objectPath(dir: Path, id: ObjectId): Path = dir.resolve(FileLayout.Objects).resolve(id.shard.hex).resolve(FileLayout.finalName(id))
  private final class Inventory(dir: Path, disk: DiskImmutableBytes) extends DirectoryInventory {
    var pages = 0
    def shards(): Vector[Shard] = Using.resource(Files.list(dir.resolve(FileLayout.Objects))) { entries =>
      entries.iterator().asScala.map(p => Shard(Integer.parseInt(p.getFileName.toString, 16))).toVector.sortBy(_.value)
    }
    def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = {
      pages += 1
      disk.candidates(shard, after, limit)
    }
  }
  private final class Observed(disk: DiskImmutableBytes) extends BoundReader {
    private val held = borrowing(disk)
    val binding: RootBinding = disk.binding
    var reads = 0L
    var revoked = false
    def requireUnchanged(): Unit = {
      if (revoked) throw ByteFailure.Binding("revoked fixture borrow")
      held.requireUnchanged()
    }
    def read(id: ObjectId, offset: Long, length: Int): Array[Byte] = {
      reads += length
      held.read(id, offset, length)
    }
  }
  private final class Meter(underlying: Wire) extends Wire {
    var queries = 0L
    var rows = 0L
    var bytes = 0L
    var reply = 0L
    var rawInserts = 0
    var complement = Map.empty[String, (Long, Long, Long)]
    def reset(): Unit = { queries = 0; rows = 0; bytes = 0; reply = 0; complement = Map.empty }
    def send(request: WireRequest): WireAnswer = {
      val sql = ClickHouseFixture.text(request)
      val before = System.nanoTime()
      val answer = underlying.send(request)
      if (sql.startsWith(s"INSERT INTO ${ChronicleTables.Raw.name} ")) rawInserts += 1
      if (sql.contains("extent_rows AS")) {
        val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
        def measure(field: String): Long = summary.flatMap(c => c.get[Long](field).toOption.orElse(c.get[String](field).toOption.flatMap(_.toLongOption))).getOrElse(0L)
        queries += 1
        rows += measure("read_rows")
        bytes += measure("read_bytes")
        reply = reply.max(answer.body.length.toLong)
        val args = request.query.toMap
        if (args.get("param_snapshot_prefix_0").contains("")) {
          complement += args("param_snapshot_kind_0") -> ((measure("read_rows"), measure("read_bytes"), (System.nanoTime() - before) / 1000000))
        }
      }
      answer
    }
  }
  private def native(fixture: ClickHouseFixture): RuntimeInventory = new RuntimeInventory(fixture.db.direct, fixture.db.name, Engines.Units)
  private def reserve(db: RuntimeInventory, engine: ClickHouseEngine, binding: RootBinding): Reservation = {
    run(engine.createTables(ChronicleTables.SegmentTables))
    val id = TargetId(db.identity(), db.database, Backend.ClickHouse)
    val freeze = FreezeId(UUID.randomUUID())
    val placement = Placement.Files(binding)
    val proof = hash(Vector.empty)
    val frozen = Frozen(FreezeRequest(freeze, id, placement), Header(PostgresLifecycle.searchFillSchema._2, binding.archive,
      freeze.value, Instant.EPOCH, placement, proof, proof, proof, proof))
    val reservation = Reservation(frozen, proof)
    run(engine.write { v =>
      assertEquals(v.head, 0L)
      v.put(ClickHouseTransferRows.state(reservation, serving = false))
    })
    reservation
  }
  private def witness(db: RuntimeInventory, reservation: Reservation): ExportWitness.Target = {
    val head = db.current().get
    ExportWitness.Target(reservation, NativeHead(reservation.target, head.sequence, utf8(head.id)))
  }
  private def planned(f: ClickHouseFixture, reader: Observed, inventory: DirectoryInventory, datasets: Data*): Prepared = {
    val extents = datasets.toVector.flatMap(_.extents).sortBy(key)(using keyOrder)
    prepare(new Input(datasets.toVector.flatMap(_.records)), datasets.toVector.map(_.source), extents, Placement.Files(reader.binding), reader, inventory, f.limits)
  }
  private def install(engine: ClickHouseEngine, p: Prepared, datasets: Data*): (Int, Long, Long) = {
    import ClickHouseTransferKindSeam.Acknowledged
    run(engine.write(_.put(p.rootProduct)))
    var versions = 2 // commit header + ready row
    var largest = RawFiles.maxControlLine(p.rootProduct)
    var bytes = Measure.HeaderBytes + Measure.of(p.rootProduct)
    var complementBytes = 0L
    datasets.foreach { d =>
      d.rows.foreach { r =>
        val cut = p.revisions(r.id)
        val installed = run(engine.write { v =>
          val acks = cut.plan.inserts.map { i =>
            val stage = v.staging.open(i.table, i.namespace, i.source)
            stage.insert(i.rows)
            Acknowledged(i.table, i.namespace, i.source, v.record(stage))
          }
          val rows = cut.plan.control(acks)
          rows.foreach(v.put)
          rows
        })
        versions += 1 + installed.size
        largest = largest.max(installed.map(RawFiles.maxControlLine).max)
        bytes += Measure.HeaderBytes + installed.map(Measure.of).sum
        complementBytes += installed.filter(row => ClickHouseTransferExtentImport.InventoryKinds.exists(_.name == row.kind)).map(Measure.of).sum
      }
      val head = RevRow.value(p.revisions(d.rows.last.id).row)
      run(engine.write { v =>
        v.put(SrcRow.row(StoredSource(head.source, owner, d.source.sourceKey, head.revision, head.epoch, None, false)))
        v.put(SourceRow.row(owner, d.source.sourceKey, head.source))
        v.put(SrcByRow.row(HeadDescription(owner, head.source, head.revision, head.messages, head.messageTime, "")))
      })
    }
    println(s"fl4 complement product charge: $complementBytes bytes")
    (versions, bytes, largest)
  }

  test("a multipart Files revision is imported without any wire FileBlock") { timed("multipart") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      val bucket = RawFiles.BucketBytes.toInt
      val start = "{\"id\":\"next\",\"text\":\""
      val end = "😀\"}\n"
      val small = Vector.fill(5)(utf8("{}\n"))
      val large = utf8(start + ("x" * (2 * bucket - base.size - small.flatten.size - utf8(start + end).size)) + end)
      val slices = small :+ large
      val second = slices.flatten
      val raw = base ++ second
      val meter = new Meter(fixture.db.wire())
      val writer = fixture.over(_ => meter)
      val db = native(fixture)
      val reservation = reserve(db, writer, root)
      val (source, empty, plan) = Using.resource(directory.openExclusive(root)) { disk =>
        val made = put(disk, UUID.randomUUID(), base +: slices, Shard.apply)
        Files.createDirectory(directory.path.resolve(FileLayout.Objects).resolve(Shard(made.size).hex),
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        val source = data(disk, Vector(Vector(base), slices), made, hasMessage = true)
        val empty = data(disk, Vector(Vector.empty), Vector.empty, hasMessage = false)
        val observed = new Observed(disk)
        val inventory = new Inventory(directory.path, disk)
        val before = System.nanoTime()
        val plan = planned(fixture, observed, inventory, source, empty)
        val planning = (System.nanoTime() - before) / 1000000
        val (versions, bytes, largest) = install(writer, plan, source, empty)
        println(s"fl4 fit plan: ${made.size} extents, ${inventory.pages} inventory pages, ${observed.reads} requested disk bytes, " +
          s"$versions product versions, $bytes charged bytes, $largest largest row bytes, $planning ms; zero native reads in planning")
        (source, empty, plan)
      }
      assertEquals(meter.rawInserts, 0)
      val reopened = fixture.over(_ => meter)
      Using.resource(directory.openExclusive(root)) { disk =>
        val observed = new Observed(disk)
        val inventory = new Inventory(directory.path, disk)
        val reader = new ClickHouseTransferFileExtentsRead(reopened, db, observed)
        val at = witness(db, reservation)
        meter.reset()
        val before = System.nanoTime()
        run(plan.verify(at, reader, inventory))
        println(s"fl4 fit inverse: ${inventory.pages} inventory pages, ${meter.queries} extent scans, ${meter.rows} physical rows, " +
          s"${meter.bytes} physical bytes, ${meter.reply} peak reply bytes, ${observed.reads} requested disk bytes, ${(System.nanoTime() - before) / 1000000} ms")
        meter.complement.toVector.sortBy(_._1).foreach { case (kind, (rows, bytes, ms)) =>
          println(s"fl4 complement $kind: $rows physical rows, $bytes physical bytes, $ms ms")
        }
        assert(meter.rows > 0 && meter.bytes > 0)
        val old = source.cut(0)
        val head = source.cut(1)
        val one = Bounds(1, BlockBytes)
        val first = run(reader.page(at, head, None, one))
        assertEquals(first.records.head, source.extents.head: Record)
        assert(first.next.nonEmpty)
        refusal(Refusal.InvalidCursor)(run(reader.page(at, old, first.next, one)))
        val contractCursor = Cursor(Kind.FileExtent, at.snapshot, CursorPosition.Keyset(key(source.extents.head)))
        refusal(Refusal.InvalidCursor)(run(reader.page(at, head, Some(contractCursor), one)))
        assertEquals(run(reader.fileWindow(at, old, 0L, base.size)), base)
        assertEquals(run(reader.fileWindow(at, head, base.size - 2L, 7)), raw.slice(base.size - 2, base.size + 5))
        assertEquals(run(reader.fileWindow(at, head, bucket - 3L, 7)), raw.slice(bucket - 3, bucket + 4))
        assertEquals(run(reader.fileWindow(at, empty.cut(0), 0L, 0)), Vector.empty[Byte])
        val (digest, projected, tail) = run(reopened.read { v =>
          val oldRow = Reads.revision(v, old.revision.session, old.revision.revision)
          val newRow = Reads.revision(v, head.revision.session, head.revision.revision)
          val placement = new ClickHouseFilePlacement(root, disk)
          val resumed = ClickHouseFilePlacement.resume(v, placement, oldRow).update(second.toArray)
          val held = Content.Held(owner, newRow)
          val messages = Content.values(v, held, Content.sizes(v, held, 0, 1)).map(Content.message)
          val seg = SegRow.value(v.get(SegRow.kind.name, SegRow.kind.key(newRow.source, newRow.epoch, newRow.segments - 1)).get)
          val keyStage = seg.stages(ChronicleTables.SegmentTables.indexOf(ChronicleTables.Records))
          val keys = v.staged(ChronicleTables.Records, owner, newRow.source.toString, keyStage, 0L, 1)
          val fragStage = seg.stages(ChronicleTables.SegmentTables.indexOf(ChronicleTables.Fragments))
          val fragments = v.staged(ChronicleTables.Fragments, owner, newRow.source.toString, fragStage, 0L, 1)
          (Digest(resumed.digest.toVector), messages.map(_.id), (keys.map(_.ordinal), fragments.map(_.ordinal)))
        })
        assertEquals(digest, hash(raw))
        assertEquals(projected, Vector("next"))
        assertEquals(tail, (Vector(slices.size.toLong), Vector(0L)))
        refusal(Refusal.TargetChanged)(run(plan.verify(at.copy(head = at.head.copy(token = utf8("wrong commit"))), reader, inventory)))
        observed.revoked = true
        refusal(Refusal.RootAuthority)(run(reader.fileWindow(at, empty.cut(0), 0L, 0)))
      }
    }
  }}

  test("independent inverse refuses extra keys, false bytes and incomplete directory coverage") { timed("inverse refusal") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      val engine = fixture.engine()
      val db = native(fixture)
      val reservation = reserve(db, engine, root)
      val (source, plan) = Using.resource(directory.openExclusive(root)) { disk =>
        val d = data(disk, Vector(Vector(base)), put(disk, UUID.randomUUID(), Vector(base), _ => Shard(0)), hasMessage = false)
        val p = planned(fixture, new Observed(disk), new Inventory(directory.path, disk), d)
        install(engine, p, d)
        (d, p)
      }
      Using.resource(directory.openExclusive(root)) { disk =>
        val observed = new Observed(disk)
        val inventory = new Inventory(directory.path, disk)
        val reader = new ClickHouseTransferFileExtentsRead(fixture.engine(), db, observed)
        val extent = source.extents.head
        val objectFile = objectPath(directory.path, extent.objectId)
        def check(inv: DirectoryInventory = inventory): Unit = run(plan.verify(witness(db, reservation), reader, inv))
        check()
        run(engine.write(_.put(ClickHouseTransferRows.state(reservation, serving = true))))
        refusal(Refusal.WrongReservation)(check())
        run(engine.write(_.put(ClickHouseTransferRows.state(reservation, serving = false))))
        val revision = plan.revisions(source.rows.head.id).row
        val r = RevRow.value(revision)
        val segment = run(engine.read(v => SegRow.value(v.get(SegRow.kind.name, SegRow.kind.key(r.source, r.epoch, 0)).get)))
        run(engine.write { v =>
          v.put(RevRow.row(r.copy(files = r.files :+ StoredFile("surplus.jsonl", hash(base).hex, base.size.toLong))))
          v.put(SegRow.row(segment.copy(raw = segment.raw :+ RawRange(1, 0L, base.size.toLong))))
        })
        refusal(Refusal.ManifestMismatch)(check())
        run(engine.write { v => v.put(revision); v.put(SegRow.row(segment)) })
        val extra = put(disk, UUID.randomUUID(), Vector(next), _ => Shard(0)).head.objectId
        assertEquals(intercept[UnownedObjects](check()), UnownedObjects(1, extra))
        Files.delete(objectPath(directory.path, extra))
        val absent = directory.base.resolve("held-elsewhere")
        Files.move(objectFile, absent)
        refusal(Refusal.MissingLink)(check())
        Files.move(absent, objectFile)
        def faulty(f: CandidatePage => CandidatePage): DirectoryInventory = new DirectoryInventory {
          def shards(): Vector[Shard] = inventory.shards()
          def page(s: Shard, a: Option[DiskCursor], n: Int): CandidatePage = f(inventory.page(s, a, n))
        }
        refusal(Refusal.MissingLink)(check(faulty(p => p.copy(entries = Vector.empty))))
        refusal(Refusal.Duplicate)(check(faulty(p => p.copy(entries = p.entries ++ p.entries))))

        val other = UUID.randomUUID()
        val dangling = ClickHouseFileRows.objectRow(root, ClickHouseFileRows.Entry(ObjectId(other.getMostSignificantBits, other.getLeastSignificantBits),
          ClickHouseFileRows.Disposition.Erased, None, None))
        val stray = Vector(dangling, dangling.copy(key = "not-a-native-object-key"),
          ClickHouseFileRows.owned(other, extent.objectId),
          span(other, other, 0, SliceProof(extent.objectId, 0L, base.size, Sha256(hash(base).hex))),
          span(source.source.session, source.source.session, 0, SliceProof(extent.objectId, base.size, 1L, Sha256(hash(base).hex))))
        stray.foreach { row =>
          run(engine.write(_.put(row)))
          refusal(Refusal.ManifestMismatch)(check())
          run(engine.write(_.delete(row.kind, row.key)))
        }
        val id = source.source.session
        val proof = span(id, id, 0, SliceProof(extent.objectId, 0L, base.size, Sha256(hash(base).hex)))
        val altered = base.updated(7, 'X'.toByte)
        Files.write(objectFile, altered.toArray)
        run(engine.write(_.put(span(id, id, 0, SliceProof(extent.objectId, 0L, altered.size, Sha256(hash(altered).hex))))))
        refusal(Refusal.InvalidBytes)(check())
        Files.write(objectFile, base.toArray)
        run(engine.write(_.put(proof)))
        check()
      }
    }
  }}

  test("one extra proof row refuses in planning before any native or disk change") { timed("one over") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      started(fixture)
      val db = native(fixture)
      val original = db.current()
      Using.resource(directory.openExclusive(root)) { disk =>
        val bucket = RawFiles.BucketBytes.toInt
        val large = utf8("{\"id\":\"base\",\"text\":\"" + ("x" * bucket) + "\"}\n")
        val parts = Vector.fill(MaxProofRows - 1)(utf8("{}\n")) :+ large
        val raw = parts.flatten
        val made = put(disk, UUID.randomUUID(), parts, Shard.apply)
        val d = data(disk, Vector(parts), made, hasMessage = false)
        val observed = new Observed(disk)
        val inv = new Inventory(directory.path, disk)
        val before = System.nanoTime()
        refusal(Refusal.Limit)(planned(fixture, observed, inv, d))
        println(s"fl4 one over: ${made.size} extents, ${inv.pages} pages, ${observed.reads} disk bytes, " +
          s"0 physical rows/bytes and 0 versions, ${(System.nanoTime() - before) / 1000000} ms")
        assertEquals(db.current(), original)
        assertEquals(inv.pages, 0)
        assertEquals(observed.reads, 0L)
        assertEquals(made.map(e => disk.read(e.objectId, 0L, e.length.toInt).toVector).flatten, raw)
      }
      ClickHouseFilesystemAdapter.withDirectory { bytesDirectory =>
        val bound = bytesDirectory.reserve()
        bytesDirectory.adopt(bound)
        Using.resource(bytesDirectory.openExclusive(bound)) { disk =>
          val start = "{\"id\":\"next\",\"text\":\""
          val end = "\"}\n"
          // As at the fit, seven objects and eight proofs; one 10-byte short part instead of 3 widens only its length field.
          val small = utf8("{\"x\":123}\n") +: Vector.fill(4)(utf8("{}\n"))
          val large = utf8(start + ("x" * (ClickHouseTransferFileExtentsRead.MaxFileBytes.toInt - base.size -
            small.flatten.size - utf8(start + end).size)) + end)
          val extentParts = small :+ large
          val d = data(disk, Vector(Vector(base), extentParts), put(disk, UUID.randomUUID(), base +: extentParts, Shard.apply), hasMessage = false)
          val read = new Observed(disk)
          val listing = new Inventory(bytesDirectory.path, disk)
          val before = System.nanoTime()
          refusal(Refusal.Limit)(planned(fixture, read, listing, d))
          println(s"fl4 complement byte over: ${listing.pages} pages, ${read.reads} disk bytes, 0 physical rows/bytes and 0 versions, " +
            s"${(System.nanoTime() - before) / 1000000} ms")
          assertEquals(db.current(), original)
        }
      }
    }
  }}

  // ---- the Files-only entrance of the importer (unit c14b): the sealed stream joins the native planner ----
  import chronicle.storage.transfer.ExportView
  import ClickHouseTransferArchiveFilesPlan.Planned

  /** As `data`, but the session, the epoch of the file origin, every revision binding and the root's archive are
    * different UUIDs. */
  private def distinct(disk: DiskImmutableBytes, session: UUID, batches: Vector[Vector[Bytes]], made: Vector[Record.FileExtent],
      hasMessage: Boolean): Data = {
    val file = made.headOption.fold(FileId(ArchiveOrigin.Epoch(UUID.randomUUID()), 0))(_.file)
    val request = Fixtures.snapshot().copy(source = identity(), messages = Nil, files = Nil)
    val src = new Record.Source(session, owner, Uploads.sourceKey(request.source), batches.size, None, false)
    val message = Message("next", None, "user", "a native message", None, batches.map(_.size).sum - 1)
    val encoded = ChronicleWire.encode(Message.codecJson, message)
    var raw = Vector.empty[Byte]
    var parsed = 0
    val keyed = Vector.newBuilder[Record]
    val revisionFiles = Vector.newBuilder[Record]
    val rows = batches.zipWithIndex.map { (parts, i) =>
      raw ++= parts.flatten
      parts.foreach { bytes =>
        val json = io.circe.parser.parse(new String(bytes.toArray, java.nio.charset.StandardCharsets.UTF_8)).toOption.get
        json.hcursor.get[String]("id").toOption.foreach(value => keyed += Record.RecordKey(file.origin, parsed, hash(utf8(value))))
        parsed += 1
      }
      val carried = hasMessage && i == batches.size - 1
      val held = if (carried) List(message) else Nil
      val chain = MessageChain.extend(MessageChain.initial, held)
      val prefix = Prefix(held.size, parsed, raw.size.toLong,
        if (carried) utf8(encoded.noSpaces).size.toLong else 0L, if (carried) 1L else 0L,
        ResumableSha256().update(raw.toArray).state.toVector, Digest(chain.toVector), None)
      val rev = RevisionId(session, i + 1)
      revisionFiles += Record.RevisionFile(rev, 0, file, path, ref(raw))
      val ask = again(request, i).copy(digest = hash(raw).hex, messages = held)
      new Record.Revision(rev, UUID.randomUUID(), file.origin, Some(ask.digest),
        Value.SemanticJson(ChronicleWire.parse(EpochWriter.envelope(ask))), Some(prefix), held.size, 1)
    }
    val origin = Record.Origin(file.origin, session, Some(path), rows.last.messages, parsed)
    val messages = Vector.empty[Record] ++ Option.when(hasMessage)(Record.Message(file.origin, 0, message.id, Value.SemanticJson(encoded)))
    Data(src, rows, made, file, Vector(src, origin, Record.File(file, ref(raw))) ++ rows ++ revisionFiles.result() ++ keyed.result() ++ messages)
  }

  private def sealRecords(header: Header, rows: Vector[Record]): SealedManifest = seal(header, Kind.values.toVector.map { kind =>
    val acc = new KindAccumulator(kind)
    rows.filter(_.kind == kind).sortBy(key)(using keyOrder).foreach(acc.add)
    acc.finish()
  })
  private def inOrder(rows: Vector[Record]): Map[Kind, Vector[Record]] =
    rows.groupBy(_.kind).view.mapValues(_.sortBy(key)(using keyOrder)).toMap

  /** An in-memory frozen source: pages of a given size per kind, exactly as it is told. */
  private final class FrozenStream(val witness: ExportWitness, byKind: Map[Kind, Vector[Record]], size: Int) extends ExportView {
    var pages = 0
    def validateClosure: IO[Unit] = IO.unit
    def requireUnchanged: IO[Unit] = IO.unit
    def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(new UnsupportedOperationException("a Files archive has no wire bytes"))
    def page(kind: Kind, after: Option[Cursor]): IO[Page] = IO {
      pages += 1
      val rows = byKind.getOrElse(kind, Vector.empty)
      val from = after.fold(0) { c =>
        val last = c.position.asInstanceOf[CursorPosition.Keyset].last
        rows.indexWhere(r => keyOrder.gt(key(r), last)) match { case -1 => rows.size; case i => i }
      }
      val taken = rows.slice(from, from + size)
      Page(taken, Option.when(from + size < rows.size)(Cursor(kind, witness.snapshot, CursorPosition.Keyset(key(taken.last)))))
    }
  }

  /** The sealed pair of one archive whose bytes lie in `root`: header, manifest from exactly these records, reservation. */
  private final class SealedFiles(val root: RootBinding, db: RuntimeInventory, val datasets: Vector[Data], headerArchive: Option[UUID] = None) {
    val records: Vector[Record] = datasets.flatMap(d => d.records ++ d.extents)
    val freeze = FreezeId(UUID.randomUUID())
    private val proof = hash(Vector.empty)
    val header = Header(PostgresLifecycle.searchFillSchema._2, headerArchive.getOrElse(root.archive), freeze.value, Instant.EPOCH,
      Placement.Files(root), proof, proof, proof, proof)
    val frozen = Frozen(FreezeRequest(freeze, TargetId(db.identity(), db.database, Backend.ClickHouse), Placement.Files(root)), header)
    val manifest = sealRecords(header, records)
    val reservation = Reservation(frozen, manifest.root)
    def stream(size: Int, rows: Vector[Record] = records, witness: ExportWitness = ExportWitness.Source(frozen)): FrozenStream =
      new FrozenStream(witness, inOrder(rows), size)
  }
  /** What a refusal must leave as it was: the committed head, and whether the control table or any stage table holds a physical row. */
  private def physical(db: RuntimeInventory) =
    (db.current(), ("control" +: ChronicleTables.SegmentTables.map(_.name)).map(name => name -> db.occupied(name)))
  private def reserveSealed(engine: ClickHouseEngine, files: SealedFiles): Unit = {
    run(engine.createTables(ChronicleTables.SegmentTables))
    run(engine.write { v =>
      assertEquals(v.head, 0L)
      v.put(ClickHouseTransferRows.state(files.reservation, serving = false))
    })
  }
  private def planFiles(f: ClickHouseFixture, files: SealedFiles, view: ExportView, reader: Observed, inventory: DirectoryInventory): Planned =
    run(ClickHouseTransferArchiveFilesPlan.plan(files.reservation, files.manifest, view, Bounds(2, BlockBytes), f.limits, reader, inventory))
  private def refusedAt(code: Refusal, kind: Kind)(body: => Any): Unit = {
    val caught = intercept[TransferFailure](body)
    assertEquals((caught.code, caught.kind), (code, Some(kind)))
  }
  private def withExtent(e: Record.FileExtent)(offset: Long = e.offset, id: ObjectId = e.objectId, sha: Digest = e.sha256): Record.FileExtent =
    new Record.FileExtent(e.file, offset, id, e.objectOffset, e.length, sha, e.root)

  test("c14b a FileExtent keeps every field through the scratch frame") {
    val extent = new Record.FileExtent(FileId(ArchiveOrigin.Epoch(UUID.randomUUID()), 3), 7L, ObjectId(0x7000000000000001L, 9L), 5L, 11L,
      hash(base), RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 11L, 13L))
    val frame = ClickHouseTransferArchiveImportFrames.stage(extent)
    assertEquals(frame.identities, Vector.empty[ClickHouseTransferKindSeam.NativeIdentity])
    assertEquals(ClickHouseTransferArchiveImportFrames.restore(Kind.FileExtent, frame.document), extent: Record)
  }

  test("c14b a sealed multipart archive is planned from its frozen stream, inverted, and replanned in a fresh scope") { timed("c14b sealed multipart") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      val bucket = RawFiles.BucketBytes.toInt
      val start = "{\"id\":\"next\",\"text\":\""
      val end = "😀\"}\n"
      val small = Vector.fill(5)(utf8("{}\n"))
      val large = utf8(start + ("x" * (2 * bucket - base.size - small.flatten.size - utf8(start + end).size)) + end)
      val slices = small :+ large
      val second = slices.flatten
      val raw = base ++ second
      val meter = new Meter(fixture.db.wire())
      val writer = fixture.over(_ => meter)
      val db = native(fixture)
      val (files, source, empty, plan) = Using.resource(directory.openExclusive(root)) { disk =>
        val made = put(disk, UUID.randomUUID(), base +: slices, Shard.apply)
        Files.createDirectory(directory.path.resolve(FileLayout.Objects).resolve(Shard(made.size).hex),
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        val source = distinct(disk, UUID.randomUUID(), Vector(Vector(base), slices), made, hasMessage = true)
        val empty = distinct(disk, UUID.randomUUID(), Vector(Vector.empty), Vector.empty, hasMessage = false)
        val files = new SealedFiles(root, db, Vector(source, empty))
        reserveSealed(writer, files)
        val observed = new Observed(disk)
        val inventory = new Inventory(directory.path, disk)
        val stream = files.stream(2)
        val before = System.nanoTime()
        val plan = planFiles(fixture, files, stream, observed, inventory)
        val planning = (System.nanoTime() - before) / 1000000
        val (versions, bytes, largest) = install(writer, plan.prepared, source, empty)
        val priced = plan.revisions.values.map(_.versions).sum
        assertEquals(versions.toLong, 2L + plan.revisions.size + priced)
        assertEquals(plan.root.bytes, Measure.of(plan.prepared.rootProduct))
        assert(bytes <= Measure.HeaderBytes + plan.root.bytes + plan.revisions.values.map(c => Measure.HeaderBytes + c.bytes).sum)
        println(s"c14b fit plan: ${made.size} extents, ${stream.pages} stream pages, ${inventory.pages} inventory pages, ${observed.reads} requested disk bytes, " +
          s"$versions product versions ($priced priced), $bytes charged bytes, $largest largest row bytes, root row ${plan.root.bytes} bytes, $planning ms; zero native reads in planning")
        (files, source, empty, plan)
      }
      assertEquals(meter.rawInserts, 0)
      val reopened = fixture.over(_ => meter)
      Using.resource(directory.openExclusive(root)) { disk =>
        val observed = new Observed(disk)
        val inventory = new Inventory(directory.path, disk)
        // A fresh scope: the frozen stream and a newly opened root alone; nothing of the first scope is reused.
        val again = planFiles(fixture, files, files.stream(2), observed, inventory)
        assertEquals(again.revisions, plan.revisions)
        assertEquals(again.prepared.rootProduct, plan.prepared.rootProduct)
        assertEquals(again.prepared.revisions.map((id, cut) => id -> (cut.row, cut.plan.inserts)),
          plan.prepared.revisions.map((id, cut) => id -> (cut.row, cut.plan.inserts)))
        val pagesBefore = inventory.pages
        val reader = new ClickHouseTransferFileExtentsRead(reopened, db, observed)
        val at = witness(db, files.reservation)
        meter.reset()
        val before = System.nanoTime()
        run(again.verify(at, reader, inventory))
        println(s"c14b fit inverse: ${inventory.pages - pagesBefore} inventory pages, ${meter.queries} extent scans, ${meter.rows} physical rows, " +
          s"${meter.bytes} physical bytes, ${meter.reply} peak reply bytes, ${(System.nanoTime() - before) / 1000000} ms")
        assert(meter.rows > 0 && meter.bytes > 0)
        val old = source.cut(0)
        val head = source.cut(1)
        assertEquals(run(reader.fileWindow(at, old, 0L, base.size)), base)
        assertEquals(run(reader.fileWindow(at, head, base.size - 2L, 7)), raw.slice(base.size - 2, base.size + 5))
        assertEquals(run(reader.fileWindow(at, head, bucket - 3L, 7)), raw.slice(bucket - 3, bucket + 4))
        assertEquals(run(reader.fileWindow(at, empty.cut(0), 0L, 0)), Vector.empty[Byte])
        refusal(Refusal.TargetChanged)(run(again.verify(at.copy(head = at.head.copy(token = utf8("wrong commit"))), reader, inventory)))
        // An unexplained final object in a shard the manifest does not represent: the inverse names it and leaves it alone.
        val extra = put(disk, UUID.randomUUID(), Vector(next), _ => Shard(source.extents.size)).head.objectId
        val extraFile = objectPath(directory.path, extra)
        refusedAt(Refusal.UnnamedErasePending, Kind.FileExtent)(run(again.verify(at, reader, inventory)))
        assertEquals(Files.readAllBytes(extraFile).toVector, next)
        Files.delete(extraFile)
        run(again.verify(at, reader, inventory))
      }
    }
  }}

  test("c14b a stream that is not the sealed one, a wrong root or an unexplained directory is refused before anything is written") { timed("c14b substitution and root") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      started(fixture)
      val db = native(fixture)
      val original = physical(db)
      Using.resource(directory.openExclusive(root)) { disk =>
        val made = put(disk, UUID.randomUUID(), Vector(base, next), Shard.apply)
        val d = distinct(disk, UUID.randomUUID(), Vector(Vector(base), Vector(next)), made, hasMessage = false)
        val files = new SealedFiles(root, db, Vector(d))
        val observed = new Observed(disk)
        val inventory = new Inventory(directory.path, disk)
        def attempt(view: ExportView, of: SealedFiles = files): Planned = planFiles(fixture, of, view, observed, inventory)
        assertEquals(attempt(files.stream(2)).prepared.revisions.keySet, d.rows.map(_.id).toSet)
        val reads = observed.reads
        val listed = inventory.pages
        def untouched(): Unit = {
          assertEquals(observed.reads, reads)
          assertEquals(inventory.pages, listed)
          assertEquals(physical(db), original)
        }
        // The seal stays the original; the stream differs in one extent of the same count and length.
        val last = d.extents.last
        val variants = Vector[(String, Record.FileExtent => Record.FileExtent)](
          ("substituted object", e => withExtent(e)(id = ObjectId(e.objectId.high ^ 1L, e.objectId.low))),
          ("other digest", e => withExtent(e)(sha = hash(base))),
          ("moved offset", e => withExtent(e)(offset = e.offset + 1L)))
        variants.foreach { (name, change) =>
          val altered = files.records.map { case e: Record.FileExtent if e == last => change(e); case r => r }
          refusedAt(Refusal.ManifestMismatch, Kind.FileExtent)(attempt(files.stream(2, altered)))
          untouched()
        }
        val ordered = inOrder(files.records)
        refusedAt(Refusal.Duplicate, Kind.FileExtent)(attempt(new FrozenStream(ExportWitness.Source(files.frozen),
          ordered.updated(Kind.FileExtent, ordered(Kind.FileExtent).reverse), 2)))
        untouched()
        val foreign = files.stream(2, witness = ExportWitness.Target(files.reservation, NativeHead(files.reservation.target, 1L, Vector.empty)))
        refusedAt(Refusal.SourceChanged, Kind.FileExtent)(attempt(foreign))
        assertEquals(foreign.pages, 0)
        // A FileBlock beside Files placement is a mixed input, refused from the seal before a page is read.
        val mixed = new SealedFiles(root, db, Vector(d.copy(records = d.records :+ Record.FileBlock(d.file, 0L, base))))
        val mixedView = mixed.stream(2)
        refusedAt(Refusal.Placement, Kind.FileBlock)(attempt(mixedView, mixed))
        assertEquals(mixedView.pages, 0)
        untouched()
        // An unexplained final object, in a shard the extents use and in one they do not: planning names the surplus
        // and leaves the file alone.
        Vector(Shard(0), Shard(5)).foreach { shard =>
          val extra = put(disk, UUID.randomUUID(), Vector(next), _ => shard).head.objectId
          val extraFile = objectPath(directory.path, extra)
          refusedAt(Refusal.UnnamedErasePending, Kind.FileExtent)(attempt(files.stream(2)))
          assertEquals(Files.readAllBytes(extraFile).toVector, next)
          Files.delete(extraFile)
        }
        // A missing owned name is not clean coverage either.
        val owned = objectPath(directory.path, made.head.objectId)
        val away = directory.base.resolve("held-elsewhere")
        Files.move(owned, away)
        refusedAt(Refusal.MissingLink, Kind.FileExtent)(attempt(files.stream(2)))
        Files.move(away, owned)
        attempt(files.stream(2))
        assertEquals(physical(db), original)
      }
      // An archive without a record is still bound to its whole selected root.
      ClickHouseFilesystemAdapter.withDirectory { emptyDirectory =>
        val bound = emptyDirectory.reserve()
        emptyDirectory.adopt(bound)
        Using.resource(emptyDirectory.openExclusive(bound)) { disk =>
          val observed = new Observed(disk)
          val inventory = new Inventory(emptyDirectory.path, disk)
          val none = new SealedFiles(bound, db, Vector.empty)
          val planned = planFiles(fixture, none, none.stream(2), observed, inventory)
          assertEquals(planned.prepared.revisions, Map.empty[RevisionId, ClickHouseTransferArchiveImportPlan.Cut])
          assertEquals(planned.prepared.rootProduct, ClickHouseFileRows.rootRow(ClickHouseFileRows.Root(bound, ready = true)))
          assertEquals(planned.root.bytes, Measure.of(planned.prepared.rootProduct))
          val listed = inventory.pages
          Vector(
            new SealedFiles(bound.copy(nonce = UUID.randomUUID()), db, Vector.empty),
            new SealedFiles(bound.copy(archive = UUID.randomUUID()), db, Vector.empty),
            new SealedFiles(bound, db, Vector.empty, Some(UUID.randomUUID()))).foreach { wrong =>
            refusedAt(Refusal.RootAuthority, Kind.FileExtent)(planFiles(fixture, wrong, wrong.stream(2), observed, inventory))
          }
          assertEquals(inventory.pages, listed)
          assertEquals(physical(db), original)
        }
      }
    }
  }}

  test("c14b the stream beyond the envelope is refused whole with the target and the directory unchanged") { timed("c14b beyond the envelope") {
    ClickHouseFilesystemAdapter.withDisk { (fixture, directory) =>
      val root = directory.reserve()
      directory.adopt(root)
      started(fixture)
      val db = native(fixture)
      val original = physical(db)
      Using.resource(directory.openExclusive(root)) { disk =>
        val bucket = RawFiles.BucketBytes.toInt
        // Eight objects whose proofs are one more than the planner's eight.
        val large = utf8("{\"id\":\"base\",\"text\":\"" + ("x" * bucket) + "\"}\n")
        val parts = Vector.fill(MaxProofRows - 1)(utf8("{}\n")) :+ large
        val made = put(disk, UUID.randomUUID(), parts, Shard.apply)
        val d = distinct(disk, UUID.randomUUID(), Vector(parts), made, hasMessage = false)
        val files = new SealedFiles(root, db, Vector(d))
        val observed = new Observed(disk)
        val inventory = new Inventory(directory.path, disk)
        val stream = files.stream(2)
        val before = System.nanoTime()
        refusedAt(Refusal.Limit, Kind.FileExtent)(planFiles(fixture, files, stream, observed, inventory))
        println(s"c14b proof over: ${made.size} extents, ${stream.pages} stream pages, ${inventory.pages} inventory pages, ${observed.reads} disk bytes, " +
          s"0 physical rows/bytes and 0 versions, ${(System.nanoTime() - before) / 1000000} ms")
        assertEquals(physical(db), original)
        assertEquals((inventory.pages, observed.reads), (0, 0L))
        assertEquals(made.map(e => disk.read(e.objectId, 0L, e.length.toInt).toVector).flatten, parts.flatten)
      }
      ClickHouseFilesystemAdapter.withDirectory { overDirectory =>
        val bound = overDirectory.reserve()
        overDirectory.adopt(bound)
        Using.resource(overDirectory.openExclusive(bound)) { disk =>
          // A sealed count of extents above the envelope is refused from the seal before a page is read.
          val many = Vector.tabulate(MaxProofRows + 1)(i => utf8(s"{\"id\":\"p$i\"}\n"))
          val d = distinct(disk, UUID.randomUUID(), Vector(many), put(disk, UUID.randomUUID(), many, Shard.apply), hasMessage = false)
          val files = new SealedFiles(bound, db, Vector(d))
          val observed = new Observed(disk)
          val inventory = new Inventory(overDirectory.path, disk)
          val stream = files.stream(2)
          refusedAt(Refusal.Limit, Kind.FileExtent)(planFiles(fixture, files, stream, observed, inventory))
          assertEquals((stream.pages, inventory.pages, observed.reads), (0, 0, 0L))
        }
      }
      ClickHouseFilesystemAdapter.withDirectory { bytesDirectory =>
        val bound = bytesDirectory.reserve()
        bytesDirectory.adopt(bound)
        Using.resource(bytesDirectory.openExclusive(bound)) { disk =>
          val start = "{\"id\":\"next\",\"text\":\""
          val end = "\"}\n"
          // As at the fit, seven objects and eight proofs; one 10-byte short part instead of 3 widens only its length field.
          val small = utf8("{\"x\":123}\n") +: Vector.fill(4)(utf8("{}\n"))
          val large = utf8(start + ("x" * (ClickHouseTransferFileExtentsRead.MaxFileBytes.toInt - base.size -
            small.flatten.size - utf8(start + end).size)) + end)
          val extentParts = small :+ large
          val d = distinct(disk, UUID.randomUUID(), Vector(Vector(base), extentParts),
            put(disk, UUID.randomUUID(), base +: extentParts, Shard.apply), hasMessage = false)
          val files = new SealedFiles(bound, db, Vector(d))
          val observed = new Observed(disk)
          val inventory = new Inventory(bytesDirectory.path, disk)
          val before = System.nanoTime()
          refusedAt(Refusal.Limit, Kind.FileExtent)(planFiles(fixture, files, files.stream(2), observed, inventory))
          println(s"c14b complement byte over: ${inventory.pages} pages, ${observed.reads} disk bytes, 0 physical rows/bytes and 0 versions, " +
            s"${(System.nanoTime() - before) / 1000000} ms")
          assertEquals(physical(db), original)
        }
      }
    }
  }}
}
