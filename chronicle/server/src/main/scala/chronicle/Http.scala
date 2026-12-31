package chronicle
import chronicle.api.*
import cats.effect.{IO,Ref,Deferred,Resource}
import cats.effect.std.Queue
import cats.syntax.all.*
import fs2.{Stream,Pipe}
import org.http4s.*
import org.http4s.dsl.io.*
import org.http4s.server.websocket.WebSocketBuilder2
import org.http4s.websocket.WebSocketFrame
import org.typelevel.ci.CIString
import java.util.UUID
import ponygirls.auth.{AccountJson,AccountFailure,PersistentCookie,AccountEvent,AccountRejection,AccountReply,AccountRequest,ClientAddress,IndexingAccountEndpoint,ImperativeAccountApi}
import ponygirls.auth.boundary.{CallbackQuery,FlowCookie}
import ponygirls.auth.http4s.{AccountHttp,AccountReplies}
import ponygirls.auth.sso.{SignInDispatch,SignInReturn,SignInStart}
import ponygirls.runtime.{CheckedIO,UebaHttp}
import baboon.runtime.shared.BaboonBinCodec
import scodec.bits.ByteVector
import ponygirls.retrieval.{ModelsHttp,ModelsPlane,ModelsPlaneSettings}
import java.nio.file.{Files,Path}
import scala.concurrent.duration.*

final class Http(config: Config,auth: Auth,app: Application,archive: SessionArchive,mcp: Mcp,logger: logstage.IzLogger,webRoot: Http.WebRoot,protocol: VersionedWire,rpc: BrowserRpc,controls: BrowserControlAdmission,liveness: Http.SocketLiveness,snapshots: SnapshotAdmission,uploads: UploadStore,raw: RawStream,record: OperationRecord,models: ModelsMount) {
  private[chronicle] val socketQueueCapacity = 32
  private val retryableCloseCode = 1013
  private val normalCloseCode = 1000
  private def header(r: Request[IO],key: String): Option[String] = r.headers.get(CIString(key)).map(_.head.value)
  private def origin(r: Request[IO],required: Boolean): Unit = Check(header(r,"Origin").contains(config.allowedOrigin) || (!required && header(r,"Origin").isEmpty),"forbidden","Origin not allowed")
  private def cookie(r: Request[IO]): String = r.cookies.find(_.name==config.sessionCookieName).map(_.content).getOrElse("")
  private def bearer(r: Request[IO]): Identity = { Check(cookie(r).isEmpty,"forbidden","cookie and bearer transports are separate"); val value = header(r,"Authorization").getOrElse(""); Check(value.startsWith("Bearer "),"unauthorized","bearer credential required"); auth.bearer(value.substring(7)) }
  private def noUrlSecrets(r: Request[IO]): Unit = Check(r.uri.query.isEmpty,"invalid","query parameters are not supported")
  private def boundedBody(r: Request[IO],maximum: Int): IO[String] = boundedBytes(r,maximum).map(bytes => new String(bytes,java.nio.charset.StandardCharsets.UTF_8))
  private def boundedBytes(r: Request[IO],maximum: Int): IO[Array[Byte]] = {
    Check(r.contentLength.forall(_<=maximum),"too-large","request body too large")
    r.body.take(maximum.toLong+1).compile.to(Array).timeout(30.seconds).map { bytes => Check(bytes.length<=maximum,"too-large","request body too large"); bytes }
  }
  private def json(status: Status,j: io.circe.Json): Response[IO] = Response[IO](status).withEntity(j.noSpaces).putHeaders(Header.Raw(CIString("Content-Type"),"application/json"),Header.Raw(CIString("Cache-Control"),"no-store"))
  private def sessionCookie(secret: String,maxAge: Long): ResponseCookie = ResponseCookie(config.sessionCookieName,secret,path=Some("/"),maxAge=Some(maxAge),secure=config.secureCookies,httpOnly=true,sameSite=Some(SameSite.Strict))
  private type Refusal = (Status,Failure) => Response[IO]
  private def binaryFailure(status: Status,value: Failure): Response[IO] = UebaHttp.response(status,Failure.codecUeba,value)
  private def jsonFailure(status: Status,value: Failure): Response[IO] = json(status,Wire.encode(Failure.codecJson,value))
  private def modelsFailure(status: Status,value: Failure): Response[IO] = UebaHttp.projected(status,Wire.encode(Failure.codecJson,value))
  private def statusOf(code: String): Status = code match { case "unauthorized" | "totp-required" => Status.Unauthorized; case "forbidden" | "pending-approval" => Status.Forbidden; case "not-found" => Status.NotFound; case "conflict" | "base-mismatch" | "upload-busy" | "content-mismatch" | "upload-expired" => Status.Conflict; case "gone" => Status.Gone; case "too-large" | "record-too-large" => Status.PayloadTooLarge; case "range-not-satisfiable" => Status.RangeNotSatisfiable; case "rate-limited" => Status.TooManyRequests; case "unavailable" => Status.ServiceUnavailable; case _ => Status.BadRequest }
  private def failure(d: DomainError,render: Refusal = binaryFailure): Response[IO] = {
    val status = statusOf(d.code)
    val r = render(status,Failure(d.code,d.detail))
    if(status==Status.Unauthorized) r.putHeaders(Header.Raw(CIString("WWW-Authenticate"),"Bearer realm=\"chronicle\"")) else r
  }
  private def ok[A](codec: BaboonBinCodec[A],value: A): Response[IO] = UebaHttp.response(Status.Ok,codec,value)
  /** Check negotiation before admitting an operation, including one with no request DTO. */
  private def structured(r: Request[IO],body: Boolean = false,profile: Boolean = false)(io: => IO[Response[IO]]): IO[Response[IO]] = {
    if(!UebaHttp.accepts(r)) IO.pure(UebaHttp.notAcceptable)
    else if(body && !UebaHttp.hasBodyType(r) || !body && r.method==Method.POST && header(r,"Content-Type").nonEmpty) IO.pure(UebaHttp.unsupportedMediaType)
    else if(profile) handleBrowser(io,shared=false)
    else handle(io)
  }
  private def browserBoundary(r: Request[IO],mutating: Boolean): Unit = {
    noUrlSecrets(r)
    def count(name: String): Int = r.headers.headers.count(_.name==CIString(name))
    Check(count("Origin")<=1 && count("Host")==1 && count("Cookie")<=1,"forbidden","ambiguous browser credentials")
    Check(r.cookies.count(_.name==config.sessionCookieName)<=1,"forbidden","ambiguous browser credentials")
    Check(count("Authorization")==0,"forbidden","browser session required")
    origin(r,mutating)
    Check(hostOf(r,java.net.URI.create(config.allowedOrigin)),"forbidden","Host not allowed")
  }
  private def accountBoundary(r: Request[IO],mutating: Boolean): Unit = {
    browserBoundary(r,mutating)
    if(mutating) Check(UebaHttp.hasBodyType(r),"invalid","UEBA content type required")
  }
  /** Whether the request's one `Host` is the authority of `origin`: its host, and its port or the scheme's. */
  private def hostOf(r: Request[IO],origin: java.net.URI): Boolean = {
    val host=scala.util.Try(java.net.URI.create("//"+header(r,"Host").get)).toOption
    def port(uri: java.net.URI): Int = if(uri.getPort>=0) uri.getPort else if(origin.getScheme=="https") 443 else 80
    host.exists(uri => uri.getHost!=null && uri.getRawUserInfo==null && Option(uri.getRawPath).forall(_.isEmpty) && uri.getRawQuery==null && uri.getRawFragment==null && uri.getHost.equalsIgnoreCase(origin.getHost) && port(uri)==port(origin))
  }
  private def profileSwitchBoundary(r: Request[IO],mutating: Boolean): Unit = {
    browserBoundary(r,mutating)
    // A browser's ordinary same-origin GET fetch has no Origin header. Fetch Metadata still distinguishes
    // it from a request from a same-site sibling origin (which could carry the Strict cookie).
    val sites=r.headers.headers.filter(_.name==CIString("Sec-Fetch-Site")).map(_.value)
    Check((sites.isEmpty && header(r,"Origin").nonEmpty) || sites.toList==List("same-origin"),"forbidden","same-origin browser request required")
  }
  private def accountActors(r: Request[IO]): Vector[String] = r.headers.headers.filter(_.name==CIString("X-Account-Actor")).map(_.value).toVector
  /** The opt-in to every account scope: at most one `X-Account-Scopes`, and only `all`. Without it the account answers
    * name the typed scopes only. */
  private def accountScopesAll(r: Request[IO]): Boolean = r.headers.headers.filter(_.name==CIString(Http.accountScopesHeader)).map(_.value) match {
    case Nil => false
    case List(Http.allAccountScopes) => true
    case _ => throw DomainError("invalid","invalid account scopes header")
  }
  private def accountBody(r: Request[IO]): IO[io.circe.Json] = boundedBytes(r,math.min(config.maxBodyBytes,AccountJson.maxBodyBytes)).map(AccountHttp.decode(r,_))
  private def accountEmpty(j: io.circe.Json): Unit = Check(j.asObject.exists(_.isEmpty),"invalid","empty object required")
  private def accountOk: Response[IO] = UebaHttp.projected(Status.Ok,io.circe.Json.obj("ok"->io.circe.Json.True))
  private def handleAccount(r: Request[IO],retryOnUnavailable: Boolean = false)(io: => IO[Response[IO]]): IO[Response[IO]] = AccountHttp.serve(r) {
    val answered=handleBrowser(io,shared=true)
    // Include a 503 raised outside the dispatcher (e.g. by the session lookup) before final delivery.
    if(retryOnUnavailable) answered.map(AccountReplies.unavailableRetryAfter) else answered
  }
  private def handleBrowser(io: => IO[Response[IO]],shared: Boolean): IO[Response[IO]] = {
    def refused(code: String): Response[IO] = {
      val safe=AccountJson.code(code)
      if(shared) UebaHttp.projected(statusOf(code),AccountJson.failure(code))
      else binaryFailure(statusOf(code),Failure(safe,safe.replace('-',' ')))
    }
    IO.defer(io).handleErrorWith {
      case d: DomainError => IO.pure(refused(d.code))
      case a: AccountFailure => IO.pure(refused(a.code))
      case error if Http.tooLarge(error) => IO.pure(if(shared) refused(Http.tooLargeFailure.code) else failure(Http.tooLargeFailure))
      case error if Http.databaseUnavailable(error) => IO(logger.warn("account request refused: database unavailable")) *>
        IO.pure(retryAfter(refused("unavailable"),Http.unavailableRetryAfterSeconds))
      case _ => IO(logger.error("account request failed")) *> IO.pure(refused("unavailable"))
    }
  }
  // The socket peer, or the right-most X-Forwarded-For element when that peer is the local reverse proxy.
  private def clientAddress(r: Request[IO]): String =
    ClientAddress.resolve(r.remote.map(_.host.toString).getOrElse(Http.unknownPeer),r.headers.headers.filter(_.name==CIString("X-Forwarded-For")).map(_.value).toVector,Http.loopback)
  private def presentedSession(r: Request[IO]): Option[String] = Some(cookie(r)).filter(_.nonEmpty)
  private def retryAfter(response: Response[IO],seconds: Long): Response[IO] = response.putHeaders(Header.Raw(CIString("Retry-After"),seconds.toString))
  private def audit(event: AccountEvent): Unit = {
    val fields=event.fields.map { case (name,value) => s"$name=$value" }.mkString(" ")
    logger.info(s"account security ${fields -> "fields" -> null}")
  }
  /** The `Set-Cookie` header that `addCookie` writes for the session cookie: the cookie's rendering. Chronicle keeps nothing
    * open for a session, so a replaced session ends nothing here. Uncancelable: a reply's events are logged all or none. */
  private def accountReply(reply: AccountReply): CheckedIO[Nothing,Response[IO]] = IO.uncancelable(_ => IO.defer(AccountReplies.write(reply,UebaHttp.projected,event => IO(audit(event)),
    secret => Header.Raw(CIString("Set-Cookie"),sessionCookie(secret,PersistentCookie.maxAgeSeconds).renderString),IO.unit))).map(Right(_))
  /** The existing account boundary, then a shared dispatcher; logs audit events after its transaction commits. */
  private def accountOperation(r: Request[IO],plane: AccountPlane,strictRead: Boolean = false)(dispatch: AccountRequest => IO[AccountReply]): IO[Response[IO]] = {
    val mutating=r.method!=Method.GET
    handleAccount(r,retryOnUnavailable=true) {
      val body=IO(accountBoundary(r,mutating)).flatMap { _ =>
        if(mutating) accountBody(r).map(Some(_))
        else if(strictRead) r.body.take(1).compile.last.timeout(30.seconds).map { first =>
          Check(first.isEmpty && !r.contentLength.exists(_>0),"invalid","GET must not have a body")
          None
        }
        else IO.pure(None)
      }
      plane.browser.operation(BrowserAccessModule.checked(body),cookie(r))(
        (value,session) => BrowserAccessModule.checked(dispatch(AccountRequest(r.method.name,r.uri.path.renderString.stripPrefix(Http.accountPrefix),value,accountActors(r),session,presentedSession(r),clientAddress(r)))),
        accountReply).rethrow
    }
  }
  // Provider sign-in (the shared account library's dispatcher, `plane.signIn`), under Chronicle's own boundaries.
  private val flowCookieName=config.sessionCookieName+FlowCookie.Suffix
  private def flowCookie(value: Option[String]): Header.Raw = Header.Raw(CIString("Set-Cookie"),FlowCookie.serialize(flowCookieName,value,config.secureCookies))
  private def sessionHeader(secret: String): Header.Raw = Header.Raw(CIString("Set-Cookie"),sessionCookie(secret,PersistentCookie.maxAgeSeconds).renderString)
  /** `POST /sso/{provider}/start`: the boundary of an account `POST`; `not-found` unless the provider is configured and
    * switched on, before the body is read; the body; then the request's `Origin` is the sign-in origin, or the start is
    * refused before the dispatcher counts it or seals a flow (the flow cookie is set for the host at which the
    * callback is accepted). No session is asked. The flow cookie is added beside what the reply sets. */
  private def signInStart(r: Request[IO],plane: AccountPlane,access: ImperativeAccess,provider: String): IO[Response[IO]] = handleAccount(r,retryOnUnavailable=true) {
    IO { accountBoundary(r,true); SignInDispatch.served(Some(access.settings),provider).getOrElse(throw DomainError("not-found","no such sign-in")) }.flatMap { served =>
      accountBody(r).flatMap { body =>
        Check(r.headers.headers.filter(_.name==CIString("Origin")).map(_.value)==List(served.signIn.origin.toString),"forbidden","Origin not allowed")
        plane.signIn.start(Some(access.settings),SignInStart(provider,Some(body),clientAddress(r))).flatMap { started =>
          IO.uncancelable(_ => AccountReplies.signInStarted(started,UebaHttp.projected,event => IO(audit(event)),sessionHeader,IO.unit,value => flowCookie(Some(value))))
        }
      }
    }
  }
  /** `GET /sso/{provider}/callback`: a navigation that the provider's site started, so it is asked no proof of same
    * origin, no `Origin`, no custom header and no session; what stands in for them is the `state` bound to the sealed
    * flow cookie, which the dispatcher judges. The account boundary's rules without its query rule and its `Origin`
    * proof, in this order: exactly one `Host`, at most one `Origin`, `Cookie` and `Sec-Fetch-Site`; the `Host` of the
    * configured origin and an `Origin`, if any, equal to it; `not-found` unless the provider is configured and switched
    * on and the request's authority is the sign-in origin's; no `Authorization`; no body; at most one session cookie
    * and one flow cookie; the query (`CallbackQuery.parse`). Everything after that is the dispatcher's redirect, which
    * clears the flow cookie beside the session cookie it sets; a refusal of the boundary leaves the flow cookie.
    * Every answer carries `Cache-Control: no-store` (`UebaHttp.projected`) and `Referrer-Policy: no-referrer`: the address holds
    * the code. Chronicle keeps nothing open for a session, so a replaced session ends nothing here. */
  private def signInReturn(r: Request[IO],plane: AccountPlane,access: ImperativeAccess,provider: String): IO[Response[IO]] = handleAccount(r) {
    def count(name: String): Int = r.headers.headers.count(_.name==CIString(name))
    IO {
      Check(count("Origin")<=1 && count("Host")==1 && count("Cookie")<=1 && count("Sec-Fetch-Site")<=1,"forbidden","ambiguous browser credentials")
      origin(r,false)
      Check(hostOf(r,java.net.URI.create(config.allowedOrigin)),"forbidden","Host not allowed")
      Check(SignInDispatch.served(Some(access.settings),provider).exists(served => hostOf(r,served.signIn.origin)),"not-found","no such sign-in")
      Check(count("Authorization")==0,"forbidden","browser session required")
    } *> r.body.take(1).compile.last.timeout(30.seconds).flatMap { first => IO {
      Check(first.isEmpty && !r.contentLength.exists(_>0),"invalid","GET must not have a body")
      Check(r.cookies.count(_.name==config.sessionCookieName)<=1 && r.cookies.count(_.name==flowCookieName)<=1,"forbidden","ambiguous browser credentials")
      val query=CallbackQuery.parse(r.uri.query.renderString)
      SignInReturn(provider,query.code,query.state,query.error,query.issuer,r.cookies.find(_.name==flowCookieName).map(_.content),presentedSession(r),clientAddress(r))
    }}.flatMap(presented => plane.signIn.complete(Some(access.settings),auth.imperative(access),presented)).flatMap { answer =>
      IO.uncancelable(_ => AccountReplies.signInAnswer(answer,UebaHttp.projected,event => IO(audit(event)),sessionHeader,IO.unit,flowCookie(None)))
    }
  }.map(_.putHeaders(Header.Raw(CIString("Referrer-Policy"),"no-referrer")))
  private def signInResponse(refused: => Response[IO])(result: Either[java.time.Duration,Response[IO]]): Response[IO] =
    result.fold(wait => retryAfter(refused,Http.retryAfterSeconds(wait)),identity)
  private def accountLogin(r: Request[IO],plane: AccountPlane): IO[Response[IO]] = handleAccount(r,retryOnUnavailable=true) {
    val address=clientAddress(r)
    IO(accountBoundary(r,true)) *> plane.browser.accountLogin(address,BrowserAccessModule.checked(accountBody(r)))(
      body => AccountRequest(r.method.name,r.uri.path.renderString.stripPrefix(Http.accountPrefix),Some(body),accountActors(r),None,presentedSession(r),address),
      body => IO(AccountJson.decodeLogin(body)).attemptNarrow[AccountFailure])(
      accountReply,{
        case None => retryAfter(UebaHttp.projected(Status.ServiceUnavailable,AccountJson.failure("unavailable")),ImperativeAccountApi.UnavailableRetryAfterSeconds)
        case Some((user,secret)) => UebaHttp.projected(Status.Ok,io.circe.Json.obj("user"->AccountJson.user(user))).addCookie(sessionCookie(secret,PersistentCookie.maxAgeSeconds))
      }).rethrow.map(signInResponse(UebaHttp.projected(Status.TooManyRequests,AccountJson.failure("rate-limited"))))
  }
  private def legacyLogin(r: Request[IO],plane: AccountPlane): IO[Response[IO]] = {
    def rejected(code: String,detail: String): Response[IO] = failure(DomainError(code,detail))
    def render(result: Option[LegacyLogin]): Response[IO] = result match {
      case None => retryAfter(rejected("unavailable","login capacity exhausted"),ImperativeAccountApi.UnavailableRetryAfterSeconds)
      case Some(LoginOutcome.Established((response,secret))) =>
        ok(LoginResponse.codecUeba,response).addCookie(sessionCookie(secret,PersistentCookie.maxAgeSeconds))
      case Some(LoginOutcome.Rejected(reason,_)) =>
        val refused=failure(Auth.rejection(reason))
        reason match {
          case AccountRejection.RateLimited(wait) => retryAfter(refused,Http.retryAfterSeconds(wait))
          case _ => refused
        }
    }
    val body=BrowserAccessModule.checked(boundedBytes(r,math.min(config.maxBodyBytes,Http.loginBodyBytes)).map(protocol.decode(LoginRequest.codecUeba,_)))
    plane.browser.legacyLogin(clientAddress(r),body,presentedSession(r))(render,event => IO(Right(audit(event))))
      .rethrow.map(signInResponse(rejected("rate-limited","too many login attempts")))
  }
  def accountPlane: Resource[IO,AccountPlane] = AccountPlane.resource(auth)
  private def relativeAccountPath(r: Request[IO]): Option[String] =
    Some(r.uri.path.renderString).filter(_.startsWith(Http.accountPrefix+"/")).map(_.stripPrefix(Http.accountPrefix))
  def routes(ws: WebSocketBuilder2[IO],plane: AccountPlane): HttpRoutes[IO] = {
    declaredRoutes(ws,plane) <+> HttpRoutes.of[IO] {
      // After the five existing account endpoints, add just the four indexing routes regardless of signup.
      case r if relativeAccountPath(r).exists(path => IndexingAccountEndpoint.route(r.method.name,path).nonEmpty) =>
        accountOperation(r,plane,strictRead=true)(plane.api.handleIndexing(config.indexingPolicy,plane.declared,auth.indexing(plane),_))
      // Provider sign-in's three routes exist, as every route of the imperative accounts, while the master switch is on.
      case r @ POST -> Root / "api" / "account" / "v1" / "sso" / provider / "start" if plane.access.nonEmpty => signInStart(r,plane,plane.access.get,provider)
      case r @ GET -> Root / "api" / "account" / "v1" / "sso" / provider / "callback" if plane.access.nonEmpty => signInReturn(r,plane,plane.access.get,provider)
      case r @ GET -> Root / "api" / "account" / "v1" / "admin" / "sign-in" if plane.access.nonEmpty =>
        val access=plane.access.get
        accountOperation(r,plane)(plane.signIn.methods(Some(access.settings),auth.imperative(access),_))
      case r if plane.access.nonEmpty && relativeAccountPath(r).nonEmpty =>
        val access=plane.access.get
        accountOperation(r,plane)(plane.api.handle(Some(access.settings),access.declared,auth.imperative(access),_))
      // A dashboard distinguishes an absent feature from an untrusted proxy response by its typed
      // not-found. No dispatch, body read or credential lookup, even for an authenticated request.
      case r if r.uri.path.renderString.startsWith("/api/account/") => AccountHttp.serve(r) {
        val missing=UebaHttp.projected(Status.NotFound,AccountJson.failure("not-found"))
        IO.pure(if(r.uri.path.renderString.endsWith("/callback")) missing.putHeaders(Header.Raw(CIString("Referrer-Policy"),"no-referrer")) else missing)
      }
    }
  }
  /** The shared plane of the dashboard's Models view (`ModelsPlane`), where the wiring mounts the view. It is made
    * when a request first asks for it, which is after the archive's start ([[ServingModels]]). Who reads is the
    * plane's first step, `authorized`: the account boundary of a browser's read (no query, one `Host` of the
    * configured origin, at most one `Origin` and one cookie, no `Authorization`: a token is `forbidden`) and a live
    * browser session (none, and a cookie that names none, is `unauthorized`), before anything of the readings is
    * read. No scope is asked: the manifests' texts and the figures are of the whole deployment and for every signed-in
    * user. The plane's refusals are answered as this server answers the same refusal elsewhere: `not-found`,
    * `invalid`, a store that failed 503 `unavailable` with `Retry-After`, anything else 500. */
  private lazy val modelsPlane: Option[ModelsPlane] = models match {
    case ModelsMount.Mounted(serving) => Some(serving.plane(ModelsPlaneSettings(
      authorized = request => IO.blocking { accountBoundary(request,false); auth.browser(cookie(request)); () },
      respond = UebaHttp.projected,
      refused = {
        case Http.modelsNotFound => failure(DomainError("not-found","no such models endpoint"),modelsFailure)
        case Http.modelsInvalid => failure(DomainError("invalid","query parameters are not supported"),modelsFailure)
        case Http.modelsUnavailable => unavailable(modelsFailure)
        case _ => modelsFailure(Status.InternalServerError,Failure("unavailable","request failed"))
      },
      report = line => IO(logger.log(izumi.logstage.api.Log.Level.Error)(izumi.logstage.api.Log.Message.raw(line))))))
    case ModelsMount.Absent(_) => None
  }
  /** A request under `/api/models/` of a server with the Models view: the plane's answer, and then the caller once
    * more. A session that ended while the readings were read is `unauthorized` whatever the plane answered, a refusal
    * of its own included; the answer sets no cookie. */
  private def modelsAnswer(r: Request[IO],plane: AccountPlane): IO[Response[IO]] = ModelsHttp.serve(r) {
    handle(plane.browser.modelsAnswer(ArchiveIO.checked(IO.defer(modelsPlane.get.routes(r))),cookie(r)).rethrow,modelsFailure)
  }
  private def declaredRoutes(ws: WebSocketBuilder2[IO],plane: AccountPlane): HttpRoutes[IO] = HttpRoutes.of[IO] {
    case r if Http.mounted(models) && r.uri.path.renderString.startsWith(Http.modelsSpace) => modelsAnswer(r,plane)
    case r @ POST -> Root / "api" / "account" / "v1" / "login" => accountLogin(r,plane)
    case r @ GET -> Root / "api" / "account" / "v1" => handleAccount(r) { IO.blocking {
      accountBoundary(r,false)
      val all=accountScopesAll(r)
      val secret=cookie(r)
      val (user,tokens)=auth.account(auth.browser(secret),all)
      UebaHttp.projected(Status.Ok,AccountJson.account(user,tokens,Vector("Ingest","Read","Raw")++Option.when(all)(JobOperations.scope))).addCookie(sessionCookie(secret,PersistentCookie.maxAgeSeconds))
    } }
    case r @ POST -> Root / "api" / "account" / "v1" / "logout" => handleAccount(r) {
      IO(accountBoundary(r,true)) *> accountBody(r).flatMap { j => IO.blocking {
        accountEmpty(j)
        auth.accountLogout(auth.browser(cookie(r)),accountActors(r))
        accountOk.addCookie(sessionCookie("",0))
      }}
    }
    case r @ POST -> Root / "api" / "account" / "v1" / "tokens" => handleAccount(r) {
      IO { accountBoundary(r,true); accountScopesAll(r) }.flatMap(all => accountBody(r).flatMap { j => IO.blocking {
        val (name,scopes)=AccountJson.decodeIssue(j)
        val secret=cookie(r)
        val issued=auth.issueAccountToken(auth.browser(secret),name,scopes,accountActors(r),all)
        UebaHttp.projected(Status.Ok,AccountJson.issued(issued)).addCookie(sessionCookie(secret,PersistentCookie.maxAgeSeconds))
      }})
    }
    case r @ POST -> Root / "api" / "account" / "v1" / "tokens" / id / "revoke" => handleAccount(r) {
      IO(accountBoundary(r,true)) *> accountBody(r).flatMap { j => IO.blocking {
        accountEmpty(j)
        val secret=cookie(r)
        auth.revokeAccountToken(auth.browser(secret),id,accountActors(r))
        accountOk.addCookie(sessionCookie(secret,PersistentCookie.maxAgeSeconds))
      }}
    }
    case r @ GET -> Root / "api" / "indexing" / "v1" / "progress" => structured(r,profile=true) { IO.blocking {
      profileSwitchBoundary(r,false)
      val owner=auth.browser(cookie(r))
      archive.indexingProgress(owner.user.id) match {
        case Some(payload) => ok(IndexingProgress.codecUeba,IndexingProgress.codecJson.decode(Wire.ctx,payload).fold(_ => throw DomainError("unavailable","invalid progress"),identity))
        case None => binaryFailure(Status.NotFound,Failure("indexing-progress-unavailable","indexing progress unavailable"))
      }
    } }
    case r @ GET -> Root / "api" / "maintenance" / "v1" / "profile-switch" => structured(r,profile=true) { IO.blocking {
      profileSwitchBoundary(r,false)
      ok(ProfileSwitchPreview.codecUeba,auth.previewOwnerProfileSwitch(auth.browser(cookie(r))).response)
    } }
    case r @ POST -> Root / "api" / "maintenance" / "v1" / "profile-switch" => structured(r,body=true,profile=true) {
      IO(profileSwitchBoundary(r,true)).flatMap(_ => boundedBytes(r,math.min(config.maxBodyBytes,OwnerProfileSwitch.maxBodyBytes))).flatMap { bytes => IO.blocking {
        val request=OwnerProfileSwitch.decode(protocol.decode(ProfileSwitchRequest.codecUeba,bytes))
        auth.applyOwnerProfileSwitch(auth.browser(cookie(r)),request,accountActors(r))
        ok(ProfileSwitchReceipt.codecUeba,request.success)
      }}
    }
    // Public. The body stays the generated VersionInfo; the header names the Archive reader the process serves (`search.index`), on this answer only.
    case r @ GET -> Root / "api" / "versions" => structured(r) { IO(ok(VersionInfo.codecUeba,Wire.versions).putHeaders(Header.Raw(CIString(Http.archiveReaderHeader),Http.archiveReader(config.search)))) }
    // Every 503 of the sign-in carries Retry-After.
    case r @ POST -> Root / "api" / "login" => structured(r,body=true) {
      IO { noUrlSecrets(r); origin(r,true); Check(header(r,"Authorization").isEmpty,"forbidden","browser cookie transport only") } *> legacyLogin(r,plane)
    }.map(AccountReplies.unavailableRetryAfter)
    case r @ POST -> Root / "api" / "session" / "refresh" => structured(r) { browserPost(r) *> IO.blocking {
      val secret=cookie(r)
      val user=auth.refreshBrowser(secret)
      ok(UserInfo.codecUeba,user).putHeaders(Header.Raw(CIString(Http.sessionTtlHeader),PersistentCookie.maxAgeSeconds.toString)).addCookie(sessionCookie(secret,PersistentCookie.maxAgeSeconds))
    } }
    case r @ POST -> Root / "api" / "logout" => structured(r) { browserPost(r) *> IO.blocking {
      auth.logout(auth.browser(cookie(r)))
      ok(LogoutAck.codecUeba,LogoutAck()).addCookie(sessionCookie("",0))
    } }
    case r @ POST -> Root / "api" / "ingest" => structured(r,body=true) {
      // A snapshot can be hundreds of megabytes: even its decoding stays off the compute pool.
      ingestBearer(r).flatMap { i => snapshots.ingest(r.contentLength) {
        boundedBytes(r,config.maxBodyBytes).flatMap(bytes => IO.blocking(protocol.decode(IngestRequest.codecUeba,bytes)))
          .flatMap(request => written(archive.ingest(i.user.id,request)))
      }}.map(ok(IngestReceipt.codecUeba,_))
    }
    case r @ GET -> Root / "api" / "ingest" / "uploads" => structured(r) {
      // The capability probe: a server without the upload API answers this path 404 without a Failure body.
      ingestBearer(r).flatMap(_ => boundedBytes(r,0)).map(_ => ok(UploadLimits.codecUeba,uploads.limits))
    }
    case r @ POST -> Root / "api" / "ingest" / "uploads" => structured(r,body=true) {
      ingestBearer(r).flatMap(i => boundedBytes(r,math.min(config.maxBodyBytes,UploadPolicy.maxOpenBytes)).flatMap(bytes => IO.blocking(protocol.decode(UploadOpen.codecUeba,bytes)).flatMap(open => written(uploads.open(i.user.id,open)))))
        .map(ok(UploadState.codecUeba,_))
    }
    case r @ GET -> Root / "api" / "ingest" / "uploads" / UUIDVar(id) => structured(r) {
      ingestBearer(r).flatMap(i => boundedBytes(r,0).flatMap(_ => written(uploads.status(i.user.id,id)))).map(ok(UploadState.codecUeba,_))
    }
    case r @ POST -> Root / "api" / "ingest" / "uploads" / UUIDVar(id) / "parts" => structured(r,body=true) {
      ingestBearer(r).flatMap { i =>
        def accept(maximum: Int): IO[UploadState] = boundedBytes(r,maximum).flatMap { bytes =>
          IO.blocking(protocol.decode(UploadPart.codecUeba,bytes)).flatMap(part => written(uploads.appendPart(i.user.id,id,part,bytes.length.toLong)))
        }
        r.contentLength.filter(_>UploadPolicy.maxPartBytes) match {
          // A large part (one record) announces its length and is admitted like a large ingest before its body is read.
          case Some(announced) =>
            Check(announced<=UploadPolicy.maxLargePartBytes(config),"too-large",s"a part has at most ${UploadPolicy.maxLargePartBytes(config)} bytes")
            snapshots.ingest(Some(announced))(accept(announced.toInt))
          case None => accept(UploadPolicy.maxPartBytes)
        }
      }.map(ok(UploadState.codecUeba,_))
    }
    case r @ POST -> Root / "api" / "ingest" / "uploads" / UUIDVar(id) / "commit" => structured(r) {
      ingestBearer(r).flatMap(i => boundedBytes(r,0).flatMap(_ => written(uploads.commit(i.user.id,id)))).map(ok(IngestReceipt.codecUeba,_))
    }
    case r @ POST -> Root / "api" / "ingest" / "uploads" / UUIDVar(id) / "abort" => structured(r) {
      ingestBearer(r).flatMap(i => boundedBytes(r,0).flatMap(_ => written(uploads.abort(i.user.id,id)))).map(ok(UploadState.codecUeba,_))
    }
    // Every other request under the upload API is answered with a Failure body, so that clients never mistake it for a
    // server without the API.
    case r if r.uri.path.renderString=="/api/ingest/uploads" || r.uri.path.renderString.startsWith("/api/ingest/uploads/") => structured(r)(IO.raiseError[Response[IO]](DomainError("not-found","no such upload endpoint")))
    case r @ GET -> Root / "api" / "raw" / session => rawManifest(r,session,None)
    case r @ GET -> Root / "api" / "raw" / session / revision => rawManifest(r,session,Some(revision))
    case r @ GET -> Root / "api" / "raw" / session / revision / file => rawAnswer(handle {
      rawReader(r).flatMap { i =>
        val range=single(r,"Range").map(RawStream.range)
        raw.download(i,RawStream.sessionId(session),RawStream.revision(revision),RawStream.file(file),range,single(r,"If-Range"))
      }.map {
        case RawStream.Answer.Bytes(response) => response
        case RawStream.Answer.Unsatisfiable(total) =>
          failure(DomainError("range-not-satisfiable",s"the range lies beyond the file's $total bytes")).putHeaders(Header.Raw(CIString("Content-Range"),s"bytes */$total"))
      }
    })
    // As under the upload API: a Failure body on every path, so that clients never mistake it for a server without the API.
    case r if r.uri.path.renderString=="/api/raw" || r.uri.path.renderString.startsWith("/api/raw/") => structured(r)(IO.raiseError[Response[IO]](DomainError("not-found","no such raw endpoint")))
    case r @ POST -> Root / "api" / "collector" / "progress" => structured(r,body=true) {
      ingestBearer(r).flatMap { i =>
        boundedBytes(r,math.min(config.maxBodyBytes,CollectorProgress.maxBodyBytes)).flatMap { bytes =>
          IO.blocking(protocol.decode(CollectorProgressUpdate.codecUeba,bytes)).flatMap(report => writtenIO(app.collectorProgress(i,report)))
        }
      }.map(ok(CollectorProgressAck.codecUeba,_))
    }
    case r @ POST -> Root / "api" / "jobs" / "v1" => structured(r,body=true)(jobOperation(r))
    // As under the upload API: a Failure body on every path, so that clients never mistake it for a server without the API.
    case r if r.uri.path.renderString==Http.jobsPath || r.uri.path.renderString.startsWith(Http.jobsPath+"/") => structured(r)(IO.raiseError[Response[IO]](DomainError("not-found","no such job operations endpoint")))
    case r @ GET -> Root / "api" / "ws" => handle {
      IO { noUrlSecrets(r); origin(r,true); Check(header(r,"Authorization").isEmpty,"forbidden","browser cookie transport only") } *> socket(r,ws)
    }
    case r @ POST -> Root / "mcp" => handleJson {
      IO.blocking { noUrlSecrets(r); origin(r,false); val i = bearer(r); i.requireScope(Scope.Read)
        Check(r.contentType.exists(_.mediaType==MediaType.application.json),"invalid","Content-Type application/json required")
        val accept = header(r,"Accept").getOrElse(""); Check(accept.contains("application/json") && accept.contains("text/event-stream"),"invalid","Accept must support application/json and text/event-stream")
        Check(header(r,"MCP-Protocol-Version").forall(mcp.versions.contains),"invalid","unsupported MCP protocol version"); i
      }.flatMap { i => boundedBody(r,math.min(config.maxBodyBytes,Http.mcpBodyBytes)).flatMap { raw =>
        io.circe.parser.parse(raw) match {
          case Left(_) => IO.pure(json(Status.BadRequest,mcp.rpcError(io.circe.Json.Null,-32700,"Parse error")))
          case Right(j) => mcp.handle(i,j,app.contextReadAccess(i,IO.blocking(bearer(r)))).map { case None => Response[IO](Status.Accepted); case Some(response) => json(Status.Ok,response) }
        }
      }}
    }
    case GET -> Root / "mcp" => IO.pure(Response[IO](Status.MethodNotAllowed).putHeaders(Header.Raw(CIString("Allow"),"POST")))
    case DELETE -> Root / "mcp" => IO.pure(Response[IO](Status.MethodNotAllowed).putHeaders(Header.Raw(CIString("Allow"),"POST")))
    case r if r.method==Method.GET && !r.uri.path.renderString.startsWith("/api/") => static(r)
  }
  private def browserPost(r: Request[IO]): IO[Unit] = IO {
    noUrlSecrets(r); origin(r,true); Check(header(r,"Authorization").isEmpty,"forbidden","browser cookie transport only")
  }.flatMap(_ => boundedBytes(r,0).void)
  private def ingestBearer(r: Request[IO]): IO[Identity] = IO.blocking { noUrlSecrets(r); origin(r,false); val i=bearer(r); i.requireScope(Scope.Ingest); i }
  /** The job operations of a token with OperateJobs (CONTRACT.md "Job operations for tokens"): any other credential is
    * refused before the body is read; a request holds one of the process's permits; an operation outside the allow-list is
    * refused before dispatch; the owner's budget is charged before any effect (a mutation's only when it executes). */
  private def jobOperation(r: Request[IO]): IO[Response[IO]] = IO.blocking {
    noUrlSecrets(r); origin(r,false); val i=bearer(r)
    i.requireJobOperator(); i
  }.flatMap { i =>
    val jobs=auth.jobs
    Resource.make(IO(jobs.admit()))(admitted => IO.whenA(admitted)(IO(jobs.release()))).use { admitted =>
      if(!admitted) IO.pure(retryAfter(failure(DomainError("unavailable","job operations busy")),JobLimits.busyRetryAfterSeconds))
      else boundedBytes(r,math.min(config.maxBodyBytes,Http.jobBodyBytes)).flatMap { bytes =>
        IO(protocol.decodeClient(Wire.versions.current,bytes)).flatMap { e =>
          app.job(i,e).map { job =>
            job.receipt.foreach(jobLog(job.operation,i,e,_))
            val answer=ok(ServerEnvelope.codecUeba,ServerEnvelope(e.requestId,job.result))
            // The preview counts its jobs (eligibleCurrentFailed), not the windows they still have to annotate: a Failed job
            // keeps its last run's window count only (none when it failed before counting), and which windows reuse accepted
            // work is known only once their content is windowed again.
            if(job.operation==JobOperation.PreviewRetryFailed) answer.putHeaders(Header.Raw(CIString(Http.windowsToAnnotateHeader),Http.unknownWindows)) else answer
          }
        }
      }.recover { case JobLimitReached(remaining) => retryAfter(failure(DomainError("rate-limited","job operation limit reached")),Http.retryAfterSeconds(remaining)) }
    }
  }
  private def jobLog(operation: JobOperation,i: Identity,e: ClientEnvelope,receipted: Receipted): Unit = {
    val outcome=receipted.result match {
      case Result.RetryFailed(result) => s"retried=${result.retried}"
      case Result.Error(failure) => failure.code
      case _ => "receipt"
    }
    val fields=List("operation"->operation.toString,"owner"->i.user.id,"caller"->i.token.fold("browser")(_.id.toString),"request"->e.requestId.toString,
      "replay"->receipted.replayed.toString,"actor"->receipted.actor.fold("browser")(_.toString),"outcome"->outcome).map((name,value) => s"$name=$value").mkString(" ")
    logger.info(s"jobs operation ${fields -> "fields" -> null}")
  }
  /** Raw downloads take the browser session only, as `GetRaw`, at the account boundary: no query string and no
    * Authorization header, one Cookie, Origin and Host, the Host of the configured origin, and Origin optional (a download
    * navigation sends none) but exact when present. */
  private def rawReader(r: Request[IO]): IO[Identity] = IO.blocking {
    accountBoundary(r,false)
    val i=auth.browser(cookie(r)); i.requireScope(Scope.Read); i.requireScope(Scope.Raw); i
  }
  private def single(r: Request[IO],name: String): Option[String] = {
    val values=r.headers.headers.filter(_.name==CIString(name))
    Check(values.size<=1,"invalid",s"at most one $name header")
    values.headOption.map(_.value)
  }
  private def rawManifest(r: Request[IO],session: String,revision: Option[String]): IO[Response[IO]] = rawAnswer(structured(r) {
    rawReader(r).flatMap(i => raw.manifest(i,RawStream.sessionId(session),revision.map(RawStream.revision))).map(ok(RawManifest.codecUeba,_))
  })
  private def rawAnswer(response: IO[Response[IO]]): IO[Response[IO]] =
    response.map(answer => if(answer.status==Status.ServiceUnavailable) retryAfter(answer,RawStream.retryAfterSeconds) else answer)
  /** The answer to a store the request may find available again: 503 `unavailable` with Retry-After. */
  private def unavailable(render: Refusal): Response[IO] =
    retryAfter(render(Status.ServiceUnavailable,Failure("unavailable","database unavailable")),Http.unavailableRetryAfterSeconds)
  /** A unit of work of a request that writes on a port this layer holds (an ingest; an upload's open, part, commit,
    * abort and status, which records an ended lease; a collector's report), made again inside the request while the
    * store refuses it because another writer committed first: nothing of a refused unit exists, and each of these is
    * one unit, decided again from its first read, that leaves nothing outside the store (StoreUnits; at most
    * StoreUnits.Repeats.production.limit times). The refusal that follows the last repeat is answered as a store that
    * cannot take the request now (`handle`). PostgreSQL refuses no unit so: there the unit runs once, as before.
    *
    * Not made again here: a token's mutation by the job route (`Auth.operateJob`). Its unit charges the owner's budget
    * (JobBudget, in this process's memory) when it begins a fresh execution, and a unit that the store then refuses
    * leaves no receipt and does not give the charge back: made again, it would be charged at every try, and would be
    * answered `rate-limited` for a mutation that never ran. It is made once; a refusal is answered 503 with
    * Retry-After by `handle`, and the client's repeat under the same request id is decided afresh. The units of
    * `Auth` (the sessions, the tokens, the account plane) are made once as well. */
  private def writtenIO[A](unit: IO[A]): IO[A] = StoreUnits.unrefused(StoreUnits.Repeats.production)(unit)
  private def written[A](unit: => A): IO[A] = writtenIO(IO.blocking(unit))
  /** What a request is answered when the store itself failed it, by the failure's class alone (StorageFailureClass):
    *  - the store cannot take the request now, or this process's access to it is closing: 503 `unavailable` with
    *    Retry-After;
    *  - the store refused the request's unit because another writer committed first, after the repeats of a unit
    *    that writes (`written`) or at any other unit: the same answer, since nothing of the unit exists and the same
    *    request sent again is decided afresh;
    *  - the unit changes more than the store takes in one unit: 413 `too-large`, the answer to a request beyond a size
    *    bound of the service, which a client takes for final (the same request is as large again);
    *  - anything else, a unit that ran too long (PostgreSQL's statement timeout) and an unknown outcome among them:
    *    500 `unavailable`, as before.
    * PostgreSQL raises neither of the two middle classes: its answers and lines are as they were. */
  private def handle(io: => IO[Response[IO]],render: Refusal = binaryFailure): IO[Response[IO]] = IO.defer(io).handleErrorWith {
    case d: DomainError => IO.pure(failure(d,render))
    case error if Http.databaseUnavailable(error) => IO(logger.warn("request refused: database unavailable")) *> IO.pure(unavailable(render))
    case error if StoreUnits.refused(error) => IO(logger.warn("request refused: the store was written by another writer first")) *> IO.pure(unavailable(render))
    case error if Http.tooLarge(error) => IO(logger.warn("request refused: it changes more than the store takes in one unit of work")) *> IO.pure(failure(Http.tooLargeFailure,render))
    case _ => IO(logger.error("request failed")) *> IO.pure(render(Status.InternalServerError,Failure("unavailable","request failed")))
  }
  private def handleJson(io: => IO[Response[IO]]): IO[Response[IO]] = handle(io,jsonFailure)
  private def static(r: Request[IO]): IO[Response[IO]] = webRoot.path match {
    case None => NotFound()
    case Some(root) => IO.blocking {
      val base = Path.of(root).toRealPath(); val relative = r.uri.path.renderString.stripPrefix("/")
      val candidate = base.resolve(if(relative.isEmpty) "index.html" else relative).normalize()
      if(!candidate.startsWith(base) || !Files.isRegularFile(candidate) || !candidate.toRealPath().startsWith(base)) None else Some(candidate)
    }.flatMap {
      case None => NotFound()
      case Some(file) =>
        // Nix store mtimes are normalized: equal-length unversioned entry points can share
        // metadata validators across deployments. Always send their current bytes.
        val name=file.getFileName.toString.toLowerCase(java.util.Locale.ROOT)
        val html=name.endsWith(".html") || name.endsWith(".htm")
        val entryPoint=html || Set("/account.js","/account-client.js","/account-ueba.js","/account.css","/models.js","/models-client.js","/models-ueba.js","/models.css").contains(r.uri.path.renderString) || r.uri.path.renderString.startsWith("/ui/")
        StaticFile.fromPath(fs2.io.file.Path.fromNioPath(file),if(entryPoint) None else Some(r)).getOrElseF(NotFound()).map { response =>
          val cached=if(entryPoint) response.transformHeaders(h => Headers(h.headers.filterNot(v => v.name==CIString("ETag") || v.name==CIString("Last-Modified")))).putHeaders(Header.Raw(CIString("Cache-Control"),"no-store")) else response
          cached.putHeaders(Header.Raw(CIString("Content-Security-Policy"),"default-src 'self'; connect-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; object-src 'none'; base-uri 'none'; frame-ancestors 'none'"),Header.Raw(CIString("X-Content-Type-Options"),"nosniff"),Header.Raw(CIString("Referrer-Policy"),"no-referrer"))
        }
    }
  }
  private def connectionLease(id: UUID,cleanup: Ref[IO,IO[Unit]],closed: Ref[IO,Boolean]): Resource[IO,(McpRunConnection,IO[Unit])] = Resource.make {
    rpc.connection(id).allocated.flatMap { case (connection,release) => Ref.of[IO,Boolean](false).flatMap { released =>
      val releaseOnce=IO.uncancelable(_ => released.getAndSet(true).flatMap(done => if(done) IO.unit else release))
      cleanup.set(releaseOnce) *> closed.get.ifM(releaseOnce,IO.unit).as(connection -> releaseOnce)
    }}
  }(_._2)

  private def socket(r: Request[IO],ws: WebSocketBuilder2[IO]): IO[Response[IO]] = for {
    queue <- Queue.bounded[IO,Http.SocketOutput](socketQueueCapacity)
    operations <- Queue.bounded[IO,ClientEnvelope](socketQueueCapacity)
    controlQueue <- Queue.bounded[IO,ClientEnvelope](BrowserControlAdmission.socketQueueCapacity)
    negotiated <- Ref.of[IO,Option[String]](None)
    closed <- Ref.of[IO,Boolean](false)
    cleanup <- Ref.of[IO,IO[Unit]](IO.unit)
    ending <- Deferred[IO,Http.SocketClose]
    heartbeat <- Ref.of[IO,Option[(UUID,String,FiniteDuration)]](None)
    connectionId <- IO(UUID.randomUUID())
    opened <- IO.monotonic
    close = (code: Int,failure: Option[ServerEnvelope]) => IO.uncancelable(_ => closed.set(true) *> cleanup.get.flatten *> ending.complete(Http.SocketClose(code,failure)).void)
    enqueue = (output: Http.SocketOutput) => closed.get.ifM(IO.unit,queue.tryOffer(output).flatMap { accepted =>
      if(accepted) IO.unit else close(retryableCloseCode,None)
    })
    send = (envelope: ServerEnvelope) => enqueue(Http.SocketOutput.Reply(BrowserReply.Control(envelope)))
    error = (id: UUID,d: DomainError) => {
      val envelope=ServerEnvelope(id,Result.Error(Failure(d.code,d.detail)))
      d.code match {
        case "unauthorized" => close(4401,Some(envelope))
        case "version-mismatch" => close(4406,Some(envelope))
        case "protocol-error" => close(4400,Some(envelope))
        case "unavailable" => negotiated.get.flatMap {
          case None => IO(logger.error("WebSocket negotiation unavailable")) *> close(retryableCloseCode,None)
          case Some(_) => send(envelope)
        }
        case _ => send(envelope)
      }
    }
    // An operation answered with a handle ends when the outgoing stream reads the handle: it has no record.
    recorded = (identity: Identity,envelope: ClientEnvelope,operation: IO[BrowserReply]) =>
      if(rpc.answersWithHandle(envelope.operation)) operation
      else record(OperationRecord.Transport.Browser,envelope.operation.getClass.getSimpleName,identity.user.id,Http.socketOutcome)(operation)
    execute = (envelope: ClientEnvelope,connection: McpRunConnection,control: Boolean) => closed.get.ifM(IO.unit,
      negotiated.get.flatMap { version =>
        val action=IO.blocking(auth.browser(cookie(r))).flatMap { identity =>
          recorded(identity,envelope,rpc.execute(identity,envelope,version.getOrElse(throw DomainError("protocol-error","Hello required")),connection))
        }
        (if(control) controls.run(action) else action).flatMap(reply => enqueue(Http.SocketOutput.Reply(reply)))
      }.handleErrorWith(failure => error(envelope.requestId,Http.socketFailure(failure))))
    message = (bytes: ByteVector) => negotiated.get.flatMap { version =>
      scala.util.Try(version match {
        case None => protocol.decodeOffer(bytes.toArray)
        case Some(selected) => (protocol.decodeClient(selected,bytes.toArray),false)
      }).toEither match {
            case Left(_) => error(new UUID(0,0),DomainError("protocol-error","invalid frame"))
            case Right((envelope,offered)) =>
              (IO.blocking(auth.browser(cookie(r))).flatMap { identity =>
                negotiated.get.flatMap { ready =>
                  if(ready.isEmpty && !envelope.operation.isInstanceOf[Operation.Hello]) IO.raiseError(DomainError("protocol-error","Hello required"))
                  else envelope.operation match {
                    case Operation.Pong(nonce) => heartbeat.get.flatMap {
                      case Some((id,expected,_)) if nonce==expected && id==envelope.requestId => heartbeat.set(None)
                      case _ => IO.raiseError(DomainError("protocol-error","unexpected Pong"))
                    }
                    case Operation.Hello(versions) =>
                      Check(ready.isEmpty,"protocol-error","Hello already negotiated")
                      val selected=Wire.negotiate(versions)
                      // Only the first Hello of a socket can ask; the answer is the ordinary, authority-bound reply of the same request.
                      rpc.ordinary(identity,envelope,selected).map(result => if(offered) Http.withArchiveReader(result,config.search) else result).flatMap(result => negotiated.set(Some(selected)) *> enqueue(Http.SocketOutput.Reply(BrowserReply.Ordinary(ServerEnvelope(envelope.requestId,result),identity))))
                    case _: Operation.Ping => rpc.ordinary(identity,envelope,ready.get).flatMap(result => enqueue(Http.SocketOutput.Reply(BrowserReply.Ordinary(ServerEnvelope(envelope.requestId,result),identity))))
                    case operation =>
                      val selected=if(rpc.isControl(operation)) controlQueue else operations
                      // Refused, the operation ends here: recorded, then answered below as before.
                      selected.tryOffer(envelope).flatMap(accepted => if(accepted) IO.unit else recorded(identity,envelope,IO.raiseError(DomainError("unavailable","socket operation queue is full"))).void)
                  }
                }
              }).handleErrorWith { case d: DomainError => error(envelope.requestId,d); case _ => error(envelope.requestId,DomainError("unavailable","operation failed")) }
      }
    }
    // Bound a complete message before defragmentation; control frames may be interleaved.
    partial <- Ref.of[IO,Option[ByteVector]](None)
    fragment = (bytes: ByteVector,last: Boolean,continuation: Boolean) => partial.get.flatMap { previous =>
      val prefix=previous.getOrElse(ByteVector.empty)
      def reject(reason: String) = error(new UUID(0,0),DomainError("protocol-error",reason))
      if(previous.isDefined!=continuation) reject("invalid fragmentation")
      else if(bytes.size>math.min(config.maxBodyBytes,Http.socketFrameBytes)-prefix.size) reject("frame too large")
      else if(last) partial.set(None) *> message(prefix ++ bytes)
      else partial.set(Some(prefix ++ bytes))
    }
    receive = (frame: WebSocketFrame) => closed.get.ifM(IO.unit,IO.defer {
      frame match {
        case WebSocketFrame.Binary(data,last) => fragment(data,last,false)
        case WebSocketFrame.Continuation(data,last) => fragment(data,last,true)
        case _: WebSocketFrame.Close => close(normalCloseCode,None)
        case _: WebSocketFrame.Ping => enqueue(Http.SocketOutput.Frame(WebSocketFrame.Pong()))
        case _: WebSocketFrame.Pong => IO.unit
        case _ => error(new UUID(0,0),DomainError("protocol-error","binary UEBA frames required"))
      }
    })
    tick = Stream.awakeEvery[IO](liveness.tick).evalMap { _ => closed.get.ifM(IO.unit,IO.monotonic.flatMap { now =>
      IO.blocking(auth.browser(cookie(r))).attempt.flatMap {
        case Left(d: DomainError) if d.code=="unauthorized" => error(new UUID(0,0),d)
        case Left(_) =>
          // A bare retryable close cannot overtake Hello with an ordinary, not-yet-negotiated error frame.
          IO(logger.error("session verification failed")) *> close(retryableCloseCode,None)
        case Right(_) => negotiated.get.flatMap { ready =>
          if(ready.isEmpty && now-opened>liveness.hello) close(retryableCloseCode,None)
          else if(ready.isEmpty) IO.unit
          else heartbeat.get.flatMap {
            case Some((_,_,deadline)) if now>deadline => close(retryableCloseCode,None)
            case Some(_) => IO.unit
            case None => if(liveness.pingWindow(now-opened)) { val id=UUID.randomUUID(); val nonce=Wire.secret(); heartbeat.set(Some((id,nonce,now+liveness.pongWithin))) *> send(ServerEnvelope(id,Result.Ping(nonce))) } else IO.unit
          }
        }
      }
    }) }.drain
    outgoing = Stream.resource(connectionLease(connectionId,cleanup,closed)).flatMap { case (connection,_) =>
      val ordinary=Stream.fromQueueUnterminated(operations).evalMap(envelope => execute(envelope,connection,false)).drain
      val control=Stream.fromQueueUnterminated(controlQueue).evalMap(envelope => execute(envelope,connection,true)).drain
      val workers=Stream.emits(List.fill(BrowserControlAdmission.socketWorkers)(control)).parJoin(BrowserControlAdmission.socketWorkers)
      val frames=Stream.fromQueueUnterminated(queue).evalMap {
        case Http.SocketOutput.Frame(frame) => IO.pure(Some(frame))
        case Http.SocketOutput.Reply(reply) =>
          val id=reply match {
            case BrowserReply.Ordinary(envelope,_) => envelope.requestId
            case BrowserReply.CommittedLogout(envelope) => envelope.requestId
            case BrowserReply.Control(envelope) => envelope.requestId
            case BrowserReply.McpRead(handle) => handle.requestId
            case BrowserReply.McpCatalog(id) => id
          }
          val render=negotiated.get.flatMap { version => rpc.materialize(reply,IO.blocking(auth.browser(cookie(r))),version.getOrElse(Wire.versions.current),protocol) }
          val admitted=reply match {
            case _: BrowserReply.Ordinary | _: BrowserReply.CommittedLogout | _: BrowserReply.Control => render
            case _ => controls.run(render)
          }
          admitted.map(bytes => Some(WebSocketFrame.Binary(ByteVector.view(bytes)): WebSocketFrame)).handleErrorWith {
              case d: DomainError if d.code!="unavailable" => error(id,d).as(None)
              case _ => IO(logger.error("delivery authorization unavailable")) *> close(retryableCloseCode,None).as(None)
            }
      }.unNone.interruptWhen(ending.get.as(Right(()): Either[Throwable,Unit]))
      val terminal=Stream.eval(ending.get).flatMap { ending =>
        val failure=Stream.emits(ending.failure.toList).evalMap(envelope => negotiated.get.map(version => WebSocketFrame.Binary(ByteVector.view(protocol.encodeServer(version.getOrElse(Wire.versions.current),envelope))): WebSocketFrame))
        failure ++ Stream.emit(WebSocketFrame.Close(ending.code,"chronicle").fold(throw _,identity))
      }
      // Erase runs before awaiting a JDBC-backed ordinary worker's cancellation.
      (frames ++ terminal).onFinalize(close(normalCloseCode,None)).concurrently(ordinary).concurrently(workers).concurrently(tick)
    }.onFinalize(closed.set(true))
    response <- ws.withDefragment(false).withOnClose(close(normalCloseCode,None)).build(outgoing,_.evalMap(receive))
  } yield response

}

object Http {
  val sessionTtlHeader = "X-Chronicle-Session-Ttl-Seconds"
  /** The header of the public versions route that names the Archive reader (see [[archiveReader]]). */
  val archiveReaderHeader = "X-Chronicle-Archive-Reader"
  /** The Archive reader a process serves, as a client is told (the Hello's `archiveReader`): one word for each of the two
    * readers `search.index` selects. */
  def archiveReader(search: SearchDoor.Settings): String = search match {
    case SearchDoor.LegacyIndex => "legacy"
    case _: SearchDoor.SharedIndex => "shared"
  }
  private[chronicle] def withArchiveReader(result: Result,search: SearchDoor.Settings): Result = result match {
    case Result.Hello(versions,user) => Result.HelloWithArchiveReader(versions,user,archiveReader(search))
    case other => other
  }
  val loginBodyBytes = 16*1024
  val mcpBodyBytes = 64*1024
  val jobsPath = "/api/jobs/v1"
  /** Under this path every request is the Models view's, where the wiring mounts it (`ModelsPlane`). */
  val modelsSpace = "/api/models/"
  /** The plane's fixed codes of a refusal that this server answers in its own words (`ModelsPlane.Refusals`); its
    * fourth, `internal`, and any other are answered 500. */
  val modelsNotFound = "not-found"
  val modelsInvalid = "invalid"
  val modelsUnavailable = "unavailable"
  private def mounted(models: ModelsMount): Boolean = models match {
    case _: ModelsMount.Mounted => true
    case _: ModelsMount.Absent => false
  }
  val jobBodyBytes = 64*1024
  /** On a job-route preview of Retry failed: the windows its selection still has to annotate, which is not known. */
  val windowsToAnnotateHeader = "X-Chronicle-Windows-To-Annotate"
  val unknownWindows = "unknown"
  val socketFrameBytes = 64*1024
  val accountPrefix = "/api/account/v1"
  val accountScopesHeader = "X-Account-Scopes"
  val allAccountScopes = "all"
  // Bucket of requests whose socket peer is unknown: they share one address window.
  val unknownPeer = "unknown"
  /** The reverse proxy in front of Chronicle is local: only a loopback peer may name the client address. */
  def loopback(peer: String): Boolean = try java.net.InetAddress.ofLiteral(peer).isLoopbackAddress catch { case _: IllegalArgumentException => false }
  def retryAfterSeconds(wait: java.time.Duration): Long = math.max(1L,wait.getSeconds+(if(wait.getNano>0) 1L else 0L))
  /** The storage failures of a store the request may find available again (restart-robustness spec §5 B7): it cannot take
    * the request now, or this process's access to it is closing. REST answers 503 `unavailable` with Retry-After
    * [[unavailableRetryAfterSeconds]]. */
  private[chronicle] val unavailableClasses: Set[StorageFailureClass] = Set(StorageFailureClass.Unavailable,StorageFailureClass.Closed)
  def databaseUnavailable(error: Throwable): Boolean = StorageFailure.classOf(error).exists(unavailableClasses)
  /** The store refused the unit because it changes more than the store takes in one unit of work
    * (StorageFailureClass.UnitTooLarge): the request is answered `too-large`, 413 over REST, and is not made again. */
  def tooLarge(error: Throwable): Boolean = StorageFailure.classOf(error).contains(StorageFailureClass.UnitTooLarge)
  private[chronicle] val tooLargeFailure: DomainError = DomainError("too-large","the request changes more than the store takes in one unit of work")
  val unavailableRetryAfterSeconds = 5L
  /** What the socket answers an operation that failed. */
  private def socketFailure(error: Throwable): DomainError = error match {
    case d: DomainError => d
    // A unit too large for the store fails again as it is: the operation's final answer, as over REST.
    case _ if tooLarge(error) => tooLargeFailure
    case _ => DomainError("unavailable","operation failed")
  }
  /** How a socket's operation ended, for its record: `ok`, or the code of the failure it is answered. */
  private def socketOutcome(ended: Either[Throwable,BrowserReply]): String = ended match {
    case Left(error) => socketFailure(error).code
    case Right(BrowserReply.Ordinary(ServerEnvelope(_,Result.Error(failure)),_)) => failure.code
    case Right(_) => OperationRecord.ok
  }
  final case class WebRoot(path: Option[String])
  /** `hello` bounds the wait for Hello, a Ping is due every `pingEvery` and its Pong within `pongWithin`; the session is rechecked every `tick`. */
  final case class SocketLiveness(hello: FiniteDuration,pingEvery: FiniteDuration,pongWithin: FiniteDuration,tick: FiniteDuration) {
    require(tick.toNanos>0 && pingEvery.toNanos%tick.toNanos==0,"pingEvery must be a whole number of ticks")
    /** A Ping is eligible during the tick-wide window that starts at each multiple of `pingEvery` after the connection opened. */
    def pingWindow(sinceOpened: FiniteDuration): Boolean = sinceOpened.toNanos/tick.toNanos%(pingEvery.toNanos/tick.toNanos)==0
  }
  object SocketLiveness {
    val production: SocketLiveness = SocketLiveness(10.seconds,20.seconds,10.seconds,1.second)
  }
  private enum SocketOutput {
    case Reply(value: BrowserReply)
    case Frame(value: WebSocketFrame)
  }
  private final case class SocketClose(code: Int,failure: Option[ServerEnvelope])
}
