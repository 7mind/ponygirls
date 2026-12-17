import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonEnum, Lazy}

package reins.api {
  sealed trait Failure
  
  object Failure extends BaboonEnum[Failure] {
    case object Offline extends Failure
    case object Conflict extends Failure
    case object Invalid extends Failure
    case object Unavailable extends Failure
    case object Uncertain extends Failure
    case object NotFound extends Failure
    case object Busy extends Failure
    
    def parse(s: String): Option[Failure] = {
      s match {
        case "Offline" => Some(Offline)
        case "Conflict" => Some(Conflict)
        case "Invalid" => Some(Invalid)
        case "Unavailable" => Some(Unavailable)
        case "Uncertain" => Some(Uncertain)
        case "NotFound" => Some(NotFound)
        case "Busy" => Some(Busy)
        case _ => None
      }
    }
    
    def all: List[Failure] = List(
      Offline,
      Conflict,
      Invalid,
      Unavailable,
      Uncertain,
      NotFound,
      Busy
    ) 
  }
  
  object Failure_JsonCodec extends BaboonJsonCodec.Base[Failure, BaboonJsonCodec[Failure]] {
    def encode(ctx: BaboonCodecContext, value: Failure): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Failure] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Failure.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Failure: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Failure: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#Failure"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Failure]] = Lazy(Failure_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Failure]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Failure] = LazyInstance.value
  }
}