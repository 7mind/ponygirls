package ponygirls.auth

import cats.effect.unsafe.implicits.global
import java.nio.file.Files
import java.sql.{Connection, DriverManager}
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.concurrent.{Callable, CountDownLatch, Executors, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import scala.concurrent.duration.*
import scala.util.Using

/** PostgreSQL only: what the owner's advisory lock gives a sign-in whose password was derived between two units of work
  * (owner decision Q266), with two connections. The account plane's contract forces its orders by holding a derivation
  * back, and its PostgreSQL leg runs every unit on one connection, one at a time: there the fixture orders two deciding
  * units, not the lock. Here each unit of work has a connection of its own (`SharedAccountStorage` over a connection
  * for each transaction, as a service's pool gives it), one attempt's deciding unit is held open after its work and
  * before its commit, with its owner's lock, and the other attempt's deciding unit is then started: it is seen to wait
  * for that lock (`pg_blocking_pids`) before the first one commits. What the waiter decides afterwards is what the
  * exclusion gives: it reads the account's row once it has the lock, so it decides on what the first attempt left. A
  * sign-in that read the row before it took the lock would decide on the row as it was before the first attempt
  * committed, and each case fails for it.
  *
  * The imperative accounts are hashed by the test hasher: the cases state the order of units and their outcomes, not a
  * derivation's cost. */
final class PostgresSignInExclusionSuite extends munit.FunSuite {
  import AccountOutcome.{Completed, Rejected}
  override val munitTimeout = 60.seconds
  private val Name = "carol"
  private val RightPassword = "synthetic exclusion password"
  private val ChangedPassword = "synthetic exclusion password, changed"
  private val WrongPassword = "synthetic wrong exclusion password"
  private val TotpSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val At = Instant.parse("2026-12-01T12:00:00Z")
  private val clock = Clock.fixed(At, ZoneOffset.UTC)
  private val keyDirectory = Files.createTempDirectory("sign-in-exclusion-")
  private lazy val settings = {
    val file = keyDirectory.resolve("key")
    Files.writeString(file, Secrets.generate())
    ImperativeSettings("exclusion", true, false, false, 100, Duration.ofHours(24), "Exclusion", Set.empty, TotpVault.load(file, "exclusion"))
  }
  private val declared = DeclaredDirectory(Vector.empty, Set.empty)
  override def afterAll(): Unit = {
    Files.list(keyDirectory).forEach(Files.delete(_))
    Files.delete(keyDirectory)
  }

  private def connect(): Connection = {
    val jdbc = sys.env.getOrElse("ACCOUNT_TEST_JDBC",
      fail("PostgreSQL required: run shared/service-auth/scripts/test-postgres.sh or nix/tests/shared-jvm.sh, which own the database and set ACCOUNT_TEST_JDBC"))
    val connection = DriverManager.getConnection(jdbc, "account_test", "synthetic-test-password")
    connection.setAutoCommit(false)
    connection
  }
  private def scalar(c: Connection, sql: String, parameters: String*): Int = Using.resource(c.prepareStatement(sql)) { statement =>
    parameters.zipWithIndex.foreach((value, index) => statement.setString(index + 1, value))
    Using.resource(statement.executeQuery()) { result => result.next(); result.getInt(1) }
  }
  /** A latch that a step of a case waits for. No assertion of the suite is used for it: munit's hold the suite's
    * monitor while they evaluate their condition, and the threads of a case wait for each other. */
  private def awaited(latch: CountDownLatch, what: String): Unit =
    if (!latch.await(30, TimeUnit.SECONDS)) throw new AssertionError(what)
  /** What an operation answered, without the session or the user it may carry. */
  private def said(outcome: AccountOutcome[?]): String = outcome match {
    case Completed(_) => "completed"
    case Rejected(reason, locked) => s"rejected: $reason${locked.fold("")(path => s", the ${path.text} lock started")}"
  }
  private def committed[A](work: Connection => A): A = Using.resource(connect()) { c =>
    try {
      val result = work(c)
      c.commit()
      result
    } catch { case failure: Throwable => c.rollback(); throw failure }
  }
  private def reset(): Unit = committed { c =>
    AccountSql.initialize(c)
    ImperativeAccountSql.initialize(c)
    IndexingPreferenceSql.initialize(c)
    Using.resource(c.createStatement())(_.execute("""TRUNCATE ponygirls_imperative_users,ponygirls_imperative_enrollments,
      ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens,ponygirls_indexing_preferences,
      ponygirls_account_identities"""))
    ()
  }
  /** As `AccountRaceSuite` waits: until `waiters` backends wait for a lock that the backend `holder` holds. */
  private def awaitBlockedBy(holder: Int, waiters: Int): Unit = {
    val deadline = System.nanoTime() + 10.seconds.toNanos
    var blocked = 0
    while (blocked < waiters && System.nanoTime() < deadline) {
      Using.resource(connect())(observer => blocked = scalar(observer, s"SELECT count(*) FROM pg_stat_activity WHERE $holder=ANY(pg_blocking_pids(pid))"))
      // As `AccountRaceSuite` polls the server's own view of who waits for whom.
      if (blocked < waiters) Thread.sleep(10)
    }
    assertEquals(blocked, waiters, "the deciding unit must really be waiting behind the unit that holds the owner's lock")
  }

  /** One caller of the accounts: its units of work, each on a connection of its own, and its derivations, made between
    * them. `held`: its first check is made and then held back until the case releases it, with none of its units open.
    * `holding`: a unit of it whose work returned (the one that decides: a unit that lacks a derivation throws) tells so
    * and waits, its transaction open and its locks held, until the case releases it; it commits then. */
  private final class Caller(held: Boolean = false, holding: Boolean = false) {
    val units = new AtomicInteger
    val checks = new AtomicInteger
    val derived = new CountDownLatch(1)
    val decided = new CountDownLatch(1)
    val release = new CountDownLatch(1)
    @volatile var backend = 0
    private val hasher = new PasswordHasher {
      def hash(chars: Array[Char]): String = FastPasswordHasher.hash(chars)
      def verify(chars: Array[Char], encoded: String): Boolean = {
        val result = FastPasswordHasher.verify(chars, encoded)
        if (checks.incrementAndGet() == 1 && held) {
          derived.countDown()
          awaited(release, "the held check was never released")
        }
        result
      }
    }
    private val derivations = new PasswordDerivations(hasher)
    private val storage = new SharedAccountStorage(new ConnectionTransactions {
      def afterCommit(failure: Throwable): Boolean = false
      def transaction[A](work: Connection => A): cats.effect.IO[A] = cats.effect.IO.blocking(committed { c =>
        units.incrementAndGet()
        val result = work(c)
        if (holding) {
          backend = scalar(c, "SELECT pg_backend_pid()")
          decided.countDown()
          awaited(release, "the held unit was never released")
        }
        result
      })
    }, (_, fingerprints) => fingerprints)
    /** One operation of the imperative core: a unit of work for each run, the derivations it asks for between them. */
    def apply[A](operation: ImperativeAccounts => A): A = derivations.blocking { derived =>
      storage.transaction { store =>
        operation(store.imperative(Some(settings), declared, () => store.directory(Some(settings), declared), derived, clock, new LifecycleRecord))
      }.unsafeRunSync()
    }
    def signIn(password: String): AccountOutcome[SignedIn] = apply(_.login(Name, password, None, None)) match {
      case LoginDecision.Imperative(outcome) => outcome
      case LoginDecision.NotImperative => throw new AssertionError("the sign-in was not decided by the imperative core")
    }
  }
  private def row(): StoredImperativeUser = committed(c => new PostgresImperativeUsers(c).user(Name)).getOrElse(fail("no row"))
  private def sessions(): Int = committed(c => scalar(c, "SELECT count(*) FROM ponygirls_account_sessions WHERE owner=?", Name))
  /** The account, signed up: its session. */
  private def signedUp(): SignedIn = {
    reset()
    val credentials = NewCredentials(RightPassword, TotpSecret, Totp.code(Totp.decodeSecret(TotpSecret).getOrElse(fail("secret")), Totp.stepAt(At)), false)
    new Caller().apply(_.signup(Name, s"$Name@example.test", credentials, None)) match {
      case Completed(SignupResult.Active(signedIn)) => signedIn
      case other => fail(s"the sign-up: ${said(other)}")
    }
  }
  /** `first` is started and its deciding unit held open, with the owner's lock; then `second`, whose first check was
    * made and held back before, is released into its deciding unit, which is seen to wait for that lock; then `first`
    * commits. The two outcomes. */
  private def decidedBehind[A, B](first: Caller, second: Caller)(firstOperation: => A)(secondOperation: => B): (A, B) = {
    val executor = Executors.newFixedThreadPool(2)
    try {
      val waiting = executor.submit((() => secondOperation): Callable[B])
      awaited(second.derived, "the second attempt's check was not made")
      val holder = executor.submit((() => firstOperation): Callable[A])
      awaited(first.decided, "the first attempt did not reach the end of its deciding unit")
      second.release.countDown()
      awaitBlockedBy(first.backend, 1)
      first.release.countDown()
      (holder.get(30, TimeUnit.SECONDS), waiting.get(30, TimeUnit.SECONDS))
    } finally {
      first.release.countDown()
      second.release.countDown()
      executor.shutdownNow()
      ()
    }
  }

  test("of two wrong passwords for an account two failures short of its password lock, verified before either was counted, the one whose deciding " +
      "unit waits for the owner's lock behind the other's counts on the row the other left: both are counted, the second starts the lock as it " +
      "would have had they come one after another, and the right password is then refused") {
    signedUp()
    val threshold = LockSchedule.Password.threshold
    val refused = "rejected: Unauthorized"
    (1 to threshold - 2).foreach(n => assertEquals(said(new Caller().signIn(WrongPassword)), refused, s"failure $n"))
    assertEquals(row().passwordFailures.failures, threshold - 2)
    val (first, second) = (new Caller(holding = true), new Caller(held = true))
    val (counted, started) = decidedBehind(first, second)(first.signIn(WrongPassword))(second.signIn(WrongPassword))
    // The one that held the lock counted the ninth failure; the one that waited read the row afterwards and counted
    // the tenth, which starts the lock. Neither was lost, and the waiter made no second derivation.
    assertEquals((said(counted), said(started)), (refused, s"$refused, the password lock started"))
    assertEquals(row().passwordFailures.failures, threshold, "the failures counted on the row")
    assertEquals(((first.checks.get, first.units.get), (second.checks.get, second.units.get)), ((1, 2), (1, 2)), "the derivations and units of the two attempts")
    // The lock holds: the right password is refused, at one derivation, and nothing more is counted.
    val locked = new Caller()
    assertEquals((said(locked.signIn(RightPassword)), locked.checks.get, locked.units.get, row().passwordFailures.failures), (refused, 1, 2, threshold))
  }

  test("a sign-in with the password an account had, verified against the hash a password change then replaced, whose deciding unit waits for the " +
      "owner's lock behind the change's: it reads the row once it has the lock, finds the new hash, is verified again and is refused; no session " +
      "is established on the proof of the replaced password") {
    val owner = signedUp()
    val before = row()
    val (changing, signing) = (new Caller(holding = true), new Caller(held = true))
    val (changed, signed) = decidedBehind(changing, signing)(changing(_.changePassword(owner.session.credential, RightPassword, ChangedPassword)))(
      signing.signIn(RightPassword))
    val replacement = changed match {
      case Completed(signedIn) => signedIn
      case other => fail(s"the password change: ${said(other)}")
    }
    val after = row()
    assert(after.passwordHash != before.passwordHash, "the password change left the hash")
    // The sign-in was verified against the replaced hash, and its proof was right. Decided after the change, it finds
    // another hash: the proof is not one of it, a second derivation is made against the new hash, and it fails.
    assertEquals(said(signed), "rejected: Unauthorized", "the sign-in with the replaced password")
    assertEquals((signing.checks.get, signing.units.get), (2, 3), "the derivations and units of the sign-in: the replaced hash, then the new one")
    // The one session is the one the change answered with; the refused sign-in counted one failure on the new row.
    assertEquals((sessions(), after.passwordFailures.failures), (1, 1))
    assertEquals(committed(c => scalar(c, "SELECT count(*) FROM ponygirls_account_sessions WHERE owner=? AND digest=?", Name, replacement.session.credential.digest)), 1,
      "the session of the password change")
    // The changed password signs in.
    assertEquals(said(new Caller().signIn(ChangedPassword)), "completed", "the changed password")
  }
}
