package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.JobState
import scala.concurrent.duration.*
import java.util.UUID
import ponygirls.mongodb.{Query, WriteUnit}

final class MongoPurgeTest extends munit.FunSuite {
  import ArchiveStateFixtures.*

  test("purge immediately fences ingest and publication, and a stopped bounded deletion resumes on reopen") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val declaration = ArchiveDeclaration.of(config, IndexProfileCatalog.current(config))
    val interrupted = new RuntimeException("stop after one unit")
    val limit = Limits.production.copy(publications = PublicationLimits.production.copy(maintenanceRows = 1))
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = work
      def left(name: String): Unit = if (name == "deletePurged") throw interrupted
      def part(part: StagedPart): Unit = ()
    }
    val storage = fixture.storage(fixture.store(), config, limit, seam)
    storage.start(declaration, _ => ())
    val identity = source()
    val request = revision(identity, 0, question)
    val first = storage.ingest("a", request)
    val plan = storage.reindex.preview("a")
    val rebuild = UUID.randomUUID()
    storage.reindex("a", rebuild, plan.targetProfile, plan.selectionHash, true)
    val published = storage.claim(Set(config.profile), ClaimScope.Owner("a"), 300).get
    assert(storage.publishProblems(published, ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(published))))
    storage.ingest("a", revision(identity, 1, answered))
    val late = storage.claim(Set(config.profile), ClaimScope.Owner("a"), 300).get
    val fetch = MessageFetch(Long.MaxValue, new LargeDecodes { def apply[A](decode: => A): A = decode })
    val prepared = ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(late))
    val cached = late.messages.reader(fetch)
    assert(cached.read(0).nonEmpty)
    val other = storage.ingest("b", revision(source(), 0, question))
    storage.writing(view => WindowLeftovers.inserting(StoredLeftover(first.jobId,
      Vector(first.jobId, other.jobId).sortBy(_.toString))).write(view))
    assert(storage.mutations.mutate("a")(_.purge(first.sessionId)))
    assertEquals(intercept[DomainError](late.messages.reader(fetch).read(0)).code, "stale-claim")
    assertEquals(intercept[DomainError](cached.read(0)).code, "stale-claim")
    assertEquals(intercept[DomainError](storage.session("a", first.sessionId)).code, "not-found")
    assertEquals(intercept[DomainError](storage.ingest("a", request)).code, "gone")
    assert(!storage.publishProblems(late, prepared))
    assertEquals(intercept[RuntimeException](storage.maintenance.deletePurged.unsafeRunSync()), interrupted)
    val reopened = fixture.storage(fixture.store(), config, limit, UnitSeam.none)
    val epochs = reopened.security() -> reopened.indexing()
    val status = reopened.reindex.status("a", rebuild)
    assertEquals(status.complete, 1L)
    reopened.maintenance.deletePurged.unsafeRunSync()
    assertEquals(reopened.security() -> reopened.indexing(), epochs)
    assertEquals(reopened.reindex.status("a", rebuild), status)
    reopened.reading { view =>
      val sourceRange = Keys.under(Keys.id(first.sessionId))
      assert(PurgedSources.sourceRows.forall(_.in(view).first(Query(sourceRange)).isEmpty))
      assert(PurgedSources.queue.in(view).get(first.sessionId.toString).isEmpty)
      assert(Rebuilds.members.in(view).first(Query.all).isEmpty)
      assert(JobDocs.get(view, first.jobId).isEmpty)
      assertEquals(WindowLeftovers.first(view, 2).map(_.jobs), Vector(Vector(other.jobId)))
      assert(!WindowLeftovers.first(view, 2).exists(_.first == first.jobId))
      assert(Published.get(view, first.sessionId).isEmpty)
      assert(SearchDocs.words.in(view).first(Query.all).isEmpty)
      assert(SearchDocs.vectors.in(view).first(Query.all).isEmpty)
    }
    assertEquals(intercept[DomainError](reopened.ingest("a", request)).code, "gone")
  }}

  test("purged queued and Running jobs do not spend either order's claim probes or the running allowance") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val limits = Limits.production.copy(jobs = Limits.production.jobs.copy(running = 1))
    val storage = fixture.storage(fixture.store(), config, limits, UnitSeam.none)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    val profiles = storage.knownProfiles
    val scope = ClaimScope.Owner("a")
    val queued = Vector.fill(ClaimRule.maxProbes + 1)(storage.ingest("a", revision(source(), 0, question))).sortBy(_.sessionId.toString)
    val running = Vector.fill(2)(storage.ingest("a", revision(source(), 0, question)))
    storage.writing { view =>
      queued.zipWithIndex.foreach { (receipt, index) =>
        val job = JobDocs.get(view, receipt.jobId).get
        JobDocs.put(view, job.copy(waitingSince = Some(view.now.minusSeconds((queued.size - index).toLong))))
      }
      running.foreach { receipt =>
        val job = JobDocs.get(view, receipt.jobId).get
        JobDocs.put(view, job.copy(state = JobState.Running, until = Some(view.now.plusSeconds(60))))
      }
    }
    (queued.init ++ running).foreach(receipt => assert(storage.mutations.mutate("a")(_.purge(receipt.sessionId))))
    val orders = List(Claims.Order.Today(LargeJobs.Admitted), Claims.Order.Waiting(ClaimLane.of(2, 1)))
    orders.foreach { order =>
      val next = storage.reading(view => Claims.read(view, profiles, scope, order, storage.ownerIndexing(view, _, None), limits.jobs))
      assertEquals(next.plan.taken.map(_.job.id), Some(queued.last.jobId), order.toString)
    }
    assertEquals(storage.claim(profiles, scope, 300).map(_.jobId), Some(queued.last.jobId))
  }}

  test("records of transient and provider holds do not replay after the source is purged") { MongoFixture { fixture =>
    val config = Fixtures.config()
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    def next(): Claim = {
      storage.ingest("a", revision(source(), 0, question))
      storage.claim(storage.knownProfiles, ClaimScope.Owner("a"), 300).get
    }
    val transient = next()
    def holdTransient() = storage.holdTransient(transient, Some(IndexingStage.Annotation), Deadline.now + 30.seconds)
    assert(holdTransient().isInstanceOf[TransientOutcome.Held])
    assert(holdTransient().isInstanceOf[TransientOutcome.Held])
    assert(storage.mutations.mutate("a")(_.purge(transient.sessionId)))
    assertEquals(holdTransient(), TransientOutcome.Ended)
    val provider = next()
    val failure = ProviderFailure("model-http", IndexingStage.Annotation, ProviderFailureClass.Refunded, Some(1))
    def holdProvider() = storage.holdProvider(provider, failure, Deadline.now + 30.seconds)
    assert(holdProvider().isInstanceOf[ProviderOutcome.Held])
    assert(holdProvider().isInstanceOf[ProviderOutcome.Held])
    assert(storage.mutations.mutate("a")(_.purge(provider.sessionId)))
    assertEquals(holdProvider(), ProviderOutcome.Ended)
  }}

}
