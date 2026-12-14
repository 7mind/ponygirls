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
}
