package blabber.storage.clickhouse

import blabber.domain.{Message, MessageKind, Outlook, RecipientOutlook, Sender}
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

  test("an account that only a handle among the outlooks of a transferred post names is one that chat data has named") {
    (TransferPostgres.source, ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_))).tupled.use { case ((db, storage), engine) =>
      val to = new ClickHouseTransfer(engine, ClickHouseAdapter.index(IndexingPolicy.defaults), ClickHouseAdapter.Shape)
      for {
        world <- World.create(storage.chat, Fixtures.limits)
        sender <- world.attach(Fixtures.Alice, "pi:alice", "main").map(_.participant.participant)
        // As retention leaves a post whose reported participant left before it was made: the handle, and no participant of it.
        _ <- storage.chat.transaction(_.appendMessage(Message(Fixtures.MainRoom, 1, MessageKind.Chat, sender.owner, Some(Sender(sender.id, sender.handle.text, sender.kind)),
          sender.agent, None, Vector.empty, "to the room", None, Fixtures.Start), None, Vector(RecipientOutlook("reported9/away", Outlook.Away))))
        _ <- new StoreMigration(new PostgresTransfer(db), to, "owned-target", TransferBounds.Production, _ => IO.unit, _ => IO.unit, IO.pure(false)).run
        named <- engine.read(view => Vector("alice", "reported9", "nobody9").map(account => view.get(BlabberKinds.Identity, Keys.identity(account)).nonEmpty))
        _ = assertEquals(named, Vector(true, true, false))
      } yield ()
    }.unsafeToFuture()
  }
}
