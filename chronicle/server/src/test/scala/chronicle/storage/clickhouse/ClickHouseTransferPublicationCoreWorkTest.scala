package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import io.circe.Json
import java.util.UUID
import scala.concurrent.duration.*

final class ClickHouseTransferPublicationCoreWorkTest extends munit.FunSuite with ClickHouseContentFixtures {
  import ChronicleKinds.*
  import PublicationFixtures.*

  for (referenced <- Vector(false, true)) test(s"a replacement worker prefers the flat pin's historical ${if (referenced) "reference coordinates" else "own run"}") { ClickHouseFixture { fixture =>
    val db = started(fixture)
    def once(archive: SessionArchive) = ModelFixtures.worker(archive, new Scripted, new Vectors, config, new WorkerLog().logger).once.unsafeRunSync()
    def claim() = db.claim(db.knownProfiles, ClaimScope.Owner("a"), 300).get
    val first = db.ingest("a", request(long(68)))
    val src = store(db).headSnapshot("a", first.sessionId).source
    var original = Option.empty[Claim]; var key0 = Option.empty[CheckpointKey]; var payload = Option.empty[Json]
    assert(once(new ForwardingArchive(db) {
      override def windowDecision(c: Claim, key: CheckpointKey, published: Boolean): WindowDecision = {
        if (key.window == 0) key0 = Some(key)
        db.windowDecision(c, key, published)
      }
      override def publishProblems(c: Claim, rows: ProblemRows): Boolean = {
        original = Some(c)
        payload = db.checkpoint(c, key0.get)
        db.checkpoint(c, IndexCheckpoints.annotation(c, 8, key0.get.input), payload.get)
        db.publishProblems(c, rows)
      }
    }))
    assert(payload.nonEmpty)
    def append(rev: Int, n: Int) = db.ingest("a", request(long(n), Some(src), rev))
    def key(c: Claim) = IndexCheckpoints.annotation(c, 0, key0.get.input)
    append(1,70); val flatRun = claim()
    val wanted = if (referenced) {
      val donor = original.get
      db.writing(_.put(CkRefRow.row(StoredReference(flatRun.jobId, flatRun.runId, IndexingStage.Annotation, 0, 0, key(flatRun).inputHash,
        donor.jobId, donor.runId, IndexingStage.Annotation, 8, 0, IndexCheckpoints.hash(payload.get)))))
      (donor.jobId, donor.runId, 8)
    } else { db.checkpoint(flatRun, key(flatRun), payload.get); (flatRun.jobId, flatRun.runId, 0) }
    assert(db.publishProblems(flatRun, new SyntheticRows(flatRun,1,2,config.embedding.dimensions)))
    val head = source(db, first.sessionId); val ptr = head.published.get
    val pin = ContentView(ptr.revision, Some(ptr.generation))
    val own = db.pageChunks("a",head.id,0,10,Some(pin))
    val keep = jobOf(db, flatRun.jobId)
    db.writing { v =>
      val gen = GenRow.value(v.get(Gen.name,GenRow.key(head.id,ptr.generation)).get)
      v.put(GenRow.row(gen.copy(version=None)))
      v.delete(LVer.name,LVer.key(ptr.lineage,ptr.version))
      Points.kinds.foreach(lane => v.delete(LSeg.name,LSegRow.key(Segment(ptr.lineage,lane,0,(0,0L),Points.Open,gen.id,Segment.Open))))
      v.put(SrcRow.row(head.copy(published=Some(PublishedGeneration.Flat(gen.id,gen.revision)))))
      JobRows.put(v,keep.copy(run=UUID.randomUUID()))
    }
    append(2,72); val newer = claim(); db.checkpoint(newer,key(newer),payload.get)
    val last = append(3,74); store(db).advance(301.seconds)
    assert(once(db))
    val job = jobOf(db,last.jobId)
    assertEquals(job.state,JobState.Complete)
    val actual = db.reading(_.get(CkRef.name,CkRefRow.key(job.id,job.run,IndexingStage.Annotation,0,0)).map(CkRefRow.value))
    assertEquals(actual.map(r => (r.sourceJob,r.sourceRun,r.sourceWindow)),Some(wanted))
    assertEquals(db.pageChunks("a",head.id,0,10,Some(pin)),own)
    assert(source(db,head.id).published.exists(_.generation != ptr.generation))
  }}
}
