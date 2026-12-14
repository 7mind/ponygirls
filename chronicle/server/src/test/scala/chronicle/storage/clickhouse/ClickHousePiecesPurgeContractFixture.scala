package chronicle.storage.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.api.*
import java.time.Clock
import java.util.UUID
import java.util.concurrent.{CountDownLatch, TimeUnit}
import java.util.concurrent.atomic.AtomicReference
import ponygirls.clickhouse.{ChronicleUpkeepWriterProbe, ClickHouseEngine, Engines, ReadView, SnapshotQuery, SnapshotTable, WriteView}
import ponygirls.retrieval.RetrievalError
import scala.util.{Using, boundary}

private[clickhouse] trait ClickHousePiecesPurgeContractFixture extends PiecesPurgeContract {
  protected final def fixture(run: Store => Unit): Unit = ClickHouseFixture { database =>
    Using.resource(new Joined(database, config)) { joined =>
      joined.restart()
      run(joined)
    }
  }

  private final class Joined(database: ClickHouseFixture, val setup: Config) extends Store with AutoCloseable {
    import ChronicleKinds.*

    private val catalog = IndexProfileCatalog.current(setup)
    private val declaration = ArchiveDeclaration.of(setup, catalog)
    private val clock = Clock.systemUTC()
    private val resource = ClickHouseEngine.resource(Engines.config(database.db, Engines.Units))
    private var active = Option.empty[(ClickHouseEngine, ClickHouseStorage, IO[Unit])]
    private def engine = active.get._1
    private def storage = active.get._2
    private def search = storage.searchUnits.get
    private val pendingHook = new ThreadLocal[Hooks]
    private val publishingHook = new ThreadLocal[Hooks]

    // The contract calls Store.hooks immediately before Hooks.at on the operation's caller.
    // Hand that hook to the next operation on that thread; ordinary calls don't request one.
    def hooks: Hooks = {
      val point = new Hooks
      pendingHook.set(point)
      point
    }
    private def takeHook(): Option[Hooks] = {
      val pending = Option(pendingHook.get())
      pendingHook.remove()
      pending
    }
    private def withPublicationHook[A](work: => A): A = takeHook() match {
      case None => work
      case Some(point) =>
        publishingHook.set(point)
        try work finally publishingHook.remove()
    }

    private val smallLimit = ThreadLocal.withInitial(() => false)
    private val naming = new AtomicReference[Naming]()
    private val enteringOwnerUnit = new AtomicReference[Thread]()

    // These callbacks are on the publishing caller, after the product unit has committed.
    private val seam = new UnitSeam {
      def unit[A](name: String, work: WriteView => A): WriteView => A = work
      def left(name: String): Unit = name match {
        case ClickHousePiecesPreparation.Checkpoint => Option(publishingHook.get()).foreach(_.reached(Stop.Sealed))
        case Units.PublishSwitch => Option(publishingHook.get()).foreach(_.reached(Stop.Switched))
        case _ => ()
      }
    }

    def restart(): Unit = {
      close()
      val (opened, release) = resource.allocated.unsafeRunSync()
      try {
        val next = ClickHouseStorage.withHeadWrites(opened, setup, catalog, global, database.limits, seam, None, () => named(Stop.HeadWrite))
        next.start(declaration, _ => ())
        next.writing(next.searchUnits.get.initialize)
        active = Some((opened, next, release))
      } catch {
        case scala.util.control.NonFatal(error) => release.unsafeRunSync(); throw error
      }
    }

    def close(): Unit = {
      val prior = active
      active = None
      prior.foreach(_._3.unsafeRunSync())
    }

    def archive: SessionArchive & SessionReads = {
      val current = storage
      new ForwardingArchive(current) with SessionReads {
        export current.{locateMessage, passages, passageSpans}
        def readSession(reader: String, id: UUID, view: Option[ContentView], budget: ReadBudget): SessionResult = current.readSession(reader, id, view, budget)
        def messages(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): MessagesResult =
          current.messages(reader, id, from, limit, view, budget)
        def pageChunks(reader: String, id: UUID, from: Int, limit: Int, view: Option[ContentView], budget: ReadBudget): ChunksResult =
          current.pageChunks(reader, id, from, limit, view, budget)
        def statuses(reader: String, from: Int, limit: Int, budget: ReadBudget): StatusResult = current.statuses(reader, from, limit, budget)
        def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: Span, before: Int, after: Int, budget: ReadBudget): MessageContextResult =
          current.readMessageContext(reader, id, view, anchor, before, after, budget)
        def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int,
            budget: ReadBudget): SessionMessageSearchResult = current.searchSessionMessages(reader, id, view, literal, cursor, limit, budget)
        override def ingest(owner: String, request: IngestRequest): IngestReceipt =
          onNaming(Stop.HeadWrite)(current.ingest(owner, request))
        override def publishProblems(claim: Claim, rows: ProblemRows): Boolean = withPublicationHook {
          if (!smallLimit.get()) current.publishWithPieces(claim, rows)
          else {
            val units = current.searchUnits.get
            new ClickHousePiecesSwitch(current, units).publish(claim, rows) { staged =>
              // Capture before the default prepare can execute. The only invocation of neutral prepare is on
              // the storage's real lane, for the generation supplied by the actual switch continuation.
              val lane = boundary[PiecesPreparation.CandidateLane] {
                val preparation = new ClickHousePiecesPreparation(current, units, catalog, lane => boundary.break(lane))
                preparation.prepare(claim, staged)
                ClickHousePiecesPurgeContractFixture.this.fail("preparation did not expose its candidate lane")
              }
              val prepared = PiecesPreparation.prepare(claim, staged.generation, lane, countLimit = 1)
              assertEquals(prepared.flatMap(_.reason), Some(PiecesPreparationJournal.Reason.Count))
              prepared
            }
          }
        }
      }
    }

    def withSmallLimit[A](run: => A): A = {
      smallLimit.set(true)
      try run finally smallLimit.remove()
    }

    def index: SearchUnits = search
    def accounts: AccountUnits = storage.accounts
    def mutations: OwnerMutations = storage.mutations
    def auth: Auth = {
      val current = mutations
      val observed = new OwnerMutations {
        export current.{groups, receipt, retryFailedPlan, massRetryPlan, reindexPlan, profileSwitchPlan, reindexStatus}
        def mutate[A](owner: String)(work: OwnerUnit => A): A = {
          val caller = Thread.currentThread()
          require(enteringOwnerUnit.compareAndSet(null, caller))
          try current.mutate(owner)(work) finally enteringOwnerUnit.set(null)
        }
      }
      Auth.over(accounts, observed, setup, new JobBudget(JobLimits.production, clock), clock)
    }

    def uploads: UploadStore = {
      val current = storage.uploadStore(setup, UploadPolicy.production, name => if (name == ClickHouseUploads.PartUnit) named(Stop.PartWrite))
      new UploadStore {
        export current.{limits, open, status, commit, abort}
        def appendPart(owner: String, id: UUID, part: UploadPart, bodyBytes: Long): UploadState =
          onNaming(Stop.PartWrite)(current.appendPart(owner, id, part, bodyBytes))
      }
    }

    def refusePurge[A](namespace: String)(run: => A): A = storage.accountUnits.observingRetrievalMutations { (ns, op) =>
      if (ns == namespace && op == "purgeManifest") throw RetrievalError("unavailable", "injected after manifest detach")
    }(run)

    private final class Naming(val caller: Thread, val stop: Stop) {
      val reached = new CountDownLatch(1)
      val release = new CountDownLatch(1)
      @volatile var holding = false
    }
    private def await(latch: CountDownLatch): Unit = {
      // Do not wait inside munit's assertion/clue capture: the main thread asserts the queue
      // observation before it releases the caller, which in turn releases this writer.
      if (!latch.await(UploadHooks.patience.toNanos, TimeUnit.NANOSECONDS))
        throw new AssertionError("naming rendezvous did not finish")
    }

    // The product calls back on its owning writer, but only the caller has the neutral thread-local hook.
    // The writer holds the real transaction until the caller finishes that hook (or fails).
    private def named(stop: Stop): Unit = Option(naming.get()).filter(_.stop == stop).foreach { point =>
      point.holding = true
      point.reached.countDown()
      try await(point.release) finally point.holding = false
    }
    private def onNaming[A](stop: Stop)(work: => A): A = takeHook() match {
      case None => work
      case Some(hook) => bridgeNaming(stop, hook)(work)
    }
    private def bridgeNaming[A](stop: Stop, hook: Hooks)(work: => A): A = {
      val point = new Naming(Thread.currentThread(), stop)
      require(naming.compareAndSet(null, point))
      try {
        val (_, operation) = UploadHooks.started("ClickHouse naming call") {
          try work finally point.reached.countDown()
        }
        Using.resource(new AutoCloseable {
          def close(): Unit = {
            point.release.countDown()
            UploadHooks.outcome(operation)
            ()
          }
        }) { _ =>
          await(point.reached)
          if (point.holding) hook.reached(stop)
        }
        UploadHooks.outcome(operation)
      } finally naming.compareAndSet(point, null)
    }
    def waiting(contender: Thread, holder: Thread): Boolean = {
      // This fixture has no background writers. The held operation cannot enqueue another turn while its
      // callback is blocked. The identified owner call is the only possible source of the queued turn.
      val point = naming.get()
      point != null && point.caller == holder && point.holding && enteringOwnerUnit.get() == contender &&
        ChronicleUpkeepWriterProbe.waiting(engine) == 1 && point.holding
    }

    // One snapshot, exact security/indexing keys. Owner authority uses the owner key and receipts the
    // owner/request key in the real ports. Joined Manifest reads use namespace/source keys for life and
    // head, the full namespace prefix for records, and the requested source prefix for lexical search.
    def epochs: (Long, Long) = storage.reading(view => Epochs.security(view) -> Epochs.indexing(view))
    // The journal reads the session/candidate prefix, with ordered ordinals; staging is the exact job/run key.
    def history(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] =
      storage.reading(ClickHousePiecesJournal.read(_).history(key))
    def candidate(claim: Claim): Option[UUID] = storage.reading { view =>
      view.get(SGen.name, SGenRow.key(claim.jobId, claim.runId)).map(SGenRow.value(_).generation)
    }

    def deletePurged(): Unit = storage.maintenance.deletePurged.unsafeRunSync()
    def retire(): Unit = storage.maintenance.retire.unsafeRunSync()
    // The revision prefix is one session. The retirement inventory covers the whole owned case database
    // (empty prefixes). Each scan can read the remaining prefix and whole granules. The counts are of
    // visible control rows, not their versions or physical bytes.
    private def count(view: ReadView, kind: Kind, prefix: String): Long =
      view.select(SnapshotQuery("SELECT count() AS n FROM entries", List(SnapshotTable("entries", kind.name, prefix)), Nil))(_.whole("n")).head
    def retained(id: UUID): Int = storage.reading(view => Math.toIntExact(count(view, Rev, Rev.prefix(id))))
    def retirements: Int = storage.reading { view =>
      Math.toIntExact(count(view, Retire, "") + count(view, RetirementTicket, ""))
    }
  }
}
