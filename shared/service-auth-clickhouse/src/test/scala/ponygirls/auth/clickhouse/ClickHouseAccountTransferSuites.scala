package ponygirls.auth.clickhouse

import cats.effect.unsafe.implicits.global
import java.time.Clock
import ponygirls.auth.{AccountExport, AccountRecord, AccountStorage, AccountTransferContract, AccountTransferStore, IndexingService, MemoryTransferStore, StoredSession, StoredToken}
import ponygirls.clickhouse.ClickHouseEngine

/** The account storage on the engine as a store of a migration: the export in one unit that only reads, a piece of an
  * import as one unit that may write, over a database of the case's own on the owned server. */
private final class ClickHouseTransferStore(engine: ClickHouseEngine) extends AccountTransferStore {
  val storage: AccountStorage = TestStores.storage(engine, Clock.systemUTC())
  def exporting[A](work: AccountExport => A): A = engine.read { view =>
    assert(ClickHouseAccounts.current(view))
    work(ClickHouseAccounts.exported(view, IndexingService.Haystack))
  }.unsafeRunSync()
  def importing(records: Vector[AccountRecord]): Unit = engine.write(view => ClickHouseAccounts.imported(view, records)).unsafeRunSync()
  def storing(sessions: Vector[StoredSession], tokens: Vector[StoredToken]): Unit = engine.write { view =>
    val rows = new UnitRows(view, Some(view))
    val repository = new AccountRows(rows)
    sessions.foreach(repository.insertSession)
    tokens.foreach(repository.insertToken)
    rows.verify()
  }.unsafeRunSync()
}

/** The contract of the account export and import (`AccountTransferContract` of `shared/service-auth`) on the pairs of
  * stores that have the engine on a side; the pairs of the in-memory storage and PostgreSQL are that module's. The
  * shared tables to the engine, the pair a deployment migrates, needs both servers in one run: Haystack's suites of
  * both stores hold it (`BothStoresTransferTest`, through the storage that composes the two). */
final class MemoryToClickHouseAccountTransferSuite extends AccountTransferContract {
  protected def withStores(body: (AccountTransferStore, AccountTransferStore) => Unit): Unit = TestStores.engine((_, engine) => body(new MemoryTransferStore, new ClickHouseTransferStore(engine)))
}
final class ClickHouseToMemoryAccountTransferSuite extends AccountTransferContract {
  protected def withStores(body: (AccountTransferStore, AccountTransferStore) => Unit): Unit = TestStores.engine((_, engine) => body(new ClickHouseTransferStore(engine), new MemoryTransferStore))
}
final class ClickHouseToClickHouseAccountTransferSuite extends AccountTransferContract {
  protected def withStores(body: (AccountTransferStore, AccountTransferStore) => Unit): Unit =
    TestStores.engine((_, first) => TestStores.engine((_, second) => body(new ClickHouseTransferStore(first), new ClickHouseTransferStore(second))))
}
