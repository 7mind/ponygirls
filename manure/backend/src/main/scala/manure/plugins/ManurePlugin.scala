package manure.plugins

import manure.*
import cats.effect.IO
import distage.{ModuleDef,TagKK}
import izumi.distage.plugins.PluginDef
import ponygirls.runtime.{CheckedIO,JdbcDatabase}
import ponygirls.retrieval.EmbeddingClient
import manure.storage.RootLease
import manure.storage.postgres.PostgresTransfer
import ponygirls.auth.{AccountFailure,PasswordHasher}
import ponygirls.storage.{Files,StorageFailure}

final class RuntimeTransactions(database: JdbcDatabase,root: RootLease) extends JdbcTransactions:
  def transaction[A](body: java.sql.Connection => A): IO[A] = database.transaction(c => root.run { PostgresTransfer.requireActive(c); body(c) })
  override lazy val background: JdbcTransactions = new RuntimeTransactions(database.background,root)

/** The process's transactions WITHOUT the payload root's lease, on the same two admissions of its pool: the request
  * admission, and `background` the background one. They are for units of work that touch neither the catalogue nor a
  * file of the payload root, and the Models view's are the only ones ([[PostgresSearchStore]]): a unit here neither
  * waits for a body that holds the lease nor makes one wait.
  */
final class UnleasedTransactions(database: JdbcDatabase) extends JdbcTransactions:
  def transaction[A](body: java.sql.Connection => A): IO[A] = database.transaction { c => PostgresTransfer.requireActive(c); body(c) }
  override lazy val background: JdbcTransactions = new UnleasedTransactions(database.background)

/** The selected store's existing authenticated read. Only declared refusals enter the checked channel. */
private[manure] final class ArtifactCatalogueRows(artifacts: Artifacts) extends CatalogueRows[CheckedIO]:
  def select(identity: Identity,selection: CataloguePolicy.Selection): CheckedIO[CatalogueFailure,Vector[Artifact]] =
    IO.defer(artifacts.catalogue(identity,selection)).map[Either[CatalogueFailure,Vector[Artifact]]](Right(_)).recover {
      case refused: DomainError => Left(refused)
      case refused: AccountFailure => Left(refused)
      case refused: StorageFailure => Left(refused)
    }

/** The production graph's services and the storage ports the service starts through. */
final class RuntimeServices(val artifacts: Artifacts,val catalogue: Catalogue[CheckedIO],val http: Http,val search: Search,
  val projection: SearchProjection,val worker: SearchWorker,val accounts: Accounts,
  val metadata: Metadata,val searchStore: SearchStore,val binding: RootBindingStore,
  val embedding: SearchEmbedding,val measurements: Option[ModelMeasurements],val models: ServingModels,
  val storeFault: StoreFault,val postgresDiagnostics: Option[PostgresDiagnostics],val payloads: Payloads,private[manure] val storeCollector: StoreCollector)

/** Explicit plugin graph, no native classpath scanning or handwritten constructor
  * forwarding. Lifecycle resources are acquired once by Main in dependency order;
  * the same graph is planned by tests and the installed executable.
  */
object ManurePlugin extends PluginDef:
  include(StoreModules.stores)
  make[Limits].from((config: Config) => config.limits)
  make[Option[EmbeddingSettings]].from((config: Config) => config.embedding)
  make[DomainClock].fromValue(SystemDomainClock)
  make[Faults].fromValue(NoFaults)
  make[Auth]
  make[Vector[UserConfig]].from((config: Config) => config.users)
  make[Option[AccountsConfig]].from((config: Config) => config.accounts)
  make[PasswordHasher].fromValue(PasswordHasher.Pbkdf2)
  // The embedding service is acquired by Main for the life of the server (`serve` only) and bound here to the manifest
  // a start decides on; the one client of queries and of the worker is the binding's. The ledger of the manifests is
  // the index's own, in the same database and transactions.
  make[SearchEmbedding]
  make[Option[EmbeddingClient]].from((embedding: SearchEmbedding) => embedding.client)
  make[SearchProjection]
  make[ServingModels].from { (measurements: Option[ModelMeasurements],embedding: SearchEmbedding) =>
    new ServingModels(measurements,embedding,IO.realTimeInstant,duration => IO.sleep(duration),line => IO(System.err.println("manure " + line)))
  }
  make[Payloads].from[FilesystemPayloads].tagged(Files.Filesystem)
  make[LaterParts].fromValue(StorageWiring.laterParts(line => System.err.println(line)))
  include(ArtifactModule)
  make[Accounts]
  make[AccountPlane].from { (metadata: Metadata,auth: Auth,accounts: Accounts,gate: ponygirls.auth.CredentialGate,hasher: PasswordHasher,clock: DomainClock,config: Config) =>
    new AccountPlane(metadata,auth,accounts,gate,hasher,clock,config.loginRatePerMinutePerIp)
  }
  private[manure] def catalogueTime(clock: DomainClock): CheckedIO[Nothing,Double] = IO(Right(clock.now))
  private def catalogue[F[+_,+_]: TagKK]: ModuleDef = new ModuleDef {
    make[Catalogue[F]].from[Catalogue.Impl[F]]
  }
  make[CheckedIO[Nothing,Double]].from((clock: DomainClock) => catalogueTime(clock))
  make[CatalogueRows[CheckedIO]].from[ArtifactCatalogueRows]
  include(catalogue[CheckedIO])
  make[Search]
  // The indexing worker on the background admission (restart-robustness spec §5), which the store's `indexing` uses;
  // requests stay on the request admission.
  make[SearchWorker].from { (store: SearchStore,client: Option[EmbeddingClient],settings: Option[EmbeddingSettings]) =>
    new SearchWorker(store.indexing,client,settings)
  }
  make[Http]
  make[RuntimeServices]
