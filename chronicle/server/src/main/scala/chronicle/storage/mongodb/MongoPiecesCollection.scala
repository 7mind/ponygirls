package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{PiecesCollection, StorageFailure, StorageFailureClass}
import java.time.Clock
import java.util.concurrent.atomic.AtomicBoolean
import logstage.IzLogger
import ponygirls.retrieval.ManifestCollection
import scala.util.control.NonFatal

/** Dark upkeep lane. Serving must construct exactly one lane per MongoStore in this process. Two lane objects,
  * even over the same writer queue, could both report the same commit when one is resolving a lost acknowledgement.
  * The permit is for the lane, not the writer queue: ordinary writers can proceed between a step and its replay.
  * A second writing process or a writer outside the owning MongoStore is unsupported during collection. */
private[mongodb] final class MongoPiecesCollection private[mongodb] (search: MongoSearchUnits) {
  import PiecesCollection.Namespace
  import MongoPiecesCollection.*

  private val running = new AtomicBoolean(false)

  def run(logger: IzLogger, clock: Clock): IO[Unit] = run(PiecesCollection.stepsPerNamespace, clock, logger)

  private[mongodb] def run(steps: Int, clock: Clock, logger: IzLogger): IO[Unit] =
    observed(steps, clock, logger).flatMap((_, result) => IO.fromEither(result))

  /** The same turn as `run`, with the typed account of what its calls did beside the failure that `run` raises. The account
    * is recorded from the very steps and backlog reads that the neutral loop makes, so it cannot differ from that loop. */
  private[mongodb] def observed(steps: Int, clock: Clock, logger: IzLogger): IO[(MongoCollectionControl.Collection, Either[Throwable, Unit])] =
    // Coalesce overlapping ticks, holding collector ownership through commit observation and reporting, not the writer queue.
    IO(running.compareAndSet(false, true)).bracket { acquired =>
      if (!acquired) IO.pure(MongoCollectionControl.Collection.Skipped -> Right(()))
      else IO.blocking(search.collectionBacklogs).memoize.flatMap { backlog =>
        val recorded = new MongoCollectionControl.Recorder(steps, clock)
        new PiecesCollection(steps, clock, ns => IO.blocking(step(ns)).attemptTap(done => IO(recorded.step(ns, done))),
          ns => backlog.map(_(ns)).attemptTap(done => IO(recorded.backlog(ns, done)))).run(logger).attempt.map(recorded.turn -> _)
      }
    } { acquired => IO { if (acquired) running.set(false) } }

  private def step(namespace: Namespace): ManifestCollection = {
    var attempted = Option.empty[(Long, ManifestCollection)]
    try search.writeCollection(stepName(namespace), namespace) { index =>
      val cursor = index.collectionCheckpoint
      val result = index.collectManifest(cursor)
      if (result.progressed) attempted = Some(cursor -> result)
      result
    } catch {
      case lost if StorageFailure.classOf(lost).contains(StorageFailureClass.OutcomeUnknown) =>
        try attempted match {
          case Some((cursor, result)) if result.next == Math.incrementExact(cursor) &&
              search.collectionCursor(namespace) == result.next =>
            // Recheck inside the writer slot: collect at `cursor` must replay, never perform new work.
            search.writeCollection(replayName(namespace), namespace) { index =>
              if (index.collectionCheckpoint != result.next) throw lost
              val replay = index.collectManifest(cursor)
              if (replay != result) throw lost
              replay
            }
          case _ => throw lost
        } catch {
          case NonFatal(readback) if readback ne lost =>
            lost.addSuppressed(readback)
            throw lost
        }
    }
  }
}

private[mongodb] object MongoPiecesCollection {
  def stepName(namespace: PiecesCollection.Namespace): String = s"collectManifest:${namespace.label}"
  def replayName(namespace: PiecesCollection.Namespace): String = s"replayManifestCollection:${namespace.label}"
}
