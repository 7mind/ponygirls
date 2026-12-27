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
  /** The section `database` of a configuration that has it. */
  private def postgresql(config: Config): PostgresqlConfig = config.postgresql.getOrElse(fail("the section database"))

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
    assertEquals(postgresql(config).database.limits.maxConnections, 12)
    assertEquals(postgresql(config).pool, JdbcPoolSizing.partitioned(postgresql(config).database.limits, None, None, 0).toOption.get)
    assertEquals(postgresql(config).startWait, 120.seconds)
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
  /** The endpoint of a configuration whose embedding identity is declared. */
  private def declared(config: Config): ponygirls.retrieval.EmbeddingEndpoint = config.retrieval.embedding match {
    case Some(EmbeddingConfig.Declared(endpoint)) => endpoint
    case other => fail("the configuration declares no embedding identity: " + other)
  }

  test("retrieval: an embedding endpoint is the shared description, refused by member; a chunk with its prefix and a batch must fit it") {
    val loaded = Config.load(write(withEmbedding("/run/credentials/embedder")(identity)))
    assertEquals(Some(declared(loaded)).map(e => (e.model, e.revision, e.dimensions, e.documentPrefix, e.maxBatch, e.deadline)),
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

  /** The same endpoint as one whose service reports its identity: how the operation is reached and bounded, and where
    * the manifest is published; no member of the identity. */
  private def reporting(credentialFile: String): Json =
    endpoint(credentialFile).mapObject(_.filterKeys(member => !Config.EmbeddingIdentityMembers.contains(member)).add("manifestUrl", Json.fromString("http://127.0.0.1:9/identity/manifest")))
  private def withReporting(edit: Json => Json): Json = change(List("retrieval", "embedding"), Some(edit(reporting("/run/credentials/embedder"))))

  test("retrieval: an embedding endpoint states the identity of what it serves or names where its service reports it; a block with both, and a block with neither, is refused with a text that names the members of both kinds and no value") {
    val kinds = "invalid configuration: retrieval.embedding: either manifestUrl (the service reports its identity) or model, revision, dimensions, sendDimensions, " +
      "documentPrefix, queryPrefix, normalization (the configuration declares it)"
    assertEquals(Config.load(write(withReporting(identity))).retrieval.embedding, Some(EmbeddingConfig.Reported(
      ponygirls.retrieval.EmbeddingTransport("http://127.0.0.1:9/v1/embeddings", "/run/credentials/embedder", 30.seconds, 1048576, 16, 16384, 1048576),
      "http://127.0.0.1:9/identity/manifest")))
    assertEquals(Some(declared(Config.load(write(withEmbedding("/run/credentials/embedder")(identity))))).map(_.space),
      Some(ponygirls.retrieval.EmbeddingSpace("embedder", "r1", 8, sendDimensions = false, "query: ", "passage: ", "cosine")))
    // The seven members of the identity are those of the embedding space.
    assertEquals(Config.EmbeddingIdentityMembers, Vector("model", "revision", "dimensions", "sendDimensions", "documentPrefix", "queryPrefix", "normalization"))
    // Both kinds: the manifest's address beside every member of the identity, and beside each one alone.
    val stated = endpoint("/run/credentials/embedder").asObject.getOrElse(fail("the endpoint's members"))
    assertEquals(refused(withEmbedding("/run/credentials/embedder")(_.mapObject(_.add("manifestUrl", Json.fromString("http://127.0.0.1:9/identity/manifest"))))), kinds)
    Config.EmbeddingIdentityMembers.foreach { member =>
      assertEquals(refused(withReporting(_.mapObject(_.add(member, stated(member).getOrElse(fail(member)))))), kinds, member)
    }
    // Neither kind: how the operation is reached, and nothing of an identity.
    assertEquals(refused(withReporting(_.mapObject(_.remove("manifestUrl")))), kinds)
    assertEquals(refused(change(List("retrieval", "embedding"), Some(Json.obj()))), kinds)
    // A declared identity states every member of it; a reported one has its own closed set of members.
    assertEquals(refused(withEmbedding("/run/credentials/embedder")(_.mapObject(_.remove("normalization")))), "invalid configuration: retrieval.embedding.normalization")
    assertEquals(refused(withReporting(_.mapObject(_.remove("operationUrl")))), "invalid configuration: retrieval.embedding.operationUrl")
    assertEquals(refused(withReporting(_.mapObject(_.add("extra", Json.True)))), "invalid configuration: retrieval.embedding.(unknown member)")
  }

  test("retrieval: a reported identity is refused by member where the configuration is read for how its operation is reached and bounded and for its manifest URL, which is of the operation's scheme, host and port; what depends on the manifest's prefixes and dimensions is not asked there") {
    def at(member: String, value: Json): String = refused(withReporting(_.mapObject(_.add(member, value))))
    assertEquals(at("operationUrl", Json.fromString("ftp://127.0.0.1/embeddings")), "invalid configuration: retrieval.embedding")
    assertEquals(at("maxBatch", Json.fromInt(1025)), "invalid configuration: retrieval.embedding")
    assertEquals(at("credentialFile", Json.fromString("relative/credential")), "invalid configuration: retrieval.embedding.credentialFile")
    assertEquals(at("deadlineMs", Json.fromInt(0)), "invalid configuration: retrieval.embedding.deadlineMs")
    assertEquals(at("maxBatch", Json.fromInt(3)), "invalid configuration: retrieval.batchSize")
    val manifestUrl = "invalid configuration: retrieval.embedding.manifestUrl"
    assertEquals(at("manifestUrl", Json.fromInt(9)), manifestUrl)
    assertEquals(at("manifestUrl", Json.fromString("identity/manifest")), manifestUrl)
    assertEquals(at("manifestUrl", Json.fromString("ftp://127.0.0.1:9/identity/manifest")), manifestUrl)
    assertEquals(at("manifestUrl", Json.fromString("https://127.0.0.1:9/identity/manifest")), manifestUrl)
    assertEquals(at("manifestUrl", Json.fromString("http://127.0.0.2:9/identity/manifest")), manifestUrl)
    assertEquals(at("manifestUrl", Json.fromString("http://127.0.0.1:10/identity/manifest")), manifestUrl)
    assertEquals(at("manifestUrl", Json.fromString("http://127.0.0.1/identity/manifest")), manifestUrl)
    // A URL without a port has its scheme's.
    def urls(operation: String, manifest: String): Json = withReporting(_.mapObject(_.add("operationUrl", Json.fromString(operation)).add("manifestUrl", Json.fromString(manifest))))
    assertEquals(Config.load(write(urls("http://embedder.example/v1/embeddings", "http://embedder.example:80/identity/manifest"))).retrieval.embedding.nonEmpty, true)
    assertEquals(Config.load(write(urls("https://embedder.example:443/v1/embeddings", "https://embedder.example/identity/manifest"))).retrieval.embedding.nonEmpty, true)
    assertEquals(refused(urls("http://embedder.example/v1/embeddings", "http://embedder.example:443/identity/manifest")), manifestUrl)
    // An input bound that no chunk with a document prefix fits: a declared identity, whose prefix the configuration
    // states, is refused here; a reported one is held against its manifest at start (`IndexStartContract`).
    assertEquals(refused(withEmbedding("/run/credentials/embedder")(_.mapObject(_.add("maxInputBytes", Json.fromInt(8192))))), "invalid configuration: retrieval.maxChunkBytes")
    assertEquals(Config.load(write(withReporting(_.mapObject(_.add("maxInputBytes", Json.fromInt(8192)))))).retrieval.embedding.nonEmpty, true)
  }

  test("retrieval: a declared identity is within the bounds of a manifest, as the identity a service reports is: model and revision of at most 512 characters, prefixes of at most 1 024, no character of U+007F to U+009F") {
    def declaring(member: String, value: String): Json = withEmbedding("/run/credentials/embedder")(_.mapObject(_.add(member, Json.fromString(value))))
    val outside = "invalid configuration: retrieval.embedding"
    Vector("model" -> 512, "revision" -> 512, "documentPrefix" -> 1024, "queryPrefix" -> 1024).foreach { (member, most) =>
      assertEquals(Config.load(write(declaring(member, "m" * most))).retrieval.embedding.nonEmpty, true, member)
      assertEquals(refused(declaring(member, "m" * (most + 1))), outside, member)
      assertEquals(refused(declaring(member, "m\u007f")), outside, member)
      assertEquals(refused(declaring(member, "m\u009f")), outside, member)
    }
  }

  test("a serving process asks an embedding service that reports its identity with production's timing: its binding asks again every 30 s, and one request for the manifest has 10 s") {
    assertEquals(ManifestTiming.Production, ManifestTiming(watchInterval = 30.seconds, deadline = 10.seconds))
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
    val endpoint = declared(accepted)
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
    val endpoint = declared(Config.load(write(at(identity))))
    // batchSize 4, 8 dimensions: {"data":[{"index":0,"embedding":[1,0,0,0,0,0,0,0]},...]}
    val answer = """{"data":[""" + (0 until 4).map(i => s"""{"index":$i,"embedding":[1,0,0,0,0,0,0,0]}""").mkString(",") + "]}"
    assertEquals(Config.EmbeddingSizes.smallestAnswer(endpoint, 4), answer.length.toLong)
    assertEquals(Some(declared(Config.load(write(at(_.mapObject(_.add("maxResponseBytes", Json.fromInt(answer.length))))))).maxResponseBytes), Some(answer.length))
    assertEquals(refused(at(_.mapObject(_.add("maxResponseBytes", Json.fromInt(answer.length - 1))))), "invalid configuration: retrieval.embedding.maxResponseBytes")
    assertEquals(refused(at(_.mapObject(_.add("maxResponseBytes", Json.fromInt(1))))), "invalid configuration: retrieval.embedding.maxResponseBytes")
    // The largest query: 2048 UTF-16 units of three UTF-8 bytes after the prefix "query: " (7 bytes).
    def narrow(maxInputBytes: Int): Json = at(_.mapObject(_.add("maxInputBytes", Json.fromInt(maxInputBytes)).add("documentPrefix", Json.fromString(""))))
      .hcursor.downField("retrieval").withFocus(_.mapObject(_.add("maxChunkBytes", Json.fromInt(4096)))).top.get
    assertEquals(Some(declared(Config.load(write(narrow(6144 + 7)))).maxInputBytes), Some(6151))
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
    val endpoint = declared(Config.load(write(withEmbedding("/run/credentials/embedder")(identity))))
    // 1024 chunks of 262144 bytes, six bytes each, with the document prefix and commas: beyond 1.5 GiB, as a number.
    assertEquals(Config.EmbeddingSizes.worstDocumentRequest(endpoint, 256 * 1024, 1024),
      Config.EmbeddingSizes.worstDocumentRequest(endpoint, 0, 1024) + 1024L * 6 * 256 * 1024)
  }

  test("the optional database members are those of the shared runtime") {
    val limits = exampleJson.hcursor.downField("database").downField("limits")
    val sized = limits.withFocus(_.mapObject(_.add("startWaitMs", Json.fromInt(5000)).add("requestConnections", Json.fromInt(6)).add("backgroundConnections", Json.fromInt(2)))).top.get
    val config = Config.load(write(sized))
    assertEquals(postgresql(config).startWait, 5.seconds)
    assertEquals((postgresql(config).pool.request, postgresql(config).pool.background), (6, 2))
  }

  /** The section `clickhouse` of a server that nothing listens for; `members` are added to it or replace its own. */
  private def clickhouse(members: (String, Json)*): Json = Json.fromFields(Vector("url" -> Json.fromString("http://127.0.0.1:1"),
    "database" -> Json.fromString("blabber_synthetic"), "user" -> Json.fromString("synthetic")) ++ members)
  /** `json` as a configuration that selects ClickHouse, with the given section. */
  private def onClickHouse(json: Json, section: Json): Json = json.mapObject(_.add("storage", Json.fromString("clickhouse")).add("clickhouse", section))
  private def beside(json: Json, section: Json): Json = json.mapObject(_.add("clickhouse", section))
  private def storage(json: Json, value: Json): Json = json.mapObject(_.add("storage", value))
  private def without(json: Json, member: String): Json = json.mapObject(_.remove(member))
  private def clickhouseOf(config: Config): ClickHouseConfig = config.clickhouse.getOrElse(fail("the section clickhouse"))
  private def endpoint(url: String, database: String, user: String, passwordFile: Option[String]): ponygirls.clickhouse.Endpoint =
    ponygirls.clickhouse.Endpoint(java.net.URI.create(url), database, user, passwordFile.map(Path.of(_)))
  private val PasswordFile = "/var/lib/blabber/credentials/clickhouse-password"

  test("a configuration without the key storage selects PostgreSQL, as storage postgresql does; a clickhouse section beside it is read and not selected") {
    val loaded = Config.load(example)
    assertEquals((loaded.store, loaded.clickhouse), (StoreConfig.Postgresql(postgresql(loaded)), None))
    assertEquals(Config.load(write(storage(exampleJson, Json.fromString("postgresql")))), loaded)
    val both = Config.load(write(beside(exampleJson, clickhouse("passwordFile" -> Json.fromString(PasswordFile)))))
    assertEquals((both.store, both.postgresql), (loaded.store, loaded.postgresql))
    assertEquals(both.clickhouse, Some(ClickHouseConfig(endpoint("http://127.0.0.1:1", "blabber_synthetic", "synthetic", Some(PasswordFile)), 120.seconds)))
    assertEquals(both.copy(clickhouse = None), loaded)
  }

  test("storage clickhouse selects the clickhouse section: the endpoint, its password file if it names one, and a start wait of 120 seconds unless it configures one; the database section may be absent, and beside it is read and not selected") {
    val selected = Config.load(write(onClickHouse(exampleJson, clickhouse("passwordFile" -> Json.fromString(PasswordFile)))))
    assertEquals((selected.store, clickhouseOf(selected).startWait, ponygirls.clickhouse.ClickHouseWait.defaultBound), (StoreConfig.ClickHouse(clickhouseOf(selected)), 120.seconds, 120.seconds))
    assertEquals(clickhouseOf(selected).endpoint, endpoint("http://127.0.0.1:1", "blabber_synthetic", "synthetic", Some(PasswordFile)))
    assertEquals(selected.postgresql, Config.load(example).postgresql)
    assertEquals(clickhouseOf(Config.load(write(onClickHouse(exampleJson, clickhouse("startWaitMs" -> Json.fromInt(1000)))))).startWait, 1.second)
    val alone = Config.load(write(onClickHouse(without(exampleJson, "database"), clickhouse("url" -> Json.fromString("https://clickhouse.test:8443/")))))
    assertEquals((alone.postgresql, alone.store), (None, StoreConfig.ClickHouse(ClickHouseConfig(endpoint("https://clickhouse.test:8443/", "blabber_synthetic", "synthetic", None), 120.seconds))))
    // Nothing but the store differs from the example's configuration.
    assertEquals(alone.copy(store = selected.store, postgresql = selected.postgresql, clickhouse = selected.clickhouse), selected)
    assertEquals(selected.copy(store = Config.load(example).store, clickhouse = None), Config.load(example))
  }

  test("storage memory selects the process's own store: no section is required, and a database or clickhouse section beside it is read and not selected") {
    val alone = Config.load(write(storage(without(exampleJson, "database"), Json.fromString("memory"))))
    assertEquals((alone.store, alone.postgresql, alone.clickhouse), (StoreConfig.Memory, None, None))
    val both = Config.load(write(beside(storage(exampleJson, Json.fromString("memory")), clickhouse())))
    assertEquals((both.store, both.postgresql, both.clickhouse.isDefined), (StoreConfig.Memory, Config.load(example).postgresql, true))
    assertEquals(alone.copy(store = Config.load(example).store, postgresql = Config.load(example).postgresql), Config.load(example))
  }

  test("storage memory accepts a declared embedding endpoint, as every store does") {
    val file = Files.writeString(temp.file("blabber-embedding", ".credential"), "").toAbsolutePath.toString
    assert(Config.load(write(storage(withEmbedding(file)(identity), Json.fromString("memory")))).retrieval.embedding.nonEmpty)
  }

  private val MongoUri = "mongodb://127.0.0.1:1/?replicaSet=blabber"
  private def onMongo(members: (String, Json)*): Json = {
    val section = Json.fromFields(Vector("uri" -> Json.fromString(MongoUri), "database" -> Json.fromString("blabber_synthetic")) ++ members)
    without(storage(exampleJson, Json.fromString("mongodb")), "database").mapObject(_.add("mongodb", section))
  }

  test("storage mongodb selects one replica set database and accepts a bounded start wait and a password file login") {
    val selected = Config.load(write(onMongo()))
    val endpoint = ponygirls.mongodb.MongoEndpoint(MongoUri, "blabber_synthetic", None)
    assertEquals(selected.store, StoreConfig.Mongodb(MongodbConfig(endpoint, 120.seconds)))
    assertEquals(selected.postgresql, None)
    val login = Json.obj("user" -> Json.fromString("blabber"), "source" -> Json.fromString("admin"), "passwordFile" -> Json.fromString("/test/password"))
    val configured = Config.load(write(onMongo("login" -> login, "startWaitMs" -> Json.fromInt(1000))))
    assertEquals(configured.store, StoreConfig.Mongodb(MongodbConfig(endpoint.copy(login =
      Some(ponygirls.mongodb.MongoLogin("blabber", Path.of("/test/password"), "admin"))), 1.second)))
  }

  test("MongoDB configuration refuses a missing section, standalone URI, inline login, and an invalid wait") {
    assertEquals(refused(storage(exampleJson, Json.fromString("mongodb"))), "invalid configuration: mongodb")
    Vector("mongodb://127.0.0.1/", "mongodb://user:password@127.0.0.1/?replicaSet=blabber", "mongodb://127.0.0.1/blabber?replicaSet=blabber").foreach { uri =>
      assertEquals(refused(onMongo("uri" -> Json.fromString(uri))), "invalid configuration: mongodb.uri")
    }
    assertEquals(refused(onMongo("startWaitMs" -> Json.fromInt(999))), "invalid configuration: mongodb.startWaitMs")
  }

  test("MongoDB accepts a runtime-valid replica set URI with maxPoolSize") {
    val uri = MongoUri + "&maxPoolSize=10"
    val admitted = Config.load(write(onMongo("uri" -> Json.fromString(uri))))
    assertEquals(admitted.mongodb.map(_.endpoint.uri), Some(uri))
    assert(!admitted.toString.contains(uri))
  }

  test("a runtime-refused MongoDB URI names mongodb.uri without exposing an option value") {
    val uri = MongoUri + "&maxPoolSize=synthetic-option-marker"
    val failure = intercept[ConfigFault](Config.load(write(onMongo("uri" -> Json.fromString(uri)))))
    assertEquals(failure.message, "invalid configuration: mongodb.uri")
    assertEquals(Option(failure.getCause), None)
  }

  test("the clickhouse section admits what the engine's endpoint admits, and a start wait of a second to an hour") {
    def admitted(members: (String, Json)*): ClickHouseConfig = clickhouseOf(Config.load(write(onClickHouse(without(exampleJson, "database"), clickhouse(members*)))))
    Vector("http://clickhouse.test", "http://127.0.0.1:8123/", "https://[::1]:8443", "http://127.0.0.1:65535").foreach { url =>
      assertEquals(admitted("url" -> Json.fromString(url)).endpoint.uri, java.net.URI.create(url))
    }
    Vector("_", "B_1", "a" * 64).foreach(name => assertEquals(admitted("database" -> Json.fromString(name)).endpoint.database, name))
    Vector("blabber", "b l", "blabber\u00ff", "u" * 128).foreach(name => assertEquals(admitted("user" -> Json.fromString(name)).endpoint.user, name))
    assertEquals(admitted("passwordFile" -> Json.fromString("/p")).endpoint.passwordFile, Some(Path.of("/p")))
    assertEquals(admitted().endpoint.passwordFile, None)
    assertEquals((admitted("startWaitMs" -> Json.fromInt(1000)).startWait, admitted("startWaitMs" -> Json.fromInt(3600000)).startWait), (1.second, 1.hour))
  }

  Vector[(String, Json => Json, String)](
    ("storage names no store this server has", storage(_, Json.fromString("mysql")), "storage"),
    ("storage in another spelling", storage(_, Json.fromString("ClickHouse")), "storage"),
    ("storage empty", storage(_, Json.fromString("")), "storage"),
    ("storage null", storage(_, Json.Null), "storage"),
    ("storage not a string", storage(_, Json.True), "storage"),
    ("storage clickhouse without the clickhouse section", storage(_, Json.fromString("clickhouse")), "clickhouse"),
    ("storage postgresql without the database section", json => without(storage(json, Json.fromString("postgresql")), "database"), "database"),
    ("no storage and no database section", without(_, "database"), "database"),
    ("no storage, no database section and a clickhouse section", json => beside(without(json, "database"), clickhouse()), "database")
  ).foreach { (name, change, member) =>
    test(s"a configuration is refused as a configuration fault that names the member, at check-config too: $name") {
      val json = change(exampleJson)
      assertEquals(refused(json), "invalid configuration: " + member)
      assertEquals(startFailure("check-config", write(json).toString),
        (cats.effect.ExitCode.Error, s"blabber failure stage=config code=config error=ConfigFault message=\"invalid configuration: $member\"\n"))
    }
  }

  private val Secret = "sentinel-value-that-must-not-be-printed"
  Vector[(String, Json, String)](
    ("not an object", Json.fromString("http://127.0.0.1:8123"), ""),
    ("null", Json.Null, ""),
    ("without url", without(clickhouse(), "url"), "url"),
    ("without database", without(clickhouse(), "database"), "database"),
    ("without user", without(clickhouse(), "user"), "user"),
    ("url not a string", clickhouse("url" -> Json.fromInt(8123)), "url"),
    ("url that is no URL", clickhouse("url" -> Json.fromString("not a url " + Secret)), "url"),
    ("url without a scheme", clickhouse("url" -> Json.fromString("127.0.0.1:8123")), "url"),
    ("url of another scheme", clickhouse("url" -> Json.fromString("jdbc:clickhouse://127.0.0.1:8123")), "url"),
    ("url without a host", clickhouse("url" -> Json.fromString("http:///blabber")), "url"),
    ("url with credentials", clickhouse("url" -> Json.fromString(s"http://user:$Secret@127.0.0.1:8123")), "url"),
    ("url with a path", clickhouse("url" -> Json.fromString("http://127.0.0.1:8123/blabber")), "url"),
    ("url with a query", clickhouse("url" -> Json.fromString("http://127.0.0.1:8123/?database=blabber")), "url"),
    ("url with a fragment", clickhouse("url" -> Json.fromString("http://127.0.0.1:8123/#blabber")), "url"),
    ("url with port 0", clickhouse("url" -> Json.fromString("http://127.0.0.1:0")), "url"),
    ("url with a port beyond 65535", clickhouse("url" -> Json.fromString("http://127.0.0.1:65536")), "url"),
    ("database that is no name", clickhouse("database" -> Json.fromString("blabber-production")), "database"),
    ("database of 65 characters", clickhouse("database" -> Json.fromString("a" * 65)), "database"),
    ("database empty", clickhouse("database" -> Json.fromString("")), "database"),
    ("database not a string", clickhouse("database" -> Json.fromInt(1)), "database"),
    ("user empty", clickhouse("user" -> Json.fromString("")), "user"),
    ("user not a string", clickhouse("user" -> Json.fromInt(1)), "user"),
    ("user of 129 characters", clickhouse("user" -> Json.fromString("u" * 129)), "user"),
    ("user with a control character", clickhouse("user" -> Json.fromString("blabber\u0001")), "user"),
    ("user with a character no HTTP header carries", clickhouse("user" -> Json.fromString("пользователь")), "user"),
    ("password file that is not absolute", clickhouse("passwordFile" -> Json.fromString("clickhouse.password")), "passwordFile"),
    ("password file null", clickhouse("passwordFile" -> Json.Null), "passwordFile"),
    ("password file not a string", clickhouse("passwordFile" -> Json.fromInt(1)), "passwordFile"),
    ("start wait below a second", clickhouse("startWaitMs" -> Json.fromInt(999)), "startWaitMs"),
    ("start wait beyond an hour", clickhouse("startWaitMs" -> Json.fromInt(3600001)), "startWaitMs"),
    ("start wait not a number", clickhouse("startWaitMs" -> Json.fromString("1000")), "startWaitMs"),
    ("start wait null", clickhouse("startWaitMs" -> Json.Null), "startWaitMs"),
    ("a member the section does not have", clickhouse("passwordFiel" -> Json.fromString("/run/secrets/" + Secret)), "(unknown member)"),
    ("a limit of the engine", clickhouse("limits" -> Json.obj("unitSeconds" -> Json.fromInt(120))), "(unknown member)")
  ).foreach { (name, section, member) =>
    test(s"a clickhouse section is refused as a configuration fault that names the member and no value, at check-config too, whichever store is selected: $name") {
      Vector(onClickHouse(exampleJson, section), onClickHouse(without(exampleJson, "database"), section), beside(exampleJson, section)).foreach { json =>
        assertEquals(refused(json), "invalid configuration: clickhouse." + member)
        assertEquals(startFailure("check-config", write(json).toString),
          (cats.effect.ExitCode.Error, s"blabber failure stage=config code=config error=ConfigFault message=\"invalid configuration: clickhouse.$member\"\n"))
      }
    }
  }

  test("a database section beside storage clickhouse is validated as it is when it is selected") {
    Vector[(List[String], Json)](List("database", "jdbcUrl") -> Json.fromString("jdbc:postgresql://secret:password@localhost/test"),
      List("database", "limits", "maxConnections") -> Json.fromInt(0), List("database", "limits", "startWaitMs") -> Json.fromInt(999),
      List("database", "limits", "extra") -> Json.fromInt(1), List("database", "limits") -> Json.Null, List("database") -> Json.Null).foreach { (path, value) =>
      val changed = change(path, Some(value))
      assertEquals(refused(onClickHouse(changed, clickhouse())), refused(changed), path.mkString("."))
    }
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

  test("check-config accepts a configuration that selects ClickHouse, with and without a database section, and reaches no store: nothing listens at either endpoint") {
    val credentials = blabber.support.Credentials.create(temp)
    val password = credentials.file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray) + "\n")
    val digest = credentials.file("ci.sha256", credentials.digestHex(credentials.token()) + "\n")
    val credentialed = exampleJson.hcursor.downField("auth").downField("users").downArray.downField("passwordHashFile").set(Json.fromString(password)).up.up
      .downN(1).downField("tokens").downArray.downField("hashFile").set(Json.fromString(digest)).top.get
    val unreachable = change(List("database", "jdbcUrl"), Some(Json.fromString("jdbc:postgresql://127.0.0.1:1/blabber_synthetic"))).hcursor.downField("database").focus.get
    Vector(onClickHouse(credentialed.mapObject(_.add("database", unreachable)), clickhouse()), onClickHouse(without(credentialed, "database"), clickhouse())).foreach { json =>
      assertEquals(startFailure("check-config", write(json).toString), (cats.effect.ExitCode.Success, ""))
    }
  }

  // Real time: the start wait of the configuration, given short.
  test("a start on PostgreSQL asks nothing of a clickhouse section beside it: with the database away for database.limits.startWaitMs, migrate ends with PostgreSQL's two lines alone, whether nothing listens at the section's address or a listener of the case's own counts who connects") {
    val credentials = blabber.support.Credentials.create(temp)
    val password = credentials.file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray) + "\n")
    val digest = credentials.file("ci.sha256", credentials.digestHex(credentials.token()) + "\n")
    val credentialed = exampleJson.hcursor.downField("auth").downField("users").downArray.downField("passwordHashFile").set(Json.fromString(password)).up.up
      .downN(1).downField("tokens").downArray.downField("hashFile").set(Json.fromString(digest)).top.get
    // A PostgreSQL server that is not there, asked as a user whose password file is readable, and waited for a second.
    val away = credentialed.hcursor.downField("database").withFocus(_.mapObject(_.add("jdbcUrl", Json.fromString("jdbc:postgresql://127.0.0.1:1/blabber_synthetic"))
      .add("passwordFile", Json.fromString(credentials.file("database.password", "synthetic-not-a-secret")))))
      .downField("limits").withFocus(_.mapObject(_.add("startWaitMs", Json.fromInt(1000)))).top.get
    val PostgresLines = "blabber database-wait code=jdbc-08001\nblabber failure stage=database-wait code=jdbc-08001 error=JdbcFailure message=\"database-wait-timeout\"\n"
    def started(json: Json): Unit = {
      val began = System.nanoTime()
      val (exit, lines) = startFailure("migrate", write(json).toString)
      assertEquals((exit, lines), (cats.effect.ExitCode.Error, PostgresLines))
      assert(!lines.toLowerCase.contains("clickhouse"), lines)
      assert((System.nanoTime() - began).nanos >= 1.second)
    }
    // The file without the section, then with it: a start that asked the section would end within its own second, with
    // lines of its own.
    started(away)
    val unheard = clickhouse("startWaitMs" -> Json.fromInt(1000))
    started(beside(away, unheard))
    started(storage(beside(away, unheard), Json.fromString("postgresql")))
    // At an address where the case listens, nobody connects.
    scala.util.Using.resource(new java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))) { listener =>
      listener.setSoTimeout(250)
      started(beside(away, clickhouse("url" -> Json.fromString(s"http://127.0.0.1:${listener.getLocalPort}"), "startWaitMs" -> Json.fromInt(1000))))
      intercept[java.net.SocketTimeoutException](listener.accept())
    }
  }

  // ---- provider sign-in: `auth.accounts.sso` and `identities` of a user ----

  private def text(value: String): Json = Json.fromString(value)
  /** The example with imperative accounts on (a key file and an issuer), the operator's password hash and CI's digest
    * in files of the case, and `sso` as the block `auth.accounts.sso`. `secret`: the content of the file that
    * [[github]] names. `change`: of the whole configuration. */
  private final class SignInCase(secret: String) {
    private val credentials = blabber.support.Credentials.create(temp)
    val secretFile: String = credentials.file("github.secret", secret + "\n")
    def github(name: String): Json = Json.obj("name" -> text(name), "kind" -> text("github"), "enabled" -> Json.True, "label" -> text("GitHub"),
      "settings" -> Json.obj("clientId" -> text("0123456789abcdef0123"), "clientSecretFile" -> text(secretFile),
        "organisations" -> Json.arr(Json.obj("login" -> text("acme"), "id" -> Json.fromInt(1234567)))))
    def block(providers: Vector[Json], rules: Vector[Json]): Json = Json.obj("providers" -> Json.fromValues(providers), "rules" -> Json.fromValues(rules))
    def configuration(sso: Json, change: Json => Json = identity): Json = {
      val users = exampleJson.hcursor.downField("auth").downField("users")
      val credentialed = users.downArray.downField("passwordHashFile").set(text(credentials.file("operator.pbkdf2", ponygirls.auth.Password.hash("synthetic operator password".toCharArray) + "\n"))).up.up
        .downN(1).downField("tokens").downArray.downField("hashFile").set(text(credentials.file("ci.sha256", credentials.digestHex(credentials.token()) + "\n"))).top.get
      change(credentialed.hcursor.downField("auth").downField("accounts").withFocus(_.mapObject(_.add("enabled", Json.True)
        .add("keyFile", text(credentials.file("accounts.key", ponygirls.auth.Secrets.generate() + "\n"))).add("issuer", text("Blabber")).add("sso", sso))).top.get)
    }
    def checked(sso: Json, change: Json => Json = identity): (cats.effect.ExitCode, String) = startFailure("check-config", write(configuration(sso, change)).toString)
  }
  private def refusedWith(member: String): (cats.effect.ExitCode, String) => Unit = (code, line) => {
    assertEquals(code, cats.effect.ExitCode.Error)
    assert(line.startsWith(s"blabber failure stage=config code=config error=ConfigFault message=\"invalid configuration: $member ("), line)
  }
  private def rule(name: String, provider: String, subject: (String, Json)): Json =
    Json.obj("name" -> text(name), "provider" -> text(provider), "outcome" -> text("admit"), subject)

  test("auth.accounts.sso is read as written: a rule's asserted value is one string or a list, an absent member of the block is its standard value and a written one is kept; identities of a user go with that user's id; without the block there is none") {
    import ponygirls.auth.boundary.{DeclaredIdentityConfig, IdentityConfig, RuleConfig, SignInConfig}
    val world = new SignInCase("synthetic-secret-1")
    val rules = Vector(rule("one", "hub", "asserted" -> Json.obj("organisation" -> text("acme"))),
      rule("many", "hub", "asserted" -> Json.obj("organisation" -> Json.arr(text("acme"), text("acme-contractors")))).mapObject(_.add("everyone", Json.False)),
      rule("exact", "hub", "identity" -> Json.obj("subject" -> text("7654321"))), rule("all", "hub", "everyone" -> Json.True))
    val identities = Json.arr(Json.obj("provider" -> text("hub"), "subject" -> text("1234567")), Json.obj("provider" -> text("hub"), "subject" -> text("42"), "scope" -> text("elsewhere")))
    def withIdentities(json: Json): Json = json.hcursor.downField("auth").downField("users").downArray.withFocus(_.mapObject(_.add("identities", identities))).top.get
    val bare = Config.load(write(world.configuration(world.block(Vector(world.github("hub")), rules), withIdentities))).auth
    assertEquals(bare.sso.map(sso => (sso.origin, sso.sessionDays, sso.otherwise, sso.passwordForm)),
      Some((None, SignInConfig.StandardSessionDays, SignInConfig.StandardOtherwise, SignInConfig.StandardPasswordForm)))
    assertEquals(bare.sso.map(_.rules), Some(Vector(RuleConfig("one", "hub", false, Vector("organisation" -> Vector("acme")), None, "admit"),
      RuleConfig("many", "hub", false, Vector("organisation" -> Vector("acme", "acme-contractors")), None, "admit"),
      RuleConfig("exact", "hub", false, Vector.empty, Some(IdentityConfig(None, "7654321")), "admit"), RuleConfig("all", "hub", true, Vector.empty, None, "admit"))))
    assertEquals(bare.sso.map(_.providers.map(provider => (provider.name, provider.kind, provider.enabled, provider.label, provider.settings))),
      Some(Vector(("hub", "github", true, "GitHub", world.github("hub").hcursor.downField("settings").focus.get))))
    assertEquals(bare.identities, Vector(DeclaredIdentityConfig("operator", "hub", IdentityConfig(None, "1234567")),
      DeclaredIdentityConfig("operator", "hub", IdentityConfig(Some("elsewhere"), "42"))))
    val stated = world.block(Vector(world.github("hub")), Vector.empty).mapObject(_.add("origin", text("https://chat.example:8448")).add("sessionDays", Json.fromInt(30))
      .add("otherwise", text("review")).add("passwordForm", text("folded")))
    assertEquals(Config.load(write(world.configuration(stated))).auth.sso.map(sso => (sso.origin, sso.sessionDays, sso.otherwise, sso.passwordForm)),
      Some((Some("https://chat.example:8448"), 30, "review", "folded")))
    val without = Config.load(example).auth
    assertEquals((without.sso, without.identities), (None, Vector.empty))
  }

  test("auth.accounts.sso: a member the server does not know, a missing one and a wrong type are refused where the configuration is read, by the member's name") {
    val world = new SignInCase("synthetic-secret-2")
    val sound = world.block(Vector(world.github("hub")), Vector(rule("one", "hub", "everyone" -> Json.True)))
    def at(change: Json => Json): String = refused(world.configuration(change(sound)))
    def inFirst(list: String)(change: io.circe.JsonObject => io.circe.JsonObject): Json => Json =
      _.hcursor.downField(list).downArray.withFocus(_.mapObject(change)).top.get
    assertEquals(Config.load(write(world.configuration(sound))).auth.sso.map(_.rules.size), Some(1), "the control: the block the cases change is read")
    assertEquals(at(_.mapObject(_.add("sessionMinutes", Json.fromInt(5)))), "invalid configuration: auth.accounts.sso.(unknown member)")
    assertEquals(at(inFirst("providers")(_.add("secret", text("inline")))), "invalid configuration: auth.accounts.sso.providers[0].(unknown member)")
    assertEquals(at(inFirst("rules")(_.add("otherwise", text("admit")))), "invalid configuration: auth.accounts.sso.rules[0].(unknown member)")
    assertEquals(at(inFirst("rules")(_.remove("everyone").add("identity", Json.obj("subject" -> text("1"), "login" -> text("one"))))),
      "invalid configuration: auth.accounts.sso.rules[0].identity.(unknown member)")
    assertEquals(at(_.mapObject(_.remove("rules"))), "invalid configuration: auth.accounts.sso.rules")
    assertEquals(at(inFirst("providers")(_.remove("enabled"))), "invalid configuration: auth.accounts.sso.providers[0].enabled")
    assertEquals(at(_.mapObject(_.add("sessionDays", text("7")))), "invalid configuration: auth.accounts.sso.sessionDays")
    assertEquals(at(inFirst("rules")(_.remove("everyone").add("asserted", Json.obj("organisation" -> Json.fromInt(7))))), "invalid configuration: auth.accounts.sso.rules[0].asserted")
    assertEquals(refused(world.configuration(sound, _.hcursor.downField("auth").downField("users").downArray
      .withFocus(_.mapObject(_.add("identities", Json.arr(Json.obj("provider" -> text("hub"), "subject" -> text("1"), "name" -> text("One")))))).top.get)),
      "invalid configuration: auth.users[0].identities[0].(unknown member)")
  }

  test("check-config judges auth.accounts.sso as serve does, with the kinds of a production command: a sound block passes; a kind the process does not have (dummy among them), a rule of a provider that is not configured, an identity of one, a secret file in the Nix store and a block without imperative accounts are refused by member, and no line shows the secret") {
    val secret = "synthetic-client-secret-3"
    val world = new SignInCase(secret)
    val sound = world.block(Vector(world.github("hub")), Vector(rule("staff", "hub", "asserted" -> Json.obj("organisation" -> text("acme")))))
    assertEquals(world.checked(sound), (cats.effect.ExitCode.Success, ""))
    def provider(change: io.circe.JsonObject => io.circe.JsonObject): Json = sound.hcursor.downField("providers").downArray.withFocus(_.mapObject(change)).top.get
    val lines = Vector(
      "auth.accounts.sso.providers[0].kind" -> world.checked(provider(_.add("kind", text("dummy")).add("settings", Json.obj("people" -> Json.arr(Json.obj("id" -> text("stan"), "scope" -> text("people.test"), "subject" -> text("s"))))))),
      "auth.accounts.sso.rules[0].provider" -> world.checked(world.block(Vector(world.github("hub")), Vector(rule("staff", "elsewhere", "everyone" -> Json.True)))),
      "auth.accounts.sso.rules[0].asserted.organisation" ->
        world.checked(world.block(Vector(world.github("hub")), Vector(rule("staff", "hub", "asserted" -> Json.obj("organisation" -> text("another")))))),
      "auth.users.operator.identities[0].provider" -> world.checked(sound, _.hcursor.downField("auth").downField("users").downArray
        .withFocus(_.mapObject(_.add("identities", Json.arr(Json.obj("provider" -> text("elsewhere"), "subject" -> text("1")))))).top.get),
      "auth.accounts.sso.providers[0].settings.clientSecretFile" ->
        world.checked(provider(_.add("settings", Json.obj("clientId" -> text("0123456789abcdef0123"), "clientSecretFile" -> text("/nix/store/synthetic-secret"))))),
      "auth.accounts.sso.providers[0].settings.clientId" -> world.checked(provider(_.add("settings", Json.obj("clientSecretFile" -> text(world.secretFile))))),
      "auth.accounts.sso" -> world.checked(sound, _.hcursor.downField("auth").downField("accounts").withFocus(_.mapObject(_.add("enabled", Json.False)
        .add("keyFile", Json.Null).add("issuer", Json.Null))).top.get))
    // The refusal of a kind names the kinds the process has: those of a production command.
    assert(Vector("oidc", "github").forall(lines.head._2._2.contains), lines.head._2._2)
    lines.foreach { case (member, (code, line)) =>
      refusedWith(member)(code, line)
      assert(!line.contains(secret), "a refusal shows the client secret")
    }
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
