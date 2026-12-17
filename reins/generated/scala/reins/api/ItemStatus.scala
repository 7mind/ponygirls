import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonCodecContext, BaboonEnum, Lazy}

package reins.api {
  sealed trait ItemStatus
  
  object ItemStatus extends BaboonEnum[ItemStatus] {
    case object Pending extends ItemStatus
    case object Blocked extends ItemStatus
    case object Answered extends ItemStatus
    case object Done extends ItemStatus
    case object Dismissed extends ItemStatus
    case object Asked extends ItemStatus
    case object Unread extends ItemStatus
    case object Viewed extends ItemStatus
    
    def parse(s: String): Option[ItemStatus] = {
      s match {
        case "Pending" => Some(Pending)
        case "Blocked" => Some(Blocked)
        case "Answered" => Some(Answered)
        case "Done" => Some(Done)
        case "Dismissed" => Some(Dismissed)
        case "Asked" => Some(Asked)
        case "Unread" => Some(Unread)
        case "Viewed" => Some(Viewed)
        case _ => None
      }
    }
    
    def all: List[ItemStatus] = List(
      Pending,
      Blocked,
      Answered,
      Done,
      Dismissed,
      Asked,
      Unread,
      Viewed
    ) 
  }
  
  object ItemStatus_JsonCodec extends BaboonJsonCodec.Base[ItemStatus, BaboonJsonCodec[ItemStatus]] {
    def encode(ctx: BaboonCodecContext, value: ItemStatus): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ItemStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ItemStatus.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ItemStatus: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ItemStatus: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#ItemStatus"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ItemStatus]] = Lazy(ItemStatus_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ItemStatus]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ItemStatus] = LazyInstance.value
  }
}