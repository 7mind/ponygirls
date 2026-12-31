package chronicle
import chronicle.api.*
import java.util.UUID
import java.sql.Connection
import java.nio.file.Path
import cats.effect.{IO,Resource}
import distage.ModuleDef
import ponygirls.runtime.CheckedIO
import ponygirls.auth.{AccountOrigin,AccountUser,AccountToken,AccountIssued,AccountJson,AccountCredential,AccountEvent,AccountSession,AccountFailure,AccountOutcome,AccountRejection,AccountReply,AccountRequest,AttemptLimiter,CredentialGate,DeclarativeLogin,DeclaredDirectory,Derived,FailurePath,IndexingAccountTransactions,ImperativeAccountApi,ImperativeSettings,ImperativeTransactions,LoginAttempt,LoginDecision,PasswordDerivations,PasswordHasher,SignedIn,TotpVault}
import ponygirls.auth.{AccountEffects,AccountInstallation,AccountRules,AccountSql,AccountSqlOperations,BearerForm,OwnerTokens,SignInApi,TokenIds}
import ponygirls.auth.boundary.{DigestReader,KeyFilePolicy,SignInSettings}
import ponygirls.auth.sso.{SignInProviderRegistry,SignInProviders}

/** Outcome of a password login. A rejection of an imperative account is a value: the transaction that counted
  * the failed attempt commits before the caller answers or raises it. */
enum LoginOutcome[+A] {
  case Established(value: A)
  case Rejected(reason: AccountRejection,locked: Option[FailurePath])
}
/** Imperative accounts as configured; exists exactly while the master switch `accounts.enabled` is on. Holds the
  * settings with the TOTP key and the configured users, static until restart like the rest of the configuration. */
final class ImperativeAccess private (val settings: ImperativeSettings,val declared: DeclaredDirectory)
object ImperativeAccess {
  private def settings(config: Config,accounts: AccountsConfig): ImperativeSettings =
    try {
      val keyFile=accounts.keyFile.getOrElse(throw AccountFailure("config"))
      val issuer=accounts.issuer.getOrElse(s"Chronicle (${java.net.URI.create(config.allowedOrigin).getHost})")
      ImperativeSettings(AccountsConfig.service,accounts.signup.enabled,accounts.signup.requireApproval,accounts.enrollment.enabled,accounts.signup.maxUsers,
        java.time.Duration.ofSeconds(accounts.enrollment.ttlSeconds.toLong),issuer,accounts.reservedUsernames.toSet,TotpVault.load(Path.of(keyFile),AccountsConfig.service))
    } catch { case AccountFailure(_) => throw DomainError("config","invalid accounts settings or key file") }
  /** Reads the key file and the password-hash files. Without provider sign-in, as the form below. */
  def load(config: Config): Option[ImperativeAccess] = load(config,DeclaredUsers.directoryOf(DeclaredUsers.declared(config)))
  /** The settings without provider sign-in, whatever the configuration says of it: for a holder that judges sessions
    * and makes none (a store's own [[Credentials]]). */
  private[chronicle] def load(config: Config,declared: => DeclaredDirectory): Option[ImperativeAccess] =
    config.accounts.filter(_.enabled).map(accounts => new ImperativeAccess(settings(config,accounts),declared))
  /** The settings with provider sign-in as the configuration states it, through the shared loader
    * (`SignInSettings.load`), which builds every provider in `providers`, the registry of the process. The one origin
    * is `allowedOrigin`; a provider's secret, trust and assertion files are read through the bounded reader under the
    * rule of the accounts' key file (an absolute path outside the Nix store). A fault is `config` with its member
    * ([[SignInFault]]), as a fault of the key file is. A configuration without the block and without a user's
    * identities is read as by the form above, and `declared` as late. */
  private[chronicle] def load(config: Config,declared: => DeclaredDirectory,providers: SignInProviders[CheckedIO]): Option[ImperativeAccess] = {
    val block=config.accounts.flatMap(_.sso)
    val identities=config.declaredIdentities
    if(block.isEmpty && identities.isEmpty) load(config,declared)
    else {
      val directory=declared
      val active=config.accounts.filter(_.enabled).map(accounts => settings(config,accounts))
      SignInSettings.load(active,block,identities,directory,Vector(config.allowedOrigin),KeyFilePolicy.NormalizedPath,DigestReader.Bounded,providers)
        .fold(fault => throw SignInFault.refusal(fault),_.map(loaded => new ImperativeAccess(loaded,directory)))
    }
  }
}
/** Imperative accounts (when enabled) and indexing administration share the credential admission; every password sign-in,
  * in both modes and on both routes, takes a slot of `limiter`'s per-client window and verifies in `gate` (fix 1). The
  * dispatcher makes the password derivations of its operations between their transactions (`Auth.derivations`), those of
  * signed-in callers in the second bound of the same `gate` (owner decision Q280), which this wiring gets with it. */
final class AccountPlane private (val access: Option[ImperativeAccess],val declared: DeclaredDirectory,val limiter: AttemptLimiter,val gate: CredentialGate,
    val api: ImperativeAccountApi,val signIn: SignInApi,private[chronicle] val browser: BrowserAccess[CheckedIO])
object AccountPlane {
  /** Read the process's declaration here when `Auth` has not read it yet, so both judge by one declaration. */
  def resource(auth: Auth): Resource[IO,AccountPlane] = Resource.eval(IO.blocking(auth.declared)).flatMap { directory =>
    val graph=BrowserAccessModule ++ new ModuleDef {
      make[Auth].fromValue(auth)
      make[DeclaredDirectory].fromValue(directory)
      make[AccountPlane]
    }
    ChronicleInjector().produceGet[AccountPlane](graph).toCats[IO]
  }
}
object DeclaredUsers {
  /** Resolve and validate in declaration order, including disabled users. A refusal aborts the caller's unit. */
  private[chronicle] def load(config: Config,passwords: PasswordHashes): List[DeclaredUser] = config.users.map { user =>
    val credential = passwords.read(user.passwordHashFile).fold(throw _,_.encoded)
    Check(ponygirls.auth.Password.validHash(credential),"config","invalid password hash")
    DeclaredUser(user.id,user.login,user.enabled,user.admin,credential)
  }
  /** The configured users as a start is declared them (ArchiveDeclaration.users). */
  def declared(config: Config): List[DeclaredUser] = load(config,PasswordHashes.Files)
  /** The shared account directory of declared users. */
  def directoryOf(declared: List[DeclaredUser]): DeclaredDirectory = DeclaredDirectory(
    declared.map(user => AccountUser(user.id,"human",user.login,Some(user.login),Some(user.credential),user.enabled,AccountOrigin.Declarative)).toVector,
    declared.collect { case user if user.admin => user.id }.toSet)
}

/** Chronicle on the shared account library (ponygirls.auth), whose tables hold Chronicle's browser sessions since
  * migration 034 (`ponygirls_account_sessions`) and its tokens, issued and configured, since migration 035
  * (`ponygirls_account_tokens`; docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md).
  *
  * '''The rules.''' An installation sweeps (AccountInstallation.Sweeping): a start ends every stored session that is not
  * live under the directory it installs, the sessions of imperative accounts while the master switch is off among them.
  * Of tokens: nothing revokes a token for its owner's state (OwnerTokens.Gated): a token is refused exactly while its
  * owner is not enabled, and works again once the owner is; the library judges that by the directory of the process
  * that checks, and Chronicle, beside it, by the owner's projection row, which a start writes for every process
  * ([[AccountUnits]]). An issued token's id is a random UUID in its canonical text (TokenIds.Uuid), as a configured
  * token's is the UUID its configuration gives. A presented value is looked up as a bearer's secret when it has the form
  * of the secrets the server makes or the characters and the lengths of a token file's secret (StaticTokens.form).
  *
  * '''The scopes''' of a token are texts to the library, which compares none. A token's row keeps Chronicle's typed
  * scopes in the order given and, after them, the text of the job-operation right when the token has it
  * (JobOperations.scope): [[stored]]. Chronicle admits for a token it issues exactly such a list of a request that
  * JobOperations.scopes takes (distinct known scopes, Raw and the job-operation right each only with Read): [[rules]].
  * What a stored list grants is read by [[granted]].
  *
  * '''The effects''' of a unit that serves a request are none: on PostgreSQL the triggers of migration 034 advance the
  * security epoch in the transaction of every removal of a session, whoever removes it, and no change of a token
  * advances an epoch. A start's installation writes the projection in `installing` (PostgresLifecycle). */
private[chronicle] object ChronicleAccounts {
  /** A token's scopes as its row keeps them: the typed scopes in their order, then the job-operation right. */
  def stored(scopes: List[Scope],operateJobs: Boolean): Vector[String] = (scopes.map(_.toString)++Option.when(operateJobs)(JobOperations.scope)).toVector
  /** Whether a list is one that Chronicle writes for a token it issues. */
  private def admitted(scopes: Vector[String]): Boolean = JobOperations.scopes(scopes).exists((typed,operateJobs) => stored(typed,operateJobs)==scopes)
  /** A stored row that Chronicle's typed values cannot carry: a scope that is none of Chronicle's, an id that is no
    * UUID. No row that the server wrote is one. Before the tokens moved, such a row failed the typed decode of its
    * `info` with this refusal, at its resolution and in its owner's list; it still does, at the same two places. */
  private def unreadable: DomainError = DomainError("invalid","invalid payload")
  /** What a stored list grants: its typed scopes in their order, each text read as the typed decode read it, and
    * whether it holds the job-operation right, which is that text exactly and no typed scope. */
  def granted(scopes: Vector[String]): (List[Scope],Boolean) =
    (scopes.filterNot(_==JobOperations.scope).map(text => Scope.parse(text.trim).getOrElse(throw unreadable)).toList,scopes.contains(JobOperations.scope))
  /** A token's id as Chronicle's protocol and receipts name it. */
  def tokenId(id: String): UUID = scala.util.Try(UUID.fromString(id)).getOrElse(throw unreadable)
  /** A token of the library's list in Chronicle's typed form, with the typed scopes of its list (`granted`). */
  def typed(token: AccountToken,scopes: List[Scope]): TokenInfo = TokenInfo(tokenId(token.id),token.name,scopes,token.createdAt.getOrElse(throw unreadable),token.revoked)
  val rules: AccountRules = AccountRules(admitted,TokenIds.Uuid,OwnerTokens.Gated,BearerForm.Also(StaticTokens.form),AccountInstallation.Sweeping)
  /** The same operations for a unit that installs: `effects` is told `installing`. */
  def installing(effects: AccountEffects): AccountSqlOperations = AccountSql.under(rules,effects)
}

/** A mutation's outcome under its receipt: `replayed` when an earlier execution's stored result is returned; `actor` the
  * token that executed it first (None: a browser session). */
final case class Receipted(result: Result,replayed: Boolean,actor: Option[UUID])

/** The account plane of a Chronicle process, over the account units ([[AccountUnits]]) and the owner's mutations
  * ([[OwnerMutations]]): the sign-ins, which are its own; the credentials ([[Credentials]]: the resolutions, the
  * re-check, the renewal, the sign-outs, the token list, the account view, the imperative core); and the rules of the
  * owner's mutations, each in a unit of their port: who may ask an operation, its limits, the refusal it answers, the
  * credential it judges in its unit and what it is charged; with the reads beside them (an owner's groups, receipts
  * and plans), each a unit that only reads of that port. It holds no database: the two public constructors build it
  * on PostgreSQL, with the account units and the owner's mutations of the database, and [[Auth.over]] builds it over
  * other units; such an `Auth` refuses what PostgreSQL alone has, a credential judged on a connection.
  *
  * `jobs`: the budget of job operations by tokens (JobOperations). `clock`: the clock of Chronicle's wiring, which the
  * imperative core's second-factor and lock checks and the account plane's sign-in window read. `providers`: the
  * registry of the identity providers of the process, in which the configuration's providers are built when this
  * `Auth` is made and from which the account plane's sign-in dispatcher takes them; a construction that names none
  * has none ([[Auth.unprovided]]). */
final class Auth private (units: AccountUnits, mutations: OwnerMutations, postgres: Option[PostgresAccountUnits], config: Config, val jobs: JobBudget, val clock: java.time.Clock, passwords: PasswordHashes,
    private[chronicle] val providers: SignInProviders[CheckedIO]) {
  private def this(postgres: PostgresAccountUnits,config: Config,jobs: JobBudget,clock: java.time.Clock,providers: SignInProviders[CheckedIO]) =
    this(postgres,new PostgresOwnerMutations(postgres),Some(postgres),config,jobs,clock,PasswordHashes.Files,providers)
  /** On PostgreSQL: the account units of `db` (PostgresAccountUnits) and the owner's mutations over them
    * (PostgresOwnerMutations). */
  def this(db: Database, config: Config, jobs: JobBudget, clock: java.time.Clock, providers: SignInProviders[CheckedIO]) = this(new PostgresAccountUnits(db),config,jobs,clock,providers)
  def this(db: Database, config: Config, jobs: JobBudget, clock: java.time.Clock) = this(db,config,jobs,clock,Auth.unprovided)
  def this(db: Database,config: Config) = this(db,config,new JobBudget(JobLimits.production,java.time.Clock.systemUTC()),java.time.Clock.systemUTC())
  /** The credentials, over the account units alone: the resolutions, the re-check, the renewal, the sign-outs, the
    * token list, the account view and the imperative core. */
  private val credentials = new Credentials(units,config,clock,passwords,Some(providers))
  /** The account unit of the transaction a caller runs on `c` (PostgresAccountUnits.joined): for the PostgreSQL code
    * that judges a credential inside a transaction of its own. */
  private def joined(c: Connection): AccountUnit = postgres.getOrElse(Auth.postgresOnly("a credential judged on a connection")).joined(c)
  /** Present exactly while the master switch is on. */
  val accounts: Option[ImperativeAccess] = credentials.accounts
  /** The declared users as this process has them (Credentials.declared): every unit of this process judges a session
    * by them. */
  lazy val declared: DeclaredDirectory = credentials.declared
  /** The merged directory of a unit: the declared users and, while the master switch is on, the active imperative
    * accounts. One read. */
  private def directory(unit: AccountReading): Vector[AccountUser] = credentials.directory(unit)
  private def credential(i: Identity): AccountCredential = Credentials.credential(i)
  private def tokenCredential(i: Identity): Option[AccountCredential] = Credentials.tokenCredential(i)
  private def revoked: DomainError = Credentials.revoked
  private def accountToken(token: ListedToken,operateJobs: Boolean,all: Boolean): AccountToken = Credentials.accountToken(token,operateJobs,all)
  // The sign-ins: Auth's own, each in units of the account units with its derivations between them. Nothing outside
  // Auth reaches a password verification past its admission: `configuredAccountLogin` and `configuredFallback` are
  // private.
  private val allScopes = Credentials.allScopes
  /** A configured login takes the library's declared sign-in; while imperative accounts are on, any other login is
    * decided by the imperative core, without a TOTP code. Neither verifies a password in the unit (owner decision
    * Q266): `derived` holds the derivations made before it began, and a login that needs another raises
    * `DerivationRequired` before anything is written. The caller lets that end the unit, inside
    * `Auth.derivations.blocking`, which makes the derivation with no unit open and runs a new one. */
  private def decide[A](unit: AccountUnit,derived: Derived,loginName: String,password: String,previous: Option[String])(configured: => A)(imperativeUser: SignedIn => A): LoginOutcome[A] =
    accounts.fold(LoginDecision.NotImperative)(access => credentials.imperative(unit,access,derived).login(loginName,password,None,previous)) match {
      case LoginDecision.NotImperative => LoginOutcome.Established(configured)
      case LoginDecision.Imperative(AccountOutcome.Completed(signedIn)) => LoginOutcome.Established(imperativeUser(signedIn))
      case LoginDecision.Imperative(AccountOutcome.Rejected(reason,locked)) => LoginOutcome.Rejected(reason,locked)
    }
  /** The legacy request cannot carry a TOTP code, so an account that requires one is refused. `previous` is the
    * presented session, which an imperative login replaces. `attempt` is used first. A sign-in that used up its
    * derivations ends `Auth.DerivationsUsedUp`, which the route answers as it answers a full credential gate. */
  def legacyLogin(attempt: LoginAttempt,r: LoginRequest,previous: Option[String]): LoginOutcome[(LoginResponse,String)] = {
    attempt.use()
    Auth.deriving { derived =>
      units.write { unit =>
        decide(unit,derived,r.login,r.password,previous)(login(unit,derived,r)) { signedIn =>
          (LoginResponse(UserInfo(signedIn.user.id,signedIn.user.login.getOrElse(signedIn.user.id),allScopes),Wire.versions),signedIn.session.secret)
        }
      }
    } match {
      case LoginOutcome.Rejected(AccountRejection.TotpRequired,_) => LoginOutcome.Rejected(AccountRejection.Unauthorized,None)
      case outcome => outcome
    }
  }
  /** The sign-in of a configured user in one unit: the library's declared sign-in, which verifies nothing here
    * (`derived`) and writes the session under its owner's exclusion, judged against the fingerprint the last start
    * wrote. The presented session is not given to it and stays valid. A declared user whose projection row is not
    * enabled is disabled in the directory the library is given, so that it answers as for a login that selects nobody:
    * `unauthorized` after the same one derivation, whatever the password. */
  private def configuredAccountLogin(unit: AccountUnit,derived: Derived,loginName: String,password: String): (AccountUser,AccountSession) = {
    Check.text(loginName,128); Check.text(password,1024)
    val users=credentials.directory(unit)
    val selected=users.find(user => user.origin==AccountOrigin.Declarative && user.enabled && user.login.contains(loginName))
    val gated=selected.filterNot(user => unit.enabled(user.id)).fold(users)(off => users.map(user => if(user.id==off.id) user.copy(enabled=false) else user))
    val session=try unit.accounts.loginReplacing(gated,loginName,password,derived,None).session
      catch { case AccountFailure("unauthorized") => throw DomainError("unauthorized","invalid credentials") }
    (selected.getOrElse(throw DomainError("unauthorized","invalid credentials")),session)
  }
  private def login(unit: AccountUnit,derived: Derived,r: LoginRequest): (LoginResponse,String) = {
    val (user,session)=configuredAccountLogin(unit,derived,r.login,r.password)
    (LoginResponse(UserInfo(user.id,r.login,allScopes),Wire.versions),session.secret)
  }
  /** The password login of a configured user, for the configured logins the shared dispatcher hands back. Private:
    * only `dispatchedLogin` hands it out, to the dispatcher, together with the admission the dispatcher uses first. Its
    * derivation is made here, between its units, inside the dispatcher's credential gate; the presented session is not
    * replaced. */
  private val configuredFallback: DeclarativeLogin = new DeclarativeLogin {
    def login(login: String,password: String,previous: Option[String]): IO[SignedIn] = IO.blocking {
      val (user,session)=Auth.deriving(derived => units.write(unit => configuredAccountLogin(unit,derived,login,password)))
      SignedIn(user,session)
    }.adaptError { case d: DomainError => AccountFailure(d.code); case _: Auth.DerivationsUsedUp => AccountFailure("unavailable") }
  }
  /** `POST /login` with imperative accounts on: the shared dispatcher's sign-in (`ImperativeAccountApi.login`), which uses
    * `attempt` first and decides every login but a configured one, for which it calls the configured fallback once. */
  def dispatchedLogin(api: ImperativeAccountApi,attempt: LoginAttempt,access: ImperativeAccess,request: AccountRequest): IO[AccountReply] =
    api.login(attempt,access.settings,access.declared,imperative(access),configuredFallback,request)
  /** The accounts' part of a start, once the archive's start has installed the declaration and before the process
    * accepts a request: the whole reconciliation of the accounts that nobody can sign in to
    * (`ImperativeAccountApi.reconcile`), in units of the imperative core under this process's settings, until one
    * leaves nothing to change. An account whose identity configuration now assigns to a declared user, or that no
    * identity signs in to, is ended there. An application is deleted. An account that was active is disabled,
    * whatever it holds and whether or not anybody signed in to it: its sessions go and its projection row is
    * disabled, so that its tokens are refused. It is not deleted, since Chronicle retains every name that was active
    * ([[ChronicleSessions]]). `write` is the writer of the process's account events
    * (Http.reconcileAccounts): it is given the events of each unit once that unit has ended, and nothing else records
    * them. A unit or a writer that fails fails the call. While the imperative accounts are off there is nothing to
    * do: they are suspended, and none can act. */
  def reconcile(api: ImperativeAccountApi,write: AccountEvent => IO[Unit]): IO[Unit] =
    accounts.fold(IO.unit)(access => api.reconcile(Some(access.settings),imperative(access),write))
  /** `attempt` is used first. A sign-in that used up its derivations is `unavailable`, which the account route answers
    * `503` with `Retry-After`, as it answers a full credential gate. */
  def accountLogin(attempt: LoginAttempt,loginName: String,password: String): (AccountUser,String) = {
    attempt.use()
    Auth.established(try Auth.deriving { derived =>
      units.write { unit =>
        decide(unit,derived,loginName,password,None) { val (user,session)=configuredAccountLogin(unit,derived,loginName,password); (user,session.secret) } (signedIn => (signedIn.user,signedIn.session.secret))
      }
    } catch { case _: Auth.DerivationsUsedUp => throw DomainError("unavailable","the sign-in could not be decided") })
  }
  // The credentials (Credentials): each call its own unit of the account units.
  def imperative(access: ImperativeAccess): ImperativeTransactions = credentials.imperative(access)
  def indexing(plane: AccountPlane): IndexingAccountTransactions = credentials.indexing(plane)
  def accountSession(secret: String): Option[AccountCredential] = credentials.accountSession(secret)
  def browser(secret: String): Identity = credentials.browser(secret)
  def refreshBrowser(secret: String): UserInfo = credentials.refresh(secret)
  def bearer(secret: String): Identity = credentials.bearer(secret)
  def logout(i: Identity): Unit = credentials.logout(i)
  def accountLogout(i: Identity,actors: Vector[String]): Unit = credentials.accountLogout(i,actors)
  def tokens(i: Identity): TokensResult = credentials.tokens(i)
  def account(i: Identity,all: Boolean): (AccountUser,Vector[AccountToken]) = credentials.account(i,all)
  /** The re-check of a browser session (Credentials.current) in a unit of its own that only reads: for a caller that
    * runs no unit, the context reads of `Application`. It answers the identity as the session is judged in that
    * unit; a session that is not live there is refused `unauthorized`. */
  def currentBrowser(identity: Identity): Identity = units.read(unit => credentials.current(unit,identity))
  /** The re-check of a browser session (Credentials.current) on the view of a unit that its caller is given: the
    * judgement a caller hands to a store that runs it in the unit of a read ([[RawStore]], ''The session''). */
  private[chronicle] def currentBrowser(unit: AccountReading,identity: Identity): Identity = credentials.current(unit,identity)
  /** The re-check of a browser session (Credentials.current) in the transaction its caller runs on `c`. */
  private[chronicle] def currentBrowser(c: Connection,identity: Identity): Identity = credentials.current(joined(c),identity)
  // The owner's mutations: Auth's rules, each in a unit of the owner's mutations (OwnerMutations.mutate), which has
  // taken the owner's mutation mutex when its work begins. The unit is the account unit of the owner (OwnerUnit): a
  // credential is judged in it by the projection row it shares and by the library's `pin`.
  /** The user's projection row, shared until the unit ends: a unit that acts for a session holds it against a
    * disabling. */
  private def shareUser(unit: AccountUnit,i: Identity): Unit = {
    i.requireBrowser()
    Check(unit.shared(i.user.id),"unauthorized","session revoked")
  }
  /** The caller's session and user, held until the unit ends: the projection row shared, then the library's `pin`,
    * which takes the session's row and judges the session under it. No other unit ends the session or disables the
    * user before this one ends. */
  private def lockBrowser(unit: AccountUnit,i: Identity): Unit = {
    shareUser(unit,i)
    if(!unit.accounts.pin(directory(unit),credential(i))) throw revoked
  }
  /** What a mint and a revocation hold, in the order of every unit (the caller holds the owner's mutation mutex): the
    * library's exclusion of the owner, which its `issue` and `revoke` take and which a unit that will call one of them
    * takes before it takes a row; the projection row, shared; the session's row, by the library's `pin`, which judges
    * the session under it. The directory of the unit, read once, for the library's operation that follows. The
    * exclusion orders a mint and a revocation with a start's installation of the owner's configured tokens, as the
    * table locks on `ch_tokens` did before the tokens moved. */
  private def holdBrowser(unit: AccountUnit,i: Identity): Vector[AccountUser] = {
    i.requireBrowser()
    if(declared.contains(i.user.id)) unit.accounts.lockOwners(Vector(i.user.id),Vector.empty) else unit.accounts.lockOwners(Vector.empty,Vector(i.user.id))
    shareUser(unit,i)
    val users=directory(unit)
    if(!unit.accounts.pin(users,credential(i))) throw revoked
    users
  }
  /** A mint, by the library's `issue` under what `holdBrowser` holds. Chronicle judges the name and the scopes itself
    * first, each with its own refusal (the name's length, then its characters: a control character is refused since the
    * tokens moved; then the scopes), so that the one `invalid` the library answers after them is the limit's: an owner
    * holds at most TokenPolicy.maximumPerOwner tokens that are not revoked, issued and configured together. */
  private def issueHeld(unit: AccountUnit,users: Vector[AccountUser],i: Identity,name: String,scopes: List[Scope],operateJobs: Boolean): TokenResult = {
    Check.text(name,128); Check(!name.exists(_.isControl),"invalid","invalid token name")
    val stored=ChronicleAccounts.stored(scopes,operateJobs)
    Check(scopes.nonEmpty && scopes.distinct.size==scopes.size && (!scopes.contains(Scope.Raw)||scopes.contains(Scope.Read)) && (!operateJobs||scopes.contains(Scope.Read)) && ChronicleAccounts.rules.scopes(stored),"invalid","invalid scopes")
    val issued=try unit.accounts.issue(users,credential(i),name,stored) catch {
      case AccountFailure("invalid") => throw DomainError("invalid","token limit")
      case AccountFailure("unauthorized") => throw revoked
    }
    TokenResult(ChronicleAccounts.typed(issued.token,scopes),Some(issued.secret))
  }
  private def mintToken(unit: AccountUnit,i: Identity,name: String,scopes: List[Scope],operateJobs: Boolean): TokenResult =
    issueHeld(unit,holdBrowser(unit,i),i,name,scopes,operateJobs)
  /** A revocation, by the library's `revoke` under what `holdBrowser` holds, of the token whose id is `id`'s canonical
    * text: another owner's and an unknown one are `not-found`, a configured one is `forbidden` and stays as it is. */
  private def revokeHeld(unit: AccountUnit,users: Vector[AccountUser],i: Identity,id: UUID): Unit =
    try unit.accounts.revoke(users,credential(i),id.toString) catch {
      case AccountFailure("forbidden") => throw DomainError("forbidden","configuration-managed token is immutable")
      case AccountFailure("not-found") => throw DomainError("not-found","token not found")
      case AccountFailure("unauthorized") => throw revoked
    }
  private def revokeToken(unit: AccountUnit,i: Identity,id: UUID): Unit = revokeHeld(unit,holdBrowser(unit,i),i,id)
  /** The mint of the account plane, a unit of the owner's mutations that keeps no receipt. OperateJobs can be
    * requested only by a request that opted into every account scope (`all`). */
  def issueAccountToken(i: Identity,name: String,scopes: Vector[String],actors: Vector[String],all: Boolean): AccountIssued = mutations.mutate(i.user.id) { unit =>
    val users=holdBrowser(unit,i)
    AccountJson.requireActor(actors,i.user.id)
    Check(all || !scopes.contains(JobOperations.scope),"invalid","invalid scopes")
    val (parsed,operateJobs)=JobOperations.scopes(scopes).getOrElse(throw DomainError("invalid","invalid scopes"))
    val issued=issueHeld(unit,users,i,name,parsed,operateJobs)
    AccountIssued(accountToken(ListedToken(issued.token,TokenSource.Issued),operateJobs,all),issued.secret.get)
  }
  /** The revocation of the account plane, a unit of the owner's mutations that keeps no receipt. The path's id is
    * read as a UUID, and the token is named to the library by that UUID's canonical text: an id in another case names
    * the same token, and a text that is no UUID names none. */
  def revokeAccountToken(i: Identity,id: String,actors: Vector[String]): Unit = mutations.mutate(i.user.id) { unit =>
    val users=holdBrowser(unit,i)
    AccountJson.requireActor(actors,i.user.id)
    val parsed=scala.util.Try(UUID.fromString(id)).getOrElse(throw DomainError("not-found","token not found"))
    revokeHeld(unit,users,i,parsed)
  }
  // The reads beside the owner's mutations: each one unit that only reads of their port. A plan and a rebuild's
  // status are read from one state of the store, with the re-check of the browser's session where there is one
  // (Credentials.current, in the read's unit and before the plan).
  def groups(i: Identity): GroupsResult = { i.requireBrowser(); mutations.groups(i.user.id) }
  def receipt(i: Identity,id: UUID): Result = { i.requireBrowser(); mutations.receipt(i.user.id,id) }
  def previewRetryFailed(i: Identity): RetryFailedPlan = {
    i.requireOperator(Operation.PreviewRetryFailed()); i.requireScope(Scope.Read)
    mutations.retryFailedPlan(i.user.id)
  }
  def previewMassRetry(i: Identity): MassRetryPlan = {
    i.requireBrowser(); i.requireScope(Scope.Read)
    mutations.massRetryPlan(i.user.id)(unit => { credentials.current(unit,i); () })
  }
  def previewOwnerReindex(i: Identity): OwnerReindexPlan = {
    i.requireBrowser(); i.requireScope(Scope.Read)
    val plan=mutations.reindexPlan(i.user.id)(unit => { credentials.current(unit,i); () })
    OwnerReindexPlan(plan.currentTargetProfile,plan.targetProfile,plan.selectionHash,plan.heads,plan.alreadyCurrent,plan.replacements)
  }
  def previewOwnerProfileSwitch(i: Identity): OwnerProfileSwitch.Preview = {
    i.requireBrowser(); i.requireScope(Scope.Read)
    mutations.profileSwitchPlan(i.user.id)(unit => { credentials.current(unit,i); () })
  }
  def applyOwnerProfileSwitch(i: Identity,request: OwnerProfileSwitch.Apply,actors: Vector[String]): Unit = {
    i.requireBrowser(); i.requireScope(Scope.Read)
    val owner=i.user.id
    mutations.mutate(owner) { unit =>
      lockBrowser(unit,i)
      AccountJson.requireActor(actors,owner)
      val result=unit.receipted(request.requestId,request.digest,None) {
        unit.profileSwitch(request)
        credentials.current(unit,i)
        Result.Mutation(MutationReceipt(request.requestId,OwnerProfileSwitch.operation,None))
      }.result
      Check(result==Result.Mutation(MutationReceipt(request.requestId,OwnerProfileSwitch.operation,None)),
        "unavailable","profile switch receipt unavailable")
    }
  }
  def reindexStatus(i: Identity,id: UUID): ReindexStatusResult = {
    i.requireBrowser(); i.requireScope(Scope.Read)
    mutations.reindexStatus(i.user.id,id)(unit => { credentials.current(unit,i); () })
  }
  def mutate(i: Identity,e: ClientEnvelope): Result = receipted(i,e).result
  /** A token's job mutation (POST /api/jobs/v1): `mutate` with its receipt's outcome. */
  def operateJob(i: Identity,e: ClientEnvelope): Receipted = receipted(i,e)
  private def receipted(i: Identity,e: ClientEnvelope): Receipted = { i.requireOperator(e.operation)
    e.operation match { case _: Operation.ApplyRetryFailed | _: Operation.ApplyMassRetry | _: Operation.ApplyOwnerReindex => i.requireScope(Scope.Read); case _ => () }
    mutations.mutate(i.user.id) { unit =>
    if(!i.browser) currentToken(unit,i)
    e.operation match { case _: Operation.ApplyMassRetry | _: Operation.ApplyOwnerReindex => credentials.current(unit,i); case _ => () }
    val digest = Wire.hash(Wire.canonical(Wire.encode(Operation.codecJson,e.operation)))
    unit.receipted(e.requestId,digest,i.token.map(_.id)) {
      // A token's fresh execution is charged before any effect; a replay of a stored result is not.
      if(!i.browser) JobOperations.admitted(e.operation).foreach(jobs.charge(i.user.id,_))
      mutationResult(unit,i,e)
    }
  }}
  /** After the owner's mutation mutex: the token is still the owner's under its id, unrevoked, with OperateJobs and an
    * enabled owner, and stays so until the unit ends. The owner's projection row is shared, then the token's row is
    * taken by the library's `pin`, which judges the token under it (shared: every revocation, rewrite and removal of
    * the row waits for it; a revocation by the owner takes the same mutex first), and the token's grant is read again
    * under the pin for the right the unit acts by. A disabling waits for the projection row. */
  private def currentToken(unit: AccountUnit,i: Identity): Unit = {
    val users=tokenCredential(i).filter(_ => unit.shared(i.user.id)).map(token => (token,directory(unit)))
    val held=users.exists((token,all) => unit.accounts.pin(all,token) && unit.accounts.grant(all,token).exists(_.scopes.contains(JobOperations.scope)))
    Check(held,"unauthorized","invalid agent credential")
  }
  private def mutationResult(unit: OwnerUnit,i: Identity,e: ClientEnvelope): Result = e.operation match {
    case _: Operation.ApplyRetryFailed | _: Operation.ApplyMassRetry | _: Operation.ApplyOwnerReindex =>
      // Eligibility can return A→AB→A; a rejected request ID must never become executable again: the step's refusal
      // is the request's result, stored under its id in the unit that undid the step.
      val detail=e.operation match {
        case _: Operation.ApplyRetryFailed => "retry selection changed; preview again"
        case _: Operation.ApplyMassRetry => "mass retry selection changed; preview again"
        case _ => "owner reindex selection changed; preview again"
      }
      unit.attempt(mutation(unit,i,e)) { case failure: DomainError if failure.code=="conflict" => Result.Error(Failure("conflict",detail)) }
    case _ => mutation(unit,i,e)
  }
  private def mutation(unit: OwnerUnit,i: Identity,e: ClientEnvelope): Result = {
    val owner = i.user.id
    def receipt(op: String,id: Option[UUID]): Result = Result.Mutation(MutationReceipt(e.requestId,op,id))
    def groupOwner(id: UUID): Unit = Check(unit.held(id),"not-found","group not found")
    e.operation match {
      case Operation.MintToken(name,scopes) => Result.Token(mintToken(unit,i,name,scopes,false))
      case Operation.RevokeToken(id) => revokeToken(unit,i,id); receipt("RevokeToken",Some(id))
      case Operation.CreateGroup(name) =>
        Check.text(name,128)
        Check(unit.memberships(owner) < 100,"invalid","group limit")
        val id = UUID.randomUUID(); unit.created(id,name); receipt("CreateGroup",Some(id))
      case Operation.Invite(id,target) =>
        groupOwner(id)
        Check(unit.enabled(target),"not-found","user not found")
        Check(unit.members(id) < 100,"invalid","member limit")
        Check(unit.invitations(id) < 100,"invalid","invitation limit")
        val invitation = UUID.randomUUID(); unit.invited(invitation,id,target); receipt("Invite",Some(invitation))
      case Operation.AcceptInvite(id,confirm) =>
        Check(confirm,"invalid","explicit sharing confirmation required")
        val group = unit.invitation(id).getOrElse(throw DomainError("not-found","invitation not found"))
        Check(unit.memberships(owner) < 100,"invalid","group limit")
        unit.accepted(id,group); receipt("AcceptInvite",Some(group))
      case Operation.RemoveMember(id,user) => groupOwner(id); Check(user!=owner,"invalid","owner cannot be removed"); unit.removed(id,user); receipt("RemoveMember",Some(id))
      case Operation.LeaveGroup(id) =>
        Check(!unit.owns(id),"invalid","owner must delete group")
        unit.removed(id,owner); receipt("LeaveGroup",Some(id))
      case Operation.DeleteGroup(id) => groupOwner(id); unit.deleted(id); receipt("DeleteGroup",Some(id))
      case Operation.ApplyRetryFailed(targetProfile,selectionHash,confirm) => Result.RetryFailed(unit.retryFailed(e.requestId,targetProfile,selectionHash,confirm))
      case Operation.ApplyMassRetry(targetProfile,selectionHash,confirm) => Result.MassRetried(unit.massRetry(e.requestId,targetProfile,selectionHash,confirm))
      case Operation.ApplyOwnerReindex(targetProfile,selectionHash,confirm) =>
        val result=unit.reindex(e.requestId,targetProfile,selectionHash,confirm)
        Result.OwnerReindexed(OwnerReindexResult(result.requestId,result.targetProfile,result.heads,result.queued,result.alreadyCurrent,result.invalidatedClaims))
      case Operation.RetryJob(id) => unit.retryJob(id); receipt("RetryJob",Some(id))
      case Operation.Purge(id) => Check(unit.purge(id),"not-found","session not found"); receipt("Purge",Some(id))
      // The WebSocket's sign-out (Credentials.end), in the unit of its receipt.
      case Operation.Logout() => credentials.end(unit,i); receipt("Logout",None)
      case _ => throw DomainError("invalid","not a mutation")
    }
  }
}
object Auth {
  /** An `Auth` over account units and owner's mutations that are not PostgreSQL's (the in-memory store of the
    * contract suites): its sign-ins, everything that is [[Credentials]]', and the owner's mutations. `mutations` are
    * over `units`: a unit of the one is a unit of the other. What is PostgreSQL's own until it has its port is refused
    * by such an `Auth` ([[postgresOnly]]): a credential judged on a connection. */
  private[chronicle] def over(units: AccountUnits,mutations: OwnerMutations,config: Config,jobs: JobBudget,clock: java.time.Clock): Auth =
    over(units,mutations,config,jobs,clock,PasswordHashes.Files)
  private[chronicle] def over(units: AccountUnits,mutations: OwnerMutations,config: Config,jobs: JobBudget,clock: java.time.Clock,passwords: PasswordHashes): Auth =
    over(units,mutations,config,jobs,clock,passwords,unprovided)
  /** [[over]] with the registry of the process's identity providers: the form of a process that serves. */
  private[chronicle] def over(units: AccountUnits,mutations: OwnerMutations,config: Config,jobs: JobBudget,clock: java.time.Clock,passwords: PasswordHashes,
      providers: SignInProviders[CheckedIO]): Auth = new Auth(units,mutations,None,config,jobs,clock,passwords,providers)
  /** The providers of an `Auth` that is given none: a registry of no kind. A configuration that names a provider is
    * then refused where the `Auth` is made (`config`, the provider's `kind`), so no such `Auth` serves a configuration
    * with provider sign-in without it. */
  private def unprovided: SignInProviders[CheckedIO] = new SignInProviderRegistry[CheckedIO](Set.empty)
  /** The refusal of an `Auth` that was built over ports alone, for what only PostgreSQL has: a fault of the wiring,
    * never a reply. */
  private def postgresOnly(what: String): Nothing =
    throw new UnsupportedOperationException(s"$what is PostgreSQL's own until it has its port: this Auth was built over ports alone")
  /** The password derivations the shared account core asks for, by PBKDF2 (owner decision Q266): each is made with no
    * transaction open, by the shared dispatcher between the transactions of its operations and by `legacyLogin`,
    * `accountLogin` and the configured fallback between theirs. The sign-in of a configured user is among them: the
    * library's declared sign-in asks for its one derivation (PBKDF2, whatever the hasher here), against the hash of the
    * user its login selects or against the dummy hash when it selects nobody. */
  private[chronicle] val derivations: PasswordDerivations = new PasswordDerivations(PasswordHasher.Pbkdf2)
  /** A sign-in that used up its password derivations (`PasswordDerivations.Maximum`: the hash it is judged against was
    * replaced under it each time). Nothing of it was written. It is unavailable as a full credential gate is, and each
    * route answers it as it answers a full gate: `Http.legacyLogin` turns it into that reply, `accountLogin` raises the
    * `unavailable` its route answers `503` with `Retry-After`. */
  final class DerivationsUsedUp private[Auth] () extends RuntimeException("a sign-in used up its password derivations") with scala.util.control.NoStackTrace
  /** A sign-in that blocks, in the transactions `unit` runs, with its derivations made between them. One that used up
    * its derivations wrote nothing and ends [[DerivationsUsedUp]]. A failure of a transaction itself passes. */
  private def deriving[A](unit: Derived => A): A = {
    var ofUnit = false
    try derivations.blocking { derived =>
      try unit(derived) catch { case failure: AccountFailure => ofUnit = true; throw failure }
    } catch { case AccountFailure("unavailable") if !ofUnit => throw new DerivationsUsedUp }
  }
  /** The failure a rejected login is reported as. Unknown, disabled and wrong-password logins read exactly
    * like a configured login with a wrong password. */
  def rejection(reason: AccountRejection): DomainError = reason match {
    case AccountRejection.Unauthorized => DomainError(reason.code,"invalid credentials")
    case AccountRejection.Invalid => DomainError(reason.code,"invalid text length")
    case _ => DomainError(reason.code,"login rejected")
  }
  /** For the callers that take a login as a value or a raised failure; called after the login transaction ended. */
  def established[A](outcome: LoginOutcome[A]): A = outcome match {
    case LoginOutcome.Established(value) => value
    case LoginOutcome.Rejected(reason,_) => throw rejection(reason)
  }
}
