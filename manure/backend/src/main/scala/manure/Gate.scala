package manure

import cats.effect.{IO,Resource}
import cats.effect.std.Semaphore
import ponygirls.runtime.CheckedIO

/** Hold a side through the whole operation, including every store unit and intervening byte step.
  * A checked refusal must release the permit just as a defect or cancellation does. */
private[manure] trait ArtifactGate[F[+_,+_]]:
  def reading[E,A](work: F[E,A]): F[E,A]
  def mutating[E,A](work: F[E,A]): F[E,A]

private[manure] final class CheckedGate(gate: Gate) extends ArtifactGate[CheckedIO]:
  def reading[E,A](work: CheckedIO[E,A]): CheckedIO[E,A] = gate.reading(work)
  def mutating[E,A](work: CheckedIO[E,A]): CheckedIO[E,A] = gate.mutating(work)

/** The process's exclusion of artifact operations ([[Artifacts]]), with two sides. An operation that changes
  * artifacts or their files holds the mutating side from before its first unit of work until its last file work is
  * done: through the units of a publication and the file work between them, through a deletion's unit and the
  * removal of its trees. An operation that only reads holds the reading side from before its unit of work until its
  * file, if it opens one, is open. What the sides exclude is the gate's kind, which the wiring picks with the store,
  * as it picks the kind of the root lease:
  *
  *  - ''single'' ([[Gate.single]]): both sides take the one permit, so one artifact operation runs at a time, reading
  *    or not. The gate as it was before it had sides: PostgreSQL's wiring and the in-memory store take it, and a
  *    reader that waits for another operation waits here, where it holds no connection.
  *  - ''shared'' ([[Gate.shared]]): readers together, a mutator alone, and a mutator that waits is admitted before the
  *    readers that ask after it. For a store whose units of work that only read do not wait for the units that write:
  *    without the gate a reader could take its state before a deletion committed and look for its file after the
  *    trees were gone. With it a reader reads a state from before the deletion began, and opens its file before the
  *    trees go, or one from after the deletion's unit ended, where the artifact is absent.
  *
  * Whichever the kind, every call of [[Payloads]] is made with a side held (the mutating one for everything but
  * `open`), but the root's own directories at a start, before anything else runs: where the root lease is shared,
  * that is what keeps the file work of two operations from interleaving.
  */
trait Gate:
  def reading[A](work: IO[A]): IO[A]
  def mutating[A](work: IO[A]): IO[A]
object Gate:
  /** The single kind over `permit`, which admits one holder: both sides take it. */
  def single(permit: Semaphore[IO]): Gate = new Gate:
    def reading[A](work: IO[A]): IO[A] = permit.permit.use(_ => work)
    def mutating[A](work: IO[A]): IO[A] = permit.permit.use(_ => work)
  /** A gate of the single kind. */
  def single: IO[Gate] = Semaphore[IO](1L).map(single)
  /** A gate of the shared kind. */
  def shared: IO[Gate] = Semaphore[IO](SharedGate.Readers).map(new SharedGate(_))

/** The shared kind over a semaphore of [[SharedGate.Readers]] permits, which admits its waiters in the order in which
  * they asked: a reader takes one permit, a mutator all of them. A mutator that waits has taken the permits that were
  * free and stands first in the order, so a reader that asks after it waits until it is done; one that gives up while
  * it waits gives back what it took. */
private[manure] final class SharedGate(permits: Semaphore[IO]) extends Gate:
  def reading[A](work: IO[A]): IO[A] = permits.permit.use(_ => work)
  def mutating[A](work: IO[A]): IO[A] =
    Resource.makeFull[IO,Unit](poll => poll(permits.acquireN(SharedGate.Readers)))(_ => permits.releaseN(SharedGate.Readers)).use(_ => work)
private[manure] object SharedGate:
  /** Every permit of the gate: more readers than a process admits requests. */
  val Readers: Long = Int.MaxValue.toLong
