package haystack.storage.mongodb

import cats.effect.IO
import cats.syntax.all.*
import haystack.auth.{AuthFixtures,MainFixtures}
import haystack.storage.{ContractSuite,ImportState,TestSupport}
import haystack.storage.postgres.{Migrations,PostgresItemRepository}
import io.circe.Json
import ponygirls.auth.IndexingPolicy
import scala.concurrent.duration.*

final class MongoMigrateStoreTest extends ContractSuite {
  import AuthFixtures.directory
  import MainFixtures.*
  import TestSupport.*
  private val ExitBound=60.seconds

  test("migrate-store verifies a MongoDB target before retiring PostgreSQL; revert-store restores PostgreSQL") {
    directory { dir=>run((TestSupport.emptyDatabaseWithConfig,MongoStorageAdapter.fixture).tupled.use { case ((jdbc,database),(mongo,db,_))=>
      val operation=op()
      val config=Vector("database/jdbcUrl"->Json.fromString(jdbc.jdbcUrl),"database/user"->Json.fromString(jdbc.user),
        "database/passwordFile"->Json.fromString(jdbc.passwordFile.toString)).foldLeft(valid(dir)) { case (json,(key,value))=>set(json,key,value) }
      val selected=MongoMainConfig.selected(config,db).mapObject(_.add("database",config.hcursor.downField("database").focus.get))
      val path=file(dir,selected).toString
      def command(name:String)=IO.blocking(child(dir,Vector.empty,ExitBound,name,path))
      val target=MongoStorage(mongo,TransferPolicy,None,IndexingPolicy.defaults,db.name)
      for {
        _ <- Migrations.initialize(database,Activity)
        written <- new PostgresItemRepository(database).commit(operation,Alice,Now)
        migrated <- command("migrate-store")
        _ = assertEquals(migrated._1,0,migrated._2)
        _ = assert(migrated._2.contains("haystack migrate-store verify answers items=1 revisions=1"),migrated._2)
        standing <- Migrations.standing(database)
        _ = assertEquals(standing.retirement.map(_.successor),Some(MongoOrigin.of(db.endpoint)))
        held <- target.importState
        _ = assert(held.isInstanceOf[ImportState.Complete],held)
        replay <- target.items.commit(operation,Alice,Later)
        _ = assertEquals(replay,written.copy(replayed=true))
        reverted <- command("revert-store")
        _ = assertEquals(reverted._1,0,reverted._2)
        restored <- Migrations.standing(database)
        _ = assertEquals(restored.retirement,None)
        left <- target.importState
      } yield assert(left.isInstanceOf[ImportState.Retired],left)
    }) }
  }
  test("MongoDB resumes a retired pre-fence source without upgrading its Manifest retrieval layout") {
    import haystack.storage.{PieceBounds,Retirement,StoreMigration}
    import haystack.storage.postgres.{PostgresStorage,Sql}
    import ponygirls.retrieval.postgres.{HaystackLegacyCutoverCorpus as Historical,PostgresRetrieval}
    import ponygirls.runtime.StartFailure
    run((TestSupport.emptyDatabaseWithConfig,MongoStorageAdapter.fixture).tupled.use { case ((_,db),(mongo,targetDb,_)) =>
      val source = PostgresStorage(db,TransferPolicy,None,IndexingPolicy.defaults)
      val target = MongoStorage(mongo,TransferPolicy,None,IndexingPolicy.defaults,targetDb.name)
      val successor = MongoOrigin.of(targetDb.endpoint)
      val interrupted = new IllegalStateException("interrupted at retirement")
      val operation = op()
      def move(stop: StoreMigration.Step => IO[Unit]) = new StoreMigration(source,target,successor,Activity,
        PieceBounds.production,_ => IO.unit,stop,IO.pure(false)).run
      val service = db.transaction(c => Sql.rows(c,"SELECT version,applied_at FROM schema_migrations ORDER BY version")(r => r.getString(1) -> r.getTimestamp(2).toInstant))
      val retrieval = db.transaction(c => Sql.rows(c,"SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(r => r.getInt(1) -> r.getString(2)))
      for {
        _ <- Migrations.initialize(db,Activity,Migrations.preFenceVersions)
        written <- new PostgresItemRepository(db).commit(operation,Alice,Now)
        _ <- db.transaction { c => PostgresRetrieval.migrate(c); Historical.manifestAnnStore(c) }
        before <- service
        indexBefore <- retrieval
        origin <- source.standing.map(_.origin)
        stopped <- move(step => IO.raiseWhen(step == StoreMigration.Step.Retired)(interrupted)).attempt
        _ = assertEquals(stopped.left.toOption.map(StartFailure.unstage(_)._3),Some(interrupted))
        resumed <- move(_ => IO.unit)
        retired <- source.standing
        mark = Retirement.of(successor,resumed.content.text)
        _ = assertEquals(retired.retirement,Some(mark))
        _ = assertEquals(retired.origin,origin)
        indexAfter <- retrieval
        after <- service
        _ = assertEquals(indexAfter,indexBefore)
        _ = assertEquals(after.filterNot(_._1.startsWith("migrated-to=")),before)
        replay <- target.items.commit(operation,Alice,Later)
        _ = assertEquals(replay,written.copy(replayed=true))
      } yield ()
    })
  }

  private val TransferPolicy=haystack.retrieval.ProjectionPolicy("synthetic-approved",true,Vector("/public"),4096)
}
