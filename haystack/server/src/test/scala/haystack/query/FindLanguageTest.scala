package haystack.query

import munit.FunSuite
import ponygirls.retrieval.RetrievalMode
import haystack.domain.*
import ponygirls.losslessjson.LosslessJson as J
import java.time.Instant

/** Blackbox-Atomic: the unified language's entry point (`Parser.parseUnified`, the Browse language with the directive
  * `mode:`), and the language of `search`, `analyze` and `complete`, which a `mode:` token leaves as it was. */
class FindLanguageTest extends FunSuite {
  private def unified(query: String): ParsedQuery = Parser.parseUnified(query)
  private def directive(mode: RetrievalMode, start: Int, end: Int): Option[ModeDirective] = Some(ModeDirective(mode, Span(start, end)))
  private def refused(query: String): Vector[QueryDiagnostic] = intercept[InvalidQuery](Parser.parseUnified(query)).diagnostics
  private def diagnostic(message: String, start: Int, end: Int): Vector[QueryDiagnostic] = Vector(QueryDiagnostic(message, Span(start, end)))
  private val Value = "mode must be lexical, semantic, or hybrid"
  private val Placement = "mode directive must be at the top level of the query"
  private val Twice = "mode directive given twice"
  private val Separation = "mode directive must be separated from other terms by spaces"
  private val UnknownMode = "unknown attribute 'mode'"
  /** 15 groups of 33 tokens and one node each. */
  private val groups = Vector.fill(15)("(" * 16 + "a" + ")" * 16).mkString(" ")

  test("L1: a directive at the top level is read, in any case and at any place among the conjuncts") {
    assertEquals(unified("mode:lexical deploy"), ParsedQuery(Some(AstNode.Text(Vector("deploy"), Span(13, 19))), directive(RetrievalMode.Lexical, 0, 12)))
    assertEquals(unified("deploy MODE:Semantic type:fact"), ParsedQuery(Some(AstNode.And(Vector(AstNode.Text(Vector("deploy"), Span(0, 6)),
      AstNode.Pred(Predicate.Meta("type", "fact", Span(21, 30)))))), directive(RetrievalMode.Semantic, 7, 20)))
    assertEquals(unified("deploy type:fact Mode:HYBRID"), ParsedQuery(Parser.parseQuery("deploy type:fact"), directive(RetrievalMode.Hybrid, 17, 28)))
    assertEquals(unified("deploy AND mode:lexical AND failed"), ParsedQuery(Some(AstNode.And(Vector(AstNode.Text(Vector("deploy"), Span(0, 6)),
      AstNode.Text(Vector("failed"), Span(28, 34))))), directive(RetrievalMode.Lexical, 11, 23)))
    val grouped = unified("(type:fact OR type:decision) deploy mode:lexical")
    assertEquals(grouped, ParsedQuery(Parser.parseQuery("(type:fact OR type:decision) deploy"), directive(RetrievalMode.Lexical, 36, 48)))
  }
  test("L1: a directive alone browses everything, and the conjunction is built from its other operands") {
    assertEquals(unified("mode:hybrid"), ParsedQuery(None, directive(RetrievalMode.Hybrid, 0, 11)))
    assertEquals(unified("  mode:lexical  "), ParsedQuery(None, directive(RetrievalMode.Lexical, 2, 14)))
    assertEquals(unified("mode:lexical deploy").expression, Some(AstNode.Text(Vector("deploy"), Span(13, 19))))
    assertEquals(unified(""), ParsedQuery(None, None))
  }
  test("L1: the directive is no node of the 128 and one token of the 512") {
    val words = Vector.fill(Query.MaxNodes - 1)("a").mkString(" ")
    assertEquals(unified(words + " mode:lexical").expression, Parser.parseQuery(words))
    assertEquals(refused(words + " a mode:lexical").map(_.message), Vector(s"query exceeds ${Query.MaxNodes} nodes"))
    val full = groups + " " + Vector.fill(16)("a").mkString(" ")
    assertEquals(Lexer.lex(full + " mode:lexical").tokens.length, Query.MaxTokens)
    assertEquals(unified(full + " mode:lexical").directive, directive(RetrievalMode.Lexical, full.length + 1, full.length + 13))
    val beyond = full + " a mode:lexical"
    assertEquals(refused(beyond), diagnostic(s"query exceeds ${Query.MaxTokens} tokens", 0, beyond.length))
  }
  test("L1: a query without a directive is read as the language of search reads it") {
    Vector("deploy", "a OR b c NOT d", "(type:github-issue OR type:github-pr) NOT exists[\"/review\"]", "archived:all -draft \"flake lock\"",
      "modified-at >= \"2026-10-01T00:00:00Z\" tag:\"machine learning\"", "   ").foreach { query =>
      assertEquals(unified(query), ParsedQuery(Parser.parseQuery(query), None), query)
    }
    Vector("foo:bar", "a OR", "(a", "a )", "tag:", "\"open", "type:fact AND", "!").foreach { query =>
      assertEquals(refused(query), intercept[InvalidQuery](Parser.parseQuery(query)).diagnostics, query)
    }
  }

  test("L2: D1, a mode token whose value is none of the three, with the value's span or the token's") {
    assertEquals(refused("mode:fast"), diagnostic(Value, 5, 9))
    assertEquals(refused("deploy mode:fast"), diagnostic(Value, 12, 16))
    assertEquals(refused("mode:lexical:x"), diagnostic(Value, 5, 14))
    assertEquals(refused("mode:"), diagnostic(Value, 0, 5))
    assertEquals(refused("mode: lexical"), diagnostic(Value, 0, 5))
    assertEquals(refused("mode:\"lexical\""), diagnostic(Value, 0, 5))
    assertEquals(refused("deploy MODE: lexical"), diagnostic(Value, 7, 12))
  }
  test("L2: D2, a directive that is not an operand of a top-level conjunction without OR, with its token's span") {
    assertEquals(refused("(mode:lexical deploy)"), diagnostic(Placement, 1, 13))
    assertEquals(refused("deploy (type:fact mode:hybrid)"), diagnostic(Placement, 18, 29))
    assertEquals(refused("NOT mode:lexical"), diagnostic(Placement, 4, 16))
    assertEquals(refused("deploy -mode:lexical"), diagnostic(Placement, 8, 20))
    assertEquals(refused("type:fact OR mode:lexical deploy"), diagnostic(Placement, 13, 25))
    assertEquals(refused("type:fact OR deploy mode:lexical"), diagnostic(Placement, 20, 32))
    assertEquals(refused("mode:lexical deploy OR type:fact"), diagnostic(Placement, 0, 12))
    assertEquals(refused("deploy mode:Semantic OR type:fact"), diagnostic(Placement, 7, 20))
  }
  test("L2: D3, a second valid and well-placed directive, with its token's span") {
    assertEquals(refused("mode:lexical deploy mode:semantic"), diagnostic(Twice, 20, 33))
    assertEquals(refused("mode:lexical mode:lexical"), diagnostic(Twice, 13, 25))
  }
  test("L2: D7, a top-level directive that touches another token, with its token's span") {
    assertEquals(refused("mode:semantic(deploy)"), diagnostic(Separation, 0, 13))
    assertEquals(refused("(a)mode:lexical"), diagnostic(Separation, 3, 15))
    assertEquals(refused("\"x\"mode:lexical"), diagnostic(Separation, 3, 15))
    assertEquals(refused("deploy mode:lexical\"x\""), diagnostic(Separation, 7, 19))
    assertEquals(refused("mode:hybrid=1"), diagnostic(Separation, 0, 11))
  }
  test("L2: a mode token is no attribute's value: an attribute that ends with its colon before one has no value") {
    assertEquals(refused("tag: mode:lexical"), diagnostic("missing value for 'tag:'", 0, 4))
    assertEquals(refused("deploy project: MODE:fast"), diagnostic("missing value for 'project:'", 7, 15))
    assertEquals(refused("id: mode:lexical"), diagnostic("missing value for 'id:'", 0, 3))
    assertEquals(refused("created-at: mode:hybrid"), diagnostic("missing value for 'created-at:'", 0, 11))
    Vector("tag:\"mode:lexical\"" -> 4, "tag:mode:lexical" -> 16, "tag: \"mode:lexical\"" -> 4).foreach { (query, end) =>
      assertEquals(unified(query), ParsedQuery(Some(AstNode.Pred(Predicate.Tag("mode:lexical", Span(0, end)))), None), query)
    }
    assertEquals(unified("project: mode"), ParsedQuery(Some(AstNode.Pred(Predicate.Project("mode", Span(0, 8)))), None))
  }
  test("L2: at one token the checks run D1, D2, D7, D3, and the first diagnostic of the parser ends the parse") {
    assertEquals(refused("(mode:fast)"), diagnostic(Value, 6, 10))
    assertEquals(refused("NOT mode:"), diagnostic(Value, 4, 9))
    assertEquals(refused("type:fact OR mode:fast"), diagnostic(Value, 18, 22))
    assertEquals(refused("mode:lexical mode:fast"), diagnostic(Value, 18, 22))
    assertEquals(refused("mode:fast(deploy)"), diagnostic(Value, 5, 9))
    assertEquals(refused("mode:lexical (mode:semantic)"), diagnostic(Placement, 14, 27))
    assertEquals(refused("NOT mode:lexical(x)"), diagnostic(Placement, 4, 16))
    assertEquals(refused("deploy OR (a)mode:lexical"), diagnostic(Placement, 13, 25))
    assertEquals(refused("mode:lexical mode:semantic(x)"), diagnostic(Separation, 13, 26))
    assertEquals(refused("mode:fast ("), diagnostic(Value, 5, 9))
    assertEquals(refused("mode:lexical deploy OR ("), diagnostic(Placement, 0, 12))
    assertEquals(refused("mode:lexical deploy OR mode:fast"), diagnostic(Placement, 0, 12))
    assertEquals(refused("foo:bar mode:fast"), diagnostic("unknown attribute 'foo'", 0, 7))
  }
  test("L2: the lexer's diagnostics come before the parser's, all of them") {
    assertEquals(refused("mode:fast \"open"), diagnostic("unterminated quoted string", 10, 15))
    assertEquals(refused("! mode:fast ! \"open"), Vector(QueryDiagnostic("unexpected '!'", Span(0, 1)), QueryDiagnostic("unexpected '!'", Span(12, 13)),
      QueryDiagnostic("unterminated quoted string", Span(14, 19))))
  }
  /** A copy of the table of R43 of the specification (`docs/drafts/20261204-2350-haystack-find-spec.md`), which the
    * dashboard's Node suite copies too (case J1): no file is in the sources of both checks. For a query the unified
    * language accepts, the text of the one top-level term that is its directive (none: it has no directive); for one
    * it refuses, the diagnostic. */
  private val directiveTerms: Vector[(String, Either[Vector[QueryDiagnostic], Option[String]])] = Vector(
    "mode:lexical deploy" -> Right(Some("mode:lexical")),
    "deploy MODE:Hybrid" -> Right(Some("MODE:Hybrid")),
    "(type:fact OR type:decision) deploy mode:semantic" -> Right(Some("mode:semantic")),
    "deploy mode:fast" -> Left(diagnostic(Value, 12, 16)),
    "mode: lexical deploy" -> Left(diagnostic(Value, 0, 5)),
    "mode:\"lexical\" deploy" -> Left(diagnostic(Value, 0, 5)),
    "(deploy mode:lexical)" -> Left(diagnostic(Placement, 8, 20)),
    "NOT mode:lexical deploy" -> Left(diagnostic(Placement, 4, 16)),
    "-mode:lexical deploy" -> Left(diagnostic(Placement, 1, 13)),
    "type:fact OR mode:lexical deploy" -> Left(diagnostic(Placement, 13, 25)),
    "mode:lexical a OR b" -> Left(diagnostic(Placement, 0, 12)),
    "mode:semantic(deploy)" -> Left(diagnostic(Separation, 0, 13)),
    "(a)mode:lexical" -> Left(diagnostic(Separation, 3, 15)),
    "\"x\"mode:lexical" -> Left(diagnostic(Separation, 3, 15)),
    "mode:lexical deploy mode:hybrid" -> Left(diagnostic(Twice, 20, 31)),
    "\"mode:lexical\" deploy" -> Right(None),
    "mode deploy" -> Right(None),
    "tag:\"mode:lexical\"" -> Right(None),
    "tag:mode:lexical" -> Right(None),
    "tag:x\u00a0mode:lexical" -> Right(None),
    "tag: mode:lexical" -> Left(diagnostic("missing value for 'tag:'", 0, 4)),
    "field[\"/x\"] = mode:lexical" -> Left(diagnostic("expected a JSON scalar literal", 14, 26)))
  test("L5: the table of R43: each query's answer and the directive's term") {
    directiveTerms.foreach { (query, expected) =>
      val answered = try Right(unified(query).directive.map(found => query.substring(found.span.start, found.span.end))) catch { case refusal: InvalidQuery => Left(refusal.diagnostics) }
      assertEquals(answered, expected, query)
    }
    assertEquals(unified("mode:lexical deploy").directive.map(_.mode), Some(RetrievalMode.Lexical))
    assertEquals(unified("deploy MODE:Hybrid").directive.map(_.mode), Some(RetrievalMode.Hybrid))
    assertEquals(unified("(type:fact OR type:decision) deploy mode:semantic").directive.map(_.mode), Some(RetrievalMode.Semantic))
    assertEquals(unified("tag:x\u00a0mode:lexical").expression, Some(AstNode.Pred(Predicate.Tag("x\u00a0mode:lexical", Span(0, 18)))))
    assertEquals(Parser.parseQuery("tag: mode:lexical"), Some(AstNode.Pred(Predicate.Tag("mode:lexical", Span(0, 4)))))
  }
  test("L2: a mode token after a comparison is refused as the comparison's value, and tabs and line breaks separate a directive") {
    assertEquals(refused("modified-at >= mode:lexical"), diagnostic("time value must be a quoted UTC RFC3339 instant", 15, 27))
    assertEquals(refused("field[\"/a\"] = -mode:lexical"), diagnostic("expected a JSON scalar literal", 14, 15))
    assertEquals(unified("exists[\"/a\"]\tmode:hybrid\ndeploy").directive, directive(RetrievalMode.Hybrid, 13, 24))
    assertEquals(unified("field[\"/a\"] = \"x\" mode:lexical").directive, directive(RetrievalMode.Lexical, 18, 30))
  }

  test("L3: a quoted \"mode:lexical\" and the word mode are text in both languages") {
    val phrase = AstNode.Phrase(Vector("mode", "lexical"), Span(0, 14))
    assertEquals(Parser.parseQuery("\"mode:lexical\""), Some(phrase))
    assertEquals(unified("\"mode:lexical\""), ParsedQuery(Some(phrase), None))
    val words = AstNode.And(Vector(AstNode.Text(Vector("mode"), Span(0, 4)), AstNode.Text(Vector("lexical"), Span(5, 12))))
    assertEquals(Parser.parseQuery("mode lexical"), Some(words))
    assertEquals(unified("mode lexical"), ParsedQuery(Some(words), None))
  }
  test("L3: search, analyze and complete answer a mode: token as before the unified language existed") {
    def json(text: String): J.Value = J.parse(text, J.StandardLimits).toOption.get
    val at = Instant.parse("2026-10-07T18:00:00Z")
    val items = Vector("p:mode-notes" -> "mode lexical", "p:other" -> "deploy").map { (key, title) =>
      val split = key.indexOf(':')
      StoredItem(ItemKey(key.take(split), key.substring(split + 1)), 1L, ItemDocument(title, "d", json("{}"), "fact", "actual", "low", "cleared", Vector.empty), "", ItemMetadata(at, "alice", at, "alice"))
    }
    val tokens = Vector("mode:lexical" -> Span(0, 12), "deploy mode:hybrid" -> Span(7, 18), "MODE:Semantic type:fact" -> Span(0, 13), "mode:fast" -> Span(0, 9), "mode:" -> Span(0, 5),
      "mode: lexical" -> Span(0, 5), "(mode:lexical deploy)" -> Span(1, 13), "NOT mode:lexical" -> Span(4, 16), "type:fact OR mode:lexical" -> Span(13, 25),
      "mode:lexical deploy mode:semantic" -> Span(0, 12))
    tokens.foreach { (query, span) =>
      val expected = Vector(QueryDiagnostic(UnknownMode, span))
      assertEquals(intercept[InvalidQuery](Parser.parseQuery(query)).diagnostics, expected, query)
      assertEquals(Search.analyze(query), expected, query)
      assertEquals(intercept[InvalidQuery](Search.search(items, SearchInput(query))).diagnostics, expected, query)
    }
    assertEquals(Parser.parseQuery("tag: mode:lexical"), Some(AstNode.Pred(Predicate.Tag("mode:lexical", Span(0, 4)))))
    assertEquals(Search.analyze("tag: mode:lexical"), Vector.empty)
    assertEquals(Search.analyze("\"mode:lexical\" mode"), Vector.empty)
    assertEquals(Search.search(items, SearchInput("\"mode:lexical\" mode")).items.map(_.item), Vector("mode-notes"))
    assertEquals(Search.complete(items, "mode:"), Vector.empty)
    assertEquals(Search.complete(items, "mode:l"), Vector.empty)
    assertEquals(Search.complete(items, "MODE:"), Vector.empty)
    assertEquals(Search.complete(items, "mo"), Vector("modified-by:", "modified-at", "id:\"p:mode-notes\""))
    assertEquals(Search.complete(items, "m"), Vector("modified-by:", "modified-at"))
    assert(!Search.Builtins.exists(_.toLowerCase(java.util.Locale.ROOT).startsWith("mode")))
  }
}
