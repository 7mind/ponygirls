package ponygirls.retrieval.lexical

class CompilerTest extends munit.FunSuite {
  import LexicalRule.*
  private def word(t: String)=Atom.Word(Term(t))
  private def phrase(at: (Int,String)*)=Atom.Phrase(at.map((i,t) => i -> Term(t)).toVector)
  private def item(a: Atom*)=Item(a.toVector)
  private def eval(q: String, fields: String*)=evaluate(compileWeb(q),analyze(fields.toVector))
  test("web is a flat disjunction of required and forbidden items, normalized phrase gaps, no compound inference") {
    val p=compileWeb(" or the runs --\"the red the fox\" oR OR ArchiveIndex/foo\"blue\" OR").predicate
    assertEquals(p,Predicate.AnyOf(Vector(
      Clause(Vector(item(word("run"))),Vector(item(phrase(0->"red",2->"fox")))),
      Clause(Vector(item(phrase(0->"archiveindex",1->"foo")),item(word("blue"))),Vector.empty))))
    for(s <- List(' ','\t','\n','\u000b','\f','\r')) assertEquals(eval(s"red${s}fox","fox red"),Some(2L))
    for(s <- List('\u00a0','\u3000','\u2028','\ud800','\u0000','/')) {
      assertEquals(eval(s"red${s}fox","fox red"),None); assertEquals(eval(s"red${s}fox","red fox"),Some(2L))
    }
    assertEquals(eval("\"the red the fox the","red quick fox"),Some(2L))
    assertEquals(eval("--red","the"),Some(0L)); assertEquals(eval("--\"the red fox\"","red fox"),None)
    assertEquals(eval("\"or\"" ,"or"),None); assertEquals(eval("red or red","red red"),Some(2L))
  }
  test("Archive preserves typed order, keeps alternatives inside items and never infers a stopped part") {
    val term=compileTerm(Vector("the","HTTPServer","fromJson","sha256Sum"))
    assertEquals(term.askedItems,Vector(AskedItem(1,"HTTPServer"),AskedItem(2,"fromJson"),AskedItem(3,"sha256Sum")))
    assertEquals(term.plan.predicate,Predicate.AnyOf(Vector(Clause(Vector(
      item(word("httpserver"),phrase(0->"http",1->"server")),item(word("fromjson")),
      item(word("sha256sum"),phrase(0->"sha256",1->"sum"))),Vector.empty))))
    val index=analyze(Vector("PostgresArchiveIndex")); val typed=compileTerm(Vector("ArchiveIndex"))
    assertEquals(evaluate(typed,index),Some(2L)); assertEquals(eval("\"ArchiveIndex\"","PostgresArchiveIndex"),None)
    assertEquals(evaluate(compileTerm(Vector("fromJson")),analyze(Vector("from_json"))),None)
    assertEquals(evaluate(compileTerm(Vector("red or fox")),analyze(Vector("fox"))),None)
    assert(!matches(compileTerm(Vector("and","!")),analyze(Vector.empty)))
  }
  test("satisfied plain spelling wins over parts; terms selected by several items count only once") {
    val term=compileTerm(Vector("HTTPServer","server","running","runs"))
    assertEquals(evaluate(term,analyze(Vector("HTTPServer http server run"))),Some(4L))
    assertEquals(evaluate(term,analyze(Vector("http server run"))),Some(3L))
  }
  test("items can cross fields; a phrase cannot cross fields, streams, chunks or metadata values") {
    assertEquals(eval("red fox","red","fox"),Some(2L)); assertEquals(eval("\"red fox\"","red","fox"),None)
    assertEquals(eval("\"red fox\"","body","summary",Vector("red","fox").mkString(" ")),Some(2L))
    assertEquals(eval("\"httpserver server\"","HTTPServer"),None)
    val term=compileTerm(Vector("red","fox")); val split=Vector("red","fox").map(s => analyze(Vector(s)))
    assert(!split.exists(matches(term,_))); assertEquals(evaluate(term,analyze(Vector("red","fox",""))),Some(2L))
    val old=analyze(Vector("runs","summary","red fox")); val replacement=analyze(Vector("blue","other","red"))
    assertEquals(evaluate(compileWeb("run"),old),Some(1L)); assertEquals(evaluate(compileWeb("run"),replacement),None)
    assertEquals(evaluate(compileWeb("\"red fox\""),old),Some(2L))
  }
  test("unstemmed adjacent evidence, original UTF-8 spans and a typed-order witness in the pinned body") {
    val term=compileTerm(Vector("a","zebra","and","a","quince"))
    assertEquals(term.askedItems,Vector(AskedItem(1,"zebra"),AskedItem(4,"quince")))
    assertEquals(witness(term,"a quince 🐎 zebra",100),Some(ByteSpan(114,119)))
    assertEquals(place("é İx","i"),Some(ByteSpan(3,5)))
    assertEquals(place("archive index ArchiveIndex","ArchiveIndex"),Some(ByteSpan(14,26)))
    assertEquals(place("PostgresArchiveIndex","ArchiveIndex"),Some(ByteSpan(8,20)))
    assertEquals(place("one", "!!!"),None)
    assertEquals(witness(compileTerm(Vector("runs")),"running",0),None)
    assertEquals(witness(term,"summary words only",0),None)
  }
  test("complete positions and long literal terms: no page, position or exponent parser limits") {
    val doc="red the "*16384+"red the fox"
    assertEquals(eval("\"red the fox\"",doc),Some(16386L))
    val across="abc "*255+"red fox"
    assertEquals(eval("\"red fox\"",across),Some(2L))
    assertEquals(eval("\"1 2e30\"","1.2e30"),Some(2L))
    assertEquals(eval("\"1 2\"","1/2"),Some(2L))
  }
}
