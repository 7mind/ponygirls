package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.std.Dispatcher
import cats.effect.unsafe.IORuntime
import chronicle.{MessageContextPolicy, MessageSearchCursors, SessionMessageSearchPolicy, TextFold}
import chronicle.api.{MessageContextResult, MessageSearchHit, SessionMessageSearchResult, Span}
import chronicle.{AccessEpochs, AnnotationPartial, AnnotationReservation, ArchiveDeclaration, ArchiveLifecycle, Check, CheckpointKey, Claim, ClaimLane, ClaimOrderReseed, ClaimOutcome,
  ClaimScope, Config, DeclaredDirectoryRule, DeclaredUser, DomainError, EmbeddingProgress, IndexProfile, IndexProfileCatalog, IndexingStage, JsonUtf8Size, LargeJobs, OwnerTarget, PartialLoad, ProviderFailure, ProviderOutcome,
  ProblemRows, ReadBudget, SearchIndex, SessionArchive, SessionReads, SnapshotProjection, SnapshotValidation, StorageFailure, StorageFailureClass, TransientOutcome, WindowWork, Wire}
import chronicle.api.{ChunksResult, ContentView, IngestReceipt, IngestRequest, MessageLocation, MessagesResult, SessionInfo, SessionResult, SourceIdentity, StatusResult}
import io.circe.Json
import java.time.Clock
import java.util.UUID
import ponygirls.auth.{AccountFailure, ManagedToken}
import ponygirls.auth.clickhouse.{ClickHouseAccountLifecycle, ClickHouseAccounts}
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, Collected, CollectionNotPermitted, EngineConfig, KeyRange, ReadLimits, ReadView, Row, Staging, StatementLimits, WriteView}
import ponygirls.retrieval.RetrievalUnit
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.StorageFailureClass as UnitFailure
import scala.collection.mutable
import scala.concurrent.duration.*

/** A member of a port that Chronicle's storage on ClickHouse does not have yet: `slice` of the design's section 7
  * builds it. No configuration can select this store, so no deployment reaches one. */
final class NotBuilt(what: String, slice: String) extends UnsupportedOperationException(s"$what is not built on ClickHouse yet (slice $slice of the design)")

/** What the storage has to know of the engine it is on and of the ports' bounds, beside the engine itself. The
  * limits must match the engine's, or the storage keeps what its engine cannot read and bounds what its
  * engine refuses: a wiring states them from the configuration it opens the engine with ([[StorageLimits.of]]), and
  * no storage has limits that nobody stated (the engine does not tell an adapter its configuration).
  *
  * @param answerBytes the most bytes of an answer that the engine's client accepts (`EngineConfig.maxAnswerBytes`: 64 MiB
  *                    in production). The storage keeps no row that a read of that engine could not return
  *                    ([[rowBytes]]). With the value of an engine that accepts more, the storage admits a revision
  *                    whose row its own engine's reads cannot return: every read of that revision's description and
  *                    every later ingest of its source then fails `Unavailable`, for good
  * @param statement the most the engine lets a statement's own time bound be ([[StorageLimits.statementBound]] of
  *                  `EngineConfig.statements`: 20 seconds in production)
  * @param admittedStatement after how long a statement of an admitted read is ended (`ReadBudget`: 5 seconds). A case
  *                          gives a shorter time. Whole milliseconds, and at most `statement`: the engine refuses a
  *                          statement with a longer bound of its own where a unit runs it, with an
  *                          `IllegalArgumentException`, so every admitted read would fail
  * @param stagedRowBytes the most bytes of one staged row as it travels, a JSON object: the server takes none beyond
  *                       536 870 912 (`input_format_json_max_object_size`, which a staged `INSERT` leaves at the
  *                       server's value); the bound here leaves 4 KiB for the row's own columns and names
  * @param unitRows the engine's maximum total rows in a block, including its commit header
  * @param unitBytes the engine's maximum measured bytes in a block, including its commit header
  * @param maintenanceRows the most rows of recorded parts that one unit of a retirement, of the sweep of staged
  *                        generations or of the removal of discarded pieces changes ([[Retiring]]): 500 in
  *                        production; a case gives a small number
  * @param lineageSegments the most open segments of its lineage that the switch of an incremental version may meet
  *                        ([[Publication.openSegments]]): 16 384 in production. A switch that would meet more is
  *                        refused `unit-too-large` (state `lineage-segments`) and nothing of it exists: each such
  *                        segment is a row or three of the switch's block */
final case class StorageLimits(answerBytes: Long, statement: FiniteDuration, admittedStatement: FiniteDuration, stagedRowBytes: Long, unitRows: Int, unitBytes: Long,
  maintenanceRows: Int = StorageLimits.MaintenanceRows,
  lineageSegments: Int = StorageLimits.LineageSegments, rawIngestBytes: Long = RawFiles.MaxIngestBytes,
  rawUnitRowJson: Int = ponygirls.clickhouse.UnitLimits.MaxRowJson) {
  require(rawIngestBytes > 0 && rawIngestBytes <= RawFiles.MaxIngestBytes, "invalid ClickHouse raw ingest bound")
  require(answerBytes >= 4096 && stagedRowBytes >= 4096 && unitRows >= 2 && unitBytes >= 1 && maintenanceRows >= 1 && lineageSegments >= 1, "invalid storage limits")
  require(admittedStatement >= 1.milli && admittedStatement.toMicros % 1000 == 0, "the bound of an admitted read's statement is whole milliseconds")
  require(admittedStatement <= statement,
    s"a statement of an admitted read would be bounded at ${admittedStatement.toMillis} ms, and the engine lets a statement's own bound be ${statement.toMillis} ms at the most")
  /** The most a row of unbounded content (a revision's, which holds the request's envelope) may measure, by the
    * engine's measure of a row (512 bytes and its text in UTF-8, [[Measure]]): what the engine answers in one read
    * whatever the row's characters, a sixth of the answer bound (`ReadLimits.of`), 11 184 725 bytes in production. */
  val rowBytes: Long = ReadLimits.of(answerBytes).answerBytes
}
object StorageLimits {
  /** After how long a statement of an admitted read is ended: `ReadBudget`'s deadline class. */
  val AdmittedStatement: FiniteDuration = 5.seconds
  /** The most bytes of one staged row as it travels: the server's bound of a JSON object, less 4 KiB for the row's own
    * columns and names. */
  val StagedRowBytes: Long = 536870912L - 4096L
  /** The most rows of recorded parts that one unit of the maintenance changes: a block of some 150 KiB, and the
    * parts of 250 000 pieces. */
  val MaintenanceRows: Int = 500
  /** The most open segments of its lineage that an incremental version's switch may meet. A switch closes each one
    * it meets and puts at most two parts of it again: at most some 50 000 row versions of about 700 bytes by the
    * engine's measure beside its own ranges, a sixth of a block's bytes. */
  val LineageSegments: Int = 16384
  /** The most a statement's own time bound may be on an engine of these bounds of a statement: how long its server
    * lets any statement run and, where that is less, its client's wait for an answer less the margin for the server's
    * end of the statement to arrive. The engine decides so where a unit runs a statement (`SnapshotQuery.within`); its
    * rule is private to it and stated again here, and `ClickHouseSessionReadsTest` holds the two equal. */
  def statementBound(statements: StatementLimits): FiniteDuration = statements.serverSeconds.seconds.min(statements.deadline - StatementLimits.AnswerMargin).max(Duration.Zero)
  /** The limits of a storage on an engine opened with `engine`: its answer, statement and commit block bounds,
    * with the ports' own bounds. Refused, with an `IllegalArgumentException`, for an engine that
    * lets no statement run as long as an admitted read's ([[AdmittedStatement]]). */
  def of(engine: EngineConfig): StorageLimits = StorageLimits(engine.maxAnswerBytes, statementBound(engine.statements), AdmittedStatement, StagedRowBytes, engine.units.rows, engine.units.bytes, rawUnitRowJson = engine.units.rowJson)
}

/** How the engine's failures reach a caller of Chronicle's ports, which decides on the class of a
  * `chronicle.StorageFailure` and never on what a backend reported (the design's 2.5, the row of `StorageFailure`):
  *
  * | The engine's failure | Here |
  * |---|---|
  * | `store-unavailable`, `admission-full`, `admission-timeout` | `Unavailable` |
  * | `outcome-unknown` | `OutcomeUnknown` |
  * | `unit-too-long` | `DeadlineExceeded` |
  * | `runtime-closed` | `Closed` |
  * | `conflict-with-writer`, `unit-too-large` | passed on as the engine raised them, `ponygirls.storage.StorageFailure`: to every caller a failure of Chronicle's class `ConflictWithWriter` or `UnitTooLarge`, which `chronicle.StorageFailure.classOf` answers for the common type (the design's C3 and C7; slice S2-PC1 made the two vocabularies one) |
  * | `store-fault`, `lease-ended` | passed on: after the first the service stops; no unit of this storage relies on a lease yet |
  *
  * The state of the failure is the engine's code. What a unit's work threw (a `DomainError`, a storage failure of the
  * adapter's own) is passed on as it is. */
private[clickhouse] object Failures {
  private def classified(failureClass: StorageFailureClass, code: String, origin: Throwable): StorageFailure = StorageFailure(failureClass, Some(code), origin)
  def ofStore(error: Throwable): Throwable = error match {
    case failure: ponygirls.storage.StorageFailure => failure.failureClass match {
      case UnitFailure.OutcomeUnknown => classified(StorageFailureClass.OutcomeUnknown, failure.failureClass.code, failure)
      case UnitFailure.UnitTooLong => classified(StorageFailureClass.DeadlineExceeded, failure.failureClass.code, failure)
      case UnitFailure.ConflictWithWriter | UnitFailure.UnitTooLarge => failure
    }
    case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.Unavailable => classified(StorageFailureClass.Unavailable, failure.code, failure)
    case failure: RuntimeFailure if failure.code == "runtime-closed" => classified(StorageFailureClass.Closed, failure.code, failure)
    case failure: RuntimeFailure if failure.code == "admission-full" || failure.code == "admission-timeout" => classified(StorageFailureClass.Unavailable, failure.code, failure)
    case other => other
  }
}

/** The two counters of AccessEpochs as rows ([[ChronicleKinds.Epoch]]). A unit that makes a change the port's list
  * counts puts the counter's next value in its own block, so the change and the advance take effect together or not at
  * all (the design's M6): there is no trigger. */
private[clickhouse] object Epochs {
  val unprepared = "no start has prepared this store"
  /** The counter under `key` in the unit's state. On a store without the layout's row no start has ended: the reading
    * fails as the store fails. A store that a start prepared and that holds no counter is inconsistent: `unavailable`
    * names the counter for the refusal `security-state`. */
  def read(view: ReadView, key: String, unavailable: String): Long = view.get(ChronicleKinds.Epoch.name, key) match {
    case Some(row) => EpochRow.value(row)
    case None =>
      if (view.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey).isEmpty)
        throw StorageFailure(StorageFailureClass.Fault, Some("unprepared"), new IllegalStateException(unprepared))
      throw DomainError("security-state", unavailable)
  }
  val SecurityUnavailable = "security epoch is unavailable"
  def security(view: ReadView): Long = read(view, ChronicleKinds.SecurityKey, SecurityUnavailable)
  def indexing(view: ReadView): Long = read(view, ChronicleKinds.IndexingKey, "indexing epoch is unavailable")
  /** Advances the security epoch from `current`, its value in the unit's state, by `changes`: the changes this unit
    * made that the epoch counts. Without one nothing is put. */
  def secure(view: WriteView, current: Long, changes: Int): Unit =
    if (changes > 0) view.put(EpochRow.row(ChronicleKinds.SecurityKey, Math.addExact(current, changes.toLong)))
  def indexingChanged(view: WriteView): Unit = {
    val next = Math.incrementExact(indexing(view))
    secure(view, security(view), 1)
    view.put(EpochRow.row(ChronicleKinds.IndexingKey, next))
  }
}

/** Chronicle's projection of the account directory, with a unique row for each retained login. */
private[clickhouse] object Users {
  /** Rows of a page: a user's row is a few hundred bytes, so a page stays far below an answer's bound. */
  val PageRows = 1000
  /** Every row of `kind` in the unit's state, page by page, given its first page of `PageRows` rows at the most. */
  def rest(view: ReadView, kind: Kind, first: Vector[Row]): Vector[Row] = {
    val rows = Vector.newBuilder[Row] ++= first
    var last = first
    while (last.size == PageRows) {
      last = view.range(kind.page()(Some(last.last.key), PageRows))
      rows ++= last
    }
    rows.result()
  }
  def get(view: ReadView, id: String): Option[StoredUser] = Option.when(Keys.fits(id))(view.get(UserRow.kind.name, UserRow.kind.key(id))).flatten.map(UserRow.value)
  def all(view: ReadView): Vector[StoredUser] = rest(view, UserRow.kind, view.range(UserRow.kind.page()(None, PageRows))).map(UserRow.value)
  /** Writes `user` in place of `known`, the user's row in the unit's state (None: the store does not know the user):
    * its row, when it differs. Returns whether that is a change the security epoch counts: another login, credential
    * or `enabled` of a user the store knew. A new user is no change of a user. The caller advances the epoch by the
    * changes of its unit ([[Epochs.secure]]) and keeps the logins' rows. */
  def put(view: WriteView, known: Option[StoredUser], user: StoredUser): Boolean = {
    if (!known.contains(user)) view.put(UserRow.row(user))
    known.exists(user.changes)
  }
  /** One unit's change of whether a user is enabled, as the account plane's projection of a suspended or an activated
    * account makes it: the user's row and the security epoch's advance in one block, or nothing when the user is as
    * asked or unknown. One statement reads the user and the counter. */
  def enable(view: WriteView, id: String, enabled: Boolean): Unit = {
    val found = view.getAll(Vector(UserRow.kind.name -> UserRow.kind.key(id), ChronicleKinds.Epoch.name -> ChronicleKinds.SecurityKey), Nil).rows
    found(0).map(UserRow.value).foreach { known =>
      val changes = if (put(view, Some(known), known.copy(enabled = enabled))) 1 else 0
      Epochs.secure(view, found(1).map(EpochRow.value).getOrElse(throw DomainError("security-state", Epochs.SecurityUnavailable)), changes)
    }
  }
}

/** The names of the units that the operations of a claimed job make, as [[UnitSeam]] is told them: a claim's unit of
  * its own that ends superseded jobs, the unit of its take, and one for each operation of a claim that writes. */
private[clickhouse] object Units {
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
  val SweepStaged = "sweepStaged"
  val DeletePurged = "deletePurged"
}
/** A case's place around the units of a claimed job's operations (tests; production's changes nothing). `unit` is
  * given the work of the unit that an operation is about to make, under the operation's name ([[Units]]), and
  * answers the work the unit runs in its place: a case holds a unit after its opening read, or fails it before its
  * block. `left` runs when that unit has ended and before the operation answers: a case fails an operation whose
  * unit took effect. */
trait UnitSeam {
  def unit[A](name: String, work: WriteView => A): WriteView => A
  def left(name: String): Unit
  /** Runs inside the unit that records `part` of a publication, once the part's authority is decided and before
    * anything of it is written: a case fails the part here, and nothing of it exists. */
  def part(part: StagedPart): Unit = ()
}
object UnitSeam {
  val none: UnitSeam = new UnitSeam {
    def unit[A](name: String, work: WriteView => A): WriteView => A = work
    def left(name: String): Unit = ()
  }
}

/** What the parts of the storage that are written beside its class ask of it: its units, and what it knows of its
  * deployment. */
private[clickhouse] trait StorageUnits {
  def knownProfiles: Set[String]
  private[clickhouse] def indexingPolicy: ponygirls.auth.IndexingPolicy
  /** A unit that only reads. */
  private[clickhouse] def reading[A](work: ReadView => A): A
  /** The unit of an operation of a claimed job, under the operation's name ([[Units]]): a unit that may write, which
    * a case can stand around ([[UnitSeam]]). */
  private[clickhouse] def unit[A](name: String)(work: WriteView => A): A
  /** A try of a failure's record within `deadline`, the unit of [[unit]] under `name`. One that could not begin before
    * the deadline is refused, and nothing of it exists (`Unavailable`). One that the deadline cut is withdrawn if its
    * unit still waited for its turn; a unit that ran when the deadline passed runs on to its end, and the caller is
    * told `OutcomeUnknown`: the record may be written, and the same call made again finds it or writes it. */
  private[clickhouse] def within[A](deadline: Deadline, name: String)(work: WriteView => A): A
  /** Staging outside any unit and outside the writers' queue. */
  private[clickhouse] def staging[A](work: Staging => A): A
  /** What a claim of `revision` reads of its messages (`ClaimedMessages`), for `owner`'s source. */
  private[clickhouse] def claimedMessages(owner: String, revision: StoredRevision): StagedMessages
}

/** Chronicle's storage in one database of a ClickHouse server, on one engine (`shared/clickhouse-runtime`): the one
  * object that is to implement every storage port of Chronicle, as the in-memory archive does, over the kinds of
  * [[ChronicleKinds]] in the database's `control` table and the staged tables of [[ChronicleTables]]. So far (slices A0
  * to A4a of `docs/drafts/20261201-1717-chronicle-clickhouse-design.md`): [[AccessEpochs]], the first phase of
  * [[ArchiveLifecycle.start]], `ingest` of [[SessionArchive]], the claims and the operations of a claimed job
  * ([[ClaimPorts]], [[ClaimOperations]], [[FailureRecords]], [[CheckpointPorts]]), publications
  * ([[PublicationPorts]]: `publishProblems`, `publicationParent`, `retire`), of [[SessionReads]] the description of a
  * session, its messages, its chunks, its passages and their spans, where a message stands, Find within a session,
  * the context of a message and the status page, the upkeep of what publications leave ([[maintenance]]), and the
  * search index over what is published ([[SearchPorts]], slice A4b-1; the archive index is A4b-2's). Registration
  * and window decisions use persisted profiles without retargeting any owner. A start under another embedding space
  * still does not retarget; predecessor reuse and ended embedding-part retirement are not built. Beside them one
  * member raises [[NotBuilt]], `SearchIndex.embeddingProgress` ([[UnbuiltPorts]], slice A4b-3). The account
  * units and run authority share the archive snapshot and writes with the shared account store. No configuration
  * selects it.
  *
  * '''One state.''' Every operation of a port is one unit of `engine`: its reads are of the state at the head it
  * opened at, and what it writes is one block of the log or nothing. An operation that only reads is a unit that only
  * reads, which waits for no unit that writes, of this process or another. An `ingest` is a unit that reads, the
  * staging of its rows, and the unit that writes ([[Ingest]]); a publication is a unit for its start, one for each
  * part, whose rows are staged before it, and one for its switch ([[Publication]]); a read that can return indexed
  * content ends with a second unit that reads the indexing epoch again.
  *
  * '''Order.''' One engine for a process and a database: in the process, units that may write run one at a time, in
  * the order they arrive. Between processes nothing waits: of two units that read the same head, whatever they name,
  * one commits and the other fails with the engine's `conflict-with-writer` and writes nothing; made again, it reads
  * the new head. A unit that puts nothing sends no block and cannot fail so.
  *
  * '''Bounds.''' A unit ends within the engine's bound from its opening read (60 s in production) or fails
  * `unit-too-long`, here a storage failure of the class `DeadlineExceeded`; it is one block, `unit-too-large` beyond.
  * A revision's messages, raw files and fragments are staged rows, outside the block and the unit: the block of an
  * ingest holds the revision's row, with the envelope (the request without messages and files), and a dozen small
  * rows. The storage keeps no row that a read of its engine could not return: a request whose revision's row would
  * measure more than [[StorageLimits.rowBytes]], or one of whose staged rows would travel in more than
  * [[StorageLimits.stagedRowBytes]], is refused before anything is staged, with a storage failure of the class
  * `UnitTooLarge` ([[Ingest]], [[Content.stage]]).
  *
  * '''An admitted read's statements.''' A read under an admitted budget (`ReadBudget`) gives each statement of the
  * storage's own a time bound of [[StorageLimits.admittedStatement]], 5 seconds: the server ends the statement at
  * it, the engine fails the read `unit-too-long`, and the caller gets `DeadlineExceeded`. The engine's own statements
  * of the same read (a unit's opening read, a key, several keys in one statement) have the engine's bound for every
  * statement, 20 seconds in production, after which the read fails `Unavailable`: the engine takes no bound for
  * them. A read without a budget runs every statement under the engine's bound.
  *
  * '''Failures of the store''' are classified by [[Failures]].
  *
  * The ports are synchronous, as PostgreSQL's are: an operation runs its units to their end through `submit` and blocks
  * the calling thread meanwhile, which is a blocking thread of its caller (`Main` runs a start so).
  *
  * @param config the limits of a request (`SnapshotValidation`) and the default of an owner's indexing
  * @param catalog the profiles this deployment executes
  * @param limits what the storage has to know of `engine` and of the ports' bounds: `StorageLimits.of` the configuration
  *               that `engine` was opened with. There is no default: limits of another engine than this one let the
  *               storage keep rows that its engine cannot read ([[StorageLimits]]) */
final class ClickHouseStorage private (engine: ClickHouseEngine, config: Config, catalog: IndexProfileCatalog, submit: ClickHouseStorage.Submit, private[clickhouse] val limits: StorageLimits,
  seam: UnitSeam, files: Option[ClickHouseFilePlacement.Selection], afterHeadWrite: Option[() => Unit],
  upkeepSettings: => ClickHousePiecesUpkeep.Settings) extends ArchiveLifecycle with AccessEpochs with SessionArchive with SessionReads with ClaimPorts with ClaimOperations with FailureRecords with CheckpointPorts
  with PublicationPorts with SearchPorts {
  def this(engine: ClickHouseEngine, config: Config, catalog: IndexProfileCatalog, runtime: IORuntime, limits: StorageLimits,
    seam: UnitSeam = UnitSeam.none, files: Option[ClickHouseFilePlacement.Selection] = None) =
    this(engine, config, catalog, ClickHouseStorage.on(runtime), limits, seam, files, None, ClickHousePiecesUpkeep.Settings.production)

  private[clickhouse] lazy val searchUnits: Option[ClickHouseSearchUnits] = afterHeadWrite.map(_ => new ClickHouseSearchUnits(this, catalog.preferred))
  private lazy val embeddingStanding = new ClickHouseEmbeddingStanding(this, catalog.preferred)
  def embeddingProgress(reader: String): EmbeddingProgress = embeddingStanding.visible(reader).sessions

  /** A dark reader over an already prepared joined layout. Verification does not prepare tables or write a marker.
    * Standing borrows exactly the snapshot of rank, ACL, native names and payload proofs. */
  private[clickhouse] def manifestSearch(deployed: IndexProfile, within: FiniteDuration, clock: Clock, fetched: String => Unit): SearchIndex = {
    val units = searchUnits.getOrElse(throw DomainError("config", "pieces search requires the Manifest binding"))
    Check(deployed == catalog.preferred, "config", "pieces reader deployment differs from the store")
    run(engine.verifyCollectionTables(units.tables))
    new ClickHouseManifestSearch(this, units, deployed, embeddingStanding.on, within, clock, fetched)
  }

  /** Dark opt-in to candidate checkpointing and the joined completion. The port still publishes legacy rows only. */
  private[clickhouse] def publishWithPieces(claim: Claim, rows: ProblemRows): Boolean =
    publishWithPieces(claim, rows, RetrievalUnit.MaxManifestPieces)

  private[clickhouse] def publishWithPieces(claim: Claim, rows: ProblemRows, countLimit: Int): Boolean = {
    Check(countLimit >= 0 && countLimit <= RetrievalUnit.MaxManifestPieces, "invalid", "invalid candidate pieces count limit")
    val units = searchUnits.getOrElse(throw DomainError("config", "pieces publication requires the Manifest binding"))
    val preparation = new ClickHousePiecesPreparation(this, units, catalog)
    new ClickHousePiecesSwitch(this, units).publish(claim, rows)(staged => preparation.prepare(claim, staged, countLimit))
  }
  private[clickhouse] def nameHead(view: WriteView, owner: String, revision: StoredRevision, last: Option[String]): Unit =
    searchUnits.zip(afterHeadWrite).foreach { (units, installed) => ClickHouseHeadWrite.install(units, view, owner, revision, last)(installed) }
  private def run[A](unit: IO[A]): A = try submit(unit) catch { case scala.util.control.NonFatal(error) => throw Failures.ofStore(error) }
  /** A unit of this storage that only reads. */
  private[clickhouse] def reading[A](work: ReadView => A): A = run(engine.read(view => work(LiveSources.reading(view))))
  /** Acknowledged, committed proof of a serving layout on this handle; the boolean says whether a transfer
    * completed here. A reservation can only win at the pristine head, so a proved serving layout cannot acquire
    * one. Replacing the physical database under a running process is not supported. */
  private val serving = new java.util.concurrent.atomic.AtomicReference[Option[Boolean]](None)
  private val transferKey = ClickHouseTransferRows.State -> ClickHouseTransferRows.Archive
  private val layoutKey = ChronicleKinds.Layout.name -> ChronicleKinds.LayoutKey
  private def admitted(state: Option[Row]): Boolean = state.exists { row =>
    ClickHouseTransferRows.check(row.columns.s1 == ClickHouseTransferRows.Serving, chronicle.storage.transfer.Refusal.NotReady)
    true
  }
  private def guarded[A](work: WriteView => A)(await: IO[(A, Option[Boolean])] => IO[(A, Option[Boolean])]): IO[A] = {
    val unit = engine.write { view =>
      if (serving.get().nonEmpty) work(view) -> None
      else {
        val found = view.getAll(Vector(transferKey, layoutKey), Vector.empty).rows
        val imported = admitted(found(0))
        val checked = new TransferChanges(view, () => {
          ClickHouseTransferRows.check(found(1).nonEmpty, chronicle.storage.transfer.Refusal.NotReady)
          preparedLayout(found(1))
        })
        val result = work(checked)
        result -> Option.when(checked.changed && checked.servingLayout(found(1)))(imported)
      }
    }
    await(unit).map { case (result, proof) =>
      proof.foreach(_ => serving.compareAndSet(None, proof))
      result
    }
  }
  /** A unit of this storage that may write. */
  private[clickhouse] def writing[A](work: WriteView => A): A = run(guarded(view => work(LiveSources.writing(view)))(identity))
  private def preparedLayout(row: Option[Row]): Unit = checkLayout(row.getOrElse(
    throw StorageFailure(StorageFailureClass.Fault, Some("unprepared"), new IllegalStateException(Epochs.unprepared))))
  private[clickhouse] def unit[A](name: String)(work: WriteView => A): A = {
    val answer = writing(seam.unit(name, work))
    seam.left(name)
    answer
  }
  private[clickhouse] def filesystemUploads: Boolean = files.nonEmpty
  private[clickhouse] def publishUploadFile[A](work: WriteView => A): Either[Throwable, A] = {
    val name = ClickHouseUploads.PartUnit
    val commit = seam.unit(name, work)
    // The reservation used the ordinary guarded unit and committed on this handle before the byte put.
    val answer = try Right(submit(engine.writeHolding { raw =>
      try {
        if (serving.get().isEmpty) ClickHouseTransferRows.check(false, chronicle.storage.transfer.Refusal.NotReady)
        commit(LiveSources.writing(raw))
      } catch { case scala.util.control.NonFatal(error) => throw new ClickHouseFilePlacement.Unsubmitted(error) }
    })) catch {
      case error: ClickHouseFilePlacement.Unsubmitted => Left(error.error)
      case scala.util.control.NonFatal(error) if ClickHouseFilePlacement.refused(error) => Left(error)
      case scala.util.control.NonFatal(error) => throw Failures.ofStore(error)
    }
    answer.foreach(_ => seam.left(name))
    answer
  }
  private[clickhouse] def within[A](deadline: Deadline, name: String)(work: WriteView => A): A = {
    def cut(failureClass: StorageFailureClass, text: String): StorageFailure = StorageFailure(failureClass, Some("deadline"), new java.util.concurrent.TimeoutException(text))
    if (deadline.isOverdue()) throw cut(StorageFailureClass.Unavailable, "the deadline of a try had passed before the try began")
    val entered = seam.unit(name, work)
    val answer = run(guarded(raw => entered(LiveSources.writing(raw)))(_.timeoutTo(deadline.timeLeft,
      IO.raiseError(cut(StorageFailureClass.OutcomeUnknown, "a try was cut at its deadline")))))
    seam.left(name)
    answer
  }
  private[clickhouse] def staging[A](work: Staging => A): A = {
    // Out-of-unit staging cannot rely on an Empty read. Once the layout exists, a reservation has already lost.
    if (serving.get().isEmpty) run(engine.read { view =>
      val found = view.getAll(Vector(transferKey, layoutKey), Vector.empty).rows
      admitted(found(0))
      preparedLayout(found(1))
    })
    run(engine.staging(work))
  }
  protected def deployment: Config = config
  protected def executable: IndexProfileCatalog = catalog
  protected def storageLimits: StorageLimits = limits
  private[clickhouse] def refusing(part: StagedPart): Unit = seam.part(part)
  private[clickhouse] val retiring: Retiring = new Retiring(this, limits.maintenanceRows, limits.rowBytes)
  private val purged = new PurgedSources(limits, step => {
    // Erasure is the one consumer of the hidden rows, not a read of the live projection.
    val more = run(guarded(seam.unit(Units.DeletePurged, step))(identity))
    seam.left(Units.DeletePurged)
    more
  }, files.map(selection => () => new ClickHouseFileRecovery(this, selection.placement)))
  lazy val maintenance: chronicle.StorageMaintenance = {
    val indexUpkeep = searchUnits.fold(IO.unit)(units => new ClickHousePiecesUpkeep(this, units, upkeepSettings).run)
    new ClickHouseMaintenance(retiring, purged, indexUpkeep)
      .withUploadSweep(ClickHouseUploadMaintenance.sweep(this))
  }

  /** Physical upkeep, separately from `StorageMaintenance`: a failed or slow mutation must not stop logical
    * cleanup. Use the writer's engine for the floor's unit; the engine serializes passes. The scheduler calls again
    * at the next interval after a failure (including a writer's first rejection after a server restart). */
  def collect(logger: logstage.IzLogger): IO[Collected] = (for {
    tables <- engine.read { view =>
      import ChronicleKinds.Space
      val imported = serving.get() match {
        case Some(proof) => preparedLayout(view.get(layoutKey._1, layoutKey._2)); proof
        case None =>
          val found = view.getAll(Vector(transferKey, layoutKey), Vector.empty).rows
          val imported = admitted(found(0))
          preparedLayout(found(1))
          imported
      }
      val spaces = Users.rest(view, Space, view.range(Space.page()(None, Users.PageRows)))
      val ordinary = ChronicleCollectionTables.in(view, spaces.map(SpaceRow.dimensions))
      val productTables = {
      if (imported) ordinary :+ ClickHouseTransferRows.AuthorityTable else ordinary
      }
      if (imported) productTables :+ ClickHouseTransferRows.FamilyTable else productTables
    }
    result <- engine.collect(tables)
    _ <- IO {
      val line = result.line
      if (result.ended.nonEmpty || result.unfinished.nonEmpty) logger.warn(s"ClickHouse collection incomplete: $line")
      else logger.info(s"ClickHouse collection: $line")
    }
  } yield result).adaptError { case scala.util.control.NonFatal(error) => Failures.ofStore(error) }.onError {
    case denied: CollectionNotPermitted => IO {
      val missing = denied.missing.mkString(", ")
      logger.error(s"ClickHouse collection failed: class=CollectionNotPermitted missing=$missing")
    }
    case error => IO {
      val failureClass = StorageFailure.classOf(error).fold(error.getClass.getSimpleName)(_.toString)
      logger.error(s"ClickHouse collection failed: class=$failureClass")
    }
  }

  // SessionArchive: ingest.
  val knownProfiles: Set[String] = catalog.knownProfiles
  private[clickhouse] def indexingPolicy: ponygirls.auth.IndexingPolicy = config.indexingPolicy
  private[clickhouse] val accountUnits = new ClickHouseAccountUnits(this, Clock.systemUTC(), () => catalog.preferred.profile, () => searchUnits)
  def accounts: chronicle.AccountUnits = accountUnits
  private[clickhouse] val rebuilds = new ClickHouseOwnerReindex(catalog, indexingPolicy, CohortRetirement)
  val mutations: chronicle.OwnerMutations = new ClickHouseOwnerMutations(this, catalog)
  val reindex: chronicle.OwnerReindex = new chronicle.OwnerReindex {
    import chronicle.{OwnerReindexOutcome, OwnerReindexPreview}
    import chronicle.api.ReindexStatusResult
    def preview(owner: String): OwnerReindexPreview = reading(rebuilds.plan(_, owner))
    def apply(owner: String, request: UUID, profile: String, selectionHash: String, confirm: Boolean): OwnerReindexOutcome =
      writing(rebuilds.apply(_, owner, request, profile, selectionHash, confirm))
    def completed(owner: String): Boolean = reading(rebuilds.completed(_, owner))
    def status(owner: String, request: UUID): ReindexStatusResult = reading(rebuilds.status(_, owner, request))
  }
  def authorization(auth: chronicle.Auth): chronicle.RunAuthorization = new ClickHouseRunAuthorization(this, (unit, identity) => auth.currentBrowser(unit, identity))
  private[clickhouse] def filePlacement: Option[ClickHouseFilePlacement] = files.map(_.placement)
  /** The engine this storage was built with, read-only: the serving schedule's report runs on it (ClickHouseSelectedStore). */
  private[clickhouse] def activeEngine: ClickHouseEngine = engine
  private[clickhouse] def rawStore(windowBytes: Int): chronicle.RawStore = new RawFiles.Store(this, config.maxRawReadBytes, windowBytes)
  private[clickhouse] def publishFiles[A](work: WriteView => A): A = {
    val name = ClickHouseFilePlacement.PublishUnit
    val commit = seam.unit(name, work)
    // Only the engine's own answer is judged here: a hook after the commit (`left`) cannot unsettle or settle an ID.
    val answer = try submit(engine.writeHolding { raw =>
      try commit(LiveSources.writing(raw)) catch { case scala.util.control.NonFatal(error) => throw new ClickHouseFilePlacement.Unsubmitted(error) }
    }) catch {
      case error: ClickHouseFilePlacement.Unsubmitted => throw error
      case scala.util.control.NonFatal(error) if ClickHouseFilePlacement.refused(error) => throw new ClickHouseFilePlacement.Unsubmitted(error)
      case scala.util.control.NonFatal(error) => throw Failures.ofStore(error)
    }
    seam.left(name)
    answer
  }
  private[clickhouse] def uploadStore(policy: chronicle.UploadPolicy): chronicle.UploadStore = uploadStore(config, policy, _ => ())
  private[clickhouse] def uploadStore(configuration: Config, policy: chronicle.UploadPolicy, decided: String => Unit): chronicle.UploadStore =
    new ClickHouseUploads(this, configuration, catalog, policy, decided)
  def ingest(owner: String, request: IngestRequest): IngestReceipt = ingest(owner, request, request)
  /** `request` stored as its source's next revision, once `judged` passes the rules of a request: the same request,
    * but for a case's ingest of a start that only an earlier release admitted (`ContractStore.ingestLegacy`). */
  private[clickhouse] def ingest(owner: String, request: IngestRequest, judged: IngestRequest): IngestReceipt = ingest(owner, request, judged, _ => ())
  /** [[ingest]], with `staged` told what was staged before the unit that names it begins: a case's place between the
    * two. Three steps ([[Ingest]]): a no-change unit on the writer's queue decides the request against the head there;
    * the rows of the new revision are staged for that head, outside the writers' queue; one unit decides again at its own
    * head and writes the new head whole. A request that is refused or replayed in the first step stages nothing. */
  private[clickhouse] def ingest(owner: String, request: IngestRequest, judged: IngestRequest, staged: StagedRevision => Unit): IngestReceipt = {
    SnapshotValidation.validate(judged, config)
    // No user of this store has an id that its keys cannot hold.
    Check(Keys.fits(owner), "unauthorized", "owner disabled")
    val key = Wire.hash(Wire.canonical(Wire.encode(SourceIdentity.codecJson, request.source)))
    val digest = Wire.hash(Wire.canonical(Wire.encode(IngestRequest.codecJson, request)))
    val snapshot = SnapshotProjection(request)
    val admitted = writing { view =>
      Ingest.read(view, catalog, indexingPolicy, limits, owner, key, request, snapshot, digest, None, revision = true) match {
        case Ingested.Replayed(receipt) => Left(receipt)
        case ready: Ingested.Admitted =>
          val source = ready.source.fold(UUID.randomUUID())(_.id)
          Right((ready, source, Ingest.rawBudget(view, limits, owner, key, request, snapshot, digest, ready, source)))
      }
    }
    admitted match {
      case Left(receipt) => receipt
      case Right((ready, source, preflight)) =>
        filePlacement match {
          case None =>
            ClickHouseFileRows.checkPlacement(ready.placement, None)
            val rows = staging(Content.stage(_, owner, source, ready.head, ready.described, snapshot, limits, preflight.native))
            staged(rows)
            writing(Ingest.commit(_, catalog, indexingPolicy, limits, owner, key, request, snapshot, digest, rows)(nameHead))
          case Some(placement) =>
            placement.ingest(this, catalog, owner, key, request, snapshot, digest, ready, source, preflight, staged)
        }
    }
  }

  // SessionReads.
  /** A read's unit, and for a read that can return indexed content the port's last step: the indexing epoch read
    * again in a second unit, and the read refused `unavailable` when it is another than the one of the state the read
    * answered of (an owner's indexing was switched meanwhile). Where the head did not move between the two units
    * nothing changed, and the second unit is its opening read alone. `work` returns its answer and the indexing epoch
    * of its state. */
  private def answered[A](indexed: Boolean)(work: ReadView => (A, Long)): A = {
    val (answer, head, epoch) = reading { view => val (answer, epoch) = work(view); (answer, view.head, epoch) }
    if (indexed) Check(reading(view => if (view.head == head) epoch else Epochs.indexing(view)) == epoch, "unavailable", "indexing policy changed during read; retry the request")
    answer
  }
  private[clickhouse] def indexed[A](work: ReadView => (A, Long)): A = answered(indexed = true)(work)
  private def count(name: String, value: Int): Long = JsonUtf8Size(Json.obj(name -> Json.fromInt(value)))
  /** The time bound of a statement of the storage's own in a read under `budget`: an admitted read's statement is
    * ended after [[StorageLimits.admittedStatement]]; an unrestricted read's runs under the engine's bound. */
  private def bound(budget: ReadBudget): Option[FiniteDuration] = budget match { case ReadBudget.Unrestricted => None; case _ => Some(limits.admittedStatement) }
  /** The source and the view of a read of a session that takes a selector, with the row of the view's generation and
    * the indexing epoch of the unit's state, in the port's order: whether the reader may read the source, by one
    * statement that answers nothing of a revision; the session's view charged; the view refused. What the read then
    * needs of the view's revision it asks afterwards: its extent ([[paged]]) or, for a description alone, its row. */
  private def viewed(view: ReadView, reader: String, id: UUID, selector: Option[ContentView], budget: ReadBudget): (StoredSource, ContentView, Option[StoredGeneration], Long, Boolean) = {
    val (source, epoch, allowed) = Reads.source(view, reader, id, indexingPolicy)
    budget.admit(Reads.viewCharge(source, allowed))
    val (selected, generation) = Reads.selected(view, source, selector, allowed)
    (source, selected, generation, epoch, allowed)
  }
  /** [[viewed]], with the extent of the view's revision: what a page of its content needs of it, by one statement over
    * the typed columns of the revision's row. The row itself, whose body holds the envelope, is megabytes that no
    * page charges: a page never fetches it. */
  private def paged(view: ReadView, reader: String, id: UUID, selector: Option[ContentView], budget: ReadBudget): (StoredSource, ContentView, Option[StoredGeneration], RevisionExtent, Long) =
    paged(view, reader, id, selector, budget, bound(budget))
  /** [[paged]] with `statement` for the time bound of the extent's statement: a read that bounds its statements
    * whatever its budget (Find) bounds this one too. */
  private def paged(view: ReadView, reader: String, id: UUID, selector: Option[ContentView], budget: ReadBudget, statement: Option[FiniteDuration]): (StoredSource, ContentView, Option[StoredGeneration], RevisionExtent, Long) = {
    val (source, selected, generation, epoch, _) = viewed(view, reader, id, selector, budget)
    (source, selected, generation, Reads.extent(view, id, selected.revision, statement), epoch)
  }
  /** A page of the chunks of `generation`, at the ordinals from `offset`, at most `limit` and no further than its
    * pieces, with what it charges: the stored costs of the page's rows and the count, by a statement that fetches no
    * chunk; `fetch` then fetches the chunks. A view without a generation has no chunks and charges nothing. */
  private def chunkPage(view: ReadView, source: StoredSource, generation: Option[StoredGeneration], offset: Int, limit: Int, budget: ReadBudget): (Long, Int, () => List[chronicle.api.Chunk]) =
    generation match {
      case None => (0L, 0, () => Nil)
      case Some(stored) =>
        val held = Generations.Held.version(source.owner, stored, chronicle.GenerationRows.Kind.Piece)
        val until = math.min(stored.pieces.toLong, offset.toLong + limit)
        val charge = if (budget == ReadBudget.Unrestricted) 0L else Generations.costs(view, held, offset.toLong, until, bound(budget)).foldLeft(count("count", stored.pieces))(Math.addExact)
        (charge, stored.pieces, () => Generations.chunks(view, held, offset.toLong, until, bound(budget)).toList)
    }
  def session(reader: String, id: UUID): SessionInfo = answered(indexed = true) { view =>
    val (source, selected, _, epoch, allowed) = viewed(view, reader, id, None, ReadBudget.unrestricted)
    Reads.info(source, selected, Reads.revision(view, id, selected.revision), allowed) -> epoch
  }
  /** The description of the view and the first page of its chunks. The revision's row, with the envelope, and the
    * chunks are fetched last: once the reader may read the source and, in an admitted read, once the description,
    * by its stored cost, and the chunks, by theirs, are charged in one charge (statements that answer no body). */
  def readSession(reader: String, id: UUID, selector: Option[ContentView], budget: ReadBudget): SessionResult = answered(indexed = true) { view =>
    val (source, selected, generation, epoch, allowed) = viewed(view, reader, id, selector, budget)
    val (charge, _, chunks) = chunkPage(view, source, generation, 0, 100, budget)
    if (budget != ReadBudget.Unrestricted) budget.admit(Math.addExact(charge,
      RevRow.description(Reads.described(view, id, selected.revision, bound(budget)), source.owner, source.head, Reads.published(source, allowed).map(_.revision))))
    SessionResult(Reads.info(source, selected, Reads.revision(view, id, selected.revision), allowed), chunks()) -> epoch
  }
  def messages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView], budget: ReadBudget): MessagesResult =
    messages(reader, id, offset, limit, selector, budget, SessionReads.messagePageBytes)
  /** `messages` with `pageBytes` in the place of the port's bound of a page. After the view and the extent of its
    * revision: one statement gives the stored costs and sizes of the positions asked for and fetches no value; the
    * page is cut by the costs and charged by them; then the values of the page are fetched, in statements bounded by
    * their sizes ([[Content.values]]). */
  private[clickhouse] def messages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView], budget: ReadBudget, pageBytes: Long): MessagesResult = {
    Check.contentPage(offset, limit)
    answered(selector.forall(_.generationId.nonEmpty)) { view =>
      val (source, selected, _, revision, epoch) = paged(view, reader, id, selector, budget)
      val held = Content.Held(source.owner, revision)
      val asked = if (offset >= revision.messages) Vector.empty else Content.sizes(view, held, offset, math.min(revision.messages.toLong, offset.toLong + limit).toInt, bound(budget))
      // The longest run from the first whose rows cost at most the bound together, and never fewer than one.
      val page = asked.take(math.max(1, asked.iterator.map(_.cost).scanLeft(0L)(Math.addExact).drop(1).count(_ <= pageBytes)))
      budget.admit(Math.addExact(count("message_count", revision.messages), page.iterator.map(_.cost).foldLeft(0L)(Math.addExact)))
      MessagesResult(Content.values(view, held, page, bound = bound(budget)).map(Content.message).toList, revision.messages, offset, selected) -> epoch
    }
  }
  /** A page of the chunks of the view's generation ([[chunkPage]]); a view without a generation has none. */
  def pageChunks(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView], budget: ReadBudget): ChunksResult = {
    Check.contentPage(offset, limit)
    answered(selector.forall(_.generationId.nonEmpty)) { view =>
      val (source, selected, generation, _, epoch) = paged(view, reader, id, selector, budget)
      val (charge, total, chunks) = chunkPage(view, source, generation, offset, limit, budget)
      budget.admit(charge)
      ChunksResult(chunks(), total, offset, selected) -> epoch
    }
  }
  /** A page of the passages of the view's generation, by their ordinals; a view without a generation has none. It
    * takes no budget (`PassageReader`). */
  def passages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView]): chronicle.api.PassagesResult = {
    Check.contentPage(offset, limit)
    answered(selector.forall(_.generationId.nonEmpty)) { view =>
      val (source, selected, generation, _, epoch) = paged(view, reader, id, selector, ReadBudget.unrestricted)
      generation.fold(chronicle.api.PassagesResult(selected, chronicle.api.PassageFormat.Unindexed, Nil, 0, offset)) { stored =>
        val held = Generations.Held.version(source.owner, stored, chronicle.GenerationRows.Kind.Passage)
        chronicle.api.PassagesResult(selected, chronicle.api.PassageFormat.ContextAwareProblems,
          Generations.passages(view, held, offset.toLong, math.min(stored.passages.toLong, offset.toLong + limit)).toList, stored.passages.toLong, offset)
      } -> epoch
    }
  }
  /** A page of the spans of the passage of the id `passageId` that the view's generation holds, by their ordinals. */
  def passageSpans(reader: String, id: UUID, passageId: UUID, offset: Int, limit: Int, selector: Option[ContentView]): chronicle.api.PassageSpansResult = {
    Check.contentPage(offset, limit)
    answered(selector.forall(_.generationId.nonEmpty)) { view =>
      val (source, selected, generation, _, epoch) = paged(view, reader, id, selector, ReadBudget.unrestricted)
      val stored = generation.getOrElse(throw DomainError("invalid", "passage spans require an indexed content view"))
      val passage = Generations.passage(view, Generations.Held.version(source.owner, stored, chronicle.GenerationRows.Kind.Passage), passageId).getOrElse(throw DomainError("not-found", "passage not found"))
      val spans = Generations.spans(view, Generations.Held.version(source.owner, stored, chronicle.GenerationRows.Kind.Span), passageId, passage.ordinal, offset.toLong,
        math.min(passage.spanCount, offset.toLong + limit))
      chronicle.api.PassageSpansResult(selected, passageId, spans.toList, passage.spanCount, offset) -> epoch
    }
  }
  def locateMessage(reader: String, id: UUID, selector: ContentView, messageId: String): MessageLocation = {
    Check.text(messageId, 256)
    answered(selector.generationId.nonEmpty) { view =>
      val (source, selected, _, revision, epoch) = paged(view, reader, id, Some(selector), ReadBudget.unrestricted)
      val position = Content.locate(view, Content.Held(source.owner, revision), messageId).getOrElse(throw DomainError("not-found", "message not found"))
      MessageLocation(selected, position, revision.messages) -> epoch
    }
  }
  /** Find and the context of a message end the storage's own statements at the admitted read's bound whatever the
    * caller's budget (the extent's statement too), as PostgreSQL's adapters give theirs five seconds, and answer a
    * statement that was ended so as those adapters do: `deadline`, never an empty or a partial answer. The engine's
    * own two statements of the unit (its opening read, the source's rows) have the engine's bound. */
  private def ended[A](what: String)(read: => A): A =
    try read catch { case error: Throwable if StorageFailure.classOf(error).contains(StorageFailureClass.DeadlineExceeded) => throw DomainError("deadline", s"$what statement deadline exceeded") }
  /** The cursors of Find: of this storage's instance, as PostgreSQL's reader has its own; a restart invalidates them. */
  private val searchCursors = new MessageSearchCursors
  /** Find within a session (`MessageSearchReader`). After the view and the extent of its revision, and the cursor: one
    * statement over the folds of the revision's messages past the cursor's position ([[Find.matches]]), which answers
    * the positions of a page and of its lookahead, each with the cost of its locator row. The locators are bounded
    * and charged by those costs, the lookahead's among them; then the ids of the page are fetched ([[Find.ids]]). */
  def searchSessionMessages(reader: String, id: UUID, selector: ContentView, literal: String, cursor: Option[String], limit: Int, budget: ReadBudget): SessionMessageSearchResult = {
    SessionMessageSearchPolicy.validate(literal, cursor, limit)
    val statement = Some(limits.admittedStatement)
    ended("message search")(answered(selector.generationId.nonEmpty) { view =>
      val (source, selected, _, revision, epoch) = paged(view, reader, id, Some(selector), budget, statement)
      val after = searchCursors.decode(reader, id, selected, literal, cursor)
      val held = Content.Held(source.owner, revision)
      val found = Find.matches(view, held, TextFold.fold(SnapshotProjection.text(literal)), after, limit + 1, statement)
      val bytes = found.iterator.map(_._2).foldLeft(0L)(Math.addExact)
      SessionMessageSearchPolicy.locatorBytes(bytes)
      budget.admit(bytes)
      val page = found.take(limit).map(_._1)
      val ids = Find.ids(view, held, page, statement)
      val hits = page.map(position => MessageSearchHit(ids(position), position)).toList
      val next = if (found.size > limit) hits.lastOption.map(hit => searchCursors.encode(reader, id, selected, literal, hit.position)) else None
      SessionMessageSearchResult(selected, hits, next) -> epoch
    })
  }
  /** The context of a message (`ContextReader`), under the budget of a context read, which the session's view is
    * charged first: [[Find.context]]. */
  def readMessageContext(reader: String, id: UUID, selector: ContentView, anchor: Span, beforeBytes: Int, afterBytes: Int, budget: ReadBudget): MessageContextResult = {
    MessageContextPolicy.validate(anchor, beforeBytes, afterBytes)
    val bounded = MessageContextPolicy.budget(budget)
    ended("context")(answered(selector.generationId.nonEmpty) { view =>
      val (source, selected, _, revision, epoch) = paged(view, reader, id, Some(selector), bounded)
      Find.context(view, Content.Held(source.owner, revision), id, selected, anchor, beforeBytes, afterBytes, bounded, Some(limits.admittedStatement)) -> epoch
    })
  }
  /** The jobs of the enabled reader's own and directly shared sources, each as the store keeps it, but a Running job that its
    * owner's indexing no longer admits, which is shown parked ([[Statuses]]). One statement gives the count and the
    * page; an admitted read takes the page's costs first, each of the job as the page shows it, charges, and fetches
    * the jobs by a second statement. */
  def statuses(reader: String, offset: Int, limit: Int, budget: ReadBudget): StatusResult = {
    Check.page(offset, limit)
    answered(indexed = true) { view =>
      val found = if (Keys.fits(reader)) Some(Reads.all(view, Vector(ChronicleKinds.User.name -> ChronicleKinds.User.key(reader),
        ChronicleKinds.Epoch.name -> ChronicleKinds.IndexingKey, OwnerAccess.preference(reader)), Vector(OwnerAccess.firstGroups(reader)))) else None
      val epoch = found.flatMap(_.rows(1)).map(EpochRow.value).getOrElse(Epochs.indexing(view))
      val relation = found.filter(_.rows(0).map(UserRow.value).exists(_.enabled)).map { rows =>
        OwnerAccess.Relation(reader, rows.ranges(0).nonEmpty, OwnerAccess.indexing(rows.rows(2), indexingPolicy), indexingPolicy)
      }
      val unrestricted = budget == ReadBudget.Unrestricted
      val (total, page) = relation.fold((0, Vector.empty[ListedJob]))(access => Statuses.page(view, access, offset, limit, fetched = unrestricted, bound(budget)))
      budget.admit(Math.addExact(count("count", total), page.iterator.map(_.cost).foldLeft(0L)(Math.addExact)))
      val jobs = if (unrestricted || page.isEmpty) page else Statuses.page(view, relation.get, offset, limit, fetched = true, bound(budget))._2
      val visible = jobs.map(_.job.getOrElse(Stored.broken(ChronicleKinds.JobBy)))
      val preferences = if (relation.exists(_.shared)) OwnerAccess.preferences(view, visible.map(_.owner).distinct, indexingPolicy) else Map.empty
      StatusResult(visible.map(job => Statuses.shown(job, preferences.getOrElse(job.owner, relation.get.own))).toList, total) -> epoch
    }
  }
  /** What a claim of `revision` reads of its messages (`ClaimedMessages`), for `owner`'s source. */
  private[clickhouse] def claimedMessages(owner: String, revision: StoredRevision): StagedMessages = new StagedMessages(this, Content.Held(owner, revision))

  // AccessEpochs. Each reading is a unit that only reads: the opening read and the counter's key, two statements; a
  // third, the layout's key, only where the counter is not there.
  def security(): Long = reading(Epochs.security)
  def indexing(): Long = reading(Epochs.indexing)

  /** Register immutable declarations, without projecting accounts, moving targets, repairing jobs or changing the
    * executable catalogue. Only an already prepared store can register; width provisioning is repeatable DDL. */
  private[clickhouse] def registerProfiles(profiles: List[IndexProfile]): Unit = {
    import ChronicleKinds.*
    def prepared(view: ReadView): Unit = checkLayout(view.get(Layout.name, LayoutKey).getOrElse(
      throw StorageFailure(StorageFailureClass.Fault, Some("unprepared"), new IllegalStateException(Epochs.unprepared))))
    val keys = ChronicleRegistry.keys(profiles)
    reading(prepared)
    run(engine.createTables(profiles.map(_.embedding.dimensions).distinct.map(ChronicleTables.vectors)))
    writing { view =>
      prepared(view)
      val held = keys.grouped(ReadLimits.MaxKeys).flatMap(batch => batch.zip(Reads.all(view, batch).rows)).collect { case (key, Some(row)) => key -> row }.toMap
      ChronicleRegistry.install(view, profiles, held)
    }
  }

  // ArchiveLifecycle.
  /** The tables, by repeatable statements that leave an existing table as it is (several statements, not atomic: what
    * a failed call created stays and the next call uses it); then the first phase, one unit ([[prepare]], [[project]]). This
    * store has no later phase: no earlier release wrote one. A second process that commits between this unit's opening
    * read and its block makes it fail `conflict-with-writer`; nothing of it exists then, and the start made again
    * reads what the other wrote. `report` gets the fill and latest space change once the unit has committed. */
  def start(declaration: ArchiveDeclaration, report: String => Unit): Unit =
    startWith(declaration, report, None)

  /** A start on already prepared physical tables. `confirm` only reads the given view and throws a typed refusal
    * on mismatch. It runs in the deciding writer before any archive changes, and this entrance issues no DDL. */
  private[clickhouse] def startConfirmed(declaration: ArchiveDeclaration, report: String => Unit)(confirm: ReadView => Unit): Unit =
    startWith(declaration, report, Some(confirm))

  /** The declared start's seam (`ClickHouseDeclaredBootstrap`): as [[startConfirmed]], with no DDL, but `decide` is given the
    * deciding writer itself: it fences the observed standing and puts the declared adoption in the very block of the
    * layout, the declaration, the admission facts and the targets. */
  private[clickhouse] def startDeclared(declaration: ArchiveDeclaration, report: String => Unit)(decide: WriteView => Unit): Unit =
    startWith(declaration, report, Some(decide))

  private def startWith(declaration: ArchiveDeclaration, report: String => Unit, confirm: Option[WriteView => Unit]): Unit = {
    if (serving.get().isEmpty) run(engine.laidOut.flatMap { tables =>
      if (tables.control && tables.incarnation) engine.read(view => admitted(view.get(transferKey._1, transferKey._2))).void else IO.unit
    })
    val search = searchUnits
    val tables = (ChronicleTables.all(declaration.profiles.profiles.map(_.embedding.dimensions)) ++ search.toList.flatMap(_.tables)).distinct
    run(if (confirm.isEmpty) engine.createTables(tables) else engine.verifyCollectionTables(tables))
    val (filled, changed) = writing { view =>
      confirm.foreach(_(view))
      val profiles = declaration.profiles
      val prepared = prepare(view, profiles)
      lazy val targets = Users.rest(view, ChronicleKinds.Target, prepared.targets).map(TargetRow.value).toMap
      val declared = declaration.users
      DeclaredDirectoryRule(declared.map(user => user.id -> user.login))
      val directory = chronicle.DeclaredUsers.directoryOf(declared)
      val enabled = declaration.accountsEnabled
      val managed = declaration.tokens.map(token => ManagedToken(token.id.toString, token.owner, token.hash, token.name,
        chronicle.ChronicleAccounts.stored(token.scopes, token.operateJobs))).toVector
      accountUnits.installingAdmission(view, declared.size) { accountView =>
        val writes = new AccountWrites(accountView)
        try {
          ClickHouseAccounts.initialize(accountView)
          ClickHouseAccounts.writing(writes, Clock.systemUTC(), identity, chronicle.ChronicleAccounts.rules,
            writes.effects(() => project(accountView, prepared, targets, profiles.preferred.profile, declared, enabled)))(
            _.install(enabled, directory, directory.users, Some(managed)))
          writes.usable()
        } catch { case failure: AccountFailure => throw DomainError(failure.code, chronicle.PostgresLifecycle.installationRefused) }
      }
      // Capture the ordinary repair inputs before changing any job's state or run. The switch classifies jobs
      // from that same before-image; ordinary supersession must not first turn an unfinished job into Failed.
      val queue = if (prepared.hasQueue) QueueStart.unfinished(view, limits.rowBytes) else Vector.empty
      val retarget = ClickHouseSpaceRetarget.plan(view, profiles.preferred.profile, targets, prepared.latest)
      retarget.install(view)
      QueueStart.start(view, queue.filterNot((job, _) => retarget.jobs(job.id))) -> retarget.latest
    }
    report(ArchiveLifecycle.startFillLine(filled))
    changed.foreach(record => report(record.line))
  }

  private final case class Prepared(users: Vector[Row], logins: Vector[Row], targets: Vector[Row], security: Long, hasQueue: Boolean,
    latest: Option[(Long, chronicle.EmbeddingSpaceChange.Record)])

  /** The start's layout, queue and profile steps, before the account declaration is read.
    *
    * Reads: one statement gives the layout's row, the two counters, the rows of the declaration's profiles and spaces,
    * the latest space change, and the first page of the users, logins, targets and queue. A declaration that cannot
    * be read refuses the unit, which then sends no block.
    *
    * Writes are all in the unit's one block. The archive projection writes only differing rows; the shared installer
    * can also update fingerprints, tokens or sessions. An unchanged state and declaration send no block.
    *
    *  1. The layout. A store without the layout's row is laid out: the row with [[ChronicleKinds.LayoutVersion]] and
    *     both counters at 0. A store of another number is refused, `migration-required`, before any other row is read.
    *  1. The declaration's profiles are registered: a space and a profile that the store does not know are written;
    *     one it knows must be described the same, or the start is refused, `config`.
    *  1. The users. Every user the store knows is disabled, then each declared user is written in the declaration's
    *     order; the block holds each user's last row. A declared login that another user holds at that point, declared
    *     or not, is refused by the store: a storage failure of the class `Fault`. Each user whose login, credential or
    *     `enabled` differs in the end from what the store held advances the security epoch by one; a new user and a
    *     user written as it was advance nothing.
    *  1. An active imperative account is projected enabled only while the imperative plane is on. The shared
    *     installer checks imperative name collisions before this projection step, and reconciles fingerprints,
    *     configured tokens and sessions in the same unit. Each session removed advances the security epoch.
    *  1. Every user without a target gets the declaration's preferred profile at epoch 0.
    *  1. Retarget owners from another embedding space of the same stored annotation identity, then repair the jobs
    *     that the switch did not write ([[QueueStart.start]]). */
  private def prepare(view: WriteView, catalog: IndexProfileCatalog): Prepared = {
    import ChronicleKinds.*
    val profiles = catalog.profiles
    val registry = ChronicleRegistry.keys(profiles)
    val own = Vector(Layout.name -> LayoutKey, Epoch.name -> SecurityKey, Epoch.name -> IndexingKey, FileRoot.name -> ClickHouseFileRows.RootKey)
    val pages = Vector[KeyRange](User.page()(None, Users.PageRows), Login.page()(None, Users.PageRows), Target.page()(None, Users.PageRows),
      JobQ.page()(None, 1), SpaceChangeRow.latest)
    val asked = own ++ registry.take(ReadLimits.MaxKeys - own.size)
    val found = view.getAll(asked, pages)
    val stored = (asked.zip(found.rows) ++ registry.drop(asked.size - own.size).map(key => key -> view.get(key._1, key._2))).collect { case (key, Some(row)) => key -> row }.toMap

    // 1. The layout, before any other row is decoded.
    stored.get(Layout.name -> LayoutKey) match {
      case None =>
        view.put(LayoutRow.row(LayoutVersion))
        List(SecurityKey, IndexingKey).foreach(key => if (!stored.contains(Epoch.name -> key)) view.put(EpochRow.row(key, 0L)))
      case Some(row) => checkLayout(row)
    }
    val root = stored.get(FileRoot.name -> ClickHouseFileRows.RootKey).map(ClickHouseFileRows.root)
    files match {
      case None => if (root.nonEmpty) ClickHouseFileRows.bindingFailure()
      case Some(selection) => selection.start(view, root, unprepared = !stored.contains(Layout.name -> LayoutKey) && !stored.contains(Epoch.name -> SecurityKey) && !stored.contains(Epoch.name -> IndexingKey))
    }
    // The security epoch as the unit holds it: 0 in a store this unit lays out. A laid-out store without it is
    // inconsistent, and no counter is ever started again.
    val security = stored.get(Epoch.name -> SecurityKey).map(EpochRow.value)
      .getOrElse(if (stored.contains(Layout.name -> LayoutKey)) throw DomainError("security-state", Epochs.SecurityUnavailable) else 0L)

    // The registry of profiles.
    ChronicleRegistry.install(view, profiles, stored)

    Prepared(found.ranges(0), found.ranges(1), found.ranges(2), security, found.ranges(3).nonEmpty,
      found.ranges(4).headOption.map(SpaceChangeRow.value))
  }

  /** The projection after the shared installer has ruled out imperative login collisions, and before it changes
    * any fingerprint, session or token. */
  private def project(view: WriteView, prepared: Prepared, targets: Map[String, OwnerTarget], profile: String,
    declaredUsers: List[DeclaredUser], accountsEnabled: Boolean): Unit = {
    import ChronicleKinds.*
    // 4. The users: all disabled, then the declared ones written, over the users as the unit read them.
    val known = Users.rest(view, User, prepared.users).map(UserRow.value).map(user => user.id -> user).toMap
    val users = mutable.Map.from(known.view.mapValues(_.copy(enabled = false)))
    declaredUsers.foreach { (declared: DeclaredUser) =>
      Check(Keys.fits(declared.id) && Keys.fits(declared.login), "config", "a user's id or login is too long for a key of this store")
      if (users.exists((id, user) => id != declared.id && user.login == declared.login))
        throw StorageFailure(StorageFailureClass.Fault, Some("login-held"), new IllegalStateException("a login is held by one user of the store"))
      users(declared.id) = StoredUser(declared.id, declared.login, declared.enabled, declared.admin, declared.credential)
    }
    if (accountsEnabled) ClickHouseAccountLifecycle.activeProjections(view).foreach { active =>
      val knownUser = known.getOrElse(active.id, throw DomainError("internal", "active imperative account without a user row"))
      users(active.id) = knownUser.copy(enabled = true, credential = active.passwordHash)
    }
    val changed = users.valuesIterator.count(user => Users.put(view, known.get(user.id), user))
    // The logins' rows, as the users hold them in the end: a row for each, none for a login nobody holds any more.
    val logins = Users.rest(view, Login, prepared.logins).map(LoginRow.value).toMap
    val held = users.valuesIterator.map(user => user.login -> user.id).toMap
    logins.keysIterator.filterNot(held.contains).foreach(login => view.delete(Login.name, Login.key(login)))
    held.foreach((login, id) => if (!logins.get(login).contains(id)) view.put(LoginRow.row(login -> id)))
    Epochs.secure(view, prepared.security, changed)

    // 6. The targets.
    val preferred = OwnerTarget(profile, 0L)
    users.keysIterator.filterNot(targets.contains).foreach(owner => view.put(TargetRow.row(owner -> preferred)))
  }

  private def checkLayout(row: Row): Unit = {
    val version = ChronicleKinds.LayoutVersion
    if (!LayoutRow.version(row).contains(version)) throw DomainError("migration-required",
      s"this ClickHouse store is of layout ${row.body}, and this release reads and writes layout $version: start the release that wrote it")
  }

  /** One unit over the unfinished jobs: the queue's index, then each job's row. On a store that no start has laid out
    * it is refused, `migration-required`, as the port's renewal is on a store that this release has not prepared. */
  def reseedClaimOrder(): ClaimOrderReseed = writing { view =>
    if (!view.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey).flatMap(LayoutRow.version).contains(ChronicleKinds.LayoutVersion))
      throw DomainError("migration-required", "this ClickHouse store is not laid out for this release; start this release first")
    QueueStart.reseed(view, limits.rowBytes)
  }
  def activeImperativeAccounts(): Int = accountUnits.read(_.accounts.activeImperativeUsers())
  def imperativeAccountsSealedByAnotherKey(keyId: String): Int = reading(ClickHouseAccountLifecycle.imperativeAccountsSealedByAnotherKey(_, keyId))
}

object ClickHouseStorage {
  private[clickhouse] type Submit = [A] => IO[A] => A
  private def on(runtime: IORuntime): Submit = [A] => (work: IO[A]) => work.unsafeRunSync()(using runtime)

  /** The dispatcher borrows the command's runtime. Drain outstanding units before closing the engine. */
  private[clickhouse] def dispatcher: Resource[IO, Submit] = Dispatcher.parallel[IO](await = true).map { bridge =>
    [A] => (work: IO[A]) => bridge.unsafeRunSync(work)
  }
  private[clickhouse] def serving(engine: ClickHouseEngine, config: Config, catalog: IndexProfileCatalog, submit: Submit,
    limits: StorageLimits, files: Option[ClickHouseFilePlacement.Selection]): ClickHouseStorage =
    new ClickHouseStorage(engine, config, catalog, submit, limits, UnitSeam.none, files, Some(() => ()), ClickHousePiecesUpkeep.Settings.production)

  /** Dark construction only. The caller must bind the real Manifest layout before ingest. */
  private[clickhouse] def withHeadWrites(engine: ClickHouseEngine, config: Config, catalog: IndexProfileCatalog, runtime: IORuntime, limits: StorageLimits,
    seam: UnitSeam, files: Option[ClickHouseFilePlacement.Selection], afterHeadWrite: () => Unit): ClickHouseStorage =
    withHeadWrites(engine, config, catalog, runtime, limits, seam, files, afterHeadWrite, ClickHousePiecesUpkeep.Settings.production)

  private[clickhouse] def withHeadWrites(engine: ClickHouseEngine, config: Config, catalog: IndexProfileCatalog, runtime: IORuntime, limits: StorageLimits,
    seam: UnitSeam, files: Option[ClickHouseFilePlacement.Selection], afterHeadWrite: () => Unit,
    upkeep: => ClickHousePiecesUpkeep.Settings): ClickHouseStorage =
    new ClickHouseStorage(engine, config, catalog, on(runtime), limits, seam, files, Some(afterHeadWrite), upkeep)

  /** One slot horizon, or ten production epoch-maintenance intervals. Mutations can rewrite large parts, so do not
    * start a collection on each logical cleanup tick. */
  val collectionInterval: FiniteDuration = ponygirls.clickhouse.CollectionLimits.production.horizon
}
