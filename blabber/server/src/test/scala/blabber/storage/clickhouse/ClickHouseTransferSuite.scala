package blabber.storage.clickhouse

import blabber.storage.TransferContract
import blabber.support.{ClickHouseAdapter, NoAccounts}
import cats.effect.{IO, Resource}
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{Columns, Row}

final class ClickHouseTransferSuite extends TransferContract {
  protected def target: Resource[IO, TransferContract.Target] = ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).map { engine =>
    val index = ClickHouseAdapter.index(IndexingPolicy.defaults)
    val shape = ClickHouseAdapter.Shape
    TransferContract.Target(new ClickHouseTransfer(engine, index, shape), ClickHouseAdapter.storage(engine, NoAccounts),
      engine.write(_.put(Row("fixture.unrelated", "bump-head", "", Columns.empty))))
  }
}
