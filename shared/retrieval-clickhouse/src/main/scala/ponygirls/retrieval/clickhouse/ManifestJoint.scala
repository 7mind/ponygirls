package ponygirls.retrieval.clickhouse

import java.time.Instant
import ponygirls.clickhouse.{Columns, Row, StageTooOld, UnitLimits, WriteView}
import ponygirls.retrieval.*

private[clickhouse] final case class ManifestSwitch(puts: Vector[Row], deletes: Vector[(String, String)]) {
  def charged: Vector[Row] = puts ++ deletes.map((kind, key) => Row(kind, key, "", Columns.empty))
}

private[clickhouse] final case class ManifestSwitchBudget(switches: Int, rows: Int, bytes: Long, rowJson: Long)
private[clickhouse] object ManifestSwitchBudget {
  def forUnit(limits: UnitLimits): ManifestSwitchBudget = {
    limits.validate()
    val rows = math.min(ManifestWire.Switches * ManifestWire.SwitchRows, limits.rows - 1)
    val bytes = math.min(rows * ManifestWire.ControlBytes, math.max(0L, limits.bytes - ManifestWire.BlockRowOverhead))
    ManifestSwitchBudget(ManifestWire.Switches, rows, bytes, math.min(ManifestWire.ControlBytes, limits.rowJson.toLong))
  }
}

/** Scope over a caller-owned ClickHouse writing unit. Exit this scope at the exit of that unit. */
final class ManifestJoint private[clickhouse](writing: WriteView) {
  // Admit the largest adapter envelope that fits this unit before accepting any switches. Charge
  // each plan before its first mutation; the engine admits the caller's effects beside ours.
  private var left = ManifestSwitchBudget.forUnit(writing.unitLimits)
  private var refusal = Option.empty[RuntimeException]
  private var open = true
  private def checkOpen(): Unit = require(open, "manifest joint scope has ended")
  private def reserve(plan: ManifestSwitch): Unit = {
    checkOpen()
    val rows = plan.charged
    val bytes = rows.iterator.map(ManifestWire.blockCharge).sum
    ManifestWire.requireRoom(left.switches > 0 && rows.size <= ManifestWire.SwitchRows && rows.size <= left.rows && bytes <= left.bytes &&
      rows.forall(row => ManifestWire.charge(row) <= left.rowJson))
    left = left.copy(switches = left.switches - 1, rows = left.rows - rows.size, bytes = left.bytes - bytes)
  }
  def view(index: ClickHouseRetrieval): RetrievalUnit = {
    checkOpen()
    new ManifestJointView(new RetrievalWrites(index, writing, reserve), () => checkOpen(), e => if (refusal.isEmpty) refusal = Some(e))
  }
  private[clickhouse] def run[A](body: ManifestJoint => A): A = try {
    val value = body(this)
    refusal.foreach(throw _)
    value
  } finally open = false
}

private[clickhouse] final class ManifestJointView(view: RetrievalUnit, checkOpen: () => Unit, refused: RuntimeException => Unit) extends RetrievalUnit {
  private def call[A](work: => A): A = {
    checkOpen()
    // StageTooOld leaves the raw engine unit usable; a caught refusal must still abort this joint switch.
    try work catch { case error: (RetrievalError | StageTooOld) => refused(error); throw error }
  }
  override def layout: RetrievalLayout = view.layout
  override def admissionAccounts(after: Option[String],limit: Int): AdmissionPage[String] = call(view.admissionAccounts(after,limit))
  override def admissionMemberships(after: Option[AdmissionEdge],limit: Int): AdmissionPage[AdmissionEdge] = call(view.admissionMemberships(after,limit))
  override def incarnation(id: String): Incarnation = call(view.incarnation(id))
  override def manifestHead(id: String): Option[ManifestHead] = call(view.manifestHead(id))
  override def stageStatus(token: StageToken): StageStatus = call(view.stageStatus(token))
  override def collectionCheckpoint: Long = call(view.collectionCheckpoint)
  override def collectionBacklog: CollectionBacklog = call {
    // Queue decoding can reject a row without making the engine's unit fail on its own.
    try view.collectionBacklog catch {
      case error: IllegalStateException => refused(error); throw error
    }
  }
  override def manifestRecords(after: Option[String],limit: Int): List[ManifestRecord] = call(view.manifestRecords(after,limit))
  override def manifestPieces(id: String,pin: ManifestPin,first: Int,count: Int): Vector[ManifestPiece] = call(view.manifestPieces(id,pin,first,count))
  def accepted(claim: WorkClaim,first: Int,count: Int): Option[List[List[Double]]] = call(view.accepted(claim,first,count))
  def requireCurrent(claim: WorkClaim): Unit = call(view.requireCurrent(claim))
  def search(query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPage = call(view.search(query,vector))
  def rank(request: RankRequest,vector: Option[List[Double]]): Ranked = call(view.rank(request,vector))
  def members[A](request: MembersRequest,initial: A)(append: (A,MemberRef) => A): A = call(view.members(request,initial)(append))
  def visible(query: RetrievalQuery,id: String): Boolean = call(view.visible(query,id))
  def visible(query: RetrievalQuery,hit: RetrievalHit): Boolean = call(view.visible(query,hit))
  def outstanding(sources: Seq[SourceProjection]): Outstanding = call(view.outstanding(sources))
  def values(query: ValuesQuery): List[ValueCount] = call(view.values(query))
  def facets(query: FacetsQuery): List[FacetValueCount] = call(view.facets(query))
  def createIncarnation(id: String,expected: Incarnation)(authorized: => Boolean): Incarnation = call(view.createIncarnation(id,expected)(authorized))
  def beginStage(spec: StageSpec)(authority: => Option[ManifestAuthority]): StageToken = call(view.beginStage(spec)(authority))
  def stagePart(token: StageToken,part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress = call(view.stagePart(token,part)(authority))
  def sealStage(token: StageToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority]): SealProgress =
    call(view.sealStage(token,expected,checked)(authority))
  def installStage(token: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin = call(view.installStage(token)(authority))
  override def beginRestore(spec: RestoreSpec)(authority: => Option[ManifestAuthority], proof: HeldProof): RestoreToken =
    call(view.beginRestore(spec)(authority, proof))
  override def restorePart(token: RestoreToken, part: RestorePart)(authority: => Option[ManifestAuthority], proof: HeldProof): StageProgress =
    call(view.restorePart(token, part)(authority, proof))
  override def sealRestore(token: RestoreToken, expected: StageProgress, checked: Int)(authority: => Option[ManifestAuthority], proof: HeldProof): SealProgress =
    call(view.sealRestore(token, expected, checked)(authority, proof))
  override def restore(token: RestoreToken)(authority: => Option[ManifestAuthority], proof: HeldProof): ManifestPin =
    call(view.restore(token)(authority, proof))
  override def publishedVectors(id: String, pin: ManifestPin, first: Int, count: Int, deadline: ReadDeadline)(proof: HeldProof): PublishedVectors =
    call(view.publishedVectors(id, pin, first, count, deadline)(proof))
  def describeManifest(id: String,expected: ManifestHead,description: ManifestDescription): Unit = call(view.describeManifest(id,expected,description))
  def beginDescription(spec: DescriptionSpec): DescriptionToken = call(view.beginDescription(spec))
  def appendDescription(token: DescriptionToken,first: Int,pairs: Vector[ProjectionAttribute]): Int = call(view.appendDescription(token,first,pairs))
  def applyDescription(token: DescriptionToken): ManifestHead = call(view.applyDescription(token))
  def abandonDescription(token: DescriptionToken): Unit = call(view.abandonDescription(token))
  def abandonStage(token: StageToken): Unit = call(view.abandonStage(token))
  def collectManifest(cursor: Long): ManifestCollection = call(view.collectManifest(cursor))
  def purgeManifest(id: String,expected: Incarnation): Unit = call(view.purgeManifest(id,expected))
  def put(source: SourceProjection): Unit = call(view.put(source))
  def putAll(sources: Seq[SourceProjection]): Unit = call(view.putAll(sources))
  def describe(id: String,version: String,attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds]): Unit =
    call(view.describe(id,version,attributes,audience,eligible,archived,expiresAt))
  def setAdmissionEnabled(account: String,enabled: Boolean): Unit = call(view.setAdmissionEnabled(account,enabled))
  def setAdmissionMembership(account: String,group: String,member: Boolean): Unit = call(view.setAdmissionMembership(account,group,member))
  def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = call(view.backfillPublishedOwners(id)(ownersForVersion))
  def remove(id: String): Unit = call(view.remove(id))
  def purge(id: String): Unit = call(view.purge(id))
  def purgeAll(ids: Seq[String]): Unit = call(view.purgeAll(ids))
  def claim(seconds: Int,now: Instant): Option[WorkClaim] = call(view.claim(seconds,now))
  def renew(claim: WorkClaim,seconds: Int): Unit = call(view.renew(claim,seconds))
  def accept(claim: WorkClaim,first: Int,vectors: List[List[Double]]): Unit = call(view.accept(claim,first,vectors))
  def publish(claim: WorkClaim): String = call(view.publish(claim))
  def fail(claim: WorkClaim,now: Instant): Option[Instant] = call(view.fail(claim,now))
}
