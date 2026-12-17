package blabber.application

import blabber.domain.{CallerStanding, Fault, Limits, Message, Room}
import blabber.storage.{ChatReads, ChatTransaction, Pending, SessionPull, TransferRefused}
import java.time.Instant
import ponygirls.retrieval.RetrievalError
import ponygirls.storage.StorageFailure
import scala.concurrent.duration.FiniteDuration

/** The refusals of a chat unit, including an index projection in the same commit and a retired store. Other
  * failures (including unclassified commit failures) remain defects, not decisions for the service to retry. */
type ChatFailure = Fault | StorageFailure | TransferRefused | RetrievalError

final case class ChatSettings(limits: Limits, presenceWindow: FiniteDuration, defaultRetentionDays: Int, othersDirectAllowed: Boolean,
  limiterCapacity: Int, sweepInterval: FiniteDuration)

/** Each callback runs synchronously inside one store unit. A Left (or a failed standing check) must abort that
  * unit before it is lifted. Pulls keep their own acknowledgement protocol; the background admission is only for
  * live hints and retention. */
trait ChatUnits[F[+_, +_]] {
  def transaction[A](work: ChatTransaction => Either[Fault, A]): F[ChatFailure, A]
  def read[A](work: ChatReads => Either[Fault, A]): F[ChatFailure, A]
  def pull(request: SessionPull, judge: CallerStanding => Unit): F[ChatFailure, Option[Pending]]
  def backgroundRead[A](work: ChatReads => Either[Fault, A]): F[ChatFailure, A]
  def backgroundTransaction[A](work: ChatTransaction => Either[Fault, A]): F[ChatFailure, A]
}

/** Synchronous, in the unit that stores the message. */
trait ChatProjection {
  def stored(transaction: ChatTransaction, room: Room, message: Message): Unit
}

/** The count and the snapshot of a leaving participant's count belong under the room lock. Only after the unit
  * ends can the caller return a charge or drop the snapshot; pruning is independent of the store. */
trait PostCounts[F[+_, +_]] {
  def admit(participant: Long, requestId: String, body: String, now: Instant): PostLimiter.Admission
  def held(participant: Long): PostLimiter.Held
  def refund(charge: PostLimiter.Charge): F[Nothing, Unit]
  def forget(held: Vector[PostLimiter.Held]): F[Nothing, Unit]
  def prune(now: Instant): F[Nothing, Unit]
}

/** A write's cancellation mask and its failure finalizer. None means a defect, still propagated to the caller. */
trait CommitScope[F[+_, +_]] {
  def uninterrupted[A](write: => F[ChatFailure, A]): F[ChatFailure, A]
  def onFailure[A](work: F[ChatFailure, A])(cleanup: Option[ChatFailure] => F[Nothing, Unit]): F[ChatFailure, A]
}

trait ChatClock[F[+_, +_]] {
  def now: F[Nothing, Instant]
  def sleep(duration: FiniteDuration): F[Nothing, Unit]
}

trait ChatNotices[F[+_, +_]] {
  def report(line: String): F[Nothing, Unit]
}

enum Wake { case Committed, Expired }

/** Arm before each read. The wait sees the first publish after arming or the subscription's one deadline. */
trait PullSubscription[F[+_, +_]] {
  def arm: F[Nothing, F[Nothing, Wake]]
}
trait PullSignals[F[+_, +_]] {
  def publish(room: String): F[Nothing, Unit]
  /** Owns both the subscriber and its timer until `use` returns, fails or is cancelled. */
  def waiting[A](room: String, deadline: F[Nothing, Unit])(use: PullSubscription[F] => F[ChatFailure, A]): F[ChatFailure, A]
}
