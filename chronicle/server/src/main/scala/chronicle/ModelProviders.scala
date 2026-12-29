package chronicle

import distage.{Activation, Lifecycle, ModuleDef}
import distage.StandardAxis.World
import ponygirls.retrieval.{DeclaredEmbeddings, EmbeddingClient, EmbeddingService, EmbeddingTelemetry}
import ponygirls.storage.Store

private[chronicle] object ModelProviders extends ModuleDef {
  make[ProblemPassageAnnotator].tagged(World.Real).from { (http: ModelHttp, config: Config) =>
    config.annotation.protocol match {
      case AnnotationProtocol.OpenAI      => new OpenAIProblemPassageAnnotator(http, config)
      case AnnotationProtocol.BlockTagger => new TaggerProblemPassageAnnotator(http, config)
    }
  }
  make[Embedder].tagged(World.Real).from[OpenAIEmbedder]
  make[McpTestModel].tagged(World.Real).from[OpenAIMcpTestModel]

  // A memory archive alone is not a simulation: even on memory the shipped server uses the HTTP providers.
  include(DeclaredEmbeddings)
  include(new ModuleDef {
    tag(World.Mock, Store.Memory)
    // A lone binding can win on an unset axis. Even an annotator or MCP model requested alone must first
    // establish the explicit memory simulation and bind its synthetic embedding identity.
    make[DummyCalls].addDependency[EmbeddingClient]
    make[ProblemPassageAnnotator].from[DummyAnnotator]
    make[Embedder].from[DummyEmbedder]
    make[McpTestModel].from[DummyMcpModel]
    make[EmbeddingClient].fromResource { (active: Activation, service: EmbeddingService, bound: EmbeddingIdentity, config: Config) =>
      Check(Activation(World -> World.Mock, Store -> Store.Memory).subsetOf(active), "config", "simulated models require explicit memory storage and mock providers")
      Check(bound.manifest.id == EmbeddingSpaceDescriptor.from(config.embedding).id, "internal", "the simulated embedder is not bound to its configured space")
      Lifecycle.makePair(service.bind(bound.manifest, verified = true)
        .evalMap(_.client(config.indexing.embeddingRequests, 0, EmbeddingTelemetry.noop)).allocated)
    }
  })
}
