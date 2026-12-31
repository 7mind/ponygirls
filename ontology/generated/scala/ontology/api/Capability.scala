import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Capability
  
  object Capability extends BaboonEnum[Capability] {
    case object Read extends Capability
    case object Mutate extends Capability
    case object Capture extends Capability
    case object Review extends Capability
    case object HostCapture extends Capability
    
    def parse(s: String): Option[Capability] = {
      s match {
        case "Read" => Some(Read)
        case "Mutate" => Some(Mutate)
        case "Capture" => Some(Capture)
        case "Review" => Some(Review)
        case "HostCapture" => Some(HostCapture)
        case _ => None
      }
    }
    
    def all: List[Capability] = List(
      Read,
      Mutate,
      Capture,
      Review,
      HostCapture
    ) 
  }
  
  object Capability_JsonCodec extends BaboonJsonCodec.Base[Capability, BaboonJsonCodec[Capability]] {
    def encode(ctx: BaboonCodecContext, value: Capability): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Capability] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Capability.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Capability: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Capability: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Capability"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Capability]] = Lazy(Capability_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Capability]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Capability] = LazyInstance.value
  }
  
  
  object Capability_UEBACodec extends BaboonBinCodec.Base[Capability, BaboonBinCodec[Capability]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Capability): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Capability.Read => writer.writeByte(0)
        case Capability.Mutate => writer.writeByte(1)
        case Capability.Capture => writer.writeByte(2)
        case Capability.Review => writer.writeByte(3)
        case Capability.HostCapture => writer.writeByte(4)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Capability] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Capability.Read)
        case 1 => Right(Capability.Mutate)
        case 2 => Right(Capability.Capture)
        case 3 => Right(Capability.Review)
        case 4 => Right(Capability.HostCapture)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Capability: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Capability"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Capability]] = Lazy(Capability_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Capability]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Capability] = LazyInstance.value
  }
}