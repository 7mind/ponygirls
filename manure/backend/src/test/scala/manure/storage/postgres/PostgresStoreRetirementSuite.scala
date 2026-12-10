package manure.storage.postgres

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import manure.*
import manure.storage.*
import ponygirls.runtime.{JdbcDatabase,JdbcFailure}

final class PostgresStoreRetirementSuite extends munit.FunSuite:
  test("retirement guards every table the service and its libraries laid out, including the ledgers and payload tables") {
    BackendFixture.configuration.use { (config,_,_) =>
      Main.resources(config).use(_ => IO.unit) *> JdbcDatabase.resource(config.database).use { db =>
        val transfer = new PostgresTransfer(db,config)
        for
          tables <- db.transaction(PostgresTransfer.tables)
          // This compares the live catalog, not a second hand-maintained inventory: a migration adding a table fails here.
          _ <- IO(assert(tables.subsetOf(PostgresTransfer.guardedTables), (tables -- PostgresTransfer.guardedTables).toVector.sorted.mkString(",")))
          _ <- transfer.freeze { (origin,_,view,_) =>
            TransferDigest.read(view,_ => ()).map(d => ImportSource(origin,TransferDigest.id(d),TransferRoot.token(),"0" * 64))
          }
          installed <- db.transaction { c => Jdbc.rows(c,"""SELECT n.nspname || '.' || r.relname FROM pg_trigger t
            JOIN pg_class r ON r.oid=t.tgrelid JOIN pg_namespace n ON n.oid=r.relnamespace
            WHERE t.tgname='manure_store_retired' AND t.tgenabled='A' AND t.tgtype=62""")(_.getString(1)).toSet }
          all <- db.transaction(PostgresTransfer.tables)
          _ <- IO(assertEquals(installed,all))
          _ <- all.toVector.sorted.traverse_ { table =>
            db.transaction(c => Jdbc.exec(c,s"DELETE FROM $table WHERE false")).attempt.map { result =>
              assert(result.left.toOption.exists { case e: JdbcFailure => e.sqlState.contains("PGM01"); case _ => false }, table)
            }
          }
        yield ()
      }
    }.unsafeToFuture()
  }
