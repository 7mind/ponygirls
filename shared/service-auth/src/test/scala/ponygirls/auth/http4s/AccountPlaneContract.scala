package ponygirls.auth.http4s

import cats.effect.{Deferred, IO, Resource}
import cats.effect.unsafe.{IORuntime, IORuntimeConfig, Scheduler}
import cats.syntax.all.*
import distage.{Activation, DIKey, ModuleDef, PlannerInput, StandardAxis}
import io.circe.{Json, JsonObject}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, Executors, ThreadFactory}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import org.http4s.{Header, Headers, Method, Request, Response, Status, Uri}
import org.typelevel.ci.CIString
import ponygirls.auth.*
import ponygirls.auth.boundary.*
import ponygirls.auth.sso.{Asserted, AttributeName, ExternalIdentity, Flow, IdentityDisplay, IdentityKey, IdentityProviders, MemoryHosts, ProviderName, ProviderSignIn, ReturnPath,
  SignInProviders}
import ponygirls.runtime.{CatsIOInjector, CheckedIO}
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

/** The configuration of one account decision in these suites. */
final case class PlaneSnapshot(users: Vector[AccountUser], declared: DeclaredDirectory, imperative: Option[ImperativeSettings],
    configured: ConfiguredTokens) extends AccountSnapshot[PlaneSnapshot] {
  def unchangedIn(current: PlaneSnapshot): Boolean = current eq this
}

/** A scheduler whose timers fire only when a test fires them; `registered` counts the timers set. */
private final class ManualScheduler extends Scheduler {
  private val pending = new ConcurrentLinkedQueue[Runnable]
  val registered = new java.util.concurrent.Semaphore(0)
  def sleep(delay: FiniteDuration, task: Runnable): Runnable = {
    pending.add(task)
    registered.release()
    () => { pending.remove(task); () }
  }
  def nowMillis(): Long = FrozenTime.Now.toEpochMilli
  def monotonicNanos(): Long = 0L
  /** Runs every timer set so far, as if its delay had passed. */
  def fire(): Unit = Iterator.continually(pending.poll()).takeWhile(_ != null).foreach(_.run())
  val runtime: IORuntime = {
    def threads(name: String): ThreadFactory = task => {
      val thread = new Thread(task, name)
      thread.setDaemon(true)
      thread
    }
    IORuntime(ExecutionContext.fromExecutor(Executors.newFixedThreadPool(2, threads("manual-compute"))),
      ExecutionContext.fromExecutor(Executors.newCachedThreadPool(threads("manual-blocking"))), this, () => (), IORuntimeConfig())
  }
}

/** An effect runtime whose timers never fire: request bodies and transactions of these suites never race a wall-clock
  * deadline. Its pools are daemon threads; nothing here waits for them. */
private object FrozenTime {
  val Now: Instant = Instant.parse("2026-11-27T12:00:00Z")
  val clock: Clock = Clock.fixed(Now, ZoneOffset.UTC)
  private def threads(name: String): ThreadFactory = task => {
    val thread = new Thread(task, name)
    thread.setDaemon(true)
    thread
  }
  private object NeverFires extends Scheduler {
    def sleep(delay: FiniteDuration, task: Runnable): Runnable = () => ()
    def nowMillis(): Long = Now.toEpochMilli
    def monotonicNanos(): Long = 0L
  }
  val runtime: IORuntime = IORuntime(ExecutionContext.fromExecutor(Executors.newFixedThreadPool(4, threads("plane-compute"))),
    ExecutionContext.fromExecutor(Executors.newCachedThreadPool(threads("plane-blocking"))), NeverFires, () => (), IORuntimeConfig())
}

/** A clock that a case moves: it stands at the suites' fixed instant until the case advances it, and then at the new one.
  * A world's runtime is given it where a lock has to end: the imperative core reads its lock schedules and the second
  * factor's step from the runtime's clock, and the sign-in windows theirs. */
private final class MovedClock extends Clock {
  private val now = new AtomicReference[Instant](FrozenTime.Now)
  def instant(): Instant = now.get
  def getZone: java.time.ZoneId = ZoneOffset.UTC
  override def withZone(zone: java.time.ZoneId): Clock = this
  def advance(by: Duration): Unit = { now.updateAndGet(_.plus(by)); () }
}

/** BA and Communication: the account service and the account plane, specified once over the shared types and run
  * against the in-memory store and the shared PostgreSQL tables (dual tests). Synthetic `.test` names, synthetic
  * credentials in temporary files, a fixed clock (in a case where a lock has to end, one the case moves) and timers
  * that never fire. */
abstract class AccountPlaneContract extends munit.FunSuite {
  private given IORuntime = FrozenTime.runtime
  /** Starts from empty stores. `body` is given the store and a count that its leg keeps of it: the writes of imperative
    * user rows the store has made so far, one for each row inserted, updated or deleted (each leg says how it counts).
    * A case compares the count before and after the attempts whose cost it states. */
  protected def withStorage(body: (AccountStorage, () => Long) => Unit): Unit

  private val Host = "svc.test:8443"
  private val Origin = "https://svc.test:8443"
  private val Password = "synthetic-plane-password-not-a-secret"
  private val Configured = Secrets.generate()
  private val Cookies = SessionCookies("__Host-svc", "svc-dev", CookieValue.Trimmed)
  private val Policy = OriginPolicy.load(Vector("svc.test"), Vector(Origin), Vector.empty, cookieSecure = true).fold(r => fail(s"refused: $r"), identity)
  private val Indexing = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val CacheControl = CIString("Cache-Control")
  private val directory = Files.createTempDirectory("account-plane-")
  override def afterAll(): Unit = {
    val paths = Files.walk(directory)
    try paths.iterator.asScala.toVector.sortBy(_.getNameCount).reverse.foreach(Files.deleteIfExists(_)) finally paths.close()
  }
  private def write(name: String, value: String): String = {
    val path = directory.resolve(name)
    Files.writeString(path, value, StandardCharsets.UTF_8)
    path.toString
  }
  private lazy val passwordFile = write("password", ponygirls.auth.Password.hash(Password.toCharArray))
  /** Alice: an admin with a password and the configured token `browser`; Bob: a password and the given tokens; and
    * `members` more users with a password. */
  private def declare(bobTokens: Vector[DeclaredTokenConfig], members: Int = 0): Declared = DeclaredUsers.load(Vector(
      DeclaredUserConfig("alice", "human", "Alice", Vector(DeclaredTokenConfig("browser", write("alice.sha", Secrets.digest(Configured)))),
        Some("alice"), Some(passwordFile), true, true),
      DeclaredUserConfig("bob", "human", "Bob", bobTokens, Some("bob"), Some(passwordFile), true, false)) ++
      (1 to members).map(number => DeclaredUserConfig(s"member-$number", "human", s"Member $number", Vector.empty, Some(s"member-$number"), Some(passwordFile), true, false)),
    DeclaredIdRules.Haystack, DigestRead.Snapshot, DigestReader.Bounded).fold(r => fail(s"refused: $r"), identity)
  private lazy val declared: Declared = declare(Vector.empty)
  private lazy val switchedOff = PlaneSnapshot(declared.users, declared.directory, None, declared.tokens)
  private lazy val switchedOn = switchedOff.copy(imperative = Some(ImperativeSettings("svc", false, true, false, 10, Duration.ofHours(24), "Service",
    Set.empty, TotpVault.load(Path.of(write("totp.key", vaultKey)), "svc"))))
  /** The accounts key of these suites, for a case that seals what the service would. */
  private lazy val vaultKey = Secrets.generate()

  /** The failure codes of these suites: the protocol's codes for the shared refusals. */
  private def failureCode(error: Throwable): String = error match {
    case AccountFailure("bad-envelope") => "invalid"
    case AccountFailure(code) => code
    case BoundaryRefused(refusal) => refusal match {
      case Refusal.DisallowedHost | Refusal.AmbiguousOrigin | Refusal.DisallowedOrigin | Refusal.OriginHostMismatch | Refusal.SameOriginProofMissing |
           Refusal.AmbiguousHost | Refusal.OriginRequired => "forbidden"
      case Refusal.BrowserSessionRequired | Refusal.CookieNotAccepted | Refusal.DuplicateSessionCookie | Refusal.AmbiguousCredentials |
           Refusal.InvalidCredentials => "unauthorized"
      case Refusal.QueryParameters | Refusal.JsonRequired | Refusal.BodyOnGet | Refusal.EmptyObjectRequired | Refusal.OneContentTypeRequired => "invalid"
      case Refusal.BodyTooLarge => "too-large"
    }
    case AccountRefused(AccountRefusal.InvalidTokenScopes | AccountRefusal.ConfiguredTokenImmutable) => "forbidden"
    case AccountRefused(_) => "unauthorized"
    case _ => "unavailable"
  }
  private def status(code: String): Status = code match {
    case "unauthorized" => Status.Unauthorized
    case "forbidden" => Status.Forbidden
    case "not-found" => Status.NotFound
    case "conflict" => Status.Conflict
    case "rate-limited" => Status.TooManyRequests
    case "too-large" => Status.PayloadTooLarge
    case "unavailable" => Status.ServiceUnavailable
    case _ => Status.BadRequest
  }
  /** A JSON response without any caching header: the plane adds `no-store` itself. */
  private def plainJson(status: Status, value: Json): Response[IO] =
    Response[IO](status).withEntity(value.noSpaces).putHeaders(Header.Raw(CIString("Content-Type"), "application/json"))

  /** The store the service uses, observed: its units of work (those that only read are counted and numbered with the
    * transactions; a sign-in enters two, the one that ends for want of its password's verification and the one that
    * decides), the password verifications of declared sign-ins (`verifications`, counted where the runtime makes
    * them), the units open at this moment, an outage, and a failure before the commit of a transaction that used the
    * indexing preferences. */
  private final class Observed(underlying: AccountStorage, val verifications: AtomicInteger) extends AccountStorage {
    val broken = new AtomicBoolean(false)
    val failBeforeCommit = new AtomicBoolean(false)
    val transactions = new AtomicInteger
    /** Runs once, before the next transaction starts: a transaction that waits outside the store. */
    val pause = new AtomicReference[IO[Unit]](IO.unit)
    /** Runs once, before the transaction of this number (counted from 1) starts. */
    val pauses = new java.util.concurrent.ConcurrentHashMap[Int, IO[Unit]]
    /** Runs once, to its end, when the next transaction begins and before its work: a step in units of work of its own.
      * A unit of work that only reads passes it by. */
    val beforeTransaction = new AtomicReference[IO[Unit]](IO.unit)
    /** Each runs once, inside the next transaction that issues or revokes a token, after that unit read the
      * configuration and found the session. `beforeWrite`: when the unit calls the store for the issue or the
      * revocation, before the store takes the owner's exclusion and writes; what is published while a unit waits for
      * its owner's lock is published here. `afterWrite`: when that call returned, before the unit ends. */
    val beforeWrite = new AtomicReference[() => Unit](() => ())
    val afterWrite = new AtomicReference[() => Unit](() => ())
    /** Runs once, when the next transaction has ended committed, before its caller goes on. */
    val onceCommitted = new AtomicReference[IO[Unit]](IO.unit)
    /** The number of a transaction that fails before it starts; 0 for none. */
    val failing = new AtomicInteger
    /** The units of work whose work is running: a unit is open from the first call of its work to its return or throw. */
    val open = new AtomicInteger
    private def counted[V, A](work: V => A): V => A = view => {
      open.incrementAndGet()
      try work(view) finally { open.decrementAndGet(); () }
    }
    def afterCommit(failure: Throwable): Boolean = underlying.afterCommit(failure)
    private def numbered[A](unit: IO[A]): IO[A] = IO.defer(pause.getAndSet(IO.unit)) *> IO.defer {
      val number = transactions.incrementAndGet()
      Option(pauses.remove(number)).getOrElse(IO.unit) *> IO.defer {
        if (broken.get || failing.get == number) IO.raiseError(new IllegalStateException("synthetic storage outage"))
        else unit
      }
    }
    def transaction[A](work: AccountStore => A): IO[A] = numbered(IO.defer(beforeTransaction.getAndSet(IO.unit)) *> underlying.transaction(counted { store =>
      val recording = new Recording(store)
      val result = work(recording)
      if (failBeforeCommit.get && recording.indexed) throw new IllegalStateException("synthetic failure before commit")
      result
    })).flatTap(_ => IO.defer(onceCommitted.getAndSet(IO.unit)))
    def read[A](work: AccountReads => A): IO[A] = numbered(underlying.read(counted(work)))
    private final class Recording(store: AccountStore) extends AccountStore {
      var indexed = false
      def directory(settings: Option[ImperativeSettings], declared: DeclaredDirectory): Vector[AccountUser] = store.directory(settings, declared)
      def installDeclared(declared: DeclaredDirectory, users: Vector[AccountUser]): Unit = store.installDeclared(declared, users)
      def activeImperativeUsers(): Int = store.activeImperativeUsers()
      def browser(users: Vector[AccountUser], secret: String): Option[AccountCredential] = store.browser(users, secret)
      def bearer(users: Vector[AccountUser], secret: String): Option[AccountCredential] = store.bearer(users, secret)
      def loginReplacing(users: Vector[AccountUser], login: String, password: String, derived: Derived, previous: Option[String]): AccountLogin =
        store.loginReplacing(users, login, password, derived, previous)
      def logout(users: Vector[AccountUser], secret: String): Unit = store.logout(users, secret)
      def tokens(owner: String): Vector[AccountToken] = store.tokens(owner)
      def administrator(settings: Option[ImperativeSettings], declared: DeclaredDirectory, userId: String): Boolean = store.administrator(settings, declared, userId)
      private def written[A](write: => A): A = {
        beforeWrite.getAndSet(() => ()).apply()
        val result = write
        afterWrite.getAndSet(() => ()).apply()
        result
      }
      def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = written(store.issue(users, session, name))
      def revoke(users: Vector[AccountUser], session: AccountCredential, id: String): Unit = written(store.revoke(users, session, id))
      def imperative(settings: Option[ImperativeSettings], declared: DeclaredDirectory, directory: () => Vector[AccountUser],
          derived: Derived, clock: Clock, record: LifecycleRecord): ImperativeAccounts = store.imperative(settings, declared, directory, derived, clock, record)
      def indexing(service: IndexingService, policy: IndexingPolicy): IndexingPreferences = {
        indexed = true
        store.indexing(service, policy)
      }
    }
  }
  /** What a world varies. `sink`: whether the service is built with the sink of its account events, and so reconciles
    * the imperative accounts at an installation. */
  private final case class Choices(retryAfterOn503: Boolean, order: SecureAttribute, respond: (Status, Json) => Response[IO],
    codes: Throwable => String, passwords: BearerSecretPasswords, policy: OriginPolicy, sink: Boolean)
  private val Defaults = Choices(retryAfterOn503 = true, SecureAttribute.Last, plainJson, failureCode, BearerSecretPasswords.Accepted, Policy, sink = false)

  /** One service and plane over a store, with a fresh credential runtime (limiter windows, gate) on the fixed clock, or
    * on the clock its case moves. `rowWrites` is the leg's count of the writes of imperative user rows. */
  private final class World(storage: AccountStorage, val runtime: ImperativeRuntime, choices: Choices, verifications: AtomicInteger, val rowWrites: () => Long) {
    val snapshot = new AtomicReference[PlaneSnapshot](switchedOff)
    val store = new Observed(storage, verifications)
    val events = new ConcurrentLinkedQueue[AccountEvent]
    val ended = new ConcurrentLinkedQueue[String]
    /** The next `endSession` fails. */
    val failEnd = new AtomicBoolean(false)
    val admitted = new AtomicInteger
    /** What the service's sink of account events was given: the events of the units of work of an installation. */
    val installed = new ConcurrentLinkedQueue[AccountEvent]
    val service = new DeclarativeAccountService[PlaneSnapshot](store, () => snapshot.get, runtime, IndexingService.Haystack, Indexing,
      choices.passwords, DeclaredInstallation.Reconciled, AccountLifecycle.Unobserved, Option.when(choices.sink)(event => IO(installed.add(event)).void))
    val plane = new AccountPlane[PlaneSnapshot](service, AccountPlaneSettings[PlaneSnapshot](
      current = () => snapshot.get, origins = _ => choices.policy, cookies = Cookies, cookieOrder = choices.order, respond = choices.respond,
      failureCode = choices.codes, status = status, audit = event => IO(events.add(event)).void,
      endSession = secret => IO.defer(if (failEnd.getAndSet(false)) IO.raiseError(new IllegalStateException("synthetic end failure")) else IO(ended.add(secret)).void),
      clientAddress = r => r.headers.get(CIString(ClientName)).fold("client-a")(_.head.value), admitted = _ => admitted.incrementAndGet(),
      delivered = (response, a) => response.putHeaders(Header.Raw(CIString("X-Authority"), a.authority.userId)),
      bodyTimeout = 30.seconds, retryAfterOn503 = choices.retryAfterOn503))
    def request(method: Method, path: String, body: Option[String], headers: (String, String)*): Request[IO] = {
      val plain = Request[IO](method, Uri.unsafeFromString(path))
      body.fold(plain)(plain.withEntity(_)).withHeaders(Headers(headers.map((name, value) => Header.Raw(CIString(name), value))*))
    }
    def run(method: Method, path: String, body: Option[String], headers: (String, String)*): (Response[IO], Json) =
      send(request(method, path, body, headers*)).unsafeRunSync()
    def send(request: Request[IO]): IO[(Response[IO], Json)] =
      plane.routes.lift(request).getOrElse(fail(s"not an account route: ${request.uri}")).flatMap { response =>
        response.as[String].map(text => (response, if (text.isEmpty) Json.Null else io.circe.parser.parse(text).fold(throw _, identity)))
      }
    def login(user: String, previous: Option[String] = None): String = {
      val (response, _) = run(Method.POST, "/api/account/v1/login", Some(s"""{"login":"$user","password":"$Password"}"""), (json ++ previous.map(session))*)
      assertEquals(response.status, Status.Ok)
      cookieOf(response).getOrElse(fail("session cookie expected"))
    }
    def browser(secret: String): Captured = service.resolve(_ => Presented(secret, true, true)).unsafeRunSync()
  }
  private val json: Vector[(String, String)] = Vector("Host" -> Host, "Origin" -> Origin, "Content-Type" -> "application/json")
  private val read: Vector[(String, String)] = Vector("Host" -> Host, "Origin" -> Origin)
  private def session(secret: String): (String, String) = "Cookie" -> ("__Host-svc=" + secret)
  private def actor(user: String): (String, String) = AccountPlane.ActorHeader -> AccountJson.actor(user)
  private def setCookie(response: Response[IO]): Option[String] = response.headers.get(CIString("Set-Cookie")).map(_.head.value)
  private def cookieOf(response: Response[IO]): Option[String] = setCookie(response).map(_.takeWhile(_ != ';').dropWhile(_ != '=').drop(1)).filter(_.nonEmpty)
  private def code(body: Json): Option[String] = body.hcursor.downField("error").get[String]("code").toOption
  /** PBKDF2, counting the checks it makes. */
  private def counting(checks: AtomicInteger): PasswordHasher = new PasswordHasher {
    def hash(chars: Array[Char]): String = PasswordHasher.Pbkdf2.hash(chars)
    def verify(chars: Array[Char], encoded: String): Boolean = {
      checks.incrementAndGet()
      PasswordHasher.Pbkdf2.verify(chars, encoded)
    }
  }
  /** The runtime's two hashers with steps a case controls. A derivation runs with no unit of work open, so one that is
    * held back holds no store back: between a derivation and the unit of work that uses it, the case lets happen what
    * it wants decided. `hold(password, count)`: the next `count` checks of that password are made, tell that they were
    * (`derived`), and return only when the case releases them. `holdNext()`: so for the next check, whatever the
    * hasher is given in it: a password the service refuses never reaches the hasher, which is given a random secret
    * in its place, so a case cannot name it. `afterCheck` runs after each check, on its thread. `inside` and `peak`: the
    * checks and hashes being made at this moment (a check that is held is being made) and the most there were at once.
    * `failing`: the next check of that password throws instead, as a fault of the hasher would. */
  private final class Paced {
    final class Hold(count: Int) {
      private[Paced] val remaining = new AtomicInteger(count)
      val derived = new CountDownLatch(count)
      val release = new CountDownLatch(1)
      /** What the hasher was given as the password in the check held last. */
      val presented = new AtomicReference(Option.empty[String])
    }
    private val holds = new java.util.concurrent.ConcurrentHashMap[String, Hold]
    private val next = new AtomicReference(Option.empty[Hold])
    /** The encoded hashes checked against, and the hashes made, each in order. */
    val checked = new ConcurrentLinkedQueue[String]
    val hashed = new ConcurrentLinkedQueue[String]
    val afterCheck = new AtomicReference[String => Unit](_ => ())
    val inside = new AtomicInteger
    val peak = new AtomicInteger
    val failing = new AtomicReference(Option.empty[String])
    private def made[A](derivation: => A): A = {
      peak.accumulateAndGet(inside.incrementAndGet(), (most, now) => math.max(most, now))
      try derivation finally { inside.decrementAndGet(); () }
    }
    def hold(password: String, count: Int): Hold = {
      val hold = new Hold(count)
      holds.put(password, hold)
      hold
    }
    def holdNext(): Hold = {
      val hold = new Hold(1)
      next.set(Some(hold))
      hold
    }
    def releaseAll(): Unit = (holds.values.asScala ++ next.get).foreach(_.release.countDown())
    def over(underlying: PasswordHasher): PasswordHasher = new PasswordHasher {
      def hash(chars: Array[Char]): String = made {
        val encoded = underlying.hash(chars)
        hashed.add(encoded)
        encoded
      }
      def verify(chars: Array[Char], encoded: String): Boolean = made {
        val password = new String(chars)
        if (failing.get.contains(password)) {
          failing.set(None)
          throw new IllegalStateException("synthetic hasher failure")
        }
        val result = underlying.verify(chars, encoded)
        checked.add(encoded)
        Option(holds.get(password)).orElse(next.get).filter(_.remaining.getAndDecrement() > 0).foreach { hold =>
          hold.presented.set(Some(password))
          hold.derived.countDown()
          hold.release.await()
        }
        afterCheck.get.apply(encoded)
        result
      }
    }
  }
  /** `service` is the hasher of the imperative accounts: PBKDF2, or the test hasher for a case that makes many
    * derivations and states their number, not their cost. A declared sign-in is PBKDF2 in every world. */
  private def world(choices: Choices = Defaults, gate: Resource[IO, CredentialGate] = CredentialGate.resource, paced: Option[Paced] = None,
      clock: Clock = FrozenTime.clock, service: PasswordHasher = PasswordHasher.Pbkdf2, providers: Option[SignInProviders[CheckedIO]] = None)(
      body: World => Unit): Unit = withStorage { (storage, rowWrites) =>
    // A declared sign-in's password is verified by the runtime, outside the store: counted there.
    val verifications = new AtomicInteger
    def hasher(underlying: PasswordHasher): PasswordHasher = paced.fold(underlying)(_.over(underlying))
    val derivations = new PasswordDerivations(hasher(service), hasher(counting(verifications)))
    val (runtime, release) = ImperativeRuntime.resource(clock, derivations, gate, providers).allocated.unsafeRunSync()
    try {
      val w = new World(storage, runtime, choices, verifications, rowWrites)
      w.service.install(w.snapshot.get).unsafeRunSync()
      body(w)
    } finally {
      paced.foreach(_.releaseAll())
      release.unsafeRunSync()
    }
  }

  test("declared password login sets the session cookie with the service's attributes; the session it replaces is ended and refused") { world() { w =>
    val first = w.login("alice")
    val second = w.login("alice", Some(first))
    assert((w.ended.asScala.toVector) == (Vector(first)), "a session cookie or ended session differs")
    assertEquals(intercept[AccountRefused](w.browser(first)).refusal, AccountRefusal.InvalidCredentials)
    assertEquals(code(w.run(Method.GET, "/api/account/v1", None, (read :+ session(first))*)._2), Some("unauthorized"))
    assertEquals(w.browser(second).authority.userId, "alice")
    val (again, body) = w.run(Method.POST, "/api/account/v1/login", Some(s"""{"login":"bob","password":"$Password"}"""), json*)
    assertEquals(body.hcursor.downField("user").get[String]("id").toOption, Some("bob"))
    assert((setCookie(again)) == (Some(SessionCookie.serialize("__Host-svc", cookieOf(again), true, SecureAttribute.Last))), "a session cookie or ended session differs")
    val (wrong, wrongBody) = w.run(Method.POST, "/api/account/v1/login", Some("""{"login":"alice","password":"wrong"}"""), json*)
    assert((wrong.status, code(wrongBody), setCookie(wrong).isEmpty) == (Status.Unauthorized, Some("unauthorized"), true), "a wrong password was not refused without a cookie")
  }}
  test("the plane writes cookies in the attribute order it is given") { world(Defaults.copy(order = SecureAttribute.BeforeMaxAge)) { w =>
    val (response, _) = w.run(Method.POST, "/api/account/v1/login", Some(s"""{"login":"bob","password":"$Password"}"""), json*)
    assert((setCookie(response)) == (Some(SessionCookie.serialize("__Host-svc", cookieOf(response), true, SecureAttribute.BeforeMaxAge))), "a session cookie or ended session differs")
  }}
  test("the account read lists the configured and the issued tokens with the one scope, renews, admits and labels") { world() { w =>
    val secret = w.login("alice")
    val (issued, issuedBody) = w.run(Method.POST, "/api/account/v1/tokens", Some("""{"name":"client","scopes":["api"]}"""), (json :+ session(secret) :+ actor("alice"))*)
    assertEquals(issued.status, Status.Ok)
    val issuedId = issuedBody.hcursor.downField("token").get[String]("id").fold(throw _, identity)
    val (response, body) = w.run(Method.GET, "/api/account/v1", None, (read :+ session(secret))*)
    assertEquals(response.status, Status.Ok)
    val tokens = body.hcursor.downField("tokens").focus.flatMap(_.asArray).getOrElse(fail("tokens expected"))
    assertEquals(tokens.map(t => (t.hcursor.get[String]("id").toOption, t.hcursor.get[String]("source").toOption)),
      Vector(Some("browser") -> Some("configured"), Some(issuedId) -> Some("issued")))
    val advertised = body.hcursor.get[Vector[String]]("scopes").fold(throw _, identity)
    assertEquals(tokens.map(_.hcursor.get[Vector[String]]("scopes").fold(throw _, identity)), Vector(advertised, advertised))
    assert((setCookie(response)) == (Some(SessionCookie.serialize("__Host-svc", Some(secret), true, SecureAttribute.Last))), "a session cookie or ended session differs")
    assertEquals(response.headers.get(CIString("X-Authority")).map(_.head.value), Some("alice"))
    assertEquals(w.admitted.get, 2)
  }}
  test("issue needs the session owner's actor and the one scope; a configured token is immutable; logout ends the session") { world() { w =>
    val secret = w.login("alice")
    val owner = json :+ session(secret)
    val issue = Some("""{"name":"client","scopes":["api"]}""")
    assertEquals(code(w.run(Method.POST, "/api/account/v1/tokens", issue, owner*)._2), Some("invalid"))
    assertEquals(code(w.run(Method.POST, "/api/account/v1/tokens", issue, (owner :+ actor("bob"))*)._2), Some("conflict"))
    assertEquals(code(w.run(Method.POST, "/api/account/v1/tokens", Some("""{"name":"client","scopes":["read"]}"""), (owner :+ actor("alice"))*)._2), Some("forbidden"))
    val (issued, issuedBody) = w.run(Method.POST, "/api/account/v1/tokens", issue, (owner :+ actor("alice"))*)
    assertEquals(issued.status, Status.Ok)
    val issuedSecret = issuedBody.hcursor.get[String]("secret").fold(throw _, identity)
    val issuedId = issuedBody.hcursor.downField("token").get[String]("id").fold(throw _, identity)
    val bearer = w.service.resolve(_ => Presented(issuedSecret, false, true)).unsafeRunSync()
    assertEquals(bearer.authority, Authority("alice", "human", issuedId))
    assertEquals(code(w.run(Method.POST, "/api/account/v1/tokens/browser/revoke", Some("{}"), (owner :+ actor("alice"))*)._2), Some("forbidden"))
    assertEquals(w.run(Method.POST, s"/api/account/v1/tokens/$issuedId/revoke", Some("{}"), (owner :+ actor("alice"))*)._1.status, Status.Ok)
    assert(!w.service.live(bearer).unsafeRunSync())
    val (logout, _) = w.run(Method.POST, "/api/account/v1/logout", Some("{}"), (owner :+ actor("alice"))*)
    assert(((logout.status, setCookie(logout))) == ((Status.Ok, Some(SessionCookie.serialize("__Host-svc", None, true, SecureAttribute.Last)))), "a session cookie or ended session differs")
    assert((w.ended.asScala.toVector) == (Vector(secret)), "a session cookie or ended session differs")
    assertEquals(code(w.run(Method.GET, "/api/account/v1", None, (read :+ session(secret))*)._2), Some("unauthorized"))
  }}
  test("the boundary refuses a bearer, a second Host, a query, a foreign Origin, a non-JSON or oversized body and a non-empty logout body") { world() { w =>
    val secret = w.login("alice")
    assertEquals(code(w.run(Method.GET, "/api/account/v1", None, (read :+ ("Authorization" -> ("Bearer " + Configured)))*)._2), Some("unauthorized"))
    assertEquals(code(w.run(Method.GET, "/api/account/v1", None, (read :+ ("Host" -> Host) :+ session(secret))*)._2), Some("forbidden"))
    assertEquals(code(w.run(Method.GET, "/api/account/v1?x=1", None, (read :+ session(secret))*)._2), Some("invalid"))
    assertEquals(code(w.run(Method.POST, "/api/account/v1/logout", Some("{}"), "Host" -> Host, "Origin" -> "https://evil.test", "Content-Type" -> "application/json", session(secret))._2), Some("forbidden"))
    assertEquals(code(w.run(Method.POST, "/api/account/v1/logout", Some("{}"), (read :+ session(secret) :+ actor("alice"))*)._2), Some("invalid"))
    assertEquals(code(w.run(Method.POST, "/api/account/v1/logout", Some("x" * (AccountJson.maxBodyBytes + 1)), (json :+ session(secret) :+ actor("alice"))*)._2), Some("too-large"))
    assertEquals(code(w.run(Method.POST, "/api/account/v1/logout", Some("""{"x":1}"""), (json :+ session(secret) :+ actor("alice"))*)._2), Some("invalid"))
    assertEquals(w.run(Method.GET, "/api/account/v1", None, (read :+ session(secret))*)._1.status, Status.Ok)
  }}
  test("imperative paths are not found while the switch is off and dispatched while it is on, the login included") { world() { w =>
    assertEquals(code(w.run(Method.GET, "/api/account/v1/policy", None, read*)._2), Some("not-found"))
    assertEquals(code(w.run(Method.GET, "/api/account/v2/policy", None, read*)._2), Some("not-found"))
    assertEquals(code(w.run(Method.GET, "/api/account/v2/policy?x=1", None, read*)._2), Some("invalid"))
    w.snapshot.set(switchedOn)
    val (policy, policyBody) = w.run(Method.GET, "/api/account/v1/policy", None, read*)
    assertEquals((policy.status, policyBody.hcursor.get[String]("issuer").toOption), (Status.Ok, Some("Service")))
    val secret = w.login("alice")
    assertEquals(w.browser(secret).authority.userId, "alice")
  }}
  test("an imperative request checks availability before consuming its body and again before dispatch") { world() { w =>
    val reads = new AtomicInteger
    val request = w.request(Method.POST, "/api/account/v1/signup", None, json*).withBodyStream(
      fs2.Stream.eval(IO { reads.incrementAndGet(); w.snapshot.set(switchedOff) }).drain ++ bytes("{}"))
    val before = w.store.transactions.get
    def send() = {
      val (response, body) = w.send(request).unsafeRunSync()
      (response.status, code(body), reads.get, w.store.transactions.get - before, w.events.size)
    }
    assertEquals(send(), (Status.NotFound, Some("not-found"), 0, 0, 0))
    w.snapshot.set(selfService)
    val (active, body) = w.send(request.withBodyStream(bytes("{}"))).unsafeRunSync()
    assertEquals((active.status, code(body)), (Status.BadRequest, Some("invalid")))
    assertEquals(send(), (Status.NotFound, Some("not-found"), 1, 0, 0))
  }}
  test("indexing preferences are served with the switch off and audited only once committed; a GET body or a second Content-Type is refused") { world() { w =>
    val secret = w.login("alice")
    assertEquals(w.run(Method.GET, "/api/account/v1/indexing", None, (read :+ session(secret))*)._1.status, Status.Ok)
    w.store.failBeforeCommit.set(true)
    val (rolledBack, rolledBackBody) = w.run(Method.POST, "/api/account/v1/indexing", Some("""{"choice":"disabled"}"""), (json :+ session(secret) :+ actor("alice"))*)
    assertEquals((rolledBack.status, code(rolledBackBody), w.events.asScala.toVector), (Status.ServiceUnavailable, Some("unavailable"), Vector.empty))
    w.store.failBeforeCommit.set(false)
    val (unchanged, unchangedBody) = w.run(Method.GET, "/api/account/v1/indexing", None, (read :+ session(secret))*)
    assertEquals(unchanged.status, Status.Ok)
    val (changed, changedBody) = w.run(Method.POST, "/api/account/v1/indexing", Some("""{"choice":"disabled"}"""), (json :+ session(secret) :+ actor("alice"))*)
    assertEquals(changed.status, Status.Ok)
    assertNotEquals(changedBody, unchangedBody)
    assertEquals(w.events.asScala.toVector.map(_.fields.toMap), Vector(Map("event" -> "account.indexing.choice-changed", "actor" -> "alice", "target" -> "alice",
      "outcome" -> "disabled", "clientAddress" -> "client-a")))
    assertEquals(code(w.run(Method.GET, "/api/account/v1/indexing", Some("{}"), (json :+ session(secret))*)._2), Some("invalid"))
    assertEquals(code(w.run(Method.POST, "/api/account/v1/indexing", Some("""{"choice":"enabled"}"""),
      (json :+ ("Content-Type" -> "application/json") :+ session(secret) :+ actor("alice"))*)._2), Some("invalid"))
    assertEquals(code(w.run(Method.POST, "/api/account/v1/indexing", Some("""{"choice":"enabled"}"""),
      "Host" -> Host, "Content-Type" -> "application/json", session(secret), actor("alice"))._2), Some("forbidden"))
  }}
  Vector(true, false).foreach { retry =>
    test(s"a 503 raised outside the dispatcher on its routes carries Retry-After exactly when chosen ($retry)") { world(Defaults.copy(retryAfterOn503 = retry)) { w =>
      val secret = w.login("alice")
      w.store.broken.set(true)
      val (indexing, body) = w.run(Method.GET, "/api/account/v1/indexing", None, (read :+ session(secret))*)
      assertEquals((indexing.status, code(body)), (Status.ServiceUnavailable, Some("unavailable")))
      assertEquals(indexing.headers.get(CIString("Retry-After")).map(_.head.value), Option.when(retry)(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString))
      val (account, accountBody) = w.run(Method.GET, "/api/account/v1", None, (read :+ session(secret))*)
      assertEquals((account.status, code(accountBody), account.headers.get(CIString("Retry-After")).map(_.head.value)),
        (Status.ServiceUnavailable, Some("unavailable"), Option.when(retry)(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString)))
    }}
    test(s"a failure code outside the protocol is unavailable in body and status, also at the dispatcher boundary ($retry)") {
      val codes: Throwable => String = {
        case _: IllegalStateException => "config"
        case other => failureCode(other)
      }
      world(Defaults.copy(retryAfterOn503 = retry, codes = codes)) { w =>
        val secret = w.login("alice")
        w.store.broken.set(true)
        val (indexing, body) = w.run(Method.GET, "/api/account/v1/indexing", None, (read :+ session(secret))*)
        assertEquals((indexing.status, code(body)), (Status.ServiceUnavailable, Some("unavailable")))
        assertEquals(indexing.headers.get(CIString("Retry-After")).map(_.head.value), Option.when(retry)(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString))
        val (account, accountBody) = w.run(Method.GET, "/api/account/v1", None, (read :+ session(secret))*)
        assertEquals((account.status, code(accountBody)), (Status.ServiceUnavailable, Some("unavailable")))
      }
    }
  }
  test("every final response carries exactly one Cache-Control: no-store, whatever the responder writes") {
    def check(w: World, secret: String): Unit = {
      val responses = Vector(
        w.run(Method.POST, "/api/account/v1/login", Some(s"""{"login":"bob","password":"$Password"}"""), json*)._1,
        w.run(Method.GET, "/api/account/v1", None, (read :+ session(secret))*)._1,
        w.run(Method.POST, "/api/account/v1/tokens", Some("""{"name":"client","scopes":["api"]}"""), (json :+ session(secret) :+ actor("alice"))*)._1,
        w.run(Method.GET, "/api/account/v1/indexing", None, (read :+ session(secret))*)._1,
        w.run(Method.GET, "/api/account/v1/policy", None, read*)._1,
        w.run(Method.GET, "/api/account/v2", None, read*)._1,
        w.run(Method.GET, "/api/account/v1", None, read*)._1)
      responses.foreach(response => assertEquals(response.headers.headers.filter(_.name == CacheControl).map(_.value), List("no-store"), response.status.toString))
    }
    world() { w => check(w, w.login("alice")) }
    world(Defaults.copy(respond = (status, value) => plainJson(status, value).putHeaders(Header.Raw(CacheControl, "public, max-age=60")))) { w => check(w, w.login("alice")) }
    val stored: (Status, Json) => Response[IO] = (status, value) => plainJson(status, value).putHeaders(Header.Raw(CacheControl, "no-store"), Header.Raw(CIString("X-Service"), "1"))
    world(Defaults.copy(respond = stored)) { w =>
      check(w, w.login("alice"))
      val (response, body) = w.run(Method.GET, "/api/account/v2", None, read*)
      assertEquals(response.headers.headers, stored(response.status, body).headers.headers)
    }
  }
  test("advertised and accepted scopes are the one scope that issued tokens carry") { world() { w =>
    val secret = w.login("alice")
    val owner = json :+ session(secret) :+ actor("alice")
    assertEquals(code(w.run(Method.POST, "/api/account/v1/tokens", Some("""{"name":"client","scopes":["read"]}"""), owner*)._2), Some("forbidden"))
    val (issued, issuedBody) = w.run(Method.POST, "/api/account/v1/tokens", Some("""{"name":"client","scopes":["api"]}"""), owner*)
    assertEquals(issued.status, Status.Ok)
    val (_, body) = w.run(Method.GET, "/api/account/v1", None, (read :+ session(secret))*)
    val advertised = body.hcursor.get[Vector[String]]("scopes").fold(throw _, identity)
    assertEquals(issuedBody.hcursor.downField("token").get[Vector[String]]("scopes").toOption, Some(advertised))
    assertEquals(advertised, AccountScopes.Api)
  }}
  test("credentials resolve configured tokens first without consulting the store, even when an issued token has the same secret") { world() { w =>
    val configured = w.service.resolve(_ => Presented(Configured, false, true)).unsafeRunSync()
    assertEquals(configured.authority, Authority("alice", "human", "browser"))
    assert(w.service.live(configured).unsafeRunSync())
    assertEquals(intercept[AccountRefused](w.service.resolve(_ => Presented(Secrets.generate(), false, true)).unsafeRunSync()).refusal, AccountRefusal.InvalidCredentials)
    assertEquals(intercept[AccountRefused](w.service.account(configured).unsafeRunSync()).refusal, AccountRefusal.BrowserSessionRequired)
    val secret = w.login("alice")
    val (_, issuedBody) = w.run(Method.POST, "/api/account/v1/tokens", Some("""{"name":"client","scopes":["api"]}"""), (json :+ session(secret) :+ actor("alice"))*)
    val issuedSecret = issuedBody.hcursor.get[String]("secret").fold(throw _, identity)
    assertEquals(w.service.resolve(_ => Presented(issuedSecret, false, true)).unsafeRunSync().authority.userId, "alice")
    val pinned = declare(Vector(DeclaredTokenConfig("pinned", write("bob.sha", Secrets.digest(issuedSecret)))))
    w.snapshot.set(switchedOff.copy(configured = pinned.tokens))
    val before = w.store.transactions.get
    assertEquals(w.service.resolve(_ => Presented(issuedSecret, false, true)).unsafeRunSync().authority, Authority("bob", "human", "pinned"))
    assertEquals(w.store.transactions.get, before)
    val bob = w.browser(w.login("bob"))
    val alice = w.browser(secret)
    assertEquals(intercept[AccountRefused](w.service.account(bob.copy(authority = alice.authority)).unsafeRunSync()).refusal, AccountRefusal.AuthorityChanged)
    assertEquals(w.service.suspended(switchedOff).unsafeRunSync(), 0)
    assertEquals(w.service.suspended(switchedOn).unsafeRunSync(), 0)
    w.service.logout(bob, None).unsafeRunSync()
    assert(!w.service.live(bob).unsafeRunSync())
  }}
  test("a browser credential prints neither its cookie secret nor its stored digest") { world() { w =>
    val secret = w.login("alice")
    val captured = w.browser(secret)
    assert(captured.authority.tokenId.startsWith("session-"))
    Vector(captured.toString, captured.authority.toString, captured.presented.toString).foreach { text =>
      Vector(secret, Secrets.digest(secret)).foreach(value => assert(!text.contains(value), "a browser credential prints its secret or digest"))
    }
  }}

  // ---- the per-client window of password sign-in attempts (fix 1) ----

  private val LoginPath = "/api/account/v1/login"
  private val ClientName = "X-Test-Client"
  private val WrongLogin = """{"login":"alice","password":"synthetic-wrong-password"}"""
  private val RightLogin = s"""{"login":"alice","password":"$Password"}"""
  private val PlaneTotpSecret = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP"
  private val ImperativePassword = "synthetic imperative plane password"
  /** The rest of the fixed clock's window: every attempt of these cases falls into its first instant. */
  private val WholeWindow = "60"
  private def from(client: String): (String, String) = ClientName -> client
  private def attempt(w: World, client: String, body: String): (Response[IO], Json) = w.run(Method.POST, LoginPath, Some(body), (json :+ from(client))*)
  private def retryAfter(response: Response[IO]): Option[String] = response.headers.get(CIString("Retry-After")).map(_.head.value)
  /** A sign-in whose body comes from `body`, sent with the JSON headers from `client`. */
  private def streamed(client: String, body: fs2.Stream[IO, Byte]): Request[IO] =
    Request[IO](Method.POST, Uri.unsafeFromString(LoginPath)).withBodyStream(body)
      .withHeaders(Headers((json :+ from(client)).map((name, value) => Header.Raw(CIString(name), value))*))
  private def bytes(text: String): fs2.Stream[IO, Byte] = fs2.Stream.emits(text.getBytes(StandardCharsets.UTF_8)).covary[IO]
  /** Nine wrong passwords from `client`, then its right one: refused with the whole window as `Retry-After` when an earlier
    * attempt of `client` kept its slot. */
  private def ninthWrongThenRefused(w: World, client: String): Unit = {
    (1 to AttemptLimiter.RequestsPerAddress - 1).foreach(n => assertEquals(attempt(w, client, WrongLogin)._1.status, Status.Unauthorized, s"wrong password $n"))
    val (refused, body) = attempt(w, client, RightLogin)
    assertEquals((refused.status, code(body), retryAfter(refused), setCookie(refused).isEmpty), (Status.TooManyRequests, Some("rate-limited"), Some(WholeWindow), true))
  }
  private lazy val selfService = switchedOn.copy(imperative = switchedOn.imperative.map(_.copy(signup = true, requireApproval = false)))
  private def signingUp(w: World, user: String, requireTotp: Boolean): (Response[IO], Json) = {
    val totp = Totp.code(Totp.decodeSecret(PlaneTotpSecret).getOrElse(fail("secret")), Totp.stepAt(FrozenTime.Now))
    w.run(Method.POST, "/api/account/v1/signup", Some(Json.obj("username" -> Json.fromString(user), "email" -> Json.fromString(s"$user@example.test"),
      "password" -> Json.fromString(ImperativePassword), "totpSecret" -> Json.fromString(PlaneTotpSecret), "totpCode" -> Json.fromString(totp),
      "requireTotp" -> Json.fromBoolean(requireTotp)).noSpaces), (json :+ from("192.0.2.200"))*)
  }
  private def signUp(w: World, user: String, requireTotp: Boolean): Response[IO] = signingUp(w, user, requireTotp)._1
  private val modes: Vector[(String, () => PlaneSnapshot)] = Vector("imperative accounts off" -> (() => switchedOff), "imperative accounts on" -> (() => switchedOn))

  modes.foreach { (mode, snapshot) =>
    test(s"one client per IPv6 /64 and per IPv4 address, its IPv4-mapped form included ($mode)") { world() { w =>
      w.snapshot.set(snapshot())
      (1 to AttemptLimiter.RequestsPerAddress).foreach(n => assertEquals(attempt(w, "2001:db8:0:0:1::1", WrongLogin)._1.status, Status.Unauthorized, s"attempt $n"))
      val (sameNetwork, _) = attempt(w, "2001:db8::ffff:2", RightLogin)
      assertEquals((sameNetwork.status, retryAfter(sameNetwork)), (Status.TooManyRequests, Some(WholeWindow)))
      assertEquals(attempt(w, "2001:db8:0:1::1", RightLogin)._1.status, Status.Ok)
      (1 to AttemptLimiter.RequestsPerAddress).foreach(n => assertEquals(attempt(w, "::ffff:192.0.2.7", WrongLogin)._1.status, Status.Unauthorized, s"mapped attempt $n"))
      val (plain, _) = attempt(w, "192.0.2.7", RightLogin)
      assertEquals((plain.status, retryAfter(plain)), (Status.TooManyRequests, Some(WholeWindow)))
      assertEquals(attempt(w, "192.0.2.8", RightLogin)._1.status, Status.Ok)
    }}
    test(s"an attempt that established a session gives its slot back ($mode)") { world() { w =>
      w.snapshot.set(snapshot())
      (1 to AttemptLimiter.RequestsPerAddress).foreach(n => assertEquals(attempt(w, "192.0.2.1", RightLogin)._1.status, Status.Ok, s"sign-in $n"))
      assertEquals(attempt(w, "192.0.2.1", WrongLogin)._1.status, Status.Unauthorized)
      ninthWrongThenRefused(w, "192.0.2.1")
    }}
    test(s"a refused attempt reads no body, verifies no password and answers 429 with Retry-After ($mode)") { world() { w =>
      w.snapshot.set(snapshot())
      (1 to AttemptLimiter.RequestsPerAddress).foreach(n => assertEquals(attempt(w, "192.0.2.1", WrongLogin)._1.status, Status.Unauthorized, s"attempt $n"))
      val (verifications, transactions) = (w.store.verifications.get, w.store.transactions.get)
      val pulled = new AtomicBoolean(false)
      val (refused, body) = w.send(streamed("192.0.2.1", fs2.Stream.eval(IO(pulled.set(true))).drain ++ bytes(RightLogin))).unsafeRunSync()
      assertEquals((refused.status, code(body), retryAfter(refused), setCookie(refused).isEmpty), (Status.TooManyRequests, Some("rate-limited"), Some(WholeWindow), true))
      assertEquals((pulled.get, w.store.verifications.get, w.store.transactions.get, w.events.size), (false, verifications, transactions, 0))
    }}
    test(s"each outcome other than a session keeps its slot: a wrong password, a body that is no sign-in, an error ($mode)") { world() { w =>
      w.snapshot.set(snapshot())
      assertEquals(attempt(w, "192.0.2.1", WrongLogin)._1.status, Status.Unauthorized)
      ninthWrongThenRefused(w, "192.0.2.1")
      assertEquals(attempt(w, "192.0.2.2", """{"login":"alice"}""")._1.status, Status.BadRequest)
      ninthWrongThenRefused(w, "192.0.2.2")
      w.store.broken.set(true)
      assertEquals(attempt(w, "192.0.2.3", RightLogin)._1.status, Status.ServiceUnavailable)
      w.store.broken.set(false)
      ninthWrongThenRefused(w, "192.0.2.3")
    }}
    test(s"a cancelled attempt keeps its slot ($mode)") { world() { w =>
      w.snapshot.set(snapshot())
      val pulled = Deferred.unsafe[IO, Unit]
      (for {
        waiting <- w.send(streamed("192.0.2.1", fs2.Stream.eval(pulled.complete(())).drain ++ fs2.Stream.eval(IO.never[Unit]).drain ++ bytes(RightLogin))).start
        _ <- pulled.get
        _ <- waiting.cancel
      } yield ()).unsafeRunSync()
      ninthWrongThenRefused(w, "192.0.2.1")
    }}
  }
  modes.foreach { (mode, snapshot) =>
    test(s"a sign-in whose body does not arrive within the body time limit answers 503 with Retry-After ($mode)") { world() { w =>
      w.snapshot.set(snapshot())
      val scheduler = new ManualScheduler
      val answer = w.send(streamed("192.0.2.1", fs2.Stream.eval(IO.never[Unit]).drain ++ bytes(RightLogin))).unsafeToFuture()(using scheduler.runtime)
      scheduler.registered.acquire()
      scheduler.fire()
      val (response, body) = scala.concurrent.Await.result(answer, scala.concurrent.duration.Duration.Inf)
      assertEquals((response.status, code(body), retryAfter(response)),
        (Status.ServiceUnavailable, Some("unavailable"), Some(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString)))
    }}
  }
  test("a declared sign-in whose store fails answers 503 with Retry-After") { world() { w =>
    w.store.broken.set(true)
    val (response, body) = attempt(w, "192.0.2.1", RightLogin)
    assertEquals((response.status, code(body), retryAfter(response)),
      (Status.ServiceUnavailable, Some("unavailable"), Some(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString)))
  }}
  test("with imperative accounts on the window is consulted once per attempt: the eleventh wrong password is refused, not the sixth") { world() { w =>
    w.snapshot.set(switchedOn)
    /** The units of work `request` entered. */
    def units(request: => Status): (Status, Int) = {
      val before = w.store.transactions.get
      (request, w.store.transactions.get - before)
    }
    val admitted = (1 to AttemptLimiter.RequestsPerAddress).toVector.map(_ => units(attempt(w, "192.0.2.1", WrongLogin)._1.status))
    // An admitted attempt is the declared sign-in's two units of work: the one that ends for want of the password's
    // verification and the one that decides. The dispatcher hands a declared login on without a unit of its own.
    assertEquals(admitted.distinct, Vector((Status.Unauthorized, 2)), "the admitted attempts, each with the units of work it entered")
    // The eleventh is refused by the window before anything of the store: it verifies nothing and enters no unit of work.
    assertEquals(units(attempt(w, "192.0.2.1", WrongLogin)._1.status), (Status.TooManyRequests, 0))
    assertEquals(w.store.verifications.get, AttemptLimiter.RequestsPerAddress)
  }}
  test("a second factor still needed and an approval still needed keep their slots") { world() { w =>
    w.snapshot.set(selfService)
    assertEquals(signUp(w, "carol", requireTotp = true).status, Status.Ok)
    assertEquals(code(attempt(w, "192.0.2.1", s"""{"login":"carol","password":"$ImperativePassword"}""")._2), Some("totp-required"))
    ninthWrongThenRefused(w, "192.0.2.1")
    w.snapshot.set(selfService.copy(imperative = selfService.imperative.map(_.copy(requireApproval = true))))
    assertEquals(signUp(w, "dave", requireTotp = false).status, Status.Accepted)
    assertEquals(code(attempt(w, "192.0.2.2", s"""{"login":"dave","password":"$ImperativePassword"}""")._2), Some("pending-approval"))
    ninthWrongThenRefused(w, "192.0.2.2")
  }}
  test("with the credential gate full, a declared sign-in with imperative accounts off answers 503 with Retry-After, verifies nothing and keeps its slot") {
    world(gate = CredentialGate.resource(1, 0)) { w =>
      val (entered, release) = (Deferred.unsafe[IO, Unit], Deferred.unsafe[IO, Unit])
      w.snapshot.set(switchedOn)
      w.store.pause.set(entered.complete(()) *> release.get)
      val holder = (w.send(streamed("192.0.2.9", bytes("""{"login":"nobody","password":"synthetic-wrong-password"}"""))).start <* entered.get).unsafeRunSync()
      w.snapshot.set(switchedOff)
      // The holder waits before its first unit of work begins: whatever is entered now is the turned-away attempt's.
      val units = w.store.transactions.get
      val (turnedAway, body) = attempt(w, "192.0.2.1", RightLogin)
      val (verified, unitsEntered) = (w.store.verifications.get, w.store.transactions.get - units)
      release.complete(()).unsafeRunSync()
      holder.joinWithNever.unsafeRunSync()
      assertEquals((turnedAway.status, code(body), retryAfter(turnedAway), setCookie(turnedAway).isEmpty),
        (Status.ServiceUnavailable, Some("unavailable"), Some(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString), true))
      assertEquals((verified, unitsEntered), (0, 0), "the verifications made so far, and the units of work the turned-away attempt entered")
      ninthWrongThenRefused(w, "192.0.2.1")
    }
  }
  private lazy val refusingBearers = Defaults.copy(passwords = BearerSecretPasswords.Refused)
  /** A sign-in from `client` that presents the session `previous`. */
  private def replacing(client: String, previous: String): Request[IO] =
    streamed(client, bytes(RightLogin)).putHeaders(Header.Raw(CIString(session(previous)._1), session(previous)._2))
  test("a sign-in that committed its session and whose replacement of the previous session then fails keeps its slot (imperative accounts on)") {
    world(refusingBearers) { w =>
      w.snapshot.set(switchedOn)
      val previous = w.login("alice")
      // The sign-in's two units of work (the one that asks for the verification, the one that commits), then the replacement's.
      w.store.failing.set(w.store.transactions.get + 3)
      val (failed, body) = w.send(replacing("192.0.2.1", previous)).unsafeRunSync()
      assertEquals((failed.status, code(body), setCookie(failed).isEmpty), (Status.ServiceUnavailable, Some("unavailable"), true))
      ninthWrongThenRefused(w, "192.0.2.1")
    }
  }
  test("a declared sign-in that committed its session and whose ending of the previous one then fails keeps its slot (imperative accounts off)") {
    world() { w =>
      val previous = w.login("alice")
      w.failEnd.set(true)
      val (failed, body) = w.send(replacing("192.0.2.1", previous)).unsafeRunSync()
      assertEquals((failed.status, code(body), setCookie(failed).isEmpty), (Status.ServiceUnavailable, Some("unavailable"), true))
      ninthWrongThenRefused(w, "192.0.2.1")
    }
  }
  test("a sign-in cancelled after its session was committed, while it replaces the previous one, keeps its slot") {
    world(refusingBearers) { w =>
      w.snapshot.set(switchedOn)
      val previous = w.login("alice")
      val replacement = Deferred.unsafe[IO, Unit]
      // The sign-in's two units of work, then the replacement's.
      w.store.pauses.put(w.store.transactions.get + 3, replacement.complete(()) *> IO.never)
      (for {
        waiting <- w.send(replacing("192.0.2.1", previous)).start
        _ <- replacement.get
        _ <- waiting.cancel
      } yield ()).unsafeRunSync()
      ninthWrongThenRefused(w, "192.0.2.1")
    }
  }
  test("a declared id that left the configuration keeps its name from a sign-up, compared in ASCII lower case only") { world() { w =>
    // The second id is a Kelvin sign before "en": lower-cased as Unicode it would be "ken", lower-cased in ASCII it is not.
    val departing = Vector("Gus", "\u212Aen").map(id => AccountUser(id, "agent", id, None, None, true, AccountOrigin.Declarative))
    w.service.install(switchedOff.copy(users = declared.users ++ departing,
      declared = DeclaredDirectory(declared.directory.users ++ departing, declared.directory.admins))).unsafeRunSync()
    w.service.install(selfService).unsafeRunSync()
    w.snapshot.set(selfService)
    val (kept, keptBody) = signingUp(w, "gus", requireTotp = false)
    assertEquals((kept.status, code(keptBody), setCookie(kept).isEmpty), (Status.Conflict, Some("username-unavailable"), true))
    assertEquals(signUp(w, "ken", requireTotp = false).status, Status.Ok)
  }}
  test("an admission is used once: its second use is refused before anything is verified") { world() { w =>
    val (first, verified, again) = w.service.admitting("192.0.2.1") { attempt =>
      for {
        first <- w.service.login(attempt, "alice", "synthetic-wrong-password", None).attempt
        verified <- IO((w.store.verifications.get, w.store.transactions.get))
        again <- w.service.login(attempt, "alice", Password, None).attempt
      } yield (first, verified, again)
    }(_ => false).unsafeRunSync().fold(_ => fail("the window refused the first attempt"), identity)
    assert(first.isLeft, "a wrong password signed in")
    // The second use verifies nothing and enters no unit of work: both counts are as the first use left them.
    assertEquals((again.left.toOption.map(_.getClass.getSimpleName), (w.store.verifications.get, w.store.transactions.get)), (Some("IllegalStateException"), verified))
  }}

  // ---- standing that ends when a unit of work begins ----

  /** `request` with `change` made when its first transaction begins, before that transaction's work and after what the
    * request did until then (the route's checks, its lookups in units of work that only read): in units of work of its
    * own, which have ended when the transaction goes on (a step of the observed store). The reply, and whether the
    * change was made inside the request. */
  private def judgedInside(w: World, change: IO[Unit])(request: => (Response[IO], Json)): (Response[IO], Json, Boolean) = {
    val made = new AtomicBoolean(false)
    w.store.beforeTransaction.set(change *> IO(made.set(true)))
    val (response, body) = request
    (response, body, made.get)
  }
  /** How a reconciliation ends Bob's standing, and the declared users it leaves. */
  private lazy val endings: Vector[(String, Vector[AccountUser])] = {
    def bob(change: AccountUser => Option[AccountUser]): Vector[AccountUser] = declared.users.flatMap(user => if (user.id == "bob") change(user) else Some(user))
    Vector("removed" -> bob(_ => None), "disabled" -> bob(user => Some(user.copy(enabled = false))),
      "another password" -> bob(user => Some(user.copy(passwordHash = Some(ponygirls.auth.Password.hash("synthetic-other-plane-password".toCharArray))))))
  }
  /** A reconciliation that the service does not publish: the store is left with `users`, and every decision still reads
    * the configuration `s`. A reload of another process does so, and this one's between its installation and its
    * publication. */
  private def reconciling(w: World, s: PlaneSnapshot, users: Vector[AccountUser]): IO[Unit] =
    w.service.install(s.copy(users = users, declared = DeclaredDirectory(users, s.declared.admins)))
  /** What the account read answers the session cookie `secret`. */
  private def presenting(w: World, secret: String): Status = w.run(Method.GET, "/api/account/v1", None, (read :+ session(secret))*)._1.status
  /** The request of an administrator's session that enables or disables the imperative account `user`, as an effect that
    * fails unless it was served: it runs inside another request. */
  private def enabling(w: World, administrator: Vector[(String, String)], user: String, enabled: Boolean): IO[Unit] =
    w.send(w.request(Method.POST, s"/api/account/v1/admin/users/$user/enabled", Some(s"""{"enabled":$enabled}"""), administrator*)).flatMap { (response, _) =>
      IO.raiseUnless(response.status == Status.Ok)(new IllegalStateException(s"the administrator's request was answered ${response.status}"))
    }
  private val BobLogin = s"""{"login":"bob","password":"$Password"}"""

  modes.foreach { (mode, snapshot) =>
    test("a declared user whom a reconciliation removed, disabled or gave another password when the sign-in's transaction began, while the " +
        s"configuration the sign-in is decided under still admits the user, is unauthorized there and gets no session ($mode)") { world() { w =>
      w.snapshot.set(snapshot())
      val outcomes = endings.map { (ending, users) =>
        // The control: while Bob stands, the sign-in is served.
        val earlier = w.login("bob")
        val (refused, body, inside) = judgedInside(w, reconciling(w, snapshot(), users))(attempt(w, "192.0.2.1", BobLogin))
        // His entry is reconciled as it was: the session he held ended with his standing and stays ended.
        reconciling(w, snapshot(), declared.users).unsafeRunSync()
        (ending, refused.status, code(body), setCookie(refused).isEmpty, inside, presenting(w, earlier))
      }
      assertEquals(outcomes, endings.map((ending, _) => (ending, Status.Unauthorized, Some("unauthorized"), true, true, Status.Unauthorized)))
      // The control of the standing: restored, the same sign-in under the same configuration is served.
      assertEquals(attempt(w, "192.0.2.1", BobLogin)._1.status, Status.Ok)
    }}
  }
  test("an imperative user whom an administrator disabled when the sign-in's transaction began is unauthorized there and gets no session") { world() { w =>
    w.snapshot.set(selfService)
    val CarolLogin = s"""{"login":"carol","password":"$ImperativePassword"}"""
    val signedUp = cookieOf(signUp(w, "carol", requireTotp = false)).getOrElse(fail("session cookie expected"))
    val administrator = json :+ session(w.login("alice")) :+ actor("alice")
    // The control: while Carol stands, the sign-in is served.
    val earlier = cookieOf(attempt(w, "192.0.2.1", CarolLogin)._1).getOrElse(fail("session cookie expected"))
    val (refused, body, inside) = judgedInside(w, enabling(w, administrator, "carol", enabled = false))(attempt(w, "192.0.2.1", CarolLogin))
    // Enabled again: the sessions she held ended with her standing and stay ended.
    enabling(w, administrator, "carol", enabled = true).unsafeRunSync()
    assertEquals((refused.status, code(body), setCookie(refused).isEmpty, inside, Vector(signedUp, earlier).map(presenting(w, _))),
      (Status.Unauthorized, Some("unauthorized"), true, true, Vector(Status.Unauthorized, Status.Unauthorized)))
    assertEquals(attempt(w, "192.0.2.1", CarolLogin)._1.status, Status.Ok)
  }}
  test("a session that stood at the route's check, whose user a reconciliation removed, disabled or gave another password when the token's " +
      "transaction began, issues no token") { world() { w =>
    val issue = Some("""{"name":"client","scopes":["api"]}""")
    def issued: Vector[String] = w.store.read(_.tokens("bob")).unsafeRunSync().map(_.id)
    val outcomes = endings.map { (ending, users) =>
      val owner = json :+ session(w.login("bob")) :+ actor("bob")
      // The control: while Bob stands, the request is served.
      assertEquals(w.run(Method.POST, "/api/account/v1/tokens", issue, owner*)._1.status, Status.Ok, ending)
      val before = issued
      // The route's lookup of the session, which stands, is a unit of work that only reads; the transaction is the issue's.
      val (refused, body, inside) = judgedInside(w, reconciling(w, switchedOff, users))(w.run(Method.POST, "/api/account/v1/tokens", issue, owner*))
      val added = issued.diff(before)
      reconciling(w, switchedOff, declared.users).unsafeRunSync()
      (ending, refused.status, code(body), inside, added)
    }
    assertEquals(outcomes, endings.map((ending, _) => (ending, Status.Unauthorized, Some("unauthorized"), true, Vector.empty[String])))
  }}
  test("a session that stood at the route's check, whose imperative user an administrator disabled when the token's transaction began, issues no token") { world() { w =>
    w.snapshot.set(selfService)
    val owner = json :+ session(cookieOf(signUp(w, "carol", requireTotp = false)).getOrElse(fail("session cookie expected"))) :+ actor("carol")
    val administrator = json :+ session(w.login("alice")) :+ actor("alice")
    val issue = Some("""{"name":"client","scopes":["api"]}""")
    def issued: Vector[String] = w.store.read(_.tokens("carol")).unsafeRunSync().map(_.id)
    // The control: while Carol stands, the request is served.
    assertEquals(w.run(Method.POST, "/api/account/v1/tokens", issue, owner*)._1.status, Status.Ok)
    val before = issued
    val (refused, body, inside) = judgedInside(w, enabling(w, administrator, "carol", enabled = false))(w.run(Method.POST, "/api/account/v1/tokens", issue, owner*))
    assertEquals((refused.status, code(body), inside, issued.diff(before)), (Status.Unauthorized, Some("unauthorized"), true, Vector.empty[String]))
  }}

  // ---- the master switch published off when a unit of work begins (owner decision Q280, A) ----
  //
  // The switch suspends the imperative accounts, it revokes nothing. A request whose session stood at the route's check
  // and whose unit of work begins under a configuration without the switch is refused by that unit, and a refused
  // request has written nothing: the rows are as they were once the switch is on again.

  private val IssuePath = "/api/account/v1/tokens"
  private def issuing(name: String): Option[String] = Some(s"""{"name":"$name","scopes":["api"]}""")
  /** The issued tokens of `owner` as the store holds them, by name: `tokens` takes no configuration, so it reads the
    * rows of a suspended account too. The rows that are not revoked are the ones that count against the owner's limit
    * of active tokens. */
  private def tokenRows(w: World, owner: String): Vector[(String, String)] =
    w.store.read(_.tokens(owner)).unsafeRunSync().map(row => row.name -> (if (row.revoked) "revoked" else "active")).sorted
  /** The names of the tokens the account read lists for the session `cookie`, when it is served. */
  private def listedTokens(w: World, cookie: String): (Status, Vector[String]) = {
    val (response, body) = w.run(Method.GET, "/api/account/v1", None, (read :+ session(cookie))*)
    (response.status, body.hcursor.downField("tokens").focus.flatMap(_.asArray).getOrElse(Vector.empty).flatMap(_.hcursor.get[String]("name").toOption).sorted)
  }
  private val RefusedInside = (Status.Unauthorized, Some("unauthorized"), true, true)

  test("a session that stood at the route's check, whose account the master switch suspended when the token's transaction began, issues no " +
      "token: the reply is the refusal, and once the switch is on again no row of it is listed or counts against the limit") { world() { w =>
    w.snapshot.set(selfService)
    val cookie = cookieOf(signUp(w, "carol", requireTotp = false)).getOrElse(fail("session cookie expected"))
    val owner = json :+ session(cookie) :+ actor("carol")
    // The control: with the switch on throughout, the request is served and its row is kept.
    assertEquals(w.run(Method.POST, IssuePath, issuing("control"), owner*)._1.status, Status.Ok)
    // The route's lookup of the session, which stands, is a unit of work that only reads; the transaction is the issue's.
    val (refused, body, inside) = judgedInside(w, IO(w.snapshot.set(switchedOff)))(w.run(Method.POST, IssuePath, issuing("raced"), owner*))
    assertEquals((refused.status, code(body), body.hcursor.downField("secret").failed && setCookie(refused).isEmpty, inside), RefusedInside,
      "the reply to the issue whose transaction began with the switch off: status, code, no secret and no cookie, the switch published inside the request")
    val suspended = tokenRows(w, "carol")
    w.snapshot.set(selfService)
    // The switch is on again: the account read lists the tokens of her session, and the rows not revoked count against her limit.
    assertEquals((suspended, listedTokens(w, cookie), tokenRows(w, "carol").count(_._2 == "active")),
      (Vector("control" -> "active"), (Status.Ok, Vector("control")), 1),
      "a refused issue left a token row: carol's rows while the switch was off, the tokens her account read lists once it is on again, and her active tokens")
  }}
  test("a session that stood at the route's check, whose account the master switch suspended when the revocation's transaction began, revokes " +
      "no token: the reply is the refusal, and once the switch is on again the token is listed as it was and authenticates") { world() { w =>
    w.snapshot.set(selfService)
    val cookie = cookieOf(signUp(w, "carol", requireTotp = false)).getOrElse(fail("session cookie expected"))
    val owner = json :+ session(cookie) :+ actor("carol")
    def issued(name: String): (String, String) = {
      val (response, body) = w.run(Method.POST, IssuePath, issuing(name), owner*)
      assertEquals(response.status, Status.Ok, name)
      (body.hcursor.downField("token").get[String]("id").getOrElse(fail("a token id expected")), body.hcursor.get[String]("secret").getOrElse(fail("a secret expected")))
    }
    def revoking(id: String): (Response[IO], Json) = w.run(Method.POST, s"$IssuePath/$id/revoke", Some("{}"), owner*)
    def authenticates(secret: String): Boolean = w.service.resolve(_ => Presented(secret, false, true)).attempt.unsafeRunSync().exists(_.authority.userId == "carol")
    val ((control, _), (raced, racedSecret)) = (issued("control"), issued("raced"))
    // The control: with the switch on throughout, the revocation is served and kept.
    assertEquals((revoking(control)._1.status, tokenRows(w, "carol")), (Status.Ok, Vector("control" -> "revoked", "raced" -> "active")))
    val (refused, body, inside) = judgedInside(w, IO(w.snapshot.set(switchedOff)))(revoking(raced))
    assertEquals((refused.status, code(body), setCookie(refused).isEmpty, inside), RefusedInside,
      "the reply to the revocation whose transaction began with the switch off: status, code, no cookie, the switch published inside the request")
    val suspended = tokenRows(w, "carol")
    w.snapshot.set(selfService)
    assertEquals((suspended, tokenRows(w, "carol"), authenticates(racedSecret)),
      (Vector("control" -> "revoked", "raced" -> "active"), Vector("control" -> "revoked", "raced" -> "active"), true),
      "a refused revocation revoked the token: carol's rows while the switch was off and once it is on again, and whether the token's secret authenticates then")
  }}
  // The unit reads the configuration first, and the switch can be published off after that read (owner decision
  // Q299): while the unit waits for the owner's lock, or after its write. The unit judges the switch again when the
  // write returned, and a unit that finds it off is refused there and leaves nothing.

  /** Carol with a session and the tokens `control` and `kept`: her headers, her cookie, the id and the secret of `kept`. */
  private def withTokens(w: World): (Vector[(String, String)], String, String, String) = {
    w.snapshot.set(selfService)
    val cookie = cookieOf(signUp(w, "carol", requireTotp = false)).getOrElse(fail("session cookie expected"))
    val owner = json :+ session(cookie) :+ actor("carol")
    def issued(name: String): (String, String) = {
      val (response, body) = w.run(Method.POST, IssuePath, issuing(name), owner*)
      assertEquals(response.status, Status.Ok, name)
      (body.hcursor.downField("token").get[String]("id").getOrElse(fail("a token id expected")), body.hcursor.get[String]("secret").getOrElse(fail("a secret expected")))
    }
    issued("control")
    val (kept, secret) = issued("kept")
    (owner, cookie, kept, secret)
  }
  private def authenticatesAs(w: World, user: String, secret: String): Boolean =
    w.service.resolve(_ => Presented(secret, false, true)).attempt.unsafeRunSync().exists(_.authority.userId == user)
  /** `request` with the switch published off by `hook` of the observed store, once; the reply as [[RefusedInside]] states it. */
  private def suspendedBy(w: World, hook: AtomicReference[() => Unit])(request: => (Response[IO], Json)): (Status, Option[String], Boolean, Boolean) = {
    val made = new AtomicBoolean(false)
    hook.set(() => { w.snapshot.set(switchedOff); made.set(true) })
    val (response, body) = request
    (response.status, code(body), body.hcursor.downField("secret").failed && setCookie(response).isEmpty, made.get)
  }
  Vector[(String, World => AtomicReference[() => Unit])](
    "while its unit had yet to take the owner's exclusion for the write" -> (_.store.beforeWrite),
    "after its write returned and before its unit ended" -> (_.store.afterWrite)).foreach { (moment, hook) =>
    test(s"a token issue and a revocation whose account the master switch suspended $moment are refused there, and nothing of them stays: once " +
        "the switch is on again no row of the issue is listed, and the token of the revocation is listed as it was and authenticates") { world() { w =>
      val (owner, cookie, kept, secret) = withTokens(w)
      val issue = suspendedBy(w, hook(w))(w.run(Method.POST, IssuePath, issuing("raced"), owner*))
      val afterIssue = tokenRows(w, "carol")
      w.snapshot.set(selfService)
      val revocation = suspendedBy(w, hook(w))(w.run(Method.POST, s"$IssuePath/$kept/revoke", Some("{}"), owner*))
      w.snapshot.set(selfService)
      assertEquals((issue, revocation), (RefusedInside, RefusedInside), "the replies to the issue and to the revocation: status, code, neither secret nor cookie, " +
        "the switch published inside the unit")
      assertEquals((afterIssue, tokenRows(w, "carol"), listedTokens(w, cookie), authenticatesAs(w, "carol", secret)),
        (Vector("control" -> "active", "kept" -> "active"), Vector("control" -> "active", "kept" -> "active"), (Status.Ok, Vector("control", "kept")), true),
        "a refused issue left a row, or a refused revocation was applied: carol's rows after the issue and at the end, the tokens her account read lists, " +
        "and whether the secret of the token to be revoked authenticates")
    }}
  }
  test("recorded, not closed: a token issue and a revocation whose account the master switch suspended after their unit committed and before the " +
      "route renewed the session are answered 401, and the row of the issue is kept and the revocation applied") { world() { w =>
    val (owner, cookie, kept, secret) = withTokens(w)
    // The route reads the configuration for the renewal before the renewal's unit of work begins: the switch is
    // published when the transaction of the issue or of the revocation has committed.
    def late(request: => (Response[IO], Json)): (Status, Option[String], Boolean, Boolean) = {
      val made = new AtomicBoolean(false)
      w.store.onceCommitted.set(IO { w.snapshot.set(switchedOff); made.set(true) })
      val (response, body) = request
      (response.status, code(body), body.hcursor.downField("secret").failed && setCookie(response).isEmpty, made.get)
    }
    val issue = late(w.run(Method.POST, IssuePath, issuing("late"), owner*))
    w.snapshot.set(selfService)
    val revocation = late(w.run(Method.POST, s"$IssuePath/$kept/revoke", Some("{}"), owner*))
    w.snapshot.set(selfService)
    assertEquals((issue, revocation), (RefusedInside, RefusedInside))
    assertEquals((tokenRows(w, "carol"), listedTokens(w, cookie), authenticatesAs(w, "carol", secret)),
      (Vector("control" -> "active", "kept" -> "revoked", "late" -> "active"), (Status.Ok, Vector("control", "kept", "late")), false),
      "what a switch published off between the commit and the renewal leaves: carol's rows, the tokens her account read lists, and whether the " +
      "revoked token's secret authenticates")
  }}
  /** `request` with the master switch published off when its unit of work number `unit` begins, counted from the
    * request's first, those that only read included (a step of the observed store): for an operation that derives, the
    * unit after its derivation, which decides. The reply, and whether the switch was published inside the request. */
  private def suspendedAt(w: World, unit: Int)(request: => (Response[IO], Json)): (Response[IO], Json, Boolean) = {
    val made = new AtomicBoolean(false)
    w.store.pauses.put(w.store.transactions.get + unit, IO { w.snapshot.set(switchedOff); made.set(true) })
    val (response, body) = request
    (response, body, made.get)
  }
  test("the other operations that write judge the master switch in the unit of work that decides: published off when that unit begins, a sign-in " +
      "establishes no session, a sign-up creates no account, a recovery replaces no password, a change of e-mail and an indexing choice are " +
      "not stored; a sign-out is answered as its unit left the session") { world() { w =>
    w.snapshot.set(selfService)
    val cookie = cookieOf(signUp(w, "carol", requireTotp = false)).getOrElse(fail("session cookie expected"))
    val carol = json :+ session(cookie) :+ actor("carol")
    def accounts: Int = w.store.read(_.activeImperativeUsers()).unsafeRunSync()
    /** `operation` with the switch published off when its unit number `unit` begins, and the switch on again afterwards:
      * the reply (status, code, no cookie, the switch published inside the request) and the writes of imperative user
      * rows the operation made. */
    def raced(unit: Int)(operation: => (Response[IO], Json)): ((Status, Option[String], Boolean, Boolean), Long) = {
      val writes = w.rowWrites()
      val (response, body, inside) = suspendedAt(w, unit)(operation)
      w.snapshot.set(selfService)
      ((response.status, code(body), setCookie(response).isEmpty, inside), w.rowWrites() - writes)
    }
    val notFound = (Status.NotFound, Some("not-found"), true, true)
    // A sign-in, a sign-up and a recovery are two units of work each: the first ends for want of the derivation, and the
    // second, which would establish the session, insert the account or store the new hash, finds the switch off.
    assertEquals(raced(2)(signingIn(w, "192.0.2.1", "carol", ImperativePassword)), (RefusedInside, 0L), "a sign-in")
    val before = accounts
    assertEquals((raced(2)(signingUp(w, "dave", requireTotp = false)), accounts), ((notFound, 0L), before), "a sign-up, and the active imperative accounts after it")
    val recovery = raced(2)(w.run(Method.POST, "/api/account/v1/recover", fields("username" -> text("carol"), "totp" -> text(totpCode(PlaneTotpSecret, 1)),
      "password" -> text("synthetic recovered plane password")), json*))
    assertEquals((recovery, signingIn(w, "192.0.2.2", "carol", ImperativePassword)._1.status), ((notFound, 0L), Status.Ok),
      "a recovery, and the sign-in with the password it would have replaced")
    // An authenticated operation of the imperative core: the first unit reads the presented session, the second is the
    // transaction.
    assertEquals(raced(2)(w.run(Method.POST, "/api/account/v1/profile/email", fields("email" -> text("carol@elsewhere.example.test")), carol*)),
      (notFound, 0L), "a change of e-mail")
    // An indexing choice, likewise two units: its transaction finds that the configuration is not the one the request
    // was admitted under.
    def preference: Json = w.run(Method.GET, "/api/account/v1/indexing", None, (read :+ session(cookie))*)._2
    val stored = preference
    assertEquals((raced(2)(w.run(Method.POST, "/api/account/v1/indexing", Some("""{"choice":"disabled"}"""), carol*)), preference),
      (((Status.Conflict, Some("conflict"), true, true), 0L), stored), "an indexing choice, and the preference read after it")
    // A sign-out is not renewed by the route, so its reply is its unit's: whichever way the unit decided, the reply and
    // the session agree once the switch is on again.
    val (signedOut, _, inside) = judgedInside(w, IO(w.snapshot.set(switchedOff)))(w.run(Method.POST, "/api/account/v1/logout", Some("{}"), carol*))
    w.snapshot.set(selfService)
    val standing = presenting(w, cookie)
    assert(inside && (signedOut.status == Status.Ok) != (standing == Status.Ok) && Set(Status.Ok, Status.Unauthorized)(signedOut.status),
      s"a sign-out answered ${signedOut.status} left a session that is answered $standing once the switch is on again (the switch published inside the request: $inside)")
  }}

  // ---- password derivations outside the units of work (owner decision Q266) ----

  /** `operation` with PBKDF2 itself observed (`Pbkdf2Probe`): the units of work of the world's store that were open at
    * each derivation, in order. The count is the observed store's: a unit is open from the first call of its work to
    * its return or throw, on whatever thread the store runs it. So no sleep and no thread's identity is involved, and a
    * derivation by anything, on any thread, while a unit of the store is open is seen with a count above zero. */
  private def derivedWith[A](w: World)(operation: => A): (A, Vector[Int]) = {
    val open = new ConcurrentLinkedQueue[Int]
    val result = Pbkdf2Probe.watching(() => { open.add(w.store.open.get); () })(operation)
    (result, open.asScala.toVector)
  }
  /** `operation` makes exactly `derivations` password derivations, each while no unit of work of the store is open. */
  private def outside[A](w: World, what: String, derivations: Int)(operation: => A): A = {
    val (result, open) = derivedWith(w)(operation)
    assertEquals(open, Vector.fill(derivations)(0), s"$what: the units of work open at each of its password derivations")
    result
  }
  private val OtherTotpSecret = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
  /** The code of `secret` at the fixed instant's step plus `ahead`; one step ahead is accepted and spends a later step. */
  private def totpCode(secret: String, ahead: Long): String =
    Totp.code(Totp.decodeSecret(secret).getOrElse(fail("secret")), Totp.stepAt(FrozenTime.Now) + ahead)
  /** Six digits that no step of the verification window gives. */
  private lazy val wrongCode: String = {
    val accepted = (-Totp.WindowSteps to Totp.WindowSteps).map(totpCode(PlaneTotpSecret, _)).toSet
    Iterator.from(0).map(n => f"$n%06d").find(!accepted(_)).getOrElse(fail("no wrong code"))
  }
  private def loginBody(name: String, password: String, totp: Option[String] = None): String =
    Json.fromFields(Vector("login" -> Json.fromString(name), "password" -> Json.fromString(password)) ++ totp.map(code => "totp" -> Json.fromString(code))).noSpaces
  private def signingIn(w: World, client: String, name: String, password: String, totp: Option[String] = None): (Response[IO], Json) =
    attempt(w, client, loginBody(name, password, totp))
  /** The same sign-in as an effect, for a case that runs several at once. */
  private def sending(w: World, client: String, name: String, password: String, totp: Option[String] = None): IO[(Response[IO], Json)] =
    w.send(streamed(client, bytes(loginBody(name, password, totp))))
  private def fields(members: (String, Json)*): Option[String] = Some(Json.obj(members*).noSpaces)
  private def text(value: String): Json = Json.fromString(value)
  private def answered(reply: (Response[IO], Json)): (Status, Option[String], Boolean) = (reply._1.status, code(reply._2), setCookie(reply._1).isEmpty)
  private val Refused = (Status.Unauthorized, Some("unauthorized"), true)
  private lazy val enrolling = selfService.copy(imperative = selfService.imperative.map(_.copy(enrollment = true)))

  modes.foreach { (mode, snapshot) =>
    test(s"a declared sign-in derives once, with no unit of work open: the right password, a wrong one, a login that selects nobody ($mode)") { world() { w =>
      w.snapshot.set(snapshot())
      assertEquals(outside(w, "the right password", 1)(attempt(w, "192.0.2.1", RightLogin))._1.status, Status.Ok)
      assertEquals(outside(w, "a wrong password", 1)(attempt(w, "192.0.2.2", WrongLogin))._1.status, Status.Unauthorized)
      assertEquals(outside(w, "a login that selects nobody", 1)(signingIn(w, "192.0.2.3", "nobody", Password))._1.status, Status.Unauthorized)
    }}
  }
  test("an imperative sign-in derives once, with no unit of work open: the right password, a wrong one, an unknown name, and during the " +
      "password lock without a code, with a wrong code and with the right one") { world() { w =>
    w.snapshot.set(selfService)
    assertEquals(outside(w, "the sign-up", 1)(signUp(w, "carol", requireTotp = false)).status, Status.Ok)
    assertEquals(outside(w, "the right password", 1)(signingIn(w, "192.0.2.1", "carol", ImperativePassword))._1.status, Status.Ok)
    assertEquals(outside(w, "an unknown name", 1)(signingIn(w, "192.0.2.2", "nobody", ImperativePassword))._1.status, Status.Unauthorized)
    // Ten wrong passwords, each from a client of its own: the tenth starts the lock.
    (1 to LockSchedule.Password.threshold).foreach { n =>
      assertEquals(outside(w, s"wrong password $n", 1)(signingIn(w, s"198.51.100.$n", "carol", "synthetic-wrong-password"))._1.status, Status.Unauthorized)
    }
    assertEquals(answered(outside(w, "locked, no code, the right password", 1)(signingIn(w, "192.0.2.3", "carol", ImperativePassword))), Refused)
    assertEquals(answered(outside(w, "locked, the right password, a wrong code", 1)(signingIn(w, "192.0.2.4", "carol", ImperativePassword, Some(wrongCode)))), Refused)
    assertEquals(outside(w, "locked, the right password and code", 1)(signingIn(w, "192.0.2.5", "carol", ImperativePassword, Some(totpCode(PlaneTotpSecret, 1))))._1.status, Status.Ok)
  }}
  test("the operations that hash a new password derive with no unit of work open: sign-up, the redemption of an invitation and of a reset, " +
      "recovery, and a password change, whose proof and hash are two derivations") { world() { w =>
    w.snapshot.set(enrolling)
    val administrator = json :+ session(w.login("alice")) :+ actor("alice")
    def redeeming(enrollment: String, password: String, email: Option[String]): (Response[IO], Json) =
      w.run(Method.POST, "/api/account/v1/enrollments/redeem", Some(Json.fromFields(Vector("code" -> text(enrollment), "password" -> text(password),
        "totpSecret" -> text(PlaneTotpSecret), "totpCode" -> text(totpCode(PlaneTotpSecret, 0)), "requireTotp" -> Json.False) ++ email.map("email" -> text(_))).noSpaces), json*)
    def issuedCode(reply: (Response[IO], Json)): String = {
      assertEquals(reply._1.status, Status.Ok)
      reply._2.hcursor.get[String]("code").getOrElse(fail("an enrollment code expected"))
    }
    assertEquals(outside(w, "a sign-up", 1)(signUp(w, "carol", requireTotp = false)).status, Status.Ok)
    val invitation = issuedCode(outside(w, "an invitation, which needs no proof", 0)(
      w.run(Method.POST, "/api/account/v1/admin/enrollments", Some("""{"username":"erin"}"""), administrator*)))
    assertEquals(outside(w, "the redemption of an invitation", 1)(redeeming(invitation, ImperativePassword, Some("erin@example.test")))._1.status, Status.Ok)
    val reset = issuedCode(outside(w, "a reset, issued on the administrator's proof", 1)(
      w.run(Method.POST, "/api/account/v1/admin/users/carol/reset", fields("currentPassword" -> text(Password)), administrator*)))
    assertEquals(outside(w, "the redemption of a reset", 1)(redeeming(reset, "synthetic reset plane password", None))._1.status, Status.Ok)
    val recovered = outside(w, "a recovery", 1)(w.run(Method.POST, "/api/account/v1/recover", fields("username" -> text("erin"),
      "totp" -> text(totpCode(PlaneTotpSecret, 1)), "password" -> text("synthetic recovered plane password")), json*))
    assertEquals(recovered._1.status, Status.Ok)
    val erin = json :+ session(cookieOf(recovered._1).getOrElse(fail("session cookie expected"))) :+ actor("erin")
    def changing(current: String): (Response[IO], Json) = w.run(Method.POST, "/api/account/v1/profile/password",
      fields("currentPassword" -> text(current), "newPassword" -> text("synthetic changed plane password")), erin*)
    assertEquals(code(outside(w, "a password change refused at its proof", 1)(changing("synthetic-wrong-password"))._2), Some("proof-rejected"))
    assertEquals(outside(w, "a password change", 2)(changing("synthetic recovered plane password"))._1.status, Status.Ok)
  }}
  test("a proof of the current password derives once, with no unit of work open: the replacement of the second factor's secret, the administrator " +
      "flag set by a declared and by an imperative administrator, the indexing override, and a proof that fails") { world() { w =>
    w.snapshot.set(selfService)
    val administrator = json :+ session(w.login("alice")) :+ actor("alice")
    val carol = json :+ session(cookieOf(signUp(w, "carol", requireTotp = false)).getOrElse(fail("session cookie expected"))) :+ actor("carol")
    assertEquals(signUp(w, "dave", requireTotp = false).status, Status.Ok)
    def flag(user: String, proof: String, as: Vector[(String, String)]): (Response[IO], Json) =
      w.run(Method.POST, s"/api/account/v1/admin/users/$user/admin", fields("admin" -> Json.True, "currentPassword" -> text(proof)), as*)
    assertEquals(outside(w, "the replacement of the second factor's secret", 1)(w.run(Method.POST, "/api/account/v1/profile/totp", fields(
      "currentPassword" -> text(ImperativePassword), "totpSecret" -> text(OtherTotpSecret), "totpCode" -> text(totpCode(OtherTotpSecret, 0))), carol*))._1.status, Status.Ok)
    assertEquals(code(outside(w, "a declared administrator's proof that fails", 1)(flag("carol", "synthetic-wrong-password", administrator))._2), Some("proof-rejected"))
    assertEquals(outside(w, "a declared administrator's proof", 1)(flag("carol", Password, administrator))._1.status, Status.Ok)
    assertEquals(outside(w, "an imperative administrator's proof", 1)(flag("dave", ImperativePassword, carol))._1.status, Status.Ok)
    assertEquals(outside(w, "the indexing override", 1)(w.run(Method.POST, "/api/account/v1/admin/indexing", fields("userId" -> text("dave"),
      "override" -> text("disabled"), "currentPassword" -> text(Password)), administrator*))._1.status, Status.Ok)
  }}

  // The orders below are forced: a derivation is held back after it was made (no unit of work is open then), what the
  // case wants decided happens, and the derivation is released into its deciding unit.

  test("of four wrong passwords for one account that were all verified before any of them was counted, every one is counted: the fourth " +
      "starts the lock, as it would have had they come one after another") {
    val paced = new Paced
    world(gate = CredentialGate.resource(4, 0), paced = Some(paced)) { w =>
      w.snapshot.set(selfService)
      assertEquals(signUp(w, "carol", requireTotp = false).status, Status.Ok)
      val stored = paced.hashed.asScala.toVector.last
      (1 to LockSchedule.Password.threshold - 4).foreach(n => assertEquals(answered(signingIn(w, s"198.51.100.$n", "carol", "synthetic-wrong-password")), Refused, s"failure $n"))
      val guesses = Vector.tabulate(4)(n => s"synthetic-wrong-guess-$n")
      val holds = guesses.map(paced.hold(_, 1))
      val replies = (for {
        running <- guesses.zipWithIndex.traverse((guess, n) => sending(w, s"203.0.113.$n", "carol", guess).start)
        _ <- IO.blocking(holds.foreach(_.derived.await()))
        // All four were verified against the account's hash while its counter stood four short of the lock, and none has entered its deciding unit.
        verified <- IO(paced.checked.asScala.toVector.takeRight(4))
        _ <- IO(holds.foreach(_.release.countDown()))
        replies <- running.traverse(_.joinWithNever)
      } yield (verified, replies)).unsafeRunSync()
      assertEquals(replies._1, Vector.fill(4)(stored), "a guess was not verified against the account's hash before the others were counted")
      assertEquals(replies._2.map(answered), Vector.fill(4)(Refused))
      assertEquals(w.events.asScala.toVector.count(_.kind == AccountEventKind.Locked), 1, "the four guesses did not start the lock exactly once")
      // The lock holds: the right password is answered as an unknown name's, after a check of the dummy hash.
      assertEquals(answered(signingIn(w, "192.0.2.9", "carol", ImperativePassword)), Refused)
      assertEquals(paced.checked.asScala.toVector.last, ponygirls.auth.Password.dummyHash)
    }
  }
  test("a right password that was verified before the lock started is refused once the lock holds: the deciding unit judges the lock again, " +
      "and the attempt makes no second derivation and enters two units of work") {
    val paced = new Paced
    world(paced = Some(paced)) { w =>
      w.snapshot.set(selfService)
      assertEquals(signUp(w, "carol", requireTotp = false).status, Status.Ok)
      val stored = paced.hashed.asScala.toVector.last
      (1 until LockSchedule.Password.threshold).foreach(n => assertEquals(answered(signingIn(w, s"198.51.100.$n", "carol", "synthetic-wrong-password")), Refused, s"failure $n"))
      val hold = paced.hold(ImperativePassword, 1)
      val units = IO(w.store.transactions.get)
      val checkedBefore = paced.checked.size
      val (verified, tenth, right, entered) = (for {
        before <- units
        signing <- sending(w, "203.0.113.1", "carol", ImperativePassword).start
        _ <- IO.blocking(hold.derived.await())
        verified <- IO(paced.checked.asScala.toVector.last)
        held <- units
        // The tenth wrong password is counted and starts the lock while the right one waits between its derivation and its unit.
        tenth <- sending(w, "203.0.113.2", "carol", "synthetic-wrong-password")
        counted <- units
        _ <- IO(hold.release.countDown())
        right <- signing.joinWithNever
        decided <- units
      } yield (verified, tenth, right, (held - before, counted - held, decided - counted))).unsafeRunSync()
      assertEquals((verified, answered(tenth), w.events.asScala.toVector.count(_.kind == AccountEventKind.Locked)), (stored, Refused, 1))
      assertEquals(answered(right), Refused, "a password verified before the lock signed in during it")
      // The two attempts made one derivation each, and the last check is still one against the account's hash, the
      // tenth wrong password's: the attempt in the lock was not verified a second time, against the dummy hash. Its
      // units of work are two, the one that ended for want of its derivation and, after the two of the tenth wrong
      // password, the one that decided.
      assertEquals(paced.checked.asScala.toVector.drop(checkedBefore), Vector(stored, stored), "the attempt made a second derivation once the lock held")
      assertEquals(entered, (1, 2, 1), "the units of work the attempt entered before its derivation, the tenth wrong password's, and the attempt's after it")
    }
  }
  test("an imperative sign-in verified against the hash a password change then replaced is decided against the new hash: the old password is " +
      "refused, and a new password verified against the old hash signs in") {
    val paced = new Paced
    world(paced = Some(paced)) { w =>
      w.snapshot.set(selfService)
      val (second, third) = ("synthetic second plane password", "synthetic third plane password")
      def changing(cookie: String, current: String, next: String): IO[(Response[IO], Json)] = w.send(w.request(Method.POST, "/api/account/v1/profile/password",
        fields("currentPassword" -> text(current), "newPassword" -> text(next)), (json :+ session(cookie) :+ actor("carol"))*))
      /** A sign-in with `password`, verified, then the change, then the sign-in's deciding unit: the two replies. */
      def across(cookie: String, password: String, current: String, next: String): ((Response[IO], Json), (Response[IO], Json)) = {
        val hold = paced.hold(password, 1)
        (for {
          signing <- sending(w, "203.0.113.1", "carol", password).start
          _ <- IO.blocking(hold.derived.await())
          changed <- changing(cookie, current, next)
          _ <- IO(hold.release.countDown())
          signed <- signing.joinWithNever
        } yield (changed, signed)).unsafeRunSync()
      }
      val first = cookieOf(signUp(w, "carol", requireTotp = false)).getOrElse(fail("session cookie expected"))
      val (changed, stale) = across(first, ImperativePassword, ImperativePassword, second)
      assertEquals(changed._1.status, Status.Ok)
      assertEquals(answered(stale), Refused, "a password verified against the replaced hash signed in")
      assertEquals(paced.checked.asScala.toVector.last, paced.hashed.asScala.toVector.last, "the sign-in was not verified again, against the hash the change stored")
      val (again, fresh) = across(cookieOf(changed._1).getOrElse(fail("session cookie expected")), third, second, third)
      assertEquals((again._1.status, fresh._1.status, setCookie(fresh._1).nonEmpty), (Status.Ok, Status.Ok, true))
      assertEquals(paced.checked.asScala.toVector.last, paced.hashed.asScala.toVector.last)
    }
  }
  test("a declared sign-in verified against the hash a reload then replaced is decided against the new hash: the old password is refused, " +
      "and the new one verified against the old hash signs in") {
    val paced = new Paced
    world(paced = Some(paced)) { w =>
      val other = "synthetic-other-plane-password"
      val rotated = endings.collectFirst { case ("another password", users) => switchedOff.copy(users = users, declared = DeclaredDirectory(users, declared.directory.admins)) }
        .getOrElse(fail("no ending"))
      def hashOfBob(s: PlaneSnapshot): String = s.users.find(_.id == "bob").flatMap(_.passwordHash).getOrElse(fail("no hash"))
      /** A sign-in of Bob with `password`, verified, then the reload to `next` installed and published, then the sign-in's deciding unit. */
      def across(password: String, next: PlaneSnapshot): (Response[IO], Json) = {
        val hold = paced.hold(password, 1)
        (for {
          signing <- sending(w, "203.0.113.1", "bob", password).start
          _ <- IO.blocking(hold.derived.await())
          _ <- w.service.install(next) *> IO(w.snapshot.set(next))
          _ <- IO(hold.release.countDown())
          signed <- signing.joinWithNever
        } yield signed).unsafeRunSync()
      }
      assertEquals(answered(across(Password, rotated)), Refused, "a password verified against the replaced hash signed in")
      assertEquals(paced.checked.asScala.toVector.takeRight(2), Vector(hashOfBob(switchedOff), hashOfBob(rotated)))
      // Bob's password is the other one now; the first one, verified against the other's hash, signs in once the reload restored it.
      assertEquals(answered(signingIn(w, "192.0.2.1", "bob", other))._1, Status.Ok)
      val restored = across(Password, switchedOff)
      assertEquals((restored._1.status, setCookie(restored._1).nonEmpty), (Status.Ok, true))
      assertEquals(paced.checked.asScala.toVector.takeRight(2), Vector(hashOfBob(rotated), hashOfBob(switchedOff)))
    }
  }
  test("two sign-ins with one code that were both verified before either was decided establish one session: the second finds the step spent") {
    val paced = new Paced
    world(paced = Some(paced)) { w =>
      w.snapshot.set(selfService)
      assertEquals(signUp(w, "carol", requireTotp = true).status, Status.Ok)
      val next = totpCode(PlaneTotpSecret, 1)
      val hold = paced.hold(ImperativePassword, 2)
      val replies = (for {
        running <- Vector("203.0.113.1", "203.0.113.2").traverse(client => sending(w, client, "carol", ImperativePassword, Some(next)).start)
        _ <- IO.blocking(hold.derived.await())
        _ <- IO(hold.release.countDown())
        replies <- running.traverse(_.joinWithNever)
      } yield replies).unsafeRunSync()
      assertEquals(replies.map(answered).sortBy(_._1.code), Vector((Status.Ok, None, false), Refused))
      assertEquals(answered(signingIn(w, "192.0.2.1", "carol", ImperativePassword, Some(next))), Refused, "the spent code signed in again")
    }
  }
  test("a declared user whose standing a reconciliation ended after the sign-in's password was verified, and an imperative user an administrator " +
      "disabled then, are unauthorized in the deciding unit and get no session") {
    val paced = new Paced
    world(paced = Some(paced)) { w =>
      w.snapshot.set(selfService)
      val administrator = json :+ session(w.login("alice")) :+ actor("alice")
      assertEquals(signUp(w, "carol", requireTotp = false).status, Status.Ok)
      /** A sign-in, verified, then `change`, then the sign-in's deciding unit, then `restore`. */
      def across(name: String, password: String, change: IO[Unit], restore: IO[Unit]): (Response[IO], Json) = {
        val hold = paced.hold(password, 1)
        (for {
          signing <- sending(w, "203.0.113.1", name, password).start
          _ <- IO.blocking(hold.derived.await())
          _ <- change
          _ <- IO(hold.release.countDown())
          signed <- signing.joinWithNever
          _ <- restore
        } yield signed).unsafeRunSync()
      }
      val outcomes = endings.map((ending, users) => ending -> answered(across("bob", Password, reconciling(w, selfService, users), reconciling(w, selfService, declared.users))))
      assertEquals(outcomes, endings.map((ending, _) => ending -> Refused))
      assertEquals(answered(across("carol", ImperativePassword, enabling(w, administrator, "carol", enabled = false), enabling(w, administrator, "carol", enabled = true))), Refused)
      // The controls: with their standing restored, both sign-ins are served.
      assertEquals((signingIn(w, "192.0.2.1", "bob", Password)._1.status, signingIn(w, "192.0.2.2", "carol", ImperativePassword)._1.status), (Status.Ok, Status.Ok))
    }
  }
  // A name nobody has: the declared sign-in with imperative accounts off, the imperative core with them on; a declared
  // login with them on is the dispatcher's fallback to the declared sign-in.
  (modes.map((mode, snapshot) => (mode, snapshot, "nobody")) :+ ("imperative accounts on, a declared login", () => switchedOn, "bob")).foreach { (mode, snapshot, name) =>
    test("the credential gate brackets a sign-in's derivation: while one is held back between its two units of work the gate's one place stays " +
        s"taken, and a second sign-in is answered 503 with Retry-After and verifies nothing ($mode)") {
      val paced = new Paced
      world(gate = CredentialGate.resource(1, 0), paced = Some(paced)) { w =>
        w.snapshot.set(snapshot())
        val hold = paced.hold("synthetic-wrong-password", 1)
        val (turnedAway, checks, held) = (for {
          signing <- sending(w, "203.0.113.1", name, "synthetic-wrong-password").start
          _ <- IO.blocking(hold.derived.await())
          before <- IO(paced.checked.size)
          turnedAway <- sending(w, "203.0.113.2", name, Password)
          after <- IO(paced.checked.size)
          _ <- IO(hold.release.countDown())
          held <- signing.joinWithNever
        } yield (turnedAway, (before, after), held)).unsafeRunSync()
        assertEquals((turnedAway._1.status, code(turnedAway._2), retryAfter(turnedAway._1)),
          (Status.ServiceUnavailable, Some("unavailable"), Some(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString)))
        assertEquals((checks, answered(held)), ((1, 1), Refused))
      }
    }
  }
  test("a sign-in whose hash is replaced after each of its verifications is given the bound's derivations and then answered 503 with Retry-After: " +
      "it establishes nothing, and the next sign-in is served") {
    val paced = new Paced
    world(paced = Some(paced)) { w =>
      val rotations = PasswordDerivations.Maximum + 2
      // Made before the attempt: a reload gives Bob the next of these after each verification, more often than the bound allows.
      val rotating = Vector.tabulate(rotations) { n =>
        val users = declared.users.map(user => if (user.id == "bob") user.copy(passwordHash = Some(ponygirls.auth.Password.hash(s"synthetic-rotating-password-$n".toCharArray))) else user)
        switchedOff.copy(users = users, declared = DeclaredDirectory(users, declared.directory.admins))
      }
      val published = new AtomicInteger
      paced.afterCheck.set { _ =>
        val n = published.getAndIncrement()
        if (n < rotations) (w.service.install(rotating(n)) *> IO(w.snapshot.set(rotating(n)))).unsafeRunSync()
      }
      val (response, body) = attempt(w, "192.0.2.1", BobLogin)
      assertEquals((response.status, code(body), retryAfter(response), setCookie(response).isEmpty),
        (Status.ServiceUnavailable, Some("unavailable"), Some(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString), true))
      assertEquals((paced.checked.size, published.get), (PasswordDerivations.Maximum, PasswordDerivations.Maximum))
      paced.afterCheck.set(_ => ())
      (w.service.install(switchedOff) *> IO(w.snapshot.set(switchedOff))).unsafeRunSync()
      assertEquals(attempt(w, "192.0.2.2", BobLogin)._1.status, Status.Ok)
    }
  }

  // ---- the gate of signed-in callers' derivations (owner decision Q280, B) ----
  //
  // A caller with a session derives between the units of work of its operation, as every caller does since Q266, and no
  // owner's lock orders those derivations any more. Each is made in the credential gate's bound for signed-in callers,
  // which brackets the derivation alone and shares no place with the bound of callers without a session. The cases hold
  // derivations back inside the hasher: a derivation that is held has its place of the gate, and no unit of work is open.

  /** A change of password by the session `owner`, whose proof of the current password is `current`. */
  private def changing(w: World, owner: Vector[(String, String)], current: String): IO[(Response[IO], Json)] =
    w.send(w.request(Method.POST, "/api/account/v1/profile/password", fields("currentPassword" -> text(current),
      "newPassword" -> text("synthetic changed plane password")), owner*))
  /** Passwords that are nobody's: a change that proves with one is `403 proof-rejected` after its one derivation. */
  private def wrongProofs(count: Int): Vector[String] = Vector.tabulate(count)(n => s"synthetic-wrong-proof-$n")
  private val ProofRejected = (Status.Forbidden, Some("proof-rejected"))
  private def refusal(reply: (Response[IO], Json)): (Status, Option[String]) = (reply._1.status, code(reply._2))
  /** What a request is answered that found a gate full, and what the plane answers a fault. */
  private val TurnedAway = (Status.ServiceUnavailable, Some("unavailable"), Some(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString))
  private def turnedAway(reply: (Response[IO], Json)): (Status, Option[String], Option[String]) = (reply._1.status, code(reply._2), retryAfter(reply._1))
  /** The gate with production's bound for callers without a session and this one for callers with one. */
  private def signedInBound(concurrency: Int, queueLength: Int): Resource[IO, CredentialGate] =
    CredentialGate.resource(CredentialGate.Concurrency, CredentialGate.QueueLength, concurrency, queueLength)
  private type Sent = cats.effect.FiberIO[(Response[IO], Json)]
  /** Where a request that was sent into the gate of signed-in callers has come to rest. */
  private enum Rest { case Answered(status: Int, code: Option[String]); case Deriving; case Turn; case Place }
  /** Completes when `request`, a request of `account`, has come to rest: it was answered; its derivation is being made
    * (`hold`, where the case holds it); it waits for its account's turn; or it waits for a place of the bound, beyond
    * the `places` requests that waited for one before it. Whichever comes: a state of the gate or the request's own
    * end, never a time. A case says where it expects the request, so a gate that puts it elsewhere fails the case
    * with that place instead of keeping the case waiting for a state that never comes. */
  private def rest(w: World, account: String, request: Sent, places: Int = 0, hold: Option[Paced#Hold] = None): IO[Rest] = {
    val gate = w.runtime.gate
    def waits: IO[Rest] = (gate.signedInShare(account), gate.signedInWaiting).tupled.flatMap {
      case _ if hold.exists(_.derived.getCount == 0L) => IO.pure(Rest.Deriving)
      case ((_, turns), _) if turns > 0 => IO.pure(Rest.Turn)
      case (_, waiting) if waiting > places => IO.pure(Rest.Place)
      case _ => IO.cede *> waits
    }
    IO.race(request.joinWithNever, waits).map(_.fold(reply => Rest.Answered(reply._1.status.code, code(reply._2)), identity))
  }
  private def rests(w: World, account: String, request: Sent, expected: Rest, places: Int = 0, hold: Option[Paced#Hold] = None): IO[Unit] =
    rest(w, account, request, places, hold).flatMap(found => IO.raiseUnless(found == expected)(new AssertionError(
      s"the request of $account was expected to come to rest in the gate of signed-in callers as $expected: it came to rest as $found")))
  /** The request's derivation, which `hold` holds, is being made: it waited for nothing. */
  private def derivesAtOnce(w: World, account: String, request: Sent, hold: Paced#Hold): IO[Unit] = rests(w, account, request, Rest.Deriving, hold = Some(hold))
  /** The request waits for a place of the bound, which then counts `occupancy` requests, `waiting` of them for a place. */
  private def gateAt(w: World, occupancy: Int, waiting: Int, account: String, request: Sent, hold: Option[Paced#Hold] = None): IO[Unit] =
    rests(w, account, request, Rest.Place, places = waiting - 1, hold) *> (w.runtime.gate.signedInOccupancy, w.runtime.gate.signedInWaiting).tupled.flatMap(found =>
      IO.raiseUnless(found == (occupancy, waiting))(new AssertionError(s"with the request of $account waiting for a place, the bound of signed-in callers " +
        s"counted $found (requests, of them waiting for a place), expected ${(occupancy, waiting)}")))
  /** The request waits for its account's turn, the account then having `requests` requests in the gate, `waiting` of them for the turn. */
  private def shareAt(w: World, account: String, requests: Int, waiting: Int, request: Sent, hold: Option[Paced#Hold] = None): IO[Unit] =
    rests(w, account, request, Rest.Turn, hold = hold) *> w.runtime.gate.signedInShare(account).flatMap(found =>
      IO.raiseUnless(found == (requests, waiting))(new AssertionError(s"with a request of $account waiting for its account's turn, the account's share " +
        s"was $found (requests, of them waiting for the turn), expected ${(requests, waiting)}")))
  private def signedUp(w: World, user: String): Vector[(String, String)] =
    json :+ session(cookieOf(signUp(w, user, requireTotp = false)).getOrElse(fail("session cookie expected"))) :+ actor(user)

  test("the derivations of signed-in callers have a bound of their own: while the proofs of two accounts' password changes are being made, a " +
      "third account's change is answered 503 with Retry-After, derives nothing and writes nothing, and so is every other operation of a signed-in " +
      "caller that derives") {
    val paced = new Paced
    // The service's hasher is PBKDF2 here: a declared administrator's proof is checked by it against a PBKDF2 hash.
    world(gate = signedInBound(2, 0), paced = Some(paced)) { w =>
      w.snapshot.set(selfService)
      val administrator = json :+ session(w.login("alice")) :+ actor("alice")
      val Vector(carol, dave, erin) = Vector("carol", "dave", "erin").map(signedUp(w, _))
      val proofs = wrongProofs(3)
      val holds = proofs.map(paced.hold(_, 1))
      def post(path: String, as: Vector[(String, String)], members: (String, Json)*): IO[(Response[IO], Json)] =
        w.send(w.request(Method.POST, s"/api/account/v1$path", fields(members*), as*))
      /** The other operations of a signed-in caller that derive, each with the proof that is right. */
      val others: Vector[(String, IO[(Response[IO], Json)])] = Vector(
        "the replacement of the second factor's secret" -> post("/profile/totp", carol, "currentPassword" -> text(ImperativePassword),
          "totpSecret" -> text(OtherTotpSecret), "totpCode" -> text(totpCode(OtherTotpSecret, 0))),
        "the administrator flag" -> post("/admin/users/dave/admin", administrator, "admin" -> Json.True, "currentPassword" -> text(Password)),
        "a reset" -> post("/admin/users/dave/reset", administrator, "currentPassword" -> text(Password)),
        "the indexing override" -> post("/admin/indexing", administrator, "userId" -> text("dave"), "override" -> text("disabled"), "currentPassword" -> text(Password)))
      /** The derivations made so far, the units of work entered and the imperative user rows written. */
      def counts: IO[(Int, Int, Long)] = IO((paced.checked.size + paced.hashed.size, w.store.transactions.get, w.rowWrites()))
      val (third, cost, refused, costOfOthers, held) = (for {
        running <- Vector(carol -> proofs(0), dave -> proofs(1)).traverse((owner, proof) => changing(w, owner, proof).start)
        _ <- derivesAtOnce(w, "carol", running(0), holds(0)) *> derivesAtOnce(w, "dave", running(1), holds(1))
        before <- counts
        racing <- changing(w, erin, proofs(2)).start
        // Exactly one of the two happens: the third change is answered, or its proof is derived beside the two that are held.
        third <- IO.race(racing.joinWithNever, IO.interruptible(holds(2).derived.await()))
        after <- counts
        refused <- others.traverse((_, request) => request)
        last <- counts
        _ <- IO(paced.releaseAll())
        held <- running.traverse(_.joinWithNever)
        _ <- racing.joinWithNever
      } yield (third, (after._1 - before._1, after._2 - before._2, after._3 - before._3), refused, (last._1 - after._1, last._3 - after._3), held)).unsafeRunSync()
      assert(third.isLeft, s"a third proof of a signed-in caller was derived while two were being made (${paced.peak.get} derivations at once): the " +
        "derivations of signed-in callers have no bound")
      assertEquals(third.left.toOption.map(turnedAway), Some(TurnedAway), "the change that found the gate full")
      // Its two units of work: the read of the presented session, and the unit that asked for the proof, which was rolled back.
      assertEquals(cost, (0, 2, 0L), "the derivations the turned-away change made, the units of work it entered and the imperative user rows it wrote")
      assertEquals(others.map(_._1).zip(refused.map(turnedAway)), others.map(_._1 -> TurnedAway), "the other operations that found the gate full")
      assertEquals(costOfOthers, (0, 0L), "the derivations those operations made and the imperative user rows they wrote")
      assertEquals((held.map(refusal), paced.peak.get), (Vector.fill(2)(ProofRejected), 2), "the two changes that had the gate's places, and the most derivations made at once")
      // Their deciding units refused and the places are free: an operation that was turned away is served when it is sent again.
      val gate = w.runtime.gate
      assertEquals(((gate.signedInOccupancy, gate.signedInAccounts).tupled.unsafeRunSync(), others.last._2.unsafeRunSync()._1.status), ((0, 0), Status.Ok),
        "the gate's places taken and the accounts with an entry once the two changes were decided, and the indexing override sent again")
    }
  }
  test("with its places taken, the gate of signed-in callers lets as many accounts' derivations wait as its queue holds and serves them in the order " +
      "they came; no unit of work is open while they wait, and the one beyond the queue is answered 503 with Retry-After") {
    val paced = new Paced
    world(gate = signedInBound(1, 2), paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val owners = Vector("carol", "dave", "erin", "frank").map(signedUp(w, _))
      val proofs = wrongProofs(4)
      val holds = proofs.take(3).map(paced.hold(_, 1))
      val (waited, beyond, next, replies) = (for {
        first <- changing(w, owners(0), proofs(0)).start
        _ <- derivesAtOnce(w, "carol", first, holds(0))
        second <- changing(w, owners(1), proofs(1)).start
        _ <- gateAt(w, occupancy = 2, waiting = 1, "dave", second, Some(holds(1)))
        third <- changing(w, owners(2), proofs(2)).start
        _ <- gateAt(w, occupancy = 3, waiting = 2, "erin", third, Some(holds(2)))
        // One derives and two wait: the derivations being made, and the units of work open, at this moment.
        waited <- IO((paced.inside.get, w.store.open.get))
        beyond <- changing(w, owners(3), proofs(3))
        _ <- IO(holds(0).release.countDown())
        // The place the first gave back goes to the one that has waited longest.
        next <- IO.race(IO.interruptible(holds(1).derived.await()), IO.interruptible(holds(2).derived.await()))
        _ <- IO(paced.releaseAll())
        replies <- Vector(first, second, third).traverse(_.joinWithNever)
      } yield (waited, beyond, next, replies)).unsafeRunSync()
      assertEquals(waited, (1, 0), "the derivations being made while two waited, and the units of work open then")
      assertEquals(turnedAway(beyond), TurnedAway, "the change beyond the queue")
      assertEquals(next, Left(()), "the change that came third was given the freed place before the one that came second")
      assertEquals((replies.map(refusal), paced.peak.get, w.runtime.gate.signedInOccupancy.unsafeRunSync()), (Vector.fill(3)(ProofRejected), 1, 0),
        "the three changes that were admitted, the most derivations made at once, and the gate's places taken afterwards")
    }
  }
  test("the two gates take no place of each other: with the gate of callers without a session full, a signed-in caller's proof is derived and " +
      "answered, and with the gate of signed-in callers full, a sign-in is") {
    val paced = new Paced
    world(gate = CredentialGate.resource(1, 0, 1, 0), paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val carol = signedUp(w, "carol")
      val proofs = wrongProofs(3)
      val signingIn = paced.hold("synthetic-wrong-password", 1)
      val (secondSignIn, proof, heldSignIn) = (for {
        signing <- sending(w, "203.0.113.1", "carol", "synthetic-wrong-password").start
        _ <- IO.interruptible(signingIn.derived.await())
        // The sign-in whose derivation is held has the one place of its gate: the control, a second sign-in, is turned away.
        secondSignIn <- sending(w, "203.0.113.2", "carol", ImperativePassword)
        proof <- changing(w, carol, proofs(0))
        _ <- IO(signingIn.release.countDown())
        heldSignIn <- signing.joinWithNever
      } yield (secondSignIn, proof, heldSignIn)).unsafeRunSync()
      assertEquals((turnedAway(secondSignIn), refusal(proof), answered(heldSignIn)), (TurnedAway, ProofRejected, Refused),
        "with the gate of callers without a session full: a second sign-in, a signed-in caller's change sent then, and the sign-in that held the place")
      val proving = paced.hold(proofs(1), 1)
      val (secondProof, signIn, heldProof) = (for {
        change <- changing(w, carol, proofs(1)).start
        _ <- IO.interruptible(proving.derived.await())
        // The change whose proof is held has the one place of the gate of signed-in callers: the control, a second change, is turned away.
        secondProof <- changing(w, carol, proofs(2))
        signIn <- sending(w, "203.0.113.3", "carol", ImperativePassword)
        _ <- IO(proving.release.countDown())
        heldProof <- change.joinWithNever
      } yield (secondProof, signIn, heldProof)).unsafeRunSync()
      assertEquals((turnedAway(secondProof), signIn._1.status, refusal(heldProof)), (TurnedAway, Status.Ok, ProofRejected),
        "with the gate of signed-in callers full: a second change, a sign-in sent then, and the change that held the place")
    }
  }
  test("the gate of signed-in callers gives a place and a share back on every path and holds them for the derivation alone: after a derivation that " +
      "throws, after a request cancelled while it waited and one cancelled while it derived, and while the unit of work that decides is held back " +
      "by the store") {
    val paced = new Paced
    world(gate = signedInBound(1, 1), paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val (carol, dave) = (signedUp(w, "carol"), signedUp(w, "dave"))
      val proofs = wrongProofs(5)
      /** The requests the bound counts, and the accounts that have an entry of a share. */
      val taken = (w.runtime.gate.signedInOccupancy, w.runtime.gate.signedInAccounts).tupled
      // A derivation that throws: the request is answered as a fault of the service is, and its place and its share are free.
      paced.failing.set(Some(proofs(0)))
      val thrown = changing(w, carol, proofs(0)).unsafeRunSync()
      assertEquals((turnedAway(thrown), taken.unsafeRunSync()), (TurnedAway, (0, 0)), "a change whose derivation threw, and what the gate holds after it")
      // A request cancelled while it waits leaves the queue at once; one cancelled while its derivation is being made
      // has its place and its share until that derivation ended, and no longer.
      val hold = paced.hold(proofs(1), 1)
      val cancelled = (for {
        deriving <- changing(w, carol, proofs(1)).start
        _ <- derivesAtOnce(w, "carol", deriving, hold)
        waiting <- changing(w, dave, proofs(2)).start
        _ <- gateAt(w, occupancy = 2, waiting = 1, "dave", waiting)
        _ <- waiting.cancel
        afterWaiting <- taken
        cancelling <- deriving.cancel.start
        whileDeriving <- taken
        _ <- IO(hold.release.countDown())
        _ <- cancelling.joinWithNever
        afterDeriving <- taken
      } yield (afterWaiting, whileDeriving, afterDeriving)).unsafeRunSync()
      assertEquals(cancelled, ((1, 1), (1, 1), (0, 0)), "what the gate holds after the waiting request was cancelled, while the cancelled derivation was " +
        "still being made, and once it ended")
      // A unit of work that the store holds back has neither place nor share: while the unit that decides one proof
      // waits to begin, another proof of the same account is derived and decided. The change's units: the read of the
      // presented session, the unit that asks for the proof, the unit that decides.
      val (entered, release) = (Deferred.unsafe[IO, Unit], Deferred.unsafe[IO, Unit])
      w.store.pauses.put(w.store.transactions.get + 3, entered.complete(()) *> release.get)
      val (whileHeldBack, other, decided) = (for {
        deciding <- changing(w, carol, proofs(3)).start
        _ <- entered.get
        whileHeldBack <- taken
        other <- changing(w, carol, proofs(4))
        _ <- release.complete(())
        decided <- deciding.joinWithNever
      } yield (whileHeldBack, other, decided)).unsafeRunSync()
      assertEquals((whileHeldBack, refusal(other), refusal(decided), taken.unsafeRunSync()), ((0, 0), ProofRejected, ProofRejected, (0, 0)),
        "what the gate holds while a deciding unit was held back, the change of the same account derived and decided meanwhile, the one that was " +
        "held back, and what the gate holds at the end")
    }
  }
  test("one account that keeps sending password changes has one derivation and one waiting request in the gate of signed-in callers, and its " +
      "further requests are answered 503 at once: another account's change is derived and answered meanwhile") {
    val paced = new Paced
    world(paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val (carol, dave) = (signedUp(w, "carol"), signedUp(w, "dave"))
      // As many requests of carol's as the bound has places and waiters: before the share they were the whole of it.
      val flood = CredentialGate.SignedInConcurrency + CredentialGate.SignedInQueueLength
      val proofs = wrongProofs(3)
      val (held, others) = (paced.hold(proofs(0), 1), paced.hold(proofs(1), flood - 1))
      val answered = new AtomicInteger
      def sent(proof: String): IO[(Response[IO], Json)] = changing(w, carol, proof).flatTap(_ => IO(answered.incrementAndGet()).void)
      /** Every request of carol's is in the gate, running or waiting, or was answered. */
      def settled: IO[Unit] = w.runtime.gate.signedInOccupancy.flatMap(inGate => if (inGate + answered.get == flood) IO.unit else IO.cede *> settled)
      val (other, replies) = (for {
        first <- sent(proofs(0)).start
        _ <- derivesAtOnce(w, "carol", first, held)
        rest <- Vector.fill(flood - 1)(sent(proofs(1)).start).sequence
        // The wait counts the answers itself: a request that is answered instead of entering the gate ends it too.
        _ <- settled
        other <- changing(w, dave, proofs(2))
        _ <- IO(paced.releaseAll())
        replies <- (first +: rest).traverse(_.joinWithNever)
      } yield (other, replies)).unsafeRunSync()
      assertEquals(refusal(other), ProofRejected, "another account's password change, sent while one account's requests had the gate of signed-in callers: " +
        "it was turned away, the places and the queue being that account's")
      assertEquals(replies.map(refusal).groupMapReduce(identity)(_ => 1)(_ + _),
        Map[(Status, Option[String]), Int](ProofRejected -> 2, (Status.ServiceUnavailable, Some("unavailable")) -> (flood - 2)),
        "the answers to carol's requests: one derived, one waited for it and derived after it, the others were turned away")
      assertEquals(paced.peak.get, 2, "the most derivations made at once: carol's one and dave's")
    }
  }
  test("one account's second derivation waits for its first, although the gate of signed-in callers has a place free, and its third request is " +
      "answered 503 at once and takes no place; a password change, which derives twice, takes and gives back its share for each") {
    val paced = new Paced
    world(paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val carol = signedUp(w, "carol")
      val proofs = wrongProofs(3)
      val holds = proofs.take(2).map(paced.hold(_, 1))
      val gate = w.runtime.gate
      val (waited, third, cost, replies) = (for {
        first <- changing(w, carol, proofs(0)).start
        _ <- derivesAtOnce(w, "carol", first, holds(0))
        second <- changing(w, carol, proofs(1)).start
        _ <- shareAt(w, "carol", requests = 2, waiting = 1, second, Some(holds(1)))
        // The second is counted among the bound's and waits for no place of it: for its account's turn.
        waited <- (IO(paced.inside.get), gate.signedInOccupancy, gate.signedInWaiting).tupled
        before <- IO((paced.checked.size, w.store.transactions.get))
        third <- changing(w, carol, proofs(2))
        cost <- (IO(paced.checked.size - before._1), IO(w.store.transactions.get - before._2), gate.signedInOccupancy).tupled
        _ <- IO(holds(0).release.countDown())
        _ <- IO.interruptible(holds(1).derived.await())
        _ <- IO(paced.releaseAll())
        replies <- Vector(first, second).traverse(_.joinWithNever)
      } yield (waited, third, cost, replies)).unsafeRunSync()
      assertEquals(waited, (1, 2, 0), "while carol's second request waited: the derivations being made, the requests the bound counted, and those waiting for a place")
      assertEquals((turnedAway(third), cost), (TurnedAway, (0, 2, 2)), "carol's third request, and what it cost: derivations, units of work entered (the read of " +
        "the session, the unit that asked), and the requests the bound counted after it")
      assertEquals((replies.map(refusal), paced.peak.get, gate.signedInAccounts.unsafeRunSync()), (Vector.fill(2)(ProofRejected), 1, 0),
        "the two requests that were admitted, the most derivations made at once, and the accounts with an entry afterwards")
      // The proof and the hash of a change with the right password: the share is taken for each and kept across neither.
      val made = paced.checked.size + paced.hashed.size
      val changed = changing(w, carol, ImperativePassword).unsafeRunSync()
      assertEquals((changed._1.status, paced.checked.size + paced.hashed.size - made, gate.signedInAccounts.unsafeRunSync()), (Status.Ok, 2, 0),
        "a change with the right password, its derivations, and the accounts with an entry after it")
    }
  }
  test("two sessions of one account are one share of the gate of signed-in callers: with a proof held through the first, a change through the " +
      "second waits for the account's turn while a place of the bound is free, and a third through either session is answered 503 at no derivation") {
    val paced = new Paced
    world(paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val first = signedUp(w, "carol")
      // Carol signs in a second time without presenting her cookie: another session, another credential, the same account.
      val second = json :+ session(cookieOf(signingIn(w, "192.0.2.77", "carol", ImperativePassword)._1).getOrElse(fail("session cookie expected"))) :+ actor("carol")
      val proofs = wrongProofs(4)
      val holds = proofs.take(2).map(paced.hold(_, 1))
      val gate = w.runtime.gate
      val (counted, thirds, derived, replies) = (for {
        held <- changing(w, first, proofs(0)).start
        _ <- derivesAtOnce(w, "carol", held, holds(0))
        waiting <- changing(w, second, proofs(1)).start
        _ <- shareAt(w, "carol", requests = 2, waiting = 1, waiting, Some(holds(1)))
        // One derivation is being made, the bound counts both requests, and none waits for a place: one is free.
        counted <- (IO(paced.inside.get), gate.signedInOccupancy, gate.signedInWaiting).tupled
        before <- IO(paced.checked.size)
        thirds <- Vector(first -> proofs(2), second -> proofs(3)).traverse((owner, proof) => changing(w, owner, proof))
        derived <- IO(paced.checked.size - before)
        _ <- IO(paced.releaseAll())
        replies <- Vector(held, waiting).traverse(_.joinWithNever)
      } yield (counted, thirds, derived, replies)).unsafeRunSync()
      assertEquals(counted, (1, 2, 0), "while the change through the second session waited: the derivations being made, the requests the bound counted, " +
        "and those waiting for a place")
      assertEquals((thirds.map(turnedAway), derived), (Vector(TurnedAway, TurnedAway), 0), "a third change through each session, and the derivations they made")
      assertEquals((replies.map(refusal), paced.peak.get, gate.signedInAccounts.unsafeRunSync()), (Vector.fill(2)(ProofRejected), 1, 0),
        "the two changes that were admitted, the most derivations made at once, and the accounts with an entry afterwards")
    }
  }
  test("with one account holding its place and its waiter, the other accounts fill the bound of signed-in callers as before and are served in the " +
      "order they came; the account's second derivation is made when its first has ended and its turn in that order has come") {
    val paced = new Paced
    world(gate = signedInBound(1, 3), paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val names = Vector("carol", "dave", "erin", "frank")
      val owners = names.map(signedUp(w, _))
      val hashes = paced.hashed.asScala.toVector.takeRight(names.size).zip(names).toMap
      val proofs = wrongProofs(5)
      val hold = paced.hold(proofs(0), 1)
      val checked = paced.checked.size
      val (beyond, replies) = (for {
        first <- changing(w, owners(0), proofs(0)).start
        _ <- derivesAtOnce(w, "carol", first, hold)
        second <- changing(w, owners(0), proofs(1)).start
        _ <- shareAt(w, "carol", requests = 2, waiting = 1, second)
        dave <- changing(w, owners(1), proofs(2)).start
        _ <- gateAt(w, occupancy = 3, waiting = 1, "dave", dave)
        erin <- changing(w, owners(2), proofs(3)).start
        _ <- gateAt(w, occupancy = 4, waiting = 2, "erin", erin)
        beyond <- changing(w, owners(3), proofs(4))
        _ <- IO(paced.releaseAll())
        replies <- Vector(first, second, dave, erin).traverse(_.joinWithNever)
      } yield (beyond, replies)).unsafeRunSync()
      assertEquals(turnedAway(beyond), TurnedAway, "the request of a fourth account, beyond the bound's place and three waiters")
      assertEquals((paced.checked.asScala.toVector.drop(checked).map(hashes), replies.map(refusal)),
        (Vector("carol", "dave", "erin", "carol"), Vector.fill(4)(ProofRejected)), "whose proof was derived, in order, and the four answers")
    }
  }
  test("an administrator's operation on another account takes, in the gate of signed-in callers, the administrator's share, the caller who derives: " +
      "her second waits for her first and her third is answered 503, while the account they are about derives for its own change") {
    val paced = new Paced
    world(paced = Some(paced)) { w =>
      w.snapshot.set(selfService)
      val administrator = json :+ session(w.login("alice")) :+ actor("alice")
      val dave = signedUp(w, "dave")
      Vector("erin", "frank").foreach(name => assertEquals(signUp(w, name, requireTotp = false).status, Status.Ok))
      def post(path: String, members: (String, Json)*): IO[(Response[IO], Json)] = w.send(w.request(Method.POST, s"/api/account/v1$path", fields(members*), administrator*))
      // The next check of the administrator's password is her proof for the reset.
      val hold = paced.hold(Password, 1)
      val (target, share, third, replies) = (for {
        reset <- post("/admin/users/dave/reset", "currentPassword" -> text(Password)).start
        _ <- derivesAtOnce(w, "alice", reset, hold)
        own <- changing(w, dave, wrongProofs(1).head).start
        target <- rest(w, "dave", own)
        flag <- post("/admin/users/erin/admin", "admin" -> Json.True, "currentPassword" -> text(Password)).start
        _ <- shareAt(w, "alice", requests = 2, waiting = 1, flag)
        share <- w.runtime.gate.signedInShare("dave")
        third <- post("/admin/indexing", "userId" -> text("frank"), "override" -> text("disabled"), "currentPassword" -> text(Password))
        _ <- IO(paced.releaseAll())
        replies <- Vector(reset, flag).traverse(_.joinWithNever)
        _ <- own.joinWithNever
      } yield (target, share, third, replies)).unsafeRunSync()
      assertEquals((target, share), (Rest.Answered(Status.Forbidden.code, Some("proof-rejected")), (0, 0)), "dave's own change while the administrator's proof for his reset was being made, and dave's share then")
      assertEquals((turnedAway(third), replies.map(_._1.status)), (TurnedAway, Vector(Status.Ok, Status.Ok)), "the administrator's third operation, and her first two")
    }
  }

  // ---- what a sign-in costs when a lock starts or ends between its two units of work ----
  //
  // A sign-in's one derivation is made between its two units of work, and the rules choose its material from the locks
  // the first unit finds. A lock that starts or ends before the second unit must not show in what the attempt costs: a
  // second derivation would tell a client what every reply hides (that the password was right, that the name has an
  // account). Each case below states three counts of a scenario and of its control: the derivations (the hashes
  // `Paced` saw checked), the units of work the observed store entered, and the leg's count of the writes of imperative
  // user rows. Their subject is the number of derivations, not what one costs, and a case makes up to thirty-five: the
  // imperative accounts of these worlds are hashed by the test hasher.

  private val AccountHash = "the account's hash"
  private val DummyHash = "the dummy hash"
  /** What attempts cost: the hashes their derivations were made against, in order and named (never an encoded digest),
    * the units of work they entered and the writes of imperative user rows they made. */
  private final case class Cost(derivations: Vector[String], units: Int, rowWrites: Long)
  /** `attempts`, and what they cost; `account` is the stored hash of the account they name. */
  private def costOf[A](w: World, paced: Paced, account: String)(attempts: => A): (A, Cost) = {
    val (checked, units, written) = (paced.checked.size, w.store.transactions.get, w.rowWrites())
    val result = attempts
    val derivations = paced.checked.asScala.toVector.drop(checked).map { hash =>
      if (hash == ponygirls.auth.Password.dummyHash) DummyHash else if (hash == account) AccountHash else "another hash"
    }
    (result, Cost(derivations, w.store.transactions.get - units, w.rowWrites() - written))
  }
  /** What a reply shows its client: the status, every header and the body. */
  private def shown(reply: (Response[IO], Json)): (Status, Vector[(String, String)], Json) =
    (reply._1.status, reply._1.headers.headers.map(header => header.name.toString -> header.value).sortBy(_._1).toVector, reply._2)
  /** The clients of one case, each used for one attempt, so that no attempt meets another's sign-in window. */
  private def strangers: Iterator[String] = Iterator.from(1).map(n => s"198.51.100.$n")
  /** The locks that started so far, in order: the account and the counter. */
  private def locksStarted(w: World): Vector[(Option[String], Option[String])] =
    w.events.asScala.toVector.filter(_.kind == AccountEventKind.Locked).map(event => (event.target, event.outcome))
  /** Two sign-ins with one body at once, each from a client of its own, both verified before either is decided: each
    * derivation is made and held back, with no unit of work open, until both were made; then both go on to their
    * deciding units, which the store runs one after the other. The two replies. */
  private def verifiedTogether(w: World, paced: Paced, clients: Iterator[String], name: String, password: String,
      totp: Option[String]): Vector[(Response[IO], Json)] = {
    val hold = paced.hold(password, 2)
    (for {
      running <- Vector(clients.next(), clients.next()).traverse(client => sending(w, client, name, password, totp).start)
      _ <- IO.blocking(hold.derived.await())
      _ <- IO(hold.release.countDown())
      replies <- running.traverse(_.joinWithNever)
    } yield replies).unsafeRunSync()
  }
  /** One sign-in from a client of its own, verified, then `between`, then decided: its derivation is held back after it
    * was made, with no unit of work open, while `between` runs. */
  private def decidedAfter(w: World, paced: Paced, clients: Iterator[String], name: String, password: String, totp: Option[String])(
      between: IO[Unit]): (Response[IO], Json) = {
    val hold = paced.hold(password, 1)
    (for {
      signing <- sending(w, clients.next(), name, password, totp).start
      _ <- IO.blocking(hold.derived.await())
      _ <- between
      _ <- IO(hold.release.countDown())
      signed <- signing.joinWithNever
    } yield signed).unsafeRunSync()
  }

  test("during a password lock with four failures on the code counter, of a fifth and a sixth attempt with the right password and a wrong code that " +
      "were verified together, the one decided second finds the code counter locked and makes no second derivation: the pair costs what a pair " +
      "with a wrong password costs on another account, two derivations against the account's hash, four units of work and two writes of the " +
      "row, and every reply is the unknown name's") {
    val paced = new Paced
    world(paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val clients = strangers
      /** An account whose password lock holds, with four failures on its code counter: its stored hash. */
      def lockedWithFourCodeFailures(name: String): String = {
        assertEquals(signUp(w, name, requireTotp = false).status, Status.Ok)
        val stored = paced.hashed.asScala.toVector.last
        (1 to LockSchedule.Password.threshold).foreach(n => assertEquals(answered(signingIn(w, clients.next(), name, "synthetic-wrong-password")), Refused, s"$name, password failure $n"))
        (1 until LockSchedule.Totp.threshold).foreach(n => assertEquals(answered(signingIn(w, clients.next(), name, ImperativePassword, Some(wrongCode))), Refused, s"$name, code failure $n"))
        stored
      }
      val (carol, dave) = (lockedWithFourCodeFailures("carol"), lockedWithFourCodeFailures("dave"))
      val (right, rightCost) = costOf(w, paced, carol)(verifiedTogether(w, paced, clients, "carol", ImperativePassword, Some(wrongCode)))
      val (wrong, wrongCost) = costOf(w, paced, dave)(verifiedTogether(w, paced, clients, "dave", "synthetic-wrong-password", Some(wrongCode)))
      val pair = Cost(Vector(AccountHash, AccountHash), units = 4, rowWrites = 2)
      assertEquals(wrongCost, pair, "the control: two attempts with a wrong password and a wrong code")
      assertEquals(rightCost, pair, "two attempts with the right password and a wrong code, around the fifth failure on the code counter")
      val unknown = shown(signingIn(w, clients.next(), "nobody", ImperativePassword, Some(wrongCode)))
      assertEquals((right ++ wrong).map(shown), Vector.fill(4)(unknown), "a reply differs from the unknown name's")
      // The pair with the right password was the one around the fifth failure: one of the two started the code counter's
      // lock, and the other was not counted. The pair with a wrong password counted nothing.
      assertEquals(locksStarted(w), Vector((Some("carol"), Some("password")), (Some("dave"), Some("password")), (Some("carol"), Some("totp"))))
    }
  }
  test("of two wrong passwords verified together for an account one failure short of its password lock, the one decided second finds the lock the " +
      "first started and makes no second derivation: the pair costs two derivations and four units of work, as the same pair for a name nobody " +
      "has; the tenth failure is the one write of the row") {
    val paced = new Paced
    world(paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val clients = strangers
      assertEquals(signUp(w, "carol", requireTotp = false).status, Status.Ok)
      val stored = paced.hashed.asScala.toVector.last
      (1 until LockSchedule.Password.threshold).foreach(n => assertEquals(answered(signingIn(w, clients.next(), "carol", "synthetic-wrong-password")), Refused, s"failure $n"))
      val (known, knownCost) = costOf(w, paced, stored)(verifiedTogether(w, paced, clients, "carol", "synthetic-wrong-guess", None))
      val (unknown, unknownCost) = costOf(w, paced, stored)(verifiedTogether(w, paced, clients, "nobody", "synthetic-wrong-guess", None))
      assertEquals(unknownCost, Cost(Vector(DummyHash, DummyHash), units = 4, rowWrites = 0), "the control: the pair for a name nobody has")
      assertEquals(knownCost, Cost(Vector(AccountHash, AccountHash), units = 4, rowWrites = 1), "the pair around the tenth failure of the account")
      assertEquals(known.map(shown), unknown.map(shown), "a reply differs from the unknown name's")
      // One of the two was the tenth failure and started the lock; the other found it and was not counted.
      assertEquals(locksStarted(w), Vector((Some("carol"), Some("password"))))
    }
  }
  test("a sign-in without a code that was verified while the password lock held and is decided after the lock ended is refused at the cost it " +
      "would have had in the lock, one derivation, two units of work and no write, and counts nothing: the right password then signs in") {
    val (paced, clock) = (new Paced, new MovedClock)
    world(paced = Some(paced), clock = clock, service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val clients = strangers
      assertEquals(signUp(w, "carol", requireTotp = false).status, Status.Ok)
      val stored = paced.hashed.asScala.toVector.last
      (1 to LockSchedule.Password.threshold).foreach(n => assertEquals(answered(signingIn(w, clients.next(), "carol", "synthetic-wrong-password")), Refused, s"failure $n"))
      /** The right password without a code, verified now, in the lock, and decided after `between`. */
      def attempted(between: IO[Unit]): ((Response[IO], Json), Cost) = costOf(w, paced, stored)(decidedAfter(w, paced, clients, "carol", ImperativePassword, None)(between))
      // The lock lasts its schedule's base from the tenth failure. The control is decided a second before that instant,
      // the attempt after it at that instant: the lock has ended then, and not before.
      val (inLock, inLockCost) = attempted(IO(clock.advance(LockSchedule.Password.base.minusSeconds(1))))
      val (afterLock, afterLockCost) = attempted(IO(clock.advance(Duration.ofSeconds(1))))
      val locked = Cost(Vector(DummyHash), units = 2, rowWrites = 0)
      assertEquals((answered(inLock), inLockCost), (Refused, locked), "the control: verified in the lock and decided a second before it ends")
      assertEquals((answered(afterLock), afterLockCost), (Refused, locked), "verified a second before the lock ends, decided when it has ended")
      assertEquals(shown(afterLock), shown(inLock), "the reply differs from the one given in the lock")
      // The lock had ended, and the refused attempt was not counted as a failure, which would have started it again: the
      // right password, verified and decided now, signs in.
      assertEquals(locksStarted(w), Vector((Some("carol"), Some("password"))))
      assertEquals(signingIn(w, clients.next(), "carol", ImperativePassword)._1.status, Status.Ok)
    }
  }
  test("a sign-in with a code that was verified while the password lock and the code counter's lock held and is decided after the code counter's " +
      "lock ended, the password lock still holding, is refused at the cost it would have had under both, one derivation, two units of work and " +
      "one write of the row, and neither counts nor spends the code's step: the same password and code then sign in") {
    val (paced, clock) = (new Paced, new MovedClock)
    world(paced = Some(paced), clock = clock, service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val clients = strangers
      assertEquals(signUp(w, "carol", requireTotp = true).status, Status.Ok)
      val stored = paced.hashed.asScala.toVector.last
      // The code counter's lock first: five right passwords, each with a wrong code.
      (1 to LockSchedule.Totp.threshold).foreach(n => assertEquals(answered(signingIn(w, clients.next(), "carol", ImperativePassword, Some(wrongCode))), Refused, s"code failure $n"))
      // Half a minute before it ends, the password lock, which lasts a minute: it outlasts the code counter's by half a minute.
      clock.advance(LockSchedule.Totp.base.minusSeconds(30))
      (1 to LockSchedule.Password.threshold).foreach(n => assertEquals(answered(signingIn(w, clients.next(), "carol", "synthetic-wrong-password")), Refused, s"password failure $n"))
      // The code of the step after this instant's: accepted from now on, and the current one when the code counter's lock ends.
      val code = Totp.code(Totp.decodeSecret(PlaneTotpSecret).getOrElse(fail("secret")), Totp.stepAt(clock.instant()) + 1)
      /** The right password with that code, verified now, under both locks, and decided after `between`. */
      def attempted(between: IO[Unit]): ((Response[IO], Json), Cost) = costOf(w, paced, stored)(decidedAfter(w, paced, clients, "carol", ImperativePassword, Some(code))(between))
      // The control is decided a second before the code counter's lock ends, the attempt after it at the instant it ends:
      // that lock has ended then, and not before; the password lock holds for half a minute more.
      val (underBoth, underBothCost) = attempted(IO(clock.advance(Duration.ofSeconds(29))))
      val (afterCodeLock, afterCodeLockCost) = attempted(IO(clock.advance(Duration.ofSeconds(1))))
      val locked = Cost(Vector(DummyHash), units = 2, rowWrites = 1)
      assertEquals((answered(underBoth), underBothCost), (Refused, locked), "the control: verified under both locks and decided a second before the code counter's ends")
      assertEquals((answered(afterCodeLock), afterCodeLockCost), (Refused, locked), "verified a second before the code counter's lock ends, decided when it has ended")
      assertEquals(shown(afterCodeLock), shown(underBoth), "the reply differs from the one given under both locks")
      // The code counter's lock had ended and the password lock holds. The refused attempt counted no failure on the code
      // counter, which would have started its lock again, and spent no step: the same password and code sign in now.
      assertEquals(locksStarted(w), Vector((Some("carol"), Some("totp")), (Some("carol"), Some("password"))))
      assertEquals(signingIn(w, clients.next(), "carol", ImperativePassword, Some(code))._1.status, Status.Ok)
    }
  }
  // The declared sign-in has no lock, and the same rule: its login selects a user or nobody, and a reload between its
  // two units may change which. With imperative accounts off, where the declared sign-in runs both units.
  test("a declared sign-in whose login a reload stopped selecting after its verification is unauthorized at the cost it would have had for a login " +
      "that selects nobody, one derivation and two units of work, and so is one whose login a reload came to select after its verification " +
      "against the dummy hash") {
    val paced = new Paced
    world(paced = Some(paced)) { w =>
      val clients = strangers
      val bobHash = declared.users.find(_.id == "bob").flatMap(_.passwordHash).getOrElse(fail("no hash"))
      val withoutBob = {
        val users = declared.users.filterNot(_.id == "bob")
        switchedOff.copy(users = users, declared = DeclaredDirectory(users, declared.directory.admins))
      }
      /** A sign-in with the declared users' password, verified, then the reload to `next` installed and published (none
        * when `next` is empty), then decided: its reply and its cost, the reload's own units of work left out. */
      def attempted(name: String, next: Option[PlaneSnapshot]): ((Response[IO], Json), Cost) = {
        val reloading = new AtomicInteger
        val reload = next.fold(IO.unit) { snapshot =>
          for {
            before <- IO(w.store.transactions.get)
            _ <- w.service.install(snapshot) *> IO(w.snapshot.set(snapshot))
            _ <- IO(reloading.set(w.store.transactions.get - before))
          } yield ()
        }
        val (reply, cost) = costOf(w, paced, bobHash)(decidedAfter(w, paced, clients, name, Password, None)(reload))
        (reply, cost.copy(units = cost.units - reloading.get))
      }
      val (nobody, nobodyCost) = attempted("nobody", None)
      val (gone, goneCost) = attempted("bob", Some(withoutBob))
      val (come, comeCost) = attempted("bob", Some(switchedOff))
      assertEquals((answered(nobody), nobodyCost), (Refused, Cost(Vector(DummyHash), units = 2, rowWrites = 0)), "the control: a login that selects nobody")
      assertEquals((answered(gone), goneCost), (Refused, Cost(Vector(AccountHash), units = 2, rowWrites = 0)),
        "verified against the user's hash, decided when the login selects nobody")
      assertEquals((answered(come), comeCost), (Refused, Cost(Vector(DummyHash), units = 2, rowWrites = 0)),
        "verified against the dummy hash, decided when the login selects the user")
      assertEquals(Vector(gone, come).map(shown), Vector.fill(2)(shown(nobody)), "a reply differs from the one of a login that selects nobody")
      // The reload that brought Bob back took effect: verified and decided now, his password signs in.
      assertEquals(signingIn(w, clients.next(), "bob", Password)._1.status, Status.Ok)
    }
  }

  // ---- what a sign-in costs when its password ceases to be a refused bearer secret between its two units of work ----
  //
  // Where the service refuses bearer secrets as passwords, a sign-in's derivation is made under the refusal its first
  // unit finds: the secret of a live token is checked as a random secret in its place. Whoever holds a token can send
  // its secret as the password of a sign-in for any name and revoke the token before the attempt's second unit, which
  // then finds a password that is refused no longer. Where that unit would judge the result, a second derivation would
  // tell the token's holder what the reply hides: during a password lock, whether the code counter is locked; whether
  // a name has an account that stands outside its lock; whether a declared login selects a user. Each case below
  // states the cost of such an attempt where the result would be judged and of its control, where it is discarded.

  /** A sign-in for `name` whose password is the secret of a token that Alice issues for it with her session's headers
    * `holder`, in a world that refuses bearer secrets as passwords. It is verified while the token is live, so as a
    * refused password (its derivation is held back as the next check: the hasher is given a random secret, not the
    * token's), and decided after Alice revoked the token. Its reply and its cost, the revocation's own units of work
    * left out; `account` is the stored hash of the account or the user that the sign-in names. */
  private def acrossRevocation(w: World, paced: Paced, clients: Iterator[String], holder: Vector[(String, String)], account: String, name: String,
      totp: Option[String]): ((Response[IO], Json), Cost) = {
    val (issued, token) = w.run(Method.POST, "/api/account/v1/tokens", Some("""{"name":"client","scopes":["api"]}"""), holder*)
    assertEquals(issued.status, Status.Ok)
    val (secret, id) = (token.hcursor.get[String]("secret").fold(throw _, identity), token.hcursor.downField("token").get[String]("id").fold(throw _, identity))
    val hold = paced.holdNext()
    val revoked = new AtomicReference(Option.empty[(Status, Int)])
    val revocation = for {
      before <- IO(w.store.transactions.get)
      reply <- w.send(w.request(Method.POST, s"/api/account/v1/tokens/$id/revoke", Some("{}"), holder*))
      _ <- IO(revoked.set(Some((reply._1.status, w.store.transactions.get - before))))
    } yield ()
    val (reply, cost) = costOf(w, paced, account) {
      (for {
        signing <- sending(w, clients.next(), name, secret, totp).start
        _ <- IO.blocking(hold.derived.await())
        _ <- revocation
        _ <- IO(hold.release.countDown())
        signed <- signing.joinWithNever
      } yield signed).unsafeRunSync()
    }
    val (status, units) = revoked.get.getOrElse(fail("the token was not revoked"))
    assertEquals(status, Status.Ok, "the revocation of the token")
    assert(hold.presented.get.exists(_ != secret), "the hasher was given the token's secret: the sign-in was not verified as a refused password")
    (reply, cost.copy(units = cost.units - units))
  }

  test("during a password lock, a sign-in with a code whose password was the secret of a live token when it was verified, and so refused, and whose " +
      "token was revoked before it was decided costs one derivation, two units of work and one write of the row where the code counter is free, as " +
      "where it is locked: it is refused without a second derivation, counts nothing and spends no step") {
    val paced = new Paced
    world(refusingBearers, paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val clients = strangers
      val holder = json :+ session(w.login("alice")) :+ actor("alice")
      /** An account whose password lock holds, with `failures` on its code counter: its stored hash. */
      def locked(name: String, failures: Int): String = {
        assertEquals(signUp(w, name, requireTotp = false).status, Status.Ok)
        val stored = paced.hashed.asScala.toVector.last
        (1 to LockSchedule.Password.threshold).foreach(n => assertEquals(answered(signingIn(w, clients.next(), name, "synthetic-wrong-password")), Refused, s"$name, password failure $n"))
        (1 to failures).foreach(n => assertEquals(answered(signingIn(w, clients.next(), name, ImperativePassword, Some(wrongCode))), Refused, s"$name, code failure $n"))
        stored
      }
      // Carol's code counter is free, one failure short of its lock; Dave's is locked.
      val (carol, dave) = (locked("carol", LockSchedule.Totp.threshold - 1), locked("dave", LockSchedule.Totp.threshold))
      // The code of the step after the sign-up's: with the account's password it signs in during the lock.
      val code = totpCode(PlaneTotpSecret, 1)
      val (free, freeCost) = acrossRevocation(w, paced, clients, holder, carol, "carol", Some(code))
      val (counterLocked, counterLockedCost) = acrossRevocation(w, paced, clients, holder, dave, "dave", Some(code))
      assertEquals((answered(counterLocked), counterLockedCost), (Refused, Cost(Vector(DummyHash), units = 2, rowWrites = 1)),
        "the control: the code counter locked, where the result is discarded")
      assertEquals((answered(free), freeCost), (Refused, Cost(Vector(AccountHash), units = 2, rowWrites = 1)),
        "the code counter free, where the factors would be judged")
      assertEquals(shown(free), shown(counterLocked), "the reply differs from the one given under the code counter's lock")
      // Carol's attempt carried an accepted code and was not judged. A failure counted on her code counter would have
      // been its fifth and have started its lock, and the code's step is not spent: her password and that code sign in.
      assertEquals(locksStarted(w), Vector((Some("carol"), Some("password")), (Some("dave"), Some("password")), (Some("dave"), Some("totp"))))
      assertEquals(signingIn(w, clients.next(), "carol", ImperativePassword, Some(code))._1.status, Status.Ok)
    }
  }
  test("a sign-in for an unlocked account whose password was the secret of a live token when it was verified, and so refused, and whose token was " +
      "revoked before it was decided costs one derivation, two units of work and no write, as the same sign-in for a name nobody has: it is " +
      "refused without a second derivation and counts nothing") {
    val paced = new Paced
    world(refusingBearers, paced = Some(paced), service = FastPasswordHasher) { w =>
      w.snapshot.set(selfService)
      val clients = strangers
      val holder = json :+ session(w.login("alice")) :+ actor("alice")
      assertEquals(signUp(w, "carol", requireTotp = false).status, Status.Ok)
      val stored = paced.hashed.asScala.toVector.last
      // Carol is one failure short of her password lock, and unlocked.
      (1 until LockSchedule.Password.threshold).foreach(n => assertEquals(answered(signingIn(w, clients.next(), "carol", "synthetic-wrong-password")), Refused, s"failure $n"))
      val (known, knownCost) = acrossRevocation(w, paced, clients, holder, stored, "carol", None)
      val (unknown, unknownCost) = acrossRevocation(w, paced, clients, holder, stored, "nobody", None)
      assertEquals((answered(unknown), unknownCost), (Refused, Cost(Vector(DummyHash), units = 2, rowWrites = 0)), "the control: a name nobody has, where the result is discarded")
      assertEquals((answered(known), knownCost), (Refused, Cost(Vector(AccountHash), units = 2, rowWrites = 0)), "an unlocked account, where the password would be judged")
      assertEquals(shown(known), shown(unknown), "the reply differs from the unknown name's")
      // Carol's attempt was not judged. A failure counted would have been her tenth and have started the lock: no lock
      // started, and her password signs in.
      assertEquals(locksStarted(w), Vector.empty)
      assertEquals(signingIn(w, clients.next(), "carol", ImperativePassword)._1.status, Status.Ok)
    }
  }
  // The declared sign-in, with imperative accounts off, where it runs both units.
  test("a declared sign-in whose password was the secret of a live token when it was verified, and so refused, and whose token was revoked before it " +
      "was decided costs one derivation and two units of work where its login selects a user, as where it selects nobody: it is unauthorized " +
      "without a second derivation") {
    val paced = new Paced
    world(refusingBearers, paced = Some(paced)) { w =>
      val clients = strangers
      val holder = json :+ session(w.login("alice")) :+ actor("alice")
      val bobHash = declared.users.find(_.id == "bob").flatMap(_.passwordHash).getOrElse(fail("no hash"))
      val (selected, selectedCost) = acrossRevocation(w, paced, clients, holder, bobHash, "bob", None)
      val (nobody, nobodyCost) = acrossRevocation(w, paced, clients, holder, bobHash, "nobody", None)
      assertEquals((answered(nobody), nobodyCost), (Refused, Cost(Vector(DummyHash), units = 2, rowWrites = 0)), "the control: a login that selects nobody, where the result is discarded")
      assertEquals((answered(selected), selectedCost), (Refused, Cost(Vector(AccountHash), units = 2, rowWrites = 0)), "a login that selects a user, where the password would be judged")
      assertEquals(shown(selected), shown(nobody), "the reply differs from the one of a login that selects nobody")
      // Bob's own password, verified and decided now, signs in.
      assertEquals(signingIn(w, clients.next(), "bob", Password)._1.status, Status.Ok)
    }
  }

  // ---- and when it comes to be one: the check that was made is of the password itself, and it is right ----
  //
  // The other direction. A sign-in is verified while the service accepts its password: the check is made of the
  // password itself, against the user's hash, and finds it right. Before the deciding unit a reload publishes a
  // configuration in which that password is the secret of a configured token. The unit finds a password the service
  // refuses now, and the check that was made is not one of a refused password: used as the answer it would sign in,
  // with a bearer secret as the password, a caller the service refuses from that reload on. The attempt is refused as
  // the refused password it has become, without a second derivation (`Derived`, rule 2).
  test("a declared sign-in whose password was verified as the user's own, and right, and is the secret of a configured token when it is decided is " +
      "unauthorized without a cookie, at one derivation and two units of work: the check that was made is not used, and none is made in its place") {
    val paced = new Paced
    world(refusingBearers, paced = Some(paced)) { w =>
      val clients = strangers
      // Dora's password has the form of a bearer secret; at first no token has it as its secret.
      val secret = Secrets.generate()
      val doraFile = write("dora.password", ponygirls.auth.Password.hash(secret.toCharArray))
      /** The configuration with Dora; `configured`: Bob has a configured token whose secret is Dora's password. */
      def declaring(configured: Boolean): PlaneSnapshot = {
        val late = if (configured) Vector(DeclaredTokenConfig("late", write("late.sha", Secrets.digest(secret)))) else Vector.empty
        val loaded = DeclaredUsers.load(Vector(
            DeclaredUserConfig("alice", "human", "Alice", Vector(DeclaredTokenConfig("browser", write("alice.sha", Secrets.digest(Configured)))),
              Some("alice"), Some(passwordFile), true, true),
            DeclaredUserConfig("bob", "human", "Bob", late, Some("bob"), Some(passwordFile), true, false),
            DeclaredUserConfig("dora", "human", "Dora", Vector.empty, Some("dora"), Some(doraFile), true, false)),
          DeclaredIdRules.Haystack, DigestRead.Snapshot, DigestReader.Bounded).fold(r => fail(s"refused: $r"), identity)
        PlaneSnapshot(loaded.users, loaded.directory, None, loaded.tokens)
      }
      /** `snapshot` installed and published, as a reload does; the units of work it took. */
      def reloaded(snapshot: PlaneSnapshot): IO[Int] = for {
        before <- IO(w.store.transactions.get)
        _ <- w.service.install(snapshot) *> IO(w.snapshot.set(snapshot))
      } yield w.store.transactions.get - before
      val (accepted, refusing) = (declaring(configured = false), declaring(configured = true))
      val doraHash = accepted.users.find(_.id == "dora").flatMap(_.passwordHash).getOrElse(fail("no hash"))
      reloaded(accepted).unsafeRunSync()
      // The control: verified and decided while the service accepts the password, it signs in.
      val (signed, signedCost) = costOf(w, paced, doraHash)(signingIn(w, clients.next(), "dora", secret))
      assertEquals((signed._1.status, cookieOf(signed._1).nonEmpty, signedCost), (Status.Ok, true, Cost(Vector(AccountHash), units = 2, rowWrites = 0)),
        "the control: verified and decided while the service accepts the password")
      // Verified while the service accepts the password (the hold is of the password itself: the hasher was given it,
      // not a random secret in its place), decided after the reload that makes it a configured token's secret.
      val reloading = new AtomicInteger
      val (late, lateCost) = costOf(w, paced, doraHash)(decidedAfter(w, paced, clients, "dora", secret, None)(reloaded(refusing).map(reloading.set)))
      assertEquals((answered(late), lateCost.copy(units = lateCost.units - reloading.get)), (Refused, Cost(Vector(AccountHash), units = 2, rowWrites = 0)),
        "verified as the user's own password, decided when the service refuses it as a bearer secret")
      // What the same sign-in is answered and costs when it is verified and decided under the refusal: the same.
      val (refused, refusedCost) = costOf(w, paced, doraHash)(signingIn(w, clients.next(), "dora", secret))
      assertEquals((answered(refused), refusedCost), (Refused, Cost(Vector(AccountHash), units = 2, rowWrites = 0)), "verified and decided under the refusal")
      assertEquals(shown(late), shown(refused), "the reply differs from the one of the sign-in verified and decided under the refusal")
      // Nothing of the attempt remained: once the reload is taken back, the password signs in.
      reloaded(accepted).unsafeRunSync()
      assertEquals(signingIn(w, clients.next(), "dora", secret)._1.status, Status.Ok)
    }
  }

  // ---- provider sign-in (sso design, section 7). The providers are of the kind `dummy` of a mock world, which asks
  // nobody: its start answers the service's own callback with the first person's id as the code, and a callback with
  // another person's id as the code signs that person in. ----

  /** What a browser sends with a navigation that another site started: no `Origin`, no session cookie. */
  private val Navigation: Vector[(String, String)] = Vector("Host" -> Host, "Sec-Fetch-Site" -> "cross-site")
  private val SignInRoot = "/api/account/v1/sso"
  private val OneScope = "people.test"
  private def dummyPerson(id: String, login: String, scope: String, teams: String*): Json = Json.obj("id" -> text(id), "scope" -> text(scope),
    "subject" -> text(s"subject-of-$id"), "login" -> text(login), "name" -> text(s"Person $id"), "asserted" -> Json.obj("team" -> Json.fromValues(teams.map(text))))
  private def person(id: String, teams: String*): Json = dummyPerson(id, id, OneScope, teams*)
  private val People: Vector[Json] = Vector(person("stan", "staff"), person("gail", "guests"), person("lee", "leavers"), person("vic", "visitors"))
  private def teamRule(name: String, provider: String, team: String, outcome: String): RuleConfig = RuleConfig(name, provider, false, Vector("team" -> Vector(team)), None, outcome)
  /** `people`: every identity of one scope. `mixed`: identities of two scopes. `off`: switched off. */
  private def signInConfig(origin: String, otherwise: String, people: Vector[Json]): SignInConfig = SignInConfig(Some(origin), 7, otherwise, "folded", Vector(
      ProviderConfig("people", "dummy", true, "People", Json.obj("people" -> Json.fromValues(people))),
      ProviderConfig("off", "dummy", false, "Switched off", Json.obj("people" -> Json.arr(person("nobody")))),
      ProviderConfig("mixed", "dummy", true, "Mixed", Json.obj("people" -> Json.arr(dummyPerson("east", "east", "east.test", "staff"), dummyPerson("west", "west", "west.test"))))),
    Vector(teamRule("leavers", "people", "leavers", "deny"), teamRule("staff", "people", "staff", "admit"), teamRule("guests", "people", "guests", "review"),
      RuleConfig("one-of-people", "people", false, Vector.empty, Some(IdentityConfig(None, "subject-of-nobody-here")), "deny"),
      RuleConfig("one-of-mixed", "mixed", false, Vector.empty, Some(IdentityConfig(Some("west.test"), "subject-of-west")), "review"),
      RuleConfig("all-of-mixed", "mixed", true, Vector.empty, None, "admit")))
  private lazy val standardSignIn = signInConfig(Origin, "deny", People)
  /** A registry of a mock world: the kinds of a production command and the kind `dummy`. */
  private def withProviders(body: SignInProviders[CheckedIO] => Unit): Unit = {
    val graph = IdentityProviders.module ++ new ModuleDef { make[MemoryHosts].fromValue(MemoryHosts(Map.empty)) }
    val (registry, release) = CatsIOInjector().produce(PlannerInput(graph, Activation(StandardAxis.World -> StandardAxis.World.Mock), DIKey[SignInProviders[CheckedIO]]))
      .toCats[IO].map(_.get[SignInProviders[CheckedIO]]).allocated.unsafeRunSync()
    try body(registry) finally release.unsafeRunSync()
  }
  /** Imperative accounts with provider sign-in as `config` states it, loaded as a service loads it. */
  private def signedOn(registry: SignInProviders[CheckedIO], config: SignInConfig, allowed: Vector[String] = Vector(Origin),
      change: ImperativeSettings => ImperativeSettings = identity, identities: Vector[DeclaredIdentityConfig] = Vector.empty, of: Declared = declared): PlaneSnapshot =
    PlaneSnapshot(of.users, of.directory, SignInSettings.load(switchedOn.imperative.map(change), Some(config), identities, of.directory, allowed,
      KeyFilePolicy.LiteralStorePrefix, DigestReader.Bounded, registry).fold(fault => fail(s"refused: $fault"), identity), of.tokens)
  /** The identity of the person `id` of the provider `people`, as configuration assigns it to the declared user `user`. */
  private def assigned(user: String, id: String): DeclaredIdentityConfig = DeclaredIdentityConfig(user, "people", IdentityConfig(None, s"subject-of-$id"))
  /** A world whose runtime has the sign-in dispatcher, under a snapshot with provider sign-in. */
  private def signInWorld(config: SignInConfig = standardSignIn, choices: Choices = Defaults, clock: Clock = FrozenTime.clock, allowed: Vector[String] = Vector(Origin),
      change: ImperativeSettings => ImperativeSettings = identity)(body: (World, SignInProviders[CheckedIO]) => Unit): Unit = withProviders { registry =>
    world(choices, clock = clock, providers = Some(registry)) { w =>
      w.snapshot.set(signedOn(registry, config, allowed, change))
      body(w, registry)
    }
  }
  private def cookies(response: Response[IO]): Vector[String] = response.headers.headers.filter(_.name == CIString("Set-Cookie")).map(_.value).toVector
  private def cookieNamed(response: Response[IO], name: String): Option[String] = cookies(response).find(_.startsWith(name + "="))
  private def valueOf(cookie: String): String = cookie.takeWhile(_ != ';').dropWhile(_ != '=').drop(1)
  /** A cookie's name and the set of its attributes. */
  private def attributes(cookie: String): (String, Set[String]) = {
    val parts = cookie.split("; ").toVector
    parts.head.takeWhile(_ != '=') -> parts.tail.toSet
  }
  /** An accepted start: the sealed flow of its cookie and the state the provider is to return. */
  private final case class Started(flow: String, state: String)
  private def startBody(returnTo: Json): Option[String] = Some(Json.obj("returnTo" -> returnTo).noSpaces)
  private def started(w: World, provider: String, returnTo: String = "/"): Started = {
    val (response, body) = w.run(Method.POST, s"$SignInRoot/$provider/start", startBody(text(returnTo)), json*)
    assertEquals(response.status, Status.Ok)
    val location = body.hcursor.get[String]("location").fold(throw _, identity)
    assert(location.startsWith(s"$Origin$SignInRoot/$provider/callback?"), "the kind dummy sends the browser to the provider's own callback")
    Started(valueOf(cookieNamed(response, "__Host-svc-sso").getOrElse(fail("no flow cookie"))), location.split("state=", 2)(1).takeWhile(_ != '&'))
  }
  private def flowCookie(flow: String): (String, String) = "Cookie" -> s"__Host-svc-sso=$flow"
  /** The callback that signs the person `id` in, as the provider's site sends the browser to it. */
  private def returning(w: World, provider: String, start: Started, id: String, more: (String, String)*): Response[IO] =
    w.run(Method.GET, s"$SignInRoot/$provider/callback?code=$id&state=${start.state}", None, ((Navigation :+ flowCookie(start.flow)) ++ more)*)._1
  private def providerSignIn(w: World, provider: String, id: String): Response[IO] = returning(w, provider, started(w, provider), id)
  /** Where a callback sends the browser: every answer after its boundary is a `303`. */
  private def sentTo(response: Response[IO]): String = {
    assertEquals(response.status, Status.SeeOther)
    response.headers.get(CIString("Location")).map(_.head.value).getOrElse(fail("no Location"))
  }
  private def sessionOf(response: Response[IO]): Option[String] = cookieNamed(response, "__Host-svc").map(valueOf)
  private val SignedInStan = "/#account-sso=ok&provider=people&user=stan"

  test("provider sign-in: the flow cookie is host-only, HttpOnly, SameSite=Lax, lives ten minutes and is Secure exactly on a secure origin; the callback clears it and sets the Strict session cookie of the request's class") {
    val session = s"Max-Age=${PersistentCookie.maxAgeSeconds}"
    signInWorld() { (w, _) =>
      val (start, _) = w.run(Method.POST, s"$SignInRoot/people/start", startBody(text("/")), json*)
      assertEquals(cookies(start).map(attributes), Vector("__Host-svc-sso" -> Set("Path=/", "HttpOnly", "SameSite=Lax", "Max-Age=600", "Secure")))
      val done = providerSignIn(w, "people", "stan")
      assertEquals(sentTo(done), SignedInStan)
      assertEquals(cookies(done).map(attributes).toSet, Set("__Host-svc-sso" -> Set("Path=/", "HttpOnly", "SameSite=Lax", "Max-Age=0", "Secure"),
        "__Host-svc" -> Set("Path=/", "HttpOnly", "SameSite=Strict", session, "Secure")))
      assertEquals(cookieNamed(done, "__Host-svc-sso").map(valueOf), Some(""))
    }
    val Plain = "http://svc.test:8080"
    val both = OriginPolicy.load(Vector("svc.test"), Vector(Origin, Plain), Vector(Plain), cookieSecure = true).fold(r => fail(s"refused: $r"), identity)
    signInWorld(config = signInConfig(Plain, "deny", People), choices = Defaults.copy(policy = both), allowed = Vector(Origin, Plain)) { (w, _) =>
      val (start, body) = w.run(Method.POST, s"$SignInRoot/people/start", startBody(text("/")), "Host" -> "svc.test:8080", "Origin" -> Plain, "Content-Type" -> "application/json")
      assertEquals(cookies(start).map(attributes), Vector("svc-dev-sso" -> Set("Path=/", "HttpOnly", "SameSite=Lax", "Max-Age=600")))
      val state = body.hcursor.get[String]("location").fold(throw _, identity).split("state=", 2)(1).takeWhile(_ != '&')
      val (done, _) = w.run(Method.GET, s"$SignInRoot/people/callback?code=stan&state=$state", None, "Host" -> "svc.test:8080",
        "Cookie" -> s"svc-dev-sso=${valueOf(cookies(start).head)}")
      assertEquals(sentTo(done), SignedInStan)
      assertEquals(cookies(done).map(attributes).toSet, Set("svc-dev-sso" -> Set("Path=/", "HttpOnly", "SameSite=Lax", "Max-Age=0"),
        "svc-dev" -> Set("Path=/", "HttpOnly", "SameSite=Strict", session)))
    }
  }
  test("a start from an allowed origin that is not the sign-in origin is forbidden and uses up none of the client's window; the callback at that origin is not found") {
    val Second = "https://svc.test:9443"
    val two = OriginPolicy.load(Vector("svc.test"), Vector(Origin, Second), Vector.empty, cookieSecure = true).fold(r => fail(s"refused: $r"), identity)
    signInWorld(choices = Defaults.copy(policy = two), allowed = Vector(Origin, Second)) { (w, _) =>
      (1 to 40).foreach { _ =>
        val (response, body) = w.run(Method.POST, s"$SignInRoot/people/start", startBody(text("/")), "Host" -> "svc.test:9443", "Origin" -> Second, "Content-Type" -> "application/json")
        assertEquals((response.status, code(body), cookies(response)), (Status.Forbidden, Some("forbidden"), Vector.empty))
      }
      val start = started(w, "people")
      val (elsewhere, body) = w.run(Method.GET, s"$SignInRoot/people/callback?code=stan&state=${start.state}", None, "Host" -> "svc.test:9443", flowCookie(start.flow))
      assertEquals((elsewhere.status, code(body), cookies(elsewhere)), (Status.NotFound, Some("not-found"), Vector.empty))
      assertEquals(sentTo(returning(w, "people", start, "stan")), SignedInStan)
    }
  }
  test("the three routes of provider sign-in exist for a provider that is switched on, with provider sign-in configured, the master switch on and a runtime that has the dispatcher; otherwise each is not found") {
    def statuses(w: World, provider: String, alice: String): (Status, Status, Status) = (
      w.run(Method.POST, s"$SignInRoot/$provider/start", startBody(text("/")), json*)._1.status,
      w.run(Method.GET, s"$SignInRoot/$provider/callback?code=stan&state=${Secrets.generate()}", None, Navigation*)._1.status,
      w.run(Method.GET, "/api/account/v1/admin/sign-in", None, (read :+ session(alice))*)._1.status)
    signInWorld() { (w, _) =>
      val on = w.snapshot.get
      val alice = w.login("alice")
      assertEquals(statuses(w, "people", alice), (Status.Ok, Status.SeeOther, Status.Ok))
      Vector("off", "gone", "Not-A-Name").foreach(provider => assertEquals(statuses(w, provider, alice), (Status.NotFound, Status.NotFound, Status.Ok), provider))
      w.snapshot.set(switchedOn)
      assertEquals(statuses(w, "people", alice), (Status.NotFound, Status.NotFound, Status.Ok))
      w.snapshot.set(switchedOff)
      assertEquals(statuses(w, "people", alice), (Status.NotFound, Status.NotFound, Status.NotFound))
      w.snapshot.set(on)
      assertEquals(statuses(w, "people", alice), (Status.Ok, Status.SeeOther, Status.Ok))
    }
    // The same settings in a service whose runtime was built without the registry.
    withProviders { registry => world() { w =>
      w.snapshot.set(signedOn(registry, standardSignIn))
      assertEquals(statuses(w, "people", w.login("alice")), (Status.NotFound, Status.NotFound, Status.NotFound))
    }}
  }
  test("start refuses every form of a return path that is not a path of the page's own origin and takes the longest one; the callback sends the browser to the path that start took, whatever its own request says") { signInWorld() { (w, _) =>
    def refused(returnTo: Json): (Status, Option[String], Vector[String]) = {
      val (response, body) = w.run(Method.POST, s"$SignInRoot/people/start", startBody(returnTo), json*)
      (response.status, code(body), cookies(response))
    }
    // Each wrong in one respect: no leading slash; a second slash; a backslash second, and later; a fragment; a control
    // character; another origin outright; one character too many; none.
    Vector("notes", "//evil.test/", "/\\evil.test", "/a\\b", "/a#b", "/a\nb", "/a\u007fb", "https://evil.test/", "/" + "a" * 512, "").foreach { path =>
      assertEquals(refused(text(path)), (Status.BadRequest, Some("invalid"), Vector.empty), path)
    }
    assertEquals(refused(Json.Null), (Status.BadRequest, Some("invalid"), Vector.empty))
    val longest = "/" + "a" * 511
    val start = started(w, "people", returnTo = longest)
    val (response, _) = w.run(Method.GET, s"$SignInRoot/people/callback?code=stan&state=${start.state}&returnTo=https%3A%2F%2Fevil.test%2F&redirect_uri=%2F%2Fevil.test", None,
      (Navigation :+ flowCookie(start.flow))*)
    assertEquals(sentTo(response), longest + "#account-sso=ok&provider=people&user=stan")
  }}
  test("the thirty-first start of a client within a minute is refused with the wait") { signInWorld() { (w, _) =>
    (1 to 30).foreach(_ => started(w, "people"))
    val (response, body) = w.run(Method.POST, s"$SignInRoot/people/start", startBody(text("/")), json*)
    assertEquals((response.status, code(body), response.headers.get(CIString("Retry-After")).map(_.head.value), cookies(response)),
      (Status.TooManyRequests, Some("rate-limited"), Some("60"), Vector.empty))
    assertEquals(w.run(Method.POST, s"$SignInRoot/people/start", startBody(text("/")), (json :+ from("192.0.2.7"))*)._1.status, Status.Ok)
  }}
  test("the callback's boundary asks no proof of same origin, and refuses a second Host or Sec-Fetch-Site, a disallowed host or Origin, a bearer, a body, a second session or flow cookie and a query it cannot read; every answer keeps the address from caches and referrers") { signInWorld() { (w, _) =>
    val start = started(w, "people")
    val flow = flowCookie(start.flow)
    val target = s"$SignInRoot/people/callback?code=stan&state=${start.state}"
    def shielded(response: Response[IO]): Response[IO] = {
      assertEquals(response.headers.headers.filter(_.name == CacheControl).map(_.value), List("no-store"))
      assertEquals(response.headers.headers.filter(_.name == CIString("Referrer-Policy")).map(_.value), List("no-referrer"))
      response
    }
    def refusal(path: String, body: Option[String], headers: (String, String)*)(using munit.Location): (Status, Option[String]) = {
      val (response, answer) = w.run(Method.GET, path, body, headers*)
      assertEquals(sessionOf(shielded(response)), None)
      (response.status, code(answer))
    }
    val forbidden = (Status.Forbidden, Some("forbidden"))
    val unauthorized = (Status.Unauthorized, Some("unauthorized"))
    val invalid = (Status.BadRequest, Some("invalid"))
    assertEquals(refusal(target, None, (Navigation :+ flow :+ ("Host" -> Host))*), forbidden)
    assertEquals(refusal(target, None, (Navigation :+ flow :+ ("Sec-Fetch-Site" -> "cross-site"))*), forbidden)
    assertEquals(refusal(target, None, "Host" -> "evil.test", flow), forbidden)
    assertEquals(refusal(target, None, (Navigation :+ flow :+ ("Origin" -> "https://evil.test"))*), forbidden)
    assertEquals(refusal(target, None, (Navigation :+ flow :+ ("Authorization" -> ("Bearer " + Configured)))*), unauthorized)
    assertEquals(refusal(target, Some("{}"), (Navigation :+ flow)*), invalid)
    assertEquals(refusal(target, None, (Navigation :+ flow :+ ("Cookie" -> s"__Host-svc=${Secrets.generate()}; __Host-svc=${Secrets.generate()}"))*), unauthorized)
    assertEquals(refusal(target, None, (Navigation :+ flow :+ flow)*), unauthorized)
    val state = s"state=${start.state}"
    Vector(s"code=stan&code=stan&$state", s"code=stan&$state&$state", s"code=stan&$state&error=a&error=a", s"code=stan&$state&iss=a&iss=a",
      s"code=${"c" * 4097}&$state", "code=stan&state=not-a-state", s"code=stan&%63ode=stan&$state", s"code=stan&$state&x=${"p" * 8192}").foreach { query =>
      assertEquals(refusal(s"$SignInRoot/people/callback?$query", None, (Navigation :+ flow)*), invalid, query.take(60))
    }
    val (posted, postedBody) = w.run(Method.POST, target, Some("{}"), (json :+ flow)*)
    assertEquals((posted.status, code(postedBody), sessionOf(posted)), (Status.BadRequest, Some("invalid"), None))
    // None of these was the person's callback: the flow is still theirs. A navigation carries what `Navigation` has
    // and no more; parameters that are not the four are not read.
    val done = w.run(Method.GET, target + "&session_state=x&code_verifier=y&unknown", None, (Navigation :+ flow)*)._1
    assertEquals(sentTo(shielded(done)), SignedInStan)
    assert(sessionOf(done).nonEmpty)
  }}
  test("the callback answers a redirect with the outcome's word and a session cookie for ok alone: ok, pending, refused, cancelled, failed, rate-limited, unavailable") {
    val visitors = (1 to 5).toVector.map(number => s"visitor-$number")
    signInWorld(config = signInConfig(Origin, "review", People ++ visitors.map(person(_, "visitors")))) { (w, _) =>
      /** The redirect's address, whether a session cookie is set, and the value the flow cookie is left with. */
      def outcome(response: Response[IO]): (String, Boolean, Option[String]) = (sentTo(response), sessionOf(response).nonEmpty, cookieNamed(response, "__Host-svc-sso").map(valueOf))
      def bare(query: String, cookie: Option[String]): Response[IO] =
        w.run(Method.GET, s"$SignInRoot/people/callback?$query", None, (Navigation ++ cookie.map(flowCookie))*)._1
      val kept = started(w, "people", returnTo = "/notes?tag=a b")
      assertEquals(outcome(returning(w, "people", kept, "stan")), ("/notes?tag=a%20b#account-sso=ok&provider=people&user=stan", true, Some("")))
      assertEquals(w.events.asScala.toVector.map(_.fields.toMap), Vector(Map("event" -> "account.sso.signed-in", "target" -> "stan", "outcome" -> "created",
        "clientAddress" -> "client-a", "provider" -> "people")))
      assertEquals(outcome(providerSignIn(w, "people", "gail")), ("/#account-sso=pending&provider=people&user=gail", false, Some("")))
      assertEquals(outcome(providerSignIn(w, "people", "lee")), ("/#account-sso=refused&provider=people", false, Some("")))
      val start = started(w, "people")
      assertEquals(outcome(bare(s"error=access_denied&state=${start.state}", Some(start.flow))), ("/#account-sso=cancelled&provider=people", false, Some("")))
      assertEquals(outcome(bare(s"error=server_error&state=${start.state}", Some(start.flow))), ("/#account-sso=failed&provider=people", false, Some("")))
      // Not this browser's attempt: no cookie; a state that is not the cookie's; the cookie of another provider's
      // attempt; a cookie sealed under the same key for another service. The same forged cookie for this service is taken.
      val failed = ("/#account-sso=failed", false, Some(""))
      assertEquals(outcome(bare(s"code=stan&state=${start.state}", None)), failed)
      assertEquals(outcome(bare(s"code=stan&state=${Secrets.generate()}", Some(start.flow))), failed)
      val other = started(w, "mixed")
      assertEquals(outcome(bare(s"code=stan&state=${other.state}", Some(other.flow))), failed)
      val forged = Flow(ProviderName.parse("people").get, Secrets.generate(), Secrets.generate(), Secrets.generate(), ReturnPath.parse("/").get, FrozenTime.Now.plusSeconds(60))
      def sealedFor(service: String): String = TotpVault.load(Path.of(write(s"flow-$service.key", vaultKey)), service).flows.seal(forged)
      assertEquals(outcome(bare(s"code=stan&state=${forged.state}", Some(sealedFor("another-service")))), failed)
      assertEquals(outcome(bare(s"code=stan&state=${forged.state}", Some(sealedFor("svc")))), (SignedInStan, true, Some("")))
      // The window of new applications holds five of this client; the sixth that no rule names is not made.
      ("vic" +: visitors.take(4)).foreach(id => assertEquals(sentTo(providerSignIn(w, "people", id)), s"/#account-sso=pending&provider=people&user=$id"))
      assertEquals(outcome(providerSignIn(w, "people", "visitor-5")), ("/#account-sso=rate-limited", false, Some("")))
      val before = w.events.size
      w.store.broken.set(true)
      assertEquals(outcome(providerSignIn(w, "people", "stan")), ("/#account-sso=unavailable", false, Some("")))
      w.store.broken.set(false)
      assertEquals(w.events.size, before)
    }
  }
  test("a flow is the person's own until ten minutes after its start, and failed from then on; a sign-in that presents a session replaces it, and the service is told") {
    val clock = new MovedClock
    signInWorld(clock = clock) { (w, _) =>
      val late = started(w, "people")
      clock.advance(Duration.ofSeconds(600))
      assertEquals((sentTo(returning(w, "people", late, "stan")), w.events.size), ("/#account-sso=failed", 0))
      val timely = started(w, "people")
      clock.advance(Duration.ofSeconds(599))
      val first = returning(w, "people", timely, "stan")
      assertEquals(sentTo(first), SignedInStan)
      val earlier = sessionOf(first).getOrElse(fail("no session"))
      val second = returning(w, "people", started(w, "people"), "stan", session(earlier))
      val later = sessionOf(second).getOrElse(fail("no session"))
      assertEquals((sentTo(second), w.ended.asScala.toVector), (SignedInStan, Vector(earlier)))
      assertEquals(code(w.run(Method.GET, "/api/account/v1", None, (read :+ session(earlier))*)._2), Some("unauthorized"))
      assertEquals(w.run(Method.GET, "/api/account/v1", None, (read :+ session(later))*)._2.hcursor.downField("user").get[String]("id").toOption, Some("stan"))
    }
  }
  test("a denied identity, a disabled account, a full store and a name space without a free name are one answer to the browser, and four words in the audit") {
    val sams = (1 to 21).toVector.map(number => dummyPerson(s"sam-$number", "sam", OneScope, "staff"))
    signInWorld(config = signInConfig(Origin, "deny", People ++ sams :+ person("newcomer", "staff")), change = _.copy(maxUsers = 25)) { (w, _) =>
      val on = w.snapshot.get
      (1 to 20).foreach(number => assertEquals(sentTo(providerSignIn(w, "people", s"sam-$number")), s"/#account-sso=ok&provider=people&user=${if (number == 1) "sam" else s"sam-$number"}"))
      w.events.clear()
      val noName = providerSignIn(w, "people", "sam-21")
      val denied = providerSignIn(w, "people", "lee")
      val alice = w.login("alice")
      assertEquals(w.run(Method.POST, "/api/account/v1/admin/users/sam/enabled", Some("""{"enabled":false}"""), (json :+ session(alice) :+ actor("alice"))*)._1.status, Status.Ok)
      val disabled = providerSignIn(w, "people", "sam-1")
      w.snapshot.set(on.copy(imperative = on.imperative.map(_.copy(maxUsers = 20))))
      val full = providerSignIn(w, "people", "newcomer")
      def shape(response: Response[IO]) = (response.status, response.headers.headers.map(header => header.name.toString -> header.value).toSet)
      assertEquals(Vector(noName, denied, disabled, full).map(sentTo).distinct, Vector("/#account-sso=refused&provider=people"))
      assertEquals(Vector(denied, disabled, full).map(shape).filter(_ != shape(noName)), Vector.empty)
      assertEquals(w.events.asScala.toVector.filter(_.kind == AccountEventKind.SsoRefused).map(event => (event.target, event.outcome)), Vector(
        (None, Some("no-name")), (None, Some("denied")), (Some("sam"), Some("disabled")), (None, Some("full"))))
    }
  }

  private def answered(w: World, path: String, headers: Vector[(String, String)]): Json = {
    val (response, body) = w.run(Method.GET, "/api/account/v1" + path, None, headers*)
    assertEquals(response.status, Status.Ok, path)
    body
  }
  private def listedUsers(w: World, alice: String): Map[String, JsonObject] = answered(w, "/admin/users", read :+ session(alice)).hcursor.get[Vector[JsonObject]]("users")
    .fold(throw _, identity).map(user => user("id").flatMap(_.asString).getOrElse(fail("a user without an id")) -> user).toMap
  private def member(of: JsonObject, name: String): Json = of(name).getOrElse(fail(s"no member $name"))
  test("without provider sign-in and without an identity row the policy, the profile and the users list are the answers of before; with it the policy names the providers that are on and the form, and the list gains its members and loses none") { signInWorld() { (w, _) =>
    val on = w.snapshot.get
    val alice = w.login("alice")
    def answers(): Vector[Json] = Vector(answered(w, "/policy", read), answered(w, "/profile", read :+ session(alice)), answered(w, "/admin/users", read :+ session(alice)))
    w.snapshot.set(switchedOn)
    val Vector(policyBefore, profileBefore, usersBefore) = answers(): @unchecked
    w.snapshot.set(on)
    val Vector(policy, profile, users) = answers(): @unchecked
    def without(value: Json, members: String*): Option[String] = value.asObject.map(found => Json.fromJsonObject(members.foldLeft(found)(_.remove(_))).noSpaces)
    def has(value: Json, members: String*): Option[Vector[Boolean]] = value.asObject.map(found => members.toVector.map(found.contains))
    assertEquals(has(policyBefore, "providers", "passwordForm"), Some(Vector(false, false)))
    assertEquals(without(policy, "providers", "passwordForm"), Some(policyBefore.noSpaces))
    assertEquals(policy.hcursor.get[Vector[Map[String, String]]]("providers").toOption, Some(Vector(Map("name" -> "people", "label" -> "People"), Map("name" -> "mixed", "label" -> "Mixed"))))
    assertEquals(policy.hcursor.get[String]("passwordForm").toOption, Some("folded"))
    // A declared user without an identity: its profile is the one of before.
    assertEquals(profile.noSpaces, profileBefore.noSpaces)
    def each(list: Json): Vector[Json] = list.hcursor.get[Vector[Json]]("users").fold(throw _, identity)
    assertEquals(each(usersBefore).flatMap(has(_, "identities", "standing", "credentials")).distinct, Vector(Vector(false, false, false)))
    assertEquals(each(users).flatMap(without(_, "identities", "standing", "credentials")), each(usersBefore).map(_.noSpaces))
    assertEquals(each(users).flatMap(_.asObject).map(user => (member(user, "identities"), member(user, "standing"), member(user, "credentials"))).distinct,
      Vector((Json.arr(), Json.Null, Json.Null)))
  }}
  test("accounts that provider sign-ins made: no credentials of their own in the profile and the list, no reset, the identity with its declaration and the standing; the declaration has the scope exactly for a provider without one scope, and is absent once the provider is not configured") { signInWorld() { (w, registry) =>
    val stan = sessionOf(providerSignIn(w, "people", "stan")).getOrElse(fail("no session"))
    assertEquals(sentTo(providerSignIn(w, "people", "gail")), "/#account-sso=pending&provider=people&user=gail")
    assertEquals(sentTo(providerSignIn(w, "mixed", "east")), "/#account-sso=ok&provider=mixed&user=east")
    val profile = answered(w, "/profile", read :+ session(stan)).hcursor
    assertEquals(profile.downField("manage").as[Map[String, Boolean]].toOption.map(manage => (manage("email"), manage("password"), manage("totp"), manage("reset"))), Some((true, false, false, false)))
    assertEquals(profile.downField("totp").get[String]("state").toOption, Some("none"))
    val own = profile.get[Vector[JsonObject]]("identities").fold(throw _, identity)
    assertEquals(own.map(identity => (member(identity, "provider"), member(identity, "label"), member(identity, "login"), member(identity, "name"), member(identity, "checkedAt").isString)),
      Vector((text("people"), text("People"), text("stan"), text("Person stan"), true)))
    val alice = w.login("alice")
    val users = listedUsers(w, alice)
    def identityOf(user: String): JsonObject = member(users(user), "identities").asArray.flatMap(_.headOption).flatMap(_.asObject).getOrElse(fail(s"$user has no identity"))
    assertEquals((member(users("stan"), "standing"), member(users("stan"), "credentials"), member(users("stan"), "totpState")), (text("admitted"), text("none"), text("none")))
    assertEquals((member(users("gail"), "status"), member(users("gail"), "standing")), (text("pending"), text("waiting")))
    assertEquals((member(users("alice"), "standing"), member(users("alice"), "credentials"), member(users("alice"), "identities")), (Json.Null, Json.Null, Json.arr()))
    assertEquals(Vector("provider", "scope", "subject", "login", "email", "outcome", "rule").map(member(identityOf("stan"), _)),
      Vector(text("people"), text(OneScope), text("subject-of-stan"), text("stan"), Json.Null, text("admit"), text("staff")))
    // One scope: the configuration names the subject alone. No one scope: it names the scope too.
    assertEquals(member(identityOf("stan"), "declaration"), Json.obj("provider" -> text("people"), "subject" -> text("subject-of-stan")))
    assertEquals(member(identityOf("east"), "declaration"), Json.obj("provider" -> text("mixed"), "scope" -> text("east.test"), "subject" -> text("subject-of-east")))
    val (reset, resetBody) = w.run(Method.POST, "/api/account/v1/admin/users/stan/reset", Some(s"""{"currentPassword":"$Password"}"""), (json :+ session(alice) :+ actor("alice"))*)
    assertEquals((reset.status, code(resetBody)), (Status.Forbidden, Some("forbidden")))
    // Stan is asserted to have left: the sign-in is refused and the list says so.
    w.snapshot.set(signedOn(registry, signInConfig(Origin, "deny", person("stan", "leavers") +: People.drop(1) :+ person("sam", "staff"))))
    assertEquals(sentTo(providerSignIn(w, "people", "stan")), "/#account-sso=refused&provider=people")
    assertEquals(member(listedUsers(w, alice)("stan"), "standing"), text("denied"))
    // Provider sign-in off: the rows stay and are listed, and no configuration can name their provider.
    w.snapshot.set(switchedOn)
    val kept = listedUsers(w, alice)("stan")
    assertEquals(member(kept, "identities").asArray.map(_.flatMap(_.asObject).map(found => (member(found, "subject"), found.contains("declaration")))),
      Some(Vector((text("subject-of-stan"), false))))
  }}
  test("the sign-in methods are read by an administrator alone, as the users list is, and show the providers, the rules and the switches without a secret or the path of one; without provider sign-in they are empty") {
    withProviders { registry => world(providers = Some(registry)) { w =>
      val secret = "zz-synthetic-client-secret"
      val secretFile = write("client-secret-of-the-issuer", secret)
      val issuer = ProviderConfig("issuer", "oidc", false, "Issuer", Json.obj("issuer" -> text("https://issuer.test"), "clientId" -> text("client-of-svc"), "clientSecretFile" -> text(secretFile)))
      w.snapshot.set(signedOn(registry, standardSignIn.copy(providers = standardSignIn.providers :+ issuer)))
      def refusal(path: String, headers: Vector[(String, String)]): (Status, Option[String]) = {
        val (response, body) = w.run(Method.GET, "/api/account/v1" + path, None, headers*)
        (response.status, code(body))
      }
      val (alice, bob) = (w.login("alice"), w.login("bob"))
      assertEquals(refusal("/admin/sign-in", read), (Status.Unauthorized, Some("unauthorized")))
      assertEquals(refusal("/admin/sign-in", read :+ session(bob)), (Status.Forbidden, Some("forbidden")))
      assertEquals(Vector(read, read :+ session(bob)).map(refusal("/admin/users", _)), Vector(read, read :+ session(bob)).map(refusal("/admin/sign-in", _)))
      val body = answered(w, "/admin/sign-in", read :+ session(alice))
      val methods = body.hcursor
      assertEquals((methods.get[String]("origin").toOption, methods.get[Int]("sessionDays").toOption, methods.get[String]("otherwise").toOption, methods.get[String]("passwordForm").toOption),
        (Some(Origin), Some(7), Some("deny"), Some("folded")))
      val providers = methods.get[Vector[JsonObject]]("providers").fold(throw _, identity)
      assertEquals(providers.map(provider => (member(provider, "name"), member(provider, "kind"), member(provider, "enabled"), member(provider, "redirect"))), Vector(
        (text("people"), text("dummy"), Json.True, text(s"$Origin$SignInRoot/people/callback")), (text("off"), text("dummy"), Json.False, text(s"$Origin$SignInRoot/off/callback")),
        (text("mixed"), text("dummy"), Json.True, text(s"$Origin$SignInRoot/mixed/callback")), (text("issuer"), text("oidc"), Json.False, text(s"$Origin$SignInRoot/issuer/callback"))))
      assert(member(providers.last, "settings").asArray.exists(_.contains(Json.obj("name" -> text("clientId"), "value" -> text("client-of-svc")))), "a public setting of the provider is not shown")
      val rules = methods.get[Vector[JsonObject]]("rules").fold(throw _, identity)
      def asserting(team: String): Json = Json.arr(Json.obj("attribute" -> text("team"), "values" -> Json.arr(text(team))))
      assertEquals(rules.map(rule => (member(rule, "name"), member(rule, "everyone"), member(rule, "asserted"), member(rule, "identity"), member(rule, "outcome"))), Vector(
        (text("leavers"), Json.False, asserting("leavers"), Json.Null, text("deny")),
        (text("staff"), Json.False, asserting("staff"), Json.Null, text("admit")),
        (text("guests"), Json.False, asserting("guests"), Json.Null, text("review")),
        (text("one-of-people"), Json.False, Json.arr(), Json.obj("subject" -> text("subject-of-nobody-here")), text("deny")),
        (text("one-of-mixed"), Json.False, Json.arr(), Json.obj("scope" -> text("west.test"), "subject" -> text("subject-of-west")), text("review")),
        (text("all-of-mixed"), Json.True, Json.arr(), Json.Null, text("admit"))))
      assertEquals(methods.downField("switches").as[Map[String, Boolean]].toOption, Some(Map("signup" -> false, "approval" -> true, "enrollment" -> false, "reset" -> true)))
      Vector(secret, secretFile, "client-secret-of-the-issuer").foreach(hidden => assert(!body.noSpaces.contains(hidden), "the sign-in methods show a secret or the path of one"))
      w.snapshot.set(switchedOn)
      val empty = answered(w, "/admin/sign-in", read :+ session(alice)).hcursor
      assertEquals((empty.downField("origin").focus, empty.downField("sessionDays").focus, empty.downField("otherwise").focus, empty.downField("passwordForm").focus,
        empty.downField("providers").focus, empty.downField("rules").focus), (Some(Json.Null), Some(Json.Null), Some(Json.Null), Some(Json.Null), Some(Json.arr()), Some(Json.arr())))
    }}
  }
  // ---- one account per person when configuration assigns an identity to a declared user: the reconciliation at an
  // installation, and the units of the core beside a reload ----

  /** The two ways in which a service publishes the configuration a reload installed: in the callback it gives
    * `reloaded`, and once `reloaded` has returned, by a callback that does nothing. */
  private enum Publishing { case InTheCallback, AfterTheReload }
  /** One reload to `next`, published in the way given: the answer is what was published, a failure too (after one the
    * world keeps serving the configuration of before). `installed` runs when the reload has ended its installing step
    * and before the service publishes: the service still serves the configuration of before. */
  private def reloaded[A](w: World, next: PlaneSnapshot, publishing: Publishing)(installed: IO[A]): (Either[Throwable, PlaneSnapshot], A) = {
    def publish(result: Either[Throwable, PlaneSnapshot]): IO[(Either[Throwable, PlaneSnapshot], A)] =
      installed.flatTap(_ => IO(result.foreach(w.snapshot.set))).map(result -> _)
    (publishing match {
      case Publishing.InTheCallback => IO.ref(Option.empty[(Either[Throwable, PlaneSnapshot], A)]).flatMap { published =>
        w.service.reloaded(IO.pure(next), result => publish(result).flatMap(seen => published.set(Some(seen)))) *> published.get.map(_.get)
      }
      case Publishing.AfterTheReload => w.service.reloaded(IO.pure(next), _ => IO.unit).flatMap(publish)
    }).unsafeRunSync()
  }
  private def listing(w: World, secret: String): (Response[IO], Json) = w.run(Method.GET, "/api/account/v1/admin/users", None, (read :+ session(secret))*)
  private lazy val Reconciling = Defaults.copy(sink = true)
  private def told(events: java.util.Collection[AccountEvent]): Vector[Map[String, String]] = events.asScala.toVector.map(_.fields.toMap)
  /** The event of an account that a reconciliation changed because configuration assigns its identity of `people`. */
  private def superseded(account: String, outcome: String, client: String, user: String): Map[String, String] =
    Map("event" -> "account.sso.superseded", "target" -> account, "outcome" -> outcome, "clientAddress" -> client, "provider" -> "people", "declared" -> user)
  private val AtInstallation = "installation"

  // One account more than one unit of a reconciliation changes, each with an identity of its own. A declared user has
  // at most eight identities, so they are assigned to as many declared users as that takes.
  private val Applicants: Vector[String] = (1 to ImperativeAccounts.ReconciledPerUnit + 1).toVector.map(number => f"guest-$number%02d")
  private def memberOf(applicant: String): String = s"member-${Applicants.indexOf(applicant) / SignInSettings.MaximumIdentitiesOfUser + 1}"
  private lazy val manyDeclared: Declared = declare(Vector.empty, members = memberOf(Applicants.last).stripPrefix("member-").toInt)
  private def roomy(settings: ImperativeSettings): ImperativeSettings = settings.copy(maxUsers = 2 * Applicants.size)
  /** The configuration that assigns the identity of every applicant to a declared user. */
  private def assigningAll(registry: SignInProviders[CheckedIO]): PlaneSnapshot =
    signedOn(registry, standardSignIn, change = roomy, identities = Applicants.map(applicant => assigned(memberOf(applicant), applicant)), of = manyDeclared)
  /** An application of each applicant, as the deciding operation of a provider sign-in leaves one for a person whom a
    * rule sends to review, under the configuration the world serves. All of them in one unit of work: a store whose
    * units cost a commit each would take as many commits for what no case here is about. */
  private def applying(w: World): Unit = {
    val s = w.snapshot.get
    val people = s.imperative.flatMap(_.sso).flatMap(_.providers.find(_.name.value == "people")).getOrElse(fail("the provider is not configured"))
    val decided = w.store.transaction { store =>
      val core = store.imperative(s.imperative, s.declared, () => store.directory(s.imperative, s.declared), Derived.none, w.runtime.clock, new LifecycleRecord)
      Applicants.map(applicant => core.providerSignIn(ExternalIdentity(IdentityKey(people.name, OneScope, s"subject-of-$applicant"),
        IdentityDisplay(Some(applicant), None, None), Asserted(Map(AttributeName.parse("team").get -> Set("guests")))), people.fingerprint, None, applications = true))
    }.unsafeRunSync()
    assertEquals(decided, Applicants.map(applicant => AccountOutcome.Completed(ProviderSignIn.Waiting(applicant, created = true, byRule = true))))
  }
  private def allDeleted(client: String): Vector[Map[String, String]] = Applicants.map(applicant => superseded(applicant, "deleted", client, memberOf(applicant)))

  test("an installation by a service that gave the sink of its events reconciles before anything is served, in as many units of work as it takes, and the " +
      "sink is given the events with the client of an installation; a configuration without imperative accounts opens no unit of work for it") {
    signInWorld(choices = Reconciling, change = roomy) { (w, registry) =>
      applying(w)
      val assigning = assigningAll(registry)
      val before = w.store.transactions.get
      w.service.install(assigning).unsafeRunSync()
      // The installing unit, and two of the reconciliation: there is one account more than a unit changes.
      assertEquals((w.store.transactions.get - before, told(w.installed)), (3, allDeleted(AtInstallation)))
      // Nothing is left for a request to end: the list has none of them, and no reply an event of one.
      w.snapshot.set(assigning)
      val alice = w.login("alice")
      assertEquals(listedUsers(w, alice).keySet.intersect(Applicants.toSet), Set.empty[String])
      assertEquals(told(w.events).filter(_.get("event").contains("account.sso.superseded")), Vector.empty)
      val off = w.store.transactions.get
      w.service.install(switchedOff).unsafeRunSync()
      assertEquals((w.store.transactions.get - off, w.installed.size), (1, Applicants.size))
    }
  }
  test("what the units of an installation's reconciliation changed before one of them failed stays and was given to the sink; the next installation ends the rest") {
    signInWorld(choices = Reconciling, change = roomy) { (w, registry) =>
      applying(w)
      val assigning = assigningAll(registry)
      // The installing unit, the first unit of the reconciliation, and its second, which fails.
      w.store.failing.set(w.store.transactions.get + 3)
      val failed = w.service.install(assigning).attempt.unsafeRunSync()
      assert(failed.left.exists(_.getMessage == "synthetic storage outage"), s"the installation: $failed")
      assertEquals(told(w.installed), allDeleted(AtInstallation).take(ImperativeAccounts.ReconciledPerUnit))
      w.store.failing.set(0)
      w.service.install(assigning).unsafeRunSync()
      assertEquals(told(w.installed), allDeleted(AtInstallation))
    }
  }
  test("a service built without the sink is not reconciled at an installation: the installation opens its own unit of work alone, and the first list " +
      "ends what is left, its reply carrying the event with the client of the request") { signInWorld() { (w, registry) =>
    assertEquals(sentTo(providerSignIn(w, "people", "gail")), "/#account-sso=pending&provider=people&user=gail")
    val assigning = signedOn(registry, standardSignIn, identities = Vector(assigned("bob", "gail")))
    val before = w.store.transactions.get
    w.service.install(assigning).unsafeRunSync()
    assertEquals((w.store.transactions.get - before, w.installed.size), (1, 0))
    w.snapshot.set(assigning)
    val alice = w.login("alice")
    w.events.clear()
    assertEquals(listedUsers(w, alice).contains("gail"), false)
    assertEquals(told(w.events), Vector(superseded("gail", "deleted", "client-a", "bob")))
  }}
  test("the whole reconciliation by a service that runs its own units of work: units until nothing is left to change, the service's writer given what each " +
      "unit changed once it committed, also where the unit after it fails; nothing more at rest, and with imperative accounts off no unit of work") {
    signInWorld(change = roomy) { (w, registry) =>
      applying(w)
      val assigning = assigningAll(registry)
      def units(s: PlaneSnapshot): ImperativeTransactions = new ImperativeTransactions {
        def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] = w.store.transaction(store =>
          work(store.imperative(s.imperative, s.declared, () => store.directory(s.imperative, s.declared), derived, w.runtime.clock, new LifecycleRecord)))
      }
      val written = new ConcurrentLinkedQueue[AccountEvent]
      /** One call under `s`: how it ended, the units of work it opened, and everything the writer was given so far. */
      def reconciled(s: PlaneSnapshot): (Option[String], Int, Vector[Map[String, String]]) = {
        val before = w.store.transactions.get
        val ended = w.runtime.api.reconcile(s.imperative, units(s), event => IO(written.add(event)).void).attempt.unsafeRunSync()
        (ended.left.toOption.map(_.getMessage), w.store.transactions.get - before, told(written))
      }
      w.store.transaction(_.installDeclared(assigning.declared, assigning.users)).unsafeRunSync()
      // There is one account more than a unit changes. The second unit fails: what the first changed is committed, and
      // the service has its events.
      w.store.failing.set(w.store.transactions.get + 2)
      assertEquals(reconciled(assigning), (Some("synthetic storage outage"), 2, allDeleted(AtInstallation).take(ImperativeAccounts.ReconciledPerUnit)))
      w.store.failing.set(0)
      assertEquals(reconciled(assigning), (None, 1, allDeleted(AtInstallation)))
      assertEquals(reconciled(assigning), (None, 1, allDeleted(AtInstallation)))
      assertEquals(reconciled(switchedOff), (None, 0, allDeleted(AtInstallation)))
    }
  }

  for (publishing <- Publishing.values) {
    test(s"a reload that changes the assignments reconciles under the configuration it installs, before that configuration is published; one that changes " +
        s"none opens no unit of work for it (published ${publishing.toString})") { signInWorld(choices = Reconciling) { (w, registry) =>
      assertEquals(sentTo(providerSignIn(w, "people", "gail")), "/#account-sso=pending&provider=people&user=gail")
      val assigning = signedOn(registry, standardSignIn, identities = Vector(assigned("bob", "gail")))
      val before = w.store.transactions.get
      // Seen when the reload has installed and the service still serves the configuration of before, which assigns nothing.
      val (published, seen) = reloaded(w, assigning, publishing)(IO((w.snapshot.get eq assigning, told(w.installed), w.store.transactions.get - before)))
      assert(published.exists(_ eq assigning), "the reload did not publish the configuration it installed")
      assertEquals(seen, (false, Vector(superseded("gail", "deleted", AtInstallation, "bob")), 2))
      val renamed = assigning.copy(imperative = assigning.imperative.map(_.copy(issuer = "Renamed")))
      val again = w.store.transactions.get
      reloaded(w, renamed, publishing)(IO.unit)
      assertEquals((w.store.transactions.get - again, w.installed.size), (1, 1))
      // The master switch is a difference too, between configurations that assign nothing: off, the reload opens no
      // unit for it; on again, it reconciles.
      val unassigning = signedOn(registry, standardSignIn)
      reloaded(w, unassigning, publishing)(IO.unit)
      val on = w.store.transactions.get
      reloaded(w, switchedOff, publishing)(IO.unit)
      val off = w.store.transactions.get
      reloaded(w, unassigning, publishing)(IO.unit)
      assertEquals((off - on, w.store.transactions.get - off, w.installed.size), (1, 2, 1))
    }}
    test(s"a reload whose reconciliation failed publishes the failure, and the next reload reconciles although its configuration is the one already " +
        s"installed; after a reconciliation that failed, a reload to the configuration reconciled before it reconciles too (published ${publishing.toString})") {
      signInWorld(choices = Reconciling) { (w, registry) =>
        assertEquals(sentTo(providerSignIn(w, "people", "gail")), "/#account-sso=pending&provider=people&user=gail")
        val assigning = signedOn(registry, standardSignIn, identities = Vector(assigned("bob", "gail")))
        /** A reload whose installing unit commits and whose reconciliation fails at its first unit. */
        def failing(next: PlaneSnapshot): Either[Throwable, PlaneSnapshot] = {
          w.store.failing.set(w.store.transactions.get + 2)
          try reloaded(w, next, publishing)(IO.unit)._1 finally w.store.failing.set(0)
        }
        val failed = failing(assigning)
        assert(failed.left.exists(_.getMessage == "synthetic storage outage"), s"published: $failed")
        assertEquals(w.installed.size, 0)
        val (published, _) = reloaded(w, assigning, publishing)(IO.unit)
        assert(published.exists(_ eq assigning), "the reload did not publish the configuration it installed")
        assertEquals(told(w.installed), Vector(superseded("gail", "deleted", AtInstallation, "bob")))
        assert(failing(signedOn(registry, standardSignIn, identities = Vector(assigned("bob", "gail"), assigned("bob", "stan")))).isLeft)
        val before = w.store.transactions.get
        reloaded(w, assigning, publishing)(IO.unit)
        assertEquals(w.store.transactions.get - before, 2)
      }
    }
    test(s"a sign-in whose unit of work returned before a reload's installation was remembered is seen and ended by that reload's reconciliation; one " +
        s"that begins while the reconciliation runs is unavailable (published ${publishing.toString})") { signInWorld(choices = Reconciling) { (w, registry) =>
      val assigning = signedOn(registry, standardSignIn, identities = Vector(assigned("bob", "stan")))
      // Stan signs in under the configuration of before while the reload is under way: when its installing unit begins,
      // and again before the unit of work after that one, the first of the reconciliation, when the installation is
      // remembered.
      val (early, late) = (new AtomicReference(Option.empty[Response[IO]]), new AtomicReference(Option.empty[Response[IO]]))
      w.store.beforeTransaction.set(IO.blocking(early.set(Some(providerSignIn(w, "people", "stan")))) *>
        IO(w.store.pauses.put(w.store.transactions.get + 1, IO.blocking(late.set(Some(providerSignIn(w, "people", "stan")))))).void)
      val (published, _) = reloaded(w, assigning, publishing)(IO.unit)
      assert(published.exists(_ eq assigning), "the reload did not publish the configuration it installed")
      val signedIn = early.get.getOrElse(fail("no sign-in ran when the installing unit began"))
      assertEquals(sentTo(signedIn), SignedInStan)
      assertEquals(sessionOf(signedIn).map(presenting(w, _)), Some(Status.Unauthorized))
      assertEquals(late.get.map(refused => (sentTo(refused), sessionOf(refused))), Some(("/#account-sso=unavailable", None)))
      assertEquals(told(w.installed), Vector(superseded("stan", "disabled", AtInstallation, "bob")))
    }}
  }

  for (publishing <- Publishing.values)
    test(s"a unit of the core that read other assignments than those of the configuration last installed is unavailable and leaves nothing, from the " +
        s"installation until the service has published; a reload that changes no assignment refuses no unit (published ${publishing.toString})") { signInWorld() { (w, registry) =>
      val alice = w.login("alice")
      // The reload assigns Stan's identity to the declared user bob. Under the configuration the service still serves it
      // is nobody's, and a rule admits it: a sign-in decided so would make an account beside the declared user.
      val assigning = signedOn(registry, standardSignIn, identities = Vector(assigned("bob", "stan")))
      val (result, (list, signIn)) = reloaded(w, assigning, publishing)(IO.blocking((listing(w, alice), providerSignIn(w, "people", "stan"))))
      assert(result.exists(_ eq assigning), "the reload did not publish the configuration it installed")
      assertEquals(turnedAway(list), TurnedAway)
      assertEquals((sentTo(signIn), sessionOf(signIn)), ("/#account-sso=unavailable", None))
      // Published: the list is served and has no account of the refused sign-in, and the identity signs in its declared user.
      assertEquals(listedUsers(w, alice).contains("stan"), false)
      assertEquals(sentTo(providerSignIn(w, "people", "stan")), "/#account-sso=ok&provider=people&user=bob")
      val renamed = assigning.copy(imperative = assigning.imperative.map(_.copy(issuer = "Renamed")))
      val (_, served) = reloaded(w, renamed, publishing)(IO.blocking(listing(w, alice)._1.status))
      assertEquals(served, Status.Ok)
      // A service that installed nothing has installed no assignment: it serves the list under a configuration that
      // assigns none, and refuses it under one that assigns an identity.
      val uninstalled = new DeclarativeAccountService[PlaneSnapshot](w.store, () => w.snapshot.get, w.runtime, IndexingService.Haystack, Indexing,
        BearerSecretPasswords.Accepted, DeclaredInstallation.Reconciled, AccountLifecycle.Unobserved)
      def listed(s: PlaneSnapshot): Int = {
        w.snapshot.set(s)
        uninstalled.imperativeRequest(s, s.imperative.getOrElse(fail("imperative accounts are off")), "GET", "/admin/users", None, Vector.empty, Some(alice), "client-a")
          .unsafeRunSync().status
      }
      assertEquals((listed(signedOn(registry, standardSignIn)), listed(renamed)), (200, 503))
    }}

  /** Moves the store's clock forward, on a leg whose store has a clock that the leg moves; none on a store whose clock
    * is not the leg's to move. */
  protected def advanceStoreClock: Option[Duration => Unit] = None
  test("the session of a provider sign-in answers the account read; where the leg moves the store's clock, until its end, seven days after the sign-in, and not from then on") { signInWorld() { (w, _) =>
    val secret = sessionOf(providerSignIn(w, "people", "stan")).getOrElse(fail("no session"))
    def account(): (Status, Option[String]) = {
      val (response, body) = w.run(Method.GET, "/api/account/v1", None, (read :+ session(secret))*)
      (response.status, body.hcursor.downField("user").get[String]("id").toOption)
    }
    assertEquals(account(), (Status.Ok, Some("stan")))
    advanceStoreClock.foreach { advance =>
      advance(Duration.ofDays(7).minusSeconds(1))
      assertEquals(account(), (Status.Ok, Some("stan")))
      advance(Duration.ofSeconds(1))
      assertEquals(account(), (Status.Unauthorized, None))
    }
  }}
}

/** BA: the types this stage added print no credential. */
final class AccountPlaneTypesSuite extends munit.FunSuite {
  test("captured credentials, account views and refusals never print a secret, a digest or a password hash") {
    val secret = Secrets.generate()
    val hash = ponygirls.auth.Password.hash("synthetic-types-password".toCharArray)
    val captured = Captured(Authority("alice", "human", "browser"), Presented(secret, true, true))
    val view = AccountView(AccountUser("alice", "human", "Alice", Some("alice"), Some(hash), true, AccountOrigin.Declarative),
      Vector(AccountToken("t", "client", "issued", None, false, Vector("api"))))
    Vector(captured.toString, view.toString, AccountRefused(AccountRefusal.InvalidCredentials).getMessage, captured.authority.toString).foreach { text =>
      Vector(secret, Secrets.digest(secret), hash).foreach(value => assert(!text.contains(value), "a type prints a secret, a digest or a password hash"))
    }
  }
  test("telemetry labels name the shared account endpoints only") {
    assertEquals(AccountPlane.label(Method.GET, "/api/account/v1/indexing"), Some("account/indexing"))
    assertEquals(AccountPlane.label(Method.POST, "/api/account/v1/signup"), Some("account/signup"))
    assertEquals(AccountPlane.label(Method.GET, "/api/account/v1"), None)
    assertEquals(AccountPlane.label(Method.GET, "/api/account/v1/unknown"), None)
    // A provider's name is no part of a label.
    assertEquals(Vector("acme", "people").map(provider => AccountPlane.label(Method.POST, s"/api/account/v1/sso/$provider/start")).distinct, Vector(Some("account/sso/{provider}/start")))
    assertEquals(Vector("acme", "people").map(provider => AccountPlane.label(Method.GET, s"/api/account/v1/sso/$provider/callback")).distinct, Vector(Some("account/sso/{provider}/callback")))
    assertEquals(AccountPlane.label(Method.GET, "/api/account/v1/admin/sign-in"), Some("account/admin/sign-in"))
    assertEquals(AccountPlane.label(Method.GET, "/api/account/v1/sso/acme/start"), None)
  }
}
