package ponygirls.auth

import java.time.Clock

/** The in-memory account rows for a store of a service's own that runs the units of work itself: the facade for
  * in-memory rows in a caller's unit. It holds the rows [[MemoryAccountStorage]] is over (the fingerprints of the
  * declared directory, the sessions and the tokens, the imperative users and their enrollments, the indexing
  * preferences) and gives, inside a unit the caller runs, the account storage's views of them: what
  * `AccountSql.under` and `SharedAccountSessions` are on a service's connection and `ClickHouseAccounts.writing` over a
  * view of an engine unit. The account logic is the module's own (`Accounts`, the imperative core).
  *
  * It is small on purpose, and offers:
  *  - [[unit]]: the rows' part of one unit of work, kept when its work returns and undone when it throws;
  *  - [[store]]: the [[AccountStore]] of the unit under the service's rules, with its effects and its identity
  *    history. Through it the library's own sessions as an object to pass calls on to (`AccountStore.sessions`) and
  *    the imperative core over the sessions a service gives (`AccountStore.imperativeOver`);
  *  - [[reads]]: the [[AccountReads]] of the rows, for a unit that only reads;
  *  - [[holdsNothing]]: whether the rows are as they were made, for a store that says whether it is pristine.
  *
  * '''What the caller keeps.''' One unit at a time: the rows are not safe for two threads at once and take no lock,
  * so the service runs every use of them under the one lock of its composition ([[MemoryMonitor]]), a unit that only
  * reads among them. A unit inside a unit is the caller's to refuse. What the service writes beside the account rows
  * in the unit (the rows its [[AccountEffects]] change) it keeps or undoes itself, with the unit. `clock` is the
  * rows' clock, by which the end of a session is judged, and stamps what the account logic creates.
  *
  * Tests and local experiments only: nothing survives the process, and production wiring never names it. */
final class MemoryAccountRows(clock: Clock) {
  def this() = this(Clock.systemUTC())
  private[auth] val accounts = new MemoryAccounts(clock)
  private[auth] val imperativeUsers = new MemoryImperativeUsers
  private[auth] val preferences = new MemoryIndexingPreferences

  /** Runs `work` as the rows' part of one unit of work: every write of an account row made in it is kept when `work`
    * returns and undone when it throws, and what it threw is thrown. */
  def unit[A](work: => A): A = accounts.transaction(imperativeUsers.transaction(preferences.transaction(work)))
  /** The account store over the rows, for the unit the caller runs: every call reads and writes the rows at once.
    * `history` adds the service's own retained identities to the fingerprint rows, as `SharedAccountStorage`'s does;
    * `rules` are the service's choices ([[AccountRules]]); `effects` is what the service changes with the account
    * rows in this unit ([[AccountEffects]]). */
  def store(history: IdentityHistory => IdentityHistory, rules: AccountRules, effects: AccountEffects): AccountStore =
    new RepositoryAccountStore(accounts, imperativeUsers, preferences.store, clock, history, rules, effects)
  /** The reads of the rows under the service's rules: the view of a unit that only reads has no call that writes. */
  def reads(rules: AccountRules): AccountReads = new RepositoryAccountReads(accounts, imperativeUsers, clock, rules)
  /** Whether the rows hold nothing: no fingerprint, session, token, imperative user, enrollment, identity or
    * preference was ever kept, or all of them are gone. Of the rows as they are when it is asked: under the caller's lock, as every
    * use of them. */
  def holdsNothing: Boolean = accounts.allUsers.isEmpty && accounts.sessions.isEmpty && accounts.allTokens.isEmpty && imperativeUsers.users.isEmpty &&
    imperativeUsers.enrollments.isEmpty && imperativeUsers.identities.isEmpty && preferences.isEmpty
}
