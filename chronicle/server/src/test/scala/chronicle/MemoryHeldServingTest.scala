package chronicle

import chronicle.storage.memory.{ManifestArchiveJoined,MemoryArchive,MemoryHeldRestoreSwitch,MemoryManifestSearch,MemoryPublications,MemoryStorage}

final class MemoryHeldServingTest extends HeldServingContract(MemoryPiecesPreparationFixture) {
  protected def overwriteTerminal(t: Plant,damage: HeldServingDamage): Unit =
    writeThroughPreparation(t,damage)
  def readers(f: PiecesPreparationContract.Fixture,archive: SessionArchive,config: Config)=(f.shared,new ManifestArchiveJoined(archive.asInstanceOf[MemoryArchive].publicationSearchUnits,ManifestSearchAdapter.clock,()=>System.nanoTime(),ManifestArchiveRanks.rank))
  def tiedMessages=List("n0","n1")
  def aggregateFence(t: Plant,change: () => Unit) = {
    val clock=ManifestSearchAdapter.clock; val c=t.deployed
    val store=new MemoryStorage(t.active.asInstanceOf[MemoryArchive],c,IndexProfileCatalog.current(c),clock,UploadPolicy.production,
      RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
    (new MemoryManifestSearch(store,ManifestSearchAdapter.contractDeadline,clock) { override protected def beforeFence(): Unit=change() },ReadBudget.unrestricted)
  }
  def observeBodies[A](t: Plant,chunk: java.util.UUID)(work: (ManifestArchiveInterfaces.Joined,() => Int,() => Int) => A): A = {
    import ManifestArchiveInterfaces.*
    var bodies=0; var validated=0
    val joined=new ManifestArchiveJoined(t.active.asInstanceOf[MemoryArchive].publicationSearchUnits,
      ManifestSearchAdapter.clock,()=>System.nanoTime(),ManifestArchiveRanks.rank) {
      override protected def fetchedPiece(id: java.util.UUID): Unit={ bodies+=1 }
      override protected def read[B](reader: String,page: Page,budget: ReadBudget)(use: ReadUnit => B): B =
        super.read(reader,page,budget) { unit => use(new ReadUnit {
          export unit.{hydration,now,remaining,members,rank,semantic}
          val fields: Fields=new Fields {
            private val underlying=unit.fields
            export underlying.{browse,qualifyingIds,finishClauses}
            def finishList(facts: Facts): Selection = {
              val selection=underlying.finishList(facts)
              validated+=selection.places.valuesIterator.flatten.count(_.ref.address.corpus==ponygirls.retrieval.ValueCorpus.Publications)
              selection
            }
          }
        }) }
    }
    work(joined,()=>bodies,()=>validated)
  }
  protected def postingReader(archive: SessionArchive,id: java.util.UUID): () => Option[HeldPostingWriter] =
    () => archive.asInstanceOf[MemoryArchive].locked {
      val p=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
      p.entries.get(id).map(entry => HeldPostingWriter(entry.origin,None))
    }
  def damage(archive: SessionArchive,id: java.util.UUID,damage: HeldPostingDamage): Unit = archive.asInstanceOf[MemoryArchive].locked {
    val p=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
    damage match {
      case HeldPostingDamage.Misattribute(writer) => p.entries.update(id,p.entries(id).copy(origin=writer))
      case HeldPostingDamage.Delete => assert(p.entries.remove(id).nonEmpty)
    }
  }
  def claimCarried(archive: SessionArchive,id: java.util.UUID,child: java.util.UUID): Unit = archive.asInstanceOf[MemoryArchive].locked {
    val p=classOf[MemoryArchive].getDeclaredMethod("publications").invoke(archive).asInstanceOf[MemoryPublications]
    p.entries.update(id,p.entries(id).copy(origin=child))
  }
  def lane(archive: SessionArchive)=new MemoryHeldRestoreSwitch(archive.asInstanceOf[MemoryArchive])
}
