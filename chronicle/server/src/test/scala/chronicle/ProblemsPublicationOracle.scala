package chronicle

import chronicle.api.*
import chronicle.storage.memory.{MemoryPublication,ProblemPieceLink,ProblemSourceSpan}
import java.util.UUID

type ProblemsPublication = MemoryPublication

object ProblemsPublication {
  private final case class SpanKey(passageId: UUID,ordinal: Long)
  /** `windows`: per window appended, the passage open after it (its ordinal, summary and tags); `pieceWindows`: each piece's
    * window. A piece carries its passage's metadata after the window `horizon` windows after its own, or after the last
    * one (ingest-limits spec §5.6.2): the open passage's there, a closed passage's final one. */
  final class Builder private[ProblemsPublication] (private val metadata: Map[UUID,ProblemPassages.PassageUpdate],private val source: Map[SpanKey,ProblemPassages.SourceSpan],
    private val pieces: Vector[(ProblemPassages.RetrievalPiece,IndexedChunk)],private val state: Option[ProblemPassages.State],private val context: Vector[ProblemPassages.SourceSpan],
    private val horizon: Int,private val windows: Vector[Option[(Int,ProblemRows.Final)]],private val pieceWindows: Vector[Int]) {
    def append(delta: ProblemPassages.Delta,indexed: List[IndexedChunk]): Builder = {
      Check(!state.exists(_.finished) && state.forall(old => old.namespace==delta.state.namespace && old.sessionId==delta.state.sessionId),"invalid","publication builder state")
      Check(indexed.map(_.chunk)==delta.pieces.map(_.chunk).toList && delta.pieces.map(_.ordinal)==(pieces.size.toLong until pieces.size.toLong+indexed.size).toVector &&
        delta.state.nextPieceOrdinal==pieces.size.toLong+indexed.size,"invalid","publication indexed window mismatch")
      val window=if(delta.state.finished) windows else windows:+delta.state.open.map(open => (open.passage.ordinal,ProblemRows.Final(open.passage.summary,open.passage.tags)))
      new Builder(metadata++delta.passages.map(update => update.passage.id->update),source++delta.spans.map(update => SpanKey(update.passageId,update.ordinal)->update.span),
        pieces++delta.pieces.zip(indexed),Some(delta.state),context++delta.context,horizon,window,pieceWindows++Vector.fill(indexed.size)(windows.size))
    }
    def result: ProblemsPublication = {
      Check(state.exists(_.finished) && metadata.values.forall(_.closed),"invalid","publication requires finished source")
      val passages=metadata.values.map(_.passage).toVector.sortBy(_.ordinal)
      Check(passages.map(_.ordinal)==passages.indices.toVector && state.get.nextPassageOrdinal==passages.size,"invalid","publication final passage order/count")
      val ordinals=passages.map(p => p.id->p.ordinal).toMap
      def ordinal(id: UUID): Int = ordinals.getOrElse(id,throw DomainError("invalid","publication missing passage"))
      val spans=source.iterator.map((key,span) => ProblemSourceSpan(ordinal(key.passageId),key.ordinal,span)).toVector.sortBy(s => (s.passageOrdinal,s.ordinal))
      val chunks=pieces.zip(pieceWindows).map { case ((piece,indexed),window) =>
        val passage=passages(ordinal(piece.passageId))
        val value=windows(math.min(window.toLong+horizon,windows.size-1L).toInt).filter(_._1==passage.ordinal).fold(ProblemRows.Final(passage.summary,passage.tags))(_._2)
        indexed.copy(chunk=indexed.chunk.copy(summary=value.summary,tags=value.tags))
      }.toList
      new ProblemsPublication(chunks,passages,spans,pieces.map((piece,_) => ProblemPieceLink(piece.chunk.id,ordinal(piece.passageId),piece.sourceSpan)),context)
    }
  }
  def empty: Builder = empty(ProblemRows.metadataHorizonWindows)
  def empty(horizon: Int): Builder = new Builder(Map.empty,Map.empty,Vector.empty,None,Vector.empty,horizon,Vector.empty,Vector.empty)
  def info(passage: ProblemPassages.Passage): PassageInfo = PassageStorage.info(passage)
  /** The release's PassageStorage.persist and publication chunk loop, unchanged but for the tables' names (`prefix` + the
    * table) and for the old `document` column, which gets no value since no publication writes it (word-search
    * specification R24): the generation's rows exactly as it wrote them. */
  def persist(c: java.sql.Connection,prefix: String,generation: UUID,publication: ProblemsPublication): Unit = {
    publication.chunks.zipWithIndex.foreach { case (x,ordinal) => Sql.exec(c,s"INSERT INTO ${prefix}ch_chunks(id,generation,value,embedding,ordinal) VALUES(?,?,?::jsonb,?::vector,?)",x.chunk.id,generation,Wire.encode(Chunk.codecJson,x.chunk).noSpaces,x.vector.mkString("[",",","]"),ordinal) }
    publication.context.zipWithIndex.foreach { (span,ordinal) =>
      Sql.exec(c,s"INSERT INTO ${prefix}ch_context_spans VALUES(?,?,?,?,?,?)",generation,ordinal.toLong,span.messageId,span.messagePosition,span.start,span.end)
    }
    publication.passages.foreach { passage =>
      Sql.exec(c,s"INSERT INTO ${prefix}ch_problem_passages(generation,id,ordinal,initial_summary,value,span_count) VALUES(?,?,?,?,?::jsonb,?)",generation,passage.id,passage.ordinal,passage.initialSummary,Wire.encode(PassageInfo.codecJson,ProblemsPublication.info(passage)).noSpaces,passage.spanCount)
    }
    publication.spans.foreach { span =>
      val passage=publication.passages(span.passageOrdinal); val source=span.source
      Sql.exec(c,s"INSERT INTO ${prefix}ch_problem_spans(generation,passage_id,ordinal,message_id,message_position,start_byte,end_byte) VALUES(?,?,?,?,?,?,?)",generation,passage.id,span.ordinal,source.messageId,source.messagePosition,source.start,source.end)
    }
    publication.links.zipWithIndex.foreach { (link,ordinal) =>
      Sql.exec(c,s"INSERT INTO ${prefix}ch_problem_pieces(generation,chunk_id,passage_ordinal,piece_ordinal) VALUES(?,?,?,?)",generation,link.chunkId,link.passageOrdinal,ordinal)
    }
    publication.chunks.flatMap(_.chunk.tags).distinct.foreach(tag => Sql.exec(c,s"INSERT INTO ${prefix}ch_generation_tags(generation,tag) VALUES(?,?) ON CONFLICT DO NOTHING",generation,tag))
  }
  /** An in-memory publication as the rows an archive stages: one step holding every row. */
  def rows(publication: ProblemsPublication): ProblemRows = new ProblemRows {
    def parent: Option[PublicationParent] = None
    def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
      if(from==0) write(0,ProblemRows.Passages(Vector.empty,publication.passages,
        publication.spans.map(span => ProblemPassages.SpanUpdate(publication.passages(span.passageOrdinal).id,span.ordinal,span.source)),
        publication.context.zipWithIndex.map((span,ordinal) => (ordinal.toLong,span))))
      ProblemRows.Replayed(ProblemRows.Counts(1,publication.passages.size,publication.chunks.size),None)
    }
    def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit =
      if(from==0) write(0,publication.chunks.zip(publication.links).zipWithIndex.map { case ((indexed,link),ordinal) =>
        ProblemRows.Piece(link.passageOrdinal,ordinal,indexed.chunk,ProblemRows.Embedded.Accepted(indexed.vector),link.source)
      }.toVector)
  }
  /** The publication `rows` stage, in memory (the dummy archive's staging). */
  def collect(rows: ProblemRows): ProblemsPublication = {
    val passages=scala.collection.mutable.Map.empty[Int,ProblemPassages.Passage]
    val spans=Vector.newBuilder[ProblemPassages.SpanUpdate]; val context=Vector.newBuilder[ProblemPassages.SourceSpan]
    rows.passages(0) { (_,step) =>
      (step.opened++step.closed).foreach(passage => passages(passage.ordinal)=passage)
      spans++=step.spans; context++=step.context.map(_._2)
    }
    val ordered=passages.values.toVector.sortBy(_.ordinal)
    val ordinals=ordered.map(passage => passage.id->passage.ordinal).toMap
    val pieces=Vector.newBuilder[ProblemRows.Piece]
    rows.pieces(0,new ProblemRows.Stored {
      def passage(ordinal: Int): ProblemRows.Final = ProblemRows.Final(ordered(ordinal).summary,ordered(ordinal).tags)
      def carried(ordinals: Vector[Long]): Vector[ProblemRows.Final] = throw new AssertionError("an in-memory publication is a root")
      def members(from: Long,until: Long): Vector[ProblemRows.Piece] = throw new AssertionError("an in-memory publication is a root")
    }) { (_,step) => pieces++=step }
    val values=pieces.result()
    new ProblemsPublication(values.map(piece => IndexedChunk(piece.chunk,piece.vector.getOrElse(throw DomainError("internal","a piece without its vector")))).toList,ordered,
      spans.result().map(span => ProblemSourceSpan(ordinals(span.passageId),span.ordinal,span.span)).sortBy(span => (span.passageOrdinal,span.ordinal)),
      values.map(piece => ProblemPieceLink(piece.chunk.id,piece.passageOrdinal,piece.source)),
      context.result())
  }
}
