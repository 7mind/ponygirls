package ponygirls.retrieval.postgres

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import munit.FunSuite
import ponygirls.auth.{IndexingPolicy, IndexingPreferenceSql, IndexingService}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.ControlledFixtures.{profile, source}
import java.sql.Connection
import java.util.UUID

final class PostgresLexicalRebuildTest extends FunSuite {
  import Jdbc.*
  import LegacyCutoverCorpus.*
  import PostgresLexicalRebuild.{BatchRows, Progress}

  private def isolated[A](f: RetrievalTransactions => A): A = {
    val schema = "lexical_rehearsal_"+UUID.randomUUID().toString.replace("-", "")
    PostgresBackend.tx { c => exec(c,"CREATE EXTENSION IF NOT EXISTS vector"); exec(c,s"CREATE SCHEMA $schema") }
    val transactions = new RetrievalTransactions {
      def transaction[B](run: Connection => B): IO[B] = PostgresBackend.transactions.transaction { c =>
        exec(c,s"SET LOCAL search_path TO $schema,public")
        run(c)
      }
    }
    try f(transactions) finally PostgresBackend.tx(c => exec(c,s"DROP SCHEMA $schema CASCADE"))
  }

  test("a v5 namespace stays refused after a committed batch; resume restores lexical and hybrid search without changing replay state") {
    isolated { tx =>
      val index = new PostgresRetrieval("legacy-rehearsal",Some(profile),IndexingService.Manure,IndexingPolicy.defaults,SemanticScan.Exact)
      val namespace = index.namespace
      def db[A](f: Connection => A): A = tx.transaction(f).unsafeRunSync()
      def held = db(c => snapshot(c,namespace))
      def rebuild(report: Progress => IO[Unit]): Unit = PostgresLexicalRebuild.run(namespace,tx)(report).unsafeRunSync()
      def page(text: String, mode: RetrievalMode) = db(c => index.search(c,query(text,mode),Option.when(mode==RetrievalMode.Hybrid)(vector(profile))))
      db { c => layout(c); plant(c,namespace,profile); IndexingPreferenceSql.initialize(c) }
      val earlier = held
      db(PostgresRetrieval.migrate)
      assertEquals(intercept[RetrievalError](page("run",RetrievalMode.Lexical)).code,"config")
      val stop = new IllegalStateException("stop between transactions")
      assertEquals(intercept[IllegalStateException](rebuild { p => IO {
        assertEquals(p,Progress(BatchRows.toLong,Pending.chunks.size.toLong+3,false)); throw stop
      }}),stop)
      assertEquals(db(c => one(c,"SELECT count(*) FROM pony_retrieval_head_chunks WHERE lex_build IS NOT NULL")(_.getInt(1))),Some(BatchRows))
      assertEquals(intercept[RetrievalError](page("run",RetrievalMode.Lexical)).code,"config")
      assertEquals(intercept[RetrievalError](db(c => index.put(c,Indexed))).code,"config")
      assertEquals(held,earlier)
      val resumed = scala.collection.mutable.ListBuffer.empty[Progress]
      rebuild(p => IO { resumed += p; () })
      assertEquals(resumed.last,Progress(4,4,true))
      db(index.initialize)
      assertEquals(held,earlier)
      assertEquals(page("runs running run",RetrievalMode.Lexical).hits.map(h => h.id -> h.score),List("A" -> 2.0,"B" -> 1.0))
      assertEquals(page("\"red the fox\"",RetrievalMode.Lexical).hits.map(h => h.id -> h.score),List("C" -> 2.0))
      val hit = page("\"red the fox\"",RetrievalMode.Hybrid).hits.head
      assertEquals((hit.generation,hit.version,hit.chunk.text,hit.score),(Generation,"published-v1","red the fox",2d/61))
      assertEquals(page("runs running run",RetrievalMode.Hybrid).hits.map(_.score),List(1d/61))
      assertEquals(db(c => index.outstanding(c,List(Indexed,Pending))).projection,Set.empty[String])
      db(c => index.put(c,Indexed))
      assertEquals(held,earlier)
      val work = claim(profile)
      db { c =>
        index.requireCurrent(c,work)
        assertEquals(index.accepted(c,work,0,1),Some(List(vector(profile))))
        index.accept(c,work,0,List(vector(profile)))
      }
      assertEquals(held,earlier)
      rebuild(p => IO(assertEquals(p,Progress(0,0,true))))
      assertEquals(held,earlier)
    }
  }

  test("same-version replay refuses invalid UTF-16 even when UTF-8 replacement would match the original") {
    isolated { tx =>
      val index = new PostgresRetrieval("replay-unicode",None)
      tx.transaction(index.initialize).unsafeRunSync()
      def put(projection: SourceProjection): Unit = tx.transaction(c => index.put(c,projection)).unsafeRunSync()
      val broken = "\ud800"
      val where = ChunkProvenance("?",Some("?"),None,None)
      val original = InputChunk("?","?",where)
      val held = source("source","",Set("reader")).copy(chunks=List(original))
      put(held)
      for (chunk <- List(
        InputChunk(original.id,broken,where),
        original.copy(id=broken),
        original.copy(provenance=where.copy(field=broken)),
        original.copy(provenance=where.copy(pointer=Some(broken))))) {
        assertEquals(intercept[RetrievalError](put(held.copy(chunks=List(chunk)))).code,"invalid")
      }
      put(held)
    }
  }
}
