import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait SourceFormat
  
  object SourceFormat extends BaboonEnum[SourceFormat] {
    case object Claude extends SourceFormat
    case object Codex extends SourceFormat
    case object Pi extends SourceFormat
    case object Historian extends SourceFormat
    case object AntigravityCli extends SourceFormat
    
    def parse(s: String): Option[SourceFormat] = {
      s match {
        case "Claude" => Some(Claude)
        case "Codex" => Some(Codex)
        case "Pi" => Some(Pi)
        case "Historian" => Some(Historian)
        case "AntigravityCli" => Some(AntigravityCli)
        case _ => None
      }
    }
    
    def all: List[SourceFormat] = List(
      Claude,
      Codex,
      Pi,
      Historian,
      AntigravityCli
    ) 
  }
  
  object SourceFormat_JsonCodec extends BaboonJsonCodec.Base[SourceFormat, BaboonJsonCodec[SourceFormat]] {
    def encode(ctx: BaboonCodecContext, value: SourceFormat): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SourceFormat] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          SourceFormat.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SourceFormat: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SourceFormat: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#SourceFormat"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SourceFormat]] = Lazy(SourceFormat_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SourceFormat]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SourceFormat] = LazyInstance.value
  }
  
  
  object SourceFormat_UEBACodec extends BaboonBinCodec.Base[SourceFormat, BaboonBinCodec[SourceFormat]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SourceFormat): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case SourceFormat.Claude => writer.writeByte(0)
        case SourceFormat.Codex => writer.writeByte(1)
        case SourceFormat.Pi => writer.writeByte(2)
        case SourceFormat.Historian => writer.writeByte(3)
        case SourceFormat.AntigravityCli => writer.writeByte(4)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SourceFormat] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(SourceFormat.Claude)
        case 1 => Right(SourceFormat.Codex)
        case 2 => Right(SourceFormat.Pi)
        case 3 => Right(SourceFormat.Historian)
        case 4 => Right(SourceFormat.AntigravityCli)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to SourceFormat: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#SourceFormat"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SourceFormat]] = Lazy(SourceFormat_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SourceFormat]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SourceFormat] = LazyInstance.value
  }
}