package ponygirls.retrieval.postgres

import java.sql.{Connection,DriverManager}
import java.util.UUID
import scala.util.Using
import ponygirls.retrieval.RetrievalError
import ponygirls.retrieval.contract.ControlledFixtures.profile

class ManifestAnnIndexTest extends munit.FunSuite {
  import Jdbc.*
  import ManifestAnnIndex.{State,createSql,name,relation,state}

  private val dimensions=profile.space.dimensions
  private val indexName=name(dimensions)

  private def fixture(run: (Connection,String) => Unit): Unit = PostgresBackend.tx { c =>
    val schema="manifest_ann_index_"+UUID.randomUUID().toString.replace("-","")
    exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
    exec(c,s"CREATE SCHEMA $schema")
    exec(c,s"SET LOCAL search_path TO $schema,public")
    PostgresRetrieval.migrate(c)
    try run(c,schema)
    finally {
      c.rollback()
      exec(c,s"DROP SCHEMA IF EXISTS $schema CASCADE")
    }
  }
  private def refuse(c: Connection): Unit = {
    assertEquals(intercept[RetrievalError](ManifestAnnIndex.requireReady(c,dimensions)).code,"config")
  }

  test("the legacy pieces index cannot ready the entries; a same-named index on pieces is foreign") {
    fixture { (c,_) =>
      exec(c,ManifestVectorIndex.createSql(dimensions))
      assertEquals(state(c,dimensions),State.Absent)
      refuse(c)
      exec(c,s"ALTER INDEX ${ManifestVectorIndex.name(dimensions)} RENAME TO $indexName")
      assertEquals(state(c,dimensions),State.Foreign)
      refuse(c)
    }
  }

  private val foreign=List(
    "method" -> s"CREATE INDEX $indexName ON $relation (id)",
    "operator class" -> s"CREATE INDEX $indexName ON $relation USING hnsw ((l2_normalize(embedding)::halfvec($dimensions)) halfvec_l2_ops) WHERE vector_dims(embedding)=$dimensions",
    "expression" -> s"CREATE INDEX $indexName ON $relation USING hnsw ((embedding::halfvec($dimensions)) halfvec_cosine_ops) WHERE vector_dims(embedding)=$dimensions",
    "predicate" -> s"CREATE INDEX $indexName ON $relation USING hnsw ((l2_normalize(embedding)::halfvec($dimensions)) halfvec_cosine_ops) WHERE vector_dims(embedding)=${dimensions+1}"
  )
  for((label,ddl) <- foreign) test(s"an entries index with a foreign $label does not ready the reader") {
    fixture { (c,_) =>
      exec(c,ddl)
      assertEquals(state(c,dimensions),State.Foreign)
      refuse(c)
    }
  }

  for(flag <- List("indisvalid","indisready","indislive")) test(s"an entries index with $flag cleared is invalid") {
    fixture { (c,_) =>
      exec(c,createSql(dimensions))
      assertEquals(state(c,dimensions),State.Ready)
      assertEquals(exec(c,s"UPDATE pg_index SET $flag=false WHERE indexrelid=to_regclass(?)",indexName),1)
      assertEquals(state(c,dimensions),State.Invalid)
      refuse(c)
    }
  }

  test("concurrent build cannot repair an invalid index; drop and rebuild in the entries' own schema can") {
    fixture { (c,schema) =>
      val shadow=s"${schema}_shadow"
      exec(c,s"CREATE SCHEMA $shadow")
      exec(c,s"CREATE TABLE $shadow.other_table(id bigint)")
      exec(c,s"CREATE INDEX $indexName ON $shadow.other_table(id)")
      exec(c,createSql(dimensions))
      assertEquals(exec(c,"UPDATE pg_index SET indisvalid=false WHERE indexrelid=to_regclass(?)",indexName),1)
      exec(c,s"INSERT INTO $relation(namespace,profile,space,digest,embedding) VALUES('ns','profile','space',sha256('x'::bytea),'[1,0,0]')")
      c.commit()
      c.setAutoCommit(true)
      try {
        exec(c,s"SET search_path TO $shadow,$schema,public")
        exec(c,ManifestAnnIndex.buildSql(dimensions))
        assertEquals(state(c,dimensions),State.Invalid)
        exec(c,ManifestAnnIndex.dropSql(c,dimensions))
        assertEquals(state(c,dimensions),State.Absent)
        assert(one(c,"SELECT to_regclass(?) IS NOT NULL",s"$shadow.$indexName")(_.getBoolean(1)).contains(true))
        exec(c,ManifestAnnIndex.buildSql(dimensions))
        exec(c,ManifestAnnIndex.analyzeSql)
        assertEquals(state(c,dimensions),State.Ready)
        ManifestAnnIndex.requireReady(c,dimensions)
        assertEquals(one(c,"SELECT reltuples FROM pg_class WHERE oid=to_regclass(?)",relation)(_.getDouble(1)),Some(1d))
      } finally {
        exec(c,s"DROP SCHEMA $shadow CASCADE")
        c.setAutoCommit(false)
      }
    }
  }

  test("a catalog row newer than the pinned xmin is pending until the old transactions end") {
    fixture { (c,schema) =>
      exec(c,createSql(dimensions))
      c.commit()
      def begin(): Unit = {
        c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
        exec(c,s"SET LOCAL search_path TO $schema,public")
      }
      Using.resource(DriverManager.getConnection(PostgresBackend.url,"postgres","")) { holder =>
        holder.setAutoCommit(false)
        exec(holder,"SELECT pg_current_xact_id()")
        PostgresBackend.tx { flagger =>
          assertEquals(exec(flagger,"UPDATE pg_index SET indcheckxmin=true WHERE indexrelid=to_regclass(?)",s"$schema.$indexName"),1)
        }
        begin()
        assertEquals(state(c,dimensions),State.Pending)
        refuse(c)
        c.rollback()
        holder.rollback()
      }
      begin()
      assertEquals(state(c,dimensions),State.Ready)
      ManifestAnnIndex.requireReady(c,dimensions)
    }
  }
}
