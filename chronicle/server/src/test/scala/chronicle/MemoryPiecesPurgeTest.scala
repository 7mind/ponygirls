package chronicle

import cats.effect.unsafe.implicits.global
import chronicle.storage.memory.*
import java.util.UUID
import ponygirls.retrieval.*

final class MemoryPiecesPurgeTest extends PiecesPurgeContract {
  private final class Archive(setup: Config,catalog: IndexProfileCatalog,clock: StoreClock,hooks: Hooks)
      extends MemoryArchive(setup,catalog,clock,MemoryVectorForm.Text) {
    var purgeRefusal=Option.empty[String]
    var countLimit=RetrievalUnit.MaxManifestPieces
    override protected def piecesCountLimit: Int = countLimit
    override protected def afterSearchMutation(namespace: String,operation: String): Unit =
      if(operation=="purgeManifest" && purgeRefusal.contains(namespace)) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
    override protected def afterHeadWrite(): Unit = hooks.reached(Stop.HeadWrite)
    override protected def afterPiecesPreparationUnit(): Unit = hooks.reached(Stop.Sealed)
    override protected def makeUploads(delegate: MemoryUploads.Archive): MemoryUploads = new MemoryUploads(delegate) {
      override protected def appending(): Unit = hooks.reached(Stop.PartWrite)
    }
    def candidate(claim: Claim): Option[UUID] = locked {
      publications.stagingPoints.collectFirst { case (job,run,point) if job==claim.jobId && run.contains(claim.runId) => point.generation }
    }
    def retained(id: UUID): Int = locked(purgedContent.getOrElse(id,0))
    def retirements: Int = locked(retirementQueue.size)
  }
  private def memoryFixture(run: (Store,Archive) => Unit): Unit = {
    val settings=config
    val catalog=IndexProfileCatalog.current(settings)
    val clock=new StoreClock(MemoryStore.start)
    val barriers=new Hooks
    val memory=new Archive(settings,catalog,clock,barriers)
    val declaration=ArchiveDeclaration.of(settings,catalog)
    memory.start(declaration,_ => ())
    run(new Store {
      val setup=settings
      val archive=memory
      val index=memory.publicationSearchUnits
      val accounts=memory.accounts
      val mutations=memory.accounts
      val auth=Auth.over(accounts,mutations,setup,new JobBudget(JobLimits.production,clock),clock)
      val uploads=memory.uploads(setup,UploadPolicy.production)
      val hooks=barriers
      override def publicationAt(stop: Stop,ready: () => Boolean)(publish: => Boolean)(observe: => Unit): Boolean = {
        // Memory holds the archive lock across the entire publication. Unwind at the committed seal,
        // then let the same publisher resume after the purge; it cannot reach its switch.
        if(stop==Stop.Sealed) {
          val paused=new RuntimeException("interrupted at committed seal")
          assert(intercept[RuntimeException](hooks.at(stop,ready,() => throw paused)(publish)) eq paused)
          observe
          publish
        } else {
          val switched=publish
          assert(ready())
          observe
          switched
        }
      }
      def epochs: (Long,Long) = (memory.security(),memory.indexing())
      def history(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] =
        memory.publicationSearchUnits.writePublicationJoined((_,_,_,_,journal) => journal.history(key))
      def candidate(claim: Claim): Option[UUID] = memory.candidate(claim)
      def waiting(contender: Thread,holder: Thread): Boolean = memory.waitingForLock(contender)
      def refusePurge[A](namespace: String)(run: => A): A = {
        memory.purgeRefusal=Some(namespace)
        try run finally memory.purgeRefusal=None
      }
      def withSmallLimit[A](run: => A): A = {
        memory.countLimit=1
        try run finally memory.countLimit=RetrievalUnit.MaxManifestPieces
      }
      def deletePurged(): Unit = memory.deletePurged.unsafeRunSync()
      def retained(id: UUID): Int = memory.retained(id)
      def restart(): Unit = memory.start(declaration,_ => ())
      def retire(): Unit = memory.retire.unsafeRunSync()
      def retirements: Int = memory.retirements
    },memory)
  }
  protected def fixture(run: Store => Unit): Unit = memoryFixture((f,_) => run(f))

  test("direct purge is atomic") { memoryFixture { (f,memory) =>
    val (target,_)=PublicationPiecesContract.publishOne(f.archive,f.setup,List(1.0,0.0,0.0))
    val id=target.source
    def read = f.index.read { (_,pieces,heads) =>
      (pieces.incarnation(id.toString),heads.incarnation(id.toString),pieces.manifestHead(id.toString),heads.manifestHead(id.toString))
    }
    val before=read
    assert(before._3.nonEmpty && before._4.nonEmpty)
    intercept[StorageFailure](f.refusePurge(SessionProjection.piecesNamespace)(memory.purge(id)))
    assertEquals(read,before)
    assertEquals(f.archive.session(owner,id).view.generationId,Some(target.generation))
    memory.purge(id)
    detached(f,id,before._1,before._2)
  }}
}
