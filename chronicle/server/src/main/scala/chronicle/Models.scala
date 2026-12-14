package chronicle
import chronicle.api.*
import cats.effect.{IO,Ref,Resource}
import cats.effect.std.Dispatcher
import cats.syntax.all.*
import org.http4s.{Request,Method,Uri,Header}
import org.http4s.client.Client
import org.http4s.ember.client.EmberClientBuilder
import org.typelevel.ci.CIString
import io.circe.Json
import java.util.UUID
import java.nio.charset.StandardCharsets.UTF_8
import scala.concurrent.duration.*
import ponygirls.retrieval.{JsonHttp,EmbeddingCodec,EmbeddingGuard,EmbeddingPurpose,RetrievalError}

object Fragments {
  val maxBytes = 2048
  def split(messages: List[Message]): List[Chunk] = messages.flatMap { m =>
    val text = m.text; val result = List.newBuilder[Chunk]
    var charStart = 0; var byteStart = 0
    while(charStart < text.length) {
      var end = charStart; var bytes = 0
      while(end < text.length && bytes + new String(Character.toChars(text.codePointAt(end))).getBytes(UTF_8).length <= maxBytes) {
        val cp = text.codePointAt(end); bytes += new String(Character.toChars(cp)).getBytes(UTF_8).length; end += Character.charCount(cp)
      }
      result += Chunk(UUID.randomUUID(),new UUID(0,0),text.substring(charStart,end),"",Nil,List(Span(m.id,byteStart,byteStart+bytes)),0.0)
      byteStart += bytes; charStart=end
    }
    result.result()
  }
}
/** What one indexing job holds (ingest-limits spec §5.2.3, §5.2.7, §5.2.8): one window with its decision and one embedding
  * part at a time (accepted work is checkpointed, not retained), the carry between windows, and while publishing one
  * statement batch. `maxIndexingBudgetBytes` bounds one window, not the job: a window whose pieces and Context coverage
  * spans would take more ends the job Failed with `exceededCode` before they are embedded, and so does a message whose
  * decode would take more, before it is fetched (StoredMessages). No job is refused for its whole size. */
object IndexingBudget {
  val exceededCode = "index-budget-exceeded"
  /** A piece's chunk: source slice (at most 4,096 B as UTF-16), summary (at most 4,000 B), tags (at most 4,096 B) and objects. */
  val chunkBytes = 13312
  /** One Context coverage span with its collection slot. */
  val coverageSpanBytes = 256
  /** One window's pieces with their vectors and its Context coverage spans. */
  def window(pieces: Long,spans: Long,dimensions: Int): BigInt =
    BigInt(pieces)*(BigInt(8L*dimensions)+BigInt(chunkBytes))+BigInt(spans)*BigInt(coverageSpanBytes)
  /** Heap per byte of a message's stored text while it is fetched and decoded (ingest-limits spec §5.2.8): the driver's row,
    * the decoded string (UTF-16), the JSON tree and the decoded Message. */
  val messageDecodeFactor = 7
}
trait Embedder {
  def documents(owner: String,text: List[String]): IO[List[List[Double]]]
  def query(owner: String,text: String): IO[List[Double]]
  /** Whether embedding is held: the embedding service reports another manifest than the one this embedder is bound to
    * ([[EmbeddingIdentity.held]]). While it is, a request of this embedder fails `model-identity` without being sent,
    * and a worker lane begins no claim (Worker.step). An embedder that is bound to no service is never held. */
  def onHold: IO[Boolean] = IO.pure(false)
  private[chronicle] def documentsGuarded(owner: String,text: List[String],beforeDispatch: IO[Unit]): IO[List[List[Double]]] =
    beforeDispatch *> IO.defer(documents(owner,text))
  private[chronicle] def queryGuarded(owner: String,text: String,beforeDispatch: IO[Unit]): IO[List[Double]] =
    beforeDispatch *> IO.defer(query(owner,text))
}
object ModelHttp {
  def client(config: Config): Resource[IO,Client[IO]] =
    JsonHttp.client(transportTimeout(config))
  def transportTimeout(config: Config): FiniteDuration = config.annotation.timeoutSeconds.max(config.embedding.timeoutSeconds).seconds
  /** Whether a non-2xx answer is raised as ModelHttpStatus, its status taken from the response (`indexing.providerBackoff`
    * on), or as before, a DomainError whose detail names the status. */
  final case class Statuses(typed: Boolean)
  object Statuses {
    val untyped: Statuses = Statuses(false)
    def of(config: Config): Statuses = Statuses(config.indexing.providerBackoff)
  }
}
/** A non-2xx answer of a model endpoint (`model-http`, the detail JsonHttp gives it) with the status its response carried:
  * the provider back-off classifies by this value, never by the text. */
final class ModelHttpStatus(val status: Int,detail: String) extends DomainError("model-http",detail)
/** The refusal of the embedding identity's guard when a call begins or has its turn (`EmbeddingGuard.before`): the
  * binding is held, its service reporting another manifest than the bound one, and nothing was sent. `code` and
  * `detail` are the guard's (`model-identity`), so a job's error and every reader of a code have what they had; Search
  * tells a hold from an answer refused for its stamp by this type alone ([[Application.embeddingHeld]]). */
final class EmbeddingHeld(code: String,detail: String) extends DomainError(code,detail)
/** Chronicle's requests of its models. Every request is the request of one model call, whose marks it is given
  * (`call`, [[ModelCall]]; the call is opened by the model client that makes it, [[ModelMarks]]): it tells `queued`
  * when it is admitted and waits for the slot of its purpose, `started` and `left` inside that slot, and `answered`
  * with what an answer of a successful status reported of its tokens, before the answer is decoded. A request that
  * the embedding identity's guard refuses when it begins ([[postGuarded]]) tells none of them. `marks`: the marks of
  * the process's model calls, which the model clients that share this object open their calls with. */
final class ModelHttp(client: Client[IO],telemetry: ModelTelemetry,admission: ModelAdmission,statuses: ModelHttp.Statuses,val marks: ModelMarks) {
  def this(client: Client[IO],telemetry: ModelTelemetry,admission: ModelAdmission,marks: ModelMarks) = this(client,telemetry,admission,ModelHttp.Statuses.untyped,marks)
  def post(call: ModelCall,context: ModelCallContext,endpoint: String,credentialFile: String,timeout: Int,maxBytes: Int,payload: Json): IO[Json] =
    postDecoded(call,context,endpoint,credentialFile,timeout,maxBytes,payload)(identity)
  def postDecoded[A](call: ModelCall,context: ModelCallContext,endpoint: String,credentialFile: String,timeout: Int,maxBytes: Int,payload: Json,beforeDispatch: IO[Unit]=IO.unit)(decode: Json => A): IO[A] =
    admitted(call,context,endpoint,credentialFile,timeout,maxBytes,payload,beforeDispatch,EmbeddingGuard.none)(decode)
  /** `postDecoded` for the embedding request, which passes the guard of the process's embedding identity
    * (`EmbeddingGuard`) in the two places its contract names. `guard.before` is asked when the call begins, and again
    * when the call holds its admission and its credential, before `beforeDispatch`: a failure there fails the call,
    * `beforeDispatch` does not run and nothing is sent. `guard.answer` is given the headers of an answer of a
    * successful status before anything of its body is read (`JsonHttp.postCheckedF`): a failure fails the call,
    * whatever the body holds, and nothing of the answer is decoded or counted as usage. Either failure leaves as a
    * DomainError of the guard's code, `model-identity`, and detail; a failure of `guard.before`, in either place, is
    * an [[EmbeddingHeld]], and a failure of `guard.answer` is none. */
  def postGuarded[A](call: ModelCall,context: ModelCallContext,endpoint: String,credentialFile: String,timeout: Int,maxBytes: Int,payload: Json,beforeDispatch: IO[Unit],guard: EmbeddingGuard)(decode: Json => A): IO[A] =
    held(guard) *> admitted(call,context,endpoint,credentialFile,timeout,maxBytes,payload,beforeDispatch,guard)(decode)
  /** `guard.before`, whose refusal is the hold. */
  private def held(guard: EmbeddingGuard): IO[Unit] = guard.before.adaptError { case error: RetrievalError => new EmbeddingHeld(error.code,error.detail) }
  private def admitted[A](call: ModelCall,context: ModelCallContext,endpoint: String,credentialFile: String,timeout: Int,maxBytes: Int,payload: Json,beforeDispatch: IO[Unit],guard: EmbeddingGuard)(decode: Json => A): IO[A] = IO.defer {
    call.queued *> admission.request(context.purpose).use { _ =>
      // Typed statuses only (`indexing.providerBackoff` on): a Ref for the response's status, set as the exchange starts.
      // Untyped, the exchange is the one before: the client itself, and no Ref.
      val exchange=if(statuses.typed) Ref.of[IO,Option[Int]](None).flatMap { status =>
        exchanged(Client[IO](request => client.run(request).evalTap(response => status.set(Some(response.status.code)))),Some(status),call,context,endpoint,credentialFile,timeout,maxBytes,payload,beforeDispatch,guard)(decode)
      }
      else exchanged(client,None,call,context,endpoint,credentialFile,timeout,maxBytes,payload,beforeDispatch,guard)(decode)
      // The call is in flight from here until it gives the slot back: `left` is told before the slot is free.
      (call.started *> exchange).guarantee(call.left)
    }
  }
  /** The exchange of `postDecoded` and of `postGuarded` over `via`; `status`: the typed mode's response status. With
    * `EmbeddingGuard.none` both checks pass always, and the exchange is `JsonHttp.postF`'s. */
  private def exchanged[A](via: Client[IO],status: Option[Ref[IO,Option[Int]]],call: ModelCall,context: ModelCallContext,endpoint: String,credentialFile: String,timeout: Int,maxBytes: Int,payload: Json,beforeDispatch: IO[Unit],guard: EmbeddingGuard)(decode: Json => A): IO[A] =
    Ref.of[IO,ProviderUsage](ProviderUsage.unknown).flatMap { usage =>
      Resource.makeCase(telemetry.begin(context)) { (ticket,exit) =>
        val outcome=exit match {
          case Resource.ExitCase.Succeeded => ModelCallOutcome.Complete
          case Resource.ExitCase.Errored(_) => ModelCallOutcome.Failed
          case Resource.ExitCase.Canceled => ModelCallOutcome.Cancelled
        }
        usage.get.flatMap(value => telemetry.finish(ticket,outcome,value))
      }.use { _ =>
        JsonHttp.credential(credentialFile).flatMap { credential =>
          // Admission and credential I/O can wait. Recheck here, without keeping JDBC resources across dispatch.
          // This is the authorization point, not a guarantee of recall once dispatch is authorized.
          held(guard) *> beforeDispatch *> JsonHttp.postCheckedF(via,endpoint,credential,timeout.seconds,maxBytes,payload)(guard.answer) { json =>
            val reported=ProviderUsage.parse(json,context.purpose)
            (usage.set(reported) *> call.answered(reported)).as(json).map(decode)
          }
        }
          .handleErrorWith {
            case error: RetrievalError => (error.code,status) match {
              case ("model-response-bound",_) => IO.raiseError(ModelRejection.from(ModelRejectionReason.ResponseByteBound))
              case ("model-json",_) => IO.raiseError(ModelRejection.from(ModelRejectionReason.ModelJsonInvalid))
              case ("model-http",Some(response)) => response.get.flatMap(observed => IO.raiseError(observed.fold(DomainError(error.code,error.detail))(new ModelHttpStatus(_,error.detail))))
              case _ => IO.raiseError(DomainError(error.code,error.detail))
            }
            case error => IO.raiseError(error)
          }
      }
    }
}
object ModelOutput {
  def parse(text: String): Json = io.circe.parser.parse(text).fold(_ => throw ModelRejection.from(ModelRejectionReason.ModelJsonInvalid),identity)
}
/** `identity` and `responseTokens` define the annotation index profile; `body` is merged verbatim into every
  * annotation request, so provider-specific shaping stays in configuration rather than in this codebase. */
final case class AnnotationRequestPolicy(identity: String,responseTokens: Int,body: Json) {
  def applyTo(payload: Json): Json = body.asObject.fold(payload)(fields => fields.toList.foldLeft(payload)((json,field) => json.mapObject(_.add(field._1,field._2))))
}
object AnnotationRequestPolicy {
  private val ownedRequestFields = Set("model","messages","max_tokens","temperature","response_format","stream")
  private val maximumResponseTokens = 131072
  private val maximumIdentityLength = 200
  def validate(identity: String,responseTokens: Int,body: Json): Either[String,AnnotationRequestPolicy] =
    if identity.trim.isEmpty || identity.length > maximumIdentityLength then Left(s"annotation policy identity is 1 to $maximumIdentityLength characters without blank-only text")
    else if responseTokens <= 0 || responseTokens > maximumResponseTokens then Left(s"annotation policy responseTokens is 1 to $maximumResponseTokens")
    else body.asObject match {
      case None => Left("annotation policy body is a JSON object")
      case Some(fields) => fields.keys.find(ownedRequestFields) match {
        case Some(key) => Left(s"annotation policy body may not set the Chronicle-owned request field $key")
        case None => Right(AnnotationRequestPolicy(identity,responseTokens,body))
      }
    }
}
/** Chronicle's embedding requests: the prefixes, the dimensions and the model of the configuration's `embedding`, which
  * is the space of `identity`'s manifest (`internal` otherwise: the process was wired with another identity than the
  * one it was resolved to), and every request through `identity`'s guard ([[ModelHttp.postGuarded]]): an answer that
  * does not carry the stamp of the bound manifest gives no vector, for an indexing batch and for a query alike, and
  * while the embedding service reports another manifest no request is sent. Each request is one model call
  * (`http.marks`), with the embedder's decoding of the answer: an answer whose vectors it refuses is a failed call. */
final class OpenAIEmbedder(http: ModelHttp,config: Config,identity: EmbeddingIdentity) extends Embedder {
  Check(identity.manifest.id==EmbeddingSpaceDescriptor.from(config.embedding).id,"internal","the embedder's identity is not the embedding space of its configuration")
  override def onHold: IO[Boolean] = identity.held
  def documents(owner: String,text: List[String]): IO[List[List[Double]]] = documentsGuarded(owner,text,IO.unit)
  override private[chronicle] def documentsGuarded(owner: String,text: List[String],beforeDispatch: IO[Unit]): IO[List[List[Double]]] =
    embed(owner,EmbeddingPurpose.Document,text.map(config.embedding.documentPrefix+_),beforeDispatch)
  def query(owner: String,text: String): IO[List[Double]] = queryGuarded(owner,text,IO.unit)
  override private[chronicle] def queryGuarded(owner: String,text: String,beforeDispatch: IO[Unit]): IO[List[Double]] =
    embed(owner,EmbeddingPurpose.Query,List(config.embedding.queryPrefix+text),beforeDispatch).map(_.head)
  private def embed(owner: String,purpose: EmbeddingPurpose,text: List[String],beforeDispatch: IO[Unit]): IO[List[List[Double]]] = {
    val cfg = config.embedding
    val context=ModelCallContext(owner,purpose match {
      case EmbeddingPurpose.Document => ModelWorkload.IndexEmbedding
      case EmbeddingPurpose.Query => ModelWorkload.QueryEmbedding
    })
    // The bytes of each input with its prefix: measured once, for the bound and for the size of the call.
    val sizes=text.map(_.getBytes(UTF_8).length)
    Check(sizes.forall(_ <= OpenAIEmbedder.maxInputBytes),"invalid","embedding input bound including prefix")
    Check(text.nonEmpty && text.size<=OpenAIEmbedder.maxBatch,"invalid","embedding batch bound")
    val payload=EmbeddingCodec.payload(cfg.model,text,cfg.dimensions,cfg.sendDimensions)
    http.marks.embedding(purpose,text.size,sizes.foldLeft(0L)(_+_)) { call =>
      http.postGuarded(call,context,cfg.endpoint,cfg.credentialFile,cfg.timeoutSeconds,cfg.maxResponseBytes,payload,beforeDispatch,identity.guard)(json => json).map { json =>
        try EmbeddingCodec.decode(json,text.size,cfg.dimensions)
        catch { case error: RetrievalError => throw DomainError(error.code,error.detail) }
      }
    }
  }
}
object OpenAIEmbedder {
  /** The most inputs of one request, and the most bytes of one input as UTF-8, its prefix included. */
  val maxBatch = 16
  val maxInputBytes = 16384
  /** The most bytes a JSON text takes for one byte of an input: a control character, one byte, is written `\u00xx`. */
  private val escapedBytesPerByte = 6
  /** What a request holds beside its inputs' texts: the member names, the model's name (a manifest's bound, escaped),
    * the dimensions and the punctuation of the inputs. */
  private val envelopeBytes = 16384
  /** A bound that the largest request Chronicle makes fits in: a full batch of inputs of the most bytes, every byte
    * escaped, and the envelope. It is the request bound of the transport the embedding service is given
    * ([[EmbeddingIdentity.transport]]); this embedder bounds its requests by the two bounds above. */
  val maxRequestBytes: Int = maxBatch*maxInputBytes*escapedBytesPerByte+envelopeBytes
}
final class Worker(archive: SessionArchive,problemAnnotator: ProblemPassageAnnotator,embedder: Embedder,config: Config,profiles: IndexProfileCatalog,admission: ModelAdmission,logger: logstage.IzLogger,failureBackoff: Worker.FailureBackoff,snapshots: SnapshotAdmission,leases: Worker.Leases,coolDown: Worker.CoolDown,repeats: StoreUnits.Repeats) {
  def this(archive: SessionArchive,problemAnnotator: ProblemPassageAnnotator,embedder: Embedder,config: Config,profiles: IndexProfileCatalog,admission: ModelAdmission,logger: logstage.IzLogger,failureBackoff: Worker.FailureBackoff,snapshots: SnapshotAdmission,leases: Worker.Leases,coolDown: Worker.CoolDown) =
    this(archive,problemAnnotator,embedder,config,profiles,admission,logger,failureBackoff,snapshots,leases,coolDown,StoreUnits.Repeats.production)
  def this(archive: SessionArchive,problemAnnotator: ProblemPassageAnnotator,embedder: Embedder,config: Config,profiles: IndexProfileCatalog,admission: ModelAdmission,logger: logstage.IzLogger,failureBackoff: Worker.FailureBackoff,snapshots: SnapshotAdmission,leases: Worker.Leases) =
    this(archive,problemAnnotator,embedder,config,profiles,admission,logger,failureBackoff,snapshots,leases,Worker.CoolDown.production)
  def this(archive: SessionArchive,problemAnnotator: ProblemPassageAnnotator,embedder: Embedder,config: Config,profiles: IndexProfileCatalog,admission: ModelAdmission,logger: logstage.IzLogger,failureBackoff: Worker.FailureBackoff,snapshots: SnapshotAdmission) =
    this(archive,problemAnnotator,embedder,config,profiles,admission,logger,failureBackoff,snapshots,Worker.Leases.production)
  private val leaseSeconds = leases.lease.toSeconds.toInt
  /** `indexing.annotationContinuations` (ANNOT2), read once from the process's configuration: the one switch between the
    * annotation chain and the whole-window path every annotation of this worker takes. */
  private val annotationContinuations = config.indexing.annotationContinuations
  /** `indexing.providerBackoff`, read once from the process's configuration (ProviderBackoff). */
  private val providerBackoff = config.indexing.providerBackoff
  private val idleDelay = 1.second
  private final class AnnotationExhausted(val reason: String) extends RuntimeException(AnnotationAttempts.exhaustedCode) {
    def code: String = if(reason==AnnotationAttempts.callLimitReason) AnnotationAttempts.reservationExhaustedCode else AnnotationAttempts.exhaustedCode
  }
  private def failureCode(error: Throwable): String = error match { case exhausted: AnnotationExhausted => exhausted.code; case d: DomainError => d.code; case _ => "worker-fault" }
  private def failureOrigin(error: Throwable): String = StorageFailure.reported(error).getStackTrace.find(frame => !Set("chronicle.DomainError","chronicle.DomainError$","chronicle.Check","chronicle.Check$").contains(frame.getClassName)).map(frame => s"${frame.getClassName}.${frame.getMethodName}:${frame.getLineNumber}").getOrElse("unavailable")
  private final case class FailureDetails(reason: String,httpStatus: String,structure: Json)
  private def failureDetails(error: Throwable): FailureDetails = {
    val status=error match {
      case DomainError("model-http",s"model returned HTTP $value") if value.matches("(?:1|3|4|5)[0-9]{2}") => Some(value.toInt)
      case _ => None
    }
    val rejection=ModelRejection.classify(error)
    val reason=rejection.map(_.reason.value).getOrElse {
      if(status.nonEmpty) "http-status" else error match {
        case exhausted: AnnotationExhausted => exhausted.reason
        case DomainError("model-output","missing embedding data") => "embedding-data-decode"
        case DomainError("model-output","embedding count mismatch") => "embedding-count"
        case DomainError("model-output","missing embedding index") => "embedding-index-decode"
        case DomainError("model-output","invalid embedding") => "embedding-vector-decode"
        case DomainError("model-output","invalid vector dimension/value") => "embedding-vector-validation"
        case DomainError("model-output","invalid embedding indices") => "embedding-indices"
        case DomainError("model-timeout",_) => "model-deadline"
        case DomainError("model-output/truncated",_) => "annotation-token-limit"
        case DomainError("model-output",_) => "model-output-invalid"
        case DomainError("stale-claim",_) => "stale-claim"
        case _ => "unknown"
      }
    }
    FailureDetails(reason,status.fold("unavailable")(_.toString),rejection.map(_.safeDetails).getOrElse(Json.obj()))
  }
  /** A failure of a stage; `reservation`: the window's reservation an annotation call used (provider back-off, decision 3). */
  private final case class StagedFailure(stage: IndexingStage,error: Throwable,reservation: Option[Int]=None) extends RuntimeException
  /** A failure of `continueAnnotation`, the window's paid-answer write while it continues (ANNOT2): it leaves the chain
    * unstaged, as a failure of `acceptAnnotation` and of the checkpoint write does (G2 D4 reversed per orchestrator 20:46Z). */
  private final class PaidWriteFailure(val error: Throwable) extends RuntimeException
  private def publishStage(run: => IO[Unit]): IO[Unit] = IO.defer(run).handleErrorWith(error => IO.raiseError(StagedFailure(IndexingStage.Publication,error)))
  /** A unit of work of the claimed job (an operation of the archive's ports, `name`), made again within the attempt
    * while the store refuses it because another writer committed first (StoreUnits; StorageFailureClass
    * .ConflictWithWriter): nothing of a refused unit exists, so the attempt goes on, and the job is charged neither an
    * attempt nor a back-off. One line for each repeat. The refusal that follows the last repeat is the unit's failure:
    * the attempt ends, and the job is held as after a transient failure (Worker.repeatedClasses). PostgreSQL refuses
    * no unit so: there the unit runs once, as before. */
  private def again[A](claim: Claim,name: String)(unit: IO[A]): IO[A] =
    StoreUnits.unrefused(repeats,repeat => IO(logger.info(s"job unit repeated jobId=${claim.jobId} fence=${claim.fence} unit=$name repeat=$repeat code=${Worker.refusedCode}")))(unit)
  private def unit[A](claim: Claim,name: String)(work: => A): IO[A] = again(claim,name)(IO.blocking(work))
  private final class Windows(claim: Claim,total: Int,answers: Worker.Answers) {
    private val dimensions=config.embedding.dimensions
    /** Decisions this attempt took from another run's accepted work (ingest-limits spec §5.4). */
    val reusedDecisions=new java.util.concurrent.atomic.AtomicInteger(0)
    /** Windows this attempt accepted after kept answers, and windows it resumed from a stored partial (ANNOT2). */
    val continuedWindows=new java.util.concurrent.atomic.AtomicInteger(0)
    val resumedWindows=new java.util.concurrent.atomic.AtomicInteger(0)
    /** The accepted work that `found` read for the key, decoded: the run's own (or by reference), else work that
      * another run accepted, which the read recorded as the run's reference; else `run`. A reused window reserves no
      * annotation attempt and calls no model. */
    private def work[A](key: CheckpointKey,found: IO[Option[WindowWork]])(decode: Json => A)(run: => IO[A]): IO[A] = {
      def decoded(value: Json): IO[A] = IO(decode(value)).handleErrorWith(_ => IO.raiseError(DomainError("internal","invalid accepted checkpoint payload")))
      found.flatMap {
        case Some(WindowWork.Accepted(value)) => decoded(value)
        case Some(WindowWork.Reused(value)) => IO(if(key.stage==IndexingStage.Annotation) { reusedDecisions.incrementAndGet(); () }) *> decoded(value)
        case None => IO.defer(run)
      }
    }
    /** `work`, whose `run` result is checkpointed. */
    def accepted[A](key: CheckpointKey,found: IO[Option[WindowWork]])(decode: Json => A,encode: A => Json)(run: => IO[A]): IO[A] =
      work(key,found)(decode)(IO.defer(run).flatTap(value => unit(claim,"checkpoint")(archive.checkpoint(claim,key,encode(value)))))
    /** The read of an embedding part (`windowWork`): the run's own, and no other run's. */
    private def ownPart(key: CheckpointKey): IO[Option[WindowWork]] = unit(claim,"windowWork")(archive.windowWork(claim,key))
    /** The read of a window's decision (`windowDecision`; `published`: the window is of published content), as
      * `work` takes one: the run's accepted work, a decision that another run holds for the window's input, or none.
      * An expected window without a decision
      * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R13: a window of published content
      * of a job that embeds its session again under another embedding space) fails the window with
      * [[UnmatchedDecision.code]], after one line that says what stood in the decision's place: nothing is answered,
      * so no annotation attempt is reserved and no request is sent. */
    private def decided(key: CheckpointKey,index: Int,published: Boolean): IO[Option[WindowWork]] =
      unit(claim,"windowDecision")(archive.windowDecision(claim,key,published)).flatMap {
        case WindowDecision.Accepted(value) => IO.pure(Some(WindowWork.Accepted(value)))
        case WindowDecision.Reused(value) => IO.pure(Some(WindowWork.Reused(value)))
        case WindowDecision.Undecided => IO.pure(None)
        case WindowDecision.Unmatched(compared) =>
          val generation=compared.generation; val governingVersion=compared.governingVersion.fold("none")(_.toString)
          val stored=compared.stored.word; val verified=compared.verified.word; val contentKey=compared.contentKey
          IO(logger.warn(s"window decision unmatched jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total publishedGeneration=$generation governingVersion=$governingVersion stored=$stored verified=$verified contentKey=$contentKey")) *>
            failed(DomainError(UnmatchedDecision.code,"the published generation holds no decision that is verified for the window's input"),index,"annotation",0)
      }
    /** A window's decision and the authorization that accepted it (0: accepted earlier): what `decided` finds, else,
      * with `indexing.annotationContinuations` (ANNOT2), the annotation chain's complete decision, stored with the accepting
      * authorization's continuations (`acceptAnnotation`, a paid write as the checkpoint it replaces); off, the answer to a
      * request for the whole window, validated in full, checkpointed. */
    def decision(key: CheckpointKey,window: ProblemPassages.Window,state: ProblemPassages.State,index: Int,published: Boolean): IO[(ProblemPassages.Decision,Int)] =
      if(annotationContinuations) work(key,decided(key,index,published))(json => (ProblemPassages.decode(window,state.carry.nonEmpty,json),0))(annotate(key,window,state,index).flatMap { (merged,attempt,continuations) =>
        unit(claim,"acceptAnnotation")(archive.acceptAnnotation(claim,key,attempt,continuations,CheckpointJson.decision(merged))) *>
          IO { if(continuations>0) { continuedWindows.incrementAndGet(); () } }.as((merged,attempt))
      })
      else accepted(key,decided(key,index,published))(json => (ProblemPassages.decode(window,state.carry.nonEmpty,json),0),value => CheckpointJson.decision(value._1))(
        annotate(key,index)(authorize => answers.observed(IndexingStage.Annotation)(problemAnnotator.annotateGuarded(claim.owner,window,state.carry,authorize))
          .flatTap(value => IO(ProblemPassages.validate(window,state.carry.nonEmpty,value)))))
    def report(completed: Int): IO[Unit] = unit(claim,"progress") {
      Check(archive.progress(claim,completed,total),"stale-claim","indexing claim is no longer current")
    }
    def failed(error: Throwable,index: Int,stage: String,attempt: Int): IO[Nothing] = {
      val failureStage=stage match {
        case "annotation" => IndexingStage.Annotation
        case "embedding" => IndexingStage.Embedding
        case _ => throw DomainError("internal","unknown indexing failure stage")
      }
      val code=failureCode(error)
      val exceptionClass=Worker.exceptionClass(error)
      val origin=failureOrigin(error); val details=failureDetails(error); val reason=details.reason; val httpStatus=details.httpStatus; val structure=details.structure.noSpaces
      val annotationAttempt=if(attempt==0) "checkpoint" else attempt.toString
      IO(logger.warn(s"window failed jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total stage=$stage annotationAttempt=$annotationAttempt annotationRejectionLimit=${AnnotationAttempts.rejectionLimit} code=$code exceptionClass=$exceptionClass origin=$origin reason=$reason httpStatus=$httpStatus structure=$structure")) *>
        IO.raiseError(StagedFailure(failureStage,error,Option.when(failureStage==IndexingStage.Annotation && attempt>0)(attempt)))
    }
    /** Reserve after admission: an answer still needs a fenced acceptance, and a refused waiter spends no reservation. */
    private def authorizedAnnotation[A](reserve: => AnnotationReservation,index: Int)(send: IO[Unit] => IO[A]): IO[(Int,Either[Throwable,A])] =
      Ref.of[IO,Int](0).flatMap { reserved =>
        val authorize=unit(claim,"reserveAnnotation")(reserve).flatMap {
          case AnnotationReservation.Exhausted(reason,attempts) => failed(new AnnotationExhausted(reason),index,"annotation",attempts)
          case AnnotationReservation.Reserved(attempt) => reserved.set(attempt)
        }
        IO.defer(send(authorize)).attempt.flatMap { answer =>
          reserved.get.flatMap { attempt => answer match {
            case Left(staged: StagedFailure) => IO.raiseError(staged)
            case Left(error) if attempt==0 => failed(error,index,"annotation",0)
            case Right(_) if attempt==0 => failed(DomainError("internal","annotation dispatched without authorization"),index,"annotation",0)
            case _ => IO.pure((attempt,answer))
          }}
        }
      }
    /** One authorization of the whole window and its answer (continuations off): a `model-output` rejection is recorded
      * and the same request asked again, up to the rejection limit. */
    def annotate[A](key: CheckpointKey,index: Int)(send: IO[Unit] => IO[A]): IO[(A,Int)] =
      authorizedAnnotation(archive.reserveAnnotation(claim,key),index)(send).flatMap {
        case (attempt,Right(value)) => IO.pure((value,attempt))
        case (attempt,Left(error: DomainError)) if Set("model-output","model-output/truncated").contains(error.code) =>
          val details=failureDetails(error); val reason=details.reason; val structure=details.structure.noSpaces; val code=error.code
          unit(claim,"rejectAnnotation")(archive.rejectAnnotation(claim,key,attempt,reason)).flatMap { rejected =>
            IO(logger.warn(s"annotation attempt failed jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total attempt=$attempt rejected=$rejected rejectionLimit=${AnnotationAttempts.rejectionLimit} reservationLimit=${AnnotationAttempts.reservationLimit} code=$code reason=$reason structure=$structure")) *>
              (if(rejected==AnnotationAttempts.rejectionLimit) failed(new AnnotationExhausted(reason),index,"annotation",attempt)
              else renewed *> annotate(key,index)(send))
          }
        case (attempt,Left(error)) => failed(error,index,"annotation",attempt)
      }.handleErrorWith {
        case staged: StagedFailure => IO.raiseError(staged)
        case error => failed(error,index,"annotation",0)
      }
    /** The kept parts of the window's chain (ANNOT2; window coordinates, committed as its partial) and the epoch's
      * non-final answers (rows with a reason) so far. */
    private final case class Chain(partial: Option[AnnotationPartial],reasons: Int) {
      def prefix: Boolean = partial.nonEmpty
      def covered: Int = partial.fold(0)(_.covered)
      def kept: Vector[ProblemPassages.Part] = partial.fold(Vector.empty[ProblemPassages.Part])(_.kept.parts)
      def continuations: Int = partial.fold(0)(_.continuations)
    }
    /** The window's complete decision, its accepting authorization and the kept answers before it (ANNOT2): from its
      * validated partial (only the rest of the window is asked) or from the full request; a stored partial that fails
      * validation is discarded, never an internal fault. */
    private def annotate(key: CheckpointKey,window: ProblemPassages.Window,state: ProblemPassages.State,index: Int): IO[(ProblemPassages.Decision,Int,Int)] =
      unit(claim,"loadPartial")(archive.loadPartial(claim,key)).flatMap {
        case PartialLoad.Exhausted(reason,attempts) => failed(new AnnotationExhausted(reason),index,"annotation",attempts)
        case PartialLoad.Missing(reasons) => ask(key,window,state,index,Chain(None,reasons))
        case found: PartialLoad.Found =>
          val reasons=found.ledger.count(_.reason.nonEmpty)
          IO(ProblemPassages.resumable(state,window,claim.profile,key,found,problemAnnotator.tailRequestFits)).flatMap {
            case Left(discarded) =>
              val reason=discarded.code
              unit(claim,"discardPartial")(archive.discardPartial(claim,key)) *>
                IO(logger.warn(s"annotation partial discarded jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total reason=$reason")) *>
                ask(key,window,state,index,Chain(None,reasons))
            case Right(partial) =>
              val covered=partial.covered; val fragments=window.fragments.size; val continuations=partial.continuations
              IO(resumedWindows.incrementAndGet()) *>
                IO(logger.info(s"annotation partial resumed jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total coveredFragments=$covered windowFragments=$fragments continuations=$continuations")) *>
                ask(key,window,state,index,Chain(Some(partial),reasons))
          }
      }.handleErrorWith {
        case staged: StagedFailure => IO.raiseError(staged)
        case paid: PaidWriteFailure => IO.raiseError(paid.error)
        case error => failed(error,index,"annotation",0)
      }
    /** One authorization: the full window, or the rest of it after the kept parts, with the carry after them. The answer,
      * appended to the kept parts, is checked as the window's decision: complete, it is accepted; stopped at a fragment
      * boundary, it is kept (committed before the rest is asked); otherwise it is rejected and the same request asked again. */
    private def ask(key: CheckpointKey,window: ProblemPassages.Window,state: ProblemPassages.State,index: Int,chain: Chain): IO[(ProblemPassages.Decision,Int,Int)] =
      IO((chain.partial.fold(window)(value => ProblemPassages.tail(window,value.covered)),chain.partial.fold(state.carry)(value => ProblemPassages.carryAfter(state,window,value.kept.parts)))).flatMap { (request,previous) =>
        authorizedAnnotation(archive.reserveAnnotation(claim,key,chain.prefix),index) { authorize =>
          answers.observed(IndexingStage.Annotation)(problemAnnotator.annotateGuarded(claim.owner,request,previous,authorize)).flatMap { answer =>
            IO { val merged=ProblemPassages.merge(chain.covered,chain.kept,answer); (merged,ProblemPassages.coverage(window,state.carry.nonEmpty,merged)) }
          }
        }.flatMap {
          case (attempt,Right((merged,stop))) if stop==window.terminal => IO.pure((merged,attempt,chain.continuations))
          case (attempt,Right((merged,stop))) => keep(key,window,state,index,chain,attempt,merged,stop.fragmentIndex)
          case (attempt,Left(error: DomainError)) if Set("model-output","model-output/truncated").contains(error.code) =>
            val details=failureDetails(error)
            rejected(key,window,state,index,chain,attempt,details.reason,error.code,details.structure.noSpaces)
          case (attempt,Left(error)) => failed(error,index,"annotation",attempt)
        }
      }
    /** A boundary stop: kept unless it is the epoch's fifth non-final answer (then recorded as such, and the window is
      * exhausted) or the request for the rest of the window would exceed the request bounds (a rejection). */
    private def keep(key: CheckpointKey,window: ProblemPassages.Window,state: ProblemPassages.State,index: Int,chain: Chain,attempt: Int,merged: ProblemPassages.Decision,stop: Int): IO[(ProblemPassages.Decision,Int,Int)] =
      if(chain.reasons>=AnnotationAttempts.continuationLimit) rejected(key,window,state,index,chain,attempt,AnnotationAttempts.continuedReason,"model-output","{}")
      else IO(problemAnnotator.tailRequestFits(window,stop,ProblemPassages.carryAfter(state,window,merged.parts))).flatMap { fits =>
        if(!fits) rejected(key,window,state,index,chain,attempt,AnnotationAttempts.unrequestableReason,"model-output","{}")
        else {
          val partial=AnnotationPartial(merged,window.fragments.size,stop,chain.continuations+1,chain.partial.fold(Vector.empty[Int])(_.stops):+stop,chain.partial.fold(UUID.randomUUID())(_.chain))
          val fragments=window.fragments.size
          unit(claim,"continueAnnotation")(archive.continueAnnotation(claim,key,attempt,partial)).handleErrorWith(error => IO.raiseError(new PaidWriteFailure(error))).flatMap { reasons =>
            IO(logger.info(s"annotation answer continued jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total attempt=$attempt coveredFragments=$stop windowFragments=$fragments")) *>
              renewed *> ask(key,window,state,index,Chain(Some(partial),reasons))
          }
        }
      }
    private def rejected(key: CheckpointKey,window: ProblemPassages.Window,state: ProblemPassages.State,index: Int,chain: Chain,attempt: Int,reason: String,code: String,structure: String): IO[(ProblemPassages.Decision,Int,Int)] =
      unit(claim,"rejectAnnotation")(archive.rejectAnnotation(claim,key,attempt,reason,chain.prefix)).flatMap { reasons =>
        IO(logger.warn(s"annotation attempt failed jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total attempt=$attempt rejected=$reasons rejectionLimit=${AnnotationAttempts.rejectionLimit} reservationLimit=${AnnotationAttempts.reservationLimit} code=$code reason=$reason structure=$structure")) *>
          (if(reasons==AnnotationAttempts.rejectionLimit) failed(new AnnotationExhausted(reason),index,"annotation",attempt)
          else renewed *> ask(key,window,state,index,chain.copy(reasons=reasons)))
      }
    private def renewed: IO[Unit] = unit(claim,"renew")(Check(archive.renew(claim,leaseSeconds),"stale-claim","indexing claim is no longer current"))
    /** Embeds the window's pieces part by part, each part checkpointed and dropped (phase P reads the vectors back).
      * Before any is embedded, the window's pieces, their vectors and its Context spans must fit the budget. */
    def embed(delta: ProblemPassages.Delta,index: Int,attempt: Int): IO[Unit] = {
      val chunks=delta.pieces.map(_.chunk).toList
      val batchSize=config.indexing.embeddingBatchSize
      val batches=chunks.grouped(batchSize).toList
      val admitted=IO {
        val held=IndexingBudget.window(chunks.size,delta.context.size,dimensions)
        Check(held<=BigInt(config.maxIndexingBudgetBytes),IndexingBudget.exceededCode,s"indexing window would hold $held bytes, above the budget of ${config.maxIndexingBudgetBytes}")
      }
      val parts=batches.zipWithIndex.traverse_ { (batch,part) =>
        val key=IndexCheckpoints.embedding(claim,index,part,EmbeddingSpaceDescriptor.from(config.embedding).id,batch)
        def validated(vectors: List[List[Double]]): List[List[Double]] = { CheckpointJson.validateVectors(vectors,batch.size,dimensions); vectors }
        accepted(key,ownPart(key))(json => validated(CheckpointJson.vectors(json)),CheckpointJson.vectors)(answers.observed(IndexingStage.Embedding)(IO.defer {
          embedder.documentsGuarded(claim.owner,batch.map(_.text),unit(claim,"authorizeModelDispatch")(archive.authorizeModelDispatch(claim)))
        }).map(validated))
      }
      // A part accepted under another batch size addresses other pieces: none of the window's parts is reused.
      (admitted *> parts.recoverWith { case _: CheckpointInputMismatch =>
        unit(claim,"discardCheckpoints")(archive.discardCheckpoints(claim,IndexingStage.Embedding,index)).flatMap { discarded =>
          val currentParts=batches.size
          IO(logger.warn(s"accepted work discarded jobId=${claim.jobId} fence=${claim.fence} windowOrdinal=$index totalWindows=$total stage=embedding discardedParts=$discarded currentParts=$currentParts embeddingBatchSize=$batchSize"))
        } *> parts
      }).handleErrorWith(error => failed(error,index,"embedding",attempt))
    }
  }
  /** Phase P's rows (ingest-limits spec §5.2.4): the windows replayed from the job's accepted checkpoints (a missing one is
    * an internal fault: phase W accepted every one), validated window by window (ProblemRows.Validation), from window 0 or,
    * for an incremental publication (§5.6.2), from the parent's cut. A piece carries its passage's metadata after the window
    * `metadataHorizonWindows` after its own (or the last one): its passage's staged final row when that reaches the last
    * window (always under the default horizon), else P2 replays a second time, that many windows ahead, for the open
    * passage's metadata there (a closed passage's is its final row). An incremental publication first rewrites the
    * parent's pieces of the open passage B in the windows before the cut whose metadata that changes. Each pass reads the
    * source once; nothing of a window is kept after it. */
  private final class Replay(claim: Claim,total: Int,fetch: MessageFetch,val parent: Option[PublicationParent]) extends ProblemRows {
    private val dimensions=config.embedding.dimensions
    private val horizon=config.indexing.metadataHorizonWindows
    private val cut=parent.map(_.cut)
    private def accepted(key: CheckpointKey): Json = archive.checkpoint(claim,key).getOrElse(throw DomainError("internal","accepted window result missing for the publication"))
    /** The windows from window 0 or the cut on, one at a time. */
    private final class Steps {
      private val source=ProblemPassages.Source(claim.messages.reader(fetch))
      var state: ProblemPassages.State=cut.fold(ProblemPassages.State.start(claim.sessionId,claim.runId))(_.state)
      /** The next window's index. */
      var index: Int=cut.fold(0)(_.window)
      private var next=source.next(state.nextSource)
      def hasNext: Boolean = next.nonEmpty
      def step(): (Int,ProblemPassages.Window,ProblemPassages.Delta) = {
        val value=next.get
        val input=ProblemPassages.input(value,state.carry)
        val decision=ProblemPassages.decode(value,state.carry.nonEmpty,accepted(IndexCheckpoints.annotation(claim,index,input)))
        val delta=ProblemPassages.accept(state,value,decision)
        val result=(index,value,delta)
        state=delta.state; index+=1; next=source.next(state.nextSource)
        result
      }
      /** Steps until the state is the one after window `window`. */
      def advance(window: Int): Unit = while(index<=window && hasNext) step()
      def finish(): ProblemPassages.Delta = {
        Check(index==total,"internal","source window count changed")
        ProblemPassages.finish(state,source)
      }
    }
    def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
      val validation=new ProblemRows.Validation(claim.sessionId,cut.map(_.validation))
      val spans=new ProblemRows.Spans(cut.toVector.flatMap(value => value.state.open.map(open => ProblemPassages.SpanUpdate(open.passage.id,open.passage.spanCount-1,open.lastSpan))))
      var context=cut.fold(0L)(_.context)
      def step(index: Int,delta: ProblemPassages.Delta,released: Vector[ProblemPassages.SpanUpdate],opened: Vector[ProblemPassages.Passage]): Unit = {
        val coverage=delta.context.zipWithIndex.map((span,i) => (context+i,span)); context+=delta.context.size
        if(index>=from) write(index,ProblemRows.Passages(opened,delta.passages.filter(_.closed).map(_.passage),released,coverage))
      }
      // Passages first seen by this publication: from the open passage B on, which an incremental one writes again.
      var seen=cut.fold(0)(value => value.state.open.fold(value.state.nextPassageOrdinal)(_.passage.ordinal))
      // The first piece of each window from max(window - horizon, the window the open passage opened in): the windows a
      // next version may write pieces of again.
      var firstPieces=cut.fold(Vector.empty[Long])(_.firstPieces.dropRight(1))
      var openedIn=cut.fold(0)(_.firstWindow)
      var next=Option.empty[ProblemRows.Cut]
      val steps=new Steps
      while(steps.hasNext) {
        val first=math.max(steps.index.toLong-horizon,openedIn.toLong)
        firstPieces=(firstPieces:+steps.state.nextPieceOrdinal).takeRight((steps.index-first+1).toInt)
        if(steps.index==total-1) next=Some(ProblemRows.Cut(steps.index,horizon,steps.state,context,validation.snapshot,firstPieces))
        val open=steps.state.open.map(_.passage.id)
        val (index,window,delta)=steps.step()
        delta.state.open.map(_.passage.id) match {
          case None => openedIn=index+1
          case value => if(value!=open) openedIn=index
        }
        val released=spans.step(delta)
        validation.window(window,delta,released)
        val opened=delta.passages.filter(update => !update.closed && update.passage.ordinal>=seen).map(_.passage)
        seen=delta.state.nextPassageOrdinal
        step(index,delta,released,opened)
      }
      val finished=steps.finish()
      val released=spans.step(finished)
      val counts=validation.finish(total+1,finished,released)
      step(total,finished,released,Vector.empty)
      ProblemRows.Replayed(counts,next)
    }
    def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit = {
      val lead=new Steps
      /** The summary and tags of passage `ordinal` after window min(window + horizon, last window): from the last window
        * on, its staged final row (a passage open after the last window keeps its metadata when the finishing step closes it). */
      def metadata(ordinal: Int,window: Int): ProblemRows.Final =
        if(window.toLong+horizon>=total-1L) stored.passage(ordinal) else {
          lead.advance(window+horizon)
          lead.state.open.filter(_.passage.ordinal==ordinal).fold(stored.passage(ordinal))(open => ProblemRows.Final(open.passage.summary,open.passage.tags))
        }
      // The parent's pieces of B in the windows before the cut whose horizon reaches the re-done windows: a window whose
      // pieces' metadata changes is written again (its pieces under this run's ids, their texts and spans, and what
      // each has of its parent's chunk for its vector: ProblemRows.Embedded.Rewritten), one whose metadata stays keeps
      // its rows. A window's pieces of B were written together with one metadata (as a window
      // of a version's tail or of its rewrite region), so its first one is compared, a probe per window.
      for(value <- cut; b <- value.state.open) {
        val bFirst=value.state.nextPieceOrdinal-b.passage.pieceCount
        val windows=value.firstPieces.zip(value.firstPieces.drop(1)).zipWithIndex.iterator.map { case ((first,until),i) => (value.firstWindow+i,math.max(first,bFirst),until) }
          .filter((window,lo,until) => window>=from && lo<until)
        windows.grouped(PassageStorage.rowsPerBatch).foreach { group =>
          group.zip(stored.carried(group.map(_._2).toVector)).foreach { case ((window,lo,until),carried) =>
            val current=metadata(b.passage.ordinal,window)
            if(carried!=current) {
              val members=stored.members(lo,until)
              Check(members.map(_.ordinal.toLong)==(lo until until).toVector && members.forall(_.passageOrdinal==b.passage.ordinal),"internal","the parent's pieces of the open passage are not its members")
              write(window,members.map(member => member.copy(chunk=member.chunk.copy(id=ProblemPassages.pieceId(claim.runId,member.ordinal.toLong),summary=current.summary,tags=current.tags))))
            }
          }
        }
      }
      val trail=new Steps
      while(trail.hasNext) {
        val (index,_,delta)=trail.step()
        if(index>=from) {
          val chunks=delta.pieces.map(_.chunk).toList
          val vectors=chunks.grouped(config.indexing.embeddingBatchSize).zipWithIndex.flatMap { (batch,part) =>
            val key=IndexCheckpoints.embedding(claim,index,part,EmbeddingSpaceDescriptor.from(config.embedding).id,batch)
            val values=try CheckpointJson.vectors(accepted(key)) catch { case _: CheckpointInputMismatch => throw DomainError("internal","accepted embedding of another grouping for the publication") }
            CheckpointJson.validateVectors(values,batch.size,dimensions); values
          }.toVector
          val ordinals=delta.passages.map(update => update.passage.id->update.passage.ordinal).toMap
          write(index,delta.pieces.zip(vectors).map { (piece,vector) =>
            val ordinal=ordinals.getOrElse(piece.passageId,throw DomainError("internal","publication piece without its passage"))
            val value=metadata(ordinal,index)
            Check(piece.ordinal<=Int.MaxValue,"internal","publication piece ordinal exceeds the chunk ordinal range")
            ProblemRows.Piece(ordinal,piece.ordinal.toInt,piece.chunk.copy(summary=value.summary,tags=value.tags),ProblemRows.Embedded.Accepted(vector),piece.sourceSpan)
          })
        }
      }
      trail.finish()
      ()
    }
  }
  /** The count pass, through the reader the windows use: the source's windows (an incremental publication's from the
    * parent's cut on, after the windows before it). */
  private def count(claim: Claim,fetch: MessageFetch,parent: Option[PublicationParent]): Int = {
    val source=ProblemPassages.Source(claim.messages.reader(fetch))
    var cursor=parent.fold(ProblemPassages.SourceCursor.start)(_.cut.state.nextSource)
    var total=parent.fold(0)(_.cut.window)
    var next=source.next(cursor)
    while(next.nonEmpty) {
      Check(total<Int.MaxValue,"internal","source window count overflow")
      total+=1; cursor=next.get.next; next=source.next(cursor)
    }
    total
  }
  /** A job whose published generation it may continue (ingest-limits spec §5.6.2) indexes and publishes the windows from
    * that generation's cut on; any other one all its windows. Large is what the job indexes. */
  private def passages(claim: Claim,large: LargeJobs,fetch: MessageFetch,answers: Worker.Answers): IO[Unit] = unit(claim,"publicationParent")(archive.publicationParent(claim)).flatMap { parent =>
    IO.blocking(count(claim,fetch,parent)).flatMap { total =>
      val indexed=total-parent.fold(0)(_.cut.window)
      if(indexed>LargeJobs.windows && large==LargeJobs.Skipped)
        deferLarge(claim,total) *> IO(Worker.waitingSeconds(claim) match {
          case None => logger.info(s"large job deferred jobId=${claim.jobId} totalWindows=$total indexedWindows=$indexed largeJobWindows=${LargeJobs.windows}")
          case Some(waitingSeconds) => logger.info(s"large job deferred jobId=${claim.jobId} totalWindows=$total indexedWindows=$indexed largeJobWindows=${LargeJobs.windows} waitingSeconds=$waitingSeconds")
        })
      else indexWindows(claim,ProblemPassages.Source(claim.messages.reader(fetch)),total,parent,answers) *> publish(claim,total,fetch,parent)
    }
  }
  /** Back to the queue with its window count and without the attempt: claims that skip large jobs pass it by. */
  private def deferLarge(claim: Claim,total: Int): IO[Unit] =
    unit(claim,"defer")(Check(archive.defer(claim,total),"stale-claim","indexing claim is no longer current"))
  /** Phase W (ingest-limits spec §5.2.3): each window's decision and embedding parts accepted (checkpointed) in order;
    * between windows only the passage state with its bounded carry is kept. A window whose input (source and carry) an
    * earlier run of the source accepted takes that run's decision by reference (§5.4): after an append, the windows
    * below the previous revision's last one. Its pieces the run embeds itself: an embedding part is its own run's alone,
    * kept across the run's attempts and removed once the run has ended (IndexCheckpoints, ''What is kept'').
    *
    * Before the first window the attempt reads what its source publishes (`publishedContent`), once, and tells the
    * read of each window's decision whether the window is of published content ([[PublishedContent.covers]]): for
    * a job that embeds its session again under another embedding space those windows take the published decisions or
    * fail the job, and never reach the annotation model
    * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, U7.R13). Whether the job is one, the store
    * tells. Nothing but that value is kept of the publication. */
  private def indexWindows(claim: Claim,source: ProblemPassages.Source,total: Int,parent: Option[PublicationParent],answers: Worker.Answers): IO[Unit] = {
    val windows=new Windows(claim,total,answers)
    // A window reads its messages from the database.
    def loop(published: Option[PublishedContent],state: ProblemPassages.State,index: Int): IO[Unit] = IO.blocking(source.next(state.nextSource)).flatMap {
      case None =>
        IO(Check(index==total,"internal","source window count changed")) *> IO {
          val decisions=windows.reusedDecisions.get
          if(annotationContinuations) {
            val continued=windows.continuedWindows.get; val resumed=windows.resumedWindows.get
            logger.info(s"windows accepted jobId=${claim.jobId} fence=${claim.fence} totalWindows=$total reusedDecisions=$decisions continuedWindows=$continued resumedWindows=$resumed")
          } else logger.info(s"windows accepted jobId=${claim.jobId} fence=${claim.fence} totalWindows=$total reusedDecisions=$decisions")
        }
      case Some(window) =>
        val input=ProblemPassages.input(window,state.carry)
        val key=IndexCheckpoints.annotation(claim,index,input)
        windows.decision(key,window,state,index,published.exists(_.covers(window))).flatMap { (value,attempt) =>
          IO(ProblemPassages.accept(state,window,value)).handleErrorWith(_ => IO.raiseError(DomainError("internal","invalid accepted annotation state"))).flatMap { delta =>
            windows.embed(delta,index,attempt) *> windows.report(index+1) *> loop(published,delta.state,index+1)
          }
        }
    }
    val first=parent.fold(0)(_.cut.window)
    windows.report(first) *> unit(claim,"publishedContent")(archive.publishedContent(claim)).flatMap(loop(_,parent.fold(ProblemPassages.State.start(claim.sessionId,claim.runId))(_.cut.state),first))
  }
  /** Phase P and the switch (ingest-limits spec §5.2.4), then the retirement: of the replaced generation's search rows,
    * and of the run's own embedding parts, which nothing reads once the switch committed. The job is Complete once
    * switched, so a failed retirement is left to the maintenance pass. */
  private def publish(claim: Claim,total: Int,fetch: MessageFetch,parent: Option[PublicationParent]): IO[Unit] = {
    val kind=parent.fold("root")(value => s"incremental parent=${value.generation} parentVersion=${value.version} cutWindow=${value.cut.window}")
    IO(logger.info(s"publication started jobId=${claim.jobId} fence=${claim.fence} totalWindows=$total publication=$kind")) *>
    publishStage(unit(claim,"publishProblems")(Check(archive.publishProblems(claim,new Replay(claim,total,fetch,parent)),"stale-claim","indexing claim is no longer current"))).timed.flatMap { (elapsed,_) =>
      val seconds=elapsed.toSeconds
      IO(logger.info(s"publication switched jobId=${claim.jobId} fence=${claim.fence} totalWindows=$total seconds=$seconds"))
    } *>
      unit(claim,"retire")(archive.retire(claim)).handleErrorWith { error =>
        val exceptionClass=Worker.exceptionClass(error); val sqlState=Worker.sqlState(error)
        IO(logger.warn(s"retirement left to maintenance jobId=${claim.jobId} exceptionClass=$exceptionClass sqlState=$sqlState"))
      }
  }
  /** The end of an attempt's lease as the worker knows it (restart-robustness spec §4): on this process's monotonic clock,
    * from before the claim or the last renewal that set it, less the skew margin; never later than the stored end. */
  private final class AttemptLease(claimed: Deadline) {
    @volatile private var tracked=claimed+leases.lease-leases.skewMargin
    def renewed(at: Deadline): Unit = tracked=at+leases.lease-leases.skewMargin
    def end: Deadline = tracked
    def timeLeft: FiniteDuration = tracked.timeLeft
  }
  /** One attempt of `claim`; what its lane learns of it (Worker.Attempt): the stage of a classified provider failure that
    * ended it (only with `indexing.providerBackoff`), and the upstreams that answered one of its calls with a completed 2xx. */
  private def process(claim: Claim,large: LargeJobs,lease: AttemptLease): IO[Worker.Attempt] =
    if(providerBackoff) {
      val answers=new Worker.Answers.Recorded
      attempt(claim,large,lease,answers).map(failed => Worker.Attempt(failed,answers.upstreams))
    }
    // Off: the calls as they are (Answers.Off) and the one constant attempt, nothing observed.
    else attempt(claim,large,lease,Worker.Answers.Off).as(Worker.Attempt.unobserved)
  private def attempt(claim: Claim,large: LargeJobs,lease: AttemptLease,answers: Worker.Answers): IO[Option[IndexingStage]] = {
    val work=Dispatcher.sequential[IO](await=true).use(dispatcher => passages(claim,large,Worker.messageFetch(config,snapshots,dispatcher),answers))
    // The tracked end counts from before the try that renewed, a repeat's own.
    val renew=(IO.sleep(leases.renewal) *> again(claim,"renew")(IO(Deadline.now).flatMap(at => IO.blocking(Check(archive.renew(claim,leaseSeconds),"stale-claim","indexing claim is no longer current")).as(at))).flatMap(at => IO(lease.renewed(at)))).foreverM
    IO.race(work,renew).as(Option.empty[IndexingStage]).handleErrorWith { failure =>
      val (stage,error,reservation)=failure match { case StagedFailure(stage,error,reservation) => (Some(stage),error,reservation); case error => (None,error,None) }
      val provider=if(providerBackoff) ProviderBackoff.classify(stage,error) else None
      error match {
        case error: DomainError if Worker.fatal(error) => IO.raiseError(error)
        case _ if Worker.transient(error) => holdTransient(claim,stage,error,lease).as(None)
        case _ if provider.nonEmpty && stage.nonEmpty => holdProvider(claim,ProviderFailure(failureCode(error),stage.get,provider.get,reservation),error,lease).as(stage)
        case _ =>
          val code=failureCode(error)
          val exceptionClass=Worker.exceptionClass(error)
          val origin=failureOrigin(error); val details=failureDetails(error); val reason=details.reason; val httpStatus=details.httpStatus
          val sqlState=Worker.sqlState(error)
          val alert=if(providerBackoff) ProviderBackoff.alert(stage,error) else None
          IO(alert.foreach { status =>
            val failureStage=stage.fold("none")(_.toString)
            logger.warn(s"model provider configuration alert jobId=${claim.jobId} stage=$failureStage code=$code httpStatus=$status: recorded as before, not held")
          }) *> IO(Worker.storageCode(error) match {
            case None => logger.warn(s"job failed jobId=${claim.jobId} code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin reason=$reason httpStatus=$httpStatus")
            case Some(storageCode) => logger.warn(s"job failed jobId=${claim.jobId} code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin reason=$reason httpStatus=$httpStatus storageCode=$storageCode")
          }) *> unit(claim,"fail") {
            stage match { case Some(value) => archive.fail(claim,code,value); case None => archive.fail(claim,code) }
          }.handleErrorWith {
            case fatal: DomainError if Worker.fatal(fatal) => IO.raiseError(fatal)
            case error => failureNotRecorded(claim,code,error)
          } *> IO.sleep(failureBackoff.delay).as(None)
      }
    }
  }
  /** A transient storage failure (restart-robustness spec §4; Worker.transientClasses): the job held with back-off, or
    * failed at the consecutive limit. The record is the fenced transaction of `fail`, tried again after a failure back-off
    * (at most the lease left) while the store cannot take it, a try's lock wait ran out, or a try reached its deadline
    * (R-a2 M1: an unknown outcome, read again under the fence; Worker.recordRetriedClasses), as long as the lease has
    * `minimumTry` left; each try by one deadline min(now + `leases.recordTry`, the tracked lease end); then, as any failure
    * not recorded, the job keeps its lease. Every other error is reported at once. A try writes only while the claim still
    * holds the job; cancellation schedules no further try (the one in flight ends by its deadline); no model is called
    * meanwhile. */
  private def holdTransient(claim: Claim,stage: Option[IndexingStage],error: Throwable,lease: AttemptLease): IO[Unit] = {
    val sqlState=StorageFailure.state(error).getOrElse("none")
    val errorClass=StorageFailure.reported(error).getClass.getSimpleName; val failureStage=stage.fold("none")(_.toString); val code=Jobs.transientCode
    fencedRecord(claim,"holdTransient",lease,error)(deadline => archive.holdTransient(claim,stage,deadline)).flatMap {
      case TransientOutcome.Held(consecutive,nextAttemptAt) => IO(Worker.storageCode(error) match {
        case None => logger.warn(s"job held jobId=${claim.jobId} code=$code sqlState=$sqlState class=$errorClass stage=$failureStage consecutive=$consecutive nextAttemptAt=$nextAttemptAt")
        case Some(storageCode) => logger.warn(s"job held jobId=${claim.jobId} code=$code sqlState=$sqlState class=$errorClass stage=$failureStage consecutive=$consecutive nextAttemptAt=$nextAttemptAt storageCode=$storageCode")
      })
      case TransientOutcome.Exhausted(consecutive) => IO(Worker.storageCode(error) match {
        case None => logger.warn(s"job failed jobId=${claim.jobId} code=$code sqlState=$sqlState class=$errorClass stage=$failureStage consecutive=$consecutive nextAttemptAt=none")
        case Some(storageCode) => logger.warn(s"job failed jobId=${claim.jobId} code=$code sqlState=$sqlState class=$errorClass stage=$failureStage consecutive=$consecutive nextAttemptAt=none storageCode=$storageCode")
      })
      case TransientOutcome.Ended =>
        IO(logger.info(s"job not held jobId=${claim.jobId} code=$code sqlState=$sqlState class=$errorClass stage=$failureStage: the claim ended"))
    }.handleErrorWith {
      case fatal: DomainError if Worker.fatal(fatal) => IO.raiseError(fatal)
      case recording => failureNotRecorded(claim,code,recording)
    } *> IO.sleep(failureBackoff.delay)
  }
  /** A failure record's tries (`holdTransient`): `write` by one deadline min(now + `leases.recordTry`, the tracked lease end),
    * tried again after a failure back-off (at most the lease left) while the store cannot take it, a try's lock wait ran
    * out, or a try reached its deadline (Worker.recordRetriedClasses), as long as the lease has `minimumTry` left; then
    * the last error is raised. A try that the store refused because another writer committed first is made again at
    * once, by a deadline of its own, a bounded number of times in a row (StoreUnits), one line for each; a try still
    * refused then is tried again after the failure back-off, as one the store cannot take. */
  private def fencedRecord[A](claim: Claim,name: String,lease: AttemptLease,first: Throwable)(write: Deadline => A): IO[A] = {
    // `repeated`: the tries in a row that the store refused for another writer and that were made again at once.
    def record(last: Throwable,repeated: Int): IO[A] = IO(Deadline.now).flatMap { now =>
      val end=lease.end; val deadline=if(now+leases.recordTry<end) now+leases.recordTry else end
      if(end-now<leases.minimumTry) IO.raiseError(last)
      else IO.blocking(write(deadline)).handleErrorWith {
        case refused if repeated<repeats.limit && StoreUnits.refused(refused) =>
          IO(logger.info(s"job unit repeated jobId=${claim.jobId} fence=${claim.fence} unit=$name repeat=${repeated+1} code=${Worker.refusedCode}")) *>
            IO.sleep(repeats.pause.min(lease.timeLeft.max(Duration.Zero))) *> record(refused,repeated+1)
        case refused if Worker.recordRetried(refused) => IO.sleep(failureBackoff.delay.min(lease.timeLeft.max(Duration.Zero))) *> record(refused,0)
        case other => IO.raiseError(other)
      }
    }
    record(first,0)
  }
  /** A classified model-provider failure (`indexing.providerBackoff`, ProviderBackoff): recorded as `holdTransient` records
    * a database one, by `archive.holdProvider` in tries of the same bounds; one line per outcome (a hold: its job, stage,
    * code, HTTP status, hold number and end). No model is called meanwhile. */
  private def holdProvider(claim: Claim,failure: ProviderFailure,error: Throwable,lease: AttemptLease): IO[Unit] = {
    val code=failure.code; val stage=failure.stage.toString; val failureClass=failure.failureClass.key
    val httpStatus=ProviderBackoff.status(error).fold("unavailable")(_.toString); val reservation=failure.reservation.fold("none")(_.toString)
    fencedRecord(claim,"holdProvider",lease,error)(deadline => archive.holdProvider(claim,failure,deadline)).flatMap {
      case ProviderOutcome.Held(hold,holdEnds) =>
        IO(logger.warn(s"job held jobId=${claim.jobId} code=$code httpStatus=$httpStatus stage=$stage class=$failureClass hold=$hold holdEnds=$holdEnds reservation=$reservation"))
      case ProviderOutcome.Failed(consecutive,terminal) =>
        val limit=terminal.fold("recorded")(_.key)
        IO(logger.warn(s"job failed jobId=${claim.jobId} code=$code httpStatus=$httpStatus stage=$stage class=$failureClass consecutive=$consecutive limit=$limit reservation=$reservation"))
      case ProviderOutcome.Parked =>
        IO(logger.info(s"job not held jobId=${claim.jobId} code=$code httpStatus=$httpStatus stage=$stage: the owner's indexing no longer admits the claim, parked"))
      case ProviderOutcome.Ended =>
        IO(logger.info(s"job not held jobId=${claim.jobId} code=$code httpStatus=$httpStatus stage=$stage: the claim ended"))
    }.handleErrorWith {
      case fatal: DomainError if Worker.fatal(fatal) => IO.raiseError(fatal)
      case recording => failureNotRecorded(claim,code,recording)
    } *> IO.sleep(failureBackoff.delay)
  }
  /** The job keeps its lease: it is claimed again once the lease expires, or ends lease-exhausted. */
  private def failureNotRecorded(claim: Claim,failureCode: String,error: Throwable): IO[Unit] = {
    val code=this.failureCode(error); val exceptionClass=Worker.exceptionClass(error); val origin=failureOrigin(error); val sqlState=Worker.sqlState(error)
    IO(Worker.storageCode(error) match {
      case None => logger.warn(s"job failure not recorded jobId=${claim.jobId} failureCode=$failureCode code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin")
      case Some(storageCode) => logger.warn(s"job failure not recorded jobId=${claim.jobId} failureCode=$failureCode code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin storageCode=$storageCode")
    })
  }
  private def claimFailed(error: Throwable): IO[Worker.Iteration] = {
    val code=failureCode(error); val exceptionClass=Worker.exceptionClass(error); val origin=failureOrigin(error); val sqlState=Worker.sqlState(error)
    IO(Worker.storageCode(error) match {
      case None => logger.warn(s"job claim failed code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin")
      case Some(storageCode) => logger.warn(s"job claim failed code=$code exceptionClass=$exceptionClass sqlState=$sqlState origin=$origin storageCode=$storageCode")
    }).as(Worker.Iteration.ClaimFailed)
  }
  /** A claim, with this process's time from before it (an attempt's lease is tracked from there). A claim that the
    * store refused because another writer committed first took no job and charged none: it is made again at once, a
    * bounded number of times (StoreUnits), each try with its own time, one line for each repeat; still refused, it has
    * failed as any claim fails, and the lane asks again after the failure back-off. */
  private def claimed[A](claim: => A): IO[(A,Deadline)] =
    StoreUnits.unrefused(repeats,repeat => IO(logger.info(s"job claim repeated repeat=$repeat code=${Worker.refusedCode}")))(IO(Deadline.now).flatMap(before => IO.blocking(claim).map(_ -> before)))
  private def iteration: IO[Worker.Iteration] = admission.annotationSession.use { _ =>
    admission.largeJob.use { admitted =>
      val large=if(admitted) LargeJobs.Admitted else LargeJobs.Skipped
      // A claim decodes no message (ingest-limits spec §5.2.1): it waits for no snapshot admission.
      claimed(archive.claim(profiles.knownProfiles,ClaimScope.AllOwners,leaseSeconds,large)).redeemWith(claimFailed,{
        case (None,_) => IO.pure(Worker.Iteration.Idle)
        case (Some(claim),claimed) => process(claim,large,new AttemptLease(claimed)).map(Worker.Iteration.Processed(_))
      })
    }
  }
  def once: IO[Boolean] = iteration.map(_.processed)
  /** One claim of today's order (tests): what its lane learns of the attempt (None: nothing was claimed). */
  private[chronicle] def onceObserved: IO[Option[Worker.Attempt]] = iteration.map {
    case Worker.Iteration.Processed(attempt) => Some(attempt)
    case _ => None
  }
  /** `indexing.claimOrder` (read at start). */
  private val claimOrder = ClaimOrderMode.of(config)
  /** One claim of `lane` in the waiting order (ClaimOrder); a large lane runs it holding its large-job permit (`inLane`). A
    * contended claim (its probes ran out) waits like an idle one. */
  private def laneIteration(lane: ClaimLane): IO[Worker.Iteration] = admission.annotationSession.use { _ =>
    claimed(archive.claimInLane(profiles.knownProfiles,ClaimScope.AllOwners,leaseSeconds,lane)).redeemWith(claimFailed,{
      case (ClaimOutcome.Idle | ClaimOutcome.Contended,_) => IO.pure(Worker.Iteration.Idle)
      case (ClaimOutcome.Claimed(claim),claimed) =>
        IO(claim.facts.foreach(facts => logger.log(izumi.logstage.api.Log.Level.Info)(izumi.logstage.api.Log.Message.raw(ClaimFacts.logLine(claim.jobId,facts,lane,java.time.Instant.now()))))) *>
          process(claim,lane.large,new AttemptLease(claimed)).map(Worker.Iteration.Processed(_))
    })
  }
  /** A large lane of the waiting order owns a large-job permit while it runs; the other lanes never take one. */
  private def inLane[A](lane: ClaimLane)(work: IO[A]): IO[A] = (if(lane.kind==ClaimLane.Kind.Large) admission.largeJobOwned else Resource.unit[IO]).use(_ => work)
  /** One claim of `lane` in the waiting order (tests): true when a job was processed. */
  def onceInLane(lane: ClaimLane): IO[Boolean] = inLane(lane)(laneIteration(lane)).map(_.processed)
  /** A worker lane: its index and its cool-down (`indexing.providerBackoff`), in this process's memory only. */
  private[chronicle] final class Lane(val index: Int) {
    val pause = new Worker.LanePause(coolDown)
  }
  /** One iteration of `lane` (its claim of the waiting order, else today's) and how long the lane then waits before its next
    * claim: after an attempt nothing, or with `indexing.providerBackoff` its cool-down (Worker.LanePause); idle the idle
    * delay; after a failed claim the failure back-off. Under the waiting order a large lane holds its large-job permit throughout
    * (`inLane` around the whole loop), its pause included. While embedding is held (Embedder.onHold: the embedding service
    * reports another manifest than the bound one) the lane makes no claim and waits the idle delay, and it claims as
    * before once the hold has ended. The lane asks before each claim, and a claim that had begun when the hold began is
    * completed and its attempt charged. So at the beginning of a hold at most one attempt per lane is charged: the job
    * in flight, or the one whose claim had begun. */
  private[chronicle] def step(lane: Lane): IO[FiniteDuration] = embedder.onHold.flatMap {
    case true => IO.pure(idleDelay)
    case false => (claimOrder match {
      case ClaimOrderMode.SourceId => iteration
      case ClaimOrderMode.Waiting(largeLanes,bulkLanes) => laneIteration(ClaimLane.of(lane.index,largeLanes,bulkLanes))
    }).flatMap {
      case Worker.Iteration.Processed(attempt) => if(providerBackoff) paused(lane,attempt) else IO.pure(Duration.Zero)
      case Worker.Iteration.Idle => IO.pure(idleDelay)
      case Worker.Iteration.ClaimFailed => IO.pure(failureBackoff.delay)
    }
  }
  private def paused(lane: Lane,attempt: Worker.Attempt): IO[FiniteDuration] = IO(lane.pause.after(attempt)).flatMap { change =>
    val index=lane.index
    IO(change.reset.foreach(upstream => logger.info(s"indexing lane cool-down reset lane=$index upstream=$upstream"))) *>
      IO(change.paused.foreach { (upstream,level,pause) =>
        val seconds=pause.toSeconds
        logger.warn(s"indexing lane paused lane=$index upstream=$upstream level=$level pauseSeconds=$seconds")
      }).as(change.delay)
  }
  /** The loop of lane `index`: its iterations, each followed by the wait `step` gives. */
  private[chronicle] def lane(index: Int): IO[Nothing] = {
    val value=new Lane(index)
    val loop=step(value).flatMap(delay => if(delay==Duration.Zero) IO.unit else IO.sleep(delay)).foreverM
    claimOrder match {
      case ClaimOrderMode.SourceId => loop
      case ClaimOrderMode.Waiting(largeLanes,bulkLanes) => inLane(ClaimLane.of(index,largeLanes,bulkLanes))(loop)
    }
  }
  def run: IO[Nothing] = {
    val retired=IO(config.maxSmallJobBudgetBytes.foreach(value => logger.warn(s"retired configuration key ignored key=maxSmallJobBudgetBytes value=$value: a job's heap is one window, bounded by maxIndexingBudgetBytes")))
    val publication=IO {
      val incremental=config.indexing.incrementalPublication; val horizon=config.indexing.metadataHorizonWindows
      logger.info(s"indexing publication incrementalPublication=$incremental metadataHorizonWindows=$horizon")
    }
    val lanes=List.tabulate(config.indexing.annotationSessions)(lane)
    retired *> publication *> lanes.parSequence.map(_.head)
  }
}
object Worker {
  private enum Iteration {
    case Processed(attempt: Attempt)
    case Idle,ClaimFailed
    def processed: Boolean = this match { case Processed(_) => true; case _ => false }
  }
  /** What a lane learns of an attempt it ran (provider back-off, lane cool-down): the stage of the classified provider
    * failure that ended it (None: none, or `indexing.providerBackoff` off), and the upstreams (stages) that answered a call
    * of the attempt with a completed 2xx exchange. */
  private[chronicle] final case class Attempt(providerFailure: Option[IndexingStage],answered: Set[IndexingStage])
  private[chronicle] object Attempt {
    /** Every attempt of a worker with `indexing.providerBackoff` off: nothing observed. */
    val unobserved: Attempt = Attempt(None,Set.empty)
  }
  /** How an attempt observes its model calls (provider back-off, lane cool-down): with the flag off `Off`, the call itself. */
  private[chronicle] sealed trait Answers {
    def observed[A](stage: IndexingStage)(call: IO[A]): IO[A]
  }
  private[chronicle] object Answers {
    /** `indexing.providerBackoff` off: the call as it is, without attempting or classifying its result or any state. */
    object Off extends Answers {
      def observed[A](stage: IndexingStage)(call: IO[A]): IO[A] = call
    }
    /** The upstreams that answered an attempt's calls with a completed 2xx (`answered`). */
    final class Recorded extends Answers {
      private val seen=new java.util.concurrent.atomic.AtomicReference[Set[IndexingStage]](Set.empty)
      def upstreams: Set[IndexingStage] = seen.get
      def observed[A](stage: IndexingStage)(call: IO[A]): IO[A] = call.attempt.flatMap { result =>
        IO(if(answered(result)) { seen.updateAndGet(_+stage); () }) *> IO.fromEither(result)
      }
    }
    /** A completed 2xx exchange: the call returned, or its answer, read in full, was rejected for its content (a
      * ModelRejection or a `model-output` code). No answer: a non-2xx status, a deadline or a transport failure (also after
      * 2xx headers), and the response-byte bound, whose body JsonHttp cuts off at maxBytes + 1 bytes, before its end. */
    def answered(result: Either[Throwable,?]): Boolean = result match {
      case Right(_) => true
      case Left(error) => ModelRejection.classify(error) match {
        case Some(rejection) if rejection.reason==ModelRejectionReason.ResponseByteBound => false
        case Some(_) => true
        case None => error match {
          case DomainError(code,_) => code=="model-output" || code.startsWith("model-output/")
          case _ => false
        }
      }
    }
  }
  /** A lane's cool-down (provider back-off option c): `delay(level)` before its next claim after its `level`-th provider
    * failure without a reset: base, then times `factor` up to `cap`. */
  final case class CoolDown(base: FiniteDuration,factor: Int,cap: FiniteDuration) {
    def delay(level: Int): FiniteDuration = Iterator.iterate(base.min(cap))(value => (value*factor.toLong).min(cap)).drop(level-1).next()
  }
  object CoolDown {
    /** 1, 2, 4, 8, then 15 minutes. */
    val production: CoolDown = CoolDown(60.seconds,2,15.minutes)
  }
  /** What one attempt did to a lane's cool-down: the upstream whose completed 2xx reset it, and the pause it started. */
  private[chronicle] final case class PauseChange(reset: Option[IndexingStage],paused: Option[(IndexingStage,Int,FiniteDuration)]) {
    def delay: FiniteDuration = paused.fold(Duration.Zero)(_._3)
  }
  /** One lane's cool-down, in memory (a restart clears it): after a provider failure of the attempt the lane just ran
    * (Attempt.providerFailure), the lane waits `delay(level)` before its next claim, the level one more than before; only a
    * completed 2xx from the upstream that failed last, in a later attempt of the lane, resets the level (applied before
    * that attempt's own failure, which then starts at the first pause). Other attempts change nothing and pause nothing. */
  private[chronicle] final class LanePause(coolDown: CoolDown) {
    private var level=0
    private var failed=Option.empty[IndexingStage]
    def current: (Int,Option[IndexingStage]) = synchronized((level,failed))
    def after(attempt: Attempt): PauseChange = synchronized {
      val reset=failed.filter(attempt.answered)
      if(reset.nonEmpty) { level=0; failed=None }
      attempt.providerFailure match {
        case Some(stage) =>
          level+=1; failed=Some(stage)
          PauseChange(reset,Some((stage,level,coolDown.delay(level))))
        case None => PauseChange(reset,None)
      }
    }
  }
  /** How long the job of a claim of the waiting order (ClaimFacts) has waited; None under today's order. */
  private def waitingSeconds(claim: Claim): Option[Long] =
    claim.facts.flatMap(_.waitingSince).map(since => java.time.Duration.between(since,java.time.Instant.now()).getSeconds)
  /** A job's message fetching (ingest-limits spec §5.2.2): within `maxIndexingBudgetBytes` per message, and a message above
    * SnapshotAdmission.largeBodyBytes under the snapshot admission's permit, one at a time in the process like large ingests. */
  private[chronicle] def messageFetch(config: Config,snapshots: SnapshotAdmission,dispatcher: Dispatcher[IO]): MessageFetch =
    MessageFetch(config.maxIndexingBudgetBytes,new LargeDecodes {
      def apply[A](decode: => A): A = dispatcher.unsafeRunSync(snapshots.claim(IO.blocking(decode)))
    })
  /** What the lines of a failure name (their `exceptionClass` and `sqlState`): of a storage failure what its backend
    * reported (StorageFailure.reported, StorageFailure.state), of any other error its own class and no state. */
  private def exceptionClass(error: Throwable): String = StorageFailure.reported(error).getClass.getName
  private def sqlState(error: Throwable): String = StorageFailure.state(error).getOrElse("unavailable")
  /** Invariant and configuration faults end the worker run (and with it the server), wherever they arise in a job. */
  private def fatal(error: DomainError): Boolean = Set("model-telemetry-invariant","internal","config").contains(error.code)
  /** How long a worker lane stays idle after recording a failed job; also the interval of a transient failure's record tries. */
  final case class FailureBackoff(delay: FiniteDuration)
  object FailureBackoff {
    val production: FailureBackoff = FailureBackoff(2.seconds)
  }
  /** An attempt's lease (restart-robustness spec §4): `lease` long, renewed every `renewal`, its end tracked less `skewMargin`;
    * a try of a transient failure's record ends by `recordTry` from its start (and never past the tracked end): with the
    * abort of its connection at that deadline, within 5 s (R-a2 M1). No try of a record starts with less than `minimumTry`
    * of the tracked lease left: a store does not take a record in so little (the PostgreSQL runtime refuses a try with
    * less than the same time to its deadline). */
  final case class Leases(lease: FiniteDuration,renewal: FiniteDuration,skewMargin: FiniteDuration,recordTry: FiniteDuration,minimumTry: FiniteDuration)
  object Leases {
    val production: Leases = Leases(300.seconds,30.seconds,5.seconds,4500.millis,100.millis)
  }
  /** The storage failures not charged to the attempts (restart-robustness spec §4), a job's transient ones: the store
    * could not take the work now (unavailable, out of capacity), it ended a statement at its time limit, or a publication
    * met an earlier attempt of its job still writing in the store. */
  private[chronicle] val transientClasses: Set[StorageFailureClass] =
    Set(StorageFailureClass.Unavailable,StorageFailureClass.Overloaded,StorageFailureClass.DeadlineExceeded,StorageFailureClass.LeftoverStaging)
  /** The storage failures after which a try of a failure record is made again (`fencedRecord`): the transient ones, a
    * try's lock wait that ran out of the try's bound, and a try that reached its deadline (its outcome unknown). */
  private[chronicle] val recordRetriedClasses: Set[StorageFailureClass] = transientClasses++Set(StorageFailureClass.LockTimeout,StorageFailureClass.OutcomeUnknown)
  /** The storage failures after which the worker makes the unit again at once, within the attempt (StoreUnits): the
    * store refused it because another writer committed first, and nothing of it exists. A unit of a claimed job that is
    * still refused after the bounded repeats ends the attempt as a transient failure does: the job is held with back-off
    * and not charged. A failure record still refused is tried again as after a transient failure. Only a second store
    * raises the class: `transientClasses` and `recordRetriedClasses` are what PostgreSQL can raise. */
  private[chronicle] val repeatedClasses: Set[StorageFailureClass] = Set(StorageFailureClass.ConflictWithWriter)
  /** The code a repeat's line names: the class's in the stores' common vocabulary. */
  private val refusedCode: String = ponygirls.storage.StorageFailureClass.ConflictWithWriter.code
  /** What a line of a failure (`job failed`, `job held`, `job failure not recorded`, `job claim failed`) names in a last
    * field, `storageCode`, beside what it named before: the code of the failure's class in the stores' common
    * vocabulary (StorageFailure.code; what a repeat's line and a start's line name `code`, a name these lines have for
    * the job's failure). A failure has one when it is of the stores' common type, whose class no other field of the
    * line names, and when an adapter classified it with a class that only a second store raises
    * (StorageFailureClass.beyondPostgres); a start's line names the code of both (Main). None for every other error:
    * one that is no storage failure, and a failure an adapter classified with any other class, which the line names
    * by what the adapter reported and by its state. Every failure PostgreSQL raises is of that kind
    * (PostgresFailures.failure), and its lines are logged by the statements that logged them before. */
  private[chronicle] def storageCode(error: Throwable): Option[String] = error match {
    case _: ponygirls.storage.StorageFailure => StorageFailure.code(error)
    case failure: StorageFailure if StorageFailureClass.beyondPostgres(failure.failureClass) => StorageFailure.code(failure)
    case _ => None
  }
  private def transient(error: Throwable): Boolean = StorageFailure.classOf(error).exists(failureClass => transientClasses(failureClass) || repeatedClasses(failureClass))
  private def recordRetried(error: Throwable): Boolean = StorageFailure.classOf(error).exists(failureClass => recordRetriedClasses(failureClass) || repeatedClasses(failureClass))
}
