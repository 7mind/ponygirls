package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.{Parameter, SnapshotQuery}
import ponygirls.retrieval.{EpochSeconds, RetrievalUnit}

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
}
