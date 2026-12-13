package ponygirls.retrieval.clickhouse

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import java.time.Instant
import ponygirls.auth.{IndexingChoice, IndexingPolicy}
import ponygirls.clickhouse.{ClickHouseEngine, Engines, ServerSuite, Wire, WireAnswer, WireRequest}
import ponygirls.retrieval.*
import ponygirls.retrieval.contract.{ControlledFixtures, IndexUnderTest}

final class ClickHouseReadBoundsSuite extends ServerSuite {
  import ControlledFixtures.{profile, provenance, query, source}

  store.test("a second view that saw the marker in a dropped attempt binds the first surviving projection") { db =>
    val index = new ClickHouseRetrieval("scope", None, 1, None)
    run(Engines.engine(db, Engines.Units).evalTap(_.createTables(index.tables)).use { engine =>
      engine.write { view =>
        val (first, second) = (index.on(view), index.on(view))
        intercept[NoSuchElementException](view.attempt {
          first.put(source("A", "alpha", Set("reader")))
          assert(second.visible(query(RetrievalMode.Lexical), "A"))
          throw new NoSuchElementException
        })
        second.put(source("B", "alpha", Set("reader")))
      } *> index.units(engine).read(_.search(query(RetrievalMode.Lexical), None)).map(p => assertEquals(p.hits.map(_.id), List("B")))
    })
  }

  for (park <- List(false, true)) store.test(s"500 escaped chunk rows larger than a wire answer are claimed whole (parked promotion: $park)") { db =>
    val policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
    val index = new ClickHouseRetrieval("escaped", Some(profile), 1, Some(TestPreferences.rows(policy)))
    val most = 4L * 1024 * 1024
    val body = "\u0000" * 1000
    val jumbo = InputChunk.withSegments("jumbo", body * 2000, provenance, Vector("independent segment"))
    val chunks = List.tabulate(500)(n => if (n == 232) jumbo else InputChunk(s"c$n", body, provenance))
    assert((chunks.size - 1) * body.length * 2L * 6 > most) // body and [body], each NUL as \\u0000 in JSONEachRow
    val projected = source("head", "", Set("reader")).copy(chunks = chunks, owners = Set("owner"))
    run(ClickHouseEngine.resource(Engines.config(db, Engines.Units).copy(maxAnswerBytes = most)).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val store = new IndexUnderTest(index.units(engine))
      def choose(choice: IndexingChoice) = engine.write(TestPreferences.choose(_, policy, "owner", choice)).unsafeRunSync()
      if (park) choose(IndexingChoice.Disable)
      store.put(projected)
      if (park) { choose(IndexingChoice.Enable); store.put(projected) }
      assertEquals(store.unit(_.claim(60, Instant.now())).map(_.chunks), Some(chunks))
      assertEquals(store.search(query(RetrievalMode.Lexical).copy(text = "independent")).hits.map(h => h.chunk.id -> h.score), List("jumbo" -> 1.0))
      assertEquals(db.rows(s"SELECT count() AS n FROM ${Names.Chunks.name}").head.whole("n"), chunks.size.toLong)
    } })
  }

  store.test("an oversized escapable body is refused before serializing the candidates") { db =>
    val index = new ClickHouseRetrieval("oversized", None, 1, None)
    val inner = db.wire()
    val limited = new Wire {
      def send(request: WireRequest): WireAnswer = {
        val page = request.query.contains("param_snapshot_kind_0" -> Names.Source)
        inner.send(if (page) request.copy(query = request.query :+ ("max_memory_usage" -> (128L * 1024 * 1024).toString)) else request)
      }
    }
    run(Engines.over(db, Engines.Units, limited).evalTap(_.createTables(index.tables)).use { engine => IO.blocking {
      val store = new IndexUnderTest(index.units(engine))
      val large = InputChunk.withSegments("large", "\u0000" * (20 * 1024 * 1024), provenance, Vector("alpha"))
      store.put(source("large", "", Set("reader")).copy(chunks = List(large)))
      assertEquals(intercept[RetrievalError](store.search(query(RetrievalMode.Lexical))).code, "unavailable")
    } })
  }
}
