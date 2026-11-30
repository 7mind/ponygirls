package ponygirls.retrieval

import cats.effect.{IO,Outcome}
import cats.syntax.all.*
import java.time.Instant
import scala.concurrent.duration.*

/** Worker failures for the service's log: identifiers and fixed codes only, never chunk text. */
enum IndexingEvent {
  /** `retryAt` None: not requeued by this worker (claim superseded/removed, or lease lost and reclaimable at its expiry). */
  case AttemptFailed(namespace: String,sourceId: String,attempt: Int,retryAt: Option[Instant],code: String)
  case ClaimFailed(namespace: String,code: String)
  def line: String = this match {
    case AttemptFailed(namespace,sourceId,attempt,retryAt,code) => s"retrieval indexing attempt failed namespace=$namespace source=$sourceId attempt=$attempt next-retry=${retryAt.fold("not-requeued")(_.toString)} code=$code"
    case ClaimFailed(namespace,code) => s"retrieval indexing claim failed namespace=$namespace code=$code"
  }
}
/** Durable worker over any [[RetrievalStore]]. Provider IO is NEVER run in a unit of work. Reclaimed jobs
  * reuse committed accepted vectors. A response/commit crash can repeat a call.
  * `clock` decides retry back-off; every failure reaches `events`.
  */
final class IndexingWorker(store: RetrievalStore,embedder: EmbeddingClient,batchSize: Int,leaseSeconds: Int,pollInterval: FiniteDuration,clock: IO[Instant],events: IndexingEvent => IO[Unit]) {
  RetrievalChecks(batchSize>=1 && batchSize<=1024 && leaseSeconds>=3 && leaseSeconds<=86400 && pollInterval>Duration.Zero,"config","invalid retrieval worker limits")
  /** A retrieval error's own code, the store's code for a failure of the store, otherwise `internal`. */
  private def code(error: Throwable): String = error match {
    case e: RetrievalError => e.code
    case other => store.failureCode(other).getOrElse("internal")
  }
  private def process(claim: WorkClaim): IO[Unit] = {
    val batches=claim.chunks.zipWithIndex.grouped(batchSize).toList
    val work=batches.traverse_ { batch =>
      val first=batch.head._2
      store.unit(_.accepted(claim,first,batch.size)).flatMap {
        case Some(_) => IO.unit
        case None =>
          val text=batch.map(_._1.text)
          val response=if(store.controlsIndexing) embedder.documents(text,IO.defer(store.unit(_.requireCurrent(claim))))
            else embedder.documents(text)
          response.flatMap { vectors =>
            IO(RetrievalChecks(vectors.size==batch.size,"model-output","embedding count mismatch")) *>
              store.unit(_.accept(claim,first,vectors))
          }
      }
    } *> store.unit(_.publish(claim)).void
    val heartbeat=(IO.sleep((leaseSeconds/3).seconds) *> store.unit(_.renew(claim,leaseSeconds))).foreverM
    IO.race(work,heartbeat).void.guaranteeCase {
      case Outcome.Succeeded(_) => IO.unit
      case outcome =>
        val failure=outcome match {
          case Outcome.Errored(error) => code(error)
          case _ => "cancelled"
        }
        clock.flatMap(now => store.unit(_.fail(claim,now))).attempt.flatMap { requeued =>
          events(IndexingEvent.AttemptFailed(store.namespace,claim.sourceId,claim.attempt,requeued.toOption.flatten,failure))
        }
    }
  }
  def once: IO[Boolean] = clock.flatMap(now => store.unit(_.claim(leaseSeconds,now)))
    .handleErrorWith(error => events(IndexingEvent.ClaimFailed(store.namespace,code(error))) *> IO.raiseError(error))
    .flatMap {
      case None => IO.pure(false)
      case Some(claim) => process(claim).as(true)
    }
  /** Claims the next job right after a success; sleeps `pollInterval` only when idle or after a failure. */
  def run: IO[Nothing] = once.attempt.flatMap {
    case Right(true) => IO.cede
    case _ => IO.sleep(pollInterval)
  }.foreverM
}
