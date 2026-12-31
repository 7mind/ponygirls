import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package blabber.api {
  sealed trait Presence
  
  object Presence extends BaboonEnum[Presence] {
    case object Online extends Presence
    case object Away extends Presence
    case object Left extends Presence
    
    def parse(s: String): Option[Presence] = {
      s match {
        case "Online" => Some(Online)
        case "Away" => Some(Away)
        case "Left" => Some(Left)
        case _ => None
      }
    }
    
    def all: List[Presence] = List(
      Online,
      Away,
      Left
    ) 
  }
  
  object Presence_JsonCodec extends BaboonJsonCodec.Base[Presence, BaboonJsonCodec[Presence]] {
    def encode(ctx: BaboonCodecContext, value: Presence): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Presence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Presence.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Presence: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Presence: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#Presence"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Presence]] = Lazy(Presence_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Presence]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Presence] = LazyInstance.value
  }
  
  
  object Presence_UEBACodec extends BaboonBinCodec.Base[Presence, BaboonBinCodec[Presence]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Presence): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Presence.Online => writer.writeByte(0)
        case Presence.Away => writer.writeByte(1)
        case Presence.Left => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Presence] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Presence.Online)
        case 1 => Right(Presence.Away)
        case 2 => Right(Presence.Left)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Presence: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "blabber.api"
    
    def baboonTypeIdentifier: String = "blabber.api/:#Presence"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Presence]] = Lazy(Presence_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Presence]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Presence] = LazyInstance.value
  }
}