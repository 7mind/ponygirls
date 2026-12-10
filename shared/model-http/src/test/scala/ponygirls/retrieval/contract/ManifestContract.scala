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
  private def pair(): ManifestFixture = {
    val db=backend()
    assertEquals(db.manifestCapabilities,manifestCapabilities)
    db.manifestFixture(profile,ManifestCallerRows(Some(build),true,0L,Map.empty))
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
  private def stageSpec(index: RetrievalUnit,p: SourceProjection,caller: ManifestCaller,mode: ManifestMode,parent: Option[ManifestPin]): StageSpec = {
    val at=index.incarnation(p.id)
    val incarnation=if(at.live) at else index.createIncarnation(p.id,at)(caller.get.authority.nonEmpty)
    StageSpec(p.id,incarnation,p.version,index.manifestHead(p.id),caller.get.authority.get,LexicalRule.id,mode,p.chunks.size,
      description(p),p.owners,p.admissionOwner,parent)
  }
  private def begin(f: ManifestFixture,p: SourceProjection,mode: ManifestMode,parent: Option[ManifestPin]=None): StageToken =
    f.unit((left,_,c) => left.beginStage(stageSpec(left,p,c,mode,parent))(c.get.authority))
  private def append(f: ManifestFixture,token: StageToken,part: StagePart): StageProgress = f.unit((left,_,c) => left.stagePart(token,part)(c.get.authority))
  private def seal(f: ManifestFixture,token: StageToken,progress: StageProgress): SealProgress = {
    var result=SealProgress(0,false)
    // At most one successful verification step per logical piece, plus the empty/final step.
    val steps=Iterator.range(0,progress.next+1).takeWhile(_ => !result.sealedVersion)
    steps.foreach(_ => result=f.unit((left,_,c) => left.sealStage(token,progress,result.checked)(c.get.authority)))
    assert(result.sealedVersion)
    result
  }
  private def prepare(f: ManifestFixture,p: SourceProjection,mode: ManifestMode,vs: Vector[Option[List[Double]]]): StageToken = {
    val token=begin(f,p,mode)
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
  private def observations(index: RetrievalReads,expected: Seq[SourceProjection]): Any = {
    val pages=modes.map { mode =>
      val query=q(mode)
      val queryVector=Option.when(mode!=Lexical)(vector)
      val page=index.search(query,queryVector)
      val visible=expected.map(p => index.visible(query,p.id)) -> page.hits.map(index.visible(query,_))
      val ranked=index.rank(requested(mode,HybridReach.Embedded),queryVector)
      (page.copy(hits=page.hits.map(clearPin)),visible,ranked.copy(refs=ranked.refs.map(r => r.copy(publication=r.publication.map(_ => "opaque")))))
    }
    val views=List(ValueCorpus.Heads,ValueCorpus.Publications).map { corpus =>
      val scope=q(Lexical).scope
      val request=MembersRequest(scope,corpus,Vector(MemberClause(LexicalRule.compileTerm(Vector("alpha")),Vector.empty,Vector.empty)),
        SourceOrder.Encoded,ReadDeadline.StoreDefault)
      val members=index.members(request,Vector.empty[MemberRef])((acc,m) => acc :+ m.copy(publication=m.publication.map(_ => "opaque")))
      val values=index.values(ValuesQuery(scope,corpus,field,ValueOrder.ByCount,None,None,20,ValuesBudget.Unrestricted))
      val facets=index.facets(FacetsQuery(scope,corpus,Vector(FacetField(5,field,20)),ValuesBudget.Unrestricted))
      (members,values,facets)
    }
    (pages,views,index.outstanding(expected))
  }
  private def drain(f: ManifestFixture,from: Long,maxSteps: Int): (Long,Int) = {
    var step=ManifestCollection(from,true,0)
    var parts=0
    Iterator.range(0,maxSteps).takeWhile(_ => step.progressed).foreach { _ =>
      val prior=step.next
      step=f.unit((left,_,_) => left.collectManifest(prior))
      assert(step.reclaimedParts>=0 && step.reclaimedParts<=1)
      assertEquals(step.next,if(step.progressed) prior+1 else prior)
      if(step.progressed) assertEquals(f.unit((left,_,_) => left.collectManifest(prior)),step)
      parts+=step.reclaimedParts
    }
    assert(!step.progressed,"bounded drain should reach idle")
    (step.next,parts)
  }

  if(manifestCapabilities.stagedVersions) {
    test("T4 Direct and staged versions agree on all read members at two successive installs") {
      val f=pair()
      val directFixture=fixture()
      val direct=directFixture.open(Some(profile),CandidatePolicy.candidatesPerLeg,Some(IndexingPolicy(true,allowOptIn=true,allowOptOut=true)))
      val other=projection("1","first other","other").copy(chunks=Nil)
      install(f,prepare(f,other,vectorMode,Vector.empty))
      direct.put(other)
      List("root","next").zipWithIndex.foreach { (label,i) =>
        val p=projection((i+1).toString,label)
        val token=prepare(f,p,vectorMode,vectors)
        install(f,token)
        direct.put(p)
        direct.unit { u =>
          Iterator.continually(u.claim(60,t)).takeWhile(_.nonEmpty).flatten.foreach { claim =>
            if(claim.chunks.nonEmpty) u.accept(claim,0,vectors.map(_.get).toList)
            u.publish(claim)
          }
        }
        val expected=List(p,other,p.copy(id="missing"))
        assertEquals(f.unit((left,_,_) => observations(left,expected)),direct.read(observations(_,expected)))
      }
    }

    test("T4 draft appends and seal never leak; install swaps the complete version") {
      val f=pair()
      val old=projection("1","older"); val p=projection("2","newer")
      val root=prepare(f,old,vectorMode,vectors)
      install(f,root)
      val oldState=f.unit((left,_,_) => observations(left,List(old,p.copy(id="unknown"))))
      val oldHit=f.unit((left,_,_) => left.search(q(Lexical),None).hits.head)
      val token=begin(f,p,vectorMode)
      val first=append(f,token,Chunks(0,Vector(p.chunks.head),vectors.take(1)))
      assertEquals(first.next,1)
      val last=append(f,token,Chunks(1,Vector(p.chunks.last),vectors.drop(1)))
      val step=f.unit((left,_,c) => left.sealStage(token,last,0)(c.get.authority))
      assertEquals(step,SealProgress(1,false))
      assertEquals(f.unit((left,_,_) => observations(left,List(old,p.copy(id="unknown")))),oldState)
      assertEquals(f.unit((l,_,_) => l.stageStatus(token)),StageStatus(last,Some(step),None))
      seal(f,token,last)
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
      val token=begin(f,p,vectorMode)
      refusalIs("incomplete-generation")(install(f,token))
      val partial=append(f,token,Chunks(0,Vector(p.chunks.head),Vector(None)))
      refusalIs("incomplete-generation")(f.unit((l,_,c) => l.sealStage(token,partial,0)(c.get.authority)))
      val full=append(f,token,Chunks(1,Vector(p.chunks.last),vectors.drop(1)))
      refusalIs("incomplete-generation")(f.unit((l,_,c) => l.sealStage(token,full.copy(digest="different"),0)(c.get.authority)))
      refusalIs("incomplete-generation")(f.unit((l,_,c) => l.sealStage(token,full,0)(c.get.authority)))
      refusalIs("incomplete-generation")(install(f,token))
      assertEquals(f.unit((l,r,c) => (l.manifestHead(id),r.manifestHead(id),c.get.rows)),(None,None,Map.empty))
    }

    test("T4 seal verifies exact unique ids across leaves") {
      val f=pair(); val p=projection("1","duplicate")
      val token=begin(f,p,vectorMode)
      append(f,token,Chunks(0,Vector(p.chunks.head),vectors.take(1)))
      val full=append(f,token,Chunks(1,Vector(p.chunks.last.copy(id=p.chunks.head.id)),vectors.drop(1)))
      val first=f.unit((l,_,c) => l.sealStage(token,full,0)(c.get.authority))
      refusalIs("incomplete-generation")(f.unit((l,_,c) => l.sealStage(token,full,first.checked)(c.get.authority)))
      refusalIs("incomplete-generation")(install(f,token))
    }

    test("T4 replay of part, seal and still-current install is exact and cannot overwrite describe") {
      val f=pair(); val p=projection("1","first")
      val token=begin(f,p,vectorMode)
      val part=Chunks(0,p.chunks.toVector,vectors)
      val progress=append(f,token,part)
      assertEquals(append(f,token,part),progress)
      refusalIs("conflict")(append(f,token,Chunks(0,Vector(p.chunks.head,p.chunks.last.copy(text="changed")),vectors)))
      val checked=seal(f,token,progress)
      assertEquals(f.unit((l,_,c) => l.sealStage(token,progress,0)(c.get.authority)),checked)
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
        val token=r.beginStage(stageSpec(r,p,c,vectorMode,None))(c.get.authority)
        (token,r.stagePart(token,Chunks(0,p.chunks.toVector,vectors))(c.get.authority))
      }
      f.unit { (l,r,c) =>
        r.sealStage(right,rightProgress,0)(c.get.authority)
        assert(l.manifestHead(id).isEmpty && r.manifestHead(id).isEmpty)
        l.installStage(one)(c.get.authority); r.installStage(right)(c.get.authority)
        c.set(c.get.copy(rows=Map(one.incarnation -> "first")))
        assertEquals((l.manifestHead(id).get.pin.version,r.manifestHead(id).get.pin.version),("1","1"))
      }
      val two=prepare(f,next,vectorMode,vectors)
      val bad=f.unit { (_,r,c) =>
        val token=r.beginStage(stageSpec(r,next,c,vectorMode,None))(c.get.authority)
        val progress=r.stagePart(token,Chunks(0,next.chunks.toVector,vectors))(c.get.authority)
        r.sealStage(token,progress,0)(c.get.authority)
        r.describe(id,"1",Vector.empty,p.audience,true,false,None)
        token
      }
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
      refusalIs("conflict")(install(f,one))
    }

    test("T4 the account guard fences consent withdrawal, off-on changes and a retired claim at the switch") {
      val f=pair(); val p=projection("1","base"); val next=projection("2","next")
      install(f,prepare(f,p,vectorMode,vectors))
      val token=prepare(f,next,vectorMode,vectors)
      val right=f.unit { (_,r,c) =>
        val right=r.beginStage(stageSpec(r,p,c,ManifestMode.WordsOnly,None))(c.get.authority)
        val progress=r.stagePart(right,Chunks(0,p.chunks.toVector,Vector(None,None)))(c.get.authority)
        r.sealStage(right,progress,0)(c.get.authority)
        r.installStage(right)(c.get.authority)
      }
      def snapshot = f.unit((l,r,c) => (l.manifestRecords(None,10),r.manifestRecords(None,10),c.get))
      def attempt(): Unit = {
        val before=snapshot
        refusalIs("stale-claim")(f.unit { (l,r,c) =>
          r.describe(id,"1",Vector.empty,Set.empty,true,false,None)
          c.set(c.get.copy(rows=Map(token.incarnation -> "uncommitted")))
          l.installStage(token)(c.get.authority)
        })
        assertEquals(snapshot,before)
        assertEquals(snapshot._2.head.head.pin,right)
      }
      f.unit((_,_,c) => c.set(c.get.copy(allowed=false,policyEpoch=1L)))
      attempt()
      f.unit((_,_,c) => c.set(c.get.copy(allowed=true,policyEpoch=2L)))
      attempt()
      val retired=prepare(f,projection("3","retired"),vectorMode,vectors)
      f.unit((_,_,c) => c.set(c.get.copy(authority=Some(build.copy(claim=Some("lease-2"))))))
      val before=snapshot
      refusalIs("stale-claim")(install(f,retired)); assertEquals(snapshot,before)
    }

    test("T4 WordsOnly withdraws the vector head, remains installed and eligible for Every, and has no job") {
      val f=pair(); val p=projection("1","with vectors"); val next=projection("2","words only")
      install(f,prepare(f,p,vectorMode,vectors))
      val words=install(f,prepare(f,next,ManifestMode.WordsOnly,Vector(None,None)))
      f.unit { (l,_,_) =>
        val nearest=l.search(q(Semantic),Some(vector))
        assertEquals((nearest.hits,nearest.pending),(Nil,0L))
        assert(!l.visible(q(Semantic),id))
        assert(l.visible(q(Lexical),id))
        assertEquals(l.search(q(Lexical),None).hits.map(_.generation),List(words.id))
        val all=l.rank(requested(Hybrid,HybridReach.Every),Some(vector))
        assertEquals(all.refs.map(r => (r.publication,r.distance)),List.fill(2)((Some(words.id),None)))
        assertEquals(l.rank(requested(Hybrid,HybridReach.Embedded),Some(vector)).refs,Nil)
        assertEquals(l.values(ValuesQuery(q(Lexical).scope,ValueCorpus.Publications,field,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)),
          List(ValueCount(AttributeValue("words only"),1L)))
        assertEquals(l.claim(60,t),None)
      }
    }

    test("T4 abandoning empty, partially written, frozen and sealed drafts never publishes one") {
      val f=pair()
      val p=projection("1","live")
      val live=prepare(f,p,vectorMode,vectors)
      install(f,live)
      refusalIs("conflict")(f.unit((l,_,_) => l.abandonStage(live)))
      (0 to 3).foreach { step =>
        val draft=projection(s"draft-$step","draft")
        val token=begin(f,draft,vectorMode)
        if(step>=1) {
          append(f,token,Chunks(0,Vector(draft.chunks.head),vectors.take(1)))
          if(step>=2) {
            val progress=append(f,token,Chunks(1,Vector(draft.chunks.last),vectors.drop(1)))
            if(step==2) assertEquals(f.unit((l,_,c) => l.sealStage(token,progress,0)(c.get.authority)),SealProgress(1,false))
            else seal(f,token,progress)
          }
        }
        f.unit((l,_,_) => l.abandonStage(token))
        f.unit((l,_,_) => l.abandonStage(token))
        refusalIs("stale-claim")(append(f,token,Chunks(0,Vector(draft.chunks.head),vectors.take(1))))
      }
      val (cursor,reclaimed)=drain(f,0L,30)
      assertEquals(reclaimed,5)
      assertEquals(f.unit((l,_,_) => l.collectionCheckpoint),cursor)
      assertEquals(f.unit((l,_,_) => sample(l,p).map(_.chunkId)),p.chunks.map(_.id).toVector)
      val other=projection("2","replacement")
      val replacement=prepare(f,other,vectorMode,vectors)
      assertEquals(drain(f,cursor,10),(cursor,0)) // an open stage still names its part
      install(f,replacement)
      assertEquals(drain(f,cursor,10)._2,1)
    }

    test("T4 purge during staging and after install fences the old incarnation without touching recreation") {
      val f=pair(); val p=projection("1","old")
      val open=begin(f,p,vectorMode)
      append(f,open,Chunks(0,p.chunks.toVector,vectors))
      val leftBefore=f.unit((l,_,_) => l.incarnation(id))
      f.unit { (l,r,c) =>
        val right=r.beginStage(stageSpec(r,p,c,vectorMode,None))(c.get.authority)
        val progress=r.stagePart(right,Chunks(0,p.chunks.toVector,vectors))(c.get.authority)
        r.sealStage(right,progress,0)(c.get.authority)
        r.installStage(right)(c.get.authority)
        c.set(c.get.copy(rows=Map(leftBefore -> "old service data")))
      }
      def purge(expected: Incarnation): Unit = f.unit { (l,r,c) =>
        l.purgeManifest(id,expected); r.purgeManifest(id,expected)
        c.set(c.get.copy(rows=c.get.rows-expected))
      }
      purge(leftBefore); purge(leftBefore)
      assertEquals(f.unit((l,r,c) => (l.manifestRecords(None,10),r.manifestRecords(None,10),c.get.rows)),(Nil,Nil,Map.empty))
      refusalIs("stale-claim")(append(f,open,Chunks(0,p.chunks.toVector,vectors)))
      refusalIs("conflict")(f.unit((l,_,_) => l.createIncarnation(id,Incarnation.Initial)(true)))
      val p2=projection("1","recreated") // version labels can be reused in a new incarnation
      val current=prepare(f,p2,vectorMode,vectors)
      val oldPin=install(f,current)
      val oldHit=f.unit((l,_,_) => l.search(q(Lexical),None).hits.head)
      f.unit((l,_,_) => l.purgeManifest(id,current.incarnation))
      refusalIs("stale-claim")(install(f,current))
      refusalIs("stale-claim")(f.unit((l,_,_) => l.stageStatus(current)))
      val newest=prepare(f,p2,vectorMode,vectors)
      val pin=install(f,newest)
      assertNotEquals(pin,oldPin)
      f.unit((_,_,c) => c.set(c.get.copy(rows=Map(newest.incarnation -> "recreated service data"))))
      refusalIs("stale-claim")(purge(current.incarnation))
      drain(f,0L,20)
      f.unit { (l,_,c) =>
        assert(!l.visible(q(Lexical),oldHit))
        assertEquals(sample(l,p2).map(_.chunkId),p2.chunks.map(_.id).toVector)
        assertEquals(c.get.rows,Map(newest.incarnation -> "recreated service data"))
      }
    }

    test("T4 layout and lexical binding refuse incompatible writes; invalid vectors cannot stage") {
      val f=pair(); val p=projection("1","root")
      refusalIs("config")(f.unit((l,_,_) => l.put(p)))
      f.unit((l,_,c) => assertNotEquals(l.createIncarnation(id,Incarnation.Initial)(c.get.authority.nonEmpty),Incarnation.Initial))
      refusalIs("config")(f.unit { (l,_,c) =>
        val s=stageSpec(l,p,c,vectorMode,None)
        l.beginStage(s.copy(rule=s.rule.copy(specSha256="other")))(c.get.authority)
      })
      val token=begin(f,p,vectorMode)
      refusalIs("invalid")(append(f,token,Chunks(0,p.chunks.toVector,Vector(Some(List(0.0,0.0,0.0)),Some(vector)))))
      seal(f,token,append(f,token,Chunks(0,p.chunks.toVector,vectors)))
      assertEquals(install(f,token).version,p.version)
    }
  }

  if(manifestCapabilities.carriedRanges) {
    test("T4 carry translates a slice beginning inside a part, preserves its vector and ignores origin metadata") {
      val f=pair(); val p=projection("1","parent")
      val parent=install(f,prepare(f,p,vectorMode,vectors))
      val child=projection("2","child").copy(chunks=List(p.chunks.last))
      val staged=begin(f,child,vectorMode,Some(parent))
      val carried=append(f,staged,Carried(0,1,1))
      seal(f,staged,carried)
      val pin=install(f,staged)
      val (cursor,reclaimed)=drain(f,0L,10)
      assertEquals(reclaimed,0)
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
      install(f,prepare(f,child.copy(version="3"),vectorMode,Vector(Some(secondVector))))
      assertEquals(drain(f,cursor,10)._2,1)
    }

    test("T4 a child pins its immutable parent while open; a second child need not retain the origin manifest") {
      val f=pair(); val p=projection("1","parent")
      val parent=install(f,prepare(f,p,vectorMode,vectors))
      val child=p.copy(version="2")
      val token=begin(f,child,vectorMode,Some(parent))
      val replacing=prepare(f,p.copy(version="3"),vectorMode,vectors)
      val replacement=install(f,replacing)
      assertEquals(drain(f,0L,10),(0L,0))
      val staged=append(f,token,Carried(0,2,0))
      seal(f,token,staged)
      refusalIs("conflict")(install(f,token))
      val (cursor,parts)=drain(f,0L,10)
      assertEquals(parts,0) // the sealed stage now holds flat edges
      f.unit((l,_,_) => l.abandonStage(token))
      val (next,old)=drain(f,cursor,10)
      assertEquals(old,1)
      val descendant=p.copy(version="4")
      val pinned=begin(f,descendant,vectorMode,Some(replacement))
      seal(f,pinned,append(f,pinned,Carried(0,2,0)))
      val childPin=install(f,pinned)
      val (later,kept)=drain(f,next,10)
      assertEquals(kept,0)
      val grand=p.copy(version="5",chunks=List(p.chunks.last))
      val last=begin(f,grand,vectorMode,Some(childPin))
      seal(f,last,append(f,last,Carried(0,1,1)))
      install(f,last)
      assertEquals(drain(f,later,10)._2,0)
      assertEquals(f.unit((l,_,_) => l.search(q(Semantic),Some(vector)).hits.map(_.chunk)),grand.chunks)
    }
  }
}
