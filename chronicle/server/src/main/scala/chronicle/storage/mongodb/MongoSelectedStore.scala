package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import chronicle.*
import chronicle.plugins.StoreLaunch
import java.time.Clock
import ponygirls.mongodb.MongoLimits
import scala.collection.mutable.ListBuffer

/** The one joined archive acquired by the selected process. The module derives its ports from this handle only. */
private[chronicle] final class MongoSelectedStore private (ready: MongoSearchReady) {
  val storage: MongoStorage = ready.storage

  def search(settings: SearchDoor.SharedIndex, clock: Clock): SearchIndex = storage.manifestSearch(settings.within, clock)
  def archiveIndex(config: Config, settings: SearchDoor.SharedIndex, clock: Clock): ArchiveIndex =
    ManifestArchiveMongoDoor(storage, config, ready.startup.catalog.preferred, settings, clock)
}

private[chronicle] object MongoSelectedStore {
  private enum Verification {
    case Ordinary(pieces: Boolean)
    case Held
  }

  private def operation(command: StoreLaunch.Command): Verification = command match {
    case StoreLaunch.Command("search-verify", Nil) => Verification.Ordinary(false)
    case StoreLaunch.Command("search-verify", List("pieces")) => Verification.Ordinary(true)
    case StoreLaunch.Command("search-verify-held", Nil) => Verification.Held
    case StoreLaunch.Command("search-verify" | "search-verify-held", _) =>
      throw DomainError("invalid", "invalid verification arguments")
    case _ => throw new NotBuilt("the selected MongoDB command", None)
  }

  def launch(selected: NativeStoreSettings): StoreLaunch = selected match {
    case NativeStoreSettings.Mongo(endpoint, startWait, placement) =>
      val runtime = MongoLimits.production
      val probe = runtime.copy(selection = startWait, connect = runtime.connect.min(startWait))
      val bytes = placement match {
        case NativeStoreSettings.Placement.InStore => MongoSearchReady.Placement.Native
        case NativeStoreSettings.Placement.OnDisk(root) => MongoSearchReady.Placement.Disk(root)
      }
      def settings(config: Config) = MongoSearchReady.Settings(endpoint, config, runtime, Limits.production, bytes)
      val observe = MongoSearchReady.saved(endpoint, probe).map { saved =>
        new StoreLaunch.Observation(saved.adoption, resolution => {
          val resolved = saved.resolve(resolution)
          new StoreLaunch.Open(
            (config, _) => serving(settings(config), resolved),
            (config, command, report) => {
              val verify = operation(command)
              val commands = new MongoSearchCommands(settings(config), resolved)
              Resource.pure(verify match {
                case Verification.Ordinary(pieces) =>
                  IO(report("search-verify scope=ordinary")) *> SearchVerify.reporting(report)(commands.verify(pieces, _))
                case Verification.Held => commands.verifyHeld(finding => report(s"search-verify-held $finding"))
              })
            })
        })
      }
      new StoreLaunch(Resource.pure(observe), command => IO { operation(command); () })
    case _ => throw DomainError("config", "the MongoDB module requires MongoDB settings")
  }

  private def serving(settings: MongoSearchReady.Settings, resolved: MongoSearchStartup.Resolved): StoreLaunch.Serving[MongoSelectedStore] =
    new StoreLaunch.Serving(Resource.suspend(IO {
      val lines = ListBuffer.empty[String]
      MongoSearchReady.start(settings, resolved, line => { lines += line; () }).map { ready =>
        // MongoDB reports failures per operation; its runtime has no fatal process signal.
        new StoreLaunch.Started(new MongoSelectedStore(ready), lines.toList, IO.never)
      }
    }))
}
