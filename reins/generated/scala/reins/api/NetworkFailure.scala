import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonEnum, Lazy}

package reins.api {
  sealed trait NetworkFailure
  
  object NetworkFailure extends BaboonEnum[NetworkFailure] {
    case object Unreachable extends NetworkFailure
    case object Refused extends NetworkFailure
    case object ApprovalPending extends NetworkFailure
    case object MagicDnsOff extends NetworkFailure
    case object HttpsOff extends NetworkFailure
    case object NodeInvalid extends NetworkFailure
    case object Timeout extends NetworkFailure
    case object Internal extends NetworkFailure
    
    def parse(s: String): Option[NetworkFailure] = {
      s match {
        case "Unreachable" => Some(Unreachable)
        case "Refused" => Some(Refused)
        case "ApprovalPending" => Some(ApprovalPending)
        case "MagicDnsOff" => Some(MagicDnsOff)
        case "HttpsOff" => Some(HttpsOff)
        case "NodeInvalid" => Some(NodeInvalid)
        case "Timeout" => Some(Timeout)
        case "Internal" => Some(Internal)
        case _ => None
      }
    }
    
    def all: List[NetworkFailure] = List(
      Unreachable,
      Refused,
      ApprovalPending,
      MagicDnsOff,
      HttpsOff,
      NodeInvalid,
      Timeout,
      Internal
    ) 
  }
  
  object NetworkFailure_JsonCodec extends BaboonJsonCodec.Base[NetworkFailure, BaboonJsonCodec[NetworkFailure]] {
    def encode(ctx: BaboonCodecContext, value: NetworkFailure): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, NetworkFailure] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          NetworkFailure.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkFailure: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkFailure: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#NetworkFailure"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[NetworkFailure]] = Lazy(NetworkFailure_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[NetworkFailure]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[NetworkFailure] = LazyInstance.value
  }
}