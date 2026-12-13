package chronicle.storage.mongodb

import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, WriteUnit}
import ponygirls.retrieval.{RetrievalError, UnavailableReason}

final class MongoHeldFillDirectoryTest extends munit.FunSuite {
  import MongoHeldFillFixture.*

  private val low = UUID.fromString("7fffffff-ffff-ffff-ffff-ffffffffffff")
  private val anchors = UUID.fromString("80000000-0000-0000-0000-000000000000")
  private val proofOnly = new UUID(Long.MinValue, 1L)
  private val restoreOnly = new UUID(Long.MinValue, 2L)

  private def put(unit: WriteUnit, collection: Collection, row: BsonDocument): Unit = {
    unit.admit(1, collection.entries)
    collection.in(unit).insert(row)
  }
  private def key(id: String): BsonDocument = Doc("_id" -> Doc.text(id))
  private def current(id: UUID): String = Keys.of(Keys.id(id), Keys.text("current"))
  private def anchor(id: UUID, n: Int): String = Keys.of(Keys.id(id), Keys.text("anchor"), Keys.number(n))

  test("ordered continuation crosses the UUID sign boundary, skips anchors, and finds journal-only sessions") {
    timed("text continuation") { MongoFixture { db => joined(db) { (startup, resolution) =>
      val storage = startup.storage
      storage.writing { unit =>
        val src = StoredSource(low, "owner", "seed", 1, false, "producer", None, None)
        put(unit, Sources.collection, Sources.document(src))
        for (id <- List(low, proofOnly)) put(unit, MongoHeldPiecesJournal.collection, key(id.toString))
        for (id <- List(low, restoreOnly)) put(unit, MongoHeldRestoreJournal.collection, key(current(id)))
        for (id <- List(low, anchors, restoreOnly); n <- 0 until 129)
          put(unit, MongoHeldRestoreJournal.collection, key(anchor(id, n)))
      }
      val directory = new MongoHeldFillDirectory(storage, startup.catalog, resolution)
      assertEquals(directory.seek(None, 1), List(low))
      assertEquals(directory.seek(Some(low), 1), List(proofOnly))
      assertEquals(directory.seek(Some(proofOnly), 1), List(restoreOnly))
      assertEquals(directory.seek(Some(restoreOnly), 1), Nil)
      assertEquals(directory.seek(None, 3), List(low, proofOnly, restoreOnly))
    }}}
  }

  test("the prefix examination limit refuses a whole page rather than delivering false EOF") {
    timed("directory envelope") { MongoFixture { db => joined(db) { (startup, resolution) =>
      val storage = startup.storage
      val last = new UUID(0L, 200L)
      val journal = MongoHeldRestoreJournal.collection
      storage.writing { unit =>
        for (n <- 1 to 127) put(unit, journal, key(anchor(new UUID(0L, n.toLong), 0)))
        put(unit, journal, key(current(last)))
      }
      val directory = new MongoHeldFillDirectory(storage, startup.catalog, resolution)
      timed("128 restore prefixes") { assertEquals(directory.seek(None, 2), List(last)) }
      storage.writing(unit => put(unit, journal, key(anchor(new UUID(0L, 128L), 0))))
      val refused = timed("129 restore prefixes") { intercept[RetrievalError](directory.seek(None, 2)) }
      assertEquals(refused.reason, Some(UnavailableReason.CapacityExceeded))
      // A caller can still seek from a known key; no partial continuation was delivered by the refused page.
      assertEquals(directory.seek(Some(new UUID(0L, 128L)), 2), List(last))
    }}}
  }
}
