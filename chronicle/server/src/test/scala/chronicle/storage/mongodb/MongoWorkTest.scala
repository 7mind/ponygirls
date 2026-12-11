package chronicle.storage.mongodb

import chronicle.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import org.bson.{BsonDocument, BsonNull, BsonValue}
import ponygirls.mongodb.{Doc, MongoFailure}
import scala.jdk.CollectionConverters.*
import scala.util.Random

/** The accepted work of the runs on the MongoDB storage (Work and the operations of CheckpointPorts over it), under
  * claims that the cases make of jobs they plant: what a document of accepted work holds, a checkpoint's and a
  * reference's, and that one which was not written so cannot be read; accepted work put if absent, compared if
  * present and never changed, with its value beside it; a value held to its hash; another run's work taken by a
  * reference, which candidates there are and in which order, and how a reference is read; the unit that records a
  * reference between two processes; the removal of a window's parts, verified first and within its bounds; and the
  * names of the units. What every store has of accepted work is IndexCheckpointsContract's and WindowReuseContract's. */
final class MongoWorkTest extends MongoCheckpointCases {
  private val nothing: BsonValue = BsonNull.VALUE
  private def hash(value: Json): String = IndexCheckpoints.hash(value)
  private def at(claim: Claim, key: CheckpointKey): Coordinates = Coordinates.of(claim, key)
  private def workKey(claim: Claim, key: CheckpointKey): String = s"${claim.jobId}/${claim.runId}/${key.stage}/${ten(key.window)}/${ten(key.part)}"
  private def held(storage: MongoStorage, claim: Claim, key: CheckpointKey): Option[StoredWork] = storage.reading(Work.get(_, at(claim, key)))
  private def unreadable(body: => Any)(using munit.Location): Unit = assertEquals(intercept[MongoFailure](body).code, "stored-row")
  private val lost = DomainError("internal", "checkpoint reference does not name its accepted output")
  private val corrupt = DomainError("internal", "corrupt checkpoint output")
  /** The chunk `number` of the value of the claim's checkpoint at `key`, written as `text`. */
  private def chunk(storage: MongoStorage, claim: Claim, key: CheckpointKey, number: Int, text: String): Unit =
    storage.writing(_.in("ch_values").put(Doc("_id" -> Doc.text(Values.ofWork(at(claim, key)).key(number)), "text" -> Doc.text(text))))

  test("a document of accepted work holds what a run holds at its coordinates, under <job>/<run>/<stage>/<window>/<part>: of its own checkpoint the hashes of its input and of its output, its job's source, profile and revision, its content hash or null and the chunks of its value; of its reference the hash of the input it was taken for, the output and the key of the checkpoint it names; read back each is what was written, and a checkpoint's value is a value of its own") { MongoFixture { fixture =>
    val storage = started(fixture)
    val first = claimed(storage)
    val source = first.job.source
    val (key, slice) = (decision(first.claim, 2), part(first.claim, 2, 1))
    storage.checkpoint(first.claim, key, value("decision"))
    storage.checkpoint(first.claim, slice, value("vectors"))
    val next = claimed(storage, source, 2)
    val taken = decision(next.claim, 2)
    assertEquals((taken.contentHash, taken.inputHash == key.inputHash), (key.contentHash, false), "one content, and an input hash of each run")
    assertEquals(storage.windowWork(next.claim, taken), Some(WindowWork.Reused(value("decision"))))
    def document(claim: Claim, of: CheckpointKey, kind: String, output: Json, revision: Int, content: BsonValue, chunks: BsonValue, named: BsonValue): BsonDocument =
      Doc("_id" -> Doc.text(workKey(claim, of)), "kind" -> Doc.text(kind), "stage" -> Doc.text(of.stage.toString), "input" -> Doc.text(of.inputHash), "output" -> Doc.text(hash(output)),
        "source" -> Doc.text(source.toString), "profile" -> Doc.text(profile), "revision" -> Doc.int(revision), "content" -> content, "chunks" -> chunks, "named" -> named)
    assertEquals(rows(fixture, Work.collection).toSet, Set(document(first.claim, key, "own", value("decision"), 1, Doc.text(key.contentHash.get), Doc.int(1), nothing),
      document(first.claim, slice, "own", value("vectors"), 1, nothing, Doc.int(1), nothing),
      document(next.claim, taken, "reference", value("decision"), 2, nothing, nothing, Doc.text(workKey(first.claim, key)))))
    val own = StoredCheckpoint(at(first.claim, key), key.inputHash, hash(value("decision")), source, profile, 1, key.contentHash, 1)
    val reference = StoredReference(at(next.claim, taken), taken.inputHash, hash(value("decision")), source, profile, 2, at(first.claim, key))
    assertEquals((held(storage, first.claim, key), held(storage, first.claim, slice).map(_.at), held(storage, next.claim, taken)), (Some(own), Some(at(first.claim, slice)), Some(reference)))
    assertEquals(rows(fixture, Values.collection).toSet, Set(Doc("_id" -> Doc.text(Values.ofWork(at(first.claim, key)).key(0)), "text" -> Doc.text(value("decision").noSpaces)),
      Doc("_id" -> Doc.text(Values.ofWork(at(first.claim, slice)).key(0)), "text" -> Doc.text(value("vectors").noSpaces))))
  }}

  test("a document of accepted work that the storage did not write so is stored-row, never a default: a field that is missing or of another type, a kind that is none, a stage that is not the key's, a checkpoint that names a checkpoint or states no chunks, a reference that holds a content hash or chunks or names none, and a key or a name that is not of the five components the keys are written with") {
    val (job, run, source) = (UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID())
    val own = StoredCheckpoint(Coordinates(job, run, IndexingStage.Embedding, 3, 1), "input", "output", source, profile, 4, Some("content"), 2)
    val reference = StoredReference(Coordinates(job, run, IndexingStage.Annotation, 3, 0), "input", "output", source, profile, 4, Coordinates(UUID.randomUUID(), UUID.randomUUID(), IndexingStage.Annotation, 5, 0))
    val (checkpoint, referring) = (Work.document(own), Work.document(reference))
    assertEquals((Work.work(checkpoint), Work.work(referring), Work.work(Work.document(own.copy(content = None)))), (own, reference, own.copy(content = None)))
    assertEquals(own.at.key, s"$job/$run/Embedding/${ten(3)}/${ten(1)}")
    def changed(written: BsonDocument)(change: BsonDocument => Any): BsonDocument = { val other = written.clone(); change(other); other }
    val fields = List("kind", "stage", "input", "output", "source", "profile", "revision", "content", "chunks", "named")
    for (written <- List(checkpoint, referring); field <- fields) unreadable(Work.work(changed(written)(_.remove(field))))
    val named = referring.getString("named").getValue
    List[BsonDocument => Any](_.put("kind", Doc.text("neither")), _.put("stage", Doc.text("Annotation")), _.put("stage", Doc.int(1)), _.put("named", Doc.text(named)), _.put("chunks", nothing),
      _.put("chunks", Doc.long(2L)), _.put("revision", Doc.text("4")),
      _.put("source", Doc.text("no id")), _.put("content", Doc.int(1)), _.put("_id", Doc.text(s"$job/$run/Embedding/${ten(3)}")), _.put("_id", Doc.text(s"$job/$run/Indexing/${ten(3)}/${ten(1)}")),
      _.put("_id", Doc.text(s"$job/$run/Embedding/3/${ten(1)}")), _.put("_id", Doc.text(s"$job/${run.toString.toUpperCase}/Embedding/${ten(3)}/${ten(1)}")))
      .foreach(change => unreadable(Work.work(changed(checkpoint)(change))))
    List[BsonDocument => Any](_.put("content", Doc.text("content")), _.put("chunks", Doc.int(1)), _.put("named", nothing), _.put("named", Doc.text(named.dropRight(11))),
      _.put("named", Doc.text(named + "/" + ten(0))), _.put("named", Doc.int(1)), _.put("kind", Doc.text("own")))
      .foreach(change => unreadable(Work.work(changed(referring)(change))))
  }

  test("accepted work is put if absent and compared if present, and never changed: the same output accepted again writes nothing and moves no head, another output and another input are internal, and the first write decides the content hash under which another run may take it; a read for another input is a mismatch of the checkpoint's identity; an accepted part is progress of the attempt") { MongoFixture { fixture =>
    val storage = started(fixture)
    val claim = claimed(storage).claim
    val key = decision(claim, 0)
    assertEquals((storage.checkpoint(claim, key), MongoAttempt.of(claim).progressed), (None, false))
    val before = head(storage)
    storage.checkpoint(claim, key.copy(contentHash = None), value("first"))
    assertEquals((head(storage), MongoAttempt.of(claim).progressed), (before + 1, true))
    val stored = kept(fixture)
    storage.checkpoint(claim, key, value("first"))
    storage.checkpoint(claim, key.copy(contentHash = Some(Wire.hash("another content"))), value("first"))
    assertEquals((kept(fixture), head(storage)), (stored, before + 1))
    assertEquals(held(storage, claim, key), Some(StoredCheckpoint(at(claim, key), key.inputHash, hash(value("first")), claim.sessionId, profile, 1, None, 1)))
    val immutable = DomainError("internal", "immutable checkpoint output mismatch")
    assertEquals(refusal(storage.checkpoint(claim, key, value("another"))), immutable)
    assertEquals(refusal(storage.checkpoint(claim, key, Json.Null)), immutable)
    assertEquals(refusal(storage.checkpoint(claim, key.copy(inputHash = Wire.hash("another input")), value("first"))), immutable)
    assertEquals((kept(fixture), head(storage)), (stored, before + 1))
    assertEquals(storage.checkpoint(claim, key), Some(value("first")))
    intercept[CheckpointInputMismatch](storage.checkpoint(claim, key.copy(inputHash = Wire.hash("another input"))))
    intercept[CheckpointInputMismatch](storage.windowWork(claim, key.copy(inputHash = Wire.hash("another input"))))
    // A value is kept as the text of its compact form: a number keeps its lexeme.
    val vectors = CheckpointJson.vectors(List(List(1e-10, -0.0, 1.25), List(1e20, 2.5, -3.0)))
    storage.checkpoint(claim, part(claim, 0, 0), vectors)
    assertEquals(rows(fixture, Values.collection).map(_.getString("text").getValue).toSet, Set(value("first").noSpaces, vectors.noSpaces))
    assertEquals(storage.checkpoint(claim, part(claim, 0, 0)).map(_.noSpaces), Some("[[1.0E-10,-0.0,1.25],[1.0E20,2.5,-3.0]]"))
    // A claim that is not current reads and writes nothing.
    val gone = claim.copy(fence = claim.fence + 1)
    assertEquals(List(refusal(storage.checkpoint(gone, key)), refusal(storage.checkpoint(gone, key, value("first"))), refusal(storage.windowWork(gone, key))), List.fill(3)(stale))
  }}

  test("a value is held to the hash it was accepted with: a checkpoint whose chunks are another value, or no value at all, is a corrupt part, internal, and one whose chunks are not all there a fault of the store, stored-row; neither is ever answered") { MongoFixture { fixture =>
    val storage = started(fixture, bounded(CheckpointLimits(chunkChars = 8, valueChunks = 64, windowParts = 10, candidates = 10, superseded = 4096)))
    val claim = claimed(storage).claim
    val key = decision(claim, 0)
    val accepted = value("a decision of some length")
    storage.checkpoint(claim, key, accepted)
    val chunks = Values.cut(accepted.noSpaces, 8)
    assert(chunks.size > 2, chunks.toString)
    assertEquals(storage.checkpoint(claim, key), Some(accepted))
    chunk(storage, claim, key, 1, "another!")
    assertEquals(List(refusal(storage.checkpoint(claim, key)), refusal(storage.windowWork(claim, key)), refusal(storage.windowDecision(claim, key, false))), List.fill(3)(corrupt))
    chunk(storage, claim, key, 1, chunks(1))
    assertEquals(storage.checkpoint(claim, key), Some(accepted))
    // The chunks of another value, whole.
    val other = Values.cut(value("another decision, as long").noSpaces, 8)
    assertEquals(other.size, chunks.size)
    other.zipWithIndex.foreach((text, number) => chunk(storage, claim, key, number, text))
    assertEquals(refusal(storage.checkpoint(claim, key)), corrupt)
    chunks.zipWithIndex.foreach((text, number) => chunk(storage, claim, key, number, text))
    storage.writing(unit => { Values.collection.in(unit).delete(Values.ofWork(at(claim, key)).key(chunks.size - 1)); () })
    assertEquals(List(failed(storage.checkpoint(claim, key)), failed(storage.windowWork(claim, key))), List.fill(2)((StorageFailureClass.Fault, Some("stored-row"))))
    // The same output accepted again is compared by its hash alone, and is not kept a second time.
    storage.checkpoint(claim, key, accepted)
    assertEquals(failed(storage.checkpoint(claim, key)), (StorageFailureClass.Fault, Some("stored-row")))
  }}

  test("another run's accepted work for the key's content hash is taken by a reference that names the checkpoint and the output it held: Reused, the reference recorded at the key's coordinates in one unit, and from then on the run's accepted work, read through the reference; a miss writes nothing: a key without a content hash, a content hash that nothing was accepted for, work of the run itself, of another source, of another profile or of another stage; a reference is no work to take, and no work is accepted beside one") { MongoFixture { fixture =>
    val storage = started(fixture)
    val first = claimed(storage)
    val source = first.job.source
    storage.checkpoint(first.claim, decision(first.claim, 0), value("first 0"))
    val next = claimed(storage, source, 2)
    val key = decision(next.claim, 0)
    // What is no work to take.
    val elsewhere = claimed(storage)
    storage.checkpoint(elsewhere.claim, decision(elsewhere.claim, 3), value("another source"))
    val foreign = StoredCheckpoint(Coordinates(UUID.randomUUID(), UUID.randomUUID(), IndexingStage.Annotation, 4, 0), Wire.hash("input"), hash(value("another profile")), source, "another-profile", 1,
      decision(next.claim, 4).contentHash, 1)
    storage.writing(Work.inserting(foreign).and(Values.writing(foreign.place, Vector(value("another profile").noSpaces))).write)
    val embedded = part(first.claim, 5, 0).copy(contentHash = decision(first.claim, 5).contentHash)
    storage.checkpoint(first.claim, embedded, value("an embedding part"))
    val before = (kept(fixture), head(storage))
    assertEquals(storage.windowWork(next.claim, key.copy(contentHash = None)), None)
    assertEquals(storage.windowWork(next.claim, decision(next.claim, 7)), None)
    assertEquals(storage.windowWork(next.claim, decision(next.claim, 3)), None, "another source's")
    assertEquals(storage.windowWork(next.claim, decision(next.claim, 4)), None, "another profile's")
    assertEquals(storage.windowWork(next.claim, decision(next.claim, 5)), None, "another stage's")
    assertEquals(storage.windowWork(first.claim, decision(first.claim, 0)), Some(WindowWork.Accepted(value("first 0"))))
    assertEquals(storage.windowWork(first.claim, decision(first.claim, 0).copy(window = 9)), None, "the run's own work of another window")
    assertEquals((kept(fixture), head(storage)), before)
    // The work is taken, by a reference.
    assertEquals(storage.windowWork(next.claim, key), Some(WindowWork.Reused(value("first 0"))))
    val reference = StoredReference(at(next.claim, key), key.inputHash, hash(value("first 0")), source, profile, 2, at(first.claim, decision(first.claim, 0)))
    assertEquals((head(storage), held(storage, next.claim, key), kept(fixture) -- before._1.keySet), (before._2 + 1, Some(reference), Map(("ch_work", reference.at.key) -> Work.document(reference))))
    assertEquals((storage.windowWork(next.claim, key), storage.checkpoint(next.claim, key)), (Some(WindowWork.Accepted(value("first 0"))), Some(value("first 0"))))
    assertEquals(head(storage), before._2 + 1)
    assertEquals(refusal(storage.checkpoint(next.claim, key, value("own"))), DomainError("internal", "checkpoint coordinates hold a reference"))
    assertEquals(refusal(storage.acceptAnnotation(next.claim, key, 1, 0, value("own"))), DomainError("internal", "checkpoint coordinates hold a reference"))
    // A third run takes the checkpoint itself, never the reference to it.
    val third = claimed(storage, source, 3)
    assertEquals(storage.windowWork(third.claim, decision(third.claim, 0)), Some(WindowWork.Reused(value("first 0"))))
    assertEquals(held(storage, third.claim, decision(third.claim, 0)).collect { case taken: StoredReference => taken.named }, Some(reference.named))
    // A legacy hashed part is still readable at its exact coordinates but never reused across runs.
    val after = (kept(fixture), head(storage))
    assertEquals(refusal(storage.windowWork(next.claim, part(next.claim, 5, 0).copy(contentHash = embedded.contentHash))).code, "internal")
    assertEquals(storage.checkpoint(first.claim, embedded), Some(value("an embedding part")))
    assertEquals((kept(fixture), head(storage)), after)
    // The old release's exact embedding reference remains readable, but does not permit another part reuse.
    val legacy = part(next.claim, 5, 0).copy(contentHash = embedded.contentHash)
    storage.writing(Work.inserting(StoredReference(at(next.claim, legacy), legacy.inputHash, hash(value("an embedding part")), source,
      profile, 2, at(first.claim, embedded))).write)
    assertEquals(storage.checkpoint(next.claim, legacy), Some(value("an embedding part")))
    for (key <- List(legacy, legacy.copy(contentHash = None)))
      assertEquals(storage.windowWork(next.claim, key), Some(WindowWork.Accepted(value("an embedding part"))))
    assertEquals(storage.windowWork(first.claim, embedded), Some(WindowWork.Accepted(value("an embedding part"))))
    intercept[CheckpointInputMismatch](storage.windowWork(next.claim, legacy.copy(inputHash = Wire.hash("wrong holder input"))))
  }}

  test("the order of reusable work: of the key's stage and never of the claim's own run; first what the published lineage accepted, then the newest revision's, then in the order of job, run, window and part") {
    val random = new Random(20261208L)
    val claim = claimOf(StoredJob(UUID.randomUUID(), UUID.randomUUID(), "a", 9, profile, chronicle.api.JobState.Running, 1L, UUID.randomUUID(), 1, None, None, None, 0, None, 0L, 0L, None, None, 0, 0L))
    val key = decision(claim, 0)
    val (low, high, older, oldest) = (new UUID(1L, 0L), new UUID(2L, 0L), new UUID(0L, 5L), new UUID(0L, 6L))
    def candidate(job: UUID, run: UUID, revision: Int, window: Int, part: Int, stage: IndexingStage = IndexingStage.Annotation): StoredCheckpoint =
      StoredCheckpoint(Coordinates(job, run, stage, window, part), "input", "output", claim.sessionId, profile, revision, key.contentHash, 1)
    // In the order in which they are taken, where the lineage accepted none.
    val ordered = Vector(candidate(low, low, 3, 0, 0), candidate(low, low, 3, 0, 1), candidate(low, low, 3, 1, 0), candidate(low, high, 3, 0, 0), candidate(high, low, 3, 0, 0),
      candidate(older, low, 2, 0, 0), candidate(oldest, low, 1, 0, 0))
    val own = candidate(claim.jobId, claim.runId, 9, 0, 0)
    val embedded = candidate(low, low, 8, 0, 0, IndexingStage.Embedding)
    def reusable(candidates: Vector[StoredCheckpoint], lineage: StoredCheckpoint => Boolean): Option[StoredCheckpoint] = Work.reusable(claim, key, candidates, asked => {
      assertEquals(asked.toSet, candidates.toSet - own - embedded, "the lineage is asked about the work that may be taken")
      lineage
    })
    ordered.indices.foreach { from =>
      val left = ordered.drop(from)
      (1 to 5).foreach(_ => assertEquals(reusable(random.shuffle(left :+ own :+ embedded), _ => false), Some(left.head), s"from $from"))
    }
    assertEquals(reusable(Vector(own, embedded), _ => false), None)
    assertEquals(Work.reusable(claim, key, Vector.empty, _ => _ => fail("no candidate, no question")), None)
    // What the published lineage accepted comes first, whatever its revision; among several of them the order is the same.
    assertEquals(reusable(random.shuffle(ordered), _ == ordered.last), Some(ordered.last))
    assertEquals(reusable(random.shuffle(ordered), Set(ordered(5), ordered.last)), Some(ordered(5)))
    assertEquals(reusable(random.shuffle(ordered :+ own :+ embedded), _ => true), Some(ordered.head))
    // The job of a claim's own run under another run is another run's.
    assertEquals(reusable(Vector(candidate(claim.jobId, low, 9, 0, 0)), _ => false).map(_.at.run), Some(low))
  }

  test("among the runs that hold work for one content hash the newest revision's is taken, whichever was accepted first, and where the candidates read are bounded they are the first in the order of their keys of those that the claim's run may take: of the key's stage, and of another run") { MongoFixture { fixture =>
    val storage = started(fixture, bounded(CheckpointLimits(chunkChars = 1024, valueChunks = 4, windowParts = 10, candidates = 2, superseded = 4096)))
    val source = planted(storage)
    val holders = (1 to 3).map(revision => claimed(storage, source, revision))
    List(2, 0, 1).foreach(index => storage.checkpoint(holders(index).claim, decision(holders(index).claim, 0), value(s"revision ${index + 1}")))
    val reader = claimed(storage, source, 4)
    // Two candidates are read of the three: those of the two jobs whose keys come first.
    val read = holders.sortBy(_.job.id.toString)(using Keys.textOrder).take(2)
    val newest = read.maxBy(_.job.revision)
    def candidates(of: Claim, stage: IndexingStage): Vector[UUID] =
      storage.reading(Work.candidates(_, source, profile, decision(reader.claim, 0).contentHash.get, stage, of.jobId -> of.runId, 2)).map(_.at.job)
    assertEquals(candidates(reader.claim, IndexingStage.Annotation), read.map(_.job.id).toVector)
    // The bound is of the checkpoints that the claim's run may take: its own and those of another stage take no
    // place among them, whatever the order of the keys.
    assertEquals(candidates(read.head.claim, IndexingStage.Annotation), holders.filterNot(_ == read.head).sortBy(_.job.id.toString)(using Keys.textOrder).map(_.job.id).toVector)
    assertEquals(candidates(reader.claim, IndexingStage.Embedding), Vector.empty)
    holders.foreach(holder => storage.checkpoint(holder.claim, part(holder.claim, 0, 0).copy(contentHash = decision(reader.claim, 0).contentHash), value("vectors")))
    assertEquals(candidates(reader.claim, IndexingStage.Annotation), read.map(_.job.id).toVector)
    assertEquals(candidates(reader.claim, IndexingStage.Embedding), read.map(_.job.id).toVector)
    assertEquals(storage.windowWork(reader.claim, decision(reader.claim, 0)), Some(WindowWork.Reused(value(s"revision ${newest.job.revision}"))))
    assertEquals(held(storage, reader.claim, decision(reader.claim, 0)).collect { case taken: StoredReference => taken.named.job }, Some(newest.job.id))
    // Under a bound that reads them all, the newest of all.
    val wide = fixture.storage(fixture.store(), config, Limits.production, UnitSeam.none)
    val later = claimed(storage, source, 5)
    assertEquals(wide.windowWork(later.claim, decision(later.claim, 0)), Some(WindowWork.Reused(value("revision 3"))))
  }}

  test("a reference is read while the checkpoint it names holds the output that the reference recorded and, where the key carries a content hash, was accepted under it; a key without a content hash reads whatever its reference names; a reference recorded for another input is a mismatch of the checkpoint's identity; one whose checkpoint is gone, holds another output, was accepted under another content hash or is itself a reference is internal, and never another lookup") { MongoFixture { fixture =>
    val storage = started(fixture)
    val first = claimed(storage)
    val named = decision(first.claim, 0)
    storage.checkpoint(first.claim, named, value("first"))
    val next = claimed(storage, first.job.source, 2)
    val key = decision(next.claim, 0)
    assertEquals(storage.windowWork(next.claim, key), Some(WindowWork.Reused(value("first"))))
    assertEquals((storage.checkpoint(next.claim, key), storage.checkpoint(next.claim, key.copy(contentHash = None))), (Some(value("first")), Some(value("first"))))
    intercept[CheckpointInputMismatch](storage.checkpoint(next.claim, key.copy(inputHash = Wire.hash("another input"))))
    assertEquals(refusal(storage.checkpoint(next.claim, key.copy(contentHash = Some(Wire.hash("another content"))))), lost)
    // The named checkpoint is discarded by its run: every later read of the reference is a fault.
    assertEquals(storage.discardCheckpoints(first.claim, IndexingStage.Annotation, 0), 1)
    assertEquals(List(refusal(storage.checkpoint(next.claim, key)), refusal(storage.windowWork(next.claim, key)), refusal(storage.checkpoint(next.claim, key.copy(contentHash = None)))), List.fill(3)(lost))
    // Another output at the named coordinates is not what the reference recorded; the output it recorded is.
    storage.checkpoint(first.claim, named, value("another"))
    assertEquals(refusal(storage.checkpoint(next.claim, key)), lost)
    assertEquals(storage.discardCheckpoints(first.claim, IndexingStage.Annotation, 0), 1)
    storage.checkpoint(first.claim, named, value("first"))
    assertEquals(storage.checkpoint(next.claim, key), Some(value("first")))
    // A reference names a checkpoint, never a reference.
    val third = claimed(storage, first.job.source, 3)
    val through = decision(third.claim, 0)
    storage.writing(Work.inserting(StoredReference(at(third.claim, through), through.inputHash, hash(value("first")), first.job.source, profile, 3, at(next.claim, key))).write)
    assertEquals(refusal(storage.checkpoint(third.claim, through)), lost)
  }}

  test("the unit that records a reference decides again in its own state: where another process recorded the run's reference after this read found the work to take, the unit finds the run's accepted work and writes nothing; where it did so after the unit's state was taken, the unit is refused for the other writer and, made again, answers the accepted work; where the work was discarded meanwhile there is nothing to take; and where a newer revision's work appeared, that is taken, its value read in the unit") { MongoFixture { fixture =>
    val seam = new Around
    val storage = started(fixture, Limits.production, seam)
    val other = fixture.storage(config)
    val first = claimed(storage)
    val source = first.job.source
    (0 to 3).foreach(window => storage.checkpoint(first.claim, decision(first.claim, window), value(s"first $window")))
    val next = claimed(storage, source, 2)
    def key(window: Int): CheckpointKey = decision(next.claim, window)
    /** `meanwhile` once, at `place` of the unit `name`. */
    def once(place: (String => Unit) => Unit, name: String)(meanwhile: => Unit): Unit = place(made => if (made == name) { place(_ => ()); meanwhile })
    val before = head(storage)
    once(seam.asked = _, Units.WindowWork)(assertEquals(other.windowWork(next.claim, key(0)), Some(WindowWork.Reused(value("first 0")))))
    assertEquals((storage.windowWork(next.claim, key(0)), head(storage)), (Some(WindowWork.Accepted(value("first 0"))), before + 1))
    once(seam.before = _, Units.WindowWork)(assertEquals(other.windowWork(next.claim, key(1)), Some(WindowWork.Reused(value("first 1")))))
    assertEquals(failed(storage.windowWork(next.claim, key(1)))._1, StorageFailureClass.ConflictWithWriter)
    assertEquals((storage.windowWork(next.claim, key(1)), head(storage)), (Some(WindowWork.Accepted(value("first 1"))), before + 2))
    // The work is gone when the unit opens. The read of a decision records under a name of its own.
    once(seam.asked = _, Units.WindowDecision)(assertEquals(other.discardCheckpoints(first.claim, IndexingStage.Annotation, 2), 1))
    assertEquals(storage.windowDecision(next.claim, key(2), false), WindowDecision.Undecided)
    assertEquals((held(storage, next.claim, key(2)), head(storage)), (None, before + 3))
    // A newer revision's work for the content of window 3 appears: the unit takes that, and reads its value itself.
    val later = claimed(storage, source, 3)
    once(seam.asked = _, Units.WindowWork)(other.checkpoint(later.claim, decision(later.claim, 3), value("later 3")))
    assertEquals(storage.windowWork(next.claim, key(3)), Some(WindowWork.Reused(value("later 3"))))
    assertEquals(held(storage, next.claim, key(3)), Some(StoredReference(at(next.claim, key(3)), key(3).inputHash, hash(value("later 3")), source, profile, 2, at(later.claim, decision(later.claim, 3)))))
  }}

  test("discardCheckpoints removes what the run holds of one window and stage, its checkpoints with the chunks of their values and its references, in one unit, and answers how many parts; the run's other windows and stages and every other run keep theirs; made again it finds none and writes nothing; a stage that holds no part of a window, and a window before the first, are internal once the claim was judged") { MongoFixture { fixture =>
    val storage = started(fixture, bounded(CheckpointLimits(chunkChars = 8, valueChunks = 64, windowParts = 10, candidates = 10, superseded = 4096)))
    val first = claimed(storage)
    storage.checkpoint(first.claim, decision(first.claim, 0), value("first 0"))
    val claim = claimed(storage, first.job.source, 2).claim
    assertEquals(storage.windowWork(claim, decision(claim, 0)), Some(WindowWork.Reused(value("first 0"))))
    val vectors = value("vectors of some length")
    val chunks = Values.cut(vectors.noSpaces, 8).size
    val parts = List(part(claim, 0, 0), part(claim, 0, 1), part(claim, 1, 0))
    parts.foreach(storage.checkpoint(claim, _, vectors))
    storage.checkpoint(claim, decision(claim, 1), value("next 1"))
    val before = (kept(fixture), head(storage))
    assertEquals(storage.discardCheckpoints(claim, IndexingStage.Embedding, 0), 2)
    val gone = parts.take(2).flatMap(key => ("ch_work" -> workKey(claim, key)) +: (0 until chunks).map(number => "ch_values" -> Values.ofWork(at(claim, key)).key(number))).toSet
    assertEquals((chunks > 2, head(storage), before._1.keySet -- kept(fixture).keySet, kept(fixture)), (true, before._2 + 1, gone, before._1 -- gone))
    assertEquals((storage.discardCheckpoints(claim, IndexingStage.Embedding, 0), head(storage)), (0, before._2 + 1))
    assertEquals(parts.map(storage.checkpoint(claim, _)), List(None, None, Some(vectors)))
    // A reference is a part of its window: it goes, and the checkpoint that it named stays its run's.
    assertEquals(storage.discardCheckpoints(claim, IndexingStage.Annotation, 0), 1)
    assertEquals((held(storage, claim, decision(claim, 0)), storage.checkpoint(first.claim, decision(first.claim, 0)), storage.checkpoint(claim, decision(claim, 1))),
      (None, Some(value("first 0")), Some(value("next 1"))))
    assertEquals(storage.windowWork(claim, decision(claim, 0)), Some(WindowWork.Reused(value("first 0"))), "and is taken again")
    val invalid = DomainError("internal", "invalid checkpoint window")
    assertEquals(List(refusal(storage.discardCheckpoints(claim, IndexingStage.Publication, 0)), refusal(storage.discardCheckpoints(claim, IndexingStage.Embedding, -1))), List(invalid, invalid))
    val earlier = claim.copy(fence = claim.fence - 1)
    assertEquals(List(IndexingStage.Embedding -> 1, IndexingStage.Publication -> 0, IndexingStage.Embedding -> -1).map((stage, window) => refusal(storage.discardCheckpoints(earlier, stage, window))),
      List.fill(3)(stale))
    assertEquals(storage.checkpoint(claim, parts(2)), Some(vectors), "a claim that is not current removes nothing")
  }}

  test("a corrupt part is a fault and keeps all: every part's value is held to its hash before anything is removed, the parts that the read held and a part that was accepted between the read and the unit; a window whose parts and chunks are more than a unit holds is refused unit-too-large, and a window of more parts than a window may have is internal; each keeps the window as it is") { MongoFixture { fixture =>
    val seam = new Around
    val checkpoints = CheckpointLimits(chunkChars = 8, valueChunks = 64, windowParts = 3, candidates = 10, superseded = 4096)
    val storage = started(fixture, bounded(checkpoints), seam)
    def under(unit: UnitBounds): MongoStorage = fixture.storage(fixture.store(), config, bounded(checkpoints).copy(unit = unit), UnitSeam.none)
    val other = under(UnitBounds.production)
    val claim = claimed(storage).claim
    val vectors = value("vectors of some length")
    val chunks = Values.cut(vectors.noSpaces, 8)
    (0 to 2).foreach(number => storage.checkpoint(claim, part(claim, 0, number), vectors))
    chunk(storage, claim, part(claim, 0, 1), 0, "another!")
    val broken = (kept(fixture), head(storage))
    assertEquals(refusal(storage.discardCheckpoints(claim, IndexingStage.Embedding, 0)), corrupt)
    assertEquals((kept(fixture), head(storage)), broken)
    chunk(storage, claim, part(claim, 0, 1), 0, chunks(0))
    // Three parts, each a document with two index entries and the chunks of its value, and the document of the
    // run's staged generation, which the removal of embedding parts may write.
    val (documents, entries) = (3 * (1 + chunks.size) + 1, 3 * (2 + chunks.size) + 1)
    val whole = (kept(fixture), head(storage))
    List(UnitBounds(documents - 1, entries), UnitBounds(documents, entries - 1)).foreach { narrow =>
      val refused = intercept[StorageFailure](under(narrow).discardCheckpoints(claim, IndexingStage.Embedding, 0))
      assertEquals((refused.failureClass, refused.state, refused.origin.getMessage), (StorageFailureClass.UnitTooLarge, Some("unit-bounds"),
        s"a unit would write $documents documents and $entries index entries, and one unit of this store writes at most ${narrow.documents} and ${narrow.indexEntries}"))
    }
    assertEquals((kept(fixture), head(storage)), whole)
    assertEquals(under(UnitBounds(documents, entries)).discardCheckpoints(claim, IndexingStage.Embedding, 0), 3)
    // A part that another process accepts between the read and the unit is read by the unit, and goes with the rest.
    (0 to 1).foreach(number => storage.checkpoint(claim, part(claim, 1, number), vectors))
    seam.asked = name => if (name == Units.DiscardCheckpoints) { seam.asked = _ => (); other.checkpoint(claim, part(claim, 1, 2), vectors) }
    assertEquals(storage.discardCheckpoints(claim, IndexingStage.Embedding, 1), 3)
    // One that is corrupt keeps all.
    (0 to 1).foreach(number => storage.checkpoint(claim, part(claim, 2, number), vectors))
    seam.asked = name => if (name == Units.DiscardCheckpoints) { seam.asked = _ => (); other.checkpoint(claim, part(claim, 2, 2), vectors); chunk(other, claim, part(claim, 2, 2), 0, "another!") }
    assertEquals(refusal(storage.discardCheckpoints(claim, IndexingStage.Embedding, 2)), corrupt)
    assertEquals(storage.reading(Work.parts(_, claim.jobId, claim.runId, IndexingStage.Embedding, 2, 10)).size, 3)
    chunk(storage, claim, part(claim, 2, 2), 0, chunks(0))
    // A fourth part is more than a window may have here.
    storage.checkpoint(claim, part(claim, 2, 3), vectors)
    val many = (kept(fixture), head(storage))
    assertEquals(refusal(storage.discardCheckpoints(claim, IndexingStage.Embedding, 2)), DomainError("internal", "a window holds more than 3 parts of a stage"))
    assertEquals((kept(fixture), head(storage)), many)
  }}

  test("discarded embedding parts make the run's staged pieces be written again: the unit that removes the embedding parts of a window has the staged generation of the claim's run begin its pieces again, in the same unit, also where it removes no part; the removal of a window's decision leaves the staged generation as it is, and so does a run that has staged none") { MongoFixture { fixture =>
    val storage = started(fixture)
    val held = claimed(storage)
    val claim = held.claim
    val staging = StoredStaging(claim.jobId, claim.runId, UUID.randomUUID(), claim.sessionId, UUID.randomUUID(), None, Int.MaxValue, StagedPhase.Pieces, 3, Some(ProblemRows.Counts(5, 2, 9)),
      invalid = false, Last.none, Vector.empty, Vector.empty, rows = true, described = true, abandoned = false, 4L)
    storage.writing(StagedDocs.insert(_, staging))
    def staged: Option[StoredStaging] = storage.reading(StagedDocs.get(_, claim.jobId, claim.runId))
    storage.checkpoint(claim, decision(claim, 0), value("decision"))
    storage.checkpoint(claim, part(claim, 0, 0), value("vectors"))
    assertEquals((storage.discardCheckpoints(claim, IndexingStage.Annotation, 0), staged), (1, Some(staging)))
    val before = head(storage)
    assertEquals(storage.discardCheckpoints(claim, IndexingStage.Embedding, 0), 1)
    assertEquals((head(storage), staged), (before + 1, Some(staging.copy(step = 0, invalid = true, rev = 5L))))
    assertEquals((storage.discardCheckpoints(claim, IndexingStage.Embedding, 0), staged.map(_.rev)), (0, Some(6L)))
    val other = claimed(storage).claim
    storage.checkpoint(other, part(other, 0, 0), value("vectors"))
    assertEquals((storage.discardCheckpoints(other, IndexingStage.Embedding, 0), staged.map(_.rev), fixture.db.rows("ch_staged").size), (1, Some(6L), 1))
  }}

  test("an operation that writes is one unit under the operation's name, which a case's store can be asked to fail, and a read is none: a reservation, a rejection's record, a discarded partial answer, a kept answer, an acceptance, a checkpoint, a recorded reference of a window's work and of a window's decision, and the removal of a window's parts") { MongoFixture { fixture =>
    val seam = new Around
    val made = new ConcurrentLinkedQueue[String]
    seam.asked = name => { made.add(name); () }
    val storage = started(fixture, Limits.production, seam)
    val first = claimed(storage)
    val claim = first.claim
    def units(work: => Any): List[String] = { made.clear(); work; made.asScala.toList }
    val key = decision(claim, 0)
    val kept = AnnotationPartial(ProblemPassages.Decision(Vector(ProblemPassages.Part(ProblemPassages.Point(0, 0), ProblemPassages.Point(2, 0), false, "synthetic goal", Nil))), 8, 2, 1, Vector(2), UUID.randomUUID())
    assertEquals(units(storage.reserveAnnotation(claim, key)), List("reserveAnnotation"))
    assertEquals(units(storage.rejectAnnotation(claim, key, 1, "annotation-partition-incomplete")), List("rejectAnnotation"))
    assertEquals(units(storage.reserveAnnotation(claim, key, false)), List("reserveAnnotation"))
    assertEquals(units(storage.rejectAnnotation(claim, key, 2, "annotation-partition-incomplete", false)), List("rejectAnnotation"))
    assertEquals(units(storage.loadPartial(claim, key)), Nil)
    assertEquals(units(storage.reserveAnnotation(claim, key, false)), List("reserveAnnotation"))
    assertEquals(units(storage.continueAnnotation(claim, key, 3, kept)), List("continueAnnotation"))
    assertEquals(units(storage.loadPartial(claim, key)), Nil)
    assertEquals(units(storage.discardPartial(claim, key)), List("discardPartial"))
    assertEquals(units(storage.reserveAnnotation(claim, key, false)), List("reserveAnnotation"))
    assertEquals(units(storage.acceptAnnotation(claim, key, 4, 0, value("decision"))), List("acceptAnnotation"))
    assertEquals(units(storage.checkpoint(claim, part(claim, 0, 0), value("vectors"))), List("checkpoint"))
    assertEquals(units(storage.checkpoint(claim, key)), Nil)
    assertEquals(units(storage.publishedContent(claim)), Nil)
    assertEquals(units(storage.discardCheckpoints(claim, IndexingStage.Embedding, 0)), List("discardCheckpoints"))
    storage.checkpoint(claim, decision(claim, 1), value("decision 1"))
    val next = claimed(storage, first.job.source, 2).claim
    assertEquals(units(storage.windowWork(next, decision(next, 5))), Nil)
    assertEquals(units(storage.windowWork(next, decision(next, 0))), List("windowWork"))
    assertEquals(units(storage.windowWork(next, decision(next, 0))), Nil)
    assertEquals(units(storage.windowDecision(next, decision(next, 5), true)), Nil)
    assertEquals(units(storage.windowDecision(next, decision(next, 1), true)), List("windowDecision"))
    assertEquals(units(storage.windowDecision(next, decision(next, 1), true)), Nil)
    assertEquals(List(Units.ReserveAnnotation, Units.RejectAnnotation, Units.ContinueAnnotation, Units.DiscardPartial, Units.AcceptAnnotation, Units.Checkpoint, Units.DiscardCheckpoints,
      Units.WindowWork, Units.WindowDecision), List("reserveAnnotation", "rejectAnnotation", "continueAnnotation", "discardPartial", "acceptAnnotation", "checkpoint", "discardCheckpoints",
      "windowWork", "windowDecision"))
  }}
}
