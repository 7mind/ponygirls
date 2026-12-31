package blabber

import blabber.application.{ChatSettings, PostLimiter, RoomSignals, SearchSettings, TimeSource}
import blabber.auth.{AccountLayer, BlabberAuth, PublishedAuth, Standing}
import blabber.domain.ConfigFault
import blabber.http.{Connections, Http, LiveCommits, LiveHub, LiveTiming, WebRoot}
import blabber.retrieval.{MessageIndexer, PartBounds}
import blabber.storage.TransferRefused
import blabber.storage.clickhouse.StoreCollection
import cats.effect.{ExitCode, IO, Resource}
import cats.syntax.all.*
import com.comcast.ip4s.{Host, Port}
import distage.*
import izumi.distage.model.definition.Lifecycle
import izumi.distage.model.exceptions.runtime.ProvisioningException
import fs2.io.net.Network
import java.nio.file.Path
import java.time.Clock
import org.http4s.ember.server.EmberServerBuilder
import ponygirls.auth.{ImperativeRuntime, PasswordHasher}
import ponygirls.clickhouse.{ClickHouseStart, EngineConfig}
import ponygirls.mongodb.MongoFailure
import ponygirls.retrieval.{CandidatePolicy, RetrievalError}
import ponygirls.retrieval.postgres.MissingTemporaryPrivilege
import ponygirls.auth.boundary.DigestReader
import ponygirls.auth.sso.{IdentityProviders, SignInProviders}
import ponygirls.runtime.{CatsIOInjector, CheckedIO, ProductionLauncher, ServerCommand, StartFailure, UebaHttp}
import scala.concurrent.duration.*

final class Services(val http: Http, val sweeper: SweepApi)

final class Main(digests: DigestReader) extends ServerCommand {
  import Main.*
  private val unobserved = new StartFailure.Unobserved(error => System.err.println(StartFailure.line(Service, "background", StartFailure.classify(error, known), None)))
  def reportFailure(error: Throwable): Unit = unobserved.report(error)
  def execute(args: List[String]): IO[ExitCode] = executeWith(args, IO.sleep(StoreCollection.Interval), identity)
  private def executeWith(args: List[String], delay: IO[Unit], adjustEngine: EngineConfig => EngineConfig): IO[ExitCode] = unobserved.around(args match {
    case List(StoreCollection.Stage, path) =>
      stage("config", IO.blocking {
        val config = Config.load(Path.of(path))
        StoreModules.requireCollection(config)
        (config, new Standing(() => throw new IllegalStateException("collect-store does not use account standing")))
      }).flatMap { (config, standing) =>
        (awaited(config, standing, false) *> opened(config, standing, false, adjustEngine).use { store =>
          stage(StoreCollection.Stage, IO.fromOption(store.collection)(new IllegalStateException("missing collection binding")).flatMap(_.once))
            .flatMap(report => IO.println(report.line))
        }).adaptError { case error: ProvisioningException => unprovisioned(error) }
      }.as(ExitCode.Success)
    // The identity providers of the command, once: every load of the configuration builds its providers in them.
    case List(command, path) if Commands.contains(command) => IdentityProviders.resource.use { providers =>
      stage("config", IO.blocking { val config = Config.load(Path.of(path)); (config, BlabberAuth.withDigests(config.auth, digests, providers), Option.when(command == "serve")(listener(config))) }).flatMap { (config, auth, address) =>
        // The page's files are read once, here: check-config refuses what serve would refuse; migrate serves no page.
        if (command == "migrate-store") StoreCommands.migrate(config, new Standing(() => auth))
        else (if (command == "migrate") IO.pure(None) else stage("web-root", WebRoot.load(config.webRoot))).flatMap { pages =>
        if (command == "check-config") IO.unit
        else withLayout(config, auth, address.nonEmpty, adjustEngine) { (published, store, laid) =>
          address.fold(IO.unit) { listen =>
            val collection = store.collection.fold(IO.never[Nothing])(_.run(delay, notice, line => IO(System.err.println(line))))
            val reload = IO.blocking(BlabberAuth.withDigests(Config.load(Path.of(path)).auth, digests, providers))
            val ready = IO(unobserved.settle(None)) *> IO.println(s"$Service: ready")
            GracefulShutdown.resource.use(stop => serve(config, reload, auth, published, pages, laid.opened, store.fault, collection, listen, ready, providers).race(stop).void)
          }
        }
        }
      }
      }.as(ExitCode.Success)
    case _ => IO.println("usage: blabber-server serve CONFIG.json | migrate CONFIG.json | migrate-store CONFIG.json | check-config CONFIG.json | collect-store CONFIG.json\n" + StoreCollection.Help).as(ExitCode.Error)
  })(failure(_, unobserved))
}

object Main extends ProductionLauncher[Main]("blabber", Set("serve")) {
  override protected def commandBindings: distage.Module = DigestReader.production
  private[blabber] val Service = "blabber"
  private val Commands = Set("serve", "migrate", "migrate-store", "check-config")

  private[blabber] def runWithCollectionTiming(args: List[String], delay: IO[Unit], adjustEngine: EngineConfig => EngineConfig): IO[ExitCode] =
    withCommand(_.executeWith(args, delay, adjustEngine))

  private final case class StageFailure(stage: String, port: Option[Int], error: Throwable) extends RuntimeException(stage, error)
  /** Names the start step that failed; the innermost stage wins, a failure outside every stage is `start`. */
  private[blabber] def staged(name: String, port: Option[Int] = None): PartialFunction[Throwable, Throwable] = { case error if !error.isInstanceOf[StageFailure] => StageFailure(name, port, error) }
  private[blabber] def stage[A](name: String, work: => IO[A], port: Option[Int] = None): IO[A] = IO.defer(work).adaptError(staged(name, port))
  /** The selected store, opened for the process before its index has a profile ([[Opened]]): the graph of the store
    * modules ([[StoreModules]]) under the activation of the store the configuration selects. The only thing `Main`
    * knows of a store is that activation. */
  private def opened(config: Config, standing: Standing, serving: Boolean, adjustEngine: EngineConfig => EngineConfig): Lifecycle[IO, Opened] =
    CatsIOInjector().produceGet[Opened](storeGraph(config, standing, serving, adjustEngine), StoreModules.activation(config))
  private[blabber] def openedPort[A: Tag](config: Config, standing: Standing, serving: Boolean): Lifecycle[IO, A] =
    CatsIOInjector().produceGet[A](storeGraph(config, standing, serving, identity), StoreModules.activation(config))
  /** The wait for the selected store to answer, run before anything of the store is acquired and cancelable. */
  private[blabber] def awaited(config: Config, standing: Standing, serving: Boolean): IO[Unit] =
    CatsIOInjector().produceGet[StoreReadiness](storeGraph(config, standing, serving, identity), StoreModules.activation(config)).use(_.await)
  private def storeGraph(config: Config, standing: Standing, serving: Boolean, adjustEngine: EngineConfig => EngineConfig): ModuleDef = new ModuleDef {
    include(StoreModules.stores)
    make[StoreInputs].fromValue(new StoreInputs(config, standing, serving, adjustEngine))
  }
  /** The injector reports the failure of a binding as its own exception around the binding's: a start reports the
    * binding's failure, as it did before the stores were bindings. */
  private[blabber] def unprovisioned(error: Throwable): Throwable = error match {
    case provisioning: ProvisioningException =>
      (Option(provisioning.getCause).toList ++ provisioning.getSuppressed.toList).map(unprovisioned).headOption.getOrElse(provisioning)
    case other => other
  }
  /** A configuration fault's text is fixed text and member names. The ClickHouse engine's own failures and its start
    * wait's are named by the engine's module, by their codes. */
  private val known: StartFailure.Known = StoreCollection.known.orElse(ClickHouseStart.known).orElse {
    case MissingTemporaryPrivilege(cause) => ("config", cause.getMessage)
    case fault: ConfigFault => ("config", fault.message)
    case refusal: TransferRefused => (refusal.code, refusal.text)
    case failure: MongoFailure => (failure.code, failure.code)
  }
  /** What a failure of the stage `stage` is named by. In the stage of the embedding identity the shared layer's two
    * refusals of a start are named too, each by its code and its text, which is fixed (in one of them but for the
    * fixed code of why the service could not be asked): no manifest saved and none reported, and a record of
    * manifests that changed while the service was asked. */
  private def knownIn(stage: String): StartFailure.Known = known.orElse {
    case RetrievalError(code, detail, _) if stage == IndexStart.ManifestStage && IndexStart.Refusals(code) => (code, detail)
  }
  private def failure(error: Throwable, unobserved: StartFailure.Unobserved): IO[ExitCode] = {
    val (name, port, cause) = error match {
      case failed: StageFailure => (failed.stage, failed.port, failed.error)
      case other => ("start", None, other)
    }
    IO { unobserved.settle(Some(cause)); System.err.println(StartFailure.line(Service, name, StartFailure.classify(cause, knownIn(name)), port)) }.as(ExitCode.Error)
  }

  private[blabber] def listener(config: Config): (Host, Port) =
    (Host.fromString(config.listenHost).getOrElse(throw ConfigFault("invalid configuration: listenHost")), Port.fromInt(config.listenPort).getOrElse(throw ConfigFault("invalid configuration: listenPort")))

  private val time = TimeSource.system
  /** A line of the service's log. */
  private val notice: String => IO[Unit] = line => IO.println(s"$Service: $line")
  /** The part of a start that opens the index of the store ([[IndexStart]]): with production's timing of a reported
    * identity, on the service's clock, its lines in the service's log and its failures under `Main`'s stages. The
    * only place where the server builds one. */
  private def indexStart(config: Config, store: Opened): IndexStart =
    new IndexStart(store.opening, config.retrieval, ManifestTiming.Production, time.now, notice, staged(_))
  /** The layout needs no embedding identity and is the whole of `migrate`. The serving account layer publishes
    * reloads into the same snapshot that the storage's chat units judge against from the start. */
  private[blabber] def withLayout(config: Config, auth: BlabberAuth, serving: Boolean, adjustEngine: EngineConfig => EngineConfig = identity)(
    use: (PublishedAuth, Opened, IndexStart#LaidOut) => IO[Unit]): IO[Unit] = {
    val published = new PublishedAuth(auth)
    val standing = new Standing(() => published.current)
    (awaited(config, standing, serving) *> opened(config, standing, serving, adjustEngine).use { store =>
      indexStart(config, store).layout.flatMap(laid => use(published, store, laid))
    }).adaptError { case error: ProvisioningException => unprovisioned(error) }
  }
  /** The host owns shutdown and readiness reporting; this scope owns the index, runtime, listener and workers. A
    * server of this form has no identity providers: it serves no provider sign-in. */
  private[blabber] def serve(config: Config, reload: IO[BlabberAuth], auth: BlabberAuth, published: PublishedAuth, pages: Option[WebRoot.Snapshot],
    opened: Resource[IO, Indexed], fault: IO[Nothing], collection: IO[Nothing], address: (Host, Port), ready: IO[Unit]): IO[Unit] =
    served(config, reload, auth, published, pages, opened, fault, collection, address, ready, ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2))
  /** `providers`: the registry that `auth` and every `reload` were loaded with; provider sign-in is served from it. */
  private[blabber] def serve(config: Config, reload: IO[BlabberAuth], auth: BlabberAuth, published: PublishedAuth, pages: Option[WebRoot.Snapshot],
    opened: Resource[IO, Indexed], fault: IO[Nothing], collection: IO[Nothing], address: (Host, Port), ready: IO[Unit],
    providers: SignInProviders[CheckedIO]): IO[Unit] =
    served(config, reload, auth, published, pages, opened, fault, collection, address, ready,
      ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2, providers))
  private def served(config: Config, reload: IO[BlabberAuth], auth: BlabberAuth, published: PublishedAuth, pages: Option[WebRoot.Snapshot],
    opened: Resource[IO, Indexed], fault: IO[Nothing], collection: IO[Nothing], address: (Host, Port), ready: IO[Unit],
    runtime: Resource[IO, ImperativeRuntime]): IO[Unit] =
    (opened, runtime).tupled
      .use((index, runtime) => serveOwned(config, reload, auth, published, pages, index, fault, collection, runtime, address, ready))
  /** The indexer of a serving process, which its chat service and the projection at start share: the configured
    * projection, and for the projection at start the production bounds of one call of the index
    * ([[PartBounds.Production]]), whatever the configuration. The only place where the server builds one. */
  private[blabber] def messageIndexer(config: Config): MessageIndexer = new MessageIndexer(config.retrieval.policy, PartBounds.Production)
  /** What a server says at its start on a store that keeps no readings of its models. */
  private[blabber] val ModelsViewAbsent = "models view: not on this store"
  /** `index`: the open index of the start, whose binding of the embedding service (`index.embedding`) lives as long
    * as the server does. `fault`: what ends the process when the store cannot be continued from. */
  private def serveOwned(config: Config, reload: IO[BlabberAuth], auth: BlabberAuth, published: PublishedAuth, pages: Option[WebRoot.Snapshot], index: Indexed,
    fault: IO[Nothing], collection: IO[Nothing], runtime: ImperativeRuntime, address: (Host, Port), ready: IO[Unit]): IO[Unit] =
    (RoomSignals.create, Connections.create, LiveCommits.create).flatMapN { (signals, connections, commits) =>
    val storage = index.storage
    // The Models view of the dashboard, where the storage keeps the models' readings (`BlabberStorage.models`): its
    // loop, on the service's clock, and what its routes answer. A server on a store that keeps none has neither.
    val models = storage.models.map(kept => new ServingModels(kept, index.embedding.flatMap(_.measured), time.now, time.sleep, notice))
    AccountLayer.create(storage.accounts, storage.declared, published, runtime, config.indexing,
      UebaHttp.projected, Http.labelled, Http.BodyReadTimeout, notice).flatMap { accounts =>
    val indexer = messageIndexer(config)
    // Requests through the storage's chat store; retention through its background one (where the store separates
    // one: the background admission of the same pool on PostgreSQL; on ClickHouse an admission of the background's
    // units that only read). The live hints learn of commits through `commits`.
    val chat = ChatSettings(config.limits, config.presenceWindow, config.retention.defaultDays, config.administrators.othersDirect,
      PostLimiter.Capacity, config.retention.sweepInterval)
    val graph = new ModuleDef {
      include(new ChatModule(ChatAdmissions(storage.chat, storage.background), signals, chat, commits, indexer, notice))
      include(new SearchModule(storage.chat, index.queries, time, SearchSettings(config.administrators.othersDirect, CandidatePolicy.candidatesPerLeg)))
      // The hub's failure lines go where the request log's do.
      make[LiveHub].fromResource((service: ChatApi) => Lifecycle.makePair(
        LiveHub.resource(service, service, commits, config.live, LiveTiming.Production, time, IO.println(_)).evalTap(accounts.attach).allocated))
      make[Http].from((service: ChatApi, search: SearchApi, hub: LiveHub) =>
        new Http(accounts.callers, accounts.origins, accounts.accounts, service, search, hub, connections, new WebRoot(pages, accounts.origins),
          models, Http.maxRequestBytes(config.limits), IO.println(_)))
      make[Services]
    }
    // The library's worker on the storage's index (the background admission, beside retention, as Haystack starts it):
    // requests never wait behind it. It sends through the documents' client, whose admission is not the queries'.
    // Without an endpoint the index has no profile and there is no worker: nothing is embedded.
    val worker = index.worker(time.now).fold(IO.never[Unit])(_.run)
    IO.whenA(models.isEmpty)(notice(ModelsViewAbsent)) *>
    stage("accounts", accounts.install(auth)).flatMap { suspended =>
      IO.whenA(suspended > 0)(notice(s"accounts: $suspended imperative accounts suspended (auth.accounts.enabled is off)"))
    } *>
      stage("wiring", CatsIOInjector().produceGet[Services](graph, Activation(ChatTiming -> ChatTiming.System)).use { services =>
        // Every retained message under the current policy and profile, before the first request.
        stage("projection", index.project(IndexStart.reproject(storage.background, indexer, config.retrieval.policy))) *>
          stage("bind", EmberServerBuilder.default[IO](using IO.asyncForIO, connections.network(Network[IO])).withHost(address._1).withPort(address._2)
          .withShutdownTimeout(2.seconds).withMaxConnections(config.maxConnections).withMaxHeaderSize(16384)
            // The listener refuses a frame whose declared length exceeds this before it reads the frame's payload.
            .withMaxWebSocketMessageSize(config.live.frameBytes).withHttpWebSocketApp(services.http.app).build.use { _ =>
            ready *>
              // Beside what serves, the store's fault: it ends the process when the store cannot be continued from; and
              // the loop that writes the models' readings, where the server measures its embedding calls.
              stage("serve", (services.sweeper.run.rethrow, worker, accounts.reloads(time.sleep(config.authReload), reload), fault,
                models.flatMap(_.loop).getOrElse(IO.never), collection).parTupled.void)
          }, Some(config.listenPort))
      })
    }
  }
}
