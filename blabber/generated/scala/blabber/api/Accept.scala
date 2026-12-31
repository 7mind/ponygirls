import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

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
  
  
  object Accept_UEBACodec extends BaboonBinCodec.Base[Accept, BaboonBinCodec[Accept]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Accept): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Accept.Room => writer.writeByte(0)
        case Accept.Own => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Accept] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Accept.Room)
        case 1 => Right(Accept.Own)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Accept: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#Accept"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Accept]] = Lazy(Accept_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Accept]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Accept] = LazyInstance.value
  }
}