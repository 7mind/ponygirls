package manure.storage.clickhouse

import cats.effect.IO
import manure.{RootBinding,RootBindingStore,RootBindingUnit,RootOwnershipState}
import manure.storage.RootLease
import ponygirls.clickhouse.{ClickHouseEngine,KeyRange,ReadView,Row,WriteView}

/** [[RootBindingStore]] in one database of a ClickHouse server, on one engine (`shared/clickhouse-runtime`): the
  * binding is the row `manure.root` / `binding` ([[ManureRows]]), one key, which `adopt` writes only in a unit that
  * read none; nothing here writes it otherwise or deletes it.
  *
  * What keeps each sentence of the port:
  *
  *  - '''Every operation asks first''' which of the engine's two tables the database holds (`engine.laidOut`, one
  *    statement, which makes none; [[StoreLayout.readable]]). A database that holds the log, `control`, and not
  *    `incarnation` is a store that is partly there: it may hold a binding that no unit can read, so `observe`,
  *    `migrate` and `initialize` each fail `store-partly-there` ([[StoreRefusal]]) and make nothing; an operator
  *    repairs such a store. No statement of the engine leaves a database so. And a table named `incarnation` that
  *    stands alone and is not the engine's fails the question itself, with the engine's `store-layout`: the three
  *    fail so before a refused `migrate` and after it, and `migrate` makes no `control` beside that table.
  *  - '''`observe`''' on a database without the log (neither table, or `incarnation` alone, which a first start
  *    leaves that failed between the two) answers the empty state, and no table is made: an observation is valid on
  *    a store that has no schema. With both tables it is one unit of the engine that only reads, whose four reads
  *    are one statement at one state: the destination record, the binding, whether a row of `manure.artifact`
  *    exists, the receipt, each judged in that order as PostgreSQL's adapter judges it. The reads run inside
  *    `root.run`, and so does the empty answer.
  *  - '''`migrate`''' makes the engine's tables where they are not there (`engine.createTables`: several statements,
  *    each repeatable) and then, in one unit, writes the layout's row and the store's number in a store that has
  *    neither ([[StoreLayout]]). Made again it writes nothing and takes no slot of the log. A store of another
  *    layout is refused in that unit, which then wrote nothing ([[StoreRefusal]], `store-layout-unknown`), and so is
  *    a store that is laid out and has no number of its own (`store-identity-invalid`): none is drawn for it. A
  *    call that this storage refuses has made no table and written no row, so every reader finds what it found
  *    before: a store with such a row had both tables before the call, and a store that is partly there is refused
  *    before anything is made. Tables that are not the engine's are refused by the engine (`store-layout`), and
  *    that call has made no table either: where both tables are there the engine's verification makes none, and an
  *    `incarnation` that stands alone is judged by the question, before `control` is made beside it. What a failed
  *    call had made of the tables stays, as the port allows: a table is made only where there was no log, and so no
  *    row, before the call, and the store counts as laid out only by the layout's row.
  *  - '''`initialize`''' is one unit of the engine that may write. It reads the layout's row and the binding by one
  *    statement, then runs `work` inside `root.run`, on the binding as the unit read it; the unit's own write
  *    answers `stored` after `adopt`. When `work` has returned the root is validated once more, and only then is
  *    the unit's block sent: a root that was replaced under its path while `work` ran writes nothing. A `work` that
  *    throws writes nothing. On a database without the log the unit fails by the engine (`store-unavailable`) and
  *    nothing is made; on tables that `migrate` has not laid out it is refused `store-not-laid-out`.
  *  - '''Two adoptions at once.''' Both units read no binding at one head and send their blocks for the same slot
  *    of the log: one lands, and the other fails `conflict-with-writer` and wrote nothing; started again it sees
  *    the stored binding through `stored`.
  *
  * '''The mark of a start.''' `initialize` writes the row `manure.store` / `start` in every unit, also where the
  * binding is stored and `work` adopts nothing, where PostgreSQL's adapter writes nothing. So the unit always takes
  * the slot after the head it read. A block that an earlier process of this deployment had sent and that the server
  * had not yet taken was sent for that slot or an earlier one: once the mark's unit has landed it cannot land any
  * more, and where it lands first, between this unit's opening read and its commit, this unit fails
  * `conflict-with-writer`, the start ends, and the next start reads what landed. Recovery and the cleaner run after
  * the unit (the design's 3.5): PostgreSQL has no such window, since a session that died keeps the advisory lock
  * until its transaction is decided.
  *
  * Where it cannot equal PostgreSQL:
  *
  *  - '''The unit's bound covers `work`.''' A unit of the engine commits within the engine's bound from its opening
  *    read (60 s in production). A `work` that returns later, by a slow validation of the payload root, fails the
  *    unit `unit-too-long`, and nothing is written: neither the binding it adopted nor the mark. PostgreSQL bounds
  *    such a pause by the role's idle-in-transaction timeout. The engine's contract says that the `work` of a unit
  *    blocks on nothing but its view; this `work` validates the payload root and enters the root lease, which
  *    waits for another body where the lease is of the exclusive kind. It is accepted here because the unit is a
  *    start's, made once before the service takes a request, with no other unit of the process beside it: nothing
  *    waits in the engine's queue behind it. This port's unit stays a unit of `engine.write`, whose sentence stands
  *    as it was; the entry of the engine whose sentence admits such work, `engine.writeHolding`, is the one that
  *    the start of a serving storage and the units of `Metadata` run through ([[ClickHouseStartup]],
  *    [[ClickHouseUnits]]).
  *  - '''`observe` reads one state''', where PostgreSQL reads each of the four as it is committed when it is read.
  *  - '''The layout is one row''' and its history one number: there is no ledger whose prefix could be compared,
  *    and `migrate` is not one unit with the making of the tables. Of two calls at once one writes the two rows
  *    and the other fails `conflict-with-writer` and, made again, finds the work done; nothing waits.
  *  - '''The store cannot be in PostgreSQL's half-states''' of an offline import without exactly one destination
  *    record, or of two bindings: each is one key. A row of them that is not what this storage writes is refused as
  *    the port names it (`migration-required`, `root-binding-invalid`).
  *  - '''The receipt has no guard of the store's own''' (owner decision Q303): it is kept by the rules of this
  *    storage, which has no other write of it, and by the privileges of the service's user. `observe` judges the
  *    row against the plan it holds; it cannot tell a row that was replaced by another well-formed one.
  *  - '''Nothing of the search index or of the accounts is prepared''' by this port, neither by its `migrate`
  *    nor by its `initialize`: it is the port over the root's rows alone, and the store it leaves is bound and has
  *    no layout of the account kinds or of the index. A storage that serves starts through [[ClickHouseStartup]],
  *    which makes the index's tables after this port's `migrate` and runs this port's unit of the binding with both
  *    preparations in it; what a cancelled caller of the unit sees differs there as well (the unit holds it).
  *  - '''A failure of the store''' is the engine's (`ponygirls.storage.StorageFailure` of the four classes,
  *    `ClickHouseFailure`, the failures of its queue and admission) or this storage's [[StoreRefusal]]; none is a
  *    failure of the JDBC runtime.
  *
  * `engine`: the engine of the process, over the store's database. `root`: the lease of the payload root under which
  * the service's units run.
  */
final class ClickHouseRootBinding(engine: ClickHouseEngine,root: RootLease) extends RootBindingStore:
  def observe(): IO[RootOwnershipState] = ClickHouseRootBinding.observe(engine,Some(root))
  def migrate(): IO[Unit] = migrate(_ => ())
  private[clickhouse] def migrate(check: WriteView => Unit): IO[Unit] =
    StoreLayout.readable(engine) *> engine.createTables(Nil) *> engine.write { view =>
      check(view)
      StoreLayout.settle(view)
    }
  def initialize(work: RootBindingUnit => Unit): IO[Unit] = unit(work,holding = false,payloadLayout = false)((_,_) => ())
  /** The unit of [[initialize]], with what a storage does in it beside the binding: the one implementation of that
    * unit, which the start-up port of a serving storage runs as well ([[ClickHouseStartup]]). `after` is called once,
    * when `work` has returned, inside the same entry of the root lease: with the unit's view, through which it reads
    * and writes in this unit, and with what the unit holds of the binding. When both have returned the root is
    * validated once more, as after the work of every unit that may write; only then is the mark of the start put and
    * the unit's block sent. What `after` returns is the unit's answer when the unit has committed; what it throws
    * fails the unit, which then wrote nothing.
    *
    * `holding`: whether the unit holds a caller that is cancelled once it runs, until it has been answered
    * (`engine.writeHolding`), as the start of a serving storage does; or lets such a caller go and runs to its end
    * behind it (`engine.write`), as this port's own `initialize` does, whose cases hold that. */
  private[clickhouse] def unit[A](work: RootBindingUnit => Unit,holding: Boolean,payloadLayout: Boolean)(after: (WriteView,ClickHouseRootBindingUnit) => A): IO[A] =
    def body(view: WriteView): A =
      val unit = ClickHouseRootBindingUnit.open(view,payloadLayout)
      val result = root.run { work(unit); after(view,unit) }
      // The root as it is now that the work has returned: before the unit's block is sent.
      root.validate()
      view.put(ManureRows.start(view.stamp))
      result
    StoreLayout.readable(engine) *> (if holding then engine.writeHolding(body) else engine.write(body))

object ClickHouseRootBinding:
  import ManureKinds.*
  private val Unlaid = RootOwnershipState(None,None,true,None)
  /** What [[RootBindingStore.observe]] answers over `engine`: under `lease` as a start observes its store, and
    * without one as a caller does that holds no payload root. */
  private[manure] def observe(engine: ClickHouseEngine,lease: Option[RootLease]): IO[RootOwnershipState] =
    observe(engine,lease,_ => ())
  private[clickhouse] def observe(engine: ClickHouseEngine,lease: Option[RootLease],check: ReadView => Unit): IO[RootOwnershipState] =
    def under(body: => RootOwnershipState): RootOwnershipState = lease.fold(body)(_.run(body))
    StoreLayout.readable(engine).flatMap {
      case false => IO.blocking(under(Unlaid))
      case true => engine.read(view => under { check(view); observed(view) })
    }
  /** The four reads of an observation, one statement, judged in the order of `PostgresRootSql.observe`. */
  private[clickhouse] def observed(view: ReadView): RootOwnershipState =
    val found = view.getAll(List(Root -> DestinationKey,Root -> BindingKey,Root -> ReceiptKey,Root -> ClickHouseTransfer.Key),List(KeyRange(Artifact,"",None,1,reverse = false)))
    val record = found.rows(0).map(ManureRows.destination)
    val bound = found.rows(1).map(row => RootBinding.decode(ManureRows.binding(row)))
    val empty = found.ranges(0).isEmpty
    RootOwnershipState(record,bound,empty,found.rows(2).map(ManureRows.receipt),ClickHouseTransfer.owner(found.rows(3)))

/** The binding inside the unit of [[ClickHouseRootBinding.initialize]]: read once, when the unit opened, and from
  * then on the unit's own. */
private final class ClickHouseRootBindingUnit(view: WriteView,private var binding: Option[Array[Byte]]) extends RootBindingUnit:
  /** Whether the unit's work asked for the binding, by either call. */
  private var asked = false
  def adopt(adopted: RootBinding): Unit =
    asked = true
    if binding.isEmpty then
      val bytes = adopted.bytes
      view.put(ManureRows.binding(bytes))
      binding = Some(bytes)
  def stored: Option[Array[Byte]] =
    asked = true
    binding.map(_.clone)
  /** What the work of this unit accepted of the binding, for the fence ([[RootAccepted]]): the binding's row as
    * the unit holds it now, read or adopted, or that the store has none; and none at all where the work asked for
    * the binding by neither call. */
  def accepted: Option[Option[Row]] = Option.when(asked)(binding.map(ManureRows.binding))
private object ClickHouseRootBindingUnit:
  import ManureKinds.*
  /** The unit over a store that `migrate` laid out, with the binding as the unit's state holds it.
    * @throws StoreRefusal `store-not-laid-out` where the layout's row is absent, `store-layout-unknown` where it is
    *   another build's */
  def open(view: WriteView,payloadLayout: Boolean): ClickHouseRootBindingUnit =
    val found = view.getAll(List(Layout -> LayoutKey,Root -> BindingKey),Nil).rows
    def unlaid: Nothing = throw StoreRefusal(StoreRefusal.Reason.NotLaidOut)
    if payloadLayout then StoreLayout.payloadLaidOut(found(0),unlaid) else StoreLayout.laidOut(found(0),unlaid)
    new ClickHouseRootBindingUnit(view,found(1).map(ManureRows.binding))
