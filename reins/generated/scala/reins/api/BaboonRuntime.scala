import _root_.baboon.runtime.shared.{AbstractBaboonConversions, AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, Lazy}

package reins.api {
  trait RequiredConversions {
      
  }
  
  class BaboonConversions(@scala.annotation.unused required: RequiredConversions) extends AbstractBaboonConversions {
      
  
      override def versionsFrom: List[String] = List()
      override def versionTo: String = "0.1.0"
  }
  
  object BaboonCodecsUeba extends AbstractBaboonUebaCodecs{
    register("reins.api/:#Entry", Lazy(Entry_UEBACodec))
    register("reins.api/:#GatewayRequest", Lazy(GatewayRequest_UEBACodec))
    register("reins.api/:#NetworkStatus", Lazy(NetworkStatus_UEBACodec))
    register("reins.api/:#NetworkRequest", Lazy(NetworkRequest_UEBACodec))
    register("reins.api/:#Change", Lazy(Change_UEBACodec))
    register("reins.api/:#ItemStatus", Lazy(ItemStatus_UEBACodec))
    register("reins.api/:#GatewayReply", Lazy(GatewayReply_UEBACodec))
    register("reins.api/:#NetworkState", Lazy(NetworkState_UEBACodec))
    register("reins.api/:#Failure", Lazy(Failure_UEBACodec))
    register("reins.api/:#Activity", Lazy(Activity_UEBACodec))
    register("reins.api/:#Content", Lazy(Content_UEBACodec))
    register("reins.api/:#VersionInfo", Lazy(VersionInfo_UEBACodec))
    register("reins.api/:#Item", Lazy(Item_UEBACodec))
    register("reins.api/:#Session", Lazy(Session_UEBACodec))
    register("reins.api/:#Result", Lazy(Result_UEBACodec))
    register("reins.api/:#EntryKind", Lazy(EntryKind_UEBACodec))
    register("reins.api/:#Target", Lazy(Target_UEBACodec))
    register("reins.api/:#NetworkFailure", Lazy(NetworkFailure_UEBACodec))
    register("reins.api/:#Command", Lazy(Command_UEBACodec))
    register("reins.api/:#Presence", Lazy(Presence_UEBACodec))
    register("reins.api/:#ClientFrame", Lazy(ClientFrame_UEBACodec))
    register("reins.api/:#Summary", Lazy(Summary_UEBACodec))
    register("reins.api/:#ServerFrame", Lazy(ServerFrame_UEBACodec))
  }
  
  object BaboonCodecsJson extends AbstractBaboonJsonCodecs{
    register("reins.api/:#GatewayRequest", Lazy(GatewayRequest_JsonCodec))
    register("reins.api/:#ClientFrame", Lazy(ClientFrame_JsonCodec))
    register("reins.api/:#ServerFrame", Lazy(ServerFrame_JsonCodec))
    register("reins.api/:#EntryKind", Lazy(EntryKind_JsonCodec))
    register("reins.api/:#Session", Lazy(Session_JsonCodec))
    register("reins.api/:#Failure", Lazy(Failure_JsonCodec))
    register("reins.api/:#NetworkFailure", Lazy(NetworkFailure_JsonCodec))
    register("reins.api/:#VersionInfo", Lazy(VersionInfo_JsonCodec))
    register("reins.api/:#Entry", Lazy(Entry_JsonCodec))
    register("reins.api/:#NetworkRequest", Lazy(NetworkRequest_JsonCodec))
    register("reins.api/:#Change", Lazy(Change_JsonCodec))
    register("reins.api/:#NetworkState", Lazy(NetworkState_JsonCodec))
    register("reins.api/:#ItemStatus", Lazy(ItemStatus_JsonCodec))
    register("reins.api/:#Item", Lazy(Item_JsonCodec))
    register("reins.api/:#Content", Lazy(Content_JsonCodec))
    register("reins.api/:#Target", Lazy(Target_JsonCodec))
    register("reins.api/:#Presence", Lazy(Presence_JsonCodec))
    register("reins.api/:#Activity", Lazy(Activity_JsonCodec))
    register("reins.api/:#NetworkStatus", Lazy(NetworkStatus_JsonCodec))
    register("reins.api/:#Result", Lazy(Result_JsonCodec))
    register("reins.api/:#Command", Lazy(Command_JsonCodec))
    register("reins.api/:#GatewayReply", Lazy(GatewayReply_JsonCodec))
    register("reins.api/:#Summary", Lazy(Summary_JsonCodec))
  }
}