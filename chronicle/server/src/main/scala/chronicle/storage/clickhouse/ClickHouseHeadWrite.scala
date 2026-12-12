package chronicle.storage.clickhouse

import chronicle.{HeadDualWrite, StorageFailure, StorageFailureClass}
import java.time.Instant
import ponygirls.clickhouse.WriteView
import ponygirls.retrieval.{RetrievalError, UnavailableReason}

private[clickhouse] object ClickHouseHeadWrite {
  type Naming = (WriteView, String, StoredRevision, Option[String]) => Unit

  def install(units: ClickHouseSearchUnits, view: WriteView, owner: String, revision: StoredRevision, last: Option[String])(installed: () => Unit): Unit =
    HeadDualWrite.boundary {
      try units.writeOn(view) { (_, _, _, heads) =>
        HeadDualWrite.install(heads, owner, revision.source, revision.revision, revision.request, last.map(Instant.parse))
        installed()
      } catch {
        case error: RetrievalError if error.reason.contains(UnavailableReason.CapacityExceeded) =>
          throw StorageFailure(StorageFailureClass.UnitTooLarge, Some("metadata-head"), error)
      }
    }
}
