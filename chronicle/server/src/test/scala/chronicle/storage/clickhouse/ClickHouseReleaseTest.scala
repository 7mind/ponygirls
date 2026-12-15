package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.{ArchiveDeclaration, Config, ConfigFile, DarkStoreProcess, DomainError, EmbeddingBlock, EmbeddingIdentity, EmbeddingLedger,
  EmbeddingResolution, EmbeddingSpaceDescriptor, IdentityCases, IndexProfileCatalog, Main, NativeStoreSettings, PostgresLifecycle, ProviderStub,
  SessionProjection, TransferCommandBindings, Wire, Fixtures as ChronicleFixtures}
import chronicle.NativeStoreSettings.Placement as NativePlacement
import chronicle.PostgresFrozenTransferArchiveFiles.RootBytes
import chronicle.PostgresTransferPreparation.RootBorrow
import chronicle.TransferCommandBindings.RootLoan
import chronicle.api.{IngestReceipt, IngestRequest, LoginRequest}
import chronicle.plugins.{StoreLaunch, StoreModules}
import chronicle.storage.files.{BoundedBlocks, CandidatePage, DiskByteFixture, FileLayout, ImmutableBytes, ObjectId, Prepared, RootBinding, Sha256, Shard,
  WriterToken, Cursor as DiskCursor}
import chronicle.storage.transfer.*
import chronicle.storage.transfer.Manifest.{Kind as LogicalKind, Wire as _, *}
import chronicle.storage.transfer.Fixtures as SourceFixture
import distage.ModuleDef
import io.circe.Json
import java.io.{BufferedReader, InputStreamReader}
import java.net.InetSocketAddress
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.channels.ServerSocketChannel
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.{ConcurrentLinkedQueue, LinkedBlockingQueue}
import java.util.concurrent.atomic.AtomicBoolean
import ponygirls.clickhouse.{Engines, FaultProxy, RuntimeInventory as Physical}
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestSource}
import ponygirls.runtime.StartFailure.unstage
import ponygirls.storage.Store
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** ClickHouse at the public entry point (`Main.run`, [[ClickHouseRelease]]): a ClickHouse configuration takes the store's own
  * route; what that route does not offer is refused typed before anything is contacted; the shipped executable (a child JVM
  * of `chronicle.Main`) serves each admitted placement, is released by its signal and serves again, reading through its
  * second handle what the first wrote and writing again; an inherited directory serves only; the serving schedule reports
  * and refuses to delete. A refusal is told by its stage and code, never its message. */
final class ClickHouseReleaseTest extends ClickHouseAdmissionLoad with ClickHouseTransferFixtureData {
  import ClickHouseSelectedFixture.{file, filesRoot, settings}
  import IdentityCases.{json, reported, written}

  // Seven cases; the slowest, the ordinary archive served twice in the store and on a disk, completed in 147.6 s at a host
  // load of 20 to 37 (the unit's run) and in 146.3 s at 12 to 25 (the merged tree), on 15 December 2026; two others 122 to
  // 142 s. Three times the largest, rounded up to 15 s (Q604, Q626). Set by the coordinator.
  override val munitTimeout = 450.seconds

  private val database = List("jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits")
  /** The stage and the code of each line a command printed. */
  private def staged(lines: List[String]): List[(String, String)] = lines.map { line =>
    val fields = line.split(' ').toList
    (fields.find(_.startsWith("stage=")).getOrElse(line), fields.find(_.startsWith("code=")).getOrElse(line))
  }
  private def refusedAt(stage: String, code: String): List[(String, String)] = List(s"stage=$stage" -> s"code=$code")
  private def resolved(path: String): Config = {
    val parsed = DarkStoreProcess.read(path)
    parsed.embedding match {
      case EmbeddingBlock.Declared(embedding) => parsed.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None))
      case _: EmbeddingBlock.Reported => fail("the case requires a declared identity")
    }
  }
  private def code(error: Throwable): String = error match {
    case refusal: DomainError => refusal.code
    case ClickHouseCollectionControl.Refused(reason) => reason.code
    case other => other.getClass.getName
  }
  private def timed[A](what: String)(work: => A): A = {
    def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
    val (began, before) = (System.nanoTime(), load)
    try work finally println(f"release: $what ${(System.nanoTime() - began) / 1e9}%.3f s; load $before%.2f -> $load%.2f")
  }
  /** The file at `path` with `change` made to its JSON. */
  private def rewrite(path: String)(change: Json => Json): Unit = Files.writeString(Path.of(path), change(Wire.parse(Files.readString(Path.of(path)))).noSpaces)

  // ---- the shipped executable in a child JVM, and what a client asks of it ----

  private val classpath: String = classOf[Main.type].getClassLoader match {
    case loader: java.net.URLClassLoader => loader.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
    case _ => System.getProperty("java.class.path")
  }
  private val Listening = """chronicle listening address=\S*:(\d+)""".r.unanchored
  /** `chronicle.Main serve CONFIG` in a child JVM; its port once it says that it listens. `close` signals it (SIGTERM), as a
    * service manager stops it, and waits for its end. */
  private final class Served(path: String) extends AutoCloseable {
    private val process = {
      val builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString, "-cp", classpath, "chronicle.Main", "serve", path)
      Vector("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS").foreach(builder.environment().remove)
      builder.redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null"))).start()
    }
    private val reader = new BufferedReader(new InputStreamReader(process.getInputStream, UTF_8))
    val lines = new ConcurrentLinkedQueue[String]()
    val port: Int = {
      var found = Option.empty[Int]
      while (found.isEmpty) {
        val line = reader.readLine()
        if (line == null) { process.waitFor(); fail(s"the server ended (${process.exitValue}) before it listened: ${lines.asScala.mkString(" | ")}") }
        lines.add(line)
        found = line match { case Listening(port) => Some(port.toInt); case _ => None }
      }
      found.get
    }
    private val drain = new Thread(() => Iterator.continually(reader.readLine()).takeWhile(_ != null).foreach(lines.add))
    drain.setDaemon(true); drain.start()
    def close(): Unit = { process.destroy(); process.waitFor(); drain.join() }
  }
  private val client = HttpClient.newHttpClient()
  private def ask(port: Int, method: String, path: String, body: Option[Json], headers: (String, String)*): (Int, String, String) = {
    val builder = HttpRequest.newBuilder(java.net.URI.create(s"http://127.0.0.1:$port$path")).header("Origin", s"http://127.0.0.1:$port")
      .header("Content-Type", "application/json")
    headers.foreach((key, value) => builder.header(key, value))
    val request = builder.method(method, body.fold(HttpRequest.BodyPublishers.noBody())(j => HttpRequest.BodyPublishers.ofString(j.noSpaces))).build()
    val answer = client.send(request, HttpResponse.BodyHandlers.ofString(UTF_8))
    (answer.statusCode, answer.body, answer.headers.firstValue("Set-Cookie").orElse("").takeWhile(_ != ';'))
  }
  private def login(port: Int): String = {
    val (status, body, cookie) = ask(port, "POST", "/api/login", Some(Wire.encode(LoginRequest.codecJson, LoginRequest("a", "synthetic"))))
    assertEquals(status, 200, body)
    assert(cookie.nonEmpty)
    cookie
  }
  /** The session of `cookie`, read and renewed through this handle. */
  private def refreshed(port: Int, cookie: String): Unit = {
    val (status, body, _) = ask(port, "POST", "/api/session/refresh", None, "Cookie" -> cookie)
    assertEquals(status, 200, body)
  }
  private def ingest(port: Int, token: String, request: IngestRequest): IngestReceipt = {
    val (status, body, _) = ask(port, "POST", "/api/ingest", Some(Wire.encode(IngestRequest.codecJson, request)), "Authorization" -> s"Bearer $token")
    assertEquals(status, 200, body)
    Wire.decode(IngestReceipt.codecJson, Wire.parse(body))
  }
  private def raw(port: Int, cookie: String, receipt: IngestReceipt): String = {
    val (status, body, _) = ask(port, "GET", s"/api/raw/${receipt.sessionId}/${receipt.revision}/0", None, "Cookie" -> cookie)
    assertEquals(status, 200, body)
    body
  }
  /** A listen port of its own and the browser origin of it (`Host` is the client's own, with the port), in the file. */
  private def listened(path: String): Unit = {
    val port = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress))(_.getLocalPort)
    rewrite(path)(_.mapObject(_.add("listenPort", Json.fromInt(port)).add("allowedOrigin", Json.fromString(s"http://127.0.0.1:$port"))))
  }
  /** A sign-in (a session written in the store) and its session read back through the same handle. */
  private def signedIn(port: Int): String = { val cookie = login(port); refreshed(port, cookie); cookie }
  /** Through a later handle: the session the earlier one wrote, read back, and a new sign-in written. */
  private def again(port: Int, cookie: String): Unit = { refreshed(port, cookie); login(port) }
  /** A static token of the user `a` with Ingest and Read, its secret in a private file beside the configuration. */
  private def tokened(path: String): String = {
    val secret = java.util.Base64.getEncoder.encodeToString(Array.tabulate[Byte](48)(i => (i * 37 + 11).toByte))
    val tokenFile = Path.of(path).resolveSibling("token")
    Files.writeString(tokenFile, secret)
    Files.setPosixFilePermissions(tokenFile, PosixFilePermissions.fromString("rw-------"))
    rewrite(path)(_.mapObject(_.add("staticTokens", Json.arr(Json.obj("id" -> Json.fromString(UUID.randomUUID().toString), "userId" -> Json.fromString("a"),
      "name" -> Json.fromString("release"), "scopes" -> Json.arr(Json.fromString("Ingest"), Json.fromString("Read")), "tokenFile" -> Json.fromString(tokenFile.toString))))))
    secret
  }

  /** serve, ingest and read; release; serve again: read what the first handle wrote, write again; then the stopped verbs. */
  private def servedTwice(path: String, head: () => Long): Unit = {
    listened(path)
    val token = tokened(path)
    val request = ChronicleFixtures.snapshot()
    val (cookie, receipt) = timed("first serving")(Using.resource(new Served(path)) { first =>
      val cookie = login(first.port)
      val receipt = ingest(first.port, token, request)
      assertEquals(raw(first.port, cookie, receipt), request.files.head.content)
      (cookie, receipt)
    })
    timed("second serving")(Using.resource(new Served(path)) { second =>
      refreshed(second.port, cookie)
      assertEquals(raw(second.port, cookie, receipt), request.files.head.content)
      login(second.port)
    })
    val settled = head()
    val (verified, _, verifyLines) = IdentityCases.command("search-verify", path, "pieces")
    assertEquals((verified, verifyLines), (0, Nil))
    val (reported, out, lines) = IdentityCases.command("collect-store", path)
    assertEquals((reported, staged(lines)), (1, refusedAt("collect-store", "collection-deletion-disabled")))
    assert(out.linesIterator.toList.sizeIs == 1 && out.startsWith("Chronicle physical collection report "), out)
    assertEquals(head(), settled, "a stopped verb wrote")
  }

  test("a ClickHouse configuration takes the store's own route; standby and PostgreSQL's verbs are refused config, a reported identity too, before any contact") {
    // The endpoint the file names: a listener of this case, whose backlog would hold any connection a verb made.
    Using.resource(ServerSocketChannel.open()) { endpoint =>
      endpoint.bind(new InetSocketAddress("127.0.0.1", 0)).configureBlocking(false)
      val port = endpoint.socket.getLocalPort
      ProviderStub.resource.use { stub => IO.blocking {
        val config = stub.configure(ChronicleFixtures.config())
        val section = Json.obj("url" -> Json.fromString(s"http://127.0.0.1:${port}"), "database" -> Json.fromString("archive"), "user" -> Json.fromString("fixture"))
        val search = Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromInt(250))
        def selected(embedding: Json) = json(config, embedding).mapObject(fields => database.foldLeft(fields)(_.remove(_))
          .add("storage", Json.fromString("clickhouse")).add("clickhouse", section).add("search", search))
        val own = List(List("serve"), List("search-fill"), List("search-verify"), List("search-verify", "pieces"), List("search-verify-held"), List("collect-store"))
        val postgres = List("migrate", "reseed-claim-order", "count-embedding-change")
        def answers(path: String, verbs: List[List[String]], expected: List[String] => List[(String, String)]): Unit = verbs.foreach { verb =>
          val (exit, out, lines) = IdentityCases.command((verb.head :: path :: verb.tail)*)
          assertEquals((exit, staged(lines)), (1, expected(verb)), verb)
          assertEquals(out, "", verb)
        }
        // A reported identity is refused at its stage, before the database is waited for (owner's rule, Q660).
        written(selected(reported(config, stub.manifestUrl))) { path =>
          answers(path, own, _ => refusedAt("identity", "config"))
          answers(path, List("serve-standby") :: postgres.map(List(_)), verb => refusedAt(verb.head, "config"))
        }
        written(selected(IdentityCases.declared(config))) { path =>
          answers(path, List("serve-standby") :: postgres.map(List(_)), verb => refusedAt(verb.head, "config"))
          answers(path, List(List("collect-store", "now"), List("search-verify-held", "now")), verb => refusedAt(verb.head, "invalid"))
        }
        // The selector alone: the reader names the missing section; the store's own verbs are no verbs of an unread file.
        written(Json.obj("storage" -> Json.fromString("clickhouse"))) { path =>
          answers(path, List("serve") :: List("serve-standby") :: postgres.map(List(_)), _ => refusedAt("config", "config"))
          List("search-verify-held", "collect-store").foreach { verb =>
            val (exit, out, lines) = IdentityCases.command(verb, path)
            assertEquals((exit, lines), (1, Nil), verb)
            assert(out.nonEmpty, verb)
          }
        }
        assertEquals(stub.manifestCalls.get, 0)
        assert(endpoint.accept() == null, "a verb connected to the selected endpoint")
      }}.unsafeRunSync()
    }
  }

  test("an inherited directory answers store-serving-only to the strict verbs and collection-unavailable to collect-store, before the directory or the database is touched") {
    ClickHouseFixture { fixture => Using.resource(new FaultProxy(fixture.db.endpoint.uri)) { proxy =>
      val config = settings(ChronicleFixtures.config())
      file(config, fixture.db.endpoint.copy(uri = proxy.uri), None) { path =>
        val parsed = DarkStoreProcess.read(path)
        val ordinary = parsed.nativeStore match {
          case Some(found: NativeStoreSettings.ClickHouse) => found
          case other => fail(s"not a ClickHouse file: $other")
        }
        val absent = Path.of(path).getParent.resolve("inherited")
        val pin = RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 1L, 1L)
        val launch = ClickHouseSelectedStore.launch(parsed, ordinary.copy(placement = NativePlacement.Inherited(absent, pin, Bounds.Production)),
          ClickHouseSelectedStore.Schedule.production)
        val trusted = resolved(path)
        val strict = List(StoreLaunch.Command("search-fill", Nil), StoreLaunch.Command("search-verify", Nil),
          StoreLaunch.Command("search-verify", List("pieces")), StoreLaunch.Command("search-verify-held", Nil))
        (strict.map(_ -> "store-serving-only") :+ (StoreLaunch.Command("collect-store", Nil) -> "collection-unavailable")).foreach { (command, expected) =>
          // The command as `Main.strict` runs it: admission, then the observation and the strict continuation.
          val answer = (launch.admit(command) *> launch.waited.use(identity).flatMap { observed =>
            observed.resolve(EmbeddingResolution.declared(trusted, observed.saved)).strict(trusted, command, _ => ()).use(identity)
          }).attempt.unsafeRunSync()
          assertEquals(answer.left.map(code), Left(expected), command)
        }
        assertEquals(proxy.calls, Nil)
        assert(!Files.exists(absent), "the directory was made")
      }
    }}
  }

  test("a completed Store import: before its first serving each stopped verb answers its code; then the shipped executable serves, is released and serves again") {
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new ImportWorld(f, None, resolved(path))
        timed("store import")(world.complete())
        val before = head(f)
        val verbs = List(List("search-fill"), List("search-verify"), List("search-verify", "pieces"))
        verbs.foreach { verb =>
          val (exit, _, lines) = IdentityCases.command((verb.head :: path :: verb.tail)*)
          assertEquals((exit, staged(lines)), (1, refusedAt(verb.head, "config")), verb)
        }
        // The held verification is a verdict, not a refusal: it is not clean, and says so.
        val (held, heldOut, heldLines) = IdentityCases.command("search-verify-held", path)
        assertEquals((held, heldLines), (1, Nil))
        assert(heldOut.linesIterator.contains("search-verify-held clean=false"), heldOut)
        val (exit, out, lines) = IdentityCases.command("collect-store", path)
        assertEquals((exit, out, staged(lines)), (1, "", refusedAt("collect-store", "collection-manifest-binding")))
        assertEquals(head(f), before, "a stopped verb wrote")

        listened(path)
        val cookie = timed("first serving of the import")(Using.resource(new Served(path))(first => signedIn(first.port)))
        (verbs :+ List("search-verify-held")).foreach { verb =>
          val (done, _, lines) = IdentityCases.command((verb.head :: path :: verb.tail)*)
          assertEquals((done, lines), (0, Nil), verb)
        }
        val settled = head(f)
        val (reported, report, refusal) = IdentityCases.command("collect-store", path)
        assertEquals((reported, staged(refusal)), (1, refusedAt("collect-store", "collection-deletion-disabled")))
        assert(report.contains("placement=store imported=true"), report)
        assertEquals(head(f), settled, "the report wrote")
        timed("second serving of the import")(Using.resource(new Served(path))(second => again(second.port, cookie)))
      }
    }
  }

  test("the shipped executable serves an ordinary archive in the store and on a disk, is released by its signal and serves again") {
    ClickHouseFixture { f =>
      val config = settings(ChronicleFixtures.config())
      file(config, f.db.endpoint, None)(path => timed("store placement")(servedTwice(path, () => head(f))))
    }
    ClickHouseFixture { f => filesRoot(f.db) { parent =>
      val root = Files.createDirectory(parent.resolve("raw"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
      val config = settings(ChronicleFixtures.config())
      file(config, f.db.endpoint, Some(root)) { path =>
        timed("disk placement")(servedTwice(path, () => head(f)))
        assert(Using.resource(Files.walk(root))(_.iterator().asScala.exists(Files.isRegularFile(_))), "the upload's bytes are not in the directory")
      }
    }}
  }

  test("the serving schedule reports the inventory on the started store's engine and refuses to delete, each interval, writing nothing") {
    // A short interval through the launcher's own parameter (the timing rule); the production default is asserted here.
    assertEquals(ClickHouseSelectedStore.Schedule.production.interval, ClickHouseCollectionReport.Interval)
    val logged = new LinkedBlockingQueue[String]()
    val schedule = new ClickHouseSelectedStore.Schedule(1.second, line => IO(logged.put(line)))
    val graph = StoreModules.production.overriddenBy(new ModuleDef {
      make[StoreLaunch].from((file: ConfigFile, selected: NativeStoreSettings) => selected match {
        case native: NativeStoreSettings.ClickHouse => ClickHouseSelectedStore.launch(file, native, schedule)
        case _ => fail("not a ClickHouse selection")
      }).tagged(Store.ClickHouse)
    }) ++ new ModuleDef { make[ClickHouseSelectedFixture] }
    ClickHouseFixture { f =>
      val config = settings(ChronicleFixtures.config())
      ClickHouseSelectedFixture.prepare(config, f.db.endpoint)
      file(config, f.db.endpoint, None) { path =>
        DarkStoreProcess.serve[ClickHouseSelectedFixture](path, graph, workersEnabled = false, EmbeddingIdentity.Watch.production, _ => IO.unit).use { _ => IO.blocking {
          val settled = head(f)
          val turns = Vector.fill(4)(logged.take())
          assertEquals(head(f), settled, "a report wrote")
          turns.grouped(2).foreach { turn =>
            assert(turn(0).startsWith("Chronicle physical collection report ") && turn(0).contains("placement=store imported=false"), turn(0))
            assertEquals(staged(List(turn(1))), refusedAt("collect-store", "collection-deletion-disabled"))
          }
        }}.unsafeRunSync()
      }
    }
  }

  test("an archive of the dark builds' layout, ordinary or imported, is refused unchanged by the public entrance with the store's answer for it") {
    def dark(f: ClickHouseFixture): Unit = {
      val engine = f.engine()
      run(engine.write(_.put(LayoutRow.row(ChronicleKinds.DarkLayout))))
      assertEquals(run(engine.read(_.get(ChronicleKinds.Layout.name, ChronicleKinds.LayoutKey))), Some(LayoutRow.row(ChronicleKinds.DarkLayout)))
    }
    def refusedWith(f: ClickHouseFixture, path: String, verbs: List[List[String]], expected: String): Unit = {
      val before = (head(f), f.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name")))
      verbs.foreach { verb =>
        val (exit, _, lines) = IdentityCases.command((verb.head :: path :: verb.tail)*)
        assertEquals((exit, staged(lines).map(_._2)), (1, List(s"code=$expected")), verb)
      }
      assertEquals((head(f), f.db.rows("SELECT name FROM system.tables WHERE database = currentDatabase() ORDER BY name").map(_.text("name"))), before)
    }
    ClickHouseFixture { f =>
      val config = settings(ChronicleFixtures.config())
      ClickHouseSelectedFixture.prepare(config, f.db.endpoint)
      file(config, f.db.endpoint, None) { path =>
        ClickHouseSelectedFixture.serve(path).use(_ => IO.unit).unsafeRunSync()
        dark(f)
        refusedWith(f, path, List(List("serve"), List("search-verify", "pieces"), List("collect-store")),
          ClickHouseSelectedFailures.answer(ClickHouseDeclaredBootstrap.Reason.LayoutNumber).code)
      }
    }
    ClickHouseFixture { f =>
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        new ClickHouseSelectedImportedFixture.Import(f, resolved(path), Bounds.Production, None).complete()
        dark(f)
        // Its stopped report is the inventory's to refuse: its code is the report's, not asserted here.
        refusedWith(f, path, List(List("serve"), List("search-verify", "pieces")),
          ClickHouseSelectedFailures.importedAnswer(ClickHouseImportedStoreStart.Reason.Registry).code)
      }
    }
  }

  // ---- a completed import, in the store or with its uploads in a directory, made as the imported start suites make theirs,
  // with the account directory of its users (the shared account library's rows), so that its users can sign in ----

  private final class ImportWorld(val f: ClickHouseFixture, disk: Option[(DiskByteFixture.Root, RootBinding)], deployed: Config) {
    private val placement: Placement = disk.fold[Placement](Placement.Store)((_, root) => Placement.Files(root))
    private val catalogue = IndexProfileCatalog.current(deployed)
    private val declared = ArchiveDeclaration.of(deployed, catalogue)
    private val manifest = EmbeddingManifest(EmbeddingSpaceDescriptor.from(deployed.embedding), None)
    private val adopted = AdoptedManifest(manifest, ManifestSource.Declared, SourceFixture.now)
    val trusted: TransferCommandBindings.Authority = TransferCommandBindings.authority(deployed, adopted, placement)
    private val expected = trusted.bindings
    private val owned = catalogue.preferred
    private val space: Record.Space = Record.Space(owned.embedding.id, owned.embedding.dimensions, Value.SemanticJson(owned.embedding.json))
    private val first = declared.users.head.id
    private val members = declared.users.take(2).map(_.id)
    private val records: Vector[Record] = declared.users.toVector.map(u => Record.User(u.id, u.login, u.enabled, u.credential)) ++
      Vector[Record](Record.Group(group, first, "friends")) ++ members.map(Record.Member(group, _)) ++ Vector[Record](Record.Epochs(53L, 28L), space,
        Record.Profile(owned.profile, space.id, owned.policy.toString, Value.SemanticJson(owned.descriptor)),
        Record.Adoption(EmbeddingLedger.namespace, 1L, manifest.id, Value.Opaque(utf8(manifest.json.noSpaces)), false, SourceFixture.now)) ++
      declared.users.map(u => Record.OwnerTarget(u.id, owned.profile, 7L)) ++
      Vector(SessionProjection.headsNamespace, SessionProjection.piecesNamespace).flatMap(ns =>
        Record.AdmissionAccount(ns, first) +: members.toVector.map(user => Record.AdmissionMember(ns, user, group.toString))) ++
      accounts
    /** The account library's rows of the declared users, as a source's export gives them. */
    private def accounts: Vector[Record] = {
      import ponygirls.auth.{AccountOrigin, AccountUser, DeclaredDirectory, MemoryAccountStorage}
      val people = declared.users.toVector.map(u => AccountUser(u.id, "human", u.login, Some(u.login), Some(u.credential), u.enabled, AccountOrigin.Declarative))
      val stored = new MemoryAccountStorage(SourceFixture.clock)
      run(stored.transaction(_.installDeclared(DeclaredDirectory(people, declared.users.filter(_.admin).map(_.id).toSet), people)))
      SourceFixture.accountRows(stored).map(Record.Account(_))
    }
    private val bounds = Bounds.Production
    private val target = TargetId(new Physical(f.db.direct, f.db.name, Engines.Units).identity(), f.db.name, Backend.ClickHouse)
    private object source extends ExportView {
      private val freeze = FreezeId(UUID.randomUUID())
      val frozen = Frozen(FreezeRequest(freeze, target, placement), Header(PostgresLifecycle.searchFillSchema._2,
        archive, freeze.value, SourceFixture.now, placement, expected.deployment, expected.accountKeyIdentity, expected.adoption, expected.policy))
      val witness = ExportWitness.Source(frozen)
      private val issuer = UUID.randomUUID()
      def requireUnchanged: IO[Unit] = IO.unit
      def validateClosure: IO[Unit] = IO.unit
      def fileWindow(file: FileId, offset: Long, length: Int): IO[Bytes] = IO.raiseError(TransferFailure(Refusal.InvalidBytes))
      def page(kind: LogicalKind, after: Option[Cursor]): IO[Page] = IO {
        val available = records.filter(_.kind == kind)
        def cursor(position: CursorPosition): Cursor = Cursor(kind, witness.snapshot, position)
        if (kind.accountKind.nonEmpty) {
          val from = after.map(_.position match {
            case CursorPosition.Account(id, bytes) if id == issuer => new String(bytes.toArray, UTF_8).toInt
            case _ => throw TransferFailure(Refusal.InvalidCursor, Some(kind))
          })
          def at(index: Int): Cursor = cursor(CursorPosition.Account(issuer, utf8(index.toString)))
          from match {
            case None if available.nonEmpty => Page(Vector.empty, Some(at(0)))
            case _ =>
              val start = from.getOrElse(0)
              val page = available.slice(start, start + bounds.records)
              Page(page, Option.when(start + page.size < available.size)(at(start + page.size)))
          }
        } else {
          val last = after.map(_.position.asInstanceOf[CursorPosition.Keyset].last)
          val found = available.sortBy(key)(using keyOrder).filter(r => last.forall(k => keyOrder.lt(k, key(r))))
          val selected = found.take(bounds.records)
          Page(selected, Option.when(selected.size < found.size)(cursor(CursorPosition.Keyset(key(selected.last)))))
        }
      }
      lazy val sealedManifest: SealedManifest = run(ExportView.scan(this, bounds))
      def reservation: Reservation = Reservation(frozen, sealedManifest.root)
    }
    /** The directory lent to the importer for one callback, read-only: a write is a failure of the case. */
    private final class Loan(dir: DiskByteFixture.Root, root: RootBinding) extends RootLoan {
      def borrowing[A](use: (RootBorrow, PostgresTransferRoot.RootInventory) => IO[A]): IO[A] = IO.defer {
        Resource.fromAutoCloseable(IO.blocking(dir.open(root))).use { disk =>
          val live = new AtomicBoolean(true)
          def written(): Nothing = throw new AssertionError("the importer wrote the directory")
          def check(): Unit = if (!live.get()) throw TransferFailure(Refusal.RootAuthority)
          val bytes = new ImmutableBytes {
            def read(id: ObjectId, offset: Long, count: Int): Array[Byte] = { check(); disk.read(id, offset, count) }
            def withStaging[B](token: WriterToken)(body: => B): B = written()
            def tryReclaim[B](shard: Shard)(body: => B): Option[B] = written()
            def put(token: WriterToken, blocks: BoundedBlocks): Prepared = written()
            def erase(id: ObjectId): Unit = written()
            def candidates(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = written()
          }
          val listed = new PostgresTransferRoot.RootInventory {
            def shards(): Vector[Shard] = { check(); Vector.empty }
            def page(shard: Shard, after: Option[DiskCursor], limit: Int): CandidatePage = { check(); disk.candidates(shard, after, limit) }
          }
          use(RootBorrow(RootBytes(root, bytes), IO(check())), listed).guarantee(IO(live.set(false)))
        }
      }
      def reading[A](bounds: Bounds)(use: ExportView => IO[A]): IO[A] = IO.defer(use(source))
    }
    /** The whole import under the transfer command's bounds: reserve, copy, fill, read back, verify, retire, (hand off,) complete. */
    def complete(): Unit = {
      val settings = settingsOf(f)
      val importer = disk.fold(ClickHouseTransfer.resource(settings, trusted.declaration, Placement.Store, expected.accountKeyIdentity, expected.adoption,
        expected.policy, bounds, trusted.defaultIndexing.enabled))((dir, root) => ClickHouseTransfer.filesResource(settings, trusted.declaration, root,
        expected.accountKeyIdentity, expected.adoption, expected.policy, bounds, trusted.defaultIndexing.enabled, new Loan(dir, root)))
      run(importer.use(t => IO.blocking {
        run(t.reserve(run(t.preflight(source.reservation, source.sealedManifest, source))))
        var at = run(t.journal(source.reservation))
        while (at.phase.isInstanceOf[Phase.Copy]) at = at.phase match {
          case Phase.Copy(kind, after) => run(t.commit(ImportUnit.prepare(source.reservation, at, run(source.page(kind, after)), bounds))).next
          case _ => at
        }
        while (at.phase != Phase.Ready) at = run(t.fill(source.reservation, at, bounds)).next
        val verified = run(t.verifyAt(source.reservation, run(t.exporting(bounds)(view => ReadbackWitness.scan(source.sealedManifest, view, bounds)))))
        val retired = retire(verified)
        disk.foreach((dir, root) => dir.publishHandoff(root, Sha256(RootAuthority.handoffDigest(root, retired).hex)))
        run(t.complete(verified, retired, disk.map((_, root) => RootAuthority.handoff(root, retired))))
      }))
    }
  }
  private def settingsOf(f: ClickHouseFixture) = ponygirls.clickhouse.EngineConfig.production(f.db.endpoint)

  test("a completed import whose uploads lie in an inherited directory is selected by its member and served by the shipped executable twice; its stopped verbs are refused") {
    ClickHouseFixture { f => DiskByteFixture.unbound { dir =>
      val root = dir.reserve(archive)
      dir.adopt(root)
      val config = settings(ClickHouseSelectedImportedFixture.configuration())
      file(config, f.db.endpoint, None) { path =>
        val world = new ImportWorld(f, Some(dir -> root), resolved(path))
        timed("files import")(world.complete())
        val pin = Json.obj("version" -> Json.fromInt(root.version), "archive" -> Json.fromString(root.archive.toString),
          "nonce" -> Json.fromString(root.nonce.toString), "device" -> Json.fromLong(root.device), "inode" -> Json.fromLong(root.inode))
        rewrite(path)(_.mapObject(_.add("inherited", Json.obj("directory" -> Json.fromString(dir.path.toString), "pin" -> pin))))
        listened(path)
        val cookie = timed("first serving of the inherited directory")(Using.resource(new Served(path))(first => signedIn(first.port)))
        val settled = head(f)
        List(List("search-fill"), List("search-verify"), List("search-verify", "pieces"), List("search-verify-held")).foreach { verb =>
          val (exit, _, lines) = IdentityCases.command((verb.head :: path :: verb.tail)*)
          assertEquals((exit, staged(lines)), (1, refusedAt(verb.head, "store-serving-only")), verb)
        }
        val (exit, out, lines) = IdentityCases.command("collect-store", path)
        assertEquals((exit, out, staged(lines)), (1, "", refusedAt("collect-store", "collection-unavailable")))
        assertEquals(head(f), settled, "a refused verb wrote")
        timed("second serving of the inherited directory")(Using.resource(new Served(path))(second => again(second.port, cookie)))
        // Another pin: the directory is not this one's, and nothing serves.
        rewrite(path)(json => json.mapObject(_.add("inherited", Json.obj("directory" -> Json.fromString(dir.path.toString),
          "pin" -> pin.mapObject(_.add("nonce", Json.fromString(UUID.randomUUID().toString)))))))
        val untouched = head(f)
        val (refused, _, why) = IdentityCases.command("serve", path)
        assertEquals((refused, staged(why).map(_._2)), (1, List("code=store-import-declaration")))
        assertEquals(head(f), untouched, "a refused serving wrote")
      }
    }}
  }
}
