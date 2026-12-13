package chronicle.storage.clickhouse

import chronicle.*
import chronicle.HeldOmissionReconcile.{Reader, ReceiptProblem}
import chronicle.PiecesPreparationJournal.Key
import java.util.UUID
import ponygirls.clickhouse.ReadView
import ponygirls.retrieval.{Incarnation, StageToken}

/** Read-only settlement, from the latest candidate attempt and the publication actually selected. */
private[clickhouse] final class ClickHouseHeldOmissionReconcile(storage: ClickHouseStorage, units: ClickHouseSearchUnits)
    extends HeldOmissionReconcile.Lane {
  def settle(key: Key): HeldOmissionReconcile.Outcome = units.readSnapshot { (view, _, pieces, _) =>
    HeldOmissionReconcile.settled(key, ClickHouseHeldInstallRead.publication(view, storage, key.session),
      ClickHousePiecesJournal.read(view).latest(key), PiecesSwitch.point(pieces, key.session.toString))
  }
}

private[clickhouse] object ClickHouseHeldOmissionReconcile {
  def reader(view: ReadView, storage: ClickHouseStorage, id: UUID): Reader = {
    val stored = ClickHouseHeldRestoreJournal.read(view, id)
    def checked[A](read: => A): A = try read catch {
      case StorageFailure(StorageFailureClass.Fault, Some("stored-row"), _) => HeldOmissionReconcile.refuse(ReceiptProblem.Conflicting)
    }
    val journal = new HeldRestoreJournal.Reader {
      def current: Option[HeldRestoreJournal.Row] = checked(stored.current)
      def anchor(life: Incarnation, version: String): Option[StageToken] = checked(stored.anchor(life, version))
    }
    // A native writer holds its original log head through commit CAS; a checkpoint change cannot land beside it.
    new Reader(journal, () => ClickHouseHeldInstallRead.publication(view, storage, id), () => ())
  }
}
