package chronicle

import chronicle.storage.memory.{MemoryArchive,MemoryStorage,MemoryVectorForm}
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.IndexingPreference

final class MemorySearchUnitsTest extends SearchUnitsContract {
  registerHeldMaintenance(fixtureWithHook)

  protected def fixture(run: JointStore => Unit): Unit = fixtureWithHook((_,_) => (),run)

  private def fixtureWithHook(afterMutation: (String,String) => Unit,run: JointStore => Unit): Unit = {
    val config=Fixtures.config().copy(indexingPolicy=indexing)
    val catalog=IndexProfileCatalog.current(config)
    val clock=new StoreClock(MemoryStore.start)
    val pause=new AtomicReference[Option[() => Unit]](None)
    val state=new MemoryArchive(config,catalog,clock,MemoryVectorForm.Text) {
      override protected def afterSearchMutation(namespace: String,operation: String): Unit = afterMutation(namespace,operation)
      override def indexing(): Long = {
        // The serialized snapshot has ended; the reader still owes its fresh check.
        pause.getAndSet(None).foreach(_())
        super.indexing()
      }
    }
    def handle()=new MemoryStorage(state,config,catalog,clock,UploadPolicy.production,
      RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
    val storage=handle()
    storage.lifecycle.start(ArchiveDeclaration.of(config,catalog),_ => ())
    val seeded=seed(storage.archive,storage.mutations)
    run(new JointStore {
      def port: SearchUnits = storage.searchUnits
      def accounts: AccountUnits = storage.accounts
      def archive: SessionArchive = storage.archive
      val session: Session = seeded
      val profile=SearchUnits.profile(catalog.preferred)
      def read[A](work: Reader[A]): A = readOn(storage)(work)
      def readFromAnotherHandle[A](work: Reader[A]): A = readOn(handle())(work)
      def readOn[A](handle: MemoryStorage)(work: Reader[A]): A = handle.searchUnits.readJoined { (archive,account,pieces,heads) =>
        work(new Rows(archive),account,pieces,heads)
      }
      def write[A](work: Writer[A]): A = storage.searchUnits.writeJoined { (archive,account,pieces,heads) =>
        work(new Rows(archive) with WritingRows {
          def switchRevision(): Unit = archive.head(owner,session.id).revision=session.previous
          def joinMember(): Unit = {
            Check(archive.owned.invitation(session.invitation,member).contains(session.group),"test","fixture invitation is not open")
            archive.owned.accept(session.invitation,session.group,member)
          }
        },account,pieces,heads)
      }
      class Rows(archive: MemoryArchive) extends ReadingRows {
        def revision: Int = archive.head(owner,session.id).revision
        def preference: IndexingPreference = archive.preference(owner)
        def memberJoined: Boolean = archive.owned.together(owner,member)
      }
      def observerAtBoundary(thread: Thread,inSnapshot: CountDownLatch): Unit = {
        val deadline=System.nanoTime()+UploadHooks.patience.toNanos
        while(!state.waitingForLock(thread) && inSnapshot.getCount!=0L && thread.isAlive && System.nanoTime()<deadline)
          Thread.onSpinWait()
        assert(state.waitingForLock(thread),"the writer should exclude a concurrent observer from the archive lock")
      }
      def pauseBeforeFence[A](work: Reader[A])(hold: () => Unit): A = {
        pause.set(Some(hold))
        try read(work) finally pause.set(None)
      }
    })
  }
}
