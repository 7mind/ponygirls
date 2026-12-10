package ponygirls.retrieval.mongodb

import ponygirls.mongodb.ServerSuite
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule, WordCandidates}
import ponygirls.retrieval.contract.{ControlledFixtures, IndexUnderTest}

final class MongoRankingSuite extends ServerSuite {
  import ControlledFixtures.{provenance, query, source}

  private val scope = query(RetrievalMode.Lexical).scope
  private def ranked(scope: RetrievalScope, text: String): RankRequest = RankRequest(scope, RetrievalMode.Lexical,
    Some(LexicalRule.compileWeb(text)), Vector.empty, HybridReach.Embedded, WordCandidates.AllMatches, SemanticWindow.Chunks,
    RankRequest.SemanticScan.BestEffort, SourceOrder.Utf8, 2, RankPage.Page(0, 20), ReadDeadline.StoreDefault)
  private def membership(scope: RetrievalScope, text: String): MembersRequest = MembersRequest(scope, ValueCorpus.Heads,
    Vector(MemberClause(LexicalRule.compileTerm(Vector(text)), Vector.empty, Vector.empty)), SourceOrder.Utf8, ReadDeadline.StoreDefault)

  database.test("rank and membership budget identities but do not fetch bodies; a refusal does not fold a partial answer") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "reference-budget"
    val normal = backend.adapter(namespace, None, 1, None)
    val index = new IndexUnderTest(normal.units(backend.store))
    val bytes = 4096
    val capped = new IndexUnderTest(new MongoRetrieval(namespace, None, 1, None, RetrievalLimits.production,
      SearchLimits.production.copy(bytes = bytes)).units(backend.store))
    val input = source("source", "", Set("reader")).copy(chunks = List(InputChunk("short", "alpha " + "!" * (2 * bytes), provenance)))
    index.put(input)
    assertEquals(capped.read(_.rank(ranked(scope, "alpha"), None)).refs.map(_.chunkId), List("short"))
    val request = membership(scope, "alpha")
    assertEquals(capped.read(_.members(request, List.empty[String])((acc, row) => row.matches.head.chunkId :: acc)), List("short"))
    index.put(input.copy(id = "zz", chunks = List(InputChunk("i" * (2 * bytes), "alpha", provenance))))
    assertEquals(intercept[RetrievalError](capped.read(_.rank(ranked(scope, "alpha"), None))).reason, Some(UnavailableReason.CapacityExceeded))
    var folded = false
    val failure = intercept[RetrievalError](capped.read(_.members(request, ())((_, _) => folded = true)))
    assertEquals(failure.reason, Some(UnavailableReason.CapacityExceeded))
    assert(!folded)
  }

  database.test("one lexical page and membership fold order across separate explicit-id command batches") { db =>
    val backend = new MongoBackend(db, db.store())
    val index = new IndexUnderTest(backend.index("explicit-runs", None, 1, None))
    val first = "3a0"
    val second = "3a9"
    val fillers = (0 until 998).iterator.map { i =>
      val prefix = s"3a:$i"
      prefix + "x" * (RetrievalChecks.MaxSourceIdBytes - prefix.length)
    }.toSet
    val among = scope.copy(among = Some(SourceIds.of(fillers ++ Set(first, second))))
    index.unit { unit =>
      unit.put(source(first, "alpha", Set("reader")))
      unit.put(source(second, "alpha", Set("reader")))
      val page = ranked(among, "alpha").copy(page = RankPage.Page(1, 1))
      val answer = unit.rank(page, None)
      assertEquals((answer.total, answer.refs.map(_.source)), (2L, List(second)))
      assertEquals(unit.rank(page.copy(sourceOrder = SourceOrder.Encoded), None).refs.map(_.source), List(first))
      assertEquals(unit.members(membership(among, "alpha"), Vector.empty[String])((acc, ref) => acc :+ ref.source), Vector(first, second))
    }
  }

  database.test("T2 and T3 refuse one oversized Boolean scope, not separate representable membership clauses") { db =>
    val backend = new MongoBackend(db, db.store())
    val index = new IndexUnderTest(backend.index("scope-command", None, 1, None))
    val key = ControlledFixtures.field
    val bytes = 9 * 1024 * 1024
    val a = AttributeFilter.Equal(key, AttributeValue("a" * bytes))
    val b = AttributeFilter.Equal(key, AttributeValue("b" * bytes))
    val tooWide = AttributeFilter.Or(a, b)
    val lexical = query(RetrievalMode.Lexical).copy(text = "alpha", filters = Vector(tooWide))
    val values = ValuesQuery(lexical.scope, ValueCorpus.Heads, key, ValueOrder.ByValue, None, None, 1, ValuesBudget.Unrestricted)
    val facets = FacetsQuery(lexical.scope, ValueCorpus.Heads, Vector(FacetField(0, key, 1)), ValuesBudget.Unrestricted)
    def refused[A](work: => A): Unit =
      assertEquals(intercept[RetrievalError](work).reason, Some(UnavailableReason.CapacityExceeded))
    refused(index.search(lexical))
    refused(index.read(_.visible(lexical, "source")))
    refused(index.read(_.values(values)))
    refused(index.read(_.facets(facets)))
    refused(index.read(_.rank(ranked(lexical.scope, "alpha"), None)))
    val request = membership(scope, "alpha")
    val clause = request.clauses.head
    refused(index.read(_.members(request.copy(scope = lexical.scope), ())((_, _) => ())))
    refused(index.read(_.members(request.copy(clauses = Vector(clause.copy(filters = Vector(tooWide)))), ())((_, _) => ())))
    index.put(source("source", "alpha", Set("reader")))
    val clauses = Vector(a, b).map(filter => clause.copy(filters = Vector(AttributeFilter.Not(filter))))
    val chosen = index.read(_.members(request.copy(clauses = clauses), Vector.empty[MemberRef])(_ :+ _))
    assertEquals(chosen.flatMap(_.matches.map(_.clause)), Vector(0, 1))
  }

  database.test("retained lexical evidence and membership reassemble postings split across chunk page batches") { db =>
    val backend = new MongoBackend(db, db.store())
    val namespace = "split-postings"
    val limits = RetrievalLimits.production.copy(pageBytes = 2048)
    val index = new IndexUnderTest(backend.adapter(namespace, None, 1, None, limits).units(backend.store))
    val text = "quiet " * 4000 + "alpha beta"
    val chunk = InputChunk("split", text, provenance)
    index.put(source("source", "", Set("reader")).copy(chunks = List(chunk, InputChunk("later", "alpha beta", provenance))))
    assert(backend.sources(namespace).head._2.head.get.pagesOf(0).size > RetrievalViews.SearchPagesPerRead)
    val answer = index.read(_.rank(ranked(scope, "\"alpha beta\""), None))
    assertEquals(answer.refs.map(r => (r.ordinal, r.chunkId, r.credit)), List((0, "split", 2L), (1, "later", 2L)))
    val members = index.read(_.members(membership(scope, "alpha beta"), Vector.empty[MemberRef])(_ :+ _))
    assertEquals(members.flatMap(_.matches), Vector(MemberMatch(0, 0, "split")))
  }
}
