package ponygirls.retrieval.postgres

import java.sql.Connection
import java.util.UUID
import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field,profile,provenance,query,vector}
import ponygirls.retrieval.lexical.LexicalRule

class ManifestRankAdmissionTest extends munit.FunSuite {
  import Jdbc.*
  import ManifestRankAdmissionFixture.*
  import RetrievalMode.*

  private val mode=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
  private val broadReader="broad-reader"
  private val narrowReader="narrow-reader"
  private val broadGroup="broad-group"
  private val narrowGroup="narrow-group"
  private val active=header.copy(attributes=attributes("active"))
  private val blocked=header.copy(attributes=attributes("blocked"))
  private val orthogonal=List(0d,1d,0d)
  private val opposite=List(-1d,0d,0d)

  private def fixture(window: Int)(run: (Connection,PostgresRetrieval) => Unit): Unit = PostgresBackend.tx { c =>
    val schema="rank_admission_"+UUID.randomUUID().toString.replace("-","")
    exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
    exec(c,s"CREATE SCHEMA $schema")
    exec(c,s"SET LOCAL search_path TO $schema,public")
    val adapter=index("manifest-rank-admission",profile,window)
    adapter.initialize(c)
    run(c,adapter)
    exec(c,s"DROP SCHEMA $schema CASCADE")
    ()
  }
  private def row(id: String,text: String,v: List[Double]) = (InputChunk(id,text,provenance),Some(v))
  private def allow(u: RetrievalUnit,account: String,group: String): Unit = {
    u.setAdmissionEnabled(account,true)
    u.setAdmissionMembership(account,group,true)
  }
  private def amongst(r: RankRequest,ids: String*): RankRequest = r.copy(scope=r.scope.copy(among=Some(SourceIds.of(ids.toSet))))
  private def result(refs: List[RankedRef],total: Long,limit: Long,legRows: Long): Ranked =
    Ranked(refs,total,CountScope.CandidateWindow,Some(limit),Some(legRows))

  test("Manifest rank retains current pins, logical tie keys and both legs across clipped carried and whole installs") {
    fixture(3) { (c,adapter) =>
      val carried="a-carried"; val whole="b-whole"; val wordHead="c-words"
      val hidden="0-blocked"; val optedOut="0-opted-out"
      val carryOwner="carried-owner"; val optedOwner="opted-out-owner"
      val carryFirst=row("z-tie","oak",vector)
      val carrySecond=row("a-tie","copper mute",vector)
      val decoy=row("clipped","copper copper copper copper",vector)
      val parentRows=Vector(decoy,row("clipped-second","quiet",vector),carryFirst,carrySecond,
        row("clipped-tail","copper copper copper copper",vector))
      val (parent,pin,wholePin,wordPin)=unit(c,adapter) { u =>
        List(broadReader,carryOwner,"whole-owner","words-owner","blocked-owner",optedOwner).foreach(allow(u,_,broadGroup))
        List(narrowReader,carryOwner).foreach(allow(u,_,narrowGroup))
        val parent=install(u,carried,"parent",carryOwner,blocked,mode,parentRows,
          Vector(pieces(0,parentRows.take(3)),pieces(3,parentRows.drop(3))),None)
        val lead=Vector(row("lead","quiet",orthogonal))
        val tail=Vector(row("tail","quiet",opposite))
        val pin=install(u,carried,"carried",carryOwner,active,mode,lead++parentRows.slice(2,4)++tail,
          Vector(pieces(0,lead),StagePart.Carried(1,2,2),pieces(3,tail)),Some(parent))
        val wholeRows=Vector(row("word-only","copper copper copper",orthogonal),row("tie","quartz",vector))
        val wholePin=install(u,whole,"whole","whole-owner",active,mode,wholeRows,Vector(pieces(0,wholeRows)),None)
        val wordRows=Vector(InputChunk("word-head","copper copper",provenance) -> None)
        val wordPin=install(u,wordHead,"words","words-owner",header.copy(attributes=attributes("words")),ManifestMode.WordsOnly,
          wordRows,Vector(pieces(0,wordRows)),None)
        for((id,owner,desc) <- List((hidden,"blocked-owner",blocked),(optedOut,optedOwner,active)))
          install(u,id,"whole",owner,desc,mode,Vector(decoy),Vector(pieces(0,Vector(decoy))),None)
        (parent,pin,wholePin,wordPin)
      }
      val reads=adapter.reads(c)
      def eqValue(s: String) = AttributeFilter.Equal(field,AttributeValue(s))
      val filter=AttributeFilter.And(AttributeFilter.Or(eqValue("active"),eqValue("words")),AttributeFilter.Not(eqValue("blocked")))
      val unfiltered=request(broadReader)
      val broad=unfiltered.copy(scope=unfiltered.scope.copy(filters=Vector(filter)))
      def rank(r: RankRequest): Ranked = reads.rank(r,Some(vector))
      def semantic(id: String,pin: ManifestPin,ordinal: Int,chunk: String,place: Int): RankedRef =
        RankedRef(id,pin.version,Some(pin.id),ordinal,chunk,false,0L,Some(0d),1d,place)
      val a=semantic(carried,pin,1,"z-tie",1)
      val a2=semantic(carried,pin,2,"a-tie",2)
      val b=semantic(whole,wholePin,1,"tie",1)
      assertEquals(rank(broad).refs.head.source,optedOut)
      IndexingPreferenceSql.store(c,service,policy).setChoice(optedOwner,IndexingChoice.Disable)
      assertEquals(rank(broad),result(List(a,a2,b),2,3,3))
      assertEquals(rank(broad.copy(page=RankPage.Page(1,1))),result(List(b),2,3,3))
      val narrow=request(narrowReader)
      assertEquals(rank(narrow.copy(scope=narrow.scope.copy(filters=Vector(filter)))),result(List(a,a2),1,3,3))
      val nextWhole=b.copy(ordinal=0,chunkId="word-only",distance=Some(1d),score=0d,placeInSource=2)
      assertEquals(rank(amongst(broad,whole,optedOut,hidden)),result(List(b,nextWhole),1,3,2))
      assertEquals(rank(amongst(broad)),result(Nil,0,3,0))
      def restricted(ids: String*)=broad.copy(restriction=Some(RankRestriction.of(ids)))
      assertEquals(rank(restricted(carried,optedOut,hidden)),result(List(a,a2),1,3,3))
      assertEquals(rank(restricted(whole,optedOut,hidden)),result(List(b,nextWhole),1,3,2))
      val sources=broad.copy(window=SemanticWindow.Sources,scan=RankRequest.SemanticScan.BestEffort)
      assertEquals(rank(sources),result(List(a,b),2,3,2))

      val veto=Vector(LexicalRule.compileTerm(Vector("mute")))
      assertEquals(rank(broad.copy(excluded=veto)),result(List(a,b),2,3,3))
      val words=Some(LexicalRule.compileWeb("copper"))
      val hybrid=broad.copy(mode=Hybrid,reach=HybridReach.Every,plan=words,excluded=veto)
      val wordOnly=b.copy(ordinal=0,chunkId="word-only",matched=true,credit=3L,distance=Some(1d),score=1d/61+1d/63)
      val near=b.copy(score=1d/62,placeInSource=2)
      val first=a.copy(score=1d/61)
      val wordHeadRef=RankedRef(wordHead,wordPin.version,Some(wordPin.id),0,"word-head",true,2L,None,1d/62,1)
      assertEquals(rank(hybrid),result(List(wordOnly,near,first,wordHeadRef),3,6,3))
      assertEquals(rank(hybrid.copy(reach=HybridReach.Embedded)),result(List(wordOnly,near,first),2,6,3))
      val lexical=broad.copy(mode=Lexical,plan=words,page=RankPage.Page(0,10))
      val lexicalRefs=List(wordOnly,wordHeadRef,a2.copy(matched=true,credit=1L,placeInSource=1))
        .map(r => r.copy(publication=None,distance=None,score=r.credit.toDouble))
      assertEquals(reads.rank(lexical,None),Ranked(lexicalRefs,3,CountScope.ExactMatches,None,None))

      val search=query(Semantic).withReader(broadReader).copy(filters=Vector(filter))
      val hits=reads.search(search,Some(vector)).hits
      assertEquals(hits.map(h => (h.id,h.version,h.generation,h.chunk.id)),List((carried,pin.version,pin.id,"z-tie"),
        (whole,wholePin.version,wholePin.id,"tie")))
      assert(hits.forall(reads.visible(search,_)))
      assert(!reads.visible(search,hits.head.copy(version=parent.version,generation=parent.id)))
      assertEquals(reads.manifestPieces(carried,pin,1,2).map(p => (p.ordinal,p.chunkId)),Vector(1 -> "z-tie",2 -> "a-tie"))
      assertEquals(intercept[RetrievalError](reads.manifestPieces(carried,parent,1,2)).code,"conflict")
    }
  }

  test("an admitted half-precision tie precedes a split carried group in either source order") {
    fixture(4) { (c,adapter) =>
      val mixed="a"; val second="🦄"; val near="nearest"
      val carry=Vector(row("clip","plain",vector),row("unknown","plain",orthogonal),row("known","mute",orthogonal))
      val (a,b,n,w)=unit(c,adapter) { u =>
        allow(u,broadReader,broadGroup)
        def whole(id: String,rs: Vector[(InputChunk,Option[List[Double]])])=
          install(u,id,"whole",broadReader,active,mode,rs,Vector(pieces(0,rs)),None)
        whole("outsider",Vector(row("closer","plain",vector),row("mixed","plain",orthogonal)))
        val parent=whole(mixed,carry)
        val a=install(u,mixed,"child",broadReader,active,mode,carry.tail,Vector(StagePart.Carried(0,2,1)),Some(parent))
        val b=whole(second,Vector(row("other","plain",orthogonal)))
        val n=whole(near,Vector(row("far","plain",List(1d,0.20001d,0d)),row("near","plain",List(1d,0.2d,0d))))
        val wordRows=Vector(InputChunk("word","distant",provenance) -> None)
        val word=install(u,"words","v",broadReader,active,ManifestMode.WordsOnly,wordRows,Vector(pieces(0,wordRows)),None)
        (a,b,n,word)
      }
      assertEquals(exec(c,"UPDATE pony_retrieval_mf_pieces SET legacy_tie=true,tie_ordinal=NULL WHERE namespace=? AND chunk_id=?",
        key(adapter.namespace),key("unknown")),1)
      val requestIds=RankRestriction.of(List(near,mixed,second,"words"))
      val q=request(broadReader).copy(restriction=Some(requestIds))
      val ns=key(adapter.namespace)
      val compiler=new RankingSql(ns,4,true,IndexingPreferenceSql.allowsAllSql(service,policy.defaultEnabled,_),manifest=true)
      val wanted=VectorText(ponygirls.retrieval.postgres.Vectors.sql(vector,profile.space.dimensions))
      def hit(id: String,p: ManifestPin,ordinal: Int,chunk: String,d: Double,place: Int)=
        RankedRef(id,p.version,Some(p.id),ordinal,chunk,false,0L,Some(d),1d-d,place)
      def d(y: Float)=1d-1d/math.sqrt(1d+y.toDouble*y.toDouble)
      val leaders=List(hit(near,n,1,"near",d(0.2f),1),hit(near,n,0,"far",d(0.20001f),2))
      val known=hit(mixed,a,1,"known",1d,1); val unknown=hit(mixed,a,0,"unknown",1d,2); val other=hit(second,b,0,"other",1d,1)
      val veto=Vector(LexicalRule.compileTerm(Vector("mute")))
      for((order,last) <- List(SourceOrder.Utf8 -> List(known,unknown),SourceOrder.Encoded -> List(other,known))) {
        val req=q.copy(sourceOrder=order)
        val expected=leaders++last
        val ann=adapter.guardedPage(compiler.approximate(req,profile,wanted))
        assertEquals(rows(c,ann.sql,ann.args*)(r => (r.getString("publication"),r.getInt("ordinal"))),expected.map(r => r.publication.get -> r.ordinal))
        val groups=expected.map(_.source).distinct.size.toLong
        assertEquals(adapter.rank(c,req,Some(vector)),result(expected,groups,4,4))
        assertEquals(adapter.rank(c,req.copy(excluded=veto,page=RankPage.Page(1,1)),Some(vector)),
          result(List(if(order==SourceOrder.Utf8) unknown.copy(placeInSource=1) else other),2,4,4))
      }
      val hybrid=q.copy(mode=Hybrid,plan=Some(LexicalRule.compileWeb("distant")),reach=HybridReach.Every,
        policy=ponygirls.retrieval.lexical.WordCandidates.BoundedPieces,excluded=veto)
      val witnesses=List(leaders.head.copy(score=1d/61),leaders.last.copy(score=1d/62))
      val surviving=unknown.copy(score=1d/63,placeInSource=1)
      val word=RankedRef("words","v",Some(w.id),0,"word",true,1L,None,1d/61,1)
      // Adding the padding source to the restriction makes that same word common. Its independent
      // cut then contributes nothing; neither the vetoed vector slot nor the missing word is refilled.
      ManifestVectorIndexFixture.padIdentical(c,adapter,broadReader)
      exec(c,ManifestAnnIndex.createSql(profile.space.dimensions))
      val schema=one(c,"SELECT current_schema()")(_.getString(1)).get
      c.commit(); c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      exec(c,s"SET LOCAL search_path TO $schema,public")
      val approx=PostgresRetrieval.manifest(adapter.namespace,Some(profile),4,Some(service -> policy),ManifestRankScan.Approximate)
      val common=hybrid.copy(restriction=Some(RankRestriction.of(requestIds.values+"padding")))
      for(handle <- List(adapter,approx)) {
        assertEquals(handle.rank(c,hybrid,Some(vector)),result(witnesses++List(word,surviving),3,8,4))
        assertEquals(handle.rank(c,common,Some(vector)),result(witnesses:+surviving,2,8,4))
      }
    }
  }

  test("the widest inline vector keeps coordinate order across cancellation, and finite extremes stay searchable") {
    fixture(2) { (c,existing) =>
      val width=ponygirls.retrieval.Vectors.maxDimensions
      val wide=profile.copy(space=profile.space.copy(dimensions=width))
      val adapter=index(existing.namespace,wide,2)
      val huge=math.scalb(1d,53)
      val cancel=huge :: (List.fill(width-2)(1d) :+ -huge)
      val axis=1d :: List.fill(width-1)(0d)
      val rows=Vector(row("cancel","word",cancel),row("small","word",axis.map(_*1e-38)),row("large","word",axis.map(_*1e38)))
      val pin=unit(c,adapter) { u =>
        allow(u,broadReader,broadGroup)
        install(u,"wide","v",broadReader,active,ManifestMode.Vectors(wide,ManifestVectorForm.Float32),rows,Vector(pieces(0,rows)),None)
      }
      val reads=adapter.reads(c)
      val r=request(broadReader)
      def hit(i: Int,id: String,place: Int,d: Double)=RankedRef("wide","v",Some(pin.id),i,id,false,0L,Some(d),1d-d,place)
      assertEquals(reads.rank(r,Some(axis)),result(List(hit(1,"small",1,0d),hit(2,"large",2,0d)),1,2,2))
      // Restrict the comparison to the cancellation vector: in coordinate order each 1 rounds
      // away before the large terms cancel. Summing blocks independently changes this score.
      assertEquals(exec(c,"UPDATE pony_retrieval_mf_pieces SET embedding=NULL WHERE namespace=? AND slot>0",key(existing.namespace)),2)
      assertEquals(reads.rank(r.copy(scan=RankRequest.SemanticScan.BestEffort),Some(List.fill(width)(1d))),
        result(List(hit(0,"cancel",1,1d)),1,2,1))
      assertEquals(intercept[RetrievalError](reads.rank(r,Some(axis))).reason,Some(UnavailableReason.Incomplete))
    }
  }

  for((fault,damage) <- List("stored vector" -> "UPDATE pony_retrieval_mf_pieces SET embedding=NULL",
    "physical piece" -> "DELETE FROM pony_retrieval_mf_pieces")) {
    test(s"Completed Manifest rank refuses a missing $fault outside the chunk cut, not an empty scope") {
      fixture(1) { (c,adapter) =>
        val subject="source"
        val empty="empty"
        val before=Vector(row("near","alpha",vector),row("far","beta",opposite))
        val pin=unit(c,adapter) { u =>
          allow(u,broadReader,broadGroup)
          install(u,empty,"zero",broadReader,active,mode,Vector.empty,Vector.empty,None)
          val parent=install(u,subject,"whole",broadReader,active,mode,before,Vector(pieces(0,before)),None)
          install(u,subject,"carried",broadReader,active,mode,before,Vector(StagePart.Carried(0,2,0)),Some(parent))
        }
        val r=request(broadReader)
        val reads=adapter.reads(c)
        def rank(r: RankRequest): Ranked = reads.rank(r,Some(vector))
        val expected=result(List(RankedRef(subject,pin.version,Some(pin.id),0,"near",false,0L,Some(0d),1d,1)),1,1,1)
        assertEquals(rank(r),expected)
        assertEquals(exec(c,s"$damage WHERE namespace=? AND chunk_id=?",key(adapter.namespace),key("far")),1)
        assertEquals(rank(amongst(r,empty)),result(Nil,0,1,0))
        assertEquals(rank(amongst(r)),result(Nil,0,1,0))
        assertEquals(rank(r.copy(scan=RankRequest.SemanticScan.BestEffort)),expected)
        assertEquals(intercept[RetrievalError](rank(r)).reason,Some(UnavailableReason.Incomplete))
      }
    }
  }
}
