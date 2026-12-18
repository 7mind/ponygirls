package ponygirls.retrieval

import cats.effect.{Deferred, IO, Ref, Resource}
import cats.syntax.all.*
import com.comcast.ip4s.{Host, Port}
import distage.{Activation, ModuleDef}
import izumi.distage.testkit.model.TestConfig
import ponygirls.testkit.{BackendSpec, CatsFixture}
import distage.StandardAxis.World
import io.circe.Json
import java.nio.file.Files
import org.http4s.{HttpApp, Response, Status}
import org.http4s.ember.server.EmberServerBuilder
import ponygirls.runtime.CatsIOInjector
import scala.concurrent.duration.*

abstract class DeclaredEmbeddingContract extends BackendSpec {
  protected val dimensions = 8
  protected val limits = EmbeddingRequestLimits(5.seconds, 2, 16, 160)
  protected def inputs: Resource[IO, ModuleDef]
  protected def world: World.AxisChoiceDef

  override protected def config: TestConfig = {
    val base = super.config
    val selected = base.activation ++ Activation(World -> world)
    base.copy(activation = selected, moduleOverrides = base.moduleOverrides ++ new ModuleDef {
      make[Resource[IO, EmbeddingService]].from { () => inputs.flatMap { module =>
        CatsIOInjector().produceGet[EmbeddingService](DeclaredEmbeddings ++ module, selected).toCats[IO]
      }}
    })
  }

  private def binding(name: String)(body: EmbeddingService => IO[Unit]): Unit = name in {
    (service: Resource[IO, EmbeddingService], fixture: CatsFixture) => fixture.run(service.use(body).timeout(30.seconds))
  }

  private def check(name: String)(body: EmbeddingClient => IO[Unit]): Unit = binding(name) { provider =>
    provider.current.flatMap(m => provider.bind(m, verified = true).use { bound =>
      bound.client(1, 0, EmbeddingTelemetry.noop).flatMap(body)
    })
  }

  private def refusal[A](work: IO[A], code: String): IO[Unit] = work.attempt.map {
    case Left(error: RetrievalError) => assert(error.code == code)
    case Left(other) => throw other
    case Right(_) => fail(s"expected $code")
  }

  binding("the binding keeps its own declared identity and refuses another revision") { provider =>
    for {
      own <- provider.current
      other = own.copy(space = own.space.copy(revision = own.space.revision + "-other"))
      _ <- refusal(provider.bind(other, verified = true).use_, "model-identity")
      _ <- provider.bind(own, verified = false).use { binding => binding.state.map { state =>
        assert((binding.source, binding.manifest, state) == (ManifestSource.Declared, own, IdentityState.Declared))
      }}
    } yield ()
  }

  check("without prefixes a query agrees with its document; batches preserve input order and repeats") { client => for {
    a <- client.query("a")
    b <- client.query("b")
    empty <- client.query("")
    pair <- client.documents(List("b", "a"))
    repeated <- client.documents(List("a", "a"))
    _ <- IO {
      List(a, b, empty).foreach(Vectors.validate(_, dimensions))
      assert(a != b)
      assert(pair == List(b, a))
      assert(repeated == List(a, a))
    }
  } yield () }

  binding("the worker and query client use the bound space and expose only a published source") { provider =>
    import ponygirls.retrieval.contract.ControlledFixtures
    provider.current.flatMap { manifest =>
      provider.bind(manifest, verified = true).use { binding =>
        val profile = RetrievalProfile(binding.manifest.space, ControlledFixtures.profile.policy)
        val now = java.time.Instant.parse("2026-01-03T00:00:00Z")
        val store = RetrievalStore.memory(new MemoryRetrieval("dual", Some(profile), CandidatePolicy.candidatesPerLeg, None, new MemoryRetrieval.Rows, () => now))
        val query = ControlledFixtures.query(RetrievalMode.Semantic)
        for {
          documents <- binding.client(1, 0, EmbeddingTelemetry.noop)
          queries <- binding.client(1, 0, EmbeddingTelemetry.noop)
          worker = new IndexingWorker(store, documents, limits.maxBatch, 30, 1.second, IO.pure(now), _ => IO.unit)
          _ <- store.unit(_.put(ControlledFixtures.source("one", query.text, Set("reader"))))
          vector <- QueryVector(Some(queries), query.mode, query.text)
          before <- store.read(_.search(query, vector))
          worked <- worker.once
          after <- store.read(_.search(query, vector))
          _ <- IO {
            assert((before.hits, before.pending) == (Nil, 1L))
            assert(worked)
            assert((after.hits.map(_.id), after.pending) == (List("one"), 0L))
          }
        } yield ()
      }
    }
  }

  check("query vectors bypass a full client for lexical mode and hide its refusal for hybrid mode") { client => for {
    entered <- Deferred[IO, Unit]
    _ <- client.documents(List("a"), entered.complete(()).void *> IO.never).background.use { _ => for {
      _ <- entered.get
      skipped <- QueryVector(Some(client), RetrievalMode.Lexical, "b")
      denied <- QueryVector(Some(client), RetrievalMode.Hybrid, "b").attempt
      _ <- IO {
        assertEquals(skipped, None)
        assertEquals(denied, Left(RetrievalError.unavailable(UnavailableReason.EmbeddingFailed)))
      }
    } yield () }
    expected <- client.query("b")
    available <- QueryVector(Some(client), RetrievalMode.Hybrid, "b")
  } yield assertEquals(available, Some(expected)) }

  check("reject invalid inputs before admission and admit a valid batch only once") { client => for {
    calls <- Ref.of[IO, Int](0)
    admit = calls.update(_ + 1)
    _ <- List(Nil, List.fill(limits.maxBatch + 1)("b"), List("馬" * 6), List("\ud800"), List.fill(2)("\u0000" * 16))
      .traverse_(texts => refusal(client.documents(texts, admit), "invalid"))
    before <- calls.get
    result <- client.documents(List("a", "b"), admit)
    after <- calls.get
  } yield { assert((before, result.size, after) == (0, 2, 1)); () } }

  binding("a queued batch takes its grant at its turn and reports the original refusal, not a completion") { provider =>
    provider.current.flatMap(m => provider.bind(m, verified = true).use { bound => for {
      entered <- Deferred[IO, Unit]
      release <- Deferred[IO, Unit]
      waiting <- Deferred[IO, Unit]
      grant <- Ref.of[IO, Either[RetrievalError, Unit]](Right(()))
      revoked = RetrievalError("stale-claim", "withdrawn while waiting")
      queuedCount <- Ref.of[IO, Int](0)
      ends <- Ref.of[IO, List[EmbeddingCallEnd]](Nil)
      telemetry = new EmbeddingTelemetry {
        def call(purpose: EmbeddingPurpose): IO[EmbeddingCall] = IO.pure(new EmbeddingCall {
          def queued: IO[Unit] = queuedCount.updateAndGet(_ + 1).flatMap(n => IO.whenA(n == 2)(waiting.complete(()).void))
          def started: IO[Unit] = IO.unit
          def left: IO[Unit] = IO.unit
          def ended(end: EmbeddingCallEnd): IO[Unit] = ends.update(end :: _)
        })
      }
      client <- bound.client(1, 1, telemetry)
      refused <- client.documents(List("a", "馬"), entered.complete(()) *> release.get).background.use { first =>
        entered.get *> client.documents(List("b"), grant.get.flatMap(IO.fromEither)).attempt.background.use { second =>
          waiting.get *> grant.set(Left(revoked)) *> release.complete(()) *> first.flatMap(_.embedNever) *> second.flatMap(_.embedNever)
        }
      }
      reported <- ends.get
      _ <- IO {
        assert(refused.left.exists(_ eq revoked))
        assertEquals(reported.size, 2)
        assert(reported.contains(EmbeddingCallEnd.Completed(2, 4L, None)))
        assert(reported.contains(EmbeddingCallEnd.Failed(Some(revoked.code))))
      }
    } yield () })
  }

  check("a held document owns the only slot; cancellation and an admission refusal each return it") { client => for {
    entered <- Deferred[IO, Unit]
    _ <- client.documents(List("a"), entered.complete(()).void *> IO.never).background.use { _ =>
      entered.get *> refusal(client.query("b"), "model-busy")
    }
    denied = new IllegalStateException("admission denied")
    refused <- client.documents(List("a"), IO.raiseError(denied)).attempt
    next <- client.query("b")
    _ <- IO { assert(refused.left.toOption == Some(denied)); Vectors.validate(next, dimensions) }
  } yield () }
}

final class DummyDeclaredEmbeddingTest extends DeclaredEmbeddingContract {
  protected def world = World.Mock
  protected def inputs: Resource[IO, ModuleDef] = Resource.pure(new ModuleDef {
    make[DummyEmbeddingSettings].fromValue(DummyEmbeddingSettings(dimensions, limits))
  })
}

final class HttpDeclaredEmbeddingTest extends DeclaredEmbeddingContract {
  private val app: HttpApp[IO] = cats.data.Kleisli { request => request.as[String].map { raw =>
    val inputs = io.circe.parser.parse(raw).flatMap(_.hcursor.get[List[String]]("input")).fold(throw _, identity)
    val rows = inputs.zipWithIndex.reverse.map { (text, index) =>
      val column = if (text == "a") 0 else 1
      val vector = List.tabulate(dimensions)(i => Json.fromInt(if (i == column) 1 else 0))
      Json.obj("index" -> Json.fromInt(index), "embedding" -> Json.arr(vector*))
    }
    Response[IO](Status.Ok).withEntity(Json.obj("data" -> Json.arr(rows*)).noSpaces)
  }}

  protected def world = World.Real
  protected def inputs: Resource[IO, ModuleDef] = for {
    credential <- Resource.make(IO.blocking(Files.createTempFile("embedding-test-", ".empty")))(file => IO.blocking(Files.delete(file)))
    server <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withHttpApp(app).build
    endpoint = EmbeddingEndpoint(s"http://127.0.0.1:${server.address.getPort}/embeddings", "test", "v1", dimensions, true, "", "", "cosine",
      credential.toString, limits.deadline, 4096, limits.maxBatch, limits.maxInputBytes, limits.maxRequestBytes)
  } yield new ModuleDef { make[EmbeddingEndpoint].fromValue(endpoint) }
}
