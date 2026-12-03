package ponygirls.auth.clickhouse

import cats.effect.IO
import java.time.Clock
import ponygirls.auth.{AccountEffects, AccountReads, AccountRules, AccountSnapshot, AccountStorage, AccountStore, DeclaredInstallation, IdentityHistory}
import ponygirls.clickhouse.{ClickHouseEngine, ReadView, WriteView}

/** [[AccountStorage]] on the ClickHouse engine: `transaction` is one unit of work of the engine that may write, `read`
  * one that only reads. The account logic and its rows are [[ClickHouseAccounts]]'s. `clock` stamps the creation time
  * of an issued token; `history` adds the service's own retained identities to the fingerprint rows, read through the
  * unit's view; `rules` are the service's choices about its tokens (`AccountRules`), without them the standard ones;
  * `effects` gives, for the view of a unit that may write, what the service changes with the account rows in that unit
  * (`AccountEffects`), in every `transaction` and in the `checked` installation, without it none.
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
  *  - '''Failures of the store''' are the engine's, passed on as they are. `conflict-with-writer`, `unit-too-long`,
  *    `unit-too-large` (nothing of the unit exists) and `outcome-unknown` are [[ponygirls.storage.StorageFailure]]s of
  *    their classes. A unit lasts at most the engine's bound from its opening read (60 s in production) and changes at
  *    most one block of rows. `store-unavailable` and `store-fault` (`ClickHouseFailure`) and the failures of the
  *    engine's queue and admission (`RuntimeFailure`) carry no class, because the port has none for a store that may
  *    take the unit later: after each of them nothing of the unit exists, a caller takes them for an unknown outcome,
  *    which is less than the engine knows and safe, and the account plane answers them as it answers a database that
  *    is not there (`503 unavailable`). None of them is ever turned into `conflict-with-writer`. A data read counts
  *    only if the server answered it: "no such session" and "no such token" are answers of the server, never an empty
  *    reply of something between.
  *  - `afterCommit` is never true: nothing follows the commit of a unit.
  *
  * `work` runs on the engine's thread of the unit and must not start another unit of this storage and wait for it: a
  * transaction would wait for itself.
  */
final class ClickHouseAccountStorage(engine: ClickHouseEngine, clock: Clock, history: (ReadView, IdentityHistory) => IdentityHistory, rules: AccountRules,
    effects: WriteView => AccountEffects) extends AccountStorage {
  def this(engine: ClickHouseEngine, clock: Clock, history: (ReadView, IdentityHistory) => IdentityHistory, rules: AccountRules) =
    this(engine, clock, history, rules, _ => AccountEffects.none)
  def this(engine: ClickHouseEngine, clock: Clock, history: (ReadView, IdentityHistory) => IdentityHistory) = this(engine, clock, history, AccountRules.standard)
  /** The engine's tables, where they do not exist yet, and the layout of the account kinds
    * ([[ClickHouseAccounts.initialize]]). Repeatable. A service that composes several adapters creates the tables once,
    * with its staged ones, and records each adapter's layout in a unit that the service runs. */
  def initialize: IO[Unit] = engine.createTables(Nil) *> engine.write(ClickHouseAccounts.initialize)
  def transaction[A](work: AccountStore => A): IO[A] = engine.write(view => ClickHouseAccounts.writing(view, clock, history(view, _), rules, effects(view))(work))
  def read[A](work: AccountReads => A): IO[A] = engine.read(view => ClickHouseAccounts.reading(view, clock, rules)(work))
  def afterCommit(failure: Throwable): Boolean = false

  /** The installation of a declared directory with the service's own rule on what is being installed, as
    * `SharedAccountStorage.checked` is on a connection. In one transaction: the shared check against imperative
    * accounts, then `check` with the unit's view and the configuration being installed, then the reconciliation. An
    * error `check` raises refuses the installation, and nothing of it is written, neither what `check` wrote through
    * the view. */
  def checked[S <: AccountSnapshot[S]](check: (WriteView, S) => Unit): DeclaredInstallation[S] = DeclaredInstallation.Own(s =>
    engine.write { view =>
      val rows = new UnitRows(view, Some(view))
      ClickHouseAccounts.store(rows, clock, history(view, _), rules, effects(view)).installChecked(s.imperative.isDefined, s.declared, s.users, None)(check(view, s))
      rows.verify()
    })
}
