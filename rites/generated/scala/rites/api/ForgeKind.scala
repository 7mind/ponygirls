import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package rites.api {
  sealed trait ForgeKind
  
  object ForgeKind extends BaboonEnum[ForgeKind] {
    case object Github extends ForgeKind
    case object Gitlab extends ForgeKind
    
    def parse(s: String): Option[ForgeKind] = {
      s match {
        case "Github" => Some(Github)
        case "Gitlab" => Some(Gitlab)
        case _ => None
      }
    }
    
    def all: List[ForgeKind] = List(
      Github,
      Gitlab
    ) 
  }
  
  object ForgeKind_JsonCodec extends BaboonJsonCodec.Base[ForgeKind, BaboonJsonCodec[ForgeKind]] {
    def encode(ctx: BaboonCodecContext, value: ForgeKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ForgeKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ForgeKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ForgeKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ForgeKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "rites.api"
    
    def baboonTypeIdentifier: String = "rites.api/:#ForgeKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ForgeKind]] = Lazy(ForgeKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ForgeKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ForgeKind] = LazyInstance.value
  }
  
  
  object ForgeKind_UEBACodec extends BaboonBinCodec.Base[ForgeKind, BaboonBinCodec[ForgeKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ForgeKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ForgeKind.Github => writer.writeByte(0)
        case ForgeKind.Gitlab => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ForgeKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ForgeKind.Github)
        case 1 => Right(ForgeKind.Gitlab)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ForgeKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "rites.api"
    
    def baboonTypeIdentifier: String = "rites.api/:#ForgeKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ForgeKind]] = Lazy(ForgeKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ForgeKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ForgeKind] = LazyInstance.value
  }
}