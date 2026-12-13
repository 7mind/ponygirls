package haystack.query

import munit.FunSuite
import java.time.Instant
import ponygirls.losslessjson.LosslessJson as J
import ponygirls.retrieval.{FacetsQuery, FacetValueCount, MemberRef, MembersRequest, Outstanding, Ranked, RankRequest, RetrievalError, RetrievalHit, RetrievalMode, RetrievalPage, RetrievalQuery, RetrievalReads, SourceProjection, UnavailableReason, ValueCount, ValuesQuery, WorkClaim}
import haystack.domain.*

/** Blackbox-Atomic: the invariants of a find's input, which no store is asked to answer when they are broken, and the
  * kernel over items without an index. */
class FindKernelTest extends FunSuite {
  private val at = Instant.parse("2026-10-07T18:00:00Z")
  private val vector = List(1.0, 0.0, 0.0)
  private def plan(query: String): FindPlan = FindPlan.of(query, Parser.parseUnified(query))
  private val byKey = FindOrder.Column(SearchSort("key", "asc"))
  private val text = FindInput(plan("deploy"), Some(RetrievalMode.Hybrid), Map(0 -> vector), FindOrder.Relevance, None, 20, false, at, FindBounds.Production)
  private val browse = FindInput(plan("type:fact"), None, Map.empty, byKey, None, 20, false, at, FindBounds.Production)
  private val relevanceAt = FindPosition.Relevance(Score.contribution(1), at, "p", "a")
  private val columnAt = FindPosition.Column(SearchPosition("p", "a", "p"))
  private def refused(build: => FindInput)(implicit location: munit.Location): Unit = { intercept[IllegalArgumentException](build); () }
  private def item(key: String, title: String, seconds: Long): StoredItem = {
    val split = key.indexOf(':')
    StoredItem(ItemKey(key.take(split), key.substring(split + 1)), 1L, ItemDocument(title, "d", J.parse("{}", J.StandardLimits).toOption.get, "fact", "actual", "low", "cleared", Vector.empty), "",
      ItemMetadata(at.plusSeconds(seconds), "alice", at.plusSeconds(seconds), "alice"))
  }

  test("R40: a page has 1 to 100 rows") {
    assertEquals((text.copy(limit = 1).limit, text.copy(limit = 100).limit, FindInput.MaxLimit), (1, 100, 100))
    refused(text.copy(limit = 0))
    refused(text.copy(limit = 101))
  }
  test("R40: a mode answers exactly a query with search text") {
    refused(text.copy(mode = None, vectors = Map.empty))
    refused(browse.copy(mode = Some(RetrievalMode.Lexical)))
  }
  test("R40: there is a vector for every search text exactly in semantic and hybrid mode") {
    assertEquals(text.copy(mode = Some(RetrievalMode.Semantic)).vectors, Map(0 -> vector))
    assertEquals(text.copy(mode = Some(RetrievalMode.Lexical), vectors = Map.empty).vectors, Map.empty[Int, List[Double]])
    refused(text.copy(vectors = Map.empty))
    refused(text.copy(vectors = Map(1 -> vector)))
    refused(text.copy(vectors = Map(0 -> vector, 1 -> vector)))
    refused(text.copy(mode = Some(RetrievalMode.Lexical)))
    refused(text.copy(plan = plan("deploy OR rollback")))
    refused(browse.copy(vectors = Map(0 -> vector)))
  }
  test("R40: relevance order needs a search text, and the position is of the kind of the order") {
    refused(browse.copy(order = FindOrder.Relevance))
    assertEquals(text.copy(after = Some(relevanceAt)).after, Some(relevanceAt))
    assertEquals(text.copy(order = byKey, after = Some(columnAt)).after, Some(columnAt))
    refused(text.copy(after = Some(columnAt)))
    refused(text.copy(order = byKey, after = Some(relevanceAt)))
    refused(browse.copy(after = Some(relevanceAt)))
  }
  test("K1: a query without search text, and a lexical one, make no call of the index") {
    val untouchable = new RetrievalReads {
      private def called: Nothing = throw new AssertionError("the index was called")
      def accepted(claim: WorkClaim, firstOrdinal: Int, count: Int): Option[List[List[Double]]] = called
      def requireCurrent(claim: WorkClaim): Unit = called
      def rank(request: RankRequest, vector: Option[List[Double]]): Ranked = throw new AssertionError("unexpected rank")
      def members[A](request: MembersRequest, initial: A)(append: (A, MemberRef) => A): A = throw new AssertionError("unexpected membership")
      def search(query: RetrievalQuery, vector: Option[List[Double]]): RetrievalPage = called
      def visible(query: RetrievalQuery, id: String): Boolean = called
      def visible(query: RetrievalQuery, hit: RetrievalHit): Boolean = called
      def values(query: ValuesQuery): List[ValueCount] = called
      def facets(query: FacetsQuery): List[FacetValueCount] = called
      def outstanding(sources: Seq[SourceProjection]): Outstanding = called
    }
    val items = Vector(item("p:a", "deploy one", 1), item("p:b", "other", 2))
    val browsed = FindKernel.answer(items, browse.copy(evidence = true), Some(untouchable), _ => true)
    assertEquals((browsed.rows.map(_.summary.item), browsed.pending, browsed.total), (Vector("a", "b"), 0L, None))
    val lexical = FindKernel.answer(items, text.copy(mode = Some(RetrievalMode.Lexical), vectors = Map.empty, evidence = true), Some(untouchable), _ => true)
    assertEquals((lexical.rows.map(_.summary.item), lexical.pending, lexical.total), (Vector("a"), 0L, Some(1L)))
    intercept[AssertionError](FindKernel.answer(items, text, Some(untouchable), _ => true))
  }
  test("the kernel over items without an index answers lexical finds, refuses vectors as not configured, and refuses an invalid sort") {
    val items = Vector(item("p:a", "deploy one", 1), item("p:b", "deploy two", 2), item("p:c", "other", 3))
    val lexical = text.copy(mode = Some(RetrievalMode.Lexical), vectors = Map.empty, limit = 1)
    val first = FindKernel.answer(items, lexical, None, _ => true)
    assertEquals((first.rows.map(_.summary.item), first.rows.map(_.score.map(Score.text)), first.more, first.total, first.pending),
      (Vector("b"), Vector(Some("0.016393442622950819672131147541")), true, Some(2L), 0L))
    val second = FindKernel.answer(items, lexical.copy(after = Some(first.rows.last.position(FindOrder.Relevance))), None, _ => true)
    assertEquals((second.rows.map(_.summary.item), second.more, second.total), (Vector("a"), false, Some(2L)))
    assertEquals(FindKernel.answer(items, lexical.copy(limit = 20), None, _.key.item != "b").rows.map(_.summary.item), Vector("a"))
    assertEquals(intercept[RetrievalError](FindKernel.answer(items, text, None, _ => true)).reason, Some(UnavailableReason.NotConfigured))
    assertEquals(intercept[Fault](FindKernel.answer(items, browse.copy(order = FindOrder.Column(SearchSort("size", "asc"))), None, _ => true)).code, "bad-envelope")
    intercept[IllegalArgumentException](first.rows.last.copy(score = None).position(FindOrder.Relevance))
  }
}
