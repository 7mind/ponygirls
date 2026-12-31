package haystack.http

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import haystack.api
import haystack.application.{TestItems,TestQueries}
import haystack.auth.{AccountService,Auth}
import haystack.retrieval.{HaystackRetrieval,ProjectionPolicy}
import haystack.storage.{ContractSuite,ItemRepository,ClickHouseStorageAdapter,MemoryStorageAdapter,PostgresStorageAdapter,StorageAdapter,TestSupport}
import io.circe.Json
import java.nio.file.{Files,Path}
import org.http4s.{Header,Method,Request,Status,Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.{IndexingChoice,IndexingPolicy,IndexingService}
import ponygirls.retrieval.*
import scala.jdk.CollectionConverters.*

/** Blackbox-GoodCommunication: the capability read, `/api/v1/retrieve` and the MCP `retrieve` tool through the production
  * routes of three servers over one store holding one unpublished item in project `p` (and long-titled items in another
  * project): lexical-only, configured, and configured with a failing query embedding. Controlled embedding clients; no model
  * or network. On each storage. */
abstract class RetrievalSurfaceContract(adapter:StorageAdapter) extends ContractSuite {
  private def check(name:String)(body: =>Any)(implicit location:munit.Location):Unit=test(name+" ["+adapter.label+"]")(body)
  import haystack.auth.AuthFixtures.*
  private val space=EmbeddingSpace("synthetic-fixture","v1",3,false,"","","cosine")
  private val policy=ProjectionPolicy("retrieval-surface-test",true,Vector.empty,4096)
  private val profile=Some(RetrievalProfile(space,policy.id))
  private val vector=List(1.0,0.0,0.0)
  private def embedding(answer:IO[List[Double]]):EmbeddingClient=new EmbeddingClient {
    def documents(text:List[String]):IO[List[List[Double]]]=IO.pure(text.map(_=>vector))
    def query(text:String):IO[List[Double]]=answer
  }
  private val ProviderCanary="PROVIDER-CANARY-503"
  private val NotConfigured="semantic retrieval is not configured; lexical-only capability"
  private val EmbeddingFailed="query embedding failed"
  private def lexicalNotice(reason:String)=s"Hybrid search is not available on this server: $reason; showing lexical results"
  private val PendingLine="1 item is not yet indexed for semantic search; results may be incomplete"
  private val LongProject="long"
  private val LongItems=40
  private val LongTitle="harbour "+"long title words "*20

  private final case class Servers(lexical:Http,configured:Http,failing:Http)
  private def temporary:Resource[IO,Path]=Resource.make(IO.blocking(Files.createTempDirectory("haystack-retrieval-surface-"))) { dir=>IO.blocking {
    val paths=Files.walk(dir);try paths.iterator.asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)) finally paths.close()
  }}
  private def servers:Resource[IO,Servers]=for {
    dir<-temporary
    store<-adapter.store
    // Two storages over the one store: the server with an embedding profile, which writes, and the lexical-only one.
    profiled=store.open(policy,profile,IndexingPolicy.defaults)
    unprofiled=store.open(policy,None,IndexingPolicy.defaults)
    (auth,hub,accounts,configured,failing,lexical,service)<-Resource.eval(for {
      _<-profiled.migrate(TestSupport.Activity)
      auth=Auth.load(config(dir))
      hub<-LiveHub.create
      accounts=new AccountService(ponygirls.auth.UnitsOpen.counted(profiled.accounts),()=>auth,imperative)
      configured=new HaystackRetrieval(policy,profile,profiled.index,profiled.background,Some(embedding(IO.pure(vector))),4)
      failing=new HaystackRetrieval(policy,profile,profiled.index,profiled.background,Some(embedding(IO.raiseError(RetrievalError("model-http",ProviderCanary)))),4)
      lexical=new HaystackRetrieval(policy,None,unprofiled.index,unprofiled.background,None,4)
      repository=profiled.items
      _<-profiled.initializeProjection
      // Committed and queued, never published: no worker runs in this suite.
      _<-repository.commit(TestSupport.op("p:a",document=TestSupport.doc("harbour notes")),TestSupport.Bot,TestSupport.Now)
      _<-(1 to LongItems).toList.traverse_(i=>repository.commit(TestSupport.op(f"$LongProject:i$i%02d",document=TestSupport.doc(LongTitle)),TestSupport.Bot,TestSupport.Now))
    } yield (auth,hub,accounts,configured,failing,lexical,TestItems(repository)))
    http=(binding:HaystackRetrieval)=>TestQueries.serving(binding,()=>auth,service,hub,accounts)
    lexicalHttp<-http(lexical)
    configuredHttp<-http(configured)
    failingHttp<-http(failing)
  } yield Servers(lexicalHttp,configuredHttp,failingHttp)
  private val surface=new Fixture[Servers]("three retrieval servers over one store") {
    private var allocated=Option.empty[(Servers,IO[Unit])]
    def apply():Servers=allocated.fold(fail("servers were not started"))(_._1)
    override def beforeAll():Unit=allocated=Some(run(servers.allocated))
    override def afterAll():Unit=allocated.foreach(value=>run(value._2))
  }
  override def munitFixtures=List(surface)

  private def request(method:Method,path:String,body:Option[Json],bearer:Boolean):Request[IO]={
    val headers=List(Header.Raw(CIString("Host"),"ts.test:8445"))++Option.when(bearer)(Header.Raw(CIString("Authorization"),"Bearer "+BotToken))
    val plain=headers.foldLeft(Request[IO](method,Uri.unsafeFromString(path)))((request,header)=>request.putHeaders(header))
    if(path=="/mcp") plain.withEntity(body.get.noSpaces).putHeaders(Header.Raw(CIString("Accept"),"application/json, text/event-stream"),Header.Raw(CIString("Content-Type"),"application/json"))
    else ApiClient.request(plain,body)
  }
  private def call(http:Http,method:Method,path:String,body:Option[Json]=None,bearer:Boolean=true):(Status,Json)=run(for {
    ws<-WebSocketBuilder2[IO]
    response<-http.routes(ws).orNotFound(request(method,path,body,bearer))
    result<-if(path=="/mcp") response.as[String].map(text=>io.circe.parser.parse(text).fold(throw _,identity)) else ApiClient.read(path,response)
  } yield (response.status,result))
  private def modes(http:Http):List[api.RetrievalMode]={
    val (status,body)=call(http,Method.GET,"/api/v1/capabilities")
    assertEquals(status,Status.Ok)
    Wire.decode(api.RetrievalCapabilities.codecJson,body).modes
  }
  private def retrieve(http:Http,mode:api.RetrievalMode):(Status,Json)=
    call(http,Method.POST,"/api/v1/retrieve",Some(Wire.encode(api.RetrieveRequest.codecJson,api.RetrieveRequest("harbour",mode,Some("p"),false,0,10))))
  private def unavailable(result:(Status,Json)):String={
    assertEquals(result._1,Status.ServiceUnavailable)
    assert(!result._2.noSpaces.contains(ProviderCanary))
    val failure=Wire.decode(api.Failure.codecJson,result._2)
    assertEquals(failure.code,"unavailable")
    failure.message
  }
  private def mcp(http:Http,method:String,params:Json):Json={
    val (status,body)=call(http,Method.POST,"/mcp",Some(Json.obj("jsonrpc"->Json.fromString("2.0"),"id"->Json.fromInt(1),"method"->Json.fromString(method),"params"->params)))
    assertEquals(status,Status.Ok,body.noSpaces)
    body.hcursor.downField("result").focus.getOrElse(fail("JSON-RPC error: "+body.noSpaces))
  }
  private final case class Tool(error:Boolean,text:String,structured:Json) {
    def field(name:String):Json=structured.hcursor.downField(name).focus.getOrElse(Json.Null)
    def keys:List[String]=structured.hcursor.downField("sources").as[List[Json]].fold(throw _,identity).flatMap(_.hcursor.get[String]("key").toOption)
  }
  private def retrieveTool(http:Http,arguments:(String,Json)*):Tool={
    val defaults=Map("query"->Json.fromString("harbour"),"project"->Json.fromString("p"))
    val result=mcp(http,"tools/call",Json.obj("name"->Json.fromString("retrieve"),"arguments"->Json.fromFields((defaults++arguments).toList)))
    val text=result.hcursor.downField("content").downArray.get[String]("text").fold(throw _,identity)
    Tool(result.hcursor.get[Boolean]("isError").getOrElse(false),text,result.hcursor.downField("structuredContent").focus.getOrElse(Json.Null))
  }

  check("capabilities: Lexical only without an embedding, all three modes with one; unauthenticated is 401") {
    assertEquals(modes(surface().lexical),List(api.RetrievalMode.Lexical))
    assertEquals(modes(surface().configured),List(api.RetrievalMode.Lexical,api.RetrievalMode.Semantic,api.RetrievalMode.Hybrid))
    val (status,body)=call(surface().configured,Method.GET,"/api/v1/capabilities",bearer=false)
    assertEquals((status,Wire.decode(api.Failure.codecJson,body).code),(Status.Unauthorized,"unauthorized"))
  }

  check("retrieve: pending passes through; not-configured and embedding-failed are 503 with fixed messages, never provider text") {
    val (status,body)=retrieve(surface().configured,api.RetrievalMode.Semantic)
    assertEquals(status,Status.Ok)
    val page=Wire.decode(api.RetrieveResult.codecJson,body)
    assertEquals((page.sources,page.pending),(Nil,1L))
    assertEquals(Wire.decode(api.RetrieveResult.codecJson,retrieve(surface().lexical,api.RetrievalMode.Lexical)._2).pending,0L)
    assertEquals(unavailable(retrieve(surface().lexical,api.RetrievalMode.Semantic)),NotConfigured)
    assertEquals(unavailable(retrieve(surface().failing,api.RetrievalMode.Hybrid)),EmbeddingFailed)
  }

  check("MCP: exactly four tools; retrieve defaults to hybrid when offered and declares pending items") {
    val tools=mcp(surface().configured,"tools/list",Json.obj()).hcursor.downField("tools").as[List[Json]].fold(throw _,identity)
    assertEquals(tools.flatMap(_.hcursor.get[String]("name").toOption),List("get","put","search","retrieve"))
    val defaulted=retrieveTool(surface().configured)
    assertEquals((defaulted.error,defaulted.field("requested_mode"),defaulted.field("effective_mode"),defaulted.field("notice")),(false,Json.Null,Json.fromString("hybrid"),Json.Null))
    assertEquals((defaulted.field("mode"),defaulted.field("pending")),(Json.fromString("Hybrid"),Json.fromString("1")))
    assert(defaulted.text.linesIterator.contains("mode: hybrid (default)"),defaulted.text)
    assert(defaulted.text.linesIterator.contains(PendingLine),defaulted.text)
  }

  check("MCP: retrieve falls back to lexical with a notice when hybrid is not offered or its query embedding fails; an explicit mode is never substituted") {
    for((http,reason)<-List(surface().lexical->NotConfigured,surface().failing->EmbeddingFailed)) {
      val fallback=retrieveTool(http)
      assertEquals((fallback.error,fallback.field("effective_mode"),fallback.field("notice")),(false,Json.fromString("lexical"),Json.fromString(lexicalNotice(reason))))
      assertEquals((fallback.keys,fallback.field("pending")),(List("p:a"),Json.fromString("0")))
      assert(fallback.text.linesIterator.contains("notice: "+lexicalNotice(reason)),fallback.text)
      assert(fallback.text.linesIterator.exists(_.startsWith("p:a r1 title /title score ")),fallback.text)
      assert(!fallback.text.contains("not yet indexed"),fallback.text)
    }
    for((http,reason)<-List(surface().lexical->NotConfigured,surface().failing->EmbeddingFailed)) {
      val refused=retrieveTool(http,"mode"->Json.fromString("semantic"))
      assertEquals((refused.error,refused.field("code"),refused.field("message")),(true,Json.fromString("unavailable"),Json.fromString(reason)))
      assertEquals(refused.text,"error unavailable: "+reason)
    }
    assertEquals(retrieveTool(surface().lexical,"mode"->Json.fromString("lexical")).field("notice"),Json.Null)
  }

  check("MCP: a defaulted fallback keeps the project, offset and limit of the failed hybrid request") {
    val project="project"->Json.fromString(LongProject)
    val all=retrieveTool(surface().configured,project,"mode"->Json.fromString("lexical"),"limit"->Json.fromInt(LongItems))
    val page=retrieveTool(surface().failing,project,"offset"->Json.fromInt(7),"limit"->Json.fromInt(3))
    assertEquals(all.keys.length,LongItems)
    assertEquals((page.keys,page.field("total")),(all.keys.slice(7,10),all.field("total")))
  }

  check("MCP: retrieve keeps every hit line when its text exceeds 8000 characters") {
    val page=retrieveTool(surface().lexical,"project"->Json.fromString(LongProject),"mode"->Json.fromString("lexical"),"limit"->Json.fromInt(50))
    val hits=page.text.linesIterator.filter(_.startsWith(LongProject+":")).toList
    assert(!page.error && page.text.length>8000,page.text.length)
    assertEquals((page.keys.size,hits.map(_.takeWhile(_!=' ')),page.text.linesIterator.contains(s"ExactMatches: $LongItems; $LongItems shown from offset 0")),(LongItems,page.keys,true))
    assert(hits.forall(line=>line.endsWith(LongTitle.trim.take(200))),hits.head)
  }

  check("a persisted author's choice hides content matches for another bearer viewer without changing exact access") {
    val fixture=temporary.flatMap(dir=>adapter.store.map(dir->_))
    run(fixture.use { (dir,store)=>
      val indexing=IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true)
      def choose(user:String,choice:IndexingChoice):IO[Unit]=store.open(policy,None,indexing).accounts.transaction { accounts=>
        accounts.indexing(IndexingService.Haystack,indexing).setChoice(user,choice)
        ()
      }
      // A start of the server over the same store: a storage of its own, as a new process opens one.
      def start():IO[(Http,ItemRepository)]=for {
        auth<-IO.blocking(Auth.load(config(dir)))
        hub<-LiveHub.create
        storage=store.open(policy,None,indexing)
        retrieval=new HaystackRetrieval(policy,None,storage.index,storage.background,None,4)
        repo=storage.items
        _<-storage.initializeProjection
        accounts=new AccountService(ponygirls.auth.UnitsOpen.counted(storage.accounts),()=>auth,imperative)
      } yield (TestQueries(retrieval).http(()=>auth,TestItems(repo),hub,None,accounts,None),repo)
      def browseKeys(http:Http,query:String):List[String]={
        val search=api.SearchRequest(query,Some("p"),10,None,api.SearchSort("key","asc"))
        val (status,browse)=call(http,Method.POST,"/api/v1/search",Some(Wire.encode(api.SearchRequest.codecJson,search)))
        assertEquals(status,Status.Ok)
        Wire.decode(api.SearchResult.codecJson,browse).items.map(_.key)
      }
      val phrase="\"exact fixture body\""
      for {
        _<-store.open(policy,None,indexing).migrate(TestSupport.Activity)
        initial<-start()
        operation=TestSupport.op("p:a",document=TestSupport.doc("harbour notes","""{"body":"exact fixture body"}"""))
        _<-initial._2.commit(operation,TestSupport.Alice,TestSupport.Now)
        _<-choose(TestSupport.Bot.userId,IndexingChoice.Disable)
        _<-IO.blocking {
          val (status,body)=retrieve(initial._1,api.RetrievalMode.Lexical) // Bot is the bearer viewer, not the author.
          assertEquals(status,Status.Ok)
          assertEquals(Wire.decode(api.RetrieveResult.codecJson,body).sources.map(_.key),List("p:a"))
          assertEquals(browseKeys(initial._1,"harbour"),List("p:a"))
          assertEquals(browseKeys(initial._1,phrase),List("p:a"))
        }
        _<-choose(TestSupport.Alice.userId,IndexingChoice.Disable)
        restarted<-start().map(_._1)
        _<-IO.blocking {
          val (status,body)=retrieve(restarted,api.RetrievalMode.Lexical)
          assertEquals(status,Status.Ok)
          val hidden=Wire.decode(api.RetrieveResult.codecJson,body)
          assertEquals((hidden.sources.map(_.key),hidden.total,hidden.pending),(List.empty[String],0L,0L))
          assertEquals(browseKeys(restarted,"harbour"),Nil)
          assertEquals(browseKeys(restarted,phrase),Nil)
          List("", "harbour OR type:fact", "NOT harbour", s"field[\"/body\"] = $phrase").foreach { query=>
            assertEquals(browseKeys(restarted,query),List("p:a"),query)
          }
          val (getStatus,get)=call(restarted,Method.POST,"/api/v1/get",Some(Wire.encode(api.GetRequest.codecJson,api.GetRequest("p:a",Some(1)))))
          assertEquals(getStatus,Status.Ok)
          assertEquals(Wire.decode(api.Item.codecJson,get).document.json,operation.documentCanonical)
        }
        _<-choose(TestSupport.Alice.userId,IndexingChoice.Inherit)
        _<-IO.blocking {
          assertEquals(browseKeys(restarted,"harbour"),List("p:a"))
          assertEquals(browseKeys(restarted,phrase),List("p:a"))
        }
      } yield ()
    })
  }

  check("MCP: retrieve refuses arguments outside its declared schema instead of ignoring them") {
    val misspelled=retrieveTool(surface().lexical,"projectt"->Json.fromString(LongProject))
    assertEquals((misspelled.error,misspelled.field("code")),(true,Json.fromString("bad-envelope")))
  }
}
class MemoryRetrievalSurfaceTest extends RetrievalSurfaceContract(MemoryStorageAdapter)
class PostgresRetrievalSurfaceTest extends RetrievalSurfaceContract(PostgresStorageAdapter)
class ClickHouseRetrievalSurfaceTest extends RetrievalSurfaceContract(ClickHouseStorageAdapter)
