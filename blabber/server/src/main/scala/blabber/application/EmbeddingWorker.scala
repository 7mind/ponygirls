package blabber.application

import blabber.retrieval.IndexingPreferences
import blabber.storage.{PostgresChatStore, SearchSource}
import cats.effect.{IO, Outcome}
import cats.syntax.all.*
import java.sql.Connection
import ponygirls.retrieval.{EmbeddingClient, RetrievalChecks, RetrievalError}
import ponygirls.retrieval.postgres.{IndexingEvent, PostgresRetrieval, WorkClaim}
import ponygirls.runtime.JdbcDatabase
import scala.concurrent.duration.*

/** The embedding worker: the shared library's claim, reuse of accepted batches, acceptance, publication, lease renewal
  * and back-off (`PostgresRetrieval`), as its `IndexingWorker` runs them, with one check more. Each document request is
  * admitted to the endpoint's transport only after a fresh transaction found the claim current (its lease renewed) and
  * the sender's messages indexed now ([[IndexingPreferences]]): a pause stops every call not yet admitted, also one that
  * waited in the client's queue (ruling R48; the library checks this only for a store under its own account control).
  * Provider IO never runs in a transaction. `time` is the service's clock: claims, back-off, the lease's heartbeat and
  * the wait when idle. `events` receives identifiers and fixed codes only. */
final class EmbeddingWorker(index: PostgresRetrieval, database: JdbcDatabase, documents: EmbeddingClient, preferences: IndexingPreferences,
  batchSize: Int, leaseSeconds: Int, pollInterval: FiniteDuration, time: TimeSource, events: IndexingEvent => IO[Unit]) {
  import EmbeddingWorker.*
  RetrievalChecks(batchSize >= 1 && batchSize <= 1024 && leaseSeconds >= 3 && leaseSeconds <= 86400 && pollInterval > Duration.Zero, "config", "invalid retrieval worker limits")

  private def transaction[A](run: Connection => A): IO[A] = database.transaction(run)

  /** At the transport's admission of a document request. */
  private def admit(claim: WorkClaim): IO[Unit] = transaction { c =>
    index.renew(c, claim, leaseSeconds)
    val (room, seq) = SearchSource.parse(claim.sourceId)
    val sender = PostgresChatStore.on(c, index).message(room, seq).map(_.actor).getOrElse(throw RetrievalError("stale-claim", "the message is gone"))
    if (!preferences.indexed(sender)) throw RetrievalError(Paused, "indexing of the sender is paused")
  }

  private def process(claim: WorkClaim): IO[Unit] = {
    val work = claim.chunks.zipWithIndex.grouped(batchSize).toList.traverse_ { batch =>
      val first = batch.head._2
      transaction(c => index.accepted(c, claim, first, batch.size)).flatMap {
        case Some(_) => IO.unit
        case None => documents.documents(batch.map(_._1.text), admit(claim)).flatMap { vectors =>
          IO(RetrievalChecks(vectors.size == batch.size, "model-output", "embedding count mismatch")) *> transaction(c => index.accept(c, claim, first, vectors))
        }
      }
    } *> transaction(c => index.publish(c, claim)).void
    val heartbeat = (time.sleep((leaseSeconds / HeartbeatsPerLease).seconds) *> transaction(c => index.renew(c, claim, leaseSeconds))).foreverM
    IO.race(work, heartbeat).void.guaranteeCase {
      case Outcome.Succeeded(_) => IO.unit
      case outcome =>
        val code = outcome match {
          case Outcome.Errored(error) => IndexingEvent.code(error)
          case _ => "cancelled"
        }
        time.now.flatMap(now => transaction(c => index.fail(c, claim, now))).attempt.flatMap { requeued =>
          events(IndexingEvent.AttemptFailed(index.namespace, claim.sourceId, claim.attempt, requeued.toOption.flatten, code))
        }
    }
  }

  /** Claims and processes one due job; false when none is due. */
  def once: IO[Boolean] = time.now.flatMap(now => transaction(c => index.claim(c, leaseSeconds, now)))
    .handleErrorWith(error => events(IndexingEvent.ClaimFailed(index.namespace, IndexingEvent.code(error))) *> IO.raiseError(error))
    .flatMap {
      case None => IO.pure(false)
      case Some(claim) => process(claim).as(true)
    }
  /** Claims the next job right after a success; waits `pollInterval` only when idle or after a failure. */
  def run: IO[Nothing] = once.attempt.flatMap {
    case Right(true) => IO.cede
    case _ => time.sleep(pollInterval)
  }.foreverM
}
object EmbeddingWorker {
  /** The code of an attempt refused because its sender's messages are not indexed now. */
  val Paused = "paused"
  /** The lease is renewed this many times per lease while a job runs. */
  val HeartbeatsPerLease = 3
}
