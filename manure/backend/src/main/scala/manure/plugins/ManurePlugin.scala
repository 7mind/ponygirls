package manure.plugins

import manure.*
import cats.effect.IO
import cats.effect.std.Semaphore
import distage.*
import izumi.distage.plugins.PluginDef
import ponygirls.runtime.JdbcDatabase
import ponygirls.retrieval.EmbeddingClient
import ponygirls.retrieval.postgres.PostgresRetrieval
import manure.storage.{ConfinedDirectory,RootLease}
import ponygirls.auth.PasswordHasher

final class RuntimeTransactions(database: JdbcDatabase,root: RootLease) extends JdbcTransactions:
  def transaction[A](body: java.sql.Connection => A): IO[A] = database.transaction(c => root.run(body(c)))
  override lazy val background: JdbcTransactions = new RuntimeTransactions(database.background,root)

/** The production graph's services. `metadata` and `searchStore` are the storage ports the services use; `database`
  * and `postgres` are their PostgreSQL side, for the bootstrap that `Main` runs in transactions of its own.
  */
final class RuntimeServices(val artifacts: Artifacts,val http: Http,val search: Search,
  val projection: SearchProjection,val worker: SearchWorker,val database: JdbcTransactions,val accounts: Accounts,
  val metadata: Metadata,val searchStore: SearchStore,val postgres: PostgresSearch)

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
  make[PostgresRetrieval].from(PostgresSearch.retrieval)
  make[SearchProjection]
  make[PostgresSearch]
  make[Metadata].from[PostgresMetadata]
  make[SearchStore].from[PostgresSearchStore]
  make[Payloads].from[FilesystemPayloads]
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
