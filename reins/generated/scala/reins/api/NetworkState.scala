import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonEnum, Lazy}

package reins.api {
  sealed trait NetworkState
  
  object NetworkState extends BaboonEnum[NetworkState] {
    case object Off extends NetworkState
    case object Connecting extends NetworkState
    case object Online extends NetworkState
    case object Failed extends NetworkState
    
    def parse(s: String): Option[NetworkState] = {
      s match {
        case "Off" => Some(Off)
        case "Connecting" => Some(Connecting)
        case "Online" => Some(Online)
        case "Failed" => Some(Failed)
        case _ => None
      }
    }
    
    def all: List[NetworkState] = List(
      Off,
      Connecting,
      Online,
      Failed
    ) 
  }
  
  object NetworkState_JsonCodec extends BaboonJsonCodec.Base[NetworkState, BaboonJsonCodec[NetworkState]] {
    def encode(ctx: BaboonCodecContext, value: NetworkState): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, NetworkState] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          NetworkState.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkState: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkState: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#NetworkState"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[NetworkState]] = Lazy(NetworkState_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[NetworkState]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[NetworkState] = LazyInstance.value
  }
}