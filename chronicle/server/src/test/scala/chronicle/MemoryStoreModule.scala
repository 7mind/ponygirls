package chronicle

import cats.effect.{IO,Resource}
import chronicle.plugins.StoreProcess
import chronicle.storage.memory.MemoryStorage
import distage.*
import java.time.Clock
import ponygirls.storage.Store

private[chronicle] object MemoryStoreModule extends ModuleDef {
  tag(Store.Memory)
  make[StoreProcess].fromValue(new StoreProcess(Resource.pure(IO.pure(None)),
    (_,_,_) => Resource.eval(IO.raiseError(DomainError("not-built","the memory test module has no command archive")))))
  make[MemoryStorage].from { (config: Config,catalog: IndexProfileCatalog,clock: Clock,uploads: UploadPolicy,raws: RawStream.Policy,jobs: JobBudget) =>
    new MemoryStorage(config,catalog,clock,uploads,raws.epochWindowBytes,jobs)
  }
  make[ArchiveLifecycle].from((store: MemoryStorage) => store.lifecycle)
  make[SessionArchive].from((store: MemoryStorage) => store.archive: SessionArchive)
  make[SessionReads].from((store: MemoryStorage) => store.sessionReads)
  make[WorkerArchive].from((store: MemoryStorage) => store.workerArchive)
  make[RawStore].from((store: MemoryStorage) => store.raws)
  make[UploadStore].from((store: MemoryStorage) => store.uploads)
  make[SearchIndex].from((store: MemoryStorage) => store.search)
  make[ArchiveIndex].from((store: MemoryStorage) => store.archiveIndex)
  make[AccessEpochs].from((store: MemoryStorage) => store.epochs)
  make[Auth].from((store: MemoryStorage) => store.auth)
  make[RunAuthorization].from((store: MemoryStorage) => store.runAuthorization)
  make[ActivityIndex].from((store: MemoryStorage) => store.activity)
  make[CollectorProgressStore].from((store: MemoryStorage) => store.collectors)
  make[StorageMaintenance].from((store: MemoryStorage) => store.maintenance)
  make[ModelsMount].fromValue(ModelsMount.Absent("this storage keeps no readings of the models"))
  // The graph needs hints, but the memory archive does not yet supply them.
  make[ExpressionHintIndex].from { (config: Config) =>
    new DummyHints(HintTestData.Seed(Nil,Nil,Nil,config.users.filter(_.enabled).map(_.id),Set.empty,Set.empty)).index
  }
}
