package ponygirls.auth.sso

import cats.effect.unsafe.implicits.global
import distage.ModuleDef
import io.circe.Json
import java.nio.charset.StandardCharsets.UTF_8
import ponygirls.runtime.CheckedIO

/** The kind `github` against `FakeGithub`: over the memory transport, and its first case also over the JDK's client. */
final class GithubProviderSuite extends munit.FunSuite {
  import FakeGithub.{Membership, Person}
  import ProviderCheck as Check
  import ProviderRefusal.{Rejected, Unavailable}
  import ProviderWorld.{name, run, text}

  private val ClientId = "0123456789abcdef0123"
  private val Secret = "github-client-secret"
  private val SecretFile = "/run/credentials/github-client-secret"
  private val files = ProviderWorld.files(SecretFile -> Secret)
  private val redirect = RedirectAddress("https://tool.example.org/api/account/v1/sso/github/callback")
  private val ada = Person(7654321L, "ada", Some("Ada Lovelace"), Some("ada@example.org"))
  private val AcmeId = 1234567L
  private def settings(organisations: (String, Long)*): Json = Json.obj("clientId" -> text(ClientId), "clientSecretFile" -> text(SecretFile),
    "organisations" -> Json.fromValues(organisations.map((login, id) => Json.obj("login" -> text(login), "id" -> Json.fromLong(id)))))
  private val acme = settings("acme" -> AcmeId)
  private def memberships(path: String): Boolean = path.startsWith("/user/memberships/")

  private final class Scene(val github: FakeGithub, val world: ProviderWorld) {
    def provider(settings: Json): IdentityProvider[CheckedIO] =
      world.providers.provider(name("github"), GithubKind.Name, settings, files).fold(fault => fail(s"refused: $fault"), found => found)
    val flow: Flow = ProviderWorld.flow(name("github"), "one")
    def signIn(provider: IdentityProvider[CheckedIO], person: Person): Either[ProviderRefusal, ExternalIdentity] =
      run(provider.authorization(flow, redirect)).flatMap(address => run(provider.identify(flow, redirect, github.authorize(address, person), None)))
    def asked(path: String => Boolean): Int = github.requests.count(request => path(request.url.getPath))
  }
  private def scene[A](body: Scene => A): A = {
    val github = new FakeGithub(ClientId, Secret)
    val world = ProviderWorld.mock(MemoryHosts(Map("github.com" -> github, "api.github.com" -> github)), new ModuleDef {})
    try body(new Scene(github, world)) finally world.close()
  }

  private def endToEnd(scene: Scene): Unit = {
    scene.github.memberships.put(ada.id -> "acme", Membership.State("active", AcmeId))
    val identity = scene.signIn(scene.provider(acme), ada).fold(refusal => fail(s"refused: $refusal"), found => found)
    assertEquals(identity.key, IdentityKey(name("github"), "github.com", "7654321"))
    assertEquals(identity.display, IdentityDisplay(Some("ada"), Some("Ada Lovelace"), Some("ada@example.org")))
    assertEquals(identity.asserted, Asserted(Map(GithubKind.Organisation -> Set("acme"))))
  }

  test("a sign-in end to end: the subject is the numeric id and not the login, and an active membership of the configured organisation is asserted") {
    scene(endToEnd)
  }

  test("a sign-in end to end over the JDK's client, with the kind pointed at a loopback TLS listener") {
    val (hosts, close) = TlsHosts.resource.allocated.unsafeRunSync()
    val github = new FakeGithub(ClientId, Secret)
    hosts.mount(github)
    val world = ProviderWorld.real(new ModuleDef {
      make[GithubEndpoints].fromValue(GithubEndpoints(hosts.url(""), hosts.url(""), Trust.Anchors(hosts.anchors)))
    })
    try endToEnd(new Scene(github, world)) finally {
      world.close()
      close.unsafeRunSync()
    }
  }

  test("the membership scope is asked for exactly when an organisation is configured, with the client, the state and the S256 challenge") {
    scene { scene =>
      // RFC 7636, appendix B.
      val flow = scene.flow.copy(verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
      def query(settings: Json) = run(scene.provider(settings).authorization(flow, redirect)).map { address =>
        assertEquals(address.toString.takeWhile(_ != '?'), "https://github.com/login/oauth/authorize")
        TlsHosts.query(address)
      }
      val plain = Map("client_id" -> ClientId, "redirect_uri" -> redirect.value, "state" -> flow.state,
        "code_challenge" -> "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", "code_challenge_method" -> "S256")
      assertEquals(query(settings()), Right(plain))
      assertEquals(query(acme), Right(plain + ("scope" -> "read:org")))
      assertEquals(scene.signIn(scene.provider(settings()), ada).map(_.asserted), Right(Asserted(Map.empty)))
      assertEquals(scene.asked(memberships), 0)
    }
  }

  test("a pending membership and no membership assert nothing and the sign-in goes on, for each organisation by itself") {
    scene { scene =>
      val provider = scene.provider(settings("acme" -> AcmeId, "widgets" -> 2222L, "gears" -> 3333L))
      scene.github.memberships.put(ada.id -> "acme", Membership.State("pending", AcmeId))
      scene.github.memberships.put(ada.id -> "gears", Membership.State("active", 3333L))
      assertEquals(scene.signIn(provider, ada).map(_.asserted), Right(Asserted(Map(GithubKind.Organisation -> Set("gears")))))
      scene.github.memberships.remove(ada.id -> "gears")
      assertEquals(scene.signIn(provider, ada).map(identity => identity.key.subject -> identity.asserted), Right("7654321" -> Asserted(Map.empty)))
    }
  }

  test("a membership answer that is neither yes nor no ends the sign-in: another status, another organisation's id, another state, a failure") {
    scene { scene =>
      val provider = scene.provider(settings("widgets" -> 2222L, "acme" -> AcmeId))
      scene.github.memberships.put(ada.id -> "widgets", Membership.State("active", 2222L))
      val neither = Vector(Membership.Status(401), Membership.Status(403), Membership.Status(429), Membership.Status(500), Membership.Status(302),
        Membership.Status(204), Membership.State("active", AcmeId + 1), Membership.State("pending", AcmeId + 1), Membership.State("suspended", AcmeId))
      neither.foreach { answer =>
        scene.github.memberships.put(ada.id -> "acme", answer)
        assertEquals(scene.signIn(provider, ada).map(_.asserted), Left(Unavailable), answer)
      }
      scene.github.memberships.put(ada.id -> "acme", Membership.State("active", AcmeId))
      scene.github.instead = { case "/user/memberships/orgs/acme" => ProviderResponse(200, Some("application/json"), "[]".getBytes(UTF_8)) }
      assertEquals(scene.signIn(provider, ada).map(_.asserted), Left(Unavailable), "no object")
      scene.github.instead = PartialFunction.empty
      assertEquals(scene.signIn(provider, ada).map(_.asserted), Right(Asserted(Map(GithubKind.Organisation -> Set("widgets", "acme")))))
    }
  }

  test("a token that was not granted the membership scope is rejected before any membership is asked") {
    scene { scene =>
      val provider = scene.provider(acme)
      scene.github.memberships.put(ada.id -> "acme", Membership.State("active", AcmeId))
      Vector("", "user:email", "read:organisation").foreach { granted =>
        scene.github.granting = Some(granted)
        assertEquals(scene.signIn(provider, ada).map(_.asserted), Left(Rejected(Check.Profile)), granted)
      }
      assertEquals(scene.asked(memberships), 0)
      scene.github.granting = Some("user:email,read:org")
      assertEquals(scene.signIn(provider, ada).map(_.asserted), Right(Asserted(Map(GithubKind.Organisation -> Set("acme")))))
      scene.github.granting = Some("")
      assertEquals(scene.signIn(scene.provider(settings()), ada).map(_.key.subject), Right("7654321"), "no organisation, no scope needed")
    }
  }

  test("a token answer that names no scope, with an organisation configured, is rejected and neither the profile nor a membership is asked") {
    scene { scene =>
      val provider = scene.provider(acme)
      scene.github.memberships.put(ada.id -> "acme", Membership.State("active", AcmeId))
      scene.github.instead = { case "/login/oauth/access_token" =>
        TestIssuer.json(200, Json.obj("access_token" -> text("gho_without-scope"), "token_type" -> text("bearer")))
      }
      assertEquals(scene.signIn(provider, ada).map(_.asserted), Left(Rejected(Check.Profile)))
      assertEquals(scene.asked(memberships) -> scene.asked(_ == "/user"), 0 -> 0)
    }
  }

  test("a refused code and a profile without a numeric id and a login are rejected; a failure of GitHub or of the transport at any call is unavailable") {
    scene { scene =>
      val provider = scene.provider(acme)
      scene.github.memberships.put(ada.id -> "acme", Membership.State("active", AcmeId))
      def instead(path: String, status: Int, body: Json): Unit = scene.github.instead = { case `path` => TestIssuer.json(status, body) }
      def result = scene.signIn(provider, ada).map(_.key.subject)

      val address = run(provider.authorization(scene.flow, redirect)).toOption.get
      val code = scene.github.authorize(address, ada)
      assertEquals(run(provider.identify(scene.flow, redirect, code, None)).map(_.key.subject), Right("7654321"))
      assertEquals(run(provider.identify(scene.flow, redirect, code, None)).map(_.key.subject), Left(Rejected(Check.Exchange)), "a code twice")
      val other = scene.flow.copy(verifier = scene.flow.verifier + "x")
      assertEquals(run(provider.identify(other, redirect, scene.github.authorize(address, ada), None)).map(_.key.subject), Left(Rejected(Check.Exchange)), "another verifier")
      instead("/login/oauth/access_token", 404, Json.obj())
      assertEquals(result, Left(Rejected(Check.Exchange)))

      Vector(Json.obj("id" -> text("7654321"), "login" -> text("ada")), Json.obj("id" -> Json.fromInt(0), "login" -> text("ada")),
        Json.obj("id" -> Json.fromDoubleOrNull(1.5), "login" -> text("ada")), Json.obj("id" -> Json.fromInt(7654321)), Json.arr()).foreach { profile =>
        instead("/user", 200, profile)
        assertEquals(result, Left(Rejected(Check.Profile)), profile.noSpaces)
      }
      instead("/user", 401, Json.obj())
      assertEquals(result, Left(Rejected(Check.Profile)))

      Vector("/login/oauth/access_token", "/user", "/user/memberships/orgs/acme").foreach { path =>
        instead(path, 502, Json.obj())
        assertEquals(result, Left(Unavailable), path)
      }
      scene.github.instead = PartialFunction.empty
      (1 to 3).foreach { call =>
        val address = run(provider.authorization(scene.flow, redirect)).toOption.get
        val code = scene.github.authorize(address, ada)
        val calls = scene.world.memory.requests.size
        scene.world.memory.observe(_ => if (scene.world.memory.requests.size == calls + call - 1) scene.world.memory.failNext(TransportFailure.Unreachable))
        assertEquals(run(provider.identify(scene.flow, redirect, code, None)).map(_.key.subject), Left(Unavailable), s"call $call")
      }
    }
  }

  test("the API is asked with the token as a bearer, and a printed request shows neither the secret, the code nor the token") {
    scene { scene =>
      scene.github.memberships.put(ada.id -> "acme", Membership.State("active", AcmeId))
      val provider = scene.provider(acme)
      assert(scene.signIn(provider, ada).isRight)
      val api = scene.github.requests.filter(_.url.getHost == "api.github.com")
      assertEquals(api.map(_.url.getPath), Vector("/user", "/user/memberships/orgs/acme"))
      api.foreach { request =>
        def header(name: String) = request.headers.collectFirst { case (key, value) if key.equalsIgnoreCase(name) => value }
        assertEquals(header("Authorization"), Some("Bearer gho_access-of-code-1"))
        assertEquals(header("Accept"), Some("application/vnd.github+json"))
      }
      val printed = scene.world.memory.requests.map(_.toString).mkString("\n") + provider.toString + provider.descriptor.toString
      Vector(Secret, SecretFile, "code-1", "gho_access-of-code-1", scene.flow.verifier).foreach(hidden => assert(!printed.contains(hidden), "printed"))
    }
  }
}
