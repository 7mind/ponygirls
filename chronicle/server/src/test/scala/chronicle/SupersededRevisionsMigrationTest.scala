package chronicle

import chronicle.api.*
import java.sql.{Connection,DriverManager,SQLException}
import java.util.UUID
import java.util.concurrent.{CompletableFuture,TimeUnit,TimeoutException}
import scala.concurrent.duration.*
import scala.util.Using

/** Migration 045 (unit FR, the filter's relation): the flag of a superseded revision on `ch_revision_info` and the
  * index of the rows that are not marked, as a start makes them: on an empty archive and on one that the release
  * before left, at a second start, above the bound of the index's build with the operator's commands, beside an
  * invalid index, and for a row that a statement inserts without naming the flag. That the operator's command for
  * the column gives up where another transaction holds the table, and does not queue behind it. And that the index
  * takes every row that an ingest may store: its first key is the first characters of a row's project
  * (Database.projectKeyCharacters), so a project that is longer than a B-tree entry may be stops neither the
  * migration nor an insert.
  *
  * The index is stated in two places, the migration's file and the operator's build (Database.projectIndexBuild).
  * No case holds a copy of either: what the catalog prints of the index after a case's first start, which the file
  * made, is what the catalog is to print after every later start and after the operator's commands ([[started]]),
  * and what the index is for is read through it ([[listed]]).
  *
  * Each case has a database of its own in the runner's cluster (OwnedDatabase). No earlier release can be run here, so
  * the archive of one is made from this release's: its start, and then what migration 045 made taken away by the
  * statements of [[earlier]]. The revisions' rows are written by the product's ingest, on that database too: its
  * statement names its columns and not the flag.
  *
  * Not held here: who marks a row and when (SupersededRevisionsTest), and the order of a start's locks beside a
  * marking (StartLockOrderTest). Nor the time after which the column's command gives up, which is a value of the
  * notice's text: the case holds that it gives up, within a bound of the case's own. */
final class SupersededRevisionsMigrationTest extends munit.FunSuite {
  import OwnedDatabase.{connected,service}
  import VectorRetentionFixtures.{request,steady}
  override val munitTimeout=5.minutes
  /** The unit's migration file. Its number is written here and nowhere else in this suite. */
  private val migration="045_superseded_revisions.sql"
  private val version=migration.takeWhile(_.isDigit).toInt

  private def exec(c: Connection,statements: String*): Unit = statements.foreach(sql => Using.resource(c.createStatement())(_.execute(sql)))
  private def admin(config: Config,statements: String*): Unit = connected(config)(exec(_,statements*))
  private def count(config: Config,sql: String,args: Sql.Param*): Long = connected(config)(c => Sql.one(c,sql,args*)(_.getLong(1)).get)
  private def texts(config: Config,sql: String,args: Sql.Param*): List[String] = connected(config)(c => Sql.rows(c,sql,args*)(_.getString(1)))
  private def resource(name: String): String = {
    val stream=getClass.getResourceAsStream(s"/$name")
    assert(stream!=null,s"no migration resource $name")
    Using.resource(stream)(open => Using.resource(scala.io.Source.fromInputStream(open))(_.mkString))
  }
  /** A database of the case's own that this release started, with the index of the rows that are not marked as the
    * catalog prints it after that start ([[index]]): the migration's file made it, and it is valid. */
  private def started(run: (Config,Database,Option[String]) => Unit): Unit = OwnedDatabase.created("superseded_revisions")(config => service(config) { db =>
    db.initialize()
    val built=index(config)
    assert(built.exists(_.endsWith(" t")),s"the first start left no valid index: $built")
    run(config,db,built)
  })
  /** What migration 045 made, taken away again: the database as the release before it leaves it. */
  private def earlier(config: Config): Unit = admin(config,"DROP INDEX ch_revision_info_project","ALTER TABLE ch_revision_info DROP COLUMN superseded",s"DELETE FROM ch_schema_migrations WHERE version=$version")
  /** A start of `db` with `bound` for the index of the rows that are not marked and the production's other bounds. */
  private def start(config: Config,db: Database,bound: Long): Unit =
    new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),_ => (),Database.startupCandidateIndexBytes,Database.startupWordRows,Database.startupWordHeads,
      Database.startupEmbeddingPartIndexBytes,Database.startupSearchIndexBytes,Database.startupPlaceIndexBytes,bound).start(ArchiveDeclaration.of(config,IndexProfileCatalog.current(config)),_ => ())
  /** The operator's psql session: autocommit, as CREATE INDEX CONCURRENTLY requires. */
  private def operator(config: Config,statements: String*): Unit = Using.resource(DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Fixtures.databasePassword))(exec(_,statements*))
  /** The psql commands a refusal prints, as it prints them: what stands after the words that say where to run them,
    * one command to each semicolon. */
  private def printed(detail: String): List[String] = {
    val where="in psql as the table's owner (the serving release may keep running): "
    assert(detail.contains(where) && detail.endsWith(";"),detail)
    detail.drop(detail.indexOf(where)+where.length).split(';').toList.map(_.trim)
  }

  /** The flag as the catalog has it: its type, whether it is NOT NULL, and its default. None: no such column. */
  private def flag(config: Config): Option[(String,Boolean,String)] = connected(config)(c => Sql.one(c,"""SELECT format_type(a.atttypid,a.atttypmod),a.attnotnull,pg_get_expr(d.adbin,d.adrelid)
    FROM pg_attribute a LEFT JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum WHERE a.attrelid='ch_revision_info'::regclass AND a.attname='superseded' AND NOT a.attisdropped""")(r =>
    (r.getString(1),r.getBoolean(2),r.getString(3))))
  private val made=Some(("boolean",true,"false"))
  /** The index as the catalog prints it, with its validity. None: no such index. */
  private def index(config: Config): Option[String] = texts(config,"SELECT concat_ws(' ',pg_get_indexdef(i.indexrelid),i.indisvalid) FROM pg_index i WHERE i.indexrelid=to_regclass('ch_revision_info_project')").headOption
  private def ledger(config: Config): Long = count(config,s"SELECT count(*) FROM ch_schema_migrations WHERE version=$version")
  /** The revisions' rows and those of them that are marked. */
  private def rows(config: Config): (Long,Long) = connected(config)(c => Sql.one(c,"SELECT count(*),count(*) FILTER (WHERE superseded) FROM ch_revision_info")(r => (r.getLong(1),r.getLong(2))).get)
  /** Every row version of the revisions' rows, by its place and the transaction that wrote it: equal before and
    * after what wrote none (a row's lock, also one that a transaction took and rolled back, is no version). */
  private def versions(config: Config): List[String] = texts(config,"SELECT concat_ws('|',session_id,revision,ctid,xmin) FROM ch_revision_info ORDER BY session_id,revision")
  /** The rows that are not marked, counted through the index alone: read in the order of the index's three keys,
    * under settings that leave the planner no read of the table by itself, by a plan that names the index and sorts
    * nothing (an index of other keys would give the rows to a sort). */
  private def listed(config: Config): Long = connected(config) { c =>
    c.setAutoCommit(false)
    exec(c,"SET LOCAL enable_seqscan=off","SET LOCAL enable_bitmapscan=off")
    val read=s"SELECT session_id,revision FROM ch_revision_info WHERE NOT superseded ORDER BY left(metadata->>'project',${Database.projectKeyCharacters}),session_id,revision"
    val through=Sql.rows(c,s"EXPLAIN (COSTS OFF) $read")(_.getString(1))
    assert(through.exists(_.contains("using ch_revision_info_project")) && !through.exists(_.contains("Sort")),through.mkString("\n"))
    val rows=Sql.one(c,s"SELECT count(*) FROM ($read) read")(_.getLong(1)).get
    c.rollback()
    rows
  }
  /** A project that no B-tree entry holds whole: 3,840 bytes, the MD5 digests of 1 to 120 as hexadecimal digits in a
    * row (the text of the review that found the fault). An entry of a B-tree is at most 2,704 bytes on a page of
    * 8 kB, and PostgreSQL's compression of an entry does not shorten this text. Both ways of an ingest take it
    * ([[admitted]]). */
  private def unbounded(config: Config): String = texts(config,"SELECT string_agg(md5(i::text),'' ORDER BY i) FROM generate_series(1,120) i").head
  /** The rules of ingestion for a project admit `project`: the one rule that a whole ingest and the open of an
    * upload share for a revision's metadata (SnapshotValidation.validate and Uploads.declared call it, and
    * have no other for a project's content), and the bound of an upload's declaration on each of its strings. */
  private def admitted(project: String): Unit = {
    UploadValidation.metadata(under(project).metadata)
    assert(project.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=UploadPolicy.maxDeclarationFieldBytes,"a declaration's strings")
  }
  /** The first revision of a new session under `project`, as the product's ingest takes it. */
  private def under(project: String): IngestRequest = {
    val first=request(steady(1),None,0)
    first.copy(metadata=first.metadata.copy(project=Some(project)))
  }
  /** The session's rows, each as its revision, the bytes of its project and whether the project is `project` whole. */
  private def stored(config: Config,session: UUID,project: String): List[String] =
    texts(config,"SELECT concat_ws(' ',revision,octet_length(metadata->>'project'),metadata->>'project'=?) FROM ch_revision_info WHERE session_id=? ORDER BY revision",project,session)
  /** `sessions` sessions of owner a with `revisions` revisions each, by the product's ingest. */
  private def ingested(config: Config,db: Database,sessions: Int,revisions: Int): List[UUID] = {
    val archive=new PostgresArchive(db,config)
    List.fill(sessions) {
      val first=request(steady(1),None,0)
      val session=archive.ingest("a",first).sessionId
      (1 until revisions).foreach(revision => archive.ingest("a",request(steady(revision+1),Some(first.source),revision)))
      session
    }
  }
  /** The locks that this session's transaction holds on tables of the archive, as `table mode`: a lock of an index
    * is listed under its table. */
  private def held(c: Connection): List[String] = Sql.rows(c,"""SELECT DISTINCT coalesce(t.relname,c.relname)||' '||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation
    LEFT JOIN pg_index i ON i.indexrelid=c.oid LEFT JOIN pg_class t ON t.oid=i.indrelid
    WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND l.database=(SELECT oid FROM pg_database WHERE datname=current_database()) AND c.relnamespace=current_schema()::regnamespace""")(_.getString(1)).sorted

  test("FR (h): a start on an empty archive makes the flag, NOT NULL with the default false, as the catalog prints it, and a valid index through which the rows that are not marked are read in the order of its keys, and records the migration") { started { (config,_,_) =>
    assertEquals((flag(config),ledger(config),rows(config),listed(config)),(made,1L,(0L,0L),0L))
  }}

  test("FR (h): a start on an archive that the release before left makes both without rewriting the table: every row that exists is unmarked, the rows below a publication too (the migration marks none), and none has a new version") { started { (config,db,built) =>
    earlier(config)
    assertEquals((flag(config),index(config),ledger(config)),(None,None,0L))
    // The release before writes its rows on such a database: the insert names no flag.
    val sessions=ingested(config,db,3,4)
    // One of the sessions is published at its head, as that release leaves a published session: three of its rows
    // lie below its publication, which is what a marking marks. The migration is no marking.
    admin(config,s"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format) VALUES('${UUID.randomUUID()}','${sessions.head}',4,'${config.profile}','ContextAwareProblems')",
      s"UPDATE ch_sources SET published=(SELECT id FROM ch_generations WHERE session_id='${sessions.head}') WHERE id='${sessions.head}'")
    assertEquals(count(config,"SELECT count(*) FROM ch_revision_info r JOIN ch_sources s ON s.id=r.session_id JOIN ch_generations g ON g.id=s.published WHERE r.revision<g.revision"),3L)
    val (before,file)=(versions(config),count(config,"SELECT pg_relation_filenode('ch_revision_info')::bigint"))
    assertEquals(before.size,12)
    db.initialize()
    assertEquals((flag(config),index(config),ledger(config)),(made,built,1L))
    assertEquals(rows(config),(12L,0L))
    assertEquals((versions(config),count(config,"SELECT pg_relation_filenode('ch_revision_info')::bigint")),(before,file),"the table was rewritten, or a row was")
    // And the index holds them: read through it alone, the rows are the table's.
    assertEquals(listed(config),12L)
  }}

  test("FR ruling 5: a start makes the index on an archive that the release before left with a revision whose project is longer than a B-tree entry may be, 3,840 bytes that do not compress: the index is valid and lists the row, whose project is stored whole as before") { started { (config,db,built) =>
    earlier(config)
    val project=unbounded(config)
    admitted(project)
    // The release before stores such a row: its insert is this release's, and its database has no index of a project.
    val session=new PostgresArchive(db,config).ingest("a",under(project)).sessionId
    assertEquals(stored(config,session,project),List("1 3840 t"))
    db.initialize()
    assertEquals((flag(config),index(config),ledger(config),rows(config)),(made,built,1L,(1L,0L)))
    assertEquals((listed(config),stored(config,session,project)),(1L,List("1 3840 t")))
  }}

  test("FR (h): a second start finds the flag and the index and changes nothing, a mark included; the text of the migration, where both are there, takes no lock of the archive's relations but the ledger's, and where both are lacking it locks the revisions' table and its new index alone") { started { (config,db,built) =>
    val sessions=ingested(config,db,2,3)
    // A mark as a later publication leaves it (planted: nothing is published here, and no start reads a mark).
    assertEquals(count(config,"WITH marked AS (UPDATE ch_revision_info SET superseded=true WHERE session_id=? AND revision=1 RETURNING 1) SELECT count(*) FROM marked",sessions.head),1L)
    val (before,oid)=(versions(config),count(config,"SELECT 'ch_revision_info_project'::regclass::oid::bigint"))
    db.initialize()
    start(config,db,0L)
    assertEquals((flag(config),index(config),ledger(config),rows(config)),(made,built,1L,(6L,1L)))
    assertEquals((versions(config),count(config,"SELECT 'ch_revision_info_project'::regclass::oid::bigint")),(before,oid))
    val text=resource(migration)
    // Where both are there: beside a transaction that has read the table and one that has written it, under a lock
    // timeout that a statement asking for the table's lock would meet.
    connected(config) { reader =>
      reader.setAutoCommit(false)
      assertEquals(Sql.one(reader,"SELECT count(*) FROM ch_revision_info")(_.getLong(1)),Some(6L))
      connected(config) { writer =>
        writer.setAutoCommit(false)
        assertEquals(Sql.exec(writer,"UPDATE ch_revision_info SET message_count=message_count WHERE session_id=? AND revision=2",sessions.head),1)
        connected(config) { file =>
          exec(file,"SET lock_timeout='250ms'")
          // The arrangement does stop a statement that asks for the table's lock.
          assertEquals(intercept[SQLException](exec(file,Database.supersededColumn)).getSQLState,"55P03")
          file.setAutoCommit(false)
          exec(file,text)
          // The listing does read this transaction's locks: the ledger's, for the migration's last statement.
          val locks=held(file)
          assert(locks.contains("ch_schema_migrations RowExclusiveLock"),locks.toString)
          assertEquals(locks.filterNot(_.startsWith("ch_schema_migrations ")),Nil)
          file.rollback()
        }
        writer.rollback()
      }
      reader.rollback()
    }
    assertEquals(versions(config),before)
    // Where both are lacking: the table, exclusively for the column and shared for the build, and the index it makes.
    earlier(config)
    connected(config) { file =>
      file.setAutoCommit(false)
      exec(file,text)
      val locks=held(file)
      assert(locks.contains("ch_revision_info AccessExclusiveLock") && locks.contains("ch_revision_info ShareLock"),locks.toString)
      assertEquals(locks.map(_.takeWhile(_!=' ')).distinct,List("ch_revision_info","ch_schema_migrations"))
      file.rollback()
    }
    assertEquals((flag(config),index(config),ledger(config)),(None,None,0L),"the transaction that was rolled back left nothing")
  }}

  test("FR (h): a table of revisions above the bound without the index refuses the start with the operator's commands, the column first and then the build; the refused start leaves nothing, and the commands as printed let the next start pass") { started { (config,db,built) =>
    earlier(config)
    ingested(config,db,3,4)
    val bytes=count(config,"SELECT pg_table_size('ch_revision_info')")
    assert(bytes>0)
    def refused(bound: Long): String = {
      val error=intercept[DomainError](start(config,db,bound))
      assertEquals(error.code,"migration-required")
      error.detail
    }
    // No index, and the table above a bound of one byte less.
    val missing=refused(bytes-1L)
    assertEquals((flag(config),index(config),ledger(config)),(None,None,0L),"the refused start made nothing")
    // The commands as printed, beside the release before, which goes on writing its rows.
    assertEquals(printed(missing).size,5)
    val before=versions(config)
    operator(config,printed(missing)*)
    assertEquals((flag(config),index(config),ledger(config),versions(config)),(made,built,0L,before))
    ingested(config,db,1,2)
    assertEquals(rows(config),(14L,0L))
    // A start above the bound passes, builds nothing and records the migration.
    val oid=count(config,"SELECT 'ch_revision_info_project'::regclass::oid::bigint")
    start(config,db,0L)
    assertEquals((flag(config),index(config),ledger(config),count(config,"SELECT 'ch_revision_info_project'::regclass::oid::bigint")),(made,built,1L,oid))
    // At the bound itself a start builds.
    earlier(config)
    start(config,db,count(config,"SELECT pg_table_size('ch_revision_info')"))
    assertEquals((flag(config),index(config),ledger(config),rows(config)),(made,built,1L,(14L,0L)))
  }}

  /** How long the case of the held table lets the column's command wait before it says that the command queues: the
    * case's own bound, of no value of the product's. */
  private val givesUp=1.minute

  test("FR (h): the column's command of the refusal gives up beside a transaction that holds the revisions' table and does not queue behind it: the printed commands, run as far as that command by the operator's session while another connection holds a lock of the table, end with a lock timeout, SQLSTATE 55P03, within the case's bound of a minute; no column is made, and the transaction that held the table reads on") { started { (config,db,_) =>
    earlier(config)
    ingested(config,db,1,2)
    val refused=intercept[DomainError](start(config,db,count(config,"SELECT pg_table_size('ch_revision_info')")-1L))
    assertEquals(refused.code,"migration-required")
    // The commands as printed, as far as the one that adds the column.
    val commands=printed(refused.detail)
    val toTheColumn=commands.take(commands.indexOf(Database.supersededColumn)+1)
    assertEquals(toTheColumn.lastOption,Some(Database.supersededColumn),s"the refusal prints the column's command: $commands")
    connected(config) { holder =>
      holder.setAutoCommit(false)
      // A transaction of the serving release that has read the table: it holds the table's ACCESS SHARE lock, and
      // the column's command asks for the ACCESS EXCLUSIVE one.
      def read(): Option[Long] = Sql.one(holder,"SELECT count(*) FROM ch_revision_info")(_.getLong(1))
      assertEquals(read(),Some(2L))
      val session=CompletableFuture.supplyAsync[Option[String]](() => try { operator(config,toTheColumn*); None } catch { case refusal: SQLException => Some(refusal.getSQLState) })
      val ended=try Right(session.get(givesUp.toSeconds,TimeUnit.SECONDS)) catch { case _: TimeoutException => Left(s"the column's command still waits for the table after $givesUp") }
      // The transaction reads on, and ends. Its end lets a command through that still waited, so that the
      // operator's session ends with the case.
      val still=read()
      holder.rollback()
      session.get(givesUp.toSeconds,TimeUnit.SECONDS)
      assertEquals((ended,still),(Right(Some("55P03")),Some(2L)))
    }
    assertEquals(flag(config),None,"the command that gave up made no column")
  }}

  test("FR (h): an invalid index, which an interrupted concurrent build leaves, refuses the start at any size with the drop and the build; the refused start leaves it as it was, and the commands as printed let the next start pass") { started { (config,db,built) =>
    ingested(config,db,2,2)
    def refused(bound: Long): String = {
      val error=intercept[DomainError](start(config,db,bound))
      assertEquals(error.code,"migration-required")
      error.detail
    }
    // An interrupted operator build: it waits for an open writer of the table until its lock timeout ends it.
    operator(config,"DROP INDEX CONCURRENTLY ch_revision_info_project")
    connected(config) { writer =>
      writer.setAutoCommit(false)
      Sql.exec(writer,"UPDATE ch_revision_info SET message_count=message_count")
      intercept[SQLException](operator(config,"SET lock_timeout='100ms'",Database.projectIndexBuild))
      writer.rollback()
    }
    assertEquals(index(config).map(_.takeRight(1)),Some("f"))
    // Refused at any size: with the production's bound, which is above the table, and with none.
    val invalid=refused(Database.startupProjectIndexBytes)
    assertEquals(refused(0L),invalid)
    assertEquals(index(config).map(_.takeRight(1)),Some("f"),"the refused start left the index as it was")
    operator(config,printed(invalid)*)
    start(config,db,0L)
    assertEquals((flag(config),index(config),rows(config)),(made,built,(4L,0L)))
  }}

  test("FR ruling 5: after the migration the product's insert writes a row whose project is longer than a B-tree entry may be, 3,840 bytes that do not compress, at a session's first revision and at its next: each row is born unmarked with its project whole, and the index lists it") { started { (config,db,_) =>
    val (project,archive)=(unbounded(config),new PostgresArchive(db,config))
    admitted(project)
    val first=under(project)
    val session=archive.ingest("a",first).sessionId
    assertEquals((stored(config,session,project),rows(config)),(List("1 3840 t"),(1L,0L)))
    archive.ingest("a",request(steady(2),Some(first.source),1).copy(metadata=first.metadata))
    assertEquals((stored(config,session,project),rows(config)),(List("1 3840 t","2 3840 t"),(2L,0L)))
    assertEquals(listed(config),2L)
  }}

  test("FR (e): a row that a statement inserts without naming the flag is born unmarked: the row of the product's insert, and the row of an insert that gives the table's first ten columns by their places") { started { (config,db,_) =>
    // The product's one insert of a revision's row: an ingest's.
    val session=new PostgresArchive(db,config).ingest("a",request(steady(1),None,0)).sessionId
    assertEquals(texts(config,"SELECT concat_ws(' ',revision,superseded) FROM ch_revision_info WHERE session_id=?",session),List("1 f"))
    // By places: the row of the revision written again as a fixture of the test tree writes one.
    admin(config,s"DELETE FROM ch_revision_info WHERE session_id='$session'",
      s"INSERT INTO ch_revision_info VALUES('$session',1,'{}','{}','Quiescent',false,NULL,NULL,0,${ArchiveProjection.lexicalVersion})")
    assertEquals(texts(config,"SELECT concat_ws(' ',revision,superseded) FROM ch_revision_info WHERE session_id=?",session),List("1 f"))
    assertEquals(rows(config),(1L,0L))
  }}
}
