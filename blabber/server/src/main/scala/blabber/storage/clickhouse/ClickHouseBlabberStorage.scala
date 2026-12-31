package blabber.storage.clickhouse

import blabber.auth.{BlabberAuth, DeclaredIdRecords, Standing}
import blabber.retrieval.{ProjectionPolicy, SearchIndex}
import blabber.domain.CallerStanding
import blabber.storage.{BlabberStorage, ChatReads, ChatStore, ChatTransaction, ModelMeasurements, Pending, SessionPull, StoreOpening}
import cats.effect.IO
import java.time.Clock
import ponygirls.auth.{DeclaredInstallation, IdentityHistory, IndexingPolicy, IndexingService}
import ponygirls.auth.clickhouse.{ClickHouseAccountStorage, ClickHouseAccounts, IndexingPreferenceLayout}
import ponygirls.clickhouse.{ClickHouseEngine, KeyRange, ReadView, Row, WriteView}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingSpace, ManifestLedger, RetrievalError, RetrievalProfile, RetrievalStore}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger, ClickHouseRetrieval, PreferenceRows}

/** Blabber's storage in one database of a ClickHouse server, on one engine (`shared/clickhouse-runtime`): the chat
  * rows ([[ClickHouseChatStore]], kinds `blabber.`), the shared account storage (`shared/service-auth-clickhouse`,
  * kinds `account.`) and the shared retrieval index (`shared/retrieval-clickhouse`, kinds `retrieval.` and its staged
  * tables). The three share the database's `control` table.
  *
  * '''What must change together is one unit of the engine.''' A chat unit puts its message's source through the index
  * over the unit's own view, and the index reads the owners' indexing preferences, the account adapter's rows, in the
  * same unit. A chat unit judges its caller from the account rows as its view reads them. An account unit that asks
  * whether chat data names an account id reads the row `blabber.identity` through its own view. An installation of
  * the declared directory reads and writes the rows `blabber.declared-id` through the view of the installing unit.
  *
  * '''The identities chat data retains.''' An account id is retained from the unit that first names it as a room's
  * creator, as who archived a room, as a participant's owner, or as a message's account, a recipient's or the owner
  * of a handle among the outlooks of its post, and for the life of the store: the row is written once and no unit
  * deletes it, so retention, which deletes messages and participants, releases no name here (owner decision Q294;
  * the port says "at least while"). A name that chat data once held is refused to a new imperative account and, as
  * a declared id new to the record, to an installation, until `auth.reinstatedIds` lists it.
  *
  * '''Order.''' One engine for a process and a database: units that may write run one at a time, in the order they
  * arrive; units that only read wait for none of them. A second engine over the database (another process: a
  * `migrate` beside `serve`) waits for nothing: of two units that read the same head one commits and the other fails
  * `conflict-with-writer`. One serving process for a database (owner decision Q293).
  *
  * '''Capacity''' ([[StoreAdmissions]]). The engine has one queue of units that write and one admission of units
  * that read, so `background` is the same store as `chat`, with a bound of its own on the units that only read which
  * it has in the engine at once: the live hints' reads cannot take every reader's place from the pulls and the
  * requests. Its units that write are in the one queue: a request waits behind at most the unit that retention, the
  * projection at start or the worker has there, never behind a whole pass. A pull is no unit of that queue
  * ([[PullSteps]]): the pulls that wait are written together, a step at a time.
  *
  * `retrieval`: the index of the database, whose rows the chat units write. `standing`: the rule by which a chat unit
  * judges its caller. `clock` stamps the creation time of an issued token. `shape`: the store's own values, the
  * engine's answer bound and the service's limit of a body ([[StoreShape]]). `admissions`: how many units of each
  * kind run and wait at once; `engine` is one built with them ([[StoreAdmissions.over]]). `hook`: what a suite puts
  * into the steps of the pulls; a serving process has none ([[StepHook.None]]). */
final class ClickHouseBlabberStorage(engine: ClickHouseEngine, retrieval: ClickHouseRetrieval, standing: Standing, clock: Clock, shape: StoreShape,
    admissions: StoreAdmissions, hook: StepHook, readers: Places) extends BlabberStorage {
  def this(engine: ClickHouseEngine, retrieval: ClickHouseRetrieval, standing: Standing, clock: Clock, shape: StoreShape,
    admissions: StoreAdmissions, hook: StepHook) = this(engine, retrieval, standing, clock, shape, admissions, hook, new Places(admissions.background))
  private val layout = new StoreLayout(shape)
  private val store = new ClickHouseChatStore(engine, shape, layout, retrieval, standing, clock, admissions, hook)
  val chat: ChatStore = store
  /** The same store, its units that only read through the admission the background has
    * ([[StoreAdmissions.background]]): one beyond the places of that admission waits for one, or is refused as the
    * engine's own admissions refuse, before it asks the engine for a reader's place. Its units that may write and
    * its pulls are the store's, as they come: the engine's queue of units that write is their bound. */
  val background: ChatStore = new ChatStore {
    def transaction[A](work: ChatTransaction => A): IO[A] = store.transaction(work)
    def read[A](work: ChatReads => A): IO[A] = readers.run(store.read(work))
    def pull(pull: SessionPull, judge: CallerStanding => Unit): IO[Option[Pending]] = store.pull(pull, judge)
  }
  /** How many pulls have read their answer and wait in the queue for a step to record them ([[PullSteps]]). */
  def pullsWaiting: IO[Int] = store.waiting
  /** How many pulls stand in the line of their participant and not yet in that queue ([[PullSteps]], "One
    * participant's pulls"): those whose answer is not read yet, and those that have read it and wait for an
    * earlier pull of their participant. */
  def pullsLined: IO[(Int, Int)] = store.lined
  /** How many units of the background that only read hold a place of its admission or wait for one. */
  def backgroundReads: IO[Int] = readers.held
  val accounts: ClickHouseAccountStorage =
    new ClickHouseAccountStorage(engine, clock, (view, fingerprints) => ClickHouseBlabberStorage.identities(view, fingerprints))
  def declared(check: (DeclaredIdRecords, BlabberAuth) => Unit): DeclaredInstallation[BlabberAuth] =
    accounts.checked[BlabberAuth]((view, s) => check(new ClickHouseBlabberStorage.DeclaredRows(view), s))
  def declaredIds: IO[Map[String, Boolean]] = engine.read(ClickHouseBlabberStorage.recorded)
  /** The index's units of work, each a unit of the engine: beside the chat units in the one queue of units that
    * write. */
  val index: Option[RetrievalStore] = Option.when(retrieval.profile.nonEmpty)(retrieval.units(engine))
  /** None: the store for the models' readings is not built on this engine, so a server here has no Models view. */
  val models: Option[ModelMeasurements] = None
  /** The engine's tables and the staged tables of the index, where they do not exist yet (several statements, each
    * repeatable); then one unit that records the layout of the chat rows with the size of a bucket and the shape's
    * limit of a body, the layout of the account kinds and the index's, or finds all three as this binary writes
    * them, and then writes nothing. A store laid out by another version is refused in that unit. A store that is
    * laid out keeps its own bucket, whatever this storage was built with; its record of the largest body is raised
    * to the shape's limit where that is larger, in the same unit, and is never lowered ([[StoreLayout]]). Of two
    * processes that call it at once, one commits the unit and the other fails `conflict-with-writer` and, made
    * again, finds the work done. */
  def migrate: IO[Unit] = migrate(_ => ())
  /** [[migrate]] with a step of a start on the record of adopted manifests ([[ClickHouseBlabberStorage.opening]]):
    * `record` runs in the unit that settles the three layouts, after the index's part of it, so what it writes is a
    * row of that unit's one block or does not exist. The staged tables are made before the unit, by statements of
    * their own that no unit holds: a unit that fails leaves them, empty, and no row. */
  def migrate(record: ManifestLedger => Unit): IO[Unit] = engine.createTables(retrieval.tables) *> engine.write { view =>
    ClickHouseTransfer.requireServable(view)
    val known = layout.settle(view)
    ClickHouseAccounts.initialize(view)
    val beyond = try retrieval.migrate(view, None) catch {
      case RetrievalError("config", _, _) => throw ClickHouseBlabberStorage.indexLayoutRefusal
    }
    record(ClickHouseBlabberStorage.ledger.on(view))
    (known, beyond)
  }.flatMap { (known, beyond) =>
    IO(layout.learned(known)) *> (if (beyond.isEmpty) IO.unit else retrieval.migrate(engine).adaptError {
      case RetrievalError("config", _, _) => ClickHouseBlabberStorage.indexLayoutRefusal
    })
  }
}
object ClickHouseBlabberStorage {
  /** Keep the startup layout refusal uniform for both the queue layout and the lexical binding. */
  private def indexLayoutRefusal: RetrievalError = RetrievalError("config", ClickHouseRetrieval.OtherLayout)
  /** The storage as a server opens it: with the index of [[index]] and the shape of a serving process. */
  def apply(engine: ClickHouseEngine, policy: ProjectionPolicy, space: Option[EmbeddingSpace], indexing: IndexingPolicy, standing: Standing,
    shape: StoreShape, admissions: StoreAdmissions, hook: StepHook): ClickHouseBlabberStorage =
    new ClickHouseBlabberStorage(engine, index(policy, space, indexing), standing, Clock.systemUTC(), shape, admissions, hook)
  /** The shared retrieval library in Blabber on this store: one index of room and direct messages in the namespace
    * `blabber`, account-controlled by the preference rows the account adapter writes for Blabber: a source's owner is
    * its sender's account, whose indexing preference every query, claim, acceptance and publication reads. With an
    * embedding space its profile is that space and the projection's policy. The semantic leg is exact on this store,
    * and the lexical rule is the adapter's (`words-v1`). */
  def index(policy: ProjectionPolicy, space: Option[EmbeddingSpace], indexing: IndexingPolicy): ClickHouseRetrieval =
    new ClickHouseRetrieval(SearchIndex.Namespace, space.map(RetrievalProfile(_, policy.id)), ClickHouseRetrieval.CandidatesPerLeg, Some(
      PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Blabber), IndexingPreferenceLayout.key,
        IndexingPreferenceLayout.Enabled, IndexingPreferenceLayout.Epoch, indexing.defaultEnabled)))

  /** The record of the manifests the index was built with: the adapter's ledger (rows of the kind
    * `retrieval.manifest` in `control`) under the index's namespace. The rows are none of the index's kinds: its
    * layout, its purges and a binary from before the ledger leave them. */
  private val ledger = new ClickHouseManifestLedger(SearchIndex.Namespace)
  /** The engine's database as a start opens its index ([[StoreOpening]]), with the storages of [[apply]]. `saved` is
    * a unit that only reads: it waits for no unit that writes. `profiled` records in the unit that settles the
    * layouts of the storage with the profile ([[ClickHouseBlabberStorage.migrate]]): a unit of the engine that may
    * write, which commits only in the slot after the head it read, so of two starts that adopt at once one fails
    * `conflict-with-writer` and nothing of it exists. */
  def opening(engine: ClickHouseEngine, policy: ProjectionPolicy, indexing: IndexingPolicy, standing: Standing, shape: StoreShape,
    admissions: StoreAdmissions, hook: StepHook): StoreOpening =
    openingWithBackground(engine, policy, indexing, standing, shape, admissions, hook, new Places(admissions.background))
  private[blabber] def openingWithBackground(engine: ClickHouseEngine, policy: ProjectionPolicy, indexing: IndexingPolicy, standing: Standing, shape: StoreShape,
    admissions: StoreAdmissions, hook: StepHook, readers: Places): StoreOpening = new StoreOpening {
    def unprofiled: IO[BlabberStorage] = {
      val built = new ClickHouseBlabberStorage(engine, index(policy, None, indexing), standing, Clock.systemUTC(), shape, admissions, hook, readers)
      built.migrate.as(built)
    }
    def saved: IO[Option[AdoptedManifest]] = engine.read(ledger.current)
    def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] = {
      val built = new ClickHouseBlabberStorage(engine, index(policy, Some(space), indexing), standing, Clock.systemUTC(), shape, admissions, hook, readers)
      built.migrate(record).as(built)
    }
  }

  /** Whether chat data has named the account id, in the state of `view`. */
  private def named(view: ReadView, id: String): Boolean = view.get(BlabberKinds.Identity, Keys.identity(id)).nonEmpty
  /** The names the shared module keeps from a new imperative account: the fingerprint rows, and every account id that
    * chat data has named, read through the view of the account unit that asks. */
  private def identities(view: ReadView, fingerprints: IdentityHistory): IdentityHistory = username => fingerprints.retained(username) || named(view, username)

  private val RecordPage = 1000
  /** The record of declared ids in the state of `view`, a page a statement. */
  private def rows(view: ReadView): Vector[Row] = {
    def from(beyond: Option[String], found: Vector[Row]): Vector[Row] = {
      val page = view.range(KeyRange(BlabberKinds.DeclaredId, "", beyond, RecordPage, reverse = false))
      if (page.size < RecordPage) found ++ page else from(Some(page.last.key), found ++ page)
    }
    from(None, Vector.empty)
  }
  private def recorded(view: ReadView): Map[String, Boolean] = rows(view).map(row => row.key -> BlabberRows.declaredRemoved(row)).toMap
  /** The rows `blabber.declared-id` in the installing unit. Its reads are of the unit's one state with the unit's own
    * writes; of two installations one commits after the other and reads what the earlier one left, or fails
    * `conflict-with-writer`. The two times are the stamp of the installing unit; nothing reads them. */
  private final class DeclaredRows(view: WriteView) extends DeclaredIdRecords {
    def recorded: Map[String, Boolean] = ClickHouseBlabberStorage.recorded(view)
    def install(id: String): Unit = {
      if (view.get(BlabberKinds.DeclaredId, id).nonEmpty) throw new IllegalStateException("store invariant: a declared id is recorded once")
      view.put(BlabberRows.declared(id, view.stamp, None))
    }
    /** An id the record does not hold is named in vain. */
    def reinstate(id: String): Unit = view.get(BlabberKinds.DeclaredId, id).foreach(row => view.put(BlabberRows.declared(id, BlabberRows.declaredSince(row), None)))
    def remove(id: String): Unit = view.get(BlabberKinds.DeclaredId, id).foreach(row => view.put(BlabberRows.declared(id, BlabberRows.declaredSince(row), Some(view.stamp))))
    def ownsChatData(id: String): Boolean = named(view, id)
  }
}
