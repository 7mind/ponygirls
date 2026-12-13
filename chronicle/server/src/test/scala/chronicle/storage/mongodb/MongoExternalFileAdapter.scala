package chronicle.storage.mongodb

import chronicle.*
import chronicle.api.*
import chronicle.storage.files.{FileLayout, ObservedImmutableBytes, RootBinding}
import com.mongodb.client.model.Filters
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import ponygirls.mongodb.{Query, Stored, WriteUnit}

object MongoExternalFileAdapter extends StoreAdapter with MongoActivitySeed with MongoHintSeed {
  override def parts: Set[StorePart] = MongoAdapter.parts
  override def lastPhase: Boolean = MongoAdapter.lastPhase
  def unstarted(config: Config)(run: (ArchiveLifecycle, AccessEpochs) => Unit): Unit = MongoAdapter.unstarted(config)(run)
  def store(config: Config)(run: ContractStore => Unit): Unit = using(config, Limits.production)(run)
  private[mongodb] def using[A](config: Config, limits: Limits)(run: MongoExternalContractStore => A): A = MongoFixture { fixture =>
    val root = RootBinding(FileLayout.Version, UUID.randomUUID(), UUID.randomUUID(), 0, 0)
    val bytes = ObservedImmutableBytes.memory()
    val faults = new ExternalFileFaults
    val initialized = new MongoExternalContractStore(config, fixture, Limits.production, root, bytes, faults)
    initialized.initialize()
    run(if (limits == Limits.production) initialized else new MongoExternalContractStore(config, fixture, limits, root, bytes, faults))
  }
}

private[mongodb] final class ExternalFileFaults extends UnitSeam {
  val shared = new StoreFaults
  private final case class Fault(name: String, afterCommit: Boolean)
  private val fault = new AtomicReference[Fault]
  private val entry = new AtomicReference[(String, () => Unit)]
  def before(name: String)(work: => Unit): Unit = require(entry.compareAndSet(null, name -> (() => work)))
  def arm(name: String, afterCommit: Boolean): Unit = require(fault.compareAndSet(null, Fault(name, afterCommit)))
  private def cut(name: String, after: Boolean): Unit = {
    val asked = fault.get()
    if (asked != null && asked.name == name && asked.afterCommit == after && fault.compareAndSet(asked, null)) {
      val kind = if (after) StorageFailureClass.OutcomeUnknown else StorageFailureClass.DeadlineExceeded
      throw StorageFailure(kind, None, new IllegalStateException("fixture cut a Mongo file unit"))
    }
  }
  override def uploadPartChecked(): Unit = shared.uploadPartChecked()
  def unit[A](name: String, work: WriteUnit => A): WriteUnit => A = {
    val asked = entry.get()
    if (asked != null && asked._1 == name && entry.compareAndSet(asked, null)) asked._2()
    shared.unit(name, w => {
      val result = work(w)
      if (w.wrote) cut(name, after = false)
      result
    })
  }
  def left(name: String): Unit = { shared.left(name); cut(name, after = true) }
  def part(part: StagedPart): Unit = shared.part(part)
}

private[mongodb] final class MongoExternalContractStore(val config: Config, val fixture: MongoFixture, limits: Limits,
    root: RootBinding, val bytes: ObservedImmutableBytes, val faults: ExternalFileFaults) extends ContractStore with MongoContentHooks
    with MongoJobHooks with MongoPublicationHooks with MongoSearchHooks with MongoActivityHooks with MongoAccountHooks with MongoUnbuiltHooks with MongoFileHooks {
  val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
  protected def deployment(executed: IndexProfileCatalog): MongoStorage = new MongoStorage(fixture.store(), config, executed, limits, faults,
    new MongoFilePlacement.External(root, bytes, limits))
  private def process(declared: Config): MongoStorage = deployment(IndexProfileCatalog.current(declared))
  protected val storage: MongoStorage = process(config)
  protected lazy val besideRead: MongoStorage = process(config)
  protected def fileGate: FileGate = faults.shared.files
  def initialize(): Unit = {
    lifecycle.start(declaration(config), _ => ())
    storage.direct(d => MongoExternalFileRows.collections.foreach(c => d.ensure(c.name, c.indexes)))
    storage.writing(w => MongoFilePlacement.bindingRows.in(w).insert(MongoFilePlacement.bindingRow(root)))
  }
  def reopen(): MongoExternalContractStore = reopen(limits)
  def reopen(bounds: Limits): MongoExternalContractStore = new MongoExternalContractStore(config, fixture, bounds, root, bytes, faults)
  def archive: SessionArchive & SessionReads = storage
  def opened(): SessionArchive = process(config)
  /** A process of another embedding space on the same database, root and bytes, as [[MongoContractStore]] starts one. */
  protected def startOtherSpace(declared: Config): ContractStore = {
    val next = new MongoExternalContractStore(declared, fixture, limits, root, bytes, faults)
    next.lifecycle.start(next.declaration(declared), _ => ())
    next
  }
  override def under(declared: Config): ContractStore = {
    if (IndexProfileCatalog.current(declared).preferred.embedding.id != catalog.preferred.embedding.id) super.under(declared)
    else {
      val next = new MongoExternalContractStore(declared, fixture, limits, root, bytes, faults)
      next.lifecycle.start(next.declaration(declared), _ => ())
      next
    }
  }
  val epochs: AccessEpochs = storage
  val lifecycle: ArchiveLifecycle = storage
  def authorization: RunAuthorization = storage
  def declaration(declared: Config): ArchiveDeclaration = ArchiveDeclaration.of(declared, IndexProfileCatalog.current(declared))
  def search: SearchIndex = storage
  def maintenance: StorageMaintenance = storage.maintenance
  def now: Instant = storage.reading(_.now)
  def disable(user: String): Unit = storage.writing(Users.enable(_, user, false))
  def enable(user: String): Unit = storage.writing(Users.enable(_, user, true))
  def queue: QueueSnapshot = storage.reading { w =>
    val targets = Targets.all(w)
    val owners = Users.all(w).flatMap(user => targets.get(user.id).map { target =>
      val indexing = storage.ownerIndexing(w, user.id, None)
      user.id -> QueueSnapshot.Owner(user.id, user.enabled, target.profile, target.epoch, indexing.allowed, indexing.epoch)
    })
    QueueSnapshot(w.now, queued(w), owners.toMap, Keys.textOrder)
  }
  private def target(w: WriteUnit, owner: String): OwnerTarget = Targets.get(w, owner).getOrElse(throw new NoSuchElementException(s"no target of $owner"))
  def targetEpoch(owner: String, epoch: Long): Unit = storage.writing(w => Targets.put(w, owner, target(w, owner).copy(epoch = epoch)))
  def retarget(owner: String, profile: String): Unit = storage.writing(w => Targets.put(w, owner, OwnerTarget(profile, target(w, owner).epoch + 1)))
  def failing(fault: StoreFault): FaultNames = {
    faults.shared.arm(fault)
    FaultNames(classOf[MongoStoreFault].getName, None)
  }
  override def raw(reader: String, id: UUID, revision: Int): RawResult = storage.raws(4096).raw(reader, id, Some(revision))
  override def headSnapshot(reader: String, id: UUID): IngestRequest = storage.reading { w =>
    val source = Sources.readable(w, reader, id).getOrElse(Reads.noSession)
    MongoPlacedContentHooks.snapshot(w, Content.revision(w, id, source.head).getOrElse(Reads.noView), storage.files)
  }
  override def leftBehind(source: UUID): Int = storage.reading { w =>
    val query = Query(Keys.under(Keys.id(source)))
    def epoch(base: Int): UUID = MongoFilePlacement.epochId(ContentEpoch(source, base))
    val named = Revisions.collection.in(w).all(query.projected(ContentRows.only("base")))
      .map(row => epoch(Stored(Revisions.collection.name, row).int("base")))
    val transcript = Vector(Heads.collection, Pieces.collection).flatMap { collection =>
      collection.in(w).all(query.projected(ContentRows.keyAlone)).map(row =>
        epoch(Stored(collection.name, row).id.split(Keys.Separator)(1).toInt))
    }
    val physical = MongoExtentRows.Tails.in(w).all(Query(Filters.eq("source", source.toString))).map(MongoExtentRows.tail(root, _))
      .filter(t => t.state == MongoExtentRows.TailState.Published && t.clean < t.end).map(_.epoch)
    (named ++ transcript ++ physical).distinct.size
  }
}
