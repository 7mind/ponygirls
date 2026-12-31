import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait CapsulePartition
  
  object CapsulePartition extends BaboonEnum[CapsulePartition] {
    case object SelectedWorkContext extends CapsulePartition
    case object UnresolvedScopeContext extends CapsulePartition
    case object SupportingContext extends CapsulePartition
    case object HistoricalContext extends CapsulePartition
    
    def parse(s: String): Option[CapsulePartition] = {
      s match {
        case "SelectedWorkContext" => Some(SelectedWorkContext)
        case "UnresolvedScopeContext" => Some(UnresolvedScopeContext)
        case "SupportingContext" => Some(SupportingContext)
        case "HistoricalContext" => Some(HistoricalContext)
        case _ => None
      }
    }
    
    def all: List[CapsulePartition] = List(
      SelectedWorkContext,
      UnresolvedScopeContext,
      SupportingContext,
      HistoricalContext
    ) 
  }
  
  object CapsulePartition_JsonCodec extends BaboonJsonCodec.Base[CapsulePartition, BaboonJsonCodec[CapsulePartition]] {
    def encode(ctx: BaboonCodecContext, value: CapsulePartition): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, CapsulePartition] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          CapsulePartition.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CapsulePartition: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to CapsulePartition: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#CapsulePartition"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[CapsulePartition]] = Lazy(CapsulePartition_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[CapsulePartition]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[CapsulePartition] = LazyInstance.value
  }
  
  
  object CapsulePartition_UEBACodec extends BaboonBinCodec.Base[CapsulePartition, BaboonBinCodec[CapsulePartition]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: CapsulePartition): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case CapsulePartition.SelectedWorkContext => writer.writeByte(0)
        case CapsulePartition.UnresolvedScopeContext => writer.writeByte(1)
        case CapsulePartition.SupportingContext => writer.writeByte(2)
        case CapsulePartition.HistoricalContext => writer.writeByte(3)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, CapsulePartition] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(CapsulePartition.SelectedWorkContext)
        case 1 => Right(CapsulePartition.UnresolvedScopeContext)
        case 2 => Right(CapsulePartition.SupportingContext)
        case 3 => Right(CapsulePartition.HistoricalContext)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to CapsulePartition: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#CapsulePartition"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[CapsulePartition]] = Lazy(CapsulePartition_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[CapsulePartition]] = cachedLazyInstance
    override def instance: BaboonBinCodec[CapsulePartition] = LazyInstance.value
  }
}