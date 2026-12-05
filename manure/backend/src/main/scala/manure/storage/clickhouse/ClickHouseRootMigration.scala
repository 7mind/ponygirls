package manure.storage.clickhouse

import cats.effect.IO
import manure.{DomainError,ImportedDestination,Require,RootBinding,RootMigrationDatabase,RootMigrationPlan,RootMigrationStore,RootMigrationUnit,
  RootMigrationView,StoredRootMigration}
import ponygirls.clickhouse.{ClickHouseEngine,Endpoint,ReadView,Row,WriteView}
import ponygirls.storage.{StorageFailure,StorageFailureClass}

/** [[RootMigrationStore]] in one database of a ClickHouse server, on one engine: the binding and the receipt are the
  * rows `manure.root` / `binding` and `manure.root` / `receipt` ([[ManureRows]]). No unit runs under a root lease:
  * the commands validate theirs inside the unit, as on PostgreSQL.
  *
  * What keeps each sentence of the port:
  *
  *  - '''The view''' is read by one statement at the head the unit opened at: the layout's row, the store's number,
  *    the binding, the destination record and the receipt, judged in the order of PostgreSQL's adapter. A store
  *    without a binding is refused `migration-required`; the binding, the record and the receipt are refused as an
  *    observation refuses them. The store's identity is the address, the account and the database of `endpoint`, as
  *    configured, and the number that `migrate` drew when it laid the store out: it stays for as long as the store
  *    exists, two stores laid out apart differ in it, and a copy of the server's directory carries it.
  *  - '''Every unit asks first''' which of the engine's two tables the database holds (`engine.laidOut`, one
  *    statement, which makes none; [[StoreLayout.readable]]). A database that holds the log, `control`, and not
  *    `incarnation` is a store that is partly there: it may hold a binding and a receipt that no unit can read, so
  *    `snapshot`, `read` and `exclusive` each fail `store-partly-there` ([[StoreRefusal]]), with no domain code,
  *    and make nothing. Over a table named `incarnation` that stands alone and is not the engine's the question
  *    itself fails, with the engine's `store-layout`, and so does each of the three.
  *  - '''`snapshot` and `read`''' are a unit of the engine that only reads: one state for both, which is what
  *    `snapshot` promises and more than `read` does. A database without the log (neither table, or `incarnation`
  *    alone) is a store without a schema, `migration-required`, and no table is made. So is one whose layout
  *    `migrate` has not recorded.
  *  - '''`exclusive`''' is a unit of the engine that may write, and no change that another unit made to the binding
  *    or the receipt takes effect between its first read and its end, in this process or another. What its end is
  *    depends on whether it wrote. A unit that wrote (`begin`, `finish`) ends with its block, which names the head
  *    the unit read and lands only in the slot after it: where anything was committed since that head, it fails
  *    `conflict-with-writer` and wrote nothing. A unit that wrote nothing sends no block and takes no slot, and the
  *    engine answers it without a look at the head; so it ends with a second read, by a unit of the engine that
  *    only reads, of the binding's row and the receipt's as they are then. Where either is not the row its first
  *    read found, it fails `conflict-with-writer`, the class the port names for the one of two such units that
  *    loses, and what its `work` returned is dropped; a commit that changed neither row (a start's mark) does not
  *    fail it. That is the cost: the opening read and one statement more for every unit that writes nothing, which
  *    is what a command that is replayed over its own receipt runs. A change made after that read is after the
  *    unit. The second read is a unit of its own and passes the readers' admission: where that refuses it, or the
  *    read fails by the store, the caller is answered that failure after `work` has run, and nothing of the unit
  *    exists. Of two such units one commits after the other and reads what it left, or one fails
  *    `conflict-with-writer` and nothing of it exists. Nothing waits: there is no wait to bound. On a database
  *    without the log it fails by the engine (`store-unavailable`), and on tables that `migrate` has not laid out
  *    it is refused `store-not-laid-out`: in both cases as the store, with no domain code.
  *  - '''`begin`''' refuses a plan that is larger than a receipt may be, and a store that has a receipt, each as
  *    the store itself ([[StoreRefusal]]); then it writes the receipt, `pending`. '''`finish`''' compares in the
  *    order of PostgreSQL's two statements: `migration-plan-stale` unless the stored binding is the plan's legacy
  *    one byte for byte; then, in a store without a receipt, the store's own refusal, and
  *    `migration-receipt-invalid` unless the receipt is the pending one of this plan; then it writes the portable
  *    binding and the receipt, `applied`, in the unit's one block: no reader sees one without the other.
  *  - '''One receipt for ever.''' This storage writes the receipt's key twice at the most, in `begin` and in
  *    `finish`, and has no other write of it and no delete.
  *
  * Where it cannot equal PostgreSQL:
  *
  *  - '''No sample of the connected clients.''' ClickHouse shows a service's user no other client, so no unit of
  *    this port refuses `migration-active-clients`. The port's other guard, the fence of the units of `Metadata`
  *    and of `SearchStore` by the receipt, comes with those units (slice S2-M2). Until then nothing but the
  *    operator's rule keeps a server away from the store while a command runs: stop every server of the store
  *    before a root command (owner decision Q301; `manure/backend/README.md`).
  *  - '''The receipt has no guard of the store's own''' (owner decision Q303): where PostgreSQL's trigger refuses
  *    every change of the row but `pending` to `applied`, and its absence refuses every unit, this store keeps the
  *    receipt by the rules of this storage and by the privileges of the service's user, which may not update a row
  *    in place. Every unit judges the row against the plan it holds (`migration-receipt-invalid`); a row replaced
  *    by another well-formed one, by a user that may write the table, is not noticed.
  *  - '''Another unit's read of the binding does not wait''' for an exclusive unit; the port promises that of no
  *    store.
  *  - '''A store of another layout''' is refused by every unit (`store-layout-unknown`), where PostgreSQL's units
  *    do not read the migration ledger.
  *
  * `engine`: an engine over the store's database, the command's own. `endpoint`: that engine's, as configured.
  */
final class ClickHouseRootMigration(engine: ClickHouseEngine,endpoint: Endpoint) extends RootMigrationStore:
  /** A store without a binding, which a store without a schema is. */
  private def required: Nothing = throw DomainError("migration-required")
  private def reading[A](work: RootMigrationView => A): IO[A] = StoreLayout.readable(engine).flatMap {
    case false => IO(required)
    case true => engine.read(view => work(ClickHouseRootFound.read(view,endpoint,required).view))
  }
  def snapshot[A](work: RootMigrationView => A): IO[A] = reading(work)
  def read[A](work: RootMigrationView => A): IO[A] = reading(work)
  def exclusive[A](work: RootMigrationUnit => A): IO[A] = StoreLayout.readable(engine) *> engine.write { view =>
    val found = ClickHouseRootFound.read(view,endpoint,throw StoreRefusal(StoreRefusal.Reason.NotLaidOut))
    val unit = new ClickHouseRootMigrationUnit(view,found)
    val result = work(unit)
    // A unit that wrote is held to its head by its block. One that did not has its two rows read once more.
    (result,Option.unless(unit.wrote)(found.guarded))
  }.flatMap {
    case (result,None) => IO.pure(result)
    case (result,Some(first)) => engine.read(ClickHouseRootFound.guarded).flatMap { last =>
      if last == first then IO.pure(result) else IO.raiseError(StorageFailure(StorageFailureClass.ConflictWithWriter,None))
    }
  }

/** The two rows of which an exclusive unit lets no other unit's change take effect before its end: the binding's
  * and the receipt's, each as a read found it, none where the key holds no row. */
private final case class ClickHouseRootGuarded(binding: Option[Row],receipt: Option[Row])

/** What a unit of [[ClickHouseRootMigration]] found at its first read: the view, the binding's bytes as they are
  * stored, and the two rows the view's binding and receipt were read from. */
private final case class ClickHouseRootFound(view: RootMigrationView,binding: Array[Byte],guarded: ClickHouseRootGuarded)
private object ClickHouseRootFound:
  import ManureKinds.*
  /** The binding's row and the receipt's at the head of `view`, one statement: what an exclusive unit that wrote
    * nothing reads at its end, to compare with what it began on. Nothing of a row is judged here. */
  def guarded(view: ReadView): ClickHouseRootGuarded =
    val found = view.getAll(List(Root -> BindingKey,Root -> ReceiptKey),Nil).rows
    ClickHouseRootGuarded(found(0),found(1))
  /** The reads every unit of the port begins with, one statement: the layout, the store's number, the binding, the
    * destination record, the receipt.
    * @param unlaid what the unit's port answers on tables that `migrate` has not laid out
    * @throws StoreRefusal `store-layout-unknown` for another layout, `store-identity-invalid` for a store without
    *   its number
    * @throws DomainError `migration-required` without a binding, and what an observation refuses the binding, the
    *   record and the receipt with */
  def read(view: ReadView,endpoint: Endpoint,unlaid: => Nothing): ClickHouseRootFound =
    val found = view.getAll(List(Layout -> LayoutKey,Store -> IdentityKey,Root -> BindingKey,Root -> DestinationKey,Root -> ReceiptKey),Nil).rows
    StoreLayout.laidOut(found(0),unlaid)
    val number = found(1).map(ManureRows.identity).getOrElse(throw StoreRefusal(StoreRefusal.Reason.IdentityInvalid))
    val bytes = found(2).map(ManureRows.binding).getOrElse(throw DomainError("migration-required"))
    val binding = RootBinding.decode(bytes)
    val destination = found(3).map(ManureRows.destination)
    val receipt = found(4).map(ManureRows.receipt)
    ClickHouseRootFound(RootMigrationView(RootMigrationDatabase(endpoint.uri.toString,endpoint.user,endpoint.database,number),binding,destination,receipt),bytes,
      ClickHouseRootGuarded(found(2),found(4)))

/** One exclusive unit of [[ClickHouseRootMigration]]: the binding and the receipt as the unit found them, and from
  * then on as the unit left them. */
private final class ClickHouseRootMigrationUnit(writer: WriteView,found: ClickHouseRootFound) extends RootMigrationUnit:
  val view: RootMigrationView = found.view
  private var binding: Array[Byte] = found.binding
  private var receipt: Option[StoredRootMigration] = found.view.migration
  private var written = false
  /** Whether the unit put a row: then its block is sent, and the slot of the block holds it to the head it read. */
  def wrote: Boolean = written
  private def put(row: Row): Unit =
    writer.put(row)
    written = true
  def begin(plan: RootMigrationPlan): Unit =
    // PostgreSQL's check of the plan's length is judged before its key.
    if plan.bytes.length > RootMigrationPlan.MaximumBytes then throw StoreRefusal(StoreRefusal.Reason.ReceiptTooLarge)
    if receipt.nonEmpty then throw StoreRefusal(StoreRefusal.Reason.ReceiptExists)
    put(ManureRows.receipt(plan,StoredRootMigration.Pending))
    receipt = Some(StoredRootMigration(plan,StoredRootMigration.Pending))
  def finish(plan: RootMigrationPlan): Unit =
    Require(java.util.Arrays.equals(binding,plan.legacy.bytes),"migration-plan-stale")
    val held = receipt.getOrElse(throw StoreRefusal(StoreRefusal.Reason.ReceiptAbsent))
    Require(held.plan.sha256 == plan.sha256 && held.status == StoredRootMigration.Pending,"migration-receipt-invalid")
    val portable = plan.portable.bytes
    put(ManureRows.binding(portable))
    put(ManureRows.receipt(held.plan,StoredRootMigration.Applied))
    binding = portable
    receipt = Some(held.copy(status = StoredRootMigration.Applied))
