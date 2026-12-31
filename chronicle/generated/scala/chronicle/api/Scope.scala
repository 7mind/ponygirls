import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait Scope
  
  object Scope extends BaboonEnum[Scope] {
    case object Ingest extends Scope
    case object Read extends Scope
    case object Raw extends Scope
    
    def parse(s: String): Option[Scope] = {
      s match {
        case "Ingest" => Some(Ingest)
        case "Read" => Some(Read)
        case "Raw" => Some(Raw)
        case _ => None
      }
    }
    
    def all: List[Scope] = List(
      Ingest,
      Read,
      Raw
    ) 
  }
  
  object Scope_JsonCodec extends BaboonJsonCodec.Base[Scope, BaboonJsonCodec[Scope]] {
    def encode(ctx: BaboonCodecContext, value: Scope): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Scope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Scope.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Scope: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Scope: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#Scope"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Scope]] = Lazy(Scope_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Scope]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Scope] = LazyInstance.value
  }
  
  
  object Scope_UEBACodec extends BaboonBinCodec.Base[Scope, BaboonBinCodec[Scope]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Scope): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Scope.Ingest => writer.writeByte(0)
        case Scope.Read => writer.writeByte(1)
        case Scope.Raw => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Scope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Scope.Ingest)
        case 1 => Right(Scope.Read)
        case 2 => Right(Scope.Raw)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Scope: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#Scope"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Scope]] = Lazy(Scope_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Scope]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Scope] = LazyInstance.value
  }
}