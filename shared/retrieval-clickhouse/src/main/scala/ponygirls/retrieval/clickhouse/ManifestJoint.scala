package ponygirls.retrieval.clickhouse

import java.time.Instant
import ponygirls.clickhouse.{UnitLimits, WriteView}
import ponygirls.retrieval.*

/** Scope over a caller-owned ClickHouse writing unit. Exit this scope at the exit of that unit. */
final class ManifestJoint private[clickhouse](writing: WriteView) {
  // Reserve the entire adapter envelope before the body's first write. The engine admits the caller's
  // changes together with these rows, including any tighter engine configuration.
  ManifestWire.requireRoom(ManifestWire.Switches.toLong * ManifestWire.SwitchRows + 1L <= UnitLimits.MaxRows &&
    ManifestWire.Switches.toLong * ManifestWire.SwitchRows * ManifestWire.ControlBytes < UnitLimits.MaxBytes)
  private var refusal = Option.empty[RetrievalError]
  private var left = ManifestWire.Switches
  private var open = true
  private def checkOpen(): Unit = require(open, "manifest joint scope has ended")
  private def reserve(): Unit = {
    checkOpen()
    ManifestWire.requireRoom(left > 0)
    left -= 1
  }
  def view(index: ClickHouseRetrieval): RetrievalUnit = {
    checkOpen()
    new ManifestJointView(new RetrievalWrites(index, writing, () => reserve()), () => checkOpen(), e => if (refusal.isEmpty) refusal = Some(e))
  }
  private[clickhouse] def run[A](body: ManifestJoint => A): A = try {
    val value = body(this)
    refusal.foreach(throw _)
    value
  } finally open = false
}

private[clickhouse] final class ManifestJointView(view: RetrievalUnit, checkOpen: () => Unit, refused: RetrievalError => Unit) extends RetrievalUnit {
  private def call[A](work: => A): A = {
    checkOpen()
    try work catch { case error: RetrievalError => refused(error); throw error }
  }
  override def layout: RetrievalLayout = view.layout
  override def incarnation(id: String): Incarnation = call(view.incarnation(id))
  override def manifestHead(id: String): Option[ManifestHead] = call(view.manifestHead(id))
  override def stageStatus(token: StageToken): StageStatus = call(view.stageStatus(token))
  override def collectionCheckpoint: Long = call(view.collectionCheckpoint)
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
