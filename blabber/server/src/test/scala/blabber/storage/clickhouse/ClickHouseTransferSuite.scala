package blabber.storage.clickhouse

import blabber.storage.*
import blabber.support.{ClickHouseAdapter, Fixtures, NoAccounts, World}
import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.{Columns, KeyRange, Row, WriteView}

final class ClickHouseTransferSuite extends TransferContract {
  protected def target: Resource[IO, TransferContract.Target] = ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).map { engine =>
    val index = ClickHouseAdapter.index(IndexingPolicy.defaults)
    val shape = ClickHouseAdapter.Shape
    TransferContract.Target(new ClickHouseTransfer(engine, index, shape), ClickHouseAdapter.storage(engine, NoAccounts),
      engine.write(_.put(Row("fixture.unrelated", "bump-head", "", Columns.empty))),
      engine.read(_.get(BlabberKinds.Import, "migration").get.body))
  }
  private def corrupting(corrupt: WriteView => Unit): IO[Unit] =
    (TransferPostgres.source, ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_))).tupled.use { case ((db, storage), engine) =>
      val source = new PostgresTransfer(db)
      val index = ClickHouseAdapter.index(IndexingPolicy.defaults)
      val to = new ClickHouseTransfer(engine, index, ClickHouseAdapter.Shape)
      val target = ClickHouseAdapter.storage(engine, NoAccounts)
      val after = (step: StoreMigration.Step) => step match {
        case StoreMigration.Step.Piece(_) => to.importState.flatMap {
          case ImportState.Present(marker) if marker.progress.kind.isEmpty => engine.write(corrupt)
          case _ => IO.unit
        }
        case _ => IO.unit
      }
      for {
        world <- World.create(storage.chat, Fixtures.limits)
        _ <- world.attach(Fixtures.Alice, "pi:alice", "main")
        _ <- world.attach(Fixtures.Bob, "pi:bob", "build")
        _ <- world.post(Fixtures.Alice, "pi:alice", "direct", to = Vector("bob/build"))
        result <- new StoreMigration(source, to, "owned-target", TransferBounds.Production, _ => IO.unit, after, IO.pure(false)).run.attempt
        _ = assertEquals(result, Left(TransferRefused.Verify))
        stillActive <- source.exporting(TransferBounds.Production)(view => IO.pure(view.source.get.retirement.isEmpty))
        _ = assert(stillActive)
        refused <- target.migrate.attempt
        _ = assertEquals(refused, Left(TransferRefused.Unfinished))
      } yield ()
    }

  test("a missing membership row at the verification head cannot be served") {
    corrupting(_.delete(BlabberKinds.Member, Keys.member(Fixtures.Bob.accountId, Fixtures.MainRoom))).unsafeToFuture()
  }

  test("an extra membership row cannot grant access after transfer") {
    corrupting(_.put(BlabberRows.member(Fixtures.Carol.accountId, Fixtures.MainRoom, 1))).unsafeToFuture()
  }

  test("message delivery columns that disagree with the unchanged message cannot be served") {
    corrupting { view =>
      val row = view.range(KeyRange(BlabberKinds.Message, "", None, 1, reverse = false)).head
      view.put(row.copy(columns = row.columns.copy(a1 = Vector.empty)))
    }.unsafeToFuture()
  }
}
