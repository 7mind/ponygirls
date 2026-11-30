package ponygirls.auth

import cats.effect.IO
import java.time.Clock

/** The hand-written in-memory [[AccountStorage]]: what [[SharedAccountStorage]] is over the shared tables, with owner
  * keys equal to user ids. The account logic is the module's own (`Accounts`, the imperative core), over in-memory
  * rows ([[MemoryAccounts]], [[MemoryImperativeUsers]]) and [[MemoryIndexingPreferences]], on the given clock; the
  * rows refuse what the tables refuse. One transaction at a time; a transaction that throws leaves every row as it
  * was. Tests and local experiments only: nothing survives the process, and production wiring never names it.
  *
  * `history` adds the service's own retained identities to the fingerprint rows, as `SharedAccountStorage`'s does; what
  * it reads must not wait for a transaction of this storage.
  *
  * Where it cannot equal PostgreSQL:
  *  - Concurrency. Transactions run one at a time, so none waits for a lock that another holds: what PostgreSQL
  *    decides after such a wait (a sign-in behind a removal, a reconciliation behind another one), its order of lock
  *    acquisition and the absence of deadlocks are stated on PostgreSQL only (`AccountRaceSuite`). A transaction
  *    started inside another one of this storage is refused, where a service's database would give it a second
  *    connection.
  *  - Commit. Nothing follows the commit of a transaction, so `afterCommit` is never true: the failure "committed, but
  *    the connection was not released" cannot occur. There is no schema to initialize and no schema version.
  *  - Password-hash cost is the same, not lower: a declared sign-in is verified by the account logic with PBKDF2 at its
  *    full cost, whatever the store, and imperative accounts use the hasher their caller passes.
  *  - Installation. `SharedAccountStorage.checked` has no counterpart: a service's own rule on its declared ids runs in
  *    one transaction of this storage with `AccountStore.installDeclared` (`DeclaredInstallation.Own`).
  *  - Order, text and time, as the rows' own Scaladoc lists them: ids compared by code unit, strings and instants kept
  *    as given. */
final class MemoryAccountStorage(clock: Clock, history: IdentityHistory => IdentityHistory) extends AccountStorage {
  def this(clock: Clock) = this(clock, fingerprints => fingerprints)
  private val rows = new MemoryAccounts
  private val imperativeUsers = new MemoryImperativeUsers
  private val preferences = new MemoryIndexingPreferences
  private var open = false
  private val accounts = new Accounts(rows, clock)

  /** Nothing follows the commit of an in-memory transaction. */
  def afterCommit(failure: Throwable): Boolean = false
  /** The account's indexing preference as the last transaction that ended left it, for an in-memory index of the
    * service: it waits for a transaction that is running and is not called inside one. */
  def preference(service: IndexingService, owner: String): IndexingPreference = synchronized(preferences.preference(service, owner))
  def transaction[A](work: AccountStore => A): IO[A] = IO.blocking(synchronized {
    if (open) throw new IllegalStateException("nested transaction")
    open = true
    try rows.transaction(imperativeUsers.transaction(preferences.transaction(work(store))))
    finally open = false
  })

  /** `AccountSessions` and `IdentityHistory` over the in-memory rows, with owner keys equal to user ids, recording what
    * they end and change as `RecordingSessions` does over the shared tables. */
  private final class Sessions(directory: () => Vector[AccountUser], record: LifecycleRecord) extends AccountSessions with IdentityHistory {
    def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = accounts.lockOwners(declarative, imperative)
    def sessionOwner(secret: String): Option[String] =
      Some(secret).filter(Secrets.canonical).flatMap(value => rows.session(Secrets.digest(value))).map(_.owner).filter(owner => directory().exists(_.id == owner))
    def live(session: AccountCredential): Boolean = accounts.live(directory(), session.userId, session.tokenId, session.digest)
    def establish(user: AccountUser, replaced: Option[String]): AccountSession = {
      val login = accounts.establish(directory().filterNot(_.id == user.id) :+ user, user.id, replaced)
      login.replaced.foreach(previous => record.ended(previous.tokenId))
      login.session
    }
    def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = { accounts.revokeSessions(userId, keep); record.changed(userId) }
    def revokeTokens(userId: String): Unit = { accounts.revokeTokens(userId); record.changed(userId) }
    def activated(user: AccountUser): Unit = record.changed(user.id)
    def updated(user: AccountUser): Unit = record.changed(user.id)
    override def adminChanged(userId: String): Unit = record.changed(userId)
    /** A fingerprint row, live or tombstoned, whose id is the name or, lower-cased in ASCII only, equals it: the
      * comparison `SharedAccountSessions.retained` makes in SQL. */
    def retained(username: String): Boolean = rows.allUsers.exists(row => row.id == username || ImperativePolicy.fold(row.id) == username)
  }
  private def core(settings: Option[ImperativeSettings], declared: DeclaredDirectory, directory: () => Vector[AccountUser],
      hasher: PasswordHasher, clock: Clock, record: LifecycleRecord): ImperativeAccounts = {
    val sessions = new Sessions(directory, record)
    imperativeUsers.accounts(settings, declared, sessions, history(sessions), hasher, clock)
  }
  private object store extends AccountStore {
    def directory(settings: Option[ImperativeSettings], declared: DeclaredDirectory): Vector[AccountUser] =
      core(settings, declared, () => Vector.empty, PasswordHasher.Pbkdf2, clock, new LifecycleRecord).directory
    def installDeclared(declared: DeclaredDirectory, users: Vector[AccountUser]): Unit = {
      rows.lockDirectory()
      directory(None, declared)
      accounts.reconcile(users)
    }
    def activeImperativeUsers(): Int = imperativeUsers.users.count(_.status == AccountStatus.Active)
    def browser(users: Vector[AccountUser], secret: String): Option[AccountCredential] = accounts.browser(users, secret)
    def bearer(users: Vector[AccountUser], secret: String): Option[AccountCredential] = accounts.bearer(users, secret)
    def loginReplacing(users: Vector[AccountUser], login: String, password: String, previous: Option[String]): AccountLogin =
      accounts.loginReplacing(users, login, password, previous)
    def logout(users: Vector[AccountUser], secret: String): Unit = accounts.logout(users, secret)
    def tokens(owner: String): Vector[AccountToken] = accounts.tokens(owner)
    def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = accounts.issue(users, session, name)
    def revoke(users: Vector[AccountUser], session: AccountCredential, id: String): Unit = accounts.revoke(users, session, id)
    def imperative(settings: Option[ImperativeSettings], declared: DeclaredDirectory, directory: () => Vector[AccountUser],
        hasher: PasswordHasher, clock: Clock, record: LifecycleRecord): ImperativeAccounts = core(settings, declared, directory, hasher, clock, record)
    def indexing(service: IndexingService, policy: IndexingPolicy): IndexingPreferences = preferences.store(service, policy)
  }
}
