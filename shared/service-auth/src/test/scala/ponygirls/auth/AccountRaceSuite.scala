package ponygirls.auth

import java.nio.file.Files
import java.sql.{Connection, DriverManager}
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.concurrent.{Callable, Executors, TimeUnit}
import ponygirls.auth.sso.{IdentityKey, ProviderName, RuleOutcome, StoredIdentity}
import scala.util.Using
import scala.concurrent.duration.*

/** PostgreSQL only: every case makes one connection wait for a lock that another holds (`pg_blocking_pids`) and asserts
  * what the waiter decides afterwards, or that no deadlock follows. The in-memory storage runs one transaction at a
  * time, so it has no such interleaving. */
final class AccountRaceSuite extends munit.FunSuite {
  override val munitTimeout = 60.seconds
  private def connection(): Connection = {
    val jdbc = sys.env.get("ACCOUNT_TEST_JDBC")
    if (jdbc.isEmpty) {
      assert(!sys.env.contains("ACCOUNT_REQUIRE_POSTGRES"), "PostgreSQL required")
      assume(false, "PostgreSQL explicitly skipped: use shared/service-auth/scripts/test-postgres.sh")
    }
    val result = DriverManager.getConnection(jdbc.get, "account_test", "synthetic-test-password")
    result.setAutoCommit(false)
    result
  }
  private def scalar(c: Connection, sql: String): Int = Using.resource(c.createStatement()) { statement =>
    Using.resource(statement.executeQuery(sql)) { result => assert(result.next()); result.getInt(1) }
  }
  private def awaitBlockedBy(holder: Int, waiters: Int): Unit = {
    val deadline = System.nanoTime() + 10.seconds.toNanos
    var blocked = 0
    while (blocked < waiters && System.nanoTime() < deadline) {
      Using.resource(connection()) { observer =>
        blocked = scalar(observer, s"SELECT count(*) FROM pg_stat_activity WHERE $holder=ANY(pg_blocking_pids(pid))")
      }
      if (blocked < waiters) Thread.sleep(10)
    }
    assertEquals(blocked, waiters, "transactions must really be waiting behind the holder")
  }
  private def awaitWaiting(waiters: Int): Unit = {
    val deadline = System.nanoTime() + 10.seconds.toNanos
    var blocked = 0
    while (blocked < waiters && System.nanoTime() < deadline) {
      Using.resource(connection()) { observer =>
        blocked = scalar(observer, "SELECT count(*) FROM pg_stat_activity WHERE cardinality(pg_blocking_pids(pid))>0")
      }
      if (blocked < waiters) Thread.sleep(10)
    }
    assertEquals(blocked, waiters, "transactions must really be waiting for locks")
  }
  private def committed[A](body: Connection => A): Callable[Either[Throwable, A]] = () => Using.resource(connection()) { c =>
    try { val result = body(c); c.commit(); Right(result) }
    catch { case scala.util.control.NonFatal(error) => c.rollback(); Left(error) }
  }
  private lazy val raceHash = Password.hash("synthetic-race-password".toCharArray)
  /** The check of the race password against the hash of these users, made before any connection of a case holds a
    * transaction: nothing is derived on a connection (owner decision Q266). */
  private lazy val raceVerified: Derived = DerivedBefore.signIn("synthetic-race-password", raceHash)
  private def declared(id: String): AccountUser = AccountUser(id, "human", id, Some(id), Some(raceHash), true, AccountOrigin.Declarative)
  private def reset(users: Vector[AccountUser]): Unit = Using.resource(connection()) { setup =>
    AccountSql.initialize(setup)
    Using.resource(setup.createStatement())(_.execute("TRUNCATE ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens"))
    AccountSql.reconcile(setup, users)
    setup.commit()
  }

  test("Effectual GoodCommunication regression: a reconciliation waiting behind another one also reconciles the owners that one added") {
    reset(Vector(declared("alice")))
    val withCarol = Vector(declared("alice"), declared("carol"))
    val withBob = Vector(declared("alice"), declared("bob"))
    val executor = Executors.newSingleThreadExecutor()
    try Using.resource(connection()) { holder =>
      val pid = scalar(holder, "SELECT pg_backend_pid()")
      AccountSql.reconcile(holder, withCarol)
      val carol = AccountSql.login(holder, withCarol, "carol", "synthetic-race-password", raceVerified)
      AccountSql.issue(holder, withCarol, carol.credential, "Carol client")
      val waiting = executor.submit(committed(c => AccountSql.reconcile(c, withBob)))
      awaitBlockedBy(pid, 1)
      holder.commit()
      assertEquals(waiting.get(10, TimeUnit.SECONDS), Right(()))
      Using.resource(connection()) { observer =>
        assertEquals(scalar(observer, "SELECT count(*) FROM ponygirls_account_users WHERE enabled"), 2)
        assertEquals(scalar(observer, "SELECT count(*) FROM ponygirls_account_users WHERE id='carol' AND NOT enabled"), 1)
        assertEquals(scalar(observer, "SELECT count(*) FROM ponygirls_account_sessions WHERE owner='carol'"), 0)
        assertEquals(scalar(observer, "SELECT count(*) FROM ponygirls_account_tokens WHERE owner='carol' AND NOT revoked"), 0)
      }
    } finally executor.shutdownNow()
  }

  test("Effectual GoodCommunication regression: login replacement locks the previous session's owner before that session becomes current") {
    val renamed = Vector(declared("alice").copy(login = Some("alice-renamed")), declared("bob"))
    val restored = Vector(declared("alice"), declared("bob"))
    reset(renamed)
    val previous = Using.resource(connection()) { c =>
      val session = AccountSql.login(c, renamed, "alice-renamed", "synthetic-race-password", raceVerified)
      c.commit()
      session
    }
    val executor = Executors.newFixedThreadPool(2)
    try Using.resource(connection()) { holder =>
      val pid = scalar(holder, "SELECT pg_backend_pid()")
      AccountSql.reconcile(holder, restored)
      val replacing = executor.submit(committed(c => AccountSql.loginReplacing(c, restored, "bob", "synthetic-race-password", raceVerified, Some(previous.secret))))
      awaitBlockedBy(pid, 1)
      val ordered = executor.submit(committed { c =>
        val owners = new PostgresAccounts(c)
        owners.lockOwner("alice")
        owners.lockOwner("bob")
      })
      awaitBlockedBy(pid, 2)
      holder.commit()
      val replacement = replacing.get(10, TimeUnit.SECONDS)
      assertEquals(ordered.get(10, TimeUnit.SECONDS), Right(()))
      assertEquals(replacement.map(_.replaced.map(_.userId)), Right(Some("alice")))
    } finally executor.shutdownNow()
  }

  Vector("removed", "disabled", "password").foreach { boundary =>
  test(s"Effectual GoodCommunication regression: password login waiting behind $boundary cannot re-create authority") {
    val hash = Password.hash("synthetic-race-password".toCharArray)
    val users = Vector(AccountUser("alice", "human", "Alice", Some("alice"), Some(hash), true, AccountOrigin.Declarative))
    val verified = DerivedBefore.signIn("synthetic-race-password", hash)
    Using.resource(connection()) { setup =>
      AccountSql.initialize(setup)
      Using.resource(setup.createStatement())(_.execute("TRUNCATE ponygirls_account_sessions,ponygirls_account_tokens"))
      AccountSql.reconcile(setup, users)
      setup.commit()
    }
    val executor = Executors.newSingleThreadExecutor()
    try Using.resource(connection()) { holder =>
      new PostgresAccounts(holder).lockOwner("alice")
      val pid = scalar(holder, "SELECT pg_backend_pid()")
      val login = executor.submit(new Callable[Either[Throwable, AccountSession]] {
        def call(): Either[Throwable, AccountSession] = Using.resource(connection()) { waiting =>
          try {
            val session = AccountSql.login(waiting, users, "alice", "synthetic-race-password", verified)
            waiting.commit()
            Right(session)
          } catch { case scala.util.control.NonFatal(error) => waiting.rollback(); Left(error) }
        }
      })
      val deadline = System.nanoTime() + 10.seconds.toNanos
      var blocked = false
      while (!blocked && System.nanoTime() < deadline) {
        Using.resource(connection()) { observer =>
          blocked = scalar(observer, s"SELECT count(*) FROM pg_stat_activity WHERE $pid=ANY(pg_blocking_pids(pid))") > 0
        }
        if (!blocked) Thread.sleep(10)
      }
      assert(blocked, "login must really be waiting behind the owner lock")
      val changed = boundary match {
        case "removed" => Vector.empty
        case "disabled" => users.map(_.copy(enabled = false))
        case _ => users.map(_.copy(passwordHash = Some(Password.hash("changed-race-password".toCharArray))))
      }
      AccountSql.reconcile(holder, changed)
      holder.commit()
      val outcome = login.get(10, TimeUnit.SECONDS)
      Using.resource(connection()) { restored =>
        AccountSql.reconcile(restored, users)
        restored.commit()
        outcome.foreach(session => assertEquals(AccountSql.browser(restored, users, session.secret), None,
          "the stale login secret revived after account restoration"))
      }
      assertEquals(outcome.left.toOption.map { case failure: AccountFailure => failure.code; case _ => "unexpected" }, Some("unauthorized"))
    } finally executor.shutdownNow()
  }
  }

  private val imperativePassword = "synthetic imperative password"
  private val recoveredPassword = "synthetic recovered password"
  private val adamPassword = "synthetic admin password"
  private lazy val adamHash = FastPasswordHasher.hash(adamPassword.toCharArray)
  /** What the imperative core asks for in these cases, made by the test hasher before any connection holds a
    * transaction: the hashes of the two new passwords and the proof of the administrator's. */
  private lazy val imperativeDerived: Derived = DerivedBefore.imperative(FastPasswordHasher, Vector(imperativePassword, recoveredPassword), Vector(adamPassword -> adamHash))
  override def beforeAll(): Unit = {
    super.beforeAll()
    raceVerified
    imperativeDerived
    ()
  }
  private val totpSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val raceStart = Instant.parse("2026-01-01T00:00:00Z")
  private val keyDirectory = Files.createTempDirectory("account-race-")
  private lazy val settings: Option[ImperativeSettings] = {
    val key = keyDirectory.resolve("totp-key")
    Files.writeString(key, Secrets.generate())
    Some(ImperativeSettings("race", true, false, false, 100, Duration.ofHours(24), "Race", Set.empty, TotpVault.load(key, "race")))
  }
  override def afterAll(): Unit = {
    Files.list(keyDirectory).forEach(Files.delete(_))
    Files.delete(keyDirectory)
  }
  private def resetImperative(declared: DeclaredDirectory): Unit = Using.resource(connection()) { setup =>
    AccountSql.initialize(setup)
    ImperativeAccountSql.initialize(setup)
    Using.resource(setup.createStatement())(_.execute("""TRUNCATE ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens,
      ponygirls_imperative_users,ponygirls_imperative_enrollments,ponygirls_account_identities"""))
    AccountSql.reconcile(setup, declared.users)
    setup.commit()
  }
  test("two units that write one identity under the directory's exclusion: the one behind waits, and reads the row the first one left") {
    resetImperative(DeclaredDirectory(Vector.empty, Set.empty))
    val key = IdentityKey(ProviderName.parse("acme").get, "tenant-race", "subject-race")
    def row(account: String): StoredIdentity = StoredIdentity(key, Some(account), None, None, None, RuleOutcome.Admit, None, Instant.parse("2026-01-01T00:00:00Z"),
      Instant.parse("2026-01-01T00:00:00Z"))
    /** What a unit does that decides by the row: under the exclusion it reads the row, and writes its own when it finds none. */
    def claim(c: Connection, account: String): Option[StoredIdentity] = {
      val users = new PostgresImperativeUsers(c)
      users.lockDirectory()
      val found = users.identity(key)
      if (found.isEmpty) users.putIdentity(row(account))
      found
    }
    val executor = Executors.newSingleThreadExecutor()
    try Using.resource(connection()) { holder =>
      val pid = scalar(holder, "SELECT pg_backend_pid()")
      assertEquals(claim(holder, "first"), None)
      val waiting = executor.submit(committed(c => claim(c, "second")))
      awaitBlockedBy(pid, 1)
      holder.commit()
      assertEquals(waiting.get(10, TimeUnit.SECONDS), Right(Some(row("first"))))
      Using.resource(connection())(observer => assertEquals(new PostgresImperativeUsers(observer).identities, Vector(row("first"))))
    } finally {
      executor.shutdownNow()
      resetImperative(DeclaredDirectory(Vector.empty, Set.empty))
    }
  }

  /** The imperative core as a Haystack-style adapter wires it: shared sessions and fingerprint history on the same connection. */
  private def imperative(c: Connection, declared: DeclaredDirectory, at: Instant): ImperativeAccounts = {
    val sessions = new SharedAccountSessions(c, owner => owner, () => ImperativeAccountSql.directory(c, settings, declared))
    ImperativeAccountSql.accounts(c, settings, declared, sessions, sessions, imperativeDerived, Clock.fixed(at, ZoneOffset.UTC))
  }
  private def code(at: Instant): String = Totp.code(Totp.decodeSecret(totpSecret).get, Totp.stepAt(at))
  private def signup(c: Connection, declared: DeclaredDirectory, name: String, at: Instant): AccountOutcome[SignupResult] =
    imperative(c, declared, at).signup(name, s"$name@example.test", NewCredentials(imperativePassword, totpSecret, code(at), false), None)
  private def signedIn[A](outcome: AccountOutcome[A]): SignedIn = outcome match {
    case AccountOutcome.Completed(SignupResult.Active(result)) => result
    case AccountOutcome.Completed(result: SignedIn) => result
    case other => fail(s"expected a session, got $other")
  }
  private def fingerprints(c: Connection, ids: String*): Int =
    scalar(c, ids.map(id => s"'$id'").mkString("SELECT count(*) FROM ponygirls_account_users WHERE id IN (", ",", ")"))

  test("Effectual GoodCommunication regression (C4): a stale reconciliation leaves imperative accounts alone; a declared name and a signup of it serialise") {
    val current = DeclaredDirectory(Vector(declared("adam"), declared("bert")), Set.empty)
    val stale = Vector(declared("adam"))
    resetImperative(current)
    val later = raceStart.plusSeconds(Totp.StepSeconds)
    val (original, token) = Using.resource(connection()) { c =>
      val ivy = signedIn(signup(c, current, "ivy", raceStart))
      val issued = AccountSql.issue(c, ImperativeAccountSql.directory(c, settings, current), ivy.session.credential, "Ivy client")
      c.commit()
      (ivy, issued)
    }
    val executor = Executors.newSingleThreadExecutor()
    try Using.resource(connection()) { recovering =>
      val recovered = signedIn(imperative(recovering, current, later).recover("ivy", code(later), recoveredPassword, None))
      Using.resource(connection()) { creating =>
        val pid = scalar(creating, "SELECT pg_backend_pid()")
        val created = signedIn(signup(creating, current, "newbie", later))
        val reconciling = executor.submit(committed(c => AccountSql.reconcile(c, stale)))
        awaitBlockedBy(pid, 1)
        creating.commit()
        // It completes while the recovery still holds the imperative owner's lock and rows.
        assertEquals(reconciling.get(10, TimeUnit.SECONDS), Right(()))
        recovering.commit()
        Using.resource(connection()) { observer =>
          val directory = ImperativeAccountSql.directory(observer, settings, DeclaredDirectory(stale, Set.empty))
          assertEquals(Vector(original, recovered, created).map(signed => AccountSql.browser(observer, directory, signed.session.secret).map(_.userId)),
            Vector(None, Some("ivy"), Some("newbie")))
          assertEquals(AccountSql.bearer(observer, directory, token.secret).map(_.userId), Some("ivy"))
          assertEquals(new PostgresImperativeUsers(observer).user("ivy").map(_.passwordHash), recovered.user.passwordHash)
          assertEquals((fingerprints(observer, "ivy", "newbie"), scalar(observer, "SELECT count(*) FROM ponygirls_account_users WHERE id='bert' AND NOT enabled")), (0, 1))
        }
      }
    } finally executor.shutdownNow()

    def withName(name: String): DeclaredDirectory = DeclaredDirectory(current.users :+ declared(name), Set.empty)
    def install(c: Connection, directory: DeclaredDirectory): Unit = ImperativeAccountSql.installDeclared(c, directory)(AccountSql.reconcile(c, directory.users))
    val racing = Executors.newSingleThreadExecutor()
    try {
      Using.resource(connection()) { creating =>
        val pid = scalar(creating, "SELECT pg_backend_pid()")
        signedIn(signup(creating, current, "zed", later))
        val installing = racing.submit(committed(c => install(c, withName("zed"))))
        awaitBlockedBy(pid, 1)
        creating.commit()
        assertEquals(installing.get(10, TimeUnit.SECONDS).left.toOption.collect { case AccountFailure(code) => code }, Some("config"))
      }
      Using.resource(connection()) { installing =>
        val pid = scalar(installing, "SELECT pg_backend_pid()")
        install(installing, withName("yan"))
        val creating = racing.submit(committed(c => signup(c, current, "yan", later)))
        awaitBlockedBy(pid, 1)
        installing.commit()
        assertEquals(creating.get(10, TimeUnit.SECONDS), Right(AccountOutcome.Rejected(AccountRejection.UsernameUnavailable, None)))
      }
      Using.resource(connection()) { observer =>
        val users = new PostgresImperativeUsers(observer)
        assertEquals((users.user("zed").map(_.status), users.user("yan"), fingerprints(observer, "zed"), fingerprints(observer, "yan")),
          (Some(AccountStatus.Active), None, 0, 1))
      }
    } finally racing.shutdownNow()
  }

  test("Effectual GoodCommunication regression (C5): an admin mutation, a login replacement across owner classes and a full reconciliation complete without a deadlock") {
    val adam = declared("adam").copy(passwordHash = Some(adamHash))
    val current = DeclaredDirectory(Vector(adam, declared("bert"), declared("dora")), Set("adam"))
    resetImperative(current)
    val (ivy, admin) = Using.resource(connection()) { c =>
      val ivy = signedIn(signup(c, current, "ivy", raceStart))
      val admin = AccountSql.establish(c, ImperativeAccountSql.directory(c, settings, current), "adam", None).session
      c.commit()
      (ivy, admin)
    }
    val executor = Executors.newFixedThreadPool(3)
    try Using.resource(connection()) { holder =>
      val pid = scalar(holder, "SELECT pg_backend_pid()")
      new PostgresAccounts(holder).lockOwner("bert")
      // Holds the directory lock and adam, then waits for bert.
      val reconciling = executor.submit(committed(c => AccountSql.reconcile(c, current.users :+ declared("erin"))))
      awaitBlockedBy(pid, 1)
      // Waits for adam before it may take ivy.
      val promoting = executor.submit(committed(c => imperative(c, current, raceStart).setAdmin(admin.credential, "ivy", true, adamPassword)))
      awaitWaiting(2)
      // Takes dora, then ivy: neither waiter may hold ivy.
      val replacing = executor.submit(committed(c =>
        AccountSql.loginReplacing(c, ImperativeAccountSql.directory(c, settings, current), "dora", "synthetic-race-password", raceVerified, Some(ivy.session.secret))))
      val replacement = replacing.get(10, TimeUnit.SECONDS)
      assertEquals(replacement.map(_.replaced.map(_.userId)), Right(Some("ivy")))
      holder.commit()
      assertEquals(reconciling.get(10, TimeUnit.SECONDS), Right(()))
      assertEquals(promoting.get(10, TimeUnit.SECONDS), Right(AccountOutcome.Completed(())))
      Using.resource(connection()) { observer =>
        val directory = ImperativeAccountSql.directory(observer, settings, current)
        assertEquals((new PostgresImperativeUsers(observer).user("ivy").map(_.admin), fingerprints(observer, "erin")), (Some(true), 1))
        assertEquals(Vector(ivy.session, replacement.toOption.get.session).map(session => AccountSql.browser(observer, directory, session.secret).map(_.userId)),
          Vector(None, Some("dora")))
      }
    } finally executor.shutdownNow()
  }

  test("an installation that waits behind another one of the same directory finds every fingerprint current when it holds the directory: it tells the service that it installs, once, and removes nothing") {
    reset(Vector(declared("alice")))
    val session = Using.resource(connection()) { c =>
      val made = AccountSql.login(c, Vector(declared("alice")), "alice", "synthetic-race-password", raceVerified)
      c.commit()
      made
    }
    val both = Vector(declared("alice"), declared("bob"))
    val told = new java.util.concurrent.ConcurrentLinkedQueue[String]
    val effects = new AccountEffects {
      def installing(): Unit = { told.add("installing"); () }
      def sessionEnded(owner: String, sessionId: String): Unit = { told.add(s"sessionEnded:$owner:$sessionId"); () }
    }
    val executor = Executors.newSingleThreadExecutor()
    try Using.resource(connection()) { holder =>
      val pid = scalar(holder, "SELECT pg_backend_pid()")
      AccountSql.reconcile(holder, both)
      val waiting = executor.submit(committed(c => AccountSql.under(AccountRules.standard, effects).reconcile(c, both)))
      awaitBlockedBy(pid, 1)
      assertEquals(told.size, 0, "nothing is told before the directory is held")
      holder.commit()
      assertEquals(waiting.get(10, TimeUnit.SECONDS).left.map(_.toString), Right(()))
      assertEquals(told.toArray.toVector.map(_.toString), Vector("installing"))
      Using.resource(connection())(observer => assertEquals(AccountSql.browser(observer, both, session.secret), Some(session.credential)))
    } finally executor.shutdownNow()
  }

  // ---- pin and endSession (design `20261201-1843`, 2.9; 7.3 case 9): the credential's own exclusion is a lock on its
  // row, for which every removal of a session and every revocation of a token waits. ----

  private val pair = Vector(declared("alice"), declared("bob"))
  private def signedIn(login: String): AccountSession = Using.resource(connection()) { c =>
    val session = AccountSql.login(c, pair, login, "synthetic-race-password", raceVerified)
    c.commit()
    session
  }
  private def stored(digest: String): Int = Using.resource(connection())(scalar(_, s"SELECT count(*) FROM ponygirls_account_sessions WHERE digest='$digest'"))

  Vector[(String, (Connection, AccountSession) => Unit)](
    "a sign-out by the credential" -> ((c, session) => AccountSql.endSession(c, pair, session.credential)),
    "a sign-out by the secret" -> ((c, session) => AccountSql.logout(c, pair, session.secret)),
    "a revocation of its owner's sessions" -> ((c, session) => AccountSql.revokeSessions(c, session.credential.userId, None)),
    "a sign-in that replaces it" -> ((c, session) => { AccountSql.loginReplacing(c, pair, "bob", "synthetic-race-password", raceVerified, Some(session.secret)); () }),
    "an installation that removes its owner" -> ((c, session) => AccountSql.reconcile(c, pair.filterNot(_.id == session.credential.userId)))).foreach { (what, end) =>
    test(s"pin: $what waits for the unit that pinned the session and takes effect after it") {
      reset(pair)
      val session = signedIn("alice")
      val executor = Executors.newSingleThreadExecutor()
      try Using.resource(connection()) { holder =>
        val pid = scalar(holder, "SELECT pg_backend_pid()")
        assert(AccountSql.pin(holder, pair, session.credential))
        val ending = executor.submit(committed(c => end(c, session)))
        awaitBlockedBy(pid, 1)
        // While the pin is held the session is there for every reader, and live for the unit that pinned it.
        assertEquals(stored(session.credential.digest), 1)
        assert(AccountSql.live(holder, pair, session.credential))
        holder.commit()
        assertEquals(ending.get(10, TimeUnit.SECONDS).left.map(_.toString), Right(()))
        assertEquals(stored(session.credential.digest), 0)
      } finally executor.shutdownNow()
    }
  }

  test("pin: a unit that pins a session behind the unit that ends it waits, and then answers that the session is not live; behind an end that is undone it answers that it is") {
    reset(pair)
    val (ended, kept) = (signedIn("alice"), signedIn("alice"))
    val executor = Executors.newSingleThreadExecutor()
    try Vector(ended -> false, kept -> true).foreach { (session, undone) =>
      Using.resource(connection()) { holder =>
        val pid = scalar(holder, "SELECT pg_backend_pid()")
        AccountSql.endSession(holder, pair, session.credential)
        val pinning = executor.submit(committed(c => AccountSql.pin(c, pair, session.credential)))
        awaitBlockedBy(pid, 1)
        if (undone) holder.rollback() else holder.commit()
        assertEquals(pinning.get(10, TimeUnit.SECONDS).left.map(_.toString), Right(undone))
      }
    } finally executor.shutdownNow()
  }

  test("pin excludes no other credential and no other unit of its owner, and endSession neither takes the owner's exclusion nor waits for a unit that holds it: beside a unit that holds the owner's exclusion and has pinned one of the owner's sessions, another of them is pinned and ended by its credential") {
    reset(pair)
    val (pinned, other) = (signedIn("alice"), signedIn("alice"))
    val executor = Executors.newSingleThreadExecutor()
    try Using.resource(connection()) { holder =>
      AccountSql.lockOwners(holder, Vector("alice"), Vector.empty)
      assert(AccountSql.pin(holder, pair, pinned.credential))
      val beside = executor.submit(committed { c =>
        val live = AccountSql.pin(c, pair, other.credential)
        AccountSql.endSession(c, pair, other.credential)
        live
      })
      // It ends while the holder still holds the owner's exclusion and the other session's row.
      assertEquals(beside.get(10, TimeUnit.SECONDS).left.map(_.toString), Right(true))
      assertEquals((stored(other.credential.digest), stored(pinned.credential.digest)), (0, 1))
      assert(AccountSql.live(holder, pair, pinned.credential))
      holder.commit()
    } finally executor.shutdownNow()
  }

  test("pin of a token is shared: two units pin one token at once and neither waits; a revocation of it waits for both, whichever ends first, and takes effect after them") {
    Vector(true, false).foreach { firstEndsFirst =>
      reset(pair)
      val session = signedIn("alice")
      val (token, bearer) = Using.resource(connection()) { c =>
        val issued = AccountSql.issue(c, pair, session.credential, "Pinned client")
        c.commit()
        (issued, AccountSql.bearer(c, pair, issued.secret).getOrElse(fail("the token does not authenticate")))
      }
      val executor = Executors.newSingleThreadExecutor()
      try Using.resource(connection()) { first =>
        Using.resource(connection()) { second =>
          assert(AccountSql.pin(first, pair, bearer))
          assert(AccountSql.pin(second, pair, bearer))
          val (early, late) = if (firstEndsFirst) (first, second) else (second, first)
          val revoking = executor.submit(committed(c => AccountSql.revoke(c, pair, session.credential, token.token.id)))
          // PostgreSQL waits for the holders of one row one at a time: the waiter is behind one of the two now, and
          // behind the one that is left once the other has ended.
          awaitWaiting(1)
          early.commit()
          awaitBlockedBy(scalar(late, "SELECT pg_backend_pid()"), 1)
          assert(AccountSql.live(late, pair, bearer), "the token is live for the unit that still holds it")
          late.commit()
          assertEquals(revoking.get(10, TimeUnit.SECONDS).left.map(_.toString), Right(()))
          Using.resource(connection())(observer => assertEquals(AccountSql.grant(observer, pair, token.secret), None))
        }
      } finally executor.shutdownNow()
    }
  }

  // ---- sessionEnded is told only for a session the unit removed (the advisory of the review of slice L2). Every
  // remover but endSession reads the session by a plain read under its owner's exclusion, and endSession takes no
  // owner's exclusion: a sign-out by the credential can end the session between another unit's read of it and that
  // unit's DELETE, which then removes no row. ----

  /** What a service was told of sessions that ended, by any thread, in order. */
  private final class Told extends AccountEffects {
    private val events = new java.util.concurrent.ConcurrentLinkedQueue[String]
    def installing(): Unit = ()
    def sessionEnded(owner: String, sessionId: String): Unit = { events.add(s"$owner:$sessionId"); () }
    def ended: Vector[String] = events.toArray.toVector.map(_.toString)
  }
  private final case class Target(credential: AccountCredential, secret: String) {
    def told: String = s"${credential.userId}:${credential.tokenId}"
    override def toString: String = s"Target(${credential.tokenId})"
  }
  /** An active imperative account while the accounts are on, which no fingerprint row holds. */
  private def imogen: AccountUser = AccountUser("imogen", "human", "Imogen", Some("imogen"), Some(raceHash), true, AccountOrigin.Imperative)
  /** Sessions of alice, made by sign-ins. */
  private def ofAlice(count: Int): Vector[Target] = Vector.fill(count) {
    val session = signedIn("alice")
    Target(session.credential, session.secret)
  }
  /** Sessions of the imperative account, stored as rows: its sign-in is the imperative core's. */
  private def ofImogen(count: Int): Vector[Target] = Using.resource(connection()) { c =>
    val made = Vector.tabulate(count) { n =>
      val row = StoredSession(s"session-imogen-$n", "imogen", Secrets.digest(s"synthetic-race-session-$n"), Secrets.digest(raceHash), None)
      new PostgresAccounts(c).insertSession(row)
      Target(AccountCredential("imogen", "human", row.id, row.digest, true), "")
    }
    c.commit()
    made
  }
  private def under(effects: AccountEffects): AccountSqlOperations = AccountSql.under(AccountRules.standard, effects)
  /** Sessions of a caller's own that pass every call on, as a service puts them in front of the library's. */
  private final class InFront(library: AccountSessions) extends AccountSessions {
    def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = library.lockOwners(declarative, imperative)
    def sessionOwner(secret: String): Option[String] = library.sessionOwner(secret)
    def live(session: AccountCredential): Boolean = library.live(session)
    def establish(user: AccountUser, replaced: Option[String]): AccountSession = library.establish(user, replaced)
    override def establishEnding(user: AccountUser, replaced: Option[String], lifetime: Duration): AccountSession = library.establishEnding(user, replaced, lifetime)
    def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = library.revokeSessions(userId, keep)
    def revokeTokens(userId: String): Unit = library.revokeTokens(userId)
    def activated(user: AccountUser): Unit = library.activated(user)
    def updated(user: AccountUser): Unit = library.updated(user)
  }
  /** A way a unit removes sessions that it read by a plain read under their owner's exclusion. `ending`: the directory
    * under which the sessions are live, for the unit that ends one by its credential. `loops`: whether it removes
    * every session of a set it read, one after another. `answer`: what it answers when the session it was given is
    * gone by the time of its DELETE. */
  private final case class Remover(what: String, loops: Boolean, targets: Int => Vector[Target], ending: () => Vector[AccountUser],
    remove: (Connection, AccountEffects, Vector[Target]) => Any, answer: Vector[Target] => Any)
  private val removers = Vector(
    Remover("a sign-out by the secret", loops = false, ofAlice, () => pair, (c, effects, targets) => under(effects).logout(c, pair, targets.head.secret), _ => ()),
    Remover("a sign-in that replaces the presented session", loops = false, ofAlice, () => pair,
      (c, effects, targets) => under(effects).loginReplacing(c, pair, "bob", "synthetic-race-password", raceVerified, Some(targets.head.secret)).replaced,
      targets => Some(targets.head.credential)),
    Remover("a revocation of the owner's sessions", loops = true, ofAlice, () => pair, (c, effects, _) => under(effects).revokeSessions(c, "alice", None), _ => ()),
    Remover("a revocation that the core asks of a caller's sessions in front of the library's", loops = true, ofAlice, () => pair, (c, effects, _) => {
      val sessions = new InFront(new SharedAccountSessions(c, identity, () => pair, AccountRules.standard, effects))
      sessions.lockOwners(Vector("alice"), Vector.empty)
      sessions.revokeSessions("alice", None)
    }, _ => ()),
    Remover("a scoped installation that removes the owner", loops = true, ofAlice, () => pair,
      (c, effects, _) => under(effects).reconcile(c, pair.filterNot(_.id == "alice")), _ => ()),
    Remover("the sweep of an installation", loops = true, ofImogen, () => pair :+ imogen, (c, effects, _) =>
      new Accounts(new PostgresAccounts(c), Clock.systemUTC(), AccountRules.standard.copy(installation = AccountInstallation.Sweeping), effects).install(pair, Some(pair), None, false),
      _ => ()))
  private def blockedBy(pid: Int): Int = Using.resource(connection())(scalar(_, s"SELECT count(*) FROM pg_stat_activity WHERE $pid=ANY(pg_blocking_pids(pid))"))

  removers.foreach { remover =>
    test(s"sessionEnded, a sign-out by the credential holds the session's row while ${remover.what} waits to remove it: the unit behind answers as it does today, removes nothing and tells the service nothing; behind an end that is undone it removes the session and tells once") {
      Vector(false, true).foreach { undone =>
        reset(pair)
        val targets = remover.targets(1)
        val told = new Told
        val executor = Executors.newSingleThreadExecutor()
        try Using.resource(connection()) { holder =>
          val pid = scalar(holder, "SELECT pg_backend_pid()")
          AccountSql.endSession(holder, remover.ending(), targets.head.credential)
          val removing = executor.submit(committed(c => remover.remove(c, told, targets)))
          awaitBlockedBy(pid, 1)
          assertEquals(told.ended, Vector.empty, "nothing is told while the unit waits for the row")
          if (undone) holder.rollback() else holder.commit()
          assertEquals(removing.get(10, TimeUnit.SECONDS).left.map(_.toString), Right(remover.answer(targets)))
          assertEquals(stored(targets.head.credential.digest), 0)
          assertEquals(told.ended, if (undone) Vector(targets.head.told) else Vector.empty,
            if (undone) "the unit removed the session" else "the unit removed no session: the sign-out by the credential did, and its unit told it")
        } finally executor.shutdownNow()
      }
    }
  }

  removers.filter(_.loops).foreach { remover =>
    test(s"sessionEnded, a sign-out by the credential commits between the read of the sessions and the removal, in ${remover.what}: the unit tells the session it removed and not the one that was gone") {
      reset(pair)
      val targets = remover.targets(2)
      val told = new Told
      val executor = Executors.newSingleThreadExecutor()
      try Using.resource(connection()) { first =>
        Using.resource(connection()) { second =>
          val holders = Vector(first, second)
          val pids = holders.map(scalar(_, "SELECT pg_backend_pid()"))
          holders.zip(targets).foreach { (holder, target) => assert(AccountSql.pin(holder, remover.ending(), target.credential)) }
          val removing = executor.submit(committed(c => remover.remove(c, told, targets)))
          // The unit has read both sessions and waits at the one it came to first, whichever the store gave it first.
          awaitWaiting(1)
          val reached = pids.indexWhere(pid => blockedBy(pid) == 1)
          assert(reached >= 0, "the unit waits for neither pinned session")
          val gone = 1 - reached
          AccountSql.endSession(holders(gone), remover.ending(), targets(gone).credential)
          holders(gone).commit()
          awaitBlockedBy(pids(reached), 1)
          assertEquals(told.ended, Vector.empty)
          holders(reached).commit()
          assertEquals(removing.get(10, TimeUnit.SECONDS).left.map(_.toString), Right(remover.answer(targets)))
          assertEquals(targets.map(target => stored(target.credential.digest)), Vector(0, 0))
          assertEquals(told.ended, Vector(targets(reached).told), "the unit removed one session; the other was ended by its credential, in the unit that told it")
        }
      } finally executor.shutdownNow()
    }
  }

  // The two that remove one session have no place to wait between their read of it and their DELETE but the row
  // itself (above). Behind the owner's exclusion they read again, and find no session.
  Vector[(String, (Connection, AccountEffects, Target) => Any, Either[String, Any])](
    ("a sign-out by the secret", (c, effects, target) => under(effects).logout(c, pair, target.secret), Left("unauthorized")),
    ("a sign-in that replaces the presented session", (c, effects, target) =>
      under(effects).loginReplacing(c, pair, "bob", "synthetic-race-password", raceVerified, Some(target.secret)).replaced, Right(None))).foreach { (what, remove, answer) =>
    test(s"sessionEnded, a sign-out by the credential commits while $what waits for the owner's exclusion: the unit reads no session, removes nothing and tells nothing") {
      reset(pair)
      val target = ofAlice(1).head
      val told = new Told
      val executor = Executors.newSingleThreadExecutor()
      try Using.resource(connection()) { holder =>
        val pid = scalar(holder, "SELECT pg_backend_pid()")
        AccountSql.lockOwners(holder, Vector("alice"), Vector.empty)
        val removing = executor.submit(committed(c => remove(c, told, target)))
        awaitBlockedBy(pid, 1)
        // The sign-out by the credential takes no owner's exclusion: it ends the session beside the holder.
        assertEquals(committed(c => AccountSql.endSession(c, pair, target.credential)).call().left.map(_.toString), Right(()))
        holder.commit()
        assertEquals(removing.get(10, TimeUnit.SECONDS).left.map { case AccountFailure(code) => code; case other => other.toString }, answer)
        assertEquals((stored(target.credential.digest), told.ended), (0, Vector.empty))
      } finally executor.shutdownNow()
    }
  }
}
