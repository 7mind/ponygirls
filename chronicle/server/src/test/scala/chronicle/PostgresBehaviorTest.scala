package chronicle
import chronicle.api.*
import java.util.UUID
import cats.effect.IO
import cats.effect.unsafe.implicits.global
class PostgresBehaviorTest extends munit.FunSuite {
  def database(f: (Config,Database,PostgresArchive,Auth) => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    val c=Fixtures.config(); val db=new Database(c,IndexProfileCatalog.current(c)); db.initialize()
    db.transaction(x => { Sql.exec(x,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups,ch_invites,ch_members,ch_tokens,ch_sessions,ch_mutations CASCADE"); Sql.exec(x,"UPDATE ch_owner_targets SET profile=?,epoch=0",c.profile) })
    try f(c,db,new PostgresArchive(db,c),new Auth(db,c)) finally db.close()
  }
  def browser(auth: Auth,login: String): Identity = { val (_,cookie)=Fixtures.signIn(auth,LoginRequest(login,"synthetic")); auth.browser(cookie) }
  def mutation(auth: Auth,i: Identity,op: Operation): Result = auth.mutate(i,ClientEnvelope(UUID.randomUUID(),op))
  def entity(r: Result): UUID = r.asInstanceOf[Result.Mutation].receipt.entityId.get
  def annotatedTags(c: Config,a: PostgresArchive): IngestReceipt = {
    val r=Fixtures.snapshot(); val messages=(0 until 3).map(index => Message(s"m$index",None,"user",s"synthetic source $index",None,index)).toList
    val raw=messages.map(message => io.circe.Json.obj("id"->io.circe.Json.fromString(message.id),"text"->io.circe.Json.fromString(message.text)).noSpaces+"\n").mkString
    val request=r.copy(metadata=r.metadata.copy(tags=Nil),messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val out=a.ingest("a",request); val claim=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    val chunks=Fragments.split(request.messages).zipWithIndex.map { (chunk,index) => IndexedChunk(chunk.copy(sessionId=out.sessionId,tags=List(if(index<2) "debugging" else "review")),List(1.0,0.0,0.0)) }
    assert(a.publish(claim,chunks))
    out
  }
  test("BG-GoodCommunication regression: one problem preserves lexical words in exact original source pieces across message boundaries") { database { (c,db,a,auth) =>
    val original=Fixtures.snapshot()
    val raw="""{"id":"alpha","text":"alpha"}
{"id":"beta","text":"beta"}
"""
    val request=original.copy(messages=List(Message("alpha",None,"user","alpha",None,0),Message("beta",Some("alpha"),"assistant","beta",None,1)),files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val out=a.ingest("a",request); val claim=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    val fragments=Fragments.split(request.messages).map(_.copy(sessionId=out.sessionId))
    assert(a.publishProblems(claim,ProblemPublicationFixtures.oneProblem(claim)))
    val embedder=new Embedder { def query(owner: String,text: String)=IO.pure(List(1.0,0.0,0.0)); def documents(owner: String,text: List[String])=IO.pure(text.map(_ => List(1.0,0.0,0.0))) }
    val app=new Application(a,a,new PostgresSearch(db,a,c),embedder,auth,db,new CollectorProgress(new PostgresCollectorProgressStore(db),java.time.Clock.systemUTC()),new PostgresArchiveIndex(db,a,c),new PostgresActivity(db,java.time.Clock.systemUTC()),new PostgresExpressionHintIndex(db,a,java.time.Clock.systemUTC()),ModelFixtures.usage(c)); val owner=browser(auth,"a")
    List("alpha","beta").foreach { word =>
      val result=app.operation(owner,ClientEnvelope(UUID.randomUUID(),Operation.Search(SearchQuery(word,SearchMode.Lexical,SearchFilter(None,None,None,None,Nil),20,0)))).unsafeRunSync().asInstanceOf[Result.Search].result
      assertEquals(result.total,1,s"original word $word remains searchable")
      assertEquals(result.hits.head.chunks.head.text,word)
      assertEquals(result.hits.head.chunks.head.spans,fragments.find(_.text==word).get.spans)
    }
  }}
  private def job(a: PostgresArchive,id: UUID): (JobState,Option[String]) = a.statuses("a",0,100).jobs.find(_.id==id).map(job => (job.state,job.error)).get
  private def revise(a: PostgresArchive,request: IngestRequest,head: Int): IngestReceipt = a.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=head))
  test("BG-GoodCommunication regression: resumed heads terminalize superseded Queued jobs") { database { (c,db,a,auth) =>
    val request=Fixtures.snapshot(); val old=a.ingest("a",request)
    revise(a,request,1)
    val current=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assertEquals(current.revision,2); assert(a.publish(current,Nil))
    assertEquals(a.claim(Set(c.profile),ClaimScope.AllOwners,300),None)
    assertEquals(job(a,old.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    assertEquals(job(a,current.jobId),(JobState.Complete,None))
  }}
  test("BG-GoodCommunication regression: a Running job with a valid lease survives newer heads and publishes its revision; the head job waits for it") { database { (c,db,a,auth) =>
    val request=Fixtures.snapshot(); val first=a.ingest("a",request)
    val running=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    val second=revise(a,request,1); val third=revise(a,request,2)
    assertEquals(job(a,second.jobId),(JobState.Failed,Some(Jobs.supersededRevision)),"the next ingest supersedes a queued head job")
    assertEquals(a.claim(Set(c.profile),ClaimScope.AllOwners,300),None,"the head job waits while a job of its source is Running")
    val key=IndexCheckpoints.key(running,IndexingStage.Annotation,0,0,ProblemPassages.identity,io.circe.Json.fromString("window"))
    assert(a.renew(running,300)); assert(a.progress(running,1,1))
    a.checkpoint(running,key,io.circe.Json.fromString("accepted")); assertEquals(a.checkpoint(running,key),Some(io.circe.Json.fromString("accepted")))
    assert(a.publish(running,Nil))
    assertEquals(job(a,first.jobId),(JobState.Complete,None)); assertEquals(a.session("a",first.sessionId).indexedRevision,Some(1))
    val head=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assertEquals(head.jobId,third.jobId)
    assert(a.publish(head,Nil)); assertEquals(a.session("a",first.sessionId).indexedRevision,Some(3))
  }}
  test("BG-GoodCommunication regression: a revision switch supersedes only unfinished older jobs; Failed ones keep their verdict, fence and row version") { database { (c,db,a,auth) =>
    val request=Fixtures.snapshot(); val budget=a.ingest("a",request)
    a.fail(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,IndexingBudget.exceededCode,IndexingStage.Embedding)
    val worker=revise(a,request,1)
    a.fail(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,AnnotationAttempts.exhaustedCode,IndexingStage.Annotation)
    val queued=revise(a,request,2)
    def terminal: List[List[String]] = db.transaction(x => Sql.rows(x,"SELECT state,error,failure_stage,fence,xmin FROM ch_jobs WHERE id IN(?,?) ORDER BY revision",budget.jobId,worker.jobId)(r => (1 to 5).map(r.getString).toList))
    val before=terminal
    assertEquals(before.map(_.take(3)),List(List("Failed",IndexingBudget.exceededCode,"Embedding"),List("Failed",AnnotationAttempts.exhaustedCode,"Annotation")))
    revise(a,request,3)
    assertEquals(terminal,before,"the switch writes no terminal row")
    assertEquals(job(a,queued.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
  }}
  test("BG-GoodCommunication regression: a retryable failure or a large-job deferral of a job of an older revision ends it superseded, never queued") { database { (c,db,a,auth) =>
    val request=Fixtures.snapshot(); val first=a.ingest("a",request)
    val failing=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    revise(a,request,1); assert(a.renew(failing,300)); a.fail(failing,"model-http")
    assertEquals(job(a,first.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    val deferred=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; assertEquals(deferred.revision,2)
    val third=revise(a,request,2); assert(a.renew(deferred,300)); assert(!a.defer(deferred,LargeJobs.windows+1))
    assertEquals(job(a,deferred.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    assertEquals(a.claim(Set(c.profile),ClaimScope.AllOwners,300).map(_.jobId),Some(third.jobId))
  }}
  test("BG-GoodCommunication regression: a publication never replaces the published generation of a newer revision") { database { (c,db,a,auth) =>
    val request=Fixtures.snapshot(); val first=a.ingest("a",request)
    val older=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    revise(a,request,1)
    // Overlapping claims of one source, which the claims exclude, reach the publication's own check.
    def state(value: String): Unit = { db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET state=? WHERE id=?",value,older.jobId)); () }
    state("Complete"); val newer=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get; state("Running")
    assert(a.publish(newer,Nil)); val published=a.session("a",first.sessionId).view; assertEquals(published.revision,2)
    assert(!a.publish(older,Nil))
    assertEquals(a.session("a",first.sessionId).view,published)
    assertEquals(job(a,older.jobId),(JobState.Failed,Some(Jobs.supersededRevision)))
    // Its generation stays staged, which no reader reaches, until the maintenance pass deletes it (its job ended).
    assertEquals(db.transaction(x => Sql.rows(x,"SELECT EXISTS(SELECT 1 FROM ch_staged_generations st WHERE st.generation=g.id) FROM ch_generations g WHERE session_id=? AND revision=1",first.sessionId)(_.getBoolean(1))),List(true))
  }}
  test("BG-GoodCommunication regression: retry rejects obsolete revisions rather than acknowledging ineligible work") { database { (c,db,a,auth) =>
    val request=Fixtures.snapshot(); val old=a.ingest("a",request)
    a.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1))
    val owner=browser(auth,"a")
    assertEquals(intercept[DomainError](a.retry("a",old.jobId)).code,"conflict")
    assertEquals(intercept[DomainError](mutation(auth,owner,Operation.RetryJob(old.jobId))).code,"conflict")
    assertEquals(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get.revision,2)
  }}
  test("BG-GoodCommunication regression: startup reconciles pre-existing obsolete unfinished jobs without rewriting terminal verdicts or deleting published history") { database { (c,db,a,auth) =>
    val request=Fixtures.snapshot(); val first=a.ingest("a",request)
    assert(a.publish(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,Nil))
    val published=a.session("a",first.sessionId).view
    val second=revise(a,request,1); val third=revise(a,request,2)
    a.fail(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,IndexingBudget.exceededCode,IndexingStage.Embedding)
    revise(a,request,3)
    val verdict=a.statuses("a",0,100).jobs.find(_.id==third.jobId).get
    assertEquals((verdict.state,verdict.error,verdict.failureStage),(JobState.Failed,Some(IndexingBudget.exceededCode),Some(IndexingFailureStage.Embedding)))
    db.transaction(x => Sql.exec(x,"UPDATE ch_jobs SET state='Running',error='model-timeout',failure_stage='Embedding',lease_until=now()+interval '300 seconds' WHERE id=?",second.jobId))
    db.initialize()
    val jobs=a.statuses("a",0,100).jobs
    assertEquals(jobs.find(_.id==second.jobId).get.state,JobState.Failed)
    assertEquals(jobs.find(_.id==second.jobId).get.error,Some("superseded-revision"))
    assertEquals(jobs.find(_.id==second.jobId).get.failureStage,None)
    assertEquals(jobs.find(_.id==third.jobId).get,verdict,"an older terminal job keeps its verdict and stage")
    assertEquals(jobs.find(_.id==first.jobId).get.state,JobState.Complete)
    assertEquals(a.readSession("a",first.sessionId,Some(published)).session.view,published)
  }}
  List(false,true).foreach { browserMutation =>
    test(s"BG-GoodCommunication regression: ${if(browserMutation) "browser" else "archive"} retry rejects same-head jobs from an obsolete target profile") { database { (c,db,a,auth) =>
      val out=a.ingest("a",Fixtures.snapshot())
      (1 to 5).foreach(_ => a.fail(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,"model-http"))
      assertEquals(a.statuses("a",0,100).jobs.head.state,JobState.Failed)
      val next=c.copy(embedding=c.embedding.copy(revision="retry-target")); val nextDb=new Database(next,IndexProfileCatalog.current(next)); nextDb.initialize()
      val replacement=new PostgresArchive(nextDb,next); Fixtures.rebuild(nextDb,"a")
      assert(replacement.publish(replacement.claim(Set(next.profile),ClaimScope.AllOwners,300).get,Nil)); assert(new PostgresOwnerReindex(nextDb).completed("a"))
      assertEquals(replacement.session("a",out.sessionId).revision,1)
      val error=intercept[DomainError] {
        val currentAuth=new Auth(nextDb,next)
        if(browserMutation) mutation(currentAuth,browser(currentAuth,"a"),Operation.RetryJob(out.jobId)) else replacement.retry("a",out.jobId)
      }
      assertEquals(error.code,"conflict")
      assertEquals(a.statuses("a",0,100).jobs.find(_.id==out.jobId).get.state,JobState.Failed)
    }}
  }
  test("BG-GoodCommunication regression: structured filters include generated annotation work tags") { database { (c,db,a,auth) =>
    annotatedTags(c,a)
    val q=SearchQuery("",SearchMode.Lexical,SearchFilter(None,None,None,None,List("debugging")),20,0)
    val index=new PostgresSearch(db,a,c)
    assertEquals(index.search("a",q,None).total,1); assertEquals(index.search("c",q,None).total,0)
    assertEquals(index.search("a",q.copy(filter=q.filter.copy(tags=List("debugging","review"))),None).total,1)
  }}
  test("BG-GoodCommunication regression: work tag facets deduplicate sessions and retain ACL") { database { (c,db,a,auth) =>
    annotatedTags(c,a)
    val index=new PostgresSearch(db,a,c); val f=SearchFilter(None,None,None,None,Nil)
    assertEquals(index.facets("a",f).tags,List(Facet("debugging",1),Facet("review",1)))
    assertEquals(index.facets("c",f).tags,Nil)
  }}
  def pendingRevision(c: Config,a: PostgresArchive): (IngestReceipt,IngestRequest) = {
    val original=Fixtures.snapshot()
    val oldRaw=original.files.head.content.replace("synthetic PostgreSQL archive","message-old")
    val first=original.copy(metadata=original.metadata.copy(project=Some("project-old")),messages=original.messages.map(_.copy(text="message-old")),files=List(original.files.head.copy(content=oldRaw,sha256=Wire.hash(oldRaw))),digest=Wire.hash(oldRaw))
    val out=a.ingest("a",first); val claim=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    assert(a.publish(claim,List(IndexedChunk(Fragments.split(first.messages).head.copy(sessionId=out.sessionId),List(1.0,0.0,0.0)))))
    val newRaw=oldRaw.replace("message-old","new")
    a.ingest("a",first.copy(requestId=UUID.randomUUID(),expectedRevision=1,metadata=first.metadata.copy(project=Some("project-new")),messages=first.messages.map(_.copy(text="new")),files=List(first.files.head.copy(content=newRaw,sha256=Wire.hash(newRaw))),digest=Wire.hash(newRaw)))
    (out,first)
  }
  test("BG-GoodCommunication regression: search metadata belongs to ranked immutable source revision") { database { (c,db,a,auth) =>
    val (out,first)=pendingRevision(c,a)
    val result=new PostgresSearch(db,a,c).search("a",SearchQuery("message-old",SearchMode.Lexical,SearchFilter(Some("project-old"),None,None,None,Nil),20,0),None)
    assertEquals(result.hits.size,1)
    assertEquals(result.hits.head.session.metadata.project,Some("project-old"))
    assertEquals(result.hits.head.session.revision,2)
    assertEquals(result.hits.head.session.indexedRevision,Some(1))
  }}
  test("BG-GoodCommunication regression: default annotated transcript retains producing message bytes during indexing lag") { database { (c,db,a,auth) =>
    val (out,first)=pendingRevision(c,a)
    val embedder=new Embedder { def query(owner: String,text: String)=IO.pure(List(1.0,0.0,0.0)); def documents(owner: String,text: List[String])=IO.pure(text.map(_ => List(1.0,0.0,0.0))) }
    val app=new Application(a,a,new PostgresSearch(db,a,c),embedder,auth,db,new CollectorProgress(new PostgresCollectorProgressStore(db),java.time.Clock.systemUTC()),new PostgresArchiveIndex(db,a,c),new PostgresActivity(db,java.time.Clock.systemUTC()),new PostgresExpressionHintIndex(db,a,java.time.Clock.systemUTC()),ModelFixtures.usage(c))
    val result=app.operation(browser(auth,"a"),ClientEnvelope(UUID.randomUUID(),Operation.GetMessages(out.sessionId,0,100,None))).unsafeRunSync().asInstanceOf[Result.Messages].result
    assertEquals(result.messages.head.text,"message-old")
  }}
  test("BG-GoodCommunication regression: immutable view pins survive later publication for transcript chunks metadata and raw") { database { (c,db,a,auth) =>
    val (out,first)=pendingRevision(c,a)
    val embedder=new Embedder { def query(owner: String,text: String)=IO.pure(List(1.0,0.0,0.0)); def documents(owner: String,text: List[String])=IO.pure(text.map(_ => List(1.0,0.0,0.0))) }
    val app=new Application(a,a,new PostgresSearch(db,a,c),embedder,auth,db,new CollectorProgress(new PostgresCollectorProgressStore(db),java.time.Clock.systemUTC()),new PostgresArchiveIndex(db,a,c),new PostgresActivity(db,java.time.Clock.systemUTC()),new PostgresExpressionHintIndex(db,a,java.time.Clock.systemUTC()),ModelFixtures.usage(c))
    val owner=browser(auth,"a"); val unrelated=browser(auth,"c")
    def call(i: Identity,op: Operation): Result = app.operation(i,ClientEnvelope(UUID.randomUUID(),op)).unsafeRunSync()
    val original=call(owner,Operation.GetSession(out.sessionId,None)).asInstanceOf[Result.Session].result
    val pin=original.session.view
    assertEquals(pin.revision,1); assert(pin.generationId.isDefined)
    val originalChunk=original.chunks.head
    assertEquals(originalChunk.spans.head.end,"message-old".getBytes(java.nio.charset.StandardCharsets.UTF_8).length)
    val newestRaw=call(owner,Operation.GetRaw(out.sessionId,None)).asInstanceOf[Result.Raw].result
    assertEquals(newestRaw.revision,2); assert(newestRaw.files.head.content.contains("new"))
    val pending=call(owner,Operation.GetMessages(out.sessionId,0,100,Some(ContentView(2,None)))).asInstanceOf[Result.Messages].result
    assertEquals(pending.view,ContentView(2,None)); assertEquals(pending.messages.head.text,"new")
    val latest=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    assert(a.publish(latest,List(IndexedChunk(Fragments.split(latest.messages.decoded).head.copy(sessionId=out.sessionId),List(0.0,1.0,0.0)))))
    val pinnedSession=call(owner,Operation.GetSession(out.sessionId,Some(pin))).asInstanceOf[Result.Session].result
    assertEquals(pinnedSession.session.view,pin); assertEquals(pinnedSession.session.revision,2); assertEquals(pinnedSession.session.indexedRevision,Some(2)); assertEquals(pinnedSession.session.metadata.project,Some("project-old"))
    val pinnedMessages=call(owner,Operation.GetMessages(out.sessionId,0,100,Some(pin))).asInstanceOf[Result.Messages].result
    assertEquals(pinnedMessages.view,pin); assertEquals(pinnedMessages.messages.head.text,"message-old")
    val pinnedChunks=call(owner,Operation.GetChunks(out.sessionId,0,100,Some(pin))).asInstanceOf[Result.Chunks].result
    assertEquals(pinnedChunks.view,pin); assertEquals(pinnedChunks.chunks,List(originalChunk))
    val pinnedRaw=call(owner,Operation.GetRaw(out.sessionId,Some(pin.revision))).asInstanceOf[Result.Raw].result
    assertEquals(pinnedRaw.revision,1); assertEquals(pinnedRaw.files,first.files)
    val newDefault=call(owner,Operation.GetMessages(out.sessionId,0,100,None)).asInstanceOf[Result.Messages].result
    assertEquals(newDefault.view.revision,2); assertEquals(newDefault.messages.head.text,"new")
    assertEquals(intercept[DomainError](call(owner,Operation.GetMessages(out.sessionId,0,100,Some(pin.copy(revision=2))))).code,"not-found")
    List(Operation.GetSession(out.sessionId,Some(pin)),Operation.GetMessages(out.sessionId,0,100,Some(pin)),Operation.GetChunks(out.sessionId,0,100,Some(pin)),Operation.GetRaw(out.sessionId,Some(1))).foreach(op => assertEquals(intercept[DomainError](call(unrelated,op)).code,"not-found"))
    val index=new PostgresSearch(db,a,c)
    assertEquals(index.search("a",SearchQuery("",SearchMode.Lexical,SearchFilter(Some("project-old"),None,None,None,Nil),20,0),None).total,0)
    assertEquals(index.facets("a",SearchFilter(None,None,None,None,Nil)).projects,List(Facet("project-new",1)))
  }}
  test("BG-GoodCommunication regression: concurrent archive heads never relabel raw bytes with another revision") { database { (c,db,a,auth) =>
    val base=Fixtures.snapshot()
    def revision(n: Int): IngestRequest = {
      val text=s"revision-$n"
      val bytes=base.files.head.content.replace("synthetic PostgreSQL archive",text)
      base.copy(requestId=UUID.randomUUID(),expectedRevision=n-1,digest=Wire.hash(bytes),messages=base.messages.map(_.copy(text=text)),files=List(base.files.head.copy(content=bytes,sha256=Wire.hash(bytes))))
    }
    val out=a.ingest("a",revision(1))
    val writer=IO.blocking((2 to 30).foreach(n => a.ingest("a",revision(n))))
    val reader=IO.blocking((1 to 100).foreach { _ =>
      val raw=a.raw("a",out.sessionId,None)
      assert(raw.files.head.content.contains(s"\"text\":\"revision-${raw.revision}\""),"raw bytes and result revision must derive from the same snapshot")
    })
    IO.both(writer,reader).unsafeRunSync()
    assertEquals(a.raw("a",out.sessionId,Some(1)).files,revision(1).files)
  }}
  test("BG-GoodCommunication: chunk pages exceed100 without omissions and retain source order ACL") { database { (c,db,a,auth) =>
    val base=Fixtures.snapshot(); val messages=(0 until 201).map(index => Message(s"m$index",None,"user",s"source-$index",None,index)).toList
    val raw=messages.map(message => io.circe.Json.obj("id"->io.circe.Json.fromString(message.id),"text"->io.circe.Json.fromString(message.text)).noSpaces+"\n").mkString
    val request=base.copy(messages=messages,files=List(RawFile("session.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
    val out=a.ingest("a",request); val claim=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    val chunks=messages.zipWithIndex.map { (message,index) => IndexedChunk(Chunk(new UUID(0,201-index),out.sessionId,message.text,"summary",Nil,List(Span(message.id,0,message.text.length)),0.0),List(1.0,0.0,0.0)) }
    assert(a.publish(claim,chunks))
    val first=a.pageChunks("a",out.sessionId,0,100,None); val second=a.pageChunks("a",out.sessionId,100,100,None); val third=a.pageChunks("a",out.sessionId,200,100,None)
    assertEquals(first.total,201); assertEquals(second.total,201)
    assertEquals((first.chunks++second.chunks++third.chunks).map(_.text),(0 until 201).map(i => s"source-$i").toList)
    assertEquals(a.pageChunks("a",out.sessionId,201,100,None).chunks,Nil)
    assertEquals(intercept[DomainError](a.pageChunks("c",out.sessionId,100,100,None)).code,"not-found")
  }}
  test("BG-GoodCommunication: direct groups never confer transitive ACL; counts/status/raw honor removal") { database { (c,db,a,auth) =>
    val ia=browser(auth,"a"); val ib=browser(auth,"b"); val ic=browser(auth,"c")
    val ab=entity(mutation(auth,ia,Operation.CreateGroup("AB"))); val invite=entity(mutation(auth,ia,Operation.Invite(ab,"b")))
    assertEquals(intercept[DomainError](mutation(auth,ic,Operation.AcceptInvite(invite,true))).code,"not-found")
    mutation(auth,ib,Operation.AcceptInvite(invite,true))
    val bc=entity(mutation(auth,ib,Operation.CreateGroup("BC"))); val inviteC=entity(mutation(auth,ib,Operation.Invite(bc,"c"))); mutation(auth,ic,Operation.AcceptInvite(inviteC,true))
    val out=a.ingest("a",Fixtures.snapshot()); val claim=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    val chunk=Fragments.split(claim.messages.decoded).head.copy(sessionId=out.sessionId,summary="synthetic archive")
    assert(a.publish(claim,List(IndexedChunk(chunk,List(1.0,0.0,0.0)))))
    assertEquals(a.headSnapshot("b",out.sessionId).messages.head.id,"u")
    assertEquals(intercept[DomainError](a.headSnapshot("c",out.sessionId)).code,"not-found")
    val index=new PostgresSearch(db,a,c); val q=SearchQuery("archive",SearchMode.Lexical,SearchFilter(None,None,None,None,Nil),1,0)
    assertEquals(index.search("b",q,None).total,1); assertEquals(index.search("c",q,None).total,0)
    assertEquals(index.facets("c",q.filter).projects,Nil); assertEquals(a.statuses("c",0,100).total,0)
    mutation(auth,ia,Operation.RemoveMember(ab,"b"))
    assertEquals(index.search("b",q,None).total,0); assertEquals(a.statuses("b",0,100).total,0)
    assertEquals(intercept[DomainError](a.headSnapshot("b",out.sessionId)).code,"not-found")
    db.transaction(x => Sql.exec(x,"UPDATE ch_users SET enabled=false WHERE id='a'"))
    assertEquals(index.search("a",q,None).total,0)
  }}
  test("BG-GoodCommunication: token scopes receipt replay secret once revocation and browser-only management") { database { (c,db,a,auth) =>
    val i=browser(auth,"a"); val request=ClientEnvelope(UUID.randomUUID(),Operation.MintToken("synthetic",List(Scope.Read)))
    val minted=auth.mutate(i,request).asInstanceOf[Result.Token].result
    val token=auth.bearer(minted.secret.get)
    token.requireScope(Scope.Read); intercept[DomainError](token.requireScope(Scope.Ingest)); intercept[DomainError](token.requireScope(Scope.Raw))
    assertEquals(auth.mutate(i,request).asInstanceOf[Result.Token].result.secret,None)
    assertEquals(auth.receipt(i,request.requestId).asInstanceOf[Result.Token].result.secret,None)
    intercept[DomainError](auth.mutate(i,request.copy(operation=Operation.MintToken("different",List(Scope.Read)))))
    intercept[DomainError](mutation(auth,token,Operation.CreateGroup("forged")))
    mutation(auth,i,Operation.RevokeToken(minted.token.id)); intercept[DomainError](auth.bearer(minted.secret.get))
  }}
  test("BG-GoodCommunication: expired leases fence old workers; final crashed attempt becomes visible failure") { database { (c,db,a,auth) =>
    val out=a.ingest("a",Fixtures.snapshot())
    val old=a.claim(Set(c.profile),ClaimScope.AllOwners,0).get
    val fresh=a.claim(Set(c.profile),ClaimScope.AllOwners,0).get
    assert(fresh.fence>old.fence); assert(!a.publish(old,Nil))
    (1 to 3).foreach(_ => assert(a.claim(Set(c.profile),ClaimScope.AllOwners,0).isDefined))
    assertEquals(a.claim(Set(c.profile),ClaimScope.AllOwners,0),None)
    assertEquals(a.statuses("a",0,100).jobs.head.state,JobState.Failed)
    a.retry("a",out.jobId); assert(a.claim(Set(c.profile),ClaimScope.AllOwners,300).isDefined)
  }}
  def awaitBlocked(db: Database,prefix: String): Unit = {
    val deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(3)
    def blocked: Boolean=db.transaction(x => Sql.one(x,"SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock' AND query LIKE ?",prefix+"%")(_.getInt(1)).get>0)
    while(!blocked && System.nanoTime()<deadline) Thread.sleep(10)
    assert(blocked,s"expected database lock wait: $prefix")
  }
  test("BG-GoodCommunication: new-head supersession and publication use source-before-job lock order") { database { (c,db,a,auth) =>
    val timed=c.copy(databaseLimits=c.databaseLimits.copy(statementTimeout=scala.concurrent.duration.DurationInt(5).seconds)); val timedDb=new Database(timed,IndexProfileCatalog.current(timed))
    val archive=new PostgresArchive(timedDb,timed); val request=Fixtures.snapshot()
    archive.ingest("a",request); val old=archive.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    val executor=java.util.concurrent.Executors.newFixedThreadPool(2)
    var ingesting: java.util.concurrent.Future[IngestReceipt]=null
    var publishing: java.util.concurrent.Future[Boolean]=null
    try {
      db.transaction { held =>
        Sql.one(held,"SELECT id FROM ch_jobs WHERE id=? FOR UPDATE",old.jobId)(_.getString(1))
        publishing=executor.submit(new java.util.concurrent.Callable[Boolean] { def call(): Boolean=archive.publish(old,Nil) })
        awaitBlocked(timedDb,"SELECT j.id FROM ch_jobs")
        ingesting=executor.submit(new java.util.concurrent.Callable[IngestReceipt] { def call(): IngestReceipt=archive.ingest("a",request.copy(requestId=UUID.randomUUID(),expectedRevision=1)) })
        awaitBlocked(timedDb,"SELECT id,revision,tombstone FROM ch_sources")
        // The lease ends while both wait: the publication is void and the switch supersedes the job.
        Sql.exec(held,"UPDATE ch_jobs SET lease_until=clock_timestamp()-interval '1 second' WHERE id=?",old.jobId)
      }
      assertEquals(publishing.get(5,java.util.concurrent.TimeUnit.SECONDS),false)
      assertEquals(ingesting.get(5,java.util.concurrent.TimeUnit.SECONDS).revision,2)
      assertEquals(archive.statuses("a",0,100).jobs.find(_.id==old.jobId).get.error,Some("superseded-revision"))
    } finally { executor.shutdownNow(); executor.awaitTermination(6,java.util.concurrent.TimeUnit.SECONDS) }
  }}
  test("BG-GoodCommunication regression: confirmed rebuild waits behind an in-flight publication's switch and rejects its now-stale preview") { database { (c,db,a,auth) =>
    val timed=c.copy(databaseLimits=c.databaseLimits.copy(statementTimeout=scala.concurrent.duration.DurationInt(5).seconds))
    val timedDb=new Database(timed,IndexProfileCatalog.current(timed)); val oldArchive=new PostgresArchive(timedDb,timed)
    val out=oldArchive.ingest("a",Fixtures.snapshot())
    val old=oldArchive.claim(Set(timed.profile),ClaimScope.AllOwners,300).get
    val service=new PostgresOwnerReindex(timedDb); val plan=service.preview("a")
    val replacement=oldArchive
    val executor=java.util.concurrent.Executors.newFixedThreadPool(2)
    var pending: java.util.concurrent.Future[Boolean]=null
    var switching: java.util.concurrent.Future[OwnerReindexOutcome]=null
    // The publication stages its rows, then waits before its pieces while the test takes the job row: its switch waits there.
    val staged=new java.util.concurrent.CountDownLatch(1); val proceed=new java.util.concurrent.CountDownLatch(1)
    val rows=ProblemsPublication.rows(TestPublications.from(old,Nil))
    val paused=new ProblemRows {
      def parent: Option[PublicationParent] = rows.parent
      def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = rows.passages(from)(write)
      def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit = { staged.countDown(); proceed.await(); rows.pieces(from,stored)(write) }
    }
    try {
      pending=executor.submit(new java.util.concurrent.Callable[Boolean] { def call(): Boolean=oldArchive.publishProblems(old,paused) })
      assert(staged.await(5,java.util.concurrent.TimeUnit.SECONDS))
      db.transaction { held =>
        Sql.one(held,"SELECT id FROM ch_jobs WHERE id=? FOR UPDATE",old.jobId)(_.getString(1))
        proceed.countDown()
        awaitBlocked(timedDb,"SELECT j.id FROM ch_jobs")
        switching=executor.submit(new java.util.concurrent.Callable[OwnerReindexOutcome] { def call(): OwnerReindexOutcome=service("a",UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true) })
        awaitBlocked(timedDb,"SELECT profile,epoch FROM ch_owner_targets")
      }
      assertEquals(pending.get(5,java.util.concurrent.TimeUnit.SECONDS),true)
      val conflict=intercept[java.util.concurrent.ExecutionException](switching.get(5,java.util.concurrent.TimeUnit.SECONDS))
      assertEquals(conflict.getCause.asInstanceOf[DomainError].code,"conflict")
      Fixtures.rebuild(timedDb,"a")
      assert(replacement.publish(replacement.claim(Set(timed.profile),ClaimScope.AllOwners,300).get,Nil)); assert(service.completed("a"))
      assertEquals(oldArchive.publish(old,Nil),false)
      assertEquals(timedDb.transaction(x => Sql.one(x,"SELECT g.profile FROM ch_sources s JOIN ch_generations g ON g.id=s.published WHERE s.id=?",out.sessionId)(_.getString(1)).get),timed.profile)
    } finally { executor.shutdownNow(); executor.awaitTermination(6,java.util.concurrent.TimeUnit.SECONDS) }
  }}
  test("BG-GoodCommunication regression: publisher waiting for a target switch rechecks the committed target") { database { (c,db,a,auth) =>
    val timed=c.copy(databaseLimits=c.databaseLimits.copy(statementTimeout=scala.concurrent.duration.DurationInt(5).seconds))
    val timedDb=new Database(timed,IndexProfileCatalog.current(timed)); val oldArchive=new PostgresArchive(timedDb,timed)
    oldArchive.ingest("a",Fixtures.snapshot()); val old=oldArchive.claim(Set(timed.profile),ClaimScope.AllOwners,300).get
    val next=timed.copy(embedding=timed.embedding.copy(revision="maintenance-first"))
    val executor=java.util.concurrent.Executors.newSingleThreadExecutor()
    var pending: java.util.concurrent.Future[Boolean]=null
    try {
      db.transaction { held =>
        IndexProfileCatalog.current(next).register(held)
        Sql.exec(held,"UPDATE ch_owner_targets SET profile=?,epoch=epoch+1 WHERE owner='a'",next.profile)
        pending=executor.submit(new java.util.concurrent.Callable[Boolean] { def call(): Boolean=oldArchive.publish(old,Nil) })
        awaitBlocked(timedDb,"SELECT profile,epoch FROM ch_owner_targets")
      }
      assertEquals(pending.get(5,java.util.concurrent.TimeUnit.SECONDS),false)
    } finally { executor.shutdownNow(); executor.awaitTermination(6,java.util.concurrent.TimeUnit.SECONDS) }
  }}
  test("BG-GoodCommunication regression: repeated same-revision explicit rebuilds rotate work, preserve raw bytes, and retire only accepted obsolete pins") { database { (c,db,a,auth) =>
    val request=Fixtures.snapshot(); val out=a.ingest("a",request)
    assert(a.publish(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,Nil)); val original=a.session("a",out.sessionId).view
    Fixtures.rebuild(db,"a"); assert(a.publish(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,Nil))
    val middle=a.session("a",out.sessionId).view
    Fixtures.rebuild(db,"a"); assert(!new PostgresOwnerReindex(db).completed("a"))
    val rebuilding=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    Fixtures.rebuild(db,"a"); assert(!a.publish(rebuilding,Nil))
    assert(a.publish(a.claim(Set(c.profile),ClaimScope.AllOwners,300).get,Nil)); assert(new PostgresOwnerReindex(db).completed("a"))
    List(original,middle).foreach(pin => assertEquals(intercept[DomainError](a.readSession("a",out.sessionId,Some(pin))).code,"indexed-view-retired"))
    assertEquals(a.raw("a",out.sessionId,Some(1)).files,request.files)
    assertEquals(a.session("a",out.sessionId).revision,1)
  }}
  test("BG-GoodCommunication: confirmed current rebuild keeps prior compatible semantic publication until a validated context-only replacement") { database { (c,db,a,auth) =>
    val out=a.ingest("a",Fixtures.snapshot()); val first=a.claim(Set(c.profile),ClaimScope.AllOwners,300).get
    assert(a.publishProblems(first,ProblemPublicationFixtures.oneProblem(first)))
    val next=c.copy(annotation=c.annotation.copy(revision="new-deployment")); val nextDb=new Database(next,IndexProfileCatalog.current(next)); nextDb.initialize()
    val replacement=new PostgresArchive(nextDb,next); Fixtures.rebuild(nextDb,"a")
    val q=SearchQuery("archive",SearchMode.Semantic,SearchFilter(None,None,None,None,Nil),20,0)
    assertEquals(new PostgresSearch(nextDb,replacement,next).search("a",q,Some(List(1.0,0.0,0.0))).total,1)
    assert(!new PostgresOwnerReindex(nextDb).completed("a"))
    assert(replacement.publish(replacement.claim(Set(next.profile),ClaimScope.AllOwners,300).get,Nil)); assert(new PostgresOwnerReindex(nextDb).completed("a"))
    assertEquals(new PostgresSearch(nextDb,replacement,next).search("a",q,Some(List(1.0,0.0,0.0))).total,0)
    assertEquals(a.headSnapshot("a",out.sessionId).messages.size,1)
  }}
}
