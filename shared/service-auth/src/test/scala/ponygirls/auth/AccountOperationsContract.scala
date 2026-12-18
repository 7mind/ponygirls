package ponygirls.auth

import java.time.{Clock, Instant, ZoneId, ZoneOffset}
import ponygirls.testkit.BackendSpec
import scala.collection.mutable

/** The operations and the hook that the account library gained for a service that keeps its own credential boundary
  * and runs the units of work itself (design `docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md`,
  * slice L2; the numbers are those of its section 7.3), as cases of [[AccountContract]]: stated once, over the rows
  * of one unit of work, and run on every store the contract runs on. What needs units side by side is in the stores'
  * race suites; what needs a unit that ends (an effect that throws) and the stores' own views is in
  * [[AccountStorageContract]]. */
trait AccountOperationsContract extends BackendSpec { self: AccountContract =>

  private val Secret = "synthetic-account-password"
  private lazy val hash: String = users.flatMap(_.passwordHash).head
  /** The check of the password, made before any case's unit of work (owner decision Q266). */
  private lazy val verified: Derived = DerivedBefore.signIn(Secret, hash)
  protected final def prepareOperations(): Unit = {
    verified
    ()
  }
  private def rejected(code: String)(body: => Any): Unit = assertEquals(intercept[AccountFailure](body).code, code)
  private val At = Instant.parse("2026-01-01T00:00:00Z")
  private final class Moving(var now: Instant) extends Clock {
    def getZone: ZoneId = ZoneOffset.UTC
    override def withZone(zone: ZoneId): Clock = this
    def instant(): Instant = now
  }
  /** The calls that write a row. */
  private val Writes = Set("putUser", "insertSession", "deleteSession", "insertToken", "revokeToken", "deleteToken", "updateToken")
  /** The account logic over the rows with every call of the rows and every effect told to the service in one log, in
    * their order. */
  private final class Recorded(repository: AccountRepository, rules: AccountRules, clock: Clock) {
    val rows = new RecordingAccounts(repository)
    val accounts = new Accounts(rows, clock, rules, new AccountEffects {
      def installing(): Unit = rows.calls += "installing"
      def sessionEnded(owner: String, sessionId: String): Unit = rows.calls += s"sessionEnded:$owner:$sessionId"
    })
    def log: Vector[String] = rows.calls.toVector
    def locked: Vector[String] = rows.locked.toVector
    def ended: Vector[String] = log.filter(_.startsWith("sessionEnded:"))
    def clear(): Unit = { rows.calls.clear(); rows.locked.clear() }
    /** `work`, and what it logged. */
    def during(work: => Any): Vector[String] = { clear(); work; log }
  }
  private def recorded(repository: AccountRepository, rules: AccountRules = AccountRules.standard): Recorded = new Recorded(repository, rules, Clock.systemUTC())
  private def signIn(repository: AccountRepository, login: String): AccountSession = new Accounts(repository).login(users, login, Secret, verified)
  /** A session stored as given: no operation of the port gives a session an end, or makes one for an owner outside
    * the directory. */
  private def stored(repository: AccountRepository, name: String, owner: String, identity: String, end: Option[Instant]): AccountCredential = {
    val row = StoredSession(s"session-$name", owner, Secrets.digest(s"synthetic-session-$name"), identity, end)
    repository.insertSession(row)
    AccountCredential(owner, "human", row.id, row.digest, true)
  }
  private def state(repository: AccountRepository): (Vector[StoredUser], Vector[StoredSession], Vector[StoredToken]) =
    (repository.allUsers.sortBy(_.id), repository.sessions.sortBy(_.digest), repository.allTokens.sortBy(_.id))
  private def managed(id: String, owner: String, digest: String): ManagedToken = ManagedToken(id, owner, digest, s"Managed $id", Vector("api"))
  private val sweeping = AccountRules.standard.copy(installation = AccountInstallation.Sweeping)

  rowsCase("8, the managed part of an installation: it adds a listed token, writes a changed one again with its creation time kept, makes a revoked one active, removes one the list no longer has and keeps a name as given; issued tokens stay, a list that is installed is not written and no owner is held for it") { withRepository =>
    withRepository { repository =>
      val clock = new Moving(At)
      val unit = new Recorded(repository, AccountRules.standard, clock)
      import unit.accounts
      val session = signIn(repository, "alice")
      val issued = new Accounts(repository).issue(users, session.credential, "Issued client")
      val issuedRow = repository.token(issued.token.id)
      val (first, second, other) = (Secrets.generate(), Secrets.generate(), Secrets.generate())
      // A name that the rule of an issued token's name refuses: a control character, 207 characters; and no name.
      val asGiven = "a\tname " + "x" * 200
      def install(list: ManagedToken*): Unit = { unit.clear(); accounts.install(users, None, Some(list.toVector), false) }
      val ofBob = ManagedToken("cfg-b", "bob", Secrets.digest(other), "", Vector("api"))
      install(ManagedToken("cfg-a", "alice", Secrets.digest(first), asGiven, Vector("read", "raw")), ofBob)
      assertEquals(repository.token("cfg-a"), Some(StoredToken("cfg-a", "alice", Secrets.digest(first), asGiven, At, false, Vector("read", "raw"), true)))
      assertEquals(repository.token("cfg-b"), Some(StoredToken("cfg-b", "bob", Secrets.digest(other), "", At, false, Vector("api"), true)))
      assertEquals(unit.locked, Vector("alice", "bob"), "the owners whose rows are written, through one call of the lock order")
      assertEquals(accounts.grant(users, first), Some(AccountGrant(AccountCredential("alice", "human", "cfg-a", Secrets.digest(first), false), Vector("read", "raw"), true)))
      assertEquals(accounts.tokens("alice").map(token => token.id -> token.source).toSet, Set("cfg-a" -> "configured", issued.token.id -> "issued"))
      rejected("forbidden")(accounts.revoke(users, session.credential, "cfg-a"))
      // The list as installed: one read of the tokens under the directory's exclusion, no owner held, nothing written.
      clock.now = At.plusSeconds(86400)
      install(ManagedToken("cfg-a", "alice", Secrets.digest(first), asGiven, Vector("read", "raw")), ofBob)
      assertEquals(unit.log, Vector("lockDirectory", "allUsers", "allTokens", "installing"))
      // A rotation: another secret, name and list of scopes. The creation time is the first installation's, and only
      // the owner of the row that changes is held.
      install(ManagedToken("cfg-a", "alice", Secrets.digest(second), "Renamed", Vector("raw")), ofBob)
      assertEquals(repository.token("cfg-a"), Some(StoredToken("cfg-a", "alice", Secrets.digest(second), "Renamed", At, false, Vector("raw"), true)))
      assertEquals(unit.locked, Vector("alice"))
      assertEquals((accounts.bearer(users, first), accounts.bearer(users, second).map(_.tokenId), repository.tokenByDigest(Secrets.digest(first))), (None, Some("cfg-a"), None))
      // A managed row that is revoked (no operation revokes one: a row carried from another store) is active again.
      repository.revokeToken("cfg-b")
      assertEquals(accounts.bearer(users, other), None)
      install(ManagedToken("cfg-a", "alice", Secrets.digest(second), "Renamed", Vector("raw")), ofBob)
      assertEquals(repository.token("cfg-b"), Some(StoredToken("cfg-b", "bob", Secrets.digest(other), "", At, false, Vector("api"), true)))
      assertEquals((unit.locked, accounts.bearer(users, other).map(_.tokenId)), (Vector("bob"), Some("cfg-b")))
      // A token the list no longer has is removed; the issued token is as it was through all of it.
      install(ManagedToken("cfg-a", "alice", Secrets.digest(second), "Renamed", Vector("raw")))
      assertEquals((repository.token("cfg-b"), repository.tokens("bob"), accounts.bearer(users, other)), (None, Vector.empty, None))
      assertEquals(repository.token(issued.token.id), issuedRow)
      // An installation that manages no token in the store reads and writes none: the managed row stays.
      assertEquals(unit.during(accounts.install(users, None, None, false)), Vector("allUsers", "installing"))
      assertEquals(repository.token("cfg-a").map(_.managed), Some(true))
      // The empty list removes every managed row and no issued one.
      install()
      assertEquals(repository.allTokens, issuedRow.toVector)
    }
  }

  rowsCase("8, the managed part refuses, before it writes anything and before the service is told: a listed id under another owner, managed or issued; a listed id of an issued token; a listed digest that a row of another id holds, issued or managed (a moved and a swapped secret); the list's own duplicates; a listed token that no row can hold") { withRepository =>
    withRepository { repository =>
      val unit = recorded(repository)
      import unit.accounts
      val session = signIn(repository, "alice")
      val issued = new Accounts(repository).issue(users, session.credential, "Issued client")
      val issuedDigest = repository.token(issued.token.id).get.digest
      val (a, b, c) = (Secrets.digest("synthetic-managed-a"), Secrets.digest("synthetic-managed-b"), Secrets.digest("synthetic-managed-c"))
      val installed = Vector(managed("cfg-a", "alice", a), managed("cfg-b", "bob", b))
      accounts.install(users, None, Some(installed), false)
      val before = state(repository)
      def refused(what: String)(list: ManagedToken*): Vector[String] = {
        unit.clear()
        assertEquals(intercept[AccountFailure](accounts.install(users, None, Some(list.toVector), false)).code, "config", what)
        assertEquals(unit.log.filter(call => Writes(call) || call == "installing"), Vector.empty, what)
        assertEquals(state(repository), before, what)
        unit.log
      }
      refused("a listed id that a managed row of another owner holds")(managed("cfg-a", "bob", a), installed(1))
      refused("a listed id that an issued row of another owner holds")(installed(0), installed(1), managed(issued.token.id, "bob", c))
      refused("a listed id that an issued token of the same owner holds")(installed(0), installed(1), managed(issued.token.id, "alice", c))
      refused("a listed digest that an issued token holds")(installed(0), installed(1), managed("cfg-c", "alice", issuedDigest))
      refused("a moved secret: a listed digest that a managed row holds which this installation would remove")(managed("cfg-c", "alice", a), installed(1))
      refused("a swapped secret: listed digests that managed rows hold which this installation would write again")(managed("cfg-a", "alice", b), managed("cfg-b", "bob", a))
      refused("two of the list with one id")(installed(0), managed("cfg-a", "alice", c), installed(1))
      refused("two of the list with one digest")(installed(0), installed(1), managed("cfg-c", "alice", c), managed("cfg-d", "bob", c))
      // What no row can hold is refused before anything is read.
      val odd = managed("cfg-c", "alice", c)
      Vector("an empty id" -> odd.copy(id = ""), "an empty owner" -> odd.copy(owner = ""), "a digest that is none" -> odd.copy(digest = "not-a-digest"),
        "no scope" -> odd.copy(scopes = Vector.empty), "a scope twice" -> odd.copy(scopes = Vector("read", "read")), "U+0000 in a name" -> odd.copy(name = "nul\u0000")).foreach { (what, token) =>
        assertEquals(refused(what)(installed(0), installed(1), token), Vector.empty, what)
      }
      // The same list without what was refused is installed.
      accounts.install(users, None, Some(installed :+ odd), false)
      assertEquals(repository.token("cfg-c").map(row => (row.owner, row.digest, row.managed)), Some(("alice", c, true)))
    }
  }

  rowsCase("8, the limit over both kinds at an installation: an owner whose issued tokens that are not revoked and listed tokens together exceed 100 refuses it, before any write; a revoked issued token does not count") { withRepository =>
    withRepository { repository =>
      val unit = recorded(repository)
      import unit.accounts
      (1 to 99).foreach(n => repository.insertToken(StoredToken(f"issued-$n%03d", "bob", Secrets.digest(s"synthetic-issued-$n"), s"Issued $n", At, false, AccountScopes.Api, false)))
      val listed = (1 to 2).map(n => managed(s"cfg-$n", "bob", Secrets.digest(s"synthetic-managed-$n"))).toVector
      val before = state(repository)
      unit.clear()
      rejected("config")(accounts.install(users, None, Some(listed), false))
      assertEquals((unit.log.filter(call => Writes(call) || call == "installing"), state(repository)), (Vector.empty, before))
      accounts.install(users, None, Some(listed.take(1)), false)
      assertEquals(repository.tokens("bob").count(!_.revoked), 100)
      rejected("config")(accounts.install(users, None, Some(listed), false))
      repository.revokeToken("issued-001")
      accounts.install(users, None, Some(listed), false)
      assertEquals(repository.tokens("bob").count(row => !row.revoked), 100)
      assertEquals(repository.tokens("bob").count(_.managed), 2)
    }
  }

  rowsCase("9, pin: it answers whether the credential is live and takes the credential's own exclusion and no other; endSession ends a session by its credential under that exclusion alone, and tells the service") { withRepository =>
    withRepository { repository =>
      val unit = recorded(repository)
      import unit.accounts
      val (session, second) = (signIn(repository, "alice").credential, signIn(repository, "alice").credential)
      val token = new Accounts(repository).issue(users, session, "Pinned client")
      val bearer = accounts.bearer(users, token.secret).getOrElse(fail("the token does not authenticate"))
      // A session: its row for writing, the owner's fingerprint, and neither the owner's nor the directory's exclusion.
      assertEquals((unit.during(assert(accounts.pin(users, session))), unit.locked), (Vector("pinSession", "user"), Vector.empty))
      assertEquals(unit.during(assert(accounts.pin(users, bearer))), Vector("pinToken", "user"))
      // Not the credential of the row under its digest: another id, another owner, the other kind.
      assert(!accounts.pin(users, session.copy(tokenId = second.tokenId)))
      assert(!accounts.pin(users, session.copy(userId = "bob")))
      assert(!accounts.pin(users, session.copy(browser = false)))
      assert(!accounts.pin(users, bearer.copy(browser = true)))
      assert(!accounts.pin(users, bearer.copy(tokenId = "issued-other")))
      // A session past its end, and a token that is revoked or whose owner is not eligible, are not live.
      val past = stored(repository, "past", "alice", Secrets.digest(hash), Some(repository.now.minusSeconds(3600)))
      assert(!accounts.pin(users, past))
      assert(!accounts.pin(users.map(user => if (user.id == "alice") user.copy(enabled = false) else user), bearer))
      // endSession: a bearer's credential is forbidden; a session that is not live is unauthorized and stays.
      rejected("forbidden")(accounts.endSession(users, bearer))
      rejected("unauthorized")(accounts.endSession(users, past))
      rejected("unauthorized")(accounts.endSession(users, session.copy(tokenId = second.tokenId)))
      assert(repository.session(past.digest).nonEmpty && repository.session(session.digest).nonEmpty)
      // It pins, judges and removes: the session's row and the fingerprint, no owner's exclusion; the service is told.
      assertEquals(unit.during(accounts.endSession(users, session)), Vector("pinSession", "user", "deleteSession", s"sessionEnded:alice:${session.tokenId}"))
      assertEquals(unit.locked, Vector.empty)
      assertEquals((repository.session(session.digest), accounts.pin(users, session)), (None, false))
      // Ended once: the second sign-out by the credential removes nothing and tells nothing.
      unit.clear()
      rejected("unauthorized")(accounts.endSession(users, session))
      assertEquals(unit.ended, Vector.empty)
      // Another credential of the owner is as it was, and so is the token.
      assert(accounts.pin(users, second) && accounts.pin(users, bearer))
      accounts.revoke(users, second, token.token.id)
      assert(!accounts.pin(users, bearer))
    }
  }

  rowsCase("10, live and grant: live judges a credential by its kind; grant answers a bearer's credential with its token's scopes and whether configuration manages it, by the secret and by the credential, from the one row bearer reads") { withRepository =>
    withRepository { repository =>
      val rules = AccountRules.standard.copy(scopes = _.forall(Set("read", "raw")))
      val unit = recorded(repository, rules)
      import unit.accounts
      val session = signIn(repository, "alice").credential
      val issued = accounts.issue(users, session, "Scoped", Vector("raw", "read"))
      val bearer = accounts.bearer(users, issued.secret).getOrElse(fail("the token does not authenticate"))
      assertEquals(bearer, AccountCredential("alice", "human", issued.token.id, Secrets.digest(issued.secret), false))
      val grant = AccountGrant(bearer, Vector("raw", "read"), false)
      assertEquals(unit.during(assertEquals(accounts.grant(users, issued.secret), Some(grant))), Vector("tokenByDigest", "user"))
      assertEquals(unit.during(assertEquals(accounts.grant(users, bearer), Some(grant))), Vector("tokenByDigest", "user"))
      // A managed row answers that configuration manages it.
      val secret = Secrets.generate()
      repository.insertToken(StoredToken("cfg-a", "alice", Secrets.digest(secret), "Managed", At, false, Vector("read"), true))
      assertEquals(accounts.grant(users, secret).map(found => (found.credential.tokenId, found.scopes, found.managed)), Some(("cfg-a", Vector("read"), true)))
      // No grant: a session's secret or credential, a value outside the admitted form, another id or owner under the digest.
      val browser = signIn(repository, "alice")
      assertEquals((accounts.grant(users, browser.secret), accounts.grant(users, session), accounts.grant(users, "not-a-canonical-secret")), (None, None, None))
      assertEquals((accounts.grant(users, bearer.copy(tokenId = "issued-other")), accounts.grant(users, bearer.copy(userId = "bob")), accounts.grant(users, bearer.copy(browser = true))), (None, None, None))
      // live, by the kind the credential says: one read of the one row.
      assertEquals(unit.during(assert(accounts.live(users, session))), Vector("session", "user"))
      assertEquals(unit.during(assert(accounts.live(users, bearer))), Vector("tokenByDigest", "user"))
      assert(!accounts.live(users, session.copy(browser = false)) && !accounts.live(users, bearer.copy(browser = true)))
      assert(!accounts.live(users, session.copy(tokenId = "session-other")) && !accounts.live(users, bearer.copy(userId = "bob")))
      // Revoked: neither live nor granted.
      accounts.revoke(users, session, issued.token.id)
      assertEquals((accounts.live(users, bearer), accounts.grant(users, bearer), accounts.grant(users, issued.secret)), (false, None, None))
      // Under Gated the owner's fingerprint is not asked for a token.
      val gated = recorded(repository, rules.copy(ownerTokens = OwnerTokens.Gated))
      assertEquals(gated.during(assert(gated.accounts.grant(users, secret).nonEmpty)), Vector("tokenByDigest"))
    }
  }

  rowsCase("11, the sweeping installation: it ends the sessions past their end, those whose password identity is not their owner's, those of an owner outside the merged directory and, while the imperative accounts are off, those of every imperative account; it keeps the session of an active imperative account while they are on and a declared user's live session; one owner set") { withRepository =>
    withRepository { repository =>
      val unit = recorded(repository, sweeping)
      import unit.accounts
      // An active imperative account, and an owner that no directory has: names that no fingerprint row holds.
      val carolHash = Password.dummyHash
      val carol = AccountUser("imogen", "human", "Imogen", Some("imogen"), Some(carolHash), true, AccountOrigin.Imperative)
      /** The declared scope as the store has it: the declared users and every owner with a fingerprint row. */
      val scope = (users.map(_.id) ++ repository.allUsers.map(_.id)).distinct.sorted
      assert(!scope.contains("imogen") && !scope.contains("olaf"), scope)
      val now = repository.now
      val live = signIn(repository, "alice").credential
      val ahead = stored(repository, "ahead", "bob", Secrets.digest(hash), Some(now.plusSeconds(3600)))
      val past = stored(repository, "past", "alice", Secrets.digest(hash), Some(now.minusSeconds(3600)))
      val stale = stored(repository, "stale", "bob", Secrets.digest("synthetic-other-password-hash"), None)
      val outside = stored(repository, "outside", "olaf", Secrets.digest(hash), None)
      val imperative = stored(repository, "imperative", "imogen", Secrets.digest(carolHash), None)
      def sessions: Set[String] = repository.sessions.map(_.id).toSet
      // The imperative accounts on: carol is in the merged directory.
      unit.clear()
      accounts.install(users, Some(users :+ carol), None, false)
      assertEquals(sessions, Set(live.tokenId, ahead.tokenId, imperative.tokenId))
      assertEquals(unit.ended.toSet, Set(past, stale, outside).map(session => s"sessionEnded:${session.userId}:${session.tokenId}"))
      // One call of the lock order: the owners of the sessions that end, those of the declared scope first; no other.
      assertEquals(unit.locked, Vector("alice", "bob", "olaf"))
      assertEquals(unit.log.count(_ == "installing"), 1)
      assert(unit.log.indexOf("installing") > unit.log.lastIndexOf("lockOwner") && unit.log.indexOf("installing") < unit.log.indexOf("deleteSession"), unit.log)
      // Nothing to end: the fingerprints and the sessions are read once each, the store's clock once for the sessions
      // that have an end, under the directory's exclusion; no owner is held and nothing is written.
      assertEquals(unit.during(accounts.install(users, Some(users :+ carol), None, false)), Vector("lockDirectory", "allUsers", "sessions", "now", "installing"))
      // The imperative accounts off: no imperative account is in the directory, and carol's session ends.
      unit.clear()
      accounts.install(users, Some(users), None, false)
      assertEquals((sessions, unit.ended, unit.locked), (Set(live.tokenId, ahead.tokenId), Vector(s"sessionEnded:imogen:${imperative.tokenId}"), Vector("imogen")))
      assert(accounts.live(users, live) && accounts.live(users, ahead))
      // With a changed fingerprint in the same installation: the scope is held, and after it the owner outside it.
      val again = stored(repository, "again", "imogen", Secrets.digest(carolHash), None)
      val renamed = users.map(user => if (user.id == "bob") user.copy(login = Some("robert")) else user)
      unit.clear()
      accounts.install(renamed, Some(renamed), None, false)
      assertEquals((unit.locked, unit.ended), (scope :+ "imogen", Vector(s"sessionEnded:imogen:${again.tokenId}")))
      assertEquals(sessions, Set(live.tokenId, ahead.tokenId), "a declared user's session outlives a change of the login alone")
      // An installation that sweeps is given the merged directory, and one that does not is given none.
      rejected("config")(accounts.reconcile(renamed))
      rejected("config")(accounts.install(renamed, Some(renamed.reverse), None, false))
      rejected("config")(new Accounts(repository).install(renamed, Some(renamed), None, false))
    }
  }

  rowsCase("12, the effects of an installation: installing is told once, after the owners' exclusion and before the first write, also by an installation that changes nothing, and not by one that is refused; sessionEnded once for each session the installation removes") { withRepository =>
    withRepository { repository =>
      val unit = recorded(repository)
      import unit.accounts
      val (first, second, kept) = (signIn(repository, "bob").credential, signIn(repository, "bob").credential, signIn(repository, "alice").credential)
      assertEquals(unit.during(accounts.reconcile(users)), Vector("allUsers", "installing"))
      unit.clear()
      rejected("config")(accounts.reconcile(users :+ users.head))
      assertEquals(unit.log, Vector.empty)
      // Bob leaves the directory: his sessions end.
      val log = unit.during(accounts.reconcile(users.filterNot(_.id == "bob")))
      assertEquals(log.count(_ == "installing"), 1)
      val told = log.indexOf("installing")
      assert(told > log.lastIndexOf("lockOwner") && log.contains("lockOwner"), log)
      assert(told < log.indexWhere(Writes), log)
      assertEquals(unit.ended.toSet, Set(first, second).map(session => s"sessionEnded:bob:${session.tokenId}"))
      assertEquals(unit.ended.size, 2)
      assertEquals(log.count(_ == "deleteSession"), 2)
      unit.ended.foreach(ended => assertEquals(log(log.indexOf(ended) - 1), "deleteSession", "the service is told when the row is removed"))
      assert(accounts.live(users, kept))
    }
  }

  rowsCase("12, sessionEnded is told once for each session a unit removes, whichever operation removes it: a sign-out by the secret and by the credential, a sign-in that replaces the presented session, a revocation; and by no operation that removes none") { withRepository =>
    withRepository { repository =>
      val unit = recorded(repository)
      import unit.accounts
      def ended(work: => Any): Vector[String] = { unit.clear(); work; unit.ended }
      def told(sessions: AccountCredential*): Vector[String] = sessions.toVector.map(session => s"sessionEnded:${session.userId}:${session.tokenId}")
      val bySecret = signIn(repository, "alice")
      assertEquals(ended(accounts.logout(users, bySecret.secret)), told(bySecret.credential))
      val byCredential = signIn(repository, "alice").credential
      assertEquals(ended(accounts.endSession(users, byCredential)), told(byCredential))
      // A sign-in replaces the presented session, of the same owner and of another one.
      val presented = signIn(repository, "alice")
      unit.clear()
      val replacing = accounts.loginReplacing(users, "bob", Secret, verified, Some(presented.secret))
      assertEquals((replacing.replaced, unit.ended), (Some(presented.credential), told(presented.credential)))
      unit.clear()
      val own = accounts.establish(users, "bob", Some(replacing.session.secret))
      assertEquals((own.replaced, unit.ended), (Some(replacing.session.credential), told(replacing.session.credential)))
      // A revocation: every session of the owner but the kept one; another owner's are not touched.
      val sessions = Vector.fill(3)(signIn(repository, "alice").credential)
      assertEquals(ended(accounts.revokeSessions("alice", Some(sessions(1)))).toSet, told(sessions(0), sessions(2)).toSet)
      assertEquals(unit.ended.size, 2)
      assert(accounts.live(users, sessions(1)) && accounts.live(users, own.session.credential))
      // Nothing is told by an operation that removes no session.
      assertEquals(ended {
        rejected("unauthorized")(accounts.logout(users, bySecret.secret))
        rejected("unauthorized")(accounts.endSession(users, byCredential))
        accounts.loginReplacing(users, "alice", Secret, verified, Some(bySecret.secret))
        accounts.loginReplacing(users, "alice", Secret, verified, None)
        accounts.revokeSessions("agent", None)
        val issued = accounts.issue(users, sessions(1), "Client")
        accounts.revoke(users, sessions(1), issued.token.id)
        accounts.revokeTokens("alice")
        accounts.pin(users, sessions(1))
      }, Vector.empty)
    }
  }

  /** The rows as a store whose units run side by side can show them to a unit: a session the unit has read is gone
    * when the unit comes to remove it, because another unit ended it by its credential in between (PostgreSQL's race
    * suite makes that happen between two connections). Here the fixture removes the session first, behind the
    * logic's back, so that the logic's own removal finds no row. */
  private final class Overtaken(underlying: AccountRepository, gone: String => Boolean) extends AccountRepository {
    export underlying.{deleteSession as _, *}
    def deleteSession(digest: String): Boolean = {
      if (gone(digest)) underlying.deleteSession(digest)
      underlying.deleteSession(digest)
    }
  }

  rowsCase("12, sessionEnded is told only for a session the unit removed: the removal answers whether it removed a row, and when a session the unit has read is gone at its removal a sign-out by the secret, a sign-in that replaces it, a revocation, an installation and the sweep answer as they do and tell nothing of it") { withRepository =>
    withRepository { repository =>
      // The rows' own answer: a row removed, the second time none, and none for a digest that never was stored.
      val plain = signIn(repository, "alice").credential
      assertEquals((repository.deleteSession(plain.digest), repository.session(plain.digest), repository.deleteSession(plain.digest)), (true, None, false))
      assertEquals(repository.deleteSession(Secrets.digest("synthetic-session-never-stored")), false)

      val gone = mutable.Set.empty[String]
      val told = mutable.ArrayBuffer.empty[String]
      def logic(rules: AccountRules): Accounts = new Accounts(new Overtaken(repository, gone), Clock.systemUTC(), rules, new AccountEffects {
        def installing(): Unit = ()
        def sessionEnded(owner: String, sessionId: String): Unit = told += s"$owner:$sessionId"
      })
      val accounts = logic(AccountRules.standard)
      def during(work: => Any): Vector[String] = { told.clear(); work; told.toVector }
      def of(sessions: AccountCredential*): Vector[String] = sessions.toVector.map(session => s"${session.userId}:${session.tokenId}")
      // A sign-out by the secret answers success: the session it was given is ended. It tells nothing.
      val bySecret = signIn(repository, "alice")
      gone += bySecret.credential.digest
      assertEquals((during(accounts.logout(users, bySecret.secret)), repository.session(bySecret.credential.digest)), (Vector.empty, None))
      // A sign-in answers the presented session as replaced: it was live when the unit judged it. It tells nothing.
      val presented = signIn(repository, "alice")
      gone += presented.credential.digest
      var signedIn = Option.empty[AccountLogin]
      assertEquals(during { signedIn = Some(accounts.loginReplacing(users, "bob", Secret, verified, Some(presented.secret))) }, Vector.empty)
      assertEquals((signedIn.flatMap(_.replaced), repository.session(presented.credential.digest)), (Some(presented.credential), None))
      // A revocation tells the sessions it removed, and not the one that was gone.
      val three = Vector.fill(3)(signIn(repository, "alice").credential)
      gone += three(1).digest
      assertEquals(during(accounts.revokeSessions("alice", None)).sorted, of(three(0), three(2)).sorted)
      assertEquals(repository.ownerSessions("alice"), Vector.empty)
      // An installation that removes an owner: of bob's two sessions one was gone.
      val ofBob = Vector(signedIn.get.session.credential, signIn(repository, "bob").credential)
      gone += ofBob(0).digest
      val remaining = users.filterNot(_.id == "bob")
      assertEquals(during(accounts.reconcile(remaining)), of(ofBob(1)))
      assertEquals(repository.ownerSessions("bob"), Vector.empty)
      // The sweep: of two sessions of an owner outside the directory one was gone.
      val outside = Vector("first", "second").map(name => stored(repository, s"overtaken-$name", "olaf", Secrets.digest(hash), None))
      gone += outside(0).digest
      assertEquals(during(logic(sweeping).install(remaining, Some(remaining), None, false)), of(outside(1)))
      assertEquals(repository.ownerSessions("olaf"), Vector.empty)
      // Without a session that was gone, each tells what it removed, once.
      val last = signIn(repository, "alice")
      assertEquals(during(accounts.logout(remaining, last.secret)), of(last.credential))
    }
  }

  // ---- for a service whose own account port runs the units and reconciles the declared directory in each (Manure's
  // `AuthTxn`, slice G3+) ----

  rowsCase("G3+, reconciled: it answers, by the one read a reconciliation begins with and without a lock or a write, whether the stored fingerprints are those of the directory: not after a user was removed or disabled or a hash replaced, and again once that directory was reconciled; what reconcile refuses of a directory it refuses") { withRepository =>
    withRepository { repository =>
      val unit = recorded(repository)
      import unit.accounts
      // The fixture reconciled `users`.
      assertEquals(unit.during(assert(accounts.reconciled(users))), Vector("allUsers"))
      val withoutBob = users.filterNot(_.id == "bob")
      val disabled = users.map(user => if (user.id == "bob") user.copy(enabled = false) else user)
      val replaced = users.map(user => if (user.id == "bob") user.copy(passwordHash = Some(Password.hash("synthetic-other-password".toCharArray))) else user)
      val before = state(repository)
      Vector(withoutBob, disabled, replaced).foreach(changed => assertEquals(unit.during(assert(!accounts.reconciled(changed))), Vector("allUsers")))
      assertEquals(state(repository), before)
      // It is true exactly when the reconciliation is the one read, and false exactly when it locks and writes.
      assertEquals(unit.during(accounts.reconcile(users)), Vector("allUsers", "installing"))
      assert(unit.during(accounts.reconcile(withoutBob)).exists(Writes))
      assert(accounts.reconciled(withoutBob) && !accounts.reconciled(users))
      // A fingerprint that is kept disabled for a removed user is the removed user's: the directory without it stays reconciled.
      assertEquals(repository.user("bob").map(_.enabled), Some(false))
      accounts.reconcile(users)
      assert(accounts.reconciled(users) && !accounts.reconciled(withoutBob))
      // The refusals of a reconciliation, before anything is read: an imperative entry, an entry no row can hold, the sweeping rule.
      val imperative = AccountUser("carol", "human", "Carol", Some("carol"), users.head.passwordHash, true, AccountOrigin.Imperative)
      assertEquals(unit.during(rejected("config")(accounts.reconciled(users :+ imperative))), Vector.empty)
      rejected("config")(accounts.reconciled(users :+ users.head))
      rejected("config")(recorded(repository, sweeping).accounts.reconciled(users))
    }
  }

  rowsCase("G3+, live by owner, id and digest, for a caller that does not hold the credential's kind: the session under the digest is read first and the token only when no live session is stored so; another owner or id under the digest, a revoked token and an owner who is not current are not live") { withRepository =>
    withRepository { repository =>
      val unit = recorded(repository)
      import unit.accounts
      val session = signIn(repository, "alice").credential
      val issued = accounts.issue(users, session, "By its digest")
      val digest = Secrets.digest(issued.secret)
      assertEquals(unit.during(assert(accounts.live(users, "alice", session.tokenId, session.digest))), Vector("session", "user"))
      assertEquals(unit.during(assert(accounts.live(users, "alice", issued.token.id, digest))), Vector("session", "tokenByDigest", "user"))
      assert(!accounts.live(users, "bob", session.tokenId, session.digest) && !accounts.live(users, "alice", "session-other", session.digest))
      assert(!accounts.live(users, "bob", issued.token.id, digest) && !accounts.live(users, "alice", "issued-other", digest))
      // The owner's entry is no longer the one last reconciled: neither is live before any reconciliation.
      val replaced = users.map(user => if (user.id == "alice") user.copy(passwordHash = Some(Password.hash("synthetic-other-password".toCharArray))) else user)
      assert(!accounts.live(replaced, "alice", session.tokenId, session.digest) && !accounts.live(replaced, "alice", issued.token.id, digest))
      accounts.revoke(users, session, issued.token.id)
      assert(accounts.live(users, "alice", session.tokenId, session.digest) && !accounts.live(users, "alice", issued.token.id, digest))
    }
  }
}
