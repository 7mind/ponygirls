package chronicle.storage.mongodb

import chronicle.{ArchiveStateFixtures, UploadFixtures, UploadPolicy, Wire}
import chronicle.api.{IngestReceipt, UploadPhase}
import chronicle.storage.files.{ByteFailure, DiskByteFixture, ObjectId, ObservedImmutableBytes, RootBinding}
import chronicle.storage.files.ObservedImmutableBytes.Operation
import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import ponygirls.mongodb.{Doc, MongoStore, ReadUnit}
import scala.util.Using
import MongoTransferArchiveExtents.*

final class MongoTransferArchiveExtentsTest extends munit.FunSuite with MongoContentFixtures {
  import UploadFixtures.{declaration, part, pi, request, send}

  private val owner = "a"
  private val single = Bounds(1, Bounds.Production.bytes)
  private val wide = Bounds.Production
  private val verifyLimit = BlockBytes.toLong + 1L // fixture envelope, not a deployment choice
  private val budget = Budget(MongoTransferArchiveNative.production, verifyLimit)

  private final class Lab(val fixture: MongoFixture, val root: RootBinding, val bytes: ObservedImmutableBytes) {
    val product = new MongoExternalContractStore(config, fixture, Limits.production, root, bytes, new ExternalFileFaults)
    product.initialize()
    val db: MongoStore = fixture.store()
    val archive = Digest.hash(utf8(fixture.db.name))
    var live = true
    def borrow(edit: Array[Byte] => Array[Byte] = identityBytes, bound: RootBinding = root): RootBorrow = new RootBorrow {
      def binding: RootBinding = bound
      def requireUnchanged(): Unit = if (!live) throw ByteFailure.Binding("fixture ended its borrow")
      def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = edit(bytes.read(id, offset, count))
    }
    val held: Option[RootBorrow] = Some(borrow())
    var named = Vector.empty[ObjectId]
    bytes.afterPrepare = p => { named :+= p.id }
    def seen(r: ReadUnit): Witness = Witness(archive, r.head, root)
    def cut(receipt: IngestReceipt, epoch: Option[UUID] = None): RevisionCut = db.read { r =>
      val id = RevisionId(receipt.sessionId, receipt.revision)
      val revision = Revisions.revision(Revisions.collection.in(r).get(Revisions.key(id.session, id.revision)).get)
      RevisionCut(id, owner, revision.binding, epoch.fold[ArchiveOrigin](ArchiveOrigin.Legacy(id))(ArchiveOrigin.Epoch.apply),
        revision.files.iterator.map(f => ValueRef(f.bytes, Digest.parse(f.sha256))).toVector)
    }
    def plan(cuts: Vector[RevisionCut], on: MongoStore = db): Prepared =
      prepare(on, seen, held, cuts, budget)
    def read(plan: Prepared, after: Option[Progress] = None, bounds: Bounds = wide): Batch =
      plan.page(db, seen, held, after, bounds)
    def reads: Vector[(ObjectId, Long, Int)] = bytes.operations.collect { case Operation.Read(id, at, size) => (id, at, size) }
  }
  private def identityBytes(bytes: Array[Byte]): Array[Byte] = bytes
  private def using[A](work: Lab => A): A = MongoFixture { fixture =>
    DiskByteFixture.bound { (dir, root) => Using.resource(dir.openExclusive(root)) { disk =>
      work(new Lab(fixture, root, DiskByteFixture.observed(disk)))
    }}
  }
  private def refusal(expected: Refusal)(body: => Any): Unit = {
    val got = intercept[TransferFailure](body)
    assertEquals(got.code -> got.kind, expected -> Some(Kind.FileExtent))
  }
  private def extent(lab: Lab, cut: RevisionCut, file: Int, id: ObjectId, at: Long, bytes: Vector[Byte]): Record.FileExtent =
    Record.FileExtent(FileId(cut.origin, file), at, id, 0L, bytes.size.toLong, Digest.hash(bytes), lab.root)

  test("reopening a canonical walk keeps committed prefixes and excludes the named bytes of a private tail") { using { s =>
    val source = identity()
    val base = ArchiveStateFixtures.question
    val one = pi("a1", "u1", "assistant", "ört 🌱", 2)
    val two = pi("u2", "a1", "user", "second appended object", 3)
    val full = base ++ one ++ two
    val first = s.product.archive.ingest(owner, request(source, 0, base))
    val prefixObject = s.named.last
    val uploads = s.product.uploads(config, UploadPolicy.production)
    val privatePart = pi("a1", "u1", "assistant", "not part of either revision", 2)
    val loser = uploads.open(owner, declaration(source, 1, base ++ privatePart, Some(base))).uploadId
    send(uploads, owner, loser, part(0, privatePart))
    val hidden = s.named.last
    assertEquals(uploads.abort(owner, loser).phase, UploadPhase.Aborted)
    val attempt = uploads.open(owner, declaration(source, 1, full, Some(base))).uploadId
    send(uploads, owner, attempt, part(0, one))
    val firstPart = s.named.last
    send(uploads, owner, attempt, part(1, two))
    val secondPart = s.named.last
    val last = uploads.commit(owner, attempt)
    assert(s.fixture.db.rows(MongoExtentRows.Objects.name).exists(_.getString("_id").getValue == hidden.hex))

    val blank = file("empty.jsonl", Nil)
    val other = file("other.jsonl", List(header))
    val multi = revision(identity(), 0, Nil).copy(files = List(blank, other), digest = Wire.hash(other.content))
    val otherReceipt = s.product.archive.ingest(owner, multi)
    val otherObject = s.named.last
    val portable = UUID.randomUUID()
    val before = s.cut(first, Some(portable))
    val latest = s.cut(last, Some(portable))
    val legacy = s.cut(otherReceipt)
    val original = base.raw.getBytes(UTF_8).toVector
    val a = one.raw.getBytes(UTF_8).toVector
    val b = two.raw.getBytes(UTF_8).toVector
    val expected = Vector(extent(s, before, 0, prefixObject, 0, original),
      extent(s, latest, 0, firstPart, original.size, a), extent(s, latest, 0, secondPart, original.size + a.size, b),
      extent(s, legacy, 1, otherObject, 0, other.content.getBytes(UTF_8).toVector))
    val chosen = Vector(legacy, latest, before)
    val plan = s.plan(chosen)
    val accessed = s.reads.size
    val beforeRead = s.bytes.operations.size
    val old = s.read(s.plan(Vector(before)))
    assertEquals(old.records, expected.take(1))
    assert(old.next.isEmpty)
    assertEquals(s.reads.drop(accessed).map(_._1), Vector(prefixObject))
    val whole = s.read(plan)
    assertEquals(whole.records, expected)
    assert(whole.next.isEmpty)
    println(s"extent view locator census: ${plan.census}")
    val narrow = s.read(plan, bounds = single)
    assertEquals(narrow.records, expected.take(1))
    val reopened = s.fixture.store()
    val rebuilt = s.plan(chosen.reverse, reopened)
    val rest = Vector.newBuilder[Record.FileExtent]
    var next = narrow.next
    while (next.nonEmpty) {
      val page = rebuilt.page(reopened, s.seen, s.held, next, single)
      rest ++= page.records
      next = page.next
    }
    assertEquals(narrow.records ++ rest.result(), expected)
    assertEquals(s.reads.drop(accessed).map(_._1).toSet, expected.map(_.objectId).toSet)
    assert(s.bytes.operations.drop(beforeRead).forall { case _: Operation.Read => true; case _ => false })
    assertEquals(s.product.raw(owner, first.sessionId, 1).files.head.content, base.raw)
  }}

  test("a later revision's descriptor substituted into an authorized earlier revision exposes no byte beyond its cut") { using { s =>
    val source = identity()
    val base = ArchiveStateFixtures.question
    val one = pi("a1", "u1", "assistant", "appended after the authorized revision", 2)
    val first = s.product.archive.ingest(owner, request(source, 0, base))
    val prefixObject = s.named.last
    val uploads = s.product.uploads(config, UploadPolicy.production)
    val attempt = uploads.open(owner, declaration(source, 1, base ++ one, Some(base))).uploadId
    send(uploads, owner, attempt, part(0, one))
    val last = uploads.commit(owner, attempt)
    val portable = UUID.randomUUID()
    val before = s.cut(first, Some(portable))
    val latest = s.cut(last, Some(portable))
    val authorized = Vector(extent(s, before, 0, prefixObject, 0, base.raw.getBytes(UTF_8).toVector))
    assertEquals(s.read(s.plan(Vector(before))).records, authorized)
    assertEquals(s.read(s.plan(Vector(before, latest))).records.size, 2)
    val count = s.reads.size
    s.db.write { w =>
      val rows = Revisions.collection.in(w)
      def get(id: RevisionId) = Revisions.revision(rows.get(Revisions.key(id.session, id.revision)).get)
      rows.put(Revisions.document(get(before.id).copy(files = get(latest.id).files)))
    }
    refusal(Refusal.TargetChanged)(s.plan(Vector(before)))
    assertEquals(s.reads.size, count)
  }}

  test("continuations and empty EOF reads require the witnessed archive and a live matching root borrow") { using { s =>
    val ready = revision(identity(), 0, Nil)
    val second = file("second.jsonl", List(header))
    val pair = ready.copy(files = ready.files :+ second, digest = Wire.hash(ready.files.head.content + second.content))
    val cut = s.cut(s.product.archive.ingest(owner, pair))
    val plan = s.plan(Vector(cut))
    val first = s.read(plan, bounds = single)
    assert(first.next.nonEmpty)
    def page(changed: Witness => Witness, borrow: Option[RootBorrow]): Batch =
      plan.page(s.db, r => changed(s.seen(r)), borrow, first.next, single)
    val count = s.reads.size
    refusal(Refusal.TargetChanged)(page(w => w.copy(archive = Digest.hash(utf8("another archive"))), s.held))
    refusal(Refusal.RootAuthority)(page(w => w, None))
    val wrong = s.root.copy(nonce = UUID.randomUUID())
    refusal(Refusal.RootAuthority)(page(w => w, Some(s.borrow(bound = wrong))))
    assertEquals(s.reads.size, count)

    // Even an all-empty result is a checked read, not a cached EOF.
    val emptyFile = file("empty.jsonl", Nil)
    val empty = ready.copy(source = identity(), files = List(emptyFile), digest = emptyFile.sha256)
    val emptyCut = s.cut(s.product.archive.ingest(owner, empty), Some(UUID.randomUUID()))
    refusal(Refusal.TargetChanged)(page(w => w, s.held))
    val eof = s.plan(Vector(emptyCut))
    refusal(Refusal.InvalidCursor)(s.read(eof, first.next))
    val emptyPage = s.read(eof)
    assert(emptyPage.records.isEmpty && emptyPage.next.isEmpty)
    s.live = false
    refusal(Refusal.RootAuthority)(s.read(eof))
    assertEquals(s.reads.size, count)
  }}

  test("proofs reject same-size altered and short reads, and hash the actual extent rather than echoing its digest") { using { s =>
    val content = ArchiveStateFixtures.question
    val cut = s.cut(s.product.archive.ingest(owner, request(identity(), 0, content)), Some(UUID.randomUUID()))
    val plan = s.plan(Vector(cut))
    def fault(change: Array[Byte] => Array[Byte]): Unit =
      refusal(Refusal.InvalidBytes)(plan.page(s.db, s.seen, Some(s.borrow(change)), None, wide))
    fault(got => { got(0) = (got(0) ^ 1).toByte; got })
    fault(_.dropRight(1))
    // sha256 is not inside the native position seal; a valid block proof is insufficient on its own.
    s.db.write { w =>
      val c = MongoExtentRows.Objects.in(w)
      val row = c.get(s.named.head.hex).get
      row.put("sha256", Doc.text(Digest.hash(utf8("a substituted extent digest")).hex))
      c.put(row)
    }
    refusal(Refusal.InvalidBytes)(s.read(s.plan(Vector(cut))))
  }}

  test("a named revision cut cannot truncate a segment or turn an unrelated published tail into its own") { using { s =>
    val content = ArchiveStateFixtures.question
    val cut = s.cut(s.product.archive.ingest(owner, request(identity(), 0, content)), Some(UUID.randomUUID()))
    refusal(Refusal.MissingLink)(s.plan(Vector(cut.copy(owner = "b"))))
    val foreign = s.product.archive.ingest(owner, request(identity(), 0, content))
    val files = MongoExtentRows.Segments
    val ours = MongoExtentRows.file(MongoFilePlacement.view(ContentEpoch(cut.id.session, cut.id.revision), 0, 0L))
    val theirs = MongoExtentRows.file(MongoFilePlacement.view(ContentEpoch(foreign.sessionId, foreign.revision), 0, 0L))
    val original = s.db.read(r => files.in(r).get(MongoExtentRows.segmentKey(ours, 0L)).get)
    s.db.write { w =>
      val rows = files.in(w)
      val changed = original.clone()
      changed.put("tail", rows.get(MongoExtentRows.segmentKey(theirs, 0L)).get.get("tail"))
      rows.put(changed)
    }
    refusal(Refusal.InvalidDensity)(s.plan(Vector(cut)))
    s.db.write { w =>
      files.in(w).put(original)
      val rows = Revisions.collection.in(w)
      val id = Revisions.key(cut.id.session, cut.id.revision)
      val saved = Revisions.revision(rows.get(id).get)
      rows.put(Revisions.document(saved.copy(files = saved.files.map(f => f.copy(bytes = f.bytes - 1L)))))
    }
    // The caller authorizes the shortened cut here: the segment still runs past it and is refused by its own rows.
    refusal(Refusal.InvalidDensity)(s.plan(Vector(cut.copy(files = cut.files.map(f => f.copy(length = f.length - 1L))))))
    refusal(Refusal.TargetChanged)(s.plan(Vector(cut)))
    assertEquals(s.reads, Vector.empty)
  }}

  test("published tail swaps cannot attach identical bytes to the other file ordinal") { using { s =>
    val fs = List(file("a.jsonl", List(header)), file("b.jsonl", List(header)))
    val req = revision(identity(), 0, Nil).copy(files = fs, digest = Wire.hash(fs.map(_.content).mkString))
    val cut = s.cut(s.product.archive.ingest(owner, req))
    assertEquals(s.read(s.plan(Vector(cut))).records.size, 2)
    val count = s.reads.size
    s.db.write { w =>
      val segments = MongoExtentRows.Segments.in(w)
      val tails = MongoExtentRows.Tails.in(w)
      val rows = (0 to 1).map { i =>
        val k = MongoExtentRows.file(MongoFilePlacement.view(ContentEpoch(cut.id.session, cut.id.revision), i, 0L))
        segments.get(MongoExtentRows.segmentKey(k, 0L)).get
      }
      val ids = rows.map(_.getString("tail").getValue)
      val stored = ids.map(id => tails.get(id).get)
      for (i <- 0 to 1) {
        stored(i).put("file", Doc.int(1 - i))
        tails.put(stored(i))
        rows(i).put("tail", Doc.text(ids(1 - i)))
        segments.put(rows(i))
      }
    }
    refusal(Refusal.MissingLink)(s.plan(Vector(cut)))
    assertEquals(s.reads.size, count)
  }}

  test("one bounded multi-block verification completes; a one-byte larger object refuses the whole page") { using { s =>
    def stored(size: Int): (RevisionCut, Vector[Byte], ObjectId) = {
      val raw = file("one.jsonl", List("\"" + ("x" * (size - 3)) + "\""))
      val input = revision(identity(), 0, Nil).copy(files = List(raw), digest = raw.sha256)
      val cut = s.cut(s.product.archive.ingest(owner, input), Some(UUID.randomUUID()))
      (cut, raw.content.getBytes(UTF_8).toVector, s.named.last)
    }
    val (fit, contents, id) = stored(verifyLimit.toInt)
    val (big, _, _) = stored(verifyLimit.toInt + 1)
    val reads = s.reads.size
    val plan = s.plan(Vector(fit))
    val started = System.nanoTime()
    val page = s.read(plan)
    val elapsedMs = (System.nanoTime() - started) / 1000000L
    assertEquals(page.records, Vector(extent(s, fit, 0, id, 0L, contents)))
    assertEquals(page.next, None)
    assertEquals(page.work.physicalBytes, verifyLimit)
    assertEquals(s.reads.drop(reads), Vector((id, 0L, BlockBytes), (id, BlockBytes.toLong, 1)))
    println(s"extent view envelope: census=${plan.census}, verified=${page.work}, pageMillis=$elapsedMs")
    refusal(Refusal.Limit)(s.read(s.plan(Vector(big))))
    assertEquals(s.reads.size, reads + 2)
  }}
}
