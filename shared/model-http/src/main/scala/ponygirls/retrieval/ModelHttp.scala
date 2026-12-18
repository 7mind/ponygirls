package ponygirls.retrieval

import cats.effect.{IO,Outcome,Resource}
import cats.effect.std.Semaphore
import cats.syntax.all.*
import distage.ModuleDef
import io.circe.Json
import org.http4s.{Header,Headers,Method,Request,Status,Uri}
import org.http4s.client.Client
import org.http4s.ember.client.EmberClientBuilder
import org.typelevel.ci.CIString
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import ponygirls.runtime.{BoundedSecretFile, CheckedIO, CheckedModule}
import scala.concurrent.duration.*

final case class EmbeddingRequestLimits(deadline: FiniteDuration,maxBatch: Int,maxInputBytes: Int,maxRequestBytes: Int) {
  def validate(): Unit = RetrievalChecks(deadline>Duration.Zero && deadline<=1.day && maxBatch>=1 && maxBatch<=1024 && maxInputBytes>0 && maxRequestBytes>0,"config","invalid embedding bounds")
}

/** Full operation URL and explicit credential reference. Empty file contents mean no auth;
  * an absent/unreadable file is an error, never an ambient credential fallback.
  */
final case class EmbeddingEndpoint(operationUrl: String,model: String,revision: String,dimensions: Int,sendDimensions: Boolean,documentPrefix: String,queryPrefix: String,normalization: String,credentialFile: String,deadline: FiniteDuration,maxResponseBytes: Int,maxBatch: Int,maxInputBytes: Int,maxRequestBytes: Int) {
  override def toString: String = "EmbeddingEndpoint(<redacted>)"
  def space: EmbeddingSpace = EmbeddingSpace(model,revision,dimensions,sendDimensions,queryPrefix,documentPrefix,normalization)
  def limits: EmbeddingRequestLimits = EmbeddingRequestLimits(deadline,maxBatch,maxInputBytes,maxRequestBytes)
  def validate(): Unit = {
    JsonHttp.operationUri(operationUrl); space.validate(); limits.validate()
    RetrievalChecks(credentialFile.nonEmpty && maxResponseBytes>0,"config","invalid embedding bounds")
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
  /** The most digits of a number of tokens that is read: every such number is a `Long`. */
  val MaxTokenDigits = 18
  /** The input tokens an embedding answer reports: `usage.prompt_tokens` where it is a whole number written in at
    * most [[MaxTokenDigits]] digits, without sign, fraction or exponent. None for an answer without it and for any
    * other value: what a provider says of its usage never fails a call. A number of more digits is read as absent
    * too, whether or not a `Long` holds it: no answer reports one. */
  def inputTokens(json: Json): Option[Long] =
    json.hcursor.downField("usage").downField("prompt_tokens").focus.flatMap(_.asNumber).map(_.toString)
      .filter(digits => digits.nonEmpty && digits.length<=MaxTokenDigits && digits.forall(digit => digit>='0' && digit<='9')).map(_.toLong)
}

enum EmbeddingPurpose { case Document, Query }
/** How a call of an embedding client ended, as its caller is told. */
enum EmbeddingCallEnd {
  /** The caller got its vectors. `texts`: the inputs of the request; `bytes`: their bytes as UTF-8 with the
    * prefix; `tokens`: the input tokens the answer reported (`usage.prompt_tokens`, a whole number written in
    * digits), None where it reported none. */
  case Completed(texts: Int,bytes: Long,tokens: Option[Long])
  /** The caller cancelled the call. */
  case Cancelled
  /** The call failed. `code`: the code of its [[RetrievalError]]; None for any other failure. */
  case Failed(code: Option[String])
}
/** The marks of one call of an embedding client, in their order: `queued` when the call is admitted and waits for a
  * running slot, `started` when it holds one, `left` when it gives the slot back, `ended` once when the call is
  * over, whichever way: a call refused before admission (while its binding holds, for a bound of the request, by a
  * full queue) is told `ended` alone, one that left the queue without a slot `queued` and `ended`. Nothing follows
  * `ended`. Numbers and fixed codes only: no URLs, owners, prompts, credentials, response bodies or vectors. */
trait EmbeddingCall {
  def queued: IO[Unit]
  def started: IO[Unit]
  /** Told once to every call that was told `started`, before its slot is free for another call: however late a
    * call is told its end, the calls between `started` and `left` are never more than the client's running slots. A
    * call that got a slot and was cancelled before it was told `started` is told `left` alone, or neither of the
    * two; a call that never held a slot is not told it. */
  def left: IO[Unit]
  def ended(end: EmbeddingCallEnd): IO[Unit]
}
/** A mark neither waits nor cancels: it is a plain update of its implementation's own state. A mark that fails
  * loses that mark, and the call goes on as if it had not been made; one that waits holds its call, and one that
  * cancels cancels it. */
trait EmbeddingTelemetry {
  /** The marks of a call that begins now. */
  def call(purpose: EmbeddingPurpose): IO[EmbeddingCall]
}
object EmbeddingTelemetry {
  /** Marks that do nothing: those of [[noop]], and those a client goes on with when a telemetry gave it none. */
  private[retrieval] val unmarked: EmbeddingCall = new EmbeddingCall {
    def queued: IO[Unit] = IO.unit
    def started: IO[Unit] = IO.unit
    def left: IO[Unit] = IO.unit
    def ended(end: EmbeddingCallEnd): IO[Unit] = IO.unit
  }
  val noop: EmbeddingTelemetry = new EmbeddingTelemetry {
    def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = IO.pure(unmarked)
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
  import EmbeddingIO.checked
  import EmbeddingRequests.{Accounting, Capacity, Marks, Provider, Result, Transport}

  /** Queue + running slots bounded, cancellation releases both. Deadline includes admission. */
  def resource(config: EmbeddingEndpoint,maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry): Resource[IO,EmbeddingClient] =
    JsonHttp.client(config.deadline).evalMap(client => make(client,config,maxConcurrent,maxQueued,telemetry))
  def make(client: Client[IO],config: EmbeddingEndpoint,maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry): IO[EmbeddingClient] =
    guarded(client,config,maxConcurrent,maxQueued,telemetry,EmbeddingGuard.none)
  /** [[make]]'s client whose calls pass `guard` in the two places [[EmbeddingGuard]] names. `before` is asked when a
    * call begins, and again when the call holds its running slot and its credential, immediately before the caller's
    * `admit`: a failure fails the call there; `admit` does not run and nothing is sent. `answer` is the check of the
    * answer's headers ([[JsonHttp.postChecked]]): a failure fails the call, and no vector of the answer is given. */
  private[retrieval] def guarded(client: Client[IO],config: EmbeddingEndpoint,maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry,guard: EmbeddingGuard): IO[EmbeddingClient] =
    IO(config.validate()) *> build(config.space,config.limits,maxConcurrent,maxQueued,telemetry,guard)(new ModuleDef {
      include(EmbeddingRequests.guarded[CheckedIO])
      this.make[Client[IO]].fromValue(client)
      this.make[EmbeddingEndpoint].fromValue(config)
      this.make[Transport[CheckedIO]].from[Http]
    })

  private final class Http(client: Client[IO], config: EmbeddingEndpoint, guard: EmbeddingGuard) extends Transport[CheckedIO] {
    type Key = String
    def credential: CheckedIO[RetrievalError, Key] = checked(JsonHttp.credential(config.credentialFile))
    def post(key: Key, batch: Batch): CheckedIO[RetrievalError, Result] =
      checked(JsonHttp.postChecked(client,config.operationUrl,key,config.deadline,config.maxResponseBytes,batch.payload)(guard.answer) { json =>
        batch.completed(EmbeddingCodec.decode(json,batch.inputs.size,config.dimensions),EmbeddingCodec.inputTokens(json))
      })
  }

  private[retrieval] final class Batch(val inputs: List[String],val payload: Json,bytes: Long) {
    def completed(vectors: List[List[Double]],tokens: Option[Long]): (List[List[Double]],EmbeddingCallEnd) =
      vectors -> EmbeddingCallEnd.Completed(inputs.size,bytes,tokens)
  }

  private[retrieval] def bounded(space: EmbeddingSpace,limits: EmbeddingRequestLimits,maxConcurrent: Int,maxQueued: Int,telemetry: EmbeddingTelemetry,guard: EmbeddingGuard)(
    send: (Batch,IO[Unit]) => IO[(List[List[Double]],EmbeddingCallEnd)]): IO[EmbeddingClient] =
    build(space,limits,maxConcurrent,maxQueued,telemetry,guard)(new ModuleDef {
      this.make[Provider[CheckedIO]].fromValue((batch, admit) => checked(send(batch, admit.rethrow)))
    })

  private final case class Gates(running: Semaphore[IO], admitted: Semaphore[IO])
  private def build(space: EmbeddingSpace, limits: EmbeddingRequestLimits, maxConcurrent: Int, maxQueued: Int,
    telemetry: EmbeddingTelemetry, guard: EmbeddingGuard)(provider: ModuleDef): IO[EmbeddingClient] = for {
    _ <- IO(RetrievalChecks(maxConcurrent>0 && maxQueued>=0,"config","invalid model admission limits"))
    running <- Semaphore[IO](maxConcurrent.toLong)
    admitted <- Semaphore[IO](maxConcurrent.toLong+maxQueued.toLong)
  } yield CheckedModule.wire[EmbeddingClient](provider ++ new ModuleDef {
    include(EmbeddingRequests.logic[CheckedIO])
    this.make[EmbeddingSpace].fromValue(space)
    this.make[EmbeddingRequestLimits].fromValue(limits)
    this.make[EmbeddingTelemetry].fromValue(telemetry)
    this.make[EmbeddingGuard].fromValue(guard)
    this.make[CheckedIO[RetrievalError, Unit]].from((bound: EmbeddingGuard) => checked(IO.defer(bound.before)))
    this.make[Gates].fromValue(Gates(running, admitted))
    this.make[Capacity[CheckedIO]].from[Permits]
    this.make[Accounting[CheckedIO]].from[Observations]
    this.make[EmbeddingClient].from[Api]
  })

  private final class Permits(gates: Gates) extends Capacity[CheckedIO] {
    def within[A](deadline: FiniteDuration, expired: => RetrievalError)(work: CheckedIO[RetrievalError, A]): CheckedIO[RetrievalError, A] =
      checked(work.rethrow.timeoutTo(deadline, IO.raiseError(expired)))
    def admitted[A](full: => RetrievalError)(work: => CheckedIO[RetrievalError, A]): CheckedIO[RetrievalError, A] = {
      val reserve = gates.admitted.tryAcquire.flatMap(ok => if (ok) IO.unit else IO.raiseError(full))
      checked(Resource.make(reserve)(_ => gates.admitted.release).use(_ => work.rethrow))
    }
    def running[A](work: => CheckedIO[RetrievalError, A]): CheckedIO[RetrievalError, A] = gates.running.permit.use(_ => work)
  }

  private final class Observations(telemetry: EmbeddingTelemetry) extends Accounting[CheckedIO] {
    /** A mark of the telemetry, which cannot fail the call it is made in. */
    private def told(mark: => IO[Unit]): IO[Unit] = IO.defer(mark).handleError(_ => ())
    /** The marks of a call; those that do nothing where the telemetry gave none. */
    private def marks(purpose: EmbeddingPurpose): IO[EmbeddingCall] = IO.defer(telemetry.call(purpose)).handleError(_ => EmbeddingTelemetry.unmarked)
    /** How a call ended, as its caller is told: the deadline of the whole call is a failure of its code. */
    private def end(outcome: Outcome[IO,Throwable,Result]): IO[EmbeddingCallEnd] = outcome match {
      case Outcome.Succeeded(result) => result.map(_._2)
      case Outcome.Errored(error: RetrievalError) => IO.pure(EmbeddingCallEnd.Failed(Some(error.code)))
      case Outcome.Errored(_) => IO.pure(EmbeddingCallEnd.Failed(None))
      case Outcome.Canceled() => IO.pure(EmbeddingCallEnd.Cancelled)
    }
    def observed(purpose: EmbeddingPurpose)(work: Marks[CheckedIO] => CheckedIO[RetrievalError, Result]): CheckedIO[RetrievalError, List[List[Double]]] =
      checked(marks(purpose).bracketCase { seen =>
        work(new Marks[CheckedIO] {
          def queued: CheckedIO[Nothing, Unit] = told(seen.queued).as(Right(()))
          def started: CheckedIO[Nothing, Unit] = told(seen.started).as(Right(()))
          def left: CheckedIO[Nothing, Unit] = told(seen.left).as(Right(()))
        }).rethrow
      } { (seen, outcome) => end(outcome).flatMap(ended => told(seen.ended(ended))) }.map(_._1))
  }

  private final class Api(requests: EmbeddingRequests[CheckedIO]) extends EmbeddingClient {
    def documents(text: List[String]): IO[List[List[Double]]] = documents(text,IO.unit)
    override def documents(text: List[String],admit: IO[Unit]): IO[List[List[Double]]] =
      requests.call(EmbeddingPurpose.Document, text, checked(admit)).rethrow
    def query(text: String): IO[List[Double]] = requests.call(EmbeddingPurpose.Query, List(text), IO.pure(Right(()))).rethrow.map(_.head)
  }
}

private[retrieval] object EmbeddingIO {
  /** A caller's unclassified failure stays in the runtime. In particular a grant can fail with a storage error. */
  def checked[A](work: IO[A]): CheckedIO[RetrievalError, A] =
    work.map[Either[RetrievalError, A]](Right(_)).recover { case refused: RetrievalError => Left(refused) }
}
