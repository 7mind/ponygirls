import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Consumption
  
  object Consumption extends BaboonEnum[Consumption] {
    case object Current extends Consumption
    case object Historical extends Consumption
    
    def parse(s: String): Option[Consumption] = {
      s match {
        case "Current" => Some(Current)
        case "Historical" => Some(Historical)
        case _ => None
      }
    }
    
    def all: List[Consumption] = List(
      Current,
      Historical
    ) 
  }
  
  object Consumption_JsonCodec extends BaboonJsonCodec.Base[Consumption, BaboonJsonCodec[Consumption]] {
    def encode(ctx: BaboonCodecContext, value: Consumption): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Consumption] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Consumption.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Consumption: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Consumption: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Consumption"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Consumption]] = Lazy(Consumption_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Consumption]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Consumption] = LazyInstance.value
  }
  
  
  object Consumption_UEBACodec extends BaboonBinCodec.Base[Consumption, BaboonBinCodec[Consumption]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Consumption): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Consumption.Current => writer.writeByte(0)
        case Consumption.Historical => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Consumption] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Consumption.Current)
        case 1 => Right(Consumption.Historical)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Consumption: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Consumption"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Consumption]] = Lazy(Consumption_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Consumption]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Consumption] = LazyInstance.value
  }
}