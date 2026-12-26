package ponygirls.auth

import java.time.{Clock, Duration, Instant, ZoneOffset}
import java.time.temporal.ChronoUnit
import ponygirls.testkit.BackendSpec
import scala.util.Try

/** The rows and the rules that the account library gained for a service that keeps typed tokens, managed tokens and
  * sessions with an end in it (design `docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md`, slice L1),
  * as cases of [[AccountContract]]: stated once, over the rows of one unit of work, and run on every store the contract
  * runs on. Each rule is exercised under the standard rules, which are what the library did before a service could
  * state another, and under another value. */
trait AccountRulesContract extends BackendSpec { self: AccountContract =>

  private val Secret = "synthetic-account-password"
  /** The hash of the contract's users, and another one, as a declaration that differs has it: both derived, and the
    * check of the password made, before any case's unit of work (owner decision Q266). */
  private lazy val hash: String = users.flatMap(_.passwordHash).head
  private lazy val otherHash: String = Password.hash("changed-synthetic-declaration".toCharArray)
  private lazy val verified: Derived = DerivedBefore.signIn(Secret, hash)
  protected final def prepareRules(): Unit = {
    verified
    otherHash
    ()
  }
  private def rejected(code: String)(body: => Any): Unit = assertEquals(intercept[AccountFailure](body).code, code)
  private def fault(what: String)(body: => Any): Unit = {
    val failure = Try(body).failed.toOption.getOrElse(fail(s"the store accepted $what"))
    assert(!failure.isInstanceOf[AccountFailure], s"$what is a fault of the store, not a refusal of the account logic")
  }
  /** The account logic over the rows under a service's rules. */
  private def ruled(repository: AccountRepository, rules: AccountRules): Accounts = new Accounts(repository, Clock.systemUTC(), rules)
  private def gated(repository: AccountRepository): Accounts = ruled(repository, AccountRules.standard.copy(ownerTokens = OwnerTokens.Gated))
  private def signIn(accounts: Accounts, login: String): AccountSession = accounts.login(users, login, Secret, verified)
  /** A session of alice's with a secret of its own, stored as given: no operation of the port gives a session an end. */
  private def storedSession(repository: AccountRepository, name: String, end: Option[Instant]): (String, AccountCredential) = {
    val secret = Secrets.generate()
    val row = StoredSession(s"session-$name", "alice", Secrets.digest(secret), Secrets.digest(hash), end)
    repository.insertSession(row)
    secret -> AccountCredential("alice", "human", row.id, row.digest, true)
  }
  private val At = Instant.parse("2026-01-01T00:00:00Z")
  /** A token that configuration manages, stored as given: the installation that writes such rows is slice L2's. */
  private def managedToken(repository: AccountRepository, owner: String, id: String, secret: String, scopes: Vector[String], at: Instant = At, revoked: Boolean = false): StoredToken = {
    val row = StoredToken(id, owner, Secrets.digest(secret), s"Managed $id", at, revoked, scopes, managed = true)
    repository.insertToken(row)
    row
  }
  private val Uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"

  rowsCase("rows: a session is kept with its end, a token with its scopes in their order and whether configuration manages it, by every read and through a change of the row; the store refuses U+0000 in a scope") { withRepository =>
    val (digest, other, third) = (Secrets.digest("synthetic-row"), Secrets.digest("synthetic-other-row"), Secrets.digest("synthetic-third-row"))
    val ending = StoredSession("session-ending", "alice", digest, Secrets.digest(hash), Some(Instant.parse("2031-02-03T04:05:06.789012Z")))
    val endless = StoredSession("session-endless", "alice", other, Secrets.digest(hash), None)
    // Not in an order of their own, one with what an array's text form quotes.
    val scoped = StoredToken("issued-scoped", "alice", digest, "Scoped", At, false, Vector("write", "read", "a b,c\"{}\\", "Raw", "NULL"), false)
    val managed = StoredToken("managed-row", "alice", other, "Managed", At.plusSeconds(1), false, Vector("read"), true)
    val revokedManaged = StoredToken("managed-revoked", "bob", third, "Managed and revoked", At, true, AccountScopes.Api, true)
    // The table takes a list without a scope: what a list of scopes is, is the account logic's to refuse.
    val without = StoredToken("issued-without", "bob", Secrets.digest("synthetic-fourth-row"), "Without", At, false, Vector.empty, false)
    withRepository { repository =>
      Vector(ending, endless).foreach(repository.insertSession)
      Vector(scoped, managed, revokedManaged, without).foreach(repository.insertToken)
      assertEquals((repository.session(digest), repository.session(other)), (Some(ending), Some(endless)))
      assertEquals(repository.sessions.toSet, Set(ending, endless))
      assertEquals(repository.ownerSessions("alice").toSet, Set(ending, endless))
      assertEquals((repository.token(scoped.id), repository.tokenByDigest(scoped.digest), repository.token(managed.id), repository.tokenByDigest(third)),
        (Some(scoped), Some(scoped), Some(managed), Some(revokedManaged)))
      assertEquals(repository.allTokens.toSet, Set(scoped, managed, revokedManaged, without))
      assertEquals(repository.tokens("alice"), Vector(scoped, managed))
      assertEquals(repository.tokens("bob"), Vector(without, revokedManaged))
      repository.revokeToken(scoped.id)
      assertEquals(repository.token(scoped.id), Some(scoped.copy(revoked = true)))
      repository.deleteToken(managed.id)
      repository.deleteSession(digest)
      assertEquals((repository.allTokens.toSet, repository.sessions), (Set(scoped.copy(revoked = true), revokedManaged, without), Vector(endless)))
    }
    Vector[(String, AccountRepository => Unit)](
      "U+0000 in a scope" -> (_.insertToken(scoped.copy(scopes = Vector("read", "wri\u0000te")))),
      "a second managed token under a stored id" -> (repository => { repository.insertToken(managed); repository.insertToken(managed.copy(digest = third)) }),
      "a second managed token under a stored digest" -> (repository => { repository.insertToken(managed); repository.insertToken(managed.copy(id = "managed-other")) })
    ).foreach((refusal, write) => withRepository(repository => fault(refusal)(write(repository))))
  }

  rowsCase("scopes: under the standard rules a token carries api and no other list; under a service's rule the list it is given is answered, listed and stored in its order; a list the rule refuses, or that is no list of scopes, is invalid before any lock and any write") { withRepository =>
    withRepository { repository =>
      val standard = new Accounts(repository)
      val session = signIn(standard, "alice")
      val plain = standard.issue(users, session.credential, "Plain")
      val stated = standard.issue(users, session.credential, "Stated", AccountScopes.Api)
      assertEquals((plain.token.scopes, stated.token.scopes), (Vector("api"), Vector("api")))
      assertEquals(repository.tokens("alice").map(row => (row.id, row.scopes, row.managed)).toSet, Set((plain.token.id, Vector("api"), false), (stated.token.id, Vector("api"), false)))
      val admitted = Vector("write", "read", "raw")
      val service = ruled(repository, AccountRules.standard.copy(scopes = list => list.forall(Set("read", "write", "raw"))))
      val issued = service.issue(users, session.credential, "Scoped", admitted)
      assertEquals((issued.token.scopes, issued.token.source), (admitted, "issued"))
      assertEquals(service.tokens("alice").find(_.id == issued.token.id).map(_.scopes), Some(admitted))
      // The row a bearer is read from holds the list; the read of a bearer with its scopes is slice L2's (`grant`).
      val bearer = service.bearer(users, issued.secret).getOrElse(fail("the scoped token does not authenticate"))
      assertEquals(repository.tokenByDigest(bearer.digest).map(row => (row.id, row.scopes, row.managed)), Some((issued.token.id, admitted, false)))
      // The library compares no scope: the standard rules list what another rule issued as it is stored.
      assertEquals(standard.tokens("alice").find(_.id == issued.token.id).map(_.scopes), Some(admitted))
      val held = repository.allTokens.toSet
      // Refused by the rule: every list but api under the standard rules; api and an unknown scope under the service's.
      Vector(Vector("read"), Vector("api", "read"), Vector("API"), Vector.empty).foreach(list => rejected("invalid")(standard.issue(users, session.credential, "Refused", list)))
      Vector(AccountScopes.Api, Vector("read", "admin")).foreach(list => rejected("invalid")(service.issue(users, session.credential, "Refused", list)))
      // No list of scopes, whatever a rule admits: none, a scope twice, an empty one, a control character, seventeen.
      val recording = new RecordingAccounts(repository)
      val any = ruled(recording, AccountRules.standard.copy(scopes = _ => true))
      val seventeen = (1 to 17).toVector.map(number => s"scope-$number")
      Vector(Vector.empty, Vector("read", "read"), Vector("read", ""), Vector("re\u0007ad"), Vector("read\n"), seventeen)
        .foreach(list => rejected("invalid")(any.issue(users, session.credential, "Refused", list)))
      assertEquals(recording.calls.toVector, Vector.empty, "a refused list reached the store")
      assertEquals(repository.allTokens.toSet, held)
      assertEquals(any.issue(users, session.credential, "Sixteen", seventeen.take(16)).token.scopes, seventeen.take(16))
      // The list is judged before any lock: a session that ended is refused as such only for a list that is admitted.
      standard.logout(users, session.secret)
      rejected("invalid")(standard.issue(users, session.credential, "Refused", Vector("read")))
      rejected("unauthorized")(standard.issue(users, session.credential, "Stale session", AccountScopes.Api))
    }
  }

  rowsCase("token ids: the standard rule makes issued- and a random UUID, the other a random UUID in its canonical text; either rule lists, authenticates and revokes a token of either form") { withRepository =>
    withRepository { repository =>
      val standard = new Accounts(repository)
      val session = signIn(standard, "alice")
      val prefixed = (1 to 3).map(n => standard.issue(users, session.credential, s"Prefixed $n").token.id)
      prefixed.foreach(id => assert(id.matches("issued-" + Uuid), id))
      val service = ruled(repository, AccountRules.standard.copy(tokenIds = TokenIds.Uuid))
      val plain = (1 to 3).map(n => service.issue(users, session.credential, s"Plain $n"))
      plain.foreach { issued =>
        assert(issued.token.id.matches(Uuid), issued.token.id)
        assertEquals(java.util.UUID.fromString(issued.token.id).toString, issued.token.id)
        assertEquals(repository.token(issued.token.id).map(_.digest), Some(Secrets.digest(issued.secret)))
      }
      assertEquals((prefixed ++ plain.map(_.token.id)).distinct.size, 6)
      Vector(standard, service).foreach { accounts =>
        assertEquals(accounts.tokens("alice").map(_.id).toSet, (prefixed ++ plain.map(_.token.id)).toSet)
        assert(plain.forall(issued => accounts.bearer(users, issued.secret).exists(_.tokenId == issued.token.id)))
      }
      standard.revoke(users, session.credential, plain.head.token.id)
      service.revoke(users, session.credential, prefixed.head)
      assertEquals(standard.tokens("alice").filter(_.revoked).map(_.id).toSet, Set(plain.head.token.id, prefixed.head))
    }
  }

  rowsCase("the owner's state and its tokens, Gated: an installation and the core's revocation leave the tokens of an owner that is not eligible, a bearer is refused exactly while its owner is not, and the same secret authenticates again; the fingerprint is not asked for a token and still binds a session") { withRepository =>
    val removed = users.filterNot(_.id == "alice")
    val disabled = users.map(user => if (user.id == "alice") user.copy(enabled = false) else user)
    withRepository { repository =>
      val (accounts, standard) = (gated(repository), new Accounts(repository))
      val session = signIn(accounts, "alice")
      val issued = accounts.issue(users, session.credential, "Gated client")
      val bearer = accounts.bearer(users, issued.secret).getOrElse(fail("the token does not authenticate"))
      Vector(removed, disabled).foreach { changed =>
        accounts.reconcile(changed)
        assertEquals(accounts.bearer(changed, issued.secret), None)
        assert(!accounts.live(changed, bearer.userId, bearer.tokenId, bearer.digest))
        assertEquals(repository.token(issued.token.id).map(_.revoked), Some(false), "the installation revoked the token")
        accounts.reconcile(users)
        assertEquals(accounts.bearer(users, issued.secret), Some(bearer))
        assert(accounts.live(users, bearer.userId, bearer.tokenId, bearer.digest))
        // The session did not survive the installation that found its owner not eligible.
        assertEquals(accounts.browser(users, session.secret), None)
      }
      // The core's revocation of an owner's tokens does nothing under this rule, and asks nothing of the store.
      val recording = new RecordingAccounts(repository)
      gated(recording).revokeTokens("alice")
      assertEquals(recording.calls.toVector, Vector.empty)
      assertEquals(accounts.bearer(users, issued.secret), Some(bearer))
      // A token is still revoked by its owner, and then refused for good.
      val fresh = signIn(accounts, "alice")
      val second = accounts.issue(users, fresh.credential, "Revoked by its owner")
      accounts.revoke(users, fresh.credential, second.token.id)
      assertEquals(accounts.bearer(users, second.secret), None)
      // A directory that differs from the one last installed and has the owner enabled (another password hash): the
      // token authenticates and the session does not; under the standard rule the fingerprint refuses both.
      val differing = users.map(user => if (user.id == "alice") user.copy(passwordHash = Some(otherHash)) else user)
      assertEquals(accounts.bearer(differing, issued.secret), Some(bearer))
      assert(accounts.live(differing, bearer.userId, bearer.tokenId, bearer.digest))
      assertEquals(accounts.browser(differing, fresh.secret), None)
      assert(!accounts.live(differing, "alice", fresh.credential.tokenId, fresh.credential.digest))
      assertEquals((standard.bearer(differing, issued.secret), standard.browser(differing, fresh.secret)), (None, None))
      assert(!standard.live(differing, bearer.userId, bearer.tokenId, bearer.digest))
      // What Gated does not fence (design amendment A4): after an installation disabled the owner, a check under an
      // older declaration that still has the owner enabled accepts the token, where the standard rule refuses it by
      // the fingerprint. A service that chooses Gated gates every check by state the installing unit writes.
      accounts.reconcile(disabled)
      assertEquals((accounts.bearer(users, issued.secret), standard.bearer(users, issued.secret), accounts.bearer(disabled, issued.secret)), (Some(bearer), None, None))
    }
  }

  rowsCase("the owner's state and its tokens, Revoked: the installation revokes the issued tokens of an owner that is not eligible and they stay revoked under every rule; the core's revocation revokes an owner's issued tokens under the owner's exclusion") { withRepository =>
    withRepository { repository =>
      val standard = new Accounts(repository)
      val issued = standard.issue(users, signIn(standard, "alice").credential, "Revoked with its owner")
      val other = standard.issue(users, signIn(standard, "bob").credential, "Bob's")
      val recording = new RecordingAccounts(repository)
      new Accounts(recording).revokeTokens("bob")
      assertEquals(recording.calls.toVector.take(2), Vector("lockOwner", "tokens"))
      assertEquals(standard.bearer(users, other.secret), None)
      standard.reconcile(users.filterNot(_.id == "alice"))
      assertEquals(repository.token(issued.token.id).map(_.revoked), Some(true))
      standard.reconcile(users)
      assertEquals((standard.bearer(users, issued.secret), gated(repository).bearer(users, issued.secret)), (None, None))
    }
  }

  rowsCase("a session's end: a session is live only before its end, by the store's clock and by no other, at every use; one without an end never asks the store's clock; a sign-in without a lifetime gives a session no end") { withRepository =>
    withRepository { repository =>
      val now = repository.now
      val (ahead, aheadSession) = storedSession(repository, "ahead", Some(now.plusSeconds(3600)))
      val (behind, behindSession) = storedSession(repository, "behind", Some(now.minusSeconds(3600)))
      val (endless, endlessSession) = storedSession(repository, "endless", None)
      // The clock of the account logic, far from the store's in either direction, judges nothing.
      Vector("1999-01-01T00:00:00Z", "2999-01-01T00:00:00Z").map(Instant.parse).foreach { elsewhere =>
        val accounts = new Accounts(repository, Clock.fixed(elsewhere, ZoneOffset.UTC))
        assertEquals((accounts.browser(users, ahead), accounts.browser(users, behind), accounts.browser(users, endless)), (Some(aheadSession), None, Some(endlessSession)))
        assertEquals(Vector(aheadSession, behindSession, endlessSession).map(session => accounts.live(users, "alice", session.tokenId, session.digest)), Vector(true, false, true))
      }
      val accounts = new Accounts(repository)
      // Past its end a session is none: it signs out nothing, issues and revokes nothing, and a sign-in that presents
      // it replaces nothing.
      rejected("unauthorized")(accounts.logout(users, behind))
      rejected("unauthorized")(accounts.issue(users, behindSession, "Past the end"))
      val issued = accounts.issue(users, aheadSession, "Before the end")
      rejected("unauthorized")(accounts.revoke(users, behindSession, issued.token.id))
      assertEquals(accounts.loginReplacing(users, "bob", Secret, verified, Some(behind)).replaced, None)
      assert(repository.session(behindSession.digest).nonEmpty)
      // The store's clock is asked once for a session that has an end, and not for one that has none.
      val recording = new RecordingAccounts(repository)
      val counted = new Accounts(recording)
      assertEquals(counted.browser(users, endless), Some(endlessSession))
      assert(counted.live(users, "alice", endlessSession.tokenId, endlessSession.digest))
      assertEquals(recording.calls.count(_ == "now"), 0)
      assertEquals(counted.browser(users, ahead), Some(aheadSession))
      assertEquals(recording.calls.count(_ == "now"), 1)
      // A sign-in, a replacing one and the core's establish make sessions without an end.
      val made = Vector(signIn(accounts, "alice"), accounts.loginReplacing(users, "bob", Secret, verified, None).session, accounts.establish(users, "alice", None).session)
      assertEquals(made.map(session => repository.session(session.credential.digest).map(_.expiresAt)), Vector.fill(3)(Some(None)))
      // An installation that changes its scope removes the session past its end with those that are not live.
      accounts.reconcile(users.filterNot(_.id == "bob"))
      assertEquals(Vector(behindSession, aheadSession, endlessSession).map(session => repository.session(session.digest).nonEmpty), Vector(false, true, true))
    }
  }

  rowsCase("a session's end from its sign-in: `establish` with a lifetime ends the session that long after the store's clock, whatever the clock of the account logic says, removes the owner's sessions that are past their end and tells the service of each; without a lifetime it asks the store's clock nothing and removes nothing") { withRepository =>
    withRepository { repository =>
      val lifetime = Duration.ofHours(7)
      // The clock of the account logic, a lifetime and more from the store's in either direction, sets nothing.
      Vector("1999-01-01T00:00:00Z", "2999-01-01T00:00:00Z").map(Instant.parse).foreach { elsewhere =>
        val accounts = new Accounts(repository, Clock.fixed(elsewhere, ZoneOffset.UTC))
        val before = repository.now
        val made = accounts.establish(users, "alice", None, Some(lifetime)).session
        val after = repository.now
        val end = repository.session(made.credential.digest).flatMap(_.expiresAt).getOrElse(fail("the session has no end"))
        assert(!end.isBefore(before.plus(lifetime).truncatedTo(ChronoUnit.MICROS)) && !end.isAfter(after.plus(lifetime)), s"$end is not $lifetime after the store's clock")
        assertEquals(accounts.browser(users, made.secret), Some(made.credential))
      }
      val now = repository.now
      val (_, behind) = storedSession(repository, "behind", Some(now.minusSeconds(3600)))
      val (_, ahead) = storedSession(repository, "ahead", Some(now.plusSeconds(3600)))
      val (_, endless) = storedSession(repository, "endless", None)
      val bobBehind = StoredSession("session-bob-behind", "bob", Secrets.digest("synthetic-bob-behind"), Secrets.digest(hash), Some(now.minusSeconds(3600)))
      repository.insertSession(bobBehind)
      val told = Vector.newBuilder[(String, String)]
      val effects = new AccountEffects {
        def installing(): Unit = ()
        def sessionEnded(owner: String, sessionId: String): Unit = told += owner -> sessionId
      }
      val recording = new RecordingAccounts(repository)
      new Accounts(recording, Clock.systemUTC(), AccountRules.standard, effects).establish(users, "alice", None, Some(lifetime))
      assertEquals(recording.calls.count(_ == "now"), 1)
      assertEquals(told.result(), Vector("alice" -> behind.tokenId))
      assertEquals(Vector(behind, ahead, endless).map(session => repository.session(session.digest).nonEmpty), Vector(false, true, true))
      assert(repository.session(bobBehind.digest).nonEmpty, "a session of another owner is not this sign-in's to remove")
      // Without a lifetime: the sign-in of before, which asks the store no time and so removes no session past its end.
      val (_, late) = storedSession(repository, "late", Some(now.minusSeconds(60)))
      val silent = new RecordingAccounts(repository)
      val plain = new Accounts(silent, Clock.systemUTC(), AccountRules.standard, effects).establish(users, "alice", None).session
      assertEquals(silent.calls.count(_ == "now"), 0)
      assertEquals((repository.session(plain.credential.digest).map(_.expiresAt), repository.session(late.digest).nonEmpty), (Some(None), true))
      assertEquals(told.result().size, 1)
      // A lifetime that is none is refused before anything is read.
      Vector(Duration.ZERO, Duration.ofSeconds(-1)).foreach(length => rejected("config")(new Accounts(repository).establish(users, "alice", None, Some(length))))
    }
  }

  rowsCase("a token that configuration manages: listed as configured with its scopes and its creation time, authenticated as an issued one is, not revoked by its owner (forbidden), by an installation or by the core") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val (session, bob) = (signIn(accounts, "alice"), signIn(accounts, "bob"))
      val secret = Secrets.generate()
      val managed = managedToken(repository, "alice", "managed-read", secret, Vector("read", "raw"))
      assertEquals(accounts.tokens("alice"), Vector(AccountToken("managed-read", "Managed managed-read", "configured", Some("2026-01-01T00:00:00Z"), false, Vector("read", "raw"))))
      val bearer = accounts.bearer(users, secret).getOrElse(fail("the managed token does not authenticate"))
      assertEquals(bearer, AccountCredential("alice", "human", "managed-read", managed.digest, false))
      assert(accounts.live(users, "alice", "managed-read", managed.digest))
      assertEquals(accounts.browser(users, secret), None)
      // It mints nothing, and nobody revokes it: its owner is refused, and another owner does not learn that it exists.
      rejected("forbidden")(accounts.issue(users, bearer, "Escalation"))
      rejected("forbidden")(accounts.revoke(users, session.credential, "managed-read"))
      rejected("not-found")(accounts.revoke(users, bob.credential, "managed-read"))
      assertEquals(repository.token("managed-read"), Some(managed))
      // The owner is disabled: its issued token is revoked; the managed one is refused while the owner is not eligible
      // and authenticates again. The core's revocation of the owner's tokens leaves it too.
      val issued = accounts.issue(users, session.credential, "Issued beside it")
      val disabled = users.map(user => if (user.id == "alice") user.copy(enabled = false) else user)
      accounts.reconcile(disabled)
      assertEquals((accounts.bearer(disabled, secret), repository.token("managed-read"), repository.token(issued.token.id).map(_.revoked)), (None, Some(managed), Some(true)))
      accounts.reconcile(users)
      assertEquals((accounts.bearer(users, secret), accounts.bearer(users, issued.secret)), (Some(bearer), None))
      accounts.revokeTokens("alice")
      assertEquals(repository.token("managed-read"), Some(managed))
      // A managed row that is stored revoked (a store carried from elsewhere) is refused.
      val revokedSecret = Secrets.generate()
      managedToken(repository, "alice", "managed-revoked", revokedSecret, AccountScopes.Api, revoked = true)
      assertEquals(accounts.bearer(users, revokedSecret), None)
    }
  }

  rowsCase("the limit over both kinds: an owner holds at most 100 tokens that are not revoked, issued and managed together; a revoked row and another owner's do not count") { withRepository =>
    withRepository { repository =>
      val accounts = new Accounts(repository)
      val session = signIn(accounts, "alice")
      val managed = 37
      (1 to managed).foreach(n => managedToken(repository, "alice", s"managed-$n", Secrets.generate(), AccountScopes.Api))
      managedToken(repository, "alice", "managed-revoked", Secrets.generate(), AccountScopes.Api, revoked = true)
      managedToken(repository, "bob", "managed-of-bob", Secrets.generate(), AccountScopes.Api)
      val issued = (1 to Accounts.maximumActiveTokens - managed).map(n => accounts.issue(users, session.credential, s"Client $n"))
      rejected("invalid")(accounts.issue(users, session.credential, "Overflow"))
      assertEquals(repository.tokens("alice").count(!_.revoked), Accounts.maximumActiveTokens)
      accounts.revoke(users, session.credential, issued.head.token.id)
      accounts.issue(users, session.credential, "Replacement")
      rejected("invalid")(accounts.issue(users, session.credential, "Overflow again"))
      assertEquals(accounts.tokens("alice").count(token => !token.revoked && token.source == "configured"), managed)
    }
  }

  rowsCase("the revoked tokens kept: of an owner's revoked issued tokens the 100 newest stay, by creation time and then id; none is removed before one more is revoked, and a revoked token that configuration manages is neither counted nor removed") { withRepository =>
    withRepository { repository =>
      def revokedRow(owner: String, number: Int): StoredToken =
        StoredToken(f"issued-$owner-$number%03d", owner, Secrets.digest(s"synthetic revoked $owner $number"), s"Revoked $number", At.plusSeconds(number.toLong), true, AccountScopes.Api, false)
      // 100 revoked rows of alice: 99 of an instant each and one more of the oldest instant, between which the id
      // decides; and an older revoked row that configuration manages. Bob has fewer.
      (1 to 99).foreach(number => repository.insertToken(revokedRow("alice", number)))
      repository.insertToken(revokedRow("alice", 1).copy(id = "issued-alice-001-a", digest = Secrets.digest("synthetic twin")))
      managedToken(repository, "alice", "managed-revoked", Secrets.generate(), AccountScopes.Api, at = At, revoked = true)
      (1 to 5).foreach(number => repository.insertToken(revokedRow("bob", number)))
      val accounts = new Accounts(repository)
      val session = signIn(accounts, "alice")
      val issued = accounts.issue(users, session.credential, "Revoked now")
      assertEquals(repository.tokens("alice").count(_.revoked), 101, "a sign-in or an issue removed revoked tokens")
      accounts.revoke(users, session.credential, issued.token.id)
      // 101 revoked issued tokens: the 100 newest stay, so the older of the two of the oldest instant goes, by its id.
      assertEquals(repository.tokens("alice").filter(_.revoked).map(_.id).toSet,
        (2 to 99).map(number => f"issued-alice-$number%03d").toSet + "issued-alice-001-a" + issued.token.id + "managed-revoked")
      assertEquals(repository.tokens("bob").size, 5)
    }
  }

  rowsCase("the admitted form of a bearer's secret: under the standard rule a value outside the canonical form is not looked up; under a service's form it is, and authenticates exactly when a row holds its digest; the canonical form is admitted whatever the service's form says") { withRepository =>
    withRepository { repository =>
      // A configured secret of another form: longer than the library's, with characters outside base64url.
      val configured = "synthetic.configured+secret/of=another-form_0123456789abcdefghij"
      assert(!Secrets.canonical(configured))
      val managed = managedToken(repository, "alice", "managed-wide", configured, Vector("read"))
      val standard = new Accounts(repository)
      val session = signIn(standard, "alice")
      val issued = standard.issue(users, session.credential, "Canonical")
      // Under the standard rule the store is not asked for it.
      val recording = new RecordingAccounts(repository)
      assertEquals(new Accounts(recording).bearer(users, configured), None)
      assertEquals(recording.calls.toVector, Vector.empty)
      def form(rows: AccountRepository, admit: String => Boolean): Accounts = ruled(rows, AccountRules.standard.copy(bearerForm = BearerForm.Also(admit)))
      val service = form(repository, value => value.length >= 43 && value.length <= 1024 && value.matches("[A-Za-z0-9_+/.=-]+"))
      assertEquals(service.bearer(users, configured), Some(AccountCredential("alice", "human", "managed-wide", managed.digest, false)))
      // The wider form admits nothing that has no row, and a session's secret is no bearer under it either.
      assertEquals((service.bearer(users, configured + "x"), service.bearer(users, session.secret)), (None, None))
      // A value the service's form refuses is not looked up, unless it is canonical: an issued token always is.
      val counted = new RecordingAccounts(repository)
      assertEquals(form(counted, _ => false).bearer(users, configured), None)
      assertEquals(counted.calls.toVector, Vector.empty)
      val narrow = form(repository, _ => false)
      assertEquals(Vector(standard, service, narrow).map(_.bearer(users, issued.secret).map(_.tokenId)), Vector.fill(3)(Some(issued.token.id)))
      // The form decides the lookup of a bearer alone: a session is found by a canonical secret under every rule.
      assertEquals(Vector(standard, service, narrow).map(_.browser(users, session.secret)), Vector.fill(3)(Some(session.credential)))
      assertEquals(service.browser(users, configured), None)
    }
  }
}

/** In memory the store's clock is the rows' own, which a case moves: the exact end. */
final class MemoryAccountClockSuite extends munit.FunSuite {
  test("in memory a session with an end is live until the rows' clock reaches the end, and not at it or after, whatever the clock of the account logic says") {
    val hash = Password.hash("synthetic-account-password".toCharArray)
    val users = Vector(AccountUser("alice", "human", "Alice", Some("alice"), Some(hash), true, AccountOrigin.Declarative))
    val rowsClock = new AccountTransferSupport.MovableClock(Instant.parse("2026-01-01T00:00:00Z"))
    val repository = new MemoryAccounts(rowsClock)
    // The account logic's clock stands still, an hour past the end.
    val accounts = new Accounts(repository, Clock.fixed(Instant.parse("2026-01-01T02:00:00Z"), ZoneOffset.UTC))
    accounts.reconcile(users)
    val secret = Secrets.generate()
    val end = Instant.parse("2026-01-01T01:00:00Z")
    repository.insertSession(StoredSession("session-ending", "alice", Secrets.digest(secret), Secrets.digest(hash), Some(end)))
    assertEquals(repository.now, rowsClock.now)
    assert(accounts.browser(users, secret).nonEmpty)
    rowsClock.advance(3599)
    assert(accounts.browser(users, secret).nonEmpty, "a second before its end")
    rowsClock.advance(1)
    assertEquals(accounts.browser(users, secret), None, "at its end")
    rowsClock.advance(1)
    assertEquals(accounts.browser(users, secret), None, "after its end")
    // The rows' clock set back to just before the end: the row was not removed, and the session is live.
    rowsClock.now = end.minusNanos(1)
    assert(accounts.browser(users, secret).nonEmpty)
  }

  test("in memory a session made with a lifetime is live until the rows' clock has moved by the lifetime, and not from then on; a sign-in at the very end of another session of the owner removes it") {
    val hash = Password.hash("synthetic-account-password".toCharArray)
    val users = Vector(AccountUser("alice", "human", "Alice", Some("alice"), Some(hash), true, AccountOrigin.Declarative))
    val rowsClock = new AccountTransferSupport.MovableClock(Instant.parse("2026-01-01T00:00:00Z"))
    val repository = new MemoryAccounts(rowsClock)
    // The account logic's clock stands still, a year before the rows'.
    val accounts = new Accounts(repository, Clock.fixed(Instant.parse("2025-01-01T00:00:00Z"), ZoneOffset.UTC))
    accounts.reconcile(users)
    val first = accounts.establish(users, "alice", None, Some(Duration.ofSeconds(3600))).session
    assertEquals(repository.session(first.credential.digest).flatMap(_.expiresAt), Some(Instant.parse("2026-01-01T01:00:00Z")))
    rowsClock.advance(3599)
    assert(accounts.browser(users, first.secret).nonEmpty, "a second before its end")
    val second = accounts.establish(users, "alice", None, Some(Duration.ofSeconds(60))).session
    assert(repository.session(first.credential.digest).nonEmpty, "a session before its end is not removed")
    rowsClock.advance(1)
    assertEquals(accounts.browser(users, first.secret), None, "at its end")
    accounts.establish(users, "alice", None, Some(Duration.ofSeconds(60)))
    assertEquals((repository.session(first.credential.digest), repository.session(second.credential.digest).nonEmpty), (None, true))
  }
}
