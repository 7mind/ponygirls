package chronicle

import java.time.Instant
import ponygirls.retrieval.*
import scala.util.control.NonFatal

/** Do not let retained views observe memory outside the archive lock or use a returned JDBC connection.
  * A read view is not a castable write view (MemoryRetrieval.Joint.view is writable). */
private[chronicle] object SearchUnitsViews {
  def scoped[A](work: Scope => A): A = {
    val scope=new Scope
    try {
      val answer=work(scope)
      scope.checkRefusal()
      answer
    } finally scope.end()
  }
  final class Scope private[SearchUnitsViews] () {
    private val thread=Thread.currentThread()
    private var open=true
    private var refusal=Option.empty[Throwable]
    private[SearchUnitsViews] def end(): Unit = open=false
    private[SearchUnitsViews] def checkRefusal(): Unit = refusal.foreach(throw _)
    private def check(): Unit = {
      if(Thread.currentThread()!=thread || !open) throw new IllegalStateException("search unit view used outside its callback")
      checkRefusal()
    }
    // The adapter cannot see a refusal raised after its view returned. Check this guard at the
    // enclosing joint callback's exit, so a caught refusal cannot commit a partial logical write.
    def mutate[A](work: => A): A = {
      check()
      try work catch { case NonFatal(failure) =>
        if(refusal.isEmpty) refusal=Some(failure)
        throw failure
      }
    }
    private def checked[A](view: A): A = { check(); view }
    private val accounts=new SearchUnitsAccountViews(() => check())
    def readAccount(view: AccountReading): AccountReading = accounts.read(view)
    def writeAccount(view: AccountUnit): AccountUnit = accounts.write(view)
    def reads(view: RetrievalReads): RetrievalReads = new Reading(checked(view))
    def writes(view: RetrievalUnit,afterMutation: String => Unit): RetrievalUnit = new Writing(checked(view),this,afterMutation)
  }

  private class Reading(view: => RetrievalReads) extends RetrievalReads {
    override def layout: RetrievalLayout = view.layout
    override def admissionAccounts(after: Option[String],limit: Int): AdmissionPage[String] = view.admissionAccounts(after,limit)
    override def admissionMemberships(after: Option[AdmissionEdge],limit: Int): AdmissionPage[AdmissionEdge] = view.admissionMemberships(after,limit)
    override def incarnation(id: String): Incarnation = view.incarnation(id)
    override def manifestHead(id: String): Option[ManifestHead] = view.manifestHead(id)
    override def stageStatus(token: StageToken): StageStatus = view.stageStatus(token)
    override def collectionCheckpoint: Long = view.collectionCheckpoint
    override def manifestRecords(after: Option[String],limit: Int): List[ManifestRecord] = view.manifestRecords(after,limit)
    override def manifestPieces(id: String,pin: ManifestPin,first: Int,count: Int): Vector[ManifestPiece] = view.manifestPieces(id,pin,first,count)
    override def publishedVectors(id: String,pin: ManifestPin,first: Int,count: Int,deadline: ReadDeadline)(proof: HeldProof): PublishedVectors =
      view.publishedVectors(id,pin,first,count,deadline)(proof)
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
  private final class Writing(unit: => RetrievalUnit,scope: Scope,afterMutation: String => Unit) extends Reading(unit) with RetrievalUnit {
    // Observe successful calls, including idempotent no-ops, before the owning unit can commit.
    private def mutation[A](name: String)(write: => A): A = scope.mutate {
      val answer=write
      afterMutation(name)
      answer
    }
    def createIncarnation(id: String,expected: Incarnation)(authorized: => Boolean): Incarnation =
      mutation("createIncarnation")(unit.createIncarnation(id,expected)(authorized))
    def beginStage(spec: StageSpec)(authority: => Option[ManifestAuthority]): StageToken =
      mutation("beginStage")(unit.beginStage(spec)(authority))
    def stagePart(token: StageToken,part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress =
      mutation("stagePart")(unit.stagePart(token,part)(authority))
    def sealStage(token: StageToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority]): SealProgress =
      mutation("sealStage")(unit.sealStage(token,expected,checked)(authority))
    def installStage(token: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin =
      mutation("installStage")(unit.installStage(token)(authority))
    override def beginRestore(spec: RestoreSpec)(authority: => Option[ManifestAuthority],proof: HeldProof): RestoreToken =
      mutation("beginRestore")(unit.beginRestore(spec)(authority,proof))
    override def restorePart(token: RestoreToken,part: RestorePart)(authority: => Option[ManifestAuthority],proof: HeldProof): StageProgress =
      mutation("restorePart")(unit.restorePart(token,part)(authority,proof))
    override def sealRestore(token: RestoreToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority],proof: HeldProof): SealProgress =
      mutation("sealRestore")(unit.sealRestore(token,expected,checked)(authority,proof))
    override def restore(token: RestoreToken)(authority: => Option[ManifestAuthority],proof: HeldProof): ManifestPin =
      mutation("restore")(unit.restore(token)(authority,proof))
    def describeManifest(id: String,expected: ManifestHead,description: ManifestDescription): Unit =
      mutation("describeManifest")(unit.describeManifest(id,expected,description))
    def beginDescription(spec: DescriptionSpec): DescriptionToken =
      mutation("beginDescription")(unit.beginDescription(spec))
    def appendDescription(token: DescriptionToken,first: Int,pairs: Vector[ProjectionAttribute]): Int =
      mutation("appendDescription")(unit.appendDescription(token,first,pairs))
    def applyDescription(token: DescriptionToken): ManifestHead =
      mutation("applyDescription")(unit.applyDescription(token))
    def abandonDescription(token: DescriptionToken): Unit =
      mutation("abandonDescription")(unit.abandonDescription(token))
    def abandonStage(token: StageToken): Unit =
      mutation("abandonStage")(unit.abandonStage(token))
    def collectManifest(cursor: Long): ManifestCollection =
      mutation("collectManifest")(unit.collectManifest(cursor))
    def purgeManifest(id: String,expected: Incarnation): Unit =
      mutation("purgeManifest")(unit.purgeManifest(id,expected))
    def put(source: SourceProjection): Unit =
      mutation("put")(unit.put(source))
    def putAll(sources: Seq[SourceProjection]): Unit =
      mutation("putAll")(unit.putAll(sources))
    def describe(id: String,expectedVersion: String,attributes: Vector[ProjectionAttribute],audience: Set[String],eligible: Boolean,archived: Boolean,expiresAt: Option[EpochSeconds]): Unit =
      mutation("describe")(unit.describe(id,expectedVersion,attributes,audience,eligible,archived,expiresAt))
    def setAdmissionEnabled(account: String,enabled: Boolean): Unit =
      mutation("setAdmissionEnabled")(unit.setAdmissionEnabled(account,enabled))
    def setAdmissionMembership(account: String,group: String,member: Boolean): Unit =
      mutation("setAdmissionMembership")(unit.setAdmissionMembership(account,group,member))
    def backfillPublishedOwners(id: String)(ownersForVersion: String => Set[String]): Unit =
      mutation("backfillPublishedOwners")(unit.backfillPublishedOwners(id)(ownersForVersion))
    def remove(id: String): Unit =
      mutation("remove")(unit.remove(id))
    def purge(id: String): Unit =
      mutation("purge")(unit.purge(id))
    def purgeAll(ids: Seq[String]): Unit =
      mutation("purgeAll")(unit.purgeAll(ids))
    def claim(leaseSeconds: Int,now: Instant): Option[WorkClaim] =
      mutation("claim")(unit.claim(leaseSeconds,now))
    def renew(claim: WorkClaim,leaseSeconds: Int): Unit =
      mutation("renew")(unit.renew(claim,leaseSeconds))
    def accept(claim: WorkClaim,first: Int,vectors: List[List[Double]]): Unit =
      mutation("accept")(unit.accept(claim,first,vectors))
    def publish(claim: WorkClaim): String =
      mutation("publish")(unit.publish(claim))
    def fail(claim: WorkClaim,now: Instant): Option[Instant] =
      mutation("fail")(unit.fail(claim,now))
  }
}
