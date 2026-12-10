package ponygirls.retrieval.postgres

import java.sql.Connection
import java.util.UUID

final class RetrievalTablesTest extends munit.FunSuite {
  test("the inventory is exactly the tables and views that retrieval migrations create on the service's search path") {
    val schema = "retrieval_inventory_" + UUID.randomUUID().toString.replace("-", "")
    def relations(c: Connection): Set[(String, String, String)] = Jdbc.rows(c, """SELECT n.nspname, r.relname,
      CASE WHEN r.relkind='p' THEN 'r' ELSE r.relkind END
      FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace
      WHERE r.relkind IN ('r','p','f','v','m') AND n.nspname <> 'information_schema' AND left(n.nspname,3) <> 'pg_'""") { r =>
      (r.getString(1), r.getString(2), r.getString(3))
    }.toSet

    PostgresBackend.tx { c =>
      Jdbc.exec(c, "CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public")
      Jdbc.exec(c, s"CREATE SCHEMA $schema")
      Jdbc.exec(c, s"SET LOCAL search_path TO $schema,public")
      val before = relations(c)
      PostgresRetrieval.migrate(c)
      assertEquals(relations(c) -- before,
        RetrievalTables.tables.map(name => (schema, name, "r")) ++ RetrievalTables.views.map(name => (schema, name, "v")))
      assertEquals(RetrievalTables.visible(c), RetrievalTables.names)
      Jdbc.exec(c, s"DROP SCHEMA $schema CASCADE")
    }
  }
}
