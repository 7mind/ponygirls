package chronicle.storage.clickhouse

import cats.effect.IO
import chronicle.{PiecesCollection, StorageFailure, StorageFailureClass}
import java.time.Clock
import java.util.concurrent.atomic.AtomicBoolean
import logstage.IzLogger
import ponygirls.retrieval.ManifestCollection
import scala.util.control.NonFatal

/** Dark logical upkeep. Retain one lane on the owning engine; independent lanes or writers are unsupported.
  * The lane permit covers the pass, including readback and reporting, not the writer queue.
  * Collection reads the adapter's namespace queue prefix, exact checkpoint, and the selected task's
  * source-incarnation and stage/description prefixes. Even a one-row seek can read the remaining prefix
  * and whole granules. Backlog reporting aggregates each full namespace queue prefix at one snapshot. */
private[clickhouse] final class ClickHousePiecesCollection(storage: ClickHouseStorage) {
  import ClickHousePiecesCollection.*
  import PiecesCollection.Namespace
  import PiecesCollection.Namespace.{Heads, Pieces}

  private val search = storage.searchUnits.getOrElse(throw chronicle.DomainError("config", "pieces collection requires the Manifest binding"))
  private val running = new AtomicBoolean(false)

  def run(logger: IzLogger, clock: Clock): IO[Unit] = run(PiecesCollection.stepsPerNamespace, logger, clock)

  private[clickhouse] def run(steps: Int, logger: IzLogger, clock: Clock): IO[Unit] =
    IO(running.compareAndSet(false, true)).bracket { acquired =>
      if (!acquired) IO.unit
      else IO.blocking(search.readSnapshot { (_, _, pieces, heads) =>
        Map[Namespace, ponygirls.retrieval.CollectionBacklog](Pieces -> pieces.collectionBacklog, Heads -> heads.collectionBacklog)
      }).memoize.flatMap { backlogs =>
        new PiecesCollection(steps, clock, ns => IO.blocking(step(ns)), ns => backlogs.map(_(ns))).run(logger)
      }
    } { acquired => IO { if (acquired) running.set(false) } }

  private def step(namespace: Namespace): ManifestCollection = {
    var attempted = Option.empty[(Long, ManifestCollection)]
    try storage.unit(stepName(namespace)) { view =>
      search.writeIndexesOn(view) { (pieces, heads) =>
        val index = if (namespace == Pieces) pieces else heads
        val cursor = index.collectionCheckpoint
        val result = index.collectManifest(cursor)
        if (result.progressed) attempted = Some(cursor -> result)
        result
      }
    } catch {
      case lost if StorageFailure.classOf(lost).contains(StorageFailureClass.OutcomeUnknown) =>
        try attempted match {
          case Some((cursor, result)) if result.next == Math.incrementExact(cursor) &&
              search.readSnapshot((_, _, pieces, heads) => (if (namespace == Pieces) pieces else heads).collectionCheckpoint) == result.next =>
            // Enqueue only a replay. Check again in the writer slot before calling the adapter:
            // it replays exactly the immediately preceding cursor without changing the block.
            storage.unit(replayName(namespace)) { view =>
              search.writeIndexesOn(view) { (pieces, heads) =>
                val index = if (namespace == Pieces) pieces else heads
                if (index.collectionCheckpoint != result.next) throw lost
                val replay = index.collectManifest(cursor)
                if (replay != result) throw lost
                replay
              }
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

private[clickhouse] object ClickHousePiecesCollection {
  def stepName(namespace: PiecesCollection.Namespace): String = s"collectManifest:${namespace.label}"
  def replayName(namespace: PiecesCollection.Namespace): String = s"replayManifestCollection:${namespace.label}"
}
