package blabber

import blabber.application.{ChatService, PostLimiter, RoomSignals, SearchService, Sweeper, TimeSource}
import blabber.auth.{AccountLayer, BlabberAuth, DeclaredIds, PublishedAuth, Standing}
import blabber.domain.ConfigFault
import blabber.http.{Connections, Http, LiveCommits, LiveHub, LiveTiming, WebRoot}
import blabber.retrieval.{MessageIndexer, PartBounds}
import blabber.storage.{BlabberStorage, PostgresBlabberStorage, StoreOpening}
import blabber.storage.clickhouse.{ClickHouseBlabberStorage, StepHook, StoreAdmissions, StoreShape}
import cats.effect.{ExitCode, IO, IOApp, Resource}
import cats.syntax.all.*
import com.comcast.ip4s.{Host, Port}
import distage.*
import fs2.io.net.Network
import java.nio.file.Path
import java.time.{Clock, Duration}
import org.http4s.ember.server.EmberServerBuilder
import ponygirls.auth.{AccountFailure, ImperativeRuntime, PasswordHasher}
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, ClickHouseStart, ClickHouseWait, EngineConfig}
import ponygirls.retrieval.{AdoptedManifest, CandidatePolicy, EmbeddingSpace, ManifestLedger, RetrievalError}
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval
import ponygirls.runtime.{CatsIOInjector, DatabaseWait, JdbcDatabase, JdbcPoolSizing, StartFailure}
import scala.concurrent.duration.*

final class Services(val http: Http, val sweeper: Sweeper, val search: SearchService)

object Main extends IOApp {
  private val Service = "blabber"
  private val Commands = Set("serve", "migrate", "check-config")

  def run(args: List[String]): IO[ExitCode] = unobserved.around(args match {
    case List(command, path) if Commands.contains(command) =>
      stage("config", IO.blocking { val config = Config.load(Path.of(path)); (config, BlabberAuth.load(config.auth), Option.when(command == "serve")(listener(config))) }).flatMap { (config, auth, address) =>
        // The page's files are read once, here: check-config refuses what serve would refuse; migrate serves no page.
        (if (command == "migrate") IO.pure(None) else stage("web-root", WebRoot.load(config.webRoot))).flatMap { pages =>
        if (command == "check-config") IO.unit
        else {
          // What every caller is judged against, from the start on: the storage's chat units judge under it, and the
          // account layer publishes every reload into it.
          val published = new PublishedAuth(auth)
          opened(config, new Standing(() => published.current), address.nonEmpty).use { store =>
            // The layout needs no identity of the embedding endpoint and is the whole of `migrate`; `serve` then opens
            // the index of the store it laid out.
            indexStart(config, store).layout.flatMap(laid => address.fold(IO.unit)(serve(config, Path.of(path), auth, published, pages, laid, store.fault, _)))
          }
        }
        }
      }.as(ExitCode.Success)
    case _ => IO.println("usage: blabber-server serve CONFIG.json | migrate CONFIG.json | check-config CONFIG.json").as(ExitCode.Error)
  })(failure)

  private final case class StageFailure(stage: String, port: Option[Int], error: Throwable) extends RuntimeException(stage, error)
  /** Names the start step that failed; the innermost stage wins, a failure outside every stage is `start`. */
  private def staged(name: String, port: Option[Int] = None): PartialFunction[Throwable, Throwable] = { case error if !error.isInstanceOf[StageFailure] => StageFailure(name, port, error) }
  private def stage[A](name: String, work: => IO[A], port: Option[Int] = None): IO[A] = IO.defer(work).adaptError(staged(name, port))
  /** The selected store, opened for the process before its index has a profile: the store as a start opens its
    * index (its storages, each laid out as a start lays it out, and its record of the embedding manifests its index
    * was built with); and what ends a serving process from below the ports. A storage's layout is the storage's
    * `migrate`, and on ClickHouse it names two refusals that the shared adapters
    * make by failures of their own. `fault` fails when the store can no longer be continued from. The ClickHouse engine
    * says so when its log contradicts itself or when it cannot tell what became of a unit whose block it sent
    * (`store-fault`: every unit fails from then on, and the service must stop); PostgreSQL has no such state, and its
    * `fault` never ends. */
  private final class Opened(val opening: StoreOpening, val fault: IO[Nothing])
  /** What a start on ClickHouse says of a store whose account rows, and whose index, are of a layout this binary does
    * not know: fixed text, nothing of a row. */
  private val AccountsOfAnotherLayout = "the account rows are of another layout"
  private val IndexOfAnotherLayout = "the index is of another layout"
  /** The one place that names a backend: the storage of the store the configuration selects, opened for the process;
    * everything after it knows the storage's ports only. Either store is first waited for, bounded (stage
    * `database-wait`), and then opened (stage `database`): PostgreSQL as the process's one pool, ClickHouse as the
    * process's one engine with its production bounds and the storage's own admissions, derived from `maxConnections`
    * ([[StoreAdmissions.production]]), which sends nothing before its first statement. The report lines
    * of the wait and the stages are the same for both; the codes are each store's. `standing`: the rule by which a chat
    * unit of work judges its caller, from the account reads of its own unit (on PostgreSQL the shared tables are in
    * the chat database, on the chat transaction's connection; on ClickHouse the account rows are in the engine's
    * table, read through the unit's view). */
  private def opened(config: Config, standing: Standing, serving: Boolean): Resource[IO, Opened] = {
    def waitLine(line: String): Unit = System.err.println(s"$Service $line")
    config.store match {
      case StoreConfig.Postgresql(section) =>
        Resource.eval(stage("database-wait", IO.interruptibleMany(DatabaseWait.await(section.database, section.startWait, waitLine)))) *>
          JdbcDatabase.service(section.database, poolSizing(section, serving)).adaptError(staged("database"))
            .map(database => new Opened(PostgresBlabberStorage.opening(database, config.retrieval.policy, config.indexing, standing), IO.never))
      case StoreConfig.ClickHouse(section) =>
        // The engine's bounds are its production values but for its two admissions, which are the storage's: as many
        // units that only read, units that may write and pulls may wait as the listener takes connections
        // (`maxConnections`), since every attached session and every live socket holds one. The store's shape is
        // production's for the engine's answer bound and the body limit. Nothing is put into the steps of the pulls.
        val admissions = StoreAdmissions.production(config.maxConnections)
        val bounds = admissions.over(EngineConfig.production(section.endpoint))
        Resource.eval(stage("database-wait", IO.interruptibleMany(ClickHouseWait.await(section.endpoint, section.startWait, waitLine)))) *>
          ClickHouseEngine.resource(bounds).adaptError(staged("database")).map { engine =>
            val store = ClickHouseBlabberStorage.opening(engine, config.retrieval.policy, config.indexing, standing,
              StoreShape.production(bounds.maxAnswerBytes, config.limits.bodyBytes), admissions, StepHook.None)
            // The account adapter and the index refuse rows of a layout this binary does not know by failures of their
            // own (`ClickHouseAccounts.initialize`; `ClickHouseRetrieval.OtherLayout`), which a start would call
            // `internal`. Here each is named as chat rows of another layout are: a fault of the configuration. On this
            // branch alone: no line of a start on PostgreSQL changes by it.
            val named: PartialFunction[Throwable, Throwable] = {
              case AccountFailure("config") => ConfigFault(AccountsOfAnotherLayout)
              case RetrievalError("config", ClickHouseRetrieval.OtherLayout, _) => ConfigFault(IndexOfAnotherLayout)
            }
            val opening = new StoreOpening {
              def unprofiled: IO[BlabberStorage] = store.unprofiled.adaptError(named)
              def saved: IO[Option[AdoptedManifest]] = store.saved
              def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] = store.profiled(space, record).adaptError(named)
            }
            new Opened(opening, engine.faulted *> IO.raiseError(ClickHouseFailure(ClickHouseFailure.Kind.Fault)))
          }
    }
  }
  /** A configuration fault's text is fixed text and member names. The ClickHouse engine's own failures and its start
    * wait's are named by the engine's module, by their codes. */
  private val known: StartFailure.Known = ClickHouseStart.known.orElse { case fault: ConfigFault => ("config", fault.message) }
  /** What a failure of the stage `stage` is named by. In the stage of the embedding identity the shared layer's two
    * refusals of a start are named too, each by its code and its text, which is fixed (in one of them but for the
    * fixed code of why the service could not be asked): no manifest saved and none reported, and a record of
    * manifests that changed while the service was asked. */
  private def knownIn(stage: String): StartFailure.Known = known.orElse {
    case RetrievalError(code, detail, _) if stage == IndexStart.ManifestStage && IndexStart.Refusals(code) => (code, detail)
  }
  private def failure(error: Throwable): IO[ExitCode] = {
    val (name, port, cause) = error match {
      case failed: StageFailure => (failed.stage, failed.port, failed.error)
      case other => ("start", None, other)
    }
    IO { unobserved.settle(Some(cause)); System.err.println(StartFailure.line(Service, name, StartFailure.classify(cause, knownIn(name)), port)) }.as(ExitCode.Error)
  }
  /** IOApp's default prints the stack trace of a failure no fiber observed; one sanitized `background` line instead. */
  private val unobserved = new StartFailure.Unobserved(error => System.err.println(StartFailure.line(Service, "background", StartFailure.classify(error, known), None)))
  override protected def reportFailure(error: Throwable): IO[Unit] = IO(unobserved.report(error))

  /** The process's one pool: serving, the configured sizing; `migrate`, the compatible pool opened on use. */
  private def poolSizing(section: PostgresqlConfig, serving: Boolean): JdbcPoolSizing =
    if (serving) section.pool else JdbcPoolSizing.compatible(section.database.limits)
  private def listener(config: Config): (Host, Port) =
    (Host.fromString(config.listenHost).getOrElse(throw ConfigFault("invalid configuration: listenHost")), Port.fromInt(config.listenPort).getOrElse(throw ConfigFault("invalid configuration: listenPort")))

  private val time = TimeSource.system
  /** A line of the service's log. */
  private val notice: String => IO[Unit] = line => IO.println(s"$Service: $line")
  /** The part of a start that opens the index of the store ([[IndexStart]]): with production's timing of a reported
    * identity, on the service's clock, its lines in the service's log and its failures under `Main`'s stages. The
    * only place where the server builds one. */
  private def indexStart(config: Config, store: Opened): IndexStart =
    new IndexStart(store.opening, config.retrieval, ManifestTiming.Production, time.now, notice, staged(_))
  private def serve(config: Config, file: Path, auth: BlabberAuth, published: PublishedAuth, pages: Option[WebRoot.Snapshot], laid: IndexStart#LaidOut,
    fault: IO[Nothing], address: (Host, Port)): IO[Unit] =
    GracefulShutdown.resource.use(stop => (laid.opened, ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2)).tupled
      .use((index, runtime) => serveOwned(config, file, auth, published, pages, index, fault, runtime, address)).race(stop).void)
  /** Every `authReloadMs` the configuration file is read again and its accounts installed and published (design 4.3); a
    * refused reload is published as the failure, so every account decision fails closed until it is repaired. One line
    * when the outcome changes, never a value. Members outside `auth` take effect at the next start. */
  private def reloads(config: Config, file: Path, accounts: AccountLayer, time: TimeSource, notice: String => IO[Unit]): IO[Nothing] = {
    def describe(error: Throwable): String = error match {
      case fault: ConfigFault => fault.message
      case other => other.getClass.getSimpleName
    }
    def loop(refused: Option[String]): IO[Nothing] = time.sleep(config.authReload) *>
      accounts.reload(IO.blocking(BlabberAuth.load(Config.load(file).auth))).flatMap { result =>
        val now = result.left.toOption.map(describe)
        IO.whenA(now != refused)(now.fold(notice("accounts: configuration reload applied"))(text => notice(s"accounts: configuration reload refused: $text"))) *>
          loop(now)
      }
    loop(None)
  }
  /** The indexer of a serving process, which its chat service and its search service share: the configured
    * projection, and for the projection at start the production bounds of one call of the index
    * ([[PartBounds.Production]]), whatever the configuration. The only place where the server builds one. */
  private[blabber] def messageIndexer(config: Config): MessageIndexer = new MessageIndexer(config.retrieval.policy, PartBounds.Production)
  /** What a server says at its start on a store that keeps no readings of its models. */
  private[blabber] val ModelsViewAbsent = "models view: not on this store"
  /** `index`: the open index of the start, whose binding of the embedding service (`index.embedding`) lives as long
    * as the server does. `fault`: what ends the process when the store cannot be continued from. */
  private def serveOwned(config: Config, file: Path, auth: BlabberAuth, published: PublishedAuth, pages: Option[WebRoot.Snapshot], index: Indexed,
    fault: IO[Nothing], runtime: ImperativeRuntime, address: (Host, Port)): IO[Unit] =
    (RoomSignals.create, Connections.create, LiveCommits.create).flatMapN { (signals, connections, commits) =>
    val storage = index.storage
    // The Models view of the dashboard, where the storage keeps the models' readings (`BlabberStorage.models`): its
    // loop, on the service's clock, and what its routes answer. A server on a store that keeps none has neither.
    val models = storage.models.map(kept => new ServingModels(kept, index.embedding.flatMap(_.measured), time.now, time.sleep, notice))
    AccountLayer.create(storage.accounts, new DeclaredIds(notice).installation(storage.declared), published, runtime, config.indexing,
      Http.json, Http.labelled, Http.BodyReadTimeout, notice).flatMap { accounts =>
    val indexer = messageIndexer(config)
    // Requests through the storage's chat store; retention through its background one (where the store separates
    // one: the background admission of the same pool on PostgreSQL; on ClickHouse an admission of the background's
    // units that only read). The live hints learn of commits through `commits`.
    val service = new ChatService(storage.chat, storage.background, signals,
      new PostLimiter(config.limits.postsPerMinute, Duration.ofMillis(config.limits.duplicateWindow.toMillis), PostLimiter.Capacity),
      time, config.limits, config.presenceWindow, config.retention.defaultDays, config.administrators.othersDirect, commits, indexer, notice)
    val search = new SearchService(storage.chat, storage.background, indexer, config.retrieval.policy, time, index.queries, config.administrators.othersDirect,
      CandidatePolicy.candidatesPerLeg)
    // The library's worker on the storage's index (the background admission, beside retention, as Haystack starts it):
    // requests never wait behind it. It sends through the documents' client, whose admission is not the queries'.
    // Without an endpoint the index has no profile and there is no worker: nothing is embedded.
    val worker = index.worker(time.now).fold(IO.never[Unit])(_.run)
    IO.whenA(models.isEmpty)(notice(ModelsViewAbsent)) *>
    stage("accounts", accounts.install(auth)).flatMap { suspended =>
      IO.whenA(suspended > 0)(notice(s"accounts: $suspended imperative accounts suspended (auth.accounts.enabled is off)"))
    } *>
    // The hub's failure lines go where the request log's do.
    LiveHub.resource(service, service, commits, config.live, LiveTiming.Production, time, IO.println(_)).evalTap(accounts.attach).use { hub =>
      val graph = new ModuleDef {
        make[ChatService].fromValue(service)
        make[SearchService].fromValue(search)
        make[LiveHub].fromValue(hub)
        make[Http].from((service: ChatService, search: SearchService, hub: LiveHub) =>
          new Http(accounts.callers, accounts.origins, accounts.accounts, service, search, hub, connections, new WebRoot(pages, accounts.origins),
            models, Http.maxRequestBytes(config.limits), IO.println(_)))
        make[Sweeper].from((service: ChatService) => new Sweeper(service, time, config.retention.sweepInterval, notice))
        make[Services]
      }
      stage("wiring", CatsIOInjector().produceGet[Services](graph).use { services =>
        // Every retained message under the current policy and profile, before the first request.
        stage("projection", index.project(services.search)) *> stage("bind", EmberServerBuilder.default[IO](using IO.asyncForIO, connections.network(Network[IO])).withHost(address._1).withPort(address._2)
          .withShutdownTimeout(2.seconds).withMaxConnections(config.maxConnections).withMaxHeaderSize(16384)
            // The listener refuses a frame whose declared length exceeds this before it reads the frame's payload.
            .withMaxWebSocketMessageSize(config.live.frameBytes).withHttpWebSocketApp(services.http.app).build.use { _ =>
            IO(unobserved.settle(None)) *> IO.println(s"$Service: ready") *>
              // Beside what serves, the store's fault: it ends the process when the store cannot be continued from; and
              // the loop that writes the models' readings, where the server measures its embedding calls.
              stage("serve", (services.sweeper.run, worker, reloads(config, file, accounts, time, notice), fault,
                models.flatMap(_.loop).getOrElse(IO.never)).parTupled.void)
          }, Some(config.listenPort))
      })
    }
    }
  }
}
