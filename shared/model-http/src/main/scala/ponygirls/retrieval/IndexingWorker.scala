package ponygirls.retrieval

import cats.effect.{Deferred,IO,Outcome}
import cats.syntax.all.*
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import java.time.Instant
import scala.concurrent.duration.*

/** Worker failures for the service's log: identifiers and fixed codes only, never chunk text. */
enum IndexingEvent {
  /** `retryAt` None: not requeued by this worker (claim superseded/removed, or lease lost and reclaimable at its expiry). */
  case AttemptFailed(namespace: String,sourceId: String,attempt: Int,retryAt: Option[Instant],code: String)
  case ClaimFailed(namespace: String,code: String)
  /** A unit of work of a claimed job that the store refused because another writer committed first (`code`) is made
    * again: the attempt goes on, and the job is charged neither an attempt nor a back-off. */
  case UnitRepeated(namespace: String,sourceId: String,attempt: Int,code: String)
  def line: String = this match {
    case AttemptFailed(namespace,sourceId,attempt,retryAt,code) => s"retrieval indexing attempt failed namespace=$namespace source=$sourceId attempt=$attempt next-retry=${retryAt.fold("not-requeued")(_.toString)} code=$code"
    case ClaimFailed(namespace,code) => s"retrieval indexing claim failed namespace=$namespace code=$code"
    case UnitRepeated(namespace,sourceId,attempt,code) => s"retrieval indexing unit repeated namespace=$namespace source=$sourceId attempt=$attempt code=$code"
  }
}
/** Durable worker over any [[RetrievalStore]]. Provider IO is NEVER run in a unit of work. Reclaimed jobs
  * reuse committed accepted vectors. A response/commit crash can repeat a call.
  * `clock` decides retry back-off; every failure reaches `events`.
  *
  * Its poll is the store's own claim ([[RetrievalStore.claim]]): a store that looks for a due job in a unit that only
  * reads keeps a poll that finds nothing due away from its units that write. Its units of work that only read
  * (`accepted`, `requireCurrent`) are the store's `read`; `renew`, `accept`, `publish` and `fail` are units of their
  * own that write.
  *
  * '''A unit the store refuses because another writer committed first''' (`conflict-with-writer`,
  * [[ponygirls.storage.StorageFailureClass]]) costs a claimed job nothing while the refusals are few. Nothing of such a
  * unit exists, so the worker makes it again within the attempt: the acceptance with the vectors it holds (the batch is
  * not sent to the embedding endpoint again), the publication, the renewal of the lease beside a step in progress, the
  * return of the job. No attempt and no back-off is charged, and every repeat reaches `events` as `UnitRepeated`. The
  * repeats are paced and bounded (`repeats`, [[IndexingWorker.Repeats]]): the worker waits `repeats.pause` before each,
  * and makes one unit again at most `repeats.limit` times. A unit the store still refuses then has failed
  * `conflict-with-writer`, and is handled as every other failure of a step is: the attempt ends under that code and
  * the job is returned with the back-off of its attempt; the return itself, refused that often, is given up, and the
  * job is claimed again when its lease has ended. So a store that goes on refusing neither occupies a processor nor
  * keeps a claim for ever. The repeats are bounded by the claim as well: once it is no longer current (its lease has
  * ended unrenewed, or the job was superseded) the unit fails `stale-claim` instead, and the attempt ends as a lost
  * lease ends it. A refused claim gives the worker no job and costs the job nothing either: it asks again after
  * `pollInterval`.
  *
  * '''Every other failure of the store''' is handled as every other failure of a step and named in the event by the
  * store's code: a unit whose outcome is unknown is never made again in place. A failed claim gives the worker no job:
  * it asks again after `pollInterval`. A failed step of a claimed job ends the attempt: the job is returned by `fail`
  * with the back-off of its attempt and claimed again later, and the batches accepted before are not sent again. An
  * unknown outcome is safe because every write of a job is fenced or the same when made twice: a claim that did commit
  * runs out with its lease, a vector accepted again changes nothing, a publication is made once, and `fail` returns no
  * time once the claim is no longer current. No number of attempts is final.
  */
final class IndexingWorker(store: RetrievalStore,embedder: EmbeddingClient,batchSize: Int,leaseSeconds: Int,pollInterval: FiniteDuration,clock: IO[Instant],events: IndexingEvent => IO[Unit],val repeats: IndexingWorker.Repeats) {
  /** The worker with the production pacing of its repeats ([[IndexingWorker.Repeats.production]]). */
  def this(store: RetrievalStore,embedder: EmbeddingClient,batchSize: Int,leaseSeconds: Int,pollInterval: FiniteDuration,clock: IO[Instant],events: IndexingEvent => IO[Unit]) =
    this(store,embedder,batchSize,leaseSeconds,pollInterval,clock,events,IndexingWorker.Repeats.production)
  RetrievalChecks(batchSize>=1 && batchSize<=1024 && leaseSeconds>=3 && leaseSeconds<=86400 && pollInterval>Duration.Zero && repeats.pause>Duration.Zero && repeats.limit>=1,"config","invalid retrieval worker limits")
  /** A retrieval error's own code, the store's code for a failure of the store, otherwise `internal`. */
  private def code(error: Throwable): String = error match {
    case e: RetrievalError => e.code
    case other => store.failureCode(other).getOrElse("internal")
  }
  /** A unit of work of the claimed job, made again while the store refuses it because another writer committed first:
    * nothing of a refused unit exists, so the attempt goes on. Before each repeat the worker waits `repeats.pause`, and
    * it makes the unit again at most `repeats.limit` times: the refusal after the last repeat is the unit's failure. It
    * ends with the unit's result or with its first other failure; a claim that is no longer current fails the unit
    * `stale-claim`, so the repeats end with the lease at the latest. Each repeat reaches `events`. */
  private def unrefused[A](claim: WorkClaim,unit: IO[A]): IO[A] = {
    def made(repeated: Int): IO[A] = unit.recoverWith {
      case refused if repeated<repeats.limit && StorageFailure.classOf(refused).contains(StorageFailureClass.ConflictWithWriter) =>
        events(IndexingEvent.UnitRepeated(store.namespace,claim.sourceId,claim.attempt,StorageFailureClass.ConflictWithWriter.code)) *>
          IO.sleep(repeats.pause) *> made(repeated+1)
    }
    made(0)
  }
  private def process(claim: WorkClaim): IO[Unit] = {
    def again[A](unit: IO[A]): IO[A] = unrefused(claim,unit)
    val batches=claim.chunks.zipWithIndex.grouped(batchSize).toList
    val prepare=batches.traverse_ { batch =>
      val first=batch.head._2
      again(store.read(_.accepted(claim,first,batch.size))).flatMap {
        case Some(_) => IO.unit
        case None =>
          val text=batch.map(_._1.text)
          val response=if(store.controlsIndexing) embedder.documents(text,IO.defer(again(store.read(_.requireCurrent(claim)))))
            else embedder.documents(text)
          response.flatMap { vectors =>
            IO(RetrievalChecks(vectors.size==batch.size,"model-output","embedding count mismatch")) *>
              again(store.unit(_.accept(claim,first,vectors)))
          }
      }
    }
    Deferred[IO,Unit].flatMap { publishing =>
      val work=prepare *> publishing.complete(()) *> again(store.unit(_.publish(claim))).void
      val renew=store.unit(_.renew(claim,leaseSeconds)).recoverWith {
        // A commit ends the claim before its receipt arrives. During publication the fenced write
        // decides the outcome, including a real refusal or a lost receipt. The race cancels this wait.
        case lost: RetrievalError if lost.code=="stale-claim" =>
          publishing.tryGet.flatMap(started => if(started.isDefined) IO.never else IO.raiseError(lost))
      }
      val heartbeat=(IO.sleep((leaseSeconds/3).seconds) *> again(renew)).foreverM
      IO.race(work,heartbeat).void
    }.guaranteeCase {
      case Outcome.Succeeded(_) => IO.unit
      case outcome =>
        val failure=outcome match {
          case Outcome.Errored(error) => code(error)
          case _ => "cancelled"
        }
        clock.flatMap(now => again(store.unit(_.fail(claim,now)))).attempt.flatMap { requeued =>
          events(IndexingEvent.AttemptFailed(store.namespace,claim.sourceId,claim.attempt,requeued.toOption.flatten,failure))
        }
    }
  }
  /** One poll, and the job it found: the store's own claim ([[RetrievalStore.claim]]), then the units of the job.
    * False when nothing was due. */
  def once: IO[Boolean] = clock.flatMap(now => store.claim(leaseSeconds,now))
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
object IndexingWorker {
  /** How the worker makes a unit of work again that the store refused because another writer committed first: it waits
    * `pause` before each repeat and makes one unit again at most `limit` times. */
  final case class Repeats(pause: FiniteDuration,limit: Int)
  object Repeats {
    /** A refused unit is made again after 50 ms, at most 20 times: a second of waiting for one unit, beside what the
      * unit itself takes. A unit is refused only when another process committed between its first read and its commit;
      * twenty refusals in a row say that the other writer does not stop. */
    val production: Repeats = Repeats(50.millis,20)
  }
}
