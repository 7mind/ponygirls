package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.{IngestReceipt, IngestRequest, UploadOpen}
import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Wire as _, *}

final class ClickHouseTransferArchiveTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  private val owner = "a"

  private def collectSpans(view: ponygirls.clickhouse.ReadView, prefix: String,
    bounds: ClickHouseTransferArchiveOrder.CensusBounds): Iterator[ClickHouseTransferArchiveOrder.SpanAddress] =
    Iterator.unfold(Option.empty[String]) { after =>
      val next = ClickHouseTransferArchiveOrder.rawSpans(view, prefix, after, bounds)
      next.lastOption.map(last => next -> Some(last.native))
    }.flatten

  test("receipt conversion preserves exact replay and committed-upload reopen after content erasure") {
    ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.answered()
      val storage = started(fixture, engine)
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
      val attemptKey = ChronicleKinds.Upload.key(id)
      val native = reopened.reading(_.get(ChronicleKinds.Upload.name, attemptKey)).get
      val oversized = Wire.parse(native.body).mapObject { fields =>
        fields.add("declaration", fields("declaration").get.mapObject(_.add("unretained", io.circe.Json.fromString("z" * (64 * 1024)))))
      }
      storage.writing(_.put(native.copy(body = oversized.noSpaces)))
      val limit = oversized.hcursor.downField("declaration").focus.get.noSpaces.length.toLong - 1L
      val before = wire.answers.size
      assertEquals(intercept[TransferFailure](storage.reading(ClickHouseTransferArchiveProducts.readReceipt(_, owner, uploadKey,
        open.requestId, uploaded.sessionId, limit))).code, Refusal.Limit)
      assert(wire.answers.drop(before).forall(_._2 < 4096L))
      Vector("receipt", "declaration").foreach { field =>
        val changed = Wire.parse(native.body).mapObject { fields =>
          fields.add(field, fields(field).get.mapObject(_.add("unretained", io.circe.Json.fromBoolean(true))))
        }
        val edited = native.copy(body = changed.noSpaces)
        assertEquals(ClickHouseUploadRows.attempt(edited, 0), ClickHouseUploadRows.attempt(native, 0))
        reopened.writing(_.put(edited))
        val refused = intercept[TransferFailure](reopened.reading(ClickHouseTransferArchiveProducts.readReceipt(_, owner, uploadKey,
          open.requestId, uploaded.sessionId, BlockBytes)))
        assertEquals(refused, TransferFailure(Refusal.InvalidRecord, Some(Kind.IngestReceipt), Some(rangeOf(Manifest.key(record)))))
      }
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
        "{\"id\":\"y\",\"uuid\":\"x\"}\r\n"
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
      val header = Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value, Instant.EPOCH, Placement.Store, hash, hash, hash, hash)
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
        val spans = uuidPrefixes.flatMap(prefix => collectSpans(view, prefix, budget))
        (cuts, stages, permanent, spans)
      }
      val catalogue = prepareFromCensus(at, locatorCensus._1, locatorCensus._2, locatorCensus._3, locatorCensus._4, Set.empty,
        maxLocatorBytes = 128 * 1024, maxSegmentsPerOrigin = 16, maxFilesPerRevision = 8)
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
      val beforeDual = keys(1)
      val dual = page(Kind.RecordKey, Some(Cursor(Kind.RecordKey, at.snapshot, CursorPosition.Keyset(Manifest.key(beforeDual)))))
      assertEquals(dual.records.map(Manifest.encode), Vector(Manifest.encode(keys(2))))
      val another = started(fixture)
      assertEquals(another.reading(reader.page(_, at, Kind.RecordKey, dual.next, Bounds(1, BlockBytes))).records.map(Manifest.encode),
        Vector(Manifest.encode(keys(3))))
      def ref(file: RawFile): ValueRef = { val bytes = utf8(file.content); ValueRef(bytes.size.toLong, Digest.hash(bytes)) }
      val expectedFiles = List(next -> second.files, legacy -> third.files).flatMap { (a, files) =>
        files.zipWithIndex.map((f, index) => Record.File(FileId(a.origin, index), ref(f)))
      }.toVector
      assertEquals(all(Kind.File).map(Manifest.encode), expectedFiles.map(Manifest.encode))
      def expectedRevision(a: RevisionAddress, ask: IngestRequest, recorded: Int): Record.Revision = {
        val input = SnapshotProjection(ask)
        val envelope = Wire.encode(IngestRequest.codecJson, input).mapObject(_.remove("files").remove("messages"))
        val knownBinding = this.revisionOf(reopened, a.id.session, a.id.revision).binding
        val prefix = Option.when(a.origin.isInstanceOf[ArchiveOrigin.Epoch]) {
          val raw = input.files.head.content.getBytes(UTF_8)
          val sha = ResumableSha256(); sha.update(raw)
          val encoded = input.messages.map(m => Wire.encode(Message.codecJson, m).noSpaces.getBytes(UTF_8).length.toLong).sum
          val blocks = input.messages.map(m => Math.ceilDiv(m.text.getBytes(UTF_8).length.toLong, EpochWriter.fragmentTextBytes.toLong)).sum
          Prefix(input.messages.size, recorded, raw.length.toLong, encoded, blocks, sha.state.toVector,
            Digest(MessageChain.extend(MessageChain.initial, input.messages.iterator).toVector),
            input.messages.flatMap(_.timestamp.map(Instant.parse)).maxOption)
        }
        new Record.Revision(a.id, knownBinding, a.origin, Some(ask.digest), Value.SemanticJson(envelope), prefix, input.messages.size, input.files.size)
      }
      val revisionFrames = Vector(expectedRevision(old, first, 2), expectedRevision(next, second, 5), expectedRevision(legacy, third, 5))
      assertEquals(all(Kind.Revision).map(Manifest.encode), revisionFrames.map(Manifest.encode))
      val epochParent = revisionFrames(1)
      val realSegment = reopened.reading(view => SegRow.value(view.get(ChronicleKinds.Seg.name,
        ChronicleKinds.Seg.key(next.id.session, next.epoch, 0)).get))
      val acknowledged = ChronicleTables.SegmentTables.zip(realSegment.stages).collect { case (table, name) if name.nonEmpty =>
        ClickHouseTransferKindSeam.Acknowledged(table, owner, next.id.session.toString, name)
      }.toVector
      val nativeParent = reopened.reading(_.get(ChronicleKinds.Rev.name, RevRow.key(next.id.session, next.id.revision))).get
      val coordinate = ClickHouseTransferArchiveProducts.segmentCoordinate(epochParent, nativeParent)
      ClickHouseTransferArchiveProducts.segmentRow(epochParent, realSegment, acknowledged, owner, coordinate, (0, 0, 0))
      assertEquals(intercept[TransferFailure](ClickHouseTransferArchiveProducts.segmentRow(epochParent,
        realSegment.copy(epoch = legacy.epoch), acknowledged, owner, coordinate, (0, 0, 0))).code, Refusal.MissingLink)
      val expectedCuts = List(old -> first.files, next -> second.files, legacy -> third.files).flatMap { (a, files) =>
        files.zipWithIndex.map((f, index) => Record.RevisionFile(a.id, index, FileId(a.origin, index), f.path, ref(f)))
      }.toVector
      assertEquals(all(Kind.RevisionFile).map(Manifest.encode), expectedCuts.map(Manifest.encode))
      val independentPrefix = epochParent.prefix.get
      val independentEnvelope = epochParent.envelope match {
        case Value.SemanticJson(json) => json
        case _ => fail("the small epoch envelope did not fit inline")
      }
      val independentFiles = expectedCuts.collect { case f: Record.RevisionFile if f.revision == epochParent.id => f }
      val rebuilt = ClickHouseTransferArchiveProducts.revisionRow(epochParent, independentEnvelope, None, next.segments,
        independentFiles, ClickHouseTransferArchiveProducts.MessageCut(independentPrefix.messageCount, independentPrefix.messageBytes,
          independentPrefix.fragmentCount, independentPrefix.messageChain, independentPrefix.messageTime),
        ClickHouseTransferArchiveProducts.RawCut(independentPrefix.recordCount, Digest.hash(utf8(second.files.head.content)),
          Some(independentPrefix.rawState)), BlockBytes)
      val fromIngest = reopened.reading(_.get(ChronicleKinds.Rev.name, RevRow.key(next.id.session, next.id.revision))).get
      assertEquals(rebuilt, fromIngest)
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
      val impossible = Vector(1L, 3L * BlockBytes)
      impossible.foreach { offset =>
        val bogus = Cursor(Kind.FileBlock, at.snapshot, CursorPosition.Keyset(Key(Kind.FileBlock,
          Vector(Part.Archive(legacy.origin), Part.Num(0), Part.Num(offset)))))
        assertEquals(intercept[TransferFailure](page(Kind.FileBlock, Some(bogus))).code, Refusal.InvalidCursor)
      }
      val lastBlockKey = Manifest.key(blocks.last)
      assertEquals(page(Kind.FileBlock, Some(Cursor(Kind.FileBlock, at.snapshot, CursorPosition.Keyset(lastBlockKey)))).records, Vector.empty)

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
        val freshlyPrepared = prepareFromCensus(fresh, locatorCensus._1, locatorCensus._2, locatorCensus._3, locatorCensus._4, Set.empty,
          maxLocatorBytes = 128 * 1024, maxSegmentsPerOrigin = 16, maxFilesPerRevision = 8)
        val bad = new ClickHouseTransferArchiveRead(native, freshlyPrepared, reopened.limits, 4L * BlockBytes, 8L * BlockBytes, 2 * BlockBytes, 16)
        val last = Cursor(Kind.Revision, fresh.snapshot, CursorPosition.Keyset(ClickHouseTransferArchiveProducts.revisionKey(next.id)))
        assertEquals(intercept[TransferFailure](reopened.reading(bad.checkProducts(_, fresh, Some(utf8(encodeCursor(last))), Bounds.Production))).code,
          Refusal.InvalidDensity)
      }
      def freshCheck(after: RevisionAddress): TransferFailure = {
        val moved = native.current().get
        val fresh: ExportWitness.Target = ExportWitness.Target(at.reservation, NativeHead(target, moved.sequence, utf8(moved.id)))
        val address = prepareFromCensus(fresh, locatorCensus._1, locatorCensus._2, locatorCensus._3, locatorCensus._4, Set.empty,
          maxLocatorBytes = 128 * 1024, maxSegmentsPerOrigin = 16, maxFilesPerRevision = 8)
        val view = new ClickHouseTransferArchiveRead(native, address, reopened.limits, 4L * BlockBytes, 8L * BlockBytes, 2 * BlockBytes, 16)
        val last = Cursor(Kind.Revision, fresh.snapshot, CursorPosition.Keyset(ClickHouseTransferArchiveProducts.revisionKey(after.id)))
        intercept[TransferFailure](reopened.reading(view.checkProducts(_, fresh, Some(utf8(encodeCursor(last))), Bounds.Production)))
      }
      reopened.writing(_.put(SegRow.row(heldSegment)))
      Vector(true, false).foreach { wrong =>
        reopened.writing { view =>
          val name = if (wrong) {
            val stage = view.staging.open(ChronicleTables.Fragments, owner, c.sessionId.toString)
            val original = Content.messageFragments(large).zipWithIndex.map { (text, i) =>
              Content.fragmentRow(i.toLong, if (i == 0) "wrong" else text)
            }.toVector
            stage.insert(original)
            view.record(stage)
          } else ""
          view.put(SegRow.row(heldSegment.copy(stages = heldSegment.stages.updated(3, name))))
        }
        val failed = freshCheck(next)
        assertEquals((failed.code, failed.kind), (Refusal.InvalidDensity, Some(Kind.Message)))
      }
      val delta = this.segments(reopened, b.sessionId, next.epoch).last
      Vector(1, 5).foreach { excess =>
        reopened.writing { view =>
          val stage = view.staging.open(ChronicleTables.Records, owner, b.sessionId.toString)
          val rows = Vector(excess -> Vector("foreign"), 4 -> Vector("y", "x")).flatMap((i, ids) =>
            ClickHouseTransferArchiveProducts.keyRow(next.origin, i, ids.map(id => Digest.hash(utf8(id)))))
          stage.insert(rows.sortBy(_.ordinal))
          view.put(SegRow.row(delta.copy(stages = delta.stages.updated(2, view.record(stage)))))
        }
        val failed = freshCheck(old)
        assertEquals((failed.code, failed.kind), (Refusal.InvalidDensity, Some(Kind.RecordKey)))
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
      val delta = segments(storage, b.sessionId, r.epoch).last
      storage.writing { view =>
        val stage = view.staging.open(ChronicleTables.Records, owner, b.sessionId.toString)
        val digests = Vector("alternate-parent", "raw-parent").map(text => Digest.hash(utf8(text)))
        val installed = ClickHouseTransferArchiveProducts.keyRow(ArchiveOrigin.Epoch(r.epoch), 3, digests).get
        stage.insert(Vector(installed))
        view.put(SegRow.row(delta.copy(stages = delta.stages.updated(2, view.record(stage)))))
      }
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

  private def fixtureWitness(fixture: ClickHouseFixture): (ponygirls.clickhouse.RuntimeInventory, chronicle.storage.transfer.ExportWitness.Target) = {
    import chronicle.storage.transfer.{Backend, ExportWitness, FreezeId, FreezeRequest, Frozen, NativeHead, Reservation, TargetId}
    import java.util.UUID
    import ponygirls.clickhouse.{Engines, RuntimeInventory}
    val native = new RuntimeInventory(fixture.db.direct, fixture.db.name, Engines.Units)
    val target = TargetId(native.identity(), native.database, Backend.ClickHouse)
    val now = native.current().get
    val freeze = FreezeId(UUID.randomUUID())
    val digest = Digest.hash(utf8("checked archive correction"))
    val header = Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value, java.time.Instant.EPOCH,
      Placement.Store, digest, digest, digest, digest)
    native -> ExportWitness.Target(Reservation(Frozen(FreezeRequest(freeze, target, Placement.Store), header), digest),
      NativeHead(target, now.sequence, utf8(now.id)))
  }

  test("restored LF legacy refuses extension and proves the real bytes against altered, short and foreign native rows") {
    import ClickHouseTransferArchiveOrder.*
    import ClickHouseTransferArchiveProducts.*
    import UploadFixtures.{Content as Data}
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val whole = Data(List("{\"a\":\"aa\"}"), Nil)
      val ask = UploadFixtures.request(identity(), 0, whole)
      val first = storage.ingest(owner, ask)
      val pinned = this.revisionOf(storage, first.sessionId, first.revision)
      val tail = whole ++ Data(List("{}"), Nil)
      val append = UploadFixtures.declaration(ask.source, first.revision, tail, Some(whole))
      val uploads = storage.uploadStore(UploadPolicy.production)
      uploads.abort(owner, uploads.open(owner, append).uploadId)
      val other = storage.ingest(owner, ask.copy(source = identity(), requestId = java.util.UUID.randomUUID()))
      val foreign = this.revisionOf(storage, other.sessionId, other.revision)
      val foreignStage = this.segments(storage, other.sessionId, foreign.epoch).head.stages(1)
      val id = RevisionId(first.sessionId, first.revision)
      val origin = ArchiveOrigin.Legacy(id)
      val body = Wire.encode(IngestRequest.codecJson, ask).mapObject(_.remove("files").remove("messages"))
      val raw = utf8(whole.raw)
      val hash = Digest.hash(raw)
      val file = new Record.RevisionFile(id, 0, FileId(origin, 0), ask.files.head.path, ValueRef(raw.size.toLong, hash))
      val portable = new Record.Revision(id, pinned.binding, origin, Some(hash.hex), Value.SemanticJson(body), None, 0, 1)
      val restored = revisionRow(portable, body, Some(pinned.epoch), pinned.segments, Vector(file), MessageCut.empty, RawCut(1, hash, None), BlockBytes)
      storage.writing(_.put(restored))
      assertEquals(code(uploads.open(owner, append))._1, "base-mismatch")
      val segment = this.segments(storage, id.session, pinned.epoch).head
      val address = RevisionAddress(id, owner, pinned.epoch, origin, pinned.segments, 0, 1, Vector(raw.size.toLong))
      val nativeSeg = Vector((ChronicleKinds.Seg.key(id.session, pinned.epoch, 0), id.session, pinned.epoch,
        SegmentAddress(0, 0, 0, 0, 1, sparse = false)))
      val prefix = ChronicleKinds.RawSpan.prefix(id.session, pinned.epoch)
      val bounds = CensusBounds(16, 200000L, 8L * BlockBytes, storage.limits.admittedStatement)
      val named = storage.reading(_.range(ChronicleKinds.RawSpan.page(id.session, pinned.epoch)(None, 16)))
      def readback(): (ClickHouseTransferArchiveRead, chronicle.storage.transfer.ExportWitness.Target) = {
        val (native, at) = fixtureWitness(fixture)
        val actual = storage.reading(v => collectSpans(v, prefix, bounds).toVector)
        val cat = prepareFromCensus(at, Vector(address), nativeSeg, Vector.empty, actual, Set.empty, 128 * 1024, 8, 8)
        new ClickHouseTransferArchiveRead(native, cat, storage.limits, BlockBytes, 2L * BlockBytes, BlockBytes, 8) -> at
      }
      val (initial, at) = readback()
      assertEquals(storage.reading(initial.page(_, at, Kind.Revision, None, Bounds.Production)).records.map(Manifest.encode), Vector(Manifest.encode(portable)))
      assert(storage.reading(initial.checkProducts(_, at, None, Bounds.Production)).nonEmpty)
      Vector(Some("{\"a\":\"bb\"}\n"), Some("{}\n"), None).foreach { substitute =>
        storage.writing { view =>
          val name = substitute.fold(foreignStage) { replacement =>
            val stage = view.staging.open(ChronicleTables.Raw, owner, id.session.toString)
            import ponygirls.clickhouse.{StagedRow, StagedValue}
            stage.insert(Vector(StagedRow(0L, List("0", "0", replacement).map(StagedValue.Text(_)))))
            view.record(stage)
          }
          view.put(SegRow.row(segment.copy(stages = segment.stages.updated(1, name))))
          named.foreach(row => view.put(row.copy(columns = row.columns.copy(s1 = name))))
        }
        val (damaged, fresh) = readback()
        val refused = intercept[TransferFailure](storage.reading(damaged.checkProducts(_, fresh, None, Bounds.Production)))
        assertEquals(refused, TransferFailure(Refusal.InvalidBytes, Some(Kind.RevisionFile), Some(rangeOf(Manifest.key(file)))))
      }
    }
  }

  test("the independent span census refuses an unowned prefix even with no expected archive") {
    import ClickHouseTransferArchiveOrder.*
    import java.util.UUID
    import ponygirls.clickhouse.{Columns, Row}
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val source = UUID.randomUUID()
      val epoch = UUID.randomUUID()
      val kind = ChronicleKinds.RawSpan
      val physical = kind.key(source, epoch, 0, 0L, 0L)
      storage.writing(_.put(Row(kind.name, physical, "", Columns.empty.copy(n1 = 1L))))
      val (_, at) = fixtureWitness(fixture)
      val limits = CensusBounds(8, 100000L, 4L * BlockBytes, storage.limits.admittedStatement)
      val spans = storage.reading(v => uuidPrefixes.flatMap(prefix => collectSpans(v, prefix, limits)))
      val k = Key(Kind.File, Vector(Part.Archive(ArchiveOrigin.Epoch(epoch)), Part.Num(0)))
      assertEquals(intercept[TransferFailure](prepareFromCensus(at, Vector.empty, Vector.empty, Vector.empty, spans, Set.empty, 4096, 8, 8)),
        TransferFailure(Refusal.MissingLink, Some(Kind.File), Some(rangeOf(k))))
      assertEquals(intercept[TransferFailure](prepareFromCensus(at, Vector.empty, Vector.empty, Vector.empty, spans, Set.empty, 1, 8, 8)),
        TransferFailure(Refusal.Limit, Some(Kind.File), Some(rangeOf(k))))
      val ask = revision(identity(), 0, List("m" -> "purge remnant"))
      val accepted = storage.ingest(owner, ask)
      val nativeRev = this.revisionOf(storage, accepted.sessionId, accepted.revision)
      val mapping = SourceAddress(owner, Uploads.sourceKey(ask.source), accepted.sessionId)
      assert(storage.mutations.mutate(owner)(_.purge(accepted.sessionId)))
      val (_, fresh) = fixtureWitness(fixture)
      val (remnant, proof) = storage.reading { view =>
        collectSpans(view, kind.prefix(accepted.sessionId, nativeRev.epoch), limits).toVector -> erasureProof(view, fresh, mapping).get
      }
      assert(remnant.nonEmpty)
      val clean = prepareFromCensus(fresh, Vector.empty, Vector.empty, Vector.empty, remnant, Set(proof), 4096, 8, 8)
      assertEquals(clean.origins.valuesIterator.toVector, Vector.empty)
    }
  }

  test("one-over revision length refuses without receiving its native payload or rendering an expansive number") {
    import ClickHouseTransferArchiveOrder.*
    import ClickHouseTransferArchiveProducts.*
    import java.nio.charset.StandardCharsets.UTF_8
    import io.circe.Json
    ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.answered()
      val storage = started(fixture, engine)
      val ask = revision(identity(), 0, List("m" -> "request for envelope admission"))
      val put = storage.ingest(owner, ask)
      val rev = this.revisionOf(storage, put.sessionId, put.revision)
      val id = RevisionId(put.sessionId, put.revision)
      val address = RevisionAddress(id, owner, rev.epoch, ArchiveOrigin.Epoch(rev.epoch), rev.segments, rev.messages, rev.records, rev.files.map(_.bytes).toVector)
      val actual = rev.envelope.mapObject(_.add("unretained", Json.fromString("z" * (64 * 1024))))
      storage.writing(_.put(RevRow.row(rev.copy(envelope = actual))))
      val (native, at) = fixtureWitness(fixture)
      val held = this.segments(storage, id.session, rev.epoch).map(s => SegmentAddress(s.number, s.first, s.messages, s.firstRecord, s.records, s.stages(2).nonEmpty))
      val cat = prepare(at, Iterator(address), Iterator(OriginAddress(address, held)), Iterator.empty, 64 * 1024, 16, 8)
      val max = actual.noSpaces.getBytes(UTF_8).length.toLong - 1L
      val reader = new ClickHouseTransferArchiveRead(native, cat, storage.limits, max, BlockBytes, BlockBytes, 8)
      val before = wire.answers.size
      val key = revisionKey(id)
      val observed = intercept[TransferFailure](storage.reading(reader.page(_, at, Kind.Revision, None, Bounds.Production)))
      assertEquals(observed, TransferFailure(Refusal.Limit, Some(Kind.Revision), Some(rangeOf(key))))
      assert(wire.answers.drop(before).forall(_._2 < 4096L))
      val huge = io.circe.parser.parse("1e1000000000").toOption.get
      assertEquals(intercept[TransferFailure](ClickHouseTransferArchiveValues.admitValue(key, Value.SemanticJson(huge), 1024)), observed)
      val mixed = Json.obj("escape" -> Json.fromString("\u0000\u0084🙂\n\\"), "number" -> io.circe.parser.parse("-0.12300").toOption.get)
      val bytes = canonicalJson(mixed).size.toLong
      ClickHouseTransferArchiveValues.admitValue(key, Value.SemanticJson(mixed), bytes)
      assertEquals(intercept[TransferFailure](ClickHouseTransferArchiveValues.admitValue(key, Value.SemanticJson(mixed), bytes - 1L)), observed)
    }
  }

  test("one-over message withholds the folded text as well as the message body") {
    import ClickHouseTransferArchiveOrder.*
    import chronicle.api.Message
    ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.answered()
      val storage = started(fixture, engine)
      val request = revision(identity(), 0, List("m" -> ("a" * (64 * 1024))))
      val put = storage.ingest(owner, request)
      val rev = this.revisionOf(storage, put.sessionId, put.revision)
      val origin = ArchiveOrigin.Epoch(rev.epoch)
      val address = RevisionAddress(RevisionId(put.sessionId, put.revision), owner, rev.epoch, origin,
        rev.segments, rev.messages, rev.records, rev.files.map(_.bytes).toVector)
      val held = this.segments(storage, put.sessionId, rev.epoch).map(s => SegmentAddress(s.number, s.first, s.messages, s.firstRecord, s.records, s.stages(2).nonEmpty))
      val (native, at) = fixtureWitness(fixture)
      val catalogue = prepare(at, Iterator(address), Iterator(OriginAddress(address, held)), Iterator.empty, BlockBytes, 8, 8)
      val cap = utf8(Wire.encode(Message.codecJson, request.messages.head).noSpaces).size.toLong - 1L
      val reader = new ClickHouseTransferArchiveRead(native, catalogue, storage.limits, cap, BlockBytes, BlockBytes, 8)
      val before = wire.answers.size
      assertEquals(intercept[TransferFailure](storage.reading(reader.page(_, at, Kind.Message, None, Bounds.Production))).code, Refusal.Limit)
      val returned = wire.answers.drop(before).map(_._2).max
      assert(returned < 4096L, s"refusal returned $returned bytes")
    }
  }

  test("binding admission does not render an expansive upload result") {
    import ClickHouseTransferArchiveProducts.*
    import java.util.UUID
    import io.circe.Json
    val result = IngestReceipt(UUID.randomUUID(), UUID.randomUUID(), 1, UUID.randomUUID())
    val body = Wire.encode(IngestReceipt.codecJson, result)
    val digest = Digest.hash(utf8("receipt declaration")).hex
    val row = new Record.IngestReceipt(owner, "source", result.requestId, digest, Value.SemanticJson(body))
    val matching = CommittedUpload(UUID.randomUUID(), owner, row.sourceKey, row.request, result.sessionId, digest, body)
    receiptRow(row, result.sessionId, body, Vector(matching), 1024L)
    val number = io.circe.parser.parse("1e1048576").toOption.get
    val over = matching.copy(result = body.mapObject(_.add("extra", number)))
    val meter = java.lang.management.ManagementFactory.getThreadMXBean.asInstanceOf[com.sun.management.ThreadMXBean]
    val thread = Thread.currentThread().threadId()
    val before = meter.getThreadAllocatedBytes(thread)
    val refused = intercept[TransferFailure](receiptRow(row, result.sessionId, body, Vector(over), 1024L))
    val allocated = meter.getThreadAllocatedBytes(thread) - before
    assertEquals((refused.code, allocated < BlockBytes), (Refusal.Limit, true), s"comparison allocated $allocated bytes")
    assertEquals(intercept[TransferFailure](receiptBinding(row, result.sessionId, body, Vector(over), 1024L)).code, Refusal.Limit)
  }

  test("reverse committed receipt check does not receive an oversized intent digest") {
    ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.answered()
      val storage = started(fixture, engine)
      val raw = UploadFixtures.header(3) ++ UploadFixtures.pi("q", "s", "user", "upload", 1)
      val ask = UploadFixtures.declaration(identity(), 0, raw, None)
      val uploads = storage.uploadStore(UploadPolicy.production)
      val id = uploads.open(owner, ask).uploadId
      UploadFixtures.send(uploads, owner, id, UploadFixtures.part(0, raw))
      uploads.commit(owner, id)
      val intent = ChronicleKinds.Intent
      val native = storage.reading(_.range(intent.page(owner, Uploads.sourceKey(ask.source), ask.requestId)(None, 1))).head
      storage.writing(_.put(native.copy(columns = native.columns.copy(s1 = "z" * (64 * 1024)))))
      val before = wire.answers.size
      assertEquals(intercept[TransferFailure](storage.reading(ClickHouseTransferArchiveOrder.checkCommitted(_, id, BlockBytes))).code,
        Refusal.InvalidRecord)
      val returned = wire.answers.drop(before).map(_._2).max
      assert(returned < 4096L, s"refusal returned $returned bytes")
    }
  }

  test("revision metadata and a one KiB envelope use the same admission at preflight and readback") {
    import ClickHouseTransferArchiveOrder.*
    import ClickHouseTransferArchiveProducts.*
    import java.util.UUID
    ClickHouseFixture { fixture =>
      val storage = started(fixture)
      val ask = Fixtures.snapshot().copy(digest = Wire.hash(""), files = Nil, messages = Nil)
      val id = RevisionId(UUID.randomUUID(), 1)
      val epoch = UUID.randomUUID()
      val origin = ArchiveOrigin.Legacy(id)
      val body = Wire.encode(IngestRequest.codecJson, ask).mapObject(_.remove("files").remove("messages"))
      val digest = Digest.hash(Vector.empty)
      val files = Vector.tabulate(250)(i => new Record.RevisionFile(id, i, FileId(origin, i), s"empty-$i.jsonl", ValueRef(0L, digest)))
      val logical = new Record.Revision(id, UUID.randomUUID(), origin, Some(digest.hex), Value.SemanticJson(body), None, 0, files.size)
      val row = revisionRow(logical, body, Some(epoch), 0, files, MessageCut.empty, RawCut(0, digest, None), 1024L)
      val admitted = try { charge(revisionKey(id), Vector(row), Vector.empty, storage.limits, BlockBytes); true }
      catch { case e: TransferFailure if e.code == Refusal.Limit => false }
      if (admitted) {
        storage.writing(_.put(row))
        val (native, at) = fixtureWitness(fixture)
        val addr = RevisionAddress(id, owner, epoch, origin, 0, 0, 0, files.map(_.prefix.length))
        val cat = prepare(at, Iterator(addr), Iterator(OriginAddress(addr, Vector.empty)), Iterator.empty, BlockBytes, 8, files.size)
        val reader = new ClickHouseTransferArchiveRead(native, cat, storage.limits, 1024L, BlockBytes, BlockBytes, 8)
        assertEquals(storage.reading(reader.page(_, at, Kind.Revision, None, Bounds.Production)).records.map(Manifest.encode),
          Vector(Manifest.encode(logical)))
      } else assertEquals(storage.reading(_.get(row.kind, row.key)), None)
    }
  }

  test("the legacy segment cannot choose F after its parent assigned E") {
    import ClickHouseTransferArchiveProducts.*
    import java.util.UUID
    val ask = Fixtures.snapshot().copy(digest = Wire.hash("\n"), files = Nil, messages = Nil)
    val id = RevisionId(UUID.randomUUID(), 1)
    val e = UUID.randomUUID(); val f = UUID.randomUUID()
    val origin = ArchiveOrigin.Legacy(id)
    val digest = Digest.hash(utf8("\n"))
    val body = Wire.encode(IngestRequest.codecJson, ask).mapObject(_.remove("files").remove("messages"))
    val logical = new Record.Revision(id, UUID.randomUUID(), origin, Some(digest.hex), Value.SemanticJson(body), None, 0, 1)
    val file = new Record.RevisionFile(id, 0, FileId(origin, 0), "legacy.jsonl", ValueRef(1L, digest))
    val assigned = revisionRow(logical, body, Some(e), 1, Vector(file), MessageCut.empty, RawCut(0, digest, None), 1024L)
    val stage = RawFiles.StageWidthPlaceholder
    val names = Vector(ClickHouseTransferKindSeam.Acknowledged(ChronicleTables.Raw, owner, id.session.toString, stage))
    val s = StoredSegment(id.session, f, 0, 0, 0, List(RawRange(0, 0L, 1L)), 0, 0, 0, Vector("", stage, "", ""))
    val coordinate = segmentCoordinate(logical, assigned)
    assertEquals(intercept[TransferFailure](segmentRow(logical, s, names, owner, coordinate, (0, 0, 0))).code, Refusal.MissingLink)
    segmentRow(logical, s.copy(epoch = RevRow.value(assigned).epoch), names, owner, coordinate, (0, 0, 0))
  }
}
