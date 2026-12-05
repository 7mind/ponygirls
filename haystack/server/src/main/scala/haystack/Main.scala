package haystack

import cats.effect.{IO,IOApp,ExitCode,Resource}
import cats.syntax.all.*
import distage.*
import ponygirls.clickhouse.{ClickHouseEngine,ClickHouseFailure,ClickHouseStart,ClickHouseWait,ClickHouseWaitFailure,EngineConfig}
import ponygirls.runtime.{DatabaseWait,JdbcDatabase,JdbcPoolSizing,CatsIOInjector,RuntimeFailure,StartFailure}
import ponygirls.runtime.StartFailure.{stage,staged,unstage,StageFailure}
import ponygirls.retrieval.{BoundEmbedding,EmbeddingTelemetry,ManifestLedger,RetrievalError,RetrievalProfile}
import haystack.auth.{Auth,AccountService,ImperativeRuntime}
import ponygirls.auth.{AccountFailure,PasswordHasher}
import haystack.storage.{HaystackStorage,IndexManifests,ItemRepository,ModelMeasurements,PieceBounds,Retirement,StoreImport,StoreMigration,StoreMigrationRefusal,StoreMigrationRefused,StoreReturn,TransferRefused}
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

/** `embedding`: the binding of the server's embedding service to the manifest its index is built with (its manifest,
  * its source, its state); none for a lexical-only server. */
final class Services(val http:Http,val retrieval:HaystackRetrieval,val embedding:Option[BoundEmbedding])
object Main extends IOApp {
  def run(args:List[String]):IO[ExitCode]=unobserved.around(args match{
    case List(command,path) if Set("serve","migrate","check-config").contains(command)=>
      stage("config",IO.blocking { val file=Path.of(path);val c=Config.load(file);Auth.load(c.auth);(file,c,Option.when(command=="serve")(listener(c))) }).flatMap { (file,config,address)=>
        if(command=="check-config")IO.unit
        else opened(config,address.nonEmpty).use { store=>
          stage("migrate",store.storage(stated(config.retrieval)).migrate(config.auth.activityProjectId)) *>
          address.fold(IO.unit)(serve(config,file,store,_))
        }
      }.as(ExitCode.Success)
    case List("migrate-store",path)=>stage("config",IO.blocking(bothStores(path))).flatMap(migrateStore).as(ExitCode.Success)
    case List("revert-store",path)=>stage("config",IO.blocking(bothStores(path))).flatMap(revertStore(_,_,_,_,withoutTarget=false)).as(ExitCode.Success)
    case List("revert-store",path,RevertStoreWithoutTarget)=>stage("config",IO.blocking(bothStores(path))).flatMap(revertStore(_,_,_,_,withoutTarget=true)).as(ExitCode.Success)
    case _=>IO.println("usage: haystack-server serve CONFIG.json | migrate CONFIG.json | check-config CONFIG.json | migrate-store CONFIG.json | revert-store CONFIG.json ["+RevertStoreWithoutTarget+"]").as(ExitCode.Error)
  })(failure)

  /** What `revert-store` is told when the ClickHouse server of its file cannot be reached and it is to go on. */
  private val RevertStoreWithoutTarget="--target-unreachable"
  /** The file of `migrate-store` and `revert-store`: both sections, whatever `storage` selects (the one store is read
    * or taken back, the other filled or left), and the name the PostgreSQL store is given of the ClickHouse store
    * when it is retired for it: the scheme, the host and the port of the section's URL and its database, nothing
    * else of the section (the engine's rules for an endpoint leave the URL no user, query or path). A name that a
    * retirement cannot hold is a fault of the configuration, told before either store is reached. */
  private def bothStores(path:String):(Config,PostgresqlConfig,ClickHouseConfig,String)={
    def invalid():Nothing=throw Fault("config","invalid service configuration")
    val c=Config.load(Path.of(path));Auth.load(c.auth)
    val (source,target)=(c.postgresql.getOrElse(invalid()),c.clickhouse.getOrElse(invalid()))
    val uri=target.endpoint.uri
    val name=uri.getScheme+"://"+uri.getHost.toLowerCase(java.util.Locale.ROOT)+(if(uri.getPort<0)"" else ":"+uri.getPort)+"/"+target.endpoint.database
    if(!name.matches(Retirement.Name))invalid()
    (c,source,target,name)
  }

  /** `migrate-store`: everything primary of the PostgreSQL store of the section `database` into the ClickHouse store of
    * the section `clickhouse`, which holds nothing ([[StoreMigration]], which sees the two storages' ports only). Both
    * stores are waited for and opened as a start opens the selected one: PostgreSQL as the process's one pool, opened on
    * use (one connection holds the export's snapshot; the comparison of the answers takes a few more for its reads),
    * ClickHouse as the process's one engine. Of PostgreSQL one thing is changed, after the verification: the row of
    * its ledger that retires it for `name`, the ClickHouse store's. Every step and piece is one line on standard
    * error; a signal stops the run before its next unit. */
  private def migrateStore(config:Config,source:PostgresqlConfig,target:ClickHouseConfig,name:String):IO[Unit]={
    def waitLine(line:String):Unit=System.err.println("haystack "+line)
    val stores=for{
      _<-Resource.eval(stage("database-wait",IO.interruptibleMany(DatabaseWait.await(source.database,source.startWait,waitLine)) *> IO.interruptibleMany(ClickHouseWait.await(target.endpoint,target.startWait,waitLine))))
      database<-JdbcDatabase.service(source.database,JdbcPoolSizing.compatible(source.database.limits)).adaptError(staged("database"))
      engine<-ClickHouseEngine.resource(EngineConfig.production(target.endpoint)).adaptError(staged("database"))
      stop<-GracefulShutdown.resource
    }yield (PostgresStorage(database,config.retrieval.policy,stated(config.retrieval),config.indexingPolicy),ClickHouseStorage(engine,config.retrieval.policy,stated(config.retrieval),config.indexingPolicy),stop)
    stores.use { (from,to,stop)=>
      val stopped=new java.util.concurrent.atomic.AtomicBoolean(false)
      val migration=new StoreMigration(from,to,name,config.auth.activityProjectId,PieceBounds.production,line=>IO(System.err.println("haystack migrate-store "+line)),_=>IO.unit,IO(stopped.get))
      // A signal is told at once, and takes effect before the run's next unit.
      (stop *> IO { stopped.set(true); System.err.println("haystack migrate-store stopping after the unit in progress") }).background.surround(migration.run).void
    }
  }

  /** `revert-store`: going back from `migrate-store` ([[StoreReturn]]). The PostgreSQL store of the section
    * `database`, which the migration retired for the ClickHouse store `name` of the section `clickhouse`, is taken
    * back, after the ClickHouse store was left for it: it carries nothing. PostgreSQL is waited for and opened as a
    * start opens it. The ClickHouse server is waited for when the source is known to be retired for it, as a start
    * waits (`startWaitMs`); a wait that ends without the server accepting statements, whatever it met, is a target
    * that was not reached: the run is refused, unless it was told to go on without the target, and then says that
    * the target is not retired. Every step is one line on standard error. */
  private def revertStore(config:Config,source:PostgresqlConfig,target:ClickHouseConfig,name:String,withoutTarget:Boolean):IO[Unit]={
    def waitLine(line:String):Unit=System.err.println("haystack "+line)
    def say(line:String):IO[Unit]=IO(System.err.println("haystack revert-store "+line))
    val reached:Resource[IO,Option[StoreImport]]=Resource.eval(IO.interruptibleMany(ClickHouseWait.await(target.endpoint,target.startWait,waitLine)).attempt).flatMap {
      case Right(_)=>ClickHouseEngine.resource(EngineConfig.production(target.endpoint)).map(engine=>Some(ClickHouseStorage(engine,config.retrieval.policy,stated(config.retrieval),config.indexingPolicy)))
      case Left(away@(_:ClickHouseWaitFailure| _:RuntimeFailure))=>
        Resource.eval(say("target not reached code="+StartFailure.classify(away,known).code) *> IO.raiseUnless(withoutTarget)(StoreMigrationRefused(StoreMigrationRefusal.TargetUnreachable))).as(None)
      case Left(other)=>Resource.eval(IO.raiseError(other))
    }
    val stores=for{
      _<-Resource.eval(stage("database-wait",IO.interruptibleMany(DatabaseWait.await(source.database,source.startWait,waitLine))))
      database<-JdbcDatabase.service(source.database,JdbcPoolSizing.compatible(source.database.limits)).adaptError(staged("database"))
    }yield PostgresStorage(database,config.retrieval.policy,stated(config.retrieval),config.indexingPolicy)
    stores.use(from=>new StoreReturn(from,reached,name,say,_=>IO.unit).run)
  }

  /** The one place that names a backend: the storage of the store the configuration selects, opened for the process;
    * everything after it knows the storage's ports only. Either store is first waited for, bounded (stage
    * `database-wait`, restart-robustness spec §3), and then opened (stage `database`): PostgreSQL as the process's one
    * pool, ClickHouse as the process's one engine with production's bounds, which opens no connection of its own
    * before its first statement. The report lines of the wait and the stages are the same for both; the codes are
    * each store's. */
  /** The selected store: its storage under an embedding profile (none: a lexical-only index), which also answers for
    * the manifests the store's index was built with ([[IndexManifests]]: a serving start reads them to learn the
    * profile it serves under), and what ends a serving process from below the ports: `fault` fails when the store can
    * no longer be continued from. The ClickHouse engine says so when its log contradicts itself (`store-fault`: every
    * unit fails from then on, and the service must stop, design 5.2 step 1); PostgreSQL has no such state, and its
    * `fault` never ends.
    *
    * `measurements`: what the store keeps for the Models view of the dashboard under a profile ([[ModelMeasurements]]).
    * PostgreSQL keeps the models' readings. On ClickHouse there are none to give: the readings' store for that engine
    * is not built, so a server on it has no Models view, which is no recorder, no loop and no route, and it says so
    * at its start ([[ModelsViewAbsent]]). */
  private final class Opened(val storage:Option[RetrievalProfile]=>HaystackStorage & IndexManifests,val measurements:Option[RetrievalProfile]=>Option[ModelMeasurements],val fault:IO[Nothing])
  /** What a server says at its start on a store that keeps no readings of its models. */
  private[haystack] val ModelsViewAbsent="models view: not on this store"

  private def opened(config:Config,serving:Boolean):Resource[IO,Opened]={
    def waitLine(line:String):Unit=System.err.println("haystack "+line)
    config.store match {
      case StoreConfig.Postgresql(section)=>
        Resource.eval(stage("database-wait",IO.interruptibleMany(DatabaseWait.await(section.database,section.startWait,waitLine)))) *>
          JdbcDatabase.service(section.database,poolSizing(section,serving)).adaptError(staged("database"))
            .map(database=>new Opened(PostgresStorage(database,config.retrieval.policy,_,config.indexingPolicy),
              profile=>Some(PostgresStorage(database,config.retrieval.policy,profile,config.indexingPolicy)),IO.never))
      case StoreConfig.ClickHouse(section)=>
        Resource.eval(stage("database-wait",IO.interruptibleMany(ClickHouseWait.await(section.endpoint,section.startWait,waitLine)))) *>
          ClickHouseEngine.resource(EngineConfig.production(section.endpoint)).adaptError(staged("database"))
            .map(engine=>new Opened(ClickHouseStorage(engine,config.retrieval.policy,_,config.indexingPolicy),_=>None,
              engine.faulted *> IO.raiseError(ClickHouseFailure(ClickHouseFailure.Kind.Fault))))
    }
  }

  /** Fault texts are fixed only for configuration faults; a migration refusal is fixed text and a row count.
    *
    * '''What a message may carry besides fixed text''' (the runtime's rule for a service's known failures is "no
    * value"; these are the exceptions, and there is no other): a count of rows (`MigrationRefused`); the name of the
    * store a PostgreSQL store was retired for, as the ledger's row holds it, and the time of that row (the
    * configuration fault of a start on a retired store; the tool's two `source-retired` texts that name a store);
    * and the origin of the store a ClickHouse store was left for, as its import's row holds it (the configuration
    * fault of a start on such a store). The name reaches a message only out of a row that matches the whole form the
    * tool writes (`Migrations`: a scheme, a host, a port and a database's name in 400 characters of a URL's
    * alphabet, which leaves no place for a user, a password or a query), the time is the database's own, and the
    * origin only when it is of the letters an origin is made of (`ClickHouseStorage`); a row of any other form is
    * told as an unknown migration, with no value. Nothing a request or a document holds reaches a message. The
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
  /** The embedding profile the configuration itself states: that of a declared identity; none for a reported one,
    * which only a serving start learns, from its embedding service and its store ([[EmbeddingStart]]), and none
    * without the block (a lexical-only server). It is the profile of the storages that do not serve: of `migrate`,
    * a serving start's own included, and of `migrate-store` and `revert-store`, none of which embeds, ranks or
    * projects; under a reported identity they lay out the store as a lexical-only server does, and the serving start
    * opens its own storage under the adopted manifest's profile afterwards. */
  private[haystack] def stated(retrieval:RetrievalConfig):Option[RetrievalProfile]=retrieval.embedding.collect { case EmbeddingConfig.Declared(endpoint)=>RetrievalProfile(endpoint.space,retrieval.policy.id) }
  private def serve(config:Config,file:Path,store:Opened,address:(Host,Port)):IO[Unit]=GracefulShutdown.resource.use(stop=>serveOwned(config,file,store,address).race(stop).void)
  /** What the storage that serves records in the unit of work that opens its index: the start's decision on its
    * embedding manifest, nothing for a lexical-only server. That unit is the stage `projection`'s; what the record
    * itself refuses (`conflict`: another start adopted while the embedding service was asked) is the stage
    * `embedding`'s, so that a start's line tells it from a conflict of the index. */
  private def recording(start:Option[EmbeddingStart]):ManifestLedger=>Unit=start.fold[ManifestLedger=>Unit](_=>()) { decided=>ledger=>
    try decided.record(ledger) catch { case refused:RetrievalError=>throw StageFailure("embedding",None,refused) }
  }
  private def serveOwned(config:Config,file:Path,store:Opened,address:(Host,Port)):IO[Unit]={
    // Before the index is opened: the manifest it is built with is kept, adopted or bound unverified (stage `embedding`).
    val start=EmbeddingStart(config.retrieval,store.storage(stated(config.retrieval)).saved,EmbeddingStart.Timing.production,IO.realTimeInstant,line=>IO.println("haystack: "+line)).adaptError(staged("embedding"))
    (start,ImperativeRuntime.resource(Clock.systemUTC(),PasswordHasher.Pbkdf2)).tupled.use { (embedding,imperative)=>
      val profile=embedding.map(_.profile)
      val storage=store.storage(profile)
      // What the store keeps for the Models view under the profile; none on a store that keeps no readings.
      val measurements=store.measurements(profile)
      val say=(line:String)=>IO.println("haystack: "+line)
      for{
      initial<-stage("config",IO.blocking(Auth.load(config.auth)))
      reference=new AtomicReference[Either[Throwable,Auth]](Right(initial))
      getAuth=()=>reference.get().fold(throw _,identity)
      accounts=new AccountService(storage.accounts,getAuth,imperative,config.indexingPolicy)
      suspended<-stage("accounts",accounts.install(initial) *> accounts.suspended(initial))
      _<-IO.whenA(suspended>0)(IO.println(s"haystack: $suspended imperative accounts suspended (auth.accounts.enabled is off)"))
      hub<-LiveHub.create
      // The index is opened and the start's decision recorded in one unit of work; then the decision is told.
      projection<-stage("projection",storage.openIndex(recording(embedding)))
      _<-embedding.traverse_(_.opened)
      _<-stage("projection",projection)
      // Every reload is fail-closed; invalid/unreadable replacement config
      // revokes access until repaired, rather than retaining stale authority.
      reload=(IO.sleep(config.authReloadMs.millis) *> accounts.reloaded(IO.blocking { val next=Config.load(file);if(next.auth.activityProjectId!=config.auth.activityProjectId)throw haystack.domain.Fault("config","activity namespace mismatch");Auth.load(next.auth) }).flatMap(value=>IO(reference.set(value)))).foreverM
      _<-IO.whenA(measurements.isEmpty)(say(ModelsViewAbsent))
      // A server whose embedding calls are measured (the block, on a store that keeps the readings) draws its recorder
      // and its writer id before its client exists; any other server's client is told nothing.
      measured<-(measurements,embedding).tupled.traverse(_=>ModelsRecording.draw)
      // The service is bound to the manifest once the projection has queued what the profile leaves to embed.
      _<-embedding.traverse(_.bound(measured.fold(EmbeddingTelemetry.noop)(_.recorder.embedding))).adaptError(staged("embedding")).use { bound=>
        val retrieval=new HaystackRetrieval(config.retrieval.policy,profile,storage.index,storage.background,bound.map(_.client),config.retrieval.batchSize)
        val models=measurements.map(kept=>new ServingModels(kept,(embedding,bound,measured).mapN((start,served,recording)=>new MeasuredEmbedding(served.binding,start.adopted,recording)),
          IO.realTimeInstant,duration=>IO.sleep(duration),say))
        val graph=new ModuleDef{
          make[ItemRepository].fromValue(storage.items)
          make[LiveHub].fromValue(hub)
          make[ItemService].from((repo:ItemRepository,live:LiveHub)=>new ItemService(repo,(key,revision)=>live.changed(key,revision,accounts)))
          make[HaystackRetrieval].fromValue(retrieval)
          make[Option[BoundEmbedding]].fromValue(bound.map(_.binding))
          make[Http].from((service:ItemService,live:LiveHub)=>new Http(getAuth,service,live,config.webRoot,retrieval,accounts,models))
          make[Services]
        }
        stage("wiring",CatsIOInjector().produceGet[Services](graph).use { services=>
          stage("bind",EmberServerBuilder.default[IO].withHost(address._1).withPort(address._2)
            .withShutdownTimeout(2.seconds).withMaxConnections(128).withMaxHeaderSize(16384).withMaxWebSocketMessageSize(1024*1024).withHttpWebSocketApp(ws=>services.http.routes(ws).orNotFound).build.use { _=>
              IO(unobserved.settle(None)) *> IO.println("haystack: ready") *> stage("serve",(reload,services.retrieval.run(event=>IO.println("haystack: "+event.line)),store.fault,models.flatMap(_.loop).getOrElse(IO.never)).parTupled.void)
            },Some(config.listenPort))
        })
      }
    }yield()}
  }
}
