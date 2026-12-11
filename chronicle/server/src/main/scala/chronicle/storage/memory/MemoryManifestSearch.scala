package chronicle.storage.memory

import chronicle.*
import chronicle.api.SearchHit
import java.time.Clock
import java.util.UUID
import ponygirls.retrieval.{ManifestPin,RetrievalReads}
import scala.concurrent.duration.FiniteDuration

private[chronicle] class MemoryManifestSearch(storage: MemoryStorage,within: FiniteDuration,clock: Clock)
    extends ManifestSearch(within,clock) {
  import ManifestSearch.*
  import PiecesPreparationJournal.{Attempt,Key,Receipt}

  protected def beforeFence(): Unit = ()
  protected def fetched(selection: String): Unit = ()

  protected def joined[A](budget: ReadBudget)(work: Snapshot => A): A =
    storage.searchUnits.readJoinedWithHistory(() => beforeFence())((archive,_,pieces,_,history) => work(new Reading(archive,pieces,history,budget)))

  private final class Reading(archive: MemoryArchive,val pieces: RetrievalReads,history: Key => Vector[Attempt],budget: ReadBudget)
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
    def bind(reader: String,session: UUID,generation: UUID,chunk: UUID,slot: Int,pin: ManifestPin,score: Double): Ref = {
      val (owner,view)=archive.manifestView(reader,session,generation)
      val installed=history(Key(session,generation)).exists(a => a.binding.owner==owner && a.binding.revision==view.revision &&
        a.receipt.contains(Receipt.Installed(pin)))
      if(!installed) mismatch()
      Ref(session,view,chunk,slot,score)
    }
    def checkView(reader: String,ref: Ref): Unit = archive.manifestCheckView(reader,ref,budget)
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
