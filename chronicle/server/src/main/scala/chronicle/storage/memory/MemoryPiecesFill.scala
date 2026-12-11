package chronicle.storage.memory

import chronicle.*
import java.util.UUID
import PiecesPreparationJournal.Key

private[memory] final class MemoryPiecesFill(archive: MemoryArchive,session: UUID) extends PiecesFill.Lane {
  def read[A](work: PiecesFill.Entrance => A): A = archive.committed {
    val units=archive.publicationSearchUnits
    units.observePublicationJoined { (pieces,journal) =>
      // MemoryPublicationPieces reads the ordered list of chunks, and its Row assigns the slot as ranking ordinal.
      work(PiecesFill.Entrance(archive.piecesFillPublication(session),archive.publicationPieces,pieces,units.publicationProfile,
        journal.history,archive.piecesFillRegisteredSpace,_ => true,p => archive.piecesFillMetadata(session,p.revision)))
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

  def observe(key: Key,attempt: Int): PiecesSwitch.Observation = archive.committed {
    archive.publicationSearchUnits.observePublicationJoined { (pieces,journal) =>
      PiecesSwitch.observation(key,attempt,journal,None,archive.piecesFillPublication(session).map(_.generation),pieces)
    }
  }
}
