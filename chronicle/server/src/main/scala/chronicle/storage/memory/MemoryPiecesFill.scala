package chronicle.storage.memory

import chronicle.*
import java.util.UUID
import PiecesPreparationJournal.Key

private[memory] final class MemoryPiecesFill(archive: MemoryArchive,session: UUID) extends PiecesFill.Lane {
  def read[A](work: PiecesFill.Entrance => A): A = archive.committed {
    val units=archive.publicationSearchUnits
    units.observePublicationJoined { (pieces,journal) =>
      work(PiecesFill.Entrance(archive.piecesFillPublication(session),archive.publicationPieces,pieces,units.publicationProfile,
        archive.piecesFillCatalog,journal.history,p => archive.piecesFillMetadata(session,p.revision)))
    }
  }

  def unit[A](work: PiecesFill.Scope => A): A = archive.committed {
    val units=archive.publicationSearchUnits
    units.writePublicationJoined { (reader,_,pieces,_,journal) =>
      val publication=archive.piecesFillPublication(session)
      val preparation=PiecesPreparation.Scope(reader,pieces,units.publicationProfile,archive.piecesFillCatalog,journal,() => publication.nonEmpty)
      work(PiecesFill.Scope(preparation,publication))
    }
  }

  def finish[A](work: PiecesFill.Scope => A): A = unit(work)

  def observe(key: Key,attempt: Int): PiecesFill.Observed = archive.committed {
    val units=archive.publicationSearchUnits
    units.observePublicationJoined { (pieces,journal) =>
      val published=archive.piecesFillPublication(session)
      val witness=PiecesSwitch.observation(key,attempt,journal,None,published.map(_.generation),pieces)
      PiecesFill.Observed(published,units.publicationProfile,witness)
    }
  }
}
