package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.{EpochWriter, MessageChain, PostgresLifecycle, ResumableSha256, StorageFailure, StorageFailureClass, UploadFixtures, UploadPolicy, Uploads, Wire}
import chronicle.api.{IngestReceipt, Message, UploadOpen, UploadPhase, UploadState}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as Logical, Part as Component, Prefix as LogicalPrefix, *}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{AnswerTooLarge, Columns, Engines, Parameter, Row, RuntimeInventory, SnapshotQuery, SnapshotTable, UnitLimits, WireAnswer, WireRequest, Wire as NativeWire, WriteView}

final class ClickHouseTransferUploadsTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound
  import UploadFixtures.{Content as Data, declaration, part as uploadPart, pi, request, send}
  import ClickHouseUploadRows.*
  import ChronicleKinds.*

  private val owner = "a"
  private val question = UploadFixtures.header(3) ++ pi("q", "s", "user", "a question", 1)
  private val answer = pi("r", "q", "assistant", "an answer", 2)
  private val empty = Data(Nil, Nil)
  private val time = Instant.parse("2026-03-04T05:06:07.123456Z")
  private val certificate = Digest.hash(utf8("upload test witness"))
  import ClickHouseTransferUploadsChecks as check

  private def fixed(storage: ClickHouseStorage, fixture: ClickHouseFixture): ExportWitness.Target = {
    val inventory = new RuntimeInventory(fixture.db.direct, fixture.db.name, Engines.Units)
    val target = TargetId(inventory.identity(), fixture.db.name, Backend.ClickHouse)
    val freeze = FreezeId(UUID.randomUUID())
    val request = FreezeRequest(freeze, target, Placement.Store)
    val frozen = Frozen(request, Header(PostgresLifecycle.searchFillSchema._2, UUID.randomUUID(), freeze.value, time, Placement.Store,
      certificate, certificate, certificate, certificate))
    val commit = inventory.current().get
    assertEquals(storage.reading(_.head), commit.sequence)
    ExportWitness.Target(Reservation(frozen, certificate), NativeHead(target, commit.sequence, utf8(commit.id)))
  }
  private def proof(c: Data): LogicalPrefix = {
    val (messages, raw, records) = coordinates(c)
    val (bytes, fragments) = measures(c)
    LogicalPrefix(messages, records, raw, bytes, fragments, ResumableSha256().update(c.raw.getBytes(UTF_8)).state.toVector,
      Digest(MessageChain.extend(MessageChain.initial, c.messages).toVector), c.messages.flatMap(_.timestamp.map(Instant.parse)).maxOption)
  }
  private def specimen(a: StoredUpload, state: UploadState, declaration: UploadOpen, base: Data, accepted: Data,
    ended: Instant): (Record.TerminalUpload, check.Values) = {
    val values = check.Values(Wire.encode(UploadOpen.codecJson, Uploads.stored(declaration)), state.receipt.map(Wire.encode(IngestReceipt.codecJson, _)))
    val p = proof(base)
    val record: Record.TerminalUpload = Record.TerminalUpload(a.id, owner, Uploads.sourceKey(declaration.source), declaration.requestId, a.serial,
      a.source, a.epoch, state.append, Value.SemanticJson(values.declaration), Uploads.declarationDigest(Uploads.stored(declaration)),
      UploadBase(p.messageCount, p.rawBytes, p.recordCount, p.messageBytes, p.fragmentCount), proof(base ++ accepted), state.receivedParts,
      accepted.messages.map(_.recordIndex).maxOption.getOrElse(-1), Terminal.valueOf(state.phase.toString),
      values.receipt.map(Value.SemanticJson(_)), state.failure, ended.minusSeconds(1L), ended)
    record -> values
  }
  private def specimenPart(id: UUID, pos: Int, submitted: Data, prefix: Data): Record.UploadPart = {
    val (messages, raw, records) = coordinates(prefix)
    Record.UploadPart(id, pos, uploadPart(pos, submitted).sha256, messages, raw, records)
  }
  private def admit(view: WriteView, r: Record.TerminalUpload, values: check.Values, related: check.Dependencies, markers: Vector[Record.UploadPart]): Unit = {
    check.forgetCost(r, markers, view.unitLimits)
    val rows = terminalRows(r, values, related) ++ markers.map(terminalPartRow(r, _))
    check.cost(r, rows, view.unitLimits)
    rows.foreach(view.put)
  }
  private def refused(reason: Refusal, at: Key)(work: => Any): Unit = {
    val error = intercept[TransferFailure](work)
    assertEquals((error.code, error.kind, error.range), (reason, Some(at.kind), Some(rangeOf(at))))
  }
  private val noLinks = check.Dependencies(None, None, None)
  private def narrow(fixture: ClickHouseFixture): ClickHouseStorage = {
    val (engine, limits) = fixture.configured(_.copy(maxAnswerBytes = 24 * 1024))
    // The store was started by the writer; this handle tests point reads, not startup's inventory budget.
    fixture.storage(engine, config, limits)
  }
  private def canonical(storage: ClickHouseStorage, fixture: ClickHouseFixture, record: Record.TerminalUpload): Unit = {
    val at = fixed(storage, fixture)
    val got = storage.reading(ClickHouseTransferUploads.page(_, at, Logical.TerminalUpload, None, Bounds.Production))
    val exact = got.records.map(encode) == Vector(encode(record))
    assert(exact && got.next.isEmpty, "terminal proof differs from the accepted inputs and product receipt")
  }

  private def coordinates(c: Data): (Int, Long, Int) =
    (c.messages.size, c.raw.getBytes(UTF_8).length.toLong, c.lines.size)
  private def measures(c: Data): (Long, Long) = (
    c.messages.iterator.map(m => Wire.encode(Message.codecJson, m).noSpaces.getBytes(UTF_8).length.toLong).sum,
    c.messages.iterator.map(m => Math.ceilDiv(m.text.getBytes(UTF_8).length.toLong, EpochWriter.fragmentTextBytes.toLong)).sum)

  test("native upload and marker seeks order unsigned UUIDs and seek across deleted keys") { ClickHouseFixture { fixture =>
    val reads = Vector.newBuilder[Long]
    val census = Vector.newBuilder[(Long, Long)]
    val engine = fixture.over(inner => new NativeWire {
      def send(req: WireRequest): WireAnswer = {
        val answer = inner.send(req)
        if (Set(s"range of ${Upload.name}", s"range of ${Part.name}")(ClickHouseFixture.named(req)))
          for (text <- answer.summary; json <- io.circe.parser.parse(text).toOption; count <- json.hcursor.get[String]("read_rows").toOption)
            reads += count.toLong
        if (ClickHouseFixture.text(req).contains("FROM upload_locators")) {
          for (text <- answer.summary; json <- io.circe.parser.parse(text).toOption;
            rows <- json.hcursor.get[String]("read_rows").toOption; bytes <- json.hcursor.get[String]("read_bytes").toOption)
            census += ((rows.toLong, bytes.toLong))
        }
        answer
      }
    })
    val storage = started(fixture, engine)
    val groups = 4
    val perGroup = 8192
    val ids = Vector.tabulate(groups * perGroup)(i => new UUID(if (i < perGroup) Long.MaxValue else Long.MinValue, i.toLong))
    ids.grouped(perGroup).foreach { batch => storage.writing { view =>
      batch.foreach { id =>
        view.put(Row(Upload.name, Upload.key(id), "", Columns.empty))
        view.put(Row(Part.name, Part.key(id, 28), "", Columns.empty))
      }
    }}
    val gap = perGroup
    storage.writing { view =>
      view.delete(Upload.name, Upload.key(ids(gap)))
      view.delete(Part.name, Part.key(ids(gap), 28))
    }
    storage.reading { view =>
      def seek(i: Int, expected: Vector[UUID]): Unit = {
        val attempts = view.range(Upload.page()(Some(Upload.key(ids(i))), 1))
        val markers = view.range(Part.page()(Some(Part.key(ids(i), 28)), 1))
        assert(attempts.map(_.key) == expected.map(Upload.key(_)), "attempt seek disagrees with unsigned order")
        assert(markers.map(_.key) == expected.map(Part.key(_, 28)), "marker seek disagrees with unsigned order")
      }
      seek(perGroup - 2, ids.slice(perGroup - 1, perGroup))
      seek(perGroup - 1, ids.slice(perGroup + 1, perGroup + 2))
      seek(ids.size - 2, ids.takeRight(1))
      seek(ids.size - 1, Vector.empty)
    }
    val counts = reads.result()
    assertEquals(counts.size, 8)
    println(s"upload and marker native seek versions examined (early, gap, late, EOF): ${counts.mkString(",")}")
    def locator() = storage.reading { view => view.select(SnapshotQuery(
      "SELECT key FROM upload_locators WHERE key > {after:String} ORDER BY key LIMIT 1 SETTINGS max_rows_to_read = 262144",
      List(SnapshotTable("upload_locators", Upload.name, "")), List("after" -> Parameter.Text(Upload.key(ids(perGroup - 1))))))(_.text("key"))
    }
    val picked = locator()
    val ballast = "x" * 1024
    ids.grouped(perGroup).foreach { batch => storage.writing { view =>
      batch.foreach { id => if (id != ids(gap)) view.put(Row(Upload.name, Upload.key(id), ballast, Columns.empty)) }
    }}
    assert(locator() == picked, "widening only payload did not change the locator")
    val inspected = census.result()
    assertEquals(inspected.size, 2)
    println(s"key-only upload census (physical rows, bytes), before and after wide bodies: ${inspected.mkString(",")}")
  }}

  test("production-sized upload and part locators stay within measured fixed-prefix populations") { ClickHouseFixture { fixture =>
    final case class Cost(rows: Long, bytes: Long, nanos: Long)
    val out = Vector.newBuilder[Cost]
    val engine = fixture.over(inner => new NativeWire {
      def send(req: WireRequest): WireAnswer = {
        val begin = System.nanoTime()
        val reply = inner.send(req)
        if (ClickHouseFixture.text(req).contains("FROM upload_locators")) {
          for (text <- reply.summary; json <- io.circe.parser.parse(text).toOption;
            rows <- json.hcursor.get[String]("read_rows").toOption; bytes <- json.hcursor.get[String]("read_bytes").toOption)
            out += Cost(rows.toLong, bytes.toLong, System.nanoTime() - begin)
        }
        reply
      }
    })
    val storage = started(fixture, engine)
    val total = 80000
    val worst = 512
    val bins = 256
    val worstBins = 16
    val first = Vector.tabulate(worst * worstBins)(i => new UUID((i / worst).toLong << 56, i.toLong))
    val rest = Vector.tabulate(total - first.size)(i => new UUID((worstBins + i % (bins - worstBins)).toLong << 56, i.toLong))
    val keys = (first ++ rest).map(Upload.key(_)).sorted
    val markers = (first.map(Part.key(_, 0)) ++ first.map(Part.key(_, 1)) ++ rest.drop(first.size).map(Part.key(_, 0))).sorted
    val broad = "x" * 4096
    val compact = "x" * 256
    keys.grouped(4096).foreach(batch => storage.writing(view => batch.foreach(k => view.put(Row(Upload.name, k, broad, Columns.empty)))))
    markers.grouped(4096).foreach(batch => storage.writing(view => batch.foreach(k => view.put(Row(Part.name, k, compact, Columns.empty)))))
    def seeks(kind: Logical, held: Vector[String]): Unit = storage.reading { view =>
      val next = ClickHouseTransferUploads.locators(view, kind, None, 256)
      assert(next == held.take(256), "early prefix scan disagrees with sorted logical order")
      val late = ClickHouseTransferUploads.locators(view, kind, Some(held(held.size - 2)), 256)
      assert(late == held.takeRight(1), "late prefix scan omits a row")
      assert(ClickHouseTransferUploads.locators(view, kind, held.lastOption, 256).isEmpty)
    }
    seeks(Logical.TerminalUpload, keys)
    seeks(Logical.UploadPart, markers)
    val costs = out.result()
    assertEquals(costs.size, 6)
    assert(costs.forall(_.rows < 262144L))
    println(s"population $total per kind; early / late / EOF locator rows, bytes, ns: ${costs.mkString(",")}")
    def ranges(held: Vector[String]): Vector[RangeSummary] = held.groupBy(k => Integer.parseInt(k.take(2), 16)).toVector.sortBy(_._1)
      .map((range, group) => RangeSummary(range, group.size.toLong, group.size.toLong, certificate))
    for ((kind, held) <- List(Logical.TerminalUpload -> keys, Logical.UploadPart -> markers)) {
      val measured = ranges(held)
      check.census(kind, measured)
      val over = measured.last.copy(count = measured.last.count + 1L)
      val failure = intercept[TransferFailure](check.census(kind, measured.dropRight(1) :+ over))
      assertEquals((failure.code, failure.kind, failure.range), (Refusal.Limit, Some(kind), Some(over.range)))
    }
  }}

  test("the bound revision gives back a committed upload's SHA state and all five append base measures") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val src = identity()
    val initial = request(src, 0, question)
    val base = storage.ingest(owner, initial.copy(metadata = initial.metadata.copy(title = "w" * 8192)))
    val open = declaration(src, 1, question ++ answer, Some(question))
    val id = uploads.open(owner, open).uploadId
    send(uploads, owner, id, uploadPart(0, answer))
    val receipt = uploads.commit(owner, id)
    assertEquals(uploads.open(owner, open).receipt, Some(receipt))
    val prior = revisionOf(storage, base.sessionId, base.revision)
    val result = revisionOf(storage, receipt.sessionId, receipt.revision)
    val attempt = storage.reading(required(_, id))
    assertEquals((attempt.source, attempt.epoch, attempt.phase), (receipt.sessionId, result.epoch, UploadPhase.Committed))
    assertEquals(attempt.declaration, Uploads.stored(open))
    assertEquals((prior.messages, prior.files.head.bytes, prior.records), coordinates(question))
    assertEquals((prior.messageBytes, prior.fragments), measures(question))
    assertEquals((attempt.messageEnd, attempt.rawEnd, attempt.recordEnd.toInt), coordinates(question ++ answer))
    assertEquals((attempt.frontier.messageBytes, attempt.frontier.fragments), measures(question ++ answer))
    assertEquals(attempt.frontier.chain, Content.hex(MessageChain.extend(MessageChain.initial, (question ++ answer).messages)))
    assert(result.rawState.exists(state => Content.unhex(state).sameElements(ResumableSha256().update((question ++ answer).raw.getBytes(UTF_8)).state)),
      "the exact committed SHA state is on the bound revision")
    val observed = uploads.status(owner, id)
    val (spec, values) = specimen(attempt, observed, open, question, answer, Instant.ofEpochMilli(attempt.terminal.get))
    val record = spec.copy(expiresAt = Instant.ofEpochMilli(attempt.lease))
    val reading = narrow(fixture)
    intercept[AnswerTooLarge] {
      reading.reading(_.getAll(Vector(Rev.name -> Rev.key(base.sessionId, base.revision)), Nil))
    }
    canonical(reading, fixture, record)
    def cut(r: IngestReceipt, data: Data): check.Cut =
      check.Cut(owner, Uploads.sourceKey(src), RevisionId(r.sessionId, r.revision), attempt.epoch, open.rawPath, data.base.digest, proof(data))
    val linked = check.Dependencies(Some(cut(base, question)), Some(cut(receipt, question ++ answer)),
      Some(check.ReceiptBinding(owner, Uploads.sourceKey(src), open.requestId, Uploads.declarationDigest(open), receipt)))
    val sole = specimenPart(id, 0, answer, question ++ answer)
    assert(storage.reading(view => partsOf(view, required(view, id)).forall(_.ends.isEmpty)), "one released marker needs no cut of its own")
    storage.writing(view => admit(view, record, values, linked, Vector(sole)))
    val reopened = narrow(fixture)
    assert(reopened.reading(required(_, id)).history.exists(h => h.base.isEmpty && h.retained.isEmpty), "bound cuts, not copies on the attempt, supply the proof")
    canonical(reopened, fixture, record)
    val replay = reopened.uploadStore(UploadPolicy.production)
    assertEquals(replay.status(owner, id), observed)
    assertEquals(replay.open(owner, open), observed)
    assertEquals(replay.commit(owner, id), receipt)
    assert(storage.mutations.mutate(owner)(_.purge(receipt.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    assert(storage.reading(_.get(Rev.name, Rev.key(receipt.sessionId, receipt.revision))).isEmpty)
    assert(storage.reading(required(_, id)).frontier.rawState.isEmpty)
    assertEquals(uploads.open(owner, open).receipt, Some(receipt))
  }}

  test("after abort, sweep and purge the old append base and SHA state are gone, and the final frontier alone cannot distinguish marker ends") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val src = identity()
    val base = storage.ingest(owner, request(src, 0, question))
    val open = declaration(src, 1, question ++ answer, Some(question))
    def run(first: Data, second: Data) = {
      val id = uploads.open(owner, open).uploadId
      val middle = send(uploads, owner, id, uploadPart(0, first))
      val last = send(uploads, owner, id, uploadPart(1, second))
      val live = storage.reading(required(_, id))
      assert(live.frontier.rawState.exists(state => Content.unhex(state).sameElements(ResumableSha256().update((question ++ answer).raw.getBytes(UTF_8)).state)),
        "the accepted inputs fix the SHA state including its tail")
      assertEquals((middle.receivedRawBytes, middle.receivedMessages), (first.base.rawBytes, first.base.messageCount))
      assertEquals(last.receivedRawBytes, answer.base.rawBytes)
      val stopped = uploads.abort(owner, id)
      id -> stopped
    }
    val (left, first) = run(answer, empty)
    val (right, second) = run(empty, answer)
    assert(storage.mutations.mutate(owner)(_.purge(base.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    storage.maintenance.sweepUploads.unsafeRunSync()
    assert(storage.reading(_.get(Rev.name, Rev.key(base.sessionId, base.revision))).isEmpty)
    val (a, b) = storage.reading(view => required(view, left) -> required(view, right))
    assert(a.frontier.rawState.isEmpty && b.frontier.rawState.isEmpty)
    assertEquals((a.messageEnd, a.rawEnd, a.recordEnd), (b.messageEnd, b.rawEnd, b.recordEnd))
    assertEquals(a.declaration.base, b.declaration.base)
    storage.reading { view =>
      for (attempt <- List(a, b)) {
        val markers = partsOf(view, attempt)
        assertEquals(markers.map(_.ordinal), Vector(0, 1))
        assert(markers.forall(p => p.segment.isEmpty && p.lengths.isEmpty), "no retained segments give back the intermediate cut")
      }
    }
    assertEquals((uploads.status(owner, left), uploads.status(owner, right)), (first, second))
  }}

  test("terminal append history reopens with exact micros, purged base measures, distinct cuts and no writer") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val source = identity()
    val base = storage.ingest(owner, request(source, 0, question))
    val d = declaration(source, 1, question ++ answer, Some(question))
    val id = uploads.open(owner, d).uploadId
    send(uploads, owner, id, uploadPart(0, empty))
    send(uploads, owner, id, uploadPart(1, answer))
    val observed = uploads.abort(owner, id)
    assert(storage.mutations.mutate(owner)(_.purge(base.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    val a = storage.reading(required(_, id))
    val (record, values) = specimen(a, observed, d, question, answer, time)
    val markers = Vector(specimenPart(id, 0, empty, question), specimenPart(id, 1, answer, question ++ answer))
    storage.writing(view => admit(view, record, values, noLinks, markers))

    val reopened = started(fixture)
    val replay = reopened.uploadStore(UploadPolicy.production)
    assertEquals(replay.status(owner, id), observed)
    assertEquals(code(replay.status("b", id))._1, "not-found")
    assertEquals(replay.abort(owner, id), observed)
    assertEquals(code(replay.commit(owner, id))._1, "conflict")
    assertEquals(code(send(replay, owner, id, uploadPart(2, empty)))._1, "conflict")
    assert(reopened.reading(required(_, id)).frontier.rawState.isEmpty, "retained receipt is not a resumable frontier")

    val at = fixed(reopened, fixture)
    def page(kind: Logical, after: Option[Cursor] = None, bounds: Bounds = Bounds.Production): Page =
      reopened.reading(ClickHouseTransferUploads.page(_, at, kind, after, bounds))
    assert(page(Logical.TerminalUpload).records.map(encode) == Vector(encode(record)), "complete canonical kind-28 record changed")
    val bytes = encode(markers.head).length.toLong
    val one = page(Logical.UploadPart, bounds = Bounds(2, bytes))
    assert(one.records == markers.take(1) && one.next.nonEmpty, "only the first marker fits the page")
    val two = page(Logical.UploadPart, after = one.next)
    assert(two.records == markers.tail && two.next.isEmpty, "resume omits or repeats a marker")
    refused(Refusal.Limit, key(markers.head))(page(Logical.UploadPart, bounds = Bounds(2, bytes - 1L)))
    def checkAll(after: Option[Bytes]): Unit = reopened.reading(ClickHouseTransferUploads.checkProducts(_, at, after, Bounds(2, 4096L)))
      .foreach(p => checkAll(Some(p)))
    checkAll(None)
    val finalCursor = Cursor(Logical.UploadPart, at.snapshot, CursorPosition.Keyset(key(markers.last)))
    assert(page(Logical.UploadPart, Some(finalCursor)).records.isEmpty)
    reopened.writing(_.delete(Part.name, Part.key(id, 1)))
    assertEquals(replay.status(owner, id).lastPartSha256, None)
    assertEquals(intercept[TransferFailure](page(Logical.UploadPart, Some(finalCursor))).code, Refusal.TargetChanged)
    refused(Refusal.InvalidDensity, key(markers.head))(check.markers(record, markers.take(1)))
  }}

  test("microsecond cutoff forgets complete old histories but not equality or a competing intent") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val d = declaration(identity(), 0, empty, None)
    val old = uploads.open(owner, d).uploadId
    val state = uploads.abort(owner, old)
    storage.maintenance.sweepUploads.unsafeRunSync()
    val a = storage.reading(required(_, old))
    val competing = uploads.open(owner, d).uploadId
    val other = storage.reading(required(_, competing))
    val cutoffId = new UUID(0L, 3L)
    val laterId = new UUID(0L, 4L)
    val markers = Vector.tabulate(check.MaxMarkers)(i => specimenPart(old, i, empty, empty))
    storage.writing { view =>
      val stamp = view.stamp - Uploads.retention.toMillis
      val cutoff = Instant.ofEpochMilli(stamp)
      val (r, values) = specimen(a, state, d, empty, empty, cutoff.minusNanos(1000L))
      val dense = r.copy(parts = markers.size)
      val over = markers :+ specimenPart(old, markers.size, empty, empty)
      refused(Refusal.Limit, key(markers.head))(check.markers(dense.copy(parts = over.size), over))
      admit(view, dense, values, noLinks, markers)
      // Same server opening stamp controls both branches of the production sweep.
      val eq = r.copy(upload = cutoffId, attempt = other.serial + 1, terminal = Terminal.Expired,
        expiresAt = cutoff.minusSeconds(1L), terminalAt = cutoff)
      val later = r.copy(upload = laterId, attempt = other.serial + 2, terminal = Terminal.Failed,
        failure = Some("content-mismatch"), terminalAt = cutoff.plusNanos(1000L))
      admit(view, eq, values, noLinks, Vector.empty)
      admit(view, later, values, noLinks, Vector.empty)
      assert(ClickHouseUploadMaintenance.step(view))
      assert(!ClickHouseUploadMaintenance.step(view))
    }
    assertEquals(code(uploads.status(owner, old))._1, "not-found")
    assertEquals(uploads.status(owner, competing).phase, UploadPhase.Open)
    assertEquals(code(uploads.commit(owner, cutoffId))._1, "upload-expired")
    assertEquals(uploads.status(owner, laterId).failure, Some("content-mismatch"))
    assertEquals(code(uploads.commit(owner, laterId))._1, "conflict")
  }}

  test("a committed replay crosses an intent serial gap after purge without making an aborted neighbor a receipt") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val source = identity()
    val d = declaration(source, 0, question, None)
    val earlier = uploads.open(owner, d).uploadId
    val stopped = uploads.abort(owner, earlier)
    storage.maintenance.sweepUploads.unsafeRunSync()
    val current = uploads.open(owner, d).uploadId
    send(uploads, owner, current, uploadPart(0, question))
    val receipt = uploads.commit(owner, current)
    val settled = uploads.status(owner, current)
    val (a, b) = storage.reading(view => required(view, earlier) -> required(view, current))
    val (stoppedRecord, stoppedValues) = specimen(a, stopped, d, empty, empty, time)
    val (committedRecord, committedValues) = specimen(b, settled, d, empty, question, time)
    val marker = specimenPart(current, 0, question, question)
    val external = check.ReceiptBinding(owner, committedRecord.sourceKey, d.requestId, committedRecord.declarationDigest, receipt)
    val durable = noLinks.copy(ingest = Some(external))
    refused(Refusal.MissingLink, key(committedRecord))(terminalRows(committedRecord, committedValues,
      durable.copy(ingest = Some(external.copy(sourceKey = "another source")))))
    assert(storage.mutations.mutate(owner)(_.purge(receipt.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    val restored = committedRecord.copy(attempt = committedRecord.attempt + 2)
    storage.writing { view =>
      view.delete(Intent.name, intentKey(b))
      admit(view, stoppedRecord, stoppedValues, noLinks, Vector.empty)
      admit(view, restored, committedValues, durable, Vector(marker))
    }
    val reopened = started(fixture)
    val after = reopened.uploadStore(UploadPolicy.production)
    val before = reopened.reading(_.head)
    assertEquals(after.open(owner, d), settled)
    assertEquals(after.commit(owner, current), receipt)
    assertEquals(after.status(owner, earlier), stopped)
    assertEquals(code(after.open(owner, d.copy(rawBytes = d.rawBytes + 1L)))._1, "conflict")
    assertEquals(reopened.reading(_.head), before)
    val at = fixed(reopened, fixture)
    val page = reopened.reading(ClickHouseTransferUploads.page(_, at, Logical.TerminalUpload, None, Bounds.Production))
    val expected = Vector(stoppedRecord, restored).sortBy(key)(using keyOrder)
    assert(page.records.map(encode) == expected.map(encode), "exact terminal envelopes and optional receipts no longer match")

    val direct = declaration(identity(), 0, question, None)
    val abandoned = after.open(owner, direct).uploadId
    val observed = after.abort(owner, abandoned)
    reopened.maintenance.sweepUploads.unsafeRunSync()
    val (history, values) = specimen(reopened.reading(required(_, abandoned)), observed, direct, empty, empty, time)
    val ingest = request(direct.source, 0, question).copy(requestId = direct.requestId)
    val original = reopened.ingest(owner, ingest)
    reopened.writing(view => admit(view, history, values, noLinks, Vector.empty))
    assertEquals(code(after.open(owner, direct))._1, "conflict")
    assertEquals(reopened.ingest(owner, ingest), original)
    assertEquals(after.status(owner, abandoned), observed)
  }}

  test("reverse coverage refuses an orphan marker even when terminal upload paging starts at EOF") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val id = UUID.randomUUID()
    val p = specimenPart(id, 0, question, question)
    storage.writing(_.put(partRow(StoredUploadPart(id, 0, p.sha256, None, Vector.empty, Some(check.ends(p))))))
    val at = fixed(storage, fixture)
    assert(storage.reading(ClickHouseTransferUploads.page(_, at, Logical.TerminalUpload, None, Bounds.Production)).records.isEmpty)
    refused(Refusal.MissingLink, key(p))(storage.reading(ClickHouseTransferUploads.checkProducts(_, at, None, Bounds.Production)))
  }}

  test("a wide protected row cannot hide stage bindings behind sliced point reads") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val d = declaration(identity(), 0, question, None)
    val id = uploads.open(owner, d).uploadId
    send(uploads, owner, id, uploadPart(0, question))
    val observed = uploads.abort(owner, id)
    storage.maintenance.sweepUploads.unsafeRunSync()
    val (record, values) = specimen(storage.reading(required(_, id)), observed, d, empty, question, time)
    val rows = terminalRows(record, values, noLinks)
    val marker = terminalPartRow(record, specimenPart(id, 0, question, question))
    val wide = rows.head.copy(columns = rows.head.columns.copy(a1 = Vector("x" * 8192)))
    storage.writing { view => view.put(wide); rows.tail.foreach(view.put); view.put(marker) }
    val reopened = narrow(fixture)
    intercept[AnswerTooLarge](reopened.reading(_.getAll(Vector(Upload.name -> Upload.key(id)), Nil)))
    val failure = intercept[StorageFailure](reopened.uploadStore(UploadPolicy.production).status(owner, id))
    assertEquals(failure.state, Some("stored-row"))
    val at = fixed(reopened, fixture)
    refused(Refusal.InvalidRecord, key(record)) {
      reopened.reading(ClickHouseTransferUploads.page(_, at, Logical.TerminalUpload, None, Bounds.Production))
    }
  }}

  test("both inline fields are charged before decoding or reprinting") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val small = declaration(identity(), 0, empty, None)
    val d = small.copy(metadata = small.metadata.copy(title = "w" * 8192))
    val id = uploads.open(owner, d).uploadId
    val observed = uploads.abort(owner, id)
    val (record, values) = specimen(storage.reading(required(_, id)), observed, d, empty, empty, time)
    refused(Refusal.Limit, key(record))(check.charge(record))
    refused(Refusal.Limit, key(record))(terminalRows(record, values, noLinks))
    val smallJson = Wire.encode(UploadOpen.codecJson, small)
    val wideReceipt = io.circe.Json.obj("extra" -> io.circe.Json.fromString("w" * 8192))
    val excess: Record.TerminalUpload = record.copy(declaration = Value.SemanticJson(smallJson), receipt = Some(Value.SemanticJson(wideReceipt)))
    refused(Refusal.Limit, key(excess))(check.charge(excess))
    val invalidAfterCharge = io.circe.parser.parse("""{"unknown":1e1000000}""").toOption.get
    val expanded: Record.TerminalUpload = record.copy(declaration = Value.SemanticJson(invalidAfterCharge))
    refused(Refusal.Limit, key(expanded))(check.charge(expanded))
  }}

  test("even deleted private bindings consume the physical budget for the empty-family audit") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val keys = Vector.fill(8)(UploadBy.key(owner, UUID.randomUUID()))
    storage.writing(view => keys.foreach(k => view.put(Row(UploadBy.name, k, "", Columns.empty))))
    storage.writing(view => keys.foreach(k => view.delete(UploadBy.name, k)))
    val at = fixed(storage, fixture)
    assertEquals(storage.reading(ClickHouseTransferUploads.checkProducts(_, at, None, Bounds.Production)), None)
    val error = intercept[TransferFailure](storage.reading(ClickHouseTransferUploads.checkPrivateBindings(_, 1)))
    assertEquals((error.code, error.kind), (Refusal.Limit, Some(Logical.TerminalUpload)))
  }}

  test("a terminal append without accepted work derives every base measure after purge") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val src = identity()
    val base = storage.ingest(owner, request(src, 0, question))
    val open = declaration(src, 1, question ++ answer, Some(question))
    val id = uploads.open(owner, open).uploadId
    val observed = uploads.abort(owner, id)
    assert(storage.mutations.mutate(owner)(_.purge(base.sessionId)))
    storage.maintenance.deletePurged.unsafeRunSync()
    val (record, values) = specimen(storage.reading(required(_, id)), observed, open, question, empty, time)
    val brokenBase: Record.TerminalUpload = record.copy(base = record.base.copy(recordCount = record.base.recordCount - 1))
    refused(Refusal.InvalidRecord, key(record))(terminalRows(brokenBase, values, noLinks))
    storage.writing(view => admit(view, record, values, noLinks, Vector.empty))
    assert(storage.reading(required(_, id)).history.exists(_.base.isEmpty), "the unchanged frontier is already the base")
    val reopened = started(fixture)
    canonical(reopened, fixture, record)
    assertEquals(reopened.uploadStore(UploadPolicy.production).status(owner, id), observed)
  }}

  test("single empty markers discard their redundant cut at commit and at cleanup") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val d = declaration(identity(), 0, empty, None)
    val done = uploads.open(owner, d).uploadId
    send(uploads, owner, done, uploadPart(0, empty))
    uploads.commit(owner, done)
    val stopped = uploads.open(owner, declaration(identity(), 0, empty, None)).uploadId
    send(uploads, owner, stopped, uploadPart(0, empty))
    uploads.abort(owner, stopped)
    storage.maintenance.sweepUploads.unsafeRunSync()
    for (id <- Vector(done, stopped)) {
      val state = uploads.status(owner, id)
      assertEquals(state.lastPartSha256, Some(uploadPart(0, empty).sha256))
      assert(storage.reading(view => partsOf(view, required(view, id)).forall(_.ends.isEmpty)), "one empty terminal marker needs no cut of its own")
    }
  }}

  test("the isolated product forget charges exactly the observed dense deletion block") { ClickHouseFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploadStore(UploadPolicy.production)
    val d = declaration(identity(), 0, empty, None)
    val id = uploads.open(owner, d).uploadId
    val observed = uploads.abort(owner, id)
    storage.maintenance.sweepUploads.unsafeRunSync()
    val (plain, values) = storage.reading { view =>
      val older = Instant.ofEpochMilli(view.stamp - Uploads.retention.toMillis).minusSeconds(1L)
      specimen(required(view, id), observed, d, empty, empty, older)
    }
    val markers = Vector.tabulate(256)(i => specimenPart(id, i, empty, empty))
    val record: Record.TerminalUpload = plain.copy(parts = markers.size)
    def install(): Unit = storage.writing(view => admit(view, record, values, noLinks, markers))
    install()
    val begin = System.nanoTime()
    assert(storage.writing(ClickHouseUploadMaintenance.step))
    val elapsed = (System.nanoTime() - begin).toDouble / 1e9
    assertEquals(code(uploads.status(owner, id))._1, "not-found")

    val at = new RuntimeInventory(fixture.db.direct, fixture.db.name, Engines.Units).current().get.sequence
    // Observe the actual native versions, not an expected deletion list supplied by the estimator.
    val block = fixture.db.rows(s"SELECT count() AS versions, countIf(deleted = 1) AS deletes, " +
      s"sum(${Measure.HeaderBytes} + if(kind = 'commit', 0, length(kind) + length(key))) AS charged FROM control WHERE seq = $at").head
    val rows = block.whole("versions")
    val bytes = block.whole("charged")
    assertEquals(block.whole("deletes"), rows - 1L)
    assertEquals(check.forgetCost(record, markers, Engines.Units), (rows, bytes))
    println(f"isolated upload forget: $rows%d versions, $bytes%d charged bytes, ${markers.size / elapsed}%.0f markers/s")

    def handle(limits: UnitLimits): ClickHouseStorage = {
      val handle = started(fixture, fixture.engine(limits))
      handle.writing(view => view.put(view.get(Layout.name, LayoutKey).get))
      handle
    }
    val exact = Engines.Units.copy(rows = rows.toInt, bytes = bytes)
    install()
    for (limits <- Vector(exact.copy(rows = rows.toInt - 1), exact.copy(bytes = bytes - 1L))) {
      refused(Refusal.Limit, key(record))(check.forgetCost(record, markers, limits))
      val tight = handle(limits)
      val previous = tight.reading(_.head)
      val error = intercept[Throwable](tight.writing(ClickHouseUploadMaintenance.step))
      assertEquals(StorageFailure.classOf(error), Some(StorageFailureClass.UnitTooLarge))
      assertEquals(tight.reading(_.head), previous)
      assertEquals(tight.reading(view => partsOf(view, required(view, id)).size), markers.size)
    }
    assert(handle(exact).writing(ClickHouseUploadMaintenance.step))
    assertEquals(code(uploads.status(owner, id))._1, "not-found")
  }}
}
