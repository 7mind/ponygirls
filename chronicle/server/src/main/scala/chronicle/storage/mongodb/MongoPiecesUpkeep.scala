package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{PiecesCollection, PiecesSweep}
import java.time.Clock
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import logstage.IzLogger

/** The joined store's index maintenance step. Its owning assembly retains one instance; construction starts no work. */
private[mongodb] final class MongoPiecesUpkeep(storage: MongoStorage, sweepBudget: Int = PiecesSweep.attemptsPerPass) {
  private val sweep = new MongoPiecesSweep(storage, sweepBudget)
  private val collection = storage.searchUnits.get.piecesCollection
  private val running = new AtomicBoolean
  @volatile private var latest = Option.empty[MongoCollectionControl.Outcome]

  /** The typed account of the last turn of this lane that ran; an overlapped turn does not replace it. None before the first. */
  def last: Option[MongoCollectionControl.Outcome] = latest

  def run(logger: IzLogger, clock: Clock): IO[Unit] = run(PiecesCollection.stepsPerNamespace, logger, clock)

  /** The scheduled turn: its failure is the neutral one (sweep first, collection suppressed), except that a refused
    * privilege is raised as the typed [[MongoCollectionControl.Failure]] with that failure as its cause. */
  private[mongodb] def run(steps: Int, logger: IzLogger, clock: Clock): IO[Unit] = account(steps, logger, clock).flatMap {
    case (outcome, Left(first)) => IO.raiseError(outcome.decisive.filter(_.cause == MongoCollectionControl.Cause.MissingPrivilege)
      .fold(first)(found => MongoCollectionControl.Failure(found, Some(first))))
    case (_, Right(_)) => IO.unit
  }

  /** One bounded pass of the same lane, as a typed outcome; what a failure ended is in the outcome, not raised. */
  private[mongodb] def pass(steps: Int, logger: IzLogger, clock: Clock): IO[MongoCollectionControl.Outcome] = account(steps, logger, clock).map(_._1)

  private def account(steps: Int, logger: IzLogger, clock: Clock): IO[(MongoCollectionControl.Outcome, Either[Throwable, Unit])] =
    IO(running.compareAndSet(false, true)).bracket { acquired =>
      if (!acquired) IO.pure(MongoCollectionControl.Outcome.Overlapped -> Right(()))
      else {
        val swept = new AtomicReference(Option.empty[MongoCollectionControl.Diagnostic])
        val collected = new AtomicReference[MongoCollectionControl.Collection](MongoCollectionControl.Collection.Skipped)
        val sweeping = sweep.run(logger).attemptTap(done => IO(done.left.foreach(error => swept.set(Some(MongoCollectionControl.Diagnostic.of("sweep", error))))))
        val collecting = collection.observed(steps, clock, logger).flatMap((turn, done) => IO(collected.set(turn)) *> IO.fromEither(done))
        PiecesSweep.beforeCollection(sweeping, collecting).attempt.flatMap { done =>
          val ran = MongoCollectionControl.Outcome.Ran(swept.get, collected.get)
          IO { latest = Some(ran) }.as(ran -> done)
        }
      }
    } { acquired => IO { if (acquired) running.set(false) } }
}
