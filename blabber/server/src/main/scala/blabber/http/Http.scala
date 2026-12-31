package blabber.http

import baboon.runtime.shared.{BaboonBinCodec, BaboonCodecContext}
import blabber.{api, ChatApi, SearchApi}
import blabber.application.{ChatService, SearchService, StoreFailures}
import blabber.storage.TransferRefused
import blabber.domain.{Caller, Fault, FaultCode, Limits}
import cats.effect.{Deferred, IO}
import cats.syntax.all.*
import fs2.Stream
import io.circe.Json
import org.http4s.*
import org.http4s.dsl.io.*
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.http4s.AccountPlane
import ponygirls.retrieval.{ModelsHttp, ModelsPlane, ModelsPlaneSettings}
import ponygirls.runtime.UebaHttp
import ponygirls.wire.Ueba
import scala.concurrent.duration.*

/** Transport: the version header, credentials, bounded decoding, status codes and the access log. Every rule of the
  * chat lives in [[ChatService]]. Each route admits its caller through `callers` before its body with the kind of
  * credential it serves ([[Admission]]), checks it again after the body and after every wait, and renews a browser
  * session's cookie on its answer. `log` receives one line per request and one per unexpected failure; neither carries a
  * credential, a message body or exception text. A pull ends when its client closes the connection ([[Connections]]).
  * The live socket's frames and checks are the [[LiveHub]]'s; `sessions` is what the upgrade asks the account system.
  * `accounts`: every request under `/api/account/` (the shared account plane), which labels a response with its caller
  * through [[Http.labelled]]. `page`: every other `GET` outside `/api/`, the dashboard's files. `models`: the Models
  * view of a server whose storage keeps the models' readings, answered under `/api/models/`; none where the storage
  * keeps none, and then that path is as unknown as any other. */
final class Http(callers: Callers, sessions: LiveSessions, accounts: PartialFunction[Request[IO], IO[Response[IO]]], service: ChatApi,
  search: SearchApi, hub: LiveHub, connections: Connections, page: WebRoot, models: Option[blabber.ServingModels], maxRequestBytes: Int,
  log: String => IO[Unit]) {
  import Http.*

  private def all(request: Request[IO], name: String): Vector[String] = request.headers.headers.filter(_.name == CIString(name)).map(_.value).toVector
  private def ok[A](codec: BaboonBinCodec[A], value: A): Response[IO] = UebaHttp.response(Status.Ok, codec, value)

  /** A client must be able to read its receipt before the operation starts, including on discovery and reads.
    * Every chat POST has a DTO. The socket upgrade, page navigation and shared planes are not chat requests. */
  private def structured(request: Request[IO])(operation: => IO[(Response[IO], Option[Http.Label])]): IO[(Response[IO], Option[Http.Label])] =
    if (!UebaHttp.accepts(request)) IO.pure((UebaHttp.notAcceptable, None))
    else if (request.method == Method.POST && !UebaHttp.hasBodyType(request)) IO.pure((UebaHttp.unsupportedMediaType, None))
    else operation

  /** What a request is answered when it failed. A refusal of the service is itself. A unit of work that the store
    * refused because another writer committed first ([[StoreFailures.refusedForWriter]]) is no fault and is logged as
    * none: nothing of it exists, and the same request made again can succeed, so the answer is `unavailable` with the
    * shortest wait and a message of its own (as R44's). Everything else has nothing the caller may be told: an outage's
    * `unavailable`, and one log line that names the store's code where the failure has one (`outcome-unknown`: the
    * request may have taken effect, and a post is sent again under its request id; `unit-too-long`, `unit-too-large`:
    * no request of this service changes more than its own bounds allow, so either says that the store was too slow
    * or that a bound is wrong), otherwise the class of the error. */
  private def failure(route: String, error: Throwable, modelsResponse: Boolean = false): IO[Response[IO]] = {
    val (fault, unexpected) = error match {
      case fault: Fault => (fault, false)
      case TransferRefused.RetiredWrite => (RetiredStore, true)
      case refused if StoreFailures.refusedForWriter(refused) => (RefusedForWriter, false)
      // Everything else (admission, pool and database failures included) has nothing the caller may be told.
      case _ => (Unavailable, true)
    }
    IO.whenA(unexpected)(log(s"blabber failure route=$route error=${StoreFailures.name(error)}")).as(refused(fault, modelsResponse))
  }
  /** The answer of a refusal: its `Failure` under the status of its code. */
  private def refused(fault: Fault, modelsResponse: Boolean): Response[IO] = {
    // Every 429 and every 503 carries Retry-After (R29, R51): its own wait, or for an outage the account protocol's.
    val retryAfter = fault.retryAfterSeconds.orElse(Option.when(fault.code == FaultCode.Unavailable)(UnavailableRetryAfterSeconds))
    val value = Wire.failure(fault)
    val answer = if (modelsResponse) UebaHttp.projected(status(fault.code), api.Failure.codecJson.encode(BaboonCodecContext.Default, value))
      else UebaHttp.response(status(fault.code), api.Failure.codecUeba, value)
    answer.putHeaders(retryAfter.toList.map(seconds => Header.Raw(CIString("Retry-After"), seconds.toString))*)
  }

  /** At most one `X-Blabber-Version`, and only the version this server speaks; a request without it is admitted. */
  private def version(request: Request[IO]): Unit = {
    val offered = all(request, VersionHeader)
    if (offered.size > 1 || offered.exists(_ != Wire.Version)) throw VersionMismatch
  }
  /** An HTTP/1.1 upgrade to websocket with one valid key of version 13; refused as `invalid` otherwise, before the
    * listener's builder could answer in a shape of its own. */
  private def handshake(request: Request[IO]): Unit = {
    val connection = all(request, "Connection").flatMap(_.split(",")).exists(_.trim.equalsIgnoreCase("upgrade"))
    val upgrade = all(request, "Upgrade").exists(_.trim.equalsIgnoreCase("websocket"))
    if (!connection || !upgrade || request.httpVersion != HttpVersion.`HTTP/1.1`) throw UpgradeRequired
    val keys = all(request, "Sec-WebSocket-Key")
    val key = keys.size == 1 && (try {
      val decoded = java.util.Base64.getDecoder.decode(keys.head)
      decoded.length == KeyBytes && java.util.Base64.getEncoder.encodeToString(decoded) == keys.head
    } catch { case _: IllegalArgumentException => false })
    if (all(request, "Sec-WebSocket-Version") != Vector(WebSocketVersion) || !key) throw InvalidHandshake
  }
  /** The version, then the caller, before a byte of the body is read. */
  private def admitted(request: Request[IO], admission: Admission): IO[Admitted] = IO(version(request)) *> callers.admit(request, admission)
  /** `bound`: the largest body of the route. */
  private def body[A](request: Request[IO], codec: BaboonBinCodec[A], bound: Int): IO[A] = IO {
    if (request.uri.query.nonEmpty) throw QueryParameters
    if (request.contentLength.exists(_ > bound)) throw TooLarge
  } *> request.body.take(bound.toLong + 1).compile.to(Array).timeoutTo(BodyReadTimeout, IO.raiseError(Fault.invalid("request body not received in time"))).map { bytes =>
    if (bytes.length > bound) throw TooLarge
    Ueba.decode(codec, bytes).getOrElse(throw Fault.invalid("request does not match the contract"))
  }
  /** The answer of a request that succeeded: rendered for the caller checked last, whose browser session's cookie it renews. */
  private def answered[B](output: BaboonBinCodec[B], result: B, current: Admitted): (Response[IO], Option[Http.Label]) =
    (callers.delivered(ok(output, result), current), Some(Http.Label(current.caller.accountId, current.caller.credentialId)))
  private def call[A, B](request: Request[IO], admission: Admission, input: BaboonBinCodec[A], output: BaboonBinCodec[B])(handler: (Admitted, A) => IO[B]): IO[(Response[IO], Option[Http.Label])] =
    callWithin(request, admission, input, output, maxRequestBytes)(handler)
  /** Admitted before the body, checked again after it: the handler runs for the caller as it is then. */
  private def callWithin[A, B](request: Request[IO], admission: Admission, input: BaboonBinCodec[A], output: BaboonBinCodec[B], bound: Int)(handler: (Admitted, A) => IO[B]): IO[(Response[IO], Option[Http.Label])] = structured(request) {
    admitted(request, admission).flatMap(first => body(request, input, bound).flatMap(value => callers.recheck(request, admission, first).flatMap(current =>
      handler(current, value).map(answered(output, _, current)))))
  }
  private def read[B](request: Request[IO], admission: Admission, output: BaboonBinCodec[B])(handler: Caller => IO[B]): IO[(Response[IO], Option[Http.Label])] = structured(request) {
    admitted(request, admission).flatMap(current => handler(current.caller).map(answered(output, _, current)))
  }
  private def open[B](request: Request[IO], output: BaboonBinCodec[B], value: B): IO[(Response[IO], Option[Http.Label])] =
    structured(request)(IO.pure((ok(output, value), None)))
  private val acknowledged = api.Ack(true)

  /** The shared plane of the dashboard's Models view, with Blabber's answers. Who reads is decided by [[modelsRoute]]:
    * the plane's own `authorized` admits whatever it is given, because it is given only what that route admitted. A
    * refusal of the plane is answered as Blabber answers the same refusal elsewhere: a path or a method the plane
    * does not have is an unknown operation, a query string is `invalid` in the words of every other route, and a
    * store that failed and an answer that failed otherwise are both `unavailable` with its `Retry-After`, as every
    * failure that is no refusal ([[failure]]); of the second the plane tells the log one fixed line. */
  private val modelsPlane: Option[ModelsPlane] = models.map(_.plane(ModelsPlaneSettings(authorized = _ => IO.unit, respond = UebaHttp.projected,
    refused = code => refused(code match {
      case "not-found" => UnknownOperation
      case "invalid" => QueryParameters
      case "unavailable" | "internal" => Unavailable
    }, modelsResponse = true), report = line => log(s"blabber: $line"))))
  /** Every request under `/api/models/` of a server that has the Models view; of one that has none, nothing. It is
    * admitted as every route admits its caller (the version, the transport, one credential), for a browser session
    * only and without the actor ([[Admission.Models]]): no credential is `unauthorized` and a bearer token
    * `forbidden` before the plane is asked, having read nothing of the readings. Then the plane's answer, a wait,
    * and the caller checked again when it is there, whatever it is: one who no longer authenticates is
    * `unauthorized`, whatever was read and also where the read failed. What the view asked for is delivered as every
    * answer is, with the session's cookie renewed and the caller in the request log; a refusal of the plane (it
    * answers one, it does not fail) as every refusal is, with neither. */
  private val modelsRoute: PartialFunction[Request[IO], IO[(Response[IO], Option[Http.Label])]] =
    modelsPlane.fold(PartialFunction.empty[Request[IO], IO[(Response[IO], Option[Http.Label])]]) { plane =>
      { case request if plane.routes.isDefinedAt(request) =>
        admitted(request, Admission.Models).flatMap(first => plane.routes(request).flatMap(answer => callers.recheck(request, Admission.Models, first).map { current =>
          if (answer.status.isSuccess) (callers.delivered(answer, current), Some(Http.Label(current.caller.accountId, current.caller.credentialId))) else (answer, None)
        })) }
    }

  /** The live socket (design 7.2), for a browser session only: a bearer caller is refused before the upgrade. A request
    * without a valid credential is upgraded and closed with [[LiveHub.SignedOut]], so that a browser can tell "signed
    * out" from "server down". Both need exactly one `Origin`, the service's own, and a valid handshake. */
  private def live(request: Request[IO], ws: WebSocketBuilder2[IO]): IO[(Response[IO], Option[Http.Label])] =
    admitted(request, Admission.Live).map(Option(_)).recover { case fault: Fault if fault.code == FaultCode.Unauthorized => None }.flatMap { admitted =>
      val caller = admitted.map(_.caller)
      IO {
        val origins = all(request, "Origin")
        if (origins.size != 1 || !sessions.allowsOrigin(origins.head)) throw LiveOrigin
        handshake(request)
      } *> {
        // The socket sees every frame as it arrived: a fragment is refused when it arrives, never joined. An authenticated
        // upgrade's answer renews the session's cookie; one without a credential sets none.
        val answer = Response[IO]().putHeaders(Header.Raw(CIString("Cache-Control"), "no-store"))
        val upgrade = ws.withFilterPingPongs(false).withDefragment(false).withHeaders(admitted.fold(answer)(callers.delivered(answer, _)).headers)
        admitted match {
          case None => upgrade.build(Stream.emit(LiveHub.closeFrame(LiveHub.SignedOut)), _.drain)
          case Some(browser) => Deferred[IO, Option[LiveSocket]].flatMap { opened =>
            val standing = Http.standing(callers, request, browser)
            // The socket is registered for as long as its frames are sent, which ends with its close frame or the connection.
            val send = Stream.resource(hub.register(browser.caller, standing)).flatMap {
              case None => Stream.eval(opened.complete(None)).drain ++ Stream.emit(LiveHub.closeFrame(LiveHub.TryLater))
              case Some(socket) => Stream.eval(opened.complete(Some(socket))).drain ++ socket.frames.concurrently(Stream.eval(socket.heartbeat))
            }
            upgrade.withOnClose(opened.complete(None).void).build(send, _.evalMap(frame => opened.get.flatMap(_.traverse_(_.receive(frame)))))
          }
        }
      }.map(response => (response.withAttribute(Upgrade, ()), caller.map(c => Http.Label(c.accountId, c.credentialId))))
    }

  private def dispatch(request: Request[IO], ws: WebSocketBuilder2[IO]): (String, IO[(Response[IO], Option[Http.Label])]) = request match {
    case GET -> Root / "api" / "versions" => "versions" -> open(request, api.VersionInfo.codecUeba, Wire.versions)
    case GET -> Root / "api" / "v1" / "health" => "health" -> open(request, api.Ack.codecUeba, acknowledged)
    case GET -> Root / "api" / "v1" / "whoami" => "whoami" -> read(request, Admission.Identity, api.Identity.codecUeba)(caller => IO.pure(Wire.identity(caller, service.limits)))
    case GET -> Root / "api" / "v1" / "live" => "live" -> live(request, ws)
    case GET -> Root / "api" / "v1" / "rooms" =>
      "rooms" -> read(request, Admission.EitherRead, api.RoomsResult.codecUeba)(caller => service.rooms(caller).rethrow.map(rooms => api.RoomsResult(rooms.map(Wire.entry).toList)))
    case POST -> Root / "api" / "v1" / "attach" =>
      "attach" -> call(request, Admission.Bearer, api.AttachRequest.codecUeba, api.AttachResult.codecUeba)((caller, input) => service.attach(caller.caller, Wire.attach(input)).rethrow.map(Wire.attached))
    case POST -> Root / "api" / "v1" / "detach" =>
      "detach" -> call(request, Admission.Either, api.DetachRequest.codecUeba, api.Ack.codecUeba)((caller, input) => service.detach(caller.caller, Wire.detach(input)).rethrow.as(acknowledged))
    case POST -> Root / "api" / "v1" / "post" =>
      "post" -> call(request, Admission.Bearer, api.PostRequest.codecUeba, api.PostResult.codecUeba)((caller, input) => service.post(caller.caller, Wire.post(input)).rethrow.map(Wire.posted))
    case POST -> Root / "api" / "v1" / "pull" =>
      "pull" -> structured(request) {
        admitted(request, Admission.Bearer).flatMap(first => body(request, api.PullRequest.codecUeba, maxRequestBytes).flatMap { input =>
          val standing = callers.recheck(request, Admission.Bearer, first)
          // The loser is cancelled: a pull whose client is gone leaves no waiter behind. The credential is checked after the
          // body, in the transaction of every read (after every wake: `Caller.current`) and once more before the answer is
          // written (design 4.7).
          standing.flatMap(current => IO.race(connections.closed(request), service.pull(current.caller, Wire.pull(input)).rethrow))
            .flatMap(_.fold(_ => IO.raiseError(ClientClosed), pulled => standing.map(answered(api.PullResult.codecUeba, Wire.pulled(pulled), _))))
        })
      }
    case POST -> Root / "api" / "v1" / "history" =>
      "history" -> call(request, Admission.Either, api.HistoryRequest.codecUeba, api.HistoryResult.codecUeba)((caller, input) => service.history(caller.caller, Wire.history(input)).rethrow.map(Wire.historyResult))
    case POST -> Root / "api" / "v1" / "roster" =>
      "roster" -> call(request, Admission.Either, api.RosterRequest.codecUeba, api.RosterResult.codecUeba)((caller, input) => service.roster(caller.caller, input.room).rethrow.map(Wire.roster))
    case POST -> Root / "api" / "v1" / "join" =>
      "join" -> call(request, Admission.Person, api.JoinRequest.codecUeba, api.JoinResult.codecUeba)((caller, input) => service.join(caller.caller, Wire.join(input)).rethrow.map(Wire.joined))
    case POST -> Root / "api" / "v1" / "leave" =>
      "leave" -> call(request, Admission.Person, api.LeaveRequest.codecUeba, api.Ack.codecUeba)((caller, input) => service.leave(caller.caller, input.room).rethrow.as(acknowledged))
    case POST -> Root / "api" / "v1" / "say" =>
      "say" -> call(request, Admission.Person, api.SayRequest.codecUeba, api.PostResult.codecUeba)((caller, input) => service.say(caller.caller, Wire.say(input)).rethrow.map(Wire.posted))
    case POST -> Root / "api" / "v1" / "read-mark" =>
      "read-mark" -> call(request, Admission.Person, api.MarkReadRequest.codecUeba, api.MarkReadResult.codecUeba)((caller, input) =>
        service.markRead(caller.caller, Wire.markRead(input)).rethrow.map(api.MarkReadResult(input.room, _)))
    case POST -> Root / "api" / "v1" / "archive" =>
      "archive" -> call(request, Admission.Person, api.ArchiveRequest.codecUeba, api.ArchiveResult.codecUeba)((caller, input) =>
        service.archive(caller.caller, Wire.archive(input)).rethrow.map(room => api.ArchiveResult(Wire.room(room))))
    // Both credential kinds (owner decision Q208); the scope follows the account, for a token as for a browser session.
    case POST -> Root / "api" / "v1" / "search" =>
      "search" -> callWithin(request, Admission.Either, api.SearchRequest.codecUeba, api.SearchResult.codecUeba, SearchRequestBytes)((caller, input) =>
        search.search(caller.caller, Wire.search(input)).rethrow.map(Wire.searchResult))
    case GET -> Root / "api" / "v1" / "capabilities" =>
      "capabilities" -> read(request, Admission.EitherRead, api.SearchCapabilities.codecUeba)(_ => IO.pure(Wire.capabilities(search.capabilities)))
    // The Models view, where the storage keeps the models' readings: no operation of the contract.
    case _ if modelsRoute.isDefinedAt(request) => "models" -> modelsRoute(request)
    // The shared account plane answers every request under /api/account/ with the account protocol's bodies.
    case _ if accounts.isDefinedAt(request) =>
      AccountPlane.label(request.method, request.uri.path.renderString).getOrElse("account") ->
        accounts(request).map(response => (response, response.attributes.lookup(Http.Labelled)))
    // The dashboard (design 7.1): no credential, the transport rule, the page's headers.
    case GET -> _ if !request.uri.path.renderString.startsWith("/api/") =>
      "static" -> page.serve(request).handleErrorWith(error => failure("static", error).map(page.refused)).map((_, None))
    case _ => "unknown" -> IO.raiseError(UnknownOperation)
  }

  /** `ws`: the listener's WebSocket builder, through which the live route upgrades. */
  def app(ws: WebSocketBuilder2[IO]): HttpApp[IO] = HttpApp[IO] { request =>
    IO.monotonic.flatMap { start =>
      val (route, operation) = dispatch(request, ws)
      // The Models plane only projects its answer; select its final DTO after the session recheck, including an
      // admission refusal and a not-found on a store without the view. AccountPlane delivers its own responses.
      val modelsResponse = request.uri.path.renderString.startsWith("/api/models/")
      def deliver(answer: Response[IO]): Response[IO] = if (modelsResponse) ModelsHttp.deliver(request, answer) else answer
      val result = if (modelsResponse && !UebaHttp.accepts(request)) IO.pure((UebaHttp.notAcceptable, None))
        else IO.defer(operation).map((answer, caller) => (deliver(answer), caller)).handleErrorWith {
          case ClientClosed => IO.pure((Response[IO](ClientClosedRequest), None))
          // We stopped a chunked body at the byte cap. Ember cannot reuse that connection; do not advertise
          // keep-alive to a client about to send its next request. Fully read domain refusals are unaffected.
          case TooLarge if request.isChunked =>
            IO.pure((refused(TooLarge, modelsResponse = false).putHeaders(Header.Raw(CIString("Connection"), "close")), None))
          case error => failure(route, error, modelsResponse).map(answer => (deliver(answer), None))
        }
      result.flatMap { case (response, caller) =>
        IO.monotonic.flatMap { end =>
          // An upgrade's response is the listener's to write: it switches protocols.
          val status = if (response.attributes.contains(Upgrade)) Status.SwitchingProtocols else response.status
          val event = Json.obj(
            "requestId" -> Json.fromString(java.util.UUID.randomUUID().toString),
            "route" -> Json.fromString(route),
            "status" -> Json.fromInt(status.code),
            "durationMs" -> Json.fromLong((end - start).toMillis)
          ).deepMerge(caller.fold(Json.obj())(c => Json.obj("userId" -> Json.fromString(c.account), "tokenId" -> Json.fromString(c.credential))))
          log(event.noSpaces).as(response)
        }
      }
    }
  }
}

object Http {
  /** A live socket's standing: the upgrade's credential checked again through `callers` ([[Callers.recheck]]), with the
    * administrator role read now; empty once it no longer authenticates the same account and session (any refusal), a
    * failure (an outage) otherwise. */
  def standing(callers: Callers, upgrade: Request[IO], admitted: Admitted): IO[Option[Standing]] =
    callers.recheck(upgrade, Admission.Live, admitted).map(now => Option(Standing(now.caller.administrator))).recover {
      case fault: Fault if fault.code != FaultCode.Unavailable => None
    }
  /** What the request log names of a request that succeeded: its account and the id of its credential. */
  final case class Label(account: String, credential: String)
  private val Labelled: org.typelevel.vault.Key[Label] = org.typelevel.vault.Key.newKey[cats.effect.SyncIO, Label].unsafeRunSync()
  /** An account-plane response labelled with the account and credential checked last before its delivery. */
  def labelled(response: Response[IO], account: String, credential: String): Response[IO] = response.withAttribute(Labelled, Label(account, credential))
  /** How long a declared body may take to arrive. */
  val BodyReadTimeout: FiniteDuration = 30.seconds
  /** Preserve the transport budgets across the cutover. These cap the actual frame, not a projection of it;
    * the limits of each decoded field (notably a message's UTF-8 bytes) are enforced independently. */
  private val StringAllowance = 6
  private val RecipientBytes = 68
  private val EnvelopeBytes = 8192
  def maxRequestBytes(limits: Limits): Int = limits.bodyBytes * StringAllowance + limits.recipients * RecipientBytes + EnvelopeBytes
  /** Search has its own budget whatever the posting limits (F11): query, room id, sender and mode. */
  val SearchRequestBytes: Int = (SearchService.MaxQueryUnits + 63 + 32 + 8) * StringAllowance + EnvelopeBytes

  /** The log's status of a request whose client went away before the answer; nobody receives it. */
  val ClientClosedRequest: Status = Status.fromInt(499).fold(throw _, identity)
  private object ClientClosed extends RuntimeException with scala.util.control.NoStackTrace

  /** The request header that names the contract version a client speaks. */
  val VersionHeader = "X-Blabber-Version"
  private val RetiredStore = Fault(FaultCode.Unavailable, TransferRefused.RetiredWrite.text, None, None)
  private val Unavailable = Fault(FaultCode.Unavailable, "service unavailable", None, None)
  /** The wait a request is told after the store refused its unit of work for another writer: it may be made again at once. */
  val RefusedRetryAfterSeconds = 1L
  /** The answer to such a request. */
  val RefusedForWriter: Fault = Fault(FaultCode.Unavailable, "the store was written by another process first; retry", Some(RefusedRetryAfterSeconds), None)
  /** The wait an outage's `503` names: the account protocol's (`ImperativeAccountApi.UnavailableRetryAfterSeconds`). */
  val UnavailableRetryAfterSeconds: Long = ponygirls.auth.ImperativeAccountApi.UnavailableRetryAfterSeconds
  private val VersionMismatch = Fault(FaultCode.VersionMismatch, "unsupported API version", None, None)
  private val UnknownOperation = Fault.notFound("unknown operation")
  private val QueryParameters = Fault.invalid("query parameters are not supported")
  private val TooLarge = Fault.tooLarge("request too large")
  /** Whether `response` is a switch to the live socket (the listener writes its 101). */
  def upgraded(response: Response[IO]): Boolean = response.attributes.contains(Upgrade)
  /** Marks the response of an upgrade, whose status the listener writes. */
  private val Upgrade: org.typelevel.vault.Key[Unit] = org.typelevel.vault.Key.newKey[cats.effect.SyncIO, Unit].unsafeRunSync()
  private val LiveOrigin = Fault.forbidden("the live socket needs the service's own origin")
  private val UpgradeRequired = Fault.invalid("websocket upgrade required")
  private val InvalidHandshake = Fault.invalid("invalid websocket handshake")
  /** The WebSocket version of RFC 6455 and the size of a handshake key (16 bytes, base64). */
  private val WebSocketVersion = "13"
  private val KeyBytes = 16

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
