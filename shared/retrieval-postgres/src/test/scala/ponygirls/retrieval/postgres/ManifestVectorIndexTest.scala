package ponygirls.retrieval.postgres

import java.lang.reflect.{InvocationTargetException,Proxy}
import java.sql.Connection
import java.util.UUID
import ponygirls.auth.{IndexingChoice,IndexingPreferenceSql}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{field,profile,provenance,vector}
import ponygirls.retrieval.lexical.LexicalRule

private[postgres] object RankCompletionTrace {
  def connection(c: Connection)(sql: String => Unit): Connection = connection(c,identity)(sql)

  def connection(c: Connection,rewrite: String => String)(sql: String => Unit): Connection =
    Proxy.newProxyInstance(getClass.getClassLoader,Array(classOf[Connection]),(_,method,args) => {
      val parameters=Option(args).getOrElse(Array.empty[Object])
      if(method.getName=="prepareStatement") {
        val original=parameters.head.asInstanceOf[String]
        sql(original)
        parameters(0)=rewrite(original)
      }
      try method.invoke(c,parameters*) catch { case e: InvocationTargetException => throw e.getCause }
    }).asInstanceOf[Connection]

  def phase(sql: String): String = {
    if(sql.contains(" AS slots FROM")) "count"
    else if(sql.contains("SELECT logical.publication")) "ann"
    else if(sql.contains("coverage AS (")) "integrity"
    else if(sql.contains("vector_universe AS MATERIALIZED")) "exact"
    else if(sql.contains("nearest AS MATERIALIZED")) "finish"
    else "other"
  }
}

class ManifestVectorIndexTest extends munit.FunSuite {
  import Jdbc.*
  import ManifestRankAdmissionFixture.*

  private val window=2
  private val mode=ManifestMode.Vectors(profile,ManifestVectorForm.Float32)
  private val reader="reader"
  private val group="shared"
  private val description=header.copy(attributes=attributes("active"))
  private def fixture(run: (Connection,String,PostgresRetrieval,PostgresRetrieval) => Unit): Unit = PostgresBackend.tx { c =>
    val schema="rank_completion_"+UUID.randomUUID().toString.replace("-","")
    exec(c,"CREATE EXTENSION IF NOT EXISTS vector")
    exec(c,s"CREATE SCHEMA $schema")
    exec(c,s"SET LOCAL search_path TO $schema,public")
    val exact=index("completion",profile,window)
    val approx=PostgresRetrieval.manifest(exact.namespace,Some(profile),window,Some(service -> policy),ManifestRankScan.Approximate)
    exact.initialize(c)
    assert(one(c,"SELECT to_regclass('pony_retrieval_mf_hnsw_3') IS NULL")(_.getBoolean(1)).contains(true))
    exec(c,ManifestVectorIndex.createSql(profile.space.dimensions))
    try run(c,schema,exact,approx)
    finally {
      c.rollback()
      exec(c,s"DROP SCHEMA IF EXISTS $schema CASCADE")
    }
  }
  private def row(id: String,text: String,v: List[Double]) = InputChunk(id,text,provenance) -> Some(v)
  private def publish(u: RetrievalUnit,id: String,owner: String,rows: Vector[(InputChunk,Option[List[Double]])]): ManifestPin =
    install(u,id,"whole",owner,description,mode,rows,Vector(pieces(0,rows)),None)

  test("ANN cuts admitted current logical pieces, including multiple installs reached from one origin") {
    fixture { (c,schema,exact,approx) =>
      val retained=row("kept","blocked",List(1d,0.2,0d))
      val discarded=row("clipped","different",vector)
      val admissibleWord=row("word","copper",List(0d,1d,0d))
      val (carried,other)=unit(c,exact) { u =>
        List(reader,"denied").foreach { account =>
          u.setAdmissionEnabled(account,true)
          u.setAdmissionMembership(account,group,true)
        }
        val first=publish(u,"a",reader,Vector(discarded,retained))
        val carried=install(u,"a","carried",reader,description,mode,Vector(retained),Vector(StagePart.Carried(0,1,1)),Some(first))
        val other=publish(u,"b",reader,Vector(retained))
        publish(u,"hidden","not-a-member",Vector(discarded))
        publish(u,"denied","denied",Vector(discarded))
        publish(u,"incompatible",reader,Vector(discarded))
        publish(u,"word",reader,Vector(admissibleWord))
        (carried,other)
      }
      // Manifest publication writes use READ COMMITTED; the rank's own writes below use its pinned view.
      c.commit()
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      exec(c,s"SET LOCAL search_path TO $schema,public")
      // T4 carry is normally source-local. Deliberately alias the second install's identical sealed payload to
      // the carried origin as an adversarial join fixture; both current (pin,ordinal)s must survive the cut.
      assertEquals(exec(c,"""UPDATE pony_retrieval_mf_ranges r SET part=c.part,part_first=c.part_first
        FROM pony_retrieval_mf_ranges c WHERE r.namespace=c.namespace AND r.token=? AND c.token=?""",other.id,carried.id),1)
      assertEquals(exec(c,"UPDATE pony_retrieval_mf_heads SET space=? WHERE namespace=? AND source_id=?",
        "other-space",key(exact.namespace),key("incompatible")),1)
      IndexingPreferenceSql.store(c,service,policy).setChoice("denied",IndexingChoice.Disable)
      val r=request(reader)
      var phases=Vector.empty[String]
      val observed=RankCompletionTrace.connection(c) { sql =>
        if(sql.startsWith("DECLARE ")) phases :+= RankCompletionTrace.phase(sql)
      }
      val ann=approx.rank(observed,r,Some(vector))
      assertEquals(ann,exact.rank(c,r,Some(vector)))
      assertEquals(ann.refs.map(ref => (ref.source,ref.publication,ref.ordinal,ref.chunkId)),
        List(("a",Some(carried.id),0,"kept"),("b",Some(other.id),0,"kept")))
      assertEquals(phases,Vector("ann","integrity","finish"))
      val veto=Vector(LexicalRule.compileTerm(Vector("blocked")))
      val excluded=approx.rank(c,r.copy(excluded=veto),Some(vector))
      assertEquals(excluded.legRows,Some(2L))
      assertEquals(excluded.refs,Nil)
      val hybrid=r.copy(mode=RetrievalMode.Hybrid,plan=Some(LexicalRule.compileWeb("copper")),excluded=veto)
      val fused=approx.rank(c,hybrid,Some(vector))
      assertEquals(fused.legRows,Some(2L))
      assertEquals(fused.refs.map(ref => (ref.source,ref.matched,ref.distance)),List(("word",true,Some(1d))))
      assertEquals(fused,exact.rank(c,hybrid,Some(vector)))

      phases=Vector.empty
      val filtered=r.copy(scope=r.scope.copy(filters=Vector(AttributeFilter.Equal(field,AttributeValue("active")))))
      assertEquals(approx.rank(observed,filtered,Some(vector)),ann)
      assertEquals(phases,Vector("count","exact"))
      phases=Vector.empty
      val among=filtered.copy(scope=filtered.scope.copy(among=Some(SourceIds.of(Set("word")))))
      assertEquals(approx.rank(observed,among,Some(vector)).refs.map(_.source),List("word"))
      assertEquals(phases,Vector("exact"))

      // The window remains full even though a farther, otherwise admissible piece has a bad dimension.
      assertEquals(exec(c,"UPDATE pony_retrieval_mf_pieces SET embedding='[1]'::vector WHERE namespace=? AND chunk_id=?",
        key(exact.namespace),key("word")),1)
      phases=Vector.empty
      assertEquals(intercept[RetrievalError](approx.rank(observed,r,Some(vector))).reason,Some(UnavailableReason.Incomplete))
      assertEquals(phases,Vector("ann","integrity"))
    }
  }

  test("READ COMMITTED refuses opted-in ANN rather than falling back, while exact rank is unchanged") {
    fixture { (c,_,exact,approx) =>
      unit(c,exact) { u =>
        u.setAdmissionEnabled(reader,true)
        publish(u,"current",reader,Vector(row("one","copper",vector)))
      }
      val r=request(reader)
      val refused=intercept[RetrievalError](approx.rank(c,r,Some(vector)))
      assertEquals(refused.code,"config")
      assert(refused.getMessage.contains("READ COMMITTED"))
      val expected=exact.rank(c,r,Some(vector))
      assertEquals(expected.refs.map(_.source),List("current"))
      assertEquals(approx.rank(c,r.copy(scope=r.scope.copy(among=Some(SourceIds.of(Set("current"))))),Some(vector)),expected)
    }
  }
}
