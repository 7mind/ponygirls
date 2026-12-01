package ponygirls.auth.clickhouse

import ponygirls.auth.{AccountFailure, IndexingService}

/** Where the indexing preferences of a service's accounts are in the service's `control` table, and how a statement of
  * another adapter reads them at its unit's snapshot: the ClickHouse counterpart of `IndexingPreferenceSql.ownerKey`,
  * `allowsAllSql` and `epochSql`. An index that is bound to the accounts' preferences declares a snapshot table of
  * [[Kind]] under a service's [[prefix]] and evaluates [[Enabled]] and [[Epoch]] over its rows; it needs these values
  * and no other part of this module.
  *
  * The rows. One row for each account whose preference was ever changed, under the key `prefix(service) + key(owner)`.
  * An account without a row has the inherited preference: the service's default decides, and its epoch is 0. A row
  * stays when both choices return to `inherit`, with the account's epoch. Its typed columns: `s1` the account's choice
  * and `s2` the administrator's override, each `inherit`, `enabled` or `disabled`; `n1` the epoch. (The body holds the
  * same three for this module's own reads; the two are written together.)
  *
  * The rows change only through `IndexingPreferences` ([[PreferenceRows]]). A unit of the engine that read them and
  * commits has read the newest: a change that committed after its opening read refuses its commit
  * (`conflict-with-writer`), which is what `IndexingPreferenceSql.lockRead` is for on PostgreSQL.
  */
object IndexingPreferenceLayout {
  /** The kind of the preference rows. */
  val Kind: String = AccountKinds.IndexingPreference
  /** The prefix of the keys of one service's preferences: the service's name in the preferences (`manure`, `haystack`,
    * `chronicle`, `blabber`) and `/`. */
  def prefix(service: IndexingService): String = service.key + "/"
  /** The key of an account under a service's prefix: the SHA-256 of the UTF-8 form of its exact id, 64 lower-case
    * hexadecimal digits, as `IndexingPreferenceSql.ownerKey` keys the table. Every id has a key, whatever characters it
    * holds (U+0000, a slash, text of any length), and two ids share a key only if SHA-256 collides. An id that UTF-8
    * cannot encode (an unpaired surrogate) has no key: `AccountFailure("invalid")`, as from every call of
    * `IndexingPreferences`. */
  def key(owner: String): String = {
    if (!UnitRows.encodable(owner)) throw AccountFailure("invalid")
    UnitRows.ownerKey(owner)
  }
  /** A ClickHouse expression over one row: 1 when an explicit setting enables the account's indexing, 0 when one
    * disables it, `NULL` when neither the administrator nor the account chose and the service's default decides. The
    * administrator's override decides before the account's choice. For an account without a row the default decides
    * too. */
  val Enabled: String = "multiIf(s2 = 'enabled', 1, s2 = 'disabled', 0, s1 = 'enabled', 1, s1 = 'disabled', 0, NULL)"
  /** A ClickHouse expression over one row: the account's epoch. It advances exactly when a change turns the account's
    * effective indexing on or off under the policy the change was made with, and never falls; for an account without a
    * row it is 0. */
  val Epoch: String = "n1"
}
