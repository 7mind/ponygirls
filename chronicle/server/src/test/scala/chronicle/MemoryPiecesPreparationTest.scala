package chronicle

import chronicle.api.JobState
import chronicle.storage.memory.*
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.retrieval.*

final class MemoryPiecesFillTest extends PiecesFillContract(MemoryPiecesPreparationFixture)

final class MemoryPiecesCarryTest extends PiecesCarryContract(MemoryPiecesPreparationFixture) {
  for(rewrite <- List(false,true)) test(if(rewrite) "a second thread invalidates a staged write between candidate pages"
    else "a second thread renews the claim between candidate pages") {
    import PiecesPreparationContract.{Owner,claim,request,rows}
    import java.util.concurrent.{Callable,Executors,TimeUnit}
    val config=Fixtures.config()
    MemoryPiecesPreparationFixture.use(config,SpaceForm.Piece) { f =>
      val count=PiecesPreparation.WorkingRows+1
      val session=f.archive.ingest(Owner,request(count,None,0)).sessionId
      val current=claim(f,config)
      val trace=new PiecesCarryFixture.Trace(PiecesCarry.WorkingSlots)
      val other=Executors.newSingleThreadExecutor()
      var entered=false
      var readRefused=false
      trace.readRefused=() => readRefused=true
      trace.readCommitted=() => if(!entered && trace.legacy.nonEmpty) {
        val moved=other.submit(new Callable[Boolean] {
          def call(): Boolean = if(rewrite) { f.competing.discardCheckpoints(current,IndexingStage.Embedding,0); true }
            else f.competing.renew(current,300)
        })
        entered=moved.get(10,TimeUnit.SECONDS)
      }
      def publish()=f.traceCarry(trace)(f.archive.publishProblems(current,rows(current,2,List(1.0,0.0,0.0))))
      try {
        if(rewrite) {
          assertEquals(intercept[StorageFailure](publish()).failureClass,StorageFailureClass.ConflictWithWriter)
          assert(readRefused)
          val key=PiecesPreparationJournal.Key(session,f.staged(current))
          assertEquals(f.joined((j,_) => j.latest(key)),None)
        } else {
          val installed=publish()
          assert(installed)
          assert(f.archive.session(Owner,session).view.generationId.nonEmpty)
        }
        assert(entered)
      } finally { other.shutdownNow(); other.awaitTermination(10,TimeUnit.SECONDS) }
    }
  }
}

final class MemoryPiecesPreparationTest extends PiecesPreparationContract(MemoryPiecesPreparationFixture) with SwitchReachesFinalCompletionInsideGuardedScope

private object MemoryPiecesPreparationFixture extends MemoryPiecesPreparationBackend(identity,true)

private class MemoryPiecesPreparationBackend(decorate: RetrievalUnit => RetrievalUnit,val pieceCountSealCursor: Boolean) extends PiecesPreparationContract.Backend {
  val forms=List(SpaceForm.Piece,SpaceForm.Text)
  import PiecesPreparationContract.{Owner,ReaderFault,Step,SwitchStop,WidePiece}
  import PiecesPreparationJournal.Journal

  def use(config: Config,form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    start(config,IndexProfileCatalog.current(config),form)(work)
  def withAlternate(config: Config,catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    start(config,catalog,SpaceForm.Piece)(work)
  private def start(config: Config,catalog: IndexProfileCatalog,form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit = {
    val clock=new StoreClock(MemoryStore.start)
    val archive=new Archive(config,catalog,clock,if(form==SpaceForm.Piece) MemoryVectorForm.Piece else MemoryVectorForm.Text)
    archive.start(ArchiveDeclaration.of(config,catalog),_ => ())
    archive.joined((_,index) => index.setAdmissionEnabled(Owner,true))
    work(archive)
  }
  private final class Archive(config: Config,catalog: IndexProfileCatalog,clock: StoreClock,form: MemoryVectorForm)
      extends MemoryArchive(config,catalog,clock,form) with PiecesPreparationContract.Fixture {
    override protected def piecesView(unit: RetrievalUnit): RetrievalUnit = decorate(unit)
    def archive: SessionArchive & SessionReads = this
    def competing: SessionArchive = this
    def legacy(id: UUID,text: String): List[(chronicle.api.ContentView,UUID)] = PiecesPreparationContract.searchLegacy(this,id,text)
    private var removedPage=Option.empty[() => Unit]
    def removedTagsPage(work: => Boolean): Boolean = {
      var observed=false
      removedPage=Some(() => observed=true)
      try {
        val answer=work
        munit.Assertions.assert(observed,"preparation did not read the removed parent tag page")
        answer
      } finally removedPage=None
    }
    private var mutation: String => Unit = _ => ()
    private var committed: () => Unit = () => ()
    private var fault=Option.empty[ReaderFault]
    private var switchCommitted: () => Unit = () => ()
    private var completing: () => Unit = () => ()
    private var catchRefusal=false
    private var skipInstall=false
    private var carryTrace=Option.empty[PiecesCarryFixture.Trace]
    def traceCarry(trace: PiecesCarryFixture.Trace)(work: => Boolean): Boolean = {
      carryTrace=Some(trace)
      try work finally carryTrace=None
    }
    override protected def piecesPreparationLane(lane: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane =
      if(omitPreparation) PiecesFillFixture.noPreparation(lane) else carryTrace.fold(lane)(_.lane(lane))
    private var countLimit=RetrievalUnit.MaxManifestPieces
    override protected def piecesCountLimit: Int = countLimit
    override protected def afterPiecesSwitchUnit(): Unit = switchCommitted()
    override protected def beforePiecesSwitchCompletion(): Unit = completing()
    override protected def installPreparedPieces(work: => Unit): Unit =
      if(!skipInstall) try work catch { case e: RetrievalError if catchRefusal && e.code=="stale-claim" => () }
    def withoutIndexInstall(work: => Boolean): Boolean = {
      skipInstall=true
      try work finally skipInstall=false
    }
    private var omitPreparation=false
    def withoutPreparation(work: => Boolean): Boolean = withoutIndexInstall {
      omitPreparation=true
      try work finally omitPreparation=false
    }
    private var fillHooks=Option.empty[PiecesFillFixture.Hooks]
    override protected def piecesFillLane(lane: PiecesFill.Lane): PiecesFill.Lane = fillHooks.fold(lane)(_.lane(lane))
    def fill(session: UUID,limit: Int): PiecesFill.Outcome = fillPieces(session,limit)
    def fillFrom(archive: SessionArchive,session: UUID,limit: Int): PiecesFill.Outcome = archive.asInstanceOf[MemoryArchive].fillPieces(session,limit)
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = {
      fillHooks=Some(setup)
      try work finally fillHooks=None
    }
    def verifyLane(candidate: SessionArchive,settings: Config): SearchVerify.Lane =
      new MemorySearchVerify(candidate.asInstanceOf[MemoryArchive])
    def verifyWrite[A](work: (RetrievalUnit,RetrievalUnit) => A): A =
      publicationSearchUnits.write((_,pieces,heads) => work(pieces,heads))
    def verifyOwners: OwnerMutations = accounts
    def shared: SearchIndex = new MemoryManifestSearch(new MemoryStorage(this,config,catalog,clock,UploadPolicy.production,
      RawStream.Policy.production.epochWindowBytes,new JobBudget(JobLimits.production,clock)),ManifestSearchAdapter.contractDeadline,clock)
    def purgeFilled(session: UUID): Unit = {
      Check(accounts.mutate(Owner)(_.purge(session)),"test","purge did not remove the session")
    }
    def retireFilled(generation: UUID): Unit = locked { retired+=generation; () }
    def addFillTail(key: PiecesPreparationJournal.Key): Unit = locked {
      val stored=generations(key.candidate)
      val content=stored.problems.get
      val chunks=content.chunks :+ content.chunks.last
      generations(key.candidate)=stored.copy(chunks=chunks,
        problems=Some(new MemoryPublication(chunks,content.passages,content.spans,content.links,content.context)))
    }
    def overlapFillOrigins(origin: PiecesPreparationJournal.Key,current: PiecesPreparationJournal.Key): Unit = locked {
      val old=generations(origin.candidate).problems.get
      val stored=generations(current.candidate)
      val content=stored.problems.get
      val a=old.chunks.head
      val b=content.chunks.head
      munit.Assertions.assertNotEquals(a.chunk.id,b.chunk.id)
      munit.Assertions.assertEquals(publications.entries(a.chunk.id).origin,origin.candidate)
      munit.Assertions.assertEquals(publications.entries(b.chunk.id).origin,current.candidate)
      // Both origins' slot zero in the realized membership of a one-slot publication. Memory has
      // no separate interval table; its count/slot-vector check rejects this without a page read.
      val chunks=List(a,b)
      generations(current.candidate)=stored.copy(chunks=chunks,
        problems=Some(new MemoryPublication(chunks,content.passages,content.spans,content.links,content.context)))
    }
    def attemptsUsed(job: UUID): Int = locked(jobs(job).attempts)
    def catchInsideSwitch(continued: () => Unit)(work: => Boolean): Boolean = {
      catchRefusal=true; completing=continued
      try work finally { catchRefusal=false; completing=() => () }
    }
    def atSwitch(stop: SwitchStop)(action: () => Unit)(work: => Boolean): Boolean = stop match {
      case SwitchStop.Written =>
        mutation=op => if(op=="installStage") action()
        try work finally mutation=_ => ()
      case SwitchStop.Committed =>
        switchCommitted=action
        try work finally switchCommitted=() => ()
    }
    def expireAtCompletion(claim: Claim)(work: => Boolean): Boolean = {
      completing=() => expire(claim)
      try work finally completing=() => ()
    }
    def limitCount(limit: Int)(work: => Boolean): Boolean = {
      countLimit=limit
      try work finally countLimit=RetrievalUnit.MaxManifestPieces
    }
    def refuseSingleton(work: => Boolean): Boolean = {
      mutation=op => if(op=="stagePart") throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      try work finally mutation=_ => ()
    }
    def heldIndex[A](work: RetrievalUnit => A): A = locked {
      // Held import/export is not on Chronicle's serving seam. Inspect its actual pieces handle, not a second index.
      val units=publicationSearchUnits
      val index=units.getClass.getDeclaredFields.iterator.filter(_.getType==classOf[MemoryRetrieval]).map { field =>
        field.setAccessible(true)
        field.get(units).asInstanceOf[MemoryRetrieval]
      }.find(_.namespace==SessionProjection.piecesNamespace).get
      index.unit(unit => work(piecesView(unit)))
    }
    def readIndex[A](work: (RetrievalReads,RetrievalReads) => A): A = publicationSearchUnits.read((_,pieces,heads) => work(pieces,heads))
    def reindex: OwnerReindex = this
    def retirements: Int = locked(retirementQueue.size)
    override protected def afterSearchMutation(namespace: String,operation: String): Unit = {
      transitionMutation(namespace,operation)
      if(namespace==SessionProjection.piecesNamespace) mutation(operation)
    }
    override protected def afterPiecesPreparationUnit(): Unit = committed()
    override private[chronicle] def publicationPieces: PublicationPieces = {
      val real=super.publicationPieces
      if(fault.isEmpty && removedPage.isEmpty) real else new PublicationPieces {
        import PublicationPieces.*
        def plan(target: Target): Plan = {
          val plan=real.plan(target)
          if(fault.contains(ReaderFault.OverCount)) plan.copy(count=RetrievalUnit.MaxManifestPieces+1) else plan
        }
        def vectorForm(plan: Plan): ManifestVectorForm = real.vectorForm(plan)
        def recheck(plan: Plan): Unit = real.recheck(plan)
        def tags(plan: Plan,after: Option[String],limit: Int): TagPage = removedPage match {
          case Some(observe) if plan.parent.nonEmpty && after.isEmpty =>
            val surviving=real.tags(plan,None,limit).tags
            Check(surviving.nonEmpty,"test","removed parent tags must precede a surviving tag")
            observe()
            tagPage(Vector.tabulate(limit)(i => (PiecesPreparationContract.removedTag(i+1),false))++surviving.map(_ -> true),limit)
          case _ => real.tags(plan,after,limit)
        }
        def facts(plan: Plan): Facts = real.facts(plan)
        def pieces(plan: Plan,first: Int,limit: Int,selection: Selection): Vector[Piece] = real.pieces(plan,first,limit,selection).map { p =>
          fault match {
            case Some(ReaderFault.Absent) => p.copy(vector=VectorBits.Absent)
            case Some(ReaderFault.NonFinite) => p.copy(vector=VectorBits.Piece(Vector(java.lang.Float.floatToRawIntBits(Float.NaN),0,0)))
            case Some(ReaderFault.Oversized) => p.copy(value=p.value.copy(chunk=p.value.chunk.copy(text=WidePiece)))
            case Some(ReaderFault.OverCount) => throw new AssertionError("pieces read despite the count refusal")
            case None => p
          }
        }
      }
    }
    def read[A](work: PublicationPieces => A): A = locked(work(super.publicationPieces))
    def joined[A](work: (Journal,RetrievalUnit) => A): A = locked {
      publicationSearchUnits.writePublicationJoined((_,_,pieces,_,journal) => work(journal,pieces))
    }
    def interrupted(step: Step,nth: Int)(work: => Boolean): Boolean = {
      val selected=step match {
        case Step.Begin => "beginStage"
        case Step.Pairs | Step.Record => "appendDescription"
        case Step.Leaf => "stagePart"
        case Step.Seal => "sealStage"
      }
      var calls=0
      mutation=op => if(op==selected) {
        calls+=1
        if(calls==nth) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded)
      }
      try work finally mutation=_ => ()
    }
    def afterCommit(action: () => Unit)(work: => Boolean): Boolean = { committed=action; try work finally committed=() => () }
    def byteCeiling: Boolean = false
    def readWithFault(damage: ReaderFault)(work: => Boolean): Boolean = { fault=Some(damage); try work finally fault=None }
    def job(id: UUID): JobState = visibleJobs(Owner).find(_.id==id).get.state
    def verdict(id: UUID): Option[String] = jobs(id).error
    def overlapping[A](claim: Claim)(work: => A): A = locked {
      val row=jobs(claim.jobId)
      row.state=JobState.Complete
      try work finally row.state=JobState.Running
    }
    def expire(claim: Claim): Unit = clock.advance(301.seconds)
    def sweep(claim: Claim): Unit = locked {
      jobs(claim.jobId).state=JobState.Failed
      jobs(claim.jobId).until=None
      publications.sweep()
    }
    def indexing(on: Boolean): Unit = accounts.write { unit =>
      import ponygirls.auth.{IndexingChoice,IndexingService}
      unit.accounts.indexing(IndexingService.Chronicle,config.indexingPolicy).setChoice(Owner,if(on) IndexingChoice.Enable else IndexingChoice.Disable)
      ()
    }
    def retarget(profile: String,epoch: Long): Unit = locked { targets(Owner)=OwnerTarget(profile,epoch); () }
    def abandoned(key: PiecesPreparationJournal.Key): Boolean = locked {
      publications.stagingPoints.exists((_,run,point) => point.generation==key.candidate && run.isEmpty)
    }
    def staged(claim: Claim): UUID = locked(publications.stagingPoints.find(_._1==claim.jobId).get._3.generation)

    // Job transition contract.
    def readTransition[A](work: (Journal,RetrievalReads,RetrievalReads,AnyRef) => A): A = {
      val seam=publicationSearchUnits
      seam.writePublicationJoined { (_,_,pieces,heads,journal) =>
        work(journal,pieces,heads,transitionRowsHeld(seam))
      }
    }
    // The port only reads installed metadata. Use the memory adapter's structural test witness inside the
    // same lock to observe unassigned drafts too, without adding a product read API for private rows.
    private def transitionRowsHeld(seam: MemorySearchUnits): AnyRef = {
      // The compiler may give the private member a qualified name (it does once an inner class reads it).
      val field=classOf[MemorySearchUnits].getDeclaredFields.find(f => f.getName=="state" || f.getName.endsWith("$$state")).getOrElse(throw new NoSuchFieldException("state"))
      field.setAccessible(true)
      val state=field.get(seam)
      val rows=state.getClass.getMethod("rows").invoke(state)
      val held=classOf[MemoryRetrieval.Rows].getMethod("held",classOf[String])
      (held.invoke(rows,SessionProjection.piecesNamespace),held.invoke(rows,SessionProjection.headsNamespace))
    }
    private var transitionMutation: (String,String) => Unit = (_,_) => ()
    def observeTransitionWrites[A](observe: (String,String) => Unit)(work: => A): A = {
      val previous=transitionMutation
      transitionMutation=observe
      try work finally transitionMutation=previous
    }
    def transitionJob(id: UUID): PiecesPreparationContract.TransitionJob = locked {
      val row=jobs(id)
      PiecesPreparationContract.TransitionJob(row.state,row.claim.runId,row.claim.fence,row.claim.indexingEpoch,row.until)
    }
    def positionTransitionHold(claim: Claim,pastEnd: Boolean): Unit = locked {
      val row=jobs(claim.jobId)
      val until=row.until.get
      munit.Assertions.assert(row.state==JobState.Queued && clock.instant().isBefore(until))
      if(pastEnd) clock.advance(java.time.Duration.between(clock.instant(),until).toNanos.nanos+1.nano)
    }
    private var loseRecord=Option.empty[MemoryWrite]
    override protected def write[A](operation: MemoryWrite,changed: A => Option[Boolean])(unit: => A): A = {
      val answer=super.write(operation,changed)(unit)
      if(loseRecord.contains(operation)) throw StorageFailure(StorageFailureClass.Unavailable,None,new RuntimeException("lost hold response"))
      answer
    }
    def loseTransitionRecord[A](provider: Boolean)(work: SessionArchive => A): A = {
      loseRecord=Some(if(provider) MemoryWrite.HoldProvider else MemoryWrite.HoldTransient)
      try work(this) finally loseRecord=None
    }
    def transitionAuth: Auth = transitionAuthFor(config)
    private def transitionAuthFor(declared: Config): Auth = Auth.over(accounts,accounts,declared,new JobBudget(JobLimits.production,clock),clock)
    def startTransitionProfile(declared: Config): (SessionArchive,Auth) = {
      this.start(ArchiveDeclaration.of(declared,IndexProfileCatalog.current(declared)),_ => ())
      (this,transitionAuthFor(declared))
    }

    // Index sweep fixture hooks.
    var sweeping=Option.empty[PiecesSweep]
    override protected def indexSweep: PiecesSweep = sweeping.getOrElse(super.indexSweep)
    def restartSweep(budget: Int): Unit = sweeping=Some(newIndexSweep(budget))
    def sweepOnly: Unit = indexSweep.pass(collectionLog.logger)

    // Index collection fixture hooks.
    var collectionBudget=PiecesCollection.stepsPerNamespace
    val collectionLog=new WorkerLog
    override protected def indexCollectionBudget: Int = collectionBudget
    override protected lazy val indexCollectionLogger: logstage.IzLogger = collectionLog.logger
    def collectionClock: StoreClock = clock
    def refuseCollection[A](error: RuntimeException)(work: => A): A = {
      mutation=op => if(op=="collectManifest") throw error
      try work finally mutation=_ => ()
    }
  }

  def sweep(config: Config,budget: Int)(work: PiecesSweepContract.Store => Unit): Unit =
    use(config,SpaceForm.Piece) { fixture =>
      val root=fixture.asInstanceOf[Archive]
      root.restartSweep(budget)
      work(new PiecesSweepContract.Store {
        val preparation=fixture
        val maintenance=root
        def sweepOnly: Unit = root.sweepOnly
        def logs: List[String] = root.collectionLog.lines
        def purge(id: UUID): Unit = root.purge(id)
        def storedRows: Option[(Int,Int)] = None
        def backlog(namespace: PiecesCollection.Namespace): CollectionBacklog = root.publicationSearchUnits.collectionBacklog(namespace)
        def restartSweep(): Unit = root.restartSweep(budget)
        def observeSweep[A](observe: String => Unit)(run: => A): A =
          root.observeTransitionWrites((ns,op) => if(ns==SessionProjection.piecesNamespace) observe(op))(run)
      })
    }

  // Index collection fixture composition.
  def collection(config: Config,budget: Int)(work: PiecesCollectionContract.Store => Unit): Unit =
    use(config,SpaceForm.Piece) { fixture =>
      val root=fixture.asInstanceOf[Archive]
      root.collectionBudget=budget
      work(new PiecesCollectionContract.Store {
        val preparation=fixture
        val maintenance=root
        val logger=logstage.IzLogger()
        def lines: List[String] = root.collectionLog.lines.filter(_.startsWith("index collection:"))
        def purge(id: UUID): Unit = root.purge(id)
        def storedRows: Option[(Int,Int)] = None
        def collectionClock: StoreClock = root.collectionClock
        def backlog(namespace: PiecesCollection.Namespace): CollectionBacklog = root.publicationSearchUnits.collectionBacklog(namespace)
        def collectorFirst[A](namespace: PiecesCollection.Namespace)(write: SessionArchive => A): A = {
          import java.util.concurrent.{CountDownLatch,TimeUnit}
          import munit.Assertions.assert
          val inUnit=new CountDownLatch(1)
          val release=new CountDownLatch(1)
          root.observeTransitionWrites { (label,operation) =>
            if(label==namespace.label && operation=="collectManifest") {
              inUnit.countDown()
              if(!release.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS)) throw new IllegalStateException("collector was not released")
            }
          } {
            val (_,collecting)=UploadHooks.started("memory collector before writer") {
              root.publicationSearchUnits.collectIndexStep(namespace)
            }
            val writing=try {
              val paused=inUnit.await(UploadHooks.patience.toSeconds,TimeUnit.SECONDS)
              assert(paused,"collector did not reach its step")
              val (thread,task)=UploadHooks.started("memory writer beside collector")(write(root))
              val seen=PiecesCollectionContract.observed(root.waitingForLock(thread) || task.isDone)
              assert(seen && root.waitingForLock(thread),"writer did not queue at the archive lock")
              task
            } finally release.countDown()
            val result=UploadHooks.outcome(collecting)
            assert(result.progressed)
            UploadHooks.outcome(writing)
          }
        }
        def refuseCollection[A](error: RuntimeException)(work: => A): A = root.refuseCollection(error)(work)
        def restart(): Unit = root.start(ArchiveDeclaration.of(config,IndexProfileCatalog.current(config)),_ => ())
        def overlapRead(reader: RetrievalReads => Unit)(collect: => Unit): Unit = {
          val started=new java.util.concurrent.CountDownLatch(1)
          // Memory's joined read holds the archive lock until it has formed the complete snapshot answer.
          val task=root.readIndex { (pieces,_) =>
            val (_,task)=UploadHooks.started("memory collection beside a joined reader") { started.countDown(); collect }
            munit.Assertions.assert(started.await(UploadHooks.patience.toSeconds,java.util.concurrent.TimeUnit.SECONDS))
            reader(pieces)
            task
          }
          UploadHooks.outcome(task)
        }
      })
    }
}
