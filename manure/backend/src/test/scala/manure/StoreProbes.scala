package manure

import cats.effect.IO
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import ponygirls.retrieval.{RetrievalReads,RetrievalStore,RetrievalUnit}
import ponygirls.storage.{StorageFailure,StorageFailureClass}

/** Where a unit of work that a case fails stands when the store's failure is raised. */
enum FaultPoint:
  /** Before the unit runs: nothing of it exists. */
  case Refused
  /** After the unit ended and kept its work: the store's answer was lost. */
  case AfterCommit

/** The storage ports of a case over the fixture's, failing the units of work a case names as a store itself fails
  * them (`ponygirls.storage.StorageFailure`, or any other failure of a store), and telling which units were begun.
  * Neither store of today raises a class by itself: this is how a case meets one at a caller, on both stores.
  *
  * A unit is named by its port: `metadata` (a unit of [[Metadata]] of either kind), `search` (a unit of
  * [[SearchStore]] of either kind), `reproject`, `indexing` (a unit of the worker's store, of either kind), `observe`,
  * `migrate`, `initialize` ([[RootBindingStore]]) and `snapshot`, `read`, `exclusive` ([[RootMigrationStore]]).
  */
final class StoreFaults:
  private final case class Armed(port: String,skip: Int,failure: Throwable,point: FaultPoint)
  private val armed = new AtomicReference(Vector.empty[Armed])
  private val begun = new ConcurrentLinkedQueue[String]
  /** After `skip` more units of `port`, the next one fails with `failure` at `point`. */
  def fail(port: String,failure: Throwable,point: FaultPoint,skip: Int): IO[Unit] = IO { armed.updateAndGet(_ :+ Armed(port,skip,failure,point)); () }
  /** The units begun since the last call, in their order, each as its port and its kind (`metadata.transaction`). */
  def units: IO[Vector[String]] = IO {
    val out = Vector.newBuilder[String]
    var next = begun.poll()
    while next != null do { out += next; next = begun.poll() }
    out.result()
  }
  private def take(port: String): Option[Armed] =
    var taken = Option.empty[Armed]
    armed.updateAndGet { all =>
      all.indexWhere(_.port == port) match
        case -1 => taken = None; all
        case at if all(at).skip > 0 => taken = None; all.updated(at,all(at).copy(skip=all(at).skip-1))
        case at => taken = Some(all(at)); all.patch(at,Nil,1)
    }
    taken
  private def around[A](port: String,kind: String)(unit: IO[A]): IO[A] = IO { begun.add(port + "." + kind); take(port) }.flatMap {
    case None => unit
    case Some(fault) if fault.point == FaultPoint.Refused => IO.raiseError(fault.failure)
    case Some(fault) => unit *> IO.raiseError(fault.failure)
  }
  def metadata(underlying: Metadata): Metadata = new Metadata:
    def transaction[A](body: MetadataTxn => A): IO[A] = around("metadata","transaction")(underlying.transaction(body))
    override lazy val background: Metadata = StoreFaults.this.metadata(underlying.background)
  def search(underlying: SearchStore): SearchStore = new SearchStore:
    def transaction[A](body: SearchTxn => A): IO[A] = around("search","transaction")(underlying.transaction(body))
    lazy val indexing: RetrievalStore = new RetrievalStore:
      private val inner = underlying.indexing
      def namespace: String = inner.namespace
      def controlsIndexing: Boolean = inner.controlsIndexing
      def unit[A](work: RetrievalUnit => A): IO[A] = around("indexing","unit")(inner.unit(work))
      def read[A](work: RetrievalReads => A): IO[A] = around("indexing","read")(inner.read(work))
      def failureCode(error: Throwable): Option[String] = inner.failureCode(error)
    def reproject(): IO[Unit] = around("reproject","unit")(underlying.reproject())
  def binding(underlying: RootBindingStore): RootBindingStore = new RootBindingStore:
    def observe(): IO[RootOwnershipState] = around("observe","unit")(underlying.observe())
    def migrate(): IO[Unit] = around("migrate","unit")(underlying.migrate())
    def initialize(work: RootBindingUnit => Unit): IO[Unit] = around("initialize","unit")(underlying.initialize(work))
  def migration(underlying: RootMigrationStore): RootMigrationStore = new RootMigrationStore:
    def snapshot[A](work: RootMigrationView => A): IO[A] = around("snapshot","unit")(underlying.snapshot(work))
    def read[A](work: RootMigrationView => A): IO[A] = around("read","unit")(underlying.read(work))
    def exclusive[A](work: RootMigrationUnit => A): IO[A] = around("exclusive","unit")(underlying.exclusive(work))
object StoreFaults:
  /** One failure of each class of the store's own failures, in the order of the classes. */
  val classes: Vector[StorageFailure] = StorageFailureClass.values.toVector.map(StorageFailure(_,None))
  /** The classes after which nothing of the unit exists. */
  val nothingExists: Vector[StorageFailure] = classes.filter(_.failureClass != StorageFailureClass.OutcomeUnknown)
  val unknown: StorageFailure = StorageFailure(StorageFailureClass.OutcomeUnknown,None)
