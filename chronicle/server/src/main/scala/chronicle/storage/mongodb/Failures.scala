package chronicle.storage.mongodb

import chronicle.{StorageFailure, StorageFailureClass}
import ponygirls.mongodb.MongoFailure
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.{StorageFailure as CommonFailure, StorageFailureClass as CommonClass}

/** How the store's failures reach a caller of Chronicle's ports, which decides on the class of a
  * `chronicle.StorageFailure` and never on what a backend reported:
  *
  * | The store's failure | Here |
  * |---|---|
  * | `store-unavailable`, `admission-full`, `admission-timeout` | `Unavailable` |
  * | `runtime-closed` | `Closed` |
  * | `outcome-unknown` | `OutcomeUnknown` |
  * | `unit-too-long` | `DeadlineExceeded` |
  * | `conflict-with-writer`, `unit-too-large` | passed on as the store raised them, `ponygirls.storage.StorageFailure`: to every caller a failure of Chronicle's class `ConflictWithWriter` or `UnitTooLarge`, which `chronicle.StorageFailure.classOf` answers for the common type |
  * | `store-fault`, `store-layout`, `stored-row` | `Fault` |
  *
  * The state of a classified failure is the store's fixed code, and its origin the store's failure. What a unit's
  * work threw (a `DomainError`, a storage failure of the adapter's own) is passed on as it is. */
private[mongodb] object Failures {
  private def classified(failureClass: StorageFailureClass, code: String, origin: Throwable): StorageFailure = StorageFailure(failureClass, Some(code), origin)
  def ofStore(error: Throwable): Throwable = error match {
    case failure: CommonFailure => failure.failureClass match {
      case CommonClass.OutcomeUnknown => classified(StorageFailureClass.OutcomeUnknown, failure.failureClass.code, failure)
      case CommonClass.UnitTooLong => classified(StorageFailureClass.DeadlineExceeded, failure.failureClass.code, failure)
      case CommonClass.ConflictWithWriter | CommonClass.UnitTooLarge => failure
    }
    case failure: MongoFailure => failure.kind match {
      case MongoFailure.Kind.Unavailable => classified(StorageFailureClass.Unavailable, failure.code, failure)
      case MongoFailure.Kind.Fault | MongoFailure.Kind.Layout | MongoFailure.Kind.StoredRow => classified(StorageFailureClass.Fault, failure.code, failure)
    }
    case failure: RuntimeFailure if failure.code == Closed => classified(StorageFailureClass.Closed, failure.code, failure)
    case failure: RuntimeFailure if Admission(failure.code) => classified(StorageFailureClass.Unavailable, failure.code, failure)
    case other => other
  }
  /** The runtime's codes of a store that is closing and of an admission that took no unit. */
  private val Closed = "runtime-closed"
  private val Admission = Set("admission-full", "admission-timeout")
}
