package chronicle
import chronicle.api.*
import java.util.UUID
import java.sql.{Connection,SQLException}
import java.nio.file.Path
import cats.effect.{IO,Resource}
import ponygirls.auth.{AccountOrigin,AccountUser,AccountToken,AccountIssued,AccountJson,AccountCredential,AccountSession,AccountSessions,AccountFailure,AccountOutcome,AccountRejection,AccountReply,AccountRequest,AttemptLimiter,CredentialGate,DeclarativeLogin,DeclaredDirectory,Derived,FailurePath,IdentityHistory,IndexingAccountTransactions,IndexingPreferenceSql,IndexingPreferences,IndexingService,ImperativeAccountApi,ImperativeAccountSql,ImperativeAccounts,ImperativeSettings,ImperativeTransactions,LoginAttempt,LoginDecision,PasswordDerivations,PasswordHasher,SignedIn,TotpVault}
import ponygirls.auth.{AccountEffects,AccountInstallation,AccountRules,AccountSql,AccountSqlOperations,BearerForm,OwnerTokens,SharedAccountSessions,TokenIds}
import ponygirls.auth.boundary.ConfiguredTokens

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
  /** Reads the key file and the password-hash files. */
  def load(config: Config): Option[ImperativeAccess] =
    config.accounts.filter(_.enabled).map(accounts => new ImperativeAccess(settings(config,accounts),DeclaredUsers.directory(DeclaredUsers.load(config))))
}
/** Imperative accounts (when enabled) and indexing administration share the credential admission; every password sign-in,
  * in both modes and on both routes, takes a slot of `limiter`'s per-client window and verifies in `gate` (fix 1). The
  * dispatcher makes the password derivations of its operations between their transactions (`Auth.derivations`), those of
  * signed-in callers in the second bound of the same `gate` (owner decision Q280), which this wiring gets with it. */
final class AccountPlane private (val access: Option[ImperativeAccess],val declared: DeclaredDirectory,val limiter: AttemptLimiter,val gate: CredentialGate) {
  val api = new ImperativeAccountApi(limiter,gate,Auth.derivations)
}
object AccountPlane {
  /** `declared`: the declared users as the process's `Auth` has them (`Auth.declared`), read here when `Auth` has not
    * read them yet, so that the plane and `Auth` judge by one declaration. `clock`: the clock of Chronicle's wiring,
    * which the window reads. */
  def resource(access: Option[ImperativeAccess],declared: => DeclaredDirectory,clock: java.time.Clock): Resource[IO,AccountPlane] = for {
    directory <- Resource.eval(IO.blocking(declared))
    gate <- CredentialGate.resource
  } yield new AccountPlane(access,directory,new AttemptLimiter(AttemptLimiter.Capacity,AttemptLimiter.RequestsPerAddress,clock),gate)
}
object DeclaredUsers {
  /** The configured users with the password hashes of their hash files. */
  def load(config: Config): List[(UserConfig,String)] = config.users.map { user =>
    val credential = Config.credential(user.passwordHashFile)
    Check(ponygirls.auth.Password.validHash(credential),"config","invalid password hash")
    user -> credential
  }
  /** The configured users as a start is declared them (ArchiveDeclaration.users). */
  def declared(config: Config): List[DeclaredUser] = load(config).map { case (user,credential) => DeclaredUser(user.id,user.login,user.enabled,user.admin,credential) }
  /** [[directory]] of declared users. */
  def directoryOf(declared: List[DeclaredUser]): DeclaredDirectory = DeclaredDirectory(
    declared.map(user => AccountUser(user.id,"human",user.login,Some(user.login),Some(user.credential),user.enabled,AccountOrigin.Declarative)).toVector,
    declared.collect { case user if user.admin => user.id }.toSet)
  def directory(configured: List[(UserConfig,String)]): DeclaredDirectory = DeclaredDirectory(
    configured.map { case (user,credential) => AccountUser(user.id,"human",user.login,Some(user.login),Some(credential),user.enabled,AccountOrigin.Declarative) }.toVector,
    configured.collect { case (user,_) if user.admin => user.id }.toSet)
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
  * ([[Projection]]). An issued token's id is a random UUID in its canonical text (TokenIds.Uuid), as a configured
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
  /** The library's operations on the connection of a unit that serves a request. */
  val serving: AccountSqlOperations = AccountSql.under(rules)
  /** The same operations for a unit that installs: `effects` is told `installing`. */
  def installing(effects: AccountEffects): AccountSqlOperations = AccountSql.under(rules,effects)
}
/** The projection of the directory, `ch_users`, as a unit reads it: one row for each user that was ever declared or
  * active, with `enabled`, written in the unit of the account change it mirrors (a start's installation, the imperative
  * core through ChronicleSessions). Chronicle judges every credential by the library's answer and by this row: a row
  * that any writer disabled refuses its user's sessions and tokens at once, so that the stricter of the two decides. */
private object Projection {
  /** Whether the user's row is enabled, read without a lock: a plain check. */
  def enabled(c: Connection,id: String): Boolean = Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled",id)(_ => true).nonEmpty
  /** The login of the user's enabled row. */
  def login(c: Connection,id: String): Option[String] = Sql.one(c,"SELECT login FROM ch_users WHERE id=? AND enabled",id)(_.getString(1))
}

/** Chronicle's sessions for the shared imperative-account core, on the caller's transaction: Chronicle's part of each
  * call, and the library's sessions (SharedAccountSessions over `ponygirls_account_sessions`), to which the call passes
  * on. `ch_users` is the projection of the directory, so an imperative account that has been active has a row there,
  * and every row of it — configured, disabled or removed from configuration — is a retained identity that no new
  * account may take. `directory` reads the merged directory on the connection; it is read again on every call, because
  * an operation changes it within its transaction. With `pinBrowserSession` (the indexing transactions) the actor's
  * session and its user's row are held until the commit.
  *
  * The order of what a unit takes (the design's 2.9): Chronicle's mutation mutex of an owner, the library's exclusion of
  * the owner, the projection row, the session's row. */
private final class ChronicleSessions(c: Connection,profile: String,pinBrowserSession: Boolean,directory: () => Vector[AccountUser]) extends AccountSessions with IdentityHistory {
  import ChronicleSessions.*
  private val library=new SharedAccountSessions(c,identity,directory,ChronicleAccounts.rules)
  /** Chronicle's mutation mutex of each owner first, so that an operation of the core and a mutation of one owner never
    * overlap; then the library's exclusion. */
  def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = {
    (declarative.sorted++imperative.sorted).foreach(owner => Sql.lock(c,s"mutation:$owner"))
    library.lockOwners(declarative,imperative)
  }
  /** The library's answer: only for a canonical secret whose owner is in the directory. */
  def sessionOwner(secret: String): Option[String] = library.sessionOwner(secret)
  def live(session: AccountCredential): Boolean =
    // Legacy logout takes the user row and then the session row, without the owner advisory lock.
    if(pinBrowserSession) Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled FOR SHARE",session.userId)(_ => true).nonEmpty && ChronicleAccounts.serving.pin(c,directory(),session)
    else ChronicleAccounts.serving.live(c,directory(),session) && Projection.enabled(c,session.userId)
  /** Refused `unavailable` unless the projection row is enabled, before the library writes the session. */
  def establish(user: AccountUser,replaced: Option[String]): AccountSession = {
    if(!Projection.enabled(c,user.id)) throw AccountFailure("unavailable")
    library.establish(user,replaced)
  }
  // Startup takes `ch_users` rows before the sessions' rows; so does every removal here.
  private def lockUser(id: String): Option[String] = Sql.one(c,"SELECT credential FROM ch_users WHERE id=? FOR NO KEY UPDATE",id)(_.getString(1))
  def revokeSessions(userId: String,keep: Option[AccountCredential]): Unit = {
    lockUser(userId)
    library.revokeSessions(userId,keep)
  }
  /** Issued tokens are kept: a disabled owner's tokens are refused by the `ch_users.enabled` gate. */
  def revokeTokens(userId: String): Unit = ()
  /** Insert only, never an upsert: an existing id or login aborts the transaction, so nothing is ever adopted. */
  def activated(user: AccountUser): Unit = {
    try Sql.exec(c,"INSERT INTO ch_users(id,login,enabled,credential) VALUES(?,?,true,?)",user.id,required(user.login),required(user.passwordHash))
    catch { case failure: SQLException if PostgresFailures.uniqueViolation(failure) => throw AccountFailure("username-unavailable") }
    Sql.exec(c,"INSERT INTO ch_owner_targets(owner,profile) VALUES(?,?)",user.id,profile)
    ()
  }
  /** Update only, exactly the projection row. The sessions of a changed credential or of a disabled account are ended
    * by the core, through `revokeSessions`, before it calls this. */
  def updated(user: AccountUser): Unit = {
    val credential=required(user.passwordHash)
    required(lockUser(user.id))
    exactlyOne(Sql.exec(c,"UPDATE ch_users SET credential=?,enabled=? WHERE id=?",credential,user.enabled,user.id))
  }
  /** Chronicle's identity history, every row of `ch_users` by id or by login, beside the library's own (a fingerprint). */
  def retained(username: String): Boolean =
    Sql.one(c,s"SELECT 1 FROM ch_users WHERE ${asciiLower("id")}=? OR ${asciiLower("login")}=? LIMIT 1",username,username)(_ => true).nonEmpty || library.retained(username)
}
private object ChronicleSessions {
  // ASCII folding independent of the database locale, as `ImperativePolicy.fold` compares names.
  def asciiLower(column: String): String = s"translate($column,'ABCDEFGHIJKLMNOPQRSTUVWXYZ','abcdefghijklmnopqrstuvwxyz')"
  def required[A](value: Option[A]): A = value.getOrElse(throw AccountFailure("unavailable"))
  def exactlyOne(count: Int): Unit = if(count!=1) throw AccountFailure("unavailable")
}

/** A mutation's outcome under its receipt: `replayed` when an earlier execution's stored result is returned; `actor` the
  * token that executed it first (None: a browser session). */
final case class Receipted(result: Result,replayed: Boolean,actor: Option[UUID])

/** `jobs`: the budget of job operations by tokens (JobOperations). `clock`: the clock of Chronicle's wiring, which the
  * imperative core's second-factor and lock checks and the account plane's sign-in window read. */
final class Auth(db: Database, config: Config, val jobs: JobBudget, val clock: java.time.Clock) {
  def this(db: Database,config: Config) = this(db,config,new JobBudget(JobLimits.production,java.time.Clock.systemUTC()),java.time.Clock.systemUTC())
  private val allScopes = List(Scope.Ingest,Scope.Read,Scope.Raw)
  /** Present exactly while the master switch is on. */
  val accounts: Option[ImperativeAccess] = ImperativeAccess.load(config)
  /** The declared users as this process has them, with the password hashes of their hash files: read once, with the
    * imperative settings while the master switch is on and at the first use otherwise, and static until restart like
    * the rest of the configuration. Every unit of this process judges a session by it: a declared user's session is
    * live here only while this declaration of the user is the one last installed (the fingerprint the start wrote),
    * so a process whose declaration is older than the last start refuses that user's sessions until it stops. */
  lazy val declared: DeclaredDirectory = accounts.fold(DeclaredUsers.directory(DeclaredUsers.load(config)))(_.declared)
  private val library=ChronicleAccounts.serving
  /** The merged directory of a unit, read on its connection: the declared users and, while the master switch is on,
    * the active imperative accounts. One statement. */
  private def directory(c: Connection): Vector[AccountUser] = ImperativeAccountSql.directory(c,accounts.map(_.settings),declared)
  /** A browser session as the library names it: by its owner, its id and the digest of its secret. An identity that no
    * resolution made has no session id and is live nowhere. */
  private def credential(i: Identity): AccountCredential = AccountCredential(i.user.id,"human",i.session.getOrElse(""),i.credentialHash,true)
  /** A bearer's token as the library names it: by its owner, its id in the canonical text and the digest of its
    * secret. */
  private def tokenCredential(i: Identity): Option[AccountCredential] = i.token.map(token => AccountCredential(i.user.id,"human",token.id.toString,i.credentialHash,false))
  /** The identity of a session that the library answered live, when the user's projection row is enabled too. */
  private def identity(c: Connection,session: AccountCredential): Option[Identity] =
    Projection.login(c,session.userId).map(login => Identity(UserInfo(session.userId,login,allScopes),true,session.digest,None,Some(session.tokenId)))
  /** A configured login takes the library's declared sign-in; while imperative accounts are on, any other login is
    * decided by the imperative core, without a TOTP code. Neither verifies a password in the transaction (owner
    * decision Q266): `derived` holds the derivations made before it began, and a login that needs another raises
    * `DerivationRequired` before anything is written. The caller lets that end the transaction, inside
    * `Auth.derivations.blocking`, which makes the derivation with no transaction open and runs a new one. */
  private def decide[A](c: Connection,derived: Derived,loginName: String,password: String,previous: Option[String])(configured: => A)(imperativeUser: SignedIn => A): LoginOutcome[A] =
    accounts.fold(LoginDecision.NotImperative)(access => imperative(c,access,derived).login(loginName,password,None,previous)) match {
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
      db.transaction { c =>
        decide(c,derived,r.login,r.password,previous)(login(c,derived,r)) { signedIn =>
          (LoginResponse(UserInfo(signedIn.user.id,signedIn.user.login.getOrElse(signedIn.user.id),allScopes),Wire.versions),signedIn.session.secret)
        }
      }
    } match {
      case LoginOutcome.Rejected(AccountRejection.TotpRequired,_) => LoginOutcome.Rejected(AccountRejection.Unauthorized,None)
      case outcome => outcome
    }
  }
  /** The sign-in of a configured user in one transaction: the library's declared sign-in, which verifies nothing here
    * (`derived`) and writes the session under its owner's exclusion, judged against the fingerprint the last start
    * wrote. The presented session is not given to it and stays valid. A declared user whose projection row is not
    * enabled is disabled in the directory the library is given, so that it answers as for a login that selects nobody:
    * `unauthorized` after the same one derivation, whatever the password. */
  private def configuredAccountLogin(c: Connection,derived: Derived,loginName: String,password: String): (AccountUser,AccountSession) = {
    Check.text(loginName,128); Check.text(password,1024)
    val users=directory(c)
    val selected=users.find(user => user.origin==AccountOrigin.Declarative && user.enabled && user.login.contains(loginName))
    val gated=selected.filterNot(user => Projection.enabled(c,user.id)).fold(users)(off => users.map(user => if(user.id==off.id) user.copy(enabled=false) else user))
    val session=try library.loginReplacing(c,gated,loginName,password,derived,None).session
      catch { case AccountFailure("unauthorized") => throw DomainError("unauthorized","invalid credentials") }
    (selected.getOrElse(throw DomainError("unauthorized","invalid credentials")),session)
  }
  private def login(c: Connection,derived: Derived,r: LoginRequest): (LoginResponse,String) = {
    val (user,session)=configuredAccountLogin(c,derived,r.login,r.password)
    (LoginResponse(UserInfo(user.id,r.login,allScopes),Wire.versions),session.secret)
  }
  /** The password login of a configured user, for the configured logins the shared dispatcher hands back. Private:
    * only `dispatchedLogin` hands it out, to the dispatcher, together with the admission the dispatcher uses first. Its
    * derivation is made here, between its transactions, inside the dispatcher's credential gate; the presented session
    * is not replaced. */
  private val configuredFallback: DeclarativeLogin = new DeclarativeLogin {
    def login(login: String,password: String,previous: Option[String]): IO[SignedIn] = IO.blocking {
      val (user,session)=Auth.deriving(derived => db.transaction(c => configuredAccountLogin(c,derived,login,password)))
      SignedIn(user,session)
    }.adaptError { case d: DomainError => AccountFailure(d.code); case _: Auth.DerivationsUsedUp => AccountFailure("unavailable") }
  }
  /** `POST /login` with imperative accounts on: the shared dispatcher's sign-in (`ImperativeAccountApi.login`), which uses
    * `attempt` first and decides every login but a configured one, for which it calls the configured fallback once. */
  def dispatchedLogin(api: ImperativeAccountApi,attempt: LoginAttempt,access: ImperativeAccess,request: AccountRequest): IO[AccountReply] =
    api.login(attempt,access.settings,access.declared,imperative(access),configuredFallback,request)
  /** `attempt` is used first. A sign-in that used up its derivations is `unavailable`, which the account route answers
    * `503` with `Retry-After`, as it answers a full credential gate. */
  def accountLogin(attempt: LoginAttempt,loginName: String,password: String): (AccountUser,String) = {
    attempt.use()
    Auth.established(try Auth.deriving { derived =>
      db.transaction { c =>
        decide(c,derived,loginName,password,None) { val (user,session)=configuredAccountLogin(c,derived,loginName,password); (user,session.secret) } (signedIn => (signedIn.user,signedIn.session.secret))
      }
    } catch { case _: Auth.DerivationsUsedUp => throw DomainError("unavailable","the sign-in could not be decided") })
  }
  /** The imperative core on the caller's transaction, over Chronicle's sessions. It derives nothing there: `derived`
    * holds the password derivations made before the transaction began, and an operation that needs another raises
    * `DerivationRequired`. */
  private def accountCore(c: Connection,settings: Option[ImperativeSettings],declared: DeclaredDirectory,derived: Derived,pinBrowserSession: Boolean): ImperativeAccounts = {
    val sessions=new ChronicleSessions(c,db.profiles.preferred.profile,pinBrowserSession,() => ImperativeAccountSql.directory(c,settings,declared))
    ImperativeAccountSql.accounts(c,settings,declared,sessions,sessions,derived,clock)
  }
  private def imperative(c: Connection,access: ImperativeAccess,derived: Derived): ImperativeAccounts =
    accountCore(c,Some(access.settings),access.declared,derived,pinBrowserSession=false)
  /** One transaction per call, committed whatever `work` returns: a rejection may carry a failure counter. A `work` that
    * raises is rolled back and its failure passes unchanged, `DerivationRequired` too: the dispatcher then makes the
    * derivation with no transaction open and calls `run` again. */
  def imperative(access: ImperativeAccess): ImperativeTransactions = new ImperativeTransactions {
    def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] = IO.blocking(db.transaction(c => work(imperative(c,access,derived))))
  }
  def indexing(plane: AccountPlane): IndexingAccountTransactions = new IndexingAccountTransactions {
    def run[A](derived: Derived)(work: (ImperativeAccounts,IndexingPreferences) => A): IO[A] = IO.blocking(db.transaction { c =>
      val core=accountCore(c,plane.access.map(_.settings),plane.declared,derived,pinBrowserSession=true)
      work(core,IndexingPreferenceSql.store(c,IndexingService.Chronicle,config.indexingPolicy))
    })
  }
  /** The live browser session of the presented cookie, as the account plane names it. */
  def accountSession(secret: String): Option[AccountCredential] =
    if(secret.isEmpty) None else db.transaction(c => liveBrowser(c,secret)).map(credential)
  /** The session of a presented secret: the library's answer for it under this unit's directory (the session's row, and
    * for a declared owner the fingerprint), and the owner's enabled projection row. */
  private def liveBrowser(c: Connection,secret: String): Option[Identity] = library.browser(c,directory(c),secret).flatMap(identity(c,_))
  private def revoked: DomainError = DomainError("unauthorized","session expired or revoked")
  def browser(secret: String): Identity = db.transaction(c => liveBrowser(c,secret).getOrElse(throw revoked))
  def refreshBrowser(secret: String): UserInfo = db.transaction { c =>
    val users=directory(c)
    // The user's projection row is read before the session's row is taken, the order of every unit that pins: a
    // renewal that waits for `ch_users` (a start beside this process holds it from its migration 009 to the end of
    // its first transaction) then holds no session's row, which that start's removal of sessions needs. The session
    // is judged again under its row's lock; a concurrent logout must never recreate a session.
    library.browser(c,users,secret).flatMap(session => identity(c,session).filter(_ => library.pin(c,users,session))).getOrElse(throw revoked).user
  }
  /** The re-check of a browser session that a unit resolved before, in the unit of the operation it guards: the
    * library's `live` for the session's credential, and the enabled projection row. */
  private[chronicle] def currentBrowser(c: Connection,identity: Identity): Identity = {
    identity.requireBrowser()
    Some(credential(identity)).filter(library.live(c,directory(c),_)).flatMap(this.identity(c,_)).getOrElse(throw revoked)
  }
  /** The identity of a presented bearer secret: the library's answer for it under this unit's directory (the token of
    * that secret, issued or configured, not revoked, its owner enabled in the directory; the owner's fingerprint is not
    * asked for a token), and the owner's enabled projection row. A value that has not the form of a secret is not
    * looked up, and is answered as a secret that no token has. */
  def bearer(secret: String): Identity = db.transaction { c =>
    library.grant(c,directory(c),secret).flatMap(grant => Projection.login(c,grant.credential.userId).map { login =>
      val (scopes,operateJobs)=ChronicleAccounts.granted(grant.scopes)
      Identity(UserInfo(grant.credential.userId,login,scopes),false,grant.credential.digest,Some(TokenAuthority(ChronicleAccounts.tokenId(grant.credential.tokenId),operateJobs)))
    }).getOrElse(throw DomainError("unauthorized","invalid agent credential"))
  }
  /** A sign-out by the session's credential: the user's projection row shared, then the library's `endSession`, which
    * takes the session's row, judges the session under it and removes it. It takes neither the owner's mutation mutex
    * nor the library's exclusion of the owner, so it is answered while a long mutation of the same owner runs. */
  private def endBrowser(c: Connection,i: Identity): Unit = {
    shareUser(c,i)
    try library.endSession(c,directory(c),credential(i)) catch { case AccountFailure("unauthorized") => throw revoked }
  }
  def logout(i: Identity): Unit = db.transaction(c => endBrowser(c,i))
  def accountLogout(i: Identity,actors: Vector[String]): Unit = db.transaction { c =>
    endBrowser(c,i)
    // A session that is not live is refused before the actor is judged; an actor that is refused ends the unit, and
    // then the session is not removed.
    AccountJson.requireActor(actors,i.user.id)
  }
  /** The owner's tokens as Chronicle lists them: the library's list, ordered and cut here (those that are not revoked
    * first, then the configured ones, then by id; at most TokenPolicy.maximumPerOwner). Each token with whether it has
    * OperateJobs, which its typed `TokenInfo` never carries. */
  private def ownedTokens(c: Connection,owner: String): List[(ListedToken,Boolean)] =
    library.tokens(c,owner).sortBy(token => (token.revoked,token.source!=ConfiguredTokens.Source,token.id)).take(TokenPolicy.maximumPerOwner).toList.map { token =>
      val (scopes,operateJobs)=ChronicleAccounts.granted(token.scopes)
      (ListedToken(ChronicleAccounts.typed(token,scopes),if(token.source==ConfiguredTokens.Source) TokenSource.StaticConfig else TokenSource.Issued),operateJobs)
    }
  private def listedTokens(c: Connection,owner: String): List[ListedToken] = ownedTokens(c,owner).map(_._1)
  def tokens(i: Identity): TokensResult = { i.requireBrowser(); db.transaction { c => currentBrowser(c,i); TokensResult(listedTokens(c,i.user.id)) } }
  private def accountUser(c: Connection,i: Identity): AccountUser = {
    val hash=Sql.one(c,"SELECT credential FROM ch_users WHERE id=? AND enabled",i.user.id)(_.getString(1)).getOrElse(throw DomainError("unauthorized","session revoked"))
    AccountUser(i.user.id,"human",i.user.login,Some(i.user.login),Some(hash),true,if(config.users.exists(_.id==i.user.id)) AccountOrigin.Declarative else AccountOrigin.Imperative)
  }
  /** `all`: the request opted into every account scope (`X-Account-Scopes: all`); otherwise the typed scopes only, as before. */
  private def accountToken(token: ListedToken,operateJobs: Boolean,all: Boolean): AccountToken = {
    val t=token.info
    AccountToken(t.id.toString,t.name,if(token.source==TokenSource.StaticConfig) "configured" else "issued",Some(t.createdAt),t.revoked,(t.scopes.map(_.toString)++Option.when(all && operateJobs)(JobOperations.scope)).toVector)
  }
  def account(i: Identity,all: Boolean): (AccountUser,Vector[AccountToken]) = db.transaction { c =>
    val current=currentBrowser(c,i)
    val user=accountUser(c,current)
    val tokens=ownedTokens(c,current.user.id).map((token,operateJobs) => accountToken(token,operateJobs,all)).toVector
    currentBrowser(c,i)
    (user,tokens)
  }
  /** Whether the user's projection row is enabled, shared until the commit: a unit that acts for a credential holds it
    * against a disabling. */
  private def userShared(c: Connection,id: String): Boolean = Sql.one(c,"SELECT id FROM ch_users WHERE id=? AND enabled FOR SHARE",id)(_.getString(1)).nonEmpty
  /** The user's projection row, shared until the commit: a unit that acts for a session holds it against a disabling. */
  private def shareUser(c: Connection,i: Identity): Unit = {
    i.requireBrowser()
    Check(userShared(c,i.user.id),"unauthorized","session revoked")
  }
  /** The caller's session and user, held until the commit: the projection row shared, then the library's `pin`, which
    * takes the session's row and judges the session under it. No other unit ends the session or disables the user
    * before this one ends. */
  private def lockBrowser(c: Connection,i: Identity): Unit = {
    shareUser(c,i)
    if(!library.pin(c,directory(c),credential(i))) throw revoked
  }
  /** What a mint and a revocation hold, in the order of every unit (the caller holds the owner's mutation mutex): the
    * library's exclusion of the owner, which its `issue` and `revoke` take and which a unit that will call one of them
    * takes before it takes a row; the projection row, shared; the session's row, by the library's `pin`, which judges
    * the session under it. The directory of the unit, read once, for the library's operation that follows. The
    * exclusion orders a mint and a revocation with a start's installation of the owner's configured tokens, as the
    * table locks on `ch_tokens` did before the tokens moved. */
  private def holdBrowser(c: Connection,i: Identity): Vector[AccountUser] = {
    i.requireBrowser()
    if(declared.contains(i.user.id)) library.lockOwners(c,Vector(i.user.id),Vector.empty) else library.lockOwners(c,Vector.empty,Vector(i.user.id))
    shareUser(c,i)
    val users=directory(c)
    if(!library.pin(c,users,credential(i))) throw revoked
    users
  }
  /** A mint, by the library's `issue` under what `holdBrowser` holds. Chronicle judges the name and the scopes itself
    * first, each with its own refusal (the name's length, then its characters: a control character is refused since the
    * tokens moved; then the scopes), so that the one `invalid` the library answers after them is the limit's: an owner
    * holds at most TokenPolicy.maximumPerOwner tokens that are not revoked, issued and configured together. */
  private def issueHeld(c: Connection,users: Vector[AccountUser],i: Identity,name: String,scopes: List[Scope],operateJobs: Boolean): TokenResult = {
    Check.text(name,128); Check(!name.exists(_.isControl),"invalid","invalid token name")
    val stored=ChronicleAccounts.stored(scopes,operateJobs)
    Check(scopes.nonEmpty && scopes.distinct.size==scopes.size && (!scopes.contains(Scope.Raw)||scopes.contains(Scope.Read)) && (!operateJobs||scopes.contains(Scope.Read)) && ChronicleAccounts.rules.scopes(stored),"invalid","invalid scopes")
    val issued=try library.issue(c,users,credential(i),name,stored) catch {
      case AccountFailure("invalid") => throw DomainError("invalid","token limit")
      case AccountFailure("unauthorized") => throw revoked
    }
    TokenResult(ChronicleAccounts.typed(issued.token,scopes),Some(issued.secret))
  }
  private def mintToken(c: Connection,i: Identity,name: String,scopes: List[Scope],operateJobs: Boolean): TokenResult =
    issueHeld(c,holdBrowser(c,i),i,name,scopes,operateJobs)
  /** A revocation, by the library's `revoke` under what `holdBrowser` holds, of the token whose id is `id`'s canonical
    * text: another owner's and an unknown one are `not-found`, a configured one is `forbidden` and stays as it is. */
  private def revokeHeld(c: Connection,users: Vector[AccountUser],i: Identity,id: UUID): Unit =
    try library.revoke(c,users,credential(i),id.toString) catch {
      case AccountFailure("forbidden") => throw DomainError("forbidden","configuration-managed token is immutable")
      case AccountFailure("not-found") => throw DomainError("not-found","token not found")
      case AccountFailure("unauthorized") => throw revoked
    }
  private def revokeToken(c: Connection,i: Identity,id: UUID): Unit = revokeHeld(c,holdBrowser(c,i),i,id)
  /** OperateJobs can be requested only by a request that opted into every account scope (`all`). */
  def issueAccountToken(i: Identity,name: String,scopes: Vector[String],actors: Vector[String],all: Boolean): AccountIssued = db.transaction { c =>
    Sql.lock(c,s"mutation:${i.user.id}")
    val users=holdBrowser(c,i)
    AccountJson.requireActor(actors,i.user.id)
    Check(all || !scopes.contains(JobOperations.scope),"invalid","invalid scopes")
    val (parsed,operateJobs)=JobOperations.scopes(scopes).getOrElse(throw DomainError("invalid","invalid scopes"))
    val issued=issueHeld(c,users,i,name,parsed,operateJobs)
    AccountIssued(accountToken(ListedToken(issued.token,TokenSource.Issued),operateJobs,all),issued.secret.get)
  }
  /** The path's id is read as a UUID, and the token is named to the library by that UUID's canonical text: an id in
    * another case names the same token, and a text that is no UUID names none. */
  def revokeAccountToken(i: Identity,id: String,actors: Vector[String]): Unit = db.transaction { c =>
    Sql.lock(c,s"mutation:${i.user.id}")
    val users=holdBrowser(c,i)
    AccountJson.requireActor(actors,i.user.id)
    val parsed=scala.util.Try(UUID.fromString(id)).getOrElse(throw DomainError("not-found","token not found"))
    revokeHeld(c,users,i,parsed)
  }
  def groups(i: Identity): GroupsResult = { i.requireBrowser(); db.transaction { c =>
    val gs = Sql.rows(c,"SELECT g.* FROM ch_groups g JOIN ch_members m ON m.group_id=g.id WHERE m.user_id=? ORDER BY g.id LIMIT 100",i.user.id) { r => val id = r.getObject("id",classOf[UUID]); GroupInfo(id,r.getString("name"),r.getString("owner"),Sql.rows(c,"SELECT user_id FROM ch_members WHERE group_id=? ORDER BY user_id LIMIT 100",id)(_.getString(1))) }
    val invites = Sql.rows(c,"SELECT id,group_id,target,expires FROM ch_invites WHERE target=? AND NOT accepted AND expires>now() ORDER BY id LIMIT 100",i.user.id)(r => InviteInfo(r.getObject(1,classOf[UUID]),r.getObject(2,classOf[UUID]),r.getString(3),r.getTimestamp(4).toInstant.toString))
    GroupsResult(gs,invites)
  }}
  def receipt(i: Identity,id: UUID): Result = { i.requireBrowser(); db.transaction(c => Sql.one(c,"SELECT result FROM ch_mutations WHERE owner=? AND request_id=?",i.user.id,id)(r => Wire.decode(Result.codecJson,Sql.json(r,"result"))).getOrElse(throw DomainError("not-found","receipt not found"))) }
  def previewRetryFailed(i: Identity): RetryFailedPlan = {
    i.requireOperator(Operation.PreviewRetryFailed()); i.requireScope(Scope.Read)
    db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      db.profiles.resolve(OwnerTargets.read(c,i.user.id,false).profile)
      RetryFailedJobs.preview(c,i.user.id,db.indexingDefaultEnabled)
    }
  }
  def previewOwnerReindex(i: Identity): OwnerReindexPlan = {
    i.requireBrowser(); i.requireScope(Scope.Read)
    db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      currentBrowser(c,i)
      val plan=OwnerReindex.preview(c,i.user.id,db.profiles,db.indexingDefaultEnabled)
      OwnerReindexPlan(plan.currentTargetProfile,plan.targetProfile,plan.selectionHash,plan.heads,plan.alreadyCurrent,plan.replacements)
    }
  }
  def previewOwnerProfileSwitch(i: Identity): OwnerProfileSwitch.Preview = {
    i.requireBrowser(); i.requireScope(Scope.Read)
    db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      c.setReadOnly(true)
      currentBrowser(c,i)
      OwnerProfileSwitch.preview(c,i.user.id,db.profiles)
    }
  }
  def applyOwnerProfileSwitch(i: Identity,request: OwnerProfileSwitch.Apply,actors: Vector[String]): Unit = {
    i.requireBrowser(); i.requireScope(Scope.Read)
    val owner=i.user.id
    db.transaction { c =>
      Sql.lock(c,s"mutation:$owner")
      lockBrowser(c,i)
      AccountJson.requireActor(actors,owner)
      val result=withMutationReceipt(c,owner,request.requestId,request.digest,None) {
        OwnerProfileSwitch(c,owner,request,db.profiles)
        currentBrowser(c,i)
        Result.Mutation(MutationReceipt(request.requestId,OwnerProfileSwitch.operation,None))
      }.result
      Check(result==Result.Mutation(MutationReceipt(request.requestId,OwnerProfileSwitch.operation,None)),
        "unavailable","profile switch receipt unavailable")
    }
  }
  def reindexStatus(i: Identity,id: UUID): ReindexStatusResult = {
    i.requireBrowser(); i.requireScope(Scope.Read)
    db.transaction { c => c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ); currentBrowser(c,i); ReindexCohort.status(c,i.user.id,id) }
  }
  def mutate(i: Identity,e: ClientEnvelope): Result = receipted(i,e).result
  /** A token's job mutation (POST /api/jobs/v1): `mutate` with its receipt's outcome. */
  def operateJob(i: Identity,e: ClientEnvelope): Receipted = receipted(i,e)
  private def receipted(i: Identity,e: ClientEnvelope): Receipted = { i.requireOperator(e.operation)
    e.operation match { case _: Operation.ApplyRetryFailed | _: Operation.ApplyOwnerReindex => i.requireScope(Scope.Read); case _ => () }
    db.transaction { c =>
    Sql.lock(c,s"mutation:${i.user.id}")
    if(!i.browser) currentToken(c,i)
    e.operation match { case _: Operation.ApplyOwnerReindex => currentBrowser(c,i); case _ => () }
    val digest = Wire.hash(Wire.canonical(Wire.encode(Operation.codecJson,e.operation)))
    withMutationReceipt(c,i.user.id,e.requestId,digest,i.token.map(_.id)) {
      // A token's fresh execution is charged before any effect; a replay of a stored result is not.
      if(!i.browser) JobOperations.admitted(e.operation).foreach(jobs.charge(i.user.id,_))
      mutationResult(c,i,e)
    }
  }}
  /** After the owner mutation mutex: the token is still the owner's under its id, unrevoked, with OperateJobs and an
    * enabled owner, and stays so until commit. The owner's projection row is shared, then the token's row is taken by
    * the library's `pin`, which judges the token under it (shared: every revocation, rewrite and removal of the row
    * waits for it; a revocation by the owner takes the same mutex first), and the token's grant is read again under
    * the pin for the right the unit acts by. A disabling waits for the projection row. */
  private def currentToken(c: Connection,i: Identity): Unit = {
    val users=tokenCredential(i).filter(_ => userShared(c,i.user.id)).map(token => (token,directory(c)))
    val held=users.exists((token,all) => library.pin(c,all,token) && library.grant(c,all,token).exists(_.scopes.contains(JobOperations.scope)))
    Check(held,"unauthorized","invalid agent credential")
  }
  /** The caller has the owner mutation mutex: a request ID cannot be rebound by a different transport. `token`, the
    * executing token, is recorded by the first execution only. */
  private def withMutationReceipt(c: Connection,owner: String,id: UUID,digest: String,token: Option[UUID])(run: => Result): Receipted = {
    Sql.one(c,"SELECT digest,result,token FROM ch_mutations WHERE owner=? AND request_id=?",owner,id) { r => Check(r.getString(1)==digest,"conflict","request ID bound to different payload"); Receipted(Wire.decode(Result.codecJson,Sql.json(r,"result")),true,Option(r.getObject("token",classOf[UUID]))) } match {
      case Some(r) => r
      case None =>
        val response = run
        val stored = Wire.encode(Result.codecJson,response match { case Result.Token(r) => Result.Token(r.copy(secret=None)); case other => other }).noSpaces
        token match {
          case Some(actor) => Sql.exec(c,"INSERT INTO ch_mutations(owner,request_id,digest,result,token) VALUES(?,?,?,?::jsonb,?)",owner,id,digest,stored,actor)
          case None => Sql.exec(c,"INSERT INTO ch_mutations VALUES(?,?,?,?::jsonb)",owner,id,digest,stored)
        }
        Receipted(response,false,token)
    }
  }
  private def mutationResult(c: Connection,i: Identity,e: ClientEnvelope): Result = e.operation match {
    case _: Operation.ApplyRetryFailed | _: Operation.ApplyOwnerReindex =>
      // Eligibility can return A→AB→A; a rejected request ID must never become executable again.
      val detail=if(e.operation.isInstanceOf[Operation.ApplyRetryFailed]) "retry selection changed; preview again" else "owner reindex selection changed; preview again"
      val savepoint=c.setSavepoint()
      val result=try mutation(c,i,e) catch {
        case failure: DomainError if failure.code=="conflict" =>
          c.rollback(savepoint)
          Result.Error(Failure("conflict",detail))
      }
      c.releaseSavepoint(savepoint)
      result
    case _ => mutation(c,i,e)
  }
  private def mutation(c: Connection,i: Identity,e: ClientEnvelope): Result = {
    val owner = i.user.id
    def receipt(op: String,id: Option[UUID]): Result = Result.Mutation(MutationReceipt(e.requestId,op,id))
    def groupOwner(id: UUID): Unit = Check(Sql.one(c,"SELECT 1 FROM ch_groups WHERE id=? AND owner=? FOR UPDATE",id,owner)(_ => true).contains(true),"not-found","group not found")
    e.operation match {
      case Operation.MintToken(name,scopes) => Result.Token(mintToken(c,i,name,scopes,false))
      case Operation.RevokeToken(id) => revokeToken(c,i,id); receipt("RevokeToken",Some(id))
      case Operation.CreateGroup(name) =>
        Check.text(name,128)
        Check(Sql.one(c,"SELECT count(*) FROM ch_members WHERE user_id=?",owner)(_.getInt(1)).get < 100,"invalid","group limit")
        val id = UUID.randomUUID(); Sql.exec(c,"INSERT INTO ch_groups VALUES(?,?,?)",id,owner,name); Sql.exec(c,"INSERT INTO ch_members VALUES(?,?)",id,owner); receipt("CreateGroup",Some(id))
      case Operation.Invite(id,target) =>
        groupOwner(id)
        Check(Sql.one(c,"SELECT 1 FROM ch_users WHERE id=? AND enabled",target)(_ => true).contains(true),"not-found","user not found")
        Check(Sql.one(c,"SELECT count(*) FROM ch_members WHERE group_id=?",id)(_.getInt(1)).get < 100,"invalid","member limit")
        Check(Sql.one(c,"SELECT count(*) FROM ch_invites WHERE group_id=? AND NOT accepted AND expires>now()",id)(_.getInt(1)).get < 100,"invalid","invitation limit")
        val invitation = UUID.randomUUID(); Sql.exec(c,"INSERT INTO ch_invites(id,group_id,target,expires) VALUES(?,?,?,now()+interval '24 hours')",invitation,id,target); receipt("Invite",Some(invitation))
      case Operation.AcceptInvite(id,confirm) =>
        Check(confirm,"invalid","explicit sharing confirmation required")
        val group = Sql.one(c,"SELECT group_id FROM ch_invites WHERE id=? AND target=? AND NOT accepted AND expires>now() FOR UPDATE",id,owner)(_.getObject(1,classOf[UUID])).getOrElse(throw DomainError("not-found","invitation not found"))
        Check(Sql.one(c,"SELECT count(*) FROM ch_members WHERE user_id=?",owner)(_.getInt(1)).get < 100,"invalid","group limit")
        Sql.exec(c,"INSERT INTO ch_members VALUES(?,?) ON CONFLICT DO NOTHING",group,owner); Sql.exec(c,"UPDATE ch_invites SET accepted=true WHERE id=?",id); receipt("AcceptInvite",Some(group))
      case Operation.RemoveMember(id,user) => groupOwner(id); Check(user!=owner,"invalid","owner cannot be removed"); Sql.exec(c,"DELETE FROM ch_members WHERE group_id=? AND user_id=?",id,user); receipt("RemoveMember",Some(id))
      case Operation.LeaveGroup(id) =>
        Check(!Sql.one(c,"SELECT 1 FROM ch_groups WHERE id=? AND owner=?",id,owner)(_ => true).contains(true),"invalid","owner must delete group")
        Sql.exec(c,"DELETE FROM ch_members WHERE group_id=? AND user_id=?",id,owner); receipt("LeaveGroup",Some(id))
      case Operation.DeleteGroup(id) => groupOwner(id); Sql.exec(c,"DELETE FROM ch_groups WHERE id=?",id); receipt("DeleteGroup",Some(id))
      case Operation.ApplyRetryFailed(targetProfile,selectionHash,confirm) =>
        db.profiles.resolve(OwnerTargets.read(c,owner,true).profile)
        Result.RetryFailed(RetryFailedJobs(c,owner,e.requestId,targetProfile,selectionHash,confirm,db.indexingDefaultEnabled))
      case Operation.ApplyOwnerReindex(targetProfile,selectionHash,confirm) =>
        val result=OwnerReindex(c,owner,e.requestId,targetProfile,selectionHash,confirm,db.profiles,db.indexingDefaultEnabled)
        Result.OwnerReindexed(OwnerReindexResult(result.requestId,result.targetProfile,result.heads,result.queued,result.alreadyCurrent,result.invalidatedClaims))
      case Operation.RetryJob(id) =>
        db.profiles.resolve(OwnerTargets.read(c,owner,true).profile)
        Jobs.retry(c,owner,id,db.indexingDefaultEnabled); receipt("RetryJob",Some(id))
      case Operation.Purge(id) =>
        // First the source's live upload, in the writers' lock order (attempt row, then source row): it waits for a part
        // or commit in flight, which then ends; a later part or commit finds the attempt aborted (gone).
        Sql.exec(c,"UPDATE ch_uploads SET phase='Aborted',failure=?,terminal_at=clock_timestamp() WHERE owner=? AND source_key=(SELECT source_key FROM ch_sources WHERE id=? AND owner=?) AND phase='Open'",Uploads.purged,owner,id,owner)
        Check(Sql.exec(c,"UPDATE ch_sources SET tombstone=true,published=NULL WHERE id=? AND owner=?",id,owner)==1,"not-found","session not found")
        Sql.exec(c,"DELETE FROM ch_chunks WHERE generation IN(SELECT id FROM ch_generations WHERE session_id=?)",id); Sql.exec(c,"DELETE FROM ch_generations WHERE session_id=?",id); Sql.exec(c,"DELETE FROM ch_jobs WHERE session_id=?",id); Sql.exec(c,"DELETE FROM ch_revisions WHERE session_id=?",id)
        receipt("Purge",Some(id))
      case Operation.Logout() => endBrowser(c,i); receipt("Logout",None)
      case _ => throw DomainError("invalid","not a mutation")
    }
  }
}
object Auth {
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
