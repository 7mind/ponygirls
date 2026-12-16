package ponygirls.retrieval.postgres

import java.sql.Connection
import java.util.UUID
import ponygirls.retrieval.RetrievalChecks
import scala.util.Using

final class RetrievalTablesTest extends munit.FunSuite {
  test("offline layout follows the exact checksummed histories supported for offline transfer") {
    import RetrievalTables.TransferLayout.*
    val schema = "retrieval_transfer_" + UUID.randomUUID().toString.replace("-", "")
    PostgresBackend.tx { c =>
      val older = Schema.migrations.takeWhile(_._2 != ManifestSchema.backlogDdl)
      val (version, ddl) = Schema.migrations.find(_._2 == ManifestSchema.backlogDdl).get
      val ann = Schema.migrations.find(_._2 == ManifestSchema.annDdl).get
      def install(migrations: List[(Int, String)]): Unit = {
        Jdbc.exec(c, s"SET LOCAL search_path TO $schema,public")
        migrations.foreach { (v, sql) =>
          Using.resource(c.createStatement())(_.execute(sql))
          Jdbc.exec(c, "INSERT INTO pony_retrieval_migrations(version,digest) VALUES(?,?)", v, RetrievalChecks.hash(sql))
        }
        Jdbc.exec(c, s"SET LOCAL search_path TO $schema")
      }
      Jdbc.exec(c, "CREATE EXTENSION IF NOT EXISTS vector WITH SCHEMA public")
      Jdbc.exec(c, s"CREATE SCHEMA $schema")
      Jdbc.exec(c, s"SET LOCAL search_path TO $schema")
      assertEquals(RetrievalTables.transferLayout(c), Uninstalled)
      Jdbc.exec(c, "CREATE TABLE pony_retrieval_migrations(version integer PRIMARY KEY,digest text NOT NULL)")
      install(older)
      assertEquals(RetrievalTables.transferLayout(c), Unsupported)
      install(List(version -> ddl))
      val inventory = RetrievalTables.transferLayout(c) match {
        case Installed(found) => found
        case other => fail(s"complete predecessor is not exportable: $other")
      }
      val catalog = Jdbc.rows(c, """SELECT relname,relkind FROM pg_catalog.pg_class WHERE relnamespace=current_schema()::regnamespace
        AND relkind IN ('r','p','v')""")(r => r.getString(1) -> r.getString(2))
      assertEquals(inventory.tables, catalog.collect { case (name, "r" | "p") => name }.toSet)
      assertEquals(inventory.views, catalog.collect { case (name, "v") => name }.toSet)
      Jdbc.exec(c, "CREATE VIEW " + ManifestAnn.Entries + " AS SELECT 1")
      assertEquals(RetrievalTables.transferLayout(c), Unsupported)
      Jdbc.exec(c, "DROP VIEW " + ManifestAnn.Entries)
      Jdbc.exec(c, "UPDATE pony_retrieval_migrations SET digest='foreign' WHERE version=?", version)
      assertEquals(RetrievalTables.transferLayout(c), Unsupported)
      Jdbc.exec(c, "UPDATE pony_retrieval_migrations SET digest=? WHERE version=?", RetrievalChecks.hash(ddl), version)
      val wholeVersions = c.setSavepoint()
      Jdbc.exec(c, "ALTER TABLE pony_retrieval_migrations ALTER COLUMN version TYPE numeric")
      Jdbc.exec(c, "UPDATE pony_retrieval_migrations SET version=version+0.5 WHERE version=?", version)
      assertEquals(RetrievalTables.transferLayout(c), Unsupported)
      c.rollback(wholeVersions)
      install(List(ann))
      assert(RetrievalTables.transferLayout(c).isInstanceOf[Installed])
      Jdbc.exec(c, s"SET LOCAL search_path TO $schema,public")
      DirectAnnMigration(c)
      Jdbc.exec(c, s"SET LOCAL search_path TO $schema")
      assert(RetrievalTables.transferLayout(c).isInstanceOf[Installed])
      Jdbc.exec(c, "INSERT INTO pony_retrieval_migrations(version,digest) VALUES(?,?)", Int.MaxValue, "foreign")
      assertEquals(RetrievalTables.transferLayout(c), Unsupported)
      Jdbc.exec(c, "DELETE FROM pony_retrieval_migrations WHERE version=?", Int.MaxValue)
      Jdbc.exec(c, "ALTER TABLE " + ManifestAnn.Entries + " RENAME TO hidden_ann_entries")
      assertEquals(RetrievalTables.transferLayout(c), Unsupported)
      Jdbc.exec(c, s"DROP SCHEMA $schema CASCADE")
    }
  }

  test("profiled initialization recognizes the converted inventory and repeats without building a chunk graph") {
    DirectAnnFixture.withPredecessor { s =>
      import Jdbc.*
      import RetrievalTables.TransferLayout.Installed
      val index=s.reader(DirectAnnFixture.Mixed.namespace,DirectAnnFixture.Mixed.profile,SemanticScan.Exact)
      def read(c: Connection) = {
        exec(c,s"SET LOCAL search_path TO ${s.schema}")
        (RetrievalTables.transferLayout(c),rows(c,"SELECT version,digest FROM pony_retrieval_migrations ORDER BY version")(r => r.getInt(1)->r.getString(2)))
      }
      val before=s.tx(read)
      s.tx(index.initialize)
      val installed=s.tx(read)
      assertEquals(installed._2.dropRight(1),before._2)
      assertEquals((before._1,installed._1) match {
        case (Installed(a),Installed(b)) => Some(b.tables--a.tables)
        case _ => None
      },Some(Set(DirectAnnMutation.FenceTable)))
      s.tx(index.initialize)
      assertEquals(s.tx(read),installed)
      s.tx { c =>
        val indexes=rows(c,"""SELECT am.amname,pg_get_indexdef(i.indexrelid,1,false),pg_get_indexdef(i.indexrelid,2,false)
          FROM pg_index i JOIN pg_class ix ON ix.oid=i.indexrelid JOIN pg_am am ON am.oid=ix.relam
          WHERE i.indrelid='pony_retrieval_chunks'::regclass AND i.indisvalid""")(r => (r.getString(1),r.getString(2),r.getString(3)))
        assert(!indexes.exists(_._1=="hnsw"))
        assert(indexes.contains(("btree","namespace",ManifestAnn.EntryId)))
      }
    }
  }

  test("initialization refuses an unrecognized predecessor check without recording the conversion") {
    DirectAnnFixture.withPredecessor { s =>
      import Jdbc.*
      val index=s.reader(DirectAnnFixture.Mixed.namespace,DirectAnnFixture.Mixed.profile,SemanticScan.Exact)
      s.tx(c => exec(c,"ALTER TABLE pony_retrieval_chunks DROP CONSTRAINT pony_retrieval_chunks_check"))
      def layout=s.tx { c => exec(c,s"SET LOCAL search_path TO ${s.schema}"); RetrievalTables.transferLayout(c) }
      val before=layout
      assertEquals(intercept[ponygirls.retrieval.RetrievalError](s.tx(index.initialize)).code,"config")
      assertEquals(layout,before)
    }
  }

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

  test("a populated converted layout refuses a mismatched digest or fence relation kind") {
    import Jdbc.*
    import RetrievalTables.TransferLayout.*
    DirectAnnFixture.withPredecessor { s =>
      s.plantMixed(); s.upgrade()
      val fence=DirectAnnMutation.FenceTable
      s.tx { c =>
        val prior=SchemaSnapshot.read(c,Set(DirectAnnFixture.Mixed.namespace,DirectAnnFixture.Mixed.other))
        val boundary=c.setSavepoint()
        exec(c,s"ALTER TABLE $fence RENAME TO displaced_fence")
        exec(c,s"CREATE VIEW $fence AS SELECT * FROM displaced_fence")
        assertEquals(RetrievalTables.transferLayout(c),Unsupported)
        c.rollback(boundary)
        val (version,sql)=DirectAnnMigration.step
        exec(c,"UPDATE pony_retrieval_migrations SET digest=? WHERE version=?",RetrievalChecks.hash(sql+sql),version)
        assertEquals(RetrievalTables.transferLayout(c),Unsupported)
        assertEquals(intercept[ponygirls.retrieval.RetrievalError](DirectAnnMigration(c)).code,"config")
        c.rollback(boundary)
        assertEquals(SchemaSnapshot.read(c,Set(DirectAnnFixture.Mixed.namespace,DirectAnnFixture.Mixed.other)),prior)
        assert(RetrievalTables.transferLayout(c).isInstanceOf[Installed])
      }
    }
  }
}
