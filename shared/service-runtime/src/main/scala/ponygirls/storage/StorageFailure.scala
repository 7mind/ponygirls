package ponygirls.storage

/** The class of a failure of a store itself, as every storage port reports it whatever keeps the store: what the caller
  * may assume of the unit of work that failed (of the operation, where a port is made of single operations). The
  * backend's adapter classifies its own failures; a caller decides on the class, never on what the backend reported.
  * `code` is the class's fixed text, fit for a log line and for a comparison.
  *
  * Not a storage failure: what a port refuses by its own rules (a revision conflict, a stale claim, an argument outside
  * its bounds), and what the caller's own work throws inside a unit. What a refusal leaves is the port's to state (a
  * refused write may be recorded); a unit whose work threw never commits, and nothing of it exists.
  *
  * A failure of a store that carries no class (a backend that does not classify: the PostgreSQL adapters fail with the
  * JDBC runtime's own failures) is to be taken as [[OutcomeUnknown]], unless its port says more of it. */
enum StorageFailureClass(val code: String) {
  /** The store could not say whether the unit committed. It took effect as a whole or not at all, and the caller cannot
    * tell which: a read made right after the failure may still precede the unit's effect. The caller repeats only what
    * the store recognises as the same unit (a request id, a fence, a write that is the same when made twice), and never
    * as a new one. */
  case OutcomeUnknown extends StorageFailureClass("outcome-unknown")
  /** Another writer committed first, and the store does not decide this unit against what that writer left. Nothing of
    * this unit exists or will exist. The caller may run the whole unit again, from its first read: nothing else has to
    * change for it to succeed. */
  case ConflictWithWriter extends StorageFailureClass("conflict-with-writer")
  /** The unit lasted longer than the store lets one unit last. Nothing of it exists or will exist. Run again as it is,
    * taking as long, it fails again: its work belongs in shorter units. */
  case UnitTooLong extends StorageFailureClass("unit-too-long")
  /** The unit changes more than the store lets one unit change. Nothing of it exists or will exist. Run again as it is,
    * it fails again: its work belongs in several units. */
  case UnitTooLarge extends StorageFailureClass("unit-too-large")
}

/** A failure of a store itself, classified at the boundary of its adapter. Its message is the class's code and nothing
  * else. `origin`: the backend's own failure when there is one, for an operator's log; a caller decides on
  * `failureClass` alone. */
final case class StorageFailure(failureClass: StorageFailureClass, origin: Option[Throwable]) extends RuntimeException(failureClass.code, origin.orNull)
object StorageFailure {
  /** The class of a classified failure of a store; None for any other error. */
  def classOf(error: Throwable): Option[StorageFailureClass] = error match {
    case failure: StorageFailure => Some(failure.failureClass)
    case _ => None
  }
  /** The fixed code of a classified failure of a store, for a log line; None for any other error. */
  def code(error: Throwable): Option[String] = classOf(error).map(_.code)
}
