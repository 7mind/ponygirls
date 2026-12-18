package chronicle

import cats.effect.{Deferred, IO, Ref}
import cats.syntax.all.*
import chronicle.api.Message
import chronicle.plugins.ChroniclePlugin
import distage.{Activation, DIKey, Module, ModuleDef, PlannerInput}
import distage.StandardAxis.World
import io.circe.Json
import izumi.distage.model.exceptions.DIException
import izumi.distage.model.exceptions.planning.InjectorFailed
import izumi.distage.model.exceptions.runtime.ProvisioningException
import izumi.distage.model.plan.Roots
import izumi.distage.testkit.model.TestConfig
import java.time.Instant
import java.util.UUID
import org.http4s.HttpApp
import org.http4s.client.Client
import ponygirls.retrieval.{DummyEmbeddingSettings, EmbeddingRequestLimits, Vectors}
import ponygirls.storage.Store
import ponygirls.testkit.{BackendSpec, CatsFixture}
import scala.concurrent.duration.*

private[chronicle] final class ModelInputs(val module: Module)
private[chronicle] final class ModelClients(val annotator: ProblemPassageAnnotator, val embedder: Embedder,
    val mcp: McpTestModel, val telemetry: ModelTelemetry, val settings: Config)

abstract class ModelProvidersContract extends BackendSpec {
  protected def world: World.AxisChoiceDef
  protected def inputs: ModuleDef
  protected final val timing: Activation = Activation(ModelTelemetryTiming -> ModelTelemetryTiming.Manual)
  protected val owner = "a"
  protected val text = "🌐" * 600 + " cobalt"
  protected val window = ProblemPassages.Source(List(Message("u", None, "user", text, None, 0))).next(ProblemPassages.SourceCursor.start).get
  protected val tools = McpTestFixtures.definitions
  protected val messages = Vector(Json.obj("role" -> Json.fromString("user"), "content" -> Json.fromString("synthetic question")))

  protected def graph(settings: Config, client: Client[IO]): Module =
    Main.servingGraph(ChroniclePlugin, settings, client, ModelFixtures.declared(settings)) ++ new ModuleDef {
      include(ModelTelemetryTiming.controlled(Instant.EPOCH))
      make[ModelClients]
    }

  override protected def config: TestConfig = {
    val base = super.config
    val selected = base.activation ++ Store.activation(Store.Memory) ++ Activation(World -> world) ++ timing
    base.copy(activation = selected, moduleOverrides = base.moduleOverrides ++ inputs ++ new ModuleDef {
      make[Config].fromResource { (fixture: CatsFixture) =>
        fixture.managed(Fixtures.scopedConfig.map(_.copy(indexing = IndexingCapacity(1, 1, 2))))
      }
      make[ModelClients].fromResource { (scene: ModelInputs, fixture: CatsFixture) =>
        fixture.managed(ChronicleInjector().produceGet[ModelClients](scene.module, selected).toCats[IO])
      }
    })
  }

  protected def check(name: String)(run: ModelClients => IO[Unit]): Unit = name in {
    (models: ModelClients, fixture: CatsFixture) => fixture.run(run(models).timeout(30.seconds))
  }

  protected def refusal[A](work: => IO[A], code: String): IO[Unit] = IO.defer(work).attempt.map {
    case Left(error: DomainError) => assertEquals(error.code, code)
    case Left(error) => throw error
    case Right(_) => fail(s"expected $code")
  }

  "acquisition rejects a configuration revision different from the bound embedding identity" in {
    (scene: ModelInputs, models: ModelClients, active: Activation, fixture: CatsFixture) => fixture.run(IO.defer {
      val revision = UUID.randomUUID().toString
      val changed = models.settings.copy(embedding = models.settings.embedding.copy(revision = revision))
      val graph = scene.module.overriddenBy(new ModuleDef { make[Config].fromValue(changed) })
      ChronicleInjector().produceGet[Embedder](graph, active).use(_ => IO.unit).attempt.map {
        case Left(error: ProvisioningException) =>
          assert(error.getSuppressed.exists { case DomainError("internal", _) => true; case _ => false })
          assert(!error.getMessage.contains(revision))
        case Left(error) => throw error
        case Right(_) => fail("a stale binding was accepted under a new revision")
      }
    }.timeout(30.seconds))
  }

  protected def unsent(models: ModelClients)(requests: IO[Unit] => List[(String, IO[Unit])]): IO[Unit] = for {
    attempts <- Ref.of[IO, Int](0)
    deny = attempts.update(_ + 1) *> IO.raiseError[Unit](DomainError("forbidden", "expired grant"))
    cases = requests(deny)
    results <- cases.traverse(_._2.attempt)
    grants <- attempts.get
    usage <- models.telemetry.snapshot(owner)
  } yield {
    val codes = results.map {
      case Left(error: DomainError) => error.code
      case Left(error) => throw error
      case Right(_) => fail("invalid input reached the model")
    }
    val recorded = usage.samples.filter(s => s.inFlight != 0 || s.finishedCalls != 0).map(s => (s.purpose, s.inFlight, s.finishedCalls, s.failedCalls))
    assertEquals((codes, grants, recorded), (cases.map(_._1), 0, Nil))
  }

  check("invalid embedding and MCP inputs consume neither dispatch grants nor model calls") { models =>
    val oversized = Json.fromString("x" * McpRunLimits.maximumRequestBytes)
    unsent(models) { deny => List(
      "invalid" -> IO.defer(models.embedder.documentsGuarded(owner, Nil, deny)).void,
      "invalid" -> IO.defer(models.embedder.queryGuarded(owner, "x" * 32769, deny)).void,
      "mcp-context-limit" -> models.mcp.complete(owner, oversized, tools, Set.empty).void,
      "mcp-context-limit" -> models.mcp.completeGuarded(owner, oversized, tools, Set.empty, deny).void
    ) }
  }

  check("a multi-fragment Unicode window yields complete source and a vector per piece in the declared space") { models =>
    val state = ProblemPassages.State.start(UUID.randomUUID(), UUID.randomUUID())
    for {
      grants <- Ref.of[IO, Int](0)
      grant = grants.update(_ + 1)
      decision <- models.annotator.annotateGuarded(owner, window, None, grant)
      pieces = ProblemPassages.accept(state, window, decision).pieces.map(_.chunk.text).toList
      vectors <- models.embedder.documentsGuarded(owner, pieces, grant)
      query <- models.embedder.queryGuarded(owner, pieces.head, grant)
      authorized <- grants.get
      usage <- models.telemetry.snapshot(owner)
      other <- models.telemetry.snapshot("b")
    } yield {
      assertEquals(pieces.mkString, text)
      assertEquals(vectors.size, pieces.size)
      vectors.foreach(Vectors.validate(_, models.settings.embedding.dimensions))
      assertEquals(query, vectors.head)
      assertEquals(authorized, 3)
      assert(other.samples.forall(sample => sample.finishedCalls == 0 && sample.inFlight == 0))
      List(ModelWorkload.IndexAnnotation, ModelWorkload.IndexEmbedding, ModelWorkload.QueryEmbedding).foreach { purpose =>
        val sample = usage.samples.find(_.purpose == purpose).get
        assertEquals((sample.finishedCalls, sample.failedCalls, sample.inFlight, sample.input.unknownCalls), (1L, 0L, 0, 1L))
      }
    }
  }

  check("dispatch refusal preserves its cause; an invalid batch spends no grant") { models =>
    val denied = DomainError("forbidden", "expired grant")
    for {
      attempts <- Ref.of[IO, Int](0)
      deny = attempts.update(_ + 1) *> IO.raiseError[Unit](denied)
      annotation <- models.annotator.annotateGuarded(owner, window, None, deny).attempt
      documents <- models.embedder.documentsGuarded(owner, List(text), deny).attempt
      query <- models.embedder.queryGuarded(owner, text, deny).attempt
      _ <- refusal(models.embedder.documentsGuarded(owner, Nil, deny), "invalid")
      count <- attempts.get
    } yield {
      assert(annotation.left.exists(_ eq denied))
      assert(documents.left.exists(_ eq denied))
      assert(query.left.exists(_ eq denied))
      assertEquals(count, 3)
    }
  }

  check("authorization runs in flight; cancelling it closes the ticket and releases the only embedding slot") { models =>
    for {
      entered <- Deferred[IO, Unit]
      call = models.embedder.documentsGuarded(owner, List(text), entered.complete(()).void *> IO.never)
      during <- call.background.use(_ => entered.get *> models.telemetry.snapshot(owner))
      _ <- models.embedder.query(owner, text)
      after <- models.telemetry.snapshot(owner)
    } yield {
      assertEquals(during.samples.find(_.purpose == ModelWorkload.IndexEmbedding).get.inFlight, 1)
      val cancelled = after.samples.find(_.purpose == ModelWorkload.IndexEmbedding).get
      assertEquals((cancelled.inFlight, cancelled.cancelledCalls, cancelled.failedCalls), (0, 1L, 0L))
      assertEquals(after.samples.find(_.purpose == ModelWorkload.QueryEmbedding).get.finishedCalls, 1L)
    }
  }

  check("MCP checks authority in flight, preserves refusal and releases admission on refusal or cancellation") { models =>
    val model = models.mcp
    val request = model.request(messages, tools)
    val denied = DomainError("authorization-changed", "expired grant")
    def guarded(grant: IO[Unit]) = model.completeGuarded(owner, request, tools, Set.empty, grant)
    def sample = models.telemetry.snapshot(owner).map(_.samples.find(_.purpose == ModelWorkload.McpTest).get)
    for {
      refused <- guarded(IO.raiseError(denied)).attempt
      entered <- Deferred[IO, Unit]
      during <- guarded(entered.complete(()).void *> IO.never).background.use(_ => entered.get *> sample)
      _ <- guarded(IO.unit)
      after <- sample
    } yield {
      assert(refused.left.exists(_ eq denied))
      assertEquals((during.failedCalls, during.inFlight), (1L, 1))
      assertEquals((after.finishedCalls, after.failedCalls, after.cancelledCalls, after.inFlight), (3L, 1L, 1L, 0))
    }
  }

  check("MCP uses the configured model and tool catalog, returns a final reply and enforces the context limit") { models =>
    val model = models.mcp
    val request = model.request(messages, tools)
    for {
      _ <- refusal(IO(model.request(messages, tools ++ tools)), "mcp-catalog")
      reply <- model.complete(owner, request, tools, Set.empty)
      usage <- models.telemetry.snapshot(owner)
      _ <- refusal(model.complete(owner, Json.fromString("x" * McpRunLimits.maximumRequestBytes), tools, Set.empty), "mcp-context-limit")
    } yield {
      assertEquals(model.metadata.model, models.settings.annotation.model)
      assertEquals(request.hcursor.get[String]("model").toOption, Some(model.metadata.model))
      assertEquals(request.hcursor.get[Vector[Json]]("messages").toOption, Some(messages))
      assert(reply.calls.isEmpty && reply.response.exists(_.nonEmpty))
      assertEquals(reply.assistant.hcursor.get[String]("content").toOption, reply.response)
      assertEquals(usage.samples.find(_.purpose == ModelWorkload.McpTest).get.finishedCalls, 1L)
    }
  }
}

final class DummyModelProvidersTest extends ModelProvidersContract {
  private val marker = UUID.randomUUID().toString
  private val settings = DummyEmbeddingSettings(8, EmbeddingRequestLimits(5.seconds, 4, 4096, 32768))
  protected def world = World.Mock
  protected def inputs: ModuleDef = new ModuleDef {
    make[ModelInputs].from { (template: Config) =>
      val endpoint = template.embedding
      val unused = s"/not-read/$marker"
      val embedding = EmbeddingAccess(endpoint.endpoint, unused, endpoint.timeoutSeconds, endpoint.maxResponseBytes).identified(settings.space)
      val config = template.copy(embedding = embedding, annotation = template.annotation.copy(model = marker, credentialFile = unused))
      val local = graph(config, Client.fromHttpApp(HttpApp.notFound[IO]))
      new ModelInputs(local ++ new ModuleDef { make[DummyEmbeddingSettings].fromValue(settings) })
    }
  }

  check("stricter local batch, UTF-8 and encoded request bounds apply before authorization or accounting") { models =>
    val limits = settings.limits
    val tooMany = List.fill(limits.maxBatch + 1)("x")
    val escaped = List.fill(limits.maxBatch)("\u0000" * limits.maxInputBytes)
    unsent(models) { deny => List(
      "invalid" -> models.embedder.documentsGuarded(owner, tooMany, deny).void,
      "invalid" -> models.embedder.queryGuarded(owner, "é" * (limits.maxInputBytes / 2 + 1), deny).void,
      "invalid" -> models.embedder.queryGuarded(owner, "\ud800", deny).void,
      "invalid" -> models.embedder.documentsGuarded(owner, escaped, deny).void
    ) }
  }

  "the Chronicle input and batch limits still apply with a more permissive simulation" in {
    (scene: ModelInputs, active: Activation, fixture: CatsFixture) => fixture.run(IO.defer {
      val width = OpenAIEmbedder.maxInputBytes
      val count = OpenAIEmbedder.maxBatch
      val wider = settings.copy(limits = settings.limits.copy(maxInputBytes = width * 2, maxBatch = count + 1, maxRequestBytes = OpenAIEmbedder.maxRequestBytes))
      val graph = scene.module.overriddenBy(new ModuleDef { make[DummyEmbeddingSettings].fromValue(wider) })
      ChronicleInjector().produceGet[ModelClients](graph, active).use { models =>
        val boundary = "é" * (width / 2)
        for {
          _ <- unsent(models) { deny => List(
            "invalid" -> models.embedder.queryGuarded(owner, boundary + "x", deny).void,
            "invalid" -> models.embedder.documentsGuarded(owner, List.fill(count + 1)("x"), deny).void
          ) }
          query <- models.embedder.query(owner, boundary)
          batch <- models.embedder.documents(owner, List.fill(count)("x"))
        } yield {
          Vectors.validate(query, wider.dimensions)
          assertEquals(batch.size, count)
        }
      }
    }.timeout(30.seconds))
  }

  "construction requires explicit memory and mock choices for simulation and the inputs of the selected provider" in {
    (scene: ModelInputs, template: Config, fixture: CatsFixture) => fixture.run(IO.defer {
      val injector = ChronicleInjector()
      val memory = Store.activation(Store.Memory)
      val mock = Activation(World -> World.Mock)
      val real = Activation(World -> World.Real)
      val simulated = memory ++ mock
      val module = scene.module
      val otherSpace = module.overriddenBy(new ModuleDef {
        make[EmbeddingIdentity].fromValue(ModelFixtures.declared(template.copy(embedding = template.embedding.copy(revision = marker))))
      })
      List(DIKey[ProblemPassageAnnotator], DIKey[Embedder], DIKey[McpTestModel]).traverse_ { key =>
        def construct(graph: Module, choice: Activation): IO[Unit] =
          IO.defer(injector.produce(PlannerInput(graph, Roots(key), choice ++ timing)).use(_ => IO.unit))
        def rejected(graph: Module, choice: Activation, kind: Class[? <: DIException]): IO[Unit] =
          construct(graph, choice).attempt.map {
            case Left(error) =>
              assertEquals(error.getClass, kind)
              if ((error :: error.getSuppressed.toList).exists(e => Option(e.getMessage).exists(_.contains(marker))))
                fail("provider configuration leaked in the wiring diagnostic")
            case Right(_) => fail(s"$key unexpectedly provisioned under $choice")
          }
        for {
          _ <- construct(module, simulated)
          _ <- construct(module, memory ++ real)
          _ <- rejected(module, memory, classOf[InjectorFailed])
          _ <- Store.words.values.filterNot(_ == Store.Memory).toList.traverse_ { store =>
            rejected(module, Store.activation(store) ++ mock, classOf[ProvisioningException])
          }
          _ <- rejected(module, mock, classOf[ProvisioningException])
          _ <- rejected(module.drop(DIKey[DummyEmbeddingSettings]), simulated, classOf[ProvisioningException])
          _ <- rejected(module.drop(DIKey[EmbeddingIdentity]), simulated, classOf[ProvisioningException])
          _ <- rejected(otherSpace, simulated, classOf[ProvisioningException])
          _ <- rejected(module.drop(DIKey[Client[IO]]), memory ++ real, classOf[ProvisioningException])
        } yield ()
      }
    }.timeout(30.seconds))
  }
}

final class HttpModelProvidersTest extends ModelProvidersContract {
  protected def world = World.Real
  protected def inputs: ModuleDef = new ModuleDef {
    make[ProviderStub].fromResource { (fixture: CatsFixture) =>
      fixture.managed(ProviderStub.resource.map { server =>
        server.chatReply = body => Option.when(Wire.parse(body).hcursor.downField("tools").succeeded)(McpTestFixtures.finalReply("synthetic reply").noSpaces)
        server
      })
    }
    make[ModelInputs].fromResource { (server: ProviderStub, template: Config, fixture: CatsFixture) =>
      val settings = server.configure(template.copy(embedding = template.embedding.copy(documentPrefix = "", queryPrefix = "")))
      fixture.managed(ModelHttp.client(settings).map(client => new ModelInputs(graph(settings, client))))
    }
  }

  "provider refusals never fall back to synthetic annotations, embeddings or MCP replies" in {
    (models: ModelClients, server: ProviderStub, fixture: CatsFixture) => fixture.run((for {
      _ <- IO { server.chat = _ => 503; server.embedding = _ => 503 }
      _ <- refusal(models.annotator.annotate(owner, window, None), "model-http")
      _ <- refusal(models.embedder.documents(owner, List(text)), "model-http")
      _ <- refusal(models.embedder.query(owner, text), "model-http")
      _ <- refusal(models.mcp.complete(owner, models.mcp.request(messages, tools), tools, Set.empty), "model-http")
    } yield ()).timeout(30.seconds))
  }
}
