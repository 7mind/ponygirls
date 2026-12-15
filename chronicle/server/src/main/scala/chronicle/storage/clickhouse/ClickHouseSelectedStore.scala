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
import scala.util.control.NonFatal
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseWait, EngineConfig, ReadView}
import ponygirls.retrieval.{AdoptedManifest, Adoption, EmbeddingManifest}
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

  /** The probe's one classification and the route it takes. `waited` waits for the database (a reported identity is refused
    * before any contact), then probes ONCE: the standing is read, classified and either routed (a new, a prepared or a
    * kept ordinary archive, a changed declaration, or a completed Store import) or refused typed
    * ([[ClickHouseSelectedFailures.probed]]); a refused standing is never retried on another route. The completed import
    * is continued from that same observation ([[ClickHouseSelectedImported.observe]]), not observed by another choice.
    * Serving, the strict commands and the stopped report are separate continuations of the same immutable observation:
    * none of them observes again, and none holds an engine or a file root across the others. */
  def launch(file: ConfigFile, selected: NativeStoreSettings.ClickHouse): StoreLaunch = {
    val engine = EngineConfig.production(selected.endpoint)
    val declared: IO[Config] = IO.defer {
      file.embedding match {
        case _: EmbeddingBlock.Reported => IO.raiseError(DomainError("config", "reported identity is not supported on this ClickHouse entrance"))
        case EmbeddingBlock.Declared(embedding) => stage("database-wait", IO.interruptibleMany {
          ClickHouseWait.await(selected.endpoint, selected.startWait, line => System.err.println(s"chronicle $line"))
        }).as(file.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding), None)))
      }
    }
    def observe(config: Config): IO[StoreLaunch.Observation] =
      ClickHouseDeclaredBootstrap.probe(engine, config, selected.placement).adaptError { case NonFatal(error) => ClickHouseSelectedFailures.started(error) }
        .flatMap { probed =>
          probed.standing match {
            case ClickHouseDeclaredBootstrap.Standing.Transfer(witness, ClickHouseDeclaredBootstrap.Mode.Complete) =>
              ClickHouseSelectedImported.observe(engine, IndexProfileCatalog.current(config), selected.placement, witness).map { found =>
                new StoreLaunch.Observation(Some(found.probe.adoption), resolution => imported(engine, found, resolution))
              }
            case standing if ClickHouseSelectedFailures.routed(standing) =>
              IO.pure(new StoreLaunch.Observation(probed.saved, resolution => opened(engine, selected.placement, probed, resolution)))
            case standing => IO.raiseError(ClickHouseSelectedFailures.probed(standing))
          }
        }
    // The arguments are judged here, before readiness, identity or any contact with the store.
    new StoreLaunch(Resource.eval(declared).map(observe), command =>
      if (command.name == ClickHouseCollectionControl.CommandName)
        ClickHouseCollectionReport.admit(Some(selected), command, Some(ClickHouseSelectedReport.unobserved)).void
      else IO { ClickHouseStrictSearchCommands.parse(command); () })
  }

  private def opened(engine: EngineConfig, placement: Placement, probed: ClickHouseDeclaredBootstrap.Probe, resolution: EmbeddingResolution): StoreLaunch.Open = {
    Check(resolution.saved == probed.saved, "conflict", "the ClickHouse start did not resolve its observed ledger")
    new StoreLaunch.Open((config, _) => serving(engine, placement, probed, resolution, config),
      (config, command, report) => strict(engine, placement, probed, resolution, config, command, report))
  }

  /** The declared start, on the probe's own observation; the store and the listener's fault signal are bound inside its
    * resource, which owns the engine and the root. A refusal the start raises is a change after the probe. */
  private def serving(engine: EngineConfig, placement: Placement, probed: ClickHouseDeclaredBootstrap.Probe, resolution: EmbeddingResolution,
      config: Config): StoreLaunch.Serving[ClickHouseSelectedStore] =
    new StoreLaunch.Serving(ClickHouseDeclaredBootstrap.start(engine, config, resolution, placement, probed)
      .adaptError { case NonFatal(error) => ClickHouseSelectedFailures.started(error) }
      .map(finished(config)))

  private def finished(config: Config)(ready: ClickHouseDeclaredBootstrap.Ready): StoreLaunch.Started[ClickHouseSelectedStore] =
    new StoreLaunch.Started(new ClickHouseSelectedStore(ready.native, config, ready.catalog), ready.lines, ready.faulted)

  /** The continuations of the observation of a completed Store import: the checked start (the namespaces that the import
    * left unbound are bound once, on its handle), the strict commands on the same start, and the stopped report. */
  private def imported(engine: EngineConfig, found: ClickHouseSelectedImported.Observed, resolution: EmbeddingResolution): StoreLaunch.Open = {
    Check(resolution.saved == Some(found.probe.adoption), "conflict", "the ClickHouse start did not resolve its observed ledger")
    new StoreLaunch.Open((config, _) => new StoreLaunch.Serving(ClickHouseSelectedImported.start(engine, config, resolution, found).map(finished(config))),
      (config, operation, print) =>
        if (operation.name == ClickHouseCollectionControl.CommandName)
          ClickHouseCollectionReport.command(config, operation, Some(ClickHouseSelectedReport.stopped(engine, found)), print)
        else Resource.eval(IO(ClickHouseStrictSearchCommands.parse(operation))).flatMap(verb =>
          ClickHouseSelectedImported.strict(engine, config, resolution, found, verb, print)))
  }

  /** Transfer state is a point read. The ledger reads the whole encoded Chronicle namespace prefix, including its
    * granules, even though its current-occurrence answer holds at most one row. */
  private def observed(view: ReadView): Option[AdoptedManifest] = {
    import ClickHouseTransferRows.*
    view.get(State, Archive).foreach { row =>
      check(row.columns.s1 == Serving, Refusal.NotReady)
      throw ClickHouseSelectedFailures.imported
    }
    ledger.current(view)
  }

  private def refuse[A](error: Throwable): Resource[IO, A] = Resource.eval(IO.raiseError[A](error))

  /** A strict command reopens the archive the probe observed and never starts, provisions, adopts or switches: a bare or
    * prepared database has not been started (`migration-required`, nothing is created), an archive whose adoption is not
    * the declared identity is refused as the declaration contradicting it, and `collect-store` goes to the stopped report. */
  private def strict(engine: EngineConfig, selected: Placement, probed: ClickHouseDeclaredBootstrap.Probe, resolution: EmbeddingResolution,
      config: Config, operation: StoreLaunch.Command, print: String => Unit): Resource[IO, IO[Boolean]] =
    if (operation.name == ClickHouseCollectionControl.CommandName)
      ClickHouseCollectionReport.command(config, operation, Some(ClickHouseSelectedReport.stopped(engine, selected, probed)), print)
    else Resource.eval(IO(ClickHouseStrictSearchCommands.parse(operation))).flatMap { verb =>
      probed.standing match {
        case ClickHouseDeclaredBootstrap.Standing.Archive(witness) => (probed.occurrence, resolution.decision) match {
          case (Some(occurrence), _: Adoption.Kept) => reopen(engine, selected, config, witness, occurrence, verb, print)
          case (Some(_), _) => refuse(ClickHouseSelectedFailures.declaration)
          case (None, _) => refuse(ClickHouseSelectedFailures.probed(probed.standing))
        }
        // A changed declaration is the start's to make: a strict command never switches, it is refused as the declaration contradicting the adoption.
        case _: ClickHouseDeclaredBootstrap.Standing.Changed => refuse(ClickHouseSelectedFailures.declaration)
        case _: ClickHouseDeclaredBootstrap.Standing.New | _: ClickHouseDeclaredBootstrap.Standing.Prepared =>
          refuse(DomainError("migration-required", "the ClickHouse archive has not been started; start it before a strict command"))
        case other => refuse(ClickHouseSelectedFailures.probed(other))
      }
    }

  /** A strict command on a kept ordinary archive. On a disk the archive's ready ordinary root is held for the whole command
    * and confirmed again when it has run: a fill and the held verification hold it exclusively (as the serving start and the
    * stopped report do), the ordinary verification shares it. The root row, the opened directory and the storage's
    * placement are that one binding; any other root, a root that is not ready and a transferred directory are refused
    * (`ClickHouseStrictSearchCommands.bindOn`), and nothing is adopted, repaired or written for it. */
  private def reopen(engineConfig: EngineConfig, selected: Placement, config: Config, witness: ClickHouseDeclaredBootstrap.Witness,
      probed: ClickHouseStrictSearchCommands.Occurrence, verb: ClickHouseStrictSearchCommands.Verb, print: String => Unit): Resource[IO, IO[Boolean]] = {
    val saved = witness.occurrence
    val confirm = (view: ReadView) => Check(observed(view) == saved, "conflict", "the ClickHouse manifest ledger changed after the probe")
    val shared = verb.isInstanceOf[ClickHouseStrictSearchCommands.Verb.Verify]
    for {
      engine <- ClickHouseEngine.resource(engineConfig)
      root <- Resource.eval(engine.read { view =>
        // The occurrence first: a ledger entry that was placed again is another occurrence, the one answer of a stale continuation.
        Check(ClickHouseStrictSearchCommands.occurrence(view) == probed, ClickHouseHeldReading.OccurrenceChanged, "the deployment moved after the launcher observed it")
        confirm(view)
        ClickHouseFileRows.archiveRoot(view)
      })
      _ <- Resource.eval(IO(Check(root == witness.root, "conflict", "the ClickHouse file root changed after the probe")))
      held <- (selected, root) match {
        case (Placement.InStore, None) => Resource.pure[IO, Option[(ClickHouseFilePlacement.Selection, () => Unit)]](None)
        case (Placement.OnDisk(path), Some(ready)) if ready.ready =>
          for {
            bytes <- Resource.fromAutoCloseable(IO.blocking(
              if (shared) DiskImmutableBytes.open(path, ready.binding) else DiskImmutableBytes.openExclusive(path, ready.binding)))
            _ <- Resource.eval(IO.blocking(bytes.confirmOrdinaryRoot()))
            chosen <- Resource.fromAutoCloseable(IO(ClickHouseFilePlacement.withBytes(ready.binding, bytes)))
          } yield Some(chosen -> (() => bytes.confirmOrdinaryRoot()))
        case _ => Resource.eval(IO(ClickHouseFileRows.bindingFailure()))
      }
      catalog <- Resource.eval(IO(IndexProfileCatalog.current(config)))
      native <- Resource.eval(open(engine, StorageLimits.of(engineConfig), config, catalog, held.map(_._1)))
      _ <- Resource.eval(IO.blocking(held.foreach(_._1.activate(native))))
      // The logical walk may never touch a vector table on an empty archive. Check its definition without DDL.
      _ <- Resource.eval(engine.verifyCollectionTables(requiredSearchUnits(native).tables))
    } yield command(verb, native, catalog, saved, probed, root, confirm, print).flatTap(_ => IO.blocking(held.foreach(_._2())))
  }

  /** The verb on a started store: the ordinary verification, or a held command bound to the one occurrence of `probed`
    * (and to `root`, the ready ordinary root that the caller holds, or none). */
  private[clickhouse] def command(verb: ClickHouseStrictSearchCommands.Verb, native: ClickHouseStorage, catalog: IndexProfileCatalog,
      saved: Option[AdoptedManifest], probed: ClickHouseStrictSearchCommands.Occurrence, root: Option[ClickHouseFileRows.Root],
      confirm: ReadView => Unit, print: String => Unit): IO[Boolean] = verb match {
    case ClickHouseStrictSearchCommands.Verb.Verify(pieces) =>
      val verify = new SearchVerify(new ClickHouseSearchVerify(native, catalog), IO.sleep(SearchVerify.SecondLookPause))
      SearchVerify.reporting(print)(verify.run(pieces, _))
    case held => ClickHouseStrictSearchCommands.runOn(held, native, catalog, saved, probed, root, confirm, print)
  }

  private def open(engine: ClickHouseEngine, limits: StorageLimits, config: Config, catalog: IndexProfileCatalog,
      files: Option[ClickHouseFilePlacement.Selection]): IO[ClickHouseStorage] = IO {
    ClickHouseStorage.withHeadWrites(engine, config, catalog, IORuntime.global, limits, UnitSeam.none, files, () => ())
  }
}
