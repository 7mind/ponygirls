package chronicle.storage.clickhouse

import cats.effect.unsafe.implicits.global
import chronicle.*
import java.time.Instant
import scala.concurrent.duration.FiniteDuration

/** Chronicle's storage on ClickHouse as the contract suites' third backend: [[ClickHouseStorage]] over an engine of
  * its own, in a database of its own for each case, started with the case's configuration as the other backends'
  * stores are. It has the parts of the archive that the storage has built ([[parts]]): a contract case that needs
  * another is no case of this backend, and a member of [[ClickHouseStore]] for a part that is not built raises
  * [[NotBuilt]]. */
object ClickHouseAdapter extends StoreAdapter with ClickHouseActivitySeed with ClickHouseHintSeed {
  /** Beside the start, the users and the epochs, which every store has (slice A0): sources and their revisions, with
    * the reads of a session's description and messages and the status page (slice A1); jobs, with their claims in
    * both orders, the operations of a claim, the failure records and holds, the annotation ledger and the accepted
    * work of a run (slice A2); publications, the generations a read selects, retirement and the maintenance over
    * them (slice A3); Find within a session and the context of a message (slice A4a); the search index with
    * what it keeps of a published generation (slice A4b-1); accounts, sharing, owner rebuild, same-space profile
    * switch, bulk retry and the unchanged-epoch cohort of mass retry (A5).
    * Not yet: the archive index (A4b-2), the removal of the embedding parts of ended runs (StorePart.PartRetirement) and what a
    * store does where a second embedding space of an annotation identity is registered (StorePart.SecondSpace,
    * slice A3-4: this storage refuses the read of a window's decision there). And in no slice: the stored form of
    * a space's vectors (StorePart.StoredForm): this storage keeps a vector for each piece, and the specification of
    * the forms builds nothing here (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R24). */
  override val parts: Set[StorePart] = Set(StorePart.Content, StorePart.Jobs, StorePart.Publications, StorePart.Find, StorePart.Context, StorePart.Search, StorePart.Accounts, StorePart.BulkRetry, StorePart.Raw, StorePart.Uploads, StorePart.OwnerRebuild, StorePart.OwnerProfileSwitch, StorePart.UnchangedEpochCohort, StorePart.SecondSpace, StorePart.PartRetirement)
  /** A piece is found by a search when a published generation holds it: a publication has no last phase here. */
  override val lastPhase: Boolean = false
  def unstarted(config: Config)(run: (ArchiveLifecycle,AccessEpochs) => Unit): Unit = ClickHouseFixture { fixture =>
    val storage=fixture.storage(fixture.recorded()._1,config)
    run(storage,storage)
  }

  def store(config: Config)(run: ContractStore => Unit): Unit = withStore(config)(run)

  private[clickhouse] def withStore(config: Config)(run: ClickHouseStore => Unit): Unit = ClickHouseFixture { fixture =>
    run(started(open(fixture, config, new StoreFaults, identity)))
  }

  private[clickhouse] def withFilesystem(config: Config)(run: ClickHouseStore => Unit): Unit =
    ClickHouseFilesystemAdapter.withDisk { (fixture, root) =>
      scala.util.Using.resource(ClickHouseFilesystemAdapter.diskSelection(root)) { selection =>
        val storage = ClickHouseFilesystemAdapter.open(fixture.engine(), fixture.limits, config, selection, UnitSeam.none)
        run(new ClickHouseStore(config, storage, () =>
          ClickHouseFilesystemAdapter.unopened(fixture.engine(), fixture.limits, config, selection, UnitSeam.none)))
      }
    }

  private[clickhouse] def withFilesystemUploads(config: Config)(run: ClickHouseStore => Unit): Unit =
    ClickHouseFilesystemAdapter.withDisk { (fixture, root) =>
      scala.util.Using.resource(ClickHouseFilesystemAdapter.diskSelection(root)) { selection =>
        val faults = new StoreFaults
        def open(declared: Config): ClickHouseStore = {
          def storage(catalog: IndexProfileCatalog): (ClickHouseStorage, ponygirls.clickhouse.ClickHouseEngine) = {
            val engine = fixture.engine()
            new ClickHouseStorage(engine, declared, catalog, global, fixture.limits, faults, Some(selection)) -> engine
          }
          val catalog = IndexProfileCatalog.current(declared)
          val (primary, engine) = storage(catalog)
          started(new ClickHouseStore(declared, primary, () => storage(catalog)._1, faults, executed => storage(executed)._1,
            Some(ClickHouseAccountHooks.waiting(engine)), Some(open)))
        }
        val initial = open(config)
        selection.activate(initial.storage)
        run(initial)
      }
    }

  private def started(store: ClickHouseStore): ClickHouseStore = {
    store.lifecycle.start(store.declaration(store.config), _ => ())
    store
  }

  private def open(fixture: ClickHouseFixture, config: Config, faults: StoreFaults,
      settings: ponygirls.clickhouse.EngineConfig => ponygirls.clickhouse.EngineConfig): ClickHouseStore = {
    def storage(catalog: IndexProfileCatalog): (ClickHouseStorage, ponygirls.clickhouse.ClickHouseEngine) = {
      val (engine, limits) = fixture.configured(settings)
      new ClickHouseStorage(engine, config, catalog, global, limits, faults) -> engine
    }
    val catalog = IndexProfileCatalog.current(config)
    val (primary, engine) = storage(catalog)
    // All the deployments on this database share the same fault seam, even after a start with a new declaration.
    new ClickHouseStore(config, primary, () => storage(catalog)._1, faults, executed => storage(executed)._1,
      Some(ClickHouseAccountHooks.waiting(engine)), Some(declared => started(open(fixture, declared, faults, settings))))
  }

  private def boundedOwnerStore(rows: Int, initial: Config, deployed: Config)(run: BoundedOwnerStore => Unit): Unit = ClickHouseFixture { fixture =>
    val faults = new StoreFaults
    val seed = started(open(fixture, initial, faults, identity))
    if (initial != deployed) started(open(fixture, deployed, faults, identity))
    val limited = open(fixture, deployed, faults, settings => settings.copy(units = settings.units.copy(rows = rows)))
    run(BoundedOwnerStore(seed, limited, seed.storage))
  }

  private[clickhouse] val retirementUnitRows = 32

  override val ownerOperationBound: Option[OwnerOperationBound] = Some(new OwnerOperationBound {
    private val rows = 18
    private val receiptVersions = 3 // header, account fence, receipt
    private val jobVersions = 4 // three jobs projections, one queue row
    val sizes = OwnerOperationSizes(rebuild = 1, switch = (rows - receiptVersions - 1) / jobVersions,
      bulkRetry = (rows - receiptVersions) / jobVersions, massRetry = 1, sessionRevocation = 5,
      groupMembers = 2, retryWindows = 11, retirement = 0)
    def store(initial: Config, deployed: Config)(run: BoundedOwnerStore => Unit): Unit = boundedOwnerStore(rows, initial, deployed)(run)

    override val forRetirement: OwnerOperationBound = new OwnerOperationBound {
      private val rows = retirementUnitRows
      private val prepareVersions = 4 // header, guard, ticket, one member
      val sizes = OwnerOperationSizes(rebuild = 0, switch = 0, bulkRetry = 0, massRetry = 0, sessionRevocation = 0,
        groupMembers = 0, retryWindows = 0, retirement = rows - prepareVersions)
      def store(initial: Config, deployed: Config)(run: BoundedOwnerStore => Unit): Unit = boundedOwnerStore(rows, initial, deployed)(run)
    }
  })

  /** The bound of a case of a contract suite on this leg: 5 minutes (owner decision Q323: the bound of Chronicle's
    * contract suites is a value of the leg, munit's 30 s on the in-memory and the PostgreSQL leg as before, and on this
    * leg Q265's and Q297's value). munit fails a case that outlasts its bound and reports it when the case's body ends.
    *
    * The measurement (slice A1's runs of this leg's lane, chronicle/scripts/test-clickhouse.sh, each on a server it
    * owned): `SessionReadsContract`, "while revisions and sessions arrive every answer is of one state" (60 ingests
    * beside 200 reads), under munit's default of 30 s took 25.8 s here (the first lane run, load about 60), 8.0 s,
    * 22.5 s (load 64 to 88), 8.2 s, 7.4 s, 9.9 s and 8.4 s, where PostgreSQL takes 0.6 to 1.0 s and the in-memory store
    * 0.01 to 0.05 s. It passed in every run, and it can exceed that bound on a loaded host. Its parts as a temporary
    * case (load 90 to 124): the 60 ingests alone 14.8 s, the 200 reads alone 12.8 s, both at once 20.1 s. */
  val LegBound: FiniteDuration = FiniteDuration(5, java.util.concurrent.TimeUnit.MINUTES)
  /** The larger of the suite's own bound and [[LegBound]]: a suite that declares a longer one keeps it. */
  override def caseBound(own: scala.concurrent.duration.Duration): scala.concurrent.duration.Duration = own.max(LegBound)
  /** The lease of a contract case's claims on this leg (owner decision Q387: "The lease is a value of the leg: 300 s in
    * memory and on PostgreSQL as today; on the ClickHouse leg the case's own bound there (20 minutes)."): the bound
    * that the leg declares for the case, as [[caseBound]] gives it here, in seconds and rounded up to a whole one;
    * the case's own lease where the leg declares none. So a lease the case gives is not shorter than the bound
    * declared for it (`caseBound` gives none shorter than it is asked about), and no lease can end before the case's
    * bound does: claims that outlast a lease have outlasted the bound. Asked by `ClaimOrderLargeContract`, "T11 (25 Nov
    * restart), flag off". */
  override def caseLease(own: Int, declared: Option[FiniteDuration]): Int =
    declared.fold(own)(bound => Math.toIntExact(Math.ceilDiv(caseBound(bound).toNanos, java.util.concurrent.TimeUnit.SECONDS.toNanos(1))))
  /** The longest wait of a contract case for what its own run does, on this leg (decided by the integrator under the
    * owner's decision Q394, as the lease above is by his Q387): the bound that the leg declares for the case, as
    * [[caseBound]] gives it here; the case's own wait where the leg declares none. So such a wait is not shorter than
    * the bound declared for the case, and a wait that ends by its time has outlasted the bound (it began after the
    * case did): a run that is only slow is failed by the case's bound on this leg, and by no wait inside it. Asked by
    * `ClaimOrderLargeContract`, "T5 worker run". */
  override def caseWait(own: FiniteDuration, declared: Option[FiniteDuration]): FiniteDuration =
    declared.fold(own)(bound => FiniteDuration(caseBound(bound).toNanos, java.util.concurrent.TimeUnit.NANOSECONDS).toCoarsest)
}

/** One started store for one case. What a case arranges or observes beside the ports is read and written through the
  * storage's own units and building blocks, in its hook traits and not in the suites. */
final class ClickHouseStore(val config: Config, val storage: ClickHouseStorage, private[clickhouse] val another: () => ClickHouseStorage, private[clickhouse] val faults: StoreFaults = new StoreFaults,
  private[clickhouse] val deployment: IndexProfileCatalog => ClickHouseStorage = _ => throw new IllegalStateException("this store's fixture opens no other deployment"),
  private[clickhouse] val queuedWriters: Option[() => Int] = None,
  private[clickhouse] val redeploy: Option[Config => ClickHouseStore] = None) extends ContractStore
    with ClickHouseContentHooks with ClickHouseJobHooks with ClickHouseCheckpointHooks with ClickHousePublicationHooks
    with ClickHouseSearchHooks with ClickHouseActivityHooks with ClickHouseAccountHooks with ClickHouseFaultHooks with ClickHouseUnbuiltHooks with ClickHouseBulkRetryHooks
    with ClickHouseUploadHooks {
  override def headSnapshot(reader: String, id: java.util.UUID): chronicle.api.IngestRequest =
    if (storage.filesystemUploads) ClickHouseFilesystemAdapter.headSnapshot(storage, reader, id) else super.headSnapshot(reader, id)

  val catalog: IndexProfileCatalog = IndexProfileCatalog.current(config)
  val epochs: AccessEpochs = storage
  val lifecycle: ArchiveLifecycle = storage
  def declaration(declared: Config): ArchiveDeclaration = ArchiveDeclaration.of(declared, IndexProfileCatalog.current(declared))
  /** The store's clock: the server's, as a unit reads it with its head. */
  def now: Instant = Instant.ofEpochMilli(storage.reading(_.stamp))
  def disable(user: String): Unit = storage.writing(Users.enable(_, user, false))
  def enable(user: String): Unit = storage.writing(Users.enable(_, user, true))
  val collectors: CollectorProgressStore = new ClickHouseCollectorProgress(storage)
}
