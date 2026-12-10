package manure.storage.postgres

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import manure.*
import manure.storage.*
import ponygirls.runtime.{JdbcDatabase,JdbcFailure}

final class PostgresStoreRetirementSuite extends munit.FunSuite:
  Vector("public" -> BackendFixture.configuration,"manure" -> BackendFixture.configurationInRoleSchema).foreach { (schema,source) =>
    test(s"retirement guards every table, including the shared ledgers in $schema and the payload tables") {
      source.use { (config,_,_) =>
        Main.resources(config).use(_ => IO.unit) *> JdbcDatabase.resource(config.database).use { db =>
          val transfer = new PostgresTransfer(db,config)
          for
            layout <- db.transaction(PostgresTransfer.layout)
            _ <- IO {
              assertEquals(layout.unexpected,Set.empty[String])
              assert(layout.tables.contains(s"$schema.ponygirls_runtime_migrations"))
              assert(layout.tables.contains(s"$schema.pony_retrieval_migrations"))
            }
            _ <- transfer.freeze { (origin,_,view,_) =>
              TransferDigest.read(view,_ => ()).map(d => ImportSource(origin,TransferDigest.id(d),TransferRoot.token(),"0" * 64))
            }
            installed <- db.transaction { c => Jdbc.rows(c,"""SELECT n.nspname || '.' || r.relname FROM pg_trigger t
              JOIN pg_class r ON r.oid=t.tgrelid JOIN pg_namespace n ON n.oid=r.relnamespace
              WHERE t.tgname='manure_store_retired' AND t.tgenabled='A' AND t.tgtype=62""")(_.getString(1)).toSet }
            all <- db.transaction(c => PostgresTransfer.layout(c).tables)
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
  }

  test("retirement refuses leftover tables and expected tables outside the service's search path") {
    BackendFixture.configuration.use { (config,_,_) =>
      Main.resources(config).use(_ => IO.unit) *> JdbcDatabase.resource(config.database).use { db =>
        val transfer = new PostgresTransfer(db,config)
        def refused: IO[Unit] =
          transfer.freeze((_,_,_,_) => IO(fail("unexpected layout reached transfer preparation"))).attempt.map { result =>
            result match
              case Left(failure: TransferFailure) => assertEquals(failure.code,TransferFailure.SourceLayout.code)
              case other => fail(s"expected source-not-current, got $other")
          } *> db.transaction(PostgresTransfer.requireActive)
        for
          _ <- db.transaction(c => Jdbc.exec(c,"CREATE TABLE manure.old_layout(id integer)"))
          _ <- refused
          _ <- db.transaction(c => Jdbc.exec(c,"DROP TABLE manure.old_layout; CREATE TABLE manure.pony_retrieval_manifests(id integer)"))
          _ <- refused
          _ <- db.transaction(c => Jdbc.exec(c,"DROP TABLE manure.pony_retrieval_manifests; ALTER TABLE public.pony_retrieval_manifests SET SCHEMA manure"))
          _ <- refused
        yield ()
      }
    }.unsafeToFuture()
  }
