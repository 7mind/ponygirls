package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesCarryFixture.Trace
import chronicle.PiecesPreparationContract.{Owner, ReaderFault, Step, SwitchStop, TransitionJob}
import chronicle.PiecesPreparationJournal.*
import chronicle.api.*
import io.circe.Json
import java.lang.reflect.{InvocationTargetException, Proxy}
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import munit.Assertions.*
import ponygirls.clickhouse.{ReadView, Row as NativeRow, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.lexical.LexicalRule

/** The ordinary preparation contract's backend: the proof leg's public callback fixture over its owned database, with a
  * publisher of its own beside the proof's two archives. The publisher is a storage on an engine of its own, with a place
  * around its units ([[UnitSeam]]); it runs the real [[ClickHousePiecesPreparation]], with the contract's trace and its
  * injections on the candidate lane, and the real [[ClickHousePiecesSwitch]]. The archive that claims, ingests and reads, the
  * competitor and every observation (the index, the journal, the jobs) are the proof leg's, on its engine: a witness of
  * another engine than the publisher's.
  *
  *  - A stop is the failure of the step's actual call (a call of the index view or of the journal), before it reaches the store.
  *  - `afterCommit` runs when the engine has answered a preparation checkpoint (`UnitSeam.left`); `atSwitch(Committed)` when it has
  *    answered the switch; `atSwitch(Written)` right after the index mutation of an install or a withdrawal inside the switch's
  *    unit (the handle's retrieval mutations), before its block exists.
  *  - A final lease loss is the engine's own: the switch's unit relies, after all its work, on a lease that ended before its stamp,
  *    so the server refuses the block ([[ClickHouseFailure.Kind.LeaseEnded]]) and nothing of the unit exists.
  *  - A damaged reader answers what a store of that fault would; a page of removed parent tags comes before the surviving ones.
  *  - A job's state is written in the store's own stored form ([[JobRows.put]]) and read back by another handle.
  * A later sweep leg builds on this object: `use`/`withAlternate` give the contract's fixture, and the operations that leg needs
  * of the staged sweep and abandonment (`sweep`, `abandoned`, `expire`, `overlapping`, `retirements`) are real operations here. */
private[clickhouse] object ClickHousePreparationLegFixture extends PiecesPreparationContract.Backend {
  import ChronicleKinds.{Job, SGen, Src}

  val forms = ClickHouseHeldProofLegFixture.forms
  val pieceCountSealCursor = ClickHouseHeldProofLegFixture.pieceCountSealCursor

  def use(settings: Config, form: SpaceForm)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseHeldProofLegFixture.use(settings, form)(inner => work(new Case(inner, settings)))
  def withAlternate(settings: Config, catalog: IndexProfileCatalog)(work: PiecesPreparationContract.Fixture => Unit): Unit =
    ClickHouseHeldProofLegFixture.withAlternate(settings, catalog)(inner => work(new Case(inner, settings)))

  /** The refusal that the last publication of a fixture's case swallowed inside its completion callback, if it did. */
  private[clickhouse] def swallowed(f: PiecesPreparationContract.Fixture): Option[RetrievalError] = f match {
    case c: Case => c.swallowedRefusal
    case _ => throw new IllegalArgumentException("not a fixture of the preparation leg")
  }

  private final class Unsubmitted extends RuntimeException(null, null, false, false)

  /** What the publisher's units do around them. The switch's unit is wrapped inside its callback: it notes its view (the
    * writer's overlay), its commit count, the error that left its work, and relies on an ended lease when a case asks. */
  private final class Seam extends UnitSeam {
    @volatile var afterCheckpoint: () => Unit = () => ()
    @volatile var afterSwitch: () => Unit = () => ()
    @volatile var expiring = false
    /** Set once the switch's unit has relied on the ended lease, after its work returned. */
    @volatile var relied = false
    @volatile var commitsAtEntry = -1L
    @volatile var commits: () => Long = () => -1L
    val switching = new AtomicReference[WriteView]()
    val escaped = new AtomicReference[Throwable]()
    def unit[A](name: String, work: WriteView => A): WriteView => A =
      if (name != Units.PublishSwitch) work
      else view => {
        switching.set(view)
        commitsAtEntry = commits()
        try {
          val answer = work(view)
          if (expiring) { view.relyOnLease(view.stamp - 1); relied = true }
          answer
        } catch { case error: Throwable => escaped.set(error); throw error }
        finally switching.set(null)
      }
    def left(name: String): Unit =
      if (name == ClickHousePiecesPreparation.Checkpoint) afterCheckpoint()
      else if (name == Units.PublishSwitch) afterSwitch()
  }

  private final class Case(inner: PiecesPreparationContract.Fixture, config: Config) extends PiecesPreparationContract.Fixture {
    private val base = ClickHouseHeldProofLegFixture.archive(inner.archive)
    private val peer = ClickHouseHeldProofLegFixture.archive(inner.competing)
    private val seam = new Seam
    private val publisher: ClickHouseStorage =
      ClickHouseStorage.withHeadWrites(base.db.engine(), config, base.catalog, global, base.db.limits, seam, None, () => ())
    private val units = publisher.searchUnits.get
    /** Plants are written by one handle and witnessed by another. */
    private val planter: ClickHouseStorage = base.db.storage(base.db.engine(), config)
    private val witness = new ClickHouseSearchUnits(base.db.storage(base.db.engine(), config), base.catalog.preferred)
    seam.commits = () => base.db.db.rows("SELECT count() AS n FROM control WHERE kind = 'commit'").head.whole("n")

    @volatile private var carry = Option.empty[Trace]
    @volatile private var uninstalled = false
    @volatile private var countLimit = RetrievalUnit.MaxManifestPieces
    @volatile private var stopped = Option.empty[(Step, Int)]
    @volatile private var seen = 0
    @volatile private var refusing = false
    @volatile private var damage = Option.empty[ReaderFault]
    @volatile private var forgedFrom = Option.empty[Int]
    @volatile private var offeringRemoved = false
    @volatile private var removedObserved = false
    @volatile private var catching = false
    @volatile private var current = Option.empty[Claim]
    private val swallowing = new AtomicReference[Option[RetrievalError]](None)
    def swallowedRefusal: Option[RetrievalError] = swallowing.get()

    // ---- the candidate lane --------------------------------------------------------------------------------------------

    private def stop(): Unit = { seen += 1; if (stopped.exists(_._2 == seen)) throw RetrievalError.unavailable(UnavailableReason.DeadlineExceeded) }
    private def proxy[A](cls: Class[A], real: A)(before: String => Unit): A =
      cls.cast(Proxy.newProxyInstance(cls.getClassLoader, Array(cls), (_, method, args) => {
        before(method.getName)
        try method.invoke(real, Option(args).getOrElse(Array.empty[AnyRef])*) catch { case e: InvocationTargetException => throw e.getCause }
      }))
    private def indexCall(name: String): Unit = {
      val op = stopped.flatMap { (step, _) =>
        step match {
          case Step.Begin => Some("beginStage")
          case Step.Pairs => Some("appendDescription")
          case Step.Leaf => Some("stagePart")
          case Step.Seal => Some("sealStage")
          case Step.Record => None
        }
      }
      if (op.contains(name)) stop()
      if (refusing && name == "stagePart") throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
    }
    private def journalCall(name: String): Unit = if (name == "record" && stopped.exists(_._1 == Step.Record)) stop()

    /** A reader that reports a forged count reports it everywhere: its own checks of a plan are made against the real one. */
    private def actual(plan: PublicationPieces.Plan): PublicationPieces.Plan =
      forgedFrom.filter(_ => plan.count == RetrievalUnit.MaxManifestPieces + 1).fold(plan)(count => plan.copy(count = count))
    private def faulty(r: PublicationPieces): PublicationPieces =
      if (damage.isEmpty && !offeringRemoved) r else new PublicationPieces {
        import PublicationPieces.*
        def plan(target: Target): Plan = {
          val p = r.plan(target)
          if (damage.contains(ReaderFault.OverCount)) { forgedFrom = Some(p.count); p.copy(count = RetrievalUnit.MaxManifestPieces + 1) } else p
        }
        def vectorForm(plan: Plan): ManifestVectorForm = r.vectorForm(actual(plan))
        def recheck(plan: Plan): Unit = r.recheck(actual(plan))
        def pieces(plan: Plan, first: Int, limit: Int, selection: Selection): Vector[Piece] = r.pieces(actual(plan), first, limit, selection).map { p =>
          damage match {
            case Some(ReaderFault.Absent) => p.copy(vector = VectorBits.Absent)
            case Some(ReaderFault.NonFinite) => p.copy(vector = VectorBits.Piece(Vector(java.lang.Float.floatToRawIntBits(Float.NaN), 0, 0)))
            case Some(ReaderFault.Oversized) => p.copy(value = p.value.copy(chunk = p.value.chunk.copy(text = PiecesPreparationContract.WidePiece)))
            case Some(ReaderFault.OverCount) => throw new AssertionError("pieces read despite the count refusal")
            case None => p
          }
        }
        def tags(plan: Plan, after: Option[String], limit: Int): TagPage =
          // A full page of removed parent tags comes before the surviving ones; the walk goes on from the page's own cursor.
          if (offeringRemoved && plan.parent.nonEmpty && after.isEmpty) {
            val surviving = r.tags(actual(plan), after, limit).tags
            Check(surviving.nonEmpty, "test", "removed tags must precede a surviving tag")
            removedObserved = true
            tagPage(Vector.tabulate(limit)(i => PiecesPreparationContract.removedTag(i + 1) -> false) ++ surviving.map(_ -> true), limit)
          } else r.tags(actual(plan), after, limit)
        def facts(plan: Plan): Facts = r.facts(actual(plan))
        override def fillSegments(plan: Plan, after: Option[Long], limit: Int): Option[Vector[FillSegment]] = r.fillSegments(actual(plan), after, limit)
      }

    private final class Decorated(real: PiecesPreparation.CandidateLane) extends PiecesPreparation.CandidateLane {
      def readCandidate[A](work: PiecesPreparation.CandidateRead => A): A = real.readCandidate(read => work(read.copy(reader = faulty(read.reader))))
      override def carrySlots: Int = real.carrySlots
      def requireStaging(): Unit = real.requireStaging()
      def unit[A](work: PiecesPreparation.Scope => A): A = real.unit { scope =>
        work(scope.copy(reader = faulty(scope.reader), index = proxy(classOf[RetrievalUnit], scope.index)(indexCall),
          journal = proxy(classOf[Journal], scope.journal)(journalCall)))
      }
    }
    private def lane(real: PiecesPreparation.CandidateLane): PiecesPreparation.CandidateLane = {
      val decorated = new Decorated(real)
      carry.fold[PiecesPreparation.CandidateLane](decorated)(_.lane(decorated))
    }

    // ---- the archives ----------------------------------------------------------------------------------------------------

    private def swallow(install: () => Unit): Unit =
      try install() catch { case refusal: RetrievalError if refusal.code == "stale-claim" => swallowing.set(Some(refusal)) }

    val archive: SessionArchive & SessionReads = {
      val native = base.native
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
          current = Some(claim)
          seam.escaped.set(null)
          val preparation = new ClickHousePiecesPreparation(publisher, units, base.catalog, lane)
          if (uninstalled)
            // The real preparation seals its candidate; the legacy publication then commits without the index install.
            publisher.publishContinuing(claim, rows) { (staged, finish) => staged.foreach(preparation.prepare(claim, _, countLimit)); finish(Publication.Ordinary) }
          else {
            val switching =
              if (catching) ClickHousePiecesSwitch.around(publisher, units)(swallow) else new ClickHousePiecesSwitch(publisher, units)
            switching.publish(claim, rows)(preparation.prepare(claim, _, countLimit))
          }
        }
      }
    }
    def competing: SessionArchive = inner.competing

    // ---- scoped arrangements -----------------------------------------------------------------------------------------------

    def traceCarry(trace: Trace)(work: => Boolean): Boolean = { carry = Some(trace); try work finally carry = None }
    def withoutIndexInstall(work: => Boolean): Boolean = { uninstalled = true; try work finally uninstalled = false }
    def limitCount(limit: Int)(work: => Boolean): Boolean = { countLimit = limit; try work finally countLimit = RetrievalUnit.MaxManifestPieces }
    def interrupted(step: Step, nth: Int)(work: => Boolean): Boolean = {
      stopped = Some(step -> nth); seen = 0
      try work finally { stopped = None; seen = 0 }
    }
    def refuseSingleton(work: => Boolean): Boolean = { refusing = true; try work finally refusing = false }
    def readWithFault(fault: ReaderFault)(work: => Boolean): Boolean = { damage = Some(fault); try work finally { damage = None; forgedFrom = None } }
    def afterCommit(action: () => Unit)(work: => Boolean): Boolean = {
      seam.afterCheckpoint = () => try action() catch { case error: Throwable => println(s"preparation leg: the action after a checkpoint ended with $error"); throw error }
      try work finally seam.afterCheckpoint = () => ()
    }
    def removedTagsPage(work: => Boolean): Boolean = {
      offeringRemoved = true; removedObserved = false
      try {
        val answer = work
        assert(removedObserved, "preparation did not read the removed parent tag page")
        answer
      } finally offeringRemoved = false
    }
    /** The refusal is swallowed inside the completion callback, around the install call, once the index scope has seen it. On this
      * store the final completion is never reached after that (`continued` is not told): the guard stands at the scope's exit. */
    def catchInsideSwitch(continued: () => Unit)(work: => Boolean): Boolean = {
      swallowing.set(None); catching = true
      try work finally catching = false
    }
    def atSwitch(stop: SwitchStop)(action: () => Unit)(work: => Boolean): Boolean = stop match {
      case SwitchStop.Written =>
        publisher.accountUnits.observingRetrievalMutations { (namespace, operation) =>
          if (namespace == SessionProjection.piecesNamespace && (operation == "installStage" || operation == "purgeManifest")) action()
        }(work)
      case SwitchStop.Committed =>
        seam.afterSwitch = action
        try work finally seam.afterSwitch = () => ()
    }
    def expireAtCompletion(claim: Claim)(work: => Boolean): Boolean = {
      seam.expiring = true; seam.relied = false
      try {
        val answer = work
        assert(seam.relied, "the switch's unit did not reach the reliance on the ended lease")
        answer
      } finally seam.expiring = false
    }

    /** The real switch, up to the end of its callback with the install and the withdrawal in the writer's overlay, then leaving with the
      * supplied failure before the engine has a block to submit: the overlay shows an installed head that no other handle sees, the
      * error that left the unit's work is the one raised, and no block of the unit was recorded. */
    override def abortPublicationBeforeSubmit(failure: StorageFailure)(reached: () => Unit)(work: => Boolean): Boolean = {
      def overlay(): Unit = {
        val view = Option(seam.switching.get()).getOrElse(fail("the install was observed outside the switch's unit"))
        val id = current.getOrElse(fail("no publication is running")).sessionId.toString
        val inside = units.writeJoinedOn(view)((_, pieces) => pieces.manifestHead(id))
        val committed = peer.units.readSnapshot((_, _, pieces, _) => pieces.manifestHead(id))
        assert(inside.nonEmpty && inside != committed, "the writer's overlay does not hold the installed head")
      }
      val outcome = scala.util.Try(atSwitch(SwitchStop.Written)(() => { overlay(); reached(); throw failure })(work))
      try {
        assert(seam.escaped.get() eq failure, "the raised failure is not what escaped the unit's work")
        assertEquals(seam.commits(), seam.commitsAtEntry, "a block was submitted by the aborted switch")
      } finally seam.escaped.set(null)
      outcome.get
    }

    /** A recorded size above which the store admits no piece: the real index refuses the contract's wide piece, or it does not. The
      * staging runs in a writer that never commits. */
    private lazy val ceiling: Boolean = {
      val authority = ManifestAuthority("chronicle-pieces/probe", Some("probe"))
      val source = UUID.randomUUID().toString
      val owners = Set(Owner)
      val chunk = InputChunk("wide", PiecesPreparationContract.WidePiece, ChunkProvenance("text", None, None, None))
      val done = StageProgress.append(StageProgress.Empty, chunk, None)
      var refused = Option.empty[Boolean]
      try peer.units.write { (_, index, _) =>
        val now = index.incarnation(source)
        val life = if (now.live) now else index.createIncarnation(source, now)(true)
        val description = index.beginDescription(DescriptionSpec(source, life, DescriptionTarget.Install("probe", None, owners), "probe-request",
          ManifestDescription(Vector.empty, Set.empty, true, false, None), 0))
        val stage = index.beginStage(StageSpec(source, life, "probe", None, authority, LexicalRule.id, ManifestMode.WordsOnly, 1, description, owners, Some(Owner), None,
          done.digest, None))(Some(authority))
        refused = Some(
          try { index.stagePart(stage, StagePart.Chunks(0, Vector(chunk), Vector(None)))(Some(authority)); false }
          catch { case e: RetrievalError if e.code == "unavailable" && e.reason.contains(UnavailableReason.CapacityExceeded) => true })
        throw new Unsubmitted
      } catch { case _: Unsubmitted => () }
      refused.getOrElse(fail("the probe did not reach the staging of the wide piece"))
    }
    def byteCeiling: Boolean = ceiling

    // ---- observations and plants on the store's own rows ------------------------------------------------------------------

    private def stored(view: ReadView, id: UUID): StoredJob = JobRows.value(Job, view.get(Job.name, Job.key(id)).get.body)
    /** The job's row written by the store's own writer of a job ([[JobRows.put]]) and read back by a handle of another engine. */
    private def changeJob(id: UUID)(change: StoredJob => StoredJob): StoredJob = {
      val before = witnessJob(id)
      val after = change(before)
      planter.writing { view =>
        assertEquals(stored(view, id), before)
        JobRows.put(view, after)
      }
      assertEquals(witnessJob(id), after)
      before
    }
    private def witnessJob(id: UUID): StoredJob = witness.readSnapshot((view, _, _, _) => stored(view, id))

    def overlapping[A](claim: Claim)(work: => A): A = {
      val original = changeJob(claim.jobId)(_.copy(state = JobState.Complete))
      try work finally changeJob(claim.jobId)(_ => original)
    }
    def expire(claim: Claim): Unit = {
      val h = ClickHouseHeldProofLegFixture.archive(inner.competing)
      val changed = h.native.writing { view =>
        val job = stored(view, claim.jobId)
        assert(ClickHousePiecesSwitch.bound(claim, job) && job.owner == claim.owner && job.targetEpoch == claim.targetEpoch &&
          job.state == JobState.Running && job.until.nonEmpty, "the named claim does not own this lease")
        val ended = job.copy(until = Some(ClickHouseJobTimes.fromMillis(Math.addExact(view.stamp, -1000L))))
        JobRows.put(view, ended)
        ended
      }
      assertEquals(witnessJob(claim.jobId), changed)
    }
    def sweep(claim: Claim): Unit = {
      changeJob(claim.jobId)(_.copy(state = JobState.Failed, until = None))
      peer.native.maintenance.sweepStaged.unsafeRunSync()
    }
    /** The staged generation of the key is marked abandoned. The whole kind is read (its prefix is empty): the case's database
      * holds the staged generations of this case only. */
    def abandoned(key: Key): Boolean = peer.native.reading { view =>
      view.range(SGen.page()(None, 64)).map(SGenRow.value).exists(s => s.generation == key.candidate && s.abandoned)
    }
    /** The lineages that the switches left to a retirement: a root's switch writes one for the lineage it replaces. The whole kind is
      * read (an empty prefix) in the case's own database; a ticket of a prepare is not a retirement the switch left. */
    def retirements: Int = peer.native.reading(view =>
      Users.rest(view, RetireRow.kind, view.range(RetireRow.kind.page()(None, Users.PageRows))).map(RetireRow.value).count(_.what == RetireRow.Lineage))
    def reindex: OwnerReindex = peer.native.reindex
    def legacy(id: UUID, text: String): List[(ContentView, UUID)] = PiecesPreparationContract.searchLegacy(peer.native, id, text)

    // ---- the reason-only damage ---------------------------------------------------------------------------------------------

    private final case class Image(history: Vector[Attempt], seeks: Vector[Option[NativeRow]], job: Option[NativeRow], source: Option[NativeRow],
        point: PiecesSwitch.IndexPoint, status: Option[StageStatus], row: Option[NativeRow])
    private def image(attempt: Attempt): Image = witness.readSnapshot { (view, _, pieces, _) =>
      val key = attempt.key
      val job = attempt.binding.origin match {
        case Origin.Claimed(id, _, _, _) => view.get(Job.name, Job.key(id))
        case _ => None
      }
      Image(ClickHousePiecesJournal.read(view).history(key), ClickHousePiecesJournalRows.lookup(attempt).toVector.sorted.map(k => view.get(ClickHousePiecesJournalRows.seek.name, k)),
        job, view.get(Src.name, Src.key(key.session)), PiecesSwitch.point(pieces, key.session.toString), attempt.stage.map(pieces.stageStatus),
        view.get(ClickHousePiecesJournalRows.kind.name, ClickHousePiecesJournalRows.key(key, attempt.number)))
    }
    private def parsed(text: String): Json = io.circe.parser.parse(text).fold(e => fail(s"a body is not JSON: $e"), identity)
    private def same(a: NativeRow, b: NativeRow): Boolean = a.kind == b.kind && a.key == b.key && a.columns == b.columns && parsed(a.body) == parsed(b.body)

    /** The stored attempt's body with its `reason` member replaced, in the store's own stored form. The row the store holds is the
      * recorded attempt's (read by a handle of another engine, with its seek rows), the writer finds exactly that row, and
      * the row read back by another handle is the changed attempt's, nothing else moving: neighbours, the pointer, the job and the
      * index. */
    override def damageReason(recorded: Attempt, reason: Reason): Unit = {
      val rows = ClickHousePiecesJournalRows
      val changed = recorded.copy(reason = Some(reason))
      val before = image(recorded)
      val held = before.row.getOrElse(fail("the recorded attempt is not stored"))
      assert(same(held, rows.row(recorded)), "the stored row is not the recorded attempt's")
      assertEquals(before.history.lastOption, Some(recorded))
      assertEquals(before.seeks, rows.lookup(recorded).toVector.sorted.map(k => Some(rows.pointer(k, recorded))))
      assertEquals(rows.lookup(changed), rows.lookup(recorded))
      val body = parsed(held.body).hcursor.downField("reason").set(Json.fromString(reason.toString)).top.getOrElse(fail("no reason member in the row"))
      val after = held.copy(body = body.noSpaces)
      assertNotEquals(parsed(after.body), parsed(held.body))
      assert(same(after, rows.row(changed)), "the edited row is not the changed attempt's stored form")
      planter.writing { view =>
        assertEquals(view.get(rows.kind.name, held.key), Some(held))
        rows.lookup(recorded).foreach(k => assertEquals(view.get(rows.seek.name, k), Some(rows.pointer(k, recorded))))
        view.put(after)
      }
      val now = image(changed)
      assertEquals(now.row, Some(after))
      assertEquals(rows.value(now.row.get), changed)
      assertEquals(now.history, before.history.init :+ changed)
      assertEquals((now.seeks, now.job, now.source, now.point, now.status), (before.seeks, before.job, before.source, before.point, before.status))
    }

    export inner.{read, joined, heldIndex, readIndex, indexing, staged, job, verdict, retarget}

    private def outsideLeg: Nothing = throw new UnsupportedOperationException("not a preparation leg fixture operation")
    def withoutPreparation(work: => Boolean): Boolean = outsideLeg
    def fill(session: UUID, limit: Int): PiecesFill.Outcome = outsideLeg
    def fillFrom(archive: SessionArchive, session: UUID, limit: Int): PiecesFill.Outcome = outsideLeg
    def withFill[A](setup: PiecesFillFixture.Hooks)(work: => A): A = outsideLeg
    def verifyLane(candidate: SessionArchive, settings: Config): SearchVerify.Lane = outsideLeg
    def verifyWrite[A](work: (RetrievalUnit, RetrievalUnit) => A): A = outsideLeg
    def verifyOwners: OwnerMutations = outsideLeg
    def shared: SearchIndex = outsideLeg
    def purgeFilled(session: UUID): Unit = outsideLeg
    def retireFilled(generation: UUID): Unit = outsideLeg
    def addFillTail(key: Key): Unit = outsideLeg
    def overlapFillOrigins(origin: Key, current: Key): Unit = outsideLeg
    def attemptsUsed(job: UUID): Int = outsideLeg
    def readTransition[A](work: (Journal, RetrievalReads, RetrievalReads, AnyRef) => A): A = outsideLeg
    def observeTransitionWrites[A](observe: (String, String) => Unit)(work: => A): A = outsideLeg
    def transitionJob(id: UUID): TransitionJob = outsideLeg
    def positionTransitionHold(claim: Claim, pastEnd: Boolean): Unit = outsideLeg
    def loseTransitionRecord[A](provider: Boolean)(work: SessionArchive => A): A = outsideLeg
    def transitionAuth: Auth = outsideLeg
    def startTransitionProfile(config: Config): (SessionArchive, Auth) = outsideLeg
  }
}
