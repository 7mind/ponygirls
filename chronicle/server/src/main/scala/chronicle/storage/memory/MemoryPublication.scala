package chronicle.storage.memory

import chronicle.*

import chronicle.api.*
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID

/** The realized contents of a generation, with exact source coverage. */
final case class ProblemPieceLink(chunkId: UUID,passageOrdinal: Int,source: ProblemPassages.SourceSpan)
final case class ProblemSourceSpan(passageOrdinal: Int,ordinal: Long,source: ProblemPassages.SourceSpan)
final class MemoryPublication private[chronicle] (val chunks: List[IndexedChunk],val passages: Vector[ProblemPassages.Passage],val spans: Vector[ProblemSourceSpan],val links: Vector[ProblemPieceLink],val context: Vector[ProblemPassages.SourceSpan]) {
  private[memory] val chunkSlots=chunks.toVector
  /** Against the claim's messages, read through `source`. */
  def validate(claim: Claim,dimensions: Int,source: ProblemPassages.Source): Unit = {
    Check(passages.map(_.ordinal)==passages.indices.toVector && passages.map(_.id).distinct.size==passages.size,"invalid","publication passage order/identity")
    Check(chunks.size==links.size && chunks.map(_.chunk.id).distinct.size==chunks.size,"invalid","publication piece identity/count")
    passages.foreach { passage =>
      def metadata(value: String,maximum: Int): Unit = Check(value.nonEmpty && !value.contains('\u0000') && UTF_8.newEncoder().canEncode(value) && value.codePointCount(0,value.length)<=maximum,"invalid","publication annotation bounds")
      metadata(passage.initialSummary,ProblemPassages.summaryScalars); metadata(passage.summary,ProblemPassages.summaryScalars)
      Check(passage.tags.size<=ProblemPassages.maximumTags && passage.tags.distinct==passage.tags,"invalid","publication tags")
      passage.tags.foreach(metadata(_,ProblemPassages.tagScalars))
    }
    def location(span: ProblemPassages.SourceSpan): (Int,Int) = (span.messagePosition,span.start)
    Check(context==context.sortBy(location) && links.map(_.source)==links.map(_.source).sortBy(location),"invalid","publication coverage order")
    var position=0; var chars=0; var offset=0
    def skipEmpty(): Unit = while(position<source.count && chars==source.message(position).text.length) { position+=1; chars=0; offset=0 }
    val coverage=links.zip(chunks).map { (link,indexed) =>
      Check(link.chunkId==indexed.chunk.id && indexed.chunk.sessionId==claim.sessionId,"invalid","publication piece/session identity")
      (link.source,Some(indexed))
    }++context.map(span => (span,None))
    coverage.sortBy(item => location(item._1)).foreach { (span,indexed) =>
      skipEmpty()
      Check(position<source.count,"invalid","publication coverage past source")
      val message=source.message(position)
      Check(span.messageId==message.id && span.messagePosition==position && span.start==offset && span.end>span.start,"invalid","publication source coverage")
      indexed.foreach { value =>
        val chunk=value.chunk; val size=chunk.text.getBytes(UTF_8).length
        Check(size>0 && size<=ProblemPassages.maximumFragmentBytes && UTF_8.newEncoder().canEncode(chunk.text) && !chunk.text.contains('\u0000'),"invalid","publication piece bounds")
        Check(span.end.toLong==offset.toLong+size && message.text.startsWith(chunk.text,chars) && chunk.spans==List(Span(span.messageId,span.start,span.end)),"invalid","publication piece source")
        Check(value.vector.size==dimensions && value.vector.forall(_.isFinite) && value.vector.exists(_!=0.0),"invalid","publication embedding")
      }
      while(offset<span.end && chars<message.text.length) {
        val scalar=message.text.codePointAt(chars)
        offset+=new String(Character.toChars(scalar)).getBytes(UTF_8).length; chars+=Character.charCount(scalar)
      }
      Check(offset==span.end,"invalid","publication coverage UTF8 boundary")
    }
    skipEmpty(); Check(position==source.count,"invalid","incomplete publication problem/context coverage")
    val expectedSpans=spans.iterator
    var passageOrdinal = -1; var pieceCount=0L; var sourceBytes=0L; var spanCount=0L
    var pending=Option.empty[ProblemPassages.SourceSpan]
    def flushSpan(): Unit = pending.foreach { span =>
      Check(expectedSpans.hasNext && expectedSpans.next()==ProblemSourceSpan(passageOrdinal,spanCount,span),"invalid","publication source span mismatch")
      spanCount+=1
    }
    var last=Option.empty[Chunk]
    def closePassage(): Unit = if(passageOrdinal>=0) {
      flushSpan()
      val passage=passages(passageOrdinal)
      // Under the metadata horizon a passage's last piece carries its final summary and tags.
      Check(last.exists(chunk => chunk.summary==passage.summary && chunk.tags==passage.tags),"invalid","publication final annotations")
      Check(passage.pieceCount==pieceCount && passage.sourceBytes==sourceBytes && passage.spanCount==spanCount && passage.end==pending.get.endPoint,"invalid","publication passage extents/counts")
    }
    chunks.iterator.zip(links.iterator).foreach { (indexed,link) =>
      val chunk=indexed.chunk; val span=link.source
      val size=chunk.text.getBytes(UTF_8).length
      if(link.passageOrdinal!=passageOrdinal) {
        closePassage()
        Check(link.passageOrdinal==passageOrdinal+1 && link.passageOrdinal<passages.size,"invalid","publication passage continuity")
        passageOrdinal=link.passageOrdinal; pieceCount=0; sourceBytes=0; spanCount=0; pending=None
        Check(passages(passageOrdinal).start==span.startPoint,"invalid","publication passage start")
      }
      pending match {
        case Some(previous) if previous.messagePosition==span.messagePosition && previous.messageId==span.messageId && previous.end==span.start => pending=Some(previous.copy(end=span.end))
        case _ => flushSpan(); pending=Some(span)
      }
      pieceCount+=1; sourceBytes+=size; last=Some(chunk)
    }
    closePassage()
    Check(passageOrdinal+1==passages.size && !expectedSpans.hasNext,"invalid","incomplete publication passages/spans")
  }
}
