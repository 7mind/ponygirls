package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.util.concurrent.{ArrayBlockingQueue, CompletableFuture, RejectedExecutionException, ThreadPoolExecutor, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import cats.effect.std.{Dispatcher, Semaphore}
import ponygirls.runtime.{Admission, AdmissionConfig, RuntimeFailure}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** Everything an engine needs; all fields required.
  *
  * @param statements the bounds of every statement
  * @param units the bounds of a unit of work
  * @param writers the queue of writing units: its `maxActive` is 1 (one unit at a time per process), `maxQueued` units
  *   wait in arrival order, and one that waited `queueTimeout` fails `admission-timeout`
  * @param readers how many reading units and staging calls run at once, and how many wait
  * @param connectTimeout how long a connection attempt may take
  * @param maxAnswerBytes the largest answer body the client accepts: the bound for an answer of data, by which
  *   several reads in one statement are bounded as well ([[ReadLimits]]). The reads of the engine's own have bounds
  *   of their own and are not held to it, whichever is larger: the definitions of the tables it starts on
  *   ([[TableCheck]]) and the recorded floor ([[Floor.read]]), so that an engine with a small bound here starts
  *   on a store that is laid out as it should be; and the reads of the protocol, so that it opens its units, checks
  *   its chain and resolves its commits: the opening read, the clock, the floor's statement after a read and a
  *   pass's own read ([[Statements.OneRowAnswer]], 128 bytes), the read-back of a slot ([[Statements.SlotAnswer]],
  *   4 096), a slot read with the floor ([[Floor.HeldBytes]], 1 024), a page of the chain ([[Statements.pageAnswer]]:
  *   46 bytes for each of [[UnitLimits.chainPage]] headers, 460 128 in production), and the engine's own row as a
  *   pass's unit and a unit that records a stage whose age passes read it at their snapshot
  *   ([[Floor.RowBytes]], 410). A refusal of
  *   the server is told whatever this bound, by its status and its code
  *   ([[HttpWire]]). A collection pass's own reads are not held to it either: whether its user may delete, its
  *   counts and its looks at the server's list by their form (128 bytes), its counts by kind under a bound for the
  *   names of a store's kinds ([[Collecting.KindsAnswer]], 65 536). What is held to it is every read of data: a
  *   key, a range, several reads, a staged read and an adapter's statement
  * @param collection the bounds of collection: how far behind the server's clock a pass removes, and how old a stage
  *   may be recorded. The horizons bind every engine over a store, whether it runs passes or not
  */
final case class EngineConfig(endpoint: Endpoint, statements: StatementLimits, units: UnitLimits, writers: AdmissionConfig, readers: AdmissionConfig,
  connectTimeout: FiniteDuration, maxAnswerBytes: Long, collection: CollectionLimits = CollectionLimits.production) {
  def validate(): Unit = {
    endpoint.validate()
    statements.validate()
    units.validate()
    collection.validate(units)
    writers.validate()
    readers.validate()
    require(writers.maxActive == 1, "writing units run one at a time")
    require(writers.maxQueued >= 1, "invalid writer queue")
    // What a block is given on the server after its constraints is at least the engine's bound on a statement.
    require(statements.serverSeconds <= ControlTable.PublicationSeconds, "the server's bound on a statement is beyond what the deduplication window allows a block")
  }
}
object EngineConfig {
  /** The production bounds for a server at `endpoint`: 20 s per statement on the server and 25 s on the client, a unit
    * duration of 60 s, 64 waiting writers, 8 readers at once. */
  def production(endpoint: Endpoint): EngineConfig = EngineConfig(endpoint, StatementLimits(20, 25.seconds), UnitLimits.production,
    AdmissionConfig(1, 64, 30.seconds), AdmissionConfig(8, 64, 30.seconds), 5.seconds, ProductionAnswerBytes)
  /** The largest answer body the client of a production engine accepts. */
  val ProductionAnswerBytes: Long = 64L * 1024 * 1024
}

/** A storage engine over one database of one self-hosted, non-replicated ClickHouse server: units of work that commit
  * by one block into `control` (design section 5).
  *
  * What it guarantees, in the design's terms:
  *  - '''Atomic.''' A writing unit's row versions and its header are one block of one part (I1): every reader sees all
  *    of them or none, and a crash of the server or of this process leaves all or none (5.3).
  *  - '''Isolated.''' Every unit reads one state, the one at the head it opened at (I4). A writing unit's block names
  *    that head as its `prev` and is sent first for the slot after it, and for the next slot only after it was
  *    acknowledged and its slot read back empty (I6): under the protocol's assumptions at most one of two units that
  *    read the same head commits, in this process or any other (the README's "The commit protocol"). What the
  *    other's caller is told depends on what resolved its call: `conflict-with-writer` where its block was
  *    acknowledged and a read
  *    of its slot showed the other header while the caller waited, the class of a constraint's refusal where the
  *    server refused the block, or `outcome-unknown`, as where its deadline passed before the unit was resolved.
  *  - '''Ordered.''' In this process, units that may write run one at a time, in the order they arrive, each after the
  *    one before it is resolved. Units that only read do not wait for them.
  *  - '''Durable''' against a crash of the server process when [[write]] succeeds (the block is acknowledged and read
  *    back; the table syncs every part that an `INSERT` writes). Power loss: an acceptance run on demand (the
  *    README's "Power loss").
  *  - '''Fenced.''' The server refuses a block of a writer it does not know since its start, of a unit older than the
  *    bound, or after a lease the unit relied on ended (I7).
  *
  * What it does not: nothing waits between processes; a unit can fail although its `work` succeeded
  * ([[ClickHouseFailure]] says with what, and what holds after each failure); after `outcome-unknown` the caller does
  * not learn the outcome from this call.
  */
final class ClickHouseEngine private (client: ClickHouseClient, config: EngineConfig, queue: WriteQueue, writer: Writer, reader: Reader,
  stager: Staging, readers: Admission, fault: FaultLatch, collector: Collector, passes: Semaphore[IO], pace: Pace, tables: TableCheck, window: Int) {

  /** Ends once the engine has raised its fault, and not before. The fault has three causes:
    *  - the log contradicts an invariant of the design (a broken chain of headers, a head that moved backwards, two
    *    headers in a slot). A state of the store: an engine opened anew over it fails the same way, until the store
    *    is repaired;
    *  - something was thrown inside the engine after a unit's block was sent, so that this engine cannot say what
    *    became of the unit: its caller is told `outcome-unknown`, and no unit may follow one that is not resolved
    *    (design 5.2). A state of this engine and not of the store: the unit is whole in the log or absent, as after
    *    a crash of the process (5.3), and an engine opened anew reads the head, checks the chain and serves;
    *  - the engine read a stamp of the server's clock that is earlier than one it had read before, by more than a
    *    tenth of a second: the clock was stepped back under it ([[ServerClock]]; owner decision Q317). A state of
    *    this engine as well: the units it has open carry stamps of a clock that is no longer the server's. An
    *    engine opened anew reads the clock as it is and serves.
    * From then on every unit that starts fails `store-fault` ([[ClickHouseFailure.Kind.Fault]]), and no block of a
    * unit that is open passes the look at the handoff ([[ServerClock]]). Nothing is to
    * be continued from the engine: the service stops (design 5.2 step 1). The engine ends nothing itself; a service races
    * this with its serving and ends with the failure, whichever unit met the fault, a request's or its own. */
  def faulted: IO[Unit] = IO.fromCompletableFuture(IO(fault.whenRaised.thenApply[Unit](_ => ())))

  /** A unit of work that may write. `work` runs once, on a thread of the engine, after every writing unit that arrived
    * before it is resolved; it must not block on anything but this view and must end.
    *
    * Succeeds with the result of `work` once the unit's block is committed and read back, or at once when `work` wrote
    * nothing (no slot is taken). Fails with what `work` threw (nothing is committed); with a failure of the store, which
    * is a `ponygirls.storage.StorageFailure` of one of the four classes every storage port names (`outcome-unknown`,
    * `conflict-with-writer`, `unit-too-long`, `unit-too-large`) or the engine's own [[ClickHouseFailure]];
    * or with the queue's `RuntimeFailure` (`admission-full`,
    * `admission-timeout`, `runtime-closed`: the unit did not start). Once the unit's block was sent, the only failures
    * are those that say what became of it: the storage failures, `outcome-unknown` among them, `lease-ended` and
    * `store-unavailable`. Nothing else that goes wrong then reaches the caller as anything else.
    * A caller that is cancelled while its unit waits withdraws it, and so does one cancelled while the unit arrived: a
    * withdrawn unit leaves the queue and never runs. Once the unit runs, it runs to its end.
    */
  def write[A](work: WriteView => A): IO[A] = write(work, IO.unit)

  /** [[write]] with an effect that runs when the unit has arrived in the queue and before its caller can be cancelled
    * again: units run in the order in which their arrivals ended. */
  private[clickhouse] def write[A](work: WriteView => A, arrived: IO[Unit]): IO[A] = own(work, arrived)

  /** A unit of the engine's own, which reads and writes what no adapter does (the floor): queued, run and committed
    * as every unit that may write. */
  private def own[A](work: UnitView => A, arrived: IO[Unit]): IO[A] = IO.uncancelable { poll =>
    IO {
      // No unit runs on tables this engine has not verified: a start has done so in `createTables`, and then this sends nothing.
      val ticket = new Ticket[A](answer => { tables.verify(Nil, made = false); writer.run(work, answer) }, () => queue.closing)
      queue.enqueue(ticket)
      ticket
    }.flatMap { ticket =>
      val turn = IO.fromCompletableFuture(IO.pure(ticket.started)).void.timeoutTo(config.writers.queueTimeout, IO.unit) *>
        IO(queue.withdraw(ticket)).flatMap(withdrawn => IO.raiseWhen(withdrawn)(RuntimeFailure(WriteQueue.Timeout)))
      // The withdrawal is registered before the wait can be cancelled: a cancellation that came while the unit arrived
      // is seen at the poll, and its unit must not run for a caller that is gone.
      arrived *> poll(turn *> IO.fromCompletableFuture(IO.pure(ticket.answer))).onCancel(IO(queue.withdraw(ticket)).void)
    }
  }

  /** Units waiting for their turn in the writers' queue. */
  private[clickhouse] def waiting: Int = queue.waiting

  private val held = new AtomicInteger(0)

  /** A unit of work that may write and that holds its caller while it runs. It is [[write]] in what it guarantees, in
    * when it succeeds and in every failure; it shares the writers' queue with the units of [[write]], in the one order
    * of their arrivals. Two things are its own.
    *
    * '''A cancelled caller.''' A caller that is cancelled while its unit waits withdraws it, and so does one cancelled
    * while the unit arrived, as with [[write]]: a withdrawn unit leaves the queue and never runs, and the cancellation
    * waits for nothing. A caller that is cancelled once its unit runs is held: its cancellation ends when the unit has
    * been answered, at the instant at which a caller that was not cancelled would have had its answer, and not
    * before. That is when the unit's block is committed and read back, or at once when `work` wrote nothing; when
    * the unit failed; and for a commit in doubt at the unit's deadline, where the answer is `outcome-unknown`. The
    * answer itself is dropped, as a cancellation drops every result: the unit is whole in the store or absent, as
    * the answer said, and this caller has not learned which. So what a caller holds for its unit (an exclusion of
    * its process, the place where `work` leaves what it opened) it still holds when `work` has returned and the unit
    * is decided for it, and `work` never runs behind a caller that is gone. With [[write]] such a caller is let go
    * at once, while its unit runs to its end.
    *
    * '''What `work` may block on.''' Beside its view: the work of its adapter that belongs inside the unit (files it
    * writes, hashes or removes), and the entry of an exclusion of the adapter's process, provided that nothing which
    * holds that exclusion waits for a unit of this engine that may write. All of it is part of the unit. It counts in
    * the unit's duration, which runs from the opening read: a unit that has written and whose `work` returns after
    * it fails `unit-too-long`, and nothing of it exists. And it holds the writers' queue, as the unit's statements
    * do: no other unit that may write runs in this process meanwhile, and one that waits behind it for the queue's
    * time fails `admission-timeout`. `work` must end: nothing interrupts it, neither a cancellation nor the closing of
    * the engine, which waits for it.
    */
  def writeHolding[A](work: WriteView => A): IO[A] = writeHolding(work, IO.unit)

  /** [[writeHolding]] with an effect that runs when the unit has arrived in the queue and before its caller can be
    * cancelled again, as [[write]] has one: units run in the order in which their arrivals ended. */
  private[clickhouse] def writeHolding[A](work: WriteView => A, arrived: IO[Unit]): IO[A] = IO.uncancelable { poll =>
    IO {
      // As for every unit that may write: none runs on tables this engine has not verified.
      val ticket = new Ticket[A](answer => { tables.verify(Nil, made = false); writer.run(work, answer) }, () => queue.closing)
      queue.enqueue(ticket)
      ticket
    }.flatMap { ticket =>
      // Set once this caller has taken its unit out of the queue: such a unit never runs, and nothing answers it.
      val gone = new AtomicBoolean(false)
      val withdraw = IO { if (queue.withdraw(ticket)) gone.set(true); gone.get }
      val turn = IO.fromCompletableFuture(IO.pure(ticket.started)).void.timeoutTo(config.writers.queueTimeout, IO.unit) *>
        withdraw.flatMap(withdrawn => IO.raiseWhen(withdrawn)(RuntimeFailure(WriteQueue.Timeout)))
      // The caller waits for an answer of its own, which the unit's answer completes: a cancellation ends the caller's
      // and leaves the unit's to the unit, which completes it when it is decided for its caller, and not before.
      val answer = IO.fromCompletableFuture(IO {
        val own = new CompletableFuture[A]()
        ticket.answer.whenComplete((value, error) => if (error == null) own.complete(value) else own.completeExceptionally(error))
        own
      })
      val answered = IO.async_[Unit] { resume => ticket.answer.whenComplete((_, _) => resume(Right(()))); () }
      // A unit that its caller cannot withdraw runs or has run, or the closing queue refused it: its answer comes.
      val hold = withdraw.flatMap(withdrawn => if (withdrawn) IO.unit else IO(held.incrementAndGet()) *> answered.guarantee(IO(held.decrementAndGet()).void))
      arrived *> poll(turn *> answer).onCancel(hold)
    }
  }

  /** Callers of [[writeHolding]] that were cancelled while their units ran and are held until those are answered. */
  private[clickhouse] def holding: Int = held.get

  /** A unit of work that only reads: it does not wait for writing units and holds none back. `work` sees one state
    * (see [[ReadView]]). Fails with what `work` threw, with the storage failure `unit-too-long` (a read's, as
    * [[ReadView]] says), with a [[ClickHouseFailure]], or with the readers'
    * admission failure. */
  def read[A](work: ReadView => A): IO[A] = readers.run(IO.blocking { tables.verify(Nil, made = false); reader.run(work) })

  /** Staging outside a unit of work and outside the writers' queue (design 5.7). One call reads the server's clock
    * once, where `work` first opens a stage (again where it next opens one, if that reading had no answer), for the
    * ids of every stage it opens ([[Staging]]): a `Staging` is
    * used inside the call it was given to, and not kept for another. */
  def staging[A](work: Staging => A): IO[A] = readers.run(IO.blocking(work(stager.call())))

  /** Creates `incarnation`, `control` (its `not_stale` bound is the engine's unit duration) and the staged tables in
    * the endpoint's database, which must exist, and verifies that each of them is the table its statement makes
    * ([[TableCheck]]). A service calls it at every start, before its first unit.
    *
    * Tables that exist are left as they are, and one that is not the engine's refuses the start: `store-layout`
    * ([[ClickHouseFailure.Kind.Layout]]), before any unit, with nothing written to it. The definitions are read by one
    * statement after the tables' own, once for a table and an engine: a call that declares tables this engine has
    * verified already sends their `CREATE TABLE IF NOT EXISTS` and no read of a definition. The last statement of
    * every call reads what collection recorded in the store, and a store whose rules this engine cannot keep is
    * refused the same way ([[Floor.check]]). An engine whose `createTables` was
    * not called verifies `control` and `incarnation` before a unit runs, reading or writing, and creates nothing.
    *
    * Several statements: not atomic (design 6, P5). Fails `store-unavailable` when the server did not answer one of
    * them or refused it (with the server's exception code). */
  def createTables(staged: List[StagedTable]): IO[Unit] = IO.blocking {
    val statements = ControlTable.incarnation :: ControlTable.control(config.endpoint.database, config.units.duration.toSeconds.toInt, window) :: staged.map(_.create)
    statements.foreach { text =>
      client.command(Statement(text, Nil, Nil, Payload.Alone)) match {
        case Answer.Done(_) => ()
        case other => throw Statements.unavailable(other)
      }
    }
    tables.verify(staged, made = true)
    // A store that a collection pass has left its floor in: this engine keeps its rules, or refuses it here.
    Floor.check(Floor.read(client), config.units)
  }

  /** Which of the engine's two tables, `control` and `incarnation`, are in the endpoint's database: neither, both,
    * or one, and which ([[EngineTables]]). One statement over `system.tables`, which shows a service's user the
    * tables of its own database. It makes nothing and writes nothing. For an adapter whose port states what a store
    * answers that was never laid out, where no unit can be asked: on a database without the tables a unit of an
    * engine whose `createTables` was not called fails `store-unavailable`, and `createTables` would make them.
    *
    * It answers by the tables' names and, but for one state, verifies nothing: a table of one of the two names
    * that is not the engine's is told as there, and refused where an engine verifies it
    * (`store-layout`, [[TableCheck]]). Where one of the two is there and the other is not, the answer says which:
    * with either missing a unit fails `store-unavailable`, and `createTables` would make the one that is missing
    * and leave the other; whether that is right for a `control` that has lost its `incarnation` is the adapter's to
    * say. The answer is of the instant of the statement; another process's start may make the tables after it.
    *
    * The one state: `incarnation` there and `control` not. There a start would make `control` first and refuse an
    * `incarnation` that is not the engine's only then, so that a caller who was told of a database without the log
    * would be told `store-layout` once that start had been refused. So the question judges this `incarnation`
    * itself, by the comparison a start makes of the table and one statement more, the read of its definition, and
    * fails `store-layout` where it is not the engine's own; nothing is made by that, and nothing counts as verified
    * for a start.
    *
    * Fails `store-unavailable` when the server did not answer a statement or refused it (with the server's
    * exception code: 81 where the database does not exist, 60 where `incarnation` went between the two statements). */
  def laidOut: IO[EngineTables] = IO.blocking {
    client.bounded(TableCheck.present, Statements.OneRowAnswer)(row => EngineTables(row.whole("control") != 0, row.whole("incarnation") != 0)) match {
      case Answer.Done(Vector(present)) =>
        if (present.incarnation && !present.control) tables.alone()
        present
      case other => throw Statements.unavailable(other)
    }
  }

  /** One collection pass (the Chronicle design's section 3): removes what no unit that is still in use can read.
    *
    * What a pass does, in order. Before anything else it asks the server whether its user holds what its deletes
    * need: `ALTER DELETE` on `control` and on each staged table it would collect, and `SELECT ON system.mutations`
    * (one statement, which writes nothing). A user that lacks one is refused with [[CollectionNotPermitted]], which
    * names what is missing: no floor is recorded, no slot is taken, no delete is sent. A service's own user at the
    * managed provider is such a user, and has to be (the README's "Who can run a pass").
    *  1. The floor. One unit of this engine reads the head, the server's clock and the recorded floor, and takes as
    *     the floor the newest header whose stamp is older than the horizon ([[CollectionLimits.horizon]]: a unit's
    *     header carries its opening read, a void header the reading of the close's round that sent it).
    *     When that is above the recorded floor it writes the engine's row with it, its only write. A pass over
    *     staged tables also writes the stage floor in that row, at every pass and never lower than it is recorded
    *     ([[Floor.stages]]): the instant before
    *     which the rows of stages that nothing names are a pass's to remove. So a pass that moves no floor and
    *     collects no staged table takes no slot, and the unit of one over staged tables takes one where it commits. From
    *     the unit's slot on a writer whose check of the chain breaks at or below the floor goes on from the floor's
    *     header, and every unit that records a stage whose
    *     age passes reads the stage floor.
    *  2. The rows of `control` at the recorded floor, for each bucket of its keys
    *     ([[CollectionLimits.versionsPerDelete]]): the row versions that a newer version at or below the floor
    *     supersedes, then the
    *     deletes that are the only version of their key at or below the floor; and last the headers below the floor.
    *  3. The staged tables among `staged` that declare what names their stages ([[StagedTable.named]]): the rows of
    *     the stages that no version left in `control` names and that were opened before a recorded stage floor,
    *     decided by the server after the unit that recorded it committed ([[Collector.remove]], with why no row
    *     then names a stage whose rows are gone). A table without a declaration is left as it is.
    * Each delete is an `ALTER TABLE … DELETE` that the pass counts by its own condition, sends when the count is not
    * nothing, and waits for by the server's list of unfinished deletes before it sends the next.
    *
    * What units are promised beside a pass and after it. What a unit whose head is not below a recorded floor is
    * answered, [[ReadView]] says, with its proviso. The deletes go in the order of step 2 (as one statement, which
    * removes part after part, a reader between
    * two parts got the deleted row back: `CollectionSuite`). A unit that opened before the floor moved is a unit like
    * any other: where it writes, its block is sent first for the slot after its head, and where another commit holds
    * that slot, the floor's unit of a pass in another process included, the unit does not commit, and what its
    * caller is told depends on what resolved the call (`conflict-with-writer` where the block was acknowledged and a
    * read of the slot showed the other header while the caller waited; the class of a constraint's refusal where the
    * server refused the block; `outcome-unknown`, as where its deadline passed before the unit was resolved). In one
    * process the floor's unit waits its turn in the writers' queue. The horizon is there to keep the floor behind
    * the heads of the units that still read, and is no fence. A read gives a unit rows of the store only where a
    * check of the
    * recorded floor found no floor above the unit's head, in the read's own statement for `control`'s rows and by a
    * statement after a staged read and an adapter's statement, and a read that this check refuses fails
    * `unit-too-long` (owner decision Q317; the README's "Every read checks the floor"). A read that the server
    * evaluates after the unit's deadline fails `unit-too-long`, and so does a commit that would begin after the
    * unit's duration, as before collection; the duration bounds no `work`.
    *
    * What is safe. A pass may end anywhere, by a failure, by its process or by the server being killed: the floor is
    * recorded before anything below it goes, a delete that the server began goes on by itself when the server is
    * back, and the next pass waits for it, counts again and sends what is left. Two passes at once, in one process
    * or two, are each safe at the floor that their own unit recorded or read, and need not do the same work: their
    * floors are units, ordered by their slots, each pass sends its deletes at its own floor and below its own stage
    * floor, and a delete of what is gone removes nothing. A collected slot is kept empty by the server's check of
    * the head and not by its token: the server lets
    * go of the tokens of a part that a delete left without a row, and a unit's block or a void header for such a
    * slot is refused where the server judges it, a floor being a header above the slot; a block
    * that was judged before the head moved and is published after the token went is refused by nothing (the
    * README's "What remains believed", the first entry).
    * A pass collects only with a horizon of at least twice the stale bound of the table, which it holds against
    * the table the engine verified where it started (`store-layout` otherwise, before a floor is recorded). A unit
    * that reads its slot empty beside a floor above it is not told that it is absent. The one account of all this,
    * with what was measured and what remains believed of the server's clock, is the README's "Collection" ("The
    * life of a slot's token, and what keeps a collected slot empty"; "What remains believed").
    *
    * Fails with [[CollectionNotPermitted]] as said above; `store-unavailable` when a statement of the pass had no
    * answer or the server refused it (with the server's exception code: 497 when a privilege was withdrawn while the
    * pass ran), `store-layout` as [[ClickHouseFailure.Kind.Layout]] says, `store-fault` as
    * every unit; and with what its floor's unit failed with, but for `conflict-with-writer`, after which the
    * unit is made again ([[CollectionLimits.floorAttempts]] times in all) and the pass then goes on at the floor that
    * is recorded. A pass over staged tables writes at every pass, so its unit fails as a writing unit does:
    * `store-unavailable` once for the first such pass after a restart of the server, by an engine whose writer
    * registered before the restart and has sent no block since (its block is refused `registered`; the pass is run
    * again, and its unit registers anew). An engine whose writer holds no registration registers before its unit
    * opens, and is not refused so. A delete that the server cannot
    * finish does not fail the pass: a wait ends the failed ones as [[Collector]]'s `quiet` says,
    * and the pass says so ([[Collected.ended]]).
    *
    * Cost. Every delete rewrites each part of its table that holds a row to remove, whole, and the disk needs room for
    * the largest such part a second time. Passes of one engine run one at a time; a call waits for the one before it.
    *
    * For whoever schedules it. A pass runs its removal as one blocking call and has no stop. Each wait of the pass
    * for a table's unfinished deletes to end, the wait before the table's first delete and the wait after each
    * delete the pass sends, has [[CollectionLimits.deleteWait]] for its cutoff, which is no bound on the clock
    * ([[Collector]]'s `quiet` has what a wait answers at each look). After its `Ended` or `Running` the table gets
    * no further delete of this pass and is reported under [[Collected.ended]] or [[Collected.unfinished]], and the
    * pass goes on with the next table. A table has no bound of its
    * own: `control` takes up to two deletes for each bucket and one for
    * its headers, a staged table up to one for each bucket, and each table at most one wait more than its deletes.
    * Cancelling the call while it removes is answered when the removal has returned, whether or not every delete was
    * sent. Closing the engine waits for no pass: it waits for
    * the writing unit that runs and for the reading units and staging calls that were admitted
    * ([[ClickHouseEngine.resource]]), and then closes the client, also under a pass that still removes. Run as a process of
    * its own beside one that writes all the time, the floor's unit can lose its slot every time it is made; the
    * pass then removes at the recorded floor and moves none (`floorConflicts` says how often): the process that
    * writes, where the floor's unit waits its turn, is the place for the pass that must move the floor. The unit of
    * a pass over staged tables takes a slot where it commits: a writing unit that read its head before that commit
    * and sends its block after it does not commit, as beside any other writer, and what its caller is told depends
    * on what resolved the call (above: `conflict-with-writer`, the class of a constraint's refusal, or
    * `outcome-unknown`);
    * and a pass that fails `store-unavailable` after a restart of the
    * server is run again (above). [[Collected.stageFloor]] is the stage floor the pass went by, which
    * another pass may have raised since: one that is ahead of
    * the server's clock means that no stage whose opening stamp is read while the clock is behind it is recorded
    * by a unit whose head has it.
    */
  def collect(staged: List[StagedTable]): IO[Collected] = collectPass(staged, None, None)

  /** A pass guarded by a lease row ([[PassGuard]]). It looks before moving the floor, before each delete and
    * after the last (also when it sent none), and reports a guard found gone as [[Collected.guardLost]]. Each
    * delete carries the guard in its condition, which the server answers where it rewrites a part: a delete
    * sent while the guard held removes nothing in a rewrite that evaluates the condition after it lapsed.
    * A rewrite that already evaluated its condition ends as it began. The guard is not a handoff barrier on
    * its own: a successor settles deletes before serving. A successful settle has waited for earlier registered
    * deletes; a guarded delete of the previous holder registered after it removes nothing. An older engine's
    * pass carries no guard.
    */
  def collect(staged: List[StagedTable], guard: PassGuard): IO[Collected] = collectPass(staged, Some(guard), None)

  /** A pass with stronger admission and visibility proof for a caller that durably records its intent. The
    * effect runs at most once, after admission and a successful guard look, only when there is a delete to send.
    * It may use the writer queue, but must not collect on this engine or change the targets or their ownership.
    * Its failure stops the pass before any delete. A fresh guard look follows it before submission. The result
    * includes the pass's writes, as does [[CollectionInterrupted]] if an admitted pass fails.
    */
  def collectChecked(staged: List[StagedTable], guard: PassGuard, beforeFirstDelete: IO[Unit]): IO[CheckedCollection] =
    Dispatcher.sequential[IO].use { dispatcher =>
      IO(new CheckedProgress).flatMap { progress =>
        val mark = () => dispatcher.unsafeRunSync(IO { progress.effect = CollectionWrite.Unknown } *>
          beforeFirstDelete *> IO { progress.effect = CollectionWrite.Written })
        collectPass(staged, Some(guard), Some(CheckedPass(mark, progress))).attempt.flatMap {
          case Right(report) => IO.pure(CheckedCollection(report, progress.writes))
          case Left(reason) =>
            val writes = progress.writes
            IO.raiseError(if (writes.began) CollectionInterrupted(writes, reason) else reason)
        }
      }
    }

  private final class CheckedProgress {
    @volatile var floor: CollectionWrite = CollectionWrite.Unchanged
    @volatile var effect: CollectionWrite = CollectionWrite.Unchanged
    def writes: CollectionWrites = CollectionWrites(floor, effect)
  }
  private final case class CheckedPass(mark: () => Unit, progress: CheckedProgress)

  /** A service calls this after taking its lease and before serving. True when one look at the server's
    * list shows no unfinished collection delete and confirms visibility of `control` and all supplied staged
    * tables. The wait has one [[CollectionLimits.deleteWait]] cutoff and ends failed deletes, not other mutations. It requires
    * `SELECT ON system.mutations` and visibility (`SHOW TABLES`) of every target; missing privileges fail
    * with [[CollectionNotPermitted]]. The service must not serve if this returns false or fails, and must
    * refuse older binaries that do not settle by its own layout number.
    */
  def settleDeletes(staged: List[StagedTable]): IO[Boolean] = IO.blocking(collector.settle(config.endpoint.database, staged))

  /** The same wait, including `control`, with target names from a durable pass inventory. A name missing from
    * the visible catalog is accepted only with database-wide `SHOW TABLES` and a successful `EXISTS TABLE`
    * reporting absence. A table hidden by privileges is not settled.
    */
  def settleNamedDeletes(targets: List[String]): IO[Boolean] = IO.blocking(collector.settleNamed(config.endpoint.database, targets))

  /** The pass's read-only physical table check: `control`, `incarnation` and staged tables that declare what
    * names their stages. The same verifier and cache as [[collect]]; creates no table and writes no row.
    */
  def verifyCollectionTables(staged: List[StagedTable]): IO[Unit] =
    IO.blocking(tables.verify(staged.filter(_.named.nonEmpty), made = false))

  private def collectPass(staged: List[StagedTable], guard: Option[PassGuard], checked: Option[CheckedPass]): IO[Collected] = passes.permit.use { _ =>
    // A pass over staged tables records its stage floor in the floor's unit, before it looks at a staged row.
    val collects = staged.exists(_.named.nonEmpty)
    def floor(attempt: Int): IO[(Moved, Int)] = own(collector.move(_, collects), IO.unit).flatTap { moved =>
      IO { if (collects || moved.after > moved.before) checked.foreach(_.progress.floor = CollectionWrite.Written) }
    }.onError {
      case StorageFailure(StorageFailureClass.OutcomeUnknown, _) =>
        IO { checked.foreach(_.progress.floor = CollectionWrite.Unknown) }
    }.map(_ -> (attempt - 1)).recoverWith {
      case StorageFailure(StorageFailureClass.ConflictWithWriter, _) =>
        if (attempt < config.collection.floorAttempts) floor(attempt + 1) else IO.blocking(collector.recorded()).map(_ -> attempt)
    }
    for {
      start <- IO(pace.nanos())
      // First, and before anything is written: a user that cannot delete records no floor either.
      _ <- IO.blocking {
        if (checked.nonEmpty) collector.permittedWithMark(config.endpoint.database, staged)
        else collector.permitted(config.endpoint.database, staged)
      }
      // The staged tables a pass deletes from are the engine's, as the tables of every start are.
      _ <- verifyCollectionTables(staged)
      held <- IO.blocking(guard.forall(collector.guardHeld))
      collected <- if (!held) IO.blocking(collector.skipped((pace.nanos() - start).nanos)) else
        floor(1).flatMap { (moved, conflicts) =>
          IO.blocking(collector.remove(moved, conflicts, (pace.nanos() - start).nanos, staged, guard, checked.map(_.mark)))
        }
    } yield collected
  }
}
object ClickHouseEngine {
  /** An engine over its own HTTP client. Closing rejects new units, answers the units that still wait `runtime-closed`
    * without running them, lets the unit that runs end (a commit still in doubt is no longer resolved: its caller is told
    * `outcome-unknown`, and no unit follows it, design 5.2), then closes the client.
    *
    * How long closing takes: two waits, one after the other.
    *
    * The writer: until the unit that runs has ended. That is its `work`, which the engine does not interrupt, and at
    * most the statements of one undisturbed unit around it, each awaited for a statement's wait at the most (25 s in
    * production): the read of the definitions of the engine's two tables where the engine has not verified them, a
    * registration, the reading of the head and one page of headers before the `work`; the block and its read-back
    * after it. Nothing is repeated and no scan goes on: the opening of a unit that is still catching up with the
    * chain ends before its next statement (`runtime-closed`: its `work` has not run), and a commit in doubt before
    * its next attempt. The unit waits for nothing that another caller does: a `createTables` whose read of other
    * tables' definitions is in flight holds no lock ([[TableCheck]]).
    *
    * Then the readers: new reading units and staging calls are refused `runtime-closed`; those that were admitted
    * run to their end, each its `work` and the statements it makes. The engine bounds none of that but the wait for
    * each statement. */
  def resource(config: EngineConfig): Resource[IO, ClickHouseEngine] = for {
    _ <- Resource.eval(IO(config.validate()))
    wire <- Resource.make(IO.blocking(HttpWire(config.endpoint, config.connectTimeout, config.maxAnswerBytes)))(wire => IO.blocking(wire.close()))
    engine <- over(wire, config, Pace.system)
  } yield engine

  /** An engine over a given wire and time: what the suites build over a proxy, a script or a controlled clock.
    *
    * `window`: the deduplication window of the `control` table this engine creates and accepts. It is no field of
    * [[EngineConfig]] and no argument of [[resource]]: an engine a service opens creates production's window and
    * refuses a `control` with another, and only this constructor, private to the package, takes one, for the suites
    * that need a slot's token to leave the window after a few blocks. An engine so made refuses production's table
    * in turn. */
  private[clickhouse] def over(wire: Wire, config: EngineConfig, pace: Pace, window: Int = ControlTable.DeduplicationWindow): Resource[IO, ClickHouseEngine] = for {
    _ <- Resource.eval(IO(config.validate()))
    readers <- Admission.resource(config.readers)
    queue <- Resource.make(IO(new WriteQueue(config.writers.maxQueued)))(queue => IO.blocking(queue.close()))
    passes <- Resource.eval(Semaphore[IO](1))
  } yield {
    val ids = () => java.util.UUID.randomUUID().toString
    val client = new ClickHouseClient(wire, config.endpoint.database, config.statements, ids, answers = config.maxAnswerBytes)
    val fault = new FaultLatch
    // One reading of the server's clock for the whole engine: a stamp of any of its threads is held against the others'.
    val clock = new ServerClock(client, fault)
    val staging = new Staging(client, ids, clock)
    val reads = ReadLimits.of(config.maxAnswerBytes)
    val writer = new Writer(client, config.statements, config.units, pace, ids, staging, fault, clock, () => queue.closing, reads, config.collection)
    val tables = new TableCheck(client, config.endpoint.database, config.units.duration.toSeconds, window)
    new ClickHouseEngine(client, config, queue, writer, new Reader(client, config.units, pace, staging, fault, clock, reads, config.collection), staging, readers, fault,
      new Collector(client, config.endpoint.database, config.units, config.collection, pace, () => tables.staleBound, clock), passes, pace, tables, window)
  }
}

/** A unit in the writers' queue: it runs unless it was withdrawn or refused before its turn. */
private[clickhouse] final class Ticket[A](unit: CompletableFuture[A] => Unit, closing: () => Boolean) extends Runnable {
  val started = new CompletableFuture[Unit]()
  val answer = new CompletableFuture[A]()
  private val state = new AtomicInteger(Ticket.Queued)
  /** True when the unit will never run. */
  def withdraw(): Boolean = state.compareAndSet(Ticket.Queued, Ticket.Withdrawn)
  /** The unit will not run and its caller is told why: false when it runs already or was withdrawn. */
  def refuse(error: Throwable): Boolean = {
    val refused = withdraw()
    if (refused) answered(error)
    refused
  }
  private def answered(error: Throwable): Unit = {
    answer.completeExceptionally(error)
    started.complete(())
  }
  def run(): Unit = if (state.compareAndSet(Ticket.Queued, Ticket.Running)) {
    // A unit whose turn comes while the queue closes does not start.
    if (closing()) answered(RuntimeFailure(WriteQueue.Closed))
    else {
      started.complete(())
      try unit(answer)
      catch {
        // No caller waits for ever: an error that ends the thread is told too.
        case error: Throwable =>
          answer.completeExceptionally(error)
          if (!NonFatal(error)) throw error
      }
    }
  }
}
private[clickhouse] object Ticket {
  private val Queued = 0
  private val Running = 1
  private val Withdrawn = 2
}

/** The writers' queue of one process: one thread, units in arrival order (design 5.4), `maxQueued` waiting at most. */
private[clickhouse] final class WriteQueue(maxQueued: Int) {
  private val closed = new AtomicBoolean(false)
  private val executor = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue[Runnable](maxQueued), (work: Runnable) => {
    val thread = new Thread(work, "clickhouse-writer")
    thread.setDaemon(true)
    thread
  })
  /** True from the start of [[close]]: the running unit stops resolving a commit in doubt, and no unit starts. */
  def closing: Boolean = closed.get
  def enqueue(ticket: Runnable): Unit =
    try executor.execute(ticket)
    catch { case _: RejectedExecutionException => throw RuntimeFailure(if (executor.isShutdown) WriteQueue.Closed else WriteQueue.Full) }
  /** Takes a unit that has not started out of the queue: true when it will never run. Its place is free at once,
    * however long the unit before it takes. */
  def withdraw(ticket: Ticket[?]): Boolean = {
    val withdrawn = ticket.withdraw()
    if (withdrawn) executor.remove(ticket)
    withdrawn
  }
  /** Units waiting for their turn. */
  def waiting: Int = executor.getQueue.size
  /** New units are rejected; the units that still wait are answered `runtime-closed` and never run (while a unit is in
    * doubt no other writing unit starts, design 5.2, and a closing engine no longer resolves one); returns when the unit
    * that was running has ended, which the writer bounds: [[ClickHouseEngine.resource]]. */
  def close(): Unit = {
    closed.set(true)
    executor.shutdown()
    val waiting = new java.util.ArrayList[Runnable]
    executor.getQueue.drainTo(waiting)
    waiting.forEach { case ticket: Ticket[?] => ticket.refuse(RuntimeFailure(WriteQueue.Closed)); () }
    while (!executor.awaitTermination(1, TimeUnit.MINUTES)) ()
  }
}
private[clickhouse] object WriteQueue {
  val Full = "admission-full"
  val Timeout = "admission-timeout"
  val Closed = "runtime-closed"
}
