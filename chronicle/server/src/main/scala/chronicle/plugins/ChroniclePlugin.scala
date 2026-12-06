package chronicle.plugins
import chronicle.*
import chronicle.api.IndexingSettings
import distage.*
import izumi.distage.plugins.PluginDef
import cats.effect.IO
import org.http4s.client.Client

object ChroniclePlugin extends PluginDef {
  make[logstage.IzLogger].fromValue(logstage.IzLogger())
  make[IndexProfileCatalog].from { (config: Config) => IndexProfileCatalog.current(config) }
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
  make[ArchiveDeclaration].from { (config: Config,catalog: IndexProfileCatalog) => ArchiveDeclaration.of(config,catalog) }
  make[JobBudget].from { (clock: java.time.Clock) => new JobBudget(JobLimits.production,clock) }
  make[Auth].from { (db: Database,config: Config,jobs: JobBudget,clock: java.time.Clock) => new Auth(db,config,jobs,clock) }
  make[RevisionLayoutPolicy].fromValue(RevisionLayoutPolicy.production)
  make[PostgresArchive]
  make[SessionArchive].from[PostgresArchive]
  make[SessionReads].from { (archive: PostgresArchive) => archive }
  make[RawStore].from { (archive: PostgresArchive) => archive }
  make[SearchIndex].from[PostgresSearch]
  make[ArchiveIndex].from[PostgresArchiveIndex]
  make[SemanticLegBudget].fromValue(SemanticLegBudget.production)
  make[LexicalRanking].fromValue(LexicalRanking.production)
  make[ActivityIndex].from { (db: Database,clock: java.time.Clock,config: Config) => new PostgresActivity(db,clock,ActivityClaimOrderView.of(config)) }
  make[cats.effect.kernel.Clock[IO]].fromValue(cats.effect.Clock[IO])
  make[ModelTelemetryClock].from[JavaModelTelemetryClock]
  make[ModelTelemetry].fromEffect { (clock: ModelTelemetryClock) => ModelTelemetry.make(clock) }
  make[ModelAdmission].fromEffect { (config: Config) => ModelAdmission.make(config.indexing) }
  make[IndexingSettings].from { (config: Config) =>
    val capacity=config.indexing
    IndexingSettings(capacity.annotationSessions,capacity.embeddingRequests,capacity.embeddingBatchSize)
  }
  make[ModelUsageView]
  make[ExpressionHintIndex].from[PostgresExpressionHintIndex]
  make[ModelHttp.Statuses].from { (config: Config) => ModelHttp.Statuses.of(config) }
  // The one recorder of the process's model calls, whose marks its three model clients tell (ModelMarks).
  make[ponygirls.retrieval.ModelRecorder].from { () => new ponygirls.retrieval.ModelRecorder(ponygirls.retrieval.MonotonicNanos.system) }
  make[ModelMarks].from { (recorder: ponygirls.retrieval.ModelRecorder) => ModelMarks.of(recorder) }
  make[ModelHttp]
  make[ProblemPassageAnnotator].from[OpenAIProblemPassageAnnotator]
  make[Embedder].from[OpenAIEmbedder]
  make[Worker.FailureBackoff].fromValue(Worker.FailureBackoff.production)
  make[Worker.Leases].fromValue(Worker.Leases.production)
  make[WorkerArchive].from { (db: Database,config: Config,layout: RevisionLayoutPolicy,raws: RawStream.Policy,logger: logstage.IzLogger) => WorkerArchive(new PostgresArchive(db.background,config,layout,raws,logger)) }
  make[Worker].from { (archive: WorkerArchive,annotator: ProblemPassageAnnotator,embedder: Embedder,config: Config,profiles: IndexProfileCatalog,
      admission: ModelAdmission,logger: logstage.IzLogger,backoff: Worker.FailureBackoff,snapshots: SnapshotAdmission,leases: Worker.Leases) =>
    new Worker(archive.archive,annotator,embedder,config,profiles,admission,logger,backoff,snapshots,leases)
  }
  make[java.time.Clock].fromValue(java.time.Clock.systemUTC())
  make[CollectorProgressStore].from[PostgresCollectorProgressStore]
  make[CollectorProgress]
  make[AccessEpochs].from[PostgresEpochs]
  make[Application]
  make[OperationRecord]
  make[Mcp]
  make[RunAuthorization].from[PostgresRunAuthorization]
  make[McpRunTools].from[LiveMcpRunTools]
  make[ModelConfig].from { (config: Config) => config.annotation }
  make[McpTestModel].from[OpenAIMcpTestModel]
  make[McpRunClock].from[SystemMcpRunClock]
  make[Http.SocketLiveness].fromValue(Http.SocketLiveness.production)
  make[Http.WebRoot].from { () => Http.WebRoot(sys.env.get("CHRONICLE_WEB_ROOT")) }
  make[VersionedWire]
  make[McpTestWire]
  make[McpRunPageEncoding].from { (wire: McpTestWire) => wire }
  make[McpTestRuns].fromResource[McpTestRunsResource]
  make[BrowserControlAdmission].fromResource[BrowserControlResource]
  make[SnapshotAdmission].fromResource[SnapshotAdmissionResource]
  make[UploadPolicy].fromValue(UploadPolicy.production)
  make[UploadStore].from[PostgresUploads]
  make[RawStream.Policy].fromValue(RawStream.Policy.production)
  make[RawStream]
  make[StorageMaintenance].from { (db: Database,logger: logstage.IzLogger) => new PostgresMaintenance(db.maintenance,logger) }
  make[EpochMaintenance].fromResource[EpochMaintenanceResource]
  make[BrowserRpc]
  make[Http]
  make[RuntimeServices].addDependency[EpochMaintenance]
}
