package chronicle

import chronicle.api.*
import java.nio.file.Path
import java.sql.{Connection,DriverManager,SQLException}
import java.util.UUID
import java.util.concurrent.TimeUnit
import scala.concurrent.duration.*
import scala.util.Using

/** The rebuild of the word lists on an existing archive and the upgrade path (word-search specification, section 6):
  * the operator's script `scripts/build-036-search-words.sql`, the start's decision between building and refusing, and
  * the way back `scripts/down-036-search-words.sql`. The scripts run as the operator runs them, through psql.
  *
  * Each case has a database of its own in the runner's cluster (OwnedDatabase). No earlier release can be run here, so
  * the archive of one is made from this release's: its start, and then everything of migration 036 taken away by the
  * statements of `earlier` (not by the down-script, which has a case of its own). Search rows of that release are
  * written by its own statement, repeated here.
  *
  * The concurrent cases order their sessions by transactions the case holds open and by locks: the script's batch
  * waits at an advisory lock that the case holds (a trigger of the case on ch_search_words takes it for the script's
  * session alone), the script's statement waits for a lock of a transaction of the case or for the start lock that
  * the case holds, or the script must not wait at all; the case reads the waits in pg_locks. Sessions of the script
  * that the case starts together are ordered by nothing. */
final class SearchWordsMigrationTest extends munit.FunSuite {
  import OwnedDatabase.{connected,service}
  import SearchWordsFixtures.*
  override val munitTimeout=10.minutes
  private val build=Path.of("scripts","build-036-search-words.sql")
  private val down=Path.of("scripts","down-036-search-words.sql")
  /** A run of a script takes seconds (its probe reads every scalar value); the bound only stops a hung child. */
  private val childLimit=5.minutes
  private val scriptSession="build-036-of-the-case"
  private val gateKey=20261204L
  /** The key of the start lock (PostgresLifecycle.start). */
  private val startLock=71393721L
  private val batchRows=200

  private def exec(c: Connection,statements: String*): Unit = statements.foreach(sql => Using.resource(c.createStatement())(_.execute(sql)))
  private def admin(config: Config,statements: String*): Unit = connected(config)(exec(_,statements*))
  private def one(config: Config,sql: String,args: Sql.Param*): String = connected(config)(c => Sql.one(c,sql,args*)(_.getString(1)).get)
  private def count(config: Config,sql: String,args: Sql.Param*): Int = connected(config)(c => Sql.one(c,sql,args*)(_.getInt(1)).get)

  /** What migration 036 made, taken away again: the database as the release before it leaves it. */
  private val earlierStatements=List("DROP TRIGGER ch_search_words_written ON ch_search_chunks","DROP TRIGGER ch_revision_words_written ON ch_revision_info","DROP TABLE ch_search_words",
    "ALTER TABLE ch_revision_info DROP COLUMN words",
    "DROP FUNCTION ch_write_search_words(),ch_write_revision_words(),ch_metadata_words(jsonb,jsonb),ch_passage_words(jsonb),ch_word_list(text),ch_words_cased(text),ch_words_plain(text)",
    "DELETE FROM ch_schema_migrations WHERE version=36")
  private def earlier(config: Config): Unit = admin(config,earlierStatements*)
  /** A database of the case's own that this release started. */
  private def started(run: (Config,Database) => Unit): Unit = OwnedDatabase.created("search_words")(config => service(config) { db => db.initialize(); run(config,db) })

  private final case class Ran(exit: Int,lines: List[String],err: String) {
    def value(key: String): String = lines.filter(_.startsWith(s"$key|")) match { case List(line) => line.drop(key.length+1); case other => fail(s"$key: $other\n${lines.mkString("\n")}\n$err") }
    def last: String = lines.lastOption.getOrElse("")
    def all: String = lines.mkString("\n")+"\n"+err
  }
  /** psql as the operator runs it: `before` are the arguments ahead of the file (`-c 'SET ROLE …'`). */
  private def psql(config: Config,file: Path,before: List[String],variables: (String,String)*): Ran = {
    val executable=Path.of(sys.env.getOrElse("POSTGRES_HOME",throw DomainError("test","POSTGRES_HOME required (nix develop .#chronicle)")),"bin","psql").toString
    val address=config.jdbcUrl.stripPrefix("jdbc:postgresql://").takeWhile(_!='/')
    val connection=Map("PGHOST"->address.takeWhile(_!=':'),"PGPORT"->address.dropWhile(_!=':').drop(1),"PGUSER"->config.databaseUser,"PGPASSWORD"->Fixtures.databasePassword,
      "PGDATABASE"->OwnedDatabase.name(config),"PGAPPNAME"->scriptSession)
    val ran=CheckChild.run(List(executable,"-X","-q","-v","ON_ERROR_STOP=1")++before++variables.flatMap((key,value) => List("-v",s"$key=$value"))++List("-f",file.toString),sys.env,connection,childLimit)
    Ran(ran.exit,ran.out.linesIterator.toList,ran.err)
  }
  private def script(config: Config,variables: (String,String)*): Ran = psql(config,build,Nil,variables*)
  private def built(config: Config,variables: (String,String)*): Ran = { val ran=script(config,variables*); assertEquals((ran.exit,ran.last),(0,"BUILD036.result|built"),ran.all); ran }
  private def downScript(config: Config,variables: (String,String)*): Ran = psql(config,down,Nil,variables*)

  /** The id of a planted search row: they order as their numbers do. */
  private def id(number: Int): UUID = UUID.fromString(f"00000000-0000-4000-8000-$number%012d")
  /** A source with one revision and an unpublished generation for planted rows; the generation. */
  private def generation(config: Config,db: Database): UUID = {
    val receipt=new PostgresArchive(db,config).ingest("a",request(messages(1,"opening kubectl"),None,0))
    val generation=UUID.randomUUID()
    db.transaction(c => Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,'ContextAwareProblems',0,?)",generation,receipt.sessionId,receipt.revision,config.profile,UUID.randomUUID()))
    generation
  }
  /** The chunks numbered [from, until) and their search rows, the search rows by the statement of the release before
    * migration 036 (PassageStorage.writeSearchRows at 5ec217235; this release's no longer names the old `document`
    * column). */
  private val earlierSearchRows="INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=? AND ch.ordinal>=? AND ch.ordinal<? ON CONFLICT DO NOTHING"
  private def plant(c: Connection,generation: UUID,from: Int,until: Int): Unit = {
    Sql.exec(c,"""INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal)
      SELECT ('00000000-0000-4000-8000-'||lpad(i::text,12,'0'))::uuid,?,jsonb_build_object('text','planted finding'||i||' in ArchiveIndex.scala','summary','planted summary','tags',jsonb_build_array('planted')),
        to_tsvector('english','planted'),('[1,'||(i%97)/100.0||','||(i%89)/100.0||']')::vector,i FROM generate_series(?,?) i""",generation,from,until-1)
    Sql.exec(c,earlierSearchRows,generation,from,until); ()
  }
  private def planted(config: Config,generation: UUID,from: Int,until: Int): Unit = connected(config)(plant(_,generation,from,until))
  /** Search rows, lists, lists that are their search row's with the list of its stored chunk, lists without a search row. */
  private def lists(config: Config): (Int,Int,Int,Int) = connected(config)(c => Sql.one(c,"""SELECT (SELECT count(*) FROM ch_search_chunks),(SELECT count(*) FROM ch_search_words),
    (SELECT count(*) FROM ch_search_chunks s JOIN ch_chunks ch ON ch.id=s.id JOIN ch_search_words w ON w.id=s.id
      WHERE w.generation=s.generation AND w.session_id=s.session_id AND w.revision=s.revision AND w.profile=s.profile AND w.ordinal=ch.ordinal AND w.words=ch_passage_words(ch.value)),
    (SELECT count(*) FROM ch_search_words w WHERE NOT EXISTS(SELECT 1 FROM ch_search_chunks s WHERE s.id=w.id))""")(r => (r.getInt(1),r.getInt(2),r.getInt(3),r.getInt(4))).get)
  private def complete(config: Config,rows: Int): Unit = assertEquals(lists(config),(rows,rows,rows,0))
  private def ledger(config: Config): Int = count(config,"SELECT count(*) FROM ch_schema_migrations WHERE version=36")
  private def exists(config: Config,relation: String): Boolean = one(config,"SELECT (to_regclass(?) IS NOT NULL)::text",relation)=="true"
  private def index(config: Config): String = one(config,"SELECT coalesce((SELECT CASE WHEN indisvalid THEN 'valid' ELSE 'invalid' END FROM pg_index WHERE indexrelid=to_regclass('ch_search_words_fts')),'missing')")
  private def headsWithoutLists(config: Config): Int = count(config,"SELECT count(*) FROM ch_sources s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision WHERE i.words IS NULL")

  /** The case's gate: an insert into ch_search_words by the script's session waits for the advisory lock while the case
    * holds it, so a batch stands between its snapshot and the check of its foreign key. */
  private def gate(config: Config): Unit = admin(config,
    s"CREATE FUNCTION ch_test_gate() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN IF current_setting('application_name')='$scriptSession' THEN PERFORM pg_advisory_xact_lock_shared($gateKey); END IF; RETURN NEW; END $$$$",
    "CREATE TRIGGER ch_test_gate BEFORE INSERT ON ch_search_words FOR EACH ROW EXECUTE FUNCTION ch_test_gate()")
  /** Runs the script while the case holds the gate; `meanwhile` runs once the script's batch waits at it, then the gate
    * opens and the script ends. */
  private def held(config: Config,variables: (String,String)*)(meanwhile: => Unit): Ran = connected(config) { holder =>
    Sql.exec(holder,"SELECT pg_advisory_lock(?)",gateKey)
    val (_,task)=UploadHooks.started("build-036-of-the-case")(script(config,variables*))
    try {
      def waiting: Boolean = Sql.one(holder,"SELECT count(*) FROM pg_locks l JOIN pg_stat_activity a ON a.pid=l.pid WHERE l.locktype='advisory' AND NOT l.granted AND a.application_name=?",scriptSession)(_.getInt(1)).get>0
      while(!waiting && !task.isDone) Thread.sleep(5)
      assert(!task.isDone,"the script ended without a batch that waits at the gate")
      meanwhile
    } finally Sql.exec(holder,"SELECT pg_advisory_unlock(?)",gateKey)
    task.get(childLimit.toSeconds,TimeUnit.SECONDS)
  }
  /** The statements of the script's session that wait for a lock. */
  private def waits(c: Connection): List[String] =
    Sql.rows(c,"SELECT a.query FROM pg_locks l JOIN pg_stat_activity a ON a.pid=l.pid WHERE NOT l.granted AND a.application_name=?",scriptSession)(_.getString(1)).distinct
  /** Runs the script; the case fails as soon as a statement of the script waits for a lock. */
  private def unhindered(config: Config,variables: (String,String)*): Ran = connected(config) { observer =>
    val (_,task)=UploadHooks.started("build-036-of-the-case")(script(config,variables*))
    while(!task.isDone) { assertEquals(waits(observer),Nil,"the script waits for a lock"); Thread.sleep(5) }
    task.get(childLimit.toSeconds,TimeUnit.SECONDS)
  }
  /** A transaction of the serving release that has deleted the search rows of the numbered chunks (the statement of
    * PassageStorage.retireRangeStep at 5ec217235, once a row) and stays open. */
  private def deleting(holder: Connection,generation: UUID,numbers: Int*): Unit = {
    holder.setAutoCommit(false)
    numbers.foreach(number => assertEquals(Sql.exec(holder,"DELETE FROM ch_search_chunks WHERE id IN(SELECT id FROM ch_chunks WHERE generation=? AND ordinal>=? AND ordinal<?)",generation,number,number+1),1))
  }

  /** What the two ways of building must agree in: the lists with their columns, the metadata lists of every revision,
    * the objects of migration 036 as the catalog prints them, and the ledger. */
  private final case class Built(lists: List[String],metadata: List[String],objects: List[String],ledger: List[String])
  private def state(config: Config): Built = connected(config) { c =>
    def texts(sql: String): List[String] = Sql.rows(c,sql)(_.getString(1))
    val functions="('ch_words_plain(text)'),('ch_words_cased(text)'),('ch_word_list(text)'),('ch_passage_words(jsonb)'),('ch_metadata_words(jsonb,jsonb)'),('ch_write_search_words()'),('ch_write_revision_words()')"
    Built(texts("SELECT concat_ws('|',id,generation,session_id,revision,profile,ordinal,words::text) FROM ch_search_words ORDER BY id"),
      texts("SELECT concat_ws('|',session_id,revision,coalesce(words::text,'no lists')) FROM ch_revision_info ORDER BY session_id,revision"),
      texts(s"SELECT pg_get_functiondef(to_regprocedure(signature)) FROM (VALUES $functions) f(signature) ORDER BY signature")++
      texts("""SELECT concat_ws(' ',c.relname,a.attname,format_type(a.atttypid,a.atttypmod),a.attnotnull,a.attstattarget) FROM pg_class c JOIN pg_attribute a ON a.attrelid=c.oid
        WHERE c.oid IN('ch_search_words'::regclass,'ch_revision_info'::regclass) AND a.attnum>0 AND NOT a.attisdropped ORDER BY c.relname,a.attname""")++
      texts("SELECT pg_get_triggerdef(oid) FROM pg_trigger WHERE NOT tgisinternal AND tgname IN('ch_search_words_written','ch_revision_words_written') ORDER BY tgname")++
      texts("SELECT concat_ws(' ',conname,pg_get_constraintdef(oid)) FROM pg_constraint WHERE conrelid='ch_search_words'::regclass ORDER BY conname")++
      texts("SELECT concat_ws(' ',x.indexdef,i.indisvalid) FROM pg_indexes x JOIN pg_index i ON i.indexrelid=to_regclass(x.indexname) WHERE x.tablename='ch_search_words' ORDER BY x.indexname"),
      texts("SELECT version::text FROM ch_schema_migrations ORDER BY version"))
  }

  test("specified: the script builds what a start builds") { started { (config,db) =>
    // The archive: a lineage with held rows (a root and an incremental publication), a root of another owner, a head that is not published.
    val archive=new PostgresArchive(db,config); val steady=worker(archive,config,false)
    val first=archive.ingest("a",request(messages(130,"opening kubectl"),None,0))
    val second=archive.ingest("b",request(messages(70,"opening terraform"),None,0))
    drain(steady)
    val root=archive.session("a",first.sessionId).view.generationId.get
    archive.ingest("a",request(messages(200,"opening kubectl"),Some(archive.headSnapshot("a",first.sessionId).source),1))
    drain(steady)
    assertEquals(count(config,"SELECT count(*) FROM ch_generation_lineage l JOIN ch_sources s ON s.published=l.generation WHERE s.id=? AND l.parent=?",first.sessionId,root),1)
    val unpublished=archive.ingest("c",request(messages(3,"opening gateway"),None,0))
    assertEquals((archive.session("b",second.sessionId).view.generationId.nonEmpty,archive.session("c",unpublished.sessionId).view.generationId),(true,None))
    complete(config,270)
    val written=state(config)
    // The archive as the release before migration 036 leaves it, started by this release below the bounds.
    earlier(config)
    assertEquals((exists(config,"ch_search_words"),ledger(config)),(false,0))
    db.initialize()
    val byStart=state(config)
    complete(config,270)
    assertEquals((index(config),ledger(config),headsWithoutLists(config)),("valid",1,0))
    // The same archive given the script, and then started.
    earlier(config)
    val ran=built(config)
    assertEquals(List("BUILD036.search_rows","BUILD036.lists","BUILD036.sources","BUILD036.batches","BUILD036.heads.filled","BUILD036.lock_timeout").map(ran.value),List("270","0","3","2","3","5s"))
    val byScript=state(config)
    assertEquals(headsWithoutLists(config),0)
    db.initialize()
    // What the script builds is what a start builds of migration 036. The index of a list's place (migration 042)
    // stands on 036's table and went with it; the script does not build it, the start that follows does (unit U10).
    assertEquals(byStart.objects.count(_==placeBuilt),1)
    assertEquals(byScript,byStart.copy(objects=byStart.objects.filterNot(_==placeBuilt)))
    assertEquals(state(config),byStart)
    // Both are the lists the triggers wrote with the rows; of the metadata lists only the heads' are built again.
    assertEquals(byStart.lists,written.lists)
    assertEquals(byStart.objects,written.objects)
    assertEquals(byStart.ledger,written.ledger)
    assertEquals(byStart.metadata.size,written.metadata.size)
    assertEquals(byStart.metadata.zip(written.metadata).filter(_!=_),List(s"${first.sessionId}|1|no lists" -> written.metadata.find(_.startsWith(s"${first.sessionId}|1|")).get))
    // A second run of the script finds everything and changes nothing.
    val again=built(config)
    assertEquals(List("BUILD036.lists","BUILD036.batches","BUILD036.heads.filled").map(again.value),List("270","0","0"))
    assertEquals(state(config),byStart)
  }}

  test("specified: the script can be interrupted and run again, and beside inserts") { started { (config,db) =>
    val rows=450
    val planting=generation(config,db)
    earlier(config)
    planted(config,planting,1,rows+1)
    // A run confined to half the ids: the objects and those lists, no index, no ledger row.
    val half=script(config,"until"->id(rows/2+1).toString)
    assertEquals((half.exit,half.last,half.value("BUILD036.batches"),half.value("BUILD036.range.search_rows_without_list")),(0,"BUILD036.result|range-complete","2","0"),half.all)
    assertEquals((count(config,"SELECT count(*) FROM ch_search_words"),index(config),ledger(config)),(rows/2,"missing",0))
    // Search rows published in between, by the release that serves: the trigger lists them.
    planted(config,planting,rows+1,rows+101)
    assertEquals(count(config,"SELECT count(*) FROM ch_search_words"),rows/2+100)
    // The script again, and search rows published while its first batch runs.
    gate(config)
    val whole=held(config) {
      planted(config,planting,rows+101,rows+201)
      assertEquals(count(config,"SELECT count(*) FROM ch_search_words"),rows/2+200)
    }
    assertEquals((whole.exit,whole.last,whole.value("BUILD036.batches")),(0,"BUILD036.result|built","2"),whole.all)
    complete(config,rows+200)
    assertEquals((index(config),ledger(config)),("valid",1))
    // A range of its own beside the rest: `from` and `until` are both exclusive.
    admin(config,"DELETE FROM ch_search_words")
    val middle=script(config,"from"->id(10).toString,"until"->id(21).toString)
    assertEquals((middle.exit,middle.last),(0,"BUILD036.result|range-complete"),middle.all)
    assertEquals(connected(config)(c => Sql.rows(c,"SELECT id FROM ch_search_words ORDER BY id")(_.getObject(1,classOf[UUID]))),(11 to 20).map(id).toList)
  }}

  test("specified: a deletion in flight neither makes the script wait nor stops its batches") { started { (config,db) =>
    val rows=500
    val planting=generation(config,db)
    earlier(config)
    planted(config,planting,1,rows+1)
    // The objects, by a run confined to no id: the open transaction below would hold up their statements.
    assertEquals(script(config,"until"->id(1).toString).last,"BUILD036.result|range-complete")
    connected(config) { holder =>
      // The serving release has deleted two search rows of the first batch and has not committed.
      deleting(holder,planting,50,120)
      // A run over the range of all ids: it passes the two rows over, lists every other row, and says what it left.
      val ran=unhindered(config,"until"->id(rows+1).toString)
      assertEquals((ran.exit,ran.last,ran.value("BUILD036.batches"),ran.value("BUILD036.range.search_rows_without_list")),(0,"BUILD036.result|range-complete","3","2"),ran.all)
      assertEquals(connected(config)(c => Sql.rows(c,"SELECT s.id FROM ch_search_chunks s WHERE NOT EXISTS(SELECT 1 FROM ch_search_words w WHERE w.id=s.id) ORDER BY s.id")(_.getObject(1,classOf[UUID]))),List(id(50),id(120)))
      assertEquals((count(config,"SELECT count(*) FROM ch_search_words"),ledger(config)),(rows-2,0))
      holder.commit()
    }
    // The deletion committed: nothing is left to list.
    assertEquals(built(config).value("BUILD036.batches"),"0")
    complete(config,rows-2)
    assertEquals((index(config),ledger(config)),("valid",1))
  }}

  test("specified: a search row whose deletion was rolled back is listed by the next run") { started { (config,db) =>
    val rows=500
    val planting=generation(config,db)
    earlier(config)
    planted(config,planting,1,rows+1)
    assertEquals(script(config,"until"->id(1).toString).last,"BUILD036.result|range-complete")
    val first=connected(config) { holder =>
      deleting(holder,planting,50,120)
      val (_,task)=UploadHooks.started("build-036-of-the-case")(script(config))
      // The whole script: its batches do not wait; its index build waits for the open transaction, as a concurrent
      // build waits for every transaction that has written the table.
      connected(config) { observer =>
        while(waits(observer).isEmpty && !task.isDone) Thread.sleep(5)
        assert(!task.isDone,"the script ended although a transaction that wrote the lists' table is open")
        assertEquals(waits(observer).map(_.contains("CREATE INDEX CONCURRENTLY")),List(true))
      }
      assertEquals(count(config,"SELECT count(*) FROM ch_search_words"),rows-2)
      holder.rollback()
      task.get(childLimit.toSeconds,TimeUnit.SECONDS)
    }
    // The two rows are there again and have no list: the final check finds them, and no ledger row is written.
    assertEquals((first.exit,first.last,first.value("BUILD036.batches"),first.value("BUILD036.check.search_rows_without_list")),(3,"BUILD036.result|check-failed","3","2"),first.all)
    assertEquals((count(config,"SELECT count(*) FROM ch_search_words"),index(config),ledger(config)),(rows-2,"valid",0))
    assertEquals(built(config).value("BUILD036.batches"),"1")
    complete(config,rows)
    assertEquals(ledger(config),1)
  }}

  test("specified: a range that is no id is refused before any object") { started { (config,db) =>
    earlier(config)
    List("from","until").foreach { bound =>
      val refused=script(config,bound->"0-0")
      assertEquals((refused.exit,refused.last),(3,"BUILD036.result|refused-invalid-range"),refused.all)
    }
    assertEquals(count(config,"SELECT count(*) FROM pg_class WHERE relname='ch_search_words'")+count(config,"SELECT count(*) FROM pg_proc WHERE proname='ch_words_plain'"),0)
  }}

  test("specified: a chunk outside the domain stops the script with its id") { started { (config,db) =>
    val rows=450
    val planting=generation(config,db)
    earlier(config)
    planted(config,planting,1,rows+1)
    // In the third batch: a chunk without anything, and one without tags, which is inside the domain.
    val outside=id(440)
    admin(config,s"UPDATE ch_chunks SET value='{}' WHERE id='$outside'",s"UPDATE ch_chunks SET value=value-'tags' WHERE id='${id(430)}'")
    val ran=script(config)
    assertEquals(ran.exit,3,ran.all)
    val named="[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}".r.findAllIn(ran.all).toSet
    assertEquals(named,Set(outside.toString))
    assert(ran.err.contains("23502") && ran.err.contains(s"outside the domain: $outside"),ran.err)
    assert(!ran.lines.exists(_.startsWith("BUILD036.result|")),ran.all)
    // The two batches before it are committed; no index, no ledger row.
    assertEquals((count(config,"SELECT count(*) FROM ch_search_words"),index(config),ledger(config)),(2*batchRows,"missing",0))
    // Once the row is as the functions need it, the script goes on from there.
    admin(config,s"UPDATE ch_chunks SET value=jsonb_build_object('text','repaired','summary','','tags','[]'::jsonb) WHERE id='$outside'")
    assertEquals(built(config).value("BUILD036.batches"),"1")
    complete(config,rows)
  }}

  test("specified: the script refuses another role than the tables' owner") {
    val owner="search_words_owner_"+UUID.randomUUID().toString.replace("-","")
    val cluster=Fixtures.config()
    PostgresAdapter.required()
    admin(cluster,s"CREATE ROLE $owner NOLOGIN")
    try started { (config,db) =>
      val planting=generation(config,db)
      earlier(config)
      planted(config,planting,1,31)
      // The service's tables and its schema are the second role's.
      admin(config,s"""DO $$$$ DECLARE name text; BEGIN FOR name IN SELECT c.relname FROM pg_class c WHERE c.relnamespace='public'::regnamespace AND c.relkind='r' LOOP
        EXECUTE format('ALTER TABLE public.%I OWNER TO $owner',name); END LOOP; END $$$$""",s"ALTER SCHEMA public OWNER TO $owner")
      val refused=script(config)
      assertEquals((refused.exit,refused.last),(3,"BUILD036.result|refused-another-role"),refused.all)
      assertEquals(List("BUILD036.role","BUILD036.owner.ch_search_chunks","BUILD036.owner.ch_revision_info","BUILD036.as_owner").map(refused.value),
        List(config.databaseUser,owner,owner,s"psql -X -q -v ON_ERROR_STOP=1 -c 'SET ROLE $owner' -f chronicle/scripts/build-036-search-words.sql"))
      // Before any object.
      assertEquals(count(config,"SELECT count(*) FROM pg_class WHERE relname IN('ch_search_words','ch_search_words_fts')")+
        count(config,"SELECT count(*) FROM pg_proc WHERE proname IN('ch_words_plain','ch_words_cased','ch_word_list','ch_passage_words','ch_metadata_words','ch_write_search_words','ch_write_revision_words')")+
        count(config,"SELECT count(*) FROM pg_attribute WHERE attrelid='ch_revision_info'::regclass AND attname='words'")+ledger(config),0)
      // psql -c 'SET ROLE <owner>' -f <script> runs the whole file as that role: everything it made is the owner's.
      val ran=psql(config,build,List("-c",s"SET ROLE $owner"))
      assertEquals((ran.exit,ran.last,ran.value("BUILD036.role")),(0,"BUILD036.result|built",owner),ran.all)
      complete(config,30)
      assertEquals(connected(config)(c => Sql.rows(c,"""SELECT pg_get_userbyid(relowner)::text FROM pg_class WHERE relname IN('ch_search_words','ch_search_words_fts','ch_search_words_pkey')
        UNION ALL SELECT pg_get_userbyid(proowner)::text FROM pg_proc WHERE proname IN('ch_words_plain','ch_words_cased','ch_word_list','ch_passage_words','ch_metadata_words','ch_write_search_words','ch_write_revision_words')""")(_.getString(1))),
        List.fill(10)(owner))
      // The owner's own statement, as the service's role runs it: the trigger writes the list.
      connected(config) { c => exec(c,s"SET ROLE $owner"); plant(c,planting,31,41) }
      complete(config,40)
      // The down-script checks the role as well.
      val downRefused=downScript(config)
      assertEquals((downRefused.exit,downRefused.last),(3,"DOWN036.result|refused-another-role"),downRefused.all)
      assertEquals(psql(config,down,List("-c",s"SET ROLE $owner")).last,"DOWN036.result|preflight-complete")
      assertEquals(exists(config,"ch_search_words"),true)
    } finally admin(cluster,s"DROP ROLE $owner")
  }

  test("specified: a lock that is not granted in time leaves nothing") { started { (config,db) =>
    earlier(config)
    connected(config) { reader =>
      // An open transaction that has read the table, as a reader of the serving release holds it.
      reader.setAutoCommit(false)
      Sql.one(reader,"SELECT count(*) FROM ch_revision_info")(_.getInt(1))
      val ran=script(config,"lock_timeout"->"200ms")
      assertEquals(ran.exit,3,ran.all)
      assert(ran.err.contains("canceling statement due to lock timeout"),ran.err)
      assertEquals(ran.value("BUILD036.lock_timeout"),"200ms")
      assert(!ran.lines.exists(_.startsWith("BUILD036.result|")),ran.all)
      // The statement that waited changed nothing, and nothing after it ran.
      assertEquals(count(config,"SELECT count(*) FROM pg_attribute WHERE attrelid='ch_revision_info'::regclass AND attname='words'")+
        count(config,"SELECT count(*) FROM pg_trigger WHERE tgname='ch_revision_words_written'")+count(config,"SELECT count(*) FROM pg_proc WHERE proname='ch_write_revision_words'")+ledger(config),0)
      assertEquals(index(config),"missing")
      reader.rollback()
    }
    // The transaction ended: the script again builds, under its own lock timeout.
    assertEquals(built(config).value("BUILD036.lock_timeout"),"5s")
    assertEquals((count(config,"SELECT count(*) FROM pg_attribute WHERE attrelid='ch_revision_info'::regclass AND attname='words'"),index(config),ledger(config)),(1,"valid",1))
  }}

  test("specified: step 2 waits for the start lock, and the wait is not bounded by its lock timeout") { started { (config,db) =>
    val rows=30
    val timeoutMs=200
    val planting=generation(config,db)
    earlier(config)
    planted(config,planting,1,rows+1)
    val ran=connected(config) { holder =>
      // The start lock, as the first phase of a start holds it.
      Sql.exec(holder,"SELECT pg_advisory_lock(?)",startLock)
      val (_,task)=UploadHooks.started("build-036-of-the-case")(script(config,"lock_timeout"->s"${timeoutMs}ms"))
      try connected(config) { observer =>
        /** For how many milliseconds the script's session has waited for the start lock, while it waits for it. */
        def waited: Option[Long] = Sql.one(observer,"""SELECT (extract(epoch FROM clock_timestamp()-coalesce(l.waitstart,clock_timestamp()))*1000)::bigint
          FROM pg_locks l JOIN pg_stat_activity a ON a.pid=l.pid
          WHERE l.locktype='advisory' AND (l.classid::bigint<<32|l.objid::bigint)=? AND l.objsubid=1 AND NOT l.granted AND a.application_name=?""",startLock,scriptSession)(_.getLong(1))
        while(!waited.exists(_>timeoutMs) && !task.isDone) Thread.sleep(5)
        assert(!task.isDone,"the script ended without a wait for the start lock that outlasts its lock timeout")
        // It waits for nothing else, and nothing of step 2 is done.
        assertEquals(waits(observer).map(_.contains("pg_advisory_lock")),List(true))
        assertEquals((exists(config,"ch_search_words"),count(config,"SELECT count(*) FROM pg_proc WHERE proname='ch_words_plain'")),(false,0))
      } finally Sql.exec(holder,"SELECT pg_advisory_unlock(?)",startLock)
      task.get(childLimit.toSeconds,TimeUnit.SECONDS)
    }
    // The holder released: the script ends as without the lock, step 2 under the timeout it was given.
    assertEquals((ran.exit,ran.last),(0,"BUILD036.result|built"),ran.all)
    assertEquals(ran.lines.filter(line => List("BUILD036.start_lock|","BUILD036.lock_timeout|","BUILD036.objects|").exists(line.startsWith)),
      List("BUILD036.start_lock|held",s"BUILD036.lock_timeout|${timeoutMs}ms","BUILD036.objects|present"),ran.all)
    complete(config,rows)
    assertEquals((index(config),ledger(config)),("valid",1))
  }}

  test("specified: the start lock is released before the batches") { started { (config,db) =>
    val rows=30
    val planting=generation(config,db)
    earlier(config)
    planted(config,planting,1,rows+1)
    /** Whether another session gets the start lock at once (it gives it back by ending). */
    def free: Boolean = connected(config)(c => Sql.one(c,"SELECT pg_try_advisory_lock(?)",startLock)(_.getBoolean(1)).get)
    // The objects, by a run confined to no id: the case's gate needs the lists' table.
    val objects=script(config,"until"->id(1).toString)
    assertEquals((objects.exit,objects.last,objects.value("BUILD036.start_lock")),(0,"BUILD036.result|range-complete","held"),objects.all)
    gate(config)
    // A run whose first batch stands at the gate: its step 2 is behind it.
    val half=held(config,"until"->id(rows/2+1).toString)(assertEquals(free,true,"the script holds the start lock in a batch"))
    assertEquals((half.exit,half.last,half.value("BUILD036.start_lock"),half.value("BUILD036.batches")),(0,"BUILD036.result|range-complete","held","1"),half.all)
    // A run held up at its index build by an open transaction that has written the lists' table.
    val whole=connected(config) { holder =>
      deleting(holder,planting,rows)
      val (_,task)=UploadHooks.started("build-036-of-the-case")(script(config))
      connected(config) { observer =>
        while(waits(observer).isEmpty && !task.isDone) Thread.sleep(5)
        assert(!task.isDone,"the script ended although a transaction that wrote the lists' table is open")
        assertEquals(waits(observer).map(_.contains("CREATE INDEX CONCURRENTLY")),List(true))
      }
      assertEquals(free,true,"the script holds the start lock after step 2")
      holder.commit()
      task.get(childLimit.toSeconds,TimeUnit.SECONDS)
    }
    assertEquals((whole.exit,whole.last,whole.value("BUILD036.start_lock")),(0,"BUILD036.result|built","held"),whole.all)
    complete(config,rows-1)
    assertEquals((index(config),ledger(config)),("valid",1))
  }}

  test("specified: sessions started together over ranges all end range-complete") { started { (config,db) =>
    val sessions=6
    val share=100
    val rows=sessions*share
    val planting=generation(config,db)
    earlier(config)
    planted(config,planting,1,rows+1)
    // Each session over the ids between two bounds; the threads start their sessions when all six are ready.
    val ready=new java.util.concurrent.CyclicBarrier(sessions)
    val tasks=(0 until sessions).toList.map { n =>
      UploadHooks.started(s"build-036-of-the-case-$n") {
        ready.await(childLimit.toSeconds,TimeUnit.SECONDS)
        script(config,"from"->id(n*share).toString,"until"->id((n+1)*share).toString)
      }._2
    }
    val ran=tasks.map(_.get(2*childLimit.toSeconds,TimeUnit.SECONDS))
    assertEquals(ran.map(session => (session.exit,session.last)),List.fill(sessions)((0,"BUILD036.result|range-complete")),ran.map(_.all).mkString("\n"))
    assertEquals(ran.map(session => (session.value("BUILD036.batches"),session.value("BUILD036.range.search_rows_without_list"))),List.fill(sessions)(("1","0")))
    // `from` and `until` are exclusive: the six rows whose ids are bounds are left, with the heads, the index and the ledger row.
    assertEquals((count(config,"SELECT count(*) FROM ch_search_words"),index(config),ledger(config)),(rows-sessions,"missing",0))
    val last=built(config)
    assertEquals(List("BUILD036.lists","BUILD036.batches").map(last.value),List((rows-sessions).toString,"1"))
    complete(config,rows)
    assertEquals((index(config),ledger(config),headsWithoutLists(config)),("valid",1,0))
  }}

  /** The entries read from the lists' primary-key index, as the statistics hold them once the runs of the script so far,
    * which have made `lists` lists, have ended and reported. A backend reports what it counted when it ends, a moment
    * after psql has returned. The wait for that report reads two states and sleeps for nothing but its next reading: the
    * inserts into ch_search_words that the statistics hold are the lists made (the last of them are reported in the
    * step that reports the index's entries), and no session of the script is left in pg_stat_activity. It relies on the
    * order in which a PostgreSQL backend ends (read in REL_18_STABLE): it reports its counters in pgstat_shutdown_hook,
    * a before_shmem_exit callback (utils/activity/pgstat.c), and gives up its place in pg_stat_activity in
    * pgstat_beshutdown_hook, an on_shmem_exit callback (utils/activity/backend_status.c); shmem_exit runs every
    * before_shmem_exit callback before any on_shmem_exit one (storage/ipc/ipc.c). The inserts alone would not do: a
    * session also reports whenever it is idle a second after its last report, so a run's inserts can be reported before
    * its last statement has read the index. */
  private def indexEntriesRead(config: Config,lists: Int): Long = connected(config) { c =>
    def reported: (Long,Int) = Sql.one(c,"""SELECT coalesce((SELECT n_tup_ins FROM pg_stat_user_tables WHERE relname='ch_search_words'),-1),
      (SELECT count(*) FROM pg_stat_activity WHERE application_name=? AND datname=current_database())""",scriptSession)(r => (r.getLong(1),r.getInt(2))).get
    val deadline=System.nanoTime()+childLimit.toNanos
    var seen=reported
    while(seen!=(lists.toLong,0)) {
      assert(System.nanoTime()<deadline,s"the statistics hold $seen (inserted lists, sessions of the script) and not ($lists,0) within $childLimit")
      Thread.sleep(5)
      seen=reported
    }
    Sql.one(c,"SELECT idx_tup_read FROM pg_stat_user_indexes WHERE indexrelname='ch_search_words_pkey'")(_.getLong(1)).get
  }

  test("specified: a run over a range does not read the lists below it") { started { (config,db) =>
    val below=1000
    val above=2*batchRows+1
    val planting=generation(config,db)
    earlier(config)
    planted(config,planting,1,below+above+1)
    // The lists of the lower part, by a run confined to it.
    val lower=script(config,"until"->id(below+1).toString)
    assertEquals((lower.exit,lower.last,lower.value("BUILD036.batches"),lower.value("BUILD036.range.search_rows_without_list")),(0,"BUILD036.result|range-complete","5","0"),lower.all)
    // The device: a session that may use no nested loop, no hash join and no sort plans the batch's anti-join as the
    // planner does on an archive of millions of rows and not on this one: a merge join over the two primary-key indexes.
    // Its scan of the lists starts at the smallest id it is allowed, so without bounds of its own every batch reads the
    // lists of the lower part. The device also makes merge joins of the batch's other joins, which then walk
    // ch_search_chunks_pkey and ch_chunks_pkey; on production those are nested loops, and the case does not count them.
    val device=List("SET enable_nestloop = off","SET enable_hashjoin = off","SET enable_sort = off")
    // The control of the device, which fails when a later planner plans otherwise under it and the device needs replacing.
    // History, not the script's text: the batch's select as it was before its lists had the range's bounds
    // (build-036-search-words.sql at cff132175), over the upper range, planned and not executed.
    val unbounded=s"SELECT s.id FROM ch_search_chunks s WHERE s.id > '${id(below)}' AND s.id < 'ffffffff-ffff-ffff-ffff-ffffffffffff' AND NOT EXISTS(SELECT 1 FROM ch_search_words w WHERE w.id = s.id) ORDER BY s.id LIMIT $batchRows FOR KEY SHARE OF s SKIP LOCKED"
    val plan=connected(config) { c => exec(c,device*); Sql.rows(c,"EXPLAIN "+unbounded)(_.getString(1)) }
    val join=plan.indexWhere(_.contains("->  Merge Anti Join"))
    val scan=plan.indexWhere(line => "->  Index (Only )?Scan using ch_search_words_pkey on ch_search_words w".r.findFirstIn(line).nonEmpty)
    val ofScan=plan.drop(scan+1).takeWhile(!_.contains("->"))
    assert(join>=0 && scan>join && !ofScan.exists(_.contains("Index Cond")),
      "the device no longer gives a merge anti-join that scans the lists' primary key without a condition; it needs replacing:\n"+plan.mkString("\n"))
    val before=indexEntriesRead(config,below)
    val upper=psql(config,build,device.flatMap(setting => List("-c",setting)),"from"->id(below).toString)
    assertEquals((upper.exit,upper.last,upper.value("BUILD036.batches"),upper.value("BUILD036.range.search_rows_without_list")),(0,"BUILD036.result|range-complete","3","0"),upper.all)
    val read=indexEntriesRead(config,below+above)-before
    assert(read<below,s"the run over the upper part read $read entries of ch_search_words_pkey; $below lists lie below its range")
    // Every search row above the bound has its one list (the lists' id is their primary key).
    assertEquals((count(config,"SELECT count(*) FROM ch_search_chunks WHERE id>?",id(below)),count(config,"SELECT count(*) FROM ch_search_chunks s JOIN ch_search_words w ON w.id=s.id WHERE s.id>?",id(below))),(above,above))
    complete(config,below+above)
    assertEquals((index(config),ledger(config)),("missing",0))
  }}

  test("specified: a large archive refuses the start until the lists are built") { started { (config,db) =>
    assertEquals((Database.startupWordRows,Database.startupWordHeads),(10000,50000))
    val planting=generation(config,db)
    earlier(config)
    planted(config,planting,1,4)
    def start(rows: Int,heads: Int): Unit = new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),_ => (),Database.startupCandidateIndexBytes,rows,heads).start(ArchiveDeclaration.of(config,IndexProfileCatalog.current(config)),_ => ())
    def refused(rows: Int,heads: Int,detail: String): Unit = {
      val error=intercept[DomainError](start(rows,heads))
      assertEquals((error.code,error.detail),("migration-required",detail))
      // The start left nothing.
      assertEquals((exists(config,"ch_search_words"),ledger(config)),(false,0))
    }
    // Three search rows, one source.
    refused(2,1,"""ch_search_chunks has more than 2 rows and the word lists of this release are not built; before starting this release run chronicle/scripts/build-036-search-words.sql (docs/operations.md, "Word lists")""")
    refused(3,0,"""ch_sources has more than 0 rows and the word lists of this release are not built; before starting this release run chronicle/scripts/build-036-search-words.sql (docs/operations.md, "Word lists")""")
    built(config)
    start(2,0)
    complete(config,3)
    // At its bounds a start builds by itself.
    earlier(config)
    start(3,1)
    complete(config,3)
    assertEquals((index(config),ledger(config),headsWithoutLists(config)),("valid",1,0))
  }}

  test("specified: an invalid word index refuses the start") { started { (config,db) =>
    val planting=generation(config,db)
    planted(config,planting,1,11)
    /** The operator's psql session: autocommit, as CREATE INDEX CONCURRENTLY requires. */
    def operator(statements: String*): Unit = Using.resource(DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Fixtures.databasePassword))(exec(_,statements*))
    def refused(detail: String): Unit = { val error=intercept[DomainError](db.initialize()); assertEquals((error.code,error.detail),("migration-required",detail)) }
    val invalid="""index ch_search_words_fts is invalid (an interrupted concurrent build); before starting this release, in psql as the table's owner (the serving release may keep running): DROP INDEX CONCURRENTLY ch_search_words_fts; then run chronicle/scripts/build-036-search-words.sql (docs/operations.md, "Word lists") again"""
    val missing="""index ch_search_words_fts is missing although the word lists are recorded as built; before starting this release run chronicle/scripts/build-036-search-words.sql (docs/operations.md, "Word lists")"""
    // An interrupted build: it waits for an open writer of the table until its lock timeout ends it.
    operator("DROP INDEX CONCURRENTLY ch_search_words_fts")
    refused(missing)
    connected(config) { writer =>
      writer.setAutoCommit(false)
      Sql.exec(writer,"UPDATE ch_search_words SET ordinal=ordinal")
      intercept[SQLException](operator("SET lock_timeout='100ms'","CREATE INDEX CONCURRENTLY ch_search_words_fts ON ch_search_words USING gin(words)"))
      writer.rollback()
    }
    assertEquals(index(config),"invalid")
    refused(invalid)
    // The script's own build passes over the index that is there; its final check fails and names the remedy.
    val failed=script(config)
    assertEquals((failed.exit,failed.last,failed.value("BUILD036.check.valid_index")),(3,"BUILD036.result|check-failed","0"),failed.all)
    // Without the ledger row as well: a start does not build over an invalid index.
    admin(config,"DELETE FROM ch_schema_migrations WHERE version=36")
    refused(invalid)
    assertEquals((index(config),ledger(config)),("invalid",0))
    operator("DROP INDEX CONCURRENTLY ch_search_words_fts")
    built(config)
    db.initialize()
    assertEquals((index(config),ledger(config)),("valid",1))
    complete(config,10)
  }}

  test("specified: the previous release's statements keep the lists complete") { started { (config,db) =>
    val archive=new PostgresArchive(db,config)
    val planting=generation(config,db)
    // PassageStorage.writeSearchRows at 5ec217235, two statements of one publication.
    planted(config,planting,1,501)
    planted(config,planting,501,601)
    complete(config,600)
    // PassageStorage.retireRangeStep at 5ec217235.
    assertEquals(connected(config)(c => Sql.exec(c,"DELETE FROM ch_search_chunks WHERE id IN(SELECT id FROM ch_chunks WHERE generation=? AND ordinal>=? AND ordinal<?)",planting,101,301)),200)
    complete(config,400)
    // ArchiveProjection.info at 5ec217235: the row of a revision, its columns named.
    val base=request(messages(2,"opening kubectl"),None,0)
    val revision=base.copy(metadata=base.metadata.copy(title="Fix gateway_deploy.py",gitBranch=Some("agent/ArchiveIndex")))
    val stored=archive.ingest("b",revision)
    val (metadata,source)=connected(config)(c => Sql.one(c,"SELECT metadata::text,source::text FROM ch_revision_info WHERE session_id=? AND revision=1",stored.sessionId)(r => (r.getString(1),r.getString(2))).get)
    connected(config) { c =>
      Sql.exec(c,"DELETE FROM ch_revision_info WHERE session_id=? AND revision=1",stored.sessionId)
      Sql.exec(c,"INSERT INTO ch_revision_info(session_id,revision,metadata,source,completion,redacted,last_timestamp,last_timestamp_order,message_count,lexical_version) VALUES(?,?,?::jsonb,?::jsonb,?,?,NULL,NULL,?,1)",
        stored.sessionId,1,metadata,source,"Quiescent",false,2)
    }
    assertEquals(one(config,"SELECT (words=ch_metadata_words(metadata,source) AND cardinality(words)=?)::text FROM ch_revision_info WHERE session_id=? AND revision=1",
      ArchiveProjection.metadataValues(revision.metadata,revision.source).size,stored.sessionId),"true")
    assertEquals(headsWithoutLists(config),0)
  }}

  test("specified: the down-script leaves the schema as it was before migration 036") { started { (config,db) =>
    val archive=new PostgresArchive(db,config)
    archive.ingest("a",request(messages(130,"opening kubectl"),None,0))
    drain(worker(archive,config,false))
    complete(config,130)
    /** The schema public as the catalog prints it, and the ledger. */
    def schema(): Map[String,Set[String]] = connected(config) { c =>
      def texts(sql: String): Set[String] = Sql.rows(c,sql)(_.getString(1)).toSet
      Map("columns" -> texts("""SELECT concat_ws(' ',c.relname,a.attname,format_type(a.atttypid,a.atttypmod),a.attnotnull) FROM pg_class c JOIN pg_attribute a ON a.attrelid=c.oid
          WHERE c.relnamespace='public'::regnamespace AND c.relkind IN('r','v') AND a.attnum>0 AND NOT a.attisdropped"""),
        "indexes" -> texts("SELECT indexdef FROM pg_indexes WHERE schemaname='public'"),
        "triggers" -> texts("SELECT pg_get_triggerdef(t.oid) FROM pg_trigger t JOIN pg_class c ON c.oid=t.tgrelid WHERE NOT t.tgisinternal AND c.relnamespace='public'::regnamespace"),
        "constraints" -> texts("SELECT concat_ws(' ',conrelid::regclass,conname,pg_get_constraintdef(oid)) FROM pg_constraint WHERE connamespace='public'::regnamespace"),
        "functions" -> texts("SELECT p.oid::regprocedure::text FROM pg_proc p WHERE p.pronamespace='public'::regnamespace AND NOT EXISTS(SELECT 1 FROM pg_depend d WHERE d.objid=p.oid AND d.deptype='e')"),
        "ledger" -> texts("SELECT version::text FROM ch_schema_migrations"))
    }
    val before=schema()
    // What migration 036 and the build of its lists made, by name.
    val made=Map(
      "columns" -> Set("ch_search_words id uuid t","ch_search_words generation uuid t","ch_search_words session_id uuid t","ch_search_words revision integer t","ch_search_words profile text t",
        "ch_search_words ordinal integer t","ch_search_words words tsvector t","ch_revision_info words tsvector[] f"),
      "indexes" -> Set("CREATE UNIQUE INDEX ch_search_words_pkey ON public.ch_search_words USING btree (id)","CREATE INDEX ch_search_words_fts ON public.ch_search_words USING gin (words)"),
      "triggers" -> Set("CREATE TRIGGER ch_search_words_written AFTER INSERT ON public.ch_search_chunks REFERENCING NEW TABLE AS added FOR EACH STATEMENT EXECUTE FUNCTION ch_write_search_words()",
        "CREATE TRIGGER ch_revision_words_written BEFORE INSERT ON public.ch_revision_info FOR EACH ROW EXECUTE FUNCTION ch_write_revision_words()"),
      "constraints" -> Set("ch_search_words ch_search_words_pkey PRIMARY KEY (id)","ch_search_words ch_search_words_id_fkey FOREIGN KEY (id) REFERENCES ch_search_chunks(id) ON DELETE CASCADE",
        "ch_search_words ch_search_words_generation_not_null NOT NULL generation","ch_search_words ch_search_words_id_not_null NOT NULL id","ch_search_words ch_search_words_ordinal_not_null NOT NULL ordinal",
        "ch_search_words ch_search_words_profile_not_null NOT NULL profile","ch_search_words ch_search_words_revision_not_null NOT NULL revision","ch_search_words ch_search_words_session_id_not_null NOT NULL session_id",
        "ch_search_words ch_search_words_words_not_null NOT NULL words"),
      "functions" -> Set("ch_words_plain(text)","ch_words_cased(text)","ch_word_list(text)","ch_passage_words(jsonb)","ch_metadata_words(jsonb,jsonb)","ch_write_search_words()","ch_write_revision_words()"),
      "ledger" -> Set("36"))
    made.foreach((kind,names) => assertEquals(names.diff(before(kind)),Set.empty[String],kind))
    val without=before.map((kind,names) => kind -> names.diff(made(kind)))
    val database=OwnedDatabase.name(config)
    // The preflight and the dry-run change nothing; an apply without the preflight's plan is refused.
    val plan=downScript(config)
    assertEquals((plan.exit,plan.last),(0,"DOWN036.result|preflight-complete"),plan.all)
    assertEquals(List("table","column","index","triggers","functions","ledger","lists","metadata_lists").map(key => plan.value(s"DOWN036.$key")),List("t","t","1","2","7","1","130","1"))
    val dry=downScript(config,"mode"->"dry-run")
    assertEquals((dry.exit,dry.last,dry.value("DOWN036.plan")),(0,"DOWN036.result|dry-run-complete",plan.value("DOWN036.plan")),dry.all)
    val unconfirmed=downScript(config,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->"stale")
    assertEquals((unconfirmed.exit,unconfirmed.last),(3,"DOWN036.result|refused-unconfirmed"),unconfirmed.all)
    assertEquals(downScript(config,"mode"->"sideways").exit,3)
    assertEquals(schema(),before)
    complete(config,130)
    val applied=downScript(config,"mode"->"apply","apply_irreversible"->"yes","confirm_database"->database,"expect_plan"->plan.value("DOWN036.plan"))
    assertEquals((applied.exit,applied.last),(0,"DOWN036.result|applied"),applied.all)
    // The table took the index of a list's place (migration 042) with it; the ledger keeps its row 42, and the
    // start below builds the index again (unit U10).
    val place="CREATE INDEX ch_search_words_place ON public.ch_search_words USING btree (uuid_send(session_id), ordinal)"
    assert(without("indexes")(place))
    assertEquals(schema(),without.updated("indexes",without("indexes")-place))
    assertEquals(downScript(config).last,"DOWN036.result|absent")
    // The release before migration 036 serves on it: its statement writes search rows, and nothing lists them.
    planted(config,generation(config,db),1,6)
    assertEquals(count(config,"SELECT count(*) FROM ch_search_chunks"),135)
    // This release builds everything again at its next start.
    db.initialize()
    assertEquals(schema(),before)
    complete(config,135)
  }}

  // The index on a list's place (migration 042; the word-search specification, section 11): the start's gate, the
  // operator's commands, and the expression without planner statistics.

  /** A start of `db` with `bound` for the index of a list's place and the production's other bounds; the lines it
    * reported beside the claim order's. */
  private def placeStart(config: Config,db: Database,bound: Long): List[String] = {
    val lines=scala.collection.mutable.ListBuffer.empty[String]
    new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),_ => (),Database.startupCandidateIndexBytes,Database.startupWordRows,Database.startupWordHeads,
      Database.startupEmbeddingPartIndexBytes,Database.startupSearchIndexBytes,bound).start(ArchiveDeclaration.of(config,IndexProfileCatalog.current(config)),line => { lines+=line; () })
    lines.toList.filterNot(_.startsWith("claim order start fill rows="))
  }
  /** The index of a list's place as the catalog has it: its definition with its validity, the statistics target of
    * its expression (none: the default) and how many statistics the catalog stores of it (the fixture's role reads
    * `pg_statistic`). None: no such index. */
  private def place(config: Config): Option[(String,Option[Int],Int)] = connected(config)(c => Sql.one(c,"""SELECT concat_ws(' ',pg_get_indexdef(i.indexrelid),i.indisvalid),
    (SELECT a.attstattarget FROM pg_attribute a WHERE a.attrelid=i.indexrelid AND a.attnum=1),(SELECT count(*) FROM pg_statistic st WHERE st.starelid=i.indexrelid)
    FROM pg_index i WHERE i.indexrelid=to_regclass('ch_search_words_place')""")(r => (r.getString(1),Option(r.getObject(2)).map(_ => r.getInt(2)),r.getInt(3))))
  private val placeBuilt="CREATE INDEX ch_search_words_place ON public.ch_search_words USING btree (uuid_send(session_id), ordinal) t"
  /** The index as a start leaves it: valid, the target 0, no statistics. */
  private val placeSettled=Some((placeBuilt,Some(0),0))
  private val placeTargetLine="index ch_search_words_place: the statistics target of its expression set to 0 (it was the default)"
  private val placeStatisticsLine="index ch_search_words_place: the planner statistics of its expression removed"
  /** The operator's psql session: autocommit, as CREATE INDEX CONCURRENTLY requires. */
  private def operator(config: Config,statements: String*): Unit = Using.resource(DriverManager.getConnection(config.jdbcUrl,config.databaseUser,Fixtures.databasePassword))(exec(_,statements*))
  /** The psql commands a refusal prints, as it prints them: what stands after the words that say where to run them,
    * one command to each semicolon. */
  private def printed(detail: String): List[String] = {
    val where="in psql as the table's owner (the serving release may keep running): "
    assert(detail.contains(where) && detail.endsWith(";"),detail)
    detail.drop(detail.indexOf(where)+where.length).split(';').toList.map(_.trim)
  }
  /** Statistics of the table's own columns that an `ANALYZE` stored: the control of "no statistics of the expression". */
  private def tableStatistics(config: Config): Int = count(config,"SELECT count(*) FROM pg_statistic WHERE starelid='ch_search_words'::regclass")

  test("specified: a start builds the index of a list's place with the statistics target 0 of its expression, and an ANALYZE stores no statistics of it") { started { (config,db) =>
    assertEquals(Database.placeIndex,"ch_search_words_place")
    // On an empty database: built by the start, in the start's transaction, with the target.
    assertEquals((place(config),count(config,"SELECT count(*) FROM ch_schema_migrations WHERE version=42")),(placeSettled,1))
    planted(config,generation(config,db),1,401)
    complete(config,400)
    admin(config,"ANALYZE ch_search_words")
    // The table's columns have their statistics, `words` and the index's expression none.
    assertEquals((place(config),tableStatistics(config)),(placeSettled,6))
    assertEquals(count(config,"SELECT count(*) FROM pg_stats WHERE tablename='ch_search_words' AND attname='words'")+count(config,"SELECT count(*) FROM pg_stats WHERE tablename='ch_search_words_place'"),0)
    // A second start finds it, changes nothing and reports nothing; also with no byte of the table admitted.
    val oid=count(config,"SELECT 'ch_search_words_place'::regclass::oid::int")
    assertEquals((placeStart(config,db,Database.startupPlaceIndexBytes),placeStart(config,db,0L)),(Nil,Nil))
    assertEquals((place(config),count(config,"SELECT 'ch_search_words_place'::regclass::oid::int")),(placeSettled,oid))
    // The index gone and the ledger's row there (the down-script of migration 036 leaves that: it drops the table):
    // a start builds it again within the bound.
    operator(config,"DROP INDEX CONCURRENTLY ch_search_words_place")
    assertEquals((place(config),count(config,"SELECT count(*) FROM ch_schema_migrations WHERE version=42")),(None,1))
    assertEquals(placeStart(config,db,Database.startupPlaceIndexBytes),Nil)
    assertEquals(place(config),placeSettled)
    admin(config,"ANALYZE ch_search_words")
    assertEquals(place(config),placeSettled)
  }}

  test("specified: a table of lists above the bound without the index of a list's place, and an invalid index at any size, refuse the start with the operator's commands, and the commands as printed let the next start pass") { started { (config,db) =>
    assertEquals(Database.startupPlaceIndexBytes,1024L*1024*1024)
    assertEquals((Database.placeIndexBuild,Database.placeIndexUnmeasured),
      ("CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_words_place ON ch_search_words(uuid_send(session_id),ordinal)","ALTER INDEX ch_search_words_place ALTER COLUMN 1 SET STATISTICS 0"))
    planted(config,generation(config,db),1,401)
    val bytes=count(config,"SELECT pg_relation_size('ch_search_words')::int")
    assert(bytes>0)
    def refused(bound: Long): String = {
      val error=intercept[DomainError](placeStart(config,db,bound))
      assertEquals(error.code,"migration-required")
      error.detail
    }
    val commands="CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_words_place ON ch_search_words(uuid_send(session_id),ordinal); ALTER INDEX ch_search_words_place ALTER COLUMN 1 SET STATISTICS 0;"
    val psql="in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0;"
    // No index, and the table's pages above a bound of one byte less.
    operator(config,"DROP INDEX CONCURRENTLY ch_search_words_place")
    val missing=refused(bytes-1L)
    assertEquals(missing,s"ch_search_words has $bytes bytes, more than the ${bytes-1L} a start builds index ch_search_words_place on; before starting this release, $psql $commands")
    assertEquals(place(config),None,"the refused start built nothing")
    // The commands as printed, and an ANALYZE after them: a start above the bound passes, and corrects nothing.
    assertEquals(printed(missing),List("SET statement_timeout=0","SET lock_timeout=0","CREATE INDEX CONCURRENTLY IF NOT EXISTS ch_search_words_place ON ch_search_words(uuid_send(session_id),ordinal)","ALTER INDEX ch_search_words_place ALTER COLUMN 1 SET STATISTICS 0"))
    operator(config,printed(missing)*)
    admin(config,"ANALYZE ch_search_words")
    assertEquals((placeStart(config,db,0L),place(config)),(Nil,placeSettled))
    // At the bound itself a start builds.
    operator(config,"DROP INDEX CONCURRENTLY ch_search_words_place")
    assertEquals((placeStart(config,db,bytes.toLong),place(config)),(Nil,placeSettled))
    // An interrupted operator build: it waits for an open writer of the table until its lock timeout ends it.
    operator(config,"DROP INDEX CONCURRENTLY ch_search_words_place")
    connected(config) { writer =>
      writer.setAutoCommit(false)
      Sql.exec(writer,"UPDATE ch_search_words SET ordinal=ordinal")
      intercept[SQLException](operator(config,"SET lock_timeout='100ms'",Database.placeIndexBuild))
      writer.rollback()
    }
    assertEquals(place(config).map(_._1.takeRight(1)),Some("f"))
    // Refused at any size: with the production's bound, which is above the table, and with none.
    val invalid=refused(Database.startupPlaceIndexBytes)
    assertEquals(invalid,s"index ch_search_words_place is invalid (an interrupted concurrent build); before starting this release, $psql DROP INDEX CONCURRENTLY ch_search_words_place; $commands")
    assertEquals(refused(0L),invalid)
    assertEquals(place(config).map(_._1.takeRight(1)),Some("f"),"the refused start left the index as it was")
    assertEquals(printed(invalid).drop(2).head,"DROP INDEX CONCURRENTLY ch_search_words_place")
    operator(config,printed(invalid)*)
    assertEquals((placeStart(config,db,0L),place(config)),(Nil,placeSettled))
  }}

  test("specified: a start leaves the expression of the index of a list's place without statistics: it sets another target to 0, removes stored statistics, and reports each") { started { (config,db) =>
    planted(config,generation(config,db),1,401)
    def rebuilt(after: String*): Unit = operator(config,(List("DROP INDEX CONCURRENTLY ch_search_words_place",Database.placeIndexBuild)++after)*)
    // The operator's first command alone: the target is the default one. No ANALYZE ran: no statistics.
    rebuilt()
    assertEquals(place(config),Some((placeBuilt,None,0)))
    assertEquals((placeStart(config,db,0L),place(config)),(List(placeTargetLine),placeSettled))
    admin(config,"ANALYZE ch_search_words")
    assertEquals((place(config),tableStatistics(config)),(placeSettled,6))
    // An ANALYZE between the operator's two commands: the row it stored stays through the second command and
    // through every later ANALYZE. The target is 0: the start removes the row.
    rebuilt("ANALYZE ch_search_words",Database.placeIndexUnmeasured,"ANALYZE ch_search_words")
    assertEquals(place(config),Some((placeBuilt,Some(0),1)))
    assertEquals((placeStart(config,db,0L),place(config)),(List(placeStatisticsLine),placeSettled))
    admin(config,"ANALYZE ch_search_words")
    assertEquals(place(config),placeSettled)
    // Both: the first command, an ANALYZE, and no second command.
    rebuilt("ANALYZE ch_search_words")
    assertEquals(place(config),Some((placeBuilt,None,1)))
    assertEquals((placeStart(config,db,0L),place(config)),(List(placeTargetLine,placeStatisticsLine),placeSettled))
    admin(config,"ANALYZE ch_search_words")
    assertEquals(place(config),placeSettled)
    // A target that somebody set: named in the line.
    operator(config,"ALTER INDEX ch_search_words_place ALTER COLUMN 1 SET STATISTICS 100","ANALYZE ch_search_words")
    assertEquals(place(config),Some((placeBuilt,Some(100),1)))
    assertEquals((placeStart(config,db,Database.startupPlaceIndexBytes),place(config)),
      (List("index ch_search_words_place: the statistics target of its expression set to 0 (it was 100)",placeStatisticsLine),placeSettled))
    // Nothing left to correct: nothing reported. The table's own statistics were not touched.
    assertEquals((placeStart(config,db,0L),place(config),tableStatistics(config)),(Nil,placeSettled,6))
  }}
}
