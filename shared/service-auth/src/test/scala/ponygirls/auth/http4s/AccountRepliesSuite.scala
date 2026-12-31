package ponygirls.auth.http4s

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import io.circe.Json
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import org.http4s.{Header, Headers, Method, Request, Response, Status, Uri}
import org.typelevel.ci.CIString
import ponygirls.auth.*
import ponygirls.auth.boundary.*
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** BA: the reply writer, and the account plane's own, end what a service keeps open for a session only when the reply
  * replaced that session — the consumer's `endSession` is not even called to build its effect for a reply that keeps the
  * cookie. In-memory store,
  * synthetic credentials, a fixed clock and timers that never fire. */
final class AccountRepliesSuite extends munit.FunSuite {
  private given IORuntime = FrozenTime.runtime
  private val Host = "svc.test:8443"
  private val Origin = "https://svc.test:8443"
  private val Password = "synthetic-replies-password-not-a-secret"
  private val Cookies = SessionCookies("__Host-svc", "svc-dev", CookieValue.Trimmed)
  private val directory = Files.createTempDirectory("account-replies-")
  override def afterAll(): Unit = {
    val paths = Files.walk(directory)
    try paths.iterator.asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)) finally paths.close()
  }
  private def respond(status: Status, body: Json): Response[IO] = Response[IO](status).withEntity(body.noSpaces)
  private def reply(cookie: CookieEffect): AccountReply = AccountReply(200, Json.obj(), cookie, None, Vector.empty)

  test("an invalid projection cannot release an issued cookie or a successful status") {
    val request = Request[IO](Method.GET, Uri.unsafeFromString("/api/account/v1"))
      .putHeaders("Accept" -> ponygirls.wire.Ueba.MediaType)
    val malformed = ponygirls.runtime.UebaHttp.projected(Status.Ok, Json.obj()).putHeaders("Set-Cookie" -> "test=private")
    val response = AccountHttp.serve(request)(IO.pure(malformed)).unsafeRunSync()
    assertEquals(response.status, Status.InternalServerError)
    assertEquals(response.headers.get(CIString("Set-Cookie")), None)
    val error = AccountFrames.result(request, response).unsafeRunSync()
    assertEquals(error.hcursor.downField("error").get[String]("code").toOption, Some("unavailable"))
  }

  test("a reply that keeps the cookie neither builds nor runs the session-ending effect; one that sets a cookie builds and runs it once") {
    val built = new AtomicInteger
    val ran = new AtomicInteger
    def replaced: IO[Unit] = { built.incrementAndGet(); IO(ran.incrementAndGet()).void }
    val kept = AccountReplies.write(reply(CookieEffect.Keep), respond, _ => IO.unit, secret => Header.Raw(CIString("Set-Cookie"), secret), replaced)
      .unsafeRunSync()
    assertEquals((kept.status, built.get, ran.get), (Status.Ok, 0, 0))
    val set = AccountReplies.write(reply(CookieEffect.Set("synthetic-cookie-value")), respond, _ => IO.unit,
      secret => Header.Raw(CIString("Set-Cookie"), secret), replaced).unsafeRunSync()
    assert(set.headers.get(CIString("Set-Cookie")).map(_.toList.map(_.value)).contains(List("synthetic-cookie-value")), "the new session's cookie differs")
    assertEquals((built.get, ran.get), (1, 1))
  }

  test("a reply with a wait carries it as Retry-After, after its status and body; one without carries none") {
    val events = new java.util.concurrent.ConcurrentLinkedQueue[AccountEvent]
    val limited = AccountReply(429, Json.obj("error" -> Json.obj("code" -> Json.fromString("rate-limited"))), CookieEffect.Keep, Some(7L),
      Vector(AccountEvent(AccountEventKind.Signup, None, Some("synthetic"), None, "client-a")))
    val response = AccountReplies.write(limited, respond, event => IO(events.add(event)).void, secret => Header.Raw(CIString("Set-Cookie"), secret),
      IO.unit).unsafeRunSync()
    assertEquals((response.status, response.headers.get(CIString("Retry-After")).map(_.toList.map(_.value)), events.size),
      (Status.TooManyRequests, Some(List("7")), 1))
    val plain = AccountReplies.write(reply(CookieEffect.Keep), respond, _ => IO.unit, secret => Header.Raw(CIString("Set-Cookie"), secret), IO.unit)
      .unsafeRunSync()
    assertEquals(plain.headers.get(CIString("Retry-After")), None)
  }

  test("audit effects run in order before replacement; a failed audit stops delivery and replacement") {
    val first = AccountEvent(AccountEventKind.Signup, None, Some("synthetic"), None, "client-a")
    val answer = reply(CookieEffect.Set("synthetic-cookie-value")).copy(events = Vector(first, first.copy(clientAddress = "client-b")))
    val failure = new IllegalStateException("synthetic audit failure")
    def deliver(failFirst: Boolean) = {
      val calls = new java.util.concurrent.ConcurrentLinkedQueue[String]
      val response = AccountReplies.write(answer, respond, event => IO {
        calls.add(event.clientAddress)
        if (failFirst && event == first) throw failure
      }, value => Header.Raw(CIString("Set-Cookie"), value), IO(calls.add("replaced")).void).attempt.unsafeRunSync()
      (response.left.toOption, calls.asScala.toVector)
    }
    assertEquals(deliver(false), (None, Vector("client-a", "client-b", "replaced")))
    assertEquals(deliver(true), (Some(failure), Vector("client-a")))
  }

  test("the account plane does not call endSession for a dispatched reply that keeps the presented cookie") {
    val passwordFile = directory.resolve("password")
    Files.writeString(passwordFile, ponygirls.auth.Password.hash(Password.toCharArray), StandardCharsets.UTF_8)
    val declared = DeclaredUsers.load(Vector(DeclaredUserConfig("alice", "human", "Alice", Vector.empty, Some("alice"), Some(passwordFile.toString), true, false)),
      DeclaredIdRules.Haystack, DigestRead.Snapshot, DigestReader.Bounded).fold(r => fail(s"refused: $r"), identity)
    val snapshot = PlaneSnapshot(declared.users, declared.directory, None, declared.tokens)
    val policy = OriginPolicy.load(Vector("svc.test"), Vector(Origin), Vector.empty, cookieSecure = true).fold(r => fail(s"refused: $r"), identity)
    val (runtime, release) = ImperativeRuntime.resource(FrozenTime.clock, PasswordHasher.Pbkdf2).allocated.unsafeRunSync()
    try {
      val service = new DeclarativeAccountService[PlaneSnapshot](new MemoryAccountStorage(FrozenTime.clock), () => snapshot, runtime, IndexingService.Haystack,
        IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true), BearerSecretPasswords.Accepted, DeclaredInstallation.Reconciled,
        AccountLifecycle.Unobserved)
      val called = new AtomicInteger
      val plane = new AccountPlane[PlaneSnapshot](service, AccountPlaneSettings[PlaneSnapshot](
        current = () => snapshot, origins = _ => policy, cookies = Cookies, cookieOrder = SecureAttribute.Last, respond = ponygirls.runtime.UebaHttp.projected,
        failureCode = _ => "unavailable", status = _ => Status.ServiceUnavailable, audit = _ => IO.unit,
        endSession = _ => { called.incrementAndGet(); throw new IllegalStateException("endSession called for a kept session") },
        clientAddress = _ => "client-a", admitted = _ => (), delivered = (response, _) => response, bodyTimeout = 30.seconds,
        retryAfterOn503 = true))
      service.install(snapshot).unsafeRunSync()
      val secret = DeclaredSignIn(service, "alice", Password, None).unsafeRunSync().session.secret
      val request = Request[IO](Method.GET, Uri.unsafeFromString("/api/account/v1/indexing"))
        .withHeaders(Headers(Header.Raw(CIString("Host"), Host), Header.Raw(CIString("Origin"), Origin), Header.Raw(CIString("Cookie"), "__Host-svc=" + secret)))
        .putHeaders("Accept" -> ponygirls.wire.Ueba.MediaType)
      val response = plane.routes.lift(request).getOrElse(fail("not an account route")).unsafeRunSync()
      assertEquals((response.status, called.get), (Status.Ok, 0))
    } finally release.unsafeRunSync()
  }
}
