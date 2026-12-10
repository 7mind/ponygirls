package haystack

import cats.effect.{IO,Resource}
import cats.syntax.all.*
import distage.*
import haystack.storage.{HaystackStorage,IndexManifests,ModelMeasurements}
import haystack.domain.Fault
import haystack.storage.clickhouse.{ClickHouseStorage,StoreCollection}
import haystack.storage.postgres.PostgresStorage
import haystack.storage.mongodb.{MongoOrigin,MongoReadiness,MongoStorage}
import haystack.storage.memory.{MemoryState,MemoryStorage}
import ponygirls.mongodb.{MongoLimits,MongoStore}
import ponygirls.clickhouse.{ClickHouseEngine,ClickHouseFailure,ClickHouseWait,EngineConfig}
import ponygirls.retrieval.RetrievalProfile
import ponygirls.runtime.{CatsIOInjector,DatabaseWait,JdbcDatabase,JdbcPoolSizing}
import ponygirls.runtime.StartFailure.{stage,staged}
import ponygirls.storage.Store

private[haystack] final class Opened(val storage:Option[RetrievalProfile]=>HaystackStorage & IndexManifests,
  val measurements:Option[RetrievalProfile]=>Option[ModelMeasurements],val fault:IO[Nothing],val collection:Option[StoreCollection])

/** A bounded, cancelable wait and an unopened resource. Acquiring the graph performs neither operation. */
private[haystack] final class StoreBackend(val readiness:IO[Unit],val opened:Resource[IO,Opened])

private[haystack] object StoreModules {
  private final class Inputs(val config:Config,val serving:Boolean,val adjustEngine:EngineConfig=>EngineConfig)
  private def waitLine(line:String):Unit=System.err.println("haystack "+line)

  private val postgres=new ModuleDef {
    tag(Store.Postgres)
    make[StoreBackend].from { (inputs:Inputs)=>
      val config=inputs.config
      val section=config.postgresql.getOrElse(throw new IllegalStateException("missing selected PostgreSQL section"))
      val sizing=if(inputs.serving)section.pool else JdbcPoolSizing.compatible(section.database.limits)
      val await=stage("database-wait",IO.interruptibleMany(DatabaseWait.await(section.database,section.startWait,waitLine)))
      val opened=JdbcDatabase.service(section.database,sizing).adaptError(staged("database")).map { database=>
        def storage(profile:Option[RetrievalProfile]):PostgresStorage=PostgresStorage(database,config.retrieval.policy,profile,config.indexingPolicy)
        new Opened(storage,profile=>Some(storage(profile)),IO.never,None)
      }
      new StoreBackend(await,opened)
    }
  }
  private val clickhouse=new ModuleDef {
    tag(Store.ClickHouse)
    make[StoreBackend].from { (inputs:Inputs)=>
      val config=inputs.config
      val section=config.clickhouse.getOrElse(throw new IllegalStateException("missing selected ClickHouse section"))
      val await=stage("database-wait",IO.interruptibleMany(ClickHouseWait.await(section.endpoint,section.startWait,waitLine)))
      val opened=ClickHouseEngine.resource(inputs.adjustEngine(EngineConfig.production(section.endpoint))).adaptError(staged("database")).map { engine=>
        new Opened(ClickHouseStorage(engine,config.retrieval.policy,_,config.indexingPolicy),_=>None,
          engine.faulted *> IO.raiseError(ClickHouseFailure(ClickHouseFailure.Kind.Fault)),Some(new StoreCollection(engine,config.auth.activityProjectId)))
      }
      new StoreBackend(await,opened)
    }
  }
  private val mongodb=new ModuleDef {
    tag(Store.Mongo)
    make[StoreBackend].from { (inputs:Inputs)=>
      val config=inputs.config
      val section=config.mongodb.getOrElse(throw new IllegalStateException("missing selected MongoDB section"))
      val await=stage("database-wait",MongoReadiness.await(section,waitLine))
      val opened=MongoStore.resource(section.endpoint,MongoLimits.production,"haystack").adaptError(staged("database")).map { store=>
        new Opened(MongoStorage(store,config.retrieval.policy,_,config.indexingPolicy,MongoOrigin.of(section.endpoint)),_=>None,IO.never,None)
      }
      new StoreBackend(await,opened)
    }
  }
  private val memory=new ModuleDef {
    tag(Store.Memory)
    make[StoreBackend].from { (inputs:Inputs)=>
      val config=inputs.config
      new StoreBackend(IO.unit,Resource.eval(IO {
        val state=new MemoryState
        def storage(profile:Option[RetrievalProfile]):MemoryStorage=new MemoryStorage(state,config.retrieval.policy,profile,config.indexingPolicy)
        new Opened(storage,profile=>Some(storage(profile)),IO.never,None)
      }))
    }
  }
  private val stores=new ModuleDef {
    include(postgres)
    include(clickhouse)
    include(mongodb)
    include(memory)
  }
  def requireCollection(config:Config):Unit=config.store match {
    case _:StoreConfig.ClickHouse=>()
    case _=>throw Fault("config","collect-store requires storage: clickhouse")
  }
  def selected(config:Config,serving:Boolean,adjustEngine:EngineConfig=>EngineConfig):Resource[IO,StoreBackend]={
    val graph=new ModuleDef {
      include(stores)
      make[Inputs].fromValue(new Inputs(config,serving,adjustEngine))
    }
    val choice=config.store match {
      case _:StoreConfig.Postgresql=>Store.Postgres
      case _:StoreConfig.ClickHouse=>Store.ClickHouse
      case _:StoreConfig.Mongo=>Store.Mongo
      case StoreConfig.Memory=>Store.Memory
    }
    CatsIOInjector().produceGet[StoreBackend](graph,Store.activation(choice)).toCats
  }
}
