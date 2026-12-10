package ponygirls.retrieval.postgres

import java.sql.Connection
import java.util.UUID

final class RetrievalTablesTest extends munit.FunSuite {
  test("the inventory is exactly the tables that retrieval migrations create on the service's search path") {
    val schema = "retrieval_inventory_" + UUID.randomUUID().toString.replace("-", "")
    def tables(c: Connection): Set[(String, String)] = Jdbc.rows(c, """SELECT n.nspname, r.relname
      FROM pg_catalog.pg_class r JOIN pg_catalog.pg_namespace n ON n.oid=r.relnamespace
      WHERE r.relkind IN ('r','p','f') AND n.nspname <> 'information_schema' AND left(n.nspname,3) <> 'pg_'""") { r =>
      r.getString(1) -> r.getString(2)
    }.toSet

    PostgresBackend.tx { c =>
      Jdbc.exec(c, "CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public")
      Jdbc.exec(c, s"CREATE SCHEMA $schema")
      Jdbc.exec(c, s"SET LOCAL search_path TO $schema,public")
      val before = tables(c)
      PostgresRetrieval.migrate(c)
      assertEquals(tables(c) -- before, RetrievalTables.names.map(schema -> _))
      assertEquals(RetrievalTables.visible(c), RetrievalTables.names)
      Jdbc.exec(c, s"DROP SCHEMA $schema CASCADE")
    }
  }
}
