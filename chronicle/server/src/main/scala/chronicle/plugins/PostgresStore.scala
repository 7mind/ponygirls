package chronicle.plugins

import cats.effect.{IO,Resource}
import chronicle.*
import distage.*
import java.sql.Connection
import java.util.concurrent.atomic.AtomicReference
import ponygirls.retrieval.AdoptedManifest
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
  make[ServingModels].from { (measurements: ModelMeasurements,recorder: ponygirls.retrieval.ModelRecorder,identity: EmbeddingIdentity,config: Config,lifecycle: PostgresLifecycle,timing: ModelsTiming,logger: logstage.IzLogger) =>
    new ServingModels(measurements,recorder,identity,ponygirls.retrieval.AnnotationModel(config.annotation.model,config.annotation.revision,config.annotation.requestPolicy.identity),() => lifecycle.adopted,timing,
      line => IO(logger.log(izumi.logstage.api.Log.Level.Warn)(izumi.logstage.api.Log.Message.raw(line))))
  }
  make[ModelsMount].from { (models: ServingModels) => ModelsMount.Mounted(models): ModelsMount }
  make[Auth].from { (db: Database,config: Config,jobs: JobBudget,clock: java.time.Clock) => new Auth(db,config,jobs,clock) }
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
  private def waited(file: ConfigFile): Resource[IO,() => Option[AdoptedManifest]] =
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

  private def command(config: Config,resolution: EmbeddingResolution,told: String => Unit): Resource[IO,CommandArchive] =
    Resource.make(stage("database",IO.blocking(PostgresLifecycle.command(config,resolution,told))))(archive => IO.blocking(archive.close()))
      .map(archive => new CommandArchive(archive.lifecycle,archive.declaration,
        (candidates,print) => archive.count(candidates).run(_ => (),print),archive.fill,archive.verify.run))
}
