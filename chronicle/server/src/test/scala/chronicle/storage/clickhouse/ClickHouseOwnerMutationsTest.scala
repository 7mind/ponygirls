package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.time.Clock
import java.util.UUID

final class ClickHouseOwnerMutationsTest extends munit.FunSuite {
  private val config = Fixtures.config()
  private val clock = Clock.systemUTC()
  private def fixture(test: (ClickHouseStorage, Auth) => Unit): Unit = ClickHouseFixture { fixture =>
    val storage = fixture.storage(fixture.engine(), config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val auth = Auth.over(storage.accounts, storage.mutations, config, new JobBudget(JobLimits.production, clock), clock)
    test(storage, auth)
  }
  private def signIn(auth: Auth, user: String): Identity = auth.browser(Fixtures.signIn(auth, LoginRequest(user, "synthetic"))._2)
  private def mutate(auth: Auth, actor: Identity, operation: Operation): UUID = auth.mutate(actor, ClientEnvelope(UUID.randomUUID(), operation)) match {
    case Result.Mutation(receipt) => receipt.entityId.getOrElse(fail("no receipt id"))
    case _ => fail("not a mutation receipt")
  }

  test("sharing changes access and the epoch with membership; an invitation alone does neither") { fixture { (storage, auth) =>
    val (a, b) = (signIn(auth, "a"), signIn(auth, "b"))
    val source = storage.ingest("a", Fixtures.snapshot()).sessionId
    val before = storage.security()
    val group = mutate(auth, a, Operation.CreateGroup("example"))
    val invite = mutate(auth, a, Operation.Invite(group, "b"))
    assertEquals(storage.security(), before + 1L)
    assertEquals(storage.mutations.groups("b").invitations.map(_.id), List(invite))
    assertEquals(intercept[DomainError](storage.session("b", source)).code, "not-found")
    assertEquals(mutate(auth, b, Operation.AcceptInvite(invite, true)), group)
    assertEquals(storage.session("b", source).ownerId, "a")
    assertEquals(storage.security(), before + 2L)
    assertEquals(mutate(auth, a, Operation.RemoveMember(group, "b")), group)
    assertEquals(storage.security(), before + 3L)
    assertEquals(intercept[DomainError](storage.session("b", source)).code, "not-found")
  }}

  test("a refused scope drops the group, the token, the queued retry and the epoch, but leaves the earlier and later receipts") { fixture { (storage, auth) =>
    val actor = signIn(auth, "a")
    val receipt = storage.ingest("a", Fixtures.snapshot())
    val claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), 300).get
    val (earlier, dropped, later, request) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val refusal = Result.Error(Failure("conflict", "refused"))
    val before = storage.security()
    val result = storage.mutations.mutate("a") { unit => unit.receipted(request, "synthetic digest", None) {
      unit.created(earlier, "earlier")
      val answer = unit.attempt[Result] {
        unit.created(dropped, "dropped")
        val users = unit.accounts.directory(None, auth.declared)
        unit.accounts.issue(users, Credentials.credential(actor), "discarded", ChronicleAccounts.stored(List(Scope.Read), false))
        unit.retryJob(receipt.jobId)
        throw DomainError("conflict", "refused")
      } { case error: DomainError if error.code == "conflict" => refusal }
      assertEquals((unit.owns(earlier), unit.owns(dropped), unit.accounts.tokens("a").size), (true, false, 0))
      unit.created(later, "later")
      answer
    }}
    assertEquals(result, Receipted(refusal, false, None))
    assertEquals(storage.mutations.receipt("a", request), refusal)
    assertEquals(storage.mutations.groups("a").groups.map(_.id).toSet, Set(earlier, later))
    assertEquals(storage.security(), before + 2L)
    assert(storage.renew(claim, 300))
    val replay = storage.mutations.mutate("a")(_.receipted(request, "synthetic digest", None)(fail("replayed execute")))
    assertEquals(replay, Receipted(refusal, true, None))
  }}

  test("a minted token works until revocation; receipts never repeat its secret") { fixture { (storage, auth) =>
    val actor = signIn(auth, "a")
    val epochs = (storage.security(), storage.indexing())
    val request = ClientEnvelope(UUID.randomUUID(), Operation.MintToken("synthetic client", List(Scope.Read)))
    val issued = auth.mutate(actor, request) match {
      case Result.Token(token) => token
      case _ => fail("not a token")
    }
    val secret = issued.secret.getOrElse(fail("no secret on first mint"))
    assertEquals(auth.bearer(secret).user, UserInfo("a", "a", List(Scope.Read)))
    val replay = Result.Token(issued.copy(secret = None))
    assertEquals(auth.mutate(actor, request), replay)
    assertEquals(auth.receipt(actor, request.requestId), replay)
    assertEquals(mutate(auth, actor, Operation.RevokeToken(issued.token.id)), issued.token.id)
    assertEquals(intercept[DomainError](auth.bearer(secret)).code, "unauthorized")
    assertEquals((storage.security(), storage.indexing()), epochs)
  }}

  test("an owner's retry resets a failed head job and refuses other owners and older revisions") { fixture { (storage, auth) =>
    val (a, b) = (signIn(auth, "a"), signIn(auth, "b"))
    val request = Fixtures.snapshot()
    val receipt = storage.ingest("a", request)
    (1 to Jobs.attemptLimit).foreach { _ =>
      val attempted = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), 300).get
      storage.fail(attempted, "synthetic-failure")
    }
    assertEquals(storage.statuses("a", 0, 10).jobs.head.state, JobState.Failed)
    assertEquals(intercept[DomainError](mutate(auth, b, Operation.RetryJob(receipt.jobId))).code, "not-found")
    assertEquals(mutate(auth, a, Operation.RetryJob(receipt.jobId)), receipt.jobId)
    val reset = storage.statuses("a", 0, 10).jobs.head
    assertEquals((reset.state, reset.attempts, reset.completedWindows), (JobState.Queued, 0, 0))
    storage.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 1))
    assertEquals(intercept[DomainError](mutate(auth, a, Operation.RetryJob(receipt.jobId))).code, "conflict")
  }}
}
