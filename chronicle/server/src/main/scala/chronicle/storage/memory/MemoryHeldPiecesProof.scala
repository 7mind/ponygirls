package chronicle.storage.memory

import chronicle.*
import java.util.UUID
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule
import HeldPiecesProof.*
import HeldPiecesWork.*

private[memory] final case class HeldVersion(session: UUID,job: UUID,lineage: UUID,version: Int,pieces: Int)

private[chronicle] final class MemoryHeldPiecesProof(archive: MemoryArchive) extends Store {
  def producer: HeldPiecesProof = new HeldPiecesProducer(this)
  def unit[A](session: UUID,writing: Boolean)(work: View => A): A = archive.admitHeldProof {
    archive.publicationSearchUnits.heldProofUnit(session) { (index,journal) => scoped(new ReadingUnit(session,index,journal,writing),writing)(work) }
  }
  private[memory] def withJoinedSeal[A](index: RetrievalReads,journal: MemoryHeldPiecesJournal,expected: Seal)(work: HeldPiecesProof.Reading => A): A = {
    val id=expected.binding.source.session
    scoped(new ReadingUnit(id,index,journal,false),false)(v => new HeldPiecesProducer(this).borrow(v,expected)(work))
  }
  private[memory] def joinedRestoreView[A](id: UUID,index: RetrievalReads,journal: MemoryHeldPiecesJournal,writing: Boolean)(work: View => A): A =
    scoped(new ReadingUnit(id,index,journal,writing),writing)(work)
  private[memory] def joinedVerifyView[A](id: UUID,index: RetrievalReads,journal: MemoryHeldPiecesJournal)(work: View => A): A =
    scoped(new ReadingUnit(id,index,journal,false,true),false)(work)

  private final class ReadingUnit(session: UUID,index: RetrievalReads,journal: MemoryHeldPiecesJournal,writing: Boolean,verifying: Boolean = false) extends View {
    private val source=session.toString
    private var seen=journal.get.fold(Set.empty[UUID])(_._2)
    def checkpoint()=journal.get.map(_._1)
    def erase(): Unit = { require(writing); journal.erase() }
    def save(row: Row): Unit = {
      require(writing)
      val keep=row.omission.isEmpty && !row.done && checkpoint().exists(_.cursor.attempt==row.cursor.attempt)
      journal.put(row,if(keep) seen else Set.empty)
    }
    def subject(): Subject = archive.searchVerifySource(session).filterNot(_.tombstone).flatMap(s => archive.piecesFillPublication(session,s.owner)) match {
      case None => Subject.Absent
      case Some(p) => try {
        val registered=archive.heldRegistry(p.profile).getOrElse(throw new Invalid(Reason.Profile))
        val deployed=archive.piecesFillCatalog.preferred
        if(!verifying && registered.embedding.id==deployed.embedding.id) Subject.SameSpace else {
          requireFact(p.current,Reason.Form)
          requireFact(archive.heldView(p.generation).contains(session -> api.ContentView(p.revision,Some(p.generation))),Reason.Identity)
          requireFact(archive.heldSearchSequence(p.generation),Reason.Posting)
          val metadata=archive.heldMetadata(session,p.revision).getOrElse(throw new Invalid(Reason.Revision))
          val v=archive.heldVersion(p.generation).getOrElse(throw new Invalid(Reason.Lineage))
          requireFact(v.session==session && archive.heldJob(v.job).contains((session,p.profile)),Reason.Lineage)
          val sourcePin=Source(session,archive.heldBirth(session).getOrElse(throw new Invalid(Reason.Revision)),p.owner,p.generation,p.revision,
            p.revisionBinding.getOrElse(throw new Invalid(Reason.Revision)),Some(SessionProjection.LineagePin(v.lineage,v.version)))
          val mode=PublicationPieces.vectorForm(archive.heldForm(registered.embedding.id))
          val fence=Fence(p.target.isDefined,archive.heldTarget(p.owner),p.indexing,deployed.profile,index.incarnation(source),index.manifestHead(source))
          requireFact(v.pieces>=0 && v.pieces<=RetrievalUnit.MaxManifestPieces,Reason.Count)
          Subject.Ready(Binding(sourcePin,registered,mode,LexicalRule.id,v.pieces,fence),fixed(sourcePin,metadata),"")
        }
      } catch { case e: Invalid => Subject.Bad(p.generation,e.reason) }
    }
    private def content(generation: UUID)=archive.heldContent(generation).getOrElse(throw new Invalid(Reason.Coverage))
    def intervals(b: Binding,after: Long,limit: Int): Option[Long] = {
      val c=content(b.source.generation)
      requireFact(c.chunkSlots.size==b.count && c.links.size==b.count,Reason.Coverage)
      val pin=b.source.lineage.get
      val last=(after+limit-1).min(pin.version.toLong).toInt
      (after.toInt to last).foreach { n =>
        val g=if(n==pin.version) b.source.generation else archive.heldPrevious(pin.copy(version=n+1)).getOrElse(throw new Invalid(Reason.Lineage))
        requireFact(archive.heldVersion(g).exists(v => v.session==session && v.lineage==pin.id && v.version==n && archive.heldJob(v.job).contains(session -> b.profile.profile)),Reason.Lineage)
        requireFact(n!=0 || g==pin.id,Reason.Lineage)
      }
      Option.when(last<pin.version)(last+1L) // the slot vector is the realized membership, not a second interval table
    }
    def pieces(b: Binding,first: Int,limit: Int): Vector[RestorePiece] = {
      val c=content(b.source.generation); val pin=b.source.lineage.get
      (first until (first.toLong+limit).min(b.count.toLong).toInt).map { slot =>
        val indexed=c.chunkSlots.lift(slot).getOrElse(throw new Invalid(Reason.Coverage)); val chunk=indexed.chunk
        requireFact(c.links.lift(slot).exists(_.chunkId==chunk.id),Reason.Identity)
        val posting=archive.heldPosting(chunk.id).getOrElse(throw new Invalid(Reason.Posting))
        // The memory publisher writes explicit dense ties. Each ID has one posting; requiring its
        // actual tie at this slot also rules out duplicate IDs across pages without a retained set.
        if(verifying) requireFact(posting.ordinal.contains(slot),Reason.Posting)
        val origin=posting.origin
        val v=archive.heldVersion(origin).getOrElse(throw new Invalid(Reason.Lineage))
        requireFact(v.session==session && v.lineage==pin.id && v.version<=pin.version && archive.heldJob(v.job).contains(session -> b.profile.profile),Reason.Lineage)
        requireFact(content(origin).chunkSlots.lift(slot).contains(indexed),Reason.Identity)
        if(v.version>0) {
          val parent=archive.heldPrevious(pin.copy(version=v.version)).getOrElse(throw new Invalid(Reason.Lineage))
          requireFact(!content(parent).chunkSlots.lift(slot).exists(_.chunk.id==chunk.id),Reason.Posting)
        }
        if(writing) { requireFact(!seen(chunk.id),Reason.Identity); seen+=chunk.id }
        val bits=b.form match {
          case ManifestVectorForm.Float32 => PublicationPieces.VectorBits.Piece(indexed.vector.iterator.map(x => java.lang.Float.floatToRawIntBits(x.toFloat)).toVector)
          case ManifestVectorForm.Float16 =>
            val key=(b.profile.embedding.id,b.source.owner,StoredVector.key(chunk.text))
            val held=archive.heldVector(chunk.id,key).getOrElse(throw new Invalid(Reason.Vector))
            requireFact(held.forall(x => java.lang.Float.float16ToFloat(java.lang.Float.floatToFloat16(x.toFloat)).toDouble==x),Reason.Vector)
            PublicationPieces.VectorBits.Text(held.iterator.map(x => java.lang.Float.floatToFloat16(x.toFloat)).toVector)
        }
        // MemorySearch enumerates only present postings, in this very slot order. No seal if one is missing.
        piece(b,chunk,chunk.id,posting.ordinal,bits)
      }.toVector
    }
    private def counts(b: Binding)=Some(archive.heldTagCounts(b.source.lineage.get.id).getOrElse(throw new Invalid(Reason.Attributes)))
    def tags(b: Binding,locator: String,limit: Int): Vector[(ProjectionAttribute,String)] = {
      val at=if(locator.isEmpty) 0 else locator.toInt
      counts(b).iterator.flatMap(_.drop(at).keysIterator).take(limit).zipWithIndex.map((t,i) =>
        SessionProjection.Keys.publishedTag.pair(t) -> (at+i+1).toString).toVector
    }
    def afterTag(b: Binding,after: Option[String],limit: Int): Vector[ProjectionAttribute] =
      counts(b).iterator.flatMap(m => after.fold(m.keysIterator)(t => m.keysIteratorFrom(t).dropWhile(_==t))).take(limit)
        .map(SessionProjection.Keys.publishedTag.pair).toVector
  }
}
