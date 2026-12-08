package chronicle

import java.util.UUID

/** The decisions of a publication (`SessionArchive.publishProblems`; ingest-limits spec §5.2.4, §5.6.2) that are the same
  * for every store: what follows from facts a store has read, between its own reads and writes. A store reads the facts
  * and writes the rows by its own means and applies what these functions say: the PostgreSQL archive between its
  * statements, the in-memory archive of the contract suites on its own state. They state no order of statements and no
  * transaction. */
private[chronicle] object PublicationRules {
  /** The start of a publication: whether the staged generation its job's run left (`staged`) is the one this publication
    * continues, from the step it recorded. It is when it was staged over the same parent (the same published generation,
    * or none for both: a root) and under the metadata horizon in force (`horizon`; a generation staged without one
    * continues nothing). Any other one follows another parent's rows or another horizon's metadata: it is abandoned and
    * the publication starts from nothing. */
  def continues(staged: StagedGeneration,parent: Option[PublicationParent],horizon: Int): Boolean =
    staged.parent==parent.map(_.generation) && staged.horizon.contains(horizon)

  /** The parts in which a phase's rows are written: rows of consecutive steps are collected until a part holds
    * PassageStorage.rowsPerBatch rows or bytesPerBatch bytes (by `bytes`, the phase's measure of a row), and `flush` then
    * writes it with the step of its last row: the step a resumed publication starts at, whose rows are written again. */
  final class Batches[A](bytes: A => Long,flush: (Vector[A],Int) => Unit) {
    private var pending=Vector.empty[A]; private var size=0L
    def add(step: Int,row: A): Unit = {
      pending:+=row; size+=bytes(row)
      if(pending.size>=PassageStorage.rowsPerBatch || size>=PassageStorage.bytesPerBatch) flush(drain(),step)
    }
    def drain(): Vector[A] = { val rows=pending; pending=Vector.empty; size=0; rows }
  }
  private def text(value: String): Long = 2L*value.length
  /** The measure of a part of passages, source spans and Context spans. */
  def passageBytes(row: ProblemRows.Passages): Long = 64+(row.opened++row.closed).map(p => 256+text(p.initialSummary)+2*text(p.summary)+p.tags.map(text).sum).sum+
    row.spans.map(span => 64+text(span.span.messageId)).sum+row.context.map((_,span) => 64+text(span.messageId)).sum
  /** The measure of a part of pieces: of a piece's vector where it carries one. */
  def pieceBytes(piece: ProblemRows.Piece): Long = 256+6L*piece.chunk.text.length+4L*(piece.chunk.summary.length+piece.chunk.tags.map(_.length).sum)+24L*piece.vector.fold(0)(_.size)
  /** The check of a batch's piece before it is written to a space whose vectors are stored as `stored` says
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R4 as its section 17 amends it, A14): the
    * vector that it carries has `dimensions` components; and a newly accepted vector of a space of the form `text`
    * is one that has a direction, which is what the space stores ([[StoredVector.Text.storable]]). A piece written
    * again carries a vector exactly where the form stores one in a chunk's row. */
  def embedded(piece: ProblemRows.Piece,dimensions: Int,stored: StoredVector): Boolean = (piece.embedded,stored) match {
    case (ProblemRows.Embedded.Accepted(vector),StoredVector.Piece) => vector.size==dimensions
    case (ProblemRows.Embedded.Accepted(vector),text: StoredVector.Text) => vector.size==dimensions && text.storable(vector)
    case (ProblemRows.Embedded.Rewritten(_,Some(vector)),StoredVector.Piece) => vector.size==dimensions
    case (ProblemRows.Embedded.Rewritten(_,None),_: StoredVector.Text) => true
    case (ProblemRows.Embedded.Rewritten(_,_),_) => false
  }

  /** The last phase writes the search entries of the staged pieces in ranges of PostgresArchive.searchRowsPerStatement
    * piece ordinals, from the first staged piece `first` to `pieces`. The range that is written alone, before every other
    * one: the one the job's last transient failure stopped in (`stopped`, the resume hint of the claim's attempt), if the
    * publication continues the staged generation that failure left (`resumed`) and the range lies on this publication's
    * ranges. Once it is written, the attempt has got past that failure: it has committed progress. */
  def resumedRange(stopped: Option[Int],resumed: Boolean,first: Int,pieces: Int): Option[Int] =
    stopped.filter(range => resumed && range>=first && range<pieces && (range-first)%PostgresArchive.searchRowsPerStatement==0)

  /** What a switch does. */
  enum Switch {
    /** The claim is no longer current: nothing changes, the staged generation stays as it is. */
    case Refused
    /** The source's published generation is of a newer revision than the claim's: the job ends superseded, nothing is
      * published, the staged generation is left to the sweep. */
    case Superseded
    /** The publication continues a parent that is no longer the source's published generation: its staged generation is
      * abandoned and nothing is published; the job's next attempt chooses its parent again. */
    case Abandoned
    /** The staged generation becomes the source's published one. */
    case Complete
  }
  /** `authorized`: the claim is current at the switch; `newer`: it is, and the published generation is of a newer
    * revision than the claim's; `previous`: the source's published generation; `parent`: the publication's. */
  def switch(authorized: Boolean,newer: Boolean,previous: Option[UUID],parent: Option[PublicationParent]): Switch =
    if(newer) Switch.Superseded else if(!authorized) Switch.Refused
    else if(parent.exists(value => !previous.contains(value.generation))) Switch.Abandoned else Switch.Complete

  /** A position in the rows of one kind that a generation holds: (major, ordinal), the major the passage ordinal of a
    * span and 0 for every other kind. */
  type Point=(Int,Long)
  private val end: Point=(GenerationRows.openMajor,GenerationRows.openEnd)
  /** The windows before the cut whose pieces of the passage open at the cut a version may have written again, each
    * whole, as ranges [first piece, first piece of the next window) of piece ordinals (the windows the cut knows the
    * first piece of; none without an open passage). A version wrote a window again exactly when it wrote that window's
    * first piece. */
  def rewriteWindows(cut: ProblemRows.Cut): Vector[(Long,Long)] = {
    val first=cut.state.nextPieceOrdinal
    val bFirst=cut.state.open.fold(first)(value => first-value.passage.pieceCount)
    cut.firstPieces.zip(cut.firstPieces.drop(1)).map((lo,hi) => (math.max(lo,bFirst),hi)).filter((lo,hi) => lo<hi)
  }
  /** The ranges of rows, per kind, that the next version of a lineage holds as its own in place of what its parent held
    * there (ingest-limits spec §5.6.2 step 3); everything outside them it holds as its parent does. `cut`: the parent's;
    * `rewritten`: the windows of `rewriteWindows` that the version wrote again, in order. Its own are: the passage open
    * at the cut (or, without one, the next passage) and every passage after it; that passage's last span and every span
    * after it; the Context spans from the cut on; the pieces of the rewritten windows and every piece from the cut's
    * window on (adjacent ranges merged). */
  def ownRanges(cut: ProblemRows.Cut,rewritten: List[(Long,Long)]): List[(GenerationRows.Kind,List[(Point,Point)])] = {
    val first=cut.state.nextPieceOrdinal
    // Adjacent ranges merged: consecutive rewritten windows, and the last one with the pieces from the cut's window.
    def merged(ranges: List[(Point,Point)]): List[(Point,Point)] = ranges.foldLeft(List.empty[(Point,Point)]) { (result,range) =>
      result match { case (lo,hi)::rest if hi==range._1 => (lo,range._2)::rest; case _ => range::result }
    }.reverse
    val open=cut.state.open
    List(
      GenerationRows.Kind.Piece->merged(rewritten.map((lo,hi) => ((0,lo),(0,hi))):+((0,first),end)),
      GenerationRows.Kind.Passage->List(((0,open.fold(cut.state.nextPassageOrdinal)(_.passage.ordinal).toLong),end)),
      GenerationRows.Kind.Span->List((open.fold((cut.state.nextPassageOrdinal,0L))(value => (value.passage.ordinal,value.passage.spanCount-1)),end)),
      GenerationRows.Kind.Context->List(((0,cut.context),end)))
  }
}
