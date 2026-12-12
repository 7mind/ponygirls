package chronicle

import chronicle.api.*
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.control.NonFatal
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule,WordCandidates}
import ManifestArchiveInterfaces.*
import ManifestArchiveListDummy.*
import ManifestArchiveListDummy.Event.*

final class ManifestArchiveListTest extends munit.FunSuite {
  private val alice="alice"
  private val east=List(1d,0d,0d)
  private val north=List(0d,1d,0d)
  private val west=List(-1d,0d,0d)
  private val when="2026-01-01T00:00:00.000000001Z"
  private val later="2026-01-01T00:00:00.000000002Z"
  private def uuid(n: Int): UUID = new UUID(0,n)
  private def query(text: String,sort: ArchiveSort=ArchiveSort.Project,direction: SortDirection=SortDirection.Asc,
                    limit: Int=100,relevance: Boolean=false): ArchiveQuery = ArchiveQuery(text,sort,direction,None,limit,relevance)
  private def head(id: Int,project: Option[String]=Some("wanted"),at: Option[String]=Some(when),title: String="Untitled",
                   owner: String=alice,readers: Set[String]=Set(alice),consent: Boolean=true,publication: Boolean=false,
                   tags: List[String]=Nil,generated: List[String]=Nil,parked: Boolean=false): Head = {
    val source=SourceIdentity("collector","native",SourceFormat.Pi,s"source-$id",None)
    val metadata=Metadata(title,project,None,None,None,None,"pi",None,None,None,tags)
    val view=Option.when(publication)(ContentView(2,Some(uuid(10000+id))))
    val session=SessionInfo(ContentView(3,None),uuid(id),owner,3,view.map(_.revision),metadata,source,Completion.Quiescent,false)
    val job=Option.when(parked)(JobInfo(uuid(20000+id),uuid(id),3,JobState.Running,2,None,1,Some(3),None))
    Head(ArchiveRow(session,view,None,at,1,Nil,job,view.map(_ => PassageFormat.ContextAwareProblems)),readers,consent,generated,parked)
  }
  private def value(id: Int,slot: Int,body: String): Posting =
    Posting(Address(ValueCorpus.Heads,uuid(id),"3",None,Incarnation(2,true),slot,slot.toString),Vector(body),None,None)
  private def piece(id: Int,slot: Int,body: String,vector: Option[List[Double]]=None,summary: String="",tag: String=""): Posting =
    Posting(Address(ValueCorpus.Publications,uuid(id),s"${uuid(10000+id)}.version",Some(s"install-$id"),Incarnation(4,true),
      slot,new UUID(id.toLong,slot.toLong).toString),Vector(body,summary,tag),vector,Some(slot+10))
  private def data(heads: Vector[Head],postings: Vector[Posting]=Vector.empty): Data = {
    val byId=heads.map(h => h.row.head.id -> h.row).toMap
    val authority=postings.map { p =>
      val a=p.address
      val row=byId(a.session)
      val view=if(a.corpus==ValueCorpus.Heads) row.head.view else row.publishedView.get
      val pin=a.publication.map(ManifestPin(a.version,_))
      (a.corpus,a.session,a.slot) -> Authority(a,view,pin,pin,p.tieOrdinal,true)
    }.toMap
    Data(heads,postings,authority,Map.empty,StoredVector.Piece -> 3,Set.empty,Set.empty,Map.empty)
  }
  private def run(d: ManifestArchiveListDummy,q: ArchiveQuery,reader: String=alice,budget: ReadBudget=ReadBudget.unrestricted)
                 (embed: String => List[Double]): ArchiveResult = {
    val plan=ManifestArchiveList.preflight(reader,q)
    val vectors=try plan.embeddings.map(text => d.embed(reader,text)(embed(text)))
      catch { case NonFatal(_) => throw DomainError("unavailable","query embedding unavailable") }
    ManifestArchiveList.execute(d,plan,vectors,budget)
  }
  private def noEmbedding(d: ManifestArchiveListDummy,q: ArchiveQuery): ArchiveResult = {
    val plan=ManifestArchiveList.preflight(alice,q)
    assertEquals(plan.embeddings,Nil)
    ManifestArchiveList.execute(d,plan,Nil,ReadBudget.unrestricted)
  }
  private def ids(result: ArchiveResult): List[UUID] = result.rows.map(_.head.id)
  private def cuts(d: ManifestArchiveListDummy): List[Cut] = d.events.collect { case e: Cut => e }
  private def folds(d: ManifestArchiveListDummy): List[MembersRequest] = d.events.collect { case Fold(r) => r }
  private def facts(d: ManifestArchiveListDummy): Facts = d.events.collect { case Finish(f) => f } match {
    case List(only) => only
    case other => fail(s"expected one finish, got $other")
  }
  private def scope(reader: String): RetrievalScope = RetrievalScope(SourceAdmission.Reader(reader),Vector.empty,false,readTime,None)
  private def deadline(n: Int): ReadDeadline = ReadDeadline.Within(allowance-n.millis)
  private def assertUncharged(d: ManifestArchiveListDummy): Unit =
    assert(!d.events.exists { case Payload(_) | OpenHydration | FinishClauses => true; case _ => false })

  test("preflight refuses bad syntax, page bounds and foreign positions without embedding or opening a store") {
    val d=new ManifestArchiveListDummy(data(Vector.empty))
    val q=query("mode:semantic copper",relevance=true)
    val column=q.copy(preferRelevance=false)
    val cursor=Some(ArchivePaging.cursor(column,"other",Some("wanted"),uuid(1),3))
    val own=Some(ArchivePaging.cursor(column,alice,Some("wanted"),uuid(1),3))
    def ranked(rule: ArchiveRanking)=Some(ArchivePaging.relevanceCursor(q,alice,rule,"0",None,uuid(1)))
    val numeric=column.copy(sort=ArchiveSort.LastTimestamp)
    val oversized=numeric.copy(cursor=Some(ArchivePaging.cursor(numeric,alice,Some("1e1000000"),uuid(1),3)))
    val bad=List(oversized,q.copy(expression="copper AND"),q.copy(limit=0),q.copy(limit=101),q.copy(cursor=Some("%%%")),
      q.copy(cursor=ranked(PostgresArchiveIndex.ranking)),q.copy(cursor=ranked(ManifestArchiveRules.clauseRanking)),column.copy(cursor=cursor),
      column.copy(cursor=own,expression="mode:semantic zinc"),column.copy(cursor=own,sort=ArchiveSort.Title),column.copy(cursor=own,direction=SortDirection.Desc))
    bad.foreach(q => assertEquals(intercept[DomainError](run(d,q)(_ => east)).code,"invalid",q.toString))
    assertEquals(d.events,Nil)
  }

  test("a failed later embedding, and an absent supplied vector, refuse the whole hybrid request") {
    val d=new ManifestArchiveListDummy(data(Vector(head(1,title="copper")),Vector(value(1,0,"copper"))))
    val q=query("copper AND NOT lead")
    assertEquals(intercept[DomainError](run(d,q) {
      case "copper" => east
      case _ => throw new IllegalStateException("provider refused")
    }).code,"unavailable")
    val planned=ManifestArchiveList.preflight(alice,q)
    assertEquals(intercept[DomainError](ManifestArchiveList.execute(d,planned,List(ArchiveVector("copper",east)),ReadBudget.unrestricted)).code,"unavailable")
    assertEquals(d.events,List(Embedding(alice,"copper"),Embedding(alice,"lead")))
  }

  test("field-only browse returns readable raw heads without charging or consulting the index") {
    val d=new ManifestArchiveListDummy(data(Vector(head(1),head(2,publication=true,consent=false),head(3,readers=Set("other")),head(4,publication=true)))
      .copy(unknownOwners=Set(alice)))
    val admission=new ReadAdmission { def consume(bytes: Long): Unit = fail(s"table charged $bytes bytes") }
    val budget=ReadBudget.admitted(admission)
    val result=run(d,query("project:wanted",relevance=true),budget=budget)(_ => fail("field-only embedding"))
    assertEquals((ids(result),result.total,result.textScope,result.annChunkLimitPerOperand,result.relevanceOrdered),
      (List(uuid(1),uuid(2),uuid(4)),3L,ArchiveTextScope.ExactLexical,None,false))
    assertEquals(result.rows.map(row => (row.head.indexedRevision,row.publishedView,row.publishedFormat)),
      List((None,None,None),(None,None,None),(Some(2),Some(ContentView(2,Some(uuid(10004)))),Some(PassageFormat.ContextAwareProblems))))
    assertEquals(result.rows.map(_.matchedView),List(None,None,None))
    assert(d.events.head match { case Enter(`alice`,p,`budget`) => p.parsed.terms.isEmpty; case _ => false })
    assertEquals(d.events.tail,List(Time(readTime),OpenFields,Browse,Built(result),Exit,Epoch(0L)))
  }

  test("browse filters with full consented tags, sorts by first tag, reads parked jobs and nanosecond half-open bounds") {
    val prefix=(1 to 32).map(i => f"a$i%02d").toList
    val rows=Vector(head(1,tags=prefix,generated=List("z-hidden-by-display"),publication=true,parked=true),
      head(2,tags=List("a00","z-hidden-by-display"),parked=true),
      head(3,tags=prefix,generated=List("z-hidden-by-display"),publication=true,consent=false,parked=true),
      head(4,at=Some(later),tags=List("z-hidden-by-display"),parked=true),
      head(5,at=None,tags=List("z-hidden-by-display"),parked=true))
    val d=new ManifestArchiveListDummy(data(rows))
    val result=noEmbedding(d,query(s"tag:z-hidden-by-display status:queued after:$when before:$later",ArchiveSort.Tags))
    assertEquals((ids(result),result.total),(List(uuid(2),uuid(1)),2L))
    assertEquals(result.rows.last.tags,prefix)
    assertEquals(result.rows.map(_.headJob.map(job => (job.state,job.attempts))),List.fill(2)(Some(JobState.Queued -> 1)))
    assertEquals(d.events.count(_==Browse),1)
    assertEquals(d.events.collect { case f: Finish => f; case q: Qualify => q },Nil)
  }

  test("Lexical uses stemmed published segments and head values, not hidden, unconsented, or unindexed messages") {
    val rows=Vector(head(1,publication=true),head(2,publication=true),head(3,title="Running"),head(4,publication=true),
      head(5),head(6,publication=true,consent=false),head(7,readers=Set("other"),publication=true),head(8))
    val postings=Vector(piece(1,5,"runner running"),piece(1,2,"running"),piece(2,0,"body",summary="running"),
      value(3,0,"Running"),piece(4,0,"body",tag="running"),piece(6,0,"running"),piece(7,0,"running"))
    val d=new ManifestArchiveListDummy(data(rows,postings))
    val found=noEmbedding(d,query("mode:lexical project:wanted run"))
    assertEquals((ids(found),found.total,found.textScope,found.annChunkLimitPerOperand),
      (List(uuid(1),uuid(2),uuid(3),uuid(4)),4L,ArchiveTextScope.ExactLexical,None))
    assertEquals(found.rows.map(_.matchedView),List(Some(ContentView(2,Some(uuid(10001)))),Some(ContentView(2,Some(uuid(10002)))),
      Some(ContentView(3,None)),Some(ContentView(2,Some(uuid(10004))))))
    val received=facts(d).words
    assertEquals(received.map(w => (w.index,w.corpus,w.source,w.version,w.publication,w.hit.ordinal,w.hit.chunkId)),
      Vector[(Int,ValueCorpus,String,String,Option[String],Int,String)](
        (0,ValueCorpus.Publications,uuid(1).toString,s"${uuid(10001)}.version",Some("install-1"),2,new UUID(1,2).toString),
        (0,ValueCorpus.Publications,uuid(2).toString,s"${uuid(10002)}.version",Some("install-2"),0,new UUID(2,0).toString),
        (0,ValueCorpus.Publications,uuid(4).toString,s"${uuid(10004)}.version",Some("install-4"),0,new UUID(4,0).toString),
        (0,ValueCorpus.Heads,uuid(3).toString,"3",None,0,"0")))
    assertEquals(folds(d),List(ValueCorpus.Publications,ValueCorpus.Heads).zipWithIndex.map { (corpus,i) =>
      MembersRequest(scope(alice),corpus,Vector(MemberClause(LexicalRule.compileTerm(Vector("run")),Vector.empty,Vector.empty)),SourceOrder.Utf8,deadline(i+1))
    })
    assertEquals(d.events.collect { case e: Standing => e; case e: Qualify => e; case e: Cut => e },Nil)
    for(operand <- List("unn","the","\"!!!\"")) {
      val control=new ManifestArchiveListDummy(data(rows,postings))
      assertEquals(noEmbedding(control,query(s"mode:lexical $operand")).total,0L,operand)
    }
    assertUncharged(d)
  }

  test("a full 16-term membership batch retains every hit past the page size and maps the last index") {
    val terms=(1 to 16).map(i => s"needle$i").toVector
    val q=query(s"mode:lexical ${terms.mkString(" AND ")}",limit=1)
    val postings=terms.zipWithIndex.flatMap { (term,i) => Vector(value(2,i,term),value(1,i,term)) }
    val d=new ManifestArchiveListDummy(data(Vector(head(1),head(2)),postings))
    val result=noEmbedding(d,q)
    assertEquals((ids(result),result.total,result.nextCursor.nonEmpty),(List(uuid(1)),2L,true))
    assertEquals(folds(d).map(_.clauses.size),List(16,16))
    assertEquals(facts(d).words.map(w => (w.source,w.index,w.hit.ordinal)),
      Vector(1,2).flatMap(id => (0 until 16).map(i => (uuid(id).toString,i,i))))
  }

  test("semantic applies one shared field restriction before both cuts, without truncating over 1,000 ids") {
    val inside=(2 to 1002).map(i => head(i,publication=i==1002)).toVector
    val outside=head(1,project=Some("crowd"),publication=true)
    val crowd=(0 to 1000).map(i => piece(1,i,"crowd",Some(east))).toVector
    val far=piece(1002,0,"serving piece",Some(north))
    val d=new ManifestArchiveListDummy(data(outside +: inside,crowd :+ far))
    val q=query("mode:semantic project:wanted copper AND zinc")
    val result=run(d,q) { case "copper" => east; case "zinc" => north; case other => fail(other) }
    assertEquals((ids(result),result.total,result.textScope,result.annChunkLimitPerOperand),
      (List(uuid(1002)),1L,ArchiveTextScope.BoundedCandidateSets,Some(1000)))
    assertEquals(result.rows.head.matchedView,Some(ContentView(2,Some(uuid(11002)))))
    assertEquals(d.events.collect { case e: Embedding => e },List(Embedding(alice,"copper"),Embedding(alice,"zinc")))
    val qualifying=(2 to 1002).map(i => uuid(i).toString).toVector
    assertEquals(d.events.collect { case e: Qualify => e },List(Qualify(ArchiveExpression.Field(ArchivePredicate.Project("wanted")),qualifying)))
    val expected=RankRequest(scope(alice),RetrievalMode.Semantic,None,Vector.empty,HybridReach.Embedded,
      WordCandidates.BoundedPieces,SemanticWindow.Chunks,RankRequest.SemanticScan.Completed,SourceOrder.Utf8,2,RankPage.WholeWindow,deadline(1))
    assertEquals(cuts(d),List(Cut(expected,Some(qualifying),east),Cut(expected.copy(deadline=deadline(2)),Some(qualifying),north)))
    val actualRefs=d.events.collect { case Refs(r) => r.refs }
    assertEquals(actualRefs.flatten.map(r => (r.source,r.chunkId)),List.fill(2)(uuid(1002).toString -> far.address.id))
    assertEquals(facts(d),Facts(Vector.empty,actualRefs.zipWithIndex.flatMap((refs,i) => refs.map(Candidate(i,_))).toVector))
    assertEquals(folds(d),Nil)
    assertEquals(d.events.collect {
      case e: Standing => e; case e: Qualify => e; case e: Remaining => e; case e: Cut => e
    },List(Standing(Set(alice)),Qualify(ArchiveExpression.Field(ArchivePredicate.Project("wanted")),qualifying),
      Remaining(deadline(1)),Cut(expected,Some(qualifying),east),Remaining(deadline(2)),Cut(expected.copy(deadline=deadline(2)),Some(qualifying),north)))
    assertUncharged(d)

    val hidden=outside.copy(readers=Set("other"))
    val byReader=new ManifestArchiveListDummy(data(hidden +: inside,crowd :+ far))
    val readable=run(byReader,query("mode:semantic copper"))(_ => east)
    assertEquals((ids(readable),readable.total,cuts(byReader).map(_.ids)),(List(uuid(1002)),1L,List(None)))
  }

  test("a real empty restriction is not unrestricted; a field under mixed OR does not narrow the window") {
    val x=head(1,publication=true)
    val y=head(2,project=Some("raw"),consent=false)
    val indexed=piece(1,0,"piece",Some(east))
    val corpus=data(Vector(x,y),Vector(indexed))
    val bounded=new ManifestArchiveListDummy(corpus)
    assertEquals(run(bounded,query("mode:semantic project:missing copper"))(_ => east).total,0L)
    assertEquals(cuts(bounded).map(_.ids),List(Some(Vector.empty)))
    assertEquals(facts(bounded),Facts(Vector.empty,Vector.empty))
    val mixed=new ManifestArchiveListDummy(corpus)
    val result=run(mixed,query("mode:semantic (project:raw OR copper)"))(_ => east)
    assertEquals((ids(result),result.total),(List(uuid(2),uuid(1)),2L))
    assertEquals(result.rows.map(_.matchedView),List(None,Some(ContentView(2,Some(uuid(10001))))))
    assertEquals(cuts(mixed).map(_.ids),List(None))
    assertEquals(mixed.events.collect { case e: Qualify => e },Nil)
    assertEquals(mixed.events.collect { case Refs(r) => r.total },List(1L))
  }

  test("reader-wide standing refuses unknown before pending, even when the field would admit nothing") {
    val rows=Vector(head(1),head(2,owner="pending"),head(3,owner="unknown"),head(4,owner="hidden",readers=Set("other")))
    val corpus=data(rows).copy(pendingOwners=Set("pending","hidden"))
    val q=query("mode:semantic project:missing copper")
    for((unknown,code) <- List(Set("unknown") -> "unavailable",Set.empty[String] -> "embedding-change")) {
      val d=new ManifestArchiveListDummy(corpus.copy(unknownOwners=unknown))
      assertEquals(intercept[DomainError](run(d,q)(_ => east)).code,code)
      assertEquals(d.events.drop(2),List(Time(readTime),Standing(Set(alice,"pending","unknown")),Exit))
    }
  }

  test("standing's form and width validate vectors before reading qualifying ids or ranking") {
    val row=head(1,publication=true)
    val a=piece(1,0,"east",Some(east))
    val b=piece(1,1,"north",Some(north))
    val q=query("mode:semantic project:wanted copper")
    val baseline=data(Vector(row),Vector(a,b))
    val text=baseline.copy(standing=StoredVector.Text("a"*64,3) -> 3)
    for(corpus <- List(baseline,text); invalid <- List(List(1d),List(Double.NaN,0d,0d),List(1e39,0d,0d),List(1e-46,0d,0d))) {
      val d=new ManifestArchiveListDummy(corpus)
      assertEquals(intercept[DomainError](run(d,q)(_ => invalid)).code,"invalid",invalid.toString)
      assertEquals(d.events.drop(2),List(Time(readTime),Standing(Set(alice)),OpenFields,Exit))
    }
    for((raw,compared,nearest) <- List((List(1e5,0d,0d),east,a),(List(0d,1e-30,0d),north,b))) {
      val d=new ManifestArchiveListDummy(text)
      assertEquals(ids(run(d,q)(_ => raw)),List(uuid(1)))
      assertEquals(cuts(d).map(_.vector),List(compared))
      val candidates=facts(d).candidates
      assertEquals(candidates.map(_.ref.chunkId),Vector(nearest.address.id,if(nearest==a) b.address.id else a.address.id))
    }
  }

  test("distinct typed terms sharing an embedding text still get two windows; table contradictions still execute") {
    val d=new ManifestArchiveListDummy(data(Vector(head(1,publication=true)),Vector(piece(1,0,"copper",Some(east)))))
    val q=query("mode:semantic (copper \"zinc tin\" OR copper zinc tin)")
    assertEquals(ids(run(d,q)(_ => east)),List(uuid(1)))
    assertEquals(d.events.collect { case e: Embedding => e },List(Embedding(alice,"copper zinc tin")))
    assertEquals(cuts(d).map(_.vector),List(east,east))
    assertEquals(facts(d).candidates.map(c => (c.index,c.ref.source)),Vector(0,1).map(_ -> uuid(1).toString))
    val contradiction=new ManifestArchiveListDummy(data(Vector(head(1,publication=true)),Vector(piece(1,0,"alpha",Some(east)))))
    assertEquals(run(contradiction,query("alpha AND NOT alpha",relevance=true))(_ => east).total,0L)
    assertEquals(contradiction.events.collect { case Enter(_,page,_) => page.route },List(ClauseRoute.Statements))
    assertEquals(cuts(contradiction).size,1)
    assertEquals(facts(contradiction).candidates.map(_.index),Vector(0))
  }

  test("hybrid combines complete word folds and separate term windows; negation has facts but no provenance") {
    val rows=Vector(head(1,publication=true),head(2,publication=true),head(3,title="copper zinc"),head(4,publication=true),
      head(5),head(6,consent=false),head(7,readers=Set("other")))
    val postings=Vector(piece(1,0,"copper"),piece(1,1,"zinc"),piece(2,0,"unrelated",Some(east)),value(3,0,"copper zinc"),
      piece(4,0,"copper zinc lead"),value(5,0,"copper"),value(5,1,"zinc"),value(7,0,"copper zinc"))
    val corpus=data(rows,postings)
    val vector: String => List[Double] = { case "copper" => east; case "zinc" => north; case "lead" => west; case _ => east }
    val d=new ManifestArchiveListDummy(corpus)
    val result=run(d,query("project:wanted copper AND zinc AND NOT lead",relevance=true))(vector)
    assertEquals((ids(result),result.total),(List(uuid(1),uuid(3),uuid(5)),3L))
    assertEquals(result.rows.map(_.matchedView),List(Some(ContentView(2,Some(uuid(10001)))),Some(ContentView(3,None)),Some(ContentView(3,None))))
    val expectedWords=Vector((1,0,0),(1,1,1),(4,0,0),(4,1,0),(4,2,0),(3,0,0),(3,1,0),(5,0,0),(5,1,1))
    assertEquals(facts(d).words.map(w => (UUID.fromString(w.source).getLeastSignificantBits.toInt,w.index,w.hit.ordinal)),expectedWords)
    val rankedRefs=d.events.collect { case Refs(r) => r.refs }
    assertEquals(rankedRefs.map(_.map(_.source)),List.fill(3)(List(uuid(2).toString)))
    assertEquals(facts(d).candidates,rankedRefs.zipWithIndex.flatMap((rs,i) => rs.map(Candidate(i,_))).toVector)
    assertEquals(cuts(d).map(_.vector),List(east,north,west))
    val actualPort=d.events.collect { case Fold(r) => r.corpus -> r.deadline; case Cut(r,_,_) => ValueCorpus.Publications -> r.deadline }
    assertEquals(actualPort,List(ValueCorpus.Publications,ValueCorpus.Heads,ValueCorpus.Publications,ValueCorpus.Publications,ValueCorpus.Publications)
      .zipWithIndex.map((c,i) => c -> deadline(i+1)))
    assertEquals(d.events.collect { case Time(t) => t },List(readTime))
    assertEquals((folds(d).map(_.scope)++cuts(d).map(_.request.scope)).distinct,List(scope(alice)))
    val steps=d.events.collect { case _: Standing => "standing"; case _: Qualify => "qualify"; case _: Fold => "fold";
      case _: Cut => "cut"; case _: Finish => "finish"; case Browse => "browse"; case Exit => "exit"; case _: Epoch => "epoch" }
    assertEquals(steps,List("standing","qualify","fold","fold","cut","cut","cut","finish","exit","epoch"))
    assertEquals(d.events.collect { case Bind(a) if a.session==uuid(1) => a },postings.take(2).map(_.address).toList)
    assertUncharged(d)

    val together=new ManifestArchiveListDummy(corpus)
    val oneTerm=run(together,query("copper zinc"))(vector)
    assertEquals(ids(oneTerm),List(uuid(2),uuid(3),uuid(4)))
    assertEquals(together.events.collect { case e: Embedding => e },List(Embedding(alice,"copper zinc")))
    val complement=new ManifestArchiveListDummy(corpus)
    val without=run(complement,query("NOT copper",relevance=true))(vector)
    assertEquals((ids(without),without.total,without.relevanceOrdered),(List(uuid(6)),1L,false))
    assertEquals(without.rows.head.matchedView,None)
    assertEquals(complement.events.collect { case b: Bind => b },Nil)
  }

  test("relevance seeks on tied session minima, timestamp and UUID without changing the exact total") {
    val rows=Vector(head(1,publication=true),head(2,publication=true),head(3,at=Some(later),publication=true),
      head(4,at=None,publication=true),head(5,project=Some("raw"),at=Some(later),consent=false))
    val postings=Vector(piece(1,0,"best",Some(east)),piece(1,1,"equal piece",Some(east)),piece(2,0,"tied session",Some(east)),
      piece(3,0,"third session",Some(north)),piece(4,0,"fourth session",Some(north)))
    val corpus=data(rows,postings)
    val q=query("mode:semantic (copper OR project:raw)",direction=SortDirection.Desc,limit=1,relevance=true)
    val expected=List((1,"0.01639344262295081967",Some("1767225600.000000001")),
      (2,"0.01639344262295081967",Some("1767225600.000000001")),(3,"0.01587301587301587302",Some("1767225600.000000002")),
      (4,"0.01587301587301587302",None),(5,"0",Some("1767225600.000000002")))
    var cursor=Option.empty[String]
    expected.zipWithIndex.foreach { case ((id,score,stamp),i) =>
      val d=new ManifestArchiveListDummy(corpus)
      val result=run(d,q.copy(cursor=cursor))(_ => east)
      assertEquals((ids(result),result.total,result.relevanceOrdered),(List(uuid(id)),5L,true))
      assert(d.events.collect { case Refs(r) => r.total }.forall(_==4L))
      assertEquals(d.events.collect { case Built(page) => page },List(result))
      assert(d.events.collect { case Bind(a) => a.session }.forall(_==uuid(id)))
      assertUncharged(d)
      cursor=result.nextCursor
      if(i+1==expected.size) assertEquals(cursor,None)
      else {
        val pos=ArchivePaging.decode(q.copy(cursor=cursor),alice,true,ManifestArchiveRules.listRanking).get
        assertEquals((pos.id,pos.relevanceScore,pos.last),(uuid(id),Some(score),stamp))
      }
    }
  }

  test("a positive word contributes once per term across namespaces; preferred relevance uses descending time before UUID") {
    val rows=Vector(head(1,publication=true),head(2,at=Some(later)))
    val postings=Vector(piece(1,0,"copper copper"),value(1,0,"copper"),value(2,0,"copper"))
    val q=query("mode:lexical copper",limit=1,relevance=true)
    val d=new ManifestArchiveListDummy(data(rows,postings))
    val first=noEmbedding(d,q)
    assertEquals((ids(first),first.total),(List(uuid(2)),2L))
    val pos=ArchivePaging.decode(q.copy(cursor=first.nextCursor),alice,true,ManifestArchiveRules.listRanking).get
    assertEquals(pos.relevanceScore,Some("0.01639344262295081967"))
    val last=noEmbedding(new ManifestArchiveListDummy(data(rows,postings)),q.copy(cursor=first.nextCursor))
    assertEquals((ids(last),last.total,last.nextCursor),(List(uuid(1)),2L,None))
  }

  test("column paging uses missing-last in both directions and UUID ties without changing total") {
    val corpus=data(Vector(head(1,project=None),head(2,project=Some("same")),head(3,project=Some("same")),
      head(4,project=Some("other")),head(5,project=None)))
    for((direction,expected) <- List(SortDirection.Asc -> List(4,2,3,1,5),SortDirection.Desc -> List(2,3,4,1,5))) {
      var cursor=Option.empty[String]
      expected.zipWithIndex.foreach { (n,i) =>
        val q=query("",direction=direction,limit=1).copy(cursor=cursor)
        val result=noEmbedding(new ManifestArchiveListDummy(corpus),q)
        assertEquals((ids(result),result.total),(List(uuid(n)),5L))
        cursor=result.nextCursor
        assertEquals(cursor.isEmpty,i+1==expected.size)
        cursor.foreach { _ =>
          val pos=ArchivePaging.decode(q.copy(cursor=cursor),alice,false,PostgresArchiveIndex.ranking).get
          assertEquals(pos.id,uuid(n))
        }
      }
    }
  }

  test("a legacy column cursor reaches the original revision despite a newer head; lost, hidden or changed anchors conflict") {
    val original=head(1,title="b").row.copy(head=head(1,title="b").row.head.copy(view=ContentView(2,None),revision=2))
    val heads=Vector(head(1,title="a"),head(2,title="c"),head(3,title="d"))
    val q=query("",ArchiveSort.Title,limit=1)
    val legacy=ArchivePaging.cursor(q,alice,Some("b"),uuid(1),2)
    val next=q.copy(cursor=Some(legacy))
    val corpus=data(heads).copy(revisions=Map((uuid(1),2) -> original))
    val d=new ManifestArchiveListDummy(corpus)
    val result=noEmbedding(d,next)
    assertEquals((ids(result),result.total),(List(uuid(2)),3L))
    assertEquals(d.events.collect { case a: Anchor => a },List(Anchor(uuid(1),2)))
    val changed=original.copy(head=original.head.copy(metadata=original.head.metadata.copy(title="changed")))
    val hidden=heads.updated(0,heads(0).copy(readers=Set("other")))
    for(bad <- List(corpus.copy(revisions=Map.empty),corpus.copy(heads=hidden),corpus.copy(revisions=Map((uuid(1),2) -> changed)))) {
      val refused=new ManifestArchiveListDummy(bad)
      assertEquals(intercept[DomainError](noEmbedding(refused,next)).code,"conflict")
      assert(!refused.events.exists(_.isInstanceOf[Built]))
    }
  }

  test("a carried publication cuts semantic ties by historical ordinal, then piece ID, while returning logical slots") {
    val row=head(1,publication=true)
    val cases=List(Vector(Some(2),Some(1),Some(0)) -> Vector(2,1),Vector(None,Some(1),Some(1)) -> Vector(1,2))
    for((ties,expected) <- cases) {
      val pieces=ties.zipWithIndex.map { (tie,slot) => piece(1,slot,"piece",Some(east)).copy(tieOrdinal=tie) }
      val d=new ManifestArchiveListDummy(data(Vector(row),pieces))
      val result=run(d,query("mode:semantic copper"))(_ => east)
      assertEquals((ids(result),result.rows.head.matchedView),(List(uuid(1)),Some(ContentView(2,Some(uuid(10001))))))
      assertEquals(facts(d).candidates.map { c =>
        val r=c.ref
        (r.ordinal,r.chunkId,r.placeInSource)
      },expected.zipWithIndex.map((slot,i) => (slot,pieces(slot).address.id,i+1)))
      assertEquals(d.events.collect { case Bind(a) => a },expected.map(slot => pieces(slot).address).toList)
      assertUncharged(d)
    }
  }

  test("word and semantic selection bind the live incarnation after a dead predecessor") {
    val live=piece(1,0,"copper",Some(east))
    val dead=live.copy(address=live.address.copy(version=s"${uuid(10000)}.retired",publication=Some("retired"),
      incarnation=Incarnation(3,false),id=uuid(20000).toString))
    val corpus=data(Vector(head(1,publication=true)),Vector(live)).copy(postings=Vector(dead,live))
    for(mode <- List("lexical","semantic")) {
      val d=new ManifestArchiveListDummy(corpus)
      val result=run(d,query(s"mode:$mode copper"))(_ => east)
      assertEquals((ids(result),result.rows.head.matchedView),(List(uuid(1)),Some(ContentView(2,Some(uuid(10001))))))
      assertEquals(d.events.collect { case Bind(a) => a },List(live.address))
    }
  }

  test("an inconsistent serving-publication receipt refuses the whole page without delivery or reranking") {
    val row=head(1,publication=true)
    val posting=piece(1,0,"piece",Some(east))
    val corpus=data(Vector(row),Vector(posting))
    val key=(ValueCorpus.Publications,uuid(1),0)
    val mismatched=corpus.authority(key).copy(receipt=Some(ManifestPin(posting.address.version,"another-install")))
    val d=new ManifestArchiveListDummy(corpus.copy(authority=corpus.authority.updated(key,mismatched)))
    assertEquals(intercept[DomainError](run(d,query("mode:semantic copper"))(_ => east)).code,"projection")
    assertEquals(cuts(d).size,1)
    assertEquals(d.events.collect { case Bind(a) => a },List(posting.address))
    assertEquals(d.events.collect { case e: Built => e },Nil)
    assertUncharged(d)
  }

  test("one refused later cut stops before finish without retry or legacy fallback") {
    val d=new ManifestArchiveListDummy(data(Vector(head(1,publication=true)),Vector(piece(1,0,"copper",Some(east)))),failCut=Some(2))
    val q=query("copper AND zinc AND lead")
    val refusal=intercept[RetrievalError](run(d,q)(_ => east))
    assertEquals((refusal.code,refusal.reason),("unavailable",Some(UnavailableReason.Incomplete)))
    assertEquals(cuts(d).size,2)
    assertEquals(d.events.collect { case e: Finish => e; case e: Built => e },Nil)
    assertEquals(d.events.last,Exit)
  }

  test("fresh epoch refusal discards even an already materialized empty page") {
    for((expression,idsAtFinish) <- List("mode:semantic project:missing copper" -> Nil,"mode:semantic copper" -> List(uuid(1)))) {
      val d=new ManifestArchiveListDummy(data(Vector(head(1,publication=true)),Vector(piece(1,0,"piece",Some(east)))),changeEpoch=true)
      assertEquals(intercept[DomainError](run(d,query(expression))(_ => east)).code,"unavailable")
      assertEquals(d.events.collect { case Built(page) => ids(page) },List(idsAtFinish))
      assertEquals(d.events.takeRight(2),List(Exit,Epoch(1L)))
      assertUncharged(d)
    }
  }
}
