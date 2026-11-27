import _root_.baboon.runtime.shared.{AbstractBaboonConversions, AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, Lazy}

package blabber.api {
  trait RequiredConversions {
      
  }
  
  class BaboonConversions(@scala.annotation.unused required: RequiredConversions) extends AbstractBaboonConversions {
      
  
      override def versionsFrom: List[String] = List()
      override def versionTo: String = "0.2.0"
  }
  
  object BaboonCodecsUeba extends AbstractBaboonUebaCodecs{
    
  }
  
  object BaboonCodecsJson extends AbstractBaboonJsonCodecs{
    register("blabber.api/:#RoomInfo", Lazy(RoomInfo_JsonCodec))
    register("blabber.api/:#AttachResult", Lazy(AttachResult_JsonCodec))
    register("blabber.api/:#Accept", Lazy(Accept_JsonCodec))
    register("blabber.api/:#PostResult", Lazy(PostResult_JsonCodec))
    register("blabber.api/:#HistoryRequest", Lazy(HistoryRequest_JsonCodec))
    register("blabber.api/:#RosterResult", Lazy(RosterResult_JsonCodec))
    register("blabber.api/:#RoomEntry", Lazy(RoomEntry_JsonCodec))
    register("blabber.api/:#VersionInfo", Lazy(VersionInfo_JsonCodec))
    register("blabber.api/:#Identity", Lazy(Identity_JsonCodec))
    register("blabber.api/:#AgentInfo", Lazy(AgentInfo_JsonCodec))
    register("blabber.api/:#RecipientOutlook", Lazy(RecipientOutlook_JsonCodec))
    register("blabber.api/:#Outlook", Lazy(Outlook_JsonCodec))
    register("blabber.api/:#Activity", Lazy(Activity_JsonCodec))
    register("blabber.api/:#SearchResult", Lazy(SearchResult_JsonCodec))
    register("blabber.api/:#Presence", Lazy(Presence_JsonCodec))
    register("blabber.api/:#JoinResult", Lazy(JoinResult_JsonCodec))
    register("blabber.api/:#HistoryResult", Lazy(HistoryResult_JsonCodec))
    register("blabber.api/:#RosterRequest", Lazy(RosterRequest_JsonCodec))
    register("blabber.api/:#RoomsResult", Lazy(RoomsResult_JsonCodec))
    register("blabber.api/:#AttachRequest", Lazy(AttachRequest_JsonCodec))
    register("blabber.api/:#JoinRequest", Lazy(JoinRequest_JsonCodec))
    register("blabber.api/:#SearchCapabilities", Lazy(SearchCapabilities_JsonCodec))
    register("blabber.api/:#SearchMode", Lazy(SearchMode_JsonCodec))
    register("blabber.api/:#ArchiveRequest", Lazy(ArchiveRequest_JsonCodec))
    register("blabber.api/:#Message", Lazy(Message_JsonCodec))
    register("blabber.api/:#SearchHit", Lazy(SearchHit_JsonCodec))
    register("blabber.api/:#SayRequest", Lazy(SayRequest_JsonCodec))
    register("blabber.api/:#SystemEvent", Lazy(SystemEvent_JsonCodec))
    register("blabber.api/:#Participant", Lazy(Participant_JsonCodec))
    register("blabber.api/:#MarkReadRequest", Lazy(MarkReadRequest_JsonCodec))
    register("blabber.api/:#ParticipantKind", Lazy(ParticipantKind_JsonCodec))
    register("blabber.api/:#Ack", Lazy(Ack_JsonCodec))
    register("blabber.api/:#Limits", Lazy(Limits_JsonCodec))
    register("blabber.api/:#SearchRequest", Lazy(SearchRequest_JsonCodec))
    register("blabber.api/:#MessageKind", Lazy(MessageKind_JsonCodec))
    register("blabber.api/:#LeaveRequest", Lazy(LeaveRequest_JsonCodec))
    register("blabber.api/:#Failure", Lazy(Failure_JsonCodec))
    register("blabber.api/:#PullRequest", Lazy(PullRequest_JsonCodec))
    register("blabber.api/:#PostRequest", Lazy(PostRequest_JsonCodec))
    register("blabber.api/:#LiveFrame", Lazy(LiveFrame_JsonCodec))
    register("blabber.api/:#DetachRequest", Lazy(DetachRequest_JsonCodec))
    register("blabber.api/:#PullResult", Lazy(PullResult_JsonCodec))
    register("blabber.api/:#MarkReadResult", Lazy(MarkReadResult_JsonCodec))
    register("blabber.api/:#ArchiveResult", Lazy(ArchiveResult_JsonCodec))
  }
}