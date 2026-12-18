package chronicle

import io.circe.Json

/** Phase P's rows (ingest-limits spec §5.2.4): the windows replayed from the job's accepted checkpoints (a missing one is
  * an internal fault: phase W accepted every one), validated window by window (ProblemRows.Validation), from window 0 or,
  * for an incremental publication (§5.6.2), from the parent's cut. A piece carries its passage's metadata after the window
  * `metadataHorizonWindows` after its own (or the last one): its passage's staged final row when that reaches the last
  * window (always under the default horizon), else P2 replays a second time, that many windows ahead, for the open
  * passage's metadata there (a closed passage's is its final row). An incremental publication first rewrites the
  * parent's pieces of the open passage B in the windows before the cut whose metadata that changes. Each pass reads the
  * source once; nothing of a window is kept after it. */
private[chronicle] final class IndexingReplay(archive: SessionArchive,config: Config,claim: Claim,total: Int,fetch: MessageFetch,val parent: Option[PublicationParent]) extends ProblemRows {
  private val dimensions=config.embedding.dimensions
  private val horizon=config.indexing.metadataHorizonWindows
  private val cut=parent.map(_.cut)
  private def accepted(key: CheckpointKey): Json = archive.checkpoint(claim,key).getOrElse(throw DomainError("internal","accepted window result missing for the publication"))
  /** The windows from window 0 or the cut on, one at a time. */
  private final class Steps {
    private val source=ProblemPassages.Source(claim.messages.reader(fetch))
    var state: ProblemPassages.State=cut.fold(ProblemPassages.State.start(claim.sessionId,claim.runId))(_.state)
    /** The next window's index. */
    var index: Int=cut.fold(0)(_.window)
    private var next=source.next(state.nextSource)
    def hasNext: Boolean = next.nonEmpty
    def step(): (Int,ProblemPassages.Window,ProblemPassages.Delta) = {
      val value=next.get
      val input=ProblemPassages.input(value,state.carry)
      val decision=ProblemPassages.decode(value,state.carry.nonEmpty,accepted(IndexCheckpoints.annotation(claim,index,input)))
      val delta=ProblemPassages.accept(state,value,decision)
      val result=(index,value,delta)
      state=delta.state; index+=1; next=source.next(state.nextSource)
      result
    }
    /** Steps until the state is the one after window `window`. */
    def advance(window: Int): Unit = while(index<=window && hasNext) step()
    def finish(): ProblemPassages.Delta = {
      Check(index==total,"internal","source window count changed")
      ProblemPassages.finish(state,source)
    }
  }
  def passages(from: Int)(write: (Int,ProblemRows.Passages) => Unit): ProblemRows.Replayed = {
    val validation=new ProblemRows.Validation(claim.sessionId,cut.map(_.validation))
    val spans=new ProblemRows.Spans(cut.toVector.flatMap(value => value.state.open.map(open => ProblemPassages.SpanUpdate(open.passage.id,open.passage.spanCount-1,open.lastSpan))))
    var context=cut.fold(0L)(_.context)
    def step(index: Int,delta: ProblemPassages.Delta,released: Vector[ProblemPassages.SpanUpdate],opened: Vector[ProblemPassages.Passage]): Unit = {
      val coverage=delta.context.zipWithIndex.map((span,i) => (context+i,span)); context+=delta.context.size
      if(index>=from) write(index,ProblemRows.Passages(opened,delta.passages.filter(_.closed).map(_.passage),released,coverage))
    }
    // Passages first seen by this publication: from the open passage B on, which an incremental one writes again.
    var seen=cut.fold(0)(value => value.state.open.fold(value.state.nextPassageOrdinal)(_.passage.ordinal))
    // The first piece of each window from max(window - horizon, the window the open passage opened in): the windows a
    // next version may write pieces of again.
    var firstPieces=cut.fold(Vector.empty[Long])(_.firstPieces.dropRight(1))
    var openedIn=cut.fold(0)(_.firstWindow)
    var next=Option.empty[ProblemRows.Cut]
    val steps=new Steps
    while(steps.hasNext) {
      val first=math.max(steps.index.toLong-horizon,openedIn.toLong)
      firstPieces=(firstPieces:+steps.state.nextPieceOrdinal).takeRight((steps.index-first+1).toInt)
      if(steps.index==total-1) next=Some(ProblemRows.Cut(steps.index,horizon,steps.state,context,validation.snapshot,firstPieces))
      val open=steps.state.open.map(_.passage.id)
      val (index,window,delta)=steps.step()
      delta.state.open.map(_.passage.id) match {
        case None => openedIn=index+1
        case value => if(value!=open) openedIn=index
      }
      val released=spans.step(delta)
      validation.window(window,delta,released)
      val opened=delta.passages.filter(update => !update.closed && update.passage.ordinal>=seen).map(_.passage)
      seen=delta.state.nextPassageOrdinal
      step(index,delta,released,opened)
    }
    val finished=steps.finish()
    val released=spans.step(finished)
    val counts=validation.finish(total+1,finished,released)
    step(total,finished,released,Vector.empty)
    ProblemRows.Replayed(counts,next)
  }
  def pieces(from: Int,stored: ProblemRows.Stored)(write: (Int,Vector[ProblemRows.Piece]) => Unit): Unit = {
    val lead=new Steps
    /** The summary and tags of passage `ordinal` after window min(window + horizon, last window): from the last window
      * on, its staged final row (a passage open after the last window keeps its metadata when the finishing step closes it). */
    def metadata(ordinal: Int,window: Int): ProblemRows.Final =
      if(window.toLong+horizon>=total-1L) stored.passage(ordinal) else {
        lead.advance(window+horizon)
        lead.state.open.filter(_.passage.ordinal==ordinal).fold(stored.passage(ordinal))(open => ProblemRows.Final(open.passage.summary,open.passage.tags))
      }
    // The parent's pieces of B in the windows before the cut whose horizon reaches the re-done windows: a window whose
    // pieces' metadata changes is written again (its pieces under this run's ids, their texts and spans, and what
    // each has of its parent's chunk for its vector: ProblemRows.Embedded.Rewritten), one whose metadata stays keeps
    // its rows. A window's pieces of B were written together with one metadata (as a window
    // of a version's tail or of its rewrite region), so its first one is compared, a probe per window.
    for(value <- cut; b <- value.state.open) {
      val bFirst=value.state.nextPieceOrdinal-b.passage.pieceCount
      val windows=value.firstPieces.zip(value.firstPieces.drop(1)).zipWithIndex.iterator.map { case ((first,until),i) => (value.firstWindow+i,math.max(first,bFirst),until) }
        .filter((window,lo,until) => window>=from && lo<until)
      windows.grouped(PassageStorage.rowsPerBatch).foreach { group =>
        group.zip(stored.carried(group.map(_._2).toVector)).foreach { case ((window,lo,until),carried) =>
          val current=metadata(b.passage.ordinal,window)
          if(carried!=current) {
            val members=stored.members(lo,until)
            Check(members.map(_.ordinal.toLong)==(lo until until).toVector && members.forall(_.passageOrdinal==b.passage.ordinal),"internal","the parent's pieces of the open passage are not its members")
            write(window,members.map(member => member.copy(chunk=member.chunk.copy(id=ProblemPassages.pieceId(claim.runId,member.ordinal.toLong),summary=current.summary,tags=current.tags))))
          }
        }
      }
    }
    val trail=new Steps
    while(trail.hasNext) {
      val (index,_,delta)=trail.step()
      if(index>=from) {
        val chunks=delta.pieces.map(_.chunk).toList
        val vectors=chunks.grouped(config.indexing.embeddingBatchSize).zipWithIndex.flatMap { (batch,part) =>
          val key=IndexCheckpoints.embedding(claim,index,part,EmbeddingSpaceDescriptor.from(config.embedding).id,batch)
          val values=try CheckpointJson.vectors(accepted(key)) catch { case _: CheckpointInputMismatch => throw DomainError("internal","accepted embedding of another grouping for the publication") }
          CheckpointJson.validateVectors(values,batch.size,dimensions); values
        }.toVector
        val ordinals=delta.passages.map(update => update.passage.id->update.passage.ordinal).toMap
        write(index,delta.pieces.zip(vectors).map { (piece,vector) =>
          val ordinal=ordinals.getOrElse(piece.passageId,throw DomainError("internal","publication piece without its passage"))
          val value=metadata(ordinal,index)
          Check(piece.ordinal<=Int.MaxValue,"internal","publication piece ordinal exceeds the chunk ordinal range")
          ProblemRows.Piece(ordinal,piece.ordinal.toInt,piece.chunk.copy(summary=value.summary,tags=value.tags),ProblemRows.Embedded.Accepted(vector),piece.sourceSpan)
        })
      }
    }
    trail.finish()
    ()
  }
}
