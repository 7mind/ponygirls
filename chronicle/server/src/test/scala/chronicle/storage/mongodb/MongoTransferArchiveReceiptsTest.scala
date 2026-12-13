package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.{Wire as ProductWire, *}
import chronicle.api.{IngestReceipt, Message, UploadOpen, UploadPhase}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*

import io.circe.{Json, parser}
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.mongodb.Doc

private[mongodb] object MongoTransferArchiveReceiptsCases {
  import MongoTransferArchiveReceiptsAdmission as Admission
  import UploadFixtures.{Content as Data}

  val empty: Data = Data(Nil, Nil)
  val first: Data = Data(List("{}"), List(Message("m0", None, "user", "base", None, 0)))
  val additional: Data = Data(List("{}"), List(Message("m1", None, "assistant", "accepted", Some("2026-03-04T05:06:07.123456789Z"), 1)))
  val expires: Instant = Instant.parse("2026-03-04T05:06:07.123456Z")
  val ended: Instant = expires.plusNanos(1000L)
  val none: Admission.Related = Admission.Related(None, None, None)
  def prefix(data: Data): Prefix = {
    val bytes = data.raw.getBytes(UTF_8)
    val messages = data.messages.map(m => m.copy(text = SnapshotProjection.text(m.text)))
    Prefix(messages.size, UploadValidation.recordLines(data.raw).size, bytes.length.toLong,
      messages.iterator.map(m => ProductWire.encode(Message.codecJson, m).noSpaces.getBytes(UTF_8).length.toLong).sum,
      messages.iterator.map(m => Math.ceilDiv(m.text.getBytes(UTF_8).length, EpochWriter.fragmentTextBytes).toLong).sum,
      ResumableSha256().update(bytes).state.toVector, Digest(MessageChain.extend(MessageChain.initial, messages).toVector),
      messages.flatMap(_.timestamp.map(Instant.parse)).maxOption)
  }
  def wire(json: Json): Value = {
    val bytes = canonicalJson(json)
    if (bytes.size <= BlockBytes) Value.SemanticJson(json)
    else Value.Blocked(ValueForm.SemanticJson, ValueRef(bytes.size.toLong, Digest.hash(bytes)))
  }
  def terminal(open: UploadOpen, base: Data, accepted: Data, phase: Terminal, parts: Int,
    upload: UUID = UUID.randomUUID(), session: UUID = UUID.randomUUID(), result: Option[IngestReceipt] = None,
    failure: Option[String] = None, time: Instant = ended): (Record.TerminalUpload, Admission.Values) = {
    val declaration = Uploads.stored(open)
    val values = Admission.Values(ProductWire.encode(UploadOpen.codecJson, declaration), result.map(ProductWire.encode(IngestReceipt.codecJson, _)))
    val b = prefix(base)
    val e = prefix(base ++ accepted)
    Record.TerminalUpload(upload, "a", Uploads.sourceKey(open.source), open.requestId, 1, session, UUID.randomUUID(), open.base.nonEmpty,
      wire(values.declaration), Uploads.declarationDigest(declaration), UploadBase(b.messageCount, b.rawBytes, b.recordCount, b.messageBytes, b.fragmentCount), e,
      parts, accepted.messages.map(_.recordIndex).maxOption.getOrElse(-1), phase, values.receipt.map(wire), failure, expires, time) -> values
  }
  def marker(id: UUID, ordinal: Int, submitted: Data, whole: Data): Record.UploadPart = {
    val p = prefix(whole)
    Record.UploadPart(id, ordinal, UploadFixtures.part(ordinal, submitted).sha256, p.messageCount, p.rawBytes, p.recordCount)
  }
  def preparation(storage: MongoStorage, at: ExportWitness.Target): MongoTransferArchiveReceipts = {
    val c = new MongoTransferArchiveReceipts.Census(at)
    while (storage.reading(c.step(_, at))) ()
    new MongoTransferArchiveReceipts(c.finish())
  }
  def records(storage: MongoStorage, at: ExportWitness.Target, view: MongoTransferArchiveReceipts, kind: Kind, bounds: Bounds): Vector[Record] = {
    val found = Vector.newBuilder[Record]
    var after = Option.empty[Cursor]
    var next = true
    while (next) {
      val p = storage.reading(view.page(_, at, kind, after, bounds))
      found ++= p.records
      after = p.next.map(c => decodeCursor(encodeCursor(c)))
      next = after.nonEmpty
    }
    found.result()
  }
}

final class MongoTransferArchiveReceiptsTest extends munit.FunSuite with MongoContentFixtures {
  import MongoTransferArchiveContentCases.witness
  import MongoTransferArchiveReceiptsAdmission as Admission
  import MongoTransferArchiveReceiptsCases.*
  import UploadFixtures.{Content as Data, declaration, part, request, send, source}

  private def refusal(row: Record, expected: Refusal)(work: => Any): Unit = {
    val failure = intercept[TransferFailure](work)
    assertEquals((failure.code, failure.kind, failure.range), (expected, Some(row.kind), Some(rangeOf(key(row)))))
  }
  private def refusalOf(work: => Any): Option[(Refusal, Option[Kind], Option[Int])] =
    try { work; None } catch { case f: TransferFailure => Some((f.code, f.kind, f.range)) }
  private def refused(row: Record, code: Refusal) = Some((code, Some(row.kind), Some(rangeOf(key(row)))))
  private val one = Bounds(1, Bounds.Production.bytes)
  private def nativeSource(storage: MongoStorage, owner: String, key: String): StoredSource = storage.reading(Sources.keyed(_, owner, key)).get
  private def nativeReceipt(owner: String, sourceKey: String, digest: String, result: IngestReceipt): Record.IngestReceipt =
    Record.IngestReceipt(owner, sourceKey, result.requestId, digest, wire(ProductWire.encode(IngestReceipt.codecJson, result)))
  private def observe(storage: MongoStorage, kind: Kind): Vector[Bytes] = {
    val at = witness(storage, "observe receipts")
    records(storage, at, preparation(storage, at), kind, one).map(encode)
  }

  test("a direct receipt beside an aborted intent and a committed upload both replay after purge") { MongoFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploads(config, UploadPolicy.production)
    val src = source()
    val abandoned = declaration(src, 0, first, None)
    val aborted = uploads.open("a", abandoned).uploadId
    uploads.abort("a", aborted)
    val direct = request(src, 0, first).copy(requestId = abandoned.requestId)
    val receipt = storage.ingest("a", direct)
    val accepted = declaration(source(), 0, first, None)
    val committed = uploads.open("a", accepted).uploadId
    val input = part(0, first)
    send(uploads, "a", committed, input)
    val answer = uploads.commit("a", committed)
    Vector(receipt, answer).foreach(r => MongoAccountHooks.purge(storage, r.sessionId))
    storage.maintenance.deletePurged.unsafeRunSync()
    storage.maintenance.sweepUploads.unsafeRunSync()

    assertEquals(storage.ingest("a", direct), receipt)
    assertEquals(intercept[DomainError](storage.ingest("a", direct.copy(expectedRevision = 1))).code, "conflict")
    assertEquals(intercept[DomainError](uploads.open("a", abandoned)).code, "conflict")
    assertEquals(uploads.commit("a", committed), answer)
    assertEquals(uploads.open("a", accepted).lastPartSha256, Some(input.sha256))
    assert(fixture.db.rows(UploadRows.parts.name).isEmpty)
    assert(fixture.db.rows(Revisions.collection.name).isEmpty)

    val srcKey = Uploads.sourceKey(src)
    val directJson = ProductWire.encode(IngestReceipt.codecJson, receipt)
    val intentDigest = ProductWire.hash(ProductWire.canonical(ProductWire.encode(chronicle.api.IngestRequest.codecJson, direct)))
    val directRow = nativeReceipt("a", srcKey, intentDigest, receipt)
    val (terminalRow, supplied) = terminal(accepted, empty, first, Terminal.Committed, 1, committed, answer.sessionId, Some(answer))
    val digest = Uploads.declarationDigest(Uploads.stored(accepted))
    val uploadRow = nativeReceipt("a", terminalRow.sourceKey, digest, answer)
    val link = Admission.Binding("a", terminalRow.sourceKey, digest, answer)
    val a = Admission.terminal(terminalRow, supplied, none.copy(ingest = Some(link)))
    val p = marker(committed, 0, first, first)
    val restoredDirect = Admission.receipt(directRow, directJson, nativeSource(storage, "a", srcKey), None)
    val restoredUpload = Admission.receipt(uploadRow, supplied.receipt.get, nativeSource(storage, "a", terminalRow.sourceKey), Some(a))
    refusal(uploadRow, Refusal.MissingLink) {
      Admission.receipt(uploadRow, supplied.receipt.get, nativeSource(storage, "a", terminalRow.sourceKey), Some(a.copy(source = receipt.sessionId)))
    }
    storage.writing { unit =>
      UploadRows.attempts.in(unit).delete(committed.toString)
      UploadRows.insertTerminal(unit, a)
      UploadRows.insertTerminalPart(unit, a, Admission.marker(a, p))
      Receipts.collection.in(unit).put(Receipts.document(restoredDirect))
      Receipts.collection.in(unit).put(Receipts.document(restoredUpload))
    }
    val reopened = beside(fixture)
    assertEquals(reopened.ingest("a", direct), receipt)
    assertEquals(reopened.uploads(config, UploadPolicy.production).open("a", accepted).lastPartSha256, Some(input.sha256))
    assertEquals(reopened.uploads(config, UploadPolicy.production).commit("a", committed), answer)
    assertEquals(observe(reopened, Kind.IngestReceipt), Vector(directRow, uploadRow).sortBy(key)(using keyOrder).map(encode))
  }}

  test("a PostgreSQL append marker's absolute ends survive purge; a sparse replacement keeps its unpublished epoch and failure") { MongoFixture { fixture =>
    val storage = started(fixture)
    val src = source()
    val r = storage.ingest("a", request(src, 0, first))
    val open = declaration(src, 1, first ++ additional, Some(first))
    val (append, apValues) = terminal(open, first, additional, Terminal.Aborted, 1,
      upload = UUID.fromString("80000000-0000-0000-0000-000000000000"), session = r.sessionId)
    val appendMarker = marker(append.upload, 0, additional, first ++ additional)
    assertEquals((appendMarker.messageEnd, appendMarker.rawEnd, appendMarker.recordEnd), (2, 6L, 2))
    val (replacement, reValues) = terminal(declaration(source(), 0, empty, None), empty, first ++ additional, Terminal.Failed,
      11, upload = UUID.fromString("00000000-0000-0000-0000-000000000001"), failure = Some("content-mismatch"))
    val reStart = marker(replacement.upload, 2, first, first)
    val reLast = marker(replacement.upload, 10, additional, first ++ additional)
    val (expired, exValues) = terminal(declaration(source(), 0, empty, None), empty, empty, Terminal.Expired, 0)
    val linked = Admission.Cut("a", append.sourceKey, RevisionId(r.sessionId, r.revision), append.epoch, open.rawPath,
      open.base.get.digest, prefix(first))
    val relation = none.copy(base = Some(linked))
    val a = Admission.terminal(append, apValues, relation)
    refusal(append, Refusal.MissingLink)(Admission.terminal(append, apValues, relation.copy(base = Some(linked.copy(epoch = UUID.randomUUID())))))
    val b = Admission.terminal(replacement, reValues, none)
    val c = Admission.terminal(expired, exValues, none)
    Admission.markers(b, Vector(reStart, reLast).iterator)
    refusal(appendMarker, Refusal.InvalidRecord)(Admission.marker(a, appendMarker.copy(messageEnd = 0)))
    val decreasing: Record.UploadPart = reStart.copy(position = 3, messageEnd = 0, rawEnd = 0, recordEnd = 0)
    refusal(decreasing, Refusal.InvalidRecord)(Admission.markers(b, Vector(reStart, decreasing).iterator))
    val zeroBase = expired.copy(base = expired.base.copy(recordCount = 1))
    refusal(zeroBase, Refusal.InvalidRecord)(Admission.terminal(zeroBase, exValues, none))
    val otherSuffix = append.copy(end = append.end.copy(rawState = append.end.rawState.dropRight(1)))
    refusal(otherSuffix, Refusal.InvalidBytes)(Admission.terminal(otherSuffix, apValues, none))

    storage.writing { unit =>
      Vector(a, b, c).foreach(UploadRows.insertTerminal(unit, _))
      UploadRows.insertTerminalPart(unit, a, Admission.marker(a, appendMarker))
      Vector(reStart, reLast).foreach(p => UploadRows.insertTerminalPart(unit, b, Admission.marker(b, p)))
    }
    MongoAccountHooks.purge(storage, r.sessionId)
    storage.maintenance.deletePurged.unsafeRunSync()
    assert(fixture.db.rows(Revisions.collection.name).isEmpty)
    assert(fixture.db.rows(UploadRows.bytes.collection.name).isEmpty)
    val reopened = beside(fixture)
    assertEquals(observe(reopened, Kind.TerminalUpload), Vector(append, replacement, expired).sortBy(key)(using keyOrder).map(encode))
    assertEquals(observe(reopened, Kind.UploadPart), Vector(appendMarker, reStart, reLast).sortBy(key)(using keyOrder).map(encode))
    val uploads = reopened.uploads(config, UploadPolicy.production)
    val status = uploads.status("a", append.upload)
    assertEquals((status.append, status.receivedMessages, status.receivedRawBytes, status.lastPartSha256), (true, 1, 3L, Some(appendMarker.sha256)))
    assertEquals(intercept[DomainError](send(uploads, "a", append.upload, part(0, additional))).code, "conflict")
    assertEquals(uploads.status("a", replacement.upload).failure, Some("content-mismatch"))
  }}

  test("a byte-shortened receipt page seeks by unsigned key on reopen and rejects a moved head, including EOF") { MongoFixture { fixture =>
    val storage = started(fixture)
    val ids = List(UUID.fromString("00000000-0000-0000-0000-000000000001"), UUID.fromString("80000000-0000-0000-0000-000000000000"))
    val src = source()
    val reqs = ids.zipWithIndex.map((id, i) => request(src, i, first).copy(requestId = id))
    val expected = reqs.map { r =>
      val actual = storage.ingest("a", r)
      nativeReceipt("a", Uploads.sourceKey(src), ProductWire.hash(ProductWire.canonical(ProductWire.encode(chronicle.api.IngestRequest.codecJson, r))), actual)
    }
    val other = source()
    val inactive = StoredSource(UUID.randomUUID(), "a", Uploads.sourceKey(other), 1, true, "", None, None)
    storage.writing(Sources.insert(_, inactive))
    val at = witness(storage, "byte-shortened")
    val view = preparation(storage, at)
    assertEquals(Admission.chargePlan(expected.iterator, view.plan.chargedBytes), view.plan.chargedBytes)
    refusal(expected.head, Refusal.Limit)(Admission.chargePlan(expected.iterator, view.plan.chargedBytes - 1L))
    val atCapacity = new MongoTransferArchiveReceipts.Census(at, view.plan.chargedBytes)
    assert(!storage.reading(atCapacity.step(_, at)))
    val tooNarrow = new MongoTransferArchiveReceipts.Census(at, view.plan.chargedBytes - 1L)
    refusal(expected.head, Refusal.Limit)(storage.reading(tooNarrow.step(_, at)))
    val bound = Bounds(2, expected.map(encode(_).size.toLong).max)
    val p = storage.reading(view.page(_, at, Kind.IngestReceipt, None, bound))
    assertEquals(p.records.map(encode), Vector(encode(expected.head)))
    val continuation = p.next.map(c => decodeCursor(encodeCursor(c)))
    val reopened = beside(fixture)
    val reopenedView = new MongoTransferArchiveReceipts(view.plan)
    val q = reopened.reading(reopenedView.page(_, at, Kind.IngestReceipt, continuation, bound))
    assertEquals(q.records.map(encode), Vector(encode(expected.last)))
    val eof = Some(Cursor(Kind.IngestReceipt, at.snapshot, CursorPosition.Keyset(key(expected.last))))
    val (empty, work) = reopened.reading(reopenedView.pageMeasured(_, at, Kind.IngestReceipt, eof, bound))
    assert(empty.records.isEmpty && empty.next.isEmpty && work.rows == 0L)
    val foreign = eof.map(_.copy(snapshot = Digest.hash(utf8("wrong witness"))))
    assertEquals(intercept[TransferFailure](reopened.reading(reopenedView.page(_, at, Kind.IngestReceipt, foreign, bound))).code, Refusal.InvalidCursor)
    reopened.writing(unit => Sources.collection.in(unit).delete(inactive.id.toString))
    assertEquals(intercept[TransferFailure](reopened.reading(reopenedView.page(_, at, Kind.IngestReceipt, eof, bound))).code, Refusal.TargetChanged)
    assertEquals(intercept[TransferFailure](reopened.reading(reopenedView.page(_, at, Kind.UploadPart, None, bound))).code, Refusal.TargetChanged)
  }}

  test("receipts order by UTF-8 owner before native key, and the independent reverse sweep closes every address") { MongoFixture { fixture =>
    val low = "\ue000"
    val high = new String(Character.toChars(0x10000))
    val owners = List((high, "upper"), (low, "lower"))
    val configWithOwners = config.copy(users = config.users ++ owners.map((id, login) => config.users.head.copy(id = id, login = login)))
    val storage = started(fixture, of = configWithOwners)
    val expected = List(high, low, low).map { owner =>
      val r = request(source(), 0, first)
      val actual = storage.ingest(owner, r)
      nativeReceipt(owner, Uploads.sourceKey(r.source), ProductWire.hash(ProductWire.canonical(ProductWire.encode(chronicle.api.IngestRequest.codecJson, r))), actual)
    }
    val at = witness(storage, "UTF-8 owner order")
    val view = preparation(storage, at)
    val got = records(storage, at, view, Kind.IngestReceipt, one)
    assertEquals(got.collect { case r: Record.IngestReceipt => r.owner }, Vector(low, low, high))
    assertEquals(got.map(encode), expected.toVector.sortBy(key)(using keyOrder).map(encode))
    val visited = expected.foldLeft(Option.empty[Bytes]) { (after, _) =>
      val next = storage.reading(view.checkProducts(_, at, after, one))
      assert(next.nonEmpty && next != after)
      next
    }
    assertEquals(storage.reading(view.checkProducts(_, at, visited, one)), None)
  }}

  test("reverse coverage refuses an orphan and an incorrectly rebound committed receipt, not just changed counts") { MongoFixture { fixture =>
    val storage = started(fixture)
    val r = request(source(), 0, first)
    val accepted = storage.ingest("a", r)
    val doc = storage.reading(Receipts.get(_, accepted.sessionId, accepted.requestId)).get
    val foreign = doc.copy(receipt = doc.receipt.copy(sessionId = UUID.randomUUID()))
    storage.writing { unit =>
      Receipts.collection.in(unit).delete(Receipts.key(accepted.sessionId, accepted.requestId))
      Receipts.insert(unit, foreign)
    }
    val orphan = witness(storage, "orphan")
    assertEquals(intercept[TransferFailure](preparation(storage, orphan)).code, Refusal.MissingLink)
    storage.writing { unit =>
      Receipts.collection.in(unit).delete(Receipts.key(foreign.receipt.sessionId, foreign.receipt.requestId))
      Receipts.insert(unit, doc)
    }
    val uploads = storage.uploads(config, UploadPolicy.production)
    val d = declaration(source(), 0, first, None)
    val id = uploads.open("a", d).uploadId
    send(uploads, "a", id, part(0, first))
    val committed = uploads.commit("a", id)
    val (r2, values) = terminal(d, empty, first, Terminal.Committed, 1, id, committed.sessionId, Some(committed))
    val related = none.copy(ingest = Some(Admission.Binding("a", r2.sourceKey, r2.declarationDigest, committed)))
    val a = Admission.terminal(r2, values, related)
    storage.writing { unit =>
      UploadRows.attempts.in(unit).delete(id.toString)
      UploadRows.insertTerminal(unit, a)
      val old = Receipts.get(unit, committed.sessionId, committed.requestId).get
      Receipts.collection.in(unit).put(Receipts.document(old.copy(receipt = committed.copy(jobId = UUID.randomUUID()))))
    }
    val at = witness(storage, "substituted job")
    val view = preparation(storage, at)
    val expected = nativeReceipt("a", r2.sourceKey, r2.declarationDigest, committed)
    refusal(expected, Refusal.MissingLink)(storage.reading(view.checkProducts(_, at, None, Bounds.Production)))
  }}

  test("terminal block windows are derived from exact product data and bound to the typed parent and field") { MongoFixture { fixture =>
    val storage = started(fixture)
    val original = declaration(source(), 0, empty, None)
    // Before Q575 the direct upload writer bounded title and several other fields, but not model.
    val historical = original.copy(metadata = original.metadata.copy(model = Some("\u0001" * (BlockBytes / 6 + 8))))
    val (a, v) = terminal(historical, empty, empty, Terminal.Aborted, 0)
    val (b, bv) = terminal(declaration(source(), 0, empty, None), empty, empty, Terminal.Aborted, 0)
    storage.writing { unit =>
      UploadRows.insertTerminal(unit, Admission.terminal(a, v, none))
      UploadRows.insertTerminal(unit, Admission.terminal(b, bv, none))
    }
    val at = witness(storage, "blocked historical declaration")
    val view = preparation(storage, at)
    val data = canonicalJson(v.declaration)
    val block = ImportClosure.obligations(at.reservation.binding, a).head
    val blocks = Vector(0L, BlockBytes.toLong).flatMap(offset => storage.reading(view.productBlock(_, at, block, offset)))
    assertEquals(blocks, data)
    refusal(b, Refusal.InvalidBytes)(storage.reading(view.productBlock(_, at, block.copy(parent = key(b)), 0L)))
    refusal(a, Refusal.MissingLink)(storage.reading(view.productBlock(_, at, block.copy(field = ValueField.Receipt), 0L)))
    refusal(a, Refusal.InvalidBytes)(storage.reading(view.productBlock(_, at, block.copy(binding = Digest.hash(Vector.empty)), 0L)))
    assertEquals(records(storage, at, view, Kind.TerminalUpload, one).map(encode), Vector(a, b).sortBy(key)(using keyOrder).map(encode))
  }}

  test("cost refusal uses the actual attempt document; marker and decimal bounds refuse without an admitted prefix") { MongoFixture { fixture =>
    val (r, v) = terminal(declaration(source(), 0, empty, None), empty, empty, Terminal.Aborted, Admission.MaxMarkers + 1)
    val a = Admission.terminal(r, v, none)
    val doc = UploadRows.terminalDocument(a)
    val storage = started(fixture)
    storage.writing(UploadRows.insertTerminal(_, a))
    val actual = storage.reading { unit =>
      val sizes = UploadRows.attempts.in(unit).aggregate(Seq(Doc("$project" -> Doc("bytes" -> Doc("$bsonSize" -> Doc.text("$$ROOT"))))), None)
      sizes.head.getInt32("bytes").getValue.toLong
    }
    val roomy = ContentLimits.production.copy(unitBytes = actual)
    val unit = UnitBounds(1, UploadRows.attempts.entries.toInt)
    assertEquals(Admission.cost(r, UploadRows.attempts, doc, unit, roomy).bsonBytes, actual)
    refusal(r, Refusal.Limit)(Admission.cost(r, UploadRows.attempts, doc, unit, roomy.copy(unitBytes = actual - 1L)))
    def p(i: Int) = marker(r.upload, i, empty, empty)
    Admission.markers(a, Iterator.range(0, Admission.MaxMarkers).map(p))
    refusal(p(Admission.MaxMarkers), Refusal.Limit)(Admission.markers(a, Iterator.range(0, Admission.MaxMarkers + 1).map(p)))
    def decimal(extra: Int) = parser.parse("0." + "0" * extra).toOption.get
    val wrong = r.copy(declaration = Value.SemanticJson(decimal(4095)))
    refusal(wrong, Refusal.Limit)(Admission.terminal(wrong, v, none))
    val at = r.copy(declaration = Value.SemanticJson(decimal(4094)))
    refusal(at, Refusal.InvalidBytes)(Admission.terminal(at, v, none))
    val ref = ValueRef(Admission.limits.valueBytes, Digest.hash(Vector.empty))
    Admission.charge(r.copy(declaration = Value.Blocked(ValueForm.SemanticJson, ref)))
    val oversized = r.copy(declaration = Value.Blocked(ValueForm.SemanticJson, ref.copy(length = ref.length + 1L)))
    refusal(oversized, Refusal.Limit)(Admission.charge(oversized))
  }}

  test("changing only a retained attempt's indexed request is refused by paging and reverse coverage") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (r, v) = terminal(declaration(source(), 0, empty, None), empty, empty, Terminal.Aborted, 0)
    val a = Admission.terminal(r, v, none)
    storage.writing { unit =>
      UploadRows.insertTerminal(unit, a)
      val row = UploadRows.attempts.in(unit).get(a.id.toString).get
      row.put("request", Doc.text(UUID.randomUUID().toString))
      UploadRows.attempts.in(unit).put(row)
    }
    val at = witness(storage, "substituted indexed request")
    val view = preparation(storage, at)
    val page = refusalOf(storage.reading(view.page(_, at, Kind.TerminalUpload, None, one)))
    val reverse = refusalOf(storage.reading(view.checkProducts(_, at, None, one)))
    assertEquals((page, reverse), (refused(r, Refusal.InvalidRecord), refused(r, Refusal.InvalidRecord)))
  }}

  test("an unchanged append frontier must match the declared base even after the base is purged") {
    val open = declaration(source(), 1, first ++ additional, Some(first))
    val (r, v) = terminal(open, first, empty, Terminal.Aborted, 0)
    Admission.terminal(r, v, none)
    val otherState = prefix(first.copy(lines = List("[]"))).rawState
    val raw = r.copy(end = r.end.copy(rawState = otherState))
    val chain = r.copy(end = r.end.copy(messageChain = Digest(MessageChain.initial.toVector)))
    assertEquals((refusalOf(Admission.terminal(raw, v, none)), refusalOf(Admission.terminal(chain, v, none))),
      (refused(r, Refusal.InvalidBytes), refused(r, Refusal.InvalidRecord)))
  }

  test("a marker cannot advance records at an unchanged raw offset, including across a gap") { MongoFixture { fixture =>
    val storage = started(fixture)
    val line = Data(List("{}"), Nil)
    val (short, sv) = terminal(declaration(source(), 0, line, None), empty, line, Terminal.Aborted, 2)
    val a = Admission.terminal(short, sv, none)
    val early = marker(short.upload, 0, empty, empty)
    val badEarly: Record.UploadPart = early.copy(recordEnd = 1)
    val full = line ++ line ++ line
    val (long, lv) = terminal(declaration(source(), 0, full, None), empty, full, Terminal.Aborted, 4)
    val b = Admission.terminal(long, lv, none)
    val prev = marker(long.upload, 0, line, line)
    val next = marker(long.upload, 2, line, line ++ line)
    val badNext: Record.UploadPart = next.copy(rawEnd = prev.rawEnd)
    storage.writing { unit =>
      UploadRows.insertTerminal(unit, a)
      UploadRows.insertTerminal(unit, b)
      UploadRows.insertTerminalPart(unit, b, Admission.marker(b, prev))
      val row = UploadRows.terminalPartDocument(b, Admission.marker(b, next))
      row.getDocument("ends").put("raw", Doc.long(prev.rawEnd))
      UploadRows.parts.in(unit).insert(row)
    }
    val at = witness(storage, "records without raw progress")
    val view = preparation(storage, at)
    val after = Some(Cursor(Kind.UploadPart, at.snapshot, CursorPosition.Keyset(key(prev))))
    val single = refusalOf(Admission.marker(a, badEarly))
    val group = refusalOf(Admission.markers(b, Vector(prev, badNext).iterator))
    val page = refusalOf(storage.reading(view.page(_, at, Kind.UploadPart, after, one)))
    assertEquals((single, group, page), (refused(badEarly, Refusal.InvalidRecord), refused(badNext, Refusal.InvalidRecord), refused(badNext, Refusal.InvalidRecord)))
  }}

  test("terminal admission refuses a declaration the product would project before replay") {
    val original = declaration(source(), 0, empty, None)
    val unprojected = original.copy(metadata = original.metadata.copy(title = "a\u0000b"))
    val (projected, _) = terminal(unprojected, empty, empty, Terminal.Aborted, 0)
    val json = ProductWire.encode(UploadOpen.codecJson, unprojected)
    val r = projected.copy(declaration = wire(json), declarationDigest = Uploads.declarationDigest(unprojected))
    refusal(r, Refusal.InvalidRecord)(Admission.terminal(r, Admission.Values(json, None), none))
  }
}
