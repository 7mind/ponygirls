package haystack.auth

import cats.effect.{ExitCode, IO}
import cats.effect.unsafe.implicits.global
import haystack.{ClickHouseConfig, Config, EmbeddingConfig, EmbeddingStart, Main, StoreConfig}
import haystack.domain.Fault
import haystack.storage.TestSupport
import io.circe.Json
import java.io.{ByteArrayOutputStream, PrintStream}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.sql.DriverManager
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{EmbeddingSpace, EmbeddingTransport, HttpEmbeddingService, RetrievalError}
import ponygirls.runtime.{CredentialFile, JdbcPoolSizing}
import scala.concurrent.duration.*
import scala.util.Using

/** BA/BG + owned filesystem: characterize the actual configuration/startup
  * rejection path. Subprocess/SIGTERM is transport-owned.
  * The configuration's rules need no store, for either store. Where a case starts a server that binds, the store is
  * PostgreSQL: this suite runs without a ClickHouse server, and `ClickHouseMainTest` starts `Main` on one.
  */
class StartupConfigTest extends munit.FunSuite {
  override val munitTimeout = 30.seconds
  /** A failed start exits within seconds; the bound only stops a hung child. */
  private val ChildExitBound = 25.seconds
  import AuthFixtures.*
  import MainFixtures.{clickhouse, file, onClickHouse, set, valid}
  /** Runs one command in process; keeps its exit code, its complete stderr and its complete stdout. */
  private def captured(command: String, path: String): (ExitCode, String, String) = {
    val err = new ByteArrayOutputStream(); val out = new ByteArrayOutputStream(); val (originalErr, originalOut) = (System.err, System.out)
    val exit = try {
      System.setErr(new PrintStream(err, true, UTF_8)); System.setOut(new PrintStream(out, true, UTF_8))
      Main.run(List(command, path)).unsafeRunSync()
    } finally { System.setErr(originalErr); System.setOut(originalOut) }
    (exit, err.toString(UTF_8), out.toString(UTF_8))
  }
  /** Runs `haystack.Main` as deployed in a child JVM ([[MainFixtures.child]]), bounded by [[ChildExitBound]]. */
  private def child(dir: Path, options: Vector[String], arguments: String*): (Int, List[String], String) = MainFixtures.child(dir, options, ChildExitBound, arguments*)
  /** A disposable database on the owned test cluster, dropped afterwards. */
  private def freshDatabase[A](body: String => A): A = {
    val config = TestSupport.databaseConfig
    val name = "haystack_start_" + java.util.UUID.randomUUID().toString.replace("-", "")
    def admin(sql: String): Unit = Using.resource(DriverManager.getConnection(config.jdbcUrl, config.user, CredentialFile.read(config.passwordFile))) { c =>
      Using.resource(c.createStatement())(_.execute(sql)); ()
    }
    admin("CREATE DATABASE " + name)
    try body(config.jdbcUrl.take(config.jdbcUrl.lastIndexOf('/') + 1) + name) finally admin("DROP DATABASE " + name + " WITH (FORCE)")
  }
  test("complete current config loads exactly and check-config validates auth without DB access") { directory { dir =>
    val path = file(dir, valid(dir)); val loaded = Config.load(path)
    assertEquals(loaded.listenHost, "127.0.0.1"); assertEquals(loaded.listenPort, 8765)
    assertEquals(loaded.authReloadMs, 1000); assertEquals(loaded.auth.users.map(_.userType), Vector("human", "agent"))
    val database = loaded.postgresql.getOrElse(fail("the section database"))
    assertEquals(database.startWait, 120.seconds)
    assertEquals(database.pool, JdbcPoolSizing.compatible(database.database.limits))
    val pool = Config.load(file(dir, set(set(valid(dir), "database/limits/requestConnections", Json.fromInt(1)), "database/limits/backgroundConnections", Json.fromInt(1)))).postgresql.map(_.pool).getOrElse(fail("the section database"))
    assertEquals((pool.request, pool.background, pool.fixed), (1, 1, true))
    assertEquals(loaded.retrieval.embedding, None); assertEquals(loaded.retrieval.policy.approvedFieldPrefixes, Vector("/public"))
    assertEquals(Auth.load(loaded.auth).authenticate(AliceToken).map(_.userId), Some("alice"))
    assertEquals(Main.run(List("check-config", path.toString)).unsafeRunSync(), ExitCode.Success)
  } }
  test("indexing policy loads from the optional top-level object") { directory { dir =>
    val base = valid(dir)
    def load(json: Json): Config = Config.load(file(dir, json))
    assertEquals(load(base).indexingPolicy, IndexingPolicy(true, false, false))
    val flags = Json.obj("defaultEnabled" -> Json.False, "allowOptIn" -> Json.True, "allowOptOut" -> Json.True)
    assertEquals(load(set(base, "indexing", flags)).indexingPolicy, IndexingPolicy(false, true, true))
    for (invalid <- List(Json.Null, Json.obj("allowOptOut" -> Json.fromString("true"))))
      assertEquals(intercept[Fault](load(set(base, "indexing", invalid))).code, "config")
  } }
  test("optional password-only human fields load without changing legacy omitted defaults") { directory { dir=>
    val base=valid(dir)
    val users=base.hcursor.downField("auth").get[Vector[Json]]("users").toOption.get
    val hash=write(dir,"human.password",ponygirls.auth.Password.hash(AlicePassword.toCharArray))
    val human=users.head.mapObject(_.add("login",Json.fromString("alice")).add("passwordHashFile",Json.fromString(hash)).add("enabled",Json.False).add("tokens",Json.arr()))
    val path=file(dir,set(base,"auth/users",Json.arr(human,users(1))))
    val loaded=Config.load(path)
    assertEquals(loaded.auth.users.head.login,Some("alice"));assertEquals(loaded.auth.users.head.passwordHashFile,Some(hash))
    assert(!loaded.auth.users.head.enabled);assert(loaded.auth.users(1).enabled)
    assertEquals(Auth.load(loaded.auth).users.head.enabled,false)
    assertEquals(Main.run(List("check-config",path.toString)).unsafeRunSync(),ExitCode.Success)
    Vector("enabled"->Json.Null,"enabled"->Json.fromString("true"),"login"->Json.Null,"passwordHashFile"->Json.fromInt(1)).foreach { case(key,value)=>
      val invalid=human.mapObject(_.add(key,value))
      intercept[Exception](Config.load(file(dir,set(base,"auth/users",Json.arr(invalid,users(1))))))
    }
  }}
  Vector(
    "listenPort" -> Json.fromInt(0), "listenPort" -> Json.fromInt(65536), "listenHost" -> Json.fromString(""), "authReloadMs" -> Json.fromInt(99),
    "authReloadMs" -> Json.fromInt(60001), "database/jdbcUrl" -> Json.fromString("jdbc:postgresql://secret:password@localhost/test"),
    "database/jdbcUrl" -> Json.fromString("jdbc:postgresql://localhost/test?password=secret"), "database/passwordFile" -> Json.fromString("relative-secret"),
    "database/limits/maxConnections" -> Json.fromInt(0), "database/limits/maxQueued" -> Json.fromInt(-1),
    "database/limits/queueTimeoutMs" -> Json.fromInt(0), "database/limits/socketTimeoutMs" -> Json.fromInt(3600001),
    "database/limits/startWaitMs" -> Json.fromInt(999), "database/limits/startWaitMs" -> Json.fromInt(3600001),
    "database/limits/requestConnections" -> Json.fromInt(1), "database/limits/backgroundConnections" -> Json.fromInt(3),
    "retrieval/approvedFieldPrefixes" -> Json.arr(Json.fromString("not-a-pointer")), "retrieval/approvedFieldPrefixes" -> Json.arr(Json.fromString("/bad~2")),
    "retrieval/approvedFieldPrefixes" -> Json.arr(Json.fromString("/a"), Json.fromString("/a")), "retrieval/maxChunkBytes" -> Json.fromInt(3),
    "retrieval/maxConcurrent" -> Json.fromInt(0), "retrieval/maxConcurrent" -> Json.fromInt(33), "retrieval/maxQueued" -> Json.fromInt(1025),
    "retrieval/batchSize" -> Json.fromInt(0), "retrieval/batchSize" -> Json.fromInt(1025), "listenPort" -> Json.fromString("8765")
  ).zipWithIndex.foreach { case ((path, value), i) =>
    test(s"invalid current configuration $i fails startup, not fallback/default coercion") { directory { dir =>
      val pathToConfig = file(dir, set(valid(dir), path, value))
      intercept[Exception](Config.load(pathToConfig))
      assertEquals(Main.run(List("check-config", pathToConfig.toString)).unsafeRunSync(), ExitCode.Error)
    } }
  }
  Vector("empty-users", "duplicate-users", "unknown-user-type", "missing-hash-file", "malformed-hash", "wrong-namespace", "wrong-insecure-origin").foreach { kind =>
    test("Main rejects startup auth: " + kind) { directory { dir =>
      val base = valid(dir)
      val users = base.hcursor.downField("auth").get[Vector[Json]]("users").toOption.get
      val json = kind match {
        case "empty-users" => set(base, "auth/users", Json.arr())
        case "duplicate-users" => set(base, "auth/users", Json.arr((users :+ users.head)*))
        case "unknown-user-type" => set(base, "auth/users", Json.arr(users.head.mapObject(_.add("type", Json.fromString("robot")))))
        case "missing-hash-file" =>
          Files.delete(dir.resolve("alice.sha")); base
        case "malformed-hash" =>
          Files.writeString(dir.resolve("alice.sha"), "INVALID-SYNTHETIC-DIGEST"); base
        case "wrong-namespace" => set(base, "auth/activityProjectId", Json.fromString(""))
        case _ => set(base, "auth/insecureHttpOrigins", Json.arr(Json.fromString("http://other.test:8085")))
      }
      val path = file(dir, json)
      Vector("check-config", "migrate", "serve").foreach { command =>
        assertEquals(Main.run(List(command, path.toString)).unsafeRunSync(), ExitCode.Error)
      }
    } }
  }
  test("a FIFO at a token's digest path fails the config stage at once with the line of an unreadable credential file") { directory { dir =>
    val path = file(dir, valid(dir)); val digest = dir.resolve("alice.sha")
    val unreadable = (ExitCode.Error, "haystack failure stage=config code=config error=Fault message=\"unreadable credential file\"\n", "")
    // The captured output is compared, never printed: a regression could print what it read.
    def exact(result: (ExitCode, String, String), command: String): Unit =
      assert(result == unreadable, s"$command: the exit code or the output differs from the unreadable-credential-file failure")
    Files.delete(digest)
    Vector("check-config", "migrate", "serve").foreach(command => exact(captured(command, path.toString), command))
    val fifo = Fifo.make(digest)
    Vector("check-config", "migrate", "serve").foreach { command =>
      // No writer: a config stage that opens the FIFO blocks until the probe's bound and its release.
      Fifo.probe(fifo)(IO.blocking(captured(command, path.toString))).unsafeRunSync()
        .fold(reason => fail(s"$command at a FIFO digest path: $reason"), exact(_, command))
    }
  } }
  test("an unreachable database is waited for until startWaitMs, then fails the database-wait stage with its SQLSTATE and without the URL") { directory { dir =>
    val started = System.nanoTime()
    assertEquals(captured("migrate", file(dir, set(valid(dir), "database/limits/startWaitMs", Json.fromInt(1000))).toString),
      (ExitCode.Error, "haystack database-wait code=jdbc-08001\nhaystack failure stage=database-wait code=jdbc-08001 error=JdbcFailure message=\"database-wait-timeout\"\n", ""))
    assert((System.nanoTime() - started).nanos >= 1.second)
  } }
  /** The section `clickhouse` of a server that nothing listens for, with a password file. */
  private def unreachable(dir: Path, members: (String, Json)*): Json =
    clickhouse("http://127.0.0.1:1", "haystack_synthetic", "synthetic", (("passwordFile" -> Json.fromString(write(dir, "clickhouse.password", "synthetic-not-a-secret"))) +: members)*)
  private val ConfigFault = "haystack failure stage=config code=config error=Fault message=\"invalid service configuration\"\n"
  test("a configuration without the key storage selects PostgreSQL, as storage postgresql does; a clickhouse section beside it is read and not selected") { directory { dir =>
    val loaded = Config.load(file(dir, valid(dir)))
    assertEquals((loaded.store, loaded.clickhouse), (StoreConfig.Postgresql(loaded.postgresql.getOrElse(fail("the section database"))), None))
    assertEquals(Config.load(file(dir, set(valid(dir), "storage", Json.fromString("postgresql")))), loaded)
    val both = Config.load(file(dir, set(valid(dir), "clickhouse", unreachable(dir))))
    assertEquals((both.store, both.postgresql), (loaded.store, loaded.postgresql))
    assertEquals(both.clickhouse, Some(ClickHouseConfig(ponygirls.clickhouse.Endpoint(java.net.URI.create("http://127.0.0.1:1"), "haystack_synthetic", "synthetic",
      Some(dir.resolve("clickhouse.password"))), 120.seconds)))
  } }
  test("storage clickhouse selects the clickhouse section: the endpoint, its password file if it names one, and a start wait of 120 seconds unless it configures one; the database section may be absent, and beside it is read and not selected") { directory { dir =>
    def load(json: Json): Config = Config.load(file(dir, json))
    val selected = load(onClickHouse(valid(dir), unreachable(dir)))
    val section = selected.clickhouse.getOrElse(fail("the section clickhouse"))
    assertEquals((selected.store, section.startWait, section.startWait), (StoreConfig.ClickHouse(section), ponygirls.clickhouse.ClickHouseWait.defaultBound, 120.seconds))
    assertEquals(selected.postgresql, load(valid(dir)).postgresql)
    assertEquals(load(onClickHouse(valid(dir), unreachable(dir, "startWaitMs" -> Json.fromInt(1000)))).clickhouse.map(_.startWait), Some(1.second))
    val alone = load(onClickHouse(valid(dir).mapObject(_.remove("database")), clickhouse("https://clickhouse.test:8443/", "haystack", "haystack")))
    assertEquals((alone.postgresql, alone.clickhouse.map(_.endpoint), alone.store), (None, Some(ponygirls.clickhouse.Endpoint(java.net.URI.create("https://clickhouse.test:8443/"), "haystack", "haystack", None)),
      StoreConfig.ClickHouse(alone.clickhouse.get)))
    // check-config reads no store: nothing listens at either endpoint.
    assertEquals(captured("check-config", file(dir, onClickHouse(valid(dir), unreachable(dir))).toString), (ExitCode.Success, "", ""))
  } }
  test("the password file of the clickhouse section expands $CREDENTIALS_DIRECTORY/ as the other files do") { directory { dir =>
    val path = file(dir, onClickHouse(valid(dir).mapObject(_.remove("database")), clickhouse("http://127.0.0.1:1", "haystack", "haystack", "passwordFile" -> Json.fromString("$CREDENTIALS_DIRECTORY/clickhouse-password"))))
    assertEquals(MainFixtures.child(dir, Vector.empty, Map("CREDENTIALS_DIRECTORY" -> dir.toString), ChildExitBound, "check-config", path.toString), (0, Nil, ""))
    // Without the directory the reference has no meaning.
    assertEquals(captured("check-config", path.toString), (ExitCode.Error, ConfigFault, ""))
  } }
  Vector[(String, Json => Json)](
    "storage names no store this server has" -> (set(_, "storage", Json.fromString("mysql"))),
    "storage in another spelling" -> (set(_, "storage", Json.fromString("ClickHouse"))),
    "storage empty" -> (set(_, "storage", Json.fromString(""))),
    "storage null" -> (set(_, "storage", Json.Null)),
    "storage not a string" -> (set(_, "storage", Json.True)),
    "storage clickhouse without the clickhouse section" -> (set(_, "storage", Json.fromString("clickhouse"))),
    "storage postgresql without the database section" -> (json => set(json, "storage", Json.fromString("postgresql")).mapObject(_.remove("database"))),
    "no storage and no database section" -> (_.mapObject(_.remove("database")))
  ).foreach { (name, change) =>
    test(s"a configuration is refused as a configuration fault, at check-config too: $name") { directory { dir =>
      val path = file(dir, change(valid(dir)))
      assertEquals(intercept[Fault](Config.load(path)).code, "config")
      assertEquals(captured("check-config", path.toString), (ExitCode.Error, ConfigFault, ""))
    } }
  }
  Vector[(String, Path => Json)](
    "not an object" -> (_ => Json.fromString("http://127.0.0.1:8123")),
    "null" -> (_ => Json.Null),
    "without url" -> (unreachable(_).mapObject(_.remove("url"))),
    "without database" -> (unreachable(_).mapObject(_.remove("database"))),
    "without user" -> (unreachable(_).mapObject(_.remove("user"))),
    "url not a string" -> (unreachable(_, "url" -> Json.fromInt(8123))),
    "url that is no URL" -> (unreachable(_, "url" -> Json.fromString("not a url"))),
    "url without a scheme" -> (unreachable(_, "url" -> Json.fromString("127.0.0.1:8123"))),
    "url of another scheme" -> (unreachable(_, "url" -> Json.fromString("jdbc:clickhouse://127.0.0.1:8123"))),
    "url without a host" -> (unreachable(_, "url" -> Json.fromString("http:///haystack"))),
    "url with credentials" -> (unreachable(_, "url" -> Json.fromString("http://user:secret@127.0.0.1:8123"))),
    "url with a path" -> (unreachable(_, "url" -> Json.fromString("http://127.0.0.1:8123/haystack"))),
    "url with a query" -> (unreachable(_, "url" -> Json.fromString("http://127.0.0.1:8123/?database=haystack"))),
    "url with port 0" -> (unreachable(_, "url" -> Json.fromString("http://127.0.0.1:0"))),
    "url with a port beyond 65535" -> (unreachable(_, "url" -> Json.fromString("http://127.0.0.1:65536"))),
    "database that is no name" -> (unreachable(_, "database" -> Json.fromString("haystack-production"))),
    "database empty" -> (unreachable(_, "database" -> Json.fromString(""))),
    "user empty" -> (unreachable(_, "user" -> Json.fromString(""))),
    "user not a string" -> (unreachable(_, "user" -> Json.fromInt(1))),
    "user with a character no HTTP header carries" -> (unreachable(_, "user" -> Json.fromString("пользователь"))),
    "password file that is not absolute" -> (unreachable(_, "passwordFile" -> Json.fromString("clickhouse.password"))),
    "password file null" -> (unreachable(_, "passwordFile" -> Json.Null)),
    "start wait below a second" -> (unreachable(_, "startWaitMs" -> Json.fromInt(999))),
    "start wait beyond an hour" -> (unreachable(_, "startWaitMs" -> Json.fromInt(3600001))),
    "start wait not a number" -> (unreachable(_, "startWaitMs" -> Json.fromString("1000"))),
    "a member the section does not have" -> (unreachable(_, "passwordFiel" -> Json.fromString("/run/secrets/clickhouse"))),
    "a limit of the engine" -> (unreachable(_, "limits" -> Json.obj("unitSeconds" -> Json.fromInt(120))))
  ).foreach { (name, section) =>
    test(s"a clickhouse section is refused as a configuration fault, at check-config too, whichever store is selected: $name") { directory { dir =>
      Vector(onClickHouse(valid(dir), section(dir)), set(valid(dir), "clickhouse", section(dir))).foreach { json =>
        val path = file(dir, json)
        assertEquals(intercept[Fault](Config.load(path)).code, "config")
        assertEquals(captured("check-config", path.toString), (ExitCode.Error, ConfigFault, ""))
      }
    } }
  }
  test("a database section beside storage clickhouse is validated as it is when it is selected") { directory { dir =>
    Vector("database/jdbcUrl" -> Json.fromString("jdbc:postgresql://secret:password@localhost/test"), "database/limits/maxConnections" -> Json.fromInt(0),
        "database/limits/startWaitMs" -> Json.fromInt(999), "database/limits" -> Json.Null, "database" -> Json.Null).foreach { (key, value) =>
      val path = file(dir, onClickHouse(set(valid(dir), key, value), unreachable(dir)))
      intercept[Exception](Config.load(path))
      assertEquals(Main.run(List("check-config", path.toString)).unsafeRunSync(), ExitCode.Error, key)
    }
  } }
  test("a ClickHouse password that cannot be the value of an HTTP header ends a start at once, in the stage database-wait, as a credential failure with its fixed text; no line holds the password") { directory { dir =>
    Vector("synthetic-пароль-not-a-secret", "synthetic\u0001control-not-a-secret").foreach { password =>
      val section = clickhouse("http://127.0.0.1:1", "haystack_synthetic", "synthetic", "passwordFile" -> Json.fromString(write(dir, "clickhouse.password", password)))
      Vector("migrate", "serve").foreach { command =>
        val (exit, err, out) = captured(command, file(dir, onClickHouse(valid(dir), section)).toString)
        assert(!err.contains(password) && !out.contains(password), command)
        assertEquals((exit, err, out), (ExitCode.Error, "haystack failure stage=database-wait code=credential-file error=RuntimeFailure message=\"credential-file\"\n", ""), command)
      }
    }
  } }
  test("a ClickHouse server that is away is waited for until clickhouse.startWaitMs, then the start fails the database-wait stage with what the wait met and without the URL; the database section beside it is not asked") { directory { dir =>
    Vector("migrate", "serve").foreach { command =>
      val started = System.nanoTime()
      assertEquals(captured(command, file(dir, onClickHouse(valid(dir), unreachable(dir, "startWaitMs" -> Json.fromInt(1000)))).toString),
        (ExitCode.Error, "haystack database-wait code=clickhouse-unreachable\nhaystack failure stage=database-wait code=clickhouse-unreachable error=ClickHouseWaitFailure message=\"database-wait-timeout\"\n", ""), command)
      assert((System.nanoTime() - started).nanos >= 1.second, command)
    }
  } }
  test("an unusable config path or serve's listen host fails the config stage before anything starts") { directory { dir =>
    assertEquals(captured("serve", "config\u0000.json"),
      (ExitCode.Error, "haystack failure stage=config code=internal error=InvalidPathException message=\"unexpected failure\"\n", ""))
    assertEquals(captured("serve", file(dir, set(valid(dir), "listenHost", Json.fromString("not a host"))).toString),
      (ExitCode.Error, "haystack failure stage=config code=config error=Fault message=\"invalid listen host\"\n", ""))
  } }
  test("an invalid retrieval.embedding fails the config stage with the embedding client's own code, at check-config, migrate and serve and whichever store is selected, before any store is reached") { directory { dir =>
    /** A complete embedding endpoint that fits the fixture's corpus policy and batch size; nothing listens at it. */
    val embedding = Json.obj("operationUrl" -> Json.fromString("http://127.0.0.1:1/v1/embeddings"), "model" -> Json.fromString("synthetic-fixture"), "revision" -> Json.fromString("v1"),
      "dimensions" -> Json.fromInt(3), "sendDimensions" -> Json.False, "documentPrefix" -> Json.fromString(""), "queryPrefix" -> Json.fromString(""), "normalization" -> Json.fromString("cosine"),
      "credentialFile" -> Json.fromString(write(dir, "embedding.credential", "")), "deadlineMs" -> Json.fromInt(1000), "maxResponseBytes" -> Json.fromInt(65536), "maxBatch" -> Json.fromInt(16),
      "maxInputBytes" -> Json.fromInt(8192), "maxRequestBytes" -> Json.fromInt(262144))
    val stores = Vector("postgresql" -> valid(dir), "clickhouse" -> onClickHouse(valid(dir), unreachable(dir)))
    stores.foreach { (store, json) =>
      val path = file(dir, set(json, "retrieval/embedding", embedding))
      assertEquals(Config.load(path).retrieval.embedding.collect { case EmbeddingConfig.Declared(endpoint) => endpoint.space.dimensions }, Some(3), store)
      assertEquals(captured("check-config", path.toString), (ExitCode.Success, "", ""), store)
    }
    Vector("operationUrl" -> Json.fromString("not a url"), "operationUrl" -> Json.fromString("ftp://127.0.0.1/v1/embeddings"), "operationUrl" -> Json.fromString("http://user@127.0.0.1:1/v1/embeddings"),
      "model" -> Json.fromString(""), "revision" -> Json.fromString(""), "dimensions" -> Json.fromInt(0), "dimensions" -> Json.fromInt(4001), "normalization" -> Json.fromString("euclidean"),
      "credentialFile" -> Json.fromString(""), "maxResponseBytes" -> Json.fromInt(0), "maxBatch" -> Json.fromInt(1025), "maxInputBytes" -> Json.fromInt(0), "maxRequestBytes" -> Json.fromInt(0)).foreach { (member, value) =>
      stores.foreach { (store, json) =>
        val path = file(dir, set(set(json, "retrieval/embedding", embedding), "retrieval/embedding/" + member, value))
        Vector("check-config", "migrate", "serve").foreach { command =>
          assertEquals(captured(command, path.toString), (ExitCode.Error, "haystack failure stage=config code=config error=RetrievalError message=\"config\"\n", ""), s"$store $command $member ${value.noSpaces}")
        }
      }
    }
  } }
  /** The members of an embedding block that say how the operation is reached and bounded: those of both kinds. Nothing
    * listens at the URL. */
  private def reaching(dir: Path): Vector[(String, Json)] = Vector("operationUrl" -> Json.fromString("http://127.0.0.1:1/v1/embeddings"),
    "credentialFile" -> Json.fromString(write(dir, "embedding.credential", "")), "deadlineMs" -> Json.fromInt(1000), "maxResponseBytes" -> Json.fromInt(65536), "maxBatch" -> Json.fromInt(16),
    "maxInputBytes" -> Json.fromInt(8192), "maxRequestBytes" -> Json.fromInt(262144))
  /** The members that state the identity of a declared embedding service; their texts are found in no line. */
  private val stating: Vector[(String, Json)] = Vector("model" -> Json.fromString("CANARY-MODEL"), "revision" -> Json.fromString("CANARY-REVISION"), "dimensions" -> Json.fromInt(3),
    "sendDimensions" -> Json.False, "queryPrefix" -> Json.fromString("CANARY-QUERY-PREFIX"), "documentPrefix" -> Json.fromString("CANARY-DOCUMENT-PREFIX"), "normalization" -> Json.fromString("cosine"))
  private val ManifestUrl = "http://127.0.0.1:1/v1/embeddings/CANARY-MANIFEST"
  private val reporting: (String, Json) = "manifestUrl" -> Json.fromString(ManifestUrl)
  private def embedded(dir: Path, members: Vector[(String, Json)]): Path = file(dir, set(valid(dir), "retrieval/embedding", Json.fromFields(members)))
  /** The start's line for a refusal of the configuration by the shared embedding code, under its code. */
  private def refusedBy(code: String): String = s"haystack failure stage=config code=$code error=RetrievalError message=\"$code\"\n"
  private val KindRefused = "haystack failure stage=config code=config error=Fault message=\"retrieval.embedding has either manifestUrl or all of model, revision, dimensions, sendDimensions, " +
    "queryPrefix, documentPrefix, normalization: never both and never neither\"\n"
  test("an embedding block is of one of two kinds: declared, which states every member of the embedding space, and reported, which states manifestUrl and none of them; both load, the bounds of the operation being the same members in each") { directory { dir =>
    val transport = EmbeddingTransport("http://127.0.0.1:1/v1/embeddings", dir.resolve("embedding.credential").toString, 1.second, 65536, 16, 8192, 262144)
    val declared = embedded(dir, reaching(dir) ++ stating)
    assertEquals(Config.load(declared).retrieval.embedding,
      Some(EmbeddingConfig.Declared(transport.endpoint(EmbeddingSpace("CANARY-MODEL", "CANARY-REVISION", 3, false, "CANARY-QUERY-PREFIX", "CANARY-DOCUMENT-PREFIX", "cosine")))))
    val reported = embedded(dir, reaching(dir) :+ reporting)
    assertEquals(Config.load(reported).retrieval.embedding, Some(EmbeddingConfig.Reported(transport, ManifestUrl)))
    Vector(declared, reported).foreach(path => assertEquals(captured("check-config", path.toString), (ExitCode.Success, "", "")))
    assertEquals(Config.IdentityKeys, stating.map(_._1))
  } }
  test("an embedding block that states manifestUrl beside any member of the embedding space, or neither, is refused where the configuration is read, by a line that names the keys and no value; a declared block that lacks a member is an invalid configuration as before") { directory { dir =>
    val mixed = stating.map(member => reaching(dir) :+ reporting :+ member) :+ (reaching(dir) ++ stating :+ reporting) :+ (reaching(dir) :+ reporting :+ ("model" -> Json.Null))
    (mixed :+ reaching(dir)).foreach { members =>
      val path = embedded(dir, members)
      assertEquals(intercept[Fault](Config.load(path)).message, Config.EmbeddingKindRefused)
      Vector("check-config", "migrate", "serve").foreach(command => assertEquals(captured(command, path.toString), (ExitCode.Error, KindRefused, ""), s"$command ${members.map(_._1)}"))
    }
    assert(!KindRefused.contains("CANARY"))
    stating.foreach { (lacking, _) =>
      assertEquals(captured("check-config", embedded(dir, reaching(dir) ++ stating.filterNot(_._1 == lacking)).toString), (ExitCode.Error, ConfigFault, ""), lacking)
    }
    assertEquals(captured("check-config", embedded(dir, reaching(dir) :+ ("manifestUrl" -> Json.Null)).toString), (ExitCode.Error, ConfigFault, ""))
  } }
  test("a reported block is refused where the configuration is read, at check-config, migrate and serve, with the shared embedding code's own code and no value: a manifest URL that is no full HTTP URL or of another origin than the operation's, and bounds of the operation outside their own; a batch size beyond maxBatch is an invalid configuration as for a declared block") { directory { dir =>
    Vector("manifestUrl" -> Json.fromString("not a url"), "manifestUrl" -> Json.fromString("ftp://127.0.0.1:1/CANARY-MANIFEST"), "manifestUrl" -> Json.fromString("http://127.0.0.1:2/v1/embeddings/CANARY-MANIFEST"),
      "manifestUrl" -> Json.fromString("https://127.0.0.1:1/v1/embeddings/CANARY-MANIFEST"), "manifestUrl" -> Json.fromString("http://localhost:1/v1/embeddings/CANARY-MANIFEST"),
      "operationUrl" -> Json.fromString("http://user@127.0.0.1:1/v1/embeddings"), "credentialFile" -> Json.fromString(""), "maxInputBytes" -> Json.fromInt(0), "maxBatch" -> Json.fromInt(1025)).foreach { member =>
      val path = embedded(dir, (reaching(dir) :+ reporting).filterNot(_._1 == member._1) :+ member)
      assertEquals(intercept[RetrievalError](Config.load(path)).code, "config", member._2.noSpaces)
      Vector("check-config", "migrate", "serve").foreach(command => assertEquals(captured(command, path.toString), (ExitCode.Error, refusedBy("config"), ""), s"$command ${member._1} ${member._2.noSpaces}"))
    }
    // The fixture's batch size is 16.
    assertEquals(captured("check-config", embedded(dir, (reaching(dir) :+ reporting).filterNot(_._1 == "maxBatch") :+ ("maxBatch" -> Json.fromInt(15))).toString), (ExitCode.Error, ConfigFault, ""))
    assertEquals(captured("check-config", embedded(dir, (reaching(dir) ++ stating).filterNot(_._1 == "maxBatch") :+ ("maxBatch" -> Json.fromInt(15))).toString), (ExitCode.Error, ConfigFault, ""))
  } }
  test("the configuration refuses exactly the pairs of an operation URL and a manifest URL that the embedding service refuses where it is constructed, with its code: the two are of one origin, which is a scheme, a host and a port, the scheme's own where the URL names none") { directory { dir =>
    val operations = Vector("http://embedding.test/v1/embeddings", "http://embedding.test:8000/v1/embeddings", "https://embedding.test/v1/embeddings", "http://[::1]:8000/v1/embeddings")
    val manifests = Vector("http://embedding.test/manifest", "http://embedding.test:80/manifest", "http://EMBEDDING.test/manifest?of=embeddings", "http://embedding.test:8000/manifest",
      "http://embedding.test:443/manifest", "https://embedding.test/manifest", "https://embedding.test:443/manifest", "https://embedding.test:8000/manifest", "http://other.test/manifest",
      "http://[::1]:8000/manifest", "http://[::1]/manifest", "http://embedding.test/manifest#fragment", "http://user@embedding.test/manifest", "//embedding.test/manifest", "/manifest", "")
    def code(verdict: Either[Throwable, Unit]): Either[String, Unit] = verdict.left.map { case refused: RetrievalError => refused.code; case other => other.toString }
    val verdicts = for (operation <- operations; manifest <- manifests) yield {
      val members = reaching(dir).filterNot(_._1 == "operationUrl") :+ ("operationUrl" -> Json.fromString(operation)) :+ ("manifestUrl" -> Json.fromString(manifest))
      val read = code(scala.util.Try { Config.load(embedded(dir, members)); () }.toEither)
      val transport = EmbeddingTransport(operation, dir.resolve("embedding.credential").toString, 1.second, 65536, 16, 8192, 262144)
      val constructed = code(HttpEmbeddingService.reported(transport, manifest, HttpEmbeddingService.WatchInterval, HttpEmbeddingService.ManifestDeadline, _ => IO.unit, IO.realTimeInstant).use_.attempt.unsafeRunSync())
      assertEquals(read, constructed, s"$operation $manifest")
      read
    }
    // Every refusal is the configuration's, and the pairs of one origin are accepted: three of the first operation
    // (no port, the scheme's port, the host in another case), one of the second, two of the third, one of the fourth.
    assertEquals(verdicts.distinct.toSet, Set[Either[String, Unit]](Right(()), Left("config")))
    assertEquals(verdicts.count(_.isRight), 7)
  } }
  test("a declared identity outside a manifest's bounds is refused where the configuration is read, with the shared code model-identity: a model or a revision beyond 512 characters, a prefix beyond 1024, a character of U+007F to U+009F; at the bounds it loads") { directory { dir =>
    def declaring(member: (String, Json)): Path = embedded(dir, reaching(dir) ++ stating.filterNot(_._1 == member._1) :+ member)
    // A prefix of 1 024 characters is part of every input: the input bound of these blocks leaves it room.
    def roomy(member: (String, Json)): Path = embedded(dir, reaching(dir).filterNot(_._1 == "maxInputBytes") ++ stating.filterNot(_._1 == member._1) :+ member :+ ("maxInputBytes" -> Json.fromInt(16384)))
    Vector("model" -> Json.fromString("m" * 512), "revision" -> Json.fromString("r" * 512)).foreach(member => assertEquals(captured("check-config", declaring(member).toString), (ExitCode.Success, "", ""), member._1))
    Vector("queryPrefix" -> Json.fromString("q" * 1024), "documentPrefix" -> Json.fromString("d" * 1024)).foreach(member => assertEquals(captured("check-config", roomy(member).toString), (ExitCode.Success, "", ""), member._1))
    Vector(declaring("model" -> Json.fromString("m" * 513)), declaring("revision" -> Json.fromString("r" * 513)), roomy("queryPrefix" -> Json.fromString("q" * 1025)),
      roomy("documentPrefix" -> Json.fromString("d" * 1025)), declaring("model" -> Json.fromString("controlled\u007fmodel")), declaring("documentPrefix" -> Json.fromString("doc\u0085: "))).foreach { path =>
      assertEquals(intercept[RetrievalError](Config.load(path)).code, "model-identity")
      Vector("check-config", "migrate", "serve").foreach(command => assertEquals(captured(command, path.toString), (ExitCode.Error, refusedBy("model-identity"), ""), command))
    }
  } }
  test("a server asks a reported identity with the shared production timing: a watch every 30 seconds, a manifest within 10") {
    assertEquals(EmbeddingStart.Timing.production, EmbeddingStart.Timing(HttpEmbeddingService.WatchInterval, HttpEmbeddingService.ManifestDeadline))
    assertEquals(EmbeddingStart.Timing.production, EmbeddingStart.Timing(30.seconds, 10.seconds))
  }
  test("serve on an occupied listen port, or a listen host it cannot resolve, prints the bind stage's line once") { directory { dir => freshDatabase { url =>
    Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) { occupied =>
      val port = occupied.getLocalPort
      val database = TestSupport.databaseConfig
      // The smallest start wait passes a healthy database without a wait line.
      val json = Vector("listenPort" -> Json.fromInt(port), "database/jdbcUrl" -> Json.fromString(url), "database/user" -> Json.fromString(database.user),
        "database/passwordFile" -> Json.fromString(database.passwordFile.toString), "database/limits/startWaitMs" -> Json.fromInt(1000)).foldLeft(valid(dir)) { case (json, (path, value)) => set(json, path, value) }
      assertEquals(child(dir, Vector.empty, "serve", file(dir, json).toString),
        (1, List(s"haystack failure stage=bind code=address-in-use error=BindException message=\"address in use\" port=$port"), ""))
      // A non-bind failure of the listener's acquisition: the name resolves through an empty hosts file only.
      val hosts = dir.resolve("hosts"); Files.writeString(hosts, "")
      assertEquals(child(dir, Vector("-Djdk.net.hosts.file=" + hosts), "serve", file(dir, set(json, "listenHost", Json.fromString("listener.invalid"))).toString),
        (1, List("haystack failure stage=bind code=internal error=UnknownHostException message=\"unexpected failure\""), ""))
    }
  } } }
  test("missing, malformed and duplicate-key config inputs fail closed") { directory { dir =>
    assertEquals(Main.run(List("check-config", dir.resolve("missing.json").toString)).unsafeRunSync(), ExitCode.Error)
    Vector("{", "{\"listenPort\":1,\"listenPort\":2}", "{\"x\":\"\\uD800\"}").zipWithIndex.foreach { case (raw, i) =>
      val path = dir.resolve(s"bad$i.json"); Files.writeString(path, raw)
      assertEquals(Main.run(List("check-config", path.toString)).unsafeRunSync(), ExitCode.Error)
    }
    assertEquals(Main.run(List("unknown-command", "ignored")).unsafeRunSync(), ExitCode.Error)
  } }
}
