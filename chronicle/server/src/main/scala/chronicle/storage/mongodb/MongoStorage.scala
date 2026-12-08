package chronicle.storage.mongodb

import chronicle.{Config, IndexProfileCatalog, StorageFailure, StorageFailureClass}
import java.util.concurrent.{ExecutionException, FutureTask, TimeUnit, TimeoutException}
import ponygirls.mongodb.{Direct, MongoStore, ReadUnit, WriteUnit}
import scala.concurrent.duration.Deadline
import scala.util.control.NonFatal

/** A member of a port that Chronicle's storage on MongoDB does not have. `unit`: the unit of the storage's build that
  * is to bring the member (C1 content with Find and the context of a message, C3 jobs, C4 publications, C5 the search
  * index and the expression hints, C7 Activity and the collectors); None for what this storage is not to have, which
  * is what the storage on ClickHouse does not have either ([[UnbuiltPorts]]). No configuration can select this store,
  * so no deployment reaches one. */
final class NotBuilt(what: String, unit: Option[String]) extends UnsupportedOperationException(
  unit.fold(s"$what is not built on MongoDB")(of => s"$what is not built on MongoDB yet (unit $of)"))

/** Chronicle's storage in one database of a MongoDB replica set, on one store of units of work
  * (`shared/mongodb-runtime`): the one object that implements Chronicle's storage ports as far as the storage on
  * ClickHouse has them, over the collections that its concerns declare ([[Catalogue]]). Each concern is a trait in a
  * file of its own, mixed in here: the start and the epochs ([[LifecyclePorts]]), content ([[ContentPorts]]), Find and
  * the context of a message ([[FindPorts]]), jobs ([[JobPorts]]), publications ([[PublicationPorts]]), the search
  * index and the expression hints ([[SearchPorts]]), Activity and the collectors ([[ActivityPorts]]), and what this
  * storage does not have ([[UnbuiltPorts]]). Built: [[chronicle.AccessEpochs]] and the first phase of
  * [[chronicle.ArchiveLifecycle.start]]; the six parts of the archive that the storage on ClickHouse has, which are
  * content, the context of a message, Find, jobs, publications and search; Activity, the collectors and the hints of
  * an expression. What answers [[NotBuilt]] is what this storage is not to have: the members of [[UnbuiltPorts]]
  * (`UnbuiltPorts.scala`), and `IndexCheckpoints.windowDecision` where a second embedding space of the claim's
  * annotation identity is registered ([[CheckpointPorts]]). No configuration selects this storage.
  *
  * '''One state.''' Every operation of a port is made of units of `store`. A unit that only reads reads one state,
  * whatever commits meanwhile, and waits for no unit that writes, of this process or another. A unit that may write
  * takes effect whole, when its work has returned, or not at all.
  *
  * '''Order.''' One store for a process and a database: in the process, units that may write run one at a time, in
  * the order they arrive. Between processes nothing waits: of two units that are open at once the one that ends first
  * commits, and the other fails with the store's `conflict-with-writer` where it ends and leaves nothing; made again,
  * it reads the new state. A unit that wrote nothing cannot fail so.
  *
  * '''Bounds.''' A unit lasts at most the store's bound of a unit (45 s in production) or fails `unit-too-long`, here
  * a storage failure of the class `DeadlineExceeded`. A unit writes at most the documents and the index entries of
  * [[UnitBounds]] and some tens of MiB, and no document holds more than `MongoStore.DocumentBytes`: a concern counts
  * what its unit is about to write and refuses beyond a bound itself, `UnitTooLarge`, before the unit's first write
  * ([[UnitBounds.admit]]), or writes several units. What one operation writes is bounded by the configuration and is
  * written inside the operation's units: nothing of the archive is written outside a unit ([[direct]] is for the
  * layout alone).
  *
  * '''Failures of the store''' are classified where a unit or a call outside units ends ([[Failures]]): what a port
  * raises is a failure of Chronicle's vocabulary or what the unit's work threw.
  *
  * The ports are synchronous, as PostgreSQL's are: an operation runs its units to their end and blocks the calling
  * thread meanwhile, which is a blocking thread of its caller.
  *
  * @param store the store of the process on the storage's database; the storage does not close it
  * @param config the limits of a request and the default of an owner's indexing
  * @param catalog the profiles this deployment executes
  * @param limits the bounds that the storage's units keep; [[Limits.production]] in a process that serves. What a unit
  *   may write by them is no more than a unit of `store` may write by its own limits: other limits are refused here,
  *   `IllegalArgumentException` ([[Limits]])
  * @param seam a case's place around the named units ([[UnitSeam]]); [[UnitSeam.none]] in a process that serves */
final class MongoStorage(store: MongoStore, config: Config, catalog: IndexProfileCatalog, private[mongodb] val limits: Limits, seam: UnitSeam) extends StorageUnits
  with LifecyclePorts with ContentPorts with FindPorts with JobPorts with PublicationPorts with SearchPorts with ActivityPorts with UnbuiltPorts {
  require(limits.unit.documents <= store.limits.unitDocuments, s"a unit of this storage may write ${limits.unit.documents} documents, and a unit of its store ${store.limits.unitDocuments}")
  require(limits.unit.indexEntries <= store.limits.unitIndexEntries,
    s"a unit of this storage may write ${limits.unit.indexEntries} index entries, and a unit of its store ${store.limits.unitIndexEntries}")
  private def classified[A](work: => A): A = try work catch { case NonFatal(error) => throw Failures.ofStore(error) }
  private[mongodb] def reading[A](work: ReadUnit => A): A = classified(store.read(work))
  private[mongodb] def writing[A](work: WriteUnit => A): A = classified(store.write(work))
  private[mongodb] def unit[A](name: String)(work: WriteUnit => A): A = {
    val answer = classified(store.write(seam.unit(name, work)))
    seam.left(name)
    answer
  }
  private[mongodb] def within[A](deadline: Deadline, name: String)(work: WriteUnit => A): A = {
    def cut(failureClass: StorageFailureClass, text: String): StorageFailure = StorageFailure(failureClass, Some(MongoStorage.DeadlineState), new TimeoutException(text))
    if (deadline.isOverdue()) throw cut(StorageFailureClass.Unavailable, "the deadline of a try had passed before the try began")
    val guarded = seam.unit(name, work)
    val task = new FutureTask[A](() => classified(store.write(guarded)))
    val thread = new Thread(task, MongoStorage.TryThread)
    thread.setDaemon(true)
    thread.start()
    val answer = try task.get(deadline.timeLeft.toNanos, TimeUnit.NANOSECONDS) catch {
      case failed: ExecutionException => throw failed.getCause
      case _: TimeoutException => throw cut(StorageFailureClass.OutcomeUnknown, "a try was cut at its deadline")
      case _: InterruptedException =>
        Thread.currentThread().interrupt()
        throw cut(StorageFailureClass.OutcomeUnknown, "the caller of a try was interrupted while the try ran")
    }
    seam.left(name)
    answer
  }
  private[mongodb] def direct[A](work: Direct => A): A = classified(work(store.direct))
  private[mongodb] def refusing(part: StagedPart): Unit = seam.part(part)
  protected def deployment: Config = config
  protected def executable: IndexProfileCatalog = catalog
  private[mongodb] def ownersIndexing: Indexing = Indexing(config.indexingPolicy.defaultEnabled, 0L)
  def knownProfiles: Set[String] = catalog.knownProfiles
}
object MongoStorage {
  /** The state of a storage failure that the deadline of a try raised ([[StorageUnits.within]]). */
  val DeadlineState = "deadline"
  /** The name of the thread that the unit of a try with a deadline runs on. */
  private val TryThread = "chronicle-mongodb-try"
}
