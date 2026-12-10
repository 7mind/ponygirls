package blabber

import blabber.auth.Standing
import blabber.domain.ConfigFault
import blabber.storage.{BlabberStorage, MemoryBlabberStorage, PostgresBlabberStorage, PostgresTransfer, StoreOpening, TransferDigest}
import blabber.storage.clickhouse.{ClickHouseBlabberStorage, ClickHouseTransfer, Places, StepHook, StoreAdmissions, StoreCollection, StoreShape}
import blabber.storage.mongodb.{MongoBlabberStorage, MongoStart, MongoTransfer}
import cats.effect.{IO, Resource}
import cats.syntax.all.*
import distage.*
import izumi.distage.model.definition.Lifecycle
import java.time.Clock
import ponygirls.auth.AccountFailure
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, ClickHouseWait, EngineConfig}
import ponygirls.mongodb.MongoStore
import ponygirls.retrieval.{AdoptedManifest, EmbeddingSpace, ManifestLedger, RetrievalError}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.retrieval.mongodb.MongoRetrieval
import ponygirls.runtime.{DatabaseWait, JdbcDatabase, JdbcPoolSizing}
import ponygirls.storage.Store

/** What the store modules are given by `Main`: the configuration, the rule by which a chat unit of work judges its
  * caller (from the account reads of its own unit: on PostgreSQL the shared tables are in the chat database, on the
  * chat transaction's connection; on ClickHouse the account rows are in the engine's table, read through the unit's
  * view), and whether the process serves (`migrate` opens PostgreSQL's compatible pool on use). */
final class StoreInputs(val config: Config, val standing: Standing, val serving: Boolean, val adjustEngine: EngineConfig => EngineConfig)

/** What ends a serving process from below the ports: fails when the store can no longer be continued from. The
  * ClickHouse engine says so when its log contradicts itself or when it cannot tell what became of a unit whose block it
  * sent (`store-fault`: every unit fails from then on, and the service must stop); PostgreSQL and memory have no such
  * state, and their signal never ends. */
final class StoreFault(val signal: IO[Nothing])

/** The wait for the store to answer, bounded (stage `database-wait`): a value of its own, run by `Main` before the
  * store's pool or engine is acquired, so that cancelling a start cancels the wait. */
final class StoreReadiness(val await: IO[Unit])

/** The selected store, opened for the process before its index has a profile: the store as a start opens its index
  * (its storages, each laid out as a start lays it out, and its record of the embedding manifests its index was built
  * with), and what ends a serving process from below the ports. */
private[blabber] final class Opened(val opening: StoreOpening, signalled: StoreFault, collected: StoreCollector) {
  def fault: IO[Nothing] = signalled.signal
  def collection: Option[StoreCollection] = collected.value
}
private[blabber] final class StoreCollector(val value: Option[StoreCollection])

/** One module a store, tagged with its choice on [[Store]]: the pool or the engine as a resource, the opening of its
  * storage, the fault signal. A store is first waited for, bounded (stage `database-wait`), and then opened (stage
  * `database`); the report lines of the wait and the stages are the same for every store, the codes are each store's.
  * The storage itself is built by the opening, since it depends on the embedding profile that a start learns only
  * after the store is laid out ([[StoreOpening]]). */
object StoreModules {
  private def waitLine(line: String): Unit = System.err.println(s"${Main.Service} $line")

  /** What a start on ClickHouse says of a store whose account rows, and whose index, are of a layout this binary does
    * not know: fixed text, nothing of a row. */
  private val AccountsOfAnotherLayout = "the account rows are of another layout"
  private val IndexOfAnotherLayout = "the index is of another layout"

  private def resource[A](acquired: Resource[IO, A]): Lifecycle[IO, A] = Lifecycle.makePair(acquired.allocated)

  /** The process's one pool: serving, the configured sizing; `migrate`, the compatible pool opened on use. */
  private def poolSizing(section: PostgresqlConfig, serving: Boolean): JdbcPoolSizing =
    if (serving) section.pool else JdbcPoolSizing.compatible(section.database.limits)

  private def section[A](inputs: StoreInputs)(select: PartialFunction[StoreConfig, A]): A =
    select.applyOrElse(inputs.config.store, _ => throw new IllegalStateException("start invariant: the selected store's section is bound for the store the configuration selects"))

  val postgres: ModuleDef = new ModuleDef {
    tag(Store.Postgres)
    make[StoreReadiness].from { (inputs: StoreInputs) =>
      val postgresql = section(inputs) { case StoreConfig.Postgresql(found) => found }
      new StoreReadiness(Main.stage("database-wait", IO.interruptibleMany(DatabaseWait.await(postgresql.database, postgresql.startWait, waitLine))))
    }
    make[JdbcDatabase].fromResource { (inputs: StoreInputs) =>
      val postgresql = section(inputs) { case StoreConfig.Postgresql(found) => found }
      resource(JdbcDatabase.service(postgresql.database, poolSizing(postgresql, inputs.serving)).adaptError(Main.staged("database")))
    }
    make[PostgresTransfer].from((database: JdbcDatabase) => new PostgresTransfer(database))
    make[StoreOpening].from((database: JdbcDatabase, inputs: StoreInputs) =>
      PostgresBlabberStorage.opening(database, inputs.config.retrieval.policy, inputs.config.indexing, inputs.standing))
    make[StoreFault].fromValue(new StoreFault(IO.never))
    make[StoreCollector].fromValue(new StoreCollector(None))
  }

  val clickhouse: ModuleDef = new ModuleDef {
    tag(Store.ClickHouse)
    // The engine's bounds are its production values but for its two admissions, which are the storage's: as many
    // units that only read, units that may write and pulls may wait as the listener takes connections
    // (`maxConnections`), since every attached session and every live socket holds one.
    make[StoreAdmissions].from((inputs: StoreInputs) => StoreAdmissions.production(inputs.config.maxConnections))
    make[EngineConfig].from((inputs: StoreInputs, admissions: StoreAdmissions) =>
      admissions.over(inputs.adjustEngine(EngineConfig.production(section(inputs) { case StoreConfig.ClickHouse(found) => found }.endpoint))))
    make[StoreReadiness].from { (inputs: StoreInputs) =>
      val found = section(inputs) { case StoreConfig.ClickHouse(found) => found }
      new StoreReadiness(Main.stage("database-wait", IO.interruptibleMany(ClickHouseWait.await(found.endpoint, found.startWait, waitLine))))
    }
    make[ClickHouseEngine].fromResource { (bounds: EngineConfig) =>
      resource(ClickHouseEngine.resource(bounds).adaptError(Main.staged("database")))
    }
    make[Places].from((admissions: StoreAdmissions) => new Places(admissions.background))
    make[StoreOpening].from { (engine: ClickHouseEngine, inputs: StoreInputs, bounds: EngineConfig, admissions: StoreAdmissions, readers: Places) =>
      val config = inputs.config
      // The store's shape is production's for the engine's answer bound and the body limit. Nothing is put into the
      // steps of the pulls.
      val store = ClickHouseBlabberStorage.openingWithBackground(engine, config.retrieval.policy, config.indexing, inputs.standing,
        StoreShape.production(bounds.maxAnswerBytes, config.limits.bodyBytes), admissions, StepHook.None, readers)
      // The account adapter and the index refuse rows of a layout this binary does not know by failures of their own
      // (`ClickHouseAccounts.initialize`; `ClickHouseRetrieval.OtherLayout`), which a start would call `internal`. Here
      // each is named as chat rows of another layout are: a fault of the configuration.
      val named: PartialFunction[Throwable, Throwable] = {
        case AccountFailure("config") => ConfigFault(AccountsOfAnotherLayout)
        case RetrievalError("config", ClickHouseRetrieval.OtherLayout, _) => ConfigFault(IndexOfAnotherLayout)
      }
      new StoreOpening {
        def unprofiled: IO[BlabberStorage] = store.unprofiled.adaptError(named)
        def saved: IO[Option[AdoptedManifest]] = store.saved
        def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] = store.profiled(space, record).adaptError(named)
      }
    }
    make[TransferTarget].from { (engine: ClickHouseEngine, inputs: StoreInputs, bounds: EngineConfig) =>
      val endpoint = bounds.endpoint
      val uri = endpoint.uri
      val port = if (uri.getPort < 0) "" else ":" + uri.getPort
      val name = s"${uri.getScheme}://${uri.getHost.toLowerCase(java.util.Locale.ROOT)}$port/${endpoint.database}"
      new TransferTarget(name, new ClickHouseTransfer(engine, ClickHouseBlabberStorage.index(inputs.config.retrieval.policy, None, inputs.config.indexing),
        StoreShape.production(bounds.maxAnswerBytes, inputs.config.limits.bodyBytes)))
    }
    make[StoreCollector].from((engine: ClickHouseEngine, readers: Places) => new StoreCollector(Some(new StoreCollection(engine, readers))))
    make[StoreFault].from((engine: ClickHouseEngine) => new StoreFault(engine.faulted *> IO.raiseError(ClickHouseFailure(ClickHouseFailure.Kind.Fault))))
  }

  val mongo: ModuleDef = new ModuleDef {
    tag(Store.Mongo)
    make[MongodbConfig].from((inputs: StoreInputs) => section(inputs) { case StoreConfig.Mongodb(found) => found })
    make[StoreReadiness].from((config: MongodbConfig) => new StoreReadiness(Main.stage("database-wait",
      MongoStart.await(config.endpoint, config.startWait, Main.Service, waitLine))))
    make[MongoStore].fromResource((config: MongodbConfig) =>
      resource(MongoStart.resource(config.endpoint, config.startWait, Main.Service).adaptError(Main.staged("database"))))
    make[TransferTarget].from { (store: MongoStore, config: MongodbConfig) =>
      val id = config.endpoint.identity
      val cluster = TransferDigest.hex(TransferDigest.hash((id.hosts.sorted.distinct :+ id.replicaSet.getOrElse("")).mkString("\n")))
      val scheme = if (id.srv) "mongodb+srv" else "mongodb"
      new TransferTarget(s"$scheme://replica-$cluster/${id.database}", new MongoTransfer(store))
    }
    make[StoreOpening].from { (store: MongoStore, inputs: StoreInputs) =>
      val opening = MongoBlabberStorage.opening(store, inputs.config.retrieval.policy, inputs.config.indexing, inputs.standing)
      val named: PartialFunction[Throwable, Throwable] = {
        case AccountFailure("config") => ConfigFault(AccountsOfAnotherLayout)
        case RetrievalError("config", MongoRetrieval.OtherLayout, _) => ConfigFault(IndexOfAnotherLayout)
      }
      new StoreOpening {
        def unprofiled: IO[BlabberStorage] = opening.unprofiled.adaptError(named)
        def saved: IO[Option[AdoptedManifest]] = opening.saved
        def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] = opening.profiled(space, record).adaptError(named)
      }
    }
    make[StoreFault].fromValue(new StoreFault(IO.never))
    make[StoreCollector].fromValue(new StoreCollector(None))
  }

  val memory: ModuleDef = new ModuleDef {
    tag(Store.Memory)
    make[StoreOpening].from((inputs: StoreInputs) => MemoryBlabberStorage.opening(Clock.systemUTC(), inputs.standing, inputs.config.retrieval.policy, inputs.config.indexing))
    make[StoreReadiness].fromValue(new StoreReadiness(IO.unit))
    make[StoreFault].fromValue(new StoreFault(IO.never))
    make[StoreCollector].fromValue(new StoreCollector(None))
  }

  /** The module of the stores this service has, for `inputs` to select from by an activation ([[activation]]). */
  val stores: ModuleDef = new ModuleDef {
    include(postgres)
    include(clickhouse)
    include(mongo)
    include(memory)
    make[Opened]
  }

  private[blabber] def requireCollection(config: Config): Unit = config.store match {
    case _: StoreConfig.ClickHouse => ()
    case _ => throw ConfigFault("collect-store requires storage: clickhouse")
  }

  /** The activation of the store the configuration selects: the only place that turns `storage` into a choice. */
  def activation(config: Config): Activation = config.store match {
    case _: StoreConfig.Postgresql => Store.activation(Store.Postgres)
    case _: StoreConfig.Mongodb => Store.activation(Store.Mongo)
    case _: StoreConfig.ClickHouse => Store.activation(Store.ClickHouse)
    case StoreConfig.Memory => Store.activation(Store.Memory)
  }
}
