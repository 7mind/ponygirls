package chronicle

import chronicle.api.IngestReceipt
import chronicle.storage.memory.{MemoryArchive,MemoryStorage,MemoryVectorForm}
import java.util.concurrent.{CountDownLatch,FutureTask,TimeUnit}
import java.util.concurrent.atomic.AtomicReference

final class MemoryEmbeddingStandingTest extends EmbeddingStandingContract(MemoryAdapter) {
  private def state(store: ContractStore): DummyArchive = store.archive.asInstanceOf[DummyArchive]
  protected def standing(store: ContractStore): EmbeddingStanding = {
    val clock=new StoreClock(store.now)
    new MemoryStorage(state(store),store.config,store.catalog,clock,UploadPolicy.production,
      RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock)).embeddingStanding
  }
  protected def unknownPublication(store: ContractStore,session: IngestReceipt,owner: String): Unit =
    state(store).plantPublishedTags(session.sessionId,store.archive.session(owner,session.sessionId).revision,unknownProfile,Nil)

  test("standing reads committed archive facts without opening an account unit inside the read") {
    MemoryAdapter.store(Fixtures.config()) { store =>
      val port=standing(store)
      store.accounts.read { _ =>
        assertEquals(port.visible("a"),EmbeddingStanding.Visible(false,EmbeddingProgress(0,0,0)))
      }
    }
  }

  protected def snapshotStore(run: SnapshotStore => Unit): Unit = {
    val config=Fixtures.config()
    val catalog=IndexProfileCatalog.current(config)
    val clock=new StoreClock(MemoryStore.start)
    val pause=new AtomicReference[Option[() => Unit]](None)
    val state=new MemoryArchive(config,catalog,clock,MemoryVectorForm.Text) {
      override protected def registeredSpace(profile: String): Option[String] = {
        // Admission has been evaluated; hold the reader before it finishes classifying the selected rows.
        pause.getAndSet(None).foreach(_())
        super.registeredSpace(profile)
      }
    }
    val storage=new MemoryStorage(state,config,catalog,clock,UploadPolicy.production,
      RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock))
    storage.lifecycle.start(ArchiveDeclaration.of(config,catalog),_ => ())
    run(new SnapshotStore {
      def archive: SessionArchive = storage.archive
      def profile: String = catalog.preferred.profile
      def mutations: OwnerMutations = storage.mutations
      def standing: EmbeddingStanding = storage.embeddingStanding
      def during[A](read: EmbeddingStanding => A)(change: => Unit): A = {
        val reached=new CountDownLatch(1); val release=new CountDownLatch(1)
        pause.set(Some(() => {
          reached.countDown()
          Check(release.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS),"test","standing read was not released")
        }))
        val (_,reader)=UploadHooks.started("memory-standing-reader")(read(standing))
        var writer=Option.empty[FutureTask[Unit]]
        try {
          assert(UploadHooks.await(reached.getCount==0L || reader.isDone) && reached.getCount==0L,"standing read did not reach publication classification")
          val (thread,task)=UploadHooks.started("memory-standing-group-change")(change)
          writer=Some(task)
          def waiting: Boolean = state.waitingForLock(thread)
          assert(UploadHooks.await(waiting || task.isDone) && waiting,"writer must wait for the port's snapshot")
        } finally {
          release.countDown()
          writer.foreach(UploadHooks.outcome)
        }
        UploadHooks.outcome(reader)
      }
    })
  }
}
