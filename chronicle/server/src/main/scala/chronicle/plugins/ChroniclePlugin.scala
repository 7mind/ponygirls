package chronicle.plugins
import chronicle.*
import chronicle.api.IndexingSettings
import distage.*
import izumi.distage.plugins.PluginDef
import cats.effect.IO
import izumi.distage.model.definition.Lifecycle
import ponygirls.auth.sso.{IdentityProviders,SignInProviders}
import ponygirls.runtime.CheckedIO

object ChroniclePlugin extends PluginDef {
  make[logstage.IzLogger].fromValue(logstage.IzLogger())
  include(BackgroundLog)
  make[IndexProfileCatalog].from { (config: Config) => IndexProfileCatalog.current(config) }
  include(PasswordModule)
  // The identity providers of provider sign-in, for the life of the process: the kinds of production alone, so no
  // configuration selects the `dummy` kind. Every store's `Auth` builds the configured providers in it.
  make[SignInProviders[CheckedIO]].fromResource(Lifecycle.makePair(IdentityProviders.resource.allocated))
  make[JobBudget].from { (clock: java.time.Clock) => new JobBudget(JobLimits.production,clock) }
  make[SemanticLegBudget].fromValue(SemanticLegBudget.production)
  make[LexicalRanking].fromValue(LexicalRanking.production)
  make[cats.effect.kernel.Clock[IO]].fromValue(cats.effect.Clock[IO])
  include(ModelTelemetryTiming.production)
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
  include(ModelProviders)
  make[Worker.FailureBackoff].fromValue(Worker.FailureBackoff.production)
  make[Worker.Leases].fromValue(Worker.Leases.production)
  include(IndexingModule)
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
  make[McpRunClock].from[SystemMcpRunClock]
  make[Http.SocketLiveness].fromValue(Http.SocketLiveness.production)
  make[Http.WebRoot].from { () => Http.WebRoot(sys.env.get("CHRONICLE_WEB_ROOT")) }
  make[VersionedWire]
  make[McpTestWire]
  make[McpRunPageEncoding].from { (wire: McpTestWire) => wire }
  include(McpRunModule)
  make[BrowserControlAdmission].fromResource[BrowserControlResource]
  make[SnapshotAdmission].fromResource[SnapshotAdmissionResource]
  make[UploadPolicy].fromValue(UploadPolicy.production)
  make[RawStream.Policy].fromValue(RawStream.Policy.production)
  make[RawStream]
  include(EpochTicks.production)
  include(EpochMaintenanceModule)
  include(BrowserModule)
  make[Http]
  make[RuntimeServices].addDependency[EpochMaintenance]
}
