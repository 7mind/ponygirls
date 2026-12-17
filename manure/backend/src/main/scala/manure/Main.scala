package manure

import cats.effect.{ExitCode,IO,Resource}
import cats.effect.std.Semaphore
import cats.syntax.all.*
import com.comcast.ip4s.{Host,Port}
import distage.*
import manure.plugins.{ManurePlugin,RuntimeServices,StorageWiring,StoreModules}
import manure.storage.clickhouse.StoreCollection
import manure.storage.{ConfinedDirectory,RelativeName,RootLease,RootLocked,TransferFailure,TransferRoot}
import ponygirls.auth.CredentialGate
import ponygirls.clickhouse.EngineConfig
import ponygirls.runtime.{CatsIOInjector,ProductionLauncher,ServerCommand,StartFailure}
import ponygirls.runtime.StartFailure.{StageFailure,stage,staged,unstage}
import ponygirls.retrieval.{EmbeddingService,RetrievalError}
import ponygirls.retrieval.postgres.MissingTemporaryPrivilege
import ponygirls.storage.{Files as PayloadFiles,Store}
import org.http4s.ember.server.EmberServerBuilder
import scala.concurrent.duration.*
import java.nio.file.{Files,Path,NoSuchFileException}
import io.circe.Json

final class Main extends ServerCommand:
  import Main.*
  private val unobserved = StartFailure.Unobserved(error => System.err.println(StartFailure.line("manure","background",StartFailure.classify(error,category),None)))
  def reportFailure(error: Throwable): Unit = unobserved.report(error)
  def execute(args: List[String]): IO[ExitCode] = executeWith(args,standardError)
  private def ready(origin: String,port: Int): IO[Unit] = IO(unobserved.settle(None)) *> reportReady(origin,port)
  private def executeWith(args: List[String],errorLog: String => IO[Unit]): IO[ExitCode] = unobserved.around { args match
    case List("check-casefold") => IO.blocking(UnicodeCaseFoldProbe.main(Array.empty[String])).as(ExitCode.Success)
    case List("serve",path) => runServer(path,ready).as(ExitCode.Success)
    case List("check-config",path) => stage("config",servingConfig(path)).flatMap(_ => IO.println("MANURE_CONFIG_OK")).as(ExitCode.Success)
    case List("migrate",path) => stage("config",IO.blocking(Config.load(Path.of(path)))).flatMap(config => buildResources(config,false,config.rootAuthority.map(RootAuthorityProvider.kubernetes),SearchEmbedding.Watch.production,standardError).use(_ => IO.unit)).as(ExitCode.Success)
    case List(StoreCollection.Stage,path) => stage(StoreCollection.Stage,IO.blocking(Config.load(Path.of(path)))
      .flatMap(StoreCollection.command)).flatMap(report => IO.println(report.line)).as(ExitCode.Success)
    case List("migrate-store",path) => stage("migrate-store",IO.blocking(Config.load(Path.of(path))).flatMap(config =>
      StoreCommands.migrate(config,activation(config)) *> IO.println("MANURE_STORE_MIGRATION_COMPLETE"))).as(ExitCode.Success)
    case List("plan-root-identity",path,output,evidence) => stage("plan-root-identity",for
      config <- IO.blocking(Config.load(Path.of(path)))
      store <- migration(config)
      plan <- RootIdentityMigration.prepare(config,store,RootAuthorityProvider.configured(config),evidence)
      _ <- IO.blocking(RootMigrationPlan.writeNew(plan,Path.of(output)))
      _ <- IO.println(Json.obj("status" -> Json.fromString("planned-not-applied"),"planSha256" -> Json.fromString(plan.sha256)).noSpaces)
    yield ExitCode.Success)
    case List("migrate-root-identity",path,input,expected) => stage("migrate-root-identity",for
      config <- IO.blocking(Config.load(Path.of(path)))
      store <- migration(config)
      plan <- IO.blocking(RootMigrationPlan.read(Path.of(input)))
      result <- RootIdentityMigration.applyPlan(config,store,RootAuthorityProvider.configured(config),plan,expected,RootMigrationCheckpoints.quiet)
      _ <- IO.println(Json.obj("status" -> Json.fromString(if result.replayed then "replayed" else "applied"),"planSha256" -> Json.fromString(result.planSha256),"contextRefreshed" -> Json.fromBoolean(result.contextRefreshed)).noSpaces)
    yield ExitCode.Success)
    case List("--config",path) => runServer(path,ready).as(ExitCode.Success)
    case _ => IO.println("usage: manure-server serve CONFIG.json | migrate CONFIG.json | migrate-store CONFIG.json | collect-store CONFIG.json | check-config CONFIG.json | --config CONFIG.json | plan-root-identity CONFIG.json PRIVATE_PLAN.json PRIOR_VOLUME_EVIDENCE | migrate-root-identity CONFIG.json PRIVATE_PLAN.json EXPECTED_SHA256").as(ExitCode.Error)
  }(safeFailure(_,errorLog,unobserved))

object Main extends ProductionLauncher[Main]("manure",Set("serve","--config")):
  private[manure] def runWithError(args: List[String],errorLog: String => IO[Unit]): IO[ExitCode] =
    withCommand(_.executeWith(args,errorLog))
  /** Enumerated category by exact failure type only; never message, path or cause detail. StartFailure walks causes and
    * suppressed exceptions: distage wraps any provisioning-step failure into izumi.* (ProvisioningException) with no
    * cause and the actual failure attached only as a SUPPRESSED exception (FailedProvision.toThrowable). A
    * constructor-time credential failure must classify by its own category, never as "wiring": a misprovisioned
    * password hash file is a config failure even though it surfaces during graph acquire.
    */
  private val domainCategory: StartFailure.Known =
    case a: ponygirls.auth.AccountFailure => (a.code,a.code)
    // These configuration refusals name only fixed keys and adapters, never values.
    case f: TransferFailure => (f.code,f.detail)
    case f: FilesConfigurationFailure => ("configuration",f.detail)
    case DomainError(EmbeddingIdentity.Refused,_) => (EmbeddingIdentity.Refused,EmbeddingIdentity.RefusedMessage)
    case d: DomainError => (d.code,d.code)
    // The embedding service's side of a start (`model-identity-unknown`, `config`): the fixed code, never the detail.
    case MissingTemporaryPrivilege(cause) => ("config", cause.getMessage)
    case r: RetrievalError => (r.code,r.code)
    case n: manure.storage.NativeFailure => ("posix-" + n.errno(),"native call failed")
    case _: RootLocked => ("root-locked","root locked")
    case _: java.nio.file.FileSystemException => ("filesystem","file system failure")
    case _: java.io.IOException => ("io","input/output failure")
    case _: IllegalArgumentException => ("configuration","invalid configuration")
  private val category = StoreCollection.known.orElse(StorageWiring.known).orElse(domainCategory)
  private def activation(config: Config): Activation = Store.activation(config.store match
    case StoreConfig.Postgresql => Store.Postgres
    case _: StoreConfig.ClickHouse => Store.ClickHouse
    case _: StoreConfig.Mongo => Store.Mongo
    case StoreConfig.Memory => Store.Memory) ++ PayloadFiles.activation(config.files)
  private def migration(config: Config): IO[Resource[IO,RootMigrationStore]] =
    val selected = activation(config)
    IO(Require(config.files == PayloadFiles.Filesystem,"root-migration-unsupported")) *> StoreModules.process(config,false,selected).map { process =>
      Require(process.persistent,"root-migration-unsupported")
      StoreModules.migration(config,selected)
    }
  /** The cause a failed command reports and the one line it ends with: the stage that failed and the code of the
    * cause. A failure of the store itself keeps its own code at every stage: the JDBC runtime's, or the class's code
    * of a classified failure (`unit-too-long`, `unit-too-large`, `conflict-with-writer`, `outcome-unknown`). */
  private[manure] def failureLine(error: Throwable): (Throwable,String) =
    val (label,port,cause) = error match
      // The other unstaged database work is start-up's initialization unit of work after `schema`; its domain
      // refusals stay raw for Main.resources callers, its own failures are the database's.
      case own if StorageWiring.failure(own) => ("database",None,own)
      case other => unstage(other)
    val classified = StartFailure.classify(cause,category)
    val failure = if classified.code == StartFailure.Internal && cause.getClass.getName.startsWith("izumi.") then classified.copy(code = "wiring") else classified
    // Enumerated stage/category and fixed text ONLY. No stack/cause/SQL/path/provider detail.
    (cause,StartFailure.line("manure",label,failure,port))
  private def safeFailure(error: Throwable,errorLog: String => IO[Unit],unobserved: StartFailure.Unobserved): IO[ExitCode] =
    val (cause,line) = failureLine(error)
    (IO(unobserved.settle(Some(cause))) *> errorLog(line)).as(ExitCode.Error)
  /** The first database use: its JDBC, credential and admission failures are the database stage's, while its domain
    * refusals stay raw (Main.resources callers match them). */
  private val firstUse: PartialFunction[Throwable,Throwable] =
    case error if !error.isInstanceOf[DomainError] && !error.isInstanceOf[StageFailure] => StageFailure("database",None,error)
  /** Where a start writes its lines, and a server the lines of its embedding identity: the process's standard error,
    * as the indexing events. */
  private val standardError: String => IO[Unit] = line => IO(System.err.println(line))
  /** The embedding service the configuration names, for the life of the server; `lines` is told each transition of
    * its binding. Nothing is asked of it here. */
  private def embedding(config: Config,watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,Option[EmbeddingService]] = config.embedding match
    case None => Resource.pure(None)
    case Some(settings) => SearchEmbedding.service(settings,watch,event => lines("manure " + event.line)).map(Some(_))
  /** Acquisition order is security-critical: the filesystem claim and lease (or the selected store's writer guard)
    * precede migrations, recovery, HTTP and workers. Release reverses that order, awaiting uncancelable JDBC and
    * streamed payload cleanup before releasing the guard:
    * the files of answers that were made and never read are closed by [[Http.end]],
    * first of all that is released here.
    */
  def resources(config: Config): Resource[IO,RuntimeServices] = buildResources(config,true,config.rootAuthority.map(RootAuthorityProvider.kubernetes),SearchEmbedding.Watch.production,standardError)
  private[manure] def resourcesWithAuthority(config: Config,provider: RootAuthorityProvider): Resource[IO,RuntimeServices] = buildResources(config,true,Some(provider),SearchEmbedding.Watch.production,standardError)
  /** `serve`'s resources whose binding asks its embedding service at `watch`, where production has
    * [[SearchEmbedding.Watch.production]], and whose lines are given to `lines`, where production has the standard
    * error. */
  private[manure] def resourcesWatching(config: Config,watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,RuntimeServices] =
    buildResources(config,true,config.rootAuthority.map(RootAuthorityProvider.kubernetes),watch,lines)
  /** `recover` is `serve`; without it (`migrate`) no embedding service is built and none is asked: the index is
    * brought up without a profile, and the manifest's ledger is neither read nor written. `lines` is given what the
    * start writes beside its failure, and afterwards each transition of the embedding service's binding. */
  private[manure] def buildResources(config: Config,recover: Boolean,provider: Option[RootAuthorityProvider],watch: SearchEmbedding.Watch,lines: String => IO[Unit]): Resource[IO,RuntimeServices] =
    buildResources(config,recover,provider,embedding(config,watch,lines),lines,identity)
  private def buildResources(config: Config,recover: Boolean,provider: Option[RootAuthorityProvider],
    embeddings: => Resource[IO,Option[EmbeddingService]],lines: String => IO[Unit],clickHouseLimits: EngineConfig => EngineConfig): Resource[IO,RuntimeServices] = for
    storeFiles <- Resource.eval(Option.when(config.files == PayloadFiles.InStore)(
      stage("config",IO(config.validate()) *> StoreModules.storeFiles(config,activation(config)))).sequence)
    selected = activation(config)
    process <- Resource.eval(StoreModules.process(config,recover,selected,clickHouseLimits))
    (files,lease) <- storeFiles match
      case Some(backend) => backend.lease.map(value => (Option.empty[RootDirectories],value))
      case None => RootDirectories.resource(config,recover,process.lease).map(value => (Some(value),value.lease))
    _ <- Resource.eval(stage("database-wait",process.await))
    // The process's one pool (restart-robustness spec §5); `migrate` opens the compatible pool on use (one connection).
    storage <- process.connect.adaptError(staged("database"))
    models <- if recover then embeddings.adaptError(staged("embedding")) else Resource.pure[IO,Option[EmbeddingService]](None)
    gate <- Resource.eval(Semaphore[IO](1L))
    credentials <- CredentialGate.resource
    graph <- Resource.make(IO.pure(CatsIOInjector().produceGet[RuntimeServices](new ModuleDef {
      include(ManurePlugin)
      include(storage)
      make[Config].fromValue(StoreModules.withPayloadLimits(config))
      files.foreach(value => make[ConfinedDirectory].fromValue(value.payload))
      storeFiles.foreach(value => include(value.bindings))
      make[RootLease].fromValue(lease)
      make[Option[RootDirectories]].fromValue(files)
      make[Option[RootAuthorityProvider]].fromValue(provider)
      make[Option[EmbeddingService]].fromValue(models)
      make[Semaphore[IO]].fromValue(gate)
      make[CredentialGate].fromValue(credentials)
    },selected)))(_ => IO.unit)
    // distage Lifecycle remains scoped inside the outer resource ownership graph.
    services <- Resource.make(stage("wiring",graph.acquire))(graph.release).evalMap(inner => stage("wiring",graph.extract(inner).fold(identity,IO.pure)))
    opening <- Resource.eval(startupWithLease(config,recover,provider,files,lease,services.binding,services.accounts,services.artifacts,services.searchStore,services.embedding,lines))
    _ <- services.embedding.bind(opening).adaptError(staged("embedding"))
    _ <- Resource.eval(IO.whenA(recover && !services.models.available)(lines("manure: models view: not on this store")))
    // The files that answers still hold open are closed here (`Http.end`): after whatever served the answers has
    // stopped, since a server is used inside this resource and ends before it, and before the graph, the pool and
    // the payload root are released, which is the order of this list reversed. The root refuses to close while a
    // file of it is open.
    _ <- Resource.onFinalize(services.http.end)
  yield services
  /** Start-up over the stores of a wired service, from its first use of the store to the last step before it serves,
    * in the order `buildResources` documents: the read-only observation, the check of payload placement and ownership,
    * the schema, offline index maintenance, the decision about the manifest of the embedding service ([[SearchEmbedding.decide]]),
    * the unit of the binding, which after the ownership check records that decision and opens the index under
    * it, recovery, the projection. Every start goes through it, whichever store the wiring picked. Its answer is what
    * the index was opened under, with the decision about the manifest and its adoption as the unit of the binding
    * recorded them, for [[SearchEmbedding.bind]] once the start is done: None for a server without an embedding
    * service.
    */
  private[manure] def startup(config: Config,recover: Boolean,provider: Option[RootAuthorityProvider],files: RootDirectories,
    store: RootBindingStore,accounts: Accounts,artifacts: Artifacts,search: SearchStore,embedding: SearchEmbedding): IO[Option[IndexOpening]] =
    startup(config,recover,provider,files,store,accounts,artifacts,search,embedding,standardError)
  /** The line of a start whose recovery passed artifacts by because the store ended their unit of work as too long:
    * how many were left as they are, and the code ([[Artifacts.reconcile]]). */
  private[manure] def passedByLine(left: Int): String =
    s"manure warning stage=reconcile left=$left code=${ponygirls.storage.StorageFailureClass.UnitTooLong.code}"
  /** That start-up, with the lines it writes beside its failure given to `lines`: the process's standard error. */
  private[manure] def startup(config: Config,recover: Boolean,provider: Option[RootAuthorityProvider],files: RootDirectories,
    store: RootBindingStore,accounts: Accounts,artifacts: Artifacts,search: SearchStore,embedding: SearchEmbedding,lines: String => IO[Unit]): IO[Option[IndexOpening]] =
    startupWithLease(config,recover,provider,Some(files),files.lease,store,accounts,artifacts,search,embedding,lines)

  /** Filesystem verification is read-only on the store and precedes schema and recovery. The returned check is run
    * again in the initialization unit, immediately before adopting or comparing a binding. */
  private def checkFilesystem(config: Config,recover: Boolean,provider: Option[RootAuthorityProvider],files: RootDirectories,
    observation: RootOwnershipState): IO[RootBindingUnit => Unit] =
    val directory = files.payload
    val control = files.control
    RootOwnership.verify(config,files,observation,provider).flatMap { ownership => IO.blocking {
      ownership.revalidate(directory)
      observation.destination match
        case Some(record) if recover || record.source.nonEmpty =>
          ImportReceipt.validate(config,directory,control.getOrElse(throw DomainError("migration-required")),record,observation.binding.isEmpty,recover,ownership.imported)
        case _ => ()
      if recover then
        observation.destination match
          // A matching existing binding already establishes this root's domain
          // ownership. Empty metadata can follow a committed last-row delete
          // whose filesystem cleanup was interrupted; normal orphan recovery is
          // then required. Without persistent ownership enforcement an existing
          // row cannot authorize that cleanup, even if it was once legitimate.
          case None if observation.emptyArtifacts && (observation.binding.isEmpty || ownership.binding.isEmpty) =>
            val unexpected=Vector("staging","live").exists { name =>
              try directory.tree(RelativeName.parse(name),config.limits.cleanupEntries,68).nonEmpty
              catch case _: NoSuchFileException => false
            }
            Require(!unexpected,"migration-required")
          case _ => ()
      (unit: RootBindingUnit) => if recover then
        // Both physical claims remain held; validate again before the first insert.
        ownership.revalidate(directory)
        control.foreach(_.physicalIdentity)
        ownership.binding.foreach { binding =>
          val bytes=binding.bytes
          if observation.binding.isEmpty then unit.adopt(binding)
          Require(unit.stored.exists(java.util.Arrays.equals(_,bytes)), "migration-required")
        }
    }}

  private def startupWithLease(config: Config,recover: Boolean,provider: Option[RootAuthorityProvider],files: Option[RootDirectories],
    lease: RootLease,store: RootBindingStore,accounts: Accounts,artifacts: Artifacts,search: SearchStore,
    embedding: SearchEmbedding,lines: String => IO[Unit]): IO[Option[IndexOpening]] = for
    observation <- store.observe().adaptError(firstUse)
    check <- files match
      case Some(value) => IO.blocking(TransferRoot.requireOwner(value.payload,observation.transferOwner)) *>
        checkFilesystem(config,recover,provider,value,observation)
      case None => IO {
        Require(provider.isEmpty,"root-binding-policy")
        // A filesystem binding or import cannot become store-backed merely by changing the setting.
        Require(observation.binding.isEmpty && observation.destination.isEmpty && observation.migration.isEmpty && observation.transferOwner.isEmpty,"migration-required")
        (unit: RootBindingUnit) => Require(unit.stored.isEmpty,"migration-required")
      }
    _ <- stage("schema",IO.blocking(lease.validate()) *> store.migrate() *> search.prepareIndex())
    opening <- stage("embedding",embedding.decide(search))
    _ <- store.initialize(check)
    _ <- opening.toList.flatMap(decided => SearchEmbedding.lines(decided.decision)).traverse_(line => lines("manure " + line))
    _ <- stage("auth",if recover then accounts.initialize() else IO.unit)
    passedBy <- stage("reconcile",if recover then artifacts.initialize() else IO.pure(0))
    _ <- if passedBy > 0 then lines(passedByLine(passedBy)) else IO.unit
    _ <- stage("projection",if recover then search.reproject() else IO.unit)
  yield opening
  /** A configured asset directory that does not exist would answer every request that needs it with a JSON not-found, so `serve`
    * refuses to start. `check-config` stays free of filesystem access and does not look. */
  private def requireAssetDirectories(config: Config): IO[Unit] = IO.blocking {
    Vector("dashboard-dir-missing" -> config.dashboardDir,"unlock-shell-dir-missing" -> config.unlockShellDir,"viewer-dir-missing" -> config.viewerDir)
      .foreach((code,directory) => directory.foreach(path => Require(Files.isDirectory(path),code)))
  }
  /** The listen address; the config stage validates it before anything starts. */
  private def listener(config: Config): (Host,Port) =
    (Host.fromString(config.listenAddress).getOrElse(throw DomainError("bad-envelope")),Port.fromInt(config.port).getOrElse(throw DomainError("bad-envelope")))
  def runServer(path: String): IO[Unit] = runServer(path,reportReady)
  private def reportReady(origin: String,port: Int): IO[Unit] =
    IO.println("MANURE_READY " + Json.obj("apiOrigin" -> Json.fromString(origin),"port" -> Json.fromInt(port),"pid" -> Json.fromLong(ProcessHandle.current().pid())).noSpaces)
  private def servingConfig(path: String): IO[(Config,(Host,Port))] = IO.blocking {
    val config = Config.load(Path.of(path))
    (config,listener(config))
  }
  private[manure] def runServer(path: String,ready: (String,Int) => IO[Unit]): IO[Unit] =
    runServer(path,ready,IO.sleep(StoreCollection.Interval),standardError,identity)
  private[manure] def runServer(path: String,ready: (String,Int) => IO[Unit],collectionDelay: IO[Unit],
    collectionLog: String => IO[Unit],clickHouseLimits: EngineConfig => EngineConfig): IO[Unit] = stage("config",servingConfig(path)).flatMap { (config,address) =>
    serve(config,address,embedding(config,SearchEmbedding.Watch.production,standardError),ready,collectionDelay,collectionLog,clickHouseLimits)
  }
  /** In-process serving takes its own declared embedding provider and readiness signal, not the command's
    * process-wide failure reporter. Never open a persistent store or a payload root with this provider. */
  private[manure] def serveMemory(config: Config,embeddings: => Resource[IO,EmbeddingService],ready: IO[Unit]): IO[Unit] =
    stage("config",IO {
      Require(config.store == StoreConfig.Memory && config.files == PayloadFiles.InStore &&
        config.loopbackDev && config.listenAddress == "127.0.0.1" && config.apiOrigin.host == config.listenAddress &&
        config.apiOrigin.port == config.port && config.embedding.exists(_.identity.isInstanceOf[EmbeddingIdentity.Declared]),"bad-envelope")
      listener(config)
    }).flatMap { address =>
      serve(config,address,embeddings.map(Some(_)),(_,_) => ready,IO.sleep(StoreCollection.Interval),standardError,identity)
    }
  private def serve(config: Config,address: (Host,Port),embeddings: => Resource[IO,Option[EmbeddingService]],
    ready: (String,Int) => IO[Unit],collectionDelay: IO[Unit],collectionLog: String => IO[Unit],clickHouseLimits: EngineConfig => EngineConfig): IO[Unit] =
    stage("assets",requireAssetDirectories(config)) *>
      buildResources(config,true,config.rootAuthority.map(RootAuthorityProvider.kubernetes),embeddings,standardError,clickHouseLimits).use { services =>
    val sweeper = (IO.sleep(config.sweepInterval) *> services.artifacts.sweep().void.handleErrorWith(_ => IO.unit)).foreverM
    val indexer = services.worker.run
    // The loop that writes the models' readings: none for a lexical-only server. It is cancelled with the two above,
    // and what it writes then is written while the pool of `resources` is open.
    val models = services.models.loop.getOrElse(IO.never)
    val collection = services.storeCollector.run(collectionDelay,collectionLog)
    // Count admitted requests THROUGH response-stream finalization using the
    // standard http4s cancellation-safe middleware, not just response creation.
    // One additional transport slot is reserved for immediate bounded rejection.
    org.http4s.server.middleware.MaxActiveRequests.httpApp[IO](config.maxConnections.toLong,services.http.overloaded).flatMap { admission =>
    stage("bind",EmberServerBuilder.default[IO]
      .withHost(address._1).withPort(address._2)
      .withMaxConnections(math.min(Int.MaxValue.toLong,config.maxConnections.toLong+1).toInt).withMaxHeaderSize(16384)
      .withRequestHeaderReceiveTimeout(config.requestTimeout).withIdleTimeout(config.requestTimeout)
      .withShutdownTimeout(config.requestTimeout+5.seconds)
      .withHttpApp(admission(services.http.app)).build.use { server =>
        val port = server.address.getPort
        val effective = if config.port == 0 then
          val uri = java.net.URI.create(config.apiOrigin.value)
          config.apiOrigin.scheme + "://" + uri.getHost + ":" + port
        else config.apiOrigin.value
        IO(services.http.setBoundPort(port)) *> ready(effective,port) *>
          stage("serve",(sweeper,indexer,models,collection).parTupled.race(services.storeFault.signal).void)
      },Some(config.port))
    }
  }
