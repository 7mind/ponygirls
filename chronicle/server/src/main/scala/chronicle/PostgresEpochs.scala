package chronicle

/** The epochs of the PostgreSQL archive: the two columns of `ch_security_epoch`, which the triggers of migrations 009,
  * 014, 020 and 032 advance in the transaction of the change; each reading a transaction of its own on `db`'s
  * admission. A reading is a plain SELECT of the one row: it waits for no transaction that advances a counter (a row
  * lock holds up no reader). It does wait for the first phase of a start of another process (`migrate`, a second
  * server): migration 032's `ALTER TABLE ch_security_epoch ADD COLUMN IF NOT EXISTS` takes the table's ACCESS
  * EXCLUSIVE lock whether or not the column exists and holds it to the phase's commit, and a wait beyond the pool's
  * lock timeout fails the reading (read from PostgreSQL's lock rules; not run). Before a first start the table does
  * not exist and a reading fails with SQLSTATE 42P01, a storage failure; `security-state` is the table without its
  * row. */
final class PostgresEpochs(db: Database) extends AccessEpochs {
  def security(): Long = db.transaction(SecurityEpoch.current)
  def indexing(): Long = db.transaction(IndexedRead.epoch)
}
