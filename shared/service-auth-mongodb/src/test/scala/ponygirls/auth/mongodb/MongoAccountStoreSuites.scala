package ponygirls.auth.mongodb

import cats.effect.unsafe.implicits.global
import com.mongodb.ConnectionString
import java.nio.file.Files
import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.util.concurrent.{CountDownLatch, TimeUnit}
import ponygirls.auth.*
import ponygirls.mongodb.{CutProxy, Doc, MongoEndpoint, MongoFailure, MongoStore, ServerSuite, Stored, TestDatabase, WriteUnit}
import ponygirls.storage.{StorageFailure, StorageFailureClass}
import scala.concurrent.{Await, Future, Promise, blocking}
import scala.concurrent.duration.*
import scala.util.{Try, Using}

private object SyntheticAccounts {
  val PasswordText = "synthetic-mongodb-password-not-a-secret"
  lazy val hash: String = Password.hash(PasswordText.toCharArray)
  lazy val verified: Derived = DerivedBefore.signIn(PasswordText, hash)
  lazy val users: Vector[AccountUser] = Vector("alice", "bob", "carol").map(id =>
    AccountUser(id, "human", id, Some(id), Some(hash), true, AccountOrigin.Declarative))
  val clock: Clock = Clock.systemUTC()
  def install(view: WriteUnit, users: Vector[AccountUser]): Unit = MongoAccounts.writing(view, clock, identity)(_.installDeclared(DeclaredDirectory(users, Set.empty), users))
  def signIn(view: WriteUnit, user: String): AccountLogin = MongoAccounts.writing(view, clock, identity)(_.loginReplacing(users, user, PasswordText, verified, None))
}

final class MongoAccountRaceSuite extends ServerSuite {
  import SyntheticAccounts.*
  private given scala.concurrent.ExecutionContext = scala.concurrent.ExecutionContext.global
  private val Handoff = 15.seconds
  private val At = Instant.parse("2026-01-01T00:00:00Z")
  private val fixed = Clock.fixed(At, ZoneOffset.UTC)
  private val ImperativePassword = "synthetic imperative password"
  private val TotpSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
  private lazy val hashed = DerivedBefore.imperative(FastPasswordHasher, Vector(ImperativePassword), Vector.empty)
  private lazy val checked = DerivedBefore.imperative(FastPasswordHasher, Vector.empty, Vector(ImperativePassword -> hashed.hashed(ImperativePassword)))
  private val keyDirectory = Files.createTempDirectory("mongo-account-race-")
  private val key = keyDirectory.resolve("totp-key")
  private lazy val settings = {
    Files.writeString(key, Secrets.generate())
    ImperativeSettings("race", true, false, true, 100, Duration.ofHours(24), "Race", Set.empty, TotpVault.load(key, "race"))
  }
  private lazy val declared = DeclaredDirectory(users, Set("alice"))
  override def beforeAll(): Unit = { super.beforeAll(); verified; checked; settings; declared; () }
  override def afterAll(): Unit = { try { Files.deleteIfExists(key); Files.delete(keyDirectory) } finally super.afterAll() }

  // Fix the first unit's snapshot, run a second unit to its commit, then resume the first.
  private def race[A, B](first: MongoStore, second: MongoStore)(later: WriteUnit => A, winner: WriteUnit => B): (Try[A], B) =
    overtake(first, second)((view, pause) => { pause(); later(view) }, winner)

  private def overtake[A, B](first: MongoStore, second: MongoStore)(loser: (WriteUnit, () => Unit) => A, winner: WriteUnit => B): (Try[A], B) = {
    val ready = Promise[Unit]()
    val resume = new CountDownLatch(1)
    val losing = Future(blocking(Try(first.write { view =>
      view.head
      loser(view, () => {
        ready.success(())
        require(resume.await(Handoff.toMillis, TimeUnit.MILLISECONDS), "winner did not finish")
      })
    })))
    val won = try { Await.result(ready.future, Handoff); Try(second.write(winner)) } finally resume.countDown()
    (Await.result(losing, Handoff), won.get)
  }
  private def conflict(result: Try[?]): Unit = result.failed.get match {
    case failure: StorageFailure => assertEquals(failure.failureClass, StorageFailureClass.ConflictWithWriter)
    case failure => throw failure
  }

  database.test("two sign-ins on the same state: the loser leaves no second session") { db =>
    val first = db.store()
    val second = db.store()
    MongoAccounts.initialize(first)
    first.write(install(_, users))
    val (lost, kept) = race(first, second)(signIn(_, "alice"), signIn(_, "alice"))
    conflict(lost)
    assertEquals(db.rows(MongoAccounts.Sessions).map(Stored(MongoAccounts.Sessions, _).id), Vector(kept.session.credential.tokenId))
  }

  database.test("a sign-in pinned to the old directory cannot restore access after removal") { db =>
    val first = db.store()
    val second = db.store()
    MongoAccounts.initialize(first)
    first.write(install(_, users))
    val (lost, _) = race(first, second)(signIn(_, "alice"), install(_, users.filterNot(_.id == "alice")))
    conflict(lost)
    assertEquals(db.rows(MongoAccounts.Sessions), Vector.empty)
    assertEquals(intercept[AccountFailure](first.write(signIn(_, "alice"))).code, "unauthorized")
  }

  database.test("two declared installations cannot interleave; trying the loser again reconciles the winner's additions") { db =>
    val first = db.store()
    val second = db.store()
    MongoAccounts.initialize(first)
    val (alice, bob) = (users.take(1), users.slice(1, 2))
    val (lost, _) = race(first, second)(install(_, alice), install(_, bob))
    conflict(lost)
    def held = db.rows(MongoAccounts.Fingerprints).map(row => { val user = AccountDocuments.user(Stored(MongoAccounts.Fingerprints, row)); user.id -> user.enabled })
    assertEquals(held, Vector("bob" -> true))
    first.write(install(_, alice))
    assertEquals(held, Vector("alice" -> true, "bob" -> false))
  }

  database.test("two installations that add the same id cannot both commit from the empty directory") { db =>
    val first = db.store()
    val second = db.store()
    MongoAccounts.initialize(first)
    val enabled = users.take(1)
    val disabled = enabled.map(_.copy(enabled = false))
    val (lost, _) = race(first, second)(install(_, disabled), install(_, enabled))
    conflict(lost)
    assertEquals(db.rows(MongoAccounts.Fingerprints).map(row => Stored(MongoAccounts.Fingerprints, row).flag("enabled")), Vector(true))
  }

  private def processes(db: TestDatabase): (MongoStore, MongoStore) = {
    val first = db.store()
    val second = db.store()
    MongoAccounts.initialize(first)
    (first, second)
  }
  private def core(store: AccountStore, derived: Derived): ImperativeAccounts =
    store.imperative(Some(settings), declared, () => store.directory(Some(settings), declared), derived, fixed, new LifecycleRecord)
  private def signup(view: WriteUnit): AccountOutcome[SignupResult] = MongoAccounts.writing(view, fixed, identity) { store =>
    val code = Totp.code(Totp.decodeSecret(TotpSecret).get, Totp.stepAt(At))
    core(store, hashed).signup("ivy", "ivy@example.test", NewCredentials(ImperativePassword, TotpSecret, code, false), None)
  }
  private def signInIvy(view: WriteUnit): AccountOutcome[SignedIn] = MongoAccounts.writing(view, fixed, identity) { store =>
    core(store, checked).login("ivy", ImperativePassword, None, None) match {
      case LoginDecision.Imperative(outcome) => outcome
      case LoginDecision.NotImperative => throw new IllegalStateException("expected imperative login")
    }
  }
  private def disable(view: WriteUnit, admin: AccountCredential): AccountOutcome[?] =
    MongoAccounts.writing(view, fixed, identity)(store => core(store, Derived.none).setEnabled(admin, "ivy", false))
  private def browser(store: MongoStore, session: AccountSession): Option[AccountCredential] = store.read(view =>
    MongoAccounts.reading(view, fixed)(accounts => accounts.browser(accounts.directory(Some(settings), declared), session.secret)))
  private def sessions(store: MongoStore, owner: String): Vector[StoredSession] =
    store.read(view => new AccountRows(new UnitRows(view, None)).ownerSessions(owner))

  database.test("two processes sign up one name: the loser leaves no user or session and a fresh attempt finds the name taken") { db =>
    val (first, second) = processes(db)
    first.write(install(_, users))
    val before = first.read(_.head)
    val (lost, kept) = race(first, second)(signup, signup)
    conflict(lost)
    val session = kept match {
      case AccountOutcome.Completed(SignupResult.Active(result)) => result.session
      case other => fail(s"expected an active sign-up, got $other")
    }
    assertEquals(db.rows(MongoAccounts.ImperativeUsers).map(Stored(MongoAccounts.ImperativeUsers, _).id), Vector("ivy"))
    assertEquals(sessions(first, "ivy").map(_.id), Vector(session.credential.tokenId))
    assertEquals(browser(first, session), Some(session.credential))
    assertEquals(first.write(signup), AccountOutcome.Rejected(AccountRejection.UsernameUnavailable, None))
    assertEquals(first.read(_.head), before + 1L)
  }

  private enum Again { case Fault, Unavailable, Replaces }
  private final case class Rows(account: AccountRows, imperative: ImperativeRows)
  private final case class RaceKey(what: String, collection: String, left: Rows => Unit, right: Rows => Unit, again: Again)
  private def write(view: WriteUnit, change: Rows => Unit): Unit = {
    val rows = new UnitRows(view, Some(view))
    change(Rows(new AccountRows(rows), new ImperativeRows(rows)))
    rows.verify()
  }
  private val keys: Vector[RaceKey] = {
    import MongoAccounts.{Enrollments, ImperativeUsers, Sessions, Tokens}
    val digest = Secrets.digest("synthetic row")
    val other = Secrets.digest("synthetic other row")
    val token = StoredToken("issued-one", "alice", digest, "Synthetic client", At, false, AccountScopes.Api, false)
    val session = StoredSession("session-one", "alice", digest, Secrets.digest("synthetic password identity"), None)
    val enrollment = StoredEnrollment("enrollment-one", digest, "ivy", EnrollmentKind.Invite, "root", At, At.plusSeconds(3600))
    val user = StoredImperativeUser("ivy", AccountStatus.Active, "ivy@example.test", FastPasswordHasher.hash(ImperativePassword.toCharArray),
      SealedTotp("key", new Array[Byte](12), new Array[Byte](36)), 0L, false, false, FailureCounter.Clear, FailureCounter.Clear, FailureCounter.Clear,
      At, CreatedVia.Signup, None, None, None, At, At)
    Vector(
      RaceKey("one token digest", Tokens, _.account.insertToken(token), _.account.insertToken(token.copy(id = "issued-two", owner = "bob")), Again.Fault),
      RaceKey("one token id", Tokens, _.account.insertToken(token), _.account.insertToken(token.copy(digest = other, owner = "bob")), Again.Fault),
      RaceKey("one session digest", Sessions, _.account.insertSession(session), _.account.insertSession(session.copy(id = "session-two", owner = "bob")), Again.Fault),
      RaceKey("one session id", Sessions, _.account.insertSession(session), _.account.insertSession(session.copy(digest = other, owner = "bob")), Again.Fault),
      RaceKey("one enrollment digest", Enrollments, _.imperative.putEnrollment(enrollment),
        _.imperative.putEnrollment(enrollment.copy(id = "enrollment-two", username = "joe")), Again.Fault),
      RaceKey("one enrollment id", Enrollments, _.imperative.putEnrollment(enrollment),
        _.imperative.putEnrollment(enrollment.copy(digest = other, username = "joe")), Again.Fault),
      RaceKey("one enrollment username", Enrollments, _.imperative.putEnrollment(enrollment),
        _.imperative.putEnrollment(enrollment.copy(id = "enrollment-two", digest = other)), Again.Replaces),
      RaceKey("one imperative user _id", ImperativeUsers, _.imperative.insertUser(user),
        _.imperative.insertUser(user.copy(email = "other@example.test")), Again.Unavailable))
  }

  keys.foreach { key =>
    database.test(s"two processes race for ${key.what}: the loser gets conflict-with-writer and leaves no row") { db =>
      val (first, second) = processes(db)
      val before = first.read(_.head)
      val (lost, _) = race(first, second)(write(_, key.left), write(_, key.right))
      conflict(lost)
      assertEquals(first.read(_.head), before + 1L)
      TestStores.initialized { (reference, single) =>
        single.write(write(_, key.right))
        assertEquals(db.rows(key.collection), reference.rows(key.collection))
        key.again match {
          case Again.Fault => intercept[IllegalStateException](first.write(write(_, key.left)))
          case Again.Unavailable => assertEquals(intercept[AccountFailure](first.write(write(_, key.left))).code, "username-unavailable")
          case Again.Replaces =>
            first.write(write(_, key.left))
            single.write(write(_, key.left))
        }
        assertEquals(db.rows(key.collection), reference.rows(key.collection))
      }
    }
  }

  database.test("two layout initializers on the same empty snapshot: the losing insert gets conflict-with-writer") { db =>
    val first = db.store()
    val second = db.store()
    first.direct.ensure(MongoAccounts.Layout, Nil)
    val (lost, _) = race(first, second)(MongoAccounts.initializeLayout, MongoAccounts.initializeLayout)
    conflict(lost)
    assertEquals(db.rows(MongoAccounts.Layout).map(Stored(MongoAccounts.Layout, _).int("version")), Vector(MongoAccounts.LayoutVersion))
    val before = first.read(_.head)
    MongoAccounts.initialize(first)
    assertEquals(first.read(_.head), before)
  }

  private def end(view: WriteUnit, session: AccountSession): Unit =
    MongoAccounts.writing(view, clock, identity)(_.endSession(users, session.credential))
  private def mint(view: WriteUnit, session: AccountSession, pause: () => Unit): Option[AccountIssued] = MongoAccounts.writing(view, clock, identity) { store =>
    val pinned = store.pin(users, session.credential)
    pause()
    Option.when(pinned)(store.issue(users, session.credential, "Minted"))
  }

  database.test("a session pin followed by a write loses to an endSession that commits first") { db =>
    val (first, second) = processes(db)
    first.write(install(_, users))
    val session = first.write(signIn(_, "alice")).session
    val (lost, _) = overtake(first, second)((view, pause) => mint(view, session, pause), end(_, session))
    conflict(lost)
    assertEquals(first.write(mint(_, session, () => ())), None)
    assertEquals(db.rows(MongoAccounts.Sessions), Vector.empty)
    assertEquals(db.rows(MongoAccounts.Tokens), Vector.empty)
  }

  database.test("endSession loses to a session pin followed by a write that commits first") { db =>
    val (first, second) = processes(db)
    first.write(install(_, users))
    val session = first.write(signIn(_, "alice")).session
    val (lost, issued) = race(first, second)(end(_, session), mint(_, session, () => ()))
    conflict(lost)
    assertEquals(browser(first, session), Some(session.credential))
    assertEquals(db.rows(MongoAccounts.Tokens).map(Stored(MongoAccounts.Tokens, _).id), Vector(issued.get.token.id))
    first.write(end(_, session))
    assertEquals(browser(first, session), None)
    assertEquals(db.rows(MongoAccounts.Tokens).size, 1)
  }

  private val Told = "service_session_ended"
  private def recording[A](view: WriteUnit, by: String)(work: AccountStore => A): A = {
    val effects = new AccountEffects {
      def installing(): Unit = ()
      def sessionEnded(owner: String, sessionId: String): Unit = {
        view.admit(1, 1)
        view.in(Told).insert(Doc("_id" -> Doc.text(sessionId), "owner" -> Doc.text(owner), "by" -> Doc.text(by)))
      }
    }
    MongoAccounts.writing(view, clock, identity, AccountRules.standard, effects)(work)
  }
  private def endAndRecord(view: WriteUnit, session: AccountSession): Unit =
    recording(view, "credential")(_.endSession(users, session.credential))

  Vector[(String, (AccountStore, AccountSession) => Unit, Boolean)](
    ("owner revocation", (store, _) => store.sessions(() => users).revokeSessions("alice", None), true),
    ("sign-out by secret", (store, session) => store.logout(users, session.secret), false)
  ).foreach { (operation, remove, noOp) =>
    database.test(s"sessionEnded: $operation racing endSession does not record a second removal") { db =>
      val (first, second) = processes(db)
      first.direct.ensure(Told, Nil)
      first.write(install(_, users))
      val session = first.write(signIn(_, "alice")).session
      def removal(view: WriteUnit): Unit = recording(view, operation)(remove(_, session))
      val (lost, _) = race(first, second)(removal, endAndRecord(_, session))
      conflict(lost)
      def recorded = db.rows(Told).map(Stored(Told, _)).map(row => row.id -> row.text("by"))
      val winner = Vector(session.credential.tokenId -> "credential")
      assertEquals(recorded, winner)
      if (noOp) first.write(removal)
      else assertEquals(intercept[AccountFailure](first.write(removal)).code, "unauthorized")
      assertEquals(recorded, winner)
      assertEquals(browser(first, session), None)
    }
  }

  database.test("sessionEnded writes of a losing unit are rolled back with its session deletion") { db =>
    val (first, second) = processes(db)
    first.direct.ensure(Told, Nil)
    first.write(install(_, users))
    val alice = first.write(signIn(_, "alice")).session
    val bob = first.write(signIn(_, "bob")).session
    val (lost, _) = overtake(first, second)((view, pause) => {
      endAndRecord(view, alice)
      require(view.in(Told).get(alice.credential.tokenId).nonEmpty, "the losing unit did not write its effect")
      pause()
    }, endAndRecord(_, bob))
    conflict(lost)
    assertEquals(browser(first, alice), Some(alice.credential))
    assertEquals(browser(first, bob), None)
    assertEquals(db.rows(Told).map(Stored(Told, _).id), Vector(bob.credential.tokenId))
    first.write(endAndRecord(_, alice))
    assertEquals(db.rows(Told).map(Stored(Told, _).id).toSet, Set(alice.credential.tokenId, bob.credential.tokenId))
  }

  for (disableFirst <- Vector(true, false)) {
    database.test(s"imperative sign-in races disabling: disabling commits first = $disableFirst") { db =>
      val (first, second) = processes(db)
      first.write(install(_, users))
      first.write(signup) match {
        case AccountOutcome.Completed(SignupResult.Active(_)) => ()
        case other => fail(s"expected an active sign-up, got $other")
      }
      val admin = first.write(signIn(_, "alice")).session.credential
      if (disableFirst) {
        val (lost, ended) = race(first, second)(signInIvy, disable(_, admin))
        conflict(lost)
        assert(ended.isInstanceOf[AccountOutcome.Completed[?]])
        assertEquals(first.write(signInIvy), AccountOutcome.Rejected(AccountRejection.Unauthorized, None))
      } else {
        val (lost, opened) = race(first, second)(disable(_, admin), signInIvy)
        conflict(lost)
        val session = opened match {
          case AccountOutcome.Completed(result) => result.session
          case other => fail(s"expected a session, got $other")
        }
        assertEquals(browser(first, session), Some(session.credential))
        assert(first.write(disable(_, admin)).isInstanceOf[AccountOutcome.Completed[?]])
        assertEquals(browser(second, session), None)
      }
      assertEquals(sessions(first, "ivy"), Vector.empty)
    }
  }

}

final class MongoAccountRowsSuite extends ServerSuite {
  import SyntheticAccounts.*
  override def beforeAll(): Unit = { super.beforeAll(); verified; () }

  database.test("a locally refused account call rolls back both prior account writes and the caller's own document") { db =>
    val store = db.store()
    MongoAccounts.initialize(store)
    val collection = "service_rows"
    store.direct.ensure(collection, Nil)
    val head = store.read(_.head)
    intercept[IllegalStateException] {
      store.write { view =>
        view.admit(1, 1)
        view.in(collection).insert(Doc("_id" -> Doc.text("a")))
        MongoAccounts.writing(view, clock, identity) { accounts =>
          accounts.reconcile(users)
          try accounts.tokens("bad\u0000owner") catch { case _: IllegalStateException => () }
        }
      }
    }
    assertEquals(store.read(_.head), head)
    assertEquals(db.rows(collection), Vector.empty)
    assertEquals(db.rows(MongoAccounts.Fingerprints), Vector.empty)
  }

  database.test("a session document contains no bearer secret and a missing expiry field is not read as endless") { db =>
    val store = db.store()
    MongoAccounts.initialize(store)
    store.write(install(_, users))
    val signed = store.write(signIn(_, "alice")).session
    val document = db.rows(MongoAccounts.Sessions).head
    val stored = Stored(MongoAccounts.Sessions, document)
    assertEquals(stored.text(AccountDocuments.Digest), Secrets.digest(signed.secret))
    assertEquals(stored.instantOption(AccountDocuments.ExpiresAt), None)
    assert(!document.toJson.contains(signed.secret))
    document.remove(AccountDocuments.ExpiresAt)
    store.write { view => view.admit(1, MongoAccounts.indexEntries(MongoAccounts.Sessions)); view.in(MongoAccounts.Sessions).put(document) }
    intercept[MongoFailure](store.read(view => MongoAccounts.reading(view, clock)(_.browser(users, signed.secret))))
  }

  database.test("layout initialization is repeatable and a different version is refused without replacing it") { db =>
    val store = db.store()
    MongoAccounts.initialize(store)
    val before = store.read(_.head)
    MongoAccounts.initialize(store)
    assertEquals(store.read(_.head), before)
    val document = db.rows(MongoAccounts.Layout).head
    val other = MongoAccounts.LayoutVersion + 1
    document.put("version", Doc.int(other))
    store.write { view => view.admit(1, 1); view.in(MongoAccounts.Layout).put(document) }
    assertEquals(intercept[AccountFailure](MongoAccounts.initialize(store)).code, "config")
    assertEquals(Stored(MongoAccounts.Layout, db.rows(MongoAccounts.Layout).head).int("version"), other)
  }

  database.test("session expiration uses the database clock and its exact microseconds are stored") { db =>
    val store = db.store()
    MongoAccounts.initialize(store)
    store.write(install(_, users))
    val earlier = Instant.parse("2000-01-01T00:00:00.123456Z")
    val clock = Clock.fixed(earlier.minusSeconds(1L), java.time.ZoneOffset.UTC)
    val secret = Secrets.generate()
    val row = StoredSession("expired", "alice", Secrets.digest(secret), Secrets.digest(hash), Some(earlier))
    store.write(view => new AccountRows(new UnitRows(view, Some(view))).insertSession(row))
    assertEquals(AccountDocuments.session(Stored(MongoAccounts.Sessions, db.rows(MongoAccounts.Sessions).head)), row)
    assertEquals(store.read(view => MongoAccounts.reading(view, clock)(_.browser(users, secret))), None)
  }

  database.test("wrong and refused declared passwords leave the prior session live and send no writes") { db =>
    val store = db.store()
    MongoAccounts.initialize(store)
    store.write(install(_, users))
    val previous = store.write(signIn(_, "alice")).session.secret
    val before = store.read(_.head)
    val wrong = "synthetic-wrong-password"
    val derive = new PasswordDerivations(PasswordHasher.Pbkdf2)
    def signInReplacing(password: String, refused: String => Boolean): AccountLogin = derive.blocking { derived =>
      store.write(view => MongoAccounts.writing(view, clock, identity)(_.loginReplacing(users, "bob", password, derived.refusing(refused), Some(previous))))
    }
    assertEquals(intercept[AccountFailure](signInReplacing(wrong, _ => false)).code, "unauthorized")
    assertEquals(intercept[AccountFailure](signInReplacing(PasswordText, _ == PasswordText)).code, "unauthorized")
    assertEquals(store.read(_.head), before)
    assertEquals(store.read(view => MongoAccounts.reading(view, clock)(_.browser(users, previous).map(_.userId))), Some("alice"))
    val replacement = signInReplacing(PasswordText, _ => false).session.secret
    assertEquals(store.read(_.head), before + 1L)
    assertEquals(store.read(view => MongoAccounts.reading(view, clock)(accounts =>
      (accounts.browser(users, previous), accounts.browser(users, replacement).map(_.userId)))), (None, Some("bob")))
  }

}

final class MongoAccountFaultSuite extends ServerSuite {
  import SyntheticAccounts.*
  override def beforeAll(): Unit = { super.beforeAll(); verified; () }

  private val CommitBound = 2.seconds // The runtime's fault-suite fixture bound.
  for ((cut, present) <- Vector(CutProxy.Cut.BeforeCommit -> false, CutProxy.Cut.AfterCommit -> true)) {
    database.test(s"sign-in with $cut: the caller is told outcome-unknown and the session is whole or absent") { db =>
      val setup = db.store()
      MongoAccounts.initialize(setup)
      setup.write(install(_, users))
      val original = new ConnectionString(db.server.uri)
      Using.resource(new CutProxy(original.getHosts.get(0).split(":")(1).toInt)) { proxy =>
        val set = original.getRequiredReplicaSetName
        val endpoint = MongoEndpoint(s"mongodb://127.0.0.1:${proxy.port}/?replicaSet=$set&directConnection=true", db.name, None)
        Using.resource(MongoStore.open(endpoint, ServerSuite.Limits.copy(commit = CommitBound), "ponygirls-test")) { store =>
          val accounts = TestStores.storage(store, clock)
          val started = System.nanoTime()
          proxy.arm(cut)
          val failure = intercept[StorageFailure](accounts.transaction(_.loginReplacing(users, "alice", PasswordText, verified, None)).unsafeRunSync())
          assertEquals(failure.failureClass, StorageFailureClass.OutcomeUnknown)
          assert(!accounts.afterCommit(failure))
          assert((System.nanoTime() - started).nanos >= CommitBound)
          val stored = db.rows(MongoAccounts.Sessions).map(row => AccountDocuments.session(Stored(MongoAccounts.Sessions, row)))
          assertEquals(stored.map(_.owner), if (present) Vector("alice") else Vector.empty)
          proxy.heal()
          store.write(signIn(_, "bob"))
          assertEquals(db.rows(MongoAccounts.Sessions).size, if (present) 2 else 1)
        }
      }
    }
  }
}
