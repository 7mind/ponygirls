package chronicle.storage.mongodb

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.io.{OutputStream, PrintStream}
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.UUID
import java.util.concurrent.CompletableFuture

/** What the cases of MongoDB's public entrance (`Main.run`, the shipped registry) share: the stage and the code of a run's failure
  * line, a `serve` run on a fiber of its own that a case holds while it listens, and the browser and the token holder that read and
  * write through its listener. */
object MongoPublicEntrance extends munit.Assertions {
  /** The stage and the code of the one failure line of a run of `Main.run`, and its exit. */
  def answer(arguments: String*): (Int, Option[(String, String)]) = {
    val (code, _, lines) = IdentityCases.command(arguments*)
    code -> lines.collectFirst { case line if line.startsWith("chronicle failure ") =>
      "stage=(\\S+) code=(\\S+)".r.findFirstMatchIn(line).map(m => m.group(1) -> m.group(2)).get }
  }

  /** `Main.run serve PATH` on a fiber of its own, its standard output watched for the listener's line: `use` runs while it listens,
    * then the process is released (cancelled, as TERM ends it). */
  def serving[A](path: String)(use: => A): A = {
    val listening = new CompletableFuture[Unit]()
    val original = System.out
    System.setOut(new PrintStream(new OutputStream {
      private val line = new StringBuilder
      def write(byte: Int): Unit = {
        original.write(byte)
        if (byte == '\n') { if (line.toString.contains("chronicle listening address=")) listening.complete(()); line.clear() }
        else line.append(byte.toChar)
      }
    }, true))
    try (for {
      fiber <- Main.run(List("serve", path)).start
      ready <- IO.race(IO.fromCompletableFuture(IO(listening)), fiber.join)
      _ <- IO.whenA(ready.isRight)(IO.raiseError(new AssertionError(s"serve ended before it listened: $ready")))
      done <- IO.blocking(use).guarantee(fiber.cancel)
    } yield done).unsafeRunSync() finally System.setOut(original)
  }
  /** A browser and a token holder of one serving: its connections are closed before the listener is released (`close`), so the
    * release does not wait for idle sockets to drain. */
  final class Client(c: Config, token: String) extends AutoCloseable {
    private val http = HttpClient.newHttpClient()
    def close(): Unit = http.close()
    private def send(path: String, edit: HttpRequest.Builder => HttpRequest.Builder): HttpResponse[Array[Byte]] =
      http.send(edit(HttpRequest.newBuilder(URI.create(c.allowedOrigin + path)).header("Origin", c.allowedOrigin)).build(), HttpResponse.BodyHandlers.ofByteArray())
    private def post(path: String, body: Json, headers: (String, String)*) = send(path, b =>
      headers.foldLeft(b.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body.noSpaces)))((r, h) => r.header(h._1, h._2)))
    def login(user: String): String =
      post("/api/login", Wire.encode(LoginRequest.codecJson, LoginRequest(user, "synthetic"))).headers().firstValue("Set-Cookie").orElseThrow().takeWhile(_ != ';')
    def ingest(offered: IngestRequest): IngestReceipt = {
      val done = post("/api/ingest", Wire.encode(IngestRequest.codecJson, offered), "Authorization" -> s"Bearer $token")
      assertEquals(done.statusCode(), 200)
      Wire.decode(IngestReceipt.codecJson, Wire.parse(new String(done.body(), UTF_8)))
    }
    /** The bytes of the receipt's first file as `user` reads them, or the status of a refusal. */
    def raw(user: String, receipt: IngestReceipt): Either[Int, Vector[Byte]] = {
      val cookie = "Cookie" -> login(user)
      val base = s"/api/raw/${receipt.sessionId}/${receipt.revision}"
      val listed = send(base, _.header(cookie._1, cookie._2))
      if (listed.statusCode() != 200) Left(listed.statusCode())
      else {
        val manifest = Wire.decode(RawManifest.codecJson, Wire.parse(new String(listed.body(), UTF_8)))
        Right(send(s"$base/${manifest.files.head.index}", _.header(cookie._1, cookie._2)).body().toVector)
      }
    }
  }
}
