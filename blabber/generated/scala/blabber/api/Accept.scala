import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonEnum, Lazy}

package blabber.api {
  sealed trait Accept
  
  object Accept extends BaboonEnum[Accept] {
    case object Room extends Accept
    case object Own extends Accept
    
    def parse(s: String): Option[Accept] = {
      s match {
        case "Room" => Some(Room)
        case "Own" => Some(Own)
        case _ => None
      }
    }
    
    def all: List[Accept] = List(
      Room,
      Own
    ) 
  }
  
  object Accept_JsonCodec extends BaboonJsonCodec.Base[Accept, BaboonJsonCodec[Accept]] {
    def encode(ctx: BaboonCodecContext, value: Accept): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Accept] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Accept.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Accept: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Accept: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#Accept"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Accept]] = Lazy(Accept_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Accept]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Accept] = LazyInstance.value
  }
}