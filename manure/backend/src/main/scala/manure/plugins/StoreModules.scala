package manure.plugins

import cats.effect.{IO,Resource}
import cats.effect.std.Semaphore
import distage.*
import izumi.distage.model.definition.Lifecycle
import java.time.Clock
import manure.*
import manure.storage.{RootLease,RootLeaseKind,StoreImport}
import manure.storage.clickhouse.{ClickHousePayloadSession,ClickHousePayloads,ClickHouseRootMigration,ClickHouseStorage,ClickHouseTransfer,StoreCollection,StoreRefusal}
import manure.storage.mongodb.{MongoPayloads,MongoRootMigration,MongoStorage,MongoTransfer,RootBindingChanged}
import manure.storage.memory.{MemoryMetadata,MemoryPayloads,MemoryRootBinding,MemoryRootMigration,MemoryStore}
import manure.storage.postgres.{PostgresPayloadSession,PostgresPayloads}
import ponygirls.clickhouse.{ClickHouseEngine,ClickHouseFailure,ClickHouseStart,ClickHouseWait,EngineConfig}
import ponygirls.mongodb.{MongoEndpoint,MongoFailure,MongoLimits,MongoStore}
import ponygirls.retrieval.postgres.PostgresManifestLedger
import ponygirls.runtime.{CatsIOInjector,DatabaseWait,JdbcDatabase,JdbcFailure,JdbcPoolSizing,StartFailure}
import ponygirls.storage.{Files,Store}

final class StoreProcess(val lease: RootLeaseKind,val await: IO[Unit],val connect: Resource[IO,ModuleDef],
  val persistent: Boolean)
/** Store-backed payload wiring. The lease holds the writer exclusion; the module binds [[Payloads]] in the
  * serving graph, where it can use the connected store. The choice is resolved before any database or root I/O. */
final class StoreFiles(val lease: Resource[IO,RootLease],val bindings: ModuleDef)
final class StoreFault(val signal: IO[Nothing])
private[manure] final class StoreCollector(val run: (IO[Unit],String => IO[Unit]) => IO[Nothing])
/** The PostgreSQL-specific diagnostics used by the PostgreSQL integration suites. */
final class PostgresDiagnostics(val database: JdbcTransactions,val search: PostgresSearch)
private final class StoreInputs(val config: Config,val serving: Boolean,val clickHouseLimits: EngineConfig => EngineConfig)

object StoreModules:
  private def line(text: String): Unit = System.err.println("manure " + text)
  private def connected[A: Tag](choice: Store.AxisChoiceDef,value: A): ModuleDef = new ModuleDef {
    tag(choice)
    make[A].fromValue(value)
  }
  private def resource[A](value: Resource[IO,A]): Lifecycle[IO,A] = Lifecycle.makePair(value.allocated)
  private val noCollector = new StoreCollector((_,_) => IO.never)
  private val noFault = new StoreFault(IO.never)
  private def fault(code: String): IO[Nothing] = IO.raiseError(DomainError(code))
  private def clickhouseConfig(config: Config): StoreConfig.ClickHouse = config.store match
    case section: StoreConfig.ClickHouse => section
    case _ => throw new IllegalStateException("manure invariant: expected ClickHouse configuration")

  val postgres: ModuleDef = new ModuleDef {
    tag(Store.Postgres)
    make[StoreProcess].from { (inputs: StoreInputs) =>
      val config = inputs.config
      val sizing = if inputs.serving then config.databasePool else JdbcPoolSizing.compatible(config.database.limits)
      new StoreProcess(RootLeaseKind.Exclusive,IO.interruptibleMany(DatabaseWait.await(config.database,config.databaseStartWait,line)),
        JdbcDatabase.service(config.database,sizing).map(connected(Store.Postgres,_)),persistent = true)
    }
    make[RootMigrationStore].fromResource((config: Config) => resource(PostgresRootMigration.resource(config)))
    make[JdbcTransactions].from[RuntimeTransactions]
    make[PostgresManifestLedger].from(() => PostgresSearch.ledger)
    make[PostgresSearch].from((ledger: PostgresManifestLedger,config: Config,projection: SearchProjection) => new PostgresSearch(ledger,config.indexingPolicy,projection))
    make[PostgresSearchStore].from { (database: JdbcTransactions,root: RootLease,search: PostgresSearch,pool: JdbcDatabase) =>
      new PostgresSearchStore(database,root,search,new UnleasedTransactions(pool))
    }
    make[Metadata].from[PostgresMetadata]
    make[SearchStore].using[PostgresSearchStore]
    make[RootBindingStore].from[PostgresRootBinding]
    make[Option[ModelMeasurements]].from((store: PostgresSearchStore) => Some(store): Option[ModelMeasurements])
    make[Option[PostgresDiagnostics]].from((database: JdbcTransactions,search: PostgresSearch) => Some(new PostgresDiagnostics(database,search)): Option[PostgresDiagnostics])
    make[Gate].from((permit: Semaphore[IO]) => Gate.single(permit))
    make[StoreFault].fromValue(noFault).tagged(Files.Filesystem)
    make[StoreCollector].fromValue(noCollector)
  }

  val clickhouse: ModuleDef = new ModuleDef {
    tag(Store.ClickHouse)
    make[StoreProcess].from { (inputs: StoreInputs) =>
      val section = clickhouseConfig(inputs.config)
      val engine = ClickHouseEngine.resource(inputs.clickHouseLimits(StoreCollection.engineConfig(inputs.config,section.endpoint)))
      new StoreProcess(RootLeaseKind.Shared,IO.interruptibleMany(ClickHouseWait.await(section.endpoint,section.startWait,line)),
        engine.flatMap { connectedEngine =>
          val session = if inputs.config.files == Files.InStore then ClickHousePayloadSession.resource(connectedEngine).map(Some(_))
            else Resource.pure[IO,Option[ClickHousePayloadSession]](None)
          session.map { payloads => new ModuleDef {
            include(connected(Store.ClickHouse,connectedEngine))
            make[Option[ClickHousePayloadSession]].fromValue(payloads)
          }}
        },persistent = true)
    }
    make[RootMigrationStore].fromResource { (config: Config) =>
      val endpoint = clickhouseConfig(config).endpoint
      resource(ClickHouseEngine.resource(EngineConfig.production(endpoint)).map(engine => new ClickHouseRootMigration(engine,endpoint): RootMigrationStore))
    }
    make[StoreImport].fromResource { (config: Config,root: RootLease) =>
      resource(ClickHouseEngine.resource(EngineConfig.production(clickhouseConfig(config).endpoint)).map(engine => new ClickHouseTransfer(engine,config,root): StoreImport))
    }
    make[ClickHouseStorage].from { (engine: ClickHouseEngine,root: RootLease,config: Config,session: Option[ClickHousePayloadSession]) =>
      new ClickHouseStorage(engine,root,config,Clock.systemUTC(),session)
    }
    make[Metadata].from((store: ClickHouseStorage) => store.metadata)
    make[SearchStore].from((store: ClickHouseStorage) => store.search)
    make[RootBindingStore].from((store: ClickHouseStorage) => store.binding)
    make[Option[ModelMeasurements]].fromValue(None)
    make[Option[PostgresDiagnostics]].fromValue(None)
    make[Gate].fromEffect(() => Gate.shared)
    make[StoreCollector].from { (engine: ClickHouseEngine,config: Config,root: Option[RootDirectories],provider: Option[RootAuthorityProvider],
      session: Option[ClickHousePayloadSession]) =>
      val collector = session.fold {
        val files = root.getOrElse(throw new IllegalStateException("missing filesystem collection root"))
        StoreCollection.filesystem(engine,config,files,provider)
      }(value => StoreCollection.stored(value,config))
      new StoreCollector(collector.run)
    }
    make[StoreFault].from { (engine: ClickHouseEngine,storage: ClickHouseStorage,session: Option[ClickHousePayloadSession]) =>
      val engineFault = engine.faulted *> IO.raiseError[Nothing](ClickHouseFailure(ClickHouseFailure.Kind.Fault))
      val rootFault = storage.fenced *> IO.raiseError[Nothing](StoreRefusal(StoreRefusal.Reason.RootBindingChanged))
      val faults = engineFault.race(rootFault).map(_.fold(identity,identity))
      new StoreFault(session.fold(faults)(value => faults.race(value.failed).map(_.fold(identity,identity))))
    }
  }

  private def mongoConfig(config: Config): StoreConfig.Mongo = config.store match
    case section: StoreConfig.Mongo => section
    case _ => throw new IllegalStateException("manure invariant: expected MongoDB configuration")

  val mongo: ModuleDef = new ModuleDef {
    tag(Store.Mongo)
    make[StoreProcess].from { (inputs: StoreInputs) =>
      val section = mongoConfig(inputs.config)
      val store = MongoStore.resource(section.endpoint,MongoLimits.production,"manure")
      val stored = inputs.config.files == Files.InStore
      val opened = store.evalTap(value => IO.whenA(stored)(IO.blocking(value.read(MongoTransfer.requireServingPlacement(_,true)))))
      new StoreProcess(RootLeaseKind.Shared,MongoReadiness.await(section.endpoint,section.startWait),
        opened.map(connected(Store.Mongo,_)),persistent = true)
    }
    make[RootMigrationStore].fromResource { (config: Config) =>
      val endpoint = mongoConfig(config).endpoint
      resource(MongoStore.resource(endpoint,MongoLimits.production,"manure").map(store => new MongoRootMigration(store,endpoint): RootMigrationStore))
    }
    make[StoreImport].fromResource { (config: Config,root: RootLease) =>
      resource(MongoTransfer.resource(config,root).map(value => value: StoreImport))
    }
    make[MongoStorage].from((store: MongoStore,root: RootLease,config: Config) => new MongoStorage(store,root,config,Clock.systemUTC()))
    make[Metadata].from((store: MongoStorage) => store.metadata)
    make[SearchStore].from((store: MongoStorage) => store.search)
    make[RootBindingStore].from((store: MongoStorage) => store.binding)
    make[Option[ModelMeasurements]].fromValue(None)
    make[Option[PostgresDiagnostics]].fromValue(None)
    make[Gate].fromEffect(() => Gate.shared)
    make[StoreCollector].fromValue(noCollector)
    make[StoreFault].from((store: MongoStorage) => new StoreFault(store.fenced *> fault("root-binding-changed")))
  }

  val memory: ModuleDef = new ModuleDef {
    tag(Store.Memory)
    make[StoreProcess].from { (_: StoreInputs) =>
      new StoreProcess(RootLeaseKind.Exclusive,IO.unit,Resource.pure(new ModuleDef {}),persistent = false)
    }
    make[MemoryStore].from(() => new MemoryStore(manure.storage.memory.MemoryChoices.asPostgres))
    make[MemoryMetadata]
    make[RootMigrationStore].fromResource((store: MemoryStore,config: Config) => resource(MemoryRootMigration.resource(store,config)))
    make[Metadata].using[MemoryMetadata]
    make[SearchStore].from((store: MemoryMetadata) => store.search)
    make[RootBindingStore].from[MemoryRootBinding]
    make[Option[ModelMeasurements]].from((store: MemoryMetadata) => Some(store.measurements): Option[ModelMeasurements])
    make[Option[PostgresDiagnostics]].fromValue(None)
    make[Gate].from((permit: Semaphore[IO]) => Gate.single(permit))
    make[StoreFault].fromValue(noFault)
    make[StoreCollector].fromValue(noCollector)
  }

  private val postgresFiles: ModuleDef = new ModuleDef {
    tag(Store.Postgres,Files.InStore)
    make[StoreFiles].from { (config: Config) =>
      val session = new PostgresPayloadSession(config)
      new StoreFiles(session.lease,new ModuleDef {
        tag(Store.Postgres,Files.InStore)
        make[PostgresPayloadSession].fromValue(session)
        make[Payloads].from[PostgresPayloads]
        make[StoreFault].from((session: PostgresPayloadSession) => new StoreFault(session.faulted))
      })
    }
  }
  private val mongoFiles: ModuleDef = new ModuleDef {
    tag(Store.Mongo,Files.InStore)
    make[StoreFiles].from { () =>
      new StoreFiles(Resource.make(IO(RootLease.processLocal()))(RootDirectories.close),new ModuleDef {
        tag(Store.Mongo,Files.InStore)
        make[Payloads].fromResource { (store: MongoStore, config: Config) =>
          resource[Payloads](MongoPayloads.serving(store,mongoConfig(config).endpoint,config.limits))
        }
      })
    }
  }
  private val clickHouseFiles: ModuleDef = new ModuleDef {
    tag(Store.ClickHouse,Files.InStore)
    make[StoreFiles].from { () =>
      // The store writer lease is acquired by ClickHouse's connected resource, before startup uses metadata.
      new StoreFiles(Resource.make(IO(RootLease.processLocal()))(RootDirectories.close),new ModuleDef {
        tag(Store.ClickHouse,Files.InStore)
        make[Payloads].from((storage: ClickHouseStorage) => storage.payloads)
      })
    }
  }
  private val memoryFiles: ModuleDef = new ModuleDef {
    tag(Store.Memory,Files.InStore)
    make[StoreFiles].from { () =>
      new StoreFiles(Resource.make(IO(RootLease.processLocal()))(RootDirectories.close),new ModuleDef {
        tag(Store.Memory,Files.InStore)
        make[Payloads].from[MemoryPayloads]
      })
    }
  }

  private val fileStores: ModuleDef = new ModuleDef {
    include(postgresFiles)
    include(mongoFiles)
    include(clickHouseFiles)
    include(memoryFiles)
  }
  /** Apply the placement limit to the serving graph so admission and advertised capabilities agree. */
  private[manure] def withPayloadLimits(config: Config): Config = config.store match
    case _: StoreConfig.ClickHouse if config.files == Files.InStore =>
      config.copy(limits=config.limits.copy(maxFileBytes=ClickHousePayloads.effectiveFileBytes(config.limits)))
    case _ => config

  def storeFiles(config: Config,activation: Activation): IO[StoreFiles] =
    CatsIOInjector().produceGet[StoreFiles](new ModuleDef {
      include(fileStores)
      make[Config].fromValue(config)
    },activation).use(IO.pure)

  val stores: ModuleDef = new ModuleDef {
    include(postgres)
    include(clickhouse)
    include(mongo)
    include(memory)
  }
  def process(config: Config,serving: Boolean,activation: Activation): IO[StoreProcess] =
    process(config,serving,activation,identity)

  private[manure] def process(config: Config,serving: Boolean,activation: Activation,clickHouseLimits: EngineConfig => EngineConfig): IO[StoreProcess] =
    CatsIOInjector().produceGet[StoreProcess](new ModuleDef {
      include(stores)
      make[StoreInputs].fromValue(new StoreInputs(config,serving,clickHouseLimits))
    },activation).use(IO.pure)

  def migration(config: Config,activation: Activation): Resource[IO,RootMigrationStore] =
    val graph = CatsIOInjector().produceGet[RootMigrationStore](new ModuleDef {
      include(stores)
      make[Config].fromValue(config)
    },activation)
    Resource.make(graph.acquire)(graph.release).evalMap(inner => graph.extract(inner).fold(identity,IO.pure))

  private[manure] def transfer(config: Config,activation: Activation,root: RootLease): Resource[IO,StoreImport] =
    val graph = CatsIOInjector().produceGet[StoreImport](new ModuleDef {
      include(stores)
      make[Config].fromValue(config)
      make[RootLease].fromValue(root)
    },activation)
    Resource.make(graph.acquire)(graph.release).evalMap(inner => graph.extract(inner).fold(identity,IO.pure))

/** Fixed storage error categories; never log a driver error, credential, or server statement. */
object StorageWiring:
  val known: StartFailure.Known = ClickHouseStart.known.orElse {
    case failure: MongoFailure => (failure.code,failure.code)
    case failure: StoreRefusal => (failure.code,failure.code)
    case _: RootBindingChanged => ("root-binding-changed","root-binding-changed")
  }
  def failure(error: Throwable): Boolean = error.isInstanceOf[JdbcFailure] || known.isDefinedAt(error)
  def laterParts(write: String => Unit): LaterParts = new LaterParts(
    error => ponygirls.storage.StorageFailure.code(error).orElse(Option.when(failure(error))(StartFailure.classify(error,known).code)),write)
