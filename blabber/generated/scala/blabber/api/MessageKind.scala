import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package blabber.api {
  sealed trait MessageKind
  
  object MessageKind extends BaboonEnum[MessageKind] {
    case object Chat extends MessageKind
    case object System extends MessageKind
    
    def parse(s: String): Option[MessageKind] = {
      s match {
        case "Chat" => Some(Chat)
        case "System" => Some(System)
        case _ => None
      }
    }
    
    def all: List[MessageKind] = List(
      Chat,
      System
    ) 
  }
  
  object MessageKind_JsonCodec extends BaboonJsonCodec.Base[MessageKind, BaboonJsonCodec[MessageKind]] {
    def encode(ctx: BaboonCodecContext, value: MessageKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, MessageKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          MessageKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to MessageKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to MessageKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#MessageKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[MessageKind]] = Lazy(MessageKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[MessageKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[MessageKind] = LazyInstance.value
  }
  
  
  object MessageKind_UEBACodec extends BaboonBinCodec.Base[MessageKind, BaboonBinCodec[MessageKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: MessageKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case MessageKind.Chat => writer.writeByte(0)
        case MessageKind.System => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, MessageKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(MessageKind.Chat)
        case 1 => Right(MessageKind.System)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to MessageKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#MessageKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[MessageKind]] = Lazy(MessageKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[MessageKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[MessageKind] = LazyInstance.value
  }
}