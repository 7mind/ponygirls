package haystack.auth

import cats.effect.unsafe.implicits.global
import haystack.http.ServerUnderTest
import haystack.storage.{ClickHouseStorageAdapter, MemoryStorageAdapter, PostgresStorageAdapter, StorageAdapter, TestSupport}
import ponygirls.auth.{AccountStorage, IndexingPolicy}
import ponygirls.auth.http4s.AccountPlaneContract

/** The account plane's contract of the shared account module (`AccountPlaneContract`, every case of it) on the account
  * storage of each of Haystack's stores: opened and laid out as a server opens and lays it out, through the adapters
  * the server's own suites use ([[StorageAdapter]]). The shared module runs the contract on its in-memory storage, on
  * the shared PostgreSQL tables over one connection and on the ClickHouse account storage alone; here it runs on what
  * Haystack composes of them: the in-memory storage behind the adapter's wrapper, the shared tables through the
  * server's pool with a connection for each unit of work, the ClickHouse account rows in the one table and behind the
  * one writer queue they share with the items and the index, and each with Haystack's retained identities.
  *
  * Among its cases are those of owner decision Q266: every operation that derives a password makes each derivation
  * while no unit of work of the store is open, and as many as the module states (PBKDF2 itself is observed); the
  * forced orders between a sign-in's derivation and its deciding unit; what a sign-in costs in derivations, units of
  * work and writes of the account's row. The writes of imperative user rows are counted by each store
  * ([[haystack.storage.StoreUnderTest.imperativeUserWrites]]). */
abstract class AccountPlaneLegContract(adapter: StorageAdapter) extends AccountPlaneContract {
  protected def withStorage(body: (AccountStorage, () => Long) => Unit): Unit = {
    val (store, release) = adapter.store.allocated.unsafeRunSync()
    try {
      val storage = store.open(ServerUnderTest.Policy, None, IndexingPolicy.defaults)
      storage.migrate(TestSupport.Activity).unsafeRunSync()
      body(storage.accounts, () => store.imperativeUserWrites.unsafeRunSync())
    } finally release.unsafeRunSync()
  }
}
final class MemoryAccountPlaneLegTest extends AccountPlaneLegContract(MemoryStorageAdapter)
final class PostgresAccountPlaneLegTest extends AccountPlaneLegContract(PostgresStorageAdapter)
final class ClickHouseAccountPlaneLegTest extends AccountPlaneLegContract(ClickHouseStorageAdapter)
