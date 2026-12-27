package haystack

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import haystack.auth.Auth
import haystack.domain.Fault
import haystack.storage.{HaystackStorage,StoreExport,PieceBounds,Retirement,StoreImport,StoreMigration,StoreMigrationRefusal,StoreReturn}
import haystack.storage.clickhouse.ClickHouseStorage
import haystack.storage.postgres.PostgresStorage
import haystack.storage.mongodb.{MongoOrigin,MongoReadiness,MongoStorage}
import ponygirls.auth.boundary.DigestReader
import ponygirls.auth.sso.SignInProviders
import ponygirls.mongodb.{MongoLimits,MongoStore}
import ponygirls.clickhouse.{ClickHouseEngine,ClickHouseStart,ClickHouseWait,ClickHouseWaitFailure,EngineConfig}
import ponygirls.runtime.{CheckedIO,DatabaseWait,JdbcDatabase,JdbcPoolSizing,RuntimeFailure,StartFailure}
import ponygirls.runtime.StartFailure.{stage,staged}
import java.nio.file.Path

private[haystack] object StoreCommands {
  import Main.stated
  private def waitLine(line:String):Unit=System.err.println("haystack "+line)

  final class Target(val name:String,val await:IO[Unit],val opened:Resource[IO,HaystackStorage & StoreImport & StoreExport],
    val wrongTarget:String=>StoreMigrationRefusal)

  /** A declaration with one target section needs no selector, for compatibility with existing transfer files.
    * With both sections, `storage` must select the target explicitly. */
  def bothStores(path:String,digests:DigestReader,providers:SignInProviders[CheckedIO]):(Config,PostgresqlConfig,Target)={
    val config=Config.load(Path.of(path));Auth.withDigests(config.auth,digests,providers)
    val source=config.postgresql.getOrElse(Config.fail())
    def clickhouse(section:ClickHouseConfig):Target={
      val uri=section.endpoint.uri
      val name=uri.getScheme+"://"+uri.getHost.toLowerCase(java.util.Locale.ROOT)+(if(uri.getPort<0)"" else ":"+uri.getPort)+"/"+section.endpoint.database
      if(!name.matches(Retirement.Name))Config.fail()
      new Target(name,IO.interruptibleMany(ClickHouseWait.await(section.endpoint,section.startWait,waitLine)),
        ClickHouseEngine.resource(EngineConfig.production(section.endpoint)).map(engine=>ClickHouseStorage(engine,config.retrieval.policy,stated(config.retrieval),config.indexingPolicy)),StoreMigrationRefusal.RetiredForAnother.apply)
    }
    def mongodb(section:MongoConfig):Target={
      val name=MongoOrigin.of(section.endpoint)
      new Target(name,MongoReadiness.await(section,waitLine),MongoStore.resource(section.endpoint,MongoLimits.production,"haystack-transfer")
        .map(store=>MongoStorage(store,config.retrieval.policy,stated(config.retrieval),config.indexingPolicy,name)),StoreMigrationRefusal.RetiredForAnotherMongo.apply)
    }
    val target=config.store match {
      case StoreConfig.ClickHouse(section)=>clickhouse(section)
      case StoreConfig.Mongo(section)=>mongodb(section)
      case _=>(config.clickhouse,config.mongodb) match {
        case (Some(section),None)=>clickhouse(section)
        case (None,Some(section))=>mongodb(section)
        case _=>Config.fail()
      }
    }
    (config,source,target)
  }

  private def sourceReady(source:PostgresqlConfig):IO[Unit]=IO.interruptibleMany(DatabaseWait.await(source.database,source.startWait,waitLine))
  private def postgres(config:Config,source:PostgresqlConfig):Resource[IO,PostgresStorage]=
    JdbcDatabase.service(source.database,JdbcPoolSizing.compatible(source.database.limits)).adaptError(staged("database"))
      .map(database=>PostgresStorage(database,config.retrieval.policy,stated(config.retrieval),config.indexingPolicy))

  def migrateStore(config:Config,source:PostgresqlConfig,target:Target):IO[Unit]={
    val stores=(postgres(config,source),target.opened.adaptError(staged("database")),GracefulShutdown.resource).tupled
    stage("database-wait",sourceReady(source) *> target.await) *> stores.use { (from,to,stop)=>
      val stopped=new java.util.concurrent.atomic.AtomicBoolean(false)
      val migration=new StoreMigration(from,to,target.name,config.auth.activityProjectId,PieceBounds.production,line=>IO(System.err.println("haystack migrate-store "+line)),_=>IO.unit,IO(stopped.get))
      // A signal is told at once, and takes effect before the run's next unit.
      (stop *> IO { stopped.set(true); System.err.println("haystack migrate-store stopping after the unit in progress") }).background.surround(migration.run).void
    }
  }

  /** The target is reached only once the source is known to have been retired for it. */
  def revertStore(config:Config,source:PostgresqlConfig,target:Target,withoutTarget:Boolean):IO[Unit]={
    def say(line:String):IO[Unit]=IO(System.err.println("haystack revert-store "+line))
    val reached:Resource[IO,Either[String,Option[StoreImport]]]=Resource.eval(target.await.attempt).flatMap {
      case Right(_)=>target.opened.map(store=>Right(Some(store)))
      case Left(away@(_:ClickHouseWaitFailure| _:RuntimeFailure))=>
        Resource.pure(Left(StartFailure.classify(away,ClickHouseStart.known.orElse(MongoReadiness.known)).code))
      case Left(other)=>Resource.eval(IO.raiseError(other))
    }
    stage("database-wait",sourceReady(source)) *>
      postgres(config,source).use(from=>new StoreReturn(from,reached,target.name,say,_=>IO.unit,target.wrongTarget,withoutTarget).run)
  }
}
