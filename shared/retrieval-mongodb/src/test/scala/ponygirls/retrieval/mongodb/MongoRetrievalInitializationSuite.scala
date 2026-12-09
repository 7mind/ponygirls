package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{Query, ServerSuite, TestDatabase}
import scala.util.Using

final class MongoRetrievalInitializationSuite extends ServerSuite {
  database.test("a manifest adoption alone counts as index data, unlike the layout") { db =>
    import ponygirls.retrieval.{EmbeddingManifest, EmbeddingSpace, ManifestSource}
    val store = db.store()
    MongoRetrieval.prepare(store)
    assert(!store.read(MongoRetrieval.hasData))
    val ledger = new MongoManifestLedger("occupancy")
    val manifest = EmbeddingManifest(EmbeddingSpace("fixture", "v1", 4, false, "query: ", "document: ", "cosine"), None)
    store.write { unit =>
      ledger.on(unit).adopt(manifest, ManifestSource.Declared, java.time.Instant.EPOCH)
      assert(MongoRetrieval.hasData(unit))
    }
    assert(store.read(MongoRetrieval.hasData))
  }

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

  database.test("the rule rolls back with its first projection and neither marker counts as data") { db =>
    import ponygirls.retrieval.contract.ControlledFixtures.source
    val store = db.store()
    val index = new MongoRetrieval("startup", None, MongoRetrieval.CandidatesPerLeg, None, RetrievalLimits.production)
    val item = source("projected", "alpha", Set("reader"))
    MongoRetrieval.prepareCollections(store)
    val refusal = new IllegalStateException("startup refused")
    assertEquals(intercept[IllegalStateException] {
      store.write { unit =>
        MongoRetrieval.initialize(unit)
        index.on(unit).put(item)
        assertEquals(unit.in(MongoRetrieval.Layouts).all(Query.all).size, 2)
        assert(MongoRetrieval.hasData(unit))
        throw refusal
      }
    }, refusal)
    assertEquals(db.rows(MongoRetrieval.Layouts).size, 0)
    assert(!store.read(MongoRetrieval.hasData))
    MongoRetrieval.initialize(store)
    store.write { unit =>
      val view = index.on(unit)
      view.put(item)
      view.purge(item.id)
      assertEquals(unit.in(MongoRetrieval.Layouts).all(Query.all).size, 2)
      assert(!MongoRetrieval.hasData(unit))
    }
    assert(!store.read(MongoRetrieval.hasData))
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
