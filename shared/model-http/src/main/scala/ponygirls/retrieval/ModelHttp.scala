package ponygirls.retrieval

import cats.effect.{IO,Ref,Resource}
import cats.effect.std.Semaphore
import cats.syntax.all.*
import io.circe.Json
import org.http4s.{Header,Headers,Method,Request,Status,Uri}
import org.http4s.client.Client
import org.http4s.ember.client.EmberClientBuilder
import org.typelevel.ci.CIString
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import ponygirls.runtime.BoundedSecretFile
import scala.concurrent.duration.*

/** Full operation URL and explicit credential reference. Empty file contents mean no auth;
  * an absent/unreadable file is an error, never an ambient credential fallback.
  */
final case class EmbeddingEndpoint(operationUrl: String,model: String,revision: String,dimensions: Int,sendDimensions: Boolean,documentPrefix: String,queryPrefix: String,normalization: String,credentialFile: String,deadline: FiniteDuration,maxResponseBytes: Int,maxBatch: Int,maxInputBytes: Int,maxRequestBytes: Int) {
  override def toString: String = "EmbeddingEndpoint(<redacted>)"
  def space: EmbeddingSpace = EmbeddingSpace(model,revision,dimensions,sendDimensions,queryPrefix,documentPrefix,normalization)
  def validate(): Unit = {
    JsonHttp.operationUri(operationUrl); space.validate()
    RetrievalChecks(credentialFile.nonEmpty && deadline>Duration.Zero && deadline<=1.day && maxResponseBytes>0 && maxRequestBytes>0 && maxInputBytes>0 && maxBatch>=1 && maxBatch<=1024,"config","invalid embedding bounds")
  }
}

/** No service policy/telemetry/annotation prompts. Can be composed with existing admission resources. */
object JsonHttp {
  private final case class DecoderFailure(error: Throwable) extends RuntimeException(null,null,false,false)
  def operationUri(endpoint: String): Uri = {
    val uri=Uri.fromString(endpoint).fold(_ => throw RetrievalError("config","invalid model endpoint"),identity)
    RetrievalChecks(Set("http","https").contains(uri.scheme.fold("")(_.value)) && uri.host.nonEmpty && uri.userInfo.isEmpty && uri.fragment.isEmpty,"config","full HTTP operation URL required")
    uri
  }
  def client(deadline: FiniteDuration): Resource[IO,Client[IO]] = {
    RetrievalChecks(deadline>Duration.Zero,"config","finite model transport deadline required")
    EmberClientBuilder.default[IO].withTimeout(deadline).withIdleConnectionTime(deadline).withMaxResponseHeaderSize(16384).build
  }
  def credential(path: String): IO[String] = IO.blocking {
    try {
      // Shared raw bounded reader; model policy deliberately permits empty auth
      // and retains Chronicle's trailing-whitespace stripping at this boundary.
      val value=BoundedSecretFile.read(Path.of(path),16384).stripTrailing()
      RetrievalChecks(!value.exists(c => c<' ' || c==127.toChar),"config","invalid model credential")
      value
    } catch { case error: RetrievalError => throw error; case _: Exception => throw RetrievalError("config","model credential file unavailable") }
  }
  def post[A](client: Client[IO],endpoint: String,credential: String,deadline: FiniteDuration,maxBytes: Int,payload: Json)(decode: Json => A): IO[A] =
    postF(client,endpoint,credential,deadline,maxBytes,payload)(json => IO(decode(json)))
  /** Capture accepted usage/output BEFORE releasing response resources. Cancellation
    * during release must not erase already accepted counters (Chronicle contract).
    */
  def postF[A](client: Client[IO],endpoint: String,credential: String,deadline: FiniteDuration,maxBytes: Int,payload: Json)(decode: Json => IO[A]): IO[A] =
    postAccepted(client,endpoint,credential,deadline,maxBytes,payload)(decode)(effect => IO.uncancelable(_ => effect))
  /** The callback remains inside response ownership but may be interrupted by the
    * deadline. Callers must preserve uncertain audit outcomes as failure, not success.
    */
  def postCancelableF[A](client: Client[IO],endpoint: String,credential: String,deadline: FiniteDuration,maxBytes: Int,payload: Json)(decode: Json => IO[A]): IO[A] =
    postAccepted(client,endpoint,credential,deadline,maxBytes,payload)(decode)(identity)
  /** [[postF]] with a check of the answer's headers: `check` is given the headers of an answer of a successful status
    * and decides first. A check that fails fails the call with its own error, whatever the body holds (a body that is
    * no JSON or beyond its bound included), and nothing of the answer is given to `decode`. The accepted value is
    * [[postF]]'s: captured before the response's resources are released, and not cancellable.
    */
  def postCheckedF[A](client: Client[IO],endpoint: String,credential: String,deadline: FiniteDuration,maxBytes: Int,payload: Json)(check: Headers => IO[Unit])(decode: Json => IO[A]): IO[A] =
    exchange(client,endpoint,credential,deadline,maxBytes,Some(payload))(posted)(check)(decode)(effect => IO.uncancelable(_ => effect))
  /** [[postCheckedF]] with a pure decoder. */
  def postChecked[A](client: Client[IO],endpoint: String,credential: String,deadline: FiniteDuration,maxBytes: Int,payload: Json)(check: Headers => IO[Unit])(decode: Json => A): IO[A] =
    postCheckedF(client,endpoint,credential,deadline,maxBytes,payload)(check)(json => IO(decode(json)))
  /** A GET of `endpoint` whose answer is JSON: no body is sent; the credential, the bounds and the failure codes are
    * those of [[post]]. Only a status of 200 to 299 is an answer: every other is `model-http`, a redirect too, and
    * the transport ([[client]]) follows none.
    */
  def get[A](client: Client[IO],endpoint: String,credential: String,deadline: FiniteDuration,maxBytes: Int)(decode: Json => A): IO[A] =
    exchange(client,endpoint,credential,deadline,maxBytes,None)(_.responseClass==Status.Successful)(_ => IO.unit)(json => IO(decode(json)))(identity)
  private def postAccepted[A](client: Client[IO],endpoint: String,credential: String,deadline: FiniteDuration,maxBytes: Int,payload: Json)(decode: Json => IO[A])(accept: IO[A] => IO[A]): IO[A] =
    exchange(client,endpoint,credential,deadline,maxBytes,Some(payload))(posted)(_ => IO.unit)(decode)(accept)
  /** The statuses whose body a POST decodes: http4s's `isSuccess`, which holds below 400. */
  private val posted: Status => Boolean = _.isSuccess
  /** One bounded exchange: a POST of `payload`, or a GET when there is none. `answered` says which statuses have a
    * body to decode; every other is `model-http`. */
  private def exchange[A](client: Client[IO],endpoint: String,credential: String,deadline: FiniteDuration,maxBytes: Int,payload: Option[Json])(answered: Status => Boolean)(check: Headers => IO[Unit])(decode: Json => IO[A])(accept: IO[A] => IO[A]): IO[A] = IO.defer {
    RetrievalChecks(deadline>Duration.Zero && maxBytes>0,"config","invalid model response/deadline bound")
    val uri=operationUri(endpoint)
    val base=payload.fold(Request[IO](Method.GET,uri))(json => Request[IO](Method.POST,uri).withEntity(json.noSpaces).putHeaders(Header.Raw(CIString("Content-Type"),"application/json")))
    RetrievalChecks(!credential.exists(c => c<' ' || c==127.toChar),"config","invalid model credential")
    val request=if(credential.isEmpty) base else base.putHeaders(Header.Raw(CIString("Authorization"),s"Bearer $credential"))
    client.run(request).use { response =>
      if(!answered(response.status)) IO.raiseError(RetrievalError("model-http",s"model returned HTTP ${response.status.code}"))
      else check(response.headers).handleErrorWith(error => IO.raiseError(DecoderFailure(error))) *> response.body.take(maxBytes.toLong+1).compile.to(Array).flatMap { bytes => accept(IO {
        RetrievalChecks(bytes.length<=maxBytes,"model-response-bound","model response byte bound exceeded")
        val text=try UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString catch { case _: Exception => throw RetrievalError("model-json","invalid model JSON") }
        io.circe.parser.parse(text).fold(_ => throw RetrievalError("model-json","invalid model JSON"),identity)
      }.flatMap(json => decode(json).handleErrorWith(error => IO.raiseError(DecoderFailure(error))))) }
    }.timeoutTo(deadline,IO.raiseError(RetrievalError("model-timeout","model deadline exceeded"))).handleErrorWith {
      case DecoderFailure(error) => IO.raiseError(error)
      case error: RetrievalError => IO.raiseError(error)
      case _ => IO.raiseError(RetrievalError("model-transport","model transport failed"))
    }
  }
}

object EmbeddingCodec {
  def payload(model: String,text: List[String],dimensions: Int,sendDimensions: Boolean): Json = {
    val fields=List("model"->Json.fromString(model),"input"->Json.arr(text.map(Json.fromString)*),"encoding_format"->Json.fromString("float"))
    Json.obj((fields++(if(sendDimensions) List("dimensions"->Json.fromInt(dimensions)) else Nil))*)
  }
  def decode(json: Json,count: Int,dimensions: Int): List[List[Double]] = {
    def fail(detail: String): Nothing = throw RetrievalError("model-output",detail)
    val data=json.hcursor.get[List[Json]]("data").fold(_ => fail("missing embedding data"),identity)
    RetrievalChecks(data.size==count,"model-output","embedding count mismatch")
    val indexed=data.map { value =>
      val index=value.hcursor.get[Int]("index").fold(_ => fail("missing embedding index"),identity)
      val vector=value.hcursor.get[List[Double]]("embedding").fold(_ => fail("invalid embedding"),identity)
      try Vectors.validate(vector,dimensions) catch { case _: RetrievalError => fail("invalid vector dimension/value") }
      (index,vector)
    }
    RetrievalChecks(indexed.map(_._1).sorted==(0 until count).toList,"model-output","invalid embedding indices")
    indexed.sortBy(_._1).map(_._2)
  }
}

enum EmbeddingPurpose { case Document, Query }
enum ModelOutcome { case Complete, Failed, Cancelled }
/** Labels only: no URLs, owners, prompts, credentials, response bodies or vectors. */
trait EmbeddingTelemetry {
  def queued(purpose: EmbeddingPurpose): IO[Unit]
  def started(purpose: EmbeddingPurpose): IO[Unit]
  def finished(purpose: EmbeddingPurpose,outcome: ModelOutcome): IO[Unit]
}
object EmbeddingTelemetry {
  val noop: EmbeddingTelemetry = new EmbeddingTelemetry {
    def queued(purpose: EmbeddingPurpose): IO[Unit] = IO.unit
    def started(purpose: EmbeddingPurpose): IO[Unit] = IO.unit
    def finished(purpose: EmbeddingPurpose,outcome: ModelOutcome): IO[Unit] = IO.unit
  }
}
trait EmbeddingClient {
  def documents(text: List[String]): IO[List[List[Double]]]
  /** A successful grant admits this request. Queuing clients must run the check after acquiring
    * a running slot and resolving credentials, immediately before handing the request to the transport. */
  def documents(text: List[String],admit: IO[Unit]): IO[List[List[Double]]] = admit *> IO.defer(documents(text))
  def query(text: String): IO[List[Double]]
}
object EmbeddingClient {
  /** Queue + running slots bounded, cancellation releases both. Deadline includes admission. */
  def resource(config: EmbeddingEndpoint,maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry): Resource[IO,EmbeddingClient] =
    JsonHttp.client(config.deadline).evalMap(client => make(client,config,maxConcurrent,maxQueued,telemetry))
  def make(client: Client[IO],config: EmbeddingEndpoint,maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry): IO[EmbeddingClient] =
    guarded(client,config,maxConcurrent,maxQueued,telemetry,EmbeddingGuard.none)
  /** [[make]]'s client whose calls pass `guard` in the two places [[EmbeddingGuard]] names. `before` is asked when a
    * call begins, and again when the call holds its running slot and its credential, immediately before the caller's
    * `admit`: a failure fails the call there; `admit` does not run and nothing is sent. `answer` is the check of the
    * answer's headers ([[JsonHttp.postChecked]]): a failure fails the call, and no vector of the answer is given. */
  private[retrieval] def guarded(client: Client[IO],config: EmbeddingEndpoint,maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry,guard: EmbeddingGuard): IO[EmbeddingClient] = for {
    _ <- IO { config.validate(); RetrievalChecks(maxConcurrent>0 && maxQueued>=0,"config","invalid model admission limits") }
    running <- Semaphore[IO](maxConcurrent.toLong)
    admitted <- Semaphore[IO](maxConcurrent.toLong+maxQueued.toLong)
  } yield new EmbeddingClient {
    private def call(purpose: EmbeddingPurpose,text: List[String],admit: IO[Unit]): IO[List[List[Double]]] = guard.before *> IO.defer {
      val prefix=if(purpose==EmbeddingPurpose.Query) config.queryPrefix else config.documentPrefix
      val inputs=text.map(prefix+_)
      RetrievalChecks(inputs.nonEmpty && inputs.size<=config.maxBatch,"invalid","embedding batch bound")
      RetrievalChecks(inputs.forall(s => UTF_8.newEncoder().canEncode(s) && s.getBytes(UTF_8).length<=config.maxInputBytes),"invalid","embedding input bound including prefix")
      val payload=EmbeddingCodec.payload(config.model,inputs,config.dimensions,config.sendDimensions)
      RetrievalChecks(payload.noSpaces.getBytes(UTF_8).length<=config.maxRequestBytes,"invalid","embedding request byte bound")
      val admission=Resource.make(admitted.tryAcquire.flatMap(ok => if(ok) IO.unit else IO.raiseError(RetrievalError("model-busy","model admission queue full"))))(_ => admitted.release)
      admission.use { _ => telemetry.queued(purpose) *> running.permit.use { _ =>
        Resource.makeCase(telemetry.started(purpose)) { (_,exit) => telemetry.finished(purpose,exit match {
          case Resource.ExitCase.Succeeded => ModelOutcome.Complete
          case Resource.ExitCase.Errored(_) => ModelOutcome.Failed
          case Resource.ExitCase.Canceled => ModelOutcome.Cancelled
        }) }.use { _ => JsonHttp.credential(config.credentialFile).flatMap { key =>
          guard.before *> admit *> JsonHttp.postChecked(client,config.operationUrl,key,config.deadline,config.maxResponseBytes,payload)(guard.answer)(EmbeddingCodec.decode(_,inputs.size,config.dimensions))
        } }
      } }.timeoutTo(config.deadline,IO.raiseError(RetrievalError("model-timeout","model deadline exceeded")))
    }
    def documents(text: List[String]): IO[List[List[Double]]] = documents(text,IO.unit)
    override def documents(text: List[String],admit: IO[Unit]): IO[List[List[Double]]] = call(EmbeddingPurpose.Document,text,admit)
    def query(text: String): IO[List[Double]] = call(EmbeddingPurpose.Query,List(text),IO.unit).map(_.head)
  }
}
