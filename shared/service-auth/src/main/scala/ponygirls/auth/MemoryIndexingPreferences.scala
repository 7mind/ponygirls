package ponygirls.auth

import java.nio.charset.StandardCharsets.UTF_8

/** The hand-written in-memory indexing preferences of every service: what `IndexingPreferenceSql`'s table holds, one
  * row per service and exact account id, and the same rule for the epoch (it advances exactly when a change turns the
  * account's effective indexing on or off under the store's policy). It refuses what `IndexingPreferenceSql` refuses:
  * an account id that UTF-8 cannot encode is `invalid`, in every read and write. Tests and local experiments only:
  * nothing survives the process.
  *
  * Not safe for use by two threads at once: its owner runs one transaction at a time, and undoes a failed one with
  * `transaction`.
  *
  * Where it cannot equal PostgreSQL:
  *  - Locks. `lock` returns at once, because nothing else runs: a change never waits for work that was admitted under
  *    the preference before it, and no reader holds it shared (`IndexingPreferenceSql.lockRead`). That wait is stated
  *    on PostgreSQL only (`PostgresIndexingPreferencesSuite`).
  *  - Keys. A row is kept under the key the table keeps it by, the SHA-256 of the id's UTF-8 bytes
  *    (`IndexingPreferenceSql.ownerKey`), so that the rows are what an export gives and an import takes
  *    ([[StoredPreferences]]). The SQL forms of the table's rules (`allowsAllSql`, `epochSql`) have no counterpart:
  *    an in-memory index reads `preference`. */
final class MemoryIndexingPreferences {
  private var rows = Map.empty[(IndexingService, String), IndexingPreference]
  /** The rows under their keys, for an export and an import. */
  private[auth] val stored: StoredPreferences = new StoredPreferences {
    def all(service: IndexingService): Vector[(String, IndexingPreference)] = rows.toVector.collect { case ((`service`, ownerKey), row) => ownerKey -> row }.sortBy(_._1)
    def get(service: IndexingService, ownerKey: String): Option[IndexingPreference] = rows.get(service -> ownerKey)
    def put(service: IndexingService, ownerKey: String, row: IndexingPreference): Unit = rows = rows.updated(service -> ownerKey, row)
  }
  /** Whether no preference of any service was ever changed. */
  private[auth] def isEmpty: Boolean = rows.isEmpty

  /** Runs `work` as one transaction: its changes to these preferences are undone when it throws. */
  def transaction[A](work: => A): A = {
    val saved = rows
    try work catch { case failure: Throwable => rows = saved; throw failure }
  }
  /** `IndexingPreferenceSql.ownerKey`'s refusal. */
  private def encodable(owner: String): String = if (UTF_8.newEncoder().canEncode(owner)) owner else throw AccountFailure("invalid")
  private def key(owner: String): String = Secrets.digest(encodable(owner))
  /** The preference of `owner` as the rows hold it now; `inherited` for an account without a row. */
  def preference(service: IndexingService, owner: String): IndexingPreference = rows.getOrElse(service -> key(owner), IndexingPreference.inherited)
  /** The preferences of `service` under `policy`: what `IndexingPreferenceSql.store` is on a connection. */
  def store(service: IndexingService, policy: IndexingPolicy): IndexingPreferences = new IndexingPreferences {
    def lock(owner: String): Unit = { encodable(owner); () }
    def get(owner: String): IndexingPreference = preference(service, owner)
    def setChoice(owner: String, choice: IndexingChoice): IndexingPreference = change(owner, _.copy(choice = choice))
    def setOverride(owner: String, overrideChoice: IndexingChoice): IndexingPreference = change(owner, _.copy(overrideChoice = overrideChoice))
    private def change(owner: String, select: IndexingPreference => IndexingPreference): IndexingPreference = {
      val before = get(owner)
      val next = IndexingPreference.changed(before, select(before), policy)
      if (next != before) rows = rows.updated(service -> key(owner), next)
      next
    }
  }
}
