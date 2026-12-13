package ponygirls.retrieval.mongodb

import ponygirls.retrieval.*

private[mongodb] trait DirectManifest extends RetrievalUnit {
  private def wrongLayout: Nothing = throw RetrievalError("config", "operation requires Manifest retrieval layout")
  def createIncarnation(id: String,expected: Incarnation)(authorized: => Boolean): Incarnation = wrongLayout
  def beginStage(spec: StageSpec)(authority: => Option[ManifestAuthority]): StageToken = wrongLayout
  def stagePart(token: StageToken,part: StagePart)(authority: => Option[ManifestAuthority]): StageProgress = wrongLayout
  def sealStage(token: StageToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority]): SealProgress = wrongLayout
  def installStage(token: StageToken)(authority: => Option[ManifestAuthority]): ManifestPin = wrongLayout
  override def beginRestore(spec: RestoreSpec)(authority: => Option[ManifestAuthority],proof: HeldProof): RestoreToken = wrongLayout
  override def restorePart(token: RestoreToken,part: RestorePart)(authority: => Option[ManifestAuthority],proof: HeldProof): StageProgress = wrongLayout
  override def sealRestore(token: RestoreToken,expected: StageProgress,checked: Int)(authority: => Option[ManifestAuthority],proof: HeldProof): SealProgress = wrongLayout
  override def restore(token: RestoreToken)(authority: => Option[ManifestAuthority],proof: HeldProof): ManifestPin = wrongLayout
  def describeManifest(id: String,expected: ManifestHead,description: ManifestDescription): Unit = wrongLayout
  def beginDescription(spec: DescriptionSpec): DescriptionToken = wrongLayout
  def appendDescription(token: DescriptionToken,first: Int,pairs: Vector[ProjectionAttribute]): Int = wrongLayout
  def applyDescription(token: DescriptionToken): ManifestHead = wrongLayout
  def abandonDescription(token: DescriptionToken): Unit = wrongLayout
  def abandonStage(token: StageToken): Unit = wrongLayout
  def collectManifest(cursor: Long): ManifestCollection = wrongLayout
  def purgeManifest(id: String,expected: Incarnation): Unit = wrongLayout
}
