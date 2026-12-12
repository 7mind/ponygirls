package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule,WordCandidates}
import scala.concurrent.duration.*
import scala.util.control.NonFatal
import ManifestArchiveInterfaces.*
import ManifestArchiveClausesDummy.*
import ManifestArchiveClausesDummy.Event.*

final class ManifestArchiveClausesTest extends munit.FunSuite {
  private val reader="alice"
  private val east=List(1d,0d)
  private val west=List(0d,1d)
  private val floor="0.01639344262295082"
  private def uuid(n: Int): UUID = new UUID(0,n)
  private def serving(n: Int): ContentView = ContentView(2,Some(uuid(100000+n)))
  private def when(second: Int): String = Instant.ofEpochSecond(second).toString
  private def q(expression: String,limit: Int=10): ArchiveQuery = ArchiveQuery(expression,ArchiveSort.LastTimestamp,SortDirection.Desc,None,limit,true)
  private def head(n: Int,title: String="Untitled",project: String="common",time: Option[Int]=None,published: Boolean=true,
    readers: Set[String]=Set(reader),consent: Boolean=true,tags: List[String]=Nil): Head = {
    val source=SourceIdentity("collector","native",SourceFormat.Pi,s"source-$n",None)
    val metadata=Metadata(title,Some(project),None,None,None,None,"pi",None,None,None,Nil)
    val view=Option.when(published)(serving(n))
    val info=SessionInfo(ContentView(3,None),uuid(n),"owner",3,view.map(_.revision),metadata,source,Completion.Quiescent,false)
    Head(ArchiveRow(info,view,None,time.map(when),1,tags,None,None),readers,consent)
  }
  private def piece(session: Int,id: Int,text: String,distance: Double=0.1,slot: Int=0,start: Int=10,summary: String="summary",
    other: Map[List[Double],Double]=Map.empty): Piece = {
    val chunk=Chunk(uuid(id),uuid(session),text,summary,Nil,List(Span(s"m$id",start,start+text.getBytes(UTF_8).length)),0d)
    Piece(chunk,slot,Some(slot),other.updated(east,distance))
  }
  private def run(store: ManifestArchiveClausesDummy,query: ArchiveQuery,budget: ReadBudget=ReadBudget.unrestricted,
    who: String=reader,embed: String => List[Double]=_ => east): ArchiveSearchResult = {
    val prepared=ManifestArchiveClauses.preflight(who,query)
    val vectors=try prepared.page.embeddings.map { text => store.embed(text); ArchiveVector(text,embed(text)) }
      catch { case NonFatal(_) => throw DomainError("unavailable","query embedding unavailable") }
    ManifestArchiveClauses.execute(store,prepared,vectors,budget)
  }
  private def ids(answer: ArchiveSearchResult): List[UUID] = answer.page.rows.map(_.head.id)
  private def ranks(store: ManifestArchiveClausesDummy): List[Rank] = store.events.collect { case e: Rank => e }
  private def finishes(store: ManifestArchiveClausesDummy): List[Facts] = store.events.collect { case Finish(facts) => facts }
  private def bodies(store: ManifestArchiveClausesDummy): List[Bound] = store.events.collect { case Body(ref) => ref }
  private def refIds(store: ManifestArchiveClausesDummy): List[String] = bodies(store).map(_.address.id)
  private def embeds(store: ManifestArchiveClausesDummy): List[String] = store.events.collect { case Embed(text) => text }
  private def admitted(store: ManifestArchiveClausesDummy): List[(String,Long)] = store.events.collect { case Charge(item,n,true) => item -> n }
  private def refusal(code: String)(run: => Any): Unit = assertEquals(intercept[DomainError](run).code,code)
  private def position(query: ArchiveQuery,answer: ArchiveSearchResult): ArchiveCursor =
    ManifestArchiveClauses.preflight(reader,query.copy(cursor=answer.page.nextCursor)).page.cursor.get
  private def phases(store: ManifestArchiveClausesDummy): List[String] = store.events.collect {
    case _: Embed => "embed"
    case _: Enter => "join"
    case _: Now => "time"
    case _: Standing => "standing"
    case _: Restrict => "restrict"
    case _: Rank => "rank"
    case _: Members => "members"
    case _: Finish => "finish"
    case _: Row => "row"
    case _: Bind => "bind"
    case _: View => "view"
    case _: Body => "piece"
    case Exit => "exit"
    case _: Epoch => "epoch"
  }

  test("F1: written AND embeds one joined text and shows the first typed word at its UTF-8 bytes") {
    val a=piece(1,11,"é zinc COPPER",start=20)
    val b=piece(2,21,"copper",0.2); val c=piece(2,22,"zinc",0.3,1)
    val setup=Setup(Vector(head(1),head(2)),Vector(a,b,c),legLimit=1)
    val store=new ManifestArchiveClausesDummy(setup)
    val query=q("copper AND zinc")
    val result=run(store,query)
    assertEquals((ids(result),result.page.total),(List(uuid(1)),1L))
    assertEquals(result.evidence,List(ArchiveSearchEvidence(uuid(1),List(
      ArchiveSourceMatch(serving(1),Span("m11",28,34),ArchiveMatchKind.Literal,"copper zinc",None)))))
    assertEquals(embeds(store),List("copper zinc"))
    assertEquals(phases(store),List("embed","join","time","standing","rank","members","finish","row","bind","view","piece","exit","epoch"))
    val Enter(actual,prepared)=store.events.collect { case e: Enter => e }.head
    assertEquals((actual,prepared.query),(reader,query))
    assertEquals(run(new ManifestArchiveClausesDummy(setup),q("copper zinc")).evidence,result.evidence)
  }

  test("invalid request, cursor identities and cursor bindings are refused before embedding or a joined read") {
    val query=q("copper")
    val store=new ManifestArchiveClausesDummy(Setup(Vector.empty,Vector.empty))
    def token(ranking: ArchiveRanking,score: String): Option[String] =
      Some(ArchivePaging.relevanceCursor(query,reader,ranking,score,Some("12.000000001"),uuid(1)))
    val valid=query.copy(cursor=token(ManifestArchiveRules.clauseRanking,floor))
    for (bad <- List(query.copy(limit=0),query.copy(limit=11),query.copy(expression="copper AND"),query.copy(cursor=Some("%%%")),
      valid.copy(expression="zinc"),valid.copy(sort=ArchiveSort.Project),valid.copy(direction=SortDirection.Asc),
      valid.copy(preferRelevance=false),query.copy(cursor=token(ManifestArchiveRules.listRanking,floor)),
      query.copy(cursor=token(PostgresArchiveIndex.searchRanking,floor)),
      query.copy(cursor=token(ManifestArchiveRules.clauseRanking,"0.01639344262295081967")))) {
      refusal("invalid")(run(store,bad))
    }
    refusal("invalid")(run(store,valid,who="bob"))
    assertEquals(store.events,Nil)
  }

  test("an oversized numeric column seek on fallback cards asks for no embedding") {
    val store=new ManifestArchiveClausesDummy(Setup(Vector.empty,Vector.empty))
    for (sort <- List(ArchiveSort.LastTimestamp,ArchiveSort.MessageCount)) {
      val query=q("mode:semantic copper",limit=1).copy(sort=sort,preferRelevance=false)
      def at(key: String): ArchiveQuery = query.copy(cursor=Some(ArchivePaging.cursor(query,reader,Some(key),uuid(1),3)))
      val valid=ManifestArchiveClauses.preflight(reader,at("12")).page
      assertEquals((valid.route,valid.embeddings,valid.cursor.flatMap(_.last)),(ClauseRoute.Statements,List("copper"),Some("12")))
      refusal("invalid") {
        ManifestArchiveClauses.preflight(reader,at("9"*20)).page.embeddings.foreach(store.embed)
      }
      assertEquals(store.events,Nil)
    }
  }

  test("reusable cards delivery cannot seek using another reader's cursor") {
    val query=q("mode:lexical copper")
    val token=ArchivePaging.relevanceCursor(query,reader,ManifestArchiveRules.listRanking,floor,None,uuid(1))
    val next=query.copy(cursor=Some(token))
    val prepared=ManifestArchiveClauses.preflight(reader,next)
    val store=new ManifestArchiveClausesDummy(Setup(Vector.empty,Vector.empty))
    val selected=Selection(ArchiveResult(Nil,0,None,ArchiveTextScope.ExactLexical,None,true),Map.empty)
    assert(compileErrors("ManifestArchiveClauses.cards(store, \"bob\", prepared.page, ReadBudget.unrestricted)(_ => selected)").nonEmpty)
    refusal("invalid")(ManifestArchiveClauses.preflight("bob",next))
    assertEquals(store.events,Nil)
    assertEquals(ManifestArchiveClauses.cards(store,prepared,ReadBudget.unrestricted)(_ => selected).page,selected.page)
    assertEquals(store.events.collect { case Enter(who,p) => (who,p.cursor.map(_.id)) },List((reader,Some(uuid(1)))))
  }

  test("a nested joined callback cannot run and the outer refusal releases the guard") {
    val p=ManifestArchiveClauses.preflight(reader,q("copper")).page
    val store=new ManifestArchiveClausesDummy(Setup(Vector.empty,Vector.empty))
    var nestedRan=false
    refusal("internal") {
      store.joined(reader,p,ReadBudget.unrestricted) { _ =>
        store.joined("bob",p,ReadBudget.unrestricted) { _ => nestedRan=true }
      }
    }
    assert(!nestedRan)
    assertEquals(phases(store),List("join","time","standing","exit"))
    assertEquals(store.joined(reader,p,ReadBudget.unrestricted)(_ => 1),1)
    assertEquals(store.joined(reader,p,ReadBudget.unrestricted)(_ => 2),2)
  }

  test("fallback is a prepared Statements handoff, including expansion and joined-text overflow") {
    val wide="(amber OR brass OR copper OR tin OR iron) AND (zinc OR bronze OR nickel OR gold)"
    val a=s"${"a"*512} ${"b"*511}"; val b=s"${"c"*512} ${"d"*511}"
    for ((query,texts) <- List(q("mode:lexical copper") -> Nil,q("copper").copy(preferRelevance=false) -> List("copper"),
      q("(copper AND zinc) OR project:x") -> List("copper","zinc"),
      q(wide) -> List("amber","brass","copper","tin","iron","zinc","bronze","nickel","gold"),q(s"$a AND $b") -> List(a,b))) {
      val p=ManifestArchiveClauses.preflight(reader,query).page
      assertEquals((p.route,p.embeddings),(ClauseRoute.Statements,texts))
    }
  }

  test("different clauses of one joined text share the supplied vector, not their window") {
    val store=new ManifestArchiveClausesDummy(Setup(Vector(head(1)),Vector(piece(1,11,"copper zinc tin"))))
    val result=run(store,q("(copper \"zinc tin\" NOT lead) OR (copper zinc tin NOT brass)"))
    assertEquals(embeds(store),List("copper zinc tin"))
    val asked=ranks(store)
    assertEquals(asked.map(r => (r.ids,r.vector)),List((None,east),(None,east)))
    val lead=LexicalRule.analyze(Vector("lead"))
    assertEquals(asked.map(_.request.excluded.exists(LexicalRule.matches(_,lead))),List(true,false))
    assertEquals(finishes(store).head.candidates.map(c => (c.index,c.ref.chunkId)),Vector(0 -> uuid(11).toString,1 -> uuid(11).toString))
    assertEquals((result.page.total,refIds(store)),(1L,List(uuid(11).toString)))
  }

  test("a contradiction finishes a guarded bounded zero; a later epoch can veto even that page") {
    val setup=Setup(Vector(head(1,"copper")),Vector(piece(1,11,"copper")))
    val store=new ManifestArchiveClausesDummy(setup)
    val query=q("copper AND NOT copper")
    val result=run(store,query)
    assertEquals(result,ArchiveSearchResult(ArchiveResult(Nil,0,None,ArchiveTextScope.BoundedCandidateSets,
      Some(setup.legLimit),true),Nil))
    assertEquals(finishes(store),List(Facts(Vector.empty,Vector.empty)))
    assertEquals(phases(store),List("join","time","standing","finish","exit","epoch"))
    val changed=new ManifestArchiveClausesDummy(setup.copy(epochAfter=3L))
    refusal("unavailable")(run(changed,query))
    assertEquals(changed.events.takeRight(2),List(Exit,Epoch(1L,3L)))
  }

  test("unrestricted standing sees out-of-field owners before filling even an empty restriction") {
    val pending=head(1,project="elsewhere").copy(pending=true)
    val unknown=head(2,project="elsewhere").copy(unknown=true)
    val setup=Setup(Vector(pending),Vector.empty)
    for ((fixture,code,query) <- List(
      (setup,"embedding-change",q("project:absent copper")),
      (setup.copy(heads=Vector(pending,unknown)),"unavailable",q("project:absent copper")),
      (setup.copy(enabled=false),"unauthorized",q("copper NOT copper")),
      (setup.copy(ownTarget=false),"unavailable",q("copper")),
      (setup.copy(formAvailable=false),"unavailable",q("copper")))) {
      val store=new ManifestArchiveClausesDummy(fixture)
      refusal(code)(run(store,query))
      assertEquals(phases(store).dropWhile(_=="embed"),List("join","time","standing","exit"))
    }
    val off=new ManifestArchiveClausesDummy(setup.copy(heads=Vector(pending.copy(consent=false)),ownIndexing=false,ownTarget=false))
    assertEquals(run(off,q("project:absent copper")).page.total,0L)
    assertEquals(ranks(off).map(_.ids),List(Some(Vector.empty)))
  }

  test("every vector is checked before any field read or rank; a text form uses the compared half components") {
    val setup=Setup(Vector(head(1)),Vector.empty)
    val query=q("copper OR (project:absent zinc)")
    val prepared=ManifestArchiveClauses.preflight(reader,query)
    for (form <- List(StoredVector.Piece,StoredVector.Text("a"*64,2))) {
      for (bad <- List(List(1d),List(0d,0d),List(Double.NaN,1d),List(Double.MaxValue,0d),List(1e-100,0d))) {
        val store=new ManifestArchiveClausesDummy(setup.copy(form=form))
        refusal("invalid")(run(store,query,embed=text => if(text=="copper") east else bad))
        assertEquals(phases(store),List("embed","embed","join","time","standing","exit"))
      }
      val missing=new ManifestArchiveClausesDummy(setup.copy(form=form))
      refusal("unavailable")(ManifestArchiveClauses.execute(missing,prepared,List(ArchiveVector("copper",east)),ReadBudget.unrestricted))
      assertEquals(phases(missing),List("join","time","standing","exit"))
    }
    val failed=new ManifestArchiveClausesDummy(setup)
    refusal("unavailable")(run(failed,query,embed=_ => throw new IllegalStateException))
    assertEquals(failed.events,List(Embed("copper")))
    val text=new ManifestArchiveClausesDummy(setup.copy(form=StoredVector.Text("a"*64,2)))
    run(text,q("copper"),embed=_ => List(6d,8d))
    assertEquals(ranks(text).map(_.vector),List(List(0.60009765625,0.7998046875)))
  }

  test("F4/F6: two projects behind nearer outsiders get separate whole windows, including shared, large and empty restrictions") {
    val a=head(1,project="x"); val b=head(2,project="y"); val c=head(3,project="y")
    val outsiders=Vector(head(4,project="elsewhere"),head(5,project="elsewhere"))
    val large=Vector.tabulate(1002)(n => head(100+n,project="x",published=false))
    val setup=Setup(Vector(a,b,c)++outsiders++large,Vector(piece(1,11,"a",0.3),piece(2,21,"b",0.5),piece(3,31,"c",0.6),
      piece(4,41,"d",0.01),piece(5,51,"e",0.02)),legLimit=2)
    val store=new ManifestArchiveClausesDummy(setup)
    val result=run(store,q("mode:semantic ((project:x AND amber) OR (project:y AND basalt) OR (project:x AND copper) OR (project:absent AND tin))"))
    val x=Some((a+:large).map(_.id).sorted)
    val y=Some(Vector(b.id,c.id))
    assertEquals(ranks(store).map(_.ids),List(x,y,x,Some(Vector.empty)))
    val restrictions=store.events.collect { case Restrict(_,xs) => xs }
    assertEquals(restrictions,List(x.get,y.get,Vector.empty))
    assertEquals(ids(result),List(uuid(1),uuid(2),uuid(3)))
    assertEquals((result.page.total,result.page.annChunkLimitPerOperand),(3L,Some(2)))
    assertEquals(result.evidence.map(_.matches.map(_.operand)),List(List("amber"),List("basalt"),List("basalt")))
    assert(!store.events.exists(_.isInstanceOf[Members]))
    val cuts=store.events.collect { case Cut(refs,_,_) => refs.map(_.source) }
    assertEquals(cuts,List(List(a.id),List(b.id,c.id),List(a.id),Nil))
    val any=new ManifestArchiveClausesDummy(setup)
    assertEquals(ids(run(any,q("mode:semantic amber"))),List(uuid(4),uuid(5)))
    assertEquals(ranks(any).map(_.ids),List(None))
  }

  test("F2: a multi-item exclusion filters only the cut, in Hybrid and Semantic, without refill") {
    val tagVeto=piece(4,41,"copper tin",0.4)
    val setup=Setup((1 to 5).map(head(_)).toVector,Vector(piece(1,11,"copper",0.1),
      piece(2,21,"copper zinc",0.2),piece(3,31,"copper tin",0.3),tagVeto.copy(body=tagVeto.body.copy(tags=List("zinc tin"))),
      piece(5,51,"agate",0.5)),legLimit=4)
    for (mode <- List("hybrid","semantic")) {
      val store=new ManifestArchiveClausesDummy(setup)
      val result=run(store,q(s"mode:$mode copper NOT (zinc tin)"))
      assertEquals((ids(result),result.page.total,embeds(store)),(List(uuid(1),uuid(2),uuid(3)),3L,List("copper")))
      assertEquals(ranks(store).head.request.excluded.size,1)
      assertEquals(store.events.collect { case Cut(_,_,legRows) => legRows },List(4L))
      assertEquals(result.evidence.flatMap(_.matches).map(_.kind).distinct,
        List(if(mode=="hybrid") ArchiveMatchKind.Literal else ArchiveMatchKind.Semantic))
      val separate=new ManifestArchiveClausesDummy(setup)
      assertEquals(ids(run(separate,q(s"mode:$mode copper NOT zinc NOT tin"))),List(uuid(1)))
    }
  }

  test("H2/H3/H6/H7: metadata holds all items in one value, vetoes per clause, and can never select in Semantic") {
    val one=head(1,"harbour granite",project="x",published=false)
    val split=head(2,"harbour",project="granite",published=false)
    val veto=head(3,"harbour granite",project="zinc",published=false)
    val other=head(4,"harbour granite",project="y",published=false)
    val setup=Setup(Vector(one,split,veto,other),Vector.empty)
    val hybrid=new ManifestArchiveClausesDummy(setup)
    val query=q("the OR (project:x AND harbour AND granite NOT zinc) OR (project:y AND harbour AND granite NOT zinc)")
    val result=run(hybrid,query)
    assertEquals(ids(result),List(uuid(1),uuid(4)))
    assertEquals(result.page.rows.map(_.matchedView),List.fill(2)(Some(ContentView(3,None))))
    assert(result.evidence.forall(_.matches.isEmpty))
    assertEquals(ranks(hybrid).map(_.request.reach),List(HybridReach.Embedded,HybridReach.Every))
    val membership=hybrid.events.collect { case Member(ref) => ref.source -> ref.matches.map(_.clause) }
    assertEquals(membership,List(one.id -> Vector(0),other.id -> Vector(0)))
    assertEquals(finishes(hybrid).head.words.map(w => w.source -> w.index),Vector(one.id -> 1,other.id -> 1))
    val semantic=new ManifestArchiveClausesDummy(setup)
    assertEquals(run(semantic,q("mode:semantic harbour AND granite NOT zinc")).page.total,0L)
    assert(!semantic.events.exists(_.isInstanceOf[Members]))
  }

  test("F8 and reader admission: only Hybrid words reach incompatible publications; no off or hidden source counts") {
    val w=piece(1,11,"copper")
    val setup=Setup(Vector(head(1),head(2,"copper"),head(3,"copper",readers=Set("bob")),head(4,"copper",consent=false)),
      Vector(w.copy(distances=Map.empty),piece(3,31,"copper",0),piece(4,41,"copper",0)))
    val store=new ManifestArchiveClausesDummy(setup)
    val found=run(store,q("copper"))
    assertEquals((ids(found),found.page.total),(List(uuid(1),uuid(2)),2L))
    assertEquals(found.page.rows.map(_.matchedView),List(Some(serving(1)),Some(ContentView(3,None))))
    assertEquals(found.evidence.map(_.matches.map(_.kind)),List(List(ArchiveMatchKind.Literal),Nil))
    assertEquals(refIds(store),List(uuid(11).toString))
    assertEquals(run(new ManifestArchiveClausesDummy(setup),q("mode:semantic copper")).page.total,0L)
    assertEquals(ids(run(new ManifestArchiveClausesDummy(setup),q("copper"),who="bob")),List(uuid(3)))
  }

  test("F5/F9/H2: merge indexed final refs at max score and hydrate a repeated piece once in its winning clause") {
    val repeated=piece(1,11,"copper zinc",0.3,slot=5,other=Map(west -> 0.01)).copy(tie=None)
    val meaning=piece(1,12,"agate",0.01,slot=6,other=Map(west -> 0.04))
    val a=head(1,project="x"); val b=head(2,"zinc",project="x")
    val bWithVeto=b.copy(row=b.row.copy(head=b.row.head.copy(metadata=b.row.head.metadata.copy(workdir=Some("lead")))))
    val c=head(3,"zinc",project="y",published=false)
    val independent=piece(2,21,"copper copper",0.1,other=Map(west -> 0.8))
    val setup=Setup(Vector(a,bWithVeto,c),Vector(repeated,meaning,independent))
    val store=new ManifestArchiveClausesDummy(setup)
    val query=q("(project:x AND copper) OR ((project:x OR project:y) AND zinc NOT lead)",limit=1)
    val select: String => List[Double] = text => if(text=="copper") east else west
    val result=run(store,query,embed=select)
    assertEquals((ids(result),result.page.total),(List(uuid(1)),3L))
    assertEquals(result.evidence,List(ArchiveSearchEvidence(uuid(1),List(
      ArchiveSourceMatch(serving(1),Span("m11",17,21),ArchiveMatchKind.Literal,"zinc",None),
      ArchiveSourceMatch(serving(1),Span("m12",10,15),ArchiveMatchKind.Semantic,"copper",Some("summary"))))))
    assertEquals((position(query,result).id,position(query,result).relevanceScore),(uuid(1),Some("0.03278688524590164")))
    assertEquals(phases(store),List("embed","embed","join","time","standing","restrict","restrict","rank","rank","members",
      "finish","row","bind","bind","view","piece","view","piece","exit","epoch"))
    val rs=ranks(store)
    assertEquals(rs.map(r => (r.ids,r.vector)),List((Some(Vector(a.id,b.id)),east),(Some(Vector(a.id,b.id,c.id)),west)))
    rs.foreach { r =>
      val sent=r.request
      assertEquals((sent.mode,sent.policy,sent.window,sent.scan,sent.sourceOrder,sent.perSource,sent.page),
        (RetrievalMode.Hybrid,WordCandidates.BoundedPieces,SemanticWindow.Chunks,RankRequest.SemanticScan.Completed,SourceOrder.Utf8,2,RankPage.WholeWindow))
      assert(!sent.scope.includeArchived && sent.scope.among.isEmpty && sent.scope.filters.isEmpty)
    }
    val folds=store.events.collect { case Members(request) => request }
    assertEquals(folds.map(r => (r.corpus,r.sourceOrder)),List((ValueCorpus.Heads,SourceOrder.Utf8)))
    val issued=rs.map(r => r.request.scope -> r.request.deadline)++folds.map(r => r.scope -> r.deadline)
    assertEquals(issued.map(_._1).distinct,List(RetrievalScope(SourceAdmission.Reader(reader),Vector.empty,false,EpochSeconds(BigDecimal(1700000000)),None)))
    assert(issued.map(_._2).sliding(2).forall {
      case List(ReadDeadline.Within(a),ReadDeadline.Within(b)) => a>b
      case _ => false
    })
    val facts=finishes(store).head
    assertEquals(facts.words.map(w => (w.index,w.source)),Vector(1 -> c.id))
    assertEquals(facts.candidates.groupMap(_.index)(_.ref.chunkId).view.mapValues(_.toSet).toMap,
      Map(0 -> Set(repeated.id,meaning.id,independent.id),1 -> Set(repeated.id,meaning.id,independent.id)))
    assertEquals(bodies(store).map(b => (b.address.slot,b.tieOrdinal)),List((5,None),(6,Some(6))))
    assertEquals(admitted(store).map(_._1),List(s"row:${a.id}",s"view:${a.id}:${repeated.id}",s"piece:${a.id}:${repeated.id}",s"view:${a.id}:${meaning.id}",s"piece:${a.id}:${meaning.id}"))
    val seek=new ManifestArchiveClausesDummy(setup)
    val next=run(seek,query.copy(cursor=result.page.nextCursor),embed=select)
    assertEquals((ids(next),next.page.total,refIds(seek)),(List(uuid(2)),3L,List(independent.id)))
  }

  test("H1/H5: metadata and the nearest nonword piece tie in binary64; a 900th piece does not add to its title") {
    val a=head(1,"harbour",time=Some(300)); val b=head(2,"harbour",time=Some(200))
    val c=head(3,"harbour",time=Some(100)); val d=head(4,time=Some(50))
    val low=piece(2,21,"agate",0.9)
    val nearest=piece(4,41,"agate",0.001)
    val filler=Vector.tabulate(898)(i => piece(4,1000+i,"agate",(i+2)/1000d,slot=i+1))
    val setup=Setup(Vector(a,b,c,d),Vector(nearest,low)++filler)
    val first=new ManifestArchiveClausesDummy(setup)
    val query=q("harbour",limit=2)
    val result=run(first,query)
    assertEquals((ids(result),result.page.total),(List(uuid(1),uuid(2)),4L))
    assertEquals(result.page.rows.map(_.matchedView),List(Some(ContentView(3,None)),Some(serving(2))))
    assertEquals(result.evidence.map(_.matches.map(_.span)),List(Nil,List(Span("m21",10,15))))
    assertEquals((position(query,result).id,position(query,result).last,position(query,result).relevanceScore),
      (uuid(2),Some("200.000000000"),Some(floor)))
    val pieces=finishes(first).head.candidates.map(c => c.ref.chunkId -> c.ref.score).toMap
    assertEquals(pieces(nearest.id),floor.toDouble)
    assertEquals(pieces(low.id),1d/960d)
    val seek=new ManifestArchiveClausesDummy(setup)
    val next=run(seek,query.copy(cursor=result.page.nextCursor))
    assertEquals((ids(next),next.page.total,next.page.nextCursor),(List(uuid(3),uuid(4)),4L,None))
    assertEquals(refIds(seek),List(nearest.id,uuid(1000).toString))
  }

  test("F7: twelve sessions seek as ten then two across the title/nearest tie, with no row lookahead") {
    val written=(1 to 9).map(n => head(n,time=Some(n))).toVector
    val wordPieces=(1 to 9).map(n => piece(n,100+n,"copper",n/20d)).toVector
    val setup=Setup(written++Vector(head(10,"copper",time=Some(12),published=false),head(11,time=Some(11)),head(12)),
      wordPieces++Vector(piece(11,111,"agate",0.001),piece(12,112,"agate",0.9)))
    val query=q("copper")
    val first=new ManifestArchiveClausesDummy(setup)
    val result=run(first,query)
    assertEquals((ids(result),result.page.total),((1 to 10).map(uuid).toList,12L))
    val pos=position(query,result)
    assertEquals((pos.id,pos.relevanceScore,pos.last),(uuid(10),Some(floor),Some("12.000000000")))
    assertEquals(first.events.collect { case Row(id) => id },(1 to 10).map(uuid).toList)
    assertEquals(refIds(first),(101 to 109).map(n => uuid(n).toString).toList)
    val seek=new ManifestArchiveClausesDummy(setup)
    val next=run(seek,query.copy(cursor=result.page.nextCursor))
    assertEquals((ids(next),next.page.total,next.page.nextCursor),(List(uuid(11),uuid(12)),12L,None))
    assertEquals(seek.events.collect { case Row(id) => id },List(uuid(11),uuid(12)))
    assertEquals(refIds(seek),List(uuid(111).toString,uuid(112).toString))
  }

  test("H4: metadata ties page by descending nanoseconds, UUID, then null timestamp") {
    val a=head(1,"harbour",published=false)
    val b=head(2,"harbour",time=Some(100),published=false)
    val c=head(3,"harbour",time=Some(100),published=false)
    val d=head(4,"harbour",time=Some(100),published=false)
    val nanos=d.copy(row=d.row.copy(lastTimestamp=Some("1970-01-01T00:01:40.000000001Z")))
    val setup=Setup(Vector(a,b,c,nanos),Vector.empty)
    val store=new ManifestArchiveClausesDummy(setup)
    var query=q("harbour",limit=1)
    for (n <- List(4,2,3,1)) {
      val result=run(store,query)
      assertEquals((ids(result),result.page.total,result.evidence.map(_.matches)),(List(uuid(n)),4L,List(Nil)))
      query=query.copy(cursor=result.page.nextCursor)
      assertEquals(query.cursor.isEmpty,n==1)
    }
  }

  test("fields qualify each head flag against full tags before union, while returned tags are capped") {
    val tags=(1 to 32).map(n => f"tag-$n%02d").toList
    val a=head(1,"amber",project="wrong",published=false,tags=tags:+"wanted")
    val b=head(2,"amber",project="right",published=false,tags=tags:+"wanted")
    val c=head(3,"basalt",project="wrong",published=false,tags=tags:+"wanted")
    val store=new ManifestArchiveClausesDummy(Setup(Vector(a,b,c),Vector.empty))
    val result=run(store,q("(project:right AND amber) OR (tag:wanted AND basalt)"))
    assertEquals(finishes(store).head.words.map(w => w.source -> w.index),Vector(a.id -> 0,b.id -> 0,c.id -> 1))
    assertEquals((ids(result),result.page.total),(List(uuid(2),uuid(3)),2L))
    assertEquals(result.page.rows.map(_.tags),List(tags,tags))
    assertEquals(admitted(store).map(_._1),List(s"row:${b.id}",s"row:${c.id}"))
  }

  test("a higher-scored meaning place precedes a word place even with a later logical slot") {
    val a=piece(1,11,"agate",0.01,slot=5)
    val b=piece(1,12,"copper",0.9)
    val crowd=Vector.tabulate(70)(n => piece(2,200+n,"copper copper",0.1+n/1000d,slot=n))
    val setup=Setup(Vector(head(1),head(2),head(3)),Vector(a,b,piece(3,31,"gate",0.99))++crowd)
    val store=new ManifestArchiveClausesDummy(setup)
    val query=q("copper",limit=1)
    val first=run(store,query)
    assertEquals((ids(first),first.page.total),(List(uuid(2)),3L))
    val seek=new ManifestArchiveClausesDummy(setup)
    val second=run(seek,query.copy(cursor=first.page.nextCursor))
    assertEquals((ids(second),position(query,second).relevanceScore),(List(uuid(1)),Some(floor)))
    assertEquals(second.evidence.head.matches,List(
      ArchiveSourceMatch(serving(1),Span("m11",10,15),ArchiveMatchKind.Semantic,"copper",Some("summary")),
      ArchiveSourceMatch(serving(1),Span("m12",10,16),ArchiveMatchKind.Literal,"copper",None)))
    assertEquals(refIds(seek),List(a.id,b.id))
  }

  test("two installations sharing a chunk ID keep both sessions and their serving evidence") {
    val a=piece(1,11,"agate",0.1,summary="first publication")
    val b=piece(2,11,"copper",0.2,summary="second publication")
    val store=new ManifestArchiveClausesDummy(Setup(Vector(head(1),head(2)),Vector(a,b)))
    val result=run(store,q("mode:semantic copper"))
    assertEquals((ids(result),result.page.total),(List(uuid(1),uuid(2)),2L))
    assertEquals(result.evidence,List(
      ArchiveSearchEvidence(uuid(1),List(ArchiveSourceMatch(serving(1),Span("m11",10,15),ArchiveMatchKind.Semantic,"copper",Some("first publication")))),
      ArchiveSearchEvidence(uuid(2),List(ArchiveSourceMatch(serving(2),Span("m11",10,16),ArchiveMatchKind.Semantic,"copper",Some("second publication"))))))
    assertEquals(bodies(store).map(b => (b.address.session,b.address.id,b.view)),
      List((uuid(1),a.id,serving(1)),(uuid(2),b.id,serving(2))))
    val hybrid=new ManifestArchiveClausesDummy(Setup(Vector(head(1),head(2)),Vector(a,b)))
    val word=run(hybrid,q("copper"))
    assertEquals((ids(word),word.page.total),(List(uuid(2),uuid(1)),2L))
    assertEquals(word.evidence.map(_.matches.head.kind),List(ArchiveMatchKind.Literal,ArchiveMatchKind.Semantic))
  }

  test("semantic witness cuts use actual distance even when the candidate scores round together") {
    val store=new ManifestArchiveClausesDummy(Setup(Vector(head(1)),Vector(
      piece(1,11,"farther",2e-18,slot=0),piece(1,12,"middle",1e-18,slot=1),piece(1,13,"nearest",0d,slot=2))))
    run(store,q("mode:semantic copper"))
    assertEquals(store.events.collect { case Cut(refs,_,_) => refs.map(r => (r.ordinal,r.distance,r.score)) },
      List(List((2,Some(0d),1d),(1,Some(1e-18),1d))))
  }

  test("tied piece scores use an independent historical ordinal rather than a logical slot") {
    val unknown=piece(1,11,"gate",slot=0).copy(tie=None)
    val known=piece(1,12,"door",slot=1).copy(tie=Some(Int.MaxValue))
    val store=new ManifestArchiveClausesDummy(Setup(Vector(head(1)),Vector(unknown,known)))
    val result=run(store,q("mode:semantic copper"))
    assertEquals(store.events.collect { case Cut(refs,_,_) => refs.map(_.ordinal) },List(List(1,0)))
    assertEquals(result.evidence.head.matches.map(_.span.messageId),List("m12","m11"))
    assertEquals(bodies(store).map(b => (b.address.slot,b.tieOrdinal)),List((1,Some(Int.MaxValue)),(0,None)))
  }

  test("two semantic spans fill the places before the next body; a summary-only word shows the single whole span") {
    val a=piece(1,11,"agate",0.1); val b=piece(1,12,"copper",0.2,slot=1)
    val both=List(Span("first",2,4),Span("second",0,3))
    val store=new ManifestArchiveClausesDummy(Setup(Vector(head(1)),Vector(a.copy(body=a.body.copy(spans=both)),b)))
    val result=run(store,q("mode:semantic copper"))
    assertEquals(result.evidence.head.matches,both.map(span => ArchiveSourceMatch(serving(1),span,ArchiveMatchKind.Semantic,"copper",Some("summary"))))
    assertEquals(refIds(store),List(a.id))
    assert(!store.events.exists { case Probe(ref) => ref.address.id==b.id; case _ => false })
    val summaryOnly=piece(1,11,"agate",summary="copper")
    val word=run(new ManifestArchiveClausesDummy(Setup(Vector(head(1)),Vector(summaryOnly))),q("copper"))
    assertEquals(word.evidence.head.matches,List(ArchiveSourceMatch(serving(1),Span("m11",10,15),ArchiveMatchKind.Literal,"copper",None)))
  }

  test("a wrong slot, receipt or row view refuses before the piece read; retirement and a wrong body fail distinctly") {
    val a=piece(1,11,"gate",slot=8)
    val setup=Setup(Vector(head(1)),Vector(a))
    val query=q("mode:semantic copper")
    val changes=List[Authority => Authority](p => p.copy(address=p.address.copy(slot=7)),p => p.copy(receipt=None),
      p => p.copy(address=p.address.copy(incarnation=Incarnation(8,true))))
    for (fixture <- changes.map(change => setup.copy(authorityChange=Map(a.key -> change))) :+
      setup.copy(changeRow=r => r.copy(matchedView=Some(r.head.view)))) {
      val store=new ManifestArchiveClausesDummy(fixture)
      refusal("projection")(run(store,query))
      assert(!store.events.exists(_.isInstanceOf[Probe]))
      assertEquals(store.events.last,Exit)
    }
    val retired=new ManifestArchiveClausesDummy(setup.copy(retired=Set(a.key)))
    refusal("indexed-view-retired")(run(retired,query))
    assertEquals(retired.events.collect { case Probe(ref) => ref.view },List(serving(1)))
    assertEquals(refIds(retired),Nil)
    val body=new ManifestArchiveClausesDummy(setup.copy(wrongBody=Map(a.key -> a.body.copy(id=uuid(12)))))
    refusal("projection")(run(body,query))
    assertEquals((refIds(body),body.events.last),(List(a.id),Exit))
  }

  test("row, named view and whole piece share one source allowance; a refused admission prevents the body fetch") {
    val h=head(1,tags=List("tagged"))
    val raw=piece(1,11,"gate")
    val capped=ArchiveSearchPolicy.maximumSourceBytes
    val seed=raw.body.copy(tags=List("x"))
    val overhead=rowBytes(h.row)+viewBytes(serving(1))+bodyBytes(seed)
    val exact=seed.copy(tags=List("x"*(1+(capped-overhead).toInt)))
    val oneMore=exact.copy(tags=List(exact.tags.head+"x"))
    val query=q("mode:semantic copper")
    def fixture(body: Chunk): ManifestArchiveClausesDummy = new ManifestArchiveClausesDummy(Setup(Vector(h),Vector(raw.copy(body=body))))
    def caller(capacity: Long,seen: scala.collection.mutable.ListBuffer[Long]): ReadBudget = ReadBudget.admitted(new ReadAdmission {
      def consume(bytes: Long): Unit = {
        Check(seen.sum+bytes<=capacity,"read-budget","caller admission exhausted")
        seen+=bytes
      }
    })
    val seen=scala.collection.mutable.ListBuffer.empty[Long]
    val store=fixture(exact)
    assertEquals(ids(run(store,query,caller(capped,seen))),List(uuid(1)))
    val charged=List(rowBytes(h.row),viewBytes(serving(1)),bodyBytes(exact))
    assertEquals(admitted(store),List(s"row:${h.id}",s"view:${h.id}:${raw.id}",s"piece:${h.id}:${raw.id}").zip(charged))
    assertEquals((seen.toList,seen.sum),(charged,capped))
    for ((body,budget) <- List(exact -> caller(capped-1,scala.collection.mutable.ListBuffer.empty),oneMore -> ReadBudget.unrestricted)) {
      val denied=fixture(body)
      refusal("read-budget")(run(denied,query,budget))
      assertEquals(denied.events.takeRight(2),List(Charge(s"piece:${h.id}:${raw.id}",bodyBytes(body),false),Exit))
      assertEquals((refIds(denied),admitted(denied).map(_._2)),(Nil,charged.take(2)))
    }
  }

  test("an oversized encoded answer refuses after admissible source reads, not as a partial page") {
    val heavy=piece(1,11,"agate",summary="銅"*45000)
    val store=new ManifestArchiveClausesDummy(Setup(Vector(head(1)),Vector(heavy)))
    refusal("read-budget")(run(store,q("mode:semantic copper")))
    assertEquals(refIds(store),List(heavy.id))
    assert(admitted(store).map(_._2).sum<ArchiveSearchPolicy.maximumSourceBytes)
    assertEquals(store.events.last,Exit)
  }

  test("a failed second cut cannot finish a page, and a fresh epoch can veto a fully delivered callback") {
    val setup=Setup(Vector(head(1)),Vector(piece(1,11,"copper")))
    val query=q("copper OR zinc")
    for ((reason,code) <- List(UnavailableReason.DeadlineExceeded -> "deadline",UnavailableReason.Incomplete -> "unavailable")) {
      val store=new ManifestArchiveClausesDummy(setup.copy(refuseRank=Map(2 -> RetrievalError.unavailable(reason))))
      refusal(code)(run(store,query))
      assertEquals(phases(store),List("embed","embed","join","time","standing","rank","rank","exit"))
      assertEquals(store.events.collect { case Cut(refs,_,_) => refs.map(_.chunkId) },List(List(uuid(11).toString)))
    }
    val changed=new ManifestArchiveClausesDummy(setup.copy(epochAfter=3L))
    refusal("unavailable")(run(changed,q("copper")))
    assertEquals(refIds(changed),List(uuid(11).toString))
    assertEquals(changed.events.takeRight(2),List(Exit,Epoch(1L,3L)))
  }
}
