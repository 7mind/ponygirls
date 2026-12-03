package blabber.storage.clickhouse

import cats.effect.{IO, Resource, SyncIO}
import cats.effect.std.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.clickhouse.EngineConfig
import ponygirls.runtime.{AdmissionConfig, RuntimeFailure}
import scala.concurrent.duration.*

/** How many units of work of each kind a storage lets run and wait at once (the design's 3.3). The engine has one
  * admission of units that only read and one queue of units that may write; their production bounds (8 at once and 64
  * waiting; 64 waiting) hold a service of a few callers, and Blabber's shape is another: every attached session and
  * every live socket holds a connection, a commit of a room wakes every pull that waits there, and each reads once.
  *
  * @param readers the engine's admission of units that only read: a pull's answer, history, the roster, the room
  *   list, the live hints' reads, a search, and the account storage's reads beside them. One beyond those that run
  *   and wait fails `admission-full`, which carries no class and is answered as an outage.
  * @param writers the engine's queue of units that may write, one at a time: an attach, a detach, a post, a read
  *   mark, a person's report, a part of retention, a unit of the worker, a reload of the accounts, and the steps of
  *   the pulls, of which at most one waits there whatever it holds. One beyond those that wait fails
  *   `admission-full` (a request: `503`), and one that waited `queueTimeout` fails `admission-timeout`.
  * @param pulls how many pulls the storage holds at once between the beginning of a pull and the end of its step:
  *   those that read their answer and those whose answer waits for a step. A pull beyond them fails
  *   `admission-full` before it reads, and nothing of it exists.
  * @param background the admission of the units that only read which the storage's `background` store makes (the
  *   live hints' reads, retention's read of the room ids): `maxActive` of them are in the engine at once, running or
  *   waiting there for a reader's place; `maxQueued` more wait for one of these places, in the order in which they
  *   came, each for `queueTimeout` at the most. So they cannot take every reader's place from the pulls and the
  *   requests. One beyond those that hold a place and wait fails `admission-full`, one that waited too long
  *   `admission-timeout`: the refusals of the engine's own admissions, by the same failure. It bounds nothing else:
  *   the background's units that may write (a part of retention, a batch of the projection at a start, the worker's
  *   units) are in the engine's queue of units that write, which is their bound. */
final case class StoreAdmissions(readers: AdmissionConfig, writers: AdmissionConfig, pulls: Int, background: AdmissionConfig) {
  readers.validate()
  writers.validate()
  background.validate()
  require(writers.maxActive == 1, "units that may write run one at a time")
  require(pulls >= 1, "a pull is admitted")
  require(background.maxActive <= readers.maxActive, "the background never reads in more places than there are")
  /** The configuration of the storage's engine: `engine` with the storage's two admissions in place of its own. A
    * storage is built over an engine of this configuration. */
  def over(engine: EngineConfig): EngineConfig = engine.copy(readers = readers, writers = writers)
}
object StoreAdmissions {
  /** How many units that only read a serving process runs at once, chosen by measurement (`blabber/README.md`, "The
    * pull, in steps, and the admissions"; the program is `ClickHousePullMeasurements` of the test sources). The read
    * of a pull whose cursor is the head, the opening read and four rows in one statement, through the storage on
    * an owned server at a load of 28 to 32: one at a time 60 a second and 16 ms each; 8 at once 474 a second, 17 ms;
    * 16 at once 908, 17 ms; 32 at once 1 663, 18 ms (nine in ten within 23); 64 at once 2 683, 24 ms. So the server
    * answers 32 such units at once as fast as one, and at 64 each is half as slow again. The engine's production
    * value, 8, holds 474 of them a second. */
  val ReadersAtOnce = 32
  /** How many of those places the background's units that only read may hold: a quarter. */
  val BackgroundReaders = 8
  /** The units that may write which no connection waits for and which can wait in the queue at once: a part of
    * retention, a unit of the embedding worker, the reload of the accounts, the hub's report (it makes them one at a
    * time), a step of the pulls, the projection's batch at a start; and as many again. */
  val BackgroundWriters = 16
  /** How long a unit waits for its place before it fails `admission-timeout`: the engine's production value. */
  val Wait: FiniteDuration = 30.seconds
  /** The most that an admission holds waiting (`AdmissionConfig`). */
  private val MostWaiting = 65536
  /** The admissions of a serving process whose listener takes `maxConnections` connections. A connection carries one
    * request at a time, and a live socket is a connection:
    *  - as many units that only read may wait as there are connections, beside [[ReadersAtOnce]] that run: a commit
    *    that wakes every pull of a room is then admitted whatever the room holds;
    *  - as many units that may write may wait as there are connections, and [[BackgroundWriters]] more for what no
    *    connection waits for: the sessions of an installation that attach again after a restart are admitted, and
    *    what bounds them is time (a unit that waited [[Wait]] fails);
    *  - as many pulls as there are connections;
    *  - [[BackgroundReaders]] places for the background's units that only read, and as many of them may wait as
    *    there are connections, each for [[Wait]]: a live socket authorises one hint at a time. */
  def production(maxConnections: Int): StoreAdmissions = {
    require(maxConnections >= 1, "a listener takes a connection")
    StoreAdmissions(AdmissionConfig(ReadersAtOnce, maxConnections.min(MostWaiting), Wait), AdmissionConfig(1, (maxConnections + BackgroundWriters).min(MostWaiting), Wait),
      maxConnections, AdmissionConfig(BackgroundReaders, maxConnections.min(MostWaiting), Wait))
  }
}

/** An admission of the storage's own, as the engine's are (`ponygirls.runtime.Admission`): `maxActive` units at
  * once, `maxQueued` more waiting for a place in the order in which they came, each for `queueTimeout` at the most.
  * One beyond those fails `admission-full` and one that waited too long `admission-timeout`, the runtime's failure
  * with the runtime's codes, so that a caller meets nothing here that it does not meet from the engine. A unit that
  * is cancelled while it waits leaves its place in the line. It is built where the storage is, without an effect. */
private[clickhouse] final class Places(config: AdmissionConfig) {
  config.validate()
  private val places = Semaphore.in[SyncIO, IO](config.maxActive.toLong).unsafeRunSync()
  /** The units that hold a place and those that wait for one. */
  private val admitted = new AtomicInteger(0)
  private val reserve = IO(if (admitted.incrementAndGet() > config.maxActive + config.maxQueued) { admitted.decrementAndGet(); throw RuntimeFailure(Places.Full) })
  /** How many units hold a place or wait for one. */
  def held: IO[Int] = IO(admitted.get)
  def run[A](work: IO[A]): IO[A] = Resource.make(reserve)(_ => IO(admitted.decrementAndGet()).void).surround {
    // Acquired cancelably: a unit that is cancelled, or that waited too long, holds no place.
    Resource.makeFull[IO, Unit](poll => poll(places.acquire).timeoutTo(config.queueTimeout, IO.raiseError(RuntimeFailure(Places.Timeout))))(_ => places.release).surround(work)
  }
}
private[clickhouse] object Places {
  val Full = "admission-full"
  val Timeout = "admission-timeout"
}
