package ponygirls.auth

import io.circe.Json
import java.net.URI
import java.nio.file.Files
import java.sql.{Connection, DriverManager}
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.concurrent.{Callable, Executors, TimeUnit}
import ponygirls.auth.sso.*
import scala.concurrent.duration.*
import scala.util.Using

/** PostgreSQL only: a provider sign-in beside another unit that decides on the same rows. In every case one connection
  * holds its unit open, the other is seen waiting behind it (`pg_blocking_pids`), and what the waiter answers after
  * the holder committed is what it answers when it runs second: of the two orders each case names one. A lock that is
  * not taken shows as a unit that does not wait; an order of locks that two units take crosswise, as a case that
  * PostgreSQL ends for a deadlock or that the suite's bound on time ends. */
final class ProviderSignInRaceSuite extends munit.FunSuite {
  import AccountOutcome.{Completed, Rejected}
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
  private def awaitBlockedBy(holder: Int): Unit = {
    val deadline = System.nanoTime() + 10.seconds.toNanos
    var blocked = 0
    while (blocked < 1 && System.nanoTime() < deadline) {
      Using.resource(connection())(observer => blocked = scalar(observer, s"SELECT count(*) FROM pg_stat_activity WHERE $holder=ANY(pg_blocking_pids(pid))"))
      if (blocked < 1) Thread.sleep(10)
    }
    assertEquals(blocked, 1, "the second unit must really be waiting behind the first")
  }
  private def committed[A](body: Connection => A): A = Using.resource(connection()) { c =>
    try { val result = body(c); c.commit(); result }
    catch { case failure: Throwable => c.rollback(); throw failure }
  }
  /** `first` on a connection that holds its unit open; `second` started and seen waiting behind it; then `first`
    * commits, and `second` goes on and commits: what each answered. */
  private def behind[A, B](first: Connection => A, second: Connection => B): (A, B) = {
    val executor = Executors.newSingleThreadExecutor()
    try Using.resource(connection()) { holder =>
      val pid = scalar(holder, "SELECT pg_backend_pid()")
      val done = first(holder)
      val waiting = executor.submit((() => scala.util.Try(committed(second))): Callable[scala.util.Try[B]])
      awaitBlockedBy(pid)
      holder.commit()
      (done, waiting.get(20, TimeUnit.SECONDS).get)
    } finally executor.shutdownNow()
  }

  private val At = Instant.parse("2026-01-01T00:00:00Z")
  private val SignupPassword = "synthetic imperative password"
  private val TotpSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private lazy val adamHash = FastPasswordHasher.hash("synthetic admin password".toCharArray)
  /** What a sign-up and an administrator's proof ask for, made before any connection holds a unit (Q266). */
  private lazy val derived: Derived = DerivedBefore.imperative(FastPasswordHasher, Vector(SignupPassword), Vector("synthetic admin password" -> adamHash))
  private lazy val declared = DeclaredDirectory(Vector(AccountUser("adam", "human", "adam", Some("adam"), Some(adamHash), true, AccountOrigin.Declarative)), Set("adam"))
  private val acme = ProviderName.parse("acme").get
  private val kind = ProviderKindName.parse("oidc").get
  private val memberOf = AttributeName.parse("memberOf").get
  private val fingerprint = ProviderFingerprint.of(kind, Json.obj(), Vector.empty)
  private def rule(name: String, group: String, outcome: RuleOutcome): AdmissionRule =
    AdmissionRule(RuleName.parse(name).get, acme, RuleSubject.Asserting(Vector(Requirement(memberOf, Set(group)))), outcome)
  private val keyDirectory = Files.createTempDirectory("provider-sign-in-race-")
  private lazy val settings: Option[ImperativeSettings] = {
    val key = keyDirectory.resolve("totp-key")
    Files.writeString(key, Secrets.generate())
    Some(ImperativeSettings("race", true, false, false, 100, Duration.ofHours(24), "Race", Set.empty, TotpVault.load(key, "race"),
      Some(ExternalSignIn(URI.create("https://tool.example.org"), Vector(ConfiguredProvider(acme, kind, true, "Acme", fingerprint, None)),
        Vector(rule("staff", "staff", RuleOutcome.Admit), rule("guests", "guests", RuleOutcome.Review)), RuleOutcome.Deny, Duration.ofDays(7), PasswordForm.Shown, Map.empty))))
  }
  override def beforeAll(): Unit = {
    super.beforeAll()
    derived
    ()
  }
  override def afterAll(): Unit = {
    // Other suites of the database empty the tables they know: the identity rows of this one are removed here.
    if (sys.env.contains("ACCOUNT_TEST_JDBC")) committed { c => Using.resource(c.createStatement())(_.execute("TRUNCATE ponygirls_account_identities")); () }
    Files.list(keyDirectory).forEach(Files.delete(_))
    Files.delete(keyDirectory)
  }
  /** Empty tables, the declared administrator installed and signed in: the administrator's session. */
  private def prepared(): AccountCredential = committed { c =>
    AccountSql.initialize(c)
    ImperativeAccountSql.initialize(c)
    Using.resource(c.createStatement())(_.execute("""TRUNCATE ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens,
      ponygirls_imperative_users,ponygirls_imperative_enrollments,ponygirls_account_identities"""))
    AccountSql.reconcile(c, declared.users)
    AccountSql.establish(c, declared.users, "adam", None).session.credential
  }
  /** The imperative core as an adapter on the shared tables wires it: the library's sessions and history on the connection. */
  private def core(c: Connection): ImperativeAccounts = core(c, settings)
  private def core(c: Connection, configured: Option[ImperativeSettings]): ImperativeAccounts = {
    val sessions = new SharedAccountSessions(c, owner => owner, () => ImperativeAccountSql.directory(c, configured, declared))
    ImperativeAccountSql.accounts(c, configured, declared, sessions, sessions, derived, Clock.fixed(At, ZoneOffset.UTC))
  }
  /** The configuration that assigns these identities to the declared administrator: a unit of the reconciliation
    * reads it, while the other unit of a case read the one before, which assigns none. */
  private def assigning(identities: ExternalIdentity*): Option[ImperativeSettings] =
    settings.map(active => active.copy(sso = active.sso.map(_.copy(declared = identities.map(_.key -> "adam").toMap))))
  /** One unit of the whole reconciliation: whether more is left, and what it changed. */
  private def reconciling(configured: Option[ImperativeSettings])(c: Connection): (Boolean, Vector[Reconciled]) = {
    val reconciler = core(c, configured)
    (reconciler.reconcileIdentities(), reconciler.reconciled)
  }
  private def superseded(account: String, action: ReconciledAction): Reconciled = Reconciled(account, action, Some(acme), Some("adam"))
  private def person(login: String, group: String): ExternalIdentity = ExternalIdentity(IdentityKey(acme, "tenant-race", s"subject-$login"),
    IdentityDisplay(Some(login), None, None), Asserted(Map(memberOf -> Set(group))))
  private def signIn(identity: ExternalIdentity)(c: Connection): ProviderSignIn = core(c).providerSignIn(identity, fingerprint, None, applications = true) match {
    case Completed(result) => result
    case other => fail(s"expected an answer of the sign-in, got $other")
  }
  private def signup(name: String)(c: Connection): AccountOutcome[SignupResult] =
    core(c).signup(name, s"$name@example.test", NewCredentials(SignupPassword, TotpSecret, Totp.code(Totp.decodeSecret(TotpSecret).get, Totp.stepAt(At)), false), None)
  private def account(result: ProviderSignIn): (String, Boolean) = result match {
    case ProviderSignIn.Established(signedIn, created) => signedIn.user.id -> created
    case other => fail(s"expected a session, got $other")
  }
  private final case class Rows(users: Vector[(String, AccountStatus)], identities: Vector[Option[String]], sessions: Map[String, Int])
  private def rows: Rows = committed { c =>
    val users = new PostgresImperativeUsers(c)
    Rows(users.users.map(row => row.id -> row.status), users.identities.map(_.account).sorted, new PostgresAccounts(c).sessions.groupBy(_.owner).view.mapValues(_.size).toMap - "adam")
  }

  test("two first sign-ins of one identity: the one behind finds the account and the row of the first, and makes neither") {
    prepared()
    val ursula = person("ursula", "staff")
    val (first, second) = behind(signIn(ursula), signIn(ursula))
    assertEquals((account(first), account(second)), (("ursula", true), ("ursula", false)))
    assertEquals(rows, Rows(Vector("ursula" -> AccountStatus.Active), Vector(Some("ursula")), Map("ursula" -> 2)))
  }

  test("a first sign-in beside a sign-up of the name it derives: behind the sign-up it takes the next candidate; ahead of it, the sign-up is told the name is taken") {
    prepared()
    val (signedUp, behindIt) = behind(signup("ursula"), signIn(person("ursula", "staff")))
    assert(signedUp.isInstanceOf[Completed[?]], signedUp)
    assertEquals(account(behindIt), ("ursula-2", true))
    val (ahead, refused) = behind(signIn(person("vera", "staff")), signup("vera"))
    assertEquals((account(ahead), refused), (("vera", true), Rejected(AccountRejection.UsernameUnavailable, None)))
    assertEquals(rows.users.map(_._1), Vector("ursula", "ursula-2", "vera"))
  }

  test("a sign-in beside the approval of its application, in each order: behind it the account is approved and signed in; ahead of it the application waits and is then approved") {
    val adam = prepared()
    val (gina, hugo) = (person("gina", "guests"), person("hugo", "guests"))
    Vector(gina, hugo).foreach(identity => assertEquals(committed(signIn(identity)), ProviderSignIn.Waiting(identity.display.login.get, created = true, byRule = true)))
    val (approved, signedIn) = behind(c => core(c).approve(adam, "gina"), signIn(gina))
    assertEquals((approved, account(signedIn)), (Completed(()), ("gina", false)))
    val (waiting, later) = behind(signIn(hugo), c => core(c).approve(adam, "hugo"))
    assertEquals((waiting, later), (ProviderSignIn.Waiting("hugo", created = false, byRule = true), Completed(())))
    assertEquals(rows, Rows(Vector("gina" -> AccountStatus.Active, "hugo" -> AccountStatus.Active), Vector(Some("gina"), Some("hugo")), Map("gina" -> 1)))
  }

  test("a sign-in beside the rejection of its application, in each order: behind it the sign-in is a first one and applies anew; ahead of it the rejection deletes the application and the row the sign-in wrote") {
    val adam = prepared()
    val (iris, jane) = (person("iris", "guests"), person("jane", "guests"))
    Vector(iris, jane).foreach(identity => committed(signIn(identity)))
    val (rejected, applied) = behind(c => core(c).reject(adam, "iris"), signIn(iris))
    assertEquals((rejected, applied), (Completed(()), ProviderSignIn.Waiting("iris", created = true, byRule = true)))
    val (waiting, later) = behind(signIn(jane), c => core(c).reject(adam, "jane"))
    assertEquals((waiting, later), (ProviderSignIn.Waiting("jane", created = false, byRule = true), Completed(())))
    assertEquals(rows, Rows(Vector("iris" -> AccountStatus.Pending), Vector(Some("iris")), Map.empty))
  }

  test("a sign-in beside an administrator who disables its account, in each order: behind it the sign-in is refused; ahead of it the session it made ends with the others") {
    val adam = prepared()
    val (kate, lena) = (person("kate", "staff"), person("lena", "staff"))
    Vector(kate, lena).foreach(identity => committed(signIn(identity)))
    val (disabled, refused) = behind(c => core(c).setEnabled(adam, "kate", false), signIn(kate))
    assertEquals((disabled, refused), (Completed(()), ProviderSignIn.Refused(SignInRefusal.Disabled, Some("kate"))))
    val (signedIn, later) = behind(signIn(lena), c => core(c).setEnabled(adam, "lena", false))
    assertEquals((account(signedIn), later), (("lena", false), Completed(())))
    assertEquals(rows, Rows(Vector("kate" -> AccountStatus.Disabled, "lena" -> AccountStatus.Disabled), Vector(Some("kate"), Some("lena")), Map.empty))
  }

  test("a change of the administrator flag takes no exclusion of the directory: a sign-in of that account waits for it by the account's own exclusion, and leaves the flag as it was set") {
    val adam = prepared()
    val mona = person("mona", "staff")
    committed(signIn(mona))
    val (flagged, signedIn) = behind(c => core(c).setAdmin(adam, "mona", true, "synthetic admin password"), signIn(mona))
    assertEquals((flagged, account(signedIn)), (Completed(()), ("mona", false)))
    assertEquals(committed(c => new PostgresImperativeUsers(c).user("mona").map(_.admin)), Some(true))
  }

  test("a reconciliation beside a sign-in of the account it supersedes, in each order: behind the sign-in it ends the session that the sign-in made; ahead of it the sign-in is refused; no session of the account is left") {
    prepared()
    val (nora, olga) = (person("nora", "staff"), person("olga", "staff"))
    Vector(nora, olga).foreach(identity => committed(signIn(identity)))
    val (signedIn, behindIt) = behind(signIn(nora), reconciling(assigning(nora)))
    assertEquals((account(signedIn), behindIt), (("nora", false), (false, Vector(superseded("nora", ReconciledAction.Disabled)))))
    val (ahead, refused) = behind(reconciling(assigning(nora, olga)), signIn(olga))
    assertEquals((ahead, refused), ((false, Vector(superseded("olga", ReconciledAction.Disabled))), ProviderSignIn.Refused(SignInRefusal.Disabled, Some("olga"))))
    assertEquals(rows, Rows(Vector("nora" -> AccountStatus.Disabled, "olga" -> AccountStatus.Disabled), Vector(Some("nora"), Some("olga")), Map.empty))
  }

  test("a reconciliation beside a token issue of the account it supersedes, in each order: it waits for the issue by the account's own exclusion and revokes the token it then finds; ahead of it, the issue finds no session; no token of the account authenticates") {
    prepared()
    val (pola, rosa) = (person("pola", "staff"), person("rosa", "staff"))
    def session(identity: ExternalIdentity): AccountCredential = committed(signIn(identity)) match {
      case ProviderSignIn.Established(signedIn, true) => signedIn.session.credential
      case other => fail(s"expected an account made and signed in, got $other")
    }
    val (polaSession, rosaSession) = (session(pola), session(rosa))
    def directory(c: Connection): Vector[AccountUser] = ImperativeAccountSql.directory(c, settings, declared)
    def issue(credential: AccountCredential)(c: Connection): Either[String, String] =
      try Right(AccountSql.issue(c, directory(c), credential, "Race client").secret) catch { case AccountFailure(code) => Left(code) }
    val (issued, behindIt) = behind(issue(polaSession), reconciling(assigning(pola)))
    assertEquals((issued.isRight, behindIt), (true, (false, Vector(superseded("pola", ReconciledAction.Disabled)))))
    val (ahead, refused) = behind(reconciling(assigning(pola, rosa)), issue(rosaSession))
    assertEquals((ahead, refused), ((false, Vector(superseded("rosa", ReconciledAction.Disabled))), Left("unauthorized")))
    assertEquals(committed(c => (issued.toOption.flatMap(AccountSql.bearer(c, directory(c), _)), new PostgresAccounts(c).allTokens.map(row => row.owner -> row.revoked))),
      (None, Vector("pola" -> true)))
    assertEquals(rows.sessions, Map.empty[String, Int])
  }

  test("two reconciliations at once: the one behind finds the store at rest") {
    prepared()
    val (sara, tess) = (person("sara", "staff"), person("tess", "guests"))
    Vector(sara, tess).foreach(identity => committed(signIn(identity)))
    val configured = assigning(sara, tess)
    val (first, second) = behind(reconciling(configured), reconciling(configured))
    assertEquals(first, (false, Vector(superseded("sara", ReconciledAction.Disabled), superseded("tess", ReconciledAction.Deleted))))
    assertEquals(second, (false, Vector.empty[Reconciled]))
    assertEquals(rows, Rows(Vector("sara" -> AccountStatus.Disabled), Vector(Some("sara")), Map.empty))
  }
}
