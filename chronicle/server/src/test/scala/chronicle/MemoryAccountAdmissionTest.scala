package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryStorage,MemoryVectorForm}
import java.time.Clock
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.*

final class MemoryAccountAdmissionTest extends AccountAdmissionContract {
  protected def fixture(extra: List[String])(run: Store => Unit): Unit = {
    val initial=config(extra)
    val catalog=IndexProfileCatalog.current(initial)
    val testClock=new StoreClock(MemoryStore.start)
    val observer=new Writes
    val atFence=new AtomicReference[Option[() => Unit]](None)
    val state=new MemoryArchive(initial,catalog,testClock,MemoryVectorForm.Text) {
      override protected def afterSearchMutation(ns: String,op: String): Unit = observer.seen(ns,op)
      override def indexing(): Long = { atFence.getAndSet(None).foreach(_()); super.indexing() }
    }
    val budget=new JobBudget(JobLimits.production,testClock)
    val storage=new MemoryStorage(state,initial,catalog,testClock,UploadPolicy.production,RawStream.Policy.production.epochWindowBytes,budget)
    storage.lifecycle.start(ArchiveDeclaration.of(initial,catalog),_ => ())
    run(new Store {
      val setup=initial
      val clock: Clock=testClock
      def authFor(config: Config): Auth = storage.authFor(config,budget)
      val auth=storage.auth
      val mutations=storage.mutations
      val accounts=storage.accounts
      val archive=storage.archive
      val port=storage.searchUnits
      val profile=SearchUnits.profile(catalog.preferred)
      val writes=observer
      def read[A](group: Option[UUID])(work: Reading[A]): A = storage.searchUnits.readJoined { (rows,account,pieces,heads) =>
        val members=rows.owned.members.collect { case (id,member) if group.contains(id) => member }
        work(account,members,pieces,heads)
      }
      def readerAtSnapshot(thread: Thread,snapshot: CountDownLatch): Unit = waitsForArchive(thread)
      // Memory has no independently acquirable row locks. The winner already holds the archive lock.
      def firstLegacyHold(group: UUID,invitation: UUID,step: LegacyStep): Unit = ()
      def waitingForWriter(thread: Thread,winner: Thread,step: LegacyStep): Unit = waitsForArchive(thread)
      private def waitsForArchive(thread: Thread): Unit = {
        val deadline=System.nanoTime()+UploadHooks.patience.toNanos
        while(!state.waitingForLock(thread) && thread.isAlive && System.nanoTime()<deadline) Thread.onSpinWait()
        assert(state.waitingForLock(thread),"the contender must wait for the archive lock")
      }
      def beforeFence[A](run: => A)(pause: () => Unit): A = {
        atFence.set(Some(pause))
        try run finally atFence.set(None)
      }
      def expireInvitations(): Unit = testClock.advance((OwnerMutations.invitationHours+1).hours)
      def epoch: Long = storage.epochs.security()
      def underDefault[A](enabled: Boolean)(work: SearchUnits => A): A = {
        val config=initial.copy(indexingPolicy=initial.indexingPolicy.copy(defaultEnabled=enabled))
        val handle=new MemoryStorage(state,config,catalog,testClock,UploadPolicy.production,RawStream.Policy.production.epochWindowBytes,budget)
        handle.lifecycle.start(ArchiveDeclaration.of(config,catalog),_ => ())
        work(handle.searchUnits)
      }
      def deployNext(): Auth = {
        val config=next(initial)
        state.start(ArchiveDeclaration.of(config,IndexProfileCatalog.current(config)),_ => ())
        authFor(config)
      }
    })
  }
}
