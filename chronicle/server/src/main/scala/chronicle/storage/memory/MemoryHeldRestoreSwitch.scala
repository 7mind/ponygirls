package chronicle.storage.memory

import chronicle.*
import java.util.UUID

private[chronicle] final class MemoryHeldRestoreSwitch(archive: MemoryArchive) extends HeldRestoreSwitch.Lane {
  val preparation=new MemoryHeldRestorePreparation(archive)
  def write[A](id: UUID)(work: (HeldRestoreWork.Scope,Option[String]) => A): A = preparation.unit(id,false)(s => work(s,None))
  def read[A](id: UUID,ended: Option[String])(work: HeldRestoreSwitch.Read => A): A = archive.admitHeldProof {
    archive.publicationSearchUnits.observeHeldRestore(id) { (pieces,history,held,restore) =>
      new MemoryHeldPiecesProof(archive).joinedRestoreView(id,pieces,held,false) { source =>
        work(HeldRestoreSwitch.Read(pieces,source,restore,k => { pieces.layout; history.history(k) },b => { pieces.layout; current(b) }))
      }
    }
  }
  private def current(b: HeldPiecesProof.Binding): Boolean = {
    val s=b.source
    archive.searchVerifySource(s.session).filterNot(_.tombstone).flatMap(row => archive.piecesFillPublication(s.session,row.owner)).exists(p =>
      p.current && p.owner==s.owner && p.generation==s.generation && p.revision==s.revision && p.revisionBinding.contains(s.revisionBinding) &&
        archive.heldBirth(s.session).contains(s.firstRevision) && archive.heldRegistry(p.profile).contains(b.profile) &&
        PublicationPieces.vectorForm(archive.heldForm(b.profile.embedding.id))==b.form && archive.heldVersion(p.generation).exists(v =>
          v.session==s.session && v.pieces==b.count && s.lineage.contains(SessionProjection.LineagePin(v.lineage,v.version))))
  }
}
