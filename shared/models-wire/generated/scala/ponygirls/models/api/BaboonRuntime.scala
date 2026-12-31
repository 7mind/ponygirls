import _root_.baboon.runtime.shared.{AbstractBaboonConversions, AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, Lazy}

package ponygirls.models.api {
  trait RequiredConversions {
      
  }
  
  class BaboonConversions(@scala.annotation.unused required: RequiredConversions) extends AbstractBaboonConversions {
      
  
      override def versionsFrom: List[String] = List()
      override def versionTo: String = "1.0.0"
  }
  
  object BaboonCodecsUeba extends AbstractBaboonUebaCodecs{
    register("ponygirls.models.api/:#IndexSeries", Lazy(IndexSeries_UEBACodec))
    register("ponygirls.models.api/:#IndexReading", Lazy(IndexReading_UEBACodec))
    register("ponygirls.models.api/:#Manifest", Lazy(Manifest_UEBACodec))
    register("ponygirls.models.api/:#History", Lazy(History_UEBACodec))
    register("ponygirls.models.api/:#Span", Lazy(Span_UEBACodec))
    register("ponygirls.models.api/:#Details", Lazy(Details_UEBACodec))
    register("ponygirls.models.api/:#Identity", Lazy(Identity_UEBACodec))
    register("ponygirls.models.api/:#Totals", Lazy(Totals_UEBACodec))
    register("ponygirls.models.api/:#Failure", Lazy(Failure_UEBACodec))
    register("ponygirls.models.api/:#Adoption", Lazy(Adoption_UEBACodec))
    register("ponygirls.models.api/:#Embedding", Lazy(Embedding_UEBACodec))
    register("ponygirls.models.api/:#DurationSeries", Lazy(DurationSeries_UEBACodec))
    register("ponygirls.models.api/:#Busiest", Lazy(Busiest_UEBACodec))
    register("ponygirls.models.api/:#Calls", Lazy(Calls_UEBACodec))
    register("ponygirls.models.api/:#Annotation", Lazy(Annotation_UEBACodec))
    register("ponygirls.models.api/:#ManagementFailure", Lazy(ManagementFailure_UEBACodec))
    register("ponygirls.models.api/:#Mark", Lazy(Mark_UEBACodec))
    register("ponygirls.models.api/:#Earlier", Lazy(Earlier_UEBACodec))
    register("ponygirls.models.api/:#Summary", Lazy(Summary_UEBACodec))
    register("ponygirls.models.api/:#DurationStats", Lazy(DurationStats_UEBACodec))
  }
  
  object BaboonCodecsJson extends AbstractBaboonJsonCodecs{
    register("ponygirls.models.api/:#Manifest", Lazy(Manifest_JsonCodec))
    register("ponygirls.models.api/:#Identity", Lazy(Identity_JsonCodec))
    register("ponygirls.models.api/:#Annotation", Lazy(Annotation_JsonCodec))
    register("ponygirls.models.api/:#Span", Lazy(Span_JsonCodec))
    register("ponygirls.models.api/:#DurationSeries", Lazy(DurationSeries_JsonCodec))
    register("ponygirls.models.api/:#Mark", Lazy(Mark_JsonCodec))
    register("ponygirls.models.api/:#Totals", Lazy(Totals_JsonCodec))
    register("ponygirls.models.api/:#Busiest", Lazy(Busiest_JsonCodec))
    register("ponygirls.models.api/:#Embedding", Lazy(Embedding_JsonCodec))
    register("ponygirls.models.api/:#ManagementFailure", Lazy(ManagementFailure_JsonCodec))
    register("ponygirls.models.api/:#History", Lazy(History_JsonCodec))
    register("ponygirls.models.api/:#IndexSeries", Lazy(IndexSeries_JsonCodec))
    register("ponygirls.models.api/:#Details", Lazy(Details_JsonCodec))
    register("ponygirls.models.api/:#Earlier", Lazy(Earlier_JsonCodec))
    register("ponygirls.models.api/:#Adoption", Lazy(Adoption_JsonCodec))
    register("ponygirls.models.api/:#Failure", Lazy(Failure_JsonCodec))
    register("ponygirls.models.api/:#IndexReading", Lazy(IndexReading_JsonCodec))
    register("ponygirls.models.api/:#DurationStats", Lazy(DurationStats_JsonCodec))
    register("ponygirls.models.api/:#Calls", Lazy(Calls_JsonCodec))
    register("ponygirls.models.api/:#Summary", Lazy(Summary_JsonCodec))
  }
}