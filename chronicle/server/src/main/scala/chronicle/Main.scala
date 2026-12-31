package chronicle
import cats.effect.{Deferred,IO,ExitCode,Resource}
import cats.effect.std.Queue
import chronicle.plugins.{CommandArchive,StoreLaunch,StoreModules,StoreProcess}
import cats.syntax.all.*
import org.http4s.ember.server.EmberServerBuilder
import com.comcast.ip4s.{Host,Port}
import distage.*
import izumi.distage.model.plan.Roots
import java.net.InetSocketAddress
import ponygirls.retrieval.{AdoptedManifest,EmbeddingManifest,ManifestEvent,RetrievalError}
import ponygirls.runtime.{ProductionLauncher,ServerCommand,StartFailure}
import ponygirls.runtime.StartFailure.{stage,unstage}
import ponygirls.storage.Store

/** What the graph hands `Main`. `lifecycle` and `declaration`: the start and its diagnostics, through the port.
  * `models`: the dashboard's Models view as the store has it, held from the start to the listener's end. */
final class RuntimeServices(val http: Http,val worker: Worker,val logger: logstage.IzLogger,val lifecycle: ArchiveLifecycle,val declaration: ArchiveDeclaration,val models: ModelsMount)
final class Main extends ServerCommand {
  import Main.*
  private val unobserved = new StartFailure.Unobserved(error => System.err.println(StartFailure.line("chronicle","background",StartFailure.classify(error,known),None)))
  private val settle = IO(unobserved.settle(None))
  def reportFailure(error: Throwable): Unit = unobserved.report(error)

  def execute(args: List[String]): IO[ExitCode] = unobserved.around(args match {
    case List("password-hash") => stage("password-hash",IO.blocking {
      val console=System.console()
      val chars=if(console!=null) console.readPassword() else { val line=scala.io.StdIn.readLine(); Check(line!=null,"invalid","password required on stdin"); line.toCharArray }
      Check(chars!=null && chars.nonEmpty && chars.length<=1024,"invalid","password required on stdin")
      try println(Password.hash(chars)) finally java.util.Arrays.fill(chars,'\u0000')
    }).as(ExitCode.Success)
    case List("migrate",path) =>
      stage("config",IO.blocking(ConfigFile.read(path))).flatMap { file => routed(file,"migrate",Nil) {
        val print: String => Unit = line => System.err.println("chronicle " + line)
        command(file,"migrate",print).use(archive => start(archive.lifecycle,archive.declaration,print)).as(ExitCode.Success)
      }}
    case List("reseed-claim-order",path) =>
      stage("config",IO.blocking(ConfigFile.read(path))).flatMap { file => routed(file,"reseed-claim-order",Nil) {
        // The reseed is no start: it settles nothing with the ledger, and tells nothing of it.
        command(file,"reseed-claim-order",_ => ()).use(archive => reseed(archive.lifecycle,StoreUnits.Repeats.production).flatMap(seeded => IO.println(seeded.line))).as(ExitCode.Success)
      }}
    case "search-fill"::path::arguments =>
      stage("config",IO(SearchFill.pace(arguments))).flatMap { pace =>
        stage("config",IO.blocking(ConfigFile.read(path))).flatMap { file => routed(file,"search-fill",arguments) {
          command(file,"search-fill",_ => ()).use(archive => stage("search-fill",archive.fill(pace,line => System.out.println(line)))).map(exitOf)
        }}
      }
    case "search-verify"::arguments =>
      // The file is read before the report opens, so that a store with a route of its own reports alone; a cancellation
      // while it is read still takes effect inside the report, as when the report read it.
      IO.uncancelable { poll =>
        (arguments match {
          case path::options if options.isEmpty || options==List("pieces") => stage("config",IO.blocking(ConfigFile.read(path))).attempt.map(Some(_))
          case _ => IO.pure(None)
        }).flatMap {
          case Some(Right(file)) if NativeRelease.owned(file).nonEmpty => poll(routed(file,"search-verify",arguments.drop(1))(IO.pure(ExitCode.Error)))
          case read => SearchVerify.reporting(System.out.println) { report =>
            read match {
              case Some(file) => poll(IO.fromEither(file).flatMap { file =>
                command(file,"search-verify",_ => ()).use(archive => stage("search-verify",archive.verify(arguments.drop(1).nonEmpty,report)))
              })
              case None => poll(IO.println("usage: chronicle-server search-verify CONFIG.json [pieces]") *>
                stage("search-verify",IO.raiseError(DomainError("invalid","invalid search-verify arguments"))))
            }
          }.map(exitOf)
        }
      }
    case "count-embedding-change"::path::candidates =>
      // The count is no start: it runs no migration, takes no start lock, settles nothing with the ledger and writes
      // nothing. Its candidates are judged before its configuration or the database is read.
      stage("count-embedding-change",IO(CommandArchive.candidates(candidates))) *>
      stage("config",IO.blocking(ConfigFile.read(path))).flatMap { file => routed(file,"count-embedding-change",candidates) {
        command(file,"count-embedding-change",_ => ()).use(archive => stage("count-embedding-change",archive.count(candidates,line => System.out.println(line)))).map(exitOf)
      }}
    case List(mode,path) if mode=="serve" || mode=="serve-standby" =>
      stage("config",IO.blocking { val file=ConfigFile.read(path); listener(file.listenHost,file.listenPort); file }).flatMap { file =>
        routed(file,mode,Nil)(served(file,mode=="serve",EmbeddingIdentity.Watch.production,StoreModules.production,settle))
      }
    case "migrate-store"::_ => TransferCommand.run(args)
    // A verb only a released store knows: its answer on that store's file; usage, as for every unknown verb, otherwise.
    case verb::path::arguments if NativeRelease.claims(verb) =>
      stage("config",IO.blocking(ConfigFile.read(path))).attempt.flatMap {
        case Right(file) if NativeRelease.owned(file).exists(_.verbs(verb)) => routed(file,verb,arguments)(usage)
        case _ => usage
      }
    case _ => usage
  })(failure)
  private val usage: IO[ExitCode] = IO.println("usage: chronicle-server serve CONFIG.json | serve-standby CONFIG.json (writable API, no background workers) | migrate CONFIG.json | reseed-claim-order CONFIG.json (server stopped) | search-fill CONFIG.json [PACE_MS] | search-verify CONFIG.json [pieces] | count-embedding-change CONFIG.json [CANDIDATE ...] (writes nothing; not beside a start) | migrate-store CONFIG.json {run|resume|cancel} UUID | password-hash (stdin)").as(ExitCode.Error)
  private def exitOf(complete: Boolean): ExitCode = if(complete) ExitCode.Success else ExitCode.Error
  /** The route of a validated file: the verbs of a store whose release admits it are that store's own
    * ([[NativeRelease.Owned]]), which names its own failures for the rest of the command; PostgreSQL and memory take `legacy`. */
  private def routed(file: ConfigFile,verb: String,arguments: List[String])(legacy: => IO[ExitCode]): IO[ExitCode] =
    NativeRelease.owned(file) match {
      case None => legacy
      case Some(route) => IO(routeKnown.set(route.known)) *> route.run(verb,arguments,file,ownedServing)
    }
  /** The names of the failures of the route the command took: none until a store's own route is taken, and none on
    * PostgreSQL and memory. Before the common names, for the command's line and the background's. */
  private val routeKnown = new java.util.concurrent.atomic.AtomicReference[StartFailure.Known](PartialFunction.empty)
  /** The production entrances of a store's own route: the serving graph's root is the runtime it builds, and nothing but
    * the process's own lines observes the plan or the listener; a strict command reports on standard output. */
  private def ownedServing(file: ConfigFile): IO[ExitCode] =
    servedOwned[RuntimeServices](file,true,EmbeddingIdentity.Watch.production,StoreModules.production,_ => IO.unit,(_,_) => IO.unit,settle)
  private def known: StartFailure.Known = routeKnown.get().orElse(common)
  private def failure(error: Throwable): IO[ExitCode] = {
    val (_,_,cause) = unstage(error)
    IO.blocking { unobserved.settle(Some(cause)); System.err.println(failureLine(error,known)) }.as(ExitCode.Error)
  }
}

object Main extends ProductionLauncher[Main]("chronicle",Set("serve","serve-standby")) {
  private val nonPersistentStore = "the selected store keeps nothing between processes"
  private[chronicle] def ownedCommand(file: ConfigFile,operation: StoreLaunch.Command): IO[Boolean] =
    strict(file,StoreModules.production,operation,EmbeddingIdentity.Watch.production,line => System.out.println(line))
  /** A refused start names its reason and remedy. Every `migration-required` and `config` detail in this server is fixed
    * text, code constants (table and index names, the operator's remedy), database counts or sizes, and the names of
    * the stored forms of the registered embedding spaces, which are a release's own words; any other detail can
    * carry a value, so only its code is printed. */
  private val common: StartFailure.Known = {
    case refused: DomainError if refused.code=="migration-required" || refused.code=="config" => (refused.code,refused.detail)
    case other: DomainError => (other.code,other.code)
    // A failure of a class that only a second store raises, classified by its adapter: the class's code in the stores'
    // common vocabulary, as the line names a failure of the common type. What PostgreSQL raises is named as before, by
    // the failure of the runtime it carries.
    case failure: StorageFailure if StorageFailureClass.beyondPostgres(failure.failureClass) && StorageFailure.code(failure).nonEmpty =>
      (StorageFailure.code(failure).get,StorageFailure.code(failure).get)
  }
  /** The one line of a failed start or command: its stage and the code of its cause. */
  private[chronicle] def failureLine(error: Throwable): String = failureLine(error,common)
  private def failureLine(error: Throwable,known: StartFailure.Known): String = {
    val (name,port,cause) = unstage(error)
    StartFailure.line("chronicle",name,StartFailure.classify(cause,known),port)
  }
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
  private final class Identified[A](val config: Config,val resolution: EmbeddingResolution,val bound: (String => Unit) => Resource[IO,EmbeddingIdentity],val opened: A)
  /** Waits for the store and reads its last adoption before building the archive. A declared identity comes from
    * the configuration; a reported one asks its service (acquired in `config`) after the store's probe is closed.
    * With neither a saved adoption nor an answer it fails `model-identity-unknown`. */
  private def identified(file: ConfigFile,store: StoreProcess,watch: EmbeddingIdentity.Watch,events: ManifestEvent => IO[Unit]): Resource[IO,Identified[Unit]] = {
    file.embedding match {
      case EmbeddingBlock.Declared(embedding) => Resource.eval(store.waited.use(read => stage("identity",IO.blocking {
        // Once resolution starts, finish the identity step before honoring cancellation and closing the probe.
        val config=file.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding),None))
        val resolution=EmbeddingResolution.declared(config,read())
        new Identified(config,resolution,told => Resource.pure(EmbeddingIdentity.declared(resolution,told)),())
      })))
      case reported: EmbeddingBlock.Reported =>
        resolveReported(file,reported,watch,events,store.waited.use(read => IO.blocking(read())),file.storage==Store.Postgres)(identity,(_,_) => ())
    }
  }

  private def identifyLaunch(file: ConfigFile,store: StoreLaunch,watch: EmbeddingIdentity.Watch,events: ManifestEvent => IO[Unit]): Resource[IO,Identified[StoreLaunch.Open]] = {
    val read=store.waited.use(identity)
    file.embedding match {
      case EmbeddingBlock.Declared(embedding) => Resource.eval(stage("identity",read.flatMap { observed => IO.blocking {
        val config=file.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding),None))
        val resolution=EmbeddingResolution.declared(config,observed.saved)
        new Identified(config,resolution,told => Resource.pure(EmbeddingIdentity.declared(resolution,told)),observed.resolve(resolution))
      }}))
      case reported: EmbeddingBlock.Reported =>
        resolveReported(file,reported,watch,events,read,true)(_.saved,(observed,resolution) => observed.resolve(resolution))
    }
  }

  private def resolveReported[S,A](file: ConfigFile,reported: EmbeddingBlock.Reported,watch: EmbeddingIdentity.Watch,events: ManifestEvent => IO[Unit],
      read: IO[S],waitFirst: Boolean)(saved: S => Option[AdoptedManifest],open: (S,EmbeddingResolution) => A): Resource[IO,Identified[A]] = {
    def withProvider(observation: IO[S]): Resource[IO,Identified[A]] =
      EmbeddingIdentity.service(reported,watch,events).adaptError(StartFailure.staged("config")).evalMap { service =>
        stage("identity",observation.flatMap { found =>
          EmbeddingIdentity.resolve(file,IO.pure(saved(found)),service).map { resolved =>
            new Identified(resolved.config,resolved.resolution,told => EmbeddingIdentity.bound(resolved,service,told).adaptError(StartFailure.staged("identity")),open(found,resolved.resolution))
          }
        })
      }
    if(waitFirst) Resource.eval(stage("identity",read)).flatMap(found => withProvider(IO.pure(found)))
    else withProvider(read)
  }

  private[chronicle] def strict(file: ConfigFile,graph: Module,operation: StoreLaunch.Command,watch: EmbeddingIdentity.Watch,told: String => Unit): IO[Boolean] =
    StoreModules.launch(file,graph,Store.activation(file.storage)).flatMap { store =>
      Resource.eval(stage(operation.name,IO.defer(store.admit(operation)))) *>
        identifyLaunch(file,store,watch,_ => IO.unit).flatMap { found =>
          Resource.suspend(IO(found.opened.strict(found.config,operation,told))).adaptError(StartFailure.staged(operation.name))
        }
    }.use(run => stage(operation.name,run))
  private[chronicle] def servingActivation(file: ConfigFile): Activation =
    Store.activation(file.storage) ++ SearchDoor.activation(file.search) ++
      Activation(StandardAxis.World -> StandardAxis.World.Real) ++ PasswordInput.activation(PasswordInput.Files)

  /** `serve` and `serve-standby` from the configuration's read on: the stages `database-wait` and `identity`
    * ([[identified]]), the HTTP client and the object graph over the resolved configuration and the bound identity
    * (`graph`: ChroniclePlugin and the registered store modules), the archive's start, and serving. `watch`: how a
    * reported identity's binding watches its service (in production [[EmbeddingIdentity.Watch.production]]).
    *
    * The lines of the start, the ledger's decision among them, go to the service log once the server listens: a start
    * that fails prints only its failure, after the lines of the accounts that it had ended by then, which nothing else
    * records ([[listen]]). The transitions of the binding (the service reports another manifest, cannot
    * be asked, reports the bound manifest again) are logged from the end of the start on, one line each as they
    * happen; those before it are logged then ([[transitionQueue]]). */
  private[chronicle] def served(file: ConfigFile,workersEnabled: Boolean,watch: EmbeddingIdentity.Watch,graph: Module): IO[ExitCode] =
    served(file,workersEnabled,watch,graph,IO.unit)
  private def served(file: ConfigFile,workersEnabled: Boolean,watch: EmbeddingIdentity.Watch,graph: Module,settle: IO[Unit]): IO[ExitCode] =
    runServing[Unit,Unit](file,workersEnabled,graph,settle)(
      (activation,events) => StoreModules.process(file,graph,activation).flatMap(store => identified(file,store,watch,events)),
      (input,activation,_,_,run) => ChronicleInjector().produceGet[RuntimeServices](input,activation).toCats[IO]
        .use(runtime => untilFault(IO.never)(run(new Built(runtime,None,())))),
      (_,_) => IO.unit)

  private final class Built[A](val runtime: RuntimeServices,val started: Option[List[String]],val root: A)
  private final class Selected[A](val runtime: RuntimeServices,val root: A)
  // Cross the wiring stage without giving the store's own fault a wiring label.
  private final case class OwnedStoreFault(error: Throwable) extends RuntimeException with scala.util.control.NoStackTrace
  private def untilFault(faulted: IO[Nothing])(serve: IO[Nothing]): IO[Nothing] =
    IO.race[Nothing,Nothing](faulted,serve).map(_.merge)

  private[chronicle] def servedOwned[A: Tag](file: ConfigFile,workersEnabled: Boolean,watch: EmbeddingIdentity.Watch,graph: Module,
      inspect: Set[DIKey] => IO[Unit],listening: (InetSocketAddress,A) => IO[Unit]): IO[ExitCode] =
    servedOwned[A](file,workersEnabled,watch,graph,inspect,listening,IO.unit)
  private def servedOwned[A: Tag](file: ConfigFile,workersEnabled: Boolean,watch: EmbeddingIdentity.Watch,graph: Module,
      inspect: Set[DIKey] => IO[Unit],listening: (InetSocketAddress,A) => IO[Unit],settle: IO[Unit]): IO[ExitCode] =
    stage("config",IO(listener(file.listenHost,file.listenPort))) *> runServing[(StoreLaunch,StoreLaunch.Open),A](file,workersEnabled,graph,settle)(
      (activation,events) => StoreModules.launch(file,graph,activation).flatMap { store =>
        identifyLaunch(file,store,watch,events).map(found => new Identified(found.config,found.resolution,found.bound,(store,found.opened)))
      },
      (input,activation,found,identity,run) => {
        val (store,open)=found.opened
        val selected = input.overriddenBy(new ModuleDef { make[StoreLaunch].fromValue(store) }) ++ new ModuleDef {
          make[Selected[A]].from { (runtime: RuntimeServices,root: A) => new Selected(runtime,root) }
        }
        nativeGraph[A](selected,activation,open.serving(found.config,identity),inspect,run)
      },listening)

  private def nativeGraph[A: Tag](input: Module,activation: Activation,serving: StoreLaunch.Serving[?],
      inspect: Set[DIKey] => IO[Unit],run: Built[A] => IO[Nothing]): IO[Nothing] = {
    def held[S](selected: StoreLaunch.Serving[S]): IO[Nothing] = Deferred[IO,S].flatMap { ready =>
      val graph=input ++ selected.binding(ready.get)
      val injector=ChronicleInjector()
      val inputPlan=PlannerInput(graph,Roots(DIKey[Selected[A]]),activation)
      val reviewed=IO.fromEither(injector.plan(inputPlan).left.map(_ => DomainError("internal","the selected serving graph cannot be planned")))
        .flatMap(planned => inspect(planned.keys.toSet))
      reviewed *> selected.start.adaptError(StartFailure.staged("migrate")).use { started => Deferred[IO,Throwable].flatMap { failed =>
        val wired=Resource.eval(ready.complete(started.value)) *> injector.produceGet[Selected[A]](graph,activation).toCats[IO]
        def unfailed(work: => IO[Nothing]): IO[Nothing] = failed.tryGet.flatMap(_.fold(work)(IO.raiseError[Nothing]))
        val fault=started.faulted.adaptError { case error => OwnedStoreFault(error) }.onError { case error => failed.complete(error).void }
        /** A fault raised during graph acquisition takes effect when the in-flight step returns: acquired resources are
          * released without admitting the listener and serving fails with the store's own error. */
        untilFault(fault)(unfailed(wired.use(result => unfailed(run(new Built(result.runtime,Some(started.lines),result.root))))))
      } }
    }
    held(serving)
  }

  private def runServing[S,A](file: ConfigFile,workersEnabled: Boolean,graph: Module,settle: IO[Unit])(
      prepare: (Activation,ManifestEvent => IO[Unit]) => Resource[IO,Identified[S]],
      build: (Module,Activation,Identified[S],EmbeddingIdentity,Built[A] => IO[Nothing]) => IO[Nothing],
      listening: (InetSocketAddress,A) => IO[Unit]): IO[ExitCode] =
    transitionQueue.flatMap { events =>
      val activation=servingActivation(file)
      val started=new java.util.concurrent.ConcurrentLinkedQueue[String]()
      val line: String => Unit = text => { started.add(text); () }
      prepare(activation,events.offer).use { found => found.bound(line).use { identity =>
        val config=found.config
        stage("wiring",ModelHttp.client(config).use { client =>
          build(servingGraph(graph,config,client,identity),activation,found,identity,built => {
            val services=built.runtime
            val initialize=built.started.fold(start(services.lifecycle,services.declaration,line))(reports => IO(reports.foreach(line)))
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
              transitions(events,services.logger).background.surround(IO.defer(listen(config,services,workersEnabled,started.toArray(Array.empty[String]).toList,settle,
                address => listening(address,built.root))))
          })
        }).adaptError {
          case StartFailure.StageFailure("wiring",_,OwnedStoreFault(error)) => error
        }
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
  private[chronicle] def serve(config: Config,s: RuntimeServices,workersEnabled: Boolean,startLines: List[String] = Nil): IO[Nothing] =
    listen(config,s,workersEnabled,startLines,IO.unit,_ => IO.unit)

  /** The listener and its workers, without a process's failure reporter. Before anything is bound, in every mode
    * that serves and on every store, the accounts that nobody can sign in to are ended (Http.reconcileAccounts): the
    * archive's start has installed the declaration by then, and no request is accepted before. Each account so ended
    * is a line of the service log at once, whatever becomes of the start afterwards; a reconciliation that fails
    * fails the start in the stage `accounts`, and the next start ends what it left. Only the standalone process
    * settles its pending diagnostics at bind; `listening` runs after the start has been logged, inside the listener's
    * lifetime. */
  private[chronicle] def listen(config: Config,s: RuntimeServices,workersEnabled: Boolean,startLines: List[String],settle: IO[Unit],listening: InetSocketAddress => IO[Unit]): IO[Nothing] = stage("accounts",s.http.accountPlane.use { accounts => for {
    _ <- s.http.reconcileAccounts(accounts)
    _ <- reportAccounts(s,accounts)
    (host,port) = listener(config.listenHost,config.listenPort)
    // The loop of the models' readings (ModelsMount.recording), from here to the listener's end: it stops after the
    // worker and the listener, and writes its last minute while the pool is open.
    _ <- stage("models",s.models.recording(line => IO(s.logger.log(izumi.logstage.api.Log.Level.Info)(izumi.logstage.api.Log.Message.raw(s"chronicle $line")))).surround(stage("bind",EmberServerBuilder.default[IO].withHost(host).withPort(port).withMaxConnections(128).withMaxHeaderSize(16384).withHttpWebSocketApp(ws => s.http.routes(ws,accounts).orNotFound).build.use { server =>
      settle *> IO(s.logger.info(s"chronicle listening address=${server.address} workersEnabled=$workersEnabled")) *>
        IO(startLines.foreach(line => s.logger.info(s"chronicle start $line"))) *>
        // The configured claim order, once serving (a failed start prints only its failure line): the evidence of the mode.
        IO(s.logger.log(izumi.logstage.api.Log.Level.Info)(izumi.logstage.api.Log.Message.raw(ClaimOrder.startLine(config)))) *>
        IO(ProviderBackoff.startLine(config).foreach(line => s.logger.log(izumi.logstage.api.Log.Level.Info)(izumi.logstage.api.Log.Message.raw(line)))) *>
        listening(server.address) *> stage("serve",background(workersEnabled,s.worker.run))
    },Some(config.listenPort))))
    never <- IO.never[Nothing]
  } yield never })
}
