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
      val currentEpoch = this.revisionOf(storage, b.sessionId, b.revision).epoch
      val privateBytes = utf8(raw)
      val privatePlan = ClickHouseTransferArchiveFiles.prepare(FileId(ArchiveOrigin.Epoch(currentEpoch), 0), b.sessionId, currentEpoch,
        UUID.randomUUID(), 0L, 0L, privateBytes.size, privateBytes.grouped(BlockBytes), 2 * BlockBytes)
      assertEquals(privatePlan.plan.data.iterator.flatMap(utf8).toVector, privateBytes)
      storage.writing { view =>
        val unnamed = view.staging.open(ChronicleTables.Raw, owner, b.sessionId.toString)
        unnamed.insert(privatePlan.rows.toVector)
        ()
      }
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
        val directory = sources(view, ChronicleKinds.Source.prefix(owner), None, budget).map(_._2).map(s => s.session -> s).toMap
        val cuts = uuidPrefixes.flatMap(prefix => revisions(view, prefix, None, budget, 8, directory.get).flatMap(_._2))
        val stages = uuidPrefixes.flatMap(prefix => ClickHouseTransferArchiveOrder.segments(view, prefix, None, budget))
        val permanent = uuidPrefixes.flatMap(prefix => receipts(view, prefix, None, budget, directory.get).map(_._2))
        assertEquals(cuts.map(_.id), cuts.map(_.id).sortBy(ClickHouseTransferArchiveProducts.revisionKey)(using keyOrder))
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
      val originRecords = all(Kind.Origin)
      assertEquals(originRecords.map(Manifest.encode), expectedOrigins.map(Manifest.encode))
      val sourceFrames = new ClickHouseTransferArchiveProducts.FrozenPopulation(
        ClickHouseTransferArchiveProducts.PopulationCaps(8, 8L * BlockBytes, 1, 5, 2L * BlockBytes, 2L * BlockBytes, 2L * BlockBytes))
      originRecords.foreach(sourceFrames.observe)
      val smaller = new ClickHouseTransferArchiveProducts.FrozenPopulation(
        ClickHouseTransferArchiveProducts.PopulationCaps(8, 8L * BlockBytes, 1, 4, 2L * BlockBytes, 2L * BlockBytes, 2L * BlockBytes))
      assertEquals(intercept[TransferFailure](originRecords.foreach(smaller.observe)),
        TransferFailure(Refusal.Limit, Some(Kind.RecordKey), Some(rangeOf(Manifest.key(expectedOrigins.head)))))
      val sourceSealed = seal(at.header, Kind.values.toVector.map { k =>
        val acc = new KindAccumulator(k)
        originRecords.filter(_.kind == k).foreach(acc.add)
        acc.finish()
      })
      val shape = ClickHouseTransferArchiveProducts.measuredPopulation
      ClickHouseTransferArchiveProducts.admitMeasuredManifest(sourceSealed)
      assertEquals(intercept[TransferFailure](ClickHouseTransferArchiveProducts.admitManifest(sourceSealed, shape, Map(Kind.Origin -> 1L))),
        TransferFailure(Refusal.Limit, Some(Kind.Origin), Some(rangeOf(Manifest.key(expectedOrigins.last)))))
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
      val substituted = intercept[TransferFailure](reopened.reading { view =>
        ClickHouseTransferArchiveFiles.window(view, owner, reader.cut(view, next), FileId(legacy.origin, 0), 0L, 8)
      })
      assertEquals(substituted.code, Refusal.MissingLink)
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
      val eofCursor = Some(Cursor(Kind.File, at.snapshot, CursorPosition.Keyset(Manifest.key(expectedFiles.last))))
      assertEquals(page(Kind.File, eofCursor).records, Vector.empty)

      // Name a replacement stage with the original semantic row plus one extra, then with the committed
      // ordinal missing. Neither set can justify the existing product cut, even at a fresh exact head.
      val segmentKey = ChronicleKinds.Seg.key(c.sessionId, legacy.epoch, 0)
      val heldSegment = reopened.reading(_.get(ChronicleKinds.Seg.name, segmentKey)).map(SegRow.value).get
      val (compact, cost) = Content.encodeMessage(large, reopened.limits.stagedRowBytes)
      val keep = Content.messageRow(0L, large, compact, cost, compact.getBytes(UTF_8).length.toLong)
      val extra = keep.copy(ordinal = 1L)
      Vector(Vector(keep, extra), Vector(extra)).foreach { rows =>
        reopened.writing { view =>
          val stage = view.staging.open(ChronicleTables.Messages, owner, c.sessionId.toString)
          stage.insert(rows)
          view.put(SegRow.row(heldSegment.copy(stages = heldSegment.stages.updated(0, view.record(stage)))))
        }
        val changed = native.current().get
        val fresh: ExportWitness.Target = ExportWitness.Target(at.reservation, NativeHead(target, changed.sequence, utf8(changed.id)))
        val freshlyPrepared = prepareFromCensus(fresh, locatorCensus._1, locatorCensus._2, locatorCensus._3, Set.empty,
          maxLocatorBytes = 32 * 1024, maxSegmentsPerOrigin = 16, maxFilesPerRevision = 8)
        val bad = new ClickHouseTransferArchiveRead(native, freshlyPrepared, reopened.limits, 4L * BlockBytes, 8L * BlockBytes, 2 * BlockBytes, 16)
        val last = Cursor(Kind.Revision, fresh.snapshot, CursorPosition.Keyset(ClickHouseTransferArchiveProducts.revisionKey(next.id)))
        assertEquals(intercept[TransferFailure](reopened.reading(bad.checkProducts(_, fresh, Some(utf8(encodeCursor(last))), Bounds.Production))).code,
          Refusal.InvalidDensity)
      }
      assert(reopened.mutations.mutate(owner)(_.purge(c.sessionId)))
      assertEquals(intercept[TransferFailure](page(Kind.File, eofCursor)).code, Refusal.TargetChanged)
      assertEquals(intercept[TransferFailure](reopened.reading(reader.fileWindow(_, at, FileId(legacy.origin, 1), 0, 0))).code, Refusal.TargetChanged)
    }
  }

  test("an upload resolves a parent introduced by a raw-only committed cut") {
    import UploadFixtures.{Content as Data, declaration, header as uploadHeader, pi, request as snapshot, send, part}
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val base = uploadHeader(3) ++ pi("m", "s", "user", "base", 1)
      val extra = Data(List("{}", "{\"id\":\"alternate-parent\",\"uuid\":\"raw-parent\"}"), Nil)
      val of = identity()
      val a = storage.ingest(owner, snapshot(of, 0, base))
      val whole = base ++ extra
      val b = storage.ingest(owner, snapshot(of, 1, whole))
      val r = revisionOf(storage, b.sessionId, b.revision)
      val old = revisionOf(storage, a.sessionId, a.revision)
      assertEquals((r.epoch, r.messages), (old.epoch, old.messages))
      val child = pi("child", "raw-parent", "assistant", "child of raw-only record", whole.lines.size)
      val open = declaration(of, b.revision, whole ++ child, Some(whole))
      val uploads = storage.uploadStore(UploadPolicy.production)
      val id = uploads.open(owner, open).uploadId
      send(uploads, owner, id, part(0, child))
      val c = uploads.commit(owner, id)
      assertEquals(c.sessionId, b.sessionId)
      assertEquals(store(storage).raw(owner, c.sessionId, c.revision).files.map(_.content), List((whole ++ child).raw))
      assertEquals(store(storage).raw(owner, a.sessionId, a.revision).files.map(_.content), List(base.raw))
    }
  }

  test("a product receipt's header-inclusive charge fits exactly the native block and refuses one byte less") {
    import ponygirls.clickhouse.{Engines, RecordingWire}
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val request = revision(identity(), 0, List("m" -> "receipt cost"))
      val receipt = storage.ingest(owner, request)
      val key = ClickHouseTransferArchiveProducts.receiptKey(owner, Uploads.sourceKey(request.source), request.requestId)
      val row = storage.reading(_.get(ChronicleKinds.Receipt.name, ReceiptRow.key(receipt.sessionId, receipt.requestId))).get
      val charge = ClickHouseTransferArchiveProducts.charge(key, Vector(row), Vector.empty, storage.limits, BlockBytes)
      def at(bytes: Long): (ClickHouseStorage, RecordingWire) = {
        val wire = new RecordingWire(fixture.db.wire())
        val engine = fixture.over(_ => wire, Engines.Units.copy(rows = charge.versions.toInt, bytes = bytes))
        val limits = storage.limits.copy(unitRows = charge.versions.toInt, unitBytes = bytes)
        val current = fixture.storage(engine, config, limits)
        current.writing { unit => unit.put(unit.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey).get) }
        current -> wire
      }
      val (fitting, fitWire) = at(charge.bytes)
      val before = fitWire.commits.size
      fitting.writing(_.put(row))
      assertEquals(fitWire.commits.size - before, 1)
      val (short, shortWire) = at(charge.bytes - 1L)
      val preceding = shortWire.commits.size
      val rejected = intercept[TransferFailure](ClickHouseTransferArchiveProducts.charge(key, Vector(row), Vector.empty, short.limits, BlockBytes))
      assertEquals(rejected, TransferFailure(Refusal.Limit, Some(Kind.IngestReceipt), Some(rangeOf(key))))
      assertEquals(failure(short.writing(_.put(row)))._1, Some(StorageFailureClass.UnitTooLarge))
      assertEquals(shortWire.commits.size, preceding)
    }
  }
}
