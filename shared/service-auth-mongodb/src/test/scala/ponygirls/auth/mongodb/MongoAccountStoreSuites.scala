package ponygirls.auth.mongodb

import cats.effect.unsafe.implicits.global
import com.mongodb.ConnectionString
import java.time.{Clock, Instant}
import java.util.concurrent.{CountDownLatch, TimeUnit}
import ponygirls.auth.*
import ponygirls.mongodb.{CutProxy, Doc, MongoEndpoint, MongoFailure, MongoStore, ServerSuite, Stored, WriteUnit}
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
  override def beforeAll(): Unit = { super.beforeAll(); verified; () }

  // Fix the first unit's snapshot, run a second unit to its commit, then resume the first.
  private def race[A, B](first: MongoStore, second: MongoStore)(later: WriteUnit => A, winner: WriteUnit => B): (Try[A], B) = {
    val ready = Promise[Unit]()
    val resume = new CountDownLatch(1)
    val losing = Future(blocking(Try(first.write { view =>
      view.head
      ready.success(())
      require(resume.await(Handoff.toMillis, TimeUnit.MILLISECONDS), "winner did not finish")
      later(view)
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
