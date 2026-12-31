import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait Resolution
  
  object Resolution extends BaboonEnum[Resolution] {
    case object Fulfilled extends Resolution
    case object NotFulfilled extends Resolution
    case object Inconclusive extends Resolution
    
    def parse(s: String): Option[Resolution] = {
      s match {
        case "Fulfilled" => Some(Fulfilled)
        case "NotFulfilled" => Some(NotFulfilled)
        case "Inconclusive" => Some(Inconclusive)
        case _ => None
      }
    }
    
    def all: List[Resolution] = List(
      Fulfilled,
      NotFulfilled,
      Inconclusive
    ) 
  }
  
  object Resolution_JsonCodec extends BaboonJsonCodec.Base[Resolution, BaboonJsonCodec[Resolution]] {
    def encode(ctx: BaboonCodecContext, value: Resolution): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Resolution] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          Resolution.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Resolution: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to Resolution: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Resolution"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Resolution]] = Lazy(Resolution_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Resolution]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Resolution] = LazyInstance.value
  }
  
  
  object Resolution_UEBACodec extends BaboonBinCodec.Base[Resolution, BaboonBinCodec[Resolution]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Resolution): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case Resolution.Fulfilled => writer.writeByte(0)
        case Resolution.NotFulfilled => writer.writeByte(1)
        case Resolution.Inconclusive => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Resolution] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(Resolution.Fulfilled)
        case 1 => Right(Resolution.NotFulfilled)
        case 2 => Right(Resolution.Inconclusive)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Resolution: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#Resolution"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Resolution]] = Lazy(Resolution_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Resolution]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Resolution] = LazyInstance.value
  }
}