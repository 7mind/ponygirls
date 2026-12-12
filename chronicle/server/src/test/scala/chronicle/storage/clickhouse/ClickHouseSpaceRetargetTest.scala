package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.JobState
import java.nio.charset.StandardCharsets.UTF_8
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{Engines, RecordingWire, Wire, WireAnswer, WireRequest}

final class ClickHouseSpaceRetargetTest extends munit.FunSuite with ClickHouseContentFixtures {
  override val munitTimeout = ClickHouseAdapter.LegBound

  private val preferred = EmbeddingSpaceCases.space(config, "retarget", config.embedding.dimensions + 1)

  test("registration alone leaves the claim live; start ends it and continues annotation on the preferred space") { ClickHouseFixture { fixture =>
    val before = started(fixture)
    val after = fixture.storage(fixture.engine(), preferred)
    val receipt = before.ingest("a", Fixtures.snapshot())
    val claim = ArchiveStateFixtures.claim(store(before), "a", PublishedDecisionCases.lease)
    val input = PublishedDecisionCases.input("transcript", "carry")
    val decision = PublishedDecisionCases.value("before switch")
    val key = PublishedDecisionCases.plain(claim, 0, input)
    after.registerProfiles(declared(preferred).profiles.profiles)
    before.checkpoint(claim, key, decision)
    val vector = IndexCheckpoints.key(claim, IndexingStage.Embedding, 0, 0, "old vectors", input)
    before.checkpoint(claim, vector, CheckpointJson.vectors(List(List(0.5))))
    assertEquals(jobOf(after, receipt.jobId).state, JobState.Running)

    after.start(declared(preferred), _ => ())
    assertEquals(jobOf(before, receipt.jobId).state, JobState.Failed)
    val successor = after.claim(after.knownProfiles, ClaimScope.Owner("a"), PublishedDecisionCases.lease).get
    assertEquals(successor.sessionId, receipt.sessionId)
    assertEquals(successor.profile, declared(preferred).profiles.preferred.profile)
    val next = PublishedDecisionCases.plain(successor, 0, input)
    assertEquals(after.windowDecision(successor, next, published = false), WindowDecision.Reused(decision))
    assertEquals(after.windowDecision(successor, next, published = false), WindowDecision.Accepted(decision))

    before.start(declared(), _ => ())
    val returned = ArchiveStateFixtures.claim(store(before), "a", PublishedDecisionCases.lease)
    assertEquals(returned.jobId, claim.jobId)
    assertNotEquals(returned.runId, claim.runId)
    val returnedKey = PublishedDecisionCases.plain(returned, 0, input)
    assertEquals(before.windowDecision(returned, returnedKey, published = false), WindowDecision.Reused(decision))
    val expected = Map((IndexingStage.Annotation, 0, 0) -> (claim.jobId, 0, 0))
    assertEquals(store(before).references(returned.jobId), expected)
    assertEquals(store(before).references(successor.jobId, successor.runId), expected)

    // A previous run's unverified reference is not a decision for this run.
    val other = PublishedDecisionCases.input("different window", "carry")
    val suspect = PublishedDecisionCases.plain(successor, 1, other)
    after.writing(_.put(CkRefRow.row(StoredReference(successor.jobId, successor.runId, suspect.stage, suspect.window, suspect.part,
      suspect.inputHash, claim.jobId, claim.runId, suspect.stage, -1, 0, IndexCheckpoints.hash(decision)))))
    assertEquals(before.windowDecision(returned, PublishedDecisionCases.plain(returned, 1, other), published = false), WindowDecision.Undecided)
    val returnedVector = IndexCheckpoints.key(returned, IndexingStage.Embedding, 0, 0, "old vectors", input)
    assertEquals(before.windowWork(returned, returnedVector), None)
    val links = Map((returned.jobId, returned.runId) -> (successor.jobId, successor.runId),
      (successor.jobId, successor.runId) -> (claim.jobId, claim.runId))
    assertEquals(store(before).continuations, links)

    final class Rollback extends RuntimeException
    intercept[Rollback] {
      before.mutations.mutate("a") { unit => assert(unit.purge(receipt.sessionId)); throw new Rollback }
    }
    assertEquals(store(after).continuations, links)
    assertEquals(before.windowDecision(returned, returnedKey, published = false), WindowDecision.Accepted(decision))
    assert(before.mutations.mutate("a")(_.purge(receipt.sessionId)))
    assertEquals(store(after).continuations, Map.empty[(UUID, UUID), (UUID, UUID)])
    assertEquals(code(before.windowDecision(returned, returnedKey, published = false))._1, "stale-claim")
    val kind = ContinuedRunRow.kind
    def nativeLinks = before.reading(_.range(kind.page(receipt.sessionId)(None, 3)))
    assertEquals(nativeLinks.size, links.size)
    before.maintenance.deletePurged.unsafeRunSync()
    assertEquals(nativeLinks, Vector.empty)
  }}

  test("one admitted install joins the before-image switch and account effects; a combined nonfit leaves neither") { ClickHouseFixture { fixture =>
    import EmbeddingSpaceCases.{chain, ended, failed, headJob, target}
    import ArchiveStateFixtures.claim
    val base = started(fixture)
    val before = store(base)
    val old = base.ingest("a", Fixtures.snapshot())
    val leased = claim(before, "a")
    chain(before, leased)
    val head = base.ingest("a", Fixtures.snapshot().copy(source = leased.snapshot.source, expectedRevision = old.revision))
    before.plant(head.jobId)(row => row.copy(waitingSince = row.waitingSince.map(_.minusMillis(7)), bulk = Some(true)))
    val wait = before.queueRow(head.jobId)
    val prior = before.queueRow(old.jobId)
    assertEquals(prior.state, JobState.Running)
    val oldLedger = before.ledger(old.jobId, 0)

    val failedHead = base.ingest("b", Fixtures.snapshot())
    val failure = failed(before, "b", failedHead.jobId, "carried-failure")
    val failedBefore = before.job(failedHead.jobId)
    before.chooseIndexing("b", false)
    val complete = base.ingest("c", Fixtures.snapshot())
    before.storePublication(claim(before, "c"), Nil)
    val completed = before.written(complete.jobId)

    // Seed existing history in the importable key order, with a later wall clock than the start.
    val earlierCatalog = declared().profiles.preferred
    val importedOrder = 500L
    val existing = EmbeddingSpaceChange.Record(Instant.ofEpochMilli(base.reading(_.stamp)).plusSeconds(600),
      earlierCatalog.profile, earlierCatalog.embedding.id, 1, 1, 0, 0, 0, 0, 0)
    base.writing(_.put(SpaceChangeRow.row(importedOrder -> existing)))
    val of = preferred.copy(users = preferred.users.map(user => if (user.id == "c") user.copy(enabled = false) else user))
    val oldState = (state(fixture), slots(fixture))
    val oldOwners = before.queue.owners
    val limited = fixture.storage(fixture.engine(Engines.Units.copy(rows = 34)), of)
    val reported = scala.collection.mutable.ListBuffer.empty[String]
    assertEquals(failureClass(limited.start(declared(of), line => { reported += line; () })), Some(StorageFailureClass.UnitTooLarge))
    assertEquals((state(fixture), slots(fixture)), oldState)
    assertEquals(reported.toList, Nil)

    val recording = new AtomicReference[RecordingWire]()
    val observed = new AtomicReference[Map[String, QueueSnapshot.Owner]]()
    val engine = fixture.over { inner =>
      val wire = new RecordingWire(new Wire {
        def send(request: WireRequest): WireAnswer = {
          if (ClickHouseFixture.named(request) == "block") observed.set(before.queue.owners)
          inner.send(request)
        }
      })
      recording.set(wire)
      wire
    }
    val writer = fixture.storage(engine, of)
    val atLoad = load
    val (_, elapsed) = timed(writer.start(declared(of), line => { reported += line; () }))
    assertEquals(observed.get(), oldOwners)
    assertEquals(slots(fixture), oldState._2 + 1L)
    val now = new ClickHouseStore(of, writer, () => writer)
    val owners = before.queue.owners
    assertEquals(owners.keySet, oldOwners.keySet)
    oldOwners.foreach { (owner, was) =>
      assertEquals(target(before, owner), (of.profile, was.targetEpoch + 1L))
    }
    assert(!owners("b").allowed && !owners("c").enabled)
    ended(before, old.jobId, prior, leased.runId)
    assertEquals(before.partials(old.jobId), Nil)
    assertEquals(before.chainMarkers(old.jobId), Nil)
    assertEquals(before.ledger(old.jobId, 0), oldLedger)
    assertEquals(code(base.checkpoint(leased, PublishedDecisionCases.plain(leased, 4, io.circe.Json.Null), io.circe.Json.Null))._1, "stale-claim")
    val made = headJob(now, head.sessionId, of.profile).get
    assertEquals((now.queueRow(made).waitingSince, now.queueRow(made).bulk), (wait.waitingSince, wait.bulk))
    val carried = headJob(now, failedHead.sessionId, of.profile).get
    assertEquals(now.job(carried), failedBefore)
    assertEquals(before.job(failedHead.jobId), failedBefore)
    assertNotEquals(before.run(failedHead.jobId), failure.runId)
    assertEquals(now.continuations((carried, now.run(carried))), (failure.jobId, failure.runId))
    val published = headJob(now, complete.sessionId, of.profile).get
    assertEquals(before.written(complete.jobId), completed)
    assertEquals(now.queueRow(published).bulk, Some(true))
    val history = writer.reading(view => OwnerOperationRows.rows(view, SpaceChangeRow.kind, "").map(SpaceChangeRow.value).toList)
    val (order, change) = history.last
    assertEquals(history.head, importedOrder -> existing)
    assertEquals(order, importedOrder + 1L)
    assert(change.at.isBefore(existing.at))
    assertEquals((change.earlierProfiles, change.owners, change.jobsEnded, change.jobsQueued, change.failuresCarried, change.runsContinued, change.chainsDropped),
      (1, 3, 2, 2, 1, 2, 1))
    val installed = (state(fixture), slots(fixture), reported.toList)
    reported.clear()
    writer.start(declared(of), line => { reported += line; () })
    assertEquals((state(fixture), slots(fixture), reported.toList), installed)

    val commit = recording.get().commits match { case List(one) => one; case other => fail(s"expected one block, saw ${other.size}") }
    val lines = new String(commit.body, UTF_8).linesIterator.toVector
    val bytes = lines.map(Wire.parse).map { row =>
      val j = row.hcursor
      def text(field: String) = j.get[String](field).toOption.get
      def array(field: String) = j.get[Vector[String]](field).toOption.get
      if (text("kind") == "commit") Measure.HeaderBytes
      else Measure.of(ponygirls.clickhouse.Row(text("kind"), text("key"), text("body"),
        ponygirls.clickhouse.Columns.empty.copy(s1 = text("s1"), s2 = text("s2"), a1 = array("a1"), a2 = array("a2"))))
    }.sum
    println(s"chronicle-clickhouse combined install: ${lines.size} versions, $bytes measured bytes, ${commit.body.length} encoded bytes, $elapsed ms at load $atLoad; row bound 34 refused the same shape")

    now.plant(made)(_.copy(bulk = None))
    now.plant(published)(_.copy(bulk = None))
    writer.start(declared(of), _ => ())
    assertEquals(List(made, published).map(now.queueRow(_).bulk), List(Some(false), Some(true)))
    assertEquals(writer.reseedClaimOrder(), ClaimOrderReseed(2, 1))
    assertEquals(List(made, published).map(now.queueRow(_).bulk), List(Some(false), Some(true)))
  }}

  test("queue fill and reseed distinguish compatible earlier-space publications from same-space and foreign publications") { ClickHouseFixture { fixture =>
    import ArchiveStateFixtures.claim
    val base = started(fixture)
    val initial = store(base)
    def publish(of: ClickHouseStore, owner: String): Claim = {
      of.archive.ingest(owner, Fixtures.snapshot())
      val taken = claim(of, owner)
      of.storePublication(taken, Nil)
      taken
    }
    publish(initial, "a")
    val moved = started(fixture, fixture.engine(), preferred)
    val deployed = new ClickHouseStore(preferred, moved, () => moved)
    val same = publish(deployed, "b")
    val other = EmbeddingSpaceCases.annotated(preferred, "unrelated annotator")
    val different = started(fixture, fixture.engine(), other)
    val foreign = new ClickHouseStore(other, different, () => different)
    foreign.retarget("c", other.profile)
    val unrelated = publish(foreign, "c")
    deployed.retarget("c", preferred.profile)

    def append(before: Claim) = moved.ingest(before.owner, Fixtures.snapshot().copy(source = before.snapshot.source, expectedRevision = before.revision)).jobId
    val earlier = claim(deployed, "a")
    val jobs = List(earlier.jobId, append(same), append(unrelated))
    jobs.foreach(job => deployed.plant(job)(_.copy(bulk = None)))
    def classes = jobs.map(deployed.queueRow(_).bulk)
    moved.start(declared(preferred), _ => ())
    assertEquals(classes, List(Some(true), Some(false), Some(false)))
    assertEquals(moved.reseedClaimOrder(), ClaimOrderReseed(jobs.size, 1))
    assertEquals(classes, List(Some(true), Some(false), Some(false)))
  }}

  private def failureClass(work: => Unit): Option[StorageFailureClass] = StorageFailure.classOf(raised(work))
}
