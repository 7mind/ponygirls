package ponygirls.auth.clickhouse

import cats.effect.IO
import java.time.Clock
import ponygirls.auth.{AccountReads, AccountSnapshot, AccountStorage, AccountStore, DeclaredInstallation, IdentityHistory}
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, ReadView, WriteView}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** [[AccountStorage]] on the ClickHouse engine: `transaction` is one unit of work of the engine that may write, `read`
  * one that only reads. The account logic and its rows are [[ClickHouseAccounts]]'s. `clock` stamps the creation time
  * of an issued token; `history` adds the service's own retained identities to the fingerprint rows, read through the
  * unit's view.
  *
  * What the port states, and how it holds here:
  *  - '''Whole or not at all.''' The rows a transaction writes are one block of the engine's log: every reader sees all
  *    of them or none, and a transaction whose `work` threw, or whose store refused a call, commits nothing.
  *  - '''Durable''' when `transaction` succeeds, against a crash of the server process (the engine's statement; power
  *    loss was not tested).
  *  - '''One after the other.''' Of two transactions, whatever they change, one takes effect after the other: in this
  *    process they run one at a time, each on the state the one before it left; a transaction of another process that
  *    read the same state fails `conflict-with-writer`, and nothing of it exists. So the port's sentence about one
  *    owner's sessions and tokens and about two installations holds for every pair of transactions.
  *  - '''A unit that only reads''' answers every call from one state, the one at its opening read, and neither waits
  *    for transactions nor holds one back.
  *  - '''Failures of the store.''' `conflict-with-writer`, `unit-too-long`, `unit-too-large` (nothing of the unit
  *    exists) and `outcome-unknown` are raised as [[ponygirls.storage.StorageFailure]]. A unit lasts at most the
  *    engine's bound from its opening read (60 s in production) and changes at most one block of rows. Other failures
  *    are the engine's own (`ClickHouseFailure`: `store-unavailable`, `store-fault`) and its queue's
  *    (`RuntimeFailure`): after `store-unavailable` and after a failure of the queue nothing of the unit exists, but
  *    the port has no class that says so, and a caller takes them as an unknown outcome.
  *  - `afterCommit` is never true: nothing follows the commit of a unit.
  *
  * `work` runs on the engine's thread of the unit and must not start another unit of this storage and wait for it: a
  * transaction would wait for itself.
  */
final class ClickHouseAccountStorage(engine: ClickHouseEngine, clock: Clock, history: (ReadView, IdentityHistory) => IdentityHistory) extends AccountStorage {
  import ClickHouseAccountStorage.classified

  /** The engine's tables, where they do not exist yet, and the layout of the account kinds
    * ([[ClickHouseAccounts.initialize]]). Repeatable. A service that composes several adapters creates the tables once,
    * with its staged ones, and records each adapter's layout in a unit of its own. */
  def initialize: IO[Unit] = engine.createTables(Nil) *> classified(engine.write(ClickHouseAccounts.initialize))
  def transaction[A](work: AccountStore => A): IO[A] =
    classified(engine.write(view => ClickHouseAccounts.writing(view, clock, history(view, _))(work)))
  def read[A](work: AccountReads => A): IO[A] = classified(engine.read(view => ClickHouseAccounts.reading(view, clock)(work)))
  def afterCommit(failure: Throwable): Boolean = false

  /** The installation of a declared directory with the service's own rule on what is being installed, as
    * `SharedAccountStorage.checked` is on a connection. In one transaction: the shared check against imperative
    * accounts, then `check` with the unit's view and the configuration being installed, then the reconciliation. An
    * error `check` raises refuses the installation, and nothing of it is written, neither what `check` wrote through
    * the view. */
  def checked[S <: AccountSnapshot[S]](check: (WriteView, S) => Unit): DeclaredInstallation[S] = DeclaredInstallation.Own(s =>
    classified(engine.write { view =>
      val rows = new UnitRows(view, Some(view))
      ClickHouseAccounts.store(rows, clock, history(view, _)).installChecked(s.declared, s.users)(check(view, s))
      rows.verify()
    }))
}
object ClickHouseAccountStorage {
  /** The engine's failures of the four shared classes as the port names them: a failure of the store that carries one
    * of their codes is raised as that class, with the engine's failure as its origin. Until the engine raises the
    * shared type itself. */
  private def classified[A](unit: IO[A]): IO[A] = unit.adaptError {
    case failure: ClickHouseFailure =>
      StorageFailureClass.values.find(_.code == failure.code).fold[Throwable](failure)(found => StorageFailure(found, Some(failure)))
  }
}
