package ponygirls.auth.clickhouse

import java.time.Clock
import ponygirls.auth.{AccountExport, AccountFailure, AccountReads, AccountRecord, AccountRules, AccountStore, IdentityHistory, IndexingPreference, IndexingService,
  RepositoryAccountReads, RepositoryAccountStore}
import ponygirls.clickhouse.{ReadView, WriteView}

/** The account storage of `shared/service-auth` inside a unit of work of the ClickHouse engine that the caller runs:
  * the views [[ClickHouseAccountStorage]] gives its own units, over a view of the engine the caller supplies. Nothing
  * here opens a unit. A service that commits its own rows, an index's and the accounts' together runs one
  * `engine.write` and passes that unit's view to each adapter, as the PostgreSQL side passes one connection.
  *
  * The account logic is the module's own (`Accounts`, the imperative core, composed by `RepositoryAccountStore`) over
  * the rows of the unit ([[AccountRows]], [[ImperativeRows]], [[PreferenceRows]]); the kinds they own are
  * [[AccountKinds]]. Atomicity, isolation, the order of units and durability are the engine's, of the unit as a whole.
  *
  * '''The clock.''' One thing here is judged by the engine's clock (`ReadView.stamp`): the end of a session that has
  * one. Such a session is live only before its end by the stamp of the unit that judges it, the server's clock at the
  * unit's opening read (`AccountRows.now`), as PostgreSQL judges it by the database's clock; a session without an end
  * never asks, and no operation of the port gives a session one. No account row carries a lease, and tokens do not
  * expire by a time. What else depends on time (an enrollment's expiry, the locks of the failure counters, the steps
  * of a second factor) is judged by the clock the imperative core is given with `AccountStore.imperative`, the
  * service's own, on this store as on the others; `clock` here stamps the creation time of an issued token
  * (`SharedAccountStorage` takes the system's).
  *
  * '''Rules.''' `writing` and `reading` without rules run under the standard ones (`AccountRules.standard`); a
  * service that states others gives the same rules to both, and to every unit of its store.
  */
object ClickHouseAccounts {
  /** The layout of the account kinds that this code reads and writes. Layout 2: the body of a session has its end, the
    * body of a token its scopes and whether configuration manages it ([[AccountCodecs]]). A store of layout 1 is
    * refused by `initialize`, and no upgrade exists: it is made again. */
  val LayoutVersion = 2
  private val VersionKey = "version"

  /** Records the layout of the account kinds in the caller's unit, or finds it recorded: a store that holds another
    * layout is refused as `config`, and nothing is written. Repeatable; a store without the row is an empty one. Of
    * two processes that record it at once, one commits and the other's unit fails `conflict-with-writer` and, run
    * again, finds it recorded. The tables are the engine's (`ClickHouseEngine.createTables`): these kinds need no
    * staged table and no column beyond the engine's. */
  def initialize(view: WriteView): Unit = view.get(AccountKinds.Layout, VersionKey) match {
    case None => view.put(ponygirls.clickhouse.Row(AccountKinds.Layout, VersionKey, LayoutVersion.toString, ponygirls.clickhouse.Columns.empty))
    case Some(row) if row.body == LayoutVersion.toString => ()
    case Some(_) => throw AccountFailure("config")
  }

  private[clickhouse] def store(rows: UnitRows, clock: Clock, history: IdentityHistory => IdentityHistory, rules: AccountRules): RepositoryAccountStore =
    new RepositoryAccountStore(new AccountRows(rows), new ImperativeRows(rows), (service, policy) => new PreferenceRows(rows, service, policy), clock, history, rules)

  /** `work` over the account storage of a unit that may write, which the caller runs: every call of the store reads
    * and writes through `view`. `history` adds the service's own retained identities to the fingerprint rows, read in
    * the same unit. When `work` has returned, a refusal of the store that `work` did not pass on is raised here, so
    * that the caller's unit does not commit: call it inside the unit's work and let its failure end the unit. */
  def writing[A](view: WriteView, clock: Clock, history: IdentityHistory => IdentityHistory)(work: AccountStore => A): A =
    writing(view, clock, history, AccountRules.standard)(work)
  /** `writing` under the rules a service states about its tokens (`AccountRules`). */
  def writing[A](view: WriteView, clock: Clock, history: IdentityHistory => IdentityHistory, rules: AccountRules)(work: AccountStore => A): A = {
    val rows = new UnitRows(view, Some(view))
    val result = work(store(rows, clock, history, rules))
    rows.verify()
    result
  }
  /** `work` over the reads of the account storage in a unit the caller runs, which may be one that only reads: every
    * call answers from the unit's one state. A failure of the store that `work` did not pass on is raised here. */
  def reading[A](view: ReadView, clock: Clock)(work: AccountReads => A): A = reading(view, clock, AccountRules.standard)(work)
  /** `reading` under the rules a service states about its tokens (`AccountRules`). */
  def reading[A](view: ReadView, clock: Clock, rules: AccountRules)(work: AccountReads => A): A = {
    val rows = new UnitRows(view, None)
    val result = work(new RepositoryAccountReads(new AccountRows(rows), new ImperativeRows(rows), clock, rules))
    rows.verify()
    result
  }
  /** The indexing preference of an account of `service` in the state of the caller's unit: `inherited` for an account
    * without a row, `invalid` for an id that UTF-8 cannot encode. For an index that is bound to the accounts'
    * preferences and reads one in its own unit; a statement of the caller's reads a set of them at the same snapshot
    * by [[IndexingPreferenceLayout]]. */
  def preference(view: ReadView, service: IndexingService, owner: String): IndexingPreference =
    PreferenceRows.read(new UnitRows(view, None), PreferenceRows.key(service, owner))

  /** Whether the state of the caller's unit holds the layout of the account kinds this code reads: a store that holds
    * none, or another, gives no export. Nothing is written. */
  def current(view: ReadView): Boolean = view.get(AccountKinds.Layout, VersionKey).exists(_.body == LayoutVersion.toString)
  /** The account rows of the state of the caller's unit for a migration, with the indexing preferences of `service`:
    * each piece a bounded read of that unit ([[AccountTransferRows.exported]]). A caller whose pieces are units of
    * their own keeps them at one state itself. */
  def exported(view: ReadView, service: IndexingService): AccountExport = AccountTransferRows.exported(view, service)
  /** One piece of an account import in the caller's unit, which holds the records with whatever else the caller
    * commits with them: every record through the calls the row stores have for a new row, or an
    * `AccountImportRefused`, after which the unit must not commit ([[AccountTransferRows.imported]]). */
  def imported(view: WriteView, records: Vector[AccountRecord]): Unit = AccountTransferRows.imported(view, records)
}
