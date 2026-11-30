package ponygirls.storage

import munit.FunSuite

final class StorageFailureSuite extends FunSuite {
  test("the classes of a store's failure have these codes and no other") {
    assertEquals(StorageFailureClass.values.toList.map(failureClass => failureClass -> failureClass.code), List(
      StorageFailureClass.OutcomeUnknown -> "outcome-unknown",
      StorageFailureClass.ConflictWithWriter -> "conflict-with-writer",
      StorageFailureClass.UnitTooLong -> "unit-too-long",
      StorageFailureClass.UnitTooLarge -> "unit-too-large"))
  }
  test("a classified failure says its class and its code and nothing of the backend's own failure; any other error has neither") {
    val origin = new java.io.IOException("synthetic backend text http://store.invalid:8123/")
    StorageFailureClass.values.foreach { failureClass =>
      val failure = StorageFailure(failureClass, Some(origin))
      assertEquals(StorageFailure.classOf(failure), Some(failureClass))
      assertEquals(StorageFailure.code(failure), Some(failureClass.code))
      assertEquals(failure.getMessage, failureClass.code)
      assert(failure.getCause eq origin)
      assertEquals(StorageFailure(failureClass, None).getCause, null)
    }
    List(origin, new RuntimeException(StorageFailure(StorageFailureClass.OutcomeUnknown, None))).foreach { other =>
      assertEquals(StorageFailure.classOf(other), None)
      assertEquals(StorageFailure.code(other), None)
    }
  }
}
