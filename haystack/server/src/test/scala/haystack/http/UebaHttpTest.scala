package haystack.http

import cats.effect.IO
import cats.syntax.all.*
import haystack.api
import haystack.auth.{Auth, AuthFixtures}
import haystack.storage.{ContractSuite, MemoryStorageAdapter, TestSupport}
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import org.http4s.{Header, Headers, Method, Request, Response, Status, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.http4s.AccountWire
import ponygirls.retrieval.{ModelsPlane, ModelsWire}
import ponygirls.wire.Ueba

/** Raw wire cases, independent of the test clients' JSON projections. The storage count includes refused CAS
  * operations, not just new revisions: even recording a terminal outcome on a malformed request is a failure. */
final class UebaHttpTest extends ContractSuite {
  import AuthFixtures.*
  private val host = Header.Raw(CIString("Host"), "ts.test:8445")
  private val bearer = Header.Raw(CIString("Authorization"), "Bearer " + AliceToken)
  private val accept = ApiClient.accept
  private val content = ApiClient.contentType
  private def post(route: String, data: Array[Byte], media: Header.Raw*): Request[IO] =
    Request[IO](Method.POST, Uri.unsafeFromString("/api/v1/" + route)).withEntity(data).withHeaders(Headers(List(host, bearer) ++ media))
  private def empty(answer: Response[IO], status: Status): IO[Unit] = answer.body.compile.toVector.map { body =>
    assertEquals(answer.status, status)
    assertEquals(body, Vector.empty)
    assertEquals(answer.headers.get(CIString("Cache-Control")).map(_.head.value), Some("no-store"))
    assertEquals(answer.headers.get(CIString("Set-Cookie")), None)
  }
  private def binary(answer: Response[IO], status: Status): IO[Array[Byte]] = answer.body.compile.to(Array).map { bytes =>
    assertEquals(answer.status, status)
    assertEquals(answer.headers.headers.filter(_.name == content.name), List(content))
    assertEquals(answer.headers.get(CIString("Cache-Control")).map(_.head.value), Some("no-store"))
    assertEquals(answer.contentLength, Some(bytes.length.toLong))
    bytes
  }

  test("reject old and ambiguous clients before any put, then commit and replay one UEBA operation without rounding its document") { directory { dir =>
    val auth = Auth.load(config(dir))
    val key = "p:binary"
    val fields = """{"price":0.10,"id":9007199254740993,"other":1e2,"zero":-0,"title":"🐎"}"""
    val doc = TestSupport.doc(fields = fields)
    val value = api.PutRequest(key, api.DocumentPayload(doc), 0, UUID.fromString(TestSupport.requestId()))
    val bytes = Ueba.encode(api.PutRequest.codecUeba, value)
    val json = Wire.encode(api.PutRequest.codecJson, value).noSpaces.getBytes(UTF_8)
    val legacy = Header.Raw(content.name, "application/json")
    val put = post("put", bytes, accept, content)
    run(MemoryStorageAdapter.store.use { store => for {
      server <- ServerUnderTest.start(store, auth, imperative)
      ws <- WebSocketBuilder2[IO]
      send = server.http.routes(ws).orNotFound
      _ <- List("/api/versions", "/api/v1/health", "/api/v1/whoami").traverse_ { path =>
        send(Request[IO](Method.GET, Uri.unsafeFromString(path)).putHeaders(host, bearer)).flatMap(empty(_, Status.NotAcceptable))
      }
      _ <- List(post("put", json, legacy), post("put", bytes, content, accept, accept),
        post("put", bytes, content, Header.Raw(accept.name, "*/*")), post("put", bytes, content, Header.Raw(accept.name, "application/json")))
        .traverse_(send(_).flatMap(empty(_, Status.NotAcceptable)))
      _ <- List(post("put", json, accept, legacy), post("put", bytes, accept), post("put", bytes, accept, content, content),
        post("put", bytes, accept, Header.Raw(content.name, Ueba.MediaType + "; charset=utf-8")))
        .traverse_(send(_).flatMap(empty(_, Status.UnsupportedMediaType)))
      _ <- List(json, bytes.dropRight(1), bytes :+ 0.toByte, Array.emptyByteArray,
        Ueba.encode(api.PutRequest.codecUeba, value.copy(key = key + "\u0000")),
        Ueba.encode(api.PutRequest.codecUeba, value.copy(document = api.DocumentPayload(doc + "\u0000"))))
        .traverse_ { malformed => send(post("put", malformed, accept, content)).flatMap(binary(_, Status.BadRequest)).map { body =>
          val failure = Ueba.decode(api.Failure.codecUeba, body).fold(throw _, identity)
          assertEquals(failure.code, "bad-envelope")
          assert(!new String(body, UTF_8).contains(key))
        } }
      count <- store.recordedWrites
      _ = assertEquals(count, 0L)
      first <- send(put).flatMap(binary(_, Status.Ok))
      retried <- send(put).flatMap(binary(_, Status.Ok))
      receipt = Ueba.decode(api.PutResult.codecUeba, first).fold(throw _, identity)
      _ = assertEquals((receipt.key, receipt.revision, receipt.replayed), (key, 1, false))
      _ = assertEquals(Ueba.decode(api.PutResult.codecUeba, retried).fold(throw _, identity), receipt.copy(replayed = true))
      answer <- send(post("get", Ueba.encode(api.GetRequest.codecUeba, api.GetRequest(key, None)), accept, content)).flatMap(binary(_, Status.Ok))
      saved = Ueba.decode(api.Item.codecUeba, answer).fold(throw _, identity)
      _ = assertEquals(saved.document.json, TestSupport.op(key, document = doc).documentCanonical)
      committed <- store.recordedWrites
    } yield assertEquals(committed, 1L) })
  } }

  test("shared routes reject old clients and use their own typed failures even when Models is not mounted") { directory { dir =>
    val auth = Auth.load(passwordConfig(dir))
    val path = "/api/account/v1/login"
    val credentials = io.circe.Json.obj("login" -> io.circe.Json.fromString("alice"), "password" -> io.circe.Json.fromString(AlicePassword))
    val login = Request[IO](Method.POST, Uri.unsafeFromString(path)).putHeaders(host, Header.Raw(CIString("Origin"), Secure))
    val json = login.withEntity(credentials.noSpaces).putHeaders(Header.Raw(content.name, "application/json"))
    val bytes = AccountWire.encodeRequest("POST", path, credentials)
    val models = Request[IO](Method.GET, Uri.unsafeFromString(ModelsPlane.Root)).putHeaders(host)
    run(MemoryStorageAdapter.store.use { store => for {
      server <- ServerUnderTest.start(store, auth, imperative)
      ws <- WebSocketBuilder2[IO]
      send = server.http.routes(ws).orNotFound
      _ <- send(json).flatMap(empty(_, Status.NotAcceptable))
      _ <- send(json.putHeaders(accept)).flatMap(empty(_, Status.UnsupportedMediaType))
      invalid <- send(login.withEntity(bytes :+ 1.toByte).putHeaders(accept, content))
      _ = assertEquals(invalid.headers.get(CIString("Set-Cookie")), None)
      rejected <- binary(invalid, Status.BadRequest)
      error = AccountWire.decodeResponse("POST", path, invalid.status.code, rejected).fold(throw _, identity)
      _ = assertEquals(error.hcursor.downField("error").get[String]("code").toOption, Some("invalid"))
      signed <- send(login.withEntity(bytes).putHeaders(accept, content))
      _ = assert(signed.headers.get(CIString("Set-Cookie")).nonEmpty)
      result <- binary(signed, Status.Ok)
      view = AccountWire.decodeResponse("POST", path, signed.status.code, result).fold(throw _, identity)
      _ = assertEquals(view.hcursor.downField("user").get[String]("id").toOption, Some("alice"))
      _ <- send(models).flatMap(empty(_, Status.NotAcceptable))
      failure <- send(models.putHeaders(accept)).flatMap(binary(_, Status.NotFound))
      refused = ModelsWire.decodeResponse(ModelsPlane.Root, Status.NotFound.code, failure).fold(throw _, identity)
    } yield assertEquals(refused.hcursor.get[String]("code").toOption, Some("not-found")) })
  } }

  test("the bodyless logout cannot end a session without opt-in or with a body, including a stream of unknown length") { directory { dir =>
    val auth = Auth.load(passwordConfig(dir))
    run(MemoryStorageAdapter.store.use { store => for {
      server <- ServerUnderTest.start(store, auth, imperative)
      signed <- signIn(server.accounts, "alice", AlicePassword, None)
      ws <- WebSocketBuilder2[IO]
      send = server.http.routes(ws).orNotFound
      cookie = Header.Raw(CIString("Cookie"), "__Host-haystack=" + signed.session.secret)
      logout = Request[IO](Method.POST, Uri.unsafeFromString("/api/v1/logout")).putHeaders(host, cookie, Header.Raw(CIString("Origin"), Secure))
      _ <- send(logout).flatMap(empty(_, Status.NotAcceptable))
      _ <- send(logout.putHeaders(accept, content)).flatMap(empty(_, Status.UnsupportedMediaType))
      malformed <- send(logout.withBodyStream(fs2.Stream.emit(1.toByte)).putHeaders(accept)).flatMap(binary(_, Status.BadRequest))
      _ = assertEquals(Ueba.decode(api.Failure.codecUeba, malformed).fold(throw _, identity).code, "bad-envelope")
      who = Request[IO](Method.GET, Uri.unsafeFromString("/api/v1/whoami")).putHeaders(host, cookie, accept)
      _ <- send(who).flatMap(binary(_, Status.Ok))
      result <- send(logout.putHeaders(accept)).flatMap(binary(_, Status.Ok))
      _ = assert(Ueba.decode(api.Ack.codecUeba, result).fold(throw _, identity).ok)
      denied <- send(who).flatMap(binary(_, Status.Unauthorized))
    } yield assertEquals(Ueba.decode(api.Failure.codecUeba, denied).fold(throw _, identity).code, "unauthorized") })
  } }
}
