import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package manure.api {
  sealed trait ContentMode
  
  object ContentMode extends BaboonEnum[ContentMode] {
    case object Subdomain extends ContentMode
    case object Path extends ContentMode
    
    def parse(s: String): Option[ContentMode] = {
      s match {
        case "Subdomain" => Some(Subdomain)
        case "Path" => Some(Path)
        case _ => None
      }
    }
    
    def all: List[ContentMode] = List(
      Subdomain,
      Path
    ) 
  }
  
  object ContentMode_JsonCodec extends BaboonJsonCodec.Base[ContentMode, BaboonJsonCodec[ContentMode]] {
    def encode(ctx: BaboonCodecContext, value: ContentMode): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ContentMode] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ContentMode.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ContentMode: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ContentMode: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#ContentMode"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ContentMode]] = Lazy(ContentMode_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ContentMode]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ContentMode] = LazyInstance.value
  }
  
  
  object ContentMode_UEBACodec extends BaboonBinCodec.Base[ContentMode, BaboonBinCodec[ContentMode]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ContentMode): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ContentMode.Subdomain => writer.writeByte(0)
        case ContentMode.Path => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ContentMode] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ContentMode.Subdomain)
        case 1 => Right(ContentMode.Path)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ContentMode: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#ContentMode"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ContentMode]] = Lazy(ContentMode_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ContentMode]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ContentMode] = LazyInstance.value
  }
}