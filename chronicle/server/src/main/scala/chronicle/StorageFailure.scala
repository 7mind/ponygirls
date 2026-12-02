package chronicle

import ponygirls.storage.{StorageFailure as CommonFailure,StorageFailureClass as CommonClass}

/** The class of a failure of the store itself, as every storage port reports it: what the caller may assume, in words
  * that hold for any backend. The backend's adapter classifies its own failures (PostgreSQL: [[PostgresFailures]]); a
  * caller decides on the class and never on what the backend reported. "The unit" is the port operation that failed,
  * atomic as its port states. What a port refuses by its own rules (a stale claim, a conflict, a missing id) is that
  * port's result or DomainError, not a storage failure.
  *
  * '''One vocabulary with the stores' common one.''' The four classes that every storage port of the services names
  * ([[ponygirls.storage.StorageFailureClass]]: `outcome-unknown`, `conflict-with-writer`, `unit-too-long`,
  * `unit-too-large`) are four of these, each with its guarantee ([[common]], [[StorageFailureClass.of]]); the others
  * are Chronicle's own, for what its callers tell apart beyond them. A store raises a failure of a common class as a
  * [[StorageFailure]] of that class or as the common type itself ([[ponygirls.storage.StorageFailure]], which the
  * ClickHouse engine raises and its adapters pass on as it is): [[StorageFailure.classOf]] answers the same class for
  * both, and no caller tells the two apart.
  *
  * '''What PostgreSQL raises.''' Every class but [[ConflictWithWriter]] and [[UnitTooLarge]]: its adapter's classifier
  * has no failure for either ([[PostgresFailures.classify]]), because PostgreSQL makes the later of two units that
  * meet wait and bounds no unit in what it changes. Its own time bound, the statement timeout, is
  * [[DeadlineExceeded]], the class of a unit that ran too long. */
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
  /** The unit ran too long (the common `unit-too-long`): the store ended it, or an operation of it, at a time limit the
    * store enforces. PostgreSQL: a statement at its statement timeout (the configured one, or a stricter one its
    * adapter set for the unit). A store that bounds how long one unit lasts: the unit, when it had not committed
    * within that bound of its first read. Nothing took effect, and nothing of the unit will. The same unit may run in
    * time later, when the store is less loaded; one that takes as long again fails again, so work that grows belongs
    * in several units. A job's attempt is not charged (the job is held with back-off, and fails once it was held so
    * Jobs.transientBackoff.limit times in a row); a request fails as on a [[Fault]]. (A read port with a limit of its
    * own refuses with its own DomainError `deadline` instead: its adapter turns the store's limit into that
    * refusal.) */
  case DeadlineExceeded
  /** The unit waited longer than its bound for something another unit holds exclusively. Nothing took effect; the other
    * unit may still be running. A try of a job's failure record is tried again; anywhere else it is a [[Fault]]. Only a
    * store that makes units wait for each other raises it. */
  case LockTimeout
  /** A publication found an earlier attempt of its job still writing staged rows in the store: within its bound it could
    * not get the job's staging to itself. Nothing took effect. A job's attempt is not charged: the job is held with
    * back-off, by when the earlier attempt's write has ended. Only a store on which an attempt that lost its job can
    * still write what a later attempt would read raises it ([[SessionArchive]], ''Publications''). */
  case LeftoverStaging
  /** The store could not say whether the unit committed (the common `outcome-unknown`): it took effect as a whole or
    * not at all, and the caller cannot tell which. PostgreSQL: a unit bounded by its caller's deadline that was cut at
    * that deadline; if its commit had been sent it may have taken effect. The caller reads the state again, under its
    * fence, before it writes again, and repeats only what the store recognises as the same unit. A try of a job's
    * failure record is tried again; anywhere else it is a [[Fault]]. */
  case OutcomeUnknown
  /** Another writer committed first, and the store does not decide this unit against what that writer left (the
    * common `conflict-with-writer`). Nothing of the unit exists or will exist, and nothing else has to change for it
    * to succeed: the caller makes the whole unit again, from its first read, at once and a bounded number of times
    * ([[StoreUnits]]). A unit of a claimed job is made again within the attempt, which is not charged; a claim and a
    * failure record are made again likewise; a unit of a request that writes on a port the HTTP layer holds is made
    * again inside the request, and so is a browser's mutation (a token's is made once: its charge is taken inside
    * it); a start is made again. A unit that the store still refuses after the repeats is handled as one that the store
    * cannot take now: the job is held with back-off and its attempt not charged, a request is answered 503 with
    * Retry-After, a failed claim is asked again after the failure back-off, a start ends the process with the
    * class's code. A step of the maintenance is not made again: its pass ends, and the next pass runs it. Only a
    * store that cannot make the later of two units wait raises it; PostgreSQL never does. */
  case ConflictWithWriter
  /** The unit changes more than the store lets one unit change (the common `unit-too-large`). Nothing of it exists or
    * will exist. Made again as it is, it fails again: it is not made again, and its work belongs in several units. A
    * job's attempt is charged, as on a [[Fault]]; a request is answered 413 `too-large`, the answer to a request beyond
    * a size bound of the service (over the socket the error `too-large`); a start ends the process with the class's
    * code. Only a store that bounds what one unit changes raises it; PostgreSQL never does. */
  case UnitTooLarge
  /** Any other failure of the store or of its adapter: a rule of the store refused the unit, or a fault. The unit took
    * no effect, unless the failure arose after its commit, while its resources were released. Nothing suggests that a
    * repeat would end otherwise: it is not tried again, a job's attempt is charged, a request fails. */
  case Fault

  /** The class of the stores' common vocabulary that this class is; None for a class of Chronicle's own. */
  def common: Option[CommonClass] = this match {
    case OutcomeUnknown => Some(CommonClass.OutcomeUnknown)
    case ConflictWithWriter => Some(CommonClass.ConflictWithWriter)
    case DeadlineExceeded => Some(CommonClass.UnitTooLong)
    case UnitTooLarge => Some(CommonClass.UnitTooLarge)
    case Unavailable | Overloaded | Closed | LockTimeout | LeftoverStaging | Fault => None
  }
}
object StorageFailureClass {
  /** The class a failure of the stores' common vocabulary has here: each common class is one class of these, with the
    * guarantee the common vocabulary gives it. */
  def of(common: CommonClass): StorageFailureClass = common match {
    case CommonClass.OutcomeUnknown => OutcomeUnknown
    case CommonClass.ConflictWithWriter => ConflictWithWriter
    case CommonClass.UnitTooLong => DeadlineExceeded
    case CommonClass.UnitTooLarge => UnitTooLarge
  }
  /** The classes that only a second store raises: PostgreSQL's classifier answers neither for any failure
    * ([[PostgresFailures.classify]]). */
  val beyondPostgres: Set[StorageFailureClass] = Set(ConflictWithWriter,UnitTooLarge)
}
/** A failure of the store, classified at the boundary of its adapter; every failure of a storage port that is not the
  * port's own refusal is one, or a failure of the stores' common type ([[ponygirls.storage.StorageFailure]]), which a
  * caller takes for one of the same class ([[StorageFailure.classOf]]). `state` (the backend's own code of the
  * failure; PostgreSQL: the SQLSTATE) and `origin` (the backend's own failure) are for an operator's log line and for
  * the adapter that raised it: a caller decides on `failureClass` alone. */
final case class StorageFailure(failureClass: StorageFailureClass,state: Option[String],origin: Throwable) extends RuntimeException(origin.getMessage,origin)
object StorageFailure {
  /** The failure an operator's log line names: a storage failure's origin (of a failure of the common type the
    * backend's own failure it carries, else itself), any other error itself. */
  def reported(error: Throwable): Throwable = error match {
    case failure: StorageFailure => failure.origin
    case common: CommonFailure => common.origin.getOrElse(common)
    case other => other
  }
  /** The backend's code of a storage failure, for a log line; None without one and for any other error. */
  def state(error: Throwable): Option[String] = error match { case failure: StorageFailure => failure.state; case _ => None }
  /** The class of a storage failure, of this type or of the stores' common one; None for any other error. */
  def classOf(error: Throwable): Option[StorageFailureClass] = error match {
    case failure: StorageFailure => Some(failure.failureClass)
    case common: CommonFailure => Some(StorageFailureClass.of(common.failureClass))
    case _ => None
  }
  /** The fixed code of a storage failure whose class is one of the stores' common vocabulary, for a log line and a
    * start's failure line; None for a class of Chronicle's own and for any other error. */
  def code(error: Throwable): Option[String] = classOf(error).flatMap(_.common).map(_.code)
}
