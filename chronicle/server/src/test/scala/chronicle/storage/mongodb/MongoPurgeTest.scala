package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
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
    assert(storage.mutations.mutate("a")(_.purge(first.sessionId)))
    assertEquals(intercept[DomainError](storage.session("a", first.sessionId)).code, "not-found")
    assertEquals(intercept[DomainError](storage.ingest("a", request)).code, "gone")
    assert(!storage.publishProblems(late, ProblemsPublication.rows(ProblemPublicationFixtures.oneProblem(late))))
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
      assert(Published.get(view, first.sessionId).isEmpty)
      assert(SearchDocs.words.in(view).first(Query.all).isEmpty)
      assert(SearchDocs.vectors.in(view).first(Query.all).isEmpty)
    }
    assertEquals(intercept[DomainError](reopened.ingest("a", request)).code, "gone")
  }}
}
