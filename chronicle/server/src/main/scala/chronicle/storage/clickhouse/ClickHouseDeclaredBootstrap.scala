package chronicle.storage.clickhouse

import cats.effect.{IO, Resource}
import cats.effect.unsafe.IORuntime
import chronicle.*
import chronicle.NativeStoreSettings.Placement
import chronicle.storage.files.{ByteFailure, DiskImmutableBytes, RootBinding}
import java.time.Instant
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseClient, ClickHouseEngine, ClickHouseFailure, CollectionNotPermitted, EngineConfig, HttpWire, ReadLimits, ReadView,
  RuntimeInventory, Wire, WriteView}
import ponygirls.retrieval.{AdoptedManifest, Adoption, RetrievalError, RetrievalLayout}
import ponygirls.retrieval.clickhouse.{ClickHouseManifestLedger, ClickHouseRetrieval, ManifestCollectionTables}

/** The declared start of a ClickHouse archive that is either wholly new or already an ordinary archive of the same
  * declared embedding identity (dark: nothing in a shipped build calls it). It is distinct from the confirmed start
  * of [[ClickHouseStorage.startConfirmed]], which needs prepared tables and an empty ledger and never makes a table.
  *
  * '''One path, in this order.''' It observes first ([[Standing]], read-only), then takes ONE route; whatever it
  * cannot tell apart from damage is refused typed ([[Refused]]) and nothing is repaired or initialized:
  *
  *  - [[Standing.New]], a database with none of the archive's tables, and [[Standing.Prepared]], tables only (a
  *    prefix of the statements of `createTables`, or all of them) with a physically empty `control`: the disk is
  *    judged first, then `createTables`, then the inventory is observed again, then the one declared block. That
  *    block (the writer's, [[ClickHouseStorage.startDeclared]]) fences the head at the genesis and the absence of every
  *    transfer row, and holds the layout, both counters, the declaration's profile and space, the users, their
  *    logins and targets, the admission facts of both namespaces, both lexical rules, the declared adoption of the
  *    ledger (`Adoption.record`, from the caller's resolution) and, on a disk, the reservation of the root. A disk is
  *    adopted and marked ready only after that commit ([[ClickHouseFilePlacement.Selection.activate]]).
  *  - [[Standing.Archive]]: a complete ordinary archive: the exact layout number, both counters, both rules, the
  *    declaration's profile and space, every table, one adoption that is the resolution's saved one and, on a disk,
  *    a root of the requested placement. Its route is the ordinary restart, which writes only what a changed
  *    declaration of users writes: the writer checks all of that again before it changes anything, and it records
  *    nothing in the ledger (a kept adoption is no entry). A root that is ready is opened exclusively and confirmed
  *    BEFORE the writer's block; a root whose reservation is committed but not ready is resumed as the same
  *    reservation (the same device and inode; a substituted directory is refused).
  *  - [[Standing.Transfer]] (a reservation, or an imported archive) and [[Standing.Unsafe]] are refused.
  *
  * '''Operating assumption.''' No concurrent administrative DDL, no replacement of the database, no change of grants
  * or row policies while it runs. An inventory is not a lock against another product writer: the writer's block
  * is what is exact (head, ledger, root). A competing writer's commit is found there or by the engine's
  * `conflict-with-writer`.
  *
  * '''Costs of the observation.''' Physical: the grants and plans of `RuntimeInventory.catalog` (a handful of
  * statements), one `system.parts` probe for `control` and, only where `control` holds nothing, one for each
  * present table. Logical (one unit that only reads): one statement of point keys (the layout, both counters, the
  * root, the transfer reservation, the profile and space rows: 5 + 2 each), the transfer kinds and the
  * filesystem kinds each by the prefix "" and one row (a granule each), the ledger's last row (prefix: the
  * namespace's adoptions, one row each), and one anchored statement for both rules. */
private[chronicle] object ClickHouseDeclaredBootstrap {
  enum Mode { case Reserved, Complete }
  /** Why a layout is refused: each of these is a state that this start cannot tell apart from damage to an existing
    * deployment, or one that another start owns. */
  enum Reason {
    /** Grants, row policies or the catalogue are not provable (`RuntimeInventory`). */
    case Grants
    /** A foreign, altered or detached table, a pending mutation, or a database that is not Atomic. */
    case Catalogue
    /** Physical rows without the logical layout, or tables that no `createTables` could have left. */
    case Unlaid
    /** An established archive that lacks a declared table. */
    case Incomplete
    case LayoutNumber
    case Counters
    case Rules
    case Registry
    /** The ledger holds a row that it did not write. */
    case Ledger
    /** A complete archive with no adoption: the confirmed start's archives look so, and so does a lost adoption. */
    case Unadopted
    /** The requested placement is not the archive's root. */
    case Placement
    /** Rows in a stage table or an invalid registration where `control` holds nothing. */
    case Occupied
    /** The declared identity is not the archive's adoption. */
    case Identity
    /** Something committed between the observation and the decision. */
    case Moved
  }

  /** What the observation bound: the database's name and native UUID, the tables present, the head and the ledger's
    * occurrence and the root row at it (none for a database whose log is empty). */
  final case class Witness(database: String, identity: UUID, tables: Vector[String], head: Long, occurrence: Option[AdoptedManifest],
    root: Option[ClickHouseFileRows.Root])

  enum Standing {
    case New(witness: Witness)
    case Prepared(witness: Witness, missing: Vector[String])
    case Archive(witness: Witness)
    /** The old deployment is proved whole and the requested declaration changes it ([[ClickHouseDeclaredTransition]]). */
    case Changed(witness: Witness, change: ClickHouseDeclaredTransition.Change)
    case Transfer(witness: Witness, mode: Mode)
    case Unsafe(reason: Reason, witness: Option[Witness])

    /** The adoption that a resolution for this standing is made on. */
    def saved: Option[AdoptedManifest] = this match {
      case Archive(witness) => witness.occurrence
      case Changed(witness, _) => witness.occurrence
      case _ => None
    }
  }
  /** One observation as data: the standing and, where it is an archive, the deployment as the deciding view showed it:
    * the placed ledger entry and the newest space-change row, read in the SAME snapshot as the standing. Only an
    * [[Standing.Archive]] has one: its absence is not evidence that a store is empty (a store that is not an archive
    * has no occurrence read, and a ledger is never read on tables that are not there). Holds no wire and no engine. */
  final case class Probe(standing: Standing, occurrence: Option[ClickHouseStrictSearchCommands.Occurrence]) {
    /** The adoption that a resolution made on this observation is made on. */
    def saved: Option[AdoptedManifest] = standing.saved
  }

  /** The typed answer for every standing that is not started. Nothing was written by the start that raised it,
    * after DDL only (tables that a prefix of `createTables` leaves are [[Standing.Prepared]] again). */
  final case class Refused(standing: Standing) extends RuntimeException(s"declared ClickHouse start refused: $standing")

  /** What a started archive hands to the launcher (`ClickHouseSelectedStore.finish` composes the same): the one
    * joined native handle, the lines the start reports, and the engine's fatal fault signal, pending while the store
    * can serve. The file root, if any, is owned by the resource that returned this. */
  final class Ready(val native: ClickHouseStorage, val config: Config, val catalog: IndexProfileCatalog, val lines: List[String], val faulted: IO[Nothing])

  /** Places where a case stands between steps (tests; none in production). */
  final class Seam(val observed: IO[Unit], val provisioned: IO[Unit], val committed: IO[Unit])
  object Seam { val none: Seam = new Seam(IO.unit, IO.unit, IO.unit) }

  private[clickhouse] val ledger = new ClickHouseManifestLedger(EmbeddingLedger.namespace)
  private[clickhouse] val TransferKinds: Set[String] = {
    import ClickHouseTransferRows.*
    Set(State, Negative, VerifiedEvent, CompleteEvent, Journal, Intent, Named, Claim, Enrollment, KindSpan, Remaining, Index, Alias, Checked,
      BlockState, ValidatingBlock)
  }
  private[clickhouse] val FilesystemKinds: Set[String] = {
    import ChronicleKinds.*
    Set(FileRoot, FileObject, FileSpan, FileOwned, FileObserved, FileOrphan, UploadFileProof).map(_.name)
  }
  private[clickhouse] val TransferTables = List(ClickHouseTransferRows.AuthorityTable, ClickHouseTransferRows.FamilyTable)

  private def translated[A](work: => A): A = try work catch { case error: RetrievalError => throw DomainError(error.code, error.detail) }
  /** Decodes a stored row; only a row that its codec rejects is damage. Any other failure (a store that does not
    * answer) is not an answer about the row and passes. */
  private[clickhouse] def decoded[A](work: => A): Option[A] = try Some(work) catch {
    case failure: StorageFailure if StorageFailure.code(failure).contains("stored-row") => None
    case _: ByteFailure.Binding => None
    case error: IllegalStateException if Option(error.getMessage).exists(_.startsWith("retrieval invariant")) => None
  }

  /** The standing of the database, read-only. For a caller that needs `saved` before it resolves its identity. */
  def observe(settings: EngineConfig, config: Config, placement: Placement): IO[Standing] =
    (for {
      engine <- ClickHouseEngine.resource(settings)
      wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes)))
    } yield (engine, wire)).use((engine, wire) => new Plan(engine, wire, settings, config, placement).observe)

  /** As [[observe]], and the occurrence of an archive's deployment captured on the deciding observation's own view. */
  private[clickhouse] def probe(settings: EngineConfig, config: Config, placement: Placement): IO[Probe] =
    (for {
      engine <- ClickHouseEngine.resource(settings)
      wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes)))
    } yield (engine, wire)).use((engine, wire) => new Plan(engine, wire, settings, config, placement).probe)

  /** The start on an observation of the caller's own ([[probe]], and the resolution made on its `saved`): the standing is
    * not observed again, and an archive's deciding writer refuses a deployment whose placed ledger entry or newest
    * space change is not the probe's (a continuation of an earlier observation fails, also on an identical payload). */
  private[clickhouse] def start(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, placement: Placement, probe: Probe): Resource[IO, Ready] =
    start(settings, config, resolution, placement, probe, Seam.none)

  private[clickhouse] def start(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, placement: Placement, probe: Probe, seam: Seam): Resource[IO, Ready] =
    for {
      engine <- ClickHouseEngine.resource(settings)
      wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes)))
      ready <- startFrom(engine, wire, settings, config, resolution, placement, seam, Some(probe))
    } yield ready

  /** The start. `resolution` is the caller's own (`EmbeddingResolution.declared`, made on `observe(...).saved`); the
    * resource owns the engine, the root and the native handle, and releases all of them. */
  def start(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, placement: Placement): Resource[IO, Ready] =
    start(settings, config, resolution, placement, Seam.none)

  private[clickhouse] def start(settings: EngineConfig, config: Config, resolution: EmbeddingResolution, placement: Placement, seam: Seam): Resource[IO, Ready] =
    for {
      engine <- ClickHouseEngine.resource(settings)
      wire <- Resource.fromAutoCloseable(IO.blocking(HttpWire(settings.endpoint, settings.connectTimeout, settings.maxAnswerBytes)))
      ready <- startOn(engine, wire, settings, config, resolution, placement, seam)
    } yield ready

  /** As [[start]] on an engine and a wire of the caller's (the wire of the physical inventory). */
  private[clickhouse] def startOn(engine: ClickHouseEngine, wire: Wire, settings: EngineConfig, config: Config, resolution: EmbeddingResolution,
      placement: Placement, seam: Seam): Resource[IO, Ready] = startFrom(engine, wire, settings, config, resolution, placement, seam, None)

  private def startFrom(engine: ClickHouseEngine, wire: Wire, settings: EngineConfig, config: Config, resolution: EmbeddingResolution,
      placement: Placement, seam: Seam, observed: Option[Probe]): Resource[IO, Ready] = {
    val plan = new Plan(engine, wire, settings, config, placement)
    Resource.eval(observed.fold(plan.observe)(probe => IO.pure(probe.standing))).flatMap { standing =>
      val occurrence = observed.flatMap(_.occurrence)
      standing match {
        case Standing.New(witness) => plan.fresh(witness, standing, resolution, seam)
        case Standing.Prepared(witness, _) => plan.fresh(witness, standing, resolution, seam)
        case Standing.Archive(witness) => plan.reopen(witness, standing, resolution, seam, occurrence)
        case Standing.Changed(witness, _) => plan.reopen(witness, standing, resolution, seam, occurrence)
        case refused => Resource.eval(IO.raiseError(Refused(refused)))
      }
    }
  }

  private enum Verdict {
    case Established(head: Long, occurrence: AdoptedManifest, root: Option[ClickHouseFileRows.Root])
    case Transferred(mode: Mode)
    case Damaged(reason: Reason)
  }
  private final case class Physical(identity: UUID, names: Vector[String], empty: Boolean, rows: Boolean)

  private final class Plan(engine: ClickHouseEngine, wire: Wire, settings: EngineConfig, config: Config, placement: Placement) {
    import ChronicleKinds.*
    private val database = settings.endpoint.database
    private val client = new ClickHouseClient(wire, database, settings.statements, () => UUID.randomUUID().toString)
    private val inventory = new RuntimeInventory(client, database, settings.units)
    private val catalog = IndexProfileCatalog.current(config)
    private val limits = StorageLimits.of(settings)
    private def storage(files: Option[ClickHouseFilePlacement.Selection]): ClickHouseStorage =
      ClickHouseStorage.withHeadWrites(engine, config, catalog, IORuntime.global, limits, UnitSeam.none, files, () => ())
    /** The tables a start makes, in the order of its statements (`createTables`: the engine's two first). */
    private val tables = {
      val native = storage(None)
      (ChronicleTables.all(catalog.profiles.map(_.embedding.dimensions)) ++ native.searchUnits.getOrElse(throw DomainError("internal", "joined ClickHouse storage was not bound")).tables).distinct
    }
    private val creation: Vector[String] = Vector("incarnation", "control") ++ tables.map(_.name)
    private val stages = tables.map(_.name).toSet
    private val transferNames = TransferTables.map(_.name).toSet
    private val servingProfile = SearchUnits.profile(catalog.preferred)
    private val pieces = new ClickHouseRetrieval(SessionProjection.piecesNamespace, Some(servingProfile), SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)
    private val heads = new ClickHouseRetrieval(SessionProjection.headsNamespace, None, SearchPolicy.candidatesPerLeg, None, RetrievalLayout.Manifest)

    private def physical(): Either[Reason, Physical] = try {
      inventory.requireUnfilteredControl()
      val found = inventory.catalog(tables ++ TransferTables)
      if (found.unexpected) Left(Reason.Catalogue) else {
        val present = found.names.toSet
        val control = present("control") && inventory.occupied("control")
        // A log with no row at all: whatever its tables hold besides is a start's own leftovers or an intruder.
        val rows = !control && (present("incarnation") && inventory.invalidRegistrations() || (present.intersect(stages) ++ present.intersect(transferNames)).exists(inventory.occupied))
        Right(Physical(found.identity, found.names, !control, rows))
      }
    } catch {
      case _: CollectionNotPermitted => Left(Reason.Grants)
      case failure: ClickHouseFailure if failure.kind == ClickHouseFailure.Kind.Layout => Left(Reason.Catalogue)
    }

    /** The logical rows of an established archive, in the caller's unit. Reads: point keys of the layout, both
      * counters, the root, the transfer reservation and the declared profiles' rows; the transfer and filesystem
      * kinds by prefix "" (one row, a granule each); the ledger's namespace prefix, last row; the rules. */
    private def logical(view: ReadView, present: Set[String]): Verdict = {
      val registry = ChronicleRegistry.keys(catalog.profiles)
      val own = Vector(ClickHouseTransferRows.State -> ClickHouseTransferRows.Archive, Layout.name -> LayoutKey, Epoch.name -> SecurityKey,
        Epoch.name -> IndexingKey, FileRoot.name -> ClickHouseFileRows.RootKey)
      val rows = (own ++ registry).grouped(ReadLimits.MaxKeys).flatMap(batch => view.getAll(batch, Nil).rows).toVector
      val (state, layout, security, indexing, root) = (rows(0), rows(1), rows(2), rows(3), rows(4))
      val held = (own ++ registry).zip(rows).drop(own.size).collect { case (key, Some(row)) => key -> row }.toMap
      val transfer = state.map(row => if (row.columns.s1 == ClickHouseTransferRows.Serving) Mode.Complete else Mode.Reserved)
        .orElse(Option.when(view.hasAnyKind(TransferKinds))(Mode.Reserved))
      if (transfer.nonEmpty) Verdict.Transferred(transfer.get)
      else {
        lazy val current: Either[IllegalStateException, Option[AdoptedManifest]] = try Right(ledger.current(view)) catch {
          case error: IllegalStateException if Option(error.getMessage).exists(_.startsWith("retrieval invariant")) => Left(error)
        }
        lazy val saved = decoded(root.map(ClickHouseFileRows.root))
        def registered(profile: IndexProfile): Boolean = {
          val space = held.get(SpaceRow.kind.name -> SpaceRow.kind.key(profile.embedding.id))
          val index = held.get(ProfileRow.kind.name -> ProfileRow.kind.key(profile.profile))
          space.exists(row => decoded(SpaceRow.same(row, profile)).contains(true)) && index.exists(row => decoded(ProfileRow.same(row, profile)).contains(true))
        }
        val checks: List[(() => Boolean, Reason)] = List(
          (() => layout.nonEmpty, Reason.Unlaid),
          (() => layout.contains(LayoutRow.row(LayoutVersion)), Reason.LayoutNumber),
          (() => List(security, indexing).forall(row => row.exists(r => decoded(EpochRow.value(r)).nonEmpty)), Reason.Counters),
          (() => catalog.profiles.forall(registered), Reason.Registry),
          (() => creation.forall(present), Reason.Incomplete),
          (() => try { ManifestCollectionTables.in(view, List(pieces, heads)); true } catch { case error: RetrievalError if error.code == "config" => false }, Reason.Rules),
          (() => current.isRight, Reason.Ledger),
          (() => current.toOption.exists(_.nonEmpty), Reason.Unadopted),
          (() => saved.nonEmpty, Reason.Placement),
          (() => placement match {
            case Placement.InStore => saved.contains(None) && !view.hasAnyKind(FilesystemKinds)
            case Placement.OnDisk(_) => saved.exists(_.nonEmpty)
            // An inherited directory is the imported Files entrance's (the launcher takes it before this start): never this one's.
            case _: Placement.Inherited => false
          }, Reason.Placement))
        checks.collectFirst { case (holds, reason) if !holds() => reason } match {
          case Some(reason) => Verdict.Damaged(reason)
          case None => Verdict.Established(view.head, current.toOption.flatten.get, saved.get)
        }
      }
    }

    def observe: IO[Standing] = seen(false).map(_.standing)
    def probe: IO[Probe] = seen(true)

    private lazy val transition = new ClickHouseDeclaredTransition(engine, inventory, database, config, catalog, placement)

    /** The observation; `capture` reads an archive's occurrence on the view that decided its standing (two bounded
      * reads of the ledger's namespace prefix and the space change's newest row, both on `control`, which an archive has). */
    private def seen(capture: Boolean): IO[Probe] = ordinary(capture).flatMap { found =>
      found.standing match {
        // What the requested tables, registry or pieces do not account for: a changed declaration, or damage.
        case Standing.Unsafe(Reason.Catalogue | Reason.Registry | Reason.Incomplete, _) => transition.observe(capture).map(_.getOrElse(found))
        case _ => IO.pure(found)
      }
    }
    private def ordinary(capture: Boolean): IO[Probe] = IO.blocking(physical()).flatMap[Probe] {
      case Left(reason) => IO.pure(Probe(Standing.Unsafe(reason, None), None))
      case Right(found) =>
        val base = Witness(database, found.identity, found.names, 0L, None, None)
        val present = found.names.toSet
        if (found.names.isEmpty) IO.pure(Probe(Standing.New(base), None))
        else if (found.empty) IO.pure(Probe({
          // Only tables of a start of ours, in the order of its statements, with nothing in any of them.
          if (found.rows || present.exists(transferNames)) Standing.Unsafe(Reason.Occupied, Some(base))
          else if (present != creation.take(present.size).toSet) Standing.Unsafe(Reason.Unlaid, Some(base))
          else Standing.Prepared(base, creation.filterNot(present))
        }, None))
        else engine.read { view =>
          val verdict = logical(view, present)
          verdict -> (verdict match {
            case Verdict.Established(_, _, _) if capture => Some(ClickHouseStrictSearchCommands.occurrence(view))
            case _ => None
          })
        }.flatMap { (verdict, occurrence) =>
          IO.blocking(inventory.identity()).map { again =>
            if (again != found.identity) Probe(Standing.Unsafe(Reason.Identity, Some(base)), None)
            else verdict match {
              case Verdict.Established(head, adopted, root) => Probe(Standing.Archive(base.copy(head = head, occurrence = Some(adopted), root = root)), occurrence)
              case Verdict.Transferred(mode) => Probe(Standing.Transfer(base, mode), None)
              case Verdict.Damaged(reason) => Probe(Standing.Unsafe(reason, Some(base)), None)
            }
          }
        }
    }

    private def agree(standing: Standing, resolution: EmbeddingResolution): IO[Unit] = IO {
      Check(resolution.source == ponygirls.retrieval.ManifestSource.Declared, "config", "a declared start needs a declared resolution")
      Check(resolution.saved == standing.saved, "conflict", "the ClickHouse start did not resolve its observed ledger")
      (standing, resolution.decision) match {
        case (Standing.Changed(_, change), _) if resolution.manifest.id == change.space => ()
        case (Standing.Changed(witness, _), _) => throw Refused(Standing.Unsafe(Reason.Identity, Some(witness)))
        case (Standing.Archive(_), Adoption.Kept(_)) => ()
        case (Standing.Archive(witness), _) => throw Refused(Standing.Unsafe(Reason.Identity, Some(witness)))
        case (_, Adoption.Adopted(_, _)) => ()
        case _ => throw DomainError("config", "a new ClickHouse archive adopts its declared identity")
      }
    }

    /** What the one block checks before it changes anything: the writer's own snapshot, not the observation. */
    private def decide(standing: Standing, resolution: EmbeddingResolution, seen: Option[ClickHouseStrictSearchCommands.Occurrence]): WriteView => Unit = view => {
      standing match {
        case Standing.Archive(witness) => logical(view, creation.toSet) match {
          case Verdict.Established(_, occurrence, root) if witness.occurrence.contains(occurrence) && witness.root == root &&
            seen.forall(_ == ClickHouseStrictSearchCommands.occurrence(view)) => ()
          case Verdict.Transferred(mode) => throw Refused(Standing.Transfer(witness, mode))
          case Verdict.Damaged(reason) => throw Refused(Standing.Unsafe(reason, Some(witness)))
          case _ => throw Refused(Standing.Unsafe(Reason.Moved, Some(witness)))
        }
        case Standing.Changed(witness, _) => transition.decide(view, witness, seen)
        case other =>
          val witness = other match {
            case Standing.New(w) => w
            case Standing.Prepared(w, _) => w
            case _ => throw DomainError("internal", "no declared block for a refused standing")
          }
          // Head 0 is a log with no row at all: no transfer row either. The ledger is read for its absence as well.
          if (view.head != 0L || ledger.current(view).nonEmpty) throw Refused(Standing.Unsafe(Reason.Moved, Some(witness)))
      }
      translated(Adoption.record(ledger.on(view), resolution.saved, resolution.decision, resolution.source, Instant.ofEpochMilli(view.stamp)))
    }

    /** The inventory and logical state again, right before the block: it must be the standing that was decided on. */
    private def unchanged(standing: Standing): IO[Unit] = observe.flatMap { now =>
      val same = (now, standing) match {
        case (Standing.Archive(a), Standing.Archive(b)) => a.identity == b.identity && a.occurrence == b.occurrence && a.root == b.root
        case (Standing.Changed(a, ac), Standing.Changed(b, bc)) => a.identity == b.identity && a.occurrence == b.occurrence && a.root == b.root && ac == bc
        case (Standing.Prepared(a, missing), Standing.New(b)) => a.identity == b.identity && missing.isEmpty
        case (Standing.Prepared(a, missing), Standing.Prepared(b, _)) => a.identity == b.identity && missing.isEmpty
        case _ => false
      }
      if (same) IO.unit else IO.raiseError(Refused(now match {
        case Standing.Prepared(w, _) => Standing.Unsafe(Reason.Moved, Some(w))
        case Standing.Archive(w) => Standing.Unsafe(Reason.Moved, Some(w))
        case Standing.Changed(w, _) => Standing.Unsafe(Reason.Moved, Some(w))
        case other => other
      }))
    }

    private def pinned(path: java.nio.file.Path, against: RootBinding): UUID => RootBinding = archive => {
      val binding = DiskImmutableBytes.reserve(path, archive)
      if (binding.device != against.device || binding.inode != against.inode) throw ByteFailure.Binding("file root was substituted after the observation")
      binding
    }
    private def selection(path: java.nio.file.Path, against: RootBinding): ClickHouseFilePlacement.Selection =
      ClickHouseFilePlacement.diskWith(pinned(path, against), DiskImmutableBytes.checkAdoptable(path, _), DiskImmutableBytes.adopt(path, _), DiskImmutableBytes.openExclusive(path, _))

    private def run(files: Option[ClickHouseFilePlacement.Selection], standing: Standing, resolution: EmbeddingResolution, seam: Seam,
        seen: Option[ClickHouseStrictSearchCommands.Occurrence] = None): IO[Ready] = {
      val native = ClickHouseStorage.withHeadWrites(engine, config, catalog, IORuntime.global, limits, UnitSeam.none, files, () => ())
      val lines = List.newBuilder[String]
      IO.blocking {
        native.startDeclared(ArchiveDeclaration.of(config, catalog), line => { lines += line; () })(decide(standing, resolution, seen))
      } *> seam.committed *> IO.blocking(files.foreach(_.activate(native))).map { _ =>
        val stranded = standing match {
          case Standing.Changed(_, change) => native.reading(ClickHouseDeclaredTransition.stranded(_, change.space))
          case _ => 0
        }
        val settled = EmbeddingLedger.Settled(resolution.decision, stranded).lines
        new Ready(native, config, catalog, lines.result() ++ (if (standing.isInstanceOf[Standing.Archive]) Nil else settled),
          engine.faulted *> IO.raiseError(ClickHouseFailure(ClickHouseFailure.Kind.Fault)))
      }
    }

    /** New and Prepared: judge the disk, make the tables, observe again, then the one block. */
    def fresh(witness: Witness, standing: Standing, resolution: EmbeddingResolution, seam: Seam): Resource[IO, Ready] = {
      val preflight: Resource[IO, Option[ClickHouseFilePlacement.Selection]] = placement match {
        case Placement.InStore => Resource.pure[IO, Option[ClickHouseFilePlacement.Selection]](None)
        case Placement.OnDisk(path) =>
          // Observation only: nothing on the disk is created or changed before the block that reserves the root commits.
          Resource.eval(IO.blocking {
            val binding = DiskImmutableBytes.reserve(path, UUID.randomUUID())
            DiskImmutableBytes.checkAdoptable(path, binding)
            binding
          }).flatMap(binding => Resource.fromAutoCloseable(IO(selection(path, binding))).map(Some(_)))
        case _: Placement.Inherited => Resource.eval(IO.raiseError(Refused(Standing.Unsafe(Reason.Placement, Some(witness)))))
      }
      for {
        _ <- Resource.eval(agree(standing, resolution))
        files <- preflight
        _ <- Resource.eval(seam.observed *> engine.createTables(tables) *> unchanged(standing) *> seam.provisioned)
        ready <- Resource.eval(run(files, standing, resolution, seam))
      } yield ready
    }

    /** A changed declaration: checked on its own, then only the tables of a new width (repeatable DDL). */
    private def provision(standing: Standing): IO[Unit] = standing match {
      case Standing.Changed(_, change) =>
        IO.blocking(transition.validate(change)) *> unchanged(standing) *> IO.unlessA(change.tables.isEmpty)(engine.createTables(tables.filter(table => change.tables.contains(table.name))))
      case _ => IO.unit
    }

    /** An established archive, or a changed declaration of one: hold its root first, then the ordinary restart. */
    def reopen(witness: Witness, standing: Standing, resolution: EmbeddingResolution, seam: Seam,
        seen: Option[ClickHouseStrictSearchCommands.Occurrence] = None): Resource[IO, Ready] = {
      val held: Resource[IO, Option[ClickHouseFilePlacement.Selection]] = (placement, witness.root) match {
        case (Placement.OnDisk(path), Some(ClickHouseFileRows.Root(binding, true))) =>
          for {
            bytes <- Resource.fromAutoCloseable(IO.blocking(DiskImmutableBytes.openExclusive(path, binding)))
            _ <- Resource.eval(IO.blocking(bytes.confirmOrdinaryRoot()))
            chosen <- Resource.fromAutoCloseable(IO(ClickHouseFilePlacement.withBytes(binding, bytes)))
          } yield Some(chosen)
        case (Placement.OnDisk(path), Some(ClickHouseFileRows.Root(binding, false))) =>
          // The reservation committed and the root is not ready: the same reservation, on the same directory.
          Resource.eval(IO.blocking(DiskImmutableBytes.checkAdoptable(path, binding))).flatMap(_ =>
            Resource.fromAutoCloseable(IO(selection(path, binding))).map(Some(_)))
        case _ => Resource.pure[IO, Option[ClickHouseFilePlacement.Selection]](None)
      }
      for {
        _ <- Resource.eval(agree(standing, resolution))
        files <- held
        _ <- Resource.eval(seam.observed *> provision(standing) *> unchanged(standing) *> seam.provisioned)
        ready <- Resource.eval(run(files, standing, resolution, seam, seen))
      } yield ready
    }
  }
}
