package chronicle.storage.clickhouse

import chronicle.*
import java.util.UUID

/** Dark installation: the pieces pointer and the receipt are part of the same named native block. */
private[clickhouse] final class ClickHouseHeldRestoreSwitch(storage: ClickHouseStorage, units: ClickHouseSearchUnits, deployed: IndexProfile)
    extends HeldRestoreSwitch.Lane {
  import ClickHouseHeldRestoreSwitch.*

  val preparation: ClickHouseHeldRestorePreparation = new ClickHouseHeldRestorePreparation(storage, units, deployed)

  def write[A](id: UUID)(work: (HeldRestoreWork.Scope, Option[String]) => A): A = storage.unit(Install) { raw =>
    units.writeJoinedOn(raw) { (view, index) =>
      preparation.joined(view, index, id)(s => work(s, Some(Install)))
    }
  }

  def read[A](id: UUID, ended: Option[String])(work: HeldRestoreSwitch.Read => A): A =
    units.readSnapshot((view, _, index, _) => ClickHouseHeldInstallRead(view, index, storage, deployed, id)(work))
}

private[clickhouse] object ClickHouseHeldRestoreSwitch {
  val Install = "heldRestoreInstall"
}
