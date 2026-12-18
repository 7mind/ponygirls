package ponygirls.retrieval

import distage.{ModuleDef, TagKK}
import izumi.functional.bio.{Error2, F}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import java.time.Instant
import scala.concurrent.duration.*

/** A durable poll and the loop over it. Only a classified refusal of a unit can be repeated in place. */
private[retrieval] trait Indexing[F[+_, +_]] {
  def once: F[Indexing.Failure, Boolean]
  def run: F[Nothing, Nothing]
}
private[retrieval] object Indexing {
  type Failure = RetrievalError | StorageFailure
  final case class Settings(batchSize: Int, leaseSeconds: Int, pollInterval: FiniteDuration, repeats: IndexingWorker.Repeats) {
    RetrievalChecks(batchSize >= 1 && batchSize <= 1024 && leaseSeconds >= 3 && leaseSeconds <= 86400 &&
      pollInterval > Duration.Zero && repeats.pause > Duration.Zero && repeats.limit >= 1, "config", "invalid retrieval worker limits")
  }
  trait Store[F[+_, +_]] {
    def namespace: String
    def controlsIndexing: Boolean
    def claim(leaseSeconds: Int, now: Instant): F[Failure, Option[WorkClaim]]
    def read[A](work: RetrievalReads => A): F[Failure, A]
    def unit[A](work: RetrievalUnit => A): F[Failure, A]
  }
  trait Documents[F[+_, +_]] {
    /** A queuing provider asks for the grant inside its running slot, immediately before sending. */
    def documents(text: List[String], admit: Option[() => F[Failure, Unit]]): F[Failure, List[List[Double]]]
  }
  enum Exit {
    case Failed(code: String)
    case Cancelled
  }
  /** The poller's fiber primitives. An error observed here includes an unclassified failure of the
    * runtime or store, not just a refusal. Only its safe code is given to a handler. */
  trait Poller[F[+_, +_]] {
    def sleep(time: FiniteDuration): F[Nothing, Unit]
    def cede: F[Nothing, Unit]
    def never: F[Nothing, Nothing]
    def onError[A](action: F[Failure, A])(report: String => F[Nothing, Unit]): F[Failure, A]
    /** One signal local to this race. Wait for the loser to cancel before finalizing a failed or
      * cancelled race, and run the finalizer masked. Do not turn cancellation into a result. */
    def race(work: F[Nothing, Unit] => F[Failure, Unit], heartbeat: F[Nothing, Boolean] => F[Failure, Nothing])(
      release: Exit => F[Nothing, Unit]): F[Failure, Unit]
    /** A failed action has no result. Used for the best-effort return and the already reported poll. */
    def result[A](action: F[Failure, A]): F[Nothing, Option[A]]
  }

  def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[Indexing[F]].from[Impl[F]]
  }

  final class Impl[F[+_, +_]: Error2](store: Store[F], provider: Documents[F], settings: Settings, clock: F[Nothing, Instant],
    events: IndexingEvent => F[Nothing, Unit], poller: Poller[F]) extends Indexing[F] {
    import settings.*

    /** Repeat a refused unit, not the surrounding operation: in particular keep the provider's answer. */
    private def unrefused[A](claim: WorkClaim, unit: F[Failure, A]): F[Failure, A] = {
      def made(repeated: Int): F[Failure, A] = unit.catchAll {
        case StorageFailure(StorageFailureClass.ConflictWithWriter, _) if repeated < repeats.limit =>
          events(IndexingEvent.UnitRepeated(store.namespace, claim.sourceId, claim.attempt, StorageFailureClass.ConflictWithWriter.code)) *>
            poller.sleep(repeats.pause) *> made(repeated + 1)
        case error => F.fail(error)
      }
      made(0)
    }

    private def process(claim: WorkClaim): F[Failure, Unit] = {
      def again[A](unit: F[Failure, A]): F[Failure, A] = unrefused(claim, unit)
      val batches = claim.chunks.zipWithIndex.grouped(batchSize).toList
      val prepare = F.traverse_(batches) { batch =>
        val first = batch.head._2
        again(store.read(_.accepted(claim, first, batch.size))).flatMap {
          case Some(_) => F.unit
          case None =>
            val admit = Option.when(store.controlsIndexing)(() => again(store.read(_.requireCurrent(claim))))
            provider.documents(batch.map(_._1.text), admit).flatMap { vectors =>
              if (vectors.size != batch.size) F.fail(RetrievalError("model-output", "embedding count mismatch"))
              else again(store.unit(_.accept(claim, first, vectors)))
            }
        }
      }
      def work(publishing: F[Nothing, Unit]): F[Failure, Unit] =
        prepare *> publishing *> again(store.unit(_.publish(claim))).void
      def heartbeat(publishing: F[Nothing, Boolean]): F[Failure, Nothing] = {
        val renew = store.unit(_.renew(claim, leaseSeconds)).catchAll {
          // A commit ends the claim before its receipt arrives. During publication the fenced write
          // decides the outcome, including a real refusal or a lost receipt. The race cancels this wait.
          case lost: RetrievalError if lost.code == "stale-claim" =>
            publishing.flatMap(started => if (started) poller.never else F.fail(lost))
          case error => F.fail(error)
        }
        (poller.sleep((leaseSeconds / 3).seconds) *> again(renew)).forever
      }
      poller.race(work, heartbeat) { exit =>
        val failure = exit match {
          case Exit.Failed(code) => code
          case Exit.Cancelled => "cancelled"
        }
        poller.result(clock.flatMap(now => again(store.unit(_.fail(claim, now))))).flatMap { requeued =>
          events(IndexingEvent.AttemptFailed(store.namespace, claim.sourceId, claim.attempt, requeued.flatten, failure))
        }
      }
    }

    def once: F[Failure, Boolean] = poller.onError(clock.flatMap(now => store.claim(leaseSeconds, now))) { code =>
      events(IndexingEvent.ClaimFailed(store.namespace, code))
    }.flatMap {
      case None => F.pure(false)
      case Some(claim) => process(claim).as(true)
    }
    def run: F[Nothing, Nothing] = poller.result(once).flatMap {
      case Some(true) => poller.cede
      case _ => poller.sleep(pollInterval)
    }.forever
  }
}
