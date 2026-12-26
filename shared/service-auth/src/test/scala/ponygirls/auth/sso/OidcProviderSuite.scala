package ponygirls.auth.sso

import cats.effect.unsafe.implicits.global
import distage.ModuleDef
import io.circe.{Json, JsonObject}
import java.net.URI
import java.nio.charset.StandardCharsets.{ISO_8859_1, UTF_8}
import java.nio.file.{Files, Path}
import java.time.{Clock, Duration, Instant}
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.boundary.DigestReader
import ponygirls.runtime.CheckedIO
import scala.jdk.CollectionConverters.*

/** The kind `oidc` against `TestIssuer`: over the memory transport under a controlled clock, and its first case also
  * over the JDK's client against a loopback TLS listener. */
final class OidcProviderSuite extends munit.FunSuite {
  import ProviderCheck as Check
  import ProviderRefusal.{Rejected, Unavailable}
  import ProviderWorld.{name, run, text}
  import TestIssuer.{Client, Signing}

  private val start = Instant.parse("2027-01-01T12:00:00Z")
  private val Issuer = "https://issuer.example.org/realms/acme"
  private val ClientId = "tool client:1"
  private val Secret = "s3cret/with+odd:chars&more%41"
  private val SecretFile = "/run/credentials/oidc-client-secret"
  private val redirect = RedirectAddress("https://tool.example.org/api/account/v1/sso/acme/callback")
  private lazy val keyOne = TestIssuer.key("key-1", 2048)
  private lazy val keyTwo = TestIssuer.key("key-2", 2048)
  private lazy val keyThree = TestIssuer.key("key-3", 2048)
  private lazy val weak = TestIssuer.key("weak", 1024)
  private val ada = JsonObject("sub" -> text("u-17"), "preferred_username" -> text("ada"), "name" -> text("Ada Lovelace"),
    "email" -> text("ada@example.org"), "groups" -> Json.arr(text("staff"), text("ops")), "department" -> text("engines"))
  private def generic(more: (String, Json)*): Json =
    Json.obj((Vector("issuer" -> text(Issuer), "clientId" -> text(ClientId), "clientSecretFile" -> text(SecretFile)) ++ more)*)
  private val asserting = "asserted" -> Json.obj("groups" -> text("groups"), "dept" -> text("department"), "absent" -> text("no_such_claim"))
  private def attribute(text: String): AttributeName = AttributeName.parse(text).get

  private final class Scene(val clock: MovableClock, val issuer: TestIssuer, val world: ProviderWorld, val files: DigestReader) {
    def provider(settings: Json): IdentityProvider[CheckedIO] =
      world.providers.provider(name("acme"), OidcKind.Name, settings, files).fold(fault => fail(s"refused: $fault"), identity)
    def flow(seed: String): Flow = ProviderWorld.flow(name("acme"), seed)
    /** One sign-in of `person`, the browser's part played here: the authorization address, the issuer's code, the callback. */
    def signIn(provider: IdentityProvider[CheckedIO], seed: String, person: JsonObject): Either[ProviderRefusal, ExternalIdentity] =
      run(provider.authorization(flow(seed), redirect)).flatMap(address => run(provider.identify(flow(seed), redirect, issuer.authorize(address, person), None)))
    def claims(change: JsonObject => JsonObject): Unit = issuer.forged = issuer.forged.copy(claims = change)
    def header(change: JsonObject => JsonObject): Unit = issuer.forged = issuer.forged.copy(header = change)
    def honest(): Unit = {
      issuer.forged = TestIssuer.Forged(identity, identity, Signing.Own)
      issuer.answer = Json.fromJsonObject
      issuer.instead = PartialFunction.empty
      issuer.published = identity
      issuer.discovery = identity
    }
  }
  private def scene[A](address: String, client: Client, files: DigestReader)(body: Scene => A): A = {
    val clock = new MovableClock(start)
    val issuer = new TestIssuer(address, clock, ClientId, client, keyOne)
    val world = ProviderWorld.mock(MemoryHosts(Map(URI.create(address).getAuthority -> issuer)), ProviderWorld.clock(clock))
    try body(new Scene(clock, issuer, world, files)) finally world.close()
  }
  private def scene[A](body: Scene => A): A = scene(Issuer, Client.Basic(Secret), ProviderWorld.files(SecretFile -> Secret))(body)

  /** The sign-in of `person` under each fault in turn ends with `expected`, and an honest sign-in after it succeeds. Before each fault
    * what the provider fetched has passed its lifetime, so that the fault is what it fetches. */
  private def refusing(expected: ProviderRefusal, settings: Json, person: JsonObject)(faults: (String, Scene => Unit)*)(using munit.Location): Unit = scene { scene =>
    val provider = scene.provider(settings)
    faults.foreach { (clue, fault) =>
      scene.clock.advance(OidcProvider.KeysLifetime)
      fault(scene)
      assertEquals(scene.signIn(provider, "s", person).map(_.key.subject), Left(expected), clue)
      scene.honest()
      // Past the pause after which a key that was not known is asked for again.
      scene.clock.advance(OidcProvider.KeyRefreshPause)
      assertEquals(scene.signIn(provider, "s", person).map(_.key.subject), Right("u-17"), s"after: $clue")
    }
  }
  private def refused(expected: ProviderRefusal, settings: Json)(faults: (String, Scene => Unit)*)(using munit.Location): Unit =
    refusing(expected, settings, ada)(faults*)
  private def set(claim: String, value: Json): Scene => Unit = _.claims(_.add(claim, value))
  private def seconds(scene: Scene, offset: Long): Json = Json.fromLong(scene.clock.instant().getEpochSecond + offset)

  private def endToEnd(scene: Scene, settings: Json): Unit = {
    val provider = scene.provider(settings)
    val identity = scene.signIn(provider, "one", ada).fold(refusal => fail(s"refused: $refusal"), found => found)
    assertEquals(identity.key, IdentityKey(name("acme"), scene.issuer.issuer, "u-17"))
    assertEquals(identity.display, IdentityDisplay(Some("ada"), Some("Ada Lovelace"), Some("ada@example.org")))
    assertEquals(identity.asserted, Asserted(Map(attribute("groups") -> Set("staff", "ops"), attribute("dept") -> Set("engines"))))
  }

  test("a sign-in end to end gives the identity of the token: the issuer and the subject, the display claims, a list and a string asserted and an absent claim not") {
    scene(endToEnd(_, generic(asserting)))
  }

  test("a sign-in end to end over the JDK's client, against an issuer on a loopback TLS listener trusted by a file of anchors") {
    val (hosts, close) = TlsHosts.resource.allocated.unsafeRunSync()
    val world = ProviderWorld.real(new ModuleDef {})
    try {
      val address = s"https://${hosts.authority}/realms/acme"
      val issuer = new TestIssuer(address, Clock.systemUTC(), ClientId, Client.Basic(Secret), keyOne)
      hosts.mount(issuer)
      val files = ProviderWorld.files(SecretFile -> Secret, "/run/credentials/issuer-ca" -> hosts.anchors)
      endToEnd(new Scene(new MovableClock(start), issuer, world, files),
        Json.obj("issuer" -> text(address), "clientId" -> text(ClientId), "clientSecretFile" -> text(SecretFile), "caFile" -> text("/run/credentials/issuer-ca"), asserting))
    } finally {
      world.close()
      close.unsafeRunSync()
    }
  }

  test("the authorization address asks for a code with the client, the redirect address, the scopes, the state, the nonce and the S256 challenge, then the configured parameters") {
    scene { scene =>
      val provider = scene.provider(generic("scopes" -> Json.arr(text("openid"), text("groups")),
        "authorizationParameters" -> Json.obj("prompt" -> text("select_account"), "domain_hint" -> text("example.org"))))
      // RFC 7636, appendix B.
      val flow = scene.flow("one").copy(verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk")
      val address = run(provider.authorization(flow, redirect)).fold(refusal => fail(s"refused: $refusal"), found => found)
      assertEquals(address.toString.takeWhile(_ != '?'), Issuer + "/authorize")
      assertEquals(address.getRawQuery.split('&').toVector.map(_.takeWhile(_ != '=')), Vector("response_type", "client_id", "redirect_uri", "scope", "state", "nonce",
        "code_challenge", "code_challenge_method", "prompt", "domain_hint"))
      assertEquals(TlsHosts.query(address), Map("response_type" -> "code", "client_id" -> ClientId, "redirect_uri" -> redirect.value, "scope" -> "openid groups",
        "state" -> flow.state, "nonce" -> flow.nonce, "code_challenge" -> "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", "code_challenge_method" -> "S256",
        "prompt" -> "select_account", "domain_hint" -> "example.org"))
    }
  }

  test("discovery: a document of another issuer, without RS256, with an endpoint that is no https URL or without one is rejected and not kept") {
    scene { scene =>
      val provider = scene.provider(generic())
      def authorization = run(provider.authorization(scene.flow("one"), redirect)).map(_ => ())
      Vector[(String, JsonObject => JsonObject)](
        "issuer" -> (_.add("issuer", text(Issuer + "/"))),
        "algorithms" -> (_.add("id_token_signing_alg_values_supported", Json.arr(text("ES256")))),
        "algorithms that are no list" -> (_.add("id_token_signing_alg_values_supported", text("RS256"))),
        "http" -> (_.add("token_endpoint", text("http://issuer.example.org/token"))),
        "query" -> (_.add("authorization_endpoint", text(Issuer + "/authorize?tenant=1"))),
        "user information" -> (_.add("jwks_uri", text("https://user@issuer.example.org/keys"))),
        "no key set" -> (_.remove("jwks_uri"))).foreach { (clue, change) =>
        scene.issuer.discovery = change
        assertEquals(authorization, Left(Rejected(Check.Discovery)), clue)
      }
      scene.issuer.discovery = identity
      scene.issuer.instead = { case "/.well-known/openid-configuration" => TestIssuer.json(404, Json.obj()) }
      assertEquals(authorization, Left(Rejected(Check.Discovery)))
      scene.issuer.instead = { case "/.well-known/openid-configuration" => TestIssuer.json(503, Json.obj()) }
      assertEquals(authorization, Left(Unavailable))
      scene.world.memory.failNext(TransportFailure.TimedOut)
      assertEquals(authorization, Left(Unavailable))
      scene.honest()
      val asked = scene.issuer.requests("/.well-known/openid-configuration").size
      scene.issuer.discovery = _.remove("id_token_signing_alg_values_supported")
      assertEquals(authorization, Right(()))
      assertEquals(scene.issuer.requests("/.well-known/openid-configuration").size, asked + 1)
    }
  }

  test("configured endpoints are used and no discovery document is asked for") {
    scene { scene =>
      val provider = scene.provider(generic("endpoints" -> Json.obj("authorization" -> text(Issuer + "/authorize"), "token" -> text(Issuer + "/token"),
        "jwks" -> text(Issuer + "/keys"))))
      assertEquals(scene.signIn(provider, "one", ada).map(_.key.subject), Right("u-17"))
      assertEquals(scene.issuer.requests("/.well-known/openid-configuration").size, 0)
    }
  }

  test("the code exchange: a refusal of the token endpoint and an answer without an ID token are rejected; its failure and a failure of the transport are unavailable") {
    refused(Rejected(Check.Exchange), generic())(
      "400" -> (_.issuer.instead = { case "/token" => TestIssuer.json(400, Json.obj("error" -> text("invalid_grant"))) }),
      "302" -> (_.issuer.instead = { case "/token" => ProviderResponse(302, None, "https://issuer.example.org/elsewhere".getBytes(UTF_8)) }),
      "no token" -> (_.issuer.answer = answer => Json.fromJsonObject(answer.remove("id_token"))),
      "a token that is no string" -> (_.issuer.answer = answer => Json.fromJsonObject(answer.add("id_token", Json.obj()))),
      "no object" -> (_.issuer.answer = _ => Json.arr()),
      "no JSON" -> (_.issuer.instead = { case "/token" => ProviderResponse(200, Some("text/html"), "<html>".getBytes(UTF_8)) }))
    refused(Unavailable, generic())(
      "500" -> (_.issuer.instead = { case "/token" => TestIssuer.json(500, Json.obj()) }),
      "oversize" -> (_.issuer.instead = { case "/token" => ProviderResponse(200, None, new Array[Byte](TransportBounds.Production.body + 1)) }),
      "key set 503" -> (_.issuer.instead = { case "/keys" => TestIssuer.json(503, Json.obj()) }))
  }

  test("a code is exchanged once, and only with the verifier of the flow that asked for it") {
    scene { scene =>
      val provider = scene.provider(generic())
      val flow = scene.flow("one")
      def code() = scene.issuer.authorize(run(provider.authorization(flow, redirect)).toOption.get, ada)
      val once = code()
      assertEquals(run(provider.identify(flow, redirect, once, None)).map(_.key.subject), Right("u-17"))
      assertEquals(run(provider.identify(flow, redirect, once, None)).map(_.key.subject), Left(Rejected(Check.Exchange)))
      assertEquals(run(provider.identify(flow.copy(verifier = flow.verifier + "x"), redirect, code(), None)).map(_.key.subject), Left(Rejected(Check.Exchange)))
      assertEquals(run(provider.identify(flow, RedirectAddress(redirect.value + "/other"), code(), None)).map(_.key.subject), Left(Rejected(Check.Exchange)))
    }
  }

  test("a token that is not three segments of which two are JSON objects, or that is longer than 16 KiB, has no shape") {
    def token(scene: Scene, change: String => String): Unit =
      scene.issuer.answer = answer => Json.fromJsonObject(answer.add("id_token", text(change(answer("id_token").flatMap(_.asString).get))))
    refused(Rejected(Check.TokenShape), generic())(
      "two segments" -> (token(_, _.split('.').take(2).mkString("."))),
      "four segments" -> (token(_, _ + ".AAAA")),
      "a payload that is a list" -> (token(_, signed => Vector(signed.split('.')(0), TestIssuer.segment(Json.arr()), signed.split('.')(2)).mkString("."))),
      "a header that is a list" -> (token(_, signed => (TestIssuer.segment(Json.arr()) +: signed.split('.').toVector.drop(1)).mkString("."))),
      "a signature that is no base64url" -> (token(_, signed => (signed.split('.').toVector.take(2) :+ "AA+A").mkString("."))),
      "a header that is no base64url" -> (token(_, "+" + _)),
      "longer than 16 KiB" -> (set("padding", text("p" * (16 * 1024)))))
  }

  test("only RS256 is an algorithm: none, an HMAC under the public key's bytes and a header with crit are rejected before any key is looked for") {
    refused(Rejected(Check.Algorithm), generic())(
      "none" -> (scene => scene.issuer.forged = TestIssuer.Forged(_.add("alg", text("none")), identity, Signing.Text(""))),
      "HS256" -> (scene => scene.issuer.forged = TestIssuer.Forged(_.add("alg", text("HS256")), identity, Signing.Hmac)),
      "RS384" -> (_.header(_.add("alg", text("RS384")))),
      "no alg" -> (_.header(_.remove("alg"))),
      "crit" -> (_.header(_.add("crit", Json.arr(text("exp"))))))
  }

  test("a key is one RSA signature key of at least 2048 bits that the issuer's key set names once") {
    def publish(change: JsonObject => JsonObject): Scene => Unit = _.issuer.published = _.map(change)
    refused(Rejected(Check.KeyUnknown), generic())(
      "another kid" -> (_.header(_.add("kid", text("key-9")))),
      "a kid that is no text" -> (_.header(_.add("kid", Json.fromInt(1)))),
      "no kid and two keys" -> (scene => { scene.header(_.remove("kid")); scene.issuer.published = _ :+ keyTwo.jwk }),
      "one kid for two keys" -> (_.issuer.published = _ :+ keyTwo.jwk.add("kid", text("key-1"))),
      "1024 bits" -> (scene => { scene.issuer.forged = scene.issuer.forged.copy(header = _.add("kid", text("weak")), signing = Signing.Of(weak)); scene.issuer.published = _ :+ weak.jwk }),
      "a key for encryption" -> publish(_.add("use", text("enc"))),
      "a key of another algorithm" -> publish(_.add("alg", text("RS512"))),
      "a key of another type" -> publish(_.add("kty", text("EC"))),
      "33 keys" -> (_.issuer.published = keys => keys ++ Vector.tabulate(32)(index => keyTwo.jwk.add("kid", text(s"more-$index")))),
      "no key set" -> (_.issuer.instead = { case "/keys" => TestIssuer.json(404, Json.obj()) }))
    scene { scene =>
      val provider = scene.provider(generic())
      scene.header(_.remove("kid"))
      assertEquals(scene.signIn(provider, "one", ada).map(_.key.subject), Right("u-17"), "no kid and one key")
      scene.clock.advance(OidcProvider.KeysLifetime)
      scene.issuer.published = keys => keys ++ Vector.tabulate(31)(index => keyTwo.jwk.add("kid", text(s"more-$index")))
      scene.header(identity)
      assertEquals(scene.signIn(provider, "two", ada).map(_.key.subject), Right("u-17"), "32 keys")
    }
  }

  test("a signature of another key, under the issuer's key id or with the key in the token's own header, does not verify") {
    refused(Rejected(Check.Signature), generic())(
      "another key" -> (scene => scene.issuer.forged = scene.issuer.forged.copy(signing = Signing.Of(keyTwo))),
      "its own jwk" -> (scene => scene.issuer.forged = TestIssuer.Forged(_.add("jwk", Json.fromJsonObject(keyTwo.jwk)), identity, Signing.Of(keyTwo))),
      "no signature" -> (scene => scene.issuer.forged = scene.issuer.forged.copy(signing = Signing.Text(""))),
      "a short signature" -> (scene => scene.issuer.forged = scene.issuer.forged.copy(signing = Signing.Text("AAAA"))))
  }

  test("a rotated key is accepted after one more fetch of the key set, and a second unknown key within the pause fetches nothing") {
    scene { scene =>
      val provider = scene.provider(generic())
      def fetches = scene.issuer.requests("/keys").size
      assertEquals(scene.signIn(provider, "one", ada).map(_.key.subject), Right("u-17"))
      assertEquals(fetches -> provider.descriptor.keysFetchedAt, 1 -> Some(start))
      scene.clock.advance(Duration.ofSeconds(5))
      scene.issuer.rotate(keyTwo)
      assertEquals(scene.signIn(provider, "two", ada).map(_.key.subject), Right("u-17"))
      assertEquals(fetches -> provider.descriptor.keysFetchedAt, 2 -> Some(start.plusSeconds(5)))
      scene.issuer.rotate(keyThree)
      scene.clock.advance(OidcProvider.KeyRefreshPause.minusSeconds(1))
      assertEquals(scene.signIn(provider, "three", ada).map(_.key.subject), Left(Rejected(Check.KeyUnknown)))
      assertEquals(fetches, 2)
      scene.clock.advance(Duration.ofSeconds(1))
      assertEquals(scene.signIn(provider, "four", ada).map(_.key.subject), Right("u-17"))
      assertEquals(fetches, 3)
    }
  }

  test("the discovery document and the key set are fetched once for many sign-ins, and again when their lifetime has passed") {
    scene { scene =>
      val provider = scene.provider(generic())
      def fetches = scene.issuer.requests("/.well-known/openid-configuration").size -> scene.issuer.requests("/keys").size
      (1 to 3).foreach(index => assertEquals(scene.signIn(provider, s"s$index", ada).map(_.key.subject), Right("u-17")))
      assertEquals(fetches, 1 -> 1)
      scene.clock.advance(OidcProvider.MetadataLifetime.minusSeconds(1))
      assertEquals(scene.signIn(provider, "late", ada).map(_.key.subject), Right("u-17"))
      assertEquals(fetches, 1 -> 1)
      scene.clock.advance(Duration.ofSeconds(1))
      assertEquals(scene.signIn(provider, "later", ada).map(_.key.subject), Right("u-17"))
      assertEquals(fetches, 2 -> 2)
      assertEquals(provider.descriptor.keysFetchedAt, Some(start.plus(OidcProvider.KeysLifetime)))
    }
  }

  test("a token of another issuer signed by a known key is rejected, and a callback that names another issuer makes no call") {
    refused(Rejected(Check.Issuer), generic())("iss" -> set("iss", text("https://other.example.org")), "no iss" -> (_.claims(_.remove("iss"))),
      "a trailing slash" -> set("iss", text(Issuer + "/")))
    scene { scene =>
      val provider = scene.provider(generic())
      val flow = scene.flow("one")
      def code() = scene.issuer.authorize(run(provider.authorization(flow, redirect)).toOption.get, ada)
      val (other, own) = (code(), code())
      val asked = scene.world.memory.requests.size
      assertEquals(run(provider.identify(flow, redirect, other, Some("https://other.example.org"))).map(_.key.subject), Left(Rejected(Check.Issuer)))
      assertEquals(scene.world.memory.requests.size, asked)
      assertEquals(run(provider.identify(flow, redirect, own, Some(Issuer))).map(_.key.subject), Right("u-17"))
    }
  }

  test("the audience is this client: alone, or in a list with azp naming it") {
    val other = text("another-client")
    refused(Rejected(Check.Audience), generic())(
      "another client" -> set("aud", other),
      "no aud" -> (_.claims(_.remove("aud"))),
      "a list without azp" -> set("aud", Json.arr(text(ClientId), other)),
      "a list that does not hold it" -> (_.claims(_.add("aud", Json.arr(other, text("third"))).add("azp", text(ClientId)))),
      "azp of another client" -> set("azp", other),
      "azp of another client in a list" -> (_.claims(_.add("aud", Json.arr(text(ClientId), other)).add("azp", other))),
      "a list of numbers" -> set("aud", Json.arr(Json.fromInt(1))))
    scene { scene =>
      val provider = scene.provider(generic())
      scene.claims(_.add("aud", Json.arr(text(ClientId), other)).add("azp", text(ClientId)))
      assertEquals(scene.signIn(provider, "one", ada).map(_.key.subject), Right("u-17"))
      scene.claims(_.add("aud", Json.arr(text(ClientId))))
      assertEquals(scene.signIn(provider, "two", ada).map(_.key.subject), Right("u-17"))
    }
  }

  test("exp, iat and nbf are judged by the injected clock with a skew of 60 s, and a token is at most ten minutes old") {
    val skew = OidcProvider.Skew.toSeconds
    val age = OidcProvider.MaximumTokenAge.toSeconds
    refused(Rejected(Check.Expiry), generic())(
      "expired by the skew" -> (scene => scene.claims(_.add("exp", seconds(scene, -skew)))),
      "issued beyond the skew ahead" -> (scene => scene.claims(_.add("iat", seconds(scene, skew + 1)))),
      "older than ten minutes and the skew" -> (scene => scene.claims(_.add("iat", seconds(scene, -age - skew - 1)))),
      "not yet valid" -> (scene => scene.claims(_.add("nbf", seconds(scene, skew + 1)))),
      "exp that is a text" -> (scene => scene.claims(_.add("exp", text(seconds(scene, 300).noSpaces)))),
      "nbf that is a text" -> set("nbf", text("0")),
      "no iat" -> (_.claims(_.remove("iat"))),
      "no exp" -> (_.claims(_.remove("exp"))))
    scene { scene =>
      val provider = scene.provider(generic())
      Vector[(String, Scene => JsonObject => JsonObject)](
        "within the skew after exp" -> (scene => _.add("exp", seconds(scene, -skew + 1))),
        "issued at the skew ahead" -> (scene => _.add("iat", seconds(scene, skew))),
        "ten minutes and the skew old" -> (scene => _.add("iat", seconds(scene, -age - skew))),
        "valid from the skew ahead" -> (scene => _.add("nbf", seconds(scene, skew))),
        "fractions and a huge exponent" -> (scene => _.add("iat", Json.fromDoubleOrNull(scene.clock.instant().getEpochSecond + 0.5)).add("exp", Json.fromJsonNumber(io.circe.JsonNumber.fromDecimalStringUnsafe("1e999999999"))))
      ).foreach { (clue, change) =>
        scene.claims(change(scene))
        assertEquals(scene.signIn(provider, "s", ada).map(_.key.subject), Right("u-17"), clue)
      }
    }
  }

  test("a token made for another flow is rejected by its nonce") {
    scene { scene =>
      val provider = scene.provider(generic())
      val flow = scene.flow("one")
      val code = scene.issuer.authorize(run(provider.authorization(flow, redirect)).toOption.get, ada)
      assertEquals(run(provider.identify(flow.copy(nonce = scene.flow("two").nonce), redirect, code, None)).map(_.key.subject), Left(Rejected(Check.Nonce)))
    }
    refused(Rejected(Check.Nonce), generic())("no nonce" -> (_.claims(_.remove("nonce"))), "a nonce that is no text" -> set("nonce", Json.fromInt(7)))
  }

  test("the subject, and a configured scope claim, is a text of 1 to 255 characters without control characters and of whole characters") {
    refusing(Rejected(Check.Subject), generic("claims" -> Json.obj("scope" -> text("realm"))), ada.add("realm", text("r")))(
      "an empty subject" -> set("sub", text("")),
      "256 characters" -> set("sub", text("s" * 256)),
      "a control character" -> set("sub", text("u\u0000-17")),
      "half a character" -> set("sub", text("u-\ud83d")),
      "a number" -> set("sub", Json.fromInt(17)),
      "no scope claim" -> (_.claims(_.remove("realm"))),
      "a scope with a line feed" -> set("realm", text("r\n")))
    scene { scene =>
      val provider = scene.provider(generic("claims" -> Json.obj("scope" -> text("realm"), "subject" -> text("uid"))))
      scene.claims(_.add("uid", text("s" * 255)).add("realm", text("acme-realm")))
      assertEquals(scene.signIn(provider, "one", ada).map(_.key), Right(IdentityKey(name("acme"), "acme-realm", "s" * 255)))
      assertEquals(provider.descriptor.scope, None)
      assertEquals(scene.provider(generic()).descriptor.scope, Some(Issuer))
    }
  }

  test("display texts are kept when they are texts, without control characters and cut to 254 characters") {
    scene { scene =>
      val provider = scene.provider(generic("claims" -> Json.obj("login" -> text("upn"))))
      scene.claims(_.add("upn", text("ada\u0007@example.org")).add("name", text("N" * 300)).add("email", Json.arr(text("ada@example.org"))))
      assertEquals(scene.signIn(provider, "one", ada).map(_.display), Right(IdentityDisplay(Some("ada@example.org"), Some("N" * 254), None)))
    }
  }

  test("an answer that leaves a configured attribute unread ends the sign-in instead of asserting nothing") {
    refused(Rejected(Check.Profile), generic(asserting))(
      "to be fetched elsewhere" -> (_.claims(_.remove("groups").add("_claim_names", Json.obj("groups" -> text("src1"))))),
      "claim names that are no object" -> set("_claim_names", text("groups")),
      "hasgroups" -> (_.claims(_.remove("groups").add("hasgroups", Json.True))),
      "257 values" -> set("groups", Json.fromValues(Vector.tabulate(257)(index => text(s"g$index")))),
      "a value of 256 characters" -> set("groups", Json.arr(text("g" * 256))),
      "a number" -> set("department", Json.fromInt(4)),
      "a list of numbers" -> set("groups", Json.arr(Json.fromInt(4))),
      "an object" -> set("groups", Json.obj("staff" -> Json.True)),
      "null" -> set("department", Json.Null))
    scene { scene =>
      val provider = scene.provider(generic(asserting))
      scene.claims(_.add("groups", Json.fromValues(Vector.tabulate(256)(index => text(s"g$index")))).add("department", text("d" * 255))
        .add("_claim_names", Json.obj("other" -> text("src1"))).add("hasgroups", Json.False))
      assertEquals(scene.signIn(provider, "one", ada).map(_.asserted.values.view.mapValues(_.size).toMap), Right(Map(attribute("groups") -> 256, attribute("dept") -> 1)))
      scene.claims(_.add("groups", Json.arr()).add("department", text("")))
      assertEquals(scene.signIn(provider, "two", ada).map(_.asserted), Right(Asserted(Map(attribute("dept") -> Set("")))), "an empty list asserts nothing")
      scene.claims(_.add("hasgroups", Json.True))
      assertEquals(scene.signIn(scene.provider(generic()), "three", ada).map(_.asserted), Right(Asserted(Map.empty)), "nothing reads groups")
    }
  }

  private val Tenant = "00000000-0000-4000-8000-000000000001"
  private val microsoft = Json.obj("preset" -> text("microsoft"), "tenant" -> text(Tenant), "clientId" -> text(ClientId), "clientSecretFile" -> text(SecretFile))
  private val worker = JsonObject("sub" -> text("pairwise-for-this-client"), "oid" -> text("11111111-1111-4111-8111-111111111111"), "tid" -> text(Tenant),
    "preferred_username" -> text("ada@example.org"), "name" -> text("Ada Lovelace"), "groups" -> Json.arr(text("g-1")), "roles" -> text("Editor"))
  private def atMicrosoft[A](body: Scene => A): A =
    scene(s"https://login.microsoftonline.com/$Tenant/v2.0", Client.Post(Secret), ProviderWorld.files(SecretFile -> Secret))(body)

  test("the microsoft preset: the identity is the tenant and the object id, the tenant, groups and roles are asserted, and a token of another tenant is rejected") {
    atMicrosoft { scene =>
      val provider = scene.provider(microsoft)
      val identity = scene.signIn(provider, "one", worker).fold(refusal => fail(s"refused: $refusal"), found => found)
      assertEquals(identity.key, IdentityKey(name("acme"), Tenant, "11111111-1111-4111-8111-111111111111"))
      assertEquals(identity.display.login, Some("ada@example.org"))
      assertEquals(identity.asserted, Asserted(Map(attribute("tenant") -> Set(Tenant), attribute("groups") -> Set("g-1"), attribute("roles") -> Set("Editor"))))
      assertEquals(provider.descriptor.scope, Some(Tenant))
      scene.claims(_.add("tid", text("00000000-0000-4000-8000-000000000002")))
      assertEquals(scene.signIn(provider, "two", worker).map(_.key.subject), Left(Rejected(Check.Tenant)))
      scene.claims(_.remove("groups").add("_claim_names", Json.obj("groups" -> text("src1"))))
      assertEquals(scene.signIn(provider, "three", worker).map(_.key.subject), Left(Rejected(Check.Profile)))
    }
  }

  test("a preset with empty objects for claims, asserted and authorizationParameters is the preset alone") {
    atMicrosoft { scene =>
      val plain = scene.provider(microsoft)
      val rendered = scene.provider(microsoft.deepMerge(Json.obj("claims" -> Json.obj(), "asserted" -> Json.obj(), "authorizationParameters" -> Json.obj())))
      assertEquals(rendered.descriptor, plain.descriptor)
      assertEquals(run(rendered.authorization(scene.flow("one"), redirect)), run(plain.authorization(scene.flow("one"), redirect)))
      val identity = scene.signIn(rendered, "one", worker)
      assertEquals(identity.map(_.asserted.values.keySet), Right(Set("tenant", "groups", "roles").map(attribute)))
      assertEquals(identity, scene.signIn(plain, "two", worker))
    }
  }

  /** What a provider of the microsoft preset with `asserted` as named can assert, and what it asserts for a worker. */
  private def assertedUnderPreset(named: Json): (Assertable, Either[ProviderRefusal, Asserted]) = atMicrosoft { scene =>
    val provider = scene.provider(microsoft.deepMerge(Json.obj("asserted" -> named)))
    provider.descriptor.assertable -> scene.signIn(provider, "one", worker.add("department", text("engines")).add("wids", Json.arr(text("w-1"), text("w-2")))).map(_.asserted)
  }
  private val byPreset = Map(attribute("tenant") -> Set(Tenant), attribute("groups") -> Set("g-1"), attribute("roles") -> Set("Editor"))

  test("an attribute added under a preset is asserted beside what the preset asserts") {
    assertEquals(assertedUnderPreset(Json.obj("dept" -> text("department"))),
      (Assertable.Attributes(Set("tenant", "groups", "roles", "dept").map(attribute)), Right(Asserted(byPreset + (attribute("dept") -> Set("engines"))))))
  }

  test("a preset's attribute named again reads the given claim, and the preset's other attributes stay") {
    assertEquals(assertedUnderPreset(Json.obj("groups" -> text("wids"))),
      (Assertable.Attributes(Set("tenant", "groups", "roles").map(attribute)), Right(Asserted(byPreset + (attribute("groups") -> Set("w-1", "w-2"))))))
  }

  test("the google preset: the identity is the issuer and sub, the login is the address, and the hosted domain is asserted when the token has one") {
    scene("https://accounts.google.com", Client.Post(Secret), ProviderWorld.files(SecretFile -> Secret)) { scene =>
      val provider = scene.provider(Json.obj("preset" -> text("google"), "clientId" -> text(ClientId), "clientSecretFile" -> text(SecretFile)))
      val person = JsonObject("sub" -> text("1077"), "email" -> text("ada@example.org"), "name" -> text("Ada Lovelace"), "hd" -> text("example.org"))
      val identity = scene.signIn(provider, "one", person).fold(refusal => fail(s"refused: $refusal"), found => found)
      assertEquals(identity.key, IdentityKey(name("acme"), "https://accounts.google.com", "1077"))
      assertEquals(identity.display, IdentityDisplay(Some("ada@example.org"), Some("Ada Lovelace"), Some("ada@example.org")))
      assertEquals(identity.asserted, Asserted(Map(attribute("hostedDomain") -> Set("example.org"))))
      assertEquals(provider.descriptor.scope, Some("https://accounts.google.com"))
      assertEquals(scene.signIn(provider, "two", person.remove("hd")).map(_.asserted), Right(Asserted(Map.empty)))
    }
  }

  test("basic and post each authenticate against an issuer that takes only that, with an id and a secret of reserved characters") {
    Vector("basic" -> Client.Basic(Secret), "post" -> Client.Post(Secret)).foreach { (method, client) =>
      scene(Issuer, client, ProviderWorld.files(SecretFile -> Secret)) { scene =>
        assertEquals(scene.signIn(scene.provider(generic("clientAuthentication" -> text(method))), "one", ada).map(_.key.subject), Right("u-17"), method)
        val wrong = if (method == "basic") "post" else "basic"
        assertEquals(scene.signIn(scene.provider(generic("clientAuthentication" -> text(wrong))), "two", ada).map(_.key.subject), Left(Rejected(Check.Exchange)), wrong)
      }
    }
  }

  private val Audience = "api://token-exchange"
  private def assertion(claims: (String, Json)*): String = TestIssuer.unsigned(Json.obj(claims*))
  private def withAssertion[A](body: (Scene, Path, IdentityProvider[CheckedIO]) => A): A = {
    val directory = Files.createTempDirectory("client-assertion-")
    val file = directory.resolve("assertion")
    try scene(Issuer, Client.Assertion, DigestReader.Bounded) { scene =>
      // The file is absent at the load.
      body(scene, file, scene.provider(Json.obj("issuer" -> text(Issuer), "clientId" -> text(ClientId), "clientAuthentication" -> text("assertion"),
        "clientAssertionFile" -> text(file.toString), "clientAssertionAudience" -> text(Audience))))
    } finally {
      Files.deleteIfExists(file)
      Files.delete(directory)
    }
  }

  test("a client's assertion is read at every exchange: the file's text of that moment is sent, to an issuer that takes no secret") {
    withAssertion { (scene, file, provider) =>
      val first = assertion("aud" -> text(Audience), "exp" -> seconds(scene, 1), "sub" -> text("first"))
      val second = assertion("aud" -> Json.arr(text("other"), text(Audience)), "exp" -> seconds(scene, 3600), "sub" -> text("second"))
      Files.writeString(file, first + "\n")
      assertEquals(scene.signIn(provider, "one", ada).map(_.key.subject), Right("u-17"))
      Files.writeString(file, second)
      assertEquals(scene.signIn(provider, "two", ada).map(_.key.subject), Right("u-17"))
      assertEquals(scene.issuer.assertions, Vector(first, second))
    }
  }

  test("without an assertion that can be sent the exchange is unavailable and the token endpoint receives nothing") {
    withAssertion { (scene, file, provider) =>
      def unavailable(clue: String): Unit = {
        val exchanges = scene.issuer.requests("/token").size
        assertEquals(scene.signIn(provider, "s", ada).map(_.key.subject), Left(Unavailable), clue)
        assertEquals(scene.issuer.requests("/token").size, exchanges, clue)
      }
      unavailable("no file")
      Vector(
        "another audience" -> assertion("aud" -> text("https://kubernetes.default.svc"), "exp" -> seconds(scene, 3600)),
        "a list without the audience" -> assertion("aud" -> Json.arr(text("other")), "exp" -> seconds(scene, 3600)),
        "no audience" -> assertion("exp" -> seconds(scene, 3600)),
        "expired now" -> assertion("aud" -> text(Audience), "exp" -> seconds(scene, 0)),
        "no exp" -> assertion("aud" -> text(Audience)),
        "exp that is a text" -> assertion("aud" -> text(Audience), "exp" -> text("9999999999")),
        "claims that are no object" -> TestIssuer.unsigned(Json.arr()),
        "two segments" -> assertion("aud" -> text(Audience), "exp" -> seconds(scene, 3600)).split('.').take(2).mkString("."),
        "two line feeds" -> (assertion("aud" -> text(Audience), "exp" -> seconds(scene, 3600)) + "\n\n"),
        "longer than the bound" -> assertion("aud" -> text(Audience), "exp" -> seconds(scene, 3600), "padding" -> text("p" * 8192))
      ).foreach { (clue, content) =>
        Files.writeString(file, content)
        unavailable(clue)
      }
      Files.writeString(file, assertion("aud" -> text(Audience), "exp" -> seconds(scene, 3600)))
      assertEquals(scene.signIn(provider, "s", ada).map(_.key.subject), Right("u-17"))
      scene.clock.advance(Duration.ofHours(1))
      unavailable("expired since")
    }
  }

  /** Every text reachable from `roots` through fields, collections and references, without entering `apart`. */
  private def reachable(roots: Vector[Any], apart: Vector[AnyRef]): Vector[String] = {
    val seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap[AnyRef, java.lang.Boolean])
    apart.foreach(seen.add)
    val texts = Vector.newBuilder[String]
    def platform(value: AnyRef) = Vector("java.", "javax.", "sun.", "jdk.", "scala.").exists(value.getClass.getName.startsWith)
    def visit(value: Any): Unit = value match {
      case null => ()
      case found: String => texts += found
      case bytes: Array[Byte] => texts += new String(bytes, ISO_8859_1)
      case chars: Array[Char] => texts += new String(chars)
      case reference: AnyRef if !seen.add(reference) => ()
      case array: Array[?] => array.foreach(visit)
      case reference: AtomicReference[?] => visit(reference.get)
      case map: java.util.Map[?, ?] => map.asScala.foreach { (key, held) => visit(key); visit(held) }
      case items: java.util.Collection[?] => items.asScala.foreach(visit)
      case items: IterableOnce[?] => items.iterator.foreach(visit)
      case json: Json => texts += json.noSpaces
      case json: JsonObject => texts += Json.fromJsonObject(json).noSpaces
      case product: (Product & AnyRef) if platform(product) => product.productIterator.foreach(visit)
      case other: AnyRef if platform(other) => texts += other.toString
      case other: AnyRef =>
        Iterator.iterate[Class[?]](other.getClass)(_.getSuperclass).takeWhile(_ != null).flatMap(_.getDeclaredFields)
          .filterNot(field => java.lang.reflect.Modifier.isStatic(field.getModifiers)).foreach { field =>
            field.setAccessible(true)
            visit(field.get(other))
          }
    }
    roots.foreach(visit)
    texts.result()
  }

  test("after a sign-in nothing of the token answer, the code, the flow or the assertion is reachable from the provider or the identity, and a printed request shows none of them") {
    withAssertion { (scene, file, provider) =>
      val sent = assertion("aud" -> text(Audience), "exp" -> seconds(scene, 3600))
      Files.writeString(file, sent)
      val flow = scene.flow("one")
      val code = scene.issuer.authorize(run(provider.authorization(flow, redirect)).toOption.get, ada)
      val identity = run(provider.identify(flow, redirect, code, None)).fold(refusal => fail(s"refused: $refusal"), found => found)
      val Vector(token) = scene.issuer.issued
      val secrets = Vector(token, token.split('.')(2), "access-of-" + code, code, flow.verifier, flow.nonce, flow.state, sent, sent.split('.')(1))
      val held = reachable(Vector(provider, identity, provider.descriptor), Vector(scene.world.transport, scene.files))
      assert(held.contains(Issuer) && held.contains("u-17"), "the walk did not reach the provider's settings and the identity")
      secrets.foreach(secret => assert(!held.exists(_.contains(secret)), s"reachable: ${secrets.indexOf(secret)}"))
      val printed = scene.world.memory.requests.map(_.toString).mkString("\n") + provider.toString + provider.descriptor.toString
      (secrets :+ file.toString :+ Audience).foreach(secret => assert(!printed.contains(secret), s"printed: ${secrets.indexOf(secret)}"))
    }
    scene { scene =>
      val provider = scene.provider(generic())
      assertEquals(scene.signIn(provider, "one", ada).map(_.key.subject), Right("u-17"))
      val printed = scene.world.memory.requests.map(_.toString).mkString("\n") + provider.toString + provider.descriptor.toString
      Vector(Secret, SecretFile).foreach(secret => assert(!printed.contains(secret), "printed"))
    }
  }
}
