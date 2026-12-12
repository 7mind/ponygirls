package manure.storage.postgres

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import manure.*
import manure.storage.*
import ponygirls.retrieval.postgres.{PostgresRetrieval,RetrievalTables}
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

  test("the preceding retrieval schema freezes with guards on its tables and exports without a serving start") {
    BackendFixture.configuration.use { (config,_,_) =>
      Main.resources(config).use(_ => IO.unit) *> JdbcDatabase.resource(config.database).use { db =>
        val transfer = new PostgresTransfer(db,config)
        val ledger = db.transaction(c => Jdbc.rows(c,"SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(r => r.getInt(1) -> r.getString(2)))
        for
          _ <- db.transaction(TransferPostgresFixture.removeAnn)
          applied <- ledger
          mark <- transfer.freeze { (origin,_,view,_) =>
            TransferDigest.read(view,_ => ()).map(d => ImportSource(origin,TransferDigest.id(d),TransferRoot.token(),"0" * 64))
          }
          exported <- transfer.exporting(view => TransferDigest.read(view,_ => ()))
          _ = assertEquals(TransferDigest.id(exported),mark.digest)
          tables <- db.transaction(c => Jdbc.rows(c,"""SELECT format('%I.%I',schemaname,tablename) FROM pg_tables
            WHERE schemaname NOT IN ('pg_catalog','information_schema')""")(_.getString(1)))
          _ <- tables.traverse_ { table =>
            db.transaction(c => Jdbc.exec(c,s"DELETE FROM $table WHERE false")).attempt.map { result =>
              assertEquals(result.left.toOption.collect { case failure: JdbcFailure => failure.sqlState }.flatten,Some("PGM01"),table)
            }
          }
          after <- ledger
          _ = assertEquals(after,applied)
        yield ()
      }
    }.unsafeToFuture()
  }

  test("the current ledger without the ANN table and a ledger two migrations behind both prevent retirement") {
    BackendFixture.configuration.use { (config,_,_) =>
      Main.resources(config).use(_ => IO.unit) *> JdbcDatabase.resource(config.database).use { db =>
        val transfer = new PostgresTransfer(db,config)
        val refused = transfer.freeze((_,_,_,_) => IO(fail("reached transfer preparation"))).attempt.map(sourceLayoutRefused) *>
          db.transaction(PostgresTransfer.requireActive)
        for
          _ <- db.transaction(c => Jdbc.exec(c,"ALTER TABLE pony_retrieval_mf_ann_entries RENAME TO hidden_ann_entries"))
          _ <- refused
          _ <- db.transaction { c =>
            Jdbc.exec(c,"ALTER TABLE hidden_ann_entries RENAME TO pony_retrieval_mf_ann_entries")
            TransferPostgresFixture.removeAnn(c)
            Jdbc.exec(c,"ALTER TABLE pony_retrieval_mf_queue DROP COLUMN origin_at, DROP COLUMN from_purge")
            Jdbc.exec(c,"DELETE FROM pony_retrieval_migrations WHERE version=?",PostgresRetrieval.migrationVersions.init.last)
          }
          _ <- refused
        yield ()
      }
    }.unsafeToFuture()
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
