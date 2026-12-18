package chronicle.plugins
import chronicle.*
import chronicle.api.IndexingSettings
import distage.*
import izumi.distage.plugins.PluginDef
import cats.effect.IO

object ChroniclePlugin extends PluginDef {
  make[logstage.IzLogger].fromValue(logstage.IzLogger())
  make[IndexProfileCatalog].from { (config: Config) => IndexProfileCatalog.current(config) }
  make[ArchiveDeclaration].from { (config: Config,catalog: IndexProfileCatalog) => ArchiveDeclaration.of(config,catalog) }
  make[JobBudget].from { (clock: java.time.Clock) => new JobBudget(JobLimits.production,clock) }
  make[SemanticLegBudget].fromValue(SemanticLegBudget.production)
  make[LexicalRanking].fromValue(LexicalRanking.production)
  make[cats.effect.kernel.Clock[IO]].fromValue(cats.effect.Clock[IO])
  make[ModelTelemetryClock].from[JavaModelTelemetryClock]
  make[ModelTelemetry].fromEffect { (clock: ModelTelemetryClock) => ModelTelemetry.make(clock) }
  make[ModelAdmission].fromEffect { (config: Config) => ModelAdmission.make(config.indexing) }
  make[IndexingSettings].from { (config: Config) =>
    val capacity=config.indexing
    IndexingSettings(capacity.annotationSessions,capacity.embeddingRequests,capacity.embeddingBatchSize)
  }
  make[ModelUsageView]
  make[ModelHttp.Statuses].from { (config: Config) => ModelHttp.Statuses.of(config) }
  // The one recorder of the process's model calls, whose marks its three model clients tell (ModelMarks).
  make[ponygirls.retrieval.ModelRecorder].from { () => new ponygirls.retrieval.ModelRecorder(ponygirls.retrieval.MonotonicNanos.system) }
  make[ModelMarks].from { (recorder: ponygirls.retrieval.ModelRecorder) => ModelMarks.of(recorder) }
  make[ModelHttp]
  make[ProblemPassageAnnotator].from[OpenAIProblemPassageAnnotator]
  make[Embedder].from[OpenAIEmbedder]
  make[Worker.FailureBackoff].fromValue(Worker.FailureBackoff.production)
  make[Worker.Leases].fromValue(Worker.Leases.production)
  make[Worker].from { (archive: WorkerArchive,annotator: ProblemPassageAnnotator,embedder: Embedder,config: Config,profiles: IndexProfileCatalog,
      admission: ModelAdmission,logger: logstage.IzLogger,backoff: Worker.FailureBackoff,snapshots: SnapshotAdmission,leases: Worker.Leases) =>
    new Worker(archive.archive,annotator,embedder,config,profiles,admission,logger,backoff,snapshots,leases)
  }
  make[java.time.Clock].fromValue(java.time.Clock.systemUTC())
  include(CollectorProgressModule)
  include(ArchiveModule)
  make[OperationRecord]
  make[SearchDoor.Settings].from((config: Config) => config.search)
  make[SearchDoor.SharedIndex].tagged(SearchDoor.Shared).from { (settings: SearchDoor.Settings) => settings match {
    case shared: SearchDoor.SharedIndex => shared
    case SearchDoor.LegacyIndex => throw new IllegalStateException("shared search activation requires shared configuration")
  }}
  make[Mcp]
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
  make[RawStream.Policy].fromValue(RawStream.Policy.production)
  make[RawStream]
  make[EpochMaintenance.Schedule].fromValue(EpochMaintenance.Schedule.production)
  make[EpochMaintenance].fromResource[EpochMaintenanceResource]
  include(BrowserModule)
  make[Http]
  make[RuntimeServices].addDependency[EpochMaintenance]
}
