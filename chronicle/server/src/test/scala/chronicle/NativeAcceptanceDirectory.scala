package chronicle

import chronicle.NativeAcceptanceProcess.{Entrance, Identity, Owned}
import chronicle.api.{ClientEnvelope, IngestReceipt, IngestRequest, LoginRequest, Operation, RawManifest, Result, Scope, ServerEnvelope}
import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse, WebSocket}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, LinkOption, NoSuchFileException, Path}
import java.util.UUID
import java.util.concurrent.{CompletableFuture, CompletionStage, LinkedBlockingQueue, TimeUnit}
import scala.concurrent.duration.FiniteDuration
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

/** The directory placement served by Chronicle's shipped entrance, the scenario of MongoDirectoryServingTest and
  * ClickHouseDirectoryServingTest: the packaged executable in the native check (the owner's decision Q674), a child JVM of
  * `chronicle.Main` in the stores' lanes ([[NativeAcceptanceProcess]]). Everything is observed from outside the process:
  * its HTTP and WebSocket interfaces as a browser and a token holder use them, the directory by no-follow reads, the
  * process by its handle and `/proc`. No maintenance method of the product is called: the purged upload's file goes by
  * the serving process's own schedule (EpochMaintenance, every 60 seconds), and the case waits for that observable within
  * its own bound. */
object NativeAcceptanceDirectory extends munit.Assertions {
  private val User = "a"
  private val Password = "synthetic"
  private val NoFollow = LinkOption.NOFOLLOW_LINKS

  /** A request of one file whose bytes no other request of the run has. */
  private def distinct(label: String): IngestRequest = {
    val base = Fixtures.snapshot()
    val text = s"native acceptance $label ${UUID.randomUUID()}"
    val raw = base.files.head.content.replace("synthetic PostgreSQL archive", text)
    assert(raw != base.files.head.content, "the request's bytes are not its own")
    base.copy(digest = Wire.hash(raw), messages = base.messages.map(_.copy(text = text)), files = List(base.files.head.copy(sha256 = Wire.hash(raw), content = raw)))
  }

  private final case class Facts(identity: Identity, uid: Int, mode: Int, links: Int, regular: Boolean, directory: Boolean)
  /** The facts of `path` itself, a link not followed; None where nothing is there. */
  private def facts(path: Path): Option[Facts] = try {
    val unix = Files.readAttributes(path, "unix:dev,ino,uid,mode,nlink,isRegularFile,isDirectory", NoFollow)
    def number(name: String): Long = unix.get(name).asInstanceOf[Number].longValue
    Some(Facts(Identity(number("dev"), number("ino")), number("uid").toInt, number("mode").toInt & 0x0fff, number("nlink").toInt,
      unix.get("isRegularFile") == true, unix.get("isDirectory") == true))
  } catch { case _: NoSuchFileException => None }
  /** The regular files under `root`, walked without following a link; an entry that goes between its listing and its read
    * is not there. */
  private def regular(root: Path): Map[Path, Identity] = {
    def visit(dir: Path): Vector[(Path, Identity)] = {
      val names = try Using.resource(Files.newDirectoryStream(dir))(_.iterator().asScala.toVector) catch { case _: NoSuchFileException => Vector.empty }
      names.flatMap(path => facts(path) match {
        case Some(f) if f.directory => visit(path)
        case Some(f) if f.regular => Vector(path -> f.identity)
        case _ => Vector.empty
      })
    }
    visit(root).toMap
  }
  private def bytes(path: Path): Option[Vector[Byte]] = try Some(Files.readAllBytes(path).toVector) catch { case _: NoSuchFileException => None }
  private def content(request: IngestRequest): Vector[Byte] = request.files.head.content.getBytes(UTF_8).toVector

  /** The one regular file that the upload of `request` added under `root`, told by its bytes: one link, the server's user,
    * mode 0600, every directory from `root` down to it a directory of the server's user with mode 0700. */
  private def placed(root: Path, before: Map[Path, Identity], request: IngestRequest, uid: Int): (Path, Identity) = {
    val added = regular(root).filter((path, id) => !before.get(path).contains(id))
    val found = added.filter((path, _) => bytes(path).contains(content(request)))
    assertEquals(found.size, 1, s"the upload's bytes are in ${found.size} new regular files under $root; new: ${added.keys.mkString(", ")}")
    val (path, id) = found.head
    val f = facts(path).getOrElse(fail(s"$path went while it was read"))
    assertEquals((f.links, f.uid, f.mode), (1, uid, 0x180), s"$path: links, owner and mode (0600) of the upload's file")
    Iterator.iterate(path.getParent)(_.getParent).takeWhile(_.startsWith(root)).foreach { dir =>
      val d = facts(dir).getOrElse(fail(s"$dir went while it was read"))
      assertEquals((d.directory, d.uid, d.mode), (true, uid, 0x1c0), s"$dir: kind, owner and mode (0700) of a directory above the upload's file")
    }
    println(s"native acceptance: the upload's file is $path (device ${id.device}, inode ${id.inode}), owner $uid, mode 0600")
    path -> id
  }

  /** A browser and a token holder of one serving. Its connections are closed before the serving is released. */
  private final class Client(server: Owned, bound: FiniteDuration) extends AutoCloseable {
    private val base = s"http://127.0.0.1:${server.port}"
    private val http = HttpClient.newHttpClient()
    private def limit = java.time.Duration.ofNanos(bound.toNanos)
    def close(): Unit = http.close()
    private final case class Answer(status: Int, body: Array[Byte], cookie: String) { def text: String = new String(body, UTF_8) }
    private def send(path: String)(edit: HttpRequest.Builder => HttpRequest.Builder): Answer = {
      val answer = http.send(edit(HttpRequest.newBuilder(URI.create(base + path)).timeout(limit).header("Origin", base)).build(), HttpResponse.BodyHandlers.ofByteArray())
      Answer(answer.statusCode, answer.body, answer.headers.firstValue("Set-Cookie").orElse("").takeWhile(_ != ';'))
    }
    private def post(path: String, body: Option[Json], headers: (String, String)*): Answer = send(path)(builder =>
      headers.foldLeft(builder.header("Content-Type", "application/json").POST(body.fold(HttpRequest.BodyPublishers.noBody())(j => HttpRequest.BodyPublishers.ofString(j.noSpaces))))((b, h) => b.header(h._1, h._2)))
    private def get(path: String, cookie: String): Answer = send(path)(_.header("Cookie", cookie).GET())
    private def ok(answer: Answer, what: String): Answer = {
      assertEquals(answer.status, 200, s"$what: ${answer.text.take(300)} | the server's last lines: ${server.output}")
      answer
    }
    /** A new session of the user: its cookie. */
    def login(): String = {
      val cookie = ok(post("/api/login", Some(Wire.encode(LoginRequest.codecJson, LoginRequest(User, Password)))), "sign-in").cookie
      assert(cookie.nonEmpty, "the sign-in set no cookie")
      cookie
    }
    /** The session of `cookie`, read and renewed through this serving. */
    def refresh(cookie: String): Unit = { ok(post("/api/session/refresh", None, "Cookie" -> cookie), "session refresh"); () }
    def ingest(secret: String, request: IngestRequest): IngestReceipt = Wire.decode(IngestReceipt.codecJson,
      Wire.parse(ok(post("/api/ingest", Some(Wire.encode(IngestRequest.codecJson, request)), "Authorization" -> s"Bearer $secret"), "ingest").text))
    /** The status of the revision's manifest. */
    def manifest(cookie: String, receipt: IngestReceipt): Int = get(s"/api/raw/${receipt.sessionId}/${receipt.revision}", cookie).status
    /** The manifest of the revision and the bytes of its one file are the request's. */
    def readBack(cookie: String, receipt: IngestReceipt, request: IngestRequest, what: String): Unit = {
      val path = s"/api/raw/${receipt.sessionId}/${receipt.revision}"
      val files = Wire.decode(RawManifest.codecJson, Wire.parse(ok(get(path, cookie), s"$what: manifest").text)).files.toVector
      assertEquals(files.map(file => ok(get(s"$path/${file.index}", cookie), s"$what: file").body.toVector), Vector(content(request)), s"$what: the bytes read back")
    }
    /** `operation` over a browser WebSocket of the signed-in user, after its Hello: the answer. No message is quoted. */
    def operate(cookie: String, operation: Operation): Result = {
      val inbox = new LinkedBlockingQueue[String]()
      val listener = new WebSocket.Listener {
        private val text = new java.lang.StringBuilder()
        override def onText(ws: WebSocket, part: CharSequence, last: Boolean): CompletionStage[?] = {
          text.append(part)
          if (last) { inbox.offer(text.toString); text.setLength(0) }
          ws.request(1); CompletableFuture.completedFuture(null)
        }
        override def onClose(ws: WebSocket, code: Int, reason: String): CompletionStage[?] = { inbox.offer(s"closed $code"); CompletableFuture.completedFuture(null) }
      }
      val ws = http.newWebSocketBuilder().header("Origin", base).header("Cookie", cookie).connectTimeout(limit)
        .buildAsync(URI.create(s"ws://127.0.0.1:${server.port}/api/ws"), listener).get(bound.toNanos, TimeUnit.NANOSECONDS)
      try {
        def one(sent: Operation): Result = {
          val id = UUID.randomUUID()
          ws.sendText(Wire.encode(ClientEnvelope.codecJson, ClientEnvelope(id, sent)).noSpaces, true).get(bound.toNanos, TimeUnit.NANOSECONDS)
          val deadline = System.nanoTime() + bound.toNanos
          var found = Option.empty[Result]
          while (found.isEmpty) {
            val message = inbox.poll(math.max(0L, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)
            assert(message != null && !message.startsWith("closed "), s"the WebSocket ${if (message == null) "did not answer" else message} | the server's last lines: ${server.output}")
            found = Try(Wire.decode(ServerEnvelope.codecJson, Wire.parse(message))).toOption.filter(_.requestId == id).map(_.result)
          }
          found.get
        }
        one(Operation.Hello(List(Wire.versions.current)))
        one(operation)
      } finally ws.abort()
    }
    /** A token of the signed-in user with Ingest and Read, minted over the WebSocket; its secret is masked from here on. */
    def mint(cookie: String): String = operate(cookie, Operation.MintToken("native acceptance", List(Scope.Ingest, Scope.Read))) match {
      case Result.Token(minted) => val secret = minted.secret.getOrElse(fail("the minted token has no secret")); server.hide(secret); secret
      case other => fail(s"MintToken answered ${other.getClass.getSimpleName} | the server's last lines: ${server.output}")
    }
  }

  /** The scenario on a fresh database: `file` is the serving configuration with the directory placement `root` (an empty
    * private directory); `bound` is the case's own bound. First serving: a sign-in and its session refreshed, a token minted,
    * an upload of bytes of its own ingested and read back, its file found in `root`; released. Second serving, another
    * process on the same file: the first session refreshed, the first upload read back, its file the same; a second session
    * and a second upload, read back, its file found; the first session purged as its browser purges it; its manifest is
    * gone at once, and its file goes by the serving's schedule; the second upload's file and read stay; released. */
  def scenario(store: String, entrance: Entrance, file: Path, root: Path, bound: FiniteDuration): Unit = {
    val began = System.nanoTime()
    val load = java.lang.management.ManagementFactory.getOperatingSystemMXBean
    val before = load.getSystemLoadAverage
    val port = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress))(_.getLocalPort)
    Files.writeString(file, Wire.parse(Files.readString(file)).mapObject(_.add("listenPort", Json.fromInt(port))
      .add("allowedOrigin", Json.fromString(s"http://127.0.0.1:$port"))).noSpaces)
    assertEquals(regular(root), Map.empty[Path, Identity], s"$root is not empty before the first serving")
    val (first, second) = (distinct("first"), distinct("second"))
    val (pid, uid, cookie, secret, receipt, firstFile) = NativeAcceptanceProcess.served(entrance, file.toString, Seq(Password), bound) { server =>
      val uid = server.uid
      Using.resource(new Client(server, bound)) { client =>
        val cookie = client.login()
        client.refresh(cookie)
        val secret = client.mint(cookie)
        val earlier = regular(root)
        val receipt = client.ingest(secret, first)
        client.readBack(cookie, receipt, first, "the first serving's upload")
        (server.pid, uid, cookie, secret, receipt, placed(root, earlier, first, uid))
      }
    }
    NativeAcceptanceProcess.served(entrance, file.toString, Seq(Password, secret), bound) { server =>
      assertNotEquals(server.pid, pid, "the second serving is the first process")
      assertEquals(server.uid, uid, "the second serving runs as another user")
      Using.resource(new Client(server, bound)) { client =>
        client.refresh(cookie)
        client.readBack(cookie, receipt, first, "the first serving's upload, through the second")
        assertEquals(regular(root).get(firstFile._1), Some(firstFile._2), "the first upload's file is not the one the first serving wrote")
        val later = client.login()
        val earlier = regular(root)
        val kept = client.ingest(secret, second)
        client.readBack(later, kept, second, "the second serving's upload")
        val secondFile = placed(root, earlier, second, uid)
        client.operate(later, Operation.Purge(receipt.sessionId)) match {
          case _: Result.Mutation => ()
          case other => fail(s"Purge answered ${other.getClass.getSimpleName} | the server's last lines: ${server.output}")
        }
        val purged = System.nanoTime()
        assertEquals(client.manifest(later, receipt), 404, "the purged revision's manifest is still served")
        // The scheduled pass of the serving process unlinks the file: observed by its name, a link not followed.
        while (facts(firstFile._1).nonEmpty) {
          if (System.nanoTime() - began >= bound.toNanos) fail(s"${firstFile._1} is still there ${(System.nanoTime() - purged) / 1e9} s after the purge | the server's last lines: ${server.output}")
          assert(server.alive, s"the serving ended while its schedule was awaited | the server's last lines: ${server.output}")
          Thread.sleep(250)
        }
        println(f"native acceptance: ${firstFile._1} is gone ${(System.nanoTime() - purged) / 1e9}%.1f s after the purge")
        val left = regular(root)
        assert(!left.values.exists(_ == firstFile._2), s"the purged upload's file is still linked under $root")
        assert(!left.keys.exists(path => bytes(path).contains(content(first))), s"the purged upload's bytes are still under $root")
        assertEquals(left.get(secondFile._1), Some(secondFile._2), "the second upload's file did not stay")
        assertEquals(bytes(secondFile._1), Some(content(second)), "the second upload's file changed")
        client.readBack(later, kept, second, "the second upload, after the purge")
        assertEquals(client.manifest(later, receipt), 404, "the purged revision's manifest is served again")
      }
    }
    val after = load.getSystemLoadAverage
    println(f"native acceptance: directory serving on $store through ${entrance.getClass.getSimpleName.stripSuffix("$")} completed in ${(System.nanoTime() - began) / 1e9}%.1f s; load $before%.2f -> $after%.2f (1 min)")
  }
}
