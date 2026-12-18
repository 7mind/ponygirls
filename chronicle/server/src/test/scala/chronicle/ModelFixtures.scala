package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import org.http4s.client.Client
import ponygirls.retrieval.{ModelRecorder,MonotonicNanos}

/** A test annotator that builds no request: the request for the rest of a window (ANNOT2) always fits. */
trait ScriptedAnnotator extends ProblemPassageAnnotator {
  def tailRequestFits(window: ProblemPassages.Window,covered: Int,previous: Option[ProblemPassages.Carry]): Boolean = true
}
object ModelFixtures {
  // Tests do not wait out the production back-off after a failed job.
  val failureBackoff: Worker.FailureBackoff = Worker.FailureBackoff(scala.concurrent.duration.DurationInt(10).millis)
  /** `config` with `indexing.annotationContinuations` (ANNOT2) `on`; the default configuration has it off. */
  def continuations(config: Config,on: Boolean=true): Config = config.copy(indexing=config.indexing.copy(annotationContinuations=on))
  /** The embedding identity `config` declares, as a process has it whose configuration states it and whose archive has
    * adopted nothing yet: nothing is asked, no answer is checked, and what a start settles with the ledger is told to
    * no one. A graph bound to it serves; the archive's start of a case is the fixture's own (Database.initialize, a
    * store's lifecycle), which reads the ledger first. */
  def declared(config: Config): EmbeddingIdentity = EmbeddingIdentity.declared(EmbeddingResolution.declared(config,None),_ => ())
  /** The marks of a request that a case asks of [[ModelHttp]] itself, outside a model call: each is taken and none
    * is counted. */
  val unmarked: ModelCall = new ModelCall {
    def queued: IO[Unit] = IO.unit
    def started: IO[Unit] = IO.unit
    def left: IO[Unit] = IO.unit
    def answered(usage: ProviderUsage): IO[Unit] = IO.unit
    def refused(refusal: Throwable): IO[Unit] = IO.unit
  }
  /** The marks of a request client outside a server: those of a recorder of its own, which nothing drains. */
  def marks: ModelMarks = ModelMarks.of(new ModelRecorder(MonotonicNanos.system))
  /** [[declared]] for a graph whose own lifecycle makes the archive's start of a case (`Main.start` before
    * `Main.serve`): the identity is decided on the adoption that the ledger of `db` holds now, as a process that read
    * the ledger before it was built decides. */
  def declared(config: Config,db: Database): EmbeddingIdentity = EmbeddingIdentity.declared(EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),_ => ())
  /** The Models view of an `Http` that a case builds outside a server: none. */
  val noModels: ModelsMount = ModelsMount.Absent("a case's own routes have no Models view")
  /** The embedder of a declared identity. */
  def embedder(http: ModelHttp,config: Config): OpenAIEmbedder = new OpenAIEmbedder(http,config,declared(config))
  def http(client: Client[IO],config: Config): ModelHttp = {
    val clock=new JavaModelTelemetryClock(java.time.Clock.systemUTC(),cats.effect.Clock[IO])
    (for {
      telemetry <- ModelTelemetry.make(clock)
      admission <- ModelAdmission.make(config.indexing)
    } yield new ModelHttp(client,telemetry,admission,ModelFixtures.marks)).unsafeRunSync()
  }
  def usage(config: Config): ModelUsageView = {
    val clock=new JavaModelTelemetryClock(java.time.Clock.systemUTC(),cats.effect.Clock[IO])
    val capacity=config.indexing
    ModelTelemetry.make(clock).map(store =>
      new ModelUsageView(store,chronicle.api.IndexingSettings(capacity.annotationSessions,capacity.embeddingRequests,capacity.embeddingBatchSize))).unsafeRunSync()
  }
  def worker(archive: SessionArchive,annotator: ProblemPassageAnnotator,embedder: Embedder,config: Config,logger: logstage.IzLogger): Worker = {
    val admission=ModelAdmission.make(config.indexing).unsafeRunSync()
    WorkerFixture(archive,annotator,embedder,config,IndexProfileCatalog.current(config),admission,logger,failureBackoff,snapshots)
  }
  /** A worker's own snapshot admission; its semaphore needs no release. */
  def snapshots: SnapshotAdmission = SnapshotAdmission.resource(logstage.IzLogger(),SnapshotAdmission.ingestWait).allocated.unsafeRunSync()._1
}
