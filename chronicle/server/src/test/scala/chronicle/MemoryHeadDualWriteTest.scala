package chronicle

import chronicle.storage.memory.{MemoryArchive,MemorySearchUnits,MemoryStorage,MemoryVectorForm}
import java.util.UUID
import java.util.concurrent.CountDownLatch

final class MemoryHeadDualWriteTest extends HeadDualWriteContract {
  protected def fixture(run: (Store,(() => Unit) => Unit) => Unit): Unit = {
    val config=Fixtures.config().copy(indexingPolicy=indexing)
    val catalog=IndexProfileCatalog.current(config)
    val clock=new StoreClock(MemoryStore.start)
    val hook=new AfterHeadWrite
    class State extends MemoryArchive(config,catalog,clock,MemoryVectorForm.Text) {
      def revisionAndAttemptCounts: (Long,Long) = (revisions.size.toLong,memoryUploads.attempts.size.toLong)
      override protected def afterHeadWrite(): Unit = hook.run()
    }
    val state=new State
    val storage=new MemoryStorage(state,config,catalog,clock,UploadPolicy.production,
      RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
    storage.lifecycle.start(ArchiveDeclaration.of(config,catalog),_ => ())
    run(new Store {
      val archive=storage.archive
      val uploads=storage.uploads
      val units: MemorySearchUnits=storage.searchUnits
      def revisionAndAttemptCounts: (Long,Long) = state.revisionAndAttemptCounts
      def expire(attempt: UUID): Unit = clock.advance(UploadPolicy.production.ttl)
      def read[A](work: Reader[A]): A = units.readJoined { (rows,_,pieces,heads) =>
        work(id => rows.head(owner,id).revision,pieces,heads)
      }
      def readerAtBoundary(thread: Thread,inSnapshot: CountDownLatch): Unit = {
        val deadline=System.nanoTime()+UploadHooks.patience.toNanos
        while(!state.waitingForLock(thread) && inSnapshot.getCount!=0L && thread.isAlive && System.nanoTime()<deadline)
          Thread.onSpinWait()
        assert(state.waitingForLock(thread),"the in-memory reader must wait for the joint switch")
      }
    },hook.arm)
  }
}
