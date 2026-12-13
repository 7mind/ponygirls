package chronicle.storage.memory

import chronicle.*
import java.util.UUID

/** Under the archive lock. Published pieces and generated tags have indexed seeks. Staged tag pages stream the
  * logical sequence (one scan per page, at most limit + 1 keys retained), since memory does not maintain a staged
  * tag index. Parent tags contribute keys even when removed. */
private[memory] final class MemoryPublicationPieces(publications: MemoryPublications,archive: MemoryPublications.Archive) extends PublicationPieces {
  import PublicationPieces.*
  import MemoryPublicationPieces.*

  private def state(target: Target): (Snapshot,Option[publications.PieceStage]) = {
    val published=archive.published(target.session)
    def identity(value: MemoryPublications.Published): Identity = Identity(value.generation,value.revision,
      publications.pieceVersion(value.generation).map(v => SessionProjection.LineagePin(v.lineage,v.version)))
    target match {
      case Target.Candidate(claim) =>
        if(!archive.leased(claim) || !archive.admitted(claim) || published.exists(_.revision>claim.revision)) stale()
        val stage=current(publications.pieceStage(claim.jobId,claim.runId))
        val point=stage.point
        val counts=current(point.counts.filter(_ => ready(point)))
        val parent=point.parent.map(generation => identity(current(published.filter(p => p.generation==generation && !p.retired && p.current))))
        val lineage=parent.fold(SessionProjection.LineagePin(point.generation,0)) { p =>
          val pin=current(p.lineage); pin.copy(version=pin.version+1)
        }
        (Snapshot(publications,Identity(point.generation,claim.revision,Some(lineage)),claim.profile,parent,counts.pieces,published.map(_.generation),Some(point)),Some(stage))
      case Target.Published(_,generation) => (publishedState(published,generation),None)
      case Target.Fill(_,generation) => (publishedState(published,generation),None)
      case Target.Verify(_,generation) => (publishedState(published,generation),None)
    }
  }
  private def publishedState(value: Option[MemoryPublications.Published],generation: UUID): Snapshot = {
    val p=current(value.filter(p => p.generation==generation && !p.retired && p.current))
    val version=current(publications.pieceVersion(generation))
    val identity=Identity(generation,p.revision,Some(SessionProjection.LineagePin(version.lineage,version.version)))
    Snapshot(publications,identity,p.profile,None,version.pieces,Some(generation),None)
  }
  private def checked(plan: Plan): (Snapshot,Option[publications.PieceStage]) = {
    val found=state(plan.target)
    plan.state match {
      case expected: Snapshot if found._1==expected && found._1.point.zip(expected.point).forall((a,b) => a eq b) => found
      case _ => stale()
    }
  }
  def recheck(plan: Plan): Unit = { checked(plan); () }
  def plan(target: Target): Plan = {
    val (snapshot,staged)=state(target)
    if(target.isInstanceOf[Target.Verify]) {
      val count=content(snapshot.publication.generation).chunkSlots.size
      return Plan(target,snapshot.publication,None,count,
        cover(count,Iterator.single((0L,count.toLong))),Basis(snapshot.pointer,None),snapshot)
    }
    if(target.isInstanceOf[Target.Fill]) {
      if(content(snapshot.publication.generation).chunkSlots.size!=snapshot.count) throw new NotDense
      return Plan(target,snapshot.publication,None,snapshot.count,
        cover(snapshot.count,Iterator.single((0L,snapshot.count.toLong))),Basis(snapshot.pointer,None),snapshot)
    }
    val parent=snapshot.parent.orElse {
      snapshot.publication.lineage.filter(_ => staged.isEmpty).filter(_.version>0).map { pin =>
        // The lineage is linear. Memory keeps the publisher's job with every version.
        val (id,v)=current(publications.previousPieceVersion(pin))
        Identity(id,current(archive.job(v.job)).revision,Some(SessionProjection.LineagePin(v.lineage,v.version)))
      }
    }
    val own=parent match {
      case None => Iterator.single((0L,snapshot.count.toLong))
      case Some(parent) => staged match {
        case Some(stage) =>
          val Target.Candidate(claim)=target: @unchecked
          val cut=ProblemRows.Cut.decode(current(publications.pieceVersion(parent.generation).flatMap(_.cut)),claim.sessionId,claim.runId)
          val written=PublicationRules.rewriteWindows(cut).filter((lo,_) => stage.piece(Math.toIntExact(lo)).nonEmpty).toList
          stagedOwn(cut,written)
        case None =>
          val chunks=content(snapshot.publication.generation).chunks.iterator
          runs(chunks.map(indexed => publications.entries.get(indexed.chunk.id).exists(_.origin==snapshot.publication.generation)))
      }
    }
    val ranges=cover(snapshot.count,own)
    validateRanges(ranges,parent.fold(0)(p => current(publications.pieceVersion(p.generation)).pieces))
    staged.foreach { stage =>
      val fresh=ranges.iterator.filter(_.kind==RangeKind.Fresh).map(_.count).sum
      if(!stage.searched(fresh)) stale()
    }
    Plan(target,snapshot.publication,parent,snapshot.count,ranges,Basis(snapshot.pointer,staged.map(_.stamp.toString)),snapshot)
  }
  private def content(generation: UUID): MemoryPublication = current(archive.content(generation))
  private def rows(plan: Plan,stage: Option[publications.PieceStage],first: Int,end: Int,selection: Selection): Iterator[Row] = {
    val published=stage.fold(Some(plan.publication.generation))(_ => plan.parent.map(_.generation))
    lazy val chunks=published.iterator.flatMap(id => content(id).chunkSlots.slice(first,end).iterator)
    var at=first
    windows(plan,first,end,selection).flatMap { range =>
      stage match {
        case Some(s) if range.kind==RangeKind.Fresh => (range.first until range.end).iterator.map { slot =>
          val p=s.piece(slot).getOrElse(throw DomainError("internal","missing staged piece"))
          Row(slot,s.point.generation,p.chunk,p.vector,Some(slot))
        }
        case _ =>
          while(at<range.first && chunks.hasNext) { chunks.next(); at+=1 }
          (range.first until range.end).iterator.map { slot =>
            Check(at==slot && chunks.hasNext,"internal","missing published piece")
            val p=chunks.next(); at+=1
            val posting=publications.entries.getOrElse(p.chunk.id,throw DomainError("internal","missing memory search entry for a published piece"))
            Row(slot,posting.origin,p.chunk,Some(p.vector),Some(slot))
          }
      }
    }
  }
  private def projected(row: Row,stored: StoredVector): Piece = {
    val vector=stored match {
      case StoredVector.Piece => row.vector.fold(VectorBits.Absent: VectorBits)(v => VectorBits.Piece(v.iterator.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)).toVector))
      case _: StoredVector.Text =>
        publications.vectorReferences.get(row.chunk.id).flatMap(publications.textVectors.get)
          .fold(VectorBits.Absent: VectorBits)(v => VectorBits.Text(v.iterator.map(x => java.lang.Float.floatToFloat16(x.toFloat)).toVector))
    }
    piece(row.slot,row.origin,row.slot,row.ranking,row.chunk,vector)
  }
  def vectorForm(plan: Plan): ponygirls.retrieval.ManifestVectorForm = PublicationPieces.vectorForm(archive.stored(checked(plan)._1.profile))
  def pieces(plan: Plan,first: Int,limit: Int,selection: Selection): Vector[Piece] = {
    val end=until(first,limit,plan.count); val (snapshot,stage)=checked(plan)
    val stored=archive.stored(snapshot.profile)
    rows(plan,stage,first,end,selection).map(projected(_,stored)).toVector
  }
  def tags(plan: Plan,after: Option[String],limit: Int): TagPage = {
    tagLimit(limit)
    val (_,stage)=checked(plan)
    def counted(pin: SessionProjection.LineagePin): Iterator[String] = publications.tagCounts.get(pin.id).iterator.flatMap(_.keysIterator)
    val kept=new java.util.TreeMap[String,Boolean](TextOrder.codePoints)
    val lookahead=limit.toLong+1
    def offer(tag: String,survives: Boolean): Unit = {
      if(after.forall(TextOrder.codePoints.lt(_,tag))) {
        if(kept.containsKey(tag)) { if(survives) kept.put(tag,true) }
        else if(kept.size<lookahead || TextOrder.codePoints.lt(tag,kept.lastKey)) {
          kept.put(tag,survives)
          if(kept.size>lookahead) kept.pollLastEntry()
        }
      }
    }
    stage match {
      case None =>
        val keys=publications.tagCounts.get(plan.publication.lineage.get.id).iterator.flatMap { tags =>
          after.fold(tags.keysIterator)(key => tags.keysIteratorFrom(key).dropWhile(_==key))
        }
        val bounded=if(limit==Int.MaxValue) keys else keys.take(limit+1)
        return tagPage(bounded.map(_ -> true).toVector,limit)
      case Some(_) =>
        plan.parent.iterator.flatMap(_.lineage).flatMap(counted).foreach(offer(_,false))
        rows(plan,stage,0,plan.count,Selection.Whole).flatMap(_.chunk.tags).foreach(offer(_,true))
    }
    import scala.jdk.CollectionConverters.*
    tagPage(kept.entrySet.iterator.asScala.map(value => (value.getKey,value.getValue)).toVector,limit)
  }
  def facts(plan: Plan): Facts = {
    val (snapshot,stage)=checked(plan)
    val stored=archive.stored(snapshot.profile)
    measure(rows(plan,stage,0,plan.count,Selection.Whole).map(projected(_,stored)))
  }
}

private object MemoryPublicationPieces {
  def ready(point: StagedGeneration): Boolean =
    point.phase==StagedPhase.Pieces && !point.invalid && point.counts.exists(_.steps==point.step)
  import PublicationPieces.*
  final case class Snapshot(store: MemoryPublications,publication: Identity,profile: String,parent: Option[Identity],count: Int,
    pointer: Option[UUID],point: Option[StagedGeneration]) extends State
  final case class Row(slot: Int,origin: UUID,chunk: api.Chunk,vector: Option[Seq[Double]],ranking: Option[Int])
  /** The runs marked true in an already-ordered stream, without collecting its individual slots. */
  def runs(input: Iterator[Boolean]): Iterator[(Long,Long)] = {
    val flags=input.buffered
    Iterator.unfold(0L) { start =>
      var from=start
      while(flags.hasNext && !flags.head) { flags.next(); from+=1 }
      if(!flags.hasNext) None
      else {
        var end=from
        while(flags.hasNext && flags.head) { flags.next(); end+=1 }
        Some(((from,end),end))
      }
    }
  }
}
