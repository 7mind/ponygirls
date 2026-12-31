package ontology

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import cats.syntax.all.*
import io.circe.Json
import munit.FunSuite
import ontology.api.*
import ontology.domain.Fault
import ontology.http.{CompiledToolSchemas, HttpApi, Mcp}
import org.http4s.*
import org.typelevel.ci.CIString
import ponygirls.wire.Ueba
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import java.time.Clock
import java.util.Base64

final class HttpApiSuite extends FunSuite {
  private val runtime = IORuntime.builder().build()
  override def afterAll(): Unit = runtime.shutdown()
  private def token(n: Int): String = Base64.getUrlEncoder.withoutPadding().encodeToString(Array.fill[Byte](32)(n.toByte))
  private val agentToken = token(1)
  private val humanToken = token(2)
  private val origin = "https://ontology.example"
  private val agent = CredentialConfig("agent", Actor("worker", ActorKind.Agent), Set("owned"), Set(Capability.Read, Capability.Mutate), Path.of("/fixture/agent"))
  private val human = CredentialConfig("human", Actor("viewer", ActorKind.Human), Set("owned"), Set(Capability.Read, Capability.Review), Path.of("/fixture/human"))
  private def authentication(): Auth = new Auth(AuthConfig(origin, false, List(agent, human), 60L, 10), new CredentialDigests {
    def read(config: CredentialConfig): String = Digests.text(if (config.id == "agent") agentToken else humanToken)
  }, new RandomSessionSecrets(new java.security.SecureRandom()), Clock.systemUTC())
  private final class Service extends OntologyService {
    var reads = 0
    private def unused[A]: IO[A] = IO.raiseError(Fault("test-unexpected", "unexpected test route"))
    var calls = List.empty[ServiceCall]
    var reviews = List.empty[ReviewCall]
    def read(p: ServiceCall, r: ReadRequest): IO[ReadResult] = IO { p.principal.require(r.scope, Capability.Read); calls = calls :+ p; reads += 1; ReadResult(r.scope, 0L, Nil, None) }
    def find(p: ServiceCall, r: FindRequest): IO[FindResult] = unused
    def limits(p: ServiceCall): IO[QueryLimitsResult] = IO.pure(QueryLimitsResult(100))
    def scopes(p: ServiceCall): IO[ScopesResult] = IO.pure(ScopesResult(Nil))
    def sources(p: ServiceCall, r: SourceRequest): IO[SourceResult] = unused
    def status(p: ServiceCall, r: ScopeRequest): IO[CurationStatus] = unused
    def present(p: ReviewCall, r: PresentRequest): IO[Presentation] = IO { reviews = reviews :+ p } *> unused
    def judge(p: ReviewCall, r: JudgmentRequest): IO[Judgment] = unused
    def judgments(p: ServiceCall, r: ScopeRequest): IO[JudgmentsResult] = unused
    def apply(p: ServiceCall, r: ApplyRequest): IO[ApplyResult] = unused
    def ingest(p: ServiceCall, r: IngestRequest): IO[IngestResult] = unused
    def capsule(p: ServiceCall, r: CapsuleRequest): IO[Capsule] = unused
    def delivery(p: ServiceCall, r: DeliveryRequest): IO[DeliveryReceipt] = unused
  }
  private def application(service: Service): HttpApp[IO] = {
    val schemas = new CompiledToolSchemas
    new HttpApi(authentication(), service, new Mcp(service, schemas), None, logstage.IzLogger(), () => java.util.UUID.randomUUID()).routes.orNotFound
  }
  private def request(path: String, token: Option[String]): Request[IO] = {
    val headers = List(Header.Raw(CIString("Host"), "ontology.example"), Header.Raw(CIString("Origin"), origin), Header.Raw(CIString("X-Ontology-Version"), "0.1.0")) ++
      token.toList.map(t => Header.Raw(CIString("Authorization"), "Bearer " + t))
    Request[IO](uri = Uri.unsafeFromString(path), headers = Headers(headers))
  }
  private def run[A](value: IO[A]): A = value.unsafeRunSync()(runtime)
  private def readPayload(scope: String): ReadRequest = ReadRequest(scope, ReadView.Current, Nil, None, 10)
  private def read(scope: String): Request[IO] = TestHttp.post(request("/api/v1/read", Some(agentToken)), ReadRequest.codecUeba, readPayload(scope))
  private def refused(response: Response[IO], status: Status): Unit = {
    assertEquals(response.status, status)
    assertEquals(run(response.body.compile.toList), List.empty[Byte])
    assert(response.headers.headers.exists(h => h.name == CIString("Cache-Control") && h.value.contains("no-store")))
    assert(!response.headers.headers.exists(_.name == CIString("Set-Cookie")))
  }

  test("current typed read carries authenticated identity and scope") {
    val service = new Service
    val response = run(application(service)(read("owned")))
    assertEquals(response.status, Status.Ok)
    assertEquals(service.reads, 1)
    val result = run(TestHttp.decode(response, ReadResult.codecUeba))
    assertEquals(result.scope, "owned")
  }
  test("old Accept and Content-Type values are refused before service or login effects") {
    val service = new Service; val app = application(service)
    val login = TestHttp.post(request("/api/v1/login", None), LoginRequest.codecUeba, LoginRequest(humanToken))
    val versions = request("/api/v1/versions", None).removeHeader(CIString("X-Ontology-Version"))
    val versionResult = run(TestHttp.decode(run(app(TestHttp.accept(versions))), VersionInfo.codecUeba))
    assert(versionResult.supported.contains(versionResult.current))
    for (base <- List(read("owned"), login, TestHttp.accept(versions))) {
      val missing = base.removeHeader(CIString("Accept"))
      refused(run(app(missing)), Status.NotAcceptable)
      for (accept <- List("*/*", "application/json", Ueba.MediaType + ", application/json"))
        refused(run(app(base.putHeaders(Header.Raw(CIString("Accept"), accept)))), Status.NotAcceptable)
      refused(run(app(base.withHeaders(Headers(base.headers.headers :+ Header.Raw(CIString("Accept"), Ueba.MediaType))))), Status.NotAcceptable)
    }
    for (base <- List(read("owned"), login)) {
      refused(run(app(base.removeHeader(CIString("Content-Type")))), Status.UnsupportedMediaType)
      for (media <- List("application/json", "application/json; charset=utf-8", Ueba.MediaType + "; charset=utf-8"))
        refused(run(app(base.putHeaders(Header.Raw(CIString("Content-Type"), media)))), Status.UnsupportedMediaType)
      refused(run(app(base.withHeaders(Headers(base.headers.headers :+ Header.Raw(CIString("Content-Type"), Ueba.MediaType))))), Status.UnsupportedMediaType)
      refused(run(app(base.putHeaders(Header.Raw(CIString("Content-Encoding"), "gzip")))), Status.UnsupportedMediaType)
    }
    assertEquals(service.reads, 0)
  }
  test("JSON disguised as UEBA, malformed Unicode, NUL and truncated messages fail before dispatch") {
    val service = new Service; val app = application(service)
    val bytes = Ueba.encode(ReadRequest.codecUeba, readPayload("owned"))
    val invalidUtf8 = bytes.updated(bytes.indexOf('o'.toByte), 0xff.toByte)
    val nul = Ueba.encode(ReadRequest.codecUeba, readPayload("owned").copy(cursor = Some("bad\u0000cursor")))
    val old = Wire.encode(ReadRequest.codecJson, readPayload("owned")).noSpaces.getBytes(UTF_8)
    List(bytes.dropRight(1), invalidUtf8, nul, old).foreach { payload =>
      val response = run(app(read("owned").withEntity(payload).putHeaders(Header.Raw(CIString("Content-Type"), Ueba.MediaType))))
      assertEquals(response.status, Status.BadRequest)
      assertEquals(run(TestHttp.decode(response, Failure.codecUeba)).code, "bad-envelope")
    }
    assertEquals(service.reads, 0)
  }
  test("wrong scope and caller-supplied identity cannot reach a successful read") {
    val service = new Service; val app = application(service)
    val denied = run(app(read("other")))
    assertEquals(denied.status, Status.Forbidden)
    assertEquals(run(TestHttp.decode(denied, Failure.codecUeba)).code, "forbidden")
    val extra = Ueba.encode(ReadRequest.codecUeba, readPayload("owned")) ++ Ueba.encode(Actor.codecUeba, human.actor)
    val malformed = run(app(read("owned").withEntity(extra).putHeaders(Header.Raw(CIString("Content-Type"), Ueba.MediaType))))
    assertEquals(malformed.status, Status.BadRequest)
    assertEquals(service.reads, 0)
  }
  test("future, absent and duplicate domain-version headers are rejected") {
    val service = new Service; val app = application(service)
    val base = read("owned")
    val without = base.headers.headers.filterNot(_.name == CIString("X-Ontology-Version"))
    List(List.empty[String], List("9.0.0"), List("0.1.0", "0.1.0")).foreach { versions =>
      val headers = Headers(without ++ versions.map(Header.Raw(CIString("X-Ontology-Version"), _)))
      assertEquals(run(app(base.withHeaders(headers))).status, Status.BadRequest)
    }
    assertEquals(service.reads, 0)
  }
  test("Human bearer is not a browser presentation request") {
    val body = TestHttp.post(request("/api/v1/present", Some(humanToken)), PresentRequest.codecUeba, PresentRequest("owned", Nil, 0L))
    val response = run(application(new Service)(body))
    assertEquals(response.status, Status.Forbidden)
  }
  test("REST ingress creates server request identities rather than adopting client headers") {
    val service = new Service; val app = application(service)
    val supplied = java.util.UUID.randomUUID()
    val input = read("owned")
      .putHeaders(Header.Raw(CIString("X-Request-ID"), supplied.toString))
    assertEquals(run(app(input)).status, Status.Ok)
    assertEquals(run(app(input)).status, Status.Ok)
    assertEquals(service.calls.size, 2)
    assert(service.calls.map(_.ingress.hostRequestId).distinct.size == 2)
    service.calls.foreach { call =>
      assert(call.ingress.hostRequestId != supplied)
      assertEquals(call.ingress.transport, RequestTransport.Bearer)
      assertEquals(call.ingress.operation, "/api/v1/read")
      assertEquals(call.principal.actor, agent.actor)
    }
  }
  test("MCP tool service calls retain revalidated bearer ingress") {
    val service = new Service
    val body = Json.obj("jsonrpc" -> Json.fromString("2.0"), "id" -> Json.fromInt(1), "method" -> Json.fromString("tools/call"),
      "params" -> Json.obj("name" -> Json.fromString("graph_read"), "arguments" -> Wire.encode(ReadRequest.codecJson, readPayload("owned"))))
    val req = TestHttp.mcp(request("/mcp", Some(agentToken)), body)
      .putHeaders(Header.Raw(CIString("Content-Type"), "application/json; charset=utf-8"))
    assertEquals(run(application(service)(req)).status, Status.Ok)
    assertEquals(service.calls.size, 1)
    assertEquals(service.calls.head.ingress.transport, RequestTransport.Bearer)
    assertEquals(service.calls.head.ingress.operation, "/mcp")
  }
  test("logged-in Human presentation passes a typed cookie review call to the service") {
    val service = new Service; val app = application(service)
    val login = TestHttp.post(request("/api/v1/login", None), LoginRequest.codecUeba, LoginRequest(humanToken))
    val session = run(app(login))
    assertEquals(session.status, Status.Ok)
    val cookie = session.headers.headers.find(_.name == CIString("Set-Cookie")).get.value.takeWhile(_ != ';')
    val present = TestHttp.post(request("/api/v1/present", None), PresentRequest.codecUeba, PresentRequest("owned", Nil, 0L))
      .putHeaders(Header.Raw(CIString("Cookie"), cookie), Header.Raw(CIString("X-Ontology-Actor"), human.actor.id))
    val missingActor = present.withHeaders(Headers(present.headers.headers.filterNot(_.name == CIString("X-Ontology-Actor"))))
    assertEquals(run(app(missingActor)).status, Status.Forbidden)
    assertEquals(service.reviews.size, 0)
    assertEquals(run(app(present)).status, Status.BadRequest)
    assertEquals(service.reviews.size, 1)
    assertEquals(service.reviews.head.ingress.transport, RequestTransport.Cookie)
    assertEquals(service.reviews.head.principal.actor, human.actor)
    assertEquals(service.reviews.head.scope, "owned")
  }
  test("MCP rejects even unrelated cookies") {
    val body = Json.obj("jsonrpc" -> Json.fromString("2.0"), "id" -> Json.fromInt(1), "method" -> Json.fromString("tools/list"))
    val req = TestHttp.mcp(request("/mcp", Some(agentToken)), body).putHeaders(Header.Raw(CIString("Cookie"), "unrelated=value"))
    assertEquals(run(application(new Service)(req)).status, Status.Unauthorized)
  }
}
