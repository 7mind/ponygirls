package blabber.auth

import blabber.domain.{ConfigFault, Syntax}
import ponygirls.auth.{AccountFailure, AccountSnapshot, AccountUser, DeclaredDirectory, ImperativeSettings}
import ponygirls.auth.boundary.{ConfigRefusal, ConfiguredTokens, DeclaredIdRules, DeclaredIdentityConfig, DeclaredUserConfig, DeclaredUsers, DigestRead,
  DigestReader, ImperativeAccountsConfig, ImperativeConfig, KeyFilePolicy, OriginPolicy, SignInConfig, SignInSettings}
import ponygirls.auth.sso.{SignInConfigFault, SignInConfigReason, SignInProviders}
import ponygirls.runtime.CheckedIO

/** `auth` of the configuration (design 4.2): Haystack's shape and key style for the shared account module, and Blabber's
  * `reinstatedIds`, the declared ids the operator states return to the principal they named before (design 4.3).
  * `sso`: `auth.accounts.sso`, provider sign-in as the file states it, or none. `identities`: the `identities` of the
  * users, each with its user's id, in the order of the file. */
final case class AuthConfig(users: Vector[DeclaredUserConfig], reinstatedIds: Vector[String], cookieSecure: Boolean, allowedHosts: Vector[String],
  allowedOrigins: Vector[String], insecureHttpOrigins: Vector[String], accounts: ImperativeAccountsConfig, sso: Option[SignInConfig] = None,
  identities: Vector[DeclaredIdentityConfig] = Vector.empty)

/** One loaded configuration of the accounts: what every account decision and every caller is judged against while it is
  * the published one. The declared users come from the shared loader with Blabber's id rule (`DeclaredIdRules.Blabber`),
  * digests read once per load (`DigestRead.Snapshot`), from regular files in production; `imperative` is
  * present exactly while `auth.accounts.enabled` is on. */
final class BlabberAuth private (val config: AuthConfig, val users: Vector[AccountUser], val declared: DeclaredDirectory,
    val imperative: Option[ImperativeSettings], val configured: ConfiguredTokens, val originPolicy: OriginPolicy) extends AccountSnapshot[BlabberAuth] {
  def reinstated: Set[String] = config.reinstatedIds.toSet
  /** A reload that changes neither the configuration nor the declared directory leaves an admitted decision standing. */
  def unchangedIn(current: BlabberAuth): Boolean = (current eq this) || (current.config == config && current.declared == declared)
}

object BlabberAuth {
  /** Bound into the associated data of every encrypted second-factor secret of imperative accounts. */
  val ServiceName = "blabber"
  /** A person's display name is shown in rosters and copied onto participants: plain text of at most this many characters. */
  val MaxDisplayNameChars = 64

  private def fail(member: String, what: String): Nothing = throw ConfigFault(s"invalid configuration: $member ($what)")
  /** The member and a fixed text for each refusal of the shared loaders; never a value. */
  private def refused(refusal: ConfigRefusal): Nothing = refusal match {
    case ConfigRefusal.MalformedOrigin => fail("auth.allowedOrigins", "invalid origin")
    case ConfigRefusal.NonCanonicalOrigin => fail("auth.allowedOrigins", "not a canonical origin")
    case ConfigRefusal.InsecureOriginNotDedicated => fail("auth.insecureHttpOrigins", "an insecure origin needs a dedicated allowed HTTP authority")
    case ConfigRefusal.NoUsers => fail("auth.users", "at least one user required")
    case ConfigRefusal.DuplicateUserId => fail("auth.users.id", "duplicate user id")
    case ConfigRefusal.DuplicateLogin => fail("auth.users.login", "duplicate login")
    case ConfigRefusal.InvalidPasswordCredentials => fail("auth.users.login", "login and passwordHashFile go together, for a user of type human")
    case ConfigRefusal.InvalidLogin => fail("auth.users.login", "invalid login")
    case ConfigRefusal.InvalidPasswordFile => fail("auth.users.passwordHashFile", "unreadable or invalid password hash")
    case ConfigRefusal.InvalidUser => fail("auth.users", "invalid id or type")
    case ConfigRefusal.NoCredentials => fail("auth.users", "a user without a token or a login")
    case ConfigRefusal.DuplicateTokenId => fail("auth.users.tokens.id", "duplicate token id")
    case ConfigRefusal.InvalidTokenId => fail("auth.users.tokens.id", "invalid token id")
    case ConfigRefusal.UnreadableCredentialFile => fail("auth.users.tokens.hashFile", "unreadable credential file")
    case ConfigRefusal.MalformedCredentialFile => fail("auth.users.tokens.hashFile", "malformed credential file")
    case ConfigRefusal.DigestAssignedTwice => fail("auth.users.tokens.hashFile", "one digest for two tokens")
    case ConfigRefusal.AccountsFlagsWithoutSwitch => fail("auth.accounts", "signup and enrollment require enabled")
    case ConfigRefusal.AccountsKeyFile => fail("auth.accounts.keyFile", "an absolute runtime path outside the Nix store required")
    case ConfigRefusal.AccountsIssuer => fail("auth.accounts.issuer", "required while enabled")
    case ConfigRefusal.AccountsAdmin => fail("auth.accounts", "requires an enabled declared administrator")
  }
  private def configured[A](result: Either[ConfigRefusal, A]): A = result.fold(refused, identity)
  /** A refusal of the shared loader of provider sign-in: its member as the file spells it, under `auth.accounts` for
    * the block and under `auth` for a user's identities, and a fixed text for the reason. The names an unknown one
    * was looked for among (the configured providers, the kinds of the process, the allowed origins) are told. */
  private def refused(fault: SignInConfigFault): Nothing =
    fail((if (fault.member.startsWith("users.")) "auth." else "auth.accounts.") + fault.member, fault.reason match {
      case SignInConfigReason.Required => "required"
      case SignInConfigReason.Forbidden => "not allowed here"
      case SignInConfigReason.Malformed => "malformed"
      case SignInConfigReason.OutOfRange => "out of range"
      case SignInConfigReason.Duplicate => "given twice"
      case SignInConfigReason.Unreadable => "unreadable or invalid file"
      case SignInConfigReason.NotAssertable => "the provider does not assert it"
      case SignInConfigReason.Unknown(known) => "unknown; known: " + known.mkString(", ")
    })

  def load(config: AuthConfig): BlabberAuth = withDigests(config, DigestReader.Bounded)

  /** A process without identity providers (the developer's local server): provider sign-in cannot be configured. */
  private[blabber] def withDigests(config: AuthConfig, digests: DigestReader): BlabberAuth = loaded(config, digests, None)
  /** `providers`: the registry of the process, which builds the providers of `auth.accounts.sso` at every load: a
    * provider whose settings and secret are unchanged stays the instance it was. */
  private[blabber] def withDigests(config: AuthConfig, digests: DigestReader, providers: SignInProviders[CheckedIO]): BlabberAuth =
    loaded(config, digests, Some(providers))

  private def loaded(config: AuthConfig, digests: DigestReader, providers: Option[SignInProviders[CheckedIO]]): BlabberAuth = {
    configured(DeclaredUsers.identities(config.users))
    config.users.foreach { user =>
      if (user.displayName.isEmpty || !Syntax.plainText(user.displayName, MaxDisplayNameChars)) fail("auth.users.displayName", "1 to 64 characters without control characters")
    }
    if (config.reinstatedIds.distinct.size != config.reinstatedIds.size || !config.reinstatedIds.forall(_.matches(Syntax.UserId)))
      fail("auth.reinstatedIds", "unique account ids")
    val policy = configured(OriginPolicy.load(config.allowedHosts, config.allowedOrigins, config.insecureHttpOrigins, config.cookieSecure))
    // The shared directory refuses an administrator that is not a person with a login.
    val declared = try configured(DeclaredUsers.load(config.users, DeclaredIdRules.Blabber, DigestRead.Snapshot, digests))
      catch { case _: AccountFailure => fail("auth.users.admin", "an administrator is a person of type human with a login") }
    val settings = try configured(ImperativeConfig.settings(ServiceName, Some(config.accounts), declared.directory, KeyFilePolicy.NormalizedPath, digests))
      catch { case _: AccountFailure => fail("auth.accounts", "invalid imperative account settings or key file") }
    val imperative = providers match {
      case Some(registry) => SignInSettings.load(settings, config.sso, config.identities, declared.directory, config.allowedOrigins,
        KeyFilePolicy.NormalizedPath, digests, registry).fold(refused, identity)
      case None =>
        if (config.sso.nonEmpty) fail("auth.accounts.sso", "this process has no identity providers")
        if (config.identities.nonEmpty) fail("auth.users.identities", "this process has no identity providers")
        settings
    }
    new BlabberAuth(config, declared.users, declared.directory, imperative, declared.tokens, policy)
  }
}
