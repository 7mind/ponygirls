package manure

import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.net.URI
import java.nio.file.{Files,Path}
import java.util.concurrent.TimeUnit
import ponygirls.auth.IndexingPolicy
import ponygirls.clickhouse.Endpoint
import ponygirls.mongodb.{MongoEndpoint, MongoLogin}
import scala.concurrent.duration.{Duration,DurationInt,FiniteDuration}
import scala.util.Using
import munit.FunSuite

object CheckConfigProbe:
  def main(args: Array[String]): Unit = sys.exit(Main.run(args.toList).unsafeRunSync().code)

/** Actual CLI, isolated child, owned no-writer FIFOs/nonexistent references and
  * unreachable loopback model/JDBC endpoints. Configuration validation must not
  * open any referenced secret, payload root, native library, model or database.
  */
final class CheckConfigSuite extends FunSuite:
  private val maximumChildOutputBytes = 16 * 1024
  /** How long the first case waits for one child to end, in seconds: 30, where it was 2 (decided by the owner, decision
    * Q320). The subject of the wait is that the child ends at all. A child that opened one of the FIFOs would never
    * end: they have no writer. Whatever else the suite's comment names fails at once and is caught by the exit code
    * and the output, not by this wait: a file that does not exist, and the loopback port where nothing listens. So the
    * wait need not be near a child's own time, which is 1 to 1.5 s in a run that passes and was 1.84 to 2.36 s at a
    * 1-minute load of 120 to 130. At 2 s the case failed in three of five runs on one commit (loads up to 144).
    *
    * The assertion on this wait reports a hung child, with its own message, 30 s after the child's start (measured
    * with a `check-config` that opens the token's `hashFile`). [[childrenCaseBound]] is what lets it. */
  private val maximumChildSeconds = 30L
  /** The bound of the first case, and of that case alone: 5 minutes, where munit's default is 30 s (decided by the
    * owner, decision Q324). The case must outlast a child's [[maximumChildSeconds]], so that the assertion with its
    * message reports a hung child: under the default, whose 30 s begin before any child's, munit reported one
    * instead, as "test timed out after 30 seconds". The suite's other cases keep munit's default. */
  private val childrenCaseBound: FiniteDuration = 5.minutes
  /** Marks the case whose bound is [[childrenCaseBound]]. An object, so that it is there when a case is registered,
    * wherever the cases stand in this class. */
  private object Children extends munit.Tag("Children")
  /** The bound of the case whose body this thread is starting, where that is not munit's default. */
  private val startingBound = new ThreadLocal[Duration]
  /** munit (1.3.6) has a bound for a suite, not for a case, but asks for it each time a case starts:
    * `BaseFunSuite.test` puts a call of `munitTimeout` before a case's body, on the thread that starts the body. The
    * transform below sets [[startingBound]] around that start for the tagged case alone, so every other case is asked
    * about with nothing set and keeps munit's default. Of these members only the tag is read while the class is
    * constructed. */
  override def munitTimeout: Duration = Option(startingBound.get).getOrElse(super.munitTimeout)
  override def munitTestTransforms: List[TestTransform] = super.munitTestTransforms :+ new TestTransform("the bound of the case that starts children",test =>
    if test.tags(Children) then test.withBody(() => { startingBound.set(childrenCaseBound); try test.body() finally startingBound.remove() }) else test)

  test("check-config validates current config without referenced credential or external IO".tag(Children)) {
    val directory=Files.createTempDirectory("manure-check-config-")
    val fifo=directory.resolve("credential-fifo")
    val mkfifo=new ProcessBuilder("mkfifo",fifo.toString).start()
    try
      assert(mkfifo.waitFor(5,TimeUnit.SECONDS));assertEquals(mkfifo.exitValue(),0)
      val limits=Json.obj("maxConnections" -> Json.fromInt(1),"maxQueued" -> Json.fromInt(1),
        "queueTimeoutMs" -> Json.fromInt(5000),"connectTimeoutMs" -> Json.fromInt(5000),"statementTimeoutMs" -> Json.fromInt(5000),
        "lockTimeoutMs" -> Json.fromInt(5000),"idleTransactionTimeoutMs" -> Json.fromInt(5000),"socketTimeoutMs" -> Json.fromInt(5000))
      val config=Json.obj("data_dir" -> Json.fromString(directory.resolve("nonexistent-data").toString),
        "api_origin" -> Json.fromString("https://api.example.test"),"content_mode" -> Json.fromString("path"),
        "native_mode" -> Json.fromString("shared"),"posix_library" -> Json.fromString(directory.resolve("nonexistent-native.so").toString),
        "users" -> Json.arr(Json.obj("id" -> Json.fromString("operator"),"type" -> Json.fromString("human"),
          "tokens" -> Json.arr(Json.obj("id" -> Json.fromString("primary"),"hashFile" -> Json.fromString(fifo.toString))))),
        "database" -> Json.obj("jdbcUrl" -> Json.fromString("jdbc:postgresql://127.0.0.1:1/unreachable"),
          "user" -> Json.fromString("unreachable"),"passwordFile" -> Json.fromString(fifo.toString),"limits" -> limits),
        "embedding" -> Json.obj("operationUrl" -> Json.fromString("http://127.0.0.1:1/embeddings"),"model" -> Json.fromString("fixture"),
          "revision" -> Json.fromString("immutable"),"dimensions" -> Json.fromInt(3),"sendDimensions" -> Json.False,
          "documentPrefix" -> Json.fromString(""),"queryPrefix" -> Json.fromString(""),"normalization" -> Json.fromString("cosine"),
          "credentialFile" -> Json.fromString(fifo.toString),"deadlineMs" -> Json.fromInt(5000),"maxResponseBytes" -> Json.fromInt(1024),
          "maxBatch" -> Json.fromInt(1),"maxInputBytes" -> Json.fromInt(1024),"maxRequestBytes" -> Json.fromInt(4096),
          "maxConcurrent" -> Json.fromInt(1),"maxQueued" -> Json.fromInt(1),"batchSize" -> Json.fromInt(1),
          "leaseSeconds" -> Json.fromInt(30),"pollIntervalMs" -> Json.fromInt(1000)))
      val path=directory.resolve("config.json")
      def run(json: Json,expected: Int): String =
        Files.writeString(path,json.noSpaces)
        val childClasspath=sys.props.getOrElse("manure.test.childClasspath",
          throw new IllegalArgumentException("explicit manure.test.childClasspath required"))
        val builder=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString,"-cp",childClasspath,
          "manure.CheckConfigProbe","check-config",path.toString).redirectErrorStream(true)
        builder.environment().clear()
        val child=builder.start()
        try
          assert(child.waitFor(maximumChildSeconds,TimeUnit.SECONDS),"check-config touched a blocking reference or external endpoint")
          val outputBytes=Using.resource(child.getInputStream)(_.readNBytes(maximumChildOutputBytes+1))
          assert(outputBytes.length<=maximumChildOutputBytes,"check-config child output bound exceeded")
          val output=Exact.string(outputBytes)
          assertEquals(child.exitValue(),expected,s"child classpath=$childClasspath\nchild output=$output")
          assert(!output.contains(fifo.toString));assert(!output.contains("127.0.0.1:1"));output
        finally
          child.destroyForcibly();child.waitFor(5,TimeUnit.SECONDS)
      assert(run(config,0).contains("MANURE_CONFIG_OK"))
      def select(storage: String): Json = config.mapObject(_.remove("database").add("storage",Json.fromString(storage)))
      val clickhouse=select("clickhouse").mapObject(_.add("clickhouse",Json.obj("url" -> Json.fromString("http://127.0.0.1:1"),
        "database" -> Json.fromString("manure"),"user" -> Json.fromString("manure"),"passwordFile" -> Json.fromString(fifo.toString))))
      assert(run(clickhouse,0).contains("MANURE_CONFIG_OK"))
      val mongo=select("mongodb").mapObject(_.add("mongodb",Json.obj("uri" -> Json.fromString("mongodb://127.0.0.1:1/?replicaSet=manure"),
        "database" -> Json.fromString("manure"),"login" -> Json.obj("user" -> Json.fromString("manure"),
          "passwordFile" -> Json.fromString(fifo.toString),"source" -> Json.fromString("admin")))))
      assert(run(mongo,0).contains("MANURE_CONFIG_OK"))
      assert(run(select("memory"),0).contains("MANURE_CONFIG_OK"))
      val passwordOnly = Json.obj("id" -> Json.fromString("browser"),"type" -> Json.fromString("human"),
        "login" -> Json.fromString("browser"),"passwordHashFile" -> Json.fromString(fifo.toString))
      val human = config.mapObject(_.add("users",Json.arr(passwordOnly)))
      assert(run(human,0).contains("MANURE_CONFIG_OK"))
      assertEquals(Config.load(path).users.head.enabled,true)
      assertEquals(Config.load(path).users.head.tokens,Vector.empty)
      val invalidUsers = Vector(
        Json.arr(passwordOnly.mapObject(_.remove("login"))),
        Json.arr(passwordOnly.mapObject(_.add("type",Json.fromString("agent")))),
        Json.arr(passwordOnly,passwordOnly.mapObject(_.add("id",Json.fromString("other")))))
      invalidUsers.foreach(users => assert(!run(config.mapObject(_.add("users",users)),1).contains("MANURE_CONFIG_OK")))
      Vector("strict","inode-anchored","unsafe-off").foreach { mode =>
        assert(run(config.mapObject(_.add("root_binding",Json.obj("mode" -> Json.fromString(mode)))),0).contains("MANURE_CONFIG_OK"))
      }
      Vector(Json.Null,Json.arr(),Json.obj(),Json.obj("mode" -> Json.fromInt(1)),Json.obj("mode" -> Json.Null),Json.obj("mode" -> Json.fromString("off")),
        Json.obj("mode" -> Json.fromString("strict"),"extra" -> Json.True)).foreach { invalid =>
        assert(!run(config.mapObject(_.add("root_binding",invalid)),1).contains("MANURE_CONFIG_OK"))
      }
      val admin = passwordOnly.mapObject(_.add("admin",Json.True))
      val accounts = Json.obj("enabled" -> Json.True,"key_file" -> Json.fromString(fifo.toString),
        "signup" -> Json.obj("enabled" -> Json.True,"require_approval" -> Json.True,"max_users" -> Json.fromInt(100)))
      assert(run(config.mapObject(_.add("users",Json.arr(admin)).add("accounts",accounts)),0).contains("MANURE_CONFIG_OK"))
      // The block of provider sign-in: every file it names is the FIFO, which a check that opened one would hang on.
      def provider(name: String,kind: String,settings: (String,Json)*): Json =
        Json.obj("name" -> Json.fromString(name),"kind" -> Json.fromString(kind),"settings" -> Json.obj(settings*))
      def signIn(days: Int,kind: String): Json = config.mapObject(_.add("users",Json.arr(admin.mapObject(_.add("identities",
        Json.arr(Json.obj("provider" -> Json.fromString("hub"),"subject" -> Json.fromString("1234567"))))))).add("accounts",accounts.mapObject(_.add("sso",
        Json.obj("session_days" -> Json.fromInt(days),"providers" -> Json.arr(
          provider("issuer",kind,"issuer" -> Json.fromString("https://issuer.example.org"),"clientId" -> Json.fromString("manure"),
            "clientSecretFile" -> Json.fromString(fifo.toString),"caFile" -> Json.fromString(fifo.toString)),
          provider("asserting","oidc","issuer" -> Json.fromString("https://asserting.example.org"),"clientId" -> Json.fromString("manure"),
            "clientAssertionFile" -> Json.fromString(fifo.toString)),
          provider("hub","github","clientId" -> Json.fromString("0123456789abcdef0123"),"clientSecretFile" -> Json.fromString(fifo.toString))),
          "rules" -> Json.arr(Json.obj("name" -> Json.fromString("everybody"),"provider" -> Json.fromString("issuer"),"everyone" -> Json.True,
            "outcome" -> Json.fromString("review"))))))))
      assert(run(signIn(14,"oidc"),0).contains("MANURE_CONFIG_OK"))
      // A kind is the start's to judge: the check has no registry of kinds.
      assert(run(signIn(14,"a-kind-of-another-build"),0).contains("MANURE_CONFIG_OK"))
      val days=run(signIn(0,"oidc"),1)
      assert(days.contains("stage=config") && days.contains("accounts.sso.session_days"),"the fault does not name the member as the configuration spells it")
      val duplicate=config.mapObject(_.add("allowed_api_origins",Json.arr(Json.fromString("https://api.example.test:8443"))))
      assert(!run(duplicate,1).contains("MANURE_CONFIG_OK"))
      val listener=config.mapObject(_.add("listen_address",Json.fromString("not a listen host")))
      assert(run(listener,1).contains("stage=config code=bad-envelope"))
      val authority = Json.obj("kind" -> Json.fromString("kubernetes-csi-v1"),"api_origin" -> Json.fromString("https://127.0.0.1:1"),
        "ca_file" -> Json.fromString(fifo.toString),"token_file" -> Json.fromString(fifo.toString),"pod_uid_file" -> Json.fromString(fifo.toString),
        "namespace" -> Json.fromString("ns"),"pod_name" -> Json.fromString("pod"),"container_name" -> Json.fromString("manure"),
        "expected_csi_driver" -> Json.fromString("storage.example.test"))
      val withAuthority = config.mapObject(_.add("root_authority",authority))
      assert(run(withAuthority,0).contains("MANURE_CONFIG_OK"))
      val memoryAuthority = withAuthority.mapObject(_.remove("database").add("storage",Json.fromString("memory")))
      assert(run(memoryAuthority,1).contains("stage=config code=memory-root-authority-unsupported"))
      assert(!Files.exists(directory.resolve("nonexistent-data")))
    finally
      mkfifo.destroyForcibly()
      Files.deleteIfExists(directory.resolve("config.json"));Files.deleteIfExists(fifo);Files.deleteIfExists(directory)
  }

  test("indexing policy loads from the optional top-level object") {
    val path=Files.createTempFile("manure-indexing-config-",".json")
    val base=CurrentWire.parse("""{
      "data_dir": "/var/lib/manure", "api_origin": "https://artifacts.example.test", "content_mode": "path",
      "users": [{"id": "operator", "type": "human", "login": "operator", "passwordHashFile": "/run/secrets/operator"}],
      "database": {"jdbcUrl": "jdbc:postgresql://127.0.0.1:1/x", "user": "manure", "passwordFile": "/run/secrets/db",
        "limits": {"maxConnections": 1, "maxQueued": 1, "queueTimeoutMs": 5000, "connectTimeoutMs": 5000,
          "statementTimeoutMs": 5000, "lockTimeoutMs": 5000, "idleTransactionTimeoutMs": 5000, "socketTimeoutMs": 5000}}
    }""")
    def load(json: Json): Config =
      Files.writeString(path,json.noSpaces)
      Config.load(path)
    try
      assertEquals(load(base).indexingPolicy,IndexingPolicy(true,false,false))
      val flags=Json.obj("defaultEnabled" -> Json.False,"allowOptIn" -> Json.True,"allowOptOut" -> Json.True)
      assertEquals(load(base.mapObject(_.add("indexing",flags))).indexingPolicy,IndexingPolicy(false,true,true))
      for invalid <- List(Json.Null,Json.obj("defaultEnabled" -> Json.fromInt(0))) do
        assertEquals(intercept[DomainError](load(base.mapObject(_.add("indexing",invalid)))).code,"bad-envelope")
    finally Files.deleteIfExists(path)
  }

  test("storage selects one backend and preserves the legacy PostgreSQL configuration") {
    val path=Files.createTempFile("manure-storage-config-",".json")
    val base=CurrentWire.parse("""{
      "data_dir": "/var/lib/manure", "api_origin": "https://artifacts.example.test", "content_mode": "path",
      "users": [{"id": "operator", "type": "human", "login": "operator", "passwordHashFile": "/run/secrets/operator"}]
    }""")
    val pg=CurrentWire.parse("""{
      "jdbcUrl": "jdbc:postgresql://127.0.0.1:1/x", "user": "manure", "passwordFile": "/run/secrets/db", "extra": true,
      "limits": {"maxConnections": 8, "maxQueued": 1, "queueTimeoutMs": 5000, "connectTimeoutMs": 5000,
        "statementTimeoutMs": 5000, "lockTimeoutMs": 5000, "idleTransactionTimeoutMs": 5000, "socketTimeoutMs": 5000,
        "startWaitMs": 5678, "requestConnections": null, "backgroundConnections": null, "extra": true}
    }""")
    val clickhouse=CurrentWire.parse("""{"url":"http://127.0.0.1:1/","database":"manure","user":"writer"}""")
    val mongo=CurrentWire.parse("""{"uri":"mongodb://127.0.0.1:1/?replicaSet=manure","database":"manure"}""")
    val mongoLogin=CurrentWire.parse("""{"user":"writer","passwordFile":"/run/secrets/db","source":"admin"}""")
    def load(json: Json): Config =
      Files.writeString(path,json.noSpaces)
      Config.load(path)
    def select(word: String): Json = base.mapObject(_.add("storage",Json.fromString(word)))
    def clickhouseConfig(section: Json): Json = select("clickhouse").mapObject(_.add("clickhouse",section))
    def mongoConfig(section: Json): Json = select("mongodb").mapObject(_.add("mongodb",section))
    try
      val implicitPg=load(base.mapObject(_.add("database",pg)))
      val explicitPg=load(select("postgresql").mapObject(_.add("database",pg)))
      assertEquals(implicitPg.store,StoreConfig.Postgresql)
      assertEquals(explicitPg,implicitPg)
      assertEquals(implicitPg.database.jdbcUrl,"jdbc:postgresql://127.0.0.1:1/x")
      assertEquals(implicitPg.databaseStartWait,5678.millis)
      assertEquals((implicitPg.databasePool.request,implicitPg.databasePool.background,implicitPg.databasePool.fixed),(3,3,true))
      assertEquals(load(select("memory")).store,StoreConfig.Memory)

      val clickhouseEndpoint=Endpoint(URI.create("http://127.0.0.1:1/"),"manure","writer",None)
      assertEquals(load(clickhouseConfig(clickhouse)).store,StoreConfig.ClickHouse(clickhouseEndpoint,120.seconds))
      val aboveEngine = Math.toIntExact(UnitBound.Engine.grantsPerArtifact.toLong + 1L)
      def larger(json: Json): Json = json.mapObject(_.add("max_grants_per_artifact",Json.fromInt(aboveEngine)))
      assertEquals(load(larger(select("postgresql").mapObject(_.add("database",pg)))).limits.maxGrantsPerArtifact,aboveEngine)
      assertEquals(intercept[DomainError](load(larger(clickhouseConfig(clickhouse)))).code,"config")
      val explicitClickhouse=clickhouse.mapObject(_.add("passwordFile",Json.fromString("/run/secrets/db")).add("startWaitMs",Json.fromInt(1000)))
      assertEquals(load(clickhouseConfig(explicitClickhouse)).store,
        StoreConfig.ClickHouse(clickhouseEndpoint.copy(passwordFile=Some(Path.of("/run/secrets/db"))),1.second))
      def largeUpload(json: Json): Json = json.mapObject(_.add("chunk_bytes",Json.fromInt(262144))
        .add("max_artifact_bytes",Json.fromLong(8589934592L)))
      assertEquals(load(largeUpload(select("postgresql").mapObject(_.add("database",pg)))).limits.maxArtifactBytes,8589934592L)
      assertEquals(intercept[DomainError](load(largeUpload(mongoConfig(mongo)))).code,"mongo-upload-capacity")
      val mongoEndpoint=MongoEndpoint("mongodb://127.0.0.1:1/?replicaSet=manure","manure",None)
      assertEquals(load(mongoConfig(mongo)).store,StoreConfig.Mongo(mongoEndpoint,120.seconds))
      val explicitMongo=mongo.mapObject(_.add("login",mongoLogin).add("startWaitMs",Json.fromInt(3600000)))
      assertEquals(load(mongoConfig(explicitMongo)).store,
        StoreConfig.Mongo(mongoEndpoint.copy(login=Some(MongoLogin("writer",Path.of("/run/secrets/db"),"admin"))),1.hour))
      val all=select("memory").mapObject(_.add("database",pg).add("clickhouse",clickhouse).add("mongodb",mongo))
      assertEquals(load(all).store,StoreConfig.Memory)

      val badClickhouse=Vector(Json.Null,Json.arr(),clickhouse.mapObject(_.remove("user"))) ++ Vector(
        "url" -> Json.fromString("http://user:password@127.0.0.1:1"),"url" -> Json.fromString("http://127.0.0.1:0"),
        "database" -> Json.fromString("invalid/name"),"passwordFile" -> Json.fromString("relative"),
        "startWaitMs" -> Json.fromInt(999),"startWaitMs" -> Json.Null,"extra" -> Json.True
      ).map((key,value) => clickhouse.mapObject(_.add(key,value)))
      val badMongo=Vector(Json.Null,Json.arr(),mongo.mapObject(_.remove("uri"))) ++ Vector(
        "uri" -> Json.fromString("mongodb://user:password@127.0.0.1:1/?replicaSet=manure"),
        "uri" -> Json.fromString("mongodb://127.0.0.1:1/other?replicaSet=manure"),
        "uri" -> Json.fromString("mongodb://127.0.0.1:1/"),"uri" -> Json.fromString("mongodb+srv://example.invalid/"),
        "database" -> Json.fromString("invalid/name"),"login" -> Json.Null,"login" -> mongoLogin.mapObject(_.remove("source")),
        "login" -> mongoLogin.mapObject(_.add("passwordFile",Json.fromString("relative"))),
        "login" -> mongoLogin.mapObject(_.add("password",Json.fromString("not-a-file"))),
        "startWaitMs" -> Json.fromInt(3600001),"extra" -> Json.True
      ).map((key,value) => mongo.mapObject(_.add(key,value)))
      val invalid=Vector(base,select("postgresql"),select("clickhouse"),select("mongodb"),select("postgres"),
        select("memory").mapObject(_.add("database",Json.Null)),
        select("memory").mapObject(_.add("clickhouse",clickhouse.mapObject(_.add("passwordFile",Json.fromString("relative"))))),
        select("memory").mapObject(_.add("mongodb",mongo.mapObject(_.add("database",Json.fromString("invalid/name"))))),
        base.mapObject(_.add("storage",Json.Null).add("database",pg)),base.mapObject(_.add("storage",Json.True).add("database",pg)))
      (invalid ++ badClickhouse.map(clickhouseConfig) ++ badMongo.map(mongoConfig)).foreach { json =>
        assertEquals(intercept[DomainError](load(json)).code,"bad-envelope",clue(json.noSpaces))
      }
    finally Files.deleteIfExists(path)
  }

  test("D10 database.limits pool keys: omitted, one admission below 8 connections and 3 + 3 at 8; set, together within maxConnections - 2") {
    val directory=Files.createTempDirectory("manure-pool-config-")
    val path=directory.resolve("config.json")
    def pool(limits: (String,Int)*): Option[(Int,Int,Boolean)] =
      val bounds=Vector("queueTimeoutMs","connectTimeoutMs","statementTimeoutMs","lockTimeoutMs","idleTransactionTimeoutMs","socketTimeoutMs").map(_ -> 5000)
      val user=Json.obj("id" -> Json.fromString("operator"),"type" -> Json.fromString("human"),"login" -> Json.fromString("operator"),
        "passwordHashFile" -> Json.fromString("/run/secrets/operator"))
      Files.writeString(path,Json.obj("data_dir" -> Json.fromString("/var/lib/manure"),"api_origin" -> Json.fromString("https://artifacts.example.test"),
        "content_mode" -> Json.fromString("path"),"users" -> Json.arr(user),"database" -> Json.obj("jdbcUrl" -> Json.fromString("jdbc:postgresql://127.0.0.1:1/x"),
          "user" -> Json.fromString("manure"),"passwordFile" -> Json.fromString("/run/secrets/db"),
          "limits" -> Json.obj((("maxQueued" -> 1) +: (bounds ++ limits)).map((key,value) => key -> Json.fromInt(value))*))).noSpaces)
      try Some(Config.load(path).databasePool).map(p => (p.request,p.background,p.fixed)) catch case _: DomainError => None
    try
      assertEquals(pool("maxConnections" -> 1),Some((1,0,false)))
      assertEquals(pool("maxConnections" -> 8),Some((3,3,true)))
      assertEquals(pool("maxConnections" -> 8,"requestConnections" -> 2,"backgroundConnections" -> 4),Some((2,4,true)))
      assertEquals(pool("maxConnections" -> 8,"requestConnections" -> 3,"backgroundConnections" -> 4),None)
      assertEquals(pool("maxConnections" -> 8,"backgroundConnections" -> 4),None)
    finally
      Files.deleteIfExists(path);Files.deleteIfExists(directory)
  }

  test("accounts and users[].admin are closed key sets; creation flags never imply the master switch") {
    val directory=Files.createTempDirectory("manure-accounts-config-")
    val path=directory.resolve("config.json")
    val limits=Json.obj("maxConnections" -> Json.fromInt(1),"maxQueued" -> Json.fromInt(1)).deepMerge(Json.obj(Vector("queueTimeoutMs",
      "connectTimeoutMs","statementTimeoutMs","lockTimeoutMs","idleTransactionTimeoutMs","socketTimeoutMs").map(_ -> Json.fromInt(5000))*))
    val admin=Json.obj("id" -> Json.fromString("operator"),"type" -> Json.fromString("human"),"login" -> Json.fromString("operator"),
      "passwordHashFile" -> Json.fromString("/run/secrets/operator"),"admin" -> Json.True)
    val base=Json.obj("data_dir" -> Json.fromString("/var/lib/manure"),"api_origin" -> Json.fromString("https://artifacts.example.test"),
      "content_mode" -> Json.fromString("path"),
      "users" -> Json.arr(admin),"database" -> Json.obj("jdbcUrl" -> Json.fromString("jdbc:postgresql://127.0.0.1:1/x"),
        "user" -> Json.fromString("manure"),"passwordFile" -> Json.fromString("/run/secrets/db"),"limits" -> limits))
    val accounts=Json.obj("enabled" -> Json.True,"key_file" -> Json.fromString("/run/credentials/accounts-key"),
      "signup" -> Json.obj("enabled" -> Json.True,"require_approval" -> Json.False,"max_users" -> Json.fromInt(7)),
      "enrollment" -> Json.obj("enabled" -> Json.True,"ttl_s" -> Json.fromInt(600)),
      "issuer" -> Json.fromString("Manure (artifacts)"),"reserved_usernames" -> Json.arr(Json.fromString("boss")))
    def load(json: Json): Option[Config] =
      Files.writeString(path,json.noSpaces)
      try Some(Config.load(path)) catch case _: DomainError => None
    def withAccounts(value: Json): Json = base.mapObject(_.add("accounts",value))
    def nested(key: String,field: String,value: Json): Json = withAccounts(accounts.mapObject(_.add(key,accounts.hcursor.downField(key).focus.get.mapObject(_.add(field,value)))))
    try
      assertEquals(load(base).map(c => (c.accounts,c.users.map(_.admin))),Some((None,Vector(true))))
      assertEquals(load(withAccounts(accounts)).flatMap(_.accounts),Some(AccountsConfig(true,Some(Path.of("/run/credentials/accounts-key")),
        AccountSignupConfig(true,false,7),AccountEnrollmentConfig(true,600),"Manure (artifacts)",Vector("boss"))))
      assertEquals(load(withAccounts(Json.obj("enabled" -> Json.False))).flatMap(_.accounts),Some(AccountsConfig(false,None,
        AccountsConfig.defaultSignup,AccountsConfig.defaultEnrollment,"Manure (artifacts.example.test)",Vector.empty)))
      Vector(
        withAccounts(accounts.mapObject(_.add("keyFile",Json.fromString("/run/k")))),
        nested("signup","requireApproval",Json.True),
        nested("enrollment","ttlSeconds",Json.fromInt(600)),
        base.mapObject(_.add("users",Json.arr(admin.mapObject(_.add("isAdmin",Json.True))))),
        withAccounts(accounts.mapObject(_.add("enabled",Json.False))),
        withAccounts(accounts.mapObject(_.remove("key_file"))),
        withAccounts(accounts.mapObject(_.add("key_file",Json.fromString("relative/key")))),
        withAccounts(accounts.mapObject(_.add("key_file",Json.fromString("/nix/store/key")))),
        withAccounts(accounts.mapObject(_.remove("enabled"))),
        nested("signup","max_users",Json.fromInt(1001)),
        withAccounts(accounts.mapObject(_.add("issuer",Json.fromString("a:b")))),
        base.mapObject(_.add("users",Json.arr(admin.mapObject(_.add("admin",Json.False))))).mapObject(_.add("accounts",accounts)),
        base.mapObject(_.add("users",Json.arr(admin.mapObject(_.add("id",Json.fromString("operator\u0000")))))),
        base.mapObject(_.add("users",Json.arr(admin.mapObject(_.remove("login").remove("passwordHashFile")
          .add("tokens",Json.arr(Json.obj("id" -> Json.fromString("t"),"hashFile" -> Json.fromString("/run/t"))))))))
      ).foreach(json => assertEquals(load(json),None,clue(json.noSpaces)))
    finally
      Files.deleteIfExists(path);Files.deleteIfExists(directory)
  }

  test("the block of provider sign-in: what needs neither a file nor the kinds is refused where the configuration is read, by the member as this configuration spells it and without a value; what needs them is left to the start") {
    val base=CurrentWire.parse("""{
      "data_dir": "/var/lib/manure", "api_origin": "https://artifacts.example.org", "content_mode": "path",
      "users": [{"id": "operator", "type": "human", "login": "operator", "passwordHashFile": "/run/secrets/operator", "admin": true},
                {"id": "the second user's id", "type": "human", "login": "second", "passwordHashFile": "/run/secrets/second",
                 "identities": [{"provider": "hub", "subject": "subject-7654321"}]}],
      "database": {"jdbcUrl": "jdbc:postgresql://127.0.0.1:1/x", "user": "manure", "passwordFile": "/run/secrets/db",
        "limits": {"maxConnections": 1, "maxQueued": 1, "queueTimeoutMs": 5000, "connectTimeoutMs": 5000,
          "statementTimeoutMs": 5000, "lockTimeoutMs": 5000, "idleTransactionTimeoutMs": 5000, "socketTimeoutMs": 5000}},
      "accounts": {"enabled": true, "key_file": "/run/secrets/accounts-key", "sso": {
        "origin": "https://not-this-service.example.org",
        "providers": [{"name": "issuer", "kind": "oidc", "settings": {"clientSecretFile": "/nix/store/a-secret"}},
                      {"name": "hub", "kind": "a-kind-of-another-build"}],
        "rules": [{"name": "team", "provider": "issuer", "asserted": {"noSuchClaim": "staff"}, "outcome": "admit"}]}}
    }""")
    def block(edit: io.circe.JsonObject => io.circe.JsonObject): Json = base.hcursor.downField("accounts").downField("sso").withFocus(_.mapObject(edit)).top.get
    def first(list: String,edit: io.circe.JsonObject => io.circe.JsonObject): Json =
      base.hcursor.downField("accounts").downField("sso").downField(list).downArray.withFocus(_.mapObject(edit)).top.get
    def secondUser(edit: io.circe.JsonObject => io.circe.JsonObject): Json = base.hcursor.downField("users").downN(1).withFocus(_.mapObject(edit)).top.get
    def identity(members: (String,String)*): Json = Json.obj(members.map((name,value) => name -> Json.fromString(value))*)
    val rule=base.hcursor.downField("accounts").downField("sso").downField("rules").downArray.focus.get
    // What the start judges is in the block as it stands: a kind this build may not have, settings their kind will
    // refuse, a secret in the Nix store, an attribute no provider asserts, an origin that is not the service's.
    assertEquals(Config.decode(base).accounts.flatMap(_.sso).map(_.providers.map(_.kind)),Some(Vector("oidc","a-kind-of-another-build")))
    Vector(
      "a member the block does not have" -> block(_.add("sessionDays",Json.fromInt(7))),
      "a member a provider does not have" -> first("providers",_.add("secret",Json.fromString("a"))),
      "a member a rule does not have" -> first("rules",_.add("admin",Json.True)),
      "a member an identity does not have" -> secondUser(_.add("identities",Json.arr(identity("provider" -> "hub","subject" -> "s","login" -> "second")))),
      "providers that are no list" -> block(_.add("providers",Json.obj())),
      "days that are no number" -> block(_.add("session_days",Json.True)),
      "a provider without a kind" -> first("providers",_.remove("kind")),
      "settings that are no object" -> first("providers",_.add("settings",Json.arr())),
      "values of an attribute that are no texts" -> first("rules",_.add("asserted",Json.obj("team" -> Json.fromInt(1))))
    ).foreach((name,json) => assertEquals(scala.util.Try(Config.decode(json)).failed.toOption.collect { case refused: DomainError => refused.code },Some("bad-envelope"),name))
    Vector(
      "accounts.sso.session_days" -> block(_.add("session_days",Json.fromInt(91))),
      "accounts.sso.otherwise" -> block(_.add("otherwise",Json.fromString("allow"))),
      "accounts.sso.password_form" -> block(_.add("password_form",Json.fromString("hidden"))),
      "accounts.sso.providers[0].name" -> first("providers",_.add("name",Json.fromString("Issuer"))),
      "accounts.sso.providers[1].name" -> block(sso => sso.add("providers",Json.fromValues(sso("providers").get.asArray.get.map(_.mapObject(_.add("name",Json.fromString("issuer"))))))),
      "accounts.sso.rules[0].provider" -> first("rules",_.add("provider",Json.fromString("nobody"))),
      "accounts.sso.rules[0]" -> first("rules",_.remove("asserted")),
      "accounts.sso.rules[0].everyone" -> first("rules",_.add("everyone",Json.True)),
      "accounts.sso.rules[1].name" -> block(_.add("rules",Json.arr(rule,rule))),
      "users[1].identities[0].provider" -> secondUser(_.add("identities",Json.arr(identity("provider" -> "nobody","subject" -> "subject-7654321")))),
      "users[1].identities[1]" -> secondUser(_.add("identities",Json.arr(identity("provider" -> "hub","subject" -> "subject-7654321"),identity("provider" -> "hub","subject" -> "subject-7654321")))),
      "users[1].identities[0].provider" -> base.hcursor.downField("accounts").withFocus(_.mapObject(_.remove("sso"))).top.get
    ).foreach { (member,json) =>
      val detail=scala.util.Try(Config.decode(json)).failed.toOption.collect { case refused: SignInConfigurationFailure => refused.detail }.getOrElse(fail(s"$member: not refused as a fault of the block"))
      assert(detail.startsWith(member + ": "),s"$member: the fault names another member")
      Vector("the second user's id","subject-7654321","nobody","Issuer","hidden","allow").foreach(value => assert(!detail.contains(value),s"$member: the fault holds a value of the configuration"))
    }
  }

  test("a kind that this build does not have passes check-config and refuses the start, by its member; a secret file whose path leads into the Nix store refuses it too, and the same file at a run-time path does not") {
    val directory=Files.createTempDirectory("manure-sign-in-start-")
    val path=directory.resolve("config.json")
    val hash=Files.writeString(directory.resolve("operator.hash"),ponygirls.auth.Password.hash("an invented password".toCharArray)+"\n")
    val key=Files.writeString(directory.resolve("accounts.key"),ponygirls.auth.Secrets.generate())
    def sso(kind: String): Json = Json.obj("providers" -> Json.arr(Json.obj("name" -> Json.fromString("people"),"kind" -> Json.fromString(kind))))
    val config=Json.obj("storage" -> Json.fromString("memory"),"files" -> Json.fromString("store"),"api_origin" -> Json.fromString("http://127.0.0.1:0"),
      "port" -> Json.fromInt(0),"loopback_dev" -> Json.True,"content_mode" -> Json.fromString("path"),
      "dashboard_dir" -> Json.Null,"unlock_shell_dir" -> Json.Null,"viewer_dir" -> Json.Null,
      "users" -> Json.arr(Json.obj("id" -> Json.fromString("operator"),"type" -> Json.fromString("human"),"login" -> Json.fromString("operator"),
        "passwordHashFile" -> Json.fromString(hash.toString),"admin" -> Json.True)),
      "accounts" -> Json.obj("enabled" -> Json.True,"key_file" -> Json.fromString(key.toString),"sso" -> sso("dummy")))
    try
      Files.writeString(path,config.noSpaces)
      // What check-config runs. The kind `dummy` is of the mock world: a command of production has no such kind.
      assertEquals(Config.load(path).accounts.flatMap(_.sso).map(_.providers.map(_.kind)),Some(Vector("dummy")))
      val lines=new java.util.concurrent.ConcurrentLinkedQueue[String]
      val exit=Main.runWithError(List("serve",path.toString),line => cats.effect.IO(lines.add(line)).void).unsafeRunSync()
      assertEquals(exit,cats.effect.ExitCode.Error)
      val line=String.join("\n",lines)
      assert(line.contains("stage=wiring") && line.contains("accounts.sso.providers[0].kind"),"the start's failure does not name the kind's member")

      AccountFixture.mockProviders { registry =>
        val loaded=Config.load(path)
        val (atRunTime,inTheStore)=("/run/credentials/client-secret","/nix/./store/client-secret")
        // A reader of the mock world that holds the four files, each at its path as written.
        val reader=new ponygirls.auth.boundary.DigestReader.Dummy(Vector(hash.toString -> Files.readString(hash),key.toString -> Files.readString(key),
          atRunTime -> "the-client-secret-of-the-case",inTheStore -> "the-client-secret-of-the-case")
          .foldLeft(new ponygirls.auth.boundary.DigestReader.Synthetic("unused-digest",ponygirls.auth.Secrets.digest("unused")))((input,file) =>
            input.withCredential(Path.of(file._1),file._2)))
        def start(secretFile: String): Auth = new Auth(loaded.users,loaded.accounts.map(_.copy(sso=Some(ponygirls.auth.boundary.SignInConfig(None,7,"deny","shown",
          Vector(ponygirls.auth.boundary.ProviderConfig("hub","github",true,"Hub",Json.obj("clientId" -> Json.fromString("0123456789abcdef0123"),
            "clientSecretFile" -> Json.fromString(secretFile)))),Vector.empty)))),reader,registry,loaded.origins)
        assertEquals(start(atRunTime).imperative.flatMap(_.sso).map(_.providers.map(_.name.value)),Some(Vector("hub")))
        assert(intercept[SignInConfigurationFailure](start(inTheStore)).detail.startsWith("accounts.sso.providers[0].settings.clientSecretFile: "))
      }
    finally
      Files.deleteIfExists(path);Files.deleteIfExists(hash);Files.deleteIfExists(key);Files.deleteIfExists(directory)
  }
