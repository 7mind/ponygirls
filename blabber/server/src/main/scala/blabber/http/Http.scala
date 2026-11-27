package blabber.http

import baboon.runtime.shared.BaboonJsonCodec
import blabber.api
import blabber.application.ChatService
import blabber.domain.{Caller, Fault, FaultCode, Limits}
import cats.effect.IO
import cats.syntax.all.*
import io.circe.Json
import org.http4s.*
import org.http4s.dsl.io.*
import org.typelevel.ci.CIString
import scala.concurrent.duration.*

/** Transport: the version header, credentials, bounded decoding, status codes and the access log. Every rule lives in
  * [[ChatService]], including which credential kind an operation needs. `log` receives one line per request and one per
  * unexpected failure; neither carries a credential, a message body or exception text. A pull ends when its client
  * closes the connection ([[Connections]]). */
final class Http(callers: Callers, service: ChatService, connections: Connections, maxRequestBytes: Int, log: String => IO[Unit]) {
  import Http.*

  private def all(request: Request[IO], name: String): Vector[String] = request.headers.headers.filter(_.name == CIString(name)).map(_.value).toVector
  private def json(status: Status, value: Json): Response[IO] = Response[IO](status).withEntity(value.noSpaces)
    .putHeaders(Header.Raw(CIString("Content-Type"), "application/json"), Header.Raw(CIString("Cache-Control"), "no-store"))
  private def ok[A](codec: BaboonJsonCodec[A], value: A): Response[IO] = json(Status.Ok, Wire.encode(codec, value))

  private def failure(route: String, error: Throwable): IO[Response[IO]] = {
    val (fault, unexpected) = error match {
      case fault: Fault => (fault, false)
      // Everything else (admission, pool and database failures included) has nothing the caller may be told.
      case _ => (Unavailable, true)
    }
    val response = json(status(fault.code), Wire.encode(api.Failure.codecJson, Wire.failure(fault)))
      .putHeaders(fault.retryAfterSeconds.toList.map(seconds => Header.Raw(CIString("Retry-After"), seconds.toString))*)
    IO.whenA(unexpected)(log(s"blabber failure route=$route error=${error.getClass.getSimpleName}")).as(response)
  }

  /** At most one `X-Blabber-Version`, and only the version this server speaks; a request without it is admitted. */
  private def version(request: Request[IO]): Unit = {
    val offered = all(request, VersionHeader)
    if (offered.size > 1 || offered.exists(_ != Wire.Version)) throw VersionMismatch
  }
  /** The version, then the caller, before a byte of the body is read. */
  private def admitted(request: Request[IO]): IO[Caller] = IO(version(request)) *> callers.identify(request)
  private def body[A](request: Request[IO], codec: BaboonJsonCodec[A]): IO[A] = IO {
    if (request.uri.query.nonEmpty) throw Fault.invalid("query parameters are not supported")
    if (!request.contentType.exists(_.mediaType == MediaType.application.json)) throw Fault.invalid("application/json required")
    if (request.contentLength.exists(_ > maxRequestBytes)) throw TooLarge
  } *> request.body.take(maxRequestBytes.toLong + 1).compile.to(Array).timeoutTo(BodyReadTimeout, IO.raiseError(Fault.invalid("request body not received in time"))).map { bytes =>
    if (bytes.length > maxRequestBytes) throw TooLarge
    Wire.decode(codec, Wire.parse(bytes, maxRequestBytes))
  }
  private def call[A, B](request: Request[IO], input: BaboonJsonCodec[A], output: BaboonJsonCodec[B])(handler: (Caller, A) => IO[B]): IO[(Response[IO], Option[Caller])] =
    admitted(request).flatMap(caller => body(request, input).flatMap(handler(caller, _)).map(result => (ok(output, result), Some(caller))))
  private def read[B](request: Request[IO], output: BaboonJsonCodec[B])(handler: Caller => IO[B]): IO[(Response[IO], Option[Caller])] =
    admitted(request).flatMap(caller => handler(caller).map(result => (ok(output, result), Some(caller))))
  private def open[B](output: BaboonJsonCodec[B], value: B): IO[(Response[IO], Option[Caller])] = IO.pure((ok(output, value), None))
  private val acknowledged = api.Ack(true)

  private def dispatch(request: Request[IO]): (String, IO[(Response[IO], Option[Caller])]) = request match {
    case GET -> Root / "api" / "versions" => "versions" -> open(api.VersionInfo.codecJson, Wire.versions)
    case GET -> Root / "api" / "v1" / "health" => "health" -> open(api.Ack.codecJson, acknowledged)
    case GET -> Root / "api" / "v1" / "whoami" => "whoami" -> read(request, api.Identity.codecJson)(caller => IO.pure(Wire.identity(caller, service.limits)))
    case GET -> Root / "api" / "v1" / "rooms" =>
      "rooms" -> read(request, api.RoomsResult.codecJson)(caller => service.rooms(caller).map(rooms => api.RoomsResult(rooms.map(Wire.entry).toList)))
    case POST -> Root / "api" / "v1" / "attach" =>
      "attach" -> call(request, api.AttachRequest.codecJson, api.AttachResult.codecJson)((caller, input) => service.attach(caller, Wire.attach(input)).map(Wire.attached))
    case POST -> Root / "api" / "v1" / "detach" =>
      "detach" -> call(request, api.DetachRequest.codecJson, api.Ack.codecJson)((caller, input) => service.detach(caller, Wire.detach(input)).as(acknowledged))
    case POST -> Root / "api" / "v1" / "post" =>
      "post" -> call(request, api.PostRequest.codecJson, api.PostResult.codecJson)((caller, input) => service.post(caller, Wire.post(input)).map(Wire.posted))
    case POST -> Root / "api" / "v1" / "pull" =>
      "pull" -> call(request, api.PullRequest.codecJson, api.PullResult.codecJson)((caller, input) =>
        // The loser is cancelled: a pull whose client is gone leaves no waiter behind.
        IO.race(connections.closed(request), service.pull(caller, Wire.pull(input))).flatMap(_.fold(_ => IO.raiseError(ClientClosed), pulled => IO.pure(Wire.pulled(pulled)))))
    case POST -> Root / "api" / "v1" / "history" =>
      "history" -> call(request, api.HistoryRequest.codecJson, api.HistoryResult.codecJson)((caller, input) => service.history(caller, Wire.history(input)).map(Wire.historyResult))
    case POST -> Root / "api" / "v1" / "roster" =>
      "roster" -> call(request, api.RosterRequest.codecJson, api.RosterResult.codecJson)((caller, input) => service.roster(caller, input.room).map(Wire.roster))
    case POST -> Root / "api" / "v1" / "join" =>
      "join" -> call(request, api.JoinRequest.codecJson, api.JoinResult.codecJson)((caller, input) => service.join(caller, Wire.join(input)).map(Wire.joined))
    case POST -> Root / "api" / "v1" / "leave" =>
      "leave" -> call(request, api.LeaveRequest.codecJson, api.Ack.codecJson)((caller, input) => service.leave(caller, input.room).as(acknowledged))
    case POST -> Root / "api" / "v1" / "say" =>
      "say" -> call(request, api.SayRequest.codecJson, api.PostResult.codecJson)((caller, input) => service.say(caller, Wire.say(input)).map(Wire.posted))
    case POST -> Root / "api" / "v1" / "read-mark" =>
      "read-mark" -> call(request, api.MarkReadRequest.codecJson, api.MarkReadResult.codecJson)((caller, input) =>
        service.markRead(caller, Wire.markRead(input)).map(api.MarkReadResult(input.room, _)))
    case POST -> Root / "api" / "v1" / "archive" =>
      "archive" -> call(request, api.ArchiveRequest.codecJson, api.ArchiveResult.codecJson)((caller, input) =>
        service.archive(caller, Wire.archive(input)).map(room => api.ArchiveResult(Wire.room(room))))
    // Search, capabilities, the live socket and the account routes come with later stages: until then they are unknown.
    case _ => "unknown" -> IO.raiseError(Fault.notFound("unknown operation"))
  }

  val app: HttpApp[IO] = HttpApp[IO] { request =>
    IO.monotonic.flatMap { start =>
      val (route, operation) = dispatch(request)
      IO.defer(operation).handleErrorWith {
        case ClientClosed => IO.pure((Response[IO](ClientClosedRequest), None))
        case error => failure(route, error).map((_, None))
      }.flatMap { case (response, caller) =>
        IO.monotonic.flatMap { end =>
          val event = Json.obj(
            "requestId" -> Json.fromString(java.util.UUID.randomUUID().toString),
            "route" -> Json.fromString(route),
            "status" -> Json.fromInt(response.status.code),
            "durationMs" -> Json.fromLong((end - start).toMillis)
          ).deepMerge(caller.fold(Json.obj())(c => Json.obj("userId" -> Json.fromString(c.accountId), "tokenId" -> Json.fromString(c.credentialId))))
          log(event.noSpaces).as(response)
        }
      }
    }
  }
}

object Http {
  /** How long a declared body may take to arrive. */
  val BodyReadTimeout: FiniteDuration = 30.seconds
  /** The largest request: a post. JSON may spell each byte of the message body as a six-character escape; each
    * recipient is a quoted handle (two 32-character parts and a separator) and a comma; everything else (identifiers,
    * member names, and for an attach the agent's self-description and the 200-character about and topic, also
    * escaped) fits the fixed part. */
  val EscapedByte = 6
  val RecipientBytes = 68
  val EnvelopeBytes = 8192
  def maxRequestBytes(limits: Limits): Int = limits.bodyBytes * EscapedByte + limits.recipients * RecipientBytes + EnvelopeBytes

  /** The log's status of a request whose client went away before the answer; nobody receives it. */
  val ClientClosedRequest: Status = Status.fromInt(499).fold(throw _, identity)
  private object ClientClosed extends RuntimeException with scala.util.control.NoStackTrace

  /** The request header that names the contract version a client speaks. */
  val VersionHeader = "X-Blabber-Version"
  private val Unavailable = Fault(FaultCode.Unavailable, "service unavailable", None, None)
  private val VersionMismatch = Fault(FaultCode.VersionMismatch, "unsupported API version", None, None)
  private val TooLarge = Fault.tooLarge("request too large")

  def status(code: FaultCode): Status = code match {
    case FaultCode.Unauthorized => Status.Unauthorized
    case FaultCode.Forbidden => Status.Forbidden
    case FaultCode.NotFound => Status.NotFound
    case FaultCode.Invalid => Status.BadRequest
    case FaultCode.Conflict => Status.Conflict
    case FaultCode.RateLimited => Status.TooManyRequests
    case FaultCode.TooLarge => Status.PayloadTooLarge
    case FaultCode.Unavailable => Status.ServiceUnavailable
    case FaultCode.VersionMismatch => Status.BadRequest
  }
}
