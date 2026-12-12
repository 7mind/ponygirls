package chronicle.storage.transfer

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.{Fixtures as PgFixtures, Wire as ProductWire, *}
import chronicle.api.{Message, RawFile}
import chronicle.storage.files.DiskByteFixture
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
  private def id(r: chronicle.api.IngestReceipt): RevisionId = RevisionId(r.sessionId, r.revision)

  private final class Session(fence: PostgresTransferFence, witness: Frozen, root: Option[RootBytes]) {
    private val reopenOrder = index(witness, PostgresFrozenTransferArchive.orderKinds)
    private def make(): PostgresFrozenTransferArchive = new PostgresFrozenTransferArchive(PostgresTransferDatumRenderer, reopenOrder(), new Reads(root))
    var reader = make()
    def reopen(): Unit = reader = make()
    def checked[A](use: PostgresTransferFence.ReadSession => A): A = read(fence.readFrozen(witness)(use))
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
    def window(file: FileId, offset: Long, length: Int): Bytes = checked(s => reader.fileWindow(s, witness, file, offset, length))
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
      val one = archive.ingest("a", request(src, 0, first))
      val delta = Content(List("{\"id\":\"more\"}"), Nil)
      val grown = first ++ delta
      val pending = uploads.open("a", declaration(src, 1, grown, Some(first)))
      val accepted = part(0, delta)
      val partState = send(uploads, "a", pending.uploadId, accepted)
      val two = uploads.commit("a", pending.uploadId)
      assertEquals(uploads.commit("a", pending.uploadId), two)
      val further = Content(List("{\"id\":\"private\"}"), Nil)
      val abort = uploads.open("a", declaration(src, 2, grown ++ further, Some(grown)))
      send(uploads, "a", abort.uploadId, part(0, further))
      uploads.abort("a", abort.uploadId)
      val failed = uploads.open("a", declaration(source(), 0, header(1), None))
      assertEquals(code(uploads.commit("a", failed.uploadId)), "content-mismatch")
      val replacement = request(src, 2, Content(List("{\"id\":\"legacy\"}"), List(Message("old", None, "user", "old body", None, 0))))
      val legacy = replacement.copy(files = replacement.files :+ RawFile("empty", ProductWire.hash(""), ""))
      val three = archive.ingest("a", legacy)
      val emptied = archive.ingest("a", request(source(), 0, Content(Nil, Nil)))
      val discarded = request(source(), 0, header(1))
      val purged = archive.ingest("a", discarded)
      val owner = new PostgresOwnerMutations(new PostgresAccountUnits(f.db))
      assert(owner.mutate("a")(_.purge(purged.sessionId)))
      assertEquals(archive.ingest("a", discarded), purged)
      val history = Vector(one, two, three, emptied)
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
      val terminalTimes = f.db.transaction(c => Sql.rows(c, "SELECT id,expires_at,terminal_at FROM ch_uploads") { row =>
        def at(n: Int) = row.getObject(n, classOf[java.time.OffsetDateTime]).toInstant
        row.getObject(1, classOf[UUID]) -> (at(2), at(3))
      }.toMap)
      val fence = current(f.db)
      val asked = PostgresTransferFenceFixture.request()
      val witness = read(fence.freeze(asked))
      val s = new Session(fence, witness, None)
      s.indexArchive()
      s.reader.kinds.foreach { k => assert(s.records(k, Small) == s.records(k, Wide), s"$k changed with page size") }
      val revisions = s.records(Kind.Revision).collect { case r: Record.Revision => r }
      assertEquals(revisions.map(r => (r.id, r.binding, r.origin, r.messages, r.files)).toSet,
        expected.map((id,b,o,m,f) => (id,b,o,m.size,f.size)).toSet)
      val prefix = revisions.find(_.id == id(one)).flatMap(_.prefix).get
      assertEquals(ResumableSha256.resume(prefix.rawState.toArray).update(utf8(delta.raw).toArray).digest.toVector, ref(utf8(grown.raw)).sha256.bytes)
      val epoch = expected.head._3
      assertEquals(s.records(Kind.Origin).collect { case r: Record.Origin if r.id == epoch => (r.messageEnd, r.recordEnd) }, Vector(1 -> 2))
      assertEquals(s.records(Kind.RecordKey).collect { case r: Record.RecordKey if r.origin == epoch => r.index -> r.digest }.toSet,
        Set(0 -> Digest.hash(utf8("a")), 0 -> Digest.hash(utf8("b")), 1 -> Digest.hash(utf8("more"))))
      assertEquals(s.records(Kind.Message).collect { case r: Record.Message => (r.origin, r.position, r.id, r.message) }.toSet,
        expected.flatMap((_,_,o,m,_) => m.zipWithIndex.map((v,i) => (o,i,v.id,Value.SemanticJson(ProductWire.encode(Message.codecJson,v))))).toSet)
      assertEquals(s.records(Kind.RevisionFile).collect { case r: Record.RevisionFile => (r.revision,r.file,r.origin,r.path,r.prefix) }.toSet,
        expected.flatMap((id,_,o,_,fs) => fs.map((i,p,b) => (id,i,FileId(o,i),p,ref(b)))).toSet)
      val wholes = expected.flatMap((_,_,o,_,fs) => fs.map((i,_,b) => FileId(o,i) -> ref(b))).toMap
      assertEquals(s.records(Kind.File).collect { case r: Record.File => r.id -> r.length }.toMap, wholes)
      val selected = FileId(epoch, 0)
      assertEquals(s.window(selected, BlockBytes - 1L, 3), utf8("€"))
      val data = s.records(Kind.FileBlock).collect { case r: Record.FileBlock if r.file == selected => r.bytes }.flatten
      assertEquals(data, utf8(grown.raw))
      assertEquals(s.records(Kind.FileExtent), Vector.empty)
      assertEquals(s.records(Kind.Source).collect { case r: Record.Source if r.session == purged.sessionId => (r.tombstone, r.revision, r.published) },
        Vector((true, purged.revision, None)))
      val replay = s.records(Kind.IngestReceipt).collect { case r: Record.IngestReceipt if r.request == discarded.requestId => r }
      assertEquals(replay.map(r => (r.sourceKey, r.result)), Vector(archive.sourceKey(discarded) ->
        Value.SemanticJson(ProductWire.encode(chronicle.api.IngestReceipt.codecJson, purged))))
      assertEquals(s.records(Kind.UploadPart).collect { case r: Record.UploadPart if r.upload == pending.uploadId => (r.position,r.sha256,r.rawEnd,r.recordEnd) },
        Vector((0,partState.lastPartSha256.get,utf8(grown.raw).size.toLong,2)))
      assertEquals(s.records(Kind.TerminalUpload).collect { case r: Record.TerminalUpload => r.upload -> r.terminal }.toMap,
        Map(abort.uploadId -> Terminal.Aborted, pending.uploadId -> Terminal.Committed, failed.uploadId -> Terminal.Failed))
      assertEquals(s.records(Kind.TerminalUpload).collect { case r: Record.TerminalUpload => r.upload -> (r.expiresAt, r.terminalAt) }.toMap,
        terminalTimes)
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
        val (a, b, terminal) = Using.resource(disk.open(root)) { bytes =>
          Using.resource(new Database(f.config, f.db.profiles)) { sessions =>
            val gate = new PostgresFilePlacement.Gate(sessions)
            val ext = new PostgresFileWrites.External(root, bytes)
            val product = ext.archive(f.db, f.config, RevisionLayoutPolicy.production, RawStream.Policy.production, logstage.IzLogger(), gate)
            val uploads = ext.uploads(f.db, f.config, UploadPolicy.production, gate)
            val committed = product.ingest("a", request(src, 0, first))
            val opened = uploads.open("a", declaration(src, 1, last, Some(first)))
            send(uploads, "a", opened.uploadId, part(0, Content(last.lines.drop(first.lines.size), Nil)))
            val appended = uploads.commit("a", opened.uploadId)
            val pin = product.pin("a", Allow, appended.sessionId, appended.revision, 0)
            assertEquals(product.window("a", Allow, pin, 0L, pin.file.bytes).toVector, utf8(last.raw))
            (committed, appended, opened.uploadId)
          }
        }
        val (_, origin) = capture(f.db, id(b))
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
          val header = s.records(Kind.TerminalUpload).collect { case r: Record.TerminalUpload if r.upload == terminal => r }.head
          val pending = utf8(last.raw).size & 63
          val rawState = ResumableSha256().update(utf8(last.raw).toArray).state.toVector
          assertEquals(header.end.rawState, rawState.dropRight(pending))
          val extents = s.records(Kind.FileExtent).collect { case e: Record.FileExtent => e }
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
