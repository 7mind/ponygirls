package chronicle

import chronicle.api.*
import java.math.{BigDecimal as Decimal}
import java.time.Instant
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.{LexicalRule,ScoreCodec,WordCandidates}
import scala.concurrent.duration.*
import ManifestArchiveInterfaces.*
import ManifestArchiveRules.*

/** Store-free examples at the seam. The supplied head flags, cuts and authority readings are inputs,
  * not simulations of a repeatable snapshot, completed ANN scan or live authorization. */
final class ManifestArchiveRulesTest extends munit.FunSuite {
  private def uuid(n: Int): UUID = new UUID(0,n)
  private def query(text: String): ArchiveQuery = ArchiveQuery(text,ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true)
  private def table(text: String): Page = page(Surface.Table,"reader",query(text))
  private def cards(text: String): Page = page(Surface.Cards,"reader",query(text))
  private val in=scope("reader",EpochSeconds.fromInstant(Instant.parse("2026-02-01T00:00:00Z")))
  private val remaining=ReadDeadline.Within(2.seconds)
  private val generation=uuid(200)
  private val version=s"$generation.receipted"
  private val pin=ManifestPin(version,"install")
  private val publication=ContentView(2,Some(generation))
  private def row(n: Int): ArchiveRow = {
    val source=SourceIdentity("collector","native",SourceFormat.Pi,s"source-$n",None)
    val metadata=Metadata(s"session $n",Some("x"),None,None,None,None,"pi",None,None,None,Nil)
    val head=SessionInfo(ContentView(3,None),uuid(n),"owner",3,Some(2),metadata,source,Completion.Quiescent,false)
    ArchiveRow(head,Some(publication),None,None,1,Nil,None,None)
  }
  private def address(session: Int,piece: Int,slot: Int): Address =
    Address(ValueCorpus.Publications,uuid(session),version,Some(pin.id),Incarnation(4,true),slot,uuid(piece).toString)
  private def authority(a: Address,ordinal: Option[Int]): Authority = Authority(a,publication,Some(pin),Some(pin),ordinal,true)
  private def bound(session: Int,piece: Int,slot: Int): Bound = {
    val a=address(session,piece,slot); bind(a,authority(a,Some(slot)))
  }
  private def payload(ref: Bound,text: String,summary: String,start: Int): Chunk = Chunk(UUID.fromString(ref.address.id),ref.address.session,
    text,summary,Nil,List(Span("m",start,start+text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length)),0d)

  test("one written AND: cards embed joined texts; the table and fallback embed distinct term texts") {
    assertEquals(cards("copper AND zinc").embeddings,List("copper zinc"))
    assertEquals(table("copper AND zinc").embeddings,List("copper","zinc"))
    val distinct=table("copper \"zinc tin\" OR copper zinc tin")
    assertEquals((distinct.embeddings,calls(distinct).windows.map(_.index)),(List("copper zinc tin"),List(0,1)))
    val fallback=cards("(copper AND zinc) OR project:x")
    assertEquals((fallback.route,fallback.embeddings),(ClauseRoute.Statements,List("copper","zinc")))
  }
  test("a routed expansion beyond sixteen or a joined text beyond the embedding bound uses list calls") {
    val wide="(amber OR brass OR copper OR tin OR iron) AND (zinc OR bronze OR nickel OR gold)"
    val left=s"${"a"*512} ${"b"*511}"; val right=s"${"c"*512} ${"d"*511}"
    for((text,texts) <- List(wide -> List("amber","brass","copper","tin","iron","zinc","bronze","nickel","gold"),
        s"$left AND $right" -> List(left,right))) {
      val p=cards(text)
      assertEquals(p.route,ClauseRoute.Statements)
      val requested=calls(p)
      assertEquals(requested.windows.map(_.text),texts)
      assertEquals(requested.members.map(b => b.corpus -> b.indices),
        List(ValueCorpus.Publications,ValueCorpus.Heads).map(_ -> texts.indices.toVector))
    }
  }
  test("all contradicted clauses: no vector, but guarded and counted as bounded; field-only browse calls no index") {
    val dropped=cards("copper AND NOT copper")
    val fields=table("status:queued")
    assertEquals((dropped.embeddings,calls(dropped),needsStanding(dropped),countScope(dropped)),
      (Nil,Calls(Nil,Nil),true,ArchiveTextScope.BoundedCandidateSets))
    assertEquals((calls(fields),needsStanding(fields),countScope(fields)),(Calls(Nil,Nil),false,ArchiveTextScope.ExactLexical))
  }
  test("joined membership and rank use one reader and time; denied standing blocks even an empty clauses callback") {
    val requests=List.newBuilder[(RetrievalScope,ReadDeadline)]
    var samples=0; var deadlines=0; var checked=List.empty[String]
    val door=new Joined {
      protected def read[A](reader: String,page: Page,budget: ReadBudget)(work: ReadUnit => A): A = work(new ReadUnit {
        def now: EpochSeconds = { samples+=1; EpochSeconds(BigDecimal(samples)) }
        def remaining: ReadDeadline = { deadlines+=1; ReadDeadline.Within((4-deadlines).seconds) }
        def semantic(): (StoredVector,Int) = {
          checked=checked :+ reader
          if(reader!="alice") throw DomainError("embedding-change","pending")
          (StoredVector.Piece,1)
        }
        def members[B](request: MembersRequest,initial: B)(append: (B,MemberRef) => B): B = {
          requests+=request.scope -> request.deadline; initial
        }
        def rank(request: RankRequest,ids: Option[QualifyingIds],vector: List[Double]): Ranked = {
          requests+=request.scope -> request.deadline; Ranked(Nil,0,CountScope.CandidateWindow,None,Some(0L))
        }
        def fields: Fields=fail("unexpected field read")
        def hydration: Hydration=fail("unexpected hydration")
      })
    }
    val p=page(Surface.Cards,"alice",query("copper")); val c=calls(p)
    door.joined("alice",p,ReadBudget.unrestricted) { state =>
      assertEquals(checked,List("alice"))
      state.members(c.members.head,0)((n,_) => n+1)
      state.windows.get.rank(c.windows.head,None,List(1d))
    }
    val expected=RetrievalScope(SourceAdmission.Reader("alice"),Vector.empty,false,EpochSeconds(BigDecimal(1)),None)
    assertEquals(requests.result(),List(expected -> ReadDeadline.Within(3.seconds),expected -> ReadDeadline.Within(2.seconds)))
    val empty=page(Surface.Cards,"bob",query("tin NOT tin"))
    assertEquals(intercept[DomainError](door.joined("bob",empty,ReadBudget.unrestricted)(_ => fail("unguarded answer"))).code,"embedding-change")
    val lexical=page(Surface.Table,"bob",query("mode:lexical tin"))
    assert(door.joined("bob",lexical,ReadBudget.unrestricted)(_.windows.isEmpty))
  }
  test("list membership stays complete across namespaces; terms stay inside one value, negatives also get a window") {
    val p=table("project:x AND (copper zinc OR NOT tin)")
    val c=calls(p)
    val requests=c.members.map(b => members(b,in,remaining))
    assertEquals(requests.map(_.corpus),List(ValueCorpus.Publications,ValueCorpus.Heads))
    requests.foreach { r =>
      val term=r.clauses.head.plan
      def holds(value: String): Boolean = LexicalRule.matches(term,LexicalRule.analyze(Vector(value)))
      assert(!List("copper","zinc").exists(holds)); assert(holds("zinc and copper"))
      assertEquals(r.clauses.flatMap(_.excluded),Vector.empty)
      assertEquals((r.sourceOrder,r.scope.admission,r.scope.includeArchived,r.deadline),(SourceOrder.Utf8,SourceAdmission.Reader("reader"),false,remaining))
    }
    assertEquals(c.windows.map(_.text),List("copper zinc","tin"))
    val asked=List.newBuilder[ArchiveExpression]
    val all=Vector.tabulate(1100)(n => uuid(n).toString)
    val project=ArchiveExpression.Field(ArchivePredicate.Project("x"))
    val ids=restrictions(c)(f => { asked+=f; all })
    assertEquals(asked.result(),List(project)); assert(c.windows.forall(w => ids(w.fields)==all))
    val r=rank(c.windows.last,in,remaining)
    assertEquals((r.mode,r.plan,r.excluded,r.reach,r.policy),(RetrievalMode.Semantic,None,Vector.empty,HybridReach.Embedded,WordCandidates.BoundedPieces))
    assertEquals((r.window,r.scan,r.perSource,r.page,r.sourceOrder,r.deadline),
      (SemanticWindow.Chunks,RankRequest.SemanticScan.Completed,2,RankPage.WholeWindow,SourceOrder.Utf8,remaining))
    val onlyWords=table("mode:lexical NOT copper")
    assertEquals((calls(onlyWords).windows,countScope(onlyWords)),(Nil,ArchiveTextScope.ExactLexical))
  }
  test("F6: differently filtered OR clauses make separate pre-cut restrictions; a present empty one is not unrestricted") {
    val c=calls(cards("(project:x AND amber) OR (project:y AND basalt) OR tin"))
    val projects=List.fill(1100)("outside") ++ List("x","y","y")
    val admitted=restrictions(c) { f => projects.zipWithIndex.collect {
      case (project,i) if f.evaluate(_ => false,_==ArchivePredicate.Project(project)) => uuid(i).toString
    }.toVector }
    assertEquals(c.windows.map(w => w.text -> admitted.get(w.fields)),List("amber" -> Some(Vector(uuid(1100).toString)),
      "basalt" -> Some(Vector(uuid(1101).toString,uuid(1102).toString)),"tin" -> None))
    val empty=restrictions(c)(_ => Vector.empty)
    assertEquals(c.windows.map(w => empty.get(w.fields)),List(Some(Vector.empty),Some(Vector.empty),None))
    assert(rank(c.windows.head,in,remaining).scope.among.isEmpty)
  }
  test("H2/H6: vetoing metadata only vetoes its own clause; semantics has piece exclusions but no heads call") {
    val c=calls(cards("(the NOT lead) OR (harbour NOT zinc)"))
    val batch=c.members.head
    val r=members(batch,in,remaining)
    assertEquals(r.clauses.size,1)
    val term=r.clauses.head
    val values=Vector("harbour","zinc").map(v => LexicalRule.analyze(Vector(v)))
    assert(values.exists(LexicalRule.matches(term.plan,_)) && LexicalRule.metadataExcluded(values,term.excluded))
    val allowed=LexicalRule.applyExcluded(Vector("harbour gate","zinc gate"),c.windows.last.excluded)(v => LexicalRule.analyze(Vector(v)))
    assertEquals(allowed,Vector("harbour gate"))
    assertEquals(c.windows.map(_.reach),List(HybridReach.Embedded,HybridReach.Every))
    val found=words(batch,MemberRef("source","3",None,Vector(MemberMatch(0,2,"2"))))
    assertEquals(found.map(w => (w.index,w.corpus,w.hit.ordinal)),Vector((1,ValueCorpus.Heads,2)))
    val semantic=calls(cards("mode:semantic harbour NOT zinc"))
    val s=rank(semantic.windows.head,in,remaining)
    assertEquals((s.plan,s.mode,semantic.members),(None,RetrievalMode.Semantic,Nil))
    assert(s.excluded.exists(LexicalRule.matches(_,values.last)))
  }
  test("NOT uses all readable live heads, including an unpublished indexing-off head, but never a hidden head") {
    val p=table("mode:lexical NOT copper").parsed
    val off=row(1).copy(publishedView=None)
    val inputs=List((off,true,Set.empty[Int]),(row(2),false,Set.empty[Int]),(row(3),true,Set(0)))
    assertEquals(inputs.collect { case (r,readable,terms) if listMatches(p,readable,r,terms) => r.head.id },List(uuid(1)))
    assertEquals(matchedView(off,false,false),None)
  }
  test("tag predicates use full consenting tags; displayed truncation preserves the Tags key but not every match") {
    val own=List.tabulate(32)(i => f"mint-$i%02d")
    val p=table("tag:zinc").parsed
    val full=row(1).copy(tags=ArchiveRows.tags("zinc"::own))
    assert(listMatches(p,true,full,Set.empty)); assert(!listMatches(p,true,full.copy(tags=own),Set.empty))
    assert(!ArchiveRows.shown(full.tags).contains("zinc"))
    assertEquals(ArchiveRows.key(ArchiveSort.Tags,full.copy(tags=ArchiveRows.shown(full.tags))).map(_.text),Some("mint-00"))
  }
  test("nanosecond [after,before), parked Running and missing-last in either direction with UUID ties") {
    val a=row(1).copy(lastTimestamp=Some("2026-01-01T00:00:00.000000001Z")); val b=row(2).copy(lastTimestamp=a.lastTimestamp)
    val c=row(3).copy(lastTimestamp=Some("2026-01-01T00:00:00.000000002Z")); val d=row(4)
    val rows=List(d,c,b,a)
    val p=table("after:2026-01-01T00:00:00.000000001Z before:2026-01-01T00:00:00.000000002Z").parsed
    assertEquals(rows.filter(listMatches(p,true,_,Set.empty)).map(_.head.id),List(uuid(2),uuid(1)))
    def order(dir: SortDirection)=rows.sorted(using ArchiveRows.ordering(ArchiveSort.LastTimestamp,dir)).map(_.head.id)
    assertEquals(order(SortDirection.Asc),List(1,2,3,4).map(uuid)); assertEquals(order(SortDirection.Desc),List(3,1,2,4).map(uuid))
    assertEquals(EmbeddingStanding.effective(Some(JobState.Running -> 7L),true,9L),ArchiveStatus.Queued)
    assertEquals(EmbeddingStanding.effective(Some(JobState.Running -> 7L),false,7L),ArchiveStatus.Queued)
  }
  test("list score: two namespaces give one flat; two pieces give one best distance per session; ties rank 1,1,3") {
    val p=table("copper AND NOT zinc").parsed
    def w(i: Int,n: Int,corpus: ValueCorpus)=Word(i,corpus,uuid(n).toString,"3",None,MemberMatch(i,0,"0"))
    def candidate(i: Int,n: Int,slot: Int,d: Double)=Candidate(i,RankedRef(uuid(n).toString,version,Some(pin.id),slot,uuid(slot).toString,false,0L,Some(d),1d-d,slot+1))
    val facts=Facts(Vector(w(0,1,ValueCorpus.Heads),w(0,1,ValueCorpus.Publications),w(1,4,ValueCorpus.Heads)),Vector(
      candidate(0,1,0,0.5),candidate(0,1,1,0.125),candidate(0,2,0,0.125),candidate(0,3,0,0.25),candidate(1,4,0,0.0)))
    assertEquals(listScores(p,facts).view.mapValues(ScoreCodec.decimal).toMap,Map(uuid(1).toString -> "0.03278688524590163934",
      uuid(2).toString -> "0.01639344262295081967",uuid(3).toString -> "0.01587301587301587302"))
  }
  private def head(n: Int,time: Option[String],title: Boolean)=ArchiveClauseHead(uuid(n),time,if(title) Set(0) else Set.empty,Option.when(title)(flatScore))
  private def candidate(n: Int,k: Int,i: Int,score: Double,ordinal: Option[Int],word: Boolean)=
    ArchiveClausePiece(i,uuid(n),uuid(k),ordinal,pieceScore(score,uuid(n),uuid(k)),word)

  test("H1/H4/H5: 900th plus title between titles, nearest nonword tied at binary64 flat; seek every tie exactly once") {
    val nearest=candidate(4,44,0,1d/61,Some(0),false); val far=candidate(2,22,0,1d/960,Some(0),false)
    val found=ArchiveClauseMerge.sessions(List(nearest,far),List(head(4,Some("1"),false),head(3,Some("2"),true),head(2,Some("3"),true),
      head(1,Some("4"),true),head(6,None,true),head(5,Some("1"),true)))
    assertEquals(found.map(_.id),List(1,2,3,4,5,6).map(uuid))
    assertEquals(matchedView(row(2),true,found(1).pieces.nonEmpty),Some(publication))
    assertEquals(matchedView(row(1),true,found.head.pieces.nonEmpty),Some(ContentView(3,None)))
    val q=query("harbour")
    for((hit,i) <- found.zipWithIndex) {
      val token=clauseCursor(q,"reader",hit)
      val pos=page(Surface.Cards,"reader",q.copy(cursor=Some(token))).cursor.get
      assertEquals(pos.relevanceScore,Some("0.01639344262295082"))
      assertEquals(found.filter(ArchiveClauseMerge.after(pos)).map(_.id),((i+2) to 6).map(uuid).toList)
    }
  }
  test("F9: repeated piece retained only at its better score/operand; known ordinal then id breaks ties") {
    val merged=ArchiveClauseMerge.sessions(List(candidate(1,11,0,0.2,Some(1),true),candidate(1,11,1,0.6,Some(1),true),
      candidate(1,12,0,0.4,None,false),candidate(1,14,0,0.4,Some(2),false),candidate(1,13,0,0.4,Some(2),false)),List(head(1,None,false))).head
    assertEquals(merged.pieces.map(p => (p.id,p.clause)),List(uuid(11)->1,uuid(13)->0,uuid(14)->0,uuid(12)->0))
    val clauses=ArchiveClauses.of(cards("copper OR zinc").parsed).get
    val chosen=clausePlaces(clauses,merged,Map((1,uuid(11))->bound(1,11,1),(0,uuid(13))->bound(1,13,2)))
    assertEquals(chosen.map(p => (p.operand,p.word.nonEmpty)),List("zinc"->true,"copper"->false))
    assertEquals(clausePlaces(clauses,ArchiveClauseMerge.sessions(Nil,List(head(2,None,true))).head,Map.empty),Nil)
  }
  test("cursor score codecs round-trip plain zero, negatives and near zero; cross-door and cross-route scores refuse in preflight") {
    val q=query("copper")
    def token(rule: ArchiveRanking,score: String)=q.copy(cursor=Some(ArchivePaging.relevanceCursor(q,"reader",rule,score,None,uuid(1))))
    for(value <- List(0d,-0.75,java.lang.Double.MIN_VALUE,1d/61)) {
      val pos=page(Surface.Cards,"reader",token(clauseRanking,ScoreCodec.decimal(pieceScore(value,uuid(1),uuid(2))))).cursor.get
      assertEquals(ScoreCodec.readBinary64(pos.relevanceScore.get),value)
    }
    assertEquals(intercept[DomainError](pieceScore(Double.NaN,uuid(1),uuid(2))).code,"projection")
    val list=q.copy(cursor=Some(listCursor(q,"reader",new Decimal("0.0163934426229508196700"),None,uuid(1))))
    assertEquals(ScoreCodec.readDecimal(page(Surface.Table,"reader",list).cursor.get.relevanceScore.get),new Decimal("0.01639344262295081967"))
    for((surface,bad) <- List(Surface.Cards->list,Surface.Table->token(clauseRanking,"0"),
      Surface.Cards->token(PostgresArchiveIndex.searchRanking,"0"),Surface.Table->token(PostgresArchiveIndex.ranking,"0")))
      assertEquals(intercept[DomainError](page(surface,"reader",bad)).code,"invalid")
    for((q,ranking) <- List(list->PostgresArchiveIndex.ranking,token(clauseRanking,"0")->PostgresArchiveIndex.searchRanking))
      assertEquals(intercept[DomainError](ArchivePaging.decode(q,"reader",true,ranking)).code,"invalid")
  }
  test("an oversized numeric column position on a semantic request is refused before embedding") {
    val q=query("mode:semantic copper").copy(preferRelevance=false)
    val bad=q.copy(cursor=Some(ArchivePaging.cursor(q,"a",Some("1e1000000"),uuid(1),1)))
    MemoryAdapter.store(Fixtures.config()) { store =>
      val parsed=ArchiveExpression.parse(bad.expression)
      val legacy=intercept[DomainError](store.archiveIndex.browse("a",bad,parsed,List(ArchiveVector("copper",List(1d,0d,0d)))))
      assertEquals(legacy.code,"invalid")
      var embedded=List.empty[String]
      def provider(text: String): Unit = embedded=embedded :+ text
      val refused=intercept[DomainError] {
        page(Surface.Table,"a",bad).embeddings.foreach(provider)
      }
      assertEquals((refused.getClass.getName,refused.code),(legacy.getClass.getName,legacy.code))
      assertEquals(embedded,Nil)
    }
  }
  test("a column cursor survives switching doors but a changed anchored key conflicts") {
    val q=query("copper").copy(sort=ArchiveSort.Project,preferRelevance=false)
    val cursor=ArchivePaging.cursor(q,"reader",Some("original"),uuid(1),2)
    val next=q.copy(cursor=Some(cursor))
    for(pos <- List(page(Surface.Cards,"reader",next).cursor.get,ArchivePaging.decode(next,"reader",false,PostgresArchiveIndex.ranking).get)) {
      val anchor=pos.anchor.get
      assertEquals((pos.id,anchor.revision),(uuid(1),2))
      assertEquals(RevisionSortAnchor.resolve(anchor,Some("original")),Some("original"))
      assertEquals(intercept[DomainError](RevisionSortAnchor.resolve(anchor,Some("changed"))).code,"conflict")
    }
  }
  test("fallback: first positive word at original UTF-8 bytes then nearest unshown positive semantic span with summary") {
    val p=table("copper zinc AND NOT lead").parsed; val word=bound(1,11,0); val meaning=bound(1,12,1)
    val chosen=listPlaces(p,List(1->meaning,0->word),List((0,0.0,word),(1,0.1,meaning),(0,0.2,meaning)))
    val w=places(chosen.head,PieceRead.Available(payload(word,"é zinc COPPER","summary",10)),2)
    val s=places(chosen(1),PieceRead.Available(payload(meaning,"gate","about the gate",20)),1)
    assertEquals(w++s,List(ArchiveSourceMatch(publication,Span("m",18,24),ArchiveMatchKind.Literal,"copper zinc",None),
      ArchiveSourceMatch(publication,Span("m",20,24),ArchiveMatchKind.Semantic,"copper zinc",Some("about the gate"))))
    assertEquals(listPlaces(p,List(1->meaning),List((1,0d,word))),Nil)
  }
  test("overlapping fallback windows: do not refill a retained semantic witness already shown by words") {
    val p=cards("copper OR zinc OR project:x")
    val w=bound(1,11,0); val z=bound(1,12,1)
    val refs=listPlaces(p.parsed,List(0->w),List((0,0.7,z),(1,0.2,w),(0,0.1,w)))
    val bodies=Map(w -> payload(w,"a copper latch","latch",0),z -> payload(z,"gate","gate",0))
    val evidence=refs.flatMap(place => places(place,PieceRead.Available(bodies(place.ref)),1))
    assertEquals(evidence,List(ArchiveSourceMatch(publication,Span("m",2,8),ArchiveMatchKind.Literal,"copper",None)))
  }
  test("a summary-only word shows the whole single span without a summary; semantic spans use only the remaining places") {
    val ref=bound(1,11,1); val chunk=payload(ref,"gate","copper latch",18)
    val w=listPlaces(table("mode:lexical copper").parsed,List(0->ref),Nil).head
    assertEquals(places(w,PieceRead.Available(chunk),1),List(ArchiveSourceMatch(publication,Span("m",18,22),ArchiveMatchKind.Literal,"copper",None)))
    val multi=chunk.copy(spans=List(Span("first",3,5),Span("second",0,4)))
    assertEquals(places(w.copy(word=None),PieceRead.Available(multi),1).map(_.span),List(Span("first",3,5)))
    assertEquals(intercept[DomainError](places(w,PieceRead.Available(multi),2)).code,"projection")
  }
  test("carried content binds serving view and logical slot, not historical ordinal or origin; mismatches fail whole") {
    val a=address(1,11,5); val proof=authority(a,None)
    val ref=bind(a,proof)
    assertEquals((ref.view,ref.address.slot,ref.tieOrdinal),(ContentView(2,Some(uuid(200))),5,None))
    for(bad <- List(proof.copy(address=a.copy(slot=4)),proof.copy(address=a.copy(id=uuid(12).toString)),
      proof.copy(address=a.copy(session=uuid(2))),proof.copy(address=a.copy(incarnation=Incarnation(6,true))),
      proof.copy(view=ContentView(1,Some(uuid(199)))),proof.copy(current=Some(pin.copy(id="replacement"))),
      proof.copy(receipt=Some(pin.copy(version=s"$generation.other"))),proof.copy(authorized=false)))
      assertEquals(intercept[DomainError](bind(a,bad)).code,"projection")
    val place=Place(ref,"copper",None)
    val serving=row(1).copy(matchedView=Some(publication))
    checkPlaces(serving,List(place))
    assertEquals(intercept[DomainError](checkPlaces(serving.copy(matchedView=Some(serving.head.view)),List(place))).code,"projection")
    val h=Address(ValueCorpus.Heads,uuid(1),"3",None,Incarnation(8,true),2,"2")
    val raw=Authority(h,ContentView(3,None),None,None,None,true)
    val onlyHead=bind(h,raw)
    assertEquals(onlyHead.view,ContentView(3,None))
    assertEquals(listPlaces(table("copper").parsed,List(0->onlyHead),Nil),Nil)
    assertEquals(intercept[DomainError](bind(h,raw.copy(view=ContentView(4,None)))).code,"projection")
    assertEquals(intercept[DomainError](places(Place(ref,"copper",None),PieceRead.Available(payload(ref,"gate","gate",0).copy(id=uuid(12))),1)).code,"projection")
  }
  test("retirement of the selected named view refuses evidence, distinct from a stale or misbound slot") {
    val a=address(1,11,5); val ref=bind(a,authority(a,None))
    val place=Place(ref,"copper",None)
    checkPlaces(row(1).copy(matchedView=Some(publication)),List(place))
    assertEquals(intercept[DomainError](places(place,PieceRead.Retired(ref),1)).code,"indexed-view-retired")
    val swapped=ref.copy(address=ref.address.copy(slot=4))
    assertEquals(intercept[DomainError](places(place,PieceRead.Retired(swapped),1)).code,"projection")
  }
  test("table and cards enforce different delivery limits; source charges accumulate and reach the caller") {
    val q=query("harbour")
    assertEquals(page(Surface.Table,"reader",q.copy(limit=100)).embeddings,List("harbour"))
    for((surface,limit) <- List(Surface.Table -> 0,Surface.Table -> 101,Surface.Cards -> 11))
      assertEquals(intercept[DomainError](page(surface,"reader",q.copy(limit=limit))).code,"invalid")
    val measured=List(400L,64000L,64000L,64000L,64000L)
    def admit(bytes: List[Long],callerLimit: Long): Long = {
      var used=0L
      val budget=ArchiveSearchPolicy.budget(ReadBudget.admitted(new ReadAdmission {
        def consume(n: Long): Unit = { used+=n; Check(used<=callerLimit,"read-budget","caller limit exceeded") }
      }))
      bytes.foreach(n => budget.admit(n)); used
    }
    assertEquals(admit(measured,measured.sum),256400L)
    assertEquals(intercept[DomainError](admit(measured,measured.sum-1)).code,"read-budget")
    assertEquals(intercept[DomainError](admit(measured :+ 64000L,Long.MaxValue)).code,"read-budget")
    val r=row(1)
    val answer=ArchiveSearchResult(ArchiveResult(List(r),1,None,ArchiveTextScope.ExactLexical,None,false),List(ArchiveSearchEvidence(r.head.id,Nil)))
    assertEquals(ArchiveSearchPolicy.result(answer),answer)
    val oversize=r.copy(tags=List.fill(32)("銅"*2048))
    assertEquals(intercept[DomainError](ArchiveSearchPolicy.result(answer.copy(page=answer.page.copy(rows=List(oversize))))).code,"read-budget")
  }
  test("a fresh indexing epoch vetoes even a built empty answer after an unrelated owner switches off then on") {
    val selectedEpoch=8L
    def deliver(freshEpoch: Long): List[ArchiveRow] = {
      val built=List.empty[ArchiveRow]
      val fresh=new AccessEpochs { def indexing(): Long=freshEpoch; def security(): Long=0L }
      fresh.requireIndexing(selectedEpoch); built
    }
    assertEquals(deliver(selectedEpoch),Nil)
    assertEquals(intercept[DomainError](deliver(selectedEpoch+2)).code,"unavailable")
  }
}
