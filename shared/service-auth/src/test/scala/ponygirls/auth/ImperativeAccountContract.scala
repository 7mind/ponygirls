package ponygirls.auth

import distage.{Activation, DIKey, Lifecycle, ModuleDef}
import distage.StandardAxis.Repo
import izumi.distage.model.definition.Axis
import izumi.distage.testkit.model.TestConfig
import java.nio.file.{Files, Path}
import java.time.{Clock, Duration, Instant, ZoneId, ZoneOffset}
import java.time.temporal.ChronoUnit
import scala.collection.mutable
import ponygirls.auth.sso.{IdentityKey, ProviderName, RuleOutcome, StoredIdentity}
import scala.util.{Try, Using}
import zio.{Task, ZIO}

private[auth] final class AccountKeys(val directory: Path) {
  private def vault(name: String): TotpVault = {
    val file = directory.resolve(name)
    Files.writeString(file, Secrets.generate())
    TotpVault.load(file, "contract")
  }
  lazy val primaryVault = vault("key")
  lazy val otherVault = vault("other-key")
}
private[auth] object AccountKeys {
  def temporary(prefix: String): Lifecycle[Task, AccountKeys] =
    Lifecycle.make[Task, AccountKeys](ZIO.attemptBlocking(new AccountKeys(Files.createTempDirectory(prefix)))) { keys =>
      ZIO.attemptBlocking(Using.resource(Files.walk(keys.directory))(_.sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete(_))))
    }
}

/** One transaction per call: committed when `work` returns, rolled back when it throws. */
private[auth] trait ImperativeBackend {
  def transaction[A](work: (ImperativeUserRepository, AccountRepository) => A): A
}

/** A store's public parts for a service that puts sessions of its own in front of the library's (design
  * `20261201-1843`, 2.8), in the transaction of the backend that is running: the library's own sessions as the object
  * a service passes calls on to, and the imperative core over the sessions it is given. */
private[auth] trait LibraryParts {
  def sessions(directory: () => Vector[AccountUser]): AccountSessions
  /** `sessions`, for a service whose rows are kept under owner keys of its own. */
  def sessions(directory: () => Vector[AccountUser], ownerKey: String => String): AccountSessions
  def core(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory, derived: Derived, clock: Clock): ImperativeAccounts
  /** The indexing preferences of a service's accounts, as the store keeps them. */
  def indexing(service: IndexingService, policy: IndexingPolicy): IndexingPreferences
}

private[auth] object LibraryParts {
  def over(store: => AccountStore): LibraryParts = new LibraryParts {
    def sessions(directory: () => Vector[AccountUser]): AccountSessions = store.sessions(directory)
    def sessions(directory: () => Vector[AccountUser], ownerKey: String => String): AccountSessions = store.sessions(directory, ownerKey)
    def core(settings: Option[ImperativeSettings], declared: DeclaredDirectory, sessions: AccountSessions, history: IdentityHistory, derived: Derived, clock: Clock): ImperativeAccounts =
      store.imperativeOver(settings, declared, sessions, history, derived, clock)
    def indexing(service: IndexingService, policy: IndexingPolicy): IndexingPreferences = store.indexing(service, policy)
  }
}

private[auth] object SessionSource extends Axis {
  case object Accounts extends AxisChoiceDef
  case object Library extends AxisChoiceDef
}

private[auth] trait ImperativeFixture {
  /** Starts from empty stores. */
  def withBackend(body: ImperativeBackend => Unit): Unit
  /** How the contract's sessions reach the session store. None: over the shared `Accounts`, and the core is built
    * over the contract's sessions directly. A store's public parts: the contract's sessions pass every call on to the
    * library's own sessions as the store gives them to a service, and the core is the store's over a caller's
    * sessions; every case then holds with the same answers (design 7.3, case 13). */
  def library: Option[LibraryParts] = None
}

/** The behaviour of imperative accounts, specified once against the user store and the service ports.
  * Sessions and tokens are the shared `Accounts` over the backend's account store, so liveness is the real rule.
  */
abstract class ImperativeAccountContract(repo: Repo.AxisChoiceDef, sessions: SessionSource.AxisChoiceDef) extends AccountSpec(repo) {
  import AccountOutcome.{Completed, Rejected}
  import AccountRejection.*

  protected def production: ModuleDef = new ModuleDef {
    tag(Repo.Prod)
    make[PostgresImperativeConnection].fromResource(() => PostgresImperativeConnection.managed)
    make[ImperativeFixture].tagged(SessionSource.Accounts).from[PostgresImperativeFixture]
    make[ImperativeFixture].tagged(SessionSource.Library).from[PostgresLibraryFixture]
  }
  protected final def fixtures: ModuleDef = new ModuleDef {
    make[AccountKeys].fromResource(() => AccountKeys.temporary("imperative-contract-"))
    make[ImperativeFixture].tagged(Repo.Dummy, SessionSource.Accounts).from[MemoryImperativeFixture]
    make[ImperativeFixture].tagged(Repo.Dummy, SessionSource.Library).from[MemoryLibraryFixture]
    include(production)
  }
  override protected def config: TestConfig = {
    val base = super.config
    base.copy(activation = base.activation ++ Activation(SessionSource -> sessions), memoizationRoots = base.memoizationRoots + DIKey[AccountKeys])
  }

  private val password = "synthetic account password"
  private val newPassword = "synthetic replacement password"
  private val wrongPassword = "synthetic wrong password"
  private val secretText = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val otherSecretText = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
  private val start = Instant.parse("2026-01-01T00:00:00Z")

  private final class MovableClock(var now: Instant) extends Clock {
    def getZone: ZoneId = ZoneOffset.UTC
    override def withZone(zone: ZoneId): Clock = this
    def instant(): Instant = now
    def advance(by: Duration): Unit = now = now.plus(by)
  }

  /** `AccountSessions` over the shared session store: what the contract's sessions pass on to when the suite gives
    * no public parts of a store. */
  private final class OverAccounts(shared: Accounts, rows: AccountRepository, directory: () => Vector[AccountUser]) extends AccountSessions {
    def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = shared.lockOwners(declarative, imperative)
    def sessionOwner(secret: String): Option[String] = Some(secret).filter(Secrets.canonical).flatMap(value => rows.session(Secrets.digest(value))).map(_.owner)
    def live(session: AccountCredential): Boolean = shared.live(directory(), session.userId, session.tokenId, session.digest)
    def establish(user: AccountUser, replaced: Option[String]): AccountSession = shared.establish(directory().filterNot(_.id == user.id) :+ user, user.id, replaced).session
    override def establishEnding(user: AccountUser, replaced: Option[String], lifetime: Duration): AccountSession =
      shared.establish(directory().filterNot(_.id == user.id) :+ user, user.id, replaced, Some(lifetime)).session
    def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = shared.revokeSessions(userId, keep)
    def revokeTokens(userId: String): Unit = shared.revokeTokens(userId)
    def activated(user: AccountUser): Unit = ()
    def updated(user: AccountUser): Unit = ()
  }
  /** The contract's sessions, a service's own: they pass every call on to `inner` (the shared session store, or the
    * library's own sessions as a store gives them) and add the contract's part. They also enforce the port protocol
    * of design D22: owner locks are taken in one call, and no owner is touched without its lock.
    */
  private final class SharedSessions(inner: AccountSessions, world: World) extends AccountSessions {
    private var locked = Option.empty[Set[String]]
    private def holding(owner: String): Unit = assert(locked.exists(_(owner)), s"owner $owner is used without its lock")
    def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = {
      assert(locked.isEmpty, "owner locks are acquired in one call")
      inner.lockOwners(declarative, imperative)
      locked = Some((declarative ++ imperative).toSet)
    }
    def sessionOwner(secret: String): Option[String] = inner.sessionOwner(secret)
    def live(session: AccountCredential): Boolean = {
      holding(session.userId)
      inner.live(session)
    }
    def establish(user: AccountUser, replaced: Option[String]): AccountSession = {
      (Vector(user.id) ++ replaced.flatMap(sessionOwner)).foreach(holding)
      inner.establish(user, replaced)
    }
    override def establishEnding(user: AccountUser, replaced: Option[String], lifetime: Duration): AccountSession = {
      (Vector(user.id) ++ replaced.flatMap(sessionOwner)).foreach(holding)
      inner.establishEnding(user, replaced, lifetime)
    }
    def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = {
      holding(userId)
      inner.revokeSessions(userId, keep)
    }
    def revokeTokens(userId: String): Unit = {
      holding(userId)
      inner.revokeTokens(userId)
    }
    def activated(user: AccountUser): Unit = {
      holding(user.id)
      if (world.failActivation) throw AccountFailure("username-unavailable")
      world.hooks += s"activated:${user.id}"
      inner.activated(user)
    }
    def updated(user: AccountUser): Unit = {
      holding(user.id)
      world.hooks += s"updated:${user.id}:${user.enabled}"
      inner.updated(user)
    }
    override def adminChanged(userId: String): Unit = inner.adminChanged(userId)
    override def holds(userId: String): Boolean = inner.holds(userId)
  }

  private final class Scope(val core: ImperativeAccounts, shared: Accounts, val users: ImperativeUserRepository, val rows: AccountRepository) {
    def browser(secret: String): Boolean = shared.browser(core.directory, secret).nonEmpty
    def bearer(secret: String): Boolean = shared.bearer(core.directory, secret).nonEmpty
    def token(session: AccountSession): String = shared.issue(core.directory, session.credential, "Contract client").secret
    def declaredSession(id: String): AccountSession = shared.establish(core.directory, id, None).session
  }

  private final class World(backend: ImperativeBackend, library: Option[LibraryParts], val keys: AccountKeys) {
    val clock = new MovableClock(start)
    /** The test hasher, outside every transaction of the backend (owner decision Q266). */
    private val derivations = new PasswordDerivations(FastPasswordHasher)
    private val declaredHash = FastPasswordHasher.hash(password.toCharArray)
    var settings: Option[ImperativeSettings] =
      Some(ImperativeSettings("contract", true, false, true, 100, Duration.ofHours(24), "Contract", Set("payroll"), keys.primaryVault))
    var declared: DeclaredDirectory = DeclaredDirectory(Vector(
      AccountUser("root", "human", "Root", Some("root"), Some(declaredHash), true, AccountOrigin.Declarative),
      AccountUser("Ops", "human", "Operations", Some("Dora"), Some(declaredHash), true, AccountOrigin.Declarative),
      AccountUser("robot", "agent", "Robot", None, None, true, AccountOrigin.Declarative)), Set("root"))
    val retained = mutable.Set.empty[String]
    val hooks = mutable.ArrayBuffer.empty[String]
    var failActivation = false
    backend.transaction((_, rows) => new Accounts(rows, clock).reconcile(declared.users))

    /** One operation: `work` in a transaction of the backend, and again in a new one for each password derivation it
      * asks for, made between them; only the last commits. */
    def scope[A](work: Scope => A): A = derivations.blocking { derived =>
      backend.transaction { (users, rows) =>
        val shared = new Accounts(rows, clock)
        lazy val core: ImperativeAccounts = library match {
          case None => new ImperativeAccounts(users, settings, declared, sessions, name => retained(name), derived, clock)
          case Some(parts) => parts.core(settings, declared, sessions, name => retained(name), derived, clock)
        }
        lazy val sessions: AccountSessions = new SharedSessions(library match {
          case None => new OverAccounts(shared, rows, () => core.directory)
          case Some(parts) => parts.sessions(() => core.directory)
        }, this)
        work(new Scope(core, shared, users, rows))
      }
    }
    def apply[A](work: ImperativeAccounts => A): A = scope(inner => work(inner.core))
    def configure(change: ImperativeSettings => ImperativeSettings): Unit = settings = settings.map(change)
    def declare(user: AccountUser): Unit = declared = DeclaredDirectory(declared.users :+ user, declared.admins)
    def declaredUser(id: String, login: String): AccountUser = AccountUser(id, "human", id, Some(login), Some(declaredHash), true, AccountOrigin.Declarative)

    def now: Instant = clock.instant().truncatedTo(ChronoUnit.MICROS)
    def step: Long = Totp.stepAt(clock.instant())
    def tick(): Unit = clock.advance(Duration.ofSeconds(Totp.StepSeconds))
    def code(secret: String): String = Totp.code(Totp.decodeSecret(secret).get, step)
    /** The code of the next step, which the verification window already accepts. */
    def codeAhead(secret: String): String = Totp.code(Totp.decodeSecret(secret).get, step + Totp.WindowSteps)
    def credentials(requireTotp: Boolean): NewCredentials = NewCredentials(password, secretText, code(secretText), requireTotp)
    def email(name: String): String = s"$name@example.test"

    def signup(name: String, requireTotp: Boolean): AccountOutcome[SignupResult] = apply(_.signup(name, email(name), credentials(requireTotp), None))
    def member(name: String, requireTotp: Boolean): SignedIn = signup(name, requireTotp) match {
      case Completed(SignupResult.Active(signedIn)) => signedIn
      case other => fail(s"expected an active signup, got $other")
    }
    def login(name: String, secret: String, totp: Option[String]): AccountOutcome[SignedIn] = loginReplacing(name, secret, totp, None)
    def loginReplacing(name: String, secret: String, totp: Option[String], previous: Option[String]): AccountOutcome[SignedIn] =
      apply(_.login(name, secret, totp, previous)) match {
        case LoginDecision.Imperative(outcome) => outcome
        case LoginDecision.NotImperative => fail(s"login $name was not handled as imperative")
      }
    def recover(name: String, totp: String, secret: String): AccountOutcome[SignedIn] = apply(_.recover(name, totp, secret, None))
    def stored(name: String): Option[StoredImperativeUser] = scope(_.users.user(name))
    def row(name: String): StoredImperativeUser = stored(name).getOrElse(fail(s"no row for $name"))
    def live(signedIn: SignedIn): Boolean = scope(_.browser(signedIn.session.secret))
    def sessionCount(name: String): Int = scope(_.rows.ownerSessions(name).size)
    /** The declared administrator's session. Established here, so that no test opens a transaction inside another. */
    val root: AccountCredential = scope(_.declaredSession("root")).credential
  }

  private def withWorld(fixture: ImperativeFixture, keys: AccountKeys)(body: World => Unit): Task[Unit] =
    withinCase(fixture.withBackend(backend => body(new World(backend, fixture.library, keys))))
  private def rejected(reason: AccountRejection): AccountOutcome[Nothing] = Rejected(reason, None)
  private def completed[A](outcome: AccountOutcome[A]): A = outcome match {
    case Completed(value) => value
    case other => fail(s"expected a completed operation, got $other")
  }
  private def counters(row: StoredImperativeUser): (Int, Int, Int) =
    (row.passwordFailures.failures, row.totpFailures.failures, row.recoveryFailures.failures)

  "1 signup without approval creates the account, its activation and a session in one transaction" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val alice = world.member("alice", false)
      val row = world.row("alice")
      assertEquals((row.status, row.createdVia, row.createdBy, row.totpLastStep, row.admin, row.createdAt),
        (AccountStatus.Active, CreatedVia.Signup, None, world.step, false, world.now))
      assertEquals(alice.user, AccountUser("alice", "human", "alice", Some("alice"), Some(row.passwordHash), true, AccountOrigin.Imperative))
      assert(world.live(alice))
      assertEquals(world.hooks.toVector, Vector("activated:alice"))
      assert(world.scope(_.core.directory).contains(alice.user))
      assertEquals(world.scope(_.rows.user("alice")), None)
      world.failActivation = true
      assertEquals(intercept[AccountFailure](world.signup("bob", false)).code, "username-unavailable")
      assertEquals(world.stored("bob"), None)
      assertEquals((world.sessionCount("alice"), world.sessionCount("bob")), (1, 0))
    }
  }

  "2 signup with approval is pending: no session, no login, no recovery, yet it holds the name and a cap slot" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.configure(_.copy(requireApproval = true, maxUsers = 1))
      assertEquals(world.signup("alice", false), Completed(SignupResult.Pending))
      assertEquals(world.row("alice").status, AccountStatus.Pending)
      assertEquals(world.hooks.toVector, Vector.empty)
      assert(!world.scope(_.core.directory).exists(_.id == "alice"))
      assertEquals(world.login("alice", wrongPassword, None), rejected(Unauthorized))
      assertEquals(world.login("nobody", wrongPassword, None), rejected(Unauthorized))
      assertEquals(counters(world.row("alice")), (1, 0, 0))
      assertEquals(world.login("alice", password, None), rejected(PendingApproval))
      world.tick()
      val before = world.row("alice")
      assertEquals(world.recover("alice", world.code(secretText), newPassword), rejected(Unauthorized))
      assertEquals(world.recover("nobody", world.code(secretText), newPassword), rejected(Unauthorized))
      val after = world.row("alice")
      assertEquals((after.passwordHash, after.totpLastStep, counters(after)), (before.passwordHash, before.totpLastStep, (0, 0, 0)))
      assertEquals(world.sessionCount("alice"), 0)
      assertEquals(world.signup("alice", false), rejected(UsernameUnavailable))
      assertEquals(world.signup("bob", false), rejected(Forbidden))
    }
  }

  "3 approval activates after re-checking the namespace; rejection deletes the application and frees the name" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.configure(_.copy(requireApproval = true))
      Vector("alice", "bob", "carol").foreach(name => assertEquals(world.signup(name, false), Completed(SignupResult.Pending)))
      assertEquals(completed(world(_.listUsers(world.root))).find(_.id == "carol"), Some(ListedAccount("carol", Some("carol"), "carol", "human",
        AccountOrigin.Imperative, AccountStatus.Pending, false, Some(ListedDetails(world.email("carol"), world.now, CreatedVia.Signup, None, None,
          false, TotpState.Ok, false, None, true)), None)))
      assertEquals(world(_.approve(world.root, "alice")), Completed(()))
      val alice = world.row("alice")
      assertEquals((alice.status, alice.approvedBy, alice.approvedAt), (AccountStatus.Active, Some("root"), Some(world.now)))
      assertEquals(world.hooks.toVector, Vector("activated:alice"))
      assertEquals(world.sessionCount("alice"), 0)
      assert(world.live(completed(world.login("alice", password, None))))
      assertEquals(world(_.approve(world.root, "alice")), rejected(NotFound))
      assertEquals(world(_.reject(world.root, "bob")), Completed(()))
      assertEquals(world.stored("bob"), None)
      assertEquals(world.signup("bob", false), Completed(SignupResult.Pending))
      world.retained += "carol"
      assertEquals(world(_.approve(world.root, "carol")), rejected(UsernameUnavailable))
      assertEquals(world.row("carol").status, AccountStatus.Pending)
      assertEquals(world(_.reject(world.root, "carol")), Completed(()))
    }
  }

  "4 reserved, declared, existing, retained and invited names and a full cap are refused and persist nothing" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.member("alice", false)
      world.retained += "ghost"
      val invitation = completed(world(_.issueInvitation(world.root, "invited")))
      def persisted: (Set[String], Set[String]) = world.scope(inner => (inner.users.users.map(_.id).toSet, inner.users.enrollments.map(_.username).toSet))
      val before = persisted
      Vector("admin", "payroll", "ops", "dora", "alice", "ghost", "invited").foreach { name =>
        assertEquals(world.signup(name, false), rejected(UsernameUnavailable), name)
      }
      Vector("admin", "dora", "alice", "ghost").foreach { name =>
        assertEquals(world(_.issueInvitation(world.root, name)), rejected(UsernameUnavailable), name)
      }
      world.configure(_.copy(maxUsers = 1))
      assertEquals(world.signup("bob", false), rejected(Forbidden))
      assertEquals(persisted, before)
      assert(world.live(completed(world(_.redeemEnrollment(invitation.code, Some(world.email("invited")), world.credentials(false), None)))))
    }
  }

  "5 a failed TOTP proof persists nothing" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val unproven = NewCredentials(password, secretText, world.code(otherSecretText), false)
      assertEquals(world(_.signup("alice", world.email("alice"), unproven, None)), rejected(TotpMismatch))
      assertEquals(world.stored("alice"), None)
      val invitation = completed(world(_.issueInvitation(world.root, "bob")))
      assertEquals(world(_.redeemEnrollment(invitation.code, Some(world.email("bob")), unproven, None)), rejected(TotpMismatch))
      assertEquals(world.stored("bob"), None)
      assert(world.live(completed(world(_.redeemEnrollment(invitation.code, Some(world.email("bob")), world.credentials(false), None)))))
    }
  }

  "6 login with a password replacing the presented session, with mandatory TOTP in two stateless steps, never with a replayed step" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.member("alice", false)
      world.member("bob", true)
      assertEquals(world(_.login("root", password, None, None)), LoginDecision.NotImperative)
      val alice = completed(world.login("ALICE", password, None))
      val ops = world.scope(_.declaredSession("Ops"))
      val replacing = completed(world.loginReplacing("alice", password, None, Some(ops.secret)))
      assertEquals((world.live(alice), world.live(replacing), world.scope(_.browser(ops.secret))), (true, true, false))
      assertEquals(world.login("alice", wrongPassword, None), rejected(Unauthorized))
      assertEquals(world.login("bob", password, None), rejected(TotpRequired))
      assertEquals(world.row("bob").totpFailures, FailureCounter.Clear)
      assertEquals(world.login("bob", password, Some(world.code(secretText))), rejected(Unauthorized))
      world.tick()
      val code = world.code(secretText)
      assert(world.live(completed(world.login("bob", password, Some(code)))))
      assertEquals(world.row("bob").totpLastStep, world.step)
      assertEquals(world.login("bob", password, Some(code)), rejected(Unauthorized))
      assertEquals(counters(world.row("bob")), (0, 2, 0))
      world.tick()
      assert(world.live(completed(world.login("bob", password, Some(world.code(secretText))))))
    }
  }

  "7 a rejected password attempt is counted in the committed transaction, backs off and clears on success; during the lock a sign-in without a code is unauthorized and counts nothing" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.member("alice", false)
      // Design D27: were the rejection thrown, the transaction and the count it made would be rolled back.
      val first = Try(world.login("alice", wrongPassword, None))
      assertEquals(world.row("alice").passwordFailures, FailureCounter(1, Some(world.now)))
      assertEquals(first.toOption, Some(rejected(Unauthorized)))
      (2 to 9).foreach(_ => assertEquals(world.login("alice", wrongPassword, None), rejected(Unauthorized)))
      assertEquals(world.login("alice", wrongPassword, None), Rejected(Unauthorized, Some(FailurePath.Password)))
      assertOutcome(world.login("alice", password, None), rejected(Unauthorized), "the right password during the lock")
      assertOutcome(world.login("alice", wrongPassword, None), rejected(Unauthorized), "a wrong password during the lock")
      assertEquals(counters(world.row("alice")), (10, 0, 0))
      assertEquals(completed(world(_.listUsers(world.root))).flatMap(_.imperative).map(_.locked), Vector(true))
      world.clock.advance(Duration.ofMinutes(1))
      assertEquals(world.login("alice", wrongPassword, None), Rejected(Unauthorized, Some(FailurePath.Password)))
      world.clock.advance(Duration.ofSeconds(119))
      assertOutcome(world.login("alice", password, None), rejected(Unauthorized), "a second before the longer lock ends")
      assertEquals(counters(world.row("alice")), (11, 0, 0))
      world.clock.advance(Duration.ofSeconds(1))
      assert(world.live(completed(world.login("alice", password, None))))
      assertEquals(world.row("alice").passwordFailures, FailureCounter.Clear)
    }
  }

  "8 recovery replaces the password, deletes sessions, keeps tokens, consumes the step and clears the counters" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val first = world.member("alice", false)
      val second = completed(world.login("alice", password, None))
      val token = world.scope(_.token(first.session))
      world.tick()
      val code = world.code(secretText)
      assertEquals(world.login("alice", wrongPassword, None), rejected(Unauthorized))
      assertEquals(world.recover("alice", world.code(otherSecretText), newPassword), rejected(Unauthorized))
      assertEquals(counters(world.row("alice")), (1, 0, 1))
      assertEquals(world.recover("nobody", code, "too short"), rejected(WeakPassword))
      assertEquals(world.recover("alice", code, world.email("alice").toUpperCase), rejected(WeakPassword))
      val recovered = completed(world.recover("alice", code, newPassword))
      val row = world.row("alice")
      assertEquals((row.totpLastStep, counters(row), row.credentialsAt), (world.step, (0, 0, 0), world.now))
      assertEquals(Vector(first, second, recovered).map(world.live), Vector(false, false, true))
      assertEquals(world.sessionCount("alice"), 1)
      assert(world.scope(_.bearer(token)))
      assertEquals(world.hooks.last, "updated:alice:true")
      assertEquals(world.login("alice", password, None), rejected(Unauthorized))
      assert(world.live(completed(world.login("alice", newPassword, None))))
      assertEquals(world.recover("alice", code, password), rejected(Unauthorized))
      assertEquals(world.recover("root", code, newPassword), rejected(Unauthorized))
    }
  }

  "9 the counters are independent: recovery failures never lock login, a locked recovery is unauthorized and spends nothing, and TOTP counters lapse instead of clearing" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.member("bob", true)
      world.tick()
      (1 to 4).foreach(_ => assertEquals(world.recover("bob", world.code(otherSecretText), newPassword), rejected(Unauthorized)))
      assertEquals(world.recover("bob", world.code(otherSecretText), newPassword), Rejected(Unauthorized, Some(FailurePath.Recovery)))
      assertOutcome(world.recover("bob", world.code(secretText), newPassword), rejected(Unauthorized), "the right code during the recovery lock")
      assertEquals(counters(world.row("bob")), (0, 0, 5))
      assert(world.live(completed(world.login("bob", password, Some(world.code(secretText))))))
      (1 to 4).foreach(_ => assertEquals(world.login("bob", password, Some(world.code(otherSecretText))), rejected(Unauthorized)))
      world.tick()
      assert(world.live(completed(world.login("bob", password, Some(world.code(secretText))))))
      assertEquals(counters(world.row("bob")), (0, 4, 5))
      assertEquals(world.login("bob", password, Some(world.code(otherSecretText))), Rejected(Unauthorized, Some(FailurePath.Totp)))
      world.tick()
      assertEquals(world.login("bob", password, Some(world.code(secretText))), rejected(RateLimited(Duration.ofMinutes(15).minusSeconds(Totp.StepSeconds))))
      world.clock.advance(Duration.ofDays(7))
      assertEquals(world.login("bob", password, Some(world.code(otherSecretText))), rejected(Unauthorized))
      assertEquals(world.row("bob").totpFailures, FailureCounter(1, Some(world.now)))
      assert(world.live(completed(world.login("bob", password, Some(world.code(secretText))))))
      world.tick()
      assert(world.live(completed(world.recover("bob", world.code(secretText), newPassword))))
    }
  }

  "10 enrollment: issue, inspect, redeem once; re-issue replaces; revoke; an expired row does not hold the name" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val erin = completed(world(_.issueInvitation(world.root, "erin")))
      val expires = world.now.plus(Duration.ofHours(24))
      assertEquals(completed(world(_.inspectEnrollment(erin.code))), EnrollmentInfo("erin", EnrollmentKind.Invite, expires))
      assertEquals(completed(world(_.listEnrollments(world.root))), Vector(ListedEnrollment(erin.enrollment.id, "erin", EnrollmentKind.Invite, "root", world.now, expires)))
      assertEquals(world(_.redeemEnrollment(erin.code, None, world.credentials(false), None)), rejected(Invalid))
      val redeemed = completed(world(_.redeemEnrollment(erin.code, Some(world.email("erin")), world.credentials(false), None)))
      val row = world.row("erin")
      assertEquals((row.status, row.createdVia, row.createdBy, world.live(redeemed)), (AccountStatus.Active, CreatedVia.Enrollment, Some("root"), true))
      assertEquals(world.hooks.toVector, Vector("activated:erin"))
      assertEquals(world(_.redeemEnrollment(erin.code, Some(world.email("erin")), world.credentials(false), None)), rejected(NotFound))
      assertEquals(world(_.inspectEnrollment(erin.code)), rejected(NotFound))

      val replaced = completed(world(_.issueInvitation(world.root, "fred")))
      val current = completed(world(_.issueInvitation(world.root, "fred")))
      assertEquals(world(_.inspectEnrollment(replaced.code)), rejected(NotFound))
      assertEquals(completed(world(_.inspectEnrollment(current.code))).username, "fred")
      assertEquals(world(_.revokeEnrollment(world.root, current.enrollment.id)), Completed(()))
      assertEquals(world(_.inspectEnrollment(current.code)), rejected(NotFound))

      val gina = completed(world(_.issueInvitation(world.root, "gina")))
      world.configure(_.copy(enrollment = false))
      assertEquals(world(_.inspectEnrollment(gina.code)), rejected(NotFound))
      assertEquals(world(_.issueInvitation(world.root, "hugo")), rejected(NotFound))
      world.configure(_.copy(enrollment = true))
      world.clock.advance(Duration.ofHours(24).minusSeconds(1))
      val ivan = completed(world(_.issueInvitation(world.root, "ivan")))
      assertEquals(world.signup("gina", false), rejected(UsernameUnavailable))
      world.clock.advance(Duration.ofSeconds(1))
      assert(world.live(world.member("gina", false)))
      assertEquals(world(_.inspectEnrollment(gina.code)), rejected(NotFound))
      world.clock.advance(Duration.ofHours(24))
      def pending: Vector[String] = world.scope(_.users.enrollments.map(_.username))
      assertEquals(pending, Vector("ivan"))
      assertEquals(world(_.redeemEnrollment(ivan.code, Some(world.email("ivan")), world.credentials(false), None)), rejected(NotFound))
      assertEquals(pending, Vector.empty)
    }
  }

  "11 a reset replaces the credentials, keeps tokens, e-mail and admin flag, and is refused for self, pending and disabled targets" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val alice = world.member("alice", false)
      world.member("bob", false)
      val token = world.scope(_.token(alice.session))
      assertEquals(world(_.setAdmin(world.root, "alice", true, password)), Completed(()))
      world.configure(_.copy(enrollment = false, requireApproval = true))
      assertEquals(world.signup("carol", false), Completed(SignupResult.Pending))
      assertEquals(world(_.setEnabled(world.root, "bob", false)), Completed(()))
      Vector("alice", "carol", "bob").foreach { target =>
        assertEquals(world(_.issueReset(alice.session.credential, target, password)), rejected(Forbidden), target)
      }
      val reset = completed(world(_.issueReset(world.root, "alice", password)))
      assertEquals(completed(world(_.inspectEnrollment(reset.code))).kind, EnrollmentKind.Reset)
      assertEquals(completed(world(_.listEnrollments(world.root))).map(_.id), Vector(reset.enrollment.id))
      assert(world.live(completed(world.login("alice", password, None))))
      assertEquals(world.login("alice", wrongPassword, None), rejected(Unauthorized))
      world.tick()
      val replacement = NewCredentials(newPassword, otherSecretText, world.code(otherSecretText), true)
      assertEquals(world(_.redeemEnrollment(reset.code, Some(world.email("alice")), replacement, None)), rejected(Invalid))
      val redeemed = completed(world(_.redeemEnrollment(reset.code, None, replacement, None)))
      val row = world.row("alice")
      assertEquals((row.email, row.admin, row.totpRequired, counters(row), row.totpLastStep), (world.email("alice"), true, true, (0, 0, 0), world.step))
      assertEquals(Vector(alice, redeemed).map(world.live), Vector(false, true))
      assertEquals(world.sessionCount("alice"), 1)
      assert(world.scope(_.bearer(token)))
      assertEquals(world(_.redeemEnrollment(reset.code, None, replacement, None)), rejected(NotFound))
      assertEquals(world.login("alice", password, None), rejected(Unauthorized))
      world.tick()
      assertEquals(world.login("alice", newPassword, Some(world.code(secretText))), rejected(Unauthorized))
      assert(world.live(completed(world.login("alice", newPassword, Some(world.code(otherSecretText))))))
    }
  }

  "12 admin rules: imperative targets only, never self, admins only, and the actor's password for flag changes and resets" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val alice = world.member("alice", false).session.credential
      world.member("bob", false)
      val ops = world.scope(_.declaredSession("Ops")).credential
      assertEquals(world(_.listUsers(world.root.copy(browser = false))), rejected(Forbidden))
      assertEquals(completed(world(_.profile(world.root))), AccountProfile(world.declared.users.head, true, None, Vector.empty))
      Vector(alice, ops).foreach { actor =>
        assertEquals(world(_.listUsers(actor)), rejected(Forbidden))
        assertEquals(world(_.setAdmin(actor, "bob", true, password)), rejected(Forbidden))
        assertEquals(world(_.setEnabled(actor, "bob", false)), rejected(Forbidden))
      }
      assertEquals(world(_.setAdmin(world.root, "alice", true, wrongPassword)), rejected(ProofRejected))
      assertEquals(world.row("alice").admin, false)
      assertEquals(world(_.setAdmin(world.root, "Ops", true, password)), rejected(Forbidden))
      assertEquals(world(_.setEnabled(world.root, "root", false)), rejected(Forbidden))
      assertEquals(world(_.setAdmin(world.root, "nobody", true, password)), rejected(NotFound))
      assertEquals(world(_.setAdmin(world.root, "alice", true, password)), Completed(()))

      assertEquals(world(_.setAdmin(alice, "bob", true, wrongPassword)), rejected(ProofRejected))
      assertEquals(world(_.issueReset(alice, "bob", wrongPassword)), rejected(ProofRejected))
      assertEquals((counters(world.row("alice")), world.row("bob").admin), ((2, 0, 0), false))
      assertEquals(world(_.setAdmin(alice, "alice", false, password)), rejected(Forbidden))
      assertEquals(world(_.setEnabled(alice, "alice", false)), rejected(Forbidden))
      assertEquals(world(_.setAdmin(alice, "bob", true, password)), Completed(()))
      assertEquals((counters(world.row("alice")), world.row("bob").admin), ((0, 0, 0), true))
      assertEquals(completed(world(_.issueReset(alice, "bob", password))).enrollment.createdBy, "alice")

      val listed = completed(world(_.listUsers(alice))).map(entry => (entry.id, entry.origin, entry.status, entry.admin, entry.imperative.flatMap(_.pendingEnrollment)))
      assertEquals(listed, Vector(
        ("root", AccountOrigin.Declarative, AccountStatus.Active, true, None),
        ("Ops", AccountOrigin.Declarative, AccountStatus.Active, false, None),
        ("robot", AccountOrigin.Declarative, AccountStatus.Active, false, None),
        ("alice", AccountOrigin.Imperative, AccountStatus.Active, true, None),
        ("bob", AccountOrigin.Imperative, AccountStatus.Active, true, Some(EnrollmentKind.Reset))))
    }
  }

  "13 disabling deletes sessions, revokes tokens and the pending reset and keeps the name; enabling restores login" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val alice = world.member("alice", false)
      val token = world.scope(_.token(alice.session))
      val reset = completed(world(_.issueReset(world.root, "alice", password)))
      assertEquals(world(_.setEnabled(world.root, "alice", false)), Completed(()))
      assertEquals(world.row("alice").status, AccountStatus.Disabled)
      assertEquals((world.live(alice), world.sessionCount("alice"), world.scope(_.bearer(token))), (false, 0, false))
      assert(world.scope(_.rows.tokens("alice")).forall(_.revoked))
      assertEquals(world(_.inspectEnrollment(reset.code)), rejected(NotFound))
      assertEquals(world(_.profile(alice.session.credential)), rejected(Unauthorized))
      assertEquals(world.hooks.last, "updated:alice:false")
      assert(!world.scope(_.core.directory).exists(_.id == "alice"))
      assertEquals(world.login("alice", password, None), rejected(Unauthorized))
      assertEquals(world.login("alice", wrongPassword, None), rejected(Unauthorized))
      assertEquals(counters(world.row("alice")), (0, 0, 0))
      assertEquals(world.signup("alice", false), rejected(UsernameUnavailable))
      assertEquals(world(_.setEnabled(world.root, "alice", true)), Completed(()))
      assertEquals(world.hooks.last, "updated:alice:true")
      assert(world.live(completed(world.login("alice", password, None))))
      assert(!world.scope(_.bearer(token)))
    }
  }

  "14 self-service: e-mail and password; mandatory TOTP deletes the other sessions and binds the secret to the old authenticator" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val first = world.member("alice", false)
      val session = first.session.credential
      assertEquals(world(_.changeEmail(world.root, world.email("root"))), rejected(Forbidden))
      assertEquals(world(_.changeEmail(session, "not an address")), rejected(Invalid))
      assertEquals(world(_.changeEmail(session, world.email("changed"))), Completed(()))
      assertEquals(world(_.changePassword(session, wrongPassword, newPassword)), rejected(ProofRejected))
      assertEquals(world(_.changePassword(session, password, world.email("CHANGED"))), rejected(WeakPassword))
      assertEquals((world.row("alice").email, counters(world.row("alice")), world.live(first)), (world.email("changed"), (1, 0, 0), true))
      val second = completed(world.login("alice", password, None))
      world.tick()
      val initial = world.code(otherSecretText)
      assertEquals(world(_.replaceTotp(session, wrongPassword, otherSecretText, initial, None)), rejected(ProofRejected))
      assertEquals(world(_.replaceTotp(session, password, otherSecretText, world.code(secretText), None)), rejected(TotpMismatch))
      assertEquals(world(_.replaceTotp(session, password, otherSecretText, initial, None)), Completed(()))
      assertEquals(world(_.setTotpRequired(session, true, world.code(secretText))), rejected(ProofRejected))
      assertEquals(counters(world.row("alice")), (0, 1, 0))
      world.tick()
      assertEquals(world(_.setTotpRequired(session, true, world.code(otherSecretText))), Completed(()))
      assertEquals((world.row("alice").totpRequired, world.live(first), world.live(second)), (true, true, false))

      world.tick()
      val ahead = world.codeAhead(otherSecretText)
      assertEquals(world(_.replaceTotp(session, password, otherSecretText, world.code(otherSecretText), Some(ahead))), Completed(()))
      assertEquals(world.login("alice", password, Some(ahead)), rejected(Unauthorized))
      assertEquals(world.row("alice").totpLastStep, world.step + Totp.WindowSteps)
      world.tick()
      world.tick()
      val replacement = world.code(secretText)
      assertEquals(world(_.replaceTotp(session, password, secretText, replacement, None)), rejected(Invalid))
      assertEquals(world(_.replaceTotp(session, password, secretText, replacement, Some(replacement))), rejected(ProofRejected))
      assertEquals(world(_.replaceTotp(session, password, secretText, replacement, Some(world.code(otherSecretText)))), Completed(()))
      assertEquals(counters(world.row("alice")), (0, 0, 0))
      world.tick()
      assert(world.live(completed(world.login("alice", password, Some(world.code(secretText))))))
      world.tick()
      assertEquals(world(_.setTotpRequired(session, false, world.code(secretText))), Completed(()))
      val third = completed(world.login("alice", password, None))
      val changed = completed(world(_.changePassword(session, password, newPassword)))
      assertEquals(Vector(first, third, changed).map(world.live), Vector(false, false, true))
      assertEquals((world.sessionCount("alice"), world.hooks.last), (1, "updated:alice:true"))
      assertEquals(world(_.changeEmail(session, world.email("late"))), rejected(Unauthorized))
      assertEquals(world.login("alice", password, None), rejected(Unauthorized))
      assert(world.live(completed(world.login("alice", newPassword, None))))
    }
  }

  "15 a declared name colliding with an active or disabled account fails the directory closed, also with the master off" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.member("alice", false)
      world.member("bob", false)
      world.configure(_.copy(requireApproval = true))
      assertEquals(world.signup("carol", false), Completed(SignupResult.Pending))
      assertEquals(world(_.setEnabled(world.root, "bob", false)), Completed(()))
      val enabled = world.settings
      val clean = world.declared
      Vector(world.declaredUser("carol", "Carol") -> None, world.declaredUser("second", "Alice") -> Some("config"),
        world.declaredUser("Bob", "third") -> Some("config")).foreach { case (user, fault) =>
        Vector(enabled, None).foreach { master =>
          world.settings = master
          world.declared = clean
          world.declare(user)
          assertEquals(Try(world.scope(_.core.directory)).failed.toOption.collect { case AccountFailure(code) => code }, fault, s"${user.id} $master")
        }
      }
    }
  }

  "16 the master switch suspends without revoking, and creation flags alone leave existing accounts untouched" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val alice = world.member("alice", false)
      val token = world.scope(_.token(alice.session))
      val invitation = completed(world(_.issueInvitation(world.root, "bob")))
      val root = world.root
      val session = alice.session.credential
      val enabled = world.settings
      val hooks = world.hooks.toVector
      def authority: (Boolean, Boolean) = world.scope(inner => (inner.browser(alice.session.secret), inner.bearer(token)))
      def kept: (Boolean, Vector[Boolean], Int) = world.scope { inner =>
        (inner.rows.session(session.digest).nonEmpty, inner.rows.tokens("alice").map(_.revoked), inner.users.enrollments.size)
      }

      world.settings = None
      val created = world.credentials(false)
      val operations = Vector[ImperativeAccounts => AccountOutcome[Any]](
        _.signup("carol", world.email("carol"), created, None), _.recover("alice", created.totpCode, newPassword, None),
        _.inspectEnrollment(invitation.code), _.redeemEnrollment(invitation.code, Some(world.email("bob")), created, None),
        _.profile(session), _.changeEmail(session, world.email("other")), _.changePassword(session, password, newPassword),
        _.replaceTotp(session, password, secretText, created.totpCode, None), _.setTotpRequired(session, true, created.totpCode),
        _.listUsers(root), _.approve(root, "alice"), _.reject(root, "alice"), _.setEnabled(root, "alice", false),
        _.setAdmin(root, "alice", true, password), _.issueReset(root, "alice", password), _.issueInvitation(root, "carol"),
        _.listEnrollments(root), _.revokeEnrollment(root, invitation.enrollment.id))
      operations.zipWithIndex.foreach { case (operation, index) => assertEquals(world(operation), rejected(NotFound), s"operation $index") }
      assertEquals(world(_.login("alice", password, None, None)), LoginDecision.NotImperative)
      assertEquals(world.scope(_.core.directory), world.declared.users)
      assertEquals((authority, kept, world.hooks.toVector), ((false, false), (true, Vector(false), 1), hooks))

      world.settings = enabled.map(_.copy(signup = false, enrollment = false))
      assertEquals((authority, kept), ((true, true), (true, Vector(false), 1)))
      assertEquals(world.signup("carol", false), rejected(NotFound))
      assertEquals(world(_.issueInvitation(root, "carol")), rejected(NotFound))
      assert(world.live(completed(world.login("alice", password, None))))
      assertEquals(completed(world(_.profile(session))).imperative, Some(ProfileDetails(world.email("alice"), false, TotpState.Ok, true)))
      assertEquals(completed(world(_.listUsers(root))).map(_.id), Vector("root", "Ops", "robot", "alice"))
    }
  }

  "17 an undecryptable secret makes TOTP operations unavailable, leaves password login alone, and a reset re-keys" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      val alice = world.member("alice", false)
      world.member("bob", true)
      world.configure(_.copy(vault = world.keys.otherVault))
      world.tick()
      assert(world.live(completed(world.login("alice", password, None))))
      assertEquals(world.login("bob", password, Some(world.code(secretText))), rejected(Unavailable))
      assertEquals(world.recover("alice", world.code(secretText), newPassword), rejected(Unavailable))
      assertEquals(world(_.setTotpRequired(alice.session.credential, true, world.code(secretText))), rejected(Unavailable))
      assertEquals((counters(world.row("alice")), counters(world.row("bob"))), ((0, 0, 0), (0, 0, 0)))
      def states: Vector[Option[TotpState]] = completed(world(_.listUsers(world.root))).map(_.imperative.map(_.totp))
      assertEquals(states, Vector(None, None, None, Some(TotpState.Unavailable), Some(TotpState.Unavailable)))
      val reset = completed(world(_.issueReset(world.root, "bob", password)))
      completed(world(_.redeemEnrollment(reset.code, None, NewCredentials(newPassword, otherSecretText, world.code(otherSecretText), true), None)))
      assertEquals(states, Vector(None, None, None, Some(TotpState.Unavailable), Some(TotpState.Ok)))
      world.tick()
      assert(world.live(completed(world.login("bob", newPassword, Some(world.code(otherSecretText))))))
    }
  }

  /** An outcome as a failure text may show it: never a completed operation's value (a user with its hash, a session). */
  private def shown(outcome: AccountOutcome[Any]): String = outcome match {
    case Completed(_) => "Completed(<value>)"
    case Rejected(reason, locked) => s"Rejected($reason, $locked)"
  }
  private def assertOutcome(obtained: AccountOutcome[Any], expected: AccountOutcome[Any], clue: String): Unit =
    assert(obtained == expected, s"$clue: ${shown(obtained)}, expected ${shown(expected)}")
  private def assertOutcomes(obtained: Vector[AccountOutcome[Any]], expected: Vector[AccountOutcome[Any]], clue: String): Unit =
    assert(obtained == expected, obtained.map(shown).mkString(s"$clue: ", ", ", ""))
  /** Ten wrong passwords: the password lock holds for a minute from now. */
  private def lockPassword(world: World, name: String): Unit = {
    (1 until LockSchedule.Password.threshold).foreach(_ => assertOutcome(world.login(name, wrongPassword, None), rejected(Unauthorized), name))
    assertOutcome(world.login(name, wrongPassword, None), Rejected(Unauthorized, Some(FailurePath.Password)), name)
  }
  /** What a sign-in may write: the three counters and the last accepted step. */
  private def written(row: StoredImperativeUser): (FailureCounter, FailureCounter, FailureCounter, Long) =
    (row.passwordFailures, row.totpFailures, row.recoveryFailures, row.totpLastStep)

  "18 while the password lock holds, a wrong password with a valid code counts one code failure and leaves the code unspent; both wrong count nothing" in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      Vector("alice", "bob", "carol").foreach(name => world.member(name, true))
      world.tick()
      lockPassword(world, "alice")
      val before = world.row("alice")
      (1 to LockSchedule.Totp.threshold + 2).foreach { attempt =>
        assertOutcome(world.login("alice", wrongPassword, Some(world.code(otherSecretText))), rejected(Unauthorized), attempt.toString)
      }
      assertEquals(written(world.row("alice")), written(before))
      val code = world.code(secretText)
      assertOutcome(world.login("alice", wrongPassword, Some(code)), rejected(Unauthorized), "a wrong password with a valid code")
      assertEquals(written(world.row("alice")), written(before).copy(_2 = FailureCounter(1, Some(world.now))))
      assert(world.live(completed(world.login("alice", password, Some(code)))))
      assertEquals(written(world.row("alice")), (FailureCounter.Clear, FailureCounter(1, Some(world.now)), FailureCounter.Clear, world.step))

      // Five such attempts during the lock lock the code counter exactly as five wrong codes after the right password do.
      lockPassword(world, "carol")
      val viaLock = Vector.fill(LockSchedule.Totp.threshold)(world.login("carol", wrongPassword, Some(world.code(secretText))))
      val viaCode = Vector.fill(LockSchedule.Totp.threshold)(world.login("bob", password, Some(world.code(otherSecretText))))
      assertOutcomes(viaLock, Vector.fill(LockSchedule.Totp.threshold - 1)(rejected(Unauthorized)) :+ Rejected(Unauthorized, Some(FailurePath.Totp)), "during the lock")
      assertOutcomes(viaCode, viaLock, "unlocked, against the locked")
      assertEquals(world.row("carol").totpFailures, world.row("bob").totpFailures)
      assertEquals(world.row("carol").totpLastStep, world.row("bob").totpLastStep)
    }
  }

  ("19 while the password lock holds, the right password with an accepted code signs in, clears the counter and spends the step, " +
    "whatever totpRequired says; a pending account is pending-approval") in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.member("alice", true)
      world.member("dave", false)
      world.configure(_.copy(requireApproval = true))
      assertOutcome(world.signup("erin", true), Completed(SignupResult.Pending), "the application")
      world.tick()
      Vector("alice", "dave", "erin").foreach(name => lockPassword(world, name))
      val code = world.code(secretText)
      val alice = completed(world.login("alice", password, Some(code)))
      assert(world.live(alice))
      assertEquals(written(world.row("alice")), (FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear, world.step))
      // The spent step is refused as a wrong code is, and counted as one.
      assertOutcome(world.login("alice", password, Some(code)), rejected(Unauthorized), "the spent step again")
      assertEquals(world.row("alice").totpFailures, FailureCounter(1, Some(world.now)))
      assertOutcome(world.login("alice", password, Some(world.code(otherSecretText))), rejected(Unauthorized), "a wrong code")
      assertEquals(world.row("alice").totpFailures, FailureCounter(2, Some(world.now)))
      assert(world.live(completed(world.login("dave", password, Some(code)))))
      assertEquals(written(world.row("dave")), (FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear, world.step))
      assertOutcome(world.login("erin", password, Some(code)), rejected(PendingApproval), "the pending account with both factors")
      assertEquals(written(world.row("erin")), (FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear, world.step))
      assertEquals(world.sessionCount("erin"), 0)
    }
  }

  ("20 while the password lock holds, five attempts with exactly one right factor lock the code counter; then the right password with a valid " +
    "code is unauthorized and counts nothing until the code lock ends, and so it is for an account whose secret cannot be opened") in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.member("alice", true)
      world.member("bob", true)
      world.tick()
      lockPassword(world, "alice")
      val oneRight = Vector.tabulate(LockSchedule.Totp.threshold) { attempt =>
        if (attempt % 2 == 0) world.login("alice", password, Some(world.code(otherSecretText)))
        else world.login("alice", wrongPassword, Some(world.code(secretText)))
      }
      assertOutcomes(oneRight, Vector.fill(LockSchedule.Totp.threshold - 1)(rejected(Unauthorized)) :+ Rejected(Unauthorized, Some(FailurePath.Totp)), "one right factor")
      val codeLocked = written(world.row("alice"))
      assertEquals(codeLocked._2, FailureCounter(LockSchedule.Totp.threshold, Some(world.now)))
      def refusedUncounted(what: String): Unit = {
        val before = written(world.row("alice"))
        assertOutcome(world.login("alice", password, Some(world.code(secretText))), rejected(Unauthorized), what)
        assertOutcome(world.login("alice", wrongPassword, Some(world.code(secretText))), rejected(Unauthorized), what)
        assertOutcome(world.login("alice", password, Some(world.code(otherSecretText))), rejected(Unauthorized), what)
        assertEquals(written(world.row("alice")), before, what)
      }
      refusedUncounted("at once")
      // The password lock is renewed at each of its ends (1, 2, 4 and 8 minutes) until the code lock's 15 minutes are over.
      Vector(1L, 2L, 4L).foreach { minutes =>
        world.clock.advance(Duration.ofMinutes(minutes))
        assertOutcome(world.login("alice", wrongPassword, None), Rejected(Unauthorized, Some(FailurePath.Password)), s"after $minutes min")
        refusedUncounted(s"after $minutes min")
      }
      world.clock.advance(Duration.ofMinutes(8).minusSeconds(1))
      refusedUncounted("a second before both locks end")
      world.clock.advance(Duration.ofSeconds(1))
      assertOutcome(world.login("alice", wrongPassword, None), Rejected(Unauthorized, Some(FailurePath.Password)), "when both locks end")
      assert(world.live(completed(world.login("alice", password, Some(world.code(secretText))))))
      assertEquals(written(world.row("alice")), (FailureCounter.Clear, codeLocked._2, FailureCounter.Clear, world.step))

      lockPassword(world, "bob")
      val sealedBy = world.settings
      world.configure(_.copy(vault = world.keys.otherVault))
      val before = written(world.row("bob"))
      assertOutcome(world.login("bob", password, Some(world.code(secretText))), rejected(Unauthorized), "an unopenable secret, the right password")
      assertOutcome(world.login("bob", wrongPassword, Some(world.code(secretText))), rejected(Unauthorized), "an unopenable secret, a wrong password")
      assertEquals(written(world.row("bob")), before)
      world.settings = sealedBy
      assert(world.live(completed(world.login("bob", password, Some(world.code(secretText))))))
    }
  }

  ("21 while the password lock holds, the right password with a code whose step is already spent, still inside the window, is unauthorized, " +
    "opens no session and counts one code failure") in { (fixture: ImperativeFixture, keys: AccountKeys) =>
    withWorld(fixture, keys) { world =>
      world.member("alice", true)
      world.tick()
      val code = world.code(secretText)
      assert(world.live(completed(world.login("alice", password, Some(code)))))
      assertEquals(world.row("alice").totpLastStep, world.step)
      lockPassword(world, "alice")
      val (before, sessions) = (written(world.row("alice")), world.sessionCount("alice"))
      assertOutcome(world.login("alice", password, Some(code)), rejected(Unauthorized), "the spent code during the lock")
      assertEquals(world.sessionCount("alice"), sessions)
      assertEquals(written(world.row("alice")), before.copy(_2 = FailureCounter(1, Some(world.now))))
    }
  }

  "22 the user store: creation is insert-only, a change needs its one row, rows are listed in order, and what the tables refuse is a fault" in { (fixture: ImperativeFixture) =>
    withinCase { fixture.withBackend { backend =>
      def stored(id: String, at: Instant): StoredImperativeUser = StoredImperativeUser(id, AccountStatus.Active, s"$id@example.test",
        FastPasswordHasher.hash("synthetic password".toCharArray), SealedTotp("key", new Array[Byte](12), new Array[Byte](36)), 0L, false, false,
        FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear, at, CreatedVia.Signup, None, None, None, at, at)
      def write(change: ImperativeUserRepository => Unit): Unit = backend.transaction((users, _) => change(users))
      def refused(code: String)(change: ImperativeUserRepository => Unit): Unit = assertEquals(intercept[AccountFailure](write(change)).code, code)
      /** A refusal of the store itself, in a transaction of its own that rolls back. */
      def fault(refusal: String)(change: ImperativeUserRepository => Unit): Unit = {
        val failure = Try(write(change)).failed.toOption.getOrElse(fail(s"the store accepted $refusal"))
        assert(!failure.isInstanceOf[AccountFailure], s"$refusal is a fault of the store, not a rejection")
      }
      val alice = stored("alice", start)
      write(_.insertUser(stored("zoe", start)))
      write(_.insertUser(alice))
      refused("username-unavailable")(_.insertUser(alice.copy(email = "other@example.test")))
      refused("unavailable")(_.updateUser(stored("bob", start)))
      refused("unavailable")(_.deleteUser("bob"))
      refused("unavailable")(_.deleteUser("alice"))
      fault("a user id outside the username pattern")(_.insertUser(stored("Bob", start)))
      fault("a pending administrator")(_.insertUser(stored("bob", start).copy(status = AccountStatus.Pending, admin = true)))
      fault("a pending administrator by an update")(_.updateUser(alice.copy(status = AccountStatus.Pending, admin = true)))
      fault("an e-mail address of two characters")(_.insertUser(stored("bob", start).copy(email = "\uD83D\uDE00\uD83D\uDE00")))
      fault("an e-mail address of 255 characters")(_.insertUser(stored("bob", start).copy(email = "a" * 253 + "@b")))
      fault("a negative failure counter")(_.updateUser(alice.copy(recoveryFailures = FailureCounter(-1, None))))
      fault("U+0000 in a text to store")(_.updateUser(alice.copy(email = "alice\u0000@example.test")))
      fault("U+0000 in a text to look up")(_.user("ali\u0000ce"))
      fault("U+0000 in the id of an application to reject")(_.deleteUser("ali\u0000ce"))
      assertEquals(backend.transaction((users, _) => users.users.map(row => (row.id, row.email, row.status, row.admin))),
        Vector(("alice", alice.email, AccountStatus.Active, false), ("zoe", "zoe@example.test", AccountStatus.Active, false)))

      val first = StoredEnrollment("enrollment-b", Secrets.digest("first code"), "bob", EnrollmentKind.Invite, "root", start, start.plusSeconds(60))
      val later = StoredEnrollment("enrollment-a", Secrets.digest("later code"), "dan", EnrollmentKind.Invite, "root", start.plusSeconds(1), start.plusSeconds(60))
      val same = later.copy(id = "enrollment-c", digest = Secrets.digest("same instant"), username = "eve", createdAt = start)
      Vector(later, same, first).foreach(row => write(_.putEnrollment(row)))
      fault("an enrollment under another name's digest")(_.putEnrollment(first.copy(id = "enrollment-d", username = "carol")))
      fault("an enrollment under another name's id")(_.putEnrollment(first.copy(digest = Secrets.digest("other code"), username = "carol")))
      fault("an enrollment digest that is not a digest")(_.putEnrollment(first.copy(id = "enrollment-d", digest = "synthetic", username = "carol")))
      // `free` would be stored as it is: a free id, a free digest, a name without an enrollment. Each row below differs
      // from it by U+0000 in one text. (In the digest it would be no digest either, which the line above refuses.)
      val free = first.copy(id = "enrollment-d", digest = Secrets.digest("free code"), username = "carol")
      fault("U+0000 in an enrollment's id")(_.putEnrollment(free.copy(id = "enrollment-\u0000")))
      fault("U+0000 in an enrollment's username")(_.putEnrollment(free.copy(username = "car\u0000ol")))
      fault("U+0000 in the id of an enrollment's creator")(_.putEnrollment(free.copy(createdBy = "ro\u0000ot")))
      fault("U+0000 in a digest to look up")(_.enrollmentByDigest("\u0000" + first.digest.drop(1)))
      fault("U+0000 in the id of an enrollment to delete")(_.deleteEnrollment("enrollment-\u0000"))
      assertEquals(backend.transaction((users, _) => users.enrollments), Vector(first, same, later))
    }}
  }

  "23 the identity rows: a row is read by its key and among all with every value, a key is all three of its parts, a write under a stored key replaces that row alone and a delete removes it alone; a unit that fails keeps nothing of them" in { (fixture: ImperativeFixture) =>
    withinCase { fixture.withBackend { backend =>
      def write(change: ImperativeUserRepository => Unit): Unit = backend.transaction { (users, _) =>
        users.lockDirectory()
        change(users)
      }
      def held: Vector[StoredIdentity] = backend.transaction((users, _) => users.identities)
      def ordered(rows: StoredIdentity*): Vector[StoredIdentity] = rows.toVector.sortBy(_.key.digest)
      val (acme, other) = (ProviderName.parse("acme").get, ProviderName.parse("acme-2").get)
      // Every value of the row differs from every other value of it, so that two fields kept under each other's name show.
      val full = StoredIdentity(IdentityKey(acme, "tenant-one", "subject-one"), Some("ursula"), Some("ursula.k"), Some("Ursula K\u00e4stner"), Some("ursula@example.org"),
        RuleOutcome.Review, Some("staff"), Instant.parse("2026-02-03T04:05:06.789012Z"), Instant.parse("2026-03-04T05:06:07.890123Z"))
      val bare = StoredIdentity(IdentityKey(acme, "tenant-one", "subject-two"), None, None, None, None, RuleOutcome.Deny, None, start, start.plusSeconds(1))
      // The longest parts and display values the rows take, each character outside the basic plane: a length is counted
      // in characters, as the table counts it.
      val wide = "\uD835\uDD18"
      val longest = StoredIdentity(IdentityKey(acme, wide * 255, wide * 255), None, Some(wide * 254), Some(wide * 254), Some(wide * 254), RuleOutcome.Admit, None, start, start)
      write { users =>
        Vector(full, bare, longest).foreach(users.putIdentity)
        // The unit reads what it wrote.
        assertEquals((users.identity(full.key), users.identities), (Some(full), ordered(full, bare, longest)))
      }
      backend.transaction { (users, _) =>
        assertEquals(Vector(full, bare, longest).map(row => users.identity(row.key)), Vector(full, bare, longest).map(Some(_)))
        assertEquals(users.identities, ordered(full, bare, longest))
        assertEquals(users.identity(IdentityKey(acme, "tenant-one", "subject-three")), None)
      }
      write(_.deleteIdentity(longest.key))
      // A key is the provider, the scope and the subject: a row that differs from `full` in one of them is another row.
      val elsewhere = full.copy(key = full.key.copy(scope = "tenant-two"), account = Some("victor"))
      val another = full.copy(key = full.key.copy(provider = other), account = Some("wanda"))
      // The scope and the subject of `full`, joined, are those of this key too.
      val shifted = full.copy(key = IdentityKey(acme, "tenant-onesubject-", "one"), account = Some("xavier"))
      write(users => Vector(elsewhere, another, shifted).foreach(users.putIdentity))
      assertEquals(held, ordered(full, bare, elsewhere, another, shifted))
      val replaced = full.copy(account = None, login = None, name = Some("Ursula"), email = None, outcome = RuleOutcome.Admit, rule = None,
        createdAt = start.plusSeconds(5), checkedAt = start.plusSeconds(6))
      write(_.putIdentity(replaced))
      assertEquals(held, ordered(replaced, bare, elsewhere, another, shifted))
      write { users =>
        users.deleteIdentity(elsewhere.key)
        users.deleteIdentity(IdentityKey(acme, "tenant-one", "subject-three"))
      }
      assertEquals(held, ordered(replaced, bare, another, shifted))
      // A unit that fails after a write and after a delete leaves the rows as they were.
      val lost = bare.copy(key = bare.key.copy(subject = "subject-four"))
      intercept[IllegalArgumentException](write { users =>
        users.putIdentity(lost)
        users.putIdentity(bare.copy(outcome = RuleOutcome.Admit))
        users.deleteIdentity(another.key)
        throw new IllegalArgumentException("synthetic failure of the unit")
      })
      assertEquals(held, ordered(replaced, bare, another, shifted))
    }}
  }

  "24 the identity rows: what the rows refuse of an identity is a fault of the store, of a row to write and of a key to look up or delete" in { (fixture: ImperativeFixture) =>
    withinCase { fixture.withBackend { backend =>
      def fault(refusal: String)(change: ImperativeUserRepository => Any): Unit = {
        val failure = Try(backend.transaction { (users, _) => users.lockDirectory(); change(users) }).failed.toOption.getOrElse(fail(s"the store accepted $refusal"))
        assert(!failure.isInstanceOf[AccountFailure], s"$refusal is a fault of the store, not a rejection")
      }
      val acme = ProviderName.parse("acme").get
      // `kept` is stored as it is; each row below differs from it in one value.
      val kept = StoredIdentity(IdentityKey(acme, "tenant-one", "subject-one"), Some("ursula"), Some("ursula.k"), Some("Ursula"), Some("ursula@example.org"),
        RuleOutcome.Review, Some("staff"), start, start)
      def keyed(scope: String, subject: String): StoredIdentity = kept.copy(key = IdentityKey(acme, scope, subject))
      backend.transaction { (users, _) => users.lockDirectory(); users.putIdentity(kept) }
      fault("a provider name outside its pattern")(_.putIdentity(kept.copy(key = kept.key.copy(provider = ProviderName.fromProduct(Tuple1("Acme"))))))
      fault("an empty scope")(_.putIdentity(keyed("", "subject-two")))
      fault("an empty subject")(_.putIdentity(keyed("tenant-one", "")))
      fault("a scope of 256 characters")(_.putIdentity(keyed("s" * 256, "subject-two")))
      fault("a subject of 256 characters")(_.putIdentity(keyed("tenant-one", "s" * 256)))
      fault("a control character in a scope")(_.putIdentity(keyed("tenant\u0007one", "subject-two")))
      fault("a control character in a subject")(_.putIdentity(keyed("tenant-one", "subject\u009ftwo")))
      fault("U+0000 in a subject")(_.putIdentity(keyed("tenant-one", "subject\u0000two")))
      fault("an account outside the username pattern")(_.putIdentity(kept.copy(account = Some("Ursula"))))
      fault("a login of 255 characters")(_.putIdentity(kept.copy(login = Some("l" * 255))))
      fault("a name of 255 characters")(_.putIdentity(kept.copy(name = Some("n" * 255))))
      fault("an e-mail address of 255 characters")(_.putIdentity(kept.copy(email = Some("e" * 255))))
      fault("a rule outside the rule-name pattern")(_.putIdentity(kept.copy(rule = Some("Staff"))))
      fault("U+0000 in a login")(_.putIdentity(kept.copy(login = Some("ursula\u0000k"))))
      fault("U+0000 in a name")(_.putIdentity(kept.copy(name = Some("Ursula\u0000"))))
      fault("U+0000 in an e-mail address")(_.putIdentity(kept.copy(email = Some("ursula\u0000@example.org"))))
      fault("U+0000 in a rule")(_.putIdentity(kept.copy(rule = Some("sta\u0000ff"))))
      // A subject that has no UTF-8 form has no digest: it is refused before it is looked up, written or deleted.
      fault("a subject that UTF-8 cannot encode, to write")(_.putIdentity(keyed("tenant-one", "subject\uD800")))
      fault("a subject that UTF-8 cannot encode, to look up")(_.identity(IdentityKey(acme, "tenant-one", "subject\uD800")))
      fault("a control character in a scope to delete")(_.deleteIdentity(IdentityKey(acme, "tenant\u0007one", "subject-one")))
      assertEquals(backend.transaction((users, _) => users.identities), Vector(kept))
    }}
  }

  "25 the user store: an account that is no application is removed by its one row that is not pending; a pending row, an unknown id and a second removal are unavailable, and U+0000 in the id is a fault" in { (fixture: ImperativeFixture) =>
    withinCase { fixture.withBackend { backend =>
      def stored(id: String, status: AccountStatus): StoredImperativeUser = StoredImperativeUser(id, status, s"$id@example.test",
        FastPasswordHasher.hash("synthetic password".toCharArray), SealedTotp("key", new Array[Byte](12), new Array[Byte](36)), 0L, false, false,
        FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear, start, CreatedVia.Signup, None, None, None, start, start)
      def write(change: ImperativeUserRepository => Unit): Unit = backend.transaction((users, _) => change(users))
      def unavailable(what: String)(change: ImperativeUserRepository => Unit): Unit = assertEquals(intercept[AccountFailure](write(change)).code, "unavailable", what)
      def held: Vector[(String, AccountStatus)] = backend.transaction((users, _) => users.users.map(row => row.id -> row.status))
      Vector(stored("alice", AccountStatus.Active), stored("bob", AccountStatus.Disabled), stored("carol", AccountStatus.Pending)).foreach(row => write(_.insertUser(row)))
      unavailable("a pending row")(_.removeUser("carol"))
      unavailable("an unknown id")(_.removeUser("dave"))
      write(_.removeUser("alice"))
      unavailable("a second removal")(_.removeUser("alice"))
      val fault = Try(write(_.removeUser("bo\u0000b"))).failed.toOption.getOrElse(fail("the store accepted U+0000 in the id of an account to remove"))
      assert(!fault.isInstanceOf[AccountFailure], "U+0000 in the id is a fault of the store, not a rejection")
      assertEquals(held, Vector("bob" -> AccountStatus.Disabled, "carol" -> AccountStatus.Pending))
      // A unit that fails after a removal keeps the row.
      intercept[IllegalArgumentException](write { users =>
        users.removeUser("bob")
        throw new IllegalArgumentException("synthetic failure of the unit")
      })
      assertEquals(held, Vector("bob" -> AccountStatus.Disabled, "carol" -> AccountStatus.Pending))
      write(_.removeUser("bob"))
      assertEquals(held, Vector("carol" -> AccountStatus.Pending))
    }}
  }

  // Of the library's own sessions, which only a store's public parts give.
  if (sessions == SessionSource.Library) "26 the library's sessions hold an owner's session, one past its end too, its token, issued or managed by configuration, revoked or not, and its indexing preference, of whatever service, its own choice, an administrator's override or an epoch that a change left; an owner without any of them holds nothing, and so does one whose preference is again that of an account without one; under a service's owner keys the key is what is asked of the sessions and the tokens, and the id itself of the preferences" in { (fixture: ImperativeFixture) =>
    withinCase { fixture.withBackend { backend =>
      val parts = fixture.library.getOrElse(fail("the fixture gives no public parts of its store"))
      val keyed: String => String = id => s"key-of-$id"
      def holds(owner: String): Boolean = backend.transaction((_, _) => parts.sessions(() => Vector.empty).holds(owner))
      def holdsKeyed(owner: String): Boolean = backend.transaction((_, _) => parts.sessions(() => Vector.empty, keyed).holds(owner))
      def session(owner: String, end: Option[Instant]): StoredSession =
        StoredSession(s"session-of-$owner", owner, Secrets.digest(s"synthetic session of $owner"), Secrets.digest("synthetic password hash"), end)
      def token(owner: String, revoked: Boolean, managed: Boolean): StoredToken =
        StoredToken(s"token-of-$owner", owner, Secrets.digest(s"synthetic token of $owner"), "Contract client", start, revoked, Vector("api"), managed)
      backend.transaction { (_, rows) =>
        rows.insertSession(session("anna", None))
        rows.insertSession(session("bea", Some(Instant.EPOCH)))
        rows.insertToken(token("cleo", revoked = false, managed = false))
        rows.insertToken(token("dina", revoked = true, managed = false))
        rows.insertToken(token("edda", revoked = false, managed = true))
        rows.insertSession(session(keyed("fenja"), None))
        rows.insertToken(token(keyed("gail"), revoked = true, managed = false))
        val opting = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
        val (own, other) = (parts.indexing(IndexingService.Haystack, opting), parts.indexing(IndexingService.Blabber, opting))
        own.setChoice("ines", IndexingChoice.Disable)
        own.setOverride("jana", IndexingChoice.Enable)
        other.setChoice("kira", IndexingChoice.Disable)
        // Turned off and on again: the choices are the inherited ones, and the epoch is not.
        Vector(IndexingChoice.Disable, IndexingChoice.Inherit).foreach(own.setChoice("lena", _))
        // Chosen what the policy gives anyway, and given up: all of it is as for an account without a preference.
        Vector(IndexingChoice.Enable, IndexingChoice.Inherit).foreach(own.setChoice("mara", _))
        own.setChoice(keyed("nora"), IndexingChoice.Disable)
      }
      assertEquals(Vector("ines", "jana", "kira", "lena").map(holds), Vector.fill(4)(true))
      assertEquals(Vector("mara", "nora").map(holds), Vector(false, false))
      assertEquals(Vector("ines", "jana", "nora").map(holdsKeyed), Vector(true, true, false))
      assertEquals(Vector("anna", "bea", "cleo", "dina", "edda").map(holds), Vector.fill(5)(true))
      assertEquals(Vector("fenja", "gail", "hana").map(holds), Vector.fill(3)(false))
      assertEquals(Vector("fenja", "gail").map(holdsKeyed), Vector(true, true))
      assertEquals(Vector("anna", "cleo", keyed("fenja")).map(holdsKeyed), Vector.fill(3)(false))
    }}
  }
}
