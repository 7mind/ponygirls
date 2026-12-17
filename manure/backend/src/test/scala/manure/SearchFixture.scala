package manure

import cats.effect.IO
import distage.{Injector,ModuleDef,Tag}
import izumi.functional.bio.Error2
import java.time.Instant
import manure.storage.RootLease
import ponygirls.retrieval.{EmbeddingClient,EmbeddingService,RetrievalStore}
import ponygirls.runtime.{CheckedIO,CheckedIOError}

/** The fixture already owns the store, lease and model resources. Provision just the pure constructors of the
  * production module, including the same CheckedIO adapters, over those values or the case's faulting views. */
private[manure] object SearchFixture:
  private def get[A: Tag](inputs: ModuleDef): A = Injector().produceGet[A](new ModuleDef {
    include(SearchModule)
    include(inputs)
    make[Error2[CheckedIO]].from[CheckedIOError]
  }).use(value => value)

  private def reading(store: SearchStore,root: RootLease,config: Config,auth: Auth,clock: DomainClock,projection: SearchProjection,client: Option[EmbeddingClient]): ModuleDef =
    new ModuleDef {
      make[SearchStore].fromValue(store)
      make[RootLease].fromValue(root)
      make[Config].fromValue(config)
      make[Auth].fromValue(auth)
      make[DomainClock].fromValue(clock)
      make[SearchProjection].fromValue(projection)
      make[Option[EmbeddingClient]].fromValue(client)
    }

  def query(store: SearchStore,root: RootLease,config: Config,auth: Auth,clock: DomainClock,projection: SearchProjection,client: Option[EmbeddingClient]): Search =
    get[Search](reading(store,root,config,auth,clock,projection,client))

  def service(f: BackendFixture,store: SearchStore): SearchService[CheckedIO] =
    get[SearchService[CheckedIO]](reading(store,f.lease,f.config,f.auth,f.clock,new SearchProjection(f.config),None))

  def embedding(service: Option[EmbeddingService],settings: Option[EmbeddingSettings],store: SearchStore): SearchEmbedding =
    get[SearchEmbedding](new ModuleDef {
      make[Option[EmbeddingService]].fromValue(service)
      make[Option[EmbeddingSettings]].fromValue(settings)
      make[SearchStore].fromValue(store)
    })

  def worker(index: RetrievalStore,client: Option[EmbeddingClient],settings: Option[EmbeddingSettings],clock: IO[Instant] = SearchEmbedding.clock): SearchWorker =
    get[SearchWorker](new ModuleDef {
      make[RetrievalStore].fromValue(index)
      make[Option[EmbeddingClient]].fromValue(client)
      make[Option[EmbeddingSettings]].fromValue(settings)
      make[IO[Instant]].fromValue(clock)
    })
