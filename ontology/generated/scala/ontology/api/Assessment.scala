import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Assessment
  
  object Assessment extends BaboonEnum[Assessment] {
    case object Unassessed extends Assessment
    case object Supported extends Assessment
    case object Contradicted extends Assessment
    case object Mixed extends Assessment
    
    def parse(s: String): Option[Assessment] = {
      s match {
        case "Unassessed" => Some(Unassessed)
        case "Supported" => Some(Supported)
        case "Contradicted" => Some(Contradicted)
        case "Mixed" => Some(Mixed)
        case _ => None
      }
    }
    
    def all: List[Assessment] = List(
      Unassessed,
      Supported,
      Contradicted,
      Mixed
    ) 
  }
  
  object Assessment_JsonCodec extends BaboonJsonCodec.Base[Assessment, BaboonJsonCodec[Assessment]] {
    def encode(ctx: BaboonCodecContext, value: Assessment): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Assessment] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Assessment.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Assessment: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Assessment: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Assessment"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Assessment]] = Lazy(Assessment_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Assessment]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Assessment] = LazyInstance.value
  }
  
  
  object Assessment_UEBACodec extends BaboonBinCodec.Base[Assessment, BaboonBinCodec[Assessment]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Assessment): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Assessment.Unassessed => writer.writeByte(0)
        case Assessment.Supported => writer.writeByte(1)
        case Assessment.Contradicted => writer.writeByte(2)
        case Assessment.Mixed => writer.writeByte(3)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Assessment] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Assessment.Unassessed)
        case 1 => Right(Assessment.Supported)
        case 2 => Right(Assessment.Contradicted)
        case 3 => Right(Assessment.Mixed)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Assessment: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Assessment"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Assessment]] = Lazy(Assessment_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Assessment]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Assessment] = LazyInstance.value
  }
}