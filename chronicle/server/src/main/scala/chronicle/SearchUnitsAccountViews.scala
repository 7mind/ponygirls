package chronicle

import java.time.Clock
import ponygirls.auth.*

/** Account views borrowed through the same callback guard as the retrieval views. */
private[chronicle] final class SearchUnitsAccountViews(check: () => Unit) {
  private def checked[A](view: A): A = { check(); view }

  def read(view: AccountReading): AccountReading = new Reading(checked(view))
  def write(view: AccountUnit): AccountUnit = new Writing(checked(view))

  private class Reading(view: => AccountReading) extends AccountReading {
    def accounts: AccountReads = {
      val store=view.accounts
      new Reads(checked(store))
    }
    def enabled(user: String): Boolean = view.enabled(user)
    def login(user: String): Option[String] = view.login(user)
    def credential(user: String): Option[String] = view.credential(user)
  }
  private final class Writing(view: => AccountUnit) extends Reading(view) with AccountUnit {
    override def accounts: AccountStore = {
      val store=view.accounts
      new Store(checked(store))
    }
    def shared(user: String): Boolean = view.shared(user)
    def mutex(owner: String): Unit = view.mutex(owner)
    def sharedActor(user: String): Boolean = view.sharedActor(user)
    def taken(user: String): Option[String] = view.taken(user)
    def activated(user: String,login: String,credential: String): Unit = view.activated(user,login,credential)
    def updated(user: String,credential: String,enabled: Boolean): Boolean = view.updated(user,credential,enabled)
    def retained(name: String): Boolean = view.retained(name)
  }
  private class Reads(view: => AccountReads) extends AccountReads {
    def directory(settings: Option[ImperativeSettings],declared: DeclaredDirectory): Vector[AccountUser] = view.directory(settings,declared)
    def activeImperativeUsers(): Int = view.activeImperativeUsers()
    def browser(users: Vector[AccountUser],secret: String): Option[AccountCredential] = view.browser(users,secret)
    def bearer(users: Vector[AccountUser],secret: String): Option[AccountCredential] = view.bearer(users,secret)
    def tokens(owner: String): Vector[AccountToken] = view.tokens(owner)
    def administrator(settings: Option[ImperativeSettings],declared: DeclaredDirectory,userId: String): Boolean = view.administrator(settings,declared,userId)
    override def live(users: Vector[AccountUser],credential: AccountCredential): Boolean = view.live(users,credential)
    override def grant(users: Vector[AccountUser],secret: String): Option[AccountGrant] = view.grant(users,secret)
    override def grant(users: Vector[AccountUser],bearer: AccountCredential): Option[AccountGrant] = view.grant(users,bearer)
    override def live(users: Vector[AccountUser],owner: String,id: String,digest: String): Boolean = view.live(users,owner,id,digest)
    override def reconciled(users: Vector[AccountUser]): Boolean = view.reconciled(users)
  }
  private final class Store(view: => AccountStore) extends Reads(view) with AccountStore {
    def installDeclared(declared: DeclaredDirectory,users: Vector[AccountUser]): Unit = view.installDeclared(declared,users)
    def loginReplacing(users: Vector[AccountUser],login: String,password: String,derived: Derived,previous: Option[String]): AccountLogin =
      view.loginReplacing(users,login,password,derived,previous)
    def logout(users: Vector[AccountUser],secret: String): Unit = view.logout(users,secret)
    def issue(users: Vector[AccountUser],session: AccountCredential,name: String): AccountIssued = view.issue(users,session,name)
    override def issue(users: Vector[AccountUser],session: AccountCredential,name: String,scopes: Vector[String]): AccountIssued =
      view.issue(users,session,name,scopes)
    def revoke(users: Vector[AccountUser],session: AccountCredential,id: String): Unit = view.revoke(users,session,id)
    def imperative(settings: Option[ImperativeSettings],declared: DeclaredDirectory,directory: () => Vector[AccountUser],
        derived: Derived,clock: Clock,record: LifecycleRecord): ImperativeAccounts = view.imperative(settings,declared,directory,derived,clock,record)
    def indexing(service: IndexingService,policy: IndexingPolicy): IndexingPreferences = {
      val preferences=view.indexing(service,policy)
      new Preferences(checked(preferences))
    }
    override def install(imperativeAccountsOn: Boolean,declared: DeclaredDirectory,users: Vector[AccountUser],managed: Option[Vector[ManagedToken]]): Unit =
      view.install(imperativeAccountsOn,declared,users,managed)
    override def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = view.lockOwners(declarative,imperative)
    override def pin(users: Vector[AccountUser],credential: AccountCredential): Boolean = view.pin(users,credential)
    override def endSession(users: Vector[AccountUser],session: AccountCredential): Unit = view.endSession(users,session)
    override def sessions(directory: () => Vector[AccountUser]): AccountSessions & IdentityHistory = {
      val sessions=view.sessions(directory)
      new Sessions(checked(sessions))
    }
    override def imperativeOver(settings: Option[ImperativeSettings],declared: DeclaredDirectory,sessions: AccountSessions,history: IdentityHistory,
        derived: Derived,clock: Clock): ImperativeAccounts = view.imperativeOver(settings,declared,sessions,history,derived,clock)
    override def reconcile(users: Vector[AccountUser]): Unit = view.reconcile(users)
    override def sessions(directory: () => Vector[AccountUser],ownerKey: String => String): AccountSessions & IdentityHistory = {
      val sessions=view.sessions(directory,ownerKey)
      new Sessions(checked(sessions))
    }
    override def installDeclared(declared: DeclaredDirectory)(users: => Vector[AccountUser]): Unit = view.installDeclared(declared)(users)
  }
  private final class Preferences(view: => IndexingPreferences) extends IndexingPreferences {
    def lock(owner: String): Unit = view.lock(owner)
    def get(owner: String): IndexingPreference = view.get(owner)
    def setChoice(owner: String,choice: IndexingChoice): IndexingPreference = view.setChoice(owner,choice)
    def setOverride(owner: String,choice: IndexingChoice): IndexingPreference = view.setOverride(owner,choice)
  }
  private final class Sessions(view: => AccountSessions & IdentityHistory) extends AccountSessions with IdentityHistory {
    def lockOwners(declarative: Vector[String],imperative: Vector[String]): Unit = view.lockOwners(declarative,imperative)
    def sessionOwner(secret: String): Option[String] = view.sessionOwner(secret)
    def live(session: AccountCredential): Boolean = view.live(session)
    def establish(user: AccountUser,replaced: Option[String]): AccountSession = view.establish(user,replaced)
    override def establishEnding(user: AccountUser,replaced: Option[String],lifetime: java.time.Duration): AccountSession = view.establishEnding(user,replaced,lifetime)
    def revokeSessions(userId: String,keep: Option[AccountCredential]): Unit = view.revokeSessions(userId,keep)
    def revokeTokens(userId: String): Unit = view.revokeTokens(userId)
    def activated(user: AccountUser): Unit = view.activated(user)
    def updated(user: AccountUser): Unit = view.updated(user)
    override def adminChanged(userId: String): Unit = view.adminChanged(userId)
    override def holds(userId: String): Boolean = view.holds(userId)
    def retained(username: String): Boolean = view.retained(username)
  }
}
