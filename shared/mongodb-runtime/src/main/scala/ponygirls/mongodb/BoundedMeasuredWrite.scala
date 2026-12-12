package ponygirls.mongodb

import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** A byte ceiling on the runtime's final measured charge, checked while all writes can still abort. */
object BoundedMeasuredWrite {
  def apply[A](store: MongoStore, maxBsonBytes: Long)(work: WriteUnit => MeasuredWrite[A]): MeasuredResult[A] = store.write { unit =>
    unit.measured(work) match {
      case MeasuredResult.Recorded(_, receipt) if receipt.cost.bsonBytes > maxBsonBytes =>
        throw StorageFailure(StorageFailureClass.UnitTooLarge, None)
      case result => result
    }
  }
}
