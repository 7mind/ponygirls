package ponygirls.auth.http4s

import cats.effect.{Deferred, IO, Resource}
import cats.effect.unsafe.{IORuntime, IORuntimeConfig, Scheduler}
import cats.syntax.all.*
import io.circe.Json
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.concurrent.{ConcurrentLinkedQueue, CountDownLatch, Executors, ThreadFactory}
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicReference}
import org.http4s.{Header, Headers, Method, Request, Response, Status, Uri}
import org.typelevel.ci.CIString
import ponygirls.auth.*
import ponygirls.auth.boundary.*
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
  * credentials in temporary files, a fixed clock and timers that never fire. */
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
  /** Alice: an admin with a password and the configured token `browser`; Bob: a password and the given tokens. */
  private def declare(bobTokens: Vector[DeclaredTokenConfig]): Declared = DeclaredUsers.load(Vector(
      DeclaredUserConfig("alice", "human", "Alice", Vector(DeclaredTokenConfig("browser", write("alice.sha", Secrets.digest(Configured)))),
        Some("alice"), Some(passwordFile), true, true),
      DeclaredUserConfig("bob", "human", "Bob", bobTokens, Some("bob"), Some(passwordFile), true, false)),
    DeclaredIdRules.Haystack, DigestRead.Snapshot, DigestReader.Bounded).fold(r => fail(s"refused: $r"), identity)
  private lazy val declared: Declared = declare(Vector.empty)
  private lazy val switchedOff = PlaneSnapshot(declared.users, declared.directory, None, declared.tokens)
  private lazy val switchedOn = switchedOff.copy(imperative = Some(ImperativeSettings("svc", false, true, false, 10, Duration.ofHours(24), "Service",
    Set.empty, TotpVault.load(Path.of(write("totp.key", Secrets.generate())), "svc"))))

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
    }))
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
      def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = store.issue(users, session, name)
      def revoke(users: Vector[AccountUser], session: AccountCredential, id: String): Unit = store.revoke(users, session, id)
      def imperative(settings: Option[ImperativeSettings], declared: DeclaredDirectory, directory: () => Vector[AccountUser],
          derived: Derived, clock: Clock, record: LifecycleRecord): ImperativeAccounts = store.imperative(settings, declared, directory, derived, clock, record)
      def indexing(service: IndexingService, policy: IndexingPolicy): IndexingPreferences = {
        indexed = true
        store.indexing(service, policy)
      }
    }
  }
  /** What a world varies. */
  private final case class Choices(retryAfterOn503: Boolean, order: SecureAttribute, respond: (Status, Json) => Response[IO],
    codes: Throwable => String, passwords: BearerSecretPasswords)
  private val Defaults = Choices(retryAfterOn503 = true, SecureAttribute.Last, plainJson, failureCode, BearerSecretPasswords.Accepted)

  /** One service and plane over a store, with a fresh credential runtime (limiter windows, gate) on the fixed clock, or
    * on the clock its case moves. `rowWrites` is the leg's count of the writes of imperative user rows. */
  private final class World(storage: AccountStorage, runtime: ImperativeRuntime, choices: Choices, verifications: AtomicInteger, val rowWrites: () => Long) {
    val snapshot = new AtomicReference[PlaneSnapshot](switchedOff)
    val store = new Observed(storage, verifications)
    val events = new ConcurrentLinkedQueue[AccountEvent]
    val ended = new ConcurrentLinkedQueue[String]
    /** The next `endSession` fails. */
    val failEnd = new AtomicBoolean(false)
    val admitted = new AtomicInteger
    val service = new DeclarativeAccountService[PlaneSnapshot](store, () => snapshot.get, runtime, IndexingService.Haystack, Indexing,
      choices.passwords, DeclaredInstallation.Reconciled, AccountLifecycle.Unobserved)
    val plane = new AccountPlane[PlaneSnapshot](service, AccountPlaneSettings[PlaneSnapshot](
      current = () => snapshot.get, origins = _ => Policy, cookies = Cookies, cookieOrder = choices.order, respond = choices.respond,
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
    * (`derived`), and return only when the case releases them. `afterCheck` runs after each check, on its thread. */
  private final class Paced {
    final class Hold(count: Int) {
      private[Paced] val remaining = new AtomicInteger(count)
      val derived = new CountDownLatch(count)
      val release = new CountDownLatch(1)
    }
    private val holds = new java.util.concurrent.ConcurrentHashMap[String, Hold]
    /** The encoded hashes checked against, and the hashes made, each in order. */
    val checked = new ConcurrentLinkedQueue[String]
    val hashed = new ConcurrentLinkedQueue[String]
    val afterCheck = new AtomicReference[String => Unit](_ => ())
    def hold(password: String, count: Int): Hold = {
      val hold = new Hold(count)
      holds.put(password, hold)
      hold
    }
    def releaseAll(): Unit = holds.values.asScala.foreach(_.release.countDown())
    def over(underlying: PasswordHasher): PasswordHasher = new PasswordHasher {
      def hash(chars: Array[Char]): String = {
        val encoded = underlying.hash(chars)
        hashed.add(encoded)
        encoded
      }
      def verify(chars: Array[Char], encoded: String): Boolean = {
        val password = new String(chars)
        val result = underlying.verify(chars, encoded)
        checked.add(encoded)
        Option(holds.get(password)).filter(_.remaining.getAndDecrement() > 0).foreach { hold =>
          hold.derived.countDown()
          hold.release.await()
        }
        afterCheck.get.apply(encoded)
        result
      }
    }
  }
  private def world(choices: Choices = Defaults, gate: Resource[IO, CredentialGate] = CredentialGate.resource, paced: Option[Paced] = None,
      clock: Clock = FrozenTime.clock)(body: World => Unit): Unit = withStorage { (storage, rowWrites) =>
    // A declared sign-in's password is verified by the runtime, outside the store: counted there.
    val verifications = new AtomicInteger
    def hasher(underlying: PasswordHasher): PasswordHasher = paced.fold(underlying)(_.over(underlying))
    val derivations = new PasswordDerivations(hasher(PasswordHasher.Pbkdf2), hasher(counting(verifications)))
    val (runtime, release) = ImperativeRuntime.resource(clock, derivations, gate).allocated.unsafeRunSync()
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
    (1 to AttemptLimiter.RequestsPerAddress).foreach(n => assertEquals(attempt(w, "192.0.2.1", WrongLogin)._1.status, Status.Unauthorized, s"attempt $n"))
    assertEquals(attempt(w, "192.0.2.1", WrongLogin)._1.status, Status.TooManyRequests)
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
      val (turnedAway, body) = attempt(w, "192.0.2.1", RightLogin)
      val verified = w.store.verifications.get
      release.complete(()).unsafeRunSync()
      holder.joinWithNever.unsafeRunSync()
      assertEquals((turnedAway.status, code(body), retryAfter(turnedAway), setCookie(turnedAway).isEmpty),
        (Status.ServiceUnavailable, Some("unavailable"), Some(ImperativeAccountApi.UnavailableRetryAfterSeconds.toString), true))
      assertEquals(verified, 0)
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
        verified <- IO(w.store.verifications.get)
        again <- w.service.login(attempt, "alice", Password, None).attempt
      } yield (first, verified, again)
    }(_ => false).unsafeRunSync().fold(_ => fail("the window refused the first attempt"), identity)
    assert(first.isLeft, "a wrong password signed in")
    assertEquals((again.left.toOption.map(_.getClass.getSimpleName), w.store.verifications.get), (Some("IllegalStateException"), verified))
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
  }
}
