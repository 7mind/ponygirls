import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package blabber.api {
  sealed trait SystemEvent
  
  object SystemEvent extends BaboonEnum[SystemEvent] {
    case object Topic extends SystemEvent
    case object Archived extends SystemEvent
    case object Unarchived extends SystemEvent
    
    def parse(s: String): Option[SystemEvent] = {
      s match {
        case "Topic" => Some(Topic)
        case "Archived" => Some(Archived)
        case "Unarchived" => Some(Unarchived)
        case _ => None
      }
    }
    
    def all: List[SystemEvent] = List(
      Topic,
      Archived,
      Unarchived
    ) 
  }
  
  object SystemEvent_JsonCodec extends BaboonJsonCodec.Base[SystemEvent, BaboonJsonCodec[SystemEvent]] {
    def encode(ctx: BaboonCodecContext, value: SystemEvent): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SystemEvent] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          SystemEvent.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SystemEvent: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SystemEvent: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#SystemEvent"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SystemEvent]] = Lazy(SystemEvent_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SystemEvent]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SystemEvent] = LazyInstance.value
  }
  
  
  object SystemEvent_UEBACodec extends BaboonBinCodec.Base[SystemEvent, BaboonBinCodec[SystemEvent]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SystemEvent): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case SystemEvent.Topic => writer.writeByte(0)
        case SystemEvent.Archived => writer.writeByte(1)
        case SystemEvent.Unarchived => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SystemEvent] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(SystemEvent.Topic)
        case 1 => Right(SystemEvent.Archived)
        case 2 => Right(SystemEvent.Unarchived)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to SystemEvent: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#SystemEvent"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SystemEvent]] = Lazy(SystemEvent_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SystemEvent]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SystemEvent] = LazyInstance.value
  }
}