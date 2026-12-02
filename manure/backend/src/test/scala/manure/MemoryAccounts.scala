package manure

import ponygirls.auth.{AccountCredential,AccountFailure,AccountIssued,AccountLogin,AccountOrigin,AccountSession,AccountSessions,AccountToken,AccountUser,DeclaredDirectory,Derived,IdentityHistory,IndexingChoice,IndexingPolicy,IndexingPreference,IndexingPreferences,ImperativeAccounts,ImperativeSettings,MemoryImperativeUsers}

/** A browser session (`metadata` empty) or an issued token. `passwordHash` is the password hash its owner had when a
  * session was established: the session lives only while the owner still has it. */
private[manure] final case class MemoryAccountRow(credential: AccountCredential,metadata: Option[AccountToken],passwordHash: Option[String])
/** `fingerprints` are the ids ever reconciled, kept as tombstones after removal: the reconcile scope. */
private[manure] final case class MemoryAccountState(users: Vector[AccountUser],rows: Vector[MemoryAccountRow],fingerprints: Set[String],
  indexing: Map[String,IndexingPreference] = Map.empty)
private[manure] object MemoryAccountState:
  val empty = MemoryAccountState(Vector.empty,Vector.empty,Set.empty)

/** Contract dummy: immutable transaction snapshots, not a PostgreSQL lock model. Imperative accounts use the
  * shared handwritten store `imperative` (the caller undoes its writes when the transaction fails); `creators`
  * tells whether an artifact records the user id as its creator.
  *
  * A session or a token is judged against the directory presented with it, as the shared account store judges it: its
  * owner is in that directory, enabled and human; a declared owner's entry there is the one last reconciled (a changed
  * password file refuses the owner's credentials before any reconciliation); and a session's owner still has the
  * password hash the session was established under.
  */
private[manure] final class MemoryAuthTxn(initial: MemoryAccountState,imperativeUsers: MemoryImperativeUsers,creators: String => Boolean) extends AuthTxn:
  var state: MemoryAccountState = initial
  private def require(value: Boolean,code: String): Unit = if !value then throw AccountFailure(code)
  private def eligible(user: AccountUser): Boolean = user.enabled && user.userType == "human"
  /** What reconciliation records of a declared user; an imperative user's authority is the row its caller read. */
  private def fingerprint(user: AccountUser): (String,String,Option[String],Option[String],Boolean) = (user.id,user.userType,user.login,user.passwordHash,user.enabled)
  private def current(user: AccountUser): Boolean = user.origin match
    case AccountOrigin.Declarative => state.users.exists(reconciled => fingerprint(reconciled) == fingerprint(user))
    case AccountOrigin.Imperative => true
  private def active(row: MemoryAccountRow): Boolean = !row.metadata.exists(_.revoked)
  private def live(users: Vector[AccountUser],row: MemoryAccountRow): Boolean = active(row) && users.find(_.id == row.credential.userId).exists { owner =>
    eligible(owner) && current(owner) && (!row.credential.browser || owner.passwordHash.nonEmpty && owner.passwordHash == row.passwordHash)
  }
  private def principal(users: Vector[AccountUser],session: AccountCredential): Unit =
    require(session.browser && state.rows.exists(r => r.credential == session && live(users,r)),"unauthorized")
  def initialize(): Unit = ()
  def reconcile(users: Vector[AccountUser]): Unit =
    require(users.forall(_.origin == AccountOrigin.Declarative),"config")
    val scope = state.fingerprints ++ users.map(_.id)
    state = state.copy(users=users,fingerprints=scope)
    // Within the scope, a session that is no longer live is deleted and a token whose owner lost its authority is revoked.
    state = state.copy(rows=state.rows.flatMap { row =>
      if !scope(row.credential.userId) then Some(row)
      else if row.credential.browser then Option.when(live(users,row))(row)
      else if users.exists(u => u.id == row.credential.userId && eligible(u)) then Some(row)
      else Some(row.copy(metadata=row.metadata.map(_.copy(revoked=true))))
    })
  /** Nothing is verified here: `derived` holds whether `password` is the password of the hash of the user the login
    * selects. Without that result the question ends the unit of work `DerivationRequired`, and the store keeps none of
    * the unit's changes. */
  private def login(users: Vector[AccountUser],login: String,password: String,derived: Derived): AccountSession =
    val matches = users.filter(u => u.origin == AccountOrigin.Declarative && u.enabled && u.userType == "human" && u.login.contains(login) &&
      u.passwordHash.exists(derived.signIn(password,_)))
    require(matches.size == 1,"unauthorized")
    establish(matches.head)
  private def establish(user: AccountUser): AccountSession =
    require(eligible(user) && user.passwordHash.nonEmpty && current(user),"unauthorized")
    val secret = SecretCodec.token()
    val credential = AccountCredential(user.id,user.userType,"session-" + java.util.UUID.randomUUID().toString,SecretCodec.sha256(secret),true)
    state = state.copy(rows=state.rows :+ MemoryAccountRow(credential,None,user.passwordHash))
    AccountSession(credential,secret)
  def loginReplacing(users: Vector[AccountUser],loginName: String,password: String,derived: Derived,previous: Option[String]): AccountLogin =
    val session = login(users,loginName,password,derived)
    val replaced = previous.flatMap { secret =>
      val prior = browser(users,secret)
      prior.foreach(_ => logout(users,secret))
      prior
    }
    AccountLogin(session,replaced)
  private def resolve(users: Vector[AccountUser],secret: String,browser: Boolean): Option[AccountCredential] =
    if !SecretCodec.canonical(secret) then None
    else state.rows.filter(r => r.credential.browser == browser && live(users,r) &&
      SecretCodec.verify(secret,r.credential.digest)).map(_.credential).headOption
  def browser(users: Vector[AccountUser],secret: String): Option[AccountCredential] = resolve(users,secret,true)
  def bearer(users: Vector[AccountUser],secret: String): Option[AccountCredential] = resolve(users,secret,false)
  def live(users: Vector[AccountUser],user: String,token: String,digest: String): Boolean =
    state.rows.exists(r => r.credential.userId == user && r.credential.tokenId == token && r.credential.digest == digest && live(users,r))
  def logout(users: Vector[AccountUser],secret: String): Unit =
    val found = browser(users,secret).getOrElse(throw AccountFailure("unauthorized"))
    state = state.copy(rows=state.rows.filterNot(_.credential == found))
  def tokens(owner: String): Vector[AccountToken] = state.rows.filter(_.credential.userId == owner).flatMap(_.metadata)
  def issue(users: Vector[AccountUser],session: AccountCredential,name: String): AccountIssued =
    principal(users,session)
    require(name.nonEmpty && name.length <= 128,"bad-envelope")
    require(tokens(session.userId).count(!_.revoked) < 100,"invalid")
    val secret = SecretCodec.token()
    val id = "issued-" + java.util.UUID.randomUUID().toString
    val metadata = AccountToken(id,name,"issued",Some(java.time.Instant.now().toString),false,Vector("api"))
    val credential = AccountCredential(session.userId,session.userType,id,SecretCodec.sha256(secret),false)
    state = state.copy(rows=state.rows :+ MemoryAccountRow(credential,Some(metadata),None))
    AccountIssued(metadata,secret)
  def revoke(users: Vector[AccountUser],session: AccountCredential,id: String): Unit =
    principal(users,session)
    require(state.rows.exists(r => !r.credential.browser && r.credential.userId == session.userId && r.credential.tokenId == id),"not-found")
    state = state.copy(rows=state.rows.map { r =>
      if r.credential.userId == session.userId && r.credential.tokenId == id then r.copy(metadata=r.metadata.map(_.copy(revoked=true))) else r
    })
  def directory(settings: Option[ImperativeSettings],declared: DeclaredDirectory): Vector[AccountUser] =
    imperative(settings,declared,Derived.none,java.time.Clock.systemUTC()).directory
  def installDeclared(declared: DeclaredDirectory)(reconcile: => Unit): Unit =
    directory(None,declared)
    reconcile
  def imperative(settings: Option[ImperativeSettings],declared: DeclaredDirectory,derived: Derived,clock: java.time.Clock): ImperativeAccounts =
    val history = new IdentityHistory:
      def retained(username: String): Boolean = state.fingerprints(username) || creators(username)
    imperativeUsers.accounts(settings,declared,new MemorySessions(() => directory(settings,declared)),history,derived,clock)
  def indexingPreferences(policy: IndexingPolicy): IndexingPreferences = new IndexingPreferences:
    def lock(owner: String): Unit = ()
    def get(owner: String): IndexingPreference = state.indexing.getOrElse(owner,IndexingPreference.inherited)
    def setChoice(owner: String,choice: IndexingChoice): IndexingPreference = change(owner,_.copy(choice=choice))
    def setOverride(owner: String,overrideChoice: IndexingChoice): IndexingPreference = change(owner,_.copy(overrideChoice=overrideChoice))
    private def change(owner: String,update: IndexingPreference => IndexingPreference): IndexingPreference =
      val previous = get(owner)
      val requested = update(previous)
      val next = if previous.enabled(policy) == requested.enabled(policy) then requested else requested.copy(epoch=previous.epoch+1)
      state = state.copy(indexing=state.indexing.updated(owner,next))
      next
  /** Sessions and tokens of the imperative core over this snapshot; locks are meaningless here. */
  private final class MemorySessions(directory: () => Vector[AccountUser]) extends AccountSessions:
    def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = ()
    def sessionOwner(secret: String): Option[String] =
      if !SecretCodec.canonical(secret) then None
      else state.rows.find(r => r.credential.browser && SecretCodec.verify(secret,r.credential.digest)).map(_.credential.userId)
    def live(session: AccountCredential): Boolean = MemoryAuthTxn.this.live(directory(),session.userId,session.tokenId,session.digest)
    def establish(user: AccountUser,replaced: Option[String]): AccountSession =
      val session = MemoryAuthTxn.this.establish(user)
      replaced.flatMap(browser(directory(),_)).foreach(prior => state = state.copy(rows=state.rows.filterNot(_.credential == prior)))
      session
    def revokeSessions(userId: String,keep: Option[AccountCredential]): Unit =
      state = state.copy(rows=state.rows.filterNot(r => r.credential.browser && r.credential.userId == userId && !keep.contains(r.credential)))
    def revokeTokens(userId: String): Unit =
      state = state.copy(rows=state.rows.map(r => if r.credential.userId == userId then r.copy(metadata=r.metadata.map(_.copy(revoked=true))) else r))
    def activated(user: AccountUser): Unit = ()
    def updated(user: AccountUser): Unit = ()
