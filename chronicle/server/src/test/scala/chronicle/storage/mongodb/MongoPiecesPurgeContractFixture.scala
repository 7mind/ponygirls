package chronicle.storage.mongodb

import cats.effect.unsafe.implicits.global
import chronicle.*
import chronicle.PiecesPreparationContract.SwitchStop
import chronicle.api.*
import com.mongodb.client.model.Filters
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** The store-neutral Piece purge contract on MongoDB's real writers. The case's one storage (`MongoPiecesFixture.Case.archive`)
  * serves the ports, the owner's mutations and the uploads, so that a held writer and a contender share the one writer
  * gate of its store, as the processes of a deployment's one owning storage do. Every probe reads the durable rows through
  * a unit of the storage; a restart is a fresh storage on the same database, started as a process starts. */
private[mongodb] trait MongoPiecesPurgeContractFixture extends PiecesPurgeContract {
  protected final def fixture(run: Store => Unit): Unit = MongoFixture { db =>
    val setup = config
    val catalog = IndexProfileCatalog.current(setup)
    val world = new MongoPiecesFixture.Case(db, setup, catalog)
    val joined = new Joined(world, setup, catalog)
    // Each seam reaches the contract's stop on the thread of the held operation's caller, where its hook is installed.
    // The unit of a naming write and of an upload part runs on that caller, inside the store's writer gate. The seal
    // and the switch are reported after their unit committed and the gate was released.
    world.observeTransitionWrites(joined.mutated) {
      world.afterCommit(() => joined.hooks.reached(Stop.Sealed)) {
        world.atSwitch(SwitchStop.Committed)(() => joined.hooks.reached(Stop.Switched)) {
          world.atUploadPart(() => joined.hooks.reached(Stop.PartWrite)) { run(joined); true }
        }
      }
    }
    ()
  }

  private final class Joined(world: MongoPiecesFixture.Case, val setup: Config, catalog: IndexProfileCatalog) extends Store {
    val hooks = new Hooks
    @volatile private var storage: MongoStorage = world.archive
    @volatile private var refusal: (String, String) => Unit = (_, _) => ()

    /** Every mutation of the retrieval namespaces of a unit, after it was made inside that unit. A head's install is the
      * last mutation of a naming unit's head write: the unit is still open and holds the store's writer. */
    def mutated(namespace: String, operation: String): Unit = {
      refusal(namespace, operation)
      if (namespace == SessionProjection.headsNamespace && operation == "installStage") hooks.reached(Stop.HeadWrite)
    }

    def archive: SessionArchive & SessionReads = storage
    def index: SearchUnits = storage.searchUnits.get
    def accounts: AccountUnits = storage.accounts
    def mutations: OwnerMutations = timed(storage.mutations)
    def auth: Auth = {
      val current = storage
      Auth.over(current.accounts, timed(current.mutations), setup, new JobBudget(JobLimits.production, current.accountClock), current.accountClock)
    }

    // The owner's unit is the purge's whole cost: both detaches, the sweep notices and the receipt commit in it. Its wall
    // time, from the call to the commit (a contender's includes its wait for the store's writer), is printed for the report.
    private def timed(current: OwnerMutations): OwnerMutations = new OwnerMutations {
      export current.{groups, receipt, retryFailedPlan, massRetryPlan, reindexPlan, profileSwitchPlan, reindexStatus}
      def mutate[A](owner: String)(work: OwnerUnit => A): A = {
        val start = System.nanoTime()
        try current.mutate(owner)(work) finally println(f"MongoDB purge contract owner unit: ${(System.nanoTime() - start) / 1e6}%.1f ms")
      }
    }
    def uploads: UploadStore = storage.uploads(setup, UploadPolicy.production)

    def epochs: (Long, Long) = storage.reading(unit => Epochs.security(unit) -> Epochs.indexing(unit))
    def history(key: PiecesPreparationJournal.Key): Vector[PiecesPreparationJournal.Attempt] =
      storage.searchUnits.get.readForFill((native, _, _, _) => MongoPiecesJournal.read(native).history(key))
    def candidate(claim: Claim): Option[UUID] = world.legacyStore.staged(claim.jobId)

    def withSmallLimit[A](run: => A): A = {
      var answer = Option.empty[A]
      world.limitCount(1) { answer = Some(run); true }
      answer.get
    }

    def refusePurge[A](namespace: String)(run: => A): A = {
      val reached = new AtomicBoolean(false)
      refusal = (reading, operation) => if (reading == namespace && operation == "purgeManifest") {
        reached.set(true)
        throw StorageFailure(StorageFailureClass.Unavailable, None, new IllegalStateException(s"injected after the detach of $namespace"))
      }
      val outcome: Either[Throwable, A] = try Right(run) catch { case failed: Throwable => Left(failed) } finally refusal = (_, _) => ()
      Check(reached.get, "test", s"the purge never detached $namespace")
      outcome.fold(failed => throw failed, identity)
    }

    def deletePurged(): Unit = storage.maintenance.deletePurged.unsafeRunSync()
    def retire(): Unit = storage.maintenance.retire.unsafeRunSync()
    def retirements: Int = world.retirements

    // The revision, head, piece and raw rows under the source's key, and the purge's marker: what the deletion removes.
    def retained(id: UUID): Int = storage.reading { unit =>
      val range = MongoFileBytes.source(id)
      val rows = PurgedSources.sourceRows.map(collection => collection.in(unit).count(range, None)).sum
      Math.toIntExact(rows + PurgedSources.queue.in(unit).count(Filters.eq("_id", id.toString), None))
    }

    def restart(): Unit = {
      val next = world.opened(setup, catalog)
      next.start(ArchiveDeclaration.of(setup, catalog), _ => ())
      storage = next
    }

    // The contender is queued in the store's writer gate, and the gate has one permit: the one the holder's open unit has.
    // Both are read from the threads' own stacks: the contender in the gate's wait for its permit, inside a writing unit
    // of the store; the holder parked by the case's hook inside a writing unit of the store, in the product's own writer.
    def waiting(contender: Thread, holder: Thread): Boolean = {
      def stack(thread: Thread): Vector[StackTraceElement] = thread.getStackTrace.toVector
      def parked(thread: Thread): Boolean = thread.getState == Thread.State.WAITING || thread.getState == Thread.State.TIMED_WAITING
      def in(frames: Vector[StackTraceElement], owner: String, method: String): Boolean =
        frames.exists(frame => frame.getClassName.startsWith(owner) && frame.getMethodName.contains(method))
      def inUnit(frames: Vector[StackTraceElement]): Boolean = in(frames, Frames.gate, "run") && in(frames, Frames.store, "write")
      val queued = stack(contender)
      val held = stack(holder)
      parked(contender) && inUnit(queued) && in(queued, Frames.semaphore, "tryAcquire") &&
        parked(holder) && inUnit(held) && in(held, Frames.store, "transaction") &&
        (in(held, Frames.heads, "naming") || in(held, Frames.uploads, "appendNative"))
    }
  }

  private object Frames {
    val gate = "ponygirls.mongodb.Gate"
    val store = "ponygirls.mongodb.MongoStore"
    val semaphore = "java.util.concurrent.Semaphore"
    val heads = "chronicle.storage.mongodb.MongoHeadDualWrite"
    val uploads = "chronicle.storage.mongodb.MongoUploads"
  }
}
