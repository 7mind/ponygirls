package haystack.query

import munit.FunSuite
import ponygirls.retrieval.{AttributeFilter, AttributeKey, AttributeValue, RetrievalUnit}

/** Blackbox-Atomic: the plan of a query of the unified language (`FindPlan`): its tree, its search texts with their
  * embedding texts, contexts and index filters, the archive flag, and the bounds of a semantic or hybrid query. */
class FindPlanTest extends FunSuite {
  private def plan(query: String): FindPlan = FindPlan.of(query, Parser.parseUnified(query))
  private def text(word: String, start: Int): AstNode = AstNode.Text(Vector(word), Span(start, start + word.length))
  private def meta(field: String, value: String, start: Int): Predicate = Predicate.Meta(field, value, Span(start, start + field.length + 1 + value.length))
  private val unarchived: AstNode = AstNode.Not(AstNode.Pred(Predicate.Meta("status", "archived", Span(0, 0))))
  private val Unarchived: FindNode = FindNode.Not(AstNode.Pred(Predicate.Meta("status", "archived", Span(0, 0))))
  private def equal(key: String, value: String): AttributeFilter = AttributeFilter.Equal(AttributeKey.parse(key), AttributeValue(value))
  private def refused(plan: FindPlan): Vector[QueryDiagnostic] = intercept[InvalidQuery](FindPlan.requireSemanticBounds(plan)).diagnostics
  private val TooMany = "a semantic or hybrid query has at most 8 search texts; use mode:lexical for more"
  private val TooLong = "a search text of a semantic or hybrid query has at most 2048 characters; use mode:lexical for a longer one"

  test("P1: the positive text atoms of one And are one search text at the place of the first, whatever stands between them") {
    val found = plan("deploy type:fact failed")
    assertEquals(found.tree, FindNode.And(Vector(FindNode.And(Vector(FindNode.Matches(0), FindNode.Pred(meta("type", "fact", 7)))), Unarchived)))
    assertEquals(found.texts, Vector(SearchText(0, Vector(text("deploy", 0), text("failed", 17)), "deploy failed",
      Vector(AstNode.Pred(meta("type", "fact", 7)), unarchived), Span(0, 23))))
    val sentence = plan("rollback of a failed deploy")
    assertEquals(sentence.tree, FindNode.And(Vector(FindNode.And(Vector(FindNode.Matches(0))), Unarchived)))
    assertEquals(sentence.texts.map(found => (found.atoms.length, found.embeddingText, found.span)), Vector((5, "rollback of a failed deploy", Span(0, 27))))
    assertEquals(plan("(deploy) failed").texts.map(_.embeddingText), Vector("deploy failed"))
  }
  test("P1: a text atom under an Or is a search text of one atom, and a nested And has a search text of its own") {
    val found = plan("(rollback deploy) OR \"flake lock\"")
    assertEquals(found.tree, FindNode.And(Vector(FindNode.Or(Vector(FindNode.And(Vector(FindNode.Matches(0))), FindNode.Matches(1))), Unarchived)))
    assertEquals(found.texts, Vector(
      SearchText(0, Vector(text("rollback", 1), text("deploy", 10)), "rollback deploy", Vector(unarchived), Span(1, 16)),
      SearchText(1, Vector(AstNode.Phrase(Vector("flake", "lock"), Span(21, 33))), "flake lock", Vector(unarchived), Span(21, 33))))
    val selector = plan("deploy (failed OR tag:ops) archived:all")
    val all = Predicate.Archived("all", Span(27, 39))
    assertEquals(selector.tree, FindNode.And(Vector(FindNode.Matches(0), FindNode.Or(Vector(FindNode.Matches(1), FindNode.Pred(Predicate.Tag("ops", Span(18, 25))))), FindNode.Pred(all))))
    assertEquals(selector.texts, Vector(SearchText(0, Vector(text("deploy", 0)), "deploy", Vector(AstNode.Pred(all)), Span(0, 6)),
      SearchText(1, Vector(text("failed", 8)), "failed", Vector(AstNode.Pred(all)), Span(8, 14))))
    val nested = plan("alpha (beta gamma)")
    assertEquals(nested.tree, FindNode.And(Vector(FindNode.And(Vector(FindNode.Matches(0), FindNode.And(Vector(FindNode.Matches(1))))), Unarchived)))
    assertEquals(nested.texts.map(_.embeddingText), Vector("alpha", "beta gamma"))
  }
  test("P1: search texts are numbered in the source order of their first atoms") {
    val found = plan("(failed OR tag:ops) deploy")
    assertEquals(found.tree, FindNode.And(Vector(FindNode.And(Vector(FindNode.Or(Vector(FindNode.Matches(0), FindNode.Pred(Predicate.Tag("ops", Span(11, 18))))), FindNode.Matches(1))), Unarchived)))
    assertEquals(found.texts.map(text => text.number -> text.embeddingText), Vector(0 -> "failed", 1 -> "deploy"))
    assertEquals(plan("(a OR b) c (d OR e) f").texts.map(text => text.number -> text.embeddingText), Vector(0 -> "a", 1 -> "b", 2 -> "c f", 3 -> "d", 4 -> "e"))
  }
  test("P1: a negated atom is no search text, also under two NOTs, and a query without positive text has none") {
    val found = plan("deploy -draft")
    val draft = AstNode.Not(text("draft", 8))
    assertEquals(found.tree, FindNode.And(Vector(FindNode.And(Vector(FindNode.Matches(0), FindNode.Not(text("draft", 8)))), Unarchived)))
    assertEquals(found.texts, Vector(SearchText(0, Vector(text("deploy", 0)), "deploy", Vector(draft, unarchived), Span(0, 6))))
    assertEquals(plan("NOT (deploy failed)").texts, Vector.empty)
    assertEquals(plan("NOT NOT deploy type:fact").texts, Vector.empty)
    assertEquals(plan("type:decision").tree, FindNode.And(Vector(FindNode.Pred(meta("type", "decision", 0)), Unarchived)))
    assertEquals(plan(""), FindPlan(Unarchived, Vector.empty, false))
    assertEquals(plan("mode:semantic"), FindPlan(Unarchived, Vector.empty, false))
  }

  test("P2: an embedding text is the atoms joined by one space, a word as typed and a phrase decoded without its quotes") {
    assertEquals(plan("Deploy   FAILED").texts.map(_.embeddingText), Vector("Deploy FAILED"))
    assertEquals(plan("deploy \"roll  back\" type:fact failed").texts.map(_.embeddingText), Vector("deploy roll  back failed"))
    assertEquals(plan("\"flake \\\"lock\\\" \\u00e9\" nix").texts.map(_.embeddingText), Vector("flake \"lock\" é nix"))
    assertEquals(plan("mode:lexical Größe").texts.map(_.embeddingText), Vector("Größe"))
  }
  test("P2: the context is every subtree without positive text that is conjoined with the search text, of its And and of each And above") {
    val found = plan("type:fact (deploy OR (failed status:actual))")
    val (fact, actual) = (AstNode.Pred(meta("type", "fact", 0)), AstNode.Pred(meta("status", "actual", 29)))
    assertEquals(found.texts.map(text => text.embeddingText -> text.context), Vector("deploy" -> Vector(fact, unarchived), "failed" -> Vector(actual, fact, unarchived)))
    val groups = plan("deploy (tag:a OR tag:b) NOT (x y)")
    assertEquals(groups.texts.map(_.context), Vector(Vector(
      AstNode.Or(Vector(AstNode.Pred(Predicate.Tag("a", Span(8, 13))), AstNode.Pred(Predicate.Tag("b", Span(17, 22))))),
      AstNode.Not(AstNode.And(Vector(text("x", 29), text("y", 31)))), unarchived)))
  }
  test("P2: the children of an Or are never context, and a search text can have none") {
    assertEquals(plan("deploy OR type:fact").texts.map(_.context), Vector(Vector(unarchived)))
    val bare = plan("deploy OR archived:all")
    assertEquals(bare.texts.map(text => (text.context, FindPlan.filters(text))), Vector((Vector.empty, Vector.empty)))
    assertEquals(bare.includeArchived, true)
  }
  test("P2: the filters are the context members that are themselves a predicate of a projected attribute, each once, in source order, at most 64") {
    val five = plan("deploy tag:x human-attention:required importance:high created-by:alice status:actual type:fact project:p NOT type:todo type:fact")
    assertEquals(FindPlan.filters(five.texts.head), Vector(equal("human-attention", "required"), equal("importance", "high"), equal("status", "actual"), equal("type", "fact"), equal("project", "p")))
    val nested = plan("type:fact (deploy OR (failed status:actual))")
    assertEquals(nested.texts.map(FindPlan.filters), Vector(Vector(equal("type", "fact")), Vector(equal("type", "fact"), equal("status", "actual"))))
    assertEquals(plan("deploy (type:fact status:actual) (type:a OR type:b)").texts.map(FindPlan.filters), Vector(Vector.empty))
    val many = plan("deploy " + (0 to RetrievalUnit.MaxFilters).map(n => s"type:t$n").mkString(" "))
    assertEquals(many.texts.head.context.length, RetrievalUnit.MaxFilters + 2)
    assertEquals(FindPlan.filters(many.texts.head), (0 until RetrievalUnit.MaxFilters).toVector.map(n => equal("type", s"t$n")))
  }
  test("P2: the archive flag is whether the query has an archive selector") {
    assertEquals(Vector("deploy", "deploy status:actual", "mode:lexical deploy").map(plan(_).includeArchived), Vector(false, false, false))
    assertEquals(Vector("deploy archived:all", "deploy archived:false", "deploy status:archived", "deploy NOT status:archived", "deploy OR archived:true").map(plan(_).includeArchived),
      Vector(true, true, true, true, true))
    assertEquals(plan("deploy archived:false").tree, FindNode.And(Vector(FindNode.Matches(0), FindNode.Pred(Predicate.Archived("exclude", Span(7, 21))))))
  }

  test("P3: nine search texts are refused at the first atom of the ninth, eight are not") {
    val nine = plan("a OR b OR c OR d OR e OR f OR g OR h OR (i j)")
    assertEquals(nine.texts.length, 9)
    assertEquals(refused(nine), Vector(QueryDiagnostic(TooMany, Span(41, 42))))
    FindPlan.requireSemanticBounds(plan("a OR b OR c OR d OR e OR f OR g OR h"))
  }
  test("P3: a search text of 2049 units is refused from its first atom to its last, one of 2048 is not") {
    val long = "x" * 1024 + " type:fact " + "y" * 1024
    assertEquals(plan(long).texts.map(_.embeddingText.length), Vector(2049))
    assertEquals(refused(plan(long)), Vector(QueryDiagnostic(TooLong, Span(0, long.length))))
    assertEquals(refused(plan("type:fact " + "x" * 2049)), Vector(QueryDiagnostic(TooLong, Span(10, 2059))))
    FindPlan.requireSemanticBounds(plan("x" * 1024 + " type:fact " + "y" * 1023))
  }
  test("P3: a query that breaks both bounds gives exactly the first, and of two texts that are too long the first is named") {
    val both = plan("x" * 2049 + " OR b OR c OR d OR e OR f OR g OR h OR i")
    assertEquals(refused(both), Vector(QueryDiagnostic(TooMany, Span(2049 + 39, 2049 + 40))))
    // No query of 4096 characters holds two such texts: the function is asked directly.
    def long(number: Int, start: Int): SearchText = SearchText(number, Vector(AstNode.Text(Vector("x"), Span(start, start + 2049))), "x" * 2049, Vector.empty, Span(start, start + 2049))
    val short = SearchText(0, Vector(text("a", 0)), "a", Vector.empty, Span(0, 1))
    val two = FindPlan(FindNode.Or(Vector(FindNode.Matches(0), FindNode.Matches(1), FindNode.Matches(2))), Vector(short, long(1, 5), long(2, 3000)), false)
    assertEquals(refused(two), Vector(QueryDiagnostic(TooLong, Span(5, 2054))))
  }
  test("P3: the plan itself is built whatever the number and the length of its search texts: lexical mode has no such bound") {
    assertEquals(plan("mode:lexical (a OR b OR c OR d OR e OR f OR g OR h OR i)").texts.length, 9)
    assertEquals(plan("mode:lexical " + "x" * 3000).texts.map(_.embeddingText.length), Vector(3000))
  }
}
