package chronicle.storage.clickhouse

import chronicle.{HeldPiecesWork, StorageFailure, StorageFailureClass}
import ponygirls.clickhouse.{ClickHouseFailure, Row}
import scala.util.control.NonFatal

private[clickhouse] object ClickHouseHeldPiecesSettlement {
  import HeldPiecesWork.Subject

  final case class Observation(head: Long, authority: Subject, entry: Option[Row]) {
    def sameAuthority(other: Observation, delta: Long): Boolean = authority == other.authority && (authority match {
      case _: Subject.Ready => true
      // An omitted/nonexistent subject does not expose a full binding. Do not equate unrelated bad states.
      case _ => other.head - head == delta
    })
  }
  final case class Intended[A](before: Observation, after: Row, answer: A)

  // Deliberately opaque to HeldPiecesProducer: it would turn an unchanged observation after an unknown
  // outcome into writer conflict. Re-throw the original only outside that engine.
  final class Unsettled(val original: Throwable) extends RuntimeException(null, original, false, false)
  def expose[A](work: => A): A = try work catch { case e: Unsettled => throw e.original }
  def uncertain(error: Throwable): Boolean = StorageFailure.classOf(error).exists(c =>
    c == StorageFailureClass.OutcomeUnknown || c == StorageFailureClass.Unavailable)
  private def rollback(error: Throwable): Boolean = error match {
    case StorageFailure(StorageFailureClass.Unavailable, _, ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, _)) => true
    case _ => false
  }
  def recover[A](error: Throwable, intended: Option[Intended[A]])(fresh: => Observation): A = {
    def unresolved(): Nothing = throw new Unsettled(error)
    val transition = intended.getOrElse(unresolved())
    val after = try fresh catch {
      case NonFatal(read) => if (read ne error) error.addSuppressed(read); unresolved()
    }
    if (transition.before.sameAuthority(after, 1L) && after.entry.contains(transition.after)) transition.answer
    else if (rollback(error) && transition.before.sameAuthority(after, 0L) && after.entry == transition.before.entry)
      throw StorageFailure(StorageFailureClass.ConflictWithWriter, None, error)
    else unresolved()
  }
}
