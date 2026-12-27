package chronicle.plugins

import chronicle.*
import chronicle.storage.clickhouse.ClickHouseSelectedStore
import distage.*
import ponygirls.auth.sso.SignInProviders
import ponygirls.runtime.CheckedIO
import ponygirls.storage.Store

/** Registered for the ClickHouse axis, which the public selector admits (storage/clickhouse/ClickHouseRelease.scala). */
private[chronicle] object ClickHouseStore extends ModuleDef {
  tag(Store.ClickHouse)
  make[StoreLaunch].from { (file: ConfigFile, settings: NativeStoreSettings) => settings match {
    case selected: NativeStoreSettings.ClickHouse => ClickHouseSelectedStore.launch(file, selected, ClickHouseSelectedStore.Schedule.production)
    case _ => throw DomainError("config", "the ClickHouse store requires its own settings")
  }}
  make[ArchiveLifecycle].from((store: ClickHouseSelectedStore) => store.lifecycle)
  make[SessionArchive].from((store: ClickHouseSelectedStore) => store.archive)
  make[SessionReads].from((store: ClickHouseSelectedStore) => store.reads)
  make[WorkerArchive].from((store: ClickHouseSelectedStore) => WorkerArchive(store.archive))
  make[RawStore].from((store: ClickHouseSelectedStore, policy: RawStream.Policy) => store.raw(policy))
  make[UploadStore].from((store: ClickHouseSelectedStore, policy: UploadPolicy) => store.uploads(policy))
  make[SearchIndex].from { (store: ClickHouseSelectedStore, settings: SearchDoor.SharedIndex, clock: java.time.Clock) =>
    store.search(settings, clock)
  }.tagged(SearchDoor.Shared)
  make[ArchiveIndex].from { (store: ClickHouseSelectedStore, settings: SearchDoor.SharedIndex, clock: java.time.Clock) =>
    store.archiveIndex(settings, clock)
  }.tagged(SearchDoor.Shared)
  make[AccessEpochs].from((store: ClickHouseSelectedStore) => store.epochs)
  make[Auth].from((store: ClickHouseSelectedStore, jobs: JobBudget, clock: java.time.Clock, providers: SignInProviders[CheckedIO]) => store.auth(jobs, clock, providers))
  make[RunAuthorization].from((store: ClickHouseSelectedStore, auth: Auth) => store.authorization(auth))
  make[ClickHouseSelectedStore.Activity].from((store: ClickHouseSelectedStore, clock: java.time.Clock) => store.activity(clock))
  make[ActivityIndex].from((activity: ClickHouseSelectedStore.Activity) => activity.index)
  make[ExpressionHintIndex].from((activity: ClickHouseSelectedStore.Activity) => activity.hints)
  make[CollectorProgressStore].from((store: ClickHouseSelectedStore) => store.collectors)
  make[StorageMaintenance].from((store: ClickHouseSelectedStore) => store.maintenance)
  make[ModelsMount].fromValue(ModelsMount.Absent("this storage keeps no readings of the models"))
}
