package chronicle

import cats.effect.{IO, Resource}
import io.circe.Json
import ponygirls.retrieval.{EmbeddingClient, RetrievalError}

/** Local calls still share Chronicle's per-purpose admission and per-owner usage accounting. A dummy never reports
  * provider tokens. Any wait for a permit precedes the worker's dispatch authorization. */
private[chronicle] final class DummyCalls(admission: ModelAdmission, telemetry: ModelTelemetry) {
  def apply[A](owner: String, purpose: ModelWorkload)(call: IO[A]): IO[A] = admission.request(purpose).use { _ =>
    Resource.makeCase(telemetry.begin(ModelCallContext(owner, purpose))) { (ticket, exit) =>
      val outcome = exit match {
        case Resource.ExitCase.Succeeded => ModelCallOutcome.Complete
        case Resource.ExitCase.Errored(_) => ModelCallOutcome.Failed
        case Resource.ExitCase.Canceled => ModelCallOutcome.Cancelled
      }
      telemetry.finish(ticket, outcome, ProviderUsage.unknown)
    }.use(_ => call)
  }
}

/** One problem covers the whole nonempty source window. This exercises the real passage and span machinery without
  * claiming to distinguish task text from context. The short summary counts source scalars, never copies content. */
private[chronicle] final class DummyAnnotator(calls: DummyCalls) extends ProblemPassageAnnotator {
  import ProblemPassages.*

  def annotate(owner: String, window: Window, previous: Option[Carry]): IO[Decision] =
    annotateGuarded(owner, window, previous, IO.unit)

  override private[chronicle] def annotateGuarded(owner: String, window: Window, previous: Option[Carry], beforeDispatch: IO[Unit]): IO[Decision] =
    calls(owner, ModelWorkload.IndexAnnotation)(beforeDispatch *> IO {
      Decision(Vector(Part(Point(0, 0), window.terminal, false, s"Local window of ${window.scalarCount} characters", Nil)))
    })

  // No transport envelope; any tail of an admitted window fits.
  def tailRequestFits(window: Window, covered: Int, previous: Option[Carry]): Boolean = true
}

private[chronicle] final class DummyEmbedder(calls: DummyCalls, client: EmbeddingClient) extends Embedder {
  def documents(owner: String, text: List[String]): IO[List[List[Double]]] = documentsGuarded(owner, text, IO.unit)
  def query(owner: String, text: String): IO[List[Double]] = queryGuarded(owner, text, IO.unit)

  override private[chronicle] def documentsGuarded(owner: String, text: List[String], beforeDispatch: IO[Unit]): IO[List[List[Double]]] =
    calls(owner, ModelWorkload.IndexEmbedding)(client.documents(text, beforeDispatch).adaptError(translated))

  // The client's query method has no dispatch callback. It has no queue either: Chronicle already holds one of
  // exactly as many embedding permits as the client has running slots, shared across queries and documents.
  override private[chronicle] def queryGuarded(owner: String, text: String, beforeDispatch: IO[Unit]): IO[List[Double]] =
    calls(owner, ModelWorkload.QueryEmbedding)(beforeDispatch *> IO.defer(client.query(text)).adaptError(translated))

  private val translated: PartialFunction[Throwable, Throwable] = {
    case error: RetrievalError => DomainError(error.code, error.detail)
  }
}

/** Exercise the real test-run protocol and its authority checks, with a deterministic reply that uses no source. */
private[chronicle] final class DummyMcpModel(config: ModelConfig, calls: DummyCalls) extends McpTestModel {
  val metadata: McpRunModel = McpToolModelCodec.metadata(config)
  def request(messages: Vector[Json], tools: List[McpRunToolDefinition]): Json = McpToolModelCodec.request(config, messages, tools)
  def complete(owner: String, request: Json, tools: List[McpRunToolDefinition], used: Set[String]): IO[McpModelReply] =
    calls(owner, ModelWorkload.McpTest)(IO {
      McpRunJson.check(request, McpRunLimits.maximumRequestBytes, "mcp-context-limit")
      val text = s"Local model: ${tools.count(_.readOnly)} read-only tools available. No tools were called."
      McpModelReply(Json.obj("role" -> Json.fromString("assistant"), "content" -> Json.fromString(text)), Nil, Some(text))
    })
}
