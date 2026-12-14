package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import scala.concurrent.duration.Duration

final class ClickHouseRestoredRoutesTest extends munit.FunSuite with ClauseSearchFixtures {
  override val munitTimeout: Duration = ClickHouseAdapter.LegBound
  import ClickHousePiecesFillFixtures.Owner
  import ClickHouseRestoredRoutesFixture.*

  test("an installed earlier-space publication serves through MCP, Table and Cards after consent") {
    timed("both doors after consent") { restore { t =>
      val d = t.active
      val lex = SearchQuery(marker, SearchMode.Lexical, filter, 10, 0)
      val archive = card(s"mode:lexical $marker")
      assertEquals(d.index(_.manifestHead(t.id.toString)), Some(t.receipt.head))
      assertEquals(d.search.search(Owner, lex, None).total, 0)
      t.indexing(true)
      val mcp = coded(d.search.search(Owner, lex, None).hits.map(_.session.view))
      val table = coded(listed(d.archive, archive, Owner).rows.map(_.matchedView))
      val cards = coded(searched(d.archive, archive, Owner).page.rows.map(_.matchedView))
      assertEquals((mcp, table, cards), (Right(List(t.view)), Right(List(Some(t.view))), Right(List(Some(t.view)))))
    }}
  }
}
