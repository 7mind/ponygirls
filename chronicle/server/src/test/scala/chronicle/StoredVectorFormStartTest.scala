package chronicle

/** A start on PostgreSQL refuses a database in which an embedding space is registered whose vectors are stored in a
  * form that the release does not know ([[PostgresLifecycle]], the gate of the stored forms). The form of a space is
  * in the space's row, in the column `vector_form` of ch_embedding_spaces, which migration 044 makes
  * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R1, SV.R23). This release knows the forms `piece`
  * and `text`, and the gate stays for a form of a later release (that specification's section 17, A6): the cases have
  * `later` and `still-later` for forms that no release knows. The fixture's start leaves the column as the migration
  * makes it, which admits no third form. A case that needs another column (one that admits a third form, one whose
  * rows need name no form, one of another collation or type), or a database without the column, puts that in its
  * place by SQL on the suite's database, after the fixture's start; when the case ends the column is as the
  * migration makes it again, and every registered space of the form `piece`. */
final class StoredVectorFormStartTest extends munit.FunSuite {
  import IdentityCases.{command,declared,json,scenario,written}
  override val munitTimeout: scala.concurrent.duration.Duration = scala.concurrent.duration.DurationInt(5).minutes
  /** The migration that makes the column: its text, as a start applies it. */
  private val migration: String = scala.util.Using.resource(getClass.getResourceAsStream("/044_text_vectors.sql"))(stream => scala.util.Using.resource(scala.io.Source.fromInputStream(stream))(_.mkString))
  /** The column of a release later than this one, which knows a third form: without the check of the two. */
  private val unchecked="ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form text NOT NULL DEFAULT 'piece'"
  /** The column of a release that this one knows nothing of: a row need name no form. */
  private val nullable="ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form text DEFAULT 'piece'"
  /** No column: the table as a release before the migration leaves it. */
  private val absent="ALTER TABLE ch_embedding_spaces DROP COLUMN IF EXISTS vector_form"
  /** A width that no other suite configures: the vector index of that width is this suite's alone. */
  private val width=11
  private val index="ch_search_hnsw_d11"
  private def sql(db: Database,statement: String,args: Sql.Param*): Unit = { db.transaction(c => Sql.exec(c,statement,args*)); () }
  /** A registered embedding space of the form `form` beside the fixture's, as a start of a release that knows the
    * form registers one; no profile is of it. */
  private def registered(db: Database,id: String,form: String): Unit = sql(db,"INSERT INTO ch_embedding_spaces(id,descriptor,vector_form) VALUES(?,'{}'::jsonb,?)",id,form)
  /** The column as `definition` makes it, in place of the one that the database has: every registered space is of
    * the form of the definition's default. */
  private def planted(db: Database,definition: String): Unit = { sql(db,absent); sql(db,definition) }
  /** Takes back what a case planted when the case ends: its column, and with it the form of every row; the column
    * is then made as the migration makes it, by the migration's own text. */
  private def unplanted(db: Database)(run: => Unit): Unit = try run finally {
    // The tables of the spaces that a case's start registered in the form text go first: with the column their
    // rows lose the form by which the fixture that follows would find them.
    db.transaction { c =>
      Sql.rows(c,"SELECT r.relname FROM pg_class r JOIN pg_namespace n ON n.oid=r.relnamespace WHERE n.nspname=current_schema() AND r.relkind='r' AND r.relname ~ '^ch_text_(pieces|vectors)_' ORDER BY r.relname")(_.getString(1))
        .foreach(table => Sql.exec(c,s"DROP TABLE IF EXISTS $table"))
    }
    sql(db,absent)
    db.transaction(c => scala.util.Using.resource(c.createStatement())(statement => { statement.execute(migration); () }))
  }
  /** A case on the suite's database, started with the fixture's configuration and emptied: the column is as the
    * migration makes it, and the configured space is one that a release before the unit of the stored vectors
    * registered, of the form `piece` and without a table of its own: the cases take the column away and put others
    * in its place, which leaves a space the form of the column's default. */
  private def database(run: PostgresStore => Unit): Unit = PostgresAdapter.database(Fixtures.config(),SpaceForm.Piece)(store => unplanted(store.db)(run(store)))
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

  test("a start on a database without the column succeeds: the gate asks nothing of the table, the start's migration makes the column, and the space that was registered and the one that the start registers are of the form piece") { database { store =>
    val next=EmbeddingSpaceCases.space(store.config,"stored-form-absent")
    sql(store.db,absent)
    assertEquals(forms(store.db),Set((space(store.config),"none")))
    Fixtures.initialize(next)
    assertEquals(forms(store.db),Set((space(store.config),"piece"),(space(next),"text")))
  }}

  test("a start on a database whose every space is of the form piece succeeds, and leaves the rows and the migrations that a start on a database without the column leaves") { database { store =>
    sql(store.db,"INSERT INTO ch_embedding_spaces(id,descriptor) VALUES('stored-form-second','{}'::jsonb)")
    /** What a start leaves that has a migration to record. */
    def started(): Map[String,List[String]] = { sql(store.db,"DELETE FROM ch_schema_migrations WHERE version=40"); Fixtures.initialize(store.config); values(store.db) }
    sql(store.db,absent)
    assertEquals(forms(store.db),Set((space(store.config),"none"),("stored-form-second","none")))
    val without=started()
    assert(without("ch_schema_migrations").contains("""{"version": 40}"""),without("ch_schema_migrations").toString)
    // That start's migration made the column: every space that was registered by then is of the form piece.
    val pieces=Set((space(store.config),"piece"),("stored-form-second","piece"))
    assertEquals(forms(store.db),pieces)
    assertEquals(started(),without)
    assertEquals(forms(store.db),pieces)
  }}

  test("a start on a database with a space of a form that the release does not know is refused, migration-required, before it asks for a table, and writes nothing: no row of the schema ledger, of the spaces, the profiles, the adopted manifests or the users, and no index; with that space's form set to piece the same start succeeds") { database { store =>
    val next=EmbeddingSpaceCases.space(store.config,"stored-form-text",width)
    try {
      planted(store.db,unchecked)
      registered(store.db,"stored-form-later-release","later")
      // The start has a migration to record, a space and a profile to register, a manifest to adopt and an index to build.
      sql(store.db,"DELETE FROM ch_schema_migrations WHERE version=40")
      val before=stored(store.db)
      assert(!before("indexes").exists(_.startsWith(index+" ")),before("indexes").toString)
      assertEquals(refused(next),refusal("later"))
      assertEquals(stored(store.db),before)
      // The gate is the start's first ask after its lock: the start is refused while another transaction holds
      // exclusively the table whose size the start's next ask, the gate of the candidate index, reads.
      store.db.transaction { held =>
        Sql.exec(held,"LOCK TABLE ch_archive_fragments IN ACCESS EXCLUSIVE MODE")
        assertEquals(refused(next),refusal("later"))
      }
      assertEquals(stored(store.db),before)
      sql(store.db,"UPDATE ch_embedding_spaces SET vector_form='piece' WHERE id='stored-form-later-release'")
      Fixtures.initialize(next)
      val after=stored(store.db)
      // What the refused starts would have written: each of the compared parts is another now.
      (tables:+"indexes").foreach(part => assertNotEquals(after(part),before(part),part))
      // The space that the start registers is of the form text (SV.R1): the index that the start builds is the
      // space's own, over its vector table, and none over the search rows (SV.R21).
      val built=StoredVector.Text(space(next),width).index
      assert(after("indexes").exists(_.startsWith(built+" ")) && !after("indexes").exists(_.startsWith(index+" ")),after("indexes").toString)
      assertEquals(forms(store.db),Set((space(store.config),"piece"),("stored-form-later-release","piece"),(space(next),"text")))
    } finally sql(store.db,s"DROP INDEX IF EXISTS $index")
  }}

  test("a start is refused for every form that the release does not know, and names each of them once, sorted: spaces of the forms still-later and later beside those of the forms piece and text, which the release knows and does not name") { database { store =>
    planted(store.db,unchecked)
    List("stored-form-a" -> "still-later","stored-form-b" -> "later","stored-form-c" -> "still-later","stored-form-d" -> "text").foreach((id,form) => registered(store.db,id,form))
    val before=stored(store.db)
    assertEquals(refused(store.config),refusal("later, still-later"))
    assertEquals(stored(store.db),before)
  }}

  test("a start on a database with a space whose row names no form is refused, migration-required, with fixed words for it, and writes nothing; with that space's form set to piece the same start succeeds; the words are sorted with the names of the forms") { database { store =>
    planted(store.db,nullable)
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
    List("stored-form-a" -> "still-later","stored-form-b" -> "later").foreach((id,form) => registered(store.db,id,form))
    assertEquals(refused(store.config),refusal("later, no form recorded, still-later"))
  }}

  test("the forms are compared byte for byte, whatever the column's collation: under a collation that takes letters of either case for the same, a space of the form Piece beside one of the form piece refuses the start, which names it and writes nothing; two unknown forms that the collation takes for the same are each named") { database { store =>
    try {
      sql(store.db,"CREATE COLLATION stored_form_caseless (provider=icu, locale='und-u-ks-level2', deterministic=false)")
      planted(store.db,"ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form text COLLATE stored_form_caseless NOT NULL DEFAULT 'piece'")
      registered(store.db,"stored-form-a","Piece")
      assertEquals(store.db.transaction(c => Sql.one(c,"SELECT count(*) FROM ch_embedding_spaces WHERE vector_form='piece'")(_.getInt(1))),Some(2),"the column's collation takes the two forms for the same")
      val before=stored(store.db)
      assertEquals(refused(store.config),refusal("Piece"))
      assertEquals(stored(store.db),before)
      registered(store.db,"stored-form-b","PIECE")
      assertEquals(refused(store.config),refusal("PIECE, Piece"))
    } finally {
      // The column goes before the collation that it is of.
      sql(store.db,absent)
      sql(store.db,"DROP COLLATION IF EXISTS stored_form_caseless")
    }
  }}

  test("the forms are read as text, whatever the column's type: a space of the form later in a column of an enumerated type refuses the start with the text of a column of the type text, and nothing is written") { database { store =>
    try {
      sql(store.db,"CREATE TYPE stored_form_kind AS ENUM('piece','text','later')")
      planted(store.db,"ALTER TABLE ch_embedding_spaces ADD COLUMN vector_form stored_form_kind NOT NULL DEFAULT 'piece'")
      sql(store.db,"INSERT INTO ch_embedding_spaces(id,descriptor,vector_form) VALUES('stored-form-later-release','{}'::jsonb,'later')")
      val before=stored(store.db)
      assertEquals(refused(store.config),refusal("later"))
      assertEquals(stored(store.db),before)
    } finally {
      // The column goes before the type that it is of.
      sql(store.db,absent)
      sql(store.db,"DROP TYPE IF EXISTS stored_form_kind")
    }
  }}

  test("the gate looks where the start makes its relations: a start in a schema of its own succeeds, on a fresh schema and again on the started one, although the archive behind it on the search path has the column and a space of a form that the release does not know; the start's migration makes the column of its own schema") { database { store =>
    planted(store.db,unchecked)
    sql(store.db,"UPDATE ch_embedding_spaces SET vector_form='later'")
    val other=Set((space(store.config),"later"))
    assertEquals(forms(store.db),other)
    Fixtures.ownSchema(store.config,store.catalog) { (schema,scoped) =>
      assertEquals(scoped.transaction(c => Sql.one(c,"SELECT to_regclass('ch_embedding_spaces')='public.ch_embedding_spaces'::regclass")(_.getBoolean(1))),Some(true),"the name resolves to the other archive's table along the path")
      scoped.initialize()
      assertEquals(scoped.transaction(c => Sql.one(c,s"SELECT to_regclass('ch_embedding_spaces')='$schema.ch_embedding_spaces'::regclass")(_.getBoolean(1))),Some(true),"the start made a table of its own")
      assertEquals(forms(scoped),Set((space(store.config),"text")))
      scoped.initialize()
      assertEquals(forms(scoped),Set((space(store.config),"text")))
    }
    assertEquals(forms(store.db),other)
  }}

  test("migrate, serve and serve-standby on a database with a space of a form that the release does not know end with the one line of a failed start, which names the stage migrate, migration-required and the refusal's text, exit 1 and write nothing") {
    scenario(SpaceForm.Piece,identity) { (config,store,_) => unplanted(store.db) {
      planted(store.db,unchecked)
      registered(store.db,"stored-form-later-release","later")
      val before=stored(store.db)
      val line=s"""chronicle failure stage=migrate code=migration-required error=DomainError message="${refusal("later")}""""
      written(json(config,declared(config))) { path =>
        List("migrate","serve","serve-standby").foreach { name =>
          assertEquals(command(name,path),(1,"",List(line)),name)
          assertEquals(stored(store.db),before,name)
        }
      }
    } }
  }
}
