package blabber.http

import baboon.runtime.shared.BaboonJsonCodec
import blabber.api
import blabber.application.ChatService
import blabber.auth.Auth
import blabber.domain.{Fault, FaultCode, Limits, Principal}
import cats.effect.IO
import cats.syntax.all.*
import io.circe.Json
import org.http4s.*
import org.http4s.dsl.io.*
import org.typelevel.ci.CIString
import scala.concurrent.duration.*

/** Transport: credentials, bounded decoding, status codes and the access log. Every rule lives in [[ChatService]].
  * `log` receives one line per request and one per unexpected failure; neither carries a credential, a message body
  * or exception text. A pull ends when its client closes the connection ([[Connections]]). */
final class Http(auth: Auth, service: ChatService, connections: Connections, maxRequestBytes: Int, log: String => IO[Unit]) {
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

  private def authenticated(request: Request[IO]): Principal = auth.authenticate(all(request, "Authorization"))
  private def body[A](request: Request[IO], codec: BaboonJsonCodec[A]): IO[A] = IO {
    if (request.uri.query.nonEmpty) throw Fault.invalid("query parameters are not supported")
    if (!request.contentType.exists(_.mediaType == MediaType.application.json)) throw Fault.invalid("application/json required")
    if (request.contentLength.exists(_ > maxRequestBytes)) throw TooLarge
  } *> request.body.take(maxRequestBytes.toLong + 1).compile.to(Array).timeoutTo(BodyReadTimeout, IO.raiseError(Fault.invalid("request body not received in time"))).map { bytes =>
    if (bytes.length > maxRequestBytes) throw TooLarge
    Wire.decode(codec, Wire.parse(bytes, maxRequestBytes))
  }
  /** Authenticates before a byte of the body is read. */
  private def call[A, B](request: Request[IO], input: BaboonJsonCodec[A], output: BaboonJsonCodec[B])(handler: (Principal, A) => IO[B]): IO[(Response[IO], Option[Principal])] =
    IO(authenticated(request)).flatMap(principal => body(request, input).flatMap(handler(principal, _)).map(result => (ok(output, result), Some(principal))))
  private def read[B](request: Request[IO], output: BaboonJsonCodec[B])(handler: Principal => IO[B]): IO[(Response[IO], Option[Principal])] =
    IO(authenticated(request)).flatMap(principal => handler(principal).map(result => (ok(output, result), Some(principal))))
  private def open[B](output: BaboonJsonCodec[B], value: B): IO[(Response[IO], Option[Principal])] = IO.pure((ok(output, value), None))

  private def dispatch(request: Request[IO]): (String, IO[(Response[IO], Option[Principal])]) = request match {
    case GET -> Root / "api" / "versions" => "versions" -> open(api.VersionInfo.codecJson, Wire.versions)
    case GET -> Root / "api" / "v1" / "health" => "health" -> open(api.Ack.codecJson, api.Ack(true))
    case GET -> Root / "api" / "v1" / "whoami" => "whoami" -> read(request, api.Identity.codecJson)(principal => IO.pure(Wire.identity(principal)))
    case GET -> Root / "api" / "v1" / "rooms" =>
      "rooms" -> read(request, api.RoomsResult.codecJson)(principal => service.rooms(principal).map(rooms => api.RoomsResult(rooms.map(Wire.room).toList)))
    case POST -> Root / "api" / "v1" / "attach" =>
      "attach" -> call(request, api.AttachRequest.codecJson, api.AttachResult.codecJson)((principal, input) => service.attach(principal, Wire.attach(input)).map(Wire.attached))
    case POST -> Root / "api" / "v1" / "detach" =>
      "detach" -> call(request, api.DetachRequest.codecJson, api.Ack.codecJson)((principal, input) => service.detach(principal, Wire.detach(input)).as(api.Ack(true)))
    case POST -> Root / "api" / "v1" / "post" =>
      "post" -> call(request, api.PostRequest.codecJson, api.PostResult.codecJson)((principal, input) => service.post(principal, Wire.post(input)).map(Wire.posted))
    case POST -> Root / "api" / "v1" / "pull" =>
      "pull" -> call(request, api.PullRequest.codecJson, api.PullResult.codecJson)((principal, input) =>
        // The loser is cancelled: a pull whose client is gone leaves no waiter behind.
        IO.race(connections.closed(request), service.pull(principal, Wire.pull(input))).flatMap(_.fold(_ => IO.raiseError(ClientClosed), pulled => IO.pure(Wire.pulled(pulled)))))
    case POST -> Root / "api" / "v1" / "history" =>
      "history" -> call(request, api.HistoryRequest.codecJson, api.HistoryResult.codecJson)((principal, input) =>
        service.history(principal, Wire.history(input)).map(messages => api.HistoryResult(messages.map(Wire.message).toList)))
    case POST -> Root / "api" / "v1" / "roster" =>
      "roster" -> call(request, api.RosterRequest.codecJson, api.RosterResult.codecJson)((principal, input) => service.roster(principal, input.room).map(Wire.roster))
    case _ => "unknown" -> IO.raiseError(Fault.notFound("unknown operation"))
  }

  val app: HttpApp[IO] = HttpApp[IO] { request =>
    IO.monotonic.flatMap { start =>
      val (route, operation) = dispatch(request)
      IO.defer(operation).handleErrorWith {
        case ClientClosed => IO.pure((Response[IO](ClientClosedRequest), None))
        case error => failure(route, error).map((_, None))
      }.flatMap { case (response, principal) =>
        IO.monotonic.flatMap { end =>
          val event = Json.obj(
            "requestId" -> Json.fromString(java.util.UUID.randomUUID().toString),
            "route" -> Json.fromString(route),
            "status" -> Json.fromInt(response.status.code),
            "durationMs" -> Json.fromLong((end - start).toMillis)
          ).deepMerge(principal.fold(Json.obj())(p => Json.obj("userId" -> Json.fromString(p.userId), "tokenId" -> Json.fromString(p.tokenId))))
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

  private val Unavailable = Fault(FaultCode.Unavailable, "service unavailable", None)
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
  }
}
