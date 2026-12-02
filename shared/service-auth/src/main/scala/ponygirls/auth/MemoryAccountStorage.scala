package ponygirls.auth

import cats.effect.IO
import java.time.Clock

/** The hand-written in-memory [[AccountStorage]]: what [[SharedAccountStorage]] is over the shared tables, with owner
  * keys equal to user ids. The account logic is the module's own (`Accounts`, the imperative core), over in-memory
  * rows ([[MemoryAccounts]], [[MemoryImperativeUsers]]) and [[MemoryIndexingPreferences]], on the given clock; the
  * rows refuse what the tables refuse. One unit of work at a time, those that only read among them; a transaction that
  * throws leaves every row as it was. Tests and local experiments only: nothing survives the process, and production
  * wiring never names it.
  *
  * `history` adds the service's own retained identities to the fingerprint rows, as `SharedAccountStorage`'s does; what
  * it reads must not wait for a transaction of this storage. `rules` are the service's choices about its tokens
  * ([[AccountRules]]); without them the standard ones. `clock` is also the rows' clock, by which the end of a session
  * is judged: PostgreSQL judges it by the database's clock, this storage by the one it is given.
  *
  * Where it cannot equal PostgreSQL:
  *  - Concurrency. Transactions run one at a time, so none waits for a lock that another holds: what PostgreSQL
  *    decides after such a wait (a sign-in behind a removal, a reconciliation behind another one), its order of lock
  *    acquisition and the absence of deadlocks are stated on PostgreSQL only (`AccountRaceSuite`). A unit that only
  *    reads waits for the transaction that is running, and every call of it answers from one state; on PostgreSQL it
  *    waits for none and each statement reads the state at its own start. A unit of work started inside another one of
  *    this storage is refused, where a service's database would give it a second connection.
  *  - Commit. Nothing follows the commit of a transaction, so `afterCommit` is never true: the failure "committed, but
  *    the connection was not released" cannot occur. No unit fails by the store itself: none is too long or too large,
  *    none meets another writer, and no outcome is unknown. There is no schema to initialize and no schema version.
  *  - Password-hash cost is the same, not lower: a declared sign-in is verified with PBKDF2 at its full cost, whatever
  *    the store, and imperative accounts by the hasher their caller gives `PasswordDerivations`. As on every store,
  *    nothing is derived while a unit of work is open: the units take `Derived`.
  *  - Installation. `SharedAccountStorage.checked` has no counterpart: a service's own rule on its declared ids runs in
  *    one transaction of this storage with `AccountStore.installDeclared` (`DeclaredInstallation.Own`).
  *  - Order, text and time, as the rows' own Scaladoc lists them: ids compared by code unit, strings and instants kept
  *    as given. */
final class MemoryAccountStorage(clock: Clock, history: IdentityHistory => IdentityHistory, rules: AccountRules) extends AccountStorage {
  def this(clock: Clock, history: IdentityHistory => IdentityHistory) = this(clock, history, AccountRules.standard)
  def this(clock: Clock) = this(clock, fingerprints => fingerprints)
  private val rows = new MemoryAccounts(clock)
  private val imperativeUsers = new MemoryImperativeUsers
  private val preferences = new MemoryIndexingPreferences
  private var open = false
  /** The view of a unit that only reads: the object itself has no call that writes. */
  private val reads = new RepositoryAccountReads(rows, imperativeUsers, clock, rules)
  private val store = new RepositoryAccountStore(rows, imperativeUsers, preferences.store, clock, history, rules)

  /** Nothing follows the commit of an in-memory transaction. */
  def afterCommit(failure: Throwable): Boolean = false
  /** The account's indexing preference as the last transaction that ended left it, for an in-memory index of the
    * service: it waits for a transaction that is running and is not called inside one. */
  def preference(service: IndexingService, owner: String): IndexingPreference = synchronized(preferences.preference(service, owner))
  /** The writes of imperative user rows so far, those of a transaction that threw included
    * ([[MemoryImperativeUsers.userWrites]]): it waits for a unit of work that is running and is not called inside one. */
  private[auth] def imperativeUserWrites: Long = synchronized(imperativeUsers.userWrites)
  def transaction[A](work: AccountStore => A): IO[A] = IO.blocking(synchronized {
    if (open) throw new IllegalStateException("nested transaction")
    open = true
    try rows.transaction(imperativeUsers.transaction(preferences.transaction(work(store))))
    finally open = false
  })
  /** Alone, as a transaction is: every call answers from the rows as the last transaction that ended left them. */
  def read[A](work: AccountReads => A): IO[A] = IO.blocking(synchronized {
    if (open) throw new IllegalStateException("nested transaction")
    open = true
    try work(reads)
    finally open = false
  })

  /** The rows for a migration ([[AccountExport]]), with the indexing preferences of `service`: all of them as the last
    * transaction that ended left them, read at once, so that every piece is of that one state whatever is written
    * while the pieces are taken. It waits for a transaction that is running and is not called inside one. */
  def exported(service: IndexingService): AccountExport = synchronized(RepositoryAccountExport.of(RepositoryAccountExport.all(rows, imperativeUsers, preferences.stored, service)))
  /** One piece of an account import as one transaction: every record is stored through the rows' own calls, or the
    * piece is refused ([[AccountImportRefused]]) and no row of it is kept. */
  def imported(records: Vector[AccountRecord]): Unit = synchronized {
    if (open) throw new IllegalStateException("nested transaction")
    open = true
    try rows.transaction(imperativeUsers.transaction(preferences.transaction(new RepositoryAccountImport(rows, imperativeUsers, preferences.stored).take(records))))
    finally open = false
  }
  /** Whether the storage holds no row: nothing was ever installed, signed in, issued, registered or chosen, or all of
    * it is gone. */
  def holdsNothing: Boolean = synchronized(rows.allUsers.isEmpty && rows.sessions.isEmpty && rows.allTokens.isEmpty && imperativeUsers.users.isEmpty &&
    imperativeUsers.enrollments.isEmpty && preferences.isEmpty)
}
