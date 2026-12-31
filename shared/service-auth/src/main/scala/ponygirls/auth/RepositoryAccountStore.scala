package ponygirls.auth

import java.time.{Clock, Duration}

/** [[AccountReads]] of one unit of work for a store that keeps the module's rows behind [[AccountRepository]] and
  * [[ImperativeUserRepository]] and has no statements of its own for the account logic: the module's logic (`Accounts`,
  * the imperative core) over those rows, with owner keys equal to user ids. `clock` stamps what `Accounts` creates.
  * The in-memory storage is it over its rows, and the ClickHouse storage (`ponygirls.auth.clickhouse`, module
  * `shared/service-auth-clickhouse`) over the rows of an engine unit; the PostgreSQL side says the same over a
  * connection (`SharedAccountStorage`, `AccountSql`, `ImperativeAccountSql`, `SharedAccountSessions`). `rules` are the service's choices about its tokens
  * ([[AccountRules]]); `effects` what the service changes with the account rows in the unit ([[AccountEffects]]), of
  * which a unit that only reads tells none. */
private[auth] class RepositoryAccountReads(rows: AccountRepository, imperativeUsers: ImperativeUserRepository, clock: Clock, rules: AccountRules, effects: AccountEffects)
  extends AccountReads {
  def this(rows: AccountRepository, imperativeUsers: ImperativeUserRepository, clock: Clock, rules: AccountRules) = this(rows, imperativeUsers, clock, rules, AccountEffects.none)
  protected val accounts = new Accounts(rows, clock, rules, effects)
  /** The imperative core for a read of the directory or of an administrator flag, which use none of its ports. */
  private def reading(settings: Option[ImperativeSettings], declared: DeclaredDirectory): ImperativeAccounts =
    new ImperativeAccounts(imperativeUsers, settings, declared, RepositoryAccountReads.Unused, RepositoryAccountReads.Unused,
      Derived.none, clock)
  def directory(settings: Option[ImperativeSettings], declared: DeclaredDirectory): Vector[AccountUser] = reading(settings, declared).directory
  def activeImperativeUsers(): Int = imperativeUsers.users.count(_.status == AccountStatus.Active)
  def browser(users: Vector[AccountUser], secret: String): Option[AccountCredential] = accounts.browser(users, secret)
  def bearer(users: Vector[AccountUser], secret: String): Option[AccountCredential] = accounts.bearer(users, secret)
  def tokens(owner: String): Vector[AccountToken] = accounts.tokens(owner)
  def administrator(settings: Option[ImperativeSettings], declared: DeclaredDirectory, userId: String): Boolean =
    reading(settings, declared).administrator(userId)
  override def live(users: Vector[AccountUser], credential: AccountCredential): Boolean = accounts.live(users, credential)
  override def grant(users: Vector[AccountUser], secret: String): Option[AccountGrant] = accounts.grant(users, secret)
  override def grant(users: Vector[AccountUser], bearer: AccountCredential): Option[AccountGrant] = accounts.grant(users, bearer)
  override def live(users: Vector[AccountUser], owner: String, id: String, digest: String): Boolean = accounts.live(users, owner, id, digest)
  override def reconciled(users: Vector[AccountUser]): Boolean = accounts.reconciled(users)
}
private[auth] object RepositoryAccountReads {
  /** The ports a read of the directory or of an administrator flag never uses. */
  private object Unused extends AccountSessions with IdentityHistory {
    private def unused: Nothing = throw new IllegalStateException("a directory read used an imperative-account port")
    def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = unused
    def sessionOwner(secret: String): Option[String] = unused
    def live(session: AccountCredential): Boolean = unused
    def establish(user: AccountUser, replaced: Option[String]): AccountSession = unused
    def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = unused
    def revokeTokens(userId: String): Unit = unused
    def activated(user: AccountUser): Unit = unused
    def updated(user: AccountUser): Unit = unused
    def retained(username: String): Boolean = unused
  }
}

/** [[AccountStore]] of one unit of work over the same rows (see [[RepositoryAccountReads]]). `preferences` gives the
  * indexing preferences of a service in the unit; `history` adds the service's own retained identities to the
  * fingerprint rows, as `SharedAccountStorage`'s does. Every method runs in the caller's unit of work: what the rows
  * keep of it when the unit ends, and what excludes it from other units, is the rows' own to state. */
private[auth] final class RepositoryAccountStore(rows: AccountRepository, imperativeUsers: ImperativeUserRepository,
    preferences: (IndexingService, IndexingPolicy) => IndexingPreferences, clock: Clock, history: IdentityHistory => IdentityHistory, rules: AccountRules,
    effects: AccountEffects)
  extends RepositoryAccountReads(rows, imperativeUsers, clock, rules, effects) with AccountStore {

  /** The library's own sessions over the rows: what `SharedAccountSessions` is over the shared tables,
    * `AccountSessions` and the library's part of `IdentityHistory`. `ownerKey` maps a user id of the service to the
    * owner its rows are kept under, as `SharedAccountSessions`' does: the identity unless the service states one. It
    * is the object a service passes calls on to (`sessions`), and under `RecordingSessions` the sessions of the
    * storage's own core. */
  private final class Sessions(directory: () => Vector[AccountUser], ownerKey: String => String) extends AccountSessions with IdentityHistory {
    private def keyed(users: Vector[AccountUser]): Vector[AccountUser] = users.map(user => user.copy(id = ownerKey(user.id)))
    private def keyed(credential: AccountCredential): AccountCredential = credential.copy(userId = ownerKey(credential.userId))
    def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = accounts.lockOwners(declarative.map(ownerKey), imperative.map(ownerKey))
    /** Resolved through the directory: the owner of a session outside it cannot be validated by `establish` either. */
    def sessionOwner(secret: String): Option[String] =
      Some(secret).filter(Secrets.canonical).flatMap(value => rows.session(Secrets.digest(value))).map(_.owner)
        .flatMap(owner => directory().find(user => ownerKey(user.id) == owner).map(_.id))
    def live(session: AccountCredential): Boolean = accounts.live(keyed(directory()), ownerKey(session.userId), session.tokenId, session.digest)
    def establish(user: AccountUser, replaced: Option[String]): AccountSession = establishing(user, replaced, None).session
    override def establishEnding(user: AccountUser, replaced: Option[String], lifetime: Duration): AccountSession = establishing(user, replaced, Some(lifetime)).session
    /** `establish` with the session it replaced; with a `lifetime`, `establishEnding`. */
    def establishing(user: AccountUser, replaced: Option[String], lifetime: Option[Duration]): AccountLogin = {
      val login = accounts.establish(keyed(directory().filterNot(_.id == user.id) :+ user), ownerKey(user.id), replaced, lifetime)
      AccountLogin(login.session.copy(credential = login.session.credential.copy(userId = user.id)), login.replaced)
    }
    def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = accounts.revokeSessions(ownerKey(userId), keep.map(keyed))
    def revokeTokens(userId: String): Unit = accounts.revokeTokens(ownerKey(userId))
    def activated(user: AccountUser): Unit = ()
    def updated(user: AccountUser): Unit = ()
    /** The sessions and the tokens under the owner's key; the indexing preference under the id itself, of every
      * service, as the preferences keep it. */
    override def holds(userId: String): Boolean = {
      val key = ownerKey(userId)
      rows.ownerSessions(key).nonEmpty || rows.tokens(key).nonEmpty ||
        IndexingService.values.exists(service => preferences(service, IndexingPolicy.defaults).get(userId) != IndexingPreference.inherited)
    }
    /** A fingerprint row, live or tombstoned, under the name's owner key or whose id, lower-cased in ASCII only,
      * equals the name: the comparison `SharedAccountSessions.retained` makes in SQL. */
    def retained(username: String): Boolean = {
      val key = ownerKey(username)
      rows.allUsers.exists(row => row.id == key || ImperativePolicy.fold(row.id) == username)
    }
  }

  def installDeclared(declared: DeclaredDirectory, users: Vector[AccountUser]): Unit = installDeclared(declared)(users)
  /** The users are asked for after the directory's exclusion and the shared check, where the reconciliation judges
    * them: as `ImperativeAccountSql.installDeclared` evaluates its reconciliation on a connection. */
  override def installDeclared(declared: DeclaredDirectory)(users: => Vector[AccountUser]): Unit = {
    rows.lockDirectory()
    directory(None, declared)
    accounts.reconcile(users)
  }
  override def install(imperativeAccountsOn: Boolean, declared: DeclaredDirectory, users: Vector[AccountUser], managed: Option[Vector[ManagedToken]]): Unit =
    installChecked(imperativeAccountsOn, declared, users, managed)(())
  /** `install` with a rule of the service on what is being installed, run in the same unit of work after the
    * shared check against imperative accounts and before the reconciliation, as `SharedAccountStorage.checked` runs
    * one: an error `check` raises refuses the installation. */
  def installChecked(imperativeAccountsOn: Boolean, declared: DeclaredDirectory, users: Vector[AccountUser], managed: Option[Vector[ManagedToken]])(check: => Unit): Unit = {
    rows.lockDirectory()
    val sweeping = rules.installation == AccountInstallation.Sweeping
    // One read of the imperative accounts: the shared check and, for a sweep, the merged directory.
    val merged = ImperativeAccounts.directory(imperativeUsers, sweeping && imperativeAccountsOn, declared)
    check
    accounts.install(users, Option.when(sweeping)(users ++ merged.filter(_.origin == AccountOrigin.Imperative)), managed, true)
  }
  override def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = accounts.lockOwners(declarative, imperative)
  override def pin(users: Vector[AccountUser], credential: AccountCredential): Boolean = accounts.pin(users, credential)
  override def endSession(users: Vector[AccountUser], session: AccountCredential): Unit = accounts.endSession(users, session)
  override def sessions(directory: () => Vector[AccountUser]): AccountSessions & IdentityHistory = new Sessions(directory, identity)
  override def sessions(directory: () => Vector[AccountUser], ownerKey: String => String): AccountSessions & IdentityHistory = new Sessions(directory, ownerKey)
  override def reconcile(users: Vector[AccountUser]): Unit = accounts.reconcile(users)
  override def imperativeOver(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory,
      derived: Derived, clock: Clock): ImperativeAccounts = new ImperativeAccounts(imperativeUsers, settings, declared, sessions, history, derived, clock)
  def loginReplacing(users: Vector[AccountUser], login: String, password: String, derived: Derived, previous: Option[String]): AccountLogin =
    accounts.loginReplacing(users, login, password, derived, previous)
  def logout(users: Vector[AccountUser], secret: String): Unit = accounts.logout(users, secret)
  def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = accounts.issue(users, session, name)
  override def issue(users: Vector[AccountUser], session: AccountCredential, name: String, scopes: Vector[String]): AccountIssued = accounts.issue(users, session, name, scopes)
  def revoke(users: Vector[AccountUser], session: AccountCredential, id: String): Unit = accounts.revoke(users, session, id)
  def imperative(settings: Option[ImperativeSettings], declared: DeclaredDirectory, directory: () => Vector[AccountUser],
      derived: Derived, clock: Clock, record: LifecycleRecord): ImperativeAccounts = {
    val sessions = new Sessions(directory, identity)
    new ImperativeAccounts(imperativeUsers, settings, declared, new RecordingSessions(sessions, sessions.establishing, record), history(sessions), derived, clock)
  }
  def indexing(service: IndexingService, policy: IndexingPolicy): IndexingPreferences = preferences(service, policy)
}
