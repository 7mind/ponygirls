package chronicle.storage.clickhouse

import cats.effect.{Deferred, IO}
import cats.effect.std.Queue
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationJournal.*
import izumi.logstage.api.Log
import izumi.logstage.api.logger.LogSink
import java.util.UUID
import ponygirls.clickhouse.ClickHouseEngine
import scala.concurrent.duration.*

final class ClickHouseScheduledPiecesSweepTest extends munit.FunSuite {
  import ClickHouseSweepFixture.*
  private val interval = 7.seconds
  private final case class Tick(elapsed: Deferred[IO, Unit], cancelled: Deferred[IO, Unit])

  private def waitForTick(sleeps: Queue[IO, Tick])(delay: FiniteDuration): IO[Unit] =
    IO.uncancelable { poll =>
      for {
        _ <- IO(assertEquals(delay, interval))
        elapsed <- Deferred[IO, Unit]
        cancelled <- Deferred[IO, Unit]
        _ <- sleeps.offer(Tick(elapsed, cancelled))
        _ <- poll(elapsed.get).onCancel(cancelled.complete(()).void)
      } yield ()
    }

  test("dark maintenance settles only on a tick and stops on release") { ClickHouseFixture { fixture =>
    val engine = fixture.engine()
    val store = opened(fixture, engine, UnitSeam.none)
    initialize(store, engine)
    val plain = fixture.storage(engine, config)
    val first = pendingFill(Key(UUID.randomUUID(), UUID.randomUUID()), 1)
    val next = pendingFill(Key(UUID.randomUUID(), UUID.randomUUID()), 1)
    seed(store, first)
    plain.maintenance.collectIndex.unsafeRunSync()
    assertEquals(latest(store, first.key), Some(first))
    (for {
      sleeps <- Queue.unbounded[IO, Tick]
      waiting <- EpochMaintenance.resource(store.maintenance, silent, interval, waitForTick(sleeps)).use { _ =>
        for {
          tick <- sleeps.take
          _ <- IO.blocking(assertEquals(latest(store, first.key), Some(first)))
          _ <- tick.elapsed.complete(())
          waiting <- sleeps.take
          _ <- IO.blocking {
            assertEquals(latest(store, first.key), Some(first.retired(false)))
            seed(store, next)
          }
        } yield waiting
      }
      cancelled <- waiting.cancelled.tryGet
      _ <- waiting.elapsed.complete(())
      extra <- sleeps.tryTake
      _ <- IO.blocking {
        assertEquals(cancelled, Some(()))
        assert(extra.isEmpty)
        assertEquals(latest(store, next.key), Some(next))
      }
    } yield ()).unsafeRunSync()
  }}
}

private[clickhouse] object ClickHouseSweepFixture {
  val config = Fixtures.config()
  val catalog = IndexProfileCatalog.current(config)
  val owner = "a"
  val silent = logstage.IzLogger(Log.Level.Warn, List(new LogSink { def flush(entry: Log.Entry): Unit = () }))
  def opened(fixture: ClickHouseFixture, engine: ClickHouseEngine, seam: UnitSeam): ClickHouseStorage =
    ClickHouseStorage.withHeadWrites(engine, config, catalog, global, fixture.limits, seam, None, () => ())
  def initialize(store: ClickHouseStorage, engine: ClickHouseEngine): Unit = {
    store.start(ArchiveDeclaration.of(config, catalog), _ => ())
    val units = store.searchUnits.get
    engine.createTables(units.tables).unsafeRunSync()
    store.writing(units.initialize)
  }
  def pendingFill(key: Key, number: Int): Attempt = pending(key, number,
    Binding(Origin.PublishedFill, owner, 0L, 0L, config.profile, 1, UUID.randomUUID(), Some(key.candidate), 0, None))
  def seed(store: ClickHouseStorage, a: Attempt): Unit =
    store.searchUnits.get.writeJoined((view, _, _, _) => ClickHousePiecesJournal.write(view).record(a, None))
  def latest(store: ClickHouseStorage, key: Key): Option[Attempt] = store.reading(ClickHousePiecesJournal.read(_).latest(key))
}
