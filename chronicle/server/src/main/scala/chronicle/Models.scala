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
/** Cats entry point used by the server and by single-iteration callers. Only a fatal domain failure
  * leaves the worker; cancellation and defects stay on the original fiber. */
final class Worker private[chronicle](indexing: IndexingService[ponygirls.runtime.CheckedIO],coolDown: Worker.CoolDown) {
  def once: IO[Boolean] = indexing.once.flatMap(IO.fromEither)
  private[chronicle] def onceObserved: IO[Option[Worker.Attempt]] = indexing.onceObserved.flatMap(IO.fromEither)
  def onceInLane(lane: ClaimLane): IO[Boolean] = indexing.onceInLane(lane).flatMap(IO.fromEither)
  private[chronicle] final class Lane(val index: Int) {
    val pause = new Worker.LanePause(coolDown)
  }
  private[chronicle] def step(lane: Lane): IO[FiniteDuration] = indexing.step(lane.index,lane.pause).flatMap(IO.fromEither)
  private[chronicle] def lane(index: Int): IO[Nothing] = indexing.lane(index).flatMap(IO.fromEither)
  def run: IO[Nothing] = indexing.run.flatMap(IO.fromEither)
}
object Worker {
  private[chronicle] final class AnnotationExhausted(val reason: String) extends RuntimeException(AnnotationAttempts.exhaustedCode) {
    def code: String = if(reason==AnnotationAttempts.callLimitReason) AnnotationAttempts.reservationExhaustedCode else AnnotationAttempts.exhaustedCode
  }
  /** What a lane learns of an attempt it ran (provider back-off, lane cool-down): the stage of the classified provider
    * failure that ended it (None: none, or `indexing.providerBackoff` off), and the upstreams (stages) that answered a call
    * of the attempt with a completed 2xx exchange. */
  private[chronicle] final case class Attempt(providerFailure: Option[IndexingStage],answered: Set[IndexingStage])
  private[chronicle] object Attempt {
    /** Every attempt of a worker with `indexing.providerBackoff` off: nothing observed. */
    val unobserved: Attempt = Attempt(None,Set.empty)
  }
  /** With provider back-off off the call is passed through untouched. Otherwise only the upstreams
    * of completed exchanges are kept for the duration of this attempt. */
  private[chronicle] sealed trait Answers
  private[chronicle] object Answers {
    object Off extends Answers {
      def observed[A](stage: IndexingStage)(call: A): A = call
    }
    final class Recorded extends Answers {
      private val seen=new java.util.concurrent.atomic.AtomicReference[Set[IndexingStage]](Set.empty)
      def upstreams: Set[IndexingStage] = seen.get
      def record(stage: IndexingStage,result: Either[Throwable,?]): Unit =
        if(answered(result)) { seen.updateAndGet(_+stage); () }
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
  /** A job's message fetching (ingest-limits spec §5.2.2): within `maxIndexingBudgetBytes` per message, and a message above
    * SnapshotAdmission.largeBodyBytes under the snapshot admission's permit, one at a time in the process like large ingests. */
  private[chronicle] def messageFetch(config: Config,snapshots: SnapshotAdmission,dispatcher: Dispatcher[IO]): MessageFetch =
    MessageFetch(config.maxIndexingBudgetBytes,new LargeDecodes {
      def apply[A](decode: => A): A = dispatcher.unsafeRunSync(snapshots.claim(IO.blocking(decode)))
    })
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
  private[chronicle] val refusedCode: String = ponygirls.storage.StorageFailureClass.ConflictWithWriter.code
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
}
