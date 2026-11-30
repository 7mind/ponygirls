package chronicle

import java.sql.SQLException
import ponygirls.runtime.{JdbcFailure,RuntimeFailure}

/** PostgreSQL's failures as the storage ports report them: the one place that reads the JDBC runtime's failure codes
  * and SQLSTATEs. [[boundary]] is every transaction method of [[Database]], through which each statement of the
  * PostgreSQL adapters runs once: what leaves it is the unit's result, an error its callback raised itself (a DomainError,
  * an AccountFailure, a StorageFailure of a unit inside it) or a [[StorageFailure]] classified here. The predicates
  * below are for the adapters' own SQL, inside a unit or around one. */
object PostgresFailures {
  /** The runtime's codes: a connection the pool could not supply by its deadline, and a try of `transactionWithin`
    * refused past its deadline or cut by its watch. */
  private val connectionUnavailable = "connection-unavailable"
  private val deadlineExpired = "deadline-expired"
  /** The admissions' codes (the runtime's, and the publication gate's of [[Database]]): full or timed out, a wait its
    * thread's interruption ended, a closing runtime. A RuntimeFailure of another code is not an admission's. */
  private val admissionBusy = Set("admission-full","admission-timeout")
  private val admissionInterrupted = "admission-interrupted"
  private val runtimeClosed = "runtime-closed"
  private val admissions = admissionBusy++Set(admissionInterrupted,runtimeClosed)
  /** PostgreSQL cannot serve the session: a connection failure (class 08), or the server shutting down or starting up
    * (57P01 admin shutdown, 57P02 crash shutdown, 57P03 cannot connect now). */
  private def disconnected(state: String): Boolean = state.startsWith("08") || Set("57P01","57P02","57P03").contains(state)
  /** No free connection slot. */
  private val tooManyConnections = "53300"
  /** A cancelled statement: only statement timeouts cancel statements here. */
  private val queryCanceled = "57014"
  private val lockNotAvailable = "55P03"
  private val uniqueViolationState = "23505"
  /** P0's lock timeout on [[PostgresArchive.stagingLock]]: an earlier attempt's staging transaction still runs. */
  private val leftoverStaging = "leftover-staging"

  /** The class of a failure of the runtime. A state that says PostgreSQL cannot serve the session, has no slot or
    * cancelled a statement decides before the code does (a deadline's try that the driver reports as a lost connection is
    * Unavailable, as it was a job's transient failure before the classes); the codes of this adapter's leftover and of a
    * deadline's try decide before a lock timeout's state. */
  def classify(error: JdbcFailure | RuntimeFailure): StorageFailureClass = error match {
    case RuntimeFailure(code) if admissionBusy(code) => StorageFailureClass.Unavailable
    case RuntimeFailure(`runtimeClosed`) => StorageFailureClass.Closed
    case RuntimeFailure(_) => StorageFailureClass.Fault
    case JdbcFailure(`connectionUnavailable`,_) => StorageFailureClass.Unavailable
    case JdbcFailure(_,Some(state)) if disconnected(state) => StorageFailureClass.Unavailable
    case JdbcFailure(_,Some(`tooManyConnections`)) => StorageFailureClass.Overloaded
    case JdbcFailure(_,Some(`queryCanceled`)) => StorageFailureClass.DeadlineExceeded
    case JdbcFailure(`leftoverStaging`,_) => StorageFailureClass.LeftoverStaging
    case JdbcFailure(`deadlineExpired`,_) => StorageFailureClass.OutcomeUnknown
    case JdbcFailure(_,Some(`lockNotAvailable`)) => StorageFailureClass.LockTimeout
    case JdbcFailure(_,_) => StorageFailureClass.Fault
  }
  /** The storage failure of a failure of the runtime: its class, its SQLSTATE if it has one, and itself. */
  def failure(error: JdbcFailure | RuntimeFailure): StorageFailure = error match {
    case jdbc: JdbcFailure => StorageFailure(classify(jdbc),jdbc.sqlState,jdbc)
    case runtime: RuntimeFailure => StorageFailure(classify(runtime),None,runtime)
  }
  /** One unit of the PostgreSQL adapters: a JDBC failure (the runtime sanitizes every SQLException of a unit to one) and
    * an admission's failure leave it classified; anything else passes as it is. */
  def boundary[A](unit: => A): A = try unit catch {
    case error: JdbcFailure => throw failure(error)
    case error: RuntimeFailure if admissions(error.code) => throw failure(error)
  }
  /** P0's refusal while an earlier attempt's staging transaction still holds the job's staging lock. */
  def leftover(): JdbcFailure = JdbcFailure(leftoverStaging,Some(lockNotAvailable))

  private def state(error: Throwable): Option[String] = StorageFailure.reported(error) match {
    case sql: SQLException => Option(sql.getSQLState)
    case _ => None
  }
  /** A JDBC failure, the driver's inside a unit or a unit's own: not an admission's, nor an error a callback raised. */
  def jdbc(error: Throwable): Boolean = StorageFailure.reported(error).isInstanceOf[SQLException]
  /** A statement that PostgreSQL cancelled at its statement timeout, inside a unit or as the unit's failure. */
  def statementCancelled(error: Throwable): Boolean = state(error).contains(queryCanceled)
  /** A lock wait that ran out, inside a unit. */
  def lockTimeout(error: SQLException): Boolean = error.getSQLState==lockNotAvailable
  /** A unique violation of the statement that raised `error`, inside a unit. */
  def uniqueViolation(error: SQLException): Boolean = error.getSQLState==uniqueViolationState
  /** A unique violation anywhere in what `error` carries: a batch reports its statements' failures as next exceptions
    * and causes. */
  def uniqueViolationWithin(error: Throwable): Boolean = error match {
    case sql: SQLException => uniqueViolation(sql) || Option(sql.getNextException).exists(uniqueViolationWithin) || Option(sql.getCause).exists(uniqueViolationWithin)
    case other => Option(other.getCause).exists(uniqueViolationWithin)
  }
}
