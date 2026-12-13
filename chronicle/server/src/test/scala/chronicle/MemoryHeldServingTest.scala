package chronicle

import chronicle.storage.memory.{ManifestArchiveJoined,MemoryArchive,MemoryHeldRestoreSwitch}

final class MemoryHeldServingTest extends HeldServingContract(MemoryPiecesPreparationFixture) {
  def readers(f: PiecesPreparationContract.Fixture,archive: SessionArchive,config: Config)=(f.shared,new ManifestArchiveJoined(archive.asInstanceOf[MemoryArchive].publicationSearchUnits,ManifestSearchAdapter.clock,()=>System.nanoTime(),ManifestArchiveRanks.rank))
  def lane(archive: SessionArchive)=new MemoryHeldRestoreSwitch(archive.asInstanceOf[MemoryArchive])
}
