package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.JobState
import java.util.UUID

final class MongoOwnerProfilesTest extends OwnerProfileContract(MongoAdapter) {
  test("a same-space profile switch ends only old-target work and writes no backfill") { MongoFixture { fixture =>
    val initial = Fixtures.config()
    val next = initial.copy(annotation = initial.annotation.copy(model = "another-synthetic-model"))
    val old = fixture.storage(initial)
    old.start(ArchiveDeclaration.of(initial, IndexProfileCatalog.current(initial)), _ => ())
    val request = Fixtures.snapshot()
    val prior = old.ingest("a", request)
    val claim = old.claim(old.knownProfiles, ClaimScope.Owner("a"), 300).get
    val unrelated = old.ingest("b", Fixtures.snapshot())
    val storage = fixture.storage(next)
    storage.start(ArchiveDeclaration.of(next, IndexProfileCatalog.current(next)), _ => ())
    val plan = storage.mutations.profileSwitchPlan("a")(_ => ())
    val apply = OwnerProfileSwitch.Apply(UUID.randomUUID(), plan.targetProfile, plan.selectionHash)
    storage.mutations.mutate("a")(unit => unit.attempt(unit.profileSwitch(apply)) { case error: DomainError => fail(error.code) })
    assert(!old.renew(claim, 300))
    storage.reading { view =>
      assertEquals(Targets.get(view, "a"), Some(OwnerTarget(next.profile, 1L)))
      assertEquals(Targets.get(view, "b"), Some(OwnerTarget(initial.profile, 0L)))
      assertEquals(JobDocs.read(view, JobDocs.owned(Seq("a", "b"))).map(_.id).toSet, Set(prior.jobId, unrelated.jobId))
      assertEquals(JobDocs.get(view, prior.jobId).flatMap(_.error), Some(OwnerProfileSwitch.superseded))
      assertEquals(JobDocs.get(view, unrelated.jobId).map(_.state), Some(JobState.Queued))
    }
    assertEquals(intercept[DomainError](storage.mutations.mutate("a")(_.profileSwitch(apply))).code, "conflict")
    assertEquals(storage.ingest("a", request.copy(requestId = UUID.randomUUID(), expectedRevision = 1)).revision, 2)
    assertEquals(storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), 300).map(_.profile), Some(next.profile))
  }}
}
final class MongoOwnerOperationBoundTest extends OwnerOperationBoundContract(MongoAdapter)
final class MongoRebuildRetirementTest extends RebuildRetirementContract(MongoAdapter)
// The case of the Archive needs the joined adapter's door; the ordinary store keeps its own run of the contract.
final class MongoIndexingReadPolicyTest extends IndexingReadPolicyContract(ManifestArchiveMongoDoorAdapter)
final class MongoBareIndexingReadPolicyTest extends IndexingReadPolicyContract(MongoAdapter)
