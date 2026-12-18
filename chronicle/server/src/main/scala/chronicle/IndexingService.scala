package chronicle

import izumi.functional.bio.SyncSafe2
import java.time.Instant
import java.util.UUID
import scala.concurrent.duration.{Deadline,FiniteDuration}
import scala.util.control.NoStackTrace

/** A worker owns one loop per lane. Only a fatal domain error escapes a claim's attempt;
  * failures contained by a lane have been handled before it can make its next claim. */
private[chronicle] trait IndexingService[F[+_,+_]] {
  def once: F[DomainError,Boolean]
  def onceObserved: F[DomainError,Option[Worker.Attempt]]
  def onceInLane(lane: ClaimLane): F[DomainError,Boolean]
  def step(index: Int,pause: Worker.LanePause): F[DomainError,FiniteDuration]
  def lane(index: Int): F[DomainError,Nothing]
  def run: F[DomainError,Nothing]
}

private[chronicle] object IndexingService {
  /** Keep an unclassified fault for reporting, never as a provider or storage refusal. It has no
    * retry class, code, HTTP status or safe detail. The original leaves the model dispatch guard
    * unchanged, so the model's marks see the actual reason the call failed. */
  final class WorkerFault(val original: Throwable) extends RuntimeException with NoStackTrace
  type Cause = DomainError | StorageFailure | ponygirls.storage.StorageFailure | Worker.AnnotationExhausted | WorkerFault
  /** A failure at a stage; `reservation` is the authorization the annotation call used. This is a
    * value inside the worker. A guard may also have to stop the Cats model client with this error. */
  final case class StagedFailure(stage: IndexingStage,error: Cause,reservation: Option[Int]=None) extends RuntimeException
  type Failure = Cause | StagedFailure

  /** One blocking operation of the selected worker archive, or a read through a claimed message
    * source. A synchronous publication (including its replay callbacks) is one such operation.
    * The message-fetch scope owns the large-decode dispatcher for this attempt alone. */
  trait Archive[F[+_,+_]] {
    def apply[A](operation: SessionArchive => A): F[Cause,A]
    def read[A](source: => A): F[Cause,A]
    def fetching(use: MessageFetch => F[Failure,Unit]): F[Failure,Unit]
  }

  /** Dispatch stays inside the model client's guard, after it has admission and its credential.
    * The callback is not an authorization to be performed while constructing the request. */
  trait Models[F[+_,+_]] {
    def onHold: F[DomainError,Boolean]
    def annotate(owner: String,window: ProblemPassages.Window,previous: Option[ProblemPassages.Carry],authorize: F[Failure,Unit]): F[Failure,ProblemPassages.Decision]
    def documents(owner: String,text: List[String],authorize: F[Cause,Unit]): F[Cause,List[List[Double]]]
    def tailRequestFits(window: ProblemPassages.Window,covered: Int,previous: Option[ProblemPassages.Carry]): Boolean
  }

  /** The process's model permits; the worker, not the semaphore implementation, chooses the scopes. */
  trait Admission[F[+_,+_]] {
    def session[A](use: => F[DomainError,A]): F[DomainError,A]
    def tryLarge[A](use: Boolean => F[DomainError,A]): F[DomainError,A]
    def ownLarge[A](use: F[DomainError,A]): F[DomainError,A]
  }

  /** Primitives supplied by the serving runtime. The deadline must use the same monotonic time base
    * as the archive's fenced writes. A race cancels and joins its loser; a failed lane cancels its
    * siblings. `contained` preserves the old worker-fault boundaries (including an unexpected fault
    * during a stage or a record); not cancellation, nor a handler on the lane or server as a whole. */
  trait Runtime[F[+_,+_]] extends SyncSafe2[F] {
    def deadline: F[Nothing,Deadline]
    def wall: F[Nothing,Instant]
    def chainId: F[Nothing,UUID]
    def sleep(delay: FiniteDuration): F[Nothing,Unit]
    def timed[E,A](work: F[E,A]): F[E,(FiniteDuration,A)]
    def contained[E,A](work: => F[E,A]): F[E | Cause,A]
    def race(work: F[Failure,Unit],renew: F[Cause,Nothing]): F[Failure,Unit]
    def parallel(lanes: List[F[DomainError,Nothing]]): F[DomainError,Nothing]
  }
}
