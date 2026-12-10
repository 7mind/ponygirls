package chronicle

import chronicle.api.*
import java.sql.{Connection,DriverManager,SQLException}
import java.util.UUID
import java.util.concurrent.{Callable,Executors,TimeUnit}
import ponygirls.retrieval.{AdoptedManifest,Adoption,EmbeddingManifest,ManifestEvent,ManifestSource}
import scala.collection.mutable.ListBuffer
import scala.concurrent.duration.*
import scala.util.Using

/** A start that changes the embedding space on PostgreSQL
  * (docs/drafts/20261205-0900-chronicle-embedding-space-change-spec.md): the cases of the contract, and what only
  * PostgreSQL has. The vector index of the configured dimensions, which a start builds itself only over search rows
  * within a bound and otherwise refuses to start without, naming the operator's build (U7.R7); the two tables of
  * migration 040 (U7.R31); the retargeting under each decision of a start, in the start's first transaction and in
  * no other, and the line that a start tells of the latest record (U7.R2, U7.R8); a tombstone, whose jobs are not
  * written (U7.R4). On the suite's database, by `PostgresLifecycle.start`: of the fixture's configuration, and of a
  * second process whose configuration states another embedding space of the same annotation identity (for the
  * index's cases of a width that no other suite configures, so that the vector index of that width is this suite's
  * alone). */
abstract class EmbeddingSpaceStartPostgresCases(adapter: StoreAdapter,form: SpaceForm) extends EmbeddingSpaceStartContract(adapter) {
  import IdentityCases.{ledger,registered,targets}
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config(),form)(run)
  /** A case of U7.R7's gate, the index over the search rows of the configured dimensions. A start asks it for a
    * space of the form `piece` alone (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R21), and a
    * start registers a space without a row in the form `text` (SV.R1): the gate is met by a start under a space that
    * a release before the unit registered, which the suite of the form `piece` plants ([[published]]). */
  private def gate(name: String)(body: => Unit): Unit = form match { case SpaceForm.Piece => test(name)(body); case SpaceForm.Text => () }
  private val width=7
  private val index="ch_search_hnsw_d7"
  private val build="CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_hnsw_d7 ON ch_search_chunks USING hnsw ((l2_normalize(embedding)::halfvec(7)) halfvec_cosine_ops) WHERE vector_dims(embedding)=7"
  /** The index as PostgreSQL states the one that either statement builds. */
  private val built="CREATE INDEX ch_search_hnsw_d7 ON public.ch_search_chunks USING hnsw (((l2_normalize(embedding))::halfvec(7)) halfvec_cosine_ops) WHERE (vector_dims(embedding) = 7)"
  private val psql="in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0;"
  private def space(config: Config): String = EmbeddingSpaceDescriptor.from(config.embedding).id
  /** The start of a process of `config` on `db`: it builds the vector index itself over search rows of at most
    * `bound` bytes; every other bound is the production one. */
  private def started(db: Database,config: Config,bound: Long): Unit =
    new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),_ => (),Database.startupCandidateIndexBytes,Database.startupWordRows,Database.startupWordHeads,Database.startupEmbeddingPartIndexBytes,bound)
      .start(ArchiveDeclaration.of(config,IndexProfileCatalog.current(config)),_ => ())
  /** That start on the suite's database, on a pool of its own. */
  private def start(config: Config,bound: Long): Unit = Using.resource(new Database(config,IndexProfileCatalog.current(config)))(started(_,config,bound))
  private def refused(config: Config,bound: Long): String = {
    val error=intercept[DomainError](start(config,bound))
    assertEquals(error.code,"migration-required"); error.detail
  }
  /** The index of the suite's width as the catalog has it: the relation, its definition and whether it is valid. */
  private def indexed(db: Database): Option[(Long,String,Boolean)] =
    db.transaction(c => Sql.one(c,"SELECT i.indexrelid::bigint,pg_get_indexdef(i.indexrelid),i.indisvalid FROM pg_index i WHERE i.indexrelid=to_regclass(?)",index)(r => (r.getLong(1),r.getString(2),r.getBoolean(3))))
  /** What the start measures of the search rows: the heap and the out-of-line values, without the indexes. */
  private def searchBytes(db: Database): Long = db.transaction(c => Sql.one(c,"SELECT pg_table_size('ch_search_chunks')")(_.getLong(1)).get)
  /** The index of the suite's width in the schema where the connections of `db` make their relations: whether it is
    * valid, and none where that schema has none. */
  private def own(db: Database): Option[Boolean] = db.transaction(c => Sql.one(c,"SELECT i.indisvalid FROM pg_index i JOIN pg_class r ON r.oid=i.indexrelid JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname=? AND n.nspname=current_schema()",index)(_.getBoolean(1)))
  /** The search rows of the schema `schema`, as the start measures them. */
  private def searchBytes(db: Database,schema: String): Long = db.transaction(c => Sql.one(c,s"SELECT pg_table_size('$schema.ch_search_chunks')")(_.getLong(1)).get)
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
    val next=fixture.copy(embedding=fixture.embedding.copy(revision="embedding-space-start",dimensions=width))
    // In the suite of the form piece the other space has its row as a release before the unit registered it, before
    // the start that would register it in the form text: the gate is asked for it.
    form match { case SpaceForm.Piece => store.db.transaction(PostgresAdapter.planting(_,next,SpaceForm.Piece)); case SpaceForm.Text => () }
    try run(store,next)
    finally operator(fixture,s"DROP INDEX CONCURRENTLY IF EXISTS $index")
  }

  gate("a start under a space whose index is missing is refused over search rows above the bound, with the operator's command, and leaves no adoption, no registered space, no moved target, no record and no index") { published { (store,next) =>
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

  gate("an invalid index of the configured dimensions, which an interrupted concurrent build leaves, refuses the start at any size, with the commands that drop it and build it") { published { (store,next) =>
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

  gate("over search rows within the bound a start builds the index itself, and adopts") { published { (store,next) =>
    // The bound is the largest size a start builds on: search rows of exactly that size are within it.
    start(next,searchBytes(store.db))
    assertEquals(indexed(store.db).map(found => (found._2,found._3)),Some((built,true)))
    assertEquals(ledger(store.db).last,(space(next),"declared",false))
    assert(registered(store.db)._1.contains(space(next)))
  }}

  gate("the command of a refusal's text, run by the operator, builds the index; a start then finds it over search rows above the bound, builds nothing and adopts") { published { (store,next) =>
    // The space's row is the one that a release before the unit registered; the refused start and the operator's
    // command register nothing: no profile of the space.
    val before=registered(store.db)
    val commands=remedy(refused(next,0L))
    assertEquals(commands,List("SET statement_timeout=0","SET lock_timeout=0",build))
    operator(store.config,commands*)
    val found=indexed(store.db)
    assertEquals(found.map(index => (index._2,index._3)),Some((built,true)))
    assertEquals((registered(store.db),before._2.contains(next.profile)),(before,false))
    start(next,0L)
    assertEquals(indexed(store.db),found,"the start keeps the relation that the operator built")
    assertEquals(ledger(store.db).last,(space(next),"declared",false))
  }}

  gate("the command in a refusal's text builds the index that a start builds: one name, one definition") { published { (store,next) =>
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

  gate("the gate looks where the start builds: an own table above the bound without its index refuses the start, naming its size, although the search path has another archive's valid index of the name behind it") { published { (store,next) =>
    operator(store.config,build)
    assertEquals(indexed(store.db).map(_._3),Some(true),"the other archive: its index valid")
    val other=searchBytes(store.db)
    Fixtures.ownSchema(next,IndexProfileCatalog.current(next)) { (schema,scoped) =>
      // The own archive as a release before the unit left it under the space: a schema that a start has made, and in
      // it the space's row as that release registered one. Started under the space: its table of search rows, and
      // its index, which then goes.
      started(scoped,store.config,Database.startupSearchIndexBytes)
      scoped.transaction { c => Sql.exec(c,"INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(?,?::jsonb) ON CONFLICT DO NOTHING",space(next),EmbeddingSpaceDescriptor.from(next.embedding).json.noSpaces); () }
      started(scoped,next,Database.startupSearchIndexBytes)
      assertEquals(own(scoped),Some(true))
      scoped.transaction { c => Sql.exec(c,s"DROP INDEX $schema.$index"); () }
      val bytes=searchBytes(scoped,schema)
      assert(bytes>0 && bytes!=other,s"own $bytes, the other archive's $other")
      assertEquals((own(scoped),indexed(scoped).map(_._3)),(None,Some(true)),"the name resolves to the other archive's index along the path")
      val error=intercept[DomainError](started(scoped,next,0L))
      assertEquals((error.code,error.detail),("migration-required",s"ch_search_chunks has $bytes bytes, more than the 0 a start builds index $index on; before starting this release, $psql $build;"))
      assertEquals(own(scoped),None,"the refused start built nothing")
    }
  }}

  // A fresh schema has no space that a release before the unit registered: its first space is registered in the form
  // text (SV.R1), for which a start asks no gate and builds no index over the search rows (SV.R21). So this case is of
  // the suite of the form text, where it was of a start that got its index: the start is not refused by the other
  // archive's table along the path, and neither archive gets an index.
  form match {
    case SpaceForm.Piece => ()
    case SpaceForm.Text =>
      test("a fresh schema of its own starts under a space that it registers in the form text and gets no index over its search rows, although the other archive behind it on the search path has a table above the bound without its index") { published { (store,next) =>
        val other=searchBytes(store.db)
        Fixtures.ownSchema(next,IndexProfileCatalog.current(next)) { (schema,scoped) =>
          assertEquals(scoped.transaction(c => Sql.one(c,"SELECT to_regclass('ch_search_chunks')='public.ch_search_chunks'::regclass")(_.getBoolean(1))),Some(true),"the name resolves to the other archive's table along the path")
          // The other archive's table is above this bound; the table that the start makes in its own schema is within it.
          started(scoped,next,other-1)
          assertEquals((own(scoped),scoped.transaction(c => Sql.one(c,"SELECT vector_form FROM ch_embedding_spaces WHERE id=?",space(next))(_.getString(1)))),(None,Some("text")))
          val bytes=searchBytes(scoped,schema)
          assert(bytes<other,s"own $bytes, the other archive's $other")
        }
        assertEquals(indexed(store.db),None,"the other archive's table got no index")
      }}
  }

  gate("the gate is asked again before the build: an index dropped after the start's first ask refuses the start, which builds none and leaves nothing") { published { (store,next) =>
    operator(store.config,build)
    assertEquals(indexed(store.db).map(_._3),Some(true))
    val before=left(store.db)
    val pool=Executors.newSingleThreadExecutor()
    try {
      val starting=store.db.transaction { held =>
        // Migration 001 asks for ch_jobs (the SHARE lock of its index) after the gate's first ask and before a
        // migration takes ch_search_chunks (002): the start waits there, holding nothing of the table.
        Sql.exec(held,"LOCK TABLE ch_jobs IN ACCESS EXCLUSIVE MODE")
        val starting=pool.submit(new Callable[Either[DomainError,Unit]] { def call(): Either[DomainError,Unit] = try Right(start(next,0L)) catch { case refused: DomainError => Left(refused) } })
        def waiting: Boolean = store.db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_locks WHERE relation='ch_jobs'::regclass AND NOT granted")(_.getInt(1)).get)>0
        val guard=Deadline.now+2.minutes
        var blocked=false
        while(!starting.isDone && !blocked && guard.hasTimeLeft()) blocked=waiting
        assert(blocked,"the start did not wait for ch_jobs")
        operator(store.config,s"DROP INDEX CONCURRENTLY $index")
        assertEquals(indexed(store.db),None,"the drop completed while the start waited")
        starting
      }
      val refused=starting.get().left.toOption.getOrElse(fail("the start built the index inside its transaction, above the bound"))
      assertEquals((refused.code,refused.detail),("migration-required",s"ch_search_chunks has ${searchBytes(store.db)} bytes, more than the 0 a start builds index $index on; before starting this release, $psql $build;"))
      assertEquals(left(store.db),before.copy(_5=None),"the refused start left nothing, and no index")
    } finally { pool.shutdownNow(); assert(pool.awaitTermination(30,TimeUnit.SECONDS)) }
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

  test("a purge of a session leaves no row that a start's retargeting wrote for its jobs, and the rows of other sessions' jobs stay") { database { store =>
    val purged=store.archive.ingest("a",Fixtures.snapshot()); val kept=store.archive.ingest("a",Fixtures.snapshot())
    // Each unfinished job gets a job under the other space's profile, whose run continues its run (U7.R30).
    val changed=store.under(EmbeddingSpaceCases.space(store.config,"space-2"))
    def continued: Set[UUID] = changed.continuations.values.map(_._1).toSet
    assertEquals(continued,Set(purged.jobId,kept.jobId))
    changed.purge(purged.sessionId)
    assertEquals(continued,Set(kept.jobId))
    assertEquals(changed.continuations.keySet.map(_._1),EmbeddingSpaceCases.jobs(changed,kept.sessionId).values.toSet-kept.jobId)
  }}

  /** The start of a process of `config` on the suite's database, on a pool of its own, built under what `decided`
    * makes of the adoption saved last; `lines` receives what it tells of the ledger and of a change of the embedding
    * space, also of a start that then fails. */
  private def starting(config: Config,decided: Option[AdoptedManifest] => EmbeddingResolution,lines: ListBuffer[String]): Unit = {
    val catalog=IndexProfileCatalog.current(config)
    Using.resource(new Database(config,catalog)) { db =>
      new PostgresLifecycle(db,config,decided(db.transaction(EmbeddingLedger.saved)),line => { lines+=line; () }).start(ArchiveDeclaration.of(config,catalog),_ => ())
    }
  }
  /** The SQLSTATE with which PostgreSQL ends a statement at a trigger's `RAISE EXCEPTION`: what the failure of the
    * store carries of a start that a case's trigger ended (the runtime keeps no text of the database's error). */
  private val raised=Some("P0001")
  /** What a start of a process of `config` told, its identity declared. */
  private def told(config: Config): List[String] = { val lines=ListBuffer.empty[String]; starting(config,EmbeddingResolution.declared(config,_),lines); lines.toList }
  private def stated(config: Config): EmbeddingManifest = EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),None)
  /** What a start that fails in its first transaction must leave as it was, row by row. */
  private def rows(db: Database): Map[String,List[String]] = db.transaction { c =>
    def all(sql: String): List[String] = Sql.rows(c,sql)(_.getString(1))
    Map(
      "ledger" -> all("SELECT to_jsonb(m)::text FROM ch_embedding_manifests m ORDER BY m.ordinal"),
      "spaces" -> all("SELECT to_jsonb(s)::text FROM ch_embedding_spaces s ORDER BY s.id"),
      "profiles" -> all("SELECT to_jsonb(p)::text FROM ch_index_profiles p ORDER BY p.profile"),
      "targets" -> all("SELECT to_jsonb(t)::text FROM ch_owner_targets t ORDER BY t.owner"),
      "jobs" -> all("SELECT to_jsonb(j)::text FROM ch_jobs j ORDER BY j.id"),
      "partial answers" -> all("SELECT to_jsonb(p)::text FROM ch_annotation_partials p ORDER BY 1"),
      "chain markers" -> all("SELECT to_jsonb(m)::text FROM ch_annotation_active_chains m ORDER BY 1"),
      "continued runs" -> all("SELECT to_jsonb(r)::text FROM ch_run_continuations r ORDER BY 1"),
      "records" -> all("SELECT to_jsonb(r)::text FROM ch_embedding_space_changes r ORDER BY r.id"))
  }
  /** A database with what a start of another space acts on: a published session, a waiting one, and one whose job
    * runs with an unfinished annotation chain. */
  private def archive(store: PostgresStore): Unit = {
    store.archive.ingest("a",Fixtures.snapshot()); assert(ArchiveStateFixtures.switched(store,ArchiveStateFixtures.claim(store,"a")))
    store.archive.ingest("a",Fixtures.snapshot())
    store.archive.ingest("b",Fixtures.snapshot()); EmbeddingSpaceCases.chain(store,ArchiveStateFixtures.claim(store,"b"))
  }
  /** The numbers of the record of a start of another space over [[archive]]. */
  private def changed(db: Database,config: Config): String = EmbeddingSpaceCases.changeLine(db,config,1,3,2,3,0,2,1)

  for((name,decided,event) <- List[(String,Config => Option[AdoptedManifest] => EmbeddingResolution,Config => ManifestEvent)](
    ("keeps",config => EmbeddingResolution.declared(config,_),config => ManifestEvent.Kept(space(config))),
    ("cannot verify",_ => saved => EmbeddingResolution(saved,Adoption.decide(saved,Left("model-transport")),ManifestSource.Reported),config => ManifestEvent.Unverified(space(config),"model-transport"))))
  test(s"U7.R2: a start that $name its manifest retargets the owners that an earlier adoption left on a profile of another embedding space") { database { store =>
    val next=EmbeddingSpaceCases.space(store.config,"space-2")
    archive(store)
    // As a release that adopts a manifest and retargets nobody left the database: the manifest of the other space is
    // the ledger's current one, its profile is registered, and every owner targets the earlier profile.
    store.register(next)
    store.db.transaction(c => EmbeddingLedger.record(c,EmbeddingResolution.declared(next,EmbeddingLedger.saved(c))))
    assertEquals(ledger(store.db).map(_._1).takeRight(2),List(space(store.config),space(next)))
    val before=rows(store.db)
    assertEquals(before("records"),Nil)
    val lines=ListBuffer.empty[String]
    starting(next,decided(next),lines)
    assertEquals(lines.toList,List(event(next).line,changed(store.db,next)))
    assertEquals(rows(store.db)("ledger"),before("ledger"),"the start adopted nothing")
    assertEquals(store.queue.owners.values.map(owner => (owner.profile,owner.targetEpoch)).toList,List.fill(3)((next.profile,1L)))
    assertEquals(store.spaceChanges.size,1)
  }}

  test("U7.R2: a start that fails inside its first transaction, after the statements of the retargeting, leaves the ledger, the registered spaces and profiles, the targets, the jobs, the partial answers, the runs that runs continue and the records as they were; the start made again adopts and retargets") { database { store =>
    val next=EmbeddingSpaceCases.space(store.config,"space-2")
    archive(store)
    val before=rows(store.db)
    assert(List("ledger","spaces","profiles","targets","jobs","partial answers","chain markers").forall(before(_).nonEmpty),before.toString)
    // The commit of the transaction that records a retargeting fails: a deferred constraint trigger of the fixture.
    store.db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION embedding_space_test_fail_commit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'planted failure at the commit of a retargeting'; END $$")
      Sql.exec(c,"CREATE CONSTRAINT TRIGGER fail_commit AFTER INSERT ON ch_embedding_space_changes DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION embedding_space_test_fail_commit()")
    }
    val lines=ListBuffer.empty[String]
    val failure=try intercept[StorageFailure](starting(next,EmbeddingResolution.declared(next,_),lines)) finally store.db.transaction { c =>
      Sql.exec(c,"DROP TRIGGER fail_commit ON ch_embedding_space_changes"); Sql.exec(c,"DROP FUNCTION embedding_space_test_fail_commit()")
    }
    assertEquals(failure.state,raised,"the trigger ended the start at its commit")
    assertEquals(lines.toList,Nil)
    val after=rows(store.db)
    before.keys.toList.sorted.foreach(part => assertEquals(after(part),before(part),part))
    assertEquals(told(next),List(ManifestEvent.Adopted(Some(space(store.config)),stated(next)).line,changed(store.db,next)))
    assertEquals(store.queue.owners.values.map(_.profile).toList,List.fill(3)(next.profile))
  }}

  test("U7.R8: a start on a database without a record tells no line of a change; the start that retargets stores the record with its time and its numbers and tells its line after the adoption's; a later start that retargets nothing tells that record again; U6's second line counts only the owners that the start does not move") { database { store =>
    val first=store.config; val next=EmbeddingSpaceCases.space(first,"space-2"); val other=EmbeddingSpaceCases.annotated(first,"another-annotation-model")
    assertEquals(told(first),List(ManifestEvent.Kept(space(first)).line))
    archive(store)
    // b's target is of another annotation identity and c's is not registered: the start moves neither.
    store.register(other); store.retarget("b",other.profile); store.retarget("c","a-profile-that-is-not-registered")
    val earlier=store.now
    val lines=told(next)
    val record=store.spaceChanges match { case List(only) => only; case found => fail(s"one retargeting was to be recorded: $found") }
    assert(!record.at.isBefore(earlier) && !record.at.isAfter(store.now),s"the time of the start's first transaction: ${record.at}")
    // Of the fixture's archive, a's sessions alone: the published one gets a bulk job, the waiting one's job is ended
    // and continued. b's running job is not the start's to end.
    assertEquals(record,EmbeddingSpaceChange.Record(record.at,next.profile,space(next),1,1,1,2,0,1,0))
    val line=s"embedding space last changed: at=${record.at} profile=${next.profile} space=${space(next)} earlierProfiles=1 owners=1 jobsEnded=1 jobsQueued=2 failuresCarried=0 runsContinued=1 chainsDropped=0"
    assertEquals(lines,List(ManifestEvent.Adopted(Some(space(first)),stated(next)).line,EmbeddingLedger.Settled.strandedLine(2),line))
    assertEquals(told(next),List(ManifestEvent.Kept(space(next)).line,line))
    assertEquals(store.spaceChanges,List(record))
  }}

  test("U7.R8: a start that retargets and then fails in its last phase tells nothing and leaves the retargeting done; the next start retargets nothing and tells the record that the failed start left") { database { store =>
    val next=EmbeddingSpaceCases.space(store.config,"space-2")
    archive(store)
    // The last phase runs migration 017, which records itself on a database that has not recorded it: that insert fails.
    store.db.transaction { c =>
      Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=17")
      Sql.exec(c,"CREATE FUNCTION embedding_space_test_fail_last_phase() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'planted failure in the last phase of a start'; END $$")
      Sql.exec(c,"CREATE TRIGGER fail_last_phase BEFORE INSERT ON ch_schema_migrations FOR EACH ROW WHEN (NEW.version=17) EXECUTE FUNCTION embedding_space_test_fail_last_phase()")
    }
    try {
      val lines=ListBuffer.empty[String]
      val failure=try intercept[StorageFailure](starting(next,EmbeddingResolution.declared(next,_),lines)) finally store.db.transaction { c =>
        Sql.exec(c,"DROP TRIGGER fail_last_phase ON ch_schema_migrations"); Sql.exec(c,"DROP FUNCTION embedding_space_test_fail_last_phase()")
      }
      assertEquals(failure.state,raised,"the trigger ended the start in its last phase")
      assertEquals(lines.toList,Nil,"a start that failed tells nothing")
      // Its first transaction took effect whole: the adoption, the targets, the jobs, the record.
      assertEquals(ledger(store.db).map(_._1).takeRight(2),List(space(store.config),space(next)))
      assertEquals(store.queue.owners.values.map(_.profile).toList,List.fill(3)(next.profile))
      val left=rows(store.db)
      assertEquals(left("records").size,1)
      assertEquals(told(next),List(ManifestEvent.Kept(space(next)).line,changed(store.db,next)))
      val after=rows(store.db)
      left.keys.toList.sorted.foreach(part => assertEquals(after(part),left(part),part))
    } finally store.db.initialize()
    assertEquals(store.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_schema_migrations WHERE version=17")(_.getInt(1))),Some(1))
  }}

  test("U7.R4: the jobs of a tombstone are not written: none of them is ended or given another run, its head gets no job, and the record does not count it") { database { store =>
    val next=EmbeddingSpaceCases.space(store.config,"space-2")
    val live=store.archive.ingest("a",Fixtures.snapshot())
    val waiting=store.archive.ingest("b",Fixtures.snapshot())
    val failed=store.archive.ingest("c",Fixtures.snapshot()); EmbeddingSpaceCases.failed(store,"c",failed.jobId,"model-http")
    // Two sources as a purge marks its source first (Auth, Operation.Purge), their jobs still there: a state that
    // only a fixture leaves, since the purge deletes the jobs in the same transaction.
    store.db.transaction(c => assertEquals(Sql.exec(c,"UPDATE ch_sources SET tombstone=true WHERE id IN(?,?)",waiting.sessionId,failed.sessionId),2))
    val before=List(waiting,failed).map(receipt => EmbeddingSpaceCases.kept(store,receipt.jobId))
    val changed=store.under(next)
    assertEquals(List(waiting,failed).map(receipt => EmbeddingSpaceCases.kept(changed,receipt.jobId)),before)
    assertEquals(List(live,waiting,failed).map(receipt => EmbeddingSpaceCases.jobs(changed,receipt.sessionId).keySet),
      List(Set((1,store.config.profile),(1,next.profile)),Set((1,store.config.profile)),Set((1,store.config.profile))))
    assertEquals(changed.spaceChanges.map(record => (record.owners,record.jobsEnded,record.jobsQueued,record.failuresCarried,record.runsContinued)),List((3,1,1,0,1)))
    assertEquals(changed.continuations.values.map(_._1).toSet,Set(live.jobId))
  }}

  test("CC.N12 (docs/drafts/20261206-0100-chronicle-embedding-change-count-spec.md, CC.R16): the two statements that a start sends for the retargeting, the selection with its lock and the one statement that retargets, are character for character their pinned texts, which were written once from the tree before the count's unit changed EmbeddingSpaceChange; the statement's has since got one assignment, the retry number 0 of a job's row that the start writes again (the waiting rule's ruling 2)") { database { store =>
    val next=EmbeddingSpaceCases.space(store.config,"space-2")
    def pinned(name: String): String = java.nio.file.Files.readString(java.nio.file.Path.of("server/src/test/pinned/embedding-change",name))
    // The fixture's three owners target the profile of another space of the same annotation identity: the start selects
    // them, so it sends both statements, on a pool that keeps what it sends.
    val recorder=new SentStatements
    Using.resource(Database.withFactory(next,IndexProfileCatalog.current(next),recorder))(started(_,next,Database.startupSearchIndexBytes))
    assertEquals(store.spaceChanges.map(_.owners),List(3),"the start retargeted")
    val sent=recorder.taken().map(_.sql)
    assertEquals(sent.filter(_.contains("FOR UPDATE OF t")),List(pinned("retargeting-selection.sql")))
    assertEquals(sent.filter(_.contains("INSERT INTO ch_embedding_space_changes(")),List(pinned("retargeting-statement.sql")))
  }}

  test("the retargeting is refused on a connection of another isolation level than READ COMMITTED, before anything is read or locked: its last statement must read what the units that held its rows committed") { database { store =>
    val next=EmbeddingSpaceCases.space(store.config,"space-2")
    store.register(next)
    val before=rows(store.db)
    List(Connection.TRANSACTION_REPEATABLE_READ,Connection.TRANSACTION_SERIALIZABLE).foreach { level =>
      val refused=intercept[DomainError](store.db.transaction { c => c.setTransactionIsolation(level); EmbeddingSpaceChange.retarget(c,next.profile) })
      assertEquals((refused.code,refused.detail),("internal","the owners of another embedding space are retargeted in a read-committed transaction"),level.toString)
      assertEquals(rows(store.db),before,level.toString)
    }
  }}
}
final class EmbeddingSpaceStartPostgresTest extends EmbeddingSpaceStartPostgresCases(PostgresAdapter,SpaceForm.Text)
final class EmbeddingSpaceStartPostgresPieceTest extends EmbeddingSpaceStartPostgresCases(new PostgresFormAdapter(SpaceForm.Piece),SpaceForm.Piece)
