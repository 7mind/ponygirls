package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import ponygirls.clickhouse.{ClickHouseEngine, Engines, OwnedServer, StagedColumn, StagedTable, TestDatabase}
import scala.concurrent.duration.*
import scala.util.Using

final class ClickHouseCollectionTablesSuite extends munit.FunSuite {
  override val munitTimeout = 60.seconds

  test("collection discovers every vector table, independent of the current profile or manifest ledger") {
    Using.resource(new TestDatabase(OwnedServer.required)) { db =>
      val index = new ClickHouseRetrieval("collection", None, ClickHouseRetrieval.CandidatesPerLeg, None)
      val historical = List(Names.vectors(3), Names.vectors(8))
      val unrelated = StagedTable("retrieval_vectors_tmp", List(StagedColumn.Text("body")))
      ClickHouseEngine.resource(Engines.config(db, Engines.Units)).use { engine =>
        for {
          _ <- engine.createTables(index.tables ++ historical :+ unrelated)
          _ <- index.migrate(engine)
          tables <- engine.read(CollectionTables.in(_, index.namespace))
        } yield assertEquals(tables, index.tables ++ historical)
      }.unsafeRunSync()
    }
  }
}
