package chronicle.storage.mongodb

import chronicle.api.JobState
import java.util.UUID
import scala.concurrent.duration.*

final class MongoTransferWorkCohortsTest extends munit.FunSuite with MongoPublicationFixtures {
  override val munitTimeout: Duration = 5.minutes

  test("a rebuild can select and replace a flat publication with no recorded publishing run") { MongoFixture { fixture =>
    val storage = started(fixture)
    val made = source(storage)
    val claim = claimed(storage)
    val id = UUID.randomUUID()
    val point = PublishedGeneration.Flat(id, claim.revision)
    val format = chronicle.api.PassageFormat.ContextAwareProblems.toString
    val old = StoredGeneration(id, made.session, claim.profile, format, None, Some(claim.runId), None, claim.revision,
      0, 0, None, None, retired = false, Some(Runs.root(id)))
    storage.writing { unit =>
      GenerationDocs.insert(unit, old, None)
      Sources.publish(unit, made.session, Some(point))
      Published.put(unit, Published.of(claim, old, 0, old.holds, Nil))
      val job = JobDocs.get(unit, claim.jobId).get
      JobDocs.put(unit, job.copy(state = JobState.Complete, until = None))
    }
    val withRun = storage.reindex.preview(claim.owner)
    storage.writing { unit =>
      GenerationDocs.collection.in(unit).put(GenerationDocs.document(old.copy(publishingRun = None), None))
    }
    val reopened = beside(fixture)
    assertEquals(publishedOf(reopened, made.session), Some(point))
    val plan = reopened.reindex.preview(claim.owner)
    assertNotEquals(plan.selectionHash, withRun.selectionHash)
    val request = UUID.randomUUID()
    reopened.reindex(claim.owner, request, plan.targetProfile, plan.selectionHash, confirm = true)
    val rebuilding = claimed(reopened)
    assert(reopened.publishProblems(rebuilding, rootRows(rebuilding, Outline.root(made.session, pieces = 0, perPassage = 1, perWindow = 1, "flat"))))
    assertEquals(reopened.reading(GenerationDocs.get(_, id, None)).map(g => (g.formatLabel, g.retired)), Some((Some(format), true)))
  } }
}
