import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Force
  
  object Force extends BaboonEnum[Force] {
    case object Required extends Force
    case object Preferred extends Force
    case object Unresolved extends Force
    
    def parse(s: String): Option[Force] = {
      s match {
        case "Required" => Some(Required)
        case "Preferred" => Some(Preferred)
        case "Unresolved" => Some(Unresolved)
        case _ => None
      }
    }
    
    def all: List[Force] = List(
      Required,
      Preferred,
      Unresolved
    ) 
  }
  
  object Force_JsonCodec extends BaboonJsonCodec.Base[Force, BaboonJsonCodec[Force]] {
    def encode(ctx: BaboonCodecContext, value: Force): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Force] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Force.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Force: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Force: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Force"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Force]] = Lazy(Force_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Force]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Force] = LazyInstance.value
  }
  
  
  object Force_UEBACodec extends BaboonBinCodec.Base[Force, BaboonBinCodec[Force]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Force): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Force.Required => writer.writeByte(0)
        case Force.Preferred => writer.writeByte(1)
        case Force.Unresolved => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Force] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Force.Required)
        case 1 => Right(Force.Preferred)
        case 2 => Right(Force.Unresolved)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Force: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Force"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Force]] = Lazy(Force_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Force]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Force] = LazyInstance.value
  }
}