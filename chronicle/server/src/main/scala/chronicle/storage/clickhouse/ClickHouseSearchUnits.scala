package chronicle.storage.clickhouse

import chronicle.{AccountReading, AccountUnit, Check, IndexProfile, SearchPolicy, SearchUnits, SearchUnitsViews, SessionProjection}
import ponygirls.auth.IndexingService
import ponygirls.auth.clickhouse.IndexingPreferenceLayout
import ponygirls.clickhouse.{Found, KeyRange, ReadView, Record, Row, SnapshotQuery, Stage, StagedRow, StagedTable, UnitLimits, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.{ClickHouseRetrieval, PreferenceRows}

/** Dark binding: construction neither prepares the store nor selects a search door. Units built for a walk
  * (`ClickHouseSearchUnits.witnessed`) compare the occurrence that the walk's caller witnessed with the one the
  * snapshot or writer of every callback holds, before the callback runs; the others have no occurrence to keep. */
private[clickhouse] final class ClickHouseSearchUnits(storage: ClickHouseStorage, deployed: IndexProfile, beforeFence: () => Unit,
    afterRestoreMutation: (String, String) => Unit, kept: Option[ClickHouseHeldReading.Witness]) extends SearchUnits {
  import ClickHouseSearchUnits.ArchiveWrite

  def this(storage: ClickHouseStorage, deployed: IndexProfile, beforeFence: () => Unit, afterRestoreMutation: (String, String) => Unit) =
    this(storage, deployed, beforeFence, afterRestoreMutation, None)
  def this(storage: ClickHouseStorage, deployed: IndexProfile, beforeFence: () => Unit) = this(storage, deployed, beforeFence, (_, _) => ())
  def this(storage: ClickHouseStorage, deployed: IndexProfile) = this(storage, deployed, () => ())

  private val preferences = Some(PreferenceRows(IndexingPreferenceLayout.Kind, IndexingPreferenceLayout.prefix(IndexingService.Chronicle),
    IndexingPreferenceLayout.key, IndexingPreferenceLayout.Enabled, IndexingPreferenceLayout.Epoch, storage.indexingPolicy.defaultEnabled))
  val publicationProfile = SearchUnits.profile(deployed)
  private val pieces = new ClickHouseRetrieval(SessionProjection.piecesNamespace, Some(publicationProfile), SearchPolicy.candidatesPerLeg, preferences, RetrievalLayout.Manifest)
  private val heads = new ClickHouseRetrieval(SessionProjection.headsNamespace, None, SearchPolicy.candidatesPerLeg, preferences, RetrievalLayout.Manifest)

  /** The walk's comparison on a view it owns (a decision made outside a callback of these units). */
  def confirm(view: ReadView): Unit = kept.foreach(ClickHouseHeldReading.confirm(storage, view, _))

  def tables: List[StagedTable] = (pieces.tables ++ heads.tables).distinct

  /** Bind or validate both lexical markers in an already opened writer. Manifest has no Direct queue to migrate. */
  def initialize(view: WriteView): Unit = List(pieces, heads).foreach { index =>
    Check(index.migrate(view, None).isEmpty, "config", "Manifest binding unexpectedly needs another page")
  }

  def read[A](work: (AccountReading, RetrievalReads, RetrievalReads) => A): A =
    readJoined((_, account, pieces, heads) => work(account, pieces, heads))

  def readJoined[A](work: (ReadView, AccountReading, RetrievalReads, RetrievalReads) => A): A = {
    val (answer, observed) = readSnapshot { (view, account, pieces, heads) =>
      val observed = Epochs.indexing(view)
      (work(view, account, pieces, heads), observed)
    }
    beforeFence()
    storage.requireIndexing(observed)
    answer
  }

  /** For materialized maintenance observations, not reader-authorized delivery or write authority. */
  def readSnapshot[A](work: (ReadView, AccountReading, RetrievalReads, RetrievalReads) => A): A = storage.reading { raw =>
    confirm(raw)
    SearchUnitsViews.scoped { scope =>
      borrowed { check =>
        val view = new BorrowedRead({ check(); raw })
        storage.accountUnits.joinReading(view) { account =>
          val pieceIndex = pieces.reads(view)
          val headIndex = heads.reads(view)
          work(view, scope.readAccount(account), new BoundReads(scope.reads(pieceIndex), pieceIndex, check),
            new BoundReads(scope.reads(headIndex), headIndex, check))
        }
      }
    }
  }

  def write[A](work: (AccountUnit, RetrievalUnit, RetrievalUnit) => A): A =
    writeJoined((_, account, pieces, heads) => work(account, pieces, heads))

  /** The caller makes its final authority check before returning. No refusal is caught on the way out to commit. */
  def writeJoined[A](work: (ArchiveWrite, AccountUnit, RetrievalUnit, RetrievalUnit) => A): A = storage.writing(writeOn(_, pagedHeads = false)(work))

  /** Both namespace views of the caller's block; they share one Manifest switch budget. */
  def writeIndexesOn[A](raw: WriteView)(work: (RetrievalUnit, RetrievalUnit) => A): A =
    writeOn(raw, pagedHeads = false)((_, _, pieces, heads) => work(pieces, heads))

  /** A borrow inside the caller's naming unit, not a second engine writer. */
  def writeHeadsOn[A](raw: WriteView)(work: RetrievalUnit => A): A =
    writeOn(raw, pagedHeads = true)((_, _, _, heads) => work(heads))

  /** A borrow inside the caller's naming unit of the journal's view and the pieces index, never a second engine writer. */
  def writeJoinedOn[A](raw: WriteView)(work: (ArchiveWrite, RetrievalUnit) => A): A =
    writeOn(raw, pagedHeads = false)((archive, _, pieces, _) => work(archive, pieces))

  private def writeOn[A](raw: WriteView, pagedHeads: Boolean)(work: (ArchiveWrite, AccountUnit, RetrievalUnit, RetrievalUnit) => A): A = {
    confirm(raw)
    ClickHouseRetrieval.joint(raw) { joint =>
      SearchUnitsViews.scoped { scope =>
        borrowed { check =>
          def index(backend: ClickHouseRetrieval): RetrievalUnit = {
            val unit = joint.view(backend)
            val scoped = scope.writes(unit, storage.accountUnits.afterAdmissionMutation(backend.namespace, _))
            new BoundWrites(scoped, unit, check, scope, backend.namespace, pagedHeads && backend == heads)
          }
          val pieceIndex = index(pieces)
          val headIndex = index(heads)
          storage.accountUnits.joiningOn(raw, pieceIndex, headIndex) { (archive, account) =>
            work(new BorrowedWrite({ check(); archive }), scope.writeAccount(account), pieceIndex, headIndex)
          }
        }
      }
    }
  }

  /** A fact batch borrows both namespaces without exposing any Manifest switch or opening another writer. */
  def admissionOn(raw: WriteView, facts: ClickHouseSearchAdmission.Batch): Unit = ClickHouseRetrieval.joint(raw) { joint =>
    SearchUnitsViews.scoped { scope =>
      def index(backend: ClickHouseRetrieval): RetrievalUnit =
        scope.writes(joint.view(backend), storage.accountUnits.afterAdmissionMutation(backend.namespace, _))
      facts.write(index(pieces), index(heads))
    }
  }

  // SearchUnitsViews protects the neutral views; the native callback views need the same lifetime and thread guard.
  private def borrowed[A](work: (() => Unit) => A): A = {
    val thread = Thread.currentThread()
    var open = true
    try work(() => {
      if (Thread.currentThread() != thread || !open) throw new IllegalStateException("ClickHouse search view used outside its callback")
    }) finally open = false
  }

  private class BorrowedRead(view: => ReadView) extends ReadView {
    def head: Long = view.head
    def stamp: Long = view.stamp
    def maxAnswerBytes: Long = view.maxAnswerBytes
    def get(kind: String, key: String): Option[Row] = view.get(kind, key)
    def range(range: KeyRange): Vector[Row] = view.range(range)
    override def hasAnyKind(kinds: Set[String]): Boolean = view.hasAnyKind(kinds)
    def getAll(keys: Seq[(String, String)], ranges: Seq[KeyRange]): Found = view.getAll(keys, ranges)
    def staged(table: StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[StagedRow] =
      view.staged(table, namespace, source, stage, from, limit)
    def select[A](query: SnapshotQuery)(decode: Record => A): Vector[A] = view.select(query)(decode)
  }
  private final class BorrowedWrite(view: => AccountWrites) extends BorrowedRead(view) with ArchiveWrite {
    def unitLimits: UnitLimits = view.unitLimits
    def put(row: Row): Unit = view.put(row)
    def delete(kind: String, key: String): Unit = view.delete(kind, key)
    def relyOnLease(until: Long): Unit = view.relyOnLease(until)
    def record(stage: Stage): String = view.record(stage)
    def attempt[A](work: => A): A = view.attempt(work)
    def required[A](work: => A): A = view.required(work)
  }

  // SearchUnitsViews covers the neutral seam; the additional port methods must not fall through to defaults.
  private class BoundReads(guarded: RetrievalReads, unit: RetrievalReads, check: () => Unit) extends RetrievalReads {
    export guarded.{accepted, requireCurrent, search, rank, members, visible, outstanding, values, facets}
    override def layout: RetrievalLayout = guarded.layout
    override def admissionAccounts(after: Option[String], limit: Int): AdmissionPage[String] = guarded.admissionAccounts(after, limit)
    override def admissionMemberships(after: Option[AdmissionEdge], limit: Int): AdmissionPage[AdmissionEdge] = guarded.admissionMemberships(after, limit)
    override def incarnation(id: String): Incarnation = guarded.incarnation(id)
    override def manifestHead(id: String): Option[ManifestHead] = guarded.manifestHead(id)
    override def stageStatus(token: StageToken): StageStatus = guarded.stageStatus(token)
    override def collectionCheckpoint: Long = guarded.collectionCheckpoint
    override def manifestRecords(after: Option[String], limit: Int): List[ManifestRecord] = guarded.manifestRecords(after, limit)
    override def manifestPieces(id: String, pin: ManifestPin, first: Int, count: Int): Vector[ManifestPiece] = guarded.manifestPieces(id, pin, first, count)
    protected def additional[A](call: => A): A = { check(); call }
    override def collectionBacklog: CollectionBacklog = additional(unit.collectionBacklog)
    override def publishedVectors(id: String, pin: ManifestPin, first: Int, count: Int, deadline: ReadDeadline)(proof: HeldProof): PublishedVectors =
      additional(unit.publishedVectors(id, pin, first, count, deadline)(proof))
  }

  private final class BoundWrites(guarded: RetrievalUnit, joint: RetrievalUnit, check: () => Unit, scope: SearchUnitsViews.Scope,
      namespace: String, pagedDescription: Boolean)
      extends BoundReads(guarded, joint, check) with RetrievalUnit {
    export guarded.{createIncarnation, beginStage, stagePart, sealStage, installStage, describeManifest, beginDescription,
      applyDescription, abandonDescription, abandonStage, collectManifest, purgeManifest, put, putAll, describe, setAdmissionEnabled,
      setAdmissionMembership, backfillPublishedOwners, remove, purge, purgeAll, claim, renew, accept, publish, fail}
    def appendDescription(token: DescriptionToken, first: Int, pairs: Vector[ProjectionAttribute]): Int =
      if (pagedDescription) scope.mutate(ClickHouseHeadWrite.appendDescription(guarded, token, first, pairs))
      else guarded.appendDescription(token, first, pairs)
    override protected def additional[A](call: => A): A = scope.mutate(call)
    private def restoreMutation[A](operation: String)(write: => A): A = additional {
      val answer = write
      afterRestoreMutation(namespace, operation)
      answer
    }
    override def beginRestore(spec: RestoreSpec)(authority: => Option[ManifestAuthority], proof: HeldProof): RestoreToken =
      restoreMutation("beginRestore")(joint.beginRestore(spec)(authority, proof))
    override def restorePart(token: RestoreToken, part: RestorePart)(authority: => Option[ManifestAuthority], proof: HeldProof): StageProgress =
      restoreMutation("restorePart")(joint.restorePart(token, part)(authority, proof))
    override def sealRestore(token: RestoreToken, expected: StageProgress, checked: Int)(authority: => Option[ManifestAuthority], proof: HeldProof): SealProgress =
      restoreMutation("sealRestore")(joint.sealRestore(token, expected, checked)(authority, proof))
    override def restore(token: RestoreToken)(authority: => Option[ManifestAuthority], proof: HeldProof): ManifestPin =
      restoreMutation("restore")(joint.restore(token)(authority, proof))
  }
}

private[clickhouse] object ClickHouseSearchUnits {
  /** Units that keep the caller's witnessed occurrence: the walk's, and no other binding's. */
  def witnessed(storage: ClickHouseStorage, deployed: IndexProfile, kept: ClickHouseHeldReading.Witness): ClickHouseSearchUnits =
    new ClickHouseSearchUnits(storage, deployed, () => (), (_, _) => (), Some(kept))

  /** The control side of the writer. It can name an existing stage, but cannot open one or export the account fuse. */
  sealed trait ArchiveWrite extends ReadView {
    def unitLimits: UnitLimits
    def put(row: Row): Unit
    def delete(kind: String, key: String): Unit
    def relyOnLease(until: Long): Unit
    def record(stage: Stage): String
    def attempt[A](work: => A): A
    def required[A](work: => A): A
  }
}
