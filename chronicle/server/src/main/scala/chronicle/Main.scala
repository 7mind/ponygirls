package chronicle
import cats.effect.{IO,IOApp,ExitCode,Resource}
import cats.effect.std.Queue
import chronicle.plugins.{CommandArchive,StoreModules,StoreProcess}
import cats.syntax.all.*
import org.http4s.ember.server.EmberServerBuilder
import com.comcast.ip4s.{Host,Port}
import distage.*
import ponygirls.retrieval.{AdoptedManifest,EmbeddingManifest,ManifestEvent,RetrievalError}
import ponygirls.runtime.StartFailure
import ponygirls.runtime.StartFailure.{stage,unstage}
import ponygirls.storage.Store

/** What the graph hands `Main`. `lifecycle` and `declaration`: the start and its diagnostics, through the port.
  * `models`: the dashboard's Models view as the store has it, held from the start to the listener's end. */
final class RuntimeServices(val http: Http,val worker: Worker,val logger: logstage.IzLogger,val lifecycle: ArchiveLifecycle,val declaration: ArchiveDeclaration,val models: ModelsMount)
object Main extends IOApp {
  private val nonPersistentStore = "the selected store keeps nothing between processes"

  def run(args: List[String]): IO[ExitCode] = unobserved.around(args match {
    case List("password-hash") => stage("password-hash",IO.blocking {
      val console=System.console()
      val chars=if(console!=null) console.readPassword() else { val line=scala.io.StdIn.readLine(); Check(line!=null,"invalid","password required on stdin"); line.toCharArray }
      Check(chars!=null && chars.nonEmpty && chars.length<=1024,"invalid","password required on stdin")
      try println(Password.hash(chars)) finally java.util.Arrays.fill(chars,'\u0000')
    }).as(ExitCode.Success)
    case List("migrate",path) =>
      stage("config",IO.blocking(ConfigFile.read(path))).flatMap { file =>
        val print: String => Unit = line => System.err.println("chronicle " + line)
        command(file,"migrate",print).use(archive => start(archive.lifecycle,archive.declaration,print))
      }.as(ExitCode.Success)
    case List("reseed-claim-order",path) =>
      stage("config",IO.blocking(ConfigFile.read(path))).flatMap { file =>
        // The reseed is no start: it settles nothing with the ledger, and tells nothing of it.
        command(file,"reseed-claim-order",_ => ()).use(archive => reseed(archive.lifecycle,StoreUnits.Repeats.production).flatMap(seeded => IO.println(seeded.line)))
      }.as(ExitCode.Success)
    case "search-fill"::path::arguments =>
      stage("config",IO(SearchFill.pace(arguments))).flatMap { pace =>
        stage("config",IO.blocking(ConfigFile.read(path))).flatMap { file =>
          command(file,"search-fill",_ => ()).use(archive => stage("search-fill",archive.fill(pace,line => System.out.println(line))))
        }
      }.map(complete => if(complete) ExitCode.Success else ExitCode.Error)
    case "search-verify"::arguments =>
      SearchVerify.reporting(System.out.println) { report =>
        arguments match {
          case path::options if options.isEmpty || options==List("pieces") =>
            stage("config",IO.blocking(ConfigFile.read(path))).flatMap { file =>
              command(file,"search-verify",_ => ()).use(archive => stage("search-verify",archive.verify(options.nonEmpty,report)))
            }
          case _ => IO.println("usage: chronicle-server search-verify CONFIG.json [pieces]") *>
            stage("search-verify",IO.raiseError(DomainError("invalid","invalid search-verify arguments")))
        }
      }.map(complete => if(complete) ExitCode.Success else ExitCode.Error)
    case "count-embedding-change"::path::candidates =>
      // The count is no start: it runs no migration, takes no start lock, settles nothing with the ledger and writes
      // nothing. Its candidates are judged before its configuration or the database is read.
      stage("count-embedding-change",IO(CommandArchive.candidates(candidates))) *>
      stage("config",IO.blocking(ConfigFile.read(path))).flatMap { file =>
        command(file,"count-embedding-change",_ => ()).use(archive => stage("count-embedding-change",archive.count(candidates,line => System.out.println(line))))
      }.map(complete => if(complete) ExitCode.Success else ExitCode.Error)
    case List(mode,path) if mode=="serve" || mode=="serve-standby" =>
      stage("config",IO.blocking { val file=ConfigFile.read(path); listener(file.listenHost,file.listenPort); file }).flatMap { file =>
        served(file,mode=="serve",EmbeddingIdentity.Watch.production,StoreModules.production)
      }
    case _ => IO.println("usage: chronicle-server serve CONFIG.json | serve-standby CONFIG.json (writable API, no background workers) | migrate CONFIG.json | reseed-claim-order CONFIG.json (server stopped) | search-fill CONFIG.json [PACE_MS] | search-verify CONFIG.json [pieces] | count-embedding-change CONFIG.json [CANDIDATE ...] (writes nothing; not beside a start) | password-hash (stdin)").as(ExitCode.Error)
  })(failure)
  /** A refused start names its reason and remedy. Every `migration-required` and `config` detail in this server is fixed
    * text, code constants (table and index names, the operator's remedy), database counts or sizes, and the names of
    * the stored forms of the registered embedding spaces, which are a release's own words; any other detail can
    * carry a value, so only its code is printed. */
  private val known: StartFailure.Known = {
    case refused: DomainError if refused.code=="migration-required" || refused.code=="config" => (refused.code,refused.detail)
    case other: DomainError => (other.code,other.code)
    // A failure of a class that only a second store raises, classified by its adapter: the class's code in the stores'
    // common vocabulary, as the line names a failure of the common type. What PostgreSQL raises is named as before, by
    // the failure of the runtime it carries.
    case failure: StorageFailure if StorageFailureClass.beyondPostgres(failure.failureClass) && StorageFailure.code(failure).nonEmpty =>
      (StorageFailure.code(failure).get,StorageFailure.code(failure).get)
  }
  /** The one line of a failed start or command: its stage and the code of its cause. */
  private[chronicle] def failureLine(error: Throwable): String = {
    val (name,port,cause) = unstage(error)
    StartFailure.line("chronicle",name,StartFailure.classify(cause,known),port)
  }
  private def failure(error: Throwable): IO[ExitCode] = {
    val (_,_,cause) = unstage(error)
    IO.blocking { unobserved.settle(Some(cause)); System.err.println(failureLine(error)) }.as(ExitCode.Error)
  }
  /** IOApp's default prints the stack trace of a failure no fiber observed; one sanitized `background` line instead. */
  private val unobserved = new StartFailure.Unobserved(error => System.err.println(StartFailure.line("chronicle","background",StartFailure.classify(error,known),None)))
  override protected def reportFailure(error: Throwable): IO[Unit] = IO.blocking(unobserved.report(error))
  private def start(lifecycle: ArchiveLifecycle,declaration: ArchiveDeclaration,report: String => Unit): IO[Unit] = start(lifecycle,declaration,report,StoreUnits.Repeats.production)
  /** The stage `migrate`: the archive's start. A start whose unit the store refused because another writer committed
    * first (another process's start, or a serving process, on a store that cannot make the later of two wait) is made
    * again at once, a bounded number of times (StoreUnits): a refused unit left nothing, every unit of a start is
    * idempotent, and a start repeated completes what the one before left (ArchiveLifecycle); `report` receives the
    * lines of the start that succeeded alone. A start still refused, and one that fails otherwise, ends the process
    * with its one line; the next start does the rest. PostgreSQL refuses no unit so: there a start runs once. */
  private[chronicle] def start(lifecycle: ArchiveLifecycle,declaration: ArchiveDeclaration,report: String => Unit,repeats: StoreUnits.Repeats): IO[Unit] =
    stage("migrate",StoreUnits.unrefused(repeats)(IO.blocking(lifecycle.start(declaration,report))))
  /** The stage `reseed-claim-order`: one unit, made again as a start's is when the store refused it for another writer. */
  private[chronicle] def reseed(lifecycle: ArchiveLifecycle,repeats: StoreUnits.Repeats): IO[ClaimOrderReseed] =
    stage("reseed-claim-order",StoreUnits.unrefused(repeats)(IO.blocking(lifecycle.reseedClaimOrder())))
  private def command(file: ConfigFile,name: String,told: String => Unit): Resource[IO,CommandArchive] =
    StoreModules.process(file,StoreModules.production,Store.activation(file.storage)).flatMap { store =>
      store.command match {
        case None => Resource.eval(stage(name,IO.raiseError(DomainError("config",nonPersistentStore))))
        case Some(open) => identified(file,store,EmbeddingIdentity.Watch.production,_ => IO.unit).flatMap { found =>
          open(found.config,found.resolution,told)
        }
      }
    }
  /** The listen address; the config stage validates it before anything starts. */
  private def listener(host: String,port: Int): (Host,Port) =
    (Host.fromString(host).getOrElse(throw DomainError("config","invalid listenHost")),Port.fromInt(port).getOrElse(throw DomainError("config","invalid port")))
  /** What the stages before anything is built give: the resolved configuration, what the archive's start is told of
    * the embedding identity, and the identity of a process that serves, bound for the life of the resource (`told`:
    * [[EmbeddingIdentity]]). */
  private final class Identified(val config: Config,val resolution: EmbeddingResolution,val bound: (String => Unit) => Resource[IO,EmbeddingIdentity])
  /** Waits for the store and reads its last adoption before building the archive. A declared identity comes from
    * the configuration; a reported one asks its service (acquired in `config`) after the store's probe is closed.
    * With neither a saved adoption nor an answer it fails `model-identity-unknown`. */
  private def identified(file: ConfigFile,store: StoreProcess,watch: EmbeddingIdentity.Watch,events: ManifestEvent => IO[Unit]): Resource[IO,Identified] = {
    file.embedding match {
      case EmbeddingBlock.Declared(embedding) => Resource.eval(store.waited.use(read => stage("identity",IO.blocking {
        // Once resolution starts, finish the identity step before honoring cancellation and closing the probe.
        val config=file.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding),None))
        val resolution=EmbeddingResolution.declared(config,read())
        new Identified(config,resolution,told => Resource.pure(EmbeddingIdentity.declared(resolution,told)))
      })))
      case reported: EmbeddingBlock.Reported =>
        val read=store.waited.use(read => IO.blocking(read()))
        def withProvider(saved: IO[Option[AdoptedManifest]]): Resource[IO,Identified] =
          EmbeddingIdentity.service(reported,watch,events).adaptError(StartFailure.staged("config")).evalMap { service =>
            stage("identity",EmbeddingIdentity.resolve(file,saved,service)).map { resolved =>
              new Identified(resolved.config,resolved.resolution,told => EmbeddingIdentity.bound(resolved,service,told).adaptError(StartFailure.staged("identity")))
            }
          }
        if(file.storage==Store.Postgres) Resource.eval(stage("identity",read)).flatMap(saved => withProvider(IO.pure(saved)))
        else withProvider(read)
    }
  }
  private[chronicle] def servingActivation(file: ConfigFile): Activation =
    Store.activation(file.storage) ++ SearchDoor.activation(file.search)

  /** `serve` and `serve-standby` from the configuration's read on: the stages `database-wait` and `identity`
    * ([[identified]]), the HTTP client and the object graph over the resolved configuration and the bound identity
    * (`graph`: ChroniclePlugin and the registered store modules), the archive's start, and serving. `watch`: how a
    * reported identity's binding watches its service (in production [[EmbeddingIdentity.Watch.production]]).
    *
    * The lines of the start, the ledger's decision among them, go to the service log once the server listens: a start
    * that fails prints only its failure. The transitions of the binding (the service reports another manifest, cannot
    * be asked, reports the bound manifest again) are logged from the end of the start on, one line each as they
    * happen; those before it are logged then ([[transitionQueue]]). */
  private[chronicle] def served(file: ConfigFile,workersEnabled: Boolean,watch: EmbeddingIdentity.Watch,graph: Module): IO[ExitCode] =
    transitionQueue.flatMap { events =>
      val activation=servingActivation(file)
      val started=new java.util.concurrent.ConcurrentLinkedQueue[String]()
      val line: String => Unit = text => { started.add(text); () }
      StoreModules.process(file,graph,activation).flatMap(store => identified(file,store,watch,events.offer)).use { found => found.bound(line).use { identity =>
        val config=found.config
        stage("wiring",ModelHttp.client(config).use { client =>
          ChronicleInjector().produceGet[RuntimeServices](servingGraph(graph,config,client,identity),activation).use { services =>
            val initialize=start(services.lifecycle,services.declaration,line)
            val checked=config.search match {
              case SearchDoor.LegacyIndex => initialize
              case settings: SearchDoor.SharedIndex =>
                val preflight=settings.scan match {
                  case SearchDoor.Scan.Exact => IO.unit
                  case SearchDoor.Scan.Approximate => stage("search-index",IO.blocking(services.lifecycle.requireApproximateSearch()))
                }
                initialize.adaptError(sharedIndexStartFailure) *> preflight *> IO(line(settings.startLine))
            }
            checked *>
              transitions(events,services.logger).background.surround(IO.defer(serve(config,services,workersEnabled,started.toArray(Array.empty[String]).toList)))
          }
        })
      } }
    }.as(ExitCode.Success)
  // The initializer already checks the index. Render only its fixed, operator-facing reasons, never a stored value.
  private val sharedIndexStartFailure: PartialFunction[Throwable,Throwable] = {
    case failure @ StartFailure.StageFailure("migrate",_,error: RetrievalError) if error.code=="config" && Set(
      s"lexical rule missing or incompatible in namespace ${SessionProjection.piecesNamespace}; rebuild the retrieval index",
      "immutable retrieval profile mismatch")(error.detail) => failure.copy(error=DomainError(error.code,error.detail))
  }
  private[chronicle] def servingGraph(graph: Module,config: Config,client: org.http4s.client.Client[IO],identity: EmbeddingIdentity): Module =
    graph.overriddenBy(new ModuleDef {
      make[Config].fromValue(config)
      make[org.http4s.client.Client[IO]].fromValue(client)
      make[EmbeddingIdentity].fromValue(identity)
    })
  /** The most transitions of a binding that wait for the service log. */
  val transitionBacklog = 64
  /** Where the transitions of a binding wait for the service log: a queue of [[transitionBacklog]] that, when full,
    * drops its oldest transition for a new one. The watch never waits for the log, and a log that stalls loses the
    * oldest transitions, never the binding's state. */
  private[chronicle] def transitionQueue: IO[Queue[IO,ManifestEvent]] = Queue.circularBuffer[IO,ManifestEvent](transitionBacklog)
  /** The transitions of the embedding identity's binding in the service log (`ManifestEvent.line`: ids, fixed codes and a
    * manifest's escaped model and revision), as warnings but for the return to the bound manifest. */
  private def transitions(events: Queue[IO,ManifestEvent],logger: logstage.IzLogger): IO[Nothing] = events.take.flatMap { event =>
    val level=event match {
      case _: ManifestEvent.Restored => izumi.logstage.api.Log.Level.Info
      case _ => izumi.logstage.api.Log.Level.Warn
    }
    IO(logger.log(level)(izumi.logstage.api.Log.Message.raw(event.line)))
  }.foreverM
  private[chronicle] def background(workersEnabled: Boolean,worker: => IO[Unit]): IO[Unit] =
    if(workersEnabled) worker else IO.never[Unit]
  private def reportAccounts(s: RuntimeServices,accounts: AccountPlane): IO[Unit] = accounts.access match {
    case None => IO.blocking(s.lifecycle.activeImperativeAccounts()).flatMap { suspended =>
      IO(if(suspended>0) s.logger.warn(s"accounts.enabled is off: imperative accounts are suspended, their rows and tokens are kept; $suspended"))
    }
    case Some(access) => IO.blocking(s.lifecycle.imperativeAccountsSealedByAnotherKey(access.settings.vault.keyId)).flatMap { sealedByAnotherKey =>
      IO(if(sealedByAnotherKey>0) s.logger.warn(s"imperative accounts whose TOTP secret another key sealed need an administrator reset; $sealedByAnotherKey"))
    }
  }
  private[chronicle] def serve(config: Config,s: RuntimeServices,workersEnabled: Boolean,startLines: List[String] = Nil): IO[Nothing] = stage("accounts",s.http.accountPlane.use { accounts => for {
    _ <- reportAccounts(s,accounts)
    (host,port) = listener(config.listenHost,config.listenPort)
    // The loop of the models' readings (ModelsMount.recording), from here to the listener's end: it stops after the
    // worker and the listener, and writes its last minute while the pool is open.
    _ <- stage("models",s.models.recording(line => IO(s.logger.log(izumi.logstage.api.Log.Level.Info)(izumi.logstage.api.Log.Message.raw(s"chronicle $line")))).surround(stage("bind",EmberServerBuilder.default[IO].withHost(host).withPort(port).withMaxConnections(128).withMaxHeaderSize(16384).withHttpWebSocketApp(ws => s.http.routes(ws,accounts).orNotFound).build.use { server =>
      IO(unobserved.settle(None)) *> IO(s.logger.info(s"chronicle listening address=${server.address} workersEnabled=$workersEnabled")) *>
        IO(startLines.foreach(line => s.logger.info(s"chronicle start $line"))) *>
        // The configured claim order, once serving (a failed start prints only its failure line): the evidence of the mode.
        IO(s.logger.log(izumi.logstage.api.Log.Level.Info)(izumi.logstage.api.Log.Message.raw(ClaimOrder.startLine(config)))) *>
        IO(ProviderBackoff.startLine(config).foreach(line => s.logger.log(izumi.logstage.api.Log.Level.Info)(izumi.logstage.api.Log.Message.raw(line)))) *>
        stage("serve",background(workersEnabled,s.worker.run))
    },Some(config.listenPort))))
    never <- IO.never[Nothing]
  } yield never })
}
