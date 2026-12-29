package chronicle.plugins

import cats.effect.{IO,Resource}
import chronicle.*
import chronicle.storage.files.{DiskImmutableBytes,RootBinding}
import distage.*
import izumi.distage.model.definition.Lifecycle
import java.sql.Connection
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.sso.SignInProviders
import ponygirls.retrieval.AdoptedManifest
import ponygirls.runtime.CheckedIO
import ponygirls.runtime.DatabaseWait
import ponygirls.runtime.StartFailure.stage
import ponygirls.storage.Store
import scala.util.control.NonFatal

private[chronicle] object PostgresStore extends ModuleDef {
  tag(Store.Postgres)
  make[StoreProcess].from { (file: ConfigFile) => new StoreProcess(waited(file),Some(command)) }
  make[Database].fromResource[DatabaseResource]
  // The embedding identity is the process's own value, as its configuration is: `Main` resolves it before the graph.
  make[PostgresLifecycle].from { (db: Database,config: Config,identity: EmbeddingIdentity) => new PostgresLifecycle(db,config,identity.resolution,identity.told) }
  make[ArchiveLifecycle].using[PostgresLifecycle]
  // The dashboard's Models view is mounted where the storage keeps the models' readings, as PostgreSQL does: its loop
  // and its plane are of the adoption that the archive's start of this process answers once it has succeeded.
  make[ModelsTiming].fromValue(ModelsTiming.production)
  make[ModelMeasurements].from { (db: Database,catalog: IndexProfileCatalog,timing: ModelsTiming) => new ModelMeasurements(db,catalog.preferred,timing.probeDeadline,timing.readDeadline) }
  make[ServingModels].from { (measurements: ModelMeasurements,recorder: ponygirls.retrieval.ModelRecorder,identity: EmbeddingIdentity,config: Config,catalog: IndexProfileCatalog,lifecycle: PostgresLifecycle,timing: ModelsTiming,logger: logstage.IzLogger) =>
    val ann = config.annotation
    val profileId = Option.when(ann.hasDistinctProfileIdentity)(s"${ann.model} (${catalog.preferred.profile.take(16)})")
    new ServingModels(measurements,recorder,identity,ponygirls.retrieval.AnnotationModel(ann.effectiveModel,ann.effectiveRevision,ann.effectivePolicy,profileId),() => lifecycle.adopted,timing,
      line => IO(logger.log(izumi.logstage.api.Log.Level.Warn)(izumi.logstage.api.Log.Message.raw(line))))
  }
  make[ModelsMount].from { (models: ServingModels) => ModelsMount.Mounted(models): ModelsMount }
  make[Auth].from { (db: Database,config: Config,jobs: JobBudget,clock: java.time.Clock,providers: SignInProviders[CheckedIO]) => new Auth(db,config,jobs,clock,providers) }
  make[RevisionLayoutPolicy].fromValue(RevisionLayoutPolicy.production)
  make[PostgresArchive]
  make[SessionArchive].from[PostgresArchive]
  make[SessionReads].from { (archive: PostgresArchive) => archive }
  make[RawStore].from { (archive: PostgresArchive) => archive }
  make[SearchIndex].from[PostgresSearch].tagged(SearchDoor.Legacy)
  make[PostgresManifestSearch].tagged(SearchDoor.Shared)
  make[SearchIndex].using[PostgresManifestSearch].tagged(SearchDoor.Shared)
  make[ArchiveIndex].from[PostgresArchiveIndex].tagged(SearchDoor.Legacy)
  make[ArchiveIndex].from { (archive: PostgresArchive,config: Config,settings: SearchDoor.SharedIndex,clock: java.time.Clock) =>
    val lookup=new PostgresArchiveIndex(archive.db,archive,config)
    new ManifestArchiveDoor(ManifestArchiveRanks.postgres(archive,config.indexingPolicy,settings,clock),lookup.producerSessions)
  }.tagged(SearchDoor.Shared)
  make[ActivityIndex].from { (db: Database,clock: java.time.Clock,config: Config) => new PostgresActivity(db,clock,ActivityClaimOrderView.of(config)) }
  make[ExpressionHintIndex].from[PostgresExpressionHintIndex]
  make[WorkerArchive].from { (db: Database,config: Config,layout: RevisionLayoutPolicy,raws: RawStream.Policy,logger: logstage.IzLogger) => WorkerArchive(new PostgresArchive(db.background,config,layout,raws,logger)) }
  make[CollectorProgressStore].from[PostgresCollectorProgressStore]
  make[AccessEpochs].from[PostgresEpochs]
  make[RunAuthorization].from[PostgresRunAuthorization]
  make[UploadStore].from[PostgresUploads]
  make[StorageMaintenance].from { (db: Database,logger: logstage.IzLogger,clock: java.time.Clock) => new PostgresMaintenance(db.maintenance,logger,clock) }

  /** One session before the pool: the read reuses the wait's answer. The wait publishes the connection where the
    * finalizer can find it even if cancellation arrives as the wait returns. Neither a read nor its failure retries
    * the wait; the connection closes before the reported identity is asked. */
  private[plugins] def waited(file: ConfigFile): Resource[IO,() => Option[AdoptedManifest]] =
    Resource.make(IO(new AtomicReference[Option[Connection]](None)))(answered => IO.blocking(answered.get.foreach(connection => try connection.close() catch { case NonFatal(_) => () })))
      .evalMap(answered => stage("database-wait",IO.interruptibleMany {
        val connection=DatabaseWait.connection(file.jdbcConfig,file.databaseStartWait,line => System.err.println("chronicle " + line))
        answered.set(Some(connection))
        connection
      })).evalMap(connection => stage("identity",IO.blocking {
        // Every PostgreSQL entry point must pass through this probe, including future database commands.
        PostgresTransferFence.admit(connection,file.databaseLimits)
        () => EmbeddingLedger.saved(connection,file.databaseLimits)
      }))

  private[plugins] def command(config: Config,resolution: EmbeddingResolution,told: String => Unit): Resource[IO,CommandArchive] =
    Resource.make(stage("database",IO.blocking(PostgresLifecycle.command(config,resolution,told))))(archive => IO.blocking(archive.close()))
      .map(archive => new CommandArchive(archive.lifecycle,archive.declaration,
        (candidates,print) => archive.count(candidates).run(_ => (),print),archive.fill,archive.verify.run))
}

/** DARK: nothing includes this module (`StoreModules.production` does not); a test, or a later unit, overrides the
  * PostgreSQL bindings with it. It serves an archive that was INSTALLED on a Files placement from PostgreSQL, and it
  * adds no way to install one: the pin is the caller's independent value, `NativeStoreSettings.read` supplies none, and
  * nothing here infers it from the directory, the archive or the database.
  *
  * The one checked source opener, [[PostgresFileWrites.openSource]], is a resource of the graph that every adapter
  * depends on: the ordinary archive and the raw store over it, uploads, the worker's archive, maintenance and the
  * lifecycle that bootstraps and upkeeps all take the opened [[PostgresFileWrites.External]], so no adapter exists, and
  * no writer can start, before the lease was granted. A wrong or busy or stamped root, or a source that stands Frozen,
  * Cancelling or Retired, refuses the graph and delivers nothing. The shard gate has a session pool of its own
  * (`PostgresFilePlacement.Gate`); maintenance is the file placement's (`PostgresMaintenance.external`) and its reclaim
  * of unnamed bytes stays disarmed: a transfer never arms it. `command` takes the same lease around the ordinary
  * command's archive, before that archive exists.
  *
  * The process's `waited` probe still ends before the graph starts and still refuses a fenced source on its own; it
  * is no substitute for the lease. */
private[chronicle] object PostgresFilesStore {
  /** The independent inputs of the lease: where to look, which root (complete, even for an empty archive) and the
    * fence bindings matching the database. */
  final class Selection(val location: DiskImmutableBytes.Location,val pin: RootBinding,val bindings: PostgresTransferFence.Bindings)

  private final class Lease(db: Database,selection: Selection) extends Lifecycle.FromPair[IO,PostgresFileWrites.External] {
    def acquire: IO[(PostgresFileWrites.External,IO[Unit])] =
      PostgresFileWrites.openSource(selection.location,selection.pin,db,selection.bindings).allocated
  }
  private final class Sessions(config: Config,profiles: IndexProfileCatalog) extends Lifecycle.FromPair[IO,PostgresFilePlacement.Gate] {
    def acquire: IO[(PostgresFilePlacement.Gate,IO[Unit])] = IO.blocking {
      val sessions=new Database(config,profiles)
      (new PostgresFilePlacement.Gate(sessions),IO.blocking(sessions.close()))
    }
  }

  /** The overriding bindings for `StoreModules.production`, PostgreSQL's choice only. */
  def apply(selection: Selection): Module = new ModuleDef {
    tag(Store.Postgres)
    make[Selection].fromValue(selection)
    make[PostgresFileWrites.External].fromResource[Lease]
    make[PostgresFilePlacement.Gate].fromResource[Sessions]
    make[StoreProcess].from { (file: ConfigFile,chosen: Selection) =>
      new StoreProcess(PostgresStore.waited(file),Some((config: Config,resolution: EmbeddingResolution,told: String => Unit) => enclosed(config,chosen)(PostgresStore.command(config,resolution,told))))
    }
    make[PostgresLifecycle].from { (lease: PostgresFileWrites.External,db: Database,config: Config,identity: EmbeddingIdentity) =>
      new PostgresLifecycle(db,config,identity.resolution,identity.told)
    }
    make[PostgresArchive].from { (selected: PostgresFileWrites.External,db: Database,config: Config,layout: RevisionLayoutPolicy,raws: RawStream.Policy,logger: logstage.IzLogger,gate: PostgresFilePlacement.Gate) =>
      selected.archive(db,config,layout,raws,logger,gate)
    }
    make[WorkerArchive].from { (selected: PostgresFileWrites.External,db: Database,config: Config,layout: RevisionLayoutPolicy,raws: RawStream.Policy,logger: logstage.IzLogger,gate: PostgresFilePlacement.Gate) =>
      WorkerArchive(selected.archive(db.background,config,layout,raws,logger,gate))
    }
    make[UploadStore].from { (selected: PostgresFileWrites.External,db: Database,config: Config,policy: UploadPolicy,gate: PostgresFilePlacement.Gate) =>
      selected.uploads(db,config,policy,gate)
    }
    make[StorageMaintenance].from { (selected: PostgresFileWrites.External,db: Database,logger: logstage.IzLogger,clock: java.time.Clock,gate: PostgresFilePlacement.Gate) =>
      PostgresMaintenance.external(db.maintenance,logger,clock,new PostgresFileWrites.Staging(selected,gate),armUnnamedReclaim=false)
    }
  }

  /** An ordinary command's archive, inside the lease of its own: the probe database is not the service pool (the
    * command's archive opens that), and the lease ends after the archive has been closed. */
  private[plugins] def enclosed(config: Config,selection: Selection)(archive: Resource[IO,CommandArchive]): Resource[IO,CommandArchive] =
    for {
      probe <- Resource.fromAutoCloseable(IO.blocking(new Database(config,IndexProfileCatalog.current(config))))
      _ <- PostgresFileWrites.openSource(selection.location,selection.pin,probe,selection.bindings)
      opened <- archive
    } yield opened
}
