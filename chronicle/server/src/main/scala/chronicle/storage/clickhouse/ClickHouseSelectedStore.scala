package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.IORuntime
import cats.syntax.all.*
import chronicle.*
import chronicle.NativeStoreSettings.Placement
import chronicle.plugins.StoreLaunch
import chronicle.storage.files.DiskImmutableBytes
import chronicle.storage.transfer.Refusal
import java.time.Clock
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, ClickHouseWait, EngineConfig, ReadView}
import ponygirls.retrieval.AdoptedManifest
import ponygirls.retrieval.clickhouse.ClickHouseManifestLedger
import ponygirls.runtime.StartFailure.stage

/** Ports derived from a single admitted archive. In particular no graph binding opens a client or a file root. */
private[chronicle] final class ClickHouseSelectedStore private (private[clickhouse] val native: ClickHouseStorage,
    config: Config, catalog: IndexProfileCatalog) {
  val archive: SessionArchive = new ClickHouseSelectedArchive(native)
  def reads: SessionReads = native
  val lifecycle: ArchiveLifecycle = new ArchiveLifecycle {
    export native.{activeImperativeAccounts, imperativeAccountsSealedByAnotherKey, reseedClaimOrder}
    def start(declaration: ArchiveDeclaration, report: String => Unit): Unit =
      throw DomainError("unavailable", "a selected ClickHouse archive must be started by its launcher")
  }
  def epochs: AccessEpochs = native
  def raw(policy: RawStream.Policy): RawStore = native.rawStore(policy.epochWindowBytes)
  def uploads(policy: UploadPolicy): UploadStore = native.uploadStore(policy)
  def auth(jobs: JobBudget, clock: Clock): Auth = Auth.over(native.accounts, native.mutations, config, jobs, clock)
  def authorization(auth: Auth): RunAuthorization = native.authorization(auth)
  def collectors: CollectorProgressStore = new ClickHouseCollectorProgress(native)
  def maintenance: StorageMaintenance = native.maintenance
  def activity(clock: Clock): ClickHouseSelectedStore.Activity = {
    val index = new ClickHouseActivity(native, catalog, ActivityClaimOrderView.of(config), clock)
    new ClickHouseSelectedStore.Activity(index, new CorpusExpressionHintIndex(new ClickHouseExpressionHints(native, index, clock)))
  }
  def search(settings: SearchDoor.SharedIndex, clock: Clock): SearchIndex =
    native.manifestSearch(catalog.preferred, settings.within, clock, _ => ())
  def archiveIndex(settings: SearchDoor.SharedIndex, clock: Clock): ArchiveIndex = {
    val units = ClickHouseSelectedStore.requiredSearchUnits(native)
    val joined = new ManifestArchiveClickHouseJoined(native, units, catalog.preferred, settings, clock)
    new ManifestArchiveDoor(joined, new ManifestArchiveClickHouseLookup(native, () => System.nanoTime()).apply)
  }
}

private[chronicle] object ClickHouseSelectedStore {
  final class Activity(val index: ActivityIndex, val hints: ExpressionHintIndex)
  private val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)

  private def requiredSearchUnits(native: ClickHouseStorage): ClickHouseSearchUnits =
    native.searchUnits.getOrElse(throw DomainError("internal", "joined ClickHouse storage was not bound"))

  def launch(file: ConfigFile, selected: NativeStoreSettings.ClickHouse): StoreLaunch = {
    val config = EngineConfig.production(selected.endpoint)
    val waitFor = IO.defer {
      file.embedding match {
        case _: EmbeddingBlock.Reported => IO.raiseError(DomainError("config", "reported identity is not supported on this ClickHouse entrance"))
        case _: EmbeddingBlock.Declared => stage("database-wait", IO.interruptibleMany {
          ClickHouseWait.await(selected.endpoint, selected.startWait, line => System.err.println(s"chronicle $line"))
        })
      }
    }
    val probe = Resource.eval(waitFor) *> ClickHouseEngine.resource(config).map { engine =>
      engine.laidOut.flatMap { tables =>
        if (!tables.control || !tables.incarnation)
          IO.raiseError(DomainError("migration-required", "ClickHouse physical tables must be prepared before this entrance"))
        else engine.read(view => (observe(view), ClickHouseStrictSearchCommands.occurrence(view))).map { (saved, probed) =>
          // This entrance supports precisely the empty occurrence and never appends an adoption itself.
          Check(saved.isEmpty, "config", "adopted ClickHouse archives are not supported on this entrance")
          new StoreLaunch.Observation(saved, resolution => {
            Check(resolution.saved == saved, "config", "ClickHouse start did not resolve its observed ledger")
            val confirm = (view: ReadView) => Check(observe(view) == saved, "conflict", "the ClickHouse manifest ledger changed after the probe")
            new StoreLaunch.Open((deployment, _) => serve(config, selected.placement, deployment, confirm),
              (deployment, operation, report) => strict(config, selected.placement, deployment, saved, probed, confirm, operation, report))
          })
        }
      }
    }
    // The arguments are judged here, before readiness, identity or any contact with the store.
    new StoreLaunch(probe, command => IO { ClickHouseStrictSearchCommands.parse(command); () })
  }

  /** Transfer state is a point read. The ledger reads the whole encoded Chronicle namespace prefix, including its
    * granules, even though its current-occurrence answer holds at most one row. */
  private def observe(view: ReadView): Option[AdoptedManifest] = {
    import ClickHouseTransferRows.*
    view.get(State, Archive).foreach { row =>
      check(row.columns.s1 == Serving, Refusal.NotReady)
      throw DomainError("config", "imported ClickHouse archives are not supported on this entrance")
    }
    ledger.current(view)
  }

  private def open(engine: ClickHouseEngine, limits: StorageLimits, config: Config, catalog: IndexProfileCatalog,
      files: Option[ClickHouseFilePlacement.Selection]): IO[ClickHouseStorage] = IO {
    ClickHouseStorage.withHeadWrites(engine, config, catalog, IORuntime.global, limits, UnitSeam.none, files, () => ())
  }

  private def placement(selected: Placement): Resource[IO, Option[ClickHouseFilePlacement.Selection]] = selected match {
    case Placement.InStore => Resource.pure(None)
    case Placement.OnDisk(path) => Resource.fromAutoCloseable(IO(ClickHouseFilePlacement.disk(path))).map(Some(_))
  }

  private def serve(engineConfig: EngineConfig, selected: Placement, config: Config, confirm: ReadView => Unit): StoreLaunch.Serving[ClickHouseSelectedStore] =
    new StoreLaunch.Serving(for {
      engine <- ClickHouseEngine.resource(engineConfig)
      files <- placement(selected)
      catalog <- Resource.eval(IO(IndexProfileCatalog.current(config)))
      native <- Resource.eval(open(engine, StorageLimits.of(engineConfig), config, catalog, files))
      started <- Resource.eval(IO.blocking {
        val lines = List.newBuilder[String]
        native.startConfirmed(ArchiveDeclaration.of(config, catalog), line => { lines += line; () })(confirm)
        files.foreach(_.activate(native))
        finish(new ClickHouseSelectedStore(native, config, catalog), lines.result(), engine)
      })
    } yield started)

  private def finish(store: ClickHouseSelectedStore, lines: List[String], engine: ClickHouseEngine): StoreLaunch.Started[ClickHouseSelectedStore] =
    new StoreLaunch.Started(store, lines, engine.faulted *> IO.raiseError(ClickHouseFailure(ClickHouseFailure.Kind.Fault)))

  /** `search-verify` runs on either placement. The two held commands act on a held deployment: on a file-placed archive they
    * are refused by type before any ordinary work (the serial Files unit owns them), never run natively. */
  private def strict(engineConfig: EngineConfig, selected: Placement, config: Config, saved: Option[AdoptedManifest],
      probed: ClickHouseStrictSearchCommands.Occurrence, confirm: ReadView => Unit, operation: StoreLaunch.Command,
      print: String => Unit): Resource[IO, IO[Boolean]] = {
    val verb = ClickHouseStrictSearchCommands.parse(operation)
    val filed = selected.isInstanceOf[Placement.OnDisk] && !verb.isInstanceOf[ClickHouseStrictSearchCommands.Verb.Verify]
    if (filed) Resource.eval(IO.raiseError[IO[Boolean]](DomainError("file-placement", "this command requires native ClickHouse placement")))
    else reopen(engineConfig, selected, config, saved, probed, confirm, verb, print)
  }

  private def reopen(engineConfig: EngineConfig, selected: Placement, config: Config, saved: Option[AdoptedManifest],
      probed: ClickHouseStrictSearchCommands.Occurrence, confirm: ReadView => Unit, verb: ClickHouseStrictSearchCommands.Verb,
      print: String => Unit): Resource[IO, IO[Boolean]] = for {
    engine <- ClickHouseEngine.resource(engineConfig)
    root <- Resource.eval(engine.read { view =>
      confirm(view)
      ClickHouseFileRows.archiveRoot(view)
    })
    _ <- (selected, root) match {
      case (Placement.InStore, None) => Resource.unit[IO]
      case (Placement.OnDisk(path), Some(held)) if held.ready =>
        Resource.fromAutoCloseable(IO.blocking(DiskImmutableBytes.open(path, held.binding))).void
      case _ => Resource.eval(IO(ClickHouseFileRows.bindingFailure()))
    }
    catalog <- Resource.eval(IO(IndexProfileCatalog.current(config)))
    native <- Resource.eval(open(engine, StorageLimits.of(engineConfig), config, catalog, None))
    // The logical walk may never touch a vector table on an empty archive. Check its definition without DDL.
    _ <- Resource.eval(engine.verifyCollectionTables(requiredSearchUnits(native).tables))
  } yield verb match {
    case ClickHouseStrictSearchCommands.Verb.Verify(pieces) =>
      val verify = new SearchVerify(new ClickHouseSearchVerify(native, catalog), IO.sleep(SearchVerify.SecondLookPause))
      SearchVerify.reporting(print)(verify.run(pieces, _))
    case held => ClickHouseStrictSearchCommands.run(held, native, catalog, saved, probed, confirm, print)
  }
}
