package ponygirls.retrieval.postgres

import java.sql.SQLException
import java.util.UUID
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingPreferenceSql}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures
import ponygirls.retrieval.lexical.LexicalRule
import ponygirls.storage.{StorageFailure,StorageFailureClass}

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
  test("a carried tail fits the million-piece child, but an extra slot or a wrapped end refuses") {
    val index=fresh()
    val limit=RetrievalUnit.MaxManifestPieces
    val first=(limit-1)/ManifestEncoding.PageRows*ManifestEncoding.PageRows
    val token=unit(index) { u =>
      val life=u.createIncarnation(id,Incarnation.Initial)(true)
      val version="carried-tail"
      val root=u.beginDescription(DescriptionSpec(id,life,DescriptionTarget.Install(version,None,Set.empty),version,header,0))
      u.beginStage(StageSpec(id,life,version,None,authority,LexicalRule.id,ManifestMode.WordsOnly,limit,root,
        Set.empty,None,None,RetrievalChecks.hash(version),None))(Some(authority))
    }
    def carry(start: Int,count: Int): Unit = {
      unit(index)(_.stagePart(token,StagePart.Carried(start,count,0))(Some(authority)))
      ()
    }
    assertEquals(intercept[RetrievalError](carry(first,limit-first)).code,"conflict") // In bounds, not at the dense prefix.
    assertEquals(intercept[RetrievalError](carry(first,limit-first+1)).code,"invalid")
    assertEquals(intercept[RetrievalError](carry(Int.MaxValue,2)).code,"invalid")
    assertEquals(unit(index)(_.stageStatus(token)),StageStatus(StageProgress.Empty,None,None))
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

  test("outstanding compares an unchanged projection whose pieces exceed one sample's byte budget") {
    val index=fresh()
    val body="x"*(5*1024*1024)
    val chunks=Vector.tabulate(2)(i => InputChunk.withSegments(s"piece-$i",body,provenance,Vector("alpha")))
    val token=unit(index)(stage(_,chunks,None))
    val offered=chunks.zipWithIndex.map { (chunk,i) =>
      unit(index)(_.stagePart(token,StagePart.Chunks(i,Vector(chunk),Vector(None)))(Some(authority)))
    }.last
    val first=unit(index)(_.sealStage(token,offered,0)(Some(authority)))
    unit(index) { u =>
      assert(u.sealStage(token,offered,first.checked)(Some(authority)).sealedVersion)
      u.installStage(token)(Some(authority))
    }
    val projection=SourceProjection(id,token.version,chunks.toList,Vector.empty,Set.empty,true,false,None)
    assertEquals(unit(index)(_.outstanding(Seq(projection))),Outstanding(Set.empty,Set.empty))
    val changed=projection.copy(chunks=List(chunks.head,chunks.last.copy(text="changed")))
    assertEquals(unit(index)(_.outstanding(Seq(changed))),Outstanding(Set(id),Set.empty))
  }

  test("a vector option added to a WordsOnly part cannot replay the no-vector offer") {
    val index=fresh()
    val chunks=Vector(InputChunk("piece","alpha",provenance))
    val token=unit(index)(stage(_,chunks,None))
    def append(v: Option[List[Double]]) = unit(index)(_.stagePart(token,StagePart.Chunks(0,chunks,Vector(v)))(Some(authority)))
    val prior=append(None)
    assertEquals(intercept[RetrievalError](append(Some(Nil))).code,"conflict")
    assertEquals(append(None),prior)
  }

  test("a description from a purged incarnation is stale before and after collection") {
    val index=fresh()
    val draft=unit(index) { u =>
      val old=u.createIncarnation(id,u.incarnation(id))(true)
      u.beginDescription(DescriptionSpec(id,old,DescriptionTarget.Install("version",None,Set.empty),"meta",header,0))
    }
    unit(index)(_.purgeManifest(id,draft.incarnation))
    val live=unit(index)(u => u.createIncarnation(id,u.incarnation(id))(true))
    val spec=StageSpec(id,live,"version",None,authority,LexicalRule.id,ManifestMode.WordsOnly,0,draft,
      Set.empty,None,None,StageProgress.Empty.digest,None)
    def refuse(): Unit = assertEquals(intercept[RetrievalError](unit(index)(_.beginStage(spec)(Some(authority)))).code,"stale-claim")
    refuse()
    var result=ManifestCollection(0L,true,0)
    Iterator.range(0,8).takeWhile(_ => result.progressed).foreach { _ => result=unit(index)(_.collectManifest(result.next)) }
    assert(!result.progressed)
    refuse()
  }

  test("unissued opaque IDs containing NUL are missing tokens and noncurrent pins") {
    val index=fresh()
    val chunks=Vector(InputChunk("piece","alpha",provenance))
    val token=unit(index)(stage(_,chunks,None))
    val wrong=token.copy(id="missing\u0000token")
    assertEquals(intercept[RetrievalError](unit(index)(_.stageStatus(wrong))).code,"stale-claim")
    assertEquals(intercept[RetrievalError](unit(index)(_.stagePart(wrong,StagePart.Chunks(0,chunks,Vector(None)))(Some(authority)))).code,"stale-claim")
    assertEquals(intercept[RetrievalError](unit(index)(_.manifestPieces(id,ManifestPin(token.version,wrong.id),0,1))).code,"conflict")
    unit(index)(_.abandonStage(wrong))
    assertEquals(unit(index)(_.stageStatus(token)).appended,StageProgress.Empty)
  }

  test("a busy policy owner refuses the whole joint switch without waiting on the policy writer") {
    val policy=IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
    val service=PostgresBackend.service
    def controlled(): PostgresRetrieval = {
      val index=PostgresRetrieval.manifest("manifest-"+UUID.randomUUID(),None,CandidatePolicy.candidatesPerLeg,Some(service -> policy))
      PostgresBackend.tx(index.initialize)
      index
    }
    val left=controlled(); val right=controlled()
    val owners=List(UUID.randomUUID().toString,UUID.randomUUID().toString).sortBy(IndexingPreferenceSql.ownerKey)
    val x=owners.head; val y=owners.last
    def ready(index: PostgresRetrieval,owner: String): StageToken = unit(index) { u =>
      val incarnation=u.createIncarnation(id,u.incarnation(id))(true)
      val root=u.beginDescription(DescriptionSpec(id,incarnation,DescriptionTarget.Install("version",None,Set(owner)),"meta",header,0))
      val token=u.beginStage(StageSpec(id,incarnation,"version",None,authority,LexicalRule.id,ManifestMode.WordsOnly,0,root,
        Set(owner),None,None,StageProgress.Empty.digest,None))(Some(authority))
      assert(u.sealStage(token,StageProgress.Empty,0)(Some(authority)).sealedVersion)
      token
    }
    val a=ready(left,y); val b=ready(right,x)
    def switch(whileHeld: => Unit): Unit = PostgresBackend.tx { c =>
      Jdbc.exec(c,"SET LOCAL lock_timeout='250ms'")
      PostgresRetrieval.joint(c,List(left,right)) { j =>
        j.view(left).installStage(a)(Some(authority))
        j.view(right).installStage(b)(Some(authority))
        whileHeld
      }
    }
    val rollback=new IllegalStateException("roll back the competing preference change")
    val ended=intercept[IllegalStateException](PostgresBackend.tx { holder =>
      IndexingPreferenceSql.store(holder,service,policy).setChoice(x,IndexingChoice.Disable)
      val refused=intercept[StorageFailure](switch(()))
      assertEquals(refused.failureClass,StorageFailureClass.ConflictWithWriter)
      assertEquals(refused.origin,None) // A PostgreSQL lock-timeout error is not the nonwaiting path.
      throw rollback
    })
    assert(ended eq rollback)
    assertEquals(unit(left)(_.manifestHead(id)),None)
    assertEquals(unit(right)(_.manifestHead(id)),None)
    switch {
      val blocked=intercept[SQLException](PostgresBackend.tx { writer =>
        Jdbc.exec(writer,"SET LOCAL lock_timeout='250ms'")
        IndexingPreferenceSql.store(writer,service,policy).setChoice(x,IndexingChoice.Disable)
      })
      assertEquals(blocked.getSQLState,"55P03")
    }
    assertEquals(unit(left)(_.manifestHead(id)).map(_.pin.id),Some(a.id))
    assertEquals(unit(right)(_.manifestHead(id)).map(_.pin.id),Some(b.id))
  }

  test("collector guards do not wait when a competing joint scope takes them in reverse order") {
    val left=fresh(); val right=fresh()
    PostgresBackend.tx { holder =>
      right.on(holder).collectManifest(0L)
      val refused=intercept[StorageFailure](PostgresBackend.tx { c =>
        Jdbc.exec(c,"SET LOCAL lock_timeout='100ms'")
        PostgresRetrieval.joint(c,List(left,right)) { j =>
          j.view(left).collectManifest(0L)
          j.view(right).collectManifest(0L)
        }
      })
      assertEquals(refused.failureClass,StorageFailureClass.ConflictWithWriter)
      assertEquals(refused.origin,None)
    }
    assertEquals(unit(left)(_.collectionCheckpoint),0L)
    assertEquals(unit(right)(_.collectionCheckpoint),0L)
  }

}
