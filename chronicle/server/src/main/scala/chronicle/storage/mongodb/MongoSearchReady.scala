package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.{Check, Config, IndexProfileCatalog}
import chronicle.storage.files.{DiskImmutableBytes, RootBinding}
import java.nio.file.Path
import ponygirls.mongodb.{MongoEndpoint, MongoInventory, MongoLimits, MongoStore, ReadUnit}
import ponygirls.retrieval.mongodb.MongoRetrieval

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
    runtimeAt(endpoint, runtime).use(store => IO.blocking(MongoSearchStartup.saved(store)))

  private def runtimeAt(endpoint: MongoEndpoint, runtime: MongoLimits): Resource[IO, MongoStore] =
    Resource.fromAutoCloseable(IO.blocking(MongoStore.open(endpoint, runtime, "chronicle-search-ready")))

  def start(settings: Settings, resolved: MongoSearchStartup.Resolved, report: String => Unit): Resource[IO, MongoSearchReady] =
    startWith(settings, resolved, report, IO.unit, UnitSeam.none)

  private[mongodb] def startWith(settings: Settings, resolved: MongoSearchStartup.Resolved, report: String => Unit,
      afterReservation: IO[Unit], seam: UnitSeam): Resource[IO, MongoSearchReady] =
    runtimeAt(settings.endpoint, settings.runtime).flatMap { store =>
      val files: Resource[IO, MongoFilePlacement] = settings.placement match {
        case Placement.Native => Resource.pure[IO, MongoFilePlacement](MongoFilePlacement.Native)
        case Placement.Disk(path) =>
          Resource.eval(IO.blocking(reserve(settings, store, path, resolved))).flatMap { plan =>
            val adopt = if (plan.pending) afterReservation *> IO.blocking {
              val pending = store.read { unit =>
                MongoSearchStartup.requireBareOn(unit)
                MongoFilePlacement.requirePlacement(unit, Some(plan.binding))
                !MongoSearchStartup.installed(unit, Some(plan.binding))
              }
              if (pending) DiskImmutableBytes.adopt(path, plan.binding)
            } else IO.unit
            Resource.eval(adopt) *> disk(path, plan.binding, settings.limits)
          }
      }
      files.evalMap { placement => IO.blocking {
        val entry = MongoSearchStartup.on(store, settings.endpoint, settings.config, settings.limits, seam, placement)
        new MongoSearchReady(entry, resolved, entry.start(resolved, report))
      }}
    }

  def reopen(settings: Settings, resolved: MongoSearchStartup.Resolved): Resource[IO, MongoSearchReady] =
    runtimeAt(settings.endpoint, settings.runtime).flatMap { store =>
      val catalog = IndexProfileCatalog.current(settings.config)
      val files: Resource[IO, MongoFilePlacement] = Resource.eval(IO.blocking {
        val selected = store.read { unit =>
          MongoTransferJournal.guard(unit)
          Layout.require(unit)
          val choice = settings.placement match {
            case Placement.Native => None
            case Placement.Disk(path) =>
              val root = MongoFilePlacement.binding(unit)
                .getOrElse(MongoFilePlacement.invalidSelection())
              Some(path -> root)
          }
          MongoSearchStartup.reopenOn(unit, resolved, catalog, choice.map(_._2))
          choice
        }
        val observed = inventory(settings)
        Catalogue.requireBare(observed)
        requireJoinedCollections(observed)
        selected.foreach { (_, binding) =>
          Catalogue.requireExternal(observed)
          requireArchive(observed, binding)
        }
        selected
      }).flatMap {
        case None => Resource.pure[IO, MongoFilePlacement](MongoFilePlacement.Native)
        case Some((path, root)) => disk(path, root, settings.limits)
      }
      files.evalMap { placement => IO.blocking {
        val entry = MongoSearchStartup.on(store, settings.endpoint, settings.config, settings.limits, UnitSeam.none, placement)
        new MongoSearchReady(entry, resolved, entry.reopen(resolved))
      }}
    }

  private final case class DiskPlan(binding: RootBinding, pending: Boolean)

  private def reserve(settings: Settings, store: MongoStore, path: Path, resolved: MongoSearchStartup.Resolved): DiskPlan = {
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
        val selected = DiskImmutableBytes.reserve(path, archive)
        Catalogue.ensureExternal(store.direct)
        store.write { unit =>
          // Recheck the side effects that can win while preparing the catalogue. Never replace a reservation.
          MongoFilePlacement.requireSelection(plan(unit).isEmpty)
          val rows = MongoFilePlacement.bindingRows
          unit.admit(1L, rows.entries.toLong)
          rows.in(unit).insert(MongoFilePlacement.bindingRow(selected))
        }
        DiskPlan(selected, pending = true)
    }
  }

  // The ordinary opener takes a shared service lock, confirms the marker and device/inode, and refuses stamp links.
  // The checked transfer opener requires separate successor authority that this entrance does not have.
  private def disk(path: Path, root: RootBinding, limits: Limits): Resource[IO, MongoFilePlacement] =
    Resource.fromAutoCloseable(IO.blocking(DiskImmutableBytes.open(path, root)))
      .map(bytes => new MongoFilePlacement.External(root, bytes, limits))

  private def inventory(settings: Settings): MongoInventory.Database = MongoInventory.read(settings.endpoint, settings.runtime)
  private def requireArchive(observed: MongoInventory.Database, root: RootBinding): Unit =
    MongoFilePlacement.requireSelection(observed.runtime.flatMap(_.uuid).contains(root.archive))

  private def requireJoinedCollections(observed: MongoInventory.Database): Unit = {
    val checked = Vector(MongoPiecesJournalDocs.collection.name, MongoPiecesSweepNotices.collection.name) ++ MongoRetrieval.Collections.map(_._1)
    val present = observed.objects.iterator.filter(obj => obj.kind == "collection" && obj.uuid.nonEmpty && !obj.options.containsKey("collation"))
      .map(_.name).toSet
    Check(checked.forall(present), "migration-required", "MongoDB joined search catalogue is incomplete")
  }
}
