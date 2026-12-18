package chronicle

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import com.comcast.ip4s.*
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient,WebSocket}
import java.time.Clock
import java.util.UUID
import java.util.concurrent.{CompletableFuture,CompletionStage,ConcurrentLinkedQueue,LinkedBlockingQueue,TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import org.http4s.ember.server.EmberServerBuilder
import ponygirls.retrieval.postgres.PostgresCandidatePolicy

/** Search while an archive is embedded again, on PostgreSQL
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md, section 6): the contract, each of whose cases
  * also asks by the routes that only this store has, and what only this store can hold. The routes: the MCP tool
  * `search_sessions` in its semantic and its hybrid mode, without a scope and under one, through an Application over
  * the store's own search (a tool error is raised with the code and the message that the tool answers); and the
  * search's hybrid mode by the statement for many matches (LexicalRanking), whose text leg has a profile test of its
  * own. Its own cases: a published generation whose profile is not registered, which no port writes; and the refusal
  * as the server's wires carry it. */
abstract class EmbeddingSpaceSearchPostgresCases(adapter: StoreAdapter) extends EmbeddingSpaceSearchContract(adapter) {
  import ArchiveStateFixtures.claim
  import EmbeddingSpaceCases.space
  import EmbeddingSpaceSearchCases.*
  private def postgres(s: ContractStore): PostgresStore = s match {
    case store: PostgresStore => store
    case other => fail(s"a case of this suite is on PostgreSQL: $other")
  }
  /** The application of the store's process, whose every query is embedded as the cases' vector. */
  private def application(store: PostgresStore): Application = application(store,IO.pure(near))
  /** The application of the store's process, each of whose queries is embedded as `embedding` answers. */
  private def application(store: PostgresStore,embedding: IO[List[Double]]): Application = {
    val embedder=new Embedder {
      def query(owner: String,text: String): IO[List[Double]] = embedding
      def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("a search embeds no document"))
    }
    TestApplication(store.postgres,store.postgres,store.search,embedder,new Auth(store.db,store.config),store.epochs,TestCollectorProgress(store.collectors,Clock.systemUTC()),store.archiveIndex,
      new PostgresActivity(store.db,Clock.systemUTC()),new PostgresExpressionHintIndex(store.db,store.postgres,Clock.systemUTC()),ModelFixtures.usage(store.config))
  }
  /** The MCP tool `search_sessions` as a client of `reader` calls it. */
  private def tool(mcp: Mcp,reader: String,mode: SearchMode,scope: List[UUID]): Set[UUID] = {
    val named=if(scope.isEmpty) Nil else List("sessionIds"->Json.arr(scope.map(id => Json.fromString(id.toString))*))
    val arguments=Json.obj((List("query"->Json.fromString(word),"mode"->Json.fromString(mode.toString.toLowerCase(java.util.Locale.ROOT)),"limit"->Json.fromInt(100))++named)*)
    val call=Json.obj("jsonrpc"->Json.fromString("2.0"),"id"->Json.fromInt(1),"method"->Json.fromString("tools/call"),"params"->Json.obj("name"->Json.fromString("search_sessions"),"arguments"->arguments))
    val result=mcp.handle(Identity(UserInfo(reader,reader,List(Scope.Read)),false,"synthetic"),call).unsafeRunSync().getOrElse(fail("the tool call was not answered")).hcursor.downField("result")
    val text=Wire.parse(result.downField("content").downArray.get[String]("text").fold(error => fail(s"the tool's answer has no text: $error"),identity))
    if(result.get[Boolean]("isError").contains(true)) { val failure=Wire.decode(Failure.codecJson,text); throw DomainError(failure.code,failure.message) }
    Wire.decode(Result.codecJson,text) match {
      case Result.Search(found) => hits(found)
      case other => fail(s"a search answered ${other.getClass.getSimpleName}")
    }
  }
  override protected def routes(s: ContractStore): List[Route] = {
    val store=postgres(s)
    val mcp=new Mcp(application(store),new OperationRecord(logstage.IzLogger(),cats.effect.Clock[IO]))
    val many=new PostgresSearch(store.db,store.postgres,store.config,SemanticLegBudget.production,LexicalRanking(SearchPolicy.rankedPieces,SearchPolicy.rankedSessionPieces,-1,SearchPolicy.rankedWindow))
    super.routes(s)++List(SearchMode.Semantic,SearchMode.Hybrid).flatMap { mode => List(
      Route(s"the MCP tool search_sessions, $mode",Reach.Embedded,(reader,_) => tool(mcp,reader,mode,Nil)),
      Route(s"the MCP tool search_sessions under a scope, $mode",Reach.Embedded,(reader,scope) => tool(mcp,reader,mode,scope)))
    }++List(
      Route("the search, Hybrid, by the statement for many matches",Reach.Embedded,(reader,_) => hits(many.search(reader,asking(SearchMode.Hybrid),Some(near)))),
      Route("the search under a scope, Hybrid, by the statement for many matches",Reach.Embedded,(reader,scope) => hits(many.search(reader,asking(SearchMode.Hybrid),SessionScope(scope,Nil),Some(near),ReadBudget.unrestricted))))
  }

  test("N18: a reader is refused as before a change while a visible published generation is of a profile that is not registered, also while another session is pending; the three counts leave that session out") { store { s =>
    val own=published(s,"a","own",near); val pending=published(s,"b","pending",near); val theirs=published(s,"c","theirs",near)
    s.share("b","a"); s.share("c","a")
    val changed=s.under(space(s.config,"space-2"))
    publish(changed,claim(changed,"a"),near)
    asked(changed,"a",Seen(Set(own),Set(pending,theirs),Set.empty,Set.empty),"the other owners' sessions are pending")
    postgres(changed).db.transaction { c => Sql.exec(c,"UPDATE ch_generations SET profile='a-profile-that-is-not-registered' WHERE session_id=?",theirs); () }
    // In a space of the form text the relabelled generation's pieces keep their references: a break of I1T that the
    // case plants with the label.
    postgres(changed).breaking()
    routes(changed).foreach(route => assertEquals(answered(route.ask("a",List(own))),unknownProfile,route.name))
    assertEquals(hits(changed.search.search("a",asking(SearchMode.Lexical),None)),Set(own,pending,theirs))
    assertEquals(changed.search.embeddingProgress("a"),EmbeddingProgress(1,1,0))
  }}

  test("N17, where the first pass of the index comes back short: the exact ranking that completes a leg of the search and of the archive holds no piece of a waiting session") { store { s =>
    import WindowReuseFixtures.{message,request}
    // Two sessions of an owner that the reader cannot see, of one batch of the index scan each (PostgresCandidatePolicy.efSearch
    // pieces), nearer to the query than every piece of the reader: a first pass that stops after its first batch
    // meets only those, as SemanticLegBudgetTest's does.
    def hiddenVectors(session: Int): List[List[Double]] =
      (0 until PostgresCandidatePolicy.efSearch).toList.map { index => val (theta,turn)=(0.002+0.125*(session*PostgresCandidatePolicy.efSearch+index)/PostgresCandidatePolicy.efSearch,index*2.399); List(math.cos(theta),math.sin(theta)*math.cos(turn),math.sin(theta)*math.sin(turn)) }
    def hide(process: ContractStore,taken: Claim,session: Int): Unit =
      assert(process.archive.publish(taken,Fragments.split(taken.messages.decoded).zip(hiddenVectors(session)).map((chunk,vector) => IndexedChunk(chunk.copy(sessionId=taken.sessionId),vector))))
    val hidden=(0 until 2).toList.map { session =>
      s.archive.ingest("c",request((0 until PostgresCandidatePolicy.efSearch).toList.map(index => message(s"m$index",index,s"hidden $session $index"))))
      val taken=claim(s,"c")
      hide(s,taken,session); taken.sessionId
    }
    val closer=List(math.cos(0.3),math.sin(0.3),0.0)
    val embedded=published(s,"a","embedded",far); val waiting=published(s,"a","waiting",closer)
    val changed=postgres(s.under(space(s.config,"space-2")))
    // The other owner's sessions are embedded again too, with the same vectors and before the reader's own, as
    // under the first space: a space of the form `text` has an index of its own, in which only what is published
    // under it stands before the reader's pieces
    // (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R14).
    claimed(changed,"c").foreach(taken => hide(changed,taken,hidden.indexOf(taken.sessionId)))
    claimed(changed,"a").foreach(taken => if(taken.sessionId==embedded) publish(changed,taken,far) else changed.archive.fail(taken,unmatched,IndexingStage.Annotation))
    changed.db.transaction { c => Sql.exec(c,"ANALYZE"); () }
    assertEquals(changed.search.embeddingProgress("a"),EmbeddingProgress(1,0,1))
    def search(budget: SemanticLegBudget): PostgresSearch = new PostgresSearch(changed.db,changed.postgres,changed.config,budget)
    def archive(budget: SemanticLegBudget): PostgresArchiveIndex = new PostgresArchiveIndex(changed.db,changed.postgres,changed.config,budget)
    // The first pass reaches no piece that the reader may see: with no exact ranking and no wider pass the leg is
    // refused as incomplete.
    val alone=SemanticLegBudget(1,0,1,64,5000,SemanticLegBudget.gatePieces,0,0)
    List[(String,() => Any)]("the search" -> (() => search(alone).search("a",asking(SearchMode.Semantic),Some(near))),"the archive" -> (() => rows(archive(alone),"a",s"mode:semantic $word"))).foreach { (name,read) =>
      val refused=intercept[DomainError](read())
      assertEquals((refused.code,refused.detail),("unavailable",SemanticLeg.incompleteDetail),name)
    }
    // Completed by the exact ranking of the reader's visible set.
    val completed=SemanticLegBudget(1,50,10000,64,5000,SemanticLegBudget.gatePieces,50,50)
    List(SearchMode.Semantic,SearchMode.Hybrid).foreach(mode => assertEquals(hits(search(completed).search("a",asking(mode),Some(near))),Set(embedded),mode.toString))
    assertEquals(rows(archive(completed),"a",s"mode:semantic $word"),Set(embedded))
    assertEquals(rows(archive(completed),"a",s"mode:hybrid $absent"),Set(embedded))
    assertEquals(rows(archive(completed),"a",s"mode:hybrid $word"),Set(embedded,waiting))
  }}

  /** The server of the store's process, on a port of its own: `use` is given what a browser session of `a` is
    * answered for an operation over the WebSocket, and what a token of `a` is answered by the MCP tool
    * `search_sessions` over HTTP. */
  private def served(store: PostgresStore)(use: (Operation => Result,SearchMode => Either[Failure,SearchResult]) => Unit): Unit = {
    val (config,db,app)=(store.config,store.db,application(store)); val auth=new Auth(db,config)
    val protocol=new VersionedWire; val wire=new McpTestWire(protocol)
    def record=new OperationRecord(logstage.IzLogger(),cats.effect.Clock[IO])
    (for {
      tools <- Resource.eval(McpTestFixtures.ordinaryTools)
      model <- Resource.eval(McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("unused by the cases of a refusal's wires"))))
      runs <- McpTestRuns.resource(tools,model,new PostgresRunAuthorization(db,auth),new SystemMcpRunClock(Clock.systemUTC(),cats.effect.Clock[IO]),wire,IO(UUID.randomUUID()))
      controls <- BrowserControlAdmission.resource
      snapshots <- SnapshotAdmission.resource(logstage.IzLogger(),SnapshotAdmission.ingestWait)
      http=new Http(config,auth,app,store.postgres,new Mcp(app,record),logstage.IzLogger(),Http.WebRoot(None),protocol,TestApplication.browser(app,runs,wire),controls,Http.SocketLiveness.production,snapshots,
        new PostgresUploads(db,config,UploadPolicy.production),new RawStream(store.postgres,auth,logstage.IzLogger(),RawStream.Policy.production),record,ModelFixtures.noModels)
      plane <- http.accountPlane
      server <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withHttpWebSocketApp(ws => http.routes(ws,plane).orNotFound).build
    } yield server.address.getPort).use { port => IO.blocking {
      val (_,secret)=Fixtures.signIn(auth,LoginRequest("a","synthetic"))
      val inbox=new LinkedBlockingQueue[String]()
      val listener=new WebSocket.Listener {
        private val text=new java.lang.StringBuilder()
        override def onOpen(ws: WebSocket): Unit = ws.request(1)
        override def onText(ws: WebSocket,part: CharSequence,last: Boolean): CompletionStage[?] = {
          text.append(part); if(last) { inbox.offer(text.toString); text.setLength(0) }; ws.request(1); CompletableFuture.completedFuture(null)
        }
      }
      val browser=HttpClient.newHttpClient()
      val socket=browser.newWebSocketBuilder().header("Origin",config.allowedOrigin).header("Cookie",s"chronicle_session=$secret").buildAsync(URI.create(s"ws://127.0.0.1:$port/api/ws"),listener).get(10,TimeUnit.SECONDS)
      def operation(asked: Operation): Result = {
        val id=UUID.randomUUID()
        socket.sendText(Wire.encode(ClientEnvelope.codecJson,ClientEnvelope(id,asked)).noSpaces,true).get(10,TimeUnit.SECONDS)
        val envelope=Wire.decode(ServerEnvelope.codecJson,Wire.parse(Option(inbox.poll(30,TimeUnit.SECONDS)).getOrElse(fail(s"the socket did not answer $asked"))))
        assertEquals(envelope.requestId,id); envelope.result
      }
      try {
        operation(Operation.Hello(List(Wire.versions.current))) match {
          case Result.Hello(versions,user) => assertEquals((versions,user.id),(Wire.versions,"a"))
          case other => fail(s"the socket's negotiation answered $other")
        }
        val token=IdentityCases.readToken(db,config,"a")
        val client=new IdentityCases.Running(port,new ConcurrentLinkedQueue[String](),new AtomicInteger(0),new AtomicInteger(0))
        use(operation,client.search(token,word,_))
      } finally { socket.abort(); browser.close() }
    }}.unsafeRunSync()
  }
  test("U7.R22: the refusal is the same code and detail on every wire: the WebSocket's Search, without a scope and under one, the MCP tool over HTTP, and the WebSocket's ArchiveSearch; the lexical mode answers on each") { store { s =>
    val own=published(s,"a","own",near); val pending=published(s,"b","pending",near)
    s.share("b","a")
    val changed=postgres(s.under(space(s.config,"space-2")))
    publish(changed,claim(changed,"a"),near)
    val (code,detail)=refused(1,1); val failure=Failure(code,detail)
    def archive(mode: String): Operation = Operation.ArchiveSearch(ArchiveQuery(s"mode:$mode $word",ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true))
    served(changed) { (operation,tool) =>
      List(SearchMode.Semantic,SearchMode.Hybrid).foreach { mode =>
        assertEquals(operation(Operation.Search(asking(mode))),Result.Error(failure),s"Search, $mode")
        assertEquals(operation(Operation.ScopedSearch(asking(mode),SearchScope(List(own),Nil))),Result.Error(failure),s"ScopedSearch, $mode")
        assertEquals(operation(archive(mode.toString.toLowerCase(java.util.Locale.ROOT))),Result.Error(failure),s"ArchiveSearch, $mode")
        assertEquals(tool(mode),Left(failure),s"the MCP tool, $mode")
      }
      operation(Operation.Search(asking(SearchMode.Lexical))) match {
        case Result.Search(found) => assertEquals(hits(found),Set(own,pending))
        case other => fail(s"the lexical Search answered $other")
      }
      operation(archive("lexical")) match {
        case Result.ArchiveSearch(found) => assertEquals(found.page.rows.map(_.head.id).toSet,Set(own,pending))
        case other => fail(s"the lexical ArchiveSearch answered $other")
      }
      assertEquals(tool(SearchMode.Lexical).map(hits),Right(Set(own,pending)))
    }
  }}
  test("a Search by clauses of which no clause is left embeds nothing and is refused all the same: while a session that the reader may read is pending, `<word> AND NOT <word>` by relevance is refused embedding-change with the two numbers, in the Semantic and in the Hybrid mode, and asks the embedding server for nothing, where a request of two clauses asks for each clause's text and is refused so too") { store { s =>
    published(s,"a","own",near); published(s,"b","pending",near)
    s.share("b","a")
    val changed=postgres(s.under(space(s.config,"space-2")))
    publish(changed,claim(changed,"a"),near)
    val reader=TestApplication.current(Identity(UserInfo("a","a",List(Scope.Read)),false,"synthetic"))
    for(mode <- List("semantic","hybrid")) {
      val requests=new AtomicInteger(0)
      val app=application(changed,IO { requests.incrementAndGet(); near })
      /** What the Search of `expression` by relevance is answered, which has to be answered by `clauses` clauses, and
        * the requests to the embedding server that it adds. */
      def search(expression: String,clauses: Int): (Either[(String,String),Result],Int) = {
        val query=ArchiveQuery(s"mode:$mode $expression",ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true)
        val route=ArchiveClauses.route(query,ArchiveExpression.parse(query.expression)) match { case ClauseRoute.Clauses(of) => Some(of.size); case ClauseRoute.Statements => None }
        assertEquals(route,Some(clauses),s"$mode `$expression`: answered by clauses, and by so many")
        val before=requests.get()
        val answer=try Right(app.read(reader,Operation.ArchiveSearch(query)).unsafeRunSync()) catch { case refusal: DomainError => Left((refusal.code,refusal.detail)) }
        (answer,requests.get()-before)
      }
      assertEquals(search(s"((user:a $word) OR (copper NOT zinc))",2),(Left(refused(1,1)),2),s"$mode, two clauses: each clause's text is embedded, and the search is refused for the pending session")
      assertEquals(search(s"($word AND NOT $word)",0),(Left(refused(1,1)),0),s"$mode, no clause is left: nothing is embedded, and the search is refused for the pending session all the same")
    }
  }}
  test("U7b.R5: the code embedding-change is of the refusal for pending sessions and of no other: while a session that the reader may read is pending, a search whose query embedding the hold refuses is answered embedding-held and one whose answer is refused for its stamp unavailable, and the archive search answers every failed query embedding unavailable, each as without a change") { store { s =>
    published(s,"a","own",near); published(s,"b","pending",near)
    s.share("b","a")
    val changed=postgres(s.under(space(s.config,"space-2")))
    publish(changed,claim(changed,"a"),near)
    val reader=TestApplication.current(Identity(UserInfo("a","a",List(Scope.Read)),false,"synthetic"))
    val search=Operation.Search(asking(SearchMode.Hybrid))
    val archive=Operation.ArchiveSearch(ArchiveQuery(s"mode:semantic $word",ArchiveSort.LastTimestamp,SortDirection.Desc,None,10,true))
    def answer(embedding: IO[List[Double]],asked: Operation): (String,String) = { val failed=intercept[DomainError](application(changed,embedding).read(reader,asked).unsafeRunSync()); (failed.code,failed.detail) }
    // The query is embedded: the store refuses the reader for its pending session.
    List(search,archive).foreach(asked => assertEquals(answer(IO.pure(near),asked),refused(1,1),asked.toString))
    // It is not: the failure is answered before the store is asked, as it is while nothing is pending.
    val held=IO.raiseError[List[Double]](new EmbeddingHeld("model-identity","synthetic hold")); val stamp=IO.raiseError[List[Double]](DomainError("model-identity","synthetic refused stamp"))
    assertEquals(answer(held,search),("embedding-held","semantic and hybrid search are held: the embedding service reports another model than the index was built with; word search is not affected"))
    assertEquals(answer(stamp,search),("unavailable","semantic and hybrid search failed: an answer of the embedding service does not carry the stamp of the model the index was built with; word search is not affected"))
    List(held,stamp,IO.raiseError[List[Double]](DomainError("model-http","synthetic status"))).foreach(failed => assertEquals(answer(failed,archive),("unavailable","query embedding unavailable")))
  }}
}
final class EmbeddingSpaceSearchPostgresTest extends EmbeddingSpaceSearchPostgresCases(PostgresAdapter)
/** The same on a store whose spaces are of the form `text`
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26). */
final class EmbeddingSpaceSearchPostgresPieceTest extends EmbeddingSpaceSearchPostgresCases(new PostgresFormAdapter(SpaceForm.Piece))
