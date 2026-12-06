package manure.storage.clickhouse

import cats.effect.IO
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.Row

/** What a start accepted of the two rows of `manure.root` that say which payload root the store belongs to: the
  * binding's and the receipt's of a root-identity migration.
  *
  * `receipt`: the receipt's row as the start's unit of the binding read it; none in a store without a receipt.
  *
  * `binding`: the binding's row as the start's work last saw it in that unit, read or adopted, or that it saw a
  * store without one; and none at all where that work did not ask for the binding. A start that enforces no binding
  * (`unsafe-off`) does not ask, compares none, and has none compared afterwards.
  */
private[clickhouse] final case class RootAccepted(receipt: Option[Row],binding: Option[Option[Row]]):
  /** Whether the two rows, as a unit read them at its own head, are what the start accepted. */
  def holds(binding: Option[Row],receipt: Option[Row]): Boolean = receipt == this.receipt && this.binding.forall(_ == binding)

/** The fence of a serving storage (the design's 5.2), which stands where the stores that show their connected
  * clients have the sample of them: what the process's start accepted of the store's two rows about its payload
  * root, kept for as long as the process serves.
  *
  * The start-up port fills it when the start's unit of the binding has committed ([[ClickHouseStartup]]); every unit
  * of work that may write reads the two rows at its own head and is judged by it ([[UnitRows]]). Where the rows are
  * not what the start accepted, the unit fails `root-binding-changed` ([[StoreRefusal]]) and wrote nothing. A unit's
  * block lands only in the slot after the head the unit read, so once a root-identity migration's first unit, which
  * writes the receipt, has landed, nothing of this process is committed under the binding it started on: a unit
  * that read the rows before lost its slot to that unit, and one that opens afterwards reads the receipt.
  *
  * It refuses a unit's writes to the store. It does not reach file work that is under way, and it does not judge the
  * units that only read: a root-identity migration changes the form of the binding and never the root it names.
  */
private[clickhouse] final class RootFence:
  private val accepted = new AtomicReference(Option.empty[RootAccepted])
  private val raised = new CompletableFuture[Unit]()
  /** What the start that has just ended its unit of the binding accepted: from now on the units are judged by it. */
  def accept(found: RootAccepted): Unit = accepted.set(Some(found))
  /** What the start accepted.
    * @throws IllegalStateException in a storage whose start has not ended its unit of the binding: it has accepted
    *   nothing, and no unit of work that may write runs before it has */
  def started: RootAccepted = accepted.get.getOrElse(throw new IllegalStateException(
    "no unit of work that may write runs before the start has ended its unit of the binding"))
  /** A unit was refused by the fence. */
  def raise(): Unit = { raised.complete(()); () }
  /** Ends once a unit of work that may write was refused by the fence, and not before: the store is another
    * binding's than this process started on, and the process is to end, as it ends on the engine's fault
    * (`ClickHouseEngine.faulted`). The fence ends nothing itself: a service races this with its serving. */
  def refused: IO[Unit] = IO.fromCompletableFuture(IO(raised.thenApply[Unit](_ => ())))
  /** Whether a unit was refused by the fence so far, which is what [[refused]] ends on: asked without a wait, for a
    * suite that holds that the signal has not ended, as `ClickHouseEngine.holding` is for the suites. */
  def signalled: Boolean = raised.isDone
private[clickhouse] object RootFence:
  import ManureKinds.*
  val Binding: (String,String) = Root -> BindingKey
  val Receipt: (String,String) = Root -> ReceiptKey
  /** The two rows a unit that may write reads to be judged. */
  val Keys: Vector[(String,String)] = Vector(Binding,Receipt)
