package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.UploadPhase
import ponygirls.mongodb.WriteUnit

/** What a purge does to the files of its source: from its commit nothing is readable, its maintenance removes
  * everything in bounded, resumable units, and an upload that was in flight cannot bring a byte back. */
final class MongoFilePurgeTest extends munit.FunSuite {
  import UploadFixtures.*
  private val step = 128
  private val limits = Limits.production.copy(content = ContentLimits.production.copy(rawBytes = step, unitBytes = 512))
  private val config = Fixtures.config()
  private val first = header(1) ++ pi("m1", "s", "user", "q" * (4 * step), 1)
  private val delta = pi("m2", "m1", "assistant", "a" * (4 * step), 2)
  private val owned = Vector(RawStrides.collection, Heads.collection, Pieces.collection, Revisions.collection, Ingests.collection,
    UploadRows.parts, UploadRows.bytes.collection, UploadRows.messageIds)

  private def started(fixture: MongoFixture, seam: UnitSeam): MongoStorage = {
    val storage = fixture.storage(fixture.store(), config, limits, seam)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage
  }
  private def left(fixture: MongoFixture): Map[String, Int] = owned.map(collection => collection.name -> fixture.db.rows(collection.name).size).toMap
  private def nothing(fixture: MongoFixture): Unit = assertEquals(left(fixture).filter(_._2 > 0), Map.empty[String, Int])

  test("from the commit of a purge no raw byte and no staged byte of the source is readable, and its maintenance removes them in bounded units that a stop does not undo") { MongoFixture { fixture =>
    var strides = 0
    var removed = Vector.empty[Int]
    var stop = true
    final class Stopped extends RuntimeException
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = if (name == "deletePurged") {
        val now = fixture.db.rows(RawStrides.collection.name).size
        removed :+= strides - now
        strides = now
        if (stop) { stop = false; throw new Stopped }
      }
    }
    val storage = started(fixture, seam)
    val uploads = storage.uploads(config, UploadPolicy.production)
    val identity = source()
    val committed = uploads.open("a", declaration(identity, 0, first, None)).uploadId
    send(uploads, "a", committed, part(0, first))
    val receipt = uploads.commit("a", committed)
    val open = uploads.open("a", declaration(identity, 1, first ++ delta, Some(first))).uploadId
    send(uploads, "a", open, part(0, delta))
    val files = storage.raws(8)
    val pin = files.pin("a", _ => (), receipt.sessionId, 1, 0)
    assertEquals(files.window("a", _ => (), pin, 0L, 8L).toList, first.raw.getBytes("UTF-8").take(8).toList)
    val before = left(fixture)
    assert((owned.map(_.name).toSet - Ingests.collection.name).forall(before(_) > 0), s"before the purge every collection of files holds something: $before")
    assert(before(RawStrides.collection.name) > limits.content.unitBytes / limits.content.rawBytes, "the raw files take several units to remove")
    strides = before(RawStrides.collection.name)

    assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId)))

    assertEquals(left(fixture), before, "the purge's unit deletes no file document")
    assertEquals(List(code(files.window("a", _ => (), pin, 0L, 8L)), code(files.raw("a", receipt.sessionId, None)), code(files.pin("a", _ => (), receipt.sessionId, 1, 0).windowBytes)),
      List.fill(3)("not-found"), "no raw byte is read once the purge has committed")
    val aborted = uploads.status("a", open)
    assertEquals((aborted.phase, aborted.failure), (UploadPhase.Aborted, Some(Uploads.purged)))
    assertEquals(List(code(send(uploads, "a", open, part(1, delta))), code(uploads.commit("a", open))), List("gone", "gone"),
      "no staged byte is read by a commit of the ended attempt")

    intercept[Stopped](storage.maintenance.deletePurged.unsafeRunSync())
    assertEquals(removed.size, 1)
    val partial = left(fixture)
    assert(partial.values.sum < before.values.sum && partial.values.sum > 0, s"one unit removed some of the files, not all: $partial")
    val reopened = fixture.storage(fixture.store(), config, limits, seam)
    reopened.maintenance.deletePurged.unsafeRunSync()
    assert(removed.size > 2, s"the removal took ${removed.size} units")
    assert(removed.forall(_ <= limits.content.unitBytes / limits.content.rawBytes), s"a unit removes strides within the byte cap of a unit: $removed")
    nothing(fixture)
    assertEquals(reopened.reading(unit => UploadRows.get(unit, open).map(a => (a.phase, a.cleaned))), Some((UploadPhase.Aborted, true)))
  }}

  test("a commit that is between its copy units when the purge commits fails at its next unit and brings no byte back") { MongoFixture { fixture =>
    var purging = Option.empty[() => Unit]
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = if (name == Ingest.ContentUnit) purging.foreach { purge => purging = None; purge() }
    }
    val storage = started(fixture, seam)
    val uploads = storage.uploads(config, UploadPolicy.production)
    val identity = source()
    val created = uploads.open("a", declaration(identity, 0, first, None)).uploadId
    send(uploads, "a", created, part(0, first))
    val receipt = uploads.commit("a", created)
    val appended = uploads.open("a", declaration(identity, 1, first ++ delta, Some(first))).uploadId
    send(uploads, "a", appended, part(0, delta))
    purging = Some(() => assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId))))

    assertEquals(code(uploads.commit("a", appended)), "gone")
    assertEquals(purging, None, "the purge committed between two units of the commit")
    val tail = left(fixture)
    assert(tail("ch_raw") > 0, s"the copy unit before the purge left its bytes in the source's tail: $tail")
    storage.maintenance.deletePurged.unsafeRunSync()
    nothing(fixture)
    assertEquals(code(uploads.commit("a", appended)), "gone", "a repeated commit does not bring the bytes back either")
    nothing(fixture)
  }}
}
