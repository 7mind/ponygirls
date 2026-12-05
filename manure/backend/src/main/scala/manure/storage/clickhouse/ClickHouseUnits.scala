package manure.storage.clickhouse

import cats.effect.IO
import manure.storage.RootLease
import ponygirls.clickhouse.ClickHouseEngine

/** The units of work of Manure's storage on ClickHouse: the unit in which every member of [[manure.Metadata]] runs on
  * this store. It is the port's `transaction` and `read` over the storage's own view of a unit ([[WritingUnit]],
  * [[ReadingUnit]]); the members of the port are views of those by groups of members, and come with the slices that
  * build them. Nothing extends `Metadata` yet, and no configuration selects this storage.
  *
  * What keeps each sentence of the port about a unit:
  *
  *  - '''"`body` is synchronous and runs once, under the validated root lease."''' A unit of work is one unit of the
  *    engine, and its `work` runs once, on the engine's thread of the unit, inside `root.run`: the root is validated
  *    when the work begins, and nothing of the work runs on a root that was replaced under its path. In a unit that
  *    may write the root is validated once more when the work has returned, before the unit's block is sent: a root
  *    replaced while the work ran writes nothing. With the lease of the shared kind no statement of a unit is made
  *    inside a monitor of the process, and the works of several units are inside the lease together; with the
  *    exclusive kind a work waits for the work in progress, a reading unit's included.
  *  - '''"Units that may write take effect one after another."''' In the process they wait in the engine's one
  *    queue and run one at a time, each on the state the one before it left. Between processes nothing waits: of two
  *    units that read the same head one commits, and the other fails `conflict-with-writer` and nothing of it
  *    exists. Every unit is submitted to the engine alone, never as a member of a group: its work runs once, and a
  *    unit the engine could give back to be submitted again does not arise.
  *  - '''"A unit of work that only reads ... each call answers from one state; where the store can, the unit waits
  *    for no unit that writes."''' It is a unit of the engine that only reads: every call answers from the state at
  *    the head it opened at, it does not wait in the writers' queue, and it is not fenced. It leaves nothing behind.
  *  - '''A unit that runs holds its caller.''' A transaction of PostgreSQL cannot be left once it runs. Here a
  *    writing unit is `engine.writeHolding`: a caller cancelled while its unit waits withdraws it, and it never
  *    runs; a caller cancelled once the unit runs is held until the unit has been answered. So the gate that the
  *    caller holds for an artifact operation is not given back while the unit's work and its file work go on, and
  *    a file that the work opened is still its caller's to close. A reading unit is `engine.read`, whose caller
  *    waits for a work that runs as well.
  *  - '''"A unit of work fails with what `body` threw, and then nothing of it exists."''' The engine commits nothing
  *    of a unit whose work threw. The store's own failures are the engine's, passed on as they are: the four classes
  *    of `ponygirls.storage.StorageFailure`, the engine's `ClickHouseFailure`, and the `RuntimeFailure` of its queue
  *    and of its readers' admission (`admission-full`, `admission-timeout`, `runtime-closed`: the unit did not
  *    start). This storage's own refusal is [[StoreRefusal]]: here the fence's.
  *  - '''The fence''' ([[RootFence]]; `RootMigrationStore`: "no unit of work that may write ... takes effect for a
  *    process whose start observed the store without that receipt"). The first use of a writing unit reads the two
  *    rows of `manure.root` at the unit's head and compares them with what the process's start accepted
  *    ([[UnitRows]]): where they differ the unit fails `root-binding-changed` and wrote nothing. A storage whose
  *    start has not ended its unit of the binding has accepted nothing and runs no writing unit at all.
  *  - '''What a unit read and wrote''' of the store's own rows is kept for the unit and for no longer
  *    ([[UnitRows]]): a row is read once in a unit.
  *
  * Where it cannot equal PostgreSQL:
  *
  *  - '''A unit is bounded as a whole.''' A unit that may write commits within the engine's bound from its opening
  *    read (60 s in production), its work and the file work inside it included, and a read is admitted until then:
  *    `unit-too-long`, with nothing of the unit existing. PostgreSQL bounds each statement and each pause between
  *    two. A unit also changes at most one block of rows: `unit-too-large`.
  *  - '''The work holds the writers' queue.''' While a writing unit's work runs, its file work included, no other
  *    unit of the process that may write runs, and a unit that waits behind it longer than the queue's time fails
  *    `admission-timeout`. On PostgreSQL such a unit waits at the advisory lock, inside its transaction.
  *  - '''A unit that only reads sees one state''' in all its calls, and with the shared lease runs beside the units
  *    that write, where PostgreSQL's waits for the unit before it and reads each statement's own state.
  *  - '''The root is validated twice''' in a unit that may write; PostgreSQL validates it when the body begins.
  *  - '''No sample of clients, a fence:''' a server that still runs on a store whose root identity is being migrated
  *    is not refused the migration's commands; it fails its next unit that may write.
  *
  * `engine`: the engine of the process, over the store's database. `root`: the lease of the payload root under which
  * the service's units run. `fence`: what the process's start accepted, which the storage's start-up port fills.
  */
private[clickhouse] final class ClickHouseUnits(engine: ClickHouseEngine,root: RootLease,fence: RootFence):
  /** A unit of work that may write. `work` runs once, inside the root lease; its argument is not used after it
    * returns.
    * @throws IllegalStateException (in the effect) in a storage whose start has not ended its unit of the binding
    * @throws StoreRefusal (in the effect) `root-binding-changed` where the fence refuses the unit */
  def transaction[A](work: WritingUnit => A): IO[A] = engine.writeHolding { view =>
    val result = root.run {
      val rows = UnitRows.writing(view,fence)
      val result = work(new WritingUnit(rows))
      rows.verify()
      result
    }
    // The root as it is now that the work has returned: before the unit's block is sent.
    root.validate()
    result
  }
  /** A unit of work that only reads. `work` runs once, inside the root lease; its argument is not used after it
    * returns. */
  def read[A](work: ReadingUnit => A): IO[A] = engine.read(view => root.run(work(new ReadingUnit(UnitRows.reading(view)))))

/** One unit of work of the storage that only reads: the store's own rows as the unit has them. */
private[clickhouse] final class ReadingUnit(val rows: UnitRows)

/** One unit of work of the storage that may write: the store's own rows as the unit has them. */
private[clickhouse] final class WritingUnit(val rows: UnitRows)
