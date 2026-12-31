import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Modality
  
  object Modality extends BaboonEnum[Modality] {
    case object Assertion extends Modality
    case object Prediction extends Modality
    case object Assumption extends Modality
    case object ObservationAccount extends Modality
    
    def parse(s: String): Option[Modality] = {
      s match {
        case "Assertion" => Some(Assertion)
        case "Prediction" => Some(Prediction)
        case "Assumption" => Some(Assumption)
        case "ObservationAccount" => Some(ObservationAccount)
        case _ => None
      }
    }
    
    def all: List[Modality] = List(
      Assertion,
      Prediction,
      Assumption,
      ObservationAccount
    ) 
  }
  
  object Modality_JsonCodec extends BaboonJsonCodec.Base[Modality, BaboonJsonCodec[Modality]] {
    def encode(ctx: BaboonCodecContext, value: Modality): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Modality] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Modality.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Modality: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Modality: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Modality"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Modality]] = Lazy(Modality_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Modality]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Modality] = LazyInstance.value
  }
  
  
  object Modality_UEBACodec extends BaboonBinCodec.Base[Modality, BaboonBinCodec[Modality]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Modality): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Modality.Assertion => writer.writeByte(0)
        case Modality.Prediction => writer.writeByte(1)
        case Modality.Assumption => writer.writeByte(2)
        case Modality.ObservationAccount => writer.writeByte(3)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Modality] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Modality.Assertion)
        case 1 => Right(Modality.Prediction)
        case 2 => Right(Modality.Assumption)
        case 3 => Right(Modality.ObservationAccount)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Modality: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Modality"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Modality]] = Lazy(Modality_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Modality]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Modality] = LazyInstance.value
  }
}