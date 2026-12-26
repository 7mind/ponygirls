package ponygirls.auth

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import cats.syntax.all.*
import distage.{DIKey, ModuleDef}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import java.nio.file.Path
import java.sql.{Connection, DriverManager}
import java.time.Clock
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.boundary.{ConfiguredTokens, DigestReader, Presented}
import ponygirls.auth.http4s.PlaneSnapshot
import scala.compiletime.testing.typeCheckErrors
import scala.concurrent.duration.*
import scala.util.Using
import zio.ZIO

private[auth] trait StorageFixture {
  /** A storage over empty stores, whose units of work run side by side where the store lets them. */
  def withStorage(body: AccountStorage => Unit): Unit
  /** A storage over empty stores under the rules a service states, and the installation of a declared directory as
    * the store installs it with a rule of the service's own (one that admits everything here): the storage's `checked`
    * installation. */
  def withRules(rules: AccountRules)(body: (AccountStorage, (DeclaredDirectory, Vector[AccountUser]) => Unit) => Unit): Unit
  /** A storage over empty stores under a service's rules that tells `effects` what its units change beside the
    * account rows, and the storage's `checked` installation (with a rule of the service's that admits everything). */
  def withEffects(rules: AccountRules, effects: AccountEffects)(body: (AccountStorage, DeclaredInstallation[PlaneSnapshot]) => Unit): Unit
}

/** What [[AccountStorage]] guarantees of its units of work whatever keeps the rows: stated once and run on the in-memory
  * storage and on the shared PostgreSQL tables. */
abstract class AccountStorageContract(repo: Repo.AxisChoiceDef) extends AccountSpec(repo) {
  protected def production: ModuleDef = new ModuleDef {
    tag(Repo.Prod)
    make[PostgresStorageFixture]
    make[StorageFixture].using[PostgresStorageFixture]
  }
  protected final def fixtures: ModuleDef = new ModuleDef {
    make[AccountKeys].fromResource(() => AccountKeys.temporary("account-storage-rules-"))
    make[Derived].fromEffect(() => ZIO.attemptBlocking(verified))
    make[MemoryStorageFixture].tagged(Repo.Dummy)
    make[StorageFixture].using[MemoryStorageFixture].tagged(Repo.Dummy)
    include(production)
  }
  override protected def config: TestConfig = {
    val base = super.config
    val suite = Set(DIKey[AccountKeys], DIKey[Derived], DIKey[IORuntime])
    base.copy(memoizationRoots = base.memoizationRoots ++ suite, forcedRoots = base.forcedRoots ++ suite)
  }
  private def storageCase(name: String)(body: (StorageFixture, Path) => IORuntime ?=> Unit): Unit = name in {
    (fixture: StorageFixture, keys: AccountKeys, runtime: IORuntime) => withinCase(body(fixture, keys.directory)(using runtime))
  }
  private def refused(code: String)(unit: IO[Any])(using IORuntime): Unit = assertEquals(intercept[AccountFailure](unit.unsafeRunSync()).code, code)
  /** The rules of a service that differ from the standard ones in every value about its tokens; its installations
    * are the standard ones, and those that sweep have their own cases. */
  private val serviceRules = AccountRules(scopes = _.forall(Set("read", "raw")), tokenIds = TokenIds.Uuid, ownerTokens = OwnerTokens.Gated,
    bearerForm = BearerForm.Also(_.startsWith("configured.")), installation = AccountInstallation.Scoped)

  protected val SyntheticPassword = "synthetic-storage-password-not-a-secret"
  protected lazy val users = Vector(AccountUser("alice", "human", "Alice", Some("alice"), Some(Password.hash(SyntheticPassword.toCharArray)), true, AccountOrigin.Declarative))
  protected lazy val declared = DeclaredDirectory(users, Set.empty)
  /** The check of the password, made before the unit of work that signs in. */
  protected lazy val verified: Derived = DerivedBefore.signIn(SyntheticPassword, users.flatMap(_.passwordHash)*)

  private inline def diagnostics(inline source: String): String = typeCheckErrors(source).map(_.message).mkString("\n")

  "the view of a unit of work that only reads has none of the calls that write or exclude: the compiler refuses them" in { withinCase {
    val refused = List(
      diagnostics("(??? : AccountReads).installDeclared(???, ???)"),
      diagnostics("(??? : AccountReads).loginReplacing(???, ???, ???, ???, ???)"),
      diagnostics("(??? : AccountReads).logout(???, ???)"),
      diagnostics("(??? : AccountReads).issue(???, ???, ???)"),
      diagnostics("(??? : AccountReads).revoke(???, ???, ???)"),
      diagnostics("(??? : AccountReads).imperative(???, ???, ???, ???, ???, ???)"),
      diagnostics("(??? : AccountReads).indexing(???, ???)"))
    refused.foreach(error => assert(error.contains("is not a member of ponygirls.auth.AccountReads"), error))
    // The same calls on the view of a transaction, and the reads on both views, are the port.
    assertEquals(diagnostics("(??? : AccountStore).logout(???, ???); (??? : AccountStore).tokens(???); (??? : AccountReads).tokens(???)"), "")
  }}

  "no call of a unit of work takes a password hasher: where the derivations made before the unit are expected the compiler refuses one, and nothing outside the module makes them" in { withinCase {
    val refused = List(
      diagnostics("(??? : AccountStore).loginReplacing(???, ???, ???, (??? : PasswordHasher), ???)"),
      diagnostics("(??? : AccountStore).imperative(???, ???, ???, (??? : PasswordHasher), ???, ???)"),
      diagnostics("(??? : ImperativeTransactions).run((??? : PasswordHasher))((core: ImperativeAccounts) => ())"),
      diagnostics("(??? : IndexingAccountTransactions).run((??? : PasswordHasher))((core: ImperativeAccounts, preferences: IndexingPreferences) => ())"))
    refused.foreach(error => assert(error.contains("Required: ponygirls.auth.Derived"), error))
    // A password alone, as the port took it before, is refused too.
    assert(diagnostics("(??? : AccountStore).loginReplacing(???, ???, ???, None)").nonEmpty)
    assert(diagnostics("new Derived(Map.empty, Map.empty, _ => false, () => ())").contains("cannot be accessed"), "the results of derivations can be made up")
    // The derivations made before a unit of work, and none, are what the calls take.
    assertEquals(diagnostics("(??? : AccountStore).loginReplacing(???, ???, ???, Derived.none, ???); (??? : ImperativeTransactions).run(Derived.none)(_ => ())"), "")
  }}

  storageCase("a unit of work that only reads sees what the transactions before it wrote, and of a transaction that runs beside it everything or nothing") { (fixture, _) =>
    fixture.withStorage { storage =>
      val session = storage.transaction { store =>
        store.installDeclared(declared, users)
        store.loginReplacing(users, "alice", SyntheticPassword, verified, None).session
      }.unsafeRunSync()
      assertEquals(storage.read(store => (store.browser(users, session.secret), store.bearer(users, session.secret), store.tokens("alice"),
        store.directory(None, declared).map(_.id), store.administrator(None, declared, "alice"), store.activeImperativeUsers())).unsafeRunSync(),
        (Some(session.credential), None, Vector.empty, Vector("alice"), false, 0))
      val rounds = 20
      // Each transaction changes two tokens together: it issues a pair, or revokes the pair that is active.
      val writer = (1 to rounds).toList.traverse_ { round =>
        storage.transaction { store => store.issue(users, session.credential, s"first-$round"); store.issue(users, session.credential, s"second-$round"); () } *>
          storage.transaction(store => store.tokens("alice").filterNot(_.revoked).foreach(token => store.revoke(users, session.credential, token.id)))
      }
      val (observed, last) = (for {
        done <- IO.ref(false)
        seen <- IO.ref(Vector.empty[(Int, Int)])
        reader = storage.read(_.tokens("alice")).flatMap(listed => seen.update(_ :+ (listed.count(!_.revoked), listed.size))).whileM_(done.get.map(!_))
        _ <- (writer.guarantee(done.set(true)), reader, reader).parTupled
        observed <- seen.get
        last <- storage.read(_.tokens("alice"))
      } yield (observed, last)).timeout(60.seconds).unsafeRunSync()
      assert(observed.nonEmpty)
      // A pair half issued or half revoked is one active token, or an odd number of listed ones.
      assertEquals(observed.filterNot((active, listed) => (active == 0 || active == 2) && listed % 2 == 0), Vector.empty)
      assertEquals((last.count(!_.revoked), last.size), (0, 2 * rounds))
    }
  }

  storageCase("a storage built without rules runs under the standard ones in every unit: a token carries api and an id of the standard form, and a list of scopes that is not api is invalid and writes nothing; a view of the port that states no rule admits api alone") { (fixture, _) =>
    fixture.withStorage { storage =>
      val session = storage.transaction { store =>
        store.installDeclared(declared, users)
        store.loginReplacing(users, "alice", SyntheticPassword, verified, None).session
      }.unsafeRunSync()
      Vector(Vector("read"), Vector("api", "read"), Vector.empty).foreach(list => refused("invalid")(storage.transaction(_.issue(users, session.credential, "Refused", list))))
      refused("invalid")(storage.transaction(_.issue(users, session.credential, "tab\there")))
      assertEquals(storage.read(_.tokens("alice")).unsafeRunSync(), Vector.empty)
      val issued = storage.transaction(store => Vector(store.issue(users, session.credential, "Plain"), store.issue(users, session.credential, "Stated", AccountScopes.Api))).unsafeRunSync()
      assert(issued.forall(_.token.id.matches("issued-[0-9a-f-]{36}")), issued.map(_.token.id))
      assertEquals(storage.read(_.tokens("alice")).unsafeRunSync().map(token => (token.scopes, token.source)), Vector.fill(2)((Vector("api"), "issued")))
      // The port's own default, for a view that wraps a store and states nothing: api goes to the three-argument call.
      val wrapped = storage.transaction { store =>
        val view = new AccountStore {
          export store.{issue as _, *}
          def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = store.issue(users, session, name)
        }
        (view.issue(users, session.credential, "Through a view", AccountScopes.Api).token.scopes, scala.util.Try(view.issue(users, session.credential, "Refused", Vector("read"))).failed.toOption)
      }.unsafeRunSync()
      assertEquals(wrapped, (Vector("api"), Some(AccountFailure("invalid"))))
    }
  }

  storageCase("a storage built under a service's rules applies them in every unit and in its installation: the scopes it admits in their order, its form of ids, the tokens of an owner that is not eligible kept and gated") { (fixture, _) =>
    fixture.withRules(serviceRules) { (storage, install) =>
      install(declared, users)
      def signIn(): AccountSession = storage.transaction(_.loginReplacing(users, "alice", SyntheticPassword, verified, None)).unsafeRunSync().session
      val session = signIn()
      val issued = storage.transaction(_.issue(users, session.credential, "Scoped", Vector("raw", "read"))).unsafeRunSync()
      assertEquals(java.util.UUID.fromString(issued.token.id).toString, issued.token.id)
      assertEquals(storage.read(_.tokens("alice")).unsafeRunSync(), Vector(issued.token))
      assertEquals((issued.token.name, issued.token.scopes, issued.token.source, issued.token.revoked), ("Scoped", Vector("raw", "read"), "issued", false))
      // The name of an issued token is the library's rule under every rule value: no control character.
      refused("invalid")(storage.transaction(_.issue(users, session.credential, "tab\there", Vector("read"))))
      // The rule refuses api, which the call without a list asks for, and a scope it does not know.
      refused("invalid")(storage.transaction(_.issue(users, session.credential, "Refused")))
      refused("invalid")(storage.transaction(_.issue(users, session.credential, "Refused", Vector("read", "admin"))))
      val bearer = storage.read(_.bearer(users, issued.secret)).unsafeRunSync().getOrElse(fail("the token does not authenticate"))
      // Gated: the installation that removes the owner leaves the token; it is refused, and authenticates again.
      install(DeclaredDirectory(Vector.empty, Set.empty), Vector.empty)
      assertEquals(storage.read(store => (store.bearer(Vector.empty, issued.secret), store.tokens("alice").map(_.revoked))).unsafeRunSync(), (None, Vector(false)))
      install(declared, users)
      assertEquals(storage.read(store => (store.bearer(users, issued.secret), store.browser(users, session.secret))).unsafeRunSync(), (Some(bearer), None))
      // The service's form of a bearer's secret: a value of it is looked up, and finds no row here.
      assertEquals(storage.read(_.bearer(users, "configured.synthetic-value-of-no-row")).unsafeRunSync(), None)
    }
  }

  storageCase("an administrator disables an imperative account and enables it again, through the storage's own sessions for the core: under the standard rules its issued token is revoked for good, under Gated it is kept, refused while the account is disabled and authenticates again") { (fixture, keys) =>
    import AccountTransferSupport.{MovableClock, Ports, Start}
    val administered = DeclaredDirectory(users, Set("alice"))
    val SecondFactor = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    /** Whether the token is revoked while the account is disabled, and whom its secret authenticates then and once
      * the account is enabled again. */
    def scenario(storage: AccountStorage, install: (DeclaredDirectory, Vector[AccountUser]) => Unit): (Vector[Boolean], Option[String], Option[String]) = {
      val settings = AccountTransferSupport.unwritten(AccountTransferSupport.vault(keys)).settings
      val clock = new MovableClock(Start)
      def core[A](work: ImperativeAccounts => AccountOutcome[A]): A = {
        clock.advance(1)
        Ports.imperative(storage, settings, administered, clock)(work) match {
          case AccountOutcome.Completed(value) => value
          case AccountOutcome.Rejected(reason, _) => fail(s"the core refused: $reason")
        }
      }
      def bearer(secret: String): Option[String] = storage.read(store => store.bearer(store.directory(Some(settings), administered), secret)).unsafeRunSync().map(_.userId)
      install(administered, users)
      val admin = Ports.signIn(storage, users, "alice", SyntheticPassword)
      val member = core(_.signup("ivan", "ivan@example.test", NewCredentials(SyntheticPassword, SecondFactor, Ports.code(SecondFactor, clock.now), requireTotp = false), None)) match {
        case SignupResult.Active(signedIn) => signedIn.session
        case SignupResult.Pending => fail("the account was not activated")
      }
      val issued = storage.transaction(store => store.issue(store.directory(Some(settings), administered), member.credential, "Ivan's client")).unsafeRunSync()
      assertEquals(bearer(issued.secret), Some("ivan"))
      core(_.setEnabled(admin.credential, "ivan", false))
      val disabled = (storage.read(_.tokens("ivan")).unsafeRunSync().map(_.revoked), bearer(issued.secret))
      core(_.setEnabled(admin.credential, "ivan", true))
      (disabled._1, disabled._2, bearer(issued.secret))
    }
    fixture.withStorage(storage => assertEquals(scenario(storage, (directory, declaredUsers) => storage.transaction(_.installDeclared(directory, declaredUsers)).unsafeRunSync()),
      (Vector(true), None, None)))
    fixture.withRules(AccountRules.standard.copy(ownerTokens = OwnerTokens.Gated))((storage, install) => assertEquals(scenario(storage, install), (Vector(false), None, Some("ivan"))))
  }

  // ---- the operations and the hook of a service that keeps its own credential boundary (design `20261201-1843`,
  // slice L2), through each store's own views: what the row-level contract states of them holds through the store. ----

  /** What a service was told, by any thread, in order; an effect fails while its switch is on. */
  private final class Told extends AccountEffects {
    private val events = Vector.newBuilder[String]
    @volatile var failInstalling = false
    @volatile var failEnded = false
    def installing(): Unit = synchronized {
      events += "installing"
      if (failInstalling) throw new IllegalStateException("synthetic failure of the service's effect")
    }
    def sessionEnded(owner: String, sessionId: String): Unit = synchronized {
      events += s"sessionEnded:$owner:$sessionId"
      if (failEnded) throw new IllegalStateException("synthetic failure of the service's effect")
    }
    def all: Vector[String] = synchronized(events.result())
    def ended: Vector[String] = all.filter(_.startsWith("sessionEnded:"))
    def installations: Int = all.count(_ == "installing")
  }
  /** Sessions of a service's own that pass every call on to the library's, and note that they were asked. */
  private final class Front(library: AccountSessions, asked: java.util.concurrent.ConcurrentLinkedQueue[String]) extends AccountSessions {
    def lockOwners(declarative: Vector[String], imperative: Vector[String]): Unit = { asked.add("lockOwners"); library.lockOwners(declarative, imperative) }
    def sessionOwner(secret: String): Option[String] = { asked.add("sessionOwner"); library.sessionOwner(secret) }
    def live(session: AccountCredential): Boolean = { asked.add("live"); library.live(session) }
    def establish(user: AccountUser, replaced: Option[String]): AccountSession = { asked.add(s"establish:${user.id}"); library.establish(user, replaced) }
    override def establishEnding(user: AccountUser, replaced: Option[String], lifetime: java.time.Duration): AccountSession = {
      asked.add(s"establishEnding:${user.id}")
      library.establishEnding(user, replaced, lifetime)
    }
    def revokeSessions(userId: String, keep: Option[AccountCredential]): Unit = { asked.add(s"revokeSessions:$userId"); library.revokeSessions(userId, keep) }
    def revokeTokens(userId: String): Unit = { asked.add(s"revokeTokens:$userId"); library.revokeTokens(userId) }
    def activated(user: AccountUser): Unit = { asked.add(s"activated:${user.id}"); library.activated(user) }
    def updated(user: AccountUser): Unit = { asked.add(s"updated:${user.id}:${user.enabled}"); library.updated(user) }
    override def adminChanged(userId: String): Unit = { asked.add(s"adminChanged:$userId"); library.adminChanged(userId) }
  }
  private def snapshot(directory: DeclaredDirectory, imperative: Option[ImperativeSettings]): PlaneSnapshot =
    PlaneSnapshot(directory.users, directory, imperative, ConfiguredTokens.perCheck(Vector.empty, DigestReader.Bounded))
  private def own(installation: DeclaredInstallation[PlaneSnapshot], directory: DeclaredDirectory, imperative: Option[ImperativeSettings]): IO[Unit] = installation match {
    case DeclaredInstallation.Own(install) => install(snapshot(directory, imperative))
    case DeclaredInstallation.Reconciled => fail("no installation of the storage's own")
  }
  private val SecondFactor = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"

  storageCase("the views of every store state the operations of a service's own boundary: an installation with managed tokens, lockOwners, pin and endSession on the store, live and grant on the reads; a view that states nothing of one refuses it") { (fixture, _) =>
    val told = new Told
    fixture.withEffects(serviceRules, told) { (storage, _) =>
      val secret = "configured.synthetic-managed-secret"
      val managed = ManagedToken("11111111-2222-4333-8444-555555555555", "alice", Secrets.digest(secret), "Managed by configuration", Vector("read", "raw"))
      storage.transaction(_.install(imperativeAccountsOn = false, declared, users, Some(Vector(managed)))).unsafeRunSync()
      val session = storage.transaction(_.loginReplacing(users, "alice", SyntheticPassword, verified, None)).unsafeRunSync().session
      // The reads: the grant by the secret and by the credential, and live by the kind.
      val (bySecret, byCredential, sessionLive, tokenLive, crossed) = storage.read { reads =>
        val grant = reads.grant(users, secret)
        (grant, grant.flatMap(found => reads.grant(users, found.credential)), reads.live(users, session.credential), grant.map(found => reads.live(users, found.credential)),
          reads.live(users, session.credential.copy(browser = false)))
      }.unsafeRunSync()
      assertEquals(bySecret, Some(AccountGrant(AccountCredential("alice", "human", managed.id, managed.digest, false), Vector("read", "raw"), true)))
      assertEquals((byCredential, sessionLive, tokenLive, crossed), (bySecret, true, Some(true), false))
      assertEquals(storage.read(_.tokens("alice")).unsafeRunSync().map(token => (token.id, token.source, token.scopes)), Vector((managed.id, "configured", Vector("read", "raw"))))
      // A mint as a service makes one: the owner's exclusion first, then the session's pin, then the library's issue.
      val (pinned, issued, pinnedToken) = storage.transaction { store =>
        store.lockOwners(Vector("alice"), Vector.empty)
        val live = store.pin(users, session.credential)
        val token = store.issue(users, session.credential, "Minted", Vector("read"))
        (live, token, store.grant(users, token.secret).map(grant => store.pin(users, grant.credential)))
      }.unsafeRunSync()
      assertEquals((pinned, pinnedToken, issued.token.scopes), (true, Some(true), Vector("read")))
      refused("forbidden")(storage.transaction(_.revoke(users, session.credential, managed.id)))
      // The sign-out by the credential; a second one finds no session.
      storage.transaction(_.endSession(users, session.credential)).unsafeRunSync()
      refused("unauthorized")(storage.transaction(_.endSession(users, session.credential)))
      assertEquals(storage.transaction(store => (store.pin(users, session.credential), store.browser(users, session.secret))).unsafeRunSync(), (false, None))
      assertEquals(told.all, Vector("installing", s"sessionEnded:alice:${session.credential.tokenId}"))
      // The installation that lists no token removes the managed one; the issued one stays.
      storage.transaction(_.install(imperativeAccountsOn = false, declared, users, Some(Vector.empty))).unsafeRunSync()
      assertEquals(storage.read(store => (store.grant(users, secret), store.tokens("alice").map(_.id))).unsafeRunSync(), (None, Vector(issued.token.id)))
      // A view that wraps a store and states nothing of an operation refuses it: it must pass the call on.
      val wrapped = storage.transaction { store =>
        val view = new AccountStore {
          export store.{directory, activeImperativeUsers, browser, bearer, tokens, administrator, installDeclared, loginReplacing, logout, revoke, imperative, indexing}
          def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = store.issue(users, session, name)
        }
        Vector[() => Any](() => view.live(users, session.credential), () => view.grant(users, secret), () => view.pin(users, session.credential), () => view.endSession(users, session.credential),
          () => view.lockOwners(Vector("alice"), Vector.empty), () => view.install(imperativeAccountsOn = false, declared, users, None), () => view.sessions(() => users))
          .map(call => scala.util.Try(call()).failed.toOption.map(_.getClass.getSimpleName))
      }.unsafeRunSync()
      assertEquals(wrapped.distinct, Vector(Some("UnsupportedOperationException")))
    }
  }

  storageCase("an effect is told inside the unit of work and takes effect with it or not at all: one that throws ends the unit, and nothing of the unit exists, the account rows included") { (fixture, _) =>
    val told = new Told
    fixture.withEffects(AccountRules.standard, told) { (storage, checked) =>
      val secret = Secrets.generate()
      val managed = Some(Vector(ManagedToken("cfg-a", "alice", Secrets.digest(secret), "Managed", AccountScopes.Api)))
      def unauthorized(): Unit = refused("unauthorized")(storage.transaction(_.loginReplacing(users, "alice", SyntheticPassword, verified, None)))
      def failed(unit: IO[Any]): Unit = assertEquals(intercept[IllegalStateException](unit.unsafeRunSync()).getMessage, "synthetic failure of the service's effect")
      // An installation whose effect throws installs nothing, by each of the store's installations: no fingerprint
      // (the sign-in is refused) and no token.
      told.failInstalling = true
      failed(storage.transaction(_.install(imperativeAccountsOn = false, declared, users, managed)))
      failed(storage.transaction(_.installDeclared(declared, users)))
      failed(own(checked, declared, None))
      unauthorized()
      assertEquals((told.installations, storage.read(store => (store.bearer(users, secret), store.tokens("alice"))).unsafeRunSync()), (3, (None, Vector.empty)))
      told.failInstalling = false
      storage.transaction(_.install(imperativeAccountsOn = false, declared, users, managed)).unsafeRunSync()
      own(checked, declared, None).unsafeRunSync()
      assertEquals((told.installations, storage.read(_.bearer(users, secret)).unsafeRunSync().map(_.tokenId)), (5, Some("cfg-a")))
      val session = storage.transaction(_.loginReplacing(users, "alice", SyntheticPassword, verified, None)).unsafeRunSync().session
      // A session's end whose effect throws does not end it, by either sign-out and by an installation.
      told.failEnded = true
      failed(storage.transaction(_.logout(users, session.secret)))
      failed(storage.transaction(_.endSession(users, session.credential)))
      failed(storage.transaction(_.installDeclared(DeclaredDirectory(Vector.empty, Set.empty), Vector.empty)))
      assertEquals(storage.read(_.browser(users, session.secret)).unsafeRunSync(), Some(session.credential))
      told.failEnded = false
      storage.transaction(_.logout(users, session.secret)).unsafeRunSync()
      assertEquals(storage.read(_.browser(users, session.secret)).unsafeRunSync(), None)
      assertEquals(told.ended, Vector.fill(4)(s"sessionEnded:alice:${session.credential.tokenId}"))
    }
  }

  storageCase("a refusal after deleting a session reaches the typed caller after rollback, becomes a dispatcher reply but a defect does not; only the committed replacement is announced") { (fixture, keys) =>
    val conflict = AccountFailure("conflict")
    val defect = new IllegalStateException("synthetic failed side effect")
    val veto = new AtomicReference[Option[RuntimeException]](Some(conflict))
    val effects = new AccountEffects {
      def installing(): Unit = ()
      def sessionEnded(owner: String, sessionId: String): Unit = veto.get.foreach(throw _)
    }
    fixture.withEffects(AccountRules.standard, effects) { (storage, checked) =>
      val settings = AccountTransferSupport.unwritten(AccountTransferSupport.vault(keys)).settings
      val current = snapshot(declared, Some(settings))
      val notifications = new AtomicReference(Vector.empty[String])
      val watch = AccountLifecycle.Observed(id => IO(notifications.updateAndGet(_ :+ id)).void, _ => IO.unit, _ => IO.unit)
      ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2).use { runtime =>
        val policy = new DeclarativeAccountService(storage, () => current, runtime, IndexingService.Haystack, IndexingPolicy.defaults,
          BearerSecretPasswords.Accepted, checked, watch).policy
        val body = io.circe.Json.obj("login" -> io.circe.Json.fromString("alice"), "password" -> io.circe.Json.fromString(SyntheticPassword))
        val client = "192.0.2.17"
        for {
          _ <- policy.install(current).rethrow
          prior <- storage.transaction(_.loginReplacing(users, "alice", SyntheticPassword, verified, None).session)
          captured <- policy.resolve(_ => Presented(prior.secret, true, true)).rethrow
          refused <- policy.logout(captured, None)
          _ = assert(refused.left.exists(_ eq conflict))
          replacing = policy.admitting(client)(policy.imperativeLogin(_, current, settings, body, Some(prior.secret), client))(_.cookie != CookieEffect.Keep)
          rejected <- replacing
          _ = assertEquals(rejected.map(_.map(_.status)), Right(Right(409)))
          _ <- IO(veto.set(Some(defect)))
          failed <- replacing.attempt
          _ = assert(failed.left.exists(_ eq defect))
          stillLive <- policy.live(captured).rethrow
          _ = assert(stillLive && notifications.get.isEmpty)
          _ <- IO(veto.set(None))
          accepted <- replacing
          _ = assert(accepted.exists(_.exists(_.cookie != CookieEffect.Keep)))
          stale <- policy.live(captured).rethrow
          _ = assert(!stale && notifications.get == Vector(captured.authority.tokenId))
        } yield ()
      }.unsafeRunSync()
    }
  }

  storageCase("a failed reload source publishes the original failure without changing the last installed directory; a failed callback and log cannot suppress the next change") { (fixture, _) =>
    fixture.withStorage { storage =>
      val before = snapshot(declared, None)
      val after = snapshot(DeclaredDirectory(users.map(_.copy(displayName = "Alice II")) :+ users.head.copy(id = "bob", login = Some("bob")), Set.empty), None)
      val current = new AtomicReference[Either[Throwable, PlaneSnapshot]](Right(before))
      val failure = new IllegalStateException("synthetic rejected reload")
      val delivered = new AtomicReference(Vector.empty[String])
      val watch = AccountLifecycle.Observed(_ => IO.unit, id => if (id == "alice") throw failure else IO(delivered.updateAndGet(_ :+ id)).void,
        _ => IO.raiseError(failure))
      ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2).use { runtime =>
        val service = new DeclarativeAccountService(storage, () => current.get.fold(throw _, identity), runtime, IndexingService.Haystack,
          IndexingPolicy.defaults, BearerSecretPasswords.Accepted, DeclaredInstallation.Reconciled, watch)
        def reload(next: IO[PlaneSnapshot]) = service.reloaded(next, value => IO(current.set(value)))
        for {
          _ <- service.install(before)
          session <- storage.transaction(_.loginReplacing(users, "alice", SyntheticPassword, verified, None).session)
          identify = service.policy.identify(_ => Presented(session.secret, true, true))
          rejected <- reload(IO.raiseError(failure))
          closed <- identify.attempt
          _ = assert(rejected.left.exists(_ eq failure) && closed.left.exists(_ eq failure) && delivered.get.isEmpty)
          published <- reload(IO.pure(after))
          recovered <- identify.rethrow
          _ = assert(published.contains(after) && recovered.displayName == "Alice II")
          _ = assertEquals(delivered.get, Vector("bob"))
        } yield ()
      }.unsafeRunSync()
    }
  }

  storageCase("the sweeping installation through the store, which is given whether the imperative accounts are on, by install and by the storage's checked installation: on, the session of an active imperative account stays; off, it ends and the service is told; an installation that is not given it is refused") { (fixture, keys) =>
    import AccountTransferSupport.{MovableClock, Ports, Start}
    val told = new Told
    fixture.withEffects(AccountRules.standard.copy(installation = AccountInstallation.Sweeping), told) { (storage, checked) =>
      val settings = AccountTransferSupport.unwritten(AccountTransferSupport.vault(keys)).settings
      val clock = new MovableClock(Start)
      def member(name: String): AccountSession = {
        clock.advance(1)
        Ports.imperative(storage, settings, declared, clock)(_.signup(name, s"$name@example.test", NewCredentials(SyntheticPassword, SecondFactor, Ports.code(SecondFactor, clock.now), requireTotp = false), None)) match {
          case AccountOutcome.Completed(SignupResult.Active(signedIn)) => signedIn.session
          case other => fail(s"the account was not activated: $other")
        }
      }
      def live(session: AccountSession): Boolean = storage.read(store => store.browser(store.directory(Some(settings), declared), session.secret)).unsafeRunSync().nonEmpty
      own(checked, declared, Some(settings)).unsafeRunSync()
      val alice = storage.transaction(_.loginReplacing(users, "alice", SyntheticPassword, verified, None)).unsafeRunSync().session
      val (ivan, judy) = (member("ivan"), member("judy"))
      // The accounts on, by both installations: nothing ends.
      storage.transaction(_.install(imperativeAccountsOn = true, declared, users, None)).unsafeRunSync()
      own(checked, declared, Some(settings)).unsafeRunSync()
      assertEquals((live(ivan), live(judy), live(alice), told.ended), (true, true, true, Vector.empty))
      // It is not given whether they are on: refused, and nothing ends.
      refused("config")(storage.transaction(_.installDeclared(declared, users)))
      // The accounts off, by install: the sessions of both imperative accounts end, the declared user's stays.
      storage.transaction(_.install(imperativeAccountsOn = false, declared, users, None)).unsafeRunSync()
      assertEquals((live(ivan), live(judy), live(alice)), (false, false, true))
      assertEquals(told.ended.toSet, Set(s"sessionEnded:ivan:${ivan.credential.tokenId}", s"sessionEnded:judy:${judy.credential.tokenId}"))
      // And by the storage's own installation: a session made since, by a process that has the accounts on.
      val kate = member("kate")
      own(checked, declared, None).unsafeRunSync()
      assertEquals((live(kate), live(alice), told.ended.last, told.ended.size), (false, true, s"sessionEnded:kate:${kate.credential.tokenId}", 3))
    }
  }

  storageCase("a service puts sessions of its own in front of the library's and runs the imperative core over them: every call of the core reaches the library's through the service's, with the answers of the storage's own core, and the sessions the core has removed are told to the service") { (fixture, keys) =>
    import AccountTransferSupport.{MovableClock, Ports, Start}
    val administered = DeclaredDirectory(users, Set("alice"))
    /** What the scenario answers, with the core `core` runs each operation by: the member's session before and after
      * the administrator disables the account, and after it is enabled again. */
    def scenario(storage: AccountStorage, settings: ImperativeSettings, core: (MovableClock, ImperativeAccounts => AccountOutcome[Any]) => Any): (Vector[Boolean], AccountSession) = {
      val clock = new MovableClock(Start)
      def run[A](work: ImperativeAccounts => AccountOutcome[A]): A = {
        clock.advance(1)
        core(clock, work) match {
          case AccountOutcome.Completed(value) => value.asInstanceOf[A]
          case other => fail(s"the core refused: $other")
        }
      }
      def live(session: AccountSession): Boolean = storage.read(store => store.browser(store.directory(Some(settings), administered), session.secret)).unsafeRunSync().nonEmpty
      storage.transaction(_.installDeclared(administered, users)).unsafeRunSync()
      val admin = Ports.signIn(storage, users, "alice", SyntheticPassword)
      val member = run(_.signup("ivan", "ivan@example.test", NewCredentials(SyntheticPassword, SecondFactor, Ports.code(SecondFactor, clock.now), requireTotp = false), None)) match {
        case SignupResult.Active(signedIn) => signedIn.session
        case SignupResult.Pending => fail("the account was not activated")
      }
      val before = live(member)
      run(_.setEnabled(admin.credential, "ivan", false))
      val disabled = live(member)
      run(_.setEnabled(admin.credential, "ivan", true))
      (Vector(before, disabled, live(member)), member)
    }
    val settings = AccountTransferSupport.unwritten(AccountTransferSupport.vault(keys)).settings
    val told = new Told
    val asked = new java.util.concurrent.ConcurrentLinkedQueue[String]
    var fronted = Vector.empty[Boolean]
    fixture.withEffects(AccountRules.standard, told) { (storage, _) =>
      val (answers, member) = scenario(storage, settings, (clock, work) => Ports.over(storage, settings, administered, clock, new Front(_, asked))(work))
      fronted = answers
      assertEquals(answers, Vector(true, false, false))
      assertEquals(told.ended, Vector(s"sessionEnded:ivan:${member.credential.tokenId}"))
      val calls = asked.toArray.toVector.map(_.toString)
      assert(Vector("lockOwners", "establish:ivan", "activated:ivan", "live", "revokeSessions:ivan", "revokeTokens:ivan", "updated:ivan:false", "updated:ivan:true").forall(calls.contains), calls)
    }
    // The storage's own core, over the library's sessions alone: the same answers.
    fixture.withStorage(storage => assertEquals(scenario(storage, settings, (clock, work) => Ports.imperative(storage, settings, administered, clock)(work))._1, fronted))
  }

  storageCase("the views of every store state what a service's own account port needs that reconciles in each unit of work and keeps the rows under owner keys of its own: reconcile and reconciled, live by owner, id and digest, the library's sessions under the service's mapping; a view that states nothing of one refuses it") { (fixture, keys) =>
    val told = new Told
    fixture.withEffects(AccountRules.standard, told) { (storage, _) =>
      // The service's id is none a row can hold (longer than 128 characters); its owner key is.
      def key(id: String): String = Secrets.digest("synthetic-owner-key:" + id)
      val wide = "alice-" + "w" * 200
      val public = users.map(_.copy(id = wide))
      val keyed = public.map(user => user.copy(id = key(user.id)))
      refused("config")(storage.transaction(_.reconcile(public)))
      refused("config")(storage.read(_.reconciled(public)))
      // The reconciliation by itself, and the read that says whether it has anything to do.
      assertEquals(storage.read(_.reconciled(keyed)).unsafeRunSync(), false)
      storage.transaction(_.reconcile(keyed)).unsafeRunSync()
      assertEquals(storage.read(_.reconciled(keyed)).unsafeRunSync(), true)
      storage.transaction(_.reconcile(keyed)).unsafeRunSync()
      assertEquals(told.all, Vector("installing", "installing"))
      // A declared sign-in under the keys; its session and a token judged by owner, id and digest, whatever their kind.
      val first = storage.transaction(_.loginReplacing(keyed, "alice", SyntheticPassword, verified, None)).unsafeRunSync().session
      val issued = storage.transaction(_.issue(keyed, first.credential, "Under the service's key")).unsafeRunSync()
      assertEquals(first.credential.userId, key(wide))
      assertEquals(storage.read(reads => (reads.live(keyed, key(wide), first.credential.tokenId, first.credential.digest), reads.live(keyed, key(wide), issued.token.id, Secrets.digest(issued.secret)),
        reads.live(keyed, wide, first.credential.tokenId, first.credential.digest), reads.live(keyed, key(wide), issued.token.id, first.credential.digest))).unsafeRunSync(), (true, true, false, false))
      // The library's sessions under the service's mapping: they are given and answer the service's ids, and keep the
      // rows under the keys. A name is retained under its key or, without ASCII case, as a row's id itself.
      val (session, answers) = storage.transaction { store =>
        val sessions = store.sessions(() => public, key)
        sessions.lockOwners(Vector(wide), Vector.empty)
        val session = sessions.establish(public.head, Some(first.secret))
        (session, (sessions.sessionOwner(session.secret), sessions.sessionOwner(first.secret), sessions.live(session.credential), sessions.live(session.credential.copy(userId = key(wide))),
          sessions.retained(wide), sessions.retained(key(wide)), sessions.retained("nobody"), store.browser(keyed, session.secret).map(_.userId)))
      }.unsafeRunSync()
      assertEquals(session.credential.userId, wide)
      assertEquals(answers, (Some(wide), None, true, false, true, true, false, Some(key(wide))))
      storage.transaction(_.sessions(() => public, key).revokeSessions(wide, None)).unsafeRunSync()
      assertEquals(storage.read(_.browser(keyed, session.secret)).unsafeRunSync(), None)
      // The service is told of each session these sessions removed, with the owner as the rows have it.
      assertEquals(told.ended, Vector(s"sessionEnded:${key(wide)}:${first.credential.tokenId}", s"sessionEnded:${key(wide)}:${session.credential.tokenId}"))
      // The imperative core over those sessions keeps an account's session under the key of its name.
      val settings = AccountTransferSupport.unwritten(AccountTransferSupport.vault(keys)).settings
      val clock = new AccountTransferSupport.MovableClock(AccountTransferSupport.Start)
      val directory = DeclaredDirectory(public, Set.empty)
      val member = new PasswordDerivations(UnitsOpen.hasher(FastPasswordHasher)).blocking { derived =>
        storage.transaction { store =>
          val sessions = store.sessions(() => store.directory(Some(settings), directory), key)
          store.imperativeOver(Some(settings), directory, sessions, sessions, derived, clock)
            .signup("ivan", "ivan@example.test", NewCredentials(SyntheticPassword, SecondFactor, AccountTransferSupport.Ports.code(SecondFactor, clock.now), requireTotp = false), None)
        }.unsafeRunSync()
      } match {
        case AccountOutcome.Completed(SignupResult.Active(signedIn)) => signedIn.session
        case other => fail(s"the account was not activated: $other")
      }
      assertEquals(member.credential.userId, "ivan")
      assertEquals(storage.read { reads =>
        reads.browser(reads.directory(Some(settings), directory).map(user => user.copy(id = key(user.id))), member.secret).map(_.userId)
      }.unsafeRunSync(), Some(key("ivan")))
      // A view that wraps a store and states nothing of an operation refuses it: it must pass the call on.
      val wrapped = storage.transaction { store =>
        val view = new AccountStore {
          export store.{directory, activeImperativeUsers, browser, bearer, tokens, administrator, installDeclared, loginReplacing, logout, revoke, imperative, indexing}
          def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = store.issue(users, session, name)
        }
        Vector[() => Any](() => view.reconcile(keyed), () => view.reconciled(keyed), () => view.live(keyed, key(wide), first.credential.tokenId, first.credential.digest),
          () => view.sessions(() => public, key)).map(call => scala.util.Try(call()).failed.toOption.map(_.getClass.getSimpleName))
      }.unsafeRunSync()
      assertEquals(wrapped.distinct, Vector(Some("UnsupportedOperationException")))
    }
  }

  storageCase("installDeclared with the users given by name asks for them once, after the directory's exclusion and the shared check, where the reconciliation judges them: a declaration that an imperative account collides with is config and they are not asked for; without a collision their failure is the unit's and nothing is written; given, they are installed as installDeclared(declared, users) installs them; a view that states nothing of it refuses it") { (fixture, keys) =>
    import AccountTransferSupport.{MovableClock, Ports, Start}
    final class Unmappable extends RuntimeException("synthetic failure of a service's mapping of its users")
    fixture.withStorage { storage =>
      val settings = AccountTransferSupport.unwritten(AccountTransferSupport.vault(keys)).settings
      val clock = new MovableClock(Start)
      var asked = 0
      // Given by name, the users are installed as the strict form installs them.
      storage.transaction(_.installDeclared(declared) { asked += 1; users }).unsafeRunSync()
      assertEquals((asked, storage.read(_.reconciled(users)).unsafeRunSync()), (1, true))
      Ports.imperative(storage, settings, declared, clock)(_.signup("ivan", "ivan@example.test",
        NewCredentials(SyntheticPassword, SecondFactor, Ports.code(SecondFactor, clock.now), requireTotp = false), None)) match {
        case AccountOutcome.Completed(SignupResult.Active(_)) => ()
        case other => fail(s"the account was not activated: $other")
      }
      // A declaration that claims the account's name: the shared check refuses it, and the users are not asked for.
      val claiming = DeclaredDirectory(users :+ AccountUser("ivan", "human", "Ivan", Some("ivan-declared"), users.head.passwordHash, true, AccountOrigin.Declarative), Set.empty)
      refused("config")(storage.transaction(_.installDeclared(claiming) { asked += 1; throw new Unmappable }))
      assertEquals(asked, 1)
      // Without a collision they are asked for, once, and their failure ends the unit: the fingerprints stay as they were.
      val wider = users :+ AccountUser("bob", "human", "Bob", Some("bob"), users.head.passwordHash, true, AccountOrigin.Declarative)
      intercept[Unmappable](storage.transaction(_.installDeclared(DeclaredDirectory(wider, Set.empty)) { asked += 1; throw new Unmappable }).unsafeRunSync())
      assertEquals((asked, storage.read(reads => (reads.reconciled(users), reads.reconciled(wider))).unsafeRunSync()), (2, (true, false)))
      storage.transaction(_.installDeclared(DeclaredDirectory(wider, Set.empty))(wider)).unsafeRunSync()
      assertEquals(storage.read(reads => (reads.reconciled(users), reads.reconciled(wider))).unsafeRunSync(), (false, true))
      // A view that wraps a store and states nothing of the operation refuses it: it must pass the call on.
      val wrapped = storage.transaction { store =>
        val view = new AccountStore {
          export store.{directory, activeImperativeUsers, browser, bearer, tokens, administrator, loginReplacing, logout, revoke, imperative, indexing}
          def installDeclared(declared: DeclaredDirectory, users: Vector[AccountUser]): Unit = store.installDeclared(declared, users)
          def issue(users: Vector[AccountUser], session: AccountCredential, name: String): AccountIssued = store.issue(users, session, name)
        }
        scala.util.Try(view.installDeclared(declared)(users)).failed.toOption.map(_.getClass.getSimpleName)
      }.unsafeRunSync()
      assertEquals(wrapped, Some("UnsupportedOperationException"))
    }
  }

  storageCase("sessionEnded is told by the unit that removed the session and by no unit after it: after a sign-out by the credential, a sign-out by the secret finds no session, and a sign-in that presents it, a revocation, an installation and its sweep remove nothing of it and tell nothing; each session is told once, by the unit that removed it") { (fixture, _) =>
    val told = new Told
    fixture.withEffects(AccountRules.standard.copy(installation = AccountInstallation.Sweeping), told) { (storage, _) =>
      storage.transaction(_.install(imperativeAccountsOn = false, declared, users, None)).unsafeRunSync()
      def signIn(previous: Option[String]): AccountLogin = storage.transaction(_.loginReplacing(users, "alice", SyntheticPassword, verified, previous)).unsafeRunSync()
      val (ended, kept) = (signIn(None).session, signIn(None).session)
      def of(session: AccountSession): String = s"sessionEnded:alice:${session.credential.tokenId}"
      storage.transaction(_.endSession(users, ended.credential)).unsafeRunSync()
      assertEquals(told.ended, Vector(of(ended)))
      // The units after it: none finds the session, none tells it again.
      refused("unauthorized")(storage.transaction(_.logout(users, ended.secret)))
      refused("unauthorized")(storage.transaction(_.endSession(users, ended.credential)))
      val after = signIn(Some(ended.secret))
      assertEquals(after.replaced, None)
      storage.transaction(_.sessions(() => users).revokeSessions("alice", Some(kept.credential))).unsafeRunSync()
      assertEquals(told.ended, Vector(of(ended), of(after.session)), "the revocation removed the one session that was neither kept nor gone")
      storage.transaction(_.install(imperativeAccountsOn = false, declared, users, None)).unsafeRunSync()
      storage.transaction(_.logout(users, kept.secret)).unsafeRunSync()
      assertEquals(told.ended, Vector(of(ended), of(after.session), of(kept)))
      assertEquals(storage.read(store => Vector(ended, after.session, kept).map(session => store.browser(users, session.secret))).unsafeRunSync(), Vector(None, None, None))
    }
  }
}

private[auth] final class MemoryStorageFixture(using IORuntime) extends StorageFixture {
  def monitored(monitor: MemoryMonitor): MemoryAccountStorage = new MemoryAccountStorage(Clock.systemUTC(), fingerprints => fingerprints, monitor)
  def withStorage(body: AccountStorage => Unit): Unit = body(new MemoryAccountStorage(Clock.systemUTC()))
  def withRules(rules: AccountRules)(body: (AccountStorage, (DeclaredDirectory, Vector[AccountUser]) => Unit) => Unit): Unit = {
    val storage = new MemoryAccountStorage(Clock.systemUTC(), fingerprints => fingerprints, MemoryMonitor.alone(), rules)
    body(storage, CheckedInstallation(storage.checked[PlaneSnapshot](_ => ())))
  }
  def withEffects(rules: AccountRules, effects: AccountEffects)(body: (AccountStorage, DeclaredInstallation[PlaneSnapshot]) => Unit): Unit = {
    val storage = new MemoryAccountStorage(Clock.systemUTC(), fingerprints => fingerprints, MemoryMonitor.alone(), rules, effects)
    body(storage, storage.checked[PlaneSnapshot](_ => ()))
  }
}

final class MemoryAccountStorageSuite extends AccountStorageContract(Repo.Dummy) {
  private def monitored(name: String)(body: (Counting, MemoryAccountStorage) => IORuntime ?=> Unit): Unit = name in {
    (fixture: MemoryStorageFixture, runtime: IORuntime) => withinCase {
      val monitor = new Counting
      body(monitor, fixture.monitored(monitor))(using runtime)
    }
  }

  /** A composition's lock that counts the units it ran and those whose work threw. */
  private final class Counting extends MemoryMonitor {
    val entered = new java.util.concurrent.atomic.AtomicInteger(0)
    val thrown = new java.util.concurrent.atomic.AtomicInteger(0)
    def unit[A](work: => A): A = synchronized {
      entered.incrementAndGet()
      try work catch { case failure: Throwable => thrown.incrementAndGet(); throw failure }
    }
    def held: Boolean = Thread.holdsLock(this)
  }

  monitored("a storage that a composition gives its lock runs each unit of work, and each read of a preference, as one unit of that lock; what the work throws passes through it") { (monitor, storage) =>
    storage.transaction(_.installDeclared(declared, users)).unsafeRunSync()
    assertEquals((monitor.entered.get, monitor.thrown.get), (1, 0))
    assertEquals(storage.read(_.directory(None, declared).map(_.id)).unsafeRunSync(), Vector("alice"))
    assertEquals((monitor.entered.get, monitor.thrown.get), (2, 0))
    storage.preference(IndexingService.Blabber, "alice")
    assertEquals((monitor.entered.get, monitor.thrown.get), (3, 0))
    val refused = new IllegalStateException("refused by the work")
    assertEquals(storage.transaction[Unit](_ => throw refused).attempt.unsafeRunSync(), Left(refused))
    assertEquals(storage.read[Unit](_ => throw refused).attempt.unsafeRunSync(), Left(refused))
    assertEquals((monitor.entered.get, monitor.thrown.get), (5, 2))
  }

  /** The configuration of an installation, as a service's own snapshot gives it. */
  private final case class Installing(users: Vector[AccountUser], declared: DeclaredDirectory) extends AccountSnapshot[Installing] {
    def imperative: Option[ImperativeSettings] = None
    def configured: boundary.ConfiguredTokens = fail("an installation reads no configured token")
    def unchangedIn(current: Installing): Boolean = current eq this
  }
  monitored("checked installs with the service's rule in one unit of the composition's lock: the rule runs once, with what is being installed, before the reconciliation; a rule that refuses leaves the directory as it was, and its failure passes through the lock") { (monitor, storage) =>
    val bob = AccountUser("bob", "human", "Bob", Some("bob"), users.head.passwordHash, true, AccountOrigin.Declarative)
    val refused = new IllegalStateException("refused by the service's rule")
    /** Alice's session, once she has one. */
    val signedIn = new java.util.concurrent.atomic.AtomicReference(Option.empty[AccountSession])
    /** What the rule saw: the configuration, whether it ran inside the lock, and whether Alice's session was live in the
      * rows as they were then, which the reconciliation of an installation without her ends. */
    val seen = new java.util.concurrent.atomic.AtomicReference(Vector.empty[(Vector[String], Boolean, Option[Boolean])])
    def install(installing: Installing, refuse: Boolean): Either[Throwable, Unit] = (storage.checked[Installing] { s =>
      seen.updateAndGet(_ :+ ((s.users.map(_.id), monitor.held, signedIn.get.map(session => storage.held.browser(users, session.secret).nonEmpty))))
      if (refuse) throw refused
    } match {
      case DeclaredInstallation.Own(install) => install(installing)
      case DeclaredInstallation.Reconciled => fail("the in-memory storage's checked installation is its own")
    }).attempt.unsafeRunSync()
    assertEquals(install(Installing(users, declared), refuse = false), Right(()))
    assertEquals((monitor.entered.get, monitor.thrown.get), (1, 0))
    val session = storage.transaction(_.loginReplacing(users, "alice", SyntheticPassword, verified, None).session).unsafeRunSync()
    signedIn.set(Some(session))
    val units = monitor.entered.get
    // An installation that would end Alice's session (she is no longer declared), refused by the rule.
    assertEquals(install(Installing(Vector(bob), DeclaredDirectory(Vector(bob), Set.empty)), refuse = true), Left(refused))
    assertEquals((monitor.entered.get, monitor.thrown.get), (units + 1, 1))
    assertEquals(storage.read(_.browser(users, session.secret)).unsafeRunSync(), Some(session.credential), "a refused installation ended a session")
    // The same installation with a rule that passes takes effect: the rule ran before the reconciliation ended the session.
    assertEquals(install(Installing(Vector(bob), DeclaredDirectory(Vector(bob), Set.empty)), refuse = false), Right(()))
    assertEquals(storage.read(_.browser(users, session.secret)).unsafeRunSync(), None)
    assertEquals(seen.get, Vector((Vector("alice"), true, None), (Vector("bob"), true, Some(true)), (Vector("bob"), true, Some(true))))
  }

  monitored("the account rows for a caller that holds the lock: what a unit of work that only reads answers, without a unit of the storage; a caller that does not hold it is refused") { (monitor, storage) =>
    val session = storage.transaction { store =>
      store.installDeclared(declared, users)
      store.loginReplacing(users, "alice", SyntheticPassword, verified, None).session
    }.unsafeRunSync()
    def all(view: AccountReads) = (view.browser(users, session.secret), view.bearer(users, session.secret), view.tokens("alice"),
      view.directory(None, declared).map(_.id), view.administrator(None, declared, "alice"), view.activeImperativeUsers())
    val expected = storage.read(all).unsafeRunSync()
    assertEquals(expected._1, Some(session.credential))
    val units = monitor.entered.get
    // Inside a unit of the composition that is none of the storage's: the rows as the units that ended left them.
    assertEquals(monitor.unit(all(storage.held)), expected)
    assertEquals(monitor.entered.get, units + 1, "the reads opened no unit of their own")
    val calls = List[(String, AccountReads => Any)]("browser" -> (_.browser(users, session.secret)), "bearer" -> (_.bearer(users, session.secret)),
      "tokens" -> (_.tokens("alice")), "directory" -> (_.directory(None, declared)), "administrator" -> (_.administrator(None, declared, "alice")),
      "activeImperativeUsers" -> (_.activeImperativeUsers()))
    calls.foreach { (name, call) =>
      val failure = intercept[IllegalStateException](call(storage.held))
      assert(failure.getMessage.contains("does not hold the storage's monitor"), name)
    }
    assertEquals(monitor.entered.get, units + 1)
  }
}
/** The installation of a declared directory by a storage's `checked` entry, with a rule that admits everything. */
object CheckedInstallation {
  def apply(installation: DeclaredInstallation[PlaneSnapshot])(using IORuntime): (DeclaredDirectory, Vector[AccountUser]) => Unit = (declared, users) => installation match {
    case DeclaredInstallation.Own(install) => install(PlaneSnapshot(users, declared, None, ConfiguredTokens.perCheck(Vector.empty, DigestReader.Bounded))).unsafeRunSync()
    case DeclaredInstallation.Reconciled => throw new AssertionError("no installation of the storage's own")
  }
}

/** The shared PostgreSQL tables through `SharedAccountStorage`, a connection of its own for each unit of work, so that
  * units run side by side as a service's pool lets them; the tables are emptied before and after each case. */
private[auth] final class PostgresStorageFixture(using IORuntime) extends StorageFixture {
  import org.scalatest.Assertions.fail

  def connect(): Connection = {
    val jdbc = sys.env.getOrElse("ACCOUNT_TEST_JDBC",
      fail("PostgreSQL required: run shared/service-auth/scripts/test-postgres.sh or nix/tests/shared-jvm.sh, which own the database and set ACCOUNT_TEST_JDBC"))
    val connection = DriverManager.getConnection(jdbc, "account_test", "synthetic-test-password")
    connection.setAutoCommit(false)
    connection
  }
  def committed[A](work: Connection => A): A = Using.resource(connect()) { c =>
    try {
      val result = work(c)
      c.commit()
      result
    } catch { case failure: Throwable => c.rollback(); throw failure }
  }
  private def empty(): Unit = committed { c =>
    Using.resource(c.createStatement())(_.execute("""TRUNCATE ponygirls_imperative_users,ponygirls_imperative_enrollments,
      ponygirls_account_users,ponygirls_account_sessions,ponygirls_account_tokens,ponygirls_indexing_preferences,
      ponygirls_account_identities"""))
    ()
  }
  def withStorage(body: AccountStorage => Unit): Unit = {
    committed { c => AccountSql.initialize(c); ImperativeAccountSql.initialize(c); IndexingPreferenceSql.initialize(c) }
    empty()
    val transactions = new ConnectionTransactions {
      def afterCommit(failure: Throwable): Boolean = false
      def transaction[A](work: Connection => A): IO[A] = IO.blocking(committed(work))
    }
    try body(new SharedAccountStorage(transactions, (_, fingerprints) => fingerprints)) finally empty()
  }
  def withRules(rules: AccountRules)(body: (AccountStorage, (DeclaredDirectory, Vector[AccountUser]) => Unit) => Unit): Unit = {
    committed { c => AccountSql.initialize(c); ImperativeAccountSql.initialize(c); IndexingPreferenceSql.initialize(c) }
    empty()
    val transactions = new ConnectionTransactions {
      def afterCommit(failure: Throwable): Boolean = false
      def transaction[A](work: Connection => A): IO[A] = IO.blocking(committed(work))
    }
    val storage = new SharedAccountStorage(transactions, (_, fingerprints) => fingerprints, rules)
    try body(storage, CheckedInstallation(storage.checked[PlaneSnapshot]((_, _) => ()))) finally empty()
  }
  def withEffects(rules: AccountRules, effects: AccountEffects)(body: (AccountStorage, DeclaredInstallation[PlaneSnapshot]) => Unit): Unit = {
    committed { c => AccountSql.initialize(c); ImperativeAccountSql.initialize(c); IndexingPreferenceSql.initialize(c) }
    empty()
    val transactions = new ConnectionTransactions {
      def afterCommit(failure: Throwable): Boolean = false
      def transaction[A](work: Connection => A): IO[A] = IO.blocking(committed(work))
    }
    val storage = new SharedAccountStorage(transactions, (_, fingerprints) => fingerprints, rules, _ => effects)
    try body(storage, storage.checked[PlaneSnapshot]((_, _) => ())) finally empty()
  }
}

final class PostgresAccountStorageSuite extends AccountStorageContract(Repo.Prod) {
  private def postgresCase(name: String)(body: PostgresStorageFixture => IORuntime ?=> Unit): Unit = name in {
    (fixture: PostgresStorageFixture, runtime: IORuntime) => withinCase(body(fixture)(using runtime))
  }

  postgresCase("the reads on a connection are those of a unit of work that only reads, in the transaction of the connection's owner: they read what it wrote before it commits, and another connection reads none of it") { fixture =>
    import fixture.{committed, connect}
    fixture.withStorage {
      case shared: SharedAccountStorage =>
        def all(view: AccountReads, secret: String) = (view.browser(users, secret), view.bearer(users, secret), view.tokens("alice"),
          view.directory(None, declared).map(_.id), view.administrator(None, declared, "alice"), view.activeImperativeUsers())
        Using.resource(connect()) { owner =>
          // The owner's transaction installs and signs in, and does not commit.
          ImperativeAccountSql.installDeclared(owner, declared)(AccountSql.reconcile(owner, users))
          val session = AccountSql.loginReplacing(owner, users, "alice", SyntheticPassword, verified, None).session
          assertEquals(all(shared.reads(owner), session.secret), (Some(session.credential), None, Vector.empty, Vector("alice"), false, 0))
          assertEquals(committed(other => shared.reads(other).browser(users, session.secret)), None)
          assertEquals(shared.read(_.browser(users, session.secret)).unsafeRunSync(), None)
          // Nothing was committed, rolled back or closed by the reads: the owner still decides.
          assert(!owner.isClosed && !owner.getAutoCommit)
          owner.commit()
          // Committed, it is what a unit of work that only reads answers, call by call.
          assertEquals(committed(other => all(shared.reads(other), session.secret)), shared.read(all(_, session.secret)).unsafeRunSync())
          assertEquals(shared.read(_.browser(users, session.secret)).unsafeRunSync(), Some(session.credential))
        }
      case other => fail(s"the PostgreSQL suite's storage is SharedAccountStorage, not ${other.getClass.getName}")
    }
  }

  postgresCase("the store on a connection is the view of a unit of work in the transaction of the connection's owner: what it writes is read on that connection before the commit and by no other, is gone when the owner rolls back and kept when the owner commits") { fixture =>
    import fixture.connect
    fixture.withStorage { shared =>
      def store(c: Connection): AccountStore = SharedAccountStorage.store(c, fingerprints => fingerprints, AccountRules.standard, AccountEffects.none)
      Using.resource(connect()) { owner =>
        // The owner's transaction installs and signs in through the store, and does not commit.
        store(owner).installDeclared(declared, users)
        val undone = store(owner).loginReplacing(users, "alice", SyntheticPassword, verified, None).session
        assertEquals((store(owner).reconciled(users), store(owner).browser(users, undone.secret)), (true, Some(undone.credential)))
        assertEquals(shared.read(reads => (reads.reconciled(users), reads.browser(users, undone.secret))).unsafeRunSync(), (false, None))
        // Nothing was committed, rolled back or closed by the store: the owner decides, and here undoes it.
        assert(!owner.isClosed && !owner.getAutoCommit)
        owner.rollback()
        assertEquals((store(owner).reconciled(users), store(owner).browser(users, undone.secret)), (false, None))
        store(owner).reconcile(users)
        val kept = store(owner).loginReplacing(users, "alice", SyntheticPassword, verified, None).session
        owner.commit()
        assertEquals(shared.read(reads => (reads.reconciled(users), reads.browser(users, kept.secret), reads.browser(users, undone.secret))).unsafeRunSync(), (true, Some(kept.credential), None))
      }
    }
  }
}
