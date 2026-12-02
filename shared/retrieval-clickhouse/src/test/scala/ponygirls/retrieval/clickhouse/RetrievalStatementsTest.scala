package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.{Parameter, SnapshotQuery}
import ponygirls.retrieval.{EpochSeconds, IdPrefixes, RetrievalUnit}

/** The statements as text, without a server: what they give the server's text function. The pinned server takes any
  * number of words in one call of `hasAllTokens` (`ClickHouseSearchSuite` asks 409 words of it and holds the answers
  * against the in-memory index), so only the statements themselves show that a server which enforces the documented
  * bound of 64 would be asked nothing it refuses. */
final class RetrievalStatementsTest extends munit.FunSuite {
  private val statements = new RetrievalStatements(Names.base64("statements"), Some("profile"), Some(Names.vectors(3)), 1000, None)
  private val scope = Scope(Vector(SourceRow.principal("reader")), Vector.empty, includeArchived = false, Moment.code(EpochSeconds(BigDecimal(0))))
  /** The words of an array parameter. */
  private def words(query: SnapshotQuery, name: String): Vector[String] = query.parameters.collectFirst { case (`name`, Parameter.Text(value)) => value } match {
    case Some(value) => value.stripPrefix("[").stripSuffix("]").split(',').toVector.filter(_.nonEmpty).map(_.stripPrefix("'").stripSuffix("'"))
    case None => fail(s"no parameter $name")
  }
  private val Call = "hasAllTokens\\(words, \\{(\\w+):Array\\(String\\)\\}\\)".r

  test("a text of any number of words is asked of the text index in calls of at most 64 words each, every word in one of them, by words and in a hybrid query") {
    // The most distinct words a text of the port's length holds are fewer than this; 64 and its neighbours are the edges.
    List(1, 63, 64, 65, 128, 129, 409, RetrievalUnit.MaxQueryLength / 2).foreach { count =>
      val needles = Vector.tabulate(count)(i => f"w$i%04d")
      List(statements.lexical(scope, Some(needles), 0, 10)._1, statements.ranked(scope, List(1.0f, 0.0f, 0.0f), hybrid = true, needles, 0, 10)._1).foreach { query =>
        val calls = Call.findAllMatchIn(query.text).map(_.group(1)).toVector
        assertEquals(calls, Vector.tabulate((count + 63) / 64)(group => s"words_$group"), count)
        val asked = calls.map(words(query, _))
        assert(asked.forall(group => group.nonEmpty && group.size <= RetrievalStatements.WordsPerCall), asked.map(_.size))
        assertEquals(asked.flatten, needles, count)
        // The score and the scan take the whole text: no bound is documented for them.
        assertEquals(words(query, "words"), needles, count)
      }
    }
    assertEquals(RetrievalStatements.WordsPerCall, 64)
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
      val (lexical, ranked) = (statements.lexical(scope, None, 0, 10, under)._1, statements.ranked(scope, List(1.0f, 0.0f, 0.0f), hybrid = false, Vector.empty, 0, 10, under)._1)
      (lexical.tables.map(table => (table.name, table.kind, 1 + table.also.size)), ranked.tables.map(table => (table.name, table.kind, 1 + table.also.size)))
    }
    assertEquals(tables(Vector.empty), (List(("sources", Names.Source, 1)), List(("sources", Names.Source, 1), ("publications", Names.Publication, 1))))
    assertEquals(statements.lexical(scope, None, 0, 10)._1.tables.map(_.prefix), List(statements.prefix))
    assertEquals(tables(beginnings(2, rooms.take(128)*)), (List(("sources", Names.Source, 128)), List(("sources", Names.Source, 128), ("publications", Names.Publication, 128))))
    assertEquals(tables(beginnings(2, rooms.take(129)*)), (List(("sources_0", Names.Source, 128), ("sources_1", Names.Source, 1)),
      List(("sources_0", Names.Source, 128), ("sources_1", Names.Source, 1), ("publications_0", Names.Publication, 128), ("publications_1", Names.Publication, 1))))
    val several = statements.ranked(scope, List(1.0f, 0.0f, 0.0f), hybrid = false, Vector.empty, 0, 10, beginnings(2, rooms.take(129)*))._1.text
    List("FROM (SELECT * FROM sources_0 UNION ALL SELECT * FROM sources_1) WHERE", "FROM (SELECT * FROM publications_0 UNION ALL SELECT * FROM publications_1) WHERE").foreach(read => assert(several.contains(read), read))
  }
}
