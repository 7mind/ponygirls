package manure.plugins

import manure.*
import cats.effect.{IO,Resource}
import cats.effect.std.Semaphore
import distage.*
import izumi.distage.plugins.PluginDef
import ponygirls.runtime.{DatabaseWait,JdbcDatabase,JdbcFailure,JdbcPoolSizing,StartFailure}
import ponygirls.retrieval.EmbeddingClient
import ponygirls.retrieval.postgres.PostgresManifestLedger
import manure.storage.{ConfinedDirectory,RootLease,RootLeaseKind}
import ponygirls.auth.PasswordHasher

final class RuntimeTransactions(database: JdbcDatabase,root: RootLease) extends JdbcTransactions:
  def transaction[A](body: java.sql.Connection => A): IO[A] = database.transaction(c => root.run(body(c)))
  override lazy val background: JdbcTransactions = new RuntimeTransactions(database.background,root)

/** The process's transactions WITHOUT the payload root's lease, on the same two admissions of its pool: the request
  * admission, and `background` the background one. They are for units of work that touch neither the catalogue nor a
  * file of the payload root, and the Models view's are the only ones ([[PostgresSearchStore]]): a unit here neither
  * waits for a body that holds the lease nor makes one wait.
  */
final class UnleasedTransactions(database: JdbcDatabase) extends JdbcTransactions:
  def transaction[A](body: java.sql.Connection => A): IO[A] = database.transaction(body)
  override lazy val background: JdbcTransactions = new UnleasedTransactions(database.background)

/** The production graph's services. `metadata`, `searchStore` and `binding` are the storage ports the services and
  * start-up use; `database` and `postgres` are their PostgreSQL side, which the suites about PostgreSQL itself reach
  * through the started graph. `embedding` is the embedding service of the server and, from the end of its start on,
  * the binding of it: where a status view reads the manifest in use, its source and its state. `measurements` is
  * what the store keeps for the Models view of the dashboard, and `models` that view of the server: its loop, which
  * `serve` runs beside the sweeper and the indexing worker, and the plane the routes answer with.
  */
final class RuntimeServices(val artifacts: Artifacts,val http: Http,val search: Search,
  val projection: SearchProjection,val worker: SearchWorker,val database: JdbcTransactions,val accounts: Accounts,
  val metadata: Metadata,val searchStore: SearchStore,val postgres: PostgresSearch,val binding: RootBindingStore,
  val embedding: SearchEmbedding,val measurements: ModelMeasurements,val models: ServingModels)

/** Wiring picks the storage adapter (storage ports plan, R6), and PostgreSQL is the only one: what a start acquires
  * of the store before the graph, the graph's binding of it, the store of the root-identity commands and which
  * failures are the store's own. `Main` keeps the order and the stage names and names no backend.
  */
object StorageWiring:
  /** Returns once the store accepts work, within the configured start wait; its report lines go to stderr. */
  def await(config: Config): IO[Unit] =
    IO.interruptibleMany(DatabaseWait.await(config.database,config.databaseStartWait,line => System.err.println("manure " + line)))
  /** The process's one pool (restart-robustness spec §5) as the graph's binding of it: the configured sizing for
    * `serve`, the compatible one for `migrate`. */
  def pool(config: Config,recover: Boolean): Resource[IO,ModuleDef] =
    JdbcDatabase.service(config.database,if recover then config.databasePool else JdbcPoolSizing.compatible(config.database.limits))
      .map(database => new ModuleDef { make[JdbcDatabase].fromValue(database) })
  /** The store `config` reaches, as `plan-root-identity` and `migrate-root-identity` use it. */
  def migration(config: Config): Resource[IO,RootMigrationStore] = PostgresRootMigration.resource(config)
  /** The kind of the root lease under which the selected store's units of work run (`RootDirectories.resource`).
    * PostgreSQL keeps the exclusive kind, one body at a time: its units of `Metadata` run one at a time in the
    * database in any case, and its other units and its file work between units go on waiting for each other as they
    * did. A store whose units make their statements inside the body takes the shared kind, with the gate's. */
  def lease: RootLeaseKind = RootLeaseKind.Exclusive
  /** Whether `error` is a failure of the store itself rather than a refusal with a domain code: the wiring's answer
    * for the store it selected, which names the stage of a start that fails outside every stage. PostgreSQL's own
    * failures are the JDBC runtime's and carry no class; the wiring of a store that classifies its failures
    * (`ponygirls.storage.StorageFailure`) answers for those. Whatever the stage, the line's code is the failure's own:
    * the class's code for a classified failure (`StartFailure`). */
  def failure(error: Throwable): Boolean = error.isInstanceOf[JdbcFailure]
  /** What becomes of a failure in a later part of an operation that stands ([[LaterParts]]), for the selected store:
    * its classified failures and its own failure type are the store's, under the code a start's line would give
    * them, and `write` takes the line. PostgreSQL removes everything in one unit, so nothing is ever written there. */
  def laterParts(write: String => Unit): LaterParts = new LaterParts(
    error => ponygirls.storage.StorageFailure.code(error).orElse(Option.when(failure(error))(StartFailure.classify(error,PartialFunction.empty).code)),write)

/** Explicit plugin graph, no native classpath scanning or handwritten constructor
  * forwarding. Lifecycle resources are acquired once by Main in dependency order;
  * the same graph is planned by tests and the installed executable.
  */
object ManurePlugin extends PluginDef:
  make[Limits].from((config: Config) => config.limits)
  make[Option[EmbeddingSettings]].from((config: Config) => config.embedding)
  make[DomainClock].fromValue(SystemDomainClock)
  make[Faults].fromValue(NoFaults)
  make[Auth]
  make[Vector[UserConfig]].from((config: Config) => config.users)
  make[Option[AccountsConfig]].from((config: Config) => config.accounts)
  make[PasswordHasher].fromValue(PasswordHasher.Pbkdf2)
  make[JdbcTransactions].from[RuntimeTransactions]
  // The embedding service is acquired by Main for the life of the server (`serve` only) and bound here to the manifest
  // a start decides on; the one client of queries and of the worker is the binding's. The ledger of the manifests is
  // the index's own, in the same database and transactions.
  make[SearchEmbedding]
  make[Option[EmbeddingClient]].from((embedding: SearchEmbedding) => embedding.client)
  make[PostgresManifestLedger].from(() => PostgresSearch.ledger)
  make[SearchProjection]
  make[PostgresSearch].from((ledger: PostgresManifestLedger,config: Config,projection: SearchProjection) => new PostgresSearch(ledger,config.indexingPolicy,projection))
  make[Metadata].from[PostgresMetadata]
  // One object is the search side of the store and what the store keeps for the Models view.
  make[PostgresSearchStore].from { (database: JdbcTransactions,root: RootLease,search: PostgresSearch,pool: JdbcDatabase) =>
    new PostgresSearchStore(database,root,search,new UnleasedTransactions(pool))
  }
  make[SearchStore].using[PostgresSearchStore]
  make[ModelMeasurements].using[PostgresSearchStore]
  // The Models view on the process's own clock, with the loop's lines where the indexing events go.
  make[ServingModels].from { (measurements: ModelMeasurements,embedding: SearchEmbedding) =>
    new ServingModels(measurements,embedding,IO.realTimeInstant,duration => IO.sleep(duration),line => IO(System.err.println("manure " + line)))
  }
  make[RootBindingStore].from[PostgresRootBinding]
  make[Payloads].from[FilesystemPayloads]
  // The gate's kind goes with the store, as the lease's does (`StorageWiring.lease`): beside the PostgreSQL adapters
  // the single kind, both of whose sides take the one permit the process makes.
  make[Gate].from((permit: Semaphore[IO]) => Gate.single(permit))
  make[LaterParts].fromValue(StorageWiring.laterParts(line => System.err.println(line)))
  make[Artifacts]
  make[Accounts]
  make[AccountPlane].from { (metadata: Metadata,auth: Auth,accounts: Accounts,gate: ponygirls.auth.CredentialGate,hasher: PasswordHasher,clock: DomainClock,config: Config) =>
    new AccountPlane(metadata,auth,accounts,gate,hasher,clock,config.loginRatePerMinutePerIp)
  }
  make[Catalogue]
  make[Search]
  // The indexing worker on the background admission (restart-robustness spec §5), which the store's `indexing` uses;
  // requests stay on the request admission.
  make[SearchWorker].from { (store: SearchStore,client: Option[EmbeddingClient],settings: Option[EmbeddingSettings]) =>
    new SearchWorker(store.indexing,client,settings)
  }
  make[Http]
  make[RuntimeServices]
