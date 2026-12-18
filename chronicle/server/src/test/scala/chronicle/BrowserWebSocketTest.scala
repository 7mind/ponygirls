package chronicle

import cats.effect.{IO,Resource,Deferred,Ref}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.api.*
import com.comcast.ip4s.*
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient as JClient,WebSocket}
import java.util.UUID
import java.util.concurrent.{CompletableFuture,CompletionStage,LinkedBlockingQueue,TimeUnit}
import org.http4s.{Message as _,Http as _,*}
import org.http4s.ember.server.EmberServerBuilder
import org.http4s.ember.client.EmberClientBuilder
import org.http4s.implicits.*
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

class BrowserWebSocketTest extends munit.FunSuite {
  override val munitTimeout=90.seconds

  // What the client received, kept only to explain a failure of the Logout case: arrival time, size, request id and
  // result kind of each frame. Never a payload.
  private final case class Frame(arrivedNanos: Long,bytes: Int,requestId: String,kind: String)
  private final class Socket(val ws: WebSocket,val inbox: LinkedBlockingQueue[String],val closed: CompletableFuture[Int],val maximumFrameBytes: java.util.concurrent.atomic.AtomicLong,val frames: java.util.concurrent.ConcurrentLinkedQueue[Frame]) {
    def send(operation: Operation,id: UUID): IO[Unit] = IO.blocking {
      ws.sendText(Wire.encode(ClientEnvelope.codecJson,ClientEnvelope(id,operation)).noSpaces,true).get(5,TimeUnit.SECONDS); ()
    }
    def receive: IO[ServerEnvelope] = IO.blocking {
      val text=inbox.poll(5,TimeUnit.SECONDS)
      assert(text!=null,"missing WebSocket response")
      Wire.decode(ServerEnvelope.codecJson,Wire.parse(text))
    }
    def request(operation: Operation): IO[Result] = IO(UUID.randomUUID()).flatMap(id => send(operation,id) *> receive.map { result => assertEquals(result.requestId,id); result.result })

  }
  private def socket(url: String,config: Config,secret: String): Resource[IO,Socket] = for {
    client <- Resource.make(IO(JClient.newHttpClient()))(c => IO.blocking(c.close()))
    connection <- Resource.make(IO.blocking {
      val inbox=new LinkedBlockingQueue[String]()
      val closed=new CompletableFuture[Int]()
      val maximumFrameBytes=new java.util.concurrent.atomic.AtomicLong(0L)
      val frames=new java.util.concurrent.ConcurrentLinkedQueue[Frame]()
      val listener=new WebSocket.Listener {
        private val text=new java.lang.StringBuilder()
        override def onOpen(ws: WebSocket): Unit=ws.request(1)
        override def onText(ws: WebSocket,part: CharSequence,last: Boolean): CompletionStage[?] = {
          text.append(part)
          if(last) {
            val raw=text.toString; text.setLength(0)
            val size=raw.getBytes(java.nio.charset.StandardCharsets.UTF_8).length
            maximumFrameBytes.accumulateAndGet(size.toLong,(a,b) => a.max(b))
            val json=Wire.parse(raw)
            scala.util.Try(frames.add(Frame(System.nanoTime(),size,json.hcursor.get[String]("requestId").getOrElse("?"),json.hcursor.downField("result").keys.flatMap(_.headOption).getOrElse("?"))))
            if(json.hcursor.downField("result").downField("Ping").succeeded) {
              val envelope=Wire.decode(ServerEnvelope.codecJson,json)
              val nonce=envelope.result.asInstanceOf[Result.Ping].nonce
              ws.sendText(Wire.encode(ClientEnvelope.codecJson,ClientEnvelope(envelope.requestId,Operation.Pong(nonce))).noSpaces,true)
            } else inbox.offer(raw)
          }
          ws.request(1); CompletableFuture.completedFuture(null)
        }
        override def onClose(ws: WebSocket,code: Int,reason: String): CompletionStage[?] = { closed.complete(code); CompletableFuture.completedFuture(null) }
      }
      val ws=client.newWebSocketBuilder().header("Origin",config.allowedOrigin).header("Cookie",s"chronicle_session=$secret")
        .buildAsync(URI.create(url),listener).get(5,TimeUnit.SECONDS)
      new Socket(ws,inbox,closed,maximumFrameBytes,frames)
    })(s => IO(s.ws.abort()))
  } yield connection

  // Production hello and ping schedule; only the session recheck is quickened.
  private val TestLiveness=Http.SocketLiveness.production.copy(tick=100.millis)
  private final case class Fixture(config: Config,db: Database,auth: Auth,app: Application,archive: PostgresArchive,protocol: VersionedWire,wire: McpTestWire,runs: McpTestRuns)
  private def fixture(embedder: Embedder,model: McpTestModel,tools: McpRunTools,wrap: RunAuthorization => RunAuthorization): Resource[IO,Fixture] = for {
    config <- Resource.eval(IO(Fixtures.config()))
    db <- Resource.make(IO.blocking {
      Check(sys.env.contains("CHRONICLE_TEST_JDBC"),"test","PostgreSQL required; use the isolated fixture runner")
      val db=new Database(config,IndexProfileCatalog.current(config))
      db.initialize()
      db.transaction { c =>
        List("/009_transient_security_epoch.sql","/014_renewable_sessions.sql","/020_persistent_sessions.sql").foreach { migration =>
          val stream=getClass.getResourceAsStream(migration)
          Check(stream!=null,"test","security migration missing")
          Using.resource(c.createStatement())(_.execute(Using.resource(scala.io.Source.fromInputStream(stream))(_.mkString)))
        }
        Sql.exec(c,"TRUNCATE ch_sources,ponygirls_account_sessions,ch_groups,ponygirls_account_tokens,ch_mutations,ch_collector_progress CASCADE")
        Sql.exec(c,"UPDATE ch_owner_targets SET profile=?,epoch=0",config.profile)
        PostgresAdapter.unregistered(c,config)
      }
      db
    })(db => IO.blocking(db.close()))
    auth=new Auth(db,config)
    archive=new PostgresArchive(db,config)
    app=TestApplication(archive,archive,new PostgresSearch(db,archive,config),embedder,auth,new PostgresEpochs(db),TestCollectorProgress(new PostgresCollectorProgressStore(db),java.time.Clock.systemUTC()),new PostgresArchiveIndex(db,archive,config),new PostgresActivity(db,java.time.Clock.systemUTC()),new PostgresExpressionHintIndex(db,archive,java.time.Clock.systemUTC()),ModelFixtures.usage(config))
    protocol=new VersionedWire
    wire=new McpTestWire(protocol)
    runs <- McpTestRuns.resource(tools,model,wrap(new PostgresRunAuthorization(db,auth)),new SystemMcpRunClock(java.time.Clock.systemUTC(),cats.effect.Clock[IO]),wire,IO(UUID.randomUUID()))
  } yield Fixture(config,db,auth,app,archive,protocol,wire,runs)

  private def server(fixture: Fixture): Resource[IO,String] = for {
    controls <- BrowserControlAdmission.resource
    snapshots <- SnapshotAdmission.resource(logstage.IzLogger(),SnapshotAdmission.ingestWait)
    rpc=TestApplication.browser(fixture.app,fixture.runs,fixture.wire)
    http=new Http(fixture.config,fixture.auth,fixture.app,fixture.archive,new Mcp(fixture.app,new OperationRecord(logstage.IzLogger(),cats.effect.Clock[IO])),logstage.IzLogger(),Http.WebRoot(None),fixture.protocol,rpc,controls,TestLiveness,snapshots,new PostgresUploads(fixture.db,fixture.config,UploadPolicy.production),new RawStream(fixture.archive,fixture.auth,logstage.IzLogger(),RawStream.Policy.production),new OperationRecord(logstage.IzLogger(),cats.effect.Clock[IO]),ModelFixtures.noModels)
    plane <- http.accountPlane
    server <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withHttpWebSocketApp(ws => http.routes(ws,plane).orNotFound).build
  } yield s"ws://127.0.0.1:${server.address.getPort}/api/ws"

  // Failure-time diagnostic of the Logout case; it runs only when that case fails at or after its Logout was sent.
  private final class LogoutDiagnostic(text: String) extends RuntimeException(text,null,false,false)
  private final class CaseTimes {
    val searchSent=new java.util.concurrent.atomic.AtomicLong(0L)
    val embedderEntered=new java.util.concurrent.atomic.AtomicLong(0L)
    val logoutSent=new java.util.concurrent.atomic.AtomicLong(0L)
    @volatile var logoutId: UUID=null
  }
  private def threadStacks: String = {
    val frameLimit=40
    Thread.getAllStackTraces.asScala.toList.sortBy { case (thread,_) => (thread.getName,thread.threadId) }.map { case (thread,stack) =>
      val shown=stack.take(frameLimit).map(frame => s"      at $frame").mkString("\n")
      val more=if(stack.length>frameLimit) s"\n      ... ${stack.length-frameLimit} more frames" else ""
      s"""    "${thread.getName}" id=${thread.threadId} state=${thread.getState} daemon=${thread.isDaemon}\n$shown$more"""
    }.mkString("\n")
  }
  private def logoutDiagnostic(socket: Socket,times: CaseTimes,failure: Throwable): IO[Unit] = {
    val observed=System.nanoTime()
    val logout=times.logoutId.toString
    def millis(at: Long): String = f"${(at-times.logoutSent.get).toDouble/1000000.0}%+.1f ms"
    def stamp(label: String,at: Long): String = if(at==0L) s"$label: never reached" else s"$label: ${millis(at)}"
    def reply: Option[Frame] = socket.frames.asScala.find(_.requestId==logout)
    val stacks=scala.util.Try(threadStacks).fold(e => "    unavailable: "+e.getClass.getName,identity)
    // Late or never: wait up to five seconds for the reply; it changes no verdict.
    def waiting: IO[Unit] = IO(reply.isEmpty).flatMap(missing => if(missing) IO.sleep(50.millis) *> waiting else IO.unit)
    val lateWait=waiting.timeout(5.seconds).attempt.void
    (for {
      _ <- lateWait
      text=scala.util.Try {
        val frames=socket.frames.asScala.toList.map { frame =>
          val mark=if(frame.requestId==logout) "  <- the Logout's reply" else ""
          s"    ${millis(frame.arrivedNanos)}  requestId=${frame.requestId}  kind=${frame.kind}  bytes=${frame.bytes}$mark"
        }.mkString("\n")
        val searchSent=stamp("Search sent",times.searchSent.get)
        val embedderEntered=stamp("embedder entered",times.embedderEntered.get)
        val verdict=reply.fold("the Logout's reply did not arrive within 5 s after the failure was observed")(frame => s"the Logout's reply arrived at ${millis(frame.arrivedNanos)}")
        s"""Logout case diagnostic (times relative to the Logout's send; ${failure.getClass.getName} was observed first)
           |  times:
           |    $searchSent
           |    $embedderEntered
           |    Logout sent: +0.0 ms (requestId=$logout)
           |    failure observed: ${millis(observed)}
           |  $verdict
           |  frames the client received in this case, in order of arrival:
           |$frames
           |  threads of this JVM at the moment of failure (at most 40 frames each):
           |$stacks""".stripMargin
      }.fold(e => s"Logout case diagnostic failed: ${e.getClass.getName}",identity)
      _ <- IO { println(text); failure.addSuppressed(new LogoutDiagnostic(text)) }
    } yield ()).timeout(10.seconds).attempt.void
  }

  private val immediateEmbedder: Embedder = new Embedder {
    def query(owner: String,text: String): IO[List[Double]] = IO.pure(List(1.0,0.0,0.0))
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = IO.pure(text.map(_ => List(1.0,0.0,0.0)))
  }

  test("BG GoodCommunication specified: queued ordinary replies reject revoked or reassigned browser authority at delivery") {
    (for {
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("unused")))
      _ <- fixture(immediateEmbedder,model,tools,identity).use { f =>
        val rpc=TestApplication.browser(f.app,f.runs,f.wire)
        rpc.connection(UUID.randomUUID()).use { connection =>
          List("logout","disabled","reassigned").traverse_ { mode => for {
            _ <- IO.blocking(f.db.initialize())
            secret <- IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2)
            owner <- IO.blocking(f.auth.browser(secret))
            reply <- rpc.execute(owner,ClientEnvelope(UUID.randomUUID(),Operation.Whoami()),Wire.versions.current,connection)
            live <- rpc.materialize(reply,IO.blocking(f.auth.browser(secret)),Wire.versions.current,f.protocol)
            unavailable <- rpc.materialize(reply,IO.raiseError(new java.sql.SQLException("synthetic private delivery marker")),Wire.versions.current,f.protocol).attempt
            _ <- IO {
              assert(Wire.decode(ServerEnvelope.codecJson,live).result.isInstanceOf[Result.Whoami])
              assert(unavailable.left.toOption.exists(_.isInstanceOf[java.sql.SQLException]),"delivery must propagate auth-store failure, not emit captured bytes")
            }
            _ <- IO.blocking {
              mode match {
                case "logout" => f.auth.logout(owner)
                case "disabled" => f.db.transaction(c => Sql.exec(c,"UPDATE ch_users SET enabled=false WHERE id='a'"))
                case "reassigned" => f.db.transaction(c => Sql.exec(c,"UPDATE ponygirls_account_sessions SET owner='b' WHERE digest=?",Wire.hash(secret)))
              }
            }
            delivered <- rpc.materialize(reply,IO.blocking(f.auth.browser(secret)),Wire.versions.current,f.protocol).attempt
            _ <- IO(delivered match {
              case Left(error: DomainError) => assertEquals(error.code,"unauthorized")
              case other => fail(s"$mode must prevent delivery of previously captured ordinary bytes: $other")
            })
          } yield () }
        }
      }
    } yield ()).unsafeRunSync()
  }

  test("BG GoodCommunication specified: current negotiated API retains tester catalog and run reads") {
    (for {
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("synthetic reply")))
      _ <- fixture(immediateEmbedder,model,tools,identity).use { f =>
        val rpc=TestApplication.browser(f.app,f.runs,f.wire)
        val version=Wire.negotiate(List(Wire.versions.current))
        rpc.connection(UUID.randomUUID()).use { connection => for {
          owner <- IO.blocking(f.auth.browser(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2))
          catalogHandle <- rpc.execute(owner,ClientEnvelope(UUID.randomUUID(),Operation.McpTestTools()),version,connection)
          catalogFrame <- rpc.materialize(catalogHandle,IO.pure(owner),version,f.protocol)
          catalog=Wire.decode(ServerEnvelope.codecJson,catalogFrame).result.asInstanceOf[Result.McpTestTools].result
          run=UUID.randomUUID()
          _ <- rpc.execute(owner,ClientEnvelope(UUID.randomUUID(),Operation.StartMcpTest(catalog.instanceId,run,"synthetic request")),version,connection)
          _ <- McpTestFixtures.settled(f.runs,owner,catalog.instanceId,run)
          readHandle <- rpc.execute(owner,ClientEnvelope(UUID.randomUUID(),Operation.ReadMcpTest(catalog.instanceId,run,0L,1)),version,connection)
          readFrame <- rpc.materialize(readHandle,IO.pure(owner),version,f.protocol)
          _ <- IO {
            assertEquals(Wire.decode(ServerEnvelope.codecJson,readFrame).result.asInstanceOf[Result.McpTestRun].result.runId,run)
            assert(JsonUtf8Size(catalogFrame)<=McpRunLimits.pageBytes)
            assert(JsonUtf8Size(readFrame)<=McpRunLimits.pageBytes)
          }
        } yield () }
      }
    } yield ()).unsafeRunSync()
  }

  test("BG GoodCommunication regression: Logout bypasses a blocked serialized semantic search") {
    (for {
      entered <- Deferred[IO,Unit]
      release <- Deferred[IO,Unit]
      times=new CaseTimes
      embedder=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = IO(times.embedderEntered.compareAndSet(0L,System.nanoTime())) *> entered.complete(()).void *> release.get.as(List(1.0,0.0,0.0))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = immediateEmbedder.documents(owner,text)
      }
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("not used")))
      _ <- fixture(embedder,model,tools,identity).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret => socket(url,f.config,secret).use { socket =>
          (for {
            hello <- socket.request(Operation.Hello(List("1.9.0")))
            _ <- IO(assert(hello.isInstanceOf[Result.Hello]))
            _ <- IO(times.searchSent.set(System.nanoTime()))
            _ <- socket.send(Operation.Search(SearchQuery("blocked",SearchMode.Semantic,SearchFilter(None,None,None,None,Nil),1,0)),UUID.randomUUID())
            _ <- entered.get.timeout(2.seconds)
            id <- IO(UUID.randomUUID())
            _ <- IO { times.logoutId=id; times.logoutSent.set(System.nanoTime()) }
            _ <- socket.send(Operation.Logout(),id)
            reply <- socket.receive.handleErrorWith(_ => IO.raiseError(new AssertionError("Logout response missing while semantic query is confirmed blocked"))).timeout(1.second)
            _ <- IO { assertEquals(reply.requestId,id); assert(reply.result.isInstanceOf[Result.Mutation]) }
          } yield ()).handleErrorWith(failure => (if(times.logoutSent.get==0L) IO.unit else logoutDiagnostic(socket,times,failure)) *> IO.raiseError(failure)).guarantee(release.complete(()).void)
        }}
      }}
    } yield ()).unsafeRunSync()
  }

  test("a search whose query embedding the hold refuses is answered embedding-held, and one whose answer is refused for its stamp unavailable with the stamp's sentence: never a result of another mode, and the socket stays open") {
    (for {
      refusal <- Ref.of[IO,DomainError](new EmbeddingHeld("model-identity","synthetic hold"))
      embedder=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = refusal.get.flatMap(IO.raiseError)
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = immediateEmbedder.documents(owner,text)
      }
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("not used")))
      _ <- fixture(embedder,model,tools,identity).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret => socket(url,f.config,secret).use { socket =>
          def search(mode: SearchMode): IO[Result] = socket.request(Operation.Search(SearchQuery("held",mode,SearchFilter(None,None,None,None,Nil),1,0)))
          val vectorModes=List(SearchMode.Semantic,SearchMode.Hybrid)
          for {
            hello <- socket.request(Operation.Hello(List("1.9.0")))
            _ <- IO(assert(hello.isInstanceOf[Result.Hello]))
            held <- vectorModes.traverse(search)
            _ <- refusal.set(DomainError("model-identity","synthetic refused stamp"))
            stamp <- vectorModes.traverse(search)
            words <- search(SearchMode.Lexical)
            _ <- IO {
              assertEquals(held,vectorModes.map(_ => Result.Error(Failure("embedding-held","semantic and hybrid search are held: the embedding service reports another model than the index was built with; word search is not affected"))))
              assertEquals(stamp,vectorModes.map(_ => Result.Error(Failure("unavailable","semantic and hybrid search failed: an answer of the embedding service does not carry the stamp of the model the index was built with; word search is not affected"))))
              assert(words.isInstanceOf[Result.Search],words.toString)
              assert(!socket.closed.isDone,"the socket stays open after the refusals")
            }
          } yield ()
        }}
      }}
    } yield ()).unsafeRunSync()
  }

  test("Effectual GoodCommunication specified: refresh preserves the open socket while heartbeats stay read-only and real expiry or revocation remains terminal") {
    List("expiry","revocation").foreach { boundary =>
      (for {
        tools <- McpTestFixtures.ordinaryTools
        model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("unused")))
        _ <- fixture(immediateEmbedder,model,tools,identity).use { f => for {
          secret <- IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2)
          _ <- server(f).use { url => EmberClientBuilder.default[IO].build.use { httpClient => socket(url,f.config,secret).use { client =>
            def expires: IO[java.sql.Timestamp]=IO.blocking(f.db.transaction(c => Sql.one(c,"SELECT expires_at FROM ponygirls_account_sessions WHERE digest=?",Wire.hash(secret))(_.getTimestamp(1)).get))
            for {
              hello <- client.request(Operation.Hello(List(Wire.versions.current)))
              _ <- IO(assert(hello.isInstanceOf[Result.Hello]))
              before <- expires
              _ <- IO.sleep(TestLiveness.tick*4)
              after <- expires
              _ <- IO(assertEquals(after,before,"heartbeat authentication must remain read-only"))
              _ <- IO(assertEquals(before,null,"new sessions have no server deadline to extend"))
              request=Request[IO](Method.POST,Uri.unsafeFromString(url.replace("ws://","http://").stripSuffix("/api/ws")+"/api/session/refresh"))
                .putHeaders(Header.Raw(org.typelevel.ci.CIString("Origin"),f.config.allowedOrigin),Header.Raw(org.typelevel.ci.CIString("Cookie"),s"chronicle_session=$secret"))
              _ <- httpClient.run(request).use { response => IO(assertEquals(response.status,Status.Ok)) *> response.body.compile.drain }
              _ <- IO.sleep(TestLiveness.tick*8)
              current <- client.request(Operation.Whoami())
              _ <- IO { assert(current.isInstanceOf[Result.Whoami]); assert(!client.closed.isDone) }
              _ <- IO.blocking {
                if(boundary=="expiry") f.db.transaction(c => Sql.exec(c,"UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp() WHERE digest=?",Wire.hash(secret)))
                else f.auth.logout(f.auth.browser(secret))
              }
              code <- IO.blocking(client.closed.get(5,TimeUnit.SECONDS))
              failure <- client.receive
              _ <- IO { assertEquals(code,4401); assertEquals(failure.result,Result.Error(Failure("unauthorized","session expired or revoked"))) }
            } yield ()
          }}}
        } yield () }
      } yield ()).unsafeRunSync()
    }
  }

  // Regression-origin: an unavailable session store is not evidence of revoked authentication.
  List("negotiated heartbeat","pre-Hello heartbeat","Hello lookup","Hello delivery").foreach { phase =>
    test(s"BG GoodCommunication regression: heartbeat JDBC failure is retryable without false deauthentication or disclosure ($phase)") {
      val failing=new java.util.concurrent.atomic.AtomicBoolean(false)
      val failedLookups=new java.util.concurrent.atomic.AtomicInteger(0)
      val prefix="jdbc:heartbeat-"+UUID.randomUUID()+":"
      val driver=new java.sql.Driver {
        private val delegate=new org.postgresql.Driver()
        def acceptsURL(url: String): Boolean=url.startsWith(prefix)
        def connect(url: String,properties: java.util.Properties): java.sql.Connection = {
          if(!acceptsURL(url)) return null
          val connection=delegate.connect(url.stripPrefix(prefix),properties)
          java.lang.reflect.Proxy.newProxyInstance(classOf[java.sql.Connection].getClassLoader,Array(classOf[java.sql.Connection]),(_,method,args) => {
            val arguments=if(args==null) Array.empty[Object] else args
            if(method.getName=="prepareStatement" && arguments(0).asInstanceOf[String].startsWith("SELECT * FROM ponygirls_account_sessions WHERE digest=?") && failing.get() && (phase!="Hello delivery" || failedLookups.incrementAndGet()>=2))
              throw new java.sql.SQLException("synthetic private JDBC credential marker")
            try method.invoke(connection,arguments*) catch { case e: java.lang.reflect.InvocationTargetException => throw e.getCause }
          }).asInstanceOf[java.sql.Connection]
        }
        def getPropertyInfo(url: String,properties: java.util.Properties): Array[java.sql.DriverPropertyInfo]=delegate.getPropertyInfo(url.stripPrefix(prefix),properties)
        def getMajorVersion(): Int=delegate.getMajorVersion()
        def getMinorVersion(): Int=delegate.getMinorVersion()
        def jdbcCompliant(): Boolean=delegate.jdbcCompliant()
        def getParentLogger(): java.util.logging.Logger=delegate.getParentLogger()
      }
      (for {
        tools <- McpTestFixtures.ordinaryTools
        model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("unused")))
        _ <- Resource.make(IO(java.sql.DriverManager.registerDriver(driver)))(_ => IO(java.sql.DriverManager.deregisterDriver(driver))).use { _ =>
          fixture(immediateEmbedder,model,tools,identity).use { f =>
            val observed=f.config.copy(jdbcUrl=prefix+f.config.jdbcUrl)
            Resource.make(IO.blocking(Fixtures.database(observed,f.db.profiles)))(db => IO.blocking(db.close())).use { observedDb => val auth=new Auth(observedDb,observed); for {
              secret <- IO.blocking(Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2)
              _ <- server(f.copy(auth=auth)).use(url => socket(url,f.config,secret).use { client => for {
                _ <- if(phase=="negotiated heartbeat") client.request(Operation.Hello(List(Wire.versions.current))).flatMap(hello => IO(assert(hello.isInstanceOf[Result.Hello]))) else IO.unit
                _ <- IO(failing.set(true))
                _ <- if(phase=="Hello lookup" || phase=="Hello delivery") client.send(Operation.Hello(List(Wire.versions.current)),UUID.randomUUID()) else IO.unit
                code <- IO.blocking(client.closed.get(5,TimeUnit.SECONDS))
                _ <- IO { assertEquals(code,1013); if(phase=="Hello delivery") assertEquals(failedLookups.get(),2) }
                _ <- IO(assertEquals(client.inbox.size(),0,"session-store failures close retryably without racing Hello with an ordinary application envelope"))
              } yield () })
              _ <- IO(failing.set(false))
              _ <- IO.blocking(assertEquals(auth.browser(secret).user.id,"a"))
            } yield () }
          }
        }
      } yield ()).unsafeRunSync()
    }
  }

  private def runSnapshot(socket: Socket,instance: UUID,run: UUID): IO[McpTestSnapshot] =
    socket.request(Operation.ReadMcpTest(instance,run,0L,256)).flatMap {
      case Result.McpTestRun(snapshot) => IO.pure(snapshot)
      case Result.Error(failure) if failure.code=="mcp-run-changed" => IO.sleep(2.millis) *> runSnapshot(socket,instance,run)
      case _ => IO.raiseError(new AssertionError("expected MCP snapshot"))
    }
  private def complete(socket: Socket,instance: UUID,run: UUID): IO[McpTestSnapshot] =
    McpTestFixtures.await(runSnapshot(socket,instance,run))(snapshot => snapshot.state!=McpTestState.Queued && snapshot.state!=McpTestState.Running)

  test("BG GoodCommunication: actual API1.4 MCP search, found-ID followup, complete scalar parts, fresh next run and unknown uncertainty") {
    val text="\"\\\n🙂"*7000
    (for {
      tools <- McpTestFixtures.tools { (access,name,args,admission) => access.fresh *> IO {
        admission.consume(32L)
        if(name=="search") Json.obj("sessionId"->Json.fromString("found-id"))
        else { Check(args.hcursor.get[String]("sessionId").toOption.contains("found-id"),"invalid","found ID required"); Json.obj("text"->Json.fromString(text)) }
      }}
      model <- McpTestFixtures.model { request => IO.pure {
        val messages=request.hcursor.get[Vector[Json]]("messages").toOption.get
        val results=messages.filter(_.hcursor.get[String]("role").toOption.contains("tool"))
        if(results.isEmpty) McpTestFixtures.toolReply(List(("search","search",Json.obj())),Some("hidden-provider-reasoning"))
        else if(results.size==1) {
          val id=Wire.parse(results.head.hcursor.get[String]("content").toOption.get).hcursor.get[String]("sessionId").toOption.get
          McpTestFixtures.toolReply(List(("read","read",Json.obj("sessionId"->Json.fromString(id)))),Some("hidden-followup"))
        } else McpTestFixtures.finalReply(text)
      }}
      _ <- fixture(immediateEmbedder,model,tools,identity).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret => socket(url,f.config,secret).use { socket =>
          for {
            _ <- socket.request(Operation.Hello(List("1.9.0")))
            catalogResult <- socket.request(Operation.McpTestTools())
            catalog= catalogResult.asInstanceOf[Result.McpTestTools].result
            _ <- IO {
              assertEquals(catalog.tools.map(_.name),tools.definitions.map(_.name))
              assertEquals(catalog.tools.map(_.inputSchemaJson),tools.definitions.map(_.inputSchemaJson.noSpaces))
              assertEquals(catalog.maximumOutputTokens,65536)
              assertEquals(catalog.reasoningPolicy,"glm-max-reasoning:responseTokens65536")
            }
            id <- IO(UUID.randomUUID())
            _ <- socket.request(Operation.StartMcpTest(catalog.instanceId,id,"synthetic user request"))
            finished <- complete(socket,catalog.instanceId,id)
            _ <- IO(assertEquals(finished.state,McpTestState.Complete))
            events <- {
              def pages(after: Long,all: List[McpTestEvent]): IO[List[McpTestEvent]] = socket.request(Operation.ReadMcpTest(catalog.instanceId,id,after,2)).flatMap {
                case Result.McpTestRun(page) =>
                  if(page.hasMore) { assert(page.events.nonEmpty); pages(page.events.last.sequence,all++page.events) }
                  else IO.pure(all++page.events)
                case _ => IO.raiseError(new AssertionError("page expected"))
              }
              pages(0L,Nil)
            }
            _ <- IO {
              val parts=events.collect { case McpTestEvent(_,_,McpTestItem.Response(index,count,part)) => (index,count,part) }
              assertEquals(parts.map(_._1),parts.indices.toList)
              assert(parts.forall(_._2==parts.size))
              assertEquals(parts.map(_._3).mkString,text)
              val returned=events.collect { case McpTestEvent(_,_,McpTestItem.ToolResult("read",_,_,part)) => part }.mkString
              assertEquals(Wire.parse(returned),Json.obj("text"->Json.fromString(text)))
              assertEquals(events.map(_.sequence),events.indices.map(_.toLong+1).toList)
              assert(!Wire.encode(McpTestSnapshot.codecJson,finished).noSpaces.contains("hidden-provider-reasoning"))
              assert(socket.maximumFrameBytes.get()<=McpRunLimits.pageBytes)
            }
            second <- IO(UUID.randomUUID())
            _ <- socket.request(Operation.StartMcpTest(catalog.instanceId,second,"fresh request"))
            _ <- complete(socket,catalog.instanceId,second)
            requests <- model.requests.get
            _ <- IO { assertEquals(requests.size,6); assertEquals(requests(3).hcursor.get[Vector[Json]]("messages").toOption.get.size,2); assert(!requests(3).noSpaces.contains("synthetic user request")) }
            unknown <- socket.request(Operation.ReadMcpTest(catalog.instanceId,UUID.randomUUID(),0L,1))
            _ <- IO(assertEquals(unknown.asInstanceOf[Result.Error].failure.code,"mcp-run-uncertain"))
            duplicate <- socket.request(Operation.StartMcpTest(catalog.instanceId,id,"synthetic user request"))
            conflict <- socket.request(Operation.StartMcpTest(catalog.instanceId,id,"changed payload"))
            uncertain <- socket.request(Operation.StartMcpTest(UUID.randomUUID(),UUID.randomUUID(),"unknown instance"))
            count <- model.requests.get
            _ <- IO {
              assertEquals(duplicate.asInstanceOf[Result.McpTestRun].result.state,McpTestState.Complete)
              assertEquals(conflict.asInstanceOf[Result.Error].failure.code,"conflict")
              assertEquals(uncertain.asInstanceOf[Result.Error].failure.code,"mcp-run-uncertain")
              assertEquals(count.size,6)
            }
          } yield ()
        }}
      }}
    } yield ()).unsafeRunSync()
  }

  test("BG GoodCommunication: Start Read and Cancel bypass a blocked serialized search") {
    (for {
      entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.never)
      embedder=new Embedder {
        def query(owner: String,text: String): IO[List[Double]] = entered.complete(()).void *> release.get.as(List(1.0,0.0,0.0))
        def documents(owner: String,text: List[String]): IO[List[List[Double]]] = immediateEmbedder.documents(owner,text)
      }
      _ <- fixture(embedder,model,tools,identity).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret => socket(url,f.config,secret).use { socket =>
          (for {
            _ <- socket.request(Operation.Hello(List("1.9.0")))
            catalog <- socket.request(Operation.McpTestTools()).map(_.asInstanceOf[Result.McpTestTools].result)
            _ <- socket.send(Operation.Search(SearchQuery("blocked",SearchMode.Semantic,SearchFilter(None,None,None,None,Nil),1,0)),UUID.randomUUID())
            _ <- entered.get
            id <- IO(UUID.randomUUID())
            started <- IO.monotonic
            first <- socket.request(Operation.StartMcpTest(catalog.instanceId,id,"one-shot"))
            second <- socket.request(Operation.ReadMcpTest(catalog.instanceId,id,0L,1))
            third <- socket.request(Operation.CancelMcpTest(catalog.instanceId,id))
            ended <- IO.monotonic
            _ <- IO {
              assert(first.isInstanceOf[Result.McpTestRun]); assert(second.isInstanceOf[Result.McpTestRun])
              assertEquals(third.asInstanceOf[Result.McpTestRun].result.state,McpTestState.Cancelled)
              assert(ended-started<2.seconds,"short controls waited for blocked search")
            }
          } yield ()).guarantee(release.complete(()).void)
        }}
      }}
    } yield ()).unsafeRunSync()
  }

  private final case class VerificationGate(entered: Deferred[IO,Unit],release: Deferred[IO,Unit])
  private def gatedAuthorization(next: Ref[IO,Option[VerificationGate]])(delegate: RunAuthorization): RunAuthorization = new RunAuthorization {
    def capture(identity: Identity): IO[RunAuthority] = delegate.capture(identity)
    def verify(authority: RunAuthority): IO[Identity] = next.getAndSet(None).flatMap(_.traverse_(gate => gate.entered.complete(()).void *> gate.release.get)) *> delegate.verify(authority)
  }

  test("BG GoodCommunication: queued handles reauthorize after sharing epoch change instead of delivering captured traces") {
    (for {
      gate <- Ref.of[IO,Option[VerificationGate]](None)
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("private synthetic trace marker")))
      _ <- fixture(immediateEmbedder,model,tools,gatedAuthorization(gate)).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret => socket(url,f.config,secret).use { socket =>
          for {
            _ <- socket.request(Operation.Hello(List("1.9.0")))
            catalog <- socket.request(Operation.McpTestTools()).map(_.asInstanceOf[Result.McpTestTools].result)
            id <- IO(UUID.randomUUID())
            _ <- socket.request(Operation.StartMcpTest(catalog.instanceId,id,"private synthetic prompt"))
            _ <- complete(socket,catalog.instanceId,id)
            entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
            _ <- gate.set(Some(VerificationGate(entered,release)))
            first <- IO(UUID.randomUUID()); second <- IO(UUID.randomUUID())
            _ <- socket.send(Operation.ReadMcpTest(catalog.instanceId,id,0L,256),first)
            _ <- entered.get
            _ <- socket.send(Operation.ReadMcpTest(catalog.instanceId,id,0L,256),second)
            _ <- IO.blocking(f.db.transaction { c =>
              val group=UUID.randomUUID()
              Sql.exec(c,"INSERT INTO ch_groups VALUES(?,?,?)",group,"a","synthetic epoch change")
              Sql.exec(c,"INSERT INTO ch_members VALUES(?,?)",group,"a")
              Sql.exec(c,"DELETE FROM ch_members WHERE group_id=?",group)
            })
            _ <- release.complete(())
            one <- socket.receive; two <- socket.receive
            _ <- IO {
              assertEquals(Set(one.requestId,two.requestId),Set(first,second))
              List(one,two).foreach { reply =>
                assertEquals(reply.result.asInstanceOf[Result.Error].failure.code,"authorization-changed")
                assert(!Wire.encode(ServerEnvelope.codecJson,reply).noSpaces.contains("private synthetic trace marker"))
              }
            }
          } yield ()
        }}
      }}
    } yield ()).unsafeRunSync()
  }

  test("BG GoodCommunication: queued cancellation erases pending reads at outgoing pull") {
    (for {
      gate <- Ref.of[IO,Option[VerificationGate]](None)
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("must not reach queued reads")))
      _ <- fixture(immediateEmbedder,model,tools,gatedAuthorization(gate)).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret => socket(url,f.config,secret).use { socket =>
          for {
            _ <- socket.request(Operation.Hello(List("1.9.0")))
            catalog <- socket.request(Operation.McpTestTools()).map(_.asInstanceOf[Result.McpTestTools].result)
            id <- IO(UUID.randomUUID())
            _ <- socket.request(Operation.StartMcpTest(catalog.instanceId,id,"cancel queued"))
            _ <- complete(socket,catalog.instanceId,id)
            entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
            _ <- gate.set(Some(VerificationGate(entered,release)))
            reads <- IO(List.fill(2)(UUID.randomUUID()))
            cancelled <- IO(UUID.randomUUID())
            _ <- socket.send(Operation.ReadMcpTest(catalog.instanceId,id,0L,256),reads.head)
            _ <- entered.get
            _ <- socket.send(Operation.ReadMcpTest(catalog.instanceId,id,0L,256),reads(1))
            _ <- socket.send(Operation.CancelMcpTest(catalog.instanceId,id),cancelled)
            identity <- IO.blocking(f.auth.browser(secret))
            _ <- McpTestFixtures.await(f.runs.read(identity,catalog.instanceId,id,0L,1).attempt.flatMap {
              case Left(error: DomainError) if error.code=="mcp-run-changed" => IO.pure(Left(error))
              case Left(error) => IO.raiseError(error)
              case Right(snapshot) => IO.pure(Right(snapshot))
            })(_.exists(_.state==McpRunState.Cancelled))
            _ <- release.complete(())
            replies <- List.fill(3)(socket.receive).sequence
            _ <- IO {
              assertEquals(replies.map(_.requestId).toSet,reads.toSet+cancelled)
              assert(replies.forall(reply => !Wire.encode(ServerEnvelope.codecJson,reply).noSpaces.contains("must not reach queued reads")))
              assert(replies.exists { reply => reply.result match { case Result.McpTestRun(run) => run.state==McpTestState.Cancelled && run.events.isEmpty; case _ => false } })
            }
          } yield ()
        }}
      }}
    } yield ()).unsafeRunSync()
  }

  test("BG GoodCommunication: pre-Hello controls and removed/future-version negotiation fail without any model execution") {
    (for {
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("must not run")))
      _ <- fixture(immediateEmbedder,model,tools,identity).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret =>
          socket(url,f.config,secret).use { socket => for {
            _ <- socket.send(Operation.McpTestTools(),UUID.randomUUID())
            failure <- socket.receive
            _ <- IO(assertEquals(failure.result.asInstanceOf[Result.Error].failure.code,"protocol-error"))
            closed <- IO.blocking(socket.closed.get(5,TimeUnit.SECONDS))
            _ <- IO(assertEquals(closed,4400))
          } yield () }
          *> ((0 to 8).map(minor => s"1.$minor.0").toList :+ "2.0.0").traverse_ { version =>
            socket(url,f.config,secret).use { socket => for {
              failure <- socket.request(Operation.Hello(List(version)))
              _ <- IO(assertEquals(failure.asInstanceOf[Result.Error].failure.code,"version-mismatch"))
              closed <- IO.blocking(socket.closed.get(5,TimeUnit.SECONDS))
              _ <- IO(assertEquals(closed,4406))
            } yield () }
          }
        }
      }}
      requests <- model.requests.get
      _ <- IO(assertEquals(requests.size,0))
    } yield ()).unsafeRunSync()
  }


  test("BG GoodCommunication: queued handles never disclose a terminal trace after cookie revoke expiry or principal reassignment") {
    List("revoke","expire","reassign").foreach { mode =>
      (for {
        gate <- Ref.of[IO,Option[VerificationGate]](None)
        tools <- McpTestFixtures.ordinaryTools
        model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("revoked queued trace marker")))
        _ <- fixture(immediateEmbedder,model,tools,gatedAuthorization(gate)).use { f => server(f).use { url =>
          IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret => socket(url,f.config,secret).use { socket =>
            for {
              _ <- socket.request(Operation.Hello(List("1.9.0")))
              catalog <- socket.request(Operation.McpTestTools()).map(_.asInstanceOf[Result.McpTestTools].result)
              id <- IO(UUID.randomUUID())
              _ <- socket.request(Operation.StartMcpTest(catalog.instanceId,id,"private queued"))
              _ <- complete(socket,catalog.instanceId,id)
              entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]
              _ <- gate.set(Some(VerificationGate(entered,release)))
              _ <- socket.send(Operation.ReadMcpTest(catalog.instanceId,id,0L,256),UUID.randomUUID())
              _ <- entered.get
              _ <- socket.send(Operation.ReadMcpTest(catalog.instanceId,id,0L,256),UUID.randomUUID())
              _ <- IO.blocking(f.db.transaction { c => mode match {
                case "revoke" => Sql.exec(c,"DELETE FROM ponygirls_account_sessions WHERE digest=?",Wire.hash(secret))
                case "expire" => Sql.exec(c,"UPDATE ponygirls_account_sessions SET expires_at=clock_timestamp()-interval '1 second' WHERE digest=?",Wire.hash(secret))
                case "reassign" => Sql.exec(c,"UPDATE ponygirls_account_sessions SET owner='b' WHERE digest=?",Wire.hash(secret))
              }})
              _ <- release.complete(())
              reply <- socket.receive
              _ <- IO {
                assert(!Wire.encode(ServerEnvelope.codecJson,reply).noSpaces.contains("revoked queued trace marker"))
                assertEquals(reply.result.asInstanceOf[Result.Error].failure.code,"unauthorized")
              }
              closed <- IO.blocking(socket.closed.get(5,TimeUnit.SECONDS))
              _ <- IO(assertEquals(closed,4401))
            } yield ()
          }}
        }}
      } yield ()).unsafeRunSync()
    }
  }

  private final case class CaptureCounts(active: Int,byCredential: Map[String,Int],maximum: Int,maximumForCredential: Int)
  // A socket checks its caller on each control worker and on its one outgoing stream, which delivers a Start's reply by
  // reading the run (a fresh caller check) under a process-wide permit while the workers take further Starts.
  private val ReplyDeliveriesPerSocket=1
  private val SocketCallerChecks=BrowserControlAdmission.socketWorkers+ReplyDeliveriesPerSocket

  test("BG GoodCommunication: control flooding is bounded by two workers per socket and four permits process-wide") {
    (for {
      release <- Deferred[IO,Unit]
      block <- Ref.of[IO,Boolean](false)
      counts <- Ref.of[IO,CaptureCounts](CaptureCounts(0,Map.empty,0,0))
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.never)
      wrap=(delegate: RunAuthorization) => new RunAuthorization {
        def verify(authority: RunAuthority): IO[Identity] = delegate.verify(authority)
        def capture(identity: Identity): IO[RunAuthority] = block.get.flatMap { blocked =>
          if(!blocked) delegate.capture(identity)
          else Resource.make(counts.update { c =>
            val per=c.byCredential.getOrElse(identity.credentialHash,0)+1
            c.copy(active=c.active+1,byCredential=c.byCredential.updated(identity.credentialHash,per),maximum=c.maximum.max(c.active+1),maximumForCredential=c.maximumForCredential.max(per))
          })(_ => counts.update(c => c.copy(active=c.active-1,byCredential=c.byCredential.updated(identity.credentialHash,c.byCredential(identity.credentialHash)-1))))
            .use(_ => release.get *> delegate.capture(identity))
        }
      }
      _ <- fixture(immediateEmbedder,model,tools,wrap).use { f => server(f).use { url =>
        List.fill(3)(Resource.eval(IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2)).flatMap(secret => socket(url,f.config,secret))).sequence.use { sockets =>
          (for {
            catalogs <- sockets.traverse(socket => socket.request(Operation.Hello(List("1.9.0"))) *> socket.request(Operation.McpTestTools()).map(_.asInstanceOf[Result.McpTestTools].result))
            _ <- block.set(true)
            _ <- sockets.zip(catalogs).traverse_ { case (socket,catalog) =>
              List.fill(16)(UUID.randomUUID()).traverse_(run => socket.send(Operation.StartMcpTest(catalog.instanceId,run,"bounded flooded start"),UUID.randomUUID()))
            }
            saturated <- McpTestFixtures.await(counts.get)(_.active==BrowserControlAdmission.maximumConcurrent)
            _ <- IO { assertEquals(saturated.maximum,4); assertEquals(saturated.maximumForCredential,BrowserControlAdmission.socketWorkers) }
            rejection <- sockets.head.receive
            _ <- IO(assertEquals(rejection.result.asInstanceOf[Result.Error].failure.code,"unavailable"))
            before <- model.requests.get
            _ <- IO(assertEquals(before.size,0))
            _ <- release.complete(())
            _ <- McpTestFixtures.await(model.requests.get)(_.size==1)
            after <- counts.get
            // Once released, a socket's two workers take further Starts while its reply delivery checks the caller too.
            _ <- IO { assertEquals(after.maximum,4); assert(after.maximumForCredential<=SocketCallerChecks,s"a socket overlapped ${after.maximumForCredential} caller checks, more than its workers plus one reply delivery") }
          } yield ()).guarantee(release.complete(()).void)
        }
      }}
    } yield ()).unsafeRunSync()
  }

  test("BG GoodCommunication: disconnect during delayed Start cannot register on a dead socket lease") {
    (for {
      hold <- Ref.of[IO,Boolean](false)
      entered <- Deferred[IO,Unit]; release <- Deferred[IO,Unit]; cancelled <- Deferred[IO,Unit]
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("must not execute")))
      wrap=(delegate: RunAuthorization) => new RunAuthorization {
        def verify(authority: RunAuthority): IO[Identity] = delegate.verify(authority)
        def capture(identity: Identity): IO[RunAuthority] = hold.get.flatMap { value =>
          if(value) (entered.complete(()).void *> release.get *> delegate.capture(identity)).onCancel(cancelled.complete(()).void)
          else delegate.capture(identity)
        }
      }
      _ <- fixture(immediateEmbedder,model,tools,wrap).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret =>
          for {
            origin <- socket(url,f.config,secret).allocated
            _ <- origin._1.request(Operation.Hello(List("1.9.0")))
            catalog <- origin._1.request(Operation.McpTestTools()).map(_.asInstanceOf[Result.McpTestTools].result)
            id <- IO(UUID.randomUUID())
            _ <- hold.set(true)
            _ <- origin._1.send(Operation.StartMcpTest(catalog.instanceId,id,"disconnected start"),UUID.randomUUID())
            _ <- entered.get
            _ <- origin._2
            _ <- cancelled.get.timeout(2.seconds)
            _ <- hold.set(false); _ <- release.complete(())
            _ <- IO.sleep(100.millis)
            _ <- socket(url,f.config,secret).use { reconnected =>
              reconnected.request(Operation.Hello(List("1.9.0"))) *> reconnected.request(Operation.ReadMcpTest(catalog.instanceId,id,0L,1)).flatMap { reply =>
                IO(assertEquals(reply.asInstanceOf[Result.Error].failure.code,"mcp-run-uncertain"))
              }
            }
            requests <- model.requests.get
            _ <- IO(assertEquals(requests.size,0))
          } yield ()
        }
      }}
    } yield ()).unsafeRunSync()
  }

  test("BG GoodCommunication: refused and malformed upgrades do not allocate transient connection leases") {
    (for {
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("unused")))
      _ <- fixture(immediateEmbedder,model,tools,identity).use { f => server(f).use { url =>
        EmberClientBuilder.default[IO].build.use { client =>
          for {
            secret <- IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2)
            _ <- (1 to 20).toList.traverse_ { index =>
              val base=Request[IO](Method.GET,Uri.unsafeFromString(url.replace("ws://","http://"))).putHeaders(Header.Raw(org.typelevel.ci.CIString("Origin"),f.config.allowedOrigin),Header.Raw(org.typelevel.ci.CIString("Cookie"),s"chronicle_session=$secret"))
              val request=if(index%2==0) base.putHeaders(Header.Raw(org.typelevel.ci.CIString("Upgrade"),"websocket"),Header.Raw(org.typelevel.ci.CIString("Connection"),"Upgrade")) else base
              client.run(request).use(response => IO(assertNotEquals(response.status,Status.SwitchingProtocols)))
            }
            _ <- List.fill(McpRunLimits.maximumConnections)(UUID.randomUUID()).traverse(f.runs.connection).use(_ => IO.unit)
            requests <- model.requests.get
            _ <- IO(assertEquals(requests.size,0))
          } yield ()
        }
      }}
    } yield ()).unsafeRunSync()
  }


  test("BG GoodCommunication: disconnect erases only originating runs and another same-cookie tab can inspect metadata") {
    (for {
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.never)
      _ <- fixture(immediateEmbedder,model,tools,identity).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret => socket(url,f.config,secret).use { other =>
          for {
            _ <- other.request(Operation.Hello(List("1.9.0")))
            catalog <- other.request(Operation.McpTestTools()).map(_.asInstanceOf[Result.McpTestTools].result)
            origin <- socket(url,f.config,secret).allocated
            _ <- origin._1.request(Operation.Hello(List("1.9.0")))
            id <- IO(UUID.randomUUID())
            _ <- origin._1.request(Operation.StartMcpTest(catalog.instanceId,id,"origin run"))
            _ <- origin._2
            cancelled <- McpTestFixtures.await(runSnapshot(other,catalog.instanceId,id))(_.state==McpTestState.Cancelled)
            _ <- IO(assertEquals(cancelled.events,Nil))
            next <- IO(UUID.randomUUID())
            _ <- other.request(Operation.StartMcpTest(catalog.instanceId,next,"other tab run"))
            _ <- socket(url,f.config,secret).use(unrelated => unrelated.request(Operation.Hello(List("1.9.0"))).void)
            stillActive <- runSnapshot(other,catalog.instanceId,next)
            _ <- IO(assert(stillActive.state==McpTestState.Running || stillActive.state==McpTestState.Queued))
            _ <- other.request(Operation.CancelMcpTest(catalog.instanceId,next))
          } yield ()
        }}
      }}
    } yield ()).unsafeRunSync()
  }

  test("BG GoodCommunication: oversized live catalog fails explicitly without dropping tools or raising the48KiB cap") {
    (for {
      calls <- Ref.of[IO,Int](0)
      tools=new McpRunTools {
        def definitions: List[McpRunToolDefinition] = List(McpRunToolDefinition("provided_large_tool","\u0085"*10000,McpTestFixtures.schema,true))
        def invoke(access: McpRunAccess,name: String,args: Json,admission: ReadAdmission): IO[Json] = calls.update(_+1).as(Json.obj())
      }
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("must not run")))
      _ <- fixture(immediateEmbedder,model,tools,identity).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret => socket(url,f.config,secret).use { socket =>
          for {
            _ <- socket.request(Operation.Hello(List("1.9.0")))
            result <- socket.request(Operation.McpTestTools())
            _ <- IO(assertEquals(result.asInstanceOf[Result.Error].failure.code,"mcp-catalog-limit"))
            pong <- socket.request(Operation.Ping("catalog-still-bounded"))
            _ <- IO(assertEquals(pong,Result.Pong("catalog-still-bounded")))
            identity <- IO.blocking(f.auth.browser(secret))
            domain <- f.runs.catalog(identity)
            _ <- IO { assertEquals(domain.tools,tools.definitions); assert(socket.maximumFrameBytes.get()<=McpRunLimits.pageBytes) }
          } yield ()
        }}
      }}
      requests <- model.requests.get; invocations <- calls.get
      _ <- IO { assertEquals(requests.size,0); assertEquals(invocations,0) }
    } yield ()).unsafeRunSync()
  }

  test("BG GoodCommunication: original mutation receipts survive control-priority Logout") {
    (for {
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.pure(McpTestFixtures.finalReply("unused")))
      _ <- fixture(immediateEmbedder,model,tools,identity).use { f => server(f).use { url =>
        for {
          secret <- IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2)
          mutation <- IO(UUID.randomUUID())
          original <- socket(url,f.config,secret).use { socket =>
            socket.request(Operation.Hello(List("1.9.0"))) *> socket.send(Operation.Logout(),mutation) *> socket.receive
          }
          replacement <- IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2)
          _ <- socket(url,f.config,replacement).use { socket =>
            for {
              _ <- socket.request(Operation.Hello(List("1.9.0")))
              receipt <- socket.request(Operation.Receipt(mutation))
              _ <- IO { assertEquals(original.requestId,mutation); assertEquals(receipt,original.result) }
            } yield ()
          }
        } yield ()
      }}
    } yield ()).unsafeRunSync()
  }


  test("BG GoodCommunication regression: disconnect erases run before a blocked JDBC ordinary operation can unwind") {
    (for {
      tools <- McpTestFixtures.ordinaryTools
      model <- McpTestFixtures.model(_ => IO.never)
      _ <- fixture(immediateEmbedder,model,tools,identity).use { f => server(f).use { url =>
        IO.blocking(Fixtures.signIn(f.auth,LoginRequest("a","synthetic"))._2).flatMap { secret => socket(url,f.config,secret).use { observer =>
          for {
            _ <- observer.request(Operation.Hello(List("1.9.0")))
            source <- IO.blocking(f.archive.ingest("a",Fixtures.snapshot()))
            catalog <- observer.request(Operation.McpTestTools()).map(_.asInstanceOf[Result.McpTestTools].result)
            origin <- socket(url,f.config,secret).allocated
            _ <- origin._1.request(Operation.Hello(List("1.9.0")))
            id <- IO(UUID.randomUUID())
            _ <- origin._1.request(Operation.StartMcpTest(catalog.instanceId,id,"run during blocked SQL"))
            _ <- McpTestFixtures.await(model.requests.get)(_.nonEmpty)
            _ <- Resource.make(IO.blocking(java.sql.DriverManager.getConnection(f.config.jdbcUrl,f.config.databaseUser,Config.credential(f.config.databasePasswordFile))))
              (c => IO.blocking { try c.rollback() finally c.close() }).evalTap { c => IO.blocking {
                c.setAutoCommit(false)
                Using.resource(c.createStatement())(_.execute("SET LOCAL lock_timeout='5s'"))
                Using.resource(c.createStatement())(_.execute("LOCK TABLE ch_sources IN ACCESS EXCLUSIVE MODE"))
              }}.use { _ =>
              for {
                _ <- origin._1.send(Operation.GetSession(source.sessionId,None),UUID.randomUUID())
                _ <- McpTestFixtures.await(IO.blocking(f.db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_stat_activity WHERE pid<>pg_backend_pid() AND wait_event_type='Lock' AND query LIKE '%ch_sources%' AND application_name<>'autovacuum' ")(_.getLong(1)).get)))(_>0L)
                _ <- IO(origin._1.ws.abort())
                erased <- McpTestFixtures.await(runSnapshot(observer,catalog.instanceId,id))(_.state==McpTestState.Cancelled)
                  .timeoutTo(2.seconds,IO.raiseError(new AssertionError("run did not become Cancelled after disconnect while ordinary JDBC remained locked")))
                _ <- IO { assertEquals(erased.events,Nil); assertEquals(erased.state,McpTestState.Cancelled) }
              } yield ()
            }.guarantee(origin._2)
          } yield ()
        }}
      }}
    } yield ()).unsafeRunSync()
  }

}
