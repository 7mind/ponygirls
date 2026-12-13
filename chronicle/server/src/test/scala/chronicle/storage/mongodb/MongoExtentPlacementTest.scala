package chronicle.storage.mongodb

import chronicle.{StorageFailure, StorageFailureClass, UploadHooks}
import chronicle.storage.files.{Candidate as ByteCandidate, *}
import chronicle.storage.files.ObservedImmutableBytes.Operation
import com.mongodb.client.MongoClients
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.mongodb.{Doc, MongoStore, ReadUnit, Stored, WriteUnit}
import scala.jdk.CollectionConverters.*
import MongoExtentPlacement.*
import MongoExtentRows.*

final class MongoExtentPlacementTest extends munit.FunSuite {
  private val archive = Collection("ch_extent_test_archive", Vector.empty)
  private val normal = Budget(UnitBounds.production, Limits.production.content.unitBytes)
  private val shard = Shard(73)
  private final class Cut extends RuntimeException
  private final class Refused extends RuntimeException
  private def lost = StorageFailure(StorageFailureClass.OutcomeUnknown, None, new Cut)
  private def cost(d: BsonDocument): Cost = Cost(1, archive.entries, ContentRows.size(d))
  private def receipt(id: String, end: Long): BsonDocument = Doc("_id" -> Doc.text(id), "end" -> Doc.long(end))
  private def uid() = UUID.randomUUID()
  private def blocks(text: String): BoundedBlocks = {
    val bytes = text.getBytes(UTF_8)
    BoundedBlocks(bytes.length.toLong, None, Iterator.single(bytes))
  }
  private def string(bytes: Array[Byte]): String = new String(bytes, UTF_8)
  /** The row as an attacker who also knows the seal's construction would leave it: structural checks still apply. */
  private def resealed(root: RootBinding, row: BsonDocument): BsonDocument = {
    val s = Stored(Objects.name, row)
    val out = row.clone()
    out.put("seal", Doc.bytes(seal(root, s.bytes("object"), s.text("source"), s.text("tail"), s.long("start"), s.long("length"), s.bytes("proof"))))
    out
  }

  private final class Setup(val fixture: MongoFixture) {
    val observed = ObservedImmutableBytes.memory()
    val binding = RootBinding(FileLayout.Version, uid(), uid(), 0, 0)
    val source = uid()
    val prefix = LogicalView(source, uid(), 0, 0)
    val store = fixture.store()
    store.direct.prepare()
    (collections :+ archive).foreach(c => store.direct.ensure(c.name, c.indexes))
    store.write { w => archive.in(w).insert(Doc("_id" -> Doc.text("root"), "binding" -> Doc.bytes(binding.encode))) }
    def opened(store: MongoStore, limits: Budget, root: RootBinding): Open = new Open(store, limits, root)
    val primary = opened(store, normal, binding)
    def another(): Open = opened(fixture.store(), normal, binding)
    def owner(): ExtentOwner = ExtentOwner(OwnerIdentity(source, OwnerScope.Attempt, uid()), 0)
    def token(owner: ExtentOwner): WriterToken = WriterToken(owner.identity, WriterGeneration(uid()), shard)
    def phys(): Set[ObjectId] = observed.candidates(shard, None, ImmutableBytes.MaxPageSize).entries.collect { case ByteCandidate.Final(id) => id }.toSet
    def mark(owner: ExtentOwner): Unit = store.write(w => archive.in(w).insert(Doc("_id" -> Doc.text(owner.identity.scopeId.toString))))
    def unmark(owner: ExtentOwner): Unit = store.write(w => { archive.in(w).delete(owner.identity.scopeId.toString); () })
    def rows(c: Collection): Vector[BsonDocument] = fixture.db.rows(c.name)

    final class Open(val store: MongoStore, limits: Budget, root: RootBinding) extends EraseUnits {
      var beforeCommit: EraseUnit => Unit = _ => ()
      var afterCommit: EraseUnit => Unit = _ => ()
      def read[A](work: ReadUnit => A): A = store.read(work)
      def write[A](step: EraseUnit)(work: WriteUnit => A): A = {
        val answer = store.write { w => val result = work(w); beforeCommit(step); result }
        afterCommit(step)
        answer
      }
      private def bound(r: ReadUnit) = RootBinding.decode(Stored(archive.name, archive.in(r).get("root").get).bytes("binding"))
      private def decide(r: ReadUnit, decision: Decision): Unit = {
        val owner = decision match {
          case Decision.Reserve(o, _, _) => o
          case Decision.TakeOver(o, _) => o
          case Decision.Name(o, _, _) => o
          case Decision.Publish(o, _, _) => o
          case Decision.Retire(o) => o
        }
        if (archive.in(r).get(owner.identity.scopeId.toString).isEmpty) throw new Refused
      }
      val place = new MongoExtentPlacement(root, observed, limits, pageSize = 2, windowBytes = 512, bound = bound, authorize = decide)
      def unit[A](work: WriteUnit => A): A = store.write(w => place.joined(w, Cost.empty)(work(w)))
      def reserve(owner: ExtentOwner, token: WriterToken, view: LogicalView, expected: Option[UUID]): UUID =
        unit(w => place.reserve(w, owner, token, view, expected))
      def append(owner: ExtentOwner, token: WriterToken, at: Long, text: String): ObjectId = {
        val before = phys()
        place.staging(token) { val made = place.prepare(token, blocks(text)); unit(w => place.name(w, owner, at, made)) }
        (phys() -- before).head
      }
      def publish(owner: ExtentOwner, token: WriterToken, end: Long): LogicalView = unit(w => place.publish(w, owner, token, end))
      def window(view: View, from: Long, until: Long): String = string(store.read(r => place.window(r, view, from, until)))
      def next(id: UUID): Option[Candidate] = store.read(r => place.next(r, id))
      def reclaim(id: ObjectId, generation: Option[WriterGeneration]): ReclaimResult = place.reclaim(this, id, generation)
      def retire(owner: ExtentOwner): Unit = unit(w => place.retire(w, owner))
    }
  }
  private def setup[A](work: Setup => A): A = MongoFixture(f => work(new Setup(f)))

  test("the joined marker selects a payload-free view, not the physical put") { setup { s =>
    import s.*
    val o = owner(); val t = token(o); val p = primary.place; mark(o)
    primary.reserve(o, t, prefix, None)
    val content = "exact UTF-8 bytes: örter 🍃 and a final line break\n"
    val end = content.getBytes(UTF_8).length.toLong
    val marker = receipt("file", end)
    val view = p.staging(t) {
      val prepared = p.prepare(t, blocks(content))
      assertEquals(phys().size, 1)
      assert(rows(Objects).isEmpty)
      intercept[ByteFailure.Invalid](primary.window(View.Committed(prefix.copy(committedEnd = end)), 0, 1))
      store.write { w =>
        val view = p.joined(w, cost(marker)) { p.name(w, o, 0, prepared); p.publish(w, o, t, end) }
        archive.in(w).insert(marker)
        view
      }
    }
    assertEquals(primary.window(View.Committed(view), 0, end), content)
    val payload = content.getBytes(UTF_8).toVector
    val documents = collections.flatMap(rows)
    assert(documents.nonEmpty)
    documents.foreach { row =>
      val b = new RawBsonDocument(row, new BsonDocumentCodec).getByteBuffer.asNIO()
      val encoded = new Array[Byte](b.remaining()); b.get(encoded)
      assert(!encoded.toVector.sliding(payload.size).contains(payload))
    }
  }}

  test("old views share a prefix and never cross into the losing or unaccepted tail") { setup { s =>
    import s.*
    val o = owner(); mark(o); val a = token(o)
    val base = primary.reserve(o, a, prefix, None)
    val baseBytes = primary.append(o, a, 0, "abcd")
    val first = primary.publish(o, a, 4)
    val b = token(o); val overtaken = primary.reserve(o, b, first, Some(base))
    val losing = primary.append(o, b, 4, "bad!")
    val c = token(o); val current = primary.reserve(o, c, first, Some(overtaken))
    primary.append(o, c, 4, "EF"); primary.append(o, c, 6, "ghi")
    assertEquals(primary.window(View.Private(o, c, current, 9), 2, 8), "cdEFgh")
    intercept[ByteFailure.Invalid](primary.window(View.Committed(first), 3, 5))
    intercept[ByteFailure.Busy](primary.publish(o, b, 8))
    val later = primary.publish(o, c, 9)
    assertEquals(primary.window(View.Committed(first), 0, 4), "abcd")
    assertEquals(primary.window(View.Committed(later), 3, 9), "dEFghi")
    assertEquals(primary.reclaim(baseBytes, Some(a.generation)), ReclaimResult.Skipped)
    assertEquals(primary.next(overtaken), Some(Candidate(losing, b.generation)))
    assertEquals(primary.reclaim(losing, Some(b.generation)), ReclaimResult.Erased)
    assertEquals(primary.window(View.Committed(later), 0, 9), "abcdEFghi")
  }}

  test("late seek and publication do not visit earlier extents, even beyond one page") { setup { s =>
    import s.*
    val o = owner(); mark(o); val a = token(o)
    val first = primary.reserve(o, a, prefix, None)
    primary.append(o, a, 0, "a")
    val base = primary.publish(o, a, 1)
    val b = token(o)
    val tail = primary.reserve(o, b, base, Some(first))
    var at = 1L
    "bcdefghijklmnopqrstuvwxyz".foreach { ch => primary.append(o, b, at, ch.toString); at += 1 }
    val before = rows(Objects)
    val small = opened(fixture.store(), Budget(UnitBounds(3, 10), normal.bytes), binding)
    val client = MongoClients.create(fixture.db.server.uri)
    try {
      val database = client.getDatabase(fixture.db.name)
      database.runCommand(Doc("profile" -> Doc.int(2)))
      val profile = database.getCollection("system.profile", classOf[BsonDocument])
      def readCommands(): Vector[BsonDocument] = {
        val cursor = profile.find().sort(Doc("$natural" -> Doc.int(1))).iterator()
        try cursor.asScala.filter { entry =>
          val command = entry.getDocument("command", new BsonDocument())
          command.containsKey("find") || command.containsKey("aggregate") || command.containsKey("getMore")
        }.toVector finally cursor.close()
      }
      def on(log: Vector[BsonDocument], c: Collection): Vector[BsonDocument] =
        log.filter(_.getString("ns").getValue == s"${fixture.db.name}.${c.name}")
      val initial = readCommands().size
      val later = small.publish(o, b, at)
      val published = readCommands()
      assert(on(published.drop(initial), Tails).nonEmpty)
      assert(on(published.drop(initial), Objects).isEmpty)
      assertEquals(primary.window(View.Committed(later), at - 1, at), "z")
      val sought = on(readCommands().drop(published.size), Objects)
      assert(sought.nonEmpty)
      assert(sought.map(_.getNumber("docsExamined").longValue).sum < before.size / 2)
      assert(sought.map(_.getNumber("keysExamined").longValue).sum < before.size / 2)
      val keys = fixture.indexes(Objects.name).map(_._2)
      def terms(filter: BsonDocument): Vector[BsonDocument] = Option(filter.getArray("$and", null)) match {
        case None => Vector(filter)
        case Some(and) => and.getValues.asScala.toVector.flatMap(clause => terms(clause.asDocument()))
      }
      val bounds = sought.flatMap { entry =>
        assert(entry.getString("planSummary").getValue.startsWith("IXSCAN"))
        val command = entry.getDocument("command")
        assert(keys(command.getDocument("hint")))
        assert(command.getNumber("limit").intValue <= 2)
        val filters = terms(command.getDocument("filter"))
        assert(filters.exists(_.get("source") == Doc.text(source.toString)))
        assert(filters.exists(_.get("tail") == Doc.text(tail.toString)))
        filters.flatMap(f => Option(f.getDocument("start", null)))
      }
      assert(bounds.exists(term => Option(term.getNumber("$lte", null)).exists(_.longValue == at - 1)))
      assertEquals(rows(Objects), before)
      assertEquals(primary.window(View.Committed(later), 20, at), "uvwxyz")
    } finally client.close()
  }}

  test("malformed object IDs and ranges, gaps, and missing or short physical bytes fail closed") { setup { s =>
    import s.*
    val o = owner(); mark(o); val t = token(o)
    primary.reserve(o, t, prefix, None)
    val first = primary.append(o, t, 0, "ab"); val second = primary.append(o, t, 2, "cd")
    val view = View.Committed(primary.publish(o, t, 4))
    val original = rows(Objects).find(_.getString("_id").getValue == second.hex).get
    def change(field: String, replacement: org.bson.BsonValue): Unit = store.write { w =>
      val row = original.clone(); row.put(field, replacement); Objects.in(w).put(resealed(binding, row))
    }
    val before = observed.operations
    change("object", Doc.bytes(Array[Byte](1, 2, 3)))
    intercept[ByteFailure.Invalid](primary.window(view, 2, 4))
    change("length", Doc.long(Long.MaxValue))
    intercept[ByteFailure.Invalid](primary.window(view, 2, 4))
    assertEquals(observed.operations, before)
    change("start", Doc.long(1))
    intercept[ByteFailure.Invalid](primary.window(view, 1, 2))
    intercept[ByteFailure.Invalid](primary.window(view, 0, 2))
    change("start", Doc.long(3))
    intercept[ByteFailure.Invalid](primary.window(view, 0, 4))
    store.write(w => Objects.in(w).put(original))
    def physicalErase(id: ObjectId): Unit = assertEquals(observed.tryReclaim(shard)(observed.erase(id)), Some(()))
    physicalErase(second)
    intercept[ByteFailure.Missing](primary.window(view, 0, 4))
    observed.chooseId = _ => Some(second)
    observed.withStaging(t)(observed.put(t, blocks("c")))
    intercept[ByteFailure.Short](primary.window(view, 2, 4))
    assertEquals(primary.window(view, 0, 2), "ab")
    assert(phys().contains(first))
  }}

  test("a stored row whose position was altered never yields bytes: the seek refuses before reading any") { setup { s =>
    import s.*
    def rowOf(id: ObjectId): BsonDocument = rows(Objects).find(_.getString("_id").getValue == id.hex).get
    def put(row: BsonDocument): Unit = store.write(w => Objects.in(w).put(row))
    def drop(id: ObjectId): Unit = store.write(w => { Objects.in(w).delete(id.hex); () })
    def refused(view: View, from: Long, until: Long): Unit = {
      val before = observed.operations
      intercept[ByteFailure.Invalid](primary.window(view, from, until))
      assertEquals(observed.operations, before)
    }
    def build(texts: String*): (ExtentOwner, WriterToken, UUID, Vector[ObjectId]) = {
      val o = owner(); val t = token(o); mark(o)
      val id = primary.reserve(o, t, prefix.copy(epoch = uid()), None)
      var at = 0L
      val made = texts.map { text => val made = primary.append(o, t, at, text); at += text.length; made }.toVector
      (o, t, id, made)
    }
    def shifted(row: BsonDocument, by: Long): BsonDocument = {
      val out = row.clone(); out.put("start", Doc.long(Stored(Objects.name, row).long("start") - by)); out
    }

    // The reviewer's sequence: abcdef, GH, IJ at 0, 6, 8; the last two stored starts reduced by 5, bytes and proofs untouched.
    val (o, t, id, Vector(a, g, i)) = build("abcdef", "GH", "IJ")
    val view = View.Private(o, t, id, 10)
    val (ga, ia) = (rowOf(g), rowOf(i))
    assertEquals(primary.window(view, 3, 4), "d")
    put(shifted(ga, 5)); put(shifted(ia, 5))
    refused(view, 3, 4)
    // A window across rows may read the bytes of an earlier, intact row before it meets the altered one; none is returned.
    intercept[ByteFailure.Invalid](primary.window(view, 0, 10))
    put(ga); put(ia)
    assertEquals(primary.window(view, 3, 4), "d")
    assertEquals(primary.window(view, 0, 10), "abcdefGHIJ")

    // Either altered row alone: the covering row, and the neighbour a seek checks adjacency against.
    put(shifted(ia, 5)); refused(view, 3, 4); refused(view, 9, 10); put(ia)
    put(shifted(ga, 5)); refused(view, 3, 4); refused(view, 7, 8); put(ga)
    assertEquals(primary.window(view, 0, 10), "abcdefGHIJ")

    // An altered length on the covering row, where the seek's bytes would still be the published ones.
    val aa = rowOf(a)
    val shorter = aa.clone(); shorter.put("length", Doc.long(4)); put(shorter)
    refused(view, 1, 2)
    put(aa)
    assertEquals(primary.window(view, 1, 2), "b")

    // An altered object ID: the row names another object whose own proof it carries.
    val (_, _, _, Vector(decoy)) = build("zzzzzz")
    val decoyRaw = rowOf(decoy)
    val decoyRow = Stored(Objects.name, decoyRaw)
    val renamed = aa.clone()
    renamed.put("_id", Doc.text(decoy.hex)); renamed.put("object", Doc.bytes(decoy.bytes)); renamed.put("proof", Doc.bytes(decoyRow.bytes("proof")))
    store.write { w => Objects.in(w).delete(decoy.hex); Objects.in(w).delete(a.hex); Objects.in(w).insert(renamed) }
    refused(view, 3, 4)
    store.write { w => Objects.in(w).delete(decoy.hex); Objects.in(w).insert(aa); Objects.in(w).insert(decoyRaw) }
    assertEquals(primary.window(view, 3, 4), "d")

    // A row moved to another tail: that tail's own bytes and proof, at the start the covering row held.
    val (_, _, _, Vector(_, kl)) = build("abcdef", "KL")
    val moved = rowOf(kl).clone(); moved.put("tail", Doc.text(id.toString))
    store.write { w => Objects.in(w).delete(kl.hex); Objects.in(w).delete(g.hex); Objects.in(w).insert(moved) }
    refused(view, 6, 8)
  }}

  test("authority and a takeover on a second store are rechecked after preparation") { setup { s =>
    import s.*
    val o = owner(); val a = token(o); mark(o)
    val tail = primary.reserve(o, a, prefix, None)
    val kept = primary.append(o, a, 0, "old")
    val second = another(); val b = token(o)
    primary.place.staging(a) {
      val made = primary.place.prepare(a, blocks("stale"))
      unmark(o)
      intercept[Refused](primary.unit(w => primary.place.name(w, o, 3, made)))
      mark(o)
      second.unit(w => second.place.takeOver(w, o, a, b))
      intercept[ByteFailure.Busy](primary.unit(w => primary.place.name(w, o, 3, made)))
    }
    assertEquals(second.window(View.Private(o, b, tail, 3), 0, 3), "old")
    assertEquals(phys().size, 2)
    assertEquals(rows(Objects).size, 1)
    val fresh = second.append(o, b, 3, "new")
    intercept[ByteFailure.Busy](second.unit(w => second.place.takeOver(w, o, b, a)))
    second.retire(o)
    assertEquals(second.next(tail), Some(Candidate(kept, a.generation)))
    assertEquals(second.reclaim(fresh, Some(b.generation)), ReclaimResult.Skipped)
    assertEquals(second.reclaim(kept, Some(a.generation)), ReclaimResult.Erased)
    assertEquals(second.next(tail), Some(Candidate(fresh, b.generation)))
  }}

  test("rollback after preparation or metadata writes leaves unnamed bytes; a lost successful reply replays its marker") { setup { s =>
    import s.*
    val o = owner(); val t = token(o); mark(o)
    primary.reserve(o, t, prefix, None)
    val p = primary.place
    val marker = receipt("accepted", 3)
    def accept(failBeforeName: Boolean, failBeforeCommit: Boolean, loseReply: Boolean): Long = {
      store.read(r => archive.in(r).get("accepted")).map(_.getInt64("end").getValue).getOrElse {
        p.staging(t) {
          val made = p.prepare(t, blocks("yes"))
          if (failBeforeName) throw new Cut
          val end = store.write { w =>
            val view = p.joined(w, cost(marker)) { p.name(w, o, 0, made); p.publish(w, o, t, 3) }
            archive.in(w).insert(marker)
            if (failBeforeCommit) throw new Cut
            view.committedEnd
          }
          if (loseReply) throw lost
          end
        }
      }
    }
    intercept[Cut](accept(true, false, false))
    intercept[Cut](accept(false, true, false))
    assertEquals(phys().size, 2)
    assert(rows(Objects).isEmpty)
    assert(!rows(archive).contains(marker))
    intercept[ByteFailure.Invalid](primary.window(View.Committed(prefix.copy(committedEnd = 3)), 0, 3))
    val failure = intercept[StorageFailure](accept(false, false, true))
    assertEquals(failure.failureClass, StorageFailureClass.OutcomeUnknown)
    val before = observed.operations
    assertEquals(accept(false, false, false), 3L)
    assertEquals(observed.operations, before)
    assertEquals(primary.window(View.Committed(prefix.copy(committedEnd = 3)), 0, 3), "yes")
    assertEquals(rows(Objects).size, 1)
    val named = rows(Objects).map(_.getString("_id").getValue).toSet
    (phys().filterNot(id => named(id.hex))).foreach(id => assertEquals(primary.reclaim(id, Some(t.generation)), ReclaimResult.Skipped))
    assertEquals(phys().size, 3)
  }}

  test("a published object remains live until joined retirement of the epoch, not just removal of the revision") { setup { s =>
    import s.*
    val o = owner(); val t = token(o); mark(o)
    val tail = primary.reserve(o, t, prefix, None)
    val id = primary.append(o, t, 0, "raw")
    val view = primary.publish(o, t, 3)
    val end = ExtentOwner(OwnerIdentity(source, OwnerScope.Epoch, prefix.epoch), 0)
    val revision = receipt("revision", view.committedEnd)
    store.write(w => archive.in(w).insert(revision))
    store.write(w => { archive.in(w).delete("revision"); () })
    primary.retire(o)
    assertEquals(primary.next(tail), None)
    assertEquals(primary.reclaim(id, Some(t.generation)), ReclaimResult.Skipped)
    intercept[Refused](primary.retire(end))
    mark(end)
    primary.retire(end)
    assertEquals(store.read(r => primary.place.tails(r, source, None)), Vector(tail))
    assertEquals(store.read(r => primary.place.epochs(r, source, None)), Vector(view))
    intercept[ByteFailure.Invalid](primary.window(View.Committed(view), 0, 3))
    assertEquals(primary.next(tail), Some(Candidate(id, t.generation)))
    assertEquals(primary.reclaim(id, None), ReclaimResult.Skipped)
    assertEquals(primary.reclaim(id, Some(token(o).generation)), ReclaimResult.Skipped)
    val wrong = opened(fixture.store(), normal, binding.copy(nonce = uid()))
    intercept[ByteFailure.Binding](wrong.reclaim(id, Some(t.generation)))
    assert(phys()(id))
    assertEquals(primary.reclaim(id, Some(t.generation)), ReclaimResult.Erased)
    assertEquals(phys(), Set.empty[ObjectId])
  }}

  test("reclaim cannot enter a writer while same-shard staging is paused beside it") { setup { s =>
    import s.*
    val retired = owner(); mark(retired); val rt = token(retired)
    primary.reserve(retired, rt, prefix, None)
    val dead = primary.append(retired, rt, 0, "dead")
    primary.retire(retired)
    val o = owner(); mark(o); val t = token(o)
    primary.reserve(o, t, prefix, None)
    val second = another()
    val reached = new CountDownLatch(1); val release = new CountDownLatch(1)
    observed.afterPrepare = _ => {
      reached.countDown()
      assert(release.await(UploadHooks.patience.toMillis, TimeUnit.MILLISECONDS))
    }
    val (_, task) = UploadHooks.started("mongo-extent-paused-put") {
      primary.place.staging(t) {
        val prepared = primary.place.prepare(t, blocks("live"))
        primary.unit(w => primary.place.name(w, o, 0, prepared))
      }
    }
    try {
      assert(reached.await(UploadHooks.patience.toMillis, TimeUnit.MILLISECONDS))
      second.beforeCommit = _ => fail("reclaim entered a Mongo write unit beside staging")
      assertEquals(second.reclaim(dead, Some(rt.generation)), ReclaimResult.Busy)
    } finally { release.countDown(); UploadHooks.outcome(task) }
    second.beforeCommit = _ => ()
    assertEquals(second.reclaim(dead, Some(rt.generation)), ReclaimResult.Erased)
    assertEquals(phys().size, 1)
    assertEquals(primary.window(View.Committed(primary.publish(o, t, 4)), 0, 4), "live")
  }}

  test("claim rollback cannot erase and an uncertain committed ticket is confirmed before erasing") { setup { s =>
    import s.*
    val o = owner(); val t = token(o); mark(o)
    val tail = primary.reserve(o, t, prefix, None)
    val id = primary.append(o, t, 0, "gone")
    primary.retire(o)
    val before = rows(Objects)
    val second = another()
    primary.beforeCommit = { case EraseUnit.Claim => throw new Cut; case _ => () }
    intercept[Cut](primary.reclaim(id, Some(t.generation)))
    assertEquals(rows(Objects), before)
    assert(!observed.operations.contains(Operation.Erase(id)))
    primary.beforeCommit = { case EraseUnit.Claim => throw lost; case _ => () }
    intercept[StorageFailure](primary.reclaim(id, Some(t.generation)))
    assert(!observed.operations.contains(Operation.Erase(id)))
    primary.beforeCommit = _ => ()
    primary.afterCommit = { case EraseUnit.Claim => throw lost; case _ => () }
    observed.before = {
      case Operation.Erase(`id`) =>
        val committed = second.read(r => Objects.in(r).get(id.hex)).map(obj(binding, _)).get
        assert(committed.claim.nonEmpty)
      case _ => ()
    }
    assertEquals(primary.reclaim(id, Some(t.generation)), ReclaimResult.Erased)
    assertEquals(primary.next(tail), None)
  }}

  test("erase and ack failure resume on reopened storage and acknowledgement permanently fences the ID") { setup { s =>
    import s.*
    val o = owner(); val t = token(o); mark(o)
    val tail = primary.reserve(o, t, prefix, None)
    val id = primary.append(o, t, 0, "gone")
    val neighbor = primary.append(o, t, 4, "next")
    primary.retire(o)
    observed.before = { case Operation.Erase(`id`) => throw new Cut; case _ => () }
    intercept[Cut](primary.reclaim(id, Some(t.generation)))
    assertEquals(phys(), Set(id, neighbor))
    observed.before = _ => ()
    val second = another()
    second.beforeCommit = { case EraseUnit.Acknowledge => throw new Cut; case _ => () }
    intercept[Cut](second.reclaim(id, Some(t.generation)))
    assertEquals(phys(), Set(neighbor))
    assertEquals(second.next(tail), Some(Candidate(id, t.generation)))
    val reopened = another()
    reopened.afterCommit = { case EraseUnit.Acknowledge => throw lost; case _ => () }
    intercept[StorageFailure](reopened.reclaim(id, Some(t.generation)))
    assertEquals(reopened.next(tail), Some(Candidate(neighbor, t.generation)))
    assertEquals(reopened.reclaim(id, Some(t.generation)), ReclaimResult.Skipped)
    val fresh = token(o); reopened.reserve(o, fresh, prefix, Some(tail))
    observed.chooseId = _ => Some(id)
    reopened.place.staging(fresh) {
      val made = reopened.place.prepare(fresh, blocks("resurrection"))
      intercept[ByteFailure.Collision](reopened.unit(w => reopened.place.name(w, o, 0, made)))
    }
    assertEquals(reopened.reclaim(id, Some(t.generation)), ReclaimResult.Skipped)
    assertEquals(phys(), Set(id, neighbor))
  }}

  test("an in-flight window cannot return bytes from an erased ID that was prepared again") { setup { s =>
    import s.*
    val o = owner(); val t = token(o); mark(o)
    val tail = primary.reserve(o, t, prefix, None)
    val id = primary.append(o, t, 0, "gone")
    val second = another()
    val replacement = owner(); val fresh = token(replacement); mark(replacement)
    second.reserve(replacement, fresh, prefix, None)
    val reached = new CountDownLatch(1); val release = new CountDownLatch(1)
    observed.before = {
      case Operation.Read(`id`, _, _) =>
        reached.countDown()
        if (!release.await(UploadHooks.patience.toMillis, TimeUnit.MILLISECONDS)) throw new IllegalStateException("read was not released")
      case _ => ()
    }
    val (_, task) = UploadHooks.started("mongo-extent-paused-read") {
      primary.window(View.Private(o, t, tail, 4), 0, 4)
    }
    try {
      if (!reached.await(UploadHooks.patience.toMillis, TimeUnit.MILLISECONDS)) fail("window did not reach the byte read")
      second.retire(o)
      assertEquals(second.reclaim(id, Some(t.generation)), ReclaimResult.Erased)
      observed.chooseId = _ => Some(id)
      second.place.staging(fresh) {
        val made = second.place.prepare(fresh, blocks("resurrection"))
        intercept[ByteFailure.Collision](second.unit(w => second.place.name(w, replacement, 0, made)))
      }
      assert(phys()(id))
    } finally release.countDown()
    intercept[ByteFailure.Invalid](UploadHooks.outcome(task))
  }}

  test("partial reads authenticate only the proof blocks that intersect the window") { setup { s =>
    import s.*
    val o = owner(); val t = token(o); mark(o)
    primary.reserve(o, t, prefix, None)
    val before = Array.fill[Byte](ProofBlockBytes - 2)('L'.toByte)
    val across = "ABCD".getBytes(UTF_8)
    val after = Array.fill[Byte](ProofBlockBytes + 3)('Z'.toByte)
    val length = before.length.toLong + across.length + after.length
    val p = primary.place
    p.staging(t) {
      val made = p.prepare(t, BoundedBlocks(length, None, Iterator(before, across, after)))
      primary.unit(w => p.name(w, o, 0, made))
    }
    val view = View.Committed(primary.publish(o, t, length))
    assertEquals(primary.window(view, before.length, before.length + across.length), "ABCD")
    val prior = observed.operations.size
    assertEquals(primary.window(view, length - 1L, length), "Z")
    val ranges = observed.operations.drop(prior).collect { case Operation.Read(_, at, count) => (at, count) }
    val lastBlock = (length % ProofBlockBytes).toInt
    assertEquals(ranges, Vector((length - lastBlock, lastBlock)))
  }}

  test("a joined write refuses document, old-and-new index, and BSON excess before sending any switch writes") { setup { s =>
    import s.*
    val o = owner(); val t = token(o); mark(o)
    primary.reserve(o, t, prefix, None)
    primary.append(o, t, 0, "raw")
    val marker = receipt("joined", 3)
    val snapshot = collections.map(rows)
    val head = store.read(_.head)
    val narrow = Vector(Budget(UnitBounds(3, 100), normal.bytes), Budget(UnitBounds(20, 10), normal.bytes),
      Budget(UnitBounds(20, 100), cost(marker).bytes))
    narrow.foreach { budget =>
      val p = opened(fixture.store(), budget, binding).place
      def sent = fixture.db.ran("insert") + fixture.db.ran("update")
      val before = sent
      val refused = intercept[StorageFailure](store.write { w =>
        p.joined(w, cost(marker)) { p.publish(w, o, t, 3) }
        archive.in(w).insert(marker)
      })
      assertEquals(refused.failureClass, StorageFailureClass.UnitTooLarge)
      assertEquals(sent, before)
      assertEquals(store.read(_.head), head)
      assertEquals(collections.map(rows), snapshot)
      assert(!rows(archive).contains(marker))
    }
    store.write { w =>
      primary.place.joined(w, cost(marker)) { primary.place.publish(w, o, t, 3) }
      archive.in(w).insert(marker)
    }
    assertEquals(primary.window(View.Committed(prefix.copy(committedEnd = 3)), 0, 3), "raw")
  }}
}
