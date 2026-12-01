package chronicle

/** The epochs of the PostgreSQL archive: the two columns of `ch_security_epoch`, which the triggers of migrations 009,
  * 014, 020 and 032 advance in the transaction of the change; each reading a transaction of its own on `db`'s
  * admission. */
final class PostgresEpochs(db: Database) extends AccessEpochs {
  def security(): Long = db.transaction(SecurityEpoch.current)
  def indexing(): Long = db.transaction(IndexedRead.epoch)
}
