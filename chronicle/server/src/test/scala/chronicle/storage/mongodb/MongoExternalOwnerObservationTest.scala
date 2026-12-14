package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.storage.files.ObservedImmutableBytes.Operation
import java.nio.charset.StandardCharsets.UTF_8

/** What `OwnerMutationsExternalMongoTest` runs over: the bytes of a source and of its open upload are external
  * extents (objects in the byte store, rows that name them), and the native raw and part rows are empty, so the
  * owner's purge of such a source acts on extents: it aborts the upload only once the unit commits, and the
  * cleanup erases the purged source's two objects (their rows stay, as erased) and no neighbour's. Bytes are held in memory
  * (`ObservedImmutableBytes.memory()`): this places the bytes, it does not exercise a directory's lock or crash
  * durability. */
final class MongoExternalOwnerObservationTest extends munit.FunSuite with MongoContentFixtures {
  import UploadFixtures.{declaration, part, send}

  test("an owner's purge of a source with an open upload acts on external extents and leaves a neighbour's") {
    MongoExternalFileAdapter.using(config, Limits.production) { s =>
      def puts: Vector[Long] = s.bytes.operations.collect { case Operation.Put(_, length) => length }
      def erases: Int = s.bytes.operations.count { case Operation.Erase(_) => true; case _ => false }
      def objects: Int = s.fixture.db.rows(MongoExtentRows.Objects.name).size
      def erased: Int = s.fixture.db.rows(MongoExtentRows.Objects.name).count(_.getString("state").getValue == "Erased")
      val id = identity()
      val raw = ArchiveStateFixtures.question
      val doomed = s.archive.ingest("a", UploadFixtures.request(id, 0, raw))
      val neighbor = s.archive.ingest("a", UploadFixtures.request(identity(), 0, raw))
      val uploads = s.uploads(config, UploadPolicy.production)
      val delta = UploadFixtures.pi("a2", "u1", "assistant", "later", 2)
      val pending = uploads.open("a", declaration(id, 1, raw ++ delta, Some(raw))).uploadId
      send(uploads, "a", pending, part(0, delta))
      val sent = Vector(raw.raw, raw.raw, delta.raw).map(_.getBytes(UTF_8).length.toLong)
      assertEquals(puts.sorted, sent.sorted)
      assertEquals(objects, sent.size)
      assertEquals(s.fixture.db.rows(RawStrides.collection.name), Vector.empty)
      assertEquals(s.fixture.db.rows(UploadRows.bytes.collection.name), Vector.empty)
      class Abandoned extends RuntimeException
      intercept[Abandoned](s.mutations.mutate("a") { unit => assert(unit.purge(doomed.sessionId)); throw new Abandoned })
      assertEquals(uploads.status("a", pending).phase, UploadPhase.Open)
      s.mutations.mutate("a")(unit => assert(unit.purge(doomed.sessionId)))
      assertEquals(uploads.status("a", pending).phase, UploadPhase.Aborted)
      assertEquals((erases, erased, objects), (0, 0, sent.size))
      s.maintenance.deletePurged.unsafeRunSync()
      assertEquals((erases, erased, objects), (2, 2, sent.size))
      val reopened = s.reopen()
      assertEquals(reopened.raw("a", neighbor.sessionId, 1).files.head.content, raw.raw)
      assertEquals(reopened.leftBehind(doomed.sessionId), 0)
    }
  }
}
