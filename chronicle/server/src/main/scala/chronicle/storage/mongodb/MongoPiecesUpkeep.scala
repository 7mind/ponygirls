package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{PiecesCollection, PiecesSweep}
import java.time.Clock
import java.util.concurrent.atomic.AtomicBoolean
import logstage.IzLogger

/** The joined store's index maintenance step. Its owning assembly retains one instance; construction starts no work. */
private[mongodb] final class MongoPiecesUpkeep(storage: MongoStorage, sweepBudget: Int = PiecesSweep.attemptsPerPass) {
  private val sweep = new MongoPiecesSweep(storage, sweepBudget)
  private val collection = storage.searchUnits.get.piecesCollection
  private val running = new AtomicBoolean

  def last: Option[MongoCollectionControl.Outcome] = None

  private[mongodb] def pass(steps: Int, logger: IzLogger, clock: Clock): IO[MongoCollectionControl.Outcome] =
    IO.raiseError(new NotBuilt("the collection control", Some("m12c")))

  def run(logger: IzLogger, clock: Clock): IO[Unit] = run(PiecesCollection.stepsPerNamespace, logger, clock)

  private[mongodb] def run(steps: Int, logger: IzLogger, clock: Clock): IO[Unit] =
    IO(running.compareAndSet(false, true)).bracket { acquired =>
      if (acquired) PiecesSweep.beforeCollection(sweep.run(logger), collection.run(steps, clock, logger)) else IO.unit
    } { acquired => IO { if (acquired) running.set(false) } }
}
