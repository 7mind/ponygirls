package chronicle
import chronicle.api.*
import cats.effect.IO
import ponygirls.auth.{AccountCredential,AccountFailure,AccountJson,AccountOrigin,AccountOutcome,AccountRejection,AccountReply,AccountRequest,AccountSession,AccountSessions,AccountToken,AccountUser,DeclarativeLogin,DeclaredDirectory,Derived,IdentityHistory,ImperativeAccountApi,ImperativeAccounts,ImperativeSettings,ImperativeTransactions,IndexingAccountTransactions,IndexingPreferences,IndexingService,LoginAttempt,LoginDecision,SignedIn}
import ponygirls.auth.boundary.ConfiguredTokens

/** Chronicle's sessions for the shared imperative-account core in one unit ([[AccountUnit]]): Chronicle's part of each
  * call, and the library's own sessions of the unit (`AccountStore.sessions`), to which the call passes on. The
  * projection of the directory holds a row for every imperative account that has been active, and every row of it,
  * configured, disabled or removed from configuration, is a retained identity that no new account may take.
  * `directory` reads the merged directory in the unit; it is read again on every call, because an operation changes
  * it within its unit. With `holdActor` (the indexing dispatcher's units) the actor's session and its user's row are
  * held until the unit ends.
  *
  * The order of what a unit takes (the design's 2.9): Chronicle's mutation mutex of an owner, the library's exclusion
  * of the owner, the projection row, the session's row. */
private final class ChronicleSessions(unit: AccountUnit,holdActor: Boolean,directory: () => Vector[AccountUser]) extends AccountSessions with IdentityHistory {
  import ChronicleSessions.*
  private val library=unit.accounts.sessions(directory)
  /** Chronicle's mutation mutex of each owner first, so that an operation of the core and a mutation of one owner never
    * overlap; then the library's exclusion. */
  def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = {
    (declarative.sorted++imperative.sorted).foreach(unit.mutex)
    library.lockOwners(declarative,imperative)
  }
  /** The library's answer: only for a canonical secret whose owner is in the directory. */
  def sessionOwner(secret: String): Option[String] = library.sessionOwner(secret)
  def live(session: AccountCredential): Boolean =
    // A sign-out takes the user's row and then the session's row, without the owner's exclusion; so does this.
    if(holdActor) unit.sharedActor(session.userId) && unit.accounts.pin(directory(),session)
    else unit.accounts.live(directory(),session) && unit.enabled(session.userId)
  /** Refused `unavailable` unless the projection row is enabled, before the library writes the session. */
  def establish(user: AccountUser,replaced: Option[String]): AccountSession = {
    if(!unit.enabled(user.id)) throw AccountFailure("unavailable")
    library.establish(user,replaced)
  }
  // A start takes the users' rows before the sessions' rows; so does every removal here.
  def revokeSessions(userId: String,keep: Option[AccountCredential]): Unit = {
    unit.taken(userId)
    library.revokeSessions(userId,keep)
  }
  /** Issued tokens are kept: a disabled owner's tokens are refused by the projection row's gate. */
  def revokeTokens(userId: String): Unit = ()
  /** Insert only: an existing id or login ends the unit, so nothing is ever adopted. */
  def activated(user: AccountUser): Unit = unit.activated(user.id,required(user.login),required(user.passwordHash))
  /** Update only, exactly the projection row. The sessions of a changed credential or of a disabled account are ended
    * by the core, through `revokeSessions`, before it calls this. */
  def updated(user: AccountUser): Unit = {
    val credential=required(user.passwordHash)
    required(unit.taken(user.id))
    if(!unit.updated(user.id,credential,user.enabled)) throw AccountFailure("unavailable")
  }
  /** Chronicle's identity history, every row of the projection by id or by login, beside the library's own (a
    * fingerprint). */
  def retained(username: String): Boolean = unit.retained(username) || library.retained(username)
}
private object ChronicleSessions {
  def required[A](value: Option[A]): A = value.getOrElse(throw AccountFailure("unavailable"))
}

/** Chronicle's credentials: the mapping between [[Identity]] and the credential of the shared account library
  * (ponygirls.auth), over the account units ([[AccountUnits]]). It keeps nothing of its own: every answer is the
  * library's answer for the credential and the user's projection row, read in one unit. `config` is the
  * configuration of this process, whose declaration every unit judges by; `clock` the clock of Chronicle's wiring,
  * which the imperative core's second-factor and lock checks read.
  *
  *  - '''A resolution''' ([[browser]], [[accountSession]], [[bearer]]) is a unit that only reads. A session is
  *    answered when the library finds it live under this process's merged directory (its row, and for a declared
  *    owner the fingerprint the last start wrote) and its user's projection row is enabled; a bearer's secret when
  *    the library finds its token, issued or configured, not revoked and its owner enabled in the directory, and the
  *    owner's projection row is enabled. So a user that any writer disabled is refused at once, and accepted again
  *    once it is enabled; a process whose declaration is older than the last start's is fenced by the projection row
  *    where the library does not fence it (a token's owner, design amendment A4).
  *  - '''A re-check''' ([[current]]) judges an identity that a unit resolved before, in the unit of the operation it
  *    guards: the library's `live` for the session's credential, and the enabled projection row.
  *  - '''A renewal''' ([[refresh]]) holds the session until its unit ends (the library's `pin`): a sign-out beside it
  *    takes effect before it or after it, and a renewal never answers for a session that a sign-out ended.
  *  - '''A sign-out''' ([[logout]], [[accountLogout]]) ends the session of its identity and no other, under the
  *    shared projection row and the session's own exclusion: it takes neither the owner's mutation mutex nor the
  *    library's exclusion of the owner. One that is refused, for a session that is not live or for its actor, ends
  *    nothing and advances no epoch.
  *  - '''The token list''' and '''the account view''' ([[tokens]], [[account]]) are units that only read, each with
  *    its re-check; the list is ordered and cut here.
  *  - '''A sign-in''' ([[legacyLogin]], [[accountLogin]], [[dispatchedLogin]]) verifies no password in a unit (owner
  *    decision Q266): its derivations are made between its units, and a unit that lacks one writes nothing.
  *  - '''The imperative core''' ([[imperative]], [[indexing]]) runs in a unit over Chronicle's sessions
  *    ([[ChronicleSessions]]), which put the mutation mutex before the library's exclusion and the projection beside
  *    the library's rows.
  *
  * Every refusal's code and text is `Auth`'s of before the accounts had a port. */
final class Credentials(units: AccountUnits,config: Config,clock: java.time.Clock) {
  private val allScopes = List(Scope.Ingest,Scope.Read,Scope.Raw)
  /** Present exactly while the master switch is on. */
  val accounts: Option[ImperativeAccess] = ImperativeAccess.load(config)
  /** The declared users as this process has them, with the password hashes of their hash files: read once, with the
    * imperative settings while the master switch is on and at the first use otherwise, and static until restart like
    * the rest of the configuration. Every unit of this process judges a session by it: a declared user's session is
    * live here only while this declaration of the user is the one last installed (the fingerprint the start wrote),
    * so a process whose declaration is older than the last start refuses that user's sessions until it stops. */
  lazy val declared: DeclaredDirectory = accounts.fold(DeclaredUsers.directory(DeclaredUsers.load(config)))(_.declared)
  /** The merged directory of a unit: the declared users and, while the master switch is on, the active imperative
    * accounts. One read. */
  private[chronicle] def directory(unit: AccountReading): Vector[AccountUser] = unit.accounts.directory(accounts.map(_.settings),declared)
  /** The identity of a session that the library answered live, when the user's projection row is enabled too. */
  private def identity(unit: AccountReading,session: AccountCredential): Option[Identity] =
    unit.login(session.userId).map(login => Identity(UserInfo(session.userId,login,allScopes),true,session.digest,None,Some(session.tokenId)))
  /** A configured login takes the library's declared sign-in; while imperative accounts are on, any other login is
    * decided by the imperative core, without a TOTP code. Neither verifies a password in the unit (owner decision
    * Q266): `derived` holds the derivations made before it began, and a login that needs another raises
    * `DerivationRequired` before anything is written. The caller lets that end the unit, inside
    * `Auth.derivations.blocking`, which makes the derivation with no unit open and runs a new one. */
  private def decide[A](unit: AccountUnit,derived: Derived,loginName: String,password: String,previous: Option[String])(configured: => A)(imperativeUser: SignedIn => A): LoginOutcome[A] =
    accounts.fold(LoginDecision.NotImperative)(access => imperative(unit,access,derived).login(loginName,password,None,previous)) match {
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
    val users=directory(unit)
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
  /** The imperative core in a unit, over Chronicle's sessions. It derives nothing there: `derived` holds the password
    * derivations made before the unit began, and an operation that needs another raises `DerivationRequired`. */
  private def core(unit: AccountUnit,settings: Option[ImperativeSettings],declared: DeclaredDirectory,derived: Derived,holdActor: Boolean): ImperativeAccounts = {
    val sessions=new ChronicleSessions(unit,holdActor,() => unit.accounts.directory(settings,declared))
    unit.accounts.imperativeOver(settings,declared,sessions,sessions,derived,clock)
  }
  private def imperative(unit: AccountUnit,access: ImperativeAccess,derived: Derived): ImperativeAccounts =
    core(unit,Some(access.settings),access.declared,derived,holdActor=false)
  /** One unit per call, kept whatever `work` returns: a rejection may carry a failure counter. A `work` that raises
    * leaves nothing and its failure passes unchanged, `DerivationRequired` too: the dispatcher then makes the
    * derivation with no unit open and calls `run` again. */
  def imperative(access: ImperativeAccess): ImperativeTransactions = new ImperativeTransactions {
    def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] = IO.blocking(units.write(unit => work(imperative(unit,access,derived))))
  }
  /** The indexing dispatcher's units: the core, whose sessions hold the actor's session and its user's row until the
    * unit ends, and the owners' indexing preferences of the unit. */
  def indexing(plane: AccountPlane): IndexingAccountTransactions = new IndexingAccountTransactions {
    def run[A](derived: Derived)(work: (ImperativeAccounts,IndexingPreferences) => A): IO[A] = IO.blocking(units.write { unit =>
      val imperativeCore=core(unit,plane.access.map(_.settings),plane.declared,derived,holdActor=true)
      work(imperativeCore,unit.accounts.indexing(IndexingService.Chronicle,config.indexingPolicy))
    })
  }
  /** The live browser session of the presented cookie, as the account plane names it. */
  def accountSession(secret: String): Option[AccountCredential] =
    if(secret.isEmpty) None else units.read(unit => liveBrowser(unit,secret)).map(Credentials.credential)
  /** The session of a presented secret: the library's answer for it under this unit's directory (the session's row, and
    * for a declared owner the fingerprint), and the owner's enabled projection row. */
  private def liveBrowser(unit: AccountReading,secret: String): Option[Identity] = unit.accounts.browser(directory(unit),secret).flatMap(identity(unit,_))
  def browser(secret: String): Identity = units.read(unit => liveBrowser(unit,secret).getOrElse(throw Credentials.revoked))
  def refresh(secret: String): UserInfo = units.write { unit =>
    val users=directory(unit)
    // The user's projection row is read before the session's row is taken, the order of every unit that pins: a
    // renewal that waits for the projection (a start beside this process holds it to the end of its first unit) then
    // holds no session's row, which that start's removal of sessions needs. The session is judged again under its
    // own exclusion; a concurrent sign-out must never recreate a session.
    unit.accounts.browser(users,secret).flatMap(session => identity(unit,session).filter(_ => unit.accounts.pin(users,session))).getOrElse(throw Credentials.revoked).user
  }
  /** The re-check of a browser session that a unit resolved before, in the unit of the operation it guards: the
    * library's `live` for the session's credential, and the enabled projection row. */
  private[chronicle] def current(unit: AccountReading,identity: Identity): Identity = {
    identity.requireBrowser()
    Some(Credentials.credential(identity)).filter(unit.accounts.live(directory(unit),_)).flatMap(this.identity(unit,_)).getOrElse(throw Credentials.revoked)
  }
  /** The identity of a presented bearer secret: the library's answer for it under this unit's directory (the token of
    * that secret, issued or configured, not revoked, its owner enabled in the directory; the owner's fingerprint is not
    * asked for a token), and the owner's enabled projection row. A value that has not the form of a secret is not
    * looked up, and is answered as a secret that no token has. */
  def bearer(secret: String): Identity = units.read { unit =>
    unit.accounts.grant(directory(unit),secret).flatMap(grant => unit.login(grant.credential.userId).map { login =>
      val (scopes,operateJobs)=ChronicleAccounts.granted(grant.scopes)
      Identity(UserInfo(grant.credential.userId,login,scopes),false,grant.credential.digest,Some(TokenAuthority(ChronicleAccounts.tokenId(grant.credential.tokenId),operateJobs)))
    }).getOrElse(throw DomainError("unauthorized","invalid agent credential"))
  }
  /** A sign-out by the session's credential: the user's projection row shared, then the library's `endSession`, which
    * takes the session's own exclusion, judges the session under it and removes it. It takes neither the owner's
    * mutation mutex nor the library's exclusion of the owner, so it is answered while a long mutation of the same owner
    * runs. */
  private[chronicle] def end(unit: AccountUnit,i: Identity): Unit = {
    i.requireBrowser()
    Check(unit.shared(i.user.id),"unauthorized","session revoked")
    try unit.accounts.endSession(directory(unit),Credentials.credential(i)) catch { case AccountFailure("unauthorized") => throw Credentials.revoked }
  }
  def logout(i: Identity): Unit = units.write(unit => end(unit,i))
  def accountLogout(i: Identity,actors: Vector[String]): Unit = units.write { unit =>
    end(unit,i)
    // A session that is not live is refused before the actor is judged; an actor that is refused ends the unit, and
    // then the session is not removed.
    AccountJson.requireActor(actors,i.user.id)
  }
  /** The owner's tokens as Chronicle lists them: the library's list, ordered and cut here (those that are not revoked
    * first, then the configured ones, then by id; at most TokenPolicy.maximumPerOwner). Each token with whether it has
    * OperateJobs, which its typed `TokenInfo` never carries. */
  private def ownedTokens(unit: AccountReading,owner: String): List[(ListedToken,Boolean)] =
    unit.accounts.tokens(owner).sortBy(token => (token.revoked,token.source!=ConfiguredTokens.Source,token.id)).take(TokenPolicy.maximumPerOwner).toList.map { token =>
      val (scopes,operateJobs)=ChronicleAccounts.granted(token.scopes)
      (ListedToken(ChronicleAccounts.typed(token,scopes),if(token.source==ConfiguredTokens.Source) TokenSource.StaticConfig else TokenSource.Issued),operateJobs)
    }
  def tokens(i: Identity): TokensResult = { i.requireBrowser(); units.read { unit => current(unit,i); TokensResult(ownedTokens(unit,i.user.id).map(_._1)) } }
  private def accountUser(unit: AccountReading,i: Identity): AccountUser = {
    val hash=unit.credential(i.user.id).getOrElse(throw DomainError("unauthorized","session revoked"))
    AccountUser(i.user.id,"human",i.user.login,Some(i.user.login),Some(hash),true,if(config.users.exists(_.id==i.user.id)) AccountOrigin.Declarative else AccountOrigin.Imperative)
  }
  def account(i: Identity,all: Boolean): (AccountUser,Vector[AccountToken]) = units.read { unit =>
    val live=current(unit,i)
    val user=accountUser(unit,live)
    val tokens=ownedTokens(unit,live.user.id).map((token,operateJobs) => Credentials.accountToken(token,operateJobs,all)).toVector
    current(unit,i)
    (user,tokens)
  }
}
object Credentials {
  private[chronicle] def revoked: DomainError = DomainError("unauthorized","session expired or revoked")
  /** A browser session as the library names it: by its owner, its id and the digest of its secret. An identity that no
    * resolution made has no session id and is live nowhere. */
  private[chronicle] def credential(i: Identity): AccountCredential = AccountCredential(i.user.id,"human",i.session.getOrElse(""),i.credentialHash,true)
  /** A bearer's token as the library names it: by its owner, its id in the canonical text and the digest of its
    * secret. */
  private[chronicle] def tokenCredential(i: Identity): Option[AccountCredential] = i.token.map(token => AccountCredential(i.user.id,"human",token.id.toString,i.credentialHash,false))
  /** `all`: the request opted into every account scope (`X-Account-Scopes: all`); otherwise the typed scopes only, as before. */
  private[chronicle] def accountToken(token: ListedToken,operateJobs: Boolean,all: Boolean): AccountToken = {
    val t=token.info
    AccountToken(t.id.toString,t.name,if(token.source==TokenSource.StaticConfig) "configured" else "issued",Some(t.createdAt),t.revoked,(t.scopes.map(_.toString)++Option.when(all && operateJobs)(JobOperations.scope)).toVector)
  }
}
