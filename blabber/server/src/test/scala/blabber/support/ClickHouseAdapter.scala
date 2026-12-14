package blabber.support

import blabber.auth.Standing
import blabber.http.{Backend, StorageLeg, TestClock}
import blabber.storage.{BlabberStorage, ChatStore}
import blabber.storage.clickhouse.{ClickHouseBlabberStorage, StepHook, StoreAdmissions, StoreShape}
import cats.effect.{IO, Resource}
import java.time.Clock
import ponygirls.auth.IndexingPolicy
import ponygirls.auth.clickhouse.AccountKinds
import ponygirls.clickhouse.{ClickHouseEngine, EngineConfig, Engines, KeyRange, OwnedServer, RecordingWire, TestDatabase}
import ponygirls.retrieval.EmbeddingSpace
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.runtime.AdmissionConfig
import scala.concurrent.duration.*

/** Blabber's storage on ClickHouse (`blabber.storage.clickhouse`) as the contract suites' fourth leg: for each case a
  * database of its own on the ClickHouse server the runner owns (`nix/tests/with-owned-clickhouse.py`, started by
  * `blabber/scripts/test-clickhouse.sh`), an engine of its own over it, and the storage laid out by its own
  * `migrate`. The engine is closed and the database removed when the case ends. Without the runner's server a case
  * fails here: it never skips.
  *
  * '''The store's shape in the suites''' ([[Shape]]) is small where production's is large, so that the cases cross
  * what the adapter does in pages and in buckets: a bucket of 16 sequences (1 024 in production: no case of the
  * contract stores 1 024 messages in a room, so with production's bucket nearly no line that names a bucket would
  * run), a page of 5 participants and of 7 messages (256 in production), and a part of one row for retention (256).
  * Its two other values are those of the suites' engines and services: production's answers of an engine
  * ([[config]]) and the fixture's limit of a body, which a store of a case is laid out with.
  * The production values are held by the storage's own suite (`ClickHouseStorageSuite`).
  *
  * '''The bound of a case''' on this leg is five minutes (owner decision Q297; [[bound]]), where the three other
  * legs' is 60 s: every unit of work costs a commit of the engine here and every read a statement. Its heaviest
  * cases, measured (`blabber/README.md`, "The storage on ClickHouse"): the accounts' table of every route against
  * every kind of caller, 476 requests with a reading of the chat and of the account rows around each, 200 s at a
  * moderate load of the host and near the bound at a heavy one; 1 001 posts one after another, 116 to 141 s. */
object ClickHouseAdapter extends StoreAdapter {
  val label = "clickhouse"
  override val bound: FiniteDuration = 5.minutes
  /** The bound of the contract's case of 1 001 posts one after another
    * ([[blabber.application.RoomListContract.UnreadCap]]) on this leg, and of no other case and no other leg. Owner
    * decision Q604 (2026-12-12): a case of a ClickHouse leg that exceeds its limit in an otherwise passing run gets
    * about three times its largest measured time, stated beside it with the measurements. What the case took against
    * the leg's five minutes (a case is cut at its bound, so the two failures are lower limits of its time):
    *
    * {{{
    * where run                                                              load of the host   seconds
    * the lane on the host (blabber/README.md, "The storage on ClickHouse")  53 to 140          116 to 141
    * the check blabber-clickhouse-jvm, first build of 2026-12-12's wave 16  not recorded       302.8: beyond 300, the check failed
    * the check blabber-clickhouse-jvm, first build of 2026-12-12's wave 17  100 to 160         301.6: beyond 300, the check failed
    * the same check rebuilt once in each wave                               20 to 40 (wave 17) passed (the time of a passing case is not printed)
    * }}} */
  val UnreadCapBound: FiniteDuration = 15.minutes
  override val bounds: Map[String, FiniteDuration] = Map(blabber.application.RoomListContract.UnreadCap -> UnreadCapBound)
  val Shape: StoreShape = StoreShape(bucket = 16, participantPage = 5, messagePage = 7, expiryPart = 1,
    maxAnswerBytes = EngineConfig.ProductionAnswerBytes, bodyBytes = Fixtures.limits.bodyBytes)

  def database: Resource[IO, TestDatabase] = Resource.make(IO.blocking(new TestDatabase(OwnedServer.required)))(database => IO.blocking(database.close()))
  /** Production's bounds of an engine, with the suites' short pause between the attempts of a commit in doubt. */
  def config(database: TestDatabase): EngineConfig = Engines.config(database, Engines.Units)
  /** An engine over the database: a writer of its own, as a process is. It makes no table. */
  def engine(database: TestDatabase): Resource[IO, ClickHouseEngine] = ClickHouseEngine.resource(config(database))
  def engine(database: TestDatabase, config: EngineConfig): Resource[IO, ClickHouseEngine] = ClickHouseEngine.resource(config)
  /** An engine whose statements are recorded. */
  def recorded(database: TestDatabase): Resource[IO, (ClickHouseEngine, RecordingWire)] =
    Resource.eval(IO(new RecordingWire(database.wire()))).flatMap(wire => Engines.over(database, Engines.Units, wire).map(_ -> wire))
  /** The index without an embedding profile under `indexing`: the server without an endpoint. */
  def index(indexing: IndexingPolicy): ClickHouseRetrieval = ClickHouseBlabberStorage.index(Fixtures.Projection, None, indexing)
  /** The admissions of a storage in the suites. Its engine's two are production's of an engine, which the suites'
    * engines are built with ([[config]]): 8 units that only read at once and 64 waiting, 64 units that may write
    * waiting. The storage's own two are small, so that a case reaches them: 64 pulls at once (a step of one room's
    * sessions takes 127, which the case of a step at its size raises this for), and 4 places for the background's
    * units that only read, 64 waiting for one. A serving process's are `StoreAdmissions.production`, held by the
    * storage's own suite. */
  val Admissions: StoreAdmissions =
    StoreAdmissions(AdmissionConfig(8, 64, 30.seconds), AdmissionConfig(1, 64, 30.seconds), pulls = 64, background = AdmissionConfig(4, 64, 30.seconds))
  /** The storage over `engine`, not yet laid out. */
  def storage(engine: ClickHouseEngine, standing: Standing, indexing: IndexingPolicy = IndexingPolicy.defaults, clock: Clock = Clock.systemUTC(),
    shape: StoreShape = Shape, admissions: StoreAdmissions = Admissions, hook: StepHook = StepHook.None): ClickHouseBlabberStorage =
    new ClickHouseBlabberStorage(engine, index(indexing), standing, clock, shape, admissions, hook)
  /** A storage of a test without an account system, laid out, on a database and an engine of its own. */
  def migrated(indexing: IndexingPolicy, shape: StoreShape = Shape): Resource[IO, ClickHouseBlabberStorage] =
    database.flatMap(engine(_)).evalMap { engine => val built = storage(engine, NoAccounts, indexing, shape = shape); built.migrate.as(built) }
  def store(indexing: IndexingPolicy): Resource[IO, ChatStore] = migrated(indexing).map(_.chat)
  def searchRestart(from: IndexingPolicy, to: IndexingPolicy, space: EmbeddingSpace): Resource[IO, (BlabberStorage, IO[BlabberStorage])] =
    database.flatMap(engine(_)).evalMap { held =>
      def opening(policy: IndexingPolicy) = ClickHouseBlabberStorage.opening(held, Fixtures.Projection, policy, NoAccounts, Shape, Admissions, StepHook.None)
      opening(from).unprofiled.map(_ -> opening(to).profiled(space, _ => ()))
    }
  /** The test store under the storage's steps and under every unit of work the case's service makes
    * ([[HeldSteps.held]]): the storage writes the acknowledgements of its pulls in steps, so a failure that a case
    * arms for a unit of work that may write meets a step, as on the legs of the test store. Nothing holds the
    * steps. */
  override def around[S <: ChatStore](inside: ChatStore => S): Resource[IO, (ChatStore, S)] =
    database.flatMap(engine(_)).evalMap(ClickHouseHeld.built(_)).map { (storage, steps) => val held = steps.held(storage.chat, inside); (held, held.inner) }

  /** The storage composition over `engine` as the routes of a case stand on it: laid out by its own `migrate`, on the
    * routes' clock, judging by the routes' published configuration. */
  def backend(engine: ClickHouseEngine): Backend = new Backend {
    def create(clock: TestClock, standing: Standing): Resource[IO, BlabberStorage] =
      Resource.eval { val built = storage(engine, standing, clock = clock); built.migrate.as(built) }
  }
  /** The same composition with `steps` in the steps of its pulls. */
  def backend(engine: ClickHouseEngine, steps: HeldSteps): Backend = new Backend {
    def create(clock: TestClock, standing: Standing): Resource[IO, BlabberStorage] =
      Resource.eval { val built = storage(engine, standing, clock = clock, hook = steps); steps.of(built); built.migrate.as(built) }
  }
  /** How many rows of one account kind a page of [[accountRows]] holds: more than a case leaves. */
  private val AccountPage = 1000
  /** Every row of the account adapter's kinds in one state of the store, as text: what an account unit could have
    * written. One statement for all the kinds (a range each in one call of the engine), and one more for each kind
    * that holds more than a page: a case that compares the rows before and after each of several hundred requests
    * pays for this read twice a request. */
  def accountRows(engine: ClickHouseEngine): IO[String] = engine.read { view =>
    def shown(rows: Vector[ponygirls.clickhouse.Row]): Vector[String] = rows.map(row => s"${row.key}=${row.body}|${row.columns}")
    val first = view.getAll(Nil, AccountKinds.All.map(kind => KeyRange(kind, "", None, AccountPage, reverse = false))).ranges
    AccountKinds.All.zip(first).map { (kind, page) =>
      def from(last: Vector[ponygirls.clickhouse.Row], found: Vector[String]): Vector[String] =
        if (last.size < AccountPage) found else {
          val next = view.range(KeyRange(kind, "", Some(last.last.key), AccountPage, reverse = false))
          from(next, found ++ shown(next))
        }
      kind + ":" + from(page, shown(page)).mkString("|")
    }.mkString("\n")
  }
}

/** The ClickHouse composition on an owned database, as the storage contracts' leg. */
object ClickHouseLeg extends StorageLeg {
  val label = "clickhouse"
  override val bound: FiniteDuration = ClickHouseAdapter.bound
  /** No unit of this store deletes the row of an account id that chat data has named (owner decision Q294). */
  override val keepsIdentities: Boolean = true
  def backend: Resource[IO, Backend] = ClickHouseAdapter.database.flatMap(ClickHouseAdapter.engine(_)).map(ClickHouseAdapter.backend)
  /** How long a unit of [[exclusive]] waits for a place before the engine refuses it. */
  private val Wait = 10.seconds
  /** An engine with one place for a unit that only reads and, as every engine, one for a unit that may write, each
    * with a short wait. A unit that only reads and began a second such unit and waited for it would wait for its own
    * place until the readers' admission refuses the second (`admission-timeout`); a unit that may write and began a
    * second such unit would wait for itself in the writers' queue until that refuses it. What this engine cannot
    * refuse is a unit that only reads begun inside a unit that may write: the two have places of their own. That a
    * chat unit makes no such unit is held where the engine's statements are counted (`ClickHouseStorageSuite`: an
    * operation of a caller whose credential is a row sends one opening read). */
  def exclusive: Resource[IO, Backend] = ClickHouseAdapter.database.flatMap { database =>
    val config = ClickHouseAdapter.config(database)
    ClickHouseAdapter.engine(database, config.copy(readers = AdmissionConfig(1, config.readers.maxQueued, Wait), writers = config.writers.copy(queueTimeout = Wait)))
  }.map(ClickHouseAdapter.backend)
}
