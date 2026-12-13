package chronicle

import chronicle.storage.memory.{ManifestArchiveJoined,MemoryArchive,MemoryHeldRestoreSwitch,MemoryManifestSearch,MemoryPublications,MemoryStorage}

final class MemoryHeldServingTest extends HeldServingContract(MemoryPiecesPreparationFixture) {
  def readers(f: PiecesPreparationContract.Fixture,archive: SessionArchive,config: Config)=(f.shared,new ManifestArchiveJoined(archive.asInstanceOf[MemoryArchive].publicationSearchUnits,ManifestSearchAdapter.clock,()=>System.nanoTime(),ManifestArchiveRanks.rank))
  def tiedMessages=List("n0","n1")
  def aggregateFence(t: Plant,change: () => Unit) = {
    val clock=ManifestSearchAdapter.clock; val c=t.deployed
    val store=new MemoryStorage(t.active.asInstanceOf[MemoryArchive],c,IndexProfileCatalog.current(c),clock,UploadPolicy.production,
      RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
    (new MemoryManifestSearch(store,ManifestSearchAdapter.contractDeadline,clock) { override protected def beforeFence(): Unit=change() },ReadBudget.unrestricted)
  }
  def damage(archive: SessionArchive,id: java.util.UUID,wrong: Boolean): Unit = archive.asInstanceOf[MemoryArchive].locked {
    val p=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
    if(wrong) p.entries.update(id,p.entries(id).copy(origin=java.util.UUID.randomUUID())) else assert(p.entries.remove(id).nonEmpty)
  }
  def claimCarried(archive: SessionArchive,id: java.util.UUID,child: java.util.UUID): Unit = archive.asInstanceOf[MemoryArchive].locked {
    val p=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
    p.entries.update(id,p.entries(id).copy(origin=child))
  }
  def lane(archive: SessionArchive)=new MemoryHeldRestoreSwitch(archive.asInstanceOf[MemoryArchive])
}
