package ponygirls.clickhouse

import cats.effect.{IO, Resource}
import java.util.concurrent.{CopyOnWriteArrayList, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicLong
import ponygirls.runtime.AdmissionConfig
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

  def row(kind: String, key: String, body: String): Row = Row(kind, key, body, Columns.empty)
  /** Starts a writing unit and ends when it has arrived in the queue (or failed to); the inner effect is its answer.
    * Units started one after another so run in that order. */
  def arriving[A](engine: ClickHouseEngine)(work: WriteView => A): IO[IO[A]] = for {
    arrived <- IO.deferred[Unit]
    unit <- engine.write(work, arrived.complete(()).void).start
    _ <- IO.race(arrived.get, unit.join)
  } yield unit.joinWithNever
  /** Waits for a signal of another thread; a test that would wait longer than its own bound fails here instead. */
  def await(latch: CountDownLatch): Unit = if (!latch.await(20, TimeUnit.SECONDS)) throw new AssertionError("the other side of the test did not arrive")
  def code(io: IO[?]): IO[Either[String, Unit]] = io.attempt.map {
    case Left(failure: ClickHouseFailure) => Left(failure.code)
    case Left(other) => throw other
    case Right(_) => Right(())
  }
}

/** The real wire, with a record of what it sent. */
final class RecordingWire(inner: Wire) extends Wire {
  private val sent = new CopyOnWriteArrayList[WireRequest]
  def requests: List[WireRequest] = sent.asScala.toList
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
  def nanos(): Long = now.get
  def pause(duration: FiniteDuration): Unit = advance(duration)
  def advance(duration: FiniteDuration): Unit = { now.addAndGet(duration.toNanos); () }
}
