package blabber.storage.clickhouse

import cats.effect.{Deferred, IO}
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.EngineConfig
import ponygirls.runtime.{AdmissionConfig, RuntimeFailure}
import scala.collection.immutable.TreeMap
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
  *   those that read their answer and those whose answer waits for a step, in the line of its participant or in
  *   the queue ([[PullSteps]]). A pull beyond them fails `admission-full` before it reads, and nothing of it exists.
  * @param background the admission of the units that only read which the storage's `background` store makes (the
  *   live hints' reads and retention's read of the room ids), and collection's inventory read: `maxActive` of them are in the engine at once, running or
  *   waiting there for a reader's place; `maxQueued` more wait for one of these places, in the order in which they
  *   came, each for `queueTimeout` at the most, and one that is cancelled while it waits leaves that line at once
  *   ([[Places]]). So they cannot take every reader's place from the pulls and the requests. One beyond those that hold a place and wait fails `admission-full`, one that waited too long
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
  * with the runtime's codes, so that a caller meets nothing here that it does not meet from the engine.
  *
  * '''One state.''' The free places and the line of the units that wait are one value ([[Places.Line]]), and each
  * of the three things that happen to it is one atomic step: a unit arrives (it has a place, or it stands in the
  * line, or it is refused as one beyond the line); a place is given back (the first of the line has it from that
  * instant and stands in the line no longer; with nobody in the line the place is free); a unit's wait ends
  * otherwise than by a place, by its time or by a cancellation. Such a unit either still stands in the line, and
  * then it leaves it, and no place was its; or it stands there no longer, which says that it was given a place in
  * that instant, and then it passes the place on, as a place that is given back. So who has a place and who has
  * left the line is decided once, in that value, and never by which of two effects ended first: whatever ends a
  * wait, and in whatever order two endings meet, every place is afterwards held by a unit that runs, or free.
  *
  * '''Cancellation.''' A unit is cancelable while it waits, and one that is cancelled there leaves the line at once:
  * it is counted no longer, one more may wait where it stood, and whoever cancelled it waits for nothing. A unit
  * that is cancelled when it has its place gives the place back as one that ended does.
  *
  * It is built where the storage is, without an effect. */
private[blabber] final class Places(config: AdmissionConfig) {
  import Places.Line
  config.validate()
  private val line = new AtomicReference(Line(config.maxActive, 0L, TreeMap.empty))
  /** How many units hold a place or wait for one. */
  def held: IO[Int] = IO { val now = line.get; config.maxActive - now.free + now.waiting.size }
  def run[A](work: IO[A]): IO[A] = IO.uncancelable { poll =>
    arrive.flatMap {
      case None => IO.unit
      // Cancelable while it waits, and nowhere else between its arrival and its work.
      case Some((number, place)) => poll(place.get.as(true).timeoutTo(config.queueTimeout, IO.pure(false))).onCancel(leave(number)).flatMap { had =>
        if (had) IO.unit else leave(number) *> IO.raiseError(RuntimeFailure(Places.Timeout))
      }
    } *> poll(work).guarantee(release)
  }
  /** A unit arrives. It has a place at once; or it stands in the line, as the last, and is told when a place is its
    * (the number it arrived as, and where it is told); or it is refused, as one beyond those that may wait. */
  private val arrive: IO[Option[(Long, Deferred[IO, Unit])]] = IO {
    val place = Deferred.unsafe[IO, Unit]
    var arrived = Option.empty[Option[(Long, Deferred[IO, Unit])]]
    line.updateAndGet { now =>
      if (now.free > 0) { arrived = Some(None); now.copy(free = now.free - 1) }
      else if (now.waiting.size >= config.maxQueued) { arrived = None; now }
      else { arrived = Some(Some((now.next, place))); now.copy(next = now.next + 1, waiting = now.waiting.updated(now.next, place)) }
    }
    arrived.getOrElse(throw RuntimeFailure(Places.Full))
  }
  /** A place is given back. The first of the line has it and stands in the line no longer, in one step, and is
    * told; with nobody in the line the place is free. */
  private val release: IO[Unit] = IO {
    var first = Option.empty[Deferred[IO, Unit]]
    line.updateAndGet { now =>
      first = now.waiting.headOption.map(_._2)
      if (first.isEmpty) now.copy(free = now.free + 1) else now.copy(waiting = now.waiting.tail)
    }
    first
  }.flatMap(_.traverse_(_.complete(())))
  /** The wait of the unit that arrived as `number` has ended otherwise than by a place: its time has passed, or it
    * was cancelled. Where it still stands in the line, it leaves it. Where it does not, a place was given to it in
    * that instant, which nobody will use: it is passed on. */
  private def leave(number: Long): IO[Unit] = IO {
    var left = false
    line.updateAndGet { now => left = now.waiting.contains(number); if (left) now.copy(waiting = now.waiting - number) else now }
    left
  }.flatMap(left => if (left) IO.unit else release)
}
private[clickhouse] object Places {
  val Full = "admission-full"
  val Timeout = "admission-timeout"
  /** The places of an admission that no unit holds, and the units that wait for one, in the order in which they
    * came: each under the number it arrived as (`next` is the number of the unit that arrives next), with where it is
    * told that a place is its. A unit waits only while no place is free. */
  final case class Line(free: Int, next: Long, waiting: TreeMap[Long, Deferred[IO, Unit]])
}
