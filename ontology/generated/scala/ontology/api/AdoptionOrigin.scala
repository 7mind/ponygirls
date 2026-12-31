import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait AdoptionOrigin
  
  object AdoptionOrigin extends BaboonEnum[AdoptionOrigin] {
    case object Interpretation extends AdoptionOrigin
    case object CapturedAction extends AdoptionOrigin
    
    def parse(s: String): Option[AdoptionOrigin] = {
      s match {
        case "Interpretation" => Some(Interpretation)
        case "CapturedAction" => Some(CapturedAction)
        case _ => None
      }
    }
    
    def all: List[AdoptionOrigin] = List(
      Interpretation,
      CapturedAction
    ) 
  }
  
  object AdoptionOrigin_JsonCodec extends BaboonJsonCodec.Base[AdoptionOrigin, BaboonJsonCodec[AdoptionOrigin]] {
    def encode(ctx: BaboonCodecContext, value: AdoptionOrigin): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, AdoptionOrigin] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          AdoptionOrigin.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to AdoptionOrigin: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to AdoptionOrigin: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#AdoptionOrigin"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[AdoptionOrigin]] = Lazy(AdoptionOrigin_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[AdoptionOrigin]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[AdoptionOrigin] = LazyInstance.value
  }
  
  
  object AdoptionOrigin_UEBACodec extends BaboonBinCodec.Base[AdoptionOrigin, BaboonBinCodec[AdoptionOrigin]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: AdoptionOrigin): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case AdoptionOrigin.Interpretation => writer.writeByte(0)
        case AdoptionOrigin.CapturedAction => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, AdoptionOrigin] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(AdoptionOrigin.Interpretation)
        case 1 => Right(AdoptionOrigin.CapturedAction)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to AdoptionOrigin: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#AdoptionOrigin"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[AdoptionOrigin]] = Lazy(AdoptionOrigin_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[AdoptionOrigin]] = cachedLazyInstance
    override def instance: BaboonBinCodec[AdoptionOrigin] = LazyInstance.value
  }
}