import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Escalation
  
  object Escalation extends BaboonEnum[Escalation] {
    case object NoEscalation extends Escalation
    case object HumanRequired extends Escalation
    case object Unresolved extends Escalation
    
    def parse(s: String): Option[Escalation] = {
      s match {
        case "NoEscalation" => Some(NoEscalation)
        case "HumanRequired" => Some(HumanRequired)
        case "Unresolved" => Some(Unresolved)
        case _ => None
      }
    }
    
    def all: List[Escalation] = List(
      NoEscalation,
      HumanRequired,
      Unresolved
    ) 
  }
  
  object Escalation_JsonCodec extends BaboonJsonCodec.Base[Escalation, BaboonJsonCodec[Escalation]] {
    def encode(ctx: BaboonCodecContext, value: Escalation): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Escalation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Escalation.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Escalation: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Escalation: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Escalation"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Escalation]] = Lazy(Escalation_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Escalation]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Escalation] = LazyInstance.value
  }
  
  
  object Escalation_UEBACodec extends BaboonBinCodec.Base[Escalation, BaboonBinCodec[Escalation]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Escalation): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Escalation.NoEscalation => writer.writeByte(0)
        case Escalation.HumanRequired => writer.writeByte(1)
        case Escalation.Unresolved => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Escalation] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Escalation.NoEscalation)
        case 1 => Right(Escalation.HumanRequired)
        case 2 => Right(Escalation.Unresolved)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Escalation: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Escalation"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Escalation]] = Lazy(Escalation_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Escalation]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Escalation] = LazyInstance.value
  }
}