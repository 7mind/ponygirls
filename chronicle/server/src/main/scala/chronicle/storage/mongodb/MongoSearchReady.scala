package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.{Config, IndexProfileCatalog}
import chronicle.storage.files.{DiskImmutableBytes, RootBinding}
import java.nio.file.Path
import java.util.UUID
import ponygirls.mongodb.{MongoEndpoint, MongoInventory, MongoLimits, MongoStore, ReadUnit}

/** Dark resource, not a store selector. Installation and strict reopen deliberately have separate entrances. */
private[chronicle] final class MongoSearchReady private (private[mongodb] val startup: MongoSearchStartup,
    private val resolution: MongoSearchStartup.Resolved, val witness: MongoSearchStartup.Witness) {
  val storage: MongoStorage = startup.storage

  private[mongodb] def confirm(unit: ReadUnit): Unit = { startup.confirm(unit, resolution); () }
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
      witness: MongoSearchStartup.Witness): MongoSearchReady = new MongoSearchReady(startup, resolved, witness)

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
              val root = MongoFilePlacement.binding(unit).getOrElse(MongoFilePlacement.invalidSelection())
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
      new MongoSearchReady(entry, resolved, witness)
    }}

  private def native: Resource[IO, HeldFiles] = Resource.pure(HeldFiles(MongoFilePlacement.Native, () => ()))

  private final case class DiskPlan(binding: RootBinding, pending: Boolean)

  private def reserve(settings: Settings, store: MongoStore, path: Path, resolved: MongoSearchStartup.Resolved,
      access: DiskAccess): DiskPlan = {
    store.read(MongoSearchStartup.requireBareOn)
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
