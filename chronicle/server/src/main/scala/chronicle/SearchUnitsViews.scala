package chronicle

import java.time.Instant
import ponygirls.retrieval.*

/** Do not let retained views observe memory outside the archive lock or use a returned JDBC connection.
  * A read view is not a castable write view (MemoryRetrieval.Joint.view is writable). */
private[chronicle] object SearchUnitsViews {
  def scoped[A](work: Scope => A): A = {
    val scope=new Scope
    try work(scope) finally scope.end()
  }
  final class Scope private[SearchUnitsViews] () {
    private val thread=Thread.currentThread()
    private var open=true
    private[SearchUnitsViews] def end(): Unit = open=false
    private def check(): Unit =
      if(Thread.currentThread()!=thread || !open) throw new IllegalStateException("search unit view used outside its callback")
    private def checked[A](view: A): A = { check(); view }
    private val accounts=new SearchUnitsAccountViews(() => check())
    def readAccount(view: AccountReading): AccountReading = accounts.read(view)
    def writeAccount(view: AccountUnit): AccountUnit = accounts.write(view)
    def reads(view: RetrievalReads): RetrievalReads = new Reading(checked(view))
    def writes(view: RetrievalUnit): RetrievalUnit = new Writing(checked(view))
  }

  private class Reading(view: => RetrievalReads) extends RetrievalReads {
    override def layout: RetrievalLayout = view.layout
    override def incarnation(id: String): Incarnation = view.incarnation(id)
    override def manifestHead(id: String): Option[ManifestHead] = view.manifestHead(id)
    override def stageStatus(token: StageToken): StageStatus = view.stageStatus(token)
    override def collectionCheckpoint: Long = view.collectionCheckpoint
    override def manifestRecords(after: Option[String],limit: Int): List[ManifestRecord] = view.manifestRecords(after,limit)
    override def manifestPieces(id: String,pin: ManifestPin,first: Int,count: Int): Vector[ManifestPiece] = view.manifestPieces(id,pin,first,count)
    def accepted(claim: WorkClaim,firstOrdinal: Int,count: Int): Option[List[List[Double]]] = view.accepted(claim,firstOrdinal,count)
    def requireCurrent(claim: WorkClaim): Unit = view.requireCurrent(claim)
    def search(query: RetrievalQuery,vector: Option[List[Double]]): RetrievalPage = view.search(query,vector)
    def rank(request: RankRequest,vector: Option[List[Double]]): ponygirls.retrieval.Ranked = view.rank(request,vector)
    def members[A](request: MembersRequest,initial: A)(append: (A,MemberRef) => A): A = view.members(request,initial)(append)
    def visible(query: RetrievalQuery,id: String): Boolean = view.visible(query,id)
    def visible(query: RetrievalQuery,hit: RetrievalHit): Boolean = view.visible(query,hit)
    def outstanding(sources: Seq[SourceProjection]): Outstanding = view.outstanding(sources)
    def values(query: ValuesQuery): List[ValueCount] = view.values(query)
    def facets(query: FacetsQuery): List[FacetValueCount] = view.facets(query)
  }
  private final class Writing(unit: => RetrievalUnit) extends Reading(unit) with RetrievalUnit {
    def createIncarnation(id: String,expected: Incarnation)(authorized: => Boolean): Incarnation = unit.createIncarnation(id,expected)(authorized)
    def beginStage(spec: StageSpec)(authority: => Option[ManifestAuthority]): StageToken = unit.beginStage(spec)(authority)
    def stagePart(token: StageToken,part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress = unit.stagePart(token,part)(authority)
    def sealStage(token: StageToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority]): SealProgress = unit.sealStage(token,expected,checked)(authority)
    def installStage(token: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin = unit.installStage(token)(authority)
    def describeManifest(id: String,expected: ManifestHead,description: ManifestDescription): Unit = unit.describeManifest(id,expected,description)
    def beginDescription(spec: DescriptionSpec): DescriptionToken = unit.beginDescription(spec)
    def appendDescription(token: DescriptionToken,first: Int,pairs: Vector[ProjectionAttribute]): Int = unit.appendDescription(token,first,pairs)
    def applyDescription(token: DescriptionToken): ManifestHead = unit.applyDescription(token)
    def abandonDescription(token: DescriptionToken): Unit = unit.abandonDescription(token)
    def abandonStage(token: StageToken): Unit = unit.abandonStage(token)
    def collectManifest(cursor: Long): ManifestCollection = unit.collectManifest(cursor)
    def purgeManifest(id: String,expected: Incarnation): Unit = unit.purgeManifest(id,expected)
    def put(source: SourceProjection): Unit = unit.put(source)
    def putAll(sources: Seq[SourceProjection]): Unit = unit.putAll(sources)
    def describe(id: String,expectedVersion: String,attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds]): Unit =
      unit.describe(id,expectedVersion,attributes,audience,eligible,archived,expiresAt)
    def setAdmissionEnabled(account: String,enabled: Boolean): Unit = unit.setAdmissionEnabled(account,enabled)
    def setAdmissionMembership(account: String,group: String,member: Boolean): Unit = unit.setAdmissionMembership(account,group,member)
    def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit = unit.backfillPublishedOwners(id)(ownersForVersion)
    def remove(id: String): Unit = unit.remove(id)
    def purge(id: String): Unit = unit.purge(id)
    def purgeAll(ids: Seq[String]): Unit = unit.purgeAll(ids)
    def claim(leaseSeconds: Int,now: Instant): Option[WorkClaim] = unit.claim(leaseSeconds,now)
    def renew(claim: WorkClaim,leaseSeconds: Int): Unit = unit.renew(claim,leaseSeconds)
    def accept(claim: WorkClaim,first: Int,vectors: List[List[Double]]): Unit = unit.accept(claim,first,vectors)
    def publish(claim: WorkClaim): String = unit.publish(claim)
    def fail(claim: WorkClaim,now: Instant): Option[Instant] = unit.fail(claim,now)
  }
}
