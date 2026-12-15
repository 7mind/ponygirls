package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.monadError.*
import chronicle.{ArchiveLifecycle, EmbeddingResolution, IndexProfileCatalog}
import chronicle.storage.transfer.Manifest.Bounds
import ponygirls.mongodb.{MongoEndpoint, MongoLimits, MongoStore}
import ponygirls.retrieval.AdoptedManifest
import scala.util.control.NonFatal

/** The launcher's join to the checked start of a completed Store import ([[MongoImportedStoreStart]]). Dark: no registration,
  * no selector. It decides nothing about PostgreSQL: it never retires, thaws or reads the source, and a handle it lends is
  * permission to serve one occurrence of this database.
  *
  * '''One observation, one route.''' [[observe]] reads the database once on one client, closed before the embedding identity
  * is resolved: what the transfer's guard and control document say selects the ordinary route (no transfer rows: the saved
  * adoption, exactly as the ordinary observation reads it) or the imported route (a Complete control document: the checked
  * start's own probe). A standing that is neither is the ordinary observation's refusal (`transfer-reserved`), and what the
  * probe refuses is typed ([[MongoSelectedFailures]]). The route is never changed afterwards: no refusal of the imported
  * route is retried as an ordinary start, on a replaced database or otherwise, and the probe the observation took is the one
  * every later step proves; no replacement probe is fetched to make a stale call succeed.
  *
  * '''Inspection and activation are different acts.''' The checked handle ([[inspect]]) writes nothing and, for an import that
  * no serving start has installed, has no installation (`installed` empty). [[serve]] is the one activation: on the checked
  * handle only, it reads the occurrence again, makes the collections of the release's catalogue that the import left absent
  * (the guarded lifecycle requires a bare catalogue before joined preparation), reads it again, and installs the joined
  * rules, the registry's remainder and the receipt in the lifecycle's own unit (`MongoSearchStartup.installing`). A handle that
  * already holds the receipt is lent with the one write an ordinary start makes on every launch, the queue's repair ([[repair]]:
  * job rows, and none where the queue needs none). [[strict]] only inspects: it consumes the checked resource, never
  * activates it and never opens another store beside it; an import without a receipt is refused `migration-required` and nothing
  * is written. */
private[mongodb] object MongoSelectedImported {
  /** What the one observation found. */
  enum Route {
    case Ordinary(saved: MongoSearchStartup.Saved)
    case Imported(probed: MongoImportedStoreStart.Probe)

    def adoption: Option[AdoptedManifest] = this match {
      case Ordinary(saved) => saved.adoption
      case Imported(probed) => Some(probed.adoption)
    }
  }

  def observe(endpoint: MongoEndpoint, runtime: MongoLimits): IO[Route] =
    MongoStore.resource(endpoint, runtime, "chronicle-search-observe").use { store =>
      IO.blocking(store.read { unit =>
        // The ordinary observation's own checks come first: a reserved, verified or disabled transfer is refused as before.
        MongoTransferJournal.guard(unit)
        val imported = try MongoTransferJournal.current(unit).nonEmpty catch {
          case error if MongoSelectedFailures.damaged.isDefinedAt(error) => throw MongoSelectedFailures.damaged(error)
        }
        if (imported) None
        else {
          Layout.held(unit).foreach(Layout.admit)
          Some(MongoSearchStartup.savedOn(unit))
        }
      })
    }.flatMap[Route] {
      case Some(saved) => IO.pure(Route.Ordinary(saved))
      case None => MongoImportedStoreStart.probe(endpoint, runtime).map[Route](Route.Imported(_)).adaptError { case NonFatal(error) => MongoSelectedFailures.started(error) }
    }

  /** The checked handle, read-only: the start's own acquisition under the command's bounds. */
  def inspect(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: MongoImportedStoreStart.Probe,
      reader: MongoImportedStoreStart.Reader): Resource[IO, MongoImportedStoreStart.Ready] =
    MongoImportedStoreStart.start(settings, resolution, probed, Bounds.Production, reader)
      .adaptError { case NonFatal(error) => MongoSelectedFailures.started(error) }

  /** The serving handle: the checked one, activated when it holds no installation. The store stays the resource's. */
  def serve(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: MongoImportedStoreStart.Probe,
      reader: MongoImportedStoreStart.Reader, report: String => Unit): Resource[IO, MongoSearchReady] =
    inspect(settings, resolution, probed, reader).evalMap { ready =>
      IO.blocking {
        // An activation is the joined start, which repairs the queue as its last act; a handle already installed gets the same
        // repair that an ordinary archive's start makes on every launch (reused, not repeated here).
        val witness = ready.installed match {
          case Some(held) => repair(ready.startup, report); held
          case None => activate(settings, probed, ready, report)
        }
        MongoSearchReady.delivered(ready.startup, ready.resolved, witness)
      }.adaptError { case NonFatal(error) => MongoSelectedFailures.started(error) }
    }

  /** The start-time repair of the job queue that the ordinary start makes on every launch (`LifecyclePorts.finishStart`): the same
    * code path (`startJobs`), at the store's clock, and its one report line. Job rows only: unfinished jobs of older revisions are
    * ended and missing claim-order values are filled; nothing else of the store and nothing of a directory is written, and a queue
    * that needs no repair is not written at all. */
  private[mongodb] def repair(startup: MongoSearchStartup, report: String => Unit): Unit = {
    val storage = startup.storage
    val (at, changed) = storage.reading(unit => unit.now -> SpaceChanges.latest(unit))
    report(ArchiveLifecycle.startFillLine(storage.startJobs(at)))
    // The ordinary start reports the latest embedding-space change on every launch, after its fill line.
    changed.foreach(record => report(record.line))
  }

  /** The handle of a strict command: the checked one, installed already, or a refusal; nothing is written either way. */
  def strict(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: MongoImportedStoreStart.Probe,
      reader: MongoImportedStoreStart.Reader): Resource[IO, MongoSearchReady] =
    inspect(settings, resolution, probed, reader).evalMap { ready =>
      ready.installed match {
        case Some(witness) => IO.pure(MongoSearchReady.delivered(ready.startup, ready.resolved, witness))
        case None => IO.raiseError(MongoSelectedFailures.inactive)
      }
    }

  /** The first serving's writes, decided on what is read again: the occurrence is the probed one and the serving state is as the
    * checked handle reported it (no receipt, the same unbound rules), before the catalogue is completed and again before the
    * installation unit. The unit itself refuses a transfer standing that is not Complete and a ledger that moved. */
  private def activate(settings: MongoSearchReady.Settings, probed: MongoImportedStoreStart.Probe, ready: MongoImportedStoreStart.Ready,
      report: String => Unit): MongoSearchStartup.Witness = {
    val wanted = MongoImportedStoreEvidence.Wanted(IndexProfileCatalog.current(settings.config), ready.resolved)
    def reconfirm(): Unit = {
      val again = MongoImportedStoreEvidence.read(ready.startup.held, settings.endpoint, Some(wanted))
      val serving = again.serving.get
      if (again.completion != probed.occurrence.facts || serving.installed != ready.installed ||
          serving.rules.collect { case (namespace, false) => namespace } != ready.unbound)
        throw MongoImportedStoreStart.Refused(MongoImportedStoreStart.Reason.Moved, "the completed import changed before its activation")
    }
    ready.startup.activate(ready.resolved, () => reconfirm(), report)
  }
}
