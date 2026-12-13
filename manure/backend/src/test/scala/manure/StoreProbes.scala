package manure

import cats.effect.IO
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import ponygirls.retrieval.{RetrievalReads,RetrievalStore,RetrievalUnit,WorkClaim}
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
  * [[SearchStore]] of either kind), `reproject`, `indexing` (a unit of the worker's store, its claim included),
  * `manifests` (the unit of a start that reads the ledger of the index's manifests), `observe`,
  * `migrate`, `initialize` ([[RootBindingStore]]) and `snapshot`, `read`, `exclusive` ([[RootMigrationStore]]).
  */
final class StoreFaults:
  private final case class Armed(port: String,skip: Int,failure: Throwable,point: FaultPoint)
  private val armed = new AtomicReference(Vector.empty[Armed])
  private val begun = new ConcurrentLinkedQueue[String]
  /** After `skip` more units of `port`, the next one fails with `failure` at `point`. */
  def fail(port: String,failure: Throwable,point: FaultPoint,skip: Int): IO[Unit] = IO { armed.updateAndGet(_ :+ Armed(port,skip,failure,point)); () }
  /** Forgets what `fail` asked for and no unit has met. */
  def disarm: IO[Unit] = IO(armed.set(Vector.empty))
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
    override def uploadReceiptCapacity: Option[Long] = underlying.uploadReceiptCapacity
    def transaction[A](body: MetadataTxn => A): IO[A] = around("metadata","transaction")(underlying.transaction(body))
    override def read[A](body: MetadataReads => A): IO[A] = around("metadata","read")(underlying.read(body))
    override lazy val background: Metadata = StoreFaults.this.metadata(underlying.background)
  def search(underlying: SearchStore): SearchStore = new SearchStore:
    def transaction[A](body: SearchTxn => A): IO[A] = around("search","transaction")(underlying.transaction(body))
    override def read[A](body: SearchReads => A): IO[A] = around("search","read")(underlying.read(body))
    lazy val indexing: RetrievalStore = new RetrievalStore:
      private val inner = underlying.indexing
      def namespace: String = inner.namespace
      def controlsIndexing: Boolean = inner.controlsIndexing
      def unit[A](work: RetrievalUnit => A): IO[A] = around("indexing","unit")(inner.unit(work))
      def read[A](work: RetrievalReads => A): IO[A] = around("indexing","read")(inner.read(work))
      def claim(leaseSeconds: Int,now: java.time.Instant): IO[Option[WorkClaim]] = around("indexing","claim")(inner.claim(leaseSeconds,now))
      def failureCode(error: Throwable): Option[String] = inner.failureCode(error)
    override def prepareIndex(): IO[Unit] = underlying.prepareIndex()
    def adopted(): IO[Option[ponygirls.retrieval.AdoptedManifest]] = around("manifests","adopted")(underlying.adopted())
    def opening(opening: Option[IndexOpening]): IO[Unit] = underlying.opening(opening)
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

/** A [[Metadata]] over the fixture's that tells, unit by unit, the unit's kind (`read` or `transaction`) and the calls
  * of its view that the cases watch, in their order: `ids`, `due`, `artifacts`, `artifact ID`, `delete ID`,
  * `receiptCount`, `sweepGrants`, `revokeArtifact ID`, `revokeCredential`. A store that counts its units and its calls by kind: how a
  * case sees which entry of the port a caller uses and what it asks there. Nothing else of a unit changes.
  */
final class StoreCalls(underlying: Metadata):
  private val seen = new ConcurrentLinkedQueue[StoreCalls.Seen]
  private val afterRead = new AtomicReference(Option.empty[IO[Unit]])
  /** The units that ended since the last call, in the order in which they ended. */
  def units: IO[Vector[StoreCalls.Seen]] = IO {
    val out = Vector.newBuilder[StoreCalls.Seen]
    var next = seen.poll()
    while next != null do { out += next; next = seen.poll() }
    out.result()
  }
  /** Runs `action` once, after the next unit of work that only reads has ended. */
  def afterNextRead(action: IO[Unit]): IO[Unit] = IO(afterRead.set(Some(action)))
  private val afterCall = new AtomicReference(Option.empty[(String,IO[Unit])])
  /** Runs `action` once, after the next unit of work that may write and made the watched call `call` has ended. */
  def afterNextUnitThatCalls(call: String)(action: IO[Unit]): IO[Unit] = IO(afterCall.set(Some((call,action))))
  private final class Calls:
    private val made = Vector.newBuilder[String]
    def add(call: String): Unit = synchronized { made += call; () }
    def all: Vector[String] = synchronized(made.result())
  private final class WatchedReads(tx: MetadataReads,calls: Calls) extends MetadataReads:
    export tx.{artifact as _,artifacts as _,ids as _,due as _,receiptCount as _,*}
    def artifact(id: String): Option[Artifact] = { calls.add("artifact " + id); tx.artifact(id) }
    def artifacts(after: Option[String],limit: Int): Vector[Artifact] = { calls.add("artifacts"); tx.artifacts(after,limit) }
    def ids(after: Option[String],limit: Int): Vector[String] = { calls.add("ids"); tx.ids(after,limit) }
    def due(after: Option[String],limit: Int,now: Double): Vector[String] = { calls.add("due"); tx.due(after,limit,now) }
    override def receiptCount(a: Artifact): Long = { calls.add("receiptCount"); tx.receiptCount(a) }
  private final class WatchedTxn(tx: MetadataTxn,calls: Calls) extends MetadataTxn:
    export tx.{artifact as _,artifacts as _,ids as _,due as _,receiptCount as _,delete as _,sweepGrants as _,revokeArtifact as _,revokeCredential as _,*}
    def artifact(id: String): Option[Artifact] = { calls.add("artifact " + id); tx.artifact(id) }
    def artifacts(after: Option[String],limit: Int): Vector[Artifact] = { calls.add("artifacts"); tx.artifacts(after,limit) }
    def ids(after: Option[String],limit: Int): Vector[String] = { calls.add("ids"); tx.ids(after,limit) }
    def due(after: Option[String],limit: Int,now: Double): Vector[String] = { calls.add("due"); tx.due(after,limit,now) }
    override def receiptCount(a: Artifact): Long = { calls.add("receiptCount"); tx.receiptCount(a) }
    def delete(id: String) = { calls.add("delete " + id); tx.delete(id) }
    def sweepGrants(now: Double) = { calls.add("sweepGrants"); tx.sweepGrants(now) }
    def revokeArtifact(id: String) = { calls.add("revokeArtifact " + id); tx.revokeArtifact(id) }
    def revokeCredential(user: String,token: String) = { calls.add("revokeCredential"); tx.revokeCredential(user,token) }
  private def over(target: Metadata): Metadata = new Metadata:
    override def uploadReceiptCapacity: Option[Long] = target.uploadReceiptCapacity
    def transaction[A](body: MetadataTxn => A): IO[A] = IO(new Calls).flatMap { calls =>
      target.transaction(tx => body(new WatchedTxn(tx,calls))).guarantee(IO { seen.add(StoreCalls.Seen("transaction",calls.all)); () })
        .flatTap(_ => IO(afterCall.getAndUpdate(armed => armed.filterNot((call,_) => calls.all.contains(call)))).flatMap {
          case Some((call,action)) if calls.all.contains(call) => action
          case _ => IO.unit
        })
    }
    override def read[A](body: MetadataReads => A): IO[A] = IO(new Calls).flatMap { calls =>
      target.read(tx => body(new WatchedReads(tx,calls))).guarantee(IO { seen.add(StoreCalls.Seen("read",calls.all)); () })
        .flatTap(_ => IO(afterRead.getAndSet(None)).flatMap(_.getOrElse(IO.unit)))
    }
    override lazy val background: Metadata = over(target.background)
  /** The watched store. */
  val metadata: Metadata = over(underlying)
object StoreCalls:
  /** One unit of work that ended: its kind and the watched calls of its view. */
  final case class Seen(kind: String,calls: Vector[String])

/** A gate over the fixture's that tells which of its sides is held, for [[GatedPayloads]]. Nothing of the gate
  * changes: who is admitted, and when, is the underlying gate's. */
final class WatchedGate(underlying: Gate) extends Gate:
  private val readers = new java.util.concurrent.atomic.AtomicInteger
  private val mutators = new java.util.concurrent.atomic.AtomicInteger
  def readingHeld: Boolean = readers.get > 0
  def mutatingHeld: Boolean = mutators.get > 0
  private def counted[A](count: java.util.concurrent.atomic.AtomicInteger,work: IO[A]): IO[A] =
    IO { count.incrementAndGet(); () }.bracket(_ => work)(_ => IO { count.decrementAndGet(); () })
  def reading[A](work: IO[A]): IO[A] = underlying.reading(counted(readers,work))
  def mutating[A](work: IO[A]): IO[A] = underlying.mutating(counted(mutators,work))

/** The payloads of the fixture's service, failing a call made while the gate's side for it is not held: the mutating
  * side for everything but `open`, whose side is the reading one. `initialize` is let through: it is a start's,
  * before anything else runs. This is the rule the shared root lease rests on, held on every store: where bodies of
  * the lease run beside each other, the gate alone keeps the file work of two operations apart. */
final class GatedPayloads(underlying: Payloads,gate: WatchedGate) extends Payloads:
  private def mutating[A](call: String)(work: => A): A =
    if !gate.mutatingHeld then throw new IllegalStateException("file work outside the gate's mutating side: " + call)
    work
  def initialize(): Unit = underlying.initialize()
  def stage(a: Artifact): Unit = mutating("stage")(underlying.stage(a))
  def sidecar(a: Artifact): Unit = mutating("sidecar")(underlying.sidecar(a))
  def write(a: Artifact,path: String,offset: Long,bytes: Array[Byte]): Unit = mutating("write")(underlying.write(a,path,offset,bytes))
  def receiptValid(a: Artifact,r: Receipt): Boolean = mutating("receiptValid")(underlying.receiptValid(a,r))
  def truncateTo(a: Artifact,path: String,end: Long): Unit = mutating("truncateTo")(underlying.truncateTo(a,path,end))
  def complete(a: Artifact,live: Boolean): Boolean = mutating("complete")(underlying.complete(a,live))
  def structureComplete(a: Artifact,live: Boolean): Boolean = mutating("structureComplete")(underlying.structureComplete(a,live))
  def publish(a: Artifact,fault: String => Unit): Unit = mutating("publish")(underlying.publish(a,fault))
  def forceLive(a: Artifact,fault: String => Unit): Unit = mutating("forceLive")(underlying.forceLive(a,fault))
  def cleanupStage(a: Artifact): Unit = mutating("cleanupStage")(underlying.cleanupStage(a))
  def cleanup(a: Artifact): Unit = mutating("cleanup")(underlying.cleanup(a))
  def cleanupOrphans(known: Set[String]): Unit = mutating("cleanupOrphans")(underlying.cleanupOrphans(known))
  def open(a: Artifact,path: String): OpenedPayload =
    if !gate.readingHeld then throw new IllegalStateException("file work outside the gate's reading side: open")
    underlying.open(a,path)
