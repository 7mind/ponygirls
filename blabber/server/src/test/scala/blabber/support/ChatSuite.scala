package blabber.support

import blabber.domain.{Fault, FaultCode, FaultReason}
import cats.effect.IO
import cats.effect.unsafe.IORuntime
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
  /** The bound of the one case `name` (a test's whole name) where the suite's leg declares a bound of its own for
    * that case, with its cost beside it (owner decision Q327); the suite's [[bound]] for every other case, and for a
    * name the suite does not know. */
  protected def boundOf(name: String): FiniteDuration = bound
  /** The name of the case whose body is running: set on entering the body of every test of the suite and cleared on
    * leaving it ([[munitTestTransforms]]). The cases of a suite run one after another. */
  @volatile private var running = Option.empty[String]
  /** The bound that holds now: the running case's; the suite's while no case of it runs. Whatever goes wrong with the
    * name (none set, a name no leg declared) gives the suite's bound, never a longer one. */
  private def within: FiniteDuration = running.fold(bound)(boundOf)
  /** munit reads this inside a test's body, each time the body is called (`BaseFunSuite.waitForCompletion`, munit
    * 1.3.6), so behind the transform below it is the running case's own. */
  override def munitTimeout: Duration = ChatSuite.outerBound(within)
  /** Every test of the suite names itself while its body runs. The transform is the last, so it is the outermost:
    * the name is set before anything of the body, munit's own reading of [[munitTimeout]] included. */
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+
    new TestTransform("the bound of the running case", test => test.withBody { () => running = Some(test.name); try test.body() finally running = None })

  def run[A](program: IO[A]): A = ChatSuite.run(program, within)
  private val checks = new ChatChecks((actual, expected, clue) => assertEquals(actual, expected, clue), message => fail(message))
  export checks.{eventually, expectFault, expectRefusal}
}

private[blabber] final class ChatChecks(
  assertEquals: ((FaultCode, Option[FaultReason]), (FaultCode, Option[FaultReason]), String) => Unit,
  fail: String => Nothing
) {
  /** How long [[eventually]] polls before it reports that the state was never reached. */
  private val EventuallyBound = 30.seconds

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
  private[blabber] def outerBound(limit: FiniteDuration): FiniteDuration = limit + 30.seconds

  /** A test body blocks its thread, which munit's own timeout cannot interrupt: a program that never ends fails here. */
  private[blabber] def run[A](program: IO[A], limit: FiniteDuration)(using IORuntime): A =
    program.timeoutTo(limit, IO.raiseError(new AssertionError(s"the test did not end within $limit"))).unsafeRunSync()
}
