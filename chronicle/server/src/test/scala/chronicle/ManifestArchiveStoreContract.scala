package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.FutureTask
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import ManifestArchiveInterfaces.*

private[chronicle] object ManifestArchiveStoreContract {
  /** All session, publication, ACL and preference writes go through the store used by the joined reader.
    * The probe is downstream of request construction; neither it nor the fixture evaluates a field or grants access. */
  trait Fixture {
    def store: ContractStore
    def restart(config: Config): Fixture
    def joined: Joined
    def installed(corpus: ValueCorpus,id: UUID): (Incarnation,ManifestPin)
    /** Install a new pin directly in the pieces namespace, with the original slot identities, without changing
      * Chronicle's receipt. Models a broken cross-store installation, NOT a mock receipt verifier. */
    def replaceInstallWithoutReceipt(id: UUID): Unit
    def observations: Vector[(RetrievalScope,ReadDeadline,Option[QualifyingIds])]
    def advanceReadClock(by: FiniteDuration): Unit
    def fetchedPieces: Vector[UUID]
  }
}

abstract class ManifestArchiveStoreContract extends munit.FunSuite {
  import ManifestArchiveStoreContract.Fixture as DoorFixture
  protected def withFixture(config: Config)(work: DoorFixture => Unit): Unit
  private def check(work: DoorFixture => Unit): Unit = withFixture(Fixtures.config())(work)
  private val empty=Facts(Vector.empty,Vector.empty)
  private val east=List(1d,0d,0d)
  private def query(text: String,limit: Int=10)=ArchiveQuery(text,ArchiveSort.Title,SortDirection.Asc,None,limit,false)
  private def use[A](f: DoorFixture,q: ArchiveQuery,surface: Surface=Surface.Table,reader: String="a",budget: ReadBudget=ReadBudget.unrestricted)(work: Snapshot => A): A =
    f.joined.joined(reader,ManifestArchiveRules.page(surface,reader,q),budget)(work)
  private def browse(f: DoorFixture,text: String): ArchiveResult=use(f,query(text))(_.fields.browse())
  private def ids(result: ArchiveResult): List[UUID]=result.rows.map(_.head.id)
  private def request(title: String,texts: String*): IngestRequest = {
    val base=PublicationFixtures.request(texts.toList.zipWithIndex.map((v,i) => PublicationFixtures.message(s"m$i",i,v)))
    base.copy(metadata=base.metadata.copy(title=title,tags=Nil,startedAt=None,endedAt=None))
  }
  private def next(r: IngestRequest,title: String): IngestRequest=r.copy(requestId=UUID.randomUUID(),expectedRevision=r.expectedRevision+1,metadata=r.metadata.copy(title=title))
  private def share(s: ContractStore,owner: String,reader: String): () => Unit = {
    val group=UUID.randomUUID(); val invitation=UUID.randomUUID()
    s.mutations.mutate(owner) { u => u.created(group,"Archive readers"); u.invited(invitation,group,reader) }
    s.mutations.mutate(reader)(_.accepted(invitation,group))
    () => s.mutations.mutate(owner)(_.removed(group,reader))
  }
  private def disable(s: ContractStore,id: String): Unit=s.accounts.write { u => assert(u.updated(id,u.taken(id).get,false)) }
  private def claim(s: ContractStore,owner: String)=s.archive.claim(Set(s.config.profile),ClaimScope.Owner(owner),300).get
  private case class Pub(id: UUID,view: ContentView,chunks: List[Chunk],life: Incarnation,pin: ManifestPin) {
    def addr(slot: Int)=Address(ValueCorpus.Publications,id,pin.version,Some(pin.id),life,slot,chunks(slot).id.toString)
    def cand(term: Int,slot: Int,d: Double,score: Double,matched: Boolean=false)=Candidate(term,RankedRef(id.toString,pin.version,Some(pin.id),slot,chunks(slot).id.toString,matched,if(matched) 1L else 0L,Some(d),score,1))
    def word(term: Int,slot: Int)=Word(term,ValueCorpus.Publications,id.toString,pin.version,Some(pin.id),MemberMatch(term,slot,chunks(slot).id.toString))
  }
  private def publish(f: DoorFixture,r: IngestRequest,owner: String="a",generated: List[String]=Nil): Pub = {
    val s=f.store; val receipt=s.archive.ingest(owner,r); val job=claim(s,owner); assertEquals(job.jobId,receipt.jobId)
    val pieces=r.messages.zipWithIndex.map { (m,i) => Chunk(UUID.randomUUID(),receipt.sessionId,m.text,"summary",generated,List(Span(m.id,0,m.text.getBytes(UTF_8).length)),0d) }
    assert(s.archive.publish(job,pieces.map(IndexedChunk(_,east))))
    val view=s.archive.session(owner,receipt.sessionId).view
    val (life,pin)=f.installed(ValueCorpus.Publications,receipt.sessionId)
    Pub(receipt.sessionId,view,pieces,life,pin)
  }
  private def head(id: UUID,index: Int,revision: Int=1)=Word(index,ValueCorpus.Heads,id.toString,revision.toString,None,MemberMatch(index,0,"0"))
  private def refused(code: String)(work: => Any): Unit=assertEquals(intercept[DomainError](work).code,code)
  private def budget(f: Long => Unit)=ReadBudget.admitted(new ReadAdmission { def consume(bytes: Long): Unit=f(bytes) })

  test("field pages use current authority, head metadata and consenting generated tags, never the index") { check { f =>
    val s=f.store; val base=request("old","body"); val published=publish(f,base.copy(metadata=base.metadata.copy(tags=List("old-tag"))),"b",List("t33","zz-generated"))
    val tags=List.tabulate(31)(i => f"t$i%02d")
    val updated=next(base,"b"); s.archive.ingest("b",updated.copy(metadata=updated.metadata.copy(tags=List("T00")++tags.reverse)))
    val a=s.archive.ingest("a",request("a","not published")).sessionId
    val other=s.archive.ingest("c",request("c","foreign")).sessionId
    val purged=s.archive.ingest("a",request("purged","gone")).sessionId; s.purge(purged)
    assertEquals(ids(browse(f,"")),List(a)); val revoke=share(s,"b","a")
    val q=query("",1); val first=use(f,q)(_.fields.browse()); assertEquals((ids(first),first.total),(List(a),2L))
    val tail=use(f,q.copy(cursor=Some(first.nextCursor.get)))(_.fields.browse()); assertEquals(ids(tail),List(published.id))
    assertEquals(tail.rows.head.tags,List("T00")++tags.take(31)); assertEquals(ids(browse(f,"tag:ZZ-generated AND tag:t33 AND NOT tag:old-tag")),List(published.id))
    s.chooseIndexing("b",false); val off=browse(f,"tag:t30").rows.head
    assertEquals((off.publishedView,off.head.indexedRevision,off.publishedFormat),(None,None,None)); assertEquals(browse(f,"tag:zz-generated").total,0L)
    assertEquals(ids(browse(f,"user:b")),List(published.id)); assertEquals(browse(f,"user:B").total,0L)
    revoke(); assertEquals(use(f,q.copy(cursor=first.nextCursor))(_.fields.browse()).total,1L)
    share(s,"c","a"); assert(ids(browse(f,"")).contains(other)); disable(s,"c"); assertEquals(ids(browse(f,"")),List(a))
    assertEquals(f.observations,Vector.empty)
  }}
  test("folded fields, exact root and source agent; nanosecond time prefers valid message then end then start") { check { f =>
    val s=f.store; val t="2026-03-01T00:00:00.000000001Z"; val u="2026-03-01T00:00:00.000000002Z"
    val base=request("main by title","first","second"); val meta=base.metadata.copy(project=Some("North"),gitBranch=Some("TrUnK"),model=Some("Copper"),producer="Desk",startedAt=Some(t),endedAt=Some(u))
    val r=base.copy(source=base.source.copy(discoveryRootId="yolo:Lab",subagentId=Some("child")),metadata=meta,messages=base.messages.zip(List("not-a-time",t)).map((m,v)=>m.copy(timestamp=Some(v))))
    val first=s.archive.ingest("a",r).sessionId
    val end=s.archive.ingest("a",request("end","end").copy(metadata=meta)).sessionId
    val start=s.archive.ingest("a",request("start","start").copy(metadata=meta.copy(endedAt=None))).sessionId
    s.archive.ingest("a",request("absent","absent").copy(metadata=meta.copy(endedAt=None,startedAt=None,project=None,model=None)))
    assertEquals(ids(browse(f,"agent:subagent format:pi producer:desk model:copper project:north branch:trunk yolo-profile:Lab")),List(first))
    assertEquals(browse(f,"yolo-profile:lab").total,0L); assertEquals(ids(browse(f,s"after:$t before:$u")).toSet,Set(start,first)); assertEquals(ids(browse(f,s"after:$u")),List(end))
    assertEquals(browse(f,"NOT (model:copper OR project:north)").total,1L)
    val active=claim(s,"a"); assertEquals(ids(browse(f,"status:running")),List(active.sessionId)); s.chooseIndexing("a",false); s.chooseIndexing("a",true)
    val queued=browse(f,"status:queued").rows.find(_.head.id==active.sessionId).get.headJob.get
    assertEquals((queued.state,queued.attempts,queued.totalWindows),(JobState.Queued,0,None))
    s.retarget("a","unregistered-profile"); assertEquals(browse(f,"status:unscheduled").total,4L)
  }}
  test("all column directions preserve UUID ties and absent-last across a one-row seek") { check { f =>
    val s=f.store
    def put(owner: String,key: String,count: Int,at: Option[String],fmt: SourceFormat,opt: Option[String]) = {
      val r=request(key,List.fill(count)("message")*); s.archive.ingest(owner,r.copy(source=r.source.copy(format=fmt),metadata=r.metadata.copy(project=opt,gitBranch=opt,model=opt,producer=key,tags=opt.toList,startedAt=at))).sessionId
    }
    val a=put("a","aaa",1,Some("2026-01-01T00:00:00Z"),SourceFormat.Codex,Some("A")); val b=put("b","bbb",2,Some("2026-01-02T00:00:00Z"),SourceFormat.Pi,Some("B"))
    val n=put("b","bbb",2,None,SourceFormat.Pi,None); share(s,"b","a"); assertEquals(claim(s,"a").sessionId,a)
    val tied=List(b,n).sortBy(_.toString)
    for(sort <- ArchiveSort.all; direction <- List(SortDirection.Asc,SortDirection.Desc)) {
      val asc=direction==SortDirection.Asc
      val expected=sort match {
        case ArchiveSort.Status => if(asc) tied:+a else a::tied
        case ArchiveSort.Tags | ArchiveSort.Model | ArchiveSort.Branch | ArchiveSort.Project | ArchiveSort.LastTimestamp => if(asc) List(a,b,n) else List(b,a,n)
        case _ => if(asc) a::tied else tied:+a
      }
      var token=Option.empty[String]
      expected.zipWithIndex.foreach { (id,i) => val q=query("",1).copy(sort=sort,direction=direction,cursor=token); val page=use(f,q)(_.fields.browse()); assertEquals((ids(page),page.total),(List(id),3L),s"$sort $direction"); token=page.nextCursor; assertEquals(token.nonEmpty,i<2) }
    }
  }}
  test("continuation resolves an authorized historical anchor; changed digest, missing revision and revoked anchor conflict") { check { f =>
    val s=f.store; val r=request("a","one"); val a=s.archive.ingest("b",r).sessionId; val b=s.archive.ingest("a",request("b","two")).sessionId; val revoke=share(s,"b","a")
    val q=query("",1); val token=use(f,q)(_.fields.browse()).nextCursor.get; val after=q.copy(cursor=Some(token))
    s.archive.ingest("b",next(r,"z")); assertEquals(ids(use(f,after)(_.fields.browse())),List(b))
    for((key,rev)<-List("wrong"->1,"a"->99)) refused("conflict")(use(f,q.copy(cursor=Some(ArchivePaging.cursor(q,"a",Some(key),a,rev))))(_.fields.browse()))
    revoke(); refused("conflict")(use(f,after)(_.fields.browse()))
  }}
  test("distinct per-window restrictions are replayable complete ids, including present-empty and more than a thousand") { check { f =>
    val s=f.store; val workers=java.util.concurrent.Executors.newFixedThreadPool(8)
    val all=try {
      import scala.jdk.CollectionConverters.*
      val writes=List.fill(1001)(request("bulk","bulk")).map[java.util.concurrent.Callable[String]](r =>
        () => s.archive.ingest("a",r).sessionId.toString)
      workers.invokeAll(writes.asJava).asScala.iterator.map(_.get()).toSet
    } finally workers.shutdownNow()
    val lone=s.archive.ingest("a",request("lone","lone").copy(metadata=Fixtures.snapshot().metadata.copy(project=Some("rare")))).sessionId
    val q=query("(project:project AND oak) OR (project:project AND elm) OR (project:rare AND ash) OR (project:none AND fir) OR yew").copy(preferRelevance=true)
    val p=ManifestArchiveRules.page(Surface.Cards,"a",q); val calls=ManifestArchiveRules.calls(p)
    val restricted=f.joined.joined("a",p,ReadBudget.unrestricted) { snap => ManifestArchiveRules.restrictions(calls)(snap.fields.qualifyingIds) }
    val got=calls.windows.map(w => w.text -> restricted.get(w.fields)).toMap
    assertEquals(got("oak").get.size,1001); assertEquals(got("oak").get.toSet,all); assertEquals(got("elm"),got("oak")); assertEquals(got("ash"),Some(Vector(lone.toString))); assertEquals(got("fir"),Some(Vector.empty)); assertEquals(got("yew"),None)
    assertEquals(f.observations,Vector.empty)
  }}
  test("list evaluates the full tree against readable heads, including negative-only and off heads, without re-search") { check { f =>
    val s=f.store; val p=publish(f,request("a","é Copper door")); val h=s.archive.ingest("a",request("b","not in the index")).sessionId
    val off=s.archive.ingest("b",request("c","copper brass")).sessionId; share(s,"b","a"); s.chooseIndexing("b",false)
    s.archive.ingest("c",request("hidden","absent")); val veto=s.archive.ingest("a",request("d","allow")).sessionId
    val facts=Facts(Vector(p.word(0,0),head(h,0),head(veto,1)),Vector.empty)
    val q=query("mode:lexical (copper OR user:b OR NOT copper) AND NOT brass")
    val selected=use(f,q)(_.fields.finishList(facts)); assertEquals((ids(selected.page),selected.page.total,selected.page.textScope),(List(p.id,h,off),3L,ArchiveTextScope.ExactLexical))
    assertEquals(selected.page.rows.map(_.matchedView),List(Some(p.view),Some(ContentView(1,None)),None)); assertEquals(selected.places.values.flatten.map(_.ref.address.id).toList,List(p.chunks.head.id.toString))
    val neg=use(f,query("mode:lexical NOT copper"))(_.fields.finishList(facts.copy(words=facts.words.take(2))))
    assertEquals(ids(neg.page).toSet,Set(off,veto)); assert(neg.places.values.forall(_.isEmpty)); assert(neg.page.rows.forall(_.matchedView.isEmpty))
    val exhausted=q.copy(cursor=Some(ArchivePaging.cursor(q,"a",Some("d"),veto,1))); val tail=use(f,exhausted)(_.fields.finishList(facts)); assertEquals((ids(tail.page),tail.page.total),(Nil,3L))
  }}
  test("list relevance scores one flat per positive term and tied session minima at ranks 1,1,3") { check { f =>
    val a=publish(f,request("first","p0","p1")); val b=publish(f,request("second","b")); val c=publish(f,request("third","c"))
    val facts=Facts(Vector(head(a.id,0),a.word(0,0)),Vector(a.cand(0,0,0.5,0.5),a.cand(0,1,0.125,0.875),b.cand(0,0,0.125,0.875),c.cand(0,0,0.25,0.75)))
    // One lower-scored field-only row makes the third score observable in a real continuation.
    val other=f.store.archive.ingest("a",request("other","copper" )).sessionId
    val q=query("copper OR user:a",1).copy(preferRelevance=true); var token=Option.empty[String]
    for((id,score)<-List(a.id->"0.03278688524590163934",b.id->"0.01639344262295081967",c.id->"0.01587301587301587302")) {
      val result=use(f,q.copy(cursor=token))(_.fields.finishList(facts)).page
      assertEquals((ids(result),result.total,result.textScope),(List(id),4L,ArchiveTextScope.BoundedCandidateSets)); token=result.nextCursor
      assertEquals(ManifestArchiveRules.page(Surface.Table,"a",q.copy(cursor=token)).cursor.flatMap(_.relevanceScore),Some(score))
    }; assertEquals(ids(use(f,q.copy(cursor=token))(_.fields.finishList(facts)).page),List(other))
  }}
  test("clauses qualify each metadata contribution, union piece-only sessions, merge duplicate witnesses at their best score and seek the flat tie") { check { f =>
    def source(name: String,project: String,day: Option[Int],texts: String*) = {
      val r=request(name,texts*); r.copy(metadata=r.metadata.copy(project=Some(project),startedAt=day.map(d=>f"2026-03-$d%02d"+"T00:00:00Z")))
    }
    val far=publish(f,source("far","north",Some(2),"far")); val near=publish(f,source("near","south",Some(1),"nearest")); val both=publish(f,source("both","south",None,"one","two","three"))
    def raw(p: String,d: Option[Int])=f.store.archive.ingest("a",source("metadata",p,d,"raw")).sessionId
    val top=raw("north",Some(3)); val tie=raw("south",Some(1)); val missing=raw("north",None); val wrong=raw("south",Some(4))
    val q=query("(project:north AND copper AND NOT lead) OR (project:south AND zinc) OR brass",1).copy(preferRelevance=true)
    val facts=Facts(Vector(head(wrong,0),head(top,0),head(far.id,0),head(tie,1),head(missing,0)),Vector(far.cand(0,0,1.9,1d/960),near.cand(1,0,0d,1d/61),
      both.cand(2,0,0.3,0.3),both.cand(1,0,0.2,0.6,true),both.cand(2,1,0.4,0.4),both.cand(1,2,0.5,0.2)))
    val ordered=List(both.id,top,far.id)++List(near.id,tie).sortBy(_.toString)++List(missing)
    var token=Option.empty[String]
    for(id<-ordered) {
      val selected=use(f,q.copy(cursor=token),Surface.Cards)(_.fields.finishClauses(facts)); val row=selected.page.rows.head
      assertEquals((ids(selected.page),selected.page.total,selected.page.textScope),(List(id),6L,ArchiveTextScope.BoundedCandidateSets)); assert(selected.places.keySet.subsetOf(Set(id)))
      val places=selected.places.getOrElse(id,Nil)
      if(id==both.id) assertEquals(places.map(p=>(p.ref.address.id,p.operand,p.word.nonEmpty)),List((both.chunks(0).id.toString,"zinc",true),(both.chunks(1).id.toString,"brass",false)))
      else if(id==near.id || id==far.id) { assertEquals(places.size,1); assertEquals(row.matchedView,Some(if(id==near.id) near.view else far.view)) }
      else { assertEquals(places,Nil); assertEquals(row.matchedView,Some(ContentView(1,None))) }
      token=selected.page.nextCursor
      token.foreach { value => assertEquals(ManifestArchiveRules.page(Surface.Cards,"a",q.copy(cursor=Some(value))).cursor.get.relevanceScore,Some(if(id==both.id) "0.6" else "0.01639344262295082")) }
    }; assertEquals(token,None)
  }}
  // The earlier-space restore/fill unit owes non-dense and absent historical tie ordinals; this product writer carries dense slots.
  test("a real incremental switch opens a carried slot in the serving revision, not the chunk's origin") {
    val base=Fixtures.config(); val cfg=base.copy(indexing=base.indexing.copy(incrementalPublication=true,metadataHorizonWindows=2))
    withFixture(cfg) { f =>
      val s=f.store; val n=ProblemPassages.maximumWindowFragments
      val r=PublicationFixtures.request(PublicationFixtures.steady(n*4+1)); val id=s.archive.ingest("a",r).sessionId
      def run(): Unit=assert(ModelFixtures.worker(s.archive,new PublicationFixtures.Scripted,new PublicationFixtures.Vectors,cfg,new WorkerLog().logger).once.unsafeRunSync()(using cats.effect.unsafe.implicits.global))
      run(); val origin=s.archive.session("a",id).view; val first=s.chunks("a",id,origin).chunks.head
      s.archive.ingest("a",PublicationFixtures.request(PublicationFixtures.steady(n*5+1),Some(r.source),1)); run()
      val serving=s.archive.session("a",id).view; assertNotEquals(serving.generationId,origin.generationId); assertEquals(serving.revision,2)
      val (life,pin)=f.installed(ValueCorpus.Publications,id); val selected=Address(ValueCorpus.Publications,id,pin.version,Some(pin.id),life,0,first.id.toString)
      use(f,query("mode:lexical finding"),Surface.Cards) { snap =>
        val bound=snap.hydration.bind(selected); assertEquals((bound.view,bound.tieOrdinal),(serving,Some(0)))
        snap.hydration.piece(bound) match { case PieceRead.Available(chunk) => assertEquals((chunk.id,chunk.text,chunk.spans),(first.id,"shared finding 0",first.spans)); case other => fail(s"unexpected $other") }
        refused("projection")(snap.hydration.piece(bound.copy(view=origin)))
      }
    }
  }
  test("binding and fetch reject substitutions in pin, source, namespace lifetime, view, slot and id; only an exact retired ref is retirement") { check { f =>
    val p=publish(f,request("head","é copper door","second")); val a=p.addr(0); val other=f.store.archive.ingest("b",request("foreign","other")).sessionId
    val q=query("mode:lexical copper")
    def read[A](work: Hydration => A)=use(f,q,Surface.Cards)(snap=>work(snap.hydration))
    val expected=Bound(a,p.view,Some(0))
    read { h =>
      assertEquals(h.bind(a),expected)
      for(bad<-List(a.copy(slot=1),a.copy(id=p.chunks(1).id.toString),a.copy(session=other),a.copy(incarnation=a.incarnation.copy(epoch=a.incarnation.epoch+1)),a.copy(publication=Some("wrong")),a.copy(version=a.version+"x"))) refused("projection")(h.bind(bad))
      refused("projection")(h.piece(expected.copy(tieOrdinal=None))); refused("projection")(h.piece(expected.copy(view=p.view.copy(revision=2))))
      val place=Place(expected,"copper",Some(ponygirls.retrieval.lexical.LexicalRule.compileTerm(Vector("copper"))))
      val value=h.piece(expected); assertEquals(value,PieceRead.Available(p.chunks.head)); assertEquals(ManifestArchiveRules.places(place,value,1).map(_.span),List(Span("m0",3,9)))
    }
    f.store.chooseIndexing("a",false); read(h=>refused("projection")(h.piece(expected))); f.store.chooseIndexing("a",true)
    f.store.retire(p.view.generationId.get)
    read { h => assertEquals(h.bind(a),expected); val retired=h.piece(expected); assertEquals(retired,PieceRead.Retired(expected)); refused("indexed-view-retired")(ManifestArchiveRules.places(Place(expected,"copper",None),retired,1)); refused("projection")(h.piece(expected.copy(address=a.copy(slot=1)))) }
  }}
  test("a current manifest install for the same generation and slot but without Chronicle's receipt is not authority") { check { f =>
    val p=publish(f,request("root","piece")); f.replaceInstallWithoutReceipt(p.id); val (life,pin)=f.installed(ValueCorpus.Publications,p.id)
    assertNotEquals(pin,p.pin); val a=p.addr(0).copy(version=pin.version,incarnation=life,publication=Some(pin.id))
    use(f,query("mode:lexical piece"))(snap=>refused("projection")(snap.hydration.bind(a)))
  }}
  test("members and rank share one reader and time; elapsed time comes out of a single deadline") { check { f =>
    val a=publish(f,request("copper","copper a")); val b=publish(f,request("copper","copper b"),"b")
    for((reader,id)<-List("a"->a.id,"b"->b.id)) {
      val p=ManifestArchiveRules.page(Surface.Table,reader,query("copper")); val plan=ManifestArchiveRules.calls(p); val before=f.observations.size
      f.joined.joined(reader,p,ReadBudget.unrestricted) { snap =>
        val pieces=plan.members.find(_.corpus==ValueCorpus.Publications).get
        assertEquals(snap.members(pieces,List.empty[String])((acc,ref)=>ref.source::acc),List(id.toString)); f.advanceReadClock(1.second)
        assertEquals(snap.windows.get.rank(plan.windows.head,None,east).refs.map(_.source),List(id.toString))
      }
      val observed=f.observations.drop(before); assertEquals(observed.map(_._1.admission),Vector.fill(2)(SourceAdmission.Reader(reader))); assertEquals(observed.map(_._1.now).distinct.size,1)
      (observed.head._2,observed.last._2) match { case (ReadDeadline.Within(x),ReadDeadline.Within(y)) => assert(x-y>=1.second && y>Duration.Zero); case _ => fail("unbounded statement") }
    }
    val q=query("copper"); val p=ManifestArchiveRules.page(Surface.Table,"a",q); val calls=ManifestArchiveRules.calls(p)
    def seen(): (Set[String],Set[String])=use(f,q) { snap =>
      val ws=snap.members(calls.members.find(_.corpus==ValueCorpus.Publications).get,Set.empty[String])((acc,r)=>acc+r.source)
      (ws,snap.windows.get.rank(calls.windows.head,None,east).refs.map(_.source).toSet)
    }
    val revoke=share(f.store,"b","a"); val pair=Set(a.id.toString,b.id.toString); assertEquals(seen(),(pair,pair))
    revoke(); val own=Set(a.id.toString); assertEquals(seen(),(own,own))
  }}
  test("semantic standing precedes contradicted empty clauses and ignores the filter's restriction") { check { f =>
    val s=f.store; publish(f,request("pending","body"),"b"); share(s,"b","a")
    val changed=EmbeddingSpaceCases.space(s.config,"archive-door-second-space")
    // Start retargets the head's job too, leaving its previous-space publication pending for the new deployment.
    val restarted=f.restart(changed); val live=restarted.store; live.archive.ingest("c",request("unknown","body")); val revoke=share(live,"c","a"); live.retarget("c","no-such-profile")
    val q=query("copper AND NOT copper AND project:absent").copy(preferRelevance=true)
    def attempt(reader: String)=use(restarted,q,Surface.Cards,reader)(_=>fail("callback ran without standing"))
    refused("unavailable")(attempt("a")); revoke(); refused("embedding-change")(attempt("a")); disable(live,"a"); refused("unauthorized")(attempt("a"))
  }}
  test("foreign-thread, nested and escaped operational reads never execute") { check { f =>
    val p=publish(f,request("copper","body")); val q=query("copper"); val page=ManifestArchiveRules.page(Surface.Table,"a",q); val calls=ManifestArchiveRules.calls(page)
    def operations(snap: Snapshot): List[() => Any] = {
      val h=snap.hydration; val fields=snap.fields; val windows=snap.windows.get
      List(()=>fields.finishList(empty),()=>h.bind(p.addr(0)),()=>windows.rank(calls.windows.head,None,east),()=>snap.members(calls.members.head,0)((n,_)=>n+1))
    }
    val outside=use(f,q) { snap =>
      val ops=operations(snap); val task=new FutureTask[Unit](()=>ops.foreach(op=>intercept[IllegalStateException](op())))
      val thread=new Thread(task); thread.start(); task.get(5,java.util.concurrent.TimeUnit.SECONDS)
      intercept[IllegalStateException](use(f,q)(_.fields.finishList(empty))); ops
    }; outside.foreach(op=>intercept[IllegalStateException](op()))
  }}
  test("caller admission runs after snapshot exit: publishing there cannot replace the row or its witness; changed consent vetoes an empty answer") { check { f =>
    val r=request("original","é copper first"); val old=publish(f,r); val q=query("mode:lexical copper"); var switched=false
    val caller=budget { _ => if(!switched) { switched=true; publish(f,next(r,"replacement")); () } }
    val (row,body)=use(f,q,Surface.Cards,"a",caller) { snap => val result=snap.fields.finishList(Facts(Vector(old.word(0,0)),Vector.empty)); val place=result.places(old.id).head; (result.page.rows.head,snap.hydration.piece(place.ref)) }
    assert(switched); assertEquals((row.head.metadata.title,row.matchedView,body),("original",Some(old.view),PieceRead.Available(old.chunks.head)))
    assertEquals(browse(f,"").rows.head.head.metadata.title,"replacement")
    val missing=query("project:absent"); var toggled=false
    val change=budget { _ => if(!toggled) { toggled=true; f.store.chooseIndexing("c",false); f.store.chooseIndexing("c",true) } }
    refused("unavailable")(use(f,missing,Surface.Cards,"a",change)(_.fields.browse())); assert(toggled)
    assertEquals(use(f,missing,Surface.Cards)(_.fields.browse()).total,0L)
  }}
  test("cards bill a shown generated tag once and a list continuation's resolved anchor even when it yields no rows") { check { f =>
    val r=request("key","payload"); val p=publish(f,r,generated=List("tag")); val q=query("project:project")
    def charge(query: ArchiveQuery): Long = { var n=0L; use(f,query,Surface.Cards,"a",budget(bytes=>n+=bytes))(_.fields.browse()); n }
    val before=charge(q); publish(f,next(r,"key"),generated=List("tag-longer")); assertEquals(charge(q)-before,7L)
    val wide="z"*3000; val other=f.store.archive.ingest("a",request(wide,"other")).sessionId; val none=query("project:absent")
    def seek(id: UUID,revision: Int,key: String)=charge(none.copy(cursor=Some(ArchivePaging.cursor(none,"a",Some(key),id,revision))))
    assert(seek(other,1,wide)>seek(p.id,2,"key"))
  }}
  test("table is uncharged; cards charge selected bodies only, exactly the measured sum or no answer") { check { f =>
    val top=publish(f,request("a","selected source")); val low=publish(f,request("z","large body "*100)); val q=query("copper",1).copy(preferRelevance=true)
    val facts=Facts(Vector.empty,Vector(top.cand(0,0,0.0,0.9),low.cand(0,0,0.8,0.1)))
    val table=use(f,q,Surface.Table,"a",budget(_=>fail("charged table")))(_.fields.finishList(facts)); assertEquals(ids(table.page),List(top.id))
    def cards(b: ReadBudget)=use(f,q,Surface.Cards,"a",b) { snap => val found=snap.fields.finishClauses(facts); val place=found.places(top.id).head; (found.page,snap.hydration.piece(place.ref)) }
    var sum=0L; val result=cards(budget(n=>sum+=n)); assert(sum>0); assertEquals(f.fetchedPieces,Vector(top.chunks.head.id))
    def limited(remaining: Long): ReadBudget={ var left=remaining; budget { n => Check(n<=left,"read-budget","case allowance"); left-=n } }
    assertEquals(cards(limited(sum)),result); refused("read-budget")(cards(limited(sum-1)))
    def cost(expr: String,surface: Surface,fs: Facts): Long = { var n=0L; use(f,q.copy(expression=expr,preferRelevance=expr=="copper"),surface,"a",budget(bytes=>n+=bytes)) { snap => if(surface==Surface.Cards && expr=="copper") snap.fields.finishClauses(fs) else snap.fields.finishList(fs) }; n }
    // The total/count metadata may be charged. Keep it unchanged and change ONLY the size of the non-returned row.
    val beforeClause=cost("copper",Surface.Cards,facts); val beforeList=cost("mode:lexical copper",Surface.Cards,Facts(Vector(head(top.id,0),head(low.id,0)),Vector.empty))
    val old=f.store.headSnapshot("a",low.id); f.store.archive.ingest("a",next(old,"z"*3000))
    assertEquals(cost("copper",Surface.Cards,facts),beforeClause); assert(cost("mode:lexical copper",Surface.Cards,Facts(Vector(head(top.id,0),head(low.id,0,2)),Vector.empty))>beforeList)
  }}
}
