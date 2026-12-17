package chronicle.storage.clickhouse

import chronicle.{Fixtures as Product, IdentityCases, Main, NativeAcceptanceProcess, Wire}
import chronicle.NativeAcceptanceProcess.Entrance
import chronicle.api.{ClientEnvelope, IngestReceipt, IngestRequest, LoginRequest, Operation, RawManifest, Result, Scope, ServerEnvelope}
import chronicle.storage.transfer.{RootReceipt, SourceStanding, TargetStanding, TransferCommandTestInputs}
import io.circe.Json
import java.io.{BufferedReader, InputStreamReader}
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse, WebSocket}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.concurrent.{CompletableFuture, CompletionStage, ExecutionException, LinkedBlockingQueue, TimeUnit, TimeoutException}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.{Try, Using}

/** The whole released transfer through `Main.run` with the shipped registry and the production scratch and root
  * checks, for each placement, then the completed target served twice by the shipped entrance (a child JVM of
  * `chronicle.Main`). On both servings the content that the source held before the freeze is read through the served
  * HTTP interface (the raw routes, as the user who owned it) and compared byte for byte with what the source's own product
  * answered before the freeze. New content goes through the same door: the first serving mints a token of the signed-in
  * user over the browser WebSocket (the worlds declare no static token, which the source, the transfer and the successor
  * would all have to), ingests a session with it and reads it back; the second serving, after the release, reads that
  * session again, refreshes the first serving's session, ingests another session and reads it back. The build sandbox's
  * own root fails the production checks: the transfer lane therefore runs under the private-root wrapper
  * (`nix/tests/trusted-root.nix`; the owner's decision Q666). In the on-demand check chronicle-clickhouse-native-transfer
  * (the owner's decisions Q674 and Q680) the command and every serving are processes of the packaged executable
  * ([[NativeAcceptanceProcess]]); in the transfer lane the command is `Main.run` in this JVM and a serving a child JVM. */
final class PostgresToClickHouseMainRunTest extends NativeAcceptanceProcess.Owning {
  // The slower case (Files) completed in 696.2 s on 15 December 2026 and in 663.6 s on 16 December (host loads 12 to
  // 20); the Store case in 307.6 s. Three times the largest, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout: Duration = 2100.seconds

  /** The suite's own limit: the bound of a request, of a wait for a child to listen and of a wait for it to end. */
  private def limit: FiniteDuration = munitTimeout.toNanos.nanos
  private def requestLimit: java.time.Duration = java.time.Duration.ofNanos(limit.toNanos)
  private val Password = "synthetic"
  /** The most lines of a child's output that a failed assertion shows. */
  private val Tail = 20
  private def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
  private def privateTmp(): Path = Files.createTempDirectory("relc-main-run-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
  private def withScratch(json: Json, scratch: Path): Json =
    json.hcursor.downField("transfer").downField("scratchDirectory").withFocus(_ => Json.fromString(scratch.toString)).top.get
  private def migrated(json: Json, dir: Path, id: chronicle.storage.transfer.FreezeId): Unit = {
    val path = Files.writeString(dir.resolve("main-run.json"), json.noSpaces).toString
    val began = System.nanoTime()
    val (exit, out, lines) = entrance match {
      case native: Entrance.Native => NativeAcceptanceProcess.command(native, limit, TransferCommandTestInputs.invocation(path, "run", id)*)
      case Entrance.Jvm => IdentityCases.command(TransferCommandTestInputs.invocation(path, "run", id)*)
    }
    println(f"main run: migrate-store run exit $exit in ${(System.nanoTime() - began) / 1e9}%.1f s (load $load%.2f): $out ${lines.mkString(" | ")}")
    assertEquals(exit, 0, lines.mkString("\n"))
    assert(out.contains("source=retired target=complete"), out)
    // What the run left in its scratch directory: its lock, and nothing else.
    val scratch = Path.of(json.hcursor.downField("transfer").downField("scratchDirectory").as[String].toOption.get)
    assertEquals(Using.resource(Files.list(scratch))(_.iterator().asScala.map(_.getFileName.toString).toSet), Set("lock"), "the scratch directory after the run")
  }

  private val classpath: String = classOf[Main.type].getClassLoader match {
    case loader: java.net.URLClassLoader => loader.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
    case _ => System.getProperty("java.class.path")
  }
  private val Listening = """chronicle listening address=\S*:(\d+)""".r.unanchored
  private type Served = NativeAcceptanceProcess.Listener
  /** A child process that serves. It is always ended: when it does not listen within `bound`, when it ends before it
    * listens, and on `close` (asked to end, then ended by force when it has not ended within `bound`). Its output is read
    * on a thread of its own from the start; the last lines are kept for the clue of a failed assertion. */
  private final class ChildJvm(command: Seq[String], secrets: Seq[String], bound: FiniteDuration) extends Served {
    private val hidden = new java.util.concurrent.CopyOnWriteArrayList[String](secrets.asJava)
    /** A credential that the output must never show. */
    def hide(secret: String): Unit = { hidden.add(secret); () }
    private val process = {
      val builder = new ProcessBuilder(command.asJava)
      Vector("JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS").foreach(builder.environment().remove)
      builder.redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null"))).start()
    }
    private val last = new java.util.ArrayDeque[String]()
    private val listening = new CompletableFuture[Int]()
    private val drain = new Thread(() => {
      val reader = new BufferedReader(new InputStreamReader(process.getInputStream, UTF_8))
      try Iterator.continually(reader.readLine()).takeWhile(_ != null).foreach { line =>
        last.synchronized { last.addLast(line); if (last.size > Tail) last.removeFirst() }
        line match { case Listening(port) => listening.complete(port.toInt); case _ => () }
      } finally { listening.completeExceptionally(new IllegalStateException("the output ended")); reader.close() }
    })
    drain.setDaemon(true)
    /** The child's last lines. The configuration passes file paths, and what the server prints is its own sanitized
      * log and failure lines; the values that this class's cases know as secrets are masked all the same. */
    def output: String = last.synchronized(last.asScala.toVector).map(line => hidden.asScala.filter(_.nonEmpty).foldLeft(line)(_.replace(_, "<secret>"))).mkString(" | ")
    val port: Int = try { drain.start(); listening.get(bound.toNanos, TimeUnit.NANOSECONDS) } catch {
      case e: Throwable =>
        end()
        val why = e match {
          case _: TimeoutException => s"did not listen within $bound"
          case _: ExecutionException => "ended before it listened"
          case other => s"was interrupted (${other.getClass.getName})"
        }
        fail(s"the server $why: $output", e)
    }
    private def end(): Unit = {
      process.destroy()
      if (!process.waitFor(bound.toNanos, TimeUnit.NANOSECONDS)) { process.destroyForcibly(); process.waitFor(bound.toNanos, TimeUnit.NANOSECONDS) }
      drain.join(bound.toMillis)
    }
    def close(): Unit = end()
  }
  private def serve(path: String): Seq[String] =
    Seq(Path.of(System.getProperty("java.home"), "bin", "java").toString, "-cp", classpath, "chronicle.Main", "serve", path)
  /** `use` while `serve PATH` listens, through the case's entrance; the serving is then released. */
  private def serving[A](path: String, secrets: Seq[String])(use: Served => A): A = entrance match {
    case native: Entrance.Native => NativeAcceptanceProcess.served(native, path, secrets, limit)(use)
    case Entrance.Jvm => Using.resource(new ChildJvm(serve(path), secrets, limit))(use)
  }

  private val client = HttpClient.newHttpClient()
  private final case class Answer(status: Int, body: Array[Byte], cookie: String) { def text: String = new String(body, UTF_8) }
  private def send(server: Served, path: String)(edit: HttpRequest.Builder => HttpRequest.Builder): Answer = {
    val base = s"http://127.0.0.1:${server.port}"
    val answer = client.send(edit(HttpRequest.newBuilder(URI.create(base + path)).timeout(requestLimit).header("Origin", base)).build(), HttpResponse.BodyHandlers.ofByteArray())
    Answer(answer.statusCode, answer.body, answer.headers.firstValue("Set-Cookie").orElse("").takeWhile(_ != ';'))
  }
  private def post(server: Served, path: String, body: Option[Json], headers: (String, String)*): Answer = send(server, path)(builder =>
    headers.foldLeft(builder.header("Content-Type", "application/json").POST(body.fold(HttpRequest.BodyPublishers.noBody())(j => HttpRequest.BodyPublishers.ofString(j.noSpaces))))((b, h) => b.header(h._1, h._2)))
  private def get(server: Served, path: String, cookie: String): Answer = send(server, path)(_.header("Cookie", cookie).GET())
  private def ok(server: Served, answer: Answer): Answer = {
    assertEquals(answer.status, 200, s"${answer.text.take(500)} | the server's last lines: ${server.output}")
    answer
  }
  private def login(server: Served, user: String): String =
    ok(server, post(server, "/api/login", Some(Wire.encode(LoginRequest.codecJson, LoginRequest(user, Password))))).cookie
  /** The files of a revision, as the served interface answers them: the manifest, then each file's bytes. */
  private def raw(server: Served, cookie: String, session: UUID, revision: Int): Vector[Vector[Byte]] = {
    val base = s"/api/raw/$session/$revision"
    val manifest = Wire.decode(RawManifest.codecJson, Wire.parse(ok(server, get(server, base, cookie)).text))
    manifest.files.toVector.map(file => ok(server, get(server, s"$base/${file.index}", cookie)).body.toVector)
  }
  private def answered(result: Result): String = result match {
    case Result.Error(failure) => s"Error(${failure.code})"
    case other => other.getClass.getSimpleName
  }
  /** `operation` over a browser WebSocket of the signed-in user: Hello, then the operation; its answer. No message is quoted: an answer can carry a credential. */
  private def operate(server: Served, cookie: String, operation: Operation): Result = {
    val origin = s"http://127.0.0.1:${server.port}"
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
    val ws = client.newWebSocketBuilder().header("Origin", origin).header("Cookie", cookie).connectTimeout(requestLimit)
      .buildAsync(URI.create(s"ws://127.0.0.1:${server.port}/api/ws"), listener).get(limit.toNanos, TimeUnit.NANOSECONDS)
    try {
      def one(sent: Operation): Result = {
        val id = UUID.randomUUID()
        ws.sendText(Wire.encode(ClientEnvelope.codecJson, ClientEnvelope(id, sent)).noSpaces, true).get(limit.toNanos, TimeUnit.NANOSECONDS)
        val deadline = System.nanoTime() + limit.toNanos
        var found = Option.empty[Result]
        while (found.isEmpty) {
          val left = deadline - System.nanoTime()
          assert(left > 0, s"the WebSocket did not answer | the server's last lines: ${server.output}")
          val message = inbox.poll(left, TimeUnit.NANOSECONDS)
          assert(message != null && !message.startsWith("closed "), s"the WebSocket ${if (message == null) "did not answer" else message} | the server's last lines: ${server.output}")
          found = Try(Wire.decode(ServerEnvelope.codecJson, Wire.parse(message))).toOption.filter(_.requestId == id).map(_.result)
        }
        found.get
      }
      one(Operation.Hello(List(Wire.versions.current)))
      one(operation)
    } finally ws.abort()
  }
  /** A token of the signed-in user, minted over the WebSocket. Its secret is a credential: the server's output is masked from here on, and nothing here quotes it. */
  private def mint(server: Served, cookie: String): String = operate(server, cookie, Operation.MintToken("main run", List(Scope.Ingest, Scope.Read))) match {
    case Result.Token(minted) =>
      val secret = minted.secret.getOrElse(fail("the minted token has no secret"))
      server.hide(secret)
      secret
    case other => fail(s"MintToken answered ${answered(other)} | the server's last lines: ${server.output}")
  }
  private def ingested(server: Served, secret: String, offered: IngestRequest): IngestReceipt = {
    val answer = ok(server, post(server, "/api/ingest", Some(Wire.encode(IngestRequest.codecJson, offered)), "Authorization" -> s"Bearer $secret"))
    Wire.decode(IngestReceipt.codecJson, Wire.parse(answer.text))
  }
  private def readBack(server: Served, cookie: String, receipt: IngestReceipt, offered: IngestRequest, what: String): Unit =
    assertEquals(raw(server, cookie, receipt.sessionId, receipt.revision), bytes(offered.files.map(_.content)),
      s"$what: session ${receipt.sessionId} revision ${receipt.revision} | the server's last lines: ${server.output}")
  private def bytes(contents: Seq[String]): Vector[Vector[Byte]] = contents.toVector.map(_.getBytes(UTF_8).toVector)

  /** What the source held before the freeze, as its own product answered: the files of one revision of one session. */
  private final case class Carried(session: UUID, revision: Int, contents: Vector[String])
  private def readCarried(server: Served, cookie: String, carried: Vector[Carried]): Unit =
    carried.foreach(c => assertEquals(raw(server, cookie, c.session, c.revision), bytes(c.contents),
      s"the carried session ${c.session} revision ${c.revision} differs from the source's | the server's last lines: ${server.output}"))

  /** The target served twice through the shipped entrance (a child JVM of `chronicle.Main`) from `server`. First serving: a
    * sign-in, the carried content read, a token minted, a new session ingested and read back. Second serving, after the first
    * ended: the first serving's session released (refreshed), the carried content read again, the first serving's new session
    * read, another session ingested and read back, a sign-in. */
  private def servedTwice(server: Json, dir: Path, user: String, carried: Vector[Carried]): Unit = {
    val port = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress))(_.getLocalPort)
    val file = server.mapObject(_.add("listenPort", Json.fromInt(port)).add("allowedOrigin", Json.fromString(s"http://127.0.0.1:$port")).remove("transfer").remove("files").remove("data_dir"))
    val path = Files.writeString(dir.resolve("server.json"), file.noSpaces).toString
    val offered = Product.snapshot()
    val (cookie, secret, receipt) = serving(path, Seq(Password)) { first =>
      val cookie = login(first, user)
      readCarried(first, cookie, carried)
      val secret = mint(first, cookie)
      val receipt = ingested(first, secret, offered)
      readBack(first, cookie, receipt, offered, "the first serving's write")
      (cookie, secret, receipt)
    }
    serving(path, Seq(Password, secret)) { second =>
      ok(second, post(second, "/api/session/refresh", None, "Cookie" -> cookie))
      readCarried(second, cookie, carried)
      readBack(second, cookie, receipt, offered, "the first serving's write, read through the second")
      val later = Product.snapshot()
      readBack(second, cookie, ingested(second, secret, later), later, "the second serving's write")
      login(second, user)
    }
  }
  private val search = Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromInt(5000), "indexScan" -> Json.fromString("exact"))

  /** `use` over a private scratch directory that this call creates; it is removed at the end, entry by entry, by the exact paths found under it. */
  private def scratched[A](use: Path => A): A = {
    val scratch = privateTmp()
    val done = Try(use(scratch))
    val gone = Try(Using.resource(Files.walk(scratch))(_.sorted(java.util.Comparator.reverseOrder[Path]()).iterator().asScala.toVector).foreach(Files.delete))
    gone.failed.foreach(e => done.failed.foreach(_.addSuppressed(e)))
    gone.failed.foreach(e => if (done.isSuccess) throw e)
    done.get
  }

  test("the whole Store transfer through Main.run with the shipped registry, then the import served twice through the shipped entrance") {
    StoreCommand.timed("main run, Store") { StoreCommand.inWorld { w =>
      val h = w.history()
      scratched { scratch =>
        migrated(withScratch(w.json, scratch), w.dir, w.id)
        assert(w.sourceNow().isInstanceOf[SourceStanding.Retired])
        w.decision()
        servedTwice(w.json.mapObject(_.add("storage", Json.fromString("clickhouse")).add("search", search)), w.dir, w.cfg.users.find(_.id == h.owner).get.login,
          h.imported.map(i => Carried(i.session, i.revision, i.files.map(_.content).toVector)))
      }
    }}
  }

  test("the whole Files transfer through Main.run with the shipped registry, then the inherited directory served twice through the shipped entrance") {
    FilesTransferRehearsal.timed("main run, Files") { FilesTransferRehearsal.inWorld() { w =>
      val (session, upload) = FilesTransferRehearsal.uploads(w, 1, 0)
      scratched { scratch =>
        migrated(withScratch(w.json, scratch), w.dir, w.id)
        assert(w.sourceNow().isInstanceOf[SourceStanding.Retired])
        // The source's hand-off receipt and the target's completion, on handles opened after the command.
        assert(w.rootNow() match { case (SourceStanding.Retired(_), Some(RootReceipt.Handoff(_))) => true; case _ => false }, w.rootNow())
        assert(w.targetNow().isInstanceOf[TargetStanding.Complete], w.targetNow())
        val p = w.pin
        val pin = Json.obj("version" -> Json.fromInt(p.version), "archive" -> Json.fromString(p.archive.toString), "nonce" -> Json.fromString(p.nonce.toString),
          "device" -> Json.fromLong(p.device), "inode" -> Json.fromLong(p.inode))
        servedTwice(w.json.mapObject(_.add("storage", Json.fromString("clickhouse")).add("search", search)
          .add("inherited", Json.obj("directory" -> Json.fromString(w.root.path.toString), "pin" -> pin))), w.dir, w.cfg.users.find(_.id == "a").get.login,
          Vector(Carried(session, 1, Vector(upload.raw))))
      }
    }}
  }
}
