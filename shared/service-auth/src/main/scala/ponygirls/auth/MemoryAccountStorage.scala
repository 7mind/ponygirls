package ponygirls.auth

import cats.effect.IO
import java.time.Clock

/** The lock of an in-memory composition of stores, as the composition gives it to each of them: every unit of work of
  * every store of the composition runs inside [[unit]], one at a time. So a unit of one store reads the rows of another
  * as the units that ended left them, and none waits for a unit of another store while it holds what that one needs. A
  * composition that keeps rows of its own in a unit of one of its stores keeps them here, with the unit, or not at
  * all. */
trait MemoryMonitor {
  /** Runs `work` as one unit of work of the composition and answers what it answers: no other unit of the composition
    * runs meanwhile. What `work` throws is thrown, and then the composition keeps nothing of the unit. A call inside a
    * call, on the same thread, is a part of the unit that is running. */
  def unit[A](work: => A): A
  /** Whether the calling thread is inside [[unit]]. */
  def held: Boolean
}
object MemoryMonitor {
  /** A lock and nothing else: for a store that is composed with no other. */
  def alone(): MemoryMonitor = new MemoryMonitor {
    def unit[A](work: => A): A = synchronized(work)
    def held: Boolean = Thread.holdsLock(this)
  }
}

/** The hand-written in-memory [[AccountStorage]]: what [[SharedAccountStorage]] is over the shared tables, with owner
  * keys equal to user ids. The account logic is the module's own (`Accounts`, the imperative core), over in-memory
  * rows ([[MemoryAccounts]], [[MemoryImperativeUsers]]) and [[MemoryIndexingPreferences]], on the given clock; the
  * rows refuse what the tables refuse. One unit of work at a time, those that only read among them; a transaction that
  * throws leaves every row as it was. Tests and local experiments only: nothing survives the process, and production
  * wiring never names it.
  *
  * `history` adds the service's own retained identities to the fingerprint rows, as `SharedAccountStorage`'s does; what
  * it reads must not wait for a transaction of this storage. `monitor`: the lock its units of work run under, its own
  * unless a service composes it with in-memory stores of its own, which then give all of them the one lock of the
  * composition ([[MemoryMonitor]]); a unit of another store of the composition reads the account rows through
  * [[held]]. `rules` are the service's choices about its tokens ([[AccountRules]]), stated with the monitor (a storage of its own
  * lock is given `MemoryMonitor.alone()`: there is no form with rules and without a monitor, beside which a history
  * written as a function could not be told apart); without them the standard ones:
  * every unit of this storage, its installation ([[checked]]) and the reads through [[held]] run under them, over the
  * same rows and under the same lock. `clock` is also the rows' clock, by which the end of a session is judged:
  * PostgreSQL judges it by the database's clock, this storage by the one it is given. `effects` is what the service
  * changes with the account rows ([[AccountEffects]]), told inside the unit of work and under the monitor; without it
  * none. The rows themselves are [[MemoryAccountRows]], which a service that runs the units itself holds directly.
  *
  * Where it cannot equal PostgreSQL:
  *  - Concurrency. Transactions run one at a time, so none waits for a lock that another holds: what PostgreSQL
  *    decides after such a wait (a sign-in behind a removal, a reconciliation behind another one), its order of lock
  *    acquisition and the absence of deadlocks are stated on PostgreSQL only (`AccountRaceSuite`). A unit that only
  *    reads waits for the transaction that is running, and every call of it answers from one state; on PostgreSQL it
  *    waits for none and each statement reads the state at its own start. A unit of work started inside another one of
  *    this storage is refused, where a service's database would give it a second connection. A unit of another store
  *    of a composition reads the account rows through [[held]], where a service's database lets it read the tables on
  *    the connection of its own transaction (`SharedAccountStorage.reads`).
  *  - Commit. Nothing follows the commit of a transaction, so `afterCommit` is never true: the failure "committed, but
  *    the connection was not released" cannot occur. No unit fails by the store itself: none is too long or too large,
  *    none meets another writer, and no outcome is unknown. There is no schema to initialize and no schema version.
  *  - Password-hash cost is the same, not lower: a declared sign-in is verified with PBKDF2 at its full cost, whatever
  *    the store, and imperative accounts by the hasher their caller gives `PasswordDerivations`. As on every store,
  *    nothing is derived while a unit of work is open: the units take `Derived`.
  *  - Installation. [[checked]] is the counterpart of `SharedAccountStorage.checked`, without a handle of the unit: a
  *    service's own rule runs in the installing unit and keeps what it writes in rows of the service's own, which the
  *    lock of the service's composition keeps or undoes with the unit ([[MemoryMonitor]]).
  *  - Order, text and time, as the rows' own Scaladoc lists them: ids compared by code unit, strings and instants kept
  *    as given. */
final class MemoryAccountStorage(clock: Clock, history: IdentityHistory => IdentityHistory, monitor: MemoryMonitor, rules: AccountRules, effects: AccountEffects)
  extends AccountStorage {
  def this(clock: Clock, history: IdentityHistory => IdentityHistory, monitor: MemoryMonitor, rules: AccountRules) = this(clock, history, monitor, rules, AccountEffects.none)
  def this(clock: Clock, history: IdentityHistory => IdentityHistory, monitor: MemoryMonitor) = this(clock, history, monitor, AccountRules.standard)
  def this(clock: Clock, history: IdentityHistory => IdentityHistory) = this(clock, history, MemoryMonitor.alone(), AccountRules.standard)
  def this(clock: Clock) = this(clock, fingerprints => fingerprints)
  private val memory = new MemoryAccountRows(clock)
  private val rows = memory.accounts
  private val imperativeUsers = memory.imperativeUsers
  private val preferences = memory.preferences
  private var open = false
  /** The view of a unit that only reads: the object itself has no call that writes. */
  private val reads = new RepositoryAccountReads(rows, imperativeUsers, clock, rules)
  private val store = new RepositoryAccountStore(rows, imperativeUsers, preferences.store, clock, history, rules, effects)

  /** Nothing follows the commit of an in-memory transaction. */
  def afterCommit(failure: Throwable): Boolean = false
  /** The account's indexing preference as the last transaction that ended left it, for an in-memory index of the
    * service: it waits for a transaction that is running and is not called inside one. */
  def preference(service: IndexingService, owner: String): IndexingPreference = monitor.unit(preferences.preference(service, owner))
  /** The writes of imperative user rows so far, those of a transaction that threw included
    * ([[MemoryImperativeUsers.userWrites]]): it waits for a unit of work that is running and is not called inside one. */
  private[auth] def imperativeUserWrites: Long = monitor.unit(imperativeUsers.userWrites)
  /** One unit of work of this storage, under the monitor: a unit of this storage inside one is refused. */
  private def unit[A](work: => A): A = monitor.unit {
    if (open) throw new IllegalStateException("nested transaction")
    open = true
    try work
    finally open = false
  }
  def transaction[A](work: AccountStore => A): IO[A] =
    IO.blocking(unit(rows.transaction(imperativeUsers.transaction(preferences.transaction(work(store))))))
  /** Alone, as a transaction is: every call answers from the rows as the last transaction that ended left them. */
  def read[A](work: AccountReads => A): IO[A] = IO.blocking(unit(work(reads)))
  /** The installation of a declared directory with the service's own rule on what is being installed, as
    * `SharedAccountStorage.checked` is on a connection. In one unit of work: the shared check against imperative
    * accounts, then `check` with the configuration being installed, then the reconciliation. An error `check` raises
    * refuses the installation, and no row of this storage keeps anything of it. What `check` itself writes is the
    * service's: a service that keeps rows of its own with the installation gives this storage the lock of its
    * composition ([[MemoryMonitor]]), in whose `unit` the whole installation runs and through which its failure
    * passes, and keeps or undoes them there. */
  def checked[S <: AccountSnapshot[S]](check: S => Unit): DeclaredInstallation[S] = DeclaredInstallation.Own(s =>
    IO.blocking(unit(rows.transaction(imperativeUsers.transaction(preferences.transaction(store.installChecked(s.imperative.isDefined, s.declared, s.users, None)(check(s))))))))
  /** The reads of the rows for a caller that holds the monitor: a unit of work of another store of the composition (a
    * service's unit that judges its caller) reads the account rows through it, as the units that ended left them,
    * without opening a unit of this storage and without waiting for one. Each call is refused for a caller that does
    * not hold the monitor: rows read beside a unit that is running could be a part of it. */
  val held: AccountReads = new AccountReads {
    private def holding[A](read: => A): A = {
      if (!monitor.held) throw new IllegalStateException("the account rows were read by a caller that does not hold the storage's monitor")
      read
    }
    def directory(settings: Option[ImperativeSettings], declared: DeclaredDirectory): Vector[AccountUser] = holding(reads.directory(settings, declared))
    def activeImperativeUsers(): Int = holding(reads.activeImperativeUsers())
    def browser(users: Vector[AccountUser], secret: String): Option[AccountCredential] = holding(reads.browser(users, secret))
    def bearer(users: Vector[AccountUser], secret: String): Option[AccountCredential] = holding(reads.bearer(users, secret))
    def tokens(owner: String): Vector[AccountToken] = holding(reads.tokens(owner))
    def administrator(settings: Option[ImperativeSettings], declared: DeclaredDirectory, userId: String): Boolean =
      holding(reads.administrator(settings, declared, userId))
    override def live(users: Vector[AccountUser], credential: AccountCredential): Boolean = holding(reads.live(users, credential))
    override def grant(users: Vector[AccountUser], secret: String): Option[AccountGrant] = holding(reads.grant(users, secret))
    override def grant(users: Vector[AccountUser], bearer: AccountCredential): Option[AccountGrant] = holding(reads.grant(users, bearer))
    override def live(users: Vector[AccountUser], owner: String, id: String, digest: String): Boolean = holding(reads.live(users, owner, id, digest))
    override def reconciled(users: Vector[AccountUser]): Boolean = holding(reads.reconciled(users))
  }

  /** The rows for a migration ([[AccountExport]]), with the indexing preferences of `service`: all of them as the last
    * unit of work that ended left them, read at once under the monitor, so that every piece is of that one state
    * whatever is written while the pieces are taken. It waits for a unit that is running, of this storage or of another
    * store of its composition, and is not called inside a transaction of this storage. */
  def exported(service: IndexingService): AccountExport =
    monitor.unit(RepositoryAccountExport.of(RepositoryAccountExport.all(rows, imperativeUsers, preferences.stored, service)))
  /** One piece of an account import as one transaction, as [[transaction]] is one: under the monitor, after the unit
    * that is running, and refused inside a unit of this storage. Every record is stored through the rows' own calls, or
    * the piece is refused ([[AccountImportRefused]]) and no row of it is kept. */
  def imported(records: Vector[AccountRecord]): Unit =
    unit(rows.transaction(imperativeUsers.transaction(preferences.transaction(new RepositoryAccountImport(rows, imperativeUsers, preferences.stored).take(records)))))
  /** Whether the storage holds no row: nothing was ever installed, signed in, issued, registered or chosen, or all of
    * it is gone. Read under the monitor, as [[exported]] is: of the rows as the last unit that ended left them. */
  def holdsNothing: Boolean = monitor.unit(memory.holdsNothing)
}
