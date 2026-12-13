package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{ContentView, Message, UploadPhase}
import cats.effect.unsafe.implicits.global
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.mongodb.{Doc, MongoStore, Query, WriteUnit}

final class MongoFileCommitTest extends munit.FunSuite with MongoContentFixtures {
  import MongoFileCommitTest.profiled
  /** Beyond what a command may carry (a document's 16 MiB and 16 KiB for the command around it). */
  private val ParentBytes = 18 * 1024 * 1024

  test("an interrupted multi-unit upload publishes nothing; replay copies it again, including a window across two byte pieces") { MongoFixture { fixture =>
    final class Interrupted extends RuntimeException
    val config = Fixtures.config()
    val step = 128
    val limits = Limits.production.copy(content = ContentLimits.production.copy(rawBytes = step, unitBytes = 512))
    var commits = 0
    var interrupt = true
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = if (name == Ingest.ContentUnit && interrupt) { commits += 1; throw new Interrupted }
    }
    val storage = fixture.storage(fixture.store(), config, limits, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val uploads = storage.uploads(config, UploadPolicy.production)
    val raw = UploadFixtures.Content(List(s"""{"data":"${"abc🐎" * step}"}"""), Nil)
    val id = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, raw, None)).uploadId
    UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, raw))
    intercept[Interrupted](uploads.commit("a", id))
    assertEquals(commits, 1)
    assertEquals(uploads.status("a", id).receivedParts, 1)
    assert(fixture.db.rows("ch_sources").isEmpty)
    assert(fixture.db.rows("ch_revisions").isEmpty)
    assert(fixture.db.rows("ch_jobs").isEmpty)
    assert(fixture.db.rows("ch_raw").nonEmpty, "the interruption followed a committed copy unit")
    interrupt = false
    val receipt = uploads.commit("a", id)
    assertEquals(uploads.commit("a", id), receipt)
    val files = storage.raws(8)
    val pin = files.pin("a", _ => (), receipt.sessionId, 1, 0)
    val (from, until) = (step - 4, step + 4)
    assertEquals(files.window("a", _ => (), pin, from.toLong, until.toLong).toList, raw.raw.getBytes(UTF_8).slice(from, until).toList)
  }}

  test("a large part may have a message whose fields other than text exceed a BSON document") { MongoFixture { fixture =>
    val config = Fixtures.config().copy(maxRecordBytes = 8L * 1024 * 1024)
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val uploads = storage.uploads(config, UploadPolicy.production)
    val timestamp = "x" * (MongoStore.DocumentBytes + 1)
    val stored = Message("large", None, "user", "note", Some(timestamp), 0)
    val content = UploadFixtures.Content(List("{}"), List(stored))
    val open = UploadFixtures.declaration(UploadFixtures.source(), 0, content, None)
    val id = uploads.open("a", open).uploadId
    UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, content))
    val receipt = uploads.commit("a", id)
    val page = storage.messages("a", receipt.sessionId, 0, 1, Some(ContentView(1, None)), ReadBudget.unrestricted)
    assertEquals(page.messages.map(m => (m.id, m.text, m.timestamp.map(_.length))), List((stored.id, stored.text, Some(timestamp.length))))
    assert(page.messages.head.timestamp.contains(timestamp))
  }}

  test("a parent id larger than a BSON command can be missing from the base, and is recorded as a content mismatch") { MongoFixture { fixture =>
    val config = Fixtures.config().copy(maxRecordBytes = 8L * 1024 * 1024)
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val uploads = storage.uploads(config, UploadPolicy.production)
    val source = UploadFixtures.source()
    val base = UploadFixtures.Content(List("{}"), Nil)
    storage.ingest("a", UploadFixtures.request(source, 0, base))
    val delta = UploadFixtures.Content(List("{}"), List(Message("m", Some("x" * ParentBytes), "user", "note", None, 1)))
    val id = uploads.open("a", UploadFixtures.declaration(source, 1, base ++ delta, Some(base))).uploadId
    UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, delta))
    assertEquals(intercept[DomainError](uploads.commit("a", id)).code, "content-mismatch")
    assertEquals(uploads.status("a", id).phase, UploadPhase.Failed)
  }}

  /** A part of three messages and a long record, copied in several units under small limits, whose lease passes once a
    * copy unit has written both its bytes and its names: the part is then refused `upload-expired`. `clearing` runs
    * inside each unit that removes the refused writer's staging, after its work and before its commit. */
  private final class ExpiringPart(fixture: MongoFixture) {
    private val config = Fixtures.config()
    private val limits = Limits.production.copy(content = ContentLimits.production.copy(rawBytes = 128, unitBytes = 512))
    private var expired = false
    var clearing: () => Unit = () => ()
    private val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A =
        if (name == MongoUploads.PartClearUnit) { unit => val done = work(unit); clearing(); done } else work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = if (name == MongoUploads.PartCopyUnit && !expired && fixture.db.rows("ch_upload_bytes").nonEmpty && fixture.db.rows("ch_upload_message_ids").nonEmpty) {
        expired = true
        storage.writing { unit => val attempt = UploadRows.get(unit, id).get; UploadRows.put(unit, attempt.copy(expires = unit.now)) }
      }
    }
    val storage: MongoStorage = fixture.storage(fixture.store(), config, limits, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val uploads: UploadStore = storage.uploads(config, UploadPolicy.production)
    private val content = UploadFixtures.Content(List(s"""{"data":"${"abc" * 512}"}"""), List.tabulate(3)(i => Message(s"m$i", None, "user", "note", None, 0)))
    lazy val id: java.util.UUID = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, content, None)).uploadId
    def send(): DomainError = intercept[DomainError](UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, content)))
    def staged: (Int, Int) = (fixture.db.rows("ch_upload_bytes").size, fixture.db.rows("ch_upload_message_ids").size)
  }

  test("a refused multipart copy loses physical staging when its lease ends after its copy units") { MongoFixture { fixture =>
    val part = new ExpiringPart(fixture)
    import part.*
    assertEquals(send().code, "upload-expired")
    assertEquals(staged, (0, 0))
    val stored = storage.reading(unit => UploadRows.get(unit, id).get)
    assertEquals((stored.phase, stored.parts, stored.partWriter), (UploadPhase.Open, 0, None))
  }}

  test("a refused multipart copy whose clean-up meets a concurrent writer answers its refusal, leaves its staging unreadable, and the sweep removes it") { MongoFixture { fixture =>
    val part = new ExpiringPart(fixture)
    import part.*
    val other = fixture.storage(fixture.store(), Fixtures.config(), Limits.production, UnitSeam.none)
    var met = 0
    clearing = () => { met += 1; other.writing { unit => Sharing.members.in(unit).put(Doc("_id" -> Doc.text("concurrent"), "group" -> Doc.text("g"), "user" -> Doc.text("u"))) } }
    assertEquals(send().code, "upload-expired")
    assertEquals(met, 1, "the clean-up is attempted once")
    val (bytes, names) = staged
    assert(bytes > 0 && names > 0, "the staging stays")
    assertEquals(fixture.db.rows("ch_upload_parts"), Vector.empty, "no marker names a writer of the staging, and a piece is read only under the writer of a marker")
    assertEquals(storage.reading(unit => UploadRows.stagedMessageCount(unit, id, 1)), 0, "no staged name counts where its part was not accepted")
    storage.maintenance.sweepUploads.unsafeRunSync()
    assertEquals(staged, (0, 0))
  }}

  test("sweep removes an upload tail whose next writer interrupted after takeover, and scrubs the attempt's hash state") { MongoFixture { fixture =>
    final class Interrupted extends RuntimeException
    val config = Fixtures.config()
    var interrupt = Option.empty[String]
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = if (interrupt.contains(name)) throw new Interrupted
    }
    val storage = fixture.storage(fixture.store(), config, Limits.production, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val uploads = storage.uploads(config, UploadPolicy.production)
    val key = UploadFixtures.source()
    val content = UploadFixtures.Content(List("{}"), Nil)
    val id = uploads.open("a", UploadFixtures.declaration(key, 0, content, None)).uploadId
    UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, content))
    interrupt = Some(Ingest.ContentUnit)
    intercept[Interrupted](uploads.commit("a", id))
    assert(storage.reading(unit => UploadRows.get(unit, id).get.rawState.length > 40), "a partial hash block retains literal raw bytes")
    uploads.abort("a", id)
    interrupt = Some(Ingest.FirstUnit)
    val request = UploadFixtures.request(key, 0, content)
    intercept[Interrupted](storage.ingest("a", request))
    assert(fixture.db.rows("ch_raw").nonEmpty)
    storage.maintenance.sweepUploads.unsafeRunSync()
    assert(fixture.db.rows("ch_raw").isEmpty, "takeover must not orphan the upload's unnamed bytes")
    assert(fixture.db.rows("ch_upload_bytes").isEmpty)
    assert(storage.reading(unit => UploadRows.get(unit, id).get.rawState.isEmpty), "the terminal hash state must not retain raw bytes")
    interrupt = None
    val receipt = storage.ingest("a", request)
    assertEquals(storage.raws(8).raw("a", receipt.sessionId, None).files.head.content, content.raw)
  }}

  test("a committed upload retains its receipt and digest after purge, but none of its bytes") { MongoFixture { fixture =>
    val store = new MongoContractStore(Fixtures.config(), fixture)
    store.lifecycle.start(store.declaration(store.config), _ => ())
    val uploads = store.uploads(store.config, UploadPolicy.production)
    val content = UploadFixtures.Content(List("{}"), Nil)
    val open = UploadFixtures.declaration(UploadFixtures.source(), 0, content, None)
    val id = uploads.open("a", open).uploadId
    val part = UploadFixtures.part(0, content)
    UploadFixtures.send(uploads, "a", id, part)
    val receipt = uploads.commit("a", id)
    store.purge(receipt.sessionId)
    store.maintenance.deletePurged.unsafeRunSync()
    store.maintenance.sweepUploads.unsafeRunSync()
    assert(fixture.db.rows("ch_raw").isEmpty)
    assert(fixture.db.rows("ch_upload_bytes").isEmpty)
    assertEquals(fixture.db.rows("ch_uploads").head.getBinary("sha").getData.length, 0)
    assertEquals(uploads.open("a", open).lastPartSha256, Some(part.sha256))
    assertEquals(uploads.commit("a", id), receipt)
  }}

  test("a retained terminal attempt retires sparse markers before its header without touching a competing intent") { MongoFixture { fixture =>
    import MongoTransferArchiveReceiptsAdmission as Admission
    import MongoTransferArchiveReceiptsCases.{ended, empty, marker, none, terminal}
    import chronicle.storage.transfer.Manifest.Terminal
    val storage = started(fixture)
    val src = UploadFixtures.source()
    val data = UploadFixtures.Content(List("{}"), Nil)
    val old = UploadFixtures.declaration(src, 0, data, None)
    val (header, supplied) = terminal(old, empty, data, Terminal.Aborted, 7, time = ended)
    val a = Admission.terminal(header, supplied, none)
    val ordinals = Vector(0, 2, 3, 5, 6)
    val markers = ordinals.map(i => marker(a.id, i, if (i == 0) data else empty, data))
    storage.writing { unit =>
      UploadRows.insertTerminal(unit, a)
      markers.foreach(p => UploadRows.insertTerminalPart(unit, a, Admission.marker(a, p)))
    }
    val other = storage.uploads(config, UploadPolicy.production)
    var retained = Vector.empty[(Int, Option[String])]
    var next = Option.empty[java.util.UUID]
    val sent = UploadFixtures.part(0, data)
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = if (name == UploadSweep.Unit) {
        if (storage.reading(unit => UploadRows.get(unit, a.id).nonEmpty)) {
          val remaining = fixture.db.rows(UploadRows.parts.name).count(_.getString("_id").getValue.startsWith(a.id.toString + "/"))
          retained :+= remaining -> other.status("a", a.id).lastPartSha256
          if (next.isEmpty) {
            val competing = other.open("a", UploadFixtures.declaration(src, 0, data, None)).uploadId
            UploadFixtures.send(other, "a", competing, sent)
            next = Some(competing)
          }
        }
      }
    }
    val narrow = beside(fixture, Limits.production.copy(unit = UnitBounds(4, 30)), seam)
    narrow.maintenance.sweepUploads.unsafeRunSync()
    assertEquals(retained, Vector(3 -> Some(markers.last.sha256), 1 -> Some(markers.last.sha256), 0 -> None))
    assertEquals(intercept[DomainError](other.status("a", a.id)).code, "not-found")
    assertEquals(other.status("a", next.get).lastPartSha256, Some(sent.sha256))
    assertEquals(other.commit("a", next.get).revision, 1)
  }}

  /** An upload of three parts, each a message whose timestamp is 12 MiB (supported, and 36 MiB with its siblings
    * beyond a unit's bytes), whose commit stopped after its second copy unit: three heads are in the unnamed tail. */
  private final class LargeTail(fixture: MongoFixture) {
    final class Interrupted extends RuntimeException
    private val timestamp = "x" * (12 * 1024 * 1024)
    private var copies = 0
    var seen: String => Unit = _ => ()
    private val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = {
        if (name == Ingest.ContentUnit) { copies += 1; if (copies == 2) throw new Interrupted }
        seen(name)
      }
    }
    private val config = Fixtures.config()
    val storage: MongoStorage = fixture.storage(fixture.store(), config, Limits.production, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val uploads: UploadStore = storage.uploads(config, UploadPolicy.production)
    val source: chronicle.api.SourceIdentity = UploadFixtures.source()
    private val pieces = List.tabulate(3)(i => UploadFixtures.Content(List("{}"), List(Message(s"m$i", None, "user", "note", Some(timestamp), i))))
    val open: chronicle.api.UploadOpen = UploadFixtures.declaration(source, 0, pieces.reduce(_ ++ _), None)
    val id: java.util.UUID = uploads.open("a", open).uploadId
    pieces.zipWithIndex.foreach((part, ordinal) => UploadFixtures.send(uploads, "a", id, UploadFixtures.part(ordinal, part)))
    intercept[Interrupted](uploads.commit("a", id))
    def heads: Long = storage.reading(unit => Heads.collection.in(unit).count(Query.all.filter, None))
    /** The heads that are left after each unit named `name` that `work` runs. */
    def headsAfter(name: String)(work: => Unit): Vector[Long] = {
      var remaining = Vector.empty[Long]
      seen = unit => if (unit == name) remaining :+= heads
      work
      remaining
    }
  }

  test("sweeping an interrupted commit clears large supported message heads in byte-bounded pages") { MongoFixture { fixture =>
    val tail = new LargeTail(fixture)
    import tail.*
    uploads.abort("a", id)
    assertEquals(heads, 3L)
    assertEquals(headsAfter(UploadSweep.Unit)(storage.maintenance.sweepUploads.unsafeRunSync()).distinct, Vector(1L, 0L), "the first bounded page removes two of the three 12 MiB heads")
    assert(fixture.db.rows("ch_raw").isEmpty)
    assert(fixture.db.rows("ch_upload_bytes").isEmpty)
  }}

  test("a direct ingest that takes over a large unnamed tail clears it in byte-bounded pages") { MongoFixture { fixture =>
    val tail = new LargeTail(fixture)
    import tail.*
    uploads.abort("a", id)
    assertEquals(heads, 3L)
    val request = UploadFixtures.request(source, 0, UploadFixtures.Content(List("{}"), Nil))
    assertEquals(headsAfter(Ingest.ClearingUnit)(storage.ingest("a", request)).distinct, Vector(1L, 0L))
  }}

  test("a repeated commit clears the large unnamed tail of its interrupted attempt in byte-bounded pages") { MongoFixture { fixture =>
    val tail = new LargeTail(fixture)
    import tail.*
    assertEquals(heads, 3L)
    assertEquals(headsAfter(Ingest.ClearingUnit)(uploads.commit("a", id)).take(2), Vector(1L, 0L))
  }}

  test("the parents of a delta that name base messages are looked up in batches, not one read for each") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val uploads = storage.uploads(config, UploadPolicy.production)
    val source = UploadFixtures.source()
    val parents = 3 * UploadRows.LookupIds
    val base = UploadFixtures.Content(List("{}"), List.tabulate(parents)(i => Message(s"b$i", None, "user", "note", None, 0)))
    storage.ingest("a", UploadFixtures.request(source, 0, base))
    val delta = UploadFixtures.Content(List("{}"), List.tabulate(parents)(i => Message(s"d$i", Some(s"b$i"), "user", "note", None, 1)))
    val id = uploads.open("a", UploadFixtures.declaration(source, 1, base ++ delta, Some(base))).uploadId
    UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, delta))
    val statements = sent(fixture)(assertEquals(uploads.commit("a", id).revision, 2))
    assert(statements.count(_.named == "ch_messages query") <= 3 * parents / UploadRows.LookupIds, statements.groupBy(_.named).view.mapValues(_.size).toMap.toString)
  }}

  test("the unit that names a committed upload deletes nothing; its private parts are removed by the clearing that follows") { MongoFixture { fixture =>
    val config = Fixtures.config()
    var units = Vector.empty[String]
    var atNaming = Option.empty[((Int, Int), Boolean)]
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = {
        units :+= name
        if (name == MongoUploads.CommitUnit) atNaming = Some((fixture.db.rows("ch_upload_bytes").size, fixture.db.rows("ch_upload_message_ids").size) -> fixture.db.rows("ch_uploads").forall(_.getBoolean("cleaned").getValue))
      }
    }
    val storage = fixture.storage(fixture.store(), config, Limits.production, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val uploads = storage.uploads(config, UploadPolicy.production)
    val content = UploadFixtures.Content(List("{}"), List(Message("m", None, "user", "note", None, 0)))
    val id = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, content, None)).uploadId
    UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, content))
    val before = fixture.db.rows("ch_upload_bytes").size
    uploads.commit("a", id)
    assert(before > 0)
    assertEquals(atNaming, Some(((before, 1), false)), "the naming unit left the staging and the attempt not cleaned")
    val after = units.dropWhile(_ != MongoUploads.CommitUnit).tail
    assert(after.nonEmpty && after.forall(_ == UploadSweep.Unit), after.toString)
    assertEquals((fixture.db.rows("ch_upload_bytes"), fixture.db.rows("ch_upload_message_ids"), fixture.db.rows("ch_upload_parts")), (Vector.empty, Vector.empty, Vector.empty))
    assert(storage.reading(unit => UploadRows.get(unit, id).get.cleaned))
  }}

  test("a clean-up of many large heads deletes within the unit's bytes at every pass, makes progress, and reads no document to count them") { MongoFixture { fixture =>
    final class Interrupted extends RuntimeException
    val config = Fixtures.config()
    val limits = Limits.production.copy(content = ContentLimits.production.copy(unitBytes = 16 * 1024))
    var contents = 0
    var passes = Vector.empty[(Long, Long)]
    def heads: (Long, Long) = { val rows = fixture.db.rows("ch_messages"); (rows.size.toLong, rows.map(ContentRows.size).sum) }
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = {
        if (name == Ingest.ContentUnit) { contents += 1; if (contents == 6) throw new Interrupted }
        if (name == Ingest.ClearingUnit) passes :+= heads
      }
    }
    val storage = fixture.storage(fixture.store(), config, limits, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val source = UploadFixtures.source()
    val stamp = "9" * 3000
    val large = UploadFixtures.Content(List("{}"), List.tabulate(30)(i => Message(s"m$i", None, "user", "note", Some(stamp), 0)))
    intercept[Interrupted](storage.ingest("a", UploadFixtures.request(source, 0, large)))
    val (count, bytes) = heads
    assert(count > 10 && bytes > 3L * limits.content.unitBytes, s"a tail of $count heads, $bytes bytes")
    val small = UploadFixtures.Content(List("{}"), Nil)
    val statements = profiled(fixture, "ch_messages")(storage.ingest("a", UploadFixtures.request(source, 0, small)))
    val sizes = (count, bytes) +: passes
    // A pass that deletes no head deletes pieces, which a clean-up counts at their maximum: one a unit under these limits.
    val deleted = sizes.zip(sizes.tail).map((before, after) => before._2 - after._2).filter(_ > 0)
    assert(deleted.size > 3 && deleted.forall(_ <= limits.content.unitBytes), s"each pass deletes within the unit's bytes: $deleted")
    assertEquals(sizes.last, (0L, 0L))
    val probes = statements.filter(statement => statement.getString("op").getValue == "query" && statement.getDocument("command").getDocument("hint", new org.bson.BsonDocument()).containsKey("bytes"))
    assert(probes.nonEmpty)
    assert(probes.forall(probe => probe.getNumber("docsExamined").intValue == 0 && probe.getNumber("keysExamined").intValue <= UnitBounds.production.documents + 1), probes.map(_.toJson).mkString("\n"))
  }}
}

private[mongodb] object MongoFileCommitTest {
  /** The profiler's records of the statements on `collection` while `work` runs. */
  def profiled(fixture: MongoFixture, collection: String)(work: => Unit): Vector[org.bson.BsonDocument] = {
    val client = com.mongodb.client.MongoClients.create(fixture.db.server.uri)
    try {
      val database = client.getDatabase(fixture.db.name)
      def level(value: Int): Unit = { database.runCommand(new org.bson.BsonDocument("profile", new org.bson.BsonInt32(value))); () }
      database.getCollection("system.profile").drop()
      level(2)
      try work finally level(0)
      import scala.jdk.CollectionConverters.*
      database.getCollection("system.profile", classOf[org.bson.BsonDocument]).find().asScala.toVector.filter(_.getString("ns").getValue == s"${fixture.db.name}.$collection")
    } finally client.close()
  }
}
