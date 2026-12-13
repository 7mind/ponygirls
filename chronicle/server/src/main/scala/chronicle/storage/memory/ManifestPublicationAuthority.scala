package chronicle.storage.memory

import chronicle.*
import java.util.UUID
import ponygirls.retrieval.*

private[memory] object MemoryManifestPublicationAuthority {
  type Restore=UUID => HeldRestoreJournal.Reader
  def restored(archive: MemoryArchive,id: UUID,source: ManifestArchiveHydration.Source,p: ManifestArchiveHydration.Publication,
      life: Incarnation,head: ManifestHead,restore: Restore,index: RetrievalReads): chronicle.ManifestPublicationAuthority.Installed = {
    import ManifestSearch.mismatch
    val generation=p.view.generationId.getOrElse(mismatch())
    val version=archive.heldVersion(generation).filter(_.session==id).getOrElse(mismatch())
    val birth=archive.heldBirth(id).getOrElse(mismatch())
    val identity=HeldPiecesProof.Source(id,birth,source.owner,generation,p.view.revision,p.binding,Some(SessionProjection.LineagePin(version.lineage,version.version)))
    val profile=try archive.heldRegistry(p.profile).getOrElse(mismatch()) catch { case _: HeldPiecesWork.Invalid => mismatch() }
    val live=chronicle.ManifestPublicationAuthority.Live(identity,profile,PublicationPieces.vectorForm(archive.heldForm(profile.embedding.id)),version.pieces)
    if(p.retired || !p.currentFormat || !source.consenting) mismatch()
    chronicle.ManifestPublicationAuthority.restored(live,life,head,restore(id),index)
  }
}
