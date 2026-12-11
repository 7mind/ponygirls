package haystack.storage

import haystack.storage.clickhouse.{ClickHouseStorage, HaystackKinds}
import ponygirls.auth.clickhouse.{AccountKinds, ClickHouseAccounts}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, OwnedServer, Row, TestDatabase, UnitLimits}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger, ClickHouseRetrieval}
import TestSupport.*

final class ClickHouseImportOccupancyTest extends ContractSuite {
  test("a single row of Haystack, accounts, the index or the ledger makes a ClickHouse target refuse import") {
    val source = ImportSource("postgresql/7000000000000000001/16384/1764672000000000", "content-of-the-case")
    // These artificial stores have one logical row each and no import marker.
    val seeds = Vector(
      Row(HaystackKinds.Store, HaystackKinds.LayoutKey, HaystackKinds.LayoutVersion.toString, Columns.empty),
      Row(AccountKinds.Layout, "version", ClickHouseAccounts.LayoutVersion.toString, Columns.empty),
      Row("retrieval.layout", HaystackStorage.IndexNamespace, ClickHouseRetrieval.Layout.toString, Columns.empty),
      Row(ClickHouseManifestLedger.Kind, "adopted", "{}", Columns.empty))
    seeds.foreach { seed =>
      val database = new TestDatabase(OwnedServer.required)
      try run(ClickHouseEngine.resource(Engines.config(database, UnitLimits.production)).use { engine =>
        val storage = ClickHouseStorage(engine, TransferSupport.policy, TransferSupport.profile, TransferSupport.indexing)
        for {
          empty <- storage.importState
          _ <- engine.write(_.put(seed))
          occupied <- storage.importState
          refused <- storage.beginImport(Activity, source, "start").attempt
          after <- storage.importState
        } yield {
          assertEquals(empty, ImportState.Empty, seed.kind)
          assertEquals(occupied, ImportState.Occupied, seed.kind)
          assertEquals(refused, Left(TransferRefused(TransferRefusal.TargetOccupied)), seed.kind)
          assertEquals(after, ImportState.Occupied, seed.kind)
        }
      })
      finally database.close()
    }
  }
}
