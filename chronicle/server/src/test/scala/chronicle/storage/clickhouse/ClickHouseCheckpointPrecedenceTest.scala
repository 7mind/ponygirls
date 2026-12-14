package chronicle.storage.clickhouse

import chronicle.*
import io.circe.Json
import ponygirls.clickhouse.WriteView

final class ClickHouseCheckpointPrecedenceTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.*
  import PublicationFixtures.*

  override val munitTimeout = ClickHouseAdapter.LegBound
  private val input = Json.fromString("same annotation input")
  private val sibling = Json.fromString("sibling's answer")
  private val named = Json.fromString("root's answer")
  private val newer = Json.fromString("newer run's answer")
  private val retried = Json.fromString("retry's answer")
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
        val row = accepted.copy(window = window, input = key(donor, window).inputHash)
        view.put(CkptRow.row(row))
        view.put(CkHashRow.row(CkHashRow.of(donor.sessionId, donor.profile, donor.revision, row, accepted.content.get)))
      }
    }
    private def publish(of: Claim): Unit = assert(db.publishProblems(of, new SyntheticRows(of, 1, 2, config.embedding.dimensions)))
    publish(donor)
    val olderPin = source(db, donor.sessionId).published.get
    db.mutations.mutate("a")(_.retryJob(donor.jobId))
    val retry = claim(donor.revision)
    assertEquals(retry.jobId, donor.jobId)
    assertNotEquals(retry.runId, donor.runId)
    db.checkpoint(retry, key(retry, 0), retried)
    append(first.revision)
    db.fail(retry, "retry did not publish")
    val root = claim(first.revision + 1)
    db.writing(_.put(CkRefRow.row(StoredReference(root.jobId, root.runId, stage, 0, 0, key(root, 0).inputHash,
      donor.jobId, donor.runId, stage, preceding, 0, IndexCheckpoints.hash(named)))))
    publish(root)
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
      val startedAt = load
      val (result, elapsed) = timed(db.windowWork(scene.reader, key(scene.reader, 0)))
      println(s"ordinary reuse, ${preceding + 3} postings: $elapsed ms, load $startedAt -> $load")
      assertEquals(result, Some(WindowWork.Reused(named)))
      assertEquals(reference(db, scene.reader).map(r => (r.sourceJob, r.sourceRun, r.sourceWindow)),
        Some((scene.donor.jobId, scene.donor.runId, preceding)))
    }
  }

  test("the writer ranks against its own publication, not the snapshot winner") { ClickHouseFixture { fixture =>
    var beforeWriter: () => Unit = () => ()
    val seam = new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A = {
        if (name == Units.WindowWork) beforeWriter()
        work
      }
      def left(name: String): Unit = ()
    }
    val db = fixture.storage(fixture.engine(), config, fixture.limits, seam)
    db.start(declared(), _ => ())
    val scene = new Scene(db, 1)
    val current = source(db, scene.reader.sessionId)
    // Both pins were published. Change only the selected pin between reading and opening the fenced unit.
    beforeWriter = () => db.writing(_.put(SrcRow.row(current.copy(published = Some(scene.olderPin)))))
    assertEquals(db.windowWork(scene.reader, key(scene.reader, 0)), Some(WindowWork.Reused(sibling)))
    assertEquals(reference(db, scene.reader).map(r => (r.sourceJob, r.sourceRun, r.sourceWindow)),
      Some((scene.donor.jobId, scene.donor.runId, 0)))
  }}

  test("the combined ranking budget refuses whole without naming any checkpoint") { ClickHouseFixture { fixture =>
    val db = started(fixture)
    val scene = new Scene(db, Checkpoints.ReuseRows)
    val before = slots(fixture)
    val startedAt = load
    val (error, elapsed) = timed(intercept[DomainError](db.windowWork(scene.reader, key(scene.reader, 0))))
    println(s"ordinary reuse refusal, ${Checkpoints.ReuseRows + 3} postings: $elapsed ms, load $startedAt -> $load")
    assertEquals(error.code, "read-budget")
    assertEquals(reference(db, scene.reader), None)
    assertEquals(slots(fixture), before)
  }}
}
