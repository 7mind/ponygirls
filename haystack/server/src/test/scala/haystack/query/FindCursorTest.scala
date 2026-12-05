package haystack.query

import munit.FunSuite
import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import ponygirls.retrieval.{RetrievalMode, UnavailableReason}

/** Blackbox-Atomic: the cursors of `find` (`FindCursor`): their exact format, what they bind, and every refusal. */
class FindCursorTest extends FunSuite {
  private val at = Instant.parse("2026-10-07T18:00:00.000001Z")
  private val column = CursorScope("type:decision", 20, SearchSort("modified-at", "desc"), preferRelevance = true, texts = false, directive = None)
  private val relevance = CursorScope("deploy", 20, SearchSort("key", "asc"), preferRelevance = true, texts = true, directive = None)
  private val nothing = Answered(None, None)
  private val hybrid = Answered(Some(RetrievalMode.Hybrid), None)
  private val columnAt = FindPosition.Column(SearchPosition("p", "a", at.toString))
  private val relevanceAt = FindPosition.Relevance(Score.contribution(1), at, "p", "a")
  private def sha(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)).map(b => f"${b & 255}%02x").mkString
  private def encoded(json: String): String = Base64.getUrlEncoder.withoutPadding.encodeToString(json.getBytes(UTF_8))
  private def json(cursor: String): String = new String(Base64.getUrlDecoder.decode(cursor), UTF_8)
  private def array(members: String*): String = members.map(member => "\"" + member + "\"").mkString("[", ",", "]")
  /** A cursor with these members after the version and the fingerprint, under the fingerprint of these inputs. */
  private def raw(fingerprintInputs: String, members: String*): String = encoded(array(("haystack-find-v1" +: sha(fingerprintInputs) +: members)*))
  private def refused(cursor: String, scope: CursorScope)(implicit location: munit.Location): Unit = { intercept[InvalidCursor](FindCursor.decode(cursor, scope)); () }

  test("C1: both kinds round-trip, in the format of R24") {
    val byColumn = FindCursor.encode(column, nothing, columnAt)
    assertEquals(json(byColumn), array("haystack-find-v1", sha("""["haystack-find-v1","type:decision",20,"modified-at","desc",true,"column","",""]"""), "", "", "column", "p", "a", "2026-10-07T18:00:00.000001Z"))
    assertEquals(FindCursor.decode(byColumn, column), (nothing, columnAt))
    val byRelevance = FindCursor.encode(relevance, hybrid, relevanceAt)
    assertEquals(json(byRelevance), array("haystack-find-v1", sha("""["haystack-find-v1","deploy",20,"key","asc",true,"relevance","hybrid",""]"""), "hybrid", "", "relevance", "p", "a",
      "0.016393442622950819672131147541", "2026-10-07T18:00:00.000001Z"))
    assertEquals(FindCursor.decode(byRelevance, relevance), (hybrid, relevanceAt))
    assert(!byColumn.contains('=') && !byRelevance.contains('='))
    assertEquals(FindCursor.Version, "haystack-find-v1")
  }
  test("C1: a cursor carries each mode and reason its query can be answered in, and a text query in column order has its mode") {
    val defaulted = Answered(Some(RetrievalMode.Lexical), Some(UnavailableReason.NotConfigured))
    val failed = Answered(Some(RetrievalMode.Lexical), Some(UnavailableReason.EmbeddingFailed))
    for (answered <- Vector(hybrid, defaulted, failed)) assertEquals(FindCursor.decode(FindCursor.encode(relevance, answered, relevanceAt), relevance), (answered, relevanceAt))
    assertEquals(json(FindCursor.encode(relevance, defaulted, relevanceAt)).split(",").slice(2, 4).toVector, Vector("\"lexical\"", "\"not-configured\""))
    assertEquals(json(FindCursor.encode(relevance, failed, relevanceAt)).split(",").slice(2, 4).toVector, Vector("\"lexical\"", "\"embedding-failed\""))
    for (mode <- Vector(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid)) {
      val asked = relevance.copy(directive = Some(mode))
      assertEquals(FindCursor.decode(FindCursor.encode(asked, Answered(Some(mode), None), relevanceAt), asked), (Answered(Some(mode), None), relevanceAt))
    }
    val textByColumn = relevance.copy(preferRelevance = false)
    val byKey = FindPosition.Column(SearchPosition("p", "a", "p"))
    assertEquals(FindCursor.decode(FindCursor.encode(textByColumn, hybrid, byKey), textByColumn), (hybrid, byKey))
  }
  test("C1: a score above 1 round-trips") {
    val high = FindPosition.Relevance(Score.sum(Vector.fill(62)(Score.contribution(1))), at, "p", "a")
    val asked = relevance.copy(directive = Some(RetrievalMode.Lexical))
    val cursor = FindCursor.encode(asked, Answered(Some(RetrievalMode.Lexical), None), high)
    assert(json(cursor).contains("\"1.016393442622950819672131147542\""), json(cursor))
    assertEquals(FindCursor.decode(cursor, asked), (Answered(Some(RetrievalMode.Lexical), None), high))
  }
  test("C1: a query with a directive and no search text accepts its cursor, whose mode and reason are empty") {
    val asked = column.copy(query = "mode:semantic type:decision", directive = Some(RetrievalMode.Semantic))
    val cursor = FindCursor.encode(asked, nothing, columnAt)
    assertEquals(json(cursor).split(",").slice(2, 4).toVector, Vector("\"\"", "\"\""))
    assertEquals(FindCursor.decode(cursor, asked), (nothing, columnAt))
  }
  test("C1: a change of each bound input is invalid-cursor") {
    val byColumn = FindCursor.encode(column, nothing, columnAt)
    val byRelevance = FindCursor.encode(relevance, hybrid, relevanceAt)
    refused(byColumn, column.copy(query = "type:decision "))
    refused(byColumn, column.copy(limit = 21))
    refused(byColumn, column.copy(sort = SearchSort("modified-at", "asc")))
    refused(byColumn, column.copy(sort = SearchSort("title", "desc")))
    refused(byColumn, column.copy(preferRelevance = false))
    refused(byRelevance, relevance.copy(query = "Deploy"))
    refused(byRelevance, relevance.copy(limit = 19))
    refused(byRelevance, relevance.copy(sort = SearchSort("key", "desc")))
    refused(byRelevance, relevance.copy(preferRelevance = false))
    refused(byRelevance, relevance.copy(directive = Some(RetrievalMode.Lexical)))
    assertEquals(intercept[InvalidCursor](FindCursor.decode(byColumn, column.copy(limit = 21))).code, "invalid-cursor")
  }
  test("C1: a cursor of search is refused, and search refuses a cursor of find") {
    val input = SearchInput("type:decision", limit = 20, sort = SearchSort("modified-at", "desc"))
    val ofSearch = Search.encodeCursor(Search.fingerprint(input), SearchPosition("p", "a", at.toString))
    refused(ofSearch, column)
    intercept[InvalidCursor](Search.search(Vector.empty, input.copy(cursor = Some(FindCursor.encode(column, nothing, columnAt)))))
  }
  private val columnInputs = """["haystack-find-v1","type:decision",20,"modified-at","desc",true,"column","",""]"""
  private val relevanceInputs = """["haystack-find-v1","deploy",20,"key","asc",true,"relevance","hybrid",""]"""
  private val Rank1 = "0.016393442622950819672131147541"
  test("C1: the shape of a cursor: the alphabet, the canonical form, the bound, an array of strings of its kind's length, the version, the kind") {
    val good = raw(columnInputs, "", "", "column", "p", "a", at.toString)
    assertEquals(FindCursor.decode(good, column), (nothing, columnAt))
    refused("", column)
    refused(good + "=", column)
    refused(good.dropRight(1) + "+", column)
    // The same bytes under another last character: the unused bits of the last character are not zero.
    val slack = Vector("a", "ab", "abc").map(item => raw(columnInputs, "", "", "column", "p", item, at.toString)).find(_.length % 4 != 0).get
    assertEquals(FindCursor.decode(slack, column)._1, nothing)
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    refused(slack.dropRight(1) + alphabet(alphabet.indexOf(slack.last) + 1), column)
    refused(encoded("not json"), column)
    refused(encoded("{}"), column)
    refused(raw(columnInputs, "", "", "column", "p", "a"), column)
    refused(raw(columnInputs, "", "", "column", "p", "a", at.toString, "more"), column)
    refused(encoded(s"""["haystack-find-v1","${sha(columnInputs)}","","","column","p","a",7]"""), column)
    refused(encoded(array("haystack-find-v2", sha(columnInputs.replace("-v1", "-v2")), "", "", "column", "p", "a", at.toString)), column)
    refused(encoded(array("haystack-find-v1", "0" * 64, "", "", "column", "p", "a", at.toString)), column)
    refused(raw(columnInputs, "", "", "relevance", "p", "a", at.toString), column)
    refused(raw(relevanceInputs, "hybrid", "", "column", "p", "a", Rank1, at.toString), relevance)
    refused(raw(columnInputs, "", "", "column", "p", "a", at.toString + " " * Search.CursorMaxChars), column)
  }
  test("C1: the position of a column cursor passes the checks of search for the sort field") {
    def under(field: String, value: String): (String, CursorScope) = {
      val scope = column.copy(sort = SearchSort(field, "asc"))
      raw(s"""["haystack-find-v1","type:decision",20,"$field","asc",true,"column","",""]""", "", "", "column", "p", "a", value) -> scope
    }
    for ((field, value) <- Vector("key" -> "p", "project" -> "p", "revision" -> "12", "modified-at" -> "2026-10-07T18:00:00Z", "human-attention" -> "required", "title" -> "t" * 512, "type" -> "fact")) {
      val (cursor, scope) = under(field, value)
      assertEquals(FindCursor.decode(cursor, scope), (nothing, FindPosition.Column(SearchPosition("p", "a", value))), field)
    }
    for ((field, value) <- Vector("key" -> "q", "project" -> "", "revision" -> "0", "revision" -> "1.5", "revision" -> "99999999999999999999", "modified-at" -> "2026-10-07T18:00:00.0Z",
        "modified-at" -> "2026-13-07T18:00:00Z", "modified-at" -> "0000-10-07T18:00:00Z", "human-attention" -> "maybe", "title" -> "t" * 513, "title" -> "", "type" -> "t" * 129)) {
      val (cursor, scope) = under(field, value)
      refused(cursor, scope)
    }
    refused(raw(columnInputs, "", "", "column", "", "a", at.toString), column)
    refused(raw(columnInputs, "", "", "column", "p", "a" * 257, at.toString), column)
  }
  test("C1: the position of a relevance cursor: valid key components, the score's canonical decimal, a canonical instant") {
    def cursorAt(members: String*): String = raw(relevanceInputs, (Vector("hybrid", "", "relevance") ++ members)*)
    assertEquals(FindCursor.decode(cursorAt("p", "a", Rank1, "2026-10-07T18:00:00Z"), relevance), (hybrid, FindPosition.Relevance(Score.contribution(1), Instant.parse("2026-10-07T18:00:00Z"), "p", "a")))
    assertEquals(FindCursor.decode(cursorAt("p", "a", "0." + "0" * 30, "2026-10-07T18:00:00Z"), relevance)._2, FindPosition.Relevance(Score.Zero, Instant.parse("2026-10-07T18:00:00Z"), "p", "a"))
    assertEquals(FindCursor.decode(cursorAt("p", "a", "12." + "5" * 30, "2026-10-07T18:00:00Z"), relevance)._2, FindPosition.Relevance(BigDecimal("12." + "5" * 30), Instant.parse("2026-10-07T18:00:00Z"), "p", "a"))
    for (score <- Vector("0.5", "1", "." + "0" * 30, "-" + Rank1, "0" + Rank1, "0." + "0" * 31, "0." + "0" * 29, "0,0" + "0" * 29, "1e-3", "")) refused(cursorAt("p", "a", score, "2026-10-07T18:00:00Z"), relevance)
    for (time <- Vector("2026-10-07T18:00:00.0Z", "2026-10-07T18:00:00+00:00", "2026-10-07 18:00:00Z", "0000-10-07T18:00:00Z", "2026-02-30T18:00:00Z", "")) refused(cursorAt("p", "a", Rank1, time), relevance)
    refused(cursorAt("", "a", Rank1, "2026-10-07T18:00:00Z"), relevance)
    refused(cursorAt("p", "", Rank1, "2026-10-07T18:00:00Z"), relevance)
  }
  test("C1: each impossible mode or reason is invalid-cursor") {
    def of(scope: CursorScope, mode: String, reason: String): String = {
      val kind = if (scope.texts && scope.preferRelevance) "relevance" else "column"
      val inputs = s"""["haystack-find-v1","${scope.query}",${scope.limit},"${scope.sort.field}","${scope.sort.direction}",${scope.preferRelevance},"$kind","$mode","$reason"]"""
      if (kind == "relevance") raw(inputs, mode, reason, kind, "p", "a", Rank1, "2026-10-07T18:00:00Z") else raw(inputs, mode, reason, kind, "p", "a", "2026-10-07T18:00:00Z")
    }
    val asked = (mode: RetrievalMode) => relevance.copy(directive = Some(mode))
    // What is possible, built the same way: the refusals below are of the mode and the reason, not of the helper.
    assertEquals(FindCursor.decode(of(relevance, "hybrid", ""), relevance)._1, hybrid)
    assertEquals(FindCursor.decode(of(relevance, "lexical", "embedding-failed"), relevance)._1, Answered(Some(RetrievalMode.Lexical), Some(UnavailableReason.EmbeddingFailed)))
    assertEquals(FindCursor.decode(of(asked(RetrievalMode.Semantic), "semantic", ""), asked(RetrievalMode.Semantic))._1, Answered(Some(RetrievalMode.Semantic), None))
    assertEquals(FindCursor.decode(of(column, "", ""), column)._1, nothing)
    refused(of(relevance, "", ""), relevance)
    refused(of(relevance, "semantic", ""), relevance)
    refused(of(relevance, "lexical", ""), relevance)
    refused(of(relevance, "hybrid", "not-configured"), relevance)
    refused(of(relevance, "lexical", "provider-down"), relevance)
    refused(of(relevance, "Hybrid", ""), relevance)
    refused(of(relevance, "fast", ""), relevance)
    refused(of(asked(RetrievalMode.Semantic), "hybrid", ""), asked(RetrievalMode.Semantic))
    refused(of(asked(RetrievalMode.Lexical), "lexical", "not-configured"), asked(RetrievalMode.Lexical))
    refused(of(asked(RetrievalMode.Hybrid), "lexical", "embedding-failed"), asked(RetrievalMode.Hybrid))
    refused(of(column, "lexical", ""), column)
    refused(of(column, "", "not-configured"), column)
    val directed = column.copy(directive = Some(RetrievalMode.Semantic))
    refused(of(directed, "semantic", ""), directed)
  }
  test("C1: no cursor is written for an answer its query cannot have, or for a position of the other order") {
    intercept[IllegalArgumentException](FindCursor.encode(relevance, nothing, relevanceAt))
    intercept[IllegalArgumentException](FindCursor.encode(column, hybrid, columnAt))
    intercept[IllegalArgumentException](FindCursor.encode(relevance, hybrid, columnAt))
    intercept[IllegalArgumentException](FindCursor.encode(column, nothing, relevanceAt))
  }
  test("C1: the order is by relevance exactly when the request prefers it and the query has search text") {
    val sort = SearchSort("title", "desc")
    assertEquals(FindOrder.of(sort, preferRelevance = true, texts = true), FindOrder.Relevance)
    assertEquals(Vector(FindOrder.of(sort, true, false), FindOrder.of(sort, false, true), FindOrder.of(sort, false, false)), Vector.fill(3)(FindOrder.Column(sort): FindOrder))
  }
}
