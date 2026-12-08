package chronicle.storage.mongodb

import chronicle.{Claim, ClaimedMessages, GenerationRows, IndexedChunk, ProblemPassages, ProblemRows, RevisionBinding}
import chronicle.api.{IngestRequest, PassageFormat}
import java.util.UUID
import ponygirls.mongodb.WriteUnit

/** What the suites of the search index and of the hints plant of a publication, each document through the writer of
  * the concern that keeps it: a source and its revisions through content's ([[Sources]], [[MongoPlanting]]); through
  * the publications', the pieces with their search entries and their vectors ([[PieceWrite]]), a generation's own
  * document ([[GenerationDocs]]) with the runs that a root and a version hold ([[Runs]]), and the scope document of
  * the source, made as a switch makes it ([[Published.of]]) and written by its one writer ([[Published.put]]). Not
  * written: a generation's passages and spans, a lineage's tag counts and what a switch leaves to remove, which no
  * read of the search index or of the hints asks. */
object MongoSearchCorpus {
  /** The piece at `ordinal` of `generation` with what makes it searchable, as the unit of a part writes them. */
  def piece(owner: String, source: UUID, generation: UUID, ordinal: Int, indexed: IndexedChunk): PieceWrite =
    PieceWrite.of(owner, source, generation, ProblemRows.Piece(0, ordinal, indexed.chunk, ProblemRows.Embedded.Accepted(indexed.vector), ProblemPassages.SourceSpan("planted", 0, 0, 0)))
  /** Writes the pieces of `generation` at the ordinals from `from` on, in the unit. */
  def pieces(unit: WriteUnit, owner: String, source: UUID, generation: UUID, from: Int, written: Seq[IndexedChunk]): Unit =
    PieceWrite.insert(unit, written.zipWithIndex.map((indexed, index) => piece(owner, source, generation, from + index, indexed)))
  /** A source at its first revision, which `request` describes and which holds no content, with nothing published. */
  def source(unit: WriteUnit, owner: String, id: UUID, request: IngestRequest): Unit = {
    MongoPlanting.source(unit, id, owner, 1, request, tombstone = false, None)
    MongoPlanting.revision(unit, id, 1, request, None)
  }
  /** The claim of a publication of the revision `revision` of `source`, which `request` describes: what a switch
    * makes a scope document of. */
  private def claim(owner: String, source: UUID, revision: Int, profile: String, request: IngestRequest): Claim = {
    val messages = ClaimedMessages.decoded(request.messages)
    Claim(UUID.randomUUID(), source, revision, 1L, profile, request, owner, 0L, UUID.randomUUID(), RevisionBinding.captured(UUID.randomUUID(), source, revision, request, messages), messages)
  }
  /** What the switch of the generation `id` leaves of it for a search and for a reader of its source, the pieces
    * apart: the generation's own document, the published generation on the source, and the source's scope document.
    * The generation publishes the revision `revision` of `source`, which `request` describes, and holds `count`
    * pieces, whose tags are `generated`. Without `continued` it is the root of a lineage of its own and holds what it
    * wrote; with it, the next version of the lineage of the generation that it continues, of whose pieces it keeps
    * those below the given ordinal and holds its own from there on. The generation as the store keeps it. */
  def switched(unit: WriteUnit, owner: String, source: UUID, id: UUID, revision: Int, profile: String, request: IngestRequest, continued: Option[(StoredGeneration, Int)], count: Int,
    generated: Iterable[String]): StoredGeneration = {
    val root = Runs.root(id)
    val (lineage, version, format, held) = continued match {
      case None => (id, 0, PassageFormat.ContextAwareProblems.toString, root)
      case Some((parent, kept)) => (parent.lineage, parent.version.get + 1, GenerationRows.lineageFormat, root.copy(piece = Runs.next(parent.holds.piece, List(((0, kept.toLong), Points.Open)), id)))
    }
    val staged = StoredGeneration(id, source, profile, format, lineage, UUID.randomUUID(), UUID.randomUUID(), revision, 0, count, None, continued.map(_._1.id), retired = false, None)
    GenerationDocs.insert(unit, staged, None)
    GenerationDocs.publish(unit, id, version, held)
    val published = staged.copy(version = Some(version), held = Some(held))
    Sources.publish(unit, source, Some(PublishedGeneration(id, revision, lineage, version)))
    Published.put(unit, Published.of(claim(owner, source, revision, profile, request), published, version, held, generated))
    published
  }
  /** A source whose first revision is published as the root generation `generation` of these pieces: the source with
    * its revision, the pieces, and what the generation's switch leaves ([[switched]]). */
  def published(unit: WriteUnit, owner: String, id: UUID, request: IngestRequest, generation: UUID, profile: String, written: Seq[IndexedChunk]): StoredGeneration = {
    source(unit, owner, id, request)
    pieces(unit, owner, id, generation, 0, written)
    switched(unit, owner, id, generation, 1, profile, request, None, written.size, written.flatMap(_.chunk.tags))
  }
}
