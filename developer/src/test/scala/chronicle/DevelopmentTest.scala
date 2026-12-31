package chronicle

import cats.effect.{IO, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import distage.ModuleDef
import java.nio.file.{Files, Path}
import java.util.UUID
import org.http4s.{Method, Request, Status, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import ponygirls.auth.Secrets
import ponygirls.dev.LocalSettings
import ponygirls.wire.Ueba
import scala.concurrent.duration.*

private[chronicle] final class DevelopmentIndex(val services: RuntimeServices, val archive: SessionArchive, val reads: SessionReads,
    val search: SearchIndex, val annotator: ProblemPassageAnnotator, val embedder: Embedder)

final class DevelopmentTest extends munit.FunSuite {
  private val owner = "developer"

  // Use the launcher's graph, but run a worker iteration synchronously instead of polling a live server.
  private def exercise(run: DevelopmentIndex => IO[Unit]): Unit = exerciseIn(identity)((_, index) => run(index))

  private def exerciseIn(location: Path => Path)(run: (LocalSettings, DevelopmentIndex) => IO[Unit]): Unit = {
    val archive = for {
      home <- Resource.make(IO.blocking(Files.createTempDirectory("chronicle-dev-")))(dir => IO.blocking(Files.delete(dir)))
      settings = new LocalSettings(8448, location(home), Secrets.generate())
      graph <- new Development().graph(settings, _ => ())
      (_, module, activation) = graph
      root = module ++ new ModuleDef { make[DevelopmentIndex] }
      index <- ChronicleInjector().produceGet[DevelopmentIndex](root, activation).toCats[IO]
      _ <- Resource.eval(Main.start(index.services.lifecycle, index.services.declaration, _ => (), StoreUnits.Repeats.production))
    } yield (settings, index)
    archive.use(run.tupled).timeout(30.seconds).unsafeRunSync()
  }

  test("the developer can sign in only with the supplied password without a credential directory") {
    exerciseIn(_.resolve("absent")) { (settings, index) =>
      val http = index.services.http
      http.accountPlane.use { plane => WebSocketBuilder2[IO].flatMap { ws =>
        val routes = http.routes(ws, plane).orNotFound
        def login(password: String): IO[Status] = {
          val body = Ueba.encode(LoginRequest.codecUeba, LoginRequest(owner, password))
          routes.run(Request[IO](Method.POST, Uri.unsafeFromString(settings.origin + "/api/login"))
            .withEntity(body).putHeaders("Origin" -> settings.origin, "Accept" -> Ueba.MediaType, "Content-Type" -> Ueba.MediaType)).map(_.status)
        }
        for {
          wrong <- login("not-the-password")
          correct <- login(settings.secret)
          absent <- IO.blocking(Files.notExists(settings.home))
        } yield {
          assertEquals(wrong, Status.Unauthorized)
          assertEquals(correct, Status.Ok)
          assert(absent)
        }
      }}
    }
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
