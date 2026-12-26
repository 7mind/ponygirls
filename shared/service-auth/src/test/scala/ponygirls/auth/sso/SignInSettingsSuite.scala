package ponygirls.auth.sso

import distage.ModuleDef
import io.circe.Json
import java.net.URI
import java.time.Duration
import ponygirls.auth.{AccountOrigin, AccountUser, DeclaredDirectory, ImperativeSettings, Secrets, TotpVault}
import ponygirls.auth.boundary.{DeclaredIdentityConfig, IdentityConfig, KeyFilePolicy, ProviderConfig, RuleConfig, SignInConfig, SignInSettings}
import ponygirls.auth.sso.SignInConfigReason.*

/** The loader of the `sso` block (sso design R52, R60, R61): each refusal from a configuration that is valid but for
  * what the case changes, with the member it names. Invented names throughout. */
final class SignInSettingsSuite extends munit.FunSuite {
  private val Origin = "https://tool.example.org"
  private val SecretFile = "/run/credentials/zz-value-client-secret"
  private val world = ProviderWorld.mock(MemoryHosts(Map.empty), new ModuleDef {})
  override def afterAll(): Unit = world.close()

  private def text(value: String): Json = Json.fromString(value)
  private def person(id: String, scope: String, subject: String, teams: String*): Json = Json.obj("id" -> text(id), "scope" -> text(scope),
    "subject" -> text(subject), "asserted" -> Json.obj("team" -> Json.fromValues(teams.map(text))))
  /** `acme`: every identity of one scope. `multi`: identities of two scopes, so it has no one scope. */
  private val acmeSettings = Json.obj("people" -> Json.arr(person("ann", "acme.example", "zz-value-subject-1", "staff", "ops")))
  private val multiSettings = Json.obj("people" -> Json.arr(person("bo", "east.example", "zz-value-subject-2", "staff"), person("cy", "west.example", "zz-value-subject-3")))
  private val acme = ProviderConfig("acme", "dummy", true, "Acme", acmeSettings)
  private val multi = ProviderConfig("multi", "dummy", false, "Acme East and West", multiSettings)
  private def rule(name: String, provider: String): RuleConfig = RuleConfig(name, provider, false, Vector.empty, None, "admit")
  private val staff = rule("staff", "acme").copy(asserted = Vector("team" -> Vector("staff", "ops")), outcome = "review")
  private val one = rule("one", "acme").copy(identity = Some(IdentityConfig(None, "zz-value-subject-1")), outcome = "deny")
  private val west = rule("west", "multi").copy(identity = Some(IdentityConfig(Some("west.example"), "zz-value-subject-3")))
  private val everyone = rule("everyone", "multi").copy(everyone = true)
  private val valid = SignInConfig(Some(Origin), 7, "deny", "folded", Vector(acme, multi), Vector(staff, one, west, everyone))
  private val operator = DeclaredIdentityConfig("operator", "acme", IdentityConfig(None, "zz-value-subject-9"))
  private val identities = Vector(operator, DeclaredIdentityConfig("operator", "multi", IdentityConfig(Some("east.example"), "zz-value-subject-2")))

  private def user(id: String, userType: String, login: Boolean): AccountUser = AccountUser(id, userType, id, Option.when(login)(id),
    Option.when(login)("synthetic-hash"), true, AccountOrigin.Declarative)
  private val declared = DeclaredDirectory(Vector(user("operator", "human", login = true), user("other", "human", login = true),
    user("robot", "agent", login = false), user("reader", "human", login = false)), Set("operator"))
  private val settings = ImperativeSettings("svc", false, true, false, 10, Duration.ofHours(24), "Service", Set.empty,
    TotpVault.parse(Secrets.generate(), "svc").fold(throw _, identity))

  private def load(config: Option[SignInConfig], assigned: Vector[DeclaredIdentityConfig], active: Option[ImperativeSettings] = Some(settings),
      allowed: Vector[String] = Vector(Origin), files: Seq[(String, String)] = Seq.empty): Either[SignInConfigFault, Option[ImperativeSettings]] =
    SignInSettings.load(active, config, assigned, declared, allowed, KeyFilePolicy.LiteralStorePrefix, ProviderWorld.files(files*), world.providers)
  private def refused(result: Either[SignInConfigFault, Any], member: String, reason: SignInConfigReason)(using munit.Location): Unit = {
    assertEquals(result.left.toOption, Some(SignInConfigFault(member, reason)))
    // A fault names a member and never a value: no subject, no path and no text this suite gives as a wrong value.
    assert(!result.left.toOption.toString.contains("zz-value"), "the fault holds a value of the configuration")
  }
  private def held(provider: ProviderConfig): Boolean =
    world.providers.held(ProviderWorld.name(provider.name), ProviderFingerprint.of(DummyKind.Name, provider.settings, Vector.empty)).nonEmpty
  private def providers(change: ProviderConfig => ProviderConfig): SignInConfig = valid.copy(providers = Vector(change(acme), multi))
  private def rules(first: RuleConfig, more: RuleConfig*): SignInConfig = valid.copy(rules = first +: more.toVector)

  test("a block with every form of rule and identities of a declared user loads: the rules in their order with the scope of an exact identity, the identities' keys, each provider's one scope, the lifetime in days") {
    val sso = load(Some(valid), identities).fold(fault => fail(s"refused: $fault"), _.flatMap(_.sso)).getOrElse(fail("no provider sign-in"))
    val team = AttributeName.parse("team").get
    assertEquals(sso.rules.map(found => (found.name.value, found.provider.value, found.subject, found.outcome)), Vector(
      ("staff", "acme", RuleSubject.Asserting(Vector(Requirement(team, Set("staff", "ops")))), RuleOutcome.Review),
      ("one", "acme", RuleSubject.Exactly("acme.example", "zz-value-subject-1"), RuleOutcome.Deny),
      ("west", "multi", RuleSubject.Exactly("west.example", "zz-value-subject-3"), RuleOutcome.Admit),
      ("everyone", "multi", RuleSubject.Everyone, RuleOutcome.Admit)))
    assertEquals(sso.declared, Map(IdentityKey(ProviderWorld.name("acme"), "acme.example", "zz-value-subject-9") -> "operator",
      IdentityKey(ProviderWorld.name("multi"), "east.example", "zz-value-subject-2") -> "operator"))
    assertEquals(sso.providers.map(found => (found.name.value, found.enabled, found.label, found.scope)),
      Vector(("acme", true, "Acme", Some("acme.example")), ("multi", false, "Acme East and West", None)))
    assertEquals((sso.origin, sso.sessionLifetime, sso.otherwise, sso.passwordForm), (URI.create(Origin), Duration.ofDays(7), RuleOutcome.Deny, PasswordForm.Folded))
    assert(sso.providers.forall(found => world.providers.held(found.name, found.fingerprint).nonEmpty), "a configured provider is not held by the registry")
  }
  test("without the block the settings are returned as they were given, with the master switch on and off") {
    assertEquals(load(None, Vector.empty).map(_.map(_.sso)), Right(Some(None)))
    assertEquals(load(None, Vector.empty, active = None), Right(None))
  }
  test("an absent origin is the service's one allowed origin") {
    assertEquals(load(Some(valid.copy(origin = None)), identities).toOption.flatten.flatMap(_.sso).map(_.origin), Some(URI.create(Origin)))
  }

  test("the ranges of the block's own members, without a reader or a registry") {
    def checked(config: SignInConfig) = SignInSettings.checked(Some(config), identities)
    assertEquals(checked(valid), Right(()))
    assertEquals(checked(valid.copy(sessionDays = 1)).isRight && checked(valid.copy(sessionDays = 90)).isRight, true)
    refused(checked(valid.copy(sessionDays = 0)), "sso.sessionDays", OutOfRange)
    refused(checked(valid.copy(sessionDays = 91)), "sso.sessionDays", OutOfRange)
    refused(checked(valid.copy(otherwise = "zz-value")), "sso.otherwise", OutOfRange)
    refused(checked(valid.copy(passwordForm = "zz-value")), "sso.passwordForm", OutOfRange)
  }
  test("the providers' names, kinds, labels and number, without a reader or a registry") {
    def checked(config: SignInConfig) = SignInSettings.checked(Some(config), identities)
    refused(checked(providers(_.copy(name = "Zz-value"))), "sso.providers[0].name", Malformed)
    refused(checked(valid.copy(providers = Vector(acme, multi.copy(name = "acme")), rules = Vector(staff))), "sso.providers[1].name", Duplicate)
    refused(checked(providers(_.copy(kind = "zz-value!"))), "sso.providers[0].kind", Malformed)
    refused(checked(providers(_.copy(label = ""))), "sso.providers[0].label", Malformed)
    refused(checked(providers(_.copy(label = "z" * 33))), "sso.providers[0].label", Malformed)
    refused(checked(providers(_.copy(label = "zz-value\u0007"))), "sso.providers[0].label", Malformed)
    assertEquals(checked(providers(_.copy(label = "z" * 32))), Right(()))
    val nine = (1 to 9).toVector.map(number => acme.copy(name = s"acme-$number"))
    refused(SignInSettings.checked(Some(valid.copy(providers = nine, rules = Vector.empty)), Vector.empty), "sso.providers", OutOfRange)
    assertEquals(SignInSettings.checked(Some(valid.copy(providers = nine.take(8), rules = Vector.empty)), Vector.empty), Right(()))
  }
  test("a rule: its name, its provider, its outcome, exactly one subject, what it asserts; and the number of rules") {
    def checked(config: SignInConfig) = SignInSettings.checked(Some(config), identities)
    refused(checked(rules(staff.copy(name = "Zz-value"))), "sso.rules[0].name", Malformed)
    refused(checked(rules(staff, one.copy(name = "staff"))), "sso.rules[1].name", Duplicate)
    refused(checked(rules(staff.copy(provider = "zz-value!"))), "sso.rules[0].provider", Malformed)
    refused(checked(rules(staff, one.copy(provider = "gone"))), "sso.rules[1].provider", Unknown(Vector("acme", "multi")))
    refused(checked(rules(staff.copy(outcome = "zz-value"))), "sso.rules[0].outcome", OutOfRange)
    // No subject: the rule would match everybody of its provider without saying so. Two subjects: one of them is not meant.
    refused(checked(rules(rule("none", "acme"))), "sso.rules[0]", Required)
    refused(checked(rules(staff.copy(everyone = true))), "sso.rules[0].everyone", Forbidden)
    refused(checked(rules(one.copy(everyone = true))), "sso.rules[0].everyone", Forbidden)
    refused(checked(rules(staff.copy(identity = one.identity))), "sso.rules[0].identity", Forbidden)
    refused(checked(rules(staff.copy(asserted = Vector("Zz-value" -> Vector("staff"))))), "sso.rules[0].asserted", Malformed)
    refused(checked(rules(staff.copy(asserted = Vector("team" -> Vector("staff"), "team" -> Vector("ops"))))), "sso.rules[0].asserted", Duplicate)
    refused(checked(rules(staff.copy(asserted = Vector("team" -> Vector.empty)))), "sso.rules[0].asserted.team", OutOfRange)
    refused(checked(rules(staff.copy(asserted = Vector("team" -> Vector.tabulate(33)(number => s"team-$number"))))), "sso.rules[0].asserted.team", OutOfRange)
    refused(checked(rules(staff.copy(asserted = Vector("team" -> Vector(""))))), "sso.rules[0].asserted.team", OutOfRange)
    refused(checked(rules(staff.copy(asserted = Vector("team" -> Vector("z" * 256))))), "sso.rules[0].asserted.team", OutOfRange)
    refused(checked(rules(one.copy(identity = Some(IdentityConfig(None, ""))))), "sso.rules[0].identity.subject", Malformed)
    refused(checked(rules(west.copy(identity = Some(IdentityConfig(Some("zz-value\u0000"), "s"))))), "sso.rules[0].identity.scope", Malformed)
    val many = Vector.tabulate(65)(number => everyone.copy(name = s"rule-$number"))
    refused(checked(valid.copy(rules = many)), "sso.rules", OutOfRange)
    assertEquals(checked(valid.copy(rules = many.take(64))), Right(()))
  }
  test("a declared identity: its provider is configured, it is given once, and a user has at most eight") {
    def checked(assigned: DeclaredIdentityConfig*) = SignInSettings.checked(Some(valid), assigned.toVector)
    refused(checked(operator, operator.copy(provider = "gone")), "users.operator.identities[1].provider", Unknown(Vector("acme", "multi")))
    refused(checked(operator, operator.copy(user = "other")), "users.other.identities[0]", Duplicate)
    refused(checked(operator, operator), "users.operator.identities[1]", Duplicate)
    refused(checked(operator.copy(identity = IdentityConfig(None, "zz-value\u0001"))), "users.operator.identities[0].subject", Malformed)
    val nine = Vector.tabulate(9)(number => operator.copy(identity = IdentityConfig(None, s"subject-$number")))
    refused(checked(nine*), "users.operator.identities", OutOfRange)
    assertEquals(checked(nine.take(8)*), Right(()))
    // With no block no provider is configured.
    refused(SignInSettings.checked(None, Vector(operator)), "users.operator.identities[0].provider", Unknown(Vector.empty))
  }

  test("the block with the master switch off; an origin that is not canonical, not allowed, or absent among several") {
    refused(load(Some(valid), identities, active = None), "sso", Forbidden)
    refused(load(Some(valid.copy(origin = Some(Origin + "/"))), identities, allowed = Vector(Origin, Origin + "/")), "sso.origin", Malformed)
    val allowed = Vector("https://zz.example.org", "https://tool.example.org:8443")
    refused(load(Some(valid), identities, allowed = allowed), "sso.origin", Unknown(allowed))
    refused(load(Some(valid.copy(origin = None)), identities, allowed = allowed), "sso.origin", Required)
    refused(load(Some(valid.copy(origin = None)), identities, allowed = Vector.empty), "sso.origin", Required)
  }
  test("a kind the process does not have names the kinds it has; what a kind refuses of its settings names the member inside them") {
    refused(load(Some(providers(_.copy(kind = "saml"))), identities), "sso.providers[0].kind", Unknown(world.providers.kinds.map(_.value)))
    refused(load(Some(valid.copy(providers = Vector(acme, multi.copy(settings = Json.obj())))), identities), "sso.providers[1].settings.people", Required)
  }
  test("what a rule asserts is what its provider can assert, attribute and value; an exact identity gives its scope exactly when the provider has no one scope") {
    refused(load(Some(rules(staff.copy(asserted = Vector("colour" -> Vector("staff"))))), identities), "sso.rules[0].asserted.colour", NotAssertable)
    refused(load(Some(rules(one, staff.copy(asserted = Vector("team" -> Vector("staff", "zz-value"))))), identities), "sso.rules[1].asserted.team", NotAssertable)
    refused(load(Some(rules(one.copy(identity = Some(IdentityConfig(Some("acme.example"), "s"))))), identities), "sso.rules[0].identity.scope", Forbidden)
    refused(load(Some(rules(staff, west.copy(identity = Some(IdentityConfig(None, "s"))))), identities), "sso.rules[1].identity.scope", Required)
  }
  test("a declared identity: its user is declared, a human with a login and a password; its scope is given exactly when the provider has no one scope") {
    refused(load(Some(valid), Vector(operator.copy(user = "ghost"))), "users.ghost", Required)
    refused(load(Some(valid), Vector(operator.copy(user = "robot"))), "users.robot.identities", Forbidden)
    refused(load(Some(valid), Vector(operator.copy(user = "reader"))), "users.reader.identities", Forbidden)
    refused(load(Some(valid), Vector(operator, operator.copy(provider = "multi"))), "users.operator.identities[1].scope", Required)
    refused(load(Some(valid), Vector(operator.copy(identity = IdentityConfig(Some("acme.example"), "s")))), "users.operator.identities[0].scope", Forbidden)
  }

  private def oidc(members: (String, Json)*): ProviderConfig = ProviderConfig("issuer", "oidc", true, "Issuer",
    Json.obj((Vector("issuer" -> text("https://issuer.example.org"), "clientId" -> text("client")) ++ members)*))
  private def withOidc(provider: ProviderConfig, files: (String, String)*) =
    load(Some(valid.copy(providers = Vector(acme, multi, provider))), identities, files = files)
  test("a secret file that cannot be read is refused with its member, and the fault holds no path") {
    refused(withOidc(oidc("clientSecretFile" -> text(SecretFile))), "sso.providers[2].settings.clientSecretFile", Unreadable)
    assert(withOidc(oidc("clientSecretFile" -> text(SecretFile)), SecretFile -> "synthetic-client-secret").isRight)
  }
  test("a file of a provider at a path the service's key-file policy refuses is refused, though the reader holds a file there: the secret, the trust anchors, the client's assertion") {
    val Store = "/nix/store/zz-value-00000000000000000000000000000000-file"
    refused(withOidc(oidc("clientSecretFile" -> text(Store)), Store -> "synthetic-client-secret"), "sso.providers[2].settings.clientSecretFile", Malformed)
    refused(withOidc(oidc("clientSecretFile" -> text(SecretFile), "caFile" -> text(Store)), SecretFile -> "synthetic-client-secret", Store -> "no certificate"),
      "sso.providers[2].settings.caFile", Malformed)
    refused(withOidc(oidc("clientAuthentication" -> text("assertion"), "clientAssertionAudience" -> text("audience"), "clientAssertionFile" -> text(Store)),
      Store -> "a.b.c"), "sso.providers[2].settings.clientAssertionFile", Malformed)
    // The same three at paths the policy admits: the first two are read, the third is not opened at load.
    assert(withOidc(oidc("clientAuthentication" -> text("assertion"), "clientAssertionAudience" -> text("audience"),
      "clientAssertionFile" -> text("/run/credentials/zz-value-assertion"))).isRight)
  }

  test("a block refused before the providers are built builds none: a wrong rule, the switch off, a wrong origin, an identity of nobody; the same block corrected builds them") {
    val fresh = acme.copy(settings = Json.obj("people" -> Json.arr(person("dee", "acme.example", "subject-4"))))
    val block = valid.copy(providers = Vector(fresh), rules = Vector(rule("all", "acme").copy(everyone = true)))
    assert(load(Some(block.copy(rules = Vector(rule("none", "acme")))), Vector.empty).isLeft)
    assert(load(Some(block), Vector.empty, active = None).isLeft)
    assert(load(Some(block), Vector.empty, allowed = Vector("https://zz.example.org")).isLeft)
    assert(load(Some(block), Vector(operator.copy(user = "ghost"))).isLeft)
    assert(!held(fresh), "a refused block built a provider")
    assert(load(Some(block), Vector.empty).isRight)
    assert(held(fresh))
  }
}
