package chronicle

import ponygirls.runtime.{JdbcFailure,JdbcTransient,RuntimeFailure}
import StorageFailureClass.*

/** The classifier of the PostgreSQL adapters, without a store: the class of every failure of the JDBC runtime, and that
  * the decisions the worker and the HTTP layer make on the class are the ones they made on the runtime's failures before
  * the storage vocabulary (the `was...` rules below are those, as they were written in Worker and Http). */
final class PostgresFailuresTest extends munit.FunSuite {
  private val leftover=PostgresFailures.leftover()
  /** Every code the runtime gives a JdbcFailure, with every kind of SQLSTATE the rules tell apart and some they do not;
    * this adapter's leftover-staging in the one form it is raised; every RuntimeFailure code. */
  private val codes=List("connection-unavailable","deadline-expired","database-unavailable","database-close-failed","database-rollback-failed","deadline-unsupported","database-wait-timeout")
  private val states: List[Option[String]] = None::List("08000","08001","08003","08006","08P01","57P01","57P02","57P03","53300","57014","55P03",
    "23505","23514","28000","40001","40P01","42501","53000","57000","58030","P0001","XX000").map(Some(_))
  private val jdbc: List[JdbcFailure] = leftover::(for(code <- codes; state <- states) yield JdbcFailure(code,state))
  private val runtime=List("admission-full","admission-timeout","admission-interrupted","runtime-closed","pool-already-open","credential-file","jdbc-config","migration-history-mismatch").map(RuntimeFailure(_))
  private val failures: List[JdbcFailure | RuntimeFailure] = jdbc:::runtime

  private def wasTransient(error: Throwable): Boolean = JdbcTransient.job(error) || (error match {
    case JdbcFailure("leftover-staging",_) => true
    case _ => false
  })
  private def wasRecordRetried(error: Throwable): Boolean = JdbcTransient.job(error) || JdbcTransient.deadline(error) || (error match {
    case JdbcFailure(_,Some("55P03")) => true
    case _ => false
  })
  private def wasUnavailableOverHttp(error: Throwable): Boolean = error match {
    case RuntimeFailure("admission-full" | "admission-timeout" | "runtime-closed") => true
    case JdbcFailure("connection-unavailable",_) => true
    case JdbcFailure(_,Some(state)) => state.startsWith("08") || Set("57P01","57P02","57P03").contains(state)
    case _ => false
  }
  private def named(error: Throwable): String = error match {
    case JdbcFailure(code,state) => s"JdbcFailure($code,${state.getOrElse("none")})"
    case other => other.toString
  }

  test("the class of each failure of the runtime") {
    val expected=List[(JdbcFailure | RuntimeFailure,StorageFailureClass)](
      RuntimeFailure("admission-full") -> Unavailable,
      RuntimeFailure("admission-timeout") -> Unavailable,
      RuntimeFailure("runtime-closed") -> Closed,
      RuntimeFailure("admission-interrupted") -> Fault,
      JdbcFailure("connection-unavailable",None) -> Unavailable,
      JdbcFailure("connection-unavailable",Some("28000")) -> Unavailable,
      JdbcFailure("connection-unavailable",Some("53300")) -> Unavailable,
      JdbcFailure("connection-unavailable",Some("57014")) -> Unavailable,
      JdbcFailure("database-unavailable",Some("08006")) -> Unavailable,
      JdbcFailure("database-unavailable",Some("08001")) -> Unavailable,
      JdbcFailure("database-unavailable",Some("57P01")) -> Unavailable,
      JdbcFailure("database-unavailable",Some("57P02")) -> Unavailable,
      JdbcFailure("database-unavailable",Some("57P03")) -> Unavailable,
      JdbcFailure("database-close-failed",Some("08003")) -> Unavailable,
      JdbcFailure("deadline-expired",Some("08006")) -> Unavailable,
      JdbcFailure("database-unavailable",Some("53300")) -> Overloaded,
      JdbcFailure("database-unavailable",Some("57014")) -> DeadlineExceeded,
      JdbcFailure("database-unavailable",Some("55P03")) -> LockTimeout,
      leftover -> LeftoverStaging,
      JdbcFailure("deadline-expired",None) -> OutcomeUnknown,
      JdbcFailure("database-unavailable",None) -> Fault,
      JdbcFailure("database-unavailable",Some("23505")) -> Fault,
      JdbcFailure("database-unavailable",Some("40001")) -> Fault,
      JdbcFailure("database-unavailable",Some("P0001")) -> Fault,
      JdbcFailure("database-close-failed",None) -> Fault,
      JdbcFailure("deadline-unsupported",None) -> Fault)
    expected.foreach((error,failureClass) => assertEquals(PostgresFailures.classify(error),failureClass,named(error)))
    assertEquals(leftover,JdbcFailure("leftover-staging",Some("55P03")))
    // PostgreSQL raises every class but the two that only a second store raises: no failure of the runtime is of either.
    assertEquals(failures.map(PostgresFailures.classify).toSet,StorageFailureClass.values.toSet--StorageFailureClass.beyondPostgres,"every class has a failure of the runtime, but the two that only a second store raises")
    assertEquals(StorageFailureClass.beyondPostgres,Set(ConflictWithWriter,UnitTooLarge))
  }
  test("no line of the worker names a storage code for a failure of the runtime: the lines of every failure PostgreSQL raises are logged as they were, and only a second store's failures have the field") {
    failures.foreach(error => assertEquals(Worker.storageCode(PostgresFailures.failure(error)),None,named(error)))
    // What only a second store raises has one: the stores' common type, and the two classes PostgreSQL never raises as an adapter classifies them.
    ponygirls.storage.StorageFailureClass.values.foreach(common => assertEquals(Worker.storageCode(ponygirls.storage.StorageFailure(common,None)),Some(common.code)))
    StorageFailureClass.values.foreach { failureClass =>
      val classified=StorageFailure(failureClass,None,new IllegalStateException("synthetic"))
      assertEquals(Worker.storageCode(classified),Option.when(StorageFailureClass.beyondPostgres(failureClass))(failureClass.common.get.code),failureClass.toString)
    }
    assertEquals((Worker.storageCode(new IllegalStateException("synthetic")),Worker.storageCode(DomainError("model-timeout","synthetic"))),(None,None))
  }
  test("a job's attempt is not charged for exactly the failures that were transient before the vocabulary") {
    assertEquals(Worker.transientClasses,Set(Unavailable,Overloaded,DeadlineExceeded,LeftoverStaging))
    failures.foreach(error => assertEquals(Worker.transientClasses(PostgresFailures.classify(error)),wasTransient(error),named(error)))
  }
  test("a failure record's try is made again after exactly the failures it was made again after before the vocabulary") {
    assertEquals(Worker.recordRetriedClasses,Set(Unavailable,Overloaded,DeadlineExceeded,LeftoverStaging,LockTimeout,OutcomeUnknown))
    failures.foreach(error => assertEquals(Worker.recordRetriedClasses(PostgresFailures.classify(error)),wasRecordRetried(error),named(error)))
  }
  test("HTTP answers 503 with Retry-After for exactly the failures it answered so before the vocabulary") {
    assertEquals(Http.unavailableClasses,Set(Unavailable,Closed))
    failures.foreach(error => assertEquals(Http.databaseUnavailable(PostgresFailures.failure(error)),wasUnavailableOverHttp(error),named(error)))
    // What no storage port raises is not the store's unavailability, whatever it is.
    failures.foreach(error => assert(!Http.databaseUnavailable(error),named(error)))
    assert(!Http.databaseUnavailable(DomainError("unavailable","synthetic")))
  }
  test("a storage failure keeps the runtime's failure for the log lines: its class and stack as its origin, its SQLSTATE as its state") {
    failures.foreach { error =>
      val failure=PostgresFailures.failure(error)
      assert(StorageFailure.reported(failure) eq error,named(error))
      assert(failure.getCause eq error,named(error))
      assertEquals(failure.getMessage,error.getMessage,named(error))
      assertEquals(StorageFailure.state(failure),error match { case JdbcFailure(_,state) => state; case _ => None },named(error))
      assertEquals(StorageFailure.classOf(failure),Some(PostgresFailures.classify(error)),named(error))
    }
    val other=new IllegalStateException("synthetic")
    assert(StorageFailure.reported(other) eq other); assertEquals(StorageFailure.state(other),None); assertEquals(StorageFailure.classOf(other),None)
    // A JDBC failure that reached a caller without the boundary is no storage failure to it: no class and no state.
    assertEquals(StorageFailure.classOf(JdbcFailure("database-unavailable",Some("08006"))),None)
    assertEquals(StorageFailure.state(new java.sql.SQLException("synthetic","57014")),None)
  }
  test("the boundary classifies the JDBC failures and the admissions' failures of a unit and passes everything else as it is") {
    assertEquals(PostgresFailures.boundary(7),7)
    jdbc.foreach(error => assertEquals(intercept[StorageFailure](PostgresFailures.boundary(throw error)),PostgresFailures.failure(error),named(error)))
    List("admission-full","admission-timeout","admission-interrupted","runtime-closed").map(RuntimeFailure(_)).foreach { error =>
      assertEquals(intercept[StorageFailure](PostgresFailures.boundary(throw error)),PostgresFailures.failure(error),named(error))
    }
    // An error the unit's callback raised itself: a refusal, a credential file it could not read, a failure of a unit inside it.
    val inner=PostgresFailures.failure(JdbcFailure("database-unavailable",Some("57014")))
    List[Throwable](DomainError("stale-claim","synthetic"),RuntimeFailure("credential-file"),RuntimeFailure("migration-history-mismatch"),new IllegalStateException("synthetic"),inner).foreach { error =>
      val raised=try { PostgresFailures.boundary(throw error); fail("the unit raised") } catch { case caught: Throwable => caught }
      assert(raised eq error,error.toString)
    }
  }
  test("the adapters' own predicates read the SQLSTATE of the driver's failure inside a unit and of a unit's failure around it") {
    val cancelled=new java.sql.SQLException("canceling statement due to statement timeout","57014")
    assert(PostgresFailures.statementCancelled(cancelled))
    assert(!PostgresFailures.statementCancelled(new java.sql.SQLException("synthetic","55P03")))
    assert(!PostgresFailures.statementCancelled(new java.sql.SQLException("synthetic")))
    assert(!PostgresFailures.statementCancelled(DomainError("deadline","synthetic")))
    failures.foreach { error =>
      val failure=PostgresFailures.failure(error)
      val state=error match { case JdbcFailure(_,state) => state; case _ => None }
      // Before the vocabulary the adapters matched the unit's failure as a java.sql.SQLException with this SQLSTATE.
      assertEquals(PostgresFailures.statementCancelled(failure),state.contains("57014"),named(error))
      assertEquals(PostgresFailures.jdbc(failure),error.isInstanceOf[java.sql.SQLException],named(error))
    }
    assert(PostgresFailures.jdbc(cancelled)); assert(!PostgresFailures.jdbc(DomainError("stale-claim","synthetic")))
    assert(PostgresFailures.lockTimeout(new java.sql.SQLException("synthetic","55P03"))); assert(!PostgresFailures.lockTimeout(cancelled))
    assert(!PostgresFailures.lockTimeout(new java.sql.SQLException("synthetic")))
    val unique=new java.sql.SQLException("synthetic","23505")
    assert(PostgresFailures.uniqueViolation(unique)); assert(!PostgresFailures.uniqueViolation(cancelled)); assert(!PostgresFailures.uniqueViolation(new java.sql.SQLException("synthetic")))
    // A batch reports the statement that failed as a next exception; a wrapper as its cause.
    val batch=new java.sql.BatchUpdateException("synthetic batch",Array.emptyIntArray); batch.setNextException(unique)
    assert(PostgresFailures.uniqueViolationWithin(unique)); assert(PostgresFailures.uniqueViolationWithin(batch))
    assert(PostgresFailures.uniqueViolationWithin(new RuntimeException("synthetic",batch)))
    assert(PostgresFailures.uniqueViolationWithin(new java.sql.SQLException("synthetic","XX000",unique)))
    assert(!PostgresFailures.uniqueViolationWithin(cancelled)); assert(!PostgresFailures.uniqueViolationWithin(new RuntimeException("synthetic")))
  }
}
