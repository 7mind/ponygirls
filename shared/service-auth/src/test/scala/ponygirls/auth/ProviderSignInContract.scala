package ponygirls.auth

import distage.{DIKey, ModuleDef}
import distage.StandardAxis.Repo
import io.circe.Json
import izumi.distage.testkit.model.TestConfig
import java.net.URI
import java.time.{Duration, Instant}
import java.time.temporal.ChronoUnit
import ponygirls.auth.sso.*
import scala.collection.mutable
import zio.Task

/** The sign-in of an identity that a provider vouched for (`ImperativeAccounts.providerSignIn`) and what the other
  * operations of the imperative core do with an account it made, specified once and run on every store: the core over
  * the store's own rows, and the library's own sessions as the store gives them to a service, so that a session's end
  * is set and judged by the store's clock. The contract watches the calls the core makes of both.
  *
  * A suite of a store binds its fixture for `Repo.Prod` in `production`: the one over the public parts of the store
  * (`ImperativeFixture.library`). */
abstract class ProviderSignInContract(repo: Repo.AxisChoiceDef) extends AccountSpec(repo) {
  import AccountOutcome.{Completed, Rejected}
  import AccountRejection.*

  protected def production: ModuleDef
  protected final def fixtures: ModuleDef = new ModuleDef {
    make[AccountKeys].fromResource(() => AccountKeys.temporary("provider-sign-in-"))
    make[ImperativeFixture].tagged(Repo.Dummy).from[MemoryLibraryFixture]
    include(production)
  }
  override protected def config: TestConfig = {
    val base = super.config
    base.copy(memoizationRoots = base.memoizationRoots + DIKey[AccountKeys])
  }

  private val password = "synthetic account password"
  private val newPassword = "synthetic replacement password"
  private val secretText = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val start = Instant.parse("2026-01-01T00:00:00Z")
  private val acme = ProviderName.parse("acme").get
  private val kind = ProviderKindName.parse("oidc").get
  private val memberOf = AttributeName.parse("memberOf").get
  private val fingerprint = ProviderFingerprint.of(kind, Json.obj("issuer" -> Json.fromString("https://issuer.example.org")), Vector("synthetic client secret"))
  private val laterFingerprint = ProviderFingerprint.of(kind, Json.obj("issuer" -> Json.fromString("https://issuer.example.org")), Vector("synthetic rotated secret"))
  private def named(text: String): RuleName = RuleName.parse(text).get
  private def groupRule(name: String, group: String, outcome: RuleOutcome): AdmissionRule =
    AdmissionRule(named(name), acme, RuleSubject.Asserting(Vector(Requirement(memberOf, Set(group)))), outcome)

  /** The imperative rows as the core asks for them, each call noted. */
  private final class WatchedRows(rows: ImperativeUserRepository, calls: mutable.ArrayBuffer[String]) extends ImperativeUserRepository {
    private def noted[A](call: String)(answer: => A): A = { calls += call; answer }
    def lockDirectory(): Unit = noted("lockDirectory")(rows.lockDirectory())
    def users: Vector[StoredImperativeUser] = noted("users")(rows.users)
    def user(id: String): Option[StoredImperativeUser] = noted("user")(rows.user(id))
    def insertUser(row: StoredImperativeUser): Unit = noted(s"insertUser:${row.id}")(rows.insertUser(row))
    def updateUser(row: StoredImperativeUser): Unit = noted(s"updateUser:${row.id}")(rows.updateUser(row))
    def deleteUser(id: String): Unit = noted(s"deleteUser:$id")(rows.deleteUser(id))
    def enrollments: Vector[StoredEnrollment] = noted("enrollments")(rows.enrollments)
    def enrollmentByDigest(digest: String): Option[StoredEnrollment] = noted("enrollmentByDigest")(rows.enrollmentByDigest(digest))
    def putEnrollment(row: StoredEnrollment): Unit = noted("putEnrollment")(rows.putEnrollment(row))
    def deleteEnrollment(id: String): Unit = noted("deleteEnrollment")(rows.deleteEnrollment(id))
    def deleteExpiredEnrollments(now: Instant): Unit = noted("deleteExpiredEnrollments")(rows.deleteExpiredEnrollments(now))
    override def identities: Vector[StoredIdentity] = noted("identities")(rows.identities)
    override def identity(key: IdentityKey): Option[StoredIdentity] = noted("identity")(rows.identity(key))
    override def putIdentity(row: StoredIdentity): Unit = noted("putIdentity")(rows.putIdentity(row))
    override def deleteIdentity(key: IdentityKey): Unit = noted("deleteIdentity")(rows.deleteIdentity(key))
  }
  /** A service's sessions in front of the library's: every call passed on, those that take an exclusion, make a
    * session or tell an activation noted. */
  private final class WatchedSessions(library: AccountSessions, calls: mutable.ArrayBuffer[String]) extends AccountSessions {
    def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = {
      calls += s"lockOwners:${declarative.sorted.mkString(",")}|${imperative.sorted.mkString(",")}"
      library.lockOwners(declarative, imperative)
    }
    def sessionOwner(secret: String): Option[String] = library.sessionOwner(secret)
    def live(session: AccountCredential): Boolean = library.live(session)
    def establish(user: AccountUser, replaced: Option[String]): AccountSession = { calls += s"establish:${user.id}"; library.establish(user, replaced) }
    override def establishEnding(user: AccountUser, replaced: Option[String], lifetime: Duration): AccountSession = {
      calls += s"establishEnding:${user.id}"
      library.establishEnding(user, replaced, lifetime)
    }
    def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = library.revokeSessions(userId, keep)
    def revokeTokens(userId: String): Unit = library.revokeTokens(userId)
    def activated(user: AccountUser): Unit = { calls += s"activated:${user.id}"; library.activated(user) }
    def updated(user: AccountUser): Unit = library.updated(user)
    override def adminChanged(userId: String): Unit = library.adminChanged(userId)
  }

  private final class Scope(val core: ImperativeAccounts, shared: Accounts, val users: ImperativeUserRepository, val rows: AccountRepository) {
    def browser(secret: String): Boolean = shared.browser(core.directory, secret).nonEmpty
    /** A session without an end, as a password sign-in makes one and as every release before made every session. */
    def endless(id: String): AccountSession = shared.establish(core.directory, id, None).session
  }
  /** Every imperative row with every value, the identity rows and the enrollments: what a refusal must leave as it was. */
  private final case class Held(users: Vector[AccountRecord], identities: Vector[StoredIdentity], enrollments: Vector[StoredEnrollment])

  private final class World(backend: ImperativeBackend, library: LibraryParts, val keys: AccountKeys) {
    /** The clock of the core. The stores have clocks of their own, which no case moves. */
    val clock = new AccountTransferSupport.MovableClock(start)
    private val derivations = new PasswordDerivations(UnitsOpen.hasher(FastPasswordHasher))
    private val declaredHash = FastPasswordHasher.hash(password.toCharArray)
    // The configuration, which every unit reads as it is then. A rule that denies stands before the broader ones.
    var master = true
    var configured = true
    var providers = Vector(ConfiguredProvider(acme, kind, true, "Acme sign-in", fingerprint, None))
    var rules = Vector(groupRule("leavers", "leavers", RuleOutcome.Deny), groupRule("staff", "staff", RuleOutcome.Admit), groupRule("guests", "guests", RuleOutcome.Review))
    var otherwise = RuleOutcome.Deny
    var lifetime = Duration.ofDays(7)
    var assigned = Map.empty[IdentityKey, String]
    var maxUsers = 100
    var requireApproval = false
    def settings: Option[ImperativeSettings] = Option.when(master)(ImperativeSettings("contract", true, requireApproval, true, maxUsers, Duration.ofHours(24), "Contract",
      Set("payroll"), keys.primaryVault,
      Option.when(configured)(ExternalSignIn(URI.create("https://tool.example.org"), providers, rules, otherwise, lifetime, PasswordForm.Shown, assigned))))
    val declared: DeclaredDirectory = DeclaredDirectory(Vector(
      AccountUser("root", "human", "Root", Some("root"), Some(declaredHash), true, AccountOrigin.Declarative),
      AccountUser("Ops", "human", "Operations", Some("Dora"), Some(declaredHash), true, AccountOrigin.Declarative),
      AccountUser("idle", "human", "Idle", Some("idle"), Some(declaredHash), false, AccountOrigin.Declarative),
      AccountUser("robot", "agent", "Robot", None, None, true, AccountOrigin.Declarative)), Set("root"))
    val retained = mutable.Set.empty[String]
    /** The calls the core made of the imperative rows and of the sessions, in their order. */
    val calls = mutable.ArrayBuffer.empty[String]
    backend.transaction((_, rows) => new Accounts(rows, clock).reconcile(declared.users))

    /** One operation: `work` in a unit of the backend, and again in a new one for each password derivation it asks
      * for, made between them; only the last commits. The units are counted for the guard of Q266. */
    def scope[A](work: Scope => A): A = derivations.blocking { derived =>
      backend.transaction { (users, rows) =>
        UnitsOpen.unit[Unit, A] { _ =>
          lazy val core: ImperativeAccounts = new ImperativeAccounts(new WatchedRows(users, calls), settings, declared, sessions, name => retained(name), derived, clock)
          lazy val sessions: AccountSessions = new WatchedSessions(library.sessions(() => core.directory), calls)
          work(new Scope(core, new Accounts(rows, clock), users, rows))
        }(())
      }
    }
    def apply[A](work: ImperativeAccounts => A): A = scope(inner => work(inner.core))

    def now: Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
    def tick(): Unit = clock.advance(Totp.StepSeconds)
    def code(secret: String): String = Totp.code(Totp.decodeSecret(secret).get, Totp.stepAt(clock.instant()))
    def credentials: NewCredentials = NewCredentials(password, secretText, code(secretText), false)
    def email(name: String): String = s"$name@example.test"

    /** An identity of the provider `acme` in the scope `tenant-one`, as the provider reports and asserts it now. */
    def person(subject: String, login: String, groups: String*): ExternalIdentity = ExternalIdentity(IdentityKey(acme, "tenant-one", subject),
      IdentityDisplay(Some(login), Some(s"$login of Acme"), Some(s"$login@example.org")), Asserted(Map(memberOf -> groups.toSet)))
    def attempt(identity: ExternalIdentity, builtFrom: ProviderFingerprint, previous: Option[String], applications: Boolean): AccountOutcome[ProviderSignIn] =
      apply(_.providerSignIn(identity, builtFrom, previous, applications))
    def signInWith(identity: ExternalIdentity, previous: Option[String], applications: Boolean): ProviderSignIn =
      completed(attempt(identity, fingerprint, previous, applications))
    def signIn(identity: ExternalIdentity): ProviderSignIn = signInWith(identity, None, applications = true)
    /** A sign-in that answers a session, and whether it made the account. */
    def established(identity: ExternalIdentity): (SignedIn, Boolean) = signIn(identity) match {
      case ProviderSignIn.Established(signedIn, created) => signedIn -> created
      case other => fail(s"expected a session, got $other")
    }
    /** The username of the account that a first sign-in of this identity makes, the rules admitting it. */
    def username(subject: String, login: String): String = established(person(subject, login, "staff")) match {
      case (signedIn, true) => signedIn.user.id
      case (signedIn, false) => fail(s"${signedIn.user.id} was not made by this sign-in")
    }
    /** An account with a password and an authenticator of its own. */
    def signup(name: String): AccountOutcome[SignupResult] = apply(_.signup(name, email(name), credentials, None))
    def login(name: String, secret: String): AccountOutcome[SignedIn] = apply(_.login(name, secret, None, None)) match {
      case LoginDecision.Imperative(outcome) => outcome
      case LoginDecision.NotImperative => fail(s"login $name was not handled as imperative")
    }

    def stored(name: String): Option[StoredImperativeUser] = scope(_.users.user(name))
    def row(name: String): StoredImperativeUser = stored(name).getOrElse(fail(s"no row for $name"))
    /** The row with every value of it, for a comparison of the whole row. */
    def record(name: String): AccountRecord = new AccountRecord.Imperative(row(name))
    def identity(key: IdentityKey): Option[StoredIdentity] = scope(_.users.identity(key))
    def held: Held = scope(inner => Held(inner.users.users.map(new AccountRecord.Imperative(_)), inner.users.identities, inner.users.enrollments))
    def live(session: AccountSession): Boolean = scope(_.browser(session.secret))
    def sessionCount(name: String): Int = scope(_.rows.ownerSessions(name).size)
    def listed(id: String): ListedAccount = completed(apply(_.listUsers(root))).find(_.id == id).getOrElse(fail(s"$id is not listed"))
    def standing(id: String): Option[SignInStanding] = listed(id).signIn.flatMap(_.standing)
    /** The declared administrator's session. Established here, so that no case opens a unit inside another. */
    val rootSession: AccountSession = scope(_.endless("root"))
    val root: AccountCredential = rootSession.credential
    calls.clear()
  }

  /** A case, under the guard of Q266 from its first unit to its last: a password derivation made on a thread that is
    * running the work of a unit fails the case, whatever it asserts itself. */
  private def withWorld(fixture: ImperativeFixture, keys: AccountKeys)(body: World => Unit): Task[Unit] = withinCase(UnitsOpen.guarded {
    fixture.withBackend(backend => body(new World(backend, fixture.library.getOrElse(fail("the fixture gives no public parts of its store")), keys)))
  })
  private def rejected(reason: AccountRejection): AccountOutcome[Nothing] = Rejected(reason, None)
  private def completed[A](outcome: AccountOutcome[A]): A = outcome match {
    case Completed(value) => value
    case other => fail(s"expected a completed operation, got $other")
  }
  private def counters(row: StoredImperativeUser): (Int, Int, Int) = (row.passwordFailures.failures, row.totpFailures.failures, row.recoveryFailures.failures)
  /** The exclusions the core took, and what it told and asked of the sessions, in their order. */
  private def exclusionsAndSessions(world: World): Vector[String] =
    world.calls.toVector.filter(call => Vector("lock", "activated", "establish").exists(call.startsWith))

  "1 a first sign-in that a rule admits makes an account without credentials of its own, its activation, a session and the identity row in one unit, under the directory's exclusion and one call for the owners, and derives nothing" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val ursula = world.person("subject-ursula", "Ursula.K", "staff")
      val signedIn = UnitsOpen.outside("a provider sign-in", 0)(world.signIn(ursula)) match {
        case ProviderSignIn.Established(session, true) => session
        case other => fail(s"expected an account made and signed in, got $other")
      }
      assertEquals(exclusionsAndSessions(world), Vector("lockDirectory", "lockOwners:|ursula-k", "activated:ursula-k", "establishEnding:ursula-k"))
      val row = world.row("ursula-k")
      assertEquals(signedIn.user, AccountUser("ursula-k", "human", "ursula-k", Some("ursula-k"), Some(row.passwordHash), true, AccountOrigin.Imperative))
      assertEquals((row.status, row.email, row.totpLastStep, row.totpRequired, row.admin, row.createdVia, row.createdBy, row.approvedBy, row.approvedAt),
        (AccountStatus.Active, "Ursula.K@example.org", ImperativeAccounts.NoAuthenticator, false, false, CreatedVia.Signup, None, None, None))
      assertEquals((row.createdAt, row.credentialsAt, row.updatedAt, counters(row)), (world.now, world.now, world.now, (0, 0, 0)))
      assert(!row.ownCredentials && Password.validHash(row.passwordHash))
      // The sealed secret is one the vault opens: the row is read as any row is.
      assertEquals(world.keys.primaryVault.open(row.id, row.totp).length, Totp.SecretBytes)
      assertEquals(world.identity(ursula.key), Some(StoredIdentity(ursula.key, Some("ursula-k"), Some("Ursula.K"), Some("Ursula.K of Acme"), Some("Ursula.K@example.org"),
        RuleOutcome.Admit, Some("staff"), world.now, world.now)))
      assert(world.live(signedIn.session))
      // The next sign-in finds the account, replaces the session it is shown and makes nothing.
      world.calls.clear()
      world.signInWith(ursula, Some(signedIn.session.secret), applications = true) match {
        case ProviderSignIn.Established(second, false) =>
          assertEquals(second.user, signedIn.user)
          assertEquals((world.live(second.session), world.live(signedIn.session), world.sessionCount("ursula-k")), (true, false, 1))
        case other => fail(s"expected a session of the account, got $other")
      }
      assertEquals(exclusionsAndSessions(world), Vector("lockDirectory", "lockOwners:|ursula-k", "establishEnding:ursula-k"))
      // An address the provider did not report, or one that is none, is stored as the address that names no mailbox.
      val (noAddress, _) = world.established(world.person("subject-vera", "vera", "staff").copy(display = IdentityDisplay(Some("vera"), None, None)))
      val (badAddress, _) = world.established(world.person("subject-wim", "wim", "staff").copy(display = IdentityDisplay(Some("wim"), None, Some("wim at example"))))
      assertEquals(Vector(noAddress, badAddress).map(session => world.row(session.user.id).email), Vector.fill(2)(ImperativePolicy.UnreportedEmail))
    }
  }

  "2 the owner of the presented session is taken with the new owner in the one call, after the directory; a session of another account that the browser held is replaced" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.calls.clear()
      val (ursula, _) = UnitsOpen.outside("a provider sign-in", 0)(world.signInWith(world.person("subject-ursula", "ursula", "staff"), Some(world.rootSession.secret), applications = true)) match {
        case ProviderSignIn.Established(session, created) => session -> created
        case other => fail(s"expected a session, got $other")
      }
      assertEquals(world.calls.toVector.filter(_.startsWith("lock")), Vector("lockDirectory", "lockOwners:root|ursula"))
      assertEquals((world.live(ursula.session), world.live(world.rootSession)), (true, false))
      val (vera, _) = world.established(world.person("subject-vera", "vera", "staff"))
      world.calls.clear()
      world.signInWith(world.person("subject-ursula", "ursula", "staff"), Some(vera.session.secret), applications = true)
      assertEquals(world.calls.toVector.filter(_.startsWith("lock")), Vector("lockDirectory", "lockOwners:|ursula,vera"))
      assertEquals((world.live(vera.session), world.sessionCount("ursula")), (false, 2))
    }
  }

  "3 a sign-in that the rules send to review makes an application and no session: one a rule names whatever the window says, one by `otherwise` only while the window has room; a later sign-in finds it waiting, and one that a rule admits activates it" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.otherwise = RuleOutcome.Review
      val gina = world.person("subject-gina", "gina", "guests")
      assertEquals(world.signInWith(gina, None, applications = false), ProviderSignIn.Waiting("gina", created = true, byRule = true))
      val application = world.row("gina")
      assertEquals((application.status, application.ownCredentials, application.approvedBy, world.sessionCount("gina")), (AccountStatus.Pending, false, None, 0))
      assertEquals(world.identity(gina.key).map(row => (row.account, row.outcome, row.rule, row.createdAt)), Some((Some("gina"), RuleOutcome.Review, Some("guests"), application.createdAt)))
      assert(!world.calls.exists(call => call.startsWith("activated") || call.startsWith("establish")), world.calls)
      // Nobody the rules name: `otherwise` sends to review.
      assertEquals(world.signInWith(world.person("subject-sam", "sam"), None, applications = true), ProviderSignIn.Waiting("sam", created = true, byRule = false))
      val before = world.held
      assertEquals(world.signInWith(world.person("subject-lars", "lars"), None, applications = false), ProviderSignIn.Deferred)
      assertEquals(world.held, before)
      // The application waits: every later sign-in is told so, also with the window full, and its check is recorded.
      world.tick()
      assertEquals(world.signInWith(world.person("subject-sam", "sam"), None, applications = false), ProviderSignIn.Waiting("sam", created = false, byRule = false))
      assertEquals(world.signInWith(gina, None, applications = false), ProviderSignIn.Waiting("gina", created = false, byRule = true))
      assertEquals(world.identity(gina.key).map(row => (row.createdAt, row.checkedAt)), Some((application.createdAt, world.now)))
      assertEquals((world.standing("gina"), world.sessionCount("gina")), (Some(SignInStanding.Waiting), 0))
      // The provider now asserts what a rule admits: the application becomes an account, with no approver.
      world.tick()
      world.calls.clear()
      val (session, created) = world.established(world.person("subject-gina", "gina", "guests", "staff"))
      val activated = world.row("gina")
      assertEquals((created, session.user.id, activated.status, activated.approvedBy, activated.createdAt, activated.updatedAt),
        (false, "gina", AccountStatus.Active, None, application.createdAt, world.now))
      assertEquals(exclusionsAndSessions(world), Vector("lockDirectory", "lockOwners:|gina", "activated:gina", "establishEnding:gina"))
      assertEquals((world.live(session.session), world.standing("gina")), (true, Some(SignInStanding.Admitted)))
    }
  }

  "4 nothing overrides a rule that denies: it is not skipped for a broader rule that admits after it, a stranger it names leaves no row, and an account it comes to name gets no session and is marked" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.rules = world.rules :+ AdmissionRule(named("everyone"), acme, RuleSubject.Everyone, RuleOutcome.Admit)
      val before = world.held
      assertEquals(world.signIn(world.person("subject-lea", "lea", "staff", "leavers")), ProviderSignIn.Refused(SignInRefusal.Denied, None))
      assertEquals(world.held, before)
      val nora = world.person("subject-nora", "nora")
      val (session, _) = world.established(nora)
      assertEquals(world.identity(nora.key).map(_.rule), Some(Some("everyone")))
      world.tick()
      assertEquals(world.signIn(world.person("subject-nora", "nora", "leavers")), ProviderSignIn.Refused(SignInRefusal.Denied, Some("nora")))
      assertEquals(world.identity(nora.key).map(row => (row.account, row.outcome, row.rule, row.checkedAt)), Some((Some("nora"), RuleOutcome.Deny, Some("leavers"), world.now)))
      assertEquals((world.sessionCount("nora"), world.standing("nora")), (1, Some(SignInStanding.Denied)))
      // The session it had runs to its end: the refusal ends none.
      assert(world.live(session.session))
      // Without the broad rule, whom no rule names `otherwise` decides: it denies.
      world.rules = world.rules.dropRight(1)
      val unnamed = world.held
      assertEquals(world.signIn(world.person("subject-owen", "owen", "choir")), ProviderSignIn.Refused(SignInRefusal.Denied, None))
      assertEquals(world.held, unnamed)
    }
  }

  "5 a disabled account gets no session whatever the rules say, and its check is recorded; enabled again it signs in" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val dana = world.person("subject-dana", "dana", "staff")
      val (session, _) = world.established(dana)
      completed(world(_.setEnabled(world.root, "dana", false)))
      assert(!world.live(session.session))
      world.tick()
      assertEquals(world.signIn(dana), ProviderSignIn.Refused(SignInRefusal.Disabled, Some("dana")))
      assertEquals((world.sessionCount("dana"), world.row("dana").status), (0, AccountStatus.Disabled))
      assertEquals(world.identity(dana.key).map(row => (row.outcome, row.checkedAt)), Some((RuleOutcome.Admit, world.now)))
      completed(world(_.setEnabled(world.root, "dana", true)))
      assertEquals(world.established(dana)._2, false)
    }
  }

  "6 an active account that the rules send to review waits for an administrator: the approval is stored on it and changes nothing else, and review then signs it in; an account with credentials of its own is not this approval's" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.established(world.person("subject-rita", "rita", "staff"))
      val reviewed = world.person("subject-rita", "rita", "guests")
      world.tick()
      assertEquals(world.signIn(reviewed), ProviderSignIn.Waiting("rita", created = false, byRule = true))
      assertEquals((world.standing("rita"), world.sessionCount("rita")), (Some(SignInStanding.Waiting), 1))
      val before = world.row("rita")
      world.tick()
      world.calls.clear()
      completed(world(_.approve(world.root, "rita")))
      val approved = world.row("rita")
      assertEquals((approved.approvedBy, approved.approvedAt, approved.updatedAt), (Some("root"), Some(world.now), world.now))
      assertEquals(new AccountRecord.Imperative(approved.copy(approvedBy = None, approvedAt = None, updatedAt = before.updatedAt)): AccountRecord, new AccountRecord.Imperative(before))
      assert(!world.calls.exists(_.startsWith("activated")), "an account that is active is not activated again")
      assertEquals(world.established(reviewed)._2, false)
      assertEquals((world.standing("rita"), world.sessionCount("rita")), (Some(SignInStanding.Approved), 2))
      // The approval is stored once; a second one finds no application.
      assertEquals(world(_.approve(world.root, "rita")), rejected(NotFound))
      assertEquals(world.signIn(world.person("subject-rita", "rita", "guests", "leavers")), ProviderSignIn.Refused(SignInRefusal.Denied, Some("rita")))
      // An active account that signed up with a password was never an application, and is none now.
      assert(world.signup("paula").isInstanceOf[Completed[?]])
      assertEquals(world(_.approve(world.root, "paula")), rejected(NotFound))
      assertEquals(world.row("paula").approvedBy, None)
    }
  }

  "7 a waiting application that a rule admits after configuration or retained data claimed its name is deleted with its identity row, and the next sign-in is a first one under another name" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val gina = world.person("subject-gina", "gina", "guests")
      assertEquals(world.signIn(gina), ProviderSignIn.Waiting("gina", created = true, byRule = true))
      world.retained += "gina"
      // Sent to review it still waits: only an admission needs the name.
      assertEquals(world.signIn(gina), ProviderSignIn.Waiting("gina", created = false, byRule = true))
      val admitted = world.person("subject-gina", "gina", "staff")
      assertEquals(world.signIn(admitted), ProviderSignIn.Superseded)
      assertEquals((world.stored("gina"), world.identity(gina.key)), (None, None))
      val (session, created) = world.established(admitted)
      assertEquals((created, session.user.id), (true, "gina-2"))
      assertEquals(world.identity(gina.key).flatMap(_.account), Some("gina-2"))
    }
  }

  "8 the cap of rows bounds every account a sign-in would make, and no account an identity has; twenty candidates that are taken leave no name, and nothing is written for either" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.retained ++= ProviderUsername.candidates("nadia")
      val nadia = world.person("subject-nadia", "nadia", "staff")
      val unnamed = world.held
      assertEquals(world.signIn(nadia), ProviderSignIn.Refused(SignInRefusal.NoName, None))
      assertEquals(world.held, unnamed)
      // The candidates are tried in their order: of two that are free the earlier one is the name.
      world.retained --= Vector("nadia-7", "nadia-20")
      assertEquals(world.username("subject-nadia", "nadia"), "nadia-7")
      // Rows of every status count: an account and an application reach a cap of two.
      world.maxUsers = 2
      assertEquals(world.signIn(world.person("subject-gina", "gina", "guests")), ProviderSignIn.Waiting("gina", created = true, byRule = true))
      val full = world.held
      assertEquals(world.signIn(world.person("subject-olga", "olga", "staff")), ProviderSignIn.Refused(SignInRefusal.Full, None))
      assertEquals(world.signIn(world.person("subject-pat", "pat", "guests")), ProviderSignIn.Refused(SignInRefusal.Full, None))
      assertEquals(world.held, full)
      assertEquals(world.established(nadia)._2, false)
    }
  }

  "9 every rule of the name space makes a candidate unavailable: a reserved name, built in or configured, a declared id or login in whatever case, a retained identity, a pending invitation, a row of any status; an invitation past its end holds no name" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      assertEquals(world.username("subject-1", "admin"), "admin-2")
      assertEquals(world.username("subject-2", "payroll"), "payroll-2")
      assertEquals(world.username("subject-3", "root"), "root-2")
      assertEquals(world.username("subject-4", "OPS"), "ops-2")
      assertEquals(world.username("subject-5", "dora"), "dora-2")
      world.retained += "hilda"
      assertEquals(world.username("subject-6", "hilda"), "hilda-2")
      completed(world(_.issueInvitation(world.root, "ivan")))
      assertEquals(world.username("subject-7", "ivan"), "ivan-2")
      // An account, the same account disabled, and an application.
      assertEquals(world.username("subject-8", "kim"), "kim")
      assertEquals(world.username("subject-9", "kim"), "kim-2")
      completed(world(_.setEnabled(world.root, "kim", false)))
      assertEquals(world.username("subject-10", "kim"), "kim-3")
      assertEquals(world.signIn(world.person("subject-11", "lou", "guests")), ProviderSignIn.Waiting("lou", created = true, byRule = true))
      assertEquals(world.username("subject-12", "lou"), "lou-2")
      // The invitation of a name ends after a day here; the sign-in that follows deletes it and takes the name.
      completed(world(_.issueInvitation(world.root, "olaf")))
      world.clock.advance(25 * 3600)
      assertEquals(world.username("subject-13", "olaf"), "olaf")
      assertEquals(world.username("subject-14", "ivan"), "ivan")
    }
  }

  "10 an identity is never matched by what it reports: one that reports the login and the address of an existing account gets another account, and a username is derived once" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      assert(world.signup("alice").isInstanceOf[Completed[?]])
      val (alice, sessions) = (world.record("alice"), world.sessionCount("alice"))
      val reporting = ExternalIdentity(IdentityKey(acme, "tenant-one", "subject-other"), IdentityDisplay(Some("alice"), Some("Alice"), Some(world.email("alice"))),
        Asserted(Map(memberOf -> Set("staff"))))
      val (session, created) = world.established(reporting)
      assertEquals((created, session.user.id), (true, "alice-2"))
      assertEquals((world.record("alice"), world.sessionCount("alice")), (alice, sessions))
      // Renamed at the provider, the first identity keeps its account, and the name it had there gives it to nobody.
      val (walter, _) = world.established(world.person("subject-walter", "walter", "staff"))
      completed(world(_.changeEmail(walter.session.credential, "walter@elsewhere.example")))
      val made = world.row("walter").createdAt
      world.tick()
      val (renamed, again) = world.established(world.person("subject-walter", "walt", "staff"))
      assertEquals((again, renamed.user.id), (false, "walter"))
      assertEquals(world.identity(IdentityKey(acme, "tenant-one", "subject-walter")), Some(StoredIdentity(IdentityKey(acme, "tenant-one", "subject-walter"), Some("walter"),
        Some("walt"), Some("walt of Acme"), Some("walt@example.org"), RuleOutcome.Admit, Some("staff"), made, world.now)))
      // The account's address is the account's: a later sign-in does not write it again.
      assertEquals(world.row("walter").email, "walter@elsewhere.example")
      assertEquals(world.username("subject-second", "walter"), "walter-2")
    }
  }

  "11 an identity row binds the account it was written for and not a name: left behind by a deleted application it signs nobody in, whether a password account or a later account of another identity took the name, and with the name free the next sign-in makes an account that the one after it finds" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      /** An application of this identity whose row a release before deleted: that release deletes the user row alone. */
      def leftBehind(subject: String, login: String): ExternalIdentity = {
        val identity = world.person(subject, login, "guests")
        assertEquals(world.signIn(identity), ProviderSignIn.Waiting(login, created = true, byRule = true))
        world.scope(_.users.deleteUser(login))
        assertEquals(world.identity(identity.key).flatMap(_.account), Some(login))
        identity
      }
      // A sign-up takes the name and is approved.
      val xenia = leftBehind("subject-xenia", "xenia")
      world.requireApproval = true
      assertEquals(world.signup("xenia"), Completed(SignupResult.Pending))
      completed(world(_.approve(world.root, "xenia")))
      val (taken, sessions) = (world.record("xenia"), world.sessionCount("xenia"))
      world.tick()
      // Denied, the identity is a stranger and not that account; sent to review, it applies under another name.
      assertEquals(world.signIn(world.person("subject-xenia", "xenia", "leavers")), ProviderSignIn.Refused(SignInRefusal.Denied, None))
      assertEquals(world.signIn(xenia), ProviderSignIn.Waiting("xenia-2", created = true, byRule = true))
      val (session, created) = world.established(world.person("subject-xenia", "xenia", "staff"))
      assertEquals((created, session.user.id), (false, "xenia-2"))
      assertEquals((world.record("xenia"), world.sessionCount("xenia")), (taken, sessions))
      assertEquals(world.identity(xenia.key).flatMap(_.account), Some("xenia-2"))
      assertEquals(world.listed("xenia").signIn, Some(ListedSignIn(Vector.empty, None)))

      // Another identity's first sign-in makes an account of the name: it has no credentials of its own either.
      val yara = leftBehind("subject-yara", "yara")
      world.tick()
      val other = world.person("subject-other-yara", "yara", "staff")
      assertEquals(world.username("subject-other-yara", "yara"), "yara")
      world.tick()
      val (own, made) = world.established(world.person("subject-yara", "yara", "staff"))
      assertEquals((made, own.user.id), (true, "yara-2"))
      assertEquals((world.identity(other.key).flatMap(_.account), world.sessionCount("yara")), (Some("yara"), 1))

      // The name is still free: the sign-in makes the account anew and writes the row for it, and the next finds it.
      val zora = leftBehind("subject-zora", "zora")
      world.tick()
      assertEquals(world.signIn(zora), ProviderSignIn.Waiting("zora", created = true, byRule = true))
      assertEquals(world.identity(zora.key).map(_.createdAt), Some(world.now))
      world.tick()
      assertEquals(world.signIn(zora), ProviderSignIn.Waiting("zora", created = false, byRule = true))
    }
  }

  "12 with the master switch off, provider sign-in off, the provider absent or switched off, or built from something else, the sign-in is not found and the store is neither read nor written" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val ursula = world.person("subject-ursula", "ursula", "staff")
      val nothing = world.held
      def notFound(what: String, builtFrom: ProviderFingerprint): Unit = {
        world.calls.clear()
        assertEquals(world.attempt(ursula, builtFrom, None, applications = true), rejected(NotFound), what)
        assertEquals(world.calls.toVector, Vector.empty, what)
      }
      world.master = false
      notFound("the master switch off", fingerprint)
      world.master = true
      world.configured = false
      notFound("provider sign-in off", fingerprint)
      world.configured = true
      notFound("a provider built from something else", laterFingerprint)
      val provider = world.providers
      world.providers = provider.map(_.copy(enabled = false))
      notFound("the provider switched off", fingerprint)
      world.providers = provider.map(_.copy(name = ProviderName.parse("acme-2").get))
      notFound("the provider absent", fingerprint)
      assertEquals(world.held, nothing)
      world.providers = provider
      assertEquals(world.established(ursula)._2, true)
    }
  }

  "13 a session of a provider sign-in ends the configured lifetime after it was made, by the store's clock and not the core's, for an imperative account and for a declared user" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      // The core's clock is a quarter of a century behind every store's.
      world.clock.now = Instant.parse("2001-01-01T00:00:00Z")
      val dora = world.person("subject-dora", "someone")
      world.assigned = Map(dora.key -> "Ops")
      def endOf(session: AccountSession): Instant = world.scope(_.rows.session(session.credential.digest)).flatMap(_.expiresAt).getOrElse(fail("the session has no end"))
      def made(lifetime: Duration, identity: ExternalIdentity): Unit = {
        world.lifetime = lifetime
        val before = world.scope(_.rows.now)
        val (signedIn, _) = world.established(identity)
        val after = world.scope(_.rows.now)
        val end = endOf(signedIn.session)
        assert(!end.isBefore(before.plus(lifetime).truncatedTo(ChronoUnit.MICROS)) && !end.isAfter(after.plus(lifetime)), s"$end is not $lifetime after the store's clock")
        assert(world.live(signedIn.session))
      }
      made(Duration.ofDays(7), world.person("subject-ursula", "ursula", "staff"))
      made(Duration.ofHours(2), world.person("subject-ursula", "ursula", "staff"))
      made(Duration.ofDays(3), dora)
    }
  }

  "14 configuration assigns an identity to a declared user: the user is signed in whatever the rules say of the identity, the row names no account, a user that cannot hold a session is refused, and an identity taken from an imperative account leaves that account without one" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val dora = world.person("subject-dora", "someone", "leavers")
      world.assigned = Map(dora.key -> "Ops")
      world.calls.clear()
      val (session, created) = world.established(dora)
      assertEquals((created, Some(session.user)), (false, world.declared.user("Ops")))
      assertEquals(exclusionsAndSessions(world), Vector("lockDirectory", "lockOwners:Ops|", "establishEnding:Ops"))
      assertEquals(world.identity(dora.key), Some(StoredIdentity(dora.key, None, Some("someone"), Some("someone of Acme"), Some("someone@example.org"), RuleOutcome.Admit, None,
        world.now, world.now)))
      assert(world.live(session.session))
      val first = world.now
      world.tick()
      world.established(dora)
      assertEquals(world.identity(dora.key).map(row => (row.createdAt, row.checkedAt)), Some((first, world.now)))
      assertEquals(world.held.users, Vector.empty)
      // An agent, a disabled user and an id that no user has hold no session: nothing is written for them.
      Vector("robot", "idle", "nobody").foreach { id =>
        val stranger = world.person(s"subject-of-$id", "stranger", "staff")
        world.assigned = Map(stranger.key -> id)
        val before = world.held
        assertEquals(world.signIn(stranger), ProviderSignIn.Refused(SignInRefusal.Disabled, Some(id)), id)
        assertEquals(world.held, before, id)
      }
      // An identity that has an account, and one that has an application, are assigned to declared users.
      world.assigned = Map.empty
      val erin = world.person("subject-erin", "erin", "staff")
      world.established(erin)
      val fay = world.person("subject-fay", "fay", "guests")
      assertEquals(world.signIn(fay), ProviderSignIn.Waiting("fay", created = true, byRule = true))
      val account = world.record("erin")
      world.assigned = Map(erin.key -> "root", fay.key -> "Ops")
      world.tick()
      assertEquals(world.established(erin)._1.user.id, "root")
      assertEquals(world.identity(erin.key).map(row => (row.account, row.outcome, row.rule, row.createdAt)), Some((None, RuleOutcome.Admit, None, world.now)))
      assertEquals((world.record("erin"), world.listed("erin").signIn), (account, Some(ListedSignIn(Vector.empty, None))))
      world.calls.clear()
      assertEquals(world.established(fay)._1.user.id, "Ops")
      assertEquals(world.calls.toVector.filter(_.startsWith("lock")), Vector("lockDirectory", "lockOwners:Ops|fay"))
      assertEquals((world.stored("fay"), world.identity(fay.key).map(_.account)), (None, Some(None)))
    }
  }

  "15 an account without credentials of its own has no way in by a password or a code: the password sign-in knows no such name, recovery accepts no code, its proofs are rejected, no reset is issued for it; its address is its own to change" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val (pia, _) = world.established(world.person("subject-pia", "pia", "staff"))
      val made = world.record("pia")
      Vector(password, "synthetic other password").foreach { secret =>
        assertEquals(UnitsOpen.outside("a password sign-in to an account without credentials", 1)(world.login("pia", secret)), rejected(Unauthorized))
      }
      assertEquals(world.record("pia"), made)
      // The code that the sealed secret gives for this very step: a random secret alone would let it in.
      val secret = world.keys.primaryVault.open("pia", world.row("pia").totp)
      val current = Totp.code(secret, Totp.stepAt(world.clock.instant()))
      assertEquals(world(_.recover("pia", current, newPassword, None)), rejected(Unauthorized))
      assertEquals(counters(world.row("pia")), (0, 0, 1))
      val credential = pia.session.credential
      assertEquals(world(_.changePassword(credential, password, newPassword)), rejected(ProofRejected))
      assertEquals(world(_.replaceTotp(credential, password, secretText, world.code(secretText), None)), rejected(ProofRejected))
      assertEquals(world(_.setTotpRequired(credential, true, current)), rejected(ProofRejected))
      assertEquals(world(_.issueReset(world.root, "pia", password)), rejected(Forbidden))
      assertEquals(world.held.enrollments, Vector.empty)
      val before = world.row("pia")
      world.tick()
      completed(world(_.changeEmail(credential, "pia@elsewhere.example")))
      assertEquals(new AccountRecord.Imperative(world.row("pia")): AccountRecord, new AccountRecord.Imperative(before.copy(email = "pia@elsewhere.example", updatedAt = world.now)))
      assertEquals((world.sessionCount("pia"), world.live(pia.session)), (1, true))
      assert(!world.calls.contains("establish:pia"), "a session without an end was made for an account without credentials of its own")
    }
  }

  "16 a password that a release before gave such an account opens nothing here: the right password is unauthorized and counts nothing, its proofs are rejected, a stored reset is not found, and nothing of the account or its sessions changes; no judgement changes the administrator flag" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val pia = world.person("subject-pia", "pia", "staff")
      world.established(pia)
      // As a release before leaves it after a reset it issued was redeemed there: a real hash, the step kept, and a
      // session without an end under that hash, which this release finds live. The account is made an administrator
      // too, so that it can be asked for the proof of one.
      val known = "synthetic password of a release before"
      val hash = FastPasswordHasher.hash(known.toCharArray)
      val code = Secrets.generate()
      world.scope { inner =>
        inner.users.updateUser(inner.users.user("pia").get.copy(passwordHash = hash, admin = true))
        inner.users.putEnrollment(StoredEnrollment("enrollment-older", Secrets.digest(code), "pia", EnrollmentKind.Reset, "root", world.now, world.now.plusSeconds(3600)))
      }
      val session = world.scope(_.endless("pia"))
      assert(!world.row("pia").ownCredentials && world.live(session))
      val (before, sessions) = (world.held, world.sessionCount("pia"))
      world.calls.clear()
      assertEquals(UnitsOpen.outside("a password sign-in to an account without credentials", 1)(world.login("pia", known)), rejected(Unauthorized))
      val credential = session.credential
      assertEquals(world(_.changePassword(credential, known, newPassword)), rejected(ProofRejected))
      assertEquals(world(_.replaceTotp(credential, known, secretText, world.code(secretText), None)), rejected(ProofRejected))
      assertEquals(world(_.setAdmin(credential, "nobody", true, known)), rejected(ProofRejected))
      assertEquals(world(_.redeemEnrollment(code, None, world.credentials, None)), rejected(NotFound))
      assertEquals((world.held, world.sessionCount("pia"), world.live(session)), (before, sessions, true))
      assert(!world.calls.exists(call => call.startsWith("establish") || call.startsWith("updateUser")), world.calls)
      // The rules sign the account in, send it to review and deny it: the flag an administrator set stays as set.
      world.established(pia)
      world.signIn(world.person("subject-pia", "pia", "guests"))
      world.signIn(world.person("subject-pia", "pia", "leavers"))
      assertEquals(world.row("pia").admin, true)
    }
  }

  "17 a rejection deletes the application with every identity row that names it, the one that binds it and one that a release before left, and no other" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val gina = world.person("subject-gina", "gina", "guests")
      assertEquals(world.signIn(gina), ProviderSignIn.Waiting("gina", created = true, byRule = true))
      val (rita, _) = world.established(world.person("subject-rita", "rita", "staff"))
      val left = StoredIdentity(IdentityKey(acme, "tenant-one", "subject-left"), Some("gina"), None, None, None, RuleOutcome.Review, None, start.minusSeconds(60), start.minusSeconds(60))
      world.scope { inner => inner.users.lockDirectory(); inner.users.putIdentity(left) }
      completed(world(_.reject(world.root, "gina")))
      assertEquals(world.stored("gina"), None)
      assertEquals(world.held.identities.map(_.account), Vector(Some(rita.user.id)))
      // The name is free, and the identity's next sign-in is a first one.
      assertEquals(world.signIn(gina), ProviderSignIn.Waiting("gina", created = true, byRule = true))
    }
  }

  "18 the listings: an account without credentials of its own is listed so, with its identities and where it stands; a declared user with the identities configuration assigns it; without provider sign-in and without a row nothing of it is listed" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.configured = false
      val paula = world.signup("paula") match {
        case Completed(SignupResult.Active(signedIn)) => signedIn
        case other => fail(s"expected an active sign-up, got $other")
      }
      assertEquals(completed(world(_.listUsers(world.root))).map(_.signIn).distinct, Vector(None))
      assertEquals(completed(world(_.profile(paula.session.credential))).identities, Vector.empty)

      world.configured = true
      val ops = ExternalIdentity(IdentityKey(acme, "tenant-one", "subject-ops"), IdentityDisplay(Some("ops-login"), None, None), Asserted(Map.empty))
      world.assigned = Map(ops.key -> "Ops")
      val (pia, _) = world.established(world.person("subject-pia", "pia", "staff"))
      val identity = ListedIdentity(IdentityKey(acme, "tenant-one", "subject-pia"), "Acme sign-in", Some("pia"), Some("pia of Acme"), Some("pia@example.org"), Some(world.now),
        Some(RuleOutcome.Admit), Some("staff"))
      assertEquals(world.listed("pia").signIn, Some(ListedSignIn(Vector(identity), Some(SignInStanding.Admitted))))
      assertEquals(world.listed("paula").signIn, Some(ListedSignIn(Vector.empty, None)))
      assertEquals(world.listed("root").signIn, Some(ListedSignIn(Vector.empty, None)))
      assertEquals(world.listed("Ops").signIn, Some(ListedSignIn(Vector(ListedIdentity(ops.key, "Acme sign-in", None, None, None, None, None, None)), None)))
      assertEquals(completed(world(_.profile(pia.session.credential))),
        AccountProfile(pia.user, false, Some(ProfileDetails("pia@example.org", false, TotpState.Absent, false)), Vector(identity)))
      assertEquals(completed(world(_.profile(paula.session.credential))).imperative, Some(ProfileDetails(world.email("paula"), false, TotpState.Ok, true)))
      // Five refused recoveries put the recovery counter of an account into its lock. Of an account without
      // credentials the counter guards no way in, and the list does not call it locked.
      (1 to 5).foreach { _ =>
        assertEquals(world(_.recover("pia", "000000", newPassword, None)).isInstanceOf[Rejected], true)
        assertEquals(world(_.recover("paula", "000000", newPassword, None)).isInstanceOf[Rejected], true)
      }
      def details(id: String): (Boolean, TotpState, Boolean, Boolean) = world.listed(id).imperative.map(row => (row.totpRequired, row.totp, row.locked, row.ownCredentials))
        .getOrElse(fail(s"$id has no row"))
      assertEquals((details("pia"), details("paula")), ((false, TotpState.Absent, false, false), (false, TotpState.Ok, true, true)))
      // The declared user signs in: its identity has a row, and it stands admitted by its declaration.
      world.tick()
      val (dora, _) = world.established(ops)
      val assignedIdentity = ListedIdentity(ops.key, "Acme sign-in", Some("ops-login"), None, None, Some(world.now), Some(RuleOutcome.Admit), None)
      assertEquals(world.listed("Ops").signIn, Some(ListedSignIn(Vector(assignedIdentity), Some(SignInStanding.Admitted))))
      assertEquals(completed(world(_.profile(dora.session.credential))), AccountProfile(dora.user, false, None, Vector(assignedIdentity)))
      // Provider sign-in is switched off, and the rows are where they were: they are listed, under their provider's name.
      world.configured = false
      assertEquals(world.listed("pia").signIn, Some(ListedSignIn(Vector(identity.copy(label = "acme")), Some(SignInStanding.Admitted))))
      assertEquals(world.listed("Ops").signIn, Some(ListedSignIn(Vector.empty, None)))
    }
  }
}
