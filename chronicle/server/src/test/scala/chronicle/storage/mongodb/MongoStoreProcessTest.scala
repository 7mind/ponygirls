package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import chronicle.plugins.StoreLaunch.Command
import chronicle.storage.files.{ByteFailure, DiskImmutableBytes}
import io.circe.Json
import java.lang.management.ManagementFactory
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse, WebSocket}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.time.Duration
import java.util.{Base64, UUID}
import java.util.concurrent.{CompletableFuture, CompletionStage, LinkedBlockingQueue, TimeUnit}
import ponygirls.mongodb.Doc
import ponygirls.retrieval.ManifestSource
import ponygirls.retrieval.mongodb.{MongoManifestLedger, MongoRetrieval}
import ponygirls.runtime.StartFailure.unstage
import scala.util.Using

final class MongoStoreProcessTest extends munit.FunSuite {
  import MongoSelectedFixture.*

  private val verify = Command("search-verify", List("pieces"))
  private val requestBound = Duration.ofSeconds(10)

  private def timed(name: String)(run: MongoFixture => Unit): Unit = {
    val host = ManagementFactory.getOperatingSystemMXBean
    val load = host.getSystemLoadAverage
    val start = System.nanoTime()
    try MongoFixture(run) finally
      println(f"MongoDB selected store $name: ${(System.nanoTime() - start) / 1e9}%.3f s; load $load%.2f -> ${host.getSystemLoadAverage}%.2f (1 min)")
  }

  private def refused[A](work: IO[A], stage: String, code: String): Unit = {
    val (at, _, error) = unstage(intercept[Throwable](work.unsafeRunSync()))
    assertEquals(at, stage)
    assertEquals(error.asInstanceOf[DomainError].code, code)
  }

  private def image(f: MongoFixture) = {
    ponygirls.mongodb.MongoInventory.read(f.db.endpoint, ponygirls.mongodb.ServerSuite.Limits).generation ->
      f.collections.iterator.filterNot(_ == "system.profile").map(name => name -> (f.db.rows(name), f.indexes(name))).toMap
  }

  private final class Client(http: HttpClient, config: Config) {
    def request(path: String, body: Option[Json], headers: (String, String)*): HttpResponse[Array[Byte]] = {
      val next = HttpRequest.newBuilder(URI.create(config.allowedOrigin + path)).timeout(requestBound).header("Origin", config.allowedOrigin)
      headers.foreach((name, value) => next.header(name, value))
      body.foreach(json => next.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(json.noSpaces)))
      http.send(next.build(), HttpResponse.BodyHandlers.ofByteArray())
    }
    def postEmpty(path: String, bearer: (String, String)): HttpResponse[Array[Byte]] = {
      val next = HttpRequest.newBuilder(URI.create(config.allowedOrigin + path)).timeout(requestBound)
        .header(bearer._1, bearer._2).POST(HttpRequest.BodyPublishers.noBody()).build()
      http.send(next, HttpResponse.BodyHandlers.ofByteArray())
    }
    def text(response: HttpResponse[Array[Byte]]): String = new String(response.body(), UTF_8)
    def ok(response: HttpResponse[Array[Byte]]): Json = {
      assertEquals(response.statusCode(), 200, text(response))
      Wire.parse(text(response))
    }
    def login(user: String): String = {
      val response = request("/api/login", Some(Wire.encode(LoginRequest.codecJson, LoginRequest(user, "synthetic"))))
      ok(response)
      response.headers().firstValue("Set-Cookie").orElseThrow().takeWhile(_ != ';')
    }
    def browser[A](cookie: String)(use: (Operation => Result) => A): A = {
      val inbox = new LinkedBlockingQueue[String]()
      val listener = new WebSocket.Listener {
        private val buffer = new java.lang.StringBuilder()
        override def onOpen(socket: WebSocket): Unit = socket.request(1)
        override def onText(socket: WebSocket, text: CharSequence, last: Boolean): CompletionStage[?] = {
          buffer.append(text)
          if (last) { inbox.add(buffer.toString); buffer.setLength(0) }
          socket.request(1)
          CompletableFuture.completedFuture(null)
        }
      }
      val socket = http.newWebSocketBuilder().header("Origin", config.allowedOrigin).header("Cookie", cookie)
        .buildAsync(URI.create(config.allowedOrigin.replace("http:", "ws:") + "/api/ws"), listener)
        .get(requestBound.toSeconds, TimeUnit.SECONDS)
      def exchange(operation: Operation): Result = {
        val id = UUID.randomUUID()
        socket.sendText(Wire.encode(ClientEnvelope.codecJson, ClientEnvelope(id, operation)).noSpaces, true)
          .get(requestBound.toSeconds, TimeUnit.SECONDS)
        val answer = inbox.poll(requestBound.toSeconds, TimeUnit.SECONDS)
        assert(answer != null, s"no browser reply for ${operation.getClass.getSimpleName}")
        Wire.decode(ServerEnvelope.codecJson, Wire.parse(answer)).result
      }
      try {
        assert(exchange(Operation.Hello(List(Wire.versions.current))).isInstanceOf[Result.Hello])
        use(exchange)
      } finally socket.abort()
    }
    def token(cookie: String): String = browser(cookie) { exchange =>
      exchange(Operation.MintToken("fixture", List(Scope.Ingest, Scope.Read))) match {
        case Result.Token(value) => value.secret.get
        case other => fail(s"mint failed: ${other.getClass.getSimpleName}")
      }
    }
    def raw(cookie: String, receipt: IngestReceipt, expected: RawFile): Unit = {
      val base = s"/api/raw/${receipt.sessionId}/${receipt.revision}"
      val manifest = Wire.decode(RawManifest.codecJson, ok(request(base, None, "Cookie" -> cookie)))
      val file = manifest.files.find(_.path == expected.path).get
      assertEquals(file.sha256, expected.sha256)
      val downloaded = request(s"$base/${file.index}", None, "Cookie" -> cookie)
      assertEquals(downloaded.statusCode(), 200)
      assertEquals(downloaded.body().toVector, expected.content.getBytes(UTF_8).toVector)
    }
  }

  // Close the browser's connections before releasing its listener so shutdown does not have to drain idle sockets.
  private def browserClient[A](config: Config)(use: Client => A): IO[A] = IO.blocking {
    Using.resource(HttpClient.newHttpClient())(http => use(new Client(http, config)))
  }

  test("the disk process joins ingest, worker publication, MCP, Archive and raw bytes across listener release and restart") {
    timed("disk listener and restart") { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val root = disk(dir, "data")
      val path = file(dir.resolve("disk.json"), f, c, Some(root))
      val offered = Fixtures.snapshot()
      val (cookie, receipt, closed) = serve(path).use { running => browserClient(c) { client =>
        val cookie = client.login("a")
        val token = client.token(cookie)
        val receipt = Wire.decode(IngestReceipt.codecJson, client.ok(client.request("/api/ingest",
          Some(Wire.encode(IngestRequest.codecJson, offered)), "Authorization" -> s"Bearer $token")))
        val worker = running.root.worker.archive
        val claim = worker.claim(worker.knownProfiles, ClaimScope.Owner("a"), 300).get
        assertEquals(claim.sessionId, receipt.sessionId)
        val pieces = Fragments.split(offered.messages).map(part => IndexedChunk(part.copy(sessionId = claim.sessionId), List(1.0, 0.0, 0.0)))
        assert(worker.publish(claim, pieces))
        val ask = Json.obj("jsonrpc" -> Json.fromString("2.0"), "id" -> Json.fromInt(1), "method" -> Json.fromString("tools/call"),
          "params" -> Json.obj("name" -> Json.fromString("search_sessions"), "arguments" -> Json.obj("query" -> Json.fromString("synthetic"), "mode" -> Json.fromString("lexical"))))
        val result = client.ok(client.request("/mcp", Some(ask), "Authorization" -> s"Bearer $token", "Accept" -> "application/json, text/event-stream"))
        val tool = result.hcursor.downField("result")
        assertEquals(tool.get[Boolean]("isError").toOption, Some(false))
        val payload = Wire.parse(tool.downField("content").downArray.get[String]("text").toOption.get)
        assert(payload.noSpaces.contains(receipt.sessionId.toString), payload.noSpaces)
        client.raw(cookie, receipt, offered.files.head)
        (cookie, receipt, running.root)
      }}.unsafeRunSync()
      val failure = intercept[Throwable](closed.reads.session("a", receipt.sessionId))
      assertEquals(StorageFailure.classOf(failure), Some(StorageFailureClass.Closed))
      assert(f.db.rows(RawStrides.collection.name).isEmpty)
      assert(f.db.rows(MongoExtentRows.Objects.name).nonEmpty)
      val binding = f.store().read(MongoFilePlacement.binding).get
      Using.resource(DiskImmutableBytes.openExclusive(root, binding))(_ => ())
      val before = image(f)
      val original = Files.move(root, dir.resolve("original"))
      disk(dir, "data")
      assert(unstage(intercept[Throwable](serve(path).use(_ => IO(fail("replacement root served"))).unsafeRunSync()))._3.isInstanceOf[ByteFailure.Binding])
      Files.delete(root)
      Files.move(original, root)
      val native = file(dir.resolve("native.json"), f, c, None)
      refused(serve(native).use(_ => IO(fail("wrong placement served"))), "migrate", "file-placement")
      assertEquals(image(f), before)
      serve(path).use { _ => browserClient(c) { client =>
        val query = ArchiveQuery("", ArchiveSort.Title, SortDirection.Asc, None, 10, false)
        val ownerRows = client.browser(cookie)(_(Operation.Archive(query))).asInstanceOf[Result.Archive].result.rows
        assertEquals(ownerRows.map(row => row.head.id -> row.head.metadata), List(receipt.sessionId -> offered.metadata))
        client.raw(cookie, receipt, offered.files.head)
        val outsider = client.login("b")
        val otherRows = client.browser(outsider)(_(Operation.Archive(query))).asInstanceOf[Result.Archive].result.rows
        assert(!otherRows.exists(_.head.id == receipt.sessionId))
        assertEquals(client.request(s"/api/raw/${receipt.sessionId}", None, "Cookie" -> outsider).statusCode(), 404)
      }}.unsafeRunSync()
    }}
  }

  test("native staged uploads leave the source and retained browser credential readable after restart") {
    timed("native upload and restart") { f => directory { dir =>
      import UploadFixtures.*
      val c = config()
      prepare(f, c)
      val path = file(dir.resolve("native.json"), f, c, None)
      val content = header(3) ++ pi("u1", "s", "user", "native bytes λ", 1)
      val (cookie, receipt) = serve(path).use { _ => browserClient(c) { client =>
        val cookie = client.login("a")
        val bearer = "Authorization" -> s"Bearer ${client.token(cookie)}"
        val base = "/api/ingest/uploads"
        val offered = declaration(source(), 0, content, None)
        val opened = Wire.decode(UploadState.codecJson, client.ok(client.request(base, Some(Wire.encode(UploadOpen.codecJson, offered)), bearer)))
        client.ok(client.request(s"$base/${opened.uploadId}/parts", Some(Wire.encode(UploadPart.codecJson, part(0, content))), bearer))
        cookie -> Wire.decode(IngestReceipt.codecJson, client.ok(client.postEmpty(s"$base/${opened.uploadId}/commit", bearer)))
      }}.unsafeRunSync()
      assert(f.db.rows(RawStrides.collection.name).nonEmpty)
      serve(path).use { _ => browserClient(c) { client =>
        client.raw(cookie, receipt, RawFile("session.jsonl", content.base.digest, content.raw))
      }}.unsafeRunSync()
    }}
  }

  test("the shipped verbs MongoDB does not offer make no archive calls and the test entrance declares an archive on a fresh database") {
    timed("declared first start and shipped refusals") { f => directory { dir =>
      val c = config()
      val path = file(dir.resolve("same.json"), f, c, None)
      // The owned entrance first: the statement log below makes collections of its own, which are not a fresh database.
      serve(path).use(_ => IO.unit).unsafeRunSync()
      assertEquals(MongoDeclaredBootstrap.observe(f.db.endpoint, ponygirls.mongodb.ServerSuite.Limits).unsafeRunSync(), MongoDeclaredBootstrap.Standing.Joined)
      Using.resource(new StatementLog(f)) { log =>
        val operations = log.during {
          // `serve` serves since MongoDB's release (MongoReleaseTest); a standby and a migration are refused by their own verb.
          List("serve-standby", "migrate").foreach { entrance =>
            val (exit, _, lines) = IdentityCases.command(entrance, path)
            assertEquals(exit, 1)
            assertEquals(lines.map(_.split(' ').slice(2, 5).toList), List(List(s"stage=$entrance", "code=config", "error=DomainError")))
          }
        }
        assertEquals(operations, Vector.empty[Statement])
      }
    }}
  }

  test("strict verification reads an installed archive and refuses a missing rule without repair") {
    timed("strict verification") { f => directory { dir =>
      val c = config()
      val path = file(dir.resolve("verify.json"), f, c, None)
      // The fill reopens strictly like the verifications: an unprepared archive is refused, unwritten, for its preparation.
      val unprepared = image(f)
      refused(command(path, Command("search-fill", Nil), _ => fail("reported fill")), "search-fill", "migration-required")
      assertEquals(image(f), unprepared)
      refused(command(path, Command(verify.name, List("unknown")), _ => fail("reported verify")), verify.name, "invalid")
      prepare(f, c)
      val session = serve(path).use { running => IO.blocking {
        import PiecesPreparationContract.{Owner, request, rows}
        val a = running.root.worker.archive
        val receipt = a.ingest(Owner, request(1, None, 0))
        val claim = a.claim(a.knownProfiles, ClaimScope.Owner(Owner), 300).get
        assert(a.publishProblems(claim, rows(claim, 1, List(1.0, 0.0, 0.0))))
        receipt.sessionId
      }}.unsafeRunSync()
      def verifyHeld(): (Boolean, Vector[String]) = {
        val output = Vector.newBuilder[String]
        val clean = command(path, Command("search-verify-held", Nil), line => { output += line; () }).unsafeRunSync()
        clean -> output.result()
      }
      val before = image(f)
      assert(command(path, verify, _ => ()).unsafeRunSync())
      val (good, findings) = verifyHeld()
      assertEquals(image(f), before)

      val heads = MongoRetrieval.Staged
      val namespace = Base64.getUrlEncoder.withoutPadding().encodeToString(SessionProjection.piecesNamespace.getBytes(UTF_8))
      val prefix = s"h/$namespace/"
      val head = f.db.rows(heads).find(_.getString("_id").getValue.startsWith(prefix)).get
      val privateText = "zz-private-canary"
      val secondLine = "search-verify-held final clean=true"
      val untrusted = s"!$privateText\n$secondLine"
      val damage = head.clone().append("source", Doc.text(untrusted))
      val store = f.store()
      store.write(unit => unit.in(heads).put(damage))
      assert(f.db.rows(heads).contains(damage))
      val corrupt = image(f)
      val (clean, output) = verifyHeld()
      val rendered = MongoSelectedStore.render(HeldSearchVerify.Finding(
        HeldSearchVerify.Address.Publication(untrusted, None, None), HeldSearchVerify.Result.Orphan))
      val lines = output :+ rendered
      val leaked = lines.exists(line => line.contains(privateText) || line.contains(secondLine))
      assert(!leaked, s"stored address text escaped into the report: $lines")
      assertEquals(lines.flatMap(_.linesIterator).size, lines.size, s"a finding must not add another line: $lines")
      assert(lines.forall(_.matches("search-verify-held [A-Z][A-Za-z]*.*")), s"every line is one typed finding: $lines")
      assert(!clean)
      assert(output.exists(line => line.contains("Unproved(step=ManifestSeek") && line.contains("reason=Incomplete")), output.toString)
      assert(good, findings.toString)
      assert(findings.exists(_.contains(session.toString)))
      assertEquals(image(f), corrupt)
      store.write(unit => unit.in(heads).put(head))

      val rule = f.db.rows(MongoRetrieval.Layouts).find(_.containsKey("retrievalLayout")).get.getString("_id").getValue
      f.store().write { unit =>
        unit.admit(1L, 1L)
        assert(unit.in(MongoRetrieval.Layouts).delete(rule))
      }
      val damaged = image(f)
      refused(command(path, verify, _ => ()), verify.name, "migration-required")
      assertEquals(image(f), damaged)
    }}
  }

  test("returning the ledger to its original manifest cannot start a process on an older occurrence") {
    timed("stale occurrence refusal") { f => directory { dir =>
      val c = config()
      prepare(f, c)
      val path = file(dir.resolve("stale.json"), f, c, None)
      serve(path).use(_ => IO.unit).unsafeRunSync()
      val ledger = new MongoManifestLedger(EmbeddingLedger.namespace)
      val store = f.store()
      val original = store.read(ledger.current).get.manifest
      val other = IdentityCases.revised(c, "intervening")
      var moved = Option.empty[() => Unit]
      val advance = IO.blocking {
        store.write(unit => ledger.on(unit).adopt(IdentityCases.manifest(other), ManifestSource.Declared, unit.now))
        store.write(unit => ledger.on(unit).adopt(original, ManifestSource.Declared, unit.now))
        val expected = image(f)
        moved = Some(() => assertEquals(image(f), expected))
      }
      refused(serve(path, _ => advance).use(_ => IO(fail("stale observation reached listener"))), "migrate", "conflict")
      moved.get.apply()
    }}
  }
}
