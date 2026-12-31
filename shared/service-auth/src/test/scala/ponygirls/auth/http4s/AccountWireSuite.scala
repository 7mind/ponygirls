package ponygirls.auth.http4s

import io.circe.Json
import java.net.URI
import java.nio.charset.StandardCharsets.UTF_8
import java.time.{Duration, Instant}
import ponygirls.accounts.api
import ponygirls.auth.*
import ponygirls.auth.sso.*
import ponygirls.wire.Ueba

/** The generated client's typed values against the service's projections and validators. */
final class AccountWireSuite extends munit.FunSuite {
  private val root = "/api/account/v1"
  private val user = AccountUser("alice", "human", "Alice 🐎", Some("alice"), Some("synthetic-password-hash"), true, AccountOrigin.Declarative)
  private val settings = ImperativeSettings("fixture", true, true, true, 10, Duration.ofHours(12), "Fixture", Set.empty,
    TotpVault.parse(Secrets.generate(), "fixture").toOption.get)

  private def checkResponse(path: String, body: Json, method: String = "GET", status: Int = 200): Array[Byte] = {
    val bytes = AccountWire.encodeResponse(method, root + path, status, body)
    assert(AccountWire.decodeResponse(method, root + path, status, bytes).contains(body), s"projection changed: $method $path, $status")
    bytes
  }

  test("a typed login leaves an absent factor absent; a present factor is not erased for a declarative login") {
    val path = root + "/login"
    val login = api.LoginRequest("alice", "synthetic 🧪", None)
    def sent(value: api.LoginRequest): Json = AccountWire.decodeRequest("POST", path, Ueba.encode(api.LoginRequest.codecUeba, value)).toOption.get
    val without = sent(login)
    assert(AccountJson.decodeLogin(without) == (login.login, login.password))
    val withCode = sent(login.copy(totp = Some("120045")))
    intercept[AccountFailure](AccountJson.decodeLogin(withCode))
    val fields = ImperativeAccountJson.body(Some(withCode), Set("login", "password"), Set("totp"))
    assert(fields.optionalText("totp", Totp.Digits).contains("120045"))
    val bytes = AccountWire.encodeRequest("POST", path, withCode)
    assert(Ueba.decode(api.LoginRequest.codecUeba, bytes).contains(login.copy(totp = Some("120045"))))
    val reply = checkResponse("/login", ImperativeAccountJson.signedIn(user), "POST")
    assert(Ueba.decode(api.SignedIn.codecUeba, reply).exists(_.user.actor == AccountJson.actor(user.id)))
    assert(!new String(reply, UTF_8).contains(user.passwordHash.get))
  }

  test("token scopes stay in order and the issue secret is not present in the subsequent listing") {
    val scopes = Vector("Read", "OperateJobs")
    val request = api.IssueTokenRequest("Ōwner", scopes.toList)
    val body = AccountWire.decodeRequest("POST", root + "/tokens", Ueba.encode(api.IssueTokenRequest.codecUeba, request)).toOption.get
    assertEquals(AccountJson.decodeIssue(body), request.name -> scopes)
    val token = AccountToken("probe", request.name, "issued", Some(Instant.EPOCH.toString), false, scopes)
    val secret = "synthetic-issued-once"
    val issued = checkResponse("/tokens", AccountJson.issued(AccountIssued(token, secret)), "POST")
    val listed = checkResponse("", AccountJson.account(user, Vector(token, token.copy(id = "configured", createdAt = None)), scopes))
    assert(Ueba.decode(api.IssuedToken.codecUeba, issued).exists(result => result.secret == secret && result.token.scopes == scopes.toList))
    assert(!new String(listed, UTF_8).contains(secret))
    val duplicate = request.copy(scopes = List("Read", "Read"))
    val raw = AccountWire.decodeRequest("POST", root + "/tokens", Ueba.encode(api.IssueTokenRequest.codecUeba, duplicate)).toOption.get
    intercept[AccountFailure](AccountJson.decodeIssue(raw))
  }

  test("profile permissions and SSO visibility preserve omitted vs nullable fields, including scopes on provider declarations") {
    val name = ProviderName.parse("people").get
    val kind = ProviderKindName.parse("oidc").get
    val provider = ConfiguredProvider(name, kind, true, "People", ProviderFingerprint.of(kind, Json.obj(), Vector("synthetic")), None)
    val key = IdentityKey(name, "tenant", "subject")
    val listedIdentity = ListedIdentity(key, provider.label, None, Some("Jane"), Some("admin-view-only@example.test"), None, None, None)
    val rule = AdmissionRule(RuleName.parse("staff").get, name, RuleSubject.Exactly(key.scope, key.subject), RuleOutcome.Admit)
    val sso = ExternalSignIn(URI.create("https://example.test"), Vector(provider), Vector(rule), RuleOutcome.Deny, Duration.ofDays(7), PasswordForm.Folded, Map.empty)
    val listed = ListedAccount(user.id, user.login, user.displayName, user.userType, user.origin, AccountStatus.Active, true, None, None)
    val profile = AccountProfile(user, true, None, Vector.empty)
    checkResponse("/profile", ImperativeAccountJson.profile(profile, settings))
    checkResponse("/policy", ImperativeAccountJson.policy(settings))
    checkResponse("/admin/users", ImperativeAccountJson.users(Vector(listed), settings))
    checkResponse("/admin/sign-in", ImperativeAccountJson.signInMethods(settings, _ => None))
    for (scope <- List(None, Some(key.scope))) {
      val enabled = settings.copy(sso = Some(sso.copy(providers = Vector(provider.copy(scope = scope)))))
      checkResponse("/policy", ImperativeAccountJson.policy(enabled))
      checkResponse("/admin/sign-in", ImperativeAccountJson.signInMethods(enabled, _ => None))
      val own = checkResponse("/profile", ImperativeAccountJson.profile(profile.copy(identities = Vector(listedIdentity)), enabled))
      assert(!new String(own, UTF_8).contains(listedIdentity.email.get))
      assert(Ueba.decode(api.Profile.codecUeba, own).exists(result => result.manage.users && !result.manage.password))
      val rows = Vector(listed.copy(signIn = Some(ListedSignIn(Vector(listedIdentity), None))))
      checkResponse("/admin/users", ImperativeAccountJson.users(rows, enabled))
    }
  }

  test("signup status and refusal status, not a speculative body parse, select the response type") {
    val pending = checkResponse("/signup", ImperativeAccountJson.signupPending, "POST", 202)
    val active = checkResponse("/signup", ImperativeAccountJson.signupActive(user), "POST")
    assert(AccountWire.decodeResponse("POST", root + "/signup", 200, pending).isLeft)
    assert(AccountWire.decodeResponse("POST", root + "/signup", 202, active).isLeft)
    val refused = checkResponse("/unknown", AccountJson.failure("not-found"), status = 404)
    assert(Ueba.decode(api.Failure.codecUeba, refused).exists(_.error.code == "not-found"))
    val error = checkResponse("/login", AccountJson.failure("totp-required"), "POST", 401)
    assert(AccountWire.decodeResponse("POST", root + "/login", 200, error).isLeft)
    assert(AccountWire.decodeResponse("POST", root + "/login", 401, error :+ 0.toByte).isLeft)
  }

  test("only the opaque indexing target accepts NUL; it does not admit NUL in a password or choice") {
    val target = api.SetOverrideRequest("owner\u0000id", "disabled", "synthetic")
    def frame(value: api.SetOverrideRequest) = Ueba.encode(api.SetOverrideRequest.codecUeba, value)
    assert(AccountWire.decodeRequest("POST", root + "/admin/indexing", frame(target)).isLeft)
    val raw = AccountWire.decodeOpaqueIndexingTarget(frame(target)).toOption.get
    assert(raw.hcursor.get[String]("userId").contains(target.userId))
    assert(AccountWire.decodeOpaqueIndexingTarget(frame(target.copy(currentPassword = "p\u0000"))).isLeft)
    assert(AccountWire.decodeOpaqueIndexingTarget(frame(target.copy(`override` = "inherit\u0000"))).isLeft)
    val state = IndexingAccountProfile(target.userId, true, IndexingPreference(IndexingChoice.Enable, IndexingChoice.Disable, 1L))
    checkResponse("/indexing", IndexingAccountJson.profile(IndexingPolicy(true, true, false), state))
  }

  test("legacy, malformed, truncated and oversized bodies are refused without disclosing credentials") {
    val path = root + "/login"
    val password = "synthetic-sensitive-input"
    val raw = Json.obj("login" -> Json.fromString("a"), "password" -> Json.fromString(password))
    val valid = AccountWire.encodeRequest("POST", path, raw)
    val bad = Vector(raw.noSpaces.getBytes(UTF_8), valid.dropRight(1), valid :+ 0.toByte, valid.updated(0, 1.toByte),
      valid.updated(2, 0xff.toByte), valid.updated(valid.length - 1, 2.toByte), new Array[Byte](AccountJson.maxBodyBytes + 1))
    bad.foreach { bytes =>
      val refused = AccountWire.decodeRequest("POST", path, bytes).left.toOption.get
      assert(!refused.toString.contains(password) && refused.getCause == null)
    }
    for (invalid <- List(raw.mapObject(_.add("totp", Json.Null)), raw.mapObject(_.add("extra", Json.True)), raw.mapObject(_.remove("login")))) {
      val refused = intercept[AccountFailure](AccountWire.encodeRequest("POST", path, invalid))
      assert(!refused.toString.contains(password) && refused.getCause == null)
    }
    val empty = AccountWire.encodeRequest("POST", root + "/tokens/id/revoke", Json.obj())
    assert(AccountWire.decodeRequest("POST", root + "/logout", empty).contains(Json.obj()))
    assert(AccountWire.decodeRequest("POST", root + "/logout", Array.emptyByteArray).isLeft)
    assert(AccountWire.decodeRequest("GET", root + "/profile", empty).isLeft)
    assert(AccountWire.decodeRequest("POST", root + "/unknown", empty).isLeft)
  }
}
