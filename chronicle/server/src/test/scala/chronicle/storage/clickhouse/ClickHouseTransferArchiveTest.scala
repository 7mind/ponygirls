package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{IngestReceipt, IngestRequest, UploadOpen}
import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Wire as _, *}

final class ClickHouseTransferArchiveTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val owner = "a"

  test("receipt conversion preserves exact replay and committed-upload reopen after content erasure") {
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val request = revision(identity(), 0, List("m" -> "ordinary receipt"))
      val ordinary = storage.ingest(owner, request)
      val raw = UploadFixtures.header(3) ++ UploadFixtures.pi("q", "s", "user", "upload receipt", 1)
      val open = UploadFixtures.declaration(identity(), 0, raw, None)
      val uploads = storage.uploadStore(UploadPolicy.production)
      val id = uploads.open(owner, open).uploadId
      UploadFixtures.send(uploads, owner, id, UploadFixtures.part(0, raw))
      val uploaded = uploads.commit(owner, id)

      val plainHash = Wire.hash(Wire.canonical(Wire.encode(IngestRequest.codecJson, request)))
      val uploadHash = Wire.hash(Wire.canonical(Wire.encode(UploadOpen.codecJson, open)))
      val plainKey = Uploads.sourceKey(request.source)
      val uploadKey = Uploads.sourceKey(open.source)
      def result(receipt: IngestReceipt) = Wire.encode(IngestReceipt.codecJson, receipt)
      val nativeBinding = ClickHouseTransferArchiveProducts.CommittedUpload(id, owner, uploadKey, open.requestId,
        uploaded.sessionId, uploadHash, result(uploaded))
      val pairs = Vector((ordinary, plainKey, plainHash, Vector.empty), (uploaded, uploadKey, uploadHash, Vector(nativeBinding)))
      def verify(on: ClickHouseStorage): Unit = {
        pairs.foreach { (receipt, sourceKey, digest, committed) =>
          val expected = new Record.IngestReceipt(owner, sourceKey, receipt.requestId, digest, Value.SemanticJson(result(receipt)))
          val built = ClickHouseTransferArchiveProducts.receiptRow(expected, receipt.sessionId, result(receipt), committed, BlockBytes)
          val original = on.reading(_.get(ChronicleKinds.Receipt.name, ReceiptRow.key(receipt.sessionId, receipt.requestId))).get
          assertEquals(built, original)
          val actual = on.reading(ClickHouseTransferArchiveProducts.readReceipt(_, owner, sourceKey, receipt.requestId, receipt.sessionId, BlockBytes)).get
          assertEquals(Manifest.encode(actual), Manifest.encode(expected))
        }
        on.reading(ClickHouseTransferArchiveOrder.checkCommitted(_, id, BlockBytes))
        val reopened = on.uploadStore(UploadPolicy.production)
        assertEquals(on.ingest(owner, request), ordinary)
        assertEquals(reopened.open(owner, open).uploadId, id)
        assertEquals(reopened.commit(owner, id), uploaded)
        assertEquals(code(on.ingest(owner, request.copy(redacted = !request.redacted)))._1, "conflict")
        assertEquals(code(reopened.open(owner, open.copy(redacted = !open.redacted)))._1, "conflict")
      }
      verify(storage)
      pairs.foreach { (receipt, _, _, _) => assert(storage.mutations.mutate(owner)(_.purge(receipt.sessionId))) }
      storage.maintenance.deletePurged.unsafeRunSync()
      val reopened = started(fixture)
      pairs.foreach { (receipt, _, _, _) => assertEquals(reopened.reading(_.get(ChronicleKinds.Rev.name, RevRow.key(receipt.sessionId, receipt.revision))), None) }
      verify(reopened)
      val record = new Record.IngestReceipt(owner, uploadKey, open.requestId, uploadHash, Value.SemanticJson(result(uploaded)))
      val failure = intercept[TransferFailure](ClickHouseTransferArchiveProducts.receiptRow(record, uploaded.sessionId, result(uploaded),
        Vector(nativeBinding, nativeBinding.copy(id = java.util.UUID.randomUUID())), BlockBytes))
      assertEquals(failure, TransferFailure(Refusal.Duplicate, Some(Kind.IngestReceipt), Some(Manifest.rangeOf(Manifest.key(record)))))
    }
  }

  test("committed cuts preserve sparse raw-only growth, legacy file identity and exact blocked bytes across reopen") {
    import chronicle.api.{Message, RawFile}
    import chronicle.storage.transfer.{Backend, ExportWitness, FreezeId, FreezeRequest, Frozen, NativeHead, Reservation, TargetId}
    import chronicle.storage.transfer.ImportClosure.BlockObligation
    import ClickHouseTransferArchiveOrder.*
    import java.nio.charset.StandardCharsets.UTF_8
    import java.time.Instant
    import java.util.UUID
    import ponygirls.clickhouse.{Engines, RuntimeInventory}
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val first = revision(identity(), 0, List("m" -> "ordinary first message"))
      val a = storage.ingest(owner, first)
      val prefix = first.files.head.content + "{}\r\n{\"raw\":\""
      val raw = prefix + "x" * (BlockBytes - prefix.getBytes(UTF_8).length - 1) + "🙂\"}\r\n" +
        "{\"id\":\"x\",\"uuid\":\"y\"}\r\n"
      val bFile = RawFile(first.files.head.path, Wire.hash(raw), raw)
      val second = again(first, 1).copy(files = List(bFile), digest = bFile.sha256)
      val b = storage.ingest(owner, second)
      val large = first.messages.head.copy(text = "q" * BlockBytes + "🙂", timestamp = Some("2026-01-02T03:04:05.123456Z"))
      val third = again(second, 2).copy(files = List(bFile, RawFile("empty.jsonl", Wire.hash(""), "")), messages = List(large))
      val c = storage.ingest(owner, third)
      assertEquals(store(storage).raw(owner, a.sessionId, a.revision).files, first.files)
      val native = new RuntimeInventory(fixture.db.direct, fixture.db.name, Engines.Units)
      val current = native.current().get
      val target = TargetId(native.identity(), native.database, Backend.ClickHouse)
      val freeze = FreezeId(UUID.randomUUID())
      val hash = Digest.hash(utf8("archive-readback-case"))
      val header = Header(PostgresTransferFence.Marker, UUID.randomUUID(), freeze.value, Instant.EPOCH, Placement.Store, hash, hash, hash, hash)
      val at: ExportWitness.Target = ExportWitness.Target(Reservation(Frozen(FreezeRequest(freeze, target, Placement.Store), header), hash),
        NativeHead(target, current.sequence, utf8(current.id)))
      def address(receipt: IngestReceipt): RevisionAddress = storage.reading { view =>
        val id = RevisionId(receipt.sessionId, receipt.revision)
        val r = RevRow.value(view.get(ChronicleKinds.Rev.name, RevRow.key(id.session, id.revision)).get)
        val origin = if (receipt == c) ArchiveOrigin.Legacy(id) else ArchiveOrigin.Epoch(r.epoch)
        RevisionAddress(id, owner, r.epoch, origin, r.segments, r.messages, r.records, r.files.map(_.bytes).toVector)
      }
      val (old, next, legacy) = (address(a), address(b), address(c))
      val budget = CensusBounds(16, 200000L, 32L * BlockBytes, storage.limits.admittedStatement)
      val locatorCensus = storage.reading { view =>
        val directory = sources(view, "", None, budget).map(_._2).map(s => s.session -> s).toMap
        val cuts = revisions(view, "", None, budget, 8, directory.get).flatMap(_._2)
        val stages = ClickHouseTransferArchiveOrder.segments(view, "", None, budget)
        val permanent = receipts(view, "", None, budget, directory.get).map(_._2)
        (cuts, stages, permanent)
      }
      val catalogue = prepareFromCensus(at, locatorCensus._1, locatorCensus._2, locatorCensus._3, Set.empty,
        maxLocatorBytes = 32 * 1024, maxSegmentsPerOrigin = 16, maxFilesPerRevision = 8)
      def reader = new ClickHouseTransferArchiveRead(native, catalogue, storage.limits, 4L * BlockBytes, 8L * BlockBytes, 2 * BlockBytes, 16)
      val reopened = started(fixture)
      def page(kind: Manifest.Kind, after: Option[Cursor] = None, bounds: Bounds = Bounds(1, Bounds.Production.bytes)) =
        reopened.reading(reader.page(_, at, kind, after, bounds))
      def all(kind: Manifest.Kind): Vector[Record] = {
        @annotation.tailrec def walk(after: Option[Cursor], acc: Vector[Record]): Vector[Record] = {
          val got = page(kind, after)
          got.next match {
            case None => acc ++ got.records
            case some => walk(some, acc ++ got.records)
          }
        }
        walk(None, Vector.empty)
      }
      val expectedOrigins = Vector(Record.Origin(next.origin, b.sessionId, Some(bFile.path), 1, 5), Record.Origin(legacy.origin, c.sessionId, None, 1, 0))
      assertEquals(all(Kind.Origin).map(Manifest.encode), expectedOrigins.map(Manifest.encode))
      val keys = Vector(0 -> "s", 1 -> "m", 4 -> "x", 4 -> "y").map { (index, text) =>
        Record.RecordKey(next.origin, index, Digest.hash(utf8(text)))
      }.sortBy(Manifest.key)(using keyOrder)
      assertEquals(all(Kind.RecordKey).map(Manifest.encode), keys.map(Manifest.encode))
      def ref(file: RawFile): ValueRef = { val bytes = utf8(file.content); ValueRef(bytes.size.toLong, Digest.hash(bytes)) }
      val expectedFiles = List(next -> second.files, legacy -> third.files).flatMap { (a, files) =>
        files.zipWithIndex.map((f, index) => Record.File(FileId(a.origin, index), ref(f)))
      }.toVector
      assertEquals(all(Kind.File).map(Manifest.encode), expectedFiles.map(Manifest.encode))
      val expectedCuts = List(old -> first.files, next -> second.files, legacy -> third.files).flatMap { (a, files) =>
        files.zipWithIndex.map((f, index) => Record.RevisionFile(a.id, index, FileId(a.origin, index), f.path, ref(f)))
      }.toVector
      assertEquals(all(Kind.RevisionFile).map(Manifest.encode), expectedCuts.map(Manifest.encode))
      val file = FileId(next.origin, 0)
      assertEquals(reopened.reading(reader.fileWindow(_, at, file, BlockBytes.toLong, 3)), utf8(raw).slice(BlockBytes, BlockBytes + 3))
      val blocks = expectedFiles.iterator.flatMap { case Record.File(id, _) =>
        Option.when(id.file == 0)(utf8(raw).grouped(BlockBytes).zipWithIndex.map((bytes, i) => Record.FileBlock(id, i.toLong * BlockBytes, bytes))).iterator.flatten
        case _ => Iterator.empty
      }.toVector
      assertEquals(all(Kind.FileBlock).map(Manifest.encode), blocks.map(Manifest.encode))
      val plain = Record.Message(next.origin, 0, first.messages.head.id, Value.SemanticJson(Wire.encode(Message.codecJson, first.messages.head)))
      val data = canonicalJson(Wire.encode(Message.codecJson, large))
      val reference = ValueRef(data.size.toLong, Digest.hash(data))
      val blocked = Record.Message(legacy.origin, 0, large.id, Value.Blocked(ValueForm.SemanticJson, reference))
      val firstPage = page(Kind.Message, None, Bounds(2, Manifest.encode(plain).size.toLong))
      assertEquals(firstPage.records.map(Manifest.encode), Vector(Manifest.encode(plain)))
      assertEquals(page(Kind.Message, firstPage.next).records.map(Manifest.encode), Vector(Manifest.encode(blocked)))
      val obligation = BlockObligation(at.reservation.binding, Manifest.key(blocked), ValueField.Message, ValueForm.SemanticJson, reference)
      assertEquals(reopened.reading(reader.productBlock(_, at, obligation, BlockBytes)), data.drop(BlockBytes))
      assertEquals(intercept[TransferFailure](reopened.reading(reader.productBlock(_, at, obligation.copy(field = ValueField.Envelope), 0))).code, Refusal.InvalidBytes)
      @annotation.tailrec def checkedCuts(position: Option[Bytes]): Unit = reopened.reading(reader.checkProducts(_, at, position, Bounds.Production)) match {
        case None => ()
        case next => checkedCuts(next)
      }
      checkedCuts(None)
      assertEquals(intercept[TransferFailure](page(Kind.File, firstPage.next)).code, Refusal.InvalidCursor)
      assert(reopened.mutations.mutate(owner)(_.purge(c.sessionId)))
      assertEquals(intercept[TransferFailure](page(Kind.RecordKey)).code, Refusal.TargetChanged)
      assertEquals(intercept[TransferFailure](reopened.reading(reader.fileWindow(_, at, FileId(legacy.origin, 1), 0, 0))).code, Refusal.TargetChanged)
    }
  }
}
