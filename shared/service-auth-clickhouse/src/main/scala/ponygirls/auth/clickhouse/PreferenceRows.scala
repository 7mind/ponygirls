package ponygirls.auth.clickhouse

import ponygirls.auth.{IndexingChoice, IndexingPolicy, IndexingPreference, IndexingPreferences, IndexingService}

/** [[IndexingPreferences]] of one service over the rows of one unit of work of the engine ([[UnitRows]]): one row for
  * each service and exact account id, as `IndexingPreferenceSql` keeps them, and the same rule for the epoch
  * (`IndexingPreference.changed`).
  *
  * An account id that UTF-8 cannot encode is `invalid`, in a read as in a write, before anything of the store is
  * touched: such a refusal does not end the unit. Any other id is kept apart from every other by its owner key, U+0000
  * and all. A preference is the typed columns of its row, which is also what a statement of another adapter reads
  * ([[IndexingPreferenceLayout]]): it has one form in the store.
  *
  * `lock` has nothing to take and nothing to read: the unit reads one state, and a change it makes lands only on that
  * state. Of two units that change one owner's preference, in one process one runs after the other and reads what the
  * first left; between processes the one that commits second fails `conflict-with-writer`, and nothing of it exists.
  * The same holds for a unit of another adapter that read the preference at its own snapshot and then commits (an index
  * that admits work under it): where `IndexingPreferenceSql.lockRead` makes a change wait for such work, here the unit
  * that commits second is refused.
  */
private[clickhouse] final class PreferenceRows(rows: UnitRows, service: IndexingService, policy: IndexingPolicy) extends IndexingPreferences {
  def lock(owner: String): Unit = {
    PreferenceRows.key(service, owner)
    rows.call(())
  }
  def get(owner: String): IndexingPreference = PreferenceRows.read(rows, PreferenceRows.key(service, owner))
  def setChoice(owner: String, choice: IndexingChoice): IndexingPreference = change(owner, _.copy(choice = choice))
  def setOverride(owner: String, overrideChoice: IndexingChoice): IndexingPreference = change(owner, _.copy(overrideChoice = overrideChoice))
  private def change(owner: String, select: IndexingPreference => IndexingPreference): IndexingPreference = {
    val key = PreferenceRows.key(service, owner)
    rows.call {
      val before = PreferenceRows.read(rows, key)
      val next = IndexingPreference.changed(before, select(before), policy)
      if (next != before) rows.put(AccountKinds.IndexingPreference, key, "", AccountCodecs.columns(next))
      next
    }
  }
}
private[clickhouse] object PreferenceRows {
  /** `<service>/<owner key>` ([[IndexingPreferenceLayout]]); `invalid` for an id that UTF-8 cannot encode. */
  def key(service: IndexingService, owner: String): String = IndexingPreferenceLayout.prefix(service) + IndexingPreferenceLayout.key(owner)
  /** The preference under `key`; `inherited` for an account without a row. */
  def read(rows: UnitRows, key: String): IndexingPreference = rows.call {
    rows.row(AccountKinds.IndexingPreference, key).fold(IndexingPreference.inherited)(row => AccountCodecs.preference(AccountKinds.IndexingPreference, row.columns))
  }
}
