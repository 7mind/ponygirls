package chronicle.storage.memory

import chronicle.*
import java.util.UUID
import ponygirls.retrieval.RetrievalUnit

private[chronicle] final class MemoryHeldFillWalk(archive: MemoryArchive) extends HeldFillWalk.Lane {
  def inheritedAdmission(binding: HeldPiecesProof.Binding): Boolean=false // memory admits by dense slot, not a separate SQL tie
  val reading=new MemorySearchVerify(archive).heldLane
  val switch=new MemoryHeldRestoreSwitch(archive)
  val reconciliation=new MemoryHeldOmissionReconcile(archive)
  def seek(after: Option[UUID],limit: Int): List[UUID]=archive.admitHeldProof {
    (archive.heldFillIds(after,limit) ++ archive.publicationSearchUnits.heldWorkIds(after,limit)).distinct.sorted(using MemoryHeldRestoreJournal.keyOrder).take(limit)
  }
  def ordinary(id: UUID): PiecesFill.Outcome = archive.admitHeldProof(archive.searchVerifySource(id)).fold(PiecesFill.Outcome.Absent)(row =>
    PiecesFill.run(id,new MemoryPiecesFill(archive,id,row.owner),RetrievalUnit.MaxManifestPieces))
  def cleanup(id: UUID,seen: HeldFillWalk.Seen): Unit = switch.preparation.unit(id,true) { s =>
    HeldFillWalk.retire(id,seen,archive.searchVerifySource(id),s)
  }
  def detach(row: SearchFill.Source,point: PiecesSwitch.IndexPoint): Unit = archive.admitHeldProof {
    if(!row.tombstone || !archive.searchVerifySource(row.id).contains(row)) PublicationPieces.stale()
    val units=archive.publicationSearchUnits
    if(units.observePublicationJoined((pieces,_) => PiecesSwitch.point(pieces,row.id.toString))!=point) PublicationPieces.stale()
    units.writeOwner(_.purge(row.id))
  }
}
