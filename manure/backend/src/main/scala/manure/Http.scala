package manure

import baboon.runtime.shared.BaboonBinCodec
import cats.data.Kleisli
import cats.effect.IO
import cats.syntax.all.*
import fs2.Stream
import org.http4s.{Header, Headers, HttpApp, Method, Request, Response, Status}
import org.typelevel.ci.CIString
import manure.{api => wire}
import java.net.{URI, URLDecoder, URLEncoder}
import java.nio.file.{Files, Path}
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.auth.{AccountEvent,AccountFailure,AccountJson,AccountReply,AccountScopes,ClientAddress,ImperativeAccountApi,IndexingAccountEndpoint,PersistentCookie}
import ponygirls.auth.boundary.{CallbackQuery,FlowCookie,PresentedCallback}
import ponygirls.auth.http4s.{AccountHttp,AccountReplies,AccountWire}
import ponygirls.retrieval.ModelsHttp
import ponygirls.runtime.{CheckedIO,UebaHttp}
import ponygirls.wire.Ueba

/** Domain HTTP adapter. Raw bytes are NEVER put in generated messages or read as an
  * entire file. Security context is resolved before route/body/domain effects.
  */
final class Http(config: Config,artifacts: Artifacts,clock: DomainClock,models: ServingModels,access: RequestAccess[CheckedIO],
  management: ManagementRequests[CheckedIO],accounts: AccountRequests[CheckedIO],contents: ContentRequests[CheckedIO]):
  @volatile private var boundPort = config.port
  def setBoundPort(value: Int): Unit = boundPort = value
  /** The files that answers hold open ([[HeldContent]]). An answer whose body nobody began to read keeps its file for
    * the request's time, counted from the open, and no longer. */
  private val held = new HeldContent(IO.sleep(config.requestTimeout))
  /** The end of this service's answers: every file that an answer still holds open is closed, whether its body is
    * being read or was never begun, and this waits until it is; a file route asked afterwards answers `503`. Run it
    * when the server that sent the answers has stopped and before the payload root closes: the root refuses to
    * close while a file of it is open (`OpenFileHandles`). The service runs it once, in the release of its
    * services (`Main.buildResources`); it may be run more than once, and beside itself: every call returns when
    * everything is closed. */
  def end: IO[Unit] = held.end
  /** Retain the original refusal at the HTTP boundary; defects and cancellation stay on the request fiber. */
  private def run[A](work: CheckedIO[RequestFailure,A]): IO[A] = work.flatMap {
    case Right(value) => IO.pure(value)
    case Left(error: ArtifactFailure.Store) => IO.raiseError(error.original)
    case Left(ArtifactFailure.File(error)) => IO.raiseError(error)
    case Left(ArtifactFailure.Admission(error)) => IO.raiseError(error)
    case Left(error: SearchFailure) => IO.raiseError(error)
  }
  private def input[A](work: IO[A]): CheckedIO[DomainError,A] =
    work.map[Either[DomainError,A]](Right(_)).recover { case refused: DomainError => Left(refused) }
  private def accountInput[A](work: IO[A]): CheckedIO[DomainError | AccountFailure,A] =
    input(work).recover[Either[DomainError | AccountFailure,A]] { case refused: AccountFailure => Left(refused) }
  private case class Context(origin: ApiOrigin,contentId: Option[String],mount: String):
    def content: Boolean = contentId.nonEmpty
    def insecure: Boolean = origin.insecure
    def contentOrigin: String = contentId.map(config.contentUrl(_,origin)).map(v => {
      val uri = URI.create(v); uri.getScheme + "://" + uri.getRawAuthority
    }).getOrElse(origin.value)
  private def header(req: Request[IO],name: String): Option[String] =
    val values = req.headers.headers.filter(_.name == CIString(name)).map(_.value)
    Require(values.size <= 1, if name == "Host" then "bad-host" else "bad-envelope")
    values.headOption
  private def peer(req: Request[IO]): String = req.remoteAddr.map(_.toString).getOrElse("unknown")
  private def originHeader(req: Request[IO]): Option[String] = header(req,"Origin")
  private def effective(origin: ApiOrigin): ApiOrigin =
    if config.port == 0 && origin == config.apiOrigin then
      val host = if origin.host.contains(":") then "[" + origin.host + "]" else origin.host
      ApiOrigin.parse(origin.scheme + "://" + host + ":" + boundPort)
    else origin
  private def context(req: Request[IO]): Context =
    val hostValue = header(req,"Host").getOrElse(throw DomainError("bad-host"))
    Require(hostValue.nonEmpty && !hostValue.exists(c => c.isWhitespace || c.isControl) && !hostValue.contains("@"), "bad-host")
    val uri = try URI.create("http://" + hostValue) catch case _: IllegalArgumentException => throw DomainError("bad-host")
    Require(uri.getHost != null && uri.getRawPath.isEmpty && uri.getRawQuery == null && uri.getRawFragment == null &&
      uri.getPort >= -1 && uri.getPort <= 65535 && !hostValue.endsWith(":"), "bad-host")
    val host = uri.getHost.stripPrefix("[").stripSuffix("]").toLowerCase(java.util.Locale.ROOT)
    val origins = config.origins.map(effective)
    val matched = origins.find(_.host == host)
    val subdomain = if config.contentMode == "subdomain" && host.endsWith("." + config.contentSuffix) then
      Some(host.stripSuffix("." + config.contentSuffix)).filter(_.matches("[0-9a-f]{32}")) else None
    Require(matched.nonEmpty || subdomain.nonEmpty, "bad-host")
    val origin = matched.getOrElse(effective(config.apiOrigin))
    val expectedPort = origin.port
    val actualPort = if uri.getPort < 0 then if origin.scheme == "https" then 443 else 80 else uri.getPort
    Require(actualPort == expectedPort || config.loopbackDev && uri.getPort < 0, "bad-host")
    val raw = req.uri.path.renderString
    val mounted = if config.contentMode == "path" && matched.nonEmpty then
      raw.split("/",4).toVector match
        case Vector("","view",id, _*) if id.matches("[0-9a-f]{32}") => Some(id)
        case _ => None
    else None
    val id = subdomain.orElse(mounted)
    val ctx = Context(origin,id,id.map(config.contentMount).getOrElse(""))
    if config.loopbackDev && origin.insecure then Require(ApiOrigin.loopback(host), "tls-required")
    if !config.loopbackDev && !origin.insecure then
      Require(config.trustedProxies.exists(_.contains(peer(req))) && header(req,"X-Forwarded-Proto").contains("https"), "tls-required")
    ctx
  private class Head(req: Request[IO],ctx: Context) extends RequestHead[CheckedIO]:
    def origin: ApiOrigin = ctx.origin
    def offered: CheckedIO[DomainError,Option[String]] = input(IO(originHeader(req)))
    def client: String = clientAddress(req)
    protected def cookie: Option[String] = Cookies.credential(header(req,"Cookie"),Cookies.sessionName(config.loopbackDev,ctx.insecure))
    /** The one secret a request presents, with its kind (`bearer`, `cookie` or none), before any lookup. */
    def credential: CheckedIO[DomainError,Option[RequestSecret]] = input(IO {
      val authorization = header(req,"Authorization")
      val session = cookie
      Require(!(authorization.nonEmpty && session.nonEmpty), "ambiguous-credentials")
      authorization.map { value =>
        Require(value.startsWith("Bearer "), "unauthorized")
        new RequestSecret(value.substring(7),cookie = false)
      }.orElse(session.map(new RequestSecret(_,cookie = true)))
    })
  private def sessionCookie(ctx: Context,value: String,clear: Boolean): String =
    Cookies.sessionName(config.loopbackDev,ctx.insecure) + "=" + (if clear then "" else value) +
      "; Path=/; HttpOnly; SameSite=Strict" + (if !config.loopbackDev && !ctx.insecure then "; Secure" else "") +
      "; Max-Age=" + (if clear then "0" else PersistentCookie.maxAgeSeconds.toString)
  private def secureCookie(ctx: Context): Boolean = !config.loopbackDev && !ctx.insecure
  /** The flow cookie of provider sign-in, set to `value` or cleared: the session cookie's name of the request's
    * security class with `-sso`, so a `__Host-` prefix carries over, and `Secure` exactly when the session cookie is. */
  private def flowCookie(ctx: Context,value: Option[String]): Header.Raw =
    raw("Set-Cookie",FlowCookie.serialize(Cookies.sessionName(config.loopbackDev,ctx.insecure) + FlowCookie.Suffix,value,secureCookie(ctx)))
  private def contentCookie(ctx: Context,id: String,value: String,expiry: Double,clear: Boolean): String =
    Cookies.grantName(config.loopbackDev,ctx.insecure,id,config.contentMode == "path") + "=" + (if clear then "" else value) +
      "; Path=" + ctx.mount + "/; HttpOnly; SameSite=Lax" + (if !config.loopbackDev && !ctx.insecure then "; Secure" else "") +
      "; Max-Age=" + (if clear then "0" else math.max(1L,(expiry-clock.now).toLong).toString)
  private def presented(req: Request[IO],ctx: Context,id: String): Option[String] =
    Cookies.parse(header(req,"Cookie")).get(Cookies.grantName(config.loopbackDev,ctx.insecure,id,config.contentMode == "path"))
  private def raw(name: String,value: String): Header.Raw = Header.Raw(CIString(name),value)
  private def secure(response: Response[IO],content: Boolean): Response[IO] =
    val base = response.putHeaders(raw("Origin-Agent-Cluster","?1"),raw("Cross-Origin-Opener-Policy","same-origin"),
      raw("Cross-Origin-Resource-Policy","same-origin"),raw("X-Content-Type-Options","nosniff"),
      raw("Cache-Control","no-store"))
      .putHeaders(raw("Referrer-Policy",response.headers.headers.find(_.name == CIString("Referrer-Policy")).map(_.value).getOrElse("no-referrer")))
    if content && !base.headers.headers.exists(_.name == CIString("Content-Security-Policy")) then base.putHeaders(raw("Content-Security-Policy","frame-ancestors 'none'; base-uri 'none'; form-action 'self'")) else base
  private def httpStatus(status: Int): Status = Status.fromInt(status).getOrElse(Status.InternalServerError)
  private def envelope(id: UUID,result: wire.Result,status: Int = 200): Response[IO] =
    UebaHttp.response(httpStatus(status),wire.ServerEnvelope.codecUeba,wire.ServerEnvelope(id,result))
  private def failure(id: UUID,error: Throwable,model: Boolean = false): Response[IO] =
    val (code,reason) = error match
      case d: DomainError => (d.code,d.reason)
      case e: AccountFailure => (e.code,None)
      case _ => ("unavailable",None)
    val result = CurrentWire.error(code,reason)
    val status = CurrentWire.status(code)
    val response = if model then UebaHttp.projected(httpStatus(status),CurrentWire.encode(wire.ServerEnvelope.codecJson,wire.ServerEnvelope(id,result)))
      else envelope(id,result,status)
    if Set("unavailable","rate-limited","session-limit")(code) then response.putHeaders(raw("Retry-After","5")) else response
  private def body(req: Request[IO],cap: Int): IO[Array[Byte]] = IO {
    Require(header(req,"Transfer-Encoding").isEmpty, "bad-envelope")
    header(req,"Content-Length").foreach { value =>
      Require(value.matches("[0-9]+"), "bad-envelope")
      val length = try value.toLong catch case _: NumberFormatException => throw DomainError("too-large")
      Require(length <= cap, "too-large")
    }
  } *> req.body.take(cap.toLong+1).compile.to(Array).flatTap(bytes => IO(Require(bytes.length <= cap, "too-large")))
  /** A request that brings no body, as a navigation does; one that brings any is `bad-envelope`. */
  private def bodiless(req: Request[IO]): IO[Unit] =
    IO(Require(header(req,"Transfer-Encoding").isEmpty && header(req,"Content-Length").forall(_.matches("0+")), "bad-envelope")) *>
      req.body.take(1).compile.last.flatMap(first => IO(Require(first.isEmpty, "bad-envelope")))
  /** The client must be able to read the reply before even a credential lookup or a chunk admission. */
  private def negotiated(req: Request[IO],structuredBody: Boolean)(action: => IO[Response[IO]]): IO[Response[IO]] =
    if !UebaHttp.accepts(req) then IO.pure(UebaHttp.notAcceptable)
    else if structuredBody && !UebaHttp.hasBodyType(req) then IO.pure(UebaHttp.unsupportedMediaType)
    else action
  private def readEnvelope[A](req: Request[IO],codec: BaboonBinCodec[A]): IO[A] =
    body(req,config.limits.maxRequestBodyBytes).map(bytes => Ueba.decode(codec,bytes).getOrElse(throw DomainError("bad-envelope")))
  /** Only a fully decoded frame supplies a correlation id; all earlier errors have the nil id. */
  private def correlated(id: UUID,version: String)(action: => IO[Response[IO]]): IO[Response[IO]] =
    IO.defer { CurrentWire.requireVersion(version); action }.handleError(e => failure(id,e))
  private def accountPath(req: Request[IO]): Boolean =
    val path = req.uri.path.renderString
    path == "/api/account/v1" || path.startsWith("/api/account/v1/")
  /** The password sign-in route, decided on the raw path like the route itself. */
  private def signInRoute(req: Request[IO]): Boolean = req.method == Method.POST && req.uri.path.renderString == "/api/account/v1/login"
  private def retryAfter(seconds: Long): Header.Raw = raw("Retry-After",seconds.toString)
  /** The account plane's one rule for a `503`: every `503` that the plane answers says when to come back, whatever
    * raised it (owner decisions Q354 and Q373), as every `503` of the service's other routes does. This is the one
    * place that says so, and every answer of the plane passes it on its way out ([[app]]): a failure raised to a
    * route (a unit of work that the store or its admission refused, the request's time, a credential file that
    * cannot be read, a refusal of the account rules, a defect), and the answers a route builds itself, which carry
    * the header already and are left as they are (the dispatcher's replies, a sign-in the credential gate refused).
    *
    * The value is the account protocol's (`ImperativeAccountApi.UnavailableRetryAfterSeconds`, through the library's
    * own function): the one its sign-in route and its dispatcher send, so the plane has one. The other routes of
    * the service send a value of their own ([[failure]]); the two are equal, 5, and nothing makes them one. */
  private def planeAnswer(response: Response[IO]): Response[IO] = AccountReplies.unavailableRetryAfter(response)
  private def accountFailure(error: Throwable): Response[IO] =
    val code = error match
      case e: DomainError => e.code
      case e: AccountFailure => e.code
      case _ => "unavailable"
    val normalized = code match
      case "bad-envelope" | "ambiguous-credentials" | "bad-host" | "invalid-path" => "invalid"
      case "tls-required" => "forbidden"
      case "config" => "unavailable"
      case _ => code
    UebaHttp.projected(if normalized == "conflict" then Status.Conflict else httpStatus(CurrentWire.status(normalized)),AccountJson.failure(normalized))
  private def accountActors(req: Request[IO]): Vector[String] =
    req.headers.headers.filter(_.name == CIString("X-Account-Actor")).map(_.value).toVector
  private def accountBody(req: Request[IO]): IO[io.circe.Json] =
    IO(Require(UebaHttp.hasBodyType(req), "bad-envelope")) *>
      body(req,math.min(AccountJson.maxBodyBytes,config.limits.maxRequestBodyBytes)).map(AccountHttp.decode(req,_))
  /** Only the target id of an indexing override permits the opaque ids of Manure accounts. */
  private def optionalAccountBody(req: Request[IO]): IO[Option[io.circe.Json]] =
    body(req,math.min(AccountJson.maxBodyBytes,config.limits.maxRequestBodyBytes)).map { bytes =>
      Option.when(bytes.nonEmpty) {
        Require(UebaHttp.hasBodyType(req), "bad-envelope")
        if req.method == Method.POST && req.uri.path.renderString == accountPrefix + IndexingAccountEndpoint.SetOverride.path then
          AccountWire.decodeOpaqueIndexingTarget(bytes).fold(throw _,identity)
        else AccountHttp.decode(req,bytes)
      }
    }
  /** The socket peer, or the right-most `X-Forwarded-For` element when the peer is a trusted proxy. */
  private def clientAddress(req: Request[IO]): String =
    val forwarded = req.headers.headers.filter(_.name == CIString("X-Forwarded-For")).map(_.value).toVector
    ClientAddress.resolve(peer(req),forwarded,p => com.comcast.ip4s.IpAddress.fromString(p).nonEmpty && config.trustedProxies.exists(_.contains(p)))
  private val accountPrefix = "/api/account/v1"
  /** The two routes of provider sign-in that name a provider, decided on the raw path like the sign-in route. A
    * segment that is no provider's name is a provider that is not configured. */
  private val signInStartPath = (java.util.regex.Pattern.quote(accountPrefix) + "/sso/([^/]+)/start").r
  private val signInReturnPath = (java.util.regex.Pattern.quote(accountPrefix) + "/sso/([^/]+)/callback").r
  private def signInReturnRoute(req: Request[IO]): Option[String] = Option.when(req.method == Method.GET)(req.uri.path.renderString).collect {
    case signInReturnPath(provider) => provider
  }
  private final class AccountHead(req: Request[IO],ctx: Context) extends Head(req,ctx) with AccountInput[CheckedIO]:
    def method: String = req.method.name
    def path: String = req.uri.path.renderString.stripPrefix(accountPrefix)
    def actors: Vector[String] = accountActors(req)
    def cookieOnly: CheckedIO[DomainError,Option[String]] = input(IO {
      Require(header(req,"Authorization").isEmpty, "ambiguous-credentials")
      cookie
    })
    def body: CheckedIO[DomainError | AccountFailure,io.circe.Json] = accountInput(accountBody(req))
    def optionalBody: CheckedIO[DomainError | AccountFailure,Option[io.circe.Json]] = accountInput(optionalAccountBody(req))
    def tokenId: CheckedIO[DomainError,String] = input(IO {
      val encodedId = path.stripPrefix("/tokens/").stripSuffix("/revoke")
      val (id,trailing) = decoded("/" + encodedId)
      Require(!trailing && !id.contains('/'), "bad-envelope")
      id
    })
    def served(configured: ApiOrigin): ApiOrigin = effective(configured)
    /** The second part of the boundary of the callback of provider sign-in, in this order: no `Authorization`; no
      * body; at most one session cookie and at most one flow cookie of each of the names the service has for its
      * security classes; the query (`CallbackQuery.parse`: at most once each of `code`, `state`, `error` and `iss`,
      * bounded, `state` of the form of a secret; nothing else of it is read). Presented are the flow cookie and the
      * session cookie of the request's own class. */
    def callback: CheckedIO[DomainError | AccountFailure,PresentedCallback] = accountInput(
      IO(Require(header(req,"Authorization").isEmpty, "ambiguous-credentials")) *> bodiless(req) *> IO {
        val cookies = header(req,"Cookie")
        Vector(true,false).map(Cookies.sessionName(config.loopbackDev,_)).distinct.foreach { name =>
          Cookies.credential(cookies,name)
          Cookies.credential(cookies,name + FlowCookie.Suffix)
        }
        val name = Cookies.sessionName(config.loopbackDev,ctx.insecure)
        PresentedCallback(CallbackQuery.parse(req.uri.query.renderString),Cookies.credential(cookies,name + FlowCookie.Suffix),
          Cookies.credential(cookies,name),secureCookie(ctx))
      })
  /** A security event after commit, one JSON line, with the allowlisted fields only. */
  private def audit(event: AccountEvent): IO[Unit] =
    IO.println("MANURE_ACCOUNT_EVENT " + io.circe.Json.fromFields(event.fields.map((k,v) => k -> io.circe.Json.fromString(v))).noSpaces)
  /** Manure keeps nothing open for a session, so a replaced session ends nothing here. */
  private def accountReply(ctx: Context,reply: AccountReply): IO[Response[IO]] =
    AccountReplies.write(reply,UebaHttp.projected,audit,setSession(ctx),IO.unit)
  private def signInReply(ctx: Context,result: SignInResult): CheckedIO[Nothing,Response[IO]] =
    val answer = result match
      case SignInResult.Dispatched(reply) => accountReply(ctx,reply)
      case SignInResult.Declared(signed) => IO.pure(UebaHttp.projected(Status.Ok,io.circe.Json.obj("user" -> AccountJson.user(signed.user)))
        .putHeaders(raw("Set-Cookie",sessionCookie(ctx,signed.session.secret,false))))
      case SignInResult.Busy => IO.pure(accountFailure(DomainError("unavailable")).putHeaders(retryAfter(ImperativeAccountApi.UnavailableRetryAfterSeconds)))
    answer.map(Right(_))
  private def setSession(ctx: Context)(secret: String): Header.Raw = raw("Set-Cookie",sessionCookie(ctx,secret,false))
  /** `GET /sso/{provider}/callback` of provider sign-in, under a boundary of its own: the account plane's refuses a
    * query and, of a request that brings an `Origin`, any that is not the request's own, and this is a navigation
    * that the provider's site started, with a query, without an `Origin` and without the session cookie, which is
    * `SameSite=Strict`. In this order, each refusal as the plane answers it: the context is of a management origin
    * (one `Host`, of the service, with its transport rule: [[context]]) and not of a content host; at most one
    * `Sec-Fetch-Site`, whatever it says; an `Origin`, if there is one, is the request's own; `not-found` unless the
    * provider is configured and switched on and the request arrived at the sign-in origin; no `Authorization`; no
    * body; the cookies; the query ([[AccountHead.callback]]).
    *
    * A request that passed is answered by a `303` whatever came of it, written by the account library's writer: the
    * flow cookie cleared, the events, and for a new session its cookie beside the cleared one. A request that the
    * boundary refused keeps its flow cookie: it was not the person's callback. Every answer of the route keeps its
    * address, which holds the code, out of caches and of the next request's `Referer`: the redirect by its writer,
    * and every answer of the service by [[secure]]. */
  private def signInReturn(req: Request[IO],ctx: Context,provider: String): IO[Response[IO]] = IO {
    Require(!ctx.content, "not-found")
    header(req,"Sec-Fetch-Site")
    Require(originHeader(req).forall(_ == ctx.origin.value), "forbidden")
  } *> accounts.signInReturn(new AccountHead(req,ctx),provider).rethrow.flatMap { answer =>
    AccountReplies.signInAnswer(answer,UebaHttp.projected,audit,setSession(ctx),IO.unit,flowCookie(ctx,None))
  }
  private def account(req: Request[IO],ctx: Context): IO[Response[IO]] = signInReturnRoute(req).fold(dispatched(req,ctx))(signInReturn(req,ctx,_))
  private def dispatched(req: Request[IO],ctx: Context): IO[Response[IO]] = IO {
    Require(!ctx.content, "not-found")
    Require(!req.uri.renderString.contains("?"), "bad-envelope")
    val offered = originHeader(req)
    Require(if req.method == Method.GET then offered.forall(_ == ctx.origin.value) else offered.contains(ctx.origin.value), "forbidden")
  } *> AccountHttp.refusal(req).fold {
    val r = new AccountHead(req,ctx)
    def ok = UebaHttp.projected(Status.Ok,io.circe.Json.obj("ok" -> io.circe.Json.True))
    def renewed(response: Response[IO],secret: RequestSecret) = response.putHeaders(raw("Set-Cookie",sessionCookie(ctx,secret.value,false)))
    if signInRoute(req) then
      accounts.login(r)(signInReply(ctx,_)).rethrow.map {
        case Left(wait) => accountFailure(DomainError("rate-limited")).putHeaders(retryAfter(ImperativeAccountApi.retryAfterSeconds(wait)))
        case Right(response) => response
      }
    else if IndexingAccountEndpoint.route(r.method,r.path).nonEmpty then accounts.indexing(r).rethrow.flatMap(accountReply(ctx,_))
    else if req.method == Method.GET && r.path.isEmpty then bodiless(req) *> accounts.read(r).rethrow.map { (view,secret) =>
      renewed(UebaHttp.projected(Status.Ok,AccountJson.account(view.user,view.tokens,AccountScopes.Api)),secret)
    }
    else if req.method == Method.POST && r.path == "/logout" then
      accounts.logout(r).rethrow.as(ok.putHeaders(raw("Set-Cookie",sessionCookie(ctx,"",true))))
    else if req.method == Method.POST && r.path == "/tokens" then
      accounts.issue(r).rethrow.map((value,secret) => renewed(UebaHttp.projected(Status.Ok,AccountJson.issued(value)),secret))
    else if req.method == Method.POST && r.path.startsWith("/tokens/") && r.path.endsWith("/revoke") then
      accounts.revoke(r).rethrow.map(renewed(ok,_))
    else if req.method == Method.GET && r.path == "/admin/sign-in" then accounts.signInMethods(r).rethrow.flatMap(accountReply(ctx,_))
    else Option.when(req.method == Method.POST)(req.uri.path.renderString).collect { case signInStartPath(provider) => provider } match
      // The reply as every dispatched reply is written and, for a start that was accepted, the flow cookie.
      case Some(provider) => accounts.signInStart(r,provider).rethrow.flatMap { started =>
        AccountReplies.signInStarted(started,UebaHttp.projected,audit,setSession(ctx),IO.unit,value => flowCookie(ctx,Some(value)))
      }
      case None => accounts.other(r).rethrow.flatMap(accountReply(ctx,_))
  }(IO.pure)
  /** The answer to a refusal of the models' plane, in Manure's own codes, as the failure every management path
    * answers ([[failure]], under the nil request id: such a request has none): a path or a method the plane does not
    * have is `not-found`, a query string `bad-envelope`, and a store that failed and an answer that failed otherwise
    * are both `unavailable`, as every failure that is no refusal is answered here. The plane has told the log of the
    * last. */
  private def modelsRefused(code: String): Response[IO] = failure(new UUID(0L,0L),DomainError(code match
    case "not-found" => "not-found"
    case "invalid" => "bad-envelope"
    case "unavailable" | "internal" => "unavailable"),model = true)
  /** The paths of the models' plane, decided on the raw path like the account's: every request under them is the
    * plane's (`ponygirls.retrieval.ModelsPlane`). */
  private def modelsPath(req: Request[IO]): Boolean = req.uri.path.renderString.startsWith("/api/models/")
  /** The shared plane of the dashboard's Models view (`/api/models/`). It is made at the first request under its
    * paths, and no other request looks for it: the routes are wired before the start, which binds what the plane
    * shows ([[ServingModels.plane]]), and serve after it.
    *
    * Who reads: every signed-in user of the dashboard, and nobody else. The plane's own `authorized` admits whatever
    * it is given, because it is given only what [[modelsRequest]] admitted. Its log is the standard error, where the
    * indexing events go. */
  private lazy val modelsPlane = models.plane(ponygirls.retrieval.ModelsPlaneSettings(authorized = _ => IO.unit,
    respond = UebaHttp.projected,refused = modelsRefused,report = line => IO(System.err.println("manure " + line))))
  /** A request under `/api/models/` on a management host, admitted as the account read is (`GET /api/account/v1`),
    * the one other answer that only a browser session may read: an `Origin` that is offered is the management
    * origin; the one credential presented is resolved, and only a session's cookie passes (a bearer token is refused
    * after its own lookup, nobody without any, each having read nothing of the readings). Then the plane's answer, a
    * wait, and after it the session is looked up again: a session that ended while the readings were read is
    * `unauthorized`, whatever was read and also where the read failed. What the view asked for is delivered with the
    * session's cookie renewed; a refusal of the plane (it answers one, it does not fail) is delivered as it is. */
  private def modelsRequest(req: Request[IO],ctx: Context): IO[Response[IO]] =
    access.models(new Head(req,ctx))(modelsPlane.routes(req).map(Right(_))).rethrow.map { (answer,secret) =>
      if answer.status.isSuccess then answer.putHeaders(raw("Set-Cookie",sessionCookie(ctx,secret.value,false))) else answer
    }
  private def decoded(rawPath: String): (String,Boolean) =
    Require(rawPath.startsWith("/"), "invalid-path")
    if rawPath == "/" then ("",false)
    else
      val trailing = rawPath.endsWith("/")
      val stripped = rawPath.drop(1).stripSuffix("/")
      val parts = stripped.split("/",-1).toVector.map { value =>
        Require(!"%(?![0-9a-fA-F]{2})".r.findFirstIn(value).nonEmpty, "invalid-path")
        val decoded = try
          val buffer = new java.io.ByteArrayOutputStream()
          var i = 0
          while i < value.length do
            if value.charAt(i) == '%' then
              buffer.write(Integer.parseInt(value.substring(i+1,i+3),16)); i += 3
            else
              val cp = value.codePointAt(i)
              buffer.write(Exact.utf8(new String(Character.toChars(cp)))); i += Character.charCount(cp)
          Exact.string(buffer.toByteArray)
        catch case _: IllegalArgumentException | _: java.nio.charset.CharacterCodingException => throw DomainError("invalid-path")
        Require(decoded.nonEmpty && decoded != "." && decoded != ".." && !decoded.contains('/'), "invalid-path")
        decoded
      }
      val value = parts.mkString("/"); Manifest.path(value); (value,trailing)
  private def query(req: Request[IO],key: String): Option[String] =
    val values = req.uri.query.multiParams.getOrElse(key,Seq.empty)
    Require(values.size <= 1, "bad-envelope"); values.headOption
  private def url(ctx: Context,id: String): String = config.contentUrl(id,ctx.origin)
  private def dispatch(r: Head,ctx: Context,caller: Option[RequestCaller],e: wire.ClientEnvelope): IO[Response[IO]] =
    run(management.dispatch(r,caller,e.command)).map { result =>
      val response = envelope(e.requestId,result)
      if e.command.isInstanceOf[wire.Command.Logout] then response.putHeaders(raw("Set-Cookie",sessionCookie(ctx,"",true))) else response
    }
  // Shared design system (shared/ui-web), copied into the dashboard directory as ui/ at packaging time;
  // the content shell (unlock_shell_dir) carries its own ui/ copy for the content-origin pages.
  private val dashboardUiAssets = Set("ui/tokens.css","ui/components.css","ui/theme-init.js","ui/icons.js","ui/query-combobox.js","ui/overlay-menu.js","ui/fonts/InterVariable.woff2")
  private def dashboardAsset(req: Request[IO]): Boolean =
    val path = req.uri.path.renderString
    req.method == Method.GET && (path == "/" || Set("/favicon.svg","/app.js","/styles.css","/current-protocol.js","/current-schema.js","/quick-upload.js","/sha256.js","/common.js","/detail.js","/upload.js","/upload.css","/overlays.js","/account.js","/account-client.js","/account-ueba.js","/account.css","/models.js","/models-client.js","/models-ueba.js","/models.css")(path) || dashboardUiAssets(path.drop(1)) || path.startsWith("/current/"))
  private def withCaller(req: Request[IO],ctx: Context)(action: (Head,Option[RequestCaller]) => IO[Response[IO]]): IO[Response[IO]] =
    val r = new Head(req,ctx)
    access.caller(r,dashboardAsset(req)).rethrow.flatMap { caller =>
      action(r,caller).map { response => caller match
        case Some(c) if c.secret.cookie && response.status != Status.Unauthorized && !response.headers.headers.exists(_.name == CIString("Set-Cookie")) =>
          response.putHeaders(raw("Set-Cookie",sessionCookie(ctx,c.secret.value,false)))
        case _ => response
      }
    }
  private def api(req: Request[IO],ctx: Context): IO[Response[IO]] =
    val path = req.uri.path.renderString
    if req.method == Method.POST && path == "/api/current" then
      negotiated(req,structuredBody = true) { withCaller(req,ctx) { (r,caller) =>
        readEnvelope(req,wire.ClientEnvelope.codecUeba).flatMap(e => correlated(e.requestId,e.apiVersion)(dispatch(r,ctx,caller,e)))
      }}
    else if req.method == Method.PUT && path.matches("/api/current/artifacts/[0-9a-f]{32}/chunks") then
      negotiated(req,structuredBody = false) { withCaller(req,ctx) { (r,caller) =>
        val id = path.split("/")(4)
        val chunk = IO {
          val path = query(req,"path").getOrElse(throw DomainError("bad-envelope"))
          val offset = query(req,"offset").getOrElse(throw DomainError("invalid-range"))
          Require(offset.matches("[0-9]+"), "invalid-range")
          val n = try offset.toLong catch case _: NumberFormatException => throw DomainError("invalid-range")
          val hash = header(req,"X-Chunk-SHA256").getOrElse(throw DomainError("invalid-range"))
          (path,n,hash)
        }.flatMap { (file,offset,hash) => body(req,config.limits.chunkBytes).map(UploadChunk(file,offset,_,hash)) }
        run(management.chunk(r,caller,id,input(chunk))).map(receipt => UebaHttp.response(Status.Ok,wire.ChunkReceipt.codecUeba,receipt))
      }}
    else withCaller(req,ctx) { (r,caller) =>
      if req.method == Method.POST && path == "/api/current/login" then
        management.legacyLogin(r).rethrow
      else if req.method == Method.POST && path == "/api/current/logout" then
        run(management.formLogout(r,caller,input(form(req).void))).as(
          Response[IO](Status.SeeOther).putHeaders(raw("Location","/"),raw("Set-Cookie",sessionCookie(ctx,"",true))))
      else if req.method == Method.GET && path.matches("/api/current/artifacts/[0-9a-f]{32}/files/.+/content") then
        val id = path.split("/")(4)
        val encoded = path.substring(("/api/current/artifacts/" + id + "/files/").length).stripSuffix("/content")
        val (file,_) = decoded("/" + encoded)
        run(management.download(caller,id)).flatMap(serveFile(req,ctx,_,file,true,caller.map(_.identity)))
      else if dashboardAsset(req) then
        asset(config.dashboardDir,if path == "/" then "index.html" else path.drop(1),ctx,true)
      else IO.raiseError(DomainError("not-found"))
    }
  private def asset(directory: Option[Path],name: String,ctx: Context,dashboard: Boolean): IO[Response[IO]] = IO.blocking {
    val root = directory.getOrElse(throw DomainError(if dashboard then "dashboard-disabled" else "not-found"))
    val generated = name.matches("current/(?:manure/api/)?[A-Za-z][A-Za-z0-9_]*\\.js")
    Require(Set("index.html","favicon.svg","app.js","styles.css","unlock.js","current-protocol.js","current-schema.js","quick-upload.js","sha256.js","common.js","detail.js","upload.js","upload.css","overlays.js","account.js","account-client.js","account-ueba.js","account.css","models.js","models-client.js","models-ueba.js","models.css","chrome.js","content.css")(name) || dashboard && generated || dashboardUiAssets(name), "not-found")
    val file = root.resolve(name)
    Require(Files.isRegularFile(file) && Files.size(file) <= 2097152, "not-found")
    var bytes = Files.readAllBytes(file)
    if name == "index.html" && ctx.mount.nonEmpty then
      val html = Exact.string(bytes).replace("href=\"/","href=\"" + ctx.mount + "/")
        .replace("src=\"/","src=\"" + ctx.mount + "/").replace("action=\"/","action=\"" + ctx.mount + "/")
      bytes = Exact.utf8(html.replace("id=\"path-mode-warning\" hidden","id=\"path-mode-warning\""))
    val response = Response[IO](Status.Ok).withEntity(bytes).putHeaders(raw("Content-Type",if name.endsWith(".woff2") then "font/woff2" else mime(name)))
    val navigational = if name == "index.html" then response.putHeaders(raw("Referrer-Policy","strict-origin")) else response
    if dashboard then
      val port = if ctx.origin.port == (if ctx.origin.scheme == "https" then 443 else 80) then "" else ":" + ctx.origin.port
      val forms = if config.contentMode == "path" then "'self'" else "'self' " + ctx.origin.scheme + "://*." + config.contentSuffix + port
      navigational.putHeaders(raw("Content-Security-Policy","default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action " + forms))
    else navigational
  }
  /** Lower-case file name and its extension (the text after the last dot of the name; empty without a dot). The one
    * reading of a path's type for both the content type and the viewer. */
  private def nameAndExtension(path: String): (String,String) =
    val name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(java.util.Locale.ROOT)
    (name,if name.contains('.') then name.substring(name.lastIndexOf('.') + 1) else "")
  private def mime(path: String): String = nameAndExtension(path)._2 match
    case "html" | "htm" => "text/html; charset=utf-8"
    case "js" | "mjs" => "application/javascript; charset=utf-8"
    case "css" => "text/css; charset=utf-8"
    case "txt" | "md" | "markdown" | "mmd" | "mermaid" | "dot" | "gv" => "text/plain; charset=utf-8"
    case "json" => "application/json"
    case "svg" => "image/svg+xml"
    case "png" => "image/png"
    case "jpg" | "jpeg" => "image/jpeg"
    case "gif" => "image/gif"
    case "webp" => "image/webp"
    case "avif" => "image/avif"
    case "bmp" => "image/bmp"
    case "ico" => "image/x-icon"
    case "pdf" => "application/pdf"
    case "cast" => "application/x-asciicast"
    case "wasm" => "application/wasm"
    case "mp4" | "m4v" => "video/mp4"
    case "webm" => "video/webm"
    case "mov" => "video/quicktime"
    case "ogv" => "video/ogg"
    case "mp3" => "audio/mpeg"
    case "wav" => "audio/wav"
    case "ogg" | "oga" | "opus" => "audio/ogg"
    case "m4a" => "audio/mp4"
    case "flac" => "audio/flac"
    case "aac" => "audio/aac"
    // Files the text viewer shows are text for a browser as well; nosniff keeps them inert.
    case _ => if viewerKind(path).contains("text") then "text/plain; charset=utf-8" else "application/octet-stream"
  private def encoded(value: String): String = value.split("/",-1).map(v => URLEncoder.encode(v,"UTF-8").replace("+","%20")).mkString("/")
  private def disposition(value: String): String =
    val base = value.split("/").last
    val fallback = base.map(c => if c >= 32 && c < 127 && c != '"' && c != '\\' then c else '_')
    "attachment; filename=\"" + fallback + "\"; filename*=UTF-8''" + encoded(base)
  /** The password header a content request presents for a file; a management request has none. */
  private def filePassword(req: Request[IO],ctx: Context): Option[String] = if ctx.content then header(req,"X-Manure-Password") else None
  /** Serves a file of an artifact the caller has just authorised with what this request presents for a file: its
    * grant, its password header and `identity`. Opening the file authorises again.
    *
    * '''The file is opened before anything is answered''' (owner decision Q355). The route takes two units of work,
    * as it did: the caller's, which authorised `a`, and the open's ([[Artifacts.openContent]]). The head is made
    * when the second has ended and the file is open. So what the open refuses is this route's answer: an artifact
    * that was deleted between the two units is `404 not-found`, a failure of the store in the second is `503` with
    * `Retry-After`, and no head with a `Content-Length` of which nothing arrives is sent. A file that was opened is
    * sent whole, also when its artifact is deleted meanwhile: the open file stays the file it was.
    *
    * An authorisation that the artifact gave the first unit and gives no more (it was made internal, or its external
    * password was rotated, between the two) is the open's refusal like any other, `401` with its code,
    * `grant-required` or `password-required` (owner decision Q379). What leads a refused request on, the unlock
    * page and the exchange of a session for a grant ([[content]], [[contentNavigation]]), belongs to the request's
    * first unit and to nothing after it (Q379, Q383): after a refusal of a later unit, the open's or that of a
    * second authorisation with a password before it, nothing is asked for, no grant is written and no further unit
    * is taken.
    *
    * A path the manifest lacks and a range that is refused (`416`) are answered before the open: neither opens.
    *
    * The open file is owned by [[HeldContent]] from before it is open, and is closed when the body ends, however it
    * ends (read to its end, failed, cut by the request's time, left by a client that went away), when nobody began
    * to read the body within the request's time of the open, and at the service's end ([[end]]). While the body is
    * sent the request holds the open file and nothing else: no unit of work, and no side of the gate.
    */
  private def serveFile(req: Request[IO],ctx: Context,a: Artifact,path: String,attachment: Boolean,identity: Option[Identity]): IO[Response[IO]] =
    IO.defer {
      val id = a.id
      val grant = if ctx.content then presented(req,ctx,id) else None
      val password = filePassword(req,ctx)
      val entry = a.manifest.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("not-found"))
      val range = header(req,"Range")
      val selected = try Right(range.map(UploadRules.range(_,entry.size)).getOrElse((0L,entry.size))) catch case d: DomainError => Left(d)
      selected match
        case Left(_) => IO.pure(envelope(new UUID(0L,0L),CurrentWire.error("invalid-range"),416)
          .putHeaders(raw("Content-Range","bytes */" + entry.size),raw("Accept-Ranges","bytes")))
        case Right((start,end)) =>
          held.open(artifacts.openContent(id,path,grant,password,identity)) { opened =>
            val (_,file) = opened.value
            val blockBytes = file match
              case sized: PayloadExecution.ReadBlock => sized.readBlockBytes.toLong
              case _ => 65536L
            val read = Stream.unfoldChunkEval(start) { offset =>
              if offset >= end then IO.pure(None)
              else IO.blocking {
                val bytes = file.read(offset,math.min(blockBytes,end-offset).toInt)
                Require(bytes.nonEmpty, "unavailable")
                Some((fs2.Chunk.array(bytes),offset+bytes.length))
              }
            }
            var response = Response[IO](if range.nonEmpty then Status.PartialContent else Status.Ok)
              .withBodyStream(opened.body(read).interruptAfter(config.requestTimeout))
              .putHeaders(raw("Content-Length",(end-start).toString),raw("Content-Type",if attachment then "application/octet-stream" else mime(path)),raw("Accept-Ranges","bytes"))
            if range.nonEmpty then response = response.putHeaders(raw("Content-Range",s"bytes $start-${end-1}/${entry.size}"))
            if attachment then response = response.putHeaders(raw("Content-Disposition",disposition(path)))
            response
          }
    }
  private def acceptsViewer(req: Request[IO]): Boolean = header(req,"Accept").exists(acceptsHtml)
  private def acceptsHtml(value: String): Boolean =
    value.split(",").exists { offer =>
      val parts = offer.split(";").map(_.trim.toLowerCase(java.util.Locale.ROOT))
      parts.headOption.contains("text/html") && parts.drop(1).filter(_.startsWith("q=")).forall { q =>
        q.drop(2).toDoubleOption.exists(v => v > 0 && v <= 1)
      }
    }
  /** Display label and preview renderer of a file, by name or extension. `viewer` is the viewer shell's `data-kind`;
    * HTML alone has none and is always served as the page it is. */
  private final case class FileType(label: String,viewer: Option[String])
  private def group(viewer: Option[String],labels: (String,Seq[String])*): Seq[(String,FileType)] =
    labels.flatMap((label,keys) => keys.map(_ -> FileType(label,viewer)))
  private val fileTypes: Map[String,FileType] =
    (group(Some("markdown"),"Markdown" -> Seq("md","markdown")) ++
      group(Some("image"),"PNG image" -> Seq("png"),"JPEG image" -> Seq("jpg","jpeg"),"GIF image" -> Seq("gif"),"WebP image" -> Seq("webp"),
        "AVIF image" -> Seq("avif"),"BMP image" -> Seq("bmp"),"SVG image" -> Seq("svg"),"Icon" -> Seq("ico")) ++
      group(Some("pdf"),"PDF document" -> Seq("pdf")) ++
      group(Some("asciinema"),"Terminal recording" -> Seq("cast")) ++
      group(Some("mermaid"),"Mermaid source" -> Seq("mmd","mermaid")) ++
      group(Some("graphviz"),"Graphviz source" -> Seq("dot","gv")) ++
      group(Some("text"),"Text" -> Seq("txt","text"),"Log" -> Seq("log"),"CSV" -> Seq("csv"),"TSV" -> Seq("tsv"),"JSON" -> Seq("json","json5","jsonc"),
        "JSON lines" -> Seq("jsonl","ndjson"),"Jupyter notebook" -> Seq("ipynb"),"YAML" -> Seq("yaml","yml"),"TOML" -> Seq("toml"),
        "Configuration" -> Seq("ini","cfg","conf","properties","env"),"Lock file" -> Seq("lock"),
        "XML" -> Seq("xml"),"Python" -> Seq("py","pyi"),"JavaScript" -> Seq("js","mjs","cjs"),"TypeScript" -> Seq("ts","tsx"),"JSX" -> Seq("jsx"),
        "Shell script" -> Seq("sh","bash","zsh","fish"),"PowerShell" -> Seq("ps1"),"Batch file" -> Seq("bat","cmd"),"Nix" -> Seq("nix"),
        "Scala" -> Seq("scala","sc","sbt"),"Java" -> Seq("java"),"Kotlin" -> Seq("kt","kts"),"Groovy" -> Seq("groovy","gradle"),"Go" -> Seq("go"),"Rust" -> Seq("rs"),
        "C" -> Seq("c","h"),"C++" -> Seq("cc","cpp","cxx","hh","hpp","hxx"),"C#" -> Seq("cs"),"Swift" -> Seq("swift"),"Dart" -> Seq("dart"),"Zig" -> Seq("zig"),
        "Ruby" -> Seq("rb"),"PHP" -> Seq("php"),"Perl" -> Seq("pl","pm"),"SQL" -> Seq("sql"),"Lua" -> Seq("lua"),"R" -> Seq("r"),"Julia" -> Seq("jl"),
        "Haskell" -> Seq("hs"),"OCaml" -> Seq("ml","mli"),"Elixir" -> Seq("ex","exs"),"Erlang" -> Seq("erl"),"Clojure" -> Seq("clj","cljs"),
        "CSS" -> Seq("css","scss","sass","less"),"Vue" -> Seq("vue"),"Svelte" -> Seq("svelte"),"GraphQL" -> Seq("graphql","gql"),"Diff" -> Seq("diff","patch"),
        "Starlark" -> Seq("bzl","bazel","star"),"CMake" -> Seq("cmake"),"Makefile" -> Seq("mk"),"Terraform" -> Seq("tf","tfvars","hcl"),
        "reStructuredText" -> Seq("rst"),"AsciiDoc" -> Seq("adoc"),"LaTeX" -> Seq("tex"),"Protocol Buffers" -> Seq("proto"),"Thrift" -> Seq("thrift"),
        "Baboon model" -> Seq("baboon")) ++
      group(Some("video"),"MP4 video" -> Seq("mp4","m4v"),"WebM video" -> Seq("webm"),"QuickTime video" -> Seq("mov"),"Ogg video" -> Seq("ogv")) ++
      group(Some("audio"),"MP3 audio" -> Seq("mp3"),"WAV audio" -> Seq("wav"),"Ogg audio" -> Seq("ogg","oga","opus"),"MPEG-4 audio" -> Seq("m4a"),
        "FLAC audio" -> Seq("flac"),"AAC audio" -> Seq("aac")) ++
      group(Some("archive"),"ZIP archive" -> Seq("zip"),"Tar archive" -> Seq("tar"),"Gzip archive" -> Seq("gz","tgz"),
        "Bzip2 archive" -> Seq("bz2"),"XZ archive" -> Seq("xz"),"Zstandard archive" -> Seq("zst"),"7-Zip archive" -> Seq("7z"),
        "Java archive" -> Seq("jar"),"Python wheel" -> Seq("whl")) ++
      group(None,"HTML" -> Seq("html","htm"))).toMap
  /** Text files known by their whole name, compared in lower case. */
  private val fileNames: Map[String,FileType] =
    group(Some("text"),"Makefile" -> Seq("makefile","gnumakefile"),"Dockerfile" -> Seq("dockerfile","containerfile"),
      "Text" -> Seq("license","licence","copying","notice","authors","contributors","readme","changelog","todo"),
      "Groovy" -> Seq("jenkinsfile"),"Ruby" -> Seq("gemfile","rakefile","vagrantfile"),
      "Configuration" -> Seq(".gitignore",".gitattributes",".gitconfig",".dockerignore",".editorconfig",".npmrc",".env"),
      "Shell script" -> Seq(".bashrc",".bash_profile",".profile",".zshrc")).toMap
  /** A type that is not listed is `unknown`: the viewer shows it as text when its content is text, and otherwise
    * offers the download. */
  private def fileType(path: String): FileType =
    val (name,extension) = nameAndExtension(path)
    fileNames.get(name).orElse(fileTypes.get(extension))
      .getOrElse(FileType(if extension.isEmpty then "File" else extension.toUpperCase(java.util.Locale.ROOT) + " file",Some("unknown")))
  private def viewerKind(path: String): Option[String] = fileType(path).viewer
  private val sizeUnits = Vector("KiB","MiB","GiB","TiB")
  private val sizeStep = 1024L
  private def displaySize(bytes: Long): String =
    if bytes < sizeStep then bytes.toString + " B"
    else
      val unit = Iterator.iterate(0)(_ + 1).find(u => u == sizeUnits.size - 1 || bytes.toDouble / math.pow(sizeStep.toDouble,u + 2) < 1).get
      String.format(java.util.Locale.ROOT,"%.1f %s",Double.box(bytes.toDouble / math.pow(sizeStep.toDouble,unit + 1)),sizeUnits(unit))
  private def counted(count: Int,noun: String): String = count.toString + " " + noun + (if count == 1 then "" else "s")
  private def htmlAttribute(value: String): String = value.flatMap {
    case '&' => "&amp;"
    case '<' => "&lt;"
    case '>' => "&gt;"
    case '"' => "&quot;"
    case '\'' => "&#39;"
    case c => c.toString
  }
  private val faviconSvg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 32 32"><rect width="32" height="32" rx="7" fill="#3b2b1c"/><g fill="none" stroke="#f4c078" stroke-width="2.5" stroke-linejoin="round"><path d="m6 10 10-5 10 5v13l-10 5-10-5Z"/><path d="m6 10 10 5 10-5M16 15v13M11 8l10 5v6"/></g></svg>
"""
  private def faviconLink(ctx: Context): String =
    "<link rel=\"icon\" type=\"image/svg+xml\" href=\"" + ctx.mount + "/__manure/viewer/favicon.svg\">"
  private val viewerAssets = Set("viewer.js","graphviz-worker.js","pdf.worker.min.mjs","pdf.renderer.min.mjs","styles.css",
    "asciinema-player.js","asciinema-player.css","markdown-pdf-worker.js")
  /** The script for the pages of an editable artifact: a file of the viewer directory, served to whoever reads the
    * artifact at `<mount>/__manure/editable.js`, an address a page names relative to itself. */
  private val editableScript = "editable.js"
  private def viewerBytes(name: String): IO[Array[Byte]] = IO.blocking {
    val root = config.viewerDir.getOrElse(throw DomainError("not-found"))
    Require(name == "index.html" || name == editableScript || viewerAssets(name), "not-found")
    val file = root.resolve(name)
    Require(Files.isRegularFile(file) && Files.size(file) <= 16777216L, "not-found")
    // Bound the read too: a concurrently replaced asset cannot bypass the cap.
    val input = Files.newInputStream(file)
    try
      val bytes = input.readNBytes(16777217)
      Require(bytes.length <= 16777216, "not-found")
      bytes
    finally input.close()
  }
  /** Viewer CSP; also used by directory listings that render a README with the viewer bundle. */
  private val viewerPolicy = "default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self' 'unsafe-inline'; img-src 'self' blob: data:; media-src 'self'; font-src 'self'; worker-src 'self'; connect-src 'self' blob:; object-src 'none'; frame-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'"
  /** The content shell: page chrome and the shared design system of Manure's content-origin pages (viewer, listing,
    * unlock), served from unlock_shell_dir under the reserved prefix, independently of the dashboard and the viewer.
    * Without a shell directory these pages are the built-in unstyled versions, like the built-in unlock form. */
  private val contentShell = Set("chrome.js","content.css") ++ dashboardUiAssets
  private def shellBase(ctx: Context): String = ctx.mount + "/__manure/shell"
  /** Listing CSP: only the content shell under the reserved prefix, never artifact content of the same origin. */
  private def listingPolicy(ctx: Context): String =
    val reserved = ctx.contentOrigin + ctx.mount + "/__manure/"
    val shell = if config.unlockShellDir.isEmpty then "" else
      "script-src " + reserved + "shell/; style-src " + reserved + "shell/; font-src " + reserved + "shell/ui/fonts/; "
    "default-src 'none'; " + shell + "img-src " + reserved + "viewer/favicon.svg; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'"
  /** The template's content-shell links; dropped when there is no shell directory to serve them. */
  private val shellLinks = "(?s)<!--manure-shell-->.*?<!--/manure-shell-->".r
  private def viewerShell(ctx: Context,a: Artifact,path: String): IO[Response[IO]] =
    val kind = viewerKind(path).getOrElse(throw DomainError("not-found"))
    val entry = a.manifest.find(e => !e.directory && e.path == path).getOrElse(throw DomainError("not-found"))
    viewerBytes("index.html").map { bytes =>
      val values = Map("__MANURE_ASSET_BASE__" -> (ctx.mount + "/__manure/viewer"),"__MANURE_SHELL_BASE__" -> shellBase(ctx),
        "__MANURE_ROOT_URL__" -> (ctx.mount + "/"),"__MANURE_ARTIFACT_NAME__" -> a.name,
        "__MANURE_CREATED_AT__" -> a.createdAt,"__MANURE_PATH__" -> path,"__MANURE_RAW_URL__" -> (ctx.mount + "/__manure/raw/" + encoded(path)),
        "__MANURE_DOWNLOAD_URL__" -> (ctx.mount + "/__manure/files/" + encoded(path) + "/content"),"__MANURE_KIND__" -> kind,
        "__MANURE_SIZE__" -> displaySize(entry.size),"__MANURE_TYPE__" -> fileType(path).label)
      // A single pass prevents filenames containing placeholder text from being re-expanded.
      val template = Exact.string(bytes)
      val shell = if config.unlockShellDir.nonEmpty then template else shellLinks.replaceAllIn(template,"")
      val html = "__MANURE_(?:ASSET_BASE|SHELL_BASE|ROOT_URL|ARTIFACT_NAME|CREATED_AT|PATH|RAW_URL|DOWNLOAD_URL|KIND|SIZE|TYPE)__".r.replaceAllIn(shell,
        m => java.util.regex.Matcher.quoteReplacement(htmlAttribute(values(m.matched))))
      Response[IO](Status.Ok).withEntity(html).putHeaders(raw("Content-Type","text/html; charset=utf-8"),raw("Content-Security-Policy",viewerPolicy))
    }
  private def icon(name: String,classes: String): String =
    "<span class=\"icon" + classes + "\" data-icon=\"" + name + "\" aria-hidden=\"true\"></span>"
  private val themeMenu =
    "<div class=\"anchor\" data-theme-control hidden><button class=\"btn btn-ghost btn-icon\" type=\"button\" aria-label=\"Theme\" aria-haspopup=\"menu\" aria-expanded=\"false\">" +
      icon("sun","") + "</button><div class=\"menu\" role=\"menu\" aria-label=\"Theme\" hidden>" +
      Vector("system" -> ("monitor","System"),"light" -> ("sun","Light"),"dark" -> ("moon","Dark")).map { case (value,(glyph,label)) =>
        "<button class=\"menu-item\" type=\"button\" role=\"menuitemradio\" aria-checked=\"false\" data-theme-set=\"" + value + "\">" + icon(glyph,"") + label + "</button>"
      }.mkString + "</div></div>"
  private val cliDestination = "[^A-Za-z0-9._-]+".r
  /** Manifest-only immediate children: no filesystem traversal and no hidden recursive listing. */
  private def directoryPage(ctx: Context,a: Artifact,path: String): IO[Response[IO]] =
    val prefix = if path.isEmpty then "" else path + "/"
    val children = a.manifest.filter(_.path.startsWith(prefix)).flatMap { entry =>
      val rest = entry.path.stripPrefix(prefix)
      if rest.isEmpty then None
      else Some((rest.takeWhile(_ != '/'),entry.directory || rest.contains('/')))
    }.groupMapReduce(_._1)(_._2)(_ || _).toVector.sortBy((name,dir) => (if dir then 0 else 1,name))
    def filesUnder(directory: String): Vector[ManifestEntry] = a.manifest.filter(e => !e.directory && e.path.startsWith(directory))
    def directoryUrl(directory: String): String = ctx.mount + "/" + (if directory.isEmpty then "" else encoded(directory) + "/")
    def text(value: String): String = htmlAttribute(value)
    def link(url: String,label: String,attributes: String): String = "<a href=\"" + text(url) + "\"" + attributes + ">" + label + "</a>"
    val segments = if path.isEmpty then Vector.empty else path.split("/").toVector
    val crumbs = (if segments.isEmpty then "<span class=\"crumb-here\" aria-current=\"page\">" + text(a.name) + "</span>"
      else link(directoryUrl(""),text(a.name),"")) + "<span class=\"crumb-sep\">/</span>" +
      segments.zipWithIndex.map { (segment,index) =>
        (if index == segments.size - 1 then "<span class=\"crumb-here\" aria-current=\"page\">" + text(segment) + "</span>"
          else link(directoryUrl(segments.take(index + 1).mkString("/")),text(segment),"")) + "<span class=\"crumb-sep\">/</span>"
      }.mkString
    def row(entry: String,name: String,nameAttributes: String,href: String,kind: String,size: String,action: String): String =
      "<tr data-entry=\"" + entry + "\"><td><div class=\"path-cell" + (if entry == "folder" then " is-dir" else "") + "\">" +
        icon(if entry == "parent" then "arrow-up" else entry,"") + link(href,name,nameAttributes) +
        (if entry == "parent" then "<span class=\"xs muted\">Parent directory</span>" else "") + "</div></td><td class=\"col-v-type hide-sm muted\">" + kind +
        "</td><td class=\"col-v-size col-num\">" + size + "</td><td class=\"col-v-dl col-actions\">" + action + "</td></tr>"
    def open(href: String,label: String): String =
      link(href,"Open" + icon("chevron-right"," icon-sm")," class=\"btn btn-sm btn-ghost\" aria-label=\"" + text(label) + "\"")
    val parent = if path.isEmpty then "" else
      val up = directoryUrl(segments.dropRight(1).mkString("/"))
      row("parent","..", " aria-label=\"Parent directory\"",up,"","",open(up,"Open parent directory"))
    val rows = children.map { (name,dir) =>
      val full = prefix + name
      if dir then
        val inside = filesUnder(full + "/")
        row("folder",text(name + "/"),"",directoryUrl(full),"Folder · " + (if inside.isEmpty then "empty" else counted(inside.size,"file")),
          if inside.isEmpty then "—" else displaySize(inside.map(_.size).sum),open(directoryUrl(full),"Open " + name + "/"))
      else
        val href = if config.viewerDir.nonEmpty && viewerKind(full).nonEmpty then ctx.mount + "/__manure/view/" + encoded(full)
          else ctx.mount + "/" + encoded(full)
        val size = a.manifest.find(e => !e.directory && e.path == full).map(e => displaySize(e.size)).getOrElse("")
        row("file",text(name),"",href,text(fileType(full).label),size,link(ctx.mount + "/__manure/files/" + encoded(full) + "/content",
          icon("download"," icon-sm") + "Download"," class=\"btn btn-sm btn-ghost\" download aria-label=\"" + text("Download " + name) + "\""))
    }.mkString
    val table = "<div class=\"card\"><table class=\"table table-inset table-static listing-table\" aria-label=\"Directory contents\"><thead><tr>" +
      "<th scope=\"col\">Name</th><th scope=\"col\" class=\"col-v-type hide-sm\">Type</th><th scope=\"col\" class=\"col-v-size col-num\">Size</th>" +
      "<th scope=\"col\" class=\"col-v-dl col-actions\"><span class=\"sr-only\">Actions</span></th></tr></thead><tbody>" + parent + rows + "</tbody></table></div>"
    val empty = if children.nonEmpty then "" else
      "<div class=\"empty\">" + icon("folder","") + "<h2>Empty directory</h2><p>This folder contains no files.</p></div>"
    val readme = a.manifest.filter(e => !e.directory && e.path.startsWith(prefix)).map(_.path.stripPrefix(prefix))
      .filter(name => !name.contains('/') && name.equalsIgnoreCase("readme.md"))
      .sortBy(name => (if name == "README.md" then 0 else if name == "readme.md" then 1 else 2,name))
      .headOption.map(prefix + _).filter(_ => config.viewerDir.nonEmpty)
    val readmeSection = readme.fold("") { file =>
      val size = a.manifest.find(e => !e.directory && e.path == file).map(_.size).getOrElse(0L)
      "<div class=\"section-head\"><h2>" + icon("file","") + text(file.stripPrefix(prefix)) + "</h2><span class=\"xs muted hide-sm\">" + displaySize(size) +
        " · rendered from this directory</span>" + link(ctx.mount + "/__manure/view/" + encoded(file),"Open file" + icon("chevron-right"," icon-sm"),
          " class=\"btn btn-sm btn-ghost\"") + "</div><p id=\"status\" class=\"viewer-status\" role=\"status\" aria-live=\"polite\">Loading preview…</p>" +
        "<section id=\"content\" class=\"readme\" aria-label=\"README preview\"></section>"
    }
    val readmeMeta = readme.fold("") { file =>
      "<meta id=\"manure-viewer\" data-embed=\"readme\" data-kind=\"markdown\" data-path=\"" + text(file) + "\" data-raw-url=\"" +
        text(ctx.mount + "/__manure/raw/" + encoded(file)) + "\" data-download-url=\"" + text(ctx.mount + "/__manure/files/" + encoded(file) + "/content") + "\">"
    }
    val directFiles = children.count(!_._2)
    val destination = cliDestination.replaceAllIn(a.name,"-").stripPrefix("-").stripSuffix("-")
    val command = "manure fetch " + url(ctx,a.id) + " ./" + (if destination.isEmpty then "artifact" else destination) +
      (if a.visibility == Visibility.External then " --password-file ./password.txt" else "")
    val shell = shellBase(ctx)
    val head = (if config.unlockShellDir.isEmpty then "" else
      "<script src=\"" + shell + "/ui/theme-init.js\"></script><link rel=\"stylesheet\" href=\"" + shell + "/ui/tokens.css\"><link rel=\"stylesheet\" href=\"" +
        shell + "/ui/components.css\"><link rel=\"stylesheet\" href=\"" + shell + "/content.css\"><script type=\"module\" src=\"" + shell + "/chrome.js\"></script>") +
      (if readme.isEmpty then "" else "<link rel=\"stylesheet\" href=\"" + ctx.mount + "/__manure/viewer/styles.css\"><script type=\"module\" src=\"" +
        ctx.mount + "/__manure/viewer/viewer.js\"></script>")
    val html = "<!doctype html><html lang=\"en\" data-app=\"manure\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
      readmeMeta + "<title>" + text((if path.isEmpty then a.name else segments.last) + "/") + " · Manure</title>" + faviconLink(ctx) + head + "</head><body data-viewer data-page=\"directory\"><a class=\"skip-link\" href=\"#main\">Skip to content</a>" +
      "<header class=\"masthead viewer-bar\">" + link(directoryUrl(""),"<span class=\"brand-mark\">" + icon("box","") + "</span><span class=\"brand-name\">manure</span><small>viewer</small>",
        " class=\"brand\" aria-label=\"Artifact root\"") + "<span class=\"vr\"></span><nav class=\"crumbs crumbs-mono\" aria-label=\"Path\">" + crumbs +
      "</nav><div class=\"masthead-end\"><details class=\"anchor cli-fetch\"><summary class=\"btn\" aria-label=\"Download all (CLI)\">" + icon("terminal","") +
      "<span class=\"hide-sm\">Download all (CLI)…</span></summary><div class=\"popover\"><div class=\"stack-sm\"><strong>Download the whole artifact</strong>" +
      "<p class=\"xs muted\">The browser downloads single files. The CLI fetches every file and verifies its checksum.</p><div class=\"code-block\" id=\"cli-command\">" +
      text(command) + "</div><div><button class=\"btn btn-sm\" type=\"button\" data-copy-from=\"cli-command\" data-copied=\"Command copied\" hidden>" + icon("copy"," icon-sm") +
      "Copy command</button></div></div></div></details>" + themeMenu + "</div></header><div class=\"viewer-meta\"><span>" +
      counted(children.size - directFiles,"folder") + " · " + counted(directFiles,"file") + " · " + displaySize(filesUnder(prefix).map(_.size).sum) +
      " · uploaded <time class=\"uploaded-at\" data-local datetime=\"" + text(a.createdAt) + "\" title=\"" + text(a.createdAt) + "\">" + text(a.createdAt) + "</time></span></div>" +
      "<main id=\"main\" class=\"viewer-wide\">" + (if parent.nonEmpty || rows.nonEmpty then table else "") + empty + readmeSection +
      "</main><div class=\"toasts\" role=\"status\" aria-live=\"polite\" id=\"toasts\"></div></body></html>"
    IO.pure(Response[IO](Status.Ok).withEntity(html).putHeaders(raw("Content-Type","text/html; charset=utf-8"),
      raw("Content-Security-Policy",if readme.nonEmpty then viewerPolicy else listingPolicy(ctx))))
  private def form(req: Request[IO]): IO[Map[String,String]] =
    IO(Require(header(req,"Content-Type").exists(_.split(";",2)(0).trim == "application/x-www-form-urlencoded"), "bad-envelope")) *>
      body(req,config.limits.maxRequestBodyBytes).map { bytes =>
        try Exact.string(bytes).split("&",-1).filter(_.nonEmpty).foldLeft(Map.empty[String,String]) { (out,pair) =>
          val parts = pair.split("=",2)
          val key = URLDecoder.decode(parts(0),"UTF-8")
          Require(!out.contains(key), "bad-envelope")
          out.updated(key,URLDecoder.decode(if parts.length == 2 then parts(1) else "","UTF-8"))
        }
        catch case _: IllegalArgumentException | _: java.nio.charset.CharacterCodingException => throw DomainError("bad-envelope")
      }
  /** A path inside an artifact in its canonical form, without the mount: a page's path, or a viewer's. What is no
    * such path is `invalid-path`. */
  private def continuationOf(local: String): String =
    val viewerPrefix = if local.startsWith("/__manure/view/") then "/__manure/view" else ""
    val (file,trailing) = decoded(local.stripPrefix(viewerPrefix))
    viewerPrefix + "/" + encoded(file) + (if file.nonEmpty && trailing then "/" else "")
  /** The longest path and query of the dashboard's open address that an artifact's host sends a browser to: a longer
    * request line is one that a proxy in front of the API origin may refuse. */
  private val openAddressMax = 2048
  /** The answer of the continuation route to a browser that presented no grant: nothing follows it by itself. */
  private def ungrantedPage(ctx: Context,continuation: String): Response[IO] =
    Response[IO](Status.Unauthorized).withEntity(
      "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>Manure · Internal artifact</title>" + faviconLink(ctx) +
        "</head><body><main><p>This browser presented no grant for this artifact. It may be refusing this host's cookies.</p><a href=\"" +
        htmlAttribute(ctx.mount + continuation) + "\">Open again</a></main></body></html>")
      .putHeaders(raw("Content-Type","text/html; charset=utf-8"),
        raw("Content-Security-Policy","default-src 'none'; img-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'"))
  private def unlockPage(ctx: Context,status: Status = Status.Ok): IO[Response[IO]] = config.unlockShellDir match
    case Some(_) => asset(config.unlockShellDir,"index.html",ctx,false).map(_.withStatus(status))
    case None =>
      val warning = if config.contentMode == "path" then "<span id=\"path-mode-warning\" role=\"img\" title=\"Low-security path hosting: artifacts share the dashboard/API origin. Trusted content only.\">ⓘ</span>" else ""
      val html = "<!doctype html><html><head><meta charset=\"utf-8\"><title>manure — password required</title>" + faviconLink(ctx) + "</head><body>" + warning +
        "<h1>password required</h1><form method=\"post\" action=\"" + ctx.mount + "/__manure/unlock\">" +
        "<label>External password<input type=\"password\" name=\"password\" autocomplete=\"off\" required></label><button type=\"submit\">unlock</button></form></body></html>"
      IO.pure(Response[IO](status).withEntity(html).putHeaders(raw("Content-Type","text/html; charset=utf-8"),raw("Referrer-Policy","strict-origin")))
  private final class ContentHead(req: Request[IO],ctx: Context,val id: String) extends Head(req,ctx) with ContentInput[CheckedIO]:
    val path = req.uri.path.renderString.stripPrefix(ctx.mount)
    def contentOrigin: String = ctx.contentOrigin
    def grant: CheckedIO[DomainError,Option[String]] = input(IO(presented(req,ctx,id)))
    def password: CheckedIO[DomainError,Option[String]] = input(IO(filePassword(req,ctx)))
    private def local: String = continuationOf(if path.isEmpty then "/" else path)
    def continuation: CheckedIO[DomainError,String] = input(IO(ctx.mount + local))
    def openAddress: CheckedIO[DomainError,Option[String]] = input(IO {
      val address = "/?open=" + id + "&next=" + URLEncoder.encode(local,"UTF-8")
      Option.when(address.length <= openAddressMax)(ctx.origin.value + address)
    })
  private def contentCommand(r: ContentHead,ctx: Context,command: wire.ContentCommand,requestId: UUID): IO[Response[IO]] =
    run(contents.command(r,command)).map {
      case ContentAnswer.Result(result) => envelope(requestId,result)
      case ContentAnswer.SetGrant(grant) => envelope(requestId,wire.Result.Ok())
        .putHeaders(raw("Set-Cookie",contentCookie(ctx,r.id,grant.value,grant.expiry,false)))
      case ContentAnswer.ClearGrant => envelope(requestId,wire.Result.Ok()).putHeaders(raw("Set-Cookie",contentCookie(ctx,r.id,"",0,true)))
    }
  /** `first`: what a document navigation's authorisation found before this is entered, if one was made. */
  private def content(req: Request[IO],ctx: Context,r: ContentHead,first: First): IO[Response[IO]] =
    val path = r.path
    if req.method == Method.GET && ctx.mount.nonEmpty && path.isEmpty then
      IO.pure(Response[IO](Status.SeeOther).putHeaders(raw("Location",ctx.mount + "/")))
    else if path.startsWith("/api/") then IO.raiseError(DomainError("not-found"))
    else if req.method == Method.POST && path == "/__manure/current" then
      negotiated(req,structuredBody = true) {
        readEnvelope(req,wire.ContentEnvelope.codecUeba).flatMap(e => correlated(e.requestId,e.apiVersion)(contentCommand(r,ctx,e.command,e.requestId)))
      }
    else if req.method == Method.POST && Set("/__manure/unlock","/__manure/grant","/__manure/logout")(path) then
      form(req).flatMap { fields =>
        // Where the redemption leads: validated before the grant is used.
        val landing = fields.get("next").filter(_ => path == "/__manure/grant").fold("/")("/__manure/continue" + continuationOf(_))
        val command = path match
          case "/__manure/unlock" => wire.ContentCommand.Unlock(fields.getOrElse("password",""))
          case "/__manure/grant" => wire.ContentCommand.RedeemGrant(fields.getOrElse("grant",""))
          case _ => wire.ContentCommand.Logout()
        contentCommand(r,ctx,command,new UUID(0L,0L)).map { response =>
          response.withStatus(Status.SeeOther).withBodyStream(Stream.empty).removeHeader(CIString("Content-Type"))
            .putHeaders(raw("Content-Length","0"),raw("Location",ctx.mount + landing))
        }.handleErrorWith {
          case e: DomainError if path == "/__manure/unlock" && Set("password-invalid","rate-limited")(e.code) =>
            unlockPage(ctx,if e.code == "password-invalid" then Status.Unauthorized else Status.TooManyRequests)
          case error => IO.raiseError(error)
        }
      }
    else if req.method == Method.GET && (path == "/__manure/continue" || path.startsWith("/__manure/continue/")) then
      val continuation = continuationOf(path.stripPrefix("/__manure/continue"))
      run(contents.continued(r)).map { granted =>
        if granted then Response[IO](Status.SeeOther).putHeaders(raw("Location",ctx.mount + continuation),raw("Content-Length","0"))
        else ungrantedPage(ctx,continuation)
      }
    else if req.method == Method.GET && path == "/__manure/viewer/favicon.svg" then
      IO.pure(Response[IO](Status.Ok).withEntity(faviconSvg).putHeaders(raw("Content-Type","image/svg+xml")))
    else if req.method == Method.GET && path.startsWith("/__manure/shell/") then
      // Public like the favicon: the locked unlock page needs it, and it carries no artifact data.
      val name = path.stripPrefix("/__manure/shell/")
      IO(Require(contentShell(name), "not-found")) *> asset(config.unlockShellDir,name,ctx,false)
    else if req.method == Method.GET && path.startsWith("/__manure/viewer/") then
      run(contents.authorise(r)).flatMap { _ =>
        val name = path.stripPrefix("/__manure/viewer/")
        Require(viewerAssets(name), "not-found")
        viewerBytes(name).map(bytes => Response[IO](Status.Ok).withEntity(bytes).putHeaders(raw("Content-Type",mime(name))))
      }
    else if req.method == Method.GET && path == "/__manure/" + editableScript then
      run(contents.authorise(r)) *>
        viewerBytes(editableScript).map(bytes => Response[IO](Status.Ok).withEntity(bytes).putHeaders(raw("Content-Type",mime(editableScript))))
    else if req.method == Method.GET && path.startsWith("/__manure/raw/") then
      val (file,trailing) = decoded("/" + path.stripPrefix("/__manure/raw/"))
      Require(!trailing, "not-found")
      run(contents.authorise(r)).flatMap(serveFile(req,ctx,_,file,false,None))
    else if req.method == Method.GET && path.startsWith("/__manure/view/") then
      val (file,trailing) = decoded("/" + path.stripPrefix("/__manure/view/"))
      run(contents.viewer(r,first)).flatMap { a =>
        Require(!trailing && a.manifest.exists(e => !e.directory && e.path == file) && viewerKind(file).nonEmpty, "not-found")
        if header(req,"Range").nonEmpty || config.viewerDir.isEmpty then serveFile(req,ctx,a,file,false,None)
        else viewerShell(ctx,a,file)
      }
    else if req.method == Method.GET && path.startsWith("/__manure/files/") && path.endsWith("/content") then
      val (file,_) = decoded("/" + path.stripPrefix("/__manure/files/").stripSuffix("/content"))
      run(contents.authorise(r)).flatMap(serveFile(req,ctx,_,file,true,None))
    else if req.method == Method.GET && path == "/__manure/password" then
      run(contents.passwordPage(r.id)).flatMap(_ => unlockPage(ctx))
    else if req.method == Method.GET && !path.startsWith("/__manure/") then
      val (file,trailing) = decoded(if path.isEmpty then "/" else path)
      run(contents.entry(r,first,file,trailing)).flatMap {
        case ContentEntry.Unlock => unlockPage(ctx)
        case ContentEntry.UnlockAsset => asset(config.unlockShellDir,file,ctx,false)
        case ContentEntry.Redirect => IO.pure(Response[IO](Status.SeeOther).putHeaders(raw("Location",ctx.mount + "/" + encoded(file) + "/")))
        case ContentEntry.Directory(a) => directoryPage(ctx,a,file)
        case ContentEntry.File(a,target) =>
          val negotiates = file.isEmpty && a.kind == ArtifactKind.File && viewerKind(target).nonEmpty && config.viewerDir.nonEmpty
          val response = if negotiates && header(req,"Range").isEmpty && acceptsViewer(req) then viewerShell(ctx,a,target)
            else run(contents.file(r,a)).flatMap(serveFile(req,ctx,_,target,false,None))
          response.map(answer => if negotiates then answer.putHeaders(raw("Vary","Accept")) else answer)
      }
    else IO.raiseError(DomainError("not-found"))
  /** Path hosting shares the management host by explicit low-security opt-in.
    * Exchange a human browser session only for document navigation, never let
    * management credentials authorize raw bytes or content API requests. The
    * resulting grant retains ordinary credential binding/revocation checks.
    * Subdomain content deliberately cannot see the host-only session cookie.
    */
  private def contentNavigation(req: Request[IO],ctx: Context,id: String): IO[Response[IO]] =
    val r = new ContentHead(req,ctx,id)
    val document = req.method == Method.GET && header(req,"Sec-Fetch-Mode").contains("navigate") &&
      header(req,"Sec-Fetch-Dest").contains("document")
    val target = !r.path.startsWith("/api/") && (!r.path.startsWith("/__manure/") || r.path.startsWith("/__manure/view/"))
    run(contents.navigate(r,document && target)).flatMap {
      case Navigation.Serve(first) => content(req,ctx,r,first)
      case Navigation.Continue(location) =>
        // Strict cookies are withheld on cross-site links. An inert local
        // document establishes the site before one browser-initiated retry.
        // The marker is not authority; no cookie still means no grant.
        val continued = req.uri.query.multiParams.contains("manure-continue")
        val next = location + "?manure-continue=1"
        val refresh = if continued then "" else "<meta http-equiv=\"refresh\" content=\"0;url=" + htmlAttribute(next) + "\">"
        val message = if continued then "Sign in to open this internal artifact." else "Continuing to internal artifact…"
        val link = if continued then "/#/artifact/" + id else next
        IO.pure(Response[IO](if continued then Status.Unauthorized else Status.Ok).withEntity(
          "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>Manure · Internal artifact</title>" + faviconLink(ctx) + refresh +
            "</head><body><main><p>" + message + "</p><a href=\"" + htmlAttribute(link) + "\">" +
            (if continued then "Sign in on dashboard" else "Continue") + "</a></main></body></html>")
          .putHeaders(raw("Content-Type","text/html; charset=utf-8"),raw("Referrer-Policy","no-referrer"),
            raw("Content-Security-Policy","default-src 'none'; img-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'")))
      case Navigation.Dashboard(location) =>
        IO.pure(Response[IO](Status.SeeOther).putHeaders(raw("Location",location),raw("Content-Length","0")))
      case Navigation.Redirect(location,grant,session) =>
        val response = Response[IO](Status.SeeOther).putHeaders(raw("Location",location),raw("Content-Length","0"),
          raw("Set-Cookie",contentCookie(ctx,id,grant.value,grant.expiry,false)))
        IO.pure(response.withHeaders(Headers(response.headers.headers :+ raw("Set-Cookie",sessionCookie(ctx,session.value,false)))))
    }
  /** An address of path hosting that selected no artifact ([[context]]), so asked of a management host while every
    * artifact has a host of its own: its id, and the rest of the request's target as it came. No credential is read
    * and no artifact looked up for it. */
  private def movedView(req: Request[IO]): Option[(String,String)] =
    val path = req.uri.path.renderString
    Option.when(req.method == Method.GET)(path.split("/",4).toVector).collect {
      case Vector("","view",id,_*) if id.matches("[0-9a-f]{32}") =>
        val rest = path.drop(("/view/" + id).length)
        val query = req.uri.query.renderString
        (id,(if rest.isEmpty then "/" else rest) + (if query.isEmpty then "" else "?" + query))
    }
  /** Select the response type only after the last credential check or failure. Before host classification, the
    * path identifies the plane; on a content host neither plane exists, even for an address that starts `/api/`. */
  private def deliver(req: Request[IO],content: Boolean,answer: Either[Throwable,Response[IO]]): IO[Response[IO]] =
    val accounts = !content && accountPath(req)
    val readings = !content && modelsPath(req)
    def refused(error: Throwable) = if accounts then accountFailure(error) else failure(new UUID(0L,0L),error,model = readings)
    val response = answer.fold(refused,identity)
    val sent = if (!accounts && !readings) || response.status == Status.NotAcceptable || response.status == Status.UnsupportedMediaType then IO.pure(response)
      else
        def encode(reply: Response[IO]) = if accounts then AccountHttp.deliver(req,planeAnswer(reply)) else ModelsHttp.deliver(req,reply)
        IO(encode(response)).handleErrorWith { _ => IO {
          System.err.println("manure internal invariant violation: " + (if accounts then "account" else "models") + " response encoding failed")
          encode(refused(DomainError("unavailable")).withStatus(Status.InternalServerError).removeHeader(CIString("Retry-After")))
        }}
    sent.map { reply =>
      // Browsers download unknown binary types even on 4xx responses. Only replace the error
      // representation of a page load; never reflect a request value in a document.
      val navigation = reply.status.code >= 400 && reply.headers.get(CIString("Content-Type")).exists(_.head.value == Ueba.MediaType) &&
        req.headers.get(CIString("Sec-Fetch-Mode")).exists(_.head.value == "navigate") &&
        req.headers.get(CIString("Sec-Fetch-Dest")).exists(_.head.value == "document") &&
        req.headers.get(CIString("Accept")).exists(values => values.tail.isEmpty && acceptsHtml(values.head.value))
      val rendered = if navigation then reply.removeHeader(CIString("Content-Type")).withEntity(reply.status.reason) else reply
      secure(rendered,content)
    }
  /** The same response-stream counter as MaxActiveRequests, but the overload reply depends on the plane. */
  private[manure] def admitted: IO[HttpApp[IO]] =
    org.http4s.server.middleware.ConcurrentRequests.app[IO](_ => IO.unit,_ => IO.unit).map { count =>
      count(Kleisli(r => handle(r.req,r.context)))
    }
  val app: HttpApp[IO] = org.http4s.HttpApp[IO](req => handle(req,1L))
  private def handle(req: Request[IO],active: Long): IO[Response[IO]] =
    // Rejection has no credential/body effects and cannot retain a keep-alive slot.
    if active > config.maxConnections then deliver(req,false,Left(DomainError("unavailable"))).map(_.putHeaders(raw("Connection","close")))
    else IO(context(req)).attempt.flatMap {
      case Left(error) => deliver(req,false,Left(error))
      case Right(ctx) =>
        // A browser puts the header field `Service-Worker` on every request for the script of a service worker, when a
        // page registers one and at each check for an update, and a page cannot take it off. A request that carries
        // the field is refused, on every host and path and before a route is chosen, so the service serves no worker:
        // a page of an artifact could otherwise install one, which then answers in the service's place at that
        // artifact's address (CONTRACT §7.3; what remains, §5.6).
        val forWorker = req.headers.headers.exists(_.name == CIString("Service-Worker"))
        val action = if forWorker then IO.raiseError(DomainError("forbidden")) else IO.defer(ctx.contentId match
          case Some(id) => contentNavigation(req,ctx,id)
          case None => movedView(req) match
            case Some((id,rest)) => IO.pure(Response[IO](Status.PermanentRedirect).putHeaders(
              raw("Location",config.contentUrl(id,ctx.origin) + rest),raw("Content-Length","0")))
            case None =>
              if accountPath(req) then account(req,ctx)
              else if modelsPath(req) then
                if !UebaHttp.accepts(req) then IO.pure(UebaHttp.notAcceptable)
                else if models.available then modelsRequest(req,ctx) else IO.raiseError(DomainError("not-found"))
              else api(req,ctx))
        action.timeoutTo(config.requestTimeout,IO.raiseError(DomainError("unavailable"))).attempt.flatMap(deliver(req,ctx.content,_))
    }
