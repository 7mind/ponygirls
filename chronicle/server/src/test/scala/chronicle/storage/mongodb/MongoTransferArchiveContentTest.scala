package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.{DomainError, EpochWriter, Fixtures, MessageChain, ResumableSha256, UploadFixtures, UploadPolicy, Wire}
import chronicle.api.{IngestReceipt, IngestRequest, Message, RawFile}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.Doc

private[mongodb] object MongoTransferArchiveContentCases {
  def witness(storage: MongoStorage, name: String): ExportWitness.Target = {
    val digest = Digest.hash(Vector.empty)
    val freeze = FreezeId(UUID.randomUUID())
    val target = TargetId(UUID.randomUUID(), name, Backend.MongoDB)
    val frozen = Frozen(FreezeRequest(freeze, target, Placement.Store),
      Header(Layout.Number, UUID.randomUUID(), freeze.value, Instant.EPOCH, Placement.Store, digest, digest, digest, digest))
    ExportWitness.Target(Reservation(frozen, digest), NativeHead(target, storage.reading(_.head), digest.bytes))
  }
  def prepare(storage: MongoStorage, at: ExportWitness.Target, limits: MongoTransferArchiveNative.Limits = MongoTransferArchiveNative.production): MongoTransferArchiveContent = {
    val census = new MongoTransferArchiveCensus.Builder(at, limits)
    while (storage.reading(census.step(_, at))) ()
    new MongoTransferArchiveContent(census.finish())
  }
  def setBase(storage: MongoStorage, receipt: IngestReceipt, epoch: Option[UUID]): Unit = storage.writing { unit =>
    val rows = Revisions.collection.in(unit)
    val native = Revisions.revision(rows.get(Revisions.key(receipt.sessionId, receipt.revision)).get)
    val row = Revisions.document(native.copy(extendable = epoch.nonEmpty, epochIdentity = epoch))
    rows.put(row)
  }
  def readArchive(storage: MongoStorage, at: ExportWitness.Target, archive: MongoTransferArchiveContent, kind: Kind, bounds: Bounds = Bounds.Production): Vector[Record] = {
    var after = Option.empty[Cursor]
    val output = Vector.newBuilder[Record]
    var more = true
    while (more) {
      val page = storage.reading(archive.page(_, at, kind, after, bounds))
      output ++= page.records
      after = page.next.map(c => decodeCursor(encodeCursor(c)))
      more = after.nonEmpty
    }
    output.result()
  }
}


final class MongoTransferArchiveContentTest extends munit.FunSuite with MongoPublicationFixtures {
  private def bson(document: BsonDocument): Vector[Byte] = {
    val buffer = new RawBsonDocument(document, new BsonDocumentCodec()).getByteBuffer.asNIO()
    val bytes = new Array[Byte](buffer.remaining())
    buffer.get(bytes)
    bytes.toVector
  }

  test("an ordinary root publication round-trips with the original pointer bytes") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    assert(storage.publishProblems(claim, rootRows(claim, Outline.root(made.session, 3, 3, 3, "root"))))
    val view = storage.session("a", made.session).view
    val generation = view.generationId.get
    val revision = made.revision
    val expected = Doc("generation" -> Doc.text(generation.toString), "lineage" -> Doc.text(generation.toString),
      "revision" -> Doc.int(revision), "version" -> Doc.int(0))
    val found = fixture.db.rows(Sources.collection.name).find(_.getString("_id").getValue == made.session.toString).get
    assertEquals(bson(found.getDocument("published")), bson(expected))
    val reopened = fixture.storage(config)
    val pointer = publishedOf(reopened, made.session).get
    assertEquals((pointer.generation, pointer.revision, pointer.lineage, pointer.version), (generation, revision, generation, 0))
  }}

  test("a flat pointer retains its own generation and revision but refuses lineage coordinates") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val next = appended(storage, made, 4)
    val generation = UUID.randomUUID()
    val flat = PublishedGeneration.Flat(generation, made.revision)
    storage.writing { unit =>
      val source = Sources.get(unit, made.session).get
      Sources.collection.in(unit).put(Sources.document(source.copy(published = Some(flat))))
    }
    val reopened = fixture.storage(config)
    val found = reopened.reading(Sources.get(_, made.session)).get
    assertEquals((found.head, found.published), (next.revision, Some(flat): Option[PublishedGeneration]))
    val pointer = found.published.get
    assertEquals((pointer.generation, pointer.revision), (generation, made.revision))
    assertEquals(intercept[DomainError](pointer.lineage).code, "internal")
    assertEquals(intercept[DomainError](pointer.version).code, "internal")
  }}

  import MongoTransferArchiveContentCases.*
  private val one = Bounds(1, Bounds.Production.bytes)
  private val contentKinds = Vector(Kind.Source, Kind.Revision, Kind.Origin, Kind.Message, Kind.RecordKey, Kind.RevisionFile, Kind.File, Kind.FileBlock)

  private def checkContent(storage: MongoStorage, at: ExportWitness.Target, archive: MongoTransferArchiveContent, expected: Vector[Record]): Unit =
    contentKinds.foreach { kind =>
      assertEquals(readArchive(storage, at, archive, kind, one).map(encode), expected.filter(_.kind == kind).sortBy(key)(using keyOrder).map(encode), kind.toString)
    }

  private def envelopeOf(input: IngestRequest): io.circe.Json =
    Wire.encode(IngestRequest.codecJson, input).mapObject(_.remove("messages").remove("files"))

  private def refusal(record: Record, code: Refusal)(attempt: => Any): Unit = {
    val got = intercept[TransferFailure](attempt)
    assertEquals((got.code, got.kind, got.range), (code, Some(record.kind), Some(rangeOf(key(record)))))
  }

  test("line-aligned legacy and epoch diverge on append; each historical committed cut and the raw-only extension read back exactly") { MongoFixture { fixture =>
    val storage = started(fixture)
    val uploads = storage.uploads(config, UploadPolicy.production)
    val prefix = """{"id":"base","uuid":"second","padding":""""
    val aligned = prefix + "a" * (BlockBytes - prefix.length - 1) + "🙂\"}\r"
    val original = UploadFixtures.Content(List(aligned, "", "{}"), List(Message("m0", Some("base"), "user", "display\u0000text", None, 0)))
    val input = UploadFixtures.request(UploadFixtures.source(), 0, original)
    val owned = storage.ingest("a", input)
    val epoch = UUID.randomUUID()
    setBase(storage, owned, Some(epoch))
    val claim = claimed(storage)
    assertEquals(claim.sessionId, owned.sessionId)
    assert(storage.publishProblems(claim, rootRows(claim, Outline.root(owned.sessionId, 1, 1, 1, "old"))))
    val pointer = storage.session("a", owned.sessionId).view.generationId.get
    val another = input.copy(requestId = UUID.randomUUID(), source = UploadFixtures.source())
    val legacy = storage.ingest("b", another)
    val split = another.copy(requestId = UUID.randomUUID(), source = UploadFixtures.source(), files = another.files :+ RawFile("empty.jsonl", Wire.hash(""), ""))
    val multiple = storage.ingest("b", split)
    setBase(storage, legacy, None)
    val file = storage.raws(4096)
    val pin = file.pin("a", _ => (), owned.sessionId, owned.revision, 0)

    val rawOnly = UploadFixtures.Content(List("""{"id":"parent"}"""), Nil)
    val extended = original ++ rawOnly
    assertEquals(intercept[DomainError](uploads.open("b", UploadFixtures.declaration(another.source, legacy.revision, extended, Some(original)))).code, "base-mismatch")
    val secondOpen = UploadFixtures.declaration(input.source, owned.revision, extended, Some(original))
    val secondUpload = uploads.open("a", secondOpen)
    UploadFixtures.send(uploads, "a", secondUpload.uploadId, UploadFixtures.part(0, rawOnly))
    val second = uploads.commit("a", secondUpload.uploadId)

    val delta = UploadFixtures.Content(List("""{"uuid":"end"}"""), List(Message("m1", Some("parent"), "assistant", "answer", Some("2026-01-02T03:04:05.123456789Z"), 3)))
    val whole = extended ++ delta
    val thirdOpen = UploadFixtures.declaration(input.source, second.revision, whole, Some(extended))
    val thirdUpload = uploads.open("a", thirdOpen)
    UploadFixtures.send(uploads, "a", thirdUpload.uploadId, UploadFixtures.part(0, delta))
    val third = uploads.commit("a", thirdUpload.uploadId)

    // The broken-off next writer has reserved a native tail but has not named a revision.
    val physical = ContentEpoch(owned.sessionId, owned.revision)
    val privateRaw = """{"id":"private"}""" + "\n"
    val sourceKey = Wire.hash(Wire.canonical(Wire.encode(chronicle.api.SourceIdentity.codecJson, input.source)))
    storage.writing { unit =>
      val attempt = IngestOwner(UUID.randomUUID(), owned.sessionId)
      Ingests.put(unit, "a", sourceKey, attempt)
      Ingest.insert(unit, MongoFilePlacement.Native.writes(physical, 0, whole.base.rawBytes, privateRaw.getBytes(UTF_8), ContentLimits.production.rawBytes).toVector, ContentLimits.production)
    }

    val at = witness(storage, fixture.db.name)
    val archive = prepare(storage, at)
    val reopened = fixture.storage(config)
    val bindings = fixture.db.rows(Revisions.collection.name).map(row => row.getString("_id").getValue -> UUID.fromString(row.getString("binding").getValue)).toMap
    def id(receipt: IngestReceipt): RevisionId = RevisionId(receipt.sessionId, receipt.revision)
    val epochId = ArchiveOrigin.Epoch(epoch)
    val legacyId = ArchiveOrigin.Legacy(id(legacy))
    val multiId = ArchiveOrigin.Legacy(id(multiple))
    val revisions = Vector(
      (owned, input, epochId, Some(2)),
      (second, chronicle.Uploads.envelope(secondOpen).copy(messages = extended.messages, files = List(RawFile("session.jsonl", extended.base.digest, extended.raw))), epochId, Some(3)),
      (third, chronicle.Uploads.envelope(thirdOpen).copy(messages = whole.messages, files = List(RawFile("session.jsonl", whole.base.digest, whole.raw))), epochId, Some(4)),
      (legacy, another, legacyId, None), (multiple, split, multiId, None))
    def display(m: Message): Message = m.copy(text = m.text.replace("\u0000", "\\u0000"))
    def envelope(request: IngestRequest): Value = Value.SemanticJson(Wire.encode(IngestRequest.codecJson, request).mapObject(_.remove("messages").remove("files")))
    def ref(raw: String): ValueRef = ValueRef(raw.getBytes(UTF_8).length.toLong, Digest.parse(Wire.hash(raw)))
    val expectedCuts = revisions.map { (receipt, request, origin, records) =>
      val bytes = request.files.head.content.getBytes(UTF_8)
      val messages = request.messages.map(display)
      val state = records.map { n =>
        val wireSizes = messages.map(m => Wire.encode(Message.codecJson, m).noSpaces.getBytes(UTF_8).length.toLong).sum
        val fragmentCount = messages.count(_.text.nonEmpty).toLong // Both messages are shorter than one fragment.
        Prefix(messages.size, n, bytes.length.toLong, wireSizes, fragmentCount, ResumableSha256().update(bytes).state.toVector,
          Digest(MessageChain.extend(MessageChain.initial, messages).toVector), messages.flatMap(_.timestamp.map(Instant.parse)).maxOption)
      }
      Record.Revision(id(receipt), bindings(Revisions.key(receipt.sessionId, receipt.revision)), origin, Some(request.digest),
        envelope(request), state, request.messages.size, request.files.size)
    }
    def assertRows(kind: Kind, wanted: Vector[Record], bound: Bounds = one): Unit =
      assertEquals(readArchive(reopened, at, archive, kind, bound).map(encode), wanted.sortBy(key)(using keyOrder).map(encode))

    assertRows(Kind.Source, Vector(Record.Source(owned.sessionId, "a", sourceKey, third.revision, Some(pointer), false),
      Record.Source(legacy.sessionId, "b", chronicle.Uploads.sourceKey(another.source), legacy.revision, None, false),
      Record.Source(multiple.sessionId, "b", chronicle.Uploads.sourceKey(split.source), multiple.revision, None, false)))
    assertRows(Kind.Revision, expectedCuts)
    assertRows(Kind.Origin, Vector(Record.Origin(epochId, owned.sessionId, Some("session.jsonl"), whole.messages.size, 4),
      Record.Origin(legacyId, legacy.sessionId, None, original.messages.size, 0), Record.Origin(multiId, multiple.sessionId, None, original.messages.size, 0)))
    assertRows(Kind.Message, Vector(epochId -> whole.messages, legacyId -> original.messages, multiId -> original.messages).flatMap { (origin, messages) =>
      messages.zipWithIndex.map((m, i) => Record.Message(origin, i, m.id, Value.SemanticJson(Wire.encode(Message.codecJson, display(m)))))
    })
    val keys = Vector(0 -> "base", 0 -> "second", 2 -> "parent", 3 -> "end").map { (i, id) => Record.RecordKey(epochId, i, Digest.parse(Wire.hash(id))) }
    assertRows(Kind.RecordKey, keys, Bounds(Bounds.Production.records, encode(keys.head).size.toLong))
    assertRows(Kind.RevisionFile, revisions.flatMap { (receipt, request, origin, _) =>
      request.files.zipWithIndex.map((file, i) => Record.RevisionFile(id(receipt), i, FileId(origin, i), file.path, ref(file.content)))
    })
    val files = Vector(FileId(epochId, 0) -> whole.raw, FileId(legacyId, 0) -> original.raw,
      FileId(multiId, 0) -> original.raw, FileId(multiId, 1) -> "")
    assertRows(Kind.File, files.map((id, raw) => Record.File(id, ref(raw))))
    assertRows(Kind.FileBlock, files.flatMap { (id, raw) =>
      raw.getBytes(UTF_8).grouped(BlockBytes).zipWithIndex.map((bytes, i) => Record.FileBlock(id, i.toLong * BlockBytes, bytes.toVector))
    })
    val offset = BlockBytes - 2
    val exact = original.raw.getBytes(UTF_8).slice(offset, offset + 8).toVector
    assertEquals(reopened.reading(archive.fileWindow(_, at, FileId(epochId, 0), offset, 8)), exact)
    assertEquals(file.window("a", _ => (), pin, offset, offset + 8).toVector, exact)
    assertEquals(intercept[DomainError](file.window("b", _ => (), pin, offset, offset + 8)).code, "not-found")

    val last = keys.maxBy(key)(using keyOrder)
    val eof = Some(Cursor(Kind.RecordKey, at.snapshot, CursorPosition.Keyset(key(last))))
    assertEquals(reopened.reading(archive.page(_, at, Kind.RecordKey, eof, one)), Page(Vector.empty, None))
    val anotherWitness = witness(reopened, fixture.db.name)
    assertEquals(intercept[TransferFailure](reopened.reading(archive.page(_, anotherWitness, Kind.RecordKey, eof, one))).code, Refusal.TargetChanged)
    assertEquals(intercept[TransferFailure](reopened.reading(archive.page(_, at, Kind.Message, eof, one))).code, Refusal.InvalidCursor)

    // Replacement retires the old published search scope but must retain the old binding and its epoch identity.
    val replacement = another.copy(source = input.source, requestId = UUID.randomUUID(), expectedRevision = third.revision,
      files = List(RawFile("other.jsonl", Wire.hash("{}"), "{}")), digest = Wire.hash("{}"), messages = List(Message("m0", None, "user", "replacement", None, 0)))
    storage.ingest("a", replacement)
    val nextClaim = claimed(storage)
    assertEquals(nextClaim.sessionId, owned.sessionId)
    assert(storage.publishProblems(nextClaim, rootRows(nextClaim, Outline.root(owned.sessionId, 1, 1, 1, "replacement"))))
    storage.maintenance.retire.unsafeRunSync()
    assertNotEquals(storage.session("a", owned.sessionId).view.generationId, Some(pointer))
    val replacedAt = witness(storage, fixture.db.name)
    assertEquals(intercept[TransferFailure](reopened.reading(archive.page(_, at, Kind.RecordKey, eof, one))).code, Refusal.TargetChanged)
    val after = readArchive(storage, replacedAt, prepare(storage, replacedAt), Kind.Revision)
    assertEquals(after.collect { case r: Record.Revision if r.id == id(owned) => r }.map(encode), Vector(encode(expectedCuts.head)))
    assert(storage.mutations.mutate("a")(_.purge(owned.sessionId)))
    val tombstoneAt = witness(storage, fixture.db.name)
    val purged = prepare(storage, tombstoneAt)
    assertEquals(readArchive(storage, tombstoneAt, purged, Kind.Source).collect { case s: Record.Source if s.session == owned.sessionId => s },
      Vector(Record.Source(owned.sessionId, "a", sourceKey, third.revision + 1, None, true)))
    assert(!readArchive(storage, tombstoneAt, purged, Kind.Origin).exists { case o: Record.Origin => o.session == owned.sessionId; case _ => false })
    storage.maintenance.deletePurged.unsafeRunSync()
    assert(!fixture.db.rows(Revisions.collection.name).exists(_.getString("_id").getValue.startsWith(owned.sessionId.toString)))
  }}

  test("a byte-cut message page reopens at the last emitted parent, and blocks preserve the canonical non-text field") { MongoFixture { fixture =>
    val storage = started(fixture)
    val draft = Fixtures.snapshot()
    val small = draft.messages.head.copy(text = "yes")
    val large = small.copy(id = "long", text = "yes\u0000", parentId = None, timestamp = Some("é" * (BlockBytes / 2 + 40)))
    val request = draft.copy(messages = List(small, large))
    val receipt = storage.ingest("a", request)
    setBase(storage, receipt, None)
    val at = witness(storage, fixture.db.name)
    val archive = prepare(storage, at)
    val origin = ArchiveOrigin.Legacy(RevisionId(receipt.sessionId, receipt.revision))
    val first = Record.Message(origin, 0, small.id, Value.SemanticJson(Wire.encode(Message.codecJson, small)))
    val raw = canonicalJson(Wire.encode(Message.codecJson, large.copy(text = "yes\\u0000")))
    val last = Record.Message(origin, 1, large.id, Value.Blocked(ValueForm.SemanticJson, ValueRef(raw.size.toLong, Digest.hash(raw))))
    val tight = Bounds(10, encode(first).size.toLong)
    val page = storage.reading(archive.page(_, at, Kind.Message, None, tight))
    assertEquals(page.records, Vector(first))
    val cursor = Some(decodeCursor(encodeCursor(page.next.get)))
    val reopened = fixture.storage(config)
    assertEquals(reopened.reading(archive.page(_, at, Kind.Message, cursor, Bounds.Production)).records, Vector(last))
    val wanted = raw.grouped(BlockBytes).zipWithIndex.map((bytes, i) => Record.ValueBlock(key(last), ValueField.Message, i.toLong * BlockBytes, bytes)).toVector
    assertEquals(readArchive(reopened, at, archive, Kind.ValueBlock, one), wanted)
    assertEquals(reopened.reading(archive.valueBlock(_, at, key(last), ValueField.Message, BlockBytes)), wanted.last)
    assertEquals(intercept[TransferFailure](reopened.reading(archive.valueBlock(_, at, key(first), ValueField.Message, 0L))).code, Refusal.MissingLink)
  }}

  test("the native builders keep product reads and archive reads inverse, and a one-document shortage refuses a whole message") { MongoFixture { fixture =>
    import MongoTransferArchiveAdmission.*
    val storage = started(fixture)
    val input = Fixtures.snapshot()
    val id = RevisionId(UUID.randomUUID(), input.expectedRevision + 1)
    val origin = ArchiveOrigin.Legacy(id)
    val physical = ContentEpoch(id.session, id.revision)
    val fileId = FileId(origin, 0)
    val file = input.files.head
    val bytes = utf8(file.content)
    val ref = ValueRef(bytes.size.toLong, Digest.parse(file.sha256))
    val expectedFile: Record.RevisionFile = Record.RevisionFile(id, 0, fileId, file.path, ref)
    val expectedBlock: Record.FileBlock = Record.FileBlock(fileId, 0L, bytes)
    val expectedOrigin: Record.Origin = Record.Origin(origin, id.session, None, input.messages.size, 0)
    val envelope = Wire.encode(IngestRequest.codecJson, input).mapObject(_.remove("messages").remove("files"))
    val expectedRevision: Record.Revision = Record.Revision(id, UUID.randomUUID(), origin, Some(input.digest), Value.SemanticJson(envelope), None, input.messages.size, 1)
    val messageInput = input.messages.head
    val json = Wire.encode(Message.codecJson, messageInput)
    val expectedMessage: Record.Message = Record.Message(origin, 0, messageInput.id, Value.SemanticJson(json))
    val nativeMessage = message(expectedMessage, canonicalJson(json), physical, ContentLimits.production, UnitBounds.production)
    val short = UnitBounds((nativeMessage.cost.documents - 1L).toInt, UnitBounds.production.indexEntries)
    val refusal = intercept[TransferFailure](message(expectedMessage, canonicalJson(json), physical, ContentLimits.production, short))
    assertEquals((refusal.code, refusal.kind, refusal.range), (Refusal.Limit, Some(Kind.Message), Some(rangeOf(key(expectedMessage)))))
    val evidence = CutEvidence(Digest(MessageChain.extend(MessageChain.initial, input.messages).toVector), None, None)
    val nativeRevision = revision(expectedRevision, canonicalJson(envelope), expectedOrigin, id.revision, Vector(expectedFile), evidence)
    val nativeRaw = fileBlock(expectedBlock, physical, ref, ContentLimits.production, UnitBounds.production)
    val sourceKey = chronicle.Uploads.sourceKey(input.source)
    val expectedSource: Record.Source = Record.Source(id.session, "a", sourceKey, id.revision, None, false)
    val nativeSource = MongoTransferArchiveAdmission.source(expectedSource, Some(input.source), None)
    storage.writing { unit =>
      Sources.insert(unit, nativeSource)
      Revisions.insert(unit, nativeRevision)
      Ingest.insert(unit, nativeMessage.rows ++ nativeRaw.rows, ContentLimits.production)
    }
    assertEquals(storage.raws(4096).raw("a", id.session, Some(id.revision)).files, input.files)
    val at = witness(storage, fixture.db.name)
    val prepared = prepare(storage, at)
    checkContent(storage, at, prepared, Vector(expectedSource, expectedRevision, expectedMessage, expectedOrigin,
      expectedFile, Record.File(fileId, ref), expectedBlock))
  }}

  test("epoch admission builds a portable base and extension and gives back all committed record streams") { MongoFixture { fixture =>
    import MongoTransferArchiveAdmission.*
    val storage = started(fixture)
    val identity = UploadFixtures.source()
    val first = UploadFixtures.header(3) ++ UploadFixtures.pi("m0", "s", "user", "base", 1)
    val second = first ++ UploadFixtures.Content(List("""{"id":"late","uuid":"also-late"}"""), Nil)
    val input = Vector(UploadFixtures.request(identity, 0, first), UploadFixtures.request(identity, 1, second))
    val session = UUID.randomUUID()
    val uuid = UUID.randomUUID()
    val origin = ArchiveOrigin.Epoch(uuid)
    val physical = ContentEpoch(session, 1)
    val fileId = FileId(origin, 0)
    val path = input.head.files.head.path
    val expectedOrigin: Record.Origin = Record.Origin(origin, session, Some(path), 1, 3)
    val expectedSource: Record.Source = Record.Source(session, "a", chronicle.Uploads.sourceKey(identity), 2, None, false)
    val revisions = input.zip(Vector(2, 3)).map { (request, recordCount) =>
      val id = RevisionId(session, request.expectedRevision + 1)
      val file = request.files.head
      val raw = file.content.getBytes(UTF_8)
      val chain = Digest(MessageChain.extend(MessageChain.initial, request.messages).toVector)
      val time = request.messages.flatMap(_.timestamp.map(Instant.parse)).maxOption
      val messageBytes = request.messages.map(m => Wire.encode(Message.codecJson, m).noSpaces.getBytes(UTF_8).length.toLong).sum
      val prefix = Prefix(request.messages.size, recordCount, raw.length.toLong, messageBytes, 1L,
        ResumableSha256().update(raw).state.toVector, chain, time)
      val envelope = envelopeOf(request)
      val revision: Record.Revision = Record.Revision(id, UUID.randomUUID(), origin, Some(request.digest), Value.SemanticJson(envelope), Some(prefix), 1, 1)
      val fileCut: Record.RevisionFile = Record.RevisionFile(id, 0, fileId, path, ValueRef(raw.length.toLong, Digest.parse(file.sha256)))
      val stored = MongoTransferArchiveAdmission.revision(revision, canonicalJson(envelope), expectedOrigin, physical.base, Vector(fileCut),
        CutEvidence(chain, time, Some(prefix)))
      (revision, fileCut, stored)
    }
    val value = Wire.encode(Message.codecJson, first.messages.head)
    val expectedMessage: Record.Message = Record.Message(origin, 0, first.messages.head.id, Value.SemanticJson(value))
    val messageRows = message(expectedMessage, canonicalJson(value), physical, ContentLimits.production, UnitBounds.production).rows
    val bytes = utf8(second.raw)
    val finalRef = ValueRef(bytes.size.toLong, Digest.parse(Wire.hash(second.raw)))
    val finalBlock: Record.FileBlock = Record.FileBlock(fileId, 0L, bytes)
    val rawRows = fileBlock(finalBlock, physical, finalRef, ContentLimits.production, UnitBounds.production).rows
    storage.writing { unit =>
      Sources.insert(unit, MongoTransferArchiveAdmission.source(expectedSource, Some(identity), None))
      revisions.foreach { (_, _, stored) => Revisions.insert(unit, stored) }
      Ingest.insert(unit, messageRows ++ rawRows, ContentLimits.production)
    }
    input.foreach { request =>
      assertEquals(storage.raws(4096).raw("a", session, Some(request.expectedRevision + 1)).files, request.files)
    }
    val expectedKeys = Vector(0 -> "s", 1 -> "m0", 2 -> "late", 2 -> "also-late").map { (index, id) =>
      Record.RecordKey(origin, index, Digest.parse(Wire.hash(id)))
    }
    val observed = witness(storage, fixture.db.name)
    val archive = prepare(storage, observed)
    val reopened = fixture.storage(config)
    checkContent(reopened, observed, archive, Vector(expectedSource, expectedOrigin, expectedMessage, Record.File(fileId, finalRef), finalBlock) ++
      revisions.flatMap { (revision, file, _) => Vector(revision, file) } ++ expectedKeys)
  }}

  test("message admission and native readback distinguish escaped canonical bytes from the framed product charge") { MongoFixture { fixture =>
    import MongoTransferArchiveAdmission.*
    val storage = started(fixture)
    val limits = MongoTransferArchiveNative.production.copy(valueBytes = 2048)
    val rawInput = Fixtures.snapshot()
    val empty = rawInput.messages.head.copy(text = "", recordIndex = 0)
    def json(m: Message) = Wire.encode(Message.codecJson, m)
    val del = empty.copy(id = "del", text = "\u007f" * 32)
    val frame = empty.copy(id = "ascii")
    val productFrame = chronicle.ReadBudget.bytes(io.circe.Json.obj("value" -> json(frame))).toInt
    val fits = frame.copy(text = "s" * (limits.valueBytes - productFrame))
    val canonicalFrame = canonicalJson(json(frame)).size
    val tooWide = frame.copy(text = "s" * (limits.valueBytes - 10 - canonicalFrame))
    val tooEscaped = del.copy(text = "\u007f" * (limits.valueBytes / 6 + 1))
    val input = rawInput.copy(messages = List(del, fits))
    val id = RevisionId(UUID.randomUUID(), input.expectedRevision + 1)
    val physical = ContentEpoch(id.session, id.revision)
    val origin = ArchiveOrigin.Legacy(id)
    val file = input.files.head
    val bytes = utf8(file.content)
    val fileId = FileId(origin, 0)
    val ref = ValueRef(bytes.size.toLong, Digest.parse(file.sha256))
    val expectedOrigin: Record.Origin = Record.Origin(origin, id.session, None, 2, 0)
    val expectedFile: Record.RevisionFile = Record.RevisionFile(id, 0, fileId, file.path, ref)
    val expectedBlock: Record.FileBlock = Record.FileBlock(fileId, 0L, bytes)
    val expectedSource: Record.Source = Record.Source(id.session, "a", chronicle.Uploads.sourceKey(input.source), id.revision, None, false)
    val envelope = envelopeOf(input)
    val expectedRevision: Record.Revision = Record.Revision(id, UUID.randomUUID(), origin, Some(input.digest), Value.SemanticJson(envelope), None, 2, 1)
    def record(m: Message, position: Int): Record.Message = Record.Message(origin, position, m.id, Value.SemanticJson(json(m)))
    for (m <- Vector(tooWide, tooEscaped)) {
      val row = record(m, 1)
      refusal(row, Refusal.Limit)(message(row, canonicalJson(json(m)), physical, ContentLimits.production, UnitBounds.production, limits))
    }
    val expectedMessages = input.messages.zipWithIndex.map(record).toVector
    val nativeMessages = input.messages.zip(expectedMessages).flatMap { (m, row) =>
      message(row, canonicalJson(json(m)), physical, ContentLimits.production, UnitBounds.production, limits).rows
    }
    val evidence = CutEvidence(Digest(MessageChain.extend(MessageChain.initial, input.messages).toVector), None, None)
    val stored = MongoTransferArchiveAdmission.revision(expectedRevision, canonicalJson(envelope), expectedOrigin, id.revision, Vector(expectedFile), evidence, limits)
    storage.writing { unit =>
      Sources.insert(unit, MongoTransferArchiveAdmission.source(expectedSource, Some(input.source), None))
      Revisions.insert(unit, stored)
      Ingest.insert(unit, nativeMessages.toVector ++ fileBlock(expectedBlock, physical, ref, ContentLimits.production, UnitBounds.production).rows, ContentLimits.production)
    }
    val at = witness(storage, fixture.db.name)
    val archive = prepare(storage, at, limits)
    checkContent(storage, at, archive, Vector(expectedSource, expectedOrigin, expectedFile, expectedBlock, expectedRevision,
      Record.File(fileId, ref)) ++ expectedMessages)

    // The ordinary product can store more than the transfer admits. Check the same held message from that direction.
    val over = input.copy(requestId = UUID.randomUUID(), source = UploadFixtures.source(), messages = List(tooWide))
    val receipt = storage.ingest("a", over)
    setBase(storage, receipt, None)
    val actual = Record.Message(ArchiveOrigin.Legacy(RevisionId(receipt.sessionId, receipt.revision)), 0, tooWide.id, Value.SemanticJson(json(tooWide)))
    refusal(actual, Refusal.Limit)(prepare(storage, witness(storage, fixture.db.name), limits))
  }}

  test("shadow messages in an envelope refuse admission and reverse coverage even when product decoding ignores them") { MongoFixture { fixture =>
    import MongoTransferArchiveAdmission.*
    val storage = started(fixture)
    val input = Fixtures.snapshot()
    val made = storage.ingest("a", input)
    setBase(storage, made, None)
    val id = RevisionId(made.sessionId, made.revision)
    val origin = ArchiveOrigin.Legacy(id)
    val file = input.files.head
    val expectedOrigin: Record.Origin = Record.Origin(origin, id.session, None, input.messages.size, 0)
    val fileCut: Record.RevisionFile = Record.RevisionFile(id, 0, FileId(origin, 0), file.path, ValueRef(utf8(file.content).size.toLong, Digest.parse(file.sha256)))
    val shadow = envelopeOf(input).mapObject(_.add("messages", io.circe.Json.arr(Wire.encode(Message.codecJson, input.messages.head.copy(text = "hidden")))))
    val bogus: Record.Revision = Record.Revision(id, UUID.randomUUID(), origin, Some(input.digest), Value.SemanticJson(shadow), None, input.messages.size, 1)
    val evidence = CutEvidence(Digest(MessageChain.extend(MessageChain.initial, input.messages).toVector), None, None)
    refusal(bogus, Refusal.InvalidRecord)(MongoTransferArchiveAdmission.revision(bogus, canonicalJson(shadow), expectedOrigin, id.revision, Vector(fileCut), evidence))
    storage.writing { unit =>
      val rows = Revisions.collection.in(unit)
      val native = Revisions.revision(rows.get(Revisions.key(id.session, id.revision)).get)
      rows.put(Revisions.document(native.copy(envelope = shadow.noSpaces)))
    }
    refusal(bogus, Refusal.InvalidRecord)(prepare(storage, witness(storage, fixture.db.name)))
  }}

  test("an early and a late revision-file page are each charged the stored revision document, and EOF reads none") { MongoFixture { fixture =>
    val count = 128
    val storage = started(fixture, of = config.copy(maxFiles = count))
    val path = "directory/" + "x" * 96
    val inputs = (0 until count).map(i => RawFile(f"$path/$i%03d.jsonl", Wire.hash(""), "")).toList
    val input = Fixtures.snapshot().copy(digest = Wire.hash(""), messages = Nil, files = inputs)
    val made = storage.ingest("a", input)
    val at = witness(storage, fixture.db.name)
    val archive = prepare(storage, at)
    val id = RevisionId(made.sessionId, made.revision)
    val origin = ArchiveOrigin.Legacy(id)
    val expected = inputs.zipWithIndex.map { (file, i) =>
      Record.RevisionFile(id, i, FileId(origin, i), file.path, ValueRef(0, Digest.parse(file.sha256)))
    }
    val cursor = Some(Cursor(Kind.RevisionFile, at.snapshot, CursorPosition.Keyset(key(expected(count - 2)))))
    val (first, earlyWork) = storage.reading(archive.pageMeasured(_, at, Kind.RevisionFile, None, one))
    val (last, lateWork) = storage.reading(archive.pageMeasured(_, at, Kind.RevisionFile, cursor, one))
    assertEquals(first.records, Vector(expected.head))
    assertEquals(last.records, Vector(expected.last))
    assertEquals((earlyWork.rows, lateWork.rows), (1L, 1L))
    // The server reads the whole revision document for every page; the charge is that document's size, taken from the raw row.
    val stored = bson(fixture.db.rows(Revisions.collection.name).head).size.toLong
    assertEquals((earlyWork.bsonBytes, lateWork.bsonBytes), (stored, stored))
    val (end, endWork) = storage.reading(archive.pageMeasured(_, at, Kind.RevisionFile, last.next, one))
    assertEquals(end, Page(Vector.empty, None))
    assertEquals((endWork.rows, endWork.bsonBytes), (0L, 0L))
  }}

  test("a revision document at the admission bound is admitted and its files paged to the end; one byte over it is refused by type") { MongoFixture { fixture =>
    val count = 40
    val storage = started(fixture, of = config.copy(maxFiles = count))
    val path = "directory/" + "x" * 96
    val inputs = (0 until count).map(i => RawFile(f"$path/$i%03d.jsonl", Wire.hash(""), "")).toList
    val input = Fixtures.snapshot().copy(digest = Wire.hash(""), messages = Nil, files = inputs)
    val made = storage.ingest("a", input)
    val at = witness(storage, fixture.db.name)
    val id = RevisionId(made.sessionId, made.revision)
    // The bound is the stored revision document's size, taken from the raw row and not from the code under test.
    val bound = bson(fixture.db.rows(Revisions.collection.name).head).size.toLong
    val full = prepare(storage, at)
    val records = readArchive(storage, at, full, Kind.RevisionFile, one)
    assertEquals(records.size, count)

    val limits = MongoTransferArchiveNative.production.copy(valueBytes = bound.toInt)
    val admitted = prepare(storage, at, limits)
    assertEquals(readArchive(storage, at, admitted, Kind.RevisionFile, one).map(encode), records.map(encode))
    assertEquals(readArchive(storage, at, admitted, Kind.RevisionFile).map(encode), records.map(encode))
    val over = MongoTransferArchiveNative.production.copy(valueBytes = bound.toInt - 1)
    val refused = intercept[TransferFailure](prepare(storage, witness(storage, fixture.db.name), over))
    // The census reaches the head revision through its source, so the refusal names the source it was reading.
    val source = readArchive(storage, at, full, Kind.Source).head
    assertEquals((refused.code, refused.kind, refused.range), (Refusal.Limit, Some(Kind.Source), Some(rangeOf(key(source)))))

    // Admission applies the same bound to the document it would write.
    val revision = readArchive(storage, at, full, Kind.Revision).head.asInstanceOf[Record.Revision]
    val origin = readArchive(storage, at, full, Kind.Origin).head.asInstanceOf[Record.Origin]
    val canonical = canonicalJson(revision.envelope.asInstanceOf[Value.SemanticJson].json)
    val evidence = MongoTransferArchiveAdmission.CutEvidence(Digest(MessageChain.initial.toVector), None, None)
    def admit(limits: MongoTransferArchiveNative.Limits) =
      MongoTransferArchiveAdmission.revision(revision, canonical, origin, id.revision, records.map(_.asInstanceOf[Record.RevisionFile]), evidence, limits)
    assertEquals(ContentRows.size(Revisions.document(admit(limits))), bound)
    refusal(revision, Refusal.Limit)(admit(over))
  }}

  test("invalid revision and file coordinates refuse at the admission entry points") {
    import MongoTransferArchiveAdmission.*
    val session = UUID.randomUUID()
    val id = RevisionId(session, 0)
    val origin = ArchiveOrigin.Legacy(id)
    val envelope = envelopeOf(Fixtures.snapshot())
    val invalidRevision: Record.Revision = Record.Revision(id, UUID.randomUUID(), origin,
      envelope.hcursor.get[String]("digest").toOption, Value.SemanticJson(envelope), None, 0, 0)
    val expectedOrigin: Record.Origin = Record.Origin(origin, session, None, 0, 0)
    refusal(invalidRevision, Refusal.InvalidRecord)(MongoTransferArchiveAdmission.revision(invalidRevision, canonicalJson(envelope), expectedOrigin, 0,
      Vector.empty, CutEvidence(Digest(MessageChain.initial.toVector), None, None)))
    val bytes = utf8("x")
    val fileOrigin = ArchiveOrigin.Legacy(RevisionId(session, 1))
    val invalidFile: Record.FileBlock = Record.FileBlock(FileId(fileOrigin, -1), 0L, bytes)
    refusal(invalidFile, Refusal.InvalidRecord)(fileBlock(invalidFile, ContentEpoch(session, 1), ValueRef(1L, Digest.hash(bytes)),
      ContentLimits.production, UnitBounds.production))
  }

  test("the census checks a flat pointer against its generation rather than borrowing a foreign source's") { MongoFixture { fixture =>
    val storage = started(fixture)
    val publisher = source(storage)
    val claim = claimed(storage)
    assert(storage.publishProblems(claim, rootRows(claim, Outline.root(publisher.session, 3, 3, 3, "root"))))
    val generation = storage.session("a", publisher.session).view.generationId.get
    val other = source(storage, "b")
    // Both product sources are represented as non-extendable legacy fixtures; only the publisher owns G.
    Vector(publisher, other).foreach { made =>
      val receipts = fixture.db.rows(Receipts.collection.name).find(_.getString("_id").getValue.startsWith(made.session.toString)).get
      val request = UUID.fromString(receipts.getString("_id").getValue.split('/').last)
      val job = UUID.fromString(receipts.getString("job").getValue)
      setBase(storage, IngestReceipt(request, made.session, made.revision, job), None)
    }
    val pointer = PublishedGeneration.Flat(generation, publisher.revision)
    storage.writing { unit =>
      val rows = GenerationDocs.collection.in(unit)
      val native = rows.get(generation.toString).get
      native.put("version", org.bson.BsonNull.VALUE)
      rows.put(native)
      Sources.publish(unit, publisher.session, Some(pointer))
    }
    val at = witness(storage, fixture.db.name)
    val archive = prepare(storage, at)
    val back = readArchive(storage, at, archive, Kind.Source).collect { case s: Record.Source => s.session -> s.published }.toMap
    assertEquals(back, Map(publisher.session -> Some(generation), other.session -> None))
    storage.writing(Sources.publish(_, other.session, Some(pointer)))
    val changed = witness(storage, fixture.db.name)
    val foreign = intercept[TransferFailure](prepare(storage, changed))
    assertEquals((foreign.code, foreign.kind), (Refusal.MissingLink, Some(Kind.Source)))
  }}

  test("a late record-key seek crosses keyless windows without scanning them again") { MongoFixture { fixture =>
    val storage = started(fixture)
    val holes = List.fill(50)("""{"payload":"""" + ("x" * (BlockBytes / 16)) + "\"}")
    val content = UploadFixtures.Content("""{"id":"early"}""" :: holes ::: List("""{"uuid":"late"}"""), Nil)
    val request = UploadFixtures.request(UploadFixtures.source(), 0, content)
    val made = storage.ingest("a", request)
    val epoch = UUID.randomUUID()
    val id = ArchiveOrigin.Epoch(epoch)
    setBase(storage, made, Some(epoch))
    val at = witness(storage, fixture.db.name)
    val archive = prepare(storage, at)
    val digest = Digest.parse(Wire.hash("early"))
    val early = Record.RecordKey(id, 0, digest)
    val late = Record.RecordKey(id, 1 + holes.size, Digest.parse(Wire.hash("late")))
    val cursor = Some(Cursor(Kind.RecordKey, at.snapshot, CursorPosition.Keyset(key(early))))
    val (page, work) = storage.reading(archive.pageMeasured(_, at, Kind.RecordKey, cursor, one))
    assertEquals(page.records, Vector(late))
    // Only the two lines that have keys may be materialized; the uncached gap is over three windows.
    val keyedBytes = content.lines.head.getBytes(UTF_8).length + content.lines.last.getBytes(UTF_8).length + 2
    assertEquals(work.renderedBytes, keyedBytes.toLong)
  }}

  test("the census refuses a missing epoch identity, a same-length byte substitution, and a line over its admitted allocation") { MongoFixture { fixture =>
    val storage = started(fixture)
    val request = Fixtures.snapshot()
    val receipt = storage.ingest("a", request)
    val noIdentity = witness(storage, fixture.db.name)
    val missing = intercept[TransferFailure](prepare(storage, noIdentity))
    assertEquals((missing.code, missing.kind), (Refusal.UnrepresentableStaging, Some(Kind.Revision)))
    val epoch = UUID.randomUUID()
    setBase(storage, receipt, Some(epoch))
    val admitted = witness(storage, fixture.db.name)
    val limits = MongoTransferArchiveNative.production.copy(lineBytes = request.files.head.content.indexOf('\n'))
    val tooLong = intercept[TransferFailure](prepare(storage, admitted, limits))
    val expectedRange = rangeOf(key(Record.File(FileId(ArchiveOrigin.Epoch(epoch), 0), ValueRef(0, Digest.hash(Vector.empty)))))
    assertEquals((tooLong.code, tooLong.kind, tooLong.range), (Refusal.Limit, Some(Kind.File), Some(expectedRange)))
    val original = request.files.head.content
    val wrong = original.replace("synthetic", "substitut")
    assertEquals(wrong.length, original.length)
    val physical = ContentEpoch(receipt.sessionId, receipt.revision)
    storage.writing { unit =>
      val native = MongoFilePlacement.Native.writes(physical, 0, 0L, wrong.getBytes(UTF_8), ContentLimits.production.rawBytes).next()
      native.collection.in(unit).put(native.document)
    }
    val changed = witness(storage, fixture.db.name)
    val invalid = intercept[TransferFailure](prepare(storage, changed))
    assertEquals((invalid.code, invalid.kind, invalid.range), (Refusal.InvalidBytes, Some(Kind.File), Some(expectedRange)))
  }}
}
