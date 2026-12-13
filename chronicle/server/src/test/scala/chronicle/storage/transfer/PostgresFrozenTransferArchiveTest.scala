package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.{IngestReceipt, IngestRequest, Message, RawFile, UploadOpen, UploadPhase, UploadState}
import java.time.{Clock, Instant, OffsetDateTime}
import scala.concurrent.duration.*
import chronicle.storage.files.{DiskByteFixture, ObjectId}
import chronicle.storage.transfer.Manifest.*
import PostgresFrozenTransferArchiveFiles.{Reads, RootBytes}
import PostgresFrozenTransferArchiveTestSupport.*
import PostgresTransferFenceFixture.*
import java.nio.file.{Files, StandardOpenOption}
import java.util.UUID
import scala.util.Using

private[transfer] object PostgresFrozenTransferArchiveTestSupport {
  val Small = Bounds(1, Bounds.Production.bytes)
  val Wide = Bounds(16, Bounds.Production.bytes)
  val Allow: AccountReading => Unit = _ => ()
  def read[A](io: IO[A]): A = io.unsafeRunSync()
  def ref(bytes: Bytes): ValueRef = ValueRef(bytes.size.toLong, Digest.hash(bytes))
}

// Integration adds a leg over the durable order index; all other parts here are real PostgreSQL and disk.
private[transfer] abstract class PostgresFrozenTransferArchiveCases extends munit.FunSuite {
  import UploadFixtures.*
  protected def index(witness: Frozen, kinds: Set[Kind]): () => PostgresTransferOrderSeam.Index
  private def check(code: Refusal)(f: => Any): Unit = assertEquals(intercept[TransferFailure](f).code, code)
  private def capture(db: Database, r: RevisionId): (UUID, ArchiveOrigin) = db.transaction { c =>
    Sql.one(c, "SELECT binding_id,epoch FROM ch_revisions WHERE session_id=? AND revision=?", r.session, r.revision) { p =>
      val id = p.getObject(1, classOf[UUID]); val epoch = Option(p.getObject(2, classOf[UUID]))
      (id, epoch.fold[ArchiveOrigin](ArchiveOrigin.Legacy(r))(ArchiveOrigin.Epoch.apply))
    }.get
  }
  private def id(r: IngestReceipt): RevisionId = RevisionId(r.sessionId, r.revision)

  private def semantic[A](codec: _root_.baboon.runtime.shared.BaboonJsonCodec[A], data: A): Value =
    Value.SemanticJson(ProductWire.encode(codec, data))
  private def proof(raw: String, messages: List[Message]): Prefix = {
    val bytes = utf8(raw)
    val texts = messages.map(m => utf8(m.text).size.toLong)
    val messageBytes = messages.iterator.map(m => utf8(ProductWire.encode(Message.codecJson, m).noSpaces).size.toLong).sum
    val fragmentBytes = EpochWriter.fragmentTextBytes.toLong
    Prefix(messages.size, UploadValidation.recordLines(raw).size, bytes.size.toLong, messageBytes,
      texts.map(n => (n + fragmentBytes - 1) / fragmentBytes).sum,
      ResumableSha256().update(bytes.toArray).state.toVector,
      Digest(MessageChain.extend(MessageChain.initial, messages).toVector),
      messages.flatMap(_.timestamp.map(Instant.parse)).maxOption)
  }
  private def sourcePrefix(content: Content): Prefix = proof(content.raw, content.messages.map(m => m.copy(text = SnapshotProjection.text(m.text))))

  // Product status supplies the decision and result. The ordinary row observation supplies only identities
  // and clock facts the status hides. Contents/counters/state come from the actual accepted inputs.
  private def terminal(db: Database, observed: UploadState, declaration: UploadOpen, base: Content, accepted: Content,
    compact: Boolean = false): Record.TerminalUpload = {
    val (attempt, session, epoch, expires, at) = db.transaction(c => Sql.one(c,
      "SELECT attempt,session_id,epoch,expires_at,terminal_at FROM ch_uploads WHERE id=?", observed.uploadId) { r =>
      def at(i: Int) = r.getObject(i, classOf[OffsetDateTime]).toInstant
      (r.getInt(1), r.getObject(2, classOf[UUID]), r.getObject(3, classOf[UUID]), at(4), at(5))
    }.get)
    val start = sourcePrefix(base)
    val full = sourcePrefix(base ++ accepted)
    val end = if (compact) full.copy(rawState = full.rawState.dropRight((full.rawBytes & 63).toInt)) else full
    val phase = Terminal.valueOf(observed.phase.toString)
    if (phase == Terminal.Expired) assert(!at.isBefore(expires))
    assertEquals((observed.receivedRawBytes, observed.receivedMessages), (end.rawBytes - start.rawBytes, end.messageCount - start.messageCount))
    Record.TerminalUpload(observed.uploadId, "a", Uploads.sourceKey(declaration.source), observed.requestId, attempt, session, epoch,
      observed.append, semantic(UploadOpen.codecJson, declaration), Uploads.declarationDigest(declaration),
      UploadBase(start.messageCount, start.rawBytes, start.recordCount, start.messageBytes, start.fragmentCount), end,
      observed.receivedParts, accepted.messages.map(_.recordIndex).maxOption.getOrElse(-1), phase,
      observed.receipt.map(semantic(IngestReceipt.codecJson, _)), observed.failure, expires, at)
  }
  private def marker(accepted: UploadState, input: chronicle.api.UploadPart, whole: Content): Record.UploadPart = {
    assertEquals(accepted.lastPartSha256, Some(input.sha256))
    val content = sourcePrefix(whole)
    Record.UploadPart(accepted.uploadId, input.ordinal, input.sha256, content.messageCount, content.rawBytes, content.recordCount)
  }

  private final class Session(fence: PostgresTransferFence, witness: Frozen, root: Option[RootBytes]) {
    private val reopenOrder = index(witness, PostgresFrozenTransferArchive.orderKinds)
    private var held = reopenOrder()
    private def make(): PostgresFrozenTransferArchive = new PostgresFrozenTransferArchive(witness, PostgresTransferDatumRenderer, held, new Reads(root))
    var reader = make()
    def reopen(): Unit = { held = reopenOrder(); reader = make() }
    def checked[A](use: PostgresTransferFence.ReadSession => A): A = read(fence.readFrozen(witness)(use))
    def partition[A](k: Kind)(use: PostgresTransferOrderSeam.Partition => A): A =
      checked(_ => use(held.partition(witness, k, _ => None)))
    def indexArchive(): Unit = reader.orderKinds.foreach { kind =>
      def all(run: PostgresTransferFence.ReadSession => Boolean): Unit = {
        var units = 1; var complete = checked(run)
        while (!complete && units < 512) { complete = checked(run); units += 1 }
        assert(complete, s"$kind never completed")
      }
      all(s => reader.prepareStep(s, witness, kind))
      reopen()
      all(s => reader.compareStep(s, witness, kind))
    }
    def page(kind: Kind, bounds: Bounds, after: Option[Cursor] = None): PostgresTransferBlockSeam.ParentPage =
      checked(s => reader.parents(s, witness, kind, after, bounds))
    def records(kind: Kind, bounds: Bounds = Wide): Vector[Record] = {
      var loops = 0
      def next(after: Option[Cursor]): Vector[Record] = {
        loops += 1; assert(loops < 128)
        val p = page(kind, bounds, after).read.page
        p.records ++ p.next.toVector.flatMap(c => next(Some(decodeCursor(encodeCursor(c)))))
      }
      next(None)
    }
    def window(file: FileId, offset: Long, length: Int): Bytes = read(reader.fileWindow(fence, witness, file, offset, length, IO.unit))
  }

  test("committed cuts, legacy positions, record keys and receipts survive narrow paging and a reopen") {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db, f.config)
      val uploads = new PostgresUploads(f.db, f.config, UploadPolicy.production)
      val src = source()
      val lead = "{\"id\":\"a\",\"uuid\":\"b\",\"pad\":\""
      val line = lead + "x" * (BlockBytes - 1 - lead.length) + "€\"}"
      val first = Content(List(line), List(Message("m", Some("b"), "user", "literal\u0000projection", None, 0)))
      val initial = request(src, 0, first)
      val one = archive.ingest("a", initial)
      val delta = Content(List("{\"id\":\"more\"}"), Nil)
      val grown = first ++ delta
      val grow = declaration(src, 1, grown, Some(first))
      val pending = uploads.open("a", grow)
      val accepted = part(0, delta)
      val partState = send(uploads, "a", pending.uploadId, accepted)
      val two = uploads.commit("a", pending.uploadId)
      assertEquals(uploads.commit("a", pending.uploadId), two)
      val extra = pi("new", "m", "assistant", "continued chain", 2)
      val continued = grown ++ extra
      val next = declaration(src, 2, continued, Some(grown))
      val continuing = uploads.open("a", next)
      val nextPart = part(0, extra)
      val nextState = send(uploads, "a", continuing.uploadId, nextPart)
      val three = uploads.commit("a", continuing.uploadId)
      val further = Content(List("{\"id\":\"private\"}"), Nil)
      val abandon = declaration(src, 3, continued ++ further, Some(continued))
      val abort = uploads.open("a", abandon)
      val abortPart = part(0, further)
      val abortState = send(uploads, "a", abort.uploadId, abortPart)
      uploads.abort("a", abort.uploadId)
      val failure = declaration(source(), 0, header(1), None)
      val failed = uploads.open("a", failure)
      assertEquals(code(uploads.commit("a", failed.uploadId)), "content-mismatch")
      val short = new PostgresUploads(f.db, f.config, UploadPolicy.production.copy(ttl = 50.millis))
      val expiring = declaration(source(), 0, header(1), None)
      val exp = short.open("a", expiring)
      // The product owns the lease and performs the phase transition. Wait only for this owned row's
      // real database-clock deadline; no timestamp writes, polling retries or application-clock simulation.
      f.db.transaction(c => Sql.exec(c, "SELECT pg_sleep(greatest(0,extract(epoch FROM expires_at-clock_timestamp()))::double precision) FROM ch_uploads WHERE id=?", exp.uploadId))
      val expired = short.status("a", exp.uploadId)
      assertEquals(expired.phase, UploadPhase.Expired)
      val replacement = request(src, 3, Content(List("{\"id\":\"legacy\"}"), List(Message("old", None, "user", "old body", None, 0))))
      val legacy = replacement.copy(files = replacement.files :+ RawFile("empty", ProductWire.hash(""), ""))
      val four = archive.ingest("a", legacy)
      val empty = Content(Nil, Nil)
      val emptyInput = request(source(), 0, empty)
      val emptied = archive.ingest("a", emptyInput)
      val discarded = request(source(), 0, header(1))
      val purged = archive.ingest("a", discarded)
      val owner = new PostgresOwnerMutations(new PostgresAccountUnits(f.db))
      assert(owner.mutate("a")(_.purge(purged.sessionId)))
      assertEquals(archive.ingest("a", discarded), purged)
      val history = Vector(one, two, three, four, emptied)
      val expected = history.map { r =>
        val rid = id(r); val (binding, origin) = capture(f.db, rid)
        val source = archive.manifest("a", Allow, rid.session, Some(rid.revision))
        val transcript = archive.messages("a", rid.session, 0, 100, Some(chronicle.api.ContentView(rid.revision, None))).messages
        val contents = source.files.map { file =>
          val pin = archive.pin("a", Allow, rid.session, rid.revision, file.index)
          val raw = Iterator.iterate(0L)(_ + BlockBytes).takeWhile(_ < file.bytes).flatMap { at =>
            archive.window("a", Allow, pin, at, (at + BlockBytes).min(file.bytes))
          }.toVector
          (file.index, file.path, raw)
        }
        (rid, binding, origin, transcript, contents)
      }
      val expectedRevisions: Vector[Record.Revision] = expected.map { (id, binding, origin, transcript, files) =>
        val observed = f.db.transaction(c => RevisionContent.request(c, RevisionContent.resolve(c, id.session, id.revision).get))
        val envelope = ProductWire.encode(IngestRequest.codecJson, observed).mapObject(_.remove("messages").remove("files"))
        val prefix = origin match {
          case _: ArchiveOrigin.Epoch => Some(proof(observed.files.head.content, transcript))
          case _: ArchiveOrigin.Legacy => None
        }
        Record.Revision(id, binding, origin, Some(observed.digest), Value.SemanticJson(envelope), prefix, transcript.size, files.size)
      }
      val expectedTerminals = Vector(terminal(f.db, uploads.status("a", pending.uploadId), grow, first, delta),
        terminal(f.db, uploads.status("a", continuing.uploadId), next, grown, extra),
        terminal(f.db, uploads.status("a", abort.uploadId), abandon, continued, further),
        terminal(f.db, uploads.status("a", failed.uploadId), failure, empty, empty),
        terminal(f.db, expired, expiring, empty, empty))
      val expectedMarkers = Set(marker(partState, accepted, grown), marker(nextState, nextPart, continued),
        marker(abortState, abortPart, continued ++ further))
      val fence = current(f.db)
      val asked = PostgresTransferFenceFixture.request()
      val witness = read(fence.freeze(asked))
      val s = new Session(fence, witness, None)
      s.indexArchive()
      s.reader.kinds.foreach { k => assert(s.records(k, Small) == s.records(k, Wide), s"$k changed with page size") }
      val revisions = s.records(Kind.Revision).collect { case r: Record.Revision => r }
      assertEquals(revisions.toSet, expectedRevisions.toSet)
      val prefix = revisions.find(_.id == id(one)).flatMap(_.prefix).get
      assertEquals(ResumableSha256.resume(prefix.rawState.toArray).update(utf8((delta ++ extra).raw).toArray).digest.toVector,
        ref(utf8(continued.raw)).sha256.bytes)
      val end = revisions.find(_.id == id(three)).flatMap(_.prefix).get
      assertEquals(end.messageChain, Digest(MessageChain.extend(prefix.messageChain.bytes.toArray, extra.messages).toVector))
      val epoch = expected.head._3
      val expectedOrigins = expected.map { (id, _, origin, transcript, file) =>
        val cut = expectedRevisions.find(_.id == id).flatMap(_.prefix)
        origin -> Record.Origin(origin, id.session, cut.map(_ => file.head._2), transcript.size, cut.fold(0)(_.recordCount))
      }.toMap
      assertEquals(s.records(Kind.Origin).toSet, expectedOrigins.values.toSet[Record])
      assertEquals(s.records(Kind.RecordKey).toSet, Set[Record](Record.RecordKey(epoch, 0, Digest.hash(utf8("a"))),
        Record.RecordKey(epoch, 0, Digest.hash(utf8("b"))), Record.RecordKey(epoch, 1, Digest.hash(utf8("more"))),
        Record.RecordKey(epoch, 2, Digest.hash(utf8("new")))))
      assertEquals(s.records(Kind.Message).collect { case r: Record.Message => (r.origin, r.position, r.id, r.message) }.toSet,
        expected.flatMap((_,_,o,m,_) => m.zipWithIndex.map((v,i) => (o,i,v.id,Value.SemanticJson(ProductWire.encode(Message.codecJson,v))))).toSet)
      assertEquals(s.records(Kind.RevisionFile).collect { case r: Record.RevisionFile => (r.revision,r.file,r.origin,r.path,r.prefix) }.toSet,
        expected.flatMap((id,_,o,_,fs) => fs.map((i,p,b) => (id,i,FileId(o,i),p,ref(b)))).toSet)
      val wholes = expected.flatMap((_,_,o,_,fs) => fs.map((i,_,b) => FileId(o,i) -> ref(b))).toMap
      assertEquals(s.records(Kind.File).collect { case r: Record.File => r.id -> r.length }.toMap, wholes)
      val selected = FileId(epoch, 0)
      assertEquals(s.window(selected, BlockBytes - 1L, 3), utf8("€"))
      val completeFiles = expected.flatMap((_,_,o,_,fs) => fs.map((i,_,b) => FileId(o,i) -> b)).toMap
      val blocks = completeFiles.toVector.flatMap { (file, bytes) =>
        bytes.grouped(BlockBytes).zipWithIndex.map((chunk, ordinal) => Record.FileBlock(file, ordinal.toLong * BlockBytes, chunk))
      }
      assertEquals(s.records(Kind.FileBlock).toSet, blocks.toSet[Record])
      assertEquals(s.records(Kind.FileExtent), Vector.empty)
      val expectedSources = Set[Record](Record.Source(four.sessionId, "a", archive.sourceKey(legacy), four.revision, None, false),
        Record.Source(emptied.sessionId, "a", archive.sourceKey(emptyInput), emptied.revision, None, false),
        Record.Source(purged.sessionId, "a", archive.sourceKey(discarded), purged.revision, None, true))
      assertEquals(s.records(Kind.Source).toSet, expectedSources)
      val ingests = Vector(initial -> one, legacy -> four, emptyInput -> emptied, discarded -> purged).map { (input, receipt) =>
        val intent = ProductWire.hash(ProductWire.canonical(ProductWire.encode(IngestRequest.codecJson, input)))
        Record.IngestReceipt("a", archive.sourceKey(input), receipt.requestId, intent, semantic(IngestReceipt.codecJson, receipt))
      }
      val appendedReceipts = Vector(grow -> two, next -> three).map { (open, receipt) =>
        Record.IngestReceipt("a", Uploads.sourceKey(open.source), receipt.requestId, Uploads.declarationDigest(open), semantic(IngestReceipt.codecJson, receipt))
      }
      assertEquals(s.records(Kind.IngestReceipt).toSet, (ingests ++ appendedReceipts).toSet[Record])
      assertEquals(s.records(Kind.UploadPart).toSet, expectedMarkers.toSet[Record])
      assertEquals(s.records(Kind.TerminalUpload).toSet, expectedTerminals.toSet[Record])
      val old = s.page(Kind.Message, Small).read.page.next.get
      s.reopen()
      assert(s.page(Kind.Message, Wide, Some(old)).read.page.records.nonEmpty)
      val cancelling = read(fence.beginCancel(asked.id))
      read(fence.thaw(cancelling, negative(cancelling), None))
      read(fence.freeze(PostgresTransferFenceFixture.request()))
      check(Refusal.SourceChanged)(s.page(Kind.Message, Wide, Some(old)))
      check(Refusal.SourceChanged)(s.page(Kind.FileExtent, Wide))
      check(Refusal.SourceChanged)(s.window(selected, 0, 1))
    }
  }

  test("blocked message fields belong only to the actual emitted prefix") {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db, f.config)
      val random = new java.util.Random(82304)
      val large = new String(Array.fill(BlockBytes+73)((33 + random.nextInt(90)).toChar))
      val input = request(source(), 0, Content(List("{}", "{}"), List(Message("one",None,"user","short",None,0), Message("two",None,"user",large,None,1))))
      val receipt = archive.ingest("a", input)
      val saved = archive.messages("a", receipt.sessionId, 0, 2, Some(chronicle.api.ContentView(receipt.revision,None))).messages.last
      val want = canonicalJson(ProductWire.encode(Message.codecJson, saved))
      val fence = current(f.db); val witness = read(fence.freeze(PostgresTransferFenceFixture.request()))
      val s = new Session(fence, witness, None)
      s.indexArchive()
      val first = s.page(Kind.Message, Small).read.page.records.head
      val space = encode(first).size.toLong
      val shortened = s.page(Kind.Message, Bounds(2, space))
      assertEquals(shortened.read.page.records, Vector(first)); assertEquals(shortened.fields, Vector.empty)
      s.reopen()
      val page = s.page(Kind.Message, Wide, shortened.read.page.next)
      val field = page.fields match { case Vector(one) => one.entry; case _ => fail("expected one blocked value descriptor") }
      assertEquals(field.ref, ref(want))
      val tail = s.checked(s0 => s.reader.block(s0, field, PostgresTransferBlockSeam.Window.Datum(BlockBytes.toLong)))
      assertEquals(tail, want.drop(BlockBytes))
      val bad = field.copy(ref = field.ref.copy(sha256 = Digest.hash(utf8("replacement"))))
      check(Refusal.InvalidBytes)(s.checked(s0 => s.reader.block(s0, bad, PostgresTransferBlockSeam.Window.Datum(BlockBytes.toLong))))
    }
  }

  test("legacy projection preserves compressed messages and independently rereads both blocked windows") {
    owned { f =>
      f.db.initialize()
      // The large legacy projection triggers autoanalyze, whose relation lock conflicts with freeze.
      // Isolate this export case from maintenance on its own disposable table; the real freeze is unchanged.
      f.db.transaction(c => Sql.exec(c,"ALTER TABLE ONLY ch_archive_fragments SET (autovacuum_enabled=false)"))
      val archive = new PostgresArchive(f.db, f.config)
      val random = new java.util.Random(259102L)
      def noise(n: Int): String = new String(Array.fill(n)((33 + random.nextInt(90)).toChar))
      val messages = List(Message("small", None, "user", "short", None, 0),
        Message("compressed", None, "user", noise(24 * 1024) + ("x" * (64 * 1024)), None, 1),
        Message("blocked", None, "user", noise(BlockBytes + 73), None, 2))
      val input = request(source(), 0, Content(List("{}", "{}", "{}"), messages))
      val empty = RawFile("empty", ProductWire.hash(""), "")
      val receipt = archive.ingest("a", input.copy(files = input.files :+ empty))
      val emptyInput = request(source(), 0, Content(Nil, Nil))
      val emptyReceipt = archive.ingest("a", emptyInput.copy(files = emptyInput.files :+ empty))
      val origin = ArchiveOrigin.Legacy(id(receipt))
      val fence = current(f.db); val asked = PostgresTransferFenceFixture.request(); val witness = read(fence.freeze(asked))
      val s = new Session(fence, witness, None)
      s.indexArchive()
      val json = messages.map(m => ProductWire.encode(Message.codecJson, m))
      val want = canonicalJson(json.last)
      val last = Record.Message(origin, 2, messages.last.id, Value.Blocked(ValueForm.SemanticJson, ref(want)))
      val expected = json.take(2).zipWithIndex.map((j, i) => Record.Message(origin, i, messages(i).id, Value.SemanticJson(j))).toVector :+ last
      val snapshot = s.checked { checked =>
        messages.indices.map { n =>
          PostgresTransferDatumRenderer.admit(checked, Kind.Message, PostgresFrozenTransferArchiveLegacy.message(checked, id(receipt), n)).prove().json
        }.toVector
      }
      assertEquals(snapshot.map(canonicalJson), json.toVector.map(canonicalJson))
      assertEquals(s.records(Kind.Message, Small).map(encode), expected.map(encode))
      assertEquals(s.records(Kind.Message, Wide).map(encode), expected.map(encode))
      val framed = expected.scanLeft(0L)((n, r) => n + encode(r).size).tail
      assertEquals(s.page(Kind.Message, Wide).read.page.records.map(encode),
        expected.zip(framed).takeWhile((_, n) => n <= Wide.bytes).map(_._1).take(Wide.records).map(encode))
      val shortened = s.page(Kind.Message, Bounds(2, encode(expected.head).size.toLong))
      assertEquals(shortened.read.page.records.map(encode), Vector(encode(expected.head)))
      val beforeBlock = s.page(Kind.Message, Small, shortened.read.page.next).read.page.next
      assertEquals(s.page(Kind.Message, Bounds(2, encode(expected(1)).size.toLong), shortened.read.page.next).fields, Vector.empty)
      s.reopen()
      val page = s.page(Kind.Message, Small, beforeBlock)
      val field = page.fields match { case Vector(one) => one.entry; case _ => fail("blocked field was not returned") }
      assertEquals(page.read.page.records.map(encode), Vector(encode(last)))
      Vector(0L, BlockBytes.toLong).foreach { offset =>
        assertEquals(s.checked(c => s.reader.block(c, field, PostgresTransferBlockSeam.Window.Datum(offset))),
          want.slice(offset.toInt, offset.toInt + BlockBytes))
      }
      val bad = field.copy(ref = field.ref.copy(sha256 = Digest.hash(utf8("wrong"))))
      check(Refusal.InvalidBytes)(s.checked(c => s.reader.block(c, bad, PostgresTransferBlockSeam.Window.Datum(0L))))
      val badLocator = field.copy(locator = PostgresTransferBlockSeam.Locator(Vector.empty))
      check(Refusal.InvalidRecord)(s.checked(c => s.reader.block(c, badLocator, PostgresTransferBlockSeam.Window.Datum(0L))))
      assert(s.records(Kind.Origin).contains(Record.Origin(ArchiveOrigin.Legacy(id(emptyReceipt)), emptyReceipt.sessionId, None, 0, 0)))
      assertEquals(s.page(Kind.Message, Small, page.read.page.next).read.page.records, Vector.empty)
      val cancelling = read(fence.beginCancel(asked.id))
      read(fence.thaw(cancelling, negative(cancelling), None))
      val moved = read(fence.freeze(PostgresTransferFenceFixture.request()))
      check(Refusal.SourceChanged)(s.page(Kind.Message, Small, page.read.page.next))
      check(Refusal.SourceChanged)(s.checked(c => s.reader.block(c, field, PostgresTransferBlockSeam.Window.Datum(0L))))
      check(Refusal.SourceChanged)(read(fence.readFrozen(moved)(c => s.reader.parents(c, moved, Kind.Message, None, Small))))
    }
  }

  test("an old Origin entry requires complete comparison and does not authorize row batching") {
    import PostgresTransferBlockSeam.Coordinate
    import PostgresTransferOrderSeam.*
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db, f.config)
      val messages = List(Message("one", None, "user", "one", None, 0), Message("two", None, "user", "two", None, 1))
      val input = request(source(), 0, Content(List("{}", "{}"), messages))
      val saved = archive.ingest("a", input.copy(files = input.files :+ RawFile("empty", ProductWire.hash(""), "")))
      val revision = id(saved); val origin = ArchiveOrigin.Legacy(revision)
      val fence = current(f.db); val witness = read(fence.freeze(PostgresTransferFenceFixture.request()))
      val s = new Session(fence, witness, None)
      assert(!s.checked(c => s.reader.prepareStep(c, witness, Kind.Message)))
      assert(s.checked(c => s.reader.prepareStep(c, witness, Kind.Message)))
      check(Refusal.NotReady)(s.page(Kind.Message, Wide))
      val address = Address(Vector(Coordinate.Id(revision.session), Coordinate.Number(revision.revision)), None)
      val identity = Identity.Fixed(Kind.Origin, Vector(Part.Archive(origin)))
      val cursor = Frontier.At(0, address, None, None)
      val old = Step(Frontier.Start, cursor, Vector(Entry(Span.One(identity), address)), Vector.empty, Set.empty)
      val end = Step(cursor, Frontier.End, Vector.empty, Vector.empty, Set.empty)
      s.partition(Kind.Origin)(_.prepare(old))
      s.reopen()
      check(Refusal.NotReady)(s.page(Kind.Message, Wide))
      s.partition(Kind.Origin)(_.prepare(old)) // exact consumed unit replay after reopen
      s.partition(Kind.Origin)(_.prepare(end))
      check(Refusal.NotReady)(s.page(Kind.Message, Wide))
      s.partition(Kind.Origin)(_.compare(old)) // simulate recovery of an older directory's comparison
      check(Refusal.NotReady)(s.page(Kind.Message, Wide))
      s.partition(Kind.Origin)(_.compare(end))
      s.reopen()
      assertEquals(s.page(Kind.Message, Wide).read.page.records.map(key), Vector(key(Record.Message(origin, 0, "one", semantic(Message.codecJson, messages.head)))))
      assertEquals(s.records(Kind.Message).map(encode), messages.zipWithIndex.map((m, n) => encode(Record.Message(origin, n, m.id, semantic(Message.codecJson, m)))).toVector)
    }
  }

  test("legacy census distinguishes dense unequal values from missing or extra positions") {
    import PostgresFrozenTransferArchive.UnitRead
    import PostgresFrozenTransferArchiveLegacy.{Projection, census, projection}
    import PostgresFrozenTransferRead.Query
    owned { f =>
      f.db.initialize()
      val fence = current(f.db); val witness = read(fence.freeze(PostgresTransferFenceFixture.request()))
      val s = new Session(fence, witness, None)
      val a = """{"id":"a","retained":{"number":1}}"""
      val b = """{"id":"b"}"""
      val d = """{"id":"c"}"""
      val array = s"[$a,$b,$d]"
      val dense = Vector((0, "a", a), (1, "b", b), (2, "c", d))
      def compare(snapshot: String, rows: Vector[(Int, String, String)]): Projection = s.checked { checked =>
        val q = if (rows.isEmpty) Query("SELECT 0 AS position,''::text AS message_id,'null'::jsonb AS value WHERE false", Seq.empty)
        else Query(s"SELECT * FROM (VALUES ${rows.map(_ => "(?::integer,?::text,?::jsonb)").mkString(",")}) v(position,message_id,value)",
          rows.flatMap((position, id, json) => Vector[Sql.Param](position,id,json)))
        val source = if (snapshot == null) Query("SELECT NULL::jsonb", Seq.empty) else Query("SELECT ?::jsonb", Seq(snapshot))
        projection(new UnitRead(checked, Kind.Origin, Placement.Store), census(source, q))
      }
      assertEquals(compare("[]", Vector.empty), Projection(0, true))
      assertEquals(compare(array, dense), Projection(3, true))
      assertEquals(compare(array, dense.updated(0, (0, "a", """{"retained":{"number":1},"id":"a"}"""))), Projection(3, true))
      assertEquals(compare(array, dense.updated(0, (0, "a", """{"retained":{"number":1.0},"id":"a"}"""))), Projection(3, false))
      val mixedScales = """{"id":"a","x":1,"y":1.0}"""
      val exchangedScales = """{"id":"a","x":1.0,"y":1}"""
      assertEquals(compare(s"[$mixedScales]", Vector((0, "a", exchangedScales))), Projection(1, false))
      assertEquals(compare(array, dense.updated(0, (0, "a", """{"id":"a"}"""))), Projection(3, false))
      assertEquals(compare(array, dense.updated(0, (0, "wrong", a))), Projection(3, false))
      assertEquals(compare(array, Vector((0, "b", b), (1, "a", a), dense.last)), Projection(3, false))
      assertEquals(compare(s"[null,$b,$d]", dense), Projection(3, false))
      val missingId = """{"retained":{"number":1}}"""
      assertEquals(compare(s"[$missingId,$b,$d]", dense.updated(0, (0, "a", missingId))), Projection(3, false))
      check(Refusal.InvalidRecord)(compare("{}", dense))
      check(Refusal.InvalidRecord)(compare(null, dense))
      check(Refusal.InvalidDensity)(compare("[]", dense))
      check(Refusal.InvalidDensity)(compare(array, Vector.empty))
      check(Refusal.InvalidDensity)(compare(array, dense.take(2)))
      check(Refusal.InvalidDensity)(compare(array, dense.patch(1, Nil, 1)))
      check(Refusal.InvalidDensity)(compare(array, dense :+ (3, "extra", """{"id":"extra"}""")))
      check(Refusal.InvalidDensity)(compare(array, Vector((-1, "a", a), dense(1), dense(2))))
    }
  }

  test("legacy certificate preserves renderer admission in both directions for equal numbers") {
    import PostgresFrozenTransferArchive.UnitRead
    import PostgresFrozenTransferArchiveLegacy.{Projection, census, projection}
    import PostgresFrozenTransferRead.Query
    owned { f =>
      f.db.initialize()
      val fence = current(f.db); val witness = read(fence.freeze(PostgresTransferFenceFixture.request()))
      val s = new Session(fence, witness, None)
      def message(number: String): String = s"""{"id":"a","retained":{"number":$number}}"""
      val short = message("1")
      val long = message("1." + "0" * 8200)
      def outcome(q: Query): Either[Refusal, ValueRef] = s.checked { checked =>
        try Right(PostgresTransferDatumRenderer.admit(checked, Kind.Message, q).prove().ref)
        catch { case TransferFailure(code, _, _) => Left(code) }
      }
      val pairs = Vector(short -> long, long -> short)
      val decisions = pairs.map { (snapshot, row) =>
        val source = Query("SELECT ?::jsonb", Seq(s"[$snapshot]"))
        val projected = Query("SELECT 0 AS position,'a'::text AS message_id,?::jsonb AS value", Seq(row))
        val slow = outcome(Query("SELECT (?::jsonb) #> '{0}'::text[]", source.args))
        val fast = outcome(Query("SELECT (?::jsonb) #> '{}'::text[]", Seq(row)))
        (slow, fast, s.checked(c => projection(new UnitRead(c, Kind.Origin, Placement.Store), census(source, projected))))
      }
      val expected = Right(ref(canonicalJson(io.circe.parser.parse(short).toOption.get)))
      assertEquals(decisions.map((slow, fast, _) => slow -> fast), Vector(expected -> Left(Refusal.Limit), Left(Refusal.Limit) -> expected))
      assertEquals(decisions.map(_._3), Vector(Projection(1, false), Projection(1, false)))
    }
  }

  test("oversized legacy messages keep snapshot admission without bypassing the position census") {
    import PostgresFrozenTransferArchive.UnitRead
    import PostgresFrozenTransferArchiveLegacy.{Projection, census, projection}
    import PostgresFrozenTransferRead.Query
    owned { f =>
      f.db.initialize()
      val initial = PgFixtures.config()
      Using.resource(java.sql.DriverManager.getConnection(initial.jdbcUrl, initial.databaseUser, PgFixtures.databasePassword)) { admin =>
        val login = quote(f.config.databaseUser)
        Sql.exec(admin, s"GRANT SET ON PARAMETER temp_file_limit TO $login")
        try {
          val fence = current(f.db); val witness = read(fence.freeze(PostgresTransferFenceFixture.request()))
          val s = new Session(fence, witness, None)
          val oversized = s"""{"id":"a","retained":[${"0," * 239999}0]}"""
          val source = Query("SELECT ?::jsonb", Seq(s"[$oversized]"))
          val exact = Query("SELECT 0 AS position,'a'::text AS message_id,?::jsonb AS value", Seq(oversized))
          val empty = exact.copy(sql = exact.sql + " WHERE false")
          val extra = exact.copy(sql = exact.sql + " UNION ALL SELECT 1,'b'::text,'{\"id\":\"b\"}'::jsonb")
          def compare(rows: Query): Projection = s.checked { c =>
            // One expanded message fits this tuplestore; hundreds of thousands of scale slots do not.
            Sql.exec(c.connection, "SET LOCAL work_mem='4MB'")
            Sql.exec(c.connection, "SET LOCAL temp_file_limit=0")
            projection(new UnitRead(c, Kind.Origin, Placement.Store), census(source, rows))
          }
          check(Refusal.Limit)(s.checked { c =>
            val snapshot = Query("SELECT (?::jsonb) #> '{0}'::text[]", source.args)
            PostgresTransferDatumRenderer.admit(c, Kind.Message, snapshot).prove()
          })
          assertEquals(compare(exact), Projection(1, false))
          check(Refusal.InvalidDensity)(compare(empty))
          check(Refusal.InvalidDensity)(compare(extra))
        } finally Sql.exec(admin, s"REVOKE SET ON PARAMETER temp_file_limit FROM $login")
      }
    }
  }

  test("external windows read the bound disk, keep revision continuations, and reject equal-length substitution") {
    owned { f =>
      f.db.initialize()
      val archiveId = read(current(f.db).standing) match { case SourceStanding.Active(archive) => archive; case _ => fail("source not active") }
      DiskByteFixture.unbound { disk =>
        val root = disk.reserve().copy(archive = archiveId)
        disk.adopt(root)
        val src = source()
        val first = header(1)
        val last = first ++ Content(List("\"append-€\""), Nil)
        val (a, b, terminals, markers, retained) = Using.resource(disk.open(root)) { bytes =>
          Using.resource(new Database(f.config, f.db.profiles)) { sessions =>
            val gate = new PostgresFilePlacement.Gate(sessions)
            val ext = new PostgresFileWrites.External(root, bytes)
            val product = ext.archive(f.db, f.config, RevisionLayoutPolicy.production, RawStream.Policy.production, logstage.IzLogger(), gate)
            val uploads = ext.uploads(f.db, f.config, UploadPolicy.production, gate)
            val committed = product.ingest("a", request(src, 0, first))
            val extension = declaration(src, 1, last, Some(first))
            val opened = uploads.open("a", extension)
            val delta = Content(last.lines.drop(first.lines.size), Nil)
            val appendPart = part(0, delta)
            val seenAppend = send(uploads, "a", opened.uploadId, appendPart)
            val appended = uploads.commit("a", opened.uploadId)
            val pin = product.pin("a", Allow, appended.sessionId, appended.revision, 0)
            assertEquals(product.window("a", Allow, pin, 0L, pin.file.bytes).toVector, utf8(last.raw))

            val privateBytes = Content(List("\"unpublished rear tail\""), Nil)
            val abandonment = declaration(src, 2, last ++ privateBytes, Some(last))
            val abandoned = uploads.open("a", abandonment)
            val privatePart = part(0, privateBytes)
            val seenPrivate = send(uploads, "a", abandoned.uploadId, privatePart)
            val tucked = f.db.transaction(c => Sql.one(c,
              "SELECT o.object_id FROM ch_file_objects o JOIN ch_file_tails t ON o.tail=t.tail WHERE t.owner_id=?",
              abandoned.uploadId)(r => ObjectId.fromBytes(r.getBytes(1))).get)
            assertEquals(bytes.read(tucked, 0L, utf8(privateBytes.raw).size).toVector, utf8(privateBytes.raw))
            uploads.abort("a", abandoned.uploadId)
            val expected = terminal(f.db, uploads.status("a", abandoned.uploadId), abandonment, last, privateBytes, compact = true)
            assert((expected.end.rawBytes & 63) != 0, "fixture must leave literal pending bytes on disk")
            def saved() = f.db.transaction(c => Sql.one(c, "SELECT raw_state,cleaned FROM ch_uploads WHERE id=?",
              abandoned.uploadId)(r => r.getBytes(1).toVector -> r.getBoolean(2)).get)
            val (before, cleanedBefore) = saved()
            assert(!cleanedBefore)
            val maintenance = PostgresMaintenance.external(f.db.maintenance, logstage.IzLogger(), Clock.systemUTC(), new PostgresFileWrites.Staging(ext, gate), armUnnamedReclaim = false)
            read(maintenance.sweepUploads)
            val (after, cleanedAfter) = saved()
            assert(cleanedAfter)
            assert(!Files.exists(DiskByteFixture.finalPath(disk.path, tucked)))
            assertEquals(after, before)
            assertEquals(after, expected.end.rawState)
            val end = terminal(f.db, uploads.status("a", opened.uploadId), extension, first, delta, compact = true)
            (committed, appended, Set(end, expected), Set(marker(seenAppend, appendPart, last), marker(seenPrivate, privatePart, last ++ privateBytes)),
              abandoned.uploadId -> after)
          }
        }
        val (_, origin) = capture(f.db, id(b))
        val expectedExtents = f.db.transaction(c => Sql.rows[Record.FileExtent](c, """SELECT o.object_id,o.start_offset,o.length FROM ch_file_segments s
          JOIN ch_file_objects o ON o.tail=s.tail WHERE s.source=? ORDER BY o.start_offset""", b.sessionId) { r =>
          val objectId = ObjectId.fromBytes(r.getBytes(1)); val offset = r.getInt(2); val length = r.getInt(3)
          Record.FileExtent(FileId(origin, 0), offset, objectId, 0L, length, ref(utf8(last.raw).slice(offset, offset+length)).sha256, root)
        }.toVector)
        val placement = Placement.Files(root)
        val fence = current(f.db, stored.copy(placement = placement))
        val witness = read(fence.freeze(PostgresTransferFenceFixture.request(placement)))
        val noRoot = new Session(fence, witness, None)
        check(Refusal.RootAuthority)(noRoot.page(Kind.FileBlock, Wide))
        Using.resource(disk.openExclusive(root)) { bytes =>
          val wrong = new Session(fence, witness, Some(RootBytes(root.copy(nonce = UUID.randomUUID()), bytes)))
          check(Refusal.RootAuthority)(wrong.page(Kind.FileExtent, Wide))
          val s = new Session(fence, witness, Some(RootBytes(root, bytes)))
          s.indexArchive()
          val file = FileId(origin, 0)
          assertEquals(s.window(file, 0, utf8(last.raw).size), utf8(last.raw))
          assertEquals(s.records(Kind.FileBlock), Vector.empty)
          val rev = s.records(Kind.Revision).collect { case r: Record.Revision if r.id == id(a) => r }.head
          assertEquals(ResumableSha256.resume(rev.prefix.get.rawState.toArray).update(utf8(last.raw).drop(utf8(first.raw).size).toArray).digest.toVector, ref(utf8(last.raw)).sha256.bytes)
          val headers = s.records(Kind.TerminalUpload).collect { case r: Record.TerminalUpload => r }
          assertEquals(headers.toSet, terminals)
          assertEquals(headers.find(_.upload == retained._1).get.end.rawState, retained._2)
          assertEquals(s.records(Kind.UploadPart).toSet, markers.toSet[Record])
          val extents = s.records(Kind.FileExtent).collect { case e: Record.FileExtent => e }
          assertEquals(extents, expectedExtents)
          assertEquals(extents.flatMap(e => bytes.read(e.objectId, e.objectOffset, e.length.toInt)), utf8(last.raw))
          val pos = extents.head
          val path = DiskByteFixture.finalPath(disk.path, pos.objectId)
          Files.write(path, Array.fill[Byte](pos.length.toInt)(7), StandardOpenOption.TRUNCATE_EXISTING)
          check(Refusal.InvalidBytes)(s.window(file, 0, 1))
          Files.write(path, Array.emptyByteArray, StandardOpenOption.TRUNCATE_EXISTING)
          check(Refusal.InvalidBytes)(s.window(file, 0, 1))
          Files.delete(path)
          check(Refusal.InvalidBytes)(s.window(file, 0, 1))
        }
      }
    }
  }

  test("locale receipt index refuses rather than sorting it into canonical cursor order") {
    owned { f =>
      f.db.initialize()
      val archive = new PostgresArchive(f.db, f.config)
      archive.ingest("a", PgFixtures.snapshot())
      f.db.transaction(c => Sql.exec(c, "ALTER TABLE ch_ingest_receipts ALTER COLUMN source_key TYPE text COLLATE \"und-x-icu\""))
      val fence = current(f.db); val witness = read(fence.freeze(PostgresTransferFenceFixture.request()))
      val s = new Session(fence, witness, None)
      check(Refusal.SourceLayout)(s.page(Kind.IngestReceipt, Wide))
    }
  }
}

final class PostgresFrozenTransferArchiveTest extends PostgresFrozenTransferArchiveCases {
  protected def index(witness: Frozen, kinds: Set[Kind]): () => PostgresTransferOrderSeam.Index = {
    val volume = new PostgresTransferOrderMemory
    () => volume.open(witness, kinds)
  }
}
