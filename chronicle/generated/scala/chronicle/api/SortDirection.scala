import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait SortDirection
  
  object SortDirection extends BaboonEnum[SortDirection] {
    case object Asc extends SortDirection
    case object Desc extends SortDirection
    
    def parse(s: String): Option[SortDirection] = {
      s match {
        case "Asc" => Some(Asc)
        case "Desc" => Some(Desc)
        case _ => None
      }
    }
    
    def all: List[SortDirection] = List(
      Asc,
      Desc
    ) 
  }
  
  object SortDirection_JsonCodec extends BaboonJsonCodec.Base[SortDirection, BaboonJsonCodec[SortDirection]] {
    def encode(ctx: BaboonCodecContext, value: SortDirection): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, SortDirection] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          SortDirection.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SortDirection: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to SortDirection: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#SortDirection"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[SortDirection]] = Lazy(SortDirection_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[SortDirection]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[SortDirection] = LazyInstance.value
  }
  
  
  object SortDirection_UEBACodec extends BaboonBinCodec.Base[SortDirection, BaboonBinCodec[SortDirection]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: SortDirection): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case SortDirection.Asc => writer.writeByte(0)
        case SortDirection.Desc => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, SortDirection] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(SortDirection.Asc)
        case 1 => Right(SortDirection.Desc)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to SortDirection: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#SortDirection"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[SortDirection]] = Lazy(SortDirection_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[SortDirection]] = cachedLazyInstance
    override def instance: BaboonBinCodec[SortDirection] = LazyInstance.value
  }
}