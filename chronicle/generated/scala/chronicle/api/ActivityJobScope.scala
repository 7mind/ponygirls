import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait ActivityJobScope
  
  object ActivityJobScope extends BaboonEnum[ActivityJobScope] {
    case object Current extends ActivityJobScope
    case object Historical extends ActivityJobScope
    case object All extends ActivityJobScope
    
    def parse(s: String): Option[ActivityJobScope] = {
      s match {
        case "Current" => Some(Current)
        case "Historical" => Some(Historical)
        case "All" => Some(All)
        case _ => None
      }
    }
    
    def all: List[ActivityJobScope] = List(
      Current,
      Historical,
      All
    ) 
  }
  
  object ActivityJobScope_JsonCodec extends BaboonJsonCodec.Base[ActivityJobScope, BaboonJsonCodec[ActivityJobScope]] {
    def encode(ctx: BaboonCodecContext, value: ActivityJobScope): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ActivityJobScope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ActivityJobScope.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ActivityJobScope: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ActivityJobScope: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityJobScope"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ActivityJobScope]] = Lazy(ActivityJobScope_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ActivityJobScope]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ActivityJobScope] = LazyInstance.value
  }
  
  
  object ActivityJobScope_UEBACodec extends BaboonBinCodec.Base[ActivityJobScope, BaboonBinCodec[ActivityJobScope]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ActivityJobScope): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ActivityJobScope.Current => writer.writeByte(0)
        case ActivityJobScope.Historical => writer.writeByte(1)
        case ActivityJobScope.All => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ActivityJobScope] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ActivityJobScope.Current)
        case 1 => Right(ActivityJobScope.Historical)
        case 2 => Right(ActivityJobScope.All)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ActivityJobScope: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ActivityJobScope"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ActivityJobScope]] = Lazy(ActivityJobScope_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ActivityJobScope]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ActivityJobScope] = LazyInstance.value
  }
}