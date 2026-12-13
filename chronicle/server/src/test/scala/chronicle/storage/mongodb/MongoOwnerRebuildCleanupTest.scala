package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.util.UUID

final class MongoOwnerRebuildCleanupTest extends MongoCheckpointCases {
  private def keep(storage: MongoStorage, claim: Claim, window: Int, chain: UUID): Unit = {
    val key = decision(claim, window)
    val part = ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(2, 0), false, "synthetic kept answer", Nil)
    val partial = AnnotationPartial(ProblemPassages.Decision(Vector(part)), 8, 2, 1, Vector(2), chain)
    assertEquals(storage.reserveAnnotation(claim, key, false), AnnotationReservation.Reserved(1))
    assertEquals(storage.continueAnnotation(claim, key, 1, partial), 1)
  }

  test("deferred ended-run cleanup preserves a replacement run's committed continuation") { MongoFixture { fixture =>
    val storage = started(fixture, bounded(CheckpointLimits.production.copy(valueChunks = 1, superseded = 2)))
    val first = storage.ingest("a", Fixtures.snapshot())
    def take(): Claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), lease).get
    val old = take()
    keep(storage, old, 0, UUID.randomUUID())
    keep(storage, old, 1, UUID.randomUUID())
    val plan = storage.reindex.preview("a")
    storage.reindex("a", UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)
    val fresh = take()
    assertEquals(fresh.jobId, first.jobId)
    assertNotEquals(fresh.runId, old.runId)
    val chain = UUID.randomUUID()
    keep(storage, fresh, 0, chain)
    val before = storage.loadPartial(fresh, decision(fresh, 0))
    assert(before.isInstanceOf[PartialLoad.Found])
    storage.fail(fresh, "model-http")
    storage.maintenance.retire.unsafeRunSync()
    val resumed = take()
    assertEquals(resumed.runId, fresh.runId)
    assertEquals(storage.loadPartial(resumed, decision(resumed, 0)), before)
    assert(storage.reading(Windows.get(_, old.jobId, old.runId, MongoAttempt.epoch(old), 1)).isEmpty)
    assertEquals(storage.reserveAnnotation(resumed, decision(resumed, 0), true), AnnotationReservation.Reserved(2))
  }}

  test("a rebuild run retried after a same-space target round trip still starts from its own work") { MongoFixture { fixture =>
    val storage = started(fixture)
    storage.ingest("a", ProblemPublicationFixtures.request(List("synthetic text")))
    def take(): Claim = storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), lease).get
    val original = take()
    storage.checkpoint(original, decision(original, 0), value("donor"))
    val outline = Outline.root(original.sessionId, pieces = 1, perPassage = 1, perWindow = 1, "donor")
    assert(storage.publishProblems(original, new OutlinedRows(outline, original.runId, config.embedding.dimensions,
      config.indexing.metadataHorizonWindows, None, None)))
    assert(storage.publicationParent(original).nonEmpty)
    val plan = storage.reindex.preview("a")
    storage.reindex("a", UUID.randomUUID(), plan.targetProfile, plan.selectionHash, true)
    val old = take()
    storage.fail(old, "model-http")
    (1 until Jobs.attemptLimit).foreach(_ => storage.fail(take(), "model-http"))
    assertEquals(storage.reading(view => JobDocs.get(view, old.jobId).map(_.state)), Some(chronicle.api.JobState.Failed))
    val nextConfig = config.copy(annotation = config.annotation.copy(model = "another-synthetic-model"))
    val beside = fixture.storage(nextConfig)
    beside.start(declared(nextConfig), _ => ())
    def switch(usingStorage: MongoStorage): Unit = {
      val preview = usingStorage.mutations.profileSwitchPlan("a")(_ => ())
      usingStorage.mutations.mutate("a")(_.profileSwitch(OwnerProfileSwitch.Apply(UUID.randomUUID(), preview.targetProfile, preview.selectionHash)))
    }
    switch(beside)
    switch(storage)
    storage.mutations.mutate("a")(_.retryJob(old.jobId))
    val retry = take()
    assertEquals(retry.runId, old.runId)
    assertNotEquals(retry.targetEpoch, old.targetEpoch)
    assertEquals(storage.windowDecision(retry, decision(retry, 0), false), WindowDecision.Undecided)
    assertEquals(storage.publishedContent(retry), None)
    assertEquals(storage.publicationParent(retry), None)
  }}
}
