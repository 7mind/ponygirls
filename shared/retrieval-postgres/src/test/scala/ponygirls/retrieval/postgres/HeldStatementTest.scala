package ponygirls.retrieval.postgres

import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.*
import java.sql.Connection
import java.time.Instant
import java.util.UUID

/** What the server holds of the adapter's statements, PostgreSQL only: the types of the parameters a vector is bound
  * to, and the text of the count that chooses the scan.
  *
  * The observation is `pg_prepared_statements` of the case's own session. The driver sends a statement's text by name
  * from the fifth execution of that text on a connection on (pgjdbc's `prepareThreshold`, 5 unless a connection sets
  * it, and the fixtures set nothing), each case has a connection of its own, and it executes a statement
  * [[Executions]] times: the session then holds exactly one statement of that text. The types the server gives its
  * parameters follow from what the driver declared and from the statement's text, at parse time; no plan and no
  * estimate takes part. */
class HeldStatementTest extends munit.FunSuite {
  import ControlledFixtures.*
  /** One more than the server plans with the values of a named statement before it may take a generic plan. */
  private val Executions = 6
  private val Page = "WITH wanted AS MATERIALIZED("
  private val Count = "WITH gate AS MATERIALIZED("
  private val Insert = "INSERT INTO pony_retrieval_accepted"
  private val CastToVector = """\$(\d+)::vector""".r
  private final case class Held(text: String,parameters: Vector[String]) {
    /** The types of the parameters the statement casts to a vector, in the order of its text. */
    def vectors: List[String] = CastToVector.findAllMatchIn(text).map(found => parameters(found.group(1).toInt-1)).toList
  }
  /** The one statement the session of `c` holds whose text begins with `beginning`. */
  private def held(c: Connection,beginning: String): Held = {
    val found=Jdbc.rows(c,"SELECT statement,parameter_types::text[] FROM pg_prepared_statements WHERE starts_with(statement,?)",beginning)(r => Held(r.getString(1),r.getArray(2).getArray.asInstanceOf[Array[String]].toVector))
    assertEquals(found.size,1,s"statements the session holds that begin with: $beginning")
    found.head
  }
  private def published(threshold: Int): PgFixture = {
    val f=new PgFixture(Some(profile),CandidatePolicy.candidatesPerLeg,threshold)
    List("first","second").foreach(id => f.store.put(source(id,"alpha",Set("reader"))))
    f.store.publishAll()
    f
  }
  private def asked(f: PgFixture,mode: RetrievalMode)(read: Connection => Unit): Unit = f.tx { c =>
    val pages=List.fill(Executions)(f.index.search(c,query(mode),Some(vector)))
    assertEquals(pages.map(_.hits.map(_.id).toSet),List.fill(Executions)(Set("first","second")))
    read(c)
  }

  for((scan,threshold) <- List("exact" -> PostgresCandidatePolicy.exactScanChunks,"approximate" -> 0); mode <- List(RetrievalMode.Semantic,RetrievalMode.Hybrid))
    test(s"the query vector of a $mode page by the $scan scan is a parameter of type vector") {
      val f=published(threshold)
      asked(f,mode) { c =>
        val page=held(c,Page)
        assertEquals(page.text.contains("l2_normalize(ch.embedding)::halfvec"),scan=="approximate")
        // Original-vector distances share a typed parameter. Only the halfvec retrieval order has another.
        assertEquals(page.vectors,if(scan=="approximate") List("vector","vector") else List("vector"))
      }
    }

  test("an accepted vector is a parameter of type vector") {
    val f=new PgFixture(Some(profile))
    f.store.put(source("first","alpha",Set("reader")).copy(chunks=List.tabulate(Executions)(i => InputChunk(s"chunk-$i",s"alpha $i",provenance))))
    f.tx { c =>
      val work=f.index.claim(c,60,Instant.now()).get
      f.index.accept(c,work,0,List.fill(Executions)(vector))
      assertEquals(held(c,Insert).vectors,List("vector"))
    }
  }

  test("the count that chooses the scan of an account-controlled index names no vector, and the approximate scan keeps the dimensions its index is built for") {
    val controlled=new PostgresRetrieval("controlled-"+UUID.randomUUID().toString,Some(profile),PostgresBackend.service,IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true),SemanticScan.Adaptive(0))
    PostgresBackend.tx(controlled.initialize)
    val store=new IndexUnderTest(PostgresBackend.store(controlled))
    store.put(source("first","alpha",Set("reader")).copy(owners=Set("owner")))
    store.publishAll()
    PostgresBackend.tx { c =>
      val pages=List.fill(Executions)(controlled.search(c,query(RetrievalMode.Semantic),Some(vector)))
      assertEquals(pages.map(_.hits.map(_.id)),List.fill(Executions)(List("first")))
      val count=held(c,Count).text
      assert(count.contains("SELECT count(*) FROM (SELECT 1 FROM pony_retrieval_chunks"),count)
      assert(!count.contains("embedding"),count)
      val page=held(c,Page).text
      assert(page.contains(s"vector_dims(ch.embedding)=${profile.space.dimensions} AND") && page.contains("l2_normalize(ch.embedding)::halfvec"),page)
    }
  }
}
