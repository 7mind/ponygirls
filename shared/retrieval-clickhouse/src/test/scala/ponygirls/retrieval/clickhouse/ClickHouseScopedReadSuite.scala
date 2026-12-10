package ponygirls.retrieval.clickhouse

import cats.effect.IO
import java.util.concurrent.atomic.AtomicLong
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, Engines, Parameter, RecordingWire, ServerSuite, SnapshotQuery, SnapshotTable, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{ControlledFixtures, IndexUnderTest}
import scala.concurrent.duration.*

final class ClickHouseScopedReadSuite extends ServerSuite {
  import ControlledFixtures.{field, query, source}

  private def tagged(id: String, raw: AttributeValue): SourceProjection =
    source(id, "alpha", Set("reader")).copy(attributes = Vector(ProjectionAttribute(field, raw)))

  store.test("a wide explicit id set cannot distinguish denied heads from missing heads at the lookup answer bound") { db =>
    val bytes = 2048L
    val config = Engines.config(db, Engines.Units).copy(maxAnswerBytes = bytes)
    val index = new ClickHouseRetrieval("lookup-bound", None, 1, None)
    val ids = (1 to 100).map(i => s"id-$i".padTo(1024, 'x'))
    val scoped = query(RetrievalMode.Lexical).withReader("reader").copy(among = Some(SourceIds.of(ids.toSet)))
    val values = ValuesQuery(scoped.scope, ValueCorpus.Heads, field, ValueOrder.ByValue, None, None, 10, ValuesBudget.Unrestricted)
    run(ClickHouseEngine.resource(config).evalTap(_.createTables(index.tables)).use { engine =>
      val held = index.units(engine)
      def read = held.read { r => (r.values(values), r.search(scoped, None)) }
      for {
        _ <- held.unit { w => w.setAdmissionEnabled("reader", true); w.setAdmissionEnabled("unrelated", true) }
        absent <- read
        _ <- held.unit(_.putAll(ids.map(id => tagged(id, AttributeValue("denied")).copy(chunks = Nil, admissionOwner = Some("unrelated")))))
        denied <- read
        _ <- held.unit(_.put(tagged("mine", AttributeValue("allowed")).copy(chunks = Nil, admissionOwner = Some("reader"))))
        one <- held.read(_.values(values.copy(scope = scoped.copy(among = Some(SourceIds.of(ids.toSet + "mine"))).scope)))
      } yield {
        assertEquals(absent, (Nil, RetrievalPage(Nil, 0L, CountScope.ExactMatches, None, 0L)))
        assertEquals(denied, absent)
        assertEquals(one, List(ValueCount(AttributeValue("allowed"), 1L)))
      }
    })
  }

  store.test("a covering prefix hint that would overflow the complete scoped request is omitted") { db =>
    val index = new ClickHouseRetrieval("hint-envelope", None, 1, None)
    def id(i: Int): String = s"prefix-$i-".padTo(RetrievalChecks.MaxSourceIdBytes, 'p')
    val starts = (1 to 11).map(id)
    val value = AttributeValue("x" * (700 * 1024))
    val q = query(RetrievalMode.Lexical).copy(filters = Vector(AttributeFilter.Equal(field, value)))
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val held = new IndexUnderTest(index.units(engine))
      held.put(tagged(starts.head, value))
      val plain = held.search(q)
      assertEquals(plain.hits.map(_.id), List(starts.head))
      assertEquals(held.search(q.copy(under = Some(IdPrefixes.of(starts.toSet)))), plain)
      // The same scope also works when the exact-id lookup must split a transport batch around the operand.
      assertEquals(held.search(q.copy(among = Some(SourceIds.of((1 to 20).map(id).toSet)))), plain)
    } })
  }

  store.test("separate equal leaves count towards validation but do not multiply a principal query's request size") { db =>
    val index = new ClickHouseRetrieval("repeated-equalities", None, 1, None)
    val value = AttributeValue("v" * (13 * 1024))
    val equalities = Vector.tabulate(RetrievalUnit.MaxFilters)(_ => AttributeFilter.Equal(field, value))
    val q = query(RetrievalMode.Lexical).copy(filters = equalities)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val held = new IndexUnderTest(index.units(engine))
      held.put(tagged("one", value))
      val single = held.search(q.copy(filters = equalities.take(1)))
      assertEquals(single.hits.map(_.id), List("one"))
      assertEquals(held.search(q), single)
      assertEquals(intercept[RetrievalError](held.search(q.copy(filters = equalities :+ equalities.head))).code, "invalid")
    } })
  }

  store.test("an admitted read keeps a server refusal only if it arrives before the caller deadline") { db =>
    val within = 5.seconds
    val now = new AtomicLong
    val inner = db.wire()
    val wire = new Wire {
      def send(request: WireRequest): WireAnswer = {
        val answer = inner.send(request)
        request.query.collectFirst { case ("param_reply_at", nanos) => nanos.toLong }.foreach(now.set)
        answer
      }
    }
    val empty = new ClickHouseRetrieval("deadline-refusal", None, 1, None)
    run(Engines.over(db, Engines.Units, wire).evalTap(_.createTables(empty.tables)).use { engine =>
      def refusedAt(elapsed: FiniteDuration) = engine.read { view =>
        now.set(0L)
        val read = new ValueRead(view, ValuesBudget.Admitted(within, _ => ()), () => now.get())
        val query = SnapshotQuery("SELECT throwIf(count() < {reply_at:UInt64}, 'refused read') AS rejected FROM heads",
          List(SnapshotTable("heads", Names.Source, "not-used")), List("reply_at" -> Parameter.Whole(elapsed.toNanos)))
        read.select(query)(_.whole("rejected"))
      }.attempt
      for {
        early <- refusedAt(within - 1.nano)
        late <- refusedAt(within)
      } yield {
        val throwIfCode = 395
        assertEquals(early, Left(ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(throwIfCode))))
        late match {
          case Left(error: RetrievalError) =>
            assertEquals(error.code, "unavailable")
            assertEquals(error.reason, Some(UnavailableReason.DeadlineExceeded))
          case other => fail(s"expected deadline-exceeded, got $other")
        }
      }
    })
  }

  store.test("admitted reads send the remaining deadline to the layout reads of marked and empty namespaces") { db =>
    val marked = new ClickHouseRetrieval("deadline-marked", None, 1, None)
    val empty = new ClickHouseRetrieval("deadline-empty", None, 1, None)
    val wire = new RecordingWire(db.wire())
    run(Engines.over(db, Engines.Units, wire).evalTap(_.createTables(marked.tables)).use { engine =>
      marked.units(engine).unit(_.put(tagged("one", AttributeValue("yes")))) *> IO.blocking {
        val q = query(RetrievalMode.Lexical)
        val within = 5.seconds
        val budget = ValuesBudget.Admitted(within, _ => ())
        val values = ValuesQuery(q.scope, ValueCorpus.Heads, field, ValueOrder.ByValue, None, None, 10, budget)
        val facets = FacetsQuery(q.scope, ValueCorpus.Heads, Vector(FacetField(0, field, 10)), budget)
        def checkLayout(work: => Any, empty: Boolean): Unit = {
          val before = wire.requests.size
          work
          val sent = wire.requests.drop(before).map(_.query.toMap)
          def reads(kind: String): List[Map[String, String]] = sent.filter(p => p.exists((key, value) => (key == "param_kind" || key.startsWith("param_snapshot_kind_")) && value == kind))
          for (kind <- List(Names.Rule) ++ (if (empty) Names.Layout +: ClickHouseRetrieval.DataKinds else Vector.empty)) {
            val checked = reads(kind)
            assert(checked.nonEmpty, kind)
            assert(checked.forall(r => BigDecimal(r("max_execution_time")) <= within.toSeconds), checked.map(_("max_execution_time")).toString)
          }
        }
        checkLayout(new IndexUnderTest(marked.units(engine)).read(_.values(values)), empty = false)
        checkLayout(new IndexUnderTest(empty.units(engine)).read(_.facets(facets)), empty = true)
      }
    })
  }
}
