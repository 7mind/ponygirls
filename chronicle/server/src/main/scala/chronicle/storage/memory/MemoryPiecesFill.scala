package chronicle.storage.memory

import chronicle.*
import java.util.UUID
import PiecesPreparationJournal.Key

private[memory] final class MemoryPiecesFill(archive: MemoryArchive,session: UUID,walkOwner: Option[String] = None) extends PiecesFill.Lane {
  private var knownOwner=walkOwner
  def this(archive: MemoryArchive,session: UUID,owner: String) = this(archive,session,Some(owner))
  private def admitted[A](work: => A): A = if(walkOwner.isDefined) archive.admitHeldProof(work) else archive.committed(work)
  private def publication: Option[PiecesFill.Publication] = knownOwner match {
    case Some(owner) => archive.piecesFillPublication(session,owner)
    case None =>
      val found=archive.piecesFillPublication(session)
      knownOwner=found.map(_.owner)
      found
  }

  def read[A](work: PiecesFill.Entrance => A): A = admitted {
    val units=archive.publicationSearchUnits
    units.observePublicationJoined { (pieces,journal) =>
      work(entrance(units,pieces,journal.history,publication))
    }
  }

  private[memory] def entrance(units: MemorySearchUnits,pieces: ponygirls.retrieval.RetrievalReads,
    history: Key => Vector[PiecesPreparationJournal.Attempt],found: Option[PiecesFill.Publication]): PiecesFill.Entrance =
    PiecesFill.Entrance(found,archive.publicationPieces,pieces,units.publicationProfile,
      archive.piecesFillCatalog,history,p => archive.piecesFillMetadata(session,p.revision))

  def unit[A](work: PiecesFill.Scope => A): A = admitted {
    val units=archive.publicationSearchUnits
    units.writePublicationJoined { (reader,_,pieces,_,journal) =>
      val found=publication
      val preparation=PiecesPreparation.Scope(reader,pieces,units.publicationProfile,archive.piecesFillCatalog,journal,() => found.nonEmpty)
      work(PiecesFill.Scope(preparation,found))
    }
  }

  def finish[A](work: PiecesFill.Scope => A): A = unit(work)

  def observe(key: Key,attempt: Int): PiecesFill.Observed = admitted {
    val units=archive.publicationSearchUnits
    units.observePublicationJoined { (pieces,journal) =>
      val published=publication
      val witness=PiecesSwitch.observation(key,attempt,journal,None,published.map(_.generation),pieces)
      PiecesFill.Observed(published,units.publicationProfile,witness)
    }
  }
}
