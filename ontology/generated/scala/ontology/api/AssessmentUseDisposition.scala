import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait AssessmentUseDisposition
  
  object AssessmentUseDisposition extends BaboonEnum[AssessmentUseDisposition] {
    case object Applicable extends AssessmentUseDisposition
    case object Excluded extends AssessmentUseDisposition
    case object Unresolved extends AssessmentUseDisposition
    
    def parse(s: String): Option[AssessmentUseDisposition] = {
      s match {
        case "Applicable" => Some(Applicable)
        case "Excluded" => Some(Excluded)
        case "Unresolved" => Some(Unresolved)
        case _ => None
      }
    }
    
    def all: List[AssessmentUseDisposition] = List(
      Applicable,
      Excluded,
      Unresolved
    ) 
  }
  
  object AssessmentUseDisposition_JsonCodec extends BaboonJsonCodec.Base[AssessmentUseDisposition, BaboonJsonCodec[AssessmentUseDisposition]] {
    def encode(ctx: BaboonCodecContext, value: AssessmentUseDisposition): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AssessmentUseDisposition] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          AssessmentUseDisposition.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to AssessmentUseDisposition: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to AssessmentUseDisposition: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#AssessmentUseDisposition"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AssessmentUseDisposition]] = Lazy(AssessmentUseDisposition_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AssessmentUseDisposition]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AssessmentUseDisposition] = LazyInstance.value
  }
  
  
  object AssessmentUseDisposition_UEBACodec extends BaboonBinCodec.Base[AssessmentUseDisposition, BaboonBinCodec[AssessmentUseDisposition]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: AssessmentUseDisposition): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case AssessmentUseDisposition.Applicable => writer.writeByte(0)
        case AssessmentUseDisposition.Excluded => writer.writeByte(1)
        case AssessmentUseDisposition.Unresolved => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, AssessmentUseDisposition] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(AssessmentUseDisposition.Applicable)
        case 1 => Right(AssessmentUseDisposition.Excluded)
        case 2 => Right(AssessmentUseDisposition.Unresolved)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to AssessmentUseDisposition: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#AssessmentUseDisposition"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[AssessmentUseDisposition]] = Lazy(AssessmentUseDisposition_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[AssessmentUseDisposition]] = cachedLazyInstance
    override def instance: BaboonBinCodec[AssessmentUseDisposition] = LazyInstance.value
  }
}