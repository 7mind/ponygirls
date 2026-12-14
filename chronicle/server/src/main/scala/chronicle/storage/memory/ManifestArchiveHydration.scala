package chronicle.storage.memory

import chronicle.*
import chronicle.api.{Chunk,ContentView}
import java.util.UUID
import ponygirls.retrieval.*
import ManifestArchiveInterfaces.*

private[memory] object ManifestArchiveHydration {
  final case class Member(id: UUID,tieOrdinal: Option[Int])
  final case class Publication(view: ContentView,binding: UUID,profile: String,retired: Boolean,currentFormat: Boolean,
    member: Int => Option[Member],bytes: Int => Option[Long],fetch: Int => Option[Chunk])
  final case class Source(owner: String,revision: Int,consenting: Boolean,headSlots: Int,serving: Option[Publication],viewBytes: () => Long)
  def mismatch(): Nothing=throw DomainError("projection","inconsistent Archive selection")
}

private[memory] final class ManifestArchiveHydration(archive: MemoryArchive,reader: String,heads: RetrievalReads,pieces: RetrievalReads,
    history: PiecesPreparationJournal.Key => Vector[PiecesPreparationJournal.Attempt],restore: MemoryManifestPublicationAuthority.Restore,check: () => Unit,budget: ReadBudget,fetched: UUID => Unit) extends Hydration {
  import ManifestArchiveHydration.*
  import PiecesPreparationJournal.{Key,Receipt}

  private val prepared=scala.collection.mutable.Map.empty[Address,Bound]
  private def index(corpus: ValueCorpus): RetrievalReads=if(corpus==ValueCorpus.Heads) heads else pieces
  def address(corpus: ValueCorpus,id: UUID,version: String,pin: Option[String],slot: Int,chunk: String): Address = {
    check(); Address(corpus,id,version,pin,index(corpus).incarnation(id.toString),slot,chunk)
  }
  private def source(id: UUID): Source=archive.archiveDoorSource(reader,id).filter(_.consenting).getOrElse(mismatch())
  private val authenticated=scala.collection.mutable.Map.empty[UUID,(ManifestHead,Int)]
  private def publication(id: UUID,s: Source,p: Publication,life: Incarnation,current: ManifestHead): Int = {
    val (point,count)=authenticated.getOrElseUpdate(id,{
      val key=Key(id,p.view.generationId.getOrElse(mismatch()))
      val ordinary=history(key).find { attempt => attempt.key==key && attempt.binding.owner==s.owner &&
        attempt.binding.profile==p.profile && attempt.binding.revision==p.view.revision && attempt.binding.revisionBinding==p.binding && attempt.binding.indexed.exists(_.incarnation==life) &&
        attempt.version.contains(current.pin.version) && attempt.receipt.contains(Receipt.Installed(current.pin)) }
      current -> ordinary.fold(MemoryManifestPublicationAuthority.restored(archive,id,s,p,life,current,restore,pieces).count)(_.binding.count)
    })
    if(point!=current) mismatch()
    count
  }
  def confirm(id: UUID,version: String,pin: Option[String]): Unit = {
    check(); val s=source(id); val p=s.serving.filter(_.currentFormat).getOrElse(mismatch())
    val life=pieces.incarnation(id.toString); val current=pieces.manifestHead(id.toString).getOrElse(mismatch())
    if(!life.live || version!=current.pin.version || !pin.contains(current.pin.id)) mismatch()
    publication(id,s,p,life,current); ()
  }
  private def bound(a: Address,s: Source): Bound = {
    val ix=index(a.corpus); val id=a.session.toString; val life=ix.incarnation(id)
    if(life!=a.incarnation || !life.live || a.slot<0) mismatch()
    val head=ix.manifestHead(id).filter(_.pin.version==a.version).getOrElse(mismatch()); val current=head.pin
    val stored=a.corpus match {
      case ValueCorpus.Heads =>
        if(a.slot>=s.headSlots || a.publication.nonEmpty) mismatch()
        Authority(Address(ValueCorpus.Heads,a.session,s.revision.toString,None,life,a.slot,a.slot.toString),ContentView(s.revision,None),Some(current),None,None,true)
      case ValueCorpus.Publications =>
        val p=s.serving.filter(_.currentFormat).getOrElse(mismatch())
        if(!a.publication.contains(current.id) || a.slot>=publication(a.session,s,p,life,head)) mismatch()
        val member=p.member(a.slot).getOrElse(mismatch())
        Authority(Address(ValueCorpus.Publications,a.session,current.version,Some(current.id),life,a.slot,member.id.toString),p.view,Some(current),Some(current),member.tieOrdinal,true)
    }
    ManifestArchiveRules.bind(a,stored)
  }
  def bind(a: Address): Bound={ check(); prepared.getOrElseUpdate(a,bound(a,source(a.session))) }
  def piece(ref: Bound): PieceRead = {
    check(); val a=ref.address; val s=source(a.session)
    if(a.corpus!=ValueCorpus.Publications || bound(a,s)!=ref) mismatch()
    val p=s.serving.getOrElse(mismatch()); budget.admit(s.viewBytes())
    if(p.retired) PieceRead.Retired(ref) else {
      budget.admit(p.bytes(a.slot).getOrElse(mismatch()))
      val chunk=p.fetch(a.slot).filter(c=>c.id.toString==a.id && c.sessionId==a.session).getOrElse(mismatch()); fetched(chunk.id)
      PieceRead.Available(chunk)
    }
  }
}
