package chronicle

/** The class of a failure of the store itself, as every storage port reports it: what the caller may assume, in words
  * that hold for any backend. The backend's adapter classifies its own failures (PostgreSQL: [[PostgresFailures]]); a
  * caller decides on the class and never on what the backend reported. "The unit" is the port operation that failed,
  * atomic as its port states. What a port refuses by its own rules (a stale claim, a conflict, a missing id) is that
  * port's result or DomainError, not a storage failure. */
enum StorageFailureClass {
  /** The store cannot take the unit now and may take it later with no change on our side: it could not be reached, the
    * connection to it was lost, or this process's admission to it was full or timed out. Nothing of the unit took effect,
    * unless it was cut while it committed, which the caller cannot tell: a repeat must be one the store recognises (a
    * fence, a request id). It may be tried again later. A job's attempt is not charged (the job is held with back-off); a
    * request is answered 503 with Retry-After. */
  case Unavailable
  /** The store refused the unit because the store itself was out of capacity, on a session it had accepted. Nothing
    * took effect; it may be tried again later. A job's attempt is not charged; a request fails as on a [[Fault]]. */
  case Overloaded
  /** This process's access to the store is closing: the unit was not started, and this process starts no other. Nothing
    * took effect. A request is answered 503 with Retry-After (the next process serves it); a job's attempt handles it as
    * a [[Fault]], whose record is refused the same way, so the job keeps its lease. */
  case Closed
  /** The store ended an operation of the unit at the time limit the store enforces on it (the configured one, or a
    * stricter one its adapter set for the unit). Nothing took effect; the same unit may run in time later. A job's attempt
    * is not charged; a request fails as on a [[Fault]]. (A read port with a limit of its own refuses with its own
    * DomainError `deadline` instead: its adapter turns the store's limit into that refusal.) */
  case DeadlineExceeded
  /** The unit waited longer than its bound for something another unit holds exclusively. Nothing took effect; the other
    * unit may still be running. A try of a job's failure record is tried again; anywhere else it is a [[Fault]]. */
  case LockTimeout
  /** A publication found an earlier attempt of its job still writing staged rows in the store: within its bound it could
    * not get the job's staging to itself. Nothing took effect. A job's attempt is not charged: the job is held with
    * back-off, by when the earlier attempt's write has ended. */
  case LeftoverStaging
  /** A unit bounded by its caller's deadline was cut at that deadline. If its commit had been sent it may have taken
    * effect: the caller reads the state again, under its fence, before it writes again. A try of a job's failure record is
    * tried again; anywhere else it is a [[Fault]]. */
  case OutcomeUnknown
  /** Any other failure of the store or of its adapter: a rule of the store refused the unit, or a fault. The unit took
    * no effect, unless the failure arose after its commit, while its resources were released. Nothing suggests that a
    * repeat would end otherwise: it is not tried again, a job's attempt is charged, a request fails. */
  case Fault
}
/** A failure of the store, classified at the boundary of its adapter; every failure of a storage port that is not the
  * port's own refusal is one. `state` (the backend's own code of the failure; PostgreSQL: the SQLSTATE) and `origin` (the
  * backend's own failure) are for an operator's log line and for the adapter that raised it: a caller decides on
  * `failureClass` alone. */
final case class StorageFailure(failureClass: StorageFailureClass,state: Option[String],origin: Throwable) extends RuntimeException(origin.getMessage,origin)
object StorageFailure {
  /** The failure an operator's log line names: a storage failure's origin, any other error itself. */
  def reported(error: Throwable): Throwable = error match { case failure: StorageFailure => failure.origin; case other => other }
  /** The backend's code of a storage failure, for a log line; None without one and for any other error. */
  def state(error: Throwable): Option[String] = error match { case failure: StorageFailure => failure.state; case _ => None }
  /** The class of a storage failure; None for any other error. */
  def classOf(error: Throwable): Option[StorageFailureClass] = error match { case failure: StorageFailure => Some(failure.failureClass); case _ => None }
}
