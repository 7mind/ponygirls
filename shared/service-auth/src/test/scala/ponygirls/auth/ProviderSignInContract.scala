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
  * From case 19 on: one account for a person whose identity configuration assigns to a declared user. The cases 19
  * to 31 are the cases 1 to 13 of design `20261231-0000`, section 10, in that order.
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
    override def removeUser(id: String): Unit = noted(s"removeUser:$id")(rows.removeUser(id))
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
  /** A service's sessions in front of the library's: every call passed on, and each noted but the two that only read
    * a session. `excluded` runs once the owners' exclusion is taken. */
  private final class WatchedSessions(library: AccountSessions, calls: mutable.ArrayBuffer[String], excluded: () => Unit) extends AccountSessions {
    def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = {
      calls += s"lockOwners:${declarative.sorted.mkString(",")}|${imperative.sorted.mkString(",")}"
      library.lockOwners(declarative, imperative)
      excluded()
    }
    def sessionOwner(secret: String): Option[String] = library.sessionOwner(secret)
    def live(session: AccountCredential): Boolean = library.live(session)
    def establish(user: AccountUser, replaced: Option[String]): AccountSession = { calls += s"establish:${user.id}"; library.establish(user, replaced) }
    override def establishEnding(user: AccountUser, replaced: Option[String], lifetime: Duration): AccountSession = {
      calls += s"establishEnding:${user.id}"
      library.establishEnding(user, replaced, lifetime)
    }
    def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = { calls += s"revokeSessions:$userId"; library.revokeSessions(userId, keep) }
    def revokeTokens(userId: String): Unit = { calls += s"revokeTokens:$userId"; library.revokeTokens(userId) }
    def activated(user: AccountUser): Unit = { calls += s"activated:${user.id}"; library.activated(user) }
    def updated(user: AccountUser): Unit = { calls += s"updated:${user.id}:${user.enabled}"; library.updated(user) }
    override def adminChanged(userId: String): Unit = { calls += s"adminChanged:$userId"; library.adminChanged(userId) }
    override def holds(userId: String): Boolean = { calls += s"holds:$userId"; library.holds(userId) }
  }

  private final class Scope(val core: ImperativeAccounts, shared: Accounts, val users: ImperativeUserRepository, val rows: AccountRepository, val preferences: IndexingPreferences) {
    def browser(secret: String): Boolean = shared.browser(core.directory, secret).nonEmpty
    def bearer(secret: String): Boolean = shared.bearer(core.directory, secret).nonEmpty
    /** A session without an end, as a password sign-in makes one and as every release before made every session. */
    def endless(id: String): AccountSession = shared.establish(core.directory, id, None).session
    def issue(session: AccountSession): AccountIssued = shared.issue(core.directory, session.credential, "Contract client")
    def revoke(session: AccountSession, issued: AccountIssued): Unit = shared.revoke(core.directory, session.credential, issued.token.id)
    def signOut(session: AccountSession): Unit = shared.logout(core.directory, session.secret)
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
    /** The service's indexing policy: an account may choose for itself. */
    private val opting = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    /** The calls the core made of the imperative rows and of the sessions, in their order. */
    val calls = mutable.ArrayBuffer.empty[String]
    /** What another unit, which held an owner's exclusion alone, wrote before the core of a case got that exclusion:
      * written to the rows right after the core's one call for the owners, where the core first reads it. */
    var writtenBefore: ImperativeUserRepository => Unit = _ => ()
    backend.transaction((_, rows) => new Accounts(rows, clock).reconcile(declared.users))

    /** One operation: `work` in a unit of the backend, and again in a new one for each password derivation it asks
      * for, made between them; only the last commits. The units are counted for the guard of Q266. */
    def scope[A](work: Scope => A): A = derivations.blocking { derived =>
      backend.transaction { (users, rows) =>
        UnitsOpen.unit[Unit, A] { _ =>
          lazy val core: ImperativeAccounts = new ImperativeAccounts(new WatchedRows(users, calls), settings, declared, sessions, name => retained(name), derived, clock)
          lazy val sessions: AccountSessions = new WatchedSessions(library.sessions(() => core.directory), calls, () => writtenBefore(users))
          work(new Scope(core, new Accounts(rows, clock), users, rows, library.indexing(IndexingService.Haystack, opting)))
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
    def accounts: Vector[StoredImperativeUser] = scope(_.users.users)
    def live(session: AccountSession): Boolean = scope(_.browser(session.secret))
    def sessionCount(name: String): Int = scope(_.rows.ownerSessions(name).size)
    def listed(id: String): ListedAccount = completed(apply(_.listUsers(root))).find(_.id == id).getOrElse(fail(s"$id is not listed"))
    def standing(id: String): Option[SignInStanding] = listed(id).signIn.flatMap(_.standing)
    def bearer(secret: String): Boolean = scope(_.bearer(secret))

    /** An application: the first sign-in of an identity that a rule sends to review. */
    def applied(subject: String, login: String): ExternalIdentity = {
      val identity = person(subject, login, "guests")
      assertEquals(signIn(identity), ProviderSignIn.Waiting(login, created = true, byRule = true))
      identity
    }
    /** An account that an administrator approved and nobody signed in to. */
    def approved(subject: String, login: String): ExternalIdentity = {
      val identity = applied(subject, login)
      completed(apply(_.approve(root, login)))
      identity
    }
    /** An account in use: made and signed in by a rule that admits. Its identity and its session. */
    def used(subject: String, login: String): (ExternalIdentity, AccountSession) = {
      val identity = person(subject, login, "staff")
      established(identity) match {
        case (signedIn, true) if signedIn.user.id == login => identity -> signedIn.session
        case (signedIn, _) => fail(s"expected the account $login made, got ${signedIn.user.id}")
      }
    }
    /** The administrator flag, by the declared administrator. */
    def promote(id: String): Unit = { completed(apply(_.setAdmin(root, id, true, password))); () }
    /** The account's own indexing choice, over the store's preferences. */
    def choose(session: AccountSession, choice: IndexingChoice): Unit = { completed(scope(inner => inner.core.setIndexingChoice(session.credential, choice, opting, inner.preferences))); () }
    /** An override of an account's indexing, by the declared administrator. */
    def overrule(id: String, choice: IndexingChoice): Unit = { completed(scope(inner => inner.core.setIndexingOverride(root, id, choice, password, inner.preferences))); () }
    /** The identity row as the sign-in of a declared user wrote it in the release before: it names no account, and the
      * account that the row bound stays as it is, without a row that binds it. */
    def strand(identity: ExternalIdentity): Unit = scope { inner =>
      inner.users.lockDirectory()
      inner.users.putIdentity(StoredIdentity(identity.key, None, identity.display.login, identity.display.name, identity.display.email, RuleOutcome.Admit, None, now, now))
    }
    /** One unit of the whole reconciliation: whether more is left for another, and what it changed. */
    def reconcileUnit(): (Boolean, Vector[Reconciled]) = scope(inner => inner.core.reconcileIdentities() -> inner.core.reconciled)
    /** The whole reconciliation as a start makes it, unit after unit until none is left: what the units changed. */
    def reconcile(): Vector[Reconciled] = {
      val (more, changed) = reconcileUnit()
      if (more) changed ++ reconcile() else changed
    }
    /** An operation with what its unit reconciled. */
    def reconciling[A](work: ImperativeAccounts => A): (A, Vector[Reconciled]) = scope(inner => work(inner.core) -> inner.core.reconciled)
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
  private def exclusions(world: World): Vector[String] = world.calls.toVector.filter(_.startsWith("lock"))
  /** What the core told the sessions to end or to know, in its order. */
  private def told(world: World): Vector[String] =
    world.calls.toVector.filter(call => Vector("revoke", "updated", "adminChanged", "activated", "establish").exists(call.startsWith))
  /** The calls that name the account, in their order. */
  private def about(world: World, id: String): Vector[String] = world.calls.toVector.filter(_.split("[:|,]").contains(id))
  private def superseded(by: Option[String]): Option[ListedSuperseded] = Some(ListedSuperseded(by))
  private def changed(account: String, action: ReconciledAction, declared: Option[String]): Reconciled = Reconciled(account, action, declared.map(_ => acme), declared)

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
      assertEquals(world.listed("xenia").signIn, Some(ListedSignIn(Vector.empty, None, None, None, None)))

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

  "14 configuration assigns an identity to a declared user: the user is signed in whatever the rules say of the identity, the row names no account, and a user that cannot hold a session is refused" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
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
      assertEquals(world.listed("pia").signIn, Some(ListedSignIn(Vector(identity), Some(SignInStanding.Admitted), None, None, None)))
      assertEquals(world.listed("paula").signIn, Some(ListedSignIn(Vector.empty, None, None, None, None)))
      assertEquals(world.listed("root").signIn, Some(ListedSignIn(Vector.empty, None, None, None, None)))
      assertEquals(world.listed("Ops").signIn, Some(ListedSignIn(Vector(ListedIdentity(ops.key, "Acme sign-in", None, None, None, None, None, None)), None, None, None, None)))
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
      assertEquals(world.listed("Ops").signIn, Some(ListedSignIn(Vector(assignedIdentity), Some(SignInStanding.Admitted), None, None, None)))
      assertEquals(completed(world(_.profile(dora.session.credential))), AccountProfile(dora.user, false, None, Vector(assignedIdentity)))
      // Provider sign-in is switched off, and the rows are where they were: they are listed, under their provider's name.
      world.configured = false
      assertEquals(world.listed("pia").signIn, Some(ListedSignIn(Vector(identity.copy(label = "acme")), Some(SignInStanding.Admitted), None, None, None)))
      assertEquals(world.listed("Ops").signIn, Some(ListedSignIn(Vector.empty, None, None, None, None)))
    }
  }

  "19 the reconciliation deletes an application whose identity configuration assigns, with every identity row that names it, and tells the service nothing; the identity is then listed under its declared user without values; an application of another identity is untouched until the list finds its identity assigned" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val (fay, gina) = (world.applied("subject-fay", "fay"), world.applied("subject-gina", "gina"))
      // A row that a release before left: it names the application and does not bind it.
      val left = StoredIdentity(IdentityKey(acme, "tenant-one", "subject-left"), Some("fay"), None, None, None, RuleOutcome.Review, None, start.minusSeconds(60), start.minusSeconds(60))
      world.scope { inner => inner.users.lockDirectory(); inner.users.putIdentity(left) }
      val other = (world.record("gina"), world.identity(gina.key))
      world.assigned = Map(fay.key -> "Ops")
      world.calls.clear()
      // With the master switch off the imperative accounts are suspended, and nothing is read of them.
      world.master = false
      assertEquals((world.reconcileUnit(), world.calls.toVector), ((false, Vector.empty), Vector.empty))
      world.master = true
      assertEquals(UnitsOpen.outside("a reconciliation", 0)(world.reconcile()), Vector(changed("fay", ReconciledAction.Deleted, Some("Ops"))))
      assertEquals((exclusions(world), told(world)), (Vector("lockDirectory", "lockOwners:|fay"), Vector.empty))
      assertEquals((world.stored("fay"), world.held.identities.map(_.key)), (None, Vector(gina.key)))
      assertEquals((world.record("gina"), world.identity(gina.key)), other)
      assertEquals(world.listed("Ops").signIn, Some(ListedSignIn(Vector(ListedIdentity(fay.key, "Acme sign-in", None, None, None, None, None, None)), None, None, None, None)))
      world.assigned = world.assigned + (gina.key -> "root")
      // The list reconciles for a live administrator, and for nobody else.
      val (_, session) = world.used("subject-vic", "vic")
      assertEquals(world.reconciling(_.listUsers(session.credential)), (rejected(Forbidden), Vector.empty))
      assertEquals(world.stored("gina").map(_.status), Some(AccountStatus.Pending))
      world.calls.clear()
      val (listed, ended) = world.reconciling(_.listUsers(world.root))
      assertEquals((completed(listed).map(_.id).filter(_ == "gina"), ended), (Vector.empty, Vector(changed("gina", ReconciledAction.Deleted, Some("root")))))
      assertEquals(exclusions(world), Vector("lockDirectory", "lockOwners:root|gina"))
      assertEquals((world.stored("gina"), world.held.identities.flatMap(_.account)), (None, Vector("vic")))
    }
  }

  "20 an account that holds nothing, that no row names and under whose name nothing is retained is deleted when its identity is assigned, whether or not somebody signed in to it: the service is told that it stopped standing before the row is gone, and the row is not written first" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val gina = world.approved("subject-gina", "gina")
      world.assigned = Map(gina.key -> "Ops")
      world.calls.clear()
      assertEquals(world.reconcile(), Vector(changed("gina", ReconciledAction.Deleted, Some("Ops"))))
      assertEquals(about(world, "gina"), Vector("lockOwners:|gina", "holds:gina", "revokeSessions:gina", "revokeTokens:gina", "updated:gina:false", "removeUser:gina"))
      assertEquals((world.stored("gina"), world.held.identities), (None, Vector.empty))
      // One whose applicant tried again while it waited, and one that was signed in to and signed out of.
      val hana = world.applied("subject-hana", "hana")
      world.tick()
      assertEquals(world.signIn(hana), ProviderSignIn.Waiting("hana", created = false, byRule = true))
      completed(world(_.approve(world.root, "hana")))
      val (ivo, ivoSession) = world.used("subject-ivo", "ivo")
      world.scope(_.signOut(ivoSession))
      world.assigned = world.assigned ++ Vector(hana.key -> "Ops", ivo.key -> "Ops")
      assertEquals(world.reconcile(), Vector(changed("hana", ReconciledAction.Deleted, Some("Ops")), changed("ivo", ReconciledAction.Deleted, Some("Ops"))))
      assertEquals(world.accounts, Vector.empty)
    }
  }

  "21 an account is superseded in the store, and not deleted, when it holds a session, a token or a revoked token, when an account names it as approver or as creator or an enrollment as creator, when the service retains its name, although nobody signed in to it, or when the store holds an indexing preference of it, its own choice or an administrator's override: it is disabled, without the administrator flag, a session or a token that authenticates, its identity row still binding it, by the sessions' calls of a disabling" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      // What an administrator's disabling tells the sessions, of an account that is nobody's duplicate.
      world.used("subject-zoe", "zoe")
      world.calls.clear()
      completed(world(_.setEnabled(world.root, "zoe", false)))
      val disabling = told(world)
      def ofDisabling(id: String): Vector[String] = disabling.map(_.replace("zoe", id))

      val (anna, annaSession) = world.used("subject-anna", "anna")
      val (bea, beaSession) = world.used("subject-bea", "bea")
      val live = world.scope(_.issue(beaSession))
      world.scope(_.signOut(beaSession))
      val (cleo, cleoSession) = world.used("subject-cleo", "cleo")
      val revoked = world.scope(_.issue(cleoSession))
      world.scope { inner => inner.revoke(cleoSession, revoked); inner.signOut(cleoSession) }
      // Three administrators: one approved an application, one invited an account that was then made, one invited.
      val (dina, dinaSession) = world.used("subject-dina", "dina")
      val (edda, eddaSession) = world.used("subject-edda", "edda")
      val (fenja, fenjaSession) = world.used("subject-fenja", "fenja")
      Vector("dina", "edda", "fenja").foreach(world.promote)
      world.applied("subject-pat", "pat")
      completed(world(_.approve(dinaSession.credential, "pat")))
      val invitation = completed(world(_.issueInvitation(eddaSession.credential, "ivan")))
      completed(world(_.redeemEnrollment(invitation.code, Some(world.email("ivan")), world.credentials, None)))
      completed(world(_.issueInvitation(fenjaSession.credential, "jane")))
      Vector(dinaSession, eddaSession, fenjaSession).foreach(session => world.scope(_.signOut(session)))
      assertEquals((world.row("pat").approvedBy, world.row("ivan").createdBy, world.held.enrollments.map(_.createdBy)), (Some("dina"), Some("edda"), Vector("fenja")))
      // Nobody signed in to it, and the service retains its name.
      val gail = world.approved("subject-gail", "gail")
      world.retained += "gail"
      // An indexing preference: the choice of an account that then signed out, and an administrator's override of one
      // that nobody signed in to.
      val (hedda, heddaSession) = world.used("subject-hedda", "hedda")
      world.choose(heddaSession, IndexingChoice.Disable)
      world.scope(_.signOut(heddaSession))
      val ines = world.approved("subject-ines", "ines")
      world.overrule("ines", IndexingChoice.Disable)

      val kept = Vector(anna, bea, cleo, dina, edda, fenja, gail, hedda, ines).map(identity => identity.display.login.get -> identity).sortBy(_._1)
      assertEquals(kept.map((id, _) => world.sessionCount(id)), Vector(1, 0, 0, 0, 0, 0, 0, 0, 0), "only the first holds a session")
      world.promote("anna")
      world.assigned = kept.map((_, identity) => identity.key -> "Ops").toMap
      world.tick()
      world.calls.clear()
      assertEquals(world.reconcile(), kept.map((id, _) => changed(id, ReconciledAction.Disabled, Some("Ops"))))
      kept.foreach { (id, identity) =>
        val row = world.row(id)
        assertEquals((row.status, row.admin, row.updatedAt, world.sessionCount(id)), (AccountStatus.Disabled, false, world.now, 0), id)
        assert(world.identity(identity.key).exists(ImperativeAccounts.binds(_, row)), s"the identity row of $id no longer binds it")
        val flagged = Set("anna", "dina", "edda", "fenja")(id)
        assertEquals(told(world).filter(_.split(":")(1) == id), ofDisabling(id) ++ Option.when(flagged)(s"adminChanged:$id"), id)
      }
      assertEquals((world.live(annaSession), world.bearer(live.secret), world.bearer(revoked.secret)), (false, false, false))
      // What they named is where it was.
      assertEquals((world.row("pat").approvedBy, world.row("ivan").createdBy, world.held.enrollments.map(_.username)), (Some("dina"), Some("edda"), Vector("jane")))
    }
  }

  "22 a store at rest is not touched: a second reconciliation takes no owner's exclusion and writes nothing; a disabled account loses only the administrator flag; a disabled account is not deleted, unused as it is" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val (anna, _) = world.used("subject-anna", "anna")
      val gina = world.approved("subject-gina", "gina")
      completed(world(_.setEnabled(world.root, "gina", false)))
      world.assigned = Map(anna.key -> "Ops", gina.key -> "Ops")
      assertEquals(world.reconcile(), Vector(changed("anna", ReconciledAction.Disabled, Some("Ops"))))
      val rest = world.held
      world.calls.clear()
      assertEquals(world.reconcileUnit(), (false, Vector.empty))
      assertEquals(world.calls.toSet -- Set("lockDirectory", "identities", "users"), Set.empty)
      assertEquals(world.held, rest)
      assertEquals(Vector("anna", "gina").map(id => world.listed(id).signIn.flatMap(_.deletable)), Vector.fill(2)(Some(true)))
      world.promote("anna")
      val flagged = world.row("anna")
      world.tick()
      world.calls.clear()
      assertEquals(world.reconcile(), Vector(changed("anna", ReconciledAction.AdminRevoked, Some("Ops"))))
      assertEquals(new AccountRecord.Imperative(world.row("anna")): AccountRecord, new AccountRecord.Imperative(flagged.copy(admin = false, updatedAt = world.now)))
      assertEquals((exclusions(world), told(world)), (Vector("lockDirectory", "lockOwners:|anna"), Vector("adminChanged:anna")))
      assertEquals(world.accounts.map(_.id), Vector("anna", "gina"))
    }
  }

  "23 a stranded account, as the release before leaves one, is disabled without the administrator flag, its sessions and its tokens, and is not deleted whatever it holds; a stranded application is deleted; with provider sign-in configured and without" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      Vector((true, "kai", "lea", "mia"), (false, "ken", "liv", "moe")).foreach { (configured, holder, idle, applicant) =>
        val (holding, session) = world.used(s"subject-$holder", holder)
        world.promote(holder)
        val issued = world.scope(_.issue(session))
        val unused = world.approved(s"subject-$idle", idle)
        val applying = world.applied(s"subject-$applicant", applicant)
        Vector(holding, unused).foreach(world.strand)
        world.scope { inner => inner.users.lockDirectory(); inner.users.deleteIdentity(applying.key) }
        world.configured = configured
        assertEquals(world.reconcile(), Vector(changed(holder, ReconciledAction.Disabled, None), changed(idle, ReconciledAction.Disabled, None),
          changed(applicant, ReconciledAction.Deleted, None)), s"configured: $configured")
        assertEquals(Vector(holder, idle).map(id => (world.row(id).status, world.row(id).admin, world.sessionCount(id))), Vector.fill(2)((AccountStatus.Disabled, false, 0)))
        assertEquals((world.stored(applicant), world.bearer(issued.secret)), (None, false))
        world.configured = true
        assertEquals(world.live(session), false)
        assertEquals(Vector(holder, idle).map(id => world.listed(id).signIn.map(listed => (listed.superseded, listed.deletable))),
          Vector(Some((superseded(None), Some(false))), Some((superseded(None), Some(true)))))
      }
    }
  }

  "24 the declared user's sign-in reconciles what its identity's row binds, in its own unit and in the one call for the owners: an application and an unused account are deleted, and the row then names no account; an account in use is disabled, and the row keeps binding it; no stored row without an account has another outcome than admit; a user that cannot hold a session leaves the account as it is" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val fay = world.applied("subject-fay", "fay")
      val gina = world.approved("subject-gina", "gina")
      val (erin, erinSession) = world.used("subject-erin", "erin")
      world.promote("erin")
      val (_, veraSession) = world.used("subject-vera", "vera")
      val made = world.row("erin").createdAt
      world.assigned = Map(fay.key -> "Ops", gina.key -> "Ops", erin.key -> "root")
      world.tick()
      def deciding(identity: ExternalIdentity, previous: Option[String]): (String, Vector[Reconciled]) = {
        world.calls.clear()
        world.reconciling(_.providerSignIn(identity, fingerprint, previous, applications = true)) match {
          case (Completed(ProviderSignIn.Established(signedIn, false)), ended) => signedIn.user.id -> ended
          case other => fail(s"expected a session of the declared user, got $other")
        }
      }
      def unbound(identity: ExternalIdentity): Option[StoredIdentity] = Some(StoredIdentity(identity.key, None, identity.display.login, identity.display.name, identity.display.email,
        RuleOutcome.Admit, None, world.now, world.now))

      assertEquals(UnitsOpen.outside("a declared user's provider sign-in", 0)(deciding(fay, None)), ("Ops", Vector(changed("fay", ReconciledAction.Deleted, Some("Ops")))))
      assertEquals(exclusionsAndSessions(world), Vector("lockDirectory", "lockOwners:Ops|fay", "establishEnding:Ops"))
      assertEquals((world.stored("fay"), world.identity(fay.key)), (None, unbound(fay)))

      assertEquals(deciding(gina, None), ("Ops", Vector(changed("gina", ReconciledAction.Deleted, Some("Ops")))))
      assertEquals((exclusions(world), told(world)), (Vector("lockDirectory", "lockOwners:Ops|gina"),
        Vector("revokeSessions:gina", "revokeTokens:gina", "updated:gina:false", "establishEnding:Ops")))
      assertEquals((world.stored("gina"), world.identity(gina.key)), (None, unbound(gina)))

      // The account, the declared user and the owner of the session the browser presents: one call.
      assertEquals(deciding(erin, Some(veraSession.secret)), ("root", Vector(changed("erin", ReconciledAction.Disabled, Some("root")))))
      assertEquals(exclusions(world), Vector("lockDirectory", "lockOwners:root|erin,vera"))
      assertEquals(told(world), Vector("revokeSessions:erin", "revokeTokens:erin", "updated:erin:false", "adminChanged:erin", "establishEnding:root"))
      assert(world.calls.indexOf("establishEnding:root") < world.calls.indexOf("putIdentity"), world.calls)
      val disabled = world.row("erin")
      assertEquals((disabled.status, disabled.admin, world.sessionCount("erin"), world.live(erinSession), world.live(veraSession)), (AccountStatus.Disabled, false, 0, false, false))
      assertEquals(world.identity(erin.key), Some(StoredIdentity(erin.key, Some("erin"), Some("erin"), Some("erin of Acme"), Some("erin@example.org"), RuleOutcome.Admit, None, made, world.now)))
      assertEquals(world.held.identities.filter(_.account.isEmpty).map(row => (row.outcome, row.rule)).distinct, Vector((RuleOutcome.Admit, None)))
      // The account is at rest: the next sign-in changes nothing of it, and its row keeps binding it.
      world.tick()
      assertEquals(deciding(erin, None), ("root", Vector.empty))
      assertEquals((new AccountRecord.Imperative(world.row("erin")): AccountRecord, world.identity(erin.key).map(row => (row.account, row.createdAt, row.checkedAt))),
        (new AccountRecord.Imperative(disabled), Some((Some("erin"), made, world.now))))

      val (hugo, hugoSession) = world.used("subject-hugo", "hugo")
      world.assigned = world.assigned + (hugo.key -> "idle")
      val before = world.held
      assertEquals(world.reconciling(_.providerSignIn(hugo, fingerprint, None, applications = true)), (Completed(ProviderSignIn.Refused(SignInRefusal.Disabled, Some("idle"))), Vector.empty))
      assertEquals((world.held, world.live(hugoSession)), (before, true))
    }
  }

  "25 the approval of a superseded or a stranded target reconciles it and is refused: not found when that deleted it or it was disabled before, forbidden when that disabled it; the unit keeps what it did" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val fay = world.applied("subject-fay", "fay")
      val gina = world.approved("subject-gina", "gina")
      val (erin, _) = world.used("subject-erin", "erin")
      val (hugo, _) = world.used("subject-hugo", "hugo")
      world.strand(hugo)
      val ivy = world.applied("subject-ivy", "ivy")
      world.scope { inner => inner.users.lockDirectory(); inner.users.deleteIdentity(ivy.key) }
      val (jane, _) = world.used("subject-jane", "jane")
      completed(world(_.setEnabled(world.root, "jane", false)))
      world.promote("jane")
      val (kit, _) = world.used("subject-kit", "kit")
      completed(world(_.setEnabled(world.root, "kit", false)))
      world.assigned = Vector(fay, gina, erin, jane, kit).map(_.key -> "Ops").toMap
      def approving(id: String): (AccountOutcome[Unit], Vector[Reconciled]) = world.reconciling(_.approve(world.root, id))
      assertEquals(approving("fay"), (rejected(NotFound), Vector(changed("fay", ReconciledAction.Deleted, Some("Ops")))))
      assertEquals(approving("gina"), (rejected(NotFound), Vector(changed("gina", ReconciledAction.Deleted, Some("Ops")))))
      assertEquals(approving("erin"), (rejected(Forbidden), Vector(changed("erin", ReconciledAction.Disabled, Some("Ops")))))
      assertEquals(approving("hugo"), (rejected(Forbidden), Vector(changed("hugo", ReconciledAction.Disabled, None))))
      assertEquals(approving("ivy"), (rejected(NotFound), Vector(changed("ivy", ReconciledAction.Deleted, None))))
      assertEquals(approving("jane"), (rejected(NotFound), Vector(changed("jane", ReconciledAction.AdminRevoked, Some("Ops")))))
      assertEquals(approving("kit"), (rejected(NotFound), Vector.empty))
      assertEquals(world.accounts.map(row => (row.id, row.status, row.admin)), Vector("erin", "hugo", "jane", "kit").map((_, AccountStatus.Disabled, false)))
      assertEquals(world.held.identities.flatMap(_.account).sorted, Vector("erin", "jane", "kit"))
      assertEquals(Vector("erin", "hugo").map(world.sessionCount), Vector(0, 0))
      // Each is at rest now: an approval finds an account that is no applicant, and reconciles nothing.
      Vector("erin", "hugo").foreach(id => assertEquals(approving(id), (rejected(NotFound), Vector.empty), id))
    }
  }

  "26 enabling a superseded or a stranded account is forbidden and writes nothing; with the assignment removed the account is enabled, and its identity signs in to it again by the rules" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val (erin, _) = world.used("subject-erin", "erin")
      val (hugo, _) = world.used("subject-hugo", "hugo")
      val (ida, idaSession) = world.used("subject-ida", "ida")
      world.strand(hugo)
      world.assigned = Map(erin.key -> "Ops")
      assertEquals(world.reconcile().map(_.account), Vector("erin", "hugo"))
      // Not reconciled yet, an account whose identity is assigned is not enabled either: the call leaves it as it is.
      world.assigned = world.assigned + (ida.key -> "Ops")
      val before = world.held
      world.calls.clear()
      Vector("erin", "hugo", "ida").foreach(id => assertEquals(world.reconciling(_.setEnabled(world.root, id, true)), (rejected(Forbidden), Vector.empty), id))
      assertEquals((world.held, told(world), world.calls.exists(_.startsWith("updateUser")), world.live(idaSession)), (before, Vector.empty, false, true))
      world.assigned = Map.empty
      completed(world(_.setEnabled(world.root, "erin", true)))
      world.tick()
      assertEquals(world.established(erin)._2, false)
      assertEquals((world.row("erin").status, world.sessionCount("erin")), (AccountStatus.Active, 1))
      // No row names the stranded account, whatever configuration says: nothing brings it back.
      assertEquals(world(_.setEnabled(world.root, "hugo", true)), rejected(Forbidden))
    }
  }

  "27 an administrator deletes a disabled unused account without credentials of its own, with the rows that name it; an active one, one with credentials of its own, one that holds a session or a token, one that an account or an enrollment names, one that the service retains, signed in to or not, one that the store holds an indexing preference of, the caller's own, an application and a declared user are refused, and nothing changes" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      def disable(id: String): Unit = { completed(world(_.setEnabled(world.root, id, false))); () }
      // Refused: each holds something, or is not an account this deletion is for.
      val (_, adaSession) = world.used("subject-ada", "ada")
      assert(world.signup("paula").isInstanceOf[Completed[?]])
      val (_, tomSession) = world.used("subject-tom", "tom")
      world.scope(_.issue(tomSession))
      world.used("subject-sue", "sue")
      val (_, dinaSession) = world.used("subject-dina", "dina")
      val (_, fredSession) = world.used("subject-fred", "fred")
      Vector("dina", "fred").foreach(world.promote)
      world.applied("subject-pat", "pat")
      completed(world(_.approve(dinaSession.credential, "pat")))
      completed(world(_.issueInvitation(fredSession.credential, "jane")))
      world.used("subject-rex", "rex")
      world.approved("subject-nell", "nell")
      world.retained ++= Vector("rex", "nell")
      val (_, wimSession) = world.used("subject-wim", "wim")
      world.choose(wimSession, IndexingChoice.Disable)
      world.approved("subject-uwe", "uwe")
      world.overrule("uwe", IndexingChoice.Enable)
      val (_, amySession) = world.used("subject-amy", "amy")
      world.promote("amy")
      world.applied("subject-zed", "zed")
      Vector("paula", "tom", "sue", "dina", "fred", "rex", "nell", "wim", "uwe").foreach(disable)
      // A session that the rows hold of a disabled account: no operation of the library leaves one.
      world.scope(inner => inner.rows.insertSession(StoredSession("session-left", "sue", Secrets.digest("synthetic session left behind"), Secrets.digest(inner.users.user("sue").get.passwordHash), None)))
      // Deleted: one that was signed in to and holds nothing, and one that nobody signed in to.
      val (pia, _) = world.used("subject-pia", "pia")
      val olaf = world.approved("subject-olaf", "olaf")
      Vector("pia", "olaf").foreach(disable)
      val left = StoredIdentity(IdentityKey(acme, "tenant-one", "subject-left"), Some("pia"), None, None, None, RuleOutcome.Review, None, start.minusSeconds(60), start.minusSeconds(60))
      world.scope { inner => inner.users.lockDirectory(); inner.users.putIdentity(left) }

      val before = world.held
      val others = world.accounts.filterNot(row => Set("pia", "olaf")(row.id))
      def sessions: Vector[Int] = others.map(row => world.sessionCount(row.id))
      val held = sessions
      Vector("ada", "paula", "tom", "sue", "dina", "fred", "rex", "nell", "wim", "uwe", "zed", "Ops", "idle").foreach(id => assertEquals(world(_.delete(world.root, id)), rejected(Forbidden), id))
      assertEquals(world(_.delete(amySession.credential, "amy")), rejected(Forbidden))
      assertEquals(world(_.delete(adaSession.credential, "pia")), rejected(Forbidden), "a caller that is no administrator")
      assertEquals(world(_.delete(world.root, "nobody")), rejected(NotFound))
      assertEquals((world.held, sessions), (before, held))

      world.calls.clear()
      assertEquals(world.reconciling(_.delete(world.root, "pia")), (Completed(()), Vector.empty))
      assertEquals(about(world, "pia"), Vector("lockOwners:root|pia", "holds:pia", "revokeSessions:pia", "revokeTokens:pia", "updated:pia:false", "removeUser:pia"))
      completed(world(_.delete(world.root, "olaf")))
      assertEquals(world.held, Held(others.map(new AccountRecord.Imperative(_)), before.identities.filterNot(row => Set(pia.key, olaf.key, left.key)(row.key)), before.enrollments))
      // The name is free where the service retains nothing under it: the identity's next sign-in is a first one.
      assertEquals(world.established(pia)._2, true)
      assertEquals(world.identity(pia.key).flatMap(_.account), Some("pia"))
    }
  }

  "28 the namesake: an account whose name is a candidate with a suffix of a declared id or login, in whatever case, is listed with that user; its approval needs the confirmation that names exactly that user, for an application and for an active account under review; a confirmation where there is no namesake, or of another user, is invalid and writes nothing" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.otherwise = RuleOutcome.Review
      Vector(("subject-1", "OPS", "ops-2"), ("subject-2", "dora", "dora-2"), ("subject-3", "root", "root-2"), ("subject-4", "gina", "gina")).foreach { (subject, login, name) =>
        assertEquals(world.signIn(world.person(subject, login)), ProviderSignIn.Waiting(name, created = true, byRule = false))
      }
      def namesake(id: String): Option[String] = world.listed(id).signIn.flatMap(_.namesake)
      assertEquals(Vector("ops-2", "dora-2", "root-2", "gina").map(namesake), Vector(Some("Ops"), Some("Ops"), Some("root"), None))
      val applications = world.held
      Vector(None, Some("root"), Some("ops"), Some("ops-2")).foreach(said => assertEquals(world(_.approve(world.root, "ops-2", said)), rejected(Invalid), said))
      assertEquals(world(_.approve(world.root, "ops-2")), rejected(Invalid))
      Vector(Some("Ops"), Some("gina")).foreach(said => assertEquals(world(_.approve(world.root, "gina", said)), rejected(Invalid), said))
      assertEquals(world.held, applications)
      world.tick()
      completed(world(_.approve(world.root, "ops-2", Some("Ops"))))
      completed(world(_.approve(world.root, "dora-2", Some("Ops"))))
      completed(world(_.approve(world.root, "gina", None)))
      assertEquals(Vector("ops-2", "dora-2", "gina").map(id => (world.row(id).status, world.row(id).approvedBy, world.row(id).approvedAt)),
        Vector.fill(3)((AccountStatus.Active, Some("root"), Some(world.now))))
      assertEquals(namesake("ops-2"), Some("Ops"))
      // An active account that a rule admitted and the rules then send to review.
      val twin = world.person("subject-5", "Idle", "staff")
      assertEquals(world.established(twin)._1.user.id, "idle-2")
      val reviewed = world.person("subject-5", "Idle", "guests")
      assertEquals(world.signIn(reviewed), ProviderSignIn.Waiting("idle-2", created = false, byRule = true))
      val waiting = world.record("idle-2")
      Vector(None, Some("root")).foreach(said => assertEquals(world(_.approve(world.root, "idle-2", said)), rejected(Invalid), said))
      assertEquals(world.record("idle-2"), waiting)
      completed(world(_.approve(world.root, "idle-2", Some("idle"))))
      assertEquals((world.row("idle-2").approvedBy, world.established(reviewed)._2), (Some("root"), false))
      // An account with credentials of its own chose its name: it has no namesake.
      world.requireApproval = true
      assertEquals(world.signup("root-3"), Completed(SignupResult.Pending))
      assertEquals((namesake("root-3"), world(_.approve(world.root, "root-3", Some("root")))), (None, rejected(Invalid)))
      completed(world(_.approve(world.root, "root-3", None)))
    }
  }

  "29 the listings: an account is listed as superseded by a declared user or by nobody, then without a standing and without a namesake; a disabled account without credentials of its own says whether it can be deleted, which one that holds a token or an indexing preference cannot; a declared user stands admitted by a stored row of its identity, whatever account and judgement the row has" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val (erin, _) = world.used("subject-erin", "erin")
      world.tick()
      assertEquals(world.signIn(world.person("subject-erin", "erin", "leavers")), ProviderSignIn.Refused(SignInRefusal.Denied, Some("erin")))
      val denied = ListedIdentity(erin.key, "Acme sign-in", Some("erin"), Some("erin of Acme"), Some("erin@example.org"), Some(world.now), Some(RuleOutcome.Deny), Some("leavers"))
      val twin = world.person("subject-idle", "idle", "staff")
      assertEquals(world.established(twin)._1.user.id, "idle-2")
      val admitted = ListedIdentity(twin.key, "Acme sign-in", Some("idle"), Some("idle of Acme"), Some("idle@example.org"), Some(world.now), Some(RuleOutcome.Admit), Some("staff"))
      val (hugo, _) = world.used("subject-hugo", "hugo")
      world.strand(hugo)
      val (tom, tomSession) = world.used("subject-tom", "tom")
      world.scope(_.issue(tomSession))
      val (uma, _) = world.used("subject-uma", "uma")
      val (wim, wimSession) = world.used("subject-wim", "wim")
      world.choose(wimSession, IndexingChoice.Disable)
      world.used("subject-vic", "vic")
      assert(world.signup("paula").isInstanceOf[Completed[?]])
      Vector("tom", "uma", "wim", "paula").foreach(id => completed(world(_.setEnabled(world.root, id, false))))
      def signIn(id: String): Option[ListedSignIn] = world.listed(id).signIn
      def own(identity: ExternalIdentity): ListedIdentity = ListedIdentity(identity.key, "Acme sign-in", identity.display.login, identity.display.name, identity.display.email,
        world.identity(identity.key).map(_.checkedAt), Some(RuleOutcome.Admit), Some("staff"))
      assertEquals(signIn("idle-2"), Some(ListedSignIn(Vector(admitted), Some(SignInStanding.Admitted), None, Some("idle"), None)))
      assertEquals(signIn("root"), Some(ListedSignIn(Vector.empty, None, None, None, None)))

      world.assigned = Map(erin.key -> "root", twin.key -> "idle")
      assertEquals(world.listed("erin").status, AccountStatus.Disabled)
      assertEquals(signIn("erin"), Some(ListedSignIn(Vector(denied), None, superseded(Some("root")), None, Some(true))))
      assertEquals(signIn("idle-2"), Some(ListedSignIn(Vector(admitted), None, superseded(Some("idle")), None, Some(true))))
      assertEquals(signIn("hugo"), Some(ListedSignIn(Vector.empty, None, superseded(None), None, Some(true))))
      assertEquals(signIn("tom"), Some(ListedSignIn(Vector(own(tom)), Some(SignInStanding.Admitted), None, None, Some(false))))
      assertEquals(signIn("uma"), Some(ListedSignIn(Vector(own(uma)), Some(SignInStanding.Admitted), None, None, Some(true))))
      assertEquals(signIn("wim"), Some(ListedSignIn(Vector(own(wim)), Some(SignInStanding.Admitted), None, None, Some(false))))
      assertEquals(signIn("vic").map(listed => (listed.superseded, listed.deletable)), Some((None, None)))
      assertEquals(signIn("paula"), Some(ListedSignIn(Vector.empty, None, None, None, None)))
      // The declared users: each with the identity configuration assigns it and the values of its row, of whatever judgement.
      assertEquals(signIn("root"), Some(ListedSignIn(Vector(denied), Some(SignInStanding.Admitted), None, None, None)))
      assertEquals(signIn("idle"), Some(ListedSignIn(Vector(admitted), Some(SignInStanding.Admitted), None, None, None)))
      assertEquals(signIn("Ops"), Some(ListedSignIn(Vector.empty, None, None, None, None)))
      // An administrator whose own account the list's reconciliation ends is answered as one without a session, and
      // the unit keeps what it did.
      val (vic, session) = (world.person("subject-vic", "vic", "staff"), world.established(world.person("subject-vic", "vic", "staff"))._1.session)
      world.promote("vic")
      world.assigned = world.assigned + (vic.key -> "Ops")
      assertEquals(world.reconciling(_.listUsers(session.credential)), (rejected(Unauthorized), Vector(changed("vic", ReconciledAction.Disabled, Some("Ops")))))
      assertEquals((world.row("vic").status, world.row("vic").admin, world.sessionCount("vic")), (AccountStatus.Disabled, false, 0))
    }
  }

  "30 the two cases as they were found. An application of a declared administrator's identity was approved, with the administrator flag, after the identity was assigned: with the row that still names it the account is deleted; with the row that his sign-in under the release before rewrote, it is disabled and can then be deleted. An approved account of an identity that nobody has assigned, named beside its declared user, is marked and left alone; once the identity is assigned it is ended too" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      // Sign-in through the provider, with the outcome review for everyone.
      world.rules = Vector.empty
      world.otherwise = RuleOutcome.Review
      /** The application of an identity, approved and made an administrator: the release before does both whatever
        * configuration says of the identity, and the rows are these. */
      def duplicate(subject: String, login: String, name: String, distinctFrom: Option[String]): ExternalIdentity = {
        val identity = world.person(subject, login)
        assertEquals(world.signIn(identity), ProviderSignIn.Waiting(name, created = true, byRule = false))
        completed(world(_.approve(world.root, name, distinctFrom)))
        world.promote(name)
        identity
      }
      def state(id: String): Option[(AccountStatus, Boolean)] = world.stored(id).map(row => (row.status, row.admin))
      /** Of an identity's row: the account it names, the judgement, and whether it was checked once only. */
      def named(identity: ExternalIdentity): Option[(Option[String], RuleOutcome, Option[String], Boolean)] =
        world.identity(identity.key).map(row => (row.account, row.outcome, row.rule, row.checkedAt == row.createdAt))

      // The first case, twice: the administrator root, whose provider reports another login than his declared one.
      val (still, rewritten) = (duplicate("subject-root-a", "rhea", "rhea", None), duplicate("subject-root-b", "rollo", "rollo", None))
      world.assigned = Map(still.key -> "root", rewritten.key -> "root")
      world.tick()
      world.strand(rewritten)
      // The rows as they were found: two active administrators without credentials of their own, approved by root; the
      // row of the one identity as its application left it, the row of the other as the declared sign-in wrote it.
      assertEquals(Vector("rhea", "rollo").map(id => (state(id), world.row(id).approvedBy, world.row(id).ownCredentials)),
        Vector.fill(2)((Some((AccountStatus.Active, true)), Some("root"), false)))
      assertEquals((named(still), named(rewritten)), (Some((Some("rhea"), RuleOutcome.Review, None, true)), Some((None, RuleOutcome.Admit, None, true))))
      // The first start of this release on that store.
      assertEquals(world.reconcile(), Vector(changed("rhea", ReconciledAction.Deleted, Some("root")), changed("rollo", ReconciledAction.Disabled, None)))
      assertEquals((state("rhea"), world.identity(still.key), state("rollo")), (None, None, Some((AccountStatus.Disabled, false))))
      assertEquals(world.listed("rollo").signIn.map(listed => (listed.superseded, listed.deletable)), Some((superseded(None), Some(true))))
      completed(world(_.delete(world.root, "rollo")))
      assertEquals(world.held.users, Vector.empty)
      // His identities are his declared account's, and sign him in there.
      assertEquals(world.listed("root").signIn.map(listed => (listed.identities.map(identity => (identity.key.subject, identity.checkedAt.nonEmpty)), listed.standing)),
        Some((Vector("subject-root-a" -> false, "subject-root-b" -> true), Some(SignInStanding.Admitted))))
      assertEquals(world.established(still)._1.user.id, "root")
      assertEquals(world.held.identities.map(row => (row.account, row.outcome, row.rule)).distinct, Vector((None, RuleOutcome.Admit, None)))

      // The second case: the declared user Ops, whose identity nobody has assigned and whose provider reports his declared id.
      val twin = duplicate("subject-ops", "ops", "ops-2", Some("Ops"))
      world.tick()
      val (session, _) = world.established(twin)
      assertEquals(named(twin), Some((Some("ops-2"), RuleOutcome.Review, None, false)))
      assertEquals(world.reconcile(), Vector.empty)
      assertEquals((state("ops-2"), world.live(session.session)), (Some((AccountStatus.Active, true)), true))
      assertEquals(world.listed("ops-2").signIn.map(listed => (listed.superseded, listed.namesake)), Some((None, Some("Ops"))))
      world.assigned = world.assigned + (twin.key -> "Ops")
      assertEquals(world.reconcile(), Vector(changed("ops-2", ReconciledAction.Disabled, Some("Ops"))))
      assertEquals((state("ops-2"), world.live(session.session), world.sessionCount("ops-2")), (Some((AccountStatus.Disabled, false)), false, 0))
      assertEquals(world.listed("ops-2").signIn.map(listed => (listed.superseded, listed.namesake, listed.deletable)), Some((superseded(Some("Ops")), None, Some(true))))
      world.tick()
      assertEquals(world.established(twin)._1.user.id, "Ops")
      assert(world.identity(twin.key).exists(ImperativeAccounts.binds(_, world.row("ops-2"))))
    }
  }

  "31 more targets than a unit takes: a unit changes its bound of accounts, in the order of their names, and says that more are left; the list takes the next and shows the rest as superseded with the status they have; repeated, the units leave the store at rest" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val bound = ImperativeAccounts.ReconciledPerUnit
      // Applications that no identity row binds: the row of an application under other names, without its identity row.
      world.applied("subject-template", "template")
      val template = world.row("template")
      val names = Vector.tabulate(2 * bound + 3)(n => f"stray-$n%03d")
      world.scope(inner => names.foreach(name => inner.users.insertUser(template.copy(id = name))))
      def stray: Vector[String] = world.accounts.map(_.id).filter(names.contains)
      val (more, first) = world.reconcileUnit()
      assertEquals((more, first), (true, names.take(bound).map(changed(_, ReconciledAction.Deleted, None))))
      assertEquals(stray, names.drop(bound))
      val listed = completed(world(_.listUsers(world.root))).filter(account => names.contains(account.id))
      assertEquals(listed.map(account => (account.id, account.status, account.signIn.flatMap(_.superseded))), names.drop(2 * bound).map((_, AccountStatus.Pending, superseded(None))))
      assertEquals(world.reconcile().map(_.account), names.drop(2 * bound))
      assertEquals((stray, world.reconcileUnit(), world.row("template").status), (Vector.empty, (false, Vector.empty), AccountStatus.Pending))
    }
  }

  "32 the reconciliation judges and writes an account as its row is under its owner's exclusion: what a unit that held that exclusion alone wrote before it is kept" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val (anna, _) = world.used("subject-anna", "anna")
      val (bea, _) = world.used("subject-bea", "bea")
      completed(world(_.setEnabled(world.root, "anna", false)))
      world.promote("anna")
      world.assigned = Map(anna.key -> "Ops", bea.key -> "Ops")
      world.tick()
      // Found with the administrator flag, the first has lost it by the time its owner is excluded; the second has another address.
      world.writtenBefore = users => {
        users.updateUser(users.user("anna").get.copy(admin = false))
        users.updateUser(users.user("bea").get.copy(email = "bea@elsewhere.example"))
      }
      val found = world.row("anna")
      assertEquals(world.reconcile(), Vector(changed("bea", ReconciledAction.Disabled, Some("Ops"))))
      world.writtenBefore = _ => ()
      assertEquals(new AccountRecord.Imperative(world.row("anna")): AccountRecord, new AccountRecord.Imperative(found.copy(admin = false)))
      assertEquals((world.row("bea").status, world.row("bea").email), (AccountStatus.Disabled, "bea@elsewhere.example"))
    }
  }
}
