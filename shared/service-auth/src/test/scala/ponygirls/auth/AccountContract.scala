package ponygirls.auth

import cats.effect.unsafe.IORuntime
import distage.{Activation, DIKey, ModuleDef}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import java.time.Instant
import java.util.concurrent.TimeoutException
import ponygirls.testkit.BackendSpec
import scala.collection.mutable
import scala.util.Try
import zio.{Task, ZIO}

private[auth] abstract class AccountSpec(repo: Repo.AxisChoiceDef) extends BackendSpec {
  protected def fixtures: ModuleDef
  override protected def config: TestConfig = {
    val base = super.config
    base.copy(
      activation = base.activation ++ Activation(Repo -> repo),
      moduleOverrides = base.moduleOverrides ++ fixtures,
      memoizationRoots = base.memoizationRoots + DIKey[IORuntime]
    )
  }

  // Keep the entire synchronous operation, including the owner's commit or rollback, on the blocking thread.
  protected final def withinCase(body: => Unit): Task[Unit] =
    ZIO.attemptBlocking(body).timeoutFail(new TimeoutException("account contract case exceeded 30 seconds"))(zio.Duration.fromSeconds(30))
}

/** A fresh repository for each call: one case can need several independent transactions after refused writes. */
private[auth] trait RepositoryFixture {
  def apply(body: AccountRepository => Unit): Unit
}

abstract class AccountContract(repo: Repo.AxisChoiceDef) extends AccountSpec(repo) with AccountRulesContract with AccountOperationsContract {
  protected def production: ModuleDef = new ModuleDef {
    tag(Repo.Prod)
    make[PostgresRepositoryFixture]
    make[RepositoryFixture].using[PostgresRepositoryFixture]
  }
  protected final def fixtures: ModuleDef = new ModuleDef {
    make[Vector[AccountUser]].fromEffect(() => ZIO.attemptBlocking {
      prepareRules()
      prepareOperations()
      derived
      users
    })
    make[RepositoryFixture].tagged(Repo.Dummy).from[MemoryRepositoryFixture]
    include(production)
  }
  override protected def config: TestConfig = {
    val base = super.config
    base.copy(memoizationRoots = base.memoizationRoots + DIKey[Vector[AccountUser]])
  }
  protected final def rowsCase(name: String)(body: RepositoryFixture => Unit): Unit = name in {
    (fixture: RepositoryFixture) => withinCase(body(fixture))
  }
  private lazy val passwordHash = Password.hash("synthetic-account-password".toCharArray)
  protected def users: Vector[AccountUser] = Vector(
    AccountUser("alice", "human", "Alice", Some("alice"), Some(passwordHash), true, AccountOrigin.Declarative),
    AccountUser("bob", "human", "Bob", Some("bob"), Some(passwordHash), true, AccountOrigin.Declarative),
    AccountUser("agent", "agent", "Agent", None, None, true, AccountOrigin.Declarative))
  private def merged: Vector[AccountUser] =
    users :+ AccountUser("carol", "human", "Carol", Some("carol"), Some(passwordHash), true, AccountOrigin.Imperative)

  /** Every password check these cases need, made once, before any of them opens its unit of work (owner decision
    * Q266: nothing is derived while a unit is open, and a case runs inside the one `withRepository` holds): the right
    * and a wrong password against the users' hash. `Accounts` finds each by its material, or ends the case
    * `DerivationRequired`. A login that selects nobody is refused whatever its password, and the check of its password
    * that was made stands for the one against the dummy hash (`Derived.signInDiscarded`). */
  private lazy val derived: Derived = new PasswordDerivations(PasswordHasher.Pbkdf2).blocking { derived =>
    derived.signIn("synthetic-account-password", passwordHash)
    derived.signIn("wrong", passwordHash)
    derived
  }
  /** The sign-ins of these cases, with the derivations made before their unit of work. */
  extension (accounts: Accounts) {
    private def login(users: Vector[AccountUser], login: String, password: String): AccountSession = accounts.login(users, login, password, derived)
    private def loginReplacing(users: Vector[AccountUser], login: String, password: String, previous: Option[String]): AccountLogin =
      accounts.loginReplacing(users, login, password, derived, previous)
  }

  private def rejected(code: String)(body: => Any): Unit = assertEquals(intercept[AccountFailure](body).code, code)

  rowsCase("BG specified: password login creates a distinct durable browser-only credential") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val session = accounts.login(users, "alice", "synthetic-account-password")
      assertEquals(accounts.browser(users, session.secret), Some(session.credential))
      assertEquals(accounts.bearer(users, session.secret), None)
      assertEquals(session.credential.userId, "alice")
      assert(session.credential.browser)
      assert(!session.toString.contains(session.secret))
      accounts.reconcile(users)
      val restarted = new Accounts(repository)
      assertEquals(restarted.browser(users, session.secret), Some(session.credential))
      assertEquals(repository.session(session.credential.digest).get.passwordIdentity, Secrets.digest(passwordHash))
    }
  }

  rowsCase("BG specified: logout revokes a copied session without revoking API credentials or other sessions") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val first = accounts.login(users, "alice", "synthetic-account-password")
      val second = accounts.login(users, "alice", "synthetic-account-password")
      val issued = accounts.issue(users, first.credential, "Synthetic client")
      accounts.logout(users, first.secret)
      assertEquals(accounts.browser(users, first.secret), None)
      assert(accounts.browser(users, second.secret).nonEmpty)
      assert(accounts.bearer(users, issued.secret).nonEmpty)
      rejected("unauthorized")(accounts.issue(users, first.credential, "Stale session"))
      rejected("unauthorized")(accounts.logout(users, first.secret))
    }
  }

  rowsCase("BG specified: atomic cross-account login replaces only the presented valid session") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val alice = accounts.login(users, "alice", "synthetic-account-password")
      val independent = accounts.login(users, "alice", "synthetic-account-password")
      val bearer = accounts.issue(users, alice.credential, "Alice client")
      val bob = accounts.loginReplacing(users, "bob", "synthetic-account-password", Some(alice.secret))
      assertEquals(bob.replaced, Some(alice.credential))
      assertEquals(bob.session.credential.userId, "bob")
      assertEquals(accounts.browser(users, alice.secret), None)
      assert(accounts.browser(users, bob.session.secret).nonEmpty)
      assert(accounts.browser(users, independent.secret).nonEmpty)
      assert(accounts.bearer(users, bearer.secret).nonEmpty)
      assert(!bob.toString.contains(bob.session.secret))
    }
  }

  rowsCase("BG specified: failed replacement preserves the old session and stale cookies cannot block password login") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val alice = accounts.login(users, "alice", "synthetic-account-password")
      rejected("unauthorized")(accounts.loginReplacing(users, "bob", "wrong", Some(alice.secret)))
      assertEquals(accounts.browser(users, alice.secret), Some(alice.credential))
      val bob = accounts.loginReplacing(users, "bob", "synthetic-account-password", Some("stale-cookie"))
      assertEquals(bob.replaced, None)
      assert(accounts.browser(users, alice.secret).nonEmpty)
      assert(accounts.browser(users, bob.session.secret).nonEmpty)
    }
  }

  rowsCase("BG specified: session validity has no idle or absolute clock boundary") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val session = accounts.login(users, "alice", "synthetic-account-password")
      assert(accounts.browser(users, session.secret).nonEmpty)
      val future = new Accounts(repository, java.time.Clock.fixed(Instant.parse("2999-01-01T00:00:00Z"), java.time.ZoneOffset.UTC))
      assertEquals(future.browser(users, session.secret), Some(session.credential))
    }
  }

  rowsCase("BG specified: only human passwords log in, malformed and wrong credentials fail without state") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      Vector(("alice", "wrong"), ("missing", "synthetic-account-password"), ("agent", "synthetic-account-password")).foreach { case (login, password) =>
        rejected("unauthorized")(accounts.login(users, login, password))
      }
      rejected("invalid")(accounts.login(users, "alice", "x" * 1025))
      assertEquals(repository.sessions, Vector.empty)
      rejected("config")(accounts.reconcile(users :+ users.head))
    }
  }

  rowsCase("BG specified: owner removal disable and password replacement permanently invalidate sessions") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      Vector("removed", "disabled", "password").foreach { mode =>
        val session = accounts.login(users, "alice", "synthetic-account-password")
        val changed = mode match {
          case "removed" => users.filterNot(_.id == "alice")
          case "disabled" => users.map(u => if (u.id == "alice") u.copy(enabled = false) else u)
          case _ => users.map(u => if (u.id == "alice") u.copy(passwordHash = Some(Password.hash("changed-synthetic".toCharArray))) else u)
        }
        accounts.reconcile(changed)
        assertEquals(accounts.browser(changed, session.secret), None)
        accounts.reconcile(users)
        assertEquals(accounts.browser(users, session.secret), None)
      }
    }
  }

  rowsCase("BG specified: issued bearer tokens persist, are owner-scoped, and cannot mint tokens") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val session = accounts.login(users, "alice", "synthetic-account-password")
      val bob = accounts.login(users, "bob", "synthetic-account-password")
      val issued = accounts.issue(users, session.credential, "Synthetic client")
      assertEquals(issued.token.source, "issued")
      assertEquals(issued.token.scopes, Vector("api"))
      assert(!issued.toString.contains(issued.secret))
      assertEquals(accounts.browser(users, issued.secret), None)
      val bearer = accounts.bearer(users, issued.secret).get
      assert(!bearer.browser)
      assert(accounts.live(users, bearer.userId, bearer.tokenId, bearer.digest))
      assert(!accounts.live(users, "bob", bearer.tokenId, bearer.digest))
      rejected("forbidden")(accounts.issue(users, bearer, "Escalation"))
      rejected("not-found")(accounts.revoke(users, bob.credential, issued.token.id))
      accounts.reconcile(users)
      assert(new Accounts(repository).bearer(users, issued.secret).nonEmpty)
      accounts.revoke(users, session.credential, issued.token.id)
      assertEquals(accounts.bearer(users, issued.secret), None)
      assert(!accounts.live(users, bearer.userId, bearer.tokenId, bearer.digest))
      assert(accounts.tokens("alice").exists(t => t.id == issued.token.id && t.revoked))
      assertEquals(accounts.tokens("bob"), Vector.empty)
      assert(!AccountJson.issued(issued).noSpaces.contains(bearer.digest))
    }
  }

  rowsCase("BG specified: removed or disabled owners' issued tokens never revive after re-add") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val session = accounts.login(users, "alice", "synthetic-account-password")
      val issued = accounts.issue(users, session.credential, "Synthetic client")
      accounts.reconcile(users.filterNot(_.id == "alice"))
      accounts.reconcile(users)
      assertEquals(accounts.bearer(users, issued.secret), None)
    }
  }

  rowsCase("BG specified: account reconciliation also bounds retained revoked metadata") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val session = accounts.login(users, "alice", "synthetic-account-password")
      val old = (1 to Accounts.maximumRetainedRevoked).map(n => accounts.issue(users, session.credential, s"Old $n"))
      old.foreach(issued => accounts.revoke(users, session.credential, issued.token.id))
      (1 to Accounts.maximumActiveTokens).foreach(n => accounts.issue(users, session.credential, s"Current $n"))
      accounts.reconcile(users.filterNot(_.id == "alice"))
      assertEquals(accounts.tokens("alice").count(_.revoked), Accounts.maximumRetainedRevoked)
    }
  }

  rowsCase("BG specified: reconciling an unchanged directory reads fingerprints only, without locks or writes") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val session = accounts.login(users, "alice", "synthetic-account-password")
      accounts.issue(users, session.credential, "Synthetic client")
      val withoutBob = users.filterNot(_.id == "bob")
      accounts.reconcile(withoutBob)
      val unchanged = new RecordingAccounts(repository)
      new Accounts(unchanged).reconcile(withoutBob)
      assertEquals(unchanged.calls.toVector, Vector("allUsers"))
      val changed = new RecordingAccounts(repository)
      new Accounts(changed).reconcile(users)
      assert(Vector("lockDirectory", "lockOwner", "putUser").forall(changed.calls.contains))
    }
  }

  rowsCase("BG specified: reconciliation leaves owners outside its scope untouched while targeted revocation reaches them") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val first = accounts.establish(merged, "carol", None).session
      val second = accounts.establish(merged, "carol", None).session
      val issued = accounts.issue(merged, first.credential, "Carol client")
      rejected("config")(accounts.reconcile(merged))
      accounts.reconcile(users.filterNot(_.id == "alice"))
      assertEquals(repository.user("carol"), None)
      assertEquals(accounts.browser(users, first.secret), None)
      assertEquals(accounts.browser(merged, first.secret), Some(first.credential))
      assert(accounts.bearer(merged, issued.secret).nonEmpty)
      accounts.revokeSessions("carol", Some(second.credential))
      assertEquals(accounts.browser(merged, first.secret), None)
      assertEquals(accounts.browser(merged, second.secret), Some(second.credential))
      accounts.revokeTokens("carol")
      assertEquals(accounts.bearer(merged, issued.secret), None)
    }
  }

  rowsCase("BG specified: establish has password-login session semantics and declarative login never selects an imperative entry") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      rejected("unauthorized")(accounts.login(merged, "carol", "synthetic-account-password"))
      rejected("unauthorized")(accounts.loginReplacing(merged, "carol", "synthetic-account-password", None))
      Vector("agent", "missing").foreach(id => rejected("unauthorized")(accounts.establish(merged, id, None)))
      val alice = accounts.establish(merged, "alice", None)
      assertEquals(alice.replaced, None)
      assertEquals(accounts.browser(merged, alice.session.secret), Some(alice.session.credential))
      assertEquals(accounts.bearer(merged, alice.session.secret), None)
      assertEquals(repository.session(alice.session.credential.digest).get.passwordIdentity, Secrets.digest(passwordHash))
      val carol = accounts.establish(merged, "carol", Some(alice.session.secret))
      assertEquals(carol.replaced, Some(alice.session.credential))
      assertEquals(carol.session.credential.userId, "carol")
      assertEquals(accounts.browser(merged, alice.session.secret), None)
      accounts.logout(merged, carol.session.secret)
      assertEquals(accounts.browser(merged, carol.session.secret), None)
    }
  }

  rowsCase("BG specified: active issued tokens have a bounded per-owner limit") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val session = accounts.login(users, "alice", "synthetic-account-password")
      val issued = (1 to Accounts.maximumActiveTokens).map(n => accounts.issue(users, session.credential, s"Client $n"))
      rejected("invalid")(accounts.issue(users, session.credential, "Overflow"))
      accounts.revoke(users, session.credential, issued.head.token.id)
      accounts.issue(users, session.credential, "Replacement")
      assertEquals(accounts.tokens("alice").count(!_.revoked), Accounts.maximumActiveTokens)
    }
  }

  rowsCase("BG specified: the store keeps a session unique by digest and id and a token by id and digest, and refuses what its tables refuse") { withRepository =>
    val digest = Secrets.digest("synthetic-row")
    val other = Secrets.digest("synthetic-other-row")
    val session = StoredSession("session-synthetic", "alice", digest, Secrets.digest(passwordHash), None)
    val token = StoredToken("issued-synthetic", "alice", digest, "Synthetic client", Instant.parse("2026-01-01T00:00:00Z"), false, AccountScopes.Api, false)
    withRepository { repository =>
      // What is not stored stays absent, and nothing else changes.
      repository.revokeToken(token.id)
      repository.deleteToken(token.id)
      repository.deleteSession(digest)
      assertEquals((repository.sessions, repository.allTokens), (Vector.empty, Vector.empty))
      repository.insertSession(session)
      repository.insertToken(token)
      assertEquals((repository.session(digest), repository.token(token.id), repository.tokenByDigest(digest)), (Some(session), Some(token), Some(token)))
    }
    // Each refusal in a transaction of its own: a database ends the transaction of a refused statement.
    Vector[(String, AccountRepository => Unit)](
      "a second session under a stored digest" -> (repository => { repository.insertSession(session); repository.insertSession(session.copy(id = "session-other")) }),
      "a second session under a stored id" -> (repository => { repository.insertSession(session); repository.insertSession(session.copy(digest = other)) }),
      "a session digest that is not lower-case hexadecimal" -> (_.insertSession(session.copy(digest = digest.toUpperCase))),
      "a password identity that is not a digest" -> (_.insertSession(session.copy(passwordIdentity = "synthetic"))),
      "a second token under a stored id" -> (repository => { repository.insertToken(token); repository.insertToken(token.copy(digest = other)) }),
      "a second token under a stored digest" -> (repository => { repository.insertToken(token); repository.insertToken(token.copy(id = "issued-other")) }),
      "a token digest that is too short" -> (_.insertToken(token.copy(digest = digest.dropRight(1)))),
      "a fingerprint that is not a digest" -> (_.putUser(StoredUser("dave", "synthetic", true))),
      "U+0000 in a text to store" -> (_.insertToken(token.copy(name = "Synthetic\u0000client"))),
      "U+0000 in a text to look up" -> (_.tokens("ali\u0000ce")),
      "U+0000 in the id of an owner to lock" -> (_.lockOwner("ali\u0000ce"))
    ).foreach { case (refusal, write) =>
      withRepository { repository =>
        val fault = Try(write(repository)).failed.toOption.getOrElse(fail(s"the store accepted $refusal"))
        assert(!fault.isInstanceOf[AccountFailure], s"$refusal is a fault of the store, not a refusal of the account logic")
      }
    }
  }

  /** Creation times as PostgreSQL writes them, each to the microsecond, which is what it keeps: by one calendar at
    * every date, the Gregorian one, which is `Instant`'s too. The first instant of the year 1; an instant of the year
    * 1000; the last microsecond of 4 October 1582 and of 14 October 1582, and the first instant of 15 October 1582; an
    * instant of now. `java.util`'s calendar, by which `java.sql.Timestamp` takes a date, is the Julian one before
    * 15 October 1582, the day that follows 4 October in it: a reader of a row that goes through it takes each of the
    * first four for another instant, days away. */
  private val CreationTimes = Vector("0001-01-01T00:00:00Z", "1000-06-15T12:34:56.789012Z", "1582-10-04T23:59:59.999999Z", "1582-10-14T23:59:59.999999Z",
    "1582-10-15T00:00:00Z", "2026-12-03T18:07:19.123456Z").map(Instant.parse)

  rowsCase("a token is read back with the creation time it was given, to the microsecond and at any date: the first instant of the year 1, the year 1000, either side of 15 October 1582, where a calendar changes, and now; the listing of its owner's tokens says that instant, and every read of the rows answers it") { withRepository =>
    withRepository { repository =>
      val session = new Accounts(repository).login(users, "alice", "synthetic-account-password")
      // The creation time of an issued token is the instant of the clock the account logic is given, on every store.
      val issued = CreationTimes.map(at => new Accounts(repository, java.time.Clock.fixed(at, java.time.ZoneOffset.UTC)).issue(users, session.credential, s"Created at $at"))
      val (ids, digests) = (issued.map(_.token.id), issued.map(token => Secrets.digest(token.secret)))
      val listed = new Accounts(repository).tokens("alice").map(token => token.id -> token.createdAt).toMap
      val (ofOwner, ofAll) = (repository.tokens("alice").map(row => row.id -> row.createdAt).toMap, repository.allTokens.map(row => row.id -> row.createdAt).toMap)
      def text(at: Option[Instant]): String = at.fold("no row")(_.toString)
      // Each way of asking, and what it answers for the tokens in the order they were issued in.
      val answered = Vector[(String, Vector[String])](
        "the issue" -> issued.map(_.token.createdAt.getOrElse("no creation time")),
        "the listing of the owner's tokens" -> ids.map(id => listed.get(id).fold("not listed")(_.getOrElse("no creation time"))),
        "the rows of the owner" -> ids.map(id => text(ofOwner.get(id))),
        "the rows of all" -> ids.map(id => text(ofAll.get(id))),
        "the row by its id" -> ids.map(id => text(repository.token(id).map(_.createdAt))),
        "the row by its digest" -> digests.map(digest => text(repository.tokenByDigest(digest).map(_.createdAt))),
        "the row by its digest, pinned" -> digests.map(digest => text(repository.pinToken(digest).map(_.createdAt))))
      val differing = for { (way, answers) <- answered; (at, answer) <- CreationTimes.zip(answers) if answer != at.toString } yield s"$way: $answer for the token created at $at"
      assertEquals(differing, Vector.empty)
    }
  }
}

final class MemoryAccountSuite extends AccountContract(Repo.Dummy)

private[auth] final class MemoryRepositoryFixture(users: Vector[AccountUser]) extends RepositoryFixture {
  def apply(body: AccountRepository => Unit): Unit = {
    val repository = new MemoryAccounts
    new Accounts(repository).reconcile(users)
    body(repository)
  }
}

/** Records repository calls so a contract can assert that an operation takes no locks and writes nothing; `locked`
  * are the owners whose exclusion was taken, in the order of the calls. */
private final class RecordingAccounts(underlying: AccountRepository) extends AccountRepository {
  val calls = mutable.ArrayBuffer.empty[String]
  val locked = mutable.ArrayBuffer.empty[String]
  private def record[A](name: String)(value: => A): A = { calls += name; value }
  def lockDirectory(): Unit = record("lockDirectory")(underlying.lockDirectory())
  def lockOwner(owner: String): Unit = record("lockOwner") { locked += owner; underlying.lockOwner(owner) }
  def pinSession(digest: String): Option[StoredSession] = record("pinSession")(underlying.pinSession(digest))
  def pinToken(digest: String): Option[StoredToken] = record("pinToken")(underlying.pinToken(digest))
  def updateToken(id: String, digest: String, name: String, scopes: Vector[String]): Unit = record("updateToken")(underlying.updateToken(id, digest, name, scopes))
  def now: Instant = record("now")(underlying.now)
  def allUsers: Vector[StoredUser] = record("allUsers")(underlying.allUsers)
  def user(owner: String): Option[StoredUser] = record("user")(underlying.user(owner))
  def putUser(row: StoredUser): Unit = record("putUser")(underlying.putUser(row))
  def sessions: Vector[StoredSession] = record("sessions")(underlying.sessions)
  def ownerSessions(owner: String): Vector[StoredSession] = record("ownerSessions")(underlying.ownerSessions(owner))
  def session(digest: String): Option[StoredSession] = record("session")(underlying.session(digest))
  def insertSession(row: StoredSession): Unit = record("insertSession")(underlying.insertSession(row))
  def deleteSession(digest: String): Boolean = record("deleteSession")(underlying.deleteSession(digest))
  def allTokens: Vector[StoredToken] = record("allTokens")(underlying.allTokens)
  def tokenByDigest(digest: String): Option[StoredToken] = record("tokenByDigest")(underlying.tokenByDigest(digest))
  def token(id: String): Option[StoredToken] = record("token")(underlying.token(id))
  def tokens(owner: String): Vector[StoredToken] = record("tokens")(underlying.tokens(owner))
  def insertToken(row: StoredToken): Unit = record("insertToken")(underlying.insertToken(row))
  def revokeToken(id: String): Unit = record("revokeToken")(underlying.revokeToken(id))
  def deleteToken(id: String): Unit = record("deleteToken")(underlying.deleteToken(id))
}
