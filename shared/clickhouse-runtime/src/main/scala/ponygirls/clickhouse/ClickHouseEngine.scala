package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import java.util.concurrent.{ArrayBlockingQueue, CompletableFuture, RejectedExecutionException, ThreadPoolExecutor, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger}
import ponygirls.runtime.{Admission, AdmissionConfig, RuntimeFailure}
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
  * @param maxAnswerBytes the largest answer body the client accepts
  */
final case class EngineConfig(endpoint: Endpoint, statements: StatementLimits, units: UnitLimits, writers: AdmissionConfig, readers: AdmissionConfig,
  connectTimeout: FiniteDuration, maxAnswerBytes: Long) {
  def validate(): Unit = {
    endpoint.validate()
    statements.validate()
    units.validate()
    writers.validate()
    readers.validate()
    require(writers.maxActive == 1, "writing units run one at a time")
    require(writers.maxQueued >= 1, "invalid writer queue")
  }
}
object EngineConfig {
  /** The production bounds for a server at `endpoint`: 20 s per statement on the server and 25 s on the client, units
    * of at most 60 s, 64 waiting writers, 8 readers at once. */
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
  *  - '''Isolated.''' Every unit reads one state, the one at the head it opened at (I4). A writing unit commits only in
  *    the slot after that head (I6), so of two units that read the same head at most one commits, in this process or
  *    any other; the other fails `conflict-with-writer`.
  *  - '''Ordered.''' In this process, units that may write run one at a time, in the order they arrive, each after the
  *    one before it is resolved. Units that only read do not wait for them.
  *  - '''Durable''' against a crash of the server process when [[write]] succeeds (the block is acknowledged and read
  *    back; the table syncs every part). Power loss was not tested (design 10).
  *  - '''Fenced.''' The server refuses a block of a writer it does not know since its start, of a unit older than the
  *    bound, or after a lease the unit relied on ended (I7).
  *
  * What it does not: nothing waits between processes; a unit can fail although its `work` succeeded
  * ([[ClickHouseFailure]] says with what, and what holds after each failure); after `outcome-unknown` the caller does
  * not learn the outcome from this call.
  */
final class ClickHouseEngine private (client: ClickHouseClient, config: EngineConfig, queue: WriteQueue, writer: Writer, reader: Reader,
  stager: Staging, readers: Admission, fault: FaultLatch) {

  /** Ends once the engine has raised its fault, and not before. The fault has two causes:
    *  - the log contradicts an invariant of the design (a broken chain of headers, a head that moved backwards, two
    *    headers in a slot). A state of the store: an engine opened anew over it fails the same way, until the store
    *    is repaired;
    *  - something was thrown inside the engine after a unit's block was sent, so that this engine cannot say what
    *    became of the unit: its caller is told `outcome-unknown`, and no unit may follow one that is not resolved
    *    (design 5.2). A state of this engine and not of the store: the unit is whole in the log or absent, as after
    *    a crash of the process (5.3), and an engine opened anew reads the head, checks the chain and serves.
    * From then on every unit of this engine fails `store-fault` ([[ClickHouseFailure.Kind.Fault]]) and nothing is to
    * be continued from it: the service stops (design 5.2 step 1). The engine ends nothing itself; a service races
    * this with its serving and ends with the failure, whichever unit met the fault, a request's or its own. */
  def faulted: IO[Unit] = IO.fromCompletableFuture(IO(fault.whenRaised.thenApply[Unit](_ => ())))

  /** A unit of work that may write. `work` runs once, on a thread of the engine, after every writing unit that arrived
    * before it is resolved; it must not block on anything but this view and must end.
    *
    * Succeeds with the result of `work` once the unit's block is committed and read back, or at once when `work` wrote
    * nothing (no slot is taken). Fails with what `work` threw (nothing is committed); with a failure of the store, which
    * is a `ponygirls.storage.StorageFailure` of one of the four classes every storage port names (`outcome-unknown`,
    * `conflict-with-writer`, `unit-too-long`, `unit-too-large`) or the engine's own [[ClickHouseFailure]]
    * (`lease-ended`, `store-unavailable`, `store-fault`); or with the queue's `RuntimeFailure` (`admission-full`,
    * `admission-timeout`, `runtime-closed`: the unit did not start). Once the unit's block was sent, the only failures
    * are those that say what became of it: the storage failures, `outcome-unknown` among them, `lease-ended` and
    * `store-unavailable`. Nothing else that goes wrong then reaches the caller as anything else.
    * A caller that is cancelled while its unit waits withdraws it, and so does one cancelled while the unit arrived: a
    * withdrawn unit leaves the queue and never runs. Once the unit runs, it runs to its end.
    */
  def write[A](work: WriteView => A): IO[A] = write(work, IO.unit)

  /** [[write]] with an effect that runs when the unit has arrived in the queue and before its caller can be cancelled
    * again: units run in the order in which their arrivals ended. */
  private[clickhouse] def write[A](work: WriteView => A, arrived: IO[Unit]): IO[A] = IO.uncancelable { poll =>
    IO {
      val ticket = new Ticket[A](answer => writer.run(work, answer), () => queue.closing)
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

  /** A unit of work that only reads: it does not wait for writing units and holds none back. `work` sees one state
    * (see [[ReadView]]). Fails with what `work` threw, with the storage failure `unit-too-long` (a read after the
    * snapshot's deadline), with a [[ClickHouseFailure]] (`store-unavailable`, `store-fault`), or with the readers'
    * admission failure. */
  def read[A](work: ReadView => A): IO[A] = readers.run(IO.blocking(reader.run(work)))

  /** Staging outside a unit of work and outside the writers' queue (design 5.7). */
  def staging[A](work: Staging => A): IO[A] = readers.run(IO.blocking(work(stager)))

  /** Creates `incarnation`, `control` (its `not_stale` bound is the engine's unit duration) and the staged tables in
    * the endpoint's database, which must exist. Tables that exist are left as they are. Several statements: not atomic
    * (design 6, P5). */
  def createTables(staged: List[StagedTable]): IO[Unit] = IO.blocking {
    val statements = ControlTable.incarnation :: ControlTable.control(config.endpoint.database, config.units.duration.toSeconds.toInt) :: staged.map(_.create)
    statements.foreach { text =>
      client.command(Statement(text, Nil, Nil, Payload.Alone)) match {
        case Answer.Done(_) => ()
        case other => throw Statements.unavailable(other)
      }
    }
  }
}
object ClickHouseEngine {
  /** An engine over its own HTTP client. Closing rejects new units, answers the units that still wait `runtime-closed`
    * without running them, lets the unit that runs end (a commit still in doubt is no longer resolved: its caller is told
    * `outcome-unknown`, and no unit follows it, design 5.2), then closes the client. */
  def resource(config: EngineConfig): Resource[IO, ClickHouseEngine] = for {
    _ <- Resource.eval(IO(config.validate()))
    wire <- Resource.make(IO.blocking(HttpWire(config.endpoint, config.connectTimeout, config.maxAnswerBytes)))(wire => IO.blocking(wire.close()))
    engine <- over(wire, config, Pace.system)
  } yield engine

  /** An engine over a given wire and time: what the suites build over a proxy, a script or a controlled clock. */
  private[clickhouse] def over(wire: Wire, config: EngineConfig, pace: Pace): Resource[IO, ClickHouseEngine] = for {
    _ <- Resource.eval(IO(config.validate()))
    readers <- Admission.resource(config.readers)
    queue <- Resource.make(IO(new WriteQueue(config.writers.maxQueued)))(queue => IO.blocking(queue.close()))
  } yield {
    val ids = () => java.util.UUID.randomUUID().toString
    val client = new ClickHouseClient(wire, config.endpoint.database, config.statements, ids)
    val fault = new FaultLatch
    val staging = new Staging(client, ids)
    val reads = ReadLimits.of(config.maxAnswerBytes)
    val writer = new Writer(client, config.statements, config.units, pace, ids, staging, fault, () => queue.closing, reads)
    new ClickHouseEngine(client, config, queue, writer, new Reader(client, config.units, pace, staging, fault, reads), staging, readers, fault)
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
    * that was running has ended. */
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
