package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.UploadPhase
import java.util.UUID
import ponygirls.mongodb.{Stored, WriteUnit}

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

  private def started(fixture: MongoFixture, seam: UnitSeam, using: Limits): MongoStorage = {
    val storage = fixture.storage(fixture.store(), config, using, seam)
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
    val storage = started(fixture, seam, limits)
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
    val storage = started(fixture, seam, limits)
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

  test("one byte cap holds for a whole unit of the purge's maintenance: raw strides, staged bytes, pieces, heads and revision rows together") { MongoFixture { fixture =>
    val capped = ContentLimits.production.copy(pieceBytes = 1024, foldBytes = 2048, rawBytes = 1024, unitBytes = 200000L)
    val small = Limits.production.copy(content = capped)
    var weights = Vector.empty[(Long, Long)]
    def weight: (Long, Long) = {
      def rows(collection: Collection): Vector[org.bson.BsonDocument] = fixture.db.rows(collection.name).toVector
      def each(collection: Collection, size: Long): (Long, Long) = (rows(collection).size.toLong, rows(collection).size * size)
      val parts = Vector(each(RawStrides.collection, capped.strideDocument), each(UploadRows.bytes.collection, capped.strideDocument),
        each(Pieces.collection, math.max(capped.pieceDocument, UploadCommit.RestPieceDocument)), each(Revisions.collection, ponygirls.mongodb.MongoStore.DocumentBytes),
        each(UploadRows.parts, UploadRows.NameBytes), each(UploadRows.messageIds, UploadRows.NameBytes))
      val heads = rows(Heads.collection).map(head => Stored(Heads.collection.name, head).long(Heads.Bytes))
      (parts.map(_._1).sum + heads.size, parts.map(_._2).sum + heads.sum)
    }
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = if (name == "deletePurged") weights :+= weight
    }
    val storage = started(fixture, seam, small)
    val uploads = storage.uploads(config, UploadPolicy.production)
    val identity = source()
    val big = header(1) ++ pi("m1", "s", "user", "q" * (5 * 1024), 1)
    val created = uploads.open("a", declaration(identity, 0, big, None)).uploadId
    send(uploads, "a", created, part(0, big))
    val receipt = uploads.commit("a", created)
    val more = pi("m2", "m1", "assistant", "a" * 2300, 2)
    val open = uploads.open("a", declaration(identity, 1, big ++ more, Some(big))).uploadId
    send(uploads, "a", open, part(0, more))
    assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId)))
    val start = weight
    assert(start._2 > 6L * capped.strideDocument, s"raw and staging together exceed a unit's cap several times: $start")
    storage.maintenance.deletePurged.unsafeRunSync()
    nothing(fixture)
    val sizes = (start +: weights).zip(weights).map((before, after) => (before._1 - after._1, before._2 - after._2)).filter(_._1 > 0)
    assert(sizes.size > 5 && sizes.forall((documents, bytes) => bytes <= capped.unitBytes || documents == 1),
      s"no unit of the purge removes more than the unit's bytes (documents, bytes counted at their largest): $sizes")
  }}

  test("the lookup of an attempt that is not cleaned examines no more of the index than one entry, however long the cleaned history of the key is") { MongoFixture { fixture =>
    val storage = started(fixture, UnitSeam.none, limits)
    val uploads = storage.uploads(config, UploadPolicy.production)
    val identity = source()
    val created = uploads.open("a", declaration(identity, 0, first, None)).uploadId
    send(uploads, "a", created, part(0, first))
    val receipt = uploads.commit("a", created)
    val history = 300
    storage.writing { unit =>
      val attempt = UploadRows.get(unit, created).get
      (1 to history).foreach(number => UploadRows.put(unit, attempt.copy(id = UUID.randomUUID(), attempt = attempt.attempt + number, cleaned = true)))
    }
    storage.maintenance.sweepUploads.unsafeRunSync()
    assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId)))
    val statements = MongoFileCommitTest.profiled(fixture, UploadRows.attempts.name)(storage.maintenance.deletePurged.unsafeRunSync())
    nothing(fixture)
    val lookups = statements.filter(statement => statement.getString("op").getValue == "query" && statement.getDocument("command").getDocument("filter", new org.bson.BsonDocument()).toJson.contains("cleaned"))
    assert(lookups.size >= 2, "the purge looked for an uncleaned attempt, and again for the last miss")
    assert(lookups.forall(probe => probe.getNumber("keysExamined").intValue <= 1 && probe.getNumber("docsExamined").intValue <= 1), lookups.map(_.toJson).mkString("\n"))
    assertEquals(storage.reading(unit => UploadRows.uncleaned(unit, "a", Uploads.sourceKey(identity))), None)
  }}

  test("the removal keeps the unit's documents and index entries as it keeps its bytes: a purge under bounds of a few documents") { MongoFixture { fixture =>
    val bounds = UnitBounds(documents = 16, indexEntries = 64)
    val small = limits.copy(unit = bounds)
    val all = owned.filterNot(_ == Ingests.collection)
    var held = Vector.empty[(Int, Int)]
    def counts: (Int, Int) = {
      val rows = all.map(collection => fixture.db.rows(collection.name).size -> collection.entries)
      (rows.map(_._1).sum, rows.map((count, entries) => count * entries).sum)
    }
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def part(part: StagedPart): Unit = ()
      def left(name: String): Unit = if (name == "deletePurged") held :+= counts
    }
    val storage = started(fixture, seam, small)
    val uploads = storage.uploads(config, UploadPolicy.production)
    val identity = source()
    val created = uploads.open("a", declaration(identity, 0, first, None)).uploadId
    send(uploads, "a", created, part(0, first))
    val receipt = uploads.commit("a", created)
    val open = uploads.open("a", declaration(identity, 1, first ++ delta, Some(first))).uploadId
    send(uploads, "a", open, part(0, delta))
    assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId)))
    val start = counts
    assert(start._1 > bounds.documents, s"more documents than a unit may delete: $start")
    storage.maintenance.deletePurged.unsafeRunSync()
    nothing(fixture)
    val removed = (start +: held).zip(held).map((before, after) => (before._1 - after._1, before._2 - after._2))
    assert(removed.size > 1 && removed.forall((documents, entries) => documents <= bounds.documents && entries <= bounds.indexEntries), s"documents and index entries removed by each unit: $removed")
  }}
}
