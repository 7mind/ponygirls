package ponygirls.auth

/** What a service keeps beside the account rows and changes with them: rows of its own that mirror the directory, a
  * counter that advances when a session ends. The service builds it over the unit of work it runs and gives it where
  * it builds the account operations of that unit (`AccountSql.under(rules, effects)`, `SharedAccountStorage`,
  * `SharedAccountSessions`, `MemoryAccountRows.store`, `MemoryAccountStorage`, the ClickHouse storage and `writing`).
  *
  * '''Port sentence.''' Every effect is called inside the unit of work of the change it belongs to, on the thread
  * that runs the unit, and takes effect with the unit or not at all: what an effect throws ends the unit, and then
  * nothing of the unit exists, of the account rows or of the service's.
  *
  *  - [[installing]] is called once in every installation that is not refused before it: after the exclusion of the
  *    owners the installation writes is taken and before the installation writes any row (a fingerprint, a session,
  *    a token). An installation that finds nothing to change takes no owner's exclusion, writes nothing of its own
  *    and calls it all the same. An installation that is refused (`config`) before its first write has not called
  *    it, or the unit ends with the refusal.
  *  - [[sessionEnded]] is called once for each session a unit removes, after the row is removed, whichever operation
  *    removes it: a sign-out by the secret (`logout`) or by the credential (`endSession`), a sign-in that replaces
  *    the presented session, a revocation of an owner's sessions (`revokeSessions`, also when the imperative core
  *    asks it of the library's sessions that a service has put its own in front of), an installation, its sweep.
  *    `owner` is the owner as the rows have it (the owner key of a boundary that maps ids), `sessionId` the session's
  *    id (`AccountCredential.tokenId`).
  *
  * The entry points without effects mean [[AccountEffects.none]].
  *
  * The trait may gain members: a change of an indexing preference is to have one for a store without triggers
  * (design `20261201-1843`, 9.2), which is not decided yet and not built. A member added later gets a body that does
  * nothing, so that an implementation written before it keeps compiling and keeps its meaning. */
trait AccountEffects {
  /** An installation holds its owners and has written no row yet. */
  def installing(): Unit
  /** The unit removed this session. */
  def sessionEnded(owner: String, sessionId: String): Unit
}
object AccountEffects {
  /** No effect: what every entry point without effects means, and what the three services on the shared tables have. */
  val none: AccountEffects = new AccountEffects {
    def installing(): Unit = ()
    def sessionEnded(owner: String, sessionId: String): Unit = ()
  }
}
