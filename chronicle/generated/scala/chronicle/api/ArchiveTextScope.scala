import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait ArchiveTextScope
  
  object ArchiveTextScope extends BaboonEnum[ArchiveTextScope] {
    case object ExactLexical extends ArchiveTextScope
    case object BoundedCandidateSets extends ArchiveTextScope
    
    def parse(s: String): Option[ArchiveTextScope] = {
      s match {
        case "ExactLexical" => Some(ExactLexical)
        case "BoundedCandidateSets" => Some(BoundedCandidateSets)
        case _ => None
      }
    }
    
    def all: List[ArchiveTextScope] = List(
      ExactLexical,
      BoundedCandidateSets
    ) 
  }
  
  object ArchiveTextScope_JsonCodec extends BaboonJsonCodec.Base[ArchiveTextScope, BaboonJsonCodec[ArchiveTextScope]] {
    def encode(ctx: BaboonCodecContext, value: ArchiveTextScope): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArchiveTextScope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ArchiveTextScope.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ArchiveTextScope: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ArchiveTextScope: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveTextScope"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArchiveTextScope]] = Lazy(ArchiveTextScope_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArchiveTextScope]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArchiveTextScope] = LazyInstance.value
  }
  
  
  object ArchiveTextScope_UEBACodec extends BaboonBinCodec.Base[ArchiveTextScope, BaboonBinCodec[ArchiveTextScope]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArchiveTextScope): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ArchiveTextScope.ExactLexical => writer.writeByte(0)
        case ArchiveTextScope.BoundedCandidateSets => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArchiveTextScope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ArchiveTextScope.ExactLexical)
        case 1 => Right(ArchiveTextScope.BoundedCandidateSets)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ArchiveTextScope: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ArchiveTextScope"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArchiveTextScope]] = Lazy(ArchiveTextScope_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArchiveTextScope]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArchiveTextScope] = LazyInstance.value
  }
}