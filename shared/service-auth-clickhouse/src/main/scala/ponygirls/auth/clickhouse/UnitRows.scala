package ponygirls.auth.clickhouse

import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.auth.{RowChecks, Secrets}
import ponygirls.clickhouse.{Columns, KeyRange, ReadView, Row, WriteView}

/** The rows of the account kinds in one unit of work of the engine, for the row stores of this package.
  *
  * Reads. Every read is of the unit's one state: the state at the head the unit opened at and, in a unit that may
  * write, what the unit itself wrote since (`ReadView`, `WriteView`). A read made before another read, or before or
  * after a call that excludes other units, sees the same state: nothing commits "in between" for a unit.
  *
  * Writes. They are the unit's own until its commit and become visible together, in the one block of the unit, or not
  * at all. The unit commits only in the slot after the head it read: what it read is what its writes were decided on.
  *
  * Refusals. A call of a row store that fails ends the unit, as PostgreSQL ends the transaction of a statement that
  * failed: the failure is kept, every later call of a row store in the unit fails, and [[verify]] raises the first
  * failure once the unit's work has returned. So a unit whose work swallowed a refusal commits nothing, and a row store
  * that failed between two of its own writes leaves no part of a row.
  *
  * Used by the one thread that runs the unit's work.
  */
private[clickhouse] final class UnitRows(reads: ReadView, writes: Option[WriteView]) {
  private var refused = Option.empty[Throwable]

  /** One call of a row store. */
  def call[A](body: => A): A = {
    refused.foreach(first => throw new IllegalStateException("account rows: an earlier call of the unit of work failed", first))
    try body catch {
      case failure: Throwable =>
        refused = Some(failure)
        throw failure
    }
  }
  /** Raises the first failure of a row store in this unit, so that the unit does not commit. */
  def verify(): Unit = refused.foreach(failure => throw failure)

  /** The engine's clock for the unit: the server's clock at the unit's opening read, in milliseconds since the epoch,
    * the same for every call of the unit. */
  def stamp: Long = reads.stamp

  private def writer: WriteView = writes.getOrElse(throw new IllegalStateException("account rows: the unit of work only reads"))

  /** The row of `kind` under `key`. No row has an empty key. */
  def row(kind: String, key: String): Option[Row] = if (key.isEmpty) None else reads.get(kind, key)
  /** The body of the row of `kind` under `key`. */
  def get(kind: String, key: String): Option[String] = row(kind, key).map(_.body)
  /** The rows of `kind` whose keys start with `prefix`, in the order of the keys' UTF-8 bytes: key and body. Read page
    * by page; the pages are of one state. */
  def all(kind: String, prefix: String): Vector[(String, String)] = {
    val found = Vector.newBuilder[(String, String)]
    var beyond = Option.empty[String]
    var more = true
    while (more) {
      val page = reads.range(KeyRange(kind, prefix, beyond, UnitRows.Page, reverse = false))
      found ++= page.iterator.map(row => row.key -> row.body)
      beyond = page.lastOption.map(_.key)
      more = page.size == UnitRows.Page
    }
    found.result()
  }
  def put(kind: String, key: String, body: String): Unit = put(kind, key, body, Columns.empty)
  def put(kind: String, key: String, body: String, columns: Columns): Unit = writer.put(Row(kind, key, body, columns))
  def delete(kind: String, key: String): Unit = writer.delete(kind, key)
}
private[clickhouse] object UnitRows {
  /** Rows read by one statement of a set read. */
  val Page = 1000

  /** Whether UTF-8 can encode the text: an unpaired surrogate has no UTF-8 form. */
  def encodable(value: String): Boolean = UTF_8.newEncoder().canEncode(value)
  /** Refuses, as a fault of the store, text that UTF-8 cannot encode: this store cannot keep it as written, and it
    * reaches PostgreSQL as `?`. Here it is refused instead of being read as another text. */
  def wellFormed(values: String*): Unit = if (!values.forall(encodable)) RowChecks.refuse("text that UTF-8 cannot encode")
  /** A text to look up: what a table's text cannot hold (U+0000, [[RowChecks.text]]) and what [[wellFormed]] refuses. */
  def lookup(values: String*): Unit = {
    RowChecks.text(values*)
    wellFormed(values*)
  }
  /** The owner key of an id that [[lookup]] accepted: the SHA-256 of its UTF-8 form, which tells the same ids apart as
    * the ids themselves and has one length whatever the id holds. */
  def ownerKey(id: String): String = Secrets.digest(id)
}
