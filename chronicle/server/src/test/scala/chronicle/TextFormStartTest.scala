package chronicle

import java.sql.{Connection,SQLException}
import scala.util.Using

/** Migration 044 and the start by the form of the configured space
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1, SV.R21 as its section 17 amends it, and the
  * negative cases N9 to N11): what the migration makes and what it locks; the gate of the index over the search rows
  * by form; the five objects of a space of the form `text`, made where the catalog has none, found where it has all,
  * and every other state refused. Each case on a database of its own, which nothing but the case starts: the catalog
  * that a case takes back to the release before the migration, or takes an object out of, is no other suite's. A
  * space of the form `text` is one that a start of the case registers (SV.R1): none is planted, since a start
  * refuses a space that had its row before it and has not its objects (the specification's amendment A15). */
final class TextFormStartTest extends munit.FunSuite {
  private val migration: String = Using.resource(getClass.getResourceAsStream("/044_text_vectors.sql"))(stream => Using.resource(scala.io.Source.fromInputStream(stream))(_.mkString))
  private val lockTimeout = "55P03"
  private def execute(c: Connection,sql: String): Unit = Using.resource(c.createStatement())(statement => { statement.execute(sql); () })
  /** A database of the case's own, started once with the fixtures' configuration. */
  private def started(run: (Config,Database) => Unit): Unit = OwnedDatabase.created("text_form")(config => OwnedDatabase.service(config) { db => db.initialize(); run(config,db) })
  /** The catalog as the release before migration 044 leaves it, on a database that a start has migrated: what the
    * migration makes is taken back, with its row of the ledger. A space that is registered there has no form. That
    * release has the migration of the old search columns, and its ledger row 43 stays: it says nothing of this
    * migration (the specification's section 17, A20). */
  private def before044(c: Connection): Unit = {
    // The tables of the spaces that a start of this build registered in the form text go first, with their triggers
    // of the migration's function: the release before has none of them.
    TextVectorInvariant.registered(c).foreach(text => List(text.pieces,text.vectors).foreach(table => execute(c,s"DROP TABLE IF EXISTS $table")))
    migrationTakenBack.foreach(execute(c,_))
  }
  /** The index over the search rows of the dimensions of `config`'s space, as a start of the release before the unit
    * builds it for the space that it registers (U7.R7): what [[before044]] does not give back to a database whose
    * space this build's first start registered in the form text, which asks for none. */
  private def indexedAsBefore(config: Config): Unit = operator(config,StoredVector.Piece.indexBuild(config.embedding.dimensions))
  private val migrationTakenBack=List(
    "DROP TRIGGER IF EXISTS ch_immutable_source_owner ON ch_sources","DROP FUNCTION IF EXISTS ch_immutable_source_owner()",
    "DROP FUNCTION IF EXISTS ch_queue_text_erasure()","DROP TABLE IF EXISTS ch_text_erasures",
    "ALTER TABLE ch_search_chunks ALTER COLUMN embedding SET NOT NULL","ALTER TABLE ch_embedding_spaces DROP COLUMN IF EXISTS vector_form",
    "DELETE FROM ch_schema_migrations WHERE version=44")
  /** What migration 044 makes, as the catalog has it: the definitions, each line absent where its object is; and the
    * identities of the objects (the column's number, the queue's relation, the functions, the trigger), by which a
    * second application is seen to have made none of them again. */
  private def made(c: Connection): (List[String],List[String]) = {
    def lines(sql: String): List[String] = Sql.rows(c,sql)(_.getString(1))
    val definitions=
      lines("SELECT 'form '||format_type(a.atttypid,a.atttypmod)||' notnull='||a.attnotnull||' default='||pg_get_expr(d.adbin,d.adrelid) FROM pg_attribute a JOIN pg_attrdef d ON d.adrelid=a.attrelid AND d.adnum=a.attnum WHERE a.attrelid='ch_embedding_spaces'::regclass AND a.attname='vector_form' AND NOT a.attisdropped")++
      lines("SELECT 'form '||pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid='ch_embedding_spaces'::regclass AND contype='c' ORDER BY 1")++
      lines("SELECT 'search row vector notnull='||attnotnull FROM pg_attribute WHERE attrelid='ch_search_chunks'::regclass AND attname='embedding'")++
      lines("SELECT 'queue '||a.attname||' '||format_type(a.atttypid,a.atttypmod)||' notnull='||a.attnotnull||' identity='||a.attidentity::text FROM pg_attribute a WHERE a.attrelid=to_regclass('ch_text_erasures') AND a.attnum>0 AND NOT a.attisdropped ORDER BY a.attnum")++
      lines("SELECT 'queue '||pg_get_constraintdef(oid) FROM pg_constraint WHERE conrelid=to_regclass('ch_text_erasures') AND contype<>'n' ORDER BY 1")++
      lines("SELECT 'function '||proname FROM pg_proc WHERE proname IN('ch_queue_text_erasure','ch_immutable_source_owner') ORDER BY 1")++
      lines("SELECT 'trigger '||pg_get_triggerdef(oid) FROM pg_trigger WHERE tgrelid='ch_sources'::regclass AND tgname='ch_immutable_source_owner'")++
      lines("SELECT 'ledger '||version FROM ch_schema_migrations WHERE version=44")
    val identities=
      lines("SELECT 'form column '||attnum FROM pg_attribute WHERE attrelid='ch_embedding_spaces'::regclass AND attname='vector_form' AND NOT attisdropped")++
      lines("SELECT 'queue '||to_regclass('ch_text_erasures')::oid WHERE to_regclass('ch_text_erasures') IS NOT NULL")++
      lines("SELECT 'function '||proname||' '||oid FROM pg_proc WHERE proname IN('ch_queue_text_erasure','ch_immutable_source_owner') ORDER BY 1")++
      lines("SELECT 'trigger '||oid FROM pg_trigger WHERE tgrelid='ch_sources'::regclass AND tgname='ch_immutable_source_owner'")
    (definitions,identities)
  }
  /** [[made]] of a database that a start with the migration has migrated. */
  private val migrated=List(
    "form text notnull=true default='piece'::text",
    "form CHECK ((vector_form = ANY (ARRAY['piece'::text, 'text'::text])))",
    "search row vector notnull=false",
    "queue id bigint notnull=true identity=a","queue space text notnull=true identity=","queue owner text notnull=true identity=","queue text_key bytea notnull=true identity=",
    "queue PRIMARY KEY (space, owner, id)",
    "function ch_immutable_source_owner","function ch_queue_text_erasure",
    "trigger CREATE TRIGGER ch_immutable_source_owner BEFORE UPDATE OF owner ON public.ch_sources FOR EACH ROW EXECUTE FUNCTION ch_immutable_source_owner()",
    "ledger 44")
  /** [[made]] of a database of the release before the migration. */
  private val before=(List("search row vector notnull=true"),List.empty[String])
  /** The registered spaces with their forms. */
  private def forms(db: Database): List[(String,String)] = db.transaction(c => Sql.rows(c,"SELECT id,vector_form FROM ch_embedding_spaces ORDER BY id")(r => (r.getString(1),r.getString(2))))
  private def space(config: Config): EmbeddingSpaceDescriptor = EmbeddingSpaceDescriptor.from(config.embedding)
  /** The start of a process of `config` on a pool of its own on the case's database; it builds the vector index of
    * the search rows itself over at most `bound` bytes, and every other bound is the production one. */
  private def start(config: Config,bound: Long): Unit = Using.resource(new Database(config,IndexProfileCatalog.current(config))) { db =>
    new PostgresLifecycle(db,config,EmbeddingResolution.declared(config,db.transaction(EmbeddingLedger.saved)),_ => (),Database.startupCandidateIndexBytes,Database.startupWordRows,Database.startupWordHeads,Database.startupEmbeddingPartIndexBytes,bound)
      .start(ArchiveDeclaration.of(config,IndexProfileCatalog.current(config)),_ => ())
  }
  /** The five objects of a space of the form `text` as the catalog has them: each with its relation or trigger id, an
    * index also with whether it is valid; none where the catalog has none of the name. */
  private def objects(db: Database,text: StoredVector.Text): List[String] = db.transaction { c =>
    Sql.rows(c,"SELECT r.relname||' '||r.oid||coalesce(' valid='||i.indisvalid,'') FROM pg_class r LEFT JOIN pg_index i ON i.indexrelid=r.oid WHERE r.relname=ANY(?::text[]) ORDER BY 1",
      List(text.vectors,text.index,text.pieces,text.piecesIndex).mkString("{",",","}"))(_.getString(1))++
      Sql.rows(c,"SELECT t.tgname||' '||t.oid FROM pg_trigger t WHERE t.tgname=?",text.trigger)(_.getString(1))
  }
  private def text(config: Config): StoredVector.Text = StoredVector.Text(space(config).id,config.embedding.dimensions)
  /** The operator's psql session: autocommit, as CREATE INDEX CONCURRENTLY requires. */
  private def operator(config: Config,statements: String*): Unit = OwnedDatabase.connected(config)(c => statements.foreach(execute(c,_)))
  /** The statements that a refusal's text tells the operator to run, in its order. */
  private def remedy(detail: String): List[String] = detail.drop(detail.indexOf("SET statement_timeout=0;")).split(';').toList.map(_.trim).filter(_.nonEmpty)
  private val psql="in psql as the table's owner (the serving release may keep running): SET statement_timeout=0; SET lock_timeout=0;"
  /** What a refusal prints of freeing a name that an index of another relation has. */
  private def rename(index: String): String = s"free the name by renaming that index to a new name of the operator's choice, in psql as that relation's owner: ALTER INDEX $index RENAME TO <new name>;"
  /** The statements that a refusal's text prints for the operator after "before starting this release,", in its
    * order, each without the words that lead to it; where the text leaves a name to the operator, `chosen`. */
  private def printed(detail: String,chosen: String): List[String] = {
    val lead="before starting this release,"
    assert(detail.contains(lead),detail)
    detail.drop(detail.indexOf(lead)+lead.length).split(';').toList.map(part => part.drop(part.lastIndexOf(": ")+1).trim.replace("<new name>",chosen)).filter(_.nonEmpty)
  }
  /** A started database of the case's own with a second configuration, of another embedding space, and the start
    * under it made, which registered that space in the form `text`: the space's five objects are there. */
  private def textSpace(run: (Config,Database,Config,StoredVector.Text) => Unit): Unit = started { (config,db) =>
    val next=config.copy(embedding=config.embedding.copy(revision="text-form-start"))
    start(next,Database.startupSearchIndexBytes)
    assertEquals(objects(db,text(next)).size,5,objects(db,text(next)).toString)
    run(config,db,next,text(next))
  }
  private def refused(code: String)(body: => Unit): String = { val error=intercept[DomainError](body); assertEquals(error.code,code,error.detail); error.detail }
  /** The one line that the server prints of a start that `failure` ended (Main.failureLine, the stage `migrate`): the
    * detail of a refusal is in it only where its code is `migration-required` or `config`. */
  private def line(failure: Throwable): String = Main.failureLine(ponygirls.runtime.StartFailure.StageFailure("migrate",None,failure))
  /** The line of a start that is refused because the space `text` has not all of its two tables and its trigger (the
    * specification's amendment A15), with what the line says of each of the three: `exists` or `is missing`. */
  private def lost(text: StoredVector.Text,vectors: String,pieces: String,trigger: String): String =
    s"""chronicle failure stage=migrate code=migration-required error=DomainError message="the embedding space ${text.space} of the form text has not all of its two tables and its trigger: the vector table ${text.vectors} $vectors, the reference table ${text.pieces} $pieces, its trigger ${text.trigger} $trigger; a start makes them together, with their indexes, when it registers a space, and gives none of them back; before starting this release, restore the database from a backup that has them""""
  /** One published session of owner a on the case's database: a chunk and its search row. */
  private def published(config: Config,db: Database): Unit = {
    val store=new PostgresStore(config,IndexProfileCatalog.current(config),db)
    try {
      store.archive.ingest("a",Fixtures.snapshot())
      assert(ArchiveStateFixtures.switched(store,ArchiveStateFixtures.claim(store,"a")))
      assert(store.searchRows.entries>0)
    } finally store.close()
  }

  test("SV.R21: a start makes what migration 044 makes, on a new database and on one that the release before it left; a second start makes none of it again; the space that the release before registered is of the form piece") { started { (config,db) =>
    assertEquals(db.transaction(made)._1,migrated,"a new database")
    db.transaction(before044)
    assertEquals(db.transaction(made),before)
    // Of the three migrations that this tree's ledger records from 43 on, the release before has the first alone;
    // the row of the third, migration 045, stays here: this case takes back migration 044 and no other.
    assertEquals(db.transaction(c => Sql.rows(c,"SELECT version FROM ch_schema_migrations WHERE version>=43 ORDER BY version")(_.getInt(1))),List(43,45))
    db.initialize()
    val first=db.transaction(made)
    assertEquals(first._1,migrated,"a database of the release before")
    assertEquals(first._2.size,5,first._2.toString)
    db.initialize()
    assertEquals(db.transaction(made),first,"a second start")
    assertEquals(forms(db),List((space(config).id,"piece")))
  }}

  test("N9: the migration writes no row of ch_chunks or of ch_search_chunks, gives neither table an index and rewrites neither: its text alone, applied for the first time and again where the catalog has nothing of it, on the tables that it names as the release before has the columns that it reads") {
    // A database that no start has migrated: an index that any statement of the migration gives, behind a guard of
    // the catalog or not, is one that the catalog did not have.
    OwnedDatabase.created("text_form") { config => OwnedDatabase.connected(config) { c =>
      execute(c,"""CREATE TABLE ch_schema_migrations(version integer PRIMARY KEY);
        CREATE TABLE ch_embedding_spaces(id text PRIMARY KEY,descriptor jsonb NOT NULL);
        CREATE TABLE ch_sources(id uuid PRIMARY KEY,owner text NOT NULL);
        CREATE TABLE ch_chunks(id uuid PRIMARY KEY,generation uuid NOT NULL,value jsonb NOT NULL,embedding vector,ordinal integer NOT NULL);
        CREATE INDEX ch_chunks_generation ON ch_chunks(generation,ordinal);
        CREATE TABLE ch_search_chunks(id uuid PRIMARY KEY REFERENCES ch_chunks(id) ON DELETE CASCADE,generation uuid NOT NULL,embedding vector NOT NULL);
        INSERT INTO ch_chunks SELECT gen_random_uuid(),gen_random_uuid(),'{}','[1,0,0]',n FROM generate_series(1,40) n;
        INSERT INTO ch_search_chunks SELECT id,generation,embedding FROM ch_chunks""")
      def rows(table: String): List[String] = Sql.rows(c,s"SELECT id::text||' '||xmin::text||' '||ctid::text FROM $table ORDER BY id")(_.getString(1))
      def relations(): List[String] = Sql.rows(c,"""SELECT r.relname||' '||pg_relation_filenode(r.oid)||' '||(SELECT string_agg(i.indexrelid::text||' '||pg_get_indexdef(i.indexrelid),'; ' ORDER BY i.indexrelid) FROM pg_index i WHERE i.indrelid=r.oid)
        FROM pg_class r WHERE r.oid IN('ch_chunks'::regclass,'ch_search_chunks'::regclass) ORDER BY 1""")(_.getString(1))
      val left=(rows("ch_chunks"),rows("ch_search_chunks"),relations())
      assert(left._1.size==40 && left._2.size==40 && left._3.size==2,left.toString)
      List("a first application","a second").foreach { application =>
        execute(c,migration)
        assertEquals(Sql.one(c,"SELECT a.attnotnull FROM pg_attribute a WHERE a.attrelid='ch_search_chunks'::regclass AND a.attname='embedding'")(_.getBoolean(1)),Some(false),application)
        assertEquals((rows("ch_chunks"),rows("ch_search_chunks"),relations()),left,application)
      }
    }}
  }

  test("N11: a repeated application of the migration's text asks for no lock of ch_search_chunks, ch_embedding_spaces or ch_sources: beside open reads of the three, and beside a transaction that holds the three exclusively, it ends under a lock timeout of 250 ms; a statement that asks for one of them does not") { started { (config,db) =>
    val asking=List("ALTER TABLE ch_search_chunks ALTER COLUMN embedding DROP NOT NULL","ALTER TABLE ch_embedding_spaces ALTER COLUMN vector_form SET DEFAULT 'piece'",
      "CREATE OR REPLACE TRIGGER ch_immutable_source_owner BEFORE UPDATE OF owner ON ch_sources FOR EACH ROW EXECUTE FUNCTION ch_immutable_source_owner()")
    def beside(held: Connection => Unit,stopped: List[String]): Unit = OwnedDatabase.connected(config) { other =>
      other.setAutoCommit(false)
      held(other)
      OwnedDatabase.connected(config) { start =>
        execute(start,"SET lock_timeout='250ms'")
        execute(start,migration)
        // The arrangement does stop a statement that asks for a lock that the other transaction's excludes.
        stopped.foreach(statement => assertEquals(intercept[SQLException](execute(start,statement)).getSQLState,lockTimeout,statement))
      }
      other.rollback()
    }
    val state=db.transaction(made)
    // An open read excludes the two ALTERs; the trigger's lock admits readers.
    beside(reader => List("ch_search_chunks","ch_embedding_spaces","ch_sources").foreach(table => assertEquals(Sql.one(reader,s"SELECT count(*)>=0 FROM $table")(_.getBoolean(1)),Some(true))),asking.take(2))
    // With them ch_chunks, of which the migration asks nothing either.
    beside(holder => execute(holder,"LOCK TABLE ch_search_chunks,ch_embedding_spaces,ch_sources,ch_chunks IN ACCESS EXCLUSIVE MODE"),asking)
    assertEquals(db.transaction(made),state)
  }}

  test("SV.R21: a first application of the migration beside an open read of ch_search_chunks waits for it, and at its lock timeout leaves the catalog as it was; once the read has ended it goes through") { started { (config,db) =>
    db.transaction(before044)
    assertEquals(db.transaction(made),before)
    OwnedDatabase.connected(config) { reader =>
      reader.setAutoCommit(false)
      assertEquals(Sql.one(reader,"SELECT count(*) FROM ch_search_chunks")(_.getInt(1)),Some(0))
      OwnedDatabase.connected(config) { start =>
        start.setAutoCommit(false)
        execute(start,"SET LOCAL lock_timeout='250ms'")
        val asked=System.nanoTime()
        assertEquals(intercept[SQLException](execute(start,migration)).getSQLState,lockTimeout)
        val waited=(System.nanoTime()-asked)/1000000
        assert(waited>=250,s"the application ended after $waited ms, before its lock timeout")
        start.rollback()
      }
      assertEquals(db.transaction(made),before,"nothing of the migration is left")
      reader.rollback()
    }
    OwnedDatabase.connected(config)(execute(_,migration))
    assertEquals(db.transaction(made)._1,migrated)
  }}

  test("SV.R21 as amended (A9): a start that applies the migration for the first time and fails after the migration's statements, at its commit, leaves the catalog as the release before the migration had it: no column of forms, the search rows' vector NOT NULL, no trigger on ch_sources, no queue and neither function; the start made again applies the migration") { started { (config,db) =>
    val next=config.copy(embedding=config.embedding.copy(revision="text-form-start"))
    db.transaction(before044)
    assertEquals(db.transaction(made),before)
    // The commit of the transaction that records a retargeting fails: a deferred constraint trigger of the fixture.
    db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION text_form_test_fail_commit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'planted failure at the commit of a start'; END $$")
      Sql.exec(c,"CREATE CONSTRAINT TRIGGER fail_commit AFTER INSERT ON ch_embedding_space_changes DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION text_form_test_fail_commit()")
    }
    val failure=try intercept[StorageFailure](start(next,Database.startupSearchIndexBytes)) finally db.transaction { c =>
      Sql.exec(c,"DROP TRIGGER fail_commit ON ch_embedding_space_changes"); Sql.exec(c,"DROP FUNCTION text_form_test_fail_commit()")
    }
    assertEquals(failure.state,Some("P0001"),"the trigger ended the start at its commit")
    assertEquals(db.transaction(made),before,"nothing of the migration is left")
    start(next,Database.startupSearchIndexBytes)
    assertEquals(db.transaction(made)._1,migrated)
  }}

  test("SV.R21: a start under a space of the form text asks for no vector index over the search rows: over search rows above the bound it is not refused, and it builds none; a start under a space of the form piece, which a release before the unit registered, is refused there, as U7.R7 says") { started { (config,db) =>
    published(config,db)
    val width=7; val index=StoredVector.Piece.index(width)
    val next=config.copy(embedding=config.embedding.copy(revision="text-form-start",dimensions=width))
    def indexed(): Option[Boolean] = db.transaction(c => Sql.one(c,"SELECT indisvalid FROM pg_index WHERE indexrelid=to_regclass(?)",index)(_.getBoolean(1)))
    // The space's row as the release before the unit registered a space: by its statement, which names no form.
    db.transaction(c => Sql.exec(c,"INSERT INTO ch_embedding_spaces(id,descriptor) VALUES(?,?::jsonb) ON CONFLICT DO NOTHING",space(next).id,space(next).json.noSpaces))
    val registered=forms(db)
    assertEquals(registered.toMap.get(space(next).id),Some("piece"))
    val refused=intercept[DomainError](start(next,0L))
    assertEquals(refused.code,"migration-required")
    assert(refused.detail.contains(s"a start builds index $index on") && refused.detail.endsWith(s"${StoredVector.Piece.indexBuild(width)};"),refused.detail)
    assertEquals((forms(db),indexed()),(registered,None))
    // Without that row the start registers the space itself, in the form text.
    db.transaction(c => Sql.exec(c,"DELETE FROM ch_embedding_spaces WHERE id=?",space(next).id))
    start(next,0L)
    assertEquals((forms(db).toMap.get(space(next).id),indexed()),(Some("text"),None))
    assertEquals(objects(db,text(next)).size,5,"the space's two tables, their indexes and its trigger")
  }}

  test("N10: a start under an unchanged identity on a database of the release before the migration registers no space of the form text and makes no table for the space: it keeps the form piece and its index over the search rows") { started { (config,db) =>
    def relations(): List[String] = db.transaction(c => Sql.rows(c,"SELECT relname FROM pg_class WHERE relname ~ '^ch_text_(vectors|pieces)_' ORDER BY 1")(_.getString(1)))
    def indexed(): Option[Boolean] = db.transaction(c => Sql.one(c,"SELECT indisvalid FROM pg_index WHERE indexrelid=to_regclass(?)",StoredVector.Piece.index(config.embedding.dimensions))(_.getBoolean(1)))
    db.transaction(before044); indexedAsBefore(config)
    val index=indexed()
    assertEquals(index,Some(true))
    db.initialize()
    assertEquals((forms(db),relations(),indexed()),(List((space(config).id,"piece")),Nil,index))
    db.initialize()
    assertEquals((forms(db),relations(),indexed()),(List((space(config).id,"piece")),Nil,index))
  }}

  /** The tables of the name of a table of a space of the form text, and whether the index over the search rows of
    * `config`'s dimensions is there and valid. */
  private def textRelations(db: Database): List[String] = db.transaction(c => Sql.rows(c,"SELECT relname FROM pg_class WHERE relname ~ '^ch_text_(vectors|pieces)_' AND relkind='r' ORDER BY 1")(_.getString(1)))
  private def pieceIndexed(config: Config,db: Database): Option[Boolean] = db.transaction(c => Sql.one(c,"SELECT indisvalid FROM pg_index WHERE indexrelid=to_regclass(?)",StoredVector.Piece.index(config.embedding.dimensions))(_.getBoolean(1)))
  private def another(config: Config): Config = config.copy(embedding=config.embedding.copy(revision="text-form-start"))

  test("SV.R1: a start under a space without a row registers it in the form text, on a new database and beside a space that the release before registered: it makes the space's five objects, and no index over the search rows for it") {
    // A new database: its first space.
    started { (config,db) =>
      assertEquals((forms(db),objects(db,text(config)).size,pieceIndexed(config,db)),(List((space(config).id,"text")),5,None))
    }
    // A database that the release before left, with its space of the form piece: a space of other dimensions.
    started { (config,db) =>
      db.transaction(before044); indexedAsBefore(config)
      val next=config.copy(embedding=config.embedding.copy(revision="text-form-start",dimensions=7))
      start(next,0L)
      assertEquals((forms(db),objects(db,text(next)).size,pieceIndexed(next,db),textRelations(db).size),(List((space(config).id,"piece"),(space(next).id,"text")).sorted,5,None,2))
    }
  }

  test("SV.R1, SV.R22: no start changes a form, and a return finds a space as its row has it: from a space of the form text to another and back, and from a space that the release before registered, of the form piece, to a new one and back") {
    // Text to text, and back: each space's five objects are made once and found afterwards.
    started { (config,db) =>
      val second=another(config)
      val first=objects(db,text(config))
      assertEquals((forms(db),first.size),(List((space(config).id,"text")),5))
      start(second,Database.startupSearchIndexBytes)
      val both=List((space(config).id,"text"),(space(second).id,"text")).sorted
      val made=objects(db,text(second))
      assertEquals((forms(db),objects(db,text(config)),made.size),(both,first,5))
      start(config,Database.startupSearchIndexBytes)
      assertEquals((forms(db),objects(db,text(config)),objects(db,text(second))),(both,first,made))
    }
    // Piece to text, and back: the space of the release before stays as that release wrote it, with its index over
    // the search rows and no table; the new space's tables stay when it is left.
    started { (config,db) =>
      db.transaction(before044); indexedAsBefore(config)
      db.initialize()
      val second=another(config)
      assertEquals((forms(db),textRelations(db),pieceIndexed(config,db)),(List((space(config).id,"piece")),Nil,Some(true)))
      start(second,Database.startupSearchIndexBytes)
      val both=List((space(config).id,"piece"),(space(second).id,"text")).sorted
      val made=objects(db,text(second))
      assertEquals((forms(db),made.size,textRelations(db).size),(both,5,2))
      start(config,Database.startupSearchIndexBytes)
      assertEquals((forms(db),objects(db,text(second)),textRelations(db).size,pieceIndexed(config,db)),(both,made,2,Some(true)))
    }
  }

  test("the one-way step (the build plan's section 3; SV.R23): a start that registers a space and fails at its commit leaves no row of the space and none of its five objects; the start made again registers it in the form text and makes them") { started { (config,db) =>
    val next=another(config)
    val registered=forms(db)
    // The commit of the transaction that records a retargeting fails: a deferred constraint trigger of the fixture.
    db.transaction { c =>
      Sql.exec(c,"CREATE FUNCTION text_form_test_fail_commit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'planted failure at the commit of a start'; END $$")
      Sql.exec(c,"CREATE CONSTRAINT TRIGGER fail_commit AFTER INSERT ON ch_embedding_space_changes DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION text_form_test_fail_commit()")
    }
    val failure=try intercept[StorageFailure](start(next,Database.startupSearchIndexBytes)) finally db.transaction { c =>
      Sql.exec(c,"DROP TRIGGER fail_commit ON ch_embedding_space_changes"); Sql.exec(c,"DROP FUNCTION text_form_test_fail_commit()")
    }
    assertEquals(failure.state,Some("P0001"),"the trigger ended the start at its commit")
    assertEquals((forms(db),objects(db,text(next))),(registered,Nil))
    start(next,Database.startupSearchIndexBytes)
    assertEquals((forms(db).toMap.get(space(next).id),objects(db,text(next)).size),(Some("text"),5))
  }}

  test("A6, SV.R23: on a new database on which this build's start has registered a space, the gate of the release before the unit, by its own two statements, finds a form that it does not know, text: that release refuses to start there") { started { (config,db) =>
    // The gate is private and takes the forms that it knows from StoredVector.forms: no call of it sends another
    // list. These are the two statements of PostgresLifecycle.requireKnownVectorForms at 6729616e4, the release that
    // has the gate and not the unit, as literals pinned from that commit; StoredVector.forms is List("piece") there.
    val (recorded,unknown)=db.transaction { c =>
      (Sql.one(c,"SELECT EXISTS(SELECT 1 FROM pg_attribute a JOIN pg_class r ON r.oid=a.attrelid JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname=? AND n.nspname=current_schema() AND a.attname=?)","ch_embedding_spaces","vector_form")(_.getBoolean(1)),
        Sql.rows(c,"""SELECT DISTINCT vector_form::text COLLATE "C" FROM ch_embedding_spaces WHERE vector_form IS NULL OR vector_form::text COLLATE "C" NOT IN(?)""","piece")(r => Option(r.getString(1)).getOrElse("no form recorded")).sorted)
    }
    assertEquals((recorded,unknown),(Some(true),List("text")),"that release reads the column, and names the forms that it finds beside piece in its refusal, migration-required")
  }}

  test("N7: a space that the release before the unit registered gains nothing of the form text by this build's start and a publication under it: no table of the space, no key in the erasure's queue, and a vector in the row of every chunk and of every search row") { started { (config,db) =>
    db.transaction(before044); indexedAsBefore(config)
    db.initialize()
    published(config,db)
    assertEquals((forms(db),textRelations(db)),(List((space(config).id,"piece")),Nil))
    assertEquals(db.transaction(c => Sql.one(c,"SELECT concat_ws('|',(SELECT count(*)>0 FROM ch_chunks),(SELECT count(*) FROM ch_chunks WHERE embedding IS NULL),(SELECT count(*)>0 FROM ch_search_chunks),(SELECT count(*) FROM ch_search_chunks WHERE embedding IS NULL),(SELECT count(*) FROM ch_text_erasures))")(_.getString(1))),Some("t|0|t|0|0"))
  }}

  test("SV.R21 as amended (A2): a later start under a space of the form text finds its five objects: it makes none of them again and asks for no lock of the two tables, beside a transaction that holds both exclusively") { textSpace { (_,db,next,text) =>
    val found=objects(db,text)
    OwnedDatabase.connected(next) { holder =>
      holder.setAutoCommit(false)
      execute(holder,s"LOCK TABLE ${text.vectors},${text.pieces} IN ACCESS EXCLUSIVE MODE")
      start(next,Database.startupSearchIndexBytes)
      holder.rollback()
    }
    assertEquals(objects(db,text),found)
  }}

  test("SV.R21 as amended (A2): a start under a space of the form text one of whose two indexes is missing, or invalid after an interrupted concurrent build, is refused, migration-required, with the operator's commands, and makes nothing; after them it starts") { textSpace { (_,db,next,text) =>
    val builds=Map(text.index -> s"CREATE INDEX CONCURRENTLY IF NOT EXISTS ${text.index} ON ${text.vectors} USING hnsw (embedding halfvec_cosine_ops)",
      text.piecesIndex -> s"CREATE INDEX CONCURRENTLY IF NOT EXISTS ${text.piecesIndex} ON ${text.pieces}(owner,text_key)")
    builds.toList.sortBy(_._1).foreach { (index,build) =>
      operator(next,s"DROP INDEX $index")
      val left=objects(db,text)
      assertEquals(left.size,4)
      val missing=refused("migration-required")(start(next,Database.startupSearchIndexBytes))
      assertEquals(missing,s"index $index of the embedding space ${text.space} is missing; before starting this release, $psql $build;")
      assertEquals(objects(db,text),left)
      // The operator's build waits for this open writer of the table until its lock timeout ends it: an invalid index.
      val table=if(index==text.index) text.vectors else text.pieces
      OwnedDatabase.connected(next) { writer =>
        writer.setAutoCommit(false)
        execute(writer,s"LOCK TABLE $table IN ROW EXCLUSIVE MODE")
        intercept[SQLException](operator(next,"SET lock_timeout='100ms'",build))
        writer.rollback()
      }
      val invalid=objects(db,text)
      assert(invalid.exists(line => line.startsWith(s"$index ") && line.endsWith("valid=false")),invalid.toString)
      assertEquals(refused("migration-required")(start(next,Database.startupSearchIndexBytes)),s"index $index is invalid (an interrupted concurrent build); before starting this release, $psql DROP INDEX CONCURRENTLY $index; $build;")
      assertEquals(objects(db,text),invalid)
      operator(next,remedy(s"$psql DROP INDEX CONCURRENTLY $index; $build;")*)
      start(next,Database.startupSearchIndexBytes)
      assert(objects(db,text).exists(line => line.startsWith(s"$index ") && line.endsWith("valid=true")))
    }
  }}

  test("SV.R21 as amended (A2): an index is the space's own only on the space's own table: with one of the space's two indexes dropped and an index of its name on another table of the schema, the start is refused, migration-required, with the operator's commands, and makes nothing; after them it starts") { textSpace { (_,db,next,text) =>
    def table(index: String): Option[String] = db.transaction(c => Sql.one(c,"SELECT i.indrelid::regclass::text FROM pg_index i WHERE i.indexrelid=to_regclass(?)",index)(_.getString(1)))
    List((text.index,text.vectors,s"CREATE INDEX CONCURRENTLY IF NOT EXISTS ${text.index} ON ${text.vectors} USING hnsw (embedding halfvec_cosine_ops)"),
      (text.piecesIndex,text.pieces,s"CREATE INDEX CONCURRENTLY IF NOT EXISTS ${text.piecesIndex} ON ${text.pieces}(owner,text_key)")).zipWithIndex.foreach { case ((index,own,build),n) =>
      operator(next,s"DROP INDEX $index",s"CREATE INDEX $index ON ch_text_erasures(owner)")
      assertEquals(table(index),Some("ch_text_erasures"))
      val left=objects(db,text)
      assert(left.exists(line => line.startsWith(s"$index ") && line.endsWith("valid=true")),left.toString)
      val elsewhere=refused("migration-required")(start(next,Database.startupSearchIndexBytes))
      assertEquals(elsewhere,s"the name $index of an index of $own, the table of the embedding space ${text.space}, is taken by an index of another relation; before starting this release, ${rename(index)} then $psql $build;")
      assertEquals(objects(db,text),left)
      operator(next,printed(elsewhere,s"text_form_test_renamed_$n")*)
      start(next,Database.startupSearchIndexBytes)
      assertEquals((table(index),table(s"text_form_test_renamed_$n")),(Some(own),Some("ch_text_erasures")))
    }
  }}

  test("SV.R21 as amended (A2, A15): where none of the five objects of a space that the start registers is there and another table of the schema has an index of the name of one of the space's two, the start, which could not make its own index under the name, is refused, migration-required, with the operator's command, and makes nothing; after it the start registers the space and makes the five") {
    List[StoredVector.Text => (String,String)](text => (text.index,text.vectors),text => (text.piecesIndex,text.pieces)).foreach { named => started { (config,db) =>
      val next=config.copy(embedding=config.embedding.copy(revision="text-form-start"))
      val (index,own)=named(text(next)); val registered=forms(db)
      def table(): Option[String] = db.transaction(c => Sql.one(c,"SELECT i.indrelid::regclass::text FROM pg_index i WHERE i.indexrelid=to_regclass(?)",index)(_.getString(1)))
      operator(next,s"CREATE INDEX $index ON ch_text_erasures(owner)")
      val left=objects(db,text(next))
      assertEquals((left.size,table()),(1,Some("ch_text_erasures")),left.toString)
      val taken=refused("migration-required")(start(next,Database.startupSearchIndexBytes))
      assertEquals(taken,s"the name $index of an index of the embedding space ${text(next).space}, which has no table yet, is taken by an index of another relation; before starting this release, ${rename(index)}")
      assertEquals((objects(db,text(next)),forms(db)),(left,registered))
      operator(next,printed(taken,"text_form_test_renamed")*)
      start(next,Database.startupSearchIndexBytes)
      assertEquals((objects(db,text(next)).size,table(),indexed(db,"text_form_test_renamed"),forms(db)),(5,Some(own),Some("ch_text_erasures"),(registered:+(space(next).id,"text")).sorted))
    }}
  }

  /** The table of the index of the name. */
  private def indexed(db: Database,index: String): Option[String] = db.transaction(c => Sql.one(c,"SELECT i.indrelid::regclass::text FROM pg_index i WHERE i.indexrelid=to_regclass(?)",index)(_.getString(1)))
  /** The table and the definition of the constraint of the name. */
  private def constrained(db: Database,name: String): Option[String] = db.transaction(c => Sql.one(c,"SELECT conrelid::regclass::text||' '||pg_get_constraintdef(oid) FROM pg_constraint WHERE conname=?",name)(_.getString(1)))
  /** A constraint of another table has the name of `index`, an index of the space of `next`, which PostgreSQL lets
    * no one drop without its constraint. The start is refused and makes nothing; the remedy that the refusal prints
    * is carried out as printed, with `chosen` for the name that it leaves to the operator; the start then succeeds,
    * the index of the name is the space's own, on `own`, the constraint is there under the chosen name, and the
    * registry is `remedied`: as it was where the space had its row, and with the space where that start registers
    * it. */
  private def freedByThePrintedRemedy(db: Database,next: Config,index: String,own: String,chosen: String,remedied: List[(String,String)]): Unit = {
    val left=objects(db,text(next)); val registered=forms(db)
    assertEquals((indexed(db,index),constrained(db,index)),(Some("ch_text_erasures"),Some("ch_text_erasures UNIQUE (id)")))
    val taken=refused("migration-required")(start(next,Database.startupSearchIndexBytes))
    assert(taken.contains(index),taken)
    assertEquals((objects(db,text(next)),forms(db)),(left,registered))
    operator(next,printed(taken,chosen)*)
    start(next,Database.startupSearchIndexBytes)
    assertEquals((objects(db,text(next)).size,indexed(db,index),constrained(db,chosen),forms(db)),(5,Some(own),Some("ch_text_erasures UNIQUE (id)"),remedied))
  }
  private val ownIndexes=List[StoredVector.Text => (String,String)](text => (text.index,text.vectors),text => (text.piecesIndex,text.pieces))

  test("SV.R21 as amended (A2): where the space has its two tables and the name of one of its two indexes is that of a constraint of another table, whose index PostgreSQL lets no one drop without the constraint, the start is refused, and after the remedy that the refusal prints, carried out as printed with its build, it succeeds and the constraint is kept") { textSpace { (_,db,next,text) =>
    ownIndexes.map(_(text)).zipWithIndex.foreach { case ((index,own),n) =>
      operator(next,s"DROP INDEX $index",s"ALTER TABLE ch_text_erasures ADD CONSTRAINT $index UNIQUE(id)")
      freedByThePrintedRemedy(db,next,index,own,s"text_form_test_freed_$n",forms(db))
    }
  }}

  test("SV.R21 as amended (A2, A15): where a space that the start registers has none of its five objects and the name of one of its two indexes is that of a constraint of another table, the start is refused, and after the remedy that the refusal prints, carried out as printed, it registers the space, makes the five, and the constraint is kept") {
    ownIndexes.foreach { named => started { (config,db) =>
      val next=config.copy(embedding=config.embedding.copy(revision="text-form-start"))
      val (index,own)=named(text(next))
      operator(next,s"ALTER TABLE ch_text_erasures ADD CONSTRAINT $index UNIQUE(id)")
      freedByThePrintedRemedy(db,next,index,own,"text_form_test_freed",(forms(db):+(space(next).id,"text")).sorted)
    }}
  }

  test("SV.R21 as amended (A15): a start under a registered space of the form text none of whose five objects is there, both tables dropped by a fixture, is refused, migration-required, with the space's id in its line, and makes nothing; a second start is refused alike") { textSpace { (_,db,next,text) =>
    operator(next,s"DROP TABLE ${text.pieces}",s"DROP TABLE ${text.vectors}")
    val registered=forms(db)
    assertEquals((objects(db,text),registered.toMap.get(text.space)),(Nil,Some("text")))
    List("a start","a second start").foreach { which =>
      val said=try { start(next,Database.startupSearchIndexBytes); "the start succeeded" } catch { case failure: DomainError => line(failure) }
      assertEquals((said,objects(db,text),forms(db)),(lost(text,"is missing","is missing","is missing"),Nil,registered),which)
      assert(said.contains(text.space),said)
    }
  }}

  test("SV.R21 as amended (A2, A15): a start under a space of the form text one of whose tables, or whose trigger, is missing while another of its five objects is there is refused, migration-required, with a line that says which of the three the catalog has and the remedy, and makes nothing: neither an emptied reference table nor a trigger is given back") {
    List[(StoredVector.Text => List[String],StoredVector.Text => String)]((text => List(s"DROP TRIGGER ${text.trigger} ON ${text.pieces}"),lost(_,"exists","exists","is missing")),
      (text => List(s"DROP TABLE ${text.pieces}"),lost(_,"exists","is missing","is missing")),
      (text => List(s"DROP TABLE ${text.vectors} CASCADE"),lost(_,"is missing","exists","exists"))).foreach { (taken,said) => textSpace { (_,db,next,text) =>
      operator(next,taken(text)*)
      val left=objects(db,text)
      assert(left.nonEmpty && left.size<5,left.toString)
      assertEquals(line(intercept[DomainError](start(next,Database.startupSearchIndexBytes))),said(text))
      assertEquals(objects(db,text),left)
    }}
  }

  test("SV.R2: a second space of the form text whose id begins with the 32 digits of a registered one's is refused at its start, internal, and nothing of it is made") { textSpace { (_,db,next,text) =>
    val other=text.space.take(32)+text.space.drop(32).map(digit => if(digit=='0') '1' else '0')
    db.transaction { c => Sql.exec(c,"INSERT INTO ch_embedding_spaces(id,descriptor,vector_form) VALUES(?,?::jsonb,'text')",other,space(next).json.noSpaces); () }
    val found=objects(db,text)
    assertEquals(refused("internal")(start(next,Database.startupSearchIndexBytes)),s"two embedding spaces of the form text whose ids begin with the same 32 digits: ${text.space} and $other")
    assertEquals(objects(db,text),found)
  }}

  test("SV.R21 as amended (A1): a start whose registration leaves the configured space in another form than the start read before its migrations fails, internal, and leaves nothing") { started { (config,db) =>
    val next=config.copy(embedding=config.embedding.copy(revision="text-form-start"))
    val other=IndexProfiles.registers(space(next)) match { case StoredVector.Piece => StoredVector.Text.form; case _: StoredVector.Text => StoredVector.Piece.form }
    // A trigger of the fixture stands for a writer of the registry that the start lock does not order: the row that
    // the start inserts gets the other form.
    db.transaction { c =>
      Sql.exec(c,s"CREATE FUNCTION text_form_test_other_form() RETURNS trigger LANGUAGE plpgsql AS $$$$ BEGIN NEW.vector_form:='$other'; RETURN NEW; END $$$$")
      Sql.exec(c,"CREATE TRIGGER other_form BEFORE INSERT ON ch_embedding_spaces FOR EACH ROW EXECUTE FUNCTION text_form_test_other_form()")
    }
    val registered=forms(db)
    val failure=intercept[DomainError](start(next,Database.startupSearchIndexBytes))
    assertEquals((failure.code,failure.detail),("internal","the configured embedding space is not registered in the form that the start read before its migrations"))
    assertEquals(forms(db),registered)
  }}
}
