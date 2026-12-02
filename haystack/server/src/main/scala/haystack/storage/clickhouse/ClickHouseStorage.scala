package haystack.storage.clickhouse

import cats.effect.IO
import haystack.domain.{Fault, QualifiedId}
import haystack.retrieval.ProjectionPolicy
import haystack.storage.HaystackStorage
import java.time.Clock
import ponygirls.auth.{AccountStorage, IdentityHistory, IndexingPolicy, IndexingService}
import ponygirls.auth.clickhouse.{ClickHouseAccountStorage, ClickHouseAccounts, IndexingPreferenceLayout}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, ReadView, Row, WriteView}
import ponygirls.retrieval.{RetrievalProfile, RetrievalStore}
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval, PreferenceRows}

/** Retained identities: the names the accounts' own rows hold and every identity the items name, read in the unit of
  * the account transaction that asks. An identity has its row from the commit that first named it
  * ([[HaystackKinds.Identity]]), under its name with ASCII letters in lower case; `username` is compared as it is given. */
private final class HaystackIdentityHistory(view: ReadView, fingerprints: IdentityHistory) extends IdentityHistory {
  def retained(username: String): Boolean = fingerprints.retained(username) || view.get(HaystackKinds.Identity, Keys.identity(username)).nonEmpty
}

/** Haystack's storage in one database of a ClickHouse server, on one engine (`shared/clickhouse-runtime`): the
  * composition point of the items ([[ClickHouseItemRepository]]), the shared account storage
  * (`shared/service-auth-clickhouse`) and the shared retrieval index (`shared/retrieval-clickhouse`). The three share
  * the database's `control` table, each under kinds of its own (`haystack.`, `account.`, `retrieval.`), and the staged
  * tables of the index.
  *
  * '''One state.''' Every unit of work of a member is one unit of `engine`: its reads are of the state at the head it
  * opened at, and what it writes is one block of the log or nothing. What must change together changes in one unit: an
  * item commit puts its projection through the index over the unit's own view, and the index reads the owners'
  * indexing preferences, the account adapter's rows, in the same unit; an account transaction reads the identities
  * the items name through its unit's view. A preference that an account transaction committed is in the state of
  * every unit that opens afterwards.
  *
  * '''Order.''' One engine for a process and a database: in the process, units that may write run one at a time, in
  * the order they arrive, each on the state the one before it left; units that only read wait for none of them. A
  * second engine over the database (another process: a `migrate` beside `serve`) waits for nothing: of two units that
  * read the same head, whatever they name, one commits and the other fails `conflict-with-writer` and writes nothing.
  *
  * '''Capacity.''' There is one queue of units that write, so `background` is `index`: a request waits behind the
  * worker's units in progress and no more, as the port states for a store of one capacity. Every claim of the worker,
  * also one that finds no job, is a unit in that queue.
  *
  * '''Failures of the store''' are the engine's, passed on as they are. The four classes are
  * `ponygirls.storage.StorageFailure`s: after `conflict-with-writer`, `unit-too-long` (a unit lasts at most the
  * engine's bound from its opening read, 60 s in production) and `unit-too-large` (a unit is one block) nothing of
  * the unit exists; `outcome-unknown` says the engine could not learn what became of a commit. `store-unavailable`
  * and `store-fault` (`ClickHouseFailure`) and the failures of the queue and of the readers' admission
  * (`RuntimeFailure`) carry no class: after each of them nothing of the unit exists, and a caller takes them for an
  * unknown outcome, which is less than the engine knows and safe. `index.failureCode` names all of them. The
  * engine's `lease-ended` reaches a caller of the index as the port's `stale-claim`; no other unit relies on a lease.
  *
  * `retrieval`: the index of the database that commits project into under `policy`. `indexing`: the policy that binds
  * the free-text atoms of the item search to the accounts' preferences; none leaves them unbound. `clock` stamps the
  * creation time of an issued token. */
final class ClickHouseStorage(engine: ClickHouseEngine, policy: ProjectionPolicy, retrieval: ClickHouseRetrieval, indexing: Option[IndexingPolicy], clock: Clock) extends HaystackStorage {
  val items: ClickHouseItemRepository = new ClickHouseItemRepository(engine, Some(new ClickHouseProjection(policy, retrieval)), indexing, ClickHouseItemRepository.PageBytes)
  val accounts: AccountStorage = new ClickHouseAccountStorage(engine, clock, (view, fingerprints) => new HaystackIdentityHistory(view, fingerprints))
  val index: RetrievalStore = retrieval.units(engine)
  val background: RetrievalStore = index

  /** The engine's tables and the staged tables of the index, where they do not exist yet (several statements, each
    * repeatable: what a refused or failed call created stays and the next call uses it); then one unit that records
    * the layout of Haystack's kinds and of the account kinds and binds the store to the activity project, or finds all
    * three as this binary writes them. A store laid out by another version or bound to another project is refused in
    * that unit, which then writes nothing. Of two processes that call it at once, one commits the unit and the other
    * fails `conflict-with-writer` and, made again, finds the work done. */
  def migrate(activityProjectId: String): IO[Unit] = IO(QualifiedId.encodeComponent(activityProjectId)) *> engine.createTables(retrieval.tables) *> engine.write { view =>
    ClickHouseStorage.settled(view, HaystackKinds.LayoutKey, HaystackKinds.LayoutVersion.toString, "unknown database migration")
    ClickHouseStorage.settled(view, HaystackKinds.ActivityKey, activityProjectId, "activity namespace mismatch")
    ClickHouseAccounts.initialize(view)
  }
  /** The staged tables of this storage's index again (a storage opened with another profile than the one that
    * migrated has a table of its own for its vectors), then every current item, page by page
    * ([[ClickHouseItemRepository.initializeProjection]]): the items the index holds as they are projected are read
    * and left, the others projected, at most [[ClickHouseItemRepository.ProjectionItems]] in a unit. */
  def initializeProjection: IO[Unit] = engine.createTables(retrieval.tables) *> items.initializeProjection()
}
object ClickHouseStorage {
  /** The storage as a server opens it: the account-controlled index of Haystack's namespace, bound to the preference
    * rows the account adapter writes for Haystack, and the item search bound to the same preferences. */
  def apply(engine: ClickHouseEngine, policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): ClickHouseStorage =
    new ClickHouseStorage(engine, policy, index(profile, indexing), Some(indexing), Clock.systemUTC())
  /** The index of such a storage: Haystack's namespace, account-controlled by the preference rows the account adapter
    * writes for Haystack. */
  def index(profile: Option[RetrievalProfile], indexing: IndexingPolicy): ClickHouseRetrieval =
    new ClickHouseRetrieval(HaystackStorage.IndexNamespace, profile, ClickHouseRetrieval.CandidatesPerLeg, Some(
      PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Haystack), IndexingPreferenceLayout.key, IndexingPreferenceLayout.Enabled,
        IndexingPreferenceLayout.Epoch, indexing.defaultEnabled)))

  /** A row of the store's own that is written once: absent, it is written; equal, it is found; another value is a
    * configuration fault, and nothing is written. */
  private def settled(view: WriteView, key: String, value: String, refusal: String): Unit = view.get(HaystackKinds.Store, key) match {
    case None => view.put(Row(HaystackKinds.Store, key, value, Columns.empty))
    case Some(row) if row.body == value => ()
    case Some(_) => throw Fault("config", refusal)
  }
}
