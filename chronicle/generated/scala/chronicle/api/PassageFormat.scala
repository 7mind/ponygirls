import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait PassageFormat
  
  object PassageFormat extends BaboonEnum[PassageFormat] {
    case object Unindexed extends PassageFormat
    case object LegacyAnnotations extends PassageFormat
    case object ContiguousProblems extends PassageFormat
    case object ContextAwareProblems extends PassageFormat
    
    def parse(s: String): Option[PassageFormat] = {
      s match {
        case "Unindexed" => Some(Unindexed)
        case "LegacyAnnotations" => Some(LegacyAnnotations)
        case "ContiguousProblems" => Some(ContiguousProblems)
        case "ContextAwareProblems" => Some(ContextAwareProblems)
        case _ => None
      }
    }
    
    def all: List[PassageFormat] = List(
      Unindexed,
      LegacyAnnotations,
      ContiguousProblems,
      ContextAwareProblems
    ) 
  }
  
  object PassageFormat_JsonCodec extends BaboonJsonCodec.Base[PassageFormat, BaboonJsonCodec[PassageFormat]] {
    def encode(ctx: BaboonCodecContext, value: PassageFormat): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, PassageFormat] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          PassageFormat.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to PassageFormat: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to PassageFormat: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#PassageFormat"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[PassageFormat]] = Lazy(PassageFormat_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[PassageFormat]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[PassageFormat] = LazyInstance.value
  }
  
  
  object PassageFormat_UEBACodec extends BaboonBinCodec.Base[PassageFormat, BaboonBinCodec[PassageFormat]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: PassageFormat): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case PassageFormat.Unindexed => writer.writeByte(0)
        case PassageFormat.LegacyAnnotations => writer.writeByte(1)
        case PassageFormat.ContiguousProblems => writer.writeByte(2)
        case PassageFormat.ContextAwareProblems => writer.writeByte(3)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, PassageFormat] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(PassageFormat.Unindexed)
        case 1 => Right(PassageFormat.LegacyAnnotations)
        case 2 => Right(PassageFormat.ContiguousProblems)
        case 3 => Right(PassageFormat.ContextAwareProblems)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to PassageFormat: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#PassageFormat"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[PassageFormat]] = Lazy(PassageFormat_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[PassageFormat]] = cachedLazyInstance
    override def instance: BaboonBinCodec[PassageFormat] = LazyInstance.value
  }
}