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
import java.util.concurrent.{CompletableFuture,CompletionStage,LinkedBlockingQueue,TimeUnit}
import scala.concurrent.duration.*

/** PostgreSQL-only: what the server records of the operations a client sends over the browser's WebSocket and over the
  * MCP endpoint ([[OperationRecord]]), through the production wiring, real frames and real requests. The operation is a
  * semantic search, whose query embedding the case times and ends: the record's clock moves only there. */
final class OperationRecordHttpTest extends munit.FunSuite {
  override val munitTimeout=45.seconds
  private val text="PRIVATE-QUERY-TEXT"
  private val waitSeconds=10L
  /** The query embedding: it takes `takes` on the record's clock, then fails with `failure` or answers. */
  private final class TimedEmbedder(clock: OperationClock) extends Embedder {
    @volatile var takes: FiniteDuration=Duration.Zero
    @volatile var failure: Option[DomainError]=None
    def query(owner: String,text: String): IO[List[Double]] = clock.advance(takes) *> failure.fold(IO.pure(List(1.0,0.0,0.0)))(IO.raiseError)
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.raiseError(new AssertionError("no document embedding"))
  }
  /** A transport's semantic search for `text` by user `a`: the code of the failure it was answered, or `ok`. */
  private final case class Transport(name: String,operation: String,search: () => String)
  /** `secrets`: the session cookie's value and the bearer token the transports present. */
  private final class Served(embedder: TimedEmbedder,log: WorkerLog,val transports: List[Transport],val secrets: List[String]) {
    def lines: List[String] = log.lines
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
      make[Config].fromValue(config)
      make[Client[IO]].fromValue(Client.fromHttpApp[IO](HttpApp.notFound[IO]))
      make[Embedder].fromValue(embedder)
      make[OperationRecord].fromValue(new OperationRecord(log.logger,clock))
    })
    ChronicleInjector().produceGet[RuntimeServices](module).use { services =>
      IO.blocking {
        services.database.initialize()
        services.database.transaction { c =>
          Sql.exec(c,"TRUNCATE ch_sources,ch_revisions,ch_ingest_receipts,ch_jobs,ch_generations,ch_chunks,ch_groups,ch_invites,ch_members,ch_tokens,ponygirls_account_sessions,ch_mutations,ch_collector_progress CASCADE")
          Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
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
            def browser(operation: Operation): Result = {
              val id=UUID.randomUUID()
              socket.sendText(Wire.encode(ClientEnvelope.codecJson,ClientEnvelope(id,operation)).noSpaces,true).get(waitSeconds,TimeUnit.SECONDS)
              val reply=inbox.poll(waitSeconds,TimeUnit.SECONDS)
              assert(reply!=null,"correlated WebSocket response required"); assertEquals(reply.requestId,id)
              reply.result
            }
            def browserSearch(): String = browser(Operation.Search(SearchQuery(text,SearchMode.Semantic,SearchFilter(None,None,None,None,Nil),1,0))) match {
              case Result.Error(failure) => failure.code
              case _: Result.Search => OperationRecord.ok
              case other => fail(s"unexpected answer to Search: ${other.getClass.getSimpleName}")
            }
            def mcpSearch(): String = {
              val call=Json.obj("jsonrpc"->Json.fromString("2.0"),"id"->Json.fromInt(1),"method"->Json.fromString("tools/call"),"params"->Json.obj("name"->Json.fromString("search_sessions"),
                "arguments"->Json.obj("query"->Json.fromString(text),"mode"->Json.fromString("semantic"))))
              val request=HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:${server.address.getPort}/mcp")).header("Content-Type","application/json").header("Accept","application/json, text/event-stream")
                .header("Authorization",s"Bearer $token").timeout(java.time.Duration.ofSeconds(waitSeconds)).POST(HttpRequest.BodyPublishers.ofString(call.noSpaces)).build()
              val response=client.send(request,HttpResponse.BodyHandlers.ofString())
              assertEquals(response.statusCode(),200)
              val result=Wire.parse(response.body()).hcursor.downField("result")
              if(result.get[Boolean]("isError").toOption.contains(true)) Wire.parse(result.downField("content").downN(0).get[String]("text").toOption.get).hcursor.get[String]("code").toOption.get
              else OperationRecord.ok
            }
            try {
              assert(browser(Operation.Hello(List(Wire.versions.current))).isInstanceOf[Result.Hello])
              run(new Served(embedder,log,List(Transport("browser","Search",() => browserSearch()),Transport("mcp","search_sessions",() => mcpSearch())),List(secret,token)))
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
}
