package ponygirls.retrieval.clickhouse

import java.time.Instant
import ponygirls.clickhouse.RequestLimits
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import scala.concurrent.duration.*

final class ClickHouseScopeTransportSuite extends OnClickHouse {
  import ControlledFixtures.{field, query, source}

  test("a wide explicit id set narrows one selection at the write unit's snapshot") {
    val index = fixture(None).index
    val count = 20
    def id(n: Int): String = n.toString.reverse.padTo(RetrievalChecks.MaxSourceIdBytes, 'x')
    val included = id(1)
    val leftOut = id(count + 1)
    val scope = query(RetrievalMode.Lexical).copy(among = Some(SourceIds.of((1 to count).map(id).toSet)), under = Some(IdPrefixes.one("wrong")))
    def head(name: String): SourceProjection = source(name, "alpha", Set("reader")).copy(attributes = Vector(ProjectionAttribute(field, AttributeValue("found"))))
    val values = ValuesQuery(scope.scope, ValueCorpus.Heads, field, ValueOrder.ByValue, None, None, 10, ValuesBudget.Unrestricted)
    index.put(head(leftOut))
    index.unit { u =>
      u.put(head(included))
      val page = u.search(scope, None)
      assertEquals((page.hits.map(_.id), page.total), (List(included), 1L))
      assertEquals(u.values(values), List(ValueCount(AttributeValue("found"), 1L)))
      assert(u.visible(scope, page.hits.head))
      assert(!u.visible(scope, leftOut))
      u.remove(included)
      assertEquals(u.search(scope, None).total, 0L)
      assertEquals(u.values(values), Nil)
    }
  }

  test("an operand bigger than a request field is exact including controls and raw byte order") {
    val index = fixture(None).index
    val shared = "x" * RequestLimits.server.valueBytes
    val raw = AttributeValue(shared + "\u0000\u000b\"\\")
    val next = AttributeValue(shared + "\u0001")
    val q = query(RetrievalMode.Lexical)
    index.put(source("one", "alpha", Set("reader")).copy(attributes = Vector(ProjectionAttribute(field, raw), ProjectionAttribute(field, next))))
    val filtered = q.copy(filters = Vector(AttributeFilter.Range(field, None, Some(raw))))
    assertEquals(index.search(filtered).hits.map(_.id), List("one"))
    var charged = Vector.empty[Long]
    val budget = ValuesBudget.Admitted(5.seconds, bytes => charged :+= bytes)
    val base = ValuesQuery(q.scope, ValueCorpus.Heads, field, ValueOrder.ByValue, None, None, 1, budget)
    assertEquals(index.read(_.values(base)), List(ValueCount(raw, 1L)))
    assertEquals(index.read(_.values(base.copy(after = Some(ValueCursor.ByValue(raw))))), List(ValueCount(next, 1L)))
    assertEquals(charged, Vector(ValueCount.bytes(raw, 1L), ValueCount.bytes(next, 1L)))
  }

  test("describing from a lexical-only handle refreshes the queue of the head's installed target") {
    val f = fixture()
    val head = source("head", "alpha", Set("reader"))
    f.index.put(head)
    val lexical = f.open(None, f.candidatesPerLeg, None)
    def describe(eligible: Boolean): Unit = lexical.unit(_.describe(head.id, head.version, head.attributes, head.audience,
      eligible, head.archived, head.expiresAt))
    describe(false)
    assertEquals(f.index.unit(_.claim(30, Instant.now())), None)
    describe(true)
    assertEquals(f.index.unit(_.claim(30, Instant.now())).map(_.sourceId), Some(head.id))
  }

}
