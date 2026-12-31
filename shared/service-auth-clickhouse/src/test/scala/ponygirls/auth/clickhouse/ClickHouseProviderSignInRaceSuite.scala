package ponygirls.auth.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import io.circe.Json
import java.net.URI
import java.nio.file.Files
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.concurrent.CountDownLatch
import ponygirls.auth.*
import ponygirls.auth.sso.*
import ponygirls.clickhouse.{ClickHouseEngine, Engines, TestDatabase}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** ClickHouse only: a provider sign-in beside another unit that decides on the same rows, where PostgreSQL makes one
  * of them wait (`ProviderSignInRaceSuite`). Two engines over one database are two processes; of two units that read
  * the same state one commits and the other fails `conflict-with-writer` with nothing of it left, and made again it
  * answers what it answers after the other. A unit is held, after its opening read, by a latch inside its work. */
final class ClickHouseProviderSignInRaceSuite extends munit.FunSuite {
  import AccountOutcome.{Completed, Rejected}
  import Synthetic.state

  private val At = Instant.parse("2026-01-01T00:00:00Z")
  private val clock = Clock.fixed(At, ZoneOffset.UTC)
  private val SignupPassword = "synthetic imperative password"
  private val TotpSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  /** The hash of the sign-up's password, made before any case opens a unit of work (Q266). */
  private lazy val hashed: Derived = DerivedBefore.imperative(FastPasswordHasher, Vector(SignupPassword), Vector.empty)
  private val root = Synthetic.user("root")
  private val declared = DeclaredDirectory(Vector(root), Set("root"))
  private val acme = ProviderName.parse("acme").get
  private val kind = ProviderKindName.parse("oidc").get
  private val memberOf = AttributeName.parse("memberOf").get
  private val fingerprint = ProviderFingerprint.of(kind, Json.obj(), Vector.empty)
  private def rule(name: String, group: String, outcome: RuleOutcome): AdmissionRule =
    AdmissionRule(RuleName.parse(name).get, acme, RuleSubject.Asserting(Vector(Requirement(memberOf, Set(group)))), outcome)
  private val keyDirectory = Files.createTempDirectory("clickhouse-provider-sign-in-race-")
  private lazy val settings: ImperativeSettings = {
    val key = keyDirectory.resolve("totp-key")
    Files.writeString(key, Secrets.generate())
    ImperativeSettings("race", true, false, false, 100, Duration.ofHours(24), "Race", Set.empty, TotpVault.load(key, "race"),
      Some(ExternalSignIn(URI.create("https://tool.example.org"), Vector(ConfiguredProvider(acme, kind, true, "Acme", fingerprint, None)),
        Vector(rule("staff", "staff", RuleOutcome.Admit), rule("guests", "guests", RuleOutcome.Review)), RuleOutcome.Deny, Duration.ofDays(7), PasswordForm.Shown, Map.empty)))
  }
  override def beforeAll(): Unit = {
    super.beforeAll()
    Synthetic.verified
    hashed
    ()
  }
  override def afterAll(): Unit = {
    Files.list(keyDirectory).forEach(Files.delete(_))
    Files.delete(keyDirectory)
  }

  /** Two engines over one database: two processes. */
  private def processes[A](body: (TestDatabase, ClickHouseAccountStorage, ClickHouseAccountStorage) => A): A =
    TestStores.database(db => TestStores.engine(db, Engines.Units)(first => TestStores.engine(db, Engines.Units)(second =>
      body(db, TestStores.storage(first, clock), TestStores.storage(second, clock)))))
  /** Where a unit stops after its opening read, holding its snapshot, until the test lets its work go on. */
  private final class Held {
    val opened = new CountDownLatch(1)
    val go = new CountDownLatch(1)
    def pass(): Unit = {
      opened.countDown()
      Engines.await(go)
    }
  }
  private def unheld: Held = {
    val gate = new Held
    gate.go.countDown()
    gate
  }
  /** `first` opens and waits; `second` runs to its end; then `first` goes on: its outcome, and what `second` returned. */
  private def overtaken[A, B](first: Held => IO[A], second: IO[B]): (Either[Throwable, A], B) = {
    val gate = new Held
    val pending = first(gate).attempt.start.unsafeRunSync()
    Engines.await(gate.opened)
    val done = second.unsafeRunSync()
    gate.go.countDown()
    (pending.joinWithNever.unsafeRunSync(), done)
  }
  private def conflict(outcome: Either[Throwable, Any]): Unit =
    assertEquals(outcome.left.map(StorageFailure.classOf), Left(Some(StorageFailureClass.ConflictWithWriter)), "the unit that commits second fails conflict-with-writer")
  private def kinds(db: TestDatabase, kind: String): Vector[String] = state(db).collect { case (`kind`, key, _) => key }

  private def core(store: AccountStore, derived: Derived): ImperativeAccounts = core(store, derived, settings)
  private def core(store: AccountStore, derived: Derived, configured: ImperativeSettings): ImperativeAccounts =
    store.imperative(Some(configured), declared, () => store.directory(Some(configured), declared), derived, clock, new LifecycleRecord)
  /** The configuration that assigns these identities to the declared administrator: a unit of the reconciliation
    * reads it, while the other unit of a case read the one before, which assigns none. */
  private def assigning(identities: ExternalIdentity*): ImperativeSettings =
    settings.copy(sso = settings.sso.map(_.copy(declared = identities.map(_.key -> "root").toMap)))
  /** One unit of the whole reconciliation: whether more is left, and what it changed. */
  private def reconciling(storage: ClickHouseAccountStorage, configured: ImperativeSettings)(gate: Held): IO[(Boolean, Vector[Reconciled])] = storage.transaction { store =>
    gate.pass()
    val reconciler = core(store, Derived.none, configured)
    (reconciler.reconcileIdentities(), reconciler.reconciled)
  }
  private def superseded(account: String, action: ReconciledAction): Reconciled = Reconciled(account, action, Some(acme), Some("root"))
  private def person(login: String, group: String): ExternalIdentity = ExternalIdentity(IdentityKey(acme, "tenant-race", s"subject-$login"),
    IdentityDisplay(Some(login), None, None), Asserted(Map(memberOf -> Set(group))))
  private def signIn(storage: ClickHouseAccountStorage, identity: ExternalIdentity)(gate: Held): IO[ProviderSignIn] = storage.transaction { store =>
    gate.pass()
    core(store, Derived.none).providerSignIn(identity, fingerprint, None, applications = true) match {
      case Completed(result) => result
      case other => fail(s"expected an answer of the sign-in, got $other")
    }
  }
  private def signup(storage: ClickHouseAccountStorage, name: String)(gate: Held): IO[AccountOutcome[SignupResult]] = storage.transaction { store =>
    gate.pass()
    core(store, hashed).signup(name, s"$name@example.test", NewCredentials(SignupPassword, TotpSecret, Totp.code(Totp.decodeSecret(TotpSecret).get, Totp.stepAt(At)), false), None)
  }
  private def administered(storage: ClickHouseAccountStorage, act: ImperativeAccounts => AccountOutcome[Unit])(gate: Held): IO[AccountOutcome[Unit]] = storage.transaction { store =>
    gate.pass()
    act(core(store, Derived.none))
  }
  /** The declared administrator installed and signed in: its session. */
  private def prepared(storage: ClickHouseAccountStorage): AccountCredential = {
    storage.transaction(_.installDeclared(declared, declared.users)).unsafeRunSync()
    storage.transaction(store => store.loginReplacing(store.directory(Some(settings), declared), "root", Synthetic.Secret, Synthetic.verified, None).session.credential).unsafeRunSync()
  }
  private def account(result: ProviderSignIn): (String, Boolean) = result match {
    case ProviderSignIn.Established(signedIn, created) => signedIn.user.id -> created
    case other => fail(s"expected a session, got $other")
  }
  private def sessionsOf(db: TestDatabase, owner: String): Int =
    kinds(db, AccountKinds.SessionOwner).count(_.startsWith(UnitRows.ownerKey(owner) + "/"))

  test("two processes make the first sign-in of one identity on the same state: one commits, the other fails conflict-with-writer; made again it finds the account, and one account and one identity row exist") {
    processes { (db, one, other) =>
      prepared(one)
      val ursula = person("ursula", "staff")
      val (lost, won) = overtaken(signIn(one, ursula), signIn(other, ursula)(unheld))
      conflict(lost)
      assertEquals(account(won), ("ursula", true))
      assertEquals(account(signIn(one, ursula)(unheld).unsafeRunSync()), ("ursula", false))
      assertEquals((kinds(db, AccountKinds.ImperativeUser), kinds(db, AccountKinds.Identity), sessionsOf(db, "ursula")), (Vector("ursula"), Vector(ursula.key.digest), 2))
    }
  }

  test("a first sign-in and a sign-up of the name it derives read the same state: the one that commits second fails conflict-with-writer; made again the sign-in takes the next candidate, and the sign-up is told the name is taken") {
    processes { (db, one, other) =>
      prepared(one)
      val (lostSignIn, signedUp) = overtaken(signIn(one, person("ursula", "staff")), signup(other, "ursula")(unheld))
      conflict(lostSignIn)
      assert(signedUp.isInstanceOf[Completed[?]], signedUp)
      assertEquals(account(signIn(one, person("ursula", "staff"))(unheld).unsafeRunSync()), ("ursula-2", true))
      val (lostSignup, made) = overtaken(signup(one, "vera"), signIn(other, person("vera", "staff"))(unheld))
      conflict(lostSignup)
      assertEquals(account(made), ("vera", true))
      assertEquals(signup(one, "vera")(unheld).unsafeRunSync(), Rejected(AccountRejection.UsernameUnavailable, None))
      assertEquals(kinds(db, AccountKinds.ImperativeUser), Vector("ursula", "ursula-2", "vera"))
    }
  }

  /** An administrator's act on the account of an identity, and what the identity's sign-in answers before and after it. */
  private final case class Beside(what: String, group: String, act: (ImperativeAccounts, AccountCredential) => AccountOutcome[Unit], after: ProviderSignIn => Unit)
  private val besides = Vector(
    Beside("approves its application", "guests", (core, admin) => core.approve(admin, "gina"),
      result => assertEquals(account(result), ("gina", false))),
    Beside("rejects its application", "guests", (core, admin) => core.reject(admin, "gina"),
      result => assertEquals(result, ProviderSignIn.Waiting("gina", created = true, byRule = true))),
    Beside("disables its account", "staff", (core, admin) => core.setEnabled(admin, "gina", false),
      result => assertEquals(result, ProviderSignIn.Refused(SignInRefusal.Disabled, Some("gina")))))
  besides.foreach { beside =>
    val gina = person("gina", beside.group)
    test(s"a sign-in reads the state, then in another process an administrator ${beside.what} and commits first: the sign-in fails conflict-with-writer, and made again it answers as after the administrator") {
      processes { (_, one, other) =>
        val admin = prepared(one)
        signIn(one, gina)(unheld).unsafeRunSync()
        val (lost, acted) = overtaken(signIn(one, gina), administered(other, beside.act(_, admin))(unheld))
        conflict(lost)
        assertEquals(acted, Completed(()))
        beside.after(signIn(one, gina)(unheld).unsafeRunSync())
      }
    }
    test(s"an administrator ${beside.what}, reading the state first; then the identity signs in in another process and commits first: the administrator's unit fails conflict-with-writer, and made again it takes effect on what the sign-in left") {
      processes { (db, one, other) =>
        val admin = prepared(one)
        signIn(one, gina)(unheld).unsafeRunSync()
        val (lost, signedIn) = overtaken(administered(other, beside.act(_, admin)), signIn(one, gina)(unheld))
        conflict(lost)
        if (beside.group == "staff") assertEquals(account(signedIn), ("gina", false)) else assertEquals(signedIn, ProviderSignIn.Waiting("gina", created = false, byRule = true))
        assertEquals(administered(other, beside.act(_, admin))(unheld).unsafeRunSync(), Completed(()))
        // Made after the sign-in, the act leaves what it leaves after it: a disabled account has no session, a
        // rejected application neither a row nor an identity row.
        beside.after(signIn(one, gina)(unheld).unsafeRunSync())
        if (beside.group == "staff") assertEquals(sessionsOf(db, "gina"), 0)
      }
    }
  }

  test("a reconciliation and a sign-in of the account it supersedes read the same state: whichever commits second fails conflict-with-writer; made again, the reconciliation ends the session that the sign-in made, and the sign-in is refused; no session of the account is left") {
    processes { (db, one, other) =>
      prepared(one)
      val (nora, olga) = (person("nora", "staff"), person("olga", "staff"))
      Vector(nora, olga).foreach(identity => signIn(one, identity)(unheld).unsafeRunSync())
      val (lostReconciliation, signedIn) = overtaken(reconciling(one, assigning(nora)), signIn(other, nora)(unheld))
      conflict(lostReconciliation)
      assertEquals((account(signedIn), sessionsOf(db, "nora")), (("nora", false), 2))
      assertEquals(reconciling(one, assigning(nora))(unheld).unsafeRunSync(), (false, Vector(superseded("nora", ReconciledAction.Disabled))))
      val (lostSignIn, reconciled) = overtaken(signIn(one, olga), reconciling(other, assigning(nora, olga))(unheld))
      conflict(lostSignIn)
      assertEquals(reconciled, (false, Vector(superseded("olga", ReconciledAction.Disabled))))
      assertEquals(signIn(one, olga)(unheld).unsafeRunSync(), ProviderSignIn.Refused(SignInRefusal.Disabled, Some("olga")))
      assertEquals(Vector("nora", "olga").map(sessionsOf(db, _)), Vector(0, 0))
    }
  }

  test("a reconciliation and a token issue of the account it supersedes read the same state: whichever commits second fails conflict-with-writer; made again, the reconciliation revokes the token that was issued, and the issue finds no session; no token of the account authenticates") {
    processes { (db, one, other) =>
      prepared(one)
      val (pola, rosa) = (person("pola", "staff"), person("rosa", "staff"))
      def session(identity: ExternalIdentity): AccountCredential = signIn(one, identity)(unheld).unsafeRunSync() match {
        case ProviderSignIn.Established(signedIn, true) => signedIn.session.credential
        case other => fail(s"expected an account made and signed in, got $other")
      }
      val (polaSession, rosaSession) = (session(pola), session(rosa))
      def issue(storage: ClickHouseAccountStorage, credential: AccountCredential)(gate: Held): IO[Either[String, String]] = storage.transaction { store =>
        gate.pass()
        try Right(store.issue(store.directory(Some(settings), declared), credential, "Race client").secret) catch { case AccountFailure(code) => Left(code) }
      }
      val (lostReconciliation, issued) = overtaken(reconciling(one, assigning(pola)), issue(other, polaSession)(unheld))
      conflict(lostReconciliation)
      assertEquals(reconciling(one, assigning(pola))(unheld).unsafeRunSync(), (false, Vector(superseded("pola", ReconciledAction.Disabled))))
      val (lostIssue, reconciled) = overtaken(issue(one, rosaSession), reconciling(other, assigning(pola, rosa))(unheld))
      conflict(lostIssue)
      assertEquals((reconciled, issue(one, rosaSession)(unheld).unsafeRunSync()), ((false, Vector(superseded("rosa", ReconciledAction.Disabled))), Left("unauthorized")))
      val authenticating = one.transaction(store => issued.toOption.flatMap(store.bearer(store.directory(Some(settings), declared), _))).unsafeRunSync()
      assertEquals((issued.isRight, authenticating, Vector("pola", "rosa").map(sessionsOf(db, _))), (true, None, Vector(0, 0)))
      assertEquals(kinds(db, AccountKinds.TokenOwner).map(_.takeWhile(_ != '/')), Vector(UnitRows.ownerKey("pola")))
    }
  }

  test("two reconciliations read the same state: one commits, the other fails conflict-with-writer and, made again, finds the store at rest") {
    processes { (db, one, other) =>
      prepared(one)
      val (sara, tess) = (person("sara", "staff"), person("tess", "guests"))
      Vector(sara, tess).foreach(identity => signIn(one, identity)(unheld).unsafeRunSync())
      val configured = assigning(sara, tess)
      val (lost, won) = overtaken(reconciling(one, configured), reconciling(other, configured)(unheld))
      conflict(lost)
      assertEquals(won, (false, Vector(superseded("sara", ReconciledAction.Disabled), superseded("tess", ReconciledAction.Deleted))))
      val before = state(db)
      assertEquals((reconciling(one, configured)(unheld).unsafeRunSync(), state(db)), ((false, Vector.empty[Reconciled]), before))
      assertEquals((kinds(db, AccountKinds.ImperativeUser), kinds(db, AccountKinds.Identity), sessionsOf(db, "sara")), (Vector("sara"), Vector(sara.key.digest), 0))
    }
  }
}
