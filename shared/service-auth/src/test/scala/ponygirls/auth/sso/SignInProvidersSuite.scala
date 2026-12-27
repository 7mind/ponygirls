package ponygirls.auth.sso

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import distage.ModuleDef
import io.circe.{Json, JsonObject}
import java.nio.file.Files
import java.time.Instant
import ponygirls.auth.boundary.DigestReader

/** The registry: an instance for each provider name that outlives a reload, and the kinds a process has. */
final class SignInProvidersSuite extends munit.FunSuite {
  import ProviderWorld.{name, run, text}

  private val Issuer = "https://issuer.example.org"
  private val redirect = RedirectAddress("https://tool.example.org/api/account/v1/sso/acme/callback")
  private val ada = JsonObject("sub" -> text("u-17"))
  private val people = Json.obj("people" -> Json.arr(
    Json.obj("id" -> text("ada"), "scope" -> text("dummy.example.org"), "subject" -> text("1"), "login" -> text("ada"), "name" -> text("Ada Lovelace"),
      "email" -> text("ada@example.org"), "asserted" -> Json.obj("team" -> Json.arr(text("engines"), text("looms")), "site" -> text("north"))),
    Json.obj("id" -> text("grace"), "scope" -> text("dummy.example.org"), "subject" -> text("2"), "asserted" -> Json.obj("team" -> text("compilers")))))

  private def issued[A](body: (TestIssuer, ProviderWorld) => A): A = {
    val clock = new MovableClock(Instant.parse("2027-01-01T12:00:00Z"))
    val issuer = new TestIssuer(Issuer, clock, "tool", TestIssuer.Client.Basic("first-secret"), TestIssuer.key("key-1", 2048))
    val world = ProviderWorld.mock(MemoryHosts(Map("issuer.example.org" -> issuer)), ProviderWorld.clock(clock))
    try body(issuer, world) finally world.close()
  }
  private def signIn(issuer: TestIssuer, provider: IdentityProvider[ponygirls.runtime.CheckedIO], seed: String): Either[ProviderRefusal, String] = {
    val flow = ProviderWorld.flow(name("acme"), seed)
    run(provider.authorization(flow, redirect)).flatMap(address => run(provider.identify(flow, redirect, issuer.authorize(address, ada), None))).map(_.key.subject)
  }

  test("a load with the same settings and the same secret answers the held instance, whose keys are fetched once; a failed load leaves it held") {
    issued { (issuer, world) =>
      val settings = Json.obj("issuer" -> text(Issuer), "clientId" -> text("tool"), "clientSecretFile" -> text("/run/credentials/secret"))
      def load(settings: Json) = world.providers.provider(name("acme"), OidcKind.Name, settings, ProviderWorld.files("/run/credentials/secret" -> "first-secret"))
      val first = load(settings).fold(fault => fail(s"refused: $fault"), found => found)
      assertEquals(signIn(issuer, first, "one"), Right("u-17"))
      val again = load(settings).fold(fault => fail(s"refused: $fault"), found => found)
      assert(again eq first, "a reload built another instance")
      assertEquals(signIn(issuer, again, "two"), Right("u-17"))
      assertEquals(issuer.requests("/keys").size, 1)
      assert(load(settings.deepMerge(Json.obj("clientId" -> Json.Null))).isLeft)
      assert(world.providers.held(name("acme"), first.fingerprint).exists(_ eq first), "a refused load dropped the instance")
      assertEquals(world.providers.held(name("other"), first.fingerprint).map(_ => ()), None)
    }
  }

  test("a changed secret file or changed settings give a new instance, which alone is held; a changed assertion file does not") {
    val directory = Files.createTempDirectory("sign-in-providers-")
    val (secret, assertion) = (directory.resolve("secret"), directory.resolve("assertion"))
    try issued { (_, world) =>
      val bySecret = Json.obj("issuer" -> text(Issuer), "clientId" -> text("tool"), "clientSecretFile" -> text(secret.toString))
      def load(settings: Json) = world.providers.provider(name("acme"), OidcKind.Name, settings, DigestReader.Bounded).fold(fault => fail(s"refused: $fault"), found => found)
      Files.writeString(secret, "first-secret")
      val first = load(bySecret)
      Files.writeString(secret, "second-secret")
      val second = load(bySecret)
      assert(!(second eq first) && second.fingerprint != first.fingerprint, "a changed secret kept the instance")
      assertEquals(world.providers.held(name("acme"), first.fingerprint).map(_ => ()), None)
      assert(world.providers.held(name("acme"), second.fingerprint).exists(_ eq second))
      val third = load(bySecret.deepMerge(Json.obj("clientId" -> text("tool-2"))))
      assert(third.fingerprint != second.fingerprint && world.providers.held(name("acme"), third.fingerprint).exists(_ eq third), "changed settings kept the instance")

      val byAssertion = Json.obj("issuer" -> text(Issuer), "clientId" -> text("tool"), "clientAuthentication" -> text("assertion"),
        "clientAssertionFile" -> text(assertion.toString), "clientAssertionAudience" -> text("api://exchange"))
      val absent = load(byAssertion)
      Files.writeString(assertion, "h.c.first")
      val written = load(byAssertion)
      Files.writeString(assertion, "h.c.second")
      assert((written eq absent) && (load(byAssertion) eq absent), "a changed assertion file built another instance")
    } finally {
      Files.deleteIfExists(secret)
      Files.deleteIfExists(assertion)
      Files.delete(directory)
    }
  }

  test("the registry of a production command has no dummy kind: it refuses one as a kind it does not have, and the mock world builds it") {
    val files = ProviderWorld.files()
    val refused = IdentityProviders.resource.use(providers => IO(providers.kinds -> providers.provider(name("acme"), DummyKind.Name, people, files).map(_ => ()))).unsafeRunSync()
    assertEquals(refused, Vector(GithubKind.Name, OidcKind.Name) -> Left(SignInConfigFault("kind", SignInConfigReason.Unknown(Vector("github", "oidc")))))
    val real = ProviderWorld.real(new ModuleDef {})
    try assertEquals(real.providers.kinds, Vector(GithubKind.Name, OidcKind.Name)) finally real.close()
    val mock = ProviderWorld.mock(MemoryHosts(Map.empty), new ModuleDef {})
    try {
      assertEquals(mock.providers.kinds, Vector(DummyKind.Name, GithubKind.Name, OidcKind.Name))
      assert(mock.providers.provider(name("acme"), DummyKind.Name, people, files).isRight)
    } finally mock.close()
  }

  test("dummy: following the authorization address signs the first person in, another person's id as the code signs that person in, and an unknown code nobody") {
    val mock = ProviderWorld.mock(MemoryHosts(Map.empty), new ModuleDef {})
    try {
      val provider = mock.providers.provider(name("acme"), DummyKind.Name, people, ProviderWorld.files()).fold(fault => fail(s"refused: $fault"), found => found)
      val flow = ProviderWorld.flow(name("acme"), "one")
      val address = run(provider.authorization(flow, redirect)).fold(refusal => fail(s"refused: $refusal"), found => found)
      assertEquals(address.toString.takeWhile(_ != '?'), redirect.value)
      val callback = TlsHosts.query(address)
      assertEquals(callback.get("state"), Some(flow.state))
      def team(values: String*) = AttributeName.parse("team").get -> values.toSet
      assertEquals(run(provider.identify(flow, redirect, callback("code"), None)), Right(ExternalIdentity(IdentityKey(name("acme"), "dummy.example.org", "1"),
        IdentityDisplay(Some("ada"), Some("Ada Lovelace"), Some("ada@example.org")), Asserted(Map(team("engines", "looms"), AttributeName.parse("site").get -> Set("north"))))))
      assertEquals(run(provider.identify(flow, redirect, "grace", None)), Right(ExternalIdentity(IdentityKey(name("acme"), "dummy.example.org", "2"),
        IdentityDisplay(None, None, None), Asserted(Map(team("compilers"))))))
      assertEquals(run(provider.identify(flow, redirect, "nobody", None)), Left(ProviderRefusal.Rejected(ProviderCheck.Profile)))
      assertEquals(provider.descriptor.assertable, Assertable.Values(Map(team("engines", "looms", "compilers"), AttributeName.parse("site").get -> Set("north"))))
      assertEquals(provider.descriptor.scope, Some("dummy.example.org"))
      def refused(change: Json) = mock.providers.provider(name("acme"), DummyKind.Name, change, ProviderWorld.files()).left.map(fault => fault.member -> fault.reason).map(_ => ())
      assertEquals(refused(Json.obj("people" -> Json.arr())), Left("settings.people" -> SignInConfigReason.Required))
      assertEquals(refused(Json.obj("people" -> Json.fromValues(Vector("3", "4").map(subject => Json.obj("id" -> text("ada"), "scope" -> text("s"), "subject" -> text(subject)))))),
        Left("settings.people" -> SignInConfigReason.Duplicate))
      assertEquals(refused(Json.obj("people" -> Json.arr(Json.obj("id" -> text("ada"), "scope" -> text("s"), "subject" -> text(""))))),
        Left("settings.people[0].subject" -> SignInConfigReason.Malformed))
    } finally mock.close()
  }
}
