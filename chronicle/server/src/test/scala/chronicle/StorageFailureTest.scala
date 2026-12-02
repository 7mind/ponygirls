package chronicle

import ponygirls.storage.{StorageFailure as CommonFailure,StorageFailureClass as CommonClass}
import StorageFailureClass.*

/** The storage failures' one vocabulary, without a store: which class of Chronicle's each class of the stores' common
  * vocabulary is, and that a failure of the common type is to every caller a failure of that class. Which failure of
  * PostgreSQL is of which class is PostgresFailuresTest's; what the callers do for each class is
  * StoreFailureContract's. */
final class StorageFailureTest extends munit.FunSuite {
  test("each class of the stores' common vocabulary is one class here, and no two are the same") {
    assertEquals(CommonClass.values.toList.map(common => common.code -> StorageFailureClass.of(common)),
      List("outcome-unknown" -> OutcomeUnknown,"conflict-with-writer" -> ConflictWithWriter,"unit-too-long" -> DeadlineExceeded,"unit-too-large" -> UnitTooLarge))
    CommonClass.values.foreach(common => assertEquals(StorageFailureClass.of(common).common,Some(common)))
    assertEquals(StorageFailureClass.values.toList.filter(_.common.isEmpty),List(Unavailable,Overloaded,Closed,LockTimeout,LeftoverStaging,Fault))
  }
  test("a failure of the common type is a storage failure of its class: the class, the reported failure, no state, the class's code") {
    val backend=new java.io.IOException("synthetic: what the backend reported")
    CommonClass.values.foreach { common =>
      val bare=CommonFailure(common,None); val carrying=CommonFailure(common,Some(backend))
      assertEquals(StorageFailure.classOf(bare),Some(StorageFailureClass.of(common)))
      assertEquals(StorageFailure.classOf(carrying),Some(StorageFailureClass.of(common)))
      assert(StorageFailure.reported(bare) eq bare); assert(StorageFailure.reported(carrying) eq backend)
      assertEquals((StorageFailure.state(bare),StorageFailure.state(carrying)),(None,None))
      assertEquals((StorageFailure.code(bare),StorageFailure.code(carrying)),(Some(common.code),Some(common.code)))
    }
  }
  test("a failure an adapter classified names a common code exactly when its class is a common one") {
    StorageFailureClass.values.foreach { failureClass =>
      val failure=StorageFailure(failureClass,Some("synthetic"),new java.io.IOException("synthetic"))
      assertEquals(StorageFailure.code(failure),failureClass.common.map(_.code),failureClass.toString)
    }
    assertEquals(StorageFailure.code(new IllegalStateException("synthetic")),None)
    assertEquals(StorageFailure.code(DomainError("unavailable","synthetic")),None)
  }
}
