package chronicle

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import distage.ModuleDef
import java.nio.file.Files
import java.util.UUID
import ponygirls.auth.Secrets
import ponygirls.dev.LocalSettings
import scala.concurrent.duration.*

private[chronicle] final class DevelopmentIndex(val services: RuntimeServices, val archive: SessionArchive, val reads: SessionReads,
    val search: SearchIndex, val annotator: ProblemPassageAnnotator, val embedder: Embedder)

final class DevelopmentTest extends munit.FunSuite {
  private val owner = "developer"

  // Use the launcher's graph, but run a worker iteration synchronously instead of polling a live server.
  private def exercise(run: DevelopmentIndex => IO[Unit]): Unit = {
    val archive = for {
      home <- Resource.make(IO.blocking(Files.createTempDirectory("chronicle-dev-")))(dir => IO.blocking(Files.delete(dir)))
      settings = new LocalSettings(8448, home, Secrets.generate())
      graph <- new Development().graph(settings, _ => ())
      (_, module, activation) = graph
      root = module ++ new ModuleDef { make[DevelopmentIndex] }
      index <- ChronicleInjector().produceGet[DevelopmentIndex](root, activation).toCats[IO]
      _ <- Resource.eval(Main.start(index.services.lifecycle, index.services.declaration, _ => (), StoreUnits.Repeats.production))
    } yield index
    archive.use(run).timeout(30.seconds).unsafeRunSync()
  }

  private def snapshot(text: String): IngestRequest = {
    val id = UUID.randomUUID().toString
    val raw = s"""{"type":"session","id":"$id","version":3}
{"type":"message","id":"u","parentId":null,"message":{"role":"user","content":[{"type":"text","text":"$text"}]}}
"""
    IngestRequest(UUID.randomUUID(), SourceIdentity(UUID.randomUUID().toString, "native", SourceFormat.Pi, id, None), 0,
      Wire.hash(raw), Completion.Quiescent, false, Metadata("fixture", None, None, None, None, None, "pi", None, None, None, Nil),
      List(Message("u", None, "user", text, None, 1)), List(RawFile("session.jsonl", Wire.hash(raw), raw)))
  }

  test("the developer worker publishes complete Unicode source and query embeddings rank the matching session first") {
    exercise { index =>
      val query = "cobalt"
      val text = "🌐" * 600 + " " + query
      val request = SearchQuery(query, SearchMode.Semantic, SearchFilter(None, None, None, None, Nil), 10, 0)
      for {
        _ <- IO.blocking(index.archive.ingest(owner, snapshot("lavender")))
        _ <- index.services.worker.once
        saved <- IO.blocking(index.archive.ingest(owner, snapshot(text)))
        _ <- index.services.worker.once
        published <- IO.blocking(index.reads.readSession(owner, saved.sessionId, None))
        vector <- index.embedder.query(owner, query)
        result <- IO.blocking(index.search.search(owner, request, Some(vector)))
      } yield {
        assertEquals(published.chunks.map(_.text).mkString, text)
        assertEquals(result.hits.size, 2)
        assertEquals(result.hits.head.session.id, saved.sessionId)
        assert(result.hits.head.score > result.hits.last.score)
      }
    }
  }

  test("dispatch refusal stops annotation, document and query embedding; a rejected batch spends no authorization") {
    exercise { index =>
      val window = ProblemPassages.Source(snapshot("source").messages).next(ProblemPassages.SourceCursor.start).get
      val denied = DomainError("forbidden", "expired grant")
      val refuse = IO.raiseError[Unit](denied)
      for {
        annotation <- index.annotator.annotateGuarded(owner, window, None, refuse).attempt
        documents <- index.embedder.documentsGuarded(owner, List("source"), refuse).attempt
        query <- index.embedder.queryGuarded(owner, "source", refuse).attempt
        empty <- index.embedder.documentsGuarded(owner, Nil, refuse).attempt
      } yield {
        assert(annotation.left.exists(_ eq denied))
        assert(documents.left.exists(_ eq denied))
        assert(query.left.exists(_ eq denied))
        assert(empty.left.exists { case DomainError("invalid", _) => true; case _ => false })
      }
    }
  }
}
