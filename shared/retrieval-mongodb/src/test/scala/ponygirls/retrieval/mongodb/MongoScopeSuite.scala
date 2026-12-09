package ponygirls.retrieval.mongodb

import com.mongodb.ConnectionString
import com.mongodb.client.MongoClients
import org.bson.{BsonDocument, BsonNull}
import ponygirls.mongodb.{Doc, MongoEndpoint, MongoStore, ServerSuite, TestDatabase}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{ControlledFixtures, IndexUnderTest}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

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
    val oversized = AttributeFilter.Not(AttributeFilter.Equal(field, AttributeValue("y" * (9 * 1024 * 1024))))
    val overScope = lexical.copy(filters = Vector(oversized), among = Some(SourceIds.of(Set("wide")))).scope
    assertEquals(index.read(_.values(selected.copy(scope = overScope, budget = ValuesBudget.Unrestricted))), List(ValueCount(wide, 1L)))
  }

  database.test("a large cursor seeks correctly even beside maximal explicit scope and wide selection operands") { db =>
    val backend = new MongoBackend(db, db.store())
    backend.adapter("setup", None, 1, None)
    val kib = 1024
    val preferences = PreferenceDocuments(TestPreferences.Collection, "p" * (250 * kib) + "/", TestPreferences.key, defaultEnabled = true)
    val adapter = new MongoRetrieval("馬" * 128, Some(ControlledFixtures.profile), 1, Some(preferences), RetrievalLimits.production)
    val index = new IndexUnderTest(adapter.units(backend.store))
    val stem = "x" * (RetrievalChecks.MaxSourceIdBytes - 4)
    val ids = Vector.tabulate(SourceIds.Max)(i => stem + f"$i%04d")
    val label = "wide-" + "a" * (2 * kib * kib - kib)
    val other = AttributeValue("z" * (2 * kib * kib - kib))
    val cursor = ValueCursor.ByValue(AttributeValue("a" * (1000 * kib)))
    val value = AttributeValue("wanted")
    val item = source(ids.head, "", Set("reader")).copy(chunks = Nil, owners = Set("publisher"), attributes = Vector(ProjectionAttribute(field, value)))
    backend.store.write { unit =>
      unit.admit(1L, 1L)
      unit.in(preferences.collection).insert(Doc("_id" -> Doc.text(preferences.prefix + preferences.key("other account")),
        "choice" -> Doc.flag(false), "override" -> BsonNull.VALUE, "epoch" -> Doc.long(1L)))
      adapter.on(unit).put(item)
    }
    index.publishAll()
    val scoped = query(RetrievalMode.Lexical).copy(principals = Principals.of(Set("reader", label)),
      filters = Vector(AttributeFilter.Not(AttributeFilter.Equal(field, other))), among = Some(SourceIds.of(ids.toSet)))
    val page = ValuesQuery(scoped.scope, ValueCorpus.Publications, field, ValueOrder.ByValue, Some(cursor), None, 1, ValuesBudget.Unrestricted)
    assertEquals(index.read(_.values(page)), List(ValueCount(value, 1L)))
  }

  database.test("repeated large equalities validate all leaves but send a single predicate") { db =>
    val backend = new MongoBackend(db, db.store())
    val index = new IndexUnderTest(backend.index("equalities", None, 1, None))
    val value = AttributeValue("x" * (1024 * 1024))
    val item = source("head", "alpha", Set("reader")).copy(attributes = Vector(ProjectionAttribute(field, value)))
    index.put(item)
    val equality = AttributeFilter.Equal(field, value)
    val scoped = query(RetrievalMode.Lexical).copy(filters = Vector.fill(RetrievalUnit.MaxFilters)(equality))
    val hit = index.search(scoped).hits.head
    assert(index.visible(scoped, item.id))
    assert(index.read(_.visible(scoped, hit)))
    val values = ValuesQuery(scoped.scope, ValueCorpus.Heads, field, ValueOrder.ByValue, None, None, 1, ValuesBudget.Unrestricted)
    assertEquals(index.read(_.values(values)), List(ValueCount(value, 1L)))
    val facets = FacetsQuery(scoped.scope, ValueCorpus.Heads, Vector(FacetField(0, field, 1)), ValuesBudget.Unrestricted)
    assertEquals(index.read(_.facets(facets)), List(FacetValueCount(0, 1, value, 1L)))
    assertEquals(intercept[RetrievalError](index.search(scoped.copy(filters = scoped.filters :+ equality))).code, "invalid")
  }

  database.test("wide consent still counts an admitted unpublished head as pending") { db =>
    val backend = new MongoBackend(db, db.store())
    backend.adapter("setup", None, 1, None)
    val preferences = PreferenceDocuments(TestPreferences.Collection, "p" * (300 * 1024) + "/", TestPreferences.key, defaultEnabled = true)
    val adapter = new MongoRetrieval("pending", Some(ControlledFixtures.profile), 1, Some(preferences), RetrievalLimits.production)
    val index = new IndexUnderTest(adapter.units(backend.store))
    backend.store.write { unit =>
      unit.admit(1L, 1L)
      unit.in(preferences.collection).insert(Doc("_id" -> Doc.text(preferences.prefix + preferences.key("other account")),
        "choice" -> Doc.flag(false), "override" -> BsonNull.VALUE, "epoch" -> Doc.long(1L)))
      adapter.on(unit).put(source("pending", "alpha", Set("reader")).copy(owners = Set("publisher")))
    }
    ControlledFixtures.modes.filter(_ != RetrievalMode.Lexical).foreach { mode =>
      val result = index.search(query(mode))
      assertEquals((result.total, result.pending), (0L, 1L))
    }
  }

  database.test("wide search charges admitted source metadata and never reads an unrelated reader's attributes") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("read-budget", None, 1, None)
    val capped = new MongoRetrieval(adapter.namespace, None, 1, None, RetrievalLimits.production,
      SearchLimits.production.copy(bytes = 512 * 1024L))
    val index = new IndexUnderTest(capped.units(backend.store))
    val value = AttributeValue("x" * (1024 * 1024))
    val item = source("head", "alpha", Set.empty).copy(admissionOwner = Some("owner"), attributes = Vector(ProjectionAttribute(field, value)))
    index.unit { view => view.setAdmissionEnabled("owner", true); view.setAdmissionEnabled("reader", true); view.put(item) }
    val scoped = query(RetrievalMode.Lexical).withReader("reader").copy(filters = Vector(AttributeFilter.Not(
      AttributeFilter.Equal(field, AttributeValue("z" * (3 * 1024 * 1024))))))
    assertEquals(index.search(scoped).total, 0L)
    assertEquals(intercept[RetrievalError](index.search(scoped.withReader("owner"))).code, "unavailable")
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
    val refused = intercept[RetrievalError] {
      backend.store.write { unit =>
        val view = adapter.on(unit)
        view.values(page.copy(budget = ValuesBudget.Admitted(5.seconds, _ => view.put(item.copy(attributes = Vector(ProjectionAttribute(field, replacement)))))))
      }
    }
    assertEquals(refused.code, "invalid")
    assert(refused.getMessage.contains("replaced a selected attribute revision"))
    assertEquals(backend.store.read(unit => adapter.reads(unit).values(page)), List(ValueCount(initial, 1L)))
    backend.store.direct.ensure("value_budget", Nil)
    val delivered = backend.store.write { unit =>
      adapter.on(unit).values(page.copy(budget = ValuesBudget.Admitted(5.seconds, bytes => {
        unit.admit(1L, 1L)
        unit.in("value_budget").insert(Doc("_id" -> Doc.text("charge"), "cost" -> Doc.long(bytes)))
      })))
    }
    assertEquals(delivered, List(ValueCount(initial, 1L)))
    assertEquals(db.rows("value_budget").head.getInt64("cost").getValue, ValueCount.bytes(initial, 1L))
  }


  /** Profile only this test's owned database. Read commands are inspected, not their execution time. */
  private def profile(db: TestDatabase)(work: => Unit): Vector[BsonDocument] = Using.resource(MongoClients.create(db.server.uri)) { client =>
    val database = client.getDatabase(db.name)
    database.runCommand(Doc("profile" -> Doc.int(2)))
    try work finally database.runCommand(Doc("profile" -> Doc.int(0)))
    val cursor = database.getCollection("system.profile", classOf[BsonDocument]).find(Doc("ns" -> Doc("$in" -> Doc.texts(
      MongoRetrieval.Collections.map((name, _) => s"${db.name}.$name"))))).iterator()
    Using.resource(cursor)(_.asScala.toVector)
  }

  database.test("wide selection measures the rejected page without fetching its large raw buckets") { db =>
    val backend = new MongoBackend(db, db.store())
    val index = new IndexUnderTest(backend.index("raw-key-budget", None, 1, None))
    val size = 2 * 1024 * 1024
    val first = AttributeValue("a" * size)
    val third = AttributeValue("c" * size)
    Vector(first, AttributeValue("b" * size), third, third).zipWithIndex.foreach { (value, n) =>
      index.put(source(s"head-$n", "alpha", Set("reader")).copy(attributes = Vector(ProjectionAttribute(field, value))))
    }
    val filter = AttributeFilter.Not(AttributeFilter.Equal(field, AttributeValue("z" * (3 * 1024 * 1024))))
    val scope = query(RetrievalMode.Lexical).copy(filters = Vector(filter)).scope
    val rejection = new IllegalStateException("budget rejected the row")
    val page = ValuesQuery(scope, ValueCorpus.Heads, field, ValueOrder.ByCount, None, None, 1,
      ValuesBudget.Admitted(10.seconds, bytes => { assertEquals(bytes, ValueCount.bytes(third, 2L)); throw rejection }))
    val sortMemory = "internalQueryMaxBlockingSortMemoryUsageBytes"
    val previous = db.parameter(sortMemory, 2 * size)
    val reads = try profile(db) { assert(intercept[IllegalStateException](index.read(_.values(page))) eq rejection) }
    finally { db.parameter(sortMemory, previous); () }
    assert(reads.nonEmpty)
    assert(reads.forall(row => row.getNumber("responseLength").longValue() < size), "a read returned a raw bucket before its charge")
  }

  database.test("every admitted values read applies the caller deadline without loosening a stricter store limit") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("deadline", None, 1, None)
    backend.store.write(unit => adapter.on(unit).put(source("head", "alpha", Set("reader"))))
    val configured = 1500.millis
    val shorter = db.store(ServerSuite.Limits.copy(statement = configured))
    val scope = query(RetrievalMode.Lexical).scope
    val caller = 2.seconds
    val page = ValuesQuery(scope, ValueCorpus.Heads, field, ValueOrder.ByValue, None, None, 1, ValuesBudget.Admitted(caller, _ => ()))
    val sent = profile(db) {
      backend.store.read(unit => adapter.reads(unit).values(page))
      shorter.read(unit => adapter.reads(unit).values(page))
    }.map(_.getDocument("command").getNumber("maxTimeMS").longValue())
    assert(sent.nonEmpty && sent.forall(ms => ms > 0L && ms <= caller.toMillis), s"in-flight bounds: $sent")
    assert(sent.contains(configured.toMillis), s"the shorter store bound was not used: $sent")
  }


  database.test("wide search charges identity and metadata responses together") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("identity-budget", None, 1, None)
    val capped = new MongoRetrieval(adapter.namespace, None, 1, None, RetrievalLimits.production,
      SearchLimits.production.copy(bytes = 16 * 1024L))
    val index = new IndexUnderTest(capped.units(backend.store))
    val id = "x" * RetrievalChecks.MaxSourceIdBytes
    index.put(source(id, "alpha", Set("reader")))
    // The local scan reads the long id twice, but no chunk is a candidate for the absent word.
    val wide = AttributeFilter.Not(AttributeFilter.Equal(field, AttributeValue("z" * (3 * 1024 * 1024))))
    val lexical = query(RetrievalMode.Lexical).copy(text = "absent", filters = Vector(wide))
    assertEquals(intercept[RetrievalError](index.search(lexical)).getMessage, "MongoDB retrieval search exceeds its read byte bound")
  }

  database.test("an admitted multi-batch read refuses after a slow continuation crosses the caller deadline") { db =>
    val backend = new MongoBackend(db, db.store())
    val adapter = backend.adapter("batch-deadline", None, 1, None)
    // More rows in the wide scan than the server's default first aggregation batch (101 documents).
    backend.store.write(unit => adapter.on(unit).putAll((1 to RetrievalViews.ScopeKeysPerRead).map(n =>
      source(s"head-$n", "alpha", Set("reader")))))
    val configured = 1500.millis
    val caller = 2.seconds
    val wireDelay = caller + 250.millis
    val addresses = new ConnectionString(db.server.uri)
    val port = addresses.getHosts.get(0).split(":")(1).toInt
    val scope = query(RetrievalMode.Lexical).copy(filters = Vector(AttributeFilter.Not(
      AttributeFilter.Equal(field, AttributeValue("z" * (3 * 1024 * 1024)))))).scope
    val page = ValuesQuery(scope, ValueCorpus.Heads, field, ValueOrder.ByValue, None, None, 1,
      ValuesBudget.Admitted(caller, _ => fail("the expired read reached its charge")))
    Using.resource(new SlowGetMore(port, wireDelay)) { proxy =>
      val endpoint = MongoEndpoint(s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=${addresses.getRequiredReplicaSetName}&directConnection=true", db.name, None)
      Using.resource(MongoStore.open(endpoint, ServerSuite.Limits.copy(statement = configured), "retrieval-batch-deadline")) { store =>
        assert(store.direct.prepared)
        val reads = profile(db) {
          val result = intercept[RetrievalError](store.read(unit => adapter.reads(unit).values(page)))
          assertEquals(result.reason, Some(UnavailableReason.DeadlineExceeded))
        }
        val aggregate = reads.find(_.getDocument("command").containsKey("aggregate")).get
        assertEquals(aggregate.getDocument("command").getNumber("maxTimeMS").longValue(), configured.toMillis)
        val continued = reads.find(_.getDocument("command").containsKey("getMore")).get
        assert(continued.getNumber("nreturned").longValue() > 0L, "the server must have answered the continuation")
      }
    }
  }

}
