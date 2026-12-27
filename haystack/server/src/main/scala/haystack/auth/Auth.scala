package haystack.auth

import haystack.domain.{Fault, Principal, QualifiedId}
import java.net.URI
import ponygirls.auth.{AccountRefused,AccountSnapshot,AccountUser,AccountToken,DeclaredDirectory,ImperativeSettings,PersistentCookie,Secrets}
import ponygirls.auth.boundary
import ponygirls.auth.boundary.{BoundaryRefused,CanonicalOrigin,ConfigRefused,ConfigRefusal,CookieValue,CredentialAccept,CredentialSelection,DeclaredIdRules,DeclaredUsers,
  DigestRead,DigestReader,ExactCredentialFile,ImperativeConfig,KeyFilePolicy,OriginPolicy,PresentedHeaders,Refusal,RequestAuthority,SecureAttribute,SessionCookie,SessionCookies,
  DeclaredIdentityConfig,IdentityConfig,SignInConfig,SignInSettings}
import ponygirls.auth.sso.{SignInConfigFault,SignInConfigReason,SignInProviders}
import ponygirls.runtime.CheckedIO

final case class TokenConfig(id: String, hashFile: String)
/** One element of a user's `identities`: an identity of the provider `provider` that signs this declared user in. */
final case class UserIdentityConfig(provider: String, scope: Option[String], subject: String)
final case class UserConfig(id: String, userType: String, displayName: String, tokens: Vector[TokenConfig],
  login: Option[String] = None, passwordHashFile: Option[String] = None, enabled: Boolean = true, admin: Boolean = false,
  identities: Vector[UserIdentityConfig] = Vector.empty)
/** `auth.accounts` (design §6.1): imperative accounts. Absent means the master switch is off. `sso`: provider sign-in
  * as the file states it; absent means it is off. */
final case class AccountsConfig(enabled: Boolean, keyFile: Option[String], signup: SignupConfig, enrollment: EnrollmentConfig,
  issuer: Option[String], reservedUsernames: Vector[String], sso: Option[SignInConfig] = None)
final case class SignupConfig(enabled: Boolean, requireApproval: Boolean, maxUsers: Int)
final case class EnrollmentConfig(enabled: Boolean, ttlSeconds: Long)
final case class RateLimit(windowMs: Long, max: Int) {
  require(windowMs > 0 && max > 0, "invalid rate limit")
}
final case class AuthConfig(activityProjectId: String, users: Vector[UserConfig], cookieSecure: Boolean = true,
  allowedHosts: Vector[String] = Vector.empty, allowedOrigins: Vector[String] = Vector.empty,
  insecureHttpOrigins: Vector[String] = Vector.empty, rateLimit: Option[RateLimit] = None, accounts: Option[AccountsConfig] = None) {
  /** Compiled once per configuration value; a reload or `copy` makes a new value and so a new policy. */
  private[haystack] lazy val originPolicy: OriginPolicy = OriginPolicy.deferred(allowedHosts, allowedOrigins, insecureHttpOrigins, cookieSecure)
}

/** Haystack's failure codes and messages for the refusals of the shared boundary (`ponygirls.auth.boundary`). */
private[haystack] object Refused {
  def fault(refusal: Refusal): Fault = refusal match {
    case Refusal.DisallowedHost => Fault("forbidden", "disallowed host")
    case Refusal.AmbiguousOrigin => Fault("forbidden", "ambiguous origin")
    case Refusal.DisallowedOrigin => Fault("forbidden", "disallowed origin")
    case Refusal.OriginHostMismatch => Fault("forbidden", "origin/host mismatch")
    case Refusal.SameOriginProofMissing => Fault("forbidden", "missing or invalid origin")
    case Refusal.BrowserSessionRequired => Fault("unauthorized", "browser session required")
    case Refusal.CookieNotAccepted => Fault("unauthorized", "cookie not accepted")
    case Refusal.DuplicateSessionCookie => Fault("ambiguous-credentials", "duplicate session cookies")
    case Refusal.AmbiguousCredentials => Fault("ambiguous-credentials", "ambiguous credentials")
    case Refusal.InvalidCredentials => Fault("unauthorized", "invalid credentials")
    case Refusal.AmbiguousHost => Fault("forbidden", "ambiguous host or fetch metadata")
    case Refusal.QueryParameters => Fault("bad-envelope", "query parameters are not supported")
    case Refusal.JsonRequired => Fault("bad-envelope", "application/json required")
    case Refusal.BodyTooLarge => Fault("too-large", "body too large")
    case Refusal.BodyOnGet => Fault("bad-envelope", "GET must not have a body")
    case Refusal.EmptyObjectRequired => Fault("bad-envelope", "empty object required")
    case Refusal.OriginRequired => Fault("forbidden", "Origin required")
    case Refusal.OneContentTypeRequired => Fault("bad-envelope", "one Content-Type required")
  }
  def fault(refusal: ConfigRefusal): Fault = Fault("config", refusal match {
    case ConfigRefusal.MalformedOrigin => "invalid origin"
    case ConfigRefusal.NonCanonicalOrigin => "invalid canonical origin"
    case ConfigRefusal.InsecureOriginNotDedicated => "insecure origins require a dedicated allowed HTTP authority"
    case ConfigRefusal.NoUsers => "at least one user required"
    case ConfigRefusal.DuplicateUserId => "duplicate user id"
    case ConfigRefusal.DuplicateLogin => "duplicate login"
    case ConfigRefusal.InvalidPasswordCredentials => "invalid password credentials"
    case ConfigRefusal.InvalidLogin => "invalid login"
    case ConfigRefusal.InvalidPasswordFile => "invalid password credential file"
    case ConfigRefusal.InvalidUser => "invalid user"
    case ConfigRefusal.NoCredentials => "user has no credentials"
    case ConfigRefusal.DuplicateTokenId => "duplicate token id"
    case ConfigRefusal.InvalidTokenId => "invalid token id"
    case ConfigRefusal.UnreadableCredentialFile => "unreadable credential file"
    case ConfigRefusal.MalformedCredentialFile => "malformed credential file"
    case ConfigRefusal.DigestAssignedTwice => "digest assigned twice"
    case ConfigRefusal.AccountsFlagsWithoutSwitch => "accounts.signup and accounts.enrollment require accounts.enabled"
    case ConfigRefusal.AccountsKeyFile => "accounts.keyFile must be an absolute runtime path"
    case ConfigRefusal.AccountsIssuer => "accounts.issuer required"
    case ConfigRefusal.AccountsAdmin => "accounts require an enabled declarative admin"
  })
  /** What a process that has no providers of sign-in says of a configuration that states provider sign-in. */
  val SignInUnavailable: Fault = Fault("config", "auth.accounts.sso: not available in this process")
  /** A refusal of the loader of provider sign-in: the member as the file spells it under `auth`, and why. No value
    * of the configuration is in it: what a member may be is listed only where the list is the program's own (the
    * kinds of providers this process has, the members and the words a kind's settings take), never where it is the
    * configuration's (the configured providers, the allowed origins). */
  def fault(refused: SignInConfigFault): Fault = {
    val member = if (refused.member.startsWith("users.")) "auth." + refused.member else "auth.accounts." + refused.member
    // By the loader's own member, before the prefix: a declared user's id may hold any of these words.
    val own = refused.member.matches("""sso\.providers\[\d+\]\.(kind|settings(\..*)?)""")
    Fault("config", member + ": " + (refused.reason match {
      case SignInConfigReason.Required => "required"
      case SignInConfigReason.Forbidden => "not allowed here"
      case SignInConfigReason.Malformed => "malformed"
      case SignInConfigReason.OutOfRange => "out of range"
      case SignInConfigReason.Duplicate => "given twice"
      case SignInConfigReason.Unreadable => "unreadable file"
      case SignInConfigReason.NotAssertable => "not asserted by the provider"
      case SignInConfigReason.Unknown(known) if own => "unknown; known: " + known.mkString(", ")
      case SignInConfigReason.Unknown(_) => "unknown"
    }))
  }
  /** The `Fault` of a shared refusal; any other error unchanged. */
  def asFault(error: Throwable): Throwable = error match {
    case BoundaryRefused(refusal) => fault(refusal)
    case ConfigRefused(refusal) => fault(refusal)
    case AccountRefused(refusal) => AccountService.fault(refusal)
    case other => other
  }
  def apply[A](body: => A): A = try body catch {
    case BoundaryRefused(refusal) => throw fault(refusal)
    case ConfigRefused(refusal) => throw fault(refusal)
  }
  def configured[A](result: Either[ConfigRefusal, A]): A = result.fold(refusal => throw fault(refusal), identity)
}

object Tokens {
  private[haystack] def validate(token: String): Unit =
    if (!Secrets.canonical(token)) throw Fault("unauthorized", "invalid credentials")
  def hash(token: String): String = {
    validate(token)
    Secrets.digest(token)
  }
  def readToken(path: String): String = {
    val token = Refused.configured(ExactCredentialFile.read(path, 43, "[A-Za-z0-9_-]{43}"))
    if (!Secrets.canonical(token)) throw Refused.fault(ConfigRefusal.MalformedCredentialFile)
    token
  }
  def readDigest(path: String): String = Refused.configured(DigestReader.Bounded.read(path))
}

/** `users` are the declarative users; `imperative` exists only while the master switch `auth.accounts.enabled` is on. */
final class Auth private(val config: AuthConfig, val users: Vector[AccountUser], val declared: DeclaredDirectory,
  val imperative: Option[ImperativeSettings], val configured: boundary.ConfiguredTokens) extends AccountSnapshot[Auth] {
  /** Configured tokens only: an imperative user has none. */
  def configuredTokens(owner: String): Vector[AccountToken] = configured.listed(owner)
  def authenticate(token: String): Option[Principal] = configured.authenticate(token).map(t => Principal(t.userId, t.userType, t.tokenId))
  /** A reload that changes neither the configuration nor the declared directory leaves an admitted decision standing. */
  def unchangedIn(current: Auth): Boolean = (current eq this) || (current.config == config && current.declared == declared)
}
object Auth {
  /** Service name bound into the associated data of every encrypted TOTP secret. */
  val ServiceName = "haystack"
  private def declaredUser(user: UserConfig): boundary.DeclaredUserConfig =
    boundary.DeclaredUserConfig(user.id, user.userType, user.displayName, user.tokens.map(t => boundary.DeclaredTokenConfig(t.id, t.hashFile)),
      user.login, user.passwordHashFile, user.enabled, user.admin)
  private def accounts(a: AccountsConfig): boundary.ImperativeAccountsConfig =
    boundary.ImperativeAccountsConfig(a.enabled, a.keyFile, a.signup.enabled, a.signup.requireApproval, a.signup.maxUsers,
      a.enrollment.enabled, a.enrollment.ttlSeconds, a.issuer, a.reservedUsernames)
  def load(config: AuthConfig): Auth = withDigests(config, DigestReader.Bounded)

  /** Without the providers of sign-in: a configuration that states provider sign-in is refused. */
  private[haystack] def withDigests(config: AuthConfig, digests: DigestReader): Auth = loaded(config, digests, None)
  /** `providers`: the registry of the command, which builds the providers of `auth.accounts.sso` and keeps them from
    * one load to the next. */
  private[haystack] def withDigests(config: AuthConfig, digests: DigestReader, providers: SignInProviders[CheckedIO]): Auth = loaded(config, digests, Some(providers))
  private def loaded(config: AuthConfig, digests: DigestReader, providers: Option[SignInProviders[CheckedIO]]): Auth = {
    QualifiedId.encodeComponent(config.activityProjectId)
    val users = config.users.map(declaredUser)
    // The origin checks run between the user-id checks and the remaining user checks, as before the move.
    Refused.configured(DeclaredUsers.identities(users))
    Refused.configured(config.originPolicy.checked)
    val declared = Refused.configured(DeclaredUsers.load(users, DeclaredIdRules.Haystack, DigestRead.Snapshot, digests))
    val imperative = Refused.configured(ImperativeConfig.settings(ServiceName, config.accounts.map(accounts), declared.directory, KeyFilePolicy.LiteralStorePrefix, digests))
    val signIn = config.accounts.flatMap(_.sso)
    val identities = config.users.flatMap(user => user.identities.map(identity => DeclaredIdentityConfig(user.id, identity.provider, IdentityConfig(identity.scope, identity.subject))))
    val settings = providers match {
      case Some(registry) => SignInSettings.load(imperative, signIn, identities, declared.directory, config.allowedOrigins, KeyFilePolicy.LiteralStorePrefix, digests, registry)
        .fold(refused => throw Refused.fault(refused), identity)
      case None => if (signIn.nonEmpty || identities.nonEmpty) throw Refused.SignInUnavailable else imperative
    }
    new Auth(config, declared.users, declared.directory, settings, declared.tokens)
  }
}

object Origin {
  def port(uri: URI): Int = CanonicalOrigin.port(uri)
  def authority(uri: URI): String = CanonicalOrigin.authority(uri)
  def canonical(value: String): URI = Refused.configured(CanonicalOrigin.parse(value))
  def requestAuthority(host: String): URI = Refused(RequestAuthority.parse(host))
}
final case class RequestHeaders(host: String, authorization: Vector[String] = Vector.empty, cookie: Vector[String] = Vector.empty,
  origin: Vector[String] = Vector.empty, fetchSite: Option[String] = None, accountRequest: Vector[String] = Vector.empty) {
  def presented: PresentedHeaders = PresentedHeaders(host, authorization, cookie, origin, fetchSite, accountRequest)
}
final case class Authenticated(principal: Principal, token: String, cookie: Boolean, secureCookie: Boolean) {
  override def toString:String=s"Authenticated($principal,<redacted>,$cookie,$secureCookie)"
}
final case class Presented(token:String,cookie:Boolean,secureCookie:Boolean) {
  override def toString:String=s"Presented(<redacted>,$cookie,$secureCookie)"
}
/** Haystack's cookie names and origin policy over the shared transport rules (`ponygirls.auth.boundary`). */
object Sessions {
  val SecureName = "__Host-haystack"
  val PlainName = "haystack-dev"
  private[haystack] val Cookies = SessionCookies(SecureName, PlainName, CookieValue.Trimmed)
  val MaxAge: Long = PersistentCookie.maxAgeSeconds
  def name(secure: Boolean): String = Cookies.name(secure)
  def serialize(token: Option[String], secure: Boolean): String = SessionCookie.serialize(name(secure), token, secure, SecureAttribute.Last)
  def cookie(headers: RequestHeaders, cookieName: String): Option[String] = Refused(SessionCookie.select(headers.cookie, cookieName, Cookies.value))
  def secure(config: AuthConfig, headers: RequestHeaders): Boolean = Refused(config.originPolicy.secureCookie(headers.presented))
  def validateTransport(config: AuthConfig, headers: RequestHeaders): Unit = Refused(config.originPolicy.validateTransport(headers.presented))
  def csrf(config: AuthConfig, headers: RequestHeaders): Unit = Refused(config.originPolicy.csrf(headers.presented))
  /** Sent by the shared account module (shared/account-web/account-client.js) with every account-plane request. */
  val AccountRequestHeader = OriginPolicy.AccountRequestHeader
  val AccountRequestValue = OriginPolicy.AccountRequestValue
  /** `OriginPolicy.accountTransport`: on an opted-in plain-HTTP origin, a GET proves same origin with the account request header. */
  def accountTransport(config:AuthConfig,headers:RequestHeaders,safeRead:Boolean):Unit=
    Refused(config.originPolicy.accountTransport(headers.presented, safeRead, Cookies))
  def resolve(config: AuthConfig, headers: RequestHeaders, mutate: Boolean = false, mcp: Boolean = false): Presented = {
    val selected = select(config, headers, mutate, mcp)
    Presented(selected.secret, selected.cookie, selected.secureCookie)
  }
  private[auth] def select(config: AuthConfig, headers: RequestHeaders, mutate: Boolean, mcp: Boolean): boundary.Presented = {
    val accept = if (mcp) CredentialAccept.BearerOnly else CredentialAccept.BearerOrCookie
    Refused(CredentialSelection.resolve(config.originPolicy, Cookies, headers.presented, accept, mutate))
  }
}
