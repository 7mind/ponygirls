package chronicle.plugins

import cats.effect.Resource
import chronicle.*
import chronicle.storage.memory.{MemoryManifestSearch,MemoryStorage}
import distage.*
import java.time.Clock
import ponygirls.auth.sso.SignInProviders
import ponygirls.runtime.CheckedIO
import ponygirls.storage.Store

private[chronicle] object MemoryStore extends ModuleDef {
  tag(Store.Memory)
  make[StoreProcess].fromValue(new StoreProcess(Resource.pure(() => None),None))
  make[PasswordHashes].tagged(PasswordInput.InMemory).from[PasswordHashes.Dummy]
  make[MemoryStorage].from { (config: Config,catalog: IndexProfileCatalog,clock: Clock,uploads: UploadPolicy,raws: RawStream.Policy,jobs: JobBudget,passwords: PasswordHashes) =>
    new MemoryStorage(config,catalog,clock,uploads,raws.epochWindowBytes,jobs,passwords)
  }
  make[ArchiveLifecycle].from((store: MemoryStorage) => store.lifecycle)
  make[SessionArchive].from((store: MemoryStorage) => store.archive: SessionArchive)
  make[SessionReads].from((store: MemoryStorage) => store.sessionReads)
  make[WorkerArchive].from((store: MemoryStorage) => store.workerArchive)
  make[RawStore].from((store: MemoryStorage) => store.raws)
  make[UploadStore].from((store: MemoryStorage) => store.uploads)
  make[SearchIndex].from((store: MemoryStorage) => store.search).tagged(SearchDoor.Legacy)
  make[MemoryManifestSearch].from { (store: MemoryStorage,settings: SearchDoor.SharedIndex,clock: Clock) =>
    new MemoryManifestSearch(store,settings.within,clock)
  }.tagged(SearchDoor.Shared)
  make[SearchIndex].using[MemoryManifestSearch].tagged(SearchDoor.Shared)
  make[ArchiveIndex].from((store: MemoryStorage) => store.archiveIndex).tagged(SearchDoor.Legacy)
  make[ArchiveIndex].from { (store: MemoryStorage,settings: SearchDoor.SharedIndex,clock: Clock) =>
    new ManifestArchiveDoor(ManifestArchiveRanks.memory(store,settings,clock),store.archiveIndex.producerSessions)
  }.tagged(SearchDoor.Shared)
  make[AccessEpochs].from((store: MemoryStorage) => store.epochs)
  make[Auth].from((store: MemoryStorage,config: Config,jobs: JobBudget,providers: SignInProviders[CheckedIO]) => store.authFor(config,jobs,providers))
  make[RunAuthorization].from((store: MemoryStorage,auth: Auth) => store.authorize(auth,store.epochs))
  make[ActivityIndex].from((store: MemoryStorage) => store.activity)
  make[CollectorProgressStore].from((store: MemoryStorage) => store.collectors)
  make[StorageMaintenance].from((store: MemoryStorage) => store.maintenance)
  make[ModelsMount].fromValue(ModelsMount.Absent("this storage keeps no readings of the models"))
  make[ExpressionHintIndex].from((store: MemoryStorage) => store.hints)
}
