package ponygirls.auth.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import java.nio.file.Files
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.concurrent.CountDownLatch
import ponygirls.auth.*
import ponygirls.auth.sso.{IdentityKey, ProviderName, RuleOutcome, StoredIdentity}
import ponygirls.clickhouse.{ClickHouseEngine, Columns, Engines, KeyRange, Row, TestDatabase, WriteView}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** ClickHouse only: what this store does where PostgreSQL makes one transaction wait for a lock another holds
  * (`AccountRaceSuite`). Here nothing waits between processes: two engines over one database are two writers that share
  * nothing but the table, as two processes of a service are, and of two units that read the same state one commits and
  * the other fails `conflict-with-writer` with nothing of it left. Each case says which unit reads and which commits
  * first; a unit is held, after its opening read, by a latch inside its work. One case starts a sign-in and a
  * reconciliation together, twenty times, and holds over every state the log went through that no user without standing
  * had a session. */
final class ClickHouseAccountRaceSuite extends munit.FunSuite {
  import AccountOutcome.{Completed, Rejected}
  import Synthetic.{head, state}

  private val At = Instant.parse("2026-01-01T00:00:00Z")
  private val clock = Clock.fixed(At, ZoneOffset.UTC)
  private val ImperativePassword = "synthetic imperative password"
  private val RecoveredPassword = "synthetic recovered password"
  /** The hash a reconciliation of these cases changes a declared user's password to. */
  private lazy val ChangedHash: String = FastPasswordHasher.hash("synthetic changed password".toCharArray)
  /** What the imperative core asks for in these cases, made by the test hasher before any case opens a unit of work
    * (owner decision Q266: nothing is derived while a unit is open, and these cases hold their units open). As in a
    * service, an operation has the derivations made for it. `hashed`: the hashes of the two new passwords, which a
    * sign-up and a recovery store. `checked`: the checks a sign-in may ask for, of its password against the hash its
    * account's row holds in the state the unit reads (the one the sign-up stored, the one the recovery stored). The
    * core finds each by its material; a unit that asks for another ends `DerivationRequired`. For an account that is
    * disabled the core discards the result, and a check of the password that was made stands for the one against the
    * dummy hash (`Derived.discarded`). */
  private lazy val hashed: Derived = DerivedBefore.imperative(FastPasswordHasher, Vector(ImperativePassword, RecoveredPassword), Vector.empty)
  private lazy val checked: Derived = DerivedBefore.imperative(FastPasswordHasher, Vector.empty,
    Vector(hashed.hashed(ImperativePassword), hashed.hashed(RecoveredPassword)).map(ImperativePassword -> _))
  /** Before the first unit of a case: the check of the declared users' password (`Synthetic.verified`, and the hash it
    * is made against) and everything above. Forced first inside a unit, each would be derived there. */
  override def beforeAll(): Unit = {
    super.beforeAll()
    Synthetic.verified
    ChangedHash
    hashed
    checked
    ()
  }
  private val TotpSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private val keyDirectory = Files.createTempDirectory("clickhouse-account-race-")
  private lazy val settings: ImperativeSettings = {
    val key = keyDirectory.resolve("totp-key")
    Files.writeString(key, Secrets.generate())
    ImperativeSettings("race", true, false, true, 100, Duration.ofHours(24), "Race", Set.empty, TotpVault.load(key, "race"))
  }
  override def afterAll(): Unit = {
    Files.list(keyDirectory).forEach(Files.delete(_))
    Files.delete(keyDirectory)
  }
  private def code(at: Instant): String = Totp.code(Totp.decodeSecret(TotpSecret).get, Totp.stepAt(at))

  /** Two engines over one database: two processes. */
  private def processes[A](body: (TestDatabase, ClickHouseEngine, ClickHouseEngine) => A): A =
    TestStores.database(db => TestStores.engine(db, Engines.Units)(first => TestStores.engine(db, Engines.Units)(second => body(db, first, second))))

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
  /** Both open on the same state; then both go on. */
  private def together[A, B](first: Held => IO[A], second: Held => IO[B]): (Either[Throwable, A], Either[Throwable, B]) = {
    val (one, other) = (new Held, new Held)
    val (left, right) = (first(one).attempt.start.unsafeRunSync(), second(other).attempt.start.unsafeRunSync())
    Engines.await(one.opened)
    Engines.await(other.opened)
    one.go.countDown()
    other.go.countDown()
    (left.joinWithNever.unsafeRunSync(), right.joinWithNever.unsafeRunSync())
  }
  private def conflict(outcome: Either[Throwable, Any]): Unit =
    assertEquals(outcome.left.map(StorageFailure.classOf), Left(Some(StorageFailureClass.ConflictWithWriter)), "the unit that commits second fails conflict-with-writer")
  private def kinds(db: TestDatabase, kind: String): Vector[String] = state(db).collect { case (`kind`, key, _) => key }

  /** The imperative core in a unit of work, with the derivations made before it for its operation. */
  private def core(store: AccountStore, declared: DeclaredDirectory, derived: Derived, at: Clock): ImperativeAccounts =
    store.imperative(Some(settings), declared, () => store.directory(Some(settings), declared), derived, at, new LifecycleRecord)
  private def signup(storage: ClickHouseAccountStorage, declared: DeclaredDirectory, name: String)(gate: Held): IO[AccountOutcome[SignupResult]] =
    storage.transaction { store =>
      gate.pass()
      core(store, declared, hashed, clock).signup(name, s"$name@example.test", NewCredentials(ImperativePassword, TotpSecret, code(At), false), None)
    }
  private def signedIn[A](outcome: AccountOutcome[A]): SignedIn = outcome match {
    case Completed(SignupResult.Active(result)) => result
    case Completed(result: SignedIn) => result
    case other => fail(s"expected a session, got $other")
  }

  test("two processes sign one name up on the same state: one unit commits, the other fails conflict-with-writer and nothing of it exists; made again it is told the name is taken") {
    processes { (db, first, second) =>
      val (one, other) = (TestStores.storage(first, clock), TestStores.storage(second, clock))
      one.transaction(_.installDeclared(Synthetic.declared, Synthetic.users)).unsafeRunSync()
      val before = head(db)
      val (left, right) = together(signup(one, Synthetic.declared, "ivy"), signup(other, Synthetic.declared, "ivy"))
      val (won, lost, loser) = (left, right) match {
        case (Right(outcome), failure @ Left(_)) => (outcome, failure, other)
        case (failure @ Left(_), Right(outcome)) => (outcome, failure, one)
        case both => fail(s"one unit commits and one fails: $both")
      }
      conflict(lost)
      val session = signedIn(won).session
      assertEquals((head(db), kinds(db, AccountKinds.ImperativeUser), kinds(db, AccountKinds.Session)), (before + 1, Vector("ivy"), Vector(session.credential.digest)))
      Vector(one, other).foreach { storage =>
        assertEquals(storage.read(store => store.browser(store.directory(Some(settings), Synthetic.declared), session.secret)).unsafeRunSync().map(_.userId), Some("ivy"))
      }
      assertEquals(signup(loser, Synthetic.declared, "ivy")(unheld).unsafeRunSync(), Rejected(AccountRejection.UsernameUnavailable, None))
      assertEquals((head(db), kinds(db, AccountKinds.Session)), (before + 1, Vector(session.credential.digest)), "the refused sign-up wrote nothing")
    }
  }

  test("in one process units that may write run one after another: of eight sign-ups of one name at once one creates it and seven are told it is taken; none fails by the store") {
    TestStores.engine { (db, engine) =>
      val storage = TestStores.storage(engine, clock)
      storage.transaction(_.installDeclared(Synthetic.declared, Synthetic.users)).unsafeRunSync()
      val outcomes = (1 to 8).toList.parTraverse(_ => signup(storage, Synthetic.declared, "ivy")(unheld)).unsafeRunSync()
      val created = outcomes.collect { case Completed(SignupResult.Active(result)) => result.session.credential.digest }
      assertEquals((created.size, outcomes.count(_ == Rejected(AccountRejection.UsernameUnavailable, None))), (1, 7))
      assertEquals((kinds(db, AccountKinds.ImperativeUser), kinds(db, AccountKinds.Session)), (Vector("ivy"), created.toVector))
    }
  }

  /** The row stores of one unit. */
  private final case class Stores(accounts: AccountRepository, imperative: ImperativeUserRepository)
  /** What the unit that lost gets when it is made again alone, on the state the winner left. */
  private enum Again {
    /** A fault of the store: a second row under a stored key. */
    case Fault
    case Refused(code: String)
    /** It takes effect, as it would after the winner in one process. */
    case TakesEffect
  }
  private final case class Unique(what: String, first: Stores => Unit, second: Stores => Unit, again: Again)
  private val uniques: Vector[Unique] = {
    val (digest, other) = (Secrets.digest("synthetic row"), Secrets.digest("synthetic other row"))
    val token = StoredToken("issued-synthetic", "alice", digest, "Synthetic client", At, false, AccountScopes.Api, false)
    val session = StoredSession("session-synthetic", "alice", digest, Secrets.digest("synthetic password identity"), None)
    val enrollment = StoredEnrollment("enrollment-synthetic", digest, "ivy", EnrollmentKind.Invite, "root", At, At.plusSeconds(3600))
    val user = StoredImperativeUser("ivy", AccountStatus.Active, "ivy@example.test", FastPasswordHasher.hash(ImperativePassword.toCharArray),
      SealedTotp("key", new Array[Byte](12), new Array[Byte](36)), 0L, false, false, FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear, At,
      CreatedVia.Signup, None, None, None, At, At)
    val identity = StoredIdentity(IdentityKey(ProviderName.parse("acme").get, "tenant-synthetic", "subject-synthetic"), Some("ivy"), None, None, None, RuleOutcome.Admit,
      None, At, At)
    Vector(
      Unique("a token under one digest", _.accounts.insertToken(token), _.accounts.insertToken(token.copy(id = "issued-other", owner = "bob")), Again.Fault),
      Unique("a token under one id", _.accounts.insertToken(token), _.accounts.insertToken(token.copy(digest = other, owner = "bob")), Again.Fault),
      Unique("a session under one digest", _.accounts.insertSession(session), _.accounts.insertSession(session.copy(id = "session-other", owner = "bob")), Again.Fault),
      Unique("a session under one id", _.accounts.insertSession(session), _.accounts.insertSession(session.copy(digest = other, owner = "bob")), Again.Fault),
      Unique("an enrollment under one digest", _.imperative.putEnrollment(enrollment),
        _.imperative.putEnrollment(enrollment.copy(id = "enrollment-other", username = "joe")), Again.Fault),
      Unique("an enrollment under one id", _.imperative.putEnrollment(enrollment), _.imperative.putEnrollment(enrollment.copy(digest = other, username = "joe")), Again.Fault),
      Unique("an enrollment of one name", _.imperative.putEnrollment(enrollment),
        _.imperative.putEnrollment(enrollment.copy(id = "enrollment-other", digest = other, kind = EnrollmentKind.Reset)), Again.TakesEffect),
      Unique("a user under one name", _.imperative.insertUser(user), _.imperative.insertUser(user.copy(email = "other@example.test")), Again.Refused("username-unavailable")),
      Unique("an identity under one key", _.imperative.putIdentity(identity), _.imperative.putIdentity(identity.copy(account = Some("joe"), outcome = RuleOutcome.Review)),
        Again.TakesEffect))
  }
  private def write(engine: ClickHouseEngine, change: Stores => Unit)(gate: Held): IO[Unit] = engine.write { view =>
    gate.pass()
    val rows = new UnitRows(view, Some(view))
    change(Stores(new AccountRows(rows), new ImperativeRows(rows)))
    rows.verify()
  }

  uniques.foreach { unique =>
    test(s"two processes write ${unique.what} on the same state: one unit commits and the state is what it alone leaves; the other fails conflict-with-writer") {
      processes { (db, first, second) =>
        val (left, right) = together(write(first, unique.first), write(second, unique.second))
        val (winner, lost, loser, losing) = (left, right) match {
          case (Right(()), failure @ Left(_)) => (unique.first, failure, second, unique.second)
          case (failure @ Left(_), Right(())) => (unique.second, failure, first, unique.first)
          case both => fail(s"one unit commits and one fails: $both")
        }
        conflict(lost)
        assertEquals(head(db), 1L)
        TestStores.engine { (alone, single) =>
          write(single, winner)(unheld).unsafeRunSync()
          assertEquals(state(db), state(alone), "something of the unit that lost exists")
          val again = write(loser, losing)(unheld).attempt.unsafeRunSync()
          unique.again match {
            case Again.Fault =>
              assert(again.left.exists(failure => !failure.isInstanceOf[AccountFailure] && StorageFailure.classOf(failure).isEmpty), s"made again: $again")
            case Again.Refused(code) => assertEquals(again.left.map { case AccountFailure(refused) => refused; case failure => failure.toString }, Left(code))
            case Again.TakesEffect =>
              assertEquals(again, Right(()))
              write(single, losing)(unheld).unsafeRunSync()
          }
          assertEquals(state(db), state(alone), "made again, the unit that lost leaves what it leaves after the winner in one process")
        }
      }
    }
  }

  test("two installations of the declared directory on the same state: one takes effect, the other fails conflict-with-writer and, made again, reconciles the owners the first added") {
    processes { (db, first, second) =>
      val (one, other) = (TestStores.storage(first, clock), TestStores.storage(second, clock))
      val alice = Synthetic.user("alice")
      val (withCarol, withBob) = (Vector(alice, Synthetic.user("carol")), Vector(alice, Synthetic.user("bob")))
      one.transaction(_.installDeclared(DeclaredDirectory(Vector(alice), Set.empty), Vector(alice))).unsafeRunSync()
      // The first installation adds carol, who signs in and issues a token, before the second, which read the state
      // without her, goes on.
      val (lost, issued) = overtaken(
        gate => other.transaction { store => gate.pass(); store.installDeclared(DeclaredDirectory(withBob, Set.empty), withBob) },
        one.transaction(_.installDeclared(DeclaredDirectory(withCarol, Set.empty), withCarol)) *>
          one.transaction(_.loginReplacing(withCarol, "carol", Synthetic.Secret, Synthetic.verified, None).session).flatMap(session =>
            one.transaction(store => (session, store.issue(withCarol, session.credential, "Carol client")))))
      conflict(lost)
      val (session, token) = issued
      assertEquals(one.read(store => (store.browser(withCarol, session.secret).map(_.userId), store.bearer(withCarol, token.secret).map(_.userId))).unsafeRunSync(),
        (Some("carol"), Some("carol")), "the installation that lost changed something")
      other.transaction(_.installDeclared(DeclaredDirectory(withBob, Set.empty), withBob)).unsafeRunSync()
      val fingerprints = first.read(view => new AccountRows(new UnitRows(view, None)).allUsers.map(row => row.id -> row.enabled).sortBy(_._1)).unsafeRunSync()
      assertEquals(fingerprints, Vector("alice" -> true, "bob" -> true, "carol" -> false))
      assertEquals((kinds(db, AccountKinds.Session), other.read(_.tokens("carol")).unsafeRunSync().map(_.revoked)), (Vector.empty, Vector(true)))
    }
  }

  // A declared user's standing ends by a reconciliation of another process, which still holds the configuration that
  // signs the user in: PostgreSQL's "password login waiting behind removed, disabled, password".
  Vector("removed", "disabled", "password").foreach { boundary =>
    def changed: Vector[AccountUser] = boundary match {
      case "removed" => Synthetic.users.filterNot(_.id == "alice")
      case "disabled" => Synthetic.users.map(user => if (user.id == "alice") user.copy(enabled = false) else user)
      case _ => Synthetic.users.map(user => if (user.id == "alice") user.copy(passwordHash = Some(ChangedHash)) else user)
    }
    def signIn(storage: ClickHouseAccountStorage)(gate: Held): IO[AccountSession] = storage.transaction { store =>
      gate.pass()
      store.loginReplacing(Synthetic.users, "alice", Synthetic.Secret, Synthetic.verified, None).session
    }
    def reconcile(storage: ClickHouseAccountStorage, users: Vector[AccountUser])(gate: Held): IO[Unit] = storage.transaction { store =>
      gate.pass()
      store.installDeclared(DeclaredDirectory(users, Set.empty), users)
    }

    test(s"a declared sign-in reads the state, then another process ends the user's standing ($boundary) and commits first: the sign-in fails conflict-with-writer and leaves no session; made again it is unauthorized") {
      processes { (db, first, second) =>
        val (signing, reconciling) = (TestStores.storage(first, clock), TestStores.storage(second, clock))
        reconcile(signing, Synthetic.users)(unheld).unsafeRunSync()
        val (lost, _) = overtaken(signIn(signing), reconcile(reconciling, changed)(unheld))
        conflict(lost)
        assertEquals(kinds(db, AccountKinds.Session), Vector.empty)
        assertEquals(intercept[AccountFailure](signIn(signing)(unheld).unsafeRunSync()).code, "unauthorized")
        assertEquals((kinds(db, AccountKinds.Session), kinds(db, AccountKinds.SessionId), kinds(db, AccountKinds.SessionOwner)), (Vector.empty, Vector.empty, Vector.empty))
      }
    }

    test(s"another process reads the state to end a user's standing ($boundary), then the user signs in and commits first: the reconciliation fails conflict-with-writer, and made again it ends that session for good") {
      processes { (db, first, second) =>
        val (signing, reconciling) = (TestStores.storage(first, clock), TestStores.storage(second, clock))
        reconcile(signing, Synthetic.users)(unheld).unsafeRunSync()
        val (lost, session) = overtaken(reconcile(reconciling, changed), signIn(signing)(unheld))
        conflict(lost)
        // The user kept its standing: the reconciliation took no effect, and the session is a session of that user.
        assertEquals(reconciling.read(_.browser(Synthetic.users, session.secret)).unsafeRunSync(), Some(session.credential))
        reconcile(reconciling, changed)(unheld).unsafeRunSync()
        assertEquals((signing.read(_.browser(changed, session.secret)).unsafeRunSync(), kinds(db, AccountKinds.Session)), (None, Vector.empty))
        // And the secret does not revive when the account is restored.
        reconcile(reconciling, Synthetic.users)(unheld).unsafeRunSync()
        assertEquals(signing.read(_.browser(Synthetic.users, session.secret)).unsafeRunSync(), None)
      }
    }
  }

  // An imperative user's standing or sessions end by an operation of another process.
  private final case class Ending(what: String, password: String, end: (AccountStore, DeclaredDirectory, AccountCredential) => AccountOutcome[Any], kept: Int)
  private val later = Clock.fixed(At.plusSeconds(2 * Totp.StepSeconds), ZoneOffset.UTC)
  private val endings = Vector(
    Ending("an administrator disables the user", ImperativePassword, (store, declared, root) => core(store, declared, Derived.none, clock).setEnabled(root, "ivy", false), kept = 0),
    // A recovery ends every session of the user and opens one of its own, under the new password.
    Ending("a recovery ends the user's sessions", ImperativePassword,
      (store, declared, _) => core(store, declared, hashed, later).recover("ivy", code(later.instant()), RecoveredPassword, None), kept = 1))
  endings.foreach { ending =>
    val root = Synthetic.user("root")
    val declared = DeclaredDirectory(Vector(root), Set("root"))
    def login(storage: ClickHouseAccountStorage)(gate: Held): IO[AccountOutcome[SignedIn]] = storage.transaction { store =>
      gate.pass()
      core(store, declared, checked, clock).login("ivy", ending.password, None, None) match {
        case LoginDecision.Imperative(outcome) => outcome
        case LoginDecision.NotImperative => fail("the login was not handled as imperative")
      }
    }
    def end(storage: ClickHouseAccountStorage, admin: AccountCredential)(gate: Held): IO[AccountOutcome[Any]] = storage.transaction { store =>
      gate.pass()
      ending.end(store, declared, admin)
    }
    /** Ivy signed up, and the declared administrator signed in: the administrator's session. */
    def prepared(storage: ClickHouseAccountStorage): AccountCredential = {
      storage.transaction(_.installDeclared(declared, declared.users)).unsafeRunSync()
      signedIn(signup(storage, declared, "ivy")(unheld).unsafeRunSync())
      storage.transaction(store => store.loginReplacing(store.directory(Some(settings), declared), "root", Synthetic.Secret, Synthetic.verified, None).session.credential).unsafeRunSync()
    }
    def sessionsOfIvy(engine: ClickHouseEngine): Vector[String] =
      engine.read(view => new AccountRows(new UnitRows(view, None)).ownerSessions("ivy").map(_.digest)).unsafeRunSync()
    def live(storage: ClickHouseAccountStorage, session: AccountSession): Boolean =
      storage.read(store => store.browser(store.directory(Some(settings), declared), session.secret)).unsafeRunSync().nonEmpty

    test(s"an imperative sign-in reads the state, then in another process ${ending.what} and commits first: the sign-in fails conflict-with-writer and leaves no session; made again it is unauthorized") {
      processes { (_, first, second) =>
        val (signing, other) = (TestStores.storage(first, clock), TestStores.storage(second, clock))
        val admin = prepared(signing)
        val (lost, ended) = overtaken(login(signing), end(other, admin)(unheld))
        conflict(lost)
        assert(ended.isInstanceOf[Completed[?]], s"the other process: $ended")
        val after = sessionsOfIvy(first)
        assertEquals(after.size, ending.kept, "sessions of the user after the other process committed")
        assertEquals(login(signing)(unheld).unsafeRunSync(), Rejected(AccountRejection.Unauthorized, None))
        assertEquals(sessionsOfIvy(first), after, "the refused sign-in opened a session")
      }
    }

    test(s"in another process ${ending.what}, reading the state first; then the user signs in and commits first: the other unit fails conflict-with-writer, and made again it ends that session") {
      processes { (_, first, second) =>
        val (signing, other) = (TestStores.storage(first, clock), TestStores.storage(second, clock))
        val admin = prepared(signing)
        val (lost, opened) = overtaken(end(other, admin), login(signing)(unheld))
        conflict(lost)
        val session = signedIn(opened).session
        assert(live(other, session), "the user kept its standing and its sessions: the other unit took no effect")
        assert(end(other, admin)(unheld).unsafeRunSync().isInstanceOf[Completed[?]])
        assert(!live(signing, session), "a session of a user who lost standing, or whose sessions were ended, is live")
        assertEquals((sessionsOfIvy(first).size, sessionsOfIvy(first).contains(session.credential.digest)), (ending.kept, false))
      }
    }
  }

  test("a sign-in of one process and a reconciliation of another, started together twenty times: in no state the log went through does a user without standing have a session") {
    processes { (db, first, second) =>
      val reconciling = TestStores.storage(second, clock)
      val disabled = Synthetic.users.map(user => if (user.id == "alice") user.copy(enabled = false) else user)
      def reconcile(users: Vector[AccountUser]): IO[Unit] = reconciling.transaction(_.installDeclared(DeclaredDirectory(users, Set.empty), users))
      def conflicted(failure: Throwable): Boolean = StorageFailure.classOf(failure).contains(StorageFailureClass.ConflictWithWriter)
      // The sign-in after its password was verified: the standing check and the session, as `loginReplacing` ends. The
      // process that signs in holds the configuration in which the user is enabled, whatever the other installs. It
      // reads `reads` rows first, so that from round to round it comes to its commit sooner or later than the other.
      def signIn(reads: Int): IO[String] = first.write { view =>
        val rows = new UnitRows(view, Some(view))
        val repository = new AccountRows(rows)
        (1 to reads).foreach(_ => repository.user("bob"))
        new Accounts(repository, clock).establish(Synthetic.users, "alice", None)
        rows.verify()
      }.attempt.flatMap {
        case Right(()) => IO.pure("committed")
        case Left(AccountFailure(code)) => IO.pure(code)
        case Left(failure) if conflicted(failure) => IO.pure(StorageFailureClass.ConflictWithWriter.code)
        case Left(failure) => IO.raiseError(failure)
      }
      reconcile(Synthetic.users).unsafeRunSync()
      assertEquals(signIn(0).unsafeRunSync(), "committed")
      // Each round both units start at once; a reconciliation that lost its commit to the sign-in is made again, alone.
      val before = Vector(0, 40, 3, 12, 6, 24, 1, 18, 9, 30)
      val outcomes = (0 until 20).toList.traverse { round =>
        val target = if (round % 2 == 0) disabled else Synthetic.users
        (signIn(before(round / 2 % before.size)), reconcile(target).attempt).parTupled.flatMap {
          case (signed, Right(())) => IO.pure(signed -> "committed")
          case (signed, Left(failure)) if conflicted(failure) => reconcile(target).as(signed -> StorageFailureClass.ConflictWithWriter.code)
          case (_, Left(failure)) => IO.raiseError(failure)
        }
      }.unsafeRunSync()
      val counts = outcomes.groupBy(identity).view.mapValues(_.size).toMap
      // Which unit commits first in a round is the scheduler's, and no order is required to have occurred: the cases
      // above force each of them. Here a sign-in ends in one of the three ways it may, and the log is judged below,
      // whatever the orders were.
      assert(outcomes.map(_._1).forall(Set("committed", "unauthorized", "conflict-with-writer")), s"a sign-in ended otherwise: $counts")
      reconcile(disabled).unsafeRunSync()
      assertEquals(kinds(db, AccountKinds.SessionOwner).filter(_.startsWith(Secrets.digest("alice") + "/")), Vector.empty, "a session of the disabled user is left")
      // Every state of the log, slot by slot: alice's fingerprint and her sessions.
      val versions = db.rows(s"SELECT seq, kind, key, deleted, body FROM control WHERE kind IN ('${AccountKinds.User}', '${AccountKinds.Session}') ORDER BY seq, kind, key")
        .map(row => (row.whole("seq"), row.text("kind"), row.text("key"), row.whole("deleted") == 1, row.text("body")))
      var standing = false
      var sessions = Set.empty[String]
      val violations = versions.groupBy(_._1).toVector.sortBy(_._1).flatMap { (slot, rows) =>
        rows.foreach {
          case (_, AccountKinds.User, "alice", gone, body) => standing = !gone && body.contains("\"enabled\":true")
          case (_, AccountKinds.Session, digest, true, _) => sessions -= digest
          case (_, AccountKinds.Session, digest, false, body) if body.contains("\"owner\":\"alice\"") => sessions += digest
          case _ => ()
        }
        Option.when(!standing && sessions.nonEmpty)(slot)
      }
      assertEquals(violations, Vector.empty, s"slots in which the disabled user had a session; sign-in and reconciliation of each round ended: $counts")
    }
  }

  // ---- pin and endSession (design `20261201-1843`, 2.9; 7.3 case 9). Nothing is taken here: a unit reads the
  // credential at its one state, and of two units that write, the one that commits second is refused. ----
  {
    /** A mint as a service makes one: the owner's exclusion, the session's pin, and the library's issue by it. */
    def mint(storage: ClickHouseAccountStorage, session: AccountSession)(gate: Held): IO[(Boolean, Option[String])] = storage.transaction { store =>
      gate.pass()
      store.lockOwners(Vector("alice"), Vector.empty)
      val pinned = store.pin(Synthetic.users, session.credential)
      (pinned, Option.when(pinned)(store.issue(Synthetic.users, session.credential, "Minted").token.id))
    }
    def end(storage: ClickHouseAccountStorage, session: AccountSession)(gate: Held): IO[Unit] = storage.transaction { store =>
      gate.pass()
      store.endSession(Synthetic.users, session.credential)
    }
    def prepared(storage: ClickHouseAccountStorage): AccountSession = storage.transaction { store =>
      store.installDeclared(Synthetic.declared, Synthetic.users)
      store.loginReplacing(Synthetic.users, "alice", Synthetic.Secret, Synthetic.verified, None).session
    }.unsafeRunSync()

    test("a unit pins a session and writes by its authority, then another process ends that session by its credential and commits first: the pinning unit fails conflict-with-writer and nothing of it exists; made again, its pin answers that the session is not live") {
      processes { (db, first, second) =>
        val (minting, ending) = (TestStores.storage(first, clock), TestStores.storage(second, clock))
        val session = prepared(minting)
        val (lost, _) = overtaken(mint(minting, session), end(ending, session)(unheld))
        conflict(lost)
        assertEquals((kinds(db, AccountKinds.Session), kinds(db, AccountKinds.Token)), (Vector.empty, Vector.empty))
        assertEquals(mint(minting, session)(unheld).unsafeRunSync(), (false, None))
        assertEquals(kinds(db, AccountKinds.Token), Vector.empty)
      }
    }

    test("a unit reads the state to end a session by its credential, then another process pins that session, writes by its authority and commits first: the ending unit fails conflict-with-writer and the session stays; made again it ends the session, after the unit that pinned it") {
      processes { (db, first, second) =>
        val (minting, ending) = (TestStores.storage(first, clock), TestStores.storage(second, clock))
        val session = prepared(minting)
        val (lost, minted) = overtaken(end(ending, session), mint(minting, session)(unheld))
        conflict(lost)
        assertEquals((minted._1, minted._2.nonEmpty, kinds(db, AccountKinds.Session), kinds(db, AccountKinds.Token).size), (true, true, Vector(session.credential.digest), 1))
        end(ending, session)(unheld).unsafeRunSync()
        assertEquals((kinds(db, AccountKinds.Session), kinds(db, AccountKinds.Token).size), (Vector.empty, 1))
      }
    }

    test("two units of one process that pin one session and write run one after the other, and a unit that only pins commits nothing: no conflict") {
      TestStores.engine { (db, engine) =>
        val storage = TestStores.storage(engine, clock)
        val session = prepared(storage)
        val before = head(db)
        assertEquals(storage.transaction(_.pin(Synthetic.users, session.credential)).unsafeRunSync(), true)
        assertEquals(head(db), before, "a unit that pins and writes nothing takes no slot of the log")
        val minted = Vector.fill(4)(mint(storage, session)(unheld)).parSequence.unsafeRunSync()
        assertEquals((minted.map(_._1), kinds(db, AccountKinds.Token).size), (Vector.fill(4)(true), 4))
      }
    }

    // sessionEnded is told only for a session the unit removed. Here a unit's own reading is the truth: a unit that
    // removes a session which another unit removed first has removed a row of the state it read and tells its service
    // so, inside the unit, and that unit does not commit; a unit that begins afterwards reads no row.
    Vector[(String, (AccountStore, AccountSession) => Unit, Either[String, Unit])](
      ("a revocation of the owner's sessions", (store, _) => store.sessions(() => Synthetic.users).revokeSessions("alice", None), Right(())),
      ("a sign-out by the secret", (store, session) => store.logout(Synthetic.users, session.secret), Left("unauthorized"))).foreach { (what, remove, again) =>
      test(s"sessionEnded: $what reads the session, then another process ends that session by its credential and commits first: the unit behind is refused conflict-with-writer and nothing of it exists, what its service's effect wrote through the unit's view included; made again it reads no session and tells nothing") {
        processes { (db, first, second) =>
          val Told = "service.session-ended"
          /** A storage whose service keeps, with the account rows, a row of its own for each session it is told of. */
          def telling(engine: ClickHouseEngine, by: String): ClickHouseAccountStorage = {
            val storage = new ClickHouseAccountStorage(engine, clock, (_, fingerprints) => fingerprints, AccountRules.standard, view => new AccountEffects {
              def installing(): Unit = ()
              def sessionEnded(owner: String, sessionId: String): Unit = view.put(Row(Told, sessionId, s"$owner, told by $by", Columns.empty))
            })
            storage.initialize.unsafeRunSync()
            storage
          }
          def told: Vector[(String, String)] = first.read(_.range(KeyRange(Told, "", None, 1000, reverse = false)).map(row => row.key -> row.body)).unsafeRunSync()
          val (removing, ending) = (telling(first, "the unit behind"), telling(second, "the sign-out by the credential"))
          val session = prepared(removing)
          def removal(gate: Held): IO[Unit] = removing.transaction { store =>
            gate.pass()
            remove(store, session)
          }
          val (lost, _) = overtaken(removal, end(ending, session)(unheld))
          conflict(lost)
          val once = Vector(session.credential.tokenId -> "alice, told by the sign-out by the credential")
          assertEquals((kinds(db, AccountKinds.Session), told), (Vector.empty, once))
          assertEquals(removal(unheld).attempt.unsafeRunSync().left.map { case AccountFailure(code) => code; case other => other.toString }, again)
          assertEquals(told, once)
        }
      }
    }
  }
}
