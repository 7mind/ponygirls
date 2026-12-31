package haystack.auth

import io.circe.Json
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.time.Duration as JavaDuration
import ponygirls.auth.Secrets
import ponygirls.auth.http4s.AccountWire
import ponygirls.wire.Ueba
import scala.concurrent.duration.*
import scala.util.Using

/** Provider sign-in in the server as `Main` runs it, in a child JVM as deployed, on the in-memory store: the command's
  * registry reaches both the loads of the configuration and the account runtime, and every reload runs the loader.
  * The provider is of the kind `oidc` with its endpoints stated, so that a start asks no host. */
class ProviderSignInMainTest extends munit.FunSuite {
  import AuthFixtures.*
  import MainFixtures.*
  override val munitTimeout = 180.seconds
  /** A server is ready well within this; the bound only ends a case whose server never is. */
  private val ServingBound = 60.seconds
  /** A reload comes every 100 ms; the bound only ends a case whose reload never shows. */
  private val ReloadBound = 30.seconds
  private val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(JavaDuration.ofSeconds(5)).build()
  private def text(value: String): Json = Json.fromString(value)

  test("serve answers a start with the issuer's authorization address; a reload that finds the client secret unreadable closes the start, and a reload that finds a new secret opens it again") { directory { dir =>
    val port = Using.resource(new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")))(_.getLocalPort)
    val origin = s"http://127.0.0.1:$port"
    val secret = dir.resolve("client.secret")
    Files.writeString(secret, "synthetic-first-secret-not-a-secret")
    val base = valid(dir)
    val users = base.hcursor.downField("auth").get[Vector[Json]]("users").toOption.get
    val alice = users.head.mapObject(_.add("login", text("alice")).add("passwordHashFile", text(write(dir, "alice.password", ponygirls.auth.Password.hash(AlicePassword.toCharArray)))).add("admin", Json.True))
    val corp = Json.obj("name" -> text("corp"), "kind" -> text("oidc"), "enabled" -> Json.True, "label" -> text("Corp"), "settings" -> Json.obj(
      "issuer" -> text("https://issuer.example.org"), "clientId" -> text("haystack"), "clientSecretFile" -> text(secret.toString),
      "endpoints" -> Json.obj("authorization" -> text("https://issuer.example.org/authorize"), "token" -> text("https://issuer.example.org/token"), "jwks" -> text("https://issuer.example.org/keys"))))
    val accounts = Json.obj("enabled" -> Json.True, "keyFile" -> text(write(dir, "accounts.key", Secrets.generate())), "issuer" -> text("Haystack test"),
      "sso" -> Json.obj("providers" -> Json.arr(corp), "rules" -> Json.arr()))
    val own = Vector("storage" -> text("memory"), "listenPort" -> Json.fromInt(port), "authReloadMs" -> Json.fromInt(100), "auth/cookieSecure" -> Json.False,
      "auth/allowedHosts" -> Json.arr(text("127.0.0.1")), "auth/allowedOrigins" -> Json.arr(text(origin)), "auth/insecureHttpOrigins" -> Json.arr(),
      "auth/users" -> Json.arr(alice, users(1)), "auth/accounts" -> accounts)
    val path = file(dir, own.foldLeft(base.mapObject(_.remove("database"))) { case (json, (member, value)) => set(json, member, value) })
    /** The status of a start at the provider, and where it sends the browser. */
    def start(): (Int, Option[String]) = {
      val route = "/api/account/v1/sso/corp/start"
      val body = AccountWire.encodeRequest("POST", route, Json.obj("returnTo" -> text("/")))
      val request = HttpRequest.newBuilder(URI.create(origin + route)).timeout(JavaDuration.ofSeconds(30))
        .header("Accept", Ueba.MediaType).header("Content-Type", Ueba.MediaType).header("Origin", origin).POST(HttpRequest.BodyPublishers.ofByteArray(body)).build()
      val answer = client.send(request, HttpResponse.BodyHandlers.ofByteArray())
      assertEquals(answer.headers.firstValue("Content-Type").orElse(""), Ueba.MediaType)
      answer.statusCode -> AccountWire.decodeResponse("POST", route, answer.statusCode, answer.body).fold(throw _, identity).hcursor.get[String]("location").toOption
    }
    def eventually(what: String, bound: FiniteDuration)(holds: => Boolean): Unit = {
      val deadline = System.nanoTime() + bound.toNanos
      while (!holds) { if (System.nanoTime() > deadline) fail(s"$what: not within $bound"); Thread.sleep(50) }
    }
    val server = MainFixtures.start(dir, Vector.empty, "serve", path.toString)
    try {
      eventually("the server is ready: " + server.errors.mkString(" | "), ServingBound) {
        if (!server.alive) fail("the server ended before it was ready: " + server.errors.mkString(" | "))
        server.output.linesIterator.contains("haystack: ready")
      }
      val (status, location) = start()
      assertEquals(status, 200)
      assert(location.exists(_.startsWith("https://issuer.example.org/authorize?")), "the start sends the browser to the issuer's authorization endpoint")
      Files.writeString(secret, "two words")
      eventually("the reload that reads no client secret closes the start", ReloadBound)(start()._1 == 503)
      Files.writeString(secret, "synthetic-second-secret-not-a-secret")
      eventually("the reload that reads the new client secret opens the start", ReloadBound)(start()._1 == 200)
    } finally server.close()
  } }
}
