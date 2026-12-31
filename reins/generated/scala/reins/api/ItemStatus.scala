import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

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
  
  
  object ItemStatus_UEBACodec extends BaboonBinCodec.Base[ItemStatus, BaboonBinCodec[ItemStatus]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ItemStatus): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ItemStatus.Pending => writer.writeByte(0)
        case ItemStatus.Blocked => writer.writeByte(1)
        case ItemStatus.Answered => writer.writeByte(2)
        case ItemStatus.Done => writer.writeByte(3)
        case ItemStatus.Dismissed => writer.writeByte(4)
        case ItemStatus.Asked => writer.writeByte(5)
        case ItemStatus.Unread => writer.writeByte(6)
        case ItemStatus.Viewed => writer.writeByte(7)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ItemStatus] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ItemStatus.Pending)
        case 1 => Right(ItemStatus.Blocked)
        case 2 => Right(ItemStatus.Answered)
        case 3 => Right(ItemStatus.Done)
        case 4 => Right(ItemStatus.Dismissed)
        case 5 => Right(ItemStatus.Asked)
        case 6 => Right(ItemStatus.Unread)
        case 7 => Right(ItemStatus.Viewed)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ItemStatus: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#ItemStatus"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ItemStatus]] = Lazy(ItemStatus_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ItemStatus]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ItemStatus] = LazyInstance.value
  }
}