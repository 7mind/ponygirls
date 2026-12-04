package blabber.storage.clickhouse

import blabber.support.ChatSuite
import cats.effect.{Deferred, FiberIO, IO, Outcome}
import cats.syntax.all.*
import ponygirls.runtime.{AdmissionConfig, RuntimeFailure}
import scala.concurrent.duration.*

/** The admission of a storage on ClickHouse for the units that only read of its background ([[Places]]), by itself:
  * no server. Who has a place and who has left the line, where a wait ends by a place, by its time or by a
  * cancellation, and where two of the three meet. The units are held by the cases; a wait's time is the admission's,
  * given through its configuration: the longest it takes where a case is about a cancellation, so that nothing there
  * is the end of a wait's time, and short where a case is about that end. What the storage does with it through the
  * engine is `ClickHouseStorageSuite`'s, which also holds the values of a serving process. */
final class PlacesSuite extends ChatSuite {
  private val Full = Option[Throwable](RuntimeFailure("admission-full"))
  private val TimedOut = Option[Throwable](RuntimeFailure("admission-timeout"))
  /** The longest wait an admission takes. */
  private val Longest = 10.minutes
  /** A unit that holds a place of `places` until `gate`; it has its place when this ends. */
  private def holding(places: Places, gate: Deferred[IO, Unit]): IO[FiberIO[Unit]] =
    IO.deferred[Unit].flatMap(holds => places.run(holds.complete(()) *> gate.get).start.flatTap(_ => holds.get))
  /** Whether the fiber has ended, asked for no longer than a state that the system reaches by itself is. */
  private def ended(fiber: FiberIO[?]): IO[Boolean] = fiber.join.as(true).timeoutTo(100.millis, IO.pure(false))

  test("a unit that waits for a place and is cancelled leaves the line at once, while every place is still held: whoever cancelled it has returned, the admission counts it no longer, its work never runs, and one more unit is admitted to the line where it stood, which has the place that is given back first; before, with the line full, a unit beyond it is refused admission-full") {
    val places = new Places(AdmissionConfig(2, 1, Longest))
    run(for {
      gates <- IO.deferred[Unit].replicateA(2)
      holders <- gates.traverse(holding(places, _))
      ran <- IO.ref(false)
      waiting <- places.run(ran.set(true)).start
      _ <- eventually("a third unit waits for a place")(places.held.map(_ == 3))
      beyond <- places.run(IO.unit).attempt
      canceller <- waiting.cancel.start
      _ <- eventually("whoever cancelled the waiting unit has returned")(ended(canceller))
      counted <- places.held
      replacement <- places.run(IO.pure("ran")).start
      _ <- eventually("the unit that came where it stood waits")(places.held.map(_ == 3))
      waits <- ended(replacement).map(!_)
      _ <- gates.head.complete(())
      answered <- replacement.joinWithNever
      one <- places.held
      _ <- gates(1).complete(()) *> holders.traverse_(_.joinWithNever)
      after <- (places.held, ran.get).tupled
      _ = assertEquals((beyond.left.toOption, counted, waits, answered, one, after), (Full, 2, true, "ran", 1, (0, false)))
    } yield ())
  }

  // Real time: how long a unit waits for a place, given short through the admission's configuration; the value of a
  // serving process is held by `ClickHouseStorageSuite`.
  test("a unit whose wait runs out fails admission-timeout when it has waited as long as the admission says, and not before, and leaves the line: the admission counts it no longer, and one more unit is admitted to the line where it stood and has the place when it is given back") {
    val wait = 1.second
    val places = new Places(AdmissionConfig(1, 1, wait))
    run(for {
      gate <- IO.deferred[Unit]
      holder <- holding(places, gate)
      began <- IO.monotonic
      timed <- places.run(IO.unit).attempt.flatMap(outcome => IO.monotonic.map(outcome -> _))
      counted <- places.held
      next <- places.run(IO.pure("ran")).start
      _ <- eventually("one more unit waits where it stood")(places.held.map(_ == 2))
      _ <- gate.complete(())
      answered <- next.joinWithNever
      _ <- holder.joinWithNever
      free <- places.held
      _ = assertEquals((timed._1.left.toOption, timed._2 - began >= wait, counted, answered, free), (TimedOut, true, 1, "ran", 0))
    } yield ())
  }

  test("the units that wait are given the places in the order in which they came, and one of them that is cancelled is passed over: of eight that wait for one place, the third cancelled, the seven others run one after another as they arrived") {
    val places = new Places(AdmissionConfig(1, 8, Longest))
    run(for {
      gate <- IO.deferred[Unit]
      holder <- holding(places, gate)
      order <- IO.ref(Vector.empty[Int])
      waiting <- (1 to 8).toVector.traverse(n => places.run(order.update(_ :+ n)).start <* eventually(s"$n units wait")(places.held.map(_ == n + 1)))
      canceller <- waiting(2).cancel.start
      _ <- eventually("whoever cancelled the third of the line has returned")(ended(canceller))
      counted <- places.held
      _ <- gate.complete(())
      _ <- waiting.traverse_(_.join) *> holder.joinWithNever
      after <- (order.get, places.held).tupled
      _ = assertEquals((counted, after), (8, (Vector(1, 2, 4, 5, 6, 7, 8), 0)))
    } yield ())
  }

  test("a unit that is given a place and cancelled as its work begins gives the place back: the next of the line has it, and when that one has ended the place is free") {
    val places = new Places(AdmissionConfig(1, 2, Longest))
    run(for {
      gate <- IO.deferred[Unit]
      holder <- holding(places, gate)
      began <- IO.deferred[Unit]
      first <- places.run(began.complete(()) *> IO.never[Unit]).start
      _ <- eventually("a unit waits for the place")(places.held.map(_ == 2))
      second <- places.run(IO.pure("ran")).start
      _ <- eventually("two units wait for the place")(places.held.map(_ == 3))
      _ <- gate.complete(()) *> began.get
      _ <- first.cancel
      _ <- eventually("the next of the line has had the place")(ended(second))
      answered <- second.joinWithNever
      _ <- holder.joinWithNever
      free <- (places.held, places.run(IO.pure("at once"))).tupled
      _ = assertEquals((answered, free), ("ran", (0, "at once")))
    } yield ())
  }

  /** How many rounds each of the two meetings is made. */
  private val Rounds = 2000
  /** `Rounds` rounds on an admission of one place, one unit that may wait and the wait's time `wait`. In a round the
    * place is held, a unit is begun that waits for it, and `meet` (given the round's lead in nanoseconds, the
    * admission, the gate of the unit that holds the place and the waiting unit) has the place given back and the wait
    * ended, the lead apart. After every round nothing runs and nothing waits, so the admission counts nobody and a
    * unit has the place at once: a place that was neither given to a unit that ran nor freed fails the round. The
    * lead follows the last round, less after one in which the waiting unit had the place and more after one in which
    * it had not, so that the two endings keep meeting. How many rounds the waiting unit had the place in, and how
    * many not. */
  private def meeting(wait: FiniteDuration, first: Long, step: Long)(meet: (Long, Places, Deferred[IO, Unit], FiberIO[Either[Throwable, Unit]]) => IO[Unit]): IO[(Int, Int)] = {
    val places = new Places(AdmissionConfig(1, 1, wait))
    def round(n: Int, lead: Long, had: Int): IO[(Int, Int)] = if (n == Rounds) IO.pure((had, Rounds - had)) else for {
      gate <- IO.deferred[Unit]
      holder <- holding(places, gate)
      ran <- IO.ref(false)
      waiter <- places.run(ran.set(true)).attempt.start
      _ <- meet(lead, places, gate, waiter)
      outcome <- waiter.join
      _ <- holder.joinWithNever
      its <- ran.get
      // Its wait ended by the place (its work ran), by its time, or by a cancellation, and by nothing else.
      _ = outcome match {
        case Outcome.Succeeded(_) | Outcome.Canceled() => ()
        case Outcome.Errored(error) => fail(s"round $n: the waiting unit failed", error)
      }
      counted <- places.held
      _ = assertEquals(counted, 0, s"round $n, lead $lead ns, the waiting unit ${if (its) "had the place" else "had not"}: a place is neither held by a unit that runs nor free")
      place <- places.run(IO.unit).attempt
      _ = assertEquals(place.left.toOption, None, s"round $n: no unit has the place at once")
      rest <- round(n + 1, if (its) lead - step else lead + step, if (its) had + 1 else had)
    } yield rest
    round(0, first, 0)
  }
  private def spin(nanos: Long): IO[Unit] = IO { val until = System.nanoTime + nanos; while (System.nanoTime < until) Thread.onSpinWait() }

  // Real time only to make the two endings meet: the outcome of a round does not depend on which of them was first,
  // and no assertion is of a time. The case's bound is the suite's 60 s; the 4 000 rounds take about 3 s at a load
  // of 35.
  test("the end of a wait and a place given back, made to meet 2 000 times by the wait's time and 2 000 times by a cancellation of the waiting unit, each the earlier after a round in which the unit had the place and the later after one in which it had not: after every round the admission counts nobody and a unit has the one place at once, whichever of the two was first, and both were") {
    // The place is given back the lead before the wait's time has passed, as the case's fiber has the time.
    val byTime = meeting(1.milli, first = 100000L, step = 3000L) { (lead, _, gate, _) => IO.sleep((1.milli.toNanos - lead).nanos) *> gate.complete(()).void }
    // The unit stands in the line, and is cancelled the lead after the place is given back; before it where the
    // lead is negative.
    val byCancellation = meeting(Longest, first = 20000L, step = 250L) { (lead, places, gate, waiter) =>
      places.held.iterateUntil(_ == 2) *> (if (lead >= 0) gate.complete(()) *> spin(lead) *> waiter.cancel else (spin(-lead) *> gate.complete(())).both(waiter.cancel).void)
    }
    run(for {
      timed <- byTime
      cancelled <- byCancellation
      _ = assert(timed._1 > 0 && timed._2 > 0 && cancelled._1 > 0 && cancelled._2 > 0,
        s"the endings did not meet: by the wait's time the waiting unit had the place in ${timed._1} rounds and not in ${timed._2}; by a cancellation in ${cancelled._1} and not in ${cancelled._2}")
    } yield ())
  }
}
