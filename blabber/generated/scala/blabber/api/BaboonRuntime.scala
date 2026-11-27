import _root_.baboon.runtime.shared.{AbstractBaboonConversions, AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, Lazy}

package blabber.api {
  trait RequiredConversions {
      
  }
  
  class BaboonConversions(@scala.annotation.unused required: RequiredConversions) extends AbstractBaboonConversions {
      
  
      override def versionsFrom: List[String] = List()
      override def versionTo: String = "0.1.0"
  }
  
  object BaboonCodecsUeba extends AbstractBaboonUebaCodecs{
    
  }
  
  object BaboonCodecsJson extends AbstractBaboonJsonCodecs{
    register("blabber.api/:#Presence", Lazy(Presence_JsonCodec))
    register("blabber.api/:#RoomInfo", Lazy(RoomInfo_JsonCodec))
    register("blabber.api/:#AttachResult", Lazy(AttachResult_JsonCodec))
    register("blabber.api/:#Accept", Lazy(Accept_JsonCodec))
    register("blabber.api/:#PostResult", Lazy(PostResult_JsonCodec))
    register("blabber.api/:#HistoryRequest", Lazy(HistoryRequest_JsonCodec))
    register("blabber.api/:#RosterResult", Lazy(RosterResult_JsonCodec))
    register("blabber.api/:#Message", Lazy(Message_JsonCodec))
    register("blabber.api/:#Participant", Lazy(Participant_JsonCodec))
    register("blabber.api/:#VersionInfo", Lazy(VersionInfo_JsonCodec))
    register("blabber.api/:#Identity", Lazy(Identity_JsonCodec))
    register("blabber.api/:#MessageKind", Lazy(MessageKind_JsonCodec))
    register("blabber.api/:#AgentInfo", Lazy(AgentInfo_JsonCodec))
    register("blabber.api/:#Failure", Lazy(Failure_JsonCodec))
    register("blabber.api/:#RecipientOutlook", Lazy(RecipientOutlook_JsonCodec))
    register("blabber.api/:#Outlook", Lazy(Outlook_JsonCodec))
    register("blabber.api/:#Activity", Lazy(Activity_JsonCodec))
    register("blabber.api/:#HistoryResult", Lazy(HistoryResult_JsonCodec))
    register("blabber.api/:#RosterRequest", Lazy(RosterRequest_JsonCodec))
    register("blabber.api/:#RoomsResult", Lazy(RoomsResult_JsonCodec))
    register("blabber.api/:#AttachRequest", Lazy(AttachRequest_JsonCodec))
    register("blabber.api/:#ParticipantKind", Lazy(ParticipantKind_JsonCodec))
    register("blabber.api/:#Ack", Lazy(Ack_JsonCodec))
    register("blabber.api/:#PullRequest", Lazy(PullRequest_JsonCodec))
    register("blabber.api/:#PostRequest", Lazy(PostRequest_JsonCodec))
    register("blabber.api/:#DetachRequest", Lazy(DetachRequest_JsonCodec))
    register("blabber.api/:#PullResult", Lazy(PullResult_JsonCodec))
  }
}