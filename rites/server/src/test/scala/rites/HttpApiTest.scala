package rites

import cats.effect.{IO, unsafe}
import cats.effect.std.Semaphore
import fs2.Stream
import java.nio.file.Files
import org.http4s.{Header, Headers, Method, Request, RequestCookie, Response, Status, Uri}
import org.typelevel.ci.CIString
import ponygirls.wire.Ueba
import rites.api.*

final class HttpApiTest extends munit.FunSuite {
  private implicit val runtime: unsafe.IORuntime = unsafe.implicits.global
  private def fixture(secure: Boolean = false): (RitesStore, Config, HttpApi, Semaphore[IO]) = {
    val root = Files.createTempDirectory("rites-http"); val config = StoreFixture.config(root).copy(secureCookies = secure, allowedOrigin = if (secure) "https://rites.example.invalid" else "http://127.0.0.1:18448")
    val store = new MemoryStore(config, () => java.time.Instant.now()); store.initialize()
    val control = new ControlService(store, config, StoreFixture.vault, RuntimeModels(Nil), new CredentialLocks)
    (store, config, new HttpApi(config, control, store, logstage.IzLogger()), Semaphore[IO](2).unsafeRunSync())
  }
  private def request(method: Method, path: String, config: Config, body: Option[Array[Byte]], cookie: Option[String] = None, user: Option[String] = None, origin: Option[String] = None, accept: Option[String] = Some(Ueba.MediaType)): Request[IO] = {
    val headers = List("Origin" -> origin.getOrElse(config.allowedOrigin)) ++ accept.map("Accept" -> _) ++ user.map("X-Rites-User" -> _)
    val req = Request[IO](method, Uri.unsafeFromString(path), headers = Headers(headers.map((k, v) => org.http4s.Header.Raw(CIString(k), v))))
    val withCookie = cookie.fold(req)(secret => req.addCookie(RequestCookie(if (config.secureCookies) "__Host-rites_session" else "rites_session", secret)))
    body.fold(withCookie)(bytes => withCookie.withEntity(bytes).putHeaders(Header.Raw(CIString("Content-Type"), Ueba.MediaType)))
  }
  private def login(api: HttpApi, gate: Semaphore[IO], config: Config, staleCookie: Option[String] = None): Response[IO] = {
    val payload = Ueba.encode(LoginRequest.codecUeba, LoginRequest("owner", StoreFixture.plaintext))
    val req = request(Method.POST, "/api/login", config, Some(payload), staleCookie)
    api.routes(gate).orNotFound.run(req).unsafeRunSync()
  }
  test("success response and cookie converge UI with actual cookie principal") {
    val (store, config, api, gate) = fixture(); try {
      val cookie = login(api, gate, config).cookies.find(_.name == "rites_session").get.content
      val me = api.routes(gate).orNotFound.run(request(Method.GET, "/api/me", config, None, Some(cookie))).unsafeRunSync()
      assertEquals(me.status, Status.Ok); assertEquals(me.headers.get(CIString("X-Rites-User")).map(_.head.value), Some("owner"))
      assertEquals(me.headers.get(CIString("Content-Type")).map(_.head.value), Some(Ueba.MediaType))
      assertEquals(Ueba.decode(UserInfo.codecUeba, me.body.compile.to(Array).unsafeRunSync()).toOption, Some(UserInfo("owner", "owner")))
    } finally store.close()
  }
  test("secure cookies use host-only prefix") {
    val (store, config, api, gate) = fixture(true); try {
      val result = login(api, gate, config); assert(result.cookies.exists(cookie => cookie.name == "__Host-rites_session" && cookie.secure && cookie.httpOnly && cookie.path.contains("/")))
    } finally store.close()
  }
  test("stale cookie does not prevent password login recovery or logout clearing") {
    val (store, config, api, gate) = fixture(); try {
      val recovered = login(api, gate, config, Some("expired-cookie")); assertEquals(recovered.status, Status.Ok)
      val cleared = api.routes(gate).orNotFound.run(request(Method.POST, "/api/logout", config, None, Some("expired-cookie"))).unsafeRunSync()
      assertEquals(cleared.status, Status.Ok); assert(cleared.cookies.exists(_.maxAge.contains(0)))
    } finally store.close()
  }
  test("mutation requires expected principal and no secret is stored on late account switch") {
    val (store, config, api, gate) = fixture(); try {
      val cookie = login(api, gate, config).cookies.find(_.name == "rites_session").get.content
      val payload = Ueba.encode(SaveCredentialRequest.codecUeba, SaveCredentialRequest(None, "late fixture", ForgeKind.Gitlab, "git.example.invalid", "never-store", 0, CredentialMode.Token, None, None, None))
      val response = api.routes(gate).orNotFound.run(request(Method.PUT, "/api/credentials", config, Some(payload), Some(cookie), Some("another-user"))).unsafeRunSync()
      assertEquals(response.status, Status.Forbidden)
      assert(store.credentials(store.authenticate(cookie)).isEmpty)
      assert(!JsonSupport.encode(CredentialsResult.codecJson, CredentialsResult(store.credentials(store.login("owner", StoreFixture.plaintext, 3600)._1))).noSpaces.contains("never-store"))
    } finally store.close()
  }
  test("bad origin and invalid cookie preflight reject before consuming request body") {
    val (store, config, api, gate) = fixture(); try {
      val base = request(Method.POST, "/api/runs", config, None, Some("expired-cookie"), Some("owner"))
        .putHeaders(Header.Raw(CIString("Content-Type"), Ueba.MediaType))
        .withBodyStream(Stream.raiseError[IO](DomainError("body-consumed")))
      val app = api.routes(gate).orNotFound
      assertEquals(app.run(base.putHeaders(Header.Raw(CIString("Origin"), "http://attacker.example.invalid"))).unsafeRunSync().status, Status.Forbidden)
      assertEquals(app.run(base).unsafeRunSync().status, Status.Unauthorized)
    } finally store.close()
  }
  test("reject old clients and unsupported bodies before reading secrets or ending a session") {
    val (store, config, api, gate) = fixture(); try {
      val app = api.routes(gate).orNotFound
      def refused(req: Request[IO], status: Status): Unit = {
        val response = app.run(req).unsafeRunSync()
        assertEquals(response.status, status)
        assertEquals(response.headers.get(CIString("Cache-Control")).map(_.head.value), Some("no-store"))
        assert(response.body.compile.toList.unsafeRunSync().isEmpty)
        assert(response.cookies.isEmpty)
      }
      refused(request(Method.GET, "/api/version", config, None, accept = None), Status.NotAcceptable)
      val legacy = request(Method.POST, "/api/login", config, None, accept = Some("application/json"))
        .putHeaders(Header.Raw(CIString("Content-Type"), "application/json"))
        .withBodyStream(Stream.raiseError[IO](DomainError("body-consumed")))
      refused(legacy, Status.NotAcceptable)
      val optedIn = legacy.putHeaders(Header.Raw(CIString("Accept"), Ueba.MediaType))
      refused(optedIn, Status.UnsupportedMediaType)
      refused(optedIn.putHeaders(Header.Raw(CIString("Content-Type"), s"${Ueba.MediaType}; charset=utf-8")), Status.UnsupportedMediaType)
      refused(request(Method.POST, "/api/login", config, None), Status.UnsupportedMediaType)
      val cookie = login(api, gate, config).cookies.head.content
      val logout = request(Method.POST, "/api/logout", config, None, Some(cookie), Some("owner"))
      refused(logout.putHeaders(Header.Raw(CIString("Accept"), "*/*")), Status.NotAcceptable)
      refused(logout.putHeaders(Header.Raw(CIString("Content-Type"), Ueba.MediaType)), Status.UnsupportedMediaType)
      refused(logout.withBodyStream(Stream.emit(0.toByte)), Status.UnsupportedMediaType)
      assertEquals(store.authenticate(cookie).userId, "owner")
      val cleared = app.run(logout).unsafeRunSync()
      assertEquals(Ueba.decode(Ack.codecUeba, cleared.body.compile.to(Array).unsafeRunSync()).toOption, Some(Ack(true)))
      assertEquals(intercept[DomainError](store.authenticate(cookie)).code, "unauthorized")
    } finally store.close()
  }
  test("a mutation requires one bounded compact DTO and returns sanitized binary failures") {
    val (store, config, api, gate) = fixture(); try {
      val cookie = login(api, gate, config).cookies.head.content
      val save = SaveCredentialRequest(None, "Δ🐎", ForgeKind.Gitlab, "git.example.invalid", "private-token", 0, CredentialMode.Token, None, None, None)
      val payload = Ueba.encode(SaveCredentialRequest.codecUeba, save)
      val app = api.routes(gate).orNotFound
      def submit(bytes: Array[Byte]): Response[IO] = app.run(request(Method.PUT, "/api/credentials", config, Some(bytes), Some(cookie), Some("owner"))).unsafeRunSync()
      val json = JsonSupport.encode(SaveCredentialRequest.codecJson, save).noSpaces.getBytes(java.nio.charset.StandardCharsets.UTF_8)
      for (bytes <- List(json, payload.dropRight(1), payload ++ payload)) {
        val bad = submit(bytes)
        assertEquals(bad.status, Status.BadRequest)
        assertEquals(bad.headers.get(CIString("Content-Type")).map(_.head.value), Some(Ueba.MediaType))
        assertEquals(Ueba.decode(Failure.codecUeba, bad.body.compile.to(Array).unsafeRunSync()).toOption, Some(Failure("invalid")))
      }
      assertEquals(submit(new Array[Byte](config.maxBodyBytes + 1)).status, Status.PayloadTooLarge)
      assert(store.credentials(store.authenticate(cookie)).isEmpty)
      val saved = submit(payload)
      assertEquals(saved.status, Status.Ok)
      val bytes = saved.body.compile.to(Array).unsafeRunSync()
      assertEquals(Ueba.decode(CredentialResult.codecUeba, bytes).toOption.map(_.credential.name), Some(save.name))
      assert(!bytes.containsSlice(save.secret.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
    } finally store.close()
  }
}
