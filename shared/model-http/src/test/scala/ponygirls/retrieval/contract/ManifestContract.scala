package ponygirls.retrieval.contract

import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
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
  private def describeStage(index: RetrievalUnit,p: SourceProjection,caller: ManifestCaller): DescriptionToken = {
    val at=index.incarnation(p.id)
    val incarnation=if(at.live) at else index.createIncarnation(p.id,at)(caller.get.authority.nonEmpty)
    index.beginDescription(DescriptionSpec(p.id,incarnation,DescriptionTarget.Install(p.version,index.manifestHead(p.id),p.owners),
      UUID.randomUUID().toString,description(p).copy(attributes=Vector.empty),p.attributes.size))
  }
  private def namedStage(index: RetrievalUnit,p: SourceProjection,caller: ManifestCaller,mode: ManifestMode,
    parent: Option[ManifestPin],content: StageProgress,root: DescriptionToken): StageSpec =
    StageSpec(p.id,root.incarnation,p.version,index.manifestHead(p.id),caller.get.authority.get,LexicalRule.id,mode,p.chunks.size,
      root,p.owners,p.admissionOwner,parent,content.digest,None)
  private def stageSpec(index: RetrievalUnit,p: SourceProjection,caller: ManifestCaller,mode: ManifestMode,
    parent: Option[ManifestPin],content: StageProgress): StageSpec = {
    val root=describeStage(index,p,caller)
    if(p.attributes.nonEmpty) index.appendDescription(root,0,p.attributes)
    namedStage(index,p,caller,mode,parent,content,root)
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
  private def rolledBackSwitch(code: String)(work: ((() => Any) => Unit) => Unit): Unit = {
    var observed=false
    try work { offending =>
      refusalIs(code)(offending())
      observed=true
    } catch {
      case error: RetrievalError => assert(error.code==code || error.code=="rollback-only",s"unexpected unit refusal: ${error.code}")
    }
    assert(observed,"the offending call must refuse before the unit ends")
  }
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

  test("D3 restricted Manifest word reach includes WordsOnly only on Every, never a sealed draft") {
    val f=pair(3)
    val active=projection("v1","base","a")
    val words=projection("w1","lantern","w")
    val draft=projection("next","lantern lantern","draft")
    val outsider=projection("x1","lantern lantern lantern","outside")
    val a=install(f,prepare(f,active,vectorMode,vectors))
    val w=install(f,prepare(f,words,ManifestMode.WordsOnly,Vector(None,None)))
    prepare(f,draft,vectorMode,vectors)
    install(f,prepare(f,outsider,vectorMode,vectors))
    val r=requested(Hybrid,HybridReach.Every).copy(plan=Some(LexicalRule.compileWeb("lantern")),sourceOrder=SourceOrder.Utf8,
      restriction=Some(RankRestriction.of(List(active.id,words.id,draft.id))))
    val near=RankedRef("a","v1",Some(a.id),1,"two",false,0L,Some(0.0),1d/61,1)
    val far=RankedRef("a","v1",Some(a.id),0,"one",false,0L,Some(2.0),1d/62,2)
    val first=RankedRef("w","w1",Some(w.id),0,"one",true,1L,None,1d/61,1)
    val second=first.copy(ordinal=1,chunkId="two",score=1d/62,placeInSource=2)
    f.unit { (l,_,_) =>
      assertEquals(l.rank(r,Some(vector)),Ranked(List(near,far,first,second),2L,CountScope.CandidateWindow,Some(6L),Some(2L)))
      assertEquals(l.rank(r.copy(reach=HybridReach.Embedded),Some(vector)),
        Ranked(List(near,far),1L,CountScope.CandidateWindow,Some(6L),Some(2L)))
    }
  }

  test("D3 Completed counts only the restricted installs and still refuses a missing required vector") {
    val f=pair(4)
    val intact=projection("ok-1","intact","ok")
    val corrupt=projection("bad-1","missing","bad")
    val pin=install(f,prepare(f,intact,vectorMode,vectors))
    install(f,prepare(f,corrupt,vectorMode,vectors))
    f.omitPiece(corrupt.id,1,wholePart=false)
    def read(ids: String*) = f.unit((l,_,_) => l.rank(requested(Semantic,HybridReach.Embedded).copy(
      restriction=Some(RankRestriction.of(ids))),Some(vector)))
    val near=RankedRef("ok","ok-1",Some(pin.id),1,"two",false,0L,Some(0.0),1.0,1)
    val far=RankedRef("ok","ok-1",Some(pin.id),0,"one",false,0L,Some(2.0),-1.0,2)
    assertEquals(read("ok"),Ranked(List(near,far),1L,CountScope.CandidateWindow,Some(4L),Some(2L)))
    val e=intercept[RetrievalError](read("ok","bad"))
    assertEquals((e.code,e.reason),("unavailable",Some(UnavailableReason.Incomplete)))
  }

  private val idleBacklog=CollectionBacklog(0L,None,None)
  private def backlog(f: ManifestFixture): CollectionBacklog = f.unit((l,_,_) => l.collectionBacklog)
  private def bracketed(f: ManifestFixture)(write: => Unit)(origin: => Option[Instant]): Instant = {
    val before=f.storeTime()
    write
    val after=f.storeTime()
    val at=origin.getOrElse(fail("expected a retirement origin"))
    assert(!at.isBefore(before) && !at.isAfter(after),s"$at is outside the store-clock bracket [$before, $after]")
    at
  }

  if(manifestCapabilities.collectionBacklog) {
    test("T4 collection backlog is empty when idle") {
      val f=pair()
      f.unit { (l,_,_) =>
        val cursor=l.collectionCheckpoint
        assertEquals(l.collectionBacklog,idleBacklog)
        assertEquals(l.collectionBacklog,idleBacklog)
        assertEquals(l.collectionCheckpoint,cursor)
      }
      refusalIs("config")(fixture(None).index.unit(_.collectionBacklog))
    }

    test("T4 collection backlog keeps a replacement's origin when it requeues") {
      val f=pair()
      val prior=prepare(f,projection("1","old"),vectorMode,vectors)
      install(f,prior)
      val replacement=prepare(f,projection("2","new"),vectorMode,vectors)
      assertEquals(backlog(f),idleBacklog)
      val at=bracketed(f) { install(f,replacement); () }(backlog(f).oldest)
      val initial=backlog(f)
      assert(initial.items>0)
      assertEquals(initial.oldestPurge,None)
      var cursor=f.unit((l,_,_) => l.collectionCheckpoint)
      var pending=initial
      var steps=0
      Iterator.range(0,f.maxCollectionSteps).takeWhile(_ => pending.items>0).foreach { _ =>
        val step=f.unit((l,_,_) => l.collectManifest(cursor))
        assert(step.progressed)
        cursor=step.next
        steps+=1
        pending=backlog(f)
        if(pending.items>0) {
          assertEquals(pending.oldest,Some(at))
          assertEquals(pending.oldestPurge,None)
        }
      }
      assert(steps>1,"a retirement should take more than one step")
      assertEquals(pending,idleBacklog)
      assert(!f.hasPart(prior,0))
      assert(f.hasPart(replacement,0))
    }

    test("T4 collection backlog carries the purge origin through derived work") {
      val f=pair()
      val p=projection("1","parent")
      val parent=prepare(f,p,vectorMode,vectors)
      val pin=install(f,parent)
      val child=begin(f,p.copy(version="2"),vectorMode,Option.when(manifestCapabilities.carriedRanges)(pin),vectors)
      append(f,child,Chunks(0,Vector(p.chunks.head),vectors.take(1)))
      append(f,child,Chunks(1,Vector(p.chunks.last),vectors.drop(1)))
      assertEquals(backlog(f),idleBacklog)
      val at=bracketed(f)(f.purge(id,parent.incarnation,both=false))(backlog(f).oldestPurge)
      val detached=backlog(f)
      assert(detached.items>0)
      assertEquals(detached.oldest,Some(at))
      assertEquals(detached.oldestPurge,Some(at))
      f.purge(id,parent.incarnation,both=false)
      assertEquals(backlog(f),detached)
      var cursor=f.unit((l,_,_) => l.collectionCheckpoint)
      var pending=backlog(f)
      Iterator.range(0,f.maxCollectionSteps).takeWhile(_ => pending.items>0).foreach { _ =>
        assertEquals(pending.oldest,Some(at))
        assertEquals(pending.oldestPurge,Some(at))
        val step=f.unit((l,_,_) => l.collectManifest(cursor))
        assert(step.progressed)
        cursor=step.next
        pending=backlog(f)
      }
      assertEquals(pending,idleBacklog)
      assert(!f.hasPart(parent,0) && !f.hasPart(child,0) && !f.hasPart(child,1))
    }

    test("T4 collection backlog keeps the purge origin while empty-detach discovery is queued") {
      val f=pair()
      val life=f.unit((l,_,_) => l.createIncarnation(id,Incarnation.Initial)(true))
      val at=bracketed(f)(f.purge(id,life,both=false))(backlog(f).oldestPurge)
      def assertPurgeOrigin(pending: CollectionBacklog): Unit = {
        assert(pending.items>0)
        assertEquals(pending.oldest,Some(at))
        assertEquals(pending.oldestPurge,Some(at))
      }
      assertPurgeOrigin(backlog(f))
      val cursor=f.unit((l,_,_) => l.collectionCheckpoint)
      val step=f.unit((l,_,_) => l.collectManifest(cursor))
      assert(step.progressed)
      val pending=backlog(f)
      if(pending.items==0) assertEquals(pending,idleBacklog) else assertPurgeOrigin(pending)
      drain(f,step.next)
      assertEquals(backlog(f),idleBacklog)
    }

    test("T4 collection backlog distinguishes an earlier replacement from a purge") {
      val f=pair()
      val old=prepare(f,projection("1","old"),vectorMode,vectors)
      install(f,old)
      val replacement=prepare(f,projection("2","new"),vectorMode,vectors)
      val replacedAt=bracketed(f) { install(f,replacement); () }(backlog(f).oldest)
      val purgedAt=bracketed(f)(f.purge(id,old.incarnation,both=false))(backlog(f).oldestPurge)
      assert(replacedAt.isBefore(purgedAt))
      assertEquals(backlog(f).oldest,Some(replacedAt))
    }

    test("T4 collection backlog is independent across namespaces") {
      val f=pair()
      val life=f.unit((l,_,_) => l.createIncarnation(id,Incarnation.Initial)(true))
      f.purge(id,life,both=false)
      val left=backlog(f)
      assert(left.items>0 && left.oldestPurge.nonEmpty)
      f.unit { (l,r,_) =>
        assertEquals(r.collectionBacklog,idleBacklog)
        r.purgeManifest(id,r.createIncarnation(id,Incarnation.Initial)(true))
        assertEquals(l.collectionBacklog,left)
      }
      val right=f.unit((_,r,_) => r.collectionBacklog)
      assert(right.items>0 && right.oldestPurge.nonEmpty)
      drain(f,0L)
      assertEquals(f.unit((l,r,_) => (l.collectionBacklog,r.collectionBacklog)),(idleBacklog,right))
    }
  }

  private def declaredPieceLimit: Int =
    if(manifestCapabilities.raisedPieceLimit) RetrievalUnit.MaxManifestPieces else RetrievalUnit.MaxSourceChunks
  private def countedHeader(f: ManifestFixture,p: SourceProjection,mode: ManifestMode): StageSpec = f.unit { (l,_,c) =>
    // The test supplies only a declaration; it must never try to seal this version.
    val root=describeStage(l,p,c)
    val content=StageProgress(declaredPieceLimit,RetrievalChecks.hash("header-only declaration"))
    namedStage(l,p,c,mode,None,content,root).copy(chunkCount=content.next)
  }
  private def assertHeaderOnly(f: ManifestFixture,token: StageToken,partStart: Int): Unit = {
    f.unit { (l,_,_) =>
      assertEquals(l.stageStatus(token),StageStatus(StageProgress.Empty,None,None))
      assertEquals(l.manifestHead(token.source),None)
    }
    assert(!f.hasPart(token,0))
    assert(!f.hasPart(token,partStart))
  }

  test("T4 Direct still refuses a source with 100,001 chunks without writing it") {
    assertEquals(RetrievalUnit.MaxSourceChunks,100000)
    val f=fixture(None)
    val source=projection("1","oversized").copy(chunks=List.tabulate(RetrievalUnit.MaxSourceChunks+1)(i => piece(i.toString,"direct")))
    val before=f.held
    refusalIs("invalid")(f.index.put(source))
    assertEquals(f.held,before)
  }

  if(manifestCapabilities.stagedVersions) {
    test("T4 begin accepts the piece limit and refuses an oversized stage before probing authority") {
      val f=pair()
      val p=projection("1","begin-bound").copy(chunks=Nil,attributes=Vector.empty)
      val spec=countedHeader(f,p,ManifestMode.WordsOnly)
      val authorityCalls=new AtomicInteger
      def open(s: StageSpec): StageToken = f.unit((l,_,c) => l.beginStage(s) { authorityCalls.incrementAndGet(); c.get.authority })
      refusalIs("invalid")(open(spec.copy(chunkCount=spec.chunkCount+1)))
      assertEquals(authorityCalls.get(),0)
      // A refused begin neither binds the immutable version nor assigns its metadata root.
      val token=open(spec)
      assert(authorityCalls.get()>0)
      assertEquals(open(spec),token)
      assertHeaderOnly(f,token,spec.chunkCount-1)
      assert(!f.hasDescriptionPage(spec.description,0))
    }

    if(manifestCapabilities.raisedPieceLimit) test("T4 final leaf fits the declared piece limit but an extra slot or a wrapped end does not") {
      val f=pair()
      val p=projection("1","leaf-bound").copy(chunks=Nil,attributes=Vector.empty)
      val spec=countedHeader(f,p,ManifestMode.WordsOnly)
      val token=f.unit((l,_,c) => l.beginStage(spec)(c.get.authority))
      val leafSize=1024
      val last=(spec.chunkCount-1)/leafSize*leafSize
      def offer(first: Int,count: Int): StageProgress =
        append(f,token,Chunks(first,Vector.tabulate(count)(i => piece(i.toString,"tail")),Vector.fill(count)(None)))
      // A valid range reaches the dense-prefix check, but no preceding leaves have been written.
      refusalIs("conflict")(offer(last,spec.chunkCount-last))
      refusalIs("invalid")(offer(last+1,spec.chunkCount-last))
      refusalIs("invalid")(offer(Int.MaxValue,2))
      assertHeaderOnly(f,token,last)
    }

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
      // No component here lies halfway between two single-precision numbers: there a store's Direct conversion and a
      // Manifest version's stored component may differ, and the layouts may order a near-tie differently (T4.md).
      List(
        "same angle" -> Vector(Some(List(1.0,0.1,0.0)),Some(List(10.0,1.0,0.0)))
      ).foreach { (label,near) =>
        val angle=corpus("1",label,"angle")
        install(f,prepare(f,angle,vectorMode,near))
        direct.put(angle)
        direct.unit { u =>
          val claim=u.claim(60,t).get
          u.accept(claim,0,near.map(_.get).toList)
          u.publish(claim)
        }
        val angleRank=requested(Semantic,HybridReach.Embedded).copy(perSource=1,
          scope=q(Semantic).copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue(label)))).scope)
        def winner(r: RetrievalReads): Int = r.rank(angleRank,Some(vector)).refs.head.ordinal
        assertEquals(f.unit((l,_,_) => winner(l)),direct.read(winner),label)
        f.unit((l,_,_) => l.purgeManifest(angle.id,l.incarnation(angle.id)))
        direct.purge(angle.id)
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
      def state = f.unit((l,r,c) => (l.manifestHead(id),r.manifestHead(id),c.get,
        List(l.stageStatus(one).installed,l.stageStatus(two).installed,r.stageStatus(right).installed,r.stageStatus(bad).installed)))
      val before=state
      rolledBackSwitch("conflict") { refuse =>
        f.unit { (l,r,c) =>
          l.installStage(two)(c.get.authority)
          c.set(c.get.copy(rows=Map(one.incarnation -> "not committed")))
          // Catching the refusal cannot commit a partial switch.
          refuse(() => r.installStage(bad)(c.get.authority))
        }
      }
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
      val (right,progress)=f.unit { (_,r,c) =>
        val token=r.beginStage(stageSpec(r,p,c,vectorMode,None,declared(p,vectors)))(c.get.authority)
        (token,r.stagePart(token,Chunks(0,p.chunks.toVector,vectors))(c.get.authority))
      }
      seal(f,right,progress,right=true)
      f.unit((_,r,c) => r.installStage(right)(c.get.authority))
      def snapshot = f.unit((l,r,c) => (l.manifestHead(id),r.manifestHead(id),l.stageStatus(candidate).installed,r.stageStatus(right).installed,c.get.rows))
      val before=snapshot
      val oldClaim=WorkClaim("old",id,"old",0L,0L,"run",profile.id,Nil,1)
      List[(String,RetrievalUnit => Unit)](
        "invalid" -> (_.setAdmissionEnabled("",true)),
        "stale-claim" -> (u => { u.publish(oldClaim); () })
      ).foreach { (code,offending) =>
        rolledBackSwitch(code) { refuse =>
          f.unit { (l,r,c) =>
            l.installStage(candidate)(c.get.authority)
            c.set(c.get.copy(rows=Map(candidate.incarnation -> "uncommitted")))
            refuse(() => offending(r))
          }
        }
        assertEquals(snapshot,before)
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

    test("T4 mixed WordsOnly and Vectors agrees with Direct except for the explicit WordsOnly installation") {
      val f=pair(); val p=projection("1","with vectors"); val next=projection("2","words only")
      install(f,prepare(f,p,vectorMode,vectors))
      val neighbor=projection("1","vector neighbor","neighbor")
      val vectorPin=install(f,prepare(f,neighbor,vectorMode,vectors))
      val words=install(f,prepare(f,next,ManifestMode.WordsOnly,Vector(None,None)))
      val directFixture=fixture()
      val direct=directFixture.open(Some(profile),CandidatePolicy.candidatesPerLeg,Some(IndexingPolicy(true,allowOptIn=true,allowOptOut=true)))
      direct.put(neighbor)
      direct.unit { u =>
        val claim=u.claim(60,t).get
        u.accept(claim,0,vectors.map(_.get).toList)
        u.publish(claim)
      }
      direct.put(next)
      val draft=direct.unit(_.claim(60,t)).get
      def underDirect[A](read: RetrievalReads => A): A = direct.read(read)
      f.unit { (l,_,_) =>
        modes.foreach { mode =>
          val query=q(mode)
          val v=Option.when(mode!=Lexical)(vector)
          val expected=underDirect(_.search(query,v))
          val actual=l.search(query,v)
          val pins=actual.hits.map(hit => hit.id -> hit.generation).toMap
          if(mode==Semantic) assertEquals(pins,Map(neighbor.id -> vectorPin.id))
          if(mode==Lexical) assertEquals(pins,Map(neighbor.id -> vectorPin.id,id -> words.id))
          assertEquals(actual.copy(hits=actual.hits.map(clearPin)),expected.copy(hits=expected.hits.map(clearPin),pending=0L))
          assertEquals(expected.pending,if(mode==Lexical) 0L else 1L)
          assertEquals(List(id,neighbor.id).map(l.visible(query,_)),underDirect(r => List(id,neighbor.id).map(r.visible(query,_))))
          assertEquals(actual.hits.map(l.visible(query,_)),underDirect(r => expected.hits.map(r.visible(query,_))))
          def rank(r: RetrievalReads): Ranked = {
            val page=r.rank(requested(mode,HybridReach.Embedded),v)
            page.copy(refs=page.refs.map(ref => ref.copy(publication=ref.publication.map(_ => "opaque"))))
          }
          assertEquals(rank(l),underDirect(rank))
        }
        val every=requested(Hybrid,HybridReach.Every)
        val all=l.rank(every,Some(vector))
        assertEquals(all.refs.filter(_.source==id).map(r => (r.publication,r.distance)),List.fill(2)((Some(words.id),None)))
        assertEquals(all.refs.filterNot(_.source==id).flatMap(_.publication).toSet,Set(vectorPin.id))
        assertEquals(underDirect(_.rank(every,Some(vector))).refs.map(_.source).toSet,Set(neighbor.id))
        val scope=q(Lexical).scope
        List(ValueCorpus.Heads,ValueCorpus.Publications).foreach { corpus =>
          val request=MembersRequest(scope,corpus,Vector(MemberClause(LexicalRule.compileTerm(Vector("alpha")),Vector.empty,Vector.empty)),
            SourceOrder.Encoded,ReadDeadline.StoreDefault)
          def members(r: RetrievalReads): Vector[MemberRef] = r.members(request,Vector.empty[MemberRef]) { (held,m) =>
            held :+ m.copy(publication=m.publication.map(_ => "opaque"))
          }
          val valueQuery=ValuesQuery(scope,corpus,field,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)
          val facetQuery=FacetsQuery(scope,corpus,Vector(FacetField(5,field,10)),ValuesBudget.Unrestricted)
          val memberRows=underDirect(members)
          val valueRows=underDirect(_.values(valueQuery))
          val facetRows=underDirect(_.facets(facetQuery))
          if(corpus==ValueCorpus.Heads) {
            assertEquals(members(l),memberRows)
            assertEquals(l.values(valueQuery),valueRows)
            assertEquals(l.facets(facetQuery),facetRows)
          } else {
            assertEquals(memberRows.map(_.source),Vector(neighbor.id))
            assertEquals(members(l).filterNot(_.source==id),memberRows)
            assertEquals(members(l).filter(_.source==id),Vector(MemberRef(id,next.version,Some("opaque"),Vector(MemberMatch(0,0,next.chunks.head.id)))))
            val value=AttributeValue("words only")
            assertEquals(l.values(valueQuery),valueRows :+ ValueCount(value,1L))
            assertEquals(l.facets(facetQuery),facetRows :+ FacetValueCount(5,2,value,1L))
          }
        }
        assertEquals(l.outstanding(List(next,neighbor)),underDirect(_.outstanding(List(next,neighbor))))
        assertEquals(l.claim(60,t),None)
        assertEquals(underDirect(_.accepted(draft,0,1)),None)
        underDirect(_.requireCurrent(draft))
      }
      refusalIs("stale-claim")(f.unit((l,_,_) => l.accepted(draft,0,1)))
      refusalIs("stale-claim")(f.unit((l,_,_) => l.requireCurrent(draft)))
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
        DescriptionSpec(id,right.incarnation,DescriptionTarget.Refresh(r.manifestHead(id).get),"refresh",description(p).copy(attributes=Vector.empty),pairs.size)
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

    test("T4 first and replacement installs publish whole multi-page metadata roots, then reclaim retired pages") {
      val f=pair()
      val perField=200 // Below the public value/facet page bound so every bucket can be asserted.
      val total=f.descriptionPagePairs+1
      def projected(version: String): SourceProjection = projection(version,version).copy(attributes=
        Vector.tabulate(total) { i => ProjectionAttribute(AttributeKey.parse(s"field-${i/perField}"),AttributeValue(s"$version-$i")) }
          .sorted(using ProjectionAttribute.ordering))
      val first=projected("1"); val second=projected("2"); val abandoned=projected("3")
      def see(expected: Option[SourceProjection],other: SourceProjection): Unit = f.unit { (l,_,_) =>
        val scope=q(Lexical).scope
        assertEquals(l.manifestHead(id).map(_.pin.version),expected.map(_.version))
        val groups=other.attributes.groupBy(_.key)
        groups.keys.foreach { key =>
          val pairs=expected.toVector.flatMap(_.attributes.filter(_.key==key))
          assertEquals(l.values(ValuesQuery(scope,ValueCorpus.Publications,key,ValueOrder.ByValue,None,None,perField,ValuesBudget.Unrestricted)),
            pairs.map(a => ValueCount(a.value,1L)).toList)
          assertEquals(l.facets(FacetsQuery(scope,ValueCorpus.Heads,Vector(FacetField(0,key,perField)),ValuesBudget.Unrestricted)),
            pairs.zipWithIndex.map((a,i) => FacetValueCount(0,i+1,a.value,1L)).toList)
        }
        def admits(p: SourceProjection): Boolean = {
          val filters=Vector(p.attributes.head,p.attributes.last).map(a => AttributeFilter.Equal(a.key,a.value))
          l.visible(q(Lexical).copy(filters=filters),id)
        }
        expected.foreach(p => assert(admits(p)))
        if(!expected.contains(other)) assert(!admits(other))
      }
      def start(p: SourceProjection): (StageToken,DescriptionToken,StageProgress) = {
        val (stage,root)=f.unit { (l,_,c) =>
          val root=describeStage(l,p,c)
          (l.beginStage(namedStage(l,p,c,vectorMode,None,declared(p,vectors),root))(c.get.authority),root)
        }
        val progress=append(f,stage,Chunks(0,p.chunks.toVector,vectors))
        (stage,root,progress)
      }
      def preparePages(p: SourceProjection,earlier: Option[SourceProjection]): (StageToken,DescriptionToken) = {
        val (stage,root,progress)=start(p)
        val firstPage=p.attributes.take(f.descriptionPagePairs)
        assertEquals(f.unit((l,_,_) => l.appendDescription(root,0,firstPage)),firstPage.size)
        see(earlier,p)
        refusalIs("invalid")(f.unit((l,_,_) => l.applyDescription(root)))
        refusalIs("incomplete-generation")(seal(f,stage,progress))
        refusalIs("incomplete-generation")(install(f,stage))
        assertEquals(f.unit((l,_,_) => l.appendDescription(root,firstPage.size,p.attributes.drop(firstPage.size))),total)
        val checkpoint=f.unit((l,_,_) => l.stageStatus(stage).verification).getOrElse(SealProgress(0,false))
        seal(f,stage,progress,start=checkpoint)
        see(earlier,p)
        (stage,root)
      }
      val (a,oldRoot)=preparePages(first,None)
      install(f,a)
      see(Some(first),first)
      val (b,liveRoot)=preparePages(second,Some(first))
      install(f,b)
      see(Some(second),second)
      val (discard,discardRoot)=preparePages(abandoned,Some(second))
      val offsets=List(0,f.descriptionPagePairs)
      assert(offsets.forall(f.hasDescriptionPage(discardRoot,_)))
      f.unit((l,_,_) => l.abandonStage(discard))
      drain(f,0L)
      assert(offsets.forall(i => !f.hasDescriptionPage(oldRoot,i) && !f.hasDescriptionPage(discardRoot,i)))
      assert(offsets.forall(f.hasDescriptionPage(liveRoot,_)))
      see(Some(second),abandoned)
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
  private val readTime=ReadDeadline.StoreDefault
  private val targetId="restored"
  private def bits(xs: List[Double]): List[Long] = xs.map(java.lang.Double.doubleToRawLongBits)
  private def heldProgress(data: Vector[RestorePiece]): StageProgress = data.foldLeft(StageProgress.Empty)(HeldProgress.append)

  // Model the service's fenced legacy export: the caller row, not a head or a receipt at the target, owns the
  // exact immutable publication. The closure also represents the service's authorization of this one mapping.
  private def legacyHeld(f: ManifestFixture,pieces: Vector[RestorePiece],binding: ManifestMode.Vectors): HeldPublication = {
    val held=HeldPublication("legacy-pieces",id,Incarnation(0L,true),ManifestPin("legacy-version",UUID.randomUUID().toString),
      Set(owner),Some(owner),LexicalRule.id,binding,pieces.size,heldProgress(pieces).digest)
    f.unit((_,_,c) => c.set(c.get.copy(rows=c.get.rows.updated(held.incarnation,RetrievalChecks.hash(held.toString)))))
    held
  }
  private def imported(spec: RestoreSpec,c: ManifestCaller): HeldProof = {
    case HeldAccess.Import(actual) =>
      actual==spec && !c.get.detached(spec.held.incarnation) &&
        c.get.rows.get(spec.held.incarnation).contains(RetrievalChecks.hash(spec.held.toString))
    case _ => false
  }
  private def current(index: RetrievalReads,pin: ManifestPin): HeldProof = {
    case HeldAccess.Export(held) => index.manifestRecords(None,10).exists { record =>
      held.pin==pin && record.head.pin==pin && record.source==held.source && record.incarnation==held.incarnation &&
        record.owners==held.owners && record.admissionOwner==held.admissionOwner && record.chunkCount==held.chunkCount &&
        record.digest==held.contentDigest && held.rule==LexicalRule.id
    }
    case _ => false
  }
  private def exportPage(index: RetrievalReads,source: String,pin: ManifestPin,first: Int,count: Int): PublishedVectors =
    index.publishedVectors(source,pin,first,count,readTime)(current(index,pin))
  private def restoreSpec(f: ManifestFixture,held: HeldPublication,p: SourceProjection,mode: ManifestMode,
    parent: Option[ManifestPin]=None,left: Boolean=false): RestoreSpec = f.unit { (l,r,c) =>
    val target=stageSpec(if(left) l else r,p,c,mode,parent,StageProgress(held.chunkCount,held.contentDigest))
    RestoreSpec(target,held,"sealed-export-checkpoint")
  }
  private def beginImport(f: ManifestFixture,s: RestoreSpec,left: Boolean=false): RestoreToken =
    f.unit((l,r,c) => (if(left) l else r).beginRestore(s)(c.get.authority,imported(s,c)))
  private def appendImport(f: ManifestFixture,s: RestoreSpec,token: RestoreToken,part: RestorePart,left: Boolean=false): StageProgress =
    f.unit((l,r,c) => (if(left) l else r).restorePart(token,part)(c.get.authority,imported(s,c)))
  private def sealImport(f: ManifestFixture,s: RestoreSpec,token: RestoreToken,content: StageProgress,left: Boolean=false): Unit = {
    var result=SealProgress(0,false)
    Iterator.range(0,f.maxSealSteps(content.next)).takeWhile(_ => !result.sealedVersion).foreach { _ =>
      result=f.unit((l,r,c) => (if(left) l else r).sealRestore(token,content,result.checked)(c.get.authority,imported(s,c)))
    }
    assert(result.sealedVersion)
  }
  private def switchImport(f: ManifestFixture,s: RestoreSpec,token: RestoreToken,left: Boolean=false): ManifestPin =
    f.unit((l,r,c) => (if(left) l else r).restore(token)(c.get.authority,imported(s,c)))
  private def vectorPublication(version: String,source: String,data: Vector[RestorePiece]): SourceProjection =
    projection(version,"restored",source).copy(chunks=data.map(_.chunk).toList,admissionOwner=Some(owner))
  private def restoreUnavailable(reason: UnavailableReason)(run: => Any): Unit = {
    val error=intercept[RetrievalError](run)
    assertEquals((error.code,error.reason),("unavailable",Some(reason)))
  }

  if(!manifestCapabilities.e13) {
    test("E13 unbuilt maintenance entrances refuse by name without evaluating authority or proof") {
      val calls=Vector.fill(5)(new java.util.concurrent.atomic.AtomicInteger)
      val p=projection("v","unbuilt")
      val life=Incarnation(0L,true)
      val pin=ManifestPin(p.version,"unbuilt-pin")
      val desc=DescriptionToken("unbuilt",p.id,life,"request")
      val stage=StageSpec(p.id,life,p.version,None,build,LexicalRule.id,vectorMode,p.chunks.size,desc,p.owners,
        p.admissionOwner,None,declared(p,vectors).digest,None)
      val held=HeldPublication("held",p.id,life,pin,p.owners,p.admissionOwner,LexicalRule.id,
        ManifestMode.Vectors(profile,ManifestVectorForm.Float32),p.chunks.size,stage.contentDigest)
      val spec=RestoreSpec(stage,held,"checkpoint")
      val token=RestoreToken(StageToken(desc.namespace,p.id,life,p.version,pin.id))
      def verifier(n: Int): HeldProof = _ => { calls(n).incrementAndGet(); true }
      def authority(n: Int): Option[ManifestAuthority] = { calls(n).incrementAndGet(); Some(build) }
      val operations=Vector[RetrievalUnit => Any](
        _.beginRestore(spec)(authority(0),verifier(0)),
        _.restorePart(token,RestorePart.Carried(0,1,0))(authority(1),verifier(1)),
        _.sealRestore(token,StageProgress.Empty,0)(authority(2),verifier(2)),
        _.restore(token)(authority(3),verifier(3)),
        _.publishedVectors(p.id,pin,0,1,readTime)(verifier(4)))
      if(manifestCapabilities.stagedVersions) {
        val f=pair()
        operations.foreach { op =>
          val caught=() => f.unit { (l,r,c) =>
            val born=r.createIncarnation(p.id,r.incarnation(p.id))(c.get.authority.nonEmpty)
            c.set(c.get.copy(rows=Map(born -> "must roll back")))
            restoreUnavailable(UnavailableReason.RestoreNotImplemented)(op(l))
          }
          if(unbuiltRestoreDoomsJoint) restoreUnavailable(UnavailableReason.RestoreNotImplemented)(caught())
          else restoreUnavailable(UnavailableReason.RestoreNotImplemented)(f.unit((l,_,_) => op(l)))
        }
        f.unit { (l,r,c) =>
          for(index <- List(l,r)) {
            assertEquals(index.incarnation(p.id),Incarnation.Initial)
            assertEquals(index.manifestHead(p.id),None)
            assertEquals(index.collectionCheckpoint,0L)
          }
          assertEquals(c.get,ManifestCallerRows(Some(build),true,0L,Map.empty,Set.empty))
        }
      } else {
        val index=backend().index("unbuilt",Some(profile),CandidatePolicy.candidatesPerLeg,None)
        import cats.effect.unsafe.implicits.global
        operations.foreach(op => restoreUnavailable(UnavailableReason.RestoreNotImplemented)(index.unit(op).unsafeRunSync()))
      }
      assertEquals(calls.map(_.get),Vector.fill(5)(0))
    }
  }

  if(manifestCapabilities.e13) {
    test("E13 begin accepts the piece limit and refuses an oversized restore before probing authority or proof") {
      val f=pair()
      val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
      val p=vectorPublication("1",targetId,Vector.empty).copy(attributes=Vector.empty)
      val target=countedHeader(f,p,mode)
      val held=HeldPublication("legacy-pieces",id,Incarnation(0L,true),ManifestPin("legacy-version","bounded-header"),
        target.owners,target.admissionOwner,target.rule,mode,target.chunkCount,target.contentDigest)
      val spec=RestoreSpec(target,held,"sealed-export-checkpoint")
      val authorityCalls=new AtomicInteger
      val proofCalls=new AtomicInteger
      def open(s: RestoreSpec): RestoreToken = f.unit { (l,_,c) =>
        l.beginRestore(s)({ authorityCalls.incrementAndGet(); c.get.authority }, access => {
          proofCalls.incrementAndGet(); access==HeldAccess.Import(s)
        })
      }
      val over=target.chunkCount+1
      refusalIs("invalid")(open(spec.copy(target=target.copy(chunkCount=over),held=held.copy(chunkCount=over))))
      assertEquals((authorityCalls.get(),proofCalls.get()),(0,0))
      // Reusing both target version and metadata root checks that refusal did not open an attempt.
      val token=open(spec)
      assert(authorityCalls.get()>0 && proofCalls.get()>0)
      assertEquals(open(spec),token)
      assertHeaderOnly(f,token.stage,target.chunkCount-1)
      assert(!f.hasDescriptionPage(target.description,0))
    }

    test("E13 exports an ordinary T4 publication and fences each step of a whole-page restore") {
      val f=pair()
      val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
      val source=projection("source","ordinary").copy(admissionOwner=Some(owner))
      val stored=Vector(Some(List(0.75,-0.0,0.5)),Some(List(0.0,1.0,0.0)))
      val ordinary=prepare(f,source,mode,stored)
      refusalIs("conflict")(f.unit((l,_,c) => l.restore(RestoreToken(ordinary))(c.get.authority,_ => true)))
      assertEquals(f.unit((l,_,_) => l.manifestHead(source.id)),None)
      val pin=install(f,ordinary)
      def exportProof(l: RetrievalReads,c: ManifestCaller): HeldProof = access =>
        !c.get.detached(ordinary.incarnation) && current(l,pin).verify(access)
      def readSource(): PublishedVectors = f.unit((l,_,c) => l.publishedVectors(source.id,pin,0,2,readTime)(exportProof(l,c)))
      val page=readSource()
      assertEquals(page.held.vectors,mode)
      assertEquals(page.pieces.map(v => (v.slot,v.chunkId,v.ordinal,v.legacyOrdinal,bits(v.components))),
        source.chunks.zip(stored).zipWithIndex.map { case ((chunk,components),n) => (n,chunk.id,HeldOrdinal.Dense,Some(n),bits(components.get)) }.toVector)
      val pieces=page.pieces.zip(source.chunks).map((stored,chunk) => RestorePiece(chunk,stored.ordinal,Some(stored.components)))
      val moved=source.copy(id=targetId,version="copy")
      val s=restoreSpec(f,page.held,moved,mode)
      def proof(l: RetrievalReads,c: ManifestCaller): HeldProof = {
        case HeldAccess.Import(actual) => actual==s && exportProof(l,c).verify(HeldAccess.Export(actual.held))
        case _ => false
      }
      def revoke(revoked: Boolean): Unit = f.unit { (_,_,c) =>
        c.set(c.get.copy(detached=if(revoked) Set(ordinary.incarnation) else Set.empty))
      }
      val token=f.unit((l,r,c) => r.beginRestore(s)(c.get.authority,proof(l,c)))
      def status(): StageStatus = f.unit((_,r,_) => r.stageStatus(token.stage))
      def appendPage(): StageProgress = f.unit((l,r,c) => r.restorePart(token,RestorePart.Chunks(0,pieces))(c.get.authority,proof(l,c)))
      val empty=status()
      revoke(true)
      refusalIs("stale-claim")(readSource())
      refusalIs("stale-claim")(appendPage())
      assertEquals(status(),empty)
      assert(!f.hasPart(token.stage,0))
      revoke(false)
      val content=appendPage()
      assertEquals(content,StageProgress(page.held.chunkCount,page.held.contentDigest))
      val appended=status()
      def sealPage(checked: Int): SealProgress = f.unit((l,r,c) => r.sealRestore(token,content,checked)(c.get.authority,proof(l,c)))
      revoke(true)
      refusalIs("stale-claim")(sealPage(0))
      assertEquals(status(),appended)
      revoke(false)
      var sealing=SealProgress(0,false)
      Iterator.range(0,f.maxSealSteps(content.next)).takeWhile(_ => !sealing.sealedVersion).foreach(_ => sealing=sealPage(sealing.checked))
      assert(sealing.sealedVersion)
      val restored=f.unit((l,r,c) => r.restore(token)(c.get.authority,proof(l,c)))
      assertEquals(f.unit((_,r,_) => exportPage(r,moved.id,restored,0,2).pieces.map(v => (v.ordinal,bits(v.components)))),
        page.pieces.map(v => (v.ordinal,bits(v.components))))
    }

    test("E13 imports exact Float32 while opted out and incompatible, then serves without jobs") {
      val f=pair()
      val data=Vector(
        RestorePiece(piece("dense","first"),HeldOrdinal.Legacy(None),Some(List(0.123456789f.toDouble,-0.0,1e-20f.toDouble))),
        RestorePiece(piece("legacy","second"),HeldOrdinal.Legacy(Some(Int.MaxValue)),Some(List(0.0,-0.0,1.0))))
      val offered=data.map(p => bits(p.components.get))
      val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
      val held=legacyHeld(f,data,mode)
      val p=vectorPublication("import",targetId,data)
      val other=profile.copy(space=profile.space.copy(revision="different"))
      f.unit((_,_,c) => c.set(c.get.copy(allowed=false,policyEpoch=1L)))
      val s=restoreSpec(f,held,p,mode)
      val token=f.withTargetProfile(other)((_,r,c) => r.beginRestore(s)(c.get.authority,imported(s,c)))
      val progress=appendImport(f,s,token,RestorePart.Chunks(0,data))
      sealImport(f,s,token,progress)
      val pin=f.withTargetProfile(other) { (_,r,c) =>
        val pin=r.restore(token)(c.get.authority,imported(s,c))
        assert(!r.visible(q(Lexical),p.id))
        assertEquals(r.rank(requested(Hybrid,HybridReach.Every),Some(vector)).refs,Nil)
        assertEquals(r.claim(30,t),None)
        assertEquals(exportPage(r,p.id,pin,0,2).pieces.map(v => bits(v.components)),offered)
        pin
      }
      f.unit { (_,r,c) =>
        assertEquals(r.rank(requested(Semantic,HybridReach.Embedded),Some(vector)).refs,Nil)
        c.set(c.get.copy(allowed=true,policyEpoch=2L))
      }
      f.withTargetProfile(other) { (_,r,_) =>
        assert(r.visible(q(Lexical),p.id)); assert(!r.visible(q(Semantic),p.id))
        assertEquals(r.rank(requested(Hybrid,HybridReach.Embedded),Some(vector)).refs,Nil)
        val every=r.rank(requested(Hybrid,HybridReach.Every),Some(vector)).refs
        assertEquals(every.map(_.chunkId),List("legacy","dense")); assert(every.forall(_.distance.isEmpty))
        assertEquals(r.values(ValuesQuery(q(Lexical).scope,ValueCorpus.Publications,field,ValueOrder.ByValue,None,None,10,ValuesBudget.Unrestricted)),
          List(ValueCount(AttributeValue("restored"),1L)))
      }
      f.unit { (_,r,_) =>
        assert(r.visible(q(Semantic),p.id))
        val reader=q(Semantic).withReader("reader")
        assert(!r.visible(reader,p.id))
        r.setAdmissionEnabled(owner,true); r.setAdmissionEnabled("reader",true)
        r.setAdmissionMembership(owner,"group",true); r.setAdmissionMembership("reader","group",true)
        assert(r.visible(reader,p.id))
        val refs=r.rank(requested(Semantic,HybridReach.Embedded),Some(vector)).refs
        assertEquals(refs.map(ref => (ref.ordinal,ref.chunkId)),List(0 -> "dense",1 -> "legacy"))
        assertEquals(refs.last.distance,Some(1.0))
        assert(refs.forall(_.publication.contains(pin.id)))
        assertEquals(r.claim(30,t),None)
        val reread=exportPage(r,p.id,pin,0,2)
        assertEquals(reread.pieces.map(_.legacyOrdinal),data.zipWithIndex.map((p,n) => p.ordinal.at(n)))
        assertEquals(reread.pieces.map(v => bits(v.components)),offered)
      }
      val parked=restoreSpec(f,held,p.copy(version="parked"),ManifestMode.WordsOnly)
      val parking=beginImport(f,parked)
      sealImport(f,parked,parking,appendImport(f,parked,parking,RestorePart.Chunks(0,data)))
      val parkedPin=switchImport(f,parked,parking)
      f.unit { (_,r,_) =>
        assert(!r.visible(q(Semantic),p.id)); assert(r.visible(q(Lexical),p.id))
        assertEquals(exportPage(r,p.id,parkedPin,0,2).pieces.map(v => bits(v.components)),offered)
      }
      if(manifestCapabilities.carriedRanges) refusalIs("config")(f.unit { (_,r,c) =>
        val words=p.copy(version="not-a-held-import")
        val spec=stageSpec(r,words,c,ManifestMode.WordsOnly,Some(parkedPin),declared(words,Vector.fill(words.chunks.size)(None)))
        r.beginStage(spec)(c.get.authority)
      })
      val replacement=p.copy(version="words-with-no-held-vectors")
      val next=f.unit { (_,r,c) =>
        val words=Vector.fill(p.chunks.size)(None)
        r.beginStage(stageSpec(r,replacement,c,ManifestMode.WordsOnly,None,declared(replacement,words)))(c.get.authority)
      }
      val words=f.unit((_,r,c) => r.stagePart(next,Chunks(0,p.chunks.toVector,Vector.fill(p.chunks.size)(None)))(c.get.authority))
      seal(f,next,words,right=true)
      val wordPin=f.unit((_,r,c) => r.installStage(next)(c.get.authority))
      f.unit { (_,r,_) =>
        assert(!r.visible(q(Semantic),p.id)); assert(r.visible(q(Lexical),p.id))
        assertEquals(r.claim(30,t),None)
      }
      refusalIs("conflict")(f.unit((_,r,_) => exportPage(r,p.id,pin,0,1)))
      refusalIs("conflict")(f.unit((_,r,_) => exportPage(r,p.id,parkedPin,0,1)))
      refusalIs("conflict")(f.unit((_,r,_) => exportPage(r,p.id,wordPin,0,1)))
    }

    if(manifestCapabilities.carriedRanges) test("E13 restores a fixed tie ordinal that ordinary T4 can carry using only parent digest readback") {
      val f=pair()
      val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
      val data=Vector.tabulate(2)(n => RestorePiece(piece(s"piece-$n","mixed carry"),HeldOrdinal.Legacy(Some(n)),Some(vector)))
      val p=vectorPublication("held-parent",id,data)
      val s=restoreSpec(f,legacyHeld(f,data,mode),p,mode,left=true)
      val restored=beginImport(f,s,left=true)
      sealImport(f,s,restored,appendImport(f,s,restored,RestorePart.Chunks(0,data),left=true),left=true)
      val parent=switchImport(f,s,restored,left=true)
      val sampled=f.unit((l,_,_) => l.manifestPieces(id,parent,1,1)).head
      val carried=StageProgress.combine(StageProgress.Empty,sampled.digest)
      val child=p.copy(version="ordinary-child",chunks=List(p.chunks.last))
      val token=f.unit((l,_,c) => l.beginStage(stageSpec(l,child,c,mode,Some(parent),carried))(c.get.authority))
      append(f,token,Carried(0,1,1))
      seal(f,token,carried)
      val pin=install(f,token)
      assertEquals(f.unit((l,_,_) => exportPage(l,id,pin,0,1).pieces.map(v => (v.slot,v.legacyOrdinal))),Vector(0 -> Some(1)))
    }

    test("E13 exact widened halves and absent ordinals round trip across pages and the carried-range capability") {
      val f=pair()
      val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile,ManifestVectorForm.Float16)
      val half=List(0x3555,0x8000,0x0401).map(n => java.lang.Float.float16ToFloat(n.toShort).toDouble)
      val data=Vector.tabulate(4)(n => RestorePiece(piece(s"piece-$n","half"),HeldOrdinal.Legacy(Option.when(n!=2)(n+11)),Some(half)))
      val p=vectorPublication("parent",id,data)
      val s=restoreSpec(f,legacyHeld(f,data,mode),p,mode,left=true)
      val parent=beginImport(f,s,left=true)
      appendImport(f,s,parent,RestorePart.Chunks(0,data.take(3)),left=true)
      val content=appendImport(f,s,parent,RestorePart.Chunks(3,data.drop(3)),left=true)
      sealImport(f,s,parent,content,left=true)
      val base=switchImport(f,s,parent,left=true)
      def read(pin: ManifestPin,first: Int,count: Int): PublishedVectors = f.unit((l,_,_) => exportPage(l,id,pin,first,count))
      val page=read(base,1,3)
      assertEquals(read(base,0,2).pieces++read(base,2,2).pieces,read(base,0,4).pieces)
      assertEquals(page.held.vectors,mode); assertEquals(page.held.owners,Set(owner)); assertEquals(page.held.admissionOwner,Some(owner))
      assertEquals(page.pieces.map(v => (v.slot,v.legacyOrdinal,bits(v.components))),
        data.zipWithIndex.drop(1).map((v,n) => (n,v.ordinal.at(n),bits(half))))
      val (currentPin,count)=if(manifestCapabilities.carriedRanges) {
        val same=restoreSpec(f,legacyHeld(f,data,mode),p.copy(version="same-slot"),mode,Some(base),left=true)
        val sameStage=beginImport(f,same,left=true)
        sealImport(f,same,sameStage,appendImport(f,same,sameStage,RestorePart.Carried(0,4,0),left=true),left=true)
        val samePin=switchImport(f,same,sameStage,left=true)
        val clipped=data.drop(1).take(2)
        val next=restoreSpec(f,legacyHeld(f,clipped,mode),vectorPublication("clipped",id,clipped),mode,Some(samePin),left=true)
        val child=beginImport(f,next,left=true)
        sealImport(f,next,child,appendImport(f,next,child,RestorePart.Carried(0,2,1),left=true),left=true)
        val pin=switchImport(f,next,child,left=true)
        drain(f,0L)
        assert(f.hasPart(parent.stage,0))
        assertEquals(read(pin,0,2).pieces,page.pieces.take(2).zipWithIndex.map((v,n) => v.copy(slot=n)))
        refusalIs("conflict")(read(base,0,1))
        (pin,2)
      } else {
        val child=p.copy(version="no-carry")
        val withParent=restoreSpec(f,s.held,child,mode,Some(base),left=true)
        restoreUnavailable(UnavailableReason.CarriedRangesNotImplemented)(beginImport(f,withParent,left=true))
        val whole=restoreSpec(f,s.held,child,mode,left=true)
        val token=beginImport(f,whole,left=true)
        val before=f.unit((l,_,_) => l.stageStatus(token.stage))
        restoreUnavailable(UnavailableReason.CarriedRangesNotImplemented)(appendImport(f,whole,token,RestorePart.Carried(0,1,0),left=true))
        assertEquals(f.unit((l,_,_) => l.stageStatus(token.stage)),before)
        assert(!f.hasPart(token.stage,0))
        (base,4)
      }
      f.omitPiece(id,0,wholePart=false)
      restoreUnavailable(UnavailableReason.Incomplete)(read(currentPin,0,count))
    }

    test("E13 verified zero-piece header, widened range bounds, wrong pins and WordsOnly retention") {
      val f=pair()
      val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
      val data=Vector.empty[RestorePiece]
      val words=ManifestMode.WordsOnly
      val zero=vectorPublication("zero-held",id,data)
      val s=restoreSpec(f,legacyHeld(f,data,mode),zero,words,left=true)
      val token=beginImport(f,s,left=true)
      sealImport(f,s,token,StageProgress.Empty,left=true)
      val pin=switchImport(f,s,token,left=true)
      f.unit { (l,_,_) =>
        val header=exportPage(l,id,pin,0,0)
        assertEquals(header.held.pin,pin); assertEquals(header.held.chunkCount,0); assertEquals(header.held.vectors,mode)
        assertEquals(header.pieces,Vector.empty); assert(!l.visible(q(Semantic),id))
      }
      def read(named: ManifestPin,first: Int,count: Int): PublishedVectors = f.unit((l,_,_) => exportPage(l,id,named,first,count))
      restoreUnavailable(UnavailableReason.CapacityExceeded)(read(pin,0,Math.addExact(f.publishedVectorPagePieces,1)))
      refusalIs("invalid")(read(pin,Int.MaxValue,2)); refusalIs("invalid")(read(pin,1,0)); refusalIs("invalid")(read(pin,0,1))
      refusalIs("conflict")(read(pin.copy(id="wrong"),0,0))
      refusalIs("stale-claim")(f.unit((l,_,_) => l.publishedVectors(id,pin,0,0,readTime)(_ => false)))
      val invalidDeadline=ReadDeadline.Within(scala.concurrent.duration.Duration.Zero)
      refusalIs("invalid")(f.unit((l,_,_) => l.publishedVectors(id,pin,0,0,invalidDeadline)(current(l,pin))))
      import cats.effect.unsafe.implicits.global
      val direct=backend().index("direct-e13",Some(profile),CandidatePolicy.candidatesPerLeg,None)
      refusalIs("config")(direct.read(_.publishedVectors(id,pin,0,0,readTime)(_ => false)).unsafeRunSync())
      refusalIs("config")(direct.unit(_.beginRestore(s)(Some(build),_ => false)).unsafeRunSync())
      val replacement=zero.copy(version="true-words-only")
      val next=install(f,prepare(f,replacement,words,Vector.empty))
      refusalIs("conflict")(read(pin,0,0)); refusalIs("conflict")(read(next,0,0))
      refusalIs("stale-claim")(switchImport(f,s,token,left=true))
    }

    test("E13 checks exact attribution, checkpoint, offered bits and ordinals; ordinary staging cannot approve restore") {
      val f=pair(); val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
      val data=Vector(RestorePiece(piece("x","proof"),HeldOrdinal.Legacy(None),Some(vector)))
      val p=vectorPublication("target",targetId,data)
      val held=legacyHeld(f,data,mode)
      val s=restoreSpec(f,held,p,mode)
      def beginWith(other: RestoreSpec): RestoreToken = f.unit((_,r,c) => r.beginRestore(other)(c.get.authority,imported(s,c)))
      refusalIs("conflict")(beginWith(s.copy(held=held.copy(owners=Set("other")))))
      refusalIs("conflict")(beginWith(s.copy(held=held.copy(admissionOwner=None))))
      def targetMustRefuse(code: String,target: StageSpec): Unit = {
        val different=s.copy(target=target)
        refusalIs(code)(beginImport(f,different))
      }
      targetMustRefuse("config",s.target.copy(mode=mode.copy(form=ManifestVectorForm.Float16)))
      targetMustRefuse("config",s.target.copy(mode=mode.copy(profile=profile.copy(space=profile.space.copy(revision="relabeled")))))
      targetMustRefuse("incomplete-generation",s.target.copy(chunkCount=s.target.chunkCount+1))
      targetMustRefuse("incomplete-generation",s.target.copy(contentDigest=StageProgress.Empty.digest))
      // The target rule is executable. Only the source/target binding check knows this proof names another rule.
      val foreignHeld=held.copy(rule=held.rule.copy(revision=held.rule.revision+1))
      f.unit((_,_,c) => c.set(c.get.copy(rows=c.get.rows.updated(held.incarnation,RetrievalChecks.hash(foreignHeld.toString)))))
      refusalIs("config")(beginImport(f,s.copy(held=foreignHeld)))
      f.unit((_,_,c) => c.set(c.get.copy(rows=c.get.rows.updated(held.incarnation,RetrievalChecks.hash(held.toString)))))
      val wrongProof=Vector(s.copy(checkpoint="other"),s.copy(held=held.copy(pin=held.pin.copy(id="newer"))),
        s.copy(held=held.copy(namespace="another")),s.copy(held=held.copy(source="another")),
        s.copy(held=held.copy(incarnation=Incarnation(1L,true))),s.copy(target=s.target.copy(admissionOwner=None),held=held.copy(admissionOwner=None)))
      wrongProof.foreach(b => refusalIs("stale-claim")(beginWith(b)))
      refusalIs("stale-claim")(f.unit((_,r,c) => r.beginRestore(s)(c.get.authority,_ => throw new IllegalStateException("export retired"))))
      val token=beginImport(f,s)
      refusalIs("conflict")(f.unit((_,r,c) => r.beginStage(s.target)(c.get.authority)))
      refusalIs("conflict")(f.unit((_,r,c) => r.stagePart(token.stage,Chunks(0,p.chunks.toVector,Vector(Some(vector))))(c.get.authority)))
      refusalIs("conflict")(f.unit((_,r,c) => r.sealStage(token.stage,StageProgress.Empty,0)(c.get.authority)))
      refusalIs("conflict")(f.unit((_,r,c) => r.installStage(token.stage)(c.get.authority)))
      refusalIs("invalid")(appendImport(f,s,token,RestorePart.Chunks(0,data.map(_.copy(components=Some(List(1.0,0.1,0.0)))))))
      val wrongContent=appendImport(f,s,token,RestorePart.Chunks(0,data.map(_.copy(ordinal=HeldOrdinal.Legacy(Some(0))))))
      assertNotEquals(wrongContent,heldProgress(data))
      refusalIs("incomplete-generation")(sealImport(f,s,token,wrongContent))
      refusalIs("incomplete-generation")(switchImport(f,s,token))
      val replacement=restoreSpec(f,held,p,mode)
      val fresh=replacement.copy(target=replacement.target.copy(replaces=Some(token.stage)))
      val second=beginImport(f,fresh)
      val wrongBits=appendImport(f,fresh,second,RestorePart.Chunks(0,data.map(_.copy(components=Some(List(0.0,1.0,0.0))))))
      refusalIs("incomplete-generation")(sealImport(f,fresh,second,wrongBits))
      assertEquals(f.unit((_,r,_) => r.manifestHead(p.id)),None)
    }

    test("E13 fresh CAS fences source retirement, target lease, metadata and off-on, preserving current replay and joint rollback") {
      val mode: ManifestMode.Vectors = ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
      val data=Vector(RestorePiece(piece("x","held"),HeldOrdinal.Legacy(Some(0)),Some(vector)))
      val p=vectorPublication("import",targetId,data)
      def staged(): (ManifestFixture,ManifestPin,RestoreSpec,RestoreToken,StageToken) = {
        val f=pair()
        val before=f.unit { (_,r,c) =>
          val old=p.copy(version="previous")
          r.beginStage(stageSpec(r,old,c,mode,None,declared(old,Vector(Some(vector)))))(c.get.authority)
        }
        val old=f.unit((_,r,c) => r.stagePart(before,Chunks(0,p.chunks.toVector,Vector(Some(vector))))(c.get.authority))
        seal(f,before,old,right=true)
        val pin=f.unit((_,r,c) => r.installStage(before)(c.get.authority))
        val left=prepare(f,projection("side","joint"),vectorMode,vectors)
        val s=restoreSpec(f,legacyHeld(f,data,mode),p,mode)
        val token=beginImport(f,s)
        sealImport(f,s,token,appendImport(f,s,token,RestorePart.Chunks(0,data)))
        (f,pin,s,token,left)
      }
      val (f,before,s,token,left)=staged()
      val initial=f.unit((_,_,c) => c.get)
      val leaseFailure=RetrievalError("stale-claim","lost final caller lease")
      val finalFailure=intercept[RetrievalError] {
        f.unit { (l,r,c) =>
          l.installStage(left)(c.get.authority)
          r.restore(token)(c.get.authority,imported(s,c))
          c.set(c.get.copy(authority=None))
          throw leaseFailure
        }
      }
      assertEquals(finalFailure,leaseFailure)
      def unchanged(): Unit = f.unit { (l,r,c) =>
        assertEquals(l.manifestHead(id),None); assertEquals(r.manifestHead(p.id).map(_.pin),Some(before)); assertEquals(c.get,initial)
      }
      unchanged()
      val caught=intercept[RetrievalError] {
        f.unit { (l,r,c) =>
          l.installStage(left)(c.get.authority)
          c.set(c.get.copy(detached=Set(s.held.incarnation)))
          refusalIs("stale-claim")(r.restore(token)(c.get.authority,imported(s,c)))
        }
      }
      assert(Set("stale-claim","rollback-only")(caught.code)); unchanged()
      f.unit((_,_,c) => c.set(c.get.copy(authority=Some(build.copy(claim=Some("new-lease"))))))
      refusalIs("stale-claim")(switchImport(f,s,token))
      f.unit((_,_,c) => c.set(initial))
      val pin=switchImport(f,s,token)
      val described=f.unit { (_,r,_) =>
        r.describeManifest(p.id,r.manifestHead(p.id).get,description(p).copy(audience=Set("new-reader")))
        r.manifestHead(p.id)
      }
      f.unit((_,_,c) => c.set(c.get.copy(detached=Set(s.held.incarnation))))
      val replay=f.unit((_,r,_) => r.restore(token)(fail("current receipt evaluated target authority"),_ => fail("current receipt evaluated source proof")))
      assertEquals(replay,pin)
      assertEquals(f.unit((_,r,_) => r.manifestHead(p.id)),described)
      val reset=f.unit { (_,r,_) => r.purgeManifest(p.id,token.stage.incarnation); r.incarnation(p.id) }
      f.unit((_,r,c) => r.createIncarnation(p.id,reset)(c.get.authority.nonEmpty))
      refusalIs("stale-claim")(switchImport(f,s,token))
      refusalIs("conflict")(f.unit((_,r,_) => exportPage(r,p.id,pin,0,1)))
      val (changed,_,m,mt,_)=staged()
      changed.unit((_,r,_) => r.describeManifest(p.id,r.manifestHead(p.id).get,description(p).copy(archived=true)))
      refusalIs("conflict")(switchImport(changed,m,mt))
      val (epoch,_,e,et,_)=staged()
      epoch.unit((_,_,c) => c.set(c.get.copy(allowed=false,policyEpoch=1L)))
      epoch.unit((_,_,c) => c.set(c.get.copy(allowed=true,policyEpoch=2L)))
      refusalIs("stale-claim")(switchImport(epoch,e,et))
    }
  }
}
