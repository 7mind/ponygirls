package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import com.mongodb.client.{MongoClient, MongoClients}
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import org.bson.{BsonBoolean, BsonDocument}
import ponygirls.mongodb.{MongoLimits, MongoStore, OwnedMongo, ServerSuite, TestDatabase, WriteUnit}
import scala.jdk.CollectionConverters.*

/** A database of its own on the MongoDB server the runner owns (`nix/tests/with-owned-mongodb.py`, started by
  * `chronicle/scripts/test-mongodb.sh`), for one case, with the stores the case opens over it; all are closed and the
  * database is removed when the case ends. Without the runner's server a case fails here: it never skips. */
final class MongoFixture extends AutoCloseable {
  val db = new TestDatabase(OwnedMongo.required)
  /** The fixture's own client, for what a case reads of the database beside its stores. */
  private val admin: MongoClient = MongoClients.create(db.server.uri)
  /** A store over the database with connections of its own, as a process has one. It lays nothing out. */
  def store(): MongoStore = db.store(ServerSuite.Limits)
  /** A storage over `store`, as a server configured with `config` has it, under `limits`. */
  def storage(store: MongoStore, config: Config, limits: Limits, seam: UnitSeam): MongoStorage = new MongoStorage(store, config, IndexProfileCatalog.current(config), limits, seam)
  /** A storage over a store of its own, under production's limits. */
  def storage(config: Config): MongoStorage = storage(store(), config, Limits.production, UnitSeam.none)
  /** The collections of the database. */
  def collections: Set[String] = admin.getDatabase(db.name).listCollectionNames().asScala.toSet
  /** The indexes of a collection beside the one of `_id`: each with its name, its keys and whether its keys are unique. */
  def indexes(collection: String): Set[(String, BsonDocument, Boolean)] =
    admin.getDatabase(db.name).getCollection(collection, classOf[BsonDocument]).listIndexes(classOf[BsonDocument]).asScala.toSet
      .map(index => (index.getString("name").getValue, index.getDocument("key"), index.getBoolean("unique", BsonBoolean.FALSE).getValue)).filterNot(_._1 == MongoFixture.IdIndex)
  def close(): Unit = try admin.close() finally db.close()
}
object MongoFixture {
  def apply[A](work: MongoFixture => A): A = { val fixture = new MongoFixture; try work(fixture) finally fixture.close() }
  /** The name of the index that the server keeps of every collection's `_id`. */
  private val IdIndex = "_id_"
}

/** What the double of a failing store reports as the origin of a failure it raised. */
final class MongoStoreFault(operation: StoreOperation) extends RuntimeException(s"the MongoDB store's double failed $operation")
/** The faults a case asks of its MongoDB store (ContractStore.failing): the double raises the class, as the in-memory
  * store's does, around the storage's own unit of the operation ([[UnitSeam]]). The next `times` units of the
  * operation that wrote fail with a storage failure of the fault's class: a refused one inside the unit, after its
  * work and before its commit, so that nothing of it exists; a lost one once the unit has committed, where its
  * operation is about to answer. A unit that wrote nothing fails nothing, and a claim's unit only when it took a job,
  * as in memory. A part of a publication is refused whole, inside the unit that records it. The class is the
  * case's: the store's own failures and how the storage classifies them are MongoStartTest's. */
final class StoreFaults extends UnitSeam {
  private[mongodb] val files = new FileGate
  override def uploadPartChecked(): Unit = files.stop(UploadPoint.Part)
  private var armed = Option.empty[StoreFault]
  private var remaining = 0
  /** A unit that an operation asked for, and whether it wrote under an armed fault that loses its answer: its commit
    * is still to come then, and `left` fails the operation once the unit has committed. */
  private final class Asked(val name: String) { val effected = new AtomicBoolean(false) }
  /** The unit that this thread asked for last. The storage asks for a unit's work and tells that the unit has ended
    * on the thread of the operation's caller, while the work itself may run on another (a try with a deadline). */
  private val asked = new ThreadLocal[Asked]
  def arm(fault: StoreFault): Unit = synchronized { armed = Some(fault); remaining = fault.times }
  private def name(operation: StoreOperation): Option[String] = operation match {
    case StoreOperation.Claim => Some(Units.Claim)
    case StoreOperation.Fail => Some(Units.Fail)
    case StoreOperation.ReserveAnnotation => Some(Units.ReserveAnnotation)
    case StoreOperation.RejectAnnotation => Some(Units.RejectAnnotation)
    case StoreOperation.HoldTransient => Some(Units.HoldTransient)
    case StoreOperation.HoldProvider => Some(Units.HoldProvider)
    case StoreOperation.StagePassages(_) | StoreOperation.StagePieces(_) | StoreOperation.SearchEntries(_) => None
  }
  private def failure(fault: StoreFault): StorageFailure = StorageFailure(fault.failureClass, None, new MongoStoreFault(fault.operation))
  /** The armed fault that `selected` holds of, taken: one failure fewer is left. */
  private def taken(selected: StoreFault => Boolean): Option[StoreFault] = synchronized {
    armed.filter(fault => remaining > 0 && selected(fault)).map { fault => remaining -= 1; fault }
  }
  private def armedFor(unit: String): Option[StoreFault] = synchronized(armed.filter(fault => remaining > 0 && name(fault.operation).contains(unit)))
  def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = {
    val mine = new Asked(name)
    asked.set(mine)
    unit => {
      if (name == MongoUploads.OpenUnit) files.stop(UploadPoint.Open)
      if (name == MongoUploads.CommitUnit) files.stop(UploadPoint.Commit)
      val result = work(unit)
      val took = result match { case claimed: Option[?] if name == Units.Claim => claimed.nonEmpty; case _ => unit.wrote }
      if (took) armedFor(name).foreach { fault =>
        if (fault.effect == FaultEffect.Lost) mine.effected.set(true)
        else taken(_ == fault).foreach(refused => throw failure(refused))
      }
      result
    }
  }
  def left(name: String): Unit = {
    val mine = asked.get
    asked.remove()
    if (mine != null && mine.name == name && mine.effected.get)
      taken(fault => this.name(fault.operation).contains(name) && fault.effect == FaultEffect.Lost).foreach(lost => throw failure(lost))
  }
  def part(part: StagedPart): Unit = {
    def named(operation: StoreOperation): Boolean = (operation, part) match {
      case (StoreOperation.StagePassages(ordinal), StagedPart.Passages(ordinals)) => ordinals(ordinal)
      case (StoreOperation.StagePieces(ordinal), StagedPart.Pieces(ordinals)) => ordinals(ordinal)
      case _ => false
    }
    taken(fault => named(fault.operation)).foreach(refused => throw failure(refused))
  }
}

/** Chronicle's storage on MongoDB as a backend of the contract suites: [[MongoStorage]] over a store of its own, in a
  * database of its own for each case, started with the case's configuration as the other backends' stores are. It
  * has the parts of the archive that the storage has built ([[parts]]): a contract case that needs another is no case
  * of this backend, and a member of [[MongoContractStore]] for a part that is not built raises [[NotBuilt]].
  *
  * A case's bound, its lease and its waits on this leg are the suite's own: nothing was measured that says
  * otherwise. */
object MongoAdapter extends StoreAdapter with MongoActivitySeed with MongoHintSeed {
  /** Beside the start, the users and the epochs, which every store has: what the concerns state, each in the file of
    * its hooks: Content, Find and Context ([[MongoContentHooks]]), Jobs ([[MongoJobHooks]]), Publications
    * ([[MongoPublicationHooks]]), Search ([[MongoSearchHooks]]), Uploads and Raw ([[MongoFileHooks]]); Activity, the
    * hints and the collectors are no part. Accounts is on (the account plane and the owner's mutations, [[MongoAccountHooks]]),
    * and with them a cohort at its owner's unchanged target epoch, which the owner's mass retry makes. */
  override val parts: Set[StorePart] = MongoContentHooks.parts ++ MongoJobHooks.parts ++ MongoPublicationHooks.parts ++ MongoSearchHooks.parts ++ MongoFileHooks.parts + StorePart.Accounts +
    StorePart.BulkRetry + StorePart.OwnerRebuild + StorePart.OwnerProfileSwitch + StorePart.UnchangedEpochCohort + StorePart.SecondSpace
  /** A piece is to be found by a search when a published generation holds it, as on ClickHouse: a publication has no
    * last phase here, and the cases of that phase are no cases of this leg. */
  override val lastPhase: Boolean = false
  override val ownerOperationBound: Option[OwnerOperationBound] = Some(new OwnerOperationBound {
    private val unit = UnitBounds(22, 44)
    private val tags = 3
    private val runtime = ServerSuite.Limits.copy(unitDocuments = unit.documents, unitIndexEntries = unit.indexEntries)
    private val limited = Limits.production.copy(unit = unit, publications = PublicationLimits.production.copy(tags = tags))
    val sizes = OwnerOperationSizes(rebuild = 4, switch = 5, bulkRetry = 6, massRetry = 4, sessionRevocation = 11, groupMembers = 13, retryWindows = 10, retirement = 4)
    def store(initial: Config, deployed: Config)(run: BoundedOwnerStore => Unit): Unit = MongoFixture { fixture =>
      val seed = new MongoContractStore(initial, fixture)
      seed.lifecycle.start(seed.declaration(initial), _ => ())
      if (initial != deployed) {
        val next = new MongoContractStore(deployed, fixture)
        next.lifecycle.start(next.declaration(deployed), _ => ())
      }
      run(BoundedOwnerStore(seed, new MongoContractStore(deployed, fixture, limited, runtime), seed.annotationCheckpoints))
    }
  })
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = MongoFixture { fixture =>
    val storage=fixture.storage(config)
    storage.direct(_.prepare())
    run(storage,storage)
  }

  def store(config: Config)(run: ContractStore => Unit): Unit = MongoFixture { fixture =>
    val store = new MongoContractStore(config, fixture)
    store.lifecycle.start(store.declaration(config), _ => ())
    run(store)
  }
}

/** One started store for one case. What a case arranges or observes beside the ports is read and written through the
  * storage's own units and building blocks, in this file and in the hooks of each concern
  * ([[MongoContentHooks]], [[MongoJobHooks]], [[MongoPublicationHooks]], [[MongoSearchHooks]],
  * [[MongoActivityHooks]]; [[MongoUnbuiltHooks]] for what this storage does not have), and not in the suites. Here:
  * the ports, the store's clock, the users and their targets, the owners of the queue, and the faults. */
final class MongoContractStore(val config: Config, fixture: MongoFixture, limits: Limits, runtime: MongoLimits) extends ContractStore with MongoContentHooks with MongoJobHooks with MongoPublicationHooks
  with MongoSearchHooks with MongoActivityHooks with MongoAccountHooks with MongoUnbuiltHooks with MongoFileHooks {
  def this(config: Config, fixture: MongoFixture) = this(config, fixture, Limits.production, ServerSuite.Limits)

  /** The fault a case asks of its store is raised in every archive opened on it afterwards: one seam for all of them. */
  private val faults = new StoreFaults
  protected def fileGate: FileGate = faults.files
  /** A storage over a store of its own on the case's database, as a process of `executed`'s profiles has one. */
  protected def deployment(executed: IndexProfileCatalog): MongoStorage = new MongoStorage(fixture.db.store(runtime), config, executed, limits, faults)
  val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
  protected val storage: MongoStorage = deployment(catalog)
  protected lazy val besideRead: MongoStorage = deployment(catalog)
  val epochs: AccessEpochs = storage
  val lifecycle: ArchiveLifecycle = storage
  def declaration(declared: Config): ArchiveDeclaration = ArchiveDeclaration.of(declared, IndexProfileCatalog.current(declared))
  def authorization: RunAuthorization = storage
  private[mongodb] def annotationCheckpoints: IndexCheckpoints = storage
  def archive: SessionArchive & SessionReads = storage
  /** A storage over a store of its own on the same database, as a process started beside the first has one. */
  def opened(): SessionArchive = deployment(catalog)
  protected def startOtherSpace(declared: Config): ContractStore = {
    val process = new MongoContractStore(declared, fixture, limits, runtime)
    process.lifecycle.start(process.declaration(declared), _ => ())
    process
  }
  override def under(declared: Config): ContractStore = {
    if (IndexProfileCatalog.current(declared).preferred.embedding.id != catalog.preferred.embedding.id) super.under(declared)
    else {
      val process = new MongoContractStore(declared, fixture, limits, runtime)
      process.lifecycle.start(process.declaration(declared), _ => ())
      process
    }
  }
  def search: SearchIndex = storage
  def maintenance: StorageMaintenance = storage.maintenance
  /** The store's clock: the server's, as a unit reads it. */
  def now: Instant = storage.reading(_.now)
  def disable(user: String): Unit = storage.writing(Users.enable(_, user, false))
  def enable(user: String): Unit = storage.writing(Users.enable(_, user, true))
  /** The jobs with their sources ([[MongoJobHooks.queued]]) and the users as owners, each with its target, in one
    * state. No owner has made an indexing choice: every owner's indexing is the configuration's default. The store's
    * order of owners' ids is the server's order of text ([[Keys.textOrder]]). */
  def queue: QueueSnapshot = storage.reading { unit =>
    val targets = Targets.all(unit)
    val owners = Users.all(unit).flatMap(user => targets.get(user.id).map { target =>
      val indexing = storage.ownerIndexing(unit, user.id, None)
      user.id -> QueueSnapshot.Owner(user.id, user.enabled, target.profile, target.epoch, indexing.allowed, indexing.epoch)
    })
    QueueSnapshot(unit.now, queued(unit), owners.toMap, Keys.textOrder)
  }
  private def target(unit: WriteUnit, owner: String): OwnerTarget = Targets.get(unit, owner).getOrElse(throw new NoSuchElementException(s"no target of $owner"))
  def targetEpoch(owner: String, epoch: Long): Unit = storage.writing(unit => Targets.put(unit, owner, target(unit, owner).copy(epoch = epoch)))
  def retarget(owner: String, profile: String): Unit = storage.writing(unit => Targets.put(unit, owner, OwnerTarget(profile, target(unit, owner).epoch + 1)))
  /** The double raises the class ([[StoreFaults]]). A part of a publication is refused whole, never lost, and this
    * store has no last phase: a fault that asks for either is refused, as PostgreSQL's fixture refuses a fault that
    * no statement of an operation ends with. */
  def failing(fault: StoreFault): FaultNames = {
    fault.operation match { case StoreOperation.SearchEntries(_) => throw DomainError("test", "a publication on this store has no last phase"); case _ => () }
    Check(fault.effect == FaultEffect.Refused || !StoreOperation.staged(fault.operation), "test", s"this store fails no ${fault.operation} ${fault.effect}")
    faults.arm(fault)
    FaultNames(classOf[MongoStoreFault].getName, None)
  }
}
