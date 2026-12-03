package blabber

import blabber.domain.{ConfigFault, Limits, LiveLimits}
import blabber.http.Http
import io.circe.Json
import io.circe.parser.parse
import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.file.{Files, Path}
import ponygirls.auth.IndexingPolicy
import ponygirls.auth.boundary.{DeclaredTokenConfig, DeclaredUserConfig, ImperativeAccountsConfig}
import ponygirls.runtime.JdbcPoolSizing
import scala.concurrent.duration.*

final class ConfigSuite extends munit.FunSuite {
  /** Tests run in `blabber/server`. */
  private val example = Path.of("..", "docs", "config.example.json")
  private lazy val exampleJson: Json = parse(Files.readString(example)).fold(throw _, identity)
  private val temp = new blabber.support.TempPaths
  override def afterEach(context: AfterEach): Unit = try temp.release() finally super.afterEach(context)
  private def write(json: Json): Path = Files.writeString(temp.file("blabber-config", ".json"), json.noSpaces)
  private def change(path: List[String], value: Option[Json]): Json = {
    val parent = path.init.foldLeft(exampleJson.hcursor: io.circe.ACursor)(_.downField(_))
    value.fold(parent.downField(path.last).delete)(replacement => parent.withFocus(_.mapObject(_.add(path.last, replacement)))).top.getOrElse(fail("no such member: " + path))
  }
  private def refused(json: Json): String = intercept[ConfigFault](Config.load(write(json))).message

  test("the example configuration loads and carries the production values") {
    val config = Config.load(example)
    assertEquals((config.listenHost, config.listenPort, config.maxConnections, config.webRoot), ("127.0.0.1", 47333, 1024, None))
    assertEquals(config.limits, Limits(bodyBytes = 8192, recipients = 16, participantsPerRoom = 64, postsPerMinute = 20, duplicateWindow = 60000.millis,
      pullMaxWait = 25000.millis, pullMaxLimit = 50, historyMaxLimit = 100))
    assertEquals(config.live, LiveLimits(socketsPerAccount = 32, socketsPerSession = 8, frameBytes = 1024, queuedFrames = 64, queuedBytes = 65536))
    assertEquals(config.presenceWindow, 60000.millis)
    assertEquals(config.retention, RetentionConfig(defaultDays = 30, sweepInterval = 3600000.millis))
    assertEquals(config.administrators, AdministratorsConfig(othersDirect = false))
    assertEquals(config.indexing, IndexingPolicy(defaultEnabled = true, allowOptIn = false, allowOptOut = false))
    assertEquals(config.authReload, 1000.millis)
    assertEquals(config.retrieval, RetrievalConfig(blabber.retrieval.ProjectionPolicy(8192), None, maxConcurrent = 2, maxQueued = 8, batchSize = 4,
      leaseSeconds = 120, pollInterval = 500.millis))
    assertEquals(config.database.limits.maxConnections, 12)
    assertEquals(config.databasePool, JdbcPoolSizing.partitioned(config.database.limits, None, None, 0).toOption.get)
    assertEquals(config.databaseStartWait, 120.seconds)
    // Design 4.2 and 4.10: the operator, a person and an administrator with a login and no token; a service account with a token.
    assertEquals(config.auth.users, Vector(
      DeclaredUserConfig("operator", "human", "Operator", Vector.empty, Some("operator"), Some("/var/lib/blabber/credentials/operator.pbkdf2"), enabled = true, admin = true),
      DeclaredUserConfig("ci", "agent", "CI service", Vector(DeclaredTokenConfig("default", "/var/lib/blabber/credentials/ci.sha256")), None, None, enabled = true,
        admin = false)))
    assertEquals((config.auth.reinstatedIds, config.auth.cookieSecure, config.auth.allowedHosts, config.auth.allowedOrigins, config.auth.insecureHttpOrigins),
      (Vector.empty, true, Vector("chat.example", "localhost"), Vector("https://chat.example:8448"), Vector.empty))
    assertEquals(config.auth.accounts, ImperativeAccountsConfig(enabled = false, None, signupEnabled = false, requireApproval = true, maxUsers = 100,
      enrollmentEnabled = false, enrollmentTtlSeconds = 86400, None, Vector.empty))
    assertEquals(Http.maxRequestBytes(config.limits), 8192 * 6 + 16 * 68 + 8192)
  }

  test("the server builds its indexer with exactly the production bounds of one call of the index at start, 1 MiB of bodies and 100,000 chunks, whatever the configuration says of bodies and chunks") {
    val production = blabber.retrieval.PartBounds(bodyBytes = 1024 * 1024, chunks = 100000)
    assertEquals(Main.messageIndexer(Config.load(example)).bounds, production)
    // The smallest chunks, with the largest bodies they permit.
    val smallChunks = change(List("limits", "bodyBytes"), Some(Json.fromInt(249999))).hcursor.downField("retrieval").downField("maxChunkBytes").set(Json.fromInt(4)).top.get
    assertEquals(Main.messageIndexer(Config.load(write(smallChunks))).bounds, production)
  }

  test("every member is required: a configuration without one names it") {
    val members = List(
      List("listenHost"), List("listenPort"), List("maxConnections"), List("webRoot"), List("database"), List("auth"), List("authReloadMs"), List("limits"), List("live"), List("presenceWindowMs"), List("retention"), List("administrators"), List("indexing"), List("retrieval"),
      List("database", "jdbcUrl"), List("database", "user"), List("database", "passwordFile"), List("database", "limits"),
      List("database", "limits", "maxConnections"), List("database", "limits", "maxQueued"), List("database", "limits", "queueTimeoutMs"),
      List("database", "limits", "connectTimeoutMs"), List("database", "limits", "statementTimeoutMs"), List("database", "limits", "lockTimeoutMs"),
      List("database", "limits", "idleTransactionTimeoutMs"), List("database", "limits", "socketTimeoutMs"),
      List("auth", "users"), List("auth", "reinstatedIds"), List("auth", "cookieSecure"), List("auth", "allowedHosts"), List("auth", "allowedOrigins"),
      List("auth", "insecureHttpOrigins"), List("auth", "accounts"), List("auth", "accounts", "enabled"), List("auth", "accounts", "keyFile"),
      List("auth", "accounts", "signup"), List("auth", "accounts", "enrollment"), List("auth", "accounts", "issuer"), List("auth", "accounts", "reservedUsernames"),
      List("auth", "accounts", "signup", "enabled"), List("auth", "accounts", "signup", "requireApproval"), List("auth", "accounts", "signup", "maxUsers"),
      List("auth", "accounts", "enrollment", "enabled"), List("auth", "accounts", "enrollment", "ttlSeconds"),
      List("limits", "bodyBytes"), List("limits", "recipients"), List("limits", "participantsPerRoom"), List("limits", "postsPerMinute"),
      List("limits", "duplicateWindowMs"), List("limits", "pullMaxWaitMs"), List("limits", "pullMaxLimit"), List("limits", "historyMaxLimit"),
      List("live", "socketsPerAccount"), List("live", "socketsPerSession"), List("live", "frameBytes"), List("live", "queuedFrames"), List("live", "queuedBytes"),
      List("retention", "defaultDays"), List("retention", "sweepIntervalMs"), List("administrators", "othersDirect"), List("indexing", "defaultEnabled"),
      List("indexing", "allowOptIn"), List("indexing", "allowOptOut"),
      List("retrieval", "maxChunkBytes"), List("retrieval", "embedding"), List("retrieval", "maxConcurrent"), List("retrieval", "maxQueued"),
      List("retrieval", "batchSize"), List("retrieval", "leaseSeconds"), List("retrieval", "pollIntervalMs"))
    members.foreach(path => assertEquals(refused(change(path, None)), "invalid configuration: " + path.mkString("."), path.toString))
    val user = exampleJson.hcursor.downField("auth").downField("users").downArray
    List("id", "type", "displayName", "login", "passwordHashFile", "admin", "enabled", "tokens").foreach { member =>
      assertEquals(refused(user.downField(member).delete.top.getOrElse(fail("no member " + member))), "invalid configuration: auth.users[0]." + member)
    }
    val agent = exampleJson.hcursor.downField("auth").downField("users").downN(1)
    assertEquals(refused(agent.downField("tokens").downArray.downField("hashFile").delete.top.get), "invalid configuration: auth.users[1].tokens[0].hashFile")
  }

  test("unknown members, wrong types and values out of range are refused by member name, without the value") {
    val secret = "sentinel-value-that-must-not-be-printed"
    def at(path: String*)(value: Json): String = refused(change(path.toList, Some(value)))
    assertEquals(at("extra")(Json.fromString(secret)), "invalid configuration: (unknown member)")
    assertEquals(at("limits", "extra")(Json.fromInt(1)), "invalid configuration: limits.(unknown member)")
    assertEquals(at("listenPort")(Json.fromString("47333")), "invalid configuration: listenPort")
    assertEquals(at("listenPort")(Json.fromInt(0)), "invalid configuration: listenPort")
    assertEquals(at("listenPort")(Json.fromInt(65536)), "invalid configuration: listenPort")
    assertEquals(at("listenHost")(Json.fromString("")), "invalid configuration: listenHost")
    assertEquals(at("listenHost")(Json.fromString("not a host")), "invalid configuration: listenHost")
    assertEquals(Config.load(write(change(List("listenHost"), Some(Json.fromString("::1"))))).listenHost, "::1")
    assertEquals(Config.load(write(change(List("listenHost"), Some(Json.fromString("blabber.example"))))).listenHost, "blabber.example")
    assertEquals(at("maxConnections")(Json.fromInt(0)), "invalid configuration: maxConnections")
    // The web root: an absolute path of a directory, or null.
    assertEquals(at("webRoot")(Json.fromString("relative/" + secret)), "invalid configuration: webRoot")
    assertEquals(at("webRoot")(Json.fromString("/nonexistent/" + secret)), "invalid configuration: webRoot")
    assertEquals(at("webRoot")(Json.fromString(example.toAbsolutePath.toString)), "invalid configuration: webRoot")
    assertEquals(at("webRoot")(Json.fromBoolean(true)), "invalid configuration: webRoot")
    val directory = example.toAbsolutePath.getParent
    assertEquals(Config.load(write(change(List("webRoot"), Some(Json.fromString(directory.toString))))).webRoot, Some(directory))
    assertEquals(at("limits", "bodyBytes")(Json.fromInt(0)), "invalid configuration: limits.bodyBytes")
    assertEquals(at("limits", "postsPerMinute")(Json.fromDoubleOrNull(1.5)), "invalid configuration: limits.postsPerMinute")
    assertEquals(at("limits", "pullMaxWaitMs")(Json.fromInt(Config.MaxPullWait.toMillis.toInt + 1)), "invalid configuration: limits.pullMaxWaitMs")
    assertEquals(at("limits", "pullMaxLimit")(Json.fromInt(0)), "invalid configuration: limits.pullMaxLimit")
    assertEquals(at("presenceWindowMs")(Json.fromInt(999)), "invalid configuration: presenceWindowMs")
    assertEquals(at("live", "extra")(Json.fromInt(1)), "invalid configuration: live.(unknown member)")
    assertEquals(at("live", "socketsPerSession")(Json.fromInt(0)), "invalid configuration: live.socketsPerSession")
    // An account holds its sessions' sockets: a limit per account below the one per session is refused.
    assertEquals(at("live", "socketsPerAccount")(Json.fromInt(7)), "invalid configuration: live.socketsPerAccount")
    assertEquals(Config.load(write(change(List("live", "socketsPerAccount"), Some(Json.fromInt(8))))).live.socketsPerAccount, 8)
    assertEquals(at("live", "socketsPerAccount")(Json.fromInt(Config.MaxLiveSockets + 1)), "invalid configuration: live.socketsPerAccount")
    assertEquals(at("live", "frameBytes")(Json.fromInt(Config.MinLiveFrameBytes - 1)), "invalid configuration: live.frameBytes")
    assertEquals(at("live", "frameBytes")(Json.fromInt(Config.MaxLiveFrameBytes + 1)), "invalid configuration: live.frameBytes")
    assertEquals(at("live", "queuedFrames")(Json.fromInt(0)), "invalid configuration: live.queuedFrames")
    assertEquals(at("live", "queuedBytes")(Json.fromInt(Config.MinLiveQueuedBytes - 1)), "invalid configuration: live.queuedBytes")
    assertEquals(at("live", "queuedBytes")(Json.fromString("65536")), "invalid configuration: live.queuedBytes")
    assertEquals(at("retention", "defaultDays")(Json.fromInt(0)), "invalid configuration: retention.defaultDays")
    assertEquals(at("retention", "sweepIntervalMs")(Json.fromInt(999)), "invalid configuration: retention.sweepIntervalMs")
    assertEquals(at("administrators", "othersDirect")(Json.fromString("true")), "invalid configuration: administrators.othersDirect")
    assertEquals(at("administrators", "extra")(Json.fromBoolean(true)), "invalid configuration: administrators.(unknown member)")
    assertEquals(Config.load(write(change(List("administrators", "othersDirect"), Some(Json.True)))).administrators, AdministratorsConfig(othersDirect = true))
    assertEquals(at("database", "jdbcUrl")(Json.fromString(s"jdbc:postgresql://user:$secret@127.0.0.1/blabber")), "invalid configuration: database")
    assertEquals(at("database", "passwordFile")(Json.fromString("relative/" + secret)), "invalid configuration: database")
    assertEquals(at("database", "limits", "startWaitMs")(Json.fromInt(999)), "invalid configuration: database.limits.startWaitMs")
    assertEquals(at("database", "limits", "requestConnections")(Json.fromInt(4)), "invalid configuration: database.limits.requestConnections")
    val user = exampleJson.hcursor.downField("auth").downField("users").downArray
    val agent = exampleJson.hcursor.downField("auth").downField("users").downN(1)
    assertEquals(refused(agent.downField("tokens").downArray.downField("hashFile").set(Json.fromString("relative/" + secret)).top.get),
      "invalid configuration: auth.users[1].tokens[0].hashFile")
    assertEquals(refused(user.downField("passwordHashFile").set(Json.fromString("relative/" + secret)).top.get), "invalid configuration: auth.users[0].passwordHashFile")
    assertEquals(refused(user.downField("login").set(Json.fromInt(1)).top.get), "invalid configuration: auth.users[0].login")
    assertEquals(refused(user.downField("admin").set(Json.fromString("true")).top.get), "invalid configuration: auth.users[0].admin")
    assertEquals(at("auth", "reinstatedIds")(Json.fromString(secret)), "invalid configuration: auth.reinstatedIds")
    assertEquals(at("auth", "allowedHosts")(Json.arr(Json.fromInt(1))), "invalid configuration: auth.allowedHosts")
    assertEquals(at("auth", "cookieSecure")(Json.Null), "invalid configuration: auth.cookieSecure")
    assertEquals(at("auth", "extra")(Json.True), "invalid configuration: auth.(unknown member)")
    def account(path: String*)(value: Json): String = refused(change("auth" :: "accounts" :: path.toList, Some(value)))
    assertEquals(account("keyFile")(Json.fromString("relative/" + secret)), "invalid configuration: auth.accounts.keyFile")
    assertEquals(account("signup", "maxUsers")(Json.fromInt(0)), "invalid configuration: auth.accounts.signup.maxUsers")
    assertEquals(account("signup", "maxUsers")(Json.fromInt(1001)), "invalid configuration: auth.accounts.signup.maxUsers")
    assertEquals(account("enrollment", "ttlSeconds")(Json.fromInt(299)), "invalid configuration: auth.accounts.enrollment.ttlSeconds")
    assertEquals(account("enrollment", "ttlSeconds")(Json.fromInt(604801)), "invalid configuration: auth.accounts.enrollment.ttlSeconds")
    assertEquals(account("issuer")(Json.fromInt(1)), "invalid configuration: auth.accounts.issuer")
    assertEquals(account("reservedUsernames")(Json.Null), "invalid configuration: auth.accounts.reservedUsernames")
    assertEquals(at("authReloadMs")(Json.fromInt(99)), "invalid configuration: authReloadMs")
    assertEquals(at("authReloadMs")(Json.fromInt(60001)), "invalid configuration: authReloadMs")
    assertEquals(Config.load(write(change(List("authReloadMs"), Some(Json.fromInt(100))))).authReload, 100.millis)
    assertEquals(intercept[ConfigFault](Config.load(Files.writeString(temp.file("blabber-config", ".json"), s"""{"listenHost": "$secret" """))).message,
      "configuration is not valid JSON")
    assertEquals(intercept[ConfigFault](Config.load(Path.of("/nonexistent/blabber.json"))).message, "unreadable configuration file")
  }

  test("the configuration file is read only when it is a regular file after its links (the reload reads it again): a FIFO is refused without being opened, a directory too; a link to a file is followed") {
    import cats.effect.IO
    import cats.effect.unsafe.implicits.global
    val directory = temp.directory("blabber-config")
    val fifo = blabber.support.Fifo.make(directory.resolve("config.fifo"))
    val outcome = blabber.support.Fifo.probe(fifo)(IO.blocking(Config.load(fifo)).attempt).unsafeRunSync()
    assertEquals(outcome.map(_.left.toOption.collect { case fault: ConfigFault => fault.message }), Right(Some("configuration file is not a regular file")))
    assertEquals(intercept[ConfigFault](Config.load(directory)).message, "configuration file is not a regular file")
    val link = Files.createSymbolicLink(directory.resolve("config.json"), write(exampleJson).toAbsolutePath)
    assertEquals(Config.load(link).listenHost, Config.load(example).listenHost)
  }

  /** An embedding endpoint of the shape of Haystack's, with this test's own values. */
  private def endpoint(credentialFile: String): Json = parse(s"""{"operationUrl":"http://127.0.0.1:9/v1/embeddings","model":"embedder","revision":"r1",
    "dimensions":8,"sendDimensions":false,"documentPrefix":"passage: ","queryPrefix":"query: ","normalization":"cosine","credentialFile":"$credentialFile",
    "deadlineMs":30000,"maxResponseBytes":1048576,"maxBatch":16,"maxInputBytes":16384,"maxRequestBytes":1048576}""").fold(throw _, identity)
  private def withEmbedding(credentialFile: String)(edit: Json => Json): Json = change(List("retrieval", "embedding"), Some(edit(endpoint(credentialFile))))

  test("retrieval: an embedding endpoint is the shared description, refused by member; a chunk with its prefix and a batch must fit it") {
    val loaded = Config.load(write(withEmbedding("/run/credentials/embedder")(identity)))
    assertEquals(loaded.retrieval.embedding.map(e => (e.model, e.revision, e.dimensions, e.documentPrefix, e.maxBatch, e.deadline)),
      Some(("embedder", "r1", 8, "passage: ", 16, 30.seconds)))
    def refusedWith(edit: Json => Json): String = refused(withEmbedding("/run/credentials/embedder")(edit))
    assertEquals(refusedWith(_.mapObject(_.remove("model"))), "invalid configuration: retrieval.embedding.model")
    assertEquals(refusedWith(_.mapObject(_.add("extra", Json.True))), "invalid configuration: retrieval.embedding.(unknown member)")
    assertEquals(refusedWith(_.mapObject(_.add("normalization", Json.fromString("dot")))), "invalid configuration: retrieval.embedding")
    assertEquals(refusedWith(_.mapObject(_.add("operationUrl", Json.fromString("ftp://127.0.0.1/embeddings")))), "invalid configuration: retrieval.embedding")
    assertEquals(refusedWith(_.mapObject(_.add("maxBatch", Json.fromInt(3)))), "invalid configuration: retrieval.batchSize")
    assertEquals(refusedWith(_.mapObject(_.add("maxInputBytes", Json.fromInt(8192)))), "invalid configuration: retrieval.maxChunkBytes")
    assertEquals(refused(withEmbedding("relative/credential")(identity)), "invalid configuration: retrieval.embedding.credentialFile")
    assertEquals(refused(change(List("retrieval", "embedding"), Some(Json.fromString("http://127.0.0.1:9")))), "invalid configuration: retrieval.embedding")
    def at(path: String*)(value: Json): String = refused(change(path.toList, Some(value)))
    assertEquals(at("retrieval", "maxChunkBytes")(Json.fromInt(3)), "invalid configuration: retrieval.maxChunkBytes")
    assertEquals(at("retrieval", "maxChunkBytes")(Json.fromInt(256 * 1024 + 1)), "invalid configuration: retrieval.maxChunkBytes")
    assertEquals(at("retrieval", "leaseSeconds")(Json.fromInt(2)), "invalid configuration: retrieval.leaseSeconds")
    assertEquals(at("retrieval", "pollIntervalMs")(Json.fromInt(0)), "invalid configuration: retrieval.pollIntervalMs")
    assertEquals(at("retrieval", "batchSize")(Json.fromInt(0)), "invalid configuration: retrieval.batchSize")
    assertEquals(at("retrieval", "maxConcurrent")(Json.fromInt(0)), "invalid configuration: retrieval.maxConcurrent")
    assertEquals(at("retrieval", "extra")(Json.True), "invalid configuration: retrieval.(unknown member)")
    assertEquals(at("indexing", "defaultEnabled")(Json.fromString("true")), "invalid configuration: indexing.defaultEnabled")
    assertEquals(at("indexing", "allowOptOut")(Json.fromInt(1)), "invalid configuration: indexing.allowOptOut")
    assertEquals(at("indexing", "extra")(Json.True), "invalid configuration: indexing.(unknown member)")
    val indexing = Json.obj("defaultEnabled" -> Json.False, "allowOptIn" -> Json.True, "allowOptOut" -> Json.False)
    assertEquals(Config.load(write(change(List("indexing"), Some(indexing)))).indexing, IndexingPolicy(defaultEnabled = false, allowOptIn = true, allowOptOut = false))
  }

  test("U13-06: every body the limits admit must fit the library's bound on a source's chunks; the boundary is accepted, one byte more refused") {
    def sized(bodyBytes: Int, maxChunkBytes: Int): Json =
      change(List("limits", "bodyBytes"), Some(Json.fromInt(bodyBytes))).hcursor.downField("retrieval").downField("maxChunkBytes").set(Json.fromInt(maxChunkBytes)).top.get
    // 2 * (249999 / 5) + 1 = 99999 chunks at most; 250000 bytes could be 100001.
    assertEquals(Config.load(write(sized(249999, 4))).retrieval.policy.maxChunkBytes, 4)
    assertEquals(refused(sized(250000, 4)), "invalid configuration: retrieval.maxChunkBytes")
    assertEquals(refused(sized(1024 * 1024, 4)), "invalid configuration: retrieval.maxChunkBytes")
    assertEquals(Config.load(write(sized(1024 * 1024, 21))).limits.bodyBytes, 1024 * 1024)
  }

  test("U13-06: the largest document batch the settings allow must fit the request budget, as the shared client serialises and checks it") {
    import cats.effect.unsafe.implicits.global
    // One input of 4096 control characters, each escaped as six: the request the shared client builds, byte for byte (larger
    // than the largest query's, which the budget must carry too).
    val chunk = 4096
    val exact = "{\"model\":\"embedder\",\"input\":[\"" + "\\u0001" * chunk + "\"],\"encoding_format\":\"float\"}"
    val budget = exact.getBytes("UTF-8").length
    def configured(maxRequestBytes: Int): Json = withEmbedding("/run/credentials/embedder")(_.mapObject(_.add("documentPrefix", Json.fromString(""))
      .add("maxRequestBytes", Json.fromInt(maxRequestBytes)))).hcursor.downField("retrieval").withFocus(_.mapObject(_.add("maxChunkBytes", Json.fromInt(chunk))
      .add("batchSize", Json.fromInt(1)))).top.get
    val accepted = Config.load(write(configured(budget)))
    val endpoint = accepted.retrieval.embedding.get
    assertEquals(Config.EmbeddingSizes.worstDocumentRequest(endpoint, chunk, 1), budget.toLong)
    assertEquals(refused(configured(budget - 1)), "invalid configuration: retrieval.embedding.maxRequestBytes")
    // The shared client sends that batch within the budget and refuses one byte more of it.
    val credential = temp.file("blabber-credential", "")
    val sent = new java.util.concurrent.ConcurrentLinkedQueue[String]
    val transport = org.http4s.client.Client.fromHttpApp(org.http4s.HttpApp[cats.effect.IO](request => request.as[String].map { body =>
      sent.add(body)
      org.http4s.Response[cats.effect.IO](org.http4s.Status.Ok).withEntity("""{"data":[{"index":0,"embedding":[1,0,0,0,0,0,0,0]}]}""")
    }))
    val within = endpoint.copy(credentialFile = credential.toString, dimensions = 8)
    ponygirls.retrieval.EmbeddingClient.make(transport, within, 1, 0, ponygirls.retrieval.EmbeddingTelemetry.noop)
      .flatMap(_.documents(List("\u0001" * chunk))).unsafeRunSync()
    assertEquals(sent.toArray.toVector, Vector(exact))
    val beyond = ponygirls.retrieval.EmbeddingClient.make(transport, within.copy(maxRequestBytes = budget - 1), 1, 0, ponygirls.retrieval.EmbeddingTelemetry.noop)
      .flatMap(_.documents(List("\u0001" * chunk))).attempt.unsafeRunSync()
    assert(beyond.isLeft)
    assertEquals(sent.size, 1)
  }

  test("F8: a response bound below the smallest decodable answer and a query budget that cannot carry the largest query are refused") {
    def at(edit: Json => Json): Json = withEmbedding("/run/credentials/embedder")(edit)
    val endpoint = Config.load(write(at(identity))).retrieval.embedding.get
    // batchSize 4, 8 dimensions: {"data":[{"index":0,"embedding":[1,0,0,0,0,0,0,0]},...]}
    val answer = """{"data":[""" + (0 until 4).map(i => s"""{"index":$i,"embedding":[1,0,0,0,0,0,0,0]}""").mkString(",") + "]}"
    assertEquals(Config.EmbeddingSizes.smallestAnswer(endpoint, 4), answer.length.toLong)
    assertEquals(Config.load(write(at(_.mapObject(_.add("maxResponseBytes", Json.fromInt(answer.length)))))).retrieval.embedding.map(_.maxResponseBytes), Some(answer.length))
    assertEquals(refused(at(_.mapObject(_.add("maxResponseBytes", Json.fromInt(answer.length - 1))))), "invalid configuration: retrieval.embedding.maxResponseBytes")
    assertEquals(refused(at(_.mapObject(_.add("maxResponseBytes", Json.fromInt(1))))), "invalid configuration: retrieval.embedding.maxResponseBytes")
    // The largest query: 2048 UTF-16 units of three UTF-8 bytes after the prefix "query: " (7 bytes).
    def narrow(maxInputBytes: Int): Json = at(_.mapObject(_.add("maxInputBytes", Json.fromInt(maxInputBytes)).add("documentPrefix", Json.fromString(""))))
      .hcursor.downField("retrieval").withFocus(_.mapObject(_.add("maxChunkBytes", Json.fromInt(4096)))).top.get
    assertEquals(Config.load(write(narrow(6144 + 7))).retrieval.embedding.map(_.maxInputBytes), Some(6151))
    assertEquals(refused(narrow(6144 + 6)), "invalid configuration: retrieval.embedding.maxInputBytes")
    assertEquals(refused(at(_.mapObject(_.add("queryPrefix", Json.fromString("q" * 16384))))), "invalid configuration: retrieval.embedding.maxInputBytes")
    // Every query unit escaped as six bytes in a request: 2048 * 6 = 12288 bytes beyond the envelope and the prefix.
    val query = Config.EmbeddingSizes.worstQueryRequest(endpoint, 2048)
    assertEquals(query, ("""{"model":"embedder","input":["query: """ + "\\u0001" * 2048 + """"],"encoding_format":"float"}""").length.toLong)
  }

  test("F9: the worst-case sizes are counted, never built: the largest chunk and batch against a small request budget are refused at once") {
    val huge = withEmbedding("/run/credentials/embedder")(_.mapObject(_.add("maxBatch", Json.fromInt(1024)).add("maxInputBytes", Json.fromInt(Int.MaxValue))
      .add("maxRequestBytes", Json.fromInt(1048576)).add("maxResponseBytes", Json.fromInt(Int.MaxValue))))
      .hcursor.downField("retrieval").withFocus(_.mapObject(_.add("maxChunkBytes", Json.fromInt(256 * 1024)).add("batchSize", Json.fromInt(1024)))).top.get
    assertEquals(refused(huge), "invalid configuration: retrieval.embedding.maxRequestBytes")
    val endpoint = Config.load(write(withEmbedding("/run/credentials/embedder")(identity))).retrieval.embedding.get
    // 1024 chunks of 262144 bytes, six bytes each, with the document prefix and commas: beyond 1.5 GiB, as a number.
    assertEquals(Config.EmbeddingSizes.worstDocumentRequest(endpoint, 256 * 1024, 1024),
      Config.EmbeddingSizes.worstDocumentRequest(endpoint, 0, 1024) + 1024L * 6 * 256 * 1024)
  }

  test("the optional database members are those of the shared runtime") {
    val limits = exampleJson.hcursor.downField("database").downField("limits")
    val sized = limits.withFocus(_.mapObject(_.add("startWaitMs", Json.fromInt(5000)).add("requestConnections", Json.fromInt(6)).add("backgroundConnections", Json.fromInt(2)))).top.get
    val config = Config.load(write(sized))
    assertEquals(config.databaseStartWait, 5.seconds)
    assertEquals((config.databasePool.request, config.databasePool.background), (6, 2))
  }

  /** What a start that fails prints: one line on standard error. */
  private def startFailure(arguments: String*): (cats.effect.ExitCode, String) = {
    import cats.effect.unsafe.implicits.global
    val captured = new ByteArrayOutputStream
    val original = System.err
    System.setErr(new PrintStream(captured, true))
    try (Main.run(arguments.toList).unsafeRunSync(), captured.toString) finally System.setErr(original)
  }

  test("check-config accepts the example with readable credential files and reports a failure as one sanitized line") {
    val credentials = blabber.support.Credentials.create(temp)
    val token = credentials.token()
    val password = credentials.file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray) + "\n")
    val digest = credentials.file("ci.sha256", credentials.digestHex(token) + "\n")
    val users = exampleJson.hcursor.downField("auth").downField("users")
    /** The example with the operator's password-hash file and the service account's digest file replaced; `operatorTokens`
      * the operator's tokens. */
    def configured(passwordFile: String, digestFile: String, operatorTokens: Json = Json.arr()): Path = write(
      users.downArray.downField("passwordHashFile").set(Json.fromString(passwordFile)).up.downField("tokens").set(operatorTokens).up.up
        .downN(1).downField("tokens").downArray.downField("hashFile").set(Json.fromString(digestFile)).top.get)
    assertEquals(startFailure("check-config", configured(password, digest).toString), (cats.effect.ExitCode.Success, ""))
    val leaked = credentials.file("leaked", token + "\n")
    val (code, line) = startFailure("check-config", configured(password, leaked).toString)
    assertEquals(code, cats.effect.ExitCode.Error)
    assertEquals(line, "blabber failure stage=config code=config error=ConfigFault message=\"invalid configuration: auth.users.tokens.hashFile (malformed credential file)\"\n")
    assert(!line.contains(token))
    val twice = Json.arr(Json.obj("id" -> Json.fromString("cli"), "hashFile" -> Json.fromString(digest)))
    assertEquals(startFailure("check-config", configured(password, digest, twice).toString), (cats.effect.ExitCode.Error,
      "blabber failure stage=config code=config error=ConfigFault message=\"invalid configuration: auth.users.tokens.hashFile (one digest for two tokens)\"\n"))
    assertEquals(startFailure("check-config", configured(digest, digest).toString), (cats.effect.ExitCode.Error,
      "blabber failure stage=config code=config error=ConfigFault message=\"invalid configuration: auth.users.passwordHashFile (unreadable or invalid password hash)\"\n"))
    // check-config refuses what serve would refuse: a listen host that is none.
    val invalidHost = write(change(List("listenHost"), Some(Json.fromString("not a host"))))
    assertEquals(startFailure("check-config", invalidHost.toString),
      (cats.effect.ExitCode.Error, "blabber failure stage=config code=config error=ConfigFault message=\"invalid configuration: listenHost\"\n"))
    val (missingCode, missingLine) = startFailure("check-config", write(change(List("limits", "bodyBytes"), None)).toString)
    assertEquals((missingCode, missingLine), (cats.effect.ExitCode.Error, "blabber failure stage=config code=config error=ConfigFault message=\"invalid configuration: limits.bodyBytes\"\n"))
  }

  test("check-config reads the web root as serve does: a symbolic link inside it is refused, named relative to it") {
    val credentials = blabber.support.Credentials.create(temp)
    val password = credentials.file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray) + "\n")
    val digest = credentials.file("ci.sha256", credentials.digestHex(credentials.token()) + "\n")
    val outside = Files.writeString(temp.file("blabber-outside", ".txt"), "outside-content-canary")
    val root = temp.directory("blabber-web")
    Files.writeString(root.resolve("index.html"), "<!doctype html>")
    val users = exampleJson.hcursor.downField("auth").downField("users")
    val configured = write(users.downArray.downField("passwordHashFile").set(Json.fromString(password)).up.up
      .downN(1).downField("tokens").downArray.downField("hashFile").set(Json.fromString(digest)).top.get
      .mapObject(_.add("webRoot", Json.fromString(root.toString))))
    assertEquals(startFailure("check-config", configured.toString), (cats.effect.ExitCode.Success, ""))
    Files.createSymbolicLink(root.resolve("linked.txt"), outside)
    assertEquals(startFailure("check-config", configured.toString), (cats.effect.ExitCode.Error,
      "blabber failure stage=web-root code=config error=ConfigFault message=\"invalid configuration: webRoot: linked.txt is a symbolic link\"\n"))
  }

  test("limits.recipients is admitted up to 256 and limits.participantsPerRoom up to 1 024, each refused one above: the two bounds are Limits.MaxRecipients and Limits.MaxParticipantsPerRoom, from which the storage on ClickHouse counts what a message weighs") {
    assertEquals((Limits.MaxRecipients, Limits.MaxParticipantsPerRoom), (256, 1024))
    def limits(member: String, value: Int): Json = change(List("limits", member), Some(Json.fromInt(value)))
    assertEquals(Config.load(write(limits("recipients", 256))).limits.recipients, Limits.MaxRecipients)
    assertEquals(refused(limits("recipients", 257)), "invalid configuration: limits.recipients")
    assertEquals(Config.load(write(limits("participantsPerRoom", 1024))).limits.participantsPerRoom, Limits.MaxParticipantsPerRoom)
    assertEquals(refused(limits("participantsPerRoom", 1025)), "invalid configuration: limits.participantsPerRoom")
  }
}
