package chronicle

import chronicle.storage.memory.{ManifestArchiveJoined,MemoryArchive,MemoryHeldRestoreSwitch,MemoryPublications}

final class MemoryHeldServingTest extends HeldServingContract(MemoryPiecesPreparationFixture) {
  def readers(f: PiecesPreparationContract.Fixture,archive: SessionArchive,config: Config)=(f.shared,new ManifestArchiveJoined(archive.asInstanceOf[MemoryArchive].publicationSearchUnits,ManifestSearchAdapter.clock,()=>System.nanoTime(),ManifestArchiveRanks.rank))
  def damage(archive: SessionArchive,id: java.util.UUID,wrong: Boolean): Unit = archive.asInstanceOf[MemoryArchive].locked {
    val p=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
    if(wrong) p.entries.update(id,p.entries(id).copy(origin=java.util.UUID.randomUUID())) else assert(p.entries.remove(id).nonEmpty)
  }
  def lane(archive: SessionArchive)=new MemoryHeldRestoreSwitch(archive.asInstanceOf[MemoryArchive])
}
