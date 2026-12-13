package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.{Config, DomainError}
import java.nio.file.Path
import ponygirls.mongodb.{MongoEndpoint, MongoLimits, MongoStore, ReadUnit}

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
  final case class Settings(endpoint: MongoEndpoint, config: Config, runtime: MongoLimits, limits: Limits, placement: Placement)

  /** Release the observation client before resolving the embedding identity. The result retains its exact ordinal. */
  def saved(endpoint: MongoEndpoint, runtime: MongoLimits): IO[MongoSearchStartup.Saved] =
    Resource.fromAutoCloseable(IO.blocking(MongoStore.open(endpoint, runtime, "chronicle-search-observe")))
      .use(store => IO.blocking(MongoSearchStartup.saved(store)))

  private def open(settings: Settings): Resource[IO, MongoSearchStartup] = settings.placement match {
    case Placement.Native =>
      Resource.fromAutoCloseable(IO.blocking(MongoSearchStartup.open(settings.endpoint, settings.config, settings.runtime, settings.limits)))
    case Placement.Disk(_) =>
      Resource.eval(IO.raiseError(DomainError("file-placement", "MongoDB search readiness does not open filesystem archives")))
  }

  def start(settings: Settings, resolved: MongoSearchStartup.Resolved, report: String => Unit): Resource[IO, MongoSearchReady] =
    open(settings).evalMap(entry => IO.blocking(new MongoSearchReady(entry, resolved, entry.start(resolved, report))))

  def reopen(settings: Settings, resolved: MongoSearchStartup.Resolved): Resource[IO, MongoSearchReady] =
    open(settings).evalMap(entry => IO.blocking(new MongoSearchReady(entry, resolved, entry.reopen(resolved))))
}
