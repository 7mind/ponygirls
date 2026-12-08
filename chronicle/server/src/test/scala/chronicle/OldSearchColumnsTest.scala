package chronicle

import chronicle.api.*
import java.sql.{Connection,SQLException}
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Using

/** The old search columns after the word lists (word-search specification, R24 and O6). Every search reads the word
  * lists (`ch_search_words`), so this release ends what it still did for the two `tsvector` columns named `document`
  * (`ch_chunks`, `ch_search_chunks`) and for the index `ch_search_fts` over the second: a start drops the index and
  * makes both columns nullable (the migration [[migration]]), no start makes the index (`002.sql` made it at every
  * start), and a publication writes NULL in both columns (SearchWordsStorageTest has that case). The columns stay.
  *
  * Each case has a database of its own in the runner's cluster (OwnedDatabase). No earlier release can be run here,
  * so what the release before this one leaves and does is repeated by its own statements, kept below from
  * `aff4db316`: the listing of the two tables after its start ([[before]]), the statement of its `002.sql` that makes
  * the index, the two INSERT statements of its `PassageStorage`.
  *
  * Not held here: that no search, publication, read or count answers otherwise. The suites of the searches hold it,
  * on rows that the product wrote with NULL since this release; SearchRulesPostgresTest drops both columns and
  * compares every search. */
final class OldSearchColumnsTest extends munit.FunSuite {
  import OwnedDatabase.{connected,service}
  import SearchWordsFixtures.*
  override val munitTimeout=5.minutes
  /** The unit's migration file. Its number is written here and nowhere else in this suite. */
  private val migration="043_old_search_columns.sql"
  private val version=migration.takeWhile(_.isDigit).toInt

  private def exec(c: Connection,statements: String*): Unit = statements.foreach(sql => Using.resource(c.createStatement())(_.execute(sql)))
  private def admin(config: Config,statements: String*): Unit = connected(config)(exec(_,statements*))
  private def texts(config: Config,sql: String,args: Sql.Param*): List[String] = connected(config)(c => Sql.rows(c,sql,args*)(_.getString(1)))
  private def resource(name: String): String = {
    val stream=getClass.getResourceAsStream(s"/$name")
    assert(stream!=null,s"no migration resource $name")
    Using.resource(stream)(open => Using.resource(scala.io.Source.fromInputStream(open))(_.mkString))
  }
  /** A database of the case's own that this release started. */
  private def started(run: (Config,Database) => Unit): Unit = OwnedDatabase.created("old_search_columns")(config => service(config) { db => db.initialize(); run(config,db) })

  /** Every column of the two tables with its position, its type and whether it is NOT NULL, and every index of the
    * two tables with its definition and whether it is valid. */
  private def listing(config: Config): List[String] = texts(config,"""
    SELECT 'column '||t.relname||'.'||a.attname||' #'||a.attnum||' '||format_type(a.atttypid,a.atttypmod)||CASE WHEN a.attnotnull THEN ' NOT NULL' ELSE '' END
      FROM pg_attribute a JOIN pg_class t ON t.oid=a.attrelid WHERE t.oid IN('ch_chunks'::regclass,'ch_search_chunks'::regclass) AND a.attnum>0 AND NOT a.attisdropped
    UNION ALL SELECT 'index '||pg_get_indexdef(i.indexrelid)||CASE WHEN i.indisvalid THEN '' ELSE ' INVALID' END FROM pg_index i WHERE i.indrelid IN('ch_chunks'::regclass,'ch_search_chunks'::regclass)""").sorted
  /** [[listing]] after a start of the release before this one on a new database: read at `aff4db316` with the
    * fixture's configuration (3 dimensions, PostgreSQL 18.7), and then as the unit of the stored vectors, which this
    * tree has beside this unit, leaves the two tables on a new database ([[storedVectors]]). */
  private val before: List[String] = storedVectors(List(
    "column ch_chunks.document #4 tsvector NOT NULL",
    "column ch_chunks.embedding #5 vector",
    "column ch_chunks.generation #2 uuid",
    "column ch_chunks.id #1 uuid NOT NULL",
    "column ch_chunks.ordinal #6 integer NOT NULL",
    "column ch_chunks.value #3 jsonb NOT NULL",
    "column ch_search_chunks.document #6 tsvector NOT NULL",
    "column ch_search_chunks.embedding #7 vector NOT NULL",
    "column ch_search_chunks.generation #2 uuid NOT NULL",
    "column ch_search_chunks.id #1 uuid NOT NULL",
    "column ch_search_chunks.ordinal #8 integer",
    "column ch_search_chunks.profile #5 text NOT NULL",
    "column ch_search_chunks.revision #4 integer NOT NULL",
    "column ch_search_chunks.session_id #3 uuid NOT NULL",
    "index CREATE INDEX ch_chunks_order ON public.ch_chunks USING btree (generation, ordinal)",
    "index CREATE INDEX ch_search_fts ON public.ch_search_chunks USING gin (document)",
    "index CREATE INDEX ch_search_hnsw_d3 ON public.ch_search_chunks USING hnsw (((l2_normalize(embedding))::halfvec(3)) halfvec_cosine_ops) WHERE (vector_dims(embedding) = 3)",
    "index CREATE INDEX ch_search_session ON public.ch_search_chunks USING btree (session_id)",
    "index CREATE UNIQUE INDEX ch_chunks_generation_identity ON public.ch_chunks USING btree (generation, id)",
    "index CREATE UNIQUE INDEX ch_chunks_pkey ON public.ch_chunks USING btree (id)",
    "index CREATE UNIQUE INDEX ch_search_chunks_pkey ON public.ch_search_chunks USING btree (id)"))
  /** What the unit of the stored vectors changes of the two tables on a new database, named by its two lines of a
    * listing and no other (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R5, SV.R21): its migration
    * drops NOT NULL from the search row's vector, and the first embedding space of a new database is of the stored
    * form `text`, for which a start builds no vector index over the search rows. Every database of this suite is a
    * new one that this tree started. */
  private def storedVectors(read: List[String]): List[String] = {
    val vector="column ch_search_chunks.embedding #7 vector"
    val index="index CREATE INDEX ch_search_hnsw_d3 ON public.ch_search_chunks USING hnsw (((l2_normalize(embedding))::halfvec(3)) halfvec_cosine_ops) WHERE (vector_dims(embedding) = 3)"
    assert(read.contains(s"$vector NOT NULL") && read.contains(index),read.mkString("\n"))
    read.filterNot(_==index).map(line => if(line==s"$vector NOT NULL") vector else line)
  }
  private val oldIndex="index CREATE INDEX ch_search_fts ON public.ch_search_chunks USING gin (document)"
  private val oldColumns=List("column ch_chunks.document #4 tsvector","column ch_search_chunks.document #6 tsvector")
  /** [[before]] with the unit's three differences and no other: the index is not there, the two columns are nullable. */
  private val after: List[String] = before.filterNot(_==oldIndex).map(line => if(oldColumns.contains(line.stripSuffix(" NOT NULL"))) line.stripSuffix(" NOT NULL") else line)

  /** The statement of `002.sql` (its line 12 at `aff4db316`) with which every start of the release before made the index. */
  private val earlierIndex="CREATE INDEX IF NOT EXISTS ch_search_fts ON ch_search_chunks USING gin(document)"
  /** The two statements with which the release before wrote a piece and its search row (PassageStorage.writePieces and
    * writeSearchRows at `aff4db316`). */
  private val earlierChunk="INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) VALUES(?,?,?::jsonb,to_tsvector('english',?),?::vector,?) ON CONFLICT DO NOTHING"
  private val earlierSearchRows="INSERT INTO ch_search_chunks(id,generation,session_id,revision,profile,document,embedding,ordinal) SELECT ch.id,ch.generation,g.session_id,g.revision,g.profile,ch.document,ch.embedding,ch.ordinal FROM ch_chunks ch JOIN ch_generations g ON g.id=ch.generation WHERE g.id=? AND ch.ordinal>=? AND ch.ordinal<? ON CONFLICT DO NOTHING"
  /** The command of the migration's header with which an operator builds the index again, beside the serving release,
    * before a release that makes it in its start is started. */
  private val operatorIndex="CREATE INDEX CONCURRENTLY ch_search_fts ON ch_search_chunks USING gin(document)"
  /** What this unit's migration did, taken back by statements: the two tables as the release before leaves them. */
  private def earlier(config: Config): Unit = admin(config,earlierIndex,"ALTER TABLE ch_chunks ALTER COLUMN document SET NOT NULL","ALTER TABLE ch_search_chunks ALTER COLUMN document SET NOT NULL",
    s"DELETE FROM ch_schema_migrations WHERE version=$version")

  /** A source with one revision and an unpublished generation for rows that the case writes by SQL; the generation. */
  private def generation(config: Config,db: Database): UUID = {
    val receipt=new PostgresArchive(db,config).ingest("a",request(messages(1,"opening kubectl"),None,0))
    val generation=UUID.randomUUID()
    db.transaction(c => Sql.exec(c,"INSERT INTO ch_generations(id,session_id,revision,profile,passage_format,passage_count,run_id) VALUES(?,?,?,?,'ContextAwareProblems',0,?)",generation,receipt.sessionId,receipt.revision,config.profile,UUID.randomUUID()))
    generation
  }
  private def chunkId(ordinal: Int): UUID = UUID.fromString(f"00000000-0000-4000-8000-$ordinal%012d")
  private def text(ordinal: Int): String = s"copper bridge number$ordinal"
  /** The pieces with the ordinals [from, until), written as the release before wrote them. */
  private def piecesAsBefore(c: Connection,generation: UUID,from: Int,until: Int): Unit = (from until until).foreach { ordinal =>
    val chunk=Chunk(chunkId(ordinal),UUID.randomUUID(),text(ordinal),"old summary",List("oldtag"),Nil,0.0)
    Sql.exec(c,earlierChunk,chunk.id,generation,Wire.encode(Chunk.codecJson,chunk).noSpaces,s"${chunk.text} ${chunk.summary} ${chunk.tags.mkString(" ")}",s"[1,0.${ordinal%97},0]",ordinal)
  }
  /** The pieces with the ordinals [from, until) and their search rows, written as the release before wrote them. */
  private def writtenAsBefore(config: Config,generation: UUID,from: Int,until: Int): Unit = connected(config) { c =>
    piecesAsBefore(c,generation,from,until)
    Sql.exec(c,earlierSearchRows,generation,from,until); ()
  }
  /** Every chunk and every search row as its place in the table, the transaction that wrote it and its `document`: a
    * row that is written again has another place or another transaction. */
  private def rows(config: Config): List[String] =
    texts(config,"SELECT concat_ws(' ','chunk',id,ctid,xmin,coalesce(document::text,'NULL')) FROM ch_chunks UNION ALL SELECT concat_ws(' ','search row',id,ctid,xmin,coalesce(document::text,'NULL')) FROM ch_search_chunks").sorted
  private def relation(config: Config): Option[String] = texts(config,"SELECT c.relkind::text FROM pg_class c WHERE c.relname='ch_search_fts'").headOption
  private def ledger(config: Config): List[String] = texts(config,"SELECT version::text FROM ch_schema_migrations WHERE version=?",version)

  /** The case's record of every index that a command makes or drops in the database: event triggers of the case
    * write `made <index>` and `dropped <index>` into a table of the case, in the transaction of the command. */
  private def recorded(config: Config): Unit = admin(config,
    "CREATE TABLE ch_test_indexes(position bigint GENERATED ALWAYS AS IDENTITY,what text NOT NULL)",
    "CREATE FUNCTION ch_test_index_made() RETURNS event_trigger LANGUAGE plpgsql AS $$ BEGIN INSERT INTO ch_test_indexes(what) SELECT 'made '||object_identity FROM pg_event_trigger_ddl_commands() WHERE object_type='index'; END $$",
    "CREATE FUNCTION ch_test_index_dropped() RETURNS event_trigger LANGUAGE plpgsql AS $$ BEGIN INSERT INTO ch_test_indexes(what) SELECT 'dropped '||object_identity FROM pg_event_trigger_dropped_objects() WHERE object_type='index'; END $$",
    "CREATE EVENT TRIGGER ch_test_index_made ON ddl_command_end WHEN TAG IN('CREATE INDEX') EXECUTE FUNCTION ch_test_index_made()",
    "CREATE EVENT TRIGGER ch_test_index_dropped ON sql_drop EXECUTE FUNCTION ch_test_index_dropped()")
  /** What the record holds about the old index since the last ask, in order. */
  private def oldIndexEvents(config: Config): List[String] = {
    val events=texts(config,"SELECT what FROM ch_test_indexes WHERE what LIKE '%.ch_search_fts' ORDER BY position")
    admin(config,"TRUNCATE ch_test_indexes"); events
  }

  // Holds what a start leaves (the schema of the two tables, the ledger's row), that no start makes the index, and
  // that a second start changes nothing, as far as a whole start shows it. It would miss: a difference outside
  // the two tables (the unit's files name nothing else); a start that takes a lock or raises a NOTICE without changing
  // the catalog (the next case reads the migration's text alone for that); the size and the time of a drop on a large
  // index.
  test("specified: after a start no relation ch_search_fts exists and both document columns are nullable, at their places and of their type, and the two tables differ in nothing else from a start of the release before: on a new database, on one as the release before leaves it, on one where an operator built the index again, and on one where that build was interrupted; no start makes the index; a second start changes nothing; no row is written again") {
    OwnedDatabase.created("old_search_columns") { config => service(config) { db =>
      // The differences are the unit's three, named by their lines of the listing.
      assert(before.contains(oldIndex) && oldColumns.forall(column => before.contains(s"$column NOT NULL")),before.mkString("\n"))
      assertEquals((before.size-after.size,after.filterNot(before.contains)),(1,oldColumns))
      recorded(config)
      db.initialize()
      assertEquals(listing(config),after,"a new database")
      assertEquals((relation(config),ledger(config),oldIndexEvents(config)),(None,List(version.toString),Nil),"a new database: the index is never made")
      // A database as the release before leaves it: the index, both columns NOT NULL, no ledger row of the unit, and
      // pieces with their search rows as that release wrote them.
      earlier(config)
      assertEquals(listing(config),before,"the statements of this case leave the two tables as a start of the release before does")
      writtenAsBefore(config,generation(config,db),0,40)
      val written=rows(config)
      assertEquals((written.size,written.count(_.endsWith(" NULL")),ledger(config),oldIndexEvents(config)),(80,0,Nil,List("made public.ch_search_fts")))
      db.initialize()
      assertEquals(listing(config),after,"a database of the release before")
      assertEquals((relation(config),ledger(config),oldIndexEvents(config)),(None,List(version.toString),List("dropped public.ch_search_fts")))
      assertEquals(rows(config),written,"the start writes no row again: every value stays")
      // A second start.
      db.initialize()
      assertEquals(listing(config),after,"a second start")
      assertEquals((relation(config),ledger(config),oldIndexEvents(config),rows(config)),(None,List(version.toString),Nil,written))
      // An operator built the index again (the migration's header: before a release that makes it in its start).
      admin(config,operatorIndex)
      assertEquals(listing(config),(oldIndex::after).sorted)
      assertEquals(oldIndexEvents(config),List("made public.ch_search_fts"))
      db.initialize()
      assertEquals(listing(config),after,"a database on which an operator built the index again")
      assertEquals((relation(config),oldIndexEvents(config),rows(config)),(None,List("dropped public.ch_search_fts"),written))
      // The operator's build was interrupted: an invalid index of the name is left.
      admin(config,operatorIndex,"UPDATE pg_index SET indisvalid=false,indisready=false WHERE indexrelid='ch_search_fts'::regclass")
      assertEquals(listing(config),(s"$oldIndex INVALID"::after).sorted)
      db.initialize()
      assertEquals(listing(config),after,"a database with an invalid index of the name")
      assertEquals((relation(config),oldIndexEvents(config),rows(config)),(None,List("made public.ch_search_fts","dropped public.ch_search_fts"),written))
    }}
  }

  // Holds that a later start is quiet, for the migration's text. It would miss a lock or a NOTICE of another
  // statement of a start: every start holds both tables exclusively from its earlier files on (001.sql, 028), so only
  // the text alone can show what it asks for; and PostgreSQL's log, where a NOTICE of a start would be written, is
  // not read.
  test("specified: the migration's text, executed alone on a database that a start of this release left, beside a connection that keeps both tables in an open read, ends without a wait under a lock timeout of 250 ms, raises no NOTICE and holds no lock but the ledger's; the same statements without their guards wait or raise one") { started { (config,_) =>
    val text=resource(migration)
    /** The messages of the warnings and notices that executing `sql` raised. */
    def noticed(c: Connection,sql: String): List[String] = Using.resource(c.createStatement()) { statement =>
      statement.execute(sql)
      Iterator.iterate(statement.getWarnings)(_.getNextWarning).takeWhile(_!=null).map(_.getMessage).toList
    }
    connected(config) { reader =>
      reader.setAutoCommit(false)
      assertEquals(Sql.one(reader,"SELECT (SELECT count(*) FROM ch_chunks)+(SELECT count(*) FROM ch_search_chunks)")(_.getInt(1)),Some(0))
      connected(config) { start =>
        exec(start,"SET lock_timeout='250ms'")
        assertEquals(noticed(start,text),Nil)
        // The arrangement does stop a statement that asks for a table's lock, and does read a NOTICE of a statement
        // that is not the last of its text.
        List("ch_chunks","ch_search_chunks").foreach { table =>
          val unguarded=intercept[SQLException](exec(start,s"ALTER TABLE $table ALTER COLUMN document DROP NOT NULL"))
          assertEquals(unguarded.getSQLState,"55P03",table)
        }
        assertEquals(noticed(start,"DROP INDEX IF EXISTS ch_search_fts; SELECT 1"),List("""index "ch_search_fts" does not exist, skipping"""))
        // The locks that the text's transaction holds on relations of the archive.
        start.setAutoCommit(false)
        exec(start,text)
        val held=Sql.rows(start,"""SELECT c.relname||' '||l.mode FROM pg_locks l JOIN pg_class c ON c.oid=l.relation
          WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND l.database=(SELECT oid FROM pg_database WHERE datname=current_database()) AND c.relnamespace=current_schema()::regnamespace""")(_.getString(1)).sorted
        // The listing does read this transaction's locks: the ledger's, for the migration's last statement.
        assert(held.contains("ch_schema_migrations RowExclusiveLock"),held.toString)
        assertEquals(held.filterNot(_.startsWith("ch_schema_migrations")),Nil)
        start.rollback()
      }
      reader.rollback()
    }
  }}

  // Holds that the file which made the index makes none, and the lock that the gate of the vector index argues from
  // (PostgresLifecycle.requireSearchIndex): without the statement of the old index the file still takes the table's
  // SHARE lock, by its statement for ch_search_session. It would miss a file other than 002.sql that makes the index
  // (the first case records every index a whole start makes).
  test("specified: the text of 002.sql, executed in a transaction on a database that a start of this release left, makes no index ch_search_fts and holds ch_search_chunks in SHARE mode") { started { (config,_) =>
    connected(config) { c =>
      c.setAutoCommit(false)
      exec(c,resource("002.sql"))
      val modes=Sql.rows(c,"SELECT l.mode FROM pg_locks l WHERE l.pid=pg_backend_pid() AND l.locktype='relation' AND l.database=(SELECT oid FROM pg_database WHERE datname=current_database()) AND l.relation='ch_search_chunks'::regclass")(_.getString(1))
      assert(modes.contains("ShareLock"),modes.toString)
      assertEquals(Sql.one(c,"SELECT to_regclass('ch_search_fts') IS NULL")(_.getBoolean(1)),Some(true))
      c.rollback()
    }
  }}

  // Holds "no value is written" for the one search row that a publication of this release alone cannot show
  // (SearchWordsStorageTest has those): the row of a piece that has a document. A statement that copied the piece's
  // value would write NULL in every publication of this release and a value here. It would miss a writer other than
  // PassageStorage's two.
  test("specified: a publication that the release before staged and this release resumes at its search rows: the pieces have their documents, the search rows that this release writes have none, and each has its word list") { started { (config,db) =>
    val generationId=generation(config,db)
    connected(config)(piecesAsBefore(_,generationId,0,5))
    db.transaction(PassageStorage.writeSearchRows(_,generationId,0,5))
    assertEquals(texts(config,"SELECT concat_ws(' ',count(*),count(ch.document),count(s.id),count(s.document),count(w.words)) FROM ch_chunks ch LEFT JOIN ch_search_chunks s ON s.id=ch.id LEFT JOIN ch_search_words w ON w.id=s.id AND w.words=ch_passage_words(ch.value)"),
      List("5 5 5 0 5"))
  }}

  // Holds the way back as far as statements can: the release before is not run here. It would miss everything else
  // that release's start and its code do on a database after this unit, and the time its start takes to build the
  // index on a large archive when the operator has not built it (the reason for the operator's command).
  test("specified: the way back: on a database after this unit the operator's command builds the index beside rows without a document, the two INSERT statements of the release before write pieces and search rows with their documents, its statement for the index finds the operator's and builds nothing, its statement for the search rows copies a piece without a document; a later start of this release drops the index again and leaves every value") { started { (config,db) =>
    assertEquals((relation(config),ledger(config)),(None,List(version.toString)),"a database after this unit")
    recorded(config)
    // Pieces as this release writes them (SearchWordsStorageTest: a publication writes NULL), with their search rows.
    val generationId=generation(config,db)
    connected(config) { c =>
      (0 until 3).foreach(ordinal => Sql.exec(c,"INSERT INTO ch_chunks(id,generation,value,document,embedding,ordinal) VALUES(?,?,?::jsonb,NULL,'[1,0,0]'::vector,?)",
        chunkId(ordinal),generationId,Wire.encode(Chunk.codecJson,Chunk(chunkId(ordinal),UUID.randomUUID(),text(ordinal),"new summary",List("newtag"),Nil,0.0)).noSpaces,ordinal))
      // The release before resumes the publication at its search rows: its statement copies what the piece has.
      Sql.exec(c,earlierSearchRows,generationId,0,3)
    }
    // The operator, beside the serving release.
    admin(config,operatorIndex)
    assertEquals(texts(config,"SELECT concat_ws(' ',i.indisvalid,i.indisready,pg_get_indexdef(i.indexrelid)) FROM pg_index i WHERE i.indexrelid='ch_search_fts'::regclass"),List(s"t t ${oldIndex.stripPrefix("index ")}"))
    assertEquals(oldIndexEvents(config),List("made public.ch_search_fts"))
    // The release before: its start's statement finds the index; its publications write documents.
    admin(config,earlierIndex)
    assertEquals(oldIndexEvents(config),Nil,"the statement of the release before builds nothing")
    writtenAsBefore(config,generationId,3,8)
    def documents(table: String): List[String] = texts(config,s"SELECT coalesce(t.document::text,'NULL') FROM $table t JOIN ch_chunks ch ON ch.id=t.id ORDER BY ch.ordinal")
    val expected=List.fill(3)("NULL")++(3 until 8).map(ordinal => s"'bridg':2 'copper':1 'number$ordinal':3 'old':4 'oldtag':6 'summari':5")
    assertEquals((documents("ch_chunks"),documents("ch_search_chunks")),(expected,expected))
    // The index serves the predicate of the releases that read it: a row with a document is found, one without never.
    connected(config) { c =>
      c.setAutoCommit(false)
      exec(c,"SET LOCAL enable_seqscan=off")
      val found="SELECT ch.ordinal::text FROM ch_search_chunks ch WHERE ch.document @@ websearch_to_tsquery('english','copper bridge') ORDER BY 1"
      assert(Sql.rows(c,s"EXPLAIN $found")(_.getString(1)).mkString("\n").contains("ch_search_fts"))
      assertEquals(Sql.rows(c,found)(_.getString(1)),(3 until 8).map(_.toString).toList)
      c.rollback()
    }
    // Every search row has its word list, whichever statement wrote it.
    assertEquals(texts(config,"SELECT count(*)::text FROM ch_search_chunks s JOIN ch_chunks ch ON ch.id=s.id JOIN ch_search_words w ON w.id=s.id WHERE w.words=ch_passage_words(ch.value)"),List("8"))
    val written=rows(config)
    // A later start of this release.
    db.initialize()
    assertEquals((relation(config),oldIndexEvents(config),listing(config)),(None,List("dropped public.ch_search_fts"),after))
    assertEquals(rows(config),written)
  }}
}
