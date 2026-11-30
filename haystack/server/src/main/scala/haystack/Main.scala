package haystack

import cats.effect.{IO,IOApp,ExitCode,Resource}
import cats.syntax.all.*
import distage.*
import ponygirls.runtime.{DatabaseWait,JdbcDatabase,JdbcPoolSizing,CatsIOInjector,StartFailure}
import ponygirls.runtime.StartFailure.{stage,staged,unstage}
import ponygirls.retrieval.{EmbeddingClient,EmbeddingTelemetry,RetrievalProfile}
import haystack.auth.{Auth,AccountService,ImperativeRuntime}
import ponygirls.auth.{AccountFailure,PasswordHasher}
import haystack.storage.{HaystackStorage,ItemRepository}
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
        else stage("database-wait",IO.interruptibleMany(DatabaseWait.await(config.database,config.databaseStartWait,line=>System.err.println("haystack "+line)))) *>
          JdbcDatabase.service(config.database,poolSizing(config,address.nonEmpty)).adaptError(staged("database")).use { database=>
          // The one place that names the backend: everything after it knows the storage's ports only.
          val storage=PostgresStorage(database,config.retrieval.policy,profile(config),config.indexingPolicy)
          stage("migrate",storage.migrate(config.auth.activityProjectId)) *>
          address.fold(IO.unit)(serve(config,file,storage,_))
        }
      }.as(ExitCode.Success)
    case _=>IO.println("usage: haystack-server serve CONFIG.json | migrate CONFIG.json | check-config CONFIG.json").as(ExitCode.Error)
  })(failure)

  /** Fault texts are fixed only for configuration faults; a migration refusal is fixed text and a row count. */
  private val known:StartFailure.Known={
    case refused:MigrationRefused=>("migration-refused",refused.getMessage)
    case fault:Fault if fault.code=="config"=>(fault.code,fault.message)
    case fault:Fault=>(fault.code,fault.code)
    case account:AccountFailure=>(account.code,account.code)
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
  private def poolSizing(config:Config,serving:Boolean):JdbcPoolSizing=
    if(serving)config.databasePool else JdbcPoolSizing.compatible(config.database.limits)
  private def listener(config:Config):(Host,Port)=
    (Host.fromString(config.listenHost).getOrElse(throw Fault("config","invalid listen host")),Port.fromInt(config.listenPort).getOrElse(throw Fault("config","invalid port")))
  /** The embedding profile of the index: none without an embedding endpoint (a lexical-only server). */
  private def profile(config:Config):Option[RetrievalProfile]=config.retrieval.embedding.map(e=>RetrievalProfile(e.space,config.retrieval.policy.id))
  private def serve(config:Config,file:Path,storage:HaystackStorage,address:(Host,Port)):IO[Unit]=GracefulShutdown.resource.use(stop=>serveOwned(config,file,storage,address).race(stop).void)
  private def serveOwned(config:Config,file:Path,storage:HaystackStorage,address:(Host,Port)):IO[Unit]={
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
            IO(unobserved.settle(None)) *> IO.println("haystack: ready") *> stage("serve",(reload,services.retrieval.run(event=>IO.println("haystack: "+event.line))).parTupled.void)
          },Some(config.listenPort))
      })
    }yield()}
  }
}
