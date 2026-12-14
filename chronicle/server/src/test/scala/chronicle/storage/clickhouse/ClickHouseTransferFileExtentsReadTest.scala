package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures, PostgresLifecycle, UploadFixtures, UploadPolicy, Wire as ChronicleWire}
import chronicle.api.{IngestReceipt, IngestRequest, RawFile, SourceIdentity}
import chronicle.storage.files.{DiskImmutableBytes, ObjectId, RootBinding, Sha256}
import chronicle.storage.transfer.{Backend, ExportWitness, FreezeId, FreezeRequest, Frozen, NativeHead, Refusal, Reservation, TargetId, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{Engines, RuntimeInventory, Wire, WireAnswer, WireRequest}
import scala.util.Using

final class ClickHouseTransferFileExtentsReadTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ClickHouseFilesystemAdapter.{diskSelection, open, withDirectory, withDisk}
  import ClickHouseTransferFileExtentsRead.*
  import ChronicleKinds.FileObject
  import ClickHouseFileRows.{Disposition, SliceProof, entry, objectRow, span}

  override val munitTimeout = ClickHouseAdapter.LegBound
  private val owner = "a"
  private val one = Bounds(1, BlockBytes)

  private def input(id: SourceIdentity, raw: String): IngestRequest = {
    val file = RawFile("raw.jsonl", ChronicleWire.hash(raw), raw)
    Fixtures.snapshot().copy(source = id, digest = file.sha256, files = List(file), messages = Nil)
  }
  private def append(base: IngestRequest, revision: Int, add: String): IngestRequest = {
    val before = base.files.head
    val raw = before.content + add
    val sha = ChronicleWire.hash(raw)
    again(base, revision).copy(digest = sha, files = List(before.copy(sha256 = sha, content = raw)))
  }
  private def cut(storage: ClickHouseStorage, receipt: IngestReceipt): Cut = {
    val r = revisionOf(storage, receipt.sessionId, receipt.revision)
    Cut(owner, RevisionId(r.source, r.revision), r.binding, FileId(ArchiveOrigin.Epoch(r.epoch), 0))
  }
  private def entries(storage: ClickHouseStorage, binding: RootBinding): Vector[ClickHouseFileRows.Entry] =
    storage.reading(_.range(FileObject.page()(None, 16))).map(entry(binding, _))

  private def witness(db: RuntimeInventory, binding: RootBinding): ExportWitness.Target = {
    val id = TargetId(db.identity(), db.database, Backend.ClickHouse)
    val freeze = FreezeId(UUID.randomUUID())
    val placement = Placement.Files(binding)
    val proof = Digest.hash(utf8("offline file extent test"))
    val pending = Frozen(FreezeRequest(freeze, id, placement), Header(PostgresLifecycle.searchFillSchema._2, binding.archive,
      freeze.value, Instant.EPOCH, placement, proof, proof, proof, proof))
    val head = db.current().get
    ExportWitness.Target(Reservation(pending, proof), NativeHead(id, head.sequence, utf8(head.id)))
  }
  private def refused(code: Refusal)(work: => Any): Unit = {
    val error = intercept[TransferFailure](work)
    assertEquals(error.code, code)
    assertEquals(error.kind, Some(Kind.FileExtent))
  }
  private final class Observed(disk: DiskImmutableBytes) extends BoundReader {
    private val base = borrowing(disk)
    val binding: RootBinding = base.binding
    var reads = Vector.empty[(ObjectId, Long, Int)]
    var result: (ObjectId, Long, Int, () => Array[Byte]) => Array[Byte] = (_, _, _, actual) => actual()
    def requireUnchanged(): Unit = base.requireUnchanged()
    def read(id: ObjectId, offset: Long, length: Int): Array[Byte] = {
      reads :+= ((id, offset, length))
      result(id, offset, length, () => base.read(id, offset, length))
    }
  }
  private final class Meter(underlying: Wire) extends Wire {
    var queries = 0L
    var rows = 0L
    var bytes = 0L
    def send(request: WireRequest): WireAnswer = {
      val answer = underlying.send(request)
      if (ClickHouseFixture.text(request).contains("extent_rows AS")) {
        val summary = answer.summary.flatMap(io.circe.parser.parse(_).toOption).map(_.hcursor)
        def measure(field: String): Long = summary.flatMap(c => c.get[Long](field).toOption.orElse(c.get[String](field).toOption.flatMap(_.toLongOption))).getOrElse(0L)
        queries += 1
        rows += measure("read_rows")
        bytes += measure("read_bytes")
      }
      answer
    }
  }

  test("reopened named objects prove ordered extents, a cross-proof window and the earlier cut; one byte over refuses") { withDisk { (fixture, directory) =>
    val db = new RuntimeInventory(fixture.db.direct, fixture.db.name, Engines.Units)
    val base = "\"base 😀\"\n"
    val start = utf8(base).size
    val size = MaxFileBytes.toInt
    val bucket = RawFiles.BucketBytes
    val marker = "0123456789ABCDEF"
    val leading = bucket.toInt - start - 1 - 7
    val delta = "\"" + ("x" * leading) + marker + ("y" * (size - start - 3 - leading - marker.length)) + "\"\n"
    val files = base + delta
    val (binding, stale, empty, original, grown, over, objects) = Using.resource(diskSelection(directory)) { selection =>
      val storage = open(fixture.engine(), fixture.limits, config, selection, UnitSeam.none)
      val root = storage.filePlacement.get.binding
      val request = input(identity(), base)
      val saved = storage.ingest(owner, request)
      val old = witness(db, root)
      val grow = append(request, saved.revision, delta)
      val next = storage.ingest(owner, grow)
      val over = storage.ingest(owner, append(grow, next.revision, "\n"))
      val empty = storage.ingest(owner, input(identity(), ""))
      val objects = entries(storage, root).filter(_.owner.exists(_.source == saved.sessionId)).sortBy(_.owner.get.start)
      (root, old, cut(storage, empty), cut(storage, saved), cut(storage, next), cut(storage, over), objects)
    }
    val meter = new Meter(fixture.db.wire())
    val engine = fixture.over(_ => meter)
    Using.resource(directory.openExclusive(binding)) { disk =>
      val observed = new Observed(disk)
      val reader = new ClickHouseTransferFileExtentsRead(engine, db, observed)
      val at = witness(db, binding)
      def read[A](work: cats.effect.IO[A]): A = work.unsafeRunSync()
      val named = objects.take(2).map(_.id)
      assertEquals(read(reader.census(at, grown)), Census(2, 3, size.toLong))
      assert(observed.reads.isEmpty)
      val before = (meter.queries, meter.rows, meter.bytes, System.nanoTime())
      val first = read(reader.page(at, grown, None, one))
      val second = read(reader.page(at, grown, first.next, one))
      val expected = Vector(
        Record.FileExtent(grown.file, 0L, named(0), 0L, start.toLong, Digest.hash(utf8(base)), binding),
        Record.FileExtent(grown.file, start.toLong, named(1), 0L, (size - start).toLong, Digest.hash(utf8(delta)), binding))
      assertEquals(first.records ++ second.records, expected)
      assert(first.next.nonEmpty && second.next.isEmpty)
      val probes = observed.reads.count((_, _, n) => n == 1)
      println(s"file extent bound: $size file bytes, ${expected.size} extents, 3 proof rows; ${meter.queries - before._1} scans, " +
        s"${meter.rows - before._2} physical rows, ${meter.bytes - before._3} physical bytes, " +
        s"${observed.reads.map(_._3.toLong).sum} requested disk bytes including $probes one-byte end probes, ${(System.nanoTime() - before._4) / 1000000} ms")

      observed.reads = Vector.empty
      val lower = bucket - 5L
      assertEquals(read(reader.fileWindow(at, grown, lower, 11)), utf8(files).slice(lower.toInt, lower.toInt + 11))
      // The proof AFTER the bucket boundary starts inside the second object, not at logical file offset bucket.
      assertEquals(observed.reads.collect { case (id, offset, length) if length > 1 => (id, offset, length.toLong) },
        Vector((named(1), 0L, bucket - start), (named(1), bucket - start, bucket)))
      observed.reads = Vector.empty
      assertEquals(read(reader.fileWindow(at, grown, lower, 1)), utf8(files).slice(lower.toInt, lower.toInt + 1))
      assertEquals(observed.reads.collect { case (id, offset, length) if length > 1 => (id, offset, length.toLong) },
        Vector((named(1), 0L, bucket - start)))
      assertEquals(read(reader.page(at, original, None, one)), Page(expected.take(1), None))
      refused(Refusal.InvalidBytes)(read(reader.fileWindow(at, original, start.toLong, 1)))
      refused(Refusal.InvalidCursor)(read(reader.page(at, original, first.next, one)))
      assertEquals(read(reader.page(at, empty, None, one)), Page(Vector.empty, None))
      assertEquals(read(reader.fileWindow(at, empty, 0L, 0)), Vector.empty[Byte])

      observed.reads = Vector.empty
      refused(Refusal.Limit)(read(reader.page(at, over, None, one)))
      refused(Refusal.TargetChanged)(read(reader.page(stale, empty, None, one)))
      val foreignCommit = at.copy(head = at.head.copy(token = utf8("another commit at that slot")))
      refused(Refusal.TargetChanged)(read(reader.page(foreignCommit, empty, None, one)))
      assert(observed.reads.isEmpty)
      withDirectory { different =>
        val foreign = different.reserve(binding.archive).copy(nonce = binding.nonce)
        different.adopt(foreign)
        Using.resource(different.openExclusive(foreign)) { other =>
          val wrong = new ClickHouseTransferFileExtentsRead(engine, db, borrowing(other))
          refused(Refusal.RootAuthority)(read(wrong.page(at, empty, None, one)))
        }
      }
    }
  }}

  test("private uploads do not name extents; corrupt coverage, substituted bytes and a moving head refuse") { withDisk { (fixture, directory) =>
    Using.resource(diskSelection(directory)) { selection =>
      val storage = open(fixture.engine(), fixture.limits, config, selection, UnitSeam.none)
      val disk = storage.filePlacement.get.bytes.asInstanceOf[DiskImmutableBytes]
      val observed = new Observed(disk)
      val db = new RuntimeInventory(fixture.db.direct, fixture.db.name, Engines.Units)
      val engine = fixture.engine()
      val reader = new ClickHouseTransferFileExtentsRead(engine, db, observed)
      val source = identity()
      val base = UploadFixtures.Content(List("\"public object\""), Nil)
      val delta = UploadFixtures.Content(List("\"private object\""), Nil)
      val saved = storage.ingest(owner, UploadFixtures.request(source, 0, base))
      val retained = cut(storage, saved)
      val uploads = storage.uploadStore(UploadPolicy.production)
      val live = uploads.open(owner, UploadFixtures.declaration(source, saved.revision, base ++ delta, Some(base))).uploadId
      UploadFixtures.send(uploads, owner, live, UploadFixtures.part(0, delta))
      val all = entries(storage, observed.binding)
      val public = all.find(_.disposition == Disposition.Named).get
      assert(all.exists(e => e.disposition == Disposition.UploadNamed && e.upload.exists(_.id == live)))
      val current = witness(db, observed.binding)
      def page(at: ExportWitness.Target): Page = reader.page(at, retained, None, one).unsafeRunSync()
      def window(at: ExportWitness.Target, count: Int): Bytes = reader.fileWindow(at, retained, 0L, count).unsafeRunSync()
      assertEquals(page(current).records, Vector(Record.FileExtent(retained.file, 0L, public.id, 0L,
        utf8(base.raw).size.toLong, Digest.hash(utf8(base.raw)), observed.binding)))

      val o = public.owner.get
      val original = span(o.source, o.epoch, o.file, SliceProof(public.id, o.start, o.length, o.sha))
      val extra = span(o.source, o.epoch, o.file, SliceProof(public.id, o.end, 1L, o.sha))
      observed.reads = Vector.empty
      storage.writing(_.put(original.copy(columns = original.columns.copy(n1 = o.length - 1L))))
      refused(Refusal.InvalidDensity)(page(witness(db, observed.binding)))
      storage.writing { v => v.put(original); v.put(extra) }
      refused(Refusal.InvalidDensity)(page(witness(db, observed.binding)))
      storage.writing { v =>
        v.delete(extra.kind, extra.key)
        v.put(objectRow(observed.binding, public.copy(disposition = Disposition.PurgeClaim, ticket = Some(UUID.randomUUID()))))
      }
      refused(Refusal.InvalidBytes)(page(witness(db, observed.binding)))
      assert(observed.reads.isEmpty)
      storage.writing(_.put(objectRow(observed.binding, public)))

      val at = witness(db, observed.binding)
      observed.result = (_, _, n, actual) => {
        val data = actual()
        if (n > 1) data(0) = (data(0) ^ 1).toByte
        data
      }
      refused(Refusal.InvalidBytes)(page(at))
      refused(Refusal.InvalidBytes)(window(at, 3))
      observed.result = (_, offset, n, actual) => if (offset == o.length && n == 1) Array[Byte](42) else actual()
      refused(Refusal.InvalidBytes)(page(at))
      refused(Refusal.InvalidBytes)(window(at, 3))

      var moved = false
      observed.result = (_, _, n, actual) => {
        val data = actual()
        if (n > 1 && !moved) {
          moved = true
          storage.ingest(owner, input(identity(), ""))
        }
        data
      }
      refused(Refusal.TargetChanged)(page(at))
      assert(moved)

      val good = utf8(base.raw)
      val bad = good.updated(0, (good.head ^ 1).toByte)
      val replacement = Digest.hash(bad)
      storage.writing(_.put(original.copy(body = replacement.hex)))
      observed.result = (id, offset, n, actual) =>
        if (id == public.id && offset == 0L && n == bad.size) bad.toArray else actual()
      val fresh = witness(db, observed.binding)
      refused(Refusal.InvalidBytes)(page(fresh))
      refused(Refusal.InvalidBytes)(window(fresh, bad.size))
      // Even this partial window reads the object's only proof in full.
      refused(Refusal.InvalidBytes)(window(fresh, 3))
      // If the object digest also agrees with the substitution, the retained file digest still refuses it.
      storage.writing(_.put(objectRow(observed.binding, public.copy(owner = Some(o.copy(sha = Sha256(replacement.hex)))))))
      refused(Refusal.InvalidBytes)(window(witness(db, observed.binding), bad.size))
    }
  }}
}
