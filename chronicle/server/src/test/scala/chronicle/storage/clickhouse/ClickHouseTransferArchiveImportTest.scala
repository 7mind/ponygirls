package chronicle.storage.clickhouse

import chronicle.{UploadFixtures, UploadPolicy, Uploads}
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*

final class ClickHouseTransferArchiveImportTest extends munit.FunSuite with ClickHouseContentFixtures with ClickHouseTransferFixtureData {
  override protected val config = ClickHouseFixture.config
  override val munitTimeout = ClickHouseAdapter.LegBound

  test("receipt verification rejects an oversized latest intent address without receiving it") {
    ClickHouseFixture { fixture =>
      val (engine, wire) = fixture.answered()
      val storage = started(fixture, engine)
      val owner = "a"
      val raw = UploadFixtures.header(3) ++ UploadFixtures.pi("q", "s", "user", "upload", 1)
      val ask = UploadFixtures.declaration(identity(), 0, raw, None)
      val uploads = storage.uploadStore(UploadPolicy.production)
      val id = uploads.open(owner, ask).uploadId
      UploadFixtures.send(uploads, owner, id, UploadFixtures.part(0, raw))
      uploads.commit(owner, id)

      val intent = ChronicleKinds.Intent
      val prefix = intent.prefix(owner, Uploads.sourceKey(ask.source), ask.requestId)
      val native = storage.reading(_.range(intent.page(owner, Uploads.sourceKey(ask.source), ask.requestId)(None, 1))).head
      storage.writing(_.put(native.copy(key = prefix + "z" * (64 * 1024))))
      val before = wire.answers.size
      val key = ClickHouseTransferArchiveProducts.receiptKey(owner, Uploads.sourceKey(ask.source), ask.requestId)
      val refused = intercept[TransferFailure](storage.reading(ClickHouseTransferArchiveOrder.checkCommitted(_, id, BlockBytes)))
      assertEquals(refused, TransferFailure(Refusal.InvalidRecord, Some(key.kind), Some(rangeOf(key))))
      assert(wire.answers.drop(before).forall(_._2 < 4096L))
    }
  }

  test("an otherwise empty archive refuses a segment outside all UUID prefixes") {
    import cats.effect.unsafe.implicits.global
    import chronicle.PostgresLifecycle
    import chronicle.storage.transfer.*
    import java.time.Instant
    import java.util.UUID
    import ponygirls.clickhouse.{Columns, Engines, Row, RuntimeInventory as Physical}
    ClickHouseFixture { fixture =>
      val engine = fixture.engine()
      val storage = started(fixture, engine)
      val epoch = UUID.randomUUID()
      val valid = ChronicleKinds.Seg.key(UUID.randomUUID(), epoch, 0)
      storage.writing(_.put(Row(ChronicleKinds.Seg.name, "z" + valid.tail, "", Columns.empty)))
      val native = new Physical(fixture.db.direct, fixture.db.name, Engines.Units)
      val target = TargetId(native.identity(), native.database, Backend.ClickHouse)
      val freeze = FreezeId(UUID.randomUUID())
      val hash = Digest.hash(Vector.empty)
      val header = Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value, Instant.EPOCH, Placement.Store, hash, hash, hash, hash)
      val current = native.current().get
      val at: ExportWitness.Target = ExportWitness.Target(Reservation(Frozen(FreezeRequest(freeze, target, Placement.Store), header), hash),
        NativeHead(target, current.sequence, utf8(current.id)))
      val failure = intercept[TransferFailure](engine.read(ClickHouseTransferArchiveImportRead.prepare(_, native, at, storage.limits)).unsafeRunSync())
      assertEquals((failure.code, failure.kind), (Refusal.InvalidRecord, Some(Kind.Origin)))
    }
  }

  private case class LegacyInput(source: FrozenMemory, records: Vector[Record], request: chronicle.api.IngestRequest,
    revision: RevisionId, origin: ArchiveOrigin)

  private def legacyInput(target: chronicle.storage.transfer.TargetId, text: String): LegacyInput = {
    import chronicle.{EpochWriter, Wire as ProductWire}
    import chronicle.api.{IngestReceipt, Message}
    import java.util.UUID
    val id = RevisionId(UUID.randomUUID(), 1)
    val origin = ArchiveOrigin.Legacy(id)
    val sample = revision(identity(), 0, List("m" -> text))
    val rawLimit = ClickHouseTransferArchiveProducts.measuredPopulation.originRecords
    val admitted = sample.files.head.content + "{}\n" * (rawLimit - 2)
    val sha = ProductWire.hash(admitted)
    val ask = sample.copy(digest = sha, files = List(sample.files.head.copy(content = admitted, sha256 = sha)))
    val sourceKey = Uploads.sourceKey(ask.source)
    val file = FileId(origin, 0)
    val raw = utf8(ask.files.head.content)
    val length = ValueRef(raw.size.toLong, Digest.hash(raw))
    val receipt = IngestReceipt(ask.requestId, id.session, id.revision, UUID.randomUUID())
    val records = authority ++ Vector(
      new Record.Source(id.session, "owner", sourceKey, id.revision, None, false),
      new Record.Revision(id, UUID.randomUUID(), origin, Some(length.sha256.hex), Value.SemanticJson(ProductWire.parse(EpochWriter.envelope(ask))), None, 1, 1),
      new Record.Origin(origin, id.session, None, 1, 0),
      new Record.Message(origin, 0, ask.messages.head.id, Value.SemanticJson(ProductWire.encode(Message.codecJson, ask.messages.head))),
      new Record.File(file, length), new Record.FileBlock(file, 0L, raw), new Record.RevisionFile(id, 0, file, ask.files.head.path, length),
      new Record.IngestReceipt("owner", sourceKey, ask.requestId, ProductWire.hash(ProductWire.canonical(ProductWire.encode(chronicle.api.IngestRequest.codecJson, ask))),
        Value.SemanticJson(ProductWire.encode(IngestReceipt.codecJson, receipt))))
    val source = new FrozenMemory(target, records)
    LegacyInput(source, records, ask, id, origin)
  }

  test("an unreadable message refuses the configured answer budget before reservation") {
    import chronicle.storage.transfer.*
    import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical}
    ClickHouseFixture { fixture =>
      // The registry family's census of 513 header rows starts only with an answer of 1,576,448 bytes or more, so
      // the cap stays above that; the message's value and fold together exceed the archive's row room at the cap.
      val cap = 2000000L
      val engineConfig = Engines.config(fixture.db, Engines.Units).copy(maxAnswerBytes = cap)
      val physical = new Physical(fixture.db.direct, fixture.db.name, Engines.Units)
      val target = TargetId(physical.identity(), fixture.db.name, Backend.ClickHouse)
      val LegacyInput(source, records, _, _, _) = legacyInput(target, "x" * (ClickHouseTransferArchiveValues.nativeRowRoom(cap) / 2 + 1024).toInt)
      val message = records.collectFirst { case row: Record.Message => key(row) }.get
      val r = source.reservation
      val open = ClickHouseTransferSliceOpen.resource(engineConfig, deployment, Placement.Store, digest, digest, digest, batches)
      val failure = run(open.use(_.preflight(r, source.manifest, source)).attempt).swap.toOption
      assertEquals(failure, Some(TransferFailure(Refusal.Limit, Some(Kind.Message), Some(rangeOf(message)))))
      assert(run(open.use(_.standing())).isInstanceOf[TargetStanding.Empty])
    }
  }

  test("reopening consumes a fresh staged archive segment and replays its final receipt") {
    import chronicle.{EpochWriter, Wire as ProductWire}
    import chronicle.api.Message
    import chronicle.storage.transfer.*
    import java.nio.charset.StandardCharsets.UTF_8
    import java.util.UUID
    import java.util.concurrent.atomic.AtomicReference
    import ponygirls.clickhouse.{Engines, RuntimeInventory as Physical, Wire, WireAnswer, WireLost, WireRequest}
    ClickHouseFixture { fixture =>
      val engineConfig = Engines.config(fixture.db, Engines.Units)
      val physical = new Physical(fixture.db.direct, fixture.db.name, Engines.Units)
      val target = TargetId(physical.identity(), fixture.db.name, Backend.ClickHouse)
      val LegacyInput(source, records, ask, id, origin) = legacyInput(target, "archive value")
      val arm = new AtomicReference("initial")
      def open(): ClickHouseTransfer = {
        val engine = fixture.over(inner => new Wire {
          def send(request: WireRequest): WireAnswer = {
            val sql = ClickHouseFixture.text(request)
            if (sql.startsWith(s"INSERT INTO ${ChronicleTables.Messages.name} ") && arm.compareAndSet("initial", "landed")) {
              inner.send(request)
              throw WireLost(WireLost.Reason.Connection)
            }
            if (sql.startsWith("INSERT INTO control ") && new String(request.body, UTF_8).contains("\"kind\":\"" + ChronicleKinds.Rev.name + "\"") &&
              arm.compareAndSet("landed", "named")) {
              inner.send(request)
              throw new java.io.IOException("test stop after naming")
            }
            inner.send(request)
          }
        })
        new ClickHouseTransfer(engine, physical, engineConfig, deployment, Placement.Store, digest, digest, digest, batches,
          Vector(new ClickHouseTransferArchiveImport(physical, engineConfig, batches)))
      }
      val initial = open()
      // A valid longer legacy file crosses the admitted raw-record ceiling before any reservation.
      val larger = ask.files.head.content + "{}\n"
      val overflow = ValueRef(utf8(larger).size.toLong, Digest.hash(utf8(larger)))
      val changed = ask.copy(digest = overflow.sha256.hex, files = List(ask.files.head.copy(content = larger, sha256 = overflow.sha256.hex)))
      val beyond = new FrozenMemory(target, records.map {
        case prev: Record.Revision => prev.copy(digest = Some(overflow.sha256.hex), envelope = Value.SemanticJson(ProductWire.parse(EpochWriter.envelope(changed))))
        case prev: Record.File => prev.copy(length = overflow)
        case prev: Record.FileBlock => prev.copy(bytes = utf8(larger))
        case prev: Record.RevisionFile => prev.copy(prefix = overflow)
        case prev: Record.IngestReceipt => prev.copy(digest = ProductWire.hash(ProductWire.canonical(ProductWire.encode(chronicle.api.IngestRequest.codecJson, changed))))
        case other => other
      })
      val rejected = refused(Refusal.Limit, Some(Kind.RevisionFile))(beyond.admit(initial))
      assertEquals(rejected.range, records.collectFirst { case f: Record.RevisionFile => rangeOf(key(f)) })
      assert(run(initial.standing()).isInstanceOf[TargetStanding.Empty])
      val r = source.reservation
      run(initial.reserve(source.admit(initial)))
      val begin = System.nanoTime()
      val copied = copyTo(initial, source, !_.phase.isInstanceOf[Phase.Copy])
      val stageEnd = System.nanoTime()
      def footprint = fixture.db.rows("SELECT sum(bytes_on_disk) AS bytes FROM system.parts WHERE active AND database = currentDatabase()").head.whole("bytes")
      val copyBytes = footprint
      refused(Refusal.Interrupted)(fill(initial, source, copied))
      val reopened = open()
      val at = run(reopened.journal(r))
      assertEquals(run(reopened.committed(r, at.sequence)), None)
      assertEquals(run(reopened.standing(Some(r.id))), TargetStanding.Reserved(r, at))
      refused(Refusal.Interrupted)(run(reopened.fill(r, at, batches)))
      val fresh = open()
      val installed = run(fresh.committed(r, at.sequence)).get
      assertEquals(run(fresh.fill(r, at, batches)), installed)
      fill(fresh, source, installed.next)
      val promotionEnd = System.nanoTime()
      val peak = copyBytes.max(footprint)
      run(fresh.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches)))
      val end = System.nanoTime()
      println(s"Archive reopen: ${records.count(r => ClickHouseTransferArchiveImport.kinds(r.kind))} rows; copy ${(stageEnd - begin) / 1e9}s; validate+promote with faults ${(promotionEnd - stageEnd) / 1e9}s; readback ${(end - promotionEnd) / 1e9}s; observed active bytes=$peak")
      val stages = fixture.db.rows(s"SELECT DISTINCT stage FROM ${ChronicleTables.Messages.name}").map(_.text("stage"))
      assertEquals(stages.size, 2)

      // Out-of-protocol damage after promotion: same message bytes count and fold, different chain.
      val altered = ask.messages.head.copy(text = ask.messages.head.text.capitalize)
      val payload = ProductWire.encode(Message.codecJson, altered)
      val replacement = ClickHouseTransferArchiveProducts.messageRow(new Record.Message(origin, 0, altered.id,
        Value.SemanticJson(payload)), payload, fixture.limits.stagedRowBytes, BlockBytes).row
      run(fixture.engine().write { view =>
        val privateEpoch = ClickHouseTransferArchiveImportPlan.epoch(origin)
        val key = ChronicleKinds.Seg.key(id.session, privateEpoch, 0)
        val segment = SegRow.value(view.get(ChronicleKinds.Seg.name, key).get)
        val edited = view.staging.open(ChronicleTables.Messages, "owner", id.session.toString)
        edited.insert(Vector(replacement))
        view.put(SegRow.row(segment.copy(stages = segment.stages.updated(0, view.record(edited)))))
      })
      refused(Refusal.InvalidBytes, Some(Kind.Revision))(run(fresh.exporting(batches)(ReadbackWitness.scan(source.manifest, _, batches))))
    }
  }

}
