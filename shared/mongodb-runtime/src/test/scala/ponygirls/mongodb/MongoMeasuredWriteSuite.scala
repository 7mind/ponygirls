package ponygirls.mongodb

import com.mongodb.client.model.Indexes
import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.storage.{StorageFailure, StorageFailureClass}

class MongoMeasuredWriteSuite extends ServerSuite {
  private val data = "data"
  private val log = "journal"
  private def item(id: String, words: String*): BsonDocument = Doc("_id" -> Doc.text(id), "words" -> Doc.texts(words))
  private def marker = MeasuredWrite.Record(log, Doc("_id" -> Doc.text("one")), ())
  private def size(document: BsonDocument): Long = new RawBsonDocument(document, new BsonDocumentCodec()).getByteBuffer.remaining().toLong
  private def indexed(store: MongoStore): Unit = store.direct.ensure(data, Seq(Index("words", Indexes.ascending("words"), false)))

  database.test("native costs include the empty multikey, replacement's removed keys, a declared write, the fence and the marker") { db =>
    val store = db.store()
    indexed(store)
    store.direct.ensure(log, Seq(Index("cost", Indexes.ascending("measured.documents"), false)))
    val first = item("part", "old")
    val replacement = item("part", "new", "more")
    val empty = item("empty")
    val result = store.writeMeasured { unit =>
      unit.admit(1, 2)
      unit.in(data).insert(first)
      unit.in(data).put(replacement)
      unit.in(data).insert(empty)
      marker
    }
    val again = db.store().writeMeasured { unit =>
      MeasuredWrite.Observed(MeasuredCommit.fromMarker(log, unit.in(log).get("one").get))
    }
    val bson = Seq(first, replacement, empty, db.rows(MongoStore.StoreCollection).head, db.rows(log).head).map(size).sum
    val expected = MeasuredCommit(1L, WriteCost(5L, 11L, bson))
    assertEquals(result, MeasuredResult.Recorded((), expected))
    assertEquals(again, MeasuredResult.Observed(expected))
    assertEquals(db.store().read(_.head), expected.head)
    assertEquals(db.rows(data), Vector(empty, replacement))
  }

  database.test("an empty array, marker and fence fit exactly at the document and key limits") { db =>
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = 3, unitIndexEntries = 4))
    store.direct.prepare()
    indexed(store)
    val accepted = store.writeMeasured { unit => unit.in(data).insert(item("part")); marker }
    val commit = MeasuredCommit.fromMarker(log, db.rows(log).head)
    assertEquals(accepted, MeasuredResult.Recorded((), commit))
    assertEquals((commit.cost.documents, commit.cost.indexEntries), (3L, 4L))
    assertEquals(db.rows(data), Vector(item("part")))
  }

  private def refused(store: MongoStore, db: TestDatabase)(work: WriteUnit => MeasuredWrite[Unit]): Unit = {
    assertEquals(intercept[StorageFailure](store.writeMeasured(work)).failureClass, StorageFailureClass.UnitTooLarge)
    assertEquals(db.store().read(_.head), 0L)
    assertEquals(db.rows(data), Vector.empty)
    assertEquals(db.rows(log), Vector.empty)
  }

  database.test("one document beyond the limit aborts the data, fence and marker") { db =>
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = 2, unitIndexEntries = 4))
    store.direct.prepare()
    indexed(store)
    refused(store, db) { unit => unit.in(data).insert(item("part")); marker }
  }

  database.test("one index entry beyond the limit aborts the data, fence and marker") { db =>
    val store = db.store(ServerSuite.Limits.copy(unitDocuments = 3, unitIndexEntries = 3))
    store.direct.prepare()
    indexed(store)
    refused(store, db) { unit => unit.in(data).insert(item("part")); marker }
  }

  private def binary(bytes: Int): BsonDocument = Doc("_id" -> Doc.text("big"), "payload" -> Doc.bytes(new Array[Byte](bytes)))
  private def overhead: Int = size(binary(0)).toInt

  database.test("a singleton with BSON exactly at the document bound commits and is measured") { db =>
    val store = db.store()
    store.writeMeasured { unit => unit.in(data).insert(binary(MongoStore.DocumentBytes - overhead)); marker }
    val held = db.rows(data).head
    val other = Seq(db.rows(MongoStore.StoreCollection).head, db.rows(log).head).map(size).sum
    assertEquals(size(held), MongoStore.DocumentBytes.toLong)
    assertEquals(MeasuredCommit.fromMarker(log, db.rows(log).head).cost.bsonBytes - other, size(held))
  }

  database.test("one BSON byte beyond the document bound aborts the entire unit, including an earlier write") { db =>
    val store = db.store()
    refused(store, db) { unit =>
      unit.in(data).insert(item("first"))
      unit.in(data).insert(binary(MongoStore.DocumentBytes - overhead + 1))
      marker
    }
  }
}
