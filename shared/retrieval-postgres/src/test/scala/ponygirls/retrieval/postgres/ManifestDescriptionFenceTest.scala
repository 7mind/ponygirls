package ponygirls.retrieval.postgres

import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

class ManifestDescriptionFenceTest extends munit.FunSuite {
  test("a foreign description token reports the source mismatch only while its incarnation is live") {
    ManifestStatementFixture.onServer(None) { (c,index) =>
      val u=index.on(c)
      val source="subject"
      val foreignSource="other"
      val version="new"
      val authority=ManifestAuthority("writer",None)
      val owners=Set("owner")
      val life=u.createIncarnation(source,Incarnation.Initial)(true)
      val foreignLife=u.createIncarnation(foreignSource,Incarnation.Initial)(true)
      val token=u.beginDescription(DescriptionSpec(foreignSource,foreignLife,DescriptionTarget.Install(version,None,owners),
        "request",ManifestDescription(Vector.empty,Set.empty,true,false,None),0))
      val stage=StageSpec(source,life,version,None,authority,LexicalRule.id,ManifestMode.WordsOnly,0,token,owners,None,None,StageProgress.Empty.digest,None)
      c.commit()
      val wrongSource=intercept[RetrievalError](u.beginStage(stage)(Some(authority)))
      assertEquals(wrongSource,RetrievalError("conflict","description names another source"))
      PostgresRetrieval.joint(c,List(index))(_.view(index).purgeManifest(foreignSource,foreignLife))
      c.commit()
      val staleToken=intercept[RetrievalError](u.beginStage(stage)(Some(authority)))
      assertEquals(staleToken,RetrievalError("stale-claim","manifest fence is no longer current"))
    }
  }
}
