package chronicle

import chronicle.api.*
import cats.effect.IO
import cats.effect.unsafe.implicits.global
import com.comcast.ip4s.*
import distage.*
import io.circe.Json
import org.http4s.{Http as _,*}
import org.http4s.client.Client
import org.http4s.ember.server.EmberServerBuilder
import org.http4s.implicits.*
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse,WebSocket}
import java.util.UUID
import java.util.concurrent.{CompletableFuture,CompletionStage,CountDownLatch,LinkedBlockingQueue,TimeUnit}
import scala.concurrent.duration.*

/** PostgreSQL-only: what the server records of the operations a client sends over the browser's WebSocket and over the
  * MCP endpoint ([[OperationRecord]]), through the production wiring, real frames and real requests. The operation is a
  * semantic search, whose query embedding the case times and ends: the record's clock moves only there. */
final class OperationRecordHttpTest extends munit.FunSuite {
  override val munitTimeout=45.seconds
  private val text="PRIVATE-QUERY-TEXT"
  private val waitSeconds=10L
  private val search=Operation.Search(SearchQuery(text,SearchMode.Semantic,SearchFilter(None,None,None,None,Nil),1,0))
  /** A query embedding that waits until `release`; `entered` says that it waits. */
  private final class Hold { val entered=new CountDownLatch(1); val release=new CountDownLatch(1) }
  /** The query embedding: it waits while a case holds it, takes `takes` on the record's clock, then fails with `failure` or answers. */
  private final class TimedEmbedder(clock: OperationClock) extends Embedder {
    @volatile var takes: FiniteDuration=Duration.Zero
    @volatile var failure: Option[DomainError]=None
    @volatile var hold: Option[Hold]=None
    def query(owner: String,text: String): IO[List[Double]] =
      hold.fold(IO.unit)(held => IO.interruptible { held.entered.countDown(); held.release.await() }) *> clock.advance(takes) *> failure.fold(IO.pure(List(1.0,0.0,0.0)))(IO.raiseError)
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("no document embedding"))
  }
  /** A transport's semantic search for `text` by user `a`: the code of the failure it was answered, or `ok`. */
  private final case class Transport(name: String,operation: String,search: () => String)
  /** The browser's socket of user `a`: a frame sent with its request id, the next answer, and the capacity of its queue of operations. */
  private final case class BrowserSocket(send: Operation => UUID,receive: () => ServerEnvelope,queueCapacity: Int)
  /** `secrets`: the session cookie's value and the bearer token the transports present. `call`: the answer to an MCP
    * `tools/call` of a name with arguments. */
  private final class Served(embedder: TimedEmbedder,log: WorkerLog,val transports: List[Transport],val secrets: List[String],val socket: BrowserSocket,val call: (String,Json) => Json) {
    def lines: List[String] = log.lines
    /** Query embeddings wait from now until the returned hold is released. */
    def hold(): Hold = { val held=new Hold; embedder.takes=Duration.Zero; embedder.failure=None; embedder.hold=Some(held); held }
    /** One search over `transport` that takes `takes` and ends as `failure` says: its answer, and the lines it left. */
    def search(transport: Transport,takes: FiniteDuration,failure: Option[DomainError]): (String,List[String]) = {
      val before=lines.size; embedder.takes=takes; embedder.failure=failure
      val answer=transport.search()
      (answer,lines.drop(before))
    }
  }
  private def withServer(run: Served => Unit): Unit = {
    if(!sys.env.contains("CHRONICLE_TEST_JDBC")) { Check(!sys.env.contains("CHRONICLE_REQUIRE_POSTGRES"),"test","PostgreSQL required"); assume(false,"PostgreSQL explicitly skipped: use scripts/test-postgres.sh") }
    val config=Fixtures.config(); val clock=new OperationClock; val log=new WorkerLog; val embedder=new TimedEmbedder(clock)
    val module=(_root_.chronicle.plugins.ChroniclePlugin: Module).overriddenBy(new ModuleDef {
      make[Config].fromValue(config); make[EmbeddingIdentity].fromValue(ModelFixtures.declared(config))
      make[Client[IO]].fromValue(Client.fromHttpApp[IO](HttpApp.notFound[IO]))
      make[Embedder].fromValue(embedder)
      make[OperationRecord].fromValue(new OperationRecord(log.logger,clock))
    })
    ChronicleInjector().produceGet[RuntimeServices](module).use { services =>
      IO.blocking {
        services.database.initialize()
        services.database.transaction { c =>
          Sql.exec(c,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups,ch_invites,ch_members,ponygirls_account_tokens,ponygirls_account_sessions,ch_mutations,ch_collector_progress CASCADE")
          Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
          PostgresAdapter.unregistered(c,config)
        }
      } *> services.http.accountPlane.use { plane =>
        EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get)
          .withHttpWebSocketApp(ws => services.http.routes(ws,plane).orNotFound).build.use { server => IO.blocking {
            val auth=new Auth(services.database,config); val (_,secret)=Fixtures.signIn(auth,LoginRequest("a","synthetic"))
            val token=auth.mutate(auth.browser(secret),ClientEnvelope(UUID.randomUUID(),Operation.MintToken("operation record",List(Scope.Read)))).asInstanceOf[Result.Token].result.secret.get
            val client=HttpClient.newHttpClient(); val inbox=new LinkedBlockingQueue[ServerEnvelope]()
            val listener=new WebSocket.Listener {
              private val frame=new java.lang.StringBuilder()
              override def onOpen(socket: WebSocket): Unit=socket.request(1)
              override def onText(socket: WebSocket,part: CharSequence,last: Boolean): CompletionStage[?] = {
                frame.append(part)
                if(last) {
                  val message=Wire.decode(ServerEnvelope.codecJson,Wire.parse(frame.toString)); frame.setLength(0)
                  message.result match {
                    case Result.Ping(nonce) => socket.sendText(Wire.encode(ClientEnvelope.codecJson,ClientEnvelope(message.requestId,Operation.Pong(nonce))).noSpaces,true)
                    case _ => inbox.offer(message)
                  }
                }
                socket.request(1); CompletableFuture.completedFuture(null)
              }
            }
            val socket=client.newWebSocketBuilder().header("Origin",config.allowedOrigin).header("Cookie",s"chronicle_session=$secret")
              .buildAsync(URI.create(s"ws://127.0.0.1:${server.address.getPort}/api/ws"),listener).get(waitSeconds,TimeUnit.SECONDS)
            def send(operation: Operation): UUID = {
              val id=UUID.randomUUID()
              socket.sendText(Wire.encode(ClientEnvelope.codecJson,ClientEnvelope(id,operation)).noSpaces,true).get(waitSeconds,TimeUnit.SECONDS)
              id
            }
            def receive(): ServerEnvelope = { val reply=inbox.poll(waitSeconds,TimeUnit.SECONDS); assert(reply!=null,"WebSocket response required"); reply }
            def browser(operation: Operation): Result = { val id=send(operation); val reply=receive(); assertEquals(reply.requestId,id); reply.result }
            def browserSearch(): String = browser(search) match {
              case Result.Error(failure) => failure.code
              case _: Result.Search => OperationRecord.ok
              case other => fail(s"unexpected answer to Search: ${other.getClass.getSimpleName}")
            }
            def mcp(tool: String,arguments: Json): Json = {
              val call=Json.obj("jsonrpc"->Json.fromString("2.0"),"id"->Json.fromInt(1),"method"->Json.fromString("tools/call"),"params"->Json.obj("name"->Json.fromString(tool),"arguments"->arguments))
              val request=HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:${server.address.getPort}/mcp")).header("Content-Type","application/json").header("Accept","application/json, text/event-stream")
                .header("Authorization",s"Bearer $token").timeout(java.time.Duration.ofSeconds(waitSeconds)).POST(HttpRequest.BodyPublishers.ofString(call.noSpaces)).build()
              val response=client.send(request,HttpResponse.BodyHandlers.ofString())
              assertEquals(response.statusCode(),200)
              Wire.parse(response.body())
            }
            def mcpSearch(): String = {
              val result=mcp("search_sessions",Json.obj("query"->Json.fromString(text),"mode"->Json.fromString("semantic"))).hcursor.downField("result")
              if(result.get[Boolean]("isError").toOption.contains(true)) Wire.parse(result.downField("content").downN(0).get[String]("text").toOption.get).hcursor.get[String]("code").toOption.get
              else OperationRecord.ok
            }
            try {
              assert(browser(Operation.Hello(List(Wire.versions.current))).isInstanceOf[Result.Hello])
              run(new Served(embedder,log,List(Transport("browser","Search",() => browserSearch()),Transport("mcp","search_sessions",() => mcpSearch())),List(secret,token),
                BrowserSocket(send,() => receive(),services.http.socketQueueCapacity),mcp))
            } finally { socket.abort(); client.close() }
          }}
      }
    }.unsafeRunSync()
  }
  private def line(transport: Transport,outcome: String,millis: Long): Map[String,String] =
    Map("transport"->transport.name,"operation"->transport.operation,"outcome"->outcome,"millis"->millis.toString,"user"->"a")

  test("an operation that fails is answered its failure and recorded once, with the failure's code and its duration, over the browser socket and over MCP") { withServer { served =>
    served.transports.foreach { transport =>
      val (answer,lines)=served.search(transport,250.millis,Some(DomainError("deadline","synthetic statement deadline exceeded")))
      assertEquals((answer,lines.map(OperationLine.fields)),("deadline",List(line(transport,"deadline",250))),transport.name)
    }
  }}
  test("a successful operation is recorded when it took the threshold and leaves no line when it took a millisecond less, over the browser socket and over MCP") { withServer { served =>
    served.transports.foreach { transport =>
      assertEquals(served.search(transport,OperationRecord.slow-1.milli,None),(OperationRecord.ok,Nil),transport.name)
      val (answer,lines)=served.search(transport,OperationRecord.slow,None)
      assertEquals((answer,lines.map(OperationLine.fields)),(OperationRecord.ok,List(line(transport,"ok",OperationRecord.slow.toMillis))),transport.name)
    }
  }}
  test("a recorded line holds its five fields and nothing of the query's text or of a credential") { withServer { served =>
    served.transports.foreach { transport =>
      served.search(transport,OperationRecord.slow,None); served.search(transport,Duration.Zero,Some(DomainError("invalid",s"$text is not a query")))
    }
    assertEquals(served.lines.size,4)
    served.lines.foreach { recorded =>
      assertEquals(OperationLine.fields(recorded).keySet,Set("transport","operation","outcome","millis","user"),recorded)
      (text :: served.secrets).foreach(hidden => assert(!recorded.contains(hidden),recorded))
    }
  }}
  test("an operation refused because its socket's queue is full is answered unavailable and recorded once; the operations that wait in the queue leave no line while they wait") { withServer { served =>
    val held=served.hold()
    try {
      val running=served.socket.send(search)
      assert(held.entered.await(waitSeconds,TimeUnit.SECONDS),"the first search did not reach its query embedding")
      val waiting=List.fill(served.socket.queueCapacity)(served.socket.send(search))
      val refused=served.socket.send(search)
      assertEquals(served.socket.receive(),ServerEnvelope(refused,Result.Error(Failure("unavailable","socket operation queue is full"))))
      assertEquals(served.lines.map(OperationLine.fields),List(Map("transport"->"browser","operation"->"Search","outcome"->"unavailable","millis"->"0","user"->"a")))
      held.release.countDown()
      (running :: waiting).foreach { id => val answer=served.socket.receive(); assertEquals(answer.requestId,id); assert(answer.result.isInstanceOf[Result.Search],answer.result.getClass.getSimpleName) }
      assertEquals(served.lines.size,1,"the operations that waited ended fast and successfully")
    } finally held.release.countDown()
  }}
  test("an MCP call of a catalog tool with arguments the server refuses is answered -32602 and recorded once as invalid; a call of a name outside the catalog is answered -32602 and leaves no line") { withServer { served =>
    def refusal(answer: Json): (Option[Int],Option[String]) = { val error=answer.hcursor.downField("error"); (error.get[Int]("code").toOption,error.get[String]("message").toOption) }
    val refused=(Some(-32602),Some("Invalid tool name or arguments"))
    assertEquals(refusal(served.call("search_sessions",Json.obj("query"->Json.fromString(text),"mode"->Json.fromString("no-such-mode")))),refused)
    assertEquals(served.lines.map(OperationLine.fields),List(Map("transport"->"mcp","operation"->"search_sessions","outcome"->"invalid","millis"->"0","user"->"a")))
    assertEquals(refusal(served.call(text,Json.obj("query"->Json.fromString(text)))),refused)
    assertEquals(served.lines.size,1,"a name outside the catalog leaves no line")
  }}
  test("the MCP-test operations leave no line: a read and a cancellation of a run that does not exist are answered their failure") { withServer { served =>
    val instance=UUID.randomUUID(); val run=UUID.randomUUID()
    List(Operation.ReadMcpTest(instance,run,0L,1),Operation.CancelMcpTest(instance,run)).foreach { operation =>
      val id=served.socket.send(operation); val answer=served.socket.receive()
      assertEquals(answer.requestId,id)
      assertEquals(answer.result match { case Result.Error(failure) => failure.code; case other => other.getClass.getSimpleName },"mcp-run-uncertain",operation.getClass.getSimpleName)
    }
    assertEquals(served.lines,Nil)
  }}
}
