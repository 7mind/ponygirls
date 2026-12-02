package haystack

import cats.effect.{IO,IOApp,ExitCode,Resource}
import cats.syntax.all.*
import distage.*
import ponygirls.clickhouse.{ClickHouseEngine,ClickHouseFailure,ClickHouseStart,ClickHouseWait,EngineConfig}
import ponygirls.runtime.{DatabaseWait,JdbcDatabase,JdbcPoolSizing,CatsIOInjector,StartFailure}
import ponygirls.runtime.StartFailure.{stage,staged,unstage}
import ponygirls.retrieval.{EmbeddingClient,EmbeddingTelemetry,RetrievalError,RetrievalProfile}
import haystack.auth.{Auth,AccountService,ImperativeRuntime}
import ponygirls.auth.{AccountFailure,PasswordHasher}
import haystack.storage.{HaystackStorage,ItemRepository,PieceBounds,StoreMigration,StoreMigrationRefused,TransferRefused}
import haystack.storage.clickhouse.ClickHouseStorage
import haystack.storage.postgres.{MigrationRefused,PostgresStorage}
import haystack.application.ItemService
import haystack.http.{Http,LiveHub}
import haystack.retrieval.HaystackRetrieval
import haystack.domain.Fault
import org.http4s.ember.server.EmberServerBuilder
import com.comcast.ip4s.{Host,Port}
import java.nio.file.Path
import java.time.Clock
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.*

final class Services(val http:Http,val retrieval:HaystackRetrieval)
object Main extends IOApp {
  def run(args:List[String]):IO[ExitCode]=unobserved.around(args match{
    case List(command,path) if Set("serve","migrate","check-config").contains(command)=>
      stage("config",IO.blocking { val file=Path.of(path);val c=Config.load(file);Auth.load(c.auth);(file,c,Option.when(command=="serve")(listener(c))) }).flatMap { (file,config,address)=>
        if(command=="check-config")IO.unit
        else opened(config,address.nonEmpty).use { store=>
          stage("migrate",store.storage.migrate(config.auth.activityProjectId)) *>
          address.fold(IO.unit)(serve(config,file,store,_))
        }
      }.as(ExitCode.Success)
    case List("migrate-store",path)=>
      // Both sections, whatever `storage` selects: the tool reads the one and fills the other.
      stage("config",IO.blocking { val c=Config.load(Path.of(path));Auth.load(c.auth);(c,c.postgresql.getOrElse(throw Fault("config","invalid service configuration")),c.clickhouse.getOrElse(throw Fault("config","invalid service configuration"))) })
        .flatMap(migrateStore).as(ExitCode.Success)
    case _=>IO.println("usage: haystack-server serve CONFIG.json | migrate CONFIG.json | check-config CONFIG.json | migrate-store CONFIG.json").as(ExitCode.Error)
  })(failure)

  /** `migrate-store`: everything primary of the PostgreSQL store of the section `database` into the ClickHouse store of
    * the section `clickhouse`, which holds nothing ([[StoreMigration]], which sees the two storages' ports only). Both
    * stores are waited for and opened as a start opens the selected one: PostgreSQL as the process's one pool, opened on
    * use (one connection holds the export's snapshot; the comparison of the answers takes a few more for its reads),
    * ClickHouse as the process's one engine. Nothing of PostgreSQL is changed, neither a row nor its layout. Every
    * step and piece is one line on standard error; a signal stops the run before its next unit. */
  private def migrateStore(config:Config,source:PostgresqlConfig,target:ClickHouseConfig):IO[Unit]={
    def waitLine(line:String):Unit=System.err.println("haystack "+line)
    val stores=for{
      _<-Resource.eval(stage("database-wait",IO.interruptibleMany(DatabaseWait.await(source.database,source.startWait,waitLine)) *> IO.interruptibleMany(ClickHouseWait.await(target.endpoint,target.startWait,waitLine))))
      database<-JdbcDatabase.service(source.database,JdbcPoolSizing.compatible(source.database.limits)).adaptError(staged("database"))
      engine<-ClickHouseEngine.resource(EngineConfig.production(target.endpoint)).adaptError(staged("database"))
      stop<-GracefulShutdown.resource
    }yield (PostgresStorage(database,config.retrieval.policy,profile(config),config.indexingPolicy),ClickHouseStorage(engine,config.retrieval.policy,profile(config),config.indexingPolicy),stop)
    stores.use { (from,to,stop)=>
      val stopped=new java.util.concurrent.atomic.AtomicBoolean(false)
      val migration=new StoreMigration(from,to,config.auth.activityProjectId,PieceBounds.production,line=>IO(System.err.println("haystack migrate-store "+line)),_=>IO.unit,IO(stopped.get))
      // A signal is told at once, and takes effect before the run's next unit.
      (stop *> IO { stopped.set(true); System.err.println("haystack migrate-store stopping after the unit in progress") }).background.surround(migration.run).void
    }
  }

  /** The one place that names a backend: the storage of the store the configuration selects, opened for the process;
    * everything after it knows the storage's ports only. Either store is first waited for, bounded (stage
    * `database-wait`, restart-robustness spec §3), and then opened (stage `database`): PostgreSQL as the process's one
    * pool, ClickHouse as the process's one engine with production's bounds, which opens no connection of its own
    * before its first statement. The report lines of the wait and the stages are the same for both; the codes are
    * each store's. */
  /** The storage of the selected store, and what ends a serving process from below the ports: `fault` fails when the
    * store can no longer be continued from. The ClickHouse engine says so when its log contradicts itself
    * (`store-fault`: every unit fails from then on, and the service must stop, design 5.2 step 1); PostgreSQL has no
    * such state, and its `fault` never ends. */
  private final class Opened(val storage:HaystackStorage,val fault:IO[Nothing])
  private def opened(config:Config,serving:Boolean):Resource[IO,Opened]={
    def waitLine(line:String):Unit=System.err.println("haystack "+line)
    config.store match {
      case StoreConfig.Postgresql(section)=>
        Resource.eval(stage("database-wait",IO.interruptibleMany(DatabaseWait.await(section.database,section.startWait,waitLine)))) *>
          JdbcDatabase.service(section.database,poolSizing(section,serving)).adaptError(staged("database"))
            .map(database=>new Opened(PostgresStorage(database,config.retrieval.policy,profile(config),config.indexingPolicy),IO.never))
      case StoreConfig.ClickHouse(section)=>
        Resource.eval(stage("database-wait",IO.interruptibleMany(ClickHouseWait.await(section.endpoint,section.startWait,waitLine)))) *>
          ClickHouseEngine.resource(EngineConfig.production(section.endpoint)).adaptError(staged("database"))
            .map(engine=>new Opened(ClickHouseStorage(engine,config.retrieval.policy,profile(config),config.indexingPolicy),
              engine.faulted *> IO.raiseError(ClickHouseFailure(ClickHouseFailure.Kind.Fault))))
    }
  }

  /** Fault texts are fixed only for configuration faults; a migration refusal is fixed text and a row count. The
    * ClickHouse engine's own failures and its start wait's are named by the engine's module. A refusal of the index
    * or of the embedding client (`RetrievalError`) is named by its code, as a refusal of the accounts is, never by its
    * text, which may hold a value: a start that the index refuses says `conflict`, `invalid` or `config`. */
  private val known:StartFailure.Known=ClickHouseStart.known.orElse {
    case refused:MigrationRefused=>("migration-refused",refused.getMessage)
    case refused:TransferRefused=>(refused.refusal.code,refused.refusal.text)
    case refused:StoreMigrationRefused=>(refused.refusal.code,refused.refusal.text)
    case fault:Fault if fault.code=="config"=>(fault.code,fault.message)
    case fault:Fault=>(fault.code,fault.code)
    case account:AccountFailure=>(account.code,account.code)
    case retrieval:RetrievalError=>(retrieval.code,retrieval.code)
  }
  private def failure(error:Throwable):IO[ExitCode]={
    val (name,port,cause)=unstage(error)
    IO { unobserved.settle(Some(cause)); System.err.println(StartFailure.line("haystack",name,StartFailure.classify(cause,known),port)) }.as(ExitCode.Error)
  }
  /** IOApp's default prints the stack trace of a failure no fiber observed; one sanitized `background` line instead. */
  private val unobserved=new StartFailure.Unobserved(error=>System.err.println(StartFailure.line("haystack","background",StartFailure.classify(error,known),None)))
  override protected def reportFailure(error:Throwable):IO[Unit]=IO(unobserved.report(error))

  /** The process's one pool (restart-robustness spec §5): serving, the configured sizing; `migrate`, the compatible pool
    * opened on use (one connection), so a migration beside a serving process stays within the role's headroom. */
  private def poolSizing(section:PostgresqlConfig,serving:Boolean):JdbcPoolSizing=
    if(serving)section.pool else JdbcPoolSizing.compatible(section.database.limits)
  private def listener(config:Config):(Host,Port)=
    (Host.fromString(config.listenHost).getOrElse(throw Fault("config","invalid listen host")),Port.fromInt(config.listenPort).getOrElse(throw Fault("config","invalid port")))
  /** The embedding profile of the index: none without an embedding endpoint (a lexical-only server). */
  private def profile(config:Config):Option[RetrievalProfile]=config.retrieval.embedding.map(e=>RetrievalProfile(e.space,config.retrieval.policy.id))
  private def serve(config:Config,file:Path,store:Opened,address:(Host,Port)):IO[Unit]=GracefulShutdown.resource.use(stop=>serveOwned(config,file,store,address).race(stop).void)
  private def serveOwned(config:Config,file:Path,store:Opened,address:(Host,Port)):IO[Unit]={
    val storage=store.storage
    val client:Resource[IO,Option[EmbeddingClient]]=config.retrieval.embedding match{
      case None=>Resource.pure(None)
      case Some(endpoint)=>EmbeddingClient.resource(endpoint,config.retrieval.maxConcurrent,config.retrieval.maxQueued,EmbeddingTelemetry.noop).map(Some(_))
    }
    (client,ImperativeRuntime.resource(Clock.systemUTC(),PasswordHasher.Pbkdf2)).tupled.use { (embedding,imperative)=>for{
      initial<-stage("config",IO.blocking(Auth.load(config.auth)))
      reference=new AtomicReference[Either[Throwable,Auth]](Right(initial))
      getAuth=()=>reference.get().fold(throw _,identity)
      accounts=new AccountService(storage.accounts,getAuth,imperative,config.indexingPolicy)
      suspended<-stage("accounts",accounts.install(initial) *> accounts.suspended(initial))
      _<-IO.whenA(suspended>0)(IO.println(s"haystack: $suspended imperative accounts suspended (auth.accounts.enabled is off)"))
      hub<-LiveHub.create
      projection=new HaystackRetrieval(config.retrieval.policy,profile(config),storage.index,storage.background,embedding,config.retrieval.batchSize)
      _<-stage("projection",storage.initializeProjection)
      // Every reload is fail-closed; invalid/unreadable replacement config
      // revokes access until repaired, rather than retaining stale authority.
      reload=(IO.sleep(config.authReloadMs.millis) *> accounts.reloaded(IO.blocking { val next=Config.load(file);if(next.auth.activityProjectId!=config.auth.activityProjectId)throw haystack.domain.Fault("config","activity namespace mismatch");Auth.load(next.auth) }).flatMap(value=>IO(reference.set(value)))).foreverM
      graph=new ModuleDef{
        make[ItemRepository].fromValue(storage.items)
        make[LiveHub].fromValue(hub)
        make[ItemService].from((repo:ItemRepository,live:LiveHub)=>new ItemService(repo,(key,revision)=>live.changed(key,revision,accounts)))
        make[HaystackRetrieval].fromValue(projection)
        make[Http].from((service:ItemService,live:LiveHub)=>new Http(getAuth,service,live,config.webRoot,projection,accounts))
        make[Services]
      }
      _<-stage("wiring",CatsIOInjector().produceGet[Services](graph).use { services=>
        stage("bind",EmberServerBuilder.default[IO].withHost(address._1).withPort(address._2)
          .withShutdownTimeout(2.seconds).withMaxConnections(128).withMaxHeaderSize(16384).withMaxWebSocketMessageSize(1024*1024).withHttpWebSocketApp(ws=>services.http.routes(ws).orNotFound).build.use { _=>
            IO(unobserved.settle(None)) *> IO.println("haystack: ready") *> stage("serve",(reload,services.retrieval.run(event=>IO.println("haystack: "+event.line)),store.fault).parTupled.void)
          },Some(config.listenPort))
      })
    }yield()}
  }
}
