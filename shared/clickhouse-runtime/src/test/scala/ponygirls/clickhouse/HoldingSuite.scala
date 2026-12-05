package ponygirls.clickhouse

import cats.effect.IO
import cats.syntax.all.*
import java.util.concurrent.{CopyOnWriteArrayList, CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicLong}
import ponygirls.runtime.RuntimeFailure
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** What a suite needs to order its steps around [[ClickHouseEngine.writeHolding]], for the suites of this module and of
  * the adapters built on it (the engine's own counts are this package's). */
object Holding {
  /** A unit of `writeHolding` whose caller runs `arrived` when the unit has arrived in the queue, before the caller can
    * be cancelled again: units whose arrivals ended one after another run in that order. */
  def unit[A](engine: ClickHouseEngine, arrived: IO[Unit])(work: WriteView => A): IO[A] = engine.writeHolding(work, arrived)
  /** Starts such a unit and ends when it has arrived in the queue (or failed to); the inner effect is its answer. */
  def arriving[A](engine: ClickHouseEngine)(work: WriteView => A): IO[IO[A]] = for {
    arrived <- IO.deferred[Unit]
    caller <- unit(engine, arrived.complete(()).void)(work).start
    _ <- IO.race(arrived.get, caller.join)
  } yield caller.joinWithNever
  /** Waits until the engine holds exactly `callers` callers that were cancelled while their units ran: each is inside
    * its cancellation and stays there until its unit has been answered. It waits for that state and for no time; a
    * test in which the state never comes fails here, after the bound the suites give the other side of a test. */
  def await(engine: ClickHouseEngine, callers: Int): Unit = {
    val bound = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
    while (engine.holding != callers) {
      if (System.nanoTime() - bound > 0) throw new AssertionError(s"the engine holds ${engine.holding} cancelled callers, not $callers")
      Thread.onSpinWait()
    }
  }
}

/** `writeHolding` against the owned server: what a caller is answered, the one queue it shares with `write`, and what
  * becomes of a caller that is cancelled while its unit waits, while it arrived, while its `work` runs, while its
  * block is on its way and while its commit is in doubt. No case is decided by time: a unit is kept inside its `work`
  * by a latch and its block inside a proxy or the wire, a case goes on when the engine holds the cancelled caller
  * ([[Holding.await]]) or when a caller has told that its unit arrived, and the deadline of a unit is met on a clock
  * that the engine's pauses move ([[ManualPace]]). A wait for the other side has the guard of the suites (20 s),
  * which fails a case whose other side never comes and decides none that passes. */
final class HoldingSuite extends ServerSuite {
  import Engines.{row, await}

  private def units(db: TestDatabase): Long = db.rows("SELECT count() AS units FROM control WHERE kind = 'commit' AND void = 0").head.whole("units")
  private def bodies(db: TestDatabase): Vector[String] = db.rows("SELECT body FROM control WHERE kind = 'item' ORDER BY key").map(_.text("body"))

  /** The real wire with a switch. Once [[lose]] was called, the next block into `control` waits here until `gate`
    * opens and is then lost on its way: it is not sent, and no answer comes. From then on every statement is lost so,
    * at once, until [[heal]]: a store that answers nothing, for as long as the case says. */
  private final class Lossy(inner: Wire) extends Wire {
    val (parked, gate) = (new CountDownLatch(1), new CountDownLatch(1))
    private val armed = new AtomicBoolean(false)
    @volatile private var down = false
    def lose(): Unit = armed.set(true)
    def heal(): Unit = down = false
    def losing: Boolean = down
    def send(request: WireRequest): WireAnswer = {
      if (request.query.contains("query" -> "INSERT INTO control FORMAT JSONEachRow") && armed.compareAndSet(true, false)) {
        down = true
        parked.countDown()
        await(gate)
      }
      if (down) throw WireLost(WireLost.Reason.Connection)
      inner.send(request)
    }
  }

  store.test("a unit that holds its caller answers as a unit of write does: the result of its work after the commit, what its work threw with nothing committed, and the queue's refusals of a unit that did not start") { db =>
    val config = Engines.config(db, Engines.Units)
    val narrow = config.copy(writers = config.writers.copy(maxQueued = 1))
    val (inside, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val ran = new CopyOnWriteArrayList[String]
    val thrown = new IllegalStateException("thrown by the work")
    def refusal(io: IO[?]): IO[Either[String, Unit]] = io.attempt.map(_.left.map { case failure: RuntimeFailure => failure.code }.void)
    run(ClickHouseEngine.resource(narrow).evalTap(_.createTables(Nil)).use { engine =>
      for {
        written <- engine.writeHolding { unit => unit.put(row("item", "a", "1")); (unit.head, "written") }
        reading <- engine.writeHolding(unit => (unit.head, unit.get("item", "a").map(_.body)))
        failed <- engine.writeHolding[Unit] { unit => unit.put(row("item", "b", "never")); throw thrown }.attempt
        after <- IO.blocking((units(db), bodies(db)))
        holder <- Holding.arriving(engine) { _ => inside.countDown(); await(release); ran.add("holder") }
        _ <- IO.blocking(await(inside))
        waiting <- Holding.arriving(engine)(_ => ran.add("waited"))
        beyond <- refusal(engine.writeHolding(_ => ran.add("beyond the queue")))
        _ <- IO(release.countDown()) *> holder *> waiting
      } yield {
        assertEquals((written, reading), ((0L, "written"), (1L, Option("1"))))
        assertEquals((failed, after), (Left(thrown), (1L, Vector("1"))), "a unit whose work threw committed")
        assertEquals(beyond, Left("admission-full"))
        engine
      }
    }.flatMap(closed => refusal(closed.writeHolding(_ => ran.add("after the close")))).map { closed =>
      assertEquals(closed, Left("runtime-closed"))
      assertEquals(ran.asScala.toList, List("holder", "waited"))
    })
  }

  store.test("units that hold their callers and units of write wait in the one queue: they run one at a time in the order they arrived, each on the state the one before it left") { db =>
    val count = 8
    run(Engines.engine(db, Engines.Units).use { engine =>
      val (inside, release) = (new CountDownLatch(1), new CountDownLatch(1))
      val order = new CopyOnWriteArrayList[Int]
      def unit(index: Int)(view: WriteView): Int = {
        if (index == 1) { inside.countDown(); await(release) }
        order.add(index)
        val counter = view.get("counter", "c").fold(0)(_.body.toInt)
        view.put(row("counter", "c", (counter + 1).toString))
        counter
      }
      def arriving(index: Int): IO[IO[Int]] = if (index % 2 == 1) Holding.arriving(engine)(unit(index)) else Engines.arriving(engine)(unit(index))
      for {
        first <- arriving(1)
        _ <- IO.blocking(await(inside))
        rest <- (2 to count).toList.traverse(arriving)
        _ <- IO(release.countDown())
        seen <- (first :: rest).sequence
        last <- engine.read(_.get("counter", "c").map(_.body))
      } yield {
        assertEquals(order.asScala.toList, (1 to count).toList)
        assertEquals(seen, (0 until count).toList)
        assertEquals((last, units(db)), (Some(count.toString), count.toLong))
      }
    })
  }

  store.test("a caller cancelled while its unit waits, and one cancelled while its unit arrived, withdraw it as with write: the cancellation ends at once, the place in the queue is free and the unit never runs") { db =>
    val config = Engines.config(db, Engines.Units)
    val narrow = config.copy(writers = config.writers.copy(maxQueued = 2))
    val (inside, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val ran = new CopyOnWriteArrayList[String]
    run(ClickHouseEngine.resource(narrow).evalTap(_.createTables(Nil)).use { engine =>
      (for {
        holder <- Holding.arriving(engine) { _ => inside.countDown(); await(release); ran.add("holder") }
        _ <- IO.blocking(await(inside))
        // Each caller tells when its unit has arrived in the queue, and the case goes on then, or when the caller
        // has ended instead: a caller that failed before its unit arrived ends this wait as well.
        waiting <- List("first", "second").traverse { name =>
          for {
            arrived <- IO.deferred[Unit]
            caller <- Holding.unit(engine, arrived.complete(()).void) { unit => ran.add("withdrawn " + name); unit.put(row("item", name, "never")) }.start
            _ <- IO.race(arrived.get, caller.join)
          } yield caller
        }
        queued <- IO((engine.waiting, engine.holding))
        // The holder is still inside its work: these cancellations end while it is, and so wait for no unit.
        _ <- waiting.traverse_(_.cancel)
        withdrawn <- waiting.traverse(_.join)
        left <- IO((engine.waiting, engine.holding))
        // The cancellation comes after the unit arrived and before its caller starts to wait for it.
        arrived <- Holding.unit(engine, IO.canceled) { unit => ran.add("of a caller cancelled on arrival"); unit.put(row("item", "arrived", "never")) }.start.flatMap(_.join)
        after <- IO((engine.waiting, engine.holding))
        // The queue has its two places again.
        later <- List("third", "fourth").traverse(name => Holding.arriving(engine)(_ => ran.add(name)))
        _ <- IO(release.countDown()) *> holder *> later.sequence
        stored <- IO.blocking((units(db), bodies(db)))
      } yield {
        assertEquals(queued, (2, 0), "the two units did not wait in the queue while the holder was inside its work")
        assert(withdrawn.forall(_.isCanceled) && arrived.isCanceled, (withdrawn, arrived))
        assertEquals((left, after), ((0, 0), (0, 0)), "a withdrawn unit holds a place of the queue, or its caller is held")
        assertEquals(ran.asScala.toList, List("holder", "third", "fourth"))
        assertEquals(stored, (0L, Vector.empty[String]))
      // A case that failed lets the holder go: nothing stays inside a work behind it.
      }).guarantee(IO(release.countDown()))
    })
  }

  store.test("a caller cancelled while the work of its unit runs is held until the unit has been answered: its work goes on to its end, its block is committed, and only then is the caller let go; the answer is dropped, and a unit of write beside it lets its cancelled caller go at once") { db =>
    val (inside, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val events = new CopyOnWriteArrayList[String]
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        arrived <- IO.deferred[Unit]
        caller <- Holding.unit(engine, arrived.complete(()).void) { unit =>
          inside.countDown(); await(release)
          unit.put(row("item", "a", "of a held caller"))
          events.add("the work ended")
          "an answer nobody takes"
        }.onCancel(IO.blocking(events.add(s"the caller was let go with ${units(db)} unit committed")).void).start
        _ <- IO.race(arrived.get, caller.join) *> IO.blocking(await(inside))
        cancelling <- caller.cancel.start
        _ <- IO.blocking(Holding.await(engine, 1))
        held <- IO.blocking((events.asScala.toList, units(db)))
        _ <- IO(release.countDown())
        _ <- cancelling.joinWithNever
        outcome <- caller.join
        after <- IO.blocking((engine.holding, bodies(db)))
        // The same schedule with a unit of write: its caller is let go while the work is inside.
        (within, free) = (new CountDownLatch(1), new CountDownLatch(1))
        plain <- engine.write { unit => within.countDown(); await(free); unit.put(row("item", "b", "of a caller that was let go")) }
          .onCancel(IO(events.add("the caller of write was let go")).void).start
        _ <- IO.blocking(await(within))
        _ <- plain.cancel
        let <- IO((events.asScala.toList.last, engine.holding))
        _ <- IO(free.countDown())
        last <- engine.write(_.get("item", "b").map(_.body))
      } yield {
        assertEquals(held, (Nil, 0L), "the caller was let go, or its unit ended, while the work was inside")
        assert(outcome.isCanceled, outcome)
        assertEquals(events.asScala.toList.take(2), List("the work ended", "the caller was let go with 1 unit committed"))
        assertEquals(after, (0, Vector("of a held caller")))
        assertEquals(let, ("the caller of write was let go", 0))
        assertEquals(last, Some("of a caller that was let go"), "the unit of write ran to its end behind its caller")
      }
    })
  }

  store.test("a held caller is let go when its unit has failed as well: after its work threw, with nothing committed") { db =>
    val (inside, release) = (new CountDownLatch(1), new CountDownLatch(1))
    val events = new CopyOnWriteArrayList[String]
    run(Engines.engine(db, Engines.Units).use { engine =>
      for {
        arrived <- IO.deferred[Unit]
        caller <- Holding.unit[Unit](engine, arrived.complete(()).void) { unit =>
          inside.countDown(); await(release)
          unit.put(row("item", "a", "never"))
          events.add("the work threw")
          throw new IllegalStateException("thrown by the work")
        }.onCancel(IO(events.add("the caller was let go")).void).start
        _ <- IO.race(arrived.get, caller.join) *> IO.blocking(await(inside))
        cancelling <- caller.cancel.start
        _ <- IO.blocking(Holding.await(engine, 1))
        held <- IO(events.asScala.toList)
        _ <- IO(release.countDown())
        _ <- cancelling.joinWithNever
        outcome <- caller.join
        after <- IO.blocking((engine.holding, units(db), bodies(db)))
        next <- engine.writeHolding(_ => "the next unit ran")
      } yield {
        assertEquals(held, Nil)
        assert(outcome.isCanceled, outcome)
        assertEquals(events.asScala.toList, List("the work threw", "the caller was let go"))
        assertEquals((after, next), ((0, 0L, Vector.empty[String]), "the next unit ran"))
      }
    })
  }

  store.test("a caller cancelled after its unit's block was sent is held until the commit is resolved: while the block waits on its way the caller is not let go, and it is when the block has landed and was read back") { db =>
    val (inside, parked, gate) = (new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1))
    val events = new CopyOnWriteArrayList[String]
    val proxy = new FaultProxy(db.server.uri)
    val config = Engines.config(db, Engines.Units)
    run(ClickHouseEngine.resource(config.copy(endpoint = config.endpoint.copy(uri = proxy.uri))).evalTap(_.createTables(Nil)).use { engine =>
      for {
        // The block of the unit waits in the proxy until the case lets it through.
        _ <- IO(proxy.arm(FaultProxy.commit, Fault.Pause(parked, gate)))
        arrived <- IO.deferred[Unit]
        caller <- Holding.unit(engine, arrived.complete(()).void) { unit => unit.put(row("item", "a", "sent")); events.add("the work ended"); inside.countDown() }
          .onCancel(IO.blocking(events.add(s"the caller was let go with ${units(db)} unit committed")).void).start
        _ <- IO.race(arrived.get, caller.join) *> IO.blocking { await(inside); await(parked) }
        cancelling <- caller.cancel.start
        _ <- IO.blocking(Holding.await(engine, 1))
        held <- IO.blocking((events.asScala.toList, units(db)))
        _ <- IO(gate.countDown())
        _ <- cancelling.joinWithNever
        outcome <- caller.join
        after <- IO.blocking((engine.holding, bodies(db)))
      } yield {
        assertEquals(held, (List("the work ended"), 0L), "the caller was let go while its block was on its way")
        assert(outcome.isCanceled, outcome)
        assertEquals(events.asScala.toList, List("the work ended", "the caller was let go with 1 unit committed"))
        assertEquals(after, (0, Vector("sent")))
      }
    }.guarantee(IO.blocking(proxy.close())))
  }

  // The second half of the answer to a cancelled caller that the entry's sentence gives: "for a commit in doubt at the
  // unit's deadline, where the answer is outcome-unknown". The case above holds a caller to a commit that the server
  // acknowledges; it does not tell a caller held to its unit's ANSWER from one held until the writer has resolved the
  // slot, which for a commit in doubt comes later, and without a bound (the first review's missing-behavior-cases).
  store.test("a caller cancelled after its unit's block was sent is held to the unit's answer and no longer: where the commit stays in doubt it is let go at the unit's deadline, when the unit is answered outcome-unknown, while the writer still resolves the slot and the next unit waits behind it") { db =>
    val pace = new ManualPace
    val wire = new Lossy(db.wire())
    val events = new CopyOnWriteArrayList[String]
    val opened = new AtomicLong(0)
    val bound = Engines.Units.duration
    run(Engines.over(db, Engines.Units, wire, pace).use { engine =>
      (for {
        // The engine's first unit, which registers its writer: the unit of the case is like every unit after it.
        _ <- engine.write(_.put(row("item", "base", "before")))
        _ <- IO(wire.lose())
        arrived <- IO.deferred[Unit]
        caller <- Holding.unit(engine, arrived.complete(()).void) { unit => opened.set(pace.nanos()); unit.put(row("item", "a", "in doubt")); events.add("the work ended") }
          .onCancel(IO(events.add(s"the caller was let go, at or after the unit's deadline: ${pace.nanos() - opened.get >= bound.toNanos}")).void).start
        _ <- IO.race(arrived.get, caller.join) *> IO.blocking(await(wire.parked))
        next <- Holding.arriving(engine) { unit => events.add("the next unit ran"); unit.get("item", "a").map(_.body) }
        cancelling <- caller.cancel.start
        _ <- IO.blocking(Holding.await(engine, 1))
        held <- IO((events.asScala.toList, pace.nanos() - opened.get))
        // The block is lost on its way, and so is every statement after it: the commit is in doubt and stays so. The
        // writer's pauses between its attempts move the engine's clock, each by its length, to the unit's deadline.
        _ <- IO(wire.gate.countDown())
        _ <- cancelling.joinWithNever.timeoutTo(20.seconds, IO.raiseError(new AssertionError("the cancelled caller was not let go while its commit was in doubt")))
        outcome <- caller.join
        doubt <- IO((events.asScala.toList, engine.holding, engine.waiting, wire.losing))
        // The store answers again: the writer resolves the slot, and the unit behind it runs on what it left.
        _ <- IO(wire.heal())
        seen <- next
        after <- IO.blocking((units(db), bodies(db)))
      } yield {
        assertEquals(held, (List("the work ended"), 0L), "the caller was let go, or the engine's clock moved, while the block waited on its way")
        assert(outcome.isCanceled, outcome)
        assertEquals(doubt, (List("the work ended", "the caller was let go, at or after the unit's deadline: true"), 0, 1, true),
          "the caller was not let go at its unit's answer, or the next unit ran while the commit was in doubt")
        assertEquals(bound, 60.seconds)
        // The repeat of the block landed once the store answered: a unit answered outcome-unknown is whole or absent.
        assertEquals((seen, after), (Option("in doubt"), (2L, Vector("in doubt", "before"))))
      // A case that failed opens the wire again: the writer is not left inside it, and the engine closes.
      }).guarantee(IO { wire.gate.countDown(); wire.heal() })
    })
  }
}
