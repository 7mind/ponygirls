package chronicle.storage.memory

import chronicle.*
import chronicle.api.SearchHit
import java.time.Clock
import java.util.UUID
import ponygirls.retrieval.{ManifestHead,RetrievalReads}
import scala.concurrent.duration.FiniteDuration

private[chronicle] class MemoryManifestSearch(storage: MemoryStorage,within: FiniteDuration,clock: Clock)
    extends ManifestSearch(within,clock) {
  import ManifestSearch.*
  import PiecesPreparationJournal.{Attempt,Key,Receipt}

  protected def beforeFence(): Unit = ()
  protected def fetched(selection: String): Unit = ()

  protected def joined[A](budget: ReadBudget)(work: Snapshot => A): A =
    storage.searchUnits.readServingJoined(() => beforeFence())((archive,pieces,_,history,restore) => work(new Reading(archive,pieces,history,restore,budget)))

  private final class Reading(archive: MemoryArchive,val pieces: RetrievalReads,history: Key => Vector[Attempt],restore: MemoryManifestPublicationAuthority.Restore,budget: ReadBudget)
      extends Snapshot {
    override def values[A](read: RetrievalReads => List[A]): List[A] = {
      val result=read(pieces)
      fetched("values")
      result
    }
    def resolve(reader: String,asked: SessionScope): Set[UUID] = archive.manifestScope(reader,asked)
    def semantic(reader: String): (StoredVector,Int) = archive.manifestSemantic(reader)
    def progress(reader: String): EmbeddingProgress =
      MemoryManifestSearch.standing(archive.embeddingStandingRows(MemoryEmbeddingStanding.Selection.Visible(reader))).sessions
    def requireCurrent(reader: String): Unit = archive.manifestRequireCurrent(reader)
    private val held=scala.collection.mutable.Map.empty[UUID,(ManifestArchiveHydration.Publication,Int)]
    private def checkMember(p: ManifestArchiveHydration.Publication,count: Int,slot: Int,chunk: UUID): Unit =
      if(slot<0 || slot>=count || !p.member(slot).exists(_.id==chunk)) mismatch()
    def bind(reader: String,session: UUID,chunk: UUID,slot: Int,head: ManifestHead,score: Double): Ref = {
      val source=archive.archiveDoorSource(reader,session).filter(_.consenting).getOrElse(mismatch())
      val p=source.serving.getOrElse(mismatch()); val view=p.view
      val installed=history(Key(session,view.generationId.get)).exists(a => a.binding.owner==source.owner && a.binding.revision==view.revision &&
        a.receipt.contains(Receipt.Installed(head.pin)))
      if(!installed) {
        val authority=MemoryManifestPublicationAuthority.restored(archive,session,source,p,pieces.incarnation(session.toString),head,restore,pieces)
        checkMember(p,authority.count,slot,chunk); held(session)=(p,authority.count)
      }
      Ref(session,view,chunk,slot,score)
    }
    def checkView(reader: String,ref: Ref): Unit = {
      held.get(ref.session).foreach((p,count)=>checkMember(p,count,ref.slot,ref.chunk))
      archive.manifestCheckView(reader,ref,budget)
    }
    def payloadBytes(reader: String,refs: List[Ref]): Long = ReadSources.sum(refs.map(ref => archive.manifestPayloadBytes(reader,ref)))
    def fetch(reader: String,refs: List[Ref]): List[SearchHit] = refs.map { ref =>
      fetched("description and chunk")
      archive.manifestFetch(reader,ref)
    }
  }
}

private[memory] object MemoryManifestSearch {
  def standing(rows: Iterator[MemoryEmbeddingStanding.Row]): EmbeddingStanding.Visible = {
    import MemoryEmbeddingStanding.Class
    var unknown=false
    var embedded=0L
    var pending=0L
    var waiting=0L
    rows.foreach { row =>
      unknown ||= !row.knownTarget || row.publication.exists(_.space.isEmpty)
      row.standing.foreach {
        case (Class.Embedded,_) => embedded+=1
        case (Class.Pending,_) => pending+=1
        case (Class.Waiting,_) => waiting+=1
      }
    }
    EmbeddingStanding.Visible(unknown,EmbeddingProgress(embedded,pending,waiting))
  }
}
