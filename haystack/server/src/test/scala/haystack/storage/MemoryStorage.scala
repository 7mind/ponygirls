package haystack.storage

import cats.effect.IO
import haystack.domain.{Fault, QualifiedId}
import haystack.retrieval.ProjectionPolicy
import ponygirls.auth.{AccountRecord, AccountStorage, IdentityHistory, IndexingPolicy, IndexingService, MemoryAccountStorage}
import ponygirls.retrieval.{CandidatePolicy, IndexingAllowance, MemoryRetrieval, RetrievalProfile, RetrievalStore}
import java.time.{Clock, Instant}

/** One in-memory state of Haystack: what one database is to the PostgreSQL storage. Storages opened over the same state
  * see the same items, the same accounts and the same index rows, whatever configuration each was opened with. */
final class MemoryState {
  val items = new MemoryItemRepository.Rows
  val index = new MemoryRetrieval.Rows
  /** The shared in-memory account storage on the system clock, as the shared tables are; it retains the names its own
    * rows hold and the identities the items name, read from the items' last committed state without a lock. */
  val accounts = new MemoryAccountStorage(Clock.systemUTC(), fingerprints => new IdentityHistory {
    def retained(username: String): Boolean = fingerprints.retained(username) || items.retained(username)
  })
  private var activity = Option.empty[String]
  /** The activity project of the state, set by the first `migrate`: another one is refused as PostgreSQL's is. */
  def bind(activityProjectId: String): Unit = synchronized {
    QualifiedId.encodeComponent(activityProjectId)
    if (activity.exists(_ != activityProjectId)) throw Fault("config", "activity namespace mismatch")
    activity = Some(activityProjectId)
  }
  /** The activity project the state is bound to; none before the first `migrate` or import. */
  def bound: Option[String] = synchronized(activity)
  /** What names the state among the stores of a process: what a cluster and a database are to PostgreSQL. */
  val origin: String = "memory/" + java.util.UUID.randomUUID().toString
  /** For which store the state was left, if it was (`StoreRetirement`): what the ledger's row is to PostgreSQL. */
  var retirement: Option[Retirement] = None
  /** Whether the state, filled by an import, was left for the store it was filled from (`StoreImport.retireImport`):
    * what the layout's row says on the engine. */
  var left = false
  /** What a start is told of a state that was left, either way: a configuration fault that names the other store. */
  def refuseRetired(): Unit = synchronized {
    retirement.foreach(held => throw Fault("config", s"the store was migrated to ${held.successor} and retired"))
    if (left) throw Fault("config", StoreImport.retiredText(items.imported.fold("")(_._1.origin)))
  }
  /** A unit of an import: a state that was left takes none. */
  def importing[A](unit: => A): A = synchronized { if (left) throw TransferRefused(TransferRefusal.NotImporting); unit }
}

/** Haystack's storage in memory: `MemoryItemRepository`, the shared `MemoryRetrieval` and the shared
  * `MemoryAccountStorage` over one [[MemoryState]], composed as [[HaystackStorage]] states. Tests only.
  *
  * A commit runs inside one unit of work of the index and writes the item's rows last, so the revision, its recorded
  * outcome and its projection are kept together or not at all. The index and the item search read the indexing
  * preferences as the last account transaction that ended left them, under `indexing`; an account transaction reads
  * the identities of the items' last committed state. Units of work take the index's lock, then the items', then the
  * accounts'; an account transaction takes only its own, so none waits for another in a cycle.
  *
  * Where it differs from PostgreSQL:
  *  - Ranked retrieval matches whole words, without stemming or stop words, scores a match differently and can order
  *    nearly equal semantic distances differently (the list is `MemoryRetrieval`'s Scaladoc). A case that runs on both
  *    stores asserts which sources are found, never a lexical score or the order among sources of equal rank.
  *  - The units of work of the index (item commits among them) run one at a time, as do the account transactions,
  *    and none takes time: nothing waits for a lock held across a statement, no failure leaves an outcome unknown,
  *    and the refusals of stored rows of an earlier codec do not occur (`MemoryItemRepository`).
  *  - There is one capacity, so `background` is `index`; the layout never changes, so `migrate` only binds the
  *    activity project; nothing survives the process.
  *  - The start-up order of [[HaystackStorage]] is not enforced: a member used before `migrate`, or a commit or an
  *    index read before `initializeProjection`, works here and fails on PostgreSQL, whose tables do not exist yet.
  *    Only the PostgreSQL leg of a case catches such a use. */
final class MemoryStorage(state: MemoryState, policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy)
    extends HaystackStorage with StoreExport with StoreImport with StoreRetirement {
  private val preferences = new IndexingAllowance {
    def allows(owner: String): Boolean = state.accounts.preference(IndexingService.Haystack, owner).enabled(indexing)
    def epoch(owner: String): Long = state.accounts.preference(IndexingService.Haystack, owner).epoch
  }
  private val retrieval = new MemoryRetrieval(HaystackStorage.IndexNamespace, profile, CandidatePolicy.candidatesPerLeg, Some(preferences), state.index, () => Instant.now())
  val items: MemoryItemRepository = new MemoryItemRepository(state.items, Some(policy -> retrieval), Some(preferences))
  val accounts: AccountStorage = state.accounts
  val index: RetrievalStore = RetrievalStore.memory(retrieval)
  val background: RetrievalStore = index
  def migrate(activityProjectId: String): IO[Unit] = IO { state.refuseRetired(); state.items.refuseUnfinished(); state.bind(activityProjectId) }
  def initializeProjection: IO[Unit] = IO(state.synchronized(if (state.left) state.refuseRetired())) *> items.initializeProjection()

  /** The rows as they are when the export opens: every piece is of that state. A state no `migrate` or import bound
    * is not a store yet. */
  def exporting[A](bounds: PieceBounds)(work: ExportView => IO[A]): IO[A] = IO {
    val activity = state.bound.getOrElse(throw TransferRefused(TransferRefusal.SourceNotCurrent))
    val frozen = state.items.frozen
    val accountRows = state.accounts.exported(IndexingService.Haystack)
    val retired = state.synchronized(state.retirement)
    new ExportView {
      val origin: String = state.origin
      val activityProject: String = activity
      val retirement: Option[Retirement] = retired
      def revisions(after: Option[String]): IO[ExportPiece[RevisionSnapshot]] = IO(frozen.revisions(after, bounds))
      def writes(after: Option[String]): IO[ExportPiece[RecordedWrite]] = IO(frozen.writes(after, bounds))
      def accounts(after: Option[String]): IO[ExportPiece[AccountRecord]] = IO { val piece = accountRows.records(after, bounds.records); ExportPiece(piece.records, piece.next) }
    }
  }.flatMap(work)
  def standing: IO[StoreStanding] = IO(state.synchronized {
    if (state.bound.isEmpty) throw TransferRefused(TransferRefusal.SourceNotCurrent)
    StoreStanding(state.origin, state.retirement)
  })
  /** A state that was laid out and is not retired otherwise takes the retirement; the same one again changes nothing. */
  def retire(retirement: Retirement): IO[Unit] = IO(state.synchronized {
    require(retirement.valid, "invalid retirement")
    if (state.bound.isEmpty) throw TransferRefused(TransferRefusal.SourceNotCurrent)
    if (state.retirement.exists(_ != retirement)) throw TransferRefused(TransferRefusal.SourceRetired)
    state.retirement = Some(retirement)
  })
  def restore(retirement: Retirement): IO[Unit] = IO(state.synchronized {
    if (state.retirement.exists(_ != retirement)) throw TransferRefused(TransferRefusal.SourceRetired)
    state.retirement = None
  })

  /** Empty: a state that nothing bound and whose rows nothing wrote. */
  def importState: IO[ImportState] = IO(state.synchronized {
    state.items.imported match {
      case Some((source, _, _)) if state.left => ImportState.Retired(source)
      case Some((source, progress, complete)) => if (complete) ImportState.Complete(source) else ImportState.Unfinished(source, progress)
      case None => if (state.bound.isEmpty && state.items.untouched && state.accounts.holdsNothing) ImportState.Empty else ImportState.Occupied
    }
  })
  def beginImport(activityProjectId: String, source: ImportSource, resume: String): IO[Unit] = IO(state.synchronized {
    QualifiedId.encodeComponent(activityProjectId)
    if (state.bound.nonEmpty || !state.accounts.holdsNothing) throw TransferRefused(TransferRefusal.TargetOccupied)
    state.items.beginImport(source, resume)
    state.bind(activityProjectId)
  })
  def importRevisions(sequence: Long, records: Vector[RevisionSnapshot], resume: String): IO[Unit] = IO(state.importing(state.items.restore(sequence, records, resume)))
  def importWrites(sequence: Long, records: Vector[RecordedWrite], resume: String): IO[Unit] = IO(state.importing(state.items.restoreWrites(sequence, records, resume)))
  def importAccounts(sequence: Long, records: Vector[AccountRecord], resume: String): IO[Unit] =
    IO(state.importing(state.items.restoreBeside(sequence, resume)(TransferRefused.accounts(state.accounts.imported(records)))))
  def completeImport(sequence: Long): IO[Unit] = IO(state.importing(state.items.completeImport(sequence)))
  def retireImport(source: ImportSource): IO[Unit] = IO(state.synchronized {
    if (!state.items.imported.exists(_._1 == source)) throw TransferRefused(TransferRefusal.NotOfSource)
    state.left = true
  })
}
