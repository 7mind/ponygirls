package haystack

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import haystack.auth.Auth
import haystack.domain.Fault
import haystack.storage.{PieceBounds,Retirement,StoreImport,StoreMigration,StoreMigrationRefusal,StoreMigrationRefused,StoreReturn}
import haystack.storage.clickhouse.ClickHouseStorage
import haystack.storage.postgres.PostgresStorage
import ponygirls.clickhouse.{ClickHouseEngine,ClickHouseStart,ClickHouseWait,ClickHouseWaitFailure,EngineConfig}
import ponygirls.runtime.{DatabaseWait,JdbcDatabase,JdbcPoolSizing,RuntimeFailure,StartFailure}
import ponygirls.runtime.StartFailure.{stage,staged}
import java.nio.file.Path

private[haystack] object StoreCommands {
  import Main.stated
  /** The file of `migrate-store` and `revert-store`: both sections, whatever `storage` selects (the one store is read
    * or taken back, the other filled or left), and the name the PostgreSQL store is given of the ClickHouse store
    * when it is retired for it: the scheme, the host and the port of the section's URL and its database, nothing
    * else of the section (the engine's rules for an endpoint leave the URL no user, query or path). A name that a
    * retirement cannot hold is a fault of the configuration, told before either store is reached. */
  def bothStores(path:String):(Config,PostgresqlConfig,ClickHouseConfig,String)={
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
  def migrateStore(config:Config,source:PostgresqlConfig,target:ClickHouseConfig,name:String):IO[Unit]={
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
  def revertStore(config:Config,source:PostgresqlConfig,target:ClickHouseConfig,name:String,withoutTarget:Boolean):IO[Unit]={
    def waitLine(line:String):Unit=System.err.println("haystack "+line)
    def say(line:String):IO[Unit]=IO(System.err.println("haystack revert-store "+line))
    val reached:Resource[IO,Option[StoreImport]]=Resource.eval(IO.interruptibleMany(ClickHouseWait.await(target.endpoint,target.startWait,waitLine)).attempt).flatMap {
      case Right(_)=>ClickHouseEngine.resource(EngineConfig.production(target.endpoint)).map(engine=>Some(ClickHouseStorage(engine,config.retrieval.policy,stated(config.retrieval),config.indexingPolicy)))
      case Left(away@(_:ClickHouseWaitFailure| _:RuntimeFailure))=>
        Resource.eval(say("target not reached code="+StartFailure.classify(away,ClickHouseStart.known).code) *> IO.raiseUnless(withoutTarget)(StoreMigrationRefused(StoreMigrationRefusal.TargetUnreachable))).as(None)
      case Left(other)=>Resource.eval(IO.raiseError(other))
    }
    val stores=for{
      _<-Resource.eval(stage("database-wait",IO.interruptibleMany(DatabaseWait.await(source.database,source.startWait,waitLine))))
      database<-JdbcDatabase.service(source.database,JdbcPoolSizing.compatible(source.database.limits)).adaptError(staged("database"))
    }yield PostgresStorage(database,config.retrieval.policy,stated(config.retrieval),config.indexingPolicy)
    stores.use(from=>new StoreReturn(from,reached,name,say,_=>IO.unit).run)
  }

}
