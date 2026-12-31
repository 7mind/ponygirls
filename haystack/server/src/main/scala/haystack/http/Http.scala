package haystack.http

import cats.effect.{IO,Ref,Deferred,SyncIO}
import cats.syntax.all.*
import fs2.{Chunk,Stream}
import haystack.{api,domain}
import haystack.domain.Fault
import haystack.auth.*
import haystack.{ItemApi,RetrievalApi,SharedSessions}
import haystack.application.FindService
import haystack.query.{SearchInput,SearchSort,Search}
import baboon.runtime.shared.BaboonBinCodec
import ponygirls.runtime.{CheckedIO,UebaHttp}
import ponygirls.retrieval.ModelsHttp
import org.http4s.*
import org.http4s.dsl.io.*
import org.http4s.server.websocket.WebSocketBuilder2
import org.http4s.websocket.WebSocketFrame
import org.typelevel.ci.CIString
import org.typelevel.vault.Key
import io.circe.Json
import ponygirls.auth.{AccountFailure,CallerReads,Captured,ClientAddress}
import ponygirls.auth.boundary.{CredentialAccept,SecureAttribute}
import ponygirls.auth.http4s.{AccountPlane,AccountPlaneSettings,ActorRule,CallerRoute,RequestAmbiguity,RouteCredential,ServiceCallerSettings,ServiceCallers}
import ponygirls.storage.{StorageFailure,StorageFailureClass}
import scala.concurrent.duration.*
import java.nio.file.{Files,Path}

/** Transport owns credentials and bounded decoding only. All mutation and
  * search semantics live in the application/repository shared with MCP. */
final class Http(getAuth:()=>Auth,service:ItemApi,hub:LiveHub,webRoot:Option[Path],retrieval:RetrievalApi,accounts:AccountService,models:Option[haystack.ServingModels],
  finder:FindService[CheckedIO],access:RequestAccess[CheckedIO],tools:Mcp) {
  private val limiter=new RateLimiter
  /** The principal a route authenticated for the response it returns. The access log labels its row with it and looks
    * the caller up itself only for a response without one. */
  private val authenticatedPrincipal:Key[domain.Principal]=Key.newKey[SyncIO,domain.Principal].unsafeRunSync()
  private def all(r:Request[IO],name:String):Vector[String]=r.headers.headers.filter(_.name==CIString(name)).map(_.value).toVector
  private def headers(r:Request[IO]):RequestHeaders=RequestHeaders(all(r,"Host").headOption.getOrElse(""),all(r,"Authorization"),all(r,"Cookie"),all(r,"Origin"),all(r,"Sec-Fetch-Site").headOption,all(r,Sessions.AccountRequestHeader))
  private val noReferrer=Header.Raw(CIString("Referrer-Policy"),"no-referrer")
  private val noStore=Header.Raw(CIString("Cache-Control"),"no-store")
  private def mcpJson(status:Status,value:Json):Response[IO]=Response[IO](status).withEntity(value.noSpaces).putHeaders(Header.Raw(CIString("Content-Type"),"application/json"),noStore,noReferrer)
  private def projected(status:Status,value:Json):Response[IO]=UebaHttp.projected(status,value).putHeaders(noReferrer)
  private def ok[A](codec:BaboonBinCodec[A],value:A):Response[IO]=UebaHttp.response(Status.Ok,codec,value).putHeaders(noReferrer)
  /** Opt in before any handler can take effect. In particular a client that cannot read the receipt must not write. */
  private def endpoint(r:Request[IO],hasBody:Boolean=false)(operation: =>IO[Response[IO]]):IO[Response[IO]]=
    if(!UebaHttp.accepts(r)) IO.pure(UebaHttp.notAcceptable)
    else if(hasBody && !UebaHttp.hasBodyType(r)) IO.pure(UebaHttp.unsupportedMediaType)
    else handled(operation)
  private def body[A](r:Request[IO],refused:Http.RefusedBody,codec:BaboonBinCodec[A]):IO[IO[A]]=
    boundedBody(r,Wire.MaxBodyBytes,refused,Wire.request(codec,_))
  /** Whether the request's sender waits for `100 Continue` before it sends the body (RFC 9110, 10.1.1). The HTTP
    * server never sends that interim response: such a sender sends its body when it has waited long enough by its own
    * measure, or not at all. */
  private def expectsContinue(r:Request[IO]):Boolean=all(r,"Expect").flatMap(_.split(",")).exists(_.trim.equalsIgnoreCase(Http.ContinueExpectation))
  /** The body of a request, at most `maxBytes`: a longer one is refused as `too-large`, and nothing of it is kept or
    * parsed. What becomes of the rest of a refused body is the caller's choice (`refused`).
    *
    * `RefusedBody.Dropped`, for a request whose identity was admitted: before that answer the rest is read and
    * dropped, because the HTTP server ends a connection whose request body was not read to its end, which resets a
    * sender that is still sending and can cost it the answer. That reading ends with the body, or at
    * `Http.refusedBodyBound` or at `Http.BodyTimeout`, and the answer is `too-large` however it ended. Two refusals
    * are answered at once, the body unread: a declared length beyond the bound (the connection may end under its
    * sender), and a declared length beyond `maxBytes` of a sender that waits for `100 Continue`, which is not sending.
    *
    * `RefusedBody.Unread`, for a request that no identity precedes: a declared length beyond `maxBytes` is refused at
    * once, and of a body without one nothing is read beyond the byte that passes `maxBytes`.
    *
    * In two steps, which the checks of a request's identity keep apart. The outer effect is what the request's head
    * alone decides, without a read and without a wait: the refusals of a query and of a declared length that is
    * refused unread are raised by it. Its result is the reading of the body, which is a wait. */
  private def boundedBody[A](r:Request[IO],maxBytes:Int,refused:Http.RefusedBody,parse:Array[Byte]=>A):IO[IO[A]]=IO {
    if(r.uri.query.nonEmpty) throw Fault("bad-envelope","query parameters are not supported")
    // The most that is read of the body.
    val readable=refused match {
      case Http.RefusedBody.Dropped=>Http.refusedBodyBound(maxBytes)
      case Http.RefusedBody.Unread=>maxBytes.toLong
    }
    if(r.contentLength.exists(declared=>declared>readable || declared>maxBytes && expectsContinue(r))) throw Fault("too-large","body too large")
    // The body so far, never more than `maxBytes` of it: a piece is joined only if it fits. None once the body is
    // refused. One pass: the server's body cannot be read a second time for the rest.
    IO.ref(Option.unless(r.contentLength.exists(_>maxBytes))(Chunk.empty[Byte])).flatMap { kept=>
      // One byte beyond what is read says that the body goes on.
      r.body.take(readable+1).chunks.foreach(chunk=>kept.update(_.filter(_.size+chunk.size<=maxBytes).map(_++chunk))).compile.drain.timeout(Http.BodyTimeout)
        .handleErrorWith(error=>kept.get.flatMap(unrefused=>IO.raiseWhen(unrefused.nonEmpty)(error))) *> kept.get.map {
          case None=>throw Fault("too-large","body too large")
          case Some(bytes)=>parse(bytes.toArray)
        }
    }
  }
  /** The callers of Haystack's own routes: either credential, no actor header; `/mcp` takes a bearer token only and
    * refuses a session cookie before any lookup. Haystack's ambiguity rule (its `version` counts `Host` headers) and the
    * credential alone, with exactly the reads of `AccountService.resolve`. */
  private val callers=new ServiceCallers[Auth,Captured](accounts.shared,ServiceCallerSettings[Auth,Captured](_.config.originPolicy,Sessions.Cookies,
    SecureAttribute.Last,RequestAmbiguity.FirstHostClassCookie,CallerReads.CredentialOnly))
  private def route(mutate:Boolean,mcp:Boolean):CallerRoute=
    CallerRoute(if(mcp)CredentialAccept.BearerOnly else CredentialAccept.BearerOrCookie,RouteCredential.Either,mutate,ActorRule.NotRequired)
  /** Initial auth admits bounded body work only. Dispatch must use the same
    * still-current identity/transport after that asynchronous read completes. */
  private def revalidate(r:Request[IO],captured:Authenticated,mutate:Boolean=false,mcp:Boolean=false):IO[Authenticated]=
    accounts.caller(callers.recheck(r,route(mutate,mcp),AccountService.captured(captured)))
  private def version(r:Request[IO]):Unit={
    val offered=all(r,"X-Haystack-Version")
    if(offered.size>1 || offered.exists(_!=Wire.versions.current)) throw Fault("version-mismatch","unsupported API version")
    if(all(r,"Host").size!=1) throw Fault("forbidden","ambiguous host")
    if(r.uri.query.nonEmpty) throw Fault("bad-envelope","query parameters are not supported")
  }
  /** The identity that admits a request, before its body and handler. */
  private def admitted(r:Request[IO],mutate:Boolean):IO[Authenticated]=IO.defer {
    version(r)
    accounts.caller(callers.admit(r,route(mutate,mcp=false))).flatTap(resolved=>IO(limiter.check(resolved.principal,getAuth().config.rateLimit)))
  }
  /** `current` is the last check before an answer: its principal labels the log row. */
  private def labelled(response:Response[IO],current:Authenticated):Response[IO]=response.withAttribute(authenticatedPrincipal,current.principal)
  /** `current` is the last check before delivery: its principal labels the log row and its browser session is renewed. */
  private def delivered(response:Response[IO],current:Authenticated):Response[IO]=
    callers.renewed(labelled(response,current),AccountService.captured(current))
  /** The check that follows a wait. When `waited` has its outcome, a failure as well as a result, the captured
    * identity is checked once more. A failure of that check is raised: it is the answer (a caller revoked meanwhile
    * is unauthorized), whatever the outcome was, and no later check replaces it. Otherwise a failure of `waited` is
    * answered by `failed`, as it would have been without the check, with the label of its log row and without a
    * renewal of the session; and a result goes on to `succeeded`, with the identity of this check. */
  private def afterWait[A](r:Request[IO],captured:Authenticated,mutate:Boolean,mcp:Boolean)(waited:IO[A])(failed:Throwable=>Response[IO])(succeeded:(A,Authenticated)=>IO[Response[IO]]):IO[Response[IO]]=
    access.afterWait(waited.attempt.map(Right(_)))(SharedSessions.checked(revalidate(r,captured,mutate,mcp))).rethrow.flatMap { (outcome,current)=>
      outcome.fold(error=>IO.pure(labelled(failed(error),current)),succeeded(_,current))
    }
  /** A body, then a handler that waits (a read, a write): two waits, each followed by its check ([[afterWait]]). The
    * handler is given the body only after the check that follows the reading; its result is rendered, or its failure
    * answered, only after the check that follows the handler. A caller revoked meanwhile is unauthorized, whatever
    * `render` or a failure would answer. What the request's head alone refuses of its body is no wait: it is raised
    * before the reading, and no check follows it. */
  private def authedResult[B,A](r:Request[IO],codec:BaboonBinCodec[B],mutate:Boolean)(f:(Authenticated,B)=>IO[A])(render:A=>Response[IO]):IO[Response[IO]]=endpoint(r,hasBody=true) {
    admitted(r,mutate).flatMap(resolved=>body(r,Http.RefusedBody.Dropped,codec).flatMap(reading=>afterWait(r,resolved,mutate,mcp=false)(reading)(failure)((input,_)=>
      afterWait(r,resolved,mutate,mcp=false)(IO.defer(f(resolved,input)))(failure)((result,current)=>IO(delivered(render(result),current))))))
  }
  /** A body, then a handler that waits and renders its own response. */
  private def authed[B](r:Request[IO],codec:BaboonBinCodec[B],mutate:Boolean=false)(f:(Authenticated,B)=>IO[Response[IO]]):IO[Response[IO]]=authedResult(r,codec,mutate)(f)(identity)
  /** A handler that cannot wait: its response follows the check that admitted the request without any wait, so that
    * check is also the one before delivery. */
  private def authedPure(r:Request[IO])(f:Authenticated=>Response[IO]):IO[Response[IO]]=endpoint(r) {
    admitted(r,mutate=false).map(resolved=>delivered(f(resolved),resolved))
  }
  /** A body, then a handler that cannot wait: the check after the body is the one before delivery, also where the
    * body's reading failed. */
  private def authedBodyPure[B](r:Request[IO],codec:BaboonBinCodec[B])(f:B=>Response[IO]):IO[Response[IO]]=endpoint(r,hasBody=true) {
    admitted(r,mutate=false).flatMap(resolved=>body(r,Http.RefusedBody.Dropped,codec).flatMap(reading=>afterWait(r,resolved,mutate=false,mcp=false)(reading)(failure)((input,current)=>IO(delivered(f(input),current)))))
  }
  private def status(code:String):Status=code match {
    case "unauthorized"|"ambiguous-credentials"=>Status.Unauthorized
    case "forbidden"=>Status.Forbidden
    case "not-found"=>Status.NotFound
    case "conflict"|"replay-conflict"=>Status.Conflict
    case "rate-limited"=>Status.TooManyRequests
    case "too-large"=>Status.PayloadTooLarge
    case "unavailable"=>Status.ServiceUnavailable
    case _=>Status.BadRequest
  }
  /** A failure of the store itself is answered by its class alone ([[Http.storeFailure]]), whatever the backend
    * names it. `unavailable` does not say whether a write took effect: a client that wrote sends the same request
    * again, under the same request id, and is answered with the recorded outcome if the write took effect (an
    * unknown outcome) or is decided afresh if it did not (another writer committed first). A failure without a class
    * (the JDBC runtime's, the ClickHouse engine's `store-unavailable`) is `unavailable` too. */
  private def problem(error:Throwable):api.Failure={
    val (code,spans,current)=error match {
      case f:AccountFailure=>(if(f.code=="config")"unavailable"else f.code,List.empty[api.Span],None)
      case f:Fault if f.code=="config"=>("unavailable",List.empty[api.Span],None)
      case f:Fault=>(f.code,List.empty[api.Span],f.currentRevision.map(_.toInt))
      case _:ponygirls.retrieval.RetrievalError=>("unavailable",List.empty[api.Span],None)
      case f:StorageFailure=>(Http.storeFailure(f),List.empty[api.Span],None)
      case q:haystack.query.InvalidQuery=>("invalid-query",q.diagnostics.map(d=>api.Span(d.message,d.span.start,d.span.end)).toList,None)
      case _:haystack.query.InvalidCursor=>("invalid-cursor",List.empty[api.Span],None)
      case _=>("unavailable",List.empty[api.Span],None)
    }
    // Never send raw exception text (SQL, paths, submitted documents, secrets); a typed retrieval reason has a fixed text.
    val message=error match {
      case ponygirls.retrieval.RetrievalError(_,_,Some(reason))=>reason.text
      case _=>code.replace('-',' ')
    }
    api.Failure(code,message,spans,current)
  }
  private def failure(error:Throwable):Response[IO]={
    val value=problem(error)
    UebaHttp.response(status(value.code),api.Failure.codecUeba,value).putHeaders(noReferrer)
  }
  private def modelsFailure(error:Throwable):Response[IO]={
    val value=problem(error)
    projected(status(value.code),Wire.encode(api.Failure.codecJson,value))
  }
  private def handled(operation: =>IO[Response[IO]]):IO[Response[IO]]=IO.defer(operation).handleError(e=>failure(e))
  /** A failure of the `/mcp` route itself: a JSON-RPC error under the code's status. */
  private def mcpFailure(error:Throwable):Response[IO]={
    val code=error match{case f:AccountFailure=>f.code;case f:Fault if f.code=="config"=>"unavailable";case f:Fault=>f.code;case f:StorageFailure=>Http.storeFailure(f);case _=>"unavailable"}
    mcpJson(status(code),Json.obj("jsonrpc"->Json.fromString("2.0"),"id"->Json.Null,"error"->Json.obj("code"->Json.fromInt(if(code=="unauthorized"||code=="ambiguous-credentials") -32001 else -32000),"message"->Json.fromString(code))))
  }
  /** Haystack's account failure codes: the shared refusals as Haystack's `Fault`s, then the account protocol's codes. */
  private def accountCode(raw:Throwable):String={
    val category=Refused.asFault(raw) match {
      case e:AccountFailure=>e.code
      case e:Fault=>e.code
      case e:StorageFailure=>Http.storeFailure(e)
      case _=>"unavailable"
    }
    category match {
      case "bad-envelope"=>"invalid"
      case "ambiguous-credentials"=>"unauthorized"
      case "invalid"|"unauthorized"|"forbidden"|"not-found"|"conflict"|"rate-limited"|"too-large"=>category
      case _=>"unavailable"
    }
  }
  /** The socket peer, or the right-most `X-Forwarded-For` element when the peer is the local reverse proxy. */
  private def clientAddress(r:Request[IO]):String=
    ClientAddress.resolve(r.remoteAddr.fold(Http.UnknownPeer)(_.toString),all(r,"X-Forwarded-For"),peer=>scala.util.Try(java.net.InetAddress.ofLiteral(peer).isLoopbackAddress).getOrElse(false))
  /** The shared account plane with Haystack's origin policy, cookies, responses, failure codes, application-log
    * security events (exactly the shared field allowlist), live-socket ends, per-principal rate limit and log label. */
  private val accountPlane=new AccountPlane[Auth](accounts.shared,AccountPlaneSettings[Auth](
    current=getAuth,origins=_.config.originPolicy,cookies=Sessions.Cookies,cookieOrder=SecureAttribute.Last,respond=projected,failureCode=accountCode,
    status=status,audit=event=>IO.println(Json.obj(event.fields.map((name,value)=>name->Json.fromString(value))*).noSpaces),endSession=hub.endSession,
    clientAddress=clientAddress,admitted=a=>limiter.check(AccountService.principal(a.authority),getAuth().config.rateLimit),
    delivered=(response,a)=>response.withAttribute(authenticatedPrincipal,AccountService.principal(a.authority)),bodyTimeout=Http.BodyTimeout,
    retryAfterOn503=true))
  /** The answer to a refusal of the models' plane, in Haystack's own codes: a path or a method the plane does not
    * have is no operation of this server; a store that failed and an answer that failed otherwise are both
    * `unavailable`, as every failure that is no refusal is answered here (`failure`). The plane has told the log of
    * the second. The plane's fourth code, `invalid`, is of a query string alone, and no request with one reaches the
    * plane: the admission refuses it first (`version`: `bad-envelope`). */
  private def modelsRefused(code:String):Response[IO]=modelsFailure(code match {
    case "not-found"=>Fault("not-found","unknown API operation")
    case "unavailable"|"internal"=>Fault("unavailable","models unavailable")
  })
  /** The shared plane of the dashboard's Models view (`/api/models/`), on a store that keeps the models' readings;
    * without one the path is no operation of this server, and the routes answer it as any unknown one.
    *
    * Who reads: every signed-in user of the dashboard, and nobody else. The plane's own `authorized` admits whatever
    * it is given, because it is given only what [[modelsRoute]] admitted. */
  private val modelsPlane=models.map(_.plane(ponygirls.retrieval.ModelsPlaneSettings(authorized=_=>IO.unit,respond=projected,refused=modelsRefused,report=line=>IO.println("haystack: "+line))))
  /** A request under `/api/models/`, taken as every handler of Haystack that waits takes its caller, from the same
    * parts: the admission first (`admitted`: the version, the host, no query, one credential, the rate limit); then
    * only a browser session passes (a bearer token is refused before the plane is asked, having read nothing of the
    * readings, as the live socket serves a session only); then the plane's answer, a wait, followed by its check
    * (`afterWait`): a caller revoked while the readings were read is `unauthorized`, whatever was read and also where
    * the read failed. What the view asked for is delivered with the session renewed. A refusal of the plane (it
    * answers one, it does not fail) is answered as a failure that follows a wait is: with the label of its log row
    * and without a renewal.
    *
    * It is not `authed`, which reads a body before its handler: this is the one handler of a GET that waits,
    * and it reads no body. */
  private val modelsRoute:PartialFunction[Request[IO],IO[Response[IO]]]=modelsPlane.fold(PartialFunction.empty[Request[IO],IO[Response[IO]]]) { plane=>
    { case r if plane.routes.isDefinedAt(r)=>IO.defer(admitted(r,mutate=false).flatMap { resolved=>
      access.browser(resolved).rethrow *> afterWait(r,resolved,mutate=false,mcp=false)(IO.defer(plane.routes(r)))(modelsFailure)((answer,current)=>
        IO(if(answer.status.isSuccess) delivered(answer,current) else labelled(answer,current)))
    }).handleError(modelsFailure) }
  }
  def routes(ws:WebSocketBuilder2[IO]):HttpRoutes[IO]={
    val core=HttpRoutes.of[IO](accountPlane.routes.orElse {
    // Encode only after the final identity check, including admission errors and unmounted routes.
    case r if r.uri.path.renderString.startsWith("/api/models/")=>ModelsHttp.serve(r) {
      modelsRoute.applyOrElse(r,(_:Request[IO])=>IO.pure(modelsRefused("not-found")))
    }
    case r @ GET -> Root / "api" / "versions" =>endpoint(r)(IO.pure(ok(api.VersionInfo.codecUeba,Wire.versions)))
    case r @ GET -> Root / "api" / "v1" / "health" =>endpoint(r)(IO.pure(ok(api.Ack.codecUeba,api.Ack(true))))
    case r @ POST -> Root / "api" / "v1" / "login" =>endpoint(r,hasBody=true) {
      IO {version(r);Sessions.validateTransport(getAuth().config,headers(r));Sessions.csrf(getAuth().config,headers(r))} *>
        body(r,Http.RefusedBody.Unread,api.LoginRequest.codecUeba).flatten *> IO.raiseError(Fault("unauthorized","password login required"))
    }
    // A failure of the legacy logout is answered without a check of the identity after it: its transaction refuses
    // by its own checks (a browser session of the captured authority), and a check after such a refusal could replace
    // it with its own failure.
    case r @ POST -> Root / "api" / "v1" / "logout" =>endpoint(r) {
      version(r)
      if(all(r,"Content-Type").nonEmpty) IO.pure(UebaHttp.unsupportedMediaType)
      else {
        val nonempty=if(r.contentLength.exists(_>0)) IO.pure(true) else r.body.take(1).compile.last.map(_.isDefined).timeout(Http.BodyTimeout)
        nonempty.flatMap(present=>IO.raiseWhen(present)(Fault("bad-envelope","logout has no body"))) *> access.logout(headers(r)).rethrow.flatMap { a=>
          hub.endSession(a.token).as(ok(api.Ack.codecUeba,api.Ack(true)).putHeaders(Header.Raw(CIString("Set-Cookie"),Sessions.serialize(None,a.secureCookie))))
        }
      }
    }
    case r @ GET -> Root / "api" / "v1" / "whoami" =>authedPure(r) { a=>ok(api.Identity.codecUeba,Wire.identity(a.principal,getAuth().config.activityProjectId)) }
    case r @ POST -> Root / "api" / "v1" / "get" =>authed(r,api.GetRequest.codecUeba) { (_,input)=>
      service.get(input.key,input.revision.map(_.toLong)).rethrow.map(item=>ok(api.Item.codecUeba,Wire.item(item)))
    }
    case r @ POST -> Root / "api" / "v1" / "put" =>authed(r,api.PutRequest.codecUeba,mutate=true) { (a,input)=>
      service.put(input.key,input.document.json,input.expectedRevision,input.requestId.toString,a.principal).rethrow.map(result=>ok(api.PutResult.codecUeba,api.PutResult(input.key,result.revision.toInt,Wire.metadata(result.metadata),result.replayed)))
    }
    case r @ POST -> Root / "api" / "v1" / "search" =>authed(r,api.SearchRequest.codecUeba) { (_,input)=>
      service.search(SearchInput(input.query,input.project,input.limit,input.cursor,SearchSort(input.sort.field,input.sort.direction))).rethrow.map(result=>ok(api.SearchResult.codecUeba,api.SearchResult(result.items.map(Wire.summary).toList,result.cursor)))
    }
    case r @ POST -> Root / "api" / "v1" / "find" =>authed(r,api.FindRequest.codecUeba) { (_,input)=>
      finder.answer(input.query,input.limit,input.cursor,SearchSort(input.sort.field,input.sort.direction),input.preferRelevance,input.evidence).rethrow.map(answer=>ok(api.FindResult.codecUeba,Wire.found(answer)))
    }
    case r @ POST -> Root / "api" / "v1" / "find-analyze" =>authedBodyPure(r,api.QueryRequest.codecUeba) { input=>
      val diagnostics=FindService.analyze(input.query)
      ok(api.AnalyzeResult.codecUeba,api.AnalyzeResult(diagnostics.isEmpty,diagnostics.map(d=>api.Span(d.message,d.span.start,d.span.end)).toList))
    }
    // `Wire.retrieved` refuses a page with an invalid or incompatible published identity: it renders after the check.
    case r @ POST -> Root / "api" / "v1" / "retrieve" =>authedResult(r,api.RetrieveRequest.codecUeba,mutate=false) { (_,input)=>
      val mode=Wire.retrievalMode(input.mode)
      retrieval.search(input.query,Some(mode),input.project,input.includeArchived,input.offset,input.limit).rethrow
    } { answer=>ok(api.RetrieveResult.codecUeba,Wire.retrieved(retrieval.settings,answer.mode,answer.page)) }
    case r @ GET -> Root / "api" / "v1" / "capabilities" =>authedPure(r) { _=>ok(api.RetrievalCapabilities.codecUeba,Wire.capabilities(retrieval.settings)) }
    case r @ POST -> Root / "api" / "v1" / "history" =>authed(r,api.HistoryRequest.codecUeba) { (_,input)=>
      service.history(input.key).rethrow.map(revisions=>ok(api.HistoryResult.codecUeba,api.HistoryResult(revisions.map(v=>api.RevisionInfo(v.revision.toInt,v.modifiedAt.toString,v.modifiedBy,v.tokenId)).toList)))
    }
    case r @ POST -> Root / "api" / "v1" / "query" / "analyze" =>authedBodyPure(r,api.QueryRequest.codecUeba) { input=>
      val diagnostics=Search.analyze(input.query)
      ok(api.AnalyzeResult.codecUeba,api.AnalyzeResult(diagnostics.isEmpty,diagnostics.map(d=>api.Span(d.message,d.span.start,d.span.end)).toList))
    }
    case r @ POST -> Root / "api" / "v1" / "complete" =>authed(r,api.QueryRequest.codecUeba) { (_,input)=>
      service.completeAt(input.query,input.caret).rethrow.map(values=>ok(api.CompletionResult.codecUeba,api.CompletionResult(values.toList)))
    }
    case r @ POST -> Root / "api" / "v1" / "values" =>authed(r,api.ValuesRequest.codecUeba) { (_,input)=>
      service.values(input.field).rethrow.map(values=>ok(api.ValuesResult.codecUeba,api.ValuesResult(values.toList)))
    }
    case r @ GET -> Root / "api" / "v1" / "live" =>handled {socket(r,ws)}
    case r @ POST -> Root / "mcp" =>IO.defer {
      IO(version(r)) *> accounts.resolve(headers(r),mcp=true).flatMap { a=>
        limiter.check(a.principal,getAuth().config.rateLimit)
        val accept=all(r,"Accept").mkString(",")
        if(!accept.contains("application/json") || !accept.contains("text/event-stream")) throw Fault("bad-envelope","unsupported accept")
        if(all(r,"MCP-Protocol-Version").exists(_!="2025-11-25")) throw Fault("bad-envelope","unsupported MCP version")
        if(!r.contentType.exists(_.mediaType==MediaType.application.json)) throw Fault("bad-envelope","application/json required")
        boundedBody(r,Wire.MaxBodyBytes,Http.RefusedBody.Dropped,Wire.parse).flatMap(reading=>afterWait(r,a,mutate=false,mcp=true)(reading)(mcpFailure)((raw,_)=>
          afterWait(r,a,mutate=false,mcp=true)(tools.handle(a.principal,raw))(mcpFailure)((result,current)=>
            IO.pure(labelled(result.fold(mcpJson(Status.Accepted,Json.Null))(mcpJson(Status.Ok,_)),current)))))
      }
    }.handleError(mcpFailure)
    case r if r.uri.path.renderString=="/mcp"=>IO.pure(mcpJson(Status.MethodNotAllowed,Json.Null).putHeaders(Header.Raw(CIString("Allow"),"POST")))
    case r if r.method==Method.GET && !r.uri.path.renderString.startsWith("/api/")=>handled(static(r))
    case r if r.uri.path.renderString.startsWith("/api/")=>endpoint(r)(IO.pure(failure(Fault("not-found","unknown API operation"))))
  })
    cats.data.Kleisli { request=>
      val start=System.nanoTime()
      core(request).semiflatMap { answer=>
        val refusedMedia=answer.status==Status.NotAcceptable || answer.status==Status.UnsupportedMediaType
        val response=if(refusedMedia) answer.putHeaders(noReferrer) else answer
        val path=request.uri.path.renderString
        val label=if(path=="/mcp") "mcp" else if(path.startsWith("/api/")) AccountPlane.label(request.method,path).orElse(Option.when(modelsRoute.isDefinedAt(request))("models")).orElse(path.split("/").lastOption.filter(Set("login","logout","whoami","get","put","search","find","find-analyze","history","analyze","complete","values","live","retrieve","capabilities","health","versions"))).getOrElse("unknown") else "static"
        // Neither old media nor a sign-in refused by its window should trigger a credential lookup for the log.
        val unlabelled=if(refusedMedia || response.attributes.lookup(AccountPlane.WindowRefusal).nonEmpty) IO.pure(None) else accounts.resolve(headers(request),mcp=label=="mcp").attempt.map(_.toOption.map(_.principal))
        response.attributes.lookup(authenticatedPrincipal).fold(unlabelled)(principal=>IO.pure(Some(principal))).flatMap { principal=>
          val event=Json.obj("requestId"->Json.fromString(java.util.UUID.randomUUID().toString),"route"->Json.fromString(label),"status"->Json.fromInt(response.status.code),"result"->Json.fromString(if(response.status.isSuccess) "ok" else "fault"),"durationMs"->Json.fromLong((System.nanoTime()-start)/1000000)).deepMerge(principal.fold(Json.obj())(p=>Json.obj("userId"->Json.fromString(p.userId),"tokenId"->Json.fromString(p.tokenId))))
          IO.println(event.noSpaces).as(response)
        }
      }
    }
  }
  private def staticNotFound=IO.pure(Response[IO](Status.NotFound).putHeaders(noStore,noReferrer))
  private def static(r:Request[IO]):IO[Response[IO]]=webRoot match {
    case None=>staticNotFound
    case Some(root)=>IO.blocking {
      val base=root.toRealPath();val relative=r.uri.path.renderString.stripPrefix("/")
      val target=base.resolve(if(relative.isEmpty) "index.html" else relative).normalize()
      if(!target.startsWith(base)|| !Files.isRegularFile(target)|| !target.toRealPath().startsWith(base)) None else Some(target)
    }.flatMap {
      case None=>staticNotFound
      case Some(file)=>
        // Fixed account, models and shared-ui entrypoints cannot use normalized mtime/size as content identity.
        val fixedEntry=Http.FixedEntries.contains(file.getFileName.toString) || r.uri.path.renderString.startsWith("/ui/")
        StaticFile.fromPath(fs2.io.file.Path.fromNioPath(file),if(fixedEntry)None else Some(r)).getOrElseF(staticNotFound).map(_.putHeaders(Header.Raw(CIString("Referrer-Policy"),"no-referrer"),Header.Raw(CIString("Cache-Control"),if(file.getFileName.toString.matches("[A-Za-z0-9_.-]+-[A-Za-z0-9_-]{8,}\\.(js|css|woff2?|svg|png|jpg|webp)")) "public, max-age=31536000, immutable" else "no-store")))
    }
  }
  private def upgradeRejection(r:Request[IO]):Option[Response[IO]]={
    def reject(status:Status)=Some(failure(Fault("bad-envelope","invalid websocket handshake")).withStatus(status).putHeaders(Header.Raw(CIString("Sec-WebSocket-Version"),"13")))
    val connection=all(r,"Connection").flatMap(_.split(",")).exists(_.trim.equalsIgnoreCase("upgrade"))
    val protocol=all(r,"Upgrade").exists(_.trim.equalsIgnoreCase("websocket"))
    if(!connection || !protocol || r.httpVersion!=HttpVersion.`HTTP/1.1`)reject(Status.UpgradeRequired)
    else {
      val keys=all(r,"Sec-WebSocket-Key")
      val keyValid=keys.size==1 && keys.head.matches("[A-Za-z0-9+/]{22}==") && scala.util.Try {
        val decoded=java.util.Base64.getDecoder.decode(keys.head)
        decoded.length==16 && java.util.Base64.getEncoder.encodeToString(decoded)==keys.head
      }.getOrElse(false)
      if(all(r,"Sec-WebSocket-Version")!=Vector("13") || !keyValid)reject(Status.BadRequest)else None
    }
  }
  private def socket(r:Request[IO],ws:WebSocketBuilder2[IO]):IO[Response[IO]]=IO.defer {
    version(r);val auth=getAuth();val h=headers(r)
    Sessions.validateTransport(auth.config,h)
    if(h.origin.size!=1 || !auth.config.allowedOrigins.contains(h.origin.head)) throw Fault("forbidden","live origin required")
    // Upgrade is performed even for missing/revoked sessions so the browser
    // receives an authoritative 4401 rather than mistaking an outage for logout.
    upgradeRejection(r) match {
      case Some(response)=>IO.pure(response)
      case None=>
        access.liveCaller(h).rethrow.flatMap { resolution=>
        // This service owns nonce validation. The default builder filters Pong
        // frames, which would otherwise close healthy peers after two heartbeats.
        val upgrade=ws.withFilterPingPongs(false).withHeaders(Headers(Header.Raw(CIString("Cache-Control"),"no-store"),Header.Raw(CIString("Referrer-Policy"),"no-referrer")))
          .withOnNonWebSocketRequest(IO.pure(failure(Fault("bad-envelope","websocket upgrade required")).withStatus(Status.UpgradeRequired)))
          .withOnHandshakeFailure(IO.pure(failure(Fault("bad-envelope","invalid websocket handshake")).putHeaders(Header.Raw(CIString("Sec-WebSocket-Version"),"13"))))
        (resolution.session match {
          case None=>upgrade.build(Stream.emit(WebSocketFrame.Close(4401,"Sign in required").fold(throw _,identity)),_.drain).map(_.putHeaders(Header.Raw(CIString("Cache-Control"),"no-store"),Header.Raw(CIString("Referrer-Policy"),"no-referrer")))
          case Some(a)=>
            Deferred[IO,Option[WebSocketFrame=>IO[Unit]]].flatMap { receiver=>
              val outgoing=Stream.eval(revalidate(r,a)).flatMap { current=>
                Stream.resource(hub.register(current)).flatMap { session=>
                  Stream.eval(liveStreams(session)).flatMap { case(send,receive)=>
                    Stream.eval(receiver.complete(Some(receive))).drain ++ send
                  }
                }
              }.handleErrorWith { error=>
                val code=error match{
                  case f:Fault if Set("unauthorized","ambiguous-credentials","forbidden").contains(f.code)=>4401
                  case _=>1013
                }
                Stream.eval(receiver.complete(None)).drain ++ Stream.emit(WebSocketFrame.Close(code,"haystack").fold(throw _,identity))
              }
              // Resource lifetime is the upgraded stream, not construction of the
              // HTTP response. Failed/non-upgrade handshakes never reserve a slot.
              upgrade.withOnClose(receiver.complete(None).void).build(outgoing,_.evalMap(frame=>receiver.get.flatMap(_.fold(IO.unit)(_(frame)))))
                .map(_.putHeaders(Header.Raw(CIString("Cache-Control"),"no-store"),Header.Raw(CIString("Referrer-Policy"),"no-referrer")))
            }
        }).map(response=>resolution.authenticated.fold(response)(value=>response.withAttribute(authenticatedPrincipal,value.principal)))
    }
    }
  }
  private def liveStreams(session:LiveSession):IO[(Stream[IO,WebSocketFrame],WebSocketFrame=>IO[Unit])]=for {
            nonce<-Ref.of[IO,(scodec.bits.ByteVector,Option[scodec.bits.ByteVector])]((scodec.bits.ByteVector.empty,None))
            pending<-Ref.of[IO,Boolean](false)
            incoming=(frame:WebSocketFrame)=>hub.authorized(session,accounts).flatMap {
              case false=>IO.unit
              case true=>frame match {
                case _ if frame.length>1024=>hub.close(session,1009)
                case WebSocketFrame.Binary(data,true)=>IO.defer {
                  val ping=Wire.request(api.LiveFrame.codecUeba,data.toArray)
                  if(ping.kind!="ping" || ping.nonce.forall(n=>n.isEmpty||n.length>64) || ping.clientTs.forall(!_.isFinite) || ping.serverTs.exists(!_.isFinite)) hub.close(session,1007)
                  else hub.send(session,Wire.live(api.LiveFrame("pong",None,None,ping.nonce,ping.clientTs,Some(System.currentTimeMillis().toDouble))))
                }.handleErrorWith(_=>hub.close(session,1007))
                case p:WebSocketFrame.Pong=>nonce.get.flatMap { case(current,previous)=>if(p.data==current || previous.contains(p.data))pending.set(false)else IO.unit }
                case _:WebSocketFrame.Ping=>hub.send(session,WebSocketFrame.Pong())
                case _:WebSocketFrame.Close=>hub.close(session,1000)
                case _=>hub.close(session,1003)
              }
            }
            heartbeat=Stream.awakeEvery[IO](30.seconds).evalMap { _=>
              hub.authorized(session,accounts).flatMap {
                case false=>IO.unit
                case true=>pending.getAndSet(true).flatMap { wasPending=>
                  if(wasPending) hub.close(session,1001) else {
                    val bytes=new Array[Byte](8);new java.security.SecureRandom().nextBytes(bytes)
                    val fresh=scodec.bits.ByteVector(bytes)
                    nonce.update(old=>(fresh,Some(old._1))) *> hub.send(session,WebSocketFrame.Ping(fresh))
                  }
                }
              }
            }.drain
            outgoing=Stream.repeatEval(hub.take(session)).evalMap { frame=>
              if(frame.isInstanceOf[WebSocketFrame.Close]) IO.pure(frame)
              else hub.authorized(session,accounts).map(ok=>if(ok)frame else WebSocketFrame.Close(4401,"Session revoked").fold(throw _,identity))
            }.takeThrough(!_.isInstanceOf[WebSocketFrame.Close]).concurrently(heartbeat)
  } yield (outgoing,incoming)
}
object Http {
  /** The code of the answer to a failure of the store itself, by its class.
    *
    * `unit-too-large` is `too-large` (413), the reply the API has for a request beyond a size bound of the service:
    * nothing of the unit exists, and the same request sent again is as large. The clients take a 4xx for a final
    * answer (the CLI and the dashboard drop the write they kept for a replay). No request reaches the bound: with the
    * ClickHouse engine's production bounds a unit is one block of 1 048 448 row versions and 256 MiB, and the largest
    * unit a request makes is an item commit, six row versions of Haystack's and two of the index with a document of
    * at most 1 MiB twice among them, about 2.1 MiB by the engine's measure (chunks are staged and do not count);
    * a unit of start-up reads at most 1 000 items of 8 MiB together and writes only the index's rows for 32 of them.
    *
    * `unit-too-long` is `unavailable` (503), as every other failure of the store: what a statement that PostgreSQL
    * ends at `statementTimeoutMs` and a wait for a connection beyond `queueTimeoutMs` are answered
    * (`PostgresTimeBoundsHttpTest`). Nothing of the unit exists, so the request may be sent again, and it succeeds
    * when the store was slow for a while: any request reaches the bound (60 s from a unit's opening read) while the
    * statements of its unit take that long together. A read that is too slow by what it reads is answered so each
    * time, as a statement that always times out is on PostgreSQL: `search`, `find`, `complete` and `values`, in the
    * routes and in the MCP tool `search`, on a store whose current items, with their history until old versions are collected, take
    * the bound to read (every page is read in the one unit, at about 24 ms for 1 000 items of 940 bytes).
    *
    * `outcome-unknown` and `conflict-with-writer` are `unavailable` too. PostgreSQL raises none of the four classes,
    * so its answers are as they were. The account plane answers the same codes, `unavailable` with `Retry-After`; an
    * MCP tool answers them as a tool error, the `/mcp` route itself as a JSON-RPC error under the code's status. */
  private[http] def storeFailure(failure:StorageFailure):String=failure.failureClass match {
    case StorageFailureClass.UnitTooLarge=>"too-large"
    case StorageFailureClass.UnitTooLong|StorageFailureClass.OutcomeUnknown|StorageFailureClass.ConflictWithWriter=>"unavailable"
  }
  /** The files of the two shared web modules, the account pages' and the Models view's, which the dashboard loads
    * under fixed names: each is served whole at every request, whatever validators the request carries. */
  private val FixedEntries=Set("account.js","account-client.js","account-ueba.js","account.css","models.js","models-client.js","models-ueba.js","models.css")
  /** How long a request body may take to arrive. */
  private val BodyTimeout=30.seconds
  /** How much of a body that is refused as too large is read at the most before the refusal is answered, as a
    * multiple of the limit the body was read with. The factor is a judgement, not a measurement: a sender somewhat
    * beyond the limit reads its answer, and a refused request costs the server a bounded read.
    *
    * The bound is on what the handler takes from the body's stream: the bound and one byte more, the byte that says
    * that the body goes on, so that a body that ends exactly at the bound is read to its end and its connection is
    * kept. What the HTTP server has already read into its buffer when the handler stops, at most one piece of its
    * reading, is not counted: it is not the handler's to control. */
  private val RefusedBodyFactor=4
  private def refusedBodyBound(maxBytes:Int):Long=maxBytes.toLong*RefusedBodyFactor
  /** What becomes of the rest of a body that is refused as too large: each reader of a body says which. */
  private enum RefusedBody {
    /** It is read and dropped, up to `refusedBodyBound`, so that a sender that is still sending reads the answer: for
      * a request whose identity was admitted. */
    case Dropped
    /** It is left unread: for a request that no identity precedes. */
    case Unread
  }
  /** The expectation of an `Expect` header that asks for `100 Continue`; it is compared without regard to case. */
  private val ContinueExpectation="100-continue"
  /** Bucket of requests without a socket peer: they share one client address, which is stricter, never weaker. */
  private val UnknownPeer="unknown"
}
private final class RateLimiter {
  private var buckets=Map.empty[(String,String),(Long,Int)]
  def check(principal:domain.Principal,config:Option[RateLimit]):Unit=config.foreach { c=>synchronized {
    val now=System.currentTimeMillis();val key=principal.userId->principal.tokenId
    buckets=buckets.filter(_._2._1>now)
    val (reset,count)=buckets.getOrElse(key,(now+c.windowMs,0))
    if(count>=c.max) throw Fault("rate-limited","rate limit exceeded")
    buckets+=key->(reset,count+1)
  }}
}
