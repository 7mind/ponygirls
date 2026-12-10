package haystack.storage.clickhouse

import cats.effect.IO
import haystack.domain.{Fault, QualifiedId}
import haystack.retrieval.ProjectionPolicy
import haystack.storage.{ExportView, HaystackStorage, ImportProgress, ImportSource, ImportState, IndexManifests, PieceBounds, RecordedWrite, RevisionSnapshot, StoreExport, StoreImport,
  TransferRefusal, TransferRefused}
import java.time.Clock
import ponygirls.auth.{AccountRecord, AccountStorage, IdentityHistory, IndexingPolicy, IndexingService}
import ponygirls.auth.clickhouse.{AccountKinds, ClickHouseAccountStorage, ClickHouseAccounts, IndexingPreferenceLayout}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, KeyRange, ReadView, Row, WriteView}
import ponygirls.retrieval.{AdoptedManifest, ManifestLedger, RetrievalError, RetrievalProfile, RetrievalStore}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger, ClickHouseRetrieval, PreferenceRows}

/** Retained identities: the names the accounts' own rows hold and every identity the items name, read in the unit of
  * the account transaction that asks. An identity has its row from the commit that first named it
  * ([[HaystackKinds.Identity]]), under its name with ASCII letters in lower case; `username` is compared as it is given. */
private final class HaystackIdentityHistory(view: ReadView, fingerprints: IdentityHistory) extends IdentityHistory {
  def retained(username: String): Boolean = fingerprints.retained(username) || view.get(HaystackKinds.Identity, Keys.identity(username)).nonEmpty
}

/** Haystack's storage in one database of a ClickHouse server, on one engine (`shared/clickhouse-runtime`): the
  * composition point of the items ([[ClickHouseItemRepository]]), the shared account storage
  * (`shared/service-auth-clickhouse`) and the shared retrieval index (`shared/retrieval-clickhouse`). The three share
  * the database's `control` table, each under kinds of its own (`haystack.`, `account.`, `retrieval.`), and the staged
  * tables of the index.
  *
  * '''One state.''' Every unit of work of a member is one unit of `engine`: its reads are of the state at the head it
  * opened at, and what it writes is one block of the log or nothing. What must change together changes in one unit: an
  * item commit puts its projection through the index over the unit's own view, and the index reads the owners'
  * indexing preferences, the account adapter's rows, in the same unit; an account transaction reads the identities
  * the items name through its unit's view. A preference that an account transaction committed is in the state of
  * every unit that opens afterwards.
  *
  * '''Order.''' One engine for a process and a database: in the process, units that may write run one at a time, in
  * the order they arrive, each on the state the one before it left; units that only read wait for none of them. A
  * second engine over the database (another process: a `migrate` beside `serve`) waits for nothing: of two units that
  * read the same head, whatever they name, one commits and the other fails `conflict-with-writer` and writes nothing.
  *
  * '''Capacity.''' There is one queue of units that write, so `background` is `index`: a request waits behind the
  * worker's units in progress and no more, as the port states for a store of one capacity. The worker polls by
  * `background.claim`, the store's own claim: a look for a due job in a unit that only reads, outside that queue, and
  * a unit in it only for a job the look found due. A poll that finds no job holds the queue for nothing.
  *
  * '''Failures of the store''' are the engine's, passed on as they are. The four classes are
  * `ponygirls.storage.StorageFailure`s: after `conflict-with-writer`, `unit-too-long` (a unit lasts at most the
  * engine's bound from its opening read, 60 s in production) and `unit-too-large` (a unit is one block) nothing of
  * the unit exists; `outcome-unknown` says the engine could not learn what became of a commit. `store-unavailable`
  * and `store-fault` (`ClickHouseFailure`) and the failures of the queue and of the readers' admission
  * (`RuntimeFailure`) carry no class: after each of them nothing of the unit exists, and a caller takes them for an
  * unknown outcome, which is less than the engine knows and safe. `index.failureCode` names all of them. The
  * engine's `lease-ended` reaches a caller of the index as the port's `stale-claim`; no other unit relies on a lease.
  *
  * `retrieval`: the index of the database that commits project into under `policy`. `indexing`: the policy that binds
  * the free-text atoms of the item search to the accounts' preferences; none leaves them unbound. `clock` stamps the
  * creation time of an issued token. */
final class ClickHouseStorage(engine: ClickHouseEngine, policy: ProjectionPolicy, retrieval: ClickHouseRetrieval, indexing: Option[IndexingPolicy], clock: Clock)
    extends HaystackStorage with StoreExport with StoreImport with IndexManifests {
  val items: ClickHouseItemRepository = new ClickHouseItemRepository(engine, Some(new ClickHouseProjection(policy, retrieval)), indexing, ClickHouseItemRepository.PageBytes)
  val accounts: AccountStorage = new ClickHouseAccountStorage(engine, clock, (view, fingerprints) => new HaystackIdentityHistory(view, fingerprints))
  val index: RetrievalStore = retrieval.units(engine)
  val background: RetrievalStore = index

  /** The engine's tables and the staged tables of the index, where they do not exist yet (several statements, each
    * repeatable: what a refused or failed call created stays and the next call uses it); then one unit that records
    * the layout of the store and of the account kinds and binds the store to the activity project, or finds all
    * three as this binary writes them. A store laid out by another version or bound to another project is refused in
    * that unit, which then writes nothing. Of two processes that call it at once, one commits the unit and the other
    * fails `conflict-with-writer` and, made again, finds the work done.
    *
    * The same unit validates or binds the index's lexical layout (`ClickHouseRetrieval.migrate`). An earlier
    * index is refused as a configuration fault, and the service layout and activity binding are not written.
    * The service's own layout can still be raised from 2 or 3 where the index is empty or compatible: layout 4
    * marks a store that can be collected, which a binary that predates collection must not open.
    *
    * No process of an earlier binary runs beside this call or after it: the module's units stop it first, and by
    * hand it is the operator's rule. */
  def migrate(activityProjectId: String): IO[Unit] = IO(QualifiedId.encodeComponent(activityProjectId)) *> engine.createTables(retrieval.tables) *> engine.write { view =>
    ClickHouseStorage.laidOut(view)
    ClickHouseStorage.settled(view, HaystackKinds.ActivityKey, activityProjectId, "activity namespace mismatch")
    ClickHouseAccounts.initialize(view)
    retrieval.migrate(view, None)
  }.flatMap(beyond => if (beyond.isEmpty) IO.unit else retrieval.migrate(engine)).adaptError(ClickHouseStorage.indexLayout)
  /** The staged tables of this storage's index again (a storage opened with another profile than the one that
    * migrated has a table of its own for its vectors), then every current item, page by page
    * ([[ClickHouseItemRepository.initializeProjection]]): the items the index holds as they are projected are read
    * and left, the others projected, at most [[ClickHouseItemRepository.ProjectionItems]] in a unit. A store in the
    * middle of an import is refused by the first page's unit, before it reads an item, as `migrate` refuses it. */
  def initializeProjection: IO[Unit] = (engine.createTables(retrieval.tables) *> items.initializeProjection()).adaptError(ClickHouseStorage.indexLayout)
  /** The manifests adopted for the index's namespace are rows of the kind `ClickHouseManifestLedger.Kind` in the
    * store's `control` table, beside the index's. One unit that only reads, which waits for no unit that writes;
    * the layout of the index is `migrate`'s. */
  def saved: IO[Option[AdoptedManifest]] = engine.read(ClickHouseStorage.manifests.current)
  /** The staged tables of the index, then the unit of the projection's first page: the first unit of a start that
    * writes rows of the index under the storage's profile, and the one that refuses a store that is not a server's
    * to write, by its layout's row as `migrate` does: in the middle of an import, left for another, or of a layout
    * that is not this binary's. `record` is given the ledger over that unit's view after those refusals, so an
    * adoption is in the unit's block with the page's projections, or nowhere. Nothing makes the starts of two
    * processes run one after another on this store: of two such units that read the same head, the one that loses
    * its slot fails `conflict-with-writer` and is decided again, on a ledger that then holds what the other wrote. */
  def openIndex(record: ManifestLedger => Unit): IO[IO[Unit]] =
    (engine.createTables(retrieval.tables) *> items.openProjection(view => record(ClickHouseStorage.manifests.on(view))))
      .adaptError(ClickHouseStorage.indexLayout).map(_.adaptError(ClickHouseStorage.indexLayout))

  /** One read of the store's own rows gives the head the export is of; every piece is then a unit that only reads
    * and fails unless it opened at that head ([[ClickHouseExport]]). A store in the middle of an import is exported
    * as any other: what it holds so far. */
  def exporting[A](bounds: PieceBounds)(work: ExportView => IO[A]): IO[A] = engine.read { view =>
    def notCurrent(): Nothing = throw TransferRefused(TransferRefusal.SourceNotCurrent)
    if (!view.get(HaystackKinds.Store, HaystackKinds.LayoutKey).exists(row => row.body == HaystackKinds.LayoutVersion.toString || row.body == HaystackKinds.ImportingLayout)) notCurrent()
    view.head -> view.get(HaystackKinds.Store, HaystackKinds.ActivityKey).fold(notCurrent())(_.body)
  }.flatMap((head, activity) => work(new ClickHouseExport(engine, bounds, ClickHouseItemRepository.PageBytes, activity, head)))

  /** The engine's tables and the staged tables of the index, where they do not exist yet, then one unit that only
    * reads: the store's import row says in which state an import is; without one, a store is empty when no kind of
    * Haystack's, of the accounts, of the index or of the index's adopted manifests has a row. */
  def importState: IO[ImportState] = engine.createTables(retrieval.tables) *> engine.read { view =>
    ImportMarker.read(view) match {
      case Some(marker) if ClickHouseStorage.retired(view) => ImportState.Retired(marker.source)
      // The layout's row says which build's the import is: a later build's layout is not this binary's to change,
      // and an earlier build's import that has not ended is not this binary's to go on with.
      case Some(marker) => ClickHouseStorage.layoutNumber(view) match {
        case Some(number) if number == HaystackKinds.LayoutVersion || (number < HaystackKinds.LayoutVersion && marker.complete) =>
          if (marker.complete) ImportState.Complete(marker.source) else ImportState.Unfinished(marker.source, marker.progress)
        case Some(number) if number < HaystackKinds.LayoutVersion => ImportState.OtherBuild(marker.source, later = false)
        case _ => ImportState.OtherBuild(marker.source, later = true)
      }
      case None => if (ClickHouseStorage.holdsNothing(view)) ImportState.Empty else ImportState.Occupied
    }
  }
  /** One unit: the store holds nothing, or the unit is refused; then the layout's row as a store in the middle of an
    * import has it, the activity project, the layout of the account kinds and the import's row. */
  def beginImport(activityProjectId: String, source: ImportSource, resume: String): IO[Unit] =
    IO(QualifiedId.encodeComponent(activityProjectId)) *> engine.createTables(retrieval.tables) *> engine.write { view =>
      if (!ClickHouseStorage.holdsNothing(view)) throw TransferRefused(TransferRefusal.TargetOccupied)
      view.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, HaystackKinds.ImportingLayout, Columns.empty))
      view.put(Row(HaystackKinds.Store, HaystackKinds.ActivityKey, activityProjectId, Columns.empty))
      ClickHouseAccounts.initialize(view)
      view.put(ImportMarker(complete = false, source, ImportProgress(0L, resume), None, "").row)
    }
  /** One unit of an import: the import's row is read at the unit's head, the piece is the next one or the unit is
    * refused, and the rows of the piece and the import's row with the new progress are one block. */
  private def piece(sequence: Long, resume: String)(take: (WriteView, ImportMarker) => ImportMarker): IO[Unit] = engine.write { view =>
    val marker = ClickHouseStorage.importing(view)
    if (sequence != marker.progress.sequence + 1) throw TransferRefused(TransferRefusal.OutOfOrder)
    view.put(take(view, marker).copy(progress = ImportProgress(sequence, resume)).row)
  }
  def importRevisions(sequence: Long, records: Vector[RevisionSnapshot], resume: String): IO[Unit] = piece(sequence, resume) { (view, marker) =>
    val (open, high) = items.restore(view, records, marker.open, marker.high)
    marker.copy(open = open, high = high)
  }
  def importWrites(sequence: Long, records: Vector[RecordedWrite], resume: String): IO[Unit] = piece(sequence, resume) { (view, marker) =>
    items.restoreWrites(view, records)
    marker
  }
  /** The account adapter's import over the unit's view: its rows and the import's row are one block. */
  def importAccounts(sequence: Long, records: Vector[AccountRecord], resume: String): IO[Unit] = piece(sequence, resume) { (view, marker) =>
    TransferRefused.accounts(ClickHouseAccounts.imported(view, records))
    marker
  }
  /** The last unit of an import: the layout's row gets its number and the import's row says that it ended, together. */
  def completeImport(sequence: Long): IO[Unit] = engine.write { view =>
    val marker = ClickHouseStorage.importing(view)
    if (sequence != marker.progress.sequence) throw TransferRefused(TransferRefusal.OutOfOrder)
    if (marker.open.nonEmpty) throw TransferRefused(TransferRefusal.BrokenChain)
    view.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, HaystackKinds.LayoutVersion.toString, Columns.empty))
    view.put(marker.copy(complete = true).row)
  }
  /** The engine's tables, where they do not exist yet (a store that holds nothing is asked too), then one unit: the
    * import's row names `source`, or the unit is refused; then the layout's row as a store that was
    * left has it ([[HaystackKinds.RetiredLayout]]), unless it holds that already. The import's row stays as it is:
    * it names the store this one was left for. */
  def retireImport(source: ImportSource): IO[Unit] = engine.createTables(retrieval.tables) *> engine.write { view =>
    if (!ImportMarker.read(view).exists(_.source == source)) throw TransferRefused(TransferRefusal.NotOfSource)
    // A store that a later build laid out is not marked by this one.
    if (!ClickHouseStorage.retired(view) && !ClickHouseStorage.layoutNumber(view).exists(_ <= HaystackKinds.LayoutVersion)) throw TransferRefused(TransferRefusal.LaterLayout)
    if (!ClickHouseStorage.retired(view)) view.put(Row(HaystackKinds.Store, HaystackKinds.LayoutKey, HaystackKinds.RetiredLayout, Columns.empty))
  }
}
object ClickHouseStorage {
  /** The storage as a server opens it: the account-controlled index of Haystack's namespace, bound to the preference
    * rows the account adapter writes for Haystack, and the item search bound to the same preferences. */
  def apply(engine: ClickHouseEngine, policy: ProjectionPolicy, profile: Option[RetrievalProfile], indexing: IndexingPolicy): ClickHouseStorage =
    new ClickHouseStorage(engine, policy, index(profile, indexing), Some(indexing), Clock.systemUTC())
  /** The index of such a storage: Haystack's namespace, account-controlled by the preference rows the account adapter
    * writes for Haystack. */
  def index(profile: Option[RetrievalProfile], indexing: IndexingPolicy): ClickHouseRetrieval =
    new ClickHouseRetrieval(HaystackStorage.IndexNamespace, profile, ClickHouseRetrieval.CandidatesPerLeg, Some(
      PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Haystack), IndexingPreferenceLayout.key, IndexingPreferenceLayout.Enabled,
        IndexingPreferenceLayout.Epoch, indexing.defaultEnabled)))

  /** What a start is told of a store whose layout's row no build of this binary's knowledge wrote. */
  private[clickhouse] val UnknownLayout = "unknown database migration"
  private val indexLayout: PartialFunction[Throwable, Throwable] = {
    case RetrievalError("config", _, _) => Fault("config", ClickHouseRetrieval.OtherLayout)
  }
  /** The ledger of the manifests adopted for Haystack's index: the index's namespace. */
  private val manifests = new ClickHouseManifestLedger(HaystackStorage.IndexNamespace)

  /** A row of the store's own that is written once: absent, it is written; equal, it is found; another value is a
    * configuration fault, and nothing is written. */
  private def settled(view: WriteView, key: String, value: String, refusal: String): Unit = view.get(HaystackKinds.Store, key) match {
    case None => view.put(Row(HaystackKinds.Store, key, value, Columns.empty))
    case Some(row) if row.body == value => ()
    case Some(_) => throw Fault("config", refusal)
  }
  /** Whether the unit's state is of a store that was left for the store it was filled from. */
  private[clickhouse] def retired(view: ReadView): Boolean = view.get(HaystackKinds.Store, HaystackKinds.LayoutKey).exists(row => HaystackKinds.retiredLayout(row.body))
  /** The number of the layout the unit's state is of, by its layout's row. */
  private def layoutNumber(view: ReadView): Option[Int] = view.get(HaystackKinds.Store, HaystackKinds.LayoutKey).flatMap(row => HaystackKinds.layoutNumber(row.body))
  /** An origin as a store names itself: letters, digits and the marks of a name. Any other text of an import's row
    * is no origin a line may print. */
  private val Origin = "[A-Za-z0-9._:/-]{1,200}"
  /** What a server is told of such a store: the configuration fault that names the store it was left for, by the
    * origin its import's row holds (a store is left by `retireImport` only, which requires that row). */
  private[clickhouse] def left(view: ReadView): Fault =
    Fault("config", ImportMarker.read(view).map(_.source.origin).filter(_.matches(Origin)).fold(UnknownLayout)(StoreImport.retiredText))
  /** The import the unit's state is in the middle of; a store that was left is in the middle of none. */
  private def importing(view: ReadView): ImportMarker = {
    if (retired(view)) throw TransferRefused(TransferRefusal.NotImporting)
    ImportMarker.unfinished(view)
  }
  /** The layout's row: absent, it is written; this binary's number, found; the number before it, raised to this
    * binary's (the caller's unit lays the index out, `migrate`). A store in the middle of an import says so in the
    * row, to this binary in words, and so does one that was left for the store it was filled from. Any other value
    * is a configuration fault, and nothing is written. */
  private def laidOut(view: WriteView): Unit = {
    val current = Row(HaystackKinds.Store, HaystackKinds.LayoutKey, HaystackKinds.LayoutVersion.toString, Columns.empty)
    view.get(HaystackKinds.Store, HaystackKinds.LayoutKey).map(_.body) match {
      case None => view.put(current)
      case Some(body) if body == current.body => ()
      case Some(body) if body == HaystackKinds.PreviousLayout.toString || body == HaystackKinds.BeforeCollection.toString => view.put(current)
      case Some(body) if body == HaystackKinds.ImportingLayout => throw Fault("config", StoreImport.UnfinishedText)
      case Some(body) if HaystackKinds.retiredLayout(body) => throw left(view)
      case Some(_) => throw Fault("config", UnknownLayout)
    }
  }
  /** Whether the unit's state has no row of a kind the storage keeps: of Haystack's own, of the accounts, of the index
    * and of the index's adopted manifests (the ledger's kind is none of the index's own). One bounded read for each
    * kind. A store that holds an adoption and nothing else is therefore not empty: no start of a server leaves one
    * (`migrate` writes the layout's row before a start adopts), so its adoptions are of an index this store does not
    * hold, and an import that began on it would start its first server under a manifest nobody adopted for it. */
  private def holdsNothing(view: ReadView): Boolean =
    (HaystackKinds.All ++ AccountKinds.All ++ ClickHouseRetrieval.Kinds :+ ClickHouseManifestLedger.Kind).forall(kind => view.range(KeyRange(kind, "", None, 1, reverse = false)).isEmpty)
}
