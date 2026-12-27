package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.nio.file.Files
import java.time.Duration
import ponygirls.auth.boundary.ProviderConfig
import ponygirls.auth.sso.{IdentityProviders,RuleSubject,SignInProviders}
import ponygirls.runtime.CheckedIO

/** Provider sign-in's configuration as Chronicle reads, checks and loads it: the members of the file by their names,
  * a fault with its member and without a value where a fault of the accounts is reported (`config`), a provider's
  * files under the rule of the accounts' key file, and the kinds a process has. */
class ProviderSignInConfigTest extends munit.FunSuite {
  import Config.given
  import SignInFixtures.{everyone,person,provider}
  private val base=AccountFixtures.switchedOn(Fixtures.config())
  private def directory(config: Config) = DeclaredUsers.directoryOf(DeclaredUsers.declared(config))
  private def loadedIn(registry: SignInProviders[CheckedIO],config: Config): Option[ImperativeAccess] = ImperativeAccess.load(config,directory(config),registry)
  private def loaded(config: Config): Option[ImperativeAccess] = SignInFixtures.providers.use(registry => IO.blocking(loadedIn(registry,config))).unsafeRunSync()
  private def production[A](use: SignInProviders[CheckedIO] => A): A = IdentityProviders.resource.use(registry => IO.blocking(use(registry))).unsafeRunSync()
  private def refused(body: => Any): String = { val refusal=intercept[DomainError](body); assertEquals(refusal.code,"config"); refusal.detail }
  private def accounts(sso: String): AccountsConfig =
    Wire.parse(s"""{"enabled":true,"keyFile":${Json.fromString(base.accounts.get.keyFile.get).noSpaces},"sso":$sso}""").as[AccountsConfig].fold(throw _,identity)
  private def secretFile(text: String): String = {
    val file=Files.createTempFile("chronicle-sso-client-",".secret")
    Files.setPosixFilePermissions(file,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"))
    Files.writeString(file,text)
    file.toString
  }
  private def oidc(secret: String): ProviderConfig = ProviderConfig("example","oidc",true,"Example",Json.obj("issuer"->Json.fromString("https://login.example.org"),
    "clientId"->Json.fromString("chronicle"),"clientSecretFile"->Json.fromString(secret)))

  test("the block and a user's identities are read by their names and loaded for the one origin: a value of asserted as one text or a list, an absent member as its standard value") {
    val stated=accounts("""{"sessionDays":3,"otherwise":"review","passwordForm":"folded",
      "providers":[{"name":"acme","kind":"dummy","enabled":true,"label":"Acme","settings":{"people":[{"id":"p","scope":"example.org","subject":"s-1","asserted":{"team":["red","blue"]}}]}},
                   {"name":"spare","kind":"dummy","enabled":false,"label":"Spare","settings":{"people":[{"id":"q","scope":"example.org","subject":"s-9"}]}}],
      "rules":[{"name":"reds","provider":"acme","asserted":{"team":"red"},"outcome":"admit"},
               {"name":"both","provider":"acme","asserted":{"team":["red","blue"]},"outcome":"review"},
               {"name":"one","provider":"acme","identity":{"subject":"s-7"},"outcome":"deny"},
               {"name":"rest","provider":"spare","everyone":true,"outcome":"review"}]}""")
    val user=Wire.parse(s"""{"id":"a","login":"a","passwordHashFile":${Json.fromString(base.users.head.passwordHashFile).noSpaces},"enabled":true,"admin":true,
      "identities":[{"provider":"acme","subject":"s-1"}]}""").as[UserConfig].fold(throw _,identity)
    val config=base.copy(accounts=Some(stated),users=user::base.users.filterNot(_.id=="a"))
    config.validateSettings()
    val signIn=loaded(config).get.settings.sso.get
    assertEquals((signIn.origin.toString,signIn.sessionLifetime,signIn.otherwise.text,signIn.passwordForm.text),(config.allowedOrigin,Duration.ofDays(3),"review","folded"))
    assertEquals(signIn.providers.map(found => (found.name.value,found.kind.value,found.enabled,found.label)),Vector(("acme","dummy",true,"Acme"),("spare","dummy",false,"Spare")))
    assertEquals(signIn.rules.map(rule => (rule.name.value,rule.provider.value,rule.outcome.text)),Vector(("reds","acme","admit"),("both","acme","review"),("one","acme","deny"),("rest","spare","review")))
    assertEquals(signIn.rules.map(_.subject).collect { case RuleSubject.Asserting(requirements) => requirements.map(found => found.attribute.value -> found.values) },
      Vector(Vector("team"->Set("red")),Vector("team"->Set("red","blue"))))
    assertEquals(signIn.rules.map(_.subject).collect { case RuleSubject.Exactly(scope,subject) => scope -> subject },Vector("example.org"->"s-7"))
    assertEquals(signIn.declared.toVector.map((key,owner) => (key.provider.value,key.scope,key.subject,owner)),Vector(("acme","example.org","s-1","a")))
    // Nothing of the block: the standard values.
    val bare=loaded(base.copy(accounts=Some(accounts("{}")))).get.settings.sso.get
    assertEquals((bare.sessionLifetime,bare.otherwise.text,bare.passwordForm.text,bare.providers,bare.rules),(Duration.ofDays(7),"deny","shown",Vector.empty,Vector.empty))
  }

  test("a file without the block and without identities is read to the values of before, and loads settings without provider sign-in") {
    val stated=Wire.parse(s"""{"enabled":true,"keyFile":${Json.fromString(base.accounts.get.keyFile.get).noSpaces}}""").as[AccountsConfig].fold(throw _,identity)
    assertEquals(stated,AccountsConfig(true,base.accounts.get.keyFile,SignupConfig(false,AccountsConfig.defaultRequireApproval,AccountsConfig.defaultMaxUsers),
      EnrollmentConfig(false,AccountsConfig.defaultEnrollmentTtlSeconds),None,Nil))
    assertEquals(Wire.parse("""{"id":"z","login":"z","passwordHashFile":"/run/z","enabled":true}""").as[UserConfig].toOption,Some(UserConfig("z","z","/run/z",true,false)))
    assertEquals(loaded(base).get.settings.sso,None)
  }

  test("a fault of the block is refused as a fault of the accounts is, with its member as the file spells it and nothing of its value") {
    val people=provider("acme",person("p","s-1","dana"))
    // What needs neither a file nor a provider is refused where the file is checked.
    val off=SignInFixtures.withSignIn(base,Vector(people),Vector.empty)
    assert(refused(off.copy(accounts=off.accounts.map(_.copy(enabled=false,signup=SignupConfig(false,true,100)))).validateSettings()).startsWith("accounts.sso "))
    val ghost=refused(SignInFixtures.withSignIn(base,Vector(people),Vector(everyone("ghost-provider","admit"))).validateSettings())
    assert(ghost.startsWith("accounts.sso.rules[0].provider ") && !ghost.contains("ghost-provider"),ghost)
    val days=refused(SignInFixtures.withSignIn(base,Vector(people),Vector.empty,sessionDays=91).validateSettings())
    assert(days.startsWith("accounts.sso.sessionDays ") && !days.contains("91"),days)
    val stray=base.copy(users=base.users.map(user => if(user.id=="b") user.copy(identities=Vector(UserIdentityConfig("acme",None,"s-2"))) else user))
    assert(refused(stray.validateSettings()).startsWith("users.b.identities[0].provider "),"an identity without the block names a provider that is not configured")
    // What needs the provider is refused where the accounts' key file is read.
    val scoped=SignInFixtures.withSignIn(stray.copy(users=stray.users.map(user => user.copy(identities=user.identities.map(_.copy(scope=Some("example.org")))))),Vector(people),Vector.empty)
    scoped.validateSettings()
    assert(refused(loaded(scoped)).startsWith("users.b.identities[0].scope "),"a scope given for a provider that has one")
  }

  test("a provider's secret file in the Nix store is refused through the loading, by its member and without its path; the same provider with a runtime file loads; the kinds are production's") {
    // By the rule of the accounts' key file: the path as it resolves, not as it is spelled.
    val stored="/run/../nix/store/00000000000000000000000000000000-example/client-secret"
    val detail=production(registry => refused(loadedIn(registry,SignInFixtures.withSignIn(base,Vector(oidc(stored)),Vector.empty))))
    assert(detail.startsWith("accounts.sso.providers[0].settings.clientSecretFile ") && !detail.contains("/nix/store") && !detail.contains("client-secret"),detail)
    // Refused for where it is, which is another fault than a runtime file that cannot be read.
    val missing=production(registry => refused(loadedIn(registry,SignInFixtures.withSignIn(base,Vector(oidc("/run/chronicle-no-such-directory/client-secret")),Vector.empty))))
    assert(missing.startsWith("accounts.sso.providers[0].settings.clientSecretFile ") && missing!=detail,missing)
    val secret="synthetic-client-secret-0123456789"
    val runtime=production(registry => loadedIn(registry,SignInFixtures.withSignIn(base,Vector(oidc(secretFile(secret))),Vector.empty)))
    assertEquals(runtime.get.settings.sso.get.providers.map(_.name.value),Vector("example"))
    assert(!runtime.get.settings.toString.contains(secret),"the settings hold no secret")
    // No configuration selects the `dummy` kind in a process's registry, and an `Auth` that is given no registry has no kind at all.
    val dummy=SignInFixtures.withSignIn(base,Vector(provider("acme",person("p","s-1","dana"))),Vector.empty)
    assert(production(registry => refused(loadedIn(registry,dummy))).startsWith("accounts.sso.providers[0].kind "))
    MemoryAdapter.store(Fixtures.config()) { s =>
      assert(refused(s.auth(dummy)).startsWith("accounts.sso.providers[0].kind "))
      assertEquals(s.auth(base).accounts.flatMap(_.settings.sso),None)
    }
  }
}
