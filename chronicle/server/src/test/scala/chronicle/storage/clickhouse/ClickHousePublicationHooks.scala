package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.clickhouse.ReadView

trait ClickHousePublicationHooks { self: ClickHouseStore =>
  // Publications (slice A3): what a case arranges and reads of the generations, through the storage's own rows.
  private def generationOf(view: ReadView, id: UUID): StoredGeneration =
    Users.rest(view, GenRow.kind, view.range(GenRow.kind.page()(None, Users.PageRows))).map(GenRow.value).find(_.id == id).getOrElse(throw new NoSuchElementException(s"no generation $id"))
  /** The chunks as a published generation without passages, version 0 of a lineage of its own that has no cut (so it
    * is no parent), in the place of what the source had published, and the claim's job Complete: the pieces and their
    * vectors staged, and one unit that names them. */
  def storePublication(claim: Claim, chunks: List[IndexedChunk]): Unit = {
    val generation = UUID.randomUUID()
    val pieces = chunks.zipWithIndex.map((indexed, ordinal) => ProblemRows.Piece(0, ordinal, indexed.chunk, ProblemRows.Embedded.Accepted(indexed.vector), ProblemPassages.SourceSpan("", 0, 0, 0)))
    val stages = Option.when(pieces.nonEmpty)(storage.staging { staging =>
      val staged = staging.open(ChronicleTables.Pieces, claim.owner, claim.sessionId.toString)
      staged.insert(pieces.map(Generations.pieceRow))
      val vectors = staging.open(ChronicleTables.vectors(config.embedding.dimensions), claim.owner, claim.sessionId.toString)
      vectors.insert(pieces.map(Generations.vectorRow))
      (staged, vectors)
    })
    storage.writing { view =>
      val job = stored(view, claim.jobId)
      Check(job.state == JobState.Running && job.run == claim.runId, "test", "stored publication fixture job missing")
      val source = view.get(SrcRow.kind.name, SrcRow.kind.key(claim.sessionId)).map(SrcRow.value).getOrElse(throw DomainError("test", "stored publication fixture source missing"))
      stages.foreach((staged, vectors) => view.put(BatchRow.row(StoredBatch(generation, GenerationRows.Kind.Piece, generation, 0, view.record(staged), view.record(vectors), (0, 0L),
        (0, pieces.size.toLong), 0, staged.rows))))
      Points.kinds.foreach(kind => view.put(LSegRow.row(Segment(generation, kind, 0, (0, 0L), Points.Open, generation, Segment.Open))))
      view.put(LVerRow.row(StoredVersion(generation, 0, generation, claim.runId, claim.jobId)))
      val row = StoredGeneration(source.id, generation, claim.revision, claim.profile, PassageFormat.ContextAwareProblems.toString, generation, Some(0), claim.runId, claim.jobId, None, 0,
        pieces.size, None, retired = false, published = true, pieceForm = ponygirls.retrieval.ManifestVectorForm.Float32)
      view.put(GenRow.row(row))
      // What a switch writes for search: the lineage's tag counts and the source's scope row and tags. The counts of
      // the lineage this one replaces go here, where a switch leaves them to a retirement.
      source.published.foreach(previous => TagCounts.all(view, ChronicleKinds.LTag, previous.lineage).foreach((key, _, _) => view.delete(ChronicleKinds.LTag.name, key)))
      val counted = TagCounts.counted(chunks.map(_.chunk.tags))
      counted.foreach((tag, count) => view.put(TagCounts.row(ChronicleKinds.LTag, generation, tag, count)))
      PublishedRows.publish(view, claim, row, counted.keysIterator.toVector, fixtureRuns)
      view.put(SrcRow.row(source.copy(published = Some(PublishedGeneration(generation, claim.revision, generation, 0)))))
      JobRows.put(view, job.copy(state = JobState.Complete, error = None, failureStage = None, until = None))
    }
  }
  def maintenance: StorageMaintenance = storage.maintenance
  /** The entries that the switches left: of the lineages that a root's switch replaced. */
  def retirements: Int = storage.reading(view => Users.rest(view, RetireRow.kind, view.range(RetireRow.kind.page()(None, Users.PageRows))).map(RetireRow.value).count(_.what == RetireRow.Lineage))
  /** The most runs of pieces a published generation of a fixture holds. */
  private val fixtureRuns = 16384
  /** A generation's row written again, with what a search reads of it (`PublishedRows.relabel`). */
  private def relabel(view: ponygirls.clickhouse.WriteView, generation: UUID)(change: StoredGeneration => StoredGeneration): Unit = {
    val stored = generationOf(view, generation)
    val owner = view.get(SrcRow.kind.name, SrcRow.kind.key(stored.source)).map(SrcRow.value).getOrElse(throw new NoSuchElementException(s"no source of generation $generation")).owner
    PublishedRows.relabel(view, owner, change(stored))
  }
  def retire(generation: UUID): Unit = storage.writing(view => relabel(view, generation)(_.copy(retired = true)))
  def leftover(generation: UUID)(body: => Unit): Unit = {
    def label(format: PassageFormat): Unit = storage.writing(view => relabel(view, generation)(_.copy(format = format.toString)))
    label(PassageFormat.LegacyAnnotations)
    try body finally label(PassageFormat.ContextAwareProblems)
  }
  /** The staged generation of the job's current run, while a run continues it. */
  def staged(job: UUID): Option[UUID] = storage.reading { view =>
    view.get(SGenRow.kind.name, SGenRow.key(job, stored(view, job).run)).map(SGenRow.value).filterNot(_.abandoned).map(_.generation)
  }
  /** A publication on this store has no last phase: a job's resume hint names nothing. */
  def resumeHint(job: UUID): Option[String] = None
}
