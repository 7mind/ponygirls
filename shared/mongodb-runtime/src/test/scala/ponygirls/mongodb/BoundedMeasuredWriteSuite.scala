package ponygirls.mongodb

import org.bson.{BsonDocument, RawBsonDocument}
import org.bson.codecs.BsonDocumentCodec
import ponygirls.storage.{StorageFailure, StorageFailureClass}

final class BoundedMeasuredWriteSuite extends ServerSuite {
  database.test("last byte of a promotion includes its deleted input and its commit; overflow rolls back both") { db =>
    val writer = db.store(); val observer = db.store()
    def row(id: String) = Doc("_id" -> Doc.text(id), "payload" -> Doc.text("a retained native value"))
    def seed(id: String): Unit = writer.write(_.in("stage").insert(row(id)))
    def advance(id: String)(unit: WriteUnit): MeasuredWrite[String] = {
      assert(unit.in("stage").delete(id))
      unit.in("product").insert(row(id))
      unit.in("cursor").put(row("next").append("at", Doc.text(id)))
      MeasuredWrite.Record("log", row(id), id)
    }
    def size(row: BsonDocument): Long = new RawBsonDocument(row, new BsonDocumentCodec()).getByteBuffer.remaining().toLong
    seed("A"); seed("B")
    writer.writeMeasured(advance("A"))
    val exact = (Vector(row("A")) ++ db.rows("cursor") ++ db.rows("product") ++ db.rows("log") ++ db.rows(MongoStore.StoreCollection)).map(size).sum
    val head = observer.read(_.head)
    assertEquals(intercept[StorageFailure](BoundedMeasuredWrite(writer, exact - 1)(advance("B"))).failureClass, StorageFailureClass.UnitTooLarge)
    observer.read { unit =>
      assertEquals(unit.head, head); assertEquals(unit.in("stage").get("B"), Some(row("B")))
      assertEquals(unit.in("product").get("B"), None); assertEquals(unit.in("log").get("B"), None)
      assertEquals(unit.in("cursor").get("next").map(_.getString("at").getValue), Some("A"))
    }
    val accepted = BoundedMeasuredWrite(writer, exact)(advance("B"))
    val replay = BoundedMeasuredWrite(observer, 0)(unit => MeasuredWrite.Observed(MeasuredCommit.fromMarker("log", unit.in("log").get("B").get)))
    accepted match {
      case MeasuredResult.Recorded(id, receipt) =>
        assertEquals(id, "B"); assertEquals(receipt.cost.bsonBytes, exact); assertEquals(replay, MeasuredResult.Observed(receipt))
        assertEquals(writer.read(_.head), receipt.head)
      case _ => fail("promotion was not committed")
    }
    assertEquals(db.rows("stage"), Vector.empty)
    assertEquals(db.rows("product"), Vector(row("A"), row("B")))
  }
}
