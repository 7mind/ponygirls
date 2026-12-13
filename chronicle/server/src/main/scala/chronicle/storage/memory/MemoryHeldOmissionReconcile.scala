package chronicle.storage.memory

import chronicle.*
import java.util.UUID
import HeldOmissionReconcile.{Publication,Reader}
import PiecesPreparationJournal.Key

private[chronicle] final class MemoryHeldOmissionReconcile(archive: MemoryArchive) extends HeldOmissionReconcile.Lane {
  private def publication(id: UUID): Option[Publication] = for {
    row <- archive.searchVerifySource(id) if !row.tombstone
    p <- archive.piecesFillPublication(id,row.owner) if p.current
    v <- archive.heldVersion(p.generation) if v.session==id && v.version>=0 && (v.version!=0 || v.lineage==p.generation)
    birth <- archive.heldBirth(id); revision <- p.revisionBinding
    profile <- try archive.heldRegistry(p.profile) catch { case _: HeldPiecesWork.Invalid => None }
  } yield Publication(HeldPiecesProof.Source(id,birth,p.owner,p.generation,p.revision,revision,Some(SessionProjection.LineagePin(v.lineage,v.version))),
    profile,PublicationPieces.vectorForm(archive.heldForm(profile.embedding.id)),v.pieces)
  private[memory] def reader(id: UUID,journal: HeldRestoreJournal.Reader): Reader = Reader(journal,() => publication(id),() => ())
  def settle(key: Key): HeldOmissionReconcile.Outcome = archive.admitHeldProof {
    archive.publicationSearchUnits.observePublicationJoined { (index,ordinary) =>
      HeldOmissionReconcile.settled(key,publication(key.session),ordinary.latest(key),PiecesSwitch.point(index,key.session.toString))
    }
  }
}
