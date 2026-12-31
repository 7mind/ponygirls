import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait CurationAuditStage
  
  object CurationAuditStage extends BaboonEnum[CurationAuditStage] {
    case object RequestPrepared extends CurationAuditStage
    case object DispatchPossible extends CurationAuditStage
    case object ResponseObserved extends CurationAuditStage
    
    def parse(s: String): Option[CurationAuditStage] = {
      s match {
        case "RequestPrepared" => Some(RequestPrepared)
        case "DispatchPossible" => Some(DispatchPossible)
        case "ResponseObserved" => Some(ResponseObserved)
        case _ => None
      }
    }
    
    def all: List[CurationAuditStage] = List(
      RequestPrepared,
      DispatchPossible,
      ResponseObserved
    ) 
  }
  
  object CurationAuditStage_JsonCodec extends BaboonJsonCodec.Base[CurationAuditStage, BaboonJsonCodec[CurationAuditStage]] {
    def encode(ctx: BaboonCodecContext, value: CurationAuditStage): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CurationAuditStage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          CurationAuditStage.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CurationAuditStage: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CurationAuditStage: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#CurationAuditStage"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CurationAuditStage]] = Lazy(CurationAuditStage_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CurationAuditStage]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CurationAuditStage] = LazyInstance.value
  }
  
  
  object CurationAuditStage_UEBACodec extends BaboonBinCodec.Base[CurationAuditStage, BaboonBinCodec[CurationAuditStage]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CurationAuditStage): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case CurationAuditStage.RequestPrepared => writer.writeByte(0)
        case CurationAuditStage.DispatchPossible => writer.writeByte(1)
        case CurationAuditStage.ResponseObserved => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CurationAuditStage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(CurationAuditStage.RequestPrepared)
        case 1 => Right(CurationAuditStage.DispatchPossible)
        case 2 => Right(CurationAuditStage.ResponseObserved)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to CurationAuditStage: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#CurationAuditStage"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CurationAuditStage]] = Lazy(CurationAuditStage_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CurationAuditStage]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CurationAuditStage] = LazyInstance.value
  }
}