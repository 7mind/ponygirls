package chronicle.storage.mongodb

import chronicle.{Config, IndexProfileCatalog, SearchUnitsViews}
import java.time.Instant
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.auth.{IndexingPreference, IndexingService}
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Direct, Query, ReadUnit, Reads, WriteUnit, Writes}
import scala.concurrent.duration.{Deadline, FiniteDuration}

/** An owner's indexing as a unit finds it: whether it is on, and its indexing epoch. */
private[mongodb] final case class Indexing(allowed: Boolean, epoch: Long)

/** What the concerns of the storage, each written in a file of its own, ask of it: its units, each with the store's
  * failures classified where it ends ([[Failures]]), and what it knows of its deployment. A concern touches the store
  * through these and through nothing else. */
private[mongodb] trait StorageUnits {
  /** The configuration of the deployment: the limits of a request and the default of an owner's indexing. */
  protected def deployment: Config
  /** The profiles this deployment executes. */
  protected def executable: IndexProfileCatalog
  /** The bounds that the units keep: what any unit may write, and each concern's own. */
  private[mongodb] def limits: Limits
  private[mongodb] def files: MongoFilePlacement = MongoFilePlacement.Native
  private[mongodb] def ownerIndexing(unit: ReadUnit, owner: String, within: Option[FiniteDuration]): Indexing
  private[mongodb] def namingSearchUnits: Option[MongoSearchUnits] = None
  private[mongodb] def searchAdmission: Option[MongoSearchAdmission] = None
  private[mongodb] def prepareAccounts(): Unit
  /** A unit that only reads: one state for all it reads, and no wait for a unit that writes. */
  private[mongodb] def reading[A](work: ReadUnit => A): A
  /** A unit that may write: its writes take effect together, when `work` has returned, or not at all. */
  private[mongodb] def writing[A](work: WriteUnit => A): A
  /** [[writing]] under a name, for a unit that a case can stand around ([[UnitSeam]], [[Units]]). */
  private[mongodb] def unit[A](name: String)(work: WriteUnit => A): A
  /** [[unit]] for a try that `deadline` bounds, its wait for its turn among the writers included. A try whose
    * deadline has passed before it begins is refused, a storage failure of the class `Unavailable` (state
    * `deadline`), and nothing of it exists. Otherwise the unit runs on a thread of its own, because a unit cannot be
    * cut, and the caller waits for it until the deadline: then the caller is told `OutcomeUnknown` (state
    * `deadline`), as a caller is that was interrupted while it waited, and the unit goes on to its end, also one that
    * still waits for its turn: it is not withdrawn. The same call made again runs after it. */
  private[mongodb] def within[A](deadline: Deadline, name: String)(work: WriteUnit => A): A
  /** Calls outside any unit, for the layout alone: nothing of the archive is written outside a unit, so no document
    * exists that no unit named. */
  private[mongodb] def direct[A](work: Direct => A): A
  /** Called inside the unit that records `part` of a publication, once the part's authority is decided and before
    * anything of it is written ([[UnitSeam.part]]). */
  private[mongodb] def refusing(part: StagedPart): Unit
}

/** Native operations for joined search callbacks. The runtime's units and collection views are sealed; never
  * pass them on, even from a nested callback. Every operation on a retained borrow checks the same guard. */
private[mongodb] object SearchNative {
  private final class Guard {
    private val thread = Thread.currentThread()
    private var open = true
    def close(): Unit = open = false
    def apply[A](work: => A): A = {
      if (Thread.currentThread() != thread || !open)
        throw new IllegalStateException("native search unit used outside its callback")
      work
    }
  }

  private def borrowed[A](work: Guard => A): A = {
    val guard = new Guard
    try work(guard) finally guard.close()
  }
  def reading[A](unit: ReadUnit)(work: Reading => A): A = borrowed(guard => work(new Reading(unit, guard)))
  def writing[A](unit: WriteUnit, scope: SearchUnitsViews.Scope)(work: Writing => A): A =
    borrowed(guard => work(new Writing(unit, guard, scope)))

  sealed class Reading private[SearchNative] (unit: ReadUnit, guard: Guard) {
    def in(name: String): CollectionReading = new CollectionReading(guard(unit.in(name)), guard)
    def statementLimit: FiniteDuration = guard(unit.statementLimit)
    def now: Instant = guard(unit.now)
    def head: Long = guard(unit.head)
    def preference(owner: String): IndexingPreference = guard(MongoAccounts.preference(unit, IndexingService.Chronicle, owner))
  }
  final class Writing private[SearchNative] (unit: WriteUnit, guard: Guard, scope: SearchUnitsViews.Scope) extends Reading(unit, guard) {
    override def in(name: String): CollectionWriting = new CollectionWriting(guard(unit.in(name)), guard)
    def wrote: Boolean = guard(unit.wrote)
    private[mongodb] def journalMutation[A](work: => A): A = guard(scope.mutate(work))
    def attempt[A](step: => A)(refusal: PartialFunction[Throwable, A]): A = guard(unit.attempt(step)(refusal))
    // Outside a named attempt the runtime rejects the charge without dooming the unit. Do not let the earlier
    // switches commit when a caller catches that refusal.
    def admit(documents: Long, indexEntries: Long): Unit = guard(scope.mutate(unit.admit(documents, indexEntries)))
  }
  sealed class CollectionReading private[SearchNative] (rows: Reads, guard: Guard) {
    def name: String = guard(rows.name)
    def get(id: String): Option[BsonDocument] = guard(rows.get(id))
    def all(query: Query): Vector[BsonDocument] = guard(rows.all(query))
    def first(query: Query): Option[BsonDocument] = guard(rows.first(query))
    def foreach(query: Query)(each: BsonDocument => Unit): Unit = guard(rows.foreach(query)(each))
    def count(filter: Bson, within: Option[FiniteDuration]): Long = guard(rows.count(filter, within))
    def aggregate(pipeline: Seq[Bson], within: Option[FiniteDuration]): Vector[BsonDocument] = guard(rows.aggregate(pipeline, within))
  }
  final class CollectionWriting private[SearchNative] (rows: Writes, guard: Guard) extends CollectionReading(rows, guard) {
    def insert(document: BsonDocument): Unit = guard(rows.insert(document))
    def insertAll(documents: Seq[BsonDocument]): Unit = guard(rows.insertAll(documents))
    def put(document: BsonDocument): Unit = guard(rows.put(document))
    def update(filter: Bson, update: Bson): Boolean = guard(rows.update(filter, update))
    def updateAll(filter: Bson, update: Bson): Long = guard(rows.updateAll(filter, update))
    def upsert(filter: Bson, update: Bson): Unit = guard(rows.upsert(filter, update))
    def updated(filter: Bson, update: Bson): Option[BsonDocument] = guard(rows.updated(filter, update))
    def delete(id: String): Boolean = guard(rows.delete(id))
    def deleteAll(filter: Bson): Long = guard(rows.deleteAll(filter))
  }
}

/** The names of the storage's named units, as [[UnitSeam]] is told them: those of the storage on ClickHouse. The unit
  * of an operation that a case's store can be asked to fail (`ContractStore.failing`, `StoreOperation`) runs under the
  * operation's name: [[Claim]], [[Fail]], [[HoldTransient]], [[HoldProvider]], [[ReserveAnnotation]],
  * [[RejectAnnotation]]. A unit that has no name here is named in its concern's own file. */
private[mongodb] object Units {
  /** A claim's unit of its own that ends superseded jobs, and the unit of its take, of either order. The take
    * answers an `Option`: None when it took no job. */
  val Supersede = "supersede"
  val Claim = "claim"
  val Renew = "renew"
  val Progress = "progress"
  val Defer = "defer"
  val Handoff = "handoff"
  val OfferPrefix = "offerPrefix"
  val ClaimPrefix = "claimPrefix"
  val SavePrefix = "savePrefix"
  val FinishPrefix = "finishPrefix"
  val RenewPrefix = "renewPrefix"
  val Fail = "fail"
  val HoldTransient = "holdTransient"
  val HoldProvider = "holdProvider"
  val ReserveAnnotation = "reserveAnnotation"
  val RejectAnnotation = "rejectAnnotation"
  val DiscardPartial = "discardPartial"
  val ContinueAnnotation = "continueAnnotation"
  val AcceptAnnotation = "acceptAnnotation"
  val Checkpoint = "checkpoint"
  val WindowWork = "windowWork"
  /** The unit of `windowDecision` that records the run's reference to a decision of another run. */
  val WindowDecision = "windowDecision"
  val DiscardCheckpoints = "discardCheckpoints"
  val CollectorReport = "collectorReport"
  /** A publication's units: its start, the record of a part of the passages and of the pieces, the removal of the
    * recorded parts of discarded pieces, its switch. */
  val PublishStart = "publishStart"
  val PublishPassages = "publishPassages"
  val PublishPieces = "publishPieces"
  val PublishRewrite = "publishRewrite"
  val PublishSwitch = "publishSwitch"
  /** A unit of a retirement, and of the sweep of the staged generations. */
  val Retire = "retire"
  val RetireParts = "retireParts"
  val PassOversizedPart = "passOversizedPart"
  val SweepStaged = "sweepStaged"
}

/** A part of a publication as the unit that records it tells a case's seam: the ordinals of the passages that the
  * part opens or closes, or of the pieces that it holds. */
enum StagedPart {
  case Passages(ordinals: Set[Int])
  case Pieces(ordinals: Set[Int])
}

/** A case's place around the named units of the storage (tests; production's changes nothing). `unit` is given the
  * work of the unit that an operation is about to make, under the unit's name, on the thread of the operation's
  * caller, and answers the work that the unit runs in its place: a case holds a unit after a read of it, or fails it
  * before its commit (whether the work wrote is the unit's own word, `WriteUnit.wrote`). `left` runs on the caller's
  * thread when that unit has ended and before the operation answers: a case fails an operation whose unit took
  * effect. `part` runs inside the unit that records a part of a publication ([[StorageUnits.refusing]]): a case fails
  * the part there, and nothing of it exists. */
trait UnitSeam {
  def unit[A](name: String, work: WriteUnit => A): WriteUnit => A
  def left(name: String): Unit
  def part(part: StagedPart): Unit
  def uploadPartChecked(): Unit = ()
  /** The ordinary (unnamed) startup writer, with fault injection only when a case supplies it. */
  def archiveInstallation[A](work: WriteUnit => A): WriteUnit => A = work
  /** The installation committed; the start has not yet answered. */
  def archiveInstalled(): Unit = ()
}
object UnitSeam {
  val none: UnitSeam = new UnitSeam {
    def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
    def left(name: String): Unit = ()
    def part(part: StagedPart): Unit = ()
  }
}
