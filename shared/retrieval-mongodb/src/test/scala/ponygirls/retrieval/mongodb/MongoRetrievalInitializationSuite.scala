package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{Query, ServerSuite, TestDatabase}
import scala.util.Using

final class MongoRetrievalInitializationSuite extends ServerSuite {
  database.test("the layout marker rolls back with startup work") { db =>
    val store = db.store()
    MongoRetrieval.prepareCollections(store)
    assertEquals(db.rows(MongoRetrieval.Layouts).size, 0)
    val failure = new IllegalStateException("startup refused")
    assertEquals(intercept[IllegalStateException] {
      store.write { unit =>
        MongoRetrieval.initialize(unit)
        assert(unit.in(MongoRetrieval.Layouts).first(Query.all).nonEmpty)
        throw failure
      }
    }, failure)
    assertEquals(db.rows(MongoRetrieval.Layouts).size, 0)
  }

  database.test("split initialization records the same layout as standalone initialization") { db =>
    Using.resource(new TestDatabase(db.server)) { standalone =>
      MongoRetrieval.prepare(standalone.store())
      val store = db.store()
      MongoRetrieval.prepareCollections(store)
      MongoRetrieval.prepareCollections(store)
      store.write(unit => MongoRetrieval.initialize(unit))
      val expected = standalone.rows(MongoRetrieval.Layouts)
      assertEquals(expected.size, 1)
      assertEquals(db.rows(MongoRetrieval.Layouts), expected)
      val head = store.read(_.head)
      store.write(unit => MongoRetrieval.initialize(unit))
      assertEquals(store.read(_.head), head)
    }
  }
}
