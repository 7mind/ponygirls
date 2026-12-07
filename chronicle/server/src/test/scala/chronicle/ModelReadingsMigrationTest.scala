package chronicle

import ponygirls.retrieval.postgres.PostgresModelReadings

/** Migration 041 (docs/drafts/20261205-0030-embedding-models/v3-chronicle-mounting-plan.md, section 2): the three
  * tables of the models' readings are the shared store's definition under Chronicle's names, and a start that finds
  * them leaves them and their rows as they are. */
final class ModelReadingsMigrationTest extends munit.FunSuite {
  private val created = "CREATE TABLE "
  test("migration 041 creates the shared store's three tables under Chronicle's names: its statements are the store's definition but for IF NOT EXISTS") {
    // The resource a start applies.
    val statements=scala.util.Using.resource(scala.io.Source.fromInputStream(getClass.getResourceAsStream("/041_model_readings.sql")))(_.getLines().filterNot(_.startsWith("--")).toList)
    val definition=PostgresModelReadings.definition(ModelMeasurements.tables).linesIterator.toList
    assertEquals(definition.size,3)
    assert(definition.forall(_.startsWith(created)),definition.toString)
    assertEquals(statements,definition.map(statement => created+"IF NOT EXISTS "+statement.stripPrefix(created)):+"INSERT INTO ch_schema_migrations VALUES(41) ON CONFLICT DO NOTHING;")
    assertEquals(ModelMeasurements.tables,PostgresModelReadings.Tables("ch_model_minutes","ch_model_hours","ch_model_adoptions"))
    assertEquals(ModelMeasurements.namespace,EmbeddingLedger.namespace)
  }
  test("a start makes the three tables and records row 41; a second start, and a start of another process, change neither the tables nor a row of them") { PostgresAdapter.database(Fixtures.config()) { store =>
    val db=store.db
    def recorded: Boolean = db.transaction(c => Sql.one(c,"SELECT EXISTS(SELECT 1 FROM ch_schema_migrations WHERE version=41)")(_.getBoolean(1)).get)
    // The tables as the catalog has them (a table made again would have another file), and every row of each.
    def state: List[String] = db.transaction { c =>
      val tables=List(ModelMeasurements.tables.minutes,ModelMeasurements.tables.hours,ModelMeasurements.tables.adoptions)
      tables.flatMap { table =>
        val relation=Sql.one(c,"SELECT r.oid::text||' '||r.relfilenode::text FROM pg_class r JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname=? AND n.nspname=current_schema()",table)(_.getString(1))
        s"$table ${relation.getOrElse(fail(s"no table $table"))}"::Sql.rows(c,s"SELECT to_jsonb(t)::text FROM $table t ORDER BY 1")(_.getString(1))
      }
    }
    assert(recorded,"the fixture's start recorded migration 41")
    db.transaction { c =>
      Sql.exec(c,"INSERT INTO ch_model_minutes VALUES(?,?,?,?,?,?,'{}')",ModelMeasurements.namespace,7L,"A"*22,"recorder/minute",60L,0L)
      Sql.exec(c,"INSERT INTO ch_model_hours VALUES(?,?,?,?,?,?,?,'{}')",ModelMeasurements.namespace,0L,"recorder/minute",60L,0L,1,0L)
      Sql.exec(c,"INSERT INTO ch_model_adoptions VALUES(?,?,now(),?,?,?,?,?)",ModelMeasurements.namespace,"ab"*32,7L,4L,3L,1L,0L)
    }
    val before=state
    assertEquals(before.size,6,before.toString)
    store.lifecycle.start(store.declaration(store.config),_ => ())
    assertEquals(state,before,"a second start of the process")
    store.under(store.config)
    assertEquals(state,before,"a start of a process beside it")
    assert(recorded)
  }}
}
