package ponygirls.retrieval.postgres

import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.retrieval.lexical.LexicalRule

class ManifestProtocolTest extends munit.FunSuite {
  import ControlledFixtures.{provenance,query}
  private val id="source"
  private val authority=ManifestAuthority("writer",None)
  private def fresh(): PostgresRetrieval = {
    val index=PostgresRetrieval.manifest("manifest-"+UUID.randomUUID(),None,CandidatePolicy.candidatesPerLeg,None)
    PostgresBackend.tx(index.initialize)
    index
  }
  private def unit[A](index: PostgresRetrieval)(run: RetrievalUnit => A): A = PostgresBackend.tx(c =>
    PostgresRetrieval.joint(c,List(index))(j => run(j.view(index))))
  private val header=ManifestDescription(Vector.empty,Set.empty,true,false,None)
  private def stage(u: RetrievalUnit,chunks: Vector[InputChunk],owner: Option[String]): StageToken = {
    val incarnation=u.createIncarnation(id,u.incarnation(id))(true)
    val root=u.beginDescription(DescriptionSpec(id,incarnation,DescriptionTarget.Install("version",None,Set.empty),"meta",header,0))
    val content=chunks.foldLeft(StageProgress.Empty)((progress,chunk) => StageProgress.append(progress,chunk,None))
    u.beginStage(StageSpec(id,incarnation,"version",None,authority,LexicalRule.id,ManifestMode.WordsOnly,chunks.size,root,
      Set.empty,owner,None,content.digest,None))(Some(authority))
  }
  test("Manifest accepts a full leaf at its row bound and refuses a larger leaf without advancing its prefix") {
    val index=fresh()
    val max=ManifestEncoding.PageRows
    val chunks=Vector.tabulate(max+1)(i => InputChunk(s"id-$i","a piece",provenance))
    val token=unit(index)(stage(_,chunks,None))
    def append(rows: Vector[InputChunk]) = unit(index)(_.stagePart(token,StagePart.Chunks(0,rows,Vector.fill(rows.size)(None)))(Some(authority)))
    val refused=intercept[RetrievalError](append(chunks))
    assertEquals(refused.reason,Some(UnavailableReason.CapacityExceeded))
    assertEquals(unit(index)(_.stageStatus(token)).appended,StageProgress.Empty)
    assertEquals(append(chunks.take(max)).next,max)
  }
  test("Direct admission facts are shared before and after the namespace binds to Manifest") {
    val index=fresh()
    val direct=new PostgresRetrieval(index.namespace,None)
    PostgresBackend.tx { c =>
      direct.initialize(c)
      val write=direct.on(c)
      write.setAdmissionEnabled("owner",true)
      write.setAdmissionEnabled("reader",true)
      write.setAdmissionMembership("owner","group",true)
    }
    val chunks=Vector(InputChunk("piece","a piece",provenance))
    unit(index) { u =>
      val token=stage(u,chunks,Some("owner"))
      val ready=u.stagePart(token,StagePart.Chunks(0,chunks,Vector(None)))(Some(authority))
      assert(u.sealStage(token,ready,0)(Some(authority)).sealedVersion)
      u.installStage(token)(Some(authority))
    }
    val request=query(RetrievalMode.Lexical).withReader("reader")
    assert(!unit(index)(_.visible(request,id)))
    PostgresBackend.tx(c => direct.on(c).setAdmissionMembership("reader","group",true))
    assert(unit(index)(_.visible(request,id)))
    assertEquals(intercept[RetrievalError](PostgresBackend.tx(c => direct.on(c).visible(request,id))).code,"config")
    PostgresBackend.tx(c => direct.on(c).setAdmissionEnabled("owner",false))
    assert(!unit(index)(_.visible(request,id)))
  }
}
