package chronicle.storage.clickhouse

import chronicle.*
import io.circe.Json
import java.util.UUID

final class ClickHouseCheckpointPrecedenceTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.*
  import PublicationFixtures.*

  override val munitTimeout = ClickHouseAdapter.LegBound
  private val input = Json.fromString("same annotation input")
  private val sibling = Json.fromString("sibling's answer")
  private val named = Json.fromString("root's answer")
  private val newer = Json.fromString("newer run's answer")
  private val stage = IndexingStage.Annotation
  private def key(claim: Claim, window: Int): CheckpointKey = IndexCheckpoints.annotation(claim, window, input)
  private def reference(db: ClickHouseStorage, claim: Claim): Option[StoredReference] =
    db.reading(_.get(CkRef.name, CkRefRow.key(claim.jobId, claim.runId, stage, 0, 0)).map(CkRefRow.value))

  private class Scene(db: ClickHouseStorage, preceding: Int) {
    private val first = db.ingest("a", request(long(68)))
    private val src = store(db).headSnapshot("a", first.sessionId).source
    private def claim(revision: Int): Claim = {
      val next = db.claim(db.knownProfiles, ClaimScope.Owner("a"), 300).get
      assertEquals(next.revision, revision)
      next
    }
    private def append(expected: Int): Unit = { db.ingest("a", request(long(68 + expected + 1), Some(src), expected)); () }
    val donor = claim(first.revision)
    db.checkpoint(donor, key(donor, 0), sibling)
    db.checkpoint(donor, key(donor, preceding), named)
    if (preceding > 1) db.writing { view =>
      val firstKey = CkptRow.key(donor.jobId, donor.runId, stage, 0, 0)
      val accepted = CkptRow.value(view.get(Ckpt.name, firstKey).get)
      // Repeat the accepted content at earlier coordinates without staging an identical value for each one.
      (1 until preceding).foreach { window =>
        val row = accepted.copy(window = window)
        view.put(CkptRow.row(row))
        view.put(CkHashRow.row(CkHashRow.of(donor.sessionId, donor.profile, donor.revision, row, accepted.content.get)))
      }
    }
    append(first.revision)
    db.fail(donor, "test failure of the earlier attempt")
    val root = claim(first.revision + 1)
    db.writing { view =>
      view.put(CkRefRow.row(StoredReference(root.jobId, root.runId, stage, 0, 0, key(root, 0).inputHash,
        donor.jobId, donor.runId, stage, preceding, 0, IndexCheckpoints.hash(named))))
      // The job now points at another run, as after a retry; the root still names the ended run.
      JobRows.put(view, jobOf(db, donor.jobId).copy(run = UUID.randomUUID()))
    }
    assert(db.publishProblems(root, new SyntheticRows(root, 1, 2, config.embedding.dimensions)))
    assert(source(db, root.sessionId).published.exists(_.isInstanceOf[PublishedGeneration.Lineage]))
    append(root.revision)
    val unrelated = claim(root.revision + 1)
    db.checkpoint(unrelated, key(unrelated, 0), newer)
    append(unrelated.revision)
    db.fail(unrelated, "test failure of the newer attempt")
    val reader = claim(unrelated.revision + 1)
  }

  for (preceding <- List(1, Checkpoints.Candidates)) test(s"ordinary reuse prefers the lineage root's exact historical reference after $preceding sibling postings") {
    ClickHouseFixture { fixture =>
      val db = started(fixture)
      val scene = new Scene(db, preceding)
      val (result, elapsed) = timed(db.windowWork(scene.reader, key(scene.reader, 0)))
      println(s"ordinary reuse, $preceding siblings: $elapsed ms at load $load")
      assertEquals(result, Some(WindowWork.Reused(named)))
      assertEquals(reference(db, scene.reader).map(r => (r.sourceJob, r.sourceRun, r.sourceWindow)),
        Some((scene.donor.jobId, scene.donor.runId, preceding)))
    }
  }
}
