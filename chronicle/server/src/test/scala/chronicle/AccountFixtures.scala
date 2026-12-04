package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.api.*
import io.circe.Json
import java.nio.file.{Files,Path}
import java.util.UUID
import ponygirls.auth.{AccountJson,AccountReply,AccountRequest,CookieEffect,Totp}

/** What the contract cases of the accounts arrange through a process's `Auth` (ContractStore.auth), the same on every
  * store: sign-ins, configured tokens with their token files, a declaration with the imperative accounts switched on,
  * and imperative accounts made through the account dispatcher's operations, never planted. */
object AccountFixtures {
  /** The password of the users of Fixtures.config. */
  val password = "synthetic"
  /** The password of the imperative accounts the cases make. */
  val imperativePassword = "synthetic imperative"
  private val totpSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val client = "192.0.2.251"
  val everyScope: List[Scope] = List(Scope.Ingest,Scope.Read,Scope.Raw)
  /** A sign-in as the legacy route makes it: the secret of the session of `login`, or the sign-in's refusal raised.
    * `presented`: the session the request presents, which an imperative account's sign-in replaces. */
  def signIn(auth: Auth,login: String,password: String = password,presented: Option[String] = None): String =
    Fixtures.admitted(attempt => Auth.established(auth.legacyLogin(attempt,LoginRequest(login,password),presented)))._2
  /** A sign-in as the account route makes it while the imperative accounts are off (Auth.accountLogin): the user it
    * answers and the secret of the session, or the sign-in's refusal raised. */
  def routeSignIn(auth: Auth,login: String,password: String = password): (ponygirls.auth.AccountUser,String) = Fixtures.admitted(attempt => auth.accountLogin(attempt,login,password))
  /** A browser session of `login`, resolved: its secret and its identity. */
  def session(auth: Auth,login: String): (String,Identity) = { val secret=signIn(auth,login); (secret,auth.browser(secret)) }
  /** A file that holds `text`, readable by its owner alone, as a token file and a key file must be. */
  private def secretFile(prefix: String,text: String): Path = {
    val file=Files.createTempFile(prefix,".secret")
    Files.setPosixFilePermissions(file,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
    Files.writeString(file,text)
    file
  }
  /** A configured token of `owner` with a secret of its own in a token file of its own: the token and its secret. */
  def configured(owner: String,scopes: List[Scope] = List(Scope.Read),secret: String = Wire.secret()): (StaticTokenConfig,String) =
    (StaticTokenConfig(UUID.randomUUID(),owner,"configured",scopes,secretFile("chronicle-contract-token-",secret).toString),secret)
  /** Gives the configured token another secret: what its file holds from now on. */
  def rotate(token: StaticTokenConfig,secret: String): Unit = { Files.writeString(Path.of(token.tokenFile),secret); () }
  /** A password hash file of another password than the fixture's. */
  def anotherPassword(): String = { val file=Files.createTempFile("chronicle-contract-","-password"); Files.writeString(file,Password.hash("another synthetic".toCharArray)); file.toString }
  /** The refusal of `body`, a DomainError, or none when it returned. */
  def refusal(body: => Any): Option[DomainError] = try { body; None } catch { case refused: DomainError => Some(refused) }
  val sessionRefused: Option[DomainError] = Some(DomainError("unauthorized","session expired or revoked"))
  val bearerRefused: Option[DomainError] = Some(DomainError("unauthorized","invalid agent credential"))
  /** `config` with the imperative accounts switched on: a key file of its own, sign-up open and without approval, and
    * `a` the administrator the switch requires. */
  def switchedOn(config: Config): Config = config.copy(
    accounts=Some(AccountsConfig(true,Some(secretFile("chronicle-contract-accounts-",Wire.secret()).toString),SignupConfig(true,false,AccountsConfig.defaultMaxUsers),EnrollmentConfig(false,AccountsConfig.defaultEnrollmentTtlSeconds),None,Nil)),
    users=config.users.map(user => user.copy(admin=user.id=="a")))
  /** A name for an imperative account of one case. */
  def username(): String = "u"+UUID.randomUUID().toString.take(8)
  /** The account dispatcher of the process of `auth` (ImperativeAccountApi over Auth.imperative), as Http wires it,
    * with an account plane of its own for each request: no request waits in another's window. `auth` declares the
    * imperative accounts switched on. */
  final class Dispatcher(auth: Auth) {
    private val access=auth.accounts.getOrElse(throw DomainError("test","the account dispatcher needs the imperative accounts switched on"))
    /** One request of the dispatcher: `session` is the presented cookie, resolved as the route resolves it; `actor` the
      * account the request's `X-Account-Actor` names. */
    def request(method: String,path: String,body: Option[Json],session: Option[String],actor: Option[String]): AccountReply = AccountPlane.resource(auth.accounts,auth.declared,auth.clock).use { plane =>
      plane.api.handle(Some(access.settings),access.declared,auth.imperative(access),
        AccountRequest(method,path,body,actor.map(AccountJson.actor).toVector,session.flatMap(auth.accountSession),session,client))
    }.unsafeRunSync()
    /** The reply to a sign-in by the dispatcher's `POST /login`, as the account route makes it while the imperative
      * accounts are on (Auth.dispatchedLogin): a configured login is handed back to the configured sign-in, any other
      * is the imperative core's. `presented`: the session the request presents. */
    def signInReply(login: String,password: String,presented: Option[String] = None): AccountReply = AccountPlane.resource(auth.accounts,auth.declared,auth.clock).use { plane =>
      plane.limiter.signIn(client)(attempt => auth.dispatchedLogin(plane.api,attempt,access,
        AccountRequest("POST","/login",Some(Json.obj("login"->Json.fromString(login),"password"->Json.fromString(password))),Vector.empty,None,presented,client)))(_ => true)
    }.unsafeRunSync().fold(_ => throw DomainError("test","a sign-in window of its own refused its first attempt"),identity)
    /** `signInReply`, taken: the secret of the session it established. */
    def signIn(login: String,password: String,presented: Option[String] = None): String = established("a sign-in",signInReply(login,password,presented))
    private def done(what: String,reply: AccountReply): AccountReply = { Check(reply.status==200,"test",s"$what was to be taken: ${reply.status} ${reply.body.noSpaces}"); reply }
    private def established(what: String,reply: AccountReply): String = done(what,reply).cookie match {
      case CookieEffect.Set(secret) => secret
      case CookieEffect.Keep => throw DomainError("test",s"$what was to establish a session")
    }
    /** The reply to a sign-up of `name` with the fixture's credentials. */
    def signUpReply(name: String): AccountReply = {
      val code=Totp.code(Totp.decodeSecret(totpSecret).get,Totp.stepAt(auth.clock.instant()))
      request("POST","/signup",Some(Json.obj("username"->Json.fromString(name),"email"->Json.fromString(s"$name@example.test"),"password"->Json.fromString(imperativePassword),
        "totpSecret"->Json.fromString(totpSecret),"totpCode"->Json.fromString(code),"requireTotp"->Json.False)),None,None)
    }
    /** A sign-up without approval: the account is active at once. The secret of its session. */
    def signUp(name: String): String = established("a sign-up",signUpReply(name))
    /** An administrator's disabling or enabling of an imperative account, by the administrator's session. */
    def setEnabled(administrator: String,session: String,name: String,enabled: Boolean): Unit =
      { done("an administrator's change",request("POST",s"/admin/users/$name/enabled",Some(Json.obj("enabled"->Json.fromBoolean(enabled))),Some(session),Some(administrator))); () }
    /** An account's own switch of its second factor to required: the core ends every other session of the account
      * and writes no user's row. By a code of the step after the current one: the sign-up spent the current step's,
      * and the core takes a code of the step before, of the current one and of the next, each once. */
    def requireTotp(name: String,session: String): Unit = {
      val code=Totp.code(Totp.decodeSecret(totpSecret).get,Totp.stepAt(auth.clock.instant())+1)
      done("a second factor made required",request("POST","/profile/totp-required",Some(Json.obj("required"->Json.True,"totp"->Json.fromString(code))),Some(session),Some(name))); ()
    }
    /** An account's change of its own password: the secret of the session the change answers with. */
    def changePassword(name: String,session: String,current: String,replacement: String): String =
      established("a password change",request("POST","/profile/password",Some(Json.obj("currentPassword"->Json.fromString(current),"newPassword"->Json.fromString(replacement))),Some(session),Some(name)))
  }
}
