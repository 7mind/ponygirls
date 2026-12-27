package ponygirls.auth

import cats.effect.{Deferred, IO}
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.nio.file.Files
import java.time.{Clock, Duration, Instant, ZoneId, ZoneOffset}
import cats.effect.std.CountDownLatch
import cats.syntax.all.*
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.auth.sso.{IdentityKey, StoredIdentity}

/** The dispatcher over the in-memory imperative store and the shared session store, with an injected clock. */
final class ImperativeAccountApiSuite extends munit.FunSuite {
  import AccountEndpoint as E

  private val password = "synthetic account password"
  private val newPassword = "synthetic replacement password"
  private val wrongPassword = "synthetic wrong password"
  private val secretText = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val otherSecretText = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
  private val start = Instant.parse("2026-01-01T00:00:00Z")
  private val keyDirectory = Files.createTempDirectory("imperative-api-")
  private def loadVault(name: String): TotpVault = {
    val file = keyDirectory.resolve(name)
    Files.writeString(file, Secrets.generate())
    TotpVault.load(file, "api")
  }
  private lazy val vault = loadVault("key")
  /** A key that opens none of the secrets the fixture's vault sealed. */
  private lazy val otherVault = loadVault("other-key")
  private lazy val (sharedGate, closeGate) = CredentialGate.resource.allocated.unsafeRunSync()
  override def afterAll(): Unit = {
    closeGate.unsafeRunSync()
    Files.list(keyDirectory).forEach(Files.delete(_))
    Files.delete(keyDirectory)
  }

  private final class MovableClock(var now: Instant) extends Clock {
    def getZone: ZoneId = ZoneOffset.UTC
    override def withZone(zone: ZoneId): Clock = this
    def instant(): Instant = now
    def advance(by: Duration): Unit = now = now.plus(by)
  }

  private final class Sessions(shared: Accounts, rows: AccountRepository, directory: () => Vector[AccountUser]) extends AccountSessions {
    def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = shared.lockOwners(declarative, imperative)
    def sessionOwner(secret: String): Option[String] = Some(secret).filter(Secrets.canonical).flatMap(value => rows.session(Secrets.digest(value))).map(_.owner)
    def live(session: AccountCredential): Boolean = shared.live(directory(), session.userId, session.tokenId, session.digest)
    def establish(user: AccountUser, replaced: Option[String]): AccountSession =
      shared.establish(directory().filterNot(_.id == user.id) :+ user, user.id, replaced).session
    def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = shared.revokeSessions(userId, keep)
    def revokeTokens(userId: String): Unit = shared.revokeTokens(userId)
    def activated(user: AccountUser): Unit = ()
    def updated(user: AccountUser): Unit = ()
  }

  private final class Fixture(gate: CredentialGate) {
    val clock = new MovableClock(start)
    private val users = new MemoryImperativeUsers
    private val rows = new MemoryAccounts
    private val declaredHash = FastPasswordHasher.hash(password.toCharArray)
    val declared: DeclaredDirectory = DeclaredDirectory(Vector(
      AccountUser("root", "human", "Root", Some("root"), Some(declaredHash), true, AccountOrigin.Declarative),
      AccountUser("dora", "human", "Dora", Some("dora"), Some(declaredHash), true, AccountOrigin.Declarative),
      AccountUser("Robot/%", "agent", "Robot", None, None, false, AccountOrigin.Declarative)), Set("root"))
    var settings: Option[ImperativeSettings] =
      Some(ImperativeSettings("api", true, false, true, 100, Duration.ofHours(24), "Api test", Set.empty, vault))
    /** The transactions of the dispatcher: each unit of work of an operation is one, the units that end for want of a
      * password derivation included. */
    var transactionCount = 0
    /** Every password verification of the imperative core, by the encoded hash it checked against, in order. */
    val derivations = scala.collection.mutable.ArrayBuffer.empty[String]
    /** Every row the imperative core wrote over an existing one, in order. */
    val writes = scala.collection.mutable.ArrayBuffer.empty[StoredImperativeUser]
    private val hasher: PasswordHasher = new PasswordHasher {
      def hash(chars: Array[Char]): String = FastPasswordHasher.hash(chars)
      def verify(chars: Array[Char], encoded: String): Boolean = {
        derivations += encoded
        FastPasswordHasher.verify(chars, encoded)
      }
    }
    private val recorded: ImperativeUserRepository = new ImperativeUserRepository {
      def lockDirectory(): Unit = Fixture.this.users.lockDirectory()
      def users: Vector[StoredImperativeUser] = Fixture.this.users.users
      def user(id: String): Option[StoredImperativeUser] = Fixture.this.users.user(id)
      def insertUser(row: StoredImperativeUser): Unit = Fixture.this.users.insertUser(row)
      def updateUser(row: StoredImperativeUser): Unit = {
        writes += row
        Fixture.this.users.updateUser(row)
      }
      def deleteUser(id: String): Unit = Fixture.this.users.deleteUser(id)
      def enrollments: Vector[StoredEnrollment] = Fixture.this.users.enrollments
      def enrollmentByDigest(digest: String): Option[StoredEnrollment] = Fixture.this.users.enrollmentByDigest(digest)
      def putEnrollment(row: StoredEnrollment): Unit = Fixture.this.users.putEnrollment(row)
      def deleteEnrollment(id: String): Unit = Fixture.this.users.deleteEnrollment(id)
      def deleteExpiredEnrollments(now: Instant): Unit = Fixture.this.users.deleteExpiredEnrollments(now)
      override def identities: Vector[StoredIdentity] = Fixture.this.users.identities
      override def identity(key: IdentityKey): Option[StoredIdentity] = Fixture.this.users.identity(key)
      override def putIdentity(row: StoredIdentity): Unit = Fixture.this.users.putIdentity(row)
      override def deleteIdentity(key: IdentityKey): Unit = Fixture.this.users.deleteIdentity(key)
    }
    def row(name: String): StoredImperativeUser = users.user(name).getOrElse(fail(s"no row for $name"))
    def accounts: Vector[StoredImperativeUser] = users.users
    val replies = scala.collection.mutable.ArrayBuffer.empty[AccountReply]
    val limiter = new AttemptLimiter(AttemptLimiter.Capacity, AttemptLimiter.RequestsPerAddress, clock)
    val api = new ImperativeAccountApi(limiter, gate, new PasswordDerivations(hasher))
    private var addresses = 0
    new Accounts(rows, clock).reconcile(declared.users)

    def transaction[A](work: (ImperativeAccounts, Accounts) => A): A = transaction(Derived.none)(work)
    /** One unit of work, whose core holds the derivations made before it and no hasher. */
    def transaction[A](derived: Derived)(work: (ImperativeAccounts, Accounts) => A): A = rows.transaction(users.transaction {
      val shared = new Accounts(rows, clock)
      lazy val core: ImperativeAccounts = new ImperativeAccounts(recorded, settings, declared, new Sessions(shared, rows, () => core.directory),
        _ => false, derived, clock)
      work(core, shared)
    })
    val transactions: ImperativeTransactions = new ImperativeTransactions {
      // The stores are not thread-safe; a database serializes the same work through its locks.
      def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] = IO(Fixture.this.synchronized {
        transactionCount += 1
        transaction(derived)((core, _) => work(core))
      })
    }
    private val preferences = new MemoryIndexingPreferences
    def indexingTransactions(policy: IndexingPolicy): IndexingAccountTransactions = new IndexingAccountTransactions {
      def run[A](derived: Derived)(work: (ImperativeAccounts, IndexingPreferences) => A): IO[A] =
        transactions.run(derived)(core => preferences.transaction(work(core, preferences.store(IndexingService.Haystack, policy))))
    }
    def indexing(policy: IndexingPolicy, request: AccountRequest): AccountReply =
      record(api.handleIndexing(policy, declared, indexingTransactions(policy), request))
    /** The service's declarative path, with the test hasher in place of PBKDF2: the password is checked before the
      * transaction, as a service's is. */
    val declarative: DeclarativeLogin = (login, secret, previous) => IO {
      val user = declared.users.find(_.login.contains(login)).filter(found => FastPasswordHasher.verify(secret.toCharArray, found.passwordHash.get))
        .getOrElse(throw AccountFailure("unauthorized"))
      transaction((core, shared) => SignedIn(user, shared.establish(core.directory, user.id, previous).session))
    }

    /** A fresh client address per request, so that the per-address windows stay out of the way. */
    def address(): String = {
      addresses += 1
      s"192.0.2.$addresses"
    }
    def credential(secret: String): Option[AccountCredential] = transaction((core, shared) => shared.browser(core.directory, secret))
    def live(secret: String): Boolean = credential(secret).nonEmpty
    def send(request: AccountRequest): AccountReply = record(api.handle(settings, declared, transactions, request))
    def record(reply: IO[AccountReply]): AccountReply = {
      val done = reply.unsafeRunSync()
      replies += done
      done
    }
    def anonymous(method: String, path: String, body: Option[Json]): AccountReply =
      send(AccountRequest(method, path, body, Vector.empty, None, None, address()))
    /** A browser request with the session's cookie and, for a POST, its actor binding. */
    def requestAs(secret: String, method: String, path: String, body: Option[Json]): AccountRequest = {
      val session = credential(secret)
      val actor = if (method == E.Post) session.map(found => AccountJson.actor(found.userId)).toVector else Vector.empty
      AccountRequest(method, path, body, actor, session, Some(secret), address())
    }
    def as(secret: String, method: String, path: String, body: Option[Json]): AccountReply = send(requestAs(secret, method, path, body))
    def login(name: String, secret: String, totp: Option[String], address: String): AccountReply =
      record(api.admitLogin(address)(api.login(_, settings.get, declared, transactions, declarative, AccountRequest(E.Post, "/login",
        json(s"""{"login":"$name","password":"$secret"${totp.fold("")(code => s""","totp":"$code"""")}}"""), Vector.empty, None, None, address))))

    def code: String = Totp.code(Totp.decodeSecret(secretText).get, Totp.stepAt(clock.instant()))
    /** The current code of another secret: a wrong code. */
    def wrongCode: String = Totp.code(Totp.decodeSecret(otherSecretText).get, Totp.stepAt(clock.instant()))
    /** Codes are single use per step: move on before the next one. */
    def tick(): Unit = clock.advance(Duration.ofSeconds(Totp.StepSeconds))
    def signup(name: String, requireTotp: Boolean): AccountReply = {
      val reply = anonymous(E.Post, "/signup", json(s"""{"username":"$name","email":"$name@example.test","password":"$password",""" +
        s""""totpSecret":"$secretText","totpCode":"$code","requireTotp":$requireTotp}"""))
      tick()
      reply
    }
    def rootSession: String = transaction((core, shared) => shared.establish(core.directory, "root", None).session.secret)
  }

  private def json(text: String): Option[Json] = Some(AccountJson.parse(text))
  private val empty = json("{}")
  private def withFixture(body: Fixture => Unit): Unit = body(new Fixture(sharedGate))
  private def code(reply: AccountReply): String = reply.body.hcursor.downField("error").get[String]("code").getOrElse(fail(s"no error in $reply"))
  private def assertError(reply: AccountReply, status: Int, expected: String): Unit = assertEquals((reply.status, code(reply)), (status, expected))
  private def secret(reply: AccountReply): String = reply.cookie match {
    case CookieEffect.Set(value) => value
    case CookieEffect.Keep => fail(s"expected a new session in $reply")
  }
  private def kinds(reply: AccountReply): Vector[String] = reply.events.map(_.kind.text)
  /** What a client receives of a reply: everything but the audit events. */
  private def answer(reply: AccountReply): (Int, Json, CookieEffect, Option[Long]) = (reply.status, reply.body, reply.cookie, reply.retryAfterSeconds)
  /** The parts in which two answers differ, by name and status only: never a body or a cookie. */
  private def differences(obtained: AccountReply, expected: AccountReply): String = Vector(
    Option.when(obtained.status != expected.status)(s"status ${obtained.status} for ${expected.status}"),
    Option.when(obtained.body != expected.body)("the body"),
    Option.when(obtained.cookie != expected.cookie)("the cookie effect"),
    Option.when(obtained.retryAfterSeconds != expected.retryAfterSeconds)(s"Retry-After ${obtained.retryAfterSeconds} for ${expected.retryAfterSeconds}"))
    .flatten.mkString(", ")
  /** The names of the fields in which two stored rows differ; never their values. */
  private def differingFields(pair: (StoredImperativeUser, StoredImperativeUser)): Vector[String] =
    pair._1.productElementNames.zip(pair._1.productIterator.zip(pair._2.productIterator)).collect { case (field, (a, b)) if a != b => field }.toVector
  private def assertSameAnswer(obtained: AccountReply, expected: AccountReply, clue: String): Unit =
    assert(answer(obtained) == answer(expected), s"$clue: ${differences(obtained, expected)} differ")
  /** The hashes a sign-in was verified against, named; never an encoded digest. */
  private def named(derived: Vector[String], accountHash: String): String =
    derived.map(hash => if (hash == Password.dummyHash) "the dummy hash" else if (hash == accountHash) "the account's hash" else "another hash")
      .mkString(s"${derived.size} derivations (", ", ", ")")
  /** What a sign-in may write: the three counters and the last accepted step. */
  private def written(row: StoredImperativeUser): (FailureCounter, FailureCounter, FailureCounter, Long) =
    (row.passwordFailures, row.totpFailures, row.recoveryFailures, row.totpLastStep)
  /** Ten wrong passwords of `name`, each from a fresh client: its password lock holds for a minute from now. */
  private def lockPassword(fixture: Fixture, name: String): Unit =
    (1 to LockSchedule.Password.threshold).foreach(_ => assertError(fixture.login(name, wrongPassword, None, fixture.address()), 401, "unauthorized"))
  private val enrollmentId = "enrollment-0f8e2a6c-2b1d-4c3e-9f00-5a6b7c8d9e0f"
  private val parameters: Map[String, String] = Map(AccountEndpoint.Username -> "alice", AccountEndpoint.Enrollment -> enrollmentId)
  private val concrete: Map[AccountEndpoint, String] = AccountEndpoint.values.map(endpoint =>
    endpoint -> endpoint.segments.map(segment => parameters.getOrElse(segment, segment)).mkString("/", "/", "")).toMap

  test("routing table: every endpoint by method and path; anything else, and everything with the master switch off, is not-found") {
    AccountEndpoint.values.foreach { endpoint =>
      val expectedId = endpoint.segments.collectFirst(parameters)
      assertEquals(ImperativeAccountApi.route(endpoint.method, concrete(endpoint)), Some(AccountRoute(endpoint, expectedId)), endpoint.toString)
    }
    assertEquals(AccountEndpoint.values.map(endpoint => (endpoint.method, endpoint.label)).distinct.length, AccountEndpoint.values.length)
    for ((method, path) <- Vector(E.Get -> "/signup", E.Post -> "/policy", E.Post -> "/login", E.Get -> "", E.Get -> "/", E.Post -> "/tokens",
        E.Get -> "/policy/", E.Post -> "/admin/users//approve", E.Post -> "/admin/users/a b/approve", E.Post -> "/admin/users/alice/delete", E.Post -> "/admin/users/Alice/approve",
        E.Post -> "/admin/users/alice@example.test/admin", E.Post -> s"/admin/users/$enrollmentId/approve", E.Post -> "/admin/enrollments/alice/revoke",
        E.Post -> s"/admin/enrollments/${enrollmentId.toUpperCase}/revoke",
        E.Get -> "policy", "PUT" -> "/profile/email", E.Get -> "/admin/users/alice"))
      assertEquals(ImperativeAccountApi.route(method, path), None, s"$method $path")
    withFixture { fixture =>
      assertError(fixture.anonymous(E.Get, "/unknown", None), 404, "not-found")
      fixture.settings = None
      val root = fixture.rootSession
      AccountEndpoint.values.foreach { endpoint =>
        assertError(fixture.as(root, endpoint.method, concrete(endpoint), Option.when(endpoint.method == E.Post)(Json.obj())), 404, "not-found")
      }
      assertEquals(fixture.transactionCount, 0)
    }
  }

  test("availability: signup and invitation issuance follow their flags; resets and the shared enrollment paths follow the master switch") {
    withFixture { fixture =>
      val alice = secret(fixture.signup("alice", false))
      fixture.settings = fixture.settings.map(_.copy(signup = false, enrollment = false))
      val root = fixture.rootSession
      val before = fixture.transactionCount
      assertError(fixture.signup("bob", false), 404, "not-found")
      assertError(fixture.as(root, E.Post, "/admin/enrollments", json("""{"username":"carol"}""")), 404, "not-found")
      assertEquals(fixture.transactionCount, before)
      val reset = fixture.as(root, E.Post, "/admin/users/alice/reset", json(s"""{"currentPassword":"$password"}"""))
      assertEquals(reset.status, 200)
      val resetCode = reset.body.hcursor.get[String]("code").toOption.get
      assertEquals(fixture.anonymous(E.Post, "/enrollments/inspect", json(s"""{"code":"$resetCode"}""")).body.hcursor.get[String]("kind"), Right("reset"))
      assertEquals(fixture.as(root, E.Get, "/admin/enrollments", None).body.hcursor.downField("enrollments").downArray.get[String]("kind"), Right("reset"))
      assertEquals(fixture.as(alice, E.Get, "/policy", None).body.hcursor.get[Boolean]("reset"), Right(true))
    }
  }

  test("strict decoding: unknown members, wrong types, oversized values and unexpected or missing bodies are invalid") {
    withFixture { fixture =>
      val valid = s""""username":"alice","email":"alice@example.test","password":"$password","totpSecret":"$secretText","totpCode":"000000""""
      val longEmail = "a" * (ImperativePolicy.EmailMaximumLength - "@example.test".length + 1) + "@example.test"
      for (body <- Vector(s"""{$valid,"requireTotp":false,"admin":true}""", s"""{$valid,"requireTotp":"false"}""", s"""{$valid}""",
          s"""{$valid,"requireTotp":false}""".replace("alice@example.test", longEmail), "[]"))
        assertError(fixture.anonymous(E.Post, "/signup", json(body)), 400, "invalid")
      assertError(fixture.anonymous(E.Post, "/recover", None), 400, "invalid")
      assertError(fixture.anonymous(E.Get, "/policy", empty), 400, "invalid")
      assertError(fixture.anonymous(E.Post, "/enrollments/inspect", json("""{"code":7}""")), 400, "invalid")
      assertError(fixture.login("alice", password, Some("1234567"), fixture.address()), 400, "invalid")
      assertEquals(fixture.transactionCount, 0)
    }
  }

  test("the five existing endpoints keep byte-identical shapes and error codes") {
    val user = AccountUser("ops", "human", "Operations", Some("dora"), None, true, AccountOrigin.Declarative)
    val actor = AccountJson.actor("ops")
    val token = AccountToken("issued-1", "CLI", "issued", Some("2026-01-01T00:00:00Z"), false, Vector("api"))
    assertEquals(AccountJson.user(user).noSpaces, s"""{"id":"ops","login":"dora","displayName":"Operations","actor":"$actor"}""")
    assertEquals(AccountJson.account(user, Vector(token, token.copy(id = "configured", source = "configured", createdAt = None, revoked = true)), Vector("api")).noSpaces,
      s"""{"user":{"id":"ops","login":"dora","displayName":"Operations","actor":"$actor"},"tokens":[""" +
        """{"id":"issued-1","name":"CLI","source":"issued","createdAt":"2026-01-01T00:00:00Z","revoked":false,"scopes":["api"]},""" +
        """{"id":"configured","name":"CLI","source":"configured","createdAt":null,"revoked":true,"scopes":["api"]}],"scopes":["api"]}""")
    assertEquals(AccountJson.issued(AccountIssued(token, "secret-text")).noSpaces,
      """{"token":{"id":"issued-1","name":"CLI","source":"issued","createdAt":"2026-01-01T00:00:00Z","revoked":false,"scopes":["api"]},"secret":"secret-text"}""")
    for (code <- Vector("invalid", "unauthorized", "forbidden", "not-found", "conflict", "rate-limited", "too-large", "unavailable"))
      assertEquals(AccountJson.failure(code).noSpaces, s"""{"error":{"code":"$code","message":"${code.replace('-', ' ')}"}}""")
    assertEquals(AccountJson.failure("SELECT secret").noSpaces, """{"error":{"code":"unavailable","message":"unavailable"}}""")
    assertEquals(AccountJson.decodeLogin(json("""{"login":"dora","password":"pw"}""").get), ("dora", "pw"))
    assertEquals(intercept[AccountFailure](AccountJson.decodeLogin(json("""{"login":"dora","password":"pw","totp":"123456"}""").get)).code, "invalid")
  }

  test("policy and profile have the members the web client validates, including reset") {
    withFixture { fixture =>
      val alice = secret(fixture.signup("alice", true))
      assertEquals(fixture.anonymous(E.Get, "/policy", None).body.noSpaces,
        """{"signup":true,"approval":false,"enrollment":true,"reset":true,"issuer":"Api test","username":{"pattern":"^[a-z][a-z0-9_-]{2,31}$"},""" +
          """"password":{"minLength":12,"maxLength":1024},"totp":{"algorithm":"SHA1","digits":6,"period":30,"secretBytes":20}}""")
      assertEquals(fixture.as(alice, E.Get, "/profile", None).body.noSpaces,
        s"""{"user":{"id":"alice","login":"alice","displayName":"alice","actor":"${AccountJson.actor("alice")}"},"source":"imperative",""" +
          """"admin":false,"email":"alice@example.test","totp":{"required":true,"state":"ok"},""" +
          """"manage":{"email":true,"password":true,"totp":true,"users":false,"enrollment":false,"reset":false}}""")
      fixture.settings = fixture.settings.map(_.copy(enrollment = false))
      assertEquals(fixture.as(fixture.rootSession, E.Get, "/profile", None).body.noSpaces,
        s"""{"user":{"id":"root","login":"root","displayName":"Root","actor":"${AccountJson.actor("root")}"},"source":"declarative",""" +
          """"admin":true,"email":null,"totp":{"required":false,"state":"none"},""" +
          """"manage":{"email":false,"password":false,"totp":false,"users":true,"enrollment":false,"reset":true}}""")
    }
  }

  test("login: totp-required, pending-approval; the tenth failure answers as the first, with a lock event; a locked account answers as an unknown one; " +
    "declared logins keep their path") {
    withFixture { fixture =>
      fixture.signup("alice", true)
      assertError(fixture.login("alice", password, None, fixture.address()), 401, "totp-required")
      val signedIn = fixture.login("Alice", password, Some(fixture.code), fixture.address())
      assertEquals((signedIn.status, signedIn.body.hcursor.downField("user").get[String]("id")), (200, Right("alice")))
      assert(fixture.live(secret(signedIn)))
      val failures = (1 to 10).map(_ => fixture.login("alice", wrongPassword, None, fixture.address()))
      assert(failures.forall(reply => reply.status == 401 && code(reply) == "unauthorized"))
      failures.zipWithIndex.foreach((reply, n) => assertSameAnswer(reply, failures.head, s"failure ${n + 1} against the first"))
      assertEquals(failures.last.events.map(_.fields), Vector(Vector("event" -> "account.locked", "target" -> "alice", "outcome" -> "password",
        "clientAddress" -> failures.last.events.head.clientAddress)))
      val locked = fixture.login("alice", password, None, fixture.address())
      assertSameAnswer(locked, fixture.login("nobody", password, None, fixture.address()), "a locked account without a code against an unknown name")
      assertEquals(locked.events, Vector.empty)
      assertEquals(locked.retryAfterSeconds, None)

      fixture.settings = fixture.settings.map(_.copy(requireApproval = true))
      fixture.signup("bob", false)
      assertError(fixture.login("bob", wrongPassword, None, fixture.address()), 401, "unauthorized")
      assertError(fixture.login("bob", password, None, fixture.address()), 403, "pending-approval")
      assertError(fixture.login("nobody", password, None, fixture.address()), 401, "unauthorized")

      val before = fixture.transactionCount
      val declared = fixture.login("root", password, Some("123456"), fixture.address())
      assertEquals((declared.status, fixture.transactionCount), (200, before))
      assert(fixture.live(secret(declared)))
      assertError(fixture.login("root", wrongPassword, None, fixture.address()), 401, "unauthorized")
      val address = fixture.address()
      (1 to AttemptLimiter.RequestsPerAddress).foreach(_ => fixture.login("nobody", wrongPassword, None, address))
      assertError(fixture.login("root", password, None, address), 429, "rate-limited")
    }
  }

  test("while the password lock holds, every sign-in answers as an unknown account does after one derivation; with a code it writes the row exactly " +
    "once, without one not at all, and that write is the complete expected row, no other row changing") {
    withFixture { fixture =>
      fixture.signup("alice", true)
      fixture.signup("carol", true)
      (1 to LockSchedule.Totp.threshold).foreach(_ => assertError(fixture.login("carol", password, Some(fixture.wrongCode), fixture.address()), 401, "unauthorized"))
      Vector("alice", "carol").foreach(name => lockPassword(fixture, name))
      // A later instant than the last write's, so that a row written below differs from the stored one at least in its time.
      fixture.clock.advance(Duration.ofSeconds(1))
      /** The reply, the hashes verified against and the rows written by one sign-in from a fresh client. */
      def attempt(name: String, secret: String, totp: Option[String]): (AccountReply, Vector[String], Vector[StoredImperativeUser]) = {
        val (derived, stored) = (fixture.derivations.size, fixture.writes.size)
        val reply = fixture.login(name, secret, totp, fixture.address())
        (reply, fixture.derivations.drop(derived).toVector, fixture.writes.drop(stored).toVector)
      }
      def unknown(secret: String, totp: Option[String]): AccountReply = {
        val (reply, derived, stored) = attempt("nobody", secret, totp)
        assert(derived == Vector(Password.dummyHash) && stored.isEmpty, s"the unknown name: ${named(derived, Password.dummyHash)}, ${stored.size} rows written")
        reply
      }
      val at = fixture.clock.instant()
      /** After an attempt of `name`, written as `expected` gives it (none: no write): the rows written are exactly that
        * one complete row, the stored row is it (or the row before), and no other account's row changed. Only field
        * names are reported. */
      def wrote(what: String, name: String, stored: Vector[StoredImperativeUser], before: Vector[StoredImperativeUser],
        expected: StoredImperativeUser => Option[StoredImperativeUser]): Unit = {
        val previous = before.find(_.id == name).getOrElse(fail(s"$what: no row before"))
        val wanted = expected(previous).toVector
        assert(stored.size == wanted.size && stored.zip(wanted).forall(_ == _),
          s"$what: ${stored.size} rows written, ${wanted.size} expected; differing fields: ${stored.zip(wanted).flatMap(differingFields).mkString(",")}")
        val after = fixture.accounts
        val current = after.find(_.id == name).getOrElse(fail(s"$what: no row after"))
        val expectedNow = wanted.headOption.getOrElse(previous)
        assert(current == expectedNow, s"$what: the stored row differs in ${differingFields((current, expectedNow)).mkString(",")}")
        val others = (after.filterNot(_.id == name).sortBy(_.id), before.filterNot(_.id == name).sortBy(_.id))
        assert(others._1 == others._2, s"$what: another account's row changed: ${others._1.zip(others._2).filter(_ != _).map(_._1.id).mkString(",")}")
      }
      /** A refused sign-in of `name`, whose one derivation was against `dummy` or the account's hash. */
      def refused(what: String, name: String, secret: String, totp: Option[String], dummy: Boolean)(
        expected: StoredImperativeUser => Option[StoredImperativeUser]): Unit = {
        val accountHash = fixture.row(name).passwordHash
        val before = fixture.accounts
        val (reply, derived, stored) = attempt(name, secret, totp)
        assertSameAnswer(reply, unknown(secret, totp), what)
        assert(derived == Vector(if (dummy) Password.dummyHash else accountHash), s"$what: ${named(derived, accountHash)}")
        wrote(what, name, stored, before, expected)
      }
      val code = fixture.code
      val unchanged: StoredImperativeUser => Option[StoredImperativeUser] = row => Some(row.copy(updatedAt = at))
      refused("no code, the right password", "alice", password, None, dummy = true)(_ => None)
      refused("no code, a wrong password", "alice", wrongPassword, None, dummy = true)(_ => None)
      refused("the code counter locked, the right password", "carol", password, Some(code), dummy = true)(unchanged)
      refused("the code counter locked, a wrong password", "carol", wrongPassword, Some(code), dummy = true)(unchanged)
      refused("the code counter locked, a wrong code", "carol", password, Some(fixture.wrongCode), dummy = true)(unchanged)
      val sealedBy = fixture.settings
      fixture.settings = fixture.settings.map(_.copy(vault = otherVault))
      refused("the secret cannot be opened", "alice", password, Some(code), dummy = true)(unchanged)
      fixture.settings = sealedBy
      refused("a wrong password, a wrong code", "alice", wrongPassword, Some(fixture.wrongCode), dummy = false)(unchanged)
      refused("the right password, a wrong code", "alice", password, Some(fixture.wrongCode), dummy = false)(row =>
        Some(row.copy(totpFailures = FailureCounter(1, Some(at)), updatedAt = at)))
      refused("a wrong password, a valid code", "alice", wrongPassword, Some(code), dummy = false)(row =>
        Some(row.copy(totpFailures = FailureCounter(2, Some(at)), updatedAt = at)))
      val aliceHash = fixture.row("alice").passwordHash
      val before = fixture.accounts
      val (accepted, derived, stored) = attempt("alice", password, Some(code))
      assertEquals((accepted.status, accepted.body.hcursor.downField("user").get[String]("id")), (200, Right("alice")))
      assert(derived == Vector(aliceHash), s"the accepted sign-in: ${named(derived, aliceHash)}")
      assert(fixture.live(secret(accepted)))
      wrote("both right", "alice", stored, before, row =>
        Some(row.copy(passwordFailures = FailureCounter.Clear, totpLastStep = Totp.stepAt(at), updatedAt = at)))
    }
  }

  test("while the password lock holds, five right passwords with wrong codes lock the code counter with one audit event; every attempt with a code, " +
    "before and after, costs one derivation and one write, and no reply shows the lock") {
    withFixture { fixture =>
      fixture.signup("alice", true)
      lockPassword(fixture, "alice")
      val aliceHash = fixture.row("alice").passwordHash
      def attempt(secret: String, totp: String, what: String): AccountReply = {
        val (derivedBefore, storedBefore) = (fixture.derivations.size, fixture.writes.size)
        val reply = fixture.login("alice", secret, Some(totp), fixture.address())
        val (derived, stored) = (fixture.derivations.drop(derivedBefore).toVector, fixture.writes.size - storedBefore)
        assert(derived.size == 1 && stored == 1, s"$what: ${named(derived, aliceHash)}, $stored rows written")
        assertSameAnswer(reply, fixture.login("nobody", secret, Some(totp), fixture.address()), what)
        reply
      }
      val locking = (1 to LockSchedule.Totp.threshold).map(n => attempt(password, fixture.wrongCode, s"the right password with a wrong code, attempt $n"))
      assertEquals(locking.map(_.events.map(event => (event.kind, event.target, event.outcome))),
        Vector.fill(LockSchedule.Totp.threshold - 1)(Vector.empty) :+ Vector((AccountEventKind.Locked, Some("alice"), Some(FailurePath.Totp.text))))
      val after = Vector(attempt(password, fixture.code, "code counter locked: the right password, a valid code"),
        attempt(wrongPassword, fixture.code, "code counter locked: a wrong password, a valid code"),
        attempt(password, fixture.wrongCode, "code counter locked: the right password, a wrong code"),
        attempt(wrongPassword, fixture.wrongCode, "code counter locked: a wrong password, a wrong code"))
      assertEquals(after.map(_.events), Vector.fill(after.size)(Vector.empty))
      assertEquals(written(fixture.row("alice"))._2, FailureCounter(LockSchedule.Totp.threshold, Some(fixture.clock.instant())))
    }
  }

  test("without a lock on the password, the code counter's lock answers at the second step rate-limited with its Retry-After") {
    withFixture { fixture =>
      fixture.signup("alice", true)
      (1 to LockSchedule.Totp.threshold).foreach(_ => assertError(fixture.login("alice", password, Some(fixture.wrongCode), fixture.address()), 401, "unauthorized"))
      val limited = fixture.login("alice", password, Some(fixture.code), fixture.address())
      assertError(limited, 429, "rate-limited")
      assertEquals(limited.retryAfterSeconds, Some(LockSchedule.Totp.base.getSeconds))
    }
  }

  test("recovery while its lock holds answers as an unknown account's recovery, without Retry-After, and writes nothing; once the lock ends the right code recovers") {
    withFixture { fixture =>
      fixture.signup("alice", false)
      def recover(name: String, totp: String): AccountReply =
        fixture.anonymous(E.Post, "/recover", json(s"""{"username":"$name","totp":"$totp","password":"$newPassword"}"""))
      (1 to LockSchedule.Recovery.threshold).foreach(_ => assertError(recover("alice", fixture.wrongCode), 401, "unauthorized"))
      val stored = fixture.writes.size
      val locked = recover("alice", fixture.code)
      assertSameAnswer(locked, recover("nobody", fixture.code), "a locked recovery against an unknown name's")
      assertEquals(locked.retryAfterSeconds, None)
      fixture.clock.advance(LockSchedule.Recovery.base.minusSeconds(1))
      assertSameAnswer(recover("alice", fixture.code), recover("nobody", fixture.code), "a locked recovery a second before the lock ends")
      assertEquals(fixture.writes.size, stored)
      fixture.clock.advance(Duration.ofSeconds(1))
      val recovered = recover("alice", fixture.code)
      assertEquals((recovered.status, kinds(recovered)), (200, Vector("account.recovery.succeeded")))
      assert(fixture.live(secret(recovered)))
    }
  }

  test("a signed-in caller's proofs keep rate-limited with Retry-After during their locks: the current password during the password lock, a code during the code lock") {
    withFixture { fixture =>
      val alice = secret(fixture.signup("alice", false))
      lockPassword(fixture, "alice")
      val changed = fixture.as(alice, E.Post, "/profile/password", json(s"""{"currentPassword":"$password","newPassword":"$newPassword"}"""))
      assertError(changed, 429, "rate-limited")
      assertEquals(changed.retryAfterSeconds, Some(LockSchedule.Password.base.getSeconds))
      def required(totp: String): AccountReply = fixture.as(alice, E.Post, "/profile/totp-required", json(s"""{"required":false,"totp":"$totp"}"""))
      (1 to LockSchedule.Totp.threshold).foreach(_ => assertError(required(fixture.wrongCode), 403, "proof-rejected"))
      val limited = required(fixture.code)
      assertError(limited, 429, "rate-limited")
      assertEquals(limited.retryAfterSeconds, Some(LockSchedule.Totp.base.getSeconds))
    }
  }

  test("through the bracket the services use around login, a body without its fields answers 400 and keeps its slot") {
    withFixture { fixture =>
      val address = fixture.address()
      val malformed = fixture.record(fixture.api.admitLogin(address)(fixture.api.login(_, fixture.settings.get, fixture.declared, fixture.transactions,
        fixture.declarative, AccountRequest(E.Post, "/login", json("""{"login":"alice"}"""), Vector.empty, None, None, address))))
      assertError(malformed, 400, "invalid")
      (1 until AttemptLimiter.RequestsPerAddress).foreach(_ => assertError(fixture.login("nobody", wrongPassword, None, address), 401, "unauthorized"))
      assertError(fixture.login("nobody", password, None, address), 429, "rate-limited")
    }
  }

  test("an admission is used once: a second login with it is refused before any transaction") {
    withFixture { fixture =>
      val address = fixture.address()
      def login(attempt: LoginAttempt): IO[AccountReply] = fixture.api.login(attempt, fixture.settings.get, fixture.declared, fixture.transactions,
        fixture.declarative, AccountRequest(E.Post, "/login", json(s"""{"login":"nobody","password":"$password"}"""), Vector.empty, None, None, address))
      var second = Option.empty[Either[Throwable, AccountReply]]
      var transactionsBetween = -1
      val first = fixture.api.admitLogin(address) { attempt =>
        login(attempt).flatMap { reply =>
          val before = fixture.transactionCount
          login(attempt).attempt.map { again =>
            second = Some(again)
            transactionsBetween = fixture.transactionCount - before
            reply
          }
        }
      }.unsafeRunSync()
      assertError(first, 401, "unauthorized")
      assertEquals((second.flatMap(_.left.toOption).map(_.getClass.getSimpleName), transactionsBetween), (Some("IllegalStateException"), 0))
    }
  }

  test("signup answers 202 without a cookie in approval mode and 200 with a session otherwise") {
    withFixture { fixture =>
      val active = fixture.signup("alice", false)
      assertEquals((active.status, active.body.hcursor.get[String]("status")), (200, Right("active")))
      assertEquals(active.body.hcursor.downField("user").get[String]("id"), Right("alice"))
      assert(fixture.live(secret(active)))
      fixture.settings = fixture.settings.map(_.copy(requireApproval = true))
      val pending = fixture.signup("bob", false)
      assertEquals((pending.status, pending.body.noSpaces, pending.cookie), (202, """{"status":"pending"}""", CookieEffect.Keep))
      assertEquals(pending.events.map(event => (event.kind, event.target, event.outcome)),
        Vector((AccountEventKind.Signup, Some("bob"), Some("pending"))))
      assertError(fixture.signup("bob", false), 409, "username-unavailable")
    }
  }

  test("redeem, recover and password change replace the session cookie; audit events carry only allowlisted fields and no secrets") {
    withFixture { fixture =>
      val root = fixture.rootSession
      val issued = fixture.as(root, E.Post, "/admin/enrollments", json("""{"username":"carol"}"""))
      val invitation = issued.body.hcursor.get[String]("code").toOption.get
      assertEquals(issued.body.hcursor.downField("enrollment").get[String]("kind"), Right("invite"))
      assertEquals(fixture.anonymous(E.Post, "/enrollments/inspect", json(s"""{"code":"$invitation"}""")).body.hcursor.get[String]("username"), Right("carol"))
      val redeemed = fixture.anonymous(E.Post, "/enrollments/redeem", json(s"""{"code":"$invitation","email":"carol@example.test",""" +
        s""""password":"$password","totpSecret":"$secretText","totpCode":"${fixture.code}","requireTotp":false}"""))
      assertEquals((redeemed.status, kinds(redeemed)), (200, Vector("account.enrollment.redeemed")))
      val first = secret(redeemed)
      fixture.tick()
      val recovered = fixture.anonymous(E.Post, "/recover", json(s"""{"username":"carol","totp":"${fixture.code}","password":"$newPassword"}"""))
      assertEquals((recovered.status, kinds(recovered)), (200, Vector("account.recovery.succeeded")))
      val second = secret(recovered)
      assert(!fixture.live(first) && fixture.live(second))
      val changed = fixture.as(second, E.Post, "/profile/password", json(s"""{"currentPassword":"$newPassword","newPassword":"$password"}"""))
      assertEquals((changed.status, changed.body.noSpaces, kinds(changed)), (200, """{"ok":true}""", Vector("account.password.changed")))
      assert(!fixture.live(second) && fixture.live(secret(changed)))
      val email = fixture.as(secret(changed), E.Post, "/profile/email", json("""{"email":"carol@elsewhere.test"}"""))
      assertEquals((email.cookie, kinds(email)), (CookieEffect.Keep, Vector("account.email.changed")))
      val rejected = fixture.anonymous(E.Post, "/recover", json(s"""{"username":"carol","totp":"000000","password":"$newPassword"}"""))
      assertEquals((rejected.status, kinds(rejected)), (401, Vector("account.recovery.rejected")))

      val events = fixture.replies.flatMap(_.events).toVector
      assert(events.size >= 5, events)
      val secrets = Vector(password, newPassword, invitation, secretText, "carol@example.test", "carol@elsewhere.test", first, second, root)
      events.foreach { event =>
        assert(event.fields.map(_._1).forall(AccountEvent.Allowlist.contains), event)
        assert(!event.fields.exists { case (_, value) => secrets.exists(value.contains) }, event)
      }
    }
  }

  test("authenticated mutations require a browser session and exactly one actor header naming its owner") {
    withFixture { fixture =>
      val alice = secret(fixture.signup("alice", false))
      val session = fixture.credential(alice)
      def change(actor: Vector[String], session: Option[AccountCredential]): AccountReply =
        fixture.send(AccountRequest(E.Post, "/profile/email", json("""{"email":"a@example.test"}"""), actor, session, Some(alice), fixture.address()))
      assertError(change(Vector(AccountJson.actor("alice")), None), 401, "unauthorized")
      assertError(change(Vector.empty, session), 400, "invalid")
      assertError(change(Vector.fill(2)(AccountJson.actor("alice")), session), 400, "invalid")
      assertError(change(Vector(AccountJson.actor("root")), session), 409, "conflict")
      assertEquals(change(Vector(AccountJson.actor("alice")), session).status, 200)
      assertEquals(fixture.send(AccountRequest(E.Get, "/profile", None, Vector.empty, session, Some(alice), fixture.address())).status, 200)
      assertError(fixture.as(alice, E.Get, "/admin/users", None), 403, "forbidden")
    }
  }

  test("indexing profile honors the directional flags, allows resetting an exception, and audits only changed choices") {
    withFixture { f =>
      f.settings = None
      val root = f.rootSession
      val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = false, allowOptOut = true)
      def index(method: String, input: Option[Json]): AccountReply = f.indexing(policy, f.requestAs(root, method, "/indexing", input))
      def expected(enabled: Boolean, choice: String): Json = json(s"""{"userId":"root","admin":true,"defaultEnabled":true,"allowOptIn":false,
        "allowOptOut":true,"enabled":$enabled,"choice":"$choice","override":"inherit"}""").get
      assertEquals(index(E.Get, None).body, expected(true, "inherit"))
      assertError(index(E.Post, json("""{"choice":"enabled"}""")), 403, "forbidden")
      val off = index(E.Post, json("""{"choice":"disabled"}"""))
      assertEquals((off.status, off.body, off.cookie), (200, expected(false, "disabled"), CookieEffect.Keep))
      assertEquals(off.events.map(event => (event.kind, event.actor, event.target, event.outcome)),
        Vector((AccountEventKind.IndexingChoiceChanged, Some("root"), Some("root"), Some("disabled"))))
      assertEquals(index(E.Post, json("""{"choice":"disabled"}""")).events, Vector.empty)
      val reset = index(E.Post, json("""{"choice":"inherit"}"""))
      assertEquals((reset.status, reset.body, reset.events.map(_.outcome)), (200, expected(true, "inherit"), Vector(Some("inherit"))))
      assertEquals(index(E.Post, json("""{"choice":"inherit"}""")).events, Vector.empty)
      assertError(index(E.Get, empty), 400, "invalid")
      assertError(index(E.Post, None), 400, "invalid")
      Vector("{}", "[]", """{"choice":true}""", """{"choice":" Disable "}""",
        """{"choice":"disabled","userId":"dora"}""", """{"choice":"disabled","currentPassword":"not requested"}""").foreach { invalid =>
        assertError(index(E.Post, json(invalid)), 400, "invalid")
      }
      val post = f.requestAs(root, E.Post, "/indexing", json("""{"choice":"disabled"}"""))
      assertError(f.indexing(policy, post.copy(actor = Vector(AccountJson.actor("dora")))), 409, "conflict")
      assertError(f.indexing(policy, post.copy(actor = post.actor ++ post.actor)), 400, "invalid")
      assertError(f.indexing(policy, post.copy(session = None)), 401, "unauthorized")
      assertError(f.indexing(policy, post.copy(session = post.session.map(_.copy(browser = false)))), 403, "forbidden")
      assertError(f.indexing(policy, post.copy(path = "/indexing/")), 404, "not-found")
      assertEquals(index(E.Get, None).body, expected(true, "inherit"))
    }
  }

  test("indexing administration includes configured agents and inactive owners, but not pending applications or stale administrators") {
    withFixture { f =>
      val root = f.rootSession
      val alice = secret(f.signup("alice", false))
      f.signup("carol", false)
      f.settings = f.settings.map(_.copy(requireApproval = true))
      assertEquals(f.signup("pending", false).status, 202)
      assertEquals(f.as(root, E.Post, "/admin/users/carol/enabled", json("""{"enabled":false}""")).status, 200)
      val stale = f.requestAs(alice, E.Get, "/indexing", None)
      val policy = IndexingPolicy(defaultEnabled = false, allowOptIn = true, allowOptOut = false)
      val disabledByDefault = policy.copy(allowOptIn = false)
      def users(owner: String): AccountReply = f.indexing(policy, f.requestAs(owner, E.Get, "/admin/indexing", None))
      def change(id: String, overrideChoice: String, current: String = password): AccountReply =
        f.indexing(disabledByDefault, f.requestAs(root, E.Post, "/admin/indexing", Some(Json.obj(
          "userId" -> Json.fromString(id), "override" -> Json.fromString(overrideChoice), "currentPassword" -> Json.fromString(current)))))
      assertError(users(alice), 403, "forbidden")
      assertEquals(f.indexing(policy, f.requestAs(alice, E.Post, "/indexing", json("""{"choice":"enabled"}"""))).status, 200)
      assertError(f.indexing(policy, f.requestAs(alice, E.Post, "/indexing", json("""{"choice":"disabled"}"""))), 403, "forbidden")
      f.settings = None
      assertError(f.indexing(policy, stale), 401, "unauthorized")
      assertError(f.as(root, E.Get, "/admin/users", None), 404, "not-found")
      val listed = users(root).body.hcursor.get[Vector[Json]]("users").toOption.get
      assertEquals(listed.flatMap(_.hcursor.get[String]("userId").toOption), Vector("root", "dora", "Robot/%", "alice", "carol"))
      val robot = listed.find(_.hcursor.get[String]("userId") == Right("Robot/%")).get
      assertEquals(robot, json("""{"userId":"Robot/%","displayName":"Robot","defaultEnabled":false,"enabled":false,"choice":"inherit","override":"inherit"}""").get)
      assertError(change("robot/%", "enabled"), 404, "not-found")
      assertError(change("pending", "enabled"), 404, "not-found")
      assertError(change("nobody\u0000", "enabled"), 404, "not-found")
      val report = change("alice", "disabled")
      assertEquals((report.status, report.body, report.events.map(event => (event.kind, event.target, event.outcome))),
        (200, Json.obj("ok" -> Json.True), Vector((AccountEventKind.IndexingOverrideChanged, Some("alice"), Some("disabled")))))
      assertEquals(change("alice", "disabled").events, Vector.empty)
      assertEquals(change("carol", "enabled").status, 200)
      assertEquals(change("Robot/%", "enabled").status, 200)
      val forced = change("root", "enabled")
      assertEquals(forced.status, 200, "an admin can manage their own indexing with a current password")
      assertError(f.indexing(policy, f.requestAs(root, E.Post, "/indexing", json("""{"choice":"inherit"}"""))), 403, "forbidden")
      val proven = (1 to AttemptLimiter.ProofFailuresPerActor).map(_ => change("alice", "inherit", wrongPassword))
      proven.foreach { bad =>
        assertError(bad, 403, "proof-rejected")
        assertEquals(bad.events.map(_.kind), Vector(AccountEventKind.ProofRejected))
        assert(!bad.events.flatMap(_.fields.map(_._2)).contains(wrongPassword))
      }
      val limited = change("alice", "inherit")
      assertError(limited, 429, "rate-limited")
      assertEquals(limited.retryAfterSeconds, Some(AttemptLimiter.ProofWindow.getSeconds))
      f.clock.advance(AttemptLimiter.ProofWindow)
      assertEquals(change("alice", "inherit").status, 200)
      val restored = users(root).body.hcursor.get[Vector[Json]]("users").toOption.get.find(_.hcursor.get[String]("userId") == Right("alice")).get.hcursor
      assertEquals((restored.get[String]("choice"), restored.get[String]("override"), restored.get[Boolean]("enabled")), (Right("enabled"), Right("inherit"), Right(true)))
    }
  }

  test("declarative admin proofs: attempts beyond the window are refused before any verification, also concurrently; " +
    "path ids outside the id vocabulary reach neither the core nor an event") {
    withFixture { fixture =>
      fixture.signup("alice", false)
      val root = fixture.rootSession
      val before = fixture.transactionCount
      for (path <- Vector("/admin/users/alice@example.test/admin", s"/admin/users/${Secrets.generate()}/reset",
          s"/admin/enrollments/${Secrets.generate()}/revoke", "/admin/enrollments/alice/revoke")) {
        val refused = fixture.as(root, E.Post, path, json(s"""{"admin":true,"currentPassword":"$wrongPassword"}"""))
        assertEquals((refused.status, refused.events), (404, Vector.empty), path)
      }
      assertEquals(fixture.transactionCount, before)

      val limit = AttemptLimiter.ProofFailuresPerActor
      val entered = CountDownLatch[IO](limit).unsafeRunSync()
      // One account's derivations run one at a time, and a third that comes while one runs and one waits is 503 (owner
      // decision Q299): the held proofs are let go one after another, each when the one before it was answered.
      val release = cats.effect.std.Semaphore[IO](0L).unsafeRunSync()
      val (verifications, answered) = (new AtomicInteger(0), new AtomicInteger(0))
      val held: ImperativeTransactions = new ImperativeTransactions {
        def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] =
          IO(verifications.incrementAndGet()).flatMap(count => if (count <= limit) entered.release *> release.acquire else IO.unit) *> fixture.transactions.run(derived)(work)
      }
      def attempt(secret: String): IO[AccountReply] = fixture.api.handle(fixture.settings, fixture.declared, held,
        fixture.requestAs(root, E.Post, "/admin/users/alice/admin", json(s"""{"admin":true,"currentPassword":"$secret"}""")))
      val (failed, excess) = (for {
        running <- List.fill(limit)(attempt(wrongPassword).flatTap(_ => IO(answered.incrementAndGet()).void)).traverse(_.start)
        _ <- entered.await
        excess <- attempt(password)
        _ <- (1 to limit).toList.traverse_(n => release.release *> IO.cede.whileM_(IO(answered.get < n)))
        failed <- running.traverse(_.joinWithNever)
      } yield (failed, excess)).unsafeRunSync()
      // Each of the proofs entered two units of work: the one that asked for its derivation, held above, and the one
      // that decided. The attempt beyond the window entered none.
      assertEquals((excess.status, excess.retryAfterSeconds, verifications.get), (429, Some(AttemptLimiter.ProofWindow.getSeconds), 2 * limit))
      failed.foreach { refused =>
        assertError(refused, 403, "proof-rejected")
        assertEquals(refused.events.map(event => (event.kind, event.actor, event.target)), Vector((AccountEventKind.ProofRejected, Some("root"), Some("alice"))))
      }
      assertError(fixture.as(root, E.Post, "/admin/users/alice/admin", json(s"""{"admin":true,"currentPassword":"$password"}""")), 429, "rate-limited")
      fixture.clock.advance(AttemptLimiter.ProofWindow)
      val granted = fixture.as(root, E.Post, "/admin/users/alice/admin", json(s"""{"admin":true,"currentPassword":"$password"}"""))
      assertEquals((granted.status, kinds(granted)), (200, Vector("account.admin.granted")))
    }
  }

  test("a saturated credential gate answers 503 with Retry-After; a signup cancelled while queued returns both signup slots; the indexing override of " +
    "a signed-in administrator, whose proof passes the gate of signed-in callers, is served meanwhile") {
    val (gate, close) = CredentialGate.resource(1, 1).allocated.unsafeRunSync()
    try {
      val fixture = new Fixture(gate)
      val (entered, release) = (Deferred.unsafe[IO, Unit], Deferred.unsafe[IO, Unit])
      val held: ImperativeTransactions = new ImperativeTransactions {
        def run[A](derived: Derived)(work: ImperativeAccounts => A): IO[A] = entered.complete(()) *> release.get *> fixture.transactions.run(derived)(work)
      }
      def login(transactions: ImperativeTransactions): IO[AccountReply] = {
        val address = fixture.address()
        fixture.api.admitLogin(address)(fixture.api.login(_, fixture.settings.get, fixture.declared, transactions,
          fixture.declarative, AccountRequest(E.Post, "/login", json(s"""{"login":"nobody","password":"$password"}"""), Vector.empty, None, None, address)))
      }
      val address = "198.51.100.1"
      val signup = fixture.api.handle(fixture.settings, fixture.declared, fixture.transactions, AccountRequest(E.Post, "/signup",
        json(s"""{"username":"alice","email":"alice@example.test","password":"$password","totpSecret":"$secretText","totpCode":"${fixture.code}",""" +
          """"requireTotp":false}"""), Vector.empty, None, None, address))
      val root = fixture.rootSession
      val policy = IndexingPolicy.defaults
      val overrideRequest = fixture.requestAs(root, E.Post, "/admin/indexing", json(s"""{"userId":"root","override":"disabled","currentPassword":"$password"}"""))
      def overrideIndex: IO[AccountReply] = fixture.api.handleIndexing(policy, fixture.declared, fixture.indexingTransactions(policy), overrideRequest)
      def queued: IO[Unit] = gate.occupancy.flatMap(count => if (count == 2) IO.unit else IO.cede *> queued)
      val (admitted, refused, overridden, overrideUnits) = (for {
        holder <- login(held).start
        _ <- entered.get
        waiting <- signup.start
        _ <- queued
        refused <- login(fixture.transactions)
        // The held sign-in has not entered a unit of work of the fixture yet: what is entered now is the override's.
        before <- IO(fixture.transactionCount)
        overridden <- overrideIndex
        overrideUnits <- IO(fixture.transactionCount - before)
        _ <- waiting.cancel
        _ <- release.complete(())
        admitted <- holder.joinWithNever
      } yield (admitted, refused, overridden, overrideUnits)).unsafeRunSync()
      assertError(refused, 503, "unavailable")
      assertEquals(refused.retryAfterSeconds, Some(ImperativeAccountApi.UnavailableRetryAfterSeconds))
      assertError(admitted, 401, "unauthorized")
      // The override is a signed-in caller's operation (owner decision Q280): its proof is derived in the gate of signed-in
      // callers, which the saturated gate of callers without a session does not delay.
      assertEquals(overridden.status, 200)
      // The override and the admitted sign-in each entered two units of work, the one that asked for its derivation and
      // the one that decided; the sign-in the gate turned away entered none.
      assertEquals((overrideUnits, fixture.transactionCount), (2, 4))
      assert((1 to AttemptLimiter.SignupsPerAddress).forall(_ => fixture.limiter.reserveSignup(address).isRight))
      assert((AttemptLimiter.SignupsPerAddress + 1 to AttemptLimiter.SignupsGlobal).forall(n => fixture.limiter.reserveSignup(s"203.0.113.$n").isRight))
    } finally close.unsafeRunSync()
  }
}
