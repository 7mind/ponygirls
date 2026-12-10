package manure.storage.clickhouse

import io.circe.{Json,JsonObject}
import manure.{CurrentWire,DomainError,Exact,ImportedDestination,Require,RootMigrationPlan,StoredRootMigration}
import ponygirls.clickhouse.{Columns,Row}

/** The rows of the kinds this build reads and writes ([[ManureKinds]]): how each is written into a body and the typed
  * columns, and how it is read back.
  *
  * A row is read strictly. Nothing that is absent is taken for a default, and a row that is not what this code
  * writes is refused, by its body or by its typed columns: a row uses the columns its kind names below, and every
  * other column of it holds the engine's empty value (`Columns.empty`: no text, 0, no element). The receipt uses
  * `s1` and `s2`; no other row of these kinds uses a column. The refusal is the port's own where the ports name one
  * for what the row holds (`root-binding-invalid`, `migration-receipt-invalid`, `migration-required`), and the
  * store's ([[StoreRefusal]]) for the two rows of the store's own; a field in a column that the kind does not use
  * is refused as a member more in the body is. No refusal holds anything of the row.
  *
  *  - `manure.layout` / `version`: the layout's number in decimal digits.
  *  - `manure.store` / `identity`: the store's number for itself in decimal digits: 63 bits, never 0.
  *  - `manure.store` / `start`: the mark of a start, the server's clock at the opening read of the unit that wrote it,
  *    in milliseconds, in decimal digits. Every start writes a version of it and nothing reads it: it is there to
  *    take a slot of the log ([[ClickHouseRootBinding]]).
  *  - `manure.root` / `binding`: the binding's bytes in lower-case hexadecimal digits.
  *  - `manure.root` / `receipt`: a JSON object of four texts, `plan` (the plan's bytes in base64), `sha256` (the
  *    hash of those bytes), `legacy` and `portable` (the two bindings of the plan, hexadecimal); `s1` is `pending` or
  *    `applied`, `s2` the plan's hash again. The row repeats what the plan says of itself so that a row that does
  *    not agree with its plan is told, as PostgreSQL's table tells it by its columns.
  *  - `manure.root` / `destination`: a JSON object of `id`, `root` and `source` (texts) and `writesStarted` (true or
  *    false): the record an offline import left, written here only by a store transfer.
  */
private[manure] object ManureRows:
  import ManureKinds.*
  private val hex = java.util.HexFormat.of()
  /** Bodies are read as the service reads what it is sent: one value, no key twice. */
  private val parser = new io.circe.jawn.JawnParser(None,false)
  /** The body as a JSON object of exactly `names`; none when it is anything else. */
  private def fields(body: String,names: Set[String]): Option[JsonObject] =
    parser.parse(body).toOption.flatMap(_.asObject).filter(_.keys.toSet == names)
  /** Whether `columns`, the typed columns of a row that its kind does not use, each hold their empty value. */
  private def unused(columns: Columns): Boolean = columns == Columns.empty

  val layout: Row = Row(Layout,LayoutKey,LayoutVersion.toString,Columns.empty)
  /** Whether a layout row is of the layout this build reads and writes: its body and nothing in a column. */
  def current(row: Row): Boolean = row.body == layout.body && unused(row.columns)

  /** @param number a store's number for itself: positive, as a plan requires of the store it names */
  def identity(number: Long): Row =
    if number <= 0 then throw new IllegalArgumentException("a store's number is positive")
    Row(Store,IdentityKey,number.toString,Columns.empty)
  /** @throws StoreRefusal `store-identity-invalid` when the body is no positive number of 63 bits as this code
    *   writes one, or a column holds anything */
  def identity(row: Row): Long =
    Option.when(unused(row.columns) && row.body.matches("[1-9][0-9]{0,18}"))(row.body).flatMap(_.toLongOption)
      .getOrElse(throw StoreRefusal(StoreRefusal.Reason.IdentityInvalid))

  /** The mark of a start whose unit opened at `stamp`, the server's clock in milliseconds. */
  def start(stamp: Long): Row = Row(Store,StartKey,stamp.toString,Columns.empty)

  def binding(bytes: Array[Byte]): Row = Row(Root,BindingKey,hex.formatHex(bytes),Columns.empty)
  /** The bytes of the stored binding, as they were stored; whether they are a binding is `RootBinding.decode`'s to
    * say.
    * @throws DomainError `root-binding-invalid` when the body is not the hexadecimal digits of whole bytes, or a
    *   column holds anything: the stored binding is no binding */
  def binding(row: Row): Array[Byte] =
    Require(unused(row.columns) && row.body.matches("(?:[0-9a-f]{2})*"),"root-binding-invalid")
    hex.parseHex(row.body)

  def destination(value: ImportedDestination): Row = Row(Root,DestinationKey,Json.obj(
    "id" -> Json.fromString(value.id),"root" -> Json.fromString(value.root),"source" -> Json.fromString(value.source),
    "writesStarted" -> Json.fromBoolean(value.writesStarted)).noSpaces,Columns.empty)

  /** @throws DomainError `migration-required` when the body is not a destination record, or a column holds
    *   anything: the store carries the state of an offline import without one */
  def destination(row: Row): ImportedDestination =
    def none: Nothing = throw DomainError("migration-required")
    val found = fields(row.body,Set("id","root","source","writesStarted")).filter(_ => unused(row.columns)).getOrElse(none)
    def text(name: String): String = found(name).flatMap(_.asString).getOrElse(none)
    ImportedDestination(text("id"),text("root"),text("source"),found("writesStarted").flatMap(_.asBoolean).getOrElse(none))

  /** The receipt of `plan` with `status`, [[StoredRootMigration.Pending]] or [[StoredRootMigration.Applied]]. */
  def receipt(plan: RootMigrationPlan,status: String): Row =
    val bytes = plan.bytes
    val hash = plan.sha256
    Row(Root,ReceiptKey,Json.obj("plan" -> Json.fromString(java.util.Base64.getEncoder.encodeToString(bytes)),"sha256" -> Json.fromString(hash),
      "legacy" -> Json.fromString(hex.formatHex(plan.legacy.bytes)),"portable" -> Json.fromString(hex.formatHex(plan.portable.bytes))).noSpaces,
      Columns.empty.copy(s1 = status,s2 = hash))
  /** The receipt a row holds. First its form: the body's four texts, and nothing in a column but `s1` and `s2`. Then
    * it is judged as PostgreSQL's adapter judges its row (`PostgresRootSql.read`), in its order:
    * the plan's bytes are no more than a receipt may hold; they decode to a plan, or the decoding's own failure is
    * raised; the plan hashes to the stored hash, encodes to the stored bytes and names the two stored bindings; the
    * status is one of the two.
    * @throws DomainError `migration-receipt-invalid` when one of these does not hold, or the row is not of the form
    *   this code writes: the store cannot vouch that its receipt is unchanged, or the receipt is not the plan it
    *   names */
  def receipt(row: Row): StoredRootMigration =
    def invalid: Nothing = throw DomainError("migration-receipt-invalid")
    val found = fields(row.body,Set("plan","sha256","legacy","portable")).filter(_ => unused(row.columns.copy(s1 = "",s2 = ""))).getOrElse(invalid)
    def text(name: String): String = found(name).flatMap(_.asString).getOrElse(invalid)
    val encoded = text("plan")
    val bytes = try java.util.Base64.getDecoder.decode(encoded) catch case _: IllegalArgumentException => invalid
    // One text for a plan's bytes: the decoder takes a text without its padding as well.
    Require(java.util.Base64.getEncoder.encodeToString(bytes) == encoded && bytes.length <= RootMigrationPlan.MaximumBytes,"migration-receipt-invalid")
    val plan = RootMigrationPlan.decode(CurrentWire.parse(Exact.string(bytes)))
    Require(plan.sha256 == text("sha256") && plan.sha256 == row.columns.s2 && java.util.Arrays.equals(bytes,plan.bytes) &&
      hex.formatHex(plan.legacy.bytes) == text("legacy") && hex.formatHex(plan.portable.bytes) == text("portable"),"migration-receipt-invalid")
    val status = row.columns.s1
    Require(Set(StoredRootMigration.Pending,StoredRootMigration.Applied)(status),"migration-receipt-invalid")
    StoredRootMigration(plan,status)
