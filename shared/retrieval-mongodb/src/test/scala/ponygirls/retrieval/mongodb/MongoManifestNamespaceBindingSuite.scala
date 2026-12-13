package ponygirls.retrieval.mongodb

import java.lang.management.ManagementFactory
import ponygirls.mongodb.{ReadUnit, ServerSuite, TestDatabase, WriteUnit}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import ponygirls.retrieval.{Incarnation, RetrievalError, RetrievalLayout, UnavailableReason}

final class MongoManifestNamespaceBindingSuite extends ServerSuite {
  private def index(name: String): MongoRetrieval =
    new MongoRetrieval(name, None, MongoRetrieval.CandidatesPerLeg, None, RetrievalLimits.production, RetrievalLayout.Manifest)

  private def requireBound(unit: ReadUnit, value: MongoRetrieval): Unit = MongoManifestNamespaceBinding.requireBound(unit, Vector(value))
  private def bind(unit: WriteUnit, value: MongoRetrieval): Unit = MongoManifestNamespaceBinding.checkOrBind(unit, Vector(value))

  private def measured(name: String)(run: TestDatabase => Unit): Unit = database.test(name) { db =>
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try run(db) finally
      println(f"MongoDB Manifest binding $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  measured("requiring a rule does not mistake an empty namespace for an explicit binding") { db =>
    val store = db.store()
    val value = index("empty")
    MongoRetrieval.prepare(store)
    val head = store.read(_.head)
    assertEquals(intercept[RetrievalError](store.read(requireBound(_, value))).code, "config")
    assertEquals(store.read(_.head), head)
  }

  measured("a caller can bind an empty namespace without manufacturing a source, and replay is write-free") { db =>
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

  measured("an incompatible second rule leaves the first absent") { db =>
    val store = db.store()
    val first = index("first")
    val second = index("second")
    MongoRetrieval.prepare(store)
    store.write { unit =>
      unit.admit(1L, 1L)
      unit.in(MongoRetrieval.Layouts).insert(MongoRetrieval.ruleDocument(second.ns))
    }
    val before = store.read(_.head) -> db.rows(MongoRetrieval.Layouts)
    store.write { unit =>
      assertEquals(intercept[RetrievalError] {
        MongoManifestNamespaceBinding.checkOrBind(unit, Vector(first, second))
      }.code, "config")
      assert(!unit.wrote)
    }
    assertEquals(store.read(_.head) -> db.rows(MongoRetrieval.Layouts), before)
  }

  measured("a retained incarnation without a rule is not an empty namespace") { db =>
    val store = db.store()
    val value = index("occupied")
    MongoRetrieval.prepare(store)
    store.write(unit => value.on(unit).createIncarnation("source", Incarnation.Initial)(true))
    val rule = StagedView.layoutRule(value.ns).getString("_id").getValue
    store.write { unit =>
      unit.admit(1L, 1L)
      assert(unit.in(MongoRetrieval.Layouts).delete(rule))
    }
    val before = store.read(_.head) -> db.rows(MongoRetrieval.Layouts)
    assertEquals(intercept[RetrievalError](store.write(bind(_, value))).code, "config")
    assertEquals(store.read(_.head) -> db.rows(MongoRetrieval.Layouts), before)
  }

  measured("both rules share one write budget") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val first = index("first")
    val second = index("second")
    val limited = db.store(ServerSuite.Limits.copy(unitDocuments = 1))
    val before = store.read(_.head) -> db.rows(MongoRetrieval.Layouts)
    val failure = intercept[Throwable] {
      limited.write(unit => MongoManifestNamespaceBinding.checkOrBind(unit, Vector(first, second)))
    }
    assertEquals(StorageFailure.classOf(failure), Some(StorageFailureClass.UnitTooLarge))
    assertEquals(store.read(_.head) -> db.rows(MongoRetrieval.Layouts), before)
  }

  measured("binding obeys the index byte budget, but replay spends no bytes") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val value = index("byte-budget")
    val limited = new MongoRetrieval(value.namespace, None, MongoRetrieval.CandidatesPerLeg, None,
      RetrievalLimits.production.copy(unitBytes = 1), RetrievalLayout.Manifest)
    val before = store.read(_.head) -> db.rows(MongoRetrieval.Layouts)
    val refused = intercept[RetrievalError](store.write(bind(_, limited)))
    assertEquals(refused.reason, Some(UnavailableReason.CapacityExceeded))
    assertEquals(store.read(_.head) -> db.rows(MongoRetrieval.Layouts), before)
    store.write(bind(_, value))
    val installed = store.read(_.head) -> db.rows(MongoRetrieval.Layouts)
    store.write(bind(_, limited))
    assertEquals(store.read(_.head) -> db.rows(MongoRetrieval.Layouts), installed)
  }

  measured("one successful binding consumes bytes that the next call in the same unit cannot spend") { db =>
    val store = db.store()
    MongoRetrieval.prepare(store)
    val left = "left"
    val right = "next"
    val oneRule = Encoded.bytes(StagedView.layoutRule(index(left).ns))
    val limits = RetrievalLimits.production.copy(unitBytes = oneRule)
    def limited(name: String): MongoRetrieval =
      new MongoRetrieval(name, None, MongoRetrieval.CandidatesPerLeg, None, limits, RetrievalLayout.Manifest)
    val first = limited(left)
    val second = limited(right)
    val before = store.read(_.head) -> db.rows(MongoRetrieval.Layouts)
    var firstBound = false
    val refused = intercept[RetrievalError] {
      store.write { unit =>
        bind(unit, first)
        requireBound(unit, first)
        firstBound = true
        bind(unit, second)
      }
    }
    assert(firstBound)
    assertEquals(refused.reason, Some(UnavailableReason.CapacityExceeded))
    assertEquals(store.read(_.head) -> db.rows(MongoRetrieval.Layouts), before)
  }
}
