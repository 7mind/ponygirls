package chronicle.storage.mongodb

import cats.effect.{IO, Resource}
import cats.syntax.monadError.*
import chronicle.*
import chronicle.plugins.StoreLaunch
import chronicle.storage.files.{DiskImmutableBytes, RootBinding}
import chronicle.storage.transfer.Manifest.Bounds
import java.time.Clock
import java.util.UUID
import ponygirls.mongodb.MongoLimits
import ponygirls.retrieval.ManifestSource
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.FiniteDuration
import scala.util.Try
import scala.util.control.NonFatal

/** The one joined archive acquired by the selected process. The module derives its ports from this handle only. */
private[chronicle] final class MongoSelectedStore private[mongodb] (val storage: MongoStorage, catalog: IndexProfileCatalog) {
  private[mongodb] def this(ready: MongoSearchReady) = this(ready.storage, ready.startup.catalog)

  def search(settings: SearchDoor.SharedIndex, clock: Clock): SearchIndex = storage.manifestSearch(settings.within, clock)
  def archiveIndex(config: Config, settings: SearchDoor.SharedIndex, clock: Clock): ArchiveIndex =
    ManifestArchiveMongoDoor(storage, config, catalog.preferred, settings, clock)
}

private[chronicle] object MongoSelectedStore {
  private enum Verification {
    case Ordinary(pieces: Boolean)
    case Held
    case Fill(pace: FiniteDuration)
  }

  private def operation(command: StoreLaunch.Command): Verification = command match {
    case StoreLaunch.Command("search-verify", Nil) => Verification.Ordinary(false)
    case StoreLaunch.Command("search-verify", List("pieces")) => Verification.Ordinary(true)
    case StoreLaunch.Command("search-verify-held", Nil) => Verification.Held
    // The pace is judged here, before readiness, identity or any database work.
    case StoreLaunch.Command("search-fill", arguments) => Verification.Fill(SearchFill.pace(arguments))
    case StoreLaunch.Command("search-verify" | "search-verify-held", _) =>
      throw DomainError("invalid", "invalid verification arguments")
    case _ => throw new NotBuilt("the selected MongoDB command", None)
  }

  private val Redacted = "<noncanonical>"

  /** One held finding as one line: its types, and a session address only where it is a canonical UUID. Stored text
    * (a source, a cursor) that is not canonical, and every code that is not a plain token, is printed as a marker. */
  private[mongodb] def render(finding: HeldSearchVerify.Finding): String = {
    import HeldSearchVerify.{Address, Failure, Result}
    def session(raw: String): String = Try(UUID.fromString(raw)).toOption.filter(_.toString == raw).fold(Redacted)(_.toString)
    def token(raw: String): String = if (raw.matches("[a-z0-9][a-z0-9_-]{0,63}")) raw else Redacted
    def option[A](value: Option[A])(show: A => String): String = value.fold("-")(show)
    val where = finding.address match {
      case Address.Sources(after) => s"sources after=${option(after)(_.toString)}"
      case Address.Manifest(after) => s"manifest after=${option(after)(session)}"
      case Address.Inventories(heads, installed) => s"inventories source=$heads installed=$installed"
      case Address.Publication(id, slot, count) =>
        s"publication session=${session(id)} slot=${option(slot)(_.toString)} count=${option(count)(_.toString)}"
    }
    def failure(value: Failure): String = value match {
      case Failure.Port(code, reason) => s"Port(code=${token(code)} reason=${option(reason)(_.toString)})"
      case Failure.Store(kind) => s"Store($kind)"
      case Failure.Domain(code) => s"Domain(code=${token(code)})"
      case other => other.toString
    }
    val result = finding.result match {
      case Result.OrdinaryOmission(reason) => s"OrdinaryOmission($reason)"
      case Result.HeldOmission(reason) => s"HeldOmission($reason)"
      case Result.Legacy(reason) => s"Legacy($reason)"
      case Result.Unproved(step, because) => s"Unproved(step=$step failure=${failure(because)})"
      case other => other.toString
    }
    s"search-verify-held $result $where"
  }

  /** The launch without a stopped-store authority: `collect-store` is refused typed (`collection-unavailable`) at admission,
    * before readiness, identity or any database access, and again, without any, at the strict action. */
  def launch(selected: NativeStoreSettings): StoreLaunch = launching(selected, None, MongoTransfer.over)

  /** The launch whose process holds `offline`, the provider of stopped-store authority that `collect-store` requires. There is
    * no default provider: only a caller that names one reaches the collection control. */
  def launchCollecting(selected: NativeStoreSettings, offline: MongoCollectionControl.Offline): StoreLaunch =
    launching(selected, Some(offline), MongoTransfer.over)

  /** The launch over a reader that the caller names: the composition the checked start of a completed import builds over the store
    * it identified. The two entrances above name the product's own (`MongoTransfer.over`). */
  private[mongodb] def launchOver(selected: NativeStoreSettings, offline: Option[MongoCollectionControl.Offline],
      reader: MongoImportedStoreStart.Reader): StoreLaunch = launching(selected, offline, reader)

  /** The dark entrance that STARTS a completed import whose upload bytes lie in the directory the transfer inherited
    * ([[MongoImportedFilesStart]]). It is NOT [[launch]] with a disk placement: the existing entrances refuse such an import. Every
    * argument is REQUIRED and decided by the caller:
    *  - `selected`: the MongoDB endpoint with the directory (`NativeStoreSettings.Placement.OnDisk`);
    *  - `pin`: the ENTIRE root binding the operator selected, independently of the database, the marker and the header;
    *  - `bounds`: the bounds the import's run was made under.
    * The trusted configuration arrives, as for every launch, when the observation's continuation is served or a strict command is run.
    * The strict commands (`search-fill`, `search-verify`, `search-verify pieces`, `search-verify-held`) of a stopped store are answered over
    * the SAME checked acquisition ([[MongoImportedFilesStrict]]: the directory's lease, then the checked start under it, installed already
    * or `migration-required`), once for every walk, without serving, repairing or adopting; a bad pace and invalid verification arguments
    * keep their codes at admission, before the database is read. `collect-store` is answered as on every launch that has no stopped-store
    * authority provider: `invalid` for arguments, otherwise `collection-unavailable`, at admission and again at the action. */
  private[mongodb] def launchImportedFiles(selected: NativeStoreSettings, pin: RootBinding, bounds: Bounds): StoreLaunch = selected match {
    case NativeStoreSettings.Mongo(_, _, NativeStoreSettings.Placement.OnDisk(path)) =>
      launchImportedFilesAt(selected, DiskImmutableBytes.location(path), pin, bounds,
        (store, endpoint, deployment, run) => MongoTransfer.overFiles(store, endpoint, deployment, run, pin))
    case _: NativeStoreSettings.Mongo => throw MongoSelectedFailures.refusal(MongoImportedStoreStart.Reason.Placement)
    case _ => throw DomainError("config", "the MongoDB module requires MongoDB settings")
  }

  /** [[launchImportedFiles]] over a location and a reader that the caller names: the directory's opener and the default importer's
    * Files composition over the store the start identified. */
  private[mongodb] def launchImportedFilesAt(selected: NativeStoreSettings, location: DiskImmutableBytes.Location, pin: RootBinding, bounds: Bounds,
      reader: MongoImportedStoreStart.Reader): StoreLaunch = selected match {
    case NativeStoreSettings.Mongo(endpoint, startWait, NativeStoreSettings.Placement.OnDisk(path)) =>
      val runtime = MongoLimits.production
      val probe = runtime.copy(selection = startWait, connect = runtime.connect.min(startWait))
      def settings(config: Config) = MongoSearchReady.Settings(endpoint, config, runtime, Limits.production, MongoSearchReady.Placement.Disk(path))
      def open(probed: MongoImportedStoreStart.Probe, resolution: EmbeddingResolution): StoreLaunch.Open = {
        lazy val resolved = probed.saved.resolve(resolution)
        def checked(config: Config) = MongoImportedFilesStrict.resource(settings(config), resolution, probed, bounds, location, pin, reader)
        new StoreLaunch.Open(
          (config, _) => servingFiles(settings(config), resolution, probed, bounds, location, pin, reader),
          (config, command, report) => strictVerb(command, report, new MongoSearchCommands(settings(config), resolved, checked(config)),
            Resource.eval(MongoCollectionControl.admit(Some(selected), command, None)).map(_ => IO.pure(false))))
      }
      val observe = MongoImportedFilesStart.observe(endpoint, probe, pin).map { probed =>
        new StoreLaunch.Observation(Some(probed.adoption), resolution => open(probed, resolution))
      }
      new StoreLaunch(Resource.pure(observe), command =>
        if (collecting(command)) MongoCollectionControl.admit(Some(selected), command, None).void
        else IO { operation(command); () })
    case _ => throw DomainError("config", "an imported Files archive is selected with MongoDB settings and a directory")
  }

  private def servingFiles(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: MongoImportedStoreStart.Probe, bounds: Bounds,
      location: DiskImmutableBytes.Location, pin: RootBinding, reader: MongoImportedStoreStart.Reader): StoreLaunch.Serving[MongoSelectedStore] =
    new StoreLaunch.Serving(Resource.suspend(IO {
      val lines = ListBuffer.empty[String]
      MongoImportedFilesStart.serve(settings, resolution, probed, bounds, location, pin, reader, line => { lines += line; () })
        .adaptError { case NonFatal(error) => MongoSelectedFailures.started(error) }
        .map { startup => new StoreLaunch.Started(new MongoSelectedStore(startup.storage, startup.catalog), lines.toList, IO.never) }
    }))

  private def collecting(command: StoreLaunch.Command): Boolean = command.name == MongoCollectionControl.CommandName

  /** The strict verbs, over the strict acquisition `commands` hold; the collection control judges its own arguments, store and
    * provider again, so a caller that bypasses `admit` is still guarded. */
  private def strictVerb(command: StoreLaunch.Command, report: String => Unit, commands: MongoSearchCommands,
      collection: => Resource[IO, IO[Boolean]]): Resource[IO, IO[Boolean]] =
    if (collecting(command)) collection
    else {
      val verify = operation(command)
      Resource.pure(verify match {
        case Verification.Ordinary(pieces) =>
          IO(report("search-verify scope=ordinary")) *> SearchVerify.reporting(report)(commands.verify(pieces, _))
        case Verification.Held => commands.verifyHeld(finding => report(render(finding)))
        case Verification.Fill(pace) => commands.fill(pace, report)
      })
    }

  /** The observation takes ONE route ([[MongoSelectedImported.observe]]): the ordinary declared one, or the checked start of a
    * completed import. The route is fixed by the observation; serving, the strict verbs and the collection control are
    * continuations of it and neither observes again nor tries the other route. */
  private def launching(selected: NativeStoreSettings, installed: Option[MongoCollectionControl.Offline],
      reader: MongoImportedStoreStart.Reader): StoreLaunch = selected match {
    case NativeStoreSettings.Mongo(endpoint, startWait, placement) =>
      val runtime = MongoLimits.production
      val probe = runtime.copy(selection = startWait, connect = runtime.connect.min(startWait))
      val bytes = placement match {
        case NativeStoreSettings.Placement.InStore => MongoSearchReady.Placement.Native
        case NativeStoreSettings.Placement.OnDisk(root) => MongoSearchReady.Placement.Disk(root)
        // An inherited directory takes the imported Files entrance (`MongoReleaseLaunch`), never this ordinary one.
        case _: NativeStoreSettings.Placement.Inherited => throw MongoSelectedFailures.refusal(MongoImportedStoreStart.Reason.Placement)
      }
      def settings(config: Config) = MongoSearchReady.Settings(endpoint, config, runtime, Limits.production, bytes)
      def strict(command: StoreLaunch.Command, report: String => Unit, commands: MongoSearchCommands,
          collection: => Resource[IO, IO[Boolean]]): Resource[IO, IO[Boolean]] = strictVerb(command, report, commands, collection)
      def ordinary(saved: MongoSearchStartup.Saved, resolution: EmbeddingResolution): StoreLaunch.Open = {
        val resolved = saved.resolve(resolution)
        // Only a declared identity may start a new archive; a reported one keeps the joined start's policy.
        val declared = resolution.source == ManifestSource.Declared
        new StoreLaunch.Open(
          (config, _) => serving(settings(config), resolved, declared),
          (config, command, report) => strict(command, report, new MongoSearchCommands(settings(config), resolved),
            MongoCollectionControl.command(settings(config), resolved, command, installed, report)))
      }
      def imported(probed: MongoImportedStoreStart.Probe, resolution: EmbeddingResolution): StoreLaunch.Open = {
        val resolved = probed.saved.resolve(resolution)
        def checked(config: Config) = MongoSelectedImported.strict(settings(config), resolution, probed, reader)
        new StoreLaunch.Open(
          (config, _) => servingImported(settings(config), resolution, probed, reader),
          (config, command, report) => strict(command, report, new MongoSearchCommands(settings(config), resolved, checked(config)),
            MongoCollectionControl.commandOver(settings(config), checked(config), command, installed, report)))
      }
      val observe = MongoSelectedImported.observe(endpoint, probe).map { route =>
        new StoreLaunch.Observation(route.adoption, resolution => route match {
          case MongoSelectedImported.Route.Ordinary(saved) => ordinary(saved, resolution)
          case MongoSelectedImported.Route.Imported(probed) => imported(probed, resolution)
        })
      }
      new StoreLaunch(Resource.pure(observe), command =>
        if (collecting(command)) MongoCollectionControl.admit(Some(selected), command, installed).void
        else IO { operation(command); () })
    case _ => throw DomainError("config", "the MongoDB module requires MongoDB settings")
  }

  private def serving(settings: MongoSearchReady.Settings, resolved: MongoSearchStartup.Resolved,
      declared: Boolean): StoreLaunch.Serving[MongoSelectedStore] =
    new StoreLaunch.Serving(Resource.suspend(IO {
      val lines = ListBuffer.empty[String]
      MongoDeclaredBootstrap.launch(settings, resolved, declared, line => { lines += line; () })
        // A completed import that appeared after the observation chose this route is a change since, never a start.
        .adaptError { case refused: MongoDeclaredBootstrap.Refused if MongoSelectedFailures.afterObservation(refused.standing).nonEmpty =>
          MongoSelectedFailures.afterObservation(refused.standing).get }
        .map { ready =>
          // MongoDB reports failures per operation; its runtime has no fatal process signal.
          new StoreLaunch.Started(new MongoSelectedStore(ready), lines.toList, IO.never)
        }
    }))

  /** The serving of a completed import: the checked handle, activated where it holds no installation. */
  private def servingImported(settings: MongoSearchReady.Settings, resolution: EmbeddingResolution, probed: MongoImportedStoreStart.Probe,
      reader: MongoImportedStoreStart.Reader): StoreLaunch.Serving[MongoSelectedStore] =
    new StoreLaunch.Serving(Resource.suspend(IO {
      val lines = ListBuffer.empty[String]
      MongoSelectedImported.serve(settings, resolution, probed, reader, line => { lines += line; () }).map { ready =>
        new StoreLaunch.Started(new MongoSelectedStore(ready), lines.toList, IO.never)
      }
    }))
}
