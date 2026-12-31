package chronicle

import cats.effect.{Deferred,IO}
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import chronicle.plugins.StoreModules
import distage.*
import io.circe.Json
import izumi.distage.model.plan.Roots
import izumi.logstage.api.Log
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse}
import java.time.Duration
import org.http4s.HttpApp
import org.http4s.client.Client
import ponygirls.storage.Store
import scala.concurrent.duration.*
import scala.util.Using

final class StoreProcessTest extends munit.FunSuite {
  import IdentityCases.{command,declared,json,reported,written}
  private val databaseKeys=List("jdbcUrl","databaseUser","databasePasswordFile","databaseLimits")
  private val loginPath="/api/login"
  private val modelsPath=ponygirls.retrieval.ModelsPlane.Root
  private val requestBound=Duration.ofSeconds(10)
  private val word="synthetic"
  private val maximumSearchDeadlineMs=Long.MaxValue.nanos.toMillis
  private def archive(expression: String): Operation = Operation.Archive(ArchiveQuery(expression,ArchiveSort.Title,SortDirection.Asc,None,10,false))
  private def memory(config: Config,embedding: Json,keepDatabase: Boolean): Json = json(config,embedding).mapObject { fields =>
    (if(keepDatabase) fields else databaseKeys.foldLeft(fields)((obj,key) => obj.remove(key))).add("storage",Json.fromString("memory"))
  }
  private def local: Config = {
    val port=ModelsMountCases.freePort()
    Fixtures.config().copy(listenPort=port,allowedOrigin=s"http://127.0.0.1:$port",jdbcUrl="jdbc:postgresql://127.0.0.1:1/unused",databasePasswordFile="/nonexistent/chronicle")
  }
  private def refusal(stage: String,code: String,message: String): (Int,String,List[String]) =
    (1,"",List(s"""chronicle failure stage=$stage code=$code error=DomainError message="$message""""))

  test("the serving graph plans under each choice without producing either store") {
    val config=Fixtures.config()
    val input=Main.servingGraph(StoreModules.production,config,Client.fromHttpApp[IO](HttpApp.notFound[IO]),ModelFixtures.declared(config))
    def planned(file: ConfigFile): Set[DIKey] =
      ChronicleInjector().plan(PlannerInput(input,Roots(DIKey[RuntimeServices]),Main.servingActivation(file))).fold(problem => fail(problem.toString),_.keys.toSet)
    val database=DIKey[Database]
    val memoryStorage=DIKey[chronicle.storage.memory.MemoryStorage]
    val postgres=planned(IdentityCases.declaredFile(config))
    val inMemory=planned(ConfigFile.parse(memory(config,declared(config),false)))
    assertEquals(postgres.intersect(Set(database,memoryStorage,DIKey[ServingModels])),Set(database,DIKey[ServingModels]))
    assertEquals(inMemory.intersect(Set(database,memoryStorage,DIKey[ServingModels])),Set(memoryStorage))
  }

  test("PostgreSQL is the default and needs its settings; on memory the block can be absent, but is validated whole if supplied") {
    val config=local
    val base=json(config,declared(config))
    val noDatabase=memory(config,declared(config),false)
    assertEquals(ConfigFile.parse(base).storage,Store.Postgres)
    assertEquals(ConfigFile.parse(base.mapObject(_.add("storage",Json.fromString("postgresql")))).storage,Store.Postgres)
    val postgresMissing=noDatabase.mapObject(_.remove("storage"))
    written(postgresMissing)(path => assertEquals(command("serve",path),refusal("config","config","invalid configuration")))
    assertEquals(ConfigFile.parse(noDatabase).storage,Store.Memory)
    assertEquals(ConfigFile.parse(memory(config,declared(config),true)).storage,Store.Memory)
    val withDatabase=memory(config,declared(config),true)
    def invalidLimit(key: String,value: Int): Json = withDatabase.hcursor.downField("databaseLimits")
      .withFocus(_.mapObject(_.add(key,Json.fromInt(value)))).top.get
    val failures=List(
      noDatabase.mapObject(_.add("databaseUser",Json.fromString("unused"))) -> "invalid configuration",
      noDatabase.mapObject(_.add("databaseLimits",Json.Null)) -> "invalid configuration",
      memory(config.copy(jdbcUrl="not-a-jdbc-url"),declared(config),true) -> "invalid database configuration",
      invalidLimit("statementTimeoutMs",0) -> "invalid database configuration",
      invalidLimit("requestConnections",1) -> "databaseLimits.requestConnections and backgroundConnections must be set together",
      memory(config.copy(databaseStartWaitMs=0),declared(config),true) -> "databaseLimits.startWaitMs must be 1000..3600000"
    )
    failures.foreach { (content,message) => written(content)(path => assertEquals(command("serve",path),refusal("config","config",message))) }
  }

  test("the PostgreSQL tool reader refuses a memory file even when it supplies valid PostgreSQL settings") {
    val config=Fixtures.config()
    val base=json(config,declared(config))
    written(base)(path => assertEquals(Config.load(path),config))
    written(base.mapObject(_.add("storage",Json.fromString("postgresql"))))(path => assertEquals(Config.load(path),config))
    written(memory(config,declared(config),true)) { path =>
      assertEquals(ConfigFile.read(path).storage,Store.Memory)
      assertEquals(intercept[DomainError](Config.load(path)),DomainError("config","this configuration reader requires storage: postgresql"))
    }
  }

  // A native store's refusal by the selector is its release leaf's case (MongoReleaseTest, ClickHouseReleaseTest).
  test("unknown and malformed store selectors fail in config without requiring any other settings") {
    import StorageSelection.invalid
    val failures=List(Json.Null -> invalid,Json.fromInt(1) -> invalid,Json.fromString("unknown") -> invalid)
    failures.foreach { (value,message) => written(Json.obj("storage"->value))(path => assertEquals(command("serve",path),refusal("config","config",message))) }
  }

  test("memory refuses each one-shot command in its own stage before resolving a reported identity") {
    val config=local
    val content=memory(config,reported(config,"http://127.0.0.1:1/manifest"),false)
    written(content) { path =>
      List("migrate","reseed-claim-order","count-embedding-change").foreach { name =>
        assertEquals(command(name,path),refusal(name,"config","the selected store keeps nothing between processes"))
      }
    }
  }

  private def serving[A](path: String,workers: Boolean)(use: => A): A = {
    val file=ConfigFile.read(path)
    val result=Deferred[IO,Unit].flatMap { listening =>
      val logger=logstage.IzLogger(Log.Level.Info,List(new izumi.logstage.api.logger.LogSink {
        def flush(entry: Log.Entry): Unit =
          if(entry.message.template.parts.mkString.startsWith("chronicle listening address=")) listening.complete(()).void.unsafeRunSync()
      }))
      val module=StoreModules.production.overriddenBy(new ModuleDef { make[logstage.IzLogger].fromValue(logger) })
      IO.race(Main.served(file,workers,EmbeddingIdentity.Watch.production,module),listening.get *> IO.blocking(use))
    }.unsafeRunSync()
    result.fold(code => fail(s"the process ended before answering: $code"),identity)
  }
  private def send(client: HttpClient,config: Config,path: String,body: Option[String],headers: (String,String)*): HttpResponse[String] = {
    val request=HttpRequest.newBuilder(URI.create(config.allowedOrigin+path)).timeout(requestBound).header("Origin",config.allowedOrigin)
    headers.foreach((name,value) => request.header(name,value))
    if(body.isDefined) UebaClient.post(request,path,body) else request.header("Accept",UebaClient.media)
    client.send(request.build(),UebaClient.handler(path,if(body.isDefined) "POST" else "GET"))
  }
  private def signIn(client: HttpClient,config: Config): String = {
    val reply=send(client,config,loginPath,Some(Wire.encode(LoginRequest.codecJson,LoginRequest("a","synthetic")).noSpaces))
    assertEquals(reply.statusCode(),200,reply.body())
    reply.headers().firstValue("Set-Cookie").orElseThrow().takeWhile(_!=';').stripPrefix(config.sessionCookieName+"=")
  }
  private def browser(config: Config,secret: String)(use: ModelsMountCases.BrowserSocket => Unit): Unit =
    Using.resource(new ModelsMountCases.BrowserSocket(config.listenPort,config,secret)) { socket =>
      assert(socket.request(Operation.Hello(List(Wire.versions.current))).isInstanceOf[Result.Hello])
      use(socket)
    }

  test("the memory process signs in a declared user over HTTP and answers the archive list") {
    val config=local
    written(memory(config,declared(config),false)) { path =>
      serving(path,false) { Using.resource(HttpClient.newHttpClient()) { client =>
        browser(config,signIn(client,config)) { socket =>
          socket.request(archive("mode:lexical")) match {
            case Result.Archive(page) => assertEquals(page.rows,Nil)
            case other => fail(s"expected an empty archive, got $other")
          }
        }
      }}
    }
  }

  test("the memory process accepts a bearer report once and the browser reads the same report over the socket") {
    val config=local
    written(memory(config,declared(config),false)) { path =>
      serving(path,false) { Using.resource(HttpClient.newHttpClient()) { client =>
        browser(config,signIn(client,config)) { socket =>
          val token=socket.request(Operation.MintToken("fixture-ingest",List(Scope.Ingest))).asInstanceOf[Result.Token].result.secret.get
          val report=TestCollectorProgress.report("collector",9007199254740993L)
          def post(): CollectorProgressAck = {
            val response=send(client,config,"/api/collector/progress",Some(Wire.encode(CollectorProgressUpdate.codecJson,report).noSpaces),"Authorization"->s"Bearer $token")
            assertEquals(response.statusCode(),200,response.body())
            Wire.decode(CollectorProgressAck.codecJson,Wire.parse(response.body()))
          }
          assertEquals(post(),CollectorProgressAck(report.sequence,true))
          assertEquals(post(),CollectorProgressAck(report.sequence,false))
          val status=socket.request(Operation.CollectionStatus()).asInstanceOf[Result.CollectionStatus].result
          assertEquals(status.collectors.map(_.report),List(report))
        }
      }}
    }
  }

  List(true,false).foreach { workers =>
    val mode=if(workers) "serve" else "serve-standby"
    test(s"$mode on memory serves ingest, reads, lexical Archive, Activity and hints, then restarts empty") {
      ProviderStub.resource.use { stub => IO.blocking {
        val config=stub.configure(local)
        written(memory(config,declared(config),keepDatabase = !workers)) { path =>
          val secret=serving(path,workers) { Using.resource(HttpClient.newHttpClient()) { client =>
            val secret=signIn(client,config)
            browser(config,secret) { socket =>
              val token=socket.request(Operation.MintToken("fixture-ingest",List(Scope.Ingest))).asInstanceOf[Result.Token].result.secret.get
              val source=Fixtures.snapshot()
              val response=send(client,config,"/api/ingest",Some(Wire.encode(IngestRequest.codecJson,source).noSpaces),"Authorization"->s"Bearer $token")
              assertEquals(response.statusCode(),200,response.body())
              val id=Wire.decode(IngestReceipt.codecJson,Wire.parse(response.body())).sessionId
              val found=socket.request(Operation.GetSession(id,None)).asInstanceOf[Result.Session].result.session
              assertEquals((found.id,found.metadata.title),(id,source.metadata.title))
              def hits(text: String) = socket.request(archive(s"mode:lexical $text")).asInstanceOf[Result.Archive].result.rows.map(_.head.id)
              // The in-memory Archive currently matches folded literal fragments, not the shared stemmed word rule.
              assertEquals(hits(word),List(id))
              assertEquals(hits("unmatched"),Nil)
              val activity=socket.request(Operation.Activity(ActivityQuery("",ActivityCollectorSort.CollectorId,SortDirection.Asc,None,10))).asInstanceOf[Result.Activity].result
              assertEquals(activity.archiveHeads,1L)
              val expression="project:pro"
              val hints=socket.request(Operation.ExpressionHints(ExpressionHintQuery(ExpressionHintTarget.Archive(),expression,expression.length,10))).asInstanceOf[Result.ExpressionHints].result
              assertEquals(hints.hints.map(_.label),List("project"))
              val cookie="Cookie"->s"${config.sessionCookieName}=$secret"
              assertEquals(send(client,config,modelsPath,None,cookie).statusCode(),404)
              if(workers) {
                IdentityCases.awaited("the worker published the session") {
                  socket.request(Operation.GetSession(id,None)).asInstanceOf[Result.Session].result.session.view.generationId.nonEmpty
                }
                def total(text: String): Int = socket.request(Operation.Search(SearchQuery(text,SearchMode.Lexical,
                  SearchFilter(None,None,None,None,Nil),10,0))).asInstanceOf[Result.Search].result.total
                assertEquals(total(word),1)
                assertEquals(total(word.dropRight(1)),0,"the piece search requires a folded whole word")
              } else assertEquals(stub.chatCalls.get,0)
            }
            secret
          }}
          serving(path,workers) { Using.resource(HttpClient.newHttpClient()) { client =>
            assertEquals(send(client,config,"/api/account/v1",None,"Cookie"->s"${config.sessionCookieName}=$secret").statusCode(),401)
            browser(config,signIn(client,config)) { socket =>
              assertEquals(socket.request(archive("mode:lexical")).asInstanceOf[Result.Archive].result.rows,Nil)
            }
          }}
        }
        assertEquals(stub.manifestCalls.get,0,"declared identity does not ask a provider for its manifest")
      }}.unsafeRunSync()
    }
  }

  test("invalid search selection is refused in config, before embedding identity resolution") {
    import SearchSelectionCases.{legacy,selected,shared}
    val config=local
    val base=memory(config,reported(config,"http://127.0.0.1:1/manifest"),false)
    val invalidIndex="search.index must be 'legacy' or 'shared'"
    val invalidDeadline=s"search.indexDeadlineMs must be an integer in 1..$maximumSearchDeadlineMs"
    val failures=List(
      Json.Null -> "search must be an object",
      Json.obj("index"->Json.fromString("unknown")) -> invalidIndex,
      Json.obj("index"->Json.fromInt(1)) -> invalidIndex,
      shared.mapObject(_.remove("indexDeadlineMs")) -> "search.indexDeadlineMs is required with search.index 'shared'"
    ) ++ (for {
      selection <- List(legacy,shared)
      deadline <- List(Json.fromLong(maximumSearchDeadlineMs+1),Json.fromInt(0),Json.fromInt(-1),
        Json.fromBigDecimal(BigDecimal("1.5")),Json.fromString("100"))
    } yield selection.mapObject(_.add("indexDeadlineMs",deadline)) -> invalidDeadline)
    failures.foreach { (value,message) => written(selected(base,value))(path => assertEquals(command("serve",path),refusal("config","config",message))) }
  }

  private def refusedScanBeforeIdentity(config: Json): Unit = {
    assertEquals(intercept[DomainError](ConfigFile.parse(config)).code,"config")
    written(config) { path =>
      val (exit,out,errors)=command("serve",path)
      assertEquals(exit,1)
      assertEquals(out,"")
      assertEquals(errors.map(_.split(" ").slice(2,4).toList),List(List("stage=config","code=config")))
    }
  }

  test("a malformed scan selector on either search door is refused before identity resolution") {
    import SearchSelectionCases.{legacy,selected,shared}
    val base=memory(local,reported(local,"http://127.0.0.1:1/manifest"),false)
    for (door <- List(legacy,shared); bad <- List(Json.fromString("unknown"),Json.fromInt(1))) {
      refusedScanBeforeIdentity(selected(base,door.mapObject(_.add("indexScan",bad))))
    }
  }

  test("approximate shared search on memory is refused before identity resolution") {
    import SearchSelectionCases.{selected,shared,withScan}
    val base=memory(local,reported(local,"http://127.0.0.1:1/manifest"),false)
    refusedScanBeforeIdentity(selected(base,withScan(shared,"approximate")))
  }

  test("memory defaults to the legacy word rule and switches to shared stemming without changing MCP result shapes") {
    import SearchSelectionCases.{hits,legacy,selected,shared,values}
    ProviderStub.resource.use { stub => IO.blocking {
      val config=stub.configure(local)
      val base=memory(config,declared(config),false)
      val source=ManifestSearchAdapter.namedPieces(Fixtures.snapshot(),List("sprinters running"))
      def atMaximum(selection: Json): Json = selected(base,selection.mapObject(_.add("indexDeadlineMs",Json.fromLong(maximumSearchDeadlineMs))))
      List(base -> false,atMaximum(legacy) -> false,atMaximum(shared) -> true).foreach { (content,stemming) =>
        written(content) { path => serving(path,true) { Using.resource(HttpClient.newHttpClient()) { client =>
          browser(config,signIn(client,config)) { socket =>
            val token=socket.request(Operation.MintToken("search-selection",List(Scope.Ingest,Scope.Read))).asInstanceOf[Result.Token].result.secret.get
            val response=send(client,config,"/api/ingest",Some(Wire.encode(IngestRequest.codecJson,source).noSpaces),"Authorization"->s"Bearer $token")
            assertEquals(response.statusCode(),200,response.body())
            val id=Wire.decode(IngestReceipt.codecJson,Wire.parse(response.body())).sessionId
            IdentityCases.awaited("the worker published the session") {
              socket.request(Operation.GetSession(id,None)).asInstanceOf[Result.Session].result.session.view.generationId.nonEmpty
            }
            def search(word: String) = socket.request(Operation.Search(SearchQuery(word,SearchMode.Lexical,
              SearchFilter(None,None,None,None,Nil),10,0))).asInstanceOf[Result.Search].result.hits.map(_.session.id).toSet
            assertEquals(search("running"),Set(id))
            val expected=Option.when(stemming)(id).toSet
            assertEquals(search("run"),expected)
            assertEquals(hits(config.listenPort,token,"run"),expected)
            values(config.listenPort,token,"project","synthetic")
          }
        }}}
      }
    }}.unsafeRunSync()
  }

  test("reported memory identity asks on every start and cannot fall back to another process's answer") {
    ProviderStub.resource.use { stub => IO.blocking {
      val config=stub.configure(local)
      stub.serve(IdentityCases.manifest(config))
      written(memory(config,reported(config,stub.manifestUrl),false)) { path =>
        (1 to 2).foreach { _ =>
          val before=stub.manifestCalls.get
          serving(path,false) { Using.resource(HttpClient.newHttpClient())(client => assert(signIn(client,config).nonEmpty)) }
          assert(stub.manifestCalls.get>before)
        }
        stub.manifest=None
        assertEquals(command("serve-standby",path),refusal("identity","model-identity-unknown","model-identity-unknown"))
      }
    }}.unsafeRunSync()
  }
}
