package chronicle

/** A start on PostgreSQL refuses a database in which an embedding space is registered whose vectors are stored in a
  * form that the release does not know ([[PostgresLifecycle]], the gate of the stored forms). A release later than
  * this one records the form of a space in the space's row, in a column `vector_form` of ch_embedding_spaces
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1, SV.R23). This release makes no such column:
  * each case plants it by SQL on the suite's database, after the fixture's start, with the forms of its rows, and
  * the column is dropped when the case ends. This release knows the form `piece`. */
final class StoredVectorFormStartTest extends munit.FunSuite {
  import IdentityCases.{command,declared,json,scenario,written}
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.DurationInt(5).minutes
  /** The column as the later release makes it (SV.R1): every space that is registered by then is of the form `piece`. */
  private val specified="ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form text NOT NULL DEFAULT 'piece' CHECK(vector_form IN('piece','text'))"
  /** The column of a release later than that one, which knows a third form: without the check of the two. */
  private val unchecked="ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form text NOT NULL DEFAULT 'piece'"
  /** The column of a release that this one knows nothing of: a row need name no form. */
  private val nullable="ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form text DEFAULT 'piece'"
  /** A width that no other suite configures: the vector index of that width is this suite's alone. */
  private val width=11
  private val index="ch_search_hnsw_d11"
  private def sql(db: Database,statement: String,args: Sql.Param*): Unit = { db.transaction(c => Sql.exec(c,statement,args*)); () }
  /** A registered embedding space of the form `form` beside the fixture's, as a start of a release that knows the
    * form registers one; no profile is of it. */
  private def registered(db: Database,id: String,form: String): Unit = sql(db,"INSERT INTO ch_embedding_spaces(id,descriptor,vector_form) VALUES(?,'{}'::jsonb,?)",id,form)
  /** Takes back what a case planted when the case ends: the column, and with it the form of every row. */
  private def unplanted(db: Database)(run: => Unit): Unit = try run finally sql(db,"ALTER TABLE ch_embedding_spaces DROP COLUMN IF EXISTS vector_form")
  /** A case on the suite's database, started with the fixture's configuration and emptied: a database without the
    * column. */
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config())(store => unplanted(store.db)(run(store)))
  private def space(config: Config): String = EmbeddingSpaceDescriptor.from(config.embedding).id
  /** The text of the refusal that names `forms`. */
  private def refusal(forms: String): String =
    s"this database holds an embedding space whose vectors are stored in a form that this release does not know ($forms); start the release that registered it, or a later one"
  /** A start of a process of `config` on the suite's database, on a pool of its own, is refused: the refusal's text. */
  private def refused(config: Config): String = {
    val error=intercept[DomainError](Fixtures.initialize(config))
    assertEquals(error.code,"migration-required"); error.detail
  }
  private val tables=List("ch_schema_migrations","ch_embedding_spaces","ch_index_profiles","ch_embedding_manifests","ch_users")
  /** The rows of [[tables]], each as the expression `row` states its row `r`. */
  private def rows(db: Database,row: String): Map[String,List[String]] = db.transaction(c => tables.map(table => table -> Sql.rows(c,s"SELECT $row FROM $table r ORDER BY 1")(_.getString(1))).toMap)
  /** What a refused start leaves as it was: every row of [[tables]] with the place where it is stored, so that a row
    * written again with the values that it had is a difference; and every index of the schema, with its relation. */
  private def stored(db: Database): Map[String,List[String]] = rows(db,"r.ctid::text||' '||to_jsonb(r)::text")+
    ("indexes" -> db.transaction(c => Sql.rows(c,"SELECT r.relname||' '||r.oid::text||' '||r.relfilenode::text FROM pg_index i JOIN pg_class r ON r.oid=i.indexrelid JOIN pg_namespace n ON n.oid=r.relnamespace WHERE n.nspname=current_schema() ORDER BY 1")(_.getString(1))))
  /** What a start leaves, by value: the rows of [[tables]], a space's without its form. */
  private def values(db: Database): Map[String,List[String]] = rows(db,"(to_jsonb(r)-'vector_form')::text")
  /** Every registered space of the schema where the connections of `db` make their relations, with its form: `none`
    * where its row names none (the table has no such column, or the row's form is NULL). */
  private def forms(db: Database): Set[(String,String)] = db.transaction(c => Sql.rows(c,"SELECT s.id,coalesce(to_jsonb(s)->>'vector_form','none') FROM ch_embedding_spaces s")(r => (r.getString(1),r.getString(2)))).toSet

  test("a start on a database without the column succeeds and registers its space, as before") { database { store =>
    val next=EmbeddingSpaceCases.space(store.config,"stored-form-absent")
    assertEquals(forms(store.db),Set((space(store.config),"none")))
    Fixtures.initialize(next)
    assertEquals(forms(store.db),Set((space(store.config),"none"),(space(next),"none")))
  }}

  test("a start on a database whose every space is of the form piece succeeds, and leaves the rows and the migrations that a start without the column leaves") { database { store =>
    sql(store.db,"INSERT INTO ch_embedding_spaces(id,descriptor) VALUES('stored-form-second','{}'::jsonb)")
    /** What a start leaves that has a migration to record. */
    def started(): Map[String,List[String]] = { sql(store.db,"DELETE FROM ch_schema_migrations WHERE version=40"); Fixtures.initialize(store.config); values(store.db) }
    val without=started()
    assert(without("ch_schema_migrations").contains("""{"version": 40}"""),without("ch_schema_migrations").toString)
    assertEquals(forms(store.db),Set((space(store.config),"none"),("stored-form-second","none")))
    sql(store.db,specified)
    val pieces=Set((space(store.config),"piece"),("stored-form-second","piece"))
    assertEquals(forms(store.db),pieces)
    assertEquals(started(),without)
    assertEquals(forms(store.db),pieces)
  }}

  test("a start on a database with a space of the form text is refused, migration-required, before it asks for a table, and writes nothing: no row of the schema ledger, of the spaces, the profiles, the adopted manifests or the users, and no index; with that space's form set to piece the same start succeeds") { database { store =>
    val next=EmbeddingSpaceCases.space(store.config,"stored-form-text",width)
    try {
      sql(store.db,specified)
      registered(store.db,"stored-form-later-release","text")
      // The start has a migration to record, a space and a profile to register, a manifest to adopt and an index to build.
      sql(store.db,"DELETE FROM ch_schema_migrations WHERE version=40")
      val before=stored(store.db)
      assert(!before("indexes").exists(_.startsWith(index+" ")),before("indexes").toString)
      assertEquals(refused(next),refusal("text"))
      assertEquals(stored(store.db),before)
      // The gate is the start's first ask after its lock: the start is refused while another transaction holds
      // exclusively the table whose size the start's next ask, the gate of the candidate index, reads.
      store.db.transaction { held =>
        Sql.exec(held,"LOCK TABLE ch_archive_fragments IN ACCESS EXCLUSIVE MODE")
        assertEquals(refused(next),refusal("text"))
      }
      assertEquals(stored(store.db),before)
      sql(store.db,"UPDATE ch_embedding_spaces SET vector_form='piece' WHERE id='stored-form-later-release'")
      Fixtures.initialize(next)
      val after=stored(store.db)
      // What the refused starts would have written: each of the compared parts is another now.
      (tables:+"indexes").foreach(part => assertNotEquals(after(part),before(part),part))
      assert(after("indexes").exists(_.startsWith(index+" ")),after("indexes").toString)
      assertEquals(forms(store.db),Set((space(store.config),"piece"),("stored-form-later-release","piece"),(space(next),"piece")))
    } finally sql(store.db,s"DROP INDEX IF EXISTS $index")
  }}

  test("a start is refused for every form that the release does not know, and names each of them once, sorted: spaces of the forms text and later beside one of the form piece") { database { store =>
    sql(store.db,unchecked)
    List("stored-form-a" -> "text","stored-form-b" -> "later","stored-form-c" -> "text").foreach((id,form) => registered(store.db,id,form))
    val before=stored(store.db)
    assertEquals(refused(store.config),refusal("later, text"))
    assertEquals(stored(store.db),before)
  }}

  test("a start on a database with a space whose row names no form is refused, migration-required, with fixed words for it, and writes nothing; with that space's form set to piece the same start succeeds; the words are sorted with the names of the forms") { database { store =>
    sql(store.db,nullable)
    sql(store.db,"INSERT INTO ch_embedding_spaces(id,descriptor,vector_form) VALUES('stored-form-unrecorded','{}'::jsonb,NULL)")
    assertEquals(forms(store.db),Set((space(store.config),"piece"),("stored-form-unrecorded","none")))
    // The start has a migration to record.
    sql(store.db,"DELETE FROM ch_schema_migrations WHERE version=40")
    val before=stored(store.db)
    assertEquals(refused(store.config),refusal("no form recorded"))
    assertEquals(stored(store.db),before)
    sql(store.db,"UPDATE ch_embedding_spaces SET vector_form='piece' WHERE id='stored-form-unrecorded'")
    Fixtures.initialize(store.config)
    val after=stored(store.db)
    List("ch_schema_migrations","ch_users").foreach(part => assertNotEquals(after(part),before(part),part))
    assertEquals(forms(store.db),Set((space(store.config),"piece"),("stored-form-unrecorded","piece")))
    sql(store.db,"UPDATE ch_embedding_spaces SET vector_form=NULL WHERE id='stored-form-unrecorded'")
    List("stored-form-a" -> "text","stored-form-b" -> "later").foreach((id,form) => registered(store.db,id,form))
    assertEquals(refused(store.config),refusal("later, no form recorded, text"))
  }}

  test("the forms are compared byte for byte, whatever the column's collation: under a collation that takes letters of either case for the same, a space of the form Piece beside one of the form piece refuses the start, which names it and writes nothing; two unknown forms that the collation takes for the same are each named") { database { store =>
    try {
      sql(store.db,"CREATE COLLATION stored_form_caseless (provider=icu, locale='und-u-ks-level2', deterministic=false)")
      sql(store.db,"ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form text COLLATE stored_form_caseless NOT NULL DEFAULT 'piece'")
      registered(store.db,"stored-form-a","Piece")
      assertEquals(store.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_embedding_spaces WHERE vector_form='piece'")(_.getInt(1))),Some(2),"the column's collation takes the two forms for the same")
      val before=stored(store.db)
      assertEquals(refused(store.config),refusal("Piece"))
      assertEquals(stored(store.db),before)
      registered(store.db,"stored-form-b","PIECE")
      assertEquals(refused(store.config),refusal("PIECE, Piece"))
    } finally {
      // The column goes before the collation that it is of.
      sql(store.db,"ALTER TABLE ch_embedding_spaces DROP COLUMN IF EXISTS vector_form")
      sql(store.db,"DROP COLLATION IF EXISTS stored_form_caseless")
    }
  }}

  test("the forms are read as text, whatever the column's type: a space of the form text in a column of an enumerated type refuses the start with the text of a column of the type text, and nothing is written") { database { store =>
    try {
      sql(store.db,"CREATE TYPE stored_form_kind AS ENUM('piece','text')")
      sql(store.db,"ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form stored_form_kind NOT NULL DEFAULT 'piece'")
      sql(store.db,"INSERT INTO ch_embedding_spaces(id,descriptor,vector_form) VALUES('stored-form-later-release','{}'::jsonb,'text')")
      val before=stored(store.db)
      assertEquals(refused(store.config),refusal("text"))
      assertEquals(stored(store.db),before)
    } finally {
      // The column goes before the type that it is of.
      sql(store.db,"ALTER TABLE ch_embedding_spaces DROP COLUMN IF EXISTS vector_form")
      sql(store.db,"DROP TYPE IF EXISTS stored_form_kind")
    }
  }}

  test("the gate looks where the start makes its relations: a start in a schema of its own succeeds, on a fresh schema and again on the started one, although the archive behind it on the search path has the column and a space of the form text") { database { store =>
    sql(store.db,specified)
    sql(store.db,"UPDATE ch_embedding_spaces SET vector_form='text'")
    val other=Set((space(store.config),"text"))
    assertEquals(forms(store.db),other)
    Fixtures.ownSchema(store.config,store.catalog) { (schema,scoped) =>
      assertEquals(scoped.transaction(c => Sql.one(c,"SELECT to_regclass('ch_embedding_spaces')='public.ch_embedding_spaces'::regclass")(_.getBoolean(1))),Some(true),"the name resolves to the other archive's table along the path")
      scoped.initialize()
      assertEquals(scoped.transaction(c => Sql.one(c,s"SELECT to_regclass('ch_embedding_spaces')='$schema.ch_embedding_spaces'::regclass")(_.getBoolean(1))),Some(true),"the start made a table of its own")
      assertEquals(forms(scoped),Set((space(store.config),"none")))
      scoped.initialize()
      assertEquals(forms(scoped),Set((space(store.config),"none")))
    }
    assertEquals(forms(store.db),other)
  }}

  test("migrate, serve and serve-standby on a database with a space of the form text end with the one line of a failed start, which names the stage migrate, migration-required and the refusal's text, exit 1 and write nothing") {
    scenario(identity) { (config,store,_) => unplanted(store.db) {
      sql(store.db,specified)
      registered(store.db,"stored-form-later-release","text")
      val before=stored(store.db)
      val line=s"""chronicle failure stage=migrate code=migration-required error=DomainError message="${refusal("text")}""""
      written(json(config,declared(config))) { path =>
        List("migrate","serve","serve-standby").foreach { name =>
          assertEquals(command(name,path),(1,"",List(line)),name)
          assertEquals(stored(store.db),before,name)
        }
      }
    } }
  }
}
