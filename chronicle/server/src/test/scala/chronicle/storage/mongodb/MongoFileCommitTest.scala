package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.{ContentView, Message}
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.mongodb.{MongoStore, WriteUnit}

final class MongoFileCommitTest extends munit.FunSuite {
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
}
