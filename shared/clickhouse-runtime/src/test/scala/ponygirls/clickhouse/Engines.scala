package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import java.util.concurrent.{CopyOnWriteArrayList, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicLong
import ponygirls.runtime.AdmissionConfig
import ponygirls.storage.StorageFailure
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Engines for the suites: production's shape with a short pause between the attempts of a commit in doubt. */
object Engines {
  val Units: UnitLimits = UnitLimits.production.copy(repeatPause = 20.millis)
  def config(db: TestDatabase, units: UnitLimits): EngineConfig =
    EngineConfig.production(db.endpoint).copy(units = units, statements = ServerSuite.Statements)
  /** An engine with its tables in the test's database. */
  def engine(db: TestDatabase, units: UnitLimits): Resource[IO, ClickHouseEngine] =
    ClickHouseEngine.resource(config(db, units)).evalTap(_.createTables(Nil))
  /** The same over a given wire and time. */
  def over(db: TestDatabase, units: UnitLimits, wire: Wire, pace: Pace): Resource[IO, ClickHouseEngine] =
    ClickHouseEngine.over(wire, config(db, units), pace).evalTap(_.createTables(Nil))
  /** An engine whose `control` has a deduplication window of `window` entries, over a given wire: for the cases in
    * which a slot's token leaves the window (`ClickHouseEngine.over`; production's window is no configuration). */
  def narrow(db: TestDatabase, units: UnitLimits, wire: Wire, window: Int): Resource[IO, ClickHouseEngine] =
    ClickHouseEngine.over(wire, config(db, units), Pace.system, window).evalTap(_.createTables(Nil))
  /** The same over a given wire on the system's time: what the suites of another module build over a wire of their own
    * (one that counts what the engine sends, or fails a statement), since the time of an engine is this package's. */
  def over(db: TestDatabase, units: UnitLimits, wire: Wire): Resource[IO, ClickHouseEngine] = over(db, units, wire, Pace.system)

  /** Engines whose units last `duration` at the most over a store that is collected `horizon` behind the server's
    * clock, with stages recorded within `staging`: the short intervals of the suites that wait for a floor in real
    * time. `CollectionSuite` holds the production values. */
  def collecting(db: TestDatabase, duration: FiniteDuration, horizon: FiniteDuration, staging: FiniteDuration): EngineConfig = {
    val base = config(db, Units.copy(duration = duration))
    base.copy(collection = base.collection.copy(horizon = horizon, stagingHorizon = staging, pollPause = 20.millis))
  }

  def row(kind: String, key: String, body: String): Row = Row(kind, key, body, Columns.empty)
  /** Breaks the chain of the test's log below the engines that use it: a header in the slot after the head that names
    * the slot before the head as its `prev`, what a slot written twice or a lost token would leave. The log holds a
    * unit already. The next unit of an engine that checked the chain up to the head meets it as its fault. */
  def breakChain(db: TestDatabase): Unit = {
    val writer = "intruder-" + java.util.UUID.randomUUID()
    ServerSuite.done(db.direct.execute(Statements.register(writer)))
    val read = db.rows("SELECT ifNull(max(seq), 0) AS head, toUnixTimestamp64Milli(now64(3)) AS stamp FROM control WHERE kind = 'commit'").head
    val (head, now) = (read.whole("head"), read.whole("stamp"))
    require(head >= 1, "the log holds no unit")
    // No such header passes the server's check of the head: it is put there while the table is without the check.
    Planted.unfenced(db)(ServerSuite.done(db.direct.execute(Statements.commit(head + 1, Rows.block(Header(head + 1, head - 1, "intruding", void = false, writer, now, Rows.Forever), Nil)))))
    ()
  }
  /** Starts a writing unit and ends when it has arrived in the queue (or failed to); the inner effect is its answer.
    * Units started one after another so run in that order. */
  def arriving[A](engine: ClickHouseEngine)(work: WriteView => A): IO[IO[A]] = for {
    arrived <- IO.deferred[Unit]
    unit <- engine.write(work, arrived.complete(()).void).start
    _ <- IO.race(arrived.get, unit.join)
  } yield unit.joinWithNever
  /** Waits for a signal of another thread; a test that would wait longer than its own bound fails here instead. */
  def await(latch: CountDownLatch): Unit = if (!latch.await(20, TimeUnit.SECONDS)) throw new AssertionError("the other side of the test did not arrive")
  /** The fixed code of a failure of the store as a unit of the engine fails with one: the class's of a failure of the
    * stores' common vocabulary, the kind's of one of the engine's own; None for any other error. */
  def storeCode(error: Throwable): Option[String] = error match {
    case failure: StorageFailure => Some(failure.failureClass.code)
    case failure: ClickHouseFailure => Some(failure.code)
    case _ => None
  }
  def code(io: IO[?]): IO[Either[String, Unit]] = io.attempt.map {
    case Left(error) => Left(storeCode(error).getOrElse(throw error))
    case Right(_) => Right(())
  }
  /** The query id a request travels under. */
  def asked(request: WireRequest): Option[String] = request.query.collectFirst { case ("query_id", id) => id }
  /** A 200 that names the request's query id, as the server's own: what a wire that answers by itself gives the engine
    * where the case is not about the id. */
  def answered(request: WireRequest, body: String): WireAnswer = WireAnswer(200, None, None, asked(request), body.getBytes(java.nio.charset.StandardCharsets.UTF_8))
}

/** The real wire, with a record of what it sent. */
final class RecordingWire(inner: Wire) extends Wire {
  private val sent = new CopyOnWriteArrayList[WireRequest]
  def requests: List[WireRequest] = sent.asScala.toList
  /** The last statement sent, the floor's statement after a staged read or an adapter's statement apart: the read itself. */
  def read: WireRequest = requests.filterNot(request => Sent.of(request).isInstanceOf[Sent.Kept]).last
  /** The statements sent as `INSERT INTO control`: commit attempts and void headers. */
  def commits: List[WireRequest] = requests.filter(_.query.contains("query" -> "INSERT INTO control FORMAT JSONEachRow"))
  def send(request: WireRequest): WireAnswer = {
    sent.add(request)
    inner.send(request)
  }
}

/** A clock the test moves. A pause moves it by its own length and returns at once. */
final class ManualPace extends Pace {
  private val now = new AtomicLong(0)
  private val stall = new AtomicLong(0)
  /** The reading; and then the stall a test asked for: the thread has read the clock and is held up before its next step. */
  def nanos(): Long = { val read = now.get; now.addAndGet(stall.getAndSet(0)); read }
  /** As the system's pause, which sleeps no negative time (`Thread.sleep` throws). */
  def pause(duration: FiniteDuration): Unit = {
    if (duration < Duration.Zero) throw new IllegalArgumentException("timeout value is negative")
    val entered = inside.getAndSet(None)
    entered.foreach(_.apply())
    advance(duration)
  }
  private val inside = new java.util.concurrent.atomic.AtomicReference(Option.empty[() => Unit])
  /** `action` runs when the next pause has begun, before any of it has passed: what happens while a thread sleeps. */
  def duringNextPause(action: () => Unit): Unit = inside.set(Some(action))
  def advance(duration: FiniteDuration): Unit = { now.addAndGet(duration.toNanos); () }
  /** The thread that reads the clock next is held up for `by` right after its reading. */
  def stallAfterNextReading(by: FiniteDuration): Unit = stall.set(by.toNanos)
}
