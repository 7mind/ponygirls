package chronicle.storage.mongodb

import chronicle.{Claim, DomainError, IndexedChunk, ProblemPassages, ProblemRows, StorePart}
import chronicle.api.{JobState, PassageFormat}
import java.util.UUID
import ponygirls.mongodb.ReadUnit

/** What the cases of publications arrange and read of this store beside its ports (`ContractStore`): a publication
  * stored without its validation, what the switches left for retirement, a generation marked retired or labelled as
  * a leftover, the staged generation of a job's run, and a job's resume hint. Each reads and writes through the
  * storage's own units and through the writers of the documents. */
trait MongoPublicationHooks {
  protected def storage: MongoStorage
  private def generationOf(unit: ReadUnit, id: UUID): StoredGeneration = Generations.get(unit, id).getOrElse(throw new NoSuchElementException(s"no generation $id"))
  private def everyLeftover(unit: ReadUnit): Vector[Leftover] = {
    val found = Vector.newBuilder[Leftover]
    var last = Leftovers.all(unit, None, MongoPublicationHooks.Page)
    found ++= last
    while (last.size == MongoPublicationHooks.Page) { last = Leftovers.all(unit, last.lastOption.map(_.key), MongoPublicationHooks.Page); found ++= last }
    found.result()
  }
  /** The chunks as a published generation without passages, version 0 of a lineage of its own that has no cut (so it
    * is no parent), in the place of what the source had published, and the claim's job Complete. The job and the
    * source are judged first, by a unit that only reads: a stored publication that is refused (`test`) has written
    * nothing. Then its pieces are written with their words and their vectors in units that the bounds of a unit
    * admit, where no reader finds them yet; then one unit, which judges again, writes what a switch writes: the
    * generation with what it holds, its lineage's tag counts, the scope document, the source's published
    * generation, the entry of the lineage it replaces, and the job. That entry is completed at once, as the
    * in-memory archive removes the replaced entries in the fixture's step. */
  def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit = {
    def judged(unit: ReadUnit): (StoredJob, StoredSource) = (
      JobDocs.get(unit, claim.jobId).filter(found => found.state == JobState.Running && found.run == claim.runId).getOrElse(throw DomainError("test", "stored publication fixture job missing")),
      Sources.get(unit, claim.sessionId).getOrElse(throw DomainError("test", "stored publication fixture source missing")))
    storage.reading(judged)
    val generation = UUID.randomUUID()
    val bounds = storage.limits.unit
    val pieces = chunks.zipWithIndex.map((indexed, ordinal) => PieceWrite.of(claim.owner, claim.sessionId, generation, ProblemRows.Piece(0, ordinal, indexed.chunk, ProblemRows.Embedded.Accepted(indexed.vector), ProblemPassages.SourceSpan("", 0, 0, 0))))
    var rest = pieces
    while (rest.nonEmpty) {
      val sizes = rest.scanLeft((0L, 0L)) { case ((documents, entries), piece) => (documents + PieceWrite.Documents, entries + piece.indexEntries) }.tail
      val unit = rest.take(math.max(1, sizes.count((documents, entries) => documents <= bounds.documents && entries <= bounds.indexEntries)))
      storage.writing(PieceWrite.insert(_, unit))
      rest = rest.drop(unit.size)
    }
    storage.writing { unit =>
      val (job, source) = judged(unit)
      val held = Runs.root(generation)
      val stored = StoredGeneration(generation, source.id, claim.profile, PassageFormat.ContextAwareProblems.toString, generation, claim.runId, claim.jobId, claim.revision, 0, pieces.size, None, None,
        retired = false, None)
      GenerationDocs.insert(unit, stored, None)
      GenerationDocs.publish(unit, generation, 0, held)
      val counts = TagCounts.TagWrites(TagCounts.counts, generation, TagCounts.counted(chunks.map(_.chunk.tags)), Map.empty)
      counts.write(unit)
      Published.put(unit, Published.of(claim, stored, 0, held, counts.left.keys))
      source.published.filter(_.lineage != generation).foreach(previous => Leftovers.put(unit, Leftover.Lineage(source.id, previous.lineage, 0)))
      Sources.publish(unit, source.id, Some(PublishedGeneration(generation, claim.revision, generation, 0)))
      JobDocs.put(unit, job.copy(state = JobState.Complete, error = None, failureStage = None, until = None))
    }
    storage.retiring.left(claim.sessionId, Retiring.switched)
  }
  /** The entries that the switches left: of the lineages that a root's switch replaced, and of the pieces that a
    * version put pieces of its own in the place of. */
  def retirements: Int = storage.reading(everyLeftover).count(Retiring.switched)
  /** A generation's marks written again, on its own document and on what a search reads of it (`Published.relabel`). */
  private def relabel(generation: UUID)(change: StoredGeneration => StoredGeneration): Unit = storage.writing(unit => Published.relabel(unit, change(generationOf(unit, generation))))
  def retire(generation: UUID): Unit = relabel(generation)(_.copy(retired = true))
  /** `body` runs between the two units that label the generation and give it its format back, outside any unit: a
    * case's body calls the store. */
  def leftover(generation: UUID)(body: => Unit): Unit = {
    val format = storage.reading(generationOf(_, generation)).format
    relabel(generation)(_.copy(format = PassageFormat.LegacyAnnotations.toString))
    try body finally relabel(generation)(_.copy(format = format))
  }
  /** The staged generation of the job's current run, while a run continues it. */
  def staged(job: UUID): Option[UUID] = storage.reading { unit =>
    val run = JobDocs.get(unit, job).getOrElse(throw new NoSuchElementException(s"no job $job")).run
    StagedDocs.get(unit, job, run).filterNot(_.abandoned).map(_.generation)
  }
  /** A publication on this store has no last phase: a job's resume hint names nothing. */
  def resumeHint(job: UUID): Option[String] = None
}
object MongoPublicationHooks {
  /** The part of the archive that this concern has built (`MongoAdapter.parts`): the publication of a claim's
    * revision with its parent, the passages of a view's generation, the retirement and the upkeep of what
    * publications leave. The removal of the embedding parts of ended runs is a part of its own
    * (`StorePart.PartRetirement`), which is not built on MongoDB. */
  val parts: Set[StorePart] = Set(StorePart.Publications)
    + StorePart.PartRetirement
  /** The entries that one statement of a hook reads. */
  private val Page = 1000
}
