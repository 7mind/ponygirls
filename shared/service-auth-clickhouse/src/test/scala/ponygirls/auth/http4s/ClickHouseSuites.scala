package ponygirls.auth.http4s

import cats.effect.unsafe.IORuntime
import ponygirls.auth.{AccountStorage, DeclaredDirectory, DeclaredInstallation, ImperativeSettings}
import ponygirls.auth.clickhouse.{ClickHouseAccounts, TestStores}
import ponygirls.clickhouse.{Columns, KeyRange, ReadView, Row, WriteView}

/** The account service and the account plane on ClickHouse: `ClickHouseAccountStorage` on an engine of its own for each
  * case, every unit of work committed, on the suites' fixed clock. */
final class ClickHouseAccountPlaneSuite extends AccountPlaneContract {
  protected def withStorage(body: AccountStorage => Unit): Unit = TestStores.storage(FrozenTime.clock)(body)
}

/** A service's own routes on ClickHouse. The consumer keeps its declared-id records as rows of a kind of its own in the
  * same table and changes them through the installing unit's view (`ClickHouseAccountStorage.checked`), so that its
  * rule, its records and the reconciliation are one unit of work: the composition a service's storage makes. */
final class ClickHouseServiceCallersSuite extends ServiceCallersContract {
  private given IORuntime = FrozenTime.runtime
  private val Records = "consumer.declared-id"
  private val Removed = "removed"
  private val Declared = "declared"
  private def records(view: ReadView): Map[String, Boolean] =
    view.range(KeyRange(Records, "", None, 1000, reverse = false)).map(row => row.key -> (row.body == Removed)).toMap
  private def store(view: WriteView, next: Map[String, Boolean]): Unit = {
    records(view).keySet.diff(next.keySet).foreach(view.delete(Records, _))
    next.foreach((id, removed) => view.put(Row(Records, id, if (removed) Removed else Declared, Columns.empty)))
  }
  protected def withBackend(body: Backend => Unit): Unit = TestStores.engine { (_, engine) =>
    val accounts = TestStores.storage(engine, FrozenTime.clock)
    body(new Backend {
      val storage: AccountStorage = accounts
      val installation: DeclaredInstallation[ChatSnapshot] = accounts.checked[ChatSnapshot]((view, s) => store(view, DeclaredIdBinding.next(records(view), s)))
      def recorded(): Map[String, Boolean] = engine.read(records).unsafeRunSync()
      def administrator(settings: Option[ImperativeSettings], declared: DeclaredDirectory, userId: String): Boolean =
        engine.read(view => ClickHouseAccounts.reading(view, FrozenTime.clock)(_.administrator(settings, declared, userId))).unsafeRunSync()
    })
  }
}
