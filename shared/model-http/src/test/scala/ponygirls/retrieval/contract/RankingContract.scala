package ponygirls.retrieval.contract

import java.time.Instant
import ponygirls.auth.{IndexingChoice,IndexingPolicy}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule,WordCandidates}
import scala.concurrent.duration.*

private[retrieval] trait RankingContract extends BackendSuite {
  import ControlledFixtures.*
  import RetrievalMode.*
  import RankRequest.SemanticScan

  private val orthogonal=List(0.0,1.0,0.0)
  private val opposite=List(-1.0,0.0,0.0)
  private val otherProfile=profile.copy(space=profile.space.copy(revision="immutable-v2"))
  private def projection(id: String,pieces: (String,String)*): SourceProjection =
    source(id,"",Set("reader")).copy(chunks=pieces.toList.map((id,text) => InputChunk(id,text,provenance)))
  private def publishRanked(index: IndexUnderTest, heads: Seq[(SourceProjection,List[List[Double]])]): Map[String,String] = {
    val vectors=heads.iterator.map((p,v) => p.id -> v).toMap
    heads.foreach((p,_) => index.put(p))
    Iterator.continually(index.unit(_.claim(60,Instant.now()))).takeWhile(_.nonEmpty).flatten.map { claim =>
      val chunks=vectors(claim.sourceId)
      chunks.grouped(200).zipWithIndex.foreach((batch,i) => index.unit(_.accept(claim,i*200,batch)))
      claim.sourceId -> index.unit(_.publish(claim))
    }.toMap
  }
  private def requested(mode: RetrievalMode,text: String): RankRequest = RankRequest(query(mode).scope,mode,
    Some(LexicalRule.compileWeb(text)),Vector.empty,HybridReach.Embedded,WordCandidates.AllMatches,SemanticWindow.Chunks,
    SemanticScan.Completed,SourceOrder.Encoded,2,if(mode==Lexical) RankPage.Page(0,20) else RankPage.WholeWindow,ReadDeadline.StoreDefault)
  private def rankAt(index: IndexUnderTest,request: RankRequest): Ranked =
    index.read(_.rank(request,Option.when(request.mode!=Lexical)(vector)))
  private def term(text: String) = LexicalRule.compileTerm(Vector(text))
  private def clause(text: String): MemberClause = MemberClause(term(text),Vector.empty,Vector.empty)
  private def membership(corpus: ValueCorpus,clauses: MemberClause*): MembersRequest =
    MembersRequest(query(Lexical).scope,corpus,clauses.toVector,SourceOrder.Encoded,ReadDeadline.StoreDefault)
  private def memberRows(index: IndexUnderTest,request: MembersRequest): Vector[MemberRef] =
    index.read(_.members(request,Vector.empty[MemberRef])(_ :+ _))
  private def evidence(answer: Ranked): List[(String,String,Int)] = answer.refs.map(r => (r.source,r.chunkId,r.placeInSource))

  private def restricted(r: RankRequest,ids: String*): RankRequest = r.copy(restriction=Some(RankRestriction.of(ids)))

  test("D3 empty and replayed restrictions keep validation, identity and counts") {
    val index=fixture(Some(profile),2).index
    val pins=publishRanked(index,List(projection("a","one"->"alpha") -> List(vector),projection("b","two"->"alpha") -> List(orthogonal)))
    val r=requested(Semantic,"")
    val a=RankedRef("a","version-1",Some(pins("a")),0,"one",false,0L,Some(0.0),1.0,1)
    val b=RankedRef("b","version-1",Some(pins("b")),0,"two",false,0L,Some(1.0),0.0,1)
    val one=Ranked(List(b),1L,CountScope.CandidateWindow,Some(2L),Some(1L))
    val none=restricted(r)
    val ids=scala.collection.mutable.ArrayBuffer("b","b")
    val replay=r.copy(restriction=Some(RankRestriction.of(ids)))
    ids.clear(); ids+="a"
    index.read { u =>
      assertEquals(u.rank(r,Some(vector)),Ranked(List(a,b),2L,CountScope.CandidateWindow,Some(2L),Some(2L)))
      assertEquals(u.rank(none,Some(vector)),Ranked(Nil,0L,CountScope.CandidateWindow,Some(2L),Some(0L)))
      assertEquals(u.rank(restricted(requested(Lexical,"alpha")),None),Ranked(Nil,0L,CountScope.ExactMatches,None,None))
      for(request <- List(restricted(r,"b"),replay,replay)) assertEquals(u.rank(request,Some(vector)),one)
    }
    assertEquals(intercept[RetrievalError](rankAt(index,none.copy(perSource=0))).code,"invalid")
    assertEquals(intercept[RetrievalError](index.read(_.rank(none,None))).reason,Some(UnavailableReason.EmbeddingFailed))
    assertEquals(intercept[RetrievalError](index.read(_.rank(none,Some(List(1.0))))).code,"invalid")
    assertEquals(intercept[RetrievalError](rankAt(fixture(None).index,none)).reason,Some(UnavailableReason.NotConfigured))
    for(id <- List("","\uD800","\u03b1"*4097)) assertEquals(intercept[RetrievalError](restricted(r,id)).code,"invalid")
  }

  test("D3 internal IDs beyond 1000 intersect, not replace, explicit among") {
    val index=fixture(Some(profile),3).index
    val sources=List("internal","both","explicit").map(id => projection(id,"piece"->"alpha") -> List(vector))
    publishRanked(index,sources)
    val ids=(0 until 1050).map(i => s"absent-$i")++Vector("internal","both")
    val r=requested(Semantic,"").copy(restriction=Some(RankRestriction.of(ids)),sourceOrder=SourceOrder.Utf8)
    def seen(request: RankRequest): List[String] = rankAt(index,request).refs.map(_.source)
    def among(names: String*) = r.copy(scope=r.scope.copy(among=Some(SourceIds.of(names.toSet))))
    assertEquals(seen(r),List("both","internal"))
    assertEquals(seen(among("explicit","both")),List("both"))
    assertEquals(seen(among("explicit")),Nil)
    assertEquals(intercept[RetrievalError](among(ids*)).code,"invalid")
    assertEquals(intercept[RetrievalError](among("")).code,"invalid")
  }

  test("D3 global chunk and source cuts precede grouping but follow restriction") {
    val index=fixture(Some(profile),2).index
    val pins=publishRanked(index,List(projection("outside-1","p"->"quiet") -> List(vector),
      projection("outside-2","p"->"quiet") -> List(vector),projection("a","first"->"quiet","second"->"quiet") -> List(orthogonal,orthogonal),
      projection("b","only"->"quiet") -> List(opposite)))
    val base=requested(Semantic,"")
    val r=base.copy(sourceOrder=SourceOrder.Utf8,scope=base.scope.copy(among=Some(SourceIds.of(pins.keySet))))
    assertEquals(rankAt(index,r).refs.map(_.source),List("outside-1","outside-2"))
    val selected=restricted(r,"a","b")
    val a=RankedRef("a","version-1",Some(pins("a")),0,"first",false,0L,Some(1.0),0.0,1)
    val second=a.copy(ordinal=1,chunkId="second",placeInSource=2)
    val b=RankedRef("b","version-1",Some(pins("b")),0,"only",false,0L,Some(2.0),-1.0,1)
    assertEquals(rankAt(index,selected),Ranked(List(a,second),1L,CountScope.CandidateWindow,Some(2L),Some(2L)))
    assertEquals(rankAt(index,selected.copy(window=SemanticWindow.Sources,scan=SemanticScan.BestEffort)),
      Ranked(List(a,b),2L,CountScope.CandidateWindow,Some(2L),Some(2L)))
  }

  test("D3 current attributes, reader admission and owner consent still gate head and install") {
    val f=fixture(Some(profile),5)
    val policy=IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
    val index=f.open(Some(profile),5,Some(policy))
    def owned(id: String,owner: String) = projection(id,"installed"->"alpha").copy(owners=Set(owner),admissionOwner=Some(owner))
    val kept=owned("kept","d3-owner")
    val sources=List(kept,owned("wrong","d3-owner").copy(attributes=Vector.empty),owned("hidden","d3-stranger"),owned("off","d3-retired"),owned("outside","d3-owner"))
    index.unit { u =>
      List("d3-reader","d3-owner","d3-retired","d3-stranger").foreach(u.setAdmissionEnabled(_,true))
      List("d3-reader","d3-owner","d3-retired").foreach(u.setAdmissionMembership(_,"d3-shared",true))
    }
    val pins=publishRanked(index,sources.map(p => p -> List(vector)))
    f.backend.choose(policy,"d3-retired",IndexingChoice.Disable)
    val scope=query(Semantic).withReader("d3-reader").scope.copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("controlled"))))
    def request(mode: RetrievalMode)=restricted(requested(mode,"alpha").copy(scope=scope),"kept","wrong","hidden","off")
    val draft=kept.copy(version="head-2",chunks=List(InputChunk("draft","alpha alpha",provenance)))
    index.unit { u =>
      u.put(draft)
      assertEquals(u.rank(request(Semantic),Some(vector)).refs,
        List(RankedRef("kept","version-1",Some(pins("kept")),0,"installed",false,0L,Some(0.0),1.0,1)))
      assertEquals(u.rank(request(Lexical),None).refs,List(RankedRef("kept","head-2",None,0,"draft",true,2L,None,2.0,1)))
      u.describe(kept.id,draft.version,Vector.empty,draft.audience,true,false,None)
      assertEquals(u.rank(request(Semantic),Some(vector)).refs,Nil)
      u.describe(kept.id,draft.version,kept.attributes,draft.audience,true,false,None)
      u.setAdmissionMembership("d3-reader","d3-shared",false)
      assertEquals(u.rank(request(Lexical),None).refs,Nil)
    }
  }

  test("D3 one common-word probe counts effective zero-credit pieces across restricted sources") {
    val index=fixture(Some(profile),1).index
    val word=projection("best","w"->"alpha alpha") -> List(opposite)
    val near=projection("near","z"->"veto alpha") -> List(vector)
    val outsider=projection("outsider","o"->"alpha alpha alpha") -> List(vector)
    val pins=publishRanked(index,List(word,near,outsider))
    val bulk=(0 until 10).map(i => projection(s"bulk-$i",(0 until 999).map(n => s"p$n"->"quiet")*) -> List.fill(999)(orthogonal))
    val tail=projection("tail",(0 until 8).map(n => s"t$n"->"quiet")*) -> List.fill(8)(orthogonal)
    val extra=projection("extra","x"->"quiet") -> List(orthogonal)
    val r=requested(Hybrid,"alpha or -veto").copy(policy=WordCandidates.BoundedPieces,sourceOrder=SourceOrder.Utf8)
    val ids=Vector("near","best","tail")++(0 until 1050).map(i => s"gap-$i")++bulk.map(_._1.id)
    val best=RankedRef("best","version-1",Some(pins("best")),0,"w",true,2L,Some(2.0),1d/61+1d/62,1)
    val close=RankedRef("near","version-1",Some(pins("near")),0,"z",true,1L,Some(0.0),1d/62+1d/61,1)
    val rare=Ranked(List(best,close),2L,CountScope.CandidateWindow,Some(2L),Some(1L))
    assertEquals(rankAt(index,restricted(r,ids*)),rare)
    publishRanked(index,bulk++List(tail,extra))
    assertEquals(rankAt(index,restricted(r,(ids :+ "extra")*)),
      Ranked(List(close.copy(score=2d/61)),1L,CountScope.CandidateWindow,Some(2L),Some(1L)))
    assertEquals(rankAt(index,restricted(r,ids*)),rare)
  }

  test("D3 veto on both cuts does not refill or lose the second witness on a source page") {
    val index=fixture(Some(profile),3).index
    val inputs=List(projection("a","first"->"alpha alpha alpha","second"->"quiet") -> List(orthogonal,orthogonal),
      projection("b","word"->"alpha alpha") -> List(opposite),projection("v","nearest"->"veto") -> List(vector),
      projection("w","winner"->"alpha alpha alpha alpha veto") -> List(opposite),projection("backup","backup"->"alpha") -> List(orthogonal),
      projection("outside","o"->"alpha alpha alpha alpha alpha") -> List(vector))
    val pins=publishRanked(index,inputs)
    def inside(r: RankRequest) = restricted(r.copy(scope=r.scope.copy(among=Some(SourceIds.of(pins.keySet)))),"a","b","v","w","backup")
    val r=inside(requested(Hybrid,"alpha").copy(excluded=Vector(term("veto")),sourceOrder=SourceOrder.Utf8))
    val a=RankedRef("a","version-1",Some(pins("a")),0,"first",true,3L,Some(1.0),2d/61,1)
    val second=RankedRef("a","version-1",Some(pins("a")),1,"second",false,0L,Some(1.0),1d/62,2)
    val b=RankedRef("b","version-1",Some(pins("b")),0,"word",true,2L,Some(2.0),1d/62+1d/63,1)
    val whole=Ranked(List(a,second,b),2L,CountScope.CandidateWindow,Some(6L),Some(3L))
    assertEquals(rankAt(index,r),whole)
    assertEquals(rankAt(index,r.copy(page=RankPage.Page(0,1))),whole.copy(refs=List(a,second)))
    val lexical=rankAt(index,inside(requested(Lexical,"alpha").copy(page=RankPage.Page(0,1))))
    assertEquals(lexical,Ranked(List(RankedRef("w","version-1",None,0,"winner",true,4L,None,4.0,1)),4L,CountScope.ExactMatches,None,None))
  }

  test("D3 expiring a restricted rank in flight refuses the whole selection") {
    val index=fixture(Some(profile),3).index
    val inputs=List("a","b","c","outside").map(id => projection(id,"piece"->"alpha") -> List(vector))
    val pins=publishRanked(index,inputs)
    val r=restricted(requested(Semantic,"").copy(sourceOrder=SourceOrder.Utf8),"a","b","c")
    val within=5.seconds
    val refs=List("a","b","c").map(id => RankedRef(id,"version-1",Some(pins(id)),0,"piece",false,0L,Some(0.0),1.0,1))
    // Use this adapter's own interrupt points. The clock stands still on the control read; on the second
    // it reaches the deadline partway through the same selection, never at entry.
    var samples=0
    def timed(expire: Int) = r.copy(deadline=ReadDeadline.within(within,() => {
      samples+=1
      if(samples>=expire) within.toNanos else 0L
    }))
    assertEquals(rankAt(index,timed(Int.MaxValue)),Ranked(refs,3L,CountScope.CandidateWindow,Some(3L),Some(3L)))
    val halfway=(samples/2).max(4)
    samples=0
    val e=intercept[RetrievalError](rankAt(index,timed(halfway)))
    assertEquals((e.code,e.reason),("unavailable",Some(UnavailableReason.DeadlineExceeded)))
  }

  test("T3 chunk window and source window cut different candidates; completed exact scan reports rows, not sources") {
    val index=fixture(Some(profile),2).index
    val pins=publishRanked(index,Seq(projection("crowd","z"->"alpha","a"->"alpha","b"->"alpha") -> List.fill(3)(vector),
      projection("next","second"->"alpha") -> List(opposite)))
    val r=requested(Semantic,"alpha")
    val complete=rankAt(index,r)
    assertEquals(complete,Ranked(List(
      RankedRef("crowd","version-1",Some(pins("crowd")),0,"z",false,0L,Some(0.0),1.0,1),
      RankedRef("crowd","version-1",Some(pins("crowd")),1,"a",false,0L,Some(0.0),1.0,2)),
      1L,CountScope.CandidateWindow,Some(2),Some(2L)))
    val sources=rankAt(index,r.copy(window=SemanticWindow.Sources,scan=SemanticScan.BestEffort))
    assertEquals(evidence(sources),List(("crowd","z",1),("next","second",1)))
    assertEquals(sources.refs.map(_.score),List(1.0,-1.0))
    assertEquals(sources.legRows,Some(2L))
    val onlyNext=r.copy(scope=r.scope.copy(among=Some(SourceIds.of(Set("next")))))
    assertEquals(rankAt(index,onlyNext),Ranked(List(RankedRef("next","version-1",Some(pins("next")),0,"second",false,0L,Some(2.0),-1.0,1)),
      1L,CountScope.CandidateWindow,Some(2),Some(1L)))
    assertEquals(rankAt(index,onlyNext.copy(scope=onlyNext.scope.copy(among=Some(SourceIds.of(Set.empty))))),
      Ranked(Nil,0L,CountScope.CandidateWindow,Some(2),Some(0L)))
  }

  test("T3 completed ranking refuses a missing required vector instead of returning a shorter window") {
    val f=fixture(Some(profile),2)
    val index=f.index
    val pin=publishRanked(index,Seq(projection("source","near"->"alpha","second"->"alpha") -> List(vector,orthogonal)))("source")
    val request=requested(Semantic,"")
    assertEquals(rankAt(index,request),Ranked(List(
      RankedRef("source","version-1",Some(pin),0,"near",false,0L,Some(0.0),1.0,1),
      RankedRef("source","version-1",Some(pin),1,"second",false,0L,Some(1.0),0.0,2)),
      1L,CountScope.CandidateWindow,Some(2L),Some(2L)))
    f.backend.omitPublishedVector(f.namespace,"source",1)
    val refused=intercept[RetrievalError](rankAt(index,request))
    assertEquals((refused.code,refused.reason),("unavailable",Some(UnavailableReason.Incomplete)))
  }

  test("T3 hybrid ranking reports a widened bound even with an empty index") {
    val index=fixture(Some(profile),Int.MaxValue/2+1).index
    val r=requested(Hybrid,"alpha")
    val expected=Ranked(Nil,0L,CountScope.CandidateWindow,Some(2147483648L),Some(0L))
    assertEquals(rankAt(index,r),expected)
    assertEquals(rankAt(index,r.copy(page=RankPage.Page(0,1))),expected)
  }

  test("T3 ties use source order at the vector cut, word cut, union ranks and page; ordinal before chunk id") {
    val index=fixture(Some(profile),1).index
    val first="3a000000-0000-0000-0000-000000000000"
    val second="3a900000-0000-0000-0000-000000000000"
    val near="nearest"
    val pins=publishRanked(index,Seq(projection(first,"z"->"alpha","a"->"alpha") -> List(orthogonal,orthogonal),
      projection(second,"other"->"alpha") -> List(orthogonal),projection(near,"near"->"quiet") -> List(vector)))
    val within=Some(SourceIds.of(Set(first,second)))
    val tied=requested(Semantic,"").copy(sourceOrder=SourceOrder.Utf8)
    assertEquals(evidence(rankAt(index,tied.copy(scope=tied.scope.copy(among=within)))),List((first,"z",1)))
    // Ordinary search still cuts a window of sources in its encoded order.
    val ordinary=index.search(query(Semantic).copy(among=within))
    assertEquals(ordinary.hits.map(h => (h.id,h.chunk.id)),List((second,"other")))
    val hybrid=tied.copy(mode=Hybrid,plan=Some(LexicalRule.compileWeb("alpha")))
    val fused=rankAt(index,hybrid)
    assertEquals(evidence(fused),List((first,"z",1),(near,"near",1)))
    assertEquals(fused.refs.map(_.score),List(1d/61+1d/62,1d/61))
    assertEquals(evidence(rankAt(index,hybrid.copy(sourceOrder=SourceOrder.Encoded))),List((second,"other",1),(near,"near",1)))
    val lexical=requested(Lexical,"alpha").copy(sourceOrder=SourceOrder.Utf8,page=RankPage.Page(1,1))
    assertEquals(evidence(rankAt(index,lexical)),List((second,"other",1)))
    assertEquals(evidence(rankAt(index,lexical.copy(sourceOrder=SourceOrder.Encoded))),List((first,"z",1),(first,"a",2)))
    val members=membership(ValueCorpus.Heads,clause("alpha")).copy(scope=tied.scope.copy(among=within))
    val a=MemberRef(first,"version-1",None,Vector(MemberMatch(0,0,"z")))
    val b=MemberRef(second,"version-1",None,Vector(MemberMatch(0,0,"other")))
    assertEquals(memberRows(index,members.copy(sourceOrder=SourceOrder.Utf8)),Vector(a,b))
    assertEquals(memberRows(index,members.copy(sourceOrder=SourceOrder.Encoded)),Vector(b,a))
    val pubs=members.copy(corpus=ValueCorpus.Publications)
    val aPub=a.copy(publication=Some(pins(first)))
    val bPub=b.copy(publication=Some(pins(second)))
    assertEquals(memberRows(index,pubs.copy(sourceOrder=SourceOrder.Utf8)),Vector(aPub,bPub))
    assertEquals(memberRows(index,pubs.copy(sourceOrder=SourceOrder.Encoded)),Vector(bPub,aPub))
    // Different winners at each cut: both tied word matches enter the union, with distinct source-key ranks.
    val wider=fixture(Some(profile),2).index
    publishRanked(wider,Seq(projection(first,"first"->"alpha") -> List(orthogonal), projection(second,"second"->"alpha") -> List(orthogonal),
      projection(near,"near"->"quiet") -> List(vector)))
    val both=rankAt(wider,hybrid)
    assertEquals(both.refs.map(r => r.source -> r.score),List(first -> (1d/61+1d/62),second -> (1d/62+1d/63),near -> (1d/61)))
  }

  test("T3 page evidence is limited to the retained candidates, not a second per-source search") {
    val index=fixture(Some(profile),2).index
    val old=projection("old","z"->"alpha","a"->"alpha alpha alpha","outside"->"beta")
    val pins=publishRanked(index,Seq(old -> List(vector,orthogonal,opposite),projection("other","only"->"alpha") -> List(vector)))
    val r=requested(Semantic,"alpha").copy(page=RankPage.Page(0,1))
    index.unit { u =>
      u.put(old.copy(version="head-2",chunks=List(InputChunk("draft","beta",provenance))))
      // Both distance-zero pieces fill the exact window. The adjacent a could be the second witness only by refilling.
      val exact=r.copy(scope=r.scope.copy(among=Some(SourceIds.of(Set("old","other")))))
      assertEquals(u.rank(exact,Some(vector)),Ranked(List(RankedRef("old","version-1",Some(pins("old")),0,"z",false,0L,Some(0.0),1.0,1)),
        2L,CountScope.CandidateWindow,Some(2L),Some(2L)))
      assertEquals(u.rank(requested(Lexical,"beta"),None),
        Ranked(List(RankedRef("old","head-2",None,0,"draft",true,1L,None,1.0,1)),1L,CountScope.ExactMatches,None,None))
    }
  }

  test("T3 a saved compatible-publication ref still needs live delivery admission after writes") {
    val f=fixture(Some(profile),2)
    val index=f.open(Some(profile),2,Some(IndexingPolicy(true,allowOptIn=true,allowOptOut=true)))
    val source=projection("shared-source","selected"->"alpha").copy(owners=Set("owner"),admissionOwner=Some("owner"))
    val pin=publishRanked(index,Seq(source -> List(vector)))(source.id)
    val reader=query(Semantic).withReader("rank-reader")
    val r=requested(Semantic,"alpha").copy(scope=reader.scope)
    index.unit { u =>
      List("rank-reader","owner").foreach { account =>
        u.setAdmissionEnabled(account,true)
        u.setAdmissionMembership(account,"shared",true)
      }
      val selected=u.rank(r,Some(vector))
      assertEquals(selected.refs,List(RankedRef(source.id,"version-1",Some(pin),0,"selected",false,0L,Some(0.0),1.0,1)))
      val ref=selected.refs.head
      val lexical=reader.copy(mode=Lexical)
      val draft=source.copy(id="head-only",version="draft-1")
      u.put(draft)
      val draftScope=lexical.scope.copy(among=Some(SourceIds.of(Set(draft.id))))
      val draftRef=u.members(membership(ValueCorpus.Heads,clause("alpha")).copy(scope=draftScope),Vector.empty[MemberRef])(_ :+ _).head
      assertEquals(draftRef,MemberRef(draft.id,"draft-1",None,Vector(MemberMatch(0,0,"selected"))))
      // For compatible account-controlled publications, visible(hit) can check this pin and T2 scope without ranking.
      val named=RetrievalHit(ref.source,ref.version,ref.publication.get,Some(profile.id),Some(profile.space.id),
        InputChunk(ref.chunkId,"",provenance),ref.score)
      u.put(projection("unrelated-budget-row","row"->"units").copy(owners=Set("budget")))
      assert(u.visible(reader,named))
      u.setAdmissionMembership("rank-reader","shared",false)
      assert(u.visible(query(Semantic),named)) // The immutable pin still exists, but the original reader may not deliver it.
      assert(!u.visible(reader,named))
      assert(!u.visible(lexical,draftRef.source))
      u.setAdmissionMembership("rank-reader","shared",true)
      u.purge(source.id)
      assert(!u.visible(reader,named))
    }
  }

  test("T3 a positive whole-read deadline takes precedence over a late membership fold failure") {
    val index=fixture(None).index
    index.put(projection("member","match"->"alpha"))
    val within=5.seconds
    val request=membership(ValueCorpus.Heads,clause("alpha")).copy(deadline=ReadDeadline.Within(within))
    val rejected=RetrievalError("invalid","caller rejected membership")
    val early=intercept[RetrievalError](index.read(_.members(request,())((_,_) => throw rejected)))
    assertEquals(early,rejected)
    var folded=false
    val late=intercept[RetrievalError] {
      index.read(_.members(request,()) { (_,_) =>
        folded=true
        Thread.sleep(within.toMillis)
        throw rejected
      })
    }
    assert(folded)
    assertEquals((late.code,late.reason),("unavailable",Some(UnavailableReason.DeadlineExceeded)))
  }

  test("T3 a maximal explicit scope is logical input, not a single transport packet") {
    val index=fixture(Some(profile),1).index
    val ids=(0 until 1000).iterator.map { i =>
      val suffix=i.toString
      "x"*(8192-suffix.length)+suffix
    }.toSet
    val r=requested(Semantic,"")
    val scope=r.scope.copy(among=Some(SourceIds.of(ids)))
    assertEquals(rankAt(index,r.copy(scope=scope)),Ranked(Nil,0L,CountScope.CandidateWindow,Some(1L),Some(0L)))
    assertEquals(memberRows(index,membership(ValueCorpus.Heads,clause("alpha")).copy(scope=scope)),Vector.empty[MemberRef])
  }

  test("T3 explicit exclusions drop either leg after cuts, never refill, and renumber surviving ranks") {
    val index=fixture(Some(profile),2).index
    publishRanked(index,Seq(projection("near","vector-veto"->"tunnel") -> List(vector),
      projection("middle","kept"->"copper") -> List(orthogonal), projection("far","word-veto"->"copper copper tunnel") -> List(opposite),
      projection("unselected","backup"->"copper") -> List(opposite)))
    val r=requested(Hybrid,"copper")
    val minus=rankAt(index,r.copy(plan=Some(LexicalRule.compileWeb("copper -tunnel"))))
    assertEquals(minus.refs.map(p => (p.source,p.matched,p.credit,p.score)),
      List(("middle",true,1L,1d/61+1d/62),("unselected",true,1L,1d/62+1d/63),("near",false,0L,1d/61)))
    val excluded=rankAt(index,r.copy(excluded=Vector(term("tunnel"),term("the"))))
    assertEquals(excluded.refs.map(p => (p.source,p.score)),List("middle" -> (2d/61)))
    assertEquals((excluded.legRows,excluded.total),(Some(2L),1L))
    val semantic=rankAt(index,r.copy(mode=Semantic,excluded=Vector(term("tunnel"))))
    assertEquals(semantic.refs.map(p => (p.source,p.matched,p.credit,p.score)),List(("middle",false,0L,0.0)))
    assertEquals(semantic.legRows,Some(2L))
  }

  test("T3 Every reaches already installed other-space pieces, never an uninstalled head") {
    val f=fixture(Some(otherProfile),1)
    val policy=IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
    val waiting=projection("waiting","old"->"alpha alpha alpha").copy(owners=Set("published-owner"))
    val oldPin=publishRanked(f.open(Some(otherProfile),1,Some(policy)),Seq(waiting -> List(vector)))("waiting")
    val index=f.open(Some(profile),1,Some(policy))
    val pins=publishRanked(index,Seq(projection("near","z"->"quiet").copy(owners=Set("active-owner")) -> List(vector),
      projection("far","word"->"alpha alpha").copy(owners=Set("active-owner")) -> List(opposite)))
    index.put(projection("draft","draft"->"alpha alpha alpha alpha").copy(owners=Set("active-owner")))
    index.put(waiting.copy(version="draft-2",owners=Set("head-owner"),chunks=List(InputChunk("new","alpha other",provenance))))
    val r=requested(Hybrid,"alpha").copy(policy=WordCandidates.BoundedPieces)
    val embedded=rankAt(index,r)
    assertEquals(embedded.refs.map(p => (p.source,p.distance,p.score)),List(("far",Some(2.0),1d/61+1d/62),("near",Some(0.0),1d/61)))
    val every=rankAt(index,r.copy(reach=HybridReach.Every))
    assertEquals(every.refs.map(p => (p.source,p.distance,p.score)),List(("near",Some(0.0),1d/61),("waiting",None,1d/61)))
    assertEquals(every.refs.last,RankedRef("waiting","version-1",Some(oldPin),0,"old",true,3L,None,1d/61,1))
    val shortScope=r.scope.copy(among=Some(SourceIds.of(Set("near","waiting"))))
    val wider=f.open(Some(profile),2,Some(policy))
    assertEquals(rankAt(wider,r.copy(scope=shortScope,reach=HybridReach.Every)).refs.map(_.source),List("near","waiting"))
    val zero=rankAt(wider,r.copy(scope=shortScope,reach=HybridReach.Every,plan=Some(LexicalRule.compileWeb("-quiet")))).refs.last
    assertEquals(zero,RankedRef("waiting","version-1",Some(oldPin),0,"old",true,0L,None,0.0,1))
    assertEquals(rankAt(wider,r.copy(scope=shortScope,reach=HybridReach.Every,plan=Some(LexicalRule.compileWeb("the")))).refs.map(_.source),List("near"))
    val published=membership(ValueCorpus.Publications,clause("alpha")).copy(sourceOrder=SourceOrder.Utf8)
    val heads=published.copy(corpus=ValueCorpus.Heads)
    val farHead=MemberRef("far","version-1",None,Vector(MemberMatch(0,0,"word")))
    val draftHead=MemberRef("draft","version-1",None,Vector(MemberMatch(0,0,"draft")))
    val current=MemberRef("waiting","draft-2",None,Vector(MemberMatch(0,0,"new")))
    val farPub=farHead.copy(publication=Some(pins("far")))
    val incompatible=MemberRef("waiting","version-1",Some(oldPin),Vector(MemberMatch(0,0,"old")))
    assertEquals(memberRows(index,published),Vector(farPub,incompatible))
    assertEquals(memberRows(index,heads),Vector(draftHead,farHead,current))

    f.backend.choose(policy,"head-owner",IndexingChoice.Disable)
    assertEquals(memberRows(index,heads),Vector(draftHead,farHead))
    assertEquals(memberRows(index,published),Vector(farPub,incompatible))
    assertEquals(rankAt(index,r.copy(reach=HybridReach.Every)).refs,List(
      RankedRef("near","version-1",Some(pins("near")),0,"z",false,0L,Some(0.0),1d/61,1),
      RankedRef("waiting","version-1",Some(oldPin),0,"old",true,3L,None,1d/61,1)))

    f.backend.choose(policy,"head-owner",IndexingChoice.Enable)
    f.backend.choose(policy,"published-owner",IndexingChoice.Disable)
    assertEquals(memberRows(index,heads),Vector(draftHead,farHead,current))
    assertEquals(memberRows(index,published),Vector(farPub))
    assertEquals(rankAt(index,r.copy(reach=HybridReach.Every)).refs,List(
      RankedRef("far","version-1",Some(pins("far")),0,"word",true,2L,Some(2.0),1d/61+1d/62,1),
      RankedRef("near","version-1",Some(pins("near")),0,"z",false,0L,Some(0.0),1d/61,1)))
    assertEquals(rankAt(index,requested(Lexical,"alpha")).refs,List(
      RankedRef("draft","version-1",None,0,"draft",true,4L,None,4.0,1),
      RankedRef("far","version-1",None,0,"word",true,2L,None,2.0,1),
      RankedRef("waiting","draft-2",None,0,"new",true,1L,None,1.0,1)))
  }

  test("T3 zero-credit effective matches may enter only the bounded word leg; listing enters neither") {
    val index=fixture(Some(profile),1).index
    publishRanked(index,Seq(projection("near","blue"->"blue") -> List(vector),projection("far","plain"->"quiet") -> List(orthogonal)))
    val r=requested(Hybrid,"-blue")
    assertEquals(evidence(rankAt(index,r)),List(("near","blue",1)))
    val bounded=r.copy(policy=WordCandidates.BoundedPieces)
    assertEquals(rankAt(index,bounded).refs.map(p => (p.source,p.matched,p.credit,p.score)),
      List(("near",false,0L,1d/61),("far",true,0L,1d/62)))
    for (p <- WordCandidates.values; text <- List("","the")) {
      val read=rankAt(index,r.copy(policy=p,plan=Some(LexicalRule.compileWeb(text))))
      assertEquals(evidence(read),List(("near","blue",1)))
      assertEquals((read.refs.head.matched,read.refs.head.credit),(text.isEmpty,0L))
    }
  }

  test("T3 bounded Hybrid probes 10000/10001 exact matches of its reach, after scope") {
    val f=fixture(Some(profile),1)
    val index=f.index
    val r=requested(Hybrid,"alpha or -veto").copy(policy=WordCandidates.BoundedPieces)
    assertEquals(rankAt(index,r),Ranked(Nil,0L,CountScope.CandidateWindow,Some(2),Some(0L)))
    val bulk=(0 until 10).map(i => projection(s"bulk-$i",(0 until 999).map(n => s"p$n"->"quiet")*) -> List.fill(999)(orthogonal))
    val word=projection("best","w"->"alpha") -> List(opposite)
    val near=projection("near","z"->"veto alpha") -> List(vector)
    val tail=projection("tail",(0 until 8).map(n => s"t$n"->"quiet")*) -> List.fill(8)(orthogonal)
    val extra=projection("extra","x"->"quiet") -> List(orthogonal)
    val hidden=projection("hidden","x"->"alpha alpha").copy(audience=Set("other")) -> List(vector)
    publishRanked(index,bulk++Seq(word,near,tail,extra,hidden))
    val vetoed=AttributeFilter.Not(AttributeFilter.Equal(field,AttributeValue("extra")))
    index.unit(_.describe("extra","version-1",Vector(ProjectionAttribute(field,AttributeValue("extra"))),Set("reader"),true,false,None))
    // Best takes the independent word slot by source key ("best" < "near") at the inclusive boundary.
    assertEquals(rankAt(index,r.copy(scope=r.scope.copy(filters=Vector(vetoed)))).refs.map(p => (p.source,p.score)),
      List(("best",1d/61+1d/62),("near",1d/62+1d/61)))
    assertEquals(rankAt(index,r).refs.map(p => (p.source,p.score)),List(("near",2d/61)))
    assertEquals(rankAt(index,r.copy(policy=WordCandidates.AllMatches)).refs.map(_.source),List("best","near"))
  }

  test(RankingContract.BoundedLexical) {
    val index=fixture(None).index
    val featured=projection("featured",((0 until 8).map(i => s"p$i"->"alpha") :+ ("ninth"->"alpha alpha alpha"))*)
    index.put(featured)
    val r=requested(Lexical,"alpha").copy(policy=WordCandidates.BoundedPieces,page=RankPage.Page(0,1),perSource=1)
    def top(request: RankRequest): (List[(String,String,Double)],Long) = {
      val answer=rankAt(index,request)
      (answer.refs.map(p => (p.source,p.chunkId,p.score)),answer.total)
    }
    val ninth=List(("featured","ninth",3.0))
    assertEquals(top(r),(ninth,1L))
    val ordinaryPieces=(0 until 5000).map(i => InputChunk(s"p$i","alpha",provenance)).toList
    for (i <- 0 until 40) index.put(projection(s"z$i").copy(chunks=if(i==39) ordinaryPieces.drop(9) else ordinaryPieces))
    val extra=projection("zz","extra"->"alpha").copy(audience=Set("other"))
    index.put(extra)
    assertEquals(top(r),(ninth,41L))
    index.unit(_.describe(extra.id,extra.version,extra.attributes,Set("reader"),true,false,None))
    assertEquals(top(r),(List(("featured","p0",1.0)),42L))
    assertEquals(top(r.copy(policy=WordCandidates.AllMatches)),(ninth,42L))
  }

  test("T3 members are complete beyond the window, select the lowest ordinal and apply exclusions per corpus and clause") {
    val index=fixture(Some(profile),1).index
    val first=projection("one","z"->"alpha","a"->"alpha alpha","veto"->"tunnel")
    val second=projection("two","quiet"->"quince","next"->"alpha tunnel","later"->"alpha")
    val third=projection("three","a"->"alpha","b"->"quince")
    val pins=publishRanked(index,List(first,second,third).map(p => p -> List.fill(p.chunks.size)(vector)))
    val alpha=clause("alpha")
    val without=alpha.copy(excluded=Vector(term("tunnel"),term("the")))
    val combined=MemberClause(LexicalRule.compileTerm(Vector("alpha","quince")),Vector.empty,Vector.empty)
    val scoped=clause("quince").copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("only-now"))))
    index.unit(_.describe("three","version-1",Vector(ProjectionAttribute(field,AttributeValue("only-now"))),Set("reader"),true,false,None))
    val heads=membership(ValueCorpus.Heads,alpha,without,combined,scoped,clause("the"))
    val expected=Vector(MemberRef("one","version-1",None,Vector(MemberMatch(0,0,"z"))),
      MemberRef("three","version-1",None,Vector(MemberMatch(0,0,"a"),MemberMatch(1,0,"a"),MemberMatch(3,1,"b"))),
      MemberRef("two","version-1",None,Vector(MemberMatch(0,1,"next"))))
    assertEquals(memberRows(index,heads.copy(sourceOrder=SourceOrder.Utf8)),expected)
    val pubs=memberRows(index,heads.copy(corpus=ValueCorpus.Publications,sourceOrder=SourceOrder.Utf8))
    assertEquals(pubs,Vector(expected(0).copy(publication=Some(pins("one")),matches=Vector(MemberMatch(0,0,"z"),MemberMatch(1,0,"z"))),
      expected(1).copy(publication=Some(pins("three"))),expected(2).copy(publication=Some(pins("two")),matches=Vector(MemberMatch(0,1,"next"),MemberMatch(1,2,"later")))))
  }

  test("T3 reader admission, metadata scope and availability gate all modes, both reaches and both membership corpora") {
    val f=fixture(Some(profile),2)
    val policy=IndexingPolicy(true,allowOptIn=true,allowOptOut=true)
    val index=f.open(Some(profile),2,Some(policy))
    def owned(id: String,owner: String): SourceProjection = projection(id,"piece"->"alpha").copy(
      audience=Set("not-reader"),owners=Set(owner),admissionOwner=Some(owner))
    val kept=owned("kept","owner")
    val others=List(owned("archived","owner").copy(archived=true),owned("expired","owner").copy(expiresAt=Some(query(Lexical).now)),
      owned("ineligible","owner").copy(eligible=false),owned("wrong-field","owner").copy(attributes=Vector.empty),
      owned("hidden","stranger"),owned("withdrew","retired"))
    index.unit { u =>
      List("reader","owner","retired","stranger").foreach(u.setAdmissionEnabled(_,true))
      List("reader","owner","retired").foreach(u.setAdmissionMembership(_,"shared",true))
    }
    publishRanked(index,(kept::others).map(p => p -> List(vector)))
    f.backend.choose(policy,"retired",IndexingChoice.Disable)
    val scope=query(Lexical).withReader("reader").scope.copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("controlled"))),
      among=Some(SourceIds.of((kept::others).map(_.id).toSet)))
    index.unit { u =>
      def verify(expected: List[String]): Unit = {
        for (m <- modes; reach <- HybridReach.values) {
          val r=requested(m,"alpha").copy(scope=scope,reach=reach,policy=WordCandidates.BoundedPieces)
          assertEquals(u.rank(r,Option.when(m!=Lexical)(vector)).refs.map(_.source),expected)
        }
        for (corpus <- ValueCorpus.values) {
          val r=membership(corpus,clause("alpha")).copy(scope=scope)
          assertEquals(u.members(r,List.empty[String])((acc,p) => p.source::acc),expected)
        }
      }
      verify(List("kept"))
      u.setAdmissionMembership("reader","shared",false)
      verify(Nil)
    }
  }

  test("T3 refuses invalid bounds and invalid plans even on an empty scope; vector guards still run") {
    val index=fixture(Some(profile),1).index
    val lexical=requested(Lexical,"alpha")
    val semantic=requested(Semantic,"")
    for (invalid <- List(lexical.copy(perSource=0),lexical.copy(perSource=3),lexical.copy(page=RankPage.WholeWindow),
      lexical.copy(page=RankPage.Page(-1,1)),lexical.copy(page=RankPage.Page(0,0)),lexical.copy(page=RankPage.Page(0,1001)),lexical.copy(plan=None),
      lexical.copy(excluded=Vector(term("alpha"))),lexical.copy(plan=lexical.plan.map(p => p.copy(rule=p.rule.copy(specSha256="other")))),
      semantic.copy(page=RankPage.Page(1,1)),semantic.copy(window=SemanticWindow.Sources),semantic.copy(excluded=Vector.fill(2049)(term("alpha"))),
      semantic.copy(deadline=ReadDeadline.Within(Duration.Zero)))) {
      assertEquals(intercept[RetrievalError](rankAt(index,invalid)).code,"invalid")
    }
    val member=membership(ValueCorpus.Heads,clause("alpha"))
    val filter=AttributeFilter.Equal(field,AttributeValue("one"))
    for (invalid <- List(member.copy(clauses=Vector.empty),member.copy(clauses=Vector.fill(17)(clause("alpha"))),
      member.copy(clauses=Vector(clause("alpha").copy(excluded=Vector.fill(2049)(term("alpha"))))),
      member.copy(scope=member.scope.copy(filters=Vector.fill(64)(filter)),clauses=Vector(clause("alpha").copy(filters=Vector(filter)))),
      member.copy(deadline=ReadDeadline.Within(Duration.Zero)))) {
      assertEquals(intercept[RetrievalError](memberRows(index,invalid)).code,"invalid")
    }
    assertEquals(intercept[RetrievalError](index.read(_.rank(semantic,None))).reason,Some(UnavailableReason.EmbeddingFailed))
    assertEquals(intercept[RetrievalError](rankAt(fixture(None).index,semantic)).reason,Some(UnavailableReason.NotConfigured))
    assertEquals(intercept[RetrievalError](index.read(_.rank(semantic,Some(List(1.0))))).code,"invalid")
  }
}

private[retrieval] object RankingContract {
  /** The contract's name of its heaviest Lexical case, which plants more than 200,000 exact matches. A leg that
    * declares a bound of its own for this case names it by this value (`PostgresRetrievalContractTest.CaseBounds`). */
  val BoundedLexical = "T3 bounded Lexical cuts to eight per source above 200000 exact matches, without changing source totals"
}
