package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{ReadUnit, ServerSuite, WriteUnit}
import ponygirls.retrieval.{Incarnation, RetrievalError, RetrievalLayout}

final class MongoManifestNamespaceBindingSuite extends ServerSuite {
  private def index(name: String): MongoRetrieval =
    new MongoRetrieval(name, None, MongoRetrieval.CandidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)

  // Before the binding operation, the checkpoint read is the only startup compatibility check.
  private def requireBound(unit: ReadUnit, value: MongoRetrieval): Unit = { value.reads(unit).collectionCheckpoint; () }
  private def bind(unit: WriteUnit, value: MongoRetrieval): Unit = requireBound(unit, value)

  database.test("requiring a rule does not mistake an empty namespace for an explicit binding") { db =>
    val store = db.store()
    val value = index("empty")
    MongoRetrieval.prepare(store)
    val head = store.read(_.head)
    assertEquals(intercept[RetrievalError](store.read(requireBound(_, value))).code, "config")
    assertEquals(store.read(_.head), head)
  }

  database.test("a caller can bind an empty namespace without manufacturing a source, and replay is write-free") { db =>
    val store = db.store()
    val value = index("reserved")
    MongoRetrieval.prepare(store)
    val before = store.read(_.head)
    store.write(bind(_, value))
    store.read(requireBound(_, value))
    assert(!store.read(MongoRetrieval.hasData))
    val bound = store.read(_.head)
    assertEquals(bound, before + 1L)
    store.write(bind(_, value))
    assertEquals(store.read(_.head), bound)
    store.write(unit => value.on(unit).createIncarnation("source", Incarnation.Initial)(true))
    store.read(requireBound(_, value))
  }
}
