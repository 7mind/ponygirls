package ponygirls.retrieval.mongodb

import ponygirls.mongodb.{MongoFailure, ServerSuite}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{ControlledFixtures, IndexUnderTest}
import scala.concurrent.duration.*

final class MongoScopeSuite extends ServerSuite {
  import ControlledFixtures.{field, query, source}

  database.test("single admission facts roll back inside a caught attempt, and repeat facts write nothing") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("admission", None, 1, None)
    val other = backend.adapter("other", None, 1, None)
    val owner = "a" * RetrievalChecks.MaxSourceIdBytes
    val group = "\u0000" * RetrievalChecks.MaxSourceIdBytes
    val reader = query(RetrievalMode.Lexical).withReader("reader")
    val item = source("head", "alpha", Set.empty).copy(admissionOwner = Some(owner))
    backend.store.write { unit =>
      val view = adapter.on(unit)
      view.put(item)
      other.on(unit).put(item)
      view.setAdmissionEnabled("reader", true)
      view.setAdmissionEnabled(owner, true)
      view.setAdmissionMembership(owner, group, true)
    }
    val original = backend.document("admission", item.id)
    val refused = new IllegalStateException("refuse the attempt")
    backend.store.write { unit =>
      val view = adapter.on(unit)
      def reject(step: => Unit): Unit = unit.attempt { step; throw refused } { case error if error eq refused => () }
      reject {
        view.setAdmissionMembership("reader", group, true)
        assert(view.visible(reader, item.id))
        assert(!other.reads(unit).visible(reader, item.id))
      }
      assert(!view.visible(reader, item.id))
      unit.attempt(view.setAdmissionMembership("reader", group, true)) { case error if error eq refused => fail("not refused") }
      reject {
        view.setAdmissionEnabled(owner, false)
        view.setAdmissionMembership(owner, group, false)
        assert(!view.visible(reader, item.id))
      }
      assert(view.visible(reader, item.id))
    }
    assertEquals(backend.document("admission", item.id), original)
    assertEquals(backend.counted(adapter, 0L, 0L) { view =>
      view.setAdmissionEnabled(owner, true)
      view.setAdmissionMembership("reader", group, true)
      view.setAdmissionMembership(owner, "other group", false)
    }, (false, 0L))
    assertEquals(backend.writing(adapter, 1L, 2L)(_.setAdmissionMembership("reader", group, false)), (1L, 2L))
  }

  database.test("wide filter operands and a full set of maximum-byte ids preserve global scope and value selection") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("wide-scope", None, 1, None)
    val index = new IndexUnderTest(adapter.units(backend.store))
    val wanted = AttributeValue("wanted")
    val wide = AttributeValue("x" * (3 * 1024 * 1024))
    def projection(id: String, value: AttributeValue): SourceProjection =
      source(id, "alpha", Set("reader")).copy(attributes = Vector(ProjectionAttribute(field, value)))
    val stem = "x" * (RetrievalChecks.MaxSourceIdBytes - 4)
    val ids = Vector.tabulate(SourceIds.Max)(i => stem + f"$i%04d")
    val admitted = ids.take(129)
    index.unit(_.putAll(admitted.map(projection(_, wanted)) :+ projection("outside", wanted)))
    val filter = AttributeFilter.Or(AttributeFilter.Equal(field, wide), AttributeFilter.Equal(field, wanted))
    val lexical = query(RetrievalMode.Lexical).copy(filters = Vector(filter), among = Some(SourceIds.of(ids.toSet)))
    assertEquals(index.search(lexical).total, admitted.size.toLong)
    assert(!index.visible(lexical, "outside"))
    val values = ValuesQuery(lexical.scope, ValueCorpus.Heads, field, ValueOrder.ByValue, None, None, 1, ValuesBudget.Unrestricted)
    assertEquals(index.read(_.values(values)), List(ValueCount(wanted, admitted.size.toLong)))
    index.put(projection("wide", wide))
    var charged = Option.empty[Long]
    val selected = values.copy(scope = lexical.copy(among = Some(SourceIds.of(Set("wide")))).scope,
      budget = ValuesBudget.Admitted(10.seconds, bytes => charged = Some(bytes)))
    assertEquals(index.read(_.values(selected)), List(ValueCount(wide, 1L)))
    assertEquals(charged, Some(ValueCount.bytes(wide, 1L)))
  }

  database.test("hydration never returns a value substituted by a reentrant charge") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("charged", None, 1, None)
    val lexical = query(RetrievalMode.Lexical)
    val initial = AttributeValue("original")
    val replacement = AttributeValue("replaced")
    val item = source("head", "alpha", Set("reader")).copy(attributes = Vector(ProjectionAttribute(field, initial)))
    backend.store.write(unit => adapter.on(unit).put(item))
    val page = ValuesQuery(lexical.scope, ValueCorpus.Heads, field, ValueOrder.ByValue, None, None, 1, ValuesBudget.Unrestricted)
    assertEquals(intercept[MongoFailure] {
      backend.store.write { unit =>
        val view = adapter.on(unit)
        view.values(page.copy(budget = ValuesBudget.Admitted(5.seconds, _ => view.put(item.copy(attributes = Vector(ProjectionAttribute(field, replacement)))))))
      }
    }.kind, MongoFailure.Kind.StoredRow)
    assertEquals(backend.store.read(unit => adapter.reads(unit).values(page)), List(ValueCount(initial, 1L)))
  }

}
