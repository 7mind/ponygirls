import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package rites.tools {
  sealed trait TruncationLimit
  
  object TruncationLimit extends BaboonEnum[TruncationLimit] {
    case object Lines extends TruncationLimit
    case object Bytes extends TruncationLimit
    
    def parse(s: String): Option[TruncationLimit] = {
      s match {
        case "Lines" => Some(Lines)
        case "Bytes" => Some(Bytes)
        case _ => None
      }
    }
    
    def all: List[TruncationLimit] = List(
      Lines,
      Bytes
    ) 
  }
  
  object TruncationLimit_JsonCodec extends BaboonJsonCodec.Base[TruncationLimit, BaboonJsonCodec[TruncationLimit]] {
    def encode(ctx: BaboonCodecContext, value: TruncationLimit): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, TruncationLimit] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          TruncationLimit.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to TruncationLimit: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to TruncationLimit: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "rites.tools"
    
    def baboonTypeIdentifier: String = "rites.tools/:#TruncationLimit"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[TruncationLimit]] = Lazy(TruncationLimit_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[TruncationLimit]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[TruncationLimit] = LazyInstance.value
  }
  
  
  object TruncationLimit_UEBACodec extends BaboonBinCodec.Base[TruncationLimit, BaboonBinCodec[TruncationLimit]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: TruncationLimit): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case TruncationLimit.Lines => writer.writeByte(0)
        case TruncationLimit.Bytes => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, TruncationLimit] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(TruncationLimit.Lines)
        case 1 => Right(TruncationLimit.Bytes)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to TruncationLimit: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "rites.tools"
    
    def baboonTypeIdentifier: String = "rites.tools/:#TruncationLimit"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[TruncationLimit]] = Lazy(TruncationLimit_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[TruncationLimit]] = cachedLazyInstance
    override def instance: BaboonBinCodec[TruncationLimit] = LazyInstance.value
  }
}