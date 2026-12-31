package ponygirls.auth.sso

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import io.circe.{Json, JsonObject}
import java.net.URI
import java.time.{Duration, Instant}
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicReference}
import ponygirls.auth.*
import ponygirls.auth.boundary.{DeclaredIdentityConfig, IdentityConfig, KeyFilePolicy, ProviderConfig, RuleConfig, SignInConfig, SignInSettings}
import ponygirls.runtime.CheckedIO
import scala.concurrent.duration.*

/** The dispatcher of provider sign-in over the registry of a mock world, the in-memory account storage and the
  * runtime's own limits (sso design R54, R59, R64, R69, R90, R92). The provider `acme` is the kind `oidc` against
  * `TestIssuer` on the memory transport; `people` is the kind `dummy`. Invented names throughout. */
final class SignInDispatcherSuite extends munit.FunSuite {
  private val Start = Instant.parse("2027-01-01T12:00:00Z")
  private val Origin = "https://tool.example.org"
  private val Issuer = "https://issuer.example.org"
  private val Secret = "zz-client-secret-not-a-secret"
  private val SecretFile = "/run/credentials/oidc-client-secret"
  private val Client = "192.0.2.1"
  private lazy val key = TestIssuer.key("key-1", 2048)
  private def text(value: String): Json = Json.fromString(value)
  private val ada = JsonObject("sub" -> text("subject-zz-17"), "preferred_username" -> text("Ada.Lovelace@example.org"), "name" -> text("Ada Zz Lovelace"),
    "email" -> text("ada.l@mail.example.org"), "groups" -> Json.arr(text("staff")))
  private def person(id: String, teams: String*): Json = Json.obj("id" -> text(id), "scope" -> text("people.example"), "subject" -> text(s"subject-of-$id"),
    "login" -> text(id), "asserted" -> Json.obj("team" -> Json.fromValues(teams.map(text))))
  private val People = Vector(person("stan", "staff"), person("gail", "guests"), person("lee", "leavers")) ++ (1 to 7).map(number => person(s"visitor-$number", "visitors"))

  private final case class Returned(path: String, word: String, members: Map[String, String])
  private def returned(answer: SignInAnswer): Returned = {
    val Array(path, fragment) = answer.location.split("#account-sso=", 2)
    val word +: members = fragment.split("&").toVector: @unchecked
    Returned(path, word, members.map(member => member.takeWhile(_ != '=') -> member.dropWhile(_ != '=').drop(1)).toMap)
  }

  /** A registry of one provider whose two operations are the effects given: for what no kind of a mock world does. */
  private final class Scripted(authorizing: CheckedIO[ProviderRefusal, URI], identifying: CheckedIO[ProviderRefusal, ExternalIdentity]) extends SignInProviders[CheckedIO] {
    val name: ProviderName = ProviderWorld.name("scripted")
    val kind: ProviderKindName = ProviderKindName.parse("scripted").get
    private val one = new IdentityProvider[CheckedIO] {
      val fingerprint: ProviderFingerprint = ProviderFingerprint.of(kind, Json.obj(), Vector.empty)
      val descriptor: ProviderDescriptor = ProviderDescriptor(kind, Vector.empty, Some("scripted.example"), Assertable.Attributes(Set.empty), None)
      def authorization(flow: Flow, redirect: RedirectAddress): CheckedIO[ProviderRefusal, URI] = authorizing
      def identify(flow: Flow, redirect: RedirectAddress, code: String, issuer: Option[String]): CheckedIO[ProviderRefusal, ExternalIdentity] = identifying
    }
    def kinds: Vector[ProviderKindName] = Vector(kind)
    def provider(name: ProviderName, kind: ProviderKindName, settings: Json, secrets: ponygirls.auth.boundary.DigestReader): Either[SignInConfigFault, IdentityProvider[CheckedIO]] = Right(one)
    def held(name: ProviderName, fingerprint: ProviderFingerprint): Option[IdentityProvider[CheckedIO]] = Option.when(fingerprint == one.fingerprint)(one)
    def configured: ConfiguredProvider = ConfiguredProvider(name, kind, true, "Scripted", one.fingerprint, one.descriptor.scope)
    val identity: ExternalIdentity = ExternalIdentity(IdentityKey(name, "scripted.example", "subject-1"), IdentityDisplay(Some("scripted-person"), None, None), Asserted(Map.empty))
  }

  private final class World(gate: Resource[IO, CredentialGate], otherwise: String, scripted: Option[Scripted]) {
    val clock = new MovableClock(Start)
    val issuer = new TestIssuer(Issuer, clock, "client", TestIssuer.Client.Basic(Secret), key)
    /** Runs on the calling thread before the issuer answers a request. */
    val beforeIssuer = new AtomicReference[ProviderRequest => Unit](_ => ())
    val mock: ProviderWorld = ProviderWorld.mock(MemoryHosts(Map("issuer.example.org" -> { request => beforeIssuer.get.apply(request); issuer(request) })), ProviderWorld.clock(clock))
    UnitsOpen.providerCalls(mock.memory)
    private val vault = TotpVault.parse(Secrets.generate(), "svc").fold(throw _, identity)
    private val base = ImperativeSettings("svc", false, true, false, 50, Duration.ofHours(24), "Service", Set.empty, vault)
    val declared: DeclaredDirectory = DeclaredDirectory(Vector(AccountUser("operator", "human", "Operator", Some("operator"),
      Some(FastPasswordHasher.hash("synthetic-password".toCharArray)), true, AccountOrigin.Declarative)), Set("operator"))
    private def rule(name: String, provider: String, attribute: String, value: String, outcome: String): RuleConfig =
      RuleConfig(name, provider, false, Vector(attribute -> Vector(value)), None, outcome)
    def config(people: Vector[Json]): SignInConfig = SignInConfig(Some(Origin), 7, otherwise, "shown", Vector(
      ProviderConfig("acme", "oidc", true, "Acme", Json.obj("issuer" -> text(Issuer), "clientId" -> text("client"), "clientSecretFile" -> text(SecretFile),
        "asserted" -> Json.obj("groups" -> text("groups")))),
      ProviderConfig("people", "dummy", true, "People", Json.obj("people" -> Json.fromValues(people))),
      ProviderConfig("off", "dummy", false, "Off", Json.obj("people" -> Json.arr(person("nobody"))))),
      Vector(rule("leavers", "people", "team", "leavers", "deny"), rule("staff", "people", "team", "staff", "admit"), rule("guests", "people", "team", "guests", "review"),
        rule("acme-leavers", "acme", "groups", "leavers", "deny"), rule("acme-staff", "acme", "groups", "staff", "admit"), rule("acme-guests", "acme", "groups", "guests", "review")))
    /** `assigned`: the people of the provider `people` whose identity configuration assigns to the declared user. */
    def loaded(people: Vector[Json], assigned: Vector[String] = Vector.empty): Option[ImperativeSettings] = SignInSettings.load(Some(base), Some(config(people)),
      assigned.map(id => DeclaredIdentityConfig("operator", "people", IdentityConfig(None, s"subject-of-$id"))), declared, Vector(Origin),
      KeyFilePolicy.LiteralStorePrefix, ProviderWorld.files(SecretFile -> Secret), mock.providers).fold(fault => fail(s"refused: $fault"), identity)
    /** The configuration of the units and, unless a case gives another, of the requests. */
    @volatile var settings: Option[ImperativeSettings] = scripted.fold(loaded(People))(double => Some(base.copy(sso = Some(ExternalSignIn(URI.create(Origin),
      Vector(double.configured), Vector(AdmissionRule(RuleName.parse("all").get, double.name, RuleSubject.Everyone, RuleOutcome.Admit)), RuleOutcome.Deny,
      Duration.ofDays(7), PasswordForm.Shown, Map.empty)))))
    val flows: FlowSeal = vault.flows

    val memory = new MemoryAccountStorage(clock)
    val storage: AccountStorage = UnitsOpen.counted(memory)
    storage.transaction(_.installDeclared(declared, declared.users)).unsafeRunSync()
    val transactions: ImperativeUnit[CheckedIO] = new ImperativeUnit[CheckedIO] {
      def run[A](derived: Derived)(work: ImperativeAccounts => A): CheckedIO[AccountAbort, A] = AccountIO.password(storage.transaction { store =>
        val current = settings
        work(store.imperative(current, declared, () => store.directory(current, declared), derived, clock, new LifecycleRecord))
      })
    }
    private val (runtime, release) = ImperativeRuntime.resource(clock, new PasswordDerivations(FastPasswordHasher), gate,
      Some(scripted.getOrElse(mock.providers))).allocated.unsafeRunSync()
    val dispatcher: SignInDispatch[CheckedIO] = runtime.signIn.getOrElse(fail("the runtime has no sign-in dispatcher"))
    /** A request of the account plane's dispatcher by the session `secret`, with its owner's actor binding. */
    def administering(secret: String, path: String, body: Json): AccountReply = {
      val credential = storage.read(store => store.browser(store.directory(settings, declared), secret)).unsafeRunSync()
      runtime.api.program.api.handle(settings, declared, transactions, AccountRequest("POST", path, Some(body), credential.map(found => AccountJson.actor(found.userId)).toVector,
        credential, Some(secret), Client)).rethrow.unsafeRunSync()
    }
    /** `GET /admin/sign-in` by the session `secret`, from the client `client`. */
    def methods(secret: String, client: String): AccountReply = {
      val credential = storage.read(store => store.browser(store.directory(settings, declared), secret)).unsafeRunSync()
      dispatcher.methods(settings, transactions, AccountRequest("GET", "/admin/sign-in", None, Vector.empty, credential, Some(secret), client)).rethrow.unsafeRunSync()
    }
    def close(): Unit = { release.unsafeRunSync(); mock.close() }

    def starting(provider: String, client: String, returnTo: Json): IO[SignInStarted] =
      dispatcher.start(settings, SignInStart(provider, Some(Json.obj("returnTo" -> returnTo)), client)).rethrow
    def start(provider: String, client: String = Client, returnTo: String = "/"): SignInStarted = starting(provider, client, text(returnTo)).unsafeRunSync()
    def location(started: SignInStarted): URI = URI.create(started.reply.body.hcursor.get[String]("location").fold(throw _, identity))
    def state(started: SignInStarted): String = TlsHosts.query(location(started))("state")
    def completing(provider: String, started: SignInStarted, code: Option[String], client: String = Client, error: Option[String] = None,
        issuer: Option[String] = None, state: Option[String] = None, flow: Option[Option[String]] = None, under: Option[Option[ImperativeSettings]] = None): IO[SignInAnswer] =
      dispatcher.complete(under.getOrElse(settings), transactions, SignInReturn(provider, code, state.orElse(Some(this.state(started))), error, issuer,
        flow.getOrElse(started.flow), None, client)).map(_.merge)
    /** One sign-in of `person` at the issuer, the browser's part played here. */
    def acme(person: JsonObject, client: String = Client): SignInAnswer = {
      val started = start("acme", client)
      completing("acme", started, Some(issuer.authorize(location(started), person)), client).unsafeRunSync()
    }
    /** One sign-in of the person `id` of the kind `dummy`, whose code is the person's id. */
    def people(id: String, client: String = Client): SignInAnswer = completing("people", start("people", client), Some(id), client).unsafeRunSync()
    def session(answer: SignInAnswer): Option[AccountCredential] = answer.session match {
      case CookieEffect.Set(secret) => storage.read(store => store.browser(store.directory(settings, declared), secret)).unsafeRunSync()
      case CookieEffect.Keep => None
    }
  }
  private def world[A](gate: Resource[IO, CredentialGate] = CredentialGate.resource, otherwise: String = "deny", scripted: Option[Scripted] = None)(body: World => A): A = {
    val made = new World(gate, otherwise, scripted)
    try UnitsOpen.guarded(body(made)) finally made.close()
  }
  private def fields(answer: SignInAnswer): Vector[Map[String, String]] = answer.events.map(_.fields.toMap)

  test("start answers the provider's address and a flow that this service opens for this provider with the return path; the address is the issuer's over https, or the service's own for the kind dummy") { world() { w =>
    val started = w.start("acme", returnTo = "/notes?tag=a b")
    assertEquals(started.reply.status, 200)
    assert(w.location(started).toString.startsWith(Issuer + "/authorize?"))
    val flow = started.flow.flatMap(w.flows.open(ProviderWorld.name("acme"), _, w.clock.instant())).getOrElse(fail("the flow does not open"))
    assertEquals((flow.returnTo.value, flow.state, flow.expires), ("/notes?tag=a b", w.state(started), Start.plusSeconds(600)))
    assertEquals(TlsHosts.query(w.location(started)).get("redirect_uri"), Some(Origin + "/api/account/v1/sso/acme/callback"))
    assert(Vector(flow.state, flow.nonce, flow.verifier).distinct.size == 3 && Vector(flow.state, flow.nonce, flow.verifier).forall(Secrets.canonical))
    assert(w.location(w.start("people")).toString.startsWith(Origin + "/api/account/v1/sso/people/callback?"))
  }}
  test("start is not-found for a provider that is absent, switched off or no name, and with the master switch off; such requests are not counted") { world() { w =>
    def status(provider: String, settings: Option[ImperativeSettings]): (Int, Option[String]) =
      w.dispatcher.start(settings, SignInStart(provider, Some(Json.obj("returnTo" -> text("/"))), Client)).rethrow.map(started => started.reply.status -> started.flow).unsafeRunSync()
    (1 to 40).foreach(_ => assertEquals(status("gone", w.settings), (404, None)))
    assertEquals(status("off", w.settings), (404, None))
    assertEquals(status("Not A Name", w.settings), (404, None))
    assertEquals(status("people", None), (404, None))
    assertEquals(status("people", w.settings.map(_.copy(sso = None))), (404, None))
    assertEquals(w.start("people").reply.status, 200)
  }}
  test("start refuses a body that is not exactly a return path of the own origin") { world() { w =>
    def status(body: Option[Json]): Int = w.dispatcher.start(w.settings, SignInStart("people", body, Client)).rethrow.unsafeRunSync().reply.status
    assertEquals(status(None), 400)
    assertEquals(status(Some(Json.obj())), 400)
    assertEquals(status(Some(Json.obj("returnTo" -> text("/"), "more" -> text("x")))), 400)
    assertEquals(status(Some(Json.obj("returnTo" -> Json.fromInt(1)))), 400)
    assertEquals(status(Some(Json.obj("returnTo" -> text("https://elsewhere.example/")))), 400)
    assertEquals(status(Some(Json.obj("returnTo" -> text("/")))), 200)
  }}
  test("thirty starts a minute for a client; another client and the next minute are admitted") { world() { w =>
    (1 to 30).foreach(number => assertEquals(w.start("people").reply.status, 200, s"start $number"))
    val refused = w.start("people")
    assertEquals((refused.reply.status, refused.reply.retryAfterSeconds, refused.flow), (429, Some(60L), None))
    assertEquals(w.start("people", client = "192.0.2.2").reply.status, 200)
    w.clock.advance(Duration.ofSeconds(60))
    assertEquals(w.start("people").reply.status, 200)
  }}
  test("a request that is not the callback of a start made here is counted in no window: after more of them than the window holds, without a flow cookie and with a state that is not the cookie's, the person's own callback is taken") { world() { w =>
    val started = w.start("people", returnTo = "/notes")
    (1 to 40).foreach(_ => assertEquals(returned(w.completing("people", started, Some("stan"), flow = Some(None)).unsafeRunSync()), Returned("/", "failed", Map.empty)))
    (1 to 40).foreach(_ => assertEquals(returned(w.completing("people", started, Some("stan"), state = Some(Secrets.generate())).unsafeRunSync()), Returned("/", "failed", Map.empty)))
    assertEquals(returned(w.completing("people", started, Some("stan")).unsafeRunSync()), Returned("/notes", "ok", Map("provider" -> "people", "user" -> "stan")))
  }}
  test("one flow replayed: its thirty-first callback within a minute is rate-limited, returns to the flow's path, and the provider is not asked for it; the next minute admits again") { world() { w =>
    val started = w.start("acme", returnTo = "/notes")
    val code = Some(w.issuer.authorize(w.location(started), ada))
    assertEquals(returned(w.completing("acme", started, code).unsafeRunSync()).word, "ok")
    // The provider takes a code once: each replay asks it and is `failed`.
    (2 to 30).foreach(number => assertEquals(returned(w.completing("acme", started, code).unsafeRunSync()).word, "failed", s"callback $number"))
    val asked = w.mock.memory.requests.size
    val limited = w.completing("acme", started, code).unsafeRunSync()
    assertEquals((returned(limited), limited.session, limited.events, w.mock.memory.requests.size),
      (Returned("/notes", "rate-limited", Map.empty), CookieEffect.Keep, Vector.empty, asked))
    assertEquals(returned(w.completing("acme", started, code, client = "192.0.2.2").unsafeRunSync()).word, "failed")
    w.clock.advance(Duration.ofSeconds(60))
    assertEquals(returned(w.completing("acme", started, code).unsafeRunSync()).word, "failed")
    assertEquals(w.mock.memory.requests.size, asked + 2)
  }}
  test("the Cats boundary of a service with its own transaction owner: a sign-in through it, and a unit that fails outside every declared refusal is the outcome unavailable") { world() { w =>
    val api = new SignInApi(w.dispatcher)
    val units = new ImperativeTransactions {
      def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] = w.transactions.run(derived)(work).rethrow
    }
    val broken = new ImperativeTransactions {
      def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] = IO.raiseError(new IllegalStateException("synthetic storage outage"))
    }
    def through(transactions: ImperativeTransactions): SignInAnswer = {
      val started = api.start(w.settings, SignInStart("people", Some(Json.obj("returnTo" -> text("/notes"))), Client)).unsafeRunSync()
      api.complete(w.settings, transactions, SignInReturn("people", Some("stan"), Some(w.state(started)), None, None, started.flow, None, Client)).unsafeRunSync()
    }
    assertEquals(returned(through(units)), Returned("/notes", "ok", Map("provider" -> "people", "user" -> "stan")))
    val failed = through(broken)
    assertEquals((returned(failed), failed.session, failed.events), (Returned("/", "unavailable", Map.empty), CookieEffect.Keep, Vector.empty))
  }}

  test("a sign-in that a rule admits makes an account and a session that the store holds; the event names the account, that it was made, and the provider; the next sign-in finds the account") { world() { w =>
    val first = w.acme(ada)
    assertEquals(returned(first), Returned("/", "ok", Map("provider" -> "acme", "user" -> "ada-lovelace")))
    assertEquals(w.session(first).map(_.userId), Some("ada-lovelace"))
    assertEquals(fields(first), Vector(Map("event" -> "account.sso.signed-in", "target" -> "ada-lovelace", "outcome" -> "created", "clientAddress" -> Client, "provider" -> "acme")))
    val second = w.acme(ada, client = "192.0.2.9")
    assertEquals(returned(second).members.get("user"), Some("ada-lovelace"))
    assertEquals(fields(second), Vector(Map("event" -> "account.sso.signed-in", "target" -> "ada-lovelace", "clientAddress" -> "192.0.2.9", "provider" -> "acme")))
  }}
  test("review, refusal and their events: an application is pending with its username; a denied stranger and a denied account are one word; no session for either") { world() { w =>
    val applied = w.people("gail")
    assertEquals((returned(applied), applied.session), (Returned("/", "pending", Map("provider" -> "people", "user" -> "gail")), CookieEffect.Keep))
    assertEquals(fields(applied), Vector(Map("event" -> "account.sso.applied", "target" -> "gail", "outcome" -> "created", "clientAddress" -> Client, "provider" -> "people")))
    assertEquals(fields(w.people("gail")), Vector(Map("event" -> "account.sso.applied", "target" -> "gail", "clientAddress" -> Client, "provider" -> "people")))
    val stranger = w.people("lee")
    assertEquals((returned(stranger), stranger.session), (Returned("/", "refused", Map("provider" -> "people")), CookieEffect.Keep))
    assertEquals(fields(stranger), Vector(Map("event" -> "account.sso.refused", "outcome" -> "denied", "clientAddress" -> Client, "provider" -> "people")))
    // Stan has an account; the same person, now asserted to have left, is refused with the account as the target.
    assertEquals(returned(w.people("stan")).word, "ok")
    w.settings = w.loaded(person("stan", "leavers") +: People.drop(1) :+ person("sam", "staff"))
    val left = w.people("stan")
    assertEquals((returned(left), left.session), (returned(stranger), CookieEffect.Keep))
    assertEquals(fields(left), Vector(Map("event" -> "account.sso.refused", "target" -> "stan", "outcome" -> "denied", "clientAddress" -> Client, "provider" -> "people")))
  }}
  test("the person's refusal at the provider is cancelled, another error is failed; both name the provider, return to the path and write no event") { world() { w =>
    val started = w.start("people", returnTo = "/a b?q=\u00e9")
    val cancelled = w.completing("people", started, None, error = Some("access_denied")).unsafeRunSync()
    assertEquals((returned(cancelled), cancelled.session, cancelled.events), (Returned("/a%20b?q=%C3%A9", "cancelled", Map("provider" -> "people")), CookieEffect.Keep, Vector.empty))
    val failed = w.completing("people", started, Some("stan"), error = Some("server_error")).unsafeRunSync()
    assertEquals((returned(failed), failed.session, failed.events), (Returned("/a%20b?q=%C3%A9", "failed", Map("provider" -> "people")), CookieEffect.Keep, Vector.empty))
    val nothing = w.completing("people", started, None).unsafeRunSync()
    assertEquals((returned(nothing).word, nothing.events), ("failed", Vector.empty))
  }}

  test("a callback that is not this browser's own attempt is failed, names nothing, returns to the root, writes no event, and the provider is not asked: no cookie, another state, another provider's cookie, another key, a flow past its end") { world() { w =>
    val started = w.start("acme")
    val code = Some(w.issuer.authorize(w.location(started), ada))
    val other = w.start("people")
    val foreign = TotpVault.parse(Secrets.generate(), "svc").fold(throw _, identity).flows
      .seal(Flow(ProviderWorld.name("acme"), w.state(started), Secrets.generate(), Secrets.generate(), ReturnPath.parse("/").get, Start.plusSeconds(600)))
    def refused(answer: IO[SignInAnswer])(using munit.Location): Unit = {
      val got = answer.unsafeRunSync()
      assertEquals((returned(got), got.session, got.events), (Returned("/", "failed", Map.empty), CookieEffect.Keep, Vector.empty))
    }
    refused(w.completing("acme", started, code, flow = Some(None)))
    refused(w.completing("acme", started, code, state = Some(Secrets.generate())))
    refused(w.completing("acme", started, code, flow = Some(other.flow), state = Some(w.state(other))))
    refused(w.completing("acme", started, code, flow = Some(Some(foreign))))
    refused(w.dispatcher.complete(w.settings, w.transactions, SignInReturn("acme", code, None, None, None, started.flow, None, Client)).map(_.merge))
    w.clock.advance(Duration.ofSeconds(600))
    refused(w.completing("acme", started, code))
    assertEquals(w.issuer.requests("/token"), Vector.empty)
    // The same attempt one second before its end is the person's own.
    w.clock.advance(Duration.ofSeconds(-1))
    assertEquals(returned(w.completing("acme", started, code).unsafeRunSync()).word, "ok")
  }}
  test("a callback replayed with its cookie, state and code is failed: the provider takes a code once") { world() { w =>
    val started = w.start("acme")
    val code = Some(w.issuer.authorize(w.location(started), ada))
    val first = w.completing("acme", started, code).unsafeRunSync()
    val replayed = w.completing("acme", started, code).unsafeRunSync()
    assertEquals((returned(first).word, returned(replayed).word, replayed.session, replayed.events), ("ok", "failed", CookieEffect.Keep, Vector.empty))
  }}
  test("an iss of the query that is not the provider's issuer is failed without a call and without an event; the issuer's own is taken") { world() { w =>
    val started = w.start("acme")
    val code = Some(w.issuer.authorize(w.location(started), ada))
    val mixed = w.completing("acme", started, code, issuer = Some("https://other.example.org")).unsafeRunSync()
    assertEquals((returned(mixed), mixed.events, w.issuer.requests("/token")), (Returned("/", "failed", Map("provider" -> "acme")), Vector.empty, Vector.empty))
    assertEquals(returned(w.completing("acme", started, code, issuer = Some(Issuer)).unsafeRunSync()).word, "ok")
  }}
  test("a code the provider does not take writes no event; an answer that fails a check after the exchange writes the check and nothing of the answer; an unreachable provider is unavailable") { world() { w =>
    val unknown = w.completing("acme", w.start("acme"), Some("code-nobody-was-given")).unsafeRunSync()
    assertEquals((returned(unknown), unknown.session, unknown.events), (Returned("/", "failed", Map("provider" -> "acme")), CookieEffect.Keep, Vector.empty))
    w.issuer.forged = w.issuer.forged.copy(claims = _.add("aud", text("another-client")))
    val forged = w.acme(ada)
    assertEquals((returned(forged), forged.session), (Returned("/", "failed", Map("provider" -> "acme")), CookieEffect.Keep))
    assertEquals(fields(forged), Vector(Map("event" -> "account.sso.failed", "outcome" -> "audience", "clientAddress" -> Client, "provider" -> "acme")))
    w.issuer.forged = TestIssuer.Forged(identity, identity, TestIssuer.Signing.Own)
    val started = w.start("acme")
    val code = Some(w.issuer.authorize(w.location(started), ada))
    w.mock.memory.failNext(TransportFailure.Unreachable)
    val unreachable = w.completing("acme", started, code).unsafeRunSync()
    assertEquals((returned(unreachable), unreachable.session, unreachable.events), (Returned("/", "unavailable", Map.empty), CookieEffect.Keep, Vector.empty))
  }}
  test("nothing a sign-in was given or learned is in an event or in the browser's address: the code, the state, the flow's secrets, the token, the client's secret, what the provider reported") { world() { w =>
    val started = w.start("acme")
    val code = w.issuer.authorize(w.location(started), ada)
    val flow = started.flow.flatMap(w.flows.open(ProviderWorld.name("acme"), _, w.clock.instant())).getOrElse(fail("the flow does not open"))
    val signedIn = w.completing("acme", started, Some(code)).unsafeRunSync()
    w.issuer.forged = w.issuer.forged.copy(claims = _.add("nonce", text("another-nonce")))
    val failedStart = w.start("acme")
    val failedCode = w.issuer.authorize(w.location(failedStart), ada)
    val failed = w.completing("acme", failedStart, Some(failedCode)).unsafeRunSync()
    assertEquals((returned(signedIn).word, returned(failed).word, failed.events.map(_.outcome)), ("ok", "failed", Vector(Some("nonce"))))
    val written = Vector(signedIn, failed).flatMap(answer => answer.location +: answer.events.flatMap(_.fields.map(_._2))) ++ Vector(signedIn, failed).map(_.toString)
    val secrets = Vector(code, failedCode, flow.state, flow.nonce, flow.verifier, w.state(failedStart), Secret, SecretFile, "subject-zz-17", "Ada.Lovelace@example.org",
      "Ada Zz Lovelace", "ada.l@mail.example.org") ++ w.issuer.issued.flatMap(token => token +: token.split('.').toVector) ++ started.flow
    assert(w.issuer.issued.size == 2)
    secrets.foreach(secret => assert(!written.exists(_.contains(secret)), "an event or an address holds what it must not"))
    assert(Vector(signedIn, failed).flatMap(_.events).forall(_.fields.forall(field => AccountEvent.Allowlist.contains(field._1))))
  }}

  test("a declared user's sign-in that ended the account its identity signed in to before answers ok and writes that event first and the sign-in's after it; " +
      "the read of the sign-in methods writes what the unit that proved its administrator ended, also where that unit ended the caller's own account and the read is refused") { world() { w =>
    def secretOf(answer: SignInAnswer): String = answer.session match {
      case CookieEffect.Set(secret) => secret
      case CookieEffect.Keep => fail(s"no session in $answer")
    }
    def superseded(account: String, outcome: String, client: String): Map[String, String] =
      Map("event" -> "account.sso.superseded", "target" -> account, "outcome" -> outcome, "clientAddress" -> client, "provider" -> "people", "declared" -> "operator")
    // Stan and Sam have accounts in use, Gail has an application.
    val people = People :+ person("sam", "staff")
    w.settings = w.loaded(people)
    val sam = secretOf(w.people("sam"))
    assertEquals((returned(w.people("stan")).word, returned(w.people("gail")).word), ("ok", "pending"))
    w.clock.advance(Duration.ofSeconds(1))
    w.settings = w.loaded(people, assigned = Vector("stan"))
    val signedIn = w.people("stan", client = "192.0.2.7")
    assertEquals(returned(signedIn), Returned("/", "ok", Map("provider" -> "people", "user" -> "operator")))
    assertEquals(fields(signedIn), Vector(superseded("stan", "disabled", "192.0.2.7"),
      Map("event" -> "account.sso.signed-in", "target" -> "operator", "clientAddress" -> "192.0.2.7", "provider" -> "people")))
    val operator = secretOf(signedIn)
    assertEquals(w.administering(operator, "/admin/users/sam/admin", Json.obj("admin" -> Json.True, "currentPassword" -> text("synthetic-password"))).status, 200)

    w.settings = w.loaded(people, assigned = Vector("stan", "gail"))
    val read = w.methods(operator, "192.0.2.8")
    assertEquals((read.status, read.events.map(_.fields.toMap)), (200, Vector(superseded("gail", "deleted", "192.0.2.8"))))
    val again = w.methods(operator, "192.0.2.8")
    assertEquals((again.status, again.events), (200, Vector.empty))
    // Sam, an administrator, reads them once his own identity is assigned: the unit ends his account, and he is refused.
    w.settings = w.loaded(people, assigned = Vector("stan", "gail", "sam"))
    val refused = w.methods(sam, "192.0.2.9")
    assertEquals((refused.status, refused.events.map(_.fields.toMap)), (401, Vector(superseded("sam", "disabled", "192.0.2.9"))))
    assert((signedIn.events ++ read.events ++ refused.events).forall(_.fields.forall(field => AccountEvent.Allowlist.contains(field._1))))
  }}

  test("with the window of new applications full an admitted identity signs in, an application that a rule names is made, and an application that no rule names writes nothing and is rate-limited") { world(otherwise = "review") { w =>
    // An admitted sign-in gives its slot back: six of them leave the client's five slots free.
    (1 to 6).foreach(_ => assertEquals(returned(w.people("stan")).word, "ok"))
    (1 to 5).foreach(number => assertEquals(returned(w.people(s"visitor-$number")), Returned("/", "pending", Map("provider" -> "people", "user" -> s"visitor-$number"))))
    val before = w.memory.imperativeUserWrites
    val deferred = w.people("visitor-6")
    assertEquals((returned(deferred), deferred.session, deferred.events, w.memory.imperativeUserWrites), (Returned("/", "rate-limited", Map.empty), CookieEffect.Keep, Vector.empty, before))
    assertEquals(returned(w.people("stan")).word, "ok")
    assertEquals(returned(w.people("gail")), Returned("/", "pending", Map("provider" -> "people", "user" -> "gail")))
    // A visitor who has an application is told so with the window full, and another client's first visit is taken.
    assertEquals(returned(w.people("visitor-1")).word, "pending")
    assertEquals(returned(w.people("visitor-7", client = "192.0.2.77")).word, "pending")
  }}

  test("a provider that a reload replaced between start and callback is unavailable for the request that holds the older settings") { world() { w =>
    val older = w.settings
    val started = w.start("people")
    w.settings = w.loaded(People :+ person("newcomer", "staff"))
    val stale = w.completing("people", started, Some("stan"), under = Some(older)).unsafeRunSync()
    assertEquals((returned(stale), stale.session, stale.events), (Returned("/", "unavailable", Map.empty), CookieEffect.Keep, Vector.empty))
    assertEquals(w.dispatcher.start(older, SignInStart("people", Some(Json.obj("returnTo" -> text("/"))), Client)).rethrow.unsafeRunSync().reply.status, 503)
    assertEquals(returned(w.completing("people", w.start("people"), Some("newcomer")).unsafeRunSync()).word, "ok")
  }}
  test("a unit that finds the provider gone, or the master switch off, is unavailable and writes nothing") { world() { w =>
    val request = w.settings
    val started = w.start("people")
    val before = w.memory.imperativeUserWrites
    w.settings = request.map(_.copy(sso = None))
    assertEquals(returned(w.completing("people", started, Some("stan"), under = Some(request)).unsafeRunSync()), Returned("/", "unavailable", Map.empty))
    w.settings = None
    assertEquals(returned(w.completing("people", started, Some("stan"), under = Some(request)).unsafeRunSync()), Returned("/", "unavailable", Map.empty))
    assertEquals(w.memory.imperativeUserWrites, before)
  }}

  test("every call of a provider is made while no unit of work of the account storage is open: the address, the code's exchange, the keys") { world() { w =>
    val started = UnitsOpen.callsOutside("the start of a provider sign-in", 1)(w.start("acme"))
    val code = Some(w.issuer.authorize(w.location(started), ada))
    val answer = UnitsOpen.callsOutside("the callback of a provider sign-in", 2)(w.completing("acme", started, code).unsafeRunSync())
    assertEquals(returned(answer).word, "ok")
  }}
  test("with the bound of provider operations full a callback is unavailable and a start is 503, and neither asks the provider; the operation that holds the place completes") {
    world(gate = CredentialGate.resource(CredentialGate.Concurrency, CredentialGate.QueueLength, CredentialGate.SignedInConcurrency, CredentialGate.SignedInQueueLength, 1, 0, 20.seconds)) { w =>
      val first = w.start("acme")
      val second = w.start("acme")
      val codes = Vector(first, second).map(started => Some(w.issuer.authorize(w.location(started), ada)))
      val (entered, leave) = (new CountDownLatch(1), new CountDownLatch(1))
      w.beforeIssuer.set { request => if (request.url.getPath == "/token") { entered.countDown(); leave.await(30, TimeUnit.SECONDS); () } }
      val holding = w.completing("acme", first, codes(0)).unsafeToFuture()
      assert(entered.await(30, TimeUnit.SECONDS), "the first callback did not reach the issuer")
      val turnedAway = w.completing("acme", second, codes(1)).unsafeRunSync()
      assertEquals((returned(turnedAway), turnedAway.session, turnedAway.events), (Returned("/", "unavailable", Map.empty), CookieEffect.Keep, Vector.empty))
      // The kind `dummy` asks nobody, and its start still needs a place.
      val start = w.start("people")
      assertEquals((start.reply.status, start.reply.retryAfterSeconds.nonEmpty, start.flow), (503, true, None))
      assertEquals(w.mock.memory.requests.count(_.url.getPath == "/token"), 1)
      leave.countDown()
      assertEquals(returned(scala.concurrent.Await.result(holding, 30.seconds)).word, "ok")
      assertEquals(returned(w.completing("acme", second, codes(1)).unsafeRunSync()).word, "ok")
    }
  }
  test("a provider operation that has not ended at the deadline is cancelled, and the callback is unavailable then and not before") {
    val cancelled = new AtomicBoolean(false)
    val double = new Scripted(IO.pure(Right(URI.create("https://scripted.example.org/authorize"))), IO.never.onCancel(IO(cancelled.set(true))))
    val deadline = 300.millis
    world(gate = CredentialGate.resource(CredentialGate.Concurrency, CredentialGate.QueueLength, CredentialGate.SignedInConcurrency, CredentialGate.SignedInQueueLength, 1, 0, deadline),
        scripted = Some(double)) { w =>
      val started = w.start("scripted")
      val flow = started.flow.flatMap(w.flows.open(double.name, _, w.clock.instant())).getOrElse(fail("the flow does not open"))
      // The bound on the case itself is for a dispatcher that asks outside the gate, where nothing would end the operation.
      val (elapsed, answer) = w.completing("scripted", started, Some("code"), state = Some(flow.state)).timed.timeout(30.seconds).unsafeRunSync()
      assertEquals((returned(answer), answer.session, cancelled.get), (Returned("/", "unavailable", Map.empty), CookieEffect.Keep, true))
      assert(elapsed >= deadline, s"answered after $elapsed, before the deadline")
    }
  }
  test("an address that is neither https nor the service's own is not sent to the browser: the start is 503 and sets no flow; an identity of another provider's name is failed") {
    val elsewhere = new Scripted(IO.pure(Right(URI.create("http://scripted.example.org/authorize"))), IO.never)
    world(scripted = Some(elsewhere)) { w =>
      val started = w.start("scripted")
      assertEquals((started.reply.status, started.flow), (503, None))
    }
    lazy val foreign: Scripted = new Scripted(IO.pure(Right(URI.create("https://scripted.example.org/authorize"))),
      IO(Right(foreign.identity.copy(key = foreign.identity.key.copy(provider = ProviderWorld.name("people"))))))
    world(scripted = Some(foreign)) { w =>
      val started = w.start("scripted")
      val flow = started.flow.flatMap(w.flows.open(foreign.name, _, w.clock.instant())).getOrElse(fail("the flow does not open"))
      val answer = w.completing("scripted", started, Some("code"), state = Some(flow.state)).unsafeRunSync()
      assertEquals((returned(answer), answer.session), (Returned("/", "failed", Map("provider" -> "scripted")), CookieEffect.Keep))
    }
  }
}
