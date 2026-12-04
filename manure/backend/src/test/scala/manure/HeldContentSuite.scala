package manure

import cats.effect.{Deferred,IO,Resource}
import cats.effect.unsafe.{IORuntime,IORuntimeConfig,Scheduler}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import fs2.Stream
import java.nio.channels.ClosedChannelException
import java.util.concurrent.atomic.{AtomicBoolean,AtomicInteger}
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.*

/** The owner of the content that answers hold open ([[HeldContent]]; slice M-R1, owner decision Q355): the claim
  * between a body's first pull and the backstop, and each way a content is closed. The content of these cases is a
  * probe that counts its opens, its closes and its reads, and refuses a read while it is closed, as an open file of
  * the payload root does. No case is decided by a clock: the backstop is an effect the case completes, and what
  * another fiber is about to reach is waited for. Where the subject is the order of two fibers' steps, which no
  * effect of a case can make, the case runs on a runtime that makes it ([[Stepwise]]). The bound of a case is for a
  * content that is never closed.
  */
final class HeldContentSuite extends munit.FunSuite:
  private val Bound = 30.seconds
  private def run(body: IO[Unit]): Unit = body.timeout(Bound).unsafeRunSync()
  /** Until `condition` holds: for a state that another fiber is about to reach. */
  private def eventually(condition: IO[Boolean]): IO[Unit] = condition.flatMap(held => if held then IO.unit else IO.cede *> eventually(condition))
  private final class Probe:
    val opens = new AtomicInteger
    val closes = new AtomicInteger
    val reads = new AtomicInteger
    val refused = new AtomicInteger
    private var open = false
    /** One block; a closed content refuses the read, as a closed file of the root does. */
    def read(): Byte = synchronized {
      if !open then { refused.incrementAndGet(); throw new ClosedChannelException }
      reads.incrementAndGet(); 1
    }
    private def opened(): Probe = synchronized { opens.incrementAndGet(); open = true; this }
    private def closed(): Unit = synchronized { open = false; closes.incrementAndGet(); () }
    val resource: Resource[IO,Probe] = Resource.make(IO(opened()))(_ => IO(closed()))
    /** The content behind an open that cannot be ended once it began, and opens at its end: as a unit of work of a
      * store that opens a file cannot. */
    def after(unit: IO[Unit]): Resource[IO,Probe] = Resource.make(unit *> IO(opened()))(_ => IO(closed()))
    /** The content whose close ends when `unit` has: a close that the case holds for as long as it needs. */
    def closedAfter(unit: IO[Unit]): Resource[IO,Probe] = Resource.make(IO(opened()))(_ => unit *> IO(closed()))
    /** Its opens, closes, reads and refused reads. */
    def counts: (Int,Int,Int,Int) = (opens.get,closes.get,reads.get,refused.get)
    /** A stream of `blocks` reads of it. */
    def blocks(count: Int): Stream[IO,Byte] = Stream.eval(IO(read())).repeatN(count.toLong)
  /** An owner whose backstop runs out when the case says so, with what says so. */
  private def patient: IO[(Deferred[IO,Unit],HeldContent)] = Deferred[IO,Unit].map(ranOut => (ranOut,new HeldContent(ranOut.get)))
  private def unavailable(result: Either[Throwable,Unit]): Boolean = result.left.toOption.exists { case e: DomainError => e.code == "unavailable"; case _ => false }
  /** A runtime of a case's own, on which the order of the fibers' steps is known. Every fiber gives way after each
    * step it takes (the runtime checks for a cancellation at every step and lets a fiber take one step at a time);
    * one thread takes all the steps, the one that calls [[run]]; and of the fibers that can take a step, the one
    * this runtime saw first takes it. So a fiber takes no step while a fiber that was begun before it can take one:
    * the fiber of the case, which is the first, is never kept waiting by a fiber it began, and a fiber it began
    * stands still, between two of its steps, for as long as the case goes on. Nothing sleeps here; a case in which no
    * fiber can take a step, or which takes more than [[Stepwise.Most]] steps, has failed.
    *
    * It rests on how cats-effect 3.7.1 runs fibers: with a `cancelationCheckThreshold` of 1 and an
    * `autoYieldThreshold` of 2 a fiber takes one step of its run loop a turn and then hands itself, the same object
    * every time, back to the executor, which is how this runtime knows the fibers apart and takes them in the order
    * it saw them. A case on it asserts first where it stands, before it asserts what follows from standing there,
    * and says in its own comment how much that first assertion establishes; a mutation of the main source is the
    * guard of each case beside it. It is test code of this suite and of nothing else. */
  private final class Stepwise:
    private val seen = new java.util.IdentityHashMap[Runnable,Integer]
    private val ready = new java.util.ArrayList[Runnable]
    /** Which fiber took each turn so far, each as the number under which this runtime first saw it: the fiber of
      * the case is 0. The runtime's own record, for a case that says where it stands. */
    private val turns = new scala.collection.mutable.ArrayBuffer[Int]
    /** The number of the turn in progress, the turns counted from 1; and the fiber that is taking it. For an effect
      * of a case to note where it runs. */
    def taken: Int = turns.size
    def running: Int = turns.last
    /** The fiber that took turn `turn`. */
    def tookTurn(turn: Int): Int = turns(turn-1)
    /** The first turn after turn `after` that fiber `of` took, if it took one. */
    def firstTurn(of: Int,after: Int): Option[Int] = (after+1 to turns.size).find(turn => tookTurn(turn) == of)
    /** The fibers that took the turns from turn `from` on, the one in progress included. */
    def since(from: Int): Vector[Int] = (from to turns.size).map(tookTurn).toVector
    private val steps = new ExecutionContext:
      def execute(fiber: Runnable): Unit = Stepwise.this.synchronized { seen.putIfAbsent(fiber,seen.size); ready.add(fiber); () }
      def reportFailure(cause: Throwable): Unit = throw cause
    private val clock = new Scheduler:
      def sleep(delay: FiniteDuration,task: Runnable): Runnable = throw new UnsupportedOperationException("nothing sleeps on this runtime")
      def nowMillis(): Long = System.currentTimeMillis()
      def monotonicNanos(): Long = System.nanoTime()
    private val runtime = IORuntime(steps,steps,clock,() => (),IORuntimeConfig(1,2))
    /** The fiber that takes the next step: of those that can, the one seen first. */
    private def next(): Runnable = synchronized {
      if ready.isEmpty then throw new IllegalStateException("no fiber can take a step")
      val first = (0 until ready.size).minBy(index => seen.get(ready.get(index)).intValue)
      turns += seen.get(ready.get(first)).intValue
      ready.remove(first)
    }
    /** Runs `body` to its end on this runtime, which is given up afterwards: one case, one runtime. */
    def run[A](body: IO[A]): A =
      var outcome = Option.empty[Either[Throwable,A]]
      try
        body.unsafeRunAsync(result => outcome = Some(result))(using runtime)
        var taken = 0
        while outcome.isEmpty do
          if taken == Stepwise.Most then throw new IllegalStateException(s"more than ${Stepwise.Most} steps")
          taken += 1
          next().run()
        outcome.get.fold(failed => throw failed,identity)
      finally runtime.shutdown()
  private object Stepwise:
    val Most = 100000
  /** Whether, on [[Stepwise]], a fiber that has just told something to an older fiber takes its next step, into an
    * uncancelable region, before the older fiber has ended it. The fiber of this question has the shape the owner's
    * line had while its guarantee stood after the telling: tell, then enter a guarantee. As cats-effect 3.7.1 runs
    * fibers the answer is no: the teller gives way after the step of the telling, and the older fiber's
    * cancellation finds it before its next. A runtime on which the answer is yes does not hold an owner in the gap
    * between its telling and its guarantee, whatever its record of turns says. */
  private def aTellerGoesOn: Boolean =
    val entered = new AtomicBoolean(false)
    new Stepwise().run { for
      told <- Deferred[IO,Unit]
      teller <- (told.complete(()) *> IO.uncancelable(_ => IO(entered.set(true)))).start
      _ <- told.get
      _ <- teller.cancel
    yield () }
    entered.get

  test("a body that is read to its end closes its content, and has closed it when its run ends; nothing is held afterwards") { run { for
    (_,held) <- patient
    probe = new Probe
    body <- held.open(probe.resource)(opened => opened.body(opened.value.blocks(3)))
    before <- (IO(probe.counts),held.holding).tupled
    bytes <- body.compile.toVector
    after <- (IO(probe.counts),held.holding).tupled
    _ <- IO {
      assertEquals(before,((1,0,0,0),1))
      assertEquals(bytes,Vector.fill(3)(1.toByte))
      assertEquals(after,((1,1,3,0),0))
    }
  yield () }}
  test("a body that fails, a reader that takes one block and goes, and a reader that is ended while it waits for the next: each has closed its content when its run ends") { run {
    val failure = new IllegalStateException("the read failed")
    for
      (_,held) <- patient
      failed = new Probe
      failing <- held.open(failed.resource)(opened => opened.body(opened.value.blocks(1) ++ Stream.raiseError[IO](failure)))
      raised <- failing.compile.drain.attempt
      left = new Probe
      leaving <- held.open(left.resource)(opened => opened.body(opened.value.blocks(3)))
      taken <- leaving.take(1).compile.toVector
      ended = new Probe
      first <- Deferred[IO,Unit]
      waiting <- held.open(ended.resource)(opened => opened.body(opened.value.blocks(1) ++ Stream.eval(first.complete(()) *> IO.never)))
      reader <- waiting.compile.drain.start
      _ <- first.get
      _ <- reader.cancel
      holding <- held.holding
      _ <- IO {
        assertEquals((raised,failed.counts),(Left(failure),(1,1,1,0)))
        assertEquals((taken.size,left.counts),(1,(1,1,1,0)))
        assertEquals(ended.counts,(1,1,1,0))
        assertEquals(holding,0)
      }
    yield ()
  }}
  test("the claim, the backstop first: a content whose body nobody began is closed when the backstop runs out and not before; a body that begins afterwards fails unavailable and makes no read of the content") { run { for
    (ranOut,held) <- patient
    probe = new Probe
    body <- held.open(probe.resource)(opened => opened.body(opened.value.blocks(3)))
    waited <- (IO.cede.replicateA_(64) *> IO(probe.counts),held.holding).tupled
    _ <- ranOut.complete(())
    _ <- eventually(held.holding.map(_ == 0))
    closed <- IO(probe.counts)
    late <- body.compile.drain.attempt
    _ <- IO {
      assertEquals(waited,((1,0,0,0),1),"before the backstop ran out")
      assertEquals(closed,(1,1,0,0),"after it")
      assert(unavailable(late),late.toString)
      assertEquals(probe.counts,(1,1,0,0),"the late body read nothing, and no read was refused: it made none")
    }
  yield () }}
  test("the claim, the body first: a body that began keeps its content when the backstop runs out, reads to its end, and closes the content then") { run { for
    (ranOut,held) <- patient
    probe = new Probe
    begun <- Deferred[IO,Unit]
    go <- Deferred[IO,Unit]
    body <- held.open(probe.resource)(opened => opened.body(opened.value.blocks(1) ++ Stream.exec(begun.complete(()) *> go.get) ++ opened.value.blocks(2)))
    reader <- body.compile.toVector.start
    _ <- begun.get
    _ <- ranOut.complete(())
    // The backstop has nothing to do with a body that began. Were it to close the content, it would do so here.
    during <- (IO.cede.replicateA_(64) *> IO.sleep(50.millis) *> IO(probe.counts),held.holding).tupled
    _ <- go.complete(())
    bytes <- reader.joinWithNever
    after <- (IO(probe.counts),held.holding).tupled
    _ <- IO {
      assertEquals(during,((1,0,1,0),1),"while the body is read, after the backstop ran out")
      assertEquals(bytes.size,3)
      assertEquals(after,((1,1,3,0),0))
    }
  yield () }}
  test("the claim is one decision: when a body's first pull and the backstop come together, either the body reads its content whole or it fails unavailable without a read, and the content is closed once either way") { run {
    (1 to 200).toVector.traverse { _ => for
      (ranOut,held) <- patient
      probe = new Probe
      body <- held.open(probe.resource)(opened => opened.body(opened.value.blocks(2)))
      (read,_) <- (body.compile.toVector.attempt,ranOut.complete(())).parTupled
      _ <- eventually(held.holding.map(_ == 0))
    yield (read,probe.counts) }.map { outcomes =>
      val (whole,gaveUp) = outcomes.partition(_._1.isRight)
      whole.foreach((read,counts) => assertEquals((read.map(_.size),counts),(Right(2),(1,1,2,0))))
      gaveUp.foreach((read,counts) => { assert(unavailable(read.void),read.toString); assertEquals(counts,(1,1,0,0)) })
      assertEquals(whole.size + gaveUp.size,200)
    }
  }}
  test("a body is run once: a second run fails unavailable and makes no read of the closed content") { run { for
    (_,held) <- patient
    probe = new Probe
    body <- held.open(probe.resource)(opened => opened.body(opened.value.blocks(2)))
    _ <- body.compile.drain
    again <- body.compile.drain.attempt
    _ <- IO { assert(unavailable(again),again.toString); assertEquals(probe.counts,(1,1,2,0)) }
  yield () }}
  test("no open without an owner: an open that is refused raises its refusal and holds nothing; an answer that fails has its content closed before its failure is raised") { run {
    val refusal = DomainError("not-found")
    val failure = new IllegalStateException("the answer failed")
    for
      (_,held) <- patient
      refused <- held.open(Resource.eval(IO.raiseError[Probe](refusal)))(_ => ()).attempt
      probe = new Probe
      failed <- held.open(probe.resource)(_ => throw failure).attempt
      closed <- IO(probe.counts)
      // The owner of an open that was refused tells its request the refusal and is forgotten after that: the request
      // can go on a step before its owner has left the count. That order is right, so the case waits for the count
      // and does not ask for it at once: a refused open holds no content that somebody could find open, and the end
      // of the service waits for every owner that is still counted.
      _ <- eventually(held.holding.map(_ == 0))
      _ <- IO {
        assertEquals(refused,Left(refusal))
        assertEquals(failed,Left(failure))
        assertEquals(closed,(1,1,0,0),"when the answer's failure was raised")
      }
    yield ()
  }}
  test("a request that is ended while its open is in progress: an open that waits is ended and opens nothing; one that opens all the same has its content closed before the request's end completes") { run { for
    (_,held) <- patient
    // An open that waits where it can be ended, as an open of a file waits for the gate.
    waiting = new Probe
    arrived <- Deferred[IO,Unit]
    request <- held.open(Resource.eval(arrived.complete(()) *> IO.never[Unit]).flatMap(_ => waiting.resource))(_ => ()).start
    _ <- arrived.get
    _ <- request.cancel
    // An open that cannot be ended once it began, and opens: the request's end waits for it, and for the close.
    late = new Probe
    inside <- Deferred[IO,Unit]
    release <- Deferred[IO,Unit]
    second <- held.open(late.after(inside.complete(()) *> release.get))(_ => ()).start
    _ <- inside.get
    ending <- second.cancel.start
    pending <- (ending.join.as(true).timeoutTo(50.millis,IO.pure(false)),IO(late.counts)).tupled
    _ <- release.complete(())
    _ <- ending.joinWithNever
    after <- (IO(late.counts),held.holding).tupled
    _ <- IO {
      assertEquals(waiting.counts,(0,0,0,0))
      assertEquals(pending,(false,(0,0,0,0)),"the request's end waits for its open")
      assertEquals(after,((1,1,0,0),0),"when the request's end completed")
    }
  yield () }}
  test("the end of the service closes every content that is still open, whether its body began or not, and has closed them when it returns; a body that was being read fails at its next read, which the content refuses; nothing is opened afterwards") { run { for
    (_,held) <- patient
    never = new Probe
    dropped <- held.open(never.resource)(opened => opened.body(opened.value.blocks(2)))
    reading = new Probe
    begun <- Deferred[IO,Unit]
    go <- Deferred[IO,Unit]
    body <- held.open(reading.resource)(opened => opened.body(opened.value.blocks(1) ++ Stream.exec(begun.complete(()) *> go.get) ++ opened.value.blocks(1)))
    reader <- body.compile.drain.attempt.start
    _ <- begun.get
    before <- held.holding
    _ <- held.end
    ended <- (IO((never.counts,reading.counts)),held.holding).tupled
    _ <- go.complete(())
    read <- reader.joinWithNever
    late <- dropped.compile.drain.attempt
    after = new Probe
    refused <- held.open(after.resource)(_ => ()).attempt
    _ <- IO {
      assertEquals(before,2)
      assertEquals(ended,(((1,1,0,0),(1,1,1,0)),0),"when the end returned")
      assert(read.left.exists(_.isInstanceOf[ClosedChannelException]),read.toString)
      assertEquals(reading.counts,(1,1,1,1),"the read after the end was refused by the content")
      assert(unavailable(late),late.toString)
      assertEquals(never.counts,(1,1,0,0))
      assert(unavailable(refused),refused.toString)
      assertEquals(after.counts,(0,0,0,0))
    }
  yield () }}
  test("the end of the service that comes when the owner has just told the content to its request, before the owner takes another step: the claim is decided before the content is closed, and the body that is begun afterwards fails unavailable without a read of the content") {
    // No effect of a case stands between the owner's telling and its wait, so the owner cannot be held there by one.
    // The order of the steps holds it: the request was begun before its owner, so from the step in which the owner
    // tells it the content the owner takes no step until the request waits again, and the request, which has its
    // answer by then, waits next for the end of the service, which waits for the owner.
    //
    // Where the case stands is asserted first, from three things the runtime itself shows. (1) On this runtime a
    // fiber that has told an older one takes no step into a guarantee before the older one ends it
    // (`aTellerGoesOn`): a turn is one step, also at a telling. (2) By the runtime's record of turns, the turn
    // before the request went on was its owner's, the telling, and every turn from there until the end was asked
    // was the request's own: the owner took none. (3) The request has the open content, and the owner's wait was
    // not begun. A schedule that lets the owner past its telling before the end is asked fails (1) or (2), and so
    // fails the case before the outcome is looked at. What these do not show is the owner's place inside its own
    // step; the mutation that moves the guarantee back behind the telling is the guard of that.
    val waiting = new AtomicBoolean(false)
    val held = new HeldContent(IO(waiting.set(true)) *> IO.never)
    val probe = new Probe
    val steps = new Stepwise
    var owner = (-1,0)
    val (stood,late) = steps.run { for
      // The owner is the fiber that opens the content: its number, and the turn in which it opened.
      body <- held.open(Resource.eval(IO { owner = (steps.running,steps.taken) }).flatMap(_ => probe.resource))(opened => opened.body(opened.value.blocks(1)))
      stood <- IO {
        val resumed = steps.firstTurn(of = 0,after = owner._2).getOrElse(fail("the request took no turn after the open"))
        (steps.tookTurn(resumed-1) == owner._1,steps.since(resumed).distinct,waiting.get,probe.counts)
      }
      _ <- held.end
      late <- body.compile.drain.attempt
    yield (stood,late) }
    assert(!aTellerGoesOn,"on this runtime a fiber that told an older one went on into a guarantee before it was ended: the case does not stand in the gap")
    assertEquals(stood,(true,Vector(0),false,(1,0,0,0)),"where the case stands when it ends the service: the turn before the request went on was the owner's, every turn since was the request's, the owner's wait is not begun, and the request has the open content")
    assert(unavailable(late),late.toString)
    assertEquals(probe.counts,(1,1,0,0),"opened and closed once, never read, and no read refused")
  }
  test("a second end of the service beside a first returns when everything is closed, as the first does, and not before") {
    // The first end is held inside the close of a content. What lets that close go is begun last of all, so on this
    // runtime it takes its step when no fiber begun before it can take one: when the second end, the case's own,
    // waits as well. A second end that returned at once would find the content open.
    //
    // The first assertion says that the content is open, in the first end's close, when the second end is begun. It
    // does not say that what lets the close go waits for the second end: that is the runtime's order, which the
    // case of the telling checks on this same runtime, and the mutation that makes a second end return at once is
    // the guard of this case.
    val held = new HeldContent(IO.never)
    val probe = new Probe
    val (beside,after) = new Stepwise().run { for
      closing <- Deferred[IO,Unit]
      release <- Deferred[IO,Unit]
      _ <- held.open(probe.closedAfter(closing.complete(()) *> release.get))(_ => ())
      first <- held.end.start
      _ <- closing.get
      _ <- release.complete(()).start
      beside <- IO(probe.counts)
      _ <- held.end
      after <- IO(probe.counts)
      _ <- first.joinWithNever
    yield (beside,after) }
    assertEquals(beside,(1,0,0,0),"when the second end is begun the first is closing the content")
    assertEquals(after,(1,1,0,0),"when the second end returned")
  }
  // An owner that has not taken its first step. A fiber that is ended then runs nothing of itself, so what ends it
  // has to answer its request and forget it. Each case stands there by the order of turns: the request is the older
  // side of a pair, it starts its owner, counts it and waits for the open; the other side was begun before the
  // owner, so it takes its turn first. It asserts first what the runtime's record shows of that: only the case,
  // the request and the other side have taken a turn, nothing is opened, and one owner is counted.
  test("a request that is ended while its owner has not taken its first step: the owner is ended, opens nothing and is forgotten") {
    val held = new HeldContent(IO.never)
    val probe = new Probe
    val steps = new Stepwise
    val (stood,after) = steps.run { for
      stood <- IO.race(held.open(probe.resource)(_ => ()),for
        turns <- IO((steps.since(1).distinct.sorted,probe.counts))
        counted <- held.holding
      yield (turns,counted))
      after <- held.holding
    yield (stood,after) }
    assertEquals(stood,Right(((Vector(0,1,2),(0,0,0,0)),1)),"where the case stands when the other side ends the request")
    assertEquals((after,probe.counts),(0,(0,0,0,0)),"the owner is forgotten, and nothing was opened")
  }
  test("the end of the service that comes while an owner has not taken its first step: the owner is ended and opens nothing, and its request is answered unavailable") {
    val held = new HeldContent(IO.never)
    val probe = new Probe
    val steps = new Stepwise
    val (answered,stood) = steps.run(IO.both(held.open(probe.resource)(_ => ()).attempt,for
      turns <- IO((steps.since(1).distinct.sorted,probe.counts))
      counted <- held.holding
      _ <- held.end
    yield (turns,counted)))
    assertEquals(stood,((Vector(0,1,2),(0,0,0,0)),1),"where the case stands when the other side ends the service")
    assert(unavailable(answered),answered.toString)
    assertEquals(probe.counts,(0,0,0,0),"nothing was opened")
  }
  test("the request's time, which is how long the service keeps the file of an answer nobody reads, is 30 s where the configuration names none") {
    BackendFixture.resource(false).use(f => IO(assertEquals(f.config.requestTimeout,30.seconds))).unsafeRunSync()
  }
