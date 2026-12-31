import _root_.baboon.runtime.shared.{AbstractBaboonConversions, AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, Lazy}

package haystack.api {
  trait RequiredConversions {
      
  }
  
  class BaboonConversions(@scala.annotation.unused required: RequiredConversions) extends AbstractBaboonConversions {
      
  
      override def versionsFrom: List[String] = List()
      override def versionTo: String = "1.0.0"
  }
  
  object BaboonCodecsUeba extends AbstractBaboonUebaCodecs{
    register("haystack.api/:#Identity", Lazy(Identity_UEBACodec))
    register("haystack.api/:#Metadata", Lazy(Metadata_UEBACodec))
    register("haystack.api/:#FindEvidence", Lazy(FindEvidence_UEBACodec))
    register("haystack.api/:#CompletionResult", Lazy(CompletionResult_UEBACodec))
    register("haystack.api/:#PutResult", Lazy(PutResult_UEBACodec))
    register("haystack.api/:#FindResult", Lazy(FindResult_UEBACodec))
    register("haystack.api/:#HistoryRequest", Lazy(HistoryRequest_UEBACodec))
    register("haystack.api/:#Span", Lazy(Span_UEBACodec))
    register("haystack.api/:#RetrieveResult", Lazy(RetrieveResult_UEBACodec))
    register("haystack.api/:#FindMark", Lazy(FindMark_UEBACodec))
    register("haystack.api/:#Summary", Lazy(Summary_UEBACodec))
    register("haystack.api/:#PutRequest", Lazy(PutRequest_UEBACodec))
    register("haystack.api/:#LoginRequest", Lazy(LoginRequest_UEBACodec))
    register("haystack.api/:#RetrievalMode", Lazy(RetrievalMode_UEBACodec))
    register("haystack.api/:#RetrieveRequest", Lazy(RetrieveRequest_UEBACodec))
    register("haystack.api/:#FindDescription", Lazy(FindDescription_UEBACodec))
    register("haystack.api/:#SearchSort", Lazy(SearchSort_UEBACodec))
    register("haystack.api/:#DocumentPayload", Lazy(DocumentPayload_UEBACodec))
    register("haystack.api/:#FindRequest", Lazy(FindRequest_UEBACodec))
    register("haystack.api/:#ValuesResult", Lazy(ValuesResult_UEBACodec))
    register("haystack.api/:#SearchRequest", Lazy(SearchRequest_UEBACodec))
    register("haystack.api/:#LiveFrame", Lazy(LiveFrame_UEBACodec))
    register("haystack.api/:#AnalyzeResult", Lazy(AnalyzeResult_UEBACodec))
    register("haystack.api/:#SearchResult", Lazy(SearchResult_UEBACodec))
    register("haystack.api/:#FindEvidenceKind", Lazy(FindEvidenceKind_UEBACodec))
    register("haystack.api/:#Ack", Lazy(Ack_UEBACodec))
    register("haystack.api/:#ValuesRequest", Lazy(ValuesRequest_UEBACodec))
    register("haystack.api/:#FindRecord", Lazy(FindRecord_UEBACodec))
    register("haystack.api/:#Item", Lazy(Item_UEBACodec))
    register("haystack.api/:#Failure", Lazy(Failure_UEBACodec))
    register("haystack.api/:#QueryRequest", Lazy(QueryRequest_UEBACodec))
    register("haystack.api/:#RevisionInfo", Lazy(RevisionInfo_UEBACodec))
    register("haystack.api/:#GetRequest", Lazy(GetRequest_UEBACodec))
    register("haystack.api/:#HistoryResult", Lazy(HistoryResult_UEBACodec))
    register("haystack.api/:#RetrievedSource", Lazy(RetrievedSource_UEBACodec))
    register("haystack.api/:#RetrievalCapabilities", Lazy(RetrievalCapabilities_UEBACodec))
    register("haystack.api/:#VersionInfo", Lazy(VersionInfo_UEBACodec))
    register("haystack.api/:#LoginResult", Lazy(LoginResult_UEBACodec))
  }
  
  object BaboonCodecsJson extends AbstractBaboonJsonCodecs{
    register("haystack.api/:#SearchSort", Lazy(SearchSort_JsonCodec))
    register("haystack.api/:#DocumentPayload", Lazy(DocumentPayload_JsonCodec))
    register("haystack.api/:#PutRequest", Lazy(PutRequest_JsonCodec))
    register("haystack.api/:#Identity", Lazy(Identity_JsonCodec))
    register("haystack.api/:#Metadata", Lazy(Metadata_JsonCodec))
    register("haystack.api/:#CompletionResult", Lazy(CompletionResult_JsonCodec))
    register("haystack.api/:#RetrieveResult", Lazy(RetrieveResult_JsonCodec))
    register("haystack.api/:#PutResult", Lazy(PutResult_JsonCodec))
    register("haystack.api/:#HistoryResult", Lazy(HistoryResult_JsonCodec))
    register("haystack.api/:#SearchResult", Lazy(SearchResult_JsonCodec))
    register("haystack.api/:#FindRequest", Lazy(FindRequest_JsonCodec))
    register("haystack.api/:#ValuesRequest", Lazy(ValuesRequest_JsonCodec))
    register("haystack.api/:#FindEvidence", Lazy(FindEvidence_JsonCodec))
    register("haystack.api/:#RetrievalMode", Lazy(RetrievalMode_JsonCodec))
    register("haystack.api/:#RetrievedSource", Lazy(RetrievedSource_JsonCodec))
    register("haystack.api/:#HistoryRequest", Lazy(HistoryRequest_JsonCodec))
    register("haystack.api/:#RetrievalCapabilities", Lazy(RetrievalCapabilities_JsonCodec))
    register("haystack.api/:#Ack", Lazy(Ack_JsonCodec))
    register("haystack.api/:#FindResult", Lazy(FindResult_JsonCodec))
    register("haystack.api/:#Failure", Lazy(Failure_JsonCodec))
    register("haystack.api/:#Item", Lazy(Item_JsonCodec))
    register("haystack.api/:#VersionInfo", Lazy(VersionInfo_JsonCodec))
    register("haystack.api/:#Summary", Lazy(Summary_JsonCodec))
    register("haystack.api/:#RevisionInfo", Lazy(RevisionInfo_JsonCodec))
    register("haystack.api/:#Span", Lazy(Span_JsonCodec))
    register("haystack.api/:#LoginResult", Lazy(LoginResult_JsonCodec))
    register("haystack.api/:#AnalyzeResult", Lazy(AnalyzeResult_JsonCodec))
    register("haystack.api/:#FindDescription", Lazy(FindDescription_JsonCodec))
    register("haystack.api/:#FindEvidenceKind", Lazy(FindEvidenceKind_JsonCodec))
    register("haystack.api/:#SearchRequest", Lazy(SearchRequest_JsonCodec))
    register("haystack.api/:#GetRequest", Lazy(GetRequest_JsonCodec))
    register("haystack.api/:#LoginRequest", Lazy(LoginRequest_JsonCodec))
    register("haystack.api/:#RetrieveRequest", Lazy(RetrieveRequest_JsonCodec))
    register("haystack.api/:#ValuesResult", Lazy(ValuesResult_JsonCodec))
    register("haystack.api/:#LiveFrame", Lazy(LiveFrame_JsonCodec))
    register("haystack.api/:#FindMark", Lazy(FindMark_JsonCodec))
    register("haystack.api/:#QueryRequest", Lazy(QueryRequest_JsonCodec))
    register("haystack.api/:#FindRecord", Lazy(FindRecord_JsonCodec))
  }
}