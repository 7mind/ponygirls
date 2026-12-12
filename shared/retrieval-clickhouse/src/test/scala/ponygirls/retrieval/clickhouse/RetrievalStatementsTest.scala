package ponygirls.retrieval.clickhouse

import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.retrieval.{EpochSeconds, IdPrefixes, Principals, RetrievalScope}

final class RetrievalStatementsTest extends munit.FunSuite {
  private val statements = new RetrievalStatements(Names.base64("statements"), Some("profile"), Some(Names.vectors(3)), 1000, None)
  private val scope = Scope.checked(RetrievalScope(Principals.one("reader"), Vector.empty, includeArchived = false, EpochSeconds(BigDecimal(0)), None))
  private val listing = LexicalRule.compileWeb("")

  test("numbers in manifest keys use ASCII digits whatever the process's format locale") {
    import java.util.Locale
    val original = Locale.getDefault(Locale.Category.FORMAT)
    try {
      Locale.setDefault(Locale.Category.FORMAT, Locale.forLanguageTag("ar-EG-u-nu-arab"))
      assertEquals(String.format("%d", Integer.valueOf(7)), "\u0667")
      assertEquals(ManifestWire.digit(7), "0000000007")
      assertEquals(ManifestWire.number(7L), "0000000000000000007")
    } finally Locale.setDefault(Locale.Category.FORMAT, original)
  }

  test("web disjunction narrows by each clause's necessary keys; a negative-only branch needs no keys") {
    val plan = LexicalRule.compileWeb("red fox or blue -bird")
    val query = statements.lexical(scope, plan, 0, 10)._1
    assert(query.text.contains("hasAll(term_keys, {keys_0:Array(String)}) OR hasAll(term_keys, {keys_1:Array(String)})"))
    assert(!statements.lexical(scope, LexicalRule.compileWeb("red or -fox"), 0, 10)._1.text.contains("hasAll(term_keys"))
  }

  test("the key of every source under an id prefix begins with the beginning a statement reads under for it, whatever the bytes of the prefix, and where they are a multiple of three no other key does; beginnings that another one holds are left out, and prefixes that do not fit a statement give none, which is the namespace") {
    val ids = List("room1:17", "r", "комната/42", "a\u0000b\u0000c", "😀 room", "-_-/~~~")
    for (id <- ids; cut <- 1 to id.length if !Character.isHighSurrogate(id.charAt(cut - 1))) {
      val prefix = id.take(cut)
      assert(statements.key(Names.base64(id)).startsWith(statements.under(prefix)), s"$id under $prefix")
      if (prefix.getBytes("UTF-8").length % 3 == 0) assertEquals(statements.under(prefix), statements.key(Names.base64(prefix)), prefix)
    }
    assert(!statements.key(Names.base64("room2:1")).startsWith(statements.under("room1:")))
    def beginnings(kinds: Int, prefixes: String*): Vector[String] = statements.beginnings(Some(IdPrefixes.of(prefixes.toSet)), kinds)
    assertEquals(statements.beginnings(None, 1), Vector.empty)
    assertEquals(beginnings(1, "room2:", "room1:1", "room1:"), Vector("room1:", "room2:").map(statements.under))
    assertEquals(beginnings(1, "room2:", "room1:1", "room1:", "roo"), Vector(statements.under("roo")))
    // Two prefixes of one beginning: "room1" and "room2" differ in the last four bits of their last byte.
    assertEquals(beginnings(1, "room1", "room2"), Vector(statements.under("room1")))
    val rooms = (1 to IdPrefixes.Max).map(room => f"room$room%04d:")
    assertEquals((RetrievalStatements.MaxPrefixTerms, IdPrefixes.Max), (512, 512))
    assertEquals(List(1 -> 512, 2 -> 512, 2 -> 257, 2 -> 256, 1 -> 1).map((kinds, count) => beginnings(kinds, rooms.take(count)*).size), List(512, 0, 0, 256, 1))
    // The tables of a statement: one under the namespace's beginning; one under up to 128 beginnings; more of 128 each, read as their union.
    def tables(under: Vector[String]): (List[(String, String, Int)], List[(String, String, Int)]) = {
      val (lexical, ranked) = (statements.lexical(scope, listing, 0, 10, under)._1, statements.ranked(scope, List(1.0f, 0.0f, 0.0f), None, 0, 10, under)._1)
      (lexical.tables.map(table => (table.name, table.kind, 1 + table.also.size)), ranked.tables.map(table => (table.name, table.kind, 1 + table.also.size)))
    }
    assertEquals(tables(Vector.empty), (List(("sources", Names.Source, 1)), List(("sources", Names.Source, 1), ("publications", Names.Publication, 1))))
    assertEquals(statements.lexical(scope, listing, 0, 10)._1.tables.map(_.prefix), List(statements.prefix))
    assertEquals(tables(beginnings(2, rooms.take(128)*)), (List(("sources", Names.Source, 128)), List(("sources", Names.Source, 128), ("publications", Names.Publication, 128))))
    assertEquals(tables(beginnings(2, rooms.take(129)*)), (List(("sources_0", Names.Source, 128), ("sources_1", Names.Source, 1)),
      List(("sources_0", Names.Source, 128), ("sources_1", Names.Source, 1), ("publications_0", Names.Publication, 128), ("publications_1", Names.Publication, 1))))
    val several = statements.ranked(scope, List(1.0f, 0.0f, 0.0f), None, 0, 10, beginnings(2, rooms.take(129)*))._1.text
    List("FROM (SELECT * FROM sources_0 UNION ALL SELECT * FROM sources_1) WHERE", "FROM (SELECT * FROM publications_0 UNION ALL SELECT * FROM publications_1) WHERE").foreach(read => assert(several.contains(read), read))
  }
}
