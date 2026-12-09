package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{ContentView, Message, UploadPhase}
import cats.effect.unsafe.implicits.global
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.mongodb.{MongoStore, Query, WriteUnit}

final class MongoFileCommitTest extends munit.FunSuite with MongoContentFixtures {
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

  test("a refused multipart copy loses physical staging when its lease ends after its first copy unit") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val limits = Limits.production.copy(content = ContentLimits.production.copy(rawBytes = 128, unitBytes = 512))
    var expiring = Option.empty[() => Unit]
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = if (name == MongoUploads.PartCopyUnit) expiring.foreach { pass => expiring = None; pass() }
    }
    val storage = fixture.storage(fixture.store(), config, limits, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val uploads = storage.uploads(config, UploadPolicy.production)
    val content = UploadFixtures.Content(List(s"""{"data":"${"abc" * 512}"}"""), Nil)
    val id = uploads.open("a", UploadFixtures.declaration(UploadFixtures.source(), 0, content, None)).uploadId
    expiring = Some(() => storage.writing { unit =>
      val attempt = UploadRows.get(unit, id).get
      assert(fixture.db.rows("ch_upload_bytes").nonEmpty, "a copy unit committed before expiry")
      UploadRows.put(unit, attempt.copy(expires = unit.now))
    })
    assertEquals(intercept[DomainError](UploadFixtures.send(uploads, "a", id, UploadFixtures.part(0, content))).code, "upload-expired")
    assert(fixture.db.rows("ch_upload_bytes").isEmpty)
    assert(fixture.db.rows("ch_upload_message_ids").isEmpty)
    val stored = storage.reading(unit => UploadRows.get(unit, id).get)
    assertEquals((stored.phase, stored.parts, stored.partWriter), (UploadPhase.Open, 0, None))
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
}
