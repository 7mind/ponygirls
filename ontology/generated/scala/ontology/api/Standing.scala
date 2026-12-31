import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Standing
  
  object Standing extends BaboonEnum[Standing] {
    case object Active extends Standing
    case object Superseded extends Standing
    case object Withdrawn extends Standing
    
    def parse(s: String): Option[Standing] = {
      s match {
        case "Active" => Some(Active)
        case "Superseded" => Some(Superseded)
        case "Withdrawn" => Some(Withdrawn)
        case _ => None
      }
    }
    
    def all: List[Standing] = List(
      Active,
      Superseded,
      Withdrawn
    ) 
  }
  
  object Standing_JsonCodec extends BaboonJsonCodec.Base[Standing, BaboonJsonCodec[Standing]] {
    def encode(ctx: BaboonCodecContext, value: Standing): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Standing] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Standing.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Standing: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Standing: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Standing"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Standing]] = Lazy(Standing_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Standing]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Standing] = LazyInstance.value
  }
  
  
  object Standing_UEBACodec extends BaboonBinCodec.Base[Standing, BaboonBinCodec[Standing]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Standing): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Standing.Active => writer.writeByte(0)
        case Standing.Superseded => writer.writeByte(1)
        case Standing.Withdrawn => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Standing] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Standing.Active)
        case 1 => Right(Standing.Superseded)
        case 2 => Right(Standing.Withdrawn)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Standing: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Standing"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Standing]] = Lazy(Standing_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Standing]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Standing] = LazyInstance.value
  }
}