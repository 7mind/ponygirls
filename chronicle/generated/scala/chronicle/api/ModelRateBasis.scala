import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait ModelRateBasis
  
  object ModelRateBasis extends BaboonEnum[ModelRateBasis] {
    case object ProviderReportedCompletedCalls extends ModelRateBasis
    
    def parse(s: String): Option[ModelRateBasis] = {
      s match {
        case "ProviderReportedCompletedCalls" => Some(ProviderReportedCompletedCalls)
        case _ => None
      }
    }
    
    def all: List[ModelRateBasis] = List(
      ProviderReportedCompletedCalls
    ) 
  }
  
  object ModelRateBasis_JsonCodec extends BaboonJsonCodec.Base[ModelRateBasis, BaboonJsonCodec[ModelRateBasis]] {
    def encode(ctx: BaboonCodecContext, value: ModelRateBasis): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ModelRateBasis] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ModelRateBasis.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ModelRateBasis: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ModelRateBasis: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ModelRateBasis"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ModelRateBasis]] = Lazy(ModelRateBasis_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ModelRateBasis]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ModelRateBasis] = LazyInstance.value
  }
  
  
  object ModelRateBasis_UEBACodec extends BaboonBinCodec.Base[ModelRateBasis, BaboonBinCodec[ModelRateBasis]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ModelRateBasis): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ModelRateBasis.ProviderReportedCompletedCalls => writer.writeByte(0)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ModelRateBasis] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ModelRateBasis.ProviderReportedCompletedCalls)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ModelRateBasis: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ModelRateBasis"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ModelRateBasis]] = Lazy(ModelRateBasis_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ModelRateBasis]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ModelRateBasis] = LazyInstance.value
  }
}