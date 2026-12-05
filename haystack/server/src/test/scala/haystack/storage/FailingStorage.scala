package haystack.storage

import cats.effect.IO
import haystack.domain.*
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.{AccountReads, AccountStorage, AccountStore}
import ponygirls.retrieval.{RetrievalReads, RetrievalStore, RetrievalUnit, WorkClaim}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** The operations of a storage that a case can make fail. */
enum StorageOperation {
  case Migrate, InitializeProjection, ItemCommit, ItemRead, AccountTransaction, AccountRead, IndexUnit, IndexRead, BackgroundUnit, BackgroundRead
}
/** Where a failure of the store falls. */
enum FailurePoint {
  /** The store refuses the operation: nothing of it exists. */
  case Refused
  /** The store does the operation, commits it and then fails: all of it exists, and the caller is not told. */
  case AfterCommit
}
/** The failure a case arms for a storage it wraps: the next call of the operation fails with it, once (`failNext`), or
  * the call a case names by the calls that pass before it (`failAfter`). A failure that says that nothing of the unit
  * exists (another writer, a unit too long or too large) cannot follow a commit. */
final class StoreFailures {
  /** The armed failure, and how many calls of its operation pass before the one it fails. */
  private val armed = new AtomicReference(Option.empty[(StorageOperation, Throwable, FailurePoint, java.util.concurrent.atomic.AtomicInteger)])
  def failNext(operation: StorageOperation, failure: Throwable, point: FailurePoint): IO[Unit] = failAfter(operation, 0, failure, point)
  /** As `failNext`, for the call of the operation that follows `passed` calls of it, which go through: of a request
    * that is several units of work, the unit that fails. */
  def failAfter(operation: StorageOperation, passed: Int, failure: Throwable, point: FailurePoint): IO[Unit] = IO {
    val nothingExists = StorageFailure.classOf(failure).exists(_ != StorageFailureClass.OutcomeUnknown)
    require(point == FailurePoint.Refused || !nothingExists, "a failure after which nothing of the unit exists cannot follow its commit")
    require(passed >= 0, "a number of calls")
    armed.set(Some((operation, failure, point, new java.util.concurrent.atomic.AtomicInteger(passed))))
  }
  /** The armed failure, taken by the call of its operation it was armed for; a call before that one passes. */
  private[storage] def take(operation: StorageOperation): Option[(Throwable, FailurePoint)] = {
    val plan = armed.get
    plan.collect { case (`operation`, failure, point, passed) if passed.getAndDecrement() <= 0 && armed.compareAndSet(plan, None) => (failure, point) }
  }
  /** An operation that is one call of the store: refused, the store is not asked. */
  private[storage] def call[A](operation: StorageOperation)(run: IO[A]): IO[A] = IO.defer(take(operation) match {
    case Some((failure, FailurePoint.Refused)) => IO.raiseError(failure)
    case Some((failure, FailurePoint.AfterCommit)) => run *> IO.raiseError(failure)
    case None => run
  })
  /** A unit of work: refused, the store runs `work` to its end and the unit then fails inside the store, which keeps
    * nothing of it (what `work` itself throws comes first). */
  private[storage] def unit[V, A](operation: StorageOperation, run: (V => A) => IO[A])(work: V => A): IO[A] = IO.defer(take(operation) match {
    case Some((failure, FailurePoint.Refused)) => run { view => work(view); throw failure }
    case Some((failure, FailurePoint.AfterCommit)) => run(work) *> IO.raiseError(failure)
    case None => run(work)
  })
}

/** Items whose commit or next read fails as `failures` says. */
final class FailingItems(inner: ItemRepository, failures: StoreFailures) extends ItemRepository {
  private def read[A](run: IO[A]): IO[A] = failures.call(StorageOperation.ItemRead)(run)
  def current(key: ItemKey): IO[Option[StoredItem]] = read(inner.current(key))
  def revision(key: ItemKey, revision: Long): IO[Option[StoredItem]] = read(inner.revision(key, revision))
  def history(key: ItemKey): IO[Vector[RevisionMeta]] = read(inner.history(key))
  def allCurrent(): IO[Vector[StoredItem]] = read(inner.allCurrent())
  override def search(input: haystack.query.SearchInput): IO[haystack.query.SearchResult] = read(inner.search(input))
  override def complete(fragment: String): IO[Vector[String]] = read(inner.complete(fragment))
  override def observedValues(field: String): IO[Vector[String]] = read(inner.observedValues(field))
  def find(input: haystack.query.FindInput): IO[haystack.query.FindPage] = read(inner.find(input))
  def findBounds: haystack.query.FindBounds = inner.findBounds
  def commit(operation: AcceptedOperation, principal: Principal, now: Instant): IO[CommitSuccess] =
    failures.call(StorageOperation.ItemCommit)(inner.commit(operation, principal, now))
}

/** A storage that fails by itself where a case says (`failures`): every member is the inner storage's, except that the
  * next call of the armed operation fails. Tests only. */
final class FailingStorage(inner: HaystackStorage, val failures: StoreFailures) extends HaystackStorage {
  def migrate(activityProjectId: String): IO[Unit] = failures.call(StorageOperation.Migrate)(inner.migrate(activityProjectId))
  val items: ItemRepository = new FailingItems(inner.items, failures)
  val accounts: AccountStorage = new AccountStorage {
    def transaction[A](work: AccountStore => A): IO[A] = failures.unit(StorageOperation.AccountTransaction, inner.accounts.transaction[A])(work)
    def read[A](work: AccountReads => A): IO[A] = failures.unit(StorageOperation.AccountRead, inner.accounts.read[A])(work)
    def afterCommit(failure: Throwable): Boolean = inner.accounts.afterCommit(failure)
  }
  private def failing(store: RetrievalStore, unitOperation: StorageOperation, readOperation: StorageOperation): RetrievalStore = new RetrievalStore {
    export store.{namespace, controlsIndexing, failureCode}
    def unit[A](work: RetrievalUnit => A): IO[A] = failures.unit(unitOperation, store.unit[A])(work)
    def read[A](work: RetrievalReads => A): IO[A] = failures.unit(readOperation, store.read[A])(work)
    // The store's own claim is a unit of work of the index to a case that arms one. Refused, it is a unit of the store
    // that claims and then fails inside the store, which keeps nothing of it, as `failures.unit` refuses a unit;
    // otherwise it is the store's own call, whatever units that is made of.
    def claim(leaseSeconds: Int, now: Instant): IO[Option[WorkClaim]] = IO.defer(failures.take(unitOperation) match {
      case Some((failure, FailurePoint.Refused)) => store.unit[Option[WorkClaim]] { view => view.claim(leaseSeconds, now); throw failure }
      case Some((failure, FailurePoint.AfterCommit)) => store.claim(leaseSeconds, now) *> IO.raiseError(failure)
      case None => store.claim(leaseSeconds, now)
    })
  }
  val index: RetrievalStore = failing(inner.index, StorageOperation.IndexUnit, StorageOperation.IndexRead)
  val background: RetrievalStore = failing(inner.background, StorageOperation.BackgroundUnit, StorageOperation.BackgroundRead)
  def initializeProjection: IO[Unit] = failures.call(StorageOperation.InitializeProjection)(inner.initializeProjection)
}
