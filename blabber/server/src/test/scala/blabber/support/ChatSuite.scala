package blabber.support

import blabber.domain.{Fault, FaultCode}
import cats.effect.IO
import scala.concurrent.duration.*

abstract class ChatSuite extends munit.FunSuite {
  import cats.effect.unsafe.implicits.global
  override val munitTimeout: Duration = 60.seconds
  /** How long [[eventually]] polls before it reports that the state was never reached. */
  private val EventuallyBound = 30.seconds

  def run[A](program: IO[A]): A = program.unsafeRunSync()
  def expectFault[A](program: IO[A], code: FaultCode): IO[Fault] = program.attempt.map {
    case Left(fault: Fault) => assertEquals(fault.code, code, fault.message); fault
    case Left(other) => fail(s"expected ${code.wire}, got ${other.getClass.getName}")
    case Right(_) => fail(s"expected ${code.wire}, the operation succeeded")
  }
  /** Waits for a state the system reaches by itself; the outcome does not depend on how long that takes. */
  def eventually(what: String)(condition: IO[Boolean]): IO[Unit] = {
    def poll: IO[Unit] = condition.flatMap(reached => if (reached) IO.unit else IO.sleep(2.millis) *> poll)
    poll.timeoutTo(EventuallyBound, IO.raiseError(new AssertionError("never reached: " + what)))
  }
}
