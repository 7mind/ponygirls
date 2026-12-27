package manure

import cats.effect.{Deferred,IO,Resource}
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.net.{HttpURLConnection,Proxy,URI}
import java.nio.file.{Files,Path}
import java.util.UUID
import manure.{api => wire}
import munit.FunSuite
import ponygirls.mongodb.{OwnedMongo,TestDatabase as MongoDatabase}
import ponygirls.retrieval.{EmbeddingManifest,EmbeddingSpace}
import scala.util.Using

object MainHttpFixture:
  final case class Settings(path: Path,ownerToken: String)

  /** Use the fixture's users, credential paths and fresh payload root, but let Main build the ports. */
  def configure(config: Config,token: String)(edit: Json => Json): IO[Settings] = IO.blocking {
    val parent = config.dataDir.getParent
    val base = CurrentWire.parse(Files.readString(parent.resolve("config.json")))
    val apiOnly = base.mapObject(_.add("dashboard_dir",Json.Null).add("unlock_shell_dir",Json.Null).add("viewer_dir",Json.Null))
    Settings(Files.writeString(parent.resolve("main.json"),edit(apiOnly).noSpaces),token)
  }

  def memory(base: Json): Json = base.mapObject(_.remove("database").add("storage",Json.fromString("memory")))

  def serve[A](settings: Settings)(test: String => IO[A]): IO[A] = for
    ready <- Deferred[IO,String]
    result <- IO.race(Main.runServer(settings.path.toString,(origin,_) => ready.complete(origin).void),ready.get.flatMap(test))
    value <- result match
      case Left(_) => IO.raiseError(new AssertionError("Main exited before the HTTP scenario completed"))
      case Right(value) => IO.pure(value)
  yield value

  final case class Response(status: Int,body: String,contentRange: Option[String]):
    def json: Json = CurrentWire.parse(body)

  /** A real loopback request. Close each connection so no idle keep-alive outlives the scenario. */
  def request(origin: String,method: String,path: String,body: Option[Array[Byte]],
      headers: (String,String)*): IO[Response] = IO.blocking {
    val connection = URI.create(origin + path).toURL.openConnection(Proxy.NO_PROXY).asInstanceOf[HttpURLConnection]
    try
      connection.setRequestMethod(method)
      connection.setConnectTimeout(5000)
      connection.setReadTimeout(10000)
      connection.setInstanceFollowRedirects(false)
      connection.setRequestProperty("Connection","close")
      headers.foreach((name,value) => connection.setRequestProperty(name,value))
      body.foreach { bytes =>
        connection.setDoOutput(true)
        connection.setFixedLengthStreamingMode(bytes.length)
        Using.resource(connection.getOutputStream)(_.write(bytes))
      }
      val status = connection.getResponseCode
      val stream = if status < 400 then connection.getInputStream else connection.getErrorStream
      val text = Option(stream).fold("")(input => Using.resource(input)(s => Exact.string(s.readAllBytes())))
      Response(status,text,Option(connection.getHeaderField("Content-Range")))
    finally connection.disconnect()
  }

/** The shared HttpContract suites exercise all routes; these cases make the same wire calls through Main's real
  * config loader, storage wiring, startup and listening server. */
abstract class MainHttpContract(persistent: Boolean,modelsAvailable: Boolean) extends FunSuite:
  import MainHttpFixture.*

  protected def settings: Resource[IO,Settings]
  private val bytes = Exact.utf8("0123456789")
  private val sha = SecretCodec.sha256(bytes)
  private val name = "Main smoke needle"
  private val file = wire.ManifestEntry.File("report.txt",bytes.length.toLong,sha)

  protected def query(mode: wire.SearchMode): wire.Command =
    wire.Command.Search(wire.SearchQuery("needle",mode,wire.SearchFilter(None,None,None,Nil,None,None),1,None))

  private def submit(origin: String,message: wire.Command,token: Option[String]): IO[(UUID,Response)] =
    val id = UUID.randomUUID()
    val envelope = CurrentWire.encode(wire.ClientEnvelope.codecJson,wire.ClientEnvelope(id,"1.0.0",message))
    val headers = List("Content-Type" -> "application/json") ++ token.map(value => "Authorization" -> ("Bearer " + value))
    request(origin,"POST","/api/current",Some(Exact.utf8(envelope.noSpaces)),headers*).map(id -> _)

  protected def command(origin: String,message: wire.Command,token: Option[String]): IO[wire.Result] =
    submit(origin,message,token).map { (id,response) =>
      assertEquals(response.status,200,clue(response.body))
      val decoded = CurrentWire.decode(wire.ServerEnvelope.codecJson,response.json)
      assertEquals(decoded.requestId,id)
      decoded.result
    }

  private def readback(origin: String,token: String,id: String): IO[Unit] = for
    got <- command(origin,wire.Command.GetArtifact(id),Some(token))
    found <- command(origin,query(wire.SearchMode.Lexical),Some(token))
    downloaded <- request(origin,"GET",s"/api/current/artifacts/$id/files/report.txt/content",None,"Range" -> "bytes=2-4")
    _ <- IO {
      val artifact = got.asInstanceOf[wire.Result.ArtifactInfo].artifact
      assertEquals((artifact.artifactId,artifact.name,artifact.state),(id,name,wire.ArtifactState.Ready))
      val page = found.asInstanceOf[wire.Result.SearchResults].page
      assertEquals(page.hits.map(_.artifact.artifactId),List(id))
      assertEquals(downloaded,Response(206,"234",Some("bytes 2-4/10")))
    }
  yield ()

  test("Main accepts a generated upload, indexes it for lexical search and serves its bytes over HTTP") {
    settings.use { cfg =>
      val token = cfg.ownerToken
      serve(cfg) { origin => for
        denied <- submit(origin,wire.Command.Whoami(),None)
        _ <- IO(assertEquals(denied._2.status,401))
        models <- request(origin,"GET","/api/models/v1/summary",None)
        _ <- IO(assertEquals(models.status,if modelsAvailable then 401 else 404))
        created <- command(origin,wire.Command.InitUpload(name,wire.ArtifactKind.File,wire.Visibility.Public,None,List(file),Nil,None,None),Some(token))
        id = created.asInstanceOf[wire.Result.UploadInitialized].artifactId
        put <- request(origin,"PUT",s"/api/current/artifacts/$id/chunks?path=report.txt&offset=0",Some(bytes),
          "Authorization" -> ("Bearer " + token),"Content-Type" -> "application/octet-stream","X-Chunk-SHA256" -> sha)
        _ <- IO {
          assertEquals(put.status,200,clue(put.body))
          assertEquals(CurrentWire.decode(wire.ChunkReceipt.codecJson,put.json).receivedBytes,bytes.length.toLong)
        }
        finished <- command(origin,wire.Command.FinishUpload(id),Some(token))
        _ <- IO(assertEquals(finished,wire.Result.UploadFinished(id,wire.ArtifactState.Ready,s"$origin/view/$id"): wire.Result))
        _ <- readback(origin,token,id)
      yield id }.flatMap(id => if persistent then serve(cfg)(origin => readback(origin,token,id)) else IO.unit)
    }.unsafeRunSync()
  }

final class MainHttpClickHouseSuite extends MainHttpContract(persistent = true,modelsAvailable = false):
  import MainHttpFixture.*
  protected def settings: Resource[IO,Settings] = ClickHouseLeg.owned.evalMap { (deployment,store) =>
    val database = store.database
    val server = database.server
    val endpoint = Json.obj("url" -> Json.fromString(server.uri.toString),"user" -> Json.fromString(server.user),
      "database" -> Json.fromString(database.name))
    val block = server.passwordFile.fold(endpoint)(path => endpoint.mapObject(_.add("passwordFile",Json.fromString(path.toString))))
    configure(deployment.config,deployment.ownerToken)(_.mapObject(_.remove("database")
      .add("storage",Json.fromString("clickhouse")).add("clickhouse",block)))
  }

final class MainHttpMongoSuite extends MainHttpContract(persistent = true,modelsAvailable = false):
  import MainHttpFixture.*
  protected def settings: Resource[IO,Settings] = for
    deployment <- MemoryLeg.deployment
    database <- Resource.make(IO.blocking(new MongoDatabase(OwnedMongo.required)))(db => IO.blocking(db.close()))
    block = Json.obj("uri" -> Json.fromString(database.server.uri),"database" -> Json.fromString(database.name))
    cfg <- Resource.eval(configure(deployment.config,deployment.ownerToken)(_.mapObject(_.remove("database")
      .add("storage",Json.fromString("mongodb")).add("mongodb",block))))
  yield cfg

final class MainHttpPostgresSuite extends MainHttpContract(persistent = true,modelsAvailable = true):
  import MainHttpFixture.*
  protected def settings: Resource[IO,Settings] = BackendFixture.configuration.evalMap { (config,token,_) =>
    configure(config,token)(_.deepMerge(Json.obj("database" -> Json.obj(
      "user" -> Json.fromString(config.database.user),"passwordFile" -> Json.fromString(config.database.passwordFile.toString)))))
  }

final class MainHttpMemorySuite extends MainHttpContract(persistent = false,modelsAvailable = true):
  import MainHttpFixture.*
  protected def settings: Resource[IO,Settings] = MemoryLeg.deployment.evalMap(d => configure(d.config,d.ownerToken)(memory))

  /** The graph `serve` builds, over a registry of a mock world, which has the kind `dummy` (it asks nobody: its start
    * sends the browser to the service's own callback with its first person's id as the code). No listener: the
    * requests are given to the service's routes, which are told the port a listener would have been given. */
  test("Main's graph serves provider sign-in from the block as the configuration spells it, over the registry it is given and at the origin its listener serves: the policy, the start, the callback, the account read and the sign-in methods") {
    import org.http4s.{Header,Method,Request,Response,Uri}
    import org.typelevel.ci.CIString
    val Port = 47411
    val Listening = s"http://127.0.0.1:$Port"
    val Account = "/api/account/v1"
    def text(value: String): Json = Json.fromString(value)
    val sso = Json.obj("session_days" -> Json.fromInt(3),"password_form" -> text("folded"),
      "providers" -> Json.arr(Json.obj("name" -> text("people"),"kind" -> text("dummy"),"label" -> text("People"),"settings" -> Json.obj("people" -> Json.arr(
        Json.obj("id" -> text("mona"),"scope" -> text("people.example.org"),"subject" -> text("subject-of-mona"),"login" -> text("mona"),
          "asserted" -> Json.obj("team" -> text("staff"))))))),
      "rules" -> Json.arr(Json.obj("name" -> text("staff"),"provider" -> text("people"),"asserted" -> Json.obj("team" -> text("staff")),"outcome" -> text("admit"))))
    def request(method: Method,path: String,headers: (String,String)*): Request[IO] =
      Request[IO](method,Uri.unsafeFromString(path)).putHeaders((("Host" -> s"127.0.0.1:$Port") +: headers).map((name,value) => Header.Raw(CIString(name),value))*)
    def posting(path: String,body: String): Request[IO] =
      request(Method.POST,path,"Origin" -> Listening).withEntity(body).putHeaders(Header.Raw(CIString("Content-Type"),"application/json"))
    def cookies(response: Response[IO]): List[String] = response.headers.headers.filter(_.name == CIString("Set-Cookie")).map(_.value.takeWhile(_ != ';'))
    val world = ponygirls.auth.sso.ProviderWorld.mock(ponygirls.auth.sso.MemoryHosts(Map.empty),new distage.ModuleDef {})
    try MemoryLeg.deployment.use { deployment => for
      key <- IO.blocking(Files.writeString(deployment.config.dataDir.getParent.resolve("accounts.key"),ponygirls.auth.Secrets.generate()))
      cfg <- configure(deployment.config,deployment.ownerToken)(base => memory(base).mapObject(_.add("accounts",
        Json.obj("enabled" -> Json.True,"key_file" -> text(key.toString),"sso" -> sso))).hcursor.downField("users").withFocus(_.mapArray(_.map(user =>
          if user.hcursor.get[String]("id").contains("loginonly") then user.mapObject(_.add("admin",Json.True)) else user))).top.get)
      config <- IO.blocking(Config.load(cfg.path))
      _ <- Main.resourcesWithProviders(config,world.providers).use { services =>
        val app = services.http.app
        def json(response: Response[IO]): IO[Json] = response.as[String].map(CurrentWire.parse)
        for
          _ <- IO(services.http.setBoundPort(Port))
          policy <- app.run(request(Method.GET,Account + "/policy")).flatMap(json)
          start <- app.run(posting(Account + "/sso/people/start","{\"returnTo\":\"/\"}"))
          location <- json(start).map(_.hcursor.get[String]("location").toOption.get)
          back <- app.run(request(Method.GET,location.stripPrefix(Listening),"Sec-Fetch-Site" -> "cross-site","Cookie" -> cookies(start).mkString("; ")))
          session = cookies(back).find(_.startsWith("manure-dev=")).getOrElse(fail("the callback set no session cookie"))
          read <- app.run(request(Method.GET,Account,"Cookie" -> session))
          account <- json(read)
          admin <- app.run(posting(Account + "/login","{\"login\":\"loginonly\",\"password\":\"fixture-password\"}"))
          methods <- app.run(request(Method.GET,Account + "/admin/sign-in","Cookie" -> cookies(admin).mkString("; "))).flatMap(json)
          _ <- IO {
            assertEquals((policy.hcursor.get[String]("passwordForm").toOption,policy.hcursor.downField("providers").downArray.get[String]("label").toOption),
              (Some("folded"),Some("People")))
            assert(location.startsWith(s"$Listening$Account/sso/people/callback?"),"the provider's address is not of the origin the listener serves")
            assertEquals((back.status.code,read.status.code,account.hcursor.downField("user").get[String]("id").toOption),(303,200,Some("mona")))
            assertEquals((methods.hcursor.get[Int]("sessionDays").toOption,methods.hcursor.downField("providers").downArray.get[String]("redirect").toOption),
              (Some(3),Some(s"$Listening$Account/sso/people/callback")))
          }
        yield ()
      }
    yield () }.unsafeRunSync()
    finally world.close()
  }

  test("Main opens memory with a declared embedding space and serves a semantic query through its embedding client") {
    val space = EmbeddingSpace("main-smoke","test",8,true,"query: ","passage: ","cosine")
    ControlledEmbedding.serving(EmbeddingManifest(space,None)).use { service =>
      MemoryLeg.deployment.use { deployment => for
        key <- IO.blocking(Files.writeString(deployment.config.dataDir.getParent.resolve("embedding-key"),SecretCodec.token()+"\n"))
        block = Json.obj("operationUrl" -> Json.fromString(service.operationUrl),"credentialFile" -> Json.fromString(key.toString),
          "deadlineMs" -> Json.fromInt(5000),"maxResponseBytes" -> Json.fromInt(4194304),"maxBatch" -> Json.fromInt(8),
          "maxInputBytes" -> Json.fromInt(262144),"maxRequestBytes" -> Json.fromInt(4194304),"maxConcurrent" -> Json.fromInt(1),
          "maxQueued" -> Json.fromInt(4),"batchSize" -> Json.fromInt(8),"leaseSeconds" -> Json.fromInt(120),"pollIntervalMs" -> Json.fromInt(1000),
          "model" -> Json.fromString(space.model),"revision" -> Json.fromString(space.revision),"dimensions" -> Json.fromInt(space.dimensions),
          "sendDimensions" -> Json.fromBoolean(space.sendDimensions),"queryPrefix" -> Json.fromString(space.queryPrefix),
          "documentPrefix" -> Json.fromString(space.documentPrefix),"normalization" -> Json.fromString(space.normalization))
        cfg <- configure(deployment.config,deployment.ownerToken)(base => memory(base).mapObject(_.add("embedding",block)))
        _ <- serve(cfg) { origin => for
          reported <- command(origin,wire.Command.GetCapabilities(),None)
          result <- command(origin,query(wire.SearchMode.Semantic),Some(cfg.ownerToken))
          queries <- service.queries
          manifestReads <- service.asked
          _ <- IO {
            assertEquals(reported.asInstanceOf[wire.Result.CapabilityInfo].capabilities.searchModes,
              List(wire.SearchMode.Lexical,wire.SearchMode.Semantic,wire.SearchMode.Hybrid))
            assertEquals(result.asInstanceOf[wire.Result.SearchResults].page.hits,Nil)
            assertEquals((queries,manifestReads),(1,0))
          }
        yield () }
      yield () }
    }.unsafeRunSync()
  }
