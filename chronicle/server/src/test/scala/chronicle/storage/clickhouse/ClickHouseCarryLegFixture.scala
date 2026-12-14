package chronicle.storage.clickhouse

import chronicle.*
import chronicle.PiecesCarryFixture.Trace
import chronicle.PiecesPreparationContract.{ReaderFault, Step, SwitchStop, TransitionJob}
import chronicle.PiecesPreparationJournal.{Journal, Key}
import chronicle.api.*
import java.lang.reflect.{InvocationTargetException, Proxy}
import java.util.UUID
import ponygirls.retrieval.{RetrievalError, RetrievalReads, RetrievalUnit, UnavailableReason}

/** The carry leg's backend: the proof leg's public callback fixture over its owned database, with only the publisher
  * and the competitor wrapped. Both run the real preparation of `ClickHousePiecesPreparation`, with the contract's
  * trace on its candidate lane, and the real `ClickHousePiecesSwitch`; the index, journal, reader and lease
  * observations are the proof leg's own. */
private[clickhouse] object ClickHouseCarryLegFixture extends PiecesPreparationContract.Backend {
  val forms = ClickHouseHeldProofLegFixture.forms
  val pieceCountSealCursor = ClickHouseHeldProofLegFixture.pieceCountSealCursor

  def use(settings: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseHeldProofLegFixture.use(settings, form)(inner => work(new Case(inner)))
  def withAlternate(settings: Config, catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseHeldProofLegFixture.withAlternate(settings, catalog)(inner => work(new Case(inner)))

  private final class Case(inner: PiecesPreparationContract.Fixture) extends PiecesPreparationContract.Fixture {
    private var carry = Option.empty[Trace]
    private var uninstalled = false
    private var countLimit = RetrievalUnit.MaxManifestPieces
    private var stopped = Option.empty[(Step, Int)]
    private var seen = 0

    private def stop(): Unit = { seen += 1; if (stopped.exists(_._2 == seen)) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded) }
    private def proxy[A](cls: Class[A], real: A)(at: String => Boolean): A =
      cls.cast(Proxy.newProxyInstance(cls.getClassLoader, Array(cls), (_, method, args) => {
        if (at(method.getName)) stop()
        try method.invoke(real, Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
      }))
    /** A stop is the failure of the step's actual call, before it reaches the store. */
    private def interrupting(real: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = new PiecesPreparation.CandidateLane {
      def readCandidate[A](work: PiecesPreparation.CandidateRead => A): A = real.readCandidate(work)
      override def carrySlots: Int = real.carrySlots
      def requireStaging(): Unit = real.requireStaging()
      def unit[A](work: PiecesPreparation.Scope => A): A = real.unit { scope =>
        stopped.fold(work(scope)) { (step, _) =>
          val op = step match {
            case Step.Begin => Some("beginStage")
            case Step.Pairs => Some("appendDescription")
            case Step.Leaf => Some("stagePart")
            case Step.Seal => Some("sealStage")
            case Step.Record => None
          }
          work(scope.copy(index = proxy(classOf[RetrievalUnit], scope.index)(op.contains), journal = proxy(classOf[Journal], scope.journal)(name => step == Step.Record && name == "record")))
        }
      }
    }
    private def lane(real: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane =
      carry.fold(interrupting(real))(_.lane(interrupting(real)))

    private def publishing(a: SessionArchive): SessionArchive & SessionReads = {
      val h = ClickHouseHeldProofLegFixture.archive(a)
      val native = h.native
      new ForwardingArchive(native) with SessionReads {
        def readSession(reader: String, id: UUID, view: Option[ContentView], budget: ReadBudget): SessionResult = native.readSession(reader, id, view, budget)
        def messages(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): MessagesResult =
          native.messages(reader, id, from, limit, view, budget)
        def pageChunks(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): ChunksResult =
          native.pageChunks(reader, id, from, limit, view, budget)
        export native.{locateMessage, passages, passageSpans}
        def statuses(reader: String, from: Int, limit: Int, budget: ReadBudget): StatusResult = native.statuses(reader, from, limit, budget)
        def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: Span, before: Int, after: Int, budget: ReadBudget): MessageContextResult =
          native.readMessageContext(reader, id, view, anchor, before, after, budget)
        def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int,
            budget: ReadBudget): SessionMessageSearchResult = native.searchSessionMessages(reader, id, view, literal, cursor, limit, budget)
        override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = {
          val preparation = new ClickHousePiecesPreparation(native, h.units, h.catalog, lane)
          if (uninstalled)
            // The real preparation seals its candidate; the legacy publication then commits without the index install.
            native.publishContinuing(claim, rows) { (staged, finish) => staged.foreach(preparation.prepare(claim, _, countLimit)); finish(Publication.Ordinary) }
          else new ClickHousePiecesSwitch(native, h.units).publish(claim, rows)(preparation.prepare(claim, _, countLimit))
        }
      }
    }

    val archive: SessionArchive & SessionReads = publishing(inner.archive)
    val competing: SessionArchive = publishing(inner.competing)

    def traceCarry(trace: Trace)(work: => Boolean): Boolean = { carry = Some(trace); try work finally carry = None }
    def withoutIndexInstall(work: => Boolean): Boolean = { uninstalled = true; try work finally uninstalled = false }
    def limitCount(limit: Int)(work: => Boolean): Boolean = { countLimit = limit; try work finally countLimit = RetrievalUnit.MaxManifestPieces }
    def interrupted(step: Step, nth: Int)(work: => Boolean): Boolean = {
      stopped = Some(step -> nth); seen = 0
      try work finally { stopped = None; seen = 0 }
    }
    def expire(claim: Claim): Unit = {
      val h = ClickHouseHeldProofLegFixture.archive(inner.competing)
      h.native.writing { view =>
        val kind = JobRows.kind
        val job = JobRows.value(kind, view.get(kind.name, kind.key(claim.jobId)).get.body)
        assert(ClickHousePiecesSwitch.bound(claim, job) && job.owner == claim.owner && job.targetEpoch == claim.targetEpoch &&
          job.state == JobState.Running && job.until.nonEmpty, "the named claim does not own this lease")
        JobRows.put(view, job.copy(until = Some(ClickHouseJobTimes.fromMillis(Math.addExact(view.stamp, -1000L)))))
      }
    }
    private def assert(condition: Boolean, message: String): Unit = if (!condition) throw new AssertionError(message)

    export inner.{read, joined, heldIndex, readIndex, indexing, staged}

    private def outsideCarry: Nothing = throw new UnsupportedOperationException("not a carry fixture operation")
    def legacy(id: UUID, text: String): List[(ContentView, UUID)] = outsideCarry
    def removedTagsPage(work: => Boolean): Boolean = outsideCarry
    def afterCommit(action: () => Unit)(work: => Boolean): Boolean = outsideCarry
    def withoutPreparation(work: => Boolean): Boolean = outsideCarry
    def fill(session: UUID, limit: Int): PiecesFill.Outcome = outsideCarry
    def fillFrom(archive: SessionArchive, session: UUID, limit: Int): PiecesFill.Outcome = outsideCarry
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = outsideCarry
    def verifyLane(candidate: SessionArchive, settings: Config): SearchVerify.Lane = outsideCarry
    def verifyWrite[A](work: (RetrievalUnit, RetrievalUnit) => A): A = outsideCarry
    def verifyOwners: OwnerMutations = outsideCarry
    def shared: SearchIndex = outsideCarry
    def purgeFilled(session: UUID): Unit = outsideCarry
    def retireFilled(generation: UUID): Unit = outsideCarry
    def addFillTail(key: Key): Unit = outsideCarry
    def overlapFillOrigins(origin: Key, current: Key): Unit = outsideCarry
    def attemptsUsed(job: UUID): Int = outsideCarry
    def catchInsideSwitch(continued: () => Unit)(work: => Boolean): Boolean = outsideCarry
    def atSwitch(stop: SwitchStop)(action: () => Unit)(work: => Boolean): Boolean = outsideCarry
    def refuseSingleton(work: => Boolean): Boolean = outsideCarry
    def reindex: OwnerReindex = outsideCarry
    def retirements: Int = outsideCarry
    def expireAtCompletion(claim: Claim)(work: => Boolean): Boolean = outsideCarry
    def readWithFault(fault: ReaderFault)(work: => Boolean): Boolean = outsideCarry
    def byteCeiling: Boolean = outsideCarry
    def job(id: UUID): JobState = outsideCarry
    def verdict(id: UUID): Option[String] = outsideCarry
    def overlapping[A](current: Claim)(work: => A): A = outsideCarry
    def sweep(claim: Claim): Unit = outsideCarry
    def retarget(profile: String, epoch: Long): Unit = outsideCarry
    def abandoned(key: Key): Boolean = outsideCarry
    def readTransition[A](work: (Journal, RetrievalReads, RetrievalReads, AnyRef) => A): A = outsideCarry
    def observeTransitionWrites[A](observe: (String, String) => Unit)(work: => A): A = outsideCarry
    def transitionJob(id: UUID): TransitionJob = outsideCarry
    def positionTransitionHold(claim: Claim, pastEnd: Boolean): Unit = outsideCarry
    def loseTransitionRecord[A](provider: Boolean)(work: SessionArchive => A): A = outsideCarry
    def transitionAuth: Auth = outsideCarry
    def startTransitionProfile(config: Config): (SessionArchive, Auth) = outsideCarry
  }
}
