import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Gate
  
  object Gate extends BaboonEnum[Gate] {
    case object Completion extends Gate
    case object Fulfillment extends Gate
    
    def parse(s: String): Option[Gate] = {
      s match {
        case "Completion" => Some(Completion)
        case "Fulfillment" => Some(Fulfillment)
        case _ => None
      }
    }
    
    def all: List[Gate] = List(
      Completion,
      Fulfillment
    ) 
  }
  
  object Gate_JsonCodec extends BaboonJsonCodec.Base[Gate, BaboonJsonCodec[Gate]] {
    def encode(ctx: BaboonCodecContext, value: Gate): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Gate] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Gate.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Gate: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Gate: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Gate"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Gate]] = Lazy(Gate_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Gate]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Gate] = LazyInstance.value
  }
  
  
  object Gate_UEBACodec extends BaboonBinCodec.Base[Gate, BaboonBinCodec[Gate]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Gate): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Gate.Completion => writer.writeByte(0)
        case Gate.Fulfillment => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Gate] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Gate.Completion)
        case 1 => Right(Gate.Fulfillment)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Gate: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Gate"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Gate]] = Lazy(Gate_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Gate]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Gate] = LazyInstance.value
  }
}