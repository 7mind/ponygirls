package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.util.UUID
import ponygirls.mongodb.{Doc, Query, Stored, WriteUnit}
import ponygirls.retrieval.*
import ponygirls.retrieval.mongodb.MongoRetrieval

final class MongoPiecesPreparationTest extends PiecesPreparationContract(MongoPiecesFixture) with SwitchReachesFinalCompletionInsideGuardedScope

private[mongodb] object MongoPiecesFixture extends PiecesPreparationContract.Backend {
  import PiecesPreparationContract.*
  import PiecesPreparationJournal.{Attempt, Journal, Key}
  val forms = List(SpaceForm.Piece)
  val pieceCountSealCursor = false
  def use(config: Config, form: SpaceForm)(work: Fixture => Unit): Unit = {
    require(form == SpaceForm.Piece)
    withAlternate(config, IndexProfileCatalog.current(config))(work)
  }
  def withAlternate(config: Config, catalog: IndexProfileCatalog)(work: Fixture => Unit): Unit =
    MongoFixture(fixture => work(new Case(fixture, config, catalog)))

  final class Case(fixture: MongoFixture, config: Config, catalog: IndexProfileCatalog) extends Fixture {
    private var carry = Option.empty[PiecesCarryFixture.Trace]
    private var mutation: String => Unit = _ => ()
    private var transition: (String, String) => Unit = (_, _) => ()
    private var committed = () => ()
    private var switched = () => ()
    private var writeStop = () => ()
    private var partChecked = () => ()
    private var completing: WriteUnit => Unit = _ => ()
    private var journalRecord = () => ()
    private var catchStale = false
    private var skipPreparation = false
    private var skipInstall = false
    private var countLimit = RetrievalUnit.MaxManifestPieces
    private var damage = Option.empty[ReaderFault]
    private var offerRemoved = false
    private var removedObserved = false
    private val faults = new StoreFaults
    private val runtime = fixture.store()
    runtime.direct.prepare()
    MongoRetrieval.initialize(runtime)
    val journalCollection = MongoPiecesJournalDocs.collection
    Catalogue.ensureJoined(runtime.direct)
    runtime.direct.ensure(journalCollection.name, journalCollection.indexes)
    private val seam = new UnitSeam {
      def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = faults.unit(name, work)
      def left(name: String): Unit = {
        faults.left(name)
        if (name == MongoPiecesPreparation.Checkpoint) committed()
        if (name == Units.PublishSwitch) switched()
      }
      def part(part: StagedPart): Unit = faults.part(part)
      override def uploadPartChecked(): Unit = partChecked()
    }
    private val hooks = MongoSearchUnits.Hooks((namespace, op) => {
      transition(namespace, op)
      if (namespace == SessionProjection.piecesNamespace) {
        mutation(op)
        if (op == "installStage") writeStop()
      }
    }, () => ())
    private val prepare = MongoPiecesPreparation.Hooks(
      lane => {
        val real = new PiecesPreparation.CandidateLane {
          private def reader(r: PublicationPieces): PublicationPieces = new PublicationPieces {
            import PublicationPieces.*
            def plan(target: Target): Plan = {
              val p = r.plan(target)
              if (damage.contains(ReaderFault.OverCount)) p.copy(count = RetrievalUnit.MaxManifestPieces + 1) else p
            }
            def vectorForm(plan: Plan): ManifestVectorForm = r.vectorForm(plan)
            def recheck(plan: Plan): Unit = r.recheck(plan)
            def pieces(plan: Plan, first: Int, limit: Int, selection: Selection): Vector[Piece] = r.pieces(plan, first, limit, selection).map { p => damage match {
              case Some(ReaderFault.Absent) => p.copy(vector = VectorBits.Absent)
              case Some(ReaderFault.NonFinite) => p.copy(vector = VectorBits.Piece(Vector(java.lang.Float.floatToRawIntBits(Float.NaN), 0, 0)))
              case Some(ReaderFault.Oversized) => p.copy(value = p.value.copy(chunk = p.value.chunk.copy(text = WidePiece)))
              case Some(ReaderFault.OverCount) => throw new AssertionError("pieces read despite the count refusal")
              case None => p
            }}
            def tags(plan: Plan, after: Option[String], limit: Int): TagPage = {
              if (offerRemoved && plan.parent.nonEmpty && after.isEmpty) {
                val surviving = r.tags(plan, after, limit).tags
                Check(surviving.nonEmpty, "test", "removed tags must precede a surviving tag")
                removedObserved = true
                tagPage(Vector.tabulate(limit)(i => removedTag(i + 1) -> false) ++ surviving.map(_ -> true), limit)
              } else r.tags(plan, after, limit)
            }
            def facts(plan: Plan): Facts = r.facts(plan)
          }
          def requireStaging(): Unit = lane.requireStaging()
          def readCandidate[A](work: PiecesPreparation.CandidateRead => A): A = lane.readCandidate(s => work(s.copy(reader = reader(s.reader))))
          def unit[A](work: PiecesPreparation.Scope => A): A = lane.unit(s => work(s.copy(reader = reader(s.reader))))
        }
        if (skipPreparation) PiecesFillFixture.noPreparation(lane) else carry.fold(real)(_.lane(real))
      }, journal => new Journal {
        export journal.{record as _, *}
        override def beforeNewFill(key: Key): Unit = journal.beforeNewFill(key)
        def record(a: Attempt, replaced: Option[Attempt]): Unit = { journalRecord(); journal.record(a, replaced) }
      }, () => countLimit)
    private val switching = MongoPiecesSwitch.Hooks(action => {
      if (!skipInstall) try action() catch { case e: RetrievalError if catchStale && e.code == "stale-claim" => () }
    }, unit => completing(unit))
    def opened(settings: Config, profiles: IndexProfileCatalog, bounds: UnitBounds = Limits.production.unit): MongoStorage = {
      val store = fixture.db.store(runtime.limits.copy(unitDocuments = bounds.documents, unitIndexEntries = bounds.indexEntries))
      MongoStorage.withSearchUnits(store, settings, profiles, Limits.production.copy(unit = bounds), seam, hooks, MongoFilePlacement.Native, prepare, switching)
    }
    val archive: MongoStorage = opened(config, catalog)
    archive.start(ArchiveDeclaration.of(config, catalog), _ => ())
    private val verification = opened(config, catalog)
    val competing: MongoStorage = verification
    val legacyStore = new MongoContractStore(config, fixture)
    private def units = verification.searchUnits.get
    def legacy(id: UUID, text: String): List[(ContentView, UUID)] = searchLegacy(verification, id, text)
    def removedTagsPage(work: => Boolean): Boolean = {
      offerRemoved = true
      removedObserved = false
      try {
        val result = work
        Check(removedObserved, "test", "the removed-tag page was not examined")
        result
      } finally offerRemoved = false
    }
    def traceCarry(trace: PiecesCarryFixture.Trace)(work: => Boolean): Boolean = { carry = Some(trace); try work finally carry = None }
    def read[A](work: PublicationPieces => A): A = verification.reading(unit => work(new MongoPublicationPieces(unit, verification.standing(unit, _))))
    def joined[A](work: (Journal, RetrievalUnit) => A): A = joinedOn(MongoSearchUnits.Switches(1, 0))(work)
    // Receipt mismatch arrangements detach and replace in one borrow; charge both native switches.
    override def verifyJoined[A](work: (Journal, RetrievalUnit) => A): A = joinedOn(MongoSearchUnits.Switches(2, 0))(work)
    private def joinedOn[A](switches: MongoSearchUnits.Switches)(work: (Journal, RetrievalUnit) => A): A = units.writeJoined(switches) { (native, _, pieces, _) =>
      val journal = MongoPiecesJournal.write(native)
      val damaged = new Journal {
        export journal.{record as _, *}
        def record(a: Attempt, replaced: Option[Attempt]): Unit = {
          // This fixture operation plants the corrupt terminal reason directly. The product journal rightly
          // refuses to rewrite a terminal checkpoint, so it cannot be used to arrange this damage.
          if (a.state == PiecesPreparationJournal.State.NotIndexable && replaced.isEmpty &&
              journal.latest(a.key).exists(old => old.reason != a.reason && old.copy(reason = a.reason) == a))
            native.in(journalCollection.name).put(MongoPiecesJournalDocs.document(a))
          else journal.record(a, replaced)
        }
      }
      work(damaged, pieces)
    }
    def heldIndex[A](work: RetrievalUnit => A): A = joined((_, pieces) => work(pieces))
    def readIndex[A](work: (RetrievalReads, RetrievalReads) => A): A = units.readForFill((_, _, pieces, heads) => work(pieces, heads))
    def interrupted(step: Step, nth: Int)(work: => Boolean): Boolean = {
      var calls = 0
      def at(): Unit = { calls += 1; if (calls == nth) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded) }
      step match {
        case Step.Record => journalRecord = () => at()
        case _ =>
          val op = step match {
            case Step.Begin => "beginStage"
            case Step.Pairs => "appendDescription"
            case Step.Leaf => "stagePart"
            case Step.Seal => "sealStage"
            case Step.Record => throw new AssertionError("journal")
          }
          mutation = actual => if (actual == op) at()
      }
      try work finally { mutation = _ => (); journalRecord = () => () }
    }
    def afterCommit(action: () => Unit)(work: => Boolean): Boolean = { committed = action; try work finally committed = () => () }
    def withoutIndexInstall(work: => Boolean): Boolean = { skipInstall = true; try work finally skipInstall = false }
    def withoutPreparation(work: => Boolean): Boolean = withoutIndexInstall { skipPreparation = true; try work finally skipPreparation = false }
    def catchInsideSwitch(continued: () => Unit)(work: => Boolean): Boolean = {
      catchStale = true; completing = _ => continued()
      try work finally { catchStale = false; completing = _ => () }
    }
    def atSwitch(stop: SwitchStop)(action: () => Unit)(work: => Boolean): Boolean = stop match {
      case SwitchStop.Written => writeStop = action; try work finally writeStop = () => ()
      case SwitchStop.Committed => switched = action; try work finally switched = () => ()
    }
    /** The upload part's unit has read and checked its upload and has written nothing yet: it holds the store's writer. */
    def atUploadPart[A](action: () => Unit)(work: => A): A = { partChecked = action; try work finally partChecked = () => () }
    def limitCount(limit: Int)(work: => Boolean): Boolean = { countLimit = limit; try work finally countLimit = RetrievalUnit.MaxManifestPieces }
    def refuseSingleton(work: => Boolean): Boolean = {
      mutation = op => if (op == "stagePart") throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
      try work finally mutation = _ => ()
    }
    def expireAtCompletion(claim: Claim)(work: => Boolean): Boolean = {
      completing = unit => JobDocs.put(unit, stored(unit, claim.jobId).copy(until = Some(unit.now.minusSeconds(1))))
      try work finally completing = _ => ()
    }
    def readWithFault(fault: ReaderFault)(work: => Boolean): Boolean = { damage = Some(fault); try work finally damage = None }
    val byteCeiling = true
    private def stored(unit: ponygirls.mongodb.ReadUnit, id: UUID): StoredJob = JobDocs.get(unit, id).get
    private def change(id: UUID)(write: (WriteUnit, StoredJob) => StoredJob): Unit = verification.writing(unit => JobDocs.put(unit, write(unit, stored(unit, id))))
    def job(id: UUID): JobState = legacyStore.job(id).state
    def verdict(id: UUID): Option[String] = legacyStore.job(id).error
    def attemptsUsed(job: UUID): Int = legacyStore.job(job).attempts
    def overlapping[A](current: Claim)(work: => A): A = {
      change(current.jobId)((_, j) => j.copy(state = JobState.Complete))
      try work finally change(current.jobId)((_, j) => j.copy(state = JobState.Running))
    }
    def expire(claim: Claim): Unit = change(claim.jobId)((unit, j) => j.copy(until = Some(unit.now.minusSeconds(1))))
    def sweep(claim: Claim): Unit = {
      change(claim.jobId)((_, j) => j.copy(state = JobState.Failed, until = None))
      verification.maintenance.sweepStaged.unsafeRunSync()
    }
    def indexing(on: Boolean): Unit = legacyStore.chooseIndexing(Owner, on)
    def retarget(profile: String, epoch: Long): Unit = verification.writing(unit => Targets.put(unit, Owner, OwnerTarget(profile, epoch)))
    def staged(claim: Claim): UUID = legacyStore.staged(claim.jobId).get
    def abandoned(key: Key): Boolean = verification.reading { unit =>
      StagedDocs.collection.in(unit).first(Query(Doc("generation" -> Doc.text(key.candidate.toString)))).exists(StagedDocs.staging(_).abandoned)
    }

    def readTransition[A](work: (Journal, RetrievalReads, RetrievalReads, AnyRef) => A): A = units.writeJoined(MongoSearchUnits.Switches.Facts) { (native, _, pieces, heads) =>
      val drafts = native.in(MongoRetrieval.Staged).all(Query.all.sorted(ContentRows.ascending))
      work(MongoPiecesJournal.write(native), pieces, heads, drafts)
    }
    def transitionJob(id: UUID): TransitionJob = verification.reading { unit =>
      val j = stored(unit, id)
      TransitionJob(j.state, j.run, j.fence, j.indexingEpoch, j.until)
    }
    def observeTransitionWrites[A](observe: (String, String) => Unit)(work: => A): A = { transition = observe; try work finally transition = (_, _) => () }
    def positionTransitionHold(claim: Claim, pastEnd: Boolean): Unit = change(claim.jobId) { (unit, j) =>
      Check(j.state == JobState.Queued && j.until.nonEmpty && j.run == claim.runId && j.fence == claim.fence, "test", "wrong held job")
      j.copy(until = Some(unit.now.plusSeconds(if (pastEnd) -1 else 600)))
    }
    def loseTransitionRecord[A](provider: Boolean)(work: SessionArchive => A): A = {
      val operation = if (provider) StoreOperation.HoldProvider else StoreOperation.HoldTransient
      faults.arm(StoreFault(operation, StorageFailureClass.Unavailable, FaultEffect.Lost, 1))
      work(competing)
    }
    private def auth(storage: MongoStorage, settings: Config): Auth = Auth.over(storage.accounts, storage.mutations, settings,
      new JobBudget(JobLimits.production, storage.accountClock), storage.accountClock)
    def transitionAuth: Auth = auth(verification, config)
    def startTransitionProfile(cfg: Config): (SessionArchive, Auth) = {
      val profiles = IndexProfileCatalog.current(cfg)
      val next = opened(cfg, profiles)
      next.start(ArchiveDeclaration.of(cfg, profiles), _ => ())
      next -> auth(next, cfg)
    }
    def shared: SearchIndex = verification.manifestSearch(ManifestSearchAdapter.contractDeadline, ManifestSearchAdapter.clock)
    def reindex: OwnerReindex = verification.reindex
    def retirements: Int = legacyStore.retirements
    def verifyOwners: OwnerMutations = verification.mutations
    // A verifier arrangement can retire two heads, or detach a head and install its older revision.
    def verifyWrite[A](work: (RetrievalUnit, RetrievalUnit) => A): A =
      units.writeJoined(MongoSearchUnits.Switches(pieces = 1, heads = 2))((_, _, pieces, heads) => work(pieces, heads))
    // Keep the neutral projection; the native seal consumes opaque piece and pair cursors before it can switch.
    override def verifyPlantHead(heads: RetrievalUnit, owner: String, id: UUID, revision: Int, request: IngestRequest): Unit = {
      val info = SessionInfo(ContentView(revision, None), id, owner, revision, None, request.metadata, request.source, request.completion, request.redacted)
      MongoHeadDualWrite.install(heads, SessionProjection.liveHead(info, None), request.requestId.toString)
    }
    // The matching checkpoint must use the native journal's description binding. The planted damage is the
    // altered summary at slot 1, not the description request; both the stage and receipt remain real writes.
    override def verifyDescriptionRequest(attempt: Attempt): String = attempt.request
    def purgeFilled(session: UUID): Unit = MongoAccountHooks.purge(verification, session)
    def retireFilled(generation: UUID): Unit = legacyStore.retire(generation)
    // The verifier contract builds ordinary published state using the real fill lane.
    private var fillHooks = Option.empty[PiecesFillFixture.Hooks]
    def fill(session: UUID, limit: Int): PiecesFill.Outcome = {
      val real = new MongoPiecesFill(archive, catalog, session)
      PiecesFill.run(session, fillHooks.fold[PiecesFill.Lane](real)(_.lane(real)), limit)
    }
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = {
      val previous = fillHooks
      fillHooks = Some(setup)
      try work finally fillHooks = previous
    }
    def verifyLane(candidate: SessionArchive, settings: Config): SearchVerify.Lane = {
      val deployment = candidate.asInstanceOf[MongoStorage]
      new MongoSearchVerify(deployment, if (deployment eq archive) catalog else IndexProfileCatalog.current(settings))
    }
    // These are fixture operations of the separate published-fill contract, not registered here.
    def fillFrom(archive: SessionArchive, session: UUID, limit: Int): PiecesFill.Outcome = throw new NotBuilt("published fill", None)
    def addFillTail(key: Key): Unit = throw new NotBuilt("published fill", None)
    def overlapFillOrigins(origin: Key, current: Key): Unit = throw new NotBuilt("published fill", None)
  }
}
