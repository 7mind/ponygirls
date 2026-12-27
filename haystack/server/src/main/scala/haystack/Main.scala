package haystack

import cats.effect.{IO,ExitCode,Resource}
import cats.syntax.all.*
import distage.*
import ponygirls.clickhouse.{ClickHouseStart,EngineConfig}
import ponygirls.runtime.{CatsIOInjector,CheckedIO,ProductionLauncher,ServerCommand,StartFailure}
import ponygirls.runtime.StartFailure.{stage,staged,unstage,StageFailure}
import ponygirls.retrieval.{BoundEmbedding,EmbeddingEndpoint,EmbeddingService,EmbeddingTelemetry,DeclaredEmbeddings,ManifestLedger,RetrievalError,RetrievalProfile}
import ponygirls.retrieval.postgres.MissingTemporaryPrivilege
import haystack.auth.{Auth,AuthConfig,AccountService,ImperativeRuntime}
import ponygirls.auth.{AccountFailure,PasswordHasher}
import ponygirls.auth.boundary.DigestReader
import ponygirls.auth.sso.{IdentityProviders,SignInProviders}
import haystack.storage.{ItemRepository,StoreMigrationRefused,TransferRefused}
import haystack.storage.postgres.MigrationRefused
import haystack.storage.clickhouse.StoreCollection
import haystack.storage.mongodb.MongoReadiness
import haystack.application.ItemChanges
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
final class Main(digests: DigestReader) extends ServerCommand {
  import Main.*
  private val unobserved=new StartFailure.Unobserved(error=>System.err.println(StartFailure.line("haystack","background",StartFailure.classify(error,known),None)))
  def reportFailure(error:Throwable):Unit=unobserved.report(error)
  def execute(args:List[String]):IO[ExitCode]=executeWith(args,IO.sleep(StoreCollection.Interval),identity)
  private def executeWith(args:List[String],delay:IO[Unit],adjustEngine:EngineConfig=>EngineConfig):IO[ExitCode]=unobserved.around(IdentityProviders.resource.use(providers=>args match{
    case List(command,path) if Set("serve","migrate","check-config").contains(command)=>
      stage("config",IO.blocking { val file=Path.of(path);val c=Config.load(file);Auth.withDigests(c.auth,digests,providers);val address=Option.when(command!="migrate")(listener(c));(file,c,address) }).flatMap { (file,config,address)=>
        if(command=="check-config")IO.unit
        else withStore(config,address.nonEmpty,adjustEngine)(store=>address.fold(IO.unit)(serve(config,file,store,_,delay,unobserved,digests,providers)))
      }.as(ExitCode.Success)
    case List(StoreCollection.Stage,path)=>
      stage("config",IO.blocking { val config=Config.load(Path.of(path)); StoreModules.requireCollection(config); config }).flatMap { config=>
        StoreModules.selected(config,false,adjustEngine).use { backend=>
          backend.readiness *> backend.opened.use { store=>
            stage(StoreCollection.Stage,IO.fromOption(store.collection)(new IllegalStateException("missing collection binding")).flatMap(_.once)).flatMap(report=>IO.println(report.line))
          }
        }
      }.as(ExitCode.Success)
    case List("migrate-store",path)=>stage("config",IO.blocking(StoreCommands.bothStores(path,digests,providers))).flatMap(StoreCommands.migrateStore).as(ExitCode.Success)
    case List("revert-store",path)=>stage("config",IO.blocking(StoreCommands.bothStores(path,digests,providers))).flatMap(StoreCommands.revertStore(_,_,_,withoutTarget=false)).as(ExitCode.Success)
    case List("revert-store",path,RevertStoreWithoutTarget)=>stage("config",IO.blocking(StoreCommands.bothStores(path,digests,providers))).flatMap(StoreCommands.revertStore(_,_,_,withoutTarget=true)).as(ExitCode.Success)
    case _=>IO.println("usage: haystack-server serve CONFIG.json | migrate CONFIG.json | check-config CONFIG.json | migrate-store CONFIG.json | revert-store CONFIG.json ["+RevertStoreWithoutTarget+"] | collect-store CONFIG.json\n"+StoreCollection.Help).as(ExitCode.Error)
  }))(failure(_,unobserved))
}

object Main extends ProductionLauncher[Main]("haystack",Set("serve")) {
  override protected def commandBindings: distage.Module = DigestReader.production
  private[haystack] def runWithCollectionTiming(args:List[String],delay:IO[Unit],adjustEngine:EngineConfig=>EngineConfig):IO[ExitCode]=
    withCommand(_.executeWith(args,delay,adjustEngine))

  /** What `revert-store` is told when the ClickHouse server of its file cannot be reached and it is to go on. */
  private val RevertStoreWithoutTarget="--target-unreachable"
  /** What a server says at its start on a store that keeps no readings of its models. */
  private[haystack] val ModelsViewAbsent="models view: not on this store"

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
    * origin only when it is of the letters an origin is made of (the target adapter); a row of any other form is
    * told as an unknown migration, with no value. A fault of provider sign-in names the member of the file it
    * concerns: the place of a list's element, the id of a declared user, the name of an attribute and the name of a
    * member of a provider's settings as the file has them, and never what a member holds (`Refused.fault`). Nothing a request or a document holds reaches a message. The
    * ClickHouse engine's own failures and its start wait's are named by the engine's module. A refusal of the index
    * or of the embedding client (`RetrievalError`) is named by its code, as a refusal of the accounts is, never by its
    * text, which may hold a value: a start that the index refuses says `conflict`, `invalid` or `config`. */
  private val known:StartFailure.Known=StoreCollection.known.orElse(ClickHouseStart.known).orElse(MongoReadiness.known).orElse {
    case refused:MigrationRefused=>("migration-refused",refused.getMessage)
    case refused:TransferRefused=>(refused.refusal.code,refused.refusal.text)
    case refused:StoreMigrationRefused=>(refused.refusal.code,refused.refusal.text)
    case fault:Fault if fault.code=="config"=>(fault.code,fault.message)
    case fault:Fault=>(fault.code,fault.code)
    case account:AccountFailure=>(account.code,account.code)
    case MissingTemporaryPrivilege(cause) => ("config", cause.getMessage)
    case retrieval:RetrievalError=>(retrieval.code,retrieval.code)
  }
  private def failure(error:Throwable,unobserved:StartFailure.Unobserved):IO[ExitCode]={
    val (name,port,cause)=unstage(error)
    IO { unobserved.settle(Some(cause)); System.err.println(StartFailure.line("haystack",name,StartFailure.classify(cause,known),port)) }.as(ExitCode.Error)
  }

  private def listener(config:Config):(Host,Port)=
    (Host.fromString(config.listenHost).getOrElse(throw Fault("config","invalid listen host")),Port.fromInt(config.listenPort).getOrElse(throw Fault("config","invalid port")))
  /** The embedding profile the configuration itself states: that of a declared identity; none for a reported one,
    * which only a serving start learns, from its embedding service and its store ([[EmbeddingStart]]), and none
    * without the block (a lexical-only server). It is the profile of the storages that do not serve: of `migrate`,
    * a serving start's own included, and of `migrate-store` and `revert-store`, none of which embeds, ranks or
    * projects; under a reported identity they lay out the store as a lexical-only server does, and the serving start
    * opens its own storage under the adopted manifest's profile afterwards. */
  private[haystack] def stated(retrieval:RetrievalConfig):Option[RetrievalProfile]=retrieval.embedding.collect { case EmbeddingConfig.Declared(endpoint)=>RetrievalProfile(endpoint.space,retrieval.policy.id) }
  private def withStore(config:Config,serving:Boolean,adjustEngine:EngineConfig=>EngineConfig)(use:Opened=>IO[Unit]):IO[Unit]=
    StoreModules.selected(config,serving,adjustEngine).use { backend=>
      backend.readiness *> backend.opened.use { store=>
        stage("migrate",store.storage(stated(config.retrieval)).migrate(config.auth.activityProjectId)) *> use(store)
      }
    }
  private def serve(config:Config,file:Path,store:Opened,address:(Host,Port),delay:IO[Unit],unobserved:StartFailure.Unobserved,digests:DigestReader,providers:SignInProviders[CheckedIO]):IO[Unit]=GracefulShutdown.resource.use { stop=>
    val ready=IO(unobserved.settle(None)) *> IO.println("haystack: ready")
    serveOwned(config,()=>Config.load(file).auth,Auth.withDigests(_,digests,providers),Some(providers),store,address,delay,DeclaredEmbeddings.production,ready).race(stop).void
  }
  /** The enclosing process owns signals and cancellation. A supplied declared service and digest reader are
    * confined to a fresh in-memory store on loopback. Auth reloads take snapshots from the same reader. */
  private[haystack] def serveInMemory(config:Config,declared:Resource[IO,EmbeddingService],digests:DigestReader,ready:IO[Unit]):IO[Unit]=
    stage("config",IO {
      (config.store,config.retrieval.embedding) match {
        case (StoreConfig.Memory,Some(EmbeddingConfig.Declared(_))) if config.listenHost=="127.0.0.1" && config.listenPort>0 &&
          config.auth.users.forall(u=>u.login.isEmpty && u.passwordHashFile.isEmpty) &&
          config.auth.accounts.forall(a=> !a.enabled && a.keyFile.isEmpty)=>listener(config)
        case _=>Config.fail()
      }
    }).flatMap { address=>
      withStore(config,true,identity)(store=>serveOwned(config,()=>config.auth,Auth.withDigests(_,digests),None,store,address,IO.never,_=>declared,ready))
    }
  /** What the storage that serves records in the unit of work that opens its index: the start's decision on its
    * embedding manifest, nothing for a lexical-only server. That unit is the stage `projection`'s; what the record
    * itself refuses (`conflict`: another start adopted while the embedding service was asked) is the stage
    * `embedding`'s, so that a start's line tells it from a conflict of the index. */
  private def recording(start:Option[EmbeddingStart]):ManifestLedger=>Unit=start.fold[ManifestLedger=>Unit](_=>()) { decided=>ledger=>
    try decided.record(ledger) catch { case refused:RetrievalError=>throw StageFailure("embedding",None,refused) }
  }
  /** `providers`: the command's registry of sign-in providers, with which `loadAuth` loads every configuration; the
    * account runtime serves provider sign-in from it. Without one the runtime has no routes of provider sign-in. */
  private def serveOwned(config:Config,readAuth:()=>AuthConfig,loadAuth:AuthConfig=>Auth,providers:Option[SignInProviders[CheckedIO]],store:Opened,address:(Host,Port),delay:IO[Unit],
    declared:EmbeddingEndpoint=>Resource[IO,EmbeddingService],ready:IO[Unit]):IO[Unit]={
    // Before the index is opened: the manifest it is built with is kept, adopted or bound unverified (stage `embedding`).
    val start=EmbeddingStart(config.retrieval,store.storage(stated(config.retrieval)).saved,EmbeddingStart.Timing.production,IO.realTimeInstant,line=>IO.println("haystack: "+line),declared).adaptError(staged("embedding"))
    val runtime=providers.fold(ImperativeRuntime.resource(Clock.systemUTC(),PasswordHasher.Pbkdf2))(ImperativeRuntime.resource(Clock.systemUTC(),PasswordHasher.Pbkdf2,_))
    (start,runtime).tupled.use { (embedding,imperative)=>
      val profile=embedding.map(_.profile)
      val storage=store.storage(profile)
      // What the store keeps for the Models view under the profile; none on a store that keeps no readings.
      val measurements=store.measurements(profile)
      val say=(line:String)=>IO.println("haystack: "+line)
      for{
      initial<-stage("config",IO.blocking(loadAuth(config.auth)))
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
      reload=(IO.sleep(config.authReloadMs.millis) *> accounts.reloaded(IO.blocking { val next=readAuth();if(next.activityProjectId!=config.auth.activityProjectId)throw haystack.domain.Fault("config","activity namespace mismatch");loadAuth(next) }).flatMap(value=>IO(reference.set(value)))).foreverM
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
          include(ItemModule)
          make[CheckedIO[Nothing,java.time.Instant]].fromValue(IO.realTimeInstant.map(Right(_)))
          make[ItemChanges[CheckedIO]].from((live:LiveHub)=>ItemModule.notifications((key,revision)=>live.changed(key,revision,accounts)))
          make[HaystackRetrieval].fromValue(retrieval)
          make[Option[BoundEmbedding]].fromValue(bound.map(_.binding))
          include(new HttpModule(getAuth,config.webRoot,accounts,models))
          make[Services]
        }
        stage("wiring",CatsIOInjector().produceGet[Services](graph).use { services=>
          stage("bind",EmberServerBuilder.default[IO].withHost(address._1).withPort(address._2)
            .withShutdownTimeout(2.seconds).withMaxConnections(128).withMaxHeaderSize(16384).withMaxWebSocketMessageSize(1024*1024).withHttpWebSocketApp(ws=>services.http.routes(ws).orNotFound).build.use { _=>
              ready *> stage("serve",(reload,services.retrieval.run(event=>IO.println("haystack: "+event.line)),store.fault,models.flatMap(_.loop).getOrElse(IO.never),
                store.collection.fold(IO.never[Nothing])(_.run(delay,say,line=>IO(System.err.println(line))))).parTupled.void)
            },Some(config.listenPort))
        })
      }
    }yield()}
  }
}
