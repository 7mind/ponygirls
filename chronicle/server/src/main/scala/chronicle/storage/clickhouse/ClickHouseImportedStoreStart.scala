package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.IORuntime
import chronicle.{Config, EmbeddingResolution, IndexProfileCatalog, TransferCommandBindings, TransferCommandConfig}
import chronicle.storage.transfer.{Backend, CommitEvidence, Phase, Refusal, Sequence, TargetStanding, TransferFailure}
import chronicle.storage.transfer.Manifest.{Bounds, Placement, utf8}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseClient, ClickHouseEngine, ClickHouseFailure, CollectionNotPermitted, EngineConfig, HttpWire, ReadView, Wire,
  RuntimeInventory as Physical}
import ponygirls.retrieval.{AdoptedManifest, Adoption, ManifestSource}

/** The checked reopen of a completed Store import into the ClickHouse store (dark: nothing calls it yet, and no
  * launcher selects it). `ClickHouseDeclaredBootstrap` refuses every transfer standing; this is the one entrance that
  * starts an archive that a transfer completed, and only a Store placement: a Files reservation, a hand-off, a file
  * root or file residue is refused without any access to a disk and without a scan (ruling R5b of the root-authority
  * rulings: no recovery scan on an inherited directory before a verified import).
  *
  * '''Two steps, as the declared start's `observe` and `start`.'''
  *  - [[probe]] reads what the database itself holds, with no input of a deployment: the last adoption as persisted
  *    (the launcher resolves its embedding identity on it, `EmbeddingResolution.declared(config, Some(probe.adoption))`)
  *    and an opaque [[Occurrence]] of the completed import.
  *  - [[start]] proves THAT import against trusted inputs, rechecks the occurrence on a fresh acquisition and only then
  *    lends one writable native handle in the declared start's own shape ([[ClickHouseDeclaredBootstrap.Ready]]).
  *
  * '''Trusted inputs''' (never read from the rows being checked): the independently resolved `config` (its declaration:
  * users, credential hashes, tokens, profiles; the accounts' key file; its indexing default), the caller's
  * `resolution` (`EmbeddingResolution.declared`, made on `probe.adoption`: only a `Kept` decision passes: a changed
  * declared embedding is refused on this entrance, not rebound to the historical transfer) and the importer's `bounds`
  * (they are part of the run's identity). From them `TransferCommandBindings.authority` derives the bindings, as the
  * transfer command derives them for the source's freeze.
  *
  * '''What is compared with what.'''
  *  - the reservation's header (layout the source ended at, Store placement, account key, deployment, adoption, policy)
  *    with the trusted bindings (`ClickHouseImportedStoreEvidence.bound`);
  *  - the run's identity (indexing default, bounds, composition) by the default importer's own standing, opened over the
  *    same engine, which also reconstructs the Verified and Complete standings and the negative decision's absence;
  *  - the standing's heads with the physical commit of each event row (sequence and commit id), the serving
  *    reservation's newest version with the Complete event's block, and the read-back head with the last journal
  *    receipt's commit; Verify and Complete each wrote the slot after their predecessor's;
  *  - on one snapshot, where both Manifest bindings are present and exact, `ClickHouseCollectionInventory`: the catalogue
  *    with its retained widths, the counters, the layout row, the deployed profile and space, both bindings and the Store
  *    placement; and the configured profiles with their spaces as registered. A binding is per namespace: present, it must
  *    be exact; absent, it is accepted only with a bounded proof, in the same snapshot, that the namespace holds no row of
  *    any kind the adapter writes (`ClickHouseImportedStoreEvidence.bindings`), and then the inventory is not called
  *    (`unbound` names the checks made instead). An import that installed no heads or pieces never bound them; the first
  *    ordinary start or write of the lent handle does, and nothing here writes before it;
  *  - the ledger's last adoption and its place with the resolution's saved adoption.
  *
  * Today's head may be later than the completion's: ordinary writes follow a completion, and the occurrence holds the
  * completion's own tokens and not the head. Nothing here writes, creates a table, adopts, repairs a declaration,
  * projects an account or records a fact; no importer, bootstrap or maintenance runs once the handle is lent.
  *
  * '''Stated limit.''' A consistent rewrite of all the evidence (the events, the serving reservation's commit metadata, the
  * journal and the ledger) before the first observation cannot be detected. It is a database with another history. */
private[chronicle] object ClickHouseImportedStoreStart {
  /** Why a store is not started. Each is a typed verdict on what was read; nothing was written by the call that raised it. */
  enum Reason {
    /** Grants, row policies or the catalogue cannot be proved unfiltered. */
    case Grants
    /** A foreign, altered or detached table, a pending mutation, or a database that is not Atomic. */
    case Catalogue
    /** No transfer left a reservation here (an empty or an ordinary store). */
    case NotImported
    /** A transfer that is not complete (Reserved, Verified, Disabled, occupied) or a reservation that is not serving. */
    case Standing
    /** A Files reservation, a hand-off, a file root or file residue. */
    case Placement
    /** A trusted input is not the one the import was made under: the header's bindings, the run's identity (indexing
      * default, bounds) or the declared embedding. */
    case Declaration
    /** The completion's evidence: events, tokens, the chain of blocks, the serving reservation, the journal. */
    case Evidence
    /** The layout, counters, profiles, spaces, retained widths, Manifest bindings. */
    case Registry
    /** The ledger's adoption is missing, damaged or not the resolution's. */
    case Adoption
    /** A read beyond its stated bound. */
    case Limit
    /** The occurrence changed between the probe and the acquisition, or during the observation. */
    case Moved
  }
  final case class Refused(reason: Reason, detail: String = "") extends RuntimeException(s"imported ClickHouse store refused: $reason ($detail)")

  /** The completed import as the probe read it: opaque; compared as a whole with what the start reads again. */
  final class Occurrence private[clickhouse] (private[clickhouse] val facts: ClickHouseImportedStoreEvidence.Facts) {
    override def equals(other: Any): Boolean = other match {
      case that: Occurrence => that.facts == facts
      case _ => false
    }
    override def hashCode: Int = facts.hashCode
    override def toString: String = "Occurrence(<opaque>)"
  }
  /** What the probe saw: the adoption as persisted, and the occurrence. */
  final class Probe private[clickhouse] (val adoption: AdoptedManifest, val occurrence: Occurrence)

  private final class Reader(val engine: ClickHouseEngine, wire: Wire, val settings: EngineConfig) {
    private val database = settings.endpoint.database
    val client = new ClickHouseClient(wire, database, settings.statements, () => UUID.randomUUID().toString)
    val native = new Physical(client, database, settings.units)
    def identity: IO[UUID] = IO.blocking {
      native.requireUnfilteredControl()
      native.identity()
    }
    /** The reading of the completed import, on a fresh unit, with the unfiltered control and the Atomic database's
      * identity observed before and after it. */
    def facts: IO[ClickHouseImportedStoreEvidence.Facts] = (for {
      first <- identity
      laid <- engine.laidOut
      _ <- IO.raiseUnless(laid.control && laid.incarnation)(Refused(Reason.NotImported, "no log"))
      found <- engine.read(view => ClickHouseImportedStoreEvidence.facts(view, native, client, database, first))
      second <- IO.blocking(native.identity())
      _ <- IO.raiseUnless(second == first)(Refused(Reason.Moved, "the database was replaced"))
    } yield found).adaptError(translate)
  }
  private def readers(settings: EngineConfig): Resource[IO, Reader] = for {
    engine <- ClickHouseEngine.resource(settings)
    wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes)))
  } yield new Reader(engine, wire, settings)

  /** A failure of what was read, typed. An unknown outcome or an unavailable store is no verdict and passes unchanged. */
  private[clickhouse] val translate: PartialFunction[Throwable, Throwable] = {
    case _: CollectionNotPermitted => Refused(Reason.Grants)
    case _: ClickHouseCollectionInventory.MissingPrivileges => Refused(Reason.Grants)
    case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.Layout => Refused(Reason.Catalogue)
    case failure: ClickHouseCollectionInventory.Refused => Refused(failure.reason match {
      case ClickHouseCollectionInventory.Reason.Unprepared => Reason.Registry
      case ClickHouseCollectionInventory.Reason.ManifestBinding => Reason.Registry
      case ClickHouseCollectionInventory.Reason.PlacementMismatch => Reason.Placement
      case ClickHouseCollectionInventory.Reason.TransferReserved => Reason.Standing
      case ClickHouseCollectionInventory.Reason.TransferStanding => Reason.Evidence
      case ClickHouseCollectionInventory.Reason.Catalogue => Reason.Catalogue
    }, failure.reason.code)
    case failure: TransferFailure if failure.code != Refusal.Interrupted => Refused(failure.code match {
      case Refusal.TargetOccupied | Refusal.Disabled | Refusal.NotImporting | Refusal.NotReady => Reason.Standing
      case Refusal.Placement | Refusal.RootAuthority => Reason.Placement
      case Refusal.Deployment | Refusal.AccountKey | Refusal.SourceLayout => Reason.Declaration
      case Refusal.Limit => Reason.Limit
      case _ => Reason.Evidence
    }, failure.code.toString)
  }

  /** The completed Store import that this database holds and the adoption it persisted: read-only, with nothing of a
    * deployment to compare against. Refused typed for an empty or an ordinary store, a transfer that is not complete, a
    * Files placement or file residue, and evidence that is not whole. */
  def probe(settings: EngineConfig): IO[Probe] =
    readers(settings).use(_.facts.map(found => new Probe(found.adoption, new Occurrence(found))))

  /** As [[probe]], with `scoped` read in the very snapshot that read the completion: one observation, one reading. The
    * launcher takes the strict commands' occurrence of the deployment (the placed ledger entry and the newest space
    * change) there, so that what it binds to the completion is read at the same place. */
  def probing[A](settings: EngineConfig)(scoped: ReadView => A): IO[(Probe, A)] =
    readers(settings).use { reader =>
      (for {
        first <- reader.identity
        laid <- reader.engine.laidOut
        _ <- IO.raiseUnless(laid.control && laid.incarnation)(Refused(Reason.NotImported, "no log"))
        found <- reader.engine.read(view => ClickHouseImportedStoreEvidence.facts(view, reader.native, reader.client, reader.settings.endpoint.database, first) -> scoped(view))
        second <- IO.blocking(reader.native.identity())
        _ <- IO.raiseUnless(second == first)(Refused(Reason.Moved, "the database was replaced"))
      } yield new Probe(found._1.adoption, new Occurrence(found._1)) -> found._2).adaptError(translate)
    }

  /** The handle of [[start]], with the engine that owns it and the completion's own comparison: `confirm` reads the
    * completion in a view of the lent engine (a snapshot or a writer of the caller's) and refuses [[Reason.Moved]] unless
    * it is the one the start proved. It reads what [[probe]] reads, on the engine's wire; it writes nothing. */
  final class Lent private[clickhouse] (val ready: ClickHouseDeclaredBootstrap.Ready, val engine: ClickHouseEngine, val confirm: ReadView => Unit)

  /** [[start]], and the comparison of the occurrence that the caller needs inside its own units. The proof is the same. */
  def lent(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds): Resource[IO, Lent] =
    for {
      seen <- Resource.eval(observe(settings, config, resolution, probed, bounds, ReleasedLayout, CurrentLayout))
      engine <- ClickHouseEngine.resource(settings)
      wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes)))
      reader = new Reader(engine, wire, settings)
      ready <- Resource.eval(lend(reader, config, seen))
    } yield new Lent(ready, engine, view =>
      if (ClickHouseImportedStoreEvidence.facts(view, reader.native, reader.client, settings.endpoint.database, seen.identity) != seen)
        throw Refused(Reason.Moved, "the completed import changed"))

  /** Proves the import of `probed` against the trusted inputs and lends one writable native handle over it. The
    * resource owns the engine and releases it; the observation's engine, wire and importer are closed before the engine
    * of the handle is acquired, whose first act is to read the occurrence again.
    *
    * @param resolution `EmbeddingResolution.declared(config, Some(probed.adoption))`, made by the caller
    * @param bounds the bounds the import's run was made under (the transfer command's; production's by default) */
  def start(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds): Resource[IO, ClickHouseDeclaredBootstrap.Ready] =
    started(settings, config, resolution, probed, bounds, ReleasedLayout, CurrentLayout)

  /** The layouts of [[chronicle.storage.transfer.SourceLayouts]] that every start of this store passes: the release layout and the current one. */
  private[clickhouse] val ReleasedLayout: Int = chronicle.PostgresLifecycle.transferReleaseLayout
  private[clickhouse] val CurrentLayout: Int = chronicle.PostgresLifecycle.searchFillSchema._2

  /** [[start]] over the layouts from `released` to `current`. */
  private[clickhouse] def started(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds, released: Int, current: Int): Resource[IO, ClickHouseDeclaredBootstrap.Ready] =
    for {
      seen <- Resource.eval(observe(settings, config, resolution, probed, bounds, released, current))
      engine <- ClickHouseEngine.resource(settings)
      wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes)))
      ready <- Resource.eval(lend(new Reader(engine, wire, settings), config, seen))
    } yield ready

  private def trusted(config: Config, resolution: EmbeddingResolution, probed: Probe): TransferCommandBindings.Authority = {
    // Only the kept adoption passes: a changed declared embedding is refused here, and nothing is adopted.
    resolution.decision match {
      case Adoption.Kept(_) => ()
      case _ => throw Refused(Reason.Declaration, "the declared embedding is not the adopted one")
    }
    if (resolution.source != ManifestSource.Declared || !resolution.saved.contains(probed.adoption))
      throw Refused(Reason.Declaration, "the resolution was not made on the probed adoption")
    try TransferCommandBindings.authority(config, probed.adoption) catch {
      case _: TransferCommandConfig.Invalid => throw Refused(Reason.Declaration, "the configuration cannot be resolved")
    }
  }

  /** The whole proof, in one engine that is closed when it ends: the probe's reading again, the header against the
    * trusted bindings, the inventory and registry on one snapshot, the default importer's standing and journal, and the
    * reading once more. Every disagreement between two readings is [[Reason.Moved]]. */
  private def observe(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, probed: Probe, bounds: Bounds, released: Int, current: Int): IO[ClickHouseImportedStoreEvidence.Facts] =
    IO.blocking(trusted(config, resolution, probed)).flatMap { authority =>
      readers(settings).use { reader =>
        val catalog = IndexProfileCatalog.current(config)
        val expected = authority.bindings
        def moved(found: ClickHouseImportedStoreEvidence.Facts, other: ClickHouseImportedStoreEvidence.Facts): IO[Unit] =
          IO.raiseUnless(found == other)(Refused(Reason.Moved, "the completed import changed while it was observed"))
        (for {
          first <- reader.facts
          _ <- moved(first, probed.occurrence.facts)
          _ <- IO(ClickHouseImportedStoreEvidence.bound(first.reservation, expected, released, current))
          identity <- reader.identity
          // Per namespace: a present rule row is exact, an absent one is proved empty (`ClickHouseImportedStoreEvidence.bindings`).
          // Both bound: the collection inventory runs as designed. Otherwise its precondition (a laid-out binding) does not
          // hold, and the reading of one snapshot below makes the checks that the proof needs (`unbound`).
          bound <- reader.engine.read(view => ClickHouseImportedStoreEvidence.bindings(view, catalog))
          counted <- if (bound) new ClickHouseCollectionInventory(reader.engine, settings, catalog, Placement.Store).observing(_ => (), (view, snapshot) =>
              inspected(view, snapshot, reader, catalog, identity)).map(_._2)
            else reader.engine.read(view => unbound(view, reader, catalog, identity))
          _ <- moved(counted, first)
          importer <- ClickHouseTransfer.over(reader.engine, reader.native, settings, authority.declaration, Placement.Store,
            expected.accountKeyIdentity, expected.adoption, expected.policy, bounds, authority.defaultIndexing.enabled)
          standing <- importer.standing(None)
          _ <- IO(agree(standing, first))
          progress <- importer.journal(first.reservation)
          last <- if (progress.phase == Phase.Ready && progress.sequence.value > 0L) importer.committed(first.reservation, Sequence(progress.sequence.value - 1L))
            else IO.raiseError(Refused(Reason.Evidence, "the journal does not end ready"))
          _ <- IO.raiseUnless(last.exists(_.evidence match {
            case CommitEvidence.ClickHouse(committed, _, _) => committed == first.readHead
            case _ => false
          }))(Refused(Reason.Evidence, "the read-back head is not the last journal receipt's commit"))
          after <- reader.facts
          _ <- moved(after, first)
        } yield first).adaptError(translate)
      }
    }

  private def inspected(view: ReadView, snapshot: ClickHouseCollectionInventory.Snapshot, reader: Reader, catalog: IndexProfileCatalog,
      identity: UUID): ClickHouseImportedStoreEvidence.Facts = {
    val found = ClickHouseImportedStoreEvidence.facts(view, reader.native, reader.client, reader.settings.endpoint.database, identity)
    ClickHouseImportedStoreEvidence.registry(view, catalog)
    if (!ClickHouseImportedStoreEvidence.bindings(view, catalog)) throw Refused(Reason.Moved, "a binding changed while it was observed")
    if (!snapshot.imported.contains(found.reservation.id) || snapshot.target.instance != identity || snapshot.target.backend != Backend.ClickHouse ||
        snapshot.placement != Placement.Store) throw Refused(Reason.Evidence, "the census does not name this import")
    found
  }

  /** The checks of a store with an unbound, proved empty namespace, on one snapshot. Repeated from the collection inventory:
    * the unfiltered control and the database's identity (the readers' own, before and after), the layout row, the
    * counters, the configured profiles with their spaces, and the Store placement with no file kind (in the facts). Left out:
    * the grants and the catalogue census (its anchored statement needs a laid-out binding), the staged tables' verification
    * and the Manifest bindings (they are what is unbound), and the retained widths' tables. Sound for an empty namespace:
    * a Manifest staged table is read only through a control row of the namespace, and there is none; the importer's
    * standing (the run row binds the retained widths and the composition) is still read; every table is verified by the
    * engine at its first use in a unit, and the lent handle writes nothing before one. */
  private def unbound(view: ReadView, reader: Reader, catalog: IndexProfileCatalog, identity: UUID): ClickHouseImportedStoreEvidence.Facts = {
    val found = ClickHouseImportedStoreEvidence.facts(view, reader.native, reader.client, reader.settings.endpoint.database, identity)
    ClickHouseImportedStoreEvidence.registry(view, catalog)
    ClickHouseImportedStoreEvidence.prepared(view)
    if (ClickHouseImportedStoreEvidence.bindings(view, catalog)) throw Refused(Reason.Moved, "a binding changed while it was observed")
    found
  }

  /** The default importer's standing is this completion: its heads are the physical commits read, its retirement is the
    * completion's, and no hand-off belongs to a Store placement. */
  private def agree(standing: TargetStanding, found: ClickHouseImportedStoreEvidence.Facts): Unit = standing match {
    case TargetStanding.Complete(done) =>
      val same = done.verified.reservation == found.reservation && done.retirement.reservation == found.reservation &&
        done.retirement.verified == done.verified && done.retirement.transition == found.retirement && done.handoff.isEmpty &&
        done.verified.readHead == found.readHead &&
        done.verified.verifiedHead.generation == found.verified.sequence && done.verified.verifiedHead.token == utf8(found.verified.id) &&
        done.head.generation == found.complete.sequence && done.head.token == utf8(found.complete.id) &&
        done.head.target == found.reservation.target
      if (!same) throw Refused(Reason.Evidence, "the importer's completion is not the physical one")
    case TargetStanding.Empty(_) => throw Refused(Reason.NotImported, "the importer finds an empty target")
    case _ => throw Refused(Reason.Standing, "the importer finds a standing that is not complete")
  }

  /** On the engine that will serve: the occurrence again, before any writable port exists. */
  private def lend(reader: Reader, config: Config, seen: ClickHouseImportedStoreEvidence.Facts): IO[ClickHouseDeclaredBootstrap.Ready] =
    reader.facts.flatMap { again =>
      if (again != seen) IO.raiseError(Refused(Reason.Moved, "the completed import changed before its acquisition"))
      else IO {
        val catalog = IndexProfileCatalog.current(config)
        val native = ClickHouseStorage.withHeadWrites(reader.engine, config, catalog, IORuntime.global, StorageLimits.of(reader.settings), UnitSeam.none, None, () => ())
        new ClickHouseDeclaredBootstrap.Ready(native, config, catalog, Nil,
          reader.engine.faulted *> IO.raiseError[Nothing](ClickHouseFailure(ClickHouseFailure.Kind.Fault)))
      }
    }
}
