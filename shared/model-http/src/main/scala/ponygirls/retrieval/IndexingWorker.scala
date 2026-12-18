package ponygirls.retrieval

import cats.effect.{Deferred,IO,Outcome}
import cats.syntax.all.*
import distage.ModuleDef
import ponygirls.runtime.{CheckedIO, CheckedModule}
import ponygirls.storage.StorageFailure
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
  private val settings = Indexing.Settings(batchSize, leaseSeconds, pollInterval, repeats)
  private val worker = CheckedModule.wire[Indexing[CheckedIO]](new ModuleDef {
    include(Indexing.logic[CheckedIO])
    make[Indexing.Settings].fromValue(settings)
    make[RetrievalStore].fromValue(store)
    make[EmbeddingClient].fromValue(embedder)
    make[CheckedIO[Nothing, Instant]].fromValue(clock.map(Right(_)))
    make[IndexingEvent => CheckedIO[Nothing, Unit]].fromValue(event => events(event).map(Right(_)))
    make[Indexing.Store[CheckedIO]].from[IndexingWorker.Units]
    make[Indexing.Documents[CheckedIO]].from[IndexingWorker.Provider]
    make[Indexing.Poller[CheckedIO]].from[IndexingWorker.Fibers]
  })
  /** One poll, and the job it found: the store's own claim ([[RetrievalStore.claim]]), then the units of the job.
    * False when nothing was due. */
  def once: IO[Boolean] = worker.once.rethrow
  /** Claims the next job right after a success; sleeps `pollInterval` only when idle or after a failure. */
  def run: IO[Nothing] = worker.run.rethrow
}
object IndexingWorker {
  import Indexing.{Exit, Failure}

  /** Keep unclassified failures in the runtime. In particular only the store's explicit
    * `StorageFailure` is evidence that a unit may be repeated. */
  private def checked[A](action: IO[A]): CheckedIO[Failure, A] = action.map[Either[Failure, A]](Right(_)).recover {
    case refused: RetrievalError => Left(refused)
    case failed: StorageFailure => Left(failed)
  }
  private final class Units(store: RetrievalStore) extends Indexing.Store[CheckedIO] {
    export store.{namespace, controlsIndexing}
    def claim(leaseSeconds: Int, now: Instant): CheckedIO[Failure, Option[WorkClaim]] = checked(store.claim(leaseSeconds, now))
    def unit[A](work: RetrievalUnit => A): CheckedIO[Failure, A] = checked(store.unit(work))
    def read[A](work: RetrievalReads => A): CheckedIO[Failure, A] = checked(store.read(work))
  }
  private final class Provider(client: EmbeddingClient) extends Indexing.Documents[CheckedIO] {
    def documents(text: List[String], admit: Option[() => CheckedIO[Failure, Unit]]): CheckedIO[Failure, List[List[Double]]] =
      checked(admit.fold(client.documents(text))(grant => client.documents(text, IO.defer(grant().rethrow))))
  }
  private final class Fibers(store: RetrievalStore) extends Indexing.Poller[CheckedIO] {
    private def code(error: Throwable): String = error match {
      case e: RetrievalError => e.code
      case other => store.failureCode(other).getOrElse("internal")
    }
    def sleep(time: FiniteDuration): CheckedIO[Nothing, Unit] = IO.sleep(time).map(Right(_))
    def cede: CheckedIO[Nothing, Unit] = IO.cede.map(Right(_))
    def never: CheckedIO[Nothing, Nothing] = IO.never
    def onError[A](action: CheckedIO[Failure, A])(report: String => CheckedIO[Nothing, Unit]): CheckedIO[Failure, A] =
      checked(action.rethrow.handleErrorWith(error => report(code(error)).rethrow *> IO.raiseError(error)))
    def result[A](action: CheckedIO[Failure, A]): CheckedIO[Nothing, Option[A]] = action.rethrow.attempt.map(value => Right(value.toOption))
    def race(work: CheckedIO[Nothing, Unit] => CheckedIO[Failure, Unit], heartbeat: CheckedIO[Nothing, Boolean] => CheckedIO[Failure, Nothing])(
      release: Exit => CheckedIO[Nothing, Unit]): CheckedIO[Failure, Unit] = checked {
      Deferred[IO, Unit].flatMap { signal =>
        val begin = signal.complete(()).as(Right(()))
        val started = signal.tryGet.map(value => Right(value.isDefined))
        // Race failures as failures, not successful Lefts, so guaranteeCase sees the real exit.
        IO.race(work(begin).rethrow, heartbeat(started).rethrow).void
      }.guaranteeCase {
        case Outcome.Succeeded(_) => IO.unit
        case Outcome.Errored(error) => release(Exit.Failed(code(error))).rethrow
        case Outcome.Canceled() => release(Exit.Cancelled).rethrow
      }
    }
  }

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
