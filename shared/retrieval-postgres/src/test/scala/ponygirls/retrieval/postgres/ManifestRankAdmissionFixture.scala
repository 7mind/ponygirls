package ponygirls.retrieval.postgres

import java.sql.Connection
import ponygirls.auth.{IndexingPolicy,IndexingPreferenceSql}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field,query}
import ponygirls.retrieval.lexical.{LexicalRule,WordCandidates}

private[postgres] object ManifestRankAdmissionFixture {
  val authority=ManifestAuthority("rank-fixture",None)
  val policy=IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
  val service=PostgresBackend.service
  val header=ManifestDescription(Vector.empty,Set.empty,true,false,None)

  def index(namespace: String,profile: RetrievalProfile,window: Int): PostgresRetrieval =
    PostgresRetrieval.manifest(namespace,Some(profile),window,Some(service -> policy))
  def unit[A](c: Connection,index: PostgresRetrieval)(run: RetrievalUnit => A): A =
    PostgresRetrieval.joint(c,List(index))(j => run(j.view(index)))
  def pieces(first: Int,rows: Vector[(InputChunk,Option[List[Double]])]): StagePart =
    StagePart.Chunks(first,rows.map(_._1),rows.map(_._2))

  def install(u: RetrievalUnit,id: String,version: String,owner: String,description: ManifestDescription,mode: ManifestMode,
    rows: Vector[(InputChunk,Option[List[Double]])],parts: Vector[StagePart],parent: Option[ManifestPin]): ManifestPin = {
    val life=u.incarnation(id) match {
      case Incarnation.Initial => u.createIncarnation(id,Incarnation.Initial)(true)
      case present => present
    }
    val expected=u.manifestHead(id)
    val owners=Set(owner)
    val desc=u.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install(version,expected,owners),version,
      description.copy(attributes=Vector.empty),description.attributes.size))
    if(description.attributes.nonEmpty) u.appendDescription(desc,0,description.attributes)
    val declared=rows.foldLeft(StageProgress.Empty) { case (p,(chunk,vector)) => StageProgress.append(p,chunk,vector) }
    val token=u.beginStage(StageSpec(id,life,version,expected,authority,LexicalRule.id,mode,rows.size,desc,owners,Some(owner),
      parent,declared.digest,None))(Some(authority))
    val appended=parts.foldLeft(StageProgress.Empty)((_,part) => u.stagePart(token,part)(Some(authority)))
    require(appended==declared)
    var page=u.sealStage(token,declared,0)(Some(authority))
    while(!page.sealedVersion) {
      val next=u.sealStage(token,declared,page.checked)(Some(authority))
      require(next.checked>page.checked)
      page=next
    }
    u.installStage(token)(Some(authority))
  }

  def attributes(value: String): Vector[ProjectionAttribute] = Vector(ProjectionAttribute(field,AttributeValue(value)))
  def request(reader: String): RankRequest = RankRequest(query(RetrievalMode.Semantic).withReader(reader).scope,
    RetrievalMode.Semantic,None,Vector.empty,HybridReach.Embedded,WordCandidates.AllMatches,SemanticWindow.Chunks,
    RankRequest.SemanticScan.Completed,SourceOrder.Utf8,2,RankPage.WholeWindow,ReadDeadline.StoreDefault)
  def plan(index: PostgresRetrieval,request: RankRequest,vector: List[Double]): RetrievalPlan = {
    val sql=new RankingSql(Jdbc.key(index.namespace),index.candidatesPerLeg,index.controlsIndexing,
      IndexingPreferenceSql.allowsAllSql(service,policy.defaultEnabled,_),manifest=true)
    val guarded=index.guardedPage(sql.rank(request,index.profile,Some(vector)))
    guarded.copy(sql=guarded.sql+" ORDER BY page.page_order,page.place")
  }
}
