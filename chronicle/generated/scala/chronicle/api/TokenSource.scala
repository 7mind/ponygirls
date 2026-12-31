import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait TokenSource
  
  object TokenSource extends BaboonEnum[TokenSource] {
    case object Issued extends TokenSource
    case object StaticConfig extends TokenSource
    
    def parse(s: String): Option[TokenSource] = {
      s match {
        case "Issued" => Some(Issued)
        case "StaticConfig" => Some(StaticConfig)
        case _ => None
      }
    }
    
    def all: List[TokenSource] = List(
      Issued,
      StaticConfig
    ) 
  }
  
  object TokenSource_JsonCodec extends BaboonJsonCodec.Base[TokenSource, BaboonJsonCodec[TokenSource]] {
    def encode(ctx: BaboonCodecContext, value: TokenSource): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, TokenSource] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          TokenSource.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to TokenSource: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to TokenSource: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#TokenSource"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[TokenSource]] = Lazy(TokenSource_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[TokenSource]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[TokenSource] = LazyInstance.value
  }
  
  
  object TokenSource_UEBACodec extends BaboonBinCodec.Base[TokenSource, BaboonBinCodec[TokenSource]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: TokenSource): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case TokenSource.Issued => writer.writeByte(0)
        case TokenSource.StaticConfig => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, TokenSource] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(TokenSource.Issued)
        case 1 => Right(TokenSource.StaticConfig)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to TokenSource: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#TokenSource"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[TokenSource]] = Lazy(TokenSource_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[TokenSource]] = cachedLazyInstance
    override def instance: BaboonBinCodec[TokenSource] = LazyInstance.value
  }
}