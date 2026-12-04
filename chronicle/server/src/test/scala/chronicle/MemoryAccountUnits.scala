package chronicle

import java.nio.file.Files
import java.time.Clock
import scala.collection.mutable
import ponygirls.auth.{AccountCredential,AccountEffects,AccountFailure,AccountGrant,AccountIssued,AccountLogin,AccountOrigin,AccountReads,AccountSession,AccountSessions,AccountStore,AccountToken,AccountUser,
  DeclaredDirectory,Derived,IdentityHistory,ImperativeAccounts,ImperativePolicy,ImperativeSettings,IndexingPolicy,IndexingPreferences,IndexingService,LifecycleRecord,ManagedToken,MemoryAccountRows,
  Secrets,TotpVault}

/** The account units of the in-memory archive ([[AccountUnits]]), and the accounts' part of its start. It holds the
  * rows of the shared account library in memory (`MemoryAccountRows`: the sessions, the tokens, the fingerprints of
  * the declared directory, the imperative accounts) on the archive's clock, and runs every use of them under the
  * archive's one lock. The projection of the directory, the security epoch and the owners' targets are the archive's
  * ([[MemoryAccountUnits.Archive]]): one state for every port of the archive.
  *
  * How the port's guarantees are kept here. It serialises every unit: one unit at a time, under the archive's lock,
  * whatever the unit takes, as every in-memory store of this repository does. So a unit that takes no mutation mutex
  * waits for a unit that holds one, as it waits for any other unit: the port promises that two units which take one
  * owner's mutex never overlap, and nothing of the progress of a unit that does not take it. Beyond the lock there
  * is nothing to share, to take or to wait for, and no unit is refused for another writer. A unit that may write
  * keeps what the library's rows and the archive held before it and puts both back when its work throws. The
  * library's store of a unit is `MemoryAccountRows.store` under Chronicle's rules, told to advance the security
  * epoch for each session the unit removes, as PostgreSQL's triggers do. A user row that a write changes advances it
  * too; a new row does not.
  *
  * An activation that is refused for an id or a login that a row holds ends its unit, whether or not the work
  * catches the refusal, as the failed statement behind it ends PostgreSQL's transaction: a later use of the unit's
  * view by that work is refused ([[MemoryAccountUnits.ended]]), nothing of the unit is kept, and the unit's call
  * throws: what the work threw, or, when the work caught the refusal and returned, the store's failure
  * ([[MemoryAccountUnits.unkept]]), of the class of PostgreSQL's for a unit that the server has marked failed (the
  * owner's decision Q397).
  *
  * No unit inside a unit, which the port does not offer ([[AccountUnits]], ''No unit inside a unit''). A unit that
  * the work of an open unit begins is refused ([[MemoryAccountUnits.nested]]), whichever the two are: a unit that
  * may write, one that only reads, the accounts' part of a start, the count of the imperative accounts. The archive
  * keeps no state of before the open unit, so it could answer such a unit only from the unfinished unit's rows, and
  * it answers nothing instead; PostgreSQL runs it as a transaction of its own, which reads what ended units wrote.
  * What the library tells of a unit (`installing`, each session's end) runs inside the unit that raised it and
  * begins none. The archive's hooks (`disable`, `enable`, and any other that writes a user's row) are no units:
  * called by the thread of an open unit they act inside it, so a case does not call them from a unit's work.
  *
  * A view of a unit is the unit's ([[AccountUnits]], ''The views of a unit''): once the unit has ended, because its
  * work returned or threw or because an activation of it was refused, every member of the view is refused
  * ([[MemoryAccountUnits.ended]]), and so is the library's store that the view gave while the unit was open, with
  * the sessions that store gave: a store or sessions taken before a refused activation fail after it, as they do on
  * PostgreSQL. The reads of a unit that only reads and the imperative core are the library's own objects and ask
  * nothing: the core reaches the unit through the sessions it is given, which ask.
  *
  * Strict: it answers nothing it does not keep. The owners' indexing preferences are the archive's own
  * (`indexingChoices`, which its claims and reads judge by), not the library's rows: the store of a unit refuses
  * them. The archive keeps no key of a second factor: the diagnostic that counts by one is refused. */
final class MemoryAccountUnits(archive: MemoryAccountUnits.Archive,clock: Clock) extends AccountUnits {
  import MemoryAccountUnits.*
  private val rows=new MemoryAccountRows(clock)
  private def users: mutable.LinkedHashMap[String,User] = archive.users
  /** Whether a unit is open on the archive: begun and not ended. Read and written under the archive's lock. */
  private var open=false
  /** One unit at a time, and none inside another: every kind of unit runs through here (a unit that may write, one
    * that only reads, the accounts' part of a start, the count of the imperative accounts). Under the archive's lock
    * a unit of another thread waits for the open one; the lock is reentrant, so a unit that the open unit's own
    * thread begins would run inside it, and is refused instead ([[MemoryAccountUnits.nested]]). The refusal leaves
    * the open unit open; a unit is no longer open once its work returned or threw. */
  private def alone[A](unit: => A): A = archive.monitor.synchronized {
    if(open) throw new IllegalStateException(nested)
    open=true
    try unit finally open=false
  }
  /** What the library is told in a unit: each session the unit removes advances the security epoch. */
  private def effects(installation: () => Unit): AccountEffects = new AccountEffects {
    def installing(): Unit = installation()
    def sessionEnded(owner: String,sessionId: String): Unit = archive.secured()
  }
  private def changed(id: String,written: User): Unit = { users.get(id).foreach(known => if(known!=written) archive.secured()); users(id)=written }
  private class Reading extends AccountReading {
    /** Whether the unit of this view has ended. Every member of the view asks it first: a view of a unit that has
      * ended is refused ([[MemoryAccountUnits.ended]]). */
    private var over=false
    def end(): Unit = over=true
    protected def live(): Unit = if(over) throw new IllegalStateException(ended)
    def accounts: AccountReads = { live(); rows.reads(ChronicleAccounts.rules) }
    def enabled(user: String): Boolean = { live(); users.get(user).exists(_.enabled) }
    def login(user: String): Option[String] = { live(); users.get(user).filter(_.enabled).map(_.login) }
    def credential(user: String): Option[String] = { live(); users.get(user).filter(_.enabled).map(_.credential) }
  }
  private final class Writing extends Reading with AccountUnit {
    /** Whether an activation of this unit was refused: such a refusal ends the unit, whatever its work then does. */
    var refused=false
    // A serving unit installs nothing: its library's store tells of the sessions it removes alone.
    private val store: AccountStore = new UnitStore(rows.store(identity,ChronicleAccounts.rules,effects(() => ())),() => live())
    override def accounts: AccountStore = { live(); store }
    // One unit at a time: a shared row, a taken row and the mutex have nothing to take.
    def shared(user: String): Boolean = enabled(user)
    def mutex(owner: String): Unit = live()
    def sharedActor(user: String): Boolean = enabled(user)
    def taken(user: String): Option[String] = { live(); users.get(user).map(_.credential) }
    def activated(user: String,login: String,credential: String): Unit = {
      live()
      if(users.contains(user) || users.exists(_._2.login==login)) { refused=true; end(); throw AccountFailure("username-unavailable") }
      users(user)=User(login,true,credential)
      archive.targeted(user)
    }
    def updated(user: String,credential: String,enabled: Boolean): Boolean = { live(); users.get(user).fold(false) { known => changed(user,known.copy(credential=credential,enabled=enabled)); true } }
    def retained(name: String): Boolean = { live(); users.exists((id,row) => ImperativePolicy.fold(id)==name || ImperativePolicy.fold(row.login)==name) }
  }
  def write[A](work: AccountUnit => A): A = alone {
    val before=archive.kept()
    val unit=new Writing
    // Work that returns after an activation of it was refused: its answer is nobody's, the unit's call raises the
    // store's failure, and nothing of the unit is kept.
    try rows.unit { val answer=work(unit); if(unit.refused) throw StorageFailure(StorageFailureClass.Fault,None,new IllegalStateException(unkept)) else answer } catch {
      case failure: Throwable => before(); throw failure
    } finally unit.end()
  }
  def read[A](work: AccountReading => A): A = alone { val view=new Reading; try work(view) finally view.end() }

  /** The accounts' part of a start's first phase, inside the phase and under the archive's lock: `phase` as one
    * unit, with the library's rows as it found them when it throws. The archive puts back what is its own. A start
    * that the work of an open unit begins is refused here, before its phase changed anything. */
  def phase[A](work: => A): A = alone(rows.unit(work))
  /** A start's installation of the declared users and of the configured tokens, the library's, as
    * PostgresLifecycle makes it: the switch of the imperative accounts and the tokens are read here, before a user
    * is written; the installation refuses what it refuses with the start's one text; in its `installing` the
    * projection is written (every user disabled, then each declared user written, then, while the imperative
    * accounts are on, each active one enabled again with its own credential); each session it removes advances the
    * security epoch. A login that a user no longer declared holds is the store's own refusal, as the table's unique
    * login is PostgreSQL's. */
  def install(declared: List[DeclaredUser],accountsEnabled: => Boolean,tokens: => List[ConfiguredToken]): Unit =
    try {
      val directory=DeclaredUsers.directoryOf(declared)
      val on=accountsEnabled
      val managed=tokens.map(token => ManagedToken(token.id.toString,token.owner,token.hash,token.name,ChronicleAccounts.stored(token.scopes,token.operateJobs))).toVector
      rows.store(identity,ChronicleAccounts.rules,effects(() => project(declared,directory,on))).install(on,directory,directory.users,Some(managed))
    } catch { case failure: AccountFailure => throw DomainError(failure.code,PostgresLifecycle.installationRefused) }
  private def project(declared: List[DeclaredUser],directory: DeclaredDirectory,accountsEnabled: Boolean): Unit = {
    users.keys.toList.foreach(id => if(users(id).enabled) changed(id,users(id).copy(enabled=false)))
    declared.foreach { user =>
      // A login is unique among the users (`ch_users.login`): the store refuses a second one.
      if(users.exists((id,known) => id!=user.id && known.login==user.login)) throw StorageFailure(StorageFailureClass.Fault,None,new IllegalStateException("the in-memory archive holds each login once"))
      changed(user.id,User(user.login,user.enabled,user.credential))
    }
    // Master switch off: the projections stay disabled by the first step (suspended; rows, tokens and data kept).
    if(accountsEnabled) {
      val active=rows.reads(ChronicleAccounts.rules).directory(Some(switchedOn),directory).filter(_.origin==AccountOrigin.Imperative)
      Check(active.forall(user => users.contains(user.id)),"internal","active imperative account without a user row")
      // Update only: a projection is created by the activating unit, never here.
      active.foreach(user => changed(user.id,users(user.id).copy(enabled=true,credential=user.passwordHash.getOrElse(throw AccountFailure("unavailable")))))
    }
  }
  /** The first diagnostic: the library's count, a unit that only reads. */
  def activeImperative(): Int = alone(rows.reads(ChronicleAccounts.rules).activeImperativeUsers())
}
object MemoryAccountUnits {
  /** The store's failure of a unit whose work returned after an activation of it was refused: what the unit's call
    * raises, a [[StorageFailure]] of the class [[StorageFailureClass.Fault]] with this text. */
  val unkept = "the in-memory archive's account unit was ended by a refused activation: nothing of it is kept"
  /** The refusal of a use of a unit's view once the unit has ended. */
  val ended = "the in-memory archive's account unit has ended: a view of it is usable until its unit ends"
  /** The refusal of a unit that the work of an open unit begins. */
  val nested = "the in-memory archive runs one account unit at a time: a unit inside a unit"
  /** A row of the projection (`ch_users`): what the last start declared, what earlier starts left, disabled, and the
    * imperative accounts that have been active. */
  final case class User(login: String,enabled: Boolean,credential: String)
  /** What the account units take of the archive they are of: its lock and its state. Every member but `monitor` is
    * called under the lock. */
  trait Archive {
    def monitor: AnyRef
    def users: mutable.LinkedHashMap[String,User]
    /** A change of the security epoch's list took effect. */
    def secured(): Unit
    /** The owner has a target: the catalog's preferred profile when it had none. */
    def targeted(owner: String): Unit
    /** What a unit may change of the archive's own state, kept: the answer puts it back. */
    def kept(): () => Unit
  }
  /** Settings for a read of the merged directory by a start, which is given the switch and no settings: the directory
    * asks of them only that they are there (the library reads it by the switch alone inside an installation only).
    * The vault's key is this process's own, sealed nothing and is kept nowhere. */
  private lazy val switchedOn: ImperativeSettings = {
    val key=Files.createTempFile("chronicle-memory-accounts-",".key")
    try {
      Files.setPosixFilePermissions(key,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
      Files.writeString(key,Secrets.generate())
      ImperativeSettings(AccountsConfig.service,false,false,false,1,ImperativePolicy.MinimumEnrollmentTtl,"Chronicle",Set.empty,TotpVault.load(key,AccountsConfig.service))
    } finally Files.delete(key)
  }
  /** The library's store of an in-memory unit: every call asks first whether the unit has ended (`asked`: a store
    * that the unit gave its work is the unit's, and is refused with the unit's view once the unit has ended), and then
    * passes on to the store over the rows, but for the owners' indexing preferences, which this archive keeps itself
    * and not in the library's rows. The sessions it gives ask the same. The imperative core it gives is the library's
    * own object and asks nothing itself: it reaches the unit through the sessions it is given. */
  private final class UnitStore(store: AccountStore,asked: () => Unit) extends AccountStore {
    def directory(settings: Option[ImperativeSettings],declared: DeclaredDirectory): Vector[AccountUser] = { asked(); store.directory(settings,declared) }
    def activeImperativeUsers(): Int = { asked(); store.activeImperativeUsers() }
    def browser(users: Vector[AccountUser],secret: String): Option[AccountCredential] = { asked(); store.browser(users,secret) }
    def bearer(users: Vector[AccountUser],secret: String): Option[AccountCredential] = { asked(); store.bearer(users,secret) }
    def tokens(owner: String): Vector[AccountToken] = { asked(); store.tokens(owner) }
    def administrator(settings: Option[ImperativeSettings],declared: DeclaredDirectory,userId: String): Boolean = { asked(); store.administrator(settings,declared,userId) }
    override def live(users: Vector[AccountUser],credential: AccountCredential): Boolean = { asked(); store.live(users,credential) }
    override def grant(users: Vector[AccountUser],secret: String): Option[AccountGrant] = { asked(); store.grant(users,secret) }
    override def grant(users: Vector[AccountUser],bearer: AccountCredential): Option[AccountGrant] = { asked(); store.grant(users,bearer) }
    override def live(users: Vector[AccountUser],owner: String,id: String,digest: String): Boolean = { asked(); store.live(users,owner,id,digest) }
    override def reconciled(users: Vector[AccountUser]): Boolean = { asked(); store.reconciled(users) }
    def installDeclared(declared: DeclaredDirectory,users: Vector[AccountUser]): Unit = { asked(); store.installDeclared(declared,users) }
    def loginReplacing(users: Vector[AccountUser],login: String,password: String,derived: Derived,previous: Option[String]): AccountLogin = { asked(); store.loginReplacing(users,login,password,derived,previous) }
    def logout(users: Vector[AccountUser],secret: String): Unit = { asked(); store.logout(users,secret) }
    def issue(users: Vector[AccountUser],session: AccountCredential,name: String): AccountIssued = { asked(); store.issue(users,session,name) }
    override def issue(users: Vector[AccountUser],session: AccountCredential,name: String,scopes: Vector[String]): AccountIssued = { asked(); store.issue(users,session,name,scopes) }
    def revoke(users: Vector[AccountUser],session: AccountCredential,id: String): Unit = { asked(); store.revoke(users,session,id) }
    def imperative(settings: Option[ImperativeSettings],declared: DeclaredDirectory,directory: () => Vector[AccountUser],derived: Derived,clock: Clock,record: LifecycleRecord): ImperativeAccounts =
      { asked(); store.imperative(settings,declared,directory,derived,clock,record) }
    def indexing(service: IndexingService,policy: IndexingPolicy): IndexingPreferences =
      throw new UnsupportedOperationException("the in-memory archive keeps the owners' indexing choices itself, not in the account library's rows: the indexing preferences of a unit are not kept here")
    override def install(imperativeAccountsOn: Boolean,declared: DeclaredDirectory,users: Vector[AccountUser],managed: Option[Vector[ManagedToken]]): Unit = { asked(); store.install(imperativeAccountsOn,declared,users,managed) }
    override def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = { asked(); store.lockOwners(declarative,imperative) }
    override def pin(users: Vector[AccountUser],credential: AccountCredential): Boolean = { asked(); store.pin(users,credential) }
    override def endSession(users: Vector[AccountUser],session: AccountCredential): Unit = { asked(); store.endSession(users,session) }
    override def sessions(directory: () => Vector[AccountUser]): AccountSessions & IdentityHistory = { asked(); new UnitSessions(store.sessions(directory),asked) }
    override def imperativeOver(settings: Option[ImperativeSettings],declared: DeclaredDirectory,sessions: AccountSessions,history: IdentityHistory,derived: Derived,clock: Clock): ImperativeAccounts =
      { asked(); store.imperativeOver(settings,declared,sessions,history,derived,clock) }
    override def reconcile(users: Vector[AccountUser]): Unit = { asked(); store.reconcile(users) }
    override def sessions(directory: () => Vector[AccountUser],ownerKey: String => String): AccountSessions & IdentityHistory = { asked(); new UnitSessions(store.sessions(directory,ownerKey),asked) }
    override def installDeclared(declared: DeclaredDirectory)(users: => Vector[AccountUser]): Unit = { asked(); store.installDeclared(declared)(users) }
  }
  /** The library's sessions of an in-memory unit, as the unit's store gives them: every call asks first whether the
    * unit has ended. */
  private final class UnitSessions(sessions: AccountSessions & IdentityHistory,asked: () => Unit) extends AccountSessions with IdentityHistory {
    def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = { asked(); sessions.lockOwners(declarative,imperative) }
    def sessionOwner(secret: String): Option[String] = { asked(); sessions.sessionOwner(secret) }
    def live(session: AccountCredential): Boolean = { asked(); sessions.live(session) }
    def establish(user: AccountUser,replaced: Option[String]): AccountSession = { asked(); sessions.establish(user,replaced) }
    def revokeSessions(userId: String,keep: Option[AccountCredential]): Unit = { asked(); sessions.revokeSessions(userId,keep) }
    def revokeTokens(userId: String): Unit = { asked(); sessions.revokeTokens(userId) }
    def activated(user: AccountUser): Unit = { asked(); sessions.activated(user) }
    def updated(user: AccountUser): Unit = { asked(); sessions.updated(user) }
    def retained(username: String): Boolean = { asked(); sessions.retained(username) }
  }
}
