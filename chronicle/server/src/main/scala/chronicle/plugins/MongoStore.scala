package chronicle.plugins

import chronicle.*
import chronicle.storage.mongodb.MongoSelectedStore
import distage.*
import java.time.Clock
import ponygirls.storage.Store

/** Supplied only by the owned-process tests, not by the shipped store registry. */
private[chronicle] object MongoStore extends ModuleDef {
  tag(Store.Mongo)
  make[StoreLaunch].from((selected: NativeStoreSettings) => MongoSelectedStore.launch(selected))
  make[ArchiveLifecycle].from((selected: MongoSelectedStore) => selected.storage: ArchiveLifecycle)
  make[SessionArchive].from((selected: MongoSelectedStore) => selected.storage: SessionArchive)
  make[SessionReads].from((selected: MongoSelectedStore) => selected.storage: SessionReads)
  make[WorkerArchive].from((selected: MongoSelectedStore) => WorkerArchive(selected.storage))
  make[RawStore].from { (selected: MongoSelectedStore, policy: RawStream.Policy) => selected.storage.raws(policy.epochWindowBytes) }
  make[UploadStore].from { (selected: MongoSelectedStore, config: Config, policy: UploadPolicy) => selected.storage.uploads(config, policy) }
  make[SearchIndex].from { (selected: MongoSelectedStore, settings: SearchDoor.SharedIndex, clock: Clock) =>
    selected.search(settings, clock)
  }.tagged(SearchDoor.Shared)
  make[ArchiveIndex].from { (selected: MongoSelectedStore, config: Config, settings: SearchDoor.SharedIndex, clock: Clock) =>
    selected.archiveIndex(config, settings, clock)
  }.tagged(SearchDoor.Shared)
  make[AccessEpochs].from((selected: MongoSelectedStore) => selected.storage: AccessEpochs)
  make[RunAuthorization].from((selected: MongoSelectedStore) => selected.storage: RunAuthorization)
  make[Auth].from { (selected: MongoSelectedStore, config: Config, jobs: JobBudget, clock: Clock) =>
    Auth.over(selected.storage.accounts, selected.storage.mutations, config, jobs, clock)
  }
  make[ActivityIndex].from { (selected: MongoSelectedStore, config: Config, clock: Clock) =>
    selected.storage.activity(ActivityClaimOrderView.of(config), clock): ActivityIndex
  }
  make[CollectorProgressStore].from((selected: MongoSelectedStore) => selected.storage.collectors)
  make[ExpressionHintIndex].from { (selected: MongoSelectedStore, config: Config, clock: Clock) =>
    selected.storage.hints(ActivityClaimOrderView.of(config), clock)
  }
  make[StorageMaintenance].from((selected: MongoSelectedStore) => selected.storage.maintenance)
  make[ModelsMount].fromValue(ModelsMount.Absent("this storage keeps no readings of the models"))
}
