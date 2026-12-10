package chronicle

import chronicle.api.IngestReceipt
import chronicle.storage.memory.{MemoryArchive,MemoryStorage}

final class MemoryEmbeddingStandingTest extends EmbeddingStandingContract(MemoryAdapter) {
  private def state(store: ContractStore): DummyArchive = store.archive.asInstanceOf[DummyArchive]
  protected def standing(store: ContractStore): EmbeddingStanding = {
    val clock=new StoreClock(store.now)
    new MemoryStorage(state(store),store.config,store.catalog,clock,UploadPolicy.production,
      RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock)).embeddingStanding
  }
  protected def unknownPublication(store: ContractStore,session: IngestReceipt,owner: String): Unit =
    state(store).plantPublishedTags(session.sessionId,store.archive.session(owner,session.sessionId).revision,unknownProfile,Nil)

  protected def snapshot[A](store: ContractStore)(read: EmbeddingStanding => A)(change: => Unit): (A,A) = {
    val port=standing(store)
    val archive: MemoryArchive=state(store)
    var arrival=Option.empty[Arrival[Unit]]
    try archive.locked {
      val before=read(port)
      arrival=Some(store.arriving(change))
      (before,read(port))
    } finally arrival.foreach(_.outcome)
  }
}
