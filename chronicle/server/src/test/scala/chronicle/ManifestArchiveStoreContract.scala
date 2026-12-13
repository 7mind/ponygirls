package chronicle

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.FutureTask
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import ManifestArchiveInterfaces.*

private[chronicle] object ManifestArchiveStoreContract {
  /** Wrap the read view the adapter actually received, downstream of dispatch. */
  final class RankProbe(afterRank: () => Unit) {
    private var calls=0
    def count: Int=calls
    def rank(reads: RetrievalReads,request: RankRequest,ids: Option[QualifyingIds],vector: List[Double]): Ranked =
      ManifestArchiveRanks.rank(new RetrievalReads {
        def rank(r: RankRequest,v: Option[List[Double]]): Ranked = {
          calls+=1; val result=reads.rank(r,v); afterRank(); result
        }
        def accepted(claim: WorkClaim,first: Int,size: Int): Option[List[List[Double]]]=reads.accepted(claim,first,size)
        def requireCurrent(claim: WorkClaim): Unit=reads.requireCurrent(claim)
        def search(q: RetrievalQuery,v: Option[List[Double]]): RetrievalPage=reads.search(q,v)
        def members[A](r: MembersRequest,initial: A)(append: (A,MemberRef) => A): A=reads.members(r,initial)(append)
        def visible(q: RetrievalQuery,id: String): Boolean=reads.visible(q,id)
        def visible(q: RetrievalQuery,hit: RetrievalHit): Boolean=reads.visible(q,hit)
        def outstanding(sources: Seq[SourceProjection]): Outstanding=reads.outstanding(sources)
        def values(q: ValuesQuery): List[ValueCount]=reads.values(q)
        def facets(q: FacetsQuery): List[FacetValueCount]=reads.facets(q)
      },request,ids,vector)
  }
  /** All session, publication, ACL and preference writes go through the store used by the joined reader.
    * The probe is downstream of request construction; neither it nor the fixture evaluates a field or grants access. */
  trait Fixture {
    def store: ContractStore
    def restart(config: Config): Fixture
    def joined: Joined
    def reader(settings: SearchDoor.SharedIndex): Joined
    def installed(corpus: ValueCorpus,id: UUID): (Incarnation,ManifestPin)
    /** Install a new pin directly in the pieces namespace, with the original slot identities, without changing
      * Chronicle's receipt. Models a broken cross-store installation, NOT a mock receipt verifier. */
    def replaceInstallWithoutReceipt(id: UUID): Unit
    def observations: Vector[(RetrievalScope,ReadDeadline,Option[QualifyingIds])]
    def libraryRanks: Int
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
  private def publish(f: DoorFixture,r: IngestRequest,owner: String="a",generated: List[String]=Nil,summary: Int => String=_ => "summary",
      vector: List[Double]=east): Pub = {
    val receipt=f.store.archive.ingest(owner,r)
    publishClaim(f,r,owner,receipt,generated,summary,vector)
  }
  private def publishClaim(f: DoorFixture,r: IngestRequest,owner: String,receipt: IngestReceipt,generated: List[String],
      summary: Int => String,vector: List[Double]): Pub = {
    val s=f.store; val job=claim(s,owner); assertEquals(job.jobId,receipt.jobId)
    val pieces=r.messages.zipWithIndex.map { (m,i) => Chunk(UUID.randomUUID(),receipt.sessionId,m.text,summary(i),generated,List(Span(m.id,0,m.text.getBytes(UTF_8).length)),0d) }
    assert(s.archive.publish(job,pieces.map(IndexedChunk(_,vector))))
    val view=s.archive.session(owner,receipt.sessionId).view
    val (life,pin)=f.installed(ValueCorpus.Publications,receipt.sessionId)
    Pub(receipt.sessionId,view,pieces,life,pin)
  }
  private def identity(ref: RankedRef)=(ref.source,ref.version,ref.publication,ref.ordinal,ref.chunkId)
  private def identity(pub: Pub,slot: Int): (String,String,Option[String],Int,String) =
    (pub.id.toString,pub.pin.version,Some(pub.pin.id),slot,pub.chunks(slot).id.toString)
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
  test("distinct per-window restrictions are replayable complete ids, including present-empty and more than a thousand") {
    val until=Deadline.now+munitTimeout.toNanos.nanos
    check { f =>
      val s=f.store; val workers=java.util.concurrent.Executors.newFixedThreadPool(8,Thread.ofPlatform().daemon(true).factory())
      val winningRequest=request("bulk winner","oak elm yew")
      val writes=List("c"->winningRequest)++List.fill(1000)("a"->request("bulk","bulk"))
      val receipts=try {
        import scala.jdk.CollectionConverters.*
        val tasks=writes.map[java.util.concurrent.Callable[IngestReceipt]]((owner,r) => () => s.archive.ingest(owner,r))
        workers.invokeAll(tasks.asJava,until.timeLeft.toNanos.max(0L),java.util.concurrent.TimeUnit.NANOSECONDS).asScala.toList.map(_.get())
      } finally workers.shutdownNow()
      val winner=publishClaim(f,winningRequest,"c",receipts.head,Nil,_ => "summary",east); share(s,"c","a")
      val winnerId=winner.id.toString
      val all=receipts.map(_.sessionId.toString).toSet
      s.archive.ingest("b",request("hidden","bulk"))
      val lone=s.archive.ingest("a",request("lone","lone").copy(metadata=Fixtures.snapshot().metadata.copy(project=Some("rare")))).sessionId
      val q=query("(project:project AND oak) OR (project:project AND elm) OR (project:rare AND ash) OR (project:none AND fir) OR yew").copy(preferRelevance=true)
      val p=ManifestArchiveRules.page(Surface.Cards,"a",q); val calls=ManifestArchiveRules.calls(p)
      val restricted=f.joined.joined("a",p,ReadBudget.unrestricted) { snap =>
        val ids=ManifestArchiveRules.restrictions(calls)(snap.fields.qualifyingIds)
        assertEquals(f.observations,Vector.empty)
        calls.windows.foreach { w =>
          // Put the only installed qualifier after the first thousand inputs, independent of UUID ordering.
          val ordered=ids.get(w.fields).map(values => values.filterNot(_==winnerId)++values.filter(_==winnerId))
          val before=f.libraryRanks
          val ranked=snap.windows.get.rank(w,ordered,east)
          assertEquals(f.libraryRanks-before,1,w.text)
          val found=Set("oak","elm","yew")(w.text)
          assertEquals(ranked.refs.map(identity),if(found) List(identity(winner,0)) else Nil, w.text)
          assertEquals((ranked.total,ranked.legRows),if(found) (1L,Some(1L)) else (0L,Some(0L)), w.text)
        }
        ids
      }
      val got=calls.windows.map(w => w.text -> restricted.get(w.fields)).toMap
      assertEquals(got("oak").get.size,1001); assertEquals(got("oak").get.toSet,all); assertEquals(got("elm"),got("oak")); assertEquals(got("ash"),Some(Vector(lone.toString))); assertEquals(got("fir"),Some(Vector.empty)); assertEquals(got("yew"),None)
      val expected=Map("oak"->Some(all),"elm"->Some(all),"ash"->Some(Set(lone.toString)),"fir"->Some(Set.empty[String]),"yew"->None)
      assertEquals(f.observations.map(_._3.map(_.toSet)),calls.windows.map(w=>expected(w.text)).toVector)
    }
  }
  test("disjoint clause fields cut before nearer outsiders and the winning pin, slot and page follow live admission") { check { f =>
    def source(project: String,texts: List[String]): IngestRequest = {
      val r=request(project,texts*); r.copy(metadata=r.metadata.copy(project=Some(project)))
    }
    val windowSize=SearchPolicy.candidatesPerLeg
    val x=publish(f,source("x",List.fill(windowSize+1)("near")),vector=List(1d,1d,0d))
    val y=publish(f,source("y",List("far")),"b",vector=List(0d,1d,0d))
    publish(f,source("y",List("hidden")),"c")
    val revoke=share(f.store,"b","a")
    val q=query("mode:semantic ((project:x AND near) OR (project:y AND far))").copy(preferRelevance=true)
    val page=ManifestArchiveRules.page(Surface.Cards,"a",q); val calls=ManifestArchiveRules.calls(page)
    def read(shared: Boolean): Unit = {
      val before=f.observations.size
      f.joined.joined("a",page,ReadBudget.unrestricted) { snap =>
        val restrictions=ManifestArchiveRules.restrictions(calls)(snap.fields.qualifyingIds)
        val facts=calls.windows.flatMap { w =>
          val libraryBefore=f.libraryRanks
          val ranked=snap.windows.get.rank(w,restrictions.get(w.fields),east)
          assertEquals(f.libraryRanks-libraryBefore,1,w.text)
          val near=w.text=="near"
          val expected=if(near) List(identity(x,0),identity(x,1)) else if(shared) List(identity(y,0)) else Nil
          assertEquals(ranked.refs.map(identity),expected)
          assertEquals((ranked.total,ranked.legRows),
            if(near) (1L,Some(windowSize.toLong)) else if(shared) (1L,Some(1L)) else (0L,Some(0L)))
          ranked.refs.map(Candidate(w.index,_))
        }
        val result=snap.fields.finishClauses(Facts(Vector.empty,facts.toVector))
        assertEquals(ids(result.page),if(shared) List(x.id,y.id) else List(x.id))
        if(shared) assertEquals(result.places(y.id).map(_.ref),List(Bound(y.addr(0),y.view,Some(0))))
      }
      assertEquals(f.observations.size-before,2)
    }
    read(true); revoke(); read(false)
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
  test("mixed list fields decide membership before the cut and lookahead, and totals precede the seek") { check { f =>
    def put(title: String,project: String,branch: String): UUID = {
      val r=request(title,"same evidence"); f.store.archive.ingest("a",r.copy(metadata=r.metadata.copy(project=Some(project),gitBranch=Some(branch)))).sessionId
    }
    val rejected=List("aa","ab","ac").map(put(_,"south","east"))
    val included=put("ba","north","east"); val negative=put("bb","south","west"); val last=put("bc","north","east")
    val vetoed=put("ad","south","west"); val change=put("ae","south","east")
    val facts=Facts((rejected++List(included,last,vetoed)).map(head(_,0)).toVector,Vector.empty)
    val q=query("mode:lexical ((project:north AND copper) OR (branch:west AND NOT copper))",1)
    var token=Option.empty[String]
    for((id,more)<-List(included->true,negative->true,last->false)) {
      val page=use(f,q.copy(cursor=token))(_.fields.finishList(facts)).page
      assertEquals((ids(page),page.total,page.nextCursor.nonEmpty),(List(id),3L,more)); token=page.nextCursor
    }
    val original=f.store.headSnapshot("a",change)
    f.store.archive.ingest("a",original.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=original.metadata.copy(gitBranch=Some("west"))))
    val changed=use(f,q)(_.fields.finishList(facts)).page
    assertEquals((ids(changed),changed.total,changed.rows.head.matchedView),(List(change),4L,None))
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
  test("list seek traverses equal final scores by descending timestamp, missing last and ascending UUID") { check { f =>
    def put(day: Option[Int]): UUID = { val r=request("catalogue","body")
      f.store.archive.ingest("a",r.copy(metadata=r.metadata.copy(startedAt=day.map(d=>f"2026-03-$d%02d"+"T00:00:00Z")))).sessionId }
    val missing=put(None); val tied=List(put(Some(2)),put(Some(2))).sortBy(_.toString)
    val maximumPairs=64
    val (oldest,newest)=Iterator.fill(maximumPairs)((put(Some(1)),put(Some(3))))
      .find((oldId,newId)=>newId.toString.compareTo(oldId.toString)>0)
      .getOrElse(fail("no newest/oldest UUID inversion in the fixture"))
    val ordered=List(newest)++tied++List(oldest,missing); val facts=Facts(ordered.reverse.map(head(_,0)).toVector,Vector.empty)
    val q=query("mode:lexical copper",1).copy(preferRelevance=true); var token=Option.empty[String]
    for(id<-ordered) {
      val page=use(f,q.copy(cursor=token))(_.fields.finishList(facts)).page
      assertEquals((ids(page),page.total,page.nextCursor.nonEmpty),(List(id),5L,id!=missing)); token=page.nextCursor
    }
  }}
  test("clauses qualify each metadata contribution, union piece-only sessions, merge duplicate witnesses at their best score and seek the flat tie") { check { f =>
    def source(name: String,project: String,day: Option[Int],texts: String*) = {
      val r=request(name,texts*); r.copy(metadata=r.metadata.copy(project=Some(project),startedAt=day.map(d=>f"2026-03-$d%02d"+"T00:00:00Z")))
    }
    val far=publish(f,source("far","north",Some(2),"far")); val near=publish(f,source("near","south",Some(1),"nearest")); val both=publish(f,source("both","south",None,"one","two","three"))
    val independent=publish(f,source("independent","south",Some(4),"piece only")); val tail=publish(f,source("tail","south",None,"last piece"))
    def raw(p: String,d: Option[Int])=f.store.archive.ingest("a",source("metadata",p,d,"raw")).sessionId
    val top=raw("north",Some(3)); val tie=raw("south",Some(1)); val missing=raw("north",None); val wrong=raw("south",Some(4))
    val q=query("(project:north AND copper AND NOT lead) OR (project:south AND zinc) OR brass",1).copy(preferRelevance=true)
    val facts=Facts(Vector(head(wrong,0),head(independent.id,0),head(top,0),head(far.id,0),head(tie,1),head(missing,0)),Vector(far.cand(0,0,1.9,1d/960),near.cand(1,0,0d,1d/61),
      both.cand(2,0,0.3,0.3),both.cand(1,0,0.2,0.6,true),both.cand(2,1,0.4,0.4),both.cand(1,2,0.5,0.2),independent.cand(1,0,1.8,0.005),tail.cand(1,0,1.9,0.001)))
    val ordered=List(both.id,top,far.id)++List(near.id,tie).sortBy(_.toString)++List(missing,independent.id,tail.id)
    var token=Option.empty[String]
    for(id<-ordered) {
      val selected=use(f,q.copy(cursor=token),Surface.Cards)(_.fields.finishClauses(facts)); val row=selected.page.rows.head
      assertEquals((ids(selected.page),selected.page.total,selected.page.textScope),(List(id),8L,ArchiveTextScope.BoundedCandidateSets)); assert(selected.places.keySet.subsetOf(Set(id)))
      val places=selected.places.getOrElse(id,Nil)
      if(id==both.id) assertEquals(places.map(p=>(p.ref.address.id,p.operand,p.word.nonEmpty)),List((both.chunks(0).id.toString,"zinc",true),(both.chunks(1).id.toString,"brass",false)))
      else if(id==near.id || id==far.id) { assertEquals(places.size,1); assertEquals(row.matchedView,Some(if(id==near.id) near.view else far.view)) }
      else if(id==independent.id || id==tail.id) {
        val pub=if(id==independent.id) independent else tail
        assertEquals((row.matchedView,places.map(p=>(p.ref.address.id,p.operand))),(Some(pub.view),List(pub.chunks.head.id.toString->"zinc")))
      } else { assertEquals(places,Nil); assertEquals(row.matchedView,Some(ContentView(1,None))) }
      token=selected.page.nextCursor
      token.foreach { value => assertEquals(ManifestArchiveRules.page(Surface.Cards,"a",q.copy(cursor=Some(value))).cursor.get.relevanceScore,Some(if(id==both.id) "0.6" else if(id==independent.id) "0.005" else "0.01639344262295082")) }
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
  test("returned clause pieces are ordered across clauses and deduplicated after binding") { check { f =>
    val p=publish(f,request("head","copper","copper","zinc"))
    val sameScore=0.1
    val facts=Facts(Vector.empty,Vector(p.cand(1,0,0.2,sameScore),p.cand(1,2,0.2,0.2),
      p.cand(0,1,0.2,sameScore),p.cand(0,0,0.2,sameScore),p.cand(0,0,0.2,sameScore)))
    use(f,query("copper OR zinc").copy(preferRelevance=true),Surface.Cards) { snap =>
      val places=snap.fields.finishClauses(facts).places(p.id)
      assertEquals(places.map(x => (x.operand,x.ref.address)),List("zinc"->p.addr(2),"copper"->p.addr(0)))
      assertEquals(places.map(x=>snap.hydration.piece(x.ref)),List(PieceRead.Available(p.chunks(2)),PieceRead.Available(p.chunks.head)))
    }
  }}
  test("a contradictory losing address refuses the entire returned list or clause selection") { check { f =>
    val p=publish(f,request("head","first","second","third"))
    val good=p.cand(0,2,0.3,0.1)
    val bad=good.copy(ref=good.ref.copy(chunkId=p.chunks.head.id.toString))
    val facts=Facts(Vector.empty,Vector(p.cand(0,0,0.1,0.3),p.cand(0,1,0.2,0.2),good,bad))
    for(surface<-List(Surface.Table,Surface.Cards)) {
      val before=f.fetchedPieces
      use(f,query("copper").copy(preferRelevance=surface==Surface.Cards),surface) { snap =>
        refused("projection")(if(surface==Surface.Table) snap.fields.finishList(facts) else snap.fields.finishClauses(facts))
      }
      assertEquals(f.fetchedPieces,before)
    }
  }}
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
  test("revoking a real membership denies both binding and payload for an otherwise valid current pin") { check { f =>
    val pub=publish(f,request("private","é copper latch"),"b"); val a=pub.addr(0); val q=query("mode:lexical copper")
    val revoke=share(f.store,"b","a")
    val bound=use(f,q,Surface.Cards) { snap =>
      val ref=snap.hydration.bind(a); assertEquals(snap.hydration.piece(ref),PieceRead.Available(pub.chunks.head)); ref
    }
    revoke(); val fetched=f.fetchedPieces
    refused("projection")(use(f,q,Surface.Cards)(_.hydration.bind(a)))
    refused("projection")(use(f,q,Surface.Cards)(_.hydration.piece(bound)))
    assertEquals(f.fetchedPieces,fetched)
    use(f,q,Surface.Cards,"b") { snap => assertEquals(snap.hydration.bind(a),bound); assertEquals(snap.hydration.piece(bound),PieceRead.Available(pub.chunks.head)) }
  }}
  test("a current manifest install for the same generation and slot but without Chronicle's receipt is not authority") { check { f =>
    val p=publish(f,request("root","piece")); f.replaceInstallWithoutReceipt(p.id); val (life,pin)=f.installed(ValueCorpus.Publications,p.id)
    assertNotEquals(pin,p.pin); val a=p.addr(0).copy(version=pin.version,incarnation=life,publication=Some(pin.id))
    use(f,query("mode:lexical piece"))(snap=>refused("projection")(snap.hydration.bind(a)))
  }}
  test("members and rank share one reader and time; elapsed time comes out of a single deadline") { check { f =>
    val a=publish(f,request("first","copper a")); val b=publish(f,request("second","copper b"),"b")
    val ah=f.store.archive.ingest("a",request("copper title a","no piece")).sessionId
    val bh=f.store.archive.ingest("b",request("copper title b","no piece")).sessionId
    for((reader,id,title)<-List(("a",a.id,ah),("b",b.id,bh))) {
      val p=ManifestArchiveRules.page(Surface.Table,reader,query("copper")); val plan=ManifestArchiveRules.calls(p); val before=f.observations.size
      f.joined.joined(reader,p,ReadBudget.unrestricted) { snap =>
        val heads=plan.members.find(_.corpus==ValueCorpus.Heads).get
        assertEquals(snap.members(heads,List.empty[String])((acc,ref)=>ref.source::acc),List(title.toString))
        val pieces=plan.members.find(_.corpus==ValueCorpus.Publications).get
        assertEquals(snap.members(pieces,List.empty[String])((acc,ref)=>ref.source::acc),List(id.toString)); f.advanceReadClock(1.second)
        assertEquals(snap.windows.get.rank(plan.windows.head,None,east).refs.map(_.source),List(id.toString))
      }
      val observed=f.observations.drop(before); assertEquals(observed.map(_._1.admission),Vector.fill(3)(SourceAdmission.Reader(reader))); assertEquals(observed.map(_._1.now).distinct.size,1)
      (observed.head._2,observed.last._2) match { case (ReadDeadline.Within(x),ReadDeadline.Within(y)) => assert(x-y>=1.second && y>Duration.Zero); case _ => fail("unbounded statement") }
    }
    val q=query("copper"); val p=ManifestArchiveRules.page(Surface.Table,"a",q); val calls=ManifestArchiveRules.calls(p)
    def seen(reader: String): (Set[String],Set[String],Set[String])=use(f,q,reader=reader) { snap =>
      val ws=snap.members(calls.members.find(_.corpus==ValueCorpus.Publications).get,Set.empty[String])((acc,r)=>acc+r.source)
      val hs=snap.members(calls.members.find(_.corpus==ValueCorpus.Heads).get,Set.empty[String])((acc,r)=>acc+r.source)
      (hs,ws,snap.windows.get.rank(calls.windows.head,None,east).refs.map(_.source).toSet)
    }
    val revoke=share(f.store,"b","a"); val pair=Set(a.id.toString,b.id.toString)
    for(reader<-List("a","b")) assertEquals(seen(reader),(Set(ah.toString,bh.toString),pair,pair))
    revoke()
    for((reader,id,title)<-List(("a",a.id,ah),("b",b.id,bh))) assertEquals(seen(reader),(Set(title.toString),Set(id.toString),Set(id.toString)))
  }}
  test("a shared configured page allowance is spent once, even across consecutive cuts") { check { f =>
    val pub=publish(f,request("source","body"))
    val within=3.seconds
    val joined=f.reader(SearchDoor.SharedIndex(within,SearchDoor.Scan.Exact))
    val page=ManifestArchiveRules.page(Surface.Table,"a",query("mode:semantic (copper OR zinc)"))
    val cuts=ManifestArchiveRules.calls(page).windows
    val before=f.observations.size
    refused("deadline") { joined.joined("a",page,ReadBudget.unrestricted) { snap =>
      val windows=snap.windows.get
      assertEquals(windows.rank(cuts.head,None,east).refs.map(identity),List(identity(pub,0)))
      f.advanceReadClock(1.second)
      assertEquals(windows.rank(cuts.last,None,east).refs.map(identity),List(identity(pub,0)))
      f.advanceReadClock(within)
      windows.rank(cuts.head,None,east)
    }}
    val calls=f.observations.drop(before)
    assertEquals(calls.size,2)
    (calls.head._2,calls.last._2) match {
      case (ReadDeadline.Within(first),ReadDeadline.Within(second)) =>
        assert(first<=within && second>Duration.Zero && first-second>=1.second)
      case _ => fail("unbounded cut")
    }
  }}
  test("caller admission spends the same page deadline after leaving the snapshot") { check { f =>
    val pub=publish(f,request("source","body"))
    val joined=f.reader(SearchDoor.SharedIndex(3.seconds,SearchDoor.Scan.Exact))
    val page=ManifestArchiveRules.page(Surface.Cards,"a",query("mode:semantic copper").copy(preferRelevance=true))
    var escaped=Option.empty[() => Fields]
    var admitted=false
    val caller=budget { _ =>
      intercept[IllegalStateException](escaped.get.apply())
      admitted=true
      f.advanceReadClock(4.seconds)
    }
    refused("deadline") { joined.joined("a",page,caller) { snap =>
      escaped=Some(() => snap.fields)
      val rank=snap.windows.get.rank(ManifestArchiveRules.calls(page).windows.head,None,east)
      assertEquals(rank.refs.map(identity),List(identity(pub,0)))
      rank
    }}
    assert(admitted)
  }}
  test("semantic standing precedes contradicted empty clauses and ignores the filter's restriction") { check { f =>
    val s=f.store; publish(f,request("pending","body"),"b"); share(s,"b","a")
    val changed=EmbeddingSpaceCases.space(s.config,"archive-door-second-space")
    // Start retargets the head's job too, leaving its previous-space publication pending for the new deployment.
    val restarted=f.restart(changed); val live=restarted.store; live.archive.ingest("c",request("unknown","body")); val revoke=share(live,"c","a"); live.retarget("c","no-such-profile")
    val q=query("copper AND NOT copper AND project:absent").copy(preferRelevance=true)
    def attempt(reader: String)=use(restarted,q,Surface.Cards,reader)(_=>fail("callback ran without standing"))
    val emptyPage=ManifestArchiveRules.page(Surface.Cards,"a",query("project:absent AND copper").copy(preferRelevance=true))
    def emptyCut()=restarted.joined.joined("a",emptyPage,ReadBudget.unrestricted) { snap =>
      snap.windows.get.rank(ManifestArchiveRules.calls(emptyPage).windows.head,Some(Vector.empty),east)
    }
    refused("unavailable")(attempt("a")); refused("unavailable")(emptyCut()); revoke()
    refused("embedding-change")(attempt("a")); refused("embedding-change")(emptyCut()); disable(live,"a")
    refused("unauthorized")(attempt("a")); refused("unauthorized")(emptyCut())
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
  test("opting out in caller admission vetoes a nonempty page after its named witness has been read") { check { f =>
    val p=publish(f,request("document","copper before opt-out")); val q=query("mode:lexical copper")
    var optedOut=false; val caller=budget { _ => if(!optedOut) { optedOut=true; f.store.chooseIndexing("a",false) } }
    refused("unavailable") { use(f,q,Surface.Cards,"a",caller) { snap =>
      val selected=snap.fields.finishList(Facts(Vector(p.word(0,0)),Vector.empty)); assertEquals(ids(selected.page),List(p.id))
      val ref=selected.places(p.id).head.ref; assertEquals(snap.hydration.piece(ref),PieceRead.Available(p.chunks.head)); selected.page
    }}
    assert(optedOut); assertEquals(f.fetchedPieces,Vector(p.chunks.head.id))
    assertEquals(browse(f,"").rows.head.publishedView,None)
  }}
  test("cards bill a shown generated tag once and a list continuation's resolved anchor even when it yields no rows") { check { f =>
    val r=request("key","payload"); val p=publish(f,r,generated=List("tag")); val q=query("project:project")
    def charge(query: ArchiveQuery): Long = { var n=0L; use(f,query,Surface.Cards,"a",budget(bytes=>n+=bytes))(_.fields.browse()); n }
    val before=charge(q); publish(f,next(r,"key"),generated=List("tag-longer")); assertEquals(charge(q)-before,7L)
    val wide="z"*3000; val other=f.store.archive.ingest("a",request(wide,"other")).sessionId; val none=query("project:absent")
    def seek(id: UUID,revision: Int,key: String)=charge(none.copy(cursor=Some(ArchivePaging.cursor(none,"a",Some(key),id,revision))))
    assert(seek(other,1,wide)>seek(p.id,2,"key"))
  }}
  test("whole selected pieces have their own measured bytes and the internal cap refuses a witness before fetch") { check { f =>
    // Same view, same widths of ids and span offsets. Only two fields change their measured JSON size:
    // ordinary ASCII costs one byte; U+0001 costs six. The row and view overhead may differ between stores.
    val light="oak "*250; val heavy="\u0001"*2000; val brief="short"; val detailed="detail "*12
    val delta=6L*heavy.length-light.length+detailed.length-brief.length
    val pubs=List.fill(10)(publish(f,request("title "*1000,light,light,heavy,heavy),summary=i=>if(i<2) brief else detailed)).sortBy(_.id.toString)
    val q=query("mode:semantic copper",10).copy(preferRelevance=true)
    def selected(firstHeavy: Int,lastHeavy: Boolean)=pubs.zipWithIndex.flatMap { (p,i) =>
      List(0,1).map { j =>
        val index=2*i+j; val slot=if(index<firstHeavy || (lastHeavy && index==19)) j+2 else j
        val c=p.cand(0,slot,j.toDouble,if(j==0) 0.9 else 0.8)
        (c.copy(ref=c.ref.copy(placeInSource=j+1)),p.chunks(slot))
      }
    }
    def readPage(chosen: List[(Candidate,Chunk)],caller: ReadBudget)(open: UUID => Unit): Unit=use(f,q,Surface.Cards,"a",caller) { snap =>
      val result=snap.fields.finishClauses(Facts(Vector.empty,chosen.map(_._1).toVector))
      val refs=result.page.rows.flatMap(row=>result.places(row.head.id).map(_.ref))
      assertEquals(refs.map(_.address.id),chosen.map(_._2.id.toString))
      refs.zip(chosen).foreach { case (ref,(_,chunk)) => open(chunk.id); assertEquals(snap.hydration.piece(ref),PieceRead.Available(chunk)) }
    }
    def measured(n: Int): Long={ var bytes=0L; readPage(selected(n,false),budget(b=>bytes+=b))(_=>()); bytes }
    val baseline=measured(0); assertEquals(measured(1)-baseline,delta)
    // Keep nineteen witnesses identical. The last one's small version fits, including its view charge;
    // its large version crosses the cap. No caller budget can be the source of this refusal.
    val n=((ArchiveSearchPolicy.maximumSourceBytes-baseline)/delta).toInt
    assert(n>=0 && n<20); assertEquals(measured(n),baseline+n*delta)
    val cross=selected(n,true); val before=f.fetchedPieces.size; var attempted=Option.empty[UUID]
    refused("read-budget")(readPage(cross,ReadBudget.unrestricted)(id=>attempted=Some(id)))
    assertEquals(attempted,Some(cross.last._2.id)); assertEquals(f.fetchedPieces.drop(before),cross.init.map(_._2.id).toVector)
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
