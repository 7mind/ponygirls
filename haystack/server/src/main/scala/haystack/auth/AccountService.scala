package haystack.auth

import cats.effect.IO
import haystack.domain.{Fault,Principal}
import io.circe.Json
import ponygirls.auth.{AccountEvent,AccountIssued,AccountRefusal,AccountRefused,AccountReply,AccountLifecycle,AccountStorage,Authority,BearerSecretPasswords,Captured,DeclarativeAccountService,DeclaredInstallation,IndexingPolicy,IndexingService,ImperativeSettings,LoginAttempt,SignedIn}
import ponygirls.auth.boundary
import ponygirls.auth.boundary.{BoundaryRefused,ConfigRefused}

type AccountView=ponygirls.auth.AccountView
val AccountView=ponygirls.auth.AccountView
type ImperativeRuntime=ponygirls.auth.ImperativeRuntime
val ImperativeRuntime=ponygirls.auth.ImperativeRuntime

/** Haystack's account service: the shared `DeclarativeAccountService` over the account storage of Haystack's storage
  * (its transactions, with Haystack's retained identities), with Haystack's `Fault`s. Every account decision uses
  * the merged directory: the declared users plus, while `auth.accounts.enabled` is on, the active imperative users.
  * Only the shared service's refusals become `Fault`s: a failure of the store is raised as the storage raised it,
  * and the routes answer it by its class (`Http.storeFailure`); a reload whose installation fails so publishes the
  * failure and every request fails closed until a later reload succeeds. */
final class AccountService(storage:AccountStorage,getAuth:()=>Auth,imperative:ImperativeRuntime,indexingPolicy:IndexingPolicy=IndexingPolicy.defaults,
    val audit:AccountEvent=>IO[Unit]=AccountService.audit) {
  private[haystack] val shared=new DeclarativeAccountService[Auth](storage,
    getAuth,imperative,IndexingService.Haystack,indexingPolicy,
    // Without a supplied hash the Home Manager stack derives the operator's browser password from its token: it signs in.
    BearerSecretPasswords.Accepted,DeclaredInstallation.Reconciled,
    // Live sockets end through the account plane's `endSession`, by session secret.
    AccountLifecycle.Unobserved,
    // What an installation's reconciliation ends has no reply to carry its events: they are written as a reply's are.
    Some(audit))
  private def faults[A](operation:IO[A]):IO[A]=operation.adaptError { case refused:AccountRefused=>AccountService.translated(refused) }
  def install(auth:Auth):IO[Unit]=faults(shared.install(auth))
  /** The caller publishes the result itself; Haystack is told nothing (`AccountLifecycle.Unobserved`). */
  def reloaded(next:IO[Auth]):IO[Either[Throwable,Auth]]=shared.reloaded(next,_=>IO.unit)
  def suspended(auth:Auth):IO[Int]=faults(shared.suspended(auth))
  def resolve(headers:RequestHeaders,mutate:Boolean=false,mcp:Boolean=false):IO[Authenticated]=
    faults(shared.resolve(auth=>Sessions.select(auth.config,headers,mutate,mcp))).map(AccountService.authenticated)
  /** A caller of the shared `ServiceCallers` as Haystack's `Authenticated`, their refusals as Haystack's `Fault`s. */
  def caller(captured:IO[Captured]):IO[Authenticated]=
    faults(captured.adaptError { case refused@(_:BoundaryRefused|_:ConfigRefused)=>Refused.asFault(refused) }).map(AccountService.authenticated)
  def live(captured:Authenticated):IO[Boolean]=faults(shared.live(AccountService.captured(captured)))
  def admitting[A](clientAddress:String)(attempt:LoginAttempt=>IO[A])(established:A=>Boolean):IO[Either[java.time.Duration,A]]=
    shared.admitting(clientAddress)(attempt)(established)
  /** Empty when the credential gate is full. */
  def login(attempt:LoginAttempt,login:String,password:String,previous:Option[String]):IO[Option[SignedIn]]=faults(shared.login(attempt,login,password,previous))
  def imperativeLogin(attempt:LoginAttempt,auth:Auth,settings:ImperativeSettings,body:Json,presented:Option[String],clientAddress:String):IO[AccountReply]=
    faults(shared.imperativeLogin(attempt,auth,settings,body,presented,clientAddress))
  def imperativeRequest(auth:Auth,settings:ImperativeSettings,method:String,path:String,body:Option[Json],actor:Vector[String],presented:Option[String],clientAddress:String):IO[AccountReply]=
    faults(shared.imperativeRequest(auth,settings,method,path,body,actor,presented,clientAddress))
  def indexingRequest(auth:Auth,method:String,path:String,body:Option[Json],actor:Vector[String],presented:Option[String],clientAddress:String):IO[AccountReply]=
    faults(shared.indexingRequest(auth,method,path,body,actor,presented,clientAddress))
  def logoutLegacy(captured:Authenticated):IO[Unit]=faults(shared.logout(AccountService.captured(captured),None))
  def logout(captured:Authenticated,actor:Vector[String]):IO[Unit]=faults(shared.logout(AccountService.captured(captured),Some(actor)))
  def account(captured:Authenticated):IO[AccountView]=faults(shared.account(AccountService.captured(captured)))
  def issue(captured:Authenticated,name:String,scopes:Vector[String],actor:Vector[String]):IO[AccountIssued]=faults(shared.issue(AccountService.captured(captured),name,scopes,actor))
  def revoke(captured:Authenticated,id:String,actor:Vector[String]):IO[Unit]=faults(shared.revoke(AccountService.captured(captured),id,actor))
}
object AccountService {
  /** An account event as Haystack writes it: its fields (exactly the shared allowlist) as one JSON object on a line of
    * the standard output. */
  val audit:AccountEvent=>IO[Unit]=event=>IO.println(Json.obj(event.fields.map((name,value)=>name->Json.fromString(value))*).noSpaces)
  /** Haystack's failure codes and messages for the refusals of the shared account service. */
  def fault(refusal:AccountRefusal):Fault=refusal match {
    case AccountRefusal.InvalidCredentials=>Fault("unauthorized","invalid credentials")
    case AccountRefusal.BrowserSessionRequired=>Fault("unauthorized","browser session required")
    case AccountRefusal.AuthorityChanged=>Fault("unauthorized","request authority changed")
    case AccountRefusal.InvalidTokenScopes=>Fault("forbidden","invalid token scopes")
    case AccountRefusal.ConfiguredTokenImmutable=>Fault("forbidden","configured tokens are immutable")
  }
  /** Haystack's `Fault` for a refusal of the shared account service. */
  def translated(refused:AccountRefused):Fault={
    val translated=fault(refused.refusal)
    refused.getSuppressed.foreach(translated.addSuppressed)
    translated
  }
  def principal(authority:Authority):Principal=Principal(authority.userId,authority.userType,authority.tokenId)
  def authenticated(captured:Captured):Authenticated=
    Authenticated(principal(captured.authority),captured.presented.secret,captured.presented.cookie,captured.presented.secureCookie)
  def captured(authenticated:Authenticated):Captured=Captured(Authority(authenticated.principal.userId,authenticated.principal.userType,authenticated.principal.tokenId),
    boundary.Presented(authenticated.token,authenticated.cookie,authenticated.secureCookie))
}
