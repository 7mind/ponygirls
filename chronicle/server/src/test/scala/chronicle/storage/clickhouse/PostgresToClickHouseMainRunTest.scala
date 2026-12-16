package chronicle.storage.clickhouse

import chronicle.{IdentityCases, Main, Wire}
import chronicle.api.LoginRequest
import chronicle.storage.transfer.{SourceStanding, TransferCommandTestInputs}
import io.circe.Json
import java.io.{BufferedReader, InputStreamReader}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentLinkedQueue
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** The whole released transfer through `Main.run` with the shipped registry and the production scratch and root
  * checks, for each placement, then the completed target served by the shipped entrance (a child JVM of
  * `chronicle.Main`): a sign-in of a user the source had, release, serve again, the first session read back and a new
  * sign-in written. The build sandbox's own root fails the production checks: the transfer lane therefore runs under
  * the private-root wrapper (`nix/tests/trusted-root.nix`; the owner's decision Q666). */
final class PostgresToClickHouseMainRunTest extends munit.FunSuite {
  // The slower case (Files) completed in 696.2 s on 15 December 2026 and in 663.6 s on 16 December (host loads 12 to
  // 20); the Store case in 307.6 s. Three times the largest, rounded up to 15 s (Q626). Set by the coordinator.
  override val munitTimeout: Duration = 2100.seconds

  private def load = java.lang.management.ManagementFactory.getOperatingSystemMXBean.getSystemLoadAverage
  private def privateTmp(): Path = Files.createTempDirectory("relc-main-run-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
  private def withScratch(json: Json, scratch: Path): Json =
    json.hcursor.downField("transfer").downField("scratchDirectory").withFocus(_ => Json.fromString(scratch.toString)).top.get
  private def migrated(json: Json, dir: Path, id: chronicle.storage.transfer.FreezeId): Unit = {
    val path = Files.writeString(dir.resolve("main-run.json"), json.noSpaces).toString
    val began = System.nanoTime()
    val (exit, out, lines) = IdentityCases.command(TransferCommandTestInputs.invocation(path, "run", id)*)
    println(f"main run: migrate-store run exit $exit in ${(System.nanoTime() - began) / 1e9}%.1f s (load $load%.2f): $out ${lines.mkString(" | ")}")
    assertEquals(exit, 0, lines.mkString("\n"))
    assert(out.contains("source=retired target=complete"), out)
  }

  private val classpath: String = classOf[Main.type].getClassLoader match {
    case loader: java.net.URLClassLoader => loader.getURLs.map(url => Path.of(url.toURI).toString).mkString(java.io.File.pathSeparator)
    case _ => System.getProperty("java.class.path")
  }
  private val Listening = """chronicle listening address=\S*:(\d+)""".r.unanchored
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
        if (line == null) { process.waitFor(); fail(s"the server ended before it listened: ${lines.asScala.mkString(" | ")}") }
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
  private def ask(port: Int, path: String, body: Option[Json], cookie: Option[String]): (Int, String, String) = {
    val builder = HttpRequest.newBuilder(java.net.URI.create(s"http://127.0.0.1:$port$path")).header("Origin", s"http://127.0.0.1:$port")
      .header("Content-Type", "application/json")
    cookie.foreach(c => builder.header("Cookie", c))
    val answer = client.send(builder.POST(body.fold(HttpRequest.BodyPublishers.noBody())(j => HttpRequest.BodyPublishers.ofString(j.noSpaces))).build(),
      HttpResponse.BodyHandlers.ofString(UTF_8))
    (answer.statusCode, answer.body, answer.headers.firstValue("Set-Cookie").orElse("").takeWhile(_ != ';'))
  }
  private def login(port: Int, user: String, password: String): String = {
    val (status, body, cookie) = ask(port, "/api/login", Some(Wire.encode(LoginRequest.codecJson, LoginRequest(user, password))), None)
    assertEquals(status, 200, body)
    cookie
  }
  /** The target served twice through the shipped entrance (a child JVM of `chronicle.Main`) from `server`: a sign-in, release, the session read back, a sign-in. */
  private def servedTwice(server: Json, dir: Path, user: String, password: String): Unit = {
    val port = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress))(_.getLocalPort)
    val file = server.mapObject(_.add("listenPort", Json.fromInt(port)).add("allowedOrigin", Json.fromString(s"http://127.0.0.1:$port")).remove("transfer").remove("files").remove("data_dir"))
    val path = Files.writeString(dir.resolve("server.json"), file.noSpaces).toString
    val cookie = Using.resource(new Served(path))(first => login(first.port, user, password))
    Using.resource(new Served(path)) { second =>
      val (status, body, _) = ask(second.port, "/api/session/refresh", None, Some(cookie))
      assertEquals(status, 200, body)
      login(second.port, user, password)
    }
  }
  private val search = Json.obj("index" -> Json.fromString("shared"), "indexDeadlineMs" -> Json.fromInt(5000), "indexScan" -> Json.fromString("exact"))

  test("the whole Store transfer through Main.run with the shipped registry, then the import served twice through the shipped entrance") {
    StoreCommand.inWorld { w =>
      w.history()
      val scratch = privateTmp()
      migrated(withScratch(w.json, scratch), w.dir, w.id)
      assert(w.sourceNow().isInstanceOf[SourceStanding.Retired])
      val user = w.cfg.users.find(_.enabled).get
      servedTwice(w.json.mapObject(_.add("storage", Json.fromString("clickhouse")).add("search", search)), w.dir, user.login, "synthetic")
    }
  }

  test("the whole Files transfer through Main.run with the shipped registry, then the inherited directory served twice through the shipped entrance") {
    FilesTransferRehearsal.inWorld() { w =>
      FilesTransferRehearsal.uploads(w, 1, 0)
      val scratch = privateTmp()
      migrated(withScratch(w.json, scratch), w.dir, w.id)
      assert(w.sourceNow().isInstanceOf[SourceStanding.Retired])
      val p = w.pin
      val pin = Json.obj("version" -> Json.fromInt(p.version), "archive" -> Json.fromString(p.archive.toString), "nonce" -> Json.fromString(p.nonce.toString),
        "device" -> Json.fromLong(p.device), "inode" -> Json.fromLong(p.inode))
      val user = w.cfg.users.find(_.enabled).get
      servedTwice(w.json.mapObject(_.add("storage", Json.fromString("clickhouse")).add("search", search)
        .add("inherited", Json.obj("directory" -> Json.fromString(w.root.path.toString), "pin" -> pin))), w.dir, user.login, "synthetic")
    }
  }
}
