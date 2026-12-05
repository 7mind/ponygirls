package chronicle

import chronicle.api.*
import java.sql.{DriverManager,SQLException}
import java.util.UUID
import scala.util.Using

/** What only PostgreSQL has of a start that changes the embedding space
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md): the vector index of the configured
  * dimensions, which a start builds itself only over search rows within a bound and otherwise refuses to start
  * without, naming the operator's build (U7.R7); and the two tables of migration 040 (U7.R31). On the suite's
  * database, by `PostgresLifecycle.start`: of the fixture's configuration, and of a second process whose
  * configuration states another embedding space of the same annotation identity, of a width that no other suite
  * configures, so that the vector index of that width is this suite's alone. */
final class EmbeddingSpaceStartPostgresTest extends munit.FunSuite {
  import IdentityCases.{ledger,registered,targets}
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(run)
  private val width=7
  private val index="ch_search_hnsw_d7"
  private val build="CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_hnsw_d7 ON ch_search_chunks USING hnsw ((l2_normalize(embedding)::halfvec(7)) halfvec_cosine_ops) WHERE vector_dims(embedding)=7"
  /** The index as PostgreSQL states the one that either statement builds. */
  private val built="CREATE INDEX ch_search_hnsw_d7 ON public.ch_search_chunks USING hnsw (((l2_normalize(embedding))::halfvec(7)) halfvec_cosine_ops) WHERE (vector_dims(embedding) = 7)"
  private val psql="in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0;"
  private def space(config: Config): String = EmbeddingSpaceDescriptor.from(config.embedding).id
  /** The start of a process of `config` on the suite's database, on a pool of its own: it builds the vector index
    * itself over search rows of at most `bound` bytes; every other bound is the production one. */
  private def start(config: Config,bound: Long): Unit = {
    val catalog=IndexProfileCatalog.current(config)
    Using.resource(new Database(config,catalog)) { db =>
      new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),_ => (),Database.startupCandidateIndexBytes,Database.startupWordRows,Database.startupWordHeads,Database.startupEmbeddingPartIndexBytes,bound)
        .start(ArchiveDeclaration.of(config,catalog),_ => ())
    }
  }
  private def refused(config: Config,bound: Long): String = {
    val error=intercept[DomainError](start(config,bound))
    assertEquals(error.code,"migration-required"); error.detail
  }
  /** The index of the suite's width as the catalog has it: the relation, its definition and whether it is valid. */
  private def indexed(db: Database): Option[(Long,String,Boolean)] =
    db.transaction(c => Sql.one(c,"SELECT i.indexrelid::bigint,pg_get_indexdef(i.indexrelid),i.indisvalid FROM pg_index i WHERE i.indexrelid=to_regclass(?)",index)(r => (r.getLong(1),r.getString(2),r.getBoolean(3))))
  /** What the start measures of the search rows: the heap and the out-of-line values, without the indexes. */
  private def searchBytes(db: Database): Long = db.transaction(c => Sql.one(c,"SELECT pg_table_size('ch_search_chunks')")(_.getLong(1)).get)
  /** What a refused start leaves as it was: the ledger of adopted manifests, the registered spaces and profiles, the
    * owners' targets, the records of a retargeting, and the index. */
  private def left(db: Database): (List[(String,String,Boolean)],(List[String],List[String]),List[String],Option[Int],Option[(Long,String,Boolean)]) =
    (ledger(db),registered(db),targets(db),db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_embedding_space_changes")(_.getInt(1))),indexed(db))
  /** The operator's psql session: autocommit, as CREATE INDEX CONCURRENTLY requires. */
  private def operator(config: Config,statements: String*): Unit =
    Using.resource(DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Fixtures.databasePassword))(c => statements.foreach(Sql.exec(c,_)))
  /** The statements that a refusal's text tells the operator to run, in its order. */
  private def remedy(detail: String): List[String] = detail.drop(detail.indexOf("SET statement_timeout=0;")).split(';').toList.map(_.trim).filter(_.nonEmpty)
  /** A case on the suite's database, started with the fixture's configuration, with one published session whose
    * piece is a search row; `run` is given the configuration of the other embedding space. The index of the suite's
    * width is dropped when the case ends, in whatever state the case left it. */
  private def published(run: (PostgresStore,Config) => Unit): Unit = database { store =>
    store.archive.ingest("a",Fixtures.snapshot())
    assert(ArchiveStateFixtures.switched(store,ArchiveStateFixtures.claim(store,"a")))
    assert(store.searchRows.entries>0 && indexed(store.db).isEmpty)
    val fixture=store.config
    try run(store,fixture.copy(embedding=fixture.embedding.copy(revision="embedding-space-start",dimensions=width)))
    finally operator(fixture,s"DROP INDEX CONCURRENTLY IF EXISTS $index")
  }

  test("a start under a space whose index is missing is refused over search rows above the bound, with the operator's command, and leaves no adoption, no registered space, no moved target, no record and no index") { published { (store,next) =>
    assertEquals(Database.startupSearchIndexBytes,1024L*1024*1024)
    val before=left(store.db); val bytes=searchBytes(store.db)
    assert(bytes>0 && bytes<Database.startupSearchIndexBytes && before._5.isEmpty)
    // The measure is neither the heap alone nor the table with its indexes: here the three differ.
    val (heap,withIndexes)=store.db.transaction(c => Sql.one(c,"SELECT pg_relation_size('ch_search_chunks'),pg_total_relation_size('ch_search_chunks')")(r => (r.getLong(1),r.getLong(2))).get)
    assert(heap<bytes && bytes<withIndexes,s"heap $heap, table $bytes, with its indexes $withIndexes")
    // A bound of nothing, and the largest bound that the search rows are above.
    List(0L,bytes-1).foreach { bound =>
      assertEquals(refused(next,bound),s"ch_search_chunks has $bytes bytes, more than the $bound a start builds index $index on; before starting this release, $psql $build;")
      assertEquals(left(store.db),before)
    }
  }}

  test("an invalid index of the configured dimensions, which an interrupted concurrent build leaves, refuses the start at any size, with the commands that drop it and build it") { published { (store,next) =>
    // The operator's build waits for this open writer of search rows until its lock timeout ends it.
    store.db.transaction { writer =>
      Sql.exec(writer,"UPDATE ch_search_chunks SET revision=revision")
      intercept[SQLException](operator(store.config,"SET lock_timeout='100ms'",build))
    }
    assertEquals(indexed(store.db).map(_._3),Some(false))
    val before=left(store.db)
    List(0L,Database.startupSearchIndexBytes,Long.MaxValue).foreach { bound =>
      assertEquals(refused(next,bound),s"index $index is invalid (an interrupted concurrent build); before starting this release, $psql DROP INDEX CONCURRENTLY $index; $build;")
      assertEquals(left(store.db),before)
    }
  }}

  test("over search rows within the bound a start builds the index itself, and adopts") { published { (store,next) =>
    // The bound is the largest size a start builds on: search rows of exactly that size are within it.
    start(next,searchBytes(store.db))
    assertEquals(indexed(store.db).map(found => (found._2,found._3)),Some((built,true)))
    assertEquals(ledger(store.db).last,(space(next),"declared",false))
    assert(registered(store.db)._1.contains(space(next)))
  }}

  test("the command of a refusal's text, run by the operator, builds the index; a start then finds it over search rows above the bound, builds nothing and adopts") { published { (store,next) =>
    val commands=remedy(refused(next,0L))
    assertEquals(commands,List("SET statement_timeout=0","SET lock_timeout=0",build))
    operator(store.config,commands*)
    val found=indexed(store.db)
    assertEquals(found.map(index => (index._2,index._3)),Some((built,true)))
    assert(!registered(store.db)._1.contains(space(next)))
    start(next,0L)
    assertEquals(indexed(store.db),found,"the start keeps the relation that the operator built")
    assertEquals(ledger(store.db).last,(space(next),"declared",false))
  }}

  test("the command in a refusal's text builds the index that a start builds: one name, one definition") { published { (store,next) =>
    operator(store.config,remedy(refused(next,0L))*)
    val byOperator=indexed(store.db)
    assertEquals(byOperator.map(_._3),Some(true))
    operator(store.config,s"DROP INDEX CONCURRENTLY $index")
    assertEquals(indexed(store.db),None)
    start(next,Database.startupSearchIndexBytes)
    val byStart=indexed(store.db)
    assertEquals(byStart.map(found => (found._2,found._3)),byOperator.map(found => (found._2,found._3)))
    assert(byStart.map(_._1)!=byOperator.map(_._1),"the start built an index of its own")
  }}

  private val tables=List("ch_embedding_space_changes","ch_run_continuations")
  /** The two tables as the catalog has them: each column with its type, and each key and check. */
  private def definition(db: Database): List[String] = db.transaction { c =>
    Sql.rows(c,"""SELECT r.relname||'.'||a.attname||' '||format_type(a.atttypid,a.atttypmod)||CASE WHEN a.attnotnull THEN ' NOT NULL' ELSE '' END||CASE a.attidentity WHEN 'a' THEN ' GENERATED ALWAYS AS IDENTITY' ELSE '' END
      FROM pg_attribute a JOIN pg_class r ON r.oid=a.attrelid WHERE a.attrelid IN(to_regclass(?),to_regclass(?)) AND a.attnum>0 AND NOT a.attisdropped ORDER BY r.relname,a.attnum""",tables*)(_.getString(1))++
      Sql.rows(c,"SELECT conrelid::regclass::text||' '||pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid IN(to_regclass(?),to_regclass(?)) AND contype IN('p','f','c') ORDER BY 1",tables*)(_.getString(1))
  }
  /** What a start that finds the migration applied must leave as it is: the two relations themselves, their rows and
    * the ledger's row of the migration. */
  private def applied(db: Database): List[String] = db.transaction { c =>
    Sql.rows(c,"SELECT r.relname||' '||r.oid::text||' '||r.relfilenode::text FROM pg_class r WHERE r.oid IN(to_regclass(?),to_regclass(?)) ORDER BY r.relname",tables*)(_.getString(1))++
      tables.map(table => s"$table rows "+Sql.one(c,s"SELECT count(*) FROM $table")(_.getInt(1)).get)++
      Sql.rows(c,"SELECT 'ledger '||version::text FROM ch_schema_migrations WHERE version=40")(_.getString(1))
  }

  test("a first start makes the two tables of migration 040 and records it; a second start changes nothing") { database { store =>
    val db=store.db
    try {
      // As the release before the migration left a database.
      db.transaction { c => tables.foreach(table => Sql.exec(c,s"DROP TABLE $table")); Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=40") }
      assertEquals((definition(db),db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_schema_migrations WHERE version=40")(_.getInt(1)))),(Nil,Some(0)))
      db.initialize()
      assertEquals(definition(db),List(
        "ch_embedding_space_changes.id bigint NOT NULL GENERATED ALWAYS AS IDENTITY",
        "ch_embedding_space_changes.changed_at timestamp with time zone NOT NULL",
        "ch_embedding_space_changes.profile text NOT NULL",
        "ch_embedding_space_changes.embedding_space text NOT NULL",
        "ch_embedding_space_changes.earlier_profiles integer NOT NULL",
        "ch_embedding_space_changes.owners integer NOT NULL",
        "ch_embedding_space_changes.jobs_ended integer NOT NULL",
        "ch_embedding_space_changes.jobs_queued integer NOT NULL",
        "ch_embedding_space_changes.failures_carried integer NOT NULL",
        "ch_embedding_space_changes.runs_continued integer NOT NULL",
        "ch_embedding_space_changes.chains_dropped integer NOT NULL",
        "ch_run_continuations.job_id uuid NOT NULL",
        "ch_run_continuations.run_id uuid NOT NULL",
        "ch_run_continuations.ended_job uuid NOT NULL",
        "ch_run_continuations.ended_run uuid NOT NULL",
        "ch_embedding_space_changes PRIMARY KEY (id)",
        "ch_run_continuations CHECK ((run_id <> ended_run))",
        "ch_run_continuations FOREIGN KEY (job_id) REFERENCES ch_jobs(id) ON DELETE CASCADE",
        "ch_run_continuations PRIMARY KEY (job_id, run_id)"))
      val first=applied(db)
      assertEquals(first.drop(2),List("ch_embedding_space_changes rows 0","ch_run_continuations rows 0","ledger 40"))
      db.initialize()
      assertEquals(applied(db),first)
    } finally db.initialize()
  }}

  test("a purge of a session leaves no row of its jobs in ch_run_continuations, and the rows of other sessions' jobs stay") { database { store =>
    val purged=store.archive.ingest("a",Fixtures.snapshot()); val kept=store.archive.ingest("a",Fixtures.snapshot())
    def continuing: List[UUID] = store.db.transaction(c => Sql.rows(c,"SELECT job_id FROM ch_run_continuations")(_.getObject(1,classOf[UUID])))
    // A row as the retargeting of a start writes it (U7.R30), by SQL: the job with its run, and the job and the run
    // that it continues, which need not exist.
    store.db.transaction { c =>
      List(purged.jobId,kept.jobId).foreach(job => assertEquals(Sql.exec(c,"INSERT INTO ch_run_continuations(job_id,run_id,ended_job,ended_run) SELECT id,run_id,?,? FROM ch_jobs WHERE id=?",UUID.randomUUID(),UUID.randomUUID(),job),1))
    }
    assertEquals(continuing.toSet,Set(purged.jobId,kept.jobId))
    store.purge(purged.sessionId)
    assertEquals(continuing,List(kept.jobId))
  }}
}
