package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{AccountUnits, Check, Config, Credentials, Identity, IndexProfileCatalog, RawStore, RunAuthority, RunAuthorization, StorageFailure, StorageFailureClass, UploadPolicy, UploadStore}
import java.time.Clock
import java.util.concurrent.{ExecutionException, FutureTask, TimeUnit, TimeoutException}
import logstage.IzLogger
import ponygirls.auth.IndexingService
import ponygirls.auth.mongodb.MongoAccounts
import ponygirls.mongodb.{Direct, MongoStore, ReadUnit, WriteUnit}
import scala.concurrent.duration.{Deadline, FiniteDuration}
import scala.util.control.NonFatal

/** A member of a port that Chronicle's MongoDB storage has not implemented. */
final class NotBuilt(what: String, unit: Option[String]) extends UnsupportedOperationException(
  unit.fold(s"$what is not built on MongoDB")(of => s"$what is not built on MongoDB yet (unit $of)"))

/** Chronicle's storage in one database of a MongoDB replica set, on one store of units of work
  * (`shared/mongodb-runtime`), over the collections that its concerns declare ([[Catalogue]]) and the shared
  * account adapter's collections. Each archive concern is a trait in a
  * file of its own, mixed in here: the start and the epochs ([[LifecyclePorts]]), content ([[ContentPorts]]), Find and
  * the context of a message ([[FindPorts]]), jobs ([[JobPorts]]), publications ([[PublicationPorts]]), the search
  * index and the expression hints ([[SearchPorts]]), Activity and the collectors ([[ActivityPorts]]), and what this
  * storage does not have ([[UnbuiltPorts]]). Account units and owner mutations are [[MongoAccountUnits]] and
  * [[MongoOwnerMutations]], and run authorization judges
  * the credential and reads the security epoch in one snapshot. [[MongoUploads]] and [[MongoRawStore]] serve the
  * file ports. [[LifecyclePorts]] installs a second embedding space and [[CheckpointPorts]] reads a continued
  * annotation decision. What answers [[NotBuilt]]: the members of [[UnbuiltPorts]]. No configuration selects this storage.
  *
  * '''One state.''' Every operation of a port is made of units of `store`. A unit that only reads reads one state,
  * whatever commits meanwhile, and waits for no unit that writes, of this process or another. A unit that may write
  * takes effect whole, when its work has returned, or not at all.
  *
  * '''Order.''' One store for a process and a database: in the process, units that may write run one at a time, in
  * the order they arrive. Between processes nothing waits: of two units that are open at once the one that ends first
  * commits, and the other fails with the store's `conflict-with-writer` where it ends and leaves nothing; made again,
  * it reads the new state. A unit that wrote nothing cannot fail so.
  *
  * '''Bounds.''' A unit lasts at most the store's bound of a unit (45 s in production) or fails `unit-too-long`, here
  * a storage failure of the class `DeadlineExceeded`. A unit writes at most the documents and the index entries of
  * [[UnitBounds]] and some tens of MiB, and no document holds more than `MongoStore.DocumentBytes`: a concern counts
  * what its unit is about to write and refuses beyond a bound itself, `UnitTooLarge`, before the unit's first write
  * ([[UnitBounds.admit]]), or writes several units. What one operation writes is bounded by the configuration and is
  * written inside the operation's units: nothing of the archive is written outside a unit ([[direct]] is for the
  * layout alone).
  *
  * '''Failures of the store''' are classified where a unit or a call outside units ends ([[Failures]]): what a port
  * raises is a failure of Chronicle's vocabulary or what the unit's work threw.
  *
  * The ports are synchronous, as PostgreSQL's are: an operation runs its units to their end and blocks the calling
  * thread meanwhile, which is a blocking thread of its caller.
  *
  * @param store the store of the process on the storage's database; the storage does not close it
  * @param config the limits of a request and the default of an owner's indexing
  * @param catalog the profiles this deployment executes
  * @param limits the bounds that the storage's units keep; [[Limits.production]] in a process that serves. What a unit
  *   may write by them is no more than a unit of `store` may write by its own limits: other limits are refused here,
  *   `IllegalArgumentException` ([[Limits]])
  * @param seam a case's place around the units it exercises ([[UnitSeam]]); [[UnitSeam.none]] in a process that serves */
final class MongoStorage private[mongodb] (store: MongoStore, config: Config, catalog: IndexProfileCatalog, private[mongodb] val limits: Limits, seam: UnitSeam,
    override private[mongodb] val files: MongoFilePlacement, searchHooks: Option[MongoSearchUnits.Hooks],
    preparationHooks: MongoPiecesPreparation.Hooks = MongoPiecesPreparation.Hooks(), switchHooks: MongoPiecesSwitch.Hooks = MongoPiecesSwitch.Hooks(),
    upkeepLogger: => IzLogger = IzLogger(), upkeepClock: => Clock = Clock.systemUTC()) extends StorageUnits
  with LifecyclePorts(seam) with ContentPorts with FindPorts with JobPorts with PublicationPorts with SearchPorts with ActivityPorts with UnbuiltPorts with RunAuthorization {
  private[mongodb] def this(store: MongoStore, config: Config, catalog: IndexProfileCatalog, limits: Limits, seam: UnitSeam, files: MongoFilePlacement) =
    this(store, config, catalog, limits, seam, files, None)

  def this(store: MongoStore, config: Config, catalog: IndexProfileCatalog, limits: Limits, seam: UnitSeam) =
    this(store, config, catalog, limits, seam, MongoFilePlacement.Native)

  require(limits.unit.documents <= store.limits.unitDocuments, s"a unit of this storage may write ${limits.unit.documents} documents, and a unit of its store ${store.limits.unitDocuments}")
  require(limits.unit.indexEntries <= store.limits.unitIndexEntries,
    s"a unit of this storage may write ${limits.unit.indexEntries} index entries, and a unit of its store ${store.limits.unitIndexEntries}")
  // Manifest writes debit the native unit directly, so a separate smaller Chronicle bound is not enforceable.
  if (searchHooks.nonEmpty) require(limits.unit == UnitBounds(store.limits.unitDocuments, store.limits.unitIndexEntries),
    "joined search requires matching Chronicle and MongoDB runtime unit bounds")
  private def classified[A](work: => A): A = try work catch { case NonFatal(error) => throw Failures.ofStore(error) }
  private[mongodb] def reading[A](work: ReadUnit => A): A = classified(store.read(work))
  @volatile private var provedServingLayout = false

  /** A reservation requires a pristine runtime head and commits through that head. Once a guarded, majority-acknowledged
    * unit of this handle has seen or installed the serving layout, that database can never become a reservable target.
    * Keep the proof on this handle only; replacing or restoring a database under a running process is outside the fence. */
  private def admitted[A](work: => WriteUnit => A): A = classified {
    val body = work
    if (provedServingLayout) store.write(body)
    else {
      val (answer, serving) = store.write { unit =>
        MongoTransferJournal.guard(unit)
        val answer = body(unit)
        (answer, Layout.held(unit).contains(Layout.Number.toString))
      }
      if (serving) provedServingLayout = true
      answer
    }
  }
  private[mongodb] def writing[A](work: WriteUnit => A): A = admitted(work)
  private[mongodb] def unit[A](name: String)(work: WriteUnit => A): A = {
    val answer = admitted(seam.unit(name, work))
    seam.left(name)
    answer
  }
  private[mongodb] def within[A](deadline: Deadline, name: String)(work: WriteUnit => A): A = {
    def cut(failureClass: StorageFailureClass, text: String): StorageFailure = StorageFailure(failureClass, Some(MongoStorage.DeadlineState), new TimeoutException(text))
    if (deadline.isOverdue()) throw cut(StorageFailureClass.Unavailable, "the deadline of a try had passed before the try began")
    val guarded = seam.unit(name, work)
    val task = new FutureTask[A](() => admitted(guarded))
    val thread = new Thread(task, MongoStorage.TryThread)
    thread.setDaemon(true)
    thread.start()
    val answer = try task.get(deadline.timeLeft.toNanos, TimeUnit.NANOSECONDS) catch {
      case failed: ExecutionException => throw failed.getCause
      case _: TimeoutException => throw cut(StorageFailureClass.OutcomeUnknown, "a try was cut at its deadline")
      case _: InterruptedException =>
        Thread.currentThread().interrupt()
        throw cut(StorageFailureClass.OutcomeUnknown, "the caller of a try was interrupted while the try ran")
    }
    seam.left(name)
    answer
  }
  private[mongodb] def direct[A](work: Direct => A): A = classified(work(store.direct))
  private[mongodb] def refusing(part: StagedPart): Unit = seam.part(part)
  protected def deployment: Config = config
  protected def executable: IndexProfileCatalog = catalog
  private[mongodb] def prepareAccounts(): Unit = classified(MongoAccounts.prepareCollections(store))
  private[mongodb] val accountClock: Clock = Clock.systemUTC()
  private[mongodb] val accountUnits = new MongoAccountUnits(this, accountClock, () => catalog.preferred.profile)
  def accounts: AccountUnits = accountUnits
  private[mongodb] val purgedSources = new PurgedSources(this)
  private val ownerReindex = new MongoOwnerReindex(this, catalog)
  def reindex: chronicle.OwnerReindex = ownerReindex
  val mutations: chronicle.OwnerMutations = new MongoOwnerMutations(this, accountUnits, new OwnerRetry(this, catalog), purgedSources, ownerReindex)
  private lazy val credentials = new Credentials(accountUnits, config, accountClock)

  private val preferences = MongoAccounts.preferenceDocuments(IndexingService.Chronicle, config.indexingPolicy)
  private[mongodb] lazy val searchUnits: Option[MongoSearchUnits] = searchHooks.map(hooks =>
    new MongoSearchUnits(this, accountUnits, chronicle.SearchUnits.profile(catalog.preferred), preferences, hooks))
  // Keep the same sweep frontier and collection lane for every pass on this owning store, the scheduled turn and the
  // control's one-shot alike. Building the IO starts no work.
  private[mongodb] lazy val upkeep: Option[MongoPiecesUpkeep] = searchUnits.map(_ => new MongoPiecesUpkeep(this))
  override protected lazy val indexUpkeep: IO[Unit] = upkeep.fold(IO.unit)(_.run(upkeepLogger, upkeepClock))
  override private[mongodb] def namingSearchUnits: Option[MongoSearchUnits] = searchUnits
  override private[mongodb] def searchAdmission: Option[MongoSearchAdmission] = searchUnits.map(_.admission)
  private lazy val piecesIndex = new ponygirls.retrieval.mongodb.MongoRetrieval(chronicle.SessionProjection.piecesNamespace,
    Some(chronicle.SearchUnits.profile(catalog.preferred)), chronicle.SearchPolicy.candidatesPerLeg, Some(preferences),
    ponygirls.retrieval.mongodb.RetrievalLimits.production, ponygirls.retrieval.RetrievalLayout.Manifest)
  override private[mongodb] lazy val joinedPublication: Option[(MongoPiecesPreparation, MongoPiecesSwitch)] = searchUnits.map { search =>
    val preparation = new MongoPiecesPreparation(this, catalog, search, piecesIndex, preparationHooks)
    preparation -> new MongoPiecesSwitch(this, search, switchHooks)
  }
  private[mongodb] def manifestSearch(within: FiniteDuration, clock: Clock, fetched: String => Unit = _ => (),
      beforeFence: () => Unit = () => ()): chronicle.SearchIndex = {
    val preparation = joinedPublication.map(_._1).getOrElse(throw new NotBuilt("ManifestSearch", None))
    new MongoManifestSearch(this, preparation, catalog.preferred, within, clock, () => { searchHooks.foreach(_.beforeFence()); beforeFence() }, fetched)
  }
  private[mongodb] lazy val embeddingStanding: MongoEmbeddingStanding = {
    val timing = chronicle.ModelsTiming.production
    new MongoEmbeddingStanding(this, catalog.preferred, preferences, timing.probeDeadline, timing.readDeadline, MongoStandingRows.production, _ => ())
  }
  private[mongodb] def ownerIndexing(unit: ReadUnit, owner: String, within: Option[FiniteDuration]): Indexing =
    IndexingDocuments.read(unit, preferences, owner, within)
  def capture(identity: Identity): IO[RunAuthority] = IO.blocking {
    identity.requireBrowser()
    identity.requireScope(chronicle.api.Scope.Read)
    reading { view =>
      accountUnits.joinReading(view) { joined =>
        val current = credentials.current(joined, identity)
        RunAuthority(current, Epochs.security(view))
      }
    }
  }
  def verify(authority: RunAuthority): IO[Identity] = capture(authority.identity).map { current =>
    Check(current.revision == authority.revision, "authorization-changed", "access changed; run data is no longer available")
    current.identity
  }
  private[mongodb] def uploadTarget(unit: ReadUnit, owner: String): chronicle.OwnerTarget = {
    val target = Targets.get(unit, owner).getOrElse(throw chronicle.DomainError("internal", "missing owner target profile"))
    if (Registry.get(unit, target.profile).isEmpty || (!catalog.knownProfiles(target.profile) && ownerIndexing(unit, owner, None).allowed))
      throw chronicle.DomainError("unavailable", "owner target profile is not available")
    target
  }
  private[mongodb] def uploadPartChecked(): Unit = seam.uploadPartChecked()
  def uploads(config: Config, policy: UploadPolicy): UploadStore = new MongoUploads(this, config, policy)
  def raws(windowBytes: Int): RawStore = new MongoRawStore(this, files, config.maxRawReadBytes, windowBytes)
  def knownProfiles: Set[String] = catalog.knownProfiles
}
object MongoStorage {
  /** Dark assembly on an already prepared runtime and retrieval layout. Opens no units and installs nothing.
    * Only the owning process may attach this store's maintenance to a scheduler. */
  private[mongodb] def withSearchUnits(store: MongoStore, config: Config, catalog: IndexProfileCatalog, limits: Limits, seam: UnitSeam,
      hooks: MongoSearchUnits.Hooks, files: MongoFilePlacement, preparation: MongoPiecesPreparation.Hooks = MongoPiecesPreparation.Hooks(),
      switching: MongoPiecesSwitch.Hooks = MongoPiecesSwitch.Hooks(), upkeepLogger: => IzLogger = IzLogger(),
      upkeepClock: => Clock = Clock.systemUTC()): MongoStorage =
    new MongoStorage(store, config, catalog, limits, seam, files, Some(hooks), preparation, switching, upkeepLogger, upkeepClock)

  /** The state of a storage failure that the deadline of a try raised ([[StorageUnits.within]]). */
  val DeadlineState = "deadline"
  /** The name of the thread that the unit of a try with a deadline runs on. */
  private val TryThread = "chronicle-mongodb-try"
}
