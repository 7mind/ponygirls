package haystack.auth

import cats.effect.ExitCode
import cats.effect.unsafe.implicits.global
import haystack.{Config, Main}
import haystack.domain.Fault
import io.circe.Json
import java.nio.file.{Files, Path}
import java.time.Duration
import ponygirls.auth.Secrets
import ponygirls.auth.boundary.DigestReader
import ponygirls.auth.sso.{ProviderName, SignInProviders}
import ponygirls.runtime.CheckedIO
import scala.concurrent.duration.*

/** `auth.accounts.sso` and a user's `identities` from the file to the loaded configuration, with what Haystack's
  * parser and the loader of provider sign-in refuse, told in Haystack's fault of a configuration. The cases that
  * need a registry with the kind `dummy` build one of a mock world; the cases through `Main` have the registry of a
  * production command. No case reaches a host. */
class ProviderSignInConfigTest extends munit.FunSuite {
  override val munitTimeout = 60.seconds
  import AuthFixtures.*
  import MainFixtures.{file, set, valid}
  import ProviderSignInFixtures.{people, person, registry}
  private def text(value: String): Json = Json.fromString(value)
  private def provider(name: String, kind: String, settings: Json): Json =
    Json.obj("name" -> text(name), "kind" -> text(kind), "enabled" -> Json.True, "label" -> text(name), "settings" -> settings)
  private def staff(providerName: String): Json = Json.obj("name" -> text("staff"), "provider" -> text(providerName), "asserted" -> Json.obj("team" -> text("staff")), "outcome" -> text("admit"))
  private def dummy(name: String): Json = provider(name, "dummy", people(person("stan", "staff")))
  /** An issuer whose endpoints the settings state, so that a load asks nobody. */
  private def oidc(name: String, members: (String, Json)*): Json = provider(name, "oidc", Json.fromFields(Vector(
    "issuer" -> text("https://issuer.example.org"), "clientId" -> text("haystack"), "endpoints" -> Json.obj("authorization" -> text("https://issuer.example.org/authorize"),
      "token" -> text("https://issuer.example.org/token"), "jwks" -> text("https://issuer.example.org/keys"))) ++ members))
  /** The complete configuration with Alice as the declared administrator, imperative accounts on, and `sso`. */
  private def withSignIn(dir: Path, sso: Json): Json = {
    val base = valid(dir)
    val users = base.hcursor.downField("auth").get[Vector[Json]]("users").toOption.get
    val hash = write(dir, "alice.password", ponygirls.auth.Password.hash(AlicePassword.toCharArray))
    val alice = users.head.mapObject(_.add("login", text("alice")).add("passwordHashFile", text(hash)).add("admin", Json.True))
    val accounts = Json.obj("enabled" -> Json.True, "keyFile" -> text(write(dir, "accounts.key", Secrets.generate())), "issuer" -> text("Haystack test"), "sso" -> sso)
    set(set(base, "auth/users", Json.arr(alice, users(1))), "auth/accounts", accounts)
  }
  private def block(providers: Vector[Json], rules: Vector[Json], members: (String, Json)*): Json =
    Json.fromFields(Vector("origin" -> text(Secure), "providers" -> Json.fromValues(providers), "rules" -> Json.fromValues(rules)) ++ members)
  private def identitiesOfAlice(json: Json, identities: Json*): Json = {
    val users = json.hcursor.downField("auth").get[Vector[Json]]("users").toOption.get
    set(json, "auth/users", Json.arr(users.head.mapObject(_.add("identities", Json.arr(identities*))), users(1)))
  }
  private def withRegistry[A](body: SignInProviders[CheckedIO] => A): A = {
    val (providers, release) = registry.allocated.unsafeRunSync()
    try body(providers) finally release.unsafeRunSync()
  }
  private def load(dir: Path, json: Json, providers: SignInProviders[CheckedIO]): Auth = Auth.withDigests(Config.load(file(dir, json)).auth, DigestReader.Bounded, providers)
  private def refusal(dir: Path, json: Json, providers: SignInProviders[CheckedIO]): Fault = {
    val fault = intercept[Fault](load(dir, json, providers))
    assertEquals(fault.code, "config")
    fault
  }
  private def checkConfig(dir: Path, json: Json): ExitCode = Main.run(List("check-config", file(dir, json).toString)).unsafeRunSync()

  test("the block and a declared user's identity are loaded from the file as it states them; a file without them loads without provider sign-in") { directory { dir => withRegistry { providers =>
    val stated = identitiesOfAlice(withSignIn(dir, block(Vector(dummy("people"), dummy("second")), Vector(staff("second")), "sessionDays" -> Json.fromInt(3), "otherwise" -> text("review"))),
      Json.obj("provider" -> text("second"), "subject" -> text("subject-of-alice")))
    val signIn = load(dir, stated, providers).imperative.flatMap(_.sso).getOrElse(fail("no provider sign-in in the loaded configuration"))
    assertEquals((signIn.origin.toString, signIn.sessionLifetime, signIn.otherwise.text), (Secure, Duration.ofDays(3), "review"))
    assertEquals(signIn.providers.map(_.name.value), Vector("people", "second"))
    assertEquals(signIn.rules.map(rule => rule.name.value -> rule.provider.value), Vector("staff" -> "second"))
    assertEquals(signIn.declared.toVector.map((key, user) => (key.provider.value, key.subject, user)), Vector(("second", "subject-of-alice", "alice")))
    val without = set(withSignIn(dir, Json.Null), "auth/accounts", withSignIn(dir, Json.Null).hcursor.downField("auth").downField("accounts").focus.get.mapObject(_.remove("sso")))
    assertEquals(load(dir, without, providers).imperative.map(_.sso), Some(None))
  } } }

  test("a member that the block, a provider, a rule or an identity does not have is refused where the file is read") { directory { dir =>
    val rule = staff("people")
    val good = block(Vector(dummy("people")), Vector(rule))
    Config.load(file(dir, withSignIn(dir, good)))
    val misspelt = Vector(
      "the block" -> good.mapObject(_.add("sesionDays", Json.fromInt(3))),
      "a provider" -> block(Vector(dummy("people").mapObject(_.add("enable", Json.True))), Vector(rule)),
      "a rule" -> block(Vector(dummy("people")), Vector(rule.mapObject(_.add("assert", Json.obj())))),
      "a rule's identity" -> block(Vector(dummy("people")), Vector(Json.obj("name" -> text("one"), "provider" -> text("people"), "outcome" -> text("admit"),
        "identity" -> Json.obj("subject" -> text("subject-of-stan"), "subjects" -> text("subject-of-gail"))))))
    misspelt.foreach((where, sso) => assertEquals(intercept[Fault](Config.load(file(dir, withSignIn(dir, sso)))).code, "config", where))
    val ofUser = identitiesOfAlice(withSignIn(dir, good), Json.obj("provider" -> text("people"), "subject" -> text("subject-of-alice"), "issuer" -> text("people.test")))
    assertEquals(intercept[Fault](Config.load(file(dir, ofUser))).code, "config")
  } }

  test("what the loader refuses is a configuration fault that names the member under auth: an unknown kind, a rule of a provider that is not configured, an identity without the block") { directory { dir => withRegistry { providers =>
    def member(fault: Fault): String = fault.message.takeWhile(_ != ':')
    val kind = refusal(dir, withSignIn(dir, block(Vector(dummy("people"), provider("second", "saml", Json.obj())), Vector(staff("people")))), providers)
    assertEquals(member(kind), "auth.accounts.sso.providers[1].kind")
    assert(kind.message.contains("dummy") && kind.message.contains("oidc"), "the fault of an unknown kind names the kinds the process has")
    val rule = refusal(dir, withSignIn(dir, block(Vector(dummy("people")), Vector(staff("people"), staff("absent").mapObject(_.add("name", text("others")))))), providers)
    assertEquals(member(rule), "auth.accounts.sso.rules[1].provider")
    assert(!rule.message.contains("people"), "the fault of a rule's provider does not list what the configuration holds")
    val accounts = withSignIn(dir, Json.Null).hcursor.downField("auth").downField("accounts").focus.get.mapObject(_.remove("sso"))
    val alone = identitiesOfAlice(set(withSignIn(dir, Json.Null), "auth/accounts", accounts), Json.obj("provider" -> text("people"), "subject" -> text("subject-of-alice")))
    assertEquals(member(refusal(dir, alone, providers)), "auth.users.alice.identities[0].provider")
  } } }

  test("the fault of an identity's unknown provider lists no configured provider, also for a declared user whose id holds the name of a provider's member") { directory { dir => withRegistry { providers =>
    val json = withSignIn(dir, block(Vector(dummy("people")), Vector(staff("people"))))
    val users = json.hcursor.downField("auth").get[Vector[Json]]("users").toOption.get
    val ops = users.head.mapObject(_.add("id", text("ops.settings")).add("login", text("ops")).add("admin", Json.False).add("tokens", Json.arr())
      .add("identities", Json.arr(Json.obj("provider" -> text("absent"), "subject" -> text("subject-of-ops")))))
    val fault = refusal(dir, set(json, "auth/users", Json.fromValues(users :+ ops)), providers)
    assertEquals(fault.message.takeWhile(_ != ':'), "auth.users.ops.settings.identities[0].provider")
    assert(!fault.message.contains("people"), "the fault lists what the configuration holds")
  } } }

  test("a load without a registry refuses a configuration that states provider sign-in and takes the same one without it") { directory { dir =>
    val stated = Config.load(file(dir, withSignIn(dir, block(Vector(dummy("people")), Vector(staff("people")))))).auth
    assertEquals(intercept[Fault](Auth.load(stated)).code, "config")
    assert(Auth.load(stated.copy(accounts = stated.accounts.map(_.copy(sso = None)))).imperative.nonEmpty)
  } }

  test("a production command has the kind oidc and not the kind dummy, and reads the client secret's file") { directory { dir =>
    val secret = text(write(dir, "client.secret", "synthetic-client-secret-not-a-secret"))
    def one(entry: Json): Json = withSignIn(dir, block(Vector(entry), Vector.empty))
    assertEquals(checkConfig(dir, one(oidc("corp", "clientSecretFile" -> secret))), ExitCode.Success)
    assertEquals(checkConfig(dir, one(dummy("corp"))), ExitCode.Error)
    assertEquals(checkConfig(dir, one(oidc("corp", "clientSecretFile" -> text(dir.resolve("absent.secret").toString)))), ExitCode.Error)
  } }

  test("the files of a provider's settings expand $CREDENTIALS_DIRECTORY/ as the server's own files do") { directory { dir =>
    val credentials = Files.createDirectory(dir.resolve("credentials"))
    write(credentials, "sso-corp-client-secret", "synthetic-client-secret-not-a-secret")
    val json = withSignIn(dir, block(Vector(oidc("corp", "clientSecretFile" -> text("$CREDENTIALS_DIRECTORY/sso-corp-client-secret")),
      oidc("workload", "clientAuthentication" -> text("assertion"), "clientAssertionFile" -> text("$CREDENTIALS_DIRECTORY/sso-workload-assertion"),
        "clientAssertionAudience" -> text("https://issuer.example.org"))), Vector.empty))
    assertEquals(MainFixtures.child(dir, Vector.empty, Map("CREDENTIALS_DIRECTORY" -> credentials.toString), 25.seconds, "check-config", file(dir, json).toString), (0, Nil, ""))
  } }

  test("a reload after the client secret was rotated builds the provider again, and a reload of an unchanged secret keeps the one it has") { directory { dir => withRegistry { providers =>
    val secret = dir.resolve("client.secret")
    Files.writeString(secret, "synthetic-first-secret-not-a-secret")
    val config = Config.load(file(dir, withSignIn(dir, block(Vector(oidc("corp", "clientSecretFile" -> text(secret.toString))), Vector.empty)))).auth
    val corp = ProviderName.parse("corp").get
    def reload() = {
      val fingerprint = Auth.withDigests(config, DigestReader.Bounded, providers).imperative.flatMap(_.sso).map(_.providers.head.fingerprint).getOrElse(fail("no provider sign-in"))
      fingerprint -> providers.held(corp, fingerprint).getOrElse(fail("the registry does not hold the provider of the loaded configuration"))
    }
    val (first, built) = reload()
    val (same, kept) = reload()
    assert(first == same && (kept eq built), "an unchanged secret keeps the provider")
    Files.writeString(secret, "synthetic-second-secret-not-a-secret")
    val (rotated, rebuilt) = reload()
    assert(rotated != first && (rebuilt ne built), "a rotated secret gives another provider")
    assertEquals(providers.held(corp, first), None)
  } } }
}
