package manure.storage.postgres

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import manure.*
import manure.storage.*
import ponygirls.retrieval.postgres.RetrievalTables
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
              assert(RetrievalTables.tables.map(table => s"$schema.$table").subsetOf(layout.tables))
              assertEquals(layout.views,RetrievalTables.views.map(view => s"$schema.$view"))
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
            updatable <- db.transaction(c => Jdbc.rows(c,"SELECT table_name FROM information_schema.views WHERE table_schema=? AND is_updatable='YES'",schema)(_.getString(1)).toSet)
            _ <- RetrievalTables.views.toVector.sorted.traverse_ { view =>
              db.transaction(c => Jdbc.exec(c,s"DELETE FROM $schema.$view WHERE false")).attempt.map { result =>
                val state = if updatable(view) then "PGM01" else "55000"
                assertEquals(result.left.toOption.collect { case failure: JdbcFailure => failure.sqlState }.flatten,Some(state),view)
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
          _ <- db.transaction(c => Jdbc.exec(c,"ALTER VIEW public.pony_retrieval_mf_read_sources RENAME TO missing_retrieval_view"))
          _ <- refused
          _ <- db.transaction(c => Jdbc.exec(c,"ALTER VIEW public.missing_retrieval_view RENAME TO pony_retrieval_mf_read_sources"))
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

  private def sourceLayoutRefused[A](result: Either[Throwable,A]): Unit = result match
    case Left(failure: TransferFailure) => assertEquals(failure.code,TransferFailure.SourceLayout.code)
    case other => fail(s"expected source-not-current, got $other")

  test("a foreign table with a required shared name is refused before transfer preparation") {
    BackendFixture.configuration.use { (config,_,_) =>
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        _ <- BackendFixture.administrator(config)(c => Jdbc.exec(c,"""DROP TABLE public.pony_retrieval_model_minutes;
          CREATE FOREIGN DATA WRAPPER transfer_fixture;
          CREATE SERVER transfer_fixture FOREIGN DATA WRAPPER transfer_fixture;
          CREATE FOREIGN TABLE public.pony_retrieval_model_minutes(id integer) SERVER transfer_fixture"""))
        refused <- JdbcDatabase.resource(config.database).use(db => new PostgresTransfer(db,config)
          .freeze((_,_,_,_) => IO(fail("foreign table reached transfer preparation"))).attempt)
        _ <- IO(sourceLayoutRefused(refused))
      yield ()
    }.unsafeToFuture()
  }

  test("a new export session refuses a view shadowing the guarded account table") {
    BackendFixture.configurationInRoleSchema.use { (config,_,_) =>
      for
        _ <- Main.resources(config).use(_ => IO.unit)
        _ <- JdbcDatabase.resource(config.database).use { db =>
          db.transaction(c => Jdbc.exec(c,"CREATE VIEW public.ponygirls_account_users AS SELECT * FROM manure.ponygirls_account_users WHERE false")) *>
            new PostgresTransfer(db,config).freeze { (origin,_,view,_) =>
              TransferDigest.read(view,_ => ()).map(d => ImportSource(origin,TransferDigest.id(d),TransferRoot.token(),"0" * 64))
            } *> db.transaction(c => Jdbc.exec(c,"ALTER ROLE CURRENT_USER SET search_path TO public,manure"))
        }
        refused <- JdbcDatabase.resource(config.database).use(db => new PostgresTransfer(db,config)
          .exporting(_.page(TransferKind.Accounts,None)).attempt)
        _ <- IO(sourceLayoutRefused(refused))
      yield ()
    }.unsafeToFuture()
  }

  test("the owned-source cleanup refuses a replacement table even with the original name") {
    BackendFixture.configuration.use { (config,_,_) =>
      Main.resources(config).use(_ => IO.unit) *> JdbcDatabase.resource(config.database).use { db =>
        for
          known <- db.transaction(c => PostgresTransfer.layout(c).relations)
          _ <- db.transaction(c => Jdbc.exec(c,"""DROP TABLE public.pony_retrieval_manifests;
            CREATE TABLE public.pony_retrieval_manifests(id integer);
            INSERT INTO public.pony_retrieval_manifests VALUES (7)"""))
          result <- db.transaction(c => TransferPostgresFixture.cleanup(c,known)).attempt
          _ <- IO(assert(result.left.toOption.exists(_.getMessage.contains("unrecognized relation in owned source"))))
          retained <- db.transaction(c => Jdbc.rows(c,"SELECT id FROM public.pony_retrieval_manifests")(_.getInt(1)))
          _ <- IO(assertEquals(retained,Vector(7)))
        yield ()
      }
    }.unsafeToFuture()
  }
