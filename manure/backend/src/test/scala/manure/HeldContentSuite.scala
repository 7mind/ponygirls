package manure

import cats.effect.{Deferred,IO,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import fs2.Stream
import java.nio.channels.ClosedChannelException
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*

/** The owner of the content that answers hold open ([[HeldContent]]; slice M-R1, owner decision Q355): the claim
  * between a body's first pull and the backstop, and each way a content is closed. The content of these cases is a
  * probe that counts its opens, its closes and its reads, and refuses a read while it is closed, as an open file of
  * the payload root does. No case is decided by a clock: the backstop is an effect the case completes, and what
  * another fiber is about to reach is waited for. The bound of a case is for a content that is never closed.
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
    /** Its opens, closes, reads and refused reads. */
    def counts: (Int,Int,Int,Int) = (opens.get,closes.get,reads.get,refused.get)
    /** A stream of `blocks` reads of it. */
    def blocks(count: Int): Stream[IO,Byte] = Stream.eval(IO(read())).repeatN(count.toLong)
  /** An owner whose backstop runs out when the case says so, with what says so. */
  private def patient: IO[(Deferred[IO,Unit],HeldContent)] = Deferred[IO,Unit].map(ranOut => (ranOut,new HeldContent(ranOut.get)))
  private def unavailable(result: Either[Throwable,Unit]): Boolean = result.left.toOption.exists { case e: DomainError => e.code == "unavailable"; case _ => false }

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
  test("the request's time, which is how long the service keeps the file of an answer nobody reads, is 30 s where the configuration names none") {
    BackendFixture.resource(false).use(f => IO(assertEquals(f.config.requestTimeout,30.seconds))).unsafeRunSync()
  }
