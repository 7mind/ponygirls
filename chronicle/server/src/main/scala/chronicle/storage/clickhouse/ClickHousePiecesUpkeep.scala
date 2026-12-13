package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{PiecesCollection, PiecesSweep}
import java.time.Clock
import java.util.concurrent.atomic.AtomicBoolean
import logstage.IzLogger

/** Retained by the joined assembly. One permit covers the sweep, both namespace turns, and their readback. */
private[clickhouse] final class ClickHousePiecesUpkeep(storage: ClickHouseStorage, units: ClickHouseSearchUnits,
    settings: ClickHousePiecesUpkeep.Settings) {
  private val sweep = new ClickHousePiecesSweep(storage, units, PiecesSweep.attemptsPerPass, settings.logger)
  private val lane = new ClickHousePiecesCollection(storage)
  private val running = new AtomicBoolean(false)

  def run: IO[Unit] = IO(running.compareAndSet(false, true)).bracket { acquired =>
    if (acquired) PiecesSweep.beforeCollection(sweep.run, lane.run(settings.steps, settings.logger, settings.clock)) else IO.unit
  } { acquired => IO { if (acquired) running.set(false) } }
}

private[clickhouse] object ClickHousePiecesUpkeep {
  final case class Settings(logger: IzLogger, clock: Clock, steps: Int)
  object Settings {
    def production: Settings = Settings(IzLogger(), Clock.systemUTC(), PiecesCollection.stepsPerNamespace)
  }
}
