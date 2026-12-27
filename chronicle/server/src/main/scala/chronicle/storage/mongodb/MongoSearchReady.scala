package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.{Config, IndexProfileCatalog}
import chronicle.storage.files.{DiskImmutableBytes, RootBinding}
import java.nio.file.Path
import java.util.UUID
import ponygirls.mongodb.{MongoEndpoint, MongoInventory, MongoLimits, MongoStore, ReadUnit}

/** Dark resource, not a store selector. Installation and strict reopen deliberately have separate entrances. */
private[chronicle] final class MongoSearchReady private (private[mongodb] val startup: MongoSearchStartup,
    private val resolution: MongoSearchStartup.Resolved, val witness: MongoSearchStartup.Witness,
    refusals: PartialFunction[Throwable, Throwable]) {
  val storage: MongoStorage = startup.storage

  /** The check of THIS acquisition, returning the witness it holds: every deciding read and write of a strict walk is judged by it
    * ([[MongoStrictCheck]]), on the actual snapshot or writer of the unit. What the acquisition's own placement authority refuses
    * (its `Refused`, typed) is told by [[MongoSelectedFailures]]'s code where the acquisition declared it; every other failure of the
    * read passes as it is raised. It writes nothing. */
  private[mongodb] val check: MongoStrictCheck = new MongoStrictCheck(resolution, unit =>
    try startup.confirm(unit, resolution) catch { case error if refusals.isDefinedAt(error) => throw refusals(error) })

  private[mongodb] def confirm(unit: ReadUnit): Unit = { check(unit); () }
}

/** The acquired check of a strict walk: a unit is judged by what its acquisition holds (the kept occurrence of the embedding ledger,
  * the installation receipt, the rules and the placement authority of the handle it was acquired on), and the witness of that
  * occurrence is returned. It carries the resolution the occurrence is named by. A path, a root that may be absent or a flag that
  * something was checked once is none of this: only [[MongoSearchReady.check]] of an acquisition makes one for a command, and
  * [[MongoStrictCheck.direct]] is the fixtures' own (a walk built directly over a storage that a case opened itself). */
private[mongodb] final class MongoStrictCheck private[mongodb] (val resolution: MongoSearchStartup.Resolved,
    judge: ReadUnit => MongoSearchStartup.Witness) {
  def apply(unit: ReadUnit): MongoSearchStartup.Witness = judge(unit)
}

private[mongodb] object MongoStrictCheck {
  /** FIXTURES ONLY: the check of a walk that a case builds directly over `storage`, as the walks judged a unit before they carried one
    * (the joined reopen for the root of the storage's own bytes). No command constructs a walk through this. */
  def direct(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved): MongoStrictCheck =
    new MongoStrictCheck(resolution, unit => MongoSearchStartup.reopenOn(unit, resolution, catalog, MongoFilePlacement.rootOf(storage.files)))
}

private[chronicle] object MongoSearchReady {
  enum Placement {
    case Native
    case Disk(path: Path)
  }
  final case class Settings(endpoint: MongoEndpoint, config: Config, runtime: MongoLimits, limits: Limits, placement: Placement) {
    require(limits.unit == UnitBounds(runtime.unitDocuments, runtime.unitIndexEntries),
      "joined search requires matching Chronicle and MongoDB runtime unit bounds")
  }

  /** Release the observation client before resolving the embedding identity. The result retains its exact ordinal. */
  def saved(endpoint: MongoEndpoint, runtime: MongoLimits): IO[MongoSearchStartup.Saved] =
    Resource.fromAutoCloseable(IO.blocking(MongoStore.open(endpoint, runtime, "chronicle-search-observe")))
      .use(store => IO.blocking(MongoSearchStartup.saved(store)))

  private[mongodb] final case class DiskAccess(reserve: (Path, UUID) => RootBinding, checkAdoptable: (Path, RootBinding) => Unit,
      adopt: (Path, RootBinding) => Unit, open: (Path, RootBinding) => DiskImmutableBytes)

  private[mongodb] object DiskAccess {
    val confined = new DiskAccess(DiskImmutableBytes.reserve, DiskImmutableBytes.checkAdoptable,
      DiskImmutableBytes.adopt, DiskImmutableBytes.open)
  }

  private def runtimeAt(endpoint: MongoEndpoint, runtime: MongoLimits): Resource[IO, MongoStore] =
    Resource.fromAutoCloseable(IO.blocking(MongoStore.open(endpoint, runtime, "chronicle-search-ready")))

  def start(settings: Settings, resolved: MongoSearchStartup.Resolved, report: String => Unit): Resource[IO, MongoSearchReady] =
    startWith(settings, resolved, report, IO.unit, UnitSeam.none, DiskAccess.confined)

  private[mongodb] def startWith(settings: Settings, resolved: MongoSearchStartup.Resolved, report: String => Unit,
      afterReservation: IO[Unit], seam: UnitSeam, access: DiskAccess): Resource[IO, MongoSearchReady] =
    runtimeAt(settings.endpoint, settings.runtime).flatMap { store =>
      val files = settings.placement match {
        case Placement.Native => native
        case Placement.Disk(path) =>
          Resource.eval(IO.blocking(reserve(settings, store, path, resolved, access))).flatMap { plan =>
            val adopt = if (plan.pending) afterReservation *> IO.blocking {
              val pending = store.read { unit =>
                MongoSearchStartup.requireBareOn(unit)
                MongoFilePlacement.requirePlacement(unit, Some(plan.binding))
                !MongoSearchStartup.installed(unit, Some(plan.binding))
              }
              if (pending) access.adopt(path, plan.binding)
            } else IO.unit
            Resource.eval(adopt).flatMap(_ => disk(path, plan.binding, settings.limits, access))
          }
      }
      deliver(files, store, settings, seam, resolved)(_.start(resolved, report))
    }

  /** The handle that a joined start the caller ran itself (the declared bootstrap's) delivers; the store stays the caller's. */
  private[mongodb] def delivered(startup: MongoSearchStartup, resolved: MongoSearchStartup.Resolved,
      witness: MongoSearchStartup.Witness): MongoSearchReady = new MongoSearchReady(startup, resolved, witness, PartialFunction.empty)

  /** The handle of a strict acquisition whose placement authority is the one it derived (the directory import's): `refusals` tells
    * what that authority refuses inside a unit, by the launcher's typed answer. */
  private[mongodb] def acquired(startup: MongoSearchStartup, resolved: MongoSearchStartup.Resolved, witness: MongoSearchStartup.Witness,
      refusals: PartialFunction[Throwable, Throwable]): MongoSearchReady = new MongoSearchReady(startup, resolved, witness, refusals)

  def reopen(settings: Settings, resolved: MongoSearchStartup.Resolved): Resource[IO, MongoSearchReady] =
    reopenWith(settings, resolved, DiskAccess.confined)

  private[mongodb] def reopenWith(settings: Settings, resolved: MongoSearchStartup.Resolved,
      access: DiskAccess): Resource[IO, MongoSearchReady] =
    runtimeAt(settings.endpoint, settings.runtime).flatMap { store =>
      val files = settings.placement match {
        case Placement.Native => native
        case Placement.Disk(path) =>
          Resource.eval(IO.blocking {
            val catalog = IndexProfileCatalog.current(settings.config)
            val binding = store.read { unit =>
              MongoTransferJournal.guard(unit)
              Layout.require(unit)
              // No binding row: what the native reading asks of this store comes first (it refuses an archive no serving installed,
              // as under a native selection); an archive that lives in the store is what the directory selection does not match.
              val root = MongoFilePlacement.binding(unit).getOrElse {
                val _ = MongoSearchStartup.reopenOn(unit, resolved, catalog, None)
                MongoFilePlacement.invalidSelection()
              }
              MongoSearchStartup.reopenOn(unit, resolved, catalog, Some(root))
              root
            }
            val observed = inventory(settings)
            Catalogue.requireBare(observed)
            Catalogue.requireExternal(observed)
            requireArchive(observed, binding)
            binding
          }).flatMap(root => disk(path, root, settings.limits, access))
      }
      deliver(files, store, settings, UnitSeam.none, resolved)(_.reopen(resolved))
    }

  private final case class HeldFiles(placement: MongoFilePlacement, confirm: () => Unit)

  private def deliver(files: Resource[IO, HeldFiles], store: MongoStore, settings: Settings, seam: UnitSeam,
      resolved: MongoSearchStartup.Resolved)(enter: MongoSearchStartup => MongoSearchStartup.Witness): Resource[IO, MongoSearchReady] =
    files.evalMap { held => IO.blocking {
      val entry = MongoSearchStartup.on(store, settings.endpoint, settings.config, settings.limits, seam, held.placement)
      val witness = enter(entry)
      held.confirm()
      new MongoSearchReady(entry, resolved, witness, PartialFunction.empty)
    }}

  private def native: Resource[IO, HeldFiles] = Resource.pure(HeldFiles(MongoFilePlacement.Native, () => ()))

  private final case class DiskPlan(binding: RootBinding, pending: Boolean)

  private def reserve(settings: Settings, store: MongoStore, path: Path, resolved: MongoSearchStartup.Resolved,
      access: DiskAccess): DiskPlan = {
    store.read(MongoSearchStartup.requireBareOn)
    // The start of an archive that is laid out: as the joined start it leads to (LifecyclePorts.startJoined).
    Catalogue.ensureAdded(store.direct)
    val observed = inventory(settings)
    Catalogue.requireBare(observed)
    val archive = observed.runtime.flatMap(_.uuid).getOrElse(MongoFilePlacement.invalidSelection())
    val profile = IndexProfileCatalog.current(settings.config).preferred
    def plan(unit: ReadUnit): Option[DiskPlan] = {
      MongoSearchStartup.requireBareOn(unit)
      MongoSearchStartup.requireCurrentDecision(unit, resolved, profile)
      MongoFilePlacement.binding(unit) match {
        case Some(binding) =>
          MongoFilePlacement.requireSelection(binding.archive == archive)
          MongoFilePlacement.requirePlacement(unit, Some(binding))
          val pending = !MongoSearchStartup.installed(unit, Some(binding))
          if (pending) MongoFilePlacement.requireFreshDisk(unit, reserved = true)
          Some(DiskPlan(binding, pending))
        case None =>
          MongoFilePlacement.requireSelection(!MongoSearchStartup.installed(unit, None))
          MongoFilePlacement.requireFreshDisk(unit, reserved = false)
          None
      }
    }
    store.read(plan) match {
      case Some(held) => Catalogue.requireExternal(observed); held
      case None =>
        val selected = access.reserve(path, archive)
        access.checkAdoptable(path, selected)
        Catalogue.ensureExternal(store.direct)
        store.write { unit =>
          // Recheck the side effects that can win while preparing the catalogue. Never replace a reservation.
          MongoFilePlacement.requireSelection(plan(unit).isEmpty)
          // MongoDB does not expose collection UUIDs inside transactions. Compare the physical observation
          // with the deciding snapshot's head, which the reservation write itself must fence at commit.
          val head = unit.head
          val deciding = inventory(settings)
          Catalogue.requireBare(deciding)
          Catalogue.requireExternal(deciding)
          requireArchive(deciding, selected)
          MongoFilePlacement.requireSelection(deciding.exactHead(head))
          val rows = MongoFilePlacement.bindingRows
          unit.admit(1L, rows.entries.toLong)
          rows.in(unit).insert(MongoFilePlacement.bindingRow(selected))
        }
        DiskPlan(selected, pending = true)
    }
  }

  // The ordinary opener takes a shared service lock, confirms the marker and device/inode, and refuses stamp links.
  // The checked transfer opener requires separate successor authority that this entrance does not have.
  private def disk(path: Path, root: RootBinding, limits: Limits, access: DiskAccess): Resource[IO, HeldFiles] =
    Resource.fromAutoCloseable(IO.blocking(access.open(path, root)))
      .map(bytes => HeldFiles(new MongoFilePlacement.External(root, bytes, limits), () => bytes.confirmOrdinaryRoot()))

  private def inventory(settings: Settings): MongoInventory.Database = MongoInventory.read(settings.endpoint, settings.runtime)
  private def requireArchive(observed: MongoInventory.Database, root: RootBinding): Unit =
    MongoFilePlacement.requireSelection(observed.runtime.flatMap(_.uuid).contains(root.archive))
}
