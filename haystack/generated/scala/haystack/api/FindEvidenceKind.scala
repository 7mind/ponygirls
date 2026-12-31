import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package haystack.api {
  sealed trait FindEvidenceKind
  
  object FindEvidenceKind extends BaboonEnum[FindEvidenceKind] {
    case object Words extends FindEvidenceKind
    case object Meaning extends FindEvidenceKind
    
    def parse(s: String): Option[FindEvidenceKind] = {
      s match {
        case "Words" => Some(Words)
        case "Meaning" => Some(Meaning)
        case _ => None
      }
    }
    
    def all: List[FindEvidenceKind] = List(
      Words,
      Meaning
    ) 
  }
  
  object FindEvidenceKind_JsonCodec extends BaboonJsonCodec.Base[FindEvidenceKind, BaboonJsonCodec[FindEvidenceKind]] {
    def encode(ctx: BaboonCodecContext, value: FindEvidenceKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, FindEvidenceKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          FindEvidenceKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to FindEvidenceKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to FindEvidenceKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "haystack.api"
    
    def baboonTypeIdentifier: String = "haystack.api/:#FindEvidenceKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[FindEvidenceKind]] = Lazy(FindEvidenceKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[FindEvidenceKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[FindEvidenceKind] = LazyInstance.value
  }
  
  
  object FindEvidenceKind_UEBACodec extends BaboonBinCodec.Base[FindEvidenceKind, BaboonBinCodec[FindEvidenceKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: FindEvidenceKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case FindEvidenceKind.Words => writer.writeByte(0)
        case FindEvidenceKind.Meaning => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, FindEvidenceKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(FindEvidenceKind.Words)
        case 1 => Right(FindEvidenceKind.Meaning)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to FindEvidenceKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "haystack.api"
    
    def baboonTypeIdentifier: String = "haystack.api/:#FindEvidenceKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[FindEvidenceKind]] = Lazy(FindEvidenceKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[FindEvidenceKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[FindEvidenceKind] = LazyInstance.value
  }
}