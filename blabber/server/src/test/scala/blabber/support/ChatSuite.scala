package blabber.support

import blabber.domain.{Fault, FaultCode, FaultReason}
import cats.effect.IO
import scala.concurrent.duration.*

/** The base of the server's suites. Every case of them runs under the guard of owner decision Q266
  * (`ponygirls.auth.DerivationsOutsideUnits`): one in which a password is verified or hashed inside the work of a unit
  * of work of the account storage fails, on the in-memory store, behind the store that writes later and on PostgreSQL
  * alike. The routes' fixture counts the units (`blabber.http.Routes.over`). */
abstract class ChatSuite extends munit.FunSuite with ponygirls.auth.DerivationsOutsideUnits {
  import cats.effect.unsafe.implicits.global
  /** How long one case of the suite may run: a value of the leg the suite runs on (owner decision Q297), stated by the
    * leg with its cost. A suite of a leg gives its leg's; every other suite has [[ChatSuite.Bound]]. */
  protected def bound: FiniteDuration = ChatSuite.Bound
  override def munitTimeout: Duration = bound + 30.seconds
  /** How long [[eventually]] polls before it reports that the state was never reached. */
  private val EventuallyBound = 30.seconds

  /** A test body blocks its thread, which munit's own timeout cannot interrupt: a program that never ends fails here. */
  def run[A](program: IO[A]): A =
    program.timeoutTo(bound, IO.raiseError(new AssertionError(s"the test did not end within $bound"))).unsafeRunSync()
  /** A refusal with `code` and without a reason (ruling R27: a reason only where the contract lists one). */
  def expectFault[A](program: IO[A], code: FaultCode): IO[Fault] = refusal(program, code, None)
  /** A refusal with `code` and `reason`. */
  def expectRefusal[A](program: IO[A], code: FaultCode, reason: FaultReason): IO[Fault] = refusal(program, code, Some(reason))
  private def refusal[A](program: IO[A], code: FaultCode, reason: Option[FaultReason]): IO[Fault] = program.attempt.map {
    case Left(fault: Fault) => assertEquals((fault.code, fault.reason), (code, reason), fault.message); fault
    case Left(other) => fail(s"expected ${code.wire}, got ${other.getClass.getName}")
    case Right(_) => fail(s"expected ${code.wire}, the operation succeeded")
  }
  /** Waits for a state the system reaches by itself; the outcome does not depend on how long that takes. */
  def eventually(what: String)(condition: IO[Boolean]): IO[Unit] = {
    def poll: IO[Unit] = condition.flatMap(reached => if (reached) IO.unit else IO.sleep(2.millis) *> poll)
    poll.timeoutTo(EventuallyBound, IO.raiseError(new AssertionError("never reached: " + what)))
  }
}
object ChatSuite {
  /** The bound of a case on the in-memory store, behind the store that writes later and on PostgreSQL, and of every
    * suite that runs on one store or on none. */
  val Bound: FiniteDuration = 60.seconds
}
