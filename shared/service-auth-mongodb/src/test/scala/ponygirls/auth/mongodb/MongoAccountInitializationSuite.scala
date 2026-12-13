package ponygirls.auth.mongodb

import ponygirls.mongodb.{Query, ServerSuite, TestDatabase}
import scala.util.Using

final class MongoAccountInitializationSuite extends ServerSuite {
  database.test("account data is distinct from the installed layout") { db =>
    val store = db.store()
    MongoAccounts.initialize(store)
    assert(!store.read(MongoAccounts.hasData))
    val record = new ponygirls.auth.AccountRecord.Fingerprint(ponygirls.auth.StoredUser("owner", "a" * 64, true))
    store.write { unit =>
      MongoAccounts.imported(unit, Vector(record))
      assert(MongoAccounts.hasData(unit))
    }
    assert(store.read(MongoAccounts.hasData))
  }

  database.test("the layout marker rolls back with startup work") { db =>
    val store = db.store()
    MongoAccounts.prepareCollections(store)
    assertEquals(db.rows(MongoAccounts.Layout).size, 0)
    val failure = new IllegalStateException("startup refused")
    assertEquals(intercept[IllegalStateException] {
      store.write { unit =>
        MongoAccounts.initializeLayout(unit)
        assert(unit.in(MongoAccounts.Layout).first(Query.all).nonEmpty)
        throw failure
      }
    }, failure)
    assertEquals(db.rows(MongoAccounts.Layout).size, 0)
  }

  database.test("split initialization records the same layout as standalone initialization") { db =>
    Using.resource(new TestDatabase(db.server)) { standalone =>
      MongoAccounts.initialize(standalone.store())
      val store = db.store()
      MongoAccounts.prepareCollections(store)
      MongoAccounts.prepareCollections(store)
      store.write(unit => MongoAccounts.initializeLayout(unit))
      val expected = standalone.rows(MongoAccounts.Layout)
      assertEquals(expected.size, 1)
      assertEquals(db.rows(MongoAccounts.Layout), expected)
      val head = store.read(_.head)
      store.write(unit => MongoAccounts.initializeLayout(unit))
      assertEquals(store.read(_.head), head)
    }
  }
}
