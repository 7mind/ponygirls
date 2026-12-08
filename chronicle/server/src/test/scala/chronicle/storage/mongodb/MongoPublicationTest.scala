package chronicle.storage.mongodb

import chronicle.*
import java.util.UUID
import scala.concurrent.duration.*

/** Publications on the MongoDB storage: what the contract suites cannot arrange on this store, and what only this
  * store has. */
final class MongoPublicationTest extends munit.FunSuite {
  override val munitTimeout: Duration = 5.minutes
  private val config = Fixtures.config()
  private def started(fixture: MongoFixture): MongoStorage = {
    val storage = fixture.storage(config)
    storage.start(ArchiveDeclaration.of(config, IndexProfileCatalog.current(config)), _ => ())
    storage
  }
  private def staging(job: UUID, run: UUID): StoredStaging = StoredStaging(job, run, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), None, Int.MaxValue, StagedPhase.Passages, 0, None,
    invalid = false, Last.none, Vector.empty, Vector.empty, rows = false, described = false, abandoned = false, 0L)

  test("discarded embedding parts make the staged pieces of their run be written again from the first step: the staged generation of that run, while its pieces are being staged, is marked invalid at step 0 under a new revision, each time; one whose passages are being staged, an abandoned one and another run's are left as they are, and their unit writes nothing") { MongoFixture { fixture =>
    val storage = started(fixture)
    val (job, run, other) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val pieces = staging(job, run).copy(phase = StagedPhase.Pieces, step = 7, counts = Some(ProblemRows.Counts(9, 2, 300)), last = Last(1L, 1, 3L, 240L), rewritten = Vector(10L), rows = true, described = true, rev = 4L)
    val passages = staging(job, other).copy(step = 3, rev = 2L)
    val abandoned = staging(UUID.randomUUID(), run).copy(phase = StagedPhase.Pieces, step = 5, abandoned = true)
    storage.writing { unit => List(pieces, passages, abandoned).foreach(StagedDocs.insert(unit, _)) }
    def kept(of: StoredStaging): Option[StoredStaging] = storage.reading(StagedDocs.get(_, of.job, of.run))
    def head: Long = storage.reading(_.head)
    val before = head
    storage.writing(Publication.invalidate(_, job, run))
    assertEquals((kept(pieces), head), (Some(pieces.copy(step = 0, invalid = true, rev = 5L)), before + 1))
    storage.writing(Publication.invalidate(_, job, run))
    assertEquals((kept(pieces), head), (Some(pieces.copy(step = 0, invalid = true, rev = 6L)), before + 2), "a second time, where the pieces are invalid already")
    storage.writing { unit => Publication.invalidate(unit, job, other); Publication.invalidate(unit, abandoned.job, run); Publication.invalidate(unit, UUID.randomUUID(), run) }
    assertEquals((kept(passages), kept(abandoned), head), (Some(passages), Some(abandoned), before + 2))
  }}
}
