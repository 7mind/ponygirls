package ponygirls.retrieval.contract

import java.time.Instant
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule,WordCandidates}

private[retrieval] trait ManifestContract extends BackendSuite {
  import ControlledFixtures.*
  import RetrievalMode.*
  import StagePart.*

  private def build: ManifestAuthority = ManifestAuthority("writer-v1",Some("lease-1"))
  private def pair(window: Int=CandidatePolicy.candidatesPerLeg): ManifestFixture = {
    val db=backend()
    assertEquals(db.manifestCapabilities,manifestCapabilities)
    db.manifestFixture(profile,window,ManifestCallerRows(Some(build),true,0L,Map.empty,Set.empty))
  }
  private val id="session"
  private val owner="owner"
  private val firstVector=List(-1.0,0.0,0.0)
  private val secondVector=vector
  private val vectors=Vector(Some(firstVector),Some(secondVector))
  private val t=Instant.parse("2030-01-01T00:00:00Z")
  private def piece(id: String,text: String): InputChunk = InputChunk(id,s"alpha $text",provenance)
  private def projection(version: String,label: String,source: String=id): SourceProjection = ControlledFixtures.source(source,"",Set("reader")).copy(
    version=version,chunks=List(piece("one",s"first $label"),piece("two",s"second $label")),owners=Set(owner),
    attributes=Vector(ProjectionAttribute(field,AttributeValue(label))))
  private def description(p: SourceProjection): ManifestDescription = ManifestDescription(p.attributes,p.audience,p.eligible,p.archived,p.expiresAt)
  private def declared(p: SourceProjection,vs: Vector[Option[List[Double]]]): StageProgress = {
    assertEquals(vs.size,p.chunks.size)
    p.chunks.zip(vs).foldLeft(StageProgress.Empty) { case (progress,(c,v)) => StageProgress.append(progress,c,v) }
  }
  private def stageSpec(index: RetrievalUnit,p: SourceProjection,caller: ManifestCaller,mode: ManifestMode,
    parent: Option[ManifestPin],content: StageProgress): StageSpec = {
    val at=index.incarnation(p.id)
    val incarnation=if(at.live) at else index.createIncarnation(p.id,at)(caller.get.authority.nonEmpty)
    StageSpec(p.id,incarnation,p.version,index.manifestHead(p.id),caller.get.authority.get,LexicalRule.id,mode,p.chunks.size,
      description(p),p.owners,p.admissionOwner,parent,content.digest,None)
  }
  private def begin(f: ManifestFixture,p: SourceProjection,mode: ManifestMode,parent: Option[ManifestPin],vs: Vector[Option[List[Double]]]): StageToken =
    f.unit((left,_,c) => left.beginStage(stageSpec(left,p,c,mode,parent,declared(p,vs)))(c.get.authority))
  private def append(f: ManifestFixture,token: StageToken,part: StagePart): StageProgress = f.unit((left,_,c) => left.stagePart(token,part)(c.get.authority))
  private def seal(f: ManifestFixture,token: StageToken,progress: StageProgress,right: Boolean=false,start: SealProgress=SealProgress(0,false)): SealProgress = {
    var result=start
    Iterator.range(0,f.maxSealSteps(progress.next)).takeWhile(_ => !result.sealedVersion).foreach { _ =>
      result=f.unit((l,r,c) => (if(right) r else l).sealStage(token,progress,result.checked)(c.get.authority))
    }
    assert(result.sealedVersion)
    result
  }
  private def prepare(f: ManifestFixture,p: SourceProjection,mode: ManifestMode,vs: Vector[Option[List[Double]]]): StageToken = {
    val token=begin(f,p,mode,None,vs)
    val progress=if(p.chunks.isEmpty) StageProgress.Empty else append(f,token,Chunks(0,p.chunks.toVector,vs))
    seal(f,token,progress)
    token
  }
  private def install(f: ManifestFixture,token: StageToken): ManifestPin = f.unit((left,_,c) => left.installStage(token)(c.get.authority))
  private def vectorMode: ManifestMode = ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
  private def refusalIs(code: String)(work: => Any): Unit = assertEquals(intercept[RetrievalError](work).code,code)
  private def q(mode: RetrievalMode): RetrievalQuery = query(mode)
  private def requested(mode: RetrievalMode,reach: HybridReach): RankRequest = RankRequest(q(mode).scope,mode,
    Some(LexicalRule.compileWeb("alpha")),Vector.empty,reach,WordCandidates.AllMatches,SemanticWindow.Chunks,
    RankRequest.SemanticScan.Completed,SourceOrder.Encoded,2,if(mode==Lexical) RankPage.Page(0,20) else RankPage.WholeWindow,ReadDeadline.StoreDefault)
  private def sample(index: RetrievalReads,p: SourceProjection): Vector[ManifestPiece] =
    index.manifestPieces(p.id,index.manifestHead(p.id).get.pin,0,p.chunks.size)
  private def clearPin(hit: RetrievalHit): RetrievalHit = hit.copy(generation="opaque")
  private def observations(index: RetrievalReads,expected: Seq[SourceProjection],filters: Vector[AttributeFilter]=Vector.empty): Any = {
    val pages=modes.map { mode =>
      val query=q(mode).copy(filters=filters)
      val queryVector=Option.when(mode!=Lexical)(vector)
      val page=index.search(query,queryVector)
      val visible=expected.map(p => index.visible(query,p.id)) -> page.hits.map(index.visible(query,_))
      val excluded=if(mode==Lexical) Vector.empty else Vector(LexicalRule.compileTerm(Vector("blocked")))
      val ranked=index.rank(requested(mode,HybridReach.Embedded).copy(scope=query.scope,excluded=excluded),queryVector)
      (page.copy(hits=page.hits.map(clearPin)),visible,ranked.copy(refs=ranked.refs.map(r => r.copy(publication=r.publication.map(_ => "opaque")))))
    }
    val views=List(ValueCorpus.Heads,ValueCorpus.Publications).map { corpus =>
      val scope=q(Lexical).copy(filters=filters).scope
      val request=MembersRequest(scope,corpus,Vector(MemberClause(LexicalRule.compileTerm(Vector("alpha")),Vector(LexicalRule.compileTerm(Vector("blocked"))),Vector.empty)),
        SourceOrder.Encoded,ReadDeadline.StoreDefault)
      val members=index.members(request,Vector.empty[MemberRef])((acc,m) => acc :+ m.copy(publication=m.publication.map(_ => "opaque")))
      val values=index.values(ValuesQuery(scope,corpus,field,ValueOrder.ByCount,None,None,20,ValuesBudget.Unrestricted))
      val facets=index.facets(FacetsQuery(scope,corpus,Vector(FacetField(5,field,20)),ValuesBudget.Unrestricted))
      (members,values,facets)
    }
    (pages,views,index.outstanding(expected))
  }
  private def drain(f: ManifestFixture,from: Long): Long = {
    var step=ManifestCollection(from,true,0)
    Iterator.range(0,f.maxCollectionSteps).takeWhile(_ => step.progressed).foreach { _ =>
      val prior=step.next
      step=f.unit((left,_,_) => left.collectManifest(prior))
      assert(step.reclaimedParts>=0 && step.reclaimedParts<=1)
      if(step.progressed) assert(step.next>prior) else assertEquals(step.next,prior)
      if(step.progressed) assertEquals(f.unit((left,_,_) => left.collectManifest(prior)),step)
    }
    assert(!step.progressed,"bounded drain should reach idle")
    step.next
  }

  if(manifestCapabilities.stagedVersions) {
    test("T4 Direct and staged versions agree on all read members at two successive installs") {
      val edge=2
      val f=pair(edge)
      val directFixture=fixture(Some(profile),edge)
      val direct=directFixture.open(Some(profile),edge,Some(IndexingPolicy(true,allowOptIn=true,allowOptOut=true)))
      val ties=Vector.fill(2)(Some(vector))
      val active=ProjectionAttribute(field,AttributeValue("active"))
      def corpus(version: String,label: String,source: String): SourceProjection = {
        val p=projection(version,label,source)
        p.copy(chunks=List(piece("z",s"$label blocked"),piece("a",s"$label match")),attributes=p.attributes :+ active)
      }
      def publishParts(p: SourceProjection): Unit = {
        val stage=begin(f,p,vectorMode,None,ties)
        append(f,stage,Chunks(0,Vector(p.chunks.head),ties.take(1)))
        val full=append(f,stage,Chunks(1,Vector(p.chunks.last),ties.drop(1)))
        seal(f,stage,full)
        install(f,stage)
        direct.put(p)
        direct.unit { u =>
          val claim=u.claim(60,t).get
          u.accept(claim,0,ties.map(_.get).toList)
          u.publish(claim)
        }
      }
      val other=corpus("1","other","b")
      publishParts(other)
      val filter=Vector(AttributeFilter.Equal(field,active.value))
      def compare(a: SourceProjection,b: SourceProjection): Unit = {
        val expected=List(a,b,a.copy(id="missing"))
        List(Vector.empty,filter).foreach { filters =>
          assertEquals(f.unit((l,_,_) => observations(l,expected,filters)),direct.read(observations(_,expected,filters)))
        }
        val cut=f.unit((l,_,_) => l.rank(requested(Semantic,HybridReach.Embedded),Some(vector)))
        assertEquals(cut.legRows,Some(2L))
        assertEquals(cut.refs.map(x => (x.source,x.ordinal,x.chunkId)),List(("a",0,"z"),("a",1,"a")))
        val exclusion=LexicalRule.compileTerm(Vector("blocked"))
        val excluded=f.unit((l,_,_) => l.rank(requested(Semantic,HybridReach.Embedded).copy(excluded=Vector(exclusion)),Some(vector)))
        assertEquals(excluded.refs.map(r => (r.source,r.ordinal)),List(("a",1)))
      }
      val first=corpus("1","root","a")
      publishParts(first)
      compare(first,other)
      val next=corpus("2","next","a")
      publishParts(next)
      compare(next,other)
      val edited=other.copy(attributes=Vector(ProjectionAttribute(field,AttributeValue("refresh"))))
      def describe(u: RetrievalUnit): Unit = u.describe(edited.id,edited.version,edited.attributes,edited.audience,true,false,None)
      f.unit((l,_,_) => describe(l)); direct.unit(describe)
      compare(next,edited)
      assertEquals(f.unit((l,_,_) => l.values(ValuesQuery(q(Lexical).scope,ValueCorpus.Publications,field,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted))).map(_.value.value),
        List("active","next","refresh"))
    }

    test("T4 draft appends and seal never leak; install swaps the complete version") {
      val f=pair()
      val old=projection("1","older"); val p=projection("2","newer")
      val root=prepare(f,old,vectorMode,vectors)
      install(f,root)
      val oldState=f.unit((left,_,_) => observations(left,List(old,p.copy(id="unknown"))))
      val oldHit=f.unit((left,_,_) => left.search(q(Lexical),None).hits.head)
      val token=begin(f,p,vectorMode,None,vectors)
      val first=append(f,token,Chunks(0,Vector(p.chunks.head),vectors.take(1)))
      assertEquals(first.next,1)
      val last=append(f,token,Chunks(1,Vector(p.chunks.last),vectors.drop(1)))
      val step=f.unit((left,_,c) => left.sealStage(token,last,0)(c.get.authority))
      assert(step.checked>=0)
      assertEquals(f.unit((left,_,_) => observations(left,List(old,p.copy(id="unknown")))),oldState)
      assertEquals(f.unit((l,_,_) => l.stageStatus(token)),StageStatus(last,Some(step),None))
      seal(f,token,last,start=step)
      assertEquals(f.unit((left,_,_) => observations(left,List(old,p.copy(id="unknown")))),oldState)
      f.unit { (left,_,c) =>
        left.installStage(token)(c.get.authority)
        val pieces=sample(left,p)
        assertEquals(pieces.map(_.chunkId),p.chunks.map(_.id).toVector)
        assertEquals(pieces.foldLeft(StageProgress.Empty)((progress,piece) => StageProgress.combine(progress,piece.digest)),last)
        assertEquals(left.search(q(Semantic),Some(vector)).hits.map(_.chunk),List(p.chunks.last))
        assert(!left.visible(q(Lexical),oldHit))
        assertEquals(left.claim(60,t),None)
        assertEquals(left.outstanding(List(p)),Outstanding(Set.empty,Set.empty))
      }
    }

    test("T4 compare-and-swap refuses an unsealed stage, gaps, mixed digests and missing vectors") {
      val f=pair(); val p=projection("1","candidate")
      val token=begin(f,p,vectorMode,None,vectors)
      refusalIs("incomplete-generation")(install(f,token))
      val partial=append(f,token,Chunks(0,Vector(p.chunks.head),Vector(None)))
      refusalIs("incomplete-generation")(f.unit((l,_,c) => l.sealStage(token,partial,0)(c.get.authority)))
      val full=append(f,token,Chunks(1,Vector(p.chunks.last),vectors.drop(1)))
      refusalIs("incomplete-generation")(f.unit((l,_,c) => l.sealStage(token,full.copy(digest="different"),0)(c.get.authority)))
      refusalIs("incomplete-generation")(seal(f,token,full))
      refusalIs("incomplete-generation")(install(f,token))
      assertEquals(f.unit((l,r,c) => (l.manifestHead(id),r.manifestHead(id),c.get.rows)),(None,None,Map.empty))
    }

    test("T4 seal verifies exact unique ids across leaves") {
      val f=pair(); val p=projection("1","duplicate")
      val token=begin(f,p,vectorMode,None,vectors)
      append(f,token,Chunks(0,Vector(p.chunks.head),vectors.take(1)))
      val full=append(f,token,Chunks(1,Vector(p.chunks.last.copy(id=p.chunks.head.id)),vectors.drop(1)))
      refusalIs("incomplete-generation")(seal(f,token,full))
      refusalIs("incomplete-generation")(install(f,token))
    }

    test("T4 replay of part, seal and still-current install is exact and cannot overwrite describe") {
      val f=pair(); val p=projection("1","first")
      val token=begin(f,p,vectorMode,None,vectors)
      val part=Chunks(0,p.chunks.toVector,vectors)
      val progress=append(f,token,part)
      assertEquals(append(f,token,part),progress)
      refusalIs("conflict")(append(f,token,Chunks(0,Vector(p.chunks.head,p.chunks.last.copy(text="changed")),vectors)))
      val first=f.unit((l,_,c) => l.sealStage(token,progress,0)(c.get.authority))
      assertEquals(f.unit((l,_,c) => l.sealStage(token,progress,0)(c.get.authority)),first)
      val checked=seal(f,token,progress,start=first)
      assertEquals(f.unit((l,_,c) => l.sealStage(token,progress,checked.checked)(c.get.authority)),checked)
      val pin=install(f,token)
      val meta=f.unit { (l,_,_) =>
        val old=l.manifestHead(id).get
        l.describeManifest(id,old,description(p).copy(audience=Set("another")))
        val newHead=l.manifestHead(id).get
        assertNotEquals(newHead,old)
        newHead
      }
      assertEquals(install(f,token),pin)
      assertEquals(f.unit((l,_,_) => l.stageStatus(token)).installed,Some(pin))
      f.unit { (l,_,_) =>
        assertEquals(l.manifestHead(id),Some(meta))
        assert(!l.visible(q(Lexical),id))
        assertEquals(l.manifestRecords(None,1).head.description.audience,Set("another"))
      }
    }

    test("T4 joint changes read their own writes, and a stale second CAS rolls back both heads and caller") {
      val f=pair(); val p=projection("1","base"); val next=projection("2","next")
      val one=prepare(f,p,vectorMode,vectors)
      val (right,rightProgress)=f.unit { (_,r,c) =>
        val token=r.beginStage(stageSpec(r,p,c,vectorMode,None,declared(p,vectors)))(c.get.authority)
        (token,r.stagePart(token,Chunks(0,p.chunks.toVector,vectors))(c.get.authority))
      }
      seal(f,right,rightProgress,right=true)
      f.unit { (l,r,c) =>
        assert(l.manifestHead(id).isEmpty && r.manifestHead(id).isEmpty)
        l.installStage(one)(c.get.authority); r.installStage(right)(c.get.authority)
        c.set(c.get.copy(rows=Map(one.incarnation -> "first")))
        assertEquals((l.manifestHead(id).get.pin.version,r.manifestHead(id).get.pin.version),("1","1"))
      }
      val two=prepare(f,next,vectorMode,vectors)
      val (bad,badProgress)=f.unit { (_,r,c) =>
        val token=r.beginStage(stageSpec(r,next,c,vectorMode,None,declared(next,vectors)))(c.get.authority)
        val progress=r.stagePart(token,Chunks(0,next.chunks.toVector,vectors))(c.get.authority)
        (token,progress)
      }
      seal(f,bad,badProgress,right=true)
      f.unit((_,r,_) => r.describe(id,"1",Vector.empty,p.audience,true,false,None))
      def state = f.unit((l,r,c) => (l.manifestHead(id),r.manifestHead(id),c.get))
      val before=state
      refusalIs("conflict")(f.unit { (l,r,c) =>
        l.installStage(two)(c.get.authority)
        c.set(c.get.copy(rows=Map(one.incarnation -> "not committed")))
        // Catching the refusal cannot commit a partial switch.
        refusalIs("conflict")(r.installStage(bad)(c.get.authority))
      })
      assertEquals(state,before)
      assertEquals(install(f,two).version,"2")
      refusalIs("stale-claim")(install(f,one))
      drain(f,0L)
      assert(!f.hasPart(one,0))
      refusalIs("stale-claim")(install(f,one))
    }

    test("T4 catching an admission or retired claim refusal cannot commit a joint switch") {
      val f=pair(); val p=projection("1","new")
      val candidate=prepare(f,p,vectorMode,vectors)
      val oldClaim=WorkClaim("old",id,"old",0L,0L,"run",profile.id,Nil,1)
      List[(String,RetrievalUnit => Unit)](
        "invalid" -> (_.setAdmissionEnabled("",true)),
        "stale-claim" -> (u => { u.publish(oldClaim); () })
      ).foreach { (code,refuse) =>
        refusalIs(code)(f.unit { (l,r,c) =>
          l.installStage(candidate)(c.get.authority)
          c.set(c.get.copy(rows=Map(candidate.incarnation -> "uncommitted")))
          refusalIs(code)(refuse(r))
        })
        assertEquals(f.unit((l,_,c) => (l.manifestHead(id),c.get.rows)),(None,Map.empty))
      }
    }

    test("T4 the account guard fences consent withdrawal, off-on changes and a retired claim at the switch") {
      val f=pair(); val p=projection("1","base"); val next=projection("2","next")
      install(f,prepare(f,p,vectorMode,vectors))
      val token=prepare(f,next,vectorMode,vectors)
      val (rightToken,rightProgress)=f.unit { (_,r,c) =>
        val right=r.beginStage(stageSpec(r,p,c,ManifestMode.WordsOnly,None,declared(p,Vector(None,None))))(c.get.authority)
        (right,r.stagePart(right,Chunks(0,p.chunks.toVector,Vector(None,None)))(c.get.authority))
      }
      seal(f,rightToken,rightProgress,right=true)
      val right=f.unit((_,r,c) => r.installStage(rightToken)(c.get.authority))
      def snapshot = f.unit((l,r,c) => (l.manifestRecords(None,10),r.manifestRecords(None,10),c.get,
        l.stageStatus(token).installed,r.stageStatus(rightToken).installed))
      def attempt(): Unit = {
        val before=snapshot
        refusalIs("stale-claim")(f.unit { (l,r,c) =>
          r.describe(id,"1",Vector.empty,Set.empty,true,false,None)
          c.set(c.get.copy(rows=Map(token.incarnation -> "uncommitted")))
          l.installStage(token)(c.get.authority)
        })
        assertEquals(snapshot,before)
        assertEquals(snapshot._2.head.head.pin,right)
        assertEquals((snapshot._4,snapshot._5),(None,Some(right)))
      }
      f.unit((_,_,c) => c.set(c.get.copy(allowed=false,policyEpoch=1L)))
      attempt()
      f.unit((_,_,c) => c.set(c.get.copy(allowed=true,policyEpoch=2L)))
      attempt()
      val retired=prepare(f,projection("3","retired"),vectorMode,vectors)
      f.unit((_,_,c) => c.set(c.get.copy(authority=Some(build.copy(claim=Some("lease-2"))))))
      val before=snapshot
      refusalIs("stale-claim")(install(f,retired)); assertEquals(snapshot,before)
      assertEquals(f.unit((l,_,_) => l.stageStatus(retired).installed),None)
    }

    test("T4 WordsOnly withdraws the vector head, remains installed and eligible for Every, and has no job") {
      val f=pair(); val p=projection("1","with vectors"); val next=projection("2","words only")
      install(f,prepare(f,p,vectorMode,vectors))
      val neighbor=projection("1","vector neighbor","neighbor")
      val vectorPin=install(f,prepare(f,neighbor,vectorMode,vectors))
      val words=install(f,prepare(f,next,ManifestMode.WordsOnly,Vector(None,None)))
      f.unit { (l,_,_) =>
        val nearest=l.search(q(Semantic),Some(vector))
        assertEquals((nearest.hits.map(_.generation),nearest.pending),(List(vectorPin.id),0L))
        assert(!l.visible(q(Semantic),id))
        assert(l.visible(q(Lexical),id))
        assertEquals(l.search(q(Lexical),None).hits.map(_.generation).toSet,Set(words.id,vectorPin.id))
        val all=l.rank(requested(Hybrid,HybridReach.Every),Some(vector))
        assertEquals(all.refs.filter(_.source==id).map(r => (r.publication,r.distance)),List.fill(2)((Some(words.id),None)))
        assertEquals(all.refs.filterNot(_.source==id).flatMap(_.publication).toSet,Set(vectorPin.id))
        assertEquals(l.rank(requested(Hybrid,HybridReach.Embedded),Some(vector)).refs.map(_.source).toSet,Set(neighbor.id))
        assertEquals(l.values(ValuesQuery(q(Lexical).scope,ValueCorpus.Publications,field,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)),
          List(ValueCount(AttributeValue("vector neighbor"),1L),ValueCount(AttributeValue("words only"),1L)))
        assertEquals(l.claim(60,t),None)
      }
    }

    test("T4 abandoning empty, partially written, frozen and sealed drafts never publishes one") {
      val f=pair()
      val p=projection("1","live")
      val live=prepare(f,p,vectorMode,vectors)
      install(f,live)
      refusalIs("conflict")(f.unit((l,_,_) => l.abandonStage(live)))
      val drafts=(0 to 3).map { step =>
        val draft=projection(s"draft-$step","draft")
        val token=begin(f,draft,vectorMode,None,vectors)
        if(step>=1) {
          append(f,token,Chunks(0,Vector(draft.chunks.head),vectors.take(1)))
          if(step>=2) {
            val progress=append(f,token,Chunks(1,Vector(draft.chunks.last),vectors.drop(1)))
            if(step==2) f.unit((l,_,c) => l.sealStage(token,progress,0)(c.get.authority))
            else seal(f,token,progress)
          }
        }
        f.unit((l,_,_) => l.abandonStage(token))
        f.unit((l,_,_) => l.abandonStage(token))
        refusalIs("stale-claim")(append(f,token,Chunks(0,Vector(draft.chunks.head),vectors.take(1))))
        token
      }
      val cursor=drain(f,0L)
      assert(drafts.forall(t => !f.hasPart(t,0) && !f.hasPart(t,1)))
      assertEquals(f.unit((l,_,_) => l.collectionCheckpoint),cursor)
      assertEquals(f.unit((l,_,_) => sample(l,p).map(_.chunkId)),p.chunks.map(_.id).toVector)
      val other=projection("2","replacement")
      val replacement=prepare(f,other,vectorMode,vectors)
      val afterOpen=drain(f,cursor)
      assert(f.hasPart(replacement,0)) // an open stage still names its part
      install(f,replacement)
      drain(f,afterOpen)
      assert(!f.hasPart(live,0))
    }

    test("T4 purge during staging and after install fences the old incarnation without touching recreation") {
      val f=pair(); val p=projection("1","old")
      val open=begin(f,p,vectorMode,None,vectors)
      append(f,open,Chunks(0,p.chunks.toVector,vectors))
      val leftBefore=f.unit((l,_,_) => l.incarnation(id))
      val (right,rightProgress)=f.unit { (_,r,c) =>
        val stage=r.beginStage(stageSpec(r,p,c,vectorMode,None,declared(p,vectors)))(c.get.authority)
        (stage,r.stagePart(stage,Chunks(0,p.chunks.toVector,vectors))(c.get.authority))
      }
      seal(f,right,rightProgress,right=true)
      f.unit { (_,r,c) =>
        r.installStage(right)(c.get.authority)
        c.set(c.get.copy(rows=c.get.rows.updated(leftBefore,"old service data")))
      }
      def purge(expected: Incarnation): Unit = f.purge(id,expected,both=true)
      purge(leftBefore); purge(leftBefore)
      assertEquals(f.unit((l,r,_) => (l.manifestRecords(None,10),r.manifestRecords(None,10))),(Nil,Nil))
      assertEquals(f.heldServiceRow(leftBefore),Some("old service data"))
      assertEquals(f.visibleServiceRow(leftBefore),None)
      refusalIs("stale-claim")(append(f,open,Chunks(0,p.chunks.toVector,vectors)))
      refusalIs("conflict")(f.unit((l,_,_) => l.createIncarnation(id,Incarnation.Initial)(true)))
      val p2=projection("1","recreated") // version labels can be reused in a new incarnation
      val current=prepare(f,p2,vectorMode,vectors)
      val oldPin=install(f,current)
      val oldHit=f.unit((l,_,_) => l.search(q(Lexical),None).hits.head)
      f.unit((_,_,c) => c.set(c.get.copy(rows=c.get.rows.updated(current.incarnation,"displaced service data"))))
      f.purge(id,current.incarnation,both=false)
      refusalIs("stale-claim")(install(f,current))
      refusalIs("stale-claim")(f.unit((l,_,_) => l.stageStatus(current)))
      val newest=prepare(f,p2,vectorMode,vectors)
      val pin=install(f,newest)
      assertNotEquals(pin,oldPin)
      f.unit((_,_,c) => c.set(c.get.copy(rows=c.get.rows.updated(newest.incarnation,"recreated service data"))))
      refusalIs("stale-claim")(purge(current.incarnation))
      assertEquals(f.heldServiceRow(current.incarnation),Some("displaced service data"))
      assertEquals(f.visibleServiceRow(current.incarnation),None)
      drain(f,0L)
      Iterator.range(0,f.maxCollectionSteps).takeWhile(_ => f.collectServiceRow()).foreach(_ => ())
      assertEquals(f.heldServiceRow(leftBefore),None)
      assertEquals(f.heldServiceRow(current.incarnation),None)
      assertEquals(f.visibleServiceRow(newest.incarnation),Some("recreated service data"))
      f.unit { (l,_,c) =>
        assert(!l.visible(q(Lexical),oldHit))
        assertEquals(sample(l,p2).map(_.chunkId),p2.chunks.map(_.id).toVector)
        assertEquals(c.get.rows,Map(newest.incarnation -> "recreated service data"))
      }
    }

    test("T4 a named version can be prepared again after metadata and claim changes without reviving an attempt") {
      val f=pair(); val root=projection("1","base"); val p=projection("2","unchanged bytes")
      install(f,prepare(f,root,vectorMode,vectors))
      val original=prepare(f,p,vectorMode,vectors)
      f.unit((l,_,_) => l.describe(id,"1",Vector.empty,root.audience,true,false,None))
      refusalIs("conflict")(install(f,original))
      f.unit((l,_,_) => l.abandonStage(original))
      drain(f,0L)
      def prepareAgain(previous: StageToken,projection: SourceProjection): StageToken = f.unit { (l,_,c) =>
        val spec=stageSpec(l,projection,c,vectorMode,None,declared(projection,vectors)).copy(replaces=Some(previous))
        val attempt=l.beginStage(spec)(c.get.authority)
        assertEquals(l.beginStage(spec)(c.get.authority),attempt)
        attempt
      }
      refusalIs("conflict")(prepareAgain(original,p.copy(chunks=p.chunks.updated(0,p.chunks.head.copy(text="changed")))))
      val second=prepareAgain(original,p)
      val part=Chunks(0,p.chunks.toVector,vectors)
      val progress=append(f,second,part)
      seal(f,second,progress)
      f.unit((_,_,c) => c.set(c.get.copy(authority=Some(build.copy(claim=Some("reassigned"))),policyEpoch=1L)))
      refusalIs("stale-claim")(install(f,second))
      val third=prepareAgain(second,p)
      List(original,second).foreach { token =>
        refusalIs("stale-claim")(append(f,token,part))
        refusalIs("stale-claim")(f.unit((l,_,c) => l.sealStage(token,progress,0)(c.get.authority)))
        refusalIs("stale-claim")(install(f,token))
        refusalIs("stale-claim")(f.unit((l,_,_) => l.stageStatus(token)))
      }
      seal(f,third,append(f,third,part))
      assertEquals(install(f,third).version,p.version)
    }

    test("T4 apply a prepared metadata root beside an install without replacing the other version") {
      val f=pair(); val p=projection("1","base")
      val (right,progress)=f.unit { (_,r,c) =>
        val token=r.beginStage(stageSpec(r,p,c,vectorMode,None,declared(p,vectors)))(c.get.authority)
        (token,r.stagePart(token,Chunks(0,p.chunks.toVector,vectors))(c.get.authority))
      }
      seal(f,right,progress,right=true)
      val pin=f.unit((_,r,c) => r.installStage(right)(c.get.authority))
      val pairs=List("blue","red").map(text => ProjectionAttribute(field,AttributeValue(text))).toVector
      val spec=f.unit { (_,r,_) =>
        DescriptionSpec(id,right.incarnation,r.manifestHead(id).get,"refresh",description(p).copy(attributes=Vector.empty),pairs.size)
      }
      val prepared=f.unit((_,r,_) => r.beginDescription(spec))
      assertEquals(f.unit((_,r,_) => r.beginDescription(spec)),prepared)
      assertEquals(f.unit((_,r,_) => r.appendDescription(prepared,0,pairs.take(1))),1)
      assertEquals(f.unit((_,r,_) => r.appendDescription(prepared,0,pairs.take(1))),1)
      refusalIs("conflict")(f.unit((_,r,_) => r.appendDescription(prepared,0,pairs.drop(1))))
      refusalIs("incomplete-generation")(f.unit((_,r,_) => r.applyDescription(prepared)))
      assertEquals(f.unit((_,r,_) => r.appendDescription(prepared,1,pairs.drop(1))),2)
      val next=prepare(f,projection("2","new pieces"),vectorMode,vectors)
      val stale=f.unit((_,r,_) => r.beginDescription(spec.copy(request="stale",pairCount=0)))
      val switched=f.unit { (l,r,c) =>
        l.installStage(next)(c.get.authority)
        val head=r.applyDescription(prepared)
        c.set(c.get.copy(rows=c.get.rows.updated(next.incarnation,"switched")))
        assertEquals(head.pin,pin)
        assertEquals(r.manifestHead(id),Some(head))
        head
      }
      assertEquals(f.unit((_,r,_) => r.applyDescription(prepared)),switched)
      refusalIs("conflict")(f.unit((_,r,_) => r.applyDescription(stale)))
      f.unit { (_,r,_) =>
        val scope=q(Lexical).scope
        assertEquals(r.values(ValuesQuery(scope,ValueCorpus.Publications,field,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)),
          List(ValueCount(AttributeValue("blue"),1L),ValueCount(AttributeValue("red"),1L)))
        assert(r.visible(q(Lexical).copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("red")))),id))
        assert(!r.visible(q(Lexical).copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("base")))),id))
      }
    }

    test("T4 completed rank and maintenance readback refuse missing physical payload independently of the manifest count") {
      List(false,true).foreach { whole =>
        val f=pair(); val p=projection("1","complete")
        val pin=install(f,prepare(f,p,vectorMode,vectors))
        f.omitPiece(p.id,1,whole)
        assertEquals(f.unit((l,_,_) => l.manifestRecords(None,10).head.chunkCount),2)
        def incomplete(run: => Any): Unit = {
          val error=intercept[RetrievalError](run)
          assertEquals((error.code,error.reason),("unavailable",Some(UnavailableReason.Incomplete)))
        }
        incomplete(f.unit((l,_,_) => l.rank(requested(Semantic,HybridReach.Embedded),Some(vector))))
        incomplete(f.unit((l,_,_) => l.manifestPieces(p.id,pin,0,2)))
      }
    }

    test("T4 layout and lexical binding refuse incompatible writes; invalid vectors cannot stage") {
      val f=pair(); val p=projection("1","root")
      refusalIs("config")(f.unit((l,_,_) => l.put(p)))
      f.unit((l,_,c) => assertNotEquals(l.createIncarnation(id,Incarnation.Initial)(c.get.authority.nonEmpty),Incarnation.Initial))
      refusalIs("config")(f.unit { (l,_,c) =>
        val s=stageSpec(l,p,c,vectorMode,None,declared(p,vectors))
        l.beginStage(s.copy(rule=s.rule.copy(specSha256="other")))(c.get.authority)
      })
      val token=begin(f,p,vectorMode,None,vectors)
      refusalIs("invalid")(append(f,token,Chunks(0,p.chunks.toVector,Vector(Some(List(0.0,0.0,0.0)),Some(vector)))))
      seal(f,token,append(f,token,Chunks(0,p.chunks.toVector,vectors)))
      assertEquals(install(f,token).version,p.version)
    }
  }

  if(manifestCapabilities.stagedVersions && !manifestCapabilities.carriedRanges) {
    test("T4 staged-only legs refuse optional carried requests without creating a pin or appending") {
      val f=pair(); val p=projection("1","parent")
      val parentToken=prepare(f,p,vectorMode,vectors)
      val parent=install(f,parentToken)
      val child=p.copy(version="2")
      def unavailable(run: => Any): Unit = {
        val error=intercept[RetrievalError](run)
        assertEquals((error.code,error.reason),("unavailable",Some(UnavailableReason.CarriedRangesNotImplemented)))
      }
      unavailable(begin(f,child,vectorMode,Some(parent),vectors))
      val token=begin(f,child,vectorMode,None,vectors)
      unavailable(append(f,token,Carried(0,2,0)))
      assertEquals(f.unit((l,_,_) => l.stageStatus(token).appended),StageProgress.Empty)
      seal(f,token,append(f,token,Chunks(0,child.chunks.toVector,vectors)))
      install(f,token)
      drain(f,0L)
      assert(!f.hasPart(parentToken,0))
    }
  }

  if(manifestCapabilities.carriedRanges) {
    test("T4 carry translates a slice beginning inside a part, preserves its vector and ignores origin metadata") {
      val f=pair(); val p=projection("1","parent")
      val parentToken=prepare(f,p,vectorMode,vectors)
      val parent=install(f,parentToken)
      val child=projection("2","child").copy(chunks=List(p.chunks.last))
      val staged=begin(f,child,vectorMode,Some(parent),vectors.takeRight(child.chunks.size))
      val carried=append(f,staged,Carried(0,1,1))
      seal(f,staged,carried)
      val pin=install(f,staged)
      val cursor=drain(f,0L)
      assert(f.hasPart(parentToken,0))
      val carriedView=f.unit { (l,_,_) =>
        assertEquals(l.manifestRecords(None,10).map(_.head.pin),List(pin))
        assertEquals(l.rank(requested(Semantic,HybridReach.Embedded),Some(vector)).refs.map(r => (r.ordinal,r.chunkId,r.distance)),
          List((0,"two",Some(0.0))))
        val foreign=q(Lexical).copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("parent"))))
        assert(!l.visible(foreign,id))
        assertEquals(l.values(ValuesQuery(q(Lexical).scope,ValueCorpus.Publications,field,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)),
          List(ValueCount(AttributeValue("child"),1L)))
        observations(l,List(child))
      }
      val standalone=pair()
      val whole=prepare(standalone,child,vectorMode,Vector(Some(secondVector)))
      install(standalone,whole)
      assertEquals(standalone.unit((l,_,_) => observations(l,List(child))),carriedView)
      assertEquals(standalone.unit((l,_,_) => l.manifestRecords(None,10).head.digest),carried.digest)
      f.omitPiece(id,0,wholePart=false)
      assertEquals(intercept[RetrievalError](f.unit((l,_,_) => sample(l,child))).reason,Some(UnavailableReason.Incomplete))
      install(f,prepare(f,child.copy(version="3"),vectorMode,Vector(Some(secondVector))))
      drain(f,cursor)
      assert(!f.hasPart(parentToken,0))
    }

    test("T4 a child pins its immutable parent while open; a second child need not retain the origin manifest") {
      val f=pair(); val p=projection("1","parent")
      val parentToken=prepare(f,p,vectorMode,vectors)
      val parent=install(f,parentToken)
      val child=p.copy(version="2")
      val token=begin(f,child,vectorMode,Some(parent),vectors.takeRight(child.chunks.size))
      val replacing=prepare(f,p.copy(version="3"),vectorMode,vectors)
      val replacement=install(f,replacing)
      val afterPinned=drain(f,0L)
      assert(f.hasPart(parentToken,0))
      val staged=append(f,token,Carried(0,2,0))
      seal(f,token,staged)
      refusalIs("conflict")(install(f,token))
      val cursor=drain(f,afterPinned)
      assert(f.hasPart(parentToken,0)) // sealed stage holds flat edges
      f.unit((l,_,_) => l.abandonStage(token))
      val next=drain(f,cursor)
      assert(!f.hasPart(parentToken,0))
      val descendant=p.copy(version="4")
      val pinned=begin(f,descendant,vectorMode,Some(replacement),vectors)
      seal(f,pinned,append(f,pinned,Carried(0,2,0)))
      val childPin=install(f,pinned)
      val later=drain(f,next)
      assert(f.hasPart(replacing,0))
      val grand=p.copy(version="5",chunks=List(p.chunks.last))
      val last=begin(f,grand,vectorMode,Some(childPin),vectors.takeRight(1))
      seal(f,last,append(f,last,Carried(0,1,1)))
      install(f,last)
      drain(f,later)
      assert(f.hasPart(replacing,0))
      assertEquals(f.unit((l,_,_) => l.search(q(Semantic),Some(vector)).hits.map(_.chunk)),grand.chunks)
    }
  }
}
