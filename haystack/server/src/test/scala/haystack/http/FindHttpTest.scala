package haystack.http

import cats.effect.{Deferred,IO,Resource}
import cats.syntax.all.*
import haystack.{api,domain}
import haystack.application.{TestItems,TestQueries}
import haystack.auth.{AccountService,Auth,RequestHeaders}
import haystack.retrieval.{HaystackRetrieval,ProjectionPolicy}
import haystack.storage.{ContractSuite,ItemRepository,MemoryStorageAdapter,StorageAdapter,TestSupport}
import io.circe.Json
import java.io.{ByteArrayOutputStream,PrintStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files,Path}
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference
import org.http4s.{Header,Method,Request,Status,Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** Blackbox-GoodCommunication: `/api/v1/find` and `/api/v1/find-analyze` through the production routes and the
  * generated codecs of three servers over one store: lexical-only, configured, and configured with a failing query
  * embedding. The store holds three published records, which are the first, second and third nearest to every query
  * vector in the order alpha, bravo, charlie, and one record that is not published. Controlled embedding clients; no
  * model or network. On each storage. */
abstract class FindHttpContract(adapter:StorageAdapter) extends ContractSuite {
  private def check(name:String)(body: =>Any)(implicit location:munit.Location):Unit=test(name+" ["+adapter.label+"]")(body)
  import haystack.auth.AuthFixtures.*
  private val space=EmbeddingSpace("synthetic-fixture","v1",3,false,"","","cosine")
  private val policy=ProjectionPolicy("find-http-test",true,Vector.empty,4096)
  private val profile=Some(RetrievalProfile(space,policy.id))
  private val Towards=List(1.0,0.0,0.0)
  private val Apart=List(0.0,0.0,1.0)
  private val ProviderCanary="PROVIDER-CANARY-503"
  private val NotConfigured="semantic retrieval is not configured; lexical-only capability"
  private val EmbeddingFailed="query embedding failed"
  private val Rank1="0.016393442622950819672131147541"
  private val Rank2="0.016129032258064516129032258065"
  private val Rank3="0.015873015873015873015873015873"
  private val WordsAndRank1="0.032786885245901639344262295082"
  private val WordsAndRank3="0.032266458495966692688004163414"
  private val TooManyTexts="a semantic or hybrid query has at most 8 search texts; use mode:lexical for more"
  /** Nine search texts, of which only the last has a word of the corpus. */
  private val NineTexts="u1 OR u2 OR u3 OR u4 OR u5 OR u6 OR u7 OR u8 OR deploy"
  /** Key, type, title, and the angle of the title's vector from the query vector. */
  private val published=Vector(("p:alpha","decision","Rollback of a failed deploy",0.1),("p:bravo","fact","Staging hosts",0.2),("p:charlie","fact","Deploy checklist and the flake lock",0.3))
  private val unpublished=("p:delta","fact","Unpublished deploy note",0.4)
  private def document(docType:String,title:String):String=
    s"""{"title":"$title","description":"d","fields":{},"type":"$docType","status":"actual","importance":"low","human-attention":"cleared","links":[],"tags":["ops"]}"""
  private val titles=published.map((_,_,title,angle)=>title->List(math.cos(angle),math.sin(angle),0.0)).toMap
  private def embedding(answer:String=>IO[List[Double]]):EmbeddingClient=new EmbeddingClient {
    def documents(text:List[String]):IO[List[List[Double]]]=IO.pure(text.map(titles.getOrElse(_,Apart)))
    def query(text:String):IO[List[Double]]=answer(text)
  }

  /** The query embeddings of the configured server: the texts it was asked for, in order; what each call does between
    * being asked and answering (`during`); and the texts whose call fails with the provider's text (`failing`). */
  private final class QueryEmbeddings {
    val asked=new ConcurrentLinkedQueue[String]
    /** `asked <text>` when a call begins, `answered <text>` when it ends, in the order they happen. */
    val events=new ConcurrentLinkedQueue[String]
    val during=new AtomicReference[String=>IO[Unit]](_=>IO.unit)
    val failing=new AtomicReference[Set[String]](Set.empty)
    def query(text:String):IO[List[Double]]=IO { asked.add(text); events.add("asked "+text) } *> IO.defer(during.get()(text)) *> IO { events.add("answered "+text) } *>
      IO.defer(if(failing.get()(text)) IO.raiseError(RetrievalError("model-http",ProviderCanary)) else IO.pure(Towards))
  }
  /** The three servers, and the query embeddings of the configured one. */
  private final case class Servers(lexical:Http,configured:Http,failing:Http,embeddings:QueryEmbeddings)
  private def temporary:Resource[IO,Path]=Resource.make(IO.blocking(Files.createTempDirectory("haystack-find-http-"))) { dir=>IO.blocking {
    val paths=Files.walk(dir);try paths.iterator.asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)) finally paths.close()
  }}
  private def servers:Resource[IO,Servers]=for {
    dir<-temporary
    store<-adapter.store
    // Two storages over the one store: the server with an embedding profile, which writes, and the lexical-only one.
    profiled=store.open(policy,profile,IndexingPolicy.defaults)
    unprofiled=store.open(policy,None,IndexingPolicy.defaults)
    (auth,hub,accounts,configured,failing,lexical,embeddings,service)<-Resource.eval(for {
      _<-profiled.migrate(TestSupport.Activity)
      auth=Auth.load(config(dir))
      hub<-LiveHub.create
      accounts=new AccountService(ponygirls.auth.UnitsOpen.counted(profiled.accounts),()=>auth,imperative)
      embeddings=new QueryEmbeddings
      configured=new HaystackRetrieval(policy,profile,profiled.index,profiled.background,Some(embedding(embeddings.query)),4)
      failing=new HaystackRetrieval(policy,profile,profiled.index,profiled.background,Some(embedding(_=>IO.raiseError(RetrievalError("model-http",ProviderCanary)))),4)
      lexical=new HaystackRetrieval(policy,None,unprofiled.index,unprofiled.background,None,4)
      repository=profiled.items
      _<-profiled.initializeProjection
      commit=(record:(String,String,String,Double),second:Int)=>repository.commit(TestSupport.op(record._1,document=document(record._2,record._3)),TestSupport.Bot,TestSupport.Now.plusSeconds(second.toLong)).void
      _<-published.zipWithIndex.traverse_((record,index)=>commit(record,index+1))
      _<-configured.worker(_=>IO.unit).get.once.iterateWhile(identity)
      // Committed and queued after the worker ran: never published.
      _<-commit(unpublished,published.length+1)
    } yield (auth,hub,accounts,configured,failing,lexical,embeddings,TestItems(repository)))
    http=(binding:HaystackRetrieval)=>TestQueries.serving(binding,()=>auth,service,hub,accounts)
    lexicalHttp<-http(lexical)
    configuredHttp<-http(configured)
    failingHttp<-http(failing)
  } yield Servers(lexicalHttp,configuredHttp,failingHttp,embeddings)
  private val surface=new Fixture[Servers]("three find servers over one store") {
    private var allocated=Option.empty[(Servers,IO[Unit])]
    def apply():Servers=allocated.fold(fail("servers were not started"))(_._1)
    override def beforeAll():Unit=allocated=Some(run(servers.allocated))
    override def afterAll():Unit=allocated.foreach(value=>run(value._2))
  }
  override def munitFixtures=List(surface)

  // Both DTOs start with query; omit every field after that one.
  private val queryOnly=ponygirls.wire.Ueba.encode(api.QueryRequest.codecUeba,api.QueryRequest("deploy",0)).dropRight(Integer.BYTES)
  private def request(path:String,body:Json|Array[Byte],bearer:Boolean):Request[IO]={
    val headers=List(Header.Raw(CIString("Host"),"ts.test:8445"),ApiClient.accept,ApiClient.contentType)++Option.when(bearer)(Header.Raw(CIString("Authorization"),"Bearer "+BotToken))
    val bytes=body match {
      case json:Json=>ApiClient.bytes(path,json)
      case raw:Array[Byte]=>raw
    }
    headers.foldLeft(Request[IO](Method.POST,Uri.unsafeFromString(path)).withEntity(bytes))((request,header)=>request.putHeaders(header))
  }
  private def post(http:Http,path:String,body:Json|Array[Byte],bearer:Boolean=true):(Status,Json)=run(for {
    ws<-WebSocketBuilder2[IO]
    response<-http.routes(ws).orNotFound(request(path,body,bearer))
    result<-ApiClient.read(path,response)
  } yield (response.status,result))
  private val Newest=api.SearchSort("modified-at","desc")
  private def find(http:Http,query:String,limit:Int=20,cursor:Option[String]=None,sort:api.SearchSort=Newest,preferRelevance:Boolean=true,evidence:Boolean=false):(Status,Json)=
    post(http,"/api/v1/find",Wire.encode(api.FindRequest.codecJson,api.FindRequest(query,limit,cursor,sort,preferRelevance,evidence)))
  private def found(result:(Status,Json)):api.FindResult={
    assertEquals(result._1,Status.Ok,result._2.noSpaces)
    Wire.decode(api.FindResult.codecJson,result._2)
  }
  private def refused(result:(Status,Json),status:Status):api.Failure={
    assertEquals(result._1,status,result._2.noSpaces)
    assert(!result._2.noSpaces.contains(ProviderCanary))
    Wire.decode(api.Failure.codecJson,result._2)
  }
  private def unavailable(result:(Status,Json)):String={
    val failure=refused(result,Status.ServiceUnavailable)
    assertEquals((failure.code,failure.spans),("unavailable",Nil))
    failure.message
  }
  private def invalid(result:(Status,Json)):List[api.Span]={
    val failure=refused(result,Status.BadRequest)
    assertEquals(failure.code,"invalid-query")
    failure.spans
  }
  private def code(result:(Status,Json),status:Status):String=refused(result,status).code
  private def scored(result:api.FindResult):List[(String,Option[String])]=result.records.map(record=>record.summary.key->record.score)
  /** What an answer says of its mode. */
  private def answered(result:api.FindResult):(Option[api.RetrievalMode],Boolean,Option[String],Option[Int])=(result.mode,result.defaulted,result.fallbackReason,result.nearestPerText)
  private def analyze(http:Http,query:String):api.AnalyzeResult={
    val (status,body)=post(http,"/api/v1/find-analyze",Wire.encode(api.QueryRequest.codecJson,api.QueryRequest(query,0)))
    assertEquals(status,Status.Ok,body.noSpaces)
    Wire.decode(api.AnalyzeResult.codecJson,body)
  }
  /** The texts the configured server's embedding client is asked for while `body` runs. */
  private def embeddedDuring(body: =>Any):List[String]={
    surface().embeddings.asked.clear()
    body
    surface().embeddings.asked.asScala.toList
  }
  private val ByWords=List("p:delta"->Some(Rank1),"p:charlie"->Some(Rank1),"p:alpha"->Some(Rank1))
  private val ByEither=List("p:alpha"->Some(WordsAndRank1),"p:charlie"->Some(WordsAndRank3),"p:delta"->Some(Rank1),"p:bravo"->Some(Rank2))
  private val ByMeaning=List("p:alpha"->Some(Rank1),"p:bravo"->Some(Rank2),"p:charlie"->Some(Rank3))

  check("W1: without a directive the answer is hybrid where the server offers it, and lexical with the reason where it does not or the query embedding fails") {
    val hybrid=found(find(surface().configured,"deploy"))
    assertEquals((answered(hybrid),scored(hybrid)),((Some(api.RetrievalMode.Hybrid),true,None,Some(100)),ByEither))
    assertEquals((hybrid.relevanceOrdered,hybrid.total,hybrid.pending,hybrid.cursor),(true,Some(4L),1L,None))
    for((http,reason)<-List(surface().lexical->NotConfigured,surface().failing->EmbeddingFailed)) {
      val result=find(http,"deploy")
      assert(!result._2.noSpaces.contains(ProviderCanary))
      val lexical=found(result)
      assertEquals((answered(lexical),scored(lexical)),((Some(api.RetrievalMode.Lexical),true,Some(reason),None),ByWords))
      assertEquals((lexical.relevanceOrdered,lexical.total,lexical.pending),(true,Some(3L),0L))
    }
  }
  check("W1: nine search texts without a directive are answered lexically with the reason by a lexical-only server, and refused where the answer would be hybrid") {
    val lexical=found(find(surface().lexical,NineTexts))
    assertEquals((answered(lexical),scored(lexical)),((Some(api.RetrievalMode.Lexical),true,Some(NotConfigured),None),ByWords))
    assertEquals(invalid(find(surface().configured,NineTexts)),List(api.Span(TooManyTexts,48,54)))
    assertEquals(invalid(find(surface().failing,NineTexts)),List(api.Span(TooManyTexts,48,54)))
    assertEquals(scored(found(find(surface().configured,s"mode:lexical ($NineTexts)"))),ByWords)
  }
  check("W1: a defaulted hybrid whose embedding fails on the second of two search texts is answered lexically with the fixed reason; a directive is refused") {
    val twoTexts="(rollback deploy) OR \"flake lock\""
    surface().embeddings.failing.set(Set("flake lock"))
    try {
      val asked=embeddedDuring {
        val result=find(surface().configured,twoTexts)
        assert(!result._2.noSpaces.contains(ProviderCanary))
        val lexical=found(result)
        assertEquals((answered(lexical),scored(lexical)),((Some(api.RetrievalMode.Lexical),true,Some(EmbeddingFailed),None),List("p:charlie"->Some(Rank1),"p:alpha"->Some(Rank1))))
        assertEquals((lexical.total,lexical.pending),(Some(2L),0L))
      }
      assertEquals(asked,List("rollback deploy","flake lock"))
      assertEquals(unavailable(find(surface().configured,s"mode:hybrid ($twoTexts)")),EmbeddingFailed)
    } finally surface().embeddings.failing.set(Set.empty)
    assertEquals(answered(found(find(surface().configured,twoTexts))),(Some(api.RetrievalMode.Hybrid),true,None,Some(100)))
  }
  check("a failed first embedding stops the batch and the resumed lexical page asks for no embeddings after recovery") {
    val query="deploy OR staging OR rollback"
    val embeddings=surface().embeddings
    embeddings.failing.set(Set("deploy"))
    val first=try {
      embeddings.asked.clear()
      val result=found(find(surface().configured,query,limit=2))
      assertEquals(embeddings.asked.asScala.toList,List("deploy"))
      result
    } finally embeddings.failing.set(Set.empty)
    assert(first.cursor.nonEmpty)
    val resumed=found(find(surface().configured,query,limit=2,cursor=first.cursor))
    assertEquals(embeddings.asked.asScala.toList,List("deploy"))
    val lexical=found(find(surface().configured,"mode:lexical ("+query+")"))
    assertEquals(scored(first)++scored(resumed),scored(lexical))
    assertEquals(answered(resumed),answered(first))
  }
  check("W2: a directive is served in its mode or refused with the fixed message, never answered in another mode and never with the provider's text") {
    val semantic=found(find(surface().configured,"mode:semantic deploy"))
    assertEquals((answered(semantic),scored(semantic)),((Some(api.RetrievalMode.Semantic),false,None,Some(100)),ByMeaning))
    assertEquals((semantic.total,semantic.pending),(Some(3L),1L))
    val hybrid=found(find(surface().configured,"MODE:Hybrid deploy"))
    assertEquals((answered(hybrid),scored(hybrid)),((Some(api.RetrievalMode.Hybrid),false,None,Some(100)),ByEither))
    for(http<-List(surface().lexical,surface().configured,surface().failing)) {
      val lexical=found(find(http,"deploy mode:lexical"))
      assertEquals((answered(lexical),scored(lexical),lexical.pending),((Some(api.RetrievalMode.Lexical),false,None,None),ByWords,0L))
    }
    for(query<-List("mode:semantic deploy","mode:hybrid deploy")) {
      assertEquals(unavailable(find(surface().lexical,query)),NotConfigured,query)
      assertEquals(unavailable(find(surface().failing,query)),EmbeddingFailed,query)
    }
  }
  check("W3: a query without search text has no mode and embeds nothing, with and without a directive") {
    val asked=embeddedDuring {
      for(http<-List(surface().lexical,surface().configured,surface().failing);query<-List("type:decision","mode:semantic type:decision","mode:hybrid NOT deploy","")) {
        val result=found(find(http,query))
        assertEquals((answered(result),result.relevanceOrdered,result.total,result.pending),((None,false,None,None),false,None,0L),query)
        assertEquals(result.records.flatMap(_.score),Nil,query)
      }
      assertEquals(found(find(surface().configured,"mode:semantic type:decision")).records.map(_.summary.key),List("p:alpha"))
      assertEquals(found(find(surface().configured,"")).records.map(_.summary.key),List("p:delta","p:charlie","p:bravo","p:alpha"))
    }
    assertEquals(asked,Nil)
  }
  check("W4: one query embedding for each distinct embedding text, in the order of the search texts") {
    assertEquals(embeddedDuring(found(find(surface().configured,"rollback of a failed deploy"))),List("rollback of a failed deploy"))
    assertEquals(embeddedDuring(found(find(surface().configured,"(rollback deploy) OR \"flake lock\""))),List("rollback deploy","flake lock"))
    assertEquals(embeddedDuring(found(find(surface().configured,"mode:semantic ((\"flake lock\" type:fact) OR (rollback type:decision) OR (\"flake lock\" tag:ops))"))),List("flake lock","rollback"))
    assertEquals(embeddedDuring(found(find(surface().configured,"(deploy type:fact) OR (deploy type:decision)"))),List("deploy"))
    assertEquals(embeddedDuring(found(find(surface().configured,"mode:lexical rollback of a failed deploy"))),Nil)
    assertEquals(embeddedDuring(found(find(surface().configured,"type:fact Deploy   \"flake  lock\" checklist"))),List("Deploy flake  lock checklist"))
  }
  check("W4: the query embeddings are asked for one after the other: the second call begins only when the first has answered") {
    val embeddings=surface().embeddings
    val observed=run(for {
      held<-Deferred[IO,Unit];release<-Deferred[IO,Unit]
      _<-IO { embeddings.asked.clear(); embeddings.events.clear(); embeddings.during.set(text=>if(text=="rollback deploy") held.complete(()).void *> release.get else IO.unit) }
      answer<-(for {
        ws<-Resource.eval(WebSocketBuilder2[IO])
        body=Wire.encode(api.FindRequest.codecJson,api.FindRequest("(rollback deploy) OR \"flake lock\"",20,None,Newest,true,false))
        answering<-surface().configured.routes(ws).orNotFound(request("/api/v1/find",body,bearer=true)).background
        // On every exit, and before the request's fiber is ended: a wait that times out leaves no call held.
        _<-Resource.onFinalize(release.complete(()).void)
      } yield answering).use { answering=>for {
        _<-held.get.timeout(5.seconds)
        // The first call is held: time for a second call to begin, if one were made beside it.
        _<-IO.sleep(500.millis)
        whileHeld<-IO(embeddings.asked.asScala.toList)
        _<-release.complete(())
        response<-answering.flatMap(_.embedNever).timeout(10.seconds)
      } yield (whileHeld,response.status) }.guarantee(IO(embeddings.during.set(_=>IO.unit)))
    } yield answer)
    assertEquals(observed,(List("rollback deploy"),Status.Ok))
    assertEquals(embeddings.events.asScala.toList,List("asked rollback deploy","answered rollback deploy","asked flake lock","answered flake lock"))
  }
  check("W5: a cursor is answered in its mode or refused, never in another mode, and a defaulted lexical answer repeats its reason") {
    val first=found(find(surface().configured,"deploy",limit=1))
    assertEquals((scored(first),first.total),(ByEither.take(1),Some(4L)))
    val cursor=first.cursor.getOrElse(fail("a first page of four records has a cursor"))
    val second=found(find(surface().configured,"deploy",limit=1,cursor=Some(cursor)))
    assertEquals((answered(second),scored(second),second.total),((Some(api.RetrievalMode.Hybrid),true,None,Some(100)),ByEither.slice(1,2),Some(4L)))
    assertEquals(unavailable(find(surface().lexical,"deploy",limit=1,cursor=Some(cursor))),NotConfigured)
    assertEquals(unavailable(find(surface().failing,"deploy",limit=1,cursor=Some(cursor))),EmbeddingFailed)
    for((http,reason)<-List(surface().lexical->NotConfigured,surface().failing->EmbeddingFailed)) {
      val defaulted=found(find(http,"deploy",limit=2))
      assertEquals((answered(defaulted),scored(defaulted)),((Some(api.RetrievalMode.Lexical),true,Some(reason),None),ByWords.take(2)))
      // The reason travels in the cursor: every server answers the next page lexically and repeats it.
      for(next<-List(surface().lexical,surface().configured,surface().failing)) {
        val rest=found(find(next,"deploy",limit=2,cursor=defaulted.cursor))
        assertEquals((answered(rest),scored(rest),rest.cursor),((Some(api.RetrievalMode.Lexical),true,Some(reason),None),ByWords.drop(2),None))
      }
    }
  }
  check("W5: a cursor that contradicts the directive, or belongs to another request, is invalid-cursor; a query with a directive and no search text continues its cursor") {
    val semantic=found(find(surface().configured,"mode:semantic deploy",limit=1)).cursor
    assertEquals(scored(found(find(surface().configured,"mode:semantic deploy",limit=1,cursor=semantic))),ByMeaning.slice(1,2))
    for(query<-List("mode:hybrid deploy","mode:lexical deploy","deploy","mode:semantic  deploy"))
      assertEquals(code(find(surface().configured,query,limit=1,cursor=semantic),Status.BadRequest),"invalid-cursor",query)
    assertEquals(code(find(surface().configured,"mode:semantic deploy",limit=2,cursor=semantic),Status.BadRequest),"invalid-cursor")
    assertEquals(code(find(surface().configured,"mode:semantic deploy",limit=1,cursor=semantic,preferRelevance=false),Status.BadRequest),"invalid-cursor")
    assertEquals(code(find(surface().configured,"mode:semantic deploy",limit=1,cursor=semantic,sort=api.SearchSort("title","asc")),Status.BadRequest),"invalid-cursor")
    assertEquals(scored(found(find(surface().configured,"mode:semantic deploy",limit=1,cursor=semantic,evidence=true))),ByMeaning.slice(1,2))
    val browse=found(find(surface().configured,"mode:semantic type:fact",limit=2))
    assertEquals((browse.records.map(_.summary.key),answered(browse)),(List("p:delta","p:charlie"),(None,false,None,None)))
    assertEquals(found(find(surface().configured,"mode:semantic type:fact",limit=2,cursor=browse.cursor)).records.map(_.summary.key),List("p:bravo"))
    val searched=post(surface().configured,"/api/v1/search",Wire.encode(api.SearchRequest.codecJson,api.SearchRequest("type:fact",None,2,browse.cursor,Newest)))
    assertEquals(code(searched,Status.BadRequest),"invalid-cursor")
  }
  check("W6: an invalid query is refused with its spans, the directive's diagnostics and the bounds of a semantic query among them") {
    assertEquals(invalid(find(surface().configured,"deploy mode:fast")),List(api.Span("mode must be lexical, semantic, or hybrid",12,16)))
    assertEquals(invalid(find(surface().configured,"(deploy mode:lexical)")),List(api.Span("mode directive must be at the top level of the query",8,20)))
    assertEquals(invalid(find(surface().configured,"mode:lexical deploy mode:hybrid")),List(api.Span("mode directive given twice",20,31)))
    assertEquals(invalid(find(surface().lexical,"(a)mode:lexical")),List(api.Span("mode directive must be separated from other terms by spaces",3,15)))
    assertEquals(invalid(find(surface().configured,"tag: mode:lexical")),List(api.Span("missing value for 'tag:'",0,4)))
    assertEquals(invalid(find(surface().configured,"foo:bar deploy")),List(api.Span("unknown attribute 'foo'",0,7)))
    assertEquals(invalid(find(surface().configured,"! \"open")),List(api.Span("unexpected '!'",0,1),api.Span("unterminated quoted string",2,7)))
    val long="type:fact "+"x"*2049
    assertEquals(invalid(find(surface().configured,long)),List(api.Span("a search text of a semantic or hybrid query has at most 2048 characters; use mode:lexical for a longer one",10,2059)))
    assertEquals(found(find(surface().lexical,long)).records,Nil)
    assertEquals(invalid(find(surface().lexical,"mode:semantic ("+NineTexts+")")),List(api.Span(TooManyTexts,63,69)))
  }
  check("W6: an invalid cursor, an envelope outside its bounds and a caller without credentials are refused, in the order envelope, query, cursor, mode") {
    assertEquals(code(find(surface().configured,"deploy",cursor=Some("garbage")),Status.BadRequest),"invalid-cursor")
    assertEquals(code(find(surface().configured,"type:fact",cursor=Some("")),Status.BadRequest),"invalid-cursor")
    for(limit<-List(0,101,-1)) assertEquals(code(find(surface().configured,"deploy",limit=limit),Status.BadRequest),"bad-envelope",limit)
    assertEquals(found(find(surface().configured,"deploy",limit=100)).records.length,4)
    assertEquals(code(find(surface().configured,"deploy",sort=api.SearchSort("size","asc")),Status.BadRequest),"bad-envelope")
    assertEquals(code(find(surface().configured,"deploy",sort=api.SearchSort("title","up")),Status.BadRequest),"bad-envelope")
    assertEquals(code(post(surface().configured,"/api/v1/find",queryOnly),Status.BadRequest),"bad-envelope")
    assertEquals(code(post(surface().configured,"/api/v1/find?limit=1",Wire.encode(api.FindRequest.codecJson,api.FindRequest("deploy",20,None,Newest,true,false))),Status.BadRequest),"bad-envelope")
    assertEquals(code(post(surface().configured,"/api/v1/find",Wire.encode(api.FindRequest.codecJson,api.FindRequest("deploy",20,None,Newest,true,false)),bearer=false),Status.Unauthorized),"unauthorized")
    assertEquals(code(find(surface().configured,"mode:fast",limit=0,cursor=Some("garbage")),Status.BadRequest),"bad-envelope")
    assertEquals(code(find(surface().configured,"mode:fast",cursor=Some("garbage")),Status.BadRequest),"invalid-query")
    assertEquals(code(find(surface().lexical,"mode:semantic deploy",cursor=Some("garbage")),Status.BadRequest),"invalid-cursor")
  }
  check("W6: a request that is refused before the vectors are asked for makes no embedding call") {
    val asked=embeddedDuring {
      val first=found(find(surface().lexical,"deploy",limit=1)).cursor
      assertEquals(invalid(find(surface().configured,"deploy mode:fast")).map(_.message),List("mode must be lexical, semantic, or hybrid"))
      assertEquals(invalid(find(surface().configured,"deploy (rollback")).map(_.message),List("unclosed parenthesis"))
      assertEquals(code(find(surface().configured,"deploy",cursor=Some("garbage")),Status.BadRequest),"invalid-cursor")
      assertEquals(code(find(surface().configured,"mode:hybrid deploy",limit=1,cursor=first),Status.BadRequest),"invalid-cursor")
      assertEquals(code(find(surface().configured,"deploy",limit=0),Status.BadRequest),"bad-envelope")
      assertEquals(code(find(surface().configured,"deploy",sort=api.SearchSort("size","asc")),Status.BadRequest),"bad-envelope")
      assertEquals(code(post(surface().configured,"/api/v1/find",queryOnly),Status.BadRequest),"bad-envelope")
      assertEquals(code(post(surface().configured,"/api/v1/find",Wire.encode(api.FindRequest.codecJson,api.FindRequest("deploy",20,None,Newest,true,false)),bearer=false),Status.Unauthorized),"unauthorized")
      assertEquals(invalid(find(surface().configured,NineTexts)).map(_.message),List(TooManyTexts))
    }
    assertEquals(asked,Nil)
  }
  check("W7: every member of an answer through the generated codec, with evidence") {
    val (status,body)=find(surface().configured,"deploy",evidence=true)
    val result=found(status->body)
    val title=api.FindEvidence(api.FindEvidenceKind.Meaning,"title","/title",1,"Rollback of a failed deploy",false,false,Nil)
    assertEquals(result.records.head,api.FindRecord(
      api.Summary("p:alpha","p","alpha",1,"Rollback of a failed deploy","decision","actual","low","cleared",List("ops"),"2026-10-07T18:00:01Z","bot"),
      Some(WordsAndRank1),Some(api.FindDescription("d",false)),
      List(api.FindEvidence(api.FindEvidenceKind.Words,"title","/title",1,"Rollback of a failed deploy",false,false,List(api.FindMark(21,27))),title)))
    assertEquals(result.records.map(record=>record.summary.key->record.evidence.map(_.kind)),List(
      "p:alpha"->List(api.FindEvidenceKind.Words,api.FindEvidenceKind.Meaning),"p:charlie"->List(api.FindEvidenceKind.Words,api.FindEvidenceKind.Meaning),
      "p:delta"->List(api.FindEvidenceKind.Words),"p:bravo"->List(api.FindEvidenceKind.Meaning)))
    assertEquals(result.records.map(_.description).distinct,List(Some(api.FindDescription("d",false))))
    assertEquals((result.cursor,result.mode,result.defaulted,result.fallbackReason,result.relevanceOrdered,result.total,result.nearestPerText,result.pending),
      (None,Some(api.RetrievalMode.Hybrid),true,None,true,Some(4L),Some(100),1L))
    // The JSON forms of the generated codec: a 64-bit number is a decimal string, an absent optional is null.
    val members=body.hcursor
    assertEquals((members.get[Json]("total"),members.get[Json]("pending"),members.get[Json]("mode"),members.get[Json]("cursor"),members.get[Json]("fallbackReason"),members.get[Json]("nearestPerText")),
      (Right(Json.fromString("4")),Right(Json.fromString("1")),Right(Json.fromString("Hybrid")),Right(Json.Null),Right(Json.Null),Right(Json.fromInt(100))))
    assertEquals(members.downField("records").downArray.downField("evidence").downArray.get[Json]("kind"),Right(Json.fromString("Words")))
    assertEquals(body.asObject.map(_.keys.toList),Some(List("records","cursor","mode","defaulted","fallbackReason","relevanceOrdered","total","nearestPerText","pending")))
  }
  check("W7: without evidence a record carries neither a description nor entries; a column-ordered answer carries no score and no total") {
    val plain=found(find(surface().configured,"deploy"))
    assertEquals((plain.records.flatMap(_.description),plain.records.flatMap(_.evidence),scored(plain)),(Nil,Nil,ByEither))
    val (status,body)=find(surface().configured,"deploy",limit=3,sort=api.SearchSort("title","asc"),preferRelevance=false,evidence=true)
    val byTitle=found(status->body)
    assertEquals(scored(byTitle),List("p:charlie"->None,"p:alpha"->None,"p:bravo"->None))
    assertEquals((byTitle.relevanceOrdered,byTitle.total,byTitle.mode,byTitle.nearestPerText,byTitle.pending,byTitle.cursor.nonEmpty),(false,None,Some(api.RetrievalMode.Hybrid),Some(100),1L,true))
    assertEquals((body.hcursor.get[Json]("total"),body.hcursor.downField("records").downArray.get[Json]("score")),(Right(Json.Null),Right(Json.Null)))
    assertEquals(scored(found(find(surface().configured,"deploy",limit=3,cursor=byTitle.cursor,sort=api.SearchSort("title","asc"),preferRelevance=false))),List("p:delta"->None))
    val lexical=found(find(surface().lexical,"deploy",evidence=true))
    assertEquals(lexical.records.map(_.evidence.map(entry=>(entry.kind,entry.field,entry.revision))).distinct,List(List((api.FindEvidenceKind.Words,"title",1))))
  }

  check("L4: find-analyze answers the diagnostics of the unified language with their spans, and nothing for a valid query") {
    val asked=embeddedDuring {
      for(http<-List(surface().lexical,surface().configured,surface().failing);query<-List("mode:semantic deploy","deploy MODE:Hybrid type:fact","mode:lexical","","type:decision \"flake lock\"",NineTexts,"x"*2049))
        assertEquals(analyze(http,query),api.AnalyzeResult(true,Nil),query)
      val refusals=List(
        "deploy mode:fast"->List(api.Span("mode must be lexical, semantic, or hybrid",12,16)),
        "mode: lexical deploy"->List(api.Span("mode must be lexical, semantic, or hybrid",0,5)),
        "NOT mode:lexical deploy"->List(api.Span("mode directive must be at the top level of the query",4,16)),
        "mode:lexical a OR b"->List(api.Span("mode directive must be at the top level of the query",0,12)),
        "mode:semantic(deploy)"->List(api.Span("mode directive must be separated from other terms by spaces",0,13)),
        "mode:lexical deploy mode:hybrid"->List(api.Span("mode directive given twice",20,31)),
        "tag: mode:lexical"->List(api.Span("missing value for 'tag:'",0,4)),
        "foo:bar"->List(api.Span("unknown attribute 'foo'",0,7)),
        "(deploy"->List(api.Span("unclosed parenthesis",0,1)),
        "! \"open"->List(api.Span("unexpected '!'",0,1),api.Span("unterminated quoted string",2,7)))
      for((query,spans)<-refusals) assertEquals(analyze(surface().configured,query),api.AnalyzeResult(false,spans),query)
    }
    assertEquals(asked,Nil)
    val anonymous=post(surface().configured,"/api/v1/find-analyze",Wire.encode(api.QueryRequest.codecJson,api.QueryRequest("deploy",0)),bearer=false)
    assertEquals(code(anonymous,Status.Unauthorized),"unauthorized")
    assertEquals(code(post(surface().configured,"/api/v1/find-analyze",queryOnly),Status.BadRequest),"bad-envelope")
  }
  check("L3: the analysis of the language of search answers a mode token as before") {
    val (status,body)=post(surface().configured,"/api/v1/query/analyze",Wire.encode(api.QueryRequest.codecJson,api.QueryRequest("mode:lexical deploy",0)))
    assertEquals((status,Wire.decode(api.AnalyzeResult.codecJson,body)),(Status.Ok,api.AnalyzeResult(false,List(api.Span("unknown attribute 'mode'",0,12)))))
    val searched=post(surface().configured,"/api/v1/search",Wire.encode(api.SearchRequest.codecJson,api.SearchRequest("mode:lexical deploy",None,20,None,Newest)))
    assertEquals(invalid(searched),List(api.Span("unknown attribute 'mode'",0,12)))
  }
  check("R38: the identity is checked again before delivery: a bearer revoked while the find's read is held gets 401 and no result") { directory { dir=>
    val auth=Auth.load(passwordConfig(dir))
    val secret="synthetic-private-find-canary"
    val body=Wire.encode(api.FindRequest.codecJson,api.FindRequest("mode:lexical synthetic",20,None,Newest,true,true))
    run(adapter.store.use { store=>for {
      server<-ServerUnderTest.start(store,auth,imperative)
      accounts=server.accounts
      signed<-signIn(accounts,"alice",AlicePassword,None)
      owner<-accounts.resolve(RequestHeaders("ts.test:8445",cookie=Vector("__Host-haystack="+signed.session.secret)))
      issued<-accounts.issue(owner,"held find",Vector("api"),Vector(ponygirls.auth.AccountJson.actor("alice")))
      repo=server.storage.items
      _<-repo.commit(TestSupport.op("p:private",document=TestSupport.doc(secret)),TestSupport.Bot,TestSupport.Now)
      entered<-Deferred[IO,Unit];release<-Deferred[IO,Unit]
      delayed=new ItemRepository {
        export repo.{current,revision,history,allCurrent,commit}
        def find(input:haystack.query.FindInput):IO[haystack.query.FindPage]=repo.find(input).flatTap(_=>entered.complete(()).void *> release.get)
      }
      ws<-WebSocketBuilder2[IO]
      asked=ApiClient.request(Request[IO](Method.POST,Uri.unsafeFromString("/api/v1/find")),Some(body)).putHeaders(Header.Raw(CIString("Host"),"ts.test:8445"),Header.Raw(CIString("Authorization"),"Bearer "+issued.secret))
      // While the bearer stands, the same request delivers the record.
      delivered<-server.http.routes(ws).orNotFound(asked)
      shown<-ApiClient.text("/api/v1/find",delivered)
      _=assertEquals((delivered.status,shown.contains(secret)),(Status.Ok,true))
      (response,text)<-(for {
        held<-server.routes(TestItems(delayed),server.retrieval).routes(ws).orNotFound(asked).background
        // On every exit, and before the request's fiber is ended: a wait that times out or a revocation that fails leaves no find held.
        _<-Resource.onFinalize(release.complete(()).void)
      } yield held).use { held=>for {
        _<-entered.get.timeout(2.seconds)
        _<-accounts.revoke(owner,issued.token.id,Vector(ponygirls.auth.AccountJson.actor("alice")))
        _<-release.complete(())
        response<-held.flatMap(_.embedNever).timeout(5.seconds)
        text<-ApiClient.text("/api/v1/find",response)
      } yield (response,text) }
    } yield {
      assertEquals(response.status,Status.Unauthorized)
      assert(!text.contains(secret))
      assertEquals(Wire.decode(api.Failure.codecJson,io.circe.parser.parse(text).fold(throw _,identity)).code,"unauthorized")
    } })
  } }
  check("R38: the access-log rows of the two routes carry their own labels") {
    def route(path:String,body:Json):String={
      val output=new ByteArrayOutputStream();val original=System.out
      System.setOut(new PrintStream(output,true,UTF_8))
      val status=try post(surface().configured,path,body)._1 finally System.setOut(original)
      assertEquals(status,Status.Ok)
      new String(output.toByteArray,UTF_8).linesIterator.flatMap(line=>io.circe.parser.parse(line).toOption).flatMap(_.hcursor.get[String]("route").toOption).toList match {
        case List(one)=>one
        case other=>fail(s"one access-log row expected for $path, got $other")
      }
    }
    assertEquals(route("/api/v1/find",Wire.encode(api.FindRequest.codecJson,api.FindRequest("type:fact",20,None,Newest,true,false))),"find")
    assertEquals(route("/api/v1/find-analyze",Wire.encode(api.QueryRequest.codecJson,api.QueryRequest("deploy",0))),"find-analyze")
  }
}
class MemoryFindHttpTest extends FindHttpContract(MemoryStorageAdapter)
