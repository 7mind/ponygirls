package ponygirls.auth.sso

import distage.ModuleDef
import io.circe.Json
import ponygirls.auth.boundary.{DigestReader, KeyFilePolicy}

/** What the kinds refuse of their settings, through the registry: each from settings valid but for one member, with
  * the member the fault names inside the provider's entry. No provider is called. */
final class ProviderSettingsSuite extends munit.FunSuite {
  import ProviderWorld.{name, text}
  import SignInConfigReason.*

  private val Secret = "/run/credentials/client-secret"
  private val Anchors = "/run/credentials/issuer-ca"
  private val Assertion = "/run/credentials/client-assertion"
  private val Tenant = "00000000-0000-4000-8000-000000000001"
  private val files = ProviderWorld.files(Secret -> "s3cret", "/run/credentials/spaced" -> "two words", Anchors -> "no certificate",
    "/nix/store/synthetic/client-secret" -> "s3cret")
  private lazy val world = ProviderWorld.mock(MemoryHosts(Map.empty), new ModuleDef {})
  override def afterAll(): Unit = world.close()

  private def load(kind: ProviderKindName, settings: Json, reader: DigestReader): Either[(String, SignInConfigReason), ProviderDescriptor] =
    world.providers.provider(name("acme"), kind, settings, reader).map(_.descriptor).left.map(fault => fault.member -> (fault.reason match {
      // Which members or values are known is the kind's wording; that the fault says so is the case.
      case Unknown(_) => Unknown(Vector.empty)
      case reason => reason
    }))
  private val unknown = Unknown(Vector.empty)
  private def refusals(kind: ProviderKindName, valid: Json, reader: DigestReader)(cases: (Json, String, SignInConfigReason)*)(using munit.Location): Unit = {
    assert(load(kind, valid, reader).isRight, s"the valid settings are refused: ${load(kind, valid, reader)}")
    cases.foreach { (change, member, reason) =>
      // `null` in a change removes the member, as an absent member and a null one are the same.
      assertEquals(load(kind, valid.deepMerge(change), reader).map(_ => ()), Left(member -> reason), change.noSpaces)
    }
  }
  private def member(name: String, value: Json): Json = Json.obj(name -> value)

  private val generic = Json.obj("issuer" -> text("https://issuer.example.org/realm"), "clientId" -> text("tool"), "clientSecretFile" -> text(Secret))

  test("oidc: the issuer, the endpoints, the client and its secret") {
    refusals(OidcKind.Name, generic, files)(
      (member("clientSecret", text("inline")), "settings.clientSecret", unknown),
      (member("issuer", Json.Null), "settings.issuer", Required),
      (member("issuer", Json.fromInt(1)), "settings.issuer", Malformed),
      (member("issuer", text("http://issuer.example.org")), "settings.issuer", Malformed),
      (member("issuer", text("https://issuer.example.org/")), "settings.issuer", Malformed),
      (member("issuer", text("https://issuer.example.org?realm=a")), "settings.issuer", Malformed),
      (member("issuer", text("https://issuer.example.org#a")), "settings.issuer", Malformed),
      (member("issuer", text("https://user@issuer.example.org")), "settings.issuer", Malformed),
      (member("issuer", text("https:///realm")), "settings.issuer", Malformed),
      (member("issuer", text("https://issuer.example.org/" + "r" * 229)), "settings.issuer", Malformed),
      (member("tenant", text(Tenant)), "settings.tenant", Forbidden),
      (member("clientId", Json.Null), "settings.clientId", Required),
      (member("clientId", text("")), "settings.clientId", Malformed),
      (member("clientAuthentication", text("mtls")), "settings.clientAuthentication", unknown),
      (member("clientSecretFile", Json.Null), "settings.clientSecretFile", Required),
      (member("clientSecretFile", text("credentials/client-secret")), "settings.clientSecretFile", Malformed),
      (member("clientSecretFile", text("/run/credentials/absent")), "settings.clientSecretFile", Unreadable),
      (member("clientSecretFile", text("/run/credentials/spaced")), "settings.clientSecretFile", Unreadable),
      (member("clientAssertionFile", text(Assertion)), "settings.clientAssertionFile", Forbidden),
      (member("clientAssertionAudience", text("api://exchange")), "settings.clientAssertionAudience", Forbidden),
      (member("endpoints", Json.obj("authorization" -> text("https://issuer.example.org/a"), "token" -> text("https://issuer.example.org/t"))), "settings.endpoints.jwks", Required),
      (member("endpoints", Json.obj("authorization" -> text("https://issuer.example.org/a"), "token" -> text("http://issuer.example.org/t"),
        "jwks" -> text("https://issuer.example.org/k"))), "settings.endpoints.token", Malformed),
      (member("endpoints", Json.obj("userinfo" -> text("https://issuer.example.org/u"))), "settings.endpoints.userinfo", unknown),
      (member("endpoints", text("https://issuer.example.org")), "settings.endpoints", Malformed),
      (member("caFile", text("/run/credentials/absent")), "settings.caFile", Unreadable),
      (member("caFile", text(Anchors)), "settings.caFile", Unreadable),
      (member("caFile", text("issuer-ca.pem")), "settings.caFile", Malformed))
    assertEquals(load(OidcKind.Name, text("oidc"), files).map(_ => ()), Left("settings" -> Malformed))
    assert(load(OidcKind.Name, generic.deepMerge(member("issuer", text("https://issuer.example.org/" + "r" * 228))), files).isRight, "an issuer of 255 characters")
  }

  test("oidc: scopes, authorization parameters, claims and asserted attributes") {
    refusals(OidcKind.Name, generic, files)(
      (member("scopes", Json.arr(text("profile"))), "settings.scopes", Malformed),
      (member("scopes", Json.arr(text("openid"), text("two words"))), "settings.scopes", Malformed),
      (member("scopes", Json.arr(text("openid"), text("openid"))), "settings.scopes", Duplicate),
      (member("scopes", text("openid")), "settings.scopes", Malformed),
      (member("authorizationParameters", Json.obj("prompt" -> Json.fromInt(1))), "settings.authorizationParameters", Malformed),
      (member("claims", Json.obj("login" -> text(""))), "settings.claims.login", Malformed),
      (member("claims", Json.obj("groups" -> text("groups"))), "settings.claims.groups", unknown),
      (member("asserted", Json.obj("member-of" -> text("groups"))), "settings.asserted", Malformed),
      (member("asserted", Json.obj("groups" -> Json.arr(text("groups")))), "settings.asserted", Malformed),
      (member("asserted", Json.fromFields(Vector.tabulate(17)(index => s"a$index" -> text("claim")))), "settings.asserted", OutOfRange))
    Vector("client_id", "redirect_uri", "response_type", "scope", "state", "nonce", "code_challenge", "code_challenge_method").foreach { reserved =>
      assertEquals(load(OidcKind.Name, generic.deepMerge(member("authorizationParameters", Json.obj(reserved -> text("x")))), files).map(_ => ()),
        Left(s"settings.authorizationParameters.$reserved" -> Forbidden))
    }
    assert(load(OidcKind.Name, generic.deepMerge(member("asserted", Json.fromFields(Vector.tabulate(16)(index => s"a$index" -> text("claim"))))), files).isRight, "16 attributes")
  }

  test("oidc: a preset fixes the issuer, the endpoints, the trust and what identifies a person") {
    val microsoft = Json.obj("preset" -> text("microsoft"), "tenant" -> text(Tenant), "clientId" -> text("tool"), "clientSecretFile" -> text(Secret))
    refusals(OidcKind.Name, microsoft, files)(
      (member("preset", text("acme")), "settings.preset", unknown),
      (member("tenant", Json.Null), "settings.tenant", Required),
      (member("tenant", text(Tenant.toUpperCase.replace('0', 'A'))), "settings.tenant", Malformed),
      (member("tenant", text("common")), "settings.tenant", Malformed),
      (member("issuer", text("https://issuer.example.org")), "settings.issuer", Forbidden),
      (member("endpoints", Json.obj()), "settings.endpoints", Forbidden),
      (member("caFile", text(Anchors)), "settings.caFile", Forbidden),
      (member("claims", Json.obj("subject" -> text("sub"))), "settings.claims.subject", Forbidden),
      (member("claims", Json.obj("scope" -> text("iss"))), "settings.claims.scope", Forbidden))
    refusals(OidcKind.Name, microsoft.deepMerge(Json.obj("preset" -> text("google"), "tenant" -> Json.Null)), files)(
      (member("tenant", text(Tenant)), "settings.tenant", Forbidden),
      (Json.obj("clientAuthentication" -> text("assertion"), "clientSecretFile" -> Json.Null, "clientAssertionFile" -> text(Assertion),
        "clientAssertionAudience" -> text("api://exchange")), "settings.clientAuthentication", Forbidden))
  }

  test("oidc: the members of a client's assertion, whose file a load does not open") {
    val asserting = Json.obj("issuer" -> text("https://issuer.example.org"), "clientId" -> text("tool"), "clientAuthentication" -> text("assertion"),
      "clientAssertionFile" -> text(Assertion), "clientAssertionAudience" -> text("api://exchange"))
    refusals(OidcKind.Name, asserting, files)(
      (member("clientSecretFile", text(Secret)), "settings.clientSecretFile", Forbidden),
      (member("clientAssertionFile", Json.Null), "settings.clientAssertionFile", Required),
      (member("clientAssertionFile", text("assertion")), "settings.clientAssertionFile", Malformed),
      (member("clientAssertionAudience", Json.Null), "settings.clientAssertionAudience", Required),
      (member("clientAssertionAudience", text("")), "settings.clientAssertionAudience", Malformed),
      (member("clientAssertionAudience", text("a" * 256)), "settings.clientAssertionAudience", Malformed))
    Vector(KeyFilePolicy.LiteralStorePrefix, KeyFilePolicy.NormalizedPath).foreach { policy =>
      val confined = files.within(policy)
      assert(load(OidcKind.Name, asserting, confined).isRight, "a runtime path is refused")
      assertEquals(load(OidcKind.Name, asserting.deepMerge(member("clientAssertionFile", text("/nix/store/synthetic/assertion"))), confined).map(_ => ()),
        Left("settings.clientAssertionFile" -> Malformed))
      assertEquals(load(OidcKind.Name, generic.deepMerge(member("clientSecretFile", text("/nix/store/synthetic/client-secret"))), confined).map(_ => ()),
        Left("settings.clientSecretFile" -> Malformed))
    }
  }

  test("oidc: the descriptor shows the public settings, and neither the secret, a path nor the audience of an assertion") {
    val descriptor = load(OidcKind.Name, Json.obj("preset" -> text("microsoft"), "tenant" -> text(Tenant), "clientId" -> text("tool"),
      "clientAuthentication" -> text("assertion"), "clientAssertionFile" -> text(Assertion), "clientAssertionAudience" -> text("api://exchange")), files)
      .fold(fault => fail(s"refused: $fault"), found => found)
    assertEquals(descriptor.settings.map(_.name), Vector("issuer", "clientId", "clientAuthentication", "preset", "tenant", "scopes", "asserted"))
    assertEquals(descriptor.assertable, Assertable.Attributes(Set("tenant", "groups", "roles").flatMap(AttributeName.parse)))
    val shown = load(OidcKind.Name, generic, files).fold(fault => fail(s"refused: $fault"), found => found).toString + descriptor.toString
    Vector("s3cret", Secret, Assertion, "api://exchange").foreach(hidden => assert(!shown.contains(hidden), hidden))
  }

  test("github: the client, its secret, and at most eight organisations, each a login and a numeric id") {
    val github = Json.obj("clientId" -> text("0123456789abcdef0123"), "clientSecretFile" -> text(Secret),
      "organisations" -> Json.arr(Json.obj("login" -> text("acme"), "id" -> Json.fromInt(1234567))))
    def organisations(entries: Json*): Json = member("organisations", Json.arr(entries*))
    def organisation(login: String, id: Json): Json = Json.obj("login" -> text(login), "id" -> id)
    refusals(GithubKind.Name, github, files)(
      (member("teams", Json.arr()), "settings.teams", unknown),
      (member("clientId", Json.Null), "settings.clientId", Required),
      (member("clientSecretFile", Json.Null), "settings.clientSecretFile", Required),
      (member("clientSecretFile", text("/run/credentials/absent")), "settings.clientSecretFile", Unreadable),
      (organisations(organisation("acme", Json.fromInt(1)), Json.obj("login" -> text("other"))), "settings.organisations[1].id", Required),
      (organisations(organisation("acme", Json.fromInt(0))), "settings.organisations[0].id", Malformed),
      (organisations(organisation("acme", text("1234567"))), "settings.organisations[0].id", Malformed),
      (organisations(organisation("acme/team", Json.fromInt(1))), "settings.organisations[0].login", Malformed),
      (organisations(organisation("acme", Json.fromInt(1)), organisation("Acme", Json.fromInt(2))), "settings.organisations", Duplicate),
      (organisations(Vector.tabulate(9)(index => organisation(s"org-$index", Json.fromInt(index + 1)))*), "settings.organisations", OutOfRange),
      (member("organisations", text("acme")), "settings.organisations", Malformed))
    val none = load(GithubKind.Name, github.deepMerge(member("organisations", Json.Null)), files).fold(fault => fail(s"refused: $fault"), found => found)
    assertEquals(none.assertable, Assertable.Values(Map(GithubKind.Organisation -> Set.empty)))
    val eight = organisations(Vector.tabulate(8)(index => organisation(s"org-$index", Json.fromInt(index + 1)))*)
    assertEquals(load(GithubKind.Name, github.deepMerge(eight), files).map(_.assertable),
      Right(Assertable.Values(Map(GithubKind.Organisation -> Set.tabulate(8)(index => s"org-$index")))))
  }
}
